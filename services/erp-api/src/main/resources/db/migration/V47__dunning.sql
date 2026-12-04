-- V47 Phase 4 dunning: reminder levels per tenant, dunning runs that issue one letter per customer, the per-invoice
-- level history, dunning blocks per customer, invoice disputes and customer credit holds.
--
-- Dunning reads the V26 receivables tables (customer_invoices, partners) and never writes them: it posts nothing to the
-- ledger and charges no interest or fees (out of scope). Letters are rendered when they are issued and kept as
-- append-only history; a later receipt, credit note or reversal never rewrites a letter, the next run re-evaluates the
-- invoices. Email sending is out of scope too (no SMTP): the web app offers an email draft (mailto) or copy text only.

-- ------------------------------------------------------------------ levels
-- An ordered list per tenant: level_no 1..9 among the active levels, days_overdue strictly increasing with level_no
-- (checked by the save command). A level is reached by an invoice overdue at least days_overdue days; a customer gets
-- a letter at a level only when the open amount of the invoices reaching it is at least min_amount. Levels are never
-- deleted (letters reference them); the levels editor deactivates the ones it drops.
CREATE TABLE dunning_levels (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  level_no integer NOT NULL CHECK (level_no BETWEEN 1 AND 9),
  name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 60),
  days_overdue integer NOT NULL CHECK (days_overdue BETWEEN 1 AND 3650),
  min_amount numeric(20,6) NOT NULL DEFAULT 0 CHECK (min_amount >= 0),
  subject text NOT NULL CHECK (length(btrim(subject)) BETWEEN 1 AND 200),
  body text NOT NULL CHECK (length(btrim(body)) BETWEEN 1 AND 4000),
  place_hold boolean NOT NULL DEFAULT false,
  active boolean NOT NULL DEFAULT true,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id)
);
CREATE UNIQUE INDEX dunning_levels_active_no ON dunning_levels(tenant_id, level_no) WHERE active;
CREATE UNIQUE INDEX dunning_levels_active_days ON dunning_levels(tenant_id, days_overdue) WHERE active;

CREATE FUNCTION protect_dunning_level() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Dunning level % is referenced by letter history; deactivate it instead', OLD.name;
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.created_at <> OLD.created_at THEN
    RAISE EXCEPTION 'A dunning level keeps its identity';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER dunning_level_guard BEFORE UPDATE OR DELETE ON dunning_levels
  FOR EACH ROW EXECUTE FUNCTION protect_dunning_level();

-- The default set every tenant starts with (editable by FINANCE/ADMIN). Placeholders are filled in when a letter is
-- issued: {{customer}}, {{company}}, {{invoices}}, {{total}}, {{date}}, {{level}}, {{oldest_due}}, {{days_overdue}}.
CREATE FUNCTION seed_dunning_levels(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM dunning_levels WHERE tenant_id = p_tenant) THEN
    RETURN;
  END IF;
  INSERT INTO dunning_levels(id, tenant_id, level_no, name, days_overdue, min_amount, subject, body, place_hold)
  SELECT gen_random_uuid()::text, p_tenant, l.level_no, l.name, l.days_overdue, l.min_amount, l.subject, l.body, l.hold
  FROM (VALUES
    (1, 'Friendly reminder', 7, 1000::numeric,
     'Friendly reminder: overdue invoices from {{company}}',
     E'Dear {{customer}},\n\nOur records show that the following invoices are now past their due date:\n\n{{invoices}}\n\nTotal overdue: {{total}}\n\nIf you have already sent the payment, please accept our thanks and disregard this reminder. Otherwise we would be grateful if you could arrange payment at your earliest convenience.\n\nKind regards,\nAccounts receivable\n{{company}}',
     false),
    (2, 'Second notice', 21, 1000::numeric,
     'Second notice: payment overdue - {{company}}',
     E'Dear {{customer}},\n\nWe wrote to you earlier about the invoices below, which remain unpaid. The oldest was due on {{oldest_due}} and is now {{days_overdue}} days overdue:\n\n{{invoices}}\n\nTotal overdue: {{total}}\n\nPlease settle this amount within seven days, or contact us so that we can agree a payment date.\n\nKind regards,\nAccounts receivable\n{{company}}',
     false),
    (3, 'Final notice', 45, 5000::numeric,
     'Final notice before account hold - {{company}}',
     E'Dear {{customer}},\n\nDespite our earlier reminders, the following invoices are still unpaid:\n\n{{invoices}}\n\nTotal overdue: {{total}}\n\nYour account has been placed on credit hold. New orders on credit will be reviewed before they are accepted until the overdue balance is settled. Please pay the amount above or contact us immediately to discuss it.\n\nYours sincerely,\nAccounts receivable\n{{company}}',
     true)
  ) AS l(level_no, name, days_overdue, min_amount, subject, body, hold);
END $$;
CREATE FUNCTION seed_tenant_dunning_levels() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_dunning_levels(NEW.id);
  RETURN NULL;
END $$;
CREATE TRIGGER tenant_dunning_levels AFTER INSERT ON tenants FOR EACH ROW EXECUTE FUNCTION seed_tenant_dunning_levels();
SELECT seed_dunning_levels(id) FROM tenants;

-- ------------------------------------------------------------------ runs, letters and letter lines (append-only)
-- A run is recorded only when it is issued (the preview is read-only). Each letter snapshots the customer, the level,
-- the rendered subject and body and the total; each line snapshots one invoice with its open amount at issue and the
-- level the invoice reached with this letter (the invoice's current level is the highest level_no of its lines).
CREATE TABLE dunning_runs (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  as_of date NOT NULL,
  letter_count integer NOT NULL CHECK (letter_count > 0),
  total_amount numeric(20,6) NOT NULL CHECK (total_amount > 0),
  holds_placed integer NOT NULL DEFAULT 0 CHECK (holds_placed >= 0),
  notes text NOT NULL DEFAULT '' CHECK (length(notes) <= 400),
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number)
);
CREATE INDEX dunning_runs_tenant_created ON dunning_runs(tenant_id, created_at DESC, id DESC);

CREATE TABLE dunning_letters (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  run_id text NOT NULL,
  customer_id text NOT NULL,
  level_id text NOT NULL,
  level_no integer NOT NULL CHECK (level_no BETWEEN 1 AND 9),
  level_name text NOT NULL,
  customer_name text NOT NULL,
  billing_address text,
  subject text NOT NULL,
  body text NOT NULL,
  invoice_count integer NOT NULL CHECK (invoice_count > 0),
  total_amount numeric(20,6) NOT NULL CHECK (total_amount > 0),
  hold_placed boolean NOT NULL DEFAULT false,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, run_id, customer_id),
  FOREIGN KEY (tenant_id, run_id) REFERENCES dunning_runs(tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, level_id) REFERENCES dunning_levels(tenant_id, id)
);
CREATE INDEX dunning_letters_tenant_run ON dunning_letters(tenant_id, run_id, customer_name);
CREATE INDEX dunning_letters_tenant_customer ON dunning_letters(tenant_id, customer_id, created_at DESC, id DESC);

CREATE TABLE dunning_letter_lines (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  letter_id text NOT NULL,
  invoice_id text NOT NULL,
  invoice_number text NOT NULL,
  invoice_date date NOT NULL,
  due_date date NOT NULL,
  customer_reference text,
  days_overdue integer NOT NULL CHECK (days_overdue > 0),
  open_amount numeric(20,6) NOT NULL CHECK (open_amount > 0),
  level_no integer NOT NULL CHECK (level_no BETWEEN 1 AND 9),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, letter_id, invoice_id),
  FOREIGN KEY (tenant_id, letter_id) REFERENCES dunning_letters(tenant_id, id),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES customer_invoices(tenant_id, id)
);
CREATE INDEX dunning_letter_lines_tenant_invoice ON dunning_letter_lines(tenant_id, invoice_id, level_no);

CREATE TRIGGER dunning_runs_immutable BEFORE UPDATE OR DELETE ON dunning_runs
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER dunning_letters_immutable BEFORE UPDATE OR DELETE ON dunning_letters
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER dunning_letter_lines_immutable BEFORE UPDATE OR DELETE ON dunning_letter_lines
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ blocks, disputes and holds
-- A dunning block keeps a customer out of runs until until_date (inclusive) or until it is ended early. A dispute keeps
-- one invoice out of runs while it is open (one open dispute per invoice). A credit hold is placed when a letter of a
-- level with place_hold is issued and stays until FINANCE/ADMIN lifts it with a reason (one active hold per customer);
-- it is a warning for sales, never a block. None of them is ever deleted: an ended, resolved or lifted row is frozen.
CREATE TABLE dunning_blocks (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  customer_id text NOT NULL,
  reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 5 AND 400),
  until_date date NOT NULL,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  ended_by text REFERENCES users(id),
  ended_at timestamptz,
  end_reason text CHECK (end_reason IS NULL OR length(btrim(end_reason)) BETWEEN 5 AND 400),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  CHECK ((ended_at IS NULL) = (ended_by IS NULL)),
  CHECK ((ended_at IS NULL) = (end_reason IS NULL))
);
CREATE INDEX dunning_blocks_tenant_customer ON dunning_blocks(tenant_id, customer_id, until_date);
CREATE INDEX dunning_blocks_tenant_created ON dunning_blocks(tenant_id, created_at DESC, id DESC);

CREATE TABLE dunning_disputes (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  invoice_id text NOT NULL,
  customer_id text NOT NULL,
  note text NOT NULL CHECK (length(btrim(note)) BETWEEN 5 AND 400),
  opened_by text NOT NULL REFERENCES users(id),
  opened_at timestamptz NOT NULL DEFAULT now(),
  resolved_by text REFERENCES users(id),
  resolved_at timestamptz,
  resolution text CHECK (resolution IS NULL OR length(btrim(resolution)) BETWEEN 5 AND 400),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES customer_invoices(tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  CHECK ((resolved_at IS NULL) = (resolved_by IS NULL)),
  CHECK ((resolved_at IS NULL) = (resolution IS NULL))
);
CREATE UNIQUE INDEX dunning_disputes_one_open ON dunning_disputes(tenant_id, invoice_id) WHERE resolved_at IS NULL;
CREATE INDEX dunning_disputes_tenant_opened ON dunning_disputes(tenant_id, opened_at DESC, id DESC);

CREATE TABLE dunning_holds (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  customer_id text NOT NULL,
  letter_id text NOT NULL,
  level_no integer NOT NULL CHECK (level_no BETWEEN 1 AND 9),
  level_name text NOT NULL,
  placed_by text NOT NULL REFERENCES users(id),
  placed_at timestamptz NOT NULL DEFAULT now(),
  lifted_by text REFERENCES users(id),
  lifted_at timestamptz,
  lift_reason text CHECK (lift_reason IS NULL OR length(btrim(lift_reason)) BETWEEN 5 AND 400),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, letter_id) REFERENCES dunning_letters(tenant_id, id),
  CHECK ((lifted_at IS NULL) = (lifted_by IS NULL)),
  CHECK ((lifted_at IS NULL) = (lift_reason IS NULL))
);
CREATE UNIQUE INDEX dunning_holds_one_active ON dunning_holds(tenant_id, customer_id) WHERE lifted_at IS NULL;
CREATE INDEX dunning_holds_tenant_placed ON dunning_holds(tenant_id, placed_at DESC, id DESC);

-- Blocks, disputes and holds are never deleted; the only change is closing an open row once (ended, resolved,
-- lifted) with every other column unchanged.
CREATE FUNCTION protect_dunning_closable() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_old jsonb := to_jsonb(OLD);
  v_new jsonb := to_jsonb(NEW);
  v_closed text := TG_ARGV[0];
  v_closing text[] := TG_ARGV[1:array_length(TG_ARGV, 1)];
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Dunning history is permanent and cannot be deleted';
  END IF;
  IF v_old ->> v_closed IS NOT NULL THEN
    RAISE EXCEPTION 'This dunning record is closed; its history is immutable';
  END IF;
  IF (v_old - v_closing) IS DISTINCT FROM (v_new - v_closing) THEN
    RAISE EXCEPTION 'Only closing this dunning record can change it';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER dunning_block_guard BEFORE UPDATE OR DELETE ON dunning_blocks
  FOR EACH ROW EXECUTE FUNCTION protect_dunning_closable('ended_at', 'ended_at', 'ended_by', 'end_reason');
CREATE TRIGGER dunning_dispute_guard BEFORE UPDATE OR DELETE ON dunning_disputes
  FOR EACH ROW EXECUTE FUNCTION protect_dunning_closable('resolved_at', 'resolved_at', 'resolved_by', 'resolution');
CREATE TRIGGER dunning_hold_guard BEFORE UPDATE OR DELETE ON dunning_holds
  FOR EACH ROW EXECUTE FUNCTION protect_dunning_closable('lifted_at', 'lifted_at', 'lifted_by', 'lift_reason');

-- Whether a customer is on dunning credit hold now (for warnings in other features; sales never blocks on it).
CREATE FUNCTION customer_dunning_hold(p_tenant text, p_customer text) RETURNS boolean LANGUAGE sql STABLE AS $$
  SELECT EXISTS (SELECT 1 FROM dunning_holds
                 WHERE tenant_id = p_tenant AND customer_id = p_customer AND lifted_at IS NULL)
$$;
