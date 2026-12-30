ALTER TABLE match_queue
    ADD COLUMN faults smallint NOT NULL DEFAULT 0 CHECK (faults BETWEEN 0 AND 5),
    ADD COLUMN blocked_at timestamptz,
    ADD CONSTRAINT failed_match CHECK ((faults=5) = (blocked_at IS NOT NULL));
CREATE INDEX blocked_matches ON match_queue(blocked_at,request_id) WHERE blocked_at IS NOT NULL;
CREATE INDEX request_cohorts ON requests(created_at);
CREATE INDEX expired_limits ON login_limits(reset_at);
