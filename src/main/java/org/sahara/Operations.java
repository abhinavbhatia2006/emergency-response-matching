package org.sahara;

import static org.sahara.Model.*;
import java.util.UUID;
import java.util.function.LongSupplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
class Operations {
    private final JdbcTemplate db;
    private final Records records;
    private final ObjectMapper json;

    Operations(JdbcTemplate db, Records records, ObjectMapper json) {
        this.db = db;
        this.records = records;
        this.json = json;
    }

    // The unique insert waits for an in-flight duplicate to commit or roll back.
    private long once(String actor, UUID key, Object payload, LongSupplier create) {
        String hash = Security.digest(payload.getClass().getName() + json.writeValueAsString(payload));
        int first = db.update("""
            INSERT INTO commands(actor,key,payload_hash) VALUES(?,?,?) ON CONFLICT DO NOTHING
            """, actor, key, hash);
        if (first == 0) {
            return db.query("SELECT result_id FROM commands WHERE actor=? AND key=? AND payload_hash=?",
                (r,i) -> r.getLong(1), actor, key, hash).stream().findFirst()
                .orElseThrow(() -> new Failure(409, "This key belongs to a different submission."));
        }
        long id = create.getAsLong();
        db.update("UPDATE commands SET result_id=? WHERE actor=? AND key=?", id, actor, key);
        return id;
    }

    Job intake(String actor, UUID key, Intake input) {
        long id = once(actor, key, input, () -> {
            Location p = input.location();
            long created = db.queryForObject("""
                INSERT INTO requests(item,label,site,position,quantity,radius_km,priority)
                VALUES(?,?,?,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,?,?,?) RETURNING id
                """, Long.class, input.item().name(), input.label().strip(), p.site().strip(),
                p.lon(), p.lat(), input.quantity(), input.radiusKm(), input.priority().name());
            db.update("INSERT INTO match_queue(request_id) VALUES(?)", created);
            records.event(actor, "REQUESTED", created, null, input.label().strip());
            return created;
        });
        return records.job(id, false);
    }

    Supply offer(String actor, UUID key, Offer input) {
        long id = once(actor, key, input, () -> {
            Location p = input.location();
            long created = db.queryForObject("""
                INSERT INTO supplies(item,label,site,position,total)
                VALUES(?,?,?,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,?) RETURNING id
                """, Long.class, input.item().name(), input.label().strip(), p.site().strip(),
                p.lon(), p.lat(), input.total());
            records.event(actor, "LISTED", null, created, input.label().strip());
            wake(created);
            return created;
        });
        return records.supply(id);
    }

    Supply adjust(String actor, long id, Adjustment input) {
        int changed = db.update("""
            UPDATE supplies SET active=?,total=?,version=version+1
             WHERE id=? AND version=? AND reserved+delivered<=?
            """, input.active(), input.total(), id, input.version(), input.total());
        if (changed == 0) {
            var current = records.supply(id);
            if (current.version() != input.version()) throw Failure.conflict();
            throw new Failure(409, "Total cannot fall below reserved plus delivered units.");
        }
        records.event(actor, input.active() ? "UPDATED" : "PAUSED", null, id, "Total: " + input.total());
        if (input.active()) wake(id);
        return records.supply(id);
    }

    // Bounded hint. A periodic retry covers concurrent inserts and the rest of the queue.
    private void wake(long id) {
        db.update("""
            UPDATE match_queue SET due_at=now(), attempts=0 WHERE request_id IN (
              SELECT q.request_id FROM supplies s JOIN requests r ON r.item=s.item
              JOIN match_queue q ON r.id=q.request_id
              WHERE s.id=? AND r.state='WAITING' AND q.due_at>now() AND q.blocked_at IS NULL AND q.faults=0
                AND r.quantity<=s.total-s.reserved-s.delivered
                AND ST_DWithin(r.position,s.position,250000,false)
                AND ST_DWithin(r.position,s.position,r.radius_km*1000,false)
              ORDER BY r.position <-> s.position LIMIT 128 FOR UPDATE OF q SKIP LOCKED
            )
            """, id);
    }

    Job transition(String actor, long id, Transition input) {
        Job job = records.job(id, true);
        if (input.version() != job.version()) throw Failure.conflict();
        String reason = input.reason() == null ? "" : input.reason().strip();
        State next = switch (input.action()) {
            case DISPATCH -> {
                require(job.state() == State.RESERVED);
                yield State.DISPATCHED;
            }
            case DELIVER -> {
                require(job.state() == State.DISPATCHED);
                returnUnits(job, true);
                yield State.DELIVERED;
            }
            case CANCEL, RELEASE, RETURN -> {
                boolean returned = input.action() == Action.RETURN;
                boolean release = input.action() != Action.CANCEL;
                require(returned ? job.state() == State.DISPATCHED :
                    job.state() == State.RESERVED || (!release && job.state() == State.WAITING));
                if (reason.isBlank()) throw new Failure(400, "A reason is required.");
                if (job.supplyId() != null) returnUnits(job, false);
                if (release) {
                    db.update("INSERT INTO exclusions(request_id,supply_id) VALUES(?,?)", id, job.supplyId());
                    db.update("INSERT INTO match_queue(request_id) VALUES(?)", id);
                } else {
                    db.update("DELETE FROM match_queue WHERE request_id=?", id);
                }
                yield release ? State.WAITING : State.CANCELLED;
            }
        };
        boolean keep = next == State.DELIVERED || next == State.DISPATCHED;
        db.update("""
            UPDATE requests SET state=?,supply_id=?,distance_m=?,updated_at=now(),version=version+1 WHERE id=?
            """, next.name(), keep ? job.supplyId() : null, keep ? job.distanceM() : null, id);
        String action = input.action()==Action.RETURN ? "RETURNED" :
            next == State.WAITING ? "RELEASED" : next.name();
        records.event(actor, action, id, job.supplyId(), reason);
        return records.job(id, false);
    }

    private static void require(boolean valid) {
        if (!valid) throw new Failure(409, "Action unavailable in the current state.");
    }

    private void returnUnits(Job job, boolean delivered) {
        db.update("""
            UPDATE supplies SET reserved=reserved-?,delivered=delivered+?,version=version+1 WHERE id=?
            """, job.quantity(), delivered ? job.quantity() : 0, job.supplyId());
        if (!delivered) wake(job.supplyId());
    }
}
