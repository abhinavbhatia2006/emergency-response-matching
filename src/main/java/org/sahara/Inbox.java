package org.sahara;

import java.security.Principal;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;

@RestController
class Inbox {
    record Update(long id,long submissionId,String action,Instant createdAt) {}

    private final JdbcTemplate db;

    Inbox(JdbcTemplate db) {
        this.db=db;
    }

    @GetMapping("/api/account/updates")
    List<Update> recent(Principal user) {
        return db.query("""
            SELECT id,submission_id,action,created_at FROM inbox WHERE login=? ORDER BY id DESC LIMIT 25
            """,(r,i)->new Update(r.getLong(1),r.getLong(2),r.getString(3),r.getTimestamp(4).toInstant()),
            user.getName());
    }

    // Publish once per submission, including when several providers fill one request.
    void publish(String action,Long submission,Long request,List<Long> supplies) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("A submission update requires a transaction");
        db.update("""
            WITH added AS (
                INSERT INTO inbox(login,submission_id,action)
                SELECT owner,id,? FROM submissions
                WHERE id=? OR request_id=? OR supply_id=ANY(?::bigint[])
                RETURNING login
            ), notices AS (
                INSERT INTO push_queue(device_id)
                SELECT DISTINCT d.id FROM added JOIN sessions s USING(login)
                JOIN push_devices d ON d.session_digest=s.digest
                WHERE s.expires_at>now()
            )
            INSERT INTO mail_queue(login,purpose,expires_at)
            SELECT DISTINCT m.login,'UPDATE',now()+interval '1 day'
            FROM added JOIN mail_settings m USING(login)
            JOIN operators o USING(login) WHERE m.alerts AND o.enabled
            """,action,submission,request,supplies.toArray(Long[]::new));
    }

    @Scheduled(fixedDelay=600000)
    void expire() {
        db.update("""
            DELETE FROM inbox WHERE id IN (SELECT id FROM inbox
                WHERE created_at<now()-interval '30 days' ORDER BY created_at LIMIT 10000 FOR UPDATE SKIP LOCKED)
            """);
    }
}
