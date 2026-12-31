-- All result sets must be empty. Run against one consistent snapshot.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT r.id, r.state, q.request_id
FROM requests r LEFT JOIN match_queue q ON q.request_id=r.id
WHERE (r.state='WAITING') <> (q.request_id IS NOT NULL) OR q.priority<>r.priority;

SELECT r.id FROM requests r LEFT JOIN allocations a ON a.request_id=r.id
GROUP BY r.id HAVING CASE WHEN r.supply_id IS NULL THEN count(a.id)<>0
  ELSE coalesce(sum(a.quantity),0)<>r.quantity OR count(a.id)>4
       OR count(*) FILTER (WHERE a.supply_id=r.supply_id AND a.distance_m=r.distance_m)<>1 END;

WITH assignments AS (
  SELECT a.supply_id, sum(a.quantity) FILTER (WHERE state IN ('RESERVED','DISPATCHED')) held,
         sum(a.quantity) FILTER (WHERE state='DELIVERED') fulfilled
  FROM allocations a JOIN requests r ON a.request_id=r.id GROUP BY a.supply_id
)
SELECT s.id,s.reserved,a.held,s.delivered,a.fulfilled
FROM supplies s LEFT JOIN assignments a ON a.supply_id=s.id
WHERE s.reserved<>coalesce(a.held,0) OR s.delivered<>coalesce(a.fulfilled,0);
COMMIT;
