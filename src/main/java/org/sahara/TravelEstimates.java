package org.sahara;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class TravelEstimates {
    private final JdbcTemplate db;
    private final Records records;

    TravelEstimates(JdbcTemplate db,Records records) {
        this.db=db;
        this.records=records;
    }

    void record(String actor,long id,List<Model.Route> routes) {
        if (routes==null) return;
        var seen=new HashSet<Long>();
        for (var route:routes) {
            if (!seen.add(route.supplyId())) throw new Failure(400,"Use each supply once.");
            if (db.update("""
                INSERT INTO request_routes(request_id,supply_id,minutes)
                SELECT r.id,s.id,? FROM requests r JOIN supplies s ON s.item=r.item
                WHERE r.id=? AND s.id=? AND s.active AND (s.expires_at IS NULL OR s.expires_at>now())
                AND ST_DWithin(s.position,r.position,r.radius_km*1000,false)
                """,route.minutes(),id,route.supplyId())!=1)
                throw new Failure(400,"Choose active supplies for this item within the request radius.");
            records.event(actor,"TRAVEL_ESTIMATED",id,route.supplyId(),route.minutes()+" minutes, valid for 30 minutes");
        }
    }
}
