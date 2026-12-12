-- Store-specific EAN-13 weight labels. Seven prefix digits identify the item,
-- five digits encode weight in the item's base unit, and the last digit is the checksum.
CREATE TABLE item_scale_labels (
    tenant_id text NOT NULL,
    item_id text NOT NULL,
    prefix text NOT NULL CHECK (prefix ~ '^2[0-9]{6}$'),
    unit_code text NOT NULL,
    decimal_places integer NOT NULL CHECK (decimal_places BETWEEN 0 AND 5),
    PRIMARY KEY (tenant_id, item_id),
    UNIQUE (tenant_id, prefix),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
    FOREIGN KEY (tenant_id, unit_code) REFERENCES units(tenant_id, code)
);

-- Scale labels are item setup, like ordinary barcodes. The catalog requires
-- removal before a base unit change, while SKU edits obey the existing document guard.
CREATE OR REPLACE FUNCTION item_is_referenced(p_tenant text, p_item text) RETURNS boolean LANGUAGE plpgsql STABLE AS $$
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
      AND c.conrelid NOT IN ('items'::regclass, 'item_unit_conversions'::regclass,
                            'item_barcodes'::regclass, 'item_scale_labels'::regclass)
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
