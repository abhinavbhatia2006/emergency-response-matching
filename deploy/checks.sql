-- Both result sets must be empty. Run against one consistent snapshot.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT r.id, r.state, q.request_id
FROM requests r LEFT JOIN match_queue q ON q.request_id=r.id
WHERE (r.state='WAITING') <> (q.request_id IS NOT NULL);

WITH assignments AS (
  SELECT supply_id, sum(quantity) FILTER (WHERE state IN ('RESERVED','DISPATCHED')) held,
         sum(quantity) FILTER (WHERE state='DELIVERED') fulfilled
  FROM requests WHERE supply_id IS NOT NULL GROUP BY supply_id
)
SELECT s.id,s.reserved,a.held,s.delivered,a.fulfilled
FROM supplies s LEFT JOIN assignments a ON a.supply_id=s.id
WHERE s.reserved<>coalesce(a.held,0) OR s.delivered<>coalesce(a.fulfilled,0);
COMMIT;
