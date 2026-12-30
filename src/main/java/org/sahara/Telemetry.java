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

    Telemetry(JdbcTemplate db, MeterRegistry registry) {
        this.db = db;
        due = registry.gauge("sahara.queue.ready",new AtomicLong());
        delay = registry.gauge("sahara.queue.lag.seconds",new AtomicLong());
        blocked = registry.gauge("sahara.queue.blocked",new AtomicLong());
        reviews = registry.gauge("sahara.review.pending",new AtomicLong());
    }

    @Scheduled(fixedDelay=30000,initialDelay=5000)
    void refresh() {
        db.query("""
            SELECT count(*),coalesce(extract(epoch FROM now()-min(due_at)),0)::bigint,
                   (SELECT count(*) FROM submissions WHERE decision='PENDING'),
                   (SELECT count(*) FROM match_queue WHERE blocked_at IS NOT NULL)
              FROM match_queue WHERE due_at<=now() AND blocked_at IS NULL
            """, (org.springframework.jdbc.core.RowCallbackHandler) r -> {
                due.set(r.getLong(1));
                delay.set(r.getLong(2));
                reviews.set(r.getLong(3));
                blocked.set(r.getLong(4));
            });
    }
}
