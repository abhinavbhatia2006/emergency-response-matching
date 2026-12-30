package org.sahara;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class Matcher {
    private record Candidate(long id, double metres) {}
    private final JdbcTemplate db;
    private final Records records;

    Matcher(JdbcTemplate db, Records records) {
        this.db = db;
        this.records = records;
    }

    enum Outcome { EMPTY, RESERVED, DEFERRED, RETRY, QUARANTINED }

    @Transactional
    Outcome one() {
        // Limit sorting to a ready window. Age offsets prevent indefinite priority starvation.
        var ready = db.query("""
            WITH due AS MATERIALIZED (
                SELECT request_id FROM match_queue WHERE due_at<=now() AND blocked_at IS NULL
                ORDER BY due_at,request_id LIMIT 128
            )
            SELECT r.id FROM due JOIN requests r ON r.id=due.request_id
            WHERE r.state='WAITING'
            ORDER BY r.created_at - CASE r.priority
                WHEN 'URGENT' THEN interval '30 minutes'
                WHEN 'HIGH' THEN interval '10 minutes' ELSE interval '0' END, r.id
            LIMIT 1 FOR UPDATE OF r SKIP LOCKED
            """, (rs,i) -> rs.getLong(1));
        if (ready.isEmpty()) return Outcome.EMPTY;
        long id = ready.getFirst();
        var tx = TransactionAspectSupport.currentTransactionStatus();
        var checkpoint = tx.createSavepoint();
        try {
            return reserve(id);
        } catch (DataIntegrityViolationException fault) {
            // Keep the request lock. Roll back stock, events and any partial assignment together.
            tx.rollbackToSavepoint(checkpoint);
            boolean blocked = db.queryForObject("""
                UPDATE match_queue SET faults=faults+1,
                  due_at=clock_timestamp()+(5*(1 << faults)+random())*interval '1 second',
                  blocked_at=CASE WHEN faults>=4 THEN clock_timestamp() END
                WHERE request_id=? RETURNING blocked_at IS NOT NULL
                """,Boolean.class,id);
            if (blocked) records.event("system","MATCH_BLOCKED",id,null,"Reservation integrity failure");
            return blocked ? Outcome.QUARANTINED : Outcome.RETRY;
        } finally {
            tx.releaseSavepoint(checkpoint);
        }
    }

    private Outcome reserve(long id) {
        var candidates = db.query("""
            SELECT s.id, s.position <-> r.position AS metres
            FROM requests r JOIN supplies s ON s.item=r.item
            WHERE r.id=? AND s.active AND s.total>s.reserved+s.delivered
              AND s.total-s.reserved-s.delivered>=r.quantity
              AND ST_DWithin(s.position,r.position,r.radius_km*1000,false)
              AND NOT EXISTS (SELECT FROM exclusions x WHERE x.request_id=r.id AND x.supply_id=s.id)
            ORDER BY s.position <-> r.position, s.id
            LIMIT 1 FOR UPDATE OF s SKIP LOCKED
            """, (rs,i) -> new Candidate(rs.getLong(1),rs.getDouble(2)), id);
        if (candidates.isEmpty()) {
            db.update("""
                UPDATE match_queue SET faults=0, attempts=attempts+1,
                  due_at=clock_timestamp() + (least(120, 3*(1 << least(6,attempts))) + random())*interval '1 second'
                WHERE request_id=?
                """, id);
            return Outcome.DEFERRED;
        }
        Candidate best = candidates.getFirst();
        db.update("""
            UPDATE supplies SET reserved=reserved+(SELECT quantity FROM requests WHERE id=?),
              version=version+1 WHERE id=?
            """, id, best.id());
        db.update("""
            UPDATE requests SET state='RESERVED',supply_id=?,distance_m=?,updated_at=now(),version=version+1
            WHERE id=?
            """, best.id(), best.metres(), id);
        db.update("DELETE FROM match_queue WHERE request_id=?", id);
        records.event("system", "RESERVED", id, best.id(), "Within search radius");
        return Outcome.RESERVED;
    }
}

@Component
@ConditionalOnProperty(name="sahara.matching.enabled", havingValue="true")
class QueueWorker {
    private final Matcher matcher;
    private final MeterRegistry metrics;
    private final int batch;

    QueueWorker(Matcher matcher, MeterRegistry metrics, @Value("${sahara.matching.batch}") int batch) {
        this.matcher = matcher;
        this.metrics = metrics;
        this.batch = batch;
    }

    @Scheduled(fixedDelayString="${sahara.matching.delay}")
    void drain() {
        for (int i=0; i<batch; i++) {
            try {
                var result = metrics.timer("sahara.match.duration").record(matcher::one);
                if (result == Matcher.Outcome.EMPTY) break;
                metrics.counter("sahara.match", "result", result.name()).increment();
            } catch (RuntimeException ex) {
                metrics.counter("sahara.match", "result", "ERROR").increment();
                // Global connection and transaction failures must not consume a request's retry budget.
                org.slf4j.LoggerFactory.getLogger(QueueWorker.class)
                    .warn("Matching batch interrupted ({})",ex.getClass().getSimpleName());
                break;
            }
        }
    }
}
