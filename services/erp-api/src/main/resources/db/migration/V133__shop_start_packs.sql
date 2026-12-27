-- V133 (D15): industry start packs for Sri Lankan shops (bakery and cake shop, grocery and mini-market, pharmacy,
-- phone and electronics shop). They are V83 industry packages of format version 2: the same preview, idempotent apply,
-- history and audit, with new sections (till prices and quick keys, reorder rules, the first till with its receipt
-- texts, expiry alert windows, the opt-in Sri Lanka VAT and SSCL codes, and the shop profile).
--
-- * industry_package_objects: the new sections and object kinds, and `sample` (a sample product the owner removes
--   from the Shop type screen in one click; removing deactivates it and ends its till prices, nothing is deleted).
-- * shop_profiles: one row per workspace that applied a start pack: its shop type, the shop pages switched on, the
--   Business overview cards, the receipt template and the team roles. Without a row every page and card is shown, as
--   before V133. Written by the first apply; later applies never change it (the owner switches pages on the screen).
-- * item_sale_controls: prescription items and items sold without a cashier discount (a discount on such a line needs
--   a manager's override at the till).

SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ package objects
ALTER TABLE industry_package_objects DROP CONSTRAINT industry_package_objects_section_check;
ALTER TABLE industry_package_objects ADD CONSTRAINT industry_package_objects_section_check
  CHECK (section IN ('UNITS','CATEGORIES','TAXES','ITEMS','PRICES','REORDER_RULES','TILL','EXPIRY_ALERTS',
                     'WORK_CENTERS','REASON_CODES','BOMS','ROUTINGS','QUALITY_PLANS','MAINTENANCE_PLANS','ACCOUNTS',
                     'APPROVAL_POLICIES','SHOP_PROFILE'));
ALTER TABLE industry_package_objects DROP CONSTRAINT industry_package_objects_object_kind_check;
ALTER TABLE industry_package_objects ADD CONSTRAINT industry_package_objects_object_kind_check
  CHECK (object_kind IN ('UNIT','ITEM_CATEGORY','ITEM','WORK_CENTER','DEFECT_CODE','BOM','ROUTING','INSPECTION_PLAN',
                         'MAINTENANCE_PLAN','GL_ACCOUNT','APPROVAL_POLICY','TAX_REGIME','POS_PRICE','REORDER_RULE',
                         'POS_REGISTER','EXPIRY_ALERT','SHOP_PROFILE'));
ALTER TABLE industry_package_objects ADD COLUMN sample boolean NOT NULL DEFAULT false;
ALTER TABLE industry_package_objects ADD CONSTRAINT industry_package_objects_sample_items
  CHECK (NOT sample OR object_kind = 'ITEM');
CREATE INDEX industry_package_objects_samples ON industry_package_objects(tenant_id, object_id) WHERE sample;

-- ------------------------------------------------------------------ shop profile
CREATE TABLE shop_profiles (
  tenant_id text PRIMARY KEY REFERENCES tenants(id),
  shop_type text NOT NULL CHECK (shop_type ~ '^[A-Z][A-Z_]{1,29}$'),
  package_code text NOT NULL CHECK (package_code ~ '^[a-z][a-z0-9-]{1,39}$'),
  package_version text NOT NULL CHECK (package_version ~ '^[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4}$'),
  package_name text NOT NULL CHECK (length(btrim(package_name)) BETWEEN 1 AND 120),
  application_id text NOT NULL,
  -- The shop pages switched on (platform.ShopFeatures); the others are hidden from the navigation.
  features text[] NOT NULL DEFAULT '{}',
  -- The Business overview cards, in display order.
  overview_cards text[] NOT NULL DEFAULT '{}',
  receipt_header text NOT NULL DEFAULT '' CHECK (length(receipt_header) <= 400),
  receipt_footer text NOT NULL DEFAULT '' CHECK (length(receipt_footer) <= 400),
  -- [{key, label, role, description}]: the shop's names for the built-in roles it uses.
  roles jsonb NOT NULL DEFAULT '[]'::jsonb CHECK (jsonb_typeof(roles) = 'array'),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL,
  updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (tenant_id, application_id) REFERENCES industry_package_applications(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
ALTER TABLE shop_profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE shop_profiles FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON shop_profiles
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ item sale controls
CREATE TABLE item_sale_controls (
  tenant_id text NOT NULL REFERENCES tenants(id),
  item_id text NOT NULL,
  -- Shown at the till: the cashier checks the prescription before selling.
  prescription_required boolean NOT NULL DEFAULT false,
  -- The till treats the item's discount limit as 0 %: any cashier discount on it needs a manager's override.
  no_discount boolean NOT NULL DEFAULT false,
  updated_by text NOT NULL,
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, item_id),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
ALTER TABLE item_sale_controls ENABLE ROW LEVEL SECURITY;
ALTER TABLE item_sale_controls FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON item_sale_controls
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
