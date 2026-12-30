CREATE EXTENSION IF NOT EXISTS postgis;
CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE operators (
    login text PRIMARY KEY,
    password_hash text NOT NULL,
    role text NOT NULL CHECK (role IN ('ADMIN','DISPATCHER','OBSERVER')),
    enabled boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE sessions (
    digest text PRIMARY KEY,
    login text NOT NULL REFERENCES operators,
    expires_at timestamptz NOT NULL
);
CREATE INDEX session_expiry ON sessions(expires_at);
CREATE INDEX session_owner ON sessions(login);

CREATE TABLE login_limits (
    bucket text PRIMARY KEY,
    attempts integer NOT NULL,
    reset_at timestamptz NOT NULL
);

CREATE TABLE supplies (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    item text NOT NULL,
    label text NOT NULL,
    site text NOT NULL,
    position geography(Point,4326) NOT NULL,
    total integer NOT NULL CHECK (total BETWEEN 1 AND 1000000),
    reserved integer NOT NULL DEFAULT 0 CHECK (reserved >= 0),
    delivered integer NOT NULL DEFAULT 0 CHECK (delivered >= 0),
    active boolean NOT NULL DEFAULT true,
    version bigint NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (reserved + delivered <= total)
);
CREATE INDEX supply_nearby ON supplies USING gist(item,position)
    WHERE active AND total > reserved + delivered;
CREATE INDEX supply_item ON supplies(item,id DESC);

CREATE TABLE requests (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    item text NOT NULL,
    label text NOT NULL,
    site text NOT NULL,
    position geography(Point,4326) NOT NULL,
    quantity integer NOT NULL CHECK (quantity BETWEEN 1 AND 10000),
    radius_km integer NOT NULL CHECK (radius_km BETWEEN 1 AND 250),
    priority text NOT NULL CHECK (priority IN ('URGENT','HIGH','NORMAL')),
    state text NOT NULL DEFAULT 'WAITING' CHECK (state IN ('WAITING','RESERVED','DISPATCHED','DELIVERED','CANCELLED')),
    supply_id bigint REFERENCES supplies,
    distance_m double precision,
    version bigint NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((supply_id IS NOT NULL) = (state IN ('RESERVED','DISPATCHED','DELIVERED'))),
    CHECK ((distance_m IS NULL) = (supply_id IS NULL))
);
CREATE INDEX request_state ON requests(state,id DESC);
CREATE INDEX request_item ON requests(item,id DESC);
CREATE INDEX request_supply ON requests(supply_id) WHERE supply_id IS NOT NULL;
CREATE INDEX waiting_nearby ON requests USING gist(item,position) WHERE state='WAITING';

-- A row lives exactly as long as the request is eligible for matching.
CREATE TABLE match_queue (
    request_id bigint PRIMARY KEY REFERENCES requests,
    due_at timestamptz NOT NULL DEFAULT now(),
    attempts integer NOT NULL DEFAULT 0
);
CREATE INDEX jobs_ready ON match_queue(due_at,request_id);

CREATE TABLE exclusions (
    request_id bigint REFERENCES requests,
    supply_id bigint REFERENCES supplies,
    PRIMARY KEY (request_id,supply_id)
);

CREATE TABLE commands (
    actor text NOT NULL REFERENCES operators,
    key uuid NOT NULL,
    payload_hash text NOT NULL,
    result_id bigint,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(actor,key)
);
CREATE INDEX command_age ON commands(created_at);

CREATE TABLE events (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    actor text NOT NULL,
    action text NOT NULL,
    request_id bigint REFERENCES requests,
    supply_id bigint REFERENCES supplies,
    detail text NOT NULL DEFAULT ''
);
CREATE INDEX request_history ON events(request_id,id DESC) WHERE request_id IS NOT NULL;
CREATE INDEX supply_history ON events(supply_id,id DESC) WHERE supply_id IS NOT NULL;
