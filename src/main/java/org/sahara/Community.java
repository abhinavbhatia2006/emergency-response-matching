package org.sahara;

import static org.sahara.Model.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api")
class Community {
    record Submission<T extends Form>(@NotNull @Valid T body, @NotBlank @Size(max=100) String contact) {}
    record Receipt(long id) {}
    record Decision(@NotNull Boolean approve, @NotBlank @Size(max=200) String note,
                    @Size(max=8) List<@NotNull @Valid Route> routes) {
        Decision(Boolean approve,String note) { this(approve,note,null); }
    }
    record Card(long id, String kind, String owner, String contact, Object body, String decision,
                String note, Instant createdAt, Long requestId, Long supplyId, String state,
                Long version, Integer total, Integer reserved, Integer delivered, Boolean active) {}
    record Pickup(long pickupId, long id, long supplyId, Item item, int quantity, State state) {}
    record Cancel(@NotNull @PositiveOrZero Long version, @NotBlank @Size(max=200) String reason) {}

    private static final String SELECT = """
        SELECT c.*,r.state,coalesce(r.version,s.version) version,s.total,s.reserved,s.delivered,s.active AND (s.expires_at IS NULL OR s.expires_at>now()) AS active
          FROM submissions c LEFT JOIN requests r ON c.request_id=r.id LEFT JOIN supplies s ON c.supply_id=s.id
        """;

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Operations ops;
    private final Records records;
    private final Inbox inbox;
    private final PrivateData privacy;

    Community(JdbcTemplate db, ObjectMapper json, Operations ops, Records records, PrivateData privacy, Inbox inbox) {
        this.inbox=inbox;
        this.privacy=privacy;
        this.db = db;
        this.json = json;
        this.ops = ops;
        this.records = records;
    }

    private RowMapper<Card> mapper() {
        return (r,i) -> {
            String kind = r.getString("kind");
            String raw = r.getString("body");
            Object body = kind.equals("REQUEST") ? json.readValue(raw,Intake.class) : json.readValue(raw,Offer.class);
            return new Card(r.getLong("id"),kind,r.getString("owner"),privacy.contact(r),body,
                r.getString("decision"),r.getString("note"),r.getTimestamp("created_at").toInstant(),
                r.getObject("request_id",Long.class),r.getObject("supply_id",Long.class),r.getString("state"),
                r.getObject("version",Long.class),r.getObject("total",Integer.class),
                r.getObject("reserved",Integer.class),r.getObject("delivered",Integer.class),
                r.getObject("active",Boolean.class));
        };
    }

    @GetMapping("/mine")
    List<Card> mine(Principal p,@RequestParam(defaultValue="9223372036854775807") long before) {
        return db.query(SELECT+" WHERE c.owner=? AND c.id<? ORDER BY c.id DESC LIMIT 26",
            mapper(),p.getName(),before);
    }

    @GetMapping("/mine/supplies/pickups")
    List<Pickup> pickups(Principal p,@RequestParam(defaultValue="9223372036854775807") long before) {
        return db.query("""
            SELECT a.id,r.id,a.supply_id,r.item,a.quantity,r.state FROM allocations a
            JOIN requests r ON r.id=a.request_id JOIN submissions c ON a.supply_id=c.supply_id
            WHERE c.owner=? AND r.state IN ('RESERVED','DISPATCHED') AND a.id<?
            ORDER BY a.id DESC LIMIT 26
            """, (r,i)->new Pickup(r.getLong(1),r.getLong(2),r.getLong(3),Item.valueOf(r.getString(4)),
                r.getInt(5),State.valueOf(r.getString(6))),p.getName(),before);

    }

    @PostMapping("/mine/requests")
    @Transactional
    Receipt request(Principal p,@RequestHeader("Idempotency-Key") UUID key,
                    @Valid @RequestBody Submission<Intake> input) {
        return submit(p.getName(),key,"REQUEST",input);
    }

    @PostMapping("/mine/requests/deliveries")
    @Transactional
    List<Receipt> deliveries(Principal p,@RequestHeader("Idempotency-Key") UUID key,
                             @RequestParam @Min(2) @Max(4) int count,
                             @Valid @RequestBody Submission<Intake> input) {
        var orders=DeliveryPlan.divide(input.body(),count);
        var receipts=new ArrayList<Receipt>();
        for (int i=0;i<orders.size();i++) {
            UUID partKey=i==0?key:DeliveryPlan.memberKey(key,i);
            receipts.add(submit(p.getName(),partKey,"REQUEST",new Submission<>(orders.get(i),input.contact()),key));
        }
        return receipts;
    }

    @PostMapping("/mine/supplies")
    @Transactional
    Receipt offer(Principal p,@RequestHeader("Idempotency-Key") UUID key,
                  @Valid @RequestBody Submission<Offer> input) {
        return submit(p.getName(),key,"SUPPLY",input);
    }

    private Receipt submit(String owner, UUID key, String kind, Submission<?> input) {
        return submit(owner,key,kind,input,null);
    }

    private Receipt submit(String owner,UUID key,String kind,Submission<?> input,UUID group) {
        if (input.body() instanceof Intake intake && intake.routes()!=null)
            throw new Failure(400,"Only dispatch staff can enter travel estimates.");
        if (db.queryForList("SELECT login FROM operators WHERE login=? AND enabled FOR UPDATE",
                String.class,owner).isEmpty()) throw Failure.conflict();
        String payload = json.writeValueAsString(input.body());
        var prior = db.query("""
            SELECT id,owner,command_key,contact,protected_contact,body=?::jsonb AND kind=? AND delivery_group IS NOT DISTINCT FROM ?::uuid AS same FROM submissions
            WHERE owner=? AND command_key=?
            """, (r,i)->{
                if (!r.getBoolean("same") || !privacy.contact(r).equals(input.contact().strip())) throw Failure.conflict();
                return new Receipt(r.getLong(1));
            },payload,kind,group,owner,key);
        if (!prior.isEmpty()) return prior.getFirst();
        if (input.body() instanceof Offer offer) offer.checkCutoff();
        if (db.queryForObject("SELECT count(*) FROM submissions WHERE owner=? AND decision='PENDING'",
                Long.class,owner)>=20) throw new Failure(429,"Wait for review of existing submissions.");
        Accounts.limit(db,"submission:"+owner,30);
        long id = db.queryForObject("""
            INSERT INTO submissions(owner,command_key,kind,body,contact,protected_contact,delivery_group)
            VALUES(?,?,?,?::jsonb,?,true,?) RETURNING id
            """,Long.class,owner,key,kind,payload,privacy.seal(owner+":"+key,input.contact().strip()),group);
        records.event(owner,"SUBMITTED",null,null,"Review #"+id);
        return new Receipt(id);
    }

    @GetMapping("/review")
    List<Card> pending(@RequestParam(defaultValue="0") long after) {
        return db.query(SELECT+" WHERE c.decision='PENDING' AND c.id>? ORDER BY c.id LIMIT 26",mapper(),after);
    }

    @GetMapping("/review/contact")
    List<Card> contact(@RequestParam(required=false) Long request,@RequestParam(required=false) Long supply) {
        if ((request==null)==(supply==null)) throw new Failure(400,"Choose one record.");
        return db.query(SELECT+(request!=null?" WHERE c.request_id=?":" WHERE c.supply_id=?"),
            mapper(),request!=null?request:supply);
    }

    @PostMapping("/review/{id}")
    @Transactional
    void review(Principal p,@PathVariable long id,@Valid @RequestBody Decision input) {
        Card card = db.query(SELECT+" WHERE c.id=? FOR UPDATE OF c",mapper(),id)
            .stream().findFirst().orElseThrow(Failure::missing);
        if (!card.decision().equals("PENDING")) throw Failure.conflict();
        Long request = null, supply = null;
        if (input.routes()!=null && (!input.approve() || !(card.body() instanceof Intake)))
            throw new Failure(400,"Travel estimates require an approved request.");
        if (input.approve()) {
            if (!db.queryForObject("SELECT enabled FROM operators WHERE login=? FOR SHARE",
                    Boolean.class,card.owner())) throw new Failure(409,"This account is suspended.");
            if (card.body() instanceof Intake intake) request = ops.intake(p.getName(),UUID.randomUUID(),
                new Intake(intake.item(),intake.label(),intake.location(),intake.quantity(),
                    intake.radiusKm(),intake.priority(),input.routes())).id();
            else supply = ops.offer(p.getName(),UUID.randomUUID(),(Offer)card.body()).id();
        }
        String result = input.approve()?"APPROVED":"DECLINED";
        db.update("""
            UPDATE submissions SET decision=?,decided_by=?,decided_at=now(),note=?,request_id=?,supply_id=? WHERE id=?
            """,result,p.getName(),input.note().strip(),request,supply,id);
        inbox.publish(result,id,null,List.of());
        records.event(p.getName(),result,request,supply,"Review #"+id);
    }

    @PostMapping("/mine/{id}/withdraw")
    @Transactional
    void withdraw(Principal p,@PathVariable long id) {
        if (db.update("""
            UPDATE submissions SET decision='WITHDRAWN',decided_by=owner,decided_at=now()
            WHERE owner=? AND id=? AND decision='PENDING'
            """,p.getName(),id)==0) throw Failure.conflict();
        records.event(p.getName(),"WITHDRAWN",null,null,"Review #"+id);
    }

    @PostMapping("/mine/requests/{id}/cancel")
    @Transactional
    void cancel(Principal p,@PathVariable long id,@Valid @RequestBody Cancel input) {
        checkOwner("request_id",p.getName(),id);
        ops.transition(p.getName(),id,new Transition(input.version(),Action.CANCEL,input.reason()));
    }

    @PostMapping("/mine/supplies/{id}")
    @Transactional
    void adjust(Principal p,@PathVariable long id,@Valid @RequestBody Adjustment input) {
        Integer approved = db.query("""
            SELECT (c.body->>'total')::int FROM submissions c JOIN operators o ON o.login=c.owner
            WHERE c.owner=? AND c.supply_id=? AND o.enabled FOR SHARE OF o
            """,(r,i)->r.getInt(1),p.getName(),id).stream().findFirst().orElseThrow(Failure::missing);
        if (input.total()>approved) throw new Failure(409,"Submit additional stock as a new offer for review.");
        ops.adjust(p.getName(),id,input);
    }

    private void checkOwner(String column,String owner,long id) {
        if (!db.queryForObject("SELECT EXISTS(SELECT FROM submissions WHERE owner=? AND "+column+"=?)",
                Boolean.class,owner,id)) throw Failure.missing();
    }
}
