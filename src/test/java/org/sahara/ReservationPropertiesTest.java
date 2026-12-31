package org.sahara;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReservationPropertiesTest {
    @Test
    void plansAreCompleteAndUseTheFewestAvailableStops() {
        var random = new Random(713903);
        for (int example=0; example<10000; example++) {
            int demand = 1 + random.nextInt(10000);
            var lots = new ArrayList<ReservationPlanner.Candidate>();
            int size = random.nextInt(5);
            for (int i=0; i<size; i++) {
                lots.add(new ReservationPlanner.Candidate(i,1+random.nextInt(5000),i,demand));
            }
            // Exhaustive subset oracle independent of the greedy implementation.
            int minimum = Integer.MAX_VALUE;
            for (int mask=1; mask<(1<<size); mask++) {
                int available=0;
                for (int i=0;i<size;i++) if ((mask & (1<<i))!=0) available+=lots.get(i).units();
                if (available>=demand) minimum=Math.min(minimum,Integer.bitCount(mask));
            }
            var sorted=lots.stream().sorted(java.util.Comparator.comparingInt(
                ReservationPlanner.Candidate::units).reversed()).toList();
            var plan=ReservationPlanner.plan(sorted);
            if (minimum==Integer.MAX_VALUE) {
                assertTrue(plan.isEmpty());
                continue;
            }
            assertEquals(minimum,plan.size());
            var used=new HashSet<Long>();
            int assigned=0;
            for (var part:plan) {
                assertTrue(used.add(part.id()));
                assertTrue(part.units()>0 && part.units()<=lots.get(Math.toIntExact(part.id())).units());
                assigned+=part.units();
            }
            assertEquals(demand,assigned);
        }
    }
}
