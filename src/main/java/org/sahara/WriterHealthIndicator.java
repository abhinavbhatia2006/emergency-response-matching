package org.sahara;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class WriterHealthIndicator implements HealthIndicator {
    private final JdbcTemplate db;

    WriterHealthIndicator(JdbcTemplate db) { this.db=db; }

    @Override
    public Health health() {
        try {
            boolean writable=Boolean.TRUE.equals(db.queryForObject("""
                SELECT NOT pg_is_in_recovery()
                    AND current_setting('transaction_read_only')='off'
                """,Boolean.class));
            return writable ? Health.up().build() : Health.down().build();
        } catch (DataAccessException unavailable) {
            return Health.down().build();
        }
    }
}
