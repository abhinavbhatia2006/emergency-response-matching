package org.sahara;

import static java.nio.charset.StandardCharsets.UTF_8;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class PushGateway {
    private record Identity(String publicKey,PrivateKey signingKey) {}
    private static final Base64.Encoder URL=Base64.getUrlEncoder().withoutPadding();
    private final String contact;
    private final JdbcTemplate db;
    private final PrivateData privacy;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
        .followRedirects(HttpClient.Redirect.NEVER).build();
    private Identity identity;

    PushGateway(@Value("${PUSH_CONTACT:}") String contact,JdbcTemplate db,PrivateData privacy) {
        if (!contact.isEmpty() && !contact.matches("mailto:[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+"))
            throw new IllegalArgumentException("Use a mailto contact for browser notifications");
        this.contact=contact;
        this.db=db;
        this.privacy=privacy;
    }

    boolean enabled() { return !contact.isEmpty(); }

    // Never forward requests to arbitrary URLs supplied by a subscriber.
    static URI validate(String value) {
        try {
            URI uri=URI.create(value);
            String host=uri.getHost();
            String path=uri.getRawPath();
            if ("https".equals(uri.getScheme()) && host!=null && host.equals(uri.getRawAuthority()) &&
                uri.getRawQuery()==null && uri.getRawFragment()==null && path.matches("/[A-Za-z0-9_:/=-]+")) {
                if (host.equals("fcm.googleapis.com") && (path.startsWith("/fcm/send/") || path.startsWith("/wp/"))
                    || host.equals("updates.push.services.mozilla.com") && path.startsWith("/wpush/")
                    || host.equals("web.push.apple.com")) return uri;
            }
        } catch (IllegalArgumentException malformed) {
            // Report only the validation error. An endpoint is a private capability.
        }
        throw new Failure(400,"Unsupported browser notification endpoint.");
    }

    private static void coordinate(byte[] key,int offset,byte[] value) {
        int length=Math.min(32,value.length);
        System.arraycopy(value,value.length-length,key,offset+32-length,length);
    }

    private synchronized Identity identity() {
        if (!enabled()) throw new Failure(503,"Browser delivery is disabled.");
        if (identity!=null) return identity;
        try {
            var generator=KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            var pair=generator.generateKeyPair();
            var point=((ECPublicKey)pair.getPublic()).getW();
            byte[] raw=new byte[65];
            raw[0]=4;
            coordinate(raw,1,point.getAffineX().toByteArray());
            coordinate(raw,33,point.getAffineY().toByteArray());
            db.update("""
                INSERT INTO push_identity(public_key,signing_key) VALUES(?,?) ON CONFLICT DO NOTHING
                """,URL.encodeToString(raw),privacy.seal("vapid",URL.encodeToString(pair.getPrivate().getEncoded())));
            var row=db.queryForMap("SELECT public_key,signing_key FROM push_identity");
            byte[] pk=Base64.getUrlDecoder().decode(privacy.open("vapid",(String)row.get("signing_key")));
            identity=new Identity((String)row.get("public_key"),
                KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(pk)));
            return identity;
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("Cannot initialize browser delivery",unavailable);
        }
    }

    String key() { return enabled()?identity().publicKey():null; }

    // RFC 8292. The empty push contains no submission data or user identifier.
    HttpRequest request(String endpoint) throws GeneralSecurityException {
        var uri=validate(endpoint);
        var keys=identity();
        String claims="""
            {"aud":"https://%s","exp":%d,"sub":"%s"}
            """.formatted(uri.getHost(),Instant.now().plusSeconds(3600).getEpochSecond(),contact);
        String header=URL.encodeToString("{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(UTF_8));
        String unsigned=header+"."+URL.encodeToString(claims.getBytes(UTF_8));
        Signature signature=Signature.getInstance("SHA256withECDSAinP1363Format");
        signature.initSign(keys.signingKey());
        signature.update(unsigned.getBytes(UTF_8));
        String jwt=unsigned+"."+URL.encodeToString(signature.sign());
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8))
            .header("Authorization","vapid t="+jwt+", k="+keys.publicKey())
            .header("TTL","300").header("Topic","sahara-status")
            .POST(HttpRequest.BodyPublishers.noBody()).build();
    }

    int send(String endpoint) throws GeneralSecurityException,InterruptedException,IOException {
        return client.send(request(endpoint),HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
