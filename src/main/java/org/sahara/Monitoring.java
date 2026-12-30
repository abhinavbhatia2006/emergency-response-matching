package org.sahara;

import jakarta.validation.constraints.*;
import java.security.Principal;
import java.time.*;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/operations")
class Monitoring {
    record Blocked(long requestId, Instant since, int failures) {}
    record Demand(LocalDate day, Model.Item item, long requests, long units, long waiting,
                  long delivered, long cancelled) {}

    private final JdbcTemplate db;
    private final Records records;

    Monitoring(JdbcTemplate db, Records records) {
        this.db=db;
        this.records=records;
    }

    @GetMapping("/blocked")
    List<Blocked> blocked() {
        return db.query("""
            SELECT request_id,blocked_at,faults FROM match_queue WHERE blocked_at IS NOT NULL
            ORDER BY blocked_at,request_id LIMIT 100
            """,(r,i)->new Blocked(r.getLong(1),r.getTimestamp(2).toInstant(),r.getInt(3)));
    }

    @Transactional
    @PostMapping("/blocked/{id}/retry")
    void retry(Principal principal,@PathVariable long id) {
        records.job(id,true);
        if (db.update("""
                UPDATE match_queue SET faults=0,attempts=0,blocked_at=NULL,due_at=now()
                WHERE request_id=? AND blocked_at IS NOT NULL
                """,id)!=1) throw Failure.conflict();
        records.event(principal.getName(),"MATCH_RETRIED",id,null,"Returned to active queue");
    }

    @GetMapping("/demand")
    List<Demand> demand(@RequestParam(defaultValue="7") @Min(1) @Max(90) int days) {
        return db.query("""
            SELECT (created_at AT TIME ZONE 'UTC')::date AS day,item,count(*),sum(quantity),
                count(*) FILTER (WHERE state='WAITING'), count(*) FILTER (WHERE state='DELIVERED'),
                count(*) FILTER (WHERE state='CANCELLED')
            FROM requests WHERE created_at>=date_trunc('day',now(),'UTC')-(?-1)*interval '24 hours'
            GROUP BY day,item ORDER BY day DESC,item
            """,(r,i)->new Demand(r.getObject(1,LocalDate.class),Model.Item.valueOf(r.getString(2)),
                r.getLong(3),r.getLong(4),r.getLong(5),r.getLong(6),r.getLong(7)),days);
    }
}
