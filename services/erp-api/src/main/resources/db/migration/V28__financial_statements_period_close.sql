-- V28 Phase 4 financial statements and period close. The profit and loss, the balance sheet and the cash book are read
-- models over the general ledger (V24) and add no table. The period-close checklist adds three tables:
--
--   period_close_tasks     the tenant's manual sign-off task list (seeded with a default list, maintained by ADMIN)
--   period_close_signoffs  one row per period end and task: ticked or unticked, by whom and when, with a note; frozen
--                          while a closed accounting period covers the period end
--   period_closings        what the checklist showed when a period was closed from it (checks, warnings, tasks)
--
-- A period is identified by its end date, as in financial_periods (V1/V8): it starts the day after the previous
-- period's end. Closing from the checklist calls the existing period-close logic (admin.PeriodService), which keeps its
-- rules; the checklist only adds its own refusal while a blocking check fails or a required task is open.

-- ------------------------------------------------------------------ sign-off task list
-- position orders the list (then label). Tasks are never deleted: a task that no longer applies is deactivated, so
-- the sign-offs of earlier periods keep pointing at it. required = closing from the checklist needs it ticked.
CREATE TABLE period_close_tasks (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  label text NOT NULL CHECK (length(btrim(label)) BETWEEN 3 AND 120),
  description text NOT NULL DEFAULT '' CHECK (length(description) <= 400),
  required boolean NOT NULL DEFAULT true,
  position integer NOT NULL DEFAULT 100 CHECK (position BETWEEN 0 AND 999),
  active boolean NOT NULL DEFAULT true,
  created_by text REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id)
);
CREATE UNIQUE INDEX period_close_tasks_tenant_label ON period_close_tasks(tenant_id, lower(btrim(label)));
CREATE INDEX period_close_tasks_tenant_position ON period_close_tasks(tenant_id, position, label);

CREATE FUNCTION protect_period_close_task() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Close task "%" is part of the close history and cannot be deleted; deactivate it instead', OLD.label;
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id THEN
    RAISE EXCEPTION 'A close task keeps its identity';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER period_close_task_guard BEFORE UPDATE OR DELETE ON period_close_tasks
  FOR EACH ROW EXECUTE FUNCTION protect_period_close_task();

-- The default list, for a tenant that has none yet.
CREATE FUNCTION seed_period_close_tasks(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM period_close_tasks WHERE tenant_id = p_tenant) THEN
    RETURN;
  END IF;
  INSERT INTO period_close_tasks(id, tenant_id, label, description, required, position)
  SELECT gen_random_uuid()::text, p_tenant, t.label, t.description, t.required, t.position
  FROM (VALUES
    (10, 'Bank and cash reconciled to the statements',
     'Every bank and cash account agrees with the bank statement or the cash count at the period end.', true),
    (20, 'Receipts and payments of the period entered',
     'Customer receipts and supplier payments dated in the period are recorded, approved and allocated.', true),
    (30, 'Accruals and prepayments reviewed',
     'Costs incurred but not yet invoiced are accrued and the period''s share of prepaid costs is released.', true),
    (40, 'Depreciation and recurring journals posted',
     'Depreciation, amortisation and the other recurring journals of the period are posted.', true),
    (50, 'Stock valuation reviewed',
     'Stock on hand, quarantined lots and the inventory accounts were reviewed against the latest count.', false),
    (60, 'Tax figures reviewed',
     'Output and input tax of the period agree with the tax register and the VAT return.', false),
    (70, 'Financial statements reviewed and approved',
     'The profit and loss and the balance sheet of the period were reviewed and approved by the finance lead.', true)
  ) AS t(position, label, description, required);
END $$;

-- Every tenant created from now on starts with the default list; existing tenants get it too.
CREATE FUNCTION seed_tenant_period_close_tasks() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_period_close_tasks(NEW.id);
  RETURN NULL;
END $$;
CREATE TRIGGER tenant_period_close_tasks AFTER INSERT ON tenants
  FOR EACH ROW EXECUTE FUNCTION seed_tenant_period_close_tasks();
SELECT seed_period_close_tasks(id) FROM tenants;

-- ------------------------------------------------------------------ sign-offs per period
-- One row per period end and task once someone ticked or unticked it (and, when a period is closed from the
-- checklist, for every task still open at that moment). label and required are the task's values when the row was
-- last written, so a closed period keeps the wording it was signed off with. done_by/done_at say who ticked it;
-- updated_by/updated_at who changed it last (an untick keeps no done_by). Every change is audited.
CREATE TABLE period_close_signoffs (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  period_end date NOT NULL,
  task_id text NOT NULL,
  label text NOT NULL CHECK (length(btrim(label)) BETWEEN 3 AND 120),
  required boolean NOT NULL,
  done boolean NOT NULL,
  note text NOT NULL DEFAULT '' CHECK (length(note) <= 400),
  done_by text REFERENCES users(id),
  done_at timestamptz,
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, period_end, task_id),
  FOREIGN KEY (tenant_id, task_id) REFERENCES period_close_tasks(tenant_id, id),
  CHECK (done = (done_by IS NOT NULL)),
  CHECK (done = (done_at IS NOT NULL))
);
CREATE INDEX period_close_signoffs_tenant_end ON period_close_signoffs(tenant_id, period_end);

-- Sign-offs are never deleted and keep their period and task; nothing changes while a closed period covers the period
-- end (periods close in date order, so: any closed period ending on or after it). Reopening the period (audited, with a
-- reason) makes its checklist editable again until it is closed again.
CREATE FUNCTION protect_period_close_signoff() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Close checklist sign-offs are never deleted; untick the task instead';
  END IF;
  IF TG_OP = 'UPDATE' AND (NEW.id, NEW.tenant_id, NEW.period_end, NEW.task_id)
                          IS DISTINCT FROM (OLD.id, OLD.tenant_id, OLD.period_end, OLD.task_id) THEN
    RAISE EXCEPTION 'A sign-off keeps its period and task';
  END IF;
  IF EXISTS (SELECT 1 FROM financial_periods p
             WHERE p.tenant_id = NEW.tenant_id AND p.closed AND p.end_date >= NEW.period_end) THEN
    RAISE EXCEPTION 'The period ending % is closed; its close checklist can no longer change', NEW.period_end;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER period_close_signoff_guard BEFORE INSERT OR UPDATE OR DELETE ON period_close_signoffs
  FOR EACH ROW EXECUTE FUNCTION protect_period_close_signoff();

-- ------------------------------------------------------------------ closings from the checklist
-- The record of a period closed from the checklist: the computed checks as they were (status, count, amount), the
-- warnings that were accepted and the tasks done. A reopened period closed again gets another row. Posted history.
CREATE TABLE period_closings (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  period_start date,
  period_end date NOT NULL,
  checks jsonb NOT NULL,
  warnings integer NOT NULL CHECK (warnings >= 0),
  tasks_done integer NOT NULL CHECK (tasks_done >= 0),
  tasks_total integer NOT NULL CHECK (tasks_total >= tasks_done),
  note text NOT NULL DEFAULT '' CHECK (length(note) <= 400),
  closed_by text NOT NULL REFERENCES users(id),
  closed_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, period_end) REFERENCES financial_periods(tenant_id, end_date),
  CHECK (period_start IS NULL OR period_start <= period_end)
);
CREATE INDEX period_closings_tenant_end ON period_closings(tenant_id, period_end, closed_at DESC);
CREATE TRIGGER period_closings_immutable BEFORE UPDATE OR DELETE ON period_closings
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
