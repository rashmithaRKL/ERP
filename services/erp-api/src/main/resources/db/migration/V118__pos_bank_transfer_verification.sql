-- V118 (reserved as V109 on 21 December 2026, renumbered 22 December 2026) Bakery POS bank-transfer verification
-- (MB-27d, plan P0.6c). A BANK payment method can verify its transfers: its tenders then post to the new system account
-- POS_TRANSFER_CLEARING instead of the bank, and every such tender opens a PENDING transfer (database trigger, so every
-- checkout path does it). Finance verifies a transfer against an imported credit of the configured bank account (V80
-- statement import): Dr bank / Cr clearing, and the credit is matched to that posting in Banking. Rejection and expiry
-- move the clearing amount to the configured loss account. A full refund of a pending transfer (return or post-void)
-- closes it through the refund itself; partial refunds, and refunds of a decided transfer, go to cash instead.
--
-- Invariant (checked by the MB-27f daily reconciliation): the balance of POS_TRANSFER_CLEARING equals the amounts of the
-- transfers still pending (less what was refunded to them).

-- ------------------------------------------------------------------ chart: one new posting code
-- Its own seed function and tenant trigger (the V46/V84 pattern); an existing account with the code is left as it is.
-- The trigger name sorts after tenant_chart_of_accounts, so the ASSETS header exists when a new tenant's account is linked.
CREATE FUNCTION seed_pos_transfer_accounts(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO gl_accounts(id, tenant_id, code, name, type, contra, postable, system, description)
  VALUES (gen_random_uuid()::text, p_tenant, 'POS_TRANSFER_CLEARING', 'POS bank transfers awaiting verification',
          'ASSET', false, true, true,
          'Bank transfers taken at the till, until they are verified against the bank statement (V118)')
  ON CONFLICT (tenant_id, code) DO NOTHING;
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'POS_TRANSFER_CLEARING' AND g.parent_id IS NULL AND g.type = 'ASSET'
    AND p.tenant_id = p_tenant AND p.code = 'ASSETS' AND NOT p.postable AND p.type = 'ASSET';
END $$;

CREATE FUNCTION seed_tenant_pos_transfer_accounts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_pos_transfer_accounts(NEW.id);
  RETURN NULL;
END $$;
CREATE TRIGGER tenant_pos_transfer_accounts AFTER INSERT ON tenants
  FOR EACH ROW EXECUTE FUNCTION seed_tenant_pos_transfer_accounts();
SELECT seed_pos_transfer_accounts(id) FROM tenants;

-- ------------------------------------------------------------------ settings per payment method
-- One row per BANK payment method that verifies its transfers. settle_account is the method's account before
-- verification was turned on; it is restored when verification is turned off. The reference format is shown at
-- checkout: {REGISTER} (register code), {DATE} (business date yyMMdd) and {SEQ} (the register's transfer number of the
-- day, 001…), with A–Z, 0–9, / and - in between; empty = the cashier types the customer's own bank reference.
CREATE TABLE pos_transfer_settings (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  method_id text NOT NULL,
  enabled boolean NOT NULL DEFAULT true,
  bank_account_id text NOT NULL,
  settle_account text NOT NULL,
  reference_format text NOT NULL DEFAULT '{REGISTER}-{DATE}-{SEQ}'
    CHECK (reference_format = '' OR (length(reference_format) <= 40
           AND reference_format ~ '^([A-Z0-9/-]|\{REGISTER\}|\{DATE\}|\{SEQ\})+$'
           AND position('{SEQ}' IN reference_format) > 0)),
  reference_hint text NOT NULL DEFAULT '' CHECK (length(reference_hint) <= 200),
  amount_tolerance numeric(20,6) NOT NULL DEFAULT 0 CHECK (amount_tolerance >= 0 AND amount_tolerance <= 1000),
  match_window_days integer NOT NULL DEFAULT 3 CHECK (match_window_days BETWEEN 0 AND 31),
  expiry_days integer NOT NULL DEFAULT 7 CHECK (expiry_days BETWEEN 1 AND 90),
  loss_account text NOT NULL DEFAULT 'CASH_OVER_SHORT',
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, method_id),
  FOREIGN KEY (tenant_id, method_id) REFERENCES pos_payment_methods(tenant_id, id),
  FOREIGN KEY (tenant_id, bank_account_id) REFERENCES bank_accounts(tenant_id, id),
  FOREIGN KEY (tenant_id, settle_account) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, loss_account) REFERENCES gl_accounts(tenant_id, code),
  CHECK (settle_account <> 'POS_TRANSFER_CLEARING'),
  CHECK (loss_account <> 'POS_TRANSFER_CLEARING')
);

-- Settings are turned off, never deleted (their transfers keep pointing at the method and bank account).
CREATE FUNCTION protect_pos_transfer_settings() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Transfer verification settings are turned off, never deleted';
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.method_id <> OLD.method_id
     OR NEW.created_by <> OLD.created_by OR NEW.created_at <> OLD.created_at THEN
    RAISE EXCEPTION 'Transfer verification settings keep their payment method';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_transfer_settings_guard BEFORE UPDATE OR DELETE ON pos_transfer_settings
  FOR EACH ROW EXECUTE FUNCTION protect_pos_transfer_settings();
CREATE TRIGGER pos_transfer_settings_truncate_guard BEFORE TRUNCATE ON pos_transfer_settings
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- A method posts to POS_TRANSFER_CLEARING exactly while its verification is on, and then needs a reference.
CREATE FUNCTION pos_transfer_method_rules() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_enabled boolean;
BEGIN
  SELECT enabled INTO v_enabled FROM pos_transfer_settings WHERE tenant_id = NEW.tenant_id AND method_id = NEW.id;
  v_enabled := COALESCE(v_enabled, false);
  IF NEW.account = 'POS_TRANSFER_CLEARING' AND NOT v_enabled THEN
    RAISE EXCEPTION 'POS_TRANSFER_CLEARING holds bank transfers awaiting verification; turn on transfer verification for % in Accounting → Banking instead',
      NEW.name;
  END IF;
  IF v_enabled AND (NEW.type <> 'BANK' OR NEW.account <> 'POS_TRANSFER_CLEARING' OR NOT NEW.reference_required) THEN
    RAISE EXCEPTION '% verifies its bank transfers: it keeps POS_TRANSFER_CLEARING and a required reference until verification is turned off in Accounting → Banking',
      NEW.name;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_payment_method_transfer_rules BEFORE INSERT OR UPDATE ON pos_payment_methods
  FOR EACH ROW EXECUTE FUNCTION pos_transfer_method_rules();

-- ------------------------------------------------------------------ transfers
-- One row per tender posted to POS_TRANSFER_CLEARING. number = the receipt number and the tender line (FC-000123-T1).
-- PENDING → VERIFIED (statement_line_id: the bank credit, applied once), REJECTED or EXPIRED (posted to the loss
-- account) by someone other than the cashier, or REFUNDED (the whole tender refunded by a return or post-void).
CREATE TABLE pos_bank_transfers (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  sale_id text NOT NULL,
  tender_id text NOT NULL,
  session_id text NOT NULL,
  register_id text NOT NULL,
  method_id text NOT NULL,
  cashier_id text NOT NULL REFERENCES users(id),
  business_date date NOT NULL,
  amount numeric(20,6) NOT NULL CHECK (amount > 0),
  reference text NOT NULL CHECK (length(btrim(reference)) BETWEEN 1 AND 80),
  account text NOT NULL CHECK (account = 'POS_TRANSFER_CLEARING'),
  bank_account_id text NOT NULL,
  expires_on date NOT NULL,
  status text NOT NULL DEFAULT 'PENDING'
    CHECK (status IN ('PENDING', 'VERIFIED', 'REJECTED', 'EXPIRED', 'REFUNDED')),
  statement_line_id text,
  bank_account_code text,
  bank_amount numeric(20,6),
  difference numeric(20,6),
  reference_matched boolean,
  decided_by text REFERENCES users(id),
  decided_at timestamptz,
  decided_on date,
  entry_id text,
  note text CHECK (note IS NULL OR length(btrim(note)) BETWEEN 3 AND 400),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  UNIQUE (tenant_id, tender_id),
  FOREIGN KEY (tenant_id, sale_id) REFERENCES pos_sales(tenant_id, id),
  FOREIGN KEY (tenant_id, tender_id) REFERENCES pos_sale_tenders(tenant_id, id),
  FOREIGN KEY (tenant_id, session_id) REFERENCES pos_sessions(tenant_id, id),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, method_id) REFERENCES pos_payment_methods(tenant_id, id),
  FOREIGN KEY (tenant_id, account) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, bank_account_id) REFERENCES bank_accounts(tenant_id, id),
  FOREIGN KEY (tenant_id, statement_line_id) REFERENCES bank_statement_lines(tenant_id, id),
  FOREIGN KEY (tenant_id, bank_account_code) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  -- A cashier never verifies, rejects or expires their own tender.
  CHECK (decided_by IS NULL OR decided_by <> cashier_id),
  CHECK ((status = 'PENDING') = (decided_at IS NULL)),
  CHECK ((status = 'VERIFIED') = (statement_line_id IS NOT NULL)),
  CHECK ((status IN ('VERIFIED', 'REJECTED', 'EXPIRED'))
         = (entry_id IS NOT NULL AND decided_by IS NOT NULL AND decided_on IS NOT NULL)),
  CHECK (status <> 'VERIFIED' OR (bank_account_code IS NOT NULL AND bank_amount > 0 AND difference IS NOT NULL
                                  AND reference_matched IS NOT NULL AND (reference_matched OR note IS NOT NULL))),
  CHECK (status NOT IN ('REJECTED', 'EXPIRED') OR note IS NOT NULL)
);
-- Each imported bank credit verifies at most one transfer.
CREATE UNIQUE INDEX pos_bank_transfers_statement_line_once ON pos_bank_transfers(tenant_id, statement_line_id)
  WHERE statement_line_id IS NOT NULL;
CREATE INDEX pos_bank_transfers_queue ON pos_bank_transfers(tenant_id, status, created_at DESC, id DESC);
CREATE INDEX pos_bank_transfers_created ON pos_bank_transfers(tenant_id, created_at DESC, id DESC);
CREATE INDEX pos_bank_transfers_session ON pos_bank_transfers(tenant_id, session_id, created_at DESC, id DESC);
CREATE INDEX pos_bank_transfers_register_day ON pos_bank_transfers(tenant_id, register_id, business_date);
CREATE INDEX pos_bank_transfers_decided ON pos_bank_transfers(tenant_id, decided_on) WHERE decided_on IS NOT NULL;

-- PENDING changes once; a decided transfer is a permanent record and never deleted.
CREATE FUNCTION protect_pos_bank_transfer() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'POS bank transfer % is a permanent record', OLD.number;
  END IF;
  IF OLD.status <> 'PENDING' THEN
    RAISE EXCEPTION 'POS bank transfer % is %; its record is final', OLD.number, lower(OLD.status);
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.number, NEW.sale_id, NEW.tender_id, NEW.session_id, NEW.register_id, NEW.method_id,
      NEW.cashier_id, NEW.business_date, NEW.amount, NEW.reference, NEW.account, NEW.bank_account_id, NEW.expires_on,
      NEW.created_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.number, OLD.sale_id, OLD.tender_id, OLD.session_id, OLD.register_id, OLD.method_id,
      OLD.cashier_id, OLD.business_date, OLD.amount, OLD.reference, OLD.account, OLD.bank_account_id, OLD.expires_on,
      OLD.created_at) THEN
    RAISE EXCEPTION 'POS bank transfer % keeps its receipt, till, amount and reference', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_bank_transfer_guard BEFORE UPDATE OR DELETE ON pos_bank_transfers
  FOR EACH ROW EXECUTE FUNCTION protect_pos_bank_transfer();
CREATE TRIGGER pos_bank_transfers_truncate_guard BEFORE TRUNCATE ON pos_bank_transfers
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ the till side
-- A tender posted to POS_TRANSFER_CLEARING opens its transfer in the same transaction as the sale.
CREATE FUNCTION open_pos_bank_transfer() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_settings record;
  v_sale record;
BEGIN
  IF NEW.account <> 'POS_TRANSFER_CLEARING' THEN
    RETURN NULL;
  END IF;
  SELECT * INTO v_settings FROM pos_transfer_settings
  WHERE tenant_id = NEW.tenant_id AND method_id = NEW.method_id AND enabled;
  IF NEW.type <> 'BANK' OR NOT FOUND THEN
    RAISE EXCEPTION 'Only a bank transfer method with verification turned on posts to POS_TRANSFER_CLEARING';
  END IF;
  IF NEW.reference IS NULL OR btrim(NEW.reference) = '' THEN
    RAISE EXCEPTION 'A bank transfer awaiting verification needs its transfer reference';
  END IF;
  SELECT number, session_id, register_id, cashier_id, business_date INTO v_sale
  FROM pos_sales WHERE tenant_id = NEW.tenant_id AND id = NEW.sale_id;
  INSERT INTO pos_bank_transfers(id, tenant_id, number, sale_id, tender_id, session_id, register_id, method_id,
                                 cashier_id, business_date, amount, reference, account, bank_account_id, expires_on)
  VALUES (gen_random_uuid()::text, NEW.tenant_id, v_sale.number || '-T' || NEW.line_no, NEW.sale_id, NEW.id,
          v_sale.session_id, v_sale.register_id, NEW.method_id, v_sale.cashier_id, v_sale.business_date, NEW.amount,
          btrim(NEW.reference), NEW.account, v_settings.bank_account_id,
          v_sale.business_date + v_settings.expiry_days);
  RETURN NULL;
END $$;
CREATE TRIGGER pos_sale_tender_open_transfer AFTER INSERT ON pos_sale_tenders
  FOR EACH ROW EXECUTE FUNCTION open_pos_bank_transfer();

-- Refunds back to a transfer tender: all of a pending transfer (the reversal path: the refund credits the clearing
-- account and the transfer is closed as REFUNDED), never part of it and never a verified, rejected or expired one.
CREATE FUNCTION refund_pos_bank_transfer() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v record;
BEGIN
  IF NEW.refunded_amount = OLD.refunded_amount THEN
    RETURN NULL;
  END IF;
  SELECT * INTO v FROM pos_bank_transfers WHERE tenant_id = NEW.tenant_id AND tender_id = NEW.id FOR UPDATE;
  IF NOT FOUND THEN
    RETURN NULL;
  END IF;
  IF v.status <> 'PENDING' THEN
    RAISE EXCEPTION 'Bank transfer % is already %; refund the customer in cash instead of to the transfer',
      v.number, lower(v.status);
  END IF;
  IF NEW.refunded_amount <> NEW.amount THEN
    RAISE EXCEPTION 'Bank transfer % awaits verification: refund all of it (Rs. %) to the transfer, or refund in cash',
      v.number, to_char(NEW.amount, 'FM999,999,999,990.00');
  END IF;
  UPDATE pos_bank_transfers SET status = 'REFUNDED', decided_at = now()
  WHERE tenant_id = v.tenant_id AND id = v.id;
  RETURN NULL;
END $$;
CREATE TRIGGER pos_sale_tender_refund_transfer AFTER UPDATE OF refunded_amount ON pos_sale_tenders
  FOR EACH ROW EXECUTE FUNCTION refund_pos_bank_transfer();

-- A refund credits the method's current account, so the clearing account is refunded exactly for a transfer tender: a
-- receipt paid to the bank before verification was turned on is not refunded to the clearing account, and a transfer
-- is not refunded to another account.
CREATE FUNCTION pos_refund_transfer_account() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v record;
BEGIN
  SELECT number INTO v FROM pos_bank_transfers WHERE tenant_id = NEW.tenant_id AND tender_id = NEW.sale_tender_id;
  IF FOUND AND NEW.account <> 'POS_TRANSFER_CLEARING' THEN
    RAISE EXCEPTION 'Bank transfer % is refunded through the transfer clearing account; refund the customer in cash',
      v.number;
  END IF;
  IF NOT FOUND AND NEW.account = 'POS_TRANSFER_CLEARING' THEN
    RAISE EXCEPTION 'This receipt was paid to the bank before transfer verification was turned on; refund the customer in cash';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_refund_transfer_account BEFORE INSERT ON pos_refunds
  FOR EACH ROW EXECUTE FUNCTION pos_refund_transfer_account();

-- ------------------------------------------------------------------ the bank side
-- A statement credit that verified a transfer is never posted again: no journal from it, and it matches only the
-- transfer's own bank posting (unmatching it in Banking is allowed; it can then be matched back to that posting).
CREATE FUNCTION pos_transfer_statement_claim() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v record;
BEGIN
  IF NEW.match_id IS NOT DISTINCT FROM OLD.match_id AND NEW.journal_id IS NOT DISTINCT FROM OLD.journal_id THEN
    RETURN NEW;
  END IF;
  SELECT number, entry_id INTO v FROM pos_bank_transfers WHERE tenant_id = OLD.tenant_id AND statement_line_id = OLD.id;
  IF NOT FOUND THEN
    RETURN NEW;
  END IF;
  IF NEW.journal_id IS NOT NULL AND NEW.journal_id IS DISTINCT FROM OLD.journal_id THEN
    RAISE EXCEPTION 'This bank credit verified POS transfer %; it cannot be posted again by a journal', v.number;
  END IF;
  IF NEW.match_id IS NOT NULL AND NOT EXISTS (
      SELECT 1 FROM bank_match_ledger_lines ml
      JOIN journal_lines l ON l.tenant_id = ml.tenant_id AND l.id = ml.journal_line_id
      WHERE ml.tenant_id = NEW.tenant_id AND ml.match_id = NEW.match_id AND l.entry_id = v.entry_id) THEN
    RAISE EXCEPTION 'This bank credit verified POS transfer %; match it only to that transfer''s bank posting', v.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER bank_statement_lines_pos_transfer BEFORE UPDATE OF match_id, journal_id ON bank_statement_lines
  FOR EACH ROW EXECUTE FUNCTION pos_transfer_statement_claim();
