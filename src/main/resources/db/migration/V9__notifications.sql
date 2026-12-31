CREATE TABLE inbox (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    login text NOT NULL REFERENCES operators,
    submission_id bigint NOT NULL REFERENCES submissions,
    action text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX inbox_recent ON inbox(login,id DESC);
CREATE INDEX inbox_expiry ON inbox(created_at);

CREATE TABLE mail_settings (
    login text PRIMARY KEY REFERENCES operators,
    address text,
    alerts boolean NOT NULL DEFAULT false,
    pending text,
    proof text,
    deadline timestamptz,
    CHECK ((pending IS NULL) = (proof IS NULL) AND (pending IS NULL) = (deadline IS NULL)),
    CHECK (NOT alerts OR address IS NOT NULL)
);

CREATE TABLE mail_queue (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    login text NOT NULL REFERENCES mail_settings ON DELETE CASCADE,
    purpose text NOT NULL CHECK (purpose IN ('VERIFY','RESET','UPDATE')),
    secret text,
    due_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    attempts integer NOT NULL DEFAULT 0,
    parked boolean NOT NULL DEFAULT false,
    CHECK ((purpose='UPDATE') = (secret IS NULL))
);
CREATE INDEX outgoing_due ON mail_queue(due_at,id) WHERE NOT parked;
CREATE INDEX outgoing_owner ON mail_queue(login,purpose);
CREATE INDEX outgoing_expiry ON mail_queue(expires_at);
