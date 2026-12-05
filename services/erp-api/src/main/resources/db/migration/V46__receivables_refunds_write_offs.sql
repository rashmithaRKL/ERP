-- V46 Phase 4 receivables settlement: customer refunds (RFD-...) of unapplied receipt advances, and write-offs (WO-...)
-- of the open balance of posted customer invoices as bad debts, with independent approval through a
-- CUSTOMER_WRITE_OFF approval policy, reversal of both, and a bulk small-balance write-off.
--
-- Postings (Store.journal, source SYSTEM, dated on the document date, reference = document number):
--   refund            Dr CUSTOMER_ADVANCES        / Cr the settlement account (BANK, CASH or another asset account)
--   refund reversal   Dr the settlement account   / Cr CUSTOMER_ADVANCES        (a bounced transfer restores the advance)
--   write-off         Dr BAD_DEBT_EXPENSE         / Cr ACCOUNTS_RECEIVABLE
--   write-off reversal Dr ACCOUNTS_RECEIVABLE     / Cr BAD_DEBT_EXPENSE         (debt recovered: the invoice reopens)
-- A write-off never touches tax: the output tax of the invoice stays declared (VAT bad-debt relief is out of scope; a
-- credit note is the document that reduces tax).
--
-- Credit balances: V26 never lets credit notes and payments exceed an invoice (credited + paid <= gross), and every
-- overpayment is held as a receipt advance, so a customer's only refundable money is the unapplied advance of its
-- receipts. A refund therefore always draws on one receipt's advance.

-- ------------------------------------------------------------------ chart: the bad-debt expense
-- BAD_DEBT_EXPENSE is a new posting code (a system account, never deactivated). It is added by its own seed function
-- and tenant trigger, like V41's WHT_PAYABLE, without replacing seed_chart_of_accounts. The trigger name sorts after
-- tenant_chart_of_accounts, so the EXPENSES header already exists when a new tenant's account is linked to it.
CREATE FUNCTION seed_receivables_settlement_accounts(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO gl_accounts(id, tenant_id, code, name, type, contra, postable, system, description)
  VALUES (gen_random_uuid()::text, p_tenant, 'BAD_DEBT_EXPENSE', 'Bad debt expense', 'EXPENSE', false, true, true,
          'Customer invoices written off as uncollectable (V46)')
  ON CONFLICT (tenant_id, code) DO NOTHING;
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'BAD_DEBT_EXPENSE' AND g.parent_id IS NULL AND g.type = 'EXPENSE'
    AND p.tenant_id = p_tenant AND p.code = 'EXPENSES' AND NOT p.postable AND p.type = 'EXPENSE';
END $$;

CREATE FUNCTION seed_tenant_receivables_settlement_accounts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_receivables_settlement_accounts(NEW.id);
  RETURN NULL;
END $$;
CREATE TRIGGER tenant_receivables_settlement_accounts AFTER INSERT ON tenants
  FOR EACH ROW EXECUTE FUNCTION seed_tenant_receivables_settlement_accounts();
SELECT seed_receivables_settlement_accounts(id) FROM tenants;

-- ------------------------------------------------------------------ approval policy for customer write-offs
-- Additive: CUSTOMER_WRITE_OFF is appended to whatever document types the constraint allows when this migration runs
-- (V24 added MANUAL_JOURNAL, V27 SUPPLIER_PAYMENT; a sibling Phase 4 migration may add its own). FINANCE is already an
-- approver role.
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
  IF position('''CUSTOMER_WRITE_OFF''' IN v_def) = 0 THEN
    v_def := regexp_replace(v_def, '::text\]', '::text, ''CUSTOMER_WRITE_OFF''::text]');
    ALTER TABLE approval_policies DROP CONSTRAINT approval_policies_document_type_check;
    EXECUTE 'ALTER TABLE approval_policies ADD CONSTRAINT approval_policies_document_type_check ' || v_def;
  END IF;
END $$;

-- ------------------------------------------------------------------ invoices: written-off amount
-- A posted write-off settles its invoice like an allocation: open_amount = gross - credited - paid - written off, and
-- the invoice can become PAID. The generated column is re-created with the new expression (PostgreSQL cannot change the
-- expression of a stored generated column in place); nothing depends on it in the schema.
ALTER TABLE customer_invoices
  ADD COLUMN written_off_amount numeric(20,6) NOT NULL DEFAULT 0 CHECK (written_off_amount >= 0);
ALTER TABLE customer_invoices DROP COLUMN open_amount;
ALTER TABLE customer_invoices
  ADD COLUMN open_amount numeric(20,6)
    GENERATED ALWAYS AS (gross_amount - credited_amount - paid_amount - written_off_amount) STORED;
ALTER TABLE customer_invoices
  ADD CONSTRAINT customer_invoices_settled_within_gross
    CHECK (credited_amount + paid_amount + written_off_amount <= gross_amount),
  ADD CONSTRAINT customer_invoices_draft_not_written_off CHECK (status <> 'DRAFT' OR written_off_amount = 0),
  ADD CONSTRAINT customer_invoices_tenant_id_customer UNIQUE (tenant_id, id, customer_id);

-- ------------------------------------------------------------------ receipts: refunded amount
-- A refund pays back part of a receipt's advance: unallocated_amount = amount - allocated - refunded while POSTED.
-- A receipt with a refund that is not reversed cannot be reversed itself.
ALTER TABLE customer_receipts
  ADD COLUMN refunded_amount numeric(20,6) NOT NULL DEFAULT 0 CHECK (refunded_amount >= 0);
ALTER TABLE customer_receipts DROP COLUMN unallocated_amount;
ALTER TABLE customer_receipts
  ADD COLUMN unallocated_amount numeric(20,6) GENERATED ALWAYS AS
    (CASE WHEN status = 'REVERSED' THEN 0 ELSE amount - allocated_amount - refunded_amount END) STORED;
ALTER TABLE customer_receipts
  ADD CONSTRAINT customer_receipts_refunded_within_amount CHECK (allocated_amount + refunded_amount <= amount),
  ADD CONSTRAINT customer_receipts_reversed_not_refunded CHECK (status <> 'REVERSED' OR refunded_amount = 0),
  ADD CONSTRAINT customer_receipts_tenant_id_customer UNIQUE (tenant_id, id, customer_id);

-- ------------------------------------------------------------------ customer refunds
-- POSTED when recorded (FINANCE/ADMIN; no approval) -> REVERSED (a bounced or recalled transfer restores the advance).
CREATE TABLE customer_refunds (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  customer_id text NOT NULL,
  receipt_id text NOT NULL,
  refund_date date NOT NULL,
  amount numeric(20,6) NOT NULL CHECK (amount > 0),
  method text NOT NULL CHECK (method IN ('BANK_TRANSFER','CHEQUE','CASH','CARD','OTHER')),
  settlement_account text NOT NULL,
  reference text CHECK (reference IS NULL OR length(reference) <= 80),
  notes text NOT NULL DEFAULT '' CHECK (length(notes) <= 400),
  status text NOT NULL DEFAULT 'POSTED' CHECK (status IN ('POSTED','REVERSED')),
  entry_id text NOT NULL,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  reversed_on date,
  reversal_reason text CHECK (reversal_reason IS NULL OR length(btrim(reversal_reason)) BETWEEN 5 AND 400),
  reversed_by text REFERENCES users(id),
  reversed_at timestamptz,
  reversal_entry_id text,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  -- the refund belongs to its receipt's customer
  FOREIGN KEY (tenant_id, receipt_id, customer_id) REFERENCES customer_receipts(tenant_id, id, customer_id),
  FOREIGN KEY (tenant_id, settlement_account) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, reversal_entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK ((status = 'REVERSED') = (reversed_on IS NOT NULL)),
  CHECK (status <> 'REVERSED' OR (reversal_reason IS NOT NULL AND reversed_by IS NOT NULL
                                  AND reversed_at IS NOT NULL AND reversal_entry_id IS NOT NULL)),
  CHECK (reversed_on IS NULL OR reversed_on >= refund_date)
);
CREATE INDEX customer_refunds_tenant_created ON customer_refunds(tenant_id, created_at DESC, id DESC);
CREATE INDEX customer_refunds_tenant_receipt ON customer_refunds(tenant_id, receipt_id, refund_date);
CREATE INDEX customer_refunds_tenant_customer ON customer_refunds(tenant_id, customer_id, refund_date);

-- Refunds are never deleted; a POSTED refund only becomes REVERSED (its posting frozen); REVERSED refunds are frozen.
CREATE FUNCTION protect_customer_refund() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Refund % is a permanent record and cannot be deleted; reverse it instead', OLD.number;
  END IF;
  IF OLD.status = 'REVERSED' THEN
    RAISE EXCEPTION 'Refund % is reversed; its record is immutable', OLD.number;
  END IF;
  IF NEW.status <> 'REVERSED'
     OR (NEW.id, NEW.tenant_id, NEW.number, NEW.customer_id, NEW.receipt_id, NEW.refund_date, NEW.amount, NEW.method,
         NEW.settlement_account, NEW.reference, NEW.notes, NEW.entry_id, NEW.created_by, NEW.created_at)
        IS DISTINCT FROM
        (OLD.id, OLD.tenant_id, OLD.number, OLD.customer_id, OLD.receipt_id, OLD.refund_date, OLD.amount, OLD.method,
         OLD.settlement_account, OLD.reference, OLD.notes, OLD.entry_id, OLD.created_by, OLD.created_at) THEN
    RAISE EXCEPTION 'Refund % is posted; reverse it instead of changing it', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER customer_refund_guard BEFORE UPDATE OR DELETE ON customer_refunds
  FOR EACH ROW EXECUTE FUNCTION protect_customer_refund();

-- ------------------------------------------------------------------ customer write-offs
-- DRAFT (editable) -> submit -> SUBMITTED -> independent approval -> POSTED (or POSTED on submit when the
-- CUSTOMER_WRITE_OFF policy needs no second person for the amount); SUBMITTED can be returned to DRAFT; DRAFT and
-- SUBMITTED cancelled; POSTED reversed (debt recovered). kind SMALL_BALANCE: created by the bulk small-balance write-off
-- (batch_id groups one run).
CREATE TABLE customer_write_offs (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  invoice_id text NOT NULL,
  customer_id text NOT NULL,
  kind text NOT NULL DEFAULT 'BAD_DEBT' CHECK (kind IN ('BAD_DEBT','SMALL_BALANCE')),
  batch_id text,
  write_off_date date NOT NULL,
  amount numeric(20,6) NOT NULL CHECK (amount > 0),
  reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 5 AND 400),
  status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','SUBMITTED','POSTED','REVERSED','CANCELLED')),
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
  reversed_on date,
  reversal_reason text CHECK (reversal_reason IS NULL OR length(btrim(reversal_reason)) BETWEEN 5 AND 400),
  reversed_by text REFERENCES users(id),
  reversed_at timestamptz,
  reversal_entry_id text,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  -- the write-off belongs to its invoice's customer
  FOREIGN KEY (tenant_id, invoice_id, customer_id) REFERENCES customer_invoices(tenant_id, id, customer_id),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, reversal_entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK ((kind = 'SMALL_BALANCE') = (batch_id IS NOT NULL)),
  CHECK ((status IN ('POSTED','REVERSED')) = (entry_id IS NOT NULL AND posted_at IS NOT NULL)),
  CHECK ((status = 'REVERSED') = (reversed_on IS NOT NULL AND reversal_entry_id IS NOT NULL)),
  CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL)),
  CHECK (status IN ('DRAFT','CANCELLED') OR submitted_at IS NOT NULL),
  CHECK (reversed_on IS NULL OR reversed_on >= write_off_date),
  -- Independent approval: never the creator, the last editor or the submitter (ADMIN included).
  CHECK (approved_by IS NULL OR (approved_by <> created_by AND approved_by <> updated_by
                                 AND approved_by IS DISTINCT FROM submitted_by))
);
CREATE INDEX customer_write_offs_tenant_created ON customer_write_offs(tenant_id, created_at DESC, id DESC);
CREATE INDEX customer_write_offs_tenant_status ON customer_write_offs(tenant_id, status, created_at DESC);
CREATE INDEX customer_write_offs_tenant_invoice ON customer_write_offs(tenant_id, invoice_id, write_off_date);
CREATE INDEX customer_write_offs_tenant_customer ON customer_write_offs(tenant_id, customer_id, write_off_date);

-- Write-offs are never deleted and keep their identity; CANCELLED and REVERSED write-offs are frozen; a POSTED write-off
-- may only become REVERSED, without changing what was posted.
CREATE FUNCTION protect_customer_write_off() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Write-off % is a permanent record and cannot be deleted; cancel or reverse it instead', OLD.number;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.number, NEW.created_by, NEW.created_at, NEW.kind, NEW.batch_id)
     IS DISTINCT FROM (OLD.id, OLD.tenant_id, OLD.number, OLD.created_by, OLD.created_at, OLD.kind, OLD.batch_id) THEN
    RAISE EXCEPTION 'A write-off keeps its identity';
  END IF;
  IF OLD.status IN ('CANCELLED', 'REVERSED') THEN
    RAISE EXCEPTION 'Write-off % is %; its record is immutable', OLD.number, lower(OLD.status);
  END IF;
  IF OLD.status = 'POSTED' AND (
      NEW.status <> 'REVERSED'
      OR (NEW.invoice_id, NEW.customer_id, NEW.write_off_date, NEW.amount, NEW.reason, NEW.updated_by, NEW.updated_at,
          NEW.submitted_by, NEW.submitted_at, NEW.approval_required, NEW.approval_threshold, NEW.approved_by,
          NEW.approved_at, NEW.posted_at, NEW.entry_id)
         IS DISTINCT FROM
         (OLD.invoice_id, OLD.customer_id, OLD.write_off_date, OLD.amount, OLD.reason, OLD.updated_by, OLD.updated_at,
          OLD.submitted_by, OLD.submitted_at, OLD.approval_required, OLD.approval_threshold, OLD.approved_by,
          OLD.approved_at, OLD.posted_at, OLD.entry_id)) THEN
    RAISE EXCEPTION 'Write-off % is posted; reverse it instead of changing it', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER customer_write_off_guard BEFORE UPDATE OR DELETE ON customer_write_offs
  FOR EACH ROW EXECUTE FUNCTION protect_customer_write_off();

-- ------------------------------------------------------------------ open balance
-- V26's definition plus refunds (the advance paid back is owed again, so the balance rises) less posted write-offs.
-- Equals ACCOUNTS_RECEIVABLE less CUSTOMER_ADVANCES of the customer.
CREATE OR REPLACE FUNCTION customer_open_balance(p_tenant text, p_customer text) RETURNS numeric LANGUAGE sql STABLE AS $$
  SELECT COALESCE((SELECT SUM(d.revenue_amount) FROM deliveries d
                   JOIN sales_orders so ON so.tenant_id = d.tenant_id AND so.id = d.sales_order_id
                   WHERE d.tenant_id = p_tenant AND so.customer_id = p_customer), 0)
       - COALESCE((SELECT SUM(r.credit_amount) FROM customer_returns r
                   JOIN sales_orders so ON so.tenant_id = r.tenant_id AND so.id = r.sales_order_id
                   WHERE r.tenant_id = p_tenant AND so.customer_id = p_customer), 0)
       + COALESCE((SELECT SUM(i.gross_amount - i.delivered_net) FROM customer_invoices i
                   WHERE i.tenant_id = p_tenant AND i.customer_id = p_customer AND i.posted_at IS NOT NULL), 0)
       - COALESCE((SELECT SUM(c.ar_amount) FROM customer_credit_notes c
                   WHERE c.tenant_id = p_tenant AND c.customer_id = p_customer), 0)
       - COALESCE((SELECT SUM(r.amount) FROM customer_receipts r
                   WHERE r.tenant_id = p_tenant AND r.customer_id = p_customer AND r.status = 'POSTED'), 0)
       + COALESCE((SELECT SUM(f.amount) FROM customer_refunds f
                   WHERE f.tenant_id = p_tenant AND f.customer_id = p_customer AND f.status = 'POSTED'), 0)
       - COALESCE((SELECT SUM(w.amount) FROM customer_write_offs w
                   WHERE w.tenant_id = p_tenant AND w.customer_id = p_customer AND w.status = 'POSTED'), 0)
$$;
