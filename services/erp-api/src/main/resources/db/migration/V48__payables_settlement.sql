-- V48 Phase 4 payables settlement: supplier refunds received (SRF-…) and supplier balance write-offs (SWO-…) with an
-- independent approval through a SUPPLIER_WRITE_OFF approval policy.
--
-- A refund received is money a supplier pays back against a credit we hold: a posted payment's unused advance
-- (Dr settlement account / Cr SUPPLIER_ADVANCES) or the open rest of a debit note that left the supplier owing us, a
-- debit balance on ACCOUNTS_PAYABLE (Dr settlement account / Cr ACCOUNTS_PAYABLE). A write-off settles an open invoice
-- remainder we will not pay (Dr ACCOUNTS_PAYABLE / Cr PAYABLES_WRITE_OFF_INCOME) or an unused advance we will not
-- recover (Dr SUPPLIER_ADVANCE_LOSS / Cr SUPPLIER_ADVANCES). Input tax is never adjusted by a write-off: a tax
-- correction is a debit note (V27). Both documents are reversed by a compensating entry on the reversal day.
--
-- payable_allocations (V27, append-only) stays the single settlement history of supplier documents. V48 adds two
-- source types: WRITE_OFF settles an invoice (invoice_id) or consumes a payment's advance (payment_id); REFUND consumes
-- a payment's advance or a debit note's rest. REFUND rows and advance WRITE_OFF rows have no invoice. Because every
-- existing open amount is "total less allocations" (an invoice by invoice_id, an advance by payment_id, a debit note by
-- debit_note_id), refunds and write-offs reduce exactly the amounts they consume, and the V27 over-settlement trigger
-- keeps guarding all of them.

-- ------------------------------------------------------------------ chart: two new posting codes
-- Added by their own seed function and tenant trigger (like V41's WHT_PAYABLE), never by replacing
-- seed_chart_of_accounts. The trigger name sorts after tenant_chart_of_accounts, so the INCOME and EXPENSES headers
-- already exist when a new tenant's accounts are linked to them.
CREATE FUNCTION seed_payables_settlement_accounts(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO gl_accounts(id, tenant_id, code, name, type, contra, postable, system, description)
  VALUES (gen_random_uuid()::text, p_tenant, 'PAYABLES_WRITE_OFF_INCOME', 'Supplier balances written off', 'INCOME',
          false, true, true, 'Open supplier invoice remainders the company will not pay (V48)'),
         (gen_random_uuid()::text, p_tenant, 'SUPPLIER_ADVANCE_LOSS', 'Supplier advances written off', 'EXPENSE',
          false, true, true, 'Unused supplier advances the company will not recover (V48)')
  ON CONFLICT (tenant_id, code) DO NOTHING;
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'PAYABLES_WRITE_OFF_INCOME' AND g.parent_id IS NULL AND g.type = 'INCOME'
    AND p.tenant_id = p_tenant AND p.code = 'INCOME' AND NOT p.postable AND p.type = 'INCOME';
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'SUPPLIER_ADVANCE_LOSS' AND g.parent_id IS NULL AND g.type = 'EXPENSE'
    AND p.tenant_id = p_tenant AND p.code = 'EXPENSES' AND NOT p.postable AND p.type = 'EXPENSE';
END $$;

CREATE FUNCTION seed_tenant_payables_settlement_accounts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_payables_settlement_accounts(NEW.id);
  RETURN NULL;
END $$;
CREATE TRIGGER tenant_payables_settlement_accounts AFTER INSERT ON tenants
  FOR EACH ROW EXECUTE FUNCTION seed_tenant_payables_settlement_accounts();
SELECT seed_payables_settlement_accounts(id) FROM tenants;

-- ------------------------------------------------------------------ approval policy for supplier write-offs
-- Additive: SUPPLIER_WRITE_OFF is appended to whatever document types the constraint allows when this migration runs
-- (V24 MANUAL_JOURNAL, V27 SUPPLIER_PAYMENT; a sibling migration may have added its own).
DO $$
DECLARE
  v_def text;
BEGIN
  SELECT pg_get_constraintdef(c.oid) INTO v_def
  FROM pg_constraint c
  WHERE c.conrelid = 'approval_policies'::regclass AND c.conname = 'approval_policies_document_type_check';
  IF v_def IS NULL OR position('::text]' IN v_def) = 0 THEN
    RAISE EXCEPTION 'approval_policies_document_type_check has an unexpected shape: %', v_def;
  END IF;
  IF position('''SUPPLIER_WRITE_OFF''' IN v_def) = 0 THEN
    v_def := regexp_replace(v_def, '::text\]', '::text, ''SUPPLIER_WRITE_OFF''::text]');
    ALTER TABLE approval_policies DROP CONSTRAINT approval_policies_document_type_check;
    EXECUTE 'ALTER TABLE approval_policies ADD CONSTRAINT approval_policies_document_type_check ' || v_def;
  END IF;
END $$;

-- ------------------------------------------------------------------ supplier refunds received
-- POSTED when recorded (FINANCE/ADMIN; no approval: money comes in), REVERSED once (a bounced transfer or a mistake).
CREATE TABLE supplier_refunds (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  supplier_id text NOT NULL,
  source_type text NOT NULL CHECK (source_type IN ('ADVANCE', 'DEBIT_NOTE')),
  payment_id text,
  debit_note_id text,
  refund_date date NOT NULL,
  amount numeric(20,6) NOT NULL CHECK (amount > 0),
  method text NOT NULL CHECK (method IN ('BANK_TRANSFER', 'CHEQUE', 'CASH', 'CARD', 'OTHER')),
  settlement_account text NOT NULL,
  reference text NOT NULL DEFAULT '' CHECK (length(reference) <= 80),
  notes text NOT NULL DEFAULT '' CHECK (length(notes) <= 400),
  status text NOT NULL DEFAULT 'POSTED' CHECK (status IN ('POSTED', 'REVERSED')),
  entry_id text NOT NULL,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  reversed_by text REFERENCES users(id),
  reversed_at timestamptz,
  reversal_date date,
  reversal_reason text CHECK (reversal_reason IS NULL OR length(btrim(reversal_reason)) BETWEEN 1 AND 400),
  reversal_entry_id text,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, supplier_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, payment_id) REFERENCES supplier_payments(tenant_id, id),
  FOREIGN KEY (tenant_id, debit_note_id) REFERENCES supplier_debit_notes(tenant_id, id),
  FOREIGN KEY (tenant_id, settlement_account) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, reversal_entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK ((source_type = 'ADVANCE') = (payment_id IS NOT NULL)),
  CHECK ((source_type = 'DEBIT_NOTE') = (debit_note_id IS NOT NULL)),
  CHECK ((status = 'REVERSED') = (reversal_entry_id IS NOT NULL AND reversal_date IS NOT NULL
                                  AND reversed_by IS NOT NULL AND reversal_reason IS NOT NULL)),
  CHECK (reversal_date IS NULL OR reversal_date >= refund_date));
CREATE INDEX supplier_refunds_tenant_created ON supplier_refunds(tenant_id, created_at DESC, id DESC);
CREATE INDEX supplier_refunds_tenant_supplier ON supplier_refunds(tenant_id, supplier_id, refund_date);
CREATE INDEX supplier_refunds_tenant_payment ON supplier_refunds(tenant_id, payment_id);
CREATE INDEX supplier_refunds_tenant_note ON supplier_refunds(tenant_id, debit_note_id);

-- Refunds are never deleted; a POSTED refund only becomes REVERSED (what was posted stays frozen); REVERSED is final.
CREATE FUNCTION protect_supplier_refund() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Supplier refund % is a permanent record and cannot be deleted', OLD.number;
  END IF;
  IF OLD.status = 'REVERSED' THEN
    RAISE EXCEPTION 'Supplier refund % is reversed; its record is immutable', OLD.number;
  END IF;
  IF NEW.status <> 'REVERSED'
     OR (NEW.id, NEW.tenant_id, NEW.number, NEW.supplier_id, NEW.source_type, NEW.payment_id, NEW.debit_note_id,
         NEW.refund_date, NEW.amount, NEW.method, NEW.settlement_account, NEW.reference, NEW.notes, NEW.entry_id,
         NEW.created_by, NEW.created_at)
        IS DISTINCT FROM
        (OLD.id, OLD.tenant_id, OLD.number, OLD.supplier_id, OLD.source_type, OLD.payment_id, OLD.debit_note_id,
         OLD.refund_date, OLD.amount, OLD.method, OLD.settlement_account, OLD.reference, OLD.notes, OLD.entry_id,
         OLD.created_by, OLD.created_at) THEN
    RAISE EXCEPTION 'Supplier refund % is posted; reverse it instead of changing it', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER supplier_refund_guard BEFORE UPDATE OR DELETE ON supplier_refunds
  FOR EACH ROW EXECUTE FUNCTION protect_supplier_refund();

-- ------------------------------------------------------------------ supplier write-offs
-- kind INVOICE: an open invoice remainder (Dr ACCOUNTS_PAYABLE / Cr PAYABLES_WRITE_OFF_INCOME); kind ADVANCE: a posted
-- payment's unused advance (Dr SUPPLIER_ADVANCE_LOSS / Cr SUPPLIER_ADVANCES). Created and submitted in one step:
-- SUBMITTED (awaiting approval per the SUPPLIER_WRITE_OFF policy) -> approve -> POSTED -> reverse -> REVERSED; a
-- submit the policy needs no second person for posts directly. SUBMITTED may return to DRAFT (editable, submitted
-- again); DRAFT and SUBMITTED may be CANCELLED. bulk_limit records the limit of a bulk remainder write-off.
CREATE TABLE supplier_write_offs (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('INVOICE', 'ADVANCE')),
  supplier_id text NOT NULL,
  invoice_id text,
  payment_id text,
  write_off_date date NOT NULL,
  amount numeric(20,6) NOT NULL CHECK (amount > 0),
  reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 400),
  account text NOT NULL,
  bulk_limit numeric(20,6) CHECK (bulk_limit > 0),
  status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'SUBMITTED', 'POSTED', 'REVERSED', 'CANCELLED')),
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  submitted_by text REFERENCES users(id),
  submitted_at timestamptz,
  approval_required boolean,
  approval_threshold numeric(20,6),
  approved_by text REFERENCES users(id),
  approved_at timestamptz,
  posted_at timestamptz,
  entry_id text,
  returned_by text REFERENCES users(id),
  returned_at timestamptz,
  return_reason text,
  cancelled_by text REFERENCES users(id),
  cancelled_at timestamptz,
  cancel_reason text,
  reversed_by text REFERENCES users(id),
  reversed_at timestamptz,
  reversal_date date,
  reversal_reason text,
  reversal_entry_id text,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, supplier_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES supplier_invoices(tenant_id, id),
  FOREIGN KEY (tenant_id, payment_id) REFERENCES supplier_payments(tenant_id, id),
  FOREIGN KEY (tenant_id, account) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, reversal_entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK ((kind = 'INVOICE' AND invoice_id IS NOT NULL AND payment_id IS NULL AND account = 'PAYABLES_WRITE_OFF_INCOME')
         OR (kind = 'ADVANCE' AND payment_id IS NOT NULL AND invoice_id IS NULL AND account = 'SUPPLIER_ADVANCE_LOSS')),
  CHECK (bulk_limit IS NULL OR (kind = 'INVOICE' AND amount <= bulk_limit)),
  CHECK ((status IN ('POSTED', 'REVERSED')) = (entry_id IS NOT NULL AND posted_at IS NOT NULL)),
  CHECK ((status = 'REVERSED') = (reversal_entry_id IS NOT NULL AND reversal_date IS NOT NULL)),
  CHECK (reversal_date IS NULL OR reversal_date >= write_off_date),
  -- Independent approval: never the creator, the last editor or the submitter (ADMIN included).
  CHECK (approved_by IS NULL OR (approved_by <> created_by AND approved_by <> updated_by
                                 AND approved_by IS DISTINCT FROM submitted_by)));
CREATE INDEX supplier_write_offs_tenant_created ON supplier_write_offs(tenant_id, created_at DESC, id DESC);
CREATE INDEX supplier_write_offs_tenant_status ON supplier_write_offs(tenant_id, status, created_at DESC);
CREATE INDEX supplier_write_offs_tenant_supplier ON supplier_write_offs(tenant_id, supplier_id, write_off_date);
CREATE INDEX supplier_write_offs_tenant_invoice ON supplier_write_offs(tenant_id, invoice_id);
CREATE INDEX supplier_write_offs_tenant_payment ON supplier_write_offs(tenant_id, payment_id);
-- At most one write-off in progress (draft or awaiting approval) per invoice and per advance.
CREATE UNIQUE INDEX supplier_write_offs_one_pending_invoice ON supplier_write_offs(tenant_id, invoice_id)
  WHERE status IN ('DRAFT', 'SUBMITTED') AND invoice_id IS NOT NULL;
CREATE UNIQUE INDEX supplier_write_offs_one_pending_advance ON supplier_write_offs(tenant_id, payment_id)
  WHERE status IN ('DRAFT', 'SUBMITTED') AND payment_id IS NOT NULL;

-- Write-offs are never deleted and keep their identity and target; CANCELLED and REVERSED write-offs are immutable; a
-- POSTED write-off may only become REVERSED without changing what was posted.
CREATE FUNCTION protect_supplier_write_off() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Supplier write-off % is a permanent record and cannot be deleted', OLD.number;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.number, NEW.kind, NEW.supplier_id, NEW.invoice_id, NEW.payment_id, NEW.account,
      NEW.bulk_limit, NEW.created_by, NEW.created_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.number, OLD.kind, OLD.supplier_id, OLD.invoice_id, OLD.payment_id, OLD.account,
      OLD.bulk_limit, OLD.created_by, OLD.created_at) THEN
    RAISE EXCEPTION 'A supplier write-off keeps its identity and what it writes off';
  END IF;
  IF OLD.status IN ('CANCELLED', 'REVERSED') THEN
    RAISE EXCEPTION 'Supplier write-off % is %; its record is immutable', OLD.number, lower(OLD.status);
  END IF;
  IF OLD.status = 'POSTED' AND (
      NEW.status <> 'REVERSED'
      OR (NEW.write_off_date, NEW.amount, NEW.reason, NEW.updated_by, NEW.submitted_by, NEW.approved_by,
          NEW.approved_at, NEW.posted_at, NEW.entry_id)
         IS DISTINCT FROM
         (OLD.write_off_date, OLD.amount, OLD.reason, OLD.updated_by, OLD.submitted_by, OLD.approved_by,
          OLD.approved_at, OLD.posted_at, OLD.entry_id)) THEN
    RAISE EXCEPTION 'Supplier write-off % is posted; reverse it instead of changing it', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER supplier_write_off_guard BEFORE UPDATE OR DELETE ON supplier_write_offs
  FOR EACH ROW EXECUTE FUNCTION protect_supplier_write_off();

-- ------------------------------------------------------------------ allocations: two new source types
-- WRITE_OFF: a write-off settling an invoice (invoice_id) or consuming a payment's advance (payment_id, no invoice).
-- REFUND: a refund received consuming a payment's advance or a debit note's rest (no invoice). Reversals keep adding a
-- negative row per reversed allocation (reverses_allocation_id), as V27 does for payments.
ALTER TABLE payable_allocations
  ALTER COLUMN invoice_id DROP NOT NULL,
  ADD COLUMN refund_id text,
  ADD COLUMN write_off_id text,
  ADD CONSTRAINT payable_allocations_refund_fk FOREIGN KEY (tenant_id, refund_id) REFERENCES supplier_refunds(tenant_id, id),
  ADD CONSTRAINT payable_allocations_write_off_fk
    FOREIGN KEY (tenant_id, write_off_id) REFERENCES supplier_write_offs(tenant_id, id);

-- The V27 source CHECKs (source_type IN (...), PAYMENT/ADVANCE <=> payment_id, DEBIT_NOTE <=> debit_note_id) are
-- replaced by one shape rule per source type; every existing row satisfies it.
DO $$
DECLARE
  r record;
BEGIN
  FOR r IN SELECT c.conname FROM pg_constraint c
           WHERE c.conrelid = 'payable_allocations'::regclass AND c.contype = 'c'
             AND pg_get_constraintdef(c.oid) LIKE '%source_type%' LOOP
    EXECUTE format('ALTER TABLE payable_allocations DROP CONSTRAINT %I', r.conname);
  END LOOP;
END $$;
ALTER TABLE payable_allocations ADD CONSTRAINT payable_allocations_source_shape CHECK (
  CASE source_type
    WHEN 'PAYMENT' THEN invoice_id IS NOT NULL AND payment_id IS NOT NULL AND debit_note_id IS NULL
                        AND refund_id IS NULL AND write_off_id IS NULL
    WHEN 'ADVANCE' THEN invoice_id IS NOT NULL AND payment_id IS NOT NULL AND debit_note_id IS NULL
                        AND refund_id IS NULL AND write_off_id IS NULL
    WHEN 'DEBIT_NOTE' THEN invoice_id IS NOT NULL AND debit_note_id IS NOT NULL AND payment_id IS NULL
                           AND refund_id IS NULL AND write_off_id IS NULL
    WHEN 'WRITE_OFF' THEN write_off_id IS NOT NULL AND debit_note_id IS NULL AND refund_id IS NULL
                          AND (invoice_id IS NULL) <> (payment_id IS NULL)
    WHEN 'REFUND' THEN refund_id IS NOT NULL AND invoice_id IS NULL AND write_off_id IS NULL
                       AND (payment_id IS NULL) <> (debit_note_id IS NULL)
    ELSE false
  END);
CREATE INDEX payable_allocations_tenant_refund ON payable_allocations(tenant_id, refund_id) WHERE refund_id IS NOT NULL;
CREATE INDEX payable_allocations_tenant_write_off ON payable_allocations(tenant_id, write_off_id)
  WHERE write_off_id IS NOT NULL;

-- The V27 over-settlement trigger, extended minimally: the invoice checks run only for rows with an invoice, and a row
-- consuming a payment's advance or a debit note must belong to that document's supplier. The limits are unchanged and
-- now cover refunds and write-offs too: an invoice is never settled beyond its total nor below zero, a payment's
-- allocations, refunds and write-offs never exceed its amount, a debit note's never its total.
CREATE OR REPLACE FUNCTION payable_allocation_within_open() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_invoice supplier_invoices%ROWTYPE;
  v_total numeric;
BEGIN
  IF NEW.invoice_id IS NOT NULL THEN
    SELECT * INTO v_invoice FROM supplier_invoices WHERE tenant_id = NEW.tenant_id AND id = NEW.invoice_id;
    IF v_invoice.supplier_id <> NEW.supplier_id THEN
      RAISE EXCEPTION 'An allocation belongs to the supplier of invoice %', v_invoice.number;
    END IF;
    SELECT COALESCE(SUM(amount), 0) INTO v_total FROM payable_allocations
     WHERE tenant_id = NEW.tenant_id AND invoice_id = NEW.invoice_id;
    IF v_total > v_invoice.total_amount OR v_total < 0 THEN
      RAISE EXCEPTION 'Allocations would exceed the open amount of invoice %', v_invoice.number;
    END IF;
  END IF;
  IF NEW.payment_id IS NOT NULL THEN
    IF NEW.invoice_id IS NULL AND (SELECT supplier_id FROM supplier_payments
                                   WHERE tenant_id = NEW.tenant_id AND id = NEW.payment_id) <> NEW.supplier_id THEN
      RAISE EXCEPTION 'An allocation belongs to the supplier of the payment';
    END IF;
    IF (SELECT COALESCE(SUM(amount), 0) FROM payable_allocations
         WHERE tenant_id = NEW.tenant_id AND payment_id = NEW.payment_id)
       > (SELECT amount FROM supplier_payments WHERE tenant_id = NEW.tenant_id AND id = NEW.payment_id) THEN
      RAISE EXCEPTION 'Allocations would exceed the amount of the payment';
    END IF;
  END IF;
  IF NEW.debit_note_id IS NOT NULL THEN
    IF NEW.invoice_id IS NULL AND (SELECT supplier_id FROM supplier_debit_notes
                                   WHERE tenant_id = NEW.tenant_id AND id = NEW.debit_note_id) <> NEW.supplier_id THEN
      RAISE EXCEPTION 'An allocation belongs to the supplier of the debit note';
    END IF;
    IF (SELECT COALESCE(SUM(amount), 0) FROM payable_allocations
         WHERE tenant_id = NEW.tenant_id AND debit_note_id = NEW.debit_note_id)
       > (SELECT total_amount FROM supplier_debit_notes WHERE tenant_id = NEW.tenant_id AND id = NEW.debit_note_id) THEN
      RAISE EXCEPTION 'Allocations would exceed the amount of the debit note';
    END IF;
  END IF;
  RETURN NULL;
END $$;
