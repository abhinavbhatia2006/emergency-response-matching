package org.sahara;

import org.flywaydb.core.Flyway;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@EnableScheduling
public class Sahara {
    public static void main(String[] args) {
        if (args.length == 1 && "--migrate".equals(args[0])) {
            Flyway.configure().dataSource(System.getenv("DATABASE_URL"),
                System.getenv("DATABASE_USER"), System.getenv("DATABASE_PASSWORD"))
                .load().migrate();
            return;
        }
        SpringApplication.run(Sahara.class, args);
    }
}
