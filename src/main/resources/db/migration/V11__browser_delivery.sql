CREATE TABLE push_identity (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    public_key text NOT NULL,
    signing_key text NOT NULL
);
CREATE TABLE push_devices (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    session_digest text NOT NULL UNIQUE REFERENCES sessions(digest) ON DELETE CASCADE,
    fingerprint text NOT NULL UNIQUE,
    endpoint text NOT NULL
);
CREATE TABLE push_queue (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    device_id bigint NOT NULL REFERENCES push_devices ON DELETE CASCADE,
    due_at timestamptz NOT NULL DEFAULT now(),
    deadline timestamptz NOT NULL DEFAULT now()+interval '1 hour',
    attempts integer NOT NULL DEFAULT 0
);
CREATE INDEX push_ready ON push_queue(due_at,id) WHERE attempts<5;
CREATE INDEX push_device_jobs ON push_queue(device_id);
CREATE INDEX push_expiry ON push_queue(deadline);
CREATE INDEX urgent_waiting ON requests(created_at) WHERE state='WAITING' AND priority='URGENT';
