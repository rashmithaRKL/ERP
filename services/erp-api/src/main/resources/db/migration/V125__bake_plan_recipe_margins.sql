-- V125 (Phase C8 + C10): the daily bake plan and recipe costing with live margin alerts.
--
-- Recipes are the bakery's own (a shop without the Manufacturing module has no bills of materials): per batch of a
-- product, ingredient quantities in each ingredient's base unit, labour and overhead per batch, shelf life and the
-- baker's-sheet section. An ingredient may itself have a recipe (multi-level: sponge, buttercream). With Manufacturing,
-- a product without a recipe falls back to its latest approved BOM (read by the code, nothing is copied here).
--
-- The bake plan of a day is company-owned (it posts stock, like the stock adjustments it replaces): one confirmed plan
-- per company, warehouse and day, its lines carry the reasoning of the suggestion, what was baked and, after the day,
-- what was sold and left over (the input of the next forecast and of the waste feature). Everything else here is
-- workspace-level master data and costing, like BOMs and the V81 standard costs.

SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ settings (one row per workspace, optional)
CREATE TABLE bake_settings (
    tenant_id text PRIMARY KEY REFERENCES tenants(id),
    history_weeks integer NOT NULL DEFAULT 6 CHECK (history_weeks BETWEEN 2 AND 12),
    buffer_pct numeric(20,6) NOT NULL DEFAULT 10 CHECK (buffer_pct BETWEEN 0 AND 100),
    trend_cap_pct numeric(20,6) NOT NULL DEFAULT 25 CHECK (trend_cap_pct BETWEEN 0 AND 100),
    sold_out_uplift_pct numeric(20,6) NOT NULL DEFAULT 10 CHECK (sold_out_uplift_pct BETWEEN 0 AND 100),
    margin_threshold_pct numeric(20,6) NOT NULL DEFAULT 25 CHECK (margin_threshold_pct BETWEEN 0 AND 95),
    cost_method text NOT NULL DEFAULT 'LATEST' CHECK (cost_method IN ('LATEST', 'AVERAGE', 'STANDARD')),
    warehouse_id text,
    updated_by text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
ALTER TABLE bake_settings ENABLE ROW LEVEL SECURITY;
ALTER TABLE bake_settings FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON bake_settings
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- The margin threshold of a product category (overrides the workspace threshold for its products).
CREATE TABLE bake_category_thresholds (
    tenant_id text NOT NULL REFERENCES tenants(id),
    category_id text NOT NULL,
    threshold_pct numeric(20,6) NOT NULL CHECK (threshold_pct BETWEEN 0 AND 95),
    updated_by text NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, category_id),
    FOREIGN KEY (tenant_id, category_id) REFERENCES item_categories(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
ALTER TABLE bake_category_thresholds ENABLE ROW LEVEL SECURITY;
ALTER TABLE bake_category_thresholds FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON bake_category_thresholds
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ recipes
CREATE TABLE bake_recipes (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    item_id text NOT NULL,
    -- Units of the product one batch makes; the line quantities are per batch.
    batch_quantity numeric(20,6) NOT NULL CHECK (batch_quantity > 0),
    -- Bake quantities are rounded up to a multiple of this; null = whole batches.
    round_to numeric(20,6) CHECK (round_to IS NULL OR round_to > 0),
    labour_per_batch numeric(20,6) NOT NULL DEFAULT 0 CHECK (labour_per_batch >= 0),
    overhead_per_batch numeric(20,6) NOT NULL DEFAULT 0 CHECK (overhead_per_batch >= 0),
    shelf_life_days integer CHECK (shelf_life_days IS NULL OR shelf_life_days BETWEEN 0 AND 365),
    section text NOT NULL DEFAULT '' CHECK (length(section) <= 60),
    -- On the bake plan (false: an intermediate such as buttercream, costed and exploded but not planned by itself).
    planned boolean NOT NULL DEFAULT true,
    active boolean NOT NULL DEFAULT true,
    notes text NOT NULL DEFAULT '' CHECK (length(notes) <= 1000),
    version integer NOT NULL DEFAULT 1 CHECK (version > 0),
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, item_id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
ALTER TABLE bake_recipes ENABLE ROW LEVEL SECURITY;
ALTER TABLE bake_recipes FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON bake_recipes
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE bake_recipe_lines (
    tenant_id text NOT NULL REFERENCES tenants(id),
    recipe_id text NOT NULL,
    line_no integer NOT NULL CHECK (line_no > 0),
    item_id text NOT NULL,
    -- Per batch, in the ingredient's base unit.
    quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (tenant_id, recipe_id, line_no),
    UNIQUE (tenant_id, recipe_id, item_id),
    FOREIGN KEY (tenant_id, recipe_id) REFERENCES bake_recipes(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id)
);
-- Where-used: the recipes an ingredient is in (margin recompute when its cost moves).
CREATE INDEX bake_recipe_lines_where_used ON bake_recipe_lines (tenant_id, item_id);
ALTER TABLE bake_recipe_lines ENABLE ROW LEVEL SECURITY;
ALTER TABLE bake_recipe_lines FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON bake_recipe_lines
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- A supplier's new price of an ingredient, recorded by the owner (shops that buy without the purchasing module).
CREATE TABLE bake_ingredient_prices (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    item_id text NOT NULL,
    unit_cost numeric(20,6) NOT NULL CHECK (unit_cost >= 0),
    effective_from date NOT NULL,
    note text NOT NULL DEFAULT '' CHECK (length(note) <= 200),
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX bake_ingredient_prices_item ON bake_ingredient_prices (tenant_id, item_id, effective_from DESC, created_at DESC);
ALTER TABLE bake_ingredient_prices ENABLE ROW LEVEL SECURITY;
ALTER TABLE bake_ingredient_prices FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON bake_ingredient_prices
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ demand inputs
-- Poya days, holidays, closures and events the owner maintains: the multiplier scales that day's forecast.
CREATE TABLE bake_calendar_days (
    tenant_id text NOT NULL REFERENCES tenants(id),
    day date NOT NULL,
    kind text NOT NULL CHECK (kind IN ('POYA', 'HOLIDAY', 'EVENT', 'CLOSED')),
    label text NOT NULL CHECK (length(btrim(label)) BETWEEN 1 AND 80),
    multiplier numeric(20,6) NOT NULL CHECK (multiplier BETWEEN 0 AND 5),
    updated_by text NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, day),
    CHECK (kind <> 'CLOSED' OR multiplier = 0),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
ALTER TABLE bake_calendar_days ENABLE ROW LEVEL SECURITY;
ALTER TABLE bake_calendar_days FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON bake_calendar_days
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- Daily sales from the till a shop used before this one (imported once), so the forecast works from the first day.
CREATE TABLE bake_sales_history (
    tenant_id text NOT NULL REFERENCES tenants(id),
    item_id text NOT NULL,
    day date NOT NULL,
    quantity numeric(20,6) NOT NULL CHECK (quantity >= 0),
    imported_by text NOT NULL,
    imported_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, item_id, day),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
    FOREIGN KEY (tenant_id, imported_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX bake_sales_history_day ON bake_sales_history (tenant_id, day);
ALTER TABLE bake_sales_history ENABLE ROW LEVEL SECURITY;
ALTER TABLE bake_sales_history FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON bake_sales_history
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ bake plans (company-owned, MB-28a)
CREATE TABLE bake_plans (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    number text NOT NULL,
    plan_date date NOT NULL,
    warehouse_id text NOT NULL,
    -- CONFIRMED: quantities agreed; BAKED: the bake was recorded (stock posted) or production orders were created.
    status text NOT NULL DEFAULT 'CONFIRMED' CHECK (status IN ('CONFIRMED', 'BAKED', 'CANCELLED')),
    notes text NOT NULL DEFAULT '' CHECK (length(notes) <= 1000),
    version integer NOT NULL DEFAULT 1 CHECK (version > 0),
    confirmed_by text NOT NULL,
    confirmed_at timestamptz NOT NULL DEFAULT now(),
    baked_by text,
    baked_at timestamptz,
    -- RECORDED (stock posted by the bake) or ORDERS (manufacturing orders created).
    bake_kind text CHECK (bake_kind IN ('RECORDED', 'ORDERS')),
    bake_value numeric(20,6) CHECK (bake_value IS NULL OR bake_value >= 0),
    -- Plan vs sold vs left over, stored once the day is over.
    reviewed_at timestamptz,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, number),
    CHECK ((status = 'BAKED') = (baked_at IS NOT NULL AND bake_kind IS NOT NULL)),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses(tenant_id, id),
    FOREIGN KEY (tenant_id, confirmed_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, baked_by) REFERENCES users(tenant_id, id)
);
CREATE UNIQUE INDEX bake_plans_one_per_day ON bake_plans (tenant_id, company_id, warehouse_id, plan_date)
    WHERE status <> 'CANCELLED';
CREATE INDEX bake_plans_date ON bake_plans (tenant_id, plan_date DESC, id DESC);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON bake_plans FOR EACH ROW EXECUTE FUNCTION company_fill();
ALTER TABLE bake_plans ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON bake_plans FOR EACH ROW EXECUTE FUNCTION keep_company_id();
ALTER TABLE bake_plans ENABLE ROW LEVEL SECURITY;
ALTER TABLE bake_plans FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON bake_plans
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE bake_plan_lines (
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    plan_id text NOT NULL,
    line_no integer NOT NULL CHECK (line_no > 0),
    item_id text NOT NULL,
    section text NOT NULL DEFAULT '',
    -- The suggestion and its reasoning (what the planner saw when confirming).
    weekday_average numeric(20,6) NOT NULL DEFAULT 0 CHECK (weekday_average >= 0),
    trend_pct numeric(20,6) NOT NULL DEFAULT 0,
    day_multiplier numeric(20,6) NOT NULL DEFAULT 1 CHECK (day_multiplier >= 0),
    orders_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (orders_quantity >= 0),
    on_hand numeric(20,6) NOT NULL DEFAULT 0 CHECK (on_hand >= 0),
    buffer_pct numeric(20,6) NOT NULL DEFAULT 0 CHECK (buffer_pct >= 0),
    suggested_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (suggested_quantity >= 0),
    reason text NOT NULL DEFAULT '' CHECK (length(reason) <= 400),
    planned_quantity numeric(20,6) NOT NULL CHECK (planned_quantity >= 0),
    -- The bake: what came out of the oven (RECORDED), its value and lot; or the manufacturing order (ORDERS).
    baked_quantity numeric(20,6) CHECK (baked_quantity IS NULL OR baked_quantity >= 0),
    bake_value numeric(20,6) CHECK (bake_value IS NULL OR bake_value >= 0),
    output_lot_id text,
    production_order_id text,
    -- After the day: till sales of the product that day, what was left of the bake and its cost.
    sold_quantity numeric(20,6) CHECK (sold_quantity IS NULL OR sold_quantity >= 0),
    leftover_quantity numeric(20,6) CHECK (leftover_quantity IS NULL OR leftover_quantity >= 0),
    leftover_cost numeric(20,6) CHECK (leftover_cost IS NULL OR leftover_cost >= 0),
    sold_out boolean,
    PRIMARY KEY (tenant_id, plan_id, line_no),
    UNIQUE (tenant_id, plan_id, item_id),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, plan_id) REFERENCES bake_plans(tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
    FOREIGN KEY (tenant_id, output_lot_id) REFERENCES lots(tenant_id, id),
    FOREIGN KEY (tenant_id, production_order_id) REFERENCES manufacturing_orders(tenant_id, id)
);
CREATE INDEX bake_plan_lines_item ON bake_plan_lines (tenant_id, item_id);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON bake_plan_lines FOR EACH ROW
    EXECUTE FUNCTION company_fill('bake_plans', 'plan_id');
ALTER TABLE bake_plan_lines ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON bake_plan_lines FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE bake_plan_lines ENABLE ROW LEVEL SECURITY;
ALTER TABLE bake_plan_lines FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON bake_plan_lines
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ recipe margins
-- A product's recipe cost and margin each time it changed (the Margins sparkline and the alert evidence).
CREATE TABLE recipe_cost_snapshots (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    item_id text NOT NULL,
    cost_method text NOT NULL CHECK (cost_method IN ('LATEST', 'AVERAGE', 'STANDARD')),
    material_cost numeric(20,6) NOT NULL CHECK (material_cost >= 0),
    labour_overhead numeric(20,6) NOT NULL CHECK (labour_overhead >= 0),
    unit_cost numeric(20,6) NOT NULL CHECK (unit_cost >= 0),
    price numeric(20,6) CHECK (price IS NULL OR price >= 0),
    margin_amount numeric(20,6),
    margin_pct numeric(20,6),
    threshold_pct numeric(20,6) NOT NULL,
    cause text NOT NULL DEFAULT '' CHECK (length(cause) <= 400),
    computed_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id)
);
CREATE INDEX recipe_cost_snapshots_item ON recipe_cost_snapshots (tenant_id, item_id, computed_at DESC, id DESC);
ALTER TABLE recipe_cost_snapshots ENABLE ROW LEVEL SECURITY;
ALTER TABLE recipe_cost_snapshots FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON recipe_cost_snapshots
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- A product whose margin fell below its threshold: one open alert per product (updated while it stays below),
-- resolved when the margin recovers.
CREATE TABLE margin_alerts (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    item_id text NOT NULL,
    status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'RESOLVED')),
    margin_pct numeric(20,6),
    threshold_pct numeric(20,6) NOT NULL,
    unit_cost numeric(20,6) NOT NULL CHECK (unit_cost >= 0),
    price numeric(20,6),
    cause text NOT NULL DEFAULT '' CHECK (length(cause) <= 400),
    raised_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    resolved_at timestamptz,
    UNIQUE (tenant_id, id),
    CHECK ((status = 'RESOLVED') = (resolved_at IS NOT NULL)),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id)
);
CREATE UNIQUE INDEX margin_alerts_one_open ON margin_alerts (tenant_id, item_id) WHERE status = 'OPEN';
CREATE INDEX margin_alerts_recent ON margin_alerts (tenant_id, raised_at DESC, id DESC);
ALTER TABLE margin_alerts ENABLE ROW LEVEL SECURITY;
ALTER TABLE margin_alerts FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON margin_alerts
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
