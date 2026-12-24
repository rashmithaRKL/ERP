-- MB-28a (V121): companies (legal entities) inside a workspace, user memberships per company, and company-owned
-- business tables. Rebased from EP-2a (V72 on phase2-ep2, never applied to a supported environment) onto V79-V120 (after MB-1c row-level security).
--
-- No visible change for an existing workspace: every tenant gets one primary company whose id equals the tenant id,
-- every user a membership in it with today's role, and every company-owned row is backfilled to it. The web shows no
-- company picker until a workspace has a second company (plan section 4, simple mode).
--
-- Scope, not a security boundary: the workspace (tenant_id, row-level security from MB-1c) stays the isolation
-- boundary. A company is a permission scope inside it. Each company-owned table carries company_id (NOT NULL, composite
-- foreign key to companies). The API puts the session's company in the setting app.company_id (platform.CompanyContext,
-- Store.lock) and scopes its queries with in_company(alias.company_id); new rows take their company from their parent
-- document, else from that setting, else the primary company (company_fill). Master data (items, partners, units, BOMs,
-- routings, sites, warehouses, machines, chart of accounts, tax codes) and the features added after MB-28a other than
-- year-end close (POS, bank reconciliation, workforce, serials, imports of products) stay shared by the companies of a
-- workspace; MB-28b (branches, departments, cost centres) and MB-28c (site-correct stock) build on this layer.

-- Same lock policy as V98: give up after 30 seconds instead of queueing every request behind a long transaction.
SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ migration-only helpers (dropped at the end)
-- Row-level security forced on a table (MB-1c, V120) applies to its owner, the migration role, too: without a
-- workspace context app_current_tenant() refuses the backfill of every workspace's rows, and the validation of a new
-- foreign key (which reads the table as the owner). So FORCE is lifted from each table this migration changes, just
-- before its own statements, and restored at the end, in the same transaction (docs/security/RLS.md, "Adding a
-- table"). Tables this migration does not change keep FORCE throughout.
SELECT set_config('mb28a.lifted', '', true);
CREATE FUNCTION mb28a_lift_force(p_table regclass) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  IF (SELECT relforcerowsecurity FROM pg_class WHERE oid = p_table) THEN
    EXECUTE format('ALTER TABLE %s NO FORCE ROW LEVEL SECURITY', p_table);
    PERFORM set_config('mb28a.lifted', btrim(current_setting('mb28a.lifted') || ' ' || p_table::text), true);
  END IF;
END $$;

-- Runs "UPDATE <table> SET <assignment>" with the table's enabled triggers off (the history guards refuse any update
-- of posted rows), then restores each trigger to exactly its previous state (ENABLE, ENABLE ALWAYS or ENABLE REPLICA).
CREATE FUNCTION mb28a_quiet_update(p_table regclass, p_set text) RETURNS void LANGUAGE plpgsql AS $$
DECLARE
  v_names text[];
  v_states "char"[];
  i integer;
BEGIN
  SELECT array_agg(tgname::text ORDER BY tgname), array_agg(tgenabled ORDER BY tgname) INTO v_names, v_states
  FROM pg_trigger WHERE tgrelid = p_table AND NOT tgisinternal AND tgenabled <> 'D';
  FOR i IN 1 .. COALESCE(array_length(v_names, 1), 0) LOOP
    EXECUTE format('ALTER TABLE %s DISABLE TRIGGER %I', p_table, v_names[i]);
  END LOOP;
  EXECUTE format('UPDATE %s SET %s', p_table, p_set);
  FOR i IN 1 .. COALESCE(array_length(v_names, 1), 0) LOOP
    EXECUTE format('ALTER TABLE %s ENABLE %s TRIGGER %I', p_table,
                   CASE v_states[i] WHEN 'A' THEN 'ALWAYS' WHEN 'R' THEN 'REPLICA' ELSE '' END, v_names[i]);
  END LOOP;
END $$;

-- ------------------------------------------------------------------ companies
CREATE TABLE companies (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    code text NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{0,19}$'),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 160),
    legal_name text CHECK (legal_name IS NULL OR length(btrim(legal_name)) BETWEEN 1 AND 200),
    active boolean NOT NULL DEFAULT true,
    created_by text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, code),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id),
    -- The primary company (id = tenant id) holds the workspace's existing data and is never deactivated.
    CONSTRAINT companies_primary_active CHECK (id <> tenant_id OR active));

INSERT INTO companies(id, tenant_id, code, name)
SELECT id, id, 'MAIN', COALESCE(NULLIF(left(btrim(name), 160), ''), 'Main company') FROM tenants;

CREATE FUNCTION create_primary_company() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO companies(id, tenant_id, code, name)
  VALUES (NEW.id, NEW.id, 'MAIN', COALESCE(NULLIF(left(btrim(NEW.name), 160), ''), 'Main company'));
  RETURN NULL;
END $$;
-- Named to fire before the other tenant seed triggers (AFTER triggers of one event fire in name order), several of
-- which seed company-owned rows. Also fires with session_replication_role = replica (bulk loads and repairs that
-- bypass the other triggers still produce a workspace with its company).
CREATE TRIGGER a0_tenant_primary_company AFTER INSERT ON tenants FOR EACH ROW EXECUTE FUNCTION create_primary_company();
ALTER TABLE tenants ENABLE ALWAYS TRIGGER a0_tenant_primary_company;

CREATE FUNCTION protect_company() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Companies are never deleted; deactivate the company instead';
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id THEN
    RAISE EXCEPTION 'A company keeps its identity';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER company_guard BEFORE UPDATE OR DELETE ON companies FOR EACH ROW EXECUTE FUNCTION protect_company();

-- ------------------------------------------------------------------ the session company and company scope
-- The session's company (app.company_id, set by the API per connection and per command); NULL outside a session.
CREATE FUNCTION session_company() RETURNS text LANGUAGE sql STABLE PARALLEL SAFE AS
$$ SELECT NULLIF(current_setting('app.company_id', true), '') $$;

-- The company scope of every read of a company-owned table: true for rows of the session's company, and for every row
-- when no session company is set (system jobs, demo seeds and migrations act workspace-wide). Inlined by the planner.
CREATE FUNCTION in_company(company text) RETURNS boolean LANGUAGE sql STABLE PARALLEL SAFE AS
$$ SELECT COALESCE(NULLIF(current_setting('app.company_id', true), '') = company, true) $$;

-- BEFORE INSERT on company-owned tables. Arguments (optional): the parent table and the column naming the parent row.
-- A child row takes its parent's company; a root row the session company, else the workspace's primary company. A row
-- is refused when it names a company other than its parent's or (inside a session) other than the session company.
CREATE FUNCTION company_fill() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  session text := NULLIF(current_setting('app.company_id', true), '');
  parent_id text;
  parent_company text;
BEGIN
  IF TG_NARGS = 2 THEN
    parent_id := to_jsonb(NEW) ->> TG_ARGV[1];
    IF parent_id IS NOT NULL THEN
      EXECUTE format('SELECT company_id FROM %I WHERE tenant_id = $1 AND id = $2', TG_ARGV[0])
        INTO parent_company USING NEW.tenant_id, parent_id;
    END IF;
  END IF;
  IF NEW.company_id IS NULL THEN
    NEW.company_id := COALESCE(parent_company, session, NEW.tenant_id);
  END IF;
  IF parent_company IS NOT NULL AND NEW.company_id <> parent_company THEN
    RAISE EXCEPTION 'A record of one company cannot be added to a document of another company';
  END IF;
  IF session IS NOT NULL AND NEW.company_id <> session THEN
    RAISE EXCEPTION 'This record belongs to another company; switch to that company to change it';
  END IF;
  RETURN NEW;
END $$;

-- Not a lifecycle guard (TABLE_CLASSES.md "guarded"): only the company of a row is fixed, its other columns follow the
-- table's own rules.
CREATE FUNCTION keep_company_id() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.company_id IS DISTINCT FROM OLD.company_id THEN
    RAISE EXCEPTION 'A record keeps its company';
  END IF;
  RETURN NEW;
END $$;

-- Adds the company to an existing table whose "ADD COLUMN company_id text" just ran: backfills the primary company,
-- makes it NOT NULL with the composite foreign key, and attaches company_fill (with the parent, if any) and
-- keep_company_id. company_fill fires in replica mode too, so no row is ever stored without a company.
CREATE FUNCTION mb28a_company_owned(p_table text, p_parent text DEFAULT NULL, p_parent_column text DEFAULT NULL)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  PERFORM mb28a_lift_force(p_table::regclass);
  PERFORM mb28a_quiet_update(p_table::regclass, 'company_id = tenant_id');
  EXECUTE format('ALTER TABLE %I ALTER COLUMN company_id SET NOT NULL, ADD CONSTRAINT %I FOREIGN KEY (tenant_id, '
                 'company_id) REFERENCES companies(tenant_id, id)', p_table, p_table || '_company_fk');
  IF p_parent IS NULL THEN
    EXECUTE format('CREATE TRIGGER a0_company_fill BEFORE INSERT ON %I FOR EACH ROW EXECUTE FUNCTION company_fill()',
                   p_table);
  ELSE
    EXECUTE format('CREATE TRIGGER a0_company_fill BEFORE INSERT ON %I FOR EACH ROW EXECUTE FUNCTION '
                   'company_fill(%L, %L)', p_table, p_parent, p_parent_column);
  END IF;
  EXECUTE format('ALTER TABLE %I ENABLE ALWAYS TRIGGER a0_company_fill', p_table);
  EXECUTE format('CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON %I FOR EACH ROW EXECUTE FUNCTION '
                 'keep_company_id()', p_table);
END $$;

-- ------------------------------------------------------------------ users and memberships
SELECT mb28a_lift_force('users');
ALTER TABLE users ADD COLUMN default_company_id text;
SELECT mb28a_quiet_update('users', 'default_company_id = tenant_id');
ALTER TABLE users ALTER COLUMN default_company_id SET NOT NULL,
    ADD CONSTRAINT users_default_company_fk FOREIGN KEY (tenant_id, default_company_id) REFERENCES companies(tenant_id, id);

-- A user's home company: the session company of the administrator who creates the account, else the primary company.
CREATE FUNCTION user_default_company() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.default_company_id IS NULL THEN
    NEW.default_company_id := COALESCE(
        (SELECT c.id FROM companies c WHERE c.id = NULLIF(current_setting('app.company_id', true), '')
                                        AND c.tenant_id = NEW.tenant_id),
        NEW.tenant_id);
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER a0_user_default_company BEFORE INSERT ON users FOR EACH ROW EXECUTE FUNCTION user_default_company();
ALTER TABLE users ENABLE ALWAYS TRIGGER a0_user_default_company;

-- User x company with the role the user holds in that company (MB-7 attaches permission sets here). The membership in
-- the user's home company always carries users.role (kept in step by triggers), so a user with one membership behaves
-- exactly as before.
CREATE TABLE company_memberships (
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    user_id text NOT NULL,
    role text NOT NULL,
    created_by text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (company_id, user_id),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, user_id) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id));
CREATE INDEX company_memberships_user ON company_memberships(tenant_id, user_id);
CREATE INDEX company_memberships_company ON company_memberships(tenant_id, company_id);

-- A membership role is a user role: copy the current users_role_check (V84 and later extend it) so the two lists match.
-- A migration that adds a role extends both constraints.
DO $$
DECLARE v_def text;
BEGIN
  SELECT pg_get_constraintdef(c.oid) INTO v_def FROM pg_constraint c
  WHERE c.conrelid = 'users'::regclass AND c.conname = 'users_role_check';
  IF v_def IS NULL OR position('CHECK' IN v_def) <> 1 THEN
    RAISE EXCEPTION 'V121: unexpected users_role_check definition: %', v_def;
  END IF;
  EXECUTE 'ALTER TABLE company_memberships ADD CONSTRAINT company_memberships_role_check ' || v_def;
END $$;

INSERT INTO company_memberships(tenant_id, company_id, user_id, role, created_at, updated_at)
SELECT tenant_id, default_company_id, id, role, now(), now() FROM users;

CREATE FUNCTION sync_home_membership() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'INSERT' OR NEW.role IS DISTINCT FROM OLD.role
     OR NEW.default_company_id IS DISTINCT FROM OLD.default_company_id THEN
    INSERT INTO company_memberships(tenant_id, company_id, user_id, role)
    VALUES (NEW.tenant_id, NEW.default_company_id, NEW.id, NEW.role)
    ON CONFLICT (company_id, user_id) DO UPDATE SET role = EXCLUDED.role, updated_at = now();
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER users_home_membership AFTER INSERT OR UPDATE OF role, default_company_id ON users
    FOR EACH ROW EXECUTE FUNCTION sync_home_membership();
ALTER TABLE users ENABLE ALWAYS TRIGGER users_home_membership;

CREATE FUNCTION protect_company_membership() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE home text; home_role text;
BEGIN
  SELECT default_company_id, role INTO home, home_role FROM users WHERE tenant_id = OLD.tenant_id AND id = OLD.user_id;
  IF TG_OP = 'DELETE' THEN
    IF OLD.company_id = home THEN
      RAISE EXCEPTION 'A user keeps the membership of their home company; deactivate the user instead';
    END IF;
    RETURN OLD;
  END IF;
  IF NEW.company_id <> OLD.company_id OR NEW.user_id <> OLD.user_id OR NEW.tenant_id <> OLD.tenant_id THEN
    RAISE EXCEPTION 'A membership keeps its company and user';
  END IF;
  IF NEW.company_id = home AND NEW.role <> home_role THEN
    RAISE EXCEPTION 'Change the role of the home company under Administration, Users';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER company_membership_guard BEFORE UPDATE OR DELETE ON company_memberships
    FOR EACH ROW EXECUTE FUNCTION protect_company_membership();

-- ------------------------------------------------------------------ company-owned tables
-- MB-28a's tables, plus the V79 year-end close (fiscal years follow the per-company periods).
ALTER TABLE journal_entries ADD COLUMN company_id text;
SELECT mb28a_company_owned('journal_entries');
ALTER TABLE journal_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('journal_lines', 'journal_entries', 'entry_id');
ALTER TABLE manual_journals ADD COLUMN company_id text;
SELECT mb28a_company_owned('manual_journals');
ALTER TABLE manual_journal_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('manual_journal_lines', 'manual_journals', 'journal_id');
ALTER TABLE financial_periods ADD COLUMN company_id text;
SELECT mb28a_company_owned('financial_periods');
ALTER TABLE period_close_signoffs ADD COLUMN company_id text;
SELECT mb28a_company_owned('period_close_signoffs');
ALTER TABLE period_closings ADD COLUMN company_id text;
SELECT mb28a_company_owned('period_closings');
ALTER TABLE period_close_overrides ADD COLUMN company_id text;
SELECT mb28a_company_owned('period_close_overrides');
ALTER TABLE fiscal_years ADD COLUMN company_id text;
SELECT mb28a_company_owned('fiscal_years');
ALTER TABLE fiscal_year_closings ADD COLUMN company_id text;
SELECT mb28a_company_owned('fiscal_year_closings', 'fiscal_years', 'fiscal_year_id');
ALTER TABLE fiscal_year_closing_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('fiscal_year_closing_lines', 'fiscal_year_closings', 'closing_id');
ALTER TABLE customer_invoices ADD COLUMN company_id text;
SELECT mb28a_company_owned('customer_invoices');
ALTER TABLE customer_invoice_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('customer_invoice_lines', 'customer_invoices', 'invoice_id');
ALTER TABLE customer_credit_notes ADD COLUMN company_id text;
SELECT mb28a_company_owned('customer_credit_notes');
ALTER TABLE customer_credit_note_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('customer_credit_note_lines', 'customer_credit_notes', 'credit_note_id');
ALTER TABLE customer_receipts ADD COLUMN company_id text;
SELECT mb28a_company_owned('customer_receipts');
ALTER TABLE customer_receipt_allocations ADD COLUMN company_id text;
SELECT mb28a_company_owned('customer_receipt_allocations', 'customer_receipts', 'receipt_id');
ALTER TABLE customer_refunds ADD COLUMN company_id text;
SELECT mb28a_company_owned('customer_refunds');
ALTER TABLE customer_write_offs ADD COLUMN company_id text;
SELECT mb28a_company_owned('customer_write_offs');
ALTER TABLE supplier_invoices ADD COLUMN company_id text;
SELECT mb28a_company_owned('supplier_invoices');
ALTER TABLE supplier_invoice_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('supplier_invoice_lines', 'supplier_invoices', 'invoice_id');
ALTER TABLE supplier_invoice_expense_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('supplier_invoice_expense_lines', 'supplier_invoices', 'invoice_id');
ALTER TABLE supplier_debit_notes ADD COLUMN company_id text;
SELECT mb28a_company_owned('supplier_debit_notes');
ALTER TABLE payment_runs ADD COLUMN company_id text;
SELECT mb28a_company_owned('payment_runs');
ALTER TABLE supplier_payments ADD COLUMN company_id text;
SELECT mb28a_company_owned('supplier_payments');
ALTER TABLE supplier_payment_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('supplier_payment_lines', 'supplier_payments', 'payment_id');
ALTER TABLE payable_allocations ADD COLUMN company_id text;
SELECT mb28a_company_owned('payable_allocations');
ALTER TABLE supplier_refunds ADD COLUMN company_id text;
SELECT mb28a_company_owned('supplier_refunds');
ALTER TABLE supplier_write_offs ADD COLUMN company_id text;
SELECT mb28a_company_owned('supplier_write_offs');
ALTER TABLE sales_orders ADD COLUMN company_id text;
SELECT mb28a_company_owned('sales_orders');
ALTER TABLE sales_order_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('sales_order_lines', 'sales_orders', 'sales_order_id');
ALTER TABLE deliveries ADD COLUMN company_id text;
SELECT mb28a_company_owned('deliveries', 'lots', 'lot_id');
ALTER TABLE customer_returns ADD COLUMN company_id text;
SELECT mb28a_company_owned('customer_returns', 'deliveries', 'delivery_id');
ALTER TABLE sales_credit_overrides ADD COLUMN company_id text;
SELECT mb28a_company_owned('sales_credit_overrides', 'sales_orders', 'sales_order_id');
ALTER TABLE purchase_orders ADD COLUMN company_id text;
SELECT mb28a_company_owned('purchase_orders');
ALTER TABLE purchase_order_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('purchase_order_lines', 'purchase_orders', 'purchase_order_id');
ALTER TABLE receipts ADD COLUMN company_id text;
SELECT mb28a_company_owned('receipts', 'purchase_orders', 'purchase_order_id');
ALTER TABLE supplier_returns ADD COLUMN company_id text;
SELECT mb28a_company_owned('supplier_returns', 'receipts', 'receipt_id');
ALTER TABLE lots ADD COLUMN company_id text;
SELECT mb28a_company_owned('lots');
ALTER TABLE stock_balances ADD COLUMN company_id text;
SELECT mb28a_company_owned('stock_balances', 'lots', 'lot_id');
ALTER TABLE stock_ledger ADD COLUMN company_id text;
SELECT mb28a_company_owned('stock_ledger', 'lots', 'lot_id');
ALTER TABLE reservations ADD COLUMN company_id text;
SELECT mb28a_company_owned('reservations', 'manufacturing_orders', 'order_id');
ALTER TABLE stock_adjustments ADD COLUMN company_id text;
SELECT mb28a_company_owned('stock_adjustments');
ALTER TABLE stock_adjustment_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('stock_adjustment_lines', 'stock_adjustments', 'adjustment_id');
ALTER TABLE stock_transfers ADD COLUMN company_id text;
SELECT mb28a_company_owned('stock_transfers');
ALTER TABLE stock_transfer_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('stock_transfer_lines', 'stock_transfers', 'transfer_id');
ALTER TABLE stock_counts ADD COLUMN company_id text;
SELECT mb28a_company_owned('stock_counts');
ALTER TABLE stock_count_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('stock_count_lines', 'stock_counts', 'count_id');
ALTER TABLE manufacturing_orders ADD COLUMN company_id text;
SELECT mb28a_company_owned('manufacturing_orders');
ALTER TABLE order_materials ADD COLUMN company_id text;
SELECT mb28a_company_owned('order_materials', 'manufacturing_orders', 'order_id');
ALTER TABLE production_actuals ADD COLUMN company_id text;
SELECT mb28a_company_owned('production_actuals', 'manufacturing_orders', 'order_id');
ALTER TABLE mo_operations ADD COLUMN company_id text;
SELECT mb28a_company_owned('mo_operations', 'manufacturing_orders', 'order_id');
ALTER TABLE mo_operation_time_logs ADD COLUMN company_id text;
SELECT mb28a_company_owned('mo_operation_time_logs', 'manufacturing_orders', 'order_id');
ALTER TABLE mo_operation_reports ADD COLUMN company_id text;
SELECT mb28a_company_owned('mo_operation_reports', 'manufacturing_orders', 'order_id');
ALTER TABLE inspections ADD COLUMN company_id text;
SELECT mb28a_company_owned('inspections', 'lots', 'lot_id');
ALTER TABLE inspection_measurements ADD COLUMN company_id text;
SELECT mb28a_company_owned('inspection_measurements', 'inspections', 'inspection_id');
ALTER TABLE inspection_readings ADD COLUMN company_id text;
SELECT mb28a_company_owned('inspection_readings', 'inspection_measurements', 'measurement_id');
ALTER TABLE ncrs ADD COLUMN company_id text;
SELECT mb28a_company_owned('ncrs');
ALTER TABLE ncr_dispositions ADD COLUMN company_id text;
SELECT mb28a_company_owned('ncr_dispositions', 'ncrs', 'ncr_id');
ALTER TABLE rework_orders ADD COLUMN company_id text;
SELECT mb28a_company_owned('rework_orders', 'ncrs', 'ncr_id');
ALTER TABLE rework_materials ADD COLUMN company_id text;
SELECT mb28a_company_owned('rework_materials', 'rework_orders', 'rework_order_id');
ALTER TABLE rework_lot_links ADD COLUMN company_id text;
SELECT mb28a_company_owned('rework_lot_links', 'rework_orders', 'rework_order_id');
ALTER TABLE capas ADD COLUMN company_id text;
SELECT mb28a_company_owned('capas');
ALTER TABLE capa_ncrs ADD COLUMN company_id text;
SELECT mb28a_company_owned('capa_ncrs', 'capas', 'capa_id');
ALTER TABLE capa_actions ADD COLUMN company_id text;
SELECT mb28a_company_owned('capa_actions', 'capas', 'capa_id');
ALTER TABLE recalls ADD COLUMN company_id text;
SELECT mb28a_company_owned('recalls');
ALTER TABLE recall_suspects ADD COLUMN company_id text;
SELECT mb28a_company_owned('recall_suspects', 'recalls', 'recall_id');
ALTER TABLE recall_lots ADD COLUMN company_id text;
SELECT mb28a_company_owned('recall_lots', 'recalls', 'recall_id');
ALTER TABLE recall_shipments ADD COLUMN company_id text;
SELECT mb28a_company_owned('recall_shipments', 'recalls', 'recall_id');
ALTER TABLE recall_customers ADD COLUMN company_id text;
SELECT mb28a_company_owned('recall_customers', 'recalls', 'recall_id');
ALTER TABLE recall_holds ADD COLUMN company_id text;
SELECT mb28a_company_owned('recall_holds', 'recalls', 'recall_id');
ALTER TABLE approval_policies ADD COLUMN company_id text;
SELECT mb28a_company_owned('approval_policies');
ALTER TABLE tax_settings ADD COLUMN company_id text;
SELECT mb28a_company_owned('tax_settings');
ALTER TABLE tax_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('tax_lines');
ALTER TABLE tax_regime_applications ADD COLUMN company_id text;
SELECT mb28a_company_owned('tax_regime_applications');
ALTER TABLE tax_schedule_exports ADD COLUMN company_id text;
SELECT mb28a_company_owned('tax_schedule_exports');
ALTER TABLE wht_certificates ADD COLUMN company_id text;
SELECT mb28a_company_owned('wht_certificates', 'supplier_payments', 'payment_id');
ALTER TABLE dunning_runs ADD COLUMN company_id text;
SELECT mb28a_company_owned('dunning_runs');
ALTER TABLE dunning_letters ADD COLUMN company_id text;
SELECT mb28a_company_owned('dunning_letters', 'dunning_runs', 'run_id');
ALTER TABLE dunning_letter_lines ADD COLUMN company_id text;
SELECT mb28a_company_owned('dunning_letter_lines', 'dunning_letters', 'letter_id');
ALTER TABLE dunning_blocks ADD COLUMN company_id text;
SELECT mb28a_company_owned('dunning_blocks');
ALTER TABLE dunning_disputes ADD COLUMN company_id text;
SELECT mb28a_company_owned('dunning_disputes', 'customer_invoices', 'invoice_id');
ALTER TABLE dunning_holds ADD COLUMN company_id text;
SELECT mb28a_company_owned('dunning_holds');
ALTER TABLE sales_credit_settings ADD COLUMN company_id text;
SELECT mb28a_company_owned('sales_credit_settings');
ALTER TABLE import_batches ADD COLUMN company_id text;
SELECT mb28a_company_owned('import_batches');
ALTER TABLE audit_events ADD COLUMN company_id text;
SELECT mb28a_company_owned('audit_events');


-- ------------------------------------------------------------------ per-company keys
-- Periods, approval policies and tax settings (registration, regime, defaults) are per company.
ALTER TABLE period_closings DROP CONSTRAINT period_closings_tenant_id_period_end_fkey;
ALTER TABLE financial_periods DROP CONSTRAINT financial_periods_pkey,
    ADD PRIMARY KEY (tenant_id, company_id, end_date);
ALTER TABLE period_closings ADD CONSTRAINT period_closings_period_fkey
    FOREIGN KEY (tenant_id, company_id, period_end) REFERENCES financial_periods(tenant_id, company_id, end_date);
ALTER TABLE approval_policies DROP CONSTRAINT approval_policies_pkey,
    ADD PRIMARY KEY (tenant_id, company_id, document_type);
ALTER TABLE tax_settings DROP CONSTRAINT tax_settings_pkey,
    ADD PRIMARY KEY (tenant_id, company_id);
ALTER TABLE period_close_signoffs DROP CONSTRAINT period_close_signoffs_tenant_id_period_end_task_id_key,
    ADD CONSTRAINT period_close_signoffs_period_task_key UNIQUE (tenant_id, company_id, period_end, task_id);
DROP INDEX period_close_overrides_open;
CREATE UNIQUE INDEX period_close_overrides_open ON period_close_overrides(tenant_id, company_id, period_end)
    WHERE status IN ('REQUESTED', 'APPROVED');
DROP INDEX dunning_holds_one_active;
CREATE UNIQUE INDEX dunning_holds_one_active ON dunning_holds(tenant_id, company_id, customer_id) WHERE lifted_at IS NULL;
-- The credit policy (Administration, Approval policies) and the import history (an opening stock import posts into the
-- session company; re-importing a file is recognised per company) are per company too.
ALTER TABLE sales_credit_settings DROP CONSTRAINT sales_credit_settings_pkey,
    ADD PRIMARY KEY (tenant_id, company_id);
ALTER TABLE import_batches DROP CONSTRAINT import_batches_tenant_id_kind_content_hash_key,
    ADD CONSTRAINT import_batches_company_kind_content_key UNIQUE (tenant_id, company_id, kind, content_hash);
-- Fiscal years are per company (the calendar, fiscal_year_settings, stays one per workspace).
ALTER TABLE fiscal_years DROP CONSTRAINT fiscal_years_tenant_id_start_date_key,
    DROP CONSTRAINT fiscal_years_tenant_id_end_date_key,
    ADD CONSTRAINT fiscal_years_company_start_key UNIQUE (tenant_id, company_id, start_date),
    ADD CONSTRAINT fiscal_years_company_end_key UNIQUE (tenant_id, company_id, end_date);
DROP INDEX fiscal_years_tenant_status;
CREATE INDEX fiscal_years_tenant_status ON fiscal_years(tenant_id, company_id, status, start_date);

-- ------------------------------------------------------------------ company-aware database rules
-- Closed periods and closed fiscal years guard the postings of their own company only (V79 rules otherwise unchanged).
CREATE OR REPLACE FUNCTION journal_entry_open_period() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_year text;
BEGIN
  SELECT label INTO v_year FROM fiscal_years y
  WHERE y.tenant_id = NEW.tenant_id AND y.company_id = NEW.company_id AND y.status = 'CLOSED'
    AND y.start_date <= NEW.posting_date AND y.end_date >= NEW.posting_date
  LIMIT 1;
  IF FOUND THEN
    RAISE EXCEPTION 'The fiscal year % is closed; no posting can be dated %', v_year, NEW.posting_date;
  END IF;
  IF NEW.source = 'CLOSING' OR (NEW.source = 'REVERSAL' AND EXISTS (
      SELECT 1 FROM journal_entries r
      WHERE r.tenant_id = NEW.tenant_id AND r.id = NEW.reverses_entry_id AND r.source = 'CLOSING')) THEN
    IF NOT EXISTS (SELECT 1 FROM fiscal_years y WHERE y.tenant_id = NEW.tenant_id AND y.company_id = NEW.company_id
                                                  AND y.end_date = NEW.posting_date) THEN
      RAISE EXCEPTION 'A year-end closing entry is dated on the last day of a fiscal year';
    END IF;
    RETURN NEW;
  END IF;
  IF EXISTS (SELECT 1 FROM financial_periods p
             WHERE p.tenant_id = NEW.tenant_id AND p.company_id = NEW.company_id
               AND p.closed AND p.end_date >= NEW.posting_date) THEN
    RAISE EXCEPTION 'The financial period covering % is closed', NEW.posting_date;
  END IF;
  RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION financial_period_outside_closed_year() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_start date;
  v_year text;
BEGIN
  IF OLD.closed AND NOT NEW.closed THEN
    SELECT MAX(end_date) + 1 INTO v_start FROM financial_periods
    WHERE tenant_id = NEW.tenant_id AND company_id = NEW.company_id AND end_date < NEW.end_date;
    SELECT label INTO v_year FROM fiscal_years y
    WHERE y.tenant_id = NEW.tenant_id AND y.company_id = NEW.company_id AND y.status = 'CLOSED'
      AND y.start_date <= NEW.end_date AND (v_start IS NULL OR y.end_date >= v_start)
    ORDER BY y.start_date DESC LIMIT 1;
    IF FOUND THEN
      RAISE EXCEPTION 'The period ending % lies in the closed fiscal year %; reopen the fiscal year first', NEW.end_date, v_year;
    END IF;
  END IF;
  RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION protect_period_close_signoff() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Close checklist sign-offs are never deleted; untick the task instead';
  END IF;
  IF TG_OP = 'UPDATE' AND (NEW.id, NEW.tenant_id, NEW.period_end, NEW.task_id)
                          IS DISTINCT FROM (OLD.id, OLD.tenant_id, OLD.period_end, OLD.task_id) THEN
    RAISE EXCEPTION 'A sign-off keeps its period and task';
  END IF;
  IF EXISTS (SELECT 1 FROM financial_periods p
             WHERE p.tenant_id = NEW.tenant_id AND p.company_id = NEW.company_id
               AND p.closed AND p.end_date >= NEW.period_end) THEN
    RAISE EXCEPTION 'The period ending % is closed; its close checklist can no longer change', NEW.period_end;
  END IF;
  RETURN NEW;
END $$;

-- Credit exposure and dunning holds of the session company (every company outside a session).
CREATE OR REPLACE FUNCTION customer_open_balance(p_tenant text, p_customer text) RETURNS numeric LANGUAGE sql STABLE AS $$
  SELECT COALESCE((SELECT SUM(d.revenue_amount) FROM deliveries d
                   JOIN sales_orders so ON so.tenant_id = d.tenant_id AND so.id = d.sales_order_id
                   WHERE d.tenant_id = p_tenant AND in_company(d.company_id) AND so.customer_id = p_customer), 0)
       - COALESCE((SELECT SUM(r.credit_amount) FROM customer_returns r
                   JOIN sales_orders so ON so.tenant_id = r.tenant_id AND so.id = r.sales_order_id
                   WHERE r.tenant_id = p_tenant AND in_company(r.company_id) AND so.customer_id = p_customer), 0)
       + COALESCE((SELECT SUM(i.gross_amount - i.delivered_net) FROM customer_invoices i
                   WHERE i.tenant_id = p_tenant AND in_company(i.company_id) AND i.customer_id = p_customer
                     AND i.posted_at IS NOT NULL), 0)
       - COALESCE((SELECT SUM(c.ar_amount) FROM customer_credit_notes c
                   WHERE c.tenant_id = p_tenant AND in_company(c.company_id) AND c.customer_id = p_customer), 0)
       - COALESCE((SELECT SUM(r.amount) FROM customer_receipts r
                   WHERE r.tenant_id = p_tenant AND in_company(r.company_id) AND r.customer_id = p_customer
                     AND r.status = 'POSTED'), 0)
       + COALESCE((SELECT SUM(f.amount) FROM customer_refunds f
                   WHERE f.tenant_id = p_tenant AND in_company(f.company_id) AND f.customer_id = p_customer
                     AND f.status = 'POSTED'), 0)
       - COALESCE((SELECT SUM(w.amount) FROM customer_write_offs w
                   WHERE w.tenant_id = p_tenant AND in_company(w.company_id) AND w.customer_id = p_customer
                     AND w.status = 'POSTED'), 0)
$$;

CREATE OR REPLACE FUNCTION customer_dunning_hold(p_tenant text, p_customer text) RETURNS boolean LANGUAGE sql STABLE AS $$
  SELECT EXISTS (SELECT 1 FROM dunning_holds
                 WHERE tenant_id = p_tenant AND in_company(company_id) AND customer_id = p_customer
                   AND lifted_at IS NULL)
$$;

-- ------------------------------------------------------------------ row-level security (MB-1c, docs/security/RLS.md)
-- companies and company_memberships are tenant-owned like every other workspace table: the section 5 policy on
-- tenant_id, after their backfill. A company is a permission scope inside the workspace, not an RLS boundary. The new
-- workspace trigger (a0_tenant_primary_company) and the users triggers write them in the workspace's own context.
ALTER TABLE companies ENABLE ROW LEVEL SECURITY;
ALTER TABLE companies FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON companies
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
ALTER TABLE company_memberships ENABLE ROW LEVEL SECURITY;
ALTER TABLE company_memberships FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON company_memberships
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ clean-up
DO $$
DECLARE v_table text;
BEGIN
  FOREACH v_table IN ARRAY COALESCE(string_to_array(NULLIF(current_setting('mb28a.lifted'), ''), ' '), '{}') LOOP
    EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', v_table);
  END LOOP;
END $$;
DROP FUNCTION mb28a_company_owned(text, text, text);
DROP FUNCTION mb28a_quiet_update(regclass, text);
DROP FUNCTION mb28a_lift_force(regclass);
