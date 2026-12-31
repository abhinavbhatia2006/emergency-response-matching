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
    private final ReservationPlanner allocations;
    private final JdbcTemplate db;
    private final Records records;

    Matcher(JdbcTemplate db, Records records, ReservationPlanner allocations) {
        this.allocations=allocations;
        this.db = db;
        this.records = records;
    }

    enum Outcome { EMPTY, RESERVED, DEFERRED, RETRY, QUARANTINED }

    @Transactional
    Outcome one() {
        // Limit sorting to a ready window. Age offsets prevent indefinite priority starvation.
        record Work(long id,boolean routed) {}
        var ready = db.query("""
            WITH due AS MATERIALIZED (
                SELECT q.request_id
                FROM (VALUES ('NORMAL'),('HIGH'),('URGENT')) AS lane(priority)
                CROSS JOIN LATERAL (
                    SELECT request_id FROM match_queue
                    WHERE priority=lane.priority AND due_at<=now() AND blocked_at IS NULL
                    ORDER BY due_at,request_id LIMIT 48
                ) q
            ), chosen AS MATERIALIZED (
                SELECT r.id FROM due JOIN requests r ON r.id=due.request_id
                WHERE r.state='WAITING'
                ORDER BY r.created_at - CASE r.priority
                    WHEN 'URGENT' THEN interval '30 minutes'
                    WHEN 'HIGH' THEN interval '10 minutes' ELSE interval '0' END, r.id
                LIMIT 1 FOR UPDATE OF r SKIP LOCKED
            )
            SELECT id,EXISTS(SELECT FROM request_routes WHERE request_id=chosen.id AND valid_until>now())
            FROM chosen
            """, (rs,i) -> new Work(rs.getLong(1),rs.getBoolean(2)));
        if (ready.isEmpty()) return Outcome.EMPTY;
        long id = ready.getFirst().id();
        var tx = TransactionAspectSupport.currentTransactionStatus();
        var checkpoint = tx.createSavepoint();
        try {
            return reserve(id,ready.getFirst().routed());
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

    private Outcome reserve(long id,boolean routed) {
        if (!allocations.reserve(id,routed)) {
            db.update("""
                UPDATE match_queue SET faults=0, attempts=attempts+1,
                  due_at=clock_timestamp() + (least(120, 3*(1 << least(6,attempts))) + random())*interval '1 second'
                WHERE request_id=?
                """, id);
            return Outcome.DEFERRED;
        }
        db.update("DELETE FROM match_queue WHERE request_id=?", id);
        return Outcome.RESERVED;
    }
}

@Component
@ConditionalOnProperty(name="sahara.matching.enabled", havingValue="true")
class QueueWorker {
    private final Matcher matcher;
    private final MeterRegistry metrics;
    private final int batch;
    private final java.util.concurrent.Semaphore slots;
    private final java.util.concurrent.ExecutorService workers=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();

    QueueWorker(Matcher matcher, MeterRegistry metrics, @Value("${sahara.matching.batch}") int batch,
                @Value("${MATCHING_WORKERS:1}") int parallelism,
                @Value("${spring.datasource.hikari.maximum-pool-size}") int pool) {
        if (batch<1 || batch>1000 || parallelism<1 || parallelism>Math.max(1,pool/2))
            throw new IllegalArgumentException("Check matching batch size and connection budget");
        this.slots=new java.util.concurrent.Semaphore(parallelism);
        this.matcher = matcher;
        this.metrics = metrics;
        this.batch = batch;
    }

    @Scheduled(fixedDelayString="${sahara.matching.delay}")
    void schedule() {
        int idle=slots.drainPermits();
        if (idle==0) metrics.counter("sahara.match.busy").increment();
        for (int i=0;i<idle;i++) workers.submit(()->{
            try { drain(); }
            finally { slots.release(); }
        });
    }

    @jakarta.annotation.PreDestroy
    void stop() {
        workers.shutdown();
    }

    private void drain() {
        for (int i=0; i<batch && !workers.isShutdown(); i++) {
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
