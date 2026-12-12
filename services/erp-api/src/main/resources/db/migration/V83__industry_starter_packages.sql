-- V83 (built as V53) industry starter packages.
--
-- Package definitions are read-only classpath resources (industry-packages/<code>/<version>.json, validated at
-- startup); the database records only what a workspace applied: one row per apply (package, version, sections, who,
-- when, counts, the skipped entries with their reasons) and one row per record the apply created through the existing
-- domain commands (items, BOM and routing drafts, quality and maintenance plans, accounts, ...). Both tables are
-- history: rows are never changed or deleted (reject_history_mutation, V1). The created records themselves stay
-- ordinary customer data, edited, approved or deactivated through their own screens.

CREATE TABLE industry_package_applications (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  package_code text NOT NULL CHECK (package_code ~ '^[a-z][a-z0-9-]{1,39}$'),
  package_version text NOT NULL CHECK (package_version ~ '^[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4}$'),
  package_name text NOT NULL CHECK (length(btrim(package_name)) BETWEEN 1 AND 120),
  content_sha256 text NOT NULL CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
  sections text[] NOT NULL CHECK (cardinality(sections) >= 1),
  options jsonb NOT NULL DEFAULT '{}'::jsonb,
  counts jsonb NOT NULL DEFAULT '{}'::jsonb,
  skipped jsonb NOT NULL DEFAULT '[]'::jsonb,
  created_count integer NOT NULL CHECK (created_count >= 1),
  skipped_count integer NOT NULL CHECK (skipped_count >= 0),
  source text NOT NULL CHECK (source IN ('ADMINISTRATION','PROVISIONING')),
  applied_by text NOT NULL REFERENCES users(id),
  applied_by_name text NOT NULL,
  applied_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number)
);
CREATE INDEX industry_package_applications_tenant_applied
  ON industry_package_applications(tenant_id, applied_at DESC, id DESC);
CREATE INDEX industry_package_applications_tenant_package
  ON industry_package_applications(tenant_id, package_code, applied_at DESC);

CREATE TABLE industry_package_objects (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  application_id text NOT NULL,
  seq integer NOT NULL CHECK (seq >= 1),
  section text NOT NULL CHECK (section IN ('UNITS','CATEGORIES','ITEMS','WORK_CENTERS','REASON_CODES','BOMS',
                                           'ROUTINGS','QUALITY_PLANS','MAINTENANCE_PLANS','ACCOUNTS',
                                           'APPROVAL_POLICIES')),
  template_code text NOT NULL CHECK (length(template_code) BETWEEN 1 AND 160),
  object_kind text NOT NULL CHECK (object_kind IN ('UNIT','ITEM_CATEGORY','ITEM','WORK_CENTER','DEFECT_CODE','BOM',
                                                   'ROUTING','INSPECTION_PLAN','MAINTENANCE_PLAN','GL_ACCOUNT',
                                                   'APPROVAL_POLICY')),
  -- The created record's id, or its code for records keyed by code (units, defect codes, approval policies).
  object_id text NOT NULL,
  label text NOT NULL,
  -- DRAFT for BOMs and routings: they arrive as drafts for the customer to review and approve, never approved here.
  created_status text CHECK (created_status IS NULL OR created_status = 'DRAFT'),
  CHECK ((object_kind IN ('BOM','ROUTING')) = (created_status IS NOT NULL)),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, application_id, seq),
  FOREIGN KEY (tenant_id, application_id) REFERENCES industry_package_applications(tenant_id, id)
);
CREATE INDEX industry_package_objects_tenant_kind ON industry_package_objects(tenant_id, object_kind, object_id);

CREATE TRIGGER industry_package_applications_immutable BEFORE UPDATE OR DELETE ON industry_package_applications
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER industry_package_objects_immutable BEFORE UPDATE OR DELETE ON industry_package_objects
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
