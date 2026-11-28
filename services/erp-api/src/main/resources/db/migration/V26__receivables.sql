-- V26 Phase 4 receivables: customer invoices (INV-...) built from delivered, not yet invoiced delivery lines plus
-- non-stock charge lines, credit notes (CN-...) against posted invoices (allowances, or the tax of a posted customer
-- return), cash receipts (RCT-...) with allocation to open invoices, advances for the unallocated part, receipt reversal,
-- and the customer open balance used by statements, ageing and the sales credit-limit warning.
--
-- Postings (all through Store.journal, source SYSTEM, dated on the document date): the dispatch postings of the sales
-- feature are unchanged (each delivery already debits ACCOUNTS_RECEIVABLE and credits SALES_REVENUE with its net), so an
-- invoice posts only its tax (to the tax code's output account), its charge lines (to their income account) and the
-- difference between the invoiced net of its delivery lines and the net already recognized on dispatch (SALES_REVENUE).
-- No new ledger account is needed: BANK, CASH, OUTPUT_TAX, SALES_RETURNS and CUSTOMER_ADVANCES were reserved by V24.

-- ------------------------------------------------------------------ customer invoices
-- DRAFT (editable, SALES may prepare it) -> POSTED -> PARTLY_PAID -> PAID; CREDITED when credit notes close it without
-- payment; CANCELLED only from DRAFT. open_amount = gross - credited - paid, never negative.
CREATE TABLE customer_invoices (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  customer_id text NOT NULL,
  status text NOT NULL DEFAULT 'DRAFT'
    CHECK (status IN ('DRAFT','POSTED','PARTLY_PAID','PAID','CREDITED','CANCELLED')),
  invoice_date date NOT NULL,
  due_date date NOT NULL,
  customer_reference text CHECK (customer_reference IS NULL OR length(customer_reference) <= 80),
  notes text NOT NULL DEFAULT '' CHECK (length(notes) <= 1000),
  prices_include_tax boolean NOT NULL DEFAULT false,
  line_count integer NOT NULL DEFAULT 0 CHECK (line_count >= 0),
  -- net of every line (the tax base), its tax and gross, to the cent
  net_amount numeric(20,6) NOT NULL DEFAULT 0,
  tax_amount numeric(20,6) NOT NULL DEFAULT 0,
  gross_amount numeric(20,6) NOT NULL DEFAULT 0,
  -- delivery lines: the net already in ACCOUNTS_RECEIVABLE from dispatch (less returns netted before posting), and the
  -- invoiced net minus that amount, posted to SALES_REVENUE (signed); charge lines: their net (credited to income)
  delivered_net numeric(20,6) NOT NULL DEFAULT 0,
  revenue_adjustment numeric(20,6) NOT NULL DEFAULT 0,
  charges_net numeric(20,6) NOT NULL DEFAULT 0,
  credited_amount numeric(20,6) NOT NULL DEFAULT 0 CHECK (credited_amount >= 0),
  paid_amount numeric(20,6) NOT NULL DEFAULT 0 CHECK (paid_amount >= 0),
  open_amount numeric(20,6) GENERATED ALWAYS AS (gross_amount - credited_amount - paid_amount) STORED,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  posted_by text REFERENCES users(id),
  posted_at timestamptz,
  entry_id text,
  cancelled_by text REFERENCES users(id),
  cancelled_at timestamptz,
  cancel_reason text,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK (due_date >= invoice_date),
  CHECK (credited_amount + paid_amount <= gross_amount),
  CHECK ((status IN ('POSTED','PARTLY_PAID','PAID','CREDITED')) = (posted_at IS NOT NULL)),
  CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL)),
  CHECK (status <> 'DRAFT' OR (credited_amount = 0 AND paid_amount = 0))
);
CREATE INDEX customer_invoices_tenant_created ON customer_invoices(tenant_id, created_at DESC, id DESC);
CREATE INDEX customer_invoices_tenant_status ON customer_invoices(tenant_id, status, due_date);
CREATE INDEX customer_invoices_tenant_customer ON customer_invoices(tenant_id, customer_id, invoice_date);

-- DELIVERY lines invoice one delivery (its delivered quantity less returns); CHARGE lines are non-stock lines (freight,
-- services) credited to an income account. unit_price is per entered unit: a delivery line uses the sales order line's
-- unit and factor, so amount = quantity / factor x unit_price x (100 - discount) / 100, rounded to the cent.
CREATE TABLE customer_invoice_lines (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  invoice_id text NOT NULL,
  line_no integer NOT NULL CHECK (line_no > 0),
  kind text NOT NULL CHECK (kind IN ('DELIVERY','CHARGE')),
  delivery_id text,
  sales_order_id text,
  sales_order_line_id text,
  item_id text,
  description text NOT NULL CHECK (length(btrim(description)) BETWEEN 1 AND 200),
  quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
  unit text NOT NULL CHECK (length(btrim(unit)) BETWEEN 1 AND 20),
  factor numeric(20,6) NOT NULL DEFAULT 1 CHECK (factor > 0),
  unit_price numeric(20,6) NOT NULL CHECK (unit_price >= 0),
  discount_pct numeric(9,6) NOT NULL DEFAULT 0 CHECK (discount_pct >= 0 AND discount_pct <= 100),
  amount numeric(20,6) NOT NULL CHECK (amount >= 0),
  net_amount numeric(20,6) NOT NULL DEFAULT 0,
  tax_amount numeric(20,6) NOT NULL DEFAULT 0,
  gross_amount numeric(20,6) NOT NULL DEFAULT 0,
  -- the code chosen on the line (null = resolved: exemption, item, customer, tenant default) and the applied one
  tax_code_id text,
  applied_tax_code_id text,
  income_account text,
  delivered_net numeric(20,6) NOT NULL DEFAULT 0,
  -- customer returns of the delivery already deducted from the invoiced quantity when the invoice was saved/posted
  netted_returns text[] NOT NULL DEFAULT '{}',
  cancelled boolean NOT NULL DEFAULT false,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, invoice_id, id),
  UNIQUE (tenant_id, invoice_id, line_no),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES customer_invoices(tenant_id, id),
  FOREIGN KEY (tenant_id, delivery_id) REFERENCES deliveries(tenant_id, id),
  FOREIGN KEY (tenant_id, sales_order_id, sales_order_line_id) REFERENCES sales_order_lines(tenant_id, sales_order_id, id),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, tax_code_id) REFERENCES tax_codes(tenant_id, id),
  FOREIGN KEY (tenant_id, applied_tax_code_id) REFERENCES tax_codes(tenant_id, id),
  FOREIGN KEY (tenant_id, income_account) REFERENCES gl_accounts(tenant_id, code),
  CHECK ((kind = 'DELIVERY') = (delivery_id IS NOT NULL)),
  CHECK ((kind = 'DELIVERY') = (sales_order_line_id IS NOT NULL)),
  CHECK ((kind = 'CHARGE') = (income_account IS NOT NULL)),
  CHECK (kind = 'DELIVERY' OR delivered_net = 0)
);
CREATE INDEX customer_invoice_lines_tenant_invoice ON customer_invoice_lines(tenant_id, invoice_id, line_no);
-- A delivery line is invoiced at most once: one line of a draft or posted invoice (a cancelled draft releases it).
CREATE UNIQUE INDEX customer_invoice_lines_delivery_once ON customer_invoice_lines(tenant_id, delivery_id)
  WHERE delivery_id IS NOT NULL AND NOT cancelled;

-- Invoices are never deleted. A posted invoice keeps its document (customer, dates, lines, amounts, entry); only its
-- settlement (credited, paid) and the status derived from it change. Cancelled invoices are frozen.
CREATE FUNCTION protect_customer_invoice() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Invoice % is a permanent record and cannot be deleted; cancel the draft instead', OLD.number;
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.number <> OLD.number THEN
    RAISE EXCEPTION 'An invoice keeps its identity';
  END IF;
  IF OLD.status = 'CANCELLED' THEN
    RAISE EXCEPTION 'Invoice % is cancelled; its record is immutable', OLD.number;
  END IF;
  IF OLD.status <> 'DRAFT' AND (
      NEW.status IN ('DRAFT', 'CANCELLED')
      OR (NEW.customer_id, NEW.invoice_date, NEW.due_date, NEW.customer_reference, NEW.notes, NEW.prices_include_tax,
          NEW.line_count, NEW.net_amount, NEW.tax_amount, NEW.gross_amount, NEW.delivered_net,
          NEW.revenue_adjustment, NEW.charges_net, NEW.created_by, NEW.created_at, NEW.posted_by, NEW.posted_at,
          NEW.entry_id)
         IS DISTINCT FROM
         (OLD.customer_id, OLD.invoice_date, OLD.due_date, OLD.customer_reference, OLD.notes, OLD.prices_include_tax,
          OLD.line_count, OLD.net_amount, OLD.tax_amount, OLD.gross_amount, OLD.delivered_net,
          OLD.revenue_adjustment, OLD.charges_net, OLD.created_by, OLD.created_at, OLD.posted_by, OLD.posted_at,
          OLD.entry_id)) THEN
    RAISE EXCEPTION 'Invoice % is posted; issue a credit note instead of changing it', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER customer_invoice_guard BEFORE UPDATE OR DELETE ON customer_invoices
  FOR EACH ROW EXECUTE FUNCTION protect_customer_invoice();

-- Lines change only while their invoice is a DRAFT (posting and cancelling update them before the header changes).
CREATE FUNCTION protect_customer_invoice_line() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_invoice text := CASE WHEN TG_OP = 'DELETE' THEN OLD.invoice_id ELSE NEW.invoice_id END;
  v_tenant text := CASE WHEN TG_OP = 'DELETE' THEN OLD.tenant_id ELSE NEW.tenant_id END;
  v_status text;
  v_number text;
BEGIN
  IF TG_OP = 'UPDATE' AND (NEW.invoice_id <> OLD.invoice_id OR NEW.tenant_id <> OLD.tenant_id) THEN
    RAISE EXCEPTION 'An invoice line cannot move to another invoice';
  END IF;
  SELECT status, number INTO v_status, v_number FROM customer_invoices WHERE tenant_id = v_tenant AND id = v_invoice;
  IF v_status <> 'DRAFT' THEN
    RAISE EXCEPTION 'Invoice % is %; only drafts can be edited', v_number, lower(v_status);
  END IF;
  RETURN CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
END $$;
CREATE TRIGGER customer_invoice_lines_guard BEFORE INSERT OR UPDATE OR DELETE ON customer_invoice_lines
  FOR EACH ROW EXECUTE FUNCTION protect_customer_invoice_line();

-- ------------------------------------------------------------------ credit notes (posted history)
-- ALLOWANCE: a price or quantity allowance on invoice lines (Dr SALES_RETURNS, or the charge's income account, and the
-- output tax / Cr ACCOUNTS_RECEIVABLE). RETURN: the tax of a customer return already posted by the sales feature (the
-- return reversed the net on dispatch terms), plus any difference between the invoiced and the returned net.
-- ar_amount is what the credit note credits to ACCOUNTS_RECEIVABLE (signed); gross_amount reduces the invoice.
CREATE TABLE customer_credit_notes (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  invoice_id text NOT NULL,
  customer_id text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('ALLOWANCE','RETURN')),
  return_id text,
  credit_date date NOT NULL,
  reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 5 AND 400),
  net_amount numeric(20,6) NOT NULL CHECK (net_amount >= 0),
  tax_amount numeric(20,6) NOT NULL CHECK (tax_amount >= 0),
  gross_amount numeric(20,6) NOT NULL CHECK (gross_amount > 0),
  revenue_amount numeric(20,6) NOT NULL DEFAULT 0,
  ar_amount numeric(20,6) NOT NULL,
  entry_id text,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES customer_invoices(tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, return_id) REFERENCES customer_returns(tenant_id, id),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK ((kind = 'RETURN') = (return_id IS NOT NULL)),
  CHECK (gross_amount = net_amount + tax_amount)
);
CREATE INDEX customer_credit_notes_tenant_created ON customer_credit_notes(tenant_id, created_at DESC, id DESC);
CREATE INDEX customer_credit_notes_tenant_invoice ON customer_credit_notes(tenant_id, invoice_id);
CREATE INDEX customer_credit_notes_tenant_customer ON customer_credit_notes(tenant_id, customer_id, credit_date);
-- A customer return is credited at most once.
CREATE UNIQUE INDEX customer_credit_notes_return_once ON customer_credit_notes(tenant_id, return_id)
  WHERE return_id IS NOT NULL;

CREATE TABLE customer_credit_note_lines (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  credit_note_id text NOT NULL,
  line_no integer NOT NULL CHECK (line_no > 0),
  invoice_line_id text NOT NULL,
  description text NOT NULL CHECK (length(btrim(description)) BETWEEN 1 AND 200),
  quantity numeric(20,6),
  net_amount numeric(20,6) NOT NULL CHECK (net_amount >= 0),
  tax_amount numeric(20,6) NOT NULL CHECK (tax_amount >= 0),
  gross_amount numeric(20,6) NOT NULL CHECK (gross_amount >= 0),
  tax_code_id text,
  account text NOT NULL,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, credit_note_id, line_no),
  FOREIGN KEY (tenant_id, credit_note_id) REFERENCES customer_credit_notes(tenant_id, id),
  FOREIGN KEY (tenant_id, invoice_line_id) REFERENCES customer_invoice_lines(tenant_id, id),
  FOREIGN KEY (tenant_id, tax_code_id) REFERENCES tax_codes(tenant_id, id),
  FOREIGN KEY (tenant_id, account) REFERENCES gl_accounts(tenant_id, code),
  CHECK (gross_amount = net_amount + tax_amount)
);
CREATE INDEX customer_credit_note_lines_tenant_line ON customer_credit_note_lines(tenant_id, invoice_line_id);
CREATE TRIGGER customer_credit_notes_immutable BEFORE UPDATE OR DELETE ON customer_credit_notes
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER customer_credit_note_lines_immutable BEFORE UPDATE OR DELETE ON customer_credit_note_lines
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ cash receipts
-- Dr the settlement account (an active, postable ASSET account; BANK by default) / Cr ACCOUNTS_RECEIVABLE for the
-- allocated part and CUSTOMER_ADVANCES for the rest. POSTED -> REVERSED (a bounced cheque) reopens the invoices.
CREATE TABLE customer_receipts (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  customer_id text NOT NULL,
  receipt_date date NOT NULL,
  amount numeric(20,6) NOT NULL CHECK (amount > 0),
  method text NOT NULL CHECK (method IN ('BANK_TRANSFER','CHEQUE','CASH','CARD','OTHER')),
  settlement_account text NOT NULL,
  reference text CHECK (reference IS NULL OR length(reference) <= 80),
  notes text NOT NULL DEFAULT '' CHECK (length(notes) <= 400),
  status text NOT NULL DEFAULT 'POSTED' CHECK (status IN ('POSTED','REVERSED')),
  allocated_amount numeric(20,6) NOT NULL DEFAULT 0 CHECK (allocated_amount >= 0 AND allocated_amount <= amount),
  unallocated_amount numeric(20,6) GENERATED ALWAYS AS
    (CASE WHEN status = 'REVERSED' THEN 0 ELSE amount - allocated_amount END) STORED,
  entry_id text,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  reversed_on date,
  reversal_reason text,
  reversed_by text REFERENCES users(id),
  reversed_at timestamptz,
  reversal_entry_id text,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, settlement_account) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, reversal_entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK ((status = 'REVERSED') = (reversed_on IS NOT NULL)),
  CHECK (status <> 'REVERSED' OR (allocated_amount = 0 AND reversal_reason IS NOT NULL)),
  CHECK (reversed_on IS NULL OR reversed_on >= receipt_date)
);
CREATE INDEX customer_receipts_tenant_created ON customer_receipts(tenant_id, created_at DESC, id DESC);
CREATE INDEX customer_receipts_tenant_customer ON customer_receipts(tenant_id, customer_id, receipt_date);

-- Receipts are never deleted; a POSTED receipt changes only its allocated amount (allocations of its advance) or becomes
-- REVERSED with its reversal; reversed receipts are frozen.
CREATE FUNCTION protect_customer_receipt() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Receipt % is a permanent record and cannot be deleted; reverse it instead', OLD.number;
  END IF;
  IF OLD.status = 'REVERSED' THEN
    RAISE EXCEPTION 'Receipt % is reversed; its record is immutable', OLD.number;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.number, NEW.customer_id, NEW.receipt_date, NEW.amount, NEW.method,
      NEW.settlement_account, NEW.reference, NEW.notes, NEW.entry_id, NEW.created_by, NEW.created_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.number, OLD.customer_id, OLD.receipt_date, OLD.amount, OLD.method,
      OLD.settlement_account, OLD.reference, OLD.notes, OLD.entry_id, OLD.created_by, OLD.created_at) THEN
    RAISE EXCEPTION 'Receipt % is posted; reverse it instead of changing it', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER customer_receipt_guard BEFORE UPDATE OR DELETE ON customer_receipts
  FOR EACH ROW EXECUTE FUNCTION protect_customer_receipt();

-- Allocation history (append-only): RECEIPT = allocated when the receipt was posted, ADVANCE = the receipt's unallocated
-- advance applied later (Dr CUSTOMER_ADVANCES / Cr ACCOUNTS_RECEIVABLE), REVERSAL = negative rows of a reversed receipt.
-- An invoice's paid amount as of a date is the sum of its rows dated on or before it.
CREATE TABLE customer_receipt_allocations (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  receipt_id text NOT NULL,
  invoice_id text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('RECEIPT','ADVANCE','REVERSAL')),
  amount numeric(20,6) NOT NULL CHECK (amount <> 0),
  allocated_on date NOT NULL,
  entry_id text,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, receipt_id) REFERENCES customer_receipts(tenant_id, id),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES customer_invoices(tenant_id, id),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK ((kind = 'REVERSAL') = (amount < 0))
);
CREATE INDEX customer_receipt_allocations_tenant_invoice ON customer_receipt_allocations(tenant_id, invoice_id, allocated_on);
CREATE INDEX customer_receipt_allocations_tenant_receipt ON customer_receipt_allocations(tenant_id, receipt_id, allocated_on);
CREATE TRIGGER customer_receipt_allocations_immutable BEFORE UPDATE OR DELETE ON customer_receipt_allocations
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ open balance
-- What a customer owes now: dispatch revenue less return credits (the net the sales feature put in
-- ACCOUNTS_RECEIVABLE), plus what posted invoices added (tax, charges, price differences), less what credit notes
-- credited, less every receipt that is not reversed (allocated or held as an advance). Equals invoices (gross) - credit
-- notes - receipts + delivered-but-not-invoiced net - returns awaiting a credit note. Used by the receivables read
-- model, the partner directory and the sales credit-limit warning.
CREATE FUNCTION customer_open_balance(p_tenant text, p_customer text) RETURNS numeric LANGUAGE sql STABLE AS $$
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
$$;
