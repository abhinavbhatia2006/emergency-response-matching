package org.relay;

import static org.relay.Model.Role;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class Accounts implements ApplicationRunner {
    record User(String login, Role role, boolean enabled) {}
    record Credentials(@NotBlank @Size(max=40) String login, @NotBlank @Size(max=64) String password) {}
    record NewUser(@NotNull @Pattern(regexp="[a-z][a-z0-9._-]{2,39}") String login,
                   @NotNull @Size(min=14,max=64) String password, @NotNull Role role) {}
    record PasswordChange(@NotBlank @Size(max=64) String current, @NotNull @Size(min=14,max=64) String password) {}
    record Access(@NotNull Boolean enabled) {}

    private final JdbcTemplate db;
    private final BCryptPasswordEncoder encoder;
    private final Records records;
    private final SecureRandom random = new SecureRandom();
    private final String dummyHash;
    private final boolean secure;

    @Value("${relay.admin-password}") private String bootstrap;

    Accounts(JdbcTemplate db, BCryptPasswordEncoder encoder, Records records,
             @Value("${relay.secure-cookies}") boolean secure) {
        this.db = db;
        this.encoder = encoder;
        this.records = records;
        this.secure = secure;
        dummyHash = encoder.encode(UUID.randomUUID().toString());
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (db.queryForObject("SELECT count(*) FROM operators WHERE role='ADMIN'", Long.class) == 0) {
            validate(bootstrap);
            if (db.update("""
                INSERT INTO operators(login,password_hash,role) VALUES('admin',?,'ADMIN')
                ON CONFLICT DO NOTHING
                """, encoder.encode(bootstrap)) == 1) {
                records.event("system","INITIALIZED",null,null,"admin");
            }
        }
        bootstrap = null;
    }

    private void validate(String password) {
        if (password == null || password.isBlank() || password.length()<14 || password.length()>64
                || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new Failure(400, "Use a password of 14 to 64 characters and at most 72 UTF-8 bytes.");
        }
    }

    private User user(String login) {
        return db.queryForObject("SELECT login,role,enabled FROM operators WHERE login=?",
            (r,i) -> new User(r.getString(1), Role.valueOf(r.getString(2)), r.getBoolean(3)), login);
    }

    @GetMapping("/session")
    User me(Principal principal) { return user(principal.getName()); }

    private void limit(String bucket, int maximum) {
        int attempts = db.queryForObject("""
            INSERT INTO login_limits VALUES(?,1,now()+interval '1 minute')
            ON CONFLICT(bucket) DO UPDATE SET
              attempts=CASE WHEN login_limits.reset_at<=now() THEN 1 ELSE login_limits.attempts+1 END,
              reset_at=CASE WHEN login_limits.reset_at<=now() THEN excluded.reset_at ELSE login_limits.reset_at END
            RETURNING attempts
            """, Integer.class, bucket);
        if (attempts>maximum) throw new Failure(429,"Too many attempts. Retry in one minute.");
    }

    private String verify(String login, String password) {
        var rows = db.queryForList("SELECT password_hash FROM operators WHERE login=? AND enabled",
            String.class, login);
        String hash = rows.isEmpty() ? dummyHash : rows.getFirst();
        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72 ||
            !encoder.matches(password,hash) || rows.isEmpty()) {
            throw new Failure(401,"Invalid username or password.");
        }
        return hash;
    }

    @PostMapping("/session")
    User login(@Valid @RequestBody Credentials body, HttpServletRequest req, HttpServletResponse res) {
        limit("ip:"+req.getRemoteAddr(),60);
        limit("user:"+Security.digest(body.login()),10);
        String hash = verify(body.login(),body.password());
        String raw = HexFormat.of().formatHex(random.generateSeed(32));
        int inserted = db.update("""
            INSERT INTO sessions SELECT ?,login,now()+interval '12 hours' FROM operators
            WHERE login=? AND enabled AND password_hash=? FOR SHARE
            """, Security.digest(raw), body.login(), hash);
        if (inserted==0) throw Failure.conflict();
        cookie(res, raw, Duration.ofHours(12));
        return user(body.login());
    }

    private void cookie(HttpServletResponse res, String token, Duration age) {
        res.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(Security.COOKIE, token)
            .secure(secure).httpOnly(true).sameSite("Strict").path("/").maxAge(age).build().toString());
    }

    @DeleteMapping("/session")
    void logout(@CookieValue(Security.COOKIE) String token, HttpServletResponse res) {
        db.update("DELETE FROM sessions WHERE digest=?", Security.digest(token));
        cookie(res,"",Duration.ZERO);
    }

    @PostMapping("/password")
    @Transactional
    void change(Principal p, @Valid @RequestBody PasswordChange input, HttpServletResponse res) {
        validate(input.password());
        String hash = verify(p.getName(),input.current());
        if (db.update("UPDATE operators SET password_hash=? WHERE login=? AND password_hash=?",
                encoder.encode(input.password()),p.getName(),hash)==0) throw Failure.conflict();
        db.update("DELETE FROM sessions WHERE login=?", p.getName());
        records.event(p.getName(),"PASSWORD_CHANGED",null,null,"");
        cookie(res,"",Duration.ZERO);
    }

    @GetMapping("/team")
    List<User> team() {
        return db.query("SELECT login,role,enabled FROM operators ORDER BY login",
            (r,i) -> new User(r.getString(1),Role.valueOf(r.getString(2)),r.getBoolean(3)));
    }

    @PostMapping("/team")
    @Transactional
    User add(Principal p, @Valid @RequestBody NewUser input) {
        return create(p.getName(),input);
    }

    @PostMapping("/register")
    @Transactional
    User register(@Valid @RequestBody NewUser input, HttpServletRequest request) {
        if (input.role()!=Role.PROVIDER && input.role()!=Role.REQUESTER)
            throw new Failure(403,"Only community roles can register.");
        limit("register:"+request.getRemoteAddr(),12);
        if (input.login().equals("admin")) throw new Failure(409,"Username unavailable.");
        return create(input.login(),input);
    }

    private User create(String actor, NewUser input) {
        validate(input.password());
        if (input.login().equals("system") || db.update("""
            INSERT INTO operators(login,password_hash,role) VALUES(?,?,?) ON CONFLICT DO NOTHING
            """, input.login(),encoder.encode(input.password()),input.role().name())==0) {
            throw new Failure(409,"Username unavailable.");
        }
        records.event(actor,"USER_ADDED",null,null,input.login()+" · "+input.role());
        return user(input.login());
    }

    @PostMapping("/team/{login}")
    @Transactional
    User access(Principal p, @PathVariable String login, @Valid @RequestBody Access input) {
        if (p.getName().equals(login)) throw new Failure(409,"You cannot suspend your own account.");
        db.execute("LOCK TABLE operators IN SHARE ROW EXCLUSIVE MODE");
        if (!user(p.getName()).enabled()) throw Failure.conflict();
        if (db.update("UPDATE operators SET enabled=? WHERE login=?",input.enabled(),login)==0)
            throw Failure.missing();
        if (!input.enabled()) {
            db.update("DELETE FROM sessions WHERE login=?",login);
            db.update("""
                WITH paused AS (
                  UPDATE supplies SET active=false,version=version+1 WHERE active AND id IN
                    (SELECT supply_id FROM submissions WHERE owner=? AND supply_id IS NOT NULL)
                  RETURNING id
                )
                INSERT INTO events(actor,action,supply_id,detail)
                  SELECT ?,'PAUSED',id,'Provider suspended' FROM paused
                """,login,p.getName());
        }
        records.event(p.getName(),input.enabled() ? "ENABLED" : "SUSPENDED",null,null,login);
        return user(login);
    }

    @Scheduled(fixedDelay=3600000)
    void expire() {
        db.update("DELETE FROM sessions WHERE expires_at<=now()");
        db.update("DELETE FROM login_limits WHERE reset_at<=now()");
        db.update("DELETE FROM commands WHERE created_at<now()-interval '48 hours'");
    }
}
