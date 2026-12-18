-- V100 (MB-27b): party, address, tax-registration, price and tax snapshots on posted commercial documents.
--
-- A snapshot is the document as it posted: the partner's name, contact, billing address and tax registration, the
-- seller (workspace) details, the POS register's printed header and footer, and per line the item, price, discount and
-- the tax code, name and rate. Reads and print views of a posted document use it instead of the live partner, item,
-- tax-code and register rows, so editing a customer, an item price or a tax rate never changes a reprint (scenario 26).
--
-- capture_document_snapshot() is the one definition. The posting commands call it, so the snapshot is part of their
-- answer. A deferred constraint trigger on every document table calls it at commit, which covers every other path
-- (procurement's purchase-order invoices, demo seeds). The backfill below calls it too. It writes once per workspace,
-- document type and document and otherwise returns the snapshot already there: a retry or a concurrent post never
-- writes a second one. Drafts are never captured.
--
-- Locks: CREATE TRIGGER waits for writers on the document tables and blocks new ones meanwhile, and the backfill reads
-- every posted document once. On a busy or large database run this migration in a maintenance window
-- (docs/deployment/OPERATIONS.md); it gives up after 30 seconds of waiting for a lock instead of queueing behind a long
-- transaction and stalling every request behind it.
SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ snapshots
-- POSTED: captured in the posting transaction. BACKFILL: a document posted before V100, captured by this migration
-- from the details current at migration time (a line's tax rate is as posted where the tax register recorded it,
-- rate_source TAX_REGISTER; otherwise the code's rate on the document date as of the migration, RATE_TABLE).
-- party_* is null for a POS walk-in (party_name is then the receipt's customer name). register_* and receipt_* are set
-- for POS documents only.
CREATE TABLE document_snapshots (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  document_type text NOT NULL CHECK (document_type IN ('CUSTOMER_INVOICE', 'CUSTOMER_CREDIT_NOTE', 'CUSTOMER_RECEIPT',
                                                        'SUPPLIER_INVOICE', 'SUPPLIER_DEBIT_NOTE', 'POS_SALE',
                                                        'POS_RETURN')),
  document_id text NOT NULL,
  document_number text NOT NULL,
  snapshot_source text NOT NULL CHECK (snapshot_source IN ('POSTED', 'BACKFILL')),
  party_id text,
  party_type text CHECK (party_type IN ('CUSTOMER', 'SUPPLIER')),
  party_name text NOT NULL,
  party_email text,
  party_phone text,
  billing_address text,
  tax_id text,
  tax_registered boolean NOT NULL DEFAULT false,
  tax_exemption_reference text,
  seller_name text NOT NULL,
  seller_tax_regime text,
  currency text NOT NULL,
  prices_include_tax boolean NOT NULL DEFAULT false,
  register_code text,
  register_name text,
  receipt_header text,
  receipt_footer text,
  captured_by text REFERENCES users(id),
  captured_at timestamptz NOT NULL DEFAULT now(),
  captured_txid bigint NOT NULL DEFAULT txid_current(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, document_type, document_id),
  FOREIGN KEY (tenant_id, party_id) REFERENCES partners(tenant_id, id),
  CHECK ((party_id IS NULL) = (party_type IS NULL)),
  CHECK ((register_code IS NULL) = (document_type NOT IN ('POS_SALE', 'POS_RETURN')))
);
CREATE INDEX document_snapshots_tenant_party ON document_snapshots(tenant_id, party_id) WHERE party_id IS NOT NULL;

-- One row per document line, copies rather than links: item and tax-code ids are kept without foreign keys so the copy
-- never depends on the rows it was taken from. kind is the line's own kind (DELIVERY, CHARGE, ITEM, EXPENSE,
-- ALLOWANCE, RETURN). tax_rate is the combined percentage; rate_source says where it came from: TAX_REGISTER (the
-- component rates the tax register recorded for the line, or for a POS on-account invoice for its receipt's line of the
-- same code), the rate as posted; RATE_TABLE (the code's rates in force on the document date when the snapshot was
-- taken: tax that is not in the register, such as a supplier's non-recoverable tax). Both null without a tax code.
CREATE TABLE document_snapshot_lines (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  snapshot_id text NOT NULL,
  line_no integer NOT NULL CHECK (line_no > 0),
  line_id text NOT NULL,
  kind text NOT NULL,
  item_id text,
  sku text,
  item_name text,
  description text NOT NULL,
  quantity numeric(20,6),
  unit text,
  unit_price numeric(20,6),
  discount_pct numeric(9,6),
  discount_amount numeric(20,6),
  net_amount numeric(20,6) NOT NULL,
  tax_code_id text,
  tax_code text,
  tax_code_name text,
  tax_kind text,
  tax_rate numeric(9,4),
  rate_source text CHECK (rate_source IN ('TAX_REGISTER', 'RATE_TABLE')),
  tax_amount numeric(20,6) NOT NULL,
  gross_amount numeric(20,6) NOT NULL,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, snapshot_id, line_no),
  FOREIGN KEY (tenant_id, snapshot_id) REFERENCES document_snapshots(tenant_id, id),
  CHECK ((rate_source IS NULL) = (tax_rate IS NULL))
);

-- Immutable: never changed or deleted (row triggers), never emptied (TRUNCATE guards, as V98), and lines are written
-- only in the transaction that captured their snapshot, so nothing can be added to a posted document's snapshot later.
CREATE TRIGGER document_snapshots_immutable BEFORE UPDATE OR DELETE ON document_snapshots
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER document_snapshot_lines_immutable BEFORE UPDATE OR DELETE ON document_snapshot_lines
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER document_snapshots_truncate_guard BEFORE TRUNCATE ON document_snapshots
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER document_snapshot_lines_truncate_guard BEFORE TRUNCATE ON document_snapshot_lines
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- captured_txid is stamped by the database on insert, whatever the caller sends, so a line can be added only by the
-- transaction that wrote its snapshot.
CREATE FUNCTION document_snapshot_stamp() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  NEW.captured_txid := txid_current();
  RETURN NEW;
END $$;
CREATE TRIGGER document_snapshots_stamp BEFORE INSERT ON document_snapshots
  FOR EACH ROW EXECUTE FUNCTION document_snapshot_stamp();

CREATE FUNCTION document_snapshot_line_written_once() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM document_snapshots s
                 WHERE s.tenant_id = NEW.tenant_id AND s.id = NEW.snapshot_id
                   AND s.captured_txid = txid_current()) THEN
    RAISE EXCEPTION 'Posted history is immutable; a document snapshot gets its lines only when it is captured';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER document_snapshot_lines_written_once BEFORE INSERT ON document_snapshot_lines
  FOR EACH ROW EXECUTE FUNCTION document_snapshot_line_written_once();

-- ------------------------------------------------------------------ capture
-- A POS on-account invoice has no tax lines of its own: its tax is recorded under the receipt (pos_sales.invoice_id),
-- whose lines of one code share one rate.
CREATE INDEX pos_sales_invoice ON pos_sales(tenant_id, invoice_id) WHERE invoice_id IS NOT NULL;
CREATE FUNCTION document_line_tax_rate(p_tenant text, p_type text, p_document text, p_line_no integer,
                                       p_tax_code text, p_date date)
RETURNS TABLE (line_rate numeric, line_rate_source text) LANGUAGE sql STABLE AS $$
  SELECT CASE WHEN p_tax_code IS NULL THEN NULL
              ELSE COALESCE(r.registered,
                            (SELECT COALESCE(SUM(v.rate), 0) FROM tax_components c
                             JOIN tax_rate_periods v ON v.tenant_id = c.tenant_id AND v.component_id = c.id
                             WHERE c.tenant_id = p_tenant AND c.tax_code_id = p_tax_code
                               AND v.effective_from <= p_date AND (v.effective_to IS NULL OR v.effective_to >= p_date)))
         END,
         CASE WHEN p_tax_code IS NULL THEN NULL
              WHEN r.registered IS NOT NULL THEN 'TAX_REGISTER' ELSE 'RATE_TABLE' END
  FROM (SELECT COALESCE(
          (SELECT SUM(tl.rate) FROM tax_lines tl
           WHERE tl.tenant_id = p_tenant AND tl.source_type = p_type AND tl.source_id = p_document
             AND tl.line_no = p_line_no AND tl.tax_code_id = p_tax_code),
          (SELECT SUM(tl.rate) FROM tax_lines tl
           WHERE tl.tenant_id = p_tenant AND tl.source_type = 'POS_SALE' AND tl.source_id = s.sale_id
             AND tl.tax_code_id = p_tax_code
             AND tl.line_no = (SELECT MIN(t2.line_no) FROM tax_lines t2
                               WHERE t2.tenant_id = p_tenant AND t2.source_type = 'POS_SALE'
                                 AND t2.source_id = s.sale_id AND t2.tax_code_id = p_tax_code))) AS registered
        FROM (SELECT CASE WHEN p_type = 'CUSTOMER_INVOICE' THEN
                (SELECT ps.id FROM pos_sales ps WHERE ps.tenant_id = p_tenant AND ps.invoice_id = p_document LIMIT 1)
              END AS sale_id) s) r
$$;

-- Returns the snapshot id, or null when the document does not exist or is not posted (a draft invoice).
CREATE FUNCTION capture_document_snapshot(p_tenant text, p_type text, p_document text, p_source text)
RETURNS text LANGUAGE plpgsql AS $$
DECLARE
  v_id text;
  v_number text;
  v_party text;
  v_name text;
  v_inclusive boolean := false;
  v_by text;
  v_register text;
  v_date date;
BEGIN
  SELECT id INTO v_id FROM document_snapshots
  WHERE tenant_id = p_tenant AND document_type = p_type AND document_id = p_document;
  IF v_id IS NOT NULL THEN
    RETURN v_id;
  END IF;

  CASE p_type
  WHEN 'CUSTOMER_INVOICE' THEN
    SELECT d.number, d.customer_id, d.prices_include_tax, d.posted_by, d.invoice_date
    INTO v_number, v_party, v_inclusive, v_by, v_date
    FROM customer_invoices d WHERE d.tenant_id = p_tenant AND d.id = p_document AND d.posted_at IS NOT NULL;
  WHEN 'CUSTOMER_CREDIT_NOTE' THEN
    SELECT d.number, d.customer_id, i.prices_include_tax, d.created_by, d.credit_date
    INTO v_number, v_party, v_inclusive, v_by, v_date
    FROM customer_credit_notes d JOIN customer_invoices i ON i.tenant_id = d.tenant_id AND i.id = d.invoice_id
    WHERE d.tenant_id = p_tenant AND d.id = p_document;
  WHEN 'CUSTOMER_RECEIPT' THEN
    SELECT d.number, d.customer_id, d.created_by, d.receipt_date
    INTO v_number, v_party, v_by, v_date
    FROM customer_receipts d WHERE d.tenant_id = p_tenant AND d.id = p_document;
  WHEN 'SUPPLIER_INVOICE' THEN
    SELECT d.number, d.supplier_id, d.created_by, d.invoice_date
    INTO v_number, v_party, v_by, v_date
    FROM supplier_invoices d WHERE d.tenant_id = p_tenant AND d.id = p_document;
  WHEN 'SUPPLIER_DEBIT_NOTE' THEN
    SELECT d.number, d.supplier_id, d.created_by, d.note_date
    INTO v_number, v_party, v_by, v_date
    FROM supplier_debit_notes d WHERE d.tenant_id = p_tenant AND d.id = p_document;
  WHEN 'POS_SALE' THEN
    SELECT d.number, d.customer_id, d.customer_name, d.prices_include_tax, d.cashier_id, d.register_id, d.business_date
    INTO v_number, v_party, v_name, v_inclusive, v_by, v_register, v_date
    FROM pos_sales d WHERE d.tenant_id = p_tenant AND d.id = p_document;
  WHEN 'POS_RETURN' THEN
    SELECT d.number, d.customer_id,
           CASE WHEN d.customer_id IS NULL THEN COALESCE(s.customer_name, 'Walk-in customer') END,
           COALESCE(s.prices_include_tax, g.prices_include_tax), d.created_by, d.register_id, d.business_date
    INTO v_number, v_party, v_name, v_inclusive, v_by, v_register, v_date
    FROM pos_returns d
    JOIN pos_registers g ON g.tenant_id = d.tenant_id AND g.id = d.register_id
    LEFT JOIN pos_sales s ON s.tenant_id = d.tenant_id AND s.id = d.sale_id
    WHERE d.tenant_id = p_tenant AND d.id = p_document;
  ELSE
    RAISE EXCEPTION 'Unknown document type % for a snapshot', p_type;
  END CASE;
  IF v_number IS NULL THEN
    RETURN NULL;
  END IF;

  INSERT INTO document_snapshots(id, tenant_id, document_type, document_id, document_number, snapshot_source,
                                 party_id, party_type, party_name, party_email, party_phone, billing_address, tax_id,
                                 tax_registered, tax_exemption_reference, seller_name, seller_tax_regime, currency,
                                 prices_include_tax, register_code, register_name, receipt_header, receipt_footer,
                                 captured_by)
  SELECT gen_random_uuid()::text, tn.id, p_type, p_document, v_number, p_source,
         p.id, p.type, COALESCE(v_name, p.name), p.email, p.phone, p.billing_address, p.tax_id,
         COALESCE(p.tax_registered, false), p.tax_exemption_reference, tn.name, COALESCE(ts.regime, tn.tax_regime),
         tn.currency, COALESCE(v_inclusive, false), g.code, g.name, g.header_text, g.footer_text, v_by
  FROM tenants tn
  LEFT JOIN partners p ON p.tenant_id = tn.id AND p.id = v_party
  LEFT JOIN tax_settings ts ON ts.tenant_id = tn.id
  LEFT JOIN pos_registers g ON g.tenant_id = tn.id AND g.id = v_register
  WHERE tn.id = p_tenant
  ON CONFLICT (tenant_id, document_type, document_id) DO NOTHING
  RETURNING id INTO v_id;
  IF v_id IS NULL THEN
    -- Another transaction captured it first.
    SELECT id INTO v_id FROM document_snapshots
    WHERE tenant_id = p_tenant AND document_type = p_type AND document_id = p_document;
    RETURN v_id;
  END IF;

  IF p_type = 'CUSTOMER_INVOICE' THEN
    INSERT INTO document_snapshot_lines(id, tenant_id, snapshot_id, line_no, line_id, kind, item_id, sku, item_name,
                                        description, quantity, unit, unit_price, discount_pct, discount_amount,
                                        net_amount, tax_code_id, tax_code, tax_code_name, tax_kind, tax_rate,
                                        rate_source, tax_amount, gross_amount)
    SELECT gen_random_uuid()::text, p_tenant, v_id, l.line_no, l.id, l.kind, l.item_id, it.sku, it.name,
           l.description, l.quantity, l.unit, l.unit_price, l.discount_pct,
           GREATEST(round(l.quantity / l.factor * l.unit_price, 2) - l.amount, 0),
           l.net_amount, l.applied_tax_code_id, tc.code, tc.name, tc.kind,
           r.line_rate, r.line_rate_source, l.tax_amount, l.gross_amount
    FROM customer_invoice_lines l
    LEFT JOIN items it ON it.tenant_id = l.tenant_id AND it.id = l.item_id
    LEFT JOIN tax_codes tc ON tc.tenant_id = l.tenant_id AND tc.id = l.applied_tax_code_id
    CROSS JOIN LATERAL document_line_tax_rate(p_tenant, p_type, p_document, l.line_no, l.applied_tax_code_id, v_date) r
    WHERE l.tenant_id = p_tenant AND l.invoice_id = p_document AND NOT l.cancelled;
  ELSIF p_type = 'CUSTOMER_CREDIT_NOTE' THEN
    INSERT INTO document_snapshot_lines(id, tenant_id, snapshot_id, line_no, line_id, kind, item_id, sku, item_name,
                                        description, quantity, unit, unit_price, discount_pct, discount_amount,
                                        net_amount, tax_code_id, tax_code, tax_code_name, tax_kind, tax_rate,
                                        rate_source, tax_amount, gross_amount)
    SELECT gen_random_uuid()::text, p_tenant, v_id, n.line_no, n.id, c.kind, l.item_id, it.sku, it.name,
           n.description, n.quantity, CASE WHEN n.quantity IS NULL THEN NULL ELSE l.unit END,
           CASE WHEN n.quantity IS NULL THEN NULL ELSE l.unit_price END, NULL, NULL,
           n.net_amount, n.tax_code_id, tc.code, tc.name, tc.kind,
           r.line_rate, r.line_rate_source, n.tax_amount, n.gross_amount
    FROM customer_credit_note_lines n
    JOIN customer_credit_notes c ON c.tenant_id = n.tenant_id AND c.id = n.credit_note_id
    JOIN customer_invoice_lines l ON l.tenant_id = n.tenant_id AND l.id = n.invoice_line_id
    LEFT JOIN items it ON it.tenant_id = l.tenant_id AND it.id = l.item_id
    LEFT JOIN tax_codes tc ON tc.tenant_id = n.tenant_id AND tc.id = n.tax_code_id
    CROSS JOIN LATERAL document_line_tax_rate(p_tenant, p_type, p_document, n.line_no, n.tax_code_id, v_date) r
    WHERE n.tenant_id = p_tenant AND n.credit_note_id = p_document;
  ELSIF p_type = 'SUPPLIER_INVOICE' THEN
    INSERT INTO document_snapshot_lines(id, tenant_id, snapshot_id, line_no, line_id, kind, item_id, sku, item_name,
                                        description, quantity, unit, unit_price, discount_pct, discount_amount,
                                        net_amount, tax_code_id, tax_code, tax_code_name, tax_kind, tax_rate,
                                        rate_source, tax_amount, gross_amount)
    SELECT gen_random_uuid()::text, p_tenant, v_id, x.line_no, x.id, x.kind, x.item_id, x.sku, x.item_name,
           x.description, x.quantity, x.unit, x.unit_price, NULL, NULL, x.amount, x.tax_code_id, tc.code, tc.name,
           tc.kind, r.line_rate, r.line_rate_source, x.tax_amount, x.amount + x.tax_amount
    FROM (SELECT l.tenant_id, l.line_no, l.id, 'ITEM' AS kind, l.item_id, it.sku, it.name AS item_name,
                 it.name AS description, COALESCE(l.entered_quantity, l.quantity) AS quantity,
                 COALESCE(l.entered_unit, it.uom) AS unit, COALESCE(l.entered_unit_price, l.unit_price) AS unit_price,
                 l.amount, l.tax_code_id, l.tax_amount
          FROM supplier_invoice_lines l JOIN items it ON it.tenant_id = l.tenant_id AND it.id = l.item_id
          WHERE l.tenant_id = p_tenant AND l.invoice_id = p_document
          UNION ALL
          SELECT e.tenant_id, e.line_no, e.id, 'EXPENSE', NULL, NULL, NULL, e.description, NULL, NULL, NULL,
                 e.amount, e.tax_code_id, e.tax_amount
          FROM supplier_invoice_expense_lines e
          WHERE e.tenant_id = p_tenant AND e.invoice_id = p_document) x
    LEFT JOIN tax_codes tc ON tc.tenant_id = x.tenant_id AND tc.id = x.tax_code_id
    CROSS JOIN LATERAL document_line_tax_rate(p_tenant, p_type, p_document, x.line_no, x.tax_code_id, v_date) r;
  ELSIF p_type = 'POS_SALE' THEN
    INSERT INTO document_snapshot_lines(id, tenant_id, snapshot_id, line_no, line_id, kind, item_id, sku, item_name,
                                        description, quantity, unit, unit_price, discount_pct, discount_amount,
                                        net_amount, tax_code_id, tax_code, tax_code_name, tax_kind, tax_rate,
                                        rate_source, tax_amount, gross_amount)
    SELECT gen_random_uuid()::text, p_tenant, v_id, l.line_no, l.id, l.kind, l.item_id, it.sku, it.name,
           l.description, l.quantity, l.unit, l.unit_price, NULL, l.line_discount + l.sale_discount,
           l.net_amount, l.tax_code_id, tc.code, tc.name, tc.kind,
           r.line_rate, r.line_rate_source, l.tax_amount, l.gross_amount
    FROM pos_sale_lines l
    LEFT JOIN items it ON it.tenant_id = l.tenant_id AND it.id = l.item_id
    LEFT JOIN tax_codes tc ON tc.tenant_id = l.tenant_id AND tc.id = l.tax_code_id
    CROSS JOIN LATERAL document_line_tax_rate(p_tenant, p_type, p_document, l.line_no, l.tax_code_id, v_date) r
    WHERE l.tenant_id = p_tenant AND l.sale_id = p_document;
  ELSIF p_type = 'POS_RETURN' THEN
    INSERT INTO document_snapshot_lines(id, tenant_id, snapshot_id, line_no, line_id, kind, item_id, sku, item_name,
                                        description, quantity, unit, unit_price, discount_pct, discount_amount,
                                        net_amount, tax_code_id, tax_code, tax_code_name, tax_kind, tax_rate,
                                        rate_source, tax_amount, gross_amount)
    SELECT gen_random_uuid()::text, p_tenant, v_id, l.line_no, l.id, l.kind, l.item_id, it.sku, it.name,
           l.description, l.quantity, l.unit, COALESCE(sl.unit_price, round(l.amount / l.quantity, 2)), NULL, NULL,
           l.net_amount, l.tax_code_id, tc.code, tc.name, tc.kind,
           r.line_rate, r.line_rate_source, l.tax_amount, l.gross_amount
    FROM pos_return_lines l
    LEFT JOIN pos_sale_lines sl ON sl.tenant_id = l.tenant_id AND sl.id = l.sale_line_id
    LEFT JOIN items it ON it.tenant_id = l.tenant_id AND it.id = l.item_id
    LEFT JOIN tax_codes tc ON tc.tenant_id = l.tenant_id AND tc.id = l.tax_code_id
    CROSS JOIN LATERAL document_line_tax_rate(p_tenant, p_type, p_document, l.line_no, l.tax_code_id, v_date) r
    WHERE l.tenant_id = p_tenant AND l.return_id = p_document;
  END IF;
  RETURN v_id;
END $$;

-- ------------------------------------------------------------------ capture at commit (every posting path)
-- Deferred, so a document whose lines are written after its header is captured whole. The posting commands have
-- already captured it by then; the trigger then finds it and does nothing. Created before the backfill: CREATE TRIGGER
-- waits for open writers on each document table and then holds them off until this migration commits, so a document
-- an older instance commits during the upgrade is either already there for the backfill or captured by its trigger.
CREATE FUNCTION snapshot_posted_document() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM capture_document_snapshot(NEW.tenant_id, TG_ARGV[0], NEW.id, 'POSTED');
  RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER customer_invoices_snapshot AFTER INSERT OR UPDATE OF posted_at ON customer_invoices
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.posted_at IS NOT NULL)
  EXECUTE FUNCTION snapshot_posted_document('CUSTOMER_INVOICE');
CREATE CONSTRAINT TRIGGER customer_credit_notes_snapshot AFTER INSERT ON customer_credit_notes
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION snapshot_posted_document('CUSTOMER_CREDIT_NOTE');
CREATE CONSTRAINT TRIGGER customer_receipts_snapshot AFTER INSERT ON customer_receipts
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION snapshot_posted_document('CUSTOMER_RECEIPT');
CREATE CONSTRAINT TRIGGER supplier_invoices_snapshot AFTER INSERT ON supplier_invoices
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION snapshot_posted_document('SUPPLIER_INVOICE');
CREATE CONSTRAINT TRIGGER supplier_debit_notes_snapshot AFTER INSERT ON supplier_debit_notes
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION snapshot_posted_document('SUPPLIER_DEBIT_NOTE');
CREATE CONSTRAINT TRIGGER pos_sales_snapshot AFTER INSERT ON pos_sales
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION snapshot_posted_document('POS_SALE');
CREATE CONSTRAINT TRIGGER pos_returns_snapshot AFTER INSERT ON pos_returns
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION snapshot_posted_document('POS_RETURN');

-- ------------------------------------------------------------------ backfill
-- Every document posted before V100, once, flagged BACKFILL; one audit event per workspace with the counts. The capture
-- statements and the foreign-key checks are planned while the new tables are empty, when a scan of a whole workspace
-- looks as cheap as the unique lookup; those plans are kept, so each capture would read every earlier snapshot. The
-- tables are analysed as they grow, which re-plans them on the real sizes and keeps the backfill linear. The tax
-- register and receipts are analysed first, in case their statistics are stale. Measured: 40,000 documents with 60,000
-- lines in about 13 seconds (docs/deployment/OPERATIONS.md).
ANALYZE tax_lines, pos_sales;
DO $$
DECLARE
  d record;
  n bigint := 0;
BEGIN
  FOR d IN
    SELECT tenant_id, 'CUSTOMER_INVOICE' AS t, id FROM customer_invoices WHERE posted_at IS NOT NULL
    UNION ALL SELECT tenant_id, 'CUSTOMER_CREDIT_NOTE', id FROM customer_credit_notes
    UNION ALL SELECT tenant_id, 'CUSTOMER_RECEIPT', id FROM customer_receipts
    UNION ALL SELECT tenant_id, 'SUPPLIER_INVOICE', id FROM supplier_invoices
    UNION ALL SELECT tenant_id, 'SUPPLIER_DEBIT_NOTE', id FROM supplier_debit_notes
    UNION ALL SELECT tenant_id, 'POS_SALE', id FROM pos_sales
    UNION ALL SELECT tenant_id, 'POS_RETURN', id FROM pos_returns
  LOOP
    PERFORM capture_document_snapshot(d.tenant_id, d.t, d.id, 'BACKFILL');
    n := n + 1;
    IF n IN (200, 2000, 20000, 200000, 2000000) THEN
      ANALYZE document_snapshots;
      ANALYZE document_snapshot_lines;
    END IF;
  END LOOP;

  INSERT INTO audit_events(id, tenant_id, actor, action, reference, detail, entity_type)
  SELECT gen_random_uuid()::text, c.tenant_id, 'System', 'DOCUMENT_SNAPSHOTS_BACKFILLED', 'V100',
         'Snapshots of documents posted before V100, taken from the partner, item, tax-code and register details at'
         || ' the migration (tax rates as posted where the tax register recorded them, otherwise as of the migration): '
         || string_agg(c.n || ' ' || lower(replace(c.document_type, '_', ' ')), ', ' ORDER BY c.document_type),
         'DOCUMENT_SNAPSHOT'
  FROM (SELECT tenant_id, document_type, COUNT(*) AS n FROM document_snapshots
        WHERE snapshot_source = 'BACKFILL' GROUP BY tenant_id, document_type) c
  GROUP BY c.tenant_id;
END $$;
