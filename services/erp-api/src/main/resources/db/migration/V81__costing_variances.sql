-- V81 (built as V51) costing variance drivers: standard cost versions per item (manufactured roll-ups from an approved BOM revision
-- and routing, purchased standard prices), work-center standard rates and overhead, and the immutable breakdown that
-- an approved version keeps. Variances per manufacturing order are a read model computed from these standards and the
-- existing actual costing (stock ledger material issues, production_actuals conversion, operation time logs): nothing
-- here posts to the ledger or changes manufacturing_orders, production_actuals or the journal.

-- ------------------------------------------------------------------ work-center rates
-- Optional per work center. standard_rate (per hour) overrides machines.hourly_rate for standards (NULL = use the
-- work-center hourly cost). Overhead: NONE, HOUR (overhead_rate rupees per work-center hour) or PERCENT
-- (overhead_rate % of the standard labour/machine cost). Snapshotted into a standard's lines when it is computed.
CREATE TABLE costing_work_center_rates (
  tenant_id text NOT NULL REFERENCES tenants(id),
  machine_id text NOT NULL,
  standard_rate numeric(20,6) CHECK (standard_rate >= 0),
  overhead_basis text NOT NULL DEFAULT 'NONE' CHECK (overhead_basis IN ('NONE', 'HOUR', 'PERCENT')),
  overhead_rate numeric(20,6) NOT NULL DEFAULT 0 CHECK (overhead_rate >= 0),
  updated_by text NOT NULL,
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, machine_id),
  FOREIGN KEY (tenant_id, machine_id) REFERENCES machines(tenant_id, id),
  FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id),
  CHECK (overhead_basis <> 'NONE' OR overhead_rate = 0),
  CHECK (overhead_basis <> 'PERCENT' OR overhead_rate <= 1000)
);

-- ------------------------------------------------------------------ standard cost versions
-- DRAFT -> APPROVED -> SUPERSEDED (a later approval of the same item), or DRAFT -> CANCELLED. Per good unit of the
-- item, in the item's base unit: material_cost + labour_cost (labour/machine) + overhead_cost = unit_cost.
-- MANUFACTURED: computed from bom_id (approved revision of the item) and routing_id (approved routing of the item,
-- optional), lot_size (good units per standard lot; setup is spread over it) and scrap_pct (expected output scrap,
-- on top of the BOM yield). PURCHASED: unit_cost is the standard price (entered, or proposed from the last approved
-- purchase price or the current average) and has no lines. The version in effect on a date is the APPROVED or
-- SUPERSEDED version of the item with the latest effective_from on or before it (latest approval on a tie).
CREATE TABLE standard_cost_versions (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  item_id text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('MANUFACTURED', 'PURCHASED')),
  status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'APPROVED', 'SUPERSEDED', 'CANCELLED')),
  effective_from date NOT NULL,
  bom_id text,
  bom_revision text,
  routing_id text,
  routing_revision text,
  lot_size numeric(20,6) CHECK (lot_size > 0),
  scrap_pct numeric(9,6) NOT NULL DEFAULT 0 CHECK (scrap_pct >= 0 AND scrap_pct < 100),
  price_source text CHECK (price_source IN ('MANUAL', 'LAST_PURCHASE', 'AVERAGE')),
  material_cost numeric(28,12) NOT NULL DEFAULT 0 CHECK (material_cost >= 0),
  labour_cost numeric(28,12) NOT NULL DEFAULT 0 CHECK (labour_cost >= 0),
  overhead_cost numeric(28,12) NOT NULL DEFAULT 0 CHECK (overhead_cost >= 0),
  unit_cost numeric(28,12) NOT NULL DEFAULT 0 CHECK (unit_cost >= 0),
  warnings jsonb NOT NULL DEFAULT '[]'::jsonb,
  notes text NOT NULL DEFAULT '' CHECK (length(notes) <= 2000),
  computed_at timestamptz NOT NULL DEFAULT now(),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL,
  updated_at timestamptz NOT NULL DEFAULT now(),
  approved_by text,
  approved_at timestamptz,
  superseded_by text,
  superseded_at timestamptz,
  cancelled_by text,
  cancelled_at timestamptz,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, bom_id) REFERENCES boms(tenant_id, id),
  FOREIGN KEY (tenant_id, routing_id) REFERENCES routings(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, approved_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, cancelled_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, superseded_by) REFERENCES standard_cost_versions(tenant_id, id),
  CHECK (kind <> 'MANUFACTURED' OR (bom_id IS NOT NULL AND lot_size IS NOT NULL AND price_source IS NULL)),
  CHECK (kind <> 'PURCHASED' OR (bom_id IS NULL AND routing_id IS NULL AND lot_size IS NULL AND scrap_pct = 0
                                 AND price_source IS NOT NULL)),
  CHECK ((status IN ('APPROVED', 'SUPERSEDED')) = (approved_at IS NOT NULL AND approved_by IS NOT NULL)),
  CHECK ((status = 'SUPERSEDED') = (superseded_at IS NOT NULL AND superseded_by IS NOT NULL)),
  CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL AND cancelled_by IS NOT NULL))
);
CREATE UNIQUE INDEX standard_cost_versions_one_draft ON standard_cost_versions(tenant_id, item_id) WHERE status = 'DRAFT';
CREATE INDEX standard_cost_versions_effective
  ON standard_cost_versions(tenant_id, item_id, effective_from DESC, approved_at DESC)
  WHERE status IN ('APPROVED', 'SUPERSEDED');
CREATE INDEX standard_cost_versions_list ON standard_cost_versions(tenant_id, created_at DESC, id DESC);
CREATE INDEX standard_cost_versions_status ON standard_cost_versions(tenant_id, status, created_at DESC);

-- The breakdown, per gross or good unit as documented per column. MATERIAL: quantity = component base units per gross
-- unit of output (BOM line / (output x yield)), price = the component's standard price on effective_from
-- (price_source STANDARD: its approved version source_version_id; ROLLUP: rolled up from its own approved BOM and
-- routing because it has no approved standard; ITEM_STANDARD: the item master standard cost). SETUP: minutes per
-- standard lot. RUN: minutes per gross unit. rate = standard labour/machine rate per hour, overhead_per_hour = the
-- effective overhead per work-center hour (HOUR basis: the rate; PERCENT: rate x percent / 100). cost_per_unit and
-- overhead_per_unit are the line's share of the version's unit cost per good unit.
CREATE TABLE standard_cost_lines (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  version_id text NOT NULL,
  line_no integer NOT NULL CHECK (line_no > 0),
  element text NOT NULL CHECK (element IN ('MATERIAL', 'SETUP', 'RUN')),
  item_id text,
  quantity numeric(28,12) CHECK (quantity >= 0),
  price numeric(28,12) CHECK (price >= 0),
  price_source text CHECK (price_source IN ('STANDARD', 'ROLLUP', 'ITEM_STANDARD')),
  source_version_id text,
  operation_seq integer,
  operation_name text,
  machine_id text,
  minutes numeric(28,12) CHECK (minutes >= 0),
  rate numeric(20,6) CHECK (rate >= 0),
  overhead_basis text CHECK (overhead_basis IN ('NONE', 'HOUR', 'PERCENT')),
  overhead_rate numeric(20,6) CHECK (overhead_rate >= 0),
  overhead_per_hour numeric(28,12) CHECK (overhead_per_hour >= 0),
  cost_per_unit numeric(28,12) NOT NULL DEFAULT 0 CHECK (cost_per_unit >= 0),
  overhead_per_unit numeric(28,12) NOT NULL DEFAULT 0 CHECK (overhead_per_unit >= 0),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, version_id, line_no),
  FOREIGN KEY (tenant_id, version_id) REFERENCES standard_cost_versions(tenant_id, id),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, machine_id) REFERENCES machines(tenant_id, id),
  FOREIGN KEY (tenant_id, source_version_id) REFERENCES standard_cost_versions(tenant_id, id),
  CHECK (element <> 'MATERIAL' OR (item_id IS NOT NULL AND quantity IS NOT NULL AND price IS NOT NULL
                                   AND price_source IS NOT NULL AND machine_id IS NULL)),
  CHECK (element = 'MATERIAL' OR (item_id IS NULL AND machine_id IS NOT NULL AND operation_seq IS NOT NULL
                                  AND minutes IS NOT NULL AND rate IS NOT NULL AND overhead_per_hour IS NOT NULL))
);
CREATE INDEX standard_cost_lines_version ON standard_cost_lines(tenant_id, version_id, line_no);
CREATE INDEX standard_cost_lines_item ON standard_cost_lines(tenant_id, item_id) WHERE item_id IS NOT NULL;

-- Versions are never deleted. A DRAFT may change freely (recomputed); an APPROVED version only becomes SUPERSEDED
-- (superseded_by/at, every other column unchanged); SUPERSEDED and CANCELLED versions are frozen.
CREATE FUNCTION protect_standard_cost_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Standard cost versions are never deleted; cancel a draft instead';
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.item_id <> OLD.item_id OR NEW.kind <> OLD.kind
     OR NEW.number <> OLD.number OR NEW.created_at <> OLD.created_at OR NEW.created_by <> OLD.created_by THEN
    RAISE EXCEPTION 'A standard cost version keeps its identity';
  END IF;
  IF OLD.status IN ('SUPERSEDED', 'CANCELLED') THEN
    RAISE EXCEPTION 'Standard cost version % is % and cannot change', OLD.number, lower(OLD.status);
  END IF;
  IF OLD.status = 'APPROVED' THEN
    IF NEW.status <> 'SUPERSEDED'
       OR (to_jsonb(NEW) - ARRAY['status', 'superseded_by', 'superseded_at'])
          <> (to_jsonb(OLD) - ARRAY['status', 'superseded_by', 'superseded_at']) THEN
      RAISE EXCEPTION 'Approved standard cost % is immutable; create a new version instead', OLD.number;
    END IF;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER standard_cost_version_guard BEFORE UPDATE OR DELETE ON standard_cost_versions
  FOR EACH ROW EXECUTE FUNCTION protect_standard_cost_version();

-- Lines change only while their version is a DRAFT.
CREATE FUNCTION protect_standard_cost_line() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_status text;
BEGIN
  SELECT status INTO v_status FROM standard_cost_versions
   WHERE tenant_id = COALESCE(NEW.tenant_id, OLD.tenant_id) AND id = COALESCE(NEW.version_id, OLD.version_id);
  IF v_status IS DISTINCT FROM 'DRAFT' THEN
    RAISE EXCEPTION 'The breakdown of an approved standard cost is immutable';
  END IF;
  IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER standard_cost_lines_guard BEFORE INSERT OR UPDATE OR DELETE ON standard_cost_lines
  FOR EACH ROW EXECUTE FUNCTION protect_standard_cost_line();

-- Variance read model: material issues of an order are read by (tenant, reference, reason); the output history by order.
CREATE INDEX IF NOT EXISTS stock_ledger_reference_reason ON stock_ledger(tenant_id, reference, reason);
CREATE INDEX IF NOT EXISTS production_actuals_order_created ON production_actuals(tenant_id, order_id, created_at);
