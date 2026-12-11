-- V84: point of sale (package lk.dexlanka.erp.pos, page /pos).
--
-- Registers with gap-free per-register receipt and return counters, cashier assignments, payment methods, an
-- effective-dated price book with quick keys, till sessions (opening float, cash in/out, blind close, over/short,
-- review above a threshold), sales with split tenders, supervisor overrides, parked carts, void events, returns and
-- post-voids with refunds. Every completed document posts one balanced journal entry dated the session's business date
-- (Store.journal refuses closed periods) and owns its stock-ledger rows. Posted documents are append-only history.
--
-- Also: the CASHIER role, the POS plan module (STANDARD keeps every module), the posting accounts POS_CASH,
-- CARD_CLEARING and CASH_OVER_SHORT, and lots.expiry_date (FEFO issue order; null = no expiry, issued last).

-- ------------------------------------------------------------------ CASHIER role and POS module
-- Extend the current constraint definitions instead of restating them, so roles and modules added by migrations
-- before this one (V82 adds HR and WORKFORCE) are kept.
DO $$
DECLARE v_def text;
BEGIN
  SELECT pg_get_constraintdef(c.oid) INTO v_def FROM pg_constraint c
  WHERE c.conrelid = 'users'::regclass AND c.conname = 'users_role_check';
  IF v_def IS NULL OR position('::text]' IN v_def) = 0 THEN
    RAISE EXCEPTION 'V84: unexpected users_role_check definition: %', v_def;
  END IF;
  IF position('''CASHIER''' IN v_def) = 0 THEN
    v_def := regexp_replace(v_def, '::text\]', '::text, ''CASHIER''::text]');
    ALTER TABLE users DROP CONSTRAINT users_role_check;
    EXECUTE 'ALTER TABLE users ADD CONSTRAINT users_role_check ' || v_def;
  END IF;

  SELECT pg_get_constraintdef(c.oid) INTO v_def FROM pg_constraint c
  WHERE c.conrelid = 'subscription_plans'::regclass AND c.conname = 'subscription_plans_modules_check';
  IF v_def IS NULL OR position('::text]' IN v_def) = 0 THEN
    RAISE EXCEPTION 'V84: unexpected subscription_plans_modules_check definition: %', v_def;
  END IF;
  IF position('''POS''' IN v_def) = 0 THEN
    v_def := regexp_replace(v_def, '::text\]', '::text, ''POS''::text]');
    ALTER TABLE subscription_plans DROP CONSTRAINT subscription_plans_modules_check;
    EXECUTE 'ALTER TABLE subscription_plans ADD CONSTRAINT subscription_plans_modules_check ' || v_def;
  END IF;
END $$;

-- STANDARD is "all modules" and protected by subscription_plan_guard; the migration (not an operator) extends it.
ALTER TABLE subscription_plans DISABLE TRIGGER subscription_plan_guard;
UPDATE subscription_plans SET modules = array_append(modules, 'POS')
WHERE system AND code = 'STANDARD' AND NOT ('POS' = ANY (modules));
ALTER TABLE subscription_plans ENABLE TRIGGER subscription_plan_guard;

-- ------------------------------------------------------------------ chart: till cash, card clearing, over/short
-- System accounts added by their own seed function and tenant trigger (the V46 pattern). The trigger name sorts after
-- tenant_chart_of_accounts, so the ASSETS and EXPENSES headers exist when a new tenant's accounts are linked to them.
CREATE FUNCTION seed_pos_accounts(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO gl_accounts(id, tenant_id, code, name, type, contra, postable, system, description)
  VALUES (gen_random_uuid()::text, p_tenant, 'POS_CASH', 'Cash in tills', 'ASSET', false, true, true,
          'Cash held in point-of-sale drawers: floats, cash sales and cash in/out until the session is closed (V84)'),
         (gen_random_uuid()::text, p_tenant, 'CARD_CLEARING', 'Card receipts clearing', 'ASSET', false, true, true,
          'Card payments taken at the till, awaiting settlement by the card acquirer (V84)'),
         (gen_random_uuid()::text, p_tenant, 'CASH_OVER_SHORT', 'Cash over and short', 'EXPENSE', false, true, true,
          'Differences between counted and expected till cash at session close (V84)')
  ON CONFLICT (tenant_id, code) DO NOTHING;
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code IN ('POS_CASH', 'CARD_CLEARING') AND g.parent_id IS NULL AND g.type = 'ASSET'
    AND p.tenant_id = p_tenant AND p.code = 'ASSETS' AND NOT p.postable AND p.type = 'ASSET';
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'CASH_OVER_SHORT' AND g.parent_id IS NULL AND g.type = 'EXPENSE'
    AND p.tenant_id = p_tenant AND p.code = 'EXPENSES' AND NOT p.postable AND p.type = 'EXPENSE';
END $$;

CREATE FUNCTION seed_tenant_pos_accounts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_pos_accounts(NEW.id);
  RETURN NULL;
END $$;
CREATE TRIGGER tenant_pos_accounts AFTER INSERT ON tenants
  FOR EACH ROW EXECUTE FUNCTION seed_tenant_pos_accounts();
SELECT seed_pos_accounts(id) FROM tenants;

-- ------------------------------------------------------------------ lots: expiry for FEFO
ALTER TABLE lots ADD COLUMN expiry_date date;

-- ------------------------------------------------------------------ registers
-- last_receipt_no / last_return_no are the gap-free counters: a completion increments the locked register row inside
-- its own transaction, so a refused or failed completion rolls the number back with everything else.
CREATE TABLE pos_registers (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  code text NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9-]{0,19}$'),
  name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 80),
  warehouse_id text NOT NULL,
  receipt_prefix text NOT NULL CHECK (receipt_prefix ~ '^[A-Z0-9]{1,8}$'),
  last_receipt_no bigint NOT NULL DEFAULT 0 CHECK (last_receipt_no >= 0),
  last_return_no bigint NOT NULL DEFAULT 0 CHECK (last_return_no >= 0),
  last_session_no bigint NOT NULL DEFAULT 0 CHECK (last_session_no >= 0),
  receipt_width text NOT NULL DEFAULT '80' CHECK (receipt_width IN ('80', '58')),
  header_text text NOT NULL DEFAULT '' CHECK (length(header_text) <= 400),
  footer_text text NOT NULL DEFAULT '' CHECK (length(footer_text) <= 400),
  prices_include_tax boolean NOT NULL DEFAULT true,
  max_discount_pct numeric(9,6) NOT NULL DEFAULT 10 CHECK (max_discount_pct >= 0 AND max_discount_pct <= 100),
  second_person_override boolean NOT NULL DEFAULT true,
  variance_threshold numeric(20,6) NOT NULL DEFAULT 500 CHECK (variance_threshold >= 0),
  cash_out_limit numeric(20,6) NOT NULL DEFAULT 10000 CHECK (cash_out_limit >= 0),
  active boolean NOT NULL DEFAULT true,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, code),
  UNIQUE (tenant_id, receipt_prefix),
  FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses(tenant_id, id)
);

-- Registers are never deleted (receipts and sessions refer to them); their counters only move forward.
CREATE FUNCTION protect_pos_register() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Register % has history and cannot be deleted; deactivate it instead', OLD.code;
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.code <> OLD.code
     OR NEW.receipt_prefix <> OLD.receipt_prefix THEN
    RAISE EXCEPTION 'Register % keeps its code and receipt prefix', OLD.code;
  END IF;
  IF NEW.last_receipt_no < OLD.last_receipt_no OR NEW.last_return_no < OLD.last_return_no
     OR NEW.last_session_no < OLD.last_session_no THEN
    RAISE EXCEPTION 'Register % numbering only moves forward', OLD.code;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_register_guard BEFORE UPDATE OR DELETE ON pos_registers
  FOR EACH ROW EXECUTE FUNCTION protect_pos_register();

-- Cashiers assigned to a register (CASHIER users may sell only on these).
CREATE TABLE pos_register_cashiers (
  tenant_id text NOT NULL REFERENCES tenants(id),
  register_id text NOT NULL,
  user_id text NOT NULL REFERENCES users(id),
  assigned_by text NOT NULL REFERENCES users(id),
  assigned_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, register_id, user_id),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id)
);
CREATE INDEX pos_register_cashiers_user ON pos_register_cashiers(tenant_id, user_id);

-- ------------------------------------------------------------------ payment methods
-- CASH settles to POS_CASH (counted at close), ON_ACCOUNT to ACCOUNTS_RECEIVABLE (a posted receivables invoice),
-- STORE_CREDIT to CUSTOMER_ADVANCES (consumes the customer's unapplied receipts); CARD and BANK to an active, postable
-- ASSET account (CARD_CLEARING, BANK) checked by the service.
CREATE TABLE pos_payment_methods (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  code text NOT NULL CHECK (code ~ '^[A-Z][A-Z0-9_]{1,19}$'),
  name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 60),
  type text NOT NULL CHECK (type IN ('CASH', 'CARD', 'BANK', 'ON_ACCOUNT', 'STORE_CREDIT')),
  account text NOT NULL,
  reference_required boolean NOT NULL DEFAULT false,
  active boolean NOT NULL DEFAULT true,
  sort_order integer NOT NULL DEFAULT 0 CHECK (sort_order BETWEEN 0 AND 999),
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, code),
  FOREIGN KEY (tenant_id, account) REFERENCES gl_accounts(tenant_id, code),
  CHECK (type <> 'CASH' OR account = 'POS_CASH'),
  CHECK (type <> 'ON_ACCOUNT' OR account = 'ACCOUNTS_RECEIVABLE'),
  CHECK (type <> 'STORE_CREDIT' OR account = 'CUSTOMER_ADVANCES'),
  CHECK (type NOT IN ('CARD', 'BANK') OR account NOT IN ('POS_CASH', 'ACCOUNTS_RECEIVABLE', 'CUSTOMER_ADVANCES'))
);
-- One cash, one on-account and one store-credit method per workspace.
CREATE UNIQUE INDEX pos_payment_methods_singletons ON pos_payment_methods(tenant_id, type)
  WHERE type IN ('CASH', 'ON_ACCOUNT', 'STORE_CREDIT');

-- ------------------------------------------------------------------ price book and quick keys
-- An ITEM entry prices one item in one unit; a CHARGE entry is a non-stock line (delivery, service) credited to an
-- income account. register_id null = every register; a register's own entry wins. Lookup on a date: the active entry
-- with the latest effective_from on or before it whose effective_to (inclusive) is not before it. price is per unit,
-- tax-inclusive when the register's prices include tax. Open-price entries let the cashier key a price within min/max.
CREATE TABLE pos_price_entries (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  kind text NOT NULL CHECK (kind IN ('ITEM', 'CHARGE')),
  item_id text,
  unit text,
  charge_code text CHECK (charge_code IS NULL OR charge_code ~ '^[A-Z][A-Z0-9_]{1,19}$'),
  name text CHECK (name IS NULL OR length(btrim(name)) BETWEEN 1 AND 80),
  register_id text,
  price numeric(20,6) NOT NULL CHECK (price >= 0),
  open_price boolean NOT NULL DEFAULT false,
  min_price numeric(20,6) CHECK (min_price IS NULL OR min_price >= 0),
  max_price numeric(20,6) CHECK (max_price IS NULL OR max_price >= 0),
  tax_code_id text,
  income_account text,
  effective_from date NOT NULL,
  effective_to date,
  active boolean NOT NULL DEFAULT true,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, tax_code_id) REFERENCES tax_codes(tenant_id, id),
  FOREIGN KEY (tenant_id, income_account) REFERENCES gl_accounts(tenant_id, code),
  CHECK (kind <> 'ITEM' OR (item_id IS NOT NULL AND unit IS NOT NULL AND charge_code IS NULL AND income_account IS NULL)),
  CHECK (kind <> 'CHARGE' OR (item_id IS NULL AND unit IS NULL AND charge_code IS NOT NULL AND name IS NOT NULL
                              AND income_account IS NOT NULL)),
  CHECK (open_price = (min_price IS NOT NULL AND max_price IS NOT NULL)),
  CHECK (NOT open_price OR (min_price <= max_price AND price BETWEEN min_price AND max_price)),
  CHECK (effective_to IS NULL OR effective_to >= effective_from)
);
CREATE UNIQUE INDEX pos_price_entries_version ON pos_price_entries(
  tenant_id, kind, COALESCE(item_id, ''), COALESCE(unit, ''), COALESCE(charge_code, ''), COALESCE(register_id, ''),
  effective_from) WHERE active;
CREATE INDEX pos_price_entries_item ON pos_price_entries(tenant_id, item_id, unit, effective_from DESC);
CREATE INDEX pos_price_entries_charge ON pos_price_entries(tenant_id, charge_code, effective_from DESC);

CREATE TABLE pos_quick_keys (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  register_id text,
  category text NOT NULL CHECK (length(btrim(category)) BETWEEN 1 AND 40),
  position integer NOT NULL CHECK (position BETWEEN 1 AND 99),
  label text NOT NULL CHECK (length(btrim(label)) BETWEEN 1 AND 40),
  item_id text,
  unit text,
  charge_code text,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  CHECK ((item_id IS NOT NULL AND unit IS NOT NULL AND charge_code IS NULL)
      OR (item_id IS NULL AND unit IS NULL AND charge_code IS NOT NULL))
);
CREATE UNIQUE INDEX pos_quick_keys_slot ON pos_quick_keys(tenant_id, COALESCE(register_id, ''), category, position);

-- ------------------------------------------------------------------ supervisor PINs and overrides
-- A manager's PIN (ADMIN or SALES): bcrypt hash of at least six digits; the PIN itself is never stored or logged.
CREATE TABLE pos_manager_pins (
  tenant_id text NOT NULL REFERENCES tenants(id),
  user_id text NOT NULL REFERENCES users(id),
  pin_hash text NOT NULL CHECK (pin_hash LIKE '$2%'),
  set_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, user_id)
);

-- ------------------------------------------------------------------ sessions
-- OPEN (selling) -> CLOSED, or OPEN -> REVIEW (blind count off by more than the register threshold) -> CLOSED by a
-- manager. business_date drives every posting of the session. One OPEN session per register.
CREATE TABLE pos_sessions (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  register_id text NOT NULL,
  cashier_id text NOT NULL REFERENCES users(id),
  status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'REVIEW', 'CLOSED')),
  business_date date NOT NULL,
  opening_float numeric(20,6) NOT NULL CHECK (opening_float >= 0),
  float_source text NOT NULL DEFAULT 'CASH',
  opened_at timestamptz NOT NULL DEFAULT now(),
  open_entry_id text,
  counted_by text REFERENCES users(id),
  counted_at timestamptz,
  expected_cash numeric(20,6),
  counted_cash numeric(20,6) CHECK (counted_cash IS NULL OR counted_cash >= 0),
  variance numeric(20,6),
  cash_destination text,
  close_note text CHECK (close_note IS NULL OR length(close_note) <= 400),
  reviewed_by text REFERENCES users(id),
  reviewed_at timestamptz,
  review_note text CHECK (review_note IS NULL OR length(btrim(review_note)) BETWEEN 3 AND 400),
  closed_at timestamptz,
  close_entry_id text,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, float_source) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, cash_destination) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, open_entry_id) REFERENCES journal_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, close_entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK ((status = 'OPEN') = (counted_at IS NULL)),
  CHECK ((status = 'CLOSED') = (closed_at IS NOT NULL)),
  CHECK (counted_at IS NULL OR (counted_cash IS NOT NULL AND expected_cash IS NOT NULL AND variance IS NOT NULL
                                AND counted_by IS NOT NULL AND cash_destination IS NOT NULL))
);
CREATE UNIQUE INDEX pos_sessions_one_open ON pos_sessions(tenant_id, register_id) WHERE status = 'OPEN';
CREATE INDEX pos_sessions_tenant_created ON pos_sessions(tenant_id, opened_at DESC, id DESC);

-- OPEN -> REVIEW/CLOSED and REVIEW -> CLOSED only; the opening and the count never change afterwards (a manager's
-- recount during review may replace the count). Closed sessions are frozen.
CREATE FUNCTION protect_pos_session() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Session % is a permanent record', OLD.number;
  END IF;
  IF OLD.status = 'CLOSED' THEN
    RAISE EXCEPTION 'Session % is closed; its record is immutable', OLD.number;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.number, NEW.register_id, NEW.cashier_id, NEW.business_date, NEW.opening_float,
      NEW.float_source, NEW.opened_at, NEW.open_entry_id)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.number, OLD.register_id, OLD.cashier_id, OLD.business_date, OLD.opening_float,
      OLD.float_source, OLD.opened_at, OLD.open_entry_id) THEN
    RAISE EXCEPTION 'Session % keeps its register, cashier, business date and opening float', OLD.number;
  END IF;
  IF OLD.status = 'REVIEW' AND NEW.status = 'OPEN' THEN
    RAISE EXCEPTION 'Session % was counted; it cannot be reopened', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_session_guard BEFORE UPDATE OR DELETE ON pos_sessions
  FOR EACH ROW EXECUTE FUNCTION protect_pos_session();

-- The blind count per payment method: expected is computed by the server after the count is submitted; only CASH
-- differences post (to CASH_OVER_SHORT). Rows are replaced only by a manager's recount while the session is in REVIEW.
CREATE TABLE pos_session_counts (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  session_id text NOT NULL,
  method_id text NOT NULL,
  method_type text NOT NULL,
  expected numeric(20,6) NOT NULL,
  counted numeric(20,6) NOT NULL CHECK (counted >= 0),
  variance numeric(20,6) GENERATED ALWAYS AS (counted - expected) STORED,
  denominations jsonb NOT NULL DEFAULT '[]'::jsonb,
  counted_by text NOT NULL REFERENCES users(id),
  counted_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, session_id, method_id),
  FOREIGN KEY (tenant_id, session_id) REFERENCES pos_sessions(tenant_id, id),
  FOREIGN KEY (tenant_id, method_id) REFERENCES pos_payment_methods(tenant_id, id)
);

CREATE FUNCTION protect_pos_session_count() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE v_status text;
BEGIN
  SELECT status INTO v_status FROM pos_sessions
  WHERE tenant_id = COALESCE(NEW.tenant_id, OLD.tenant_id) AND id = COALESCE(NEW.session_id, OLD.session_id);
  IF v_status = 'CLOSED' THEN
    RAISE EXCEPTION 'The session is closed; its count is immutable';
  END IF;
  RETURN CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
END $$;
CREATE TRIGGER pos_session_count_guard BEFORE UPDATE OR DELETE ON pos_session_counts
  FOR EACH ROW EXECUTE FUNCTION protect_pos_session_count();

-- Supervisor approvals: single-use, bound to the register, action, subject and amount, valid for 15 minutes.
CREATE TABLE pos_overrides (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  register_id text NOT NULL,
  session_id text,
  action text NOT NULL CHECK (action IN ('DISCOUNT', 'PRICE_OVERRIDE', 'VOID_SALE', 'RETURN_NO_RECEIPT', 'CASH_OUT',
                                         'NO_SALE')),
  subject text NOT NULL CHECK (length(subject) BETWEEN 1 AND 120),
  amount numeric(20,6) NOT NULL CHECK (amount >= 0),
  requested_by text NOT NULL REFERENCES users(id),
  approved_by text NOT NULL REFERENCES users(id),
  status text NOT NULL DEFAULT 'GRANTED' CHECK (status IN ('GRANTED', 'USED')),
  granted_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL,
  used_reference text,
  used_at timestamptz,
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, session_id) REFERENCES pos_sessions(tenant_id, id),
  CHECK ((status = 'USED') = (used_at IS NOT NULL AND used_reference IS NOT NULL)),
  CHECK (expires_at > granted_at)
);
CREATE INDEX pos_overrides_tenant_granted ON pos_overrides(tenant_id, granted_at DESC, id DESC);

CREATE FUNCTION protect_pos_override() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Overrides are a permanent record';
  END IF;
  IF OLD.status = 'USED' THEN
    RAISE EXCEPTION 'This override was already used';
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.register_id, NEW.session_id, NEW.action, NEW.subject, NEW.amount, NEW.requested_by,
      NEW.approved_by, NEW.granted_at, NEW.expires_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.register_id, OLD.session_id, OLD.action, OLD.subject, OLD.amount, OLD.requested_by,
      OLD.approved_by, OLD.granted_at, OLD.expires_at) THEN
    RAISE EXCEPTION 'An override is bound to its action, subject and amount';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_override_guard BEFORE UPDATE OR DELETE ON pos_overrides
  FOR EACH ROW EXECUTE FUNCTION protect_pos_override();

-- ------------------------------------------------------------------ cash in / out
-- IN: Dr POS_CASH / Cr account; OUT: Dr account / Cr POS_CASH; NO_SALE opens the drawer (amount 0, no posting).
CREATE TABLE pos_cash_movements (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  session_id text NOT NULL,
  number text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('IN', 'OUT', 'NO_SALE')),
  amount numeric(20,6) NOT NULL CHECK (amount >= 0),
  account text,
  reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 3 AND 200),
  override_id text,
  entry_id text,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, session_id) REFERENCES pos_sessions(tenant_id, id),
  FOREIGN KEY (tenant_id, account) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, override_id) REFERENCES pos_overrides(tenant_id, id),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK ((kind = 'NO_SALE') = (amount = 0)),
  CHECK ((kind = 'NO_SALE') = (account IS NULL)),
  CHECK ((kind = 'NO_SALE') = (entry_id IS NULL))
);
CREATE INDEX pos_cash_movements_session ON pos_cash_movements(tenant_id, session_id, created_at);
CREATE TRIGGER pos_cash_movements_immutable BEFORE UPDATE OR DELETE ON pos_cash_movements
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ sales
CREATE TABLE pos_sales (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  register_id text NOT NULL,
  session_id text NOT NULL,
  receipt_no bigint NOT NULL CHECK (receipt_no > 0),
  number text NOT NULL,
  status text NOT NULL DEFAULT 'COMPLETED' CHECK (status IN ('COMPLETED', 'VOIDED')),
  business_date date NOT NULL,
  customer_id text,
  customer_name text NOT NULL CHECK (length(btrim(customer_name)) BETWEEN 1 AND 200),
  prices_include_tax boolean NOT NULL,
  line_count integer NOT NULL CHECK (line_count > 0),
  subtotal numeric(20,6) NOT NULL,
  discount_total numeric(20,6) NOT NULL CHECK (discount_total >= 0),
  net_amount numeric(20,6) NOT NULL,
  tax_amount numeric(20,6) NOT NULL,
  total_amount numeric(20,6) NOT NULL CHECK (total_amount >= 0),
  tendered_amount numeric(20,6) NOT NULL,
  change_amount numeric(20,6) NOT NULL CHECK (change_amount >= 0),
  cost_amount numeric(20,6) NOT NULL CHECK (cost_amount >= 0),
  entry_id text NOT NULL,
  invoice_id text,
  parked_id text,
  exchange_return_id text,
  cashier_id text NOT NULL REFERENCES users(id),
  completed_at timestamptz NOT NULL DEFAULT now(),
  print_count integer NOT NULL DEFAULT 1 CHECK (print_count >= 1),
  voided_by text REFERENCES users(id),
  voided_at timestamptz,
  void_reason text,
  void_return_id text,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  UNIQUE (tenant_id, register_id, receipt_no),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, session_id) REFERENCES pos_sessions(tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES customer_invoices(tenant_id, id),
  CHECK (total_amount = net_amount + tax_amount),
  CHECK (tendered_amount - change_amount = total_amount),
  CHECK ((status = 'VOIDED') = (voided_at IS NOT NULL AND voided_by IS NOT NULL AND void_reason IS NOT NULL
                                 AND void_return_id IS NOT NULL))
);
CREATE INDEX pos_sales_tenant_completed ON pos_sales(tenant_id, completed_at DESC, id DESC);
CREATE INDEX pos_sales_session ON pos_sales(tenant_id, session_id, receipt_no);
CREATE INDEX pos_sales_customer ON pos_sales(tenant_id, customer_id, business_date);

-- A completed sale changes only by becoming VOIDED (a post-void) or by counting a reprint.
CREATE FUNCTION protect_pos_sale() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Receipt % is a permanent record; return or post-void it instead', OLD.number;
  END IF;
  IF OLD.status = 'VOIDED' AND NEW.status <> 'VOIDED' THEN
    RAISE EXCEPTION 'Receipt % is voided', OLD.number;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.register_id, NEW.session_id, NEW.receipt_no, NEW.number, NEW.business_date,
      NEW.customer_id, NEW.customer_name, NEW.prices_include_tax, NEW.line_count, NEW.subtotal, NEW.discount_total,
      NEW.net_amount, NEW.tax_amount, NEW.total_amount, NEW.tendered_amount, NEW.change_amount, NEW.cost_amount,
      NEW.entry_id, NEW.invoice_id, NEW.parked_id, NEW.exchange_return_id, NEW.cashier_id, NEW.completed_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.register_id, OLD.session_id, OLD.receipt_no, OLD.number, OLD.business_date,
      OLD.customer_id, OLD.customer_name, OLD.prices_include_tax, OLD.line_count, OLD.subtotal, OLD.discount_total,
      OLD.net_amount, OLD.tax_amount, OLD.total_amount, OLD.tendered_amount, OLD.change_amount, OLD.cost_amount,
      OLD.entry_id, OLD.invoice_id, OLD.parked_id, OLD.exchange_return_id, OLD.cashier_id, OLD.completed_at)
     OR NEW.print_count < OLD.print_count THEN
    RAISE EXCEPTION 'Receipt % is completed; return or post-void it instead of changing it', OLD.number;
  END IF;
  IF OLD.status = 'VOIDED' AND (NEW.voided_by, NEW.voided_at, NEW.void_reason, NEW.void_return_id)
     IS DISTINCT FROM (OLD.voided_by, OLD.voided_at, OLD.void_reason, OLD.void_return_id) THEN
    RAISE EXCEPTION 'Receipt % is voided', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_sale_guard BEFORE UPDATE OR DELETE ON pos_sales
  FOR EACH ROW EXECUTE FUNCTION protect_pos_sale();

-- unit_price is per entered unit (tax-inclusive when the sale's prices include tax); amount = quantity x unit_price
-- less the line discount and the line's share of the sale discount, to the cent; net/tax/gross come from the tax
-- engine. cost_amount is the stock-ledger value of the issued lots.
CREATE TABLE pos_sale_lines (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  sale_id text NOT NULL,
  line_no integer NOT NULL CHECK (line_no > 0),
  kind text NOT NULL CHECK (kind IN ('ITEM', 'CHARGE')),
  item_id text,
  charge_code text,
  description text NOT NULL CHECK (length(btrim(description)) BETWEEN 1 AND 200),
  unit text NOT NULL,
  factor numeric(20,6) NOT NULL CHECK (factor > 0),
  quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
  base_quantity numeric(20,6) NOT NULL CHECK (base_quantity > 0),
  list_price numeric(20,6) NOT NULL CHECK (list_price >= 0),
  unit_price numeric(20,6) NOT NULL CHECK (unit_price >= 0),
  price_entry_id text,
  line_discount numeric(20,6) NOT NULL DEFAULT 0 CHECK (line_discount >= 0),
  sale_discount numeric(20,6) NOT NULL DEFAULT 0 CHECK (sale_discount >= 0),
  amount numeric(20,6) NOT NULL CHECK (amount >= 0),
  net_amount numeric(20,6) NOT NULL,
  tax_amount numeric(20,6) NOT NULL,
  gross_amount numeric(20,6) NOT NULL,
  tax_code_id text,
  income_account text NOT NULL,
  cost_amount numeric(20,6) NOT NULL DEFAULT 0 CHECK (cost_amount >= 0),
  returned_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (returned_quantity >= 0 AND returned_quantity <= quantity),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, sale_id, line_no),
  FOREIGN KEY (tenant_id, sale_id) REFERENCES pos_sales(tenant_id, id),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, price_entry_id) REFERENCES pos_price_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, tax_code_id) REFERENCES tax_codes(tenant_id, id),
  FOREIGN KEY (tenant_id, income_account) REFERENCES gl_accounts(tenant_id, code),
  CHECK ((kind = 'ITEM') = (item_id IS NOT NULL)),
  CHECK ((kind = 'CHARGE') = (charge_code IS NOT NULL)),
  CHECK (gross_amount = net_amount + tax_amount)
);

-- Lines change only by counting returned quantity (never above the sold quantity).
CREATE FUNCTION protect_pos_sale_line() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Receipt lines are a permanent record';
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.sale_id, NEW.line_no, NEW.kind, NEW.item_id, NEW.charge_code, NEW.description,
      NEW.unit, NEW.factor, NEW.quantity, NEW.base_quantity, NEW.list_price, NEW.unit_price, NEW.price_entry_id,
      NEW.line_discount, NEW.sale_discount, NEW.amount, NEW.net_amount, NEW.tax_amount, NEW.gross_amount,
      NEW.tax_code_id, NEW.income_account, NEW.cost_amount)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.sale_id, OLD.line_no, OLD.kind, OLD.item_id, OLD.charge_code, OLD.description,
      OLD.unit, OLD.factor, OLD.quantity, OLD.base_quantity, OLD.list_price, OLD.unit_price, OLD.price_entry_id,
      OLD.line_discount, OLD.sale_discount, OLD.amount, OLD.net_amount, OLD.tax_amount, OLD.gross_amount,
      OLD.tax_code_id, OLD.income_account, OLD.cost_amount)
     OR NEW.returned_quantity < OLD.returned_quantity THEN
    RAISE EXCEPTION 'Receipt lines are completed; only returns change what is left to return';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_sale_line_guard BEFORE UPDATE OR DELETE ON pos_sale_lines
  FOR EACH ROW EXECUTE FUNCTION protect_pos_sale_line();

-- The lots a line was issued from (base units) and their stock-ledger value.
CREATE TABLE pos_sale_line_lots (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  sale_line_id text NOT NULL,
  lot_id text NOT NULL,
  quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
  cost_amount numeric(20,6) NOT NULL CHECK (cost_amount >= 0),
  returned_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (returned_quantity >= 0 AND returned_quantity <= quantity),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, sale_line_id) REFERENCES pos_sale_lines(tenant_id, id),
  FOREIGN KEY (tenant_id, lot_id) REFERENCES lots(tenant_id, id)
);
CREATE INDEX pos_sale_line_lots_line ON pos_sale_line_lots(tenant_id, sale_line_id);
CREATE INDEX pos_sale_line_lots_lot ON pos_sale_line_lots(tenant_id, lot_id);

CREATE FUNCTION protect_pos_sale_line_lot() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' OR (NEW.id, NEW.tenant_id, NEW.sale_line_id, NEW.lot_id, NEW.quantity, NEW.cost_amount)
     IS DISTINCT FROM (OLD.id, OLD.tenant_id, OLD.sale_line_id, OLD.lot_id, OLD.quantity, OLD.cost_amount)
     OR NEW.returned_quantity < OLD.returned_quantity THEN
    RAISE EXCEPTION 'Issued lots of a receipt are a permanent record';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_sale_line_lot_guard BEFORE UPDATE OR DELETE ON pos_sale_line_lots
  FOR EACH ROW EXECUTE FUNCTION protect_pos_sale_line_lot();

-- amount is what the tender settled (cash: after change); tendered is what the customer handed over (cash only).
CREATE TABLE pos_sale_tenders (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  sale_id text NOT NULL,
  line_no integer NOT NULL CHECK (line_no > 0),
  method_id text NOT NULL,
  type text NOT NULL CHECK (type IN ('CASH', 'CARD', 'BANK', 'ON_ACCOUNT', 'STORE_CREDIT')),
  account text NOT NULL,
  amount numeric(20,6) NOT NULL CHECK (amount > 0),
  tendered numeric(20,6) NOT NULL CHECK (tendered >= amount),
  reference text CHECK (reference IS NULL OR length(reference) <= 80),
  card_last4 text CHECK (card_last4 IS NULL OR card_last4 ~ '^[0-9]{4}$'),
  approval_code text CHECK (approval_code IS NULL OR approval_code ~ '^[A-Za-z0-9]{1,12}$'),
  refunded_amount numeric(20,6) NOT NULL DEFAULT 0 CHECK (refunded_amount >= 0 AND refunded_amount <= amount),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, sale_id, line_no),
  FOREIGN KEY (tenant_id, sale_id) REFERENCES pos_sales(tenant_id, id),
  FOREIGN KEY (tenant_id, method_id) REFERENCES pos_payment_methods(tenant_id, id),
  FOREIGN KEY (tenant_id, account) REFERENCES gl_accounts(tenant_id, code),
  CHECK (type = 'CASH' OR tendered = amount)
);

CREATE FUNCTION protect_pos_sale_tender() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' OR (NEW.id, NEW.tenant_id, NEW.sale_id, NEW.line_no, NEW.method_id, NEW.type, NEW.account,
                          NEW.amount, NEW.tendered, NEW.reference, NEW.card_last4, NEW.approval_code)
     IS DISTINCT FROM (OLD.id, OLD.tenant_id, OLD.sale_id, OLD.line_no, OLD.method_id, OLD.type, OLD.account,
                       OLD.amount, OLD.tendered, OLD.reference, OLD.card_last4, OLD.approval_code)
     OR NEW.refunded_amount < OLD.refunded_amount THEN
    RAISE EXCEPTION 'Tenders of a receipt are a permanent record';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_sale_tender_guard BEFORE UPDATE OR DELETE ON pos_sale_tenders
  FOR EACH ROW EXECUTE FUNCTION protect_pos_sale_tender();

-- ------------------------------------------------------------------ parked carts and void events
CREATE TABLE pos_parked_sales (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  register_id text NOT NULL,
  session_id text NOT NULL,
  note text NOT NULL DEFAULT '' CHECK (length(note) <= 120),
  cart jsonb NOT NULL,
  line_count integer NOT NULL CHECK (line_count > 0),
  total_amount numeric(20,6) NOT NULL CHECK (total_amount >= 0),
  status text NOT NULL DEFAULT 'PARKED' CHECK (status IN ('PARKED', 'RESUMED', 'CANCELLED')),
  parked_by text NOT NULL REFERENCES users(id),
  parked_at timestamptz NOT NULL DEFAULT now(),
  closed_by text REFERENCES users(id),
  closed_at timestamptz,
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, session_id) REFERENCES pos_sessions(tenant_id, id),
  CHECK ((status = 'PARKED') = (closed_at IS NULL))
);
CREATE INDEX pos_parked_sales_register ON pos_parked_sales(tenant_id, register_id, status, parked_at);

CREATE FUNCTION protect_pos_parked_sale() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Parked sales are kept as history';
  END IF;
  IF OLD.status <> 'PARKED' THEN
    RAISE EXCEPTION 'This parked sale was already resumed or cancelled';
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.register_id, NEW.session_id, NEW.note, NEW.cart, NEW.line_count, NEW.total_amount,
      NEW.parked_by, NEW.parked_at)
     IS DISTINCT FROM (OLD.id, OLD.tenant_id, OLD.register_id, OLD.session_id, OLD.note, OLD.cart, OLD.line_count,
                       OLD.total_amount, OLD.parked_by, OLD.parked_at) THEN
    RAISE EXCEPTION 'A parked sale is resumed or cancelled, never edited';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_parked_sale_guard BEFORE UPDATE OR DELETE ON pos_parked_sales
  FOR EACH ROW EXECUTE FUNCTION protect_pos_parked_sale();

-- A line removed from the cart or a cart abandoned before payment (loss-prevention history; no posting).
CREATE TABLE pos_void_events (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  register_id text NOT NULL,
  session_id text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('LINE', 'CART')),
  description text NOT NULL CHECK (length(btrim(description)) BETWEEN 1 AND 200),
  quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (quantity >= 0),
  amount numeric(20,6) NOT NULL CHECK (amount >= 0),
  reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 3 AND 200),
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, session_id) REFERENCES pos_sessions(tenant_id, id)
);
CREATE INDEX pos_void_events_session ON pos_void_events(tenant_id, session_id, created_at);
CREATE TRIGGER pos_void_events_immutable BEFORE UPDATE OR DELETE ON pos_void_events
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ returns, post-voids and refunds
CREATE TABLE pos_returns (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  register_id text NOT NULL,
  session_id text NOT NULL,
  return_no bigint NOT NULL CHECK (return_no > 0),
  number text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('RETURN', 'POST_VOID')),
  sale_id text,
  business_date date NOT NULL,
  customer_id text,
  reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 3 AND 200),
  override_id text,
  net_amount numeric(20,6) NOT NULL,
  tax_amount numeric(20,6) NOT NULL,
  total_amount numeric(20,6) NOT NULL CHECK (total_amount >= 0),
  cost_amount numeric(20,6) NOT NULL CHECK (cost_amount >= 0),
  entry_id text NOT NULL,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  UNIQUE (tenant_id, register_id, return_no),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, session_id) REFERENCES pos_sessions(tenant_id, id),
  FOREIGN KEY (tenant_id, sale_id) REFERENCES pos_sales(tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, override_id) REFERENCES pos_overrides(tenant_id, id),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK (kind <> 'POST_VOID' OR sale_id IS NOT NULL),
  CHECK (sale_id IS NOT NULL OR override_id IS NOT NULL),
  CHECK (total_amount = net_amount + tax_amount)
);
CREATE INDEX pos_returns_tenant_created ON pos_returns(tenant_id, created_at DESC, id DESC);
CREATE INDEX pos_returns_sale ON pos_returns(tenant_id, sale_id);
CREATE TRIGGER pos_returns_immutable BEFORE UPDATE OR DELETE ON pos_returns
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

ALTER TABLE pos_sales
  ADD CONSTRAINT pos_sales_void_return_fk FOREIGN KEY (tenant_id, void_return_id) REFERENCES pos_returns(tenant_id, id),
  ADD CONSTRAINT pos_sales_exchange_return_fk FOREIGN KEY (tenant_id, exchange_return_id)
    REFERENCES pos_returns(tenant_id, id),
  ADD CONSTRAINT pos_sales_parked_fk FOREIGN KEY (tenant_id, parked_id) REFERENCES pos_parked_sales(tenant_id, id);

-- restock: ORIGINAL_LOT (back into the issued lot at its issue cost), QUARANTINE (a new quarantined lot with a RETURN
-- inspection, for damaged goods or a return without a receipt), NONE (charges; nothing to restock).
CREATE TABLE pos_return_lines (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  return_id text NOT NULL,
  line_no integer NOT NULL CHECK (line_no > 0),
  sale_line_id text,
  kind text NOT NULL CHECK (kind IN ('ITEM', 'CHARGE')),
  item_id text,
  charge_code text,
  description text NOT NULL,
  unit text NOT NULL,
  factor numeric(20,6) NOT NULL CHECK (factor > 0),
  quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
  base_quantity numeric(20,6) NOT NULL CHECK (base_quantity > 0),
  amount numeric(20,6) NOT NULL CHECK (amount >= 0),
  net_amount numeric(20,6) NOT NULL,
  tax_amount numeric(20,6) NOT NULL,
  gross_amount numeric(20,6) NOT NULL,
  tax_code_id text,
  income_account text NOT NULL,
  restock text NOT NULL CHECK (restock IN ('ORIGINAL_LOT', 'QUARANTINE', 'NONE')),
  cost_amount numeric(20,6) NOT NULL DEFAULT 0 CHECK (cost_amount >= 0),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, return_id, line_no),
  FOREIGN KEY (tenant_id, return_id) REFERENCES pos_returns(tenant_id, id),
  FOREIGN KEY (tenant_id, sale_line_id) REFERENCES pos_sale_lines(tenant_id, id),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
  FOREIGN KEY (tenant_id, tax_code_id) REFERENCES tax_codes(tenant_id, id),
  FOREIGN KEY (tenant_id, income_account) REFERENCES gl_accounts(tenant_id, code),
  CHECK ((kind = 'ITEM') = (item_id IS NOT NULL)),
  CHECK ((kind = 'CHARGE') = (restock = 'NONE')),
  CHECK (gross_amount = net_amount + tax_amount)
);
CREATE TRIGGER pos_return_lines_immutable BEFORE UPDATE OR DELETE ON pos_return_lines
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

CREATE TABLE pos_return_lots (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  return_line_id text NOT NULL,
  lot_id text NOT NULL,
  source_lot_id text,
  quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
  cost_amount numeric(20,6) NOT NULL CHECK (cost_amount >= 0),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, return_line_id) REFERENCES pos_return_lines(tenant_id, id),
  FOREIGN KEY (tenant_id, lot_id) REFERENCES lots(tenant_id, id),
  FOREIGN KEY (tenant_id, source_lot_id) REFERENCES lots(tenant_id, id)
);
CREATE TRIGGER pos_return_lots_immutable BEFORE UPDATE OR DELETE ON pos_return_lots
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- How a return was paid back: CASH from the drawer, CARD/BANK back to the original tender, STORE_CREDIT as a new
-- customer advance (receipt_id), ON_ACCOUNT as an advance applied to the sale's open invoice (receipt_id).
CREATE TABLE pos_refunds (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  return_id text NOT NULL,
  line_no integer NOT NULL CHECK (line_no > 0),
  method_id text NOT NULL,
  type text NOT NULL CHECK (type IN ('CASH', 'CARD', 'BANK', 'ON_ACCOUNT', 'STORE_CREDIT')),
  account text NOT NULL,
  amount numeric(20,6) NOT NULL CHECK (amount > 0),
  sale_tender_id text,
  receipt_id text,
  reference text CHECK (reference IS NULL OR length(reference) <= 80),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, return_id, line_no),
  FOREIGN KEY (tenant_id, return_id) REFERENCES pos_returns(tenant_id, id),
  FOREIGN KEY (tenant_id, method_id) REFERENCES pos_payment_methods(tenant_id, id),
  FOREIGN KEY (tenant_id, account) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, sale_tender_id) REFERENCES pos_sale_tenders(tenant_id, id),
  FOREIGN KEY (tenant_id, receipt_id) REFERENCES customer_receipts(tenant_id, id),
  CHECK (type NOT IN ('ON_ACCOUNT', 'STORE_CREDIT') OR receipt_id IS NOT NULL)
);
CREATE TRIGGER pos_refunds_immutable BEFORE UPDATE OR DELETE ON pos_refunds
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
