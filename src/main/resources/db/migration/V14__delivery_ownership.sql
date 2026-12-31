ALTER TABLE mail_queue ADD COLUMN lease_id uuid, ADD COLUMN replayed boolean NOT NULL DEFAULT false;
ALTER TABLE push_queue ADD COLUMN lease_id uuid, ADD COLUMN replayed boolean NOT NULL DEFAULT false;
CREATE INDEX retryable_mail ON mail_queue(expires_at,id) WHERE parked AND NOT replayed;
CREATE INDEX retryable_push ON push_queue(deadline,id) WHERE attempts>=5 AND NOT replayed;
