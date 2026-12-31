package org.sahara;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class Telemetry {
    private final JdbcTemplate db;
    private final AtomicLong due;
    private final AtomicLong delay;
    private final AtomicLong reviews;
    private final AtomicLong blocked;
    private final AtomicLong mailReady;
    private final AtomicLong mailParked;
    private final AtomicLong pushParked;
    private final AtomicLong urgent;
    private final AtomicLong sampled;

    Telemetry(JdbcTemplate db, MeterRegistry registry) {
        this.db = db;
        due = registry.gauge("sahara.queue.ready",new AtomicLong());
        delay = registry.gauge("sahara.queue.lag.seconds",new AtomicLong());
        blocked = registry.gauge("sahara.queue.blocked",new AtomicLong());
        mailReady = registry.gauge("sahara.mail.ready",new AtomicLong());
        mailParked = registry.gauge("sahara.mail.parked",new AtomicLong());
        pushParked = registry.gauge("sahara.push.parked",new AtomicLong());
        urgent = registry.gauge("sahara.urgent.overdue",new AtomicLong());
        sampled = registry.gauge("sahara.telemetry.timestamp.seconds",new AtomicLong());
        reviews = registry.gauge("sahara.review.pending",new AtomicLong());
    }

    @Scheduled(fixedDelay=30000,initialDelay=5000)
    void refresh() {
        db.query("""
            SELECT count(*),coalesce(extract(epoch FROM now()-min(due_at)),0)::bigint,
                   (SELECT count(*) FROM submissions WHERE decision='PENDING'),
                   (SELECT count(*) FROM match_queue WHERE blocked_at IS NOT NULL),
                   (SELECT count(*) FROM mail_queue WHERE NOT parked AND due_at<=now() AND expires_at>now()),
                   (SELECT count(*) FROM mail_queue WHERE parked AND expires_at>now()),
                   floor(extract(epoch FROM now()))::bigint,
                   (SELECT count(*) FROM requests WHERE state='WAITING' AND priority='URGENT'
                    AND created_at < now()-interval '15 minutes'),
                   (SELECT count(*) FROM push_queue WHERE deadline>now() AND attempts>=5 AND due_at<=now())
              FROM match_queue WHERE due_at<=now() AND blocked_at IS NULL
            """, (org.springframework.jdbc.core.RowCallbackHandler) r -> {
                due.set(r.getLong(1));
                delay.set(r.getLong(2));
                reviews.set(r.getLong(3));
                blocked.set(r.getLong(4));
                mailReady.set(r.getLong(5));
                mailParked.set(r.getLong(6));
                sampled.set(r.getLong(7));
                urgent.set(r.getLong(8));
                pushParked.set(r.getLong(9));
            });
    }
}
