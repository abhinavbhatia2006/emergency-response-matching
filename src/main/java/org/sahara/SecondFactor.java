package org.sahara;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.time.Instant;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.apache.commons.codec.binary.Base32;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/account")
class SecondFactor {
    record Password(@NotBlank @Size(max=64) String password) {}
    record Proof(@NotBlank @Size(max=64) String code) {}
    record Disable(@NotBlank @Size(max=64) String password,@Size(max=64) String code) {}
    record Status(boolean enabled,boolean recoveryKey,boolean hasBackup,boolean recovering) {}
    private record Credential(String secret,long lastStep) {}

    private final PrivateData privacy;
    private final Records records;
    private final JdbcTemplate db;
    private final BCryptPasswordEncoder encoder;
    private final SecureRandom random=new SecureRandom();
    private final Base32 base32=Base32.builder().get();

    SecondFactor(PrivateData privacy,Records records,JdbcTemplate db,BCryptPasswordEncoder encoder) {
        this.privacy=privacy;
        this.records=records;
        this.db=db;
        this.encoder=encoder;
    }

    private String randomCode() {
        byte[] bytes=new byte[24];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String lock(String login) {
        return db.queryForList("SELECT password_hash FROM operators WHERE login=? AND enabled FOR UPDATE",
            String.class,login).stream().findFirst().orElseThrow(Failure::conflict);
    }

    void checkPassword(String login,String password) {
        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72 ||
            !encoder.matches(password,lock(login))) throw new Failure(400,"Incorrect password.");
    }

    @GetMapping("/protection")
    Status status(Principal user,@CookieValue(Security.COOKIE) String session) {
        return db.queryForObject("""
            SELECT EXISTS(SELECT FROM authenticators WHERE login=? AND pending_until IS NULL),
                   EXISTS(SELECT FROM reset_keys WHERE login=?),
                   EXISTS(SELECT FROM authenticators WHERE login=? AND backup_hash IS NOT NULL),
                   EXISTS(SELECT FROM sessions WHERE digest=? AND backup_until>now())
            """,(r,i)->new Status(r.getBoolean(1),r.getBoolean(2),r.getBoolean(3),r.getBoolean(4)),
            user.getName(),user.getName(),user.getName(),Security.digest(session));
    }

    @PostMapping("/reset-key")
    @Transactional
    Map<String,String> resetKey(Principal user,@Valid @RequestBody Password input) {
        String login=user.getName();
        checkPassword(login,input.password());
        String code=randomCode();
        db.update("""
            INSERT INTO reset_keys VALUES(?,?) ON CONFLICT(login) DO UPDATE SET digest=excluded.digest
            """,login,Security.digest(code));
        records.event(login,"RESET_KEY_CREATED",null,null,"");
        return Map.of("code",code);
    }

    @PostMapping("/authenticator")
    @Transactional
    Map<String,String> begin(Principal user,@Valid @RequestBody Password input) {
        String login=user.getName();
        checkPassword(login,input.password());
        byte[] seed=new byte[20];
        random.nextBytes(seed);
        String secret=base32.encodeToString(seed);
        if (db.update("""
            INSERT INTO authenticators(login,secret,pending_until) VALUES(?,?,now()+interval '10 minutes')
            ON CONFLICT(login) DO UPDATE SET secret=excluded.secret,pending_until=excluded.pending_until
            WHERE authenticators.pending_until IS NOT NULL
            """,login,privacy.seal("otp:"+login,secret))!=1) throw Failure.conflict();
        return Map.of("secret",secret);
    }

    @PostMapping("/authenticator/confirm")
    @Transactional
    Map<String,String> confirm(Principal user,@Valid @RequestBody Proof input,
                               @CookieValue(Security.COOKIE) String session) {
        String login=user.getName();
        lock(login);
        var credential=find(login,true).orElseThrow(Failure::conflict);
        long step=match(login,credential,input.code());
        if (step<0) throw new Failure(400,"Check the authenticator code and device time.");
        String backup=randomCode();
        db.update("UPDATE authenticators SET pending_until=NULL,last_step=?,backup_hash=? WHERE login=?",
            step,Security.digest(backup),login);
        revokeOthers(login,session);
        records.event(login,"MFA_ENABLED",null,null,"");
        return Map.of("backup",backup);
    }

    @PostMapping("/authenticator/disable")
    @Transactional
    void disable(Principal user,@Valid @RequestBody Disable input,@CookieValue(Security.COOKIE) String session) {
        String login=user.getName();
        checkPassword(login,input.password());
        var credential=find(login,false).orElseThrow(Failure::conflict);
        if (db.update("UPDATE sessions SET backup_until=NULL WHERE digest=? AND login=? AND backup_until>now()",
                Security.digest(session),login)==0) verify(login,credential,input.code());
        db.update("DELETE FROM authenticators WHERE login=?",login);
        revokeOthers(login,session);
        records.event(login,"MFA_DISABLED",null,null,"");
    }

    private void revokeOthers(String login,String session) {
        db.update("DELETE FROM sessions WHERE login=? AND digest<>?",login,Security.digest(session));
    }

    void clearReset(String login) {
        db.update("DELETE FROM reset_keys WHERE login=?",login);
        db.update("DELETE FROM authenticators WHERE login=? AND pending_until IS NOT NULL",login);
    }

    @Transactional
    void start(String login,String hash,String code,String digest) {
        if (!hash.equals(lock(login))) throw Failure.conflict();
        boolean backup=find(login,false).map(c->verify(login,c,code)).orElse(false);
        db.update("""
            INSERT INTO sessions(digest,login,expires_at,backup_until)
            VALUES(?,?,now()+interval '12 hours',CASE WHEN ? THEN now()+interval '10 minutes' END)
            """,digest,login,backup);
    }

    private Optional<Credential> find(String login,boolean pending) {
        return db.query("SELECT secret,last_step FROM authenticators WHERE login=? AND pending_until "+
            (pending?">now()":"IS NULL")+" FOR UPDATE",
            (r,i)->new Credential(r.getString(1),r.getLong(2)),login).stream().findFirst();
    }

    private boolean verify(String login,Credential c,String code) {
        if (code!=null && !code.isBlank()) {
            long step=match(login,c,code);
            if (step>=0) {
                db.update("UPDATE authenticators SET last_step=? WHERE login=?",step,login);
                return false;
            }
            if (db.update("UPDATE authenticators SET backup_hash=NULL WHERE login=? AND backup_hash=?",
                    login,Security.digest(code))==1) {
                records.event(login,"MFA_BACKUP_USED",null,null,"");
                return true;
            }
        }
        throw new Failure(401,"Enter a fresh authenticator code or your unused backup code.");
    }

    // RFC 6238 with the standard six-digit authenticator profile and a one-step clock tolerance.
    private long match(String login,Credential c,String entered) {
        if (!entered.matches("[0-9]{6}")) return -1;
        try {
            Mac mac=Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(base32.decode(privacy.open("otp:"+login,c.secret())),"HmacSHA1"));
            long now=Instant.now().getEpochSecond()/30;
            for(long step=now+1;step>=now-1 && step>c.lastStep();step--) {
                byte[] h=mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
                int n=ByteBuffer.wrap(h,h[h.length-1]&15,4).getInt() & Integer.MAX_VALUE;
                if (n%1000000==Integer.parseInt(entered)) return step;
            }
            return -1;
        } catch(GeneralSecurityException ex) {
            throw new IllegalStateException("Authenticator verification unavailable",ex);
        }
    }
}
