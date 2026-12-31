package org.sahara;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Semaphore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="delivery.enabled",matchIfMissing=true)
class MailDelivery {
    private record Claim(long id,int attempt,java.util.UUID lease,String login,String purpose,String address,String secret,boolean eligible) {}
    private final MailGateway gateway;
    private final PrivateData privacy;
    private final JdbcTemplate db;
    private final MeterRegistry metrics;
    private final Semaphore slots=new Semaphore(2);

    MailDelivery(MailGateway gateway,PrivateData privacy,JdbcTemplate db,MeterRegistry metrics) {
        this.gateway=gateway;
        this.privacy=privacy;
        this.db=db;
        this.metrics=metrics;
    }

    // A short atomic lease allows another replica to take over after a crash.
    // Never hold a database connection during network I/O. Delivery is at least once.
    boolean deliverOne() {
        if (!gateway.enabled()) return false;
        var claims=db.query("""
            WITH leased AS (
                UPDATE mail_queue SET lease_id=gen_random_uuid(),attempts=attempts+1,due_at=now()+interval '2 minutes'
                WHERE id=(SELECT id FROM mail_queue
                    WHERE NOT parked AND due_at<=now() AND expires_at>now() AND attempts<5
                    ORDER BY due_at,id LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING *
            )
            SELECT q.id,q.attempts,q.lease_id,q.login,q.purpose,
                   CASE WHEN q.purpose='VERIFY' THEN m.pending ELSE m.address END,q.secret,
                   o.enabled AND CASE q.purpose
                     WHEN 'VERIFY' THEN m.deadline>now()
                     WHEN 'UPDATE' THEN m.alerts
                     ELSE EXISTS(SELECT FROM recovery WHERE login=q.login AND expires_at>now()) END
            FROM leased q JOIN mail_settings m USING(login) JOIN operators o USING(login)
            """,(r,i)->new Claim(r.getLong(1),r.getInt(2),r.getObject(3,java.util.UUID.class),r.getString(4),
                r.getString(5),r.getString(6),r.getString(7),r.getBoolean(8)));
        if (claims.isEmpty()) return false;
        var c=claims.getFirst();
        if (c.eligible() && c.address()!=null) {
            try {
                gateway.send(privacy.open("email:"+c.login(),c.address()),c.purpose(),
                    c.secret()==null ? null : privacy.open(c.purpose()+":"+c.login(),c.secret()));
            } catch (RuntimeException failure) {
                // Mail library exception messages can contain recipients and server replies.
                int updated=db.update("""
                    UPDATE mail_queue SET lease_id=NULL,parked=(attempts>=5),due_at=now()+?*interval '1 second'
                    WHERE id=? AND lease_id=?
                    """,10 << (c.attempt()-1),c.id(),c.lease());
                metrics.counter("sahara.mail.delivery","result",updated==1?"failure":"stale").increment();
                return true;
            }
        }
        int removed=db.update("DELETE FROM mail_queue WHERE id=? AND lease_id=?",c.id(),c.lease());
        String result=removed==0?"stale":c.eligible() && c.address()!=null?"success":"skipped";
        metrics.counter("sahara.mail.delivery","result",result).increment();
        return true;
    }

    @Scheduled(initialDelayString="${sahara.mail.delay:5000}",fixedDelay=1000)
    void dispatch() {
        if (!gateway.enabled() || !slots.tryAcquire()) return;
        Thread.startVirtualThread(()->{
            try {
                for (int i=0;i<20;i++) if (!deliverOne()) break;
            } catch (RuntimeException failure) {
                metrics.counter("sahara.mail.delivery","result","worker_error").increment();
                org.slf4j.LoggerFactory.getLogger(MailDelivery.class)
                    .warn("Mail batch interrupted ({})",failure.getClass().getSimpleName());
            } finally {
                slots.release();
            }
        });
    }

    @Scheduled(fixedDelay=60000)
    void expire() {
        db.update("UPDATE mail_queue SET parked=true,lease_id=NULL WHERE NOT parked AND attempts>=5 AND due_at<=now()");
        db.update("DELETE FROM mail_queue WHERE expires_at<=now()");
        db.update("UPDATE mail_settings SET proof=NULL,pending=NULL,deadline=NULL WHERE deadline<=now()");
    }
}
