CREATE TABLE allocations (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    request_id bigint NOT NULL REFERENCES requests,
    supply_id bigint NOT NULL REFERENCES supplies,
    quantity integer NOT NULL CHECK (quantity BETWEEN 1 AND 10000),
    distance_m double precision NOT NULL CHECK (distance_m BETWEEN 0 AND 250001),
    UNIQUE(request_id,supply_id)
);
CREATE INDEX pickups_by_supply ON allocations(supply_id,id DESC);
INSERT INTO allocations(request_id,supply_id,quantity,distance_m)
    SELECT id,supply_id,quantity,distance_m FROM requests WHERE supply_id IS NOT NULL;
