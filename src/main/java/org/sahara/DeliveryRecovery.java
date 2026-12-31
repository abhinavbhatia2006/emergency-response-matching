package org.sahara;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class DeliveryRecovery {
    enum Channel { MAIL, PUSH }
    record Reason(@NotBlank @Size(max=160) String reason) {}
    record Status(Channel channel,long ready,long parked,long retryable) {}

    private final JdbcTemplate db;
    private final Records records;

    DeliveryRecovery(JdbcTemplate db, Records records) {
        this.db=db;
        this.records=records;
    }

    @GetMapping("/operations/deliveries")
    List<Status> status() {
        return db.query("""
            SELECT 'MAIL',count(*) FILTER (WHERE NOT parked AND attempts<5 AND due_at<=now()),
                count(*) FILTER (WHERE parked),count(*) FILTER (WHERE parked AND NOT replayed)
            FROM mail_queue WHERE expires_at>now()
            UNION ALL
            SELECT 'PUSH',count(*) FILTER (WHERE attempts<5 AND due_at<=now()),
                count(*) FILTER (WHERE attempts>=5 AND due_at<=now()),
                count(*) FILTER (WHERE attempts>=5 AND due_at<=now() AND NOT replayed)
            FROM push_queue WHERE deadline>now()
            """,(r,i)->new Status(Channel.valueOf(r.getString(1)),r.getLong(2),r.getLong(3),r.getLong(4)));
    }

    // One second chance per job, earliest expiration first. Never extend a code's lifetime.
    @Transactional
    @PostMapping("/team/deliveries/{channel}/retry")
    int retry(Principal principal,@PathVariable Channel channel,@Valid @RequestBody Reason input) {
        int count=db.update(switch (channel) {
            case MAIL -> """
                UPDATE mail_queue SET parked=false,attempts=0,due_at=now(),lease_id=NULL,replayed=true
                WHERE id IN (SELECT id FROM mail_queue WHERE parked AND NOT replayed AND expires_at>now()
                    ORDER BY expires_at,id LIMIT 50 FOR UPDATE SKIP LOCKED)
                """;
            case PUSH -> """
                UPDATE push_queue SET attempts=0,due_at=now(),lease_id=NULL,replayed=true
                WHERE id IN (SELECT id FROM push_queue WHERE attempts>=5 AND NOT replayed
                    AND deadline>now() AND due_at<=now()
                    ORDER BY deadline,id LIMIT 50 FOR UPDATE SKIP LOCKED)
                """;
        });
        if (count>0) records.event(principal.getName(),"DELIVERY_RETRIED",null,null,
            channel.name()+" "+count+" · "+input.reason().strip());
        return count;
    }
}
