-- V122: per-unit barcodes (CakeRBakers). A unit of a serial-tracked product (MB-6b, V112) carries its own barcode,
-- which is its serial number: codes are scanned in one after another, or generated as in-store EAN-13 codes (prefix
-- 29) for the stock that has none yet, and registered on that stock through the V112 registration rows; the till
-- sells each code once (serial_sales_one_open). Unit codes are unique across the workspace's units and product
-- barcodes (checked by the commands under the workspace lock, as V112's serials are per item).
--
-- This migration adds only the label print record:
--
-- * serial_unit_labels: when a unit's label was first and last printed, how many times and by whom. One row per unit
--   that has been printed; reprints update it. It is not the unit's versioned history (serial_unit_events): printing
--   changes neither status nor place. A unit without a row has never had its label printed ("not yet printed").

SET LOCAL lock_timeout = '30s';

CREATE TABLE serial_unit_labels (
  tenant_id text NOT NULL REFERENCES tenants(id),
  unit_id text NOT NULL,
  first_printed_at timestamptz NOT NULL DEFAULT now(),
  last_printed_at timestamptz NOT NULL DEFAULT now(),
  print_count integer NOT NULL DEFAULT 1 CHECK (print_count > 0),
  last_printed_by text NOT NULL,
  PRIMARY KEY (tenant_id, unit_id),
  CONSTRAINT serial_unit_labels_order CHECK (last_printed_at >= first_printed_at),
  FOREIGN KEY (tenant_id, unit_id) REFERENCES serial_units(tenant_id, id),
  FOREIGN KEY (tenant_id, last_printed_by) REFERENCES users(tenant_id, id)
);

-- MB-1c (V120) row-level security: when V120 is applied first, the new table gets its workspace policy here (V120's
-- loop only covered the tables that existed then). Without V120 the table stays as every other table before it.
DO $$
BEGIN
  IF to_regprocedure('app_current_tenant()') IS NOT NULL THEN
    EXECUTE 'ALTER TABLE serial_unit_labels ENABLE ROW LEVEL SECURITY';
    EXECUTE 'ALTER TABLE serial_unit_labels FORCE ROW LEVEL SECURITY';
    EXECUTE 'CREATE POLICY tenant_isolation ON serial_unit_labels'
            ' USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant())';
  END IF;
END $$;
