-- V112 (MB-6b): serial/IMEI tracking and warranty.
--
-- * Items gain serial settings (serial_tracked, serial_format ANY/IMEI) and warranty terms (months, type).
-- * serial_units: one row per physical unit, unique per workspace + item + serial. A unit has one status and at most
--   one location: IN_STOCK, RESERVED (for a draft transfer), RETURNED and DEFECTIVE sit in a warehouse, SOLD has none,
--   SCRAPPED is final. The status machine, the frozen identity and "every change has its history event" are enforced
--   here, not only in Java.
-- * serial_unit_events: append-only history; seq = the unit's version, so each change has exactly one event.
-- * serial_sales: one row per unit sold at the till; the partial unique index serial_sales_one_open allows one open
--   sale per unit, so two registers can never sell the same serial even when a write bypasses the API.
-- * warranty_registrations: the warranty registered with a sale (terms copied from the item at the sale).
-- * serial_registrations / serial_transfer_units: serials captured on a lot (receipt, opening, output; several partial
--   registrations per lot, never more units than the lot's unregistered stock) and the units assigned to a draft stock
--   transfer.
-- * A unit always belongs to a lot of its item, in that lot's warehouse while it is in the shop (and keeps the lot it
--   was sold from while SOLD), so units and lot balances move together: sales issue the units' own lots, transfers
--   move units with their source lot, returns put units with the lot the stock went back to.
-- * IMEIs are unique across the workspace (serial_units_imei), other serials per item.

SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ item settings
ALTER TABLE items
  ADD COLUMN serial_tracked boolean NOT NULL DEFAULT false,
  ADD COLUMN serial_format text NOT NULL DEFAULT 'ANY' CHECK (serial_format IN ('ANY', 'IMEI')),
  ADD COLUMN warranty_months integer CHECK (warranty_months IS NULL OR warranty_months BETWEEN 1 AND 120),
  ADD COLUMN warranty_type text CHECK (warranty_type IS NULL OR warranty_type IN ('MANUFACTURER', 'SELLER')),
  ADD CONSTRAINT items_warranty_terms_pair CHECK ((warranty_months IS NULL) = (warranty_type IS NULL)),
  ADD CONSTRAINT items_serial_tracked_stocked CHECK (NOT serial_tracked OR item_type_is_stocked(type));

-- ------------------------------------------------------------------ registrations
CREATE TABLE serial_registrations (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  lot_id text NOT NULL,
  item_id text NOT NULL,
  warehouse_id text NOT NULL,
  quantity integer NOT NULL CHECK (quantity BETWEEN 1 AND 500),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, lot_id) REFERENCES lots(tenant_id, id),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX serial_registrations_lot ON serial_registrations(tenant_id, lot_id);
CREATE TRIGGER serial_registrations_immutable BEFORE UPDATE OR DELETE ON serial_registrations
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER serial_registrations_truncate_guard BEFORE TRUNCATE ON serial_registrations
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ units
CREATE TABLE serial_units (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  item_id text NOT NULL,
  serial_no text NOT NULL CHECK (serial_no ~ '^[A-Z0-9._/-]{1,60}$'),
  status text NOT NULL CHECK (status IN ('IN_STOCK', 'RESERVED', 'SOLD', 'RETURNED', 'DEFECTIVE', 'SCRAPPED')),
  warehouse_id text,
  lot_id text NOT NULL,
  -- Copied from the item's serial_format = 'IMEI' (fixed once the item has units): IMEIs are unique per workspace.
  imei boolean NOT NULL DEFAULT false,
  registration_id text NOT NULL,
  reserved_transfer_id text,
  version integer NOT NULL DEFAULT 1 CHECK (version > 0),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, item_id, serial_no),
  CONSTRAINT serial_units_one_location CHECK ((status = 'SOLD') = (warehouse_id IS NULL)),
  CONSTRAINT serial_units_reservation CHECK ((status = 'RESERVED') = (reserved_transfer_id IS NOT NULL)),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses(tenant_id, id),
  FOREIGN KEY (tenant_id, lot_id) REFERENCES lots(tenant_id, id),
  FOREIGN KEY (tenant_id, registration_id) REFERENCES serial_registrations(tenant_id, id),
  FOREIGN KEY (tenant_id, reserved_transfer_id) REFERENCES stock_transfers(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX serial_units_serial ON serial_units(tenant_id, serial_no);
CREATE INDEX serial_units_stock ON serial_units(tenant_id, item_id, warehouse_id, status);
CREATE INDEX serial_units_lot ON serial_units(tenant_id, lot_id, status);
CREATE UNIQUE INDEX serial_units_imei ON serial_units(tenant_id, serial_no) WHERE imei;
CREATE INDEX serial_units_created ON serial_units(tenant_id, created_at DESC, id DESC);
CREATE INDEX serial_units_attention ON serial_units(tenant_id, status) WHERE status IN ('RETURNED', 'DEFECTIVE');

CREATE TABLE serial_unit_events (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  unit_id text NOT NULL,
  seq integer NOT NULL CHECK (seq > 0),
  event text NOT NULL CHECK (event IN ('REGISTERED', 'TRANSFER_RESERVED', 'TRANSFER_RELEASED', 'TRANSFERRED', 'SOLD',
                                       'SALE_VOIDED', 'RETURNED', 'STATUS_CHANGED', 'WARRANTY_CUSTOMER_LINKED')),
  from_status text,
  to_status text NOT NULL,
  warehouse_id text,
  reference text NOT NULL DEFAULT '',
  source_type text,
  source_id text,
  note text NOT NULL DEFAULT '' CHECK (length(note) <= 400),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, unit_id, seq),
  FOREIGN KEY (tenant_id, unit_id) REFERENCES serial_units(tenant_id, id),
  FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);
CREATE TRIGGER serial_unit_events_immutable BEFORE UPDATE OR DELETE ON serial_unit_events
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER serial_unit_events_truncate_guard BEFORE TRUNCATE ON serial_unit_events
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ sales and warranties
CREATE TABLE serial_sales (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  unit_id text NOT NULL,
  pos_sale_id text NOT NULL,
  pos_sale_line_id text NOT NULL,
  customer_id text,
  sold_on date NOT NULL,
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  ended_at timestamptz,
  ended_by text,
  end_reason text CHECK (end_reason IS NULL OR end_reason IN ('RETURNED', 'VOIDED')),
  pos_return_id text,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, pos_sale_line_id, unit_id),
  CONSTRAINT serial_sales_end_shape CHECK (
    (ended_at IS NULL) = (end_reason IS NULL) AND (ended_at IS NULL) = (ended_by IS NULL)
    AND (pos_return_id IS NULL OR ended_at IS NOT NULL)),
  FOREIGN KEY (tenant_id, unit_id) REFERENCES serial_units(tenant_id, id),
  FOREIGN KEY (tenant_id, pos_sale_id) REFERENCES pos_sales(tenant_id, id),
  FOREIGN KEY (tenant_id, pos_sale_line_id) REFERENCES pos_sale_lines(tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, pos_return_id) REFERENCES pos_returns(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, ended_by) REFERENCES users(tenant_id, id)
);
-- Sold once: at most one open sale per unit.
CREATE UNIQUE INDEX serial_sales_one_open ON serial_sales(tenant_id, unit_id) WHERE ended_at IS NULL;
CREATE INDEX serial_sales_sale ON serial_sales(tenant_id, pos_sale_id);

CREATE TABLE warranty_registrations (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  unit_id text NOT NULL,
  serial_sale_id text NOT NULL,
  item_id text NOT NULL,
  warranty_type text NOT NULL CHECK (warranty_type IN ('MANUFACTURER', 'SELLER')),
  months integer NOT NULL CHECK (months BETWEEN 1 AND 120),
  starts_on date NOT NULL,
  ends_on date NOT NULL,
  customer_id text,
  customer_name text CHECK (customer_name IS NULL OR length(btrim(customer_name)) BETWEEN 1 AND 120),
  customer_phone text CHECK (customer_phone IS NULL OR length(btrim(customer_phone)) BETWEEN 3 AND 30),
  status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'VOID')),
  void_reason text CHECK (void_reason IS NULL OR void_reason IN ('RETURNED', 'VOIDED')),
  voided_at timestamptz,
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, serial_sale_id),
  -- The last covered day: the start plus the months, less one day (month ends clamp, as in java.time).
  CONSTRAINT warranty_registrations_period CHECK (ends_on = (starts_on + make_interval(months => months))::date - 1),
  CONSTRAINT warranty_registrations_void_shape CHECK (
    (status = 'VOID') = (void_reason IS NOT NULL) AND (status = 'VOID') = (voided_at IS NOT NULL)),
  FOREIGN KEY (tenant_id, unit_id) REFERENCES serial_units(tenant_id, id),
  FOREIGN KEY (tenant_id, serial_sale_id) REFERENCES serial_sales(tenant_id, id),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX warranty_registrations_unit ON warranty_registrations(tenant_id, unit_id);

-- ------------------------------------------------------------------ transfer assignments
CREATE TABLE serial_transfer_units (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  transfer_id text NOT NULL,
  line_no integer NOT NULL,
  unit_id text NOT NULL,
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, transfer_id, unit_id),
  FOREIGN KEY (tenant_id, transfer_id) REFERENCES stock_transfers(tenant_id, id),
  FOREIGN KEY (tenant_id, transfer_id, line_no) REFERENCES stock_transfer_lines(tenant_id, transfer_id, line_no),
  FOREIGN KEY (tenant_id, unit_id) REFERENCES serial_units(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX serial_transfer_units_unit ON serial_transfer_units(tenant_id, unit_id);

-- ------------------------------------------------------------------ guards
CREATE FUNCTION protect_serial_unit() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Serial % is history and cannot be deleted', OLD.serial_no;
  END IF;
  IF NEW.tenant_id <> OLD.tenant_id OR NEW.id <> OLD.id OR NEW.item_id <> OLD.item_id
     OR NEW.serial_no <> OLD.serial_no OR NEW.registration_id <> OLD.registration_id OR NEW.imei <> OLD.imei
     OR NEW.created_by <> OLD.created_by OR NEW.created_at <> OLD.created_at THEN
    RAISE EXCEPTION 'Serial % keeps its item, serial number and registration', OLD.serial_no;
  END IF;
  IF OLD.status = 'SCRAPPED' THEN
    RAISE EXCEPTION 'Serial % is scrapped; its record is final', OLD.serial_no;
  END IF;
  IF NEW.status <> OLD.status AND NOT (
       (OLD.status = 'IN_STOCK' AND NEW.status IN ('RESERVED', 'SOLD', 'DEFECTIVE', 'SCRAPPED'))
    OR (OLD.status = 'RESERVED' AND NEW.status = 'IN_STOCK')
    OR (OLD.status = 'SOLD' AND NEW.status IN ('RETURNED', 'IN_STOCK'))
    OR (OLD.status = 'RETURNED' AND NEW.status IN ('IN_STOCK', 'DEFECTIVE'))
    OR (OLD.status = 'DEFECTIVE' AND NEW.status IN ('IN_STOCK', 'SCRAPPED'))) THEN
    RAISE EXCEPTION 'Serial % cannot go from % to %', OLD.serial_no, OLD.status, NEW.status;
  END IF;
  -- A unit changes warehouse only by a transfer (RESERVED -> IN_STOCK) or by leaving and coming back from a sale.
  IF NEW.warehouse_id IS DISTINCT FROM OLD.warehouse_id AND NOT (
       (OLD.status = 'RESERVED' AND NEW.status = 'IN_STOCK')
    OR OLD.status = 'SOLD' OR NEW.status = 'SOLD') THEN
    RAISE EXCEPTION 'Serial % moves between warehouses only with a stock transfer', OLD.serial_no;
  END IF;
  -- Likewise its lot: a transfer moves it to the destination lot, a return or void to the lot the stock went back to.
  IF NEW.lot_id <> OLD.lot_id AND NOT ((OLD.status = 'RESERVED' AND NEW.status = 'IN_STOCK') OR OLD.status = 'SOLD') THEN
    RAISE EXCEPTION 'Serial % changes lot only with a stock transfer, return or void', OLD.serial_no;
  END IF;
  IF NEW.status = 'SOLD' AND OLD.status <> 'SOLD' AND NOT EXISTS (
       SELECT 1 FROM serial_sales s WHERE s.tenant_id = NEW.tenant_id AND s.unit_id = NEW.id AND s.ended_at IS NULL) THEN
    RAISE EXCEPTION 'Serial % is sold only with its sale record', OLD.serial_no;
  END IF;
  IF OLD.status = 'SOLD' AND NEW.status <> 'SOLD' AND EXISTS (
       SELECT 1 FROM serial_sales s WHERE s.tenant_id = NEW.tenant_id AND s.unit_id = NEW.id AND s.ended_at IS NULL) THEN
    RAISE EXCEPTION 'Serial % still has an open sale; close it with the return or void', OLD.serial_no;
  END IF;
  NEW.version := OLD.version + 1;
  NEW.updated_at := now();
  RETURN NEW;
END $$;
CREATE TRIGGER serial_unit_guard BEFORE UPDATE OR DELETE ON serial_units
  FOR EACH ROW EXECUTE FUNCTION protect_serial_unit();
CREATE TRIGGER serial_units_truncate_guard BEFORE TRUNCATE ON serial_units
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- A unit's lot is a lot of its item; in the shop the unit is in that lot's warehouse; imei follows the item's format.
CREATE FUNCTION check_serial_unit_place() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM lots l WHERE l.tenant_id = NEW.tenant_id AND l.id = NEW.lot_id AND l.item_id = NEW.item_id
                   AND (NEW.status = 'SOLD' OR l.warehouse_id = NEW.warehouse_id)) THEN
    RAISE EXCEPTION 'Serial % belongs to a lot of its item, in that lot''s warehouse', NEW.serial_no;
  END IF;
  IF TG_OP = 'INSERT' AND NEW.imei IS DISTINCT FROM (SELECT i.serial_format = 'IMEI' FROM items i
                                                    WHERE i.tenant_id = NEW.tenant_id AND i.id = NEW.item_id) THEN
    RAISE EXCEPTION 'Serial % must follow its item''s serial format', NEW.serial_no;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER serial_unit_place BEFORE INSERT OR UPDATE OF lot_id, warehouse_id, status ON serial_units
  FOR EACH ROW EXECUTE FUNCTION check_serial_unit_place();

-- Every version of a unit (insert = 1, each update + 1) has its history event, checked at commit.
CREATE FUNCTION check_serial_unit_event() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM serial_unit_events e
                 WHERE e.tenant_id = NEW.tenant_id AND e.unit_id = NEW.id AND e.seq = NEW.version) THEN
    RAISE EXCEPTION 'Serial % changed without its history event', NEW.serial_no;
  END IF;
  RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER serial_unit_event_recorded AFTER INSERT OR UPDATE ON serial_units
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_serial_unit_event();

CREATE FUNCTION protect_serial_sale() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Serial sales are history and cannot be deleted';
  END IF;
  IF OLD.ended_at IS NOT NULL THEN
    RAISE EXCEPTION 'A closed serial sale is history and cannot change';
  END IF;
  IF NEW.tenant_id <> OLD.tenant_id OR NEW.id <> OLD.id OR NEW.unit_id <> OLD.unit_id
     OR NEW.pos_sale_id <> OLD.pos_sale_id OR NEW.pos_sale_line_id <> OLD.pos_sale_line_id
     OR NEW.customer_id IS DISTINCT FROM OLD.customer_id OR NEW.sold_on <> OLD.sold_on
     OR NEW.created_by <> OLD.created_by OR NEW.created_at <> OLD.created_at THEN
    RAISE EXCEPTION 'A serial sale only closes (return or void); nothing else changes';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER serial_sale_guard BEFORE UPDATE OR DELETE ON serial_sales
  FOR EACH ROW EXECUTE FUNCTION protect_serial_sale();
CREATE TRIGGER serial_sales_truncate_guard BEFORE TRUNCATE ON serial_sales
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

CREATE FUNCTION protect_warranty_registration() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Warranty registrations are history and cannot be deleted';
  END IF;
  IF OLD.status = 'VOID' THEN
    RAISE EXCEPTION 'A void warranty registration cannot change';
  END IF;
  IF NEW.tenant_id <> OLD.tenant_id OR NEW.id <> OLD.id OR NEW.unit_id <> OLD.unit_id
     OR NEW.serial_sale_id <> OLD.serial_sale_id OR NEW.item_id <> OLD.item_id
     OR NEW.warranty_type <> OLD.warranty_type OR NEW.months <> OLD.months OR NEW.starts_on <> OLD.starts_on
     OR NEW.ends_on <> OLD.ends_on OR NEW.created_by <> OLD.created_by OR NEW.created_at <> OLD.created_at THEN
    RAISE EXCEPTION 'A warranty registration keeps its unit, sale and terms';
  END IF;
  IF NEW.status = 'VOID' AND (NEW.customer_id IS DISTINCT FROM OLD.customer_id
       OR NEW.customer_name IS DISTINCT FROM OLD.customer_name
       OR NEW.customer_phone IS DISTINCT FROM OLD.customer_phone) THEN
    RAISE EXCEPTION 'Voiding a warranty registration changes nothing else';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER warranty_registration_guard BEFORE UPDATE OR DELETE ON warranty_registrations
  FOR EACH ROW EXECUTE FUNCTION protect_warranty_registration();
CREATE TRIGGER warranty_registrations_truncate_guard BEFORE TRUNCATE ON warranty_registrations
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- Assignments change only while their transfer is a draft.
CREATE FUNCTION protect_serial_transfer_unit() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE st text;
BEGIN
  IF TG_OP = 'UPDATE' THEN
    RAISE EXCEPTION 'Serial transfer assignments are replaced, not changed';
  ELSIF TG_OP = 'DELETE' THEN
    SELECT status INTO st FROM stock_transfers WHERE tenant_id = OLD.tenant_id AND id = OLD.transfer_id;
  ELSE
    SELECT status INTO st FROM stock_transfers WHERE tenant_id = NEW.tenant_id AND id = NEW.transfer_id;
  END IF;
  IF st IS DISTINCT FROM 'DRAFT' THEN
    RAISE EXCEPTION 'The serials of a % transfer cannot change', lower(st);
  END IF;
  IF TG_OP = 'DELETE' THEN
    RETURN OLD;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER serial_transfer_unit_guard BEFORE INSERT OR UPDATE OR DELETE ON serial_transfer_units
  FOR EACH ROW EXECUTE FUNCTION protect_serial_transfer_unit();
CREATE TRIGGER serial_transfer_units_truncate_guard BEFORE TRUNCATE ON serial_transfer_units
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- Serial settings follow the item: tracking needs a whole count base unit and stays on while units are in the shop or
-- sold (a sold unit can still come back).
CREATE FUNCTION protect_item_serial_settings() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.serial_tracked AND (NOT OLD.serial_tracked OR NEW.uom IS DISTINCT FROM OLD.uom) AND NOT EXISTS (
       SELECT 1 FROM units u WHERE u.tenant_id = NEW.tenant_id AND u.code = NEW.uom AND u.kind = 'COUNT' AND u.decimals = 0) THEN
    RAISE EXCEPTION 'SKU % needs a whole count base unit (such as pcs) to track serial numbers', NEW.sku;
  END IF;
  IF OLD.serial_tracked AND NOT NEW.serial_tracked AND EXISTS (
       SELECT 1 FROM serial_units s WHERE s.tenant_id = OLD.tenant_id AND s.item_id = OLD.id
         AND s.status <> 'SCRAPPED') THEN
    RAISE EXCEPTION 'SKU % has serial-tracked units in stock or sold; tracking stays on', OLD.sku;
  END IF;
  IF NEW.serial_format <> OLD.serial_format AND EXISTS (
       SELECT 1 FROM serial_units s WHERE s.tenant_id = OLD.tenant_id AND s.item_id = OLD.id) THEN
    RAISE EXCEPTION 'SKU % already has serial numbers; its serial format is fixed', OLD.sku;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER item_serial_settings_guard BEFORE UPDATE OF serial_tracked, serial_format, uom ON items
  FOR EACH ROW EXECUTE FUNCTION protect_item_serial_settings();
