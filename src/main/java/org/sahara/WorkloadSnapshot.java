package org.sahara;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

@Service
class WorkloadSnapshot {
    private final Records records;
    private final Counter hits;
    private Model.Summary value;
    private long refreshed;

    WorkloadSnapshot(Records records,MeterRegistry metrics) {
        this.records=records;
        hits=metrics.counter("sahara.summary.cache.hits");
    }

    // Only aggregate dashboard counts can tolerate a short delay. A single
    // reader refreshes each replica. Never serve an expired value on failure.
    synchronized Model.Summary current() {
        if (value!=null && System.nanoTime()-refreshed<1_000_000_000L) {
            hits.increment();
            return value;
        }
        var result=records.summary();
        refreshed=System.nanoTime();
        value=result;
        return result;
    }
}
