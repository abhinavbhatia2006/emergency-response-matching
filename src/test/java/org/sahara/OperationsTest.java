package org.sahara;

import static org.junit.jupiter.api.Assertions.*;
import static org.sahara.Model.*;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
    "SAHARA_DATA_KEY=0a1b2c3d4e5f60718293a4b5c6d7e8f9112233445566778899aabbccddeeff00",
    "SAHARA_METRICS_TOKEN=local-test-scrape-token-00000000000000",
    "PUSH_CONTACT=mailto:testing@example.invalid","sahara.push.delay=3600000",
    "sahara.mail.delay=3600000","SAHARA_SMTP_HOST=",
    "sahara.matching.enabled=false", "sahara.secure-cookies=false",
    "sahara.admin-password=test-password-3928",
    "spring.datasource.url=${TEST_DATABASE_URL:jdbc:postgresql://127.0.0.1:54987/sahara_test}",
    "spring.datasource.username=${TEST_DATABASE_USER:sahara}",
    "spring.datasource.password=${TEST_DATABASE_PASSWORD:local-validation-only}"
})
class OperationsTest {
    static class TestMail extends MailGateway {
        volatile boolean fail;
        final List<String> codes=new CopyOnWriteArrayList<>();

        TestMail(org.springframework.core.env.Environment env) { super(env); }
        @Override boolean enabled() { return true; }
        @Override void send(String recipient,String purpose,String code) {
            assertEquals("test@example.invalid",recipient);
            if (fail) throw new IllegalStateException("Mail offline");
            codes.add(purpose+":"+code);
        }
    }

    @org.springframework.boot.test.context.TestConfiguration
    static class Transport {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        TestMail testMail(org.springframework.core.env.Environment env) { return new TestMail(env); }
    }

    @Autowired TestMail mail;
    @Autowired MailDelivery delivery;
    @Autowired PushDelivery push;
    @Autowired PushGateway pushGateway;
    @Autowired Operations ops;
    @Autowired Matcher matcher;
    @Autowired Records records;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder encoder;
    @Value("${local.server.port}") int port;

    static final String ADMIN = "admin";
    static final Location BASE = new Location("Central", 28.6, 77.2);

    @BeforeEach
    void reset() {
        assertEquals("sahara_test",db.queryForObject("SELECT current_database()",String.class));
        mail.codes.clear();
        mail.fail=false;
        db.execute("TRUNCATE request_routes, push_devices, push_queue, inbox, mail_settings, mail_queue, authenticators, reset_keys, allocations, recovery, submissions, events, exclusions, commands, match_queue, requests, supplies, sessions, login_limits");
    }

    Job request(int quantity, Priority priority) {
        return ops.intake(ADMIN, UUID.randomUUID(), new Intake(Item.MEAL,"North",BASE,quantity,20,priority));
    }

    Supply stock(double lon, int total) {
        return ops.offer(ADMIN, UUID.randomUUID(), new Offer(Item.MEAL,"Depot",
            new Location("Warehouse",28.6,lon),total));
    }

    Job change(Job job, Action action) {
        return ops.transition(ADMIN,job.id(),new Transition(job.version(), action, "Confirmed"));
    }

    @Test
    void nearestAdequateStockOnlyAndReviewBeforeDelivery() {
        stock(77.2,1);
        stock(78,50);
        ops.offer(ADMIN,UUID.randomUUID(),new Offer(Item.BLANKET,"Blankets",BASE,10));
        var far = stock(77.29,8);
        var near = stock(77.21,8);
        var job = request(4,Priority.NORMAL);
        assertEquals(Matcher.Outcome.RESERVED,matcher.one());
        var matched = records.job(job.id(),false);
        assertEquals(near.id(), matched.supplyId());
        assertTrue(matched.distanceM()>950 && matched.distanceM()<1000);
        assertThrows(Failure.class, () -> change(job,Action.CANCEL));
        assertThrows(Failure.class, () -> change(matched,Action.DELIVER));
        change(matched,Action.RELEASE);
        assertEquals(0,records.supply(near.id()).reserved());
        matcher.one();
        var alternate = records.job(job.id(),false);
        assertEquals(far.id(),alternate.supplyId());
        var dispatched = change(alternate,Action.DISPATCH);
        assertThrows(Failure.class, () -> change(dispatched,Action.CANCEL));
        assertEquals(State.DELIVERED, change(dispatched,Action.DELIVER).state());
        assertEquals(4,records.supply(far.id()).delivered());
        assertEquals(0,records.supply(far.id()).reserved());
        assertEquals(6,records.events(Long.MAX_VALUE,job.id(),null,10).size());
        assertEquals(1,records.summary().deliveredToday());
    }

    @Test
    void waitingWakesOnStockAndCancellationReturnsCapacity() {
        var first = request(3,Priority.NORMAL);
        var urgent = request(3,Priority.URGENT);
        matcher.one();
        matcher.one();
        assertEquals(Matcher.Outcome.EMPTY,matcher.one());
        var site = stock(77.2,3);
        assertEquals(Matcher.Outcome.RESERVED,matcher.one());
        assertEquals(State.RESERVED, records.job(urgent.id(),false).state());
        assertEquals(Matcher.Outcome.DEFERRED,matcher.one());
        assertThrows(Failure.class,()->ops.adjust(ADMIN,site.id(),new Adjustment(1L,true,2)));
        change(records.job(urgent.id(),false),Action.CANCEL);
        assertEquals(Matcher.Outcome.RESERVED,matcher.one());
        assertEquals(site.id(),records.job(first.id(),false).supplyId());
    }

    @Test
    void dashboardLinksReturnOnlyRecordsBehindTheirCounts() {
        var old=request(1,Priority.NORMAL);
        request(1,Priority.NORMAL);
        db.update("UPDATE requests SET created_at=now()-interval '20 minutes' WHERE id=?",old.id());
        var late=records.jobs(Long.MAX_VALUE,null,null,null,Window.OVERDUE,10);
        assertEquals(1,late.size());
        assertEquals(records.summary().overdue(),late.size());
        assertEquals(old.id(),late.getFirst().id());
        stock(77.2,5);
        matcher.one();
        matcher.one();
        db.update("UPDATE requests SET updated_at=now()-interval '31 minutes' WHERE id=?",old.id());
        assertEquals(1,records.jobs(Long.MAX_VALUE,null,null,null,Window.STALE,10).size());
        assertEquals(1,records.summary().stale());
        assertEquals(0,records.jobs(Long.MAX_VALUE,null,null,null,Window.TODAY,10).size());
    }

    @Test
    void confirmedReturnReopensRequestWithoutDoubleCounting() {
        var supply=stock(77.2,10);
        var job=request(5,Priority.HIGH);
        matcher.one();
        var reserved=records.job(job.id(),false);
        assertThrows(Failure.class,()->change(reserved,Action.RETURN));
        var transit=change(reserved,Action.DISPATCH);
        assertThrows(Failure.class,()->ops.transition(ADMIN,job.id(),new Transition(transit.version(),Action.RETURN,"")));
        var reopened=change(transit,Action.RETURN);
        assertEquals(State.WAITING,reopened.state());
        assertThrows(Failure.class,()->change(transit,Action.RETURN));
        assertEquals(0,records.supply(supply.id()).reserved());
        assertEquals(0,records.supply(supply.id()).delivered());
        assertEquals(Matcher.Outcome.DEFERRED,matcher.one());
    }

    @Test
    void pausedOrDistantSitesStayIneligible() {
        var supply = stock(77.2,10);
        stock(79,10);
        ops.adjust(ADMIN,supply.id(),new Adjustment(0L,false,10));
        var job = request(1,Priority.HIGH);
        assertEquals(Matcher.Outcome.DEFERRED,matcher.one());
        change(job,Action.CANCEL);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM match_queue",Integer.class));
    }

    @Test
    void internationalDateLineUsesShortArc() {
        var east = new Location("Island",0.0,179.99);
        var west = new Location("Port",0.0,-179.99);
        ops.offer(ADMIN,UUID.randomUUID(),new Offer(Item.MEAL,"Ferry",east,10));
        var job = ops.intake(ADMIN,UUID.randomUUID(),new Intake(Item.MEAL,"Island",west,1,3,Priority.NORMAL));
        matcher.one();
        assertEquals(2224,records.job(job.id(),false).distanceM(),5);
    }

    @Test
    void rollbackLeavesNoPartialReservation() {
        var site = stock(77.2,10);
        var job = request(2,Priority.URGENT);
        tx.executeWithoutResult(status -> {
            matcher.one();
            status.setRollbackOnly();
        });
        assertEquals(State.WAITING,records.job(job.id(),false).state());
        assertEquals(0,records.supply(site.id()).reserved());
        assertEquals(1,records.events(Long.MAX_VALUE,job.id(),null,10).size());
        assertEquals(Matcher.Outcome.RESERVED,matcher.one());
    }

    @Test
    void simultaneousRetriesCreateOneRequest() throws Exception {
        var input = new Intake(Item.MEAL,"Camp",BASE,5,10,Priority.NORMAL);
        var key = UUID.randomUUID();
        try (var pool = Executors.newFixedThreadPool(8)) {
            var futures = IntStream.range(0,20).mapToObj(i -> pool.submit(
                () -> ops.intake(ADMIN,key,input).id())).toList();
            for (var f : futures) assertEquals(futures.getFirst().get(),f.get());
        }
        assertEquals(1,records.summary().waiting());
        assertThrows(Failure.class,()->ops.offer(ADMIN,key,new Offer(Item.MEAL,"Camp",BASE,1)));
    }

    @Test
    void workersNeverOverbook() throws Exception {
        var site = stock(77.2,7);
        for (int i=0;i<40;i++) request(1,Priority.NORMAL);
        try (var pool = Executors.newFixedThreadPool(12)) {
            var tasks = IntStream.range(0,48).mapToObj(i -> pool.submit(() -> matcher.one())).toList();
            for (var f : tasks) f.get();
        }
        db.update("UPDATE match_queue SET due_at=now()");
        while (matcher.one()!=Matcher.Outcome.EMPTY) { /* drain deferred contention */ }
        assertEquals(7,records.supply(site.id()).reserved());
        assertEquals(7,records.summary().reserved());
        assertEquals(33,records.summary().waiting());
    }

    final HttpClient client = HttpClient.newHttpClient();
    @Autowired Community community;
    @Autowired Accounts accounts;
    @Autowired Telemetry telemetry;

    @Test
    void dueWorkCanBeMonitoredWithoutConsumingJobs() {
        request(1,Priority.NORMAL);
        telemetry.refresh();
        assertEquals(Matcher.Outcome.DEFERRED,matcher.one());
        telemetry.refresh();
    }

    @Test
    void recoveryIsSingleUseAndRevokesSessions() {
        db.update("DELETE FROM operators WHERE login='recoverme'");
        db.update("INSERT INTO operators VALUES ('recoverme','unused','REQUESTER')");
        db.update("INSERT INTO sessions VALUES('active','recoverme',now()+interval '1 hour')");
        String first=accounts.issue(()->ADMIN,"recoverme").get("code");
        String code=accounts.issue(()->ADMIN,"recoverme").get("code");
        var valid=new Accounts.Recovery("recoverme",code,"temporary-test-pass");
        assertThrows(Failure.class,()->accounts.recover(new Accounts.Recovery("recoverme",first,valid.password())));
        accounts.recover(valid);
        assertThrows(Failure.class,()->accounts.recover(valid));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM sessions",Integer.class));
        assertTrue(encoder.matches(valid.password(),db.queryForObject(
            "SELECT password_hash FROM operators WHERE login='recoverme'",String.class)));
    }
    @Autowired Coverage coverage;

    @Test
    void coverageRespectsBoundsFiltersAndCapacity() {
        stock(77.2,2);
        stock(79,4);
        request(2,Priority.NORMAL);
        assertEquals(2,coverage.coverage(77,78,28,29,Item.MEAL).size());
        assertTrue(coverage.coverage(77,78,28,29,Item.BLANKET).isEmpty());
        matcher.one();
        assertEquals(1,coverage.coverage(77,78,28,29,null).size());
        assertThrows(Failure.class,()->coverage.coverage(78,77,28,29,null));
    }

    @Test
    void approvalIsAtomicAndProvidersCannotControlOtherStock() throws Exception {
        db.update("DELETE FROM operators WHERE login IN ('owner','otheruser')");
        db.update("INSERT INTO operators VALUES ('owner','unused','PROVIDER'),('otheruser','unused','PROVIDER')");
        UUID key = UUID.randomUUID();
        var input = new Community.Submission<>(new Offer(Item.MEAL,"Station",BASE,50),"contact");
        var receipt = community.offer(()->"owner",key,input);
        assertEquals(receipt,community.offer(()->"owner",key,input));
        assertEquals(0,records.summary().availableSites());
        assertTrue(community.mine(()->"otheruser",Long.MAX_VALUE).isEmpty());
        var approval = new Community.Decision(true,"Confirmed");
        try (var pool=Executors.newFixedThreadPool(4)) {
            var tasks=IntStream.range(0,4).mapToObj(i->pool.submit(()->{
                try { community.review(()->ADMIN,receipt.id(),approval); return 1; }
                catch(Failure ex){ assertEquals(409,ex.status);return 0; }
            })).toList();
            int accepted=0;
            for (var task:tasks) accepted+=task.get();
            assertEquals(1,accepted);
        }
        assertEquals(1,records.summary().availableSites());
        var card = community.mine(()->"owner",Long.MAX_VALUE).getFirst();
        var update = new Adjustment(0L,true,10);
        assertThrows(Failure.class,()->community.adjust(()->"owner",card.supplyId(),new Adjustment(0L,true,51)));
        assertThrows(Failure.class,()->community.adjust(()->"otheruser",card.supplyId(),update));
        community.adjust(()->"owner",card.supplyId(),update);
        request(1,Priority.NORMAL);
        matcher.one();
        assertEquals(1,community.pickups(()->"owner",Long.MAX_VALUE).size());
        assertEquals(0,community.pickups(()->"otheruser",Long.MAX_VALUE).size());
    }

    @Test
    void communityCannotEscalateOrReadOperations() throws Exception {
        db.update("DELETE FROM operators WHERE login='guestaccount'");
        String signup = """
            {"login":"guestaccount","password":"test-password-3928","role":"REQUESTER"}
            """;
        assertEquals(403,call("register",signup.replace("REQUESTER","ADMIN"),true).statusCode());
        assertEquals(200,call("register",signup,true).statusCode());
        var auth=call("session",signup.replace(",\"role\":\"REQUESTER\"",""),true);
        cookie=auth.headers().firstValue("set-cookie").orElseThrow().split(";")[0];
        for (var path:List.of("requests","supplies","team","summary","events","coverage","review","operations/deliveries","mine/supplies/pickups"))
            assertEquals(403,call(path,null,false).statusCode(),path);
        assertEquals(403,call("team/deliveries/MAIL/retry","{}",true).statusCode());
        assertEquals(403,call("mine/supplies","{}",true).statusCode());
        assertEquals(200,call("mine",null,false).statusCode());
        String request = """
            {"contact":"meeting point","body":{"item":"MEAL","label":"Lunch","location":
              {"site":"Port","lat":1,"lon":1},"quantity":2,"radiusKm":5,"priority":"HIGH"}}
            """;
        assertEquals(400,call("mine/requests",request.replace("\"lat\":1","\"lat\":100"),true).statusCode());
        assertEquals(200,call("mine/requests",request,true).statusCode());
        var card=community.pending(0).getFirst();
        assertEquals(0,records.summary().waiting());
        community.review(()->ADMIN,card.id(),new Community.Decision(true,"Confirmed"));
        var approved=community.mine(()->"guestaccount",Long.MAX_VALUE).getFirst();
        assertEquals(1,records.summary().waiting());
        assertThrows(Failure.class,()->community.withdraw(()->"guestaccount",card.id()));
        community.cancel(()->"guestaccount",approved.requestId(),new Community.Cancel(0L,"Resolved"));
        assertEquals(0,records.summary().waiting());
    }
    String cookie = "";

    HttpResponse<String> call(String path, String json, boolean header) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path));
        if (header) builder.header("X-Sahara","1");
        if (!cookie.isEmpty()) builder.header("Cookie",cookie);
        if (json!=null) builder.header("Content-Type","application/json")
            .header("Idempotency-Key",UUID.randomUUID().toString()).POST(HttpRequest.BodyPublishers.ofString(json));
        return client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void httpPermissionsValidationAndRevocation() throws Exception {
        assertEquals(401,call("summary",null,false).statusCode());
        db.update("UPDATE operators SET password_hash=? WHERE login='admin'",encoder.encode("test-password-3928"));
        String credentials = """
            {"login":"admin","password":"test-password-3928"}
            """;
        assertEquals(403,call("session",credentials,false).statusCode());
        var session = call("session",credentials,true);
        assertEquals(200,session.statusCode(),session.body());
        cookie = session.headers().firstValue("set-cookie").orElseThrow().split(";")[0];
        String adminCookie = cookie;
        assertEquals(200,call("summary",null,false).statusCode());
        assertEquals(400,call("requests?limit=999",null,false).statusCode());
        assertEquals(400,call("requests","{}",true).statusCode());
        db.update("DELETE FROM operators WHERE login='watcher'");
        assertEquals(200,call("team","""
            {"login":"watcher","password":"test-password-3928","role":"OBSERVER"}
            """,true).statusCode());
        var observer = call("session",credentials.replace("admin","watcher"),true);
        cookie = observer.headers().firstValue("set-cookie").orElseThrow().split(";")[0];
        String viewerCookie = cookie;
        assertEquals(200,call("requests",null,false).statusCode());
        assertEquals(403,call("requests","{}",true).statusCode());
        assertEquals(403,call("team",null,false).statusCode());
        cookie = adminCookie;
        assertEquals(200,call("team/watcher","{\"enabled\":false}",true).statusCode());
        cookie = viewerCookie;
        assertEquals(401,call("summary",null,false).statusCode());
    }


    @Test
    void repeatedDatabaseFaultIsIsolatedAndCanBeRetried() throws Exception {
        var site=stock(77.2,9);
        var bad=request(3,Priority.URGENT);
        request(2,Priority.NORMAL);
        db.execute("ALTER TABLE events ADD CONSTRAINT fault CHECK (action!='RESERVED' OR request_id<>"+bad.id()+")");
        try {
            assertEquals("RETRY",matcher.one().name());
            assertEquals(0,records.supply(site.id()).reserved());
            assertEquals(Matcher.Outcome.RESERVED,matcher.one());
            for (int i=2;i<=5;i++) {
                db.update("UPDATE match_queue SET due_at=now()");
                assertEquals(i==5?"QUARANTINED":"RETRY",matcher.one().name());
            }
            assertEquals(2,records.supply(site.id()).reserved());
            stock(77.2,10);
            assertEquals(Matcher.Outcome.EMPTY,matcher.one());
        } finally {
            db.execute("ALTER TABLE events DROP CONSTRAINT fault");
        }
        signIn();
        assertTrue(call("operations/blocked",null,false).body().contains("\"requestId\":"+bad.id()));
        String path="operations/blocked/"+bad.id()+"/retry";
        assertEquals(200,call(path,"{}",true).statusCode());
        assertEquals(409,call(path,"{}",true).statusCode());
        assertEquals(Matcher.Outcome.RESERVED,matcher.one());
    }

    void signIn() throws Exception {
        db.update("UPDATE operators SET password_hash=? WHERE login='admin'",encoder.encode("test-password-3928"));
        var auth=call("session","{\"login\":\"admin\",\"password\":\"test-password-3928\"}",true);
        cookie=auth.headers().firstValue("set-cookie").orElseThrow().split(";")[0];
    }

    @Test
    void inventoryShortageNeverQuarantinesAndDemandReportHasNoIdentifiers() throws Exception {
        var waiting=request(8,Priority.URGENT);
        for(int i=0;i<8;i++) {
            db.update("UPDATE match_queue SET due_at=now()");
            assertEquals(Matcher.Outcome.DEFERRED,matcher.one());
        }
        signIn();
        var report=call("operations/demand?days=7",null,false);
        assertEquals(200,report.statusCode());
        assertTrue(report.body().contains("\"units\":8"));
        assertFalse(report.body().contains(waiting.label()));
        assertEquals(400,call("operations/demand?days=400",null,false).statusCode());
        assertEquals("[]",call("operations/blocked",null,false).body());
    }


    @Test
    void splitReservationBalancesEverySourceAndRejectsPausedDispatch() throws Exception {
        var a=stock(77.2,2);
        var b=stock(77.21,3);
        var job=request(5,Priority.NORMAL);
        assertEquals(Matcher.Outcome.RESERVED,matcher.one());
        var held=records.job(job.id(),false);
        assertEquals(2,records.supply(a.id()).reserved());
        assertEquals(3,records.supply(b.id()).reserved());
        signIn();
        var parts=call("requests/"+job.id()+"/allocations?version="+held.version(),null,false);
        assertEquals(200,parts.statusCode());
        assertTrue(parts.body().contains("\"quantity\":3"));
        ops.adjust(ADMIN,b.id(),new Adjustment(1L,false,3));
        assertThrows(Failure.class,()->change(held,Action.DISPATCH));
        ops.adjust(ADMIN,b.id(),new Adjustment(2L,true,3));
        var sent=change(held,Action.DISPATCH);
        assertEquals(409,call("requests/"+job.id()+"/allocations?version="+held.version(),null,false).statusCode());
        change(sent,Action.DELIVER);
        assertEquals(2,records.supply(a.id()).delivered());
        assertEquals(3,records.supply(b.id()).delivered());
        assertEquals(0,records.supply(b.id()).reserved());
    }

    @Test
    void splitReturnExcludesBothSourcesAndNeverHoldsAPartialOrder() {
        var a=stock(77.2,2);
        var job=request(5,Priority.NORMAL);
        assertEquals(Matcher.Outcome.DEFERRED,matcher.one());
        assertEquals(0,records.supply(a.id()).reserved());
        var b=stock(77.21,3);
        assertEquals(Matcher.Outcome.RESERVED,matcher.one());
        change(change(records.job(job.id(),false),Action.DISPATCH),Action.RETURN);
        assertEquals(0,records.supply(a.id()).reserved());
        assertEquals(0,records.supply(b.id()).reserved());
        assertEquals(Matcher.Outcome.DEFERRED,matcher.one());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM exclusions",Integer.class));
    }

    @Test
    void concurrentBundlesNeverExceedEitherSource() throws Exception {
        var a=stock(77.2,3);
        var b=stock(77.21,3);
        for(int i=0;i<12;i++) request(5,Priority.NORMAL);
        try(var pool=Executors.newFixedThreadPool(8)) {
            var jobs=IntStream.range(0,12).mapToObj(i->pool.submit(()->matcher.one())).toList();
            for(var f:jobs) f.get();
        }
        db.update("UPDATE match_queue SET due_at=now()");
        while(matcher.one()!=Matcher.Outcome.EMPTY) { /* drain skipped rows */ }
        assertEquals(1,records.summary().reserved());
        assertEquals(5,records.supply(a.id()).reserved()+records.supply(b.id()).reserved());
    }

    @Test
    void dispatcherCanReprioritizeOnlyWaitingWorkWithAuditReason() throws Exception {
        var low=request(1,Priority.NORMAL);
        var now=request(1,Priority.NORMAL);
        signIn();
        String path="requests/"+now.id()+"/priority";
        String body="{\"version\":0,\"priority\":\"URGENT\",\"reason\":\"Verified change\"}";
        assertEquals(200,call(path,body,true).statusCode());
        assertEquals(409,call(path,body,true).statusCode());
        stock(77.2,1);
        matcher.one();
        assertEquals(State.RESERVED,records.job(now.id(),false).state());
        assertEquals(State.WAITING,records.job(low.id(),false).state());
    }


    @Test
    void splitHandoffsKeepPrivatePickupsSeparateAndJournalEverySource() {
        db.update("DELETE FROM operators WHERE login='lotowner'");
        db.update("INSERT INTO operators VALUES ('lotowner','unused','PROVIDER')");
        for (int i=0;i<2;i++) {
            var offer=community.offer(()->"lotowner",UUID.randomUUID(),new Community.Submission<>(
                new Offer(Item.MEAL,"Lot "+i,BASE,3),"private"));
            community.review(()->ADMIN,offer.id(),new Community.Decision(true,"Verified"));
        }
        var job=request(5,Priority.HIGH);
        matcher.one();
        var pickups=community.pickups(()->"lotowner",Long.MAX_VALUE);
        assertEquals(2,pickups.size());
        assertEquals(5,pickups.stream().mapToInt(Community.Pickup::quantity).sum());
        assertEquals(List.of(pickups.getLast()),community.pickups(()->"lotowner",pickups.getFirst().pickupId()));
        change(records.job(job.id(),false),Action.RELEASE);
        for(var pickup:pickups) {
            assertEquals("RELEASED",records.events(Long.MAX_VALUE,null,pickup.supplyId(),5).getFirst().action());
        }
    }

    @Test
    void passengerGroupsStayTogetherAndFiveStopsAreNeverReserved() {
        for(int i=0;i<5;i++) {
            stock(77.2,1);
            ops.offer(ADMIN,UUID.randomUUID(),new Offer(Item.PASSENGER_SEAT,"Van",BASE,1));
        }
        request(5,Priority.NORMAL);
        ops.intake(ADMIN,UUID.randomUUID(),new Intake(Item.PASSENGER_SEAT,"Party",BASE,2,5,Priority.NORMAL));
        assertEquals(Matcher.Outcome.DEFERRED,matcher.one());
        assertEquals(Matcher.Outcome.DEFERRED,matcher.one());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM allocations",Integer.class));
    }


    @Test
    void authSetupAndSingleUseBackupProtectTheAccount() throws Exception {
        signIn();
        var setup=call("account/authenticator","{\"password\":\"test-password-3928\"}",true);
        assertEquals(200,setup.statusCode());
        var json=new tools.jackson.databind.ObjectMapper();
        String seed=json.readTree(setup.body()).get("secret").asString();
        assertFalse(db.queryForObject("SELECT secret FROM authenticators WHERE login='admin'",String.class).contains(seed));
        String otp=authCode(seed,System.currentTimeMillis()/30000);
        var confirm=call("account/authenticator/confirm","{\"code\":\""+otp+"\"}",true);
        assertEquals(200,confirm.statusCode());
        var backup=json.readTree(confirm.body()).get("backup").asString();
        String login="{\"login\":\"admin\",\"password\":\"test-password-3928\"";
        assertEquals(401,call("session",login+"}",true).statusCode());
        assertEquals(401,call("session",login+",\"code\":\""+otp+"\"}",true).statusCode());
        String fallback=login+",\"code\":\""+backup+"\"}";
        var viaBackup=call("session",fallback,true);
        assertEquals(200,viaBackup.statusCode());
        assertEquals(401,call("session",fallback,true).statusCode());
        assertEquals(401,call("session",login+"}",true).statusCode());
        cookie=viaBackup.headers().firstValue("set-cookie").orElseThrow().split(";")[0];
        assertEquals(200,call("account/authenticator/disable","{\"password\":\"test-password-3928\"}",true).statusCode());
        assertEquals(200,call("session",login+"}",true).statusCode());
    }

    @Test
    void offlinePasswordRecoveryKeyIsSingleUseAndRevokesOldSessions() throws Exception {
        signIn();
        var key=call("account/reset-key","{\"password\":\"test-password-3928\"}",true);
        String code=new tools.jackson.databind.ObjectMapper().readTree(key.body()).get("code").asString();
        String request="{\"login\":\"admin\",\"password\":\"test-password-3928\",\"code\":\""+code+"\"}";
        assertEquals(200,call("recover",request,true).statusCode());
        assertEquals(400,call("recover",request,true).statusCode());
        assertEquals(401,call("summary",null,false).statusCode());
    }

    private String authCode(String seed,long step) throws Exception {
        byte[] key=new byte[20];
        for(int i=0;i<160;i++) {
            int v="ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(seed.charAt(i/5));
            key[i/8]|=(byte)(((v>>(4-i%5))&1)<<(7-i%8));
        }
        var mac=javax.crypto.Mac.getInstance("HmacSHA1");
        mac.init(new javax.crypto.spec.SecretKeySpec(key,"HmacSHA1"));
        var bytes=mac.doFinal(java.nio.ByteBuffer.allocate(8).putLong(step).array());
        int value=java.nio.ByteBuffer.wrap(bytes,bytes[19]&15,4).getInt() & 0x7fffffff;
        return String.format(Locale.ROOT,"%06d",value%1000000);
    }

    @Test
    void callbackIsEncryptedAndIdempotent() {
        db.update("INSERT INTO operators VALUES ('privateowner','unused','PROVIDER') ON CONFLICT DO NOTHING");
        var body=new Community.Submission<>(new Offer(Item.MEAL,"Depot",BASE,9),"private phone");
        var key=UUID.randomUUID();
        var receipt=community.offer(()->"privateowner",key,body);
        assertFalse(db.queryForObject("SELECT contact FROM submissions WHERE id=?",String.class,receipt.id()).contains("private phone"));
        assertEquals(receipt,community.offer(()->"privateowner",key,body));
        assertEquals("private phone",community.mine(()->"privateowner",Long.MAX_VALUE).getFirst().contact());
    }


    @Test
    void requesterOnlySeesOwnCommittedUpdates() throws Exception {
        String user="inboxtest";
        db.update("DELETE FROM operators WHERE login=?",user);
        String login="{\"login\":\"inboxtest\",\"password\":\"test-password-3928\"";
        assertEquals(200,call("register",login+",\"role\":\"REQUESTER\"}",true).statusCode());
        var auth=call("session",login+"}",true);
        cookie=auth.headers().firstValue("set-cookie").orElseThrow().split(";")[0];
        var receipt=community.request(()->user,UUID.randomUUID(),new Community.Submission<>(
            new Intake(Item.MEAL,"Private label",BASE,2,10,Priority.NORMAL),"private phone"));
        var decision=new Community.Decision(true,"Internal note");
        tx.executeWithoutResult(status->{
            community.review(()->ADMIN,receipt.id(),decision);
            status.setRollbackOnly();
        });
        var empty=call("account/updates",null,false);
        assertEquals(200,empty.statusCode());
        assertEquals("[]",empty.body());
        community.review(()->ADMIN,receipt.id(),decision);
        stock(77.2,4);
        matcher.one();
        String activity=call("account/updates",null,false).body();
        assertTrue(activity.contains("APPROVED") && activity.contains("RESERVED"));
        assertFalse(activity.contains("private phone") || activity.contains("Private label") || activity.contains("Internal note"));
        signIn();
        assertEquals("[]",call("account/updates",null,false).body());
    }

    @Test
    void resetRequestDoesNotDiscloseAccountExistence() throws Exception {
        var known=call("forgot","{\"login\":\"admin\"}",true);
        var unknown=call("forgot","{\"login\":\"not-a-user\"}",true);
        assertEquals(202,known.statusCode());
        assertEquals(known.statusCode(),unknown.statusCode());
        assertEquals(known.body(),unknown.body());
    }


    private void startEmail() throws Exception {
        signIn();
        assertEquals(200,call("account/email","""
            {"email":"test@example.invalid","password":"test-password-3928"}
            """,true).statusCode());
        assertFalse(db.queryForObject("SELECT pending FROM mail_settings",String.class).contains("test@"));
    }

    @Test
    void verifiedEmailRecoversOnceUnderConcurrentDelivery() throws Exception {
        startEmail();
        String forgot="{\"login\":\"admin\"}";
        call("forgot",forgot,true);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM recovery",Integer.class));
        assertTrue(delivery.deliverOne());
        String confirm="{\"code\":\""+mail.codes.getFirst().substring("VERIFY:".length())+"\"}";
        assertEquals(200,call("account/email/confirm",confirm,true).statusCode());
        assertEquals(400,call("account/email/confirm",confirm,true).statusCode());
        for (int i=0;i<3;i++) assertEquals(202,call("forgot",forgot,true).statusCode());
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var results=pool.invokeAll(Collections.nCopies(8,(Callable<Boolean>)delivery::deliverOne));
            int sent=0;
            for(var result:results) if (result.get()) sent++;
            assertEquals(1,sent);
        }
        assertEquals(2,mail.codes.size());
        assertTrue(mail.codes.getLast().startsWith("RESET:"));
        String code=mail.codes.getLast().substring("RESET:".length());
        String reset="{\"login\":\"admin\",\"password\":\"test-password-3928\",\"code\":\""+code+"\"}";
        assertEquals(200,call("recover",reset,true).statusCode());
        assertEquals(401,call("session",null,false).statusCode());
        assertEquals(400,call("recover",reset,true).statusCode());
    }

    @Test
    void mailOutageBacksOffParksAndExpires() throws Exception {
        startEmail();
        mail.fail=true;
        for (int i=0;i<5;i++) {
            assertTrue(delivery.deliverOne());
            assertFalse(delivery.deliverOne());
            db.update("UPDATE mail_queue SET due_at=now()");
        }
        assertTrue(db.queryForObject("SELECT parked FROM mail_queue",Boolean.class));
        mail.fail=false;
        assertFalse(delivery.deliverOne());
        db.update("UPDATE mail_queue SET expires_at=now()");
        delivery.expire();
        assertEquals(0,db.queryForObject("SELECT count(*) FROM mail_queue",Integer.class));
    }

    @Test
    void liveStreamSendsHintsAndClosesOnRevocation() throws Exception {
        signIn();
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/account/stream"))
            .header("Cookie",cookie).timeout(java.time.Duration.ofSeconds(10)).build();
        var response=client.send(req,HttpResponse.BodyHandlers.ofLines());
        assertEquals(200,response.statusCode());
        try (var lines=response.body()) {
            var iterator=lines.filter(line->line.startsWith("data:")).iterator();
            assertEquals("data:refresh",iterator.next());
            db.update("DELETE FROM sessions WHERE login='admin'");
            assertFalse(CompletableFuture.supplyAsync(iterator::hasNext).get(10,TimeUnit.SECONDS));
        }
    }


    @Test
    void alertsRequireOptInAndCanBeWithdrawnBeforeDelivery() throws Exception {
        startEmail();
        assertTrue(delivery.deliverOne());
        String code=mail.codes.getFirst().substring("VERIFY:".length());
        assertEquals(200,call("account/email/confirm","{\"code\":\""+code+"\"}",true).statusCode());
        var receipt=community.request(()->ADMIN,UUID.randomUUID(),new Community.Submission<>(
            new Intake(Item.MEAL,"Private label",BASE,2,10,Priority.NORMAL),"private phone"));
        community.review(()->ADMIN,receipt.id(),new Community.Decision(true,"Verified"));
        assertFalse(delivery.deliverOne());
        assertEquals(200,call("account/email/alerts","{\"alerts\":true}",true).statusCode());
        stock(77.2,1);
        stock(77.21,1);
        matcher.one();
        assertEquals(1,db.queryForObject("SELECT count(*) FROM inbox WHERE action='RESERVED'",Integer.class));
        assertTrue(delivery.deliverOne());
        assertEquals("UPDATE:null",mail.codes.getLast());
        var job=records.job(db.queryForObject("SELECT request_id FROM submissions",Long.class),false);
        change(job,Action.DISPATCH);
        assertEquals(1,db.queryForObject("SELECT count(*) FROM mail_queue",Integer.class));
        assertEquals(200,call("account/email/alerts","{\"alerts\":false}",true).statusCode());
        assertFalse(delivery.deliverOne());
    }

    @Test
    void smtpRefusesPlaintextTransport() throws Exception {
        var env=new org.springframework.mock.env.MockEnvironment();
        assertFalse(new MailGateway(env).enabled());
        try(var server=new java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(5000);
            env.setProperty("SAHARA_SMTP_HOST","127.0.0.1");
            env.setProperty("SAHARA_SMTP_PORT",""+server.getLocalPort());
            env.setProperty("SAHARA_MAIL_FROM","sender@example.invalid");
            var gateway=new MailGateway(env);
            var sent=CompletableFuture.runAsync(()->assertThrows(org.springframework.mail.MailException.class,
                ()->gateway.send("test@example.invalid","RESET","private code")));
            try(var socket=server.accept()) {
                socket.setSoTimeout(5000);
                var writer=new java.io.PrintWriter(socket.getOutputStream(),true);
                var reader=new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream()));
                writer.println("220 localhost ESMTP\r");
                assertTrue(reader.readLine().startsWith("EHLO"));
                writer.println("250 localhost\r");
                String next=reader.readLine();
                assertTrue(next==null || next.equals("QUIT"));
                if (next!=null) writer.println("221 bye\r");
            }
            sent.get(10,TimeUnit.SECONDS);
        }
    }


    private HttpResponse<String> scrape(String path,String token) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .header("Authorization","Bearer "+token).build();
        return client.send(request,HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void metricsTokenCannotAccessUserEndpoints() throws Exception {
        String token="local-test-scrape-token-00000000000000";
        assertEquals(401,scrape("/actuator/prometheus","invalid").statusCode());
        assertEquals(401,scrape("/api/session",token).statusCode());
        assertEquals(401,scrape("/api/team",token).statusCode());
        var metrics=scrape("/actuator/prometheus",token);
        assertEquals(200,metrics.statusCode());
        for (String name:List.of("sahara_queue_ready","sahara_mail_parked","sahara_telemetry_timestamp_seconds"))
            assertTrue(metrics.body().contains(name),name);
        assertFalse(metrics.body().contains(token));
    }

    @Test
    void previousSchemaPreservesActiveReservationsAndProtectsLegacyContacts() throws Exception {
        var source=new org.springframework.jdbc.datasource.SingleConnectionDataSource(
            Objects.requireNonNull(db.getDataSource()).getConnection(),true);
        var old=new JdbcTemplate(source);
        String schema="upgrade_"+UUID.randomUUID().toString().replace("-","");
        try {
            old.execute("CREATE SCHEMA "+schema);
            old.execute("SET search_path TO "+schema+",public");
            org.flywaydb.core.Flyway.configure().dataSource(source).schemas(schema).target("4").load().migrate();
            assertEquals(schema,old.queryForObject("SELECT current_schema()",String.class));
            old.update("INSERT INTO operators VALUES ('older','unused','REQUESTER')");
            old.update("""
                INSERT INTO supplies(item,label,site,position,total,reserved)
                VALUES('MEAL','old stock','A','POINT(77 25)'::geography,5,3)
                """);
            old.update("""
                INSERT INTO requests(item,label,site,position,quantity,radius_km,priority,state,supply_id,distance_m)
                VALUES('MEAL','old request','B','POINT(77 25)'::geography,3,2,'NORMAL','RESERVED',1,0)
                """);
            old.update("""
                INSERT INTO submissions(owner,command_key,kind,body,contact,decision,request_id)
                VALUES('older',gen_random_uuid(),'REQUEST','{}','sample callback','APPROVED',1)
                """);
            var upgrade=org.flywaydb.core.Flyway.configure().dataSource(source).schemas(schema).load();
            upgrade.migrate();
            assertEquals(0,upgrade.migrate().migrationsExecuted);
            assertEquals(schema,old.queryForObject("SELECT current_schema()",String.class));
            assertEquals(3,old.queryForObject("SELECT quantity FROM allocations WHERE request_id=1 AND supply_id=1",Integer.class));
            var privateData=new PrivateData("01".repeat(32),old);
            privateData.run(null);
            privateData.migrateContacts();
            privateData.migrateContacts();
            assertEquals("sample callback",old.queryForObject("SELECT * FROM submissions WHERE protected_contact",
                (row,i)->privateData.contact(row)));
            assertThrows(IllegalStateException.class,()->new PrivateData("02".repeat(32),old).run(null));
        } finally {
            old.execute("RESET search_path");
            old.execute("DROP SCHEMA "+schema+" CASCADE");
            source.destroy();
        }
    }


    @Test
    void stockCutoffIsCheckedAtIntakeMatchingAndDispatch() throws Exception {
        signIn();
        String offer="""
            {"label":"Today","item":"MEAL","total":5,"location":{"site":"A","lat":28.6,"lon":77.2},"expiresAt":"%s"}
            """;
        assertEquals(400,call("supplies",offer.formatted("2020-01-01T00:00:00Z"),true).statusCode());
        assertEquals(200,call("supplies",offer.formatted("2099-01-01T00:00:00Z"),true).statusCode());
        var first=request(2,Priority.HIGH);
        assertEquals(Matcher.Outcome.RESERVED,matcher.one());
        db.update("UPDATE supplies SET expires_at=now()-interval '1 second'");
        assertEquals(0,records.summary().availableSites());
        assertEquals("[]",call("supplies?available=true",null,false).body());
        var held=records.job(first.id(),false);
        assertThrows(Failure.class,()->change(held,Action.DISPATCH));
        change(held,Action.RELEASE);
        request(1,Priority.URGENT);
        assertEquals(Matcher.Outcome.DEFERRED,matcher.one());
        assertEquals(0,db.queryForObject("SELECT reserved FROM supplies",Integer.class));
    }


    @Test
    void contractCoversIntakeAndRejectsUnsupportedClients() throws Exception {
        assertEquals(401,call("openapi",null,false).statusCode());
        signIn();
        var contract=call("openapi",null,false);
        assertEquals(200,contract.statusCode());
        var spec=new tools.jackson.databind.ObjectMapper().readTree(contract.body());
        assertEquals("1.0.0",spec.at("/info/version").asString());
        assertTrue(spec.at("/paths/~1api~1requests/post/requestBody").isObject());
        assertTrue(spec.at("/paths/~1api~1requests~1{id}~1allocations/get").isObject());
        assertTrue(spec.at("/components/securitySchemes/session").isObject());
        assertTrue(spec.at("/components/schemas/Offer/properties/expiresAt").isObject());
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/session"))
            .header("Cookie",cookie).header("Sahara-API-Version","99").build();
        assertEquals(406,client.send(req,HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals("1",call("session",null,false).headers().firstValue("Sahara-API-Version").orElseThrow());
    }


    @Test
    void productionEnrollmentAppliesOnlyToPrivilegedAccountsWithoutAFactor() {
        for (Role role:Role.values()) {
            assertEquals(Set.of(Role.ADMIN,Role.DISPATCHER).contains(role),Security.enroll(true,role.name(),false));
            assertFalse(Security.enroll(true,role.name(),true));
            assertFalse(Security.enroll(false,role.name(),false));
        }
    }


    @Test
    void responseCorrelationAndDashboardCoalescing() throws Exception {
        signIn();
        var summary=call("summary",null,false);
        assertTrue(summary.headers().firstValue("X-Trace-Id").orElse("").matches("[a-f0-9]{32}"));
        assertEquals(200,call("summary",null,false).statusCode());
        var metrics=scrape("/actuator/prometheus","local-test-scrape-token-00000000000000");
        assertTrue(metrics.body().contains("sahara_summary_cache_hits_total"));
        request(1,Priority.NORMAL);
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        while (!call("summary",null,false).body().contains("\"waiting\":1")) {
            if (System.nanoTime()>until) fail("Stale summary after refresh interval");
            Thread.sleep(100);
        }
    }


    @Test
    void pushIsPrivateOptInAndRevokedWithTheSession() throws Exception {
        String path="account/push";
        assertEquals(401,call(path,null,false).statusCode());
        signIn();
        var config=call(path,null,false);
        assertEquals(200,config.statusCode());
        var data=new tools.jackson.databind.ObjectMapper().readTree(config.body());
        assertFalse(data.get("subscribed").asBoolean());
        assertEquals(65,Base64.getUrlDecoder().decode(data.get("key").asString()).length);
        for(String endpoint:List.of("https://example.invalid/token","http://fcm.googleapis.com/fcm/send/test",
                "https://fcm.googleapis.com@localhost/fcm/send/test","https://fcm.googleapis.com:444/fcm/send/test"))
            assertEquals(400,call(path,"{\"endpoint\":\""+endpoint+"\"}",true).statusCode());
        var body="{\"endpoint\":\"https://fcm.googleapis.com/fcm/send/synthetic-endpoint\"}";
        assertEquals(200,call(path,body,true).statusCode());
        assertFalse(db.queryForObject("SELECT endpoint FROM push_devices",String.class).contains("synthetic"));
        var receipt=community.request(()->ADMIN,UUID.randomUUID(),new Community.Submission<>(
            new Intake(Item.MEAL,"Private label",BASE,2,10,Priority.NORMAL),"private phone"));
        community.review(()->ADMIN,receipt.id(),new Community.Decision(false,"Unavailable"));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM push_queue",Integer.class));
        var claim=push.lease();
        assertNotNull(claim);
        assertNull(push.lease());
        push.complete(claim,503);
        assertNull(push.lease());
        db.update("UPDATE push_queue SET due_at=now()");
        push.complete(push.lease(),410);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM push_devices",Integer.class));
        assertEquals(200,call(path,body,true).statusCode());
        tx.executeWithoutResult(status->db.update("INSERT INTO push_queue(device_id) SELECT id FROM push_devices"));
        db.update("DELETE FROM sessions");
        assertEquals(0,db.queryForObject("SELECT count(*) FROM push_queue",Integer.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM push_devices",Integer.class));
    }


    @Test
    void browserDeliverySignsAnEmptyMessageWithoutContactingAProvider() throws Exception {
        var req=pushGateway.request("https://updates.push.services.mozilla.com/wpush/v2/test");
        assertEquals(0,req.bodyPublisher().orElseThrow().contentLength());
        String header=req.headers().firstValue("Authorization").orElseThrow();
        String[] jwt=header.substring(8,header.indexOf(",")).split("\\.");
        var decoder=Base64.getUrlDecoder();
        var publicKey=decoder.decode(pushGateway.key());
        var params=java.security.AlgorithmParameters.getInstance("EC");
        params.init(new java.security.spec.ECGenParameterSpec("secp256r1"));
        var point=new java.security.spec.ECPoint(new java.math.BigInteger(1,publicKey,1,32),
            new java.math.BigInteger(1,publicKey,33,32));
        var spec=new java.security.spec.ECPublicKeySpec(point,params.getParameterSpec(java.security.spec.ECParameterSpec.class));
        var verifier=java.security.Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(java.security.KeyFactory.getInstance("EC").generatePublic(spec));
        verifier.update((jwt[0]+"."+jwt[1]).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        assertTrue(verifier.verify(decoder.decode(jwt[2])));
        assertEquals("https://updates.push.services.mozilla.com",new tools.jackson.databind.ObjectMapper()
            .readTree(decoder.decode(jwt[1])).get("aud").asString());
    }


    @Test
    void independentDeliveriesPreserveTotalsRetryAndRequireConsent() throws Exception {
        String user="deliveries";
        db.update("DELETE FROM operators WHERE login=?",user);
        String login="{\"login\":\"deliveries\",\"password\":\"test-password-3928\"";
        assertEquals(200,call("register",login+",\"role\":\"REQUESTER\"}",true).statusCode());
        cookie=call("session",login+"}",true).headers().firstValue("set-cookie").orElseThrow().split(";")[0];
        String payload="""
            {"body":{"item":"MEAL","quantity":7,"radiusKm":10,"priority":"NORMAL","label":"Meals",
                     "location":{"site":"A","lat":28.6,"lon":77.2}},"contact":"private"}
            """;
        String path="mine/requests/deliveries?count=3";
        assertEquals(400,call(path,payload.replace("MEAL","BED_NIGHT"),true).statusCode());
        assertEquals(400,call(path,payload.replace("MEAL","PASSENGER_SEAT"),true).statusCode());
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path))
            .header("Cookie",cookie).header("X-Sahara","1").header("Content-Type","application/json")
            .header("Idempotency-Key",UUID.randomUUID().toString()).POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        var response=client.send(req,HttpResponse.BodyHandlers.ofString());
        assertEquals(200,response.statusCode());
        assertEquals(response.body(),client.send(req,HttpResponse.BodyHandlers.ofString()).body());
        var cards=community.mine(()->user,Long.MAX_VALUE);
        assertEquals(3,cards.size());
        for (var card:cards) community.review(()->ADMIN,card.id(),new Community.Decision(true,"Ready"));
        assertEquals(7,db.queryForObject("SELECT sum(quantity) FROM requests",Integer.class));
        stock(77.2,3);
        for (int i=0;i<3;i++) matcher.one();
        assertEquals(1,records.summary().reserved());
        assertEquals(2,records.summary().waiting());
    }

    @Test
    void trustedTravelTimesRankEligibleInventoryAndExpire() throws Exception {
        var near=stock(77.2,10);
        var fast=stock(77.25,10);
        var far=stock(80,10);
        signIn();
        String body="""
            {"item":"MEAL","quantity":1,"radiusKm":10,"priority":"NORMAL","label":"Meals",
             "location":{"site":"A","lat":28.6,"lon":77.2},
             "routes":[{"supplyId":%d,"minutes":24},{"supplyId":%d,"minutes":7}]}
            """;
        assertEquals(400,call("requests",body.formatted(near.id(),far.id()),true).statusCode());
        assertEquals(0,records.summary().waiting());
        assertEquals(200,call("requests",body.formatted(near.id(),fast.id()),true).statusCode());
        matcher.one();
        assertEquals(1,records.supply(fast.id()).reserved());
        assertEquals(200,call("requests",body.formatted(near.id(),fast.id()),true).statusCode());
        db.update("UPDATE request_routes SET valid_until=now()");
        matcher.one();
        assertEquals(1,records.supply(near.id()).reserved());
    }


    @Test
    void independentSubmissionsRollBackWhenPendingLimitIsReached() {
        db.update("INSERT INTO operators VALUES('pendinglimit','unused','REQUESTER') ON CONFLICT DO NOTHING");
        var body=new Community.Submission<>(new Intake(Item.MEAL,"Bundle",BASE,7,15,Priority.HIGH),"private");
        for (int i=0;i<19;i++) community.request(()->"pendinglimit",UUID.randomUUID(),body);
        Failure failure=assertThrows(Failure.class,()->community.deliveries(()->"pendinglimit",UUID.randomUUID(),3,body));
        assertEquals(429,failure.status);
        assertEquals(19,community.mine(()->"pendinglimit",Long.MAX_VALUE).size());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM submissions WHERE delivery_group IS NOT NULL",Integer.class));
    }

    @Test
    void deliverySizingConservesEveryUnit() {
        for(int count=2;count<=4;count++) for(int total=count;total<=10000;total+=13) {
            var parts=DeliveryPlan.divide(new Intake(Item.MEAL,"Check",BASE,total,10,Priority.HIGH),count);
            assertEquals(total,parts.stream().mapToInt(Intake::quantity).sum());
            assertEquals(count,parts.size());
            assertTrue(parts.getLast().quantity()>0);
            assertTrue(parts.getFirst().quantity()-parts.getLast().quantity()<=1);
        }
    }


    @Test
    void priorityLanesReachPastTheBacklogAndAgeWithoutPreemption() {
        stock(77.2,2);
        var older=request(1,Priority.NORMAL);
        for (int i=0;i<130;i++) request(1,Priority.NORMAL);
        var promoted=request(1,Priority.NORMAL);
        ops.reprioritize(ADMIN,promoted.id(),new Api.PriorityChange(0L,Priority.URGENT,"Confirmed"));
        db.update("UPDATE requests SET created_at=now()-interval '40 minutes' WHERE id=?",older.id());
        matcher.one();
        assertEquals(State.RESERVED,records.job(older.id(),false).state());
        matcher.one();
        assertEquals(State.RESERVED,records.job(promoted.id(),false).state());
    }

    @Test
    void swapOnlyCommitsACompleteAlternativeBeforeDispatch() throws Exception {
        signIn();
        var original=stock(77.2,4);
        var job=request(4,Priority.HIGH);
        matcher.one();
        var part=stock(77.22,3);
        String path="requests/"+job.id();
        String swap="{\"version\":1,\"action\":\"SWAP\",\"reason\":\"Access blocked\"}";
        assertEquals(409,call(path,swap,true).statusCode());
        assertEquals(4,records.supply(original.id()).reserved());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM exclusions",Integer.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM match_queue",Integer.class));
        stock(77.24,1);
        assertEquals(400,call(path,swap.replace("Access blocked"," "),true).statusCode());
        assertEquals(200,call(path,swap,true).statusCode());
        assertEquals(409,call(path,swap,true).statusCode());
        var after=records.job(job.id(),false);
        assertEquals(State.RESERVED,after.state());
        assertEquals(2,records.parts(after.id(),after.version()).size());
        assertEquals(3,records.supply(part.id()).reserved());
        assertEquals(0,records.supply(original.id()).reserved());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM events WHERE action='SWAPPED' AND actor='admin'",Integer.class));
        var dispatched=change(after,Action.DISPATCH);
        assertEquals(409,call(path,swap.replace(":1,",":"+dispatched.version()+","),true).statusCode());
        assertEquals(State.DISPATCHED,records.job(job.id(),false).state());
    }


    @Test
    void latePushResponsesCannotInvalidateAnotherWorkersLease() throws Exception {
        signIn();
        String body="{\"endpoint\":\"https://fcm.googleapis.com/fcm/send/lease-test\"}";
        assertEquals(200,call("account/push",body,true).statusCode());
        db.update("INSERT INTO push_queue(device_id) SELECT id FROM push_devices");
        var late=push.lease();
        db.update("UPDATE push_queue SET due_at=now()");
        var owner=push.lease();
        push.complete(late,410);
        assertEquals(1,db.queryForObject("SELECT count(*) FROM push_devices",Integer.class));
        push.complete(owner,202);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM push_queue",Integer.class));
        push.complete(owner,410);
        assertEquals(1,db.queryForObject("SELECT count(*) FROM push_devices",Integer.class));
    }

    @Test
    void deliveryRecoveryIsBoundedAuditedAndCannotReplayExpiredJobs() throws Exception {
        startEmail();
        db.update("UPDATE mail_queue SET attempts=5,parked=true");
        db.update("""
            INSERT INTO mail_queue(login,purpose,expires_at,parked,attempts)
            SELECT 'admin','UPDATE',now()+interval '1 hour',true,5 FROM generate_series(1,54)
            """);
        db.update("INSERT INTO mail_queue(login,purpose,expires_at,parked,attempts) VALUES('admin','UPDATE',now(),true,5)");
        var response=call("operations/deliveries",null,false);
        assertEquals(200,response.statusCode());
        assertFalse(response.body().contains("admin"));
        assertTrue(response.body().contains("\"retryable\":55"));
        String path="team/deliveries/MAIL/retry";
        assertEquals(400,call(path,"{}",true).statusCode());
        String reason="{\"reason\":\"Provider restored\"}";
        assertEquals("50",call(path,reason,true).body());
        assertEquals("5",call(path,reason,true).body());
        db.update("UPDATE mail_queue SET attempts=5,parked=true");
        assertEquals("0",call(path,reason,true).body());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM events WHERE action='DELIVERY_RETRIED'",Integer.class));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM mail_queue WHERE parked AND expires_at<=now()",Integer.class));
    }

    @Test
    void pushRetryNeverReusesAnEarlierLease() throws Exception {
        signIn();
        String body="{\"endpoint\":\"https://fcm.googleapis.com/fcm/send/replay-test\"}";
        assertEquals(200,call("account/push",body,true).statusCode());
        db.update("INSERT INTO push_queue(device_id) SELECT id FROM push_devices");
        var original=push.lease();
        db.update("UPDATE push_queue SET attempts=5,due_at=now()-interval '1 minute'");
        assertEquals("1",call("team/deliveries/PUSH/retry","{\"reason\":\"Provider recovered\"}",true).body());
        var fresh=push.lease();
        push.complete(original,200);
        assertEquals(1,db.queryForObject("SELECT count(*) FROM push_queue",Integer.class));
        push.complete(fresh,202);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM push_queue",Integer.class));
    }

    @Test
    void submissionBudgetCountsNewWorkAcrossWithdrawalsButAllowsReplays() {
        var form=new Community.Submission<>(new Intake(Item.MEAL,"Meals",BASE,1,10,Priority.NORMAL),"Desk");
        UUID key=UUID.randomUUID();
        var first=community.request(()->ADMIN,key,form);
        for (int i=1;i<30;i++) {
            var copy=community.request(()->ADMIN,UUID.randomUUID(),form);
            community.withdraw(()->ADMIN,copy.id());
        }
        assertEquals(first,community.request(()->ADMIN,key,form));
        assertEquals(429,assertThrows(Failure.class,()->community.request(()->ADMIN,UUID.randomUUID(),form)).status);
        db.update("UPDATE login_limits SET reset_at=now()");
        assertNotNull(community.request(()->ADMIN,UUID.randomUUID(),form));
    }


    @Autowired org.springframework.boot.health.actuate.endpoint.HealthEndpoint health;

    @Test
    void aReadOnlyConnectionCannotPassWriterReadiness() {
        assertEquals("UP",health.healthForPath("readiness").getStatus().getCode());
        tx.executeWithoutResult(status->{
            db.execute("SET TRANSACTION READ ONLY");
            assertEquals("DOWN",health.healthForPath("readiness").getStatus().getCode());
            assertEquals("UP",health.healthForPath("liveness").getStatus().getCode());
        });
        assertEquals("UP",health.healthForPath("readiness").getStatus().getCode());
    }

    @Test
    void poolExhaustionShedsSessionReadsAndRecoversWithoutRestart() throws Exception {
        signIn();
        var pool=Objects.requireNonNull(db.getDataSource()).unwrap(com.zaxxer.hikari.HikariDataSource.class);
        var held=new ArrayList<java.sql.Connection>();
        try {
            for (int i=0;i<pool.getMaximumPoolSize();i++) held.add(pool.getConnection());
            var response=call("session",null,false);
            assertEquals(503,response.statusCode());
            assertTrue(response.headers().firstValue("retry-after").isPresent());
            assertFalse(response.body().contains("jdbc"));
            assertEquals(200,scrape("/actuator/health/liveness","unused").statusCode());
            assertEquals(503,call("forgot","{\"login\":\"unknown\"}",true).statusCode());
        } finally {
            for (var connection:held) connection.close();
        }
        assertEquals(200,call("session",null,false).statusCode());
    }
}
