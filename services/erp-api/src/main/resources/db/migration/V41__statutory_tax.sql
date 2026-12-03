-- V41: statutory tax. Effective-versioned country regime adapters (which version a tenant applied, and when),
-- withholding tax (WHT) on supplier payments with numbered certificates, levies reported under their own code, and the
-- export log behind the statutory schedules. Additive only: every existing row keeps its meaning (V25 codes are VAT
-- codes, V25 components carry no levy code, recorded tax lines keep their direction), and recorded tax is never changed.

-- ------------------------------------------------------------------ chart: the WHT liability
-- WHT_PAYABLE is a new posting code (system account, never deactivated). It is added by its own seed function and
-- tenant trigger, like the standard chart (V24), without replacing seed_chart_of_accounts. The trigger name sorts after
-- tenant_chart_of_accounts, so the LIABILITIES header already exists when a new tenant's account is linked to it.
CREATE FUNCTION seed_withholding_accounts(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO gl_accounts(id, tenant_id, code, name, type, contra, postable, system, description)
  VALUES (gen_random_uuid()::text, p_tenant, 'WHT_PAYABLE', 'Withholding tax payable', 'LIABILITY', false, true, true,
          'Tax withheld from supplier payments, owed to the tax authority (V41)')
  ON CONFLICT (tenant_id, code) DO NOTHING;
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'WHT_PAYABLE' AND g.parent_id IS NULL AND g.type = 'LIABILITY'
    AND p.tenant_id = p_tenant AND p.code = 'LIABILITIES' AND NOT p.postable AND p.type = 'LIABILITY';
END $$;

CREATE FUNCTION seed_tenant_withholding_accounts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_withholding_accounts(NEW.id);
  RETURN NULL;
END $$;
CREATE TRIGGER tenant_withholding_accounts AFTER INSERT ON tenants
  FOR EACH ROW EXECUTE FUNCTION seed_tenant_withholding_accounts();
SELECT seed_withholding_accounts(id) FROM tenants;

-- ------------------------------------------------------------------ tax codes: category and withholding base
-- category VAT: the V25 codes (sales and purchase tax resolved on document lines). category WHT: a withholding code,
-- applied to supplier payments only (never resolved on a document line); one STANDARD component whose rate history is
-- the WHT rate, and the base it is computed on: NET = the allocated invoice amounts without their tax, GROSS = with it.
ALTER TABLE tax_codes
  ADD COLUMN category text NOT NULL DEFAULT 'VAT',
  ADD COLUMN withholding_base text,
  ADD CONSTRAINT tax_codes_category_check CHECK (category IN ('VAT', 'WHT')),
  ADD CONSTRAINT tax_codes_withholding_base_check
    CHECK (withholding_base IS NULL OR withholding_base IN ('NET', 'GROSS')),
  ADD CONSTRAINT tax_codes_withholding_shape
    CHECK ((category = 'WHT') = (withholding_base IS NOT NULL)
           AND (category <> 'WHT' OR (kind = 'STANDARD' AND applies_to = 'PURCHASES')));
CREATE INDEX tax_codes_tenant_category ON tax_codes(tenant_id, category, active, code);

-- A code with recorded tax also keeps its category and withholding base (V25 kept code and kind).
CREATE OR REPLACE FUNCTION protect_tax_code() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Tax codes are never deleted; deactivate the code instead';
  END IF;
  IF (NEW.kind <> OLD.kind OR NEW.code <> OLD.code OR NEW.category <> OLD.category
      OR NEW.withholding_base IS DISTINCT FROM OLD.withholding_base)
     AND EXISTS (SELECT 1 FROM tax_lines WHERE tenant_id = OLD.tenant_id AND tax_code_id = OLD.id) THEN
    RAISE EXCEPTION 'This tax code is used by recorded tax lines; its code and kind cannot change. Its category and withholding base are immutable.';
  END IF;
  RETURN NEW;
END; $$;

-- ------------------------------------------------------------------ components: levies
-- levy_code marks a component as a statutory levy (for example SSCL) reported under its own code, apart from the
-- code's VAT. The calculation is V25's: a later compound component (VAT) is computed on the base plus the levy.
ALTER TABLE tax_components
  ADD COLUMN levy_code text,
  ADD CONSTRAINT tax_components_levy_code_check CHECK (levy_code IS NULL OR levy_code ~ '^[A-Z0-9][A-Z0-9_-]{0,19}$');

CREATE OR REPLACE FUNCTION protect_tax_component() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM tax_lines WHERE tenant_id = OLD.tenant_id AND component_id = OLD.id)
     AND (TG_OP = 'DELETE' OR NEW.seq <> OLD.seq OR NEW.compound <> OLD.compound
          OR NEW.tax_code_id <> OLD.tax_code_id OR NEW.levy_code IS DISTINCT FROM OLD.levy_code) THEN
    RAISE EXCEPTION 'This tax component is used by recorded tax lines; its order, calculation and levy code cannot change';
  END IF;
  IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
  RETURN NEW;
END; $$;

-- ------------------------------------------------------------------ tax register: withheld tax
-- WITHHELD rows are WHT deducted from supplier payments (source types SUPPLIER_PAYMENT_WHT and, negative, its
-- reversal SUPPLIER_PAYMENT_WHT_REVERSAL). They are neither output nor input tax, so the VAT return never counts them.
ALTER TABLE tax_lines DROP CONSTRAINT tax_lines_direction_check;
ALTER TABLE tax_lines ADD CONSTRAINT tax_lines_direction_check CHECK (direction IN ('OUTPUT', 'INPUT', 'WITHHELD'));
CREATE INDEX tax_lines_tenant_source ON tax_lines(tenant_id, source_type, source_id);

-- ------------------------------------------------------------------ regime versions
-- The version of the followed regime (tax_settings.regime) the tenant applied last. NULL with a regime set means the
-- regime's first version (applied through the V25 template endpoint before V41).
ALTER TABLE tax_settings ADD COLUMN regime_version text;

-- Every application of a regime version: what it created and added. Posted history.
CREATE TABLE tax_regime_applications (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  regime text NOT NULL CHECK (regime ~ '^[A-Z0-9][A-Z0-9_-]{0,19}$'),
  version text NOT NULL CHECK (version ~ '^[A-Za-z0-9][A-Za-z0-9._-]{0,19}$'),
  effective_from date NOT NULL,
  title text NOT NULL,
  created_codes integer NOT NULL DEFAULT 0 CHECK (created_codes >= 0),
  added_rates integer NOT NULL DEFAULT 0 CHECK (added_rates >= 0),
  kept_codes integer NOT NULL DEFAULT 0 CHECK (kept_codes >= 0),
  skipped_rates integer NOT NULL DEFAULT 0 CHECK (skipped_rates >= 0),
  summary text NOT NULL DEFAULT '',
  applied_by text REFERENCES users(id),
  applied_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id));
CREATE INDEX tax_regime_applications_tenant ON tax_regime_applications(tenant_id, applied_at DESC, id DESC);
CREATE TRIGGER tax_regime_applications_immutable BEFORE UPDATE OR DELETE ON tax_regime_applications
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ partner WHT profile
-- Whether payments to a supplier are subject to WHT, the WHT code (category WHT, checked by the service), and an
-- exemption certificate with its validity dates: on a payment date inside them nothing is withheld.
CREATE TABLE partner_withholding (
  tenant_id text NOT NULL REFERENCES tenants(id),
  partner_id text NOT NULL,
  subject boolean NOT NULL DEFAULT false,
  tax_code_id text,
  exemption_reference text CHECK (exemption_reference IS NULL OR length(btrim(exemption_reference)) BETWEEN 1 AND 80),
  exemption_from date,
  exemption_to date,
  updated_by text REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, partner_id),
  FOREIGN KEY (tenant_id, partner_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, tax_code_id) REFERENCES tax_codes(tenant_id, id),
  CHECK (NOT subject OR tax_code_id IS NOT NULL),
  CHECK ((exemption_reference IS NULL) = (exemption_to IS NULL)),
  CHECK (exemption_from IS NULL OR exemption_reference IS NOT NULL),
  CHECK (exemption_from IS NULL OR exemption_from <= exemption_to));
CREATE INDEX partner_withholding_exemptions ON partner_withholding(tenant_id, exemption_to)
  WHERE exemption_to IS NOT NULL;

-- ------------------------------------------------------------------ WHT certificates
-- One certificate per supplier payment that withheld tax (WHT-YYYY-NNNNNN, numbered per tenant and year of the payment
-- date). Figures and the supplier's name and tax ID are frozen when the payment posts; a payment reversal cancels the
-- certificate (its tax lines are reversed by negative rows).
CREATE TABLE wht_certificates (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL CHECK (number ~ '^WHT-[0-9]{4}-[0-9]{6}$'),
  payment_id text NOT NULL,
  payment_number text NOT NULL,
  payment_date date NOT NULL,
  supplier_id text NOT NULL,
  supplier_name text NOT NULL,
  supplier_tax_id text,
  tax_code_id text NOT NULL,
  rate_version_id text NOT NULL,
  rate numeric(9,4) NOT NULL CHECK (rate > 0 AND rate <= 100),
  withholding_base text NOT NULL CHECK (withholding_base IN ('NET', 'GROSS')),
  account_code text NOT NULL,
  gross_amount numeric(20,6) NOT NULL CHECK (gross_amount > 0),
  base numeric(20,6) NOT NULL CHECK (base > 0),
  tax numeric(20,6) NOT NULL CHECK (tax > 0),
  net_paid numeric(20,6) NOT NULL CHECK (net_paid > 0),
  invoice_count integer NOT NULL CHECK (invoice_count > 0),
  status text NOT NULL DEFAULT 'ISSUED' CHECK (status IN ('ISSUED', 'CANCELLED')),
  cancellation_date date,
  cancel_reason text,
  cancelled_by text REFERENCES users(id),
  cancelled_at timestamptz,
  created_by text REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  UNIQUE (tenant_id, payment_id),
  FOREIGN KEY (tenant_id, payment_id) REFERENCES supplier_payments(tenant_id, id),
  FOREIGN KEY (tenant_id, supplier_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, tax_code_id) REFERENCES tax_codes(tenant_id, id),
  FOREIGN KEY (tenant_id, rate_version_id) REFERENCES tax_rate_versions(tenant_id, id),
  CHECK ((status = 'CANCELLED') = (cancellation_date IS NOT NULL)),
  CHECK (cancellation_date IS NULL OR cancellation_date >= payment_date));
CREATE INDEX wht_certificates_tenant_date ON wht_certificates(tenant_id, payment_date DESC, id DESC);
CREATE INDEX wht_certificates_tenant_supplier ON wht_certificates(tenant_id, supplier_id, payment_date DESC);

CREATE FUNCTION protect_wht_certificate() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'WHT certificates are never deleted; reverse the payment to cancel one';
  END IF;
  IF OLD.status = 'CANCELLED' THEN
    RAISE EXCEPTION 'WHT certificate % is cancelled and cannot change', OLD.number;
  END IF;
  IF NEW.status <> 'CANCELLED'
     OR (NEW.id, NEW.tenant_id, NEW.number, NEW.payment_id, NEW.payment_number, NEW.payment_date, NEW.supplier_id,
         NEW.supplier_name, NEW.supplier_tax_id, NEW.tax_code_id, NEW.rate_version_id, NEW.rate, NEW.withholding_base,
         NEW.account_code, NEW.gross_amount, NEW.base, NEW.tax, NEW.net_paid, NEW.invoice_count, NEW.created_by,
         NEW.created_at)
        IS DISTINCT FROM
        (OLD.id, OLD.tenant_id, OLD.number, OLD.payment_id, OLD.payment_number, OLD.payment_date, OLD.supplier_id,
         OLD.supplier_name, OLD.supplier_tax_id, OLD.tax_code_id, OLD.rate_version_id, OLD.rate, OLD.withholding_base,
         OLD.account_code, OLD.gross_amount, OLD.base, OLD.tax, OLD.net_paid, OLD.invoice_count, OLD.created_by,
         OLD.created_at) THEN
    RAISE EXCEPTION 'WHT certificate % is issued; only its cancellation can be recorded', OLD.number;
  END IF;
  RETURN NEW;
END; $$;
CREATE TRIGGER wht_certificate_guard BEFORE UPDATE OR DELETE ON wht_certificates
  FOR EACH ROW EXECUTE FUNCTION protect_wht_certificate();

-- ------------------------------------------------------------------ statutory schedule exports
-- Every CSV download of a statutory schedule or a WHT certificate (also audited); the compliance state reads it to say
-- which of last month's schedules have not been exported yet. Append-only.
CREATE TABLE tax_schedule_exports (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  schedule text NOT NULL CHECK (schedule IN ('VAT_OUTPUT', 'VAT_INPUT', 'WHT', 'LEVY', 'WHT_CERTIFICATE')),
  period_from date NOT NULL,
  period_to date NOT NULL,
  reference text,
  row_count integer NOT NULL CHECK (row_count >= 0),
  exported_by text REFERENCES users(id),
  exported_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  CHECK (period_from <= period_to));
CREATE INDEX tax_schedule_exports_tenant ON tax_schedule_exports(tenant_id, schedule, period_from, period_to);
CREATE TRIGGER tax_schedule_exports_immutable BEFORE UPDATE OR DELETE ON tax_schedule_exports
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
