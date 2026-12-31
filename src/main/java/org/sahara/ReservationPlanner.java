package org.sahara;

import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class ReservationPlanner {
    record Candidate(long id,int units,double metres,int required) {}
    record Pickup(long id,int units,double metres) {}

    private final JdbcTemplate db;
    private final Inbox inbox;

    ReservationPlanner(JdbcTemplate db,Inbox inbox) {
        this.db=db;
        this.inbox=inbox;
    }

    // A whole pickup takes precedence. For bundles, descending capacity minimizes
    // the number of stops. Fresh estimates break capacity ties before distance.
    private List<Candidate> candidates(long id,boolean split,boolean routed) {
        String routes=routed ? "LEFT JOIN request_routes t ON t.request_id=r.id AND t.supply_id=s.id AND t.valid_until>now()" : "";
        String preference=routed ? "t.minutes NULLS LAST," : "";
        String order = split ? " AND r.item NOT IN ('BED_NIGHT','PASSENGER_SEAT') ORDER BY units DESC," + preference + "metres,s.id LIMIT 4"
                             : " AND s.total-s.reserved-s.delivered>=r.quantity ORDER BY " + preference + "metres,s.id LIMIT 1";
        return db.query("""
            SELECT s.id,s.total-s.reserved-s.delivered AS units,s.position <-> r.position AS metres,r.quantity
            FROM requests r JOIN supplies s ON s.item=r.item
            %s
            WHERE r.id=? AND s.active AND s.total>s.reserved+s.delivered
              AND (s.expires_at IS NULL OR s.expires_at>clock_timestamp())
              AND ST_DWithin(s.position,r.position,r.radius_km*1000,false)
              AND NOT EXISTS (SELECT FROM exclusions x WHERE x.request_id=r.id AND x.supply_id=s.id)
            """.formatted(routes)+order+" FOR UPDATE OF s SKIP LOCKED",
            (r,i)->new Candidate(r.getLong(1),r.getInt(2),r.getDouble(3),r.getInt(4)),id);
    }

    static List<Pickup> plan(List<Candidate> sites) {
        if (sites.isEmpty()) return List.of();
        int remaining=sites.getFirst().required();
        var selected=new ArrayList<Pickup>();
        for (Candidate site:sites) {
            int units=Math.min(remaining,site.units());
            selected.add(new Pickup(site.id(),units,site.metres()));
            remaining-=units;
            if (remaining==0) return selected;
        }
        return List.of();
    }

    // Caller holds the request lock and a savepoint. Keep the write cost bounded
    // across one to four locked lots and verify that every allocation was posted.
    boolean reserve(long id,boolean routed) {
        return reserve(id,routed,Model.State.WAITING);
    }

    boolean replace(long id) {
        return reserve(id,true,Model.State.RESERVED);
    }

    private boolean reserve(long id,boolean routed,Model.State expected) {
        var sites=candidates(id,false,routed);
        var picks=plan(sites.isEmpty()?candidates(id,true,routed):sites);
        if (picks.isEmpty()) return false;
        var first=picks.getFirst();
        var ids=picks.stream().map(Pickup::id).toList();
        int posted=db.queryForObject("""
            WITH chosen AS (
                SELECT * FROM unnest(?::bigint[],?::integer[],?::float8[]) AS p(id,units,metres)
            ), held AS (
                UPDATE supplies s SET reserved=s.reserved+p.units,version=s.version+1
                FROM chosen p WHERE s.id=p.id RETURNING s.id,p.units,p.metres
            ), parts AS (
                INSERT INTO allocations(request_id,supply_id,quantity,distance_m)
                SELECT ?,id,units,metres FROM held RETURNING *
            ), journal AS (
                INSERT INTO events(actor,action,request_id,supply_id,detail)
                SELECT 'system','RESERVED',request_id,supply_id,quantity||' units' FROM parts RETURNING id
            ), changed AS (
                UPDATE requests SET state='RESERVED',supply_id=?,distance_m=?,updated_at=now(),version=version+1
                WHERE id=? AND state=? RETURNING id
            )
            SELECT count(*) FROM journal CROSS JOIN changed
            """,Integer.class,ids.toArray(Long[]::new),picks.stream().map(Pickup::units).toArray(Integer[]::new),
            picks.stream().map(Pickup::metres).toArray(Double[]::new),id,first.id(),first.metres(),id,expected.name());
        if (posted!=picks.size()) throw new DataIntegrityViolationException("Incomplete pickup plan");
        inbox.publish("RESERVED",null,id,ids);
        return true;
    }
}
