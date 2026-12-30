ALTER TABLE operators DROP CONSTRAINT operators_role_check;
ALTER TABLE operators ADD CONSTRAINT operators_role_check
  CHECK (role IN ('ADMIN','DISPATCHER','OBSERVER','REQUESTER','PROVIDER'));

CREATE TABLE submissions (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    owner text NOT NULL REFERENCES operators(login),
    command_key uuid NOT NULL,
    kind text NOT NULL CHECK (kind IN ('REQUEST','SUPPLY')),
    body jsonb NOT NULL,
    contact text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    decision text NOT NULL DEFAULT 'PENDING' CHECK (decision IN ('PENDING','APPROVED','DECLINED','WITHDRAWN')),
    decided_by text REFERENCES operators(login),
    decided_at timestamptz,
    note text NOT NULL DEFAULT '',
    request_id bigint UNIQUE REFERENCES requests,
    supply_id bigint UNIQUE REFERENCES supplies,
    UNIQUE(owner,command_key),
    CHECK ((decision='APPROVED' AND kind='REQUEST') = (request_id IS NOT NULL)),
    CHECK ((decision='APPROVED' AND kind='SUPPLY') = (supply_id IS NOT NULL))
);
CREATE INDEX private_history ON submissions(owner,id DESC);
CREATE INDEX awaiting_review ON submissions(id) WHERE decision='PENDING';
CREATE INDEX recent_deliveries ON requests(updated_at) WHERE state='DELIVERED';
CREATE INDEX stock_balance ON supplies(id) WHERE active AND total>reserved+delivered;
