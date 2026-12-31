package org.sahara;

import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
class LiveUpdates {
    private static final class Client {
        final String digest;
        final SseEmitter stream=new SseEmitter(300_000L);
        final AtomicBoolean busy=new AtomicBoolean();
        volatile String seen;
        volatile long lastSent;

        Client(String digest) { this.digest=digest; }
    }

    private final Set<Client> clients=ConcurrentHashMap.newKeySet();
    private final JdbcTemplate db;

    LiveUpdates(JdbcTemplate db,MeterRegistry registry) {
        this.db=db;
        registry.gaugeCollectionSize("sahara.stream.connections",List.of(),clients);
    }

    @GetMapping(value="/api/account/stream",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    synchronized SseEmitter connect(@CookieValue(Security.COOKIE) String token) {
        var c=new Client(Security.digest(token));
        if (clients.size()>=2000 || clients.stream().filter(x->x.digest.equals(c.digest)).count()>=5)
            throw new Failure(429,"Live updates are at capacity. Use refresh.");
        c.stream.onCompletion(()->clients.remove(c));
        c.stream.onTimeout(()->clients.remove(c));
        c.stream.onError(error->clients.remove(c));
        clients.add(c);
        return c.stream;
    }

    // A batched read per replica covers changes committed by any writer. Compare the
    // full visible window because sequence allocation and transaction commit can race.
    @Scheduled(fixedDelay=2000)
    void refresh() {
        if (clients.isEmpty()) return;
        var snapshot=List.copyOf(clients);
        var versions=db.query("""
            SELECT s.digest,ARRAY(SELECT id FROM inbox WHERE login=s.login ORDER BY id DESC LIMIT 25)::text
            FROM sessions s JOIN operators o USING(login)
            WHERE s.digest=ANY(?::text[]) AND s.expires_at>now() AND o.enabled
            """,rows->{
                Map<String,String> result=new HashMap<>();
                while (rows.next()) result.put(rows.getString(1),rows.getString(2));
                return result;
            },(Object)snapshot.stream().map(c->c.digest).distinct().toArray(String[]::new));
        for (Client c:snapshot) {
            String version=versions.get(c.digest);
            if (version==null) {
                clients.remove(c);
                c.stream.complete();
                continue;
            }
            boolean changed=!version.equals(c.seen);
            if (!changed && System.currentTimeMillis()-c.lastSent<15000) continue;
            if (c.busy.compareAndSet(false,true)) Thread.startVirtualThread(()->{
                try {
                    if (changed) c.stream.send(SseEmitter.event().data("refresh"));
                    else c.stream.send(SseEmitter.event().comment("keep-alive"));
                    c.seen=version;
                    c.lastSent=System.currentTimeMillis();
                } catch (IOException | IllegalStateException closed) {
                    clients.remove(c);
                } finally {
                    c.busy.set(false);
                }
            });
        }
    }
}
