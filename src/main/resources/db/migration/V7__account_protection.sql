CREATE TABLE authenticators (
    login text PRIMARY KEY REFERENCES operators,
    secret text NOT NULL,
    pending_until timestamptz,
    last_step bigint NOT NULL DEFAULT -1,
    backup_hash text
);
CREATE TABLE reset_keys (
    login text PRIMARY KEY REFERENCES operators,
    digest text NOT NULL
);
CREATE TABLE key_check (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    sealed text NOT NULL
);
ALTER TABLE submissions ADD COLUMN protected_contact boolean NOT NULL DEFAULT false;
CREATE INDEX unprotected_contacts ON submissions(id) WHERE NOT protected_contact;
