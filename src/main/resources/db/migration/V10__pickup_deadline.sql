ALTER TABLE supplies ADD COLUMN expires_at timestamptz;
CREATE INDEX pickup_deadlines ON supplies(expires_at) WHERE active AND expires_at IS NOT NULL;
