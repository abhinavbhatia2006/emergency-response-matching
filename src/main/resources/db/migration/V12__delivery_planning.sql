ALTER TABLE submissions ADD COLUMN delivery_group uuid;
CREATE INDEX related_deliveries ON submissions(owner,delivery_group) WHERE delivery_group IS NOT NULL;

CREATE TABLE request_routes (
    request_id bigint NOT NULL REFERENCES requests,
    supply_id bigint NOT NULL REFERENCES supplies,
    minutes integer NOT NULL CHECK (minutes BETWEEN 1 AND 1440),
    valid_until timestamptz NOT NULL DEFAULT now()+interval '30 minutes',
    PRIMARY KEY (request_id,supply_id)
);
