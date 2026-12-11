-- EP-1c (enterprise hardening): ledger, period-close and credit controls.
--
-- 1. Manual GL reversal of entries owned by a document is refused in the application (accounting.EntryOwner); no
--    schema change is needed for it.
-- 2. Period close overrides: closing a period while a blocking reconciliation check fails needs an override with a
--    reason, requested by one FINANCE or ADMIN user and approved by a different one. The override records the failing
--    checks when it was requested and when it was used.
-- 3. Tenant credit policy (WARN, BLOCK_CONFIRM, BLOCK_DISPATCH; a missing row means WARN, the behaviour before EP-1c)
--    and credit overrides recorded by FINANCE or ADMIN for one sales order and one step (confirm or dispatch).
-- Additive only: older code never reads these tables.

-- ------------------------------------------------------------------ credit policy
CREATE TABLE sales_credit_settings (
  tenant_id text PRIMARY KEY REFERENCES tenants(id),
  policy text NOT NULL CHECK (policy IN ('WARN', 'BLOCK_CONFIRM', 'BLOCK_DISPATCH')),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now()
);

-- ------------------------------------------------------------------ credit overrides
-- One per sales order and step. Immutable: a later change of mind is a new order, never an edit of the record.
CREATE TABLE sales_credit_overrides (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  sales_order_id text NOT NULL,
  customer_id text NOT NULL,
  stage text NOT NULL CHECK (stage IN ('CONFIRM', 'DISPATCH')),
  policy text NOT NULL CHECK (policy IN ('WARN', 'BLOCK_CONFIRM', 'BLOCK_DISPATCH')),
  reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 5 AND 400),
  credit_limit numeric(20,6) CHECK (credit_limit IS NULL OR credit_limit >= 0),
  exposure numeric(20,6) NOT NULL,
  on_hold boolean NOT NULL,
  approved_by text NOT NULL REFERENCES users(id),
  approved_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, sales_order_id) REFERENCES sales_orders(tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id)
);
CREATE UNIQUE INDEX sales_credit_overrides_once ON sales_credit_overrides(tenant_id, sales_order_id, stage);
CREATE INDEX sales_credit_overrides_customer ON sales_credit_overrides(tenant_id, customer_id, approved_at DESC);
CREATE TRIGGER sales_credit_overrides_immutable BEFORE UPDATE OR DELETE ON sales_credit_overrides
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ period close overrides
-- failing_checks: the BLOCKING checks ([{code,title,detail}]) when the override was requested; the approver approves
-- exactly these. closed_checks: the BLOCKING checks when the period was closed with it (a subset of failing_checks).
CREATE TABLE period_close_overrides (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  period_end date NOT NULL,
  reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 10 AND 400),
  failing_checks jsonb NOT NULL,
  status text NOT NULL CHECK (status IN ('REQUESTED', 'APPROVED', 'USED', 'CANCELLED')),
  requested_by text NOT NULL REFERENCES users(id),
  requested_at timestamptz NOT NULL DEFAULT now(),
  approved_by text REFERENCES users(id),
  approved_at timestamptz,
  used_by text REFERENCES users(id),
  used_at timestamptz,
  closed_checks jsonb,
  cancelled_at timestamptz,
  UNIQUE (tenant_id, id),
  CHECK (approved_by IS NULL OR approved_by <> requested_by),
  CHECK ((approved_by IS NULL) = (approved_at IS NULL)),
  CHECK (status NOT IN ('APPROVED', 'USED') OR approved_by IS NOT NULL),
  CHECK ((status = 'USED') = (used_at IS NOT NULL AND used_by IS NOT NULL AND closed_checks IS NOT NULL)),
  CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL))
);
CREATE UNIQUE INDEX period_close_overrides_open ON period_close_overrides(tenant_id, period_end)
  WHERE status IN ('REQUESTED', 'APPROVED');
CREATE INDEX period_close_overrides_tenant_end ON period_close_overrides(tenant_id, period_end, requested_at DESC);

-- Never deleted. REQUESTED -> APPROVED or CANCELLED, APPROVED -> USED or CANCELLED; USED and CANCELLED are final, and
-- what was requested (period, reason, failing checks, requester) never changes.
CREATE FUNCTION protect_period_close_override() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Period close overrides are permanent and cannot be deleted';
  END IF;
  IF OLD.status IN ('USED', 'CANCELLED') THEN
    RAISE EXCEPTION 'This period close override is final; its history is immutable';
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.period_end, NEW.reason, NEW.failing_checks, NEW.requested_by, NEW.requested_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.period_end, OLD.reason, OLD.failing_checks, OLD.requested_by, OLD.requested_at) THEN
    RAISE EXCEPTION 'A period close override request cannot be edited';
  END IF;
  IF NOT ((OLD.status = 'REQUESTED' AND NEW.status IN ('APPROVED', 'CANCELLED'))
          OR (OLD.status = 'APPROVED' AND NEW.status IN ('USED', 'CANCELLED'))) THEN
    RAISE EXCEPTION 'A period close override cannot move from % to %', OLD.status, NEW.status;
  END IF;
  IF OLD.status = 'APPROVED' AND (NEW.approved_by, NEW.approved_at) IS DISTINCT FROM (OLD.approved_by, OLD.approved_at) THEN
    RAISE EXCEPTION 'The approval of a period close override cannot change';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER period_close_override_guard BEFORE UPDATE OR DELETE ON period_close_overrides
  FOR EACH ROW EXECUTE FUNCTION protect_period_close_override();

-- A closing from the checklist records the override it used (null: every blocking check passed).
ALTER TABLE period_closings ADD COLUMN override_id text;
ALTER TABLE period_closings ADD CONSTRAINT period_closings_override_fk
  FOREIGN KEY (tenant_id, override_id) REFERENCES period_close_overrides(tenant_id, id);
