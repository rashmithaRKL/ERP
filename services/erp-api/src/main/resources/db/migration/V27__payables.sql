-- V27 Phase 4 payables: supplier invoices in purchase units with tax and a due date, invoices without a purchase order
-- (services, utilities) to an expense account, supplier debit notes (price allowances, and the tax part of supplier
-- returns), supplier payments with allocation to open invoices, supplier advances, independent approval through a
-- SUPPLIER_PAYMENT approval policy, payment reversal, and payment runs.
--
-- The accounts-payable subledger is: supplier_invoices (credit: total_amount = net + tax), supplier_debit_notes (debit:
-- total_amount), supplier_payments (debit: the part applied to invoices when posted; the rest is a supplier advance in
-- SUPPLIER_ADVANCES) and payable_allocations (what settled each invoice: payments, advances applied later and debit
-- notes; negative rows reverse a payment's allocations). An invoice's open amount is total_amount less its allocations.
-- Every money movement still posts through balanced journal entries; no new ledger account is needed (ACCOUNTS_PAYABLE,
-- INPUT_TAX, SUPPLIER_ADVANCES, BANK, CASH, GRNI and PURCHASE_PRICE_VARIANCE are V24 system accounts), so this migration
-- neither touches seed_chart_of_accounts nor adds a chart trigger.

-- ------------------------------------------------------------------ approval policy for supplier payments
-- Additive: SUPPLIER_PAYMENT is appended to whatever document types the constraint allows when this migration runs
-- (V24 added MANUAL_JOURNAL; a sibling Phase 4 migration may have added its own). FINANCE is already an approver role.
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
  IF position('''SUPPLIER_PAYMENT''' IN v_def) = 0 THEN
    v_def := regexp_replace(v_def, '::text\]', '::text, ''SUPPLIER_PAYMENT''::text]');
    ALTER TABLE approval_policies DROP CONSTRAINT approval_policies_document_type_check;
    EXECUTE 'ALTER TABLE approval_policies ADD CONSTRAINT approval_policies_document_type_check ' || v_def;
  END IF;
END $$;

-- ------------------------------------------------------------------ supplier invoices (V6) gain kind, due date and tax
-- kind PURCHASE_ORDER: matched to released receipts (V6 behaviour, status MATCHED/VARIANCE); kind EXPENSE: no purchase
-- order, lines to expense accounts (status POSTED, matched_amount = amount, no price variance).
-- tax_amount is the invoice's tax; non_recoverable_tax the part that could not be claimed (an unregistered supplier),
-- which was added to the cost (purchase price variance, or the line's expense account). total_amount = what is owed.
ALTER TABLE supplier_invoices
  ALTER COLUMN purchase_order_id DROP NOT NULL,
  ADD COLUMN kind text NOT NULL DEFAULT 'PURCHASE_ORDER' CHECK (kind IN ('PURCHASE_ORDER', 'EXPENSE')),
  ADD COLUMN due_date date,
  ADD COLUMN tax_amount numeric(20,6) NOT NULL DEFAULT 0,
  ADD COLUMN non_recoverable_tax numeric(20,6) NOT NULL DEFAULT 0,
  ADD COLUMN expense_account text,
  ADD COLUMN posting_date date;
ALTER TABLE supplier_invoices
  ADD COLUMN total_amount numeric(20,6) GENERATED ALWAYS AS (amount + tax_amount) STORED;

-- Existing invoices fall due after their supplier's payment days. The immutability trigger is suspended for exactly this
-- backfill (as V24 did for journal posting dates) and restored in the same transaction.
ALTER TABLE supplier_invoices DISABLE TRIGGER supplier_invoices_immutable;
UPDATE supplier_invoices si
SET due_date = si.invoice_date + p.payment_days,
    posting_date = (si.created_at AT TIME ZONE 'Asia/Colombo')::date
FROM partners p
WHERE p.tenant_id = si.tenant_id AND p.id = si.supplier_id;
ALTER TABLE supplier_invoices ENABLE TRIGGER supplier_invoices_immutable;

ALTER TABLE supplier_invoices DROP CONSTRAINT supplier_invoices_status_check;
ALTER TABLE supplier_invoices
  ALTER COLUMN due_date SET NOT NULL,
  ALTER COLUMN posting_date SET NOT NULL,
  ALTER COLUMN posting_date SET DEFAULT ((now() AT TIME ZONE 'Asia/Colombo')::date),
  ADD CONSTRAINT supplier_invoices_status_check CHECK (status IN ('MATCHED', 'VARIANCE', 'POSTED')),
  ADD CONSTRAINT supplier_invoices_due_after_invoice CHECK (due_date >= invoice_date),
  ADD CONSTRAINT supplier_invoices_tax_check
    CHECK (tax_amount >= 0 AND non_recoverable_tax >= 0 AND non_recoverable_tax <= tax_amount),
  ADD CONSTRAINT supplier_invoices_kind_check CHECK (
    (kind = 'PURCHASE_ORDER' AND purchase_order_id IS NOT NULL AND expense_account IS NULL AND status <> 'POSTED')
    OR (kind = 'EXPENSE' AND purchase_order_id IS NULL AND expense_account IS NOT NULL AND status = 'POSTED'
        AND matched_amount = amount)),
  ADD CONSTRAINT supplier_invoices_expense_account_fk
    FOREIGN KEY (tenant_id, expense_account) REFERENCES gl_accounts(tenant_id, code);
CREATE INDEX supplier_invoices_tenant_supplier_due ON supplier_invoices(tenant_id, supplier_id, due_date);
CREATE INDEX supplier_invoices_tenant_due ON supplier_invoices(tenant_id, due_date, id);

-- Invoice lines remember what was entered: quantity and price in the purchase-order line's unit (factor base units per
-- unit). quantity/unit_price stay base units, as V6 defined them. NULL entered_* = entered in the base unit (V6 rows).
ALTER TABLE supplier_invoice_lines
  ADD COLUMN entered_quantity numeric(20,6) CHECK (entered_quantity > 0),
  ADD COLUMN entered_unit text,
  ADD COLUMN entered_unit_price numeric(20,6) CHECK (entered_unit_price >= 0),
  ADD COLUMN factor numeric(24,12) CHECK (factor > 0),
  ADD COLUMN tax_code_id text,
  ADD COLUMN tax_amount numeric(20,6) NOT NULL DEFAULT 0 CHECK (tax_amount >= 0),
  ADD CONSTRAINT supplier_invoice_lines_entered_check
    CHECK ((entered_quantity IS NULL) = (entered_unit IS NULL) AND (entered_unit IS NULL) = (factor IS NULL)
           AND (entered_unit IS NULL) = (entered_unit_price IS NULL)),
  ADD CONSTRAINT supplier_invoice_lines_unit_fk FOREIGN KEY (tenant_id, entered_unit) REFERENCES units(tenant_id, code),
  ADD CONSTRAINT supplier_invoice_lines_tax_code_fk
    FOREIGN KEY (tenant_id, tax_code_id) REFERENCES tax_codes(tenant_id, id);

-- Lines of an invoice without a purchase order: an amount (net of tax) charged to an expense account.
CREATE TABLE supplier_invoice_expense_lines (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  invoice_id text NOT NULL,
  line_no integer NOT NULL CHECK (line_no > 0),
  description text NOT NULL CHECK (length(btrim(description)) BETWEEN 1 AND 200),
  account text NOT NULL,
  amount numeric(20,6) NOT NULL CHECK (amount > 0),
  tax_code_id text,
  tax_amount numeric(20,6) NOT NULL DEFAULT 0 CHECK (tax_amount >= 0),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, invoice_id, line_no),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES supplier_invoices(tenant_id, id),
  FOREIGN KEY (tenant_id, account) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, tax_code_id) REFERENCES tax_codes(tenant_id, id));
CREATE TRIGGER supplier_invoice_expense_lines_immutable BEFORE UPDATE OR DELETE ON supplier_invoice_expense_lines
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ supplier debit notes (posted history)
-- ALLOWANCE: a price allowance against one posted invoice (never above its open amount), crediting the invoice's cost
-- account (PURCHASE_PRICE_VARIANCE for a purchase-order invoice, the expense account otherwise) and input tax.
-- RETURN: the payables part of a supplier return (V6 supplier_returns.payable_amount, credited to RAW_INVENTORY) plus,
-- since V27, its tax part; applied to the open invoices of the returned receipt, any rest stays open to apply later.
CREATE TABLE supplier_debit_notes (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('ALLOWANCE', 'RETURN')),
  supplier_id text NOT NULL,
  invoice_id text,
  supplier_return_id text,
  note_date date NOT NULL,
  supplier_reference text NOT NULL DEFAULT '' CHECK (length(supplier_reference) <= 80),
  reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 400),
  account text NOT NULL,
  net_amount numeric(20,6) NOT NULL CHECK (net_amount >= 0),
  tax_amount numeric(20,6) NOT NULL DEFAULT 0 CHECK (tax_amount >= 0),
  non_recoverable_tax numeric(20,6) NOT NULL DEFAULT 0 CHECK (non_recoverable_tax >= 0),
  total_amount numeric(20,6) GENERATED ALWAYS AS (net_amount + tax_amount) STORED,
  created_by text REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  UNIQUE (tenant_id, supplier_return_id),
  FOREIGN KEY (tenant_id, supplier_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES supplier_invoices(tenant_id, id),
  FOREIGN KEY (tenant_id, supplier_return_id) REFERENCES supplier_returns(tenant_id, id),
  FOREIGN KEY (tenant_id, account) REFERENCES gl_accounts(tenant_id, code),
  CHECK (net_amount + tax_amount > 0),
  CHECK (non_recoverable_tax <= tax_amount),
  CHECK (kind <> 'ALLOWANCE' OR invoice_id IS NOT NULL),
  CHECK ((kind = 'RETURN') = (supplier_return_id IS NOT NULL)));
CREATE INDEX supplier_debit_notes_tenant_created ON supplier_debit_notes(tenant_id, created_at DESC, id DESC);
CREATE INDEX supplier_debit_notes_tenant_supplier ON supplier_debit_notes(tenant_id, supplier_id, note_date);
CREATE INDEX supplier_debit_notes_tenant_invoice ON supplier_debit_notes(tenant_id, invoice_id);
CREATE TRIGGER supplier_debit_notes_immutable BEFORE UPDATE OR DELETE ON supplier_debit_notes
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- Supplier returns posted before V27 that settled an invoiced part against payables become RETURN debit notes (no tax
-- part, not applied to an invoice: they show as an open credit of the supplier until applied).
INSERT INTO supplier_debit_notes(id, tenant_id, number, kind, supplier_id, supplier_return_id, note_date,
                                 supplier_reference, reason, account, net_amount, created_by, created_at)
SELECT 'sdn-' || sr.id, sr.tenant_id, sr.number, 'RETURN', sr.supplier_id, sr.id,
       (sr.created_at AT TIME ZONE 'Asia/Colombo')::date, left(sr.debit_note, 80), left(sr.reason, 400),
       'RAW_INVENTORY', sr.payable_amount, sr.created_by, sr.created_at
FROM supplier_returns sr
WHERE sr.payable_amount > 0;

-- ------------------------------------------------------------------ payment runs (created once, immutable)
CREATE TABLE payment_runs (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  due_by date NOT NULL,
  payment_date date NOT NULL,
  method text NOT NULL CHECK (method IN ('BANK_TRANSFER', 'CHEQUE', 'CASH', 'CARD', 'OTHER')),
  settlement_account text NOT NULL,
  supplier_id text,
  min_amount numeric(20,6) CHECK (min_amount >= 0),
  max_amount numeric(20,6) CHECK (max_amount >= 0),
  notes text NOT NULL DEFAULT '' CHECK (length(notes) <= 400),
  payment_count integer NOT NULL CHECK (payment_count > 0),
  total numeric(20,6) NOT NULL CHECK (total > 0),
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, settlement_account) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, supplier_id) REFERENCES partners(tenant_id, id));
CREATE INDEX payment_runs_tenant_created ON payment_runs(tenant_id, created_at DESC, id DESC);
CREATE TRIGGER payment_runs_immutable BEFORE UPDATE OR DELETE ON payment_runs
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ supplier payments
-- DRAFT (editable; payment runs create drafts) -> submit -> SUBMITTED (awaiting approval per the SUPPLIER_PAYMENT policy)
-- -> approve -> POSTED (Dr ACCOUNTS_PAYABLE applied_amount + Dr SUPPLIER_ADVANCES advance_amount / Cr settlement
-- account) -> reverse (returned or void cheque) -> REVERSED. SUBMITTED may return to DRAFT; DRAFT and SUBMITTED may be
-- CANCELLED. A submit the policy needs no second person for posts directly.
CREATE TABLE supplier_payments (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  supplier_id text NOT NULL,
  payment_date date NOT NULL,
  amount numeric(20,6) NOT NULL CHECK (amount > 0),
  method text NOT NULL CHECK (method IN ('BANK_TRANSFER', 'CHEQUE', 'CASH', 'CARD', 'OTHER')),
  settlement_account text NOT NULL,
  reference text NOT NULL DEFAULT '' CHECK (length(reference) <= 80),
  notes text NOT NULL DEFAULT '' CHECK (length(notes) <= 400),
  status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'SUBMITTED', 'POSTED', 'REVERSED', 'CANCELLED')),
  run_id text,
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
  applied_amount numeric(20,6) CHECK (applied_amount >= 0),
  advance_amount numeric(20,6) CHECK (advance_amount >= 0),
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
  reversal_ap_amount numeric(20,6) CHECK (reversal_ap_amount >= 0),
  reversal_advance_amount numeric(20,6) CHECK (reversal_advance_amount >= 0),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, supplier_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, settlement_account) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, run_id) REFERENCES payment_runs(tenant_id, id),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, reversal_entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK ((status IN ('POSTED', 'REVERSED')) = (entry_id IS NOT NULL)),
  CHECK ((status IN ('POSTED', 'REVERSED')) = (applied_amount IS NOT NULL AND advance_amount IS NOT NULL)),
  CHECK (applied_amount IS NULL OR applied_amount + advance_amount = amount),
  CHECK ((status = 'REVERSED') = (reversal_entry_id IS NOT NULL AND reversal_date IS NOT NULL)),
  CHECK (reversal_ap_amount IS NULL OR reversal_ap_amount + reversal_advance_amount = amount),
  -- Independent approval: never the creator, the last editor or the submitter (ADMIN included).
  CHECK (approved_by IS NULL OR (approved_by <> created_by AND approved_by <> updated_by
                                 AND approved_by IS DISTINCT FROM submitted_by)));
CREATE INDEX supplier_payments_tenant_created ON supplier_payments(tenant_id, created_at DESC, id DESC);
CREATE INDEX supplier_payments_tenant_status ON supplier_payments(tenant_id, status, created_at DESC);
CREATE INDEX supplier_payments_tenant_supplier ON supplier_payments(tenant_id, supplier_id, payment_date);
CREATE INDEX supplier_payments_tenant_run ON supplier_payments(tenant_id, run_id);

-- Payments are never deleted; a POSTED payment only becomes REVERSED (its posting frozen); CANCELLED and REVERSED
-- payments are immutable.
CREATE FUNCTION protect_supplier_payment() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Supplier payment % is a permanent record and cannot be deleted', OLD.number;
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.number <> OLD.number THEN
    RAISE EXCEPTION 'A supplier payment keeps its identity';
  END IF;
  IF OLD.status IN ('CANCELLED', 'REVERSED') THEN
    RAISE EXCEPTION 'Supplier payment % is %; its record is immutable', OLD.number, lower(OLD.status);
  END IF;
  IF OLD.status = 'POSTED' AND (
      NEW.status <> 'REVERSED'
      OR (NEW.supplier_id, NEW.payment_date, NEW.amount, NEW.method, NEW.settlement_account, NEW.reference,
          NEW.created_by, NEW.updated_by, NEW.submitted_by, NEW.approved_by, NEW.approved_at, NEW.posted_at,
          NEW.entry_id, NEW.applied_amount, NEW.advance_amount)
         IS DISTINCT FROM
         (OLD.supplier_id, OLD.payment_date, OLD.amount, OLD.method, OLD.settlement_account, OLD.reference,
          OLD.created_by, OLD.updated_by, OLD.submitted_by, OLD.approved_by, OLD.approved_at, OLD.posted_at,
          OLD.entry_id, OLD.applied_amount, OLD.advance_amount)) THEN
    RAISE EXCEPTION 'Supplier payment % is posted; reverse it instead of changing it', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER supplier_payment_guard BEFORE UPDATE OR DELETE ON supplier_payments
  FOR EACH ROW EXECUTE FUNCTION protect_supplier_payment();

-- The planned allocation of a payment to open invoices; editable only while the payment is a DRAFT.
CREATE TABLE supplier_payment_lines (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  payment_id text NOT NULL,
  line_no integer NOT NULL CHECK (line_no > 0),
  invoice_id text NOT NULL,
  amount numeric(20,6) NOT NULL CHECK (amount > 0),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, payment_id, line_no),
  UNIQUE (tenant_id, payment_id, invoice_id),
  FOREIGN KEY (tenant_id, payment_id) REFERENCES supplier_payments(tenant_id, id),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES supplier_invoices(tenant_id, id));
CREATE INDEX supplier_payment_lines_tenant_invoice ON supplier_payment_lines(tenant_id, invoice_id);

CREATE FUNCTION protect_supplier_payment_line() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_payment text := CASE WHEN TG_OP = 'DELETE' THEN OLD.payment_id ELSE NEW.payment_id END;
  v_tenant text := CASE WHEN TG_OP = 'DELETE' THEN OLD.tenant_id ELSE NEW.tenant_id END;
  v_status text;
  v_number text;
BEGIN
  IF TG_OP = 'UPDATE' AND (NEW.payment_id <> OLD.payment_id OR NEW.tenant_id <> OLD.tenant_id) THEN
    RAISE EXCEPTION 'A payment line cannot move to another payment';
  END IF;
  SELECT status, number INTO v_status, v_number FROM supplier_payments WHERE tenant_id = v_tenant AND id = v_payment;
  IF v_status <> 'DRAFT' THEN
    RAISE EXCEPTION 'Supplier payment % is %; only drafts can be edited', v_number, lower(v_status);
  END IF;
  RETURN CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
END $$;
CREATE TRIGGER supplier_payment_lines_guard BEFORE INSERT OR UPDATE OR DELETE ON supplier_payment_lines
  FOR EACH ROW EXECUTE FUNCTION protect_supplier_payment_line();

-- ------------------------------------------------------------------ allocations (posted history)
-- What settled an invoice: PAYMENT (a payment's allocation when it posted), ADVANCE (a payment's unallocated amount
-- applied later, with its Dr ACCOUNTS_PAYABLE / Cr SUPPLIER_ADVANCES entry), DEBIT_NOTE (a debit note applied to the
-- invoice). Reversing a payment adds a negative row for each of its allocations (reverses_allocation_id).
CREATE TABLE payable_allocations (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  supplier_id text NOT NULL,
  invoice_id text NOT NULL,
  source_type text NOT NULL CHECK (source_type IN ('PAYMENT', 'ADVANCE', 'DEBIT_NOTE')),
  payment_id text,
  debit_note_id text,
  amount numeric(20,6) NOT NULL CHECK (amount <> 0),
  allocation_date date NOT NULL,
  entry_id text,
  reverses_allocation_id text,
  created_by text REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, reverses_allocation_id),
  FOREIGN KEY (tenant_id, supplier_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES supplier_invoices(tenant_id, id),
  FOREIGN KEY (tenant_id, payment_id) REFERENCES supplier_payments(tenant_id, id),
  FOREIGN KEY (tenant_id, debit_note_id) REFERENCES supplier_debit_notes(tenant_id, id),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, reverses_allocation_id) REFERENCES payable_allocations(tenant_id, id),
  CHECK ((source_type IN ('PAYMENT', 'ADVANCE')) = (payment_id IS NOT NULL)),
  CHECK ((source_type = 'DEBIT_NOTE') = (debit_note_id IS NOT NULL)),
  CHECK ((amount < 0) = (reverses_allocation_id IS NOT NULL)));
CREATE INDEX payable_allocations_tenant_invoice ON payable_allocations(tenant_id, invoice_id, allocation_date);
CREATE INDEX payable_allocations_tenant_payment ON payable_allocations(tenant_id, payment_id);
CREATE INDEX payable_allocations_tenant_note ON payable_allocations(tenant_id, debit_note_id);
CREATE INDEX payable_allocations_tenant_supplier ON payable_allocations(tenant_id, supplier_id, allocation_date);
CREATE TRIGGER payable_allocations_immutable BEFORE UPDATE OR DELETE ON payable_allocations
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- Last line of defence: an invoice is never settled beyond its total, a debit note never applied beyond its total and a
-- payment never allocated beyond its amount; allocations belong to the invoice's supplier.
CREATE FUNCTION payable_allocation_within_open() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_invoice supplier_invoices%ROWTYPE;
  v_total numeric;
BEGIN
  SELECT * INTO v_invoice FROM supplier_invoices WHERE tenant_id = NEW.tenant_id AND id = NEW.invoice_id;
  IF v_invoice.supplier_id <> NEW.supplier_id THEN
    RAISE EXCEPTION 'An allocation belongs to the supplier of invoice %', v_invoice.number;
  END IF;
  SELECT COALESCE(SUM(amount), 0) INTO v_total FROM payable_allocations
   WHERE tenant_id = NEW.tenant_id AND invoice_id = NEW.invoice_id;
  IF v_total > v_invoice.total_amount OR v_total < 0 THEN
    RAISE EXCEPTION 'Allocations would exceed the open amount of invoice %', v_invoice.number;
  END IF;
  IF NEW.payment_id IS NOT NULL THEN
    IF (SELECT COALESCE(SUM(amount), 0) FROM payable_allocations
         WHERE tenant_id = NEW.tenant_id AND payment_id = NEW.payment_id)
       > (SELECT amount FROM supplier_payments WHERE tenant_id = NEW.tenant_id AND id = NEW.payment_id) THEN
      RAISE EXCEPTION 'Allocations would exceed the amount of the payment';
    END IF;
  END IF;
  IF NEW.debit_note_id IS NOT NULL THEN
    IF (SELECT COALESCE(SUM(amount), 0) FROM payable_allocations
         WHERE tenant_id = NEW.tenant_id AND debit_note_id = NEW.debit_note_id)
       > (SELECT total_amount FROM supplier_debit_notes WHERE tenant_id = NEW.tenant_id AND id = NEW.debit_note_id) THEN
      RAISE EXCEPTION 'Allocations would exceed the amount of the debit note';
    END IF;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER payable_allocation_guard AFTER INSERT ON payable_allocations
  FOR EACH ROW EXECUTE FUNCTION payable_allocation_within_open();
