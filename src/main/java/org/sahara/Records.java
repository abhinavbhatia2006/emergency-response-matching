package org.sahara;

import static org.sahara.Model.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
class Records {
    private static final String POINT = ", ST_Y(position::geometry) lat, ST_X(position::geometry) lon ";
    private static final String REQUESTS = "SELECT *" + POINT + "FROM requests";
    private static final String SUPPLIES = "SELECT *" + POINT + "FROM supplies";
    private final JdbcTemplate db;

    Records(JdbcTemplate db) {
        this.db = db;
    }

    private static Location location(ResultSet r) throws SQLException {
        return new Location(r.getString("site"), r.getDouble("lat"), r.getDouble("lon"));
    }

    private static final RowMapper<Job> JOB = (r, i) -> new Job(
        r.getLong("id"), Item.valueOf(r.getString("item")), r.getString("label"), location(r),
        r.getInt("quantity"), r.getInt("radius_km"), Priority.valueOf(r.getString("priority")),
        State.valueOf(r.getString("state")), r.getObject("supply_id", Long.class),
        r.getObject("distance_m", Double.class), r.getLong("version"),
        r.getTimestamp("created_at").toInstant(), r.getTimestamp("updated_at").toInstant());

    static final RowMapper<Supply> SUPPLY = (r, i) -> new Supply(
        r.getLong("id"), Item.valueOf(r.getString("item")), r.getString("label"), location(r),
        r.getInt("total"), r.getInt("reserved"), r.getInt("delivered"), r.getBoolean("active") && (r.getTimestamp("expires_at")==null ||
            r.getTimestamp("expires_at").toInstant().isAfter(java.time.Instant.now())),
        r.getLong("version"), r.getTimestamp("created_at").toInstant(),
        r.getTimestamp("expires_at")==null ? null : r.getTimestamp("expires_at").toInstant());

    @org.springframework.transaction.annotation.Transactional(readOnly=true,
        isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    List<Allocations.Part> parts(long id,long version) {
        if (job(id,false).version()!=version) throw Failure.conflict();
        return db.query("""
            SELECT s.*,ST_Y(s.position::geometry) lat,ST_X(s.position::geometry) lon,a.quantity,a.distance_m
            FROM allocations a JOIN supplies s ON s.id=a.supply_id
            WHERE a.request_id=? ORDER BY a.distance_m,s.id
            """,(r,i)->new Allocations.Part(SUPPLY.mapRow(r,i),r.getInt("quantity"),r.getDouble("distance_m")),id);
    }

    Job job(long id, boolean lock) {
        return db.query(REQUESTS + " WHERE id=?" + (lock ? " FOR UPDATE" : ""), JOB, id)
            .stream().findFirst().orElseThrow(Failure::missing);
    }

    Supply supply(long id) {
        return db.query(SUPPLIES + " WHERE id=?", SUPPLY, id)
            .stream().findFirst().orElseThrow(Failure::missing);
    }

    List<Job> jobs(long before, State state, Item item, Priority priority, Window window, int limit) {
        var args = new ArrayList<Object>();
        String sql = REQUESTS + " WHERE id < ?";
        args.add(before);
        if (state != null) { sql += " AND state=?"; args.add(state.name()); }
        if (item != null) { sql += " AND item=?"; args.add(item.name()); }
        if (priority != null) { sql += " AND priority=?"; args.add(priority.name()); }
        if (window != null) sql += switch(window) {
            case OVERDUE -> " AND state='WAITING' AND created_at<now()-interval '15 minutes'";
            case STALE -> " AND state='RESERVED' AND updated_at<now()-interval '30 minutes'";
            case TODAY -> " AND state='DELIVERED' AND updated_at>=date_trunc('day',now(),'UTC')";
        };
        args.add(limit);
        return db.query(sql + " ORDER BY id DESC LIMIT ?", JOB, args.toArray());
    }

    List<Supply> supplies(long before, Item item, boolean available, int limit) {
        String sql = SUPPLIES + " WHERE id < ?";
        var args = new ArrayList<Object>();
        args.add(before);
        if (item != null) { sql += " AND item=?"; args.add(item.name()); }
        if (available) sql += " AND active AND (expires_at IS NULL OR expires_at>now()) AND total>reserved+delivered";
        args.add(limit);
        return db.query(sql + " ORDER BY id DESC LIMIT ?", SUPPLY, args.toArray());
    }

    void event(String actor, String action, Long request, Long supply, String detail) {
        db.update("INSERT INTO events(actor,action,request_id,supply_id,detail) VALUES(?,?,?,?,?)",
            actor, action, request, supply, detail);
    }

    List<Event> events(long before, Long request, Long supply, int limit) {
        var args = new ArrayList<Object>();
        args.add(before);
        String sql = "SELECT * FROM events WHERE id < ?";
        if (request != null) { sql += " AND request_id=?"; args.add(request); }
        if (supply != null) { sql += " AND supply_id=?"; args.add(supply); }
        args.add(limit);
        return db.query(sql + " ORDER BY id DESC LIMIT ?", (r,i) -> new Event(
            r.getLong("id"), r.getTimestamp("occurred_at").toInstant(), r.getString("actor"),
            r.getString("action"), r.getObject("request_id", Long.class),
            r.getObject("supply_id", Long.class), r.getString("detail")), args.toArray());
    }

    Summary summary() {
        return db.queryForObject("""
            SELECT count(*) FILTER (WHERE state='WAITING'),
                   count(*) FILTER (WHERE state='WAITING' AND priority='URGENT'),
                   count(*) FILTER (WHERE state='RESERVED'),
                   count(*) FILTER (WHERE state='DISPATCHED'),
                   (SELECT count(*) FROM requests WHERE state='DELIVERED'
                     AND updated_at>=date_trunc('day',now(),'UTC')),
                   (SELECT count(*) FROM supplies WHERE active AND (expires_at IS NULL OR expires_at>now()) AND total>reserved+delivered),
                   count(*) FILTER (WHERE state='WAITING' AND created_at<now()-interval '15 minutes'),
                   count(*) FILTER (WHERE state='RESERVED' AND updated_at<now()-interval '30 minutes'),
                   (SELECT count(*) FROM submissions WHERE decision='PENDING')
            FROM requests WHERE state IN ('WAITING','RESERVED','DISPATCHED')
            """, (r,i) -> new Summary(r.getLong(1),r.getLong(2),r.getLong(3),r.getLong(4),
                r.getLong(5),r.getLong(6),r.getLong(7),r.getLong(8),r.getLong(9)));
    }
}
