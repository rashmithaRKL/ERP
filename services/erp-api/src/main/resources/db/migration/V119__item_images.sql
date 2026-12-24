-- MB-6g (interim): one product photo per item, kept in the database until the MB-4a file store exists. MB-6g on
-- MB-4a/MB-4b moves the bytes into the store and keeps this row as the item's reference to them.
--
-- A removed photo keeps its row with the image columns cleared, so the version only ever grows: the web asks for
-- /api/items/{id}/image?v=<version>, and an older version never names a newer picture in a browser cache.
CREATE TABLE item_images (
    tenant_id text NOT NULL,
    item_id text NOT NULL,
    version integer NOT NULL DEFAULT 1 CHECK (version > 0),
    content_type text CHECK (content_type IN ('image/jpeg', 'image/png', 'image/webp')),
    image bytea CHECK (octet_length(image) BETWEEN 1 AND 307200),
    thumbnail_type text CHECK (thumbnail_type IN ('image/jpeg', 'image/png', 'image/webp')),
    thumbnail bytea CHECK (octet_length(thumbnail) BETWEEN 1 AND 307200),
    width integer CHECK (width > 0),
    height integer CHECK (height > 0),
    sha256 text CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    created_by text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, item_id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
    CONSTRAINT item_images_present CHECK (
        (image IS NULL) = (content_type IS NULL)
        AND (image IS NULL) = (thumbnail IS NULL)
        AND (image IS NULL) = (thumbnail_type IS NULL)
        AND (image IS NULL) = (sha256 IS NULL))
);

-- A photo is item setup, like a barcode or a scale label: it locks neither the SKU, the base unit nor the type, and it
-- is no history that keeps an item from being changed.
CREATE OR REPLACE FUNCTION item_is_referenced(p_tenant text, p_item text) RETURNS boolean LANGUAGE plpgsql STABLE AS $$
BEGIN
  RETURN item_referenced_outside(p_tenant, p_item,
    ARRAY['items', 'item_unit_conversions', 'item_barcodes', 'item_scale_labels', 'item_kit_components',
          'item_suppliers', 'item_stock_levels', 'item_substitutes', 'item_compatibility',
          'item_lifecycle_events', 'item_images']::regclass[]);
END; $$;

CREATE OR REPLACE FUNCTION item_has_history(p_tenant text, p_item text) RETURNS boolean LANGUAGE plpgsql STABLE AS $$
BEGIN
  RETURN item_referenced_outside(p_tenant, p_item,
    ARRAY['items', 'item_unit_conversions', 'item_barcodes', 'item_scale_labels', 'item_kit_components',
          'pos_price_entries', 'pos_quick_keys', 'item_suppliers', 'item_stock_levels', 'item_substitutes',
          'item_compatibility', 'item_lifecycle_events', 'item_images']::regclass[]);
END; $$;
