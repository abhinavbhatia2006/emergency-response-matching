package org.sahara;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;

final class Model {
    private Model() {}

    enum Role { ADMIN, DISPATCHER, OBSERVER, REQUESTER, PROVIDER }
    enum Priority { URGENT, HIGH, NORMAL }
    enum Window { OVERDUE, STALE, TODAY }
    enum State { WAITING, RESERVED, DISPATCHED, DELIVERED, CANCELLED }
    enum Action { DISPATCH, DELIVER, CANCEL, RELEASE, SWAP, RETURN }
    enum Item {
        WATER_LITRE, MEAL, HYGIENE_KIT, FIRST_AID_KIT, BLANKET, BED_NIGHT, PASSENGER_SEAT, POWER_BANK
    }

    record Location(@NotBlank @Size(max=100) String site,
                    @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
                    @NotNull @DecimalMin("-180") @DecimalMax("180") Double lon) {}

    sealed interface Form permits Intake, Offer {}

    record Route(@Positive long supplyId,@Min(1) @Max(1440) int minutes) {}

    record Intake(@NotNull Item item, @NotBlank @Size(max=80) String label,
                  @NotNull @Valid Location location,
                  @Min(1) @Max(10000) int quantity,
                  @Min(1) @Max(250) int radiusKm, @NotNull Priority priority,
                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                  @Size(max=8) java.util.List<@NotNull @Valid Route> routes) implements Form {
        Intake(Item item,String label,Location location,int quantity,int radiusKm,Priority priority) {
            this(item,label,location,quantity,radiusKm,priority,null);
        }
    }

    record Offer(@NotNull Item item, @NotBlank @Size(max=80) String label,
                 @NotNull @Valid Location location, @Min(1) @Max(1000000) int total,
                 @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                 Instant expiresAt) implements Form {
        Offer(Item item,String label,Location location,int total) { this(item,label,location,total,null); }

        void checkCutoff() {
            if (expiresAt!=null && !expiresAt.isAfter(Instant.now()))
                throw new Failure(400,"The pickup deadline has passed. Submit a new offer.");
        }
    }

    record Transition(@NotNull @PositiveOrZero Long version, @NotNull Action action,
                      @Size(max=240) String reason) {}

    record Adjustment(@NotNull @PositiveOrZero Long version, @NotNull Boolean active,
                      @Min(1) @Max(1000000) int total) {}

    record Job(long id, Item item, String label, Location location, int quantity, int radiusKm,
               Priority priority, State state, Long supplyId, Double distanceM, long version,
               Instant createdAt, Instant updatedAt) {}

    record Supply(long id, Item item, String label, Location location, int total, int reserved,
                  int delivered, boolean active, long version, Instant createdAt, Instant expiresAt) {}

    record Event(long id, Instant occurredAt, String actor, String action,
                 Long requestId, Long supplyId, String detail) {}

    record Summary(long waiting, long urgent, long reserved, long dispatched,
                   long deliveredToday, long availableSites, long overdue, long stale, long pending) {}
}
