-- V80 (built as V50) Phase 4 bank reconciliation: bank accounts registered for reconciliation, bank statement CSV imports (rows sent as
-- JSON after a column mapping in the browser; no file storage), matching of statement lines to the posted ledger lines of
-- the bank account (the cash book), bank charge and interest journals through the manual-journal path, and
-- reconciliations per statement end date that lock what they cleared once finalised.
--
-- Nothing here posts to the ledger directly. A charge or interest journal is a V24 manual journal (independent approval
-- per the MANUAL_JOURNAL policy); when it posts, the trigger below matches it to the statement line it came from.
-- Reconciled (locked) ledger lines cannot be reversed: neither the entry (V24 reversal) nor the receipt, payment or
-- refund that posted it (their reversal) until an administrator reopens the reconciliation.

-- ------------------------------------------------------------------ chart: two new posting codes
-- Added by their own seed function and tenant trigger (like V48), never by replacing seed_chart_of_accounts; "if
-- missing": an existing account with the code is left as it is. The trigger name sorts after tenant_chart_of_accounts,
-- so the INCOME and EXPENSES headers already exist when a new tenant's accounts are linked to them.
CREATE FUNCTION seed_bank_reconciliation_accounts(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO gl_accounts(id, tenant_id, code, name, type, contra, postable, system, description)
  VALUES (gen_random_uuid()::text, p_tenant, 'BANK_CHARGES', 'Bank charges', 'EXPENSE',
          false, true, true, 'Bank fees and charges recorded from bank statements (V80)'),
         (gen_random_uuid()::text, p_tenant, 'INTEREST_INCOME', 'Interest received', 'INCOME',
          false, true, true, 'Interest credited by the bank, recorded from bank statements (V80)')
  ON CONFLICT (tenant_id, code) DO NOTHING;
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'BANK_CHARGES' AND g.parent_id IS NULL AND g.type = 'EXPENSE'
    AND p.tenant_id = p_tenant AND p.code = 'EXPENSES' AND NOT p.postable AND p.type = 'EXPENSE';
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'INTEREST_INCOME' AND g.parent_id IS NULL AND g.type = 'INCOME'
    AND p.tenant_id = p_tenant AND p.code = 'INCOME' AND NOT p.postable AND p.type = 'INCOME';
END $$;

CREATE FUNCTION seed_tenant_bank_reconciliation_accounts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_bank_reconciliation_accounts(NEW.id);
  RETURN NULL;
END $$;
CREATE TRIGGER tenant_seed_bank_reconciliation_accounts AFTER INSERT ON tenants
  FOR EACH ROW EXECUTE FUNCTION seed_tenant_bank_reconciliation_accounts();
SELECT seed_bank_reconciliation_accounts(id) FROM tenants;

-- Journal lines get a tenant-composite key so that a match can never point into another tenant's ledger.
ALTER TABLE journal_lines ADD CONSTRAINT journal_lines_tenant_id_key UNIQUE (tenant_id, id);

-- ------------------------------------------------------------------ bank accounts
-- One row per ledger account reconciled against a bank. Only the last four digits of the bank account number are kept.
-- The opening reconciled balance is the bank (and book) balance agreed on the opening date: ledger lines and statement
-- lines on or before it are not reconciled here.
CREATE TABLE bank_accounts (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  gl_account_id text NOT NULL,
  bank_name text NOT NULL CHECK (length(btrim(bank_name)) BETWEEN 1 AND 120),
  account_last4 text NOT NULL CHECK (account_last4 ~ '^[0-9]{4}$'),
  currency text NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
  opening_date date NOT NULL,
  opening_balance numeric(20,6) NOT NULL,
  active boolean NOT NULL DEFAULT true,
  import_template jsonb,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, gl_account_id),
  FOREIGN KEY (tenant_id, gl_account_id) REFERENCES gl_accounts(tenant_id, id)
);

CREATE FUNCTION protect_bank_account() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Bank account % is kept for its reconciliation history; deactivate it instead', OLD.bank_name;
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.gl_account_id <> OLD.gl_account_id THEN
    RAISE EXCEPTION 'A bank account keeps its ledger account';
  END IF;
  IF (NEW.opening_date <> OLD.opening_date OR NEW.opening_balance <> OLD.opening_balance)
     AND EXISTS (SELECT 1 FROM bank_reconciliations r WHERE r.tenant_id = OLD.tenant_id
                   AND r.bank_account_id = OLD.id AND r.status = 'FINALISED') THEN
    RAISE EXCEPTION 'The opening balance of % cannot change after a reconciliation was finalised', OLD.bank_name;
  END IF;
  RETURN NEW;
END $$;

-- ------------------------------------------------------------------ statement imports and lines
CREATE TABLE bank_statement_imports (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  bank_account_id text NOT NULL,
  number text NOT NULL,
  status text NOT NULL DEFAULT 'IMPORTED' CHECK (status IN ('IMPORTED', 'DELETED')),
  file_name text NOT NULL DEFAULT '' CHECK (length(file_name) <= 200),
  period_from date,
  period_to date,
  line_count integer NOT NULL DEFAULT 0 CHECK (line_count >= 0),
  skipped_count integer NOT NULL DEFAULT 0 CHECK (skipped_count >= 0),
  total_amount numeric(20,6) NOT NULL DEFAULT 0,
  opening_balance numeric(20,6),
  closing_balance numeric(20,6),
  balance_source text NOT NULL DEFAULT 'NONE' CHECK (balance_source IN ('NONE', 'RUNNING', 'DECLARED')),
  mapping jsonb NOT NULL,
  report jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  deleted_by text REFERENCES users(id),
  deleted_at timestamptz,
  delete_reason text,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, bank_account_id) REFERENCES bank_accounts(tenant_id, id),
  CHECK ((status = 'DELETED') = (deleted_at IS NOT NULL AND deleted_by IS NOT NULL AND delete_reason IS NOT NULL))
);
CREATE INDEX bank_statement_imports_account ON bank_statement_imports(tenant_id, bank_account_id, created_at DESC, id DESC);

CREATE TABLE bank_reconciliations (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  bank_account_id text NOT NULL,
  number text NOT NULL,
  end_date date NOT NULL,
  status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'PENDING_APPROVAL', 'FINALISED')),
  declared_balance numeric(20,6),
  -- Figures frozen when finalised (the live figures are computed while it is open).
  statement_balance numeric(20,6),
  book_balance numeric(20,6),
  outstanding_deposits numeric(20,6),
  unpresented_payments numeric(20,6),
  unrecorded_items numeric(20,6),
  difference numeric(20,6),
  version integer NOT NULL DEFAULT 1 CHECK (version >= 1),
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  submitted_by text REFERENCES users(id),
  submitted_at timestamptz,
  approval_reason text,
  finalised_by text REFERENCES users(id),
  approved_by text REFERENCES users(id),
  finalised_at timestamptz,
  returned_by text REFERENCES users(id),
  returned_at timestamptz,
  return_reason text,
  reopened_by text REFERENCES users(id),
  reopened_at timestamptz,
  reopen_reason text,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, bank_account_id) REFERENCES bank_accounts(tenant_id, id),
  CHECK (approved_by IS NULL OR approved_by <> submitted_by),
  CHECK (status <> 'FINALISED' OR (finalised_at IS NOT NULL AND finalised_by IS NOT NULL AND difference = 0))
);
-- One reconciliation in progress per bank account; one finalised reconciliation per account and end date.
CREATE UNIQUE INDEX bank_reconciliations_one_open ON bank_reconciliations(tenant_id, bank_account_id)
  WHERE status <> 'FINALISED';
CREATE UNIQUE INDEX bank_reconciliations_one_per_date ON bank_reconciliations(tenant_id, bank_account_id, end_date);
CREATE INDEX bank_reconciliations_account ON bank_reconciliations(tenant_id, bank_account_id, end_date DESC, id DESC);

CREATE TRIGGER bank_account_guard BEFORE UPDATE OR DELETE ON bank_accounts
  FOR EACH ROW EXECUTE FUNCTION protect_bank_account();

-- A match pairs statement lines with ledger lines of equal sum. cleared_on = the latest date of all its lines: the match
-- clears both sides in a reconciliation ending on or after that date. reconciliation_id is set while a finalised
-- reconciliation locks it.
CREATE TABLE bank_matches (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  bank_account_id text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('MANUAL', 'SUGGESTED', 'JOURNAL')),
  rule text NOT NULL DEFAULT '' CHECK (length(rule) <= 400),
  score integer CHECK (score BETWEEN 0 AND 100),
  amount numeric(20,6) NOT NULL,
  cleared_on date NOT NULL,
  reconciliation_id text,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, bank_account_id) REFERENCES bank_accounts(tenant_id, id),
  FOREIGN KEY (tenant_id, reconciliation_id) REFERENCES bank_reconciliations(tenant_id, id)
);
CREATE INDEX bank_matches_account ON bank_matches(tenant_id, bank_account_id, cleared_on);
CREATE INDEX bank_matches_reconciliation ON bank_matches(tenant_id, reconciliation_id);

CREATE TABLE bank_statement_lines (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  bank_account_id text NOT NULL,
  import_id text NOT NULL,
  line_no integer NOT NULL CHECK (line_no >= 1),
  row_no integer NOT NULL CHECK (row_no >= 1),
  txn_date date NOT NULL,
  description text NOT NULL DEFAULT '' CHECK (length(description) <= 500),
  reference text NOT NULL DEFAULT '' CHECK (length(reference) <= 200),
  amount numeric(20,6) NOT NULL CHECK (amount <> 0),
  running_balance numeric(20,6),
  fingerprint text NOT NULL,
  match_id text,
  journal_id text,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, import_id, line_no),
  FOREIGN KEY (tenant_id, bank_account_id) REFERENCES bank_accounts(tenant_id, id),
  FOREIGN KEY (tenant_id, import_id) REFERENCES bank_statement_imports(tenant_id, id),
  FOREIGN KEY (tenant_id, match_id) REFERENCES bank_matches(tenant_id, id),
  FOREIGN KEY (tenant_id, journal_id) REFERENCES manual_journals(tenant_id, id)
);
CREATE INDEX bank_statement_lines_account ON bank_statement_lines(tenant_id, bank_account_id, txn_date, id);
CREATE INDEX bank_statement_lines_fingerprint ON bank_statement_lines(tenant_id, bank_account_id, fingerprint);
CREATE INDEX bank_statement_lines_unmatched ON bank_statement_lines(tenant_id, bank_account_id, txn_date)
  WHERE match_id IS NULL;
CREATE INDEX bank_statement_lines_match ON bank_statement_lines(tenant_id, match_id);
CREATE INDEX bank_statement_lines_journal ON bank_statement_lines(tenant_id, journal_id) WHERE journal_id IS NOT NULL;

CREATE TABLE bank_match_ledger_lines (
  tenant_id text NOT NULL REFERENCES tenants(id),
  match_id text NOT NULL,
  journal_line_id text NOT NULL,
  PRIMARY KEY (tenant_id, journal_line_id),
  FOREIGN KEY (tenant_id, match_id) REFERENCES bank_matches(tenant_id, id) ON DELETE CASCADE,
  FOREIGN KEY (tenant_id, journal_line_id) REFERENCES journal_lines(tenant_id, id)
);
CREATE INDEX bank_match_ledger_lines_match ON bank_match_ledger_lines(tenant_id, match_id);

-- What a finalised reconciliation listed as outstanding (frozen per finalisation; a reopened and finalised-again
-- reconciliation adds a new version).
CREATE TABLE bank_reconciliation_items (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  reconciliation_id text NOT NULL,
  version integer NOT NULL,
  kind text NOT NULL CHECK (kind IN ('OUTSTANDING_DEPOSIT', 'UNPRESENTED_PAYMENT', 'UNRECORDED_ITEM')),
  item_date date NOT NULL,
  document text NOT NULL DEFAULT '',
  description text NOT NULL DEFAULT '',
  amount numeric(20,6) NOT NULL,
  journal_line_id text,
  statement_line_id text,
  FOREIGN KEY (tenant_id, reconciliation_id) REFERENCES bank_reconciliations(tenant_id, id)
);
CREATE INDEX bank_reconciliation_items_rec ON bank_reconciliation_items(tenant_id, reconciliation_id, version, kind);
CREATE TRIGGER bank_reconciliation_items_immutable BEFORE UPDATE OR DELETE ON bank_reconciliation_items
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ guards
-- A finalised reconciliation is frozen: it only reopens (back to OPEN with the reopening fields, a new version) and is
-- never deleted; an open one may be deleted.
CREATE FUNCTION protect_bank_reconciliation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF OLD.status <> 'OPEN' THEN
      RAISE EXCEPTION 'Reconciliation % is %; only an open reconciliation can be deleted', OLD.number,
        lower(replace(OLD.status, '_', ' '));
    END IF;
    RETURN OLD;
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.bank_account_id <> OLD.bank_account_id
     OR NEW.number <> OLD.number THEN
    RAISE EXCEPTION 'A reconciliation keeps its identity';
  END IF;
  IF OLD.status = 'FINALISED' AND NOT (NEW.status = 'OPEN' AND NEW.reopened_at IS NOT NULL
       AND NEW.reopened_at IS DISTINCT FROM OLD.reopened_at AND NEW.version = OLD.version + 1
       AND NEW.end_date = OLD.end_date) THEN
    RAISE EXCEPTION 'Reconciliation % is finalised; an administrator must reopen it first', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER bank_reconciliation_guard BEFORE UPDATE OR DELETE ON bank_reconciliations
  FOR EACH ROW EXECUTE FUNCTION protect_bank_reconciliation();

-- A locked match (part of a finalised reconciliation) cannot be undone; the lock is released only while its
-- reconciliation is no longer finalised (reopened).
CREATE FUNCTION protect_bank_match() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_number text;
BEGIN
  IF OLD.reconciliation_id IS NOT NULL THEN
    SELECT number INTO v_number FROM bank_reconciliations
    WHERE tenant_id = OLD.tenant_id AND id = OLD.reconciliation_id AND status = 'FINALISED';
    IF v_number IS NOT NULL AND (TG_OP = 'DELETE' OR NEW.reconciliation_id IS DISTINCT FROM OLD.reconciliation_id) THEN
      RAISE EXCEPTION 'This match is part of the finalised bank reconciliation %; reopen it first', v_number;
    END IF;
  END IF;
  IF TG_OP = 'DELETE' THEN
    RETURN OLD;
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.bank_account_id <> OLD.bank_account_id
     OR NEW.amount <> OLD.amount OR NEW.cleared_on <> OLD.cleared_on THEN
    RAISE EXCEPTION 'A bank match is unmatched and matched again, never changed';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER bank_match_guard BEFORE UPDATE OR DELETE ON bank_matches
  FOR EACH ROW EXECUTE FUNCTION protect_bank_match();

-- The reconciliation number locking a statement line's or ledger line's match, or null.
CREATE FUNCTION bank_match_lock(p_tenant text, p_match text) RETURNS text LANGUAGE sql STABLE AS $$
  SELECT r.number FROM bank_matches m
  JOIN bank_reconciliations r ON r.tenant_id = m.tenant_id AND r.id = m.reconciliation_id
  WHERE m.tenant_id = p_tenant AND m.id = p_match AND r.status = 'FINALISED'
$$;

CREATE FUNCTION protect_bank_statement_line() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_number text;
BEGIN
  IF OLD.match_id IS NOT NULL AND (TG_OP = 'DELETE' OR NEW.match_id IS DISTINCT FROM OLD.match_id) THEN
    v_number := bank_match_lock(OLD.tenant_id, OLD.match_id);
    IF v_number IS NOT NULL THEN
      RAISE EXCEPTION 'Statement line of % is reconciled in %; reopen that reconciliation first', OLD.txn_date, v_number;
    END IF;
  END IF;
  IF TG_OP = 'DELETE' THEN
    RETURN OLD;
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.bank_account_id <> OLD.bank_account_id
     OR NEW.import_id <> OLD.import_id OR NEW.txn_date <> OLD.txn_date OR NEW.amount <> OLD.amount
     OR NEW.description <> OLD.description OR NEW.reference <> OLD.reference OR NEW.fingerprint <> OLD.fingerprint
     OR NEW.running_balance IS DISTINCT FROM OLD.running_balance THEN
    RAISE EXCEPTION 'Imported statement lines are not edited; delete the import and import it again';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER bank_statement_line_guard BEFORE UPDATE OR DELETE ON bank_statement_lines
  FOR EACH ROW EXECUTE FUNCTION protect_bank_statement_line();

CREATE FUNCTION protect_bank_match_ledger_line() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_number text;
BEGIN
  v_number := bank_match_lock(OLD.tenant_id, OLD.match_id);
  IF v_number IS NOT NULL THEN
    RAISE EXCEPTION 'This ledger line is reconciled in %; reopen that reconciliation first', v_number;
  END IF;
  IF TG_OP = 'UPDATE' THEN
    RAISE EXCEPTION 'A bank match is unmatched and matched again, never changed';
  END IF;
  RETURN OLD;
END $$;
CREATE TRIGGER bank_match_ledger_line_guard BEFORE UPDATE OR DELETE ON bank_match_ledger_lines
  FOR EACH ROW EXECUTE FUNCTION protect_bank_match_ledger_line();

-- ------------------------------------------------------------------ reversal of reconciled postings
-- The finalised reconciliation (number) that locks any bank line of a journal entry, or null.
CREATE FUNCTION bank_reconciled_entry(p_tenant text, p_entry text) RETURNS text LANGUAGE sql STABLE AS $$
  SELECT r.number FROM journal_lines l
  JOIN bank_match_ledger_lines ml ON ml.tenant_id = l.tenant_id AND ml.journal_line_id = l.id
  JOIN bank_matches m ON m.tenant_id = ml.tenant_id AND m.id = ml.match_id
  JOIN bank_reconciliations r ON r.tenant_id = m.tenant_id AND r.id = m.reconciliation_id
  WHERE l.tenant_id = p_tenant AND l.entry_id = p_entry AND r.status = 'FINALISED'
  ORDER BY r.end_date DESC
  LIMIT 1
$$;

-- A V24 reversal (source REVERSAL) of an entry with reconciled bank lines is refused.
CREATE FUNCTION refuse_reversing_reconciled_entry() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_number text;
BEGIN
  IF NEW.reverses_entry_id IS NOT NULL THEN
    v_number := bank_reconciled_entry(NEW.tenant_id, NEW.reverses_entry_id);
    IF v_number IS NOT NULL THEN
      RAISE EXCEPTION 'Entry % has bank lines reconciled in %; an administrator must reopen that reconciliation before it can be reversed',
        NEW.reference, v_number;
    END IF;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER journal_entries_bank_reconciled BEFORE INSERT ON journal_entries
  FOR EACH ROW EXECUTE FUNCTION refuse_reversing_reconciled_entry();

-- Reversing a receipt, supplier payment or refund whose bank line is reconciled is refused the same way.
CREATE FUNCTION refuse_reversing_reconciled_document() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_number text;
BEGIN
  IF OLD.reversal_entry_id IS NULL AND NEW.reversal_entry_id IS NOT NULL AND OLD.entry_id IS NOT NULL THEN
    v_number := bank_reconciled_entry(OLD.tenant_id, OLD.entry_id);
    IF v_number IS NOT NULL THEN
      RAISE EXCEPTION '% % is reconciled in the bank reconciliation %; an administrator must reopen that reconciliation before it can be reversed',
        TG_ARGV[0], OLD.number, v_number;
    END IF;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER customer_receipts_bank_reconciled BEFORE UPDATE OF reversal_entry_id ON customer_receipts
  FOR EACH ROW EXECUTE FUNCTION refuse_reversing_reconciled_document('Receipt');
CREATE TRIGGER supplier_payments_bank_reconciled BEFORE UPDATE OF reversal_entry_id ON supplier_payments
  FOR EACH ROW EXECUTE FUNCTION refuse_reversing_reconciled_document('Payment');
CREATE TRIGGER customer_refunds_bank_reconciled BEFORE UPDATE OF reversal_entry_id ON customer_refunds
  FOR EACH ROW EXECUTE FUNCTION refuse_reversing_reconciled_document('Refund');
CREATE TRIGGER supplier_refunds_bank_reconciled BEFORE UPDATE OF reversal_entry_id ON supplier_refunds
  FOR EACH ROW EXECUTE FUNCTION refuse_reversing_reconciled_document('Refund');

-- ------------------------------------------------------------------ journals created from statement lines
-- When a manual journal created from a statement line posts, its bank lines are matched to that line (kind JOURNAL)
-- when they add up to the line's amount; when it is cancelled the line is free again for a new journal.
CREATE FUNCTION bank_match_posted_journal() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_line record;
  v_code text;
  v_sum numeric;
  v_last date;
  v_match text;
  v_user text;
BEGIN
  IF NEW.status = 'CANCELLED' AND OLD.status <> 'CANCELLED' THEN
    UPDATE bank_statement_lines SET journal_id = NULL WHERE tenant_id = NEW.tenant_id AND journal_id = NEW.id;
    RETURN NULL;
  END IF;
  IF NOT (NEW.status = 'POSTED' AND OLD.status <> 'POSTED') THEN
    RETURN NULL;
  END IF;
  v_user := COALESCE(NEW.approved_by, NEW.submitted_by, NEW.created_by);
  FOR v_line IN
    SELECT * FROM bank_statement_lines
    WHERE tenant_id = NEW.tenant_id AND journal_id = NEW.id AND match_id IS NULL
    ORDER BY txn_date, id
  LOOP
    SELECT g.code INTO v_code FROM bank_accounts b
    JOIN gl_accounts g ON g.tenant_id = b.tenant_id AND g.id = b.gl_account_id
    WHERE b.tenant_id = v_line.tenant_id AND b.id = v_line.bank_account_id;
    SELECT COALESCE(SUM(l.debit - l.credit), 0) INTO v_sum FROM journal_lines l
    WHERE l.tenant_id = NEW.tenant_id AND l.entry_id = NEW.entry_id AND l.account = v_code
      AND NOT EXISTS (SELECT 1 FROM bank_match_ledger_lines ml
                      WHERE ml.tenant_id = l.tenant_id AND ml.journal_line_id = l.id);
    IF v_sum = v_line.amount THEN
      v_match := gen_random_uuid()::text;
      v_last := GREATEST(v_line.txn_date, NEW.posting_date);
      INSERT INTO bank_matches(id, tenant_id, bank_account_id, kind, rule, score, amount, cleared_on, created_by)
      VALUES (v_match, NEW.tenant_id, v_line.bank_account_id, 'JOURNAL',
              'Journal ' || NEW.number || ' was created from this statement line', 100, v_line.amount, v_last, v_user);
      INSERT INTO bank_match_ledger_lines(tenant_id, match_id, journal_line_id)
      SELECT l.tenant_id, v_match, l.id FROM journal_lines l
      WHERE l.tenant_id = NEW.tenant_id AND l.entry_id = NEW.entry_id AND l.account = v_code
        AND NOT EXISTS (SELECT 1 FROM bank_match_ledger_lines ml
                        WHERE ml.tenant_id = l.tenant_id AND ml.journal_line_id = l.id);
      UPDATE bank_statement_lines SET match_id = v_match WHERE tenant_id = NEW.tenant_id AND id = v_line.id;
      -- Attributed like every audit row since V68 (EP-1b): the user id and email, and the record (the journal).
      INSERT INTO audit_events(id, tenant_id, actor, action, reference, detail, actor_id, actor_email, entity_type,
                               entity_id)
      VALUES (gen_random_uuid()::text, NEW.tenant_id, COALESCE((SELECT name FROM users WHERE id = v_user), 'System'),
              'BANK_LINE_MATCHED_BY_JOURNAL', NEW.number,
              'Statement line of ' || v_line.txn_date || ' (Rs. ' || to_char(v_line.amount, 'FM999999999990.00')
                || ') matched to the posted journal',
              v_user, (SELECT NULLIF(email, '') FROM users WHERE id = v_user), 'MANUAL_JOURNAL', NEW.id);
    END IF;
  END LOOP;
  RETURN NULL;
END $$;
CREATE TRIGGER manual_journals_bank_match AFTER UPDATE OF status ON manual_journals
  FOR EACH ROW EXECUTE FUNCTION bank_match_posted_journal();
