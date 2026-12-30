CREATE TABLE recovery (
    login text PRIMARY KEY REFERENCES operators,
    digest text NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL
);
CREATE INDEX operators_by_role ON operators(role,login);
CREATE INDEX stale_reservations ON requests(updated_at) WHERE state='RESERVED';
CREATE INDEX pending_per_account ON submissions(owner) WHERE decision='PENDING';
