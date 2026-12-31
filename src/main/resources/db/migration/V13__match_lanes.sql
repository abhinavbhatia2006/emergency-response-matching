-- Store the lane with due time so each priority gets an indexed, bounded scan.
ALTER TABLE match_queue ADD COLUMN priority text;
UPDATE match_queue q SET priority=r.priority FROM requests r WHERE r.id=q.request_id;
ALTER TABLE match_queue ALTER COLUMN priority SET NOT NULL;

CREATE FUNCTION set_match_lane() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    SELECT priority INTO STRICT NEW.priority FROM requests WHERE id=NEW.request_id;
    RETURN NEW;
END;
$$;
CREATE TRIGGER initial_lane BEFORE INSERT ON match_queue
    FOR EACH ROW EXECUTE FUNCTION set_match_lane();

CREATE FUNCTION change_match_lane() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE match_queue SET priority=NEW.priority WHERE request_id=NEW.id;
    RETURN NEW;
END;
$$;
CREATE TRIGGER updated_lane AFTER UPDATE OF priority ON requests
    FOR EACH ROW WHEN (OLD.priority IS DISTINCT FROM NEW.priority) EXECUTE FUNCTION change_match_lane();

CREATE INDEX matching_lanes ON match_queue(priority,due_at,request_id) WHERE blocked_at IS NULL;
