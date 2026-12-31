package org.sahara;

import static org.sahara.Model.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class Api {
    private final Records records;
    private final Operations ops;

    private final WorkloadSnapshot workload;

    Api(Records records, Operations ops, WorkloadSnapshot workload) {
        this.workload=workload;
        this.records = records;
        this.ops = ops;
    }

    @GetMapping("/requests/{id}/allocations")
    List<Allocations.Part> parts(@PathVariable long id,@RequestParam long version) {
        return records.parts(id,version);
    }

    @GetMapping("/summary")
    Summary summary() { return workload.current(); }

    @GetMapping("/requests")
    List<Job> requests(@RequestParam(defaultValue="9223372036854775807") long before,
                       @RequestParam(required=false) State state,
                       @RequestParam(required=false) Item item,
                       @RequestParam(required=false) Priority priority,
                       @RequestParam(required=false) Window window,
                       @RequestParam(defaultValue="50") @Min(1) @Max(200) int limit) {
        return records.jobs(before,state,item,priority,window,limit);
    }

    @GetMapping("/requests/{id}")
    Job request(@PathVariable long id) { return records.job(id,false); }

    @PostMapping("/requests")
    Job intake(Principal principal, @RequestHeader("Idempotency-Key") UUID key,
               @Valid @RequestBody Intake input) {
        return ops.intake(principal.getName(),key,input);
    }

    @PostMapping("/requests/{id}")
    Job transition(Principal principal, @PathVariable long id, @Valid @RequestBody Transition input) {
        return ops.transition(principal.getName(),id,input);
    }

    record PriorityChange(@NotNull @PositiveOrZero Long version, @NotNull Priority priority,
                          @NotBlank @Size(max=200) String reason) {}

    @PostMapping("/requests/{id}/priority")
    Job priority(Principal actor,@PathVariable long id,@Valid @RequestBody PriorityChange change) {
        return ops.reprioritize(actor.getName(),id,change);
    }

    @GetMapping("/supplies")
    List<Supply> supplies(@RequestParam(defaultValue="9223372036854775807") long before,
                          @RequestParam(required=false) Item item,
                          @RequestParam(defaultValue="false") boolean available,
                          @RequestParam(defaultValue="50") @Min(1) @Max(200) int limit) {
        return records.supplies(before,item,available,limit);
    }

    @GetMapping("/supplies/{id}")
    Supply supply(@PathVariable long id) { return records.supply(id); }

    @PostMapping("/supplies")
    Supply offer(Principal principal, @RequestHeader("Idempotency-Key") UUID key,
                 @Valid @RequestBody Offer input) {
        return ops.offer(principal.getName(),key,input);
    }

    @PostMapping("/supplies/{id}")
    Supply adjust(Principal principal, @PathVariable long id, @Valid @RequestBody Adjustment input) {
        return ops.adjust(principal.getName(),id,input);
    }

    @GetMapping("/events")
    List<Event> events(@RequestParam(defaultValue="9223372036854775807") long before,
                       @RequestParam(required=false) Long request,
                       @RequestParam(required=false) Long supply,
                       @RequestParam(defaultValue="50") @Min(1) @Max(200) int limit) {
        return records.events(before,request,supply,limit);
    }
}
