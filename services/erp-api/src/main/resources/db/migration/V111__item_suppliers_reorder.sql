-- V111 (MB-6d): multiple suppliers per item, per-warehouse min/max/reorder point, substitutions, compatibility and
-- item lifecycle.
--
-- * item_suppliers: one row per item and supplier (supplier item code, purchase unit, pack size, minimum order, agreed
--   price and currency, lead time). An item with links has exactly one preferred link: a partial unique index keeps
--   at most one and a deferred constraint trigger requires one at commit. Items that already name a V104 primary
--   supplier get it as their preferred link.
-- * item_stock_levels: min, reorder point, max and reorder quantity per stocked item and warehouse (base units).
-- * item_substitutes (one-way, with a priority) and item_compatibility (item <-> item, stored once per pair, or a
--   free-text model).
-- * items.lifecycle_status ACTIVE, PHASE_OUT, DISCONTINUED, BLOCKED with an append-only history. DISCONTINUED and
--   BLOCKED items cannot go on purchase-order lines nor on orders being submitted or approved; BLOCKED items cannot
--   go on sales-order or point-of-sale lines (a kit not with a blocked component). The services check draft lines
--   (an edit may keep a line the draft already had) and confirming and dispatching sales orders; the triggers below
--   cover every other line. Receipts, invoices and returns of existing lines are never refused.
-- * All four setup tables (and the lifecycle history) are item setup: they never fix an item's SKU, unit or type. A
--   unit conversion a supplier link buys in keeps its factor and purchase flag while the link uses it.

-- Locks: ALTER TABLE items and CREATE TRIGGER wait for writers to finish and block new ones meanwhile. On a busy or
-- large database run this migration in a maintenance window (docs/deployment/OPERATIONS.md); it gives up after 30
-- seconds of waiting for a lock instead of queueing behind a long transaction.
SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ lifecycle
ALTER TABLE items
  ADD COLUMN lifecycle_status text NOT NULL DEFAULT 'ACTIVE'
    CHECK (lifecycle_status IN ('ACTIVE', 'PHASE_OUT', 'DISCONTINUED', 'BLOCKED')),
  ADD COLUMN lifecycle_reason text
    CHECK (lifecycle_reason IS NULL OR length(btrim(lifecycle_reason)) BETWEEN 1 AND 400),
  ADD COLUMN lifecycle_replacement_id text,
  ADD COLUMN lifecycle_changed_at timestamptz,
  ADD COLUMN lifecycle_changed_by text,
  ADD CONSTRAINT items_lifecycle_replacement_fk
    FOREIGN KEY (tenant_id, lifecycle_replacement_id) REFERENCES items(tenant_id, id),
  ADD CONSTRAINT items_lifecycle_changed_by_fk
    FOREIGN KEY (tenant_id, lifecycle_changed_by) REFERENCES users(tenant_id, id),
  ADD CONSTRAINT items_lifecycle_reason_required CHECK (lifecycle_status = 'ACTIVE' OR lifecycle_reason IS NOT NULL),
  ADD CONSTRAINT items_lifecycle_replacement_check CHECK (
    lifecycle_replacement_id IS NULL
    OR (lifecycle_replacement_id <> id AND lifecycle_status IN ('PHASE_OUT', 'DISCONTINUED')));

CREATE INDEX items_lifecycle ON items(tenant_id, lifecycle_status) WHERE lifecycle_status <> 'ACTIVE';

CREATE TABLE item_lifecycle_events (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  item_id text NOT NULL,
  from_status text NOT NULL CHECK (from_status IN ('ACTIVE', 'PHASE_OUT', 'DISCONTINUED', 'BLOCKED')),
  to_status text NOT NULL CHECK (to_status IN ('ACTIVE', 'PHASE_OUT', 'DISCONTINUED', 'BLOCKED')),
  reason text CHECK (reason IS NULL OR length(btrim(reason)) BETWEEN 1 AND 400),
  replacement_item_id text,
  changed_by text NOT NULL,
  changed_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  CHECK (from_status <> to_status),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, replacement_item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, changed_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX item_lifecycle_events_item ON item_lifecycle_events(tenant_id, item_id, changed_at DESC, id DESC);
CREATE TRIGGER item_lifecycle_events_immutable BEFORE UPDATE OR DELETE ON item_lifecycle_events
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER item_lifecycle_events_truncate_guard BEFORE TRUNCATE ON item_lifecycle_events
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ supplier links
-- purchase_unit: the item's base unit or a unit conversion of the item; pack_size: purchase units per supplier pack;
-- min_order_qty: purchase units; agreed_price: per purchase unit in currency. created_by is null for migrated rows.
CREATE TABLE item_suppliers (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  item_id text NOT NULL,
  supplier_id text NOT NULL,
  supplier_item_code text CHECK (supplier_item_code IS NULL OR length(btrim(supplier_item_code)) BETWEEN 1 AND 60),
  purchase_unit text NOT NULL,
  pack_size numeric(20,6) NOT NULL DEFAULT 1 CHECK (pack_size > 0),
  min_order_qty numeric(20,6) NOT NULL DEFAULT 0 CHECK (min_order_qty >= 0),
  agreed_price numeric(20,6) CHECK (agreed_price IS NULL OR agreed_price >= 0),
  currency text NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
  lead_time_days integer NOT NULL DEFAULT 0 CHECK (lead_time_days BETWEEN 0 AND 365),
  preferred boolean NOT NULL DEFAULT false,
  notes text CHECK (notes IS NULL OR length(notes) <= 400),
  created_by text,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text,
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, item_id, supplier_id),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, supplier_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, purchase_unit) REFERENCES units(tenant_id, code),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
CREATE UNIQUE INDEX item_suppliers_one_preferred ON item_suppliers(tenant_id, item_id) WHERE preferred;
CREATE INDEX item_suppliers_supplier ON item_suppliers(tenant_id, supplier_id);

CREATE FUNCTION check_item_preferred_supplier() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  t text;
  i text;
  links integer;
  preferred_links integer;
BEGIN
  IF TG_OP = 'DELETE' THEN
    t := OLD.tenant_id; i := OLD.item_id;
  ELSE
    t := NEW.tenant_id; i := NEW.item_id;
  END IF;
  SELECT COUNT(*), COUNT(*) FILTER (WHERE preferred) INTO links, preferred_links
  FROM item_suppliers WHERE tenant_id = t AND item_id = i;
  IF links > 0 AND preferred_links <> 1 THEN
    RAISE EXCEPTION 'SKU % needs exactly one preferred supplier', (SELECT sku FROM items WHERE tenant_id = t AND id = i);
  END IF;
  RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER item_suppliers_preferred_check AFTER INSERT OR UPDATE OR DELETE ON item_suppliers
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_item_preferred_supplier();

CREATE FUNCTION protect_item_supplier_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.tenant_id <> OLD.tenant_id OR NEW.item_id <> OLD.item_id OR NEW.supplier_id <> OLD.supplier_id THEN
    RAISE EXCEPTION 'A supplier link keeps its item and supplier; remove it and link the other supplier';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER item_suppliers_identity BEFORE UPDATE ON item_suppliers
  FOR EACH ROW EXECUTE FUNCTION protect_item_supplier_identity();

-- A conversion a link buys in keeps its factor and purchase flag (pack, minimum order and agreed price are per purchase
-- unit, so a changed factor would silently reprice the link).
CREATE FUNCTION protect_purchase_unit_conversion() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE l record;
BEGIN
  IF TG_OP = 'UPDATE' AND NEW.factor = OLD.factor AND NEW.unit_code = OLD.unit_code
     AND (NEW.purchase OR NOT OLD.purchase) THEN
    RETURN NEW;
  END IF;
  SELECT i.sku, p.name INTO l
  FROM item_suppliers s
  JOIN items i ON i.tenant_id = s.tenant_id AND i.id = s.item_id
  JOIN partners p ON p.tenant_id = s.tenant_id AND p.id = s.supplier_id
  WHERE s.tenant_id = OLD.tenant_id AND s.item_id = OLD.item_id AND s.purchase_unit = OLD.unit_code
  ORDER BY p.name LIMIT 1;
  IF FOUND THEN
    RAISE EXCEPTION 'SKU % is bought in % from %; change that supplier link''s purchase unit first',
      l.sku, OLD.unit_code, l.name;
  END IF;
  RETURN CASE TG_OP WHEN 'DELETE' THEN OLD ELSE NEW END;
END $$;
CREATE TRIGGER item_unit_conversions_purchase_links BEFORE UPDATE OR DELETE ON item_unit_conversions
  FOR EACH ROW EXECUTE FUNCTION protect_purchase_unit_conversion();

-- Items that already name a primary supplier (V104) keep it as their preferred link.
INSERT INTO item_suppliers(id, tenant_id, item_id, supplier_id, supplier_item_code, purchase_unit, currency,
                           lead_time_days, preferred)
SELECT gen_random_uuid()::text, i.tenant_id, i.id, i.primary_supplier_id, i.supplier_sku, i.uom,
       CASE WHEN t.currency ~ '^[A-Z]{3}$' THEN t.currency ELSE 'LKR' END, i.lead_time_days, true
FROM items i JOIN tenants t ON t.id = i.tenant_id
WHERE i.primary_supplier_id IS NOT NULL;

INSERT INTO audit_events(id, tenant_id, actor, action, reference, detail, entity_type)
SELECT gen_random_uuid()::text, tenant_id, 'System', 'ITEM_SUPPLIERS_BACKFILLED', 'V111',
       COUNT(*) || ' item(s) with a primary supplier now have it as their preferred supplier link', 'ITEM'
FROM item_suppliers GROUP BY tenant_id;

-- ------------------------------------------------------------------ stock levels per warehouse
-- Base units. reorder_point >= min_qty; a maximum (order up to) or a reorder quantity is required.
CREATE TABLE item_stock_levels (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  item_id text NOT NULL,
  warehouse_id text NOT NULL,
  min_qty numeric(20,6) NOT NULL CHECK (min_qty >= 0),
  reorder_point numeric(20,6) NOT NULL,
  max_qty numeric(20,6),
  reorder_qty numeric(20,6),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL,
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, item_id, warehouse_id),
  CHECK (reorder_point >= min_qty),
  CHECK (max_qty IS NULL OR (max_qty > 0 AND max_qty >= reorder_point)),
  CHECK (reorder_qty IS NULL OR reorder_qty > 0),
  CHECK (max_qty IS NOT NULL OR reorder_qty IS NOT NULL),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX item_stock_levels_warehouse ON item_stock_levels(tenant_id, warehouse_id);

CREATE FUNCTION check_item_stock_level() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE it record;
BEGIN
  SELECT type, sku INTO it FROM items WHERE tenant_id = NEW.tenant_id AND id = NEW.item_id;
  IF NOT item_type_is_stocked(it.type) THEN
    RAISE EXCEPTION 'SKU % is a % item; only stocked items have stock levels', it.sku, item_type_label(it.type);
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER item_stock_levels_stocked BEFORE INSERT OR UPDATE ON item_stock_levels
  FOR EACH ROW EXECUTE FUNCTION check_item_stock_level();

-- An item with warehouse stock levels stays a stocked type.
CREATE FUNCTION protect_item_stock_levels_type() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.type IS DISTINCT FROM OLD.type AND NOT item_type_is_stocked(NEW.type)
     AND EXISTS (SELECT 1 FROM item_stock_levels WHERE tenant_id = OLD.tenant_id AND item_id = OLD.id) THEN
    RAISE EXCEPTION 'Remove the warehouse stock levels of SKU % before making it a % item',
      OLD.sku, item_type_label(NEW.type);
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER item_stock_levels_type_guard BEFORE UPDATE OF type ON items
  FOR EACH ROW EXECUTE FUNCTION protect_item_stock_levels_type();

-- ------------------------------------------------------------------ substitutions and compatibility
-- One-way: substitute_item_id may replace item_id; the reverse needs its own row.
CREATE TABLE item_substitutes (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  item_id text NOT NULL,
  substitute_item_id text NOT NULL,
  priority integer NOT NULL DEFAULT 1 CHECK (priority BETWEEN 1 AND 99),
  notes text CHECK (notes IS NULL OR length(notes) <= 400),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL,
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, item_id, substitute_item_id),
  CHECK (item_id <> substitute_item_id),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, substitute_item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX item_substitutes_substitute ON item_substitutes(tenant_id, substitute_item_id);

-- Either another item (symmetric: one row per pair, whichever side added it) or a free-text model.
CREATE TABLE item_compatibility (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  item_id text NOT NULL,
  compatible_item_id text,
  model text CHECK (model IS NULL OR length(btrim(model)) BETWEEN 1 AND 120),
  notes text CHECK (notes IS NULL OR length(notes) <= 400),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  CHECK ((compatible_item_id IS NULL) <> (model IS NULL)),
  CHECK (compatible_item_id IS NULL OR compatible_item_id <> item_id),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, compatible_item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);
CREATE UNIQUE INDEX item_compatibility_pair ON item_compatibility(
  tenant_id, LEAST(item_id, compatible_item_id), GREATEST(item_id, compatible_item_id))
  WHERE compatible_item_id IS NOT NULL;
CREATE UNIQUE INDEX item_compatibility_model ON item_compatibility(tenant_id, item_id, lower(btrim(model)))
  WHERE model IS NOT NULL;
CREATE INDEX item_compatibility_item ON item_compatibility(tenant_id, item_id);
CREATE INDEX item_compatibility_other ON item_compatibility(tenant_id, compatible_item_id)
  WHERE compatible_item_id IS NOT NULL;
CREATE INDEX item_compatibility_model_search ON item_compatibility(tenant_id, lower(model)) WHERE model IS NOT NULL;

-- ------------------------------------------------------------------ item setup does not fix identity or type
CREATE OR REPLACE FUNCTION item_is_referenced(p_tenant text, p_item text) RETURNS boolean LANGUAGE plpgsql STABLE AS $$
BEGIN
  RETURN item_referenced_outside(p_tenant, p_item,
    ARRAY['items', 'item_unit_conversions', 'item_barcodes', 'item_scale_labels', 'item_kit_components',
          'item_suppliers', 'item_stock_levels', 'item_substitutes', 'item_compatibility',
          'item_lifecycle_events']::regclass[]);
END; $$;

CREATE OR REPLACE FUNCTION item_has_history(p_tenant text, p_item text) RETURNS boolean LANGUAGE plpgsql STABLE AS $$
BEGIN
  RETURN item_referenced_outside(p_tenant, p_item,
    ARRAY['items', 'item_unit_conversions', 'item_barcodes', 'item_scale_labels', 'item_kit_components',
          'pos_price_entries', 'pos_quick_keys', 'item_suppliers', 'item_stock_levels', 'item_substitutes',
          'item_compatibility', 'item_lifecycle_events']::regclass[]);
END; $$;

-- ------------------------------------------------------------------ lifecycle enforcement
CREATE FUNCTION item_lifecycle_label(p_status text) RETURNS text LANGUAGE sql IMMUTABLE AS $$
  SELECT CASE p_status
    WHEN 'PHASE_OUT' THEN 'being phased out'
    ELSE lower(p_status) END
$$;

-- No DISCONTINUED or BLOCKED item on a purchase-order line once the order has left DRAFT (the service checks draft
-- lines, letting an edit keep a line the draft already had; submitting or approving refuses it below).
CREATE FUNCTION check_purchase_line_lifecycle() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE it record;
BEGIN
  IF (SELECT status FROM purchase_orders WHERE tenant_id = NEW.tenant_id AND id = NEW.purchase_order_id) = 'DRAFT' THEN
    RETURN NEW;
  END IF;
  SELECT sku, lifecycle_status INTO it FROM items WHERE tenant_id = NEW.tenant_id AND id = NEW.item_id FOR SHARE;
  IF it.lifecycle_status IN ('DISCONTINUED', 'BLOCKED') THEN
    RAISE EXCEPTION 'SKU % is %; it cannot be put on new purchase orders', it.sku, item_lifecycle_label(it.lifecycle_status);
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER purchase_order_lines_item_lifecycle BEFORE INSERT OR UPDATE OF item_id ON purchase_order_lines
  FOR EACH ROW EXECUTE FUNCTION check_purchase_line_lifecycle();

-- Nor on an order being submitted or approved (a draft written before the item was discontinued). The order's items
-- are share-locked first, so a concurrent lifecycle change waits for this order or is seen by it.
CREATE FUNCTION check_purchase_order_lifecycle() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE l record;
BEGIN
  IF NEW.status IN ('SUBMITTED', 'APPROVED') AND NEW.status IS DISTINCT FROM OLD.status
     AND OLD.status IN ('DRAFT', 'SUBMITTED') THEN
    PERFORM 1 FROM items i
    WHERE i.tenant_id = NEW.tenant_id
      AND i.id IN (SELECT pl.item_id FROM purchase_order_lines pl
                   WHERE pl.tenant_id = NEW.tenant_id AND pl.purchase_order_id = NEW.id)
    ORDER BY i.id FOR SHARE;
    SELECT i.sku, i.lifecycle_status INTO l
    FROM purchase_order_lines pl JOIN items i ON i.tenant_id = pl.tenant_id AND i.id = pl.item_id
    WHERE pl.tenant_id = NEW.tenant_id AND pl.purchase_order_id = NEW.id
      AND i.lifecycle_status IN ('DISCONTINUED', 'BLOCKED')
    ORDER BY pl.line_no LIMIT 1;
    IF FOUND THEN
      RAISE EXCEPTION 'Purchase order % has SKU %, which is %; remove the line before the order is %',
        NEW.number, l.sku, item_lifecycle_label(l.lifecycle_status),
        CASE NEW.status WHEN 'SUBMITTED' THEN 'submitted' ELSE 'approved' END;
    END IF;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER purchase_orders_item_lifecycle BEFORE UPDATE OF status ON purchase_orders
  FOR EACH ROW EXECUTE FUNCTION check_purchase_order_lifecycle();

-- No BLOCKED item on a line of a sales order past DRAFT (the service checks draft lines, confirming and dispatching).
CREATE FUNCTION check_sales_line_sellable() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE it record;
BEGIN
  IF (SELECT status FROM sales_orders WHERE tenant_id = NEW.tenant_id AND id = NEW.sales_order_id) = 'DRAFT' THEN
    RETURN NEW;
  END IF;
  SELECT sku, lifecycle_status INTO it FROM items WHERE tenant_id = NEW.tenant_id AND id = NEW.product_id FOR SHARE;
  IF it.lifecycle_status = 'BLOCKED' THEN
    RAISE EXCEPTION 'SKU % is blocked; it cannot be sold', it.sku;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER sales_order_lines_item_lifecycle BEFORE INSERT OR UPDATE OF product_id ON sales_order_lines
  FOR EACH ROW EXECUTE FUNCTION check_sales_line_sellable();

-- No BLOCKED item on a new point-of-sale line, nor a kit with a blocked component (the till checks the cart first).
CREATE FUNCTION check_pos_line_sellable() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE it record;
BEGIN
  IF NEW.item_id IS NULL THEN
    RETURN NEW;
  END IF;
  SELECT sku, lifecycle_status INTO it FROM items WHERE tenant_id = NEW.tenant_id AND id = NEW.item_id FOR SHARE;
  IF it.lifecycle_status = 'BLOCKED' THEN
    RAISE EXCEPTION 'SKU % is blocked; it cannot be sold', it.sku;
  END IF;
  SELECT c.sku INTO it
  FROM item_kit_components k JOIN items c ON c.tenant_id = k.tenant_id AND c.id = k.component_item_id
  WHERE k.tenant_id = NEW.tenant_id AND k.kit_item_id = NEW.item_id AND c.lifecycle_status = 'BLOCKED'
  ORDER BY k.position LIMIT 1;
  IF FOUND THEN
    RAISE EXCEPTION 'SKU % in kit % is blocked; the kit cannot be sold',
      it.sku, (SELECT sku FROM items WHERE tenant_id = NEW.tenant_id AND id = NEW.item_id);
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_sale_lines_item_lifecycle BEFORE INSERT ON pos_sale_lines
  FOR EACH ROW EXECUTE FUNCTION check_pos_line_sellable();
