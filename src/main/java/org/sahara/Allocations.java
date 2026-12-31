package org.sahara;

import static org.sahara.Model.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
class Allocations {
    private record Candidate(long id,int units,double metres) {}
    record Part(Supply supply,int quantity,double distanceM) {}

    private final JdbcTemplate db;
    private final Records records;
    private final Inbox inbox;

    Allocations(JdbcTemplate db,Records records, Inbox inbox) {
        this.inbox=inbox;
        this.db=db;
        this.records=records;
    }

    @GetMapping("/api/requests/{id}/allocations")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    List<Part> parts(@PathVariable long id,@RequestParam long version) {
        if (records.job(id,false).version()!=version) throw Failure.conflict();
        return db.query("""
            SELECT s.*,ST_Y(s.position::geometry) lat,ST_X(s.position::geometry) lon,a.quantity,a.distance_m
            FROM allocations a JOIN supplies s ON s.id=a.supply_id
            WHERE a.request_id=? ORDER BY a.distance_m,s.id
            """,(r,i)->new Part(Records.SUPPLY.mapRow(r,i),r.getInt("quantity"),r.getDouble("distance_m")),id);
    }

    // Caller holds the request lock. Prefer one complete pickup, then minimize the number
    // of stops by using the largest available lots, breaking ties by distance and ID.
    private List<Candidate> candidates(long id,boolean split) {
        String order = split ? " AND r.item NOT IN ('BED_NIGHT','PASSENGER_SEAT') ORDER BY units DESC,metres,s.id LIMIT 4"
                             : " AND s.total-s.reserved-s.delivered>=r.quantity ORDER BY metres,s.id LIMIT 1";
        return db.query("""
            SELECT s.id,s.total-s.reserved-s.delivered AS units,s.position <-> r.position AS metres
            FROM requests r JOIN supplies s ON s.item=r.item
            WHERE r.id=? AND s.active AND s.total>s.reserved+s.delivered
              AND ST_DWithin(s.position,r.position,r.radius_km*1000,false)
              AND NOT EXISTS (SELECT FROM exclusions x WHERE x.request_id=r.id AND x.supply_id=s.id)
            """+order+" FOR UPDATE OF s SKIP LOCKED",
            (r,i)->new Candidate(r.getLong(1),r.getInt(2),r.getDouble(3)),id);
    }

    boolean reserve(long id) {
        var sites=candidates(id,false);
        if (sites.isEmpty()) sites=candidates(id,true);
        if (sites.isEmpty()) return false;
        int remaining=db.queryForObject("SELECT quantity FROM requests WHERE id=?",Integer.class,id);
        if (sites.stream().mapToInt(Candidate::units).sum()<remaining) return false;
        var selected=new ArrayList<Long>();
        for (var site:sites) {
            selected.add(site.id());
            int units=Math.min(remaining,site.units());
            db.update("UPDATE supplies SET reserved=reserved+?,version=version+1 WHERE id=?",units,site.id());
            db.update("INSERT INTO allocations(request_id,supply_id,quantity,distance_m) VALUES(?,?,?,?)",
                id,site.id(),units,site.metres());
            records.event("system","RESERVED",id,site.id(),units+" units");
            remaining-=units;
            if (remaining==0) break;
        }
        var first=sites.getFirst();
        db.update("""
            UPDATE requests SET state='RESERVED',supply_id=?,distance_m=?,updated_at=now(),version=version+1
            WHERE id=?
            """,first.id(),first.metres(),id);
        inbox.publish("RESERVED",null,id,selected);
        return true;
    }

    List<Long> lock(Job job,Action action) {
        var units=db.query("""
            SELECT a.quantity,s.active,s.id FROM allocations a JOIN supplies s ON a.supply_id=s.id
            WHERE request_id=? ORDER BY s.id FOR UPDATE OF s
            """,(r,i)->{
                if (action==Action.DISPATCH && !r.getBoolean(2))
                    throw new Failure(409,"A supply is paused. Confirm availability or release the reservation.");
                return new Candidate(r.getLong(3),r.getInt(1),0);
            },job.id());
        if (units.stream().mapToInt(Candidate::units).sum()!=job.quantity())
            throw new Failure(409,"Incomplete assignment. Reconcile inventory before continuing.");
        return units.stream().map(Candidate::id).toList();
    }

    List<Long> settle(Job job, State next) {
        var ids=db.query("""
            UPDATE supplies s SET reserved=reserved-a.quantity,
              delivered=delivered+CASE WHEN ? THEN a.quantity ELSE 0 END,version=version+1
            FROM allocations a WHERE a.request_id=? AND s.id=a.supply_id RETURNING s.id
            """,(r,i)->r.getLong(1),next==State.DELIVERED,job.id());
        if (next==State.WAITING) db.update("""
            INSERT INTO exclusions(request_id,supply_id)
            SELECT request_id,supply_id FROM allocations WHERE request_id=?
            """,job.id());
        if (next!=State.DELIVERED) db.update("DELETE FROM allocations WHERE request_id=?",job.id());
        return ids;
    }
}
