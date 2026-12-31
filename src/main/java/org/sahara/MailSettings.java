package org.sahara;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.security.SecureRandom;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class MailSettings {
    record Status(boolean available,boolean verified,boolean pending,boolean alerts) {}
    record Address(@NotBlank @Email @Size(max=254) @Pattern(regexp="[^,;<>\\s]+") String email,
                   @NotBlank @Size(max=64) String password) {}
    record Proof(@NotBlank @Size(max=64) String code) {}
    record Preference(@NotNull Boolean alerts) {}
    record Remove(@NotBlank @Size(max=64) String password) {}
    record Forgot(@NotBlank @Size(max=40) String login) {}

    private final MailGateway gateway;
    private final PrivateData privacy;
    private final SecondFactor factor;
    private final JdbcTemplate db;
    private final Records records;
    private final SecureRandom random=new SecureRandom();

    MailSettings(MailGateway gateway,PrivateData privacy,SecondFactor factor,JdbcTemplate db,Records records) {
        this.gateway=gateway;
        this.privacy=privacy;
        this.factor=factor;
        this.db=db;
        this.records=records;
    }

    @GetMapping("/mail")
    boolean available() { return gateway.enabled(); }

    @GetMapping("/account/email")
    Status status(Principal p) {
        return db.query("""
            SELECT address IS NOT NULL,deadline>now(),alerts FROM mail_settings WHERE login=?
            """,(r,i)->new Status(available(),r.getBoolean(1),r.getBoolean(2),r.getBoolean(3)),p.getName())
            .stream().findFirst().orElse(new Status(available(),false,false,false));
    }

    private String code() {
        byte[] bytes=new byte[18];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private void enqueue(String login,String purpose,String token) {
        db.update("DELETE FROM mail_queue WHERE login=? AND purpose=?",login,purpose);
        db.update("""
            INSERT INTO mail_queue(login,purpose,secret,expires_at) VALUES(?,?,?,now()+interval '15 minutes')
            """,login,purpose,privacy.seal(purpose+":"+login,token));
    }

    @PostMapping("/account/email")
    @Transactional
    void start(Principal p,@Valid @RequestBody Address input) {
        if (!available()) throw new Failure(503,"Email is unavailable.");
        String login=p.getName();
        factor.checkPassword(login,input.password());
        Accounts.limit(db,"verification:"+login,2);
        Accounts.limit(db,"recipient:"+Security.digest(input.email().toLowerCase(Locale.ROOT)),3);
        String token=code();
        db.update("""
            INSERT INTO mail_settings(login,pending,proof,deadline) VALUES(?,?,?,now()+interval '15 minutes')
            ON CONFLICT(login) DO UPDATE SET pending=excluded.pending,proof=excluded.proof,deadline=excluded.deadline
            """,login,privacy.seal("email:"+login,input.email()),Security.digest(token));
        enqueue(login,"VERIFY",token);
    }

    @PostMapping("/account/email/confirm")
    @Transactional
    void confirm(Principal p,@Valid @RequestBody Proof input) {
        String login=p.getName();
        if (db.update("""
            UPDATE mail_settings SET address=pending,pending=NULL,deadline=NULL,proof=NULL,alerts=false
            WHERE login=? AND proof=? AND deadline>now()
            """,login,Security.digest(input.code()))!=1) throw new Failure(400,"Invalid or expired email code.");
        db.update("DELETE FROM mail_queue WHERE login=?",login);
        db.update("DELETE FROM recovery WHERE login=?",login);
        records.event(login,"EMAIL_VERIFIED",null,null,"");
    }

    @PostMapping("/account/email/alerts")
    @Transactional
    void preference(Principal p,@Valid @RequestBody Preference input) {
        if (db.update("UPDATE mail_settings SET alerts=? WHERE login=? AND address IS NOT NULL",
                input.alerts(),p.getName())!=1) throw Failure.conflict();
        if (!input.alerts()) db.update("DELETE FROM mail_queue WHERE login=? AND purpose='UPDATE'",p.getName());
    }

    @PostMapping("/account/email/remove")
    @Transactional
    void remove(Principal p,@Valid @RequestBody Remove input) {
        factor.checkPassword(p.getName(),input.password());
        db.update("DELETE FROM mail_settings WHERE login=?",p.getName());
        db.update("DELETE FROM recovery WHERE login=?",p.getName());
        records.event(p.getName(),"EMAIL_REMOVED",null,null,"");
    }

    @PostMapping("/forgot")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    void forgot(@Valid @RequestBody Forgot input) {
        if (!available()) return;
        String login=input.login(), token=code();
        // Do not replace a valid code if this endpoint is called repeatedly.
        if (db.queryForList("SELECT login FROM operators WHERE login=? AND enabled FOR UPDATE",
                String.class,login).isEmpty()) return;
        if (db.queryForList("SELECT login FROM mail_settings WHERE login=? AND address IS NOT NULL FOR UPDATE",
                String.class,login).isEmpty()) return;
        if (db.update("""
            INSERT INTO recovery VALUES(?,?,now()+interval '15 minutes')
            ON CONFLICT(login) DO UPDATE SET digest=excluded.digest,expires_at=excluded.expires_at
            WHERE recovery.expires_at<=now()
            """,login,Security.digest(token))==1) enqueue(login,"RESET",token);
    }
}
