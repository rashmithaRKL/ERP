-- V132 (Phase C12, MB-28b and MB-28c): branches, site-correct stock and wholesale.
--
-- A branch is a shop or outlet of a company at one of the workspace's sites (factories): its address, opening hours,
-- receipt prefix, the warehouse its stock is in, the central bakery that supplies it, and its own registers (those at
-- the site's warehouses) and price overrides. Departments and cost centres are optional; journal lines can carry a
-- branch, department and cost centre. Every site gets one branch: an existing workspace gets one per site (its first
-- site the default), so a single-shop workspace changes nowhere visible, and a site added later gets its branch from a
-- trigger. Branches are company-owned (MB-28a); sites, warehouses and the price book stay workspace-level, and row-level
-- security stays on tenant_id.
--
-- Branch orders are a shop's request to its central bakery for a day's quantities (they feed the central's bake plan).
-- Branch transfers move stock from one branch to another at cost: dispatched (stock out of the sender into the
-- receiver's in-transit warehouse), then received (into the receiver's stock) with any short or damaged quantity
-- written off at cost with its reason (Dr TRANSFER_LOSS / Cr the inventory account). No profit is made between
-- branches of one company; a transfer between companies is refused for now.
--
-- Wholesale customers are ordinary customers with a price list (per product, with quantity breaks), a supplying branch
-- and standing daily orders; their orders are sales orders (credit limit always enforced, a manager can override with a
-- reason), delivered from the branch's stock with a delivery note and invoiced through receivables.

SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ chart: one new posting code
-- Its own seed function and tenant trigger (the V48/V118/V128 pattern). Existing workspaces are seeded with FORCE lifted
-- for this statement (MB-1c: a migration has no workspace context). AFTER INSERT triggers fire in name order: the
-- trigger's name sorts after tenant_chart_of_accounts, so a new workspace's EXPENSES header exists to be its parent.
CREATE FUNCTION seed_transfer_loss_accounts(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO gl_accounts(id, tenant_id, code, name, type, contra, postable, system, description)
  VALUES (gen_random_uuid()::text, p_tenant, 'TRANSFER_LOSS', 'Branch transfer losses', 'EXPENSE', false, true, true,
          'Stock short or damaged on a branch transfer, written off at its lot cost (V132)')
  ON CONFLICT (tenant_id, code) DO NOTHING;
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'TRANSFER_LOSS' AND g.parent_id IS NULL AND g.type = 'EXPENSE'
    AND p.tenant_id = p_tenant AND p.code = 'EXPENSES' AND NOT p.postable AND p.type = 'EXPENSE';
END $$;

CREATE FUNCTION seed_tenant_transfer_loss_accounts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_transfer_loss_accounts(NEW.id);
  RETURN NULL;
END $$;
CREATE TRIGGER tenant_transfer_loss_accounts AFTER INSERT ON tenants
  FOR EACH ROW EXECUTE FUNCTION seed_tenant_transfer_loss_accounts();

ALTER TABLE gl_accounts NO FORCE ROW LEVEL SECURITY;
SELECT seed_transfer_loss_accounts(id) FROM tenants;
ALTER TABLE gl_accounts FORCE ROW LEVEL SECURITY;

-- ------------------------------------------------------------------ branches
CREATE TABLE branches (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    site_id text NOT NULL,
    code text NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9-]{0,15}$'),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 120),
    -- SHOP sells; CENTRAL also bakes for the branches it supplies; SITE is a site that is not a shop (a plant, a store).
    kind text NOT NULL DEFAULT 'SITE' CHECK (kind IN ('SHOP', 'CENTRAL', 'SITE')),
    address text CHECK (address IS NULL OR length(address) <= 400),
    phone text CHECK (phone IS NULL OR length(phone) <= 40),
    -- {"mon": {"open": "07:00", "close": "21:00"}, ...}; a missing day is closed, an empty object is not set.
    opening_hours jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(opening_hours) = 'object'),
    -- The receipt prefix the branch's registers start with (registers keep their own unique prefix).
    receipt_prefix text CHECK (receipt_prefix IS NULL OR receipt_prefix ~ '^[A-Z0-9]{1,6}$'),
    -- Where the branch's stock is (null: its first till's warehouse, else the site's first finished goods warehouse).
    stock_warehouse_id text,
    -- Where stock dispatched to this branch waits until it is received (created with the first transfer).
    transit_warehouse_id text,
    -- The central bakery that supplies the branch (its daily branch orders go there).
    supplied_by text,
    is_default boolean NOT NULL DEFAULT false,
    active boolean NOT NULL DEFAULT true,
    created_by text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, site_id),
    UNIQUE (tenant_id, code),
    CHECK (supplied_by IS NULL OR supplied_by <> id),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, site_id) REFERENCES factories(tenant_id, id),
    FOREIGN KEY (tenant_id, stock_warehouse_id) REFERENCES warehouses(tenant_id, id),
    FOREIGN KEY (tenant_id, transit_warehouse_id) REFERENCES warehouses(tenant_id, id),
    FOREIGN KEY (tenant_id, supplied_by) REFERENCES branches(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
CREATE UNIQUE INDEX branches_one_default ON branches (tenant_id) WHERE is_default;
CREATE UNIQUE INDEX branches_receipt_prefix ON branches (tenant_id, receipt_prefix) WHERE receipt_prefix IS NOT NULL;
CREATE TRIGGER a0_company_fill BEFORE INSERT ON branches FOR EACH ROW EXECUTE FUNCTION company_fill();
ALTER TABLE branches ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON branches FOR EACH ROW EXECUTE FUNCTION keep_company_id();

-- One branch per existing site (its own id: a site is workspace-level, a branch belongs to a company), the first site
-- by id the default (SiteDirectory.primarySiteId); a site with an
-- active till is a SHOP whose stock is that till's warehouse. Read past FORCE (no workspace context in a migration).
ALTER TABLE factories NO FORCE ROW LEVEL SECURITY;
ALTER TABLE warehouses NO FORCE ROW LEVEL SECURITY;
ALTER TABLE pos_registers NO FORCE ROW LEVEL SECURITY;
INSERT INTO branches(id, tenant_id, company_id, site_id, code, name, kind, address, stock_warehouse_id, is_default)
SELECT gen_random_uuid()::text, f.tenant_id, f.tenant_id, f.id,
       CASE WHEN f.n = 1 THEN 'MAIN' ELSE 'B' || lpad(f.n::text, 2, '0') END,
       left(COALESCE(NULLIF(btrim(f.name), ''), 'Site ' || f.n), 120),
       CASE WHEN f.till IS NOT NULL THEN 'SHOP' ELSE 'SITE' END,
       NULLIF(left(btrim(COALESCE(f.location, '')), 400), ''),
       f.till,
       f.n = 1
FROM (
  SELECT x.id, x.tenant_id, x.name, x.location,
         row_number() OVER (PARTITION BY x.tenant_id ORDER BY x.id) AS n,
         (SELECT r.warehouse_id FROM pos_registers r JOIN warehouses w ON w.tenant_id = r.tenant_id AND w.id = r.warehouse_id
          WHERE r.tenant_id = x.tenant_id AND w.factory_id = x.id AND r.active ORDER BY r.code, r.id LIMIT 1) AS till
  FROM factories x
) f;
ALTER TABLE factories FORCE ROW LEVEL SECURITY;
ALTER TABLE warehouses FORCE ROW LEVEL SECURITY;
ALTER TABLE pos_registers FORCE ROW LEVEL SECURITY;

ALTER TABLE branches ENABLE ROW LEVEL SECURITY;
ALTER TABLE branches FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON branches
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- A site added later gets its branch (the default when it is the workspace's first). BranchService names it; a site
-- created any other way keeps the generated code until an administrator edits it.
CREATE FUNCTION site_branch() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_n integer;
  v_code text;
  v_first boolean;
BEGIN
  SELECT count(*) + 1, count(*) = 0 INTO v_n, v_first FROM branches WHERE tenant_id = NEW.tenant_id;
  v_code := CASE WHEN v_first THEN 'MAIN' ELSE 'B' || lpad(v_n::text, 2, '0') END;
  WHILE EXISTS (SELECT 1 FROM branches WHERE tenant_id = NEW.tenant_id AND code = v_code) LOOP
    v_n := v_n + 1;
    v_code := 'B' || lpad(v_n::text, 2, '0');
  END LOOP;
  INSERT INTO branches(id, tenant_id, site_id, code, name, address, is_default)
  VALUES (gen_random_uuid()::text, NEW.tenant_id, NEW.id, v_code, left(COALESCE(NULLIF(btrim(NEW.name), ''), 'Site ' || v_n), 120),
          NULLIF(left(btrim(COALESCE(NEW.location, '')), 400), ''), v_first)
  ON CONFLICT DO NOTHING;
  RETURN NULL;
END $$;
CREATE TRIGGER site_branch AFTER INSERT ON factories FOR EACH ROW EXECUTE FUNCTION site_branch();

-- The branch of a warehouse (through its site), for the till's price lookups; null when the site has none. A site has
-- exactly one branch, so no company filter is needed (the price book is workspace-level).
CREATE FUNCTION branch_of_warehouse(p_tenant text, p_warehouse text) RETURNS text LANGUAGE sql STABLE AS $$
  SELECT b.id FROM warehouses w JOIN branches b ON b.tenant_id = w.tenant_id AND b.site_id = w.factory_id
  WHERE w.tenant_id = p_tenant AND w.id = p_warehouse
$$;

-- ------------------------------------------------------------------ departments and cost centres (optional)
CREATE TABLE departments (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    code text NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9-]{0,15}$'),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 120),
    -- Null: every branch.
    branch_id text,
    active boolean NOT NULL DEFAULT true,
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, company_id, code),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON departments FOR EACH ROW EXECUTE FUNCTION company_fill();
ALTER TABLE departments ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON departments FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE departments ENABLE ROW LEVEL SECURITY;
ALTER TABLE departments FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON departments
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE cost_centres (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    code text NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9-]{0,15}$'),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 120),
    branch_id text,
    department_id text,
    active boolean NOT NULL DEFAULT true,
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, company_id, code),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id),
    FOREIGN KEY (tenant_id, department_id) REFERENCES departments(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON cost_centres FOR EACH ROW EXECUTE FUNCTION company_fill();
ALTER TABLE cost_centres ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON cost_centres FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE cost_centres ENABLE ROW LEVEL SECURITY;
ALTER TABLE cost_centres FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cost_centres
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- Journal dimensions: nullable, so every existing line and every posting that does not name one is unchanged. The new
-- foreign keys are checked against the existing rows past FORCE (no workspace context in a migration).
ALTER TABLE journal_lines NO FORCE ROW LEVEL SECURITY;
ALTER TABLE manual_journal_lines NO FORCE ROW LEVEL SECURITY;
ALTER TABLE pos_price_entries NO FORCE ROW LEVEL SECURITY;
ALTER TABLE branches NO FORCE ROW LEVEL SECURITY;
ALTER TABLE departments NO FORCE ROW LEVEL SECURITY;
ALTER TABLE cost_centres NO FORCE ROW LEVEL SECURITY;
ALTER TABLE journal_lines
    ADD COLUMN branch_id text,
    ADD COLUMN department_id text,
    ADD COLUMN cost_centre_id text,
    ADD CONSTRAINT journal_lines_branch_fk FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id),
    ADD CONSTRAINT journal_lines_department_fk FOREIGN KEY (tenant_id, department_id)
        REFERENCES departments(tenant_id, id),
    ADD CONSTRAINT journal_lines_cost_centre_fk FOREIGN KEY (tenant_id, cost_centre_id)
        REFERENCES cost_centres(tenant_id, id);
CREATE INDEX journal_lines_branch ON journal_lines (tenant_id, branch_id) WHERE branch_id IS NOT NULL;
ALTER TABLE manual_journal_lines
    ADD COLUMN branch_id text,
    ADD COLUMN department_id text,
    ADD COLUMN cost_centre_id text,
    ADD CONSTRAINT manual_journal_lines_branch_fk FOREIGN KEY (tenant_id, branch_id)
        REFERENCES branches(tenant_id, id),
    ADD CONSTRAINT manual_journal_lines_department_fk FOREIGN KEY (tenant_id, department_id)
        REFERENCES departments(tenant_id, id),
    ADD CONSTRAINT manual_journal_lines_cost_centre_fk FOREIGN KEY (tenant_id, cost_centre_id)
        REFERENCES cost_centres(tenant_id, id);

-- ------------------------------------------------------------------ branch price overrides
-- A price-book entry for one branch: a register's own entry wins, then its branch's, then the workspace-wide one.
ALTER TABLE pos_price_entries
    ADD COLUMN branch_id text,
    ADD CONSTRAINT pos_price_entries_branch_fk FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id),
    ADD CONSTRAINT pos_price_entries_branch_or_register CHECK (branch_id IS NULL OR register_id IS NULL);
DROP INDEX pos_price_entries_version;
CREATE UNIQUE INDEX pos_price_entries_version ON pos_price_entries(
  tenant_id, kind, COALESCE(item_id, ''), COALESCE(unit, ''), COALESCE(charge_code, ''), COALESCE(register_id, ''),
  COALESCE(branch_id, ''), effective_from) WHERE active;
ALTER TABLE journal_lines FORCE ROW LEVEL SECURITY;
ALTER TABLE manual_journal_lines FORCE ROW LEVEL SECURITY;
ALTER TABLE pos_price_entries FORCE ROW LEVEL SECURITY;
ALTER TABLE branches FORCE ROW LEVEL SECURITY;
ALTER TABLE departments FORCE ROW LEVEL SECURITY;
ALTER TABLE cost_centres FORCE ROW LEVEL SECURITY;

-- ------------------------------------------------------------------ branch orders (shop -> central bakery)
CREATE TABLE branch_orders (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    number text NOT NULL,
    branch_id text NOT NULL,
    supplier_branch_id text NOT NULL,
    delivery_date date NOT NULL,
    -- DRAFT (being filled) -> SUBMITTED (counts on the central's bake plan) -> DISPATCHED (a transfer is on its way)
    -- -> RECEIVED; or CANCELLED.
    status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'SUBMITTED', 'DISPATCHED', 'RECEIVED', 'CANCELLED')),
    notes text CHECK (notes IS NULL OR length(notes) <= 400),
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    submitted_by text,
    submitted_at timestamptz,
    cancelled_by text,
    cancelled_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, number),
    CHECK (branch_id <> supplier_branch_id),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id),
    FOREIGN KEY (tenant_id, supplier_branch_id) REFERENCES branches(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, submitted_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, cancelled_by) REFERENCES users(tenant_id, id)
);
-- One open order per branch and day.
CREATE UNIQUE INDEX branch_orders_one_per_day ON branch_orders (tenant_id, branch_id, delivery_date)
    WHERE status <> 'CANCELLED';
CREATE INDEX branch_orders_supplier_day ON branch_orders (tenant_id, supplier_branch_id, delivery_date);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON branch_orders FOR EACH ROW EXECUTE FUNCTION company_fill();
ALTER TABLE branch_orders ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON branch_orders FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE branch_orders ENABLE ROW LEVEL SECURITY;
ALTER TABLE branch_orders FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON branch_orders
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE branch_order_lines (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    order_id text NOT NULL,
    line_no integer NOT NULL CHECK (line_no > 0),
    item_id text NOT NULL,
    -- In the item's base unit.
    quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, order_id, item_id),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, order_id) REFERENCES branch_orders(tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id)
);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON branch_order_lines FOR EACH ROW
    EXECUTE FUNCTION company_fill('branch_orders', 'order_id');
ALTER TABLE branch_order_lines ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON branch_order_lines FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE branch_order_lines ENABLE ROW LEVEL SECURITY;
ALTER TABLE branch_order_lines FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON branch_order_lines
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ branch transfers
CREATE TABLE branch_transfers (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    number text NOT NULL,
    from_branch_id text NOT NULL,
    to_branch_id text NOT NULL,
    -- The warehouses at the time of dispatch: the sender's stock, the receiver's in-transit and stock warehouses.
    from_warehouse_id text,
    transit_warehouse_id text,
    to_warehouse_id text,
    branch_order_id text,
    -- DRAFT -> DISPATCHED (in transit) -> RECEIVED; a draft can be CANCELLED.
    status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'DISPATCHED', 'RECEIVED', 'CANCELLED')),
    notes text CHECK (notes IS NULL OR length(notes) <= 400),
    receive_notes text CHECK (receive_notes IS NULL OR length(receive_notes) <= 400),
    dispatched_value numeric(20,6) NOT NULL DEFAULT 0,
    received_value numeric(20,6) NOT NULL DEFAULT 0,
    loss_value numeric(20,6) NOT NULL DEFAULT 0,
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    dispatched_by text,
    dispatched_at timestamptz,
    received_by text,
    received_at timestamptz,
    cancelled_by text,
    cancelled_at timestamptz,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, number),
    CHECK (from_branch_id <> to_branch_id),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, from_branch_id) REFERENCES branches(tenant_id, id),
    FOREIGN KEY (tenant_id, to_branch_id) REFERENCES branches(tenant_id, id),
    FOREIGN KEY (tenant_id, from_warehouse_id) REFERENCES warehouses(tenant_id, id),
    FOREIGN KEY (tenant_id, transit_warehouse_id) REFERENCES warehouses(tenant_id, id),
    FOREIGN KEY (tenant_id, to_warehouse_id) REFERENCES warehouses(tenant_id, id),
    FOREIGN KEY (tenant_id, branch_order_id) REFERENCES branch_orders(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, dispatched_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, received_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, cancelled_by) REFERENCES users(tenant_id, id)
);
-- A branch order is filled by one transfer.
CREATE UNIQUE INDEX branch_transfers_one_per_order ON branch_transfers (tenant_id, branch_order_id)
    WHERE branch_order_id IS NOT NULL AND status <> 'CANCELLED';
CREATE INDEX branch_transfers_status ON branch_transfers (tenant_id, status, created_at DESC);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON branch_transfers FOR EACH ROW EXECUTE FUNCTION company_fill();
ALTER TABLE branch_transfers ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON branch_transfers FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE branch_transfers ENABLE ROW LEVEL SECURITY;
ALTER TABLE branch_transfers FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON branch_transfers
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE branch_transfer_lines (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    transfer_id text NOT NULL,
    line_no integer NOT NULL CHECK (line_no > 0),
    item_id text NOT NULL,
    -- Base units: asked for, sent, and on receipt the good, short (never arrived) and damaged quantities.
    quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
    dispatched_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (dispatched_quantity >= 0),
    received_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (received_quantity >= 0),
    short_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (short_quantity >= 0),
    damaged_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (damaged_quantity >= 0),
    -- Why some did not arrive in good order (required when short or damaged).
    reason text CHECK (reason IS NULL OR length(reason) BETWEEN 3 AND 200),
    dispatched_value numeric(20,6) NOT NULL DEFAULT 0,
    loss_value numeric(20,6) NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, transfer_id, item_id),
    CHECK (received_quantity + short_quantity + damaged_quantity <= dispatched_quantity),
    CHECK ((short_quantity = 0 AND damaged_quantity = 0) OR reason IS NOT NULL),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, transfer_id) REFERENCES branch_transfers(tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id)
);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON branch_transfer_lines FOR EACH ROW
    EXECUTE FUNCTION company_fill('branch_transfers', 'transfer_id');
ALTER TABLE branch_transfer_lines ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON branch_transfer_lines FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE branch_transfer_lines ENABLE ROW LEVEL SECURITY;
ALTER TABLE branch_transfer_lines FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON branch_transfer_lines
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- The lots a line was sent from (first expiry first) and the in-transit and received lots made from them.
CREATE TABLE branch_transfer_lots (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    line_id text NOT NULL,
    source_lot_id text NOT NULL,
    transit_lot_id text NOT NULL,
    destination_lot_id text,
    quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
    value numeric(20,6) NOT NULL CHECK (value >= 0),
    received_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (received_quantity >= 0),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, line_id) REFERENCES branch_transfer_lines(tenant_id, id),
    FOREIGN KEY (tenant_id, source_lot_id) REFERENCES lots(tenant_id, id),
    FOREIGN KEY (tenant_id, transit_lot_id) REFERENCES lots(tenant_id, id),
    FOREIGN KEY (tenant_id, destination_lot_id) REFERENCES lots(tenant_id, id)
);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON branch_transfer_lots FOR EACH ROW
    EXECUTE FUNCTION company_fill('branch_transfer_lines', 'line_id');
ALTER TABLE branch_transfer_lots ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON branch_transfer_lots FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE branch_transfer_lots ENABLE ROW LEVEL SECURITY;
ALTER TABLE branch_transfer_lots FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON branch_transfer_lots
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ wholesale price lists (workspace-level)
CREATE TABLE price_lists (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    code text NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9-]{0,19}$'),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 120),
    active boolean NOT NULL DEFAULT true,
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, code),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
ALTER TABLE price_lists ENABLE ROW LEVEL SECURITY;
ALTER TABLE price_lists FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON price_lists
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- A unit price from a quantity: the line with the highest min_quantity at or below the ordered quantity wins.
CREATE TABLE price_list_lines (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    price_list_id text NOT NULL,
    item_id text NOT NULL,
    min_quantity numeric(20,6) NOT NULL DEFAULT 1 CHECK (min_quantity > 0),
    unit_price numeric(20,6) NOT NULL CHECK (unit_price >= 0),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, price_list_id, item_id, min_quantity),
    FOREIGN KEY (tenant_id, price_list_id) REFERENCES price_lists(tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id)
);
ALTER TABLE price_list_lines ENABLE ROW LEVEL SECURITY;
ALTER TABLE price_list_lines FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON price_list_lines
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ wholesale customers and standing orders
-- A customer (partners, type CUSTOMER) sold to wholesale by one company: its price list and supplying branch. The
-- credit limit and payment terms stay on the customer (partners.credit_limit and payment_days, set by finance).
CREATE TABLE wholesale_customers (
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    customer_id text NOT NULL,
    price_list_id text,
    branch_id text NOT NULL,
    delivery_address text CHECK (delivery_address IS NULL OR length(delivery_address) <= 400),
    delivery_notes text CHECK (delivery_notes IS NULL OR length(delivery_notes) <= 400),
    active boolean NOT NULL DEFAULT true,
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, customer_id),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
    FOREIGN KEY (tenant_id, price_list_id) REFERENCES price_lists(tenant_id, id),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON wholesale_customers FOR EACH ROW EXECUTE FUNCTION company_fill();
ALTER TABLE wholesale_customers ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON wholesale_customers FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE wholesale_customers ENABLE ROW LEVEL SECURITY;
ALTER TABLE wholesale_customers FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON wholesale_customers
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- "The café gets 30 buns every morning": the quantities of the days of the week it delivers (1 = Monday ... 7).
CREATE TABLE standing_orders (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    number text NOT NULL,
    customer_id text NOT NULL,
    weekdays integer[] NOT NULL CHECK (cardinality(weekdays) BETWEEN 1 AND 7 AND weekdays <@ ARRAY[1,2,3,4,5,6,7]),
    start_date date NOT NULL,
    end_date date,
    active boolean NOT NULL DEFAULT true,
    notes text CHECK (notes IS NULL OR length(notes) <= 400),
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, number),
    CHECK (end_date IS NULL OR end_date >= start_date),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES wholesale_customers(tenant_id, customer_id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON standing_orders FOR EACH ROW EXECUTE FUNCTION company_fill();
ALTER TABLE standing_orders ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON standing_orders FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE standing_orders ENABLE ROW LEVEL SECURITY;
ALTER TABLE standing_orders FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON standing_orders
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE standing_order_lines (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    standing_order_id text NOT NULL,
    line_no integer NOT NULL CHECK (line_no > 0),
    item_id text NOT NULL,
    quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, standing_order_id, item_id),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, standing_order_id) REFERENCES standing_orders(tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id)
);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON standing_order_lines FOR EACH ROW
    EXECUTE FUNCTION company_fill('standing_orders', 'standing_order_id');
ALTER TABLE standing_order_lines ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON standing_order_lines FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE standing_order_lines ENABLE ROW LEVEL SECURITY;
ALTER TABLE standing_order_lines FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON standing_order_lines
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ wholesale orders
-- One sales order of a wholesale customer for a delivery day (from a standing order or by hand): its branch, the
-- credit decision, the delivery note and the invoice. HELD = over the credit limit, waiting for a manager's override.
CREATE TABLE wholesale_orders (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    sales_order_id text NOT NULL,
    customer_id text NOT NULL,
    branch_id text NOT NULL,
    delivery_date date NOT NULL,
    standing_order_id text,
    status text NOT NULL CHECK (status IN ('HELD', 'OPEN', 'DELIVERED', 'INVOICED', 'CANCELLED')),
    total numeric(20,6) NOT NULL DEFAULT 0 CHECK (total >= 0),
    delivery_note text,
    delivered_by text,
    delivered_at timestamptz,
    invoice_id text,
    override_reason text CHECK (override_reason IS NULL OR length(override_reason) BETWEEN 5 AND 400),
    override_by text,
    override_at timestamptz,
    -- Null for the orders the standing-order job makes (the workspace itself, no person).
    created_by text,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, sales_order_id),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, sales_order_id) REFERENCES sales_orders(tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES wholesale_customers(tenant_id, customer_id),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id),
    FOREIGN KEY (tenant_id, standing_order_id) REFERENCES standing_orders(tenant_id, id),
    FOREIGN KEY (tenant_id, invoice_id) REFERENCES customer_invoices(tenant_id, id),
    FOREIGN KEY (tenant_id, delivered_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, override_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);
-- A standing order makes one order per delivery day.
CREATE UNIQUE INDEX wholesale_orders_delivery_note ON wholesale_orders (tenant_id, delivery_note)
    WHERE delivery_note IS NOT NULL;
CREATE UNIQUE INDEX wholesale_orders_standing_day ON wholesale_orders (tenant_id, standing_order_id, delivery_date)
    WHERE standing_order_id IS NOT NULL;
CREATE INDEX wholesale_orders_day ON wholesale_orders (tenant_id, delivery_date, branch_id);
-- The order belongs to its sales order's company.
CREATE TRIGGER a0_company_fill BEFORE INSERT ON wholesale_orders FOR EACH ROW
    EXECUTE FUNCTION company_fill('sales_orders', 'sales_order_id');
ALTER TABLE wholesale_orders ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON wholesale_orders FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE wholesale_orders ENABLE ROW LEVEL SECURITY;
ALTER TABLE wholesale_orders FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON wholesale_orders
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
