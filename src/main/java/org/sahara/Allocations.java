package org.sahara;

import static org.sahara.Model.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class Allocations {
    private record Held(long id,int units) {}
    record Part(Supply supply,int quantity,double distanceM) {}

    private final JdbcTemplate db;

    Allocations(JdbcTemplate db) {
        this.db=db;
    }

    List<Long> lock(Job job,Action action) {
        var units=db.query("""
            SELECT a.quantity,s.active AND (s.expires_at IS NULL OR s.expires_at>clock_timestamp()),s.id
            FROM allocations a JOIN supplies s ON a.supply_id=s.id
            WHERE request_id=? ORDER BY s.id FOR UPDATE OF s
            """,(r,i)->{
                if (action==Action.DISPATCH && !r.getBoolean(2))
                    throw new Failure(409,"A supply is paused or past its pickup deadline. Confirm availability or release the reservation.");
                return new Held(r.getLong(3),r.getInt(1));
            },job.id());
        if (units.stream().mapToInt(Held::units).sum()!=job.quantity())
            throw new Failure(409,"Incomplete assignment. Reconcile inventory before continuing.");
        return units.stream().map(Held::id).toList();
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
