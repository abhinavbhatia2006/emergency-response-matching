-- Only the isolated integration database. Fixtures roll back, sequences still advance.
\set ON_ERROR_STOP on
BEGIN;
DO $$
BEGIN
    IF current_database() <> 'sahara_test' THEN RAISE EXCEPTION 'Requires sahara_test'; END IF;
END $$;
SET LOCAL statement_timeout = '60s';
WITH pending AS (
    INSERT INTO requests(item,label,site,position,quantity,radius_km,priority,created_at)
    SELECT 'MEAL','Backlog','Fixture',ST_SetSRID(ST_MakePoint(75+i%500*.01,25+i/500*.01),4326),
           1,5,CASE WHEN i%100=0 THEN 'URGENT' WHEN i%10=0 THEN 'HIGH' ELSE 'NORMAL' END,
           now()-i*interval '30 seconds'
    FROM generate_series(1,50000) i RETURNING id
)
INSERT INTO match_queue(request_id) SELECT id FROM pending;
INSERT INTO supplies(item,label,site,position,total)
SELECT 'MEAL','Depot','Fixture',ST_SetSRID(ST_MakePoint(70+i%500*.03,25+i/500*.03),4326),10
FROM generate_series(1,20000) i;
ANALYZE match_queue;
ANALYZE requests;
ANALYZE supplies;

EXPLAIN (ANALYZE, BUFFERS, TIMING OFF)
SELECT q.request_id
FROM (VALUES ('NORMAL'),('HIGH'),('URGENT')) AS lane(priority)
CROSS JOIN LATERAL (
    SELECT request_id FROM match_queue WHERE priority=lane.priority
    AND due_at<=now() AND blocked_at IS NULL
    ORDER BY due_at,request_id LIMIT 48
) q;

EXPLAIN (ANALYZE, BUFFERS, TIMING OFF)
SELECT id FROM supplies
WHERE item='MEAL' AND active AND total>reserved+delivered
    AND (expires_at IS NULL OR expires_at>clock_timestamp())
    AND ST_DWithin(position,'POINT(77 25.5)'::geography,5000,false)
ORDER BY position <-> 'POINT(77 25.5)'::geography,id LIMIT 1;

EXPLAIN (ANALYZE, BUFFERS, TIMING OFF)
SELECT (created_at AT TIME ZONE 'UTC')::date AS day,item,count(*),sum(quantity)
FROM requests WHERE created_at>=date_trunc('day',now(),'UTC')-interval '6 days'
GROUP BY day,item ORDER BY day DESC,item;
ROLLBACK;
