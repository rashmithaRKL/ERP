-- V104 (Bakery POS phase 2, product slice; MB-6a): retail item types, retail catalogue fields and kits.
--
-- * Item types TRADING_GOOD, CONSUMABLE, SERVICE, NON_STOCK, DIGITAL, KIT and MADE_TO_ORDER next to the manufacturing
--   types. Every existing item keeps its type; the backfill of the new columns is recorded in the audit trail.
-- * Only stocked types hold lots (and so stock movements, counts and cost of goods sold). SERVICE, NON_STOCK, DIGITAL
--   and MADE_TO_ORDER never do; a KIT moves the stock of its components (item_kit_components).
-- * Retail fields: brand, primary supplier and supplier SKU, storage condition, reorder point and the availability
--   flags sold at the till and purchasable. Sub-categories stay the V4 category hierarchy (a category with a parent).
-- * An item's type may change until it has stock, documents or postings; prices, quick keys, barcodes, unit
--   conversions, scale labels and kit lists are item setup and do not fix it.

-- ------------------------------------------------------------------ type rules
CREATE FUNCTION item_type_is_stocked(p_type text) RETURNS boolean LANGUAGE sql IMMUTABLE AS $$
  SELECT p_type IS NOT NULL AND p_type NOT IN ('SERVICE', 'NON_STOCK', 'DIGITAL', 'KIT', 'MADE_TO_ORDER')
$$;

-- A till sale or return of the type moves stock: stocked types, and kits through their components.
CREATE FUNCTION item_type_moves_stock(p_type text) RETURNS boolean LANGUAGE sql IMMUTABLE AS $$
  SELECT item_type_is_stocked(p_type) OR p_type = 'KIT'
$$;

CREATE FUNCTION item_type_label(p_type text) RETURNS text LANGUAGE sql IMMUTABLE AS $$
  SELECT CASE p_type
    WHEN 'NON_STOCK' THEN 'non-stock'
    WHEN 'MADE_TO_ORDER' THEN 'made-to-order'
    WHEN 'SEMI_FINISHED' THEN 'semi-finished'
    ELSE lower(replace(p_type, '_', ' ')) END
$$;

ALTER TABLE items DROP CONSTRAINT items_type_check;
ALTER TABLE items ADD CONSTRAINT items_type_check
  CHECK (type IN ('RAW_MATERIAL', 'SEMI_FINISHED', 'FINISHED_GOOD', 'PACKAGING', 'SPARE_PART', 'TRADING_GOOD',
                  'CONSUMABLE', 'SERVICE', 'NON_STOCK', 'DIGITAL', 'KIT', 'MADE_TO_ORDER'));
ALTER TABLE item_templates DROP CONSTRAINT item_templates_type_check;
ALTER TABLE item_templates ADD CONSTRAINT item_templates_type_check
  CHECK (type IN ('RAW_MATERIAL', 'SEMI_FINISHED', 'FINISHED_GOOD', 'PACKAGING', 'SPARE_PART', 'TRADING_GOOD',
                  'CONSUMABLE', 'SERVICE', 'NON_STOCK', 'DIGITAL', 'KIT', 'MADE_TO_ORDER'));

-- ------------------------------------------------------------------ retail catalogue fields
-- reorder_level stays the minimum (safety stock), reorder_qty the reorder quantity; reorder_point is the level at
-- which to reorder (NULL: at the minimum). Non-stocked types keep no planning levels.
ALTER TABLE items
  ADD COLUMN brand text CHECK (brand IS NULL OR length(btrim(brand)) BETWEEN 1 AND 80),
  ADD COLUMN primary_supplier_id text,
  ADD COLUMN supplier_sku text CHECK (supplier_sku IS NULL OR length(btrim(supplier_sku)) BETWEEN 1 AND 60),
  ADD COLUMN storage_condition text NOT NULL DEFAULT 'AMBIENT'
    CHECK (storage_condition IN ('AMBIENT', 'CHILLED', 'FROZEN')),
  ADD COLUMN reorder_point numeric(20,6),
  ADD COLUMN sold_at_pos boolean NOT NULL DEFAULT true,
  ADD COLUMN purchasable boolean NOT NULL DEFAULT true,
  ADD CONSTRAINT items_primary_supplier_fk FOREIGN KEY (tenant_id, primary_supplier_id) REFERENCES partners(tenant_id, id),
  ADD CONSTRAINT items_supplier_sku_needs_supplier CHECK (supplier_sku IS NULL OR primary_supplier_id IS NOT NULL),
  ADD CONSTRAINT items_reorder_point_check CHECK (reorder_point IS NULL OR reorder_point >= reorder_level),
  ADD CONSTRAINT items_unstocked_no_planning CHECK (
    item_type_is_stocked(type) OR (reorder_level = 0 AND reorder_qty = 0 AND reorder_point IS NULL));

CREATE INDEX items_brand ON items(tenant_id, lower(brand)) WHERE brand IS NOT NULL;
CREATE INDEX items_primary_supplier ON items(tenant_id, primary_supplier_id) WHERE primary_supplier_id IS NOT NULL;

-- ------------------------------------------------------------------ backfill
-- Existing types keep their meaning (every one of them is stocked). The new columns take their defaults: ambient
-- storage, sold at the till (the till sells any priced item today) and purchasable, except finished goods, which
-- purchase orders already refuse. One audit event per workspace records it.
UPDATE items SET purchasable = false WHERE type = 'FINISHED_GOOD';
ALTER TABLE items ADD CONSTRAINT items_never_purchased
  CHECK (NOT purchasable OR type NOT IN ('FINISHED_GOOD', 'KIT', 'MADE_TO_ORDER'));

-- Finished goods and made-to-order items are produced and kits assembled, never purchased: rows written without the
-- flag (seeds, imports, variants) take false for these types; the item commands refuse an explicit true.
CREATE FUNCTION default_item_purchasable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.type IN ('FINISHED_GOOD', 'KIT', 'MADE_TO_ORDER') THEN
    NEW.purchasable := false;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER items_purchasable_by_type BEFORE INSERT OR UPDATE OF type ON items
  FOR EACH ROW EXECUTE FUNCTION default_item_purchasable();

INSERT INTO audit_events(id, tenant_id, actor, action, reference, detail, entity_type)
SELECT gen_random_uuid()::text, c.tenant_id, 'System', 'ITEM_TYPES_BACKFILLED', 'V104',
       'Every item keeps its type (' || string_agg(c.n || ' ' || item_type_label(c.type), ', ' ORDER BY c.type)
       || '); new retail fields set to ambient storage, sold at the till and purchasable, except '
       || COALESCE(SUM(c.n) FILTER (WHERE c.type = 'FINISHED_GOOD'), 0)
       || ' finished goods, which are not purchasable',
       'ITEM'
FROM (SELECT tenant_id, type, COUNT(*) AS n FROM items GROUP BY tenant_id, type) c
GROUP BY c.tenant_id;

-- ------------------------------------------------------------------ kits
-- quantity: base units of the component in one base unit of the kit. Components are stocked items, so a kit never
-- contains a kit (no nesting, no loops).
CREATE TABLE item_kit_components (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  kit_item_id text NOT NULL,
  component_item_id text NOT NULL,
  position integer NOT NULL CHECK (position BETWEEN 1 AND 30),
  quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, kit_item_id, component_item_id),
  UNIQUE (tenant_id, kit_item_id, position),
  CHECK (kit_item_id <> component_item_id),
  FOREIGN KEY (tenant_id, kit_item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, component_item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX item_kit_components_component ON item_kit_components(tenant_id, component_item_id);

CREATE FUNCTION check_item_kit_component() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  kit record;
  part record;
BEGIN
  SELECT type, sku INTO kit FROM items WHERE tenant_id = NEW.tenant_id AND id = NEW.kit_item_id;
  SELECT type, sku INTO part FROM items WHERE tenant_id = NEW.tenant_id AND id = NEW.component_item_id;
  IF kit.type IS DISTINCT FROM 'KIT' THEN
    RAISE EXCEPTION 'Only kit items have components; SKU % is a % item', kit.sku, item_type_label(kit.type);
  END IF;
  IF NOT item_type_is_stocked(part.type) THEN
    RAISE EXCEPTION 'Kit components are stocked items; SKU % is a % item', part.sku, item_type_label(part.type);
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER item_kit_component_check BEFORE INSERT OR UPDATE ON item_kit_components
  FOR EACH ROW EXECUTE FUNCTION check_item_kit_component();

-- ------------------------------------------------------------------ item guards
-- Item setup (conversions, barcodes, scale labels, kit lists) does not fix an item's SKU or base unit.
CREATE FUNCTION item_referenced_outside(p_tenant text, p_item text, p_setup regclass[]) RETURNS boolean
LANGUAGE plpgsql STABLE AS $$
DECLARE r record; hit boolean;
BEGIN
  FOR r IN
    SELECT c.conrelid::regclass::text AS rel, att.attname AS col,
           EXISTS (SELECT 1 FROM pg_attribute t
                   WHERE t.attrelid = c.conrelid AND t.attname = 'tenant_id' AND NOT t.attisdropped) AS scoped
    FROM pg_constraint c
    CROSS JOIN LATERAL unnest(c.conkey, c.confkey) AS k(src, dst)
    JOIN pg_attribute att ON att.attrelid = c.conrelid AND att.attnum = k.src
    JOIN pg_attribute ref ON ref.attrelid = c.confrelid AND ref.attnum = k.dst
    WHERE c.contype = 'f' AND c.confrelid = 'items'::regclass AND ref.attname = 'id'
      AND c.conrelid <> ALL (p_setup)
  LOOP
    IF r.scoped THEN
      EXECUTE format('SELECT EXISTS (SELECT 1 FROM %s WHERE tenant_id = $1 AND %I = $2)', r.rel, r.col)
        INTO hit USING p_tenant, p_item;
    ELSE
      EXECUTE format('SELECT EXISTS (SELECT 1 FROM %s WHERE %I = $1)', r.rel, r.col) INTO hit USING p_item;
    END IF;
    IF hit THEN RETURN true; END IF;
  END LOOP;
  RETURN false;
END; $$;

CREATE OR REPLACE FUNCTION item_is_referenced(p_tenant text, p_item text) RETURNS boolean LANGUAGE plpgsql STABLE AS $$
BEGIN
  RETURN item_referenced_outside(p_tenant, p_item,
    ARRAY['items', 'item_unit_conversions', 'item_barcodes', 'item_scale_labels', 'item_kit_components']::regclass[]);
END; $$;

-- The type is fixed by stock, documents and postings; till prices and quick keys are setup too.
CREATE FUNCTION item_has_history(p_tenant text, p_item text) RETURNS boolean LANGUAGE plpgsql STABLE AS $$
BEGIN
  RETURN item_referenced_outside(p_tenant, p_item,
    ARRAY['items', 'item_unit_conversions', 'item_barcodes', 'item_scale_labels', 'item_kit_components',
          'pos_price_entries', 'pos_quick_keys']::regclass[]);
END; $$;

CREATE OR REPLACE FUNCTION protect_item_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.tenant_id <> OLD.tenant_id OR NEW.id <> OLD.id THEN
    RAISE EXCEPTION 'Item identity is immutable';
  END IF;
  IF NEW.uom <> OLD.uom
     AND EXISTS (SELECT 1 FROM stock_ledger WHERE tenant_id = OLD.tenant_id AND item_id = OLD.id) THEN
    RAISE EXCEPTION 'An item''s base unit cannot change after stock movements';
  END IF;
  IF (NEW.sku <> OLD.sku OR NEW.uom <> OLD.uom) AND item_is_referenced(OLD.tenant_id, OLD.id) THEN
    RAISE EXCEPTION 'SKU, base unit and type are fixed once an item has stock or document references';
  END IF;
  IF NEW.type <> OLD.type AND item_has_history(OLD.tenant_id, OLD.id) THEN
    RAISE EXCEPTION 'SKU % keeps its type: it already has stock, documents or postings', OLD.sku;
  END IF;
  RETURN NEW;
END; $$;

-- A kit with components keeps its type and base unit; a component stays stocked and keeps its base unit.
CREATE FUNCTION protect_item_kit_shape() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.type IS DISTINCT FROM OLD.type OR NEW.uom IS DISTINCT FROM OLD.uom THEN
    IF EXISTS (SELECT 1 FROM item_kit_components WHERE tenant_id = OLD.tenant_id AND kit_item_id = OLD.id) THEN
      RAISE EXCEPTION 'Remove the components of kit % before changing its type or base unit', OLD.sku;
    END IF;
    IF (NEW.uom IS DISTINCT FROM OLD.uom OR NOT item_type_is_stocked(NEW.type))
       AND EXISTS (SELECT 1 FROM item_kit_components WHERE tenant_id = OLD.tenant_id AND component_item_id = OLD.id) THEN
      RAISE EXCEPTION 'SKU % is a kit component; remove it from its kits first', OLD.sku;
    END IF;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER item_kit_shape_guard BEFORE UPDATE OF type, uom ON items
  FOR EACH ROW EXECUTE FUNCTION protect_item_kit_shape();

-- ------------------------------------------------------------------ stock only for stocked types
CREATE FUNCTION check_lot_item_stocked() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE it record;
BEGIN
  SELECT type, sku INTO it FROM items WHERE tenant_id = NEW.tenant_id AND id = NEW.item_id;
  IF FOUND AND NOT item_type_is_stocked(it.type) THEN
    RAISE EXCEPTION 'SKU % is a % item; it has no lots, stock movements or counts', it.sku, item_type_label(it.type);
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER lots_stocked_item BEFORE INSERT OR UPDATE OF item_id ON lots
  FOR EACH ROW EXECUTE FUNCTION check_lot_item_stocked();

-- A receipt line issues lots of its own item, or of stocked components for a kit; other types issue nothing.
CREATE FUNCTION check_pos_sale_line_lot() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  line_item record;
  lot_item text;
BEGIN
  SELECT i.id, i.type, i.sku INTO line_item
  FROM pos_sale_lines l JOIN items i ON i.tenant_id = l.tenant_id AND i.id = l.item_id
  WHERE l.tenant_id = NEW.tenant_id AND l.id = NEW.sale_line_id;
  SELECT item_id INTO lot_item FROM lots WHERE tenant_id = NEW.tenant_id AND id = NEW.lot_id;
  IF line_item.type = 'KIT' THEN
    IF lot_item = line_item.id THEN
      RAISE EXCEPTION 'Kit % issues its components, not itself', line_item.sku;
    END IF;
  ELSIF NOT item_type_is_stocked(line_item.type) OR lot_item IS DISTINCT FROM line_item.id THEN
    RAISE EXCEPTION 'Receipt line of SKU % cannot issue this lot', line_item.sku;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_sale_line_lot_item BEFORE INSERT ON pos_sale_line_lots
  FOR EACH ROW EXECUTE FUNCTION check_pos_sale_line_lot();

-- A returned item line restocks exactly when its type moves stock (charges never do).
DO $$
DECLARE c text;
BEGIN
  SELECT conname INTO c FROM pg_constraint
  WHERE conrelid = 'pos_return_lines'::regclass AND contype = 'c'
    AND pg_get_constraintdef(oid) LIKE '%CHARGE%' AND pg_get_constraintdef(oid) LIKE '%restock%';
  EXECUTE format('ALTER TABLE pos_return_lines DROP CONSTRAINT %I', c);
END $$;
ALTER TABLE pos_return_lines ADD CONSTRAINT pos_return_lines_charge_no_restock
  CHECK (kind = 'ITEM' OR restock = 'NONE');

CREATE FUNCTION check_pos_return_line_restock() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE it record;
BEGIN
  IF NEW.kind = 'ITEM' THEN
    SELECT type, sku INTO it FROM items WHERE tenant_id = NEW.tenant_id AND id = NEW.item_id;
    IF (NEW.restock = 'NONE') = item_type_moves_stock(it.type) THEN
      RAISE EXCEPTION 'A returned % item (SKU %) cannot be restocked as %',
        item_type_label(it.type), it.sku, NEW.restock;
    END IF;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_return_line_restock BEFORE INSERT ON pos_return_lines
  FOR EACH ROW EXECUTE FUNCTION check_pos_return_line_restock();
