CREATE INDEX open_requests_map ON requests USING gist ((position::geometry))
 WHERE state IN ('WAITING','RESERVED','DISPATCHED');
CREATE INDEX available_supplies_map ON supplies USING gist ((position::geometry))
 WHERE active AND total>reserved+delivered;
