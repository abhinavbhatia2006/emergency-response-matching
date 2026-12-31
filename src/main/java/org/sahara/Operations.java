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
    private final Inbox inbox;
    private final TravelEstimates estimates;
    private final ObjectMapper json;
    private final Allocations allocations;
    private final ReservationPlanner planner;

    Operations(JdbcTemplate db, Records records, ObjectMapper json, Allocations allocations, Inbox inbox, TravelEstimates estimates,
               ReservationPlanner planner) {
        this.planner=planner;
        this.estimates=estimates;
        this.inbox=inbox;
        this.allocations=allocations;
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
            estimates.record(actor,created,input.routes());
            return created;
        });
        return records.job(id, false);
    }

    Supply offer(String actor, UUID key, Offer input) {
        long id = once(actor, key, input, () -> {
            Location p = input.location();
            input.checkCutoff();
            long created = db.queryForObject("""
                INSERT INTO supplies(item,label,site,position,total,expires_at)
                VALUES(?,?,?,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,?,?) RETURNING id
                """, Long.class, input.item().name(), input.label().strip(), p.site().strip(),
                p.lon(), p.lat(), input.total(),input.expiresAt()==null?null:java.sql.Timestamp.from(input.expiresAt()));
            records.event(actor, "LISTED", null, created, input.label().strip());
            wake(created);
            return created;
        });
        return records.supply(id);
    }

    Supply adjust(String actor, long id, Adjustment input) {
        int changed = db.update("""
            UPDATE supplies SET active=?,total=?,version=version+1
             WHERE id=? AND version=? AND reserved+delivered<=? AND (expires_at IS NULL OR expires_at>clock_timestamp())
            """, input.active(), input.total(), id, input.version(), input.total());
        if (changed == 0) {
            var current = records.supply(id);
            if (current.expiresAt()!=null && !current.expiresAt().isAfter(java.time.Instant.now()))
                throw new Failure(409,"The pickup deadline has passed. Submit a new offer.");
            if (current.version() != input.version()) throw Failure.conflict();
            throw new Failure(409, "Total cannot fall below reserved plus delivered units.");
        }
        records.event(actor, input.active() ? "UPDATED" : "PAUSED", null, id, "Total: " + input.total());
        inbox.publish(input.active() ? "UPDATED" : "PAUSED",null,null,java.util.List.of(id));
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
                AND (s.expires_at IS NULL OR s.expires_at>now()) AND s.total>s.reserved+s.delivered
                AND (r.item NOT IN ('BED_NIGHT','PASSENGER_SEAT') OR r.quantity<=s.total-s.reserved-s.delivered)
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
        var sites=job.supplyId()==null ? java.util.List.<Long>of() : allocations.lock(job,input.action());
        State next = switch (input.action()) {
            case SWAP -> {
                require(job.state()==State.RESERVED);
                if (reason.isBlank()) throw new Failure(400,"A reason is required.");
                yield State.RESERVED;
            }
            case DISPATCH -> {
                require(job.state() == State.RESERVED);
                yield State.DISPATCHED;
            }
            case DELIVER -> {
                require(job.state() == State.DISPATCHED);
                yield State.DELIVERED;
            }
            case CANCEL, RELEASE, RETURN -> {
                boolean returned = input.action() == Action.RETURN;
                boolean release = input.action() != Action.CANCEL;
                require(returned ? job.state() == State.DISPATCHED :
                    job.state() == State.RESERVED || (!release && job.state() == State.WAITING));
                if (reason.isBlank()) throw new Failure(400, "A reason is required.");
                if (release) {
                    db.update("INSERT INTO match_queue(request_id) VALUES(?)", id);
                } else {
                    db.update("DELETE FROM match_queue WHERE request_id=?", id);
                }
                yield release ? State.WAITING : State.CANCELLED;
            }
        };
        if (next==State.RESERVED) return swap(actor,job,sites,reason);
        if (job.supplyId()!=null && next!=State.DISPATCHED) {
            for (long site : allocations.settle(job,next)) {
                if (next!=State.DELIVERED) wake(site);
            }
        }
        boolean keep = next == State.DELIVERED || next == State.DISPATCHED;
        db.update("""
            UPDATE requests SET state=?,supply_id=?,distance_m=?,updated_at=now(),version=version+1 WHERE id=?
            """, next.name(), keep ? job.supplyId() : null, keep ? job.distanceM() : null, id);
        String action = input.action()==Action.RETURN ? "RETURNED" :
            next == State.WAITING ? "RELEASED" : next.name();
        if (sites.isEmpty()) records.event(actor,action,id,null,reason);
        inbox.publish(action,null,id,sites);
        for (long site:sites) records.event(actor,action,id,site,reason);
        return records.job(id, false);
    }

    // Keep the request and original supply locks until the replacement commits.
    private Job swap(String actor, Job job, java.util.List<Long> sites, String reason) {
        allocations.settle(job,State.WAITING);
        if (!planner.replace(job.id())) {
            throw new Failure(409,"No complete alternative available. Original reservation kept.");
        }
        for (long site:sites) {
            records.event(actor,"SWAPPED",job.id(),site,reason);
            wake(site);
        }
        inbox.publish("SWAPPED",null,null,sites);
        return records.job(job.id(),false);
    }

    private static void require(boolean valid) {
        if (!valid) throw new Failure(409, "Action unavailable in the current state.");
    }

    Job reprioritize(String actor,long id,Api.PriorityChange change) {
        Job job=records.job(id,true);
        require(job.state()==State.WAITING && job.version()==change.version() && job.priority()!=change.priority());
        db.update("UPDATE requests SET priority=?,updated_at=now(),version=version+1 WHERE id=?",
            change.priority().name(),id);
        db.update("UPDATE match_queue SET due_at=now(),attempts=0 WHERE request_id=? AND faults=0",id);
        inbox.publish("PRIORITY_CHANGED",null,id,java.util.List.of());
        records.event(actor,"PRIORITY_CHANGED",id,null,job.priority()+" to "+change.priority()+" · "+change.reason().strip());
        return records.job(id,false);
    }
}
