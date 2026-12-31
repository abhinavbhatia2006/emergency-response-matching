package org.sahara;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Semaphore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="delivery.enabled",matchIfMissing=true)
class PushDelivery {
    record Claim(long id,long device,int attempt,String fingerprint,String endpoint,boolean eligible) {}
    private final JdbcTemplate db;
    private final PushGateway gateway;
    private final PrivateData privacy;
    private final MeterRegistry metrics;
    private final Semaphore slots=new Semaphore(4);

    PushDelivery(JdbcTemplate db,PushGateway gateway,PrivateData privacy,MeterRegistry metrics) {
        this.db=db;
        this.gateway=gateway;
        this.privacy=privacy;
        this.metrics=metrics;
    }

    Claim lease() {
        return db.query("""
            WITH claim AS (
                UPDATE push_queue SET due_at=now()+interval '1 minute',attempts=attempts+1
                WHERE id=(SELECT id FROM push_queue WHERE due_at<=now() AND attempts<5 AND deadline>now()
                    ORDER BY due_at,id LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING *
            )
            SELECT c.id,d.id,c.attempts,d.fingerprint,d.endpoint,s.expires_at>now() AND o.enabled
            FROM claim c JOIN push_devices d ON d.id=c.device_id
            JOIN sessions s ON s.digest=d.session_digest JOIN operators o USING(login)
            """,(r,i)->new Claim(r.getLong(1),r.getLong(2),r.getInt(3),r.getString(4),
                r.getString(5),r.getBoolean(6))).stream().findFirst().orElse(null);
    }

    void complete(Claim c,int status) {
        String result;
        if (status==404 || status==410 || !c.eligible()) {
            db.update("DELETE FROM push_devices WHERE id=?",c.device());
            result="retired";
        } else if (status>=200 && status<300) {
            db.update("DELETE FROM push_queue WHERE id=? AND attempts=?",c.id(),c.attempt());
            result="accepted";
        } else {
            db.update("UPDATE push_queue SET due_at=now()+?*interval '1 second' WHERE id=? AND attempts=?",
                30 << (c.attempt()-1),c.id(),c.attempt());
            result=c.attempt()>=5?"parked":"retry";
        }
        metrics.counter("sahara.push.delivery","result",result).increment();
    }

    @Scheduled(initialDelayString="${sahara.push.delay:5000}",fixedDelay=1000)
    void dispatch() {
        if (!gateway.enabled() || !slots.tryAcquire()) return;
        Thread.startVirtualThread(()->{
            try {
                for (int i=0;i<25;i++) {
                    Claim c=lease();
                    if (c==null) return;
                    int status=0;
                    if (c.eligible()) {
                        try {
                            status=gateway.send(privacy.open("device:"+c.fingerprint(),c.endpoint()));
                        } catch (InterruptedException stopped) {
                            Thread.currentThread().interrupt();
                            return;
                        } catch (Exception unavailable) {
                            // Transport errors can include capability URLs. Count without logging them.
                        }
                    }
                    complete(c,status);
                }
            } finally {
                slots.release();
            }
        });
    }

    @Scheduled(fixedDelay=60000)
    void expire() {
        db.update("DELETE FROM push_queue WHERE deadline<=now()");
    }
}
