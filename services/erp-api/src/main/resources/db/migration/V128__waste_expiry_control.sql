-- V128 (Phase C9): waste and expiry control for bakeries and food shops.
--
-- End of day the shop manager goes through the leftovers: stock in the shop that cannot be sold tomorrow (its last
-- sellable day, from the lot's expiry or the recipe's shelf life counting the day it was made, is today or earlier). Each
-- lot is wasted with a reason (stock out at its lot cost, Dr WASTE_EXPENSE / Cr the inventory account), marked down to
-- sell one more day at a discount (a day-old markdown rule; the lot's expiry moves on), or counted as still good (the
-- date corrected, once). Markdown rules also give time-windowed discounts at the till ("after 6 pm, bread −30 %"),
-- applied as a visible line discount, offline too; each discounted till line is recorded for the report. Lots whose
-- expiry falls inside their category's alert window raise one alert per lot and date (the owner's STOCK_EXPIRING
-- event). The waste lines feed the bake plan (plan vs sold, and no sell-out lift on a heavy-waste day).
--
-- The leftover records post stock and are company-owned, like the stock adjustments they resemble; rules, settings and
-- the till's markdown lines are workspace-level, like the price book and the till's sales.

SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ chart: one new posting code
-- Its own seed function and tenant trigger (the V48/V118 pattern). The trigger name sorts after
-- tenant_chart_of_accounts, so the EXPENSES header exists when a new workspace's account is linked to it. Existing
-- workspaces are seeded with FORCE lifted for this statement (MB-1c: a migration has no workspace context).
CREATE FUNCTION seed_waste_accounts(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO gl_accounts(id, tenant_id, code, name, type, contra, postable, system, description)
  VALUES (gen_random_uuid()::text, p_tenant, 'WASTE_EXPENSE', 'Waste and shrinkage', 'EXPENSE', false, true, true,
          'Unsold, expired or damaged stock written off at its lot cost (V128 leftovers)')
  ON CONFLICT (tenant_id, code) DO NOTHING;
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'WASTE_EXPENSE' AND g.parent_id IS NULL AND g.type = 'EXPENSE'
    AND p.tenant_id = p_tenant AND p.code = 'EXPENSES' AND NOT p.postable AND p.type = 'EXPENSE';
END $$;

CREATE FUNCTION seed_tenant_waste_accounts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_waste_accounts(NEW.id);
  RETURN NULL;
END $$;
CREATE TRIGGER tenant_waste_accounts AFTER INSERT ON tenants
  FOR EACH ROW EXECUTE FUNCTION seed_tenant_waste_accounts();

ALTER TABLE gl_accounts NO FORCE ROW LEVEL SECURITY;
SELECT seed_waste_accounts(id) FROM tenants;
ALTER TABLE gl_accounts FORCE ROW LEVEL SECURITY;

-- Lots by expiry date (the alerts and the Business overview card).
CREATE INDEX lots_tenant_expiry ON lots (tenant_id, expiry_date) WHERE expiry_date IS NOT NULL;

-- ------------------------------------------------------------------ settings (one row per workspace, optional)
CREATE TABLE waste_settings (
    tenant_id text PRIMARY KEY REFERENCES tenants(id),
    -- The shop whose leftovers are recorded; null = the bake plan's warehouse, else the first till's.
    warehouse_id text,
    -- Expiry alert window for categories without their own (days before the expiry date).
    expiry_days integer NOT NULL DEFAULT 7 CHECK (expiry_days BETWEEN 0 AND 365),
    -- A day whose waste reaches this share of what was made is a heavy-waste day (no sell-out lift in the forecast).
    heavy_waste_pct numeric(20,6) NOT NULL DEFAULT 15 CHECK (heavy_waste_pct > 0 AND heavy_waste_pct <= 100),
    -- From this time the till's day-end stock is compared with the usual evening sales ("consider a markdown").
    suggest_at time NOT NULL DEFAULT '17:00',
    -- Stock more than this share above the expected evening sales gets the hint.
    suggest_margin_pct numeric(20,6) NOT NULL DEFAULT 20 CHECK (suggest_margin_pct BETWEEN 0 AND 500),
    updated_by text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
ALTER TABLE waste_settings ENABLE ROW LEVEL SECURITY;
ALTER TABLE waste_settings FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON waste_settings
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- The expiry alert window of a product category (its sub-categories inherit it unless they have their own).
CREATE TABLE waste_expiry_days (
    tenant_id text NOT NULL REFERENCES tenants(id),
    category_id text NOT NULL,
    days integer NOT NULL CHECK (days BETWEEN 0 AND 365),
    updated_by text NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, category_id),
    FOREIGN KEY (tenant_id, category_id) REFERENCES item_categories(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
ALTER TABLE waste_expiry_days ENABLE ROW LEVEL SECURITY;
ALTER TABLE waste_expiry_days FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON waste_expiry_days
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ markdown rules (workspace-level, like the price book)
-- EVENING: a discount inside a time window of the day (starts_at, until ends_at or the end of the day).
-- DAY_OLD: stock carried over by the leftovers screen sells extra_days more at the discount (all day, or in the window).
-- A rule covers one product or one category (and its sub-categories); a product's own rule beats its category's.
CREATE TABLE markdown_rules (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 60),
    kind text NOT NULL CHECK (kind IN ('EVENING', 'DAY_OLD')),
    item_id text,
    category_id text,
    percent numeric(20,6) NOT NULL CHECK (percent > 0 AND percent <= 90),
    starts_at time,
    ends_at time,
    extra_days integer,
    active boolean NOT NULL DEFAULT true,
    version integer NOT NULL DEFAULT 1 CHECK (version > 0),
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK ((item_id IS NULL) <> (category_id IS NULL)),
    CHECK (kind <> 'EVENING' OR (starts_at IS NOT NULL AND extra_days IS NULL)),
    CHECK (kind <> 'DAY_OLD' OR extra_days BETWEEN 1 AND 3),
    CHECK (ends_at IS NULL OR starts_at IS NULL OR ends_at > starts_at),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
    FOREIGN KEY (tenant_id, category_id) REFERENCES item_categories(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
-- One active rule of a kind per product or category.
CREATE UNIQUE INDEX markdown_rules_one_active ON markdown_rules (tenant_id, kind, COALESCE(item_id, category_id))
    WHERE active;
CREATE INDEX markdown_rules_active ON markdown_rules (tenant_id, active, kind);
ALTER TABLE markdown_rules ENABLE ROW LEVEL SECURITY;
ALTER TABLE markdown_rules FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON markdown_rules
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ leftovers and waste (company-owned, MB-28a)
-- LEFTOVERS: recorded at closing (or the next morning) from the shop's stock; IMPORTED: a shop's paper waste book of
-- the weeks before it used the till (no stock moves; valued at the cost it gives).
CREATE TABLE waste_records (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    number text NOT NULL,
    kind text NOT NULL CHECK (kind IN ('LEFTOVERS', 'IMPORTED')),
    business_date date NOT NULL,
    warehouse_id text NOT NULL,
    notes text NOT NULL DEFAULT '' CHECK (length(notes) <= 500),
    waste_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (waste_quantity >= 0),
    waste_value numeric(20,6) NOT NULL DEFAULT 0 CHECK (waste_value >= 0),
    markdown_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (markdown_quantity >= 0),
    kept_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (kept_quantity >= 0),
    recorded_by text NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, number),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses(tenant_id, id),
    FOREIGN KEY (tenant_id, recorded_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX waste_records_day ON waste_records (tenant_id, business_date DESC, id DESC);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON waste_records FOR EACH ROW EXECUTE FUNCTION company_fill();
ALTER TABLE waste_records ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON waste_records FOR EACH ROW EXECUTE FUNCTION keep_company_id();
ALTER TABLE waste_records ENABLE ROW LEVEL SECURITY;
ALTER TABLE waste_records FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON waste_records
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- WASTE: out of stock with a reason, at the lot's cost (value). MARKDOWN: carried over at a day-old rule's discount
-- until sellable_until. KEEP: still good, carried over at full price until sellable_until. A lot is carried over once.
CREATE TABLE waste_record_lines (
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    record_id text NOT NULL,
    line_no integer NOT NULL CHECK (line_no > 0),
    item_id text NOT NULL,
    lot_id text,
    action text NOT NULL CHECK (action IN ('WASTE', 'MARKDOWN', 'KEEP')),
    reason text CHECK (reason IN ('EXPIRED', 'DAMAGED', 'QUALITY', 'STAFF_MEAL', 'DONATED', 'RETURNED')),
    quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
    unit_cost numeric(20,6) NOT NULL DEFAULT 0 CHECK (unit_cost >= 0),
    value numeric(20,6) NOT NULL DEFAULT 0 CHECK (value >= 0),
    rule_id text,
    markdown_pct numeric(20,6) CHECK (markdown_pct IS NULL OR (markdown_pct > 0 AND markdown_pct <= 90)),
    last_day date,
    sellable_until date,
    PRIMARY KEY (tenant_id, record_id, line_no),
    CHECK ((action = 'WASTE') = (reason IS NOT NULL)),
    CHECK ((action = 'MARKDOWN') = (rule_id IS NOT NULL AND markdown_pct IS NOT NULL)),
    CHECK ((action IN ('MARKDOWN', 'KEEP')) = (sellable_until IS NOT NULL)),
    CHECK (action = 'WASTE' OR lot_id IS NOT NULL),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, record_id) REFERENCES waste_records(tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
    FOREIGN KEY (tenant_id, lot_id) REFERENCES lots(tenant_id, id),
    FOREIGN KEY (tenant_id, rule_id) REFERENCES markdown_rules(tenant_id, id)
);
CREATE INDEX waste_record_lines_item ON waste_record_lines (tenant_id, item_id);
CREATE UNIQUE INDEX waste_record_lines_one_carry_over ON waste_record_lines (tenant_id, lot_id)
    WHERE action IN ('MARKDOWN', 'KEEP');
CREATE TRIGGER a0_company_fill BEFORE INSERT ON waste_record_lines FOR EACH ROW
    EXECUTE FUNCTION company_fill('waste_records', 'record_id');
ALTER TABLE waste_record_lines ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON waste_record_lines FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE waste_record_lines ENABLE ROW LEVEL SECURITY;
ALTER TABLE waste_record_lines FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON waste_record_lines
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ markdowns given at the till (workspace-level, like the sales)
-- One row per till sale line a markdown priced: the rule(s), the base units marked down (day-old units first, the
-- rest at the evening rule) and the discount given. The day-old units sold on a business date count against the
-- units carried over into it.
CREATE TABLE pos_markdown_lines (
    tenant_id text NOT NULL REFERENCES tenants(id),
    sale_id text NOT NULL,
    line_no integer NOT NULL CHECK (line_no > 0),
    item_id text NOT NULL,
    kind text NOT NULL CHECK (kind IN ('EVENING', 'DAY_OLD', 'BOTH')),
    evening_rule_id text,
    day_old_rule_id text,
    label text NOT NULL CHECK (length(label) BETWEEN 1 AND 120),
    evening_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (evening_quantity >= 0),
    day_old_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (day_old_quantity >= 0),
    discount_amount numeric(20,6) NOT NULL CHECK (discount_amount > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, sale_id, line_no),
    CHECK (evening_quantity + day_old_quantity > 0),
    CHECK ((evening_quantity > 0) = (evening_rule_id IS NOT NULL)),
    CHECK ((day_old_quantity > 0) = (day_old_rule_id IS NOT NULL)),
    CHECK (kind = CASE WHEN evening_quantity > 0 AND day_old_quantity > 0 THEN 'BOTH'
                       WHEN day_old_quantity > 0 THEN 'DAY_OLD' ELSE 'EVENING' END),
    FOREIGN KEY (tenant_id, sale_id) REFERENCES pos_sales(tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
    FOREIGN KEY (tenant_id, evening_rule_id) REFERENCES markdown_rules(tenant_id, id),
    FOREIGN KEY (tenant_id, day_old_rule_id) REFERENCES markdown_rules(tenant_id, id)
);
CREATE INDEX pos_markdown_lines_created ON pos_markdown_lines (tenant_id, created_at DESC);
ALTER TABLE pos_markdown_lines ENABLE ROW LEVEL SECURITY;
ALTER TABLE pos_markdown_lines FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON pos_markdown_lines
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ expiry alerts (company-owned, the company of the lot)
-- One alert per lot and expiry date, raised when the date comes inside the lot's alert window (the owner's
-- STOCK_EXPIRING event), cleared when the lot is empty, carried over or past its date.
CREATE TABLE stock_expiry_alerts (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    company_id text NOT NULL,
    lot_id text NOT NULL,
    item_id text NOT NULL,
    expiry_date date NOT NULL,
    quantity numeric(20,6) NOT NULL CHECK (quantity >= 0),
    value numeric(20,6) NOT NULL CHECK (value >= 0),
    alert_days integer NOT NULL CHECK (alert_days BETWEEN 0 AND 365),
    status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLEARED')),
    raised_at timestamptz NOT NULL DEFAULT now(),
    cleared_at timestamptz,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, lot_id, expiry_date),
    CHECK ((status = 'CLEARED') = (cleared_at IS NOT NULL)),
    FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, lot_id) REFERENCES lots(tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id)
);
CREATE INDEX stock_expiry_alerts_open ON stock_expiry_alerts (tenant_id, status, expiry_date);
CREATE TRIGGER a0_company_fill BEFORE INSERT ON stock_expiry_alerts FOR EACH ROW
    EXECUTE FUNCTION company_fill('lots', 'lot_id');
ALTER TABLE stock_expiry_alerts ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON stock_expiry_alerts FOR EACH ROW
    EXECUTE FUNCTION keep_company_id();
ALTER TABLE stock_expiry_alerts ENABLE ROW LEVEL SECURITY;
ALTER TABLE stock_expiry_alerts FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON stock_expiry_alerts
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
