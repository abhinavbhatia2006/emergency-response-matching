package org.sahara;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/account/push")
class PushSubscriptions {
    record Status(String key,boolean subscribed) {}
    record Device(@NotBlank @Size(max=2048) String endpoint) {}
    private final PushGateway gateway;
    private final JdbcTemplate db;
    private final PrivateData privacy;

    PushSubscriptions(PushGateway gateway,JdbcTemplate db,PrivateData privacy) {
        this.gateway=gateway;
        this.db=db;
        this.privacy=privacy;
    }

    @GetMapping
    Status status(@CookieValue(Security.COOKIE) String session) {
        return new Status(gateway.key(),db.queryForObject(
            "SELECT EXISTS(SELECT FROM push_devices WHERE session_digest=?)",Boolean.class,Security.digest(session)));
    }

    @PostMapping
    @Transactional
    void subscribe(@CookieValue(Security.COOKIE) String session,@RequestBody @Valid Device input) {
        if (!gateway.enabled()) throw new Failure(503,"Browser delivery is disabled.");
        PushGateway.validate(input.endpoint());
        String fingerprint=Security.digest(input.endpoint());
        String digest=Security.digest(session);
        db.update("DELETE FROM push_devices WHERE session_digest=? OR fingerprint=?",digest,fingerprint);
        if (db.update("""
            INSERT INTO push_devices(session_digest,fingerprint,endpoint)
            SELECT digest,?,? FROM sessions WHERE digest=? AND expires_at>now()
            ON CONFLICT DO NOTHING
            """,fingerprint,privacy.seal("device:"+fingerprint,input.endpoint()),digest)!=1) throw Failure.conflict();
    }

    @DeleteMapping
    void remove(@CookieValue(Security.COOKIE) String session) {
        db.update("DELETE FROM push_devices WHERE session_digest=?",Security.digest(session));
    }
}
