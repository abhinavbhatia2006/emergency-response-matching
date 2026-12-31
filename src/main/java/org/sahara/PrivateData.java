package org.sahara;

import static java.nio.charset.StandardCharsets.UTF_8;
import java.nio.ByteBuffer;
import java.security.*;
import java.sql.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class PrivateData implements ApplicationRunner {
    private final SecureRandom random=new SecureRandom();
    private final SecretKeySpec key;
    private final JdbcTemplate db;

    PrivateData(@Value("${SAHARA_DATA_KEY}") String encoded,JdbcTemplate db) {
        if (!encoded.matches("[a-fA-F0-9]{64}")) throw new IllegalArgumentException("Expected a 32-byte data key in hex");
        key=new SecretKeySpec(HexFormat.of().parseHex(encoded),"AES");
        this.db=db;
    }

    @Override
    public void run(ApplicationArguments args) {
        db.update("INSERT INTO key_check(sealed) VALUES(?) ON CONFLICT DO NOTHING",seal("check","sahara"));
        if (!"sahara".equals(open("check",db.queryForObject("SELECT sealed FROM key_check",String.class))))
            throw new IllegalStateException("Data key mismatch");
    }

    String seal(String binding,String value) {
        try {
            byte[] nonce=new byte[12];
            random.nextBytes(nonce);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,nonce));
            cipher.updateAAD(binding.getBytes(UTF_8));
            byte[] sealed=cipher.doFinal(value.getBytes(UTF_8));
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(12+sealed.length).put(nonce).put(sealed).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot protect data",e);
        }
    }

    String open(String binding,String value) {
        try {
            byte[] sealed=Base64.getDecoder().decode(value);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,sealed,0,12));
            cipher.updateAAD(binding.getBytes(UTF_8));
            return new String(cipher.doFinal(sealed,12,sealed.length-12),UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot read protected data",e);
        }
    }

    String contact(ResultSet row) throws SQLException {
        String value=row.getString("contact");
        return row.getBoolean("protected_contact") ?
            open(row.getString("owner")+":"+row.getString("command_key"),value) : value;
    }

    @Transactional
    @Scheduled(initialDelay=30000,fixedDelay=5000)
    void migrateContacts() {
        record Legacy(long id,String binding,String contact) {}
        var rows=db.query("""
            SELECT id,owner||':'||command_key,contact FROM submissions WHERE NOT protected_contact
            ORDER BY id LIMIT 200 FOR UPDATE SKIP LOCKED
            """,(r,i)->new Legacy(r.getLong(1),r.getString(2),r.getString(3)));
        db.batchUpdate("UPDATE submissions SET contact=?,protected_contact=true WHERE id=?",
            rows,200,(p,row)->{
                p.setString(1,seal(row.binding(),row.contact()));
                p.setLong(2,row.id());
            });
    }
}
