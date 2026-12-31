package org.sahara;

import static org.sahara.Model.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class Coverage {
    record Pin(long id, String kind, String label, Item item, int units, String site,
               double lat, double lon, String status, int radiusKm) {}
    enum Tiles { GRID, LOCAL, OSM }

    private final JdbcTemplate db;
    private final Tiles tiles;
    Coverage(JdbcTemplate db,@Value("${MAP_TILES:GRID}") Tiles tiles) {
        this.db=db;
        this.tiles=tiles;
    }

    @GetMapping("/maps")
    Map<String,Tiles> maps() { return Map.of("tiles",tiles); }

    @GetMapping("/coverage")
    List<Pin> coverage(@RequestParam(defaultValue="-180") double west,
                       @RequestParam(defaultValue="180") double east,
                       @RequestParam(defaultValue="-90") double south,
                       @RequestParam(defaultValue="90") double north,
                       @RequestParam(required=false) Item item) {
        if (!(west>=-180 && east<=180 && west<east && south>=-90 && north<=90 && south<north))
            throw new Failure(400,"Invalid map extent.");
        return db.query("""
            WITH region AS (SELECT ST_MakeEnvelope(?,?,?,?,4326) AS bounds)
            (SELECT id,'requests',label,item,quantity,site,ST_Y(position::geometry),
                    ST_X(position::geometry),state,radius_km
             FROM requests,region WHERE state IN ('WAITING','RESERVED','DISPATCHED')
               AND position::geometry && bounds AND (?::text IS NULL OR item=?)
             ORDER BY id DESC LIMIT 151)
            UNION ALL
            (SELECT id,'supplies',label,item,total-reserved-delivered,site,ST_Y(position::geometry),
                    ST_X(position::geometry),'ACTIVE',0
             FROM supplies,region WHERE active AND (expires_at IS NULL OR expires_at>now()) AND total>reserved+delivered
               AND position::geometry && bounds AND (?::text IS NULL OR item=?)
             ORDER BY id DESC LIMIT 151)
            """,(r,i)->new Pin(r.getLong(1),r.getString(2),r.getString(3),Item.valueOf(r.getString(4)),
                r.getInt(5),r.getString(6),r.getDouble(7),r.getDouble(8),r.getString(9),r.getInt(10)),
            west,south,east,north,item==null?null:item.name(),item==null?null:item.name(),
            item==null?null:item.name(),item==null?null:item.name());
    }
}
