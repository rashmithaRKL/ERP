-- V79 (built as V49) Phase 4 year-end close and annual statements.
--
--   fiscal_year_settings        the workspace's fiscal-year start month (no row = April, the Sri Lankan year); fixed
--                               while a fiscal year is closed or being closed
--   fiscal_years                one row per fiscal year that has been prepared for closing (other years are derived
--                               from the start month and are OPEN): OPEN, CLOSING (closing journal awaiting
--                               approval), CLOSED (locked) or REOPENED
--   fiscal_year_closings        each preparation of a closing journal: PENDING -> POSTED (independent approval) ->
--                               REVERSED (the year was reopened), or PENDING -> CANCELLED
--   fiscal_year_closing_lines   the closing journal's lines as prepared (one per income and expense account with a
--                               balance for the year, then retained earnings); posted history
--
-- The closing journal is a journal entry with the new source CLOSING, dated the last day of the year. It is posted
-- inside the year's closed accounting periods (every month must be closed before a year can close), so the posting
-- guard exempts exactly the CLOSING entry and the REVERSAL of a CLOSING entry from the period lock; nothing is exempt
-- from the new year lock: no entry may be dated inside a CLOSED fiscal year. Java repeats both rules
-- (platform.Store#openPeriod and #journal); the database is the last line of defence.
--
-- gl_accounts gains an optional cash_flow_category for the statement of cash flows (indirect method). NULL means the
-- automatic default: CASH for the cash-book accounts (BANK, CASH and the asset accounts grouped with them), NON_CASH for
-- contra assets (accumulated depreciation), OPERATING for other assets and liabilities, FINANCING for equity.

-- ------------------------------------------------------------------ journal source CLOSING
ALTER TABLE journal_entries DROP CONSTRAINT journal_entries_source_check;
ALTER TABLE journal_entries ADD CONSTRAINT journal_entries_source_check
  CHECK (source IN ('SYSTEM','MANUAL','REVERSAL','CLOSING'));

-- ------------------------------------------------------------------ retained earnings (system account)
-- V24 already seeds RETAINED_EARNINGS for every tenant; this makes sure it exists (and is a system equity account) the
-- way V48 adds its accounts: its own seed function and tenant trigger, no renumbering, seed_chart_of_accounts untouched.
-- "Current earnings" (income less expenses not yet closed) stays a computed line of the statements, not an account.
CREATE FUNCTION seed_year_end_accounts(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO gl_accounts(id, tenant_id, code, name, type, contra, postable, system, description)
  VALUES (gen_random_uuid()::text, p_tenant, 'RETAINED_EARNINGS', 'Retained earnings', 'EQUITY', false, true, true,
          'Profit or loss of closed fiscal years, moved here by the year-end closing journal (V79)')
  ON CONFLICT (tenant_id, code) DO NOTHING;
  UPDATE gl_accounts SET system = true, active = true
  WHERE tenant_id = p_tenant AND code = 'RETAINED_EARNINGS' AND type = 'EQUITY' AND postable AND NOT system;
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'RETAINED_EARNINGS' AND g.parent_id IS NULL AND g.type = 'EQUITY'
    AND p.tenant_id = p_tenant AND p.code = 'EQUITY' AND NOT p.postable AND p.type = 'EQUITY';
END $$;

CREATE FUNCTION seed_tenant_year_end_accounts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_year_end_accounts(NEW.id);
  RETURN NULL;
END $$;
CREATE TRIGGER tenant_year_end_accounts AFTER INSERT ON tenants
  FOR EACH ROW EXECUTE FUNCTION seed_tenant_year_end_accounts();
SELECT seed_year_end_accounts(id) FROM tenants;

-- ------------------------------------------------------------------ cash-flow category of accounts
ALTER TABLE gl_accounts ADD COLUMN cash_flow_category text
  CHECK (cash_flow_category IN ('CASH','OPERATING','NON_CASH','INVESTING','FINANCING'));

-- ------------------------------------------------------------------ fiscal-year setting
CREATE TABLE fiscal_year_settings (
  tenant_id text PRIMARY KEY REFERENCES tenants(id),
  start_month integer NOT NULL CHECK (start_month BETWEEN 1 AND 12),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now()
);

-- ------------------------------------------------------------------ fiscal years
-- A year runs for twelve months from the first day of its start month. label: '2025/26' (or '2025' for a calendar
-- year). Years are never deleted and keep their dates; the status follows the closing commands.
CREATE TABLE fiscal_years (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  label text NOT NULL CHECK (length(label) BETWEEN 4 AND 20),
  start_date date NOT NULL,
  end_date date NOT NULL,
  status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSING','CLOSED','REOPENED')),
  closed_by text REFERENCES users(id),
  closed_at timestamptz,
  reopened_by text REFERENCES users(id),
  reopened_at timestamptz,
  reopen_reason text CHECK (reopen_reason IS NULL OR length(btrim(reopen_reason)) BETWEEN 5 AND 400),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, start_date),
  UNIQUE (tenant_id, end_date),
  CHECK (start_date = date_trunc('month', start_date)::date),
  CHECK (end_date = (start_date + interval '1 year' - interval '1 day')::date),
  CHECK (status <> 'CLOSED' OR (closed_by IS NOT NULL AND closed_at IS NOT NULL)),
  CHECK (status <> 'REOPENED' OR (reopened_by IS NOT NULL AND reopened_at IS NOT NULL AND reopen_reason IS NOT NULL))
);
CREATE INDEX fiscal_years_tenant_status ON fiscal_years(tenant_id, status, start_date);

-- ------------------------------------------------------------------ closing journals
CREATE TABLE fiscal_year_closings (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  fiscal_year_id text NOT NULL,
  number text NOT NULL,
  status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','POSTED','REVERSED','CANCELLED')),
  closing_date date NOT NULL,
  retained_earnings_account text NOT NULL,
  income_total numeric(20,6) NOT NULL,
  expense_total numeric(20,6) NOT NULL,
  profit numeric(20,6) NOT NULL,
  line_count integer NOT NULL CHECK (line_count >= 0),
  total_debit numeric(20,6) NOT NULL CHECK (total_debit >= 0),
  total_credit numeric(20,6) NOT NULL CHECK (total_credit >= 0),
  checks jsonb NOT NULL,
  note text NOT NULL DEFAULT '' CHECK (length(note) <= 400),
  prepared_by text NOT NULL REFERENCES users(id),
  prepared_at timestamptz NOT NULL DEFAULT now(),
  approved_by text REFERENCES users(id),
  approved_at timestamptz,
  entry_id text,
  cancelled_by text REFERENCES users(id),
  cancelled_at timestamptz,
  cancel_reason text,
  reversed_by text REFERENCES users(id),
  reversed_at timestamptz,
  reversal_reason text,
  reversal_entry_id text,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, fiscal_year_id) REFERENCES fiscal_years(tenant_id, id),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, reversal_entry_id) REFERENCES journal_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, retained_earnings_account) REFERENCES gl_accounts(tenant_id, code),
  CHECK (total_debit = total_credit),
  CHECK (profit = income_total - expense_total),
  -- Independent approval: never the person who prepared it (ADMIN included).
  CHECK (approved_by IS NULL OR approved_by <> prepared_by),
  CHECK ((status IN ('POSTED','REVERSED')) = (approved_by IS NOT NULL AND approved_at IS NOT NULL)),
  CHECK (status NOT IN ('POSTED','REVERSED') OR (entry_id IS NOT NULL) = (line_count > 0)),
  CHECK (status IN ('POSTED','REVERSED') OR entry_id IS NULL),
  CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL AND cancelled_by IS NOT NULL AND cancel_reason IS NOT NULL)),
  CHECK ((status = 'REVERSED') = (reversed_at IS NOT NULL AND reversed_by IS NOT NULL AND reversal_reason IS NOT NULL)),
  CHECK ((reversal_entry_id IS NOT NULL) = (status = 'REVERSED' AND entry_id IS NOT NULL))
);
-- One closing in progress or in force per year.
CREATE UNIQUE INDEX fiscal_year_closings_active ON fiscal_year_closings(tenant_id, fiscal_year_id)
  WHERE status IN ('PENDING','POSTED');
CREATE INDEX fiscal_year_closings_tenant_year ON fiscal_year_closings(tenant_id, fiscal_year_id, prepared_at DESC);

CREATE TABLE fiscal_year_closing_lines (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  closing_id text NOT NULL,
  line_no integer NOT NULL CHECK (line_no > 0),
  account text NOT NULL,
  account_type text NOT NULL CHECK (account_type IN ('INCOME','EXPENSE','EQUITY')),
  balance numeric(20,6) NOT NULL,
  debit numeric(20,6) NOT NULL DEFAULT 0 CHECK (debit >= 0),
  credit numeric(20,6) NOT NULL DEFAULT 0 CHECK (credit >= 0),
  CHECK ((debit = 0) <> (credit = 0)),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, closing_id, line_no),
  FOREIGN KEY (tenant_id, closing_id) REFERENCES fiscal_year_closings(tenant_id, id),
  FOREIGN KEY (tenant_id, account) REFERENCES gl_accounts(tenant_id, code)
);
CREATE TRIGGER fiscal_year_closing_lines_immutable BEFORE UPDATE OR DELETE ON fiscal_year_closing_lines
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ guards
-- Settings: never deleted; the start month changes only while no fiscal year is CLOSED or CLOSING.
CREATE FUNCTION protect_fiscal_year_settings() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_label text;
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'The fiscal-year setting cannot be deleted';
  END IF;
  IF TG_OP = 'UPDATE' AND NEW.tenant_id <> OLD.tenant_id THEN
    RAISE EXCEPTION 'The fiscal-year setting keeps its workspace';
  END IF;
  IF TG_OP = 'INSERT' OR NEW.start_month <> OLD.start_month THEN
    SELECT label INTO v_label FROM fiscal_years
    WHERE tenant_id = NEW.tenant_id AND status IN ('CLOSING','CLOSED') ORDER BY start_date LIMIT 1;
    IF FOUND THEN
      RAISE EXCEPTION 'The fiscal-year start month cannot change while fiscal year % is closed or being closed', v_label;
    END IF;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER fiscal_year_settings_guard BEFORE INSERT OR UPDATE OR DELETE ON fiscal_year_settings
  FOR EACH ROW EXECUTE FUNCTION protect_fiscal_year_settings();

-- Years: never deleted, keep their identity and dates; status moves OPEN/REOPENED -> CLOSING -> CLOSED -> REOPENED
-- (or CLOSING back to OPEN/REOPENED when the prepared journal is cancelled). CLOSING needs a PENDING closing, CLOSED a
-- POSTED one.
CREATE FUNCTION protect_fiscal_year() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Fiscal year % is part of the accounting record and cannot be deleted', OLD.label;
  END IF;
  IF TG_OP = 'UPDATE' THEN
    IF (NEW.id, NEW.tenant_id, NEW.label, NEW.start_date, NEW.end_date)
       IS DISTINCT FROM (OLD.id, OLD.tenant_id, OLD.label, OLD.start_date, OLD.end_date) THEN
      RAISE EXCEPTION 'Fiscal year % keeps its dates', OLD.label;
    END IF;
    IF NEW.status <> OLD.status AND NOT (
         (OLD.status IN ('OPEN','REOPENED') AND NEW.status = 'CLOSING')
      OR (OLD.status = 'CLOSING' AND NEW.status IN ('OPEN','REOPENED','CLOSED'))
      OR (OLD.status = 'CLOSED' AND NEW.status = 'REOPENED')) THEN
      RAISE EXCEPTION 'Fiscal year % cannot move from % to %', OLD.label, lower(OLD.status), lower(NEW.status);
    END IF;
  END IF;
  IF NEW.status = 'CLOSING' AND NOT EXISTS (
      SELECT 1 FROM fiscal_year_closings c
      WHERE c.tenant_id = NEW.tenant_id AND c.fiscal_year_id = NEW.id AND c.status = 'PENDING') THEN
    RAISE EXCEPTION 'Fiscal year % has no closing journal awaiting approval', NEW.label;
  END IF;
  IF NEW.status = 'CLOSED' AND NOT EXISTS (
      SELECT 1 FROM fiscal_year_closings c
      WHERE c.tenant_id = NEW.tenant_id AND c.fiscal_year_id = NEW.id AND c.status = 'POSTED') THEN
    RAISE EXCEPTION 'Fiscal year % has no posted closing journal', NEW.label;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER fiscal_year_guard BEFORE INSERT OR UPDATE OR DELETE ON fiscal_years
  FOR EACH ROW EXECUTE FUNCTION protect_fiscal_year();

-- Closings: never deleted; what was prepared never changes; PENDING -> POSTED | CANCELLED, POSTED -> REVERSED;
-- CANCELLED and REVERSED are final.
CREATE FUNCTION protect_fiscal_year_closing() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Closing journal % is a permanent record and cannot be deleted', OLD.number;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.fiscal_year_id, NEW.number, NEW.closing_date, NEW.retained_earnings_account,
      NEW.income_total, NEW.expense_total, NEW.profit, NEW.line_count, NEW.total_debit, NEW.total_credit,
      NEW.checks::text, NEW.note, NEW.prepared_by, NEW.prepared_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.fiscal_year_id, OLD.number, OLD.closing_date, OLD.retained_earnings_account,
      OLD.income_total, OLD.expense_total, OLD.profit, OLD.line_count, OLD.total_debit, OLD.total_credit,
      OLD.checks::text, OLD.note, OLD.prepared_by, OLD.prepared_at) THEN
    RAISE EXCEPTION 'Closing journal % keeps what was prepared; cancel it and prepare a new one', OLD.number;
  END IF;
  IF OLD.status IN ('CANCELLED','REVERSED') THEN
    RAISE EXCEPTION 'Closing journal % is %; its record is immutable', OLD.number, lower(OLD.status);
  END IF;
  IF OLD.status = 'PENDING' AND NEW.status NOT IN ('PENDING','POSTED','CANCELLED') THEN
    RAISE EXCEPTION 'Closing journal % is awaiting approval; approve or cancel it', OLD.number;
  END IF;
  IF OLD.status = 'POSTED' AND (NEW.status <> 'REVERSED'
      OR (NEW.approved_by, NEW.approved_at, NEW.entry_id) IS DISTINCT FROM (OLD.approved_by, OLD.approved_at, OLD.entry_id)) THEN
    RAISE EXCEPTION 'Closing journal % is posted; reopen the fiscal year to reverse it', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER fiscal_year_closing_guard BEFORE UPDATE OR DELETE ON fiscal_year_closings
  FOR EACH ROW EXECUTE FUNCTION protect_fiscal_year_closing();

-- ------------------------------------------------------------------ the posting guard
-- Replaces the V24 function (same trigger): (1) nothing is dated inside a CLOSED fiscal year; (2) a year-end CLOSING
-- entry, and the REVERSAL of one, are dated on the last day of a fiscal year and may post into that year's closed
-- periods; (3) every other entry keeps the V24 rule: no posting date inside a closed period.
CREATE OR REPLACE FUNCTION journal_entry_open_period() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_year text;
BEGIN
  SELECT label INTO v_year FROM fiscal_years y
  WHERE y.tenant_id = NEW.tenant_id AND y.status = 'CLOSED'
    AND y.start_date <= NEW.posting_date AND y.end_date >= NEW.posting_date
  LIMIT 1;
  IF FOUND THEN
    RAISE EXCEPTION 'The fiscal year % is closed; no posting can be dated %', v_year, NEW.posting_date;
  END IF;
  IF NEW.source = 'CLOSING' OR (NEW.source = 'REVERSAL' AND EXISTS (
      SELECT 1 FROM journal_entries r
      WHERE r.tenant_id = NEW.tenant_id AND r.id = NEW.reverses_entry_id AND r.source = 'CLOSING')) THEN
    IF NOT EXISTS (SELECT 1 FROM fiscal_years y WHERE y.tenant_id = NEW.tenant_id AND y.end_date = NEW.posting_date) THEN
      RAISE EXCEPTION 'A year-end closing entry is dated on the last day of a fiscal year';
    END IF;
    RETURN NEW;
  END IF;
  IF EXISTS (SELECT 1 FROM financial_periods p
             WHERE p.tenant_id = NEW.tenant_id AND p.closed AND p.end_date >= NEW.posting_date) THEN
    RAISE EXCEPTION 'The financial period covering % is closed', NEW.posting_date;
  END IF;
  RETURN NEW;
END $$;

-- A period that lies (even partly) inside a CLOSED fiscal year cannot be reopened: reopen the fiscal year first.
CREATE FUNCTION financial_period_outside_closed_year() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_start date;
  v_year text;
BEGIN
  IF OLD.closed AND NOT NEW.closed THEN
    SELECT MAX(end_date) + 1 INTO v_start FROM financial_periods
    WHERE tenant_id = NEW.tenant_id AND end_date < NEW.end_date;
    SELECT label INTO v_year FROM fiscal_years y
    WHERE y.tenant_id = NEW.tenant_id AND y.status = 'CLOSED'
      AND y.start_date <= NEW.end_date AND (v_start IS NULL OR y.end_date >= v_start)
    ORDER BY y.start_date DESC LIMIT 1;
    IF FOUND THEN
      RAISE EXCEPTION 'The period ending % lies in the closed fiscal year %; reopen the fiscal year first', NEW.end_date, v_year;
    END IF;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER financial_periods_closed_year BEFORE UPDATE OF closed ON financial_periods
  FOR EACH ROW EXECUTE FUNCTION financial_period_outside_closed_year();
