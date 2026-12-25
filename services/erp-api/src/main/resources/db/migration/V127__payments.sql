-- V127 (Phase B4, plan MB-20c + MB-27d): Sri Lankan payments. Sandbox and test only: no merchant account is configured
-- by this migration and nothing here calls a provider. docs/security/PAYMENTS.md is the threat model.
--
-- * payment_intents: one row per online or QR payment (MB-27d states CREATED → PENDING → SUCCEEDED / FAILED / EXPIRED /
--   REFUNDED), linked to a cake order or booking deposit (pos_pickup_orders, also the pay-by-link of a cash-on-delivery
--   order), a customer invoice or, for LankaQR at the till, the POS sale and its V118 bank transfer. The amount and
--   currency never change. No card number, expiry or CVV is ever stored: PayHere is a hosted checkout and reports only
--   the payment method. A PayHere link is opened through an unguessable token whose SHA-256 alone is stored.
--   The ledger moves only on SUCCEEDED (Dr ONLINE_PAYMENT_CLEARING through a receivables receipt); a payout moves the
--   clearing account to the bank (Dr bank, Dr PAYMENT_PROVIDER_FEES / Cr ONLINE_PAYMENT_CLEARING).
-- * payment_intent_events: every state change and every provider notification, append-only. A provider event key is
--   recorded once per workspace, so a duplicate notification changes nothing.
-- * payment_payouts: a provider payout received in the bank for a set of succeeded intents.
-- * payment_settings: one row per workspace: LankaQR merchant data (from the client's acquiring bank), which BANK
--   method is LankaQR, the cake-order deposit percentage and how long a payment link stays open.
-- * pos_register_methods: which payment methods a register takes (no rows = all of them, as before V127).
-- * pos_card_settlements: the card terminal's end-of-day batch per register and business date against the till's card
--   tenders; a difference is flagged in the MB-27f daily reconciliation.
-- * pos_sale_tenders gains card_brand and terminal_id (CARD tenders only; never more than the last four digits).
--
-- Two reviewed SECURITY DEFINER lookups (the V120 pattern; RLS.md lists them): the workspace of a payment link token
-- hash (the public payment page) and of a PayHere order id (the notify webhook, after its signature check).

SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ chart: two new posting codes
-- Own seed function and tenant trigger (the V46/V84/V118 pattern); an existing account with the code is left as it is.
-- The trigger name sorts after tenant_chart_of_accounts, so the headers exist when a new tenant's accounts are linked.
CREATE FUNCTION seed_payment_accounts(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO gl_accounts(id, tenant_id, code, name, type, contra, postable, system, description)
  VALUES (gen_random_uuid()::text, p_tenant, 'ONLINE_PAYMENT_CLEARING', 'Online payments awaiting payout',
          'ASSET', false, true, true,
          'Online payments (PayHere) confirmed by the provider, until its payout reaches the bank (V127)')
  ON CONFLICT (tenant_id, code) DO NOTHING;
  INSERT INTO gl_accounts(id, tenant_id, code, name, type, contra, postable, system, description)
  VALUES (gen_random_uuid()::text, p_tenant, 'PAYMENT_PROVIDER_FEES', 'Payment provider fees',
          'EXPENSE', false, true, true, 'Fees a payment provider keeps from its payouts (V127)')
  ON CONFLICT (tenant_id, code) DO NOTHING;
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'ONLINE_PAYMENT_CLEARING' AND g.parent_id IS NULL AND g.type = 'ASSET'
    AND p.tenant_id = p_tenant AND p.code = 'ASSETS' AND NOT p.postable AND p.type = 'ASSET';
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'PAYMENT_PROVIDER_FEES' AND g.parent_id IS NULL AND g.type = 'EXPENSE'
    AND p.tenant_id = p_tenant AND p.code = 'EXPENSES' AND NOT p.postable AND p.type = 'EXPENSE';
END $$;

CREATE FUNCTION seed_tenant_payment_accounts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_payment_accounts(NEW.id);
  RETURN NULL;
END $$;
CREATE TRIGGER tenant_payment_accounts AFTER INSERT ON tenants
  FOR EACH ROW EXECUTE FUNCTION seed_tenant_payment_accounts();

-- The backfill writes every workspace's chart as the migration role, which FORCE subjects to the workspace policy
-- (RLS.md, "Adding a table"): lifted for this statement only.
ALTER TABLE gl_accounts NO FORCE ROW LEVEL SECURITY;
SELECT seed_payment_accounts(id) FROM tenants;
ALTER TABLE gl_accounts FORCE ROW LEVEL SECURITY;

-- ------------------------------------------------------------------ card tenders: brand and terminal
-- The terminal's approval code and the last four digits exist since V84; nothing more of a card is ever kept.
ALTER TABLE pos_sale_tenders ADD COLUMN card_brand text
  CHECK (card_brand IS NULL OR card_brand IN ('VISA', 'MASTERCARD', 'AMEX', 'UNIONPAY', 'JCB', 'DISCOVER', 'DINERS',
                                              'LANKAPAY', 'OTHER'));
ALTER TABLE pos_sale_tenders ADD COLUMN terminal_id text
  CHECK (terminal_id IS NULL OR terminal_id ~ '^[A-Za-z0-9_-]{1,20}$');
ALTER TABLE pos_sale_tenders ADD CONSTRAINT pos_sale_tenders_card_fields
  CHECK ((card_brand IS NULL AND terminal_id IS NULL) OR type = 'CARD');

-- V84's protect_pos_sale_tender freezes the V84 columns; the two new ones are frozen the same way here.
CREATE FUNCTION protect_pos_sale_tender_card() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF (NEW.card_brand, NEW.terminal_id) IS DISTINCT FROM (OLD.card_brand, OLD.terminal_id) THEN
    RAISE EXCEPTION 'Tenders of a receipt are a permanent record';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_sale_tender_card_fixed BEFORE UPDATE OF card_brand, terminal_id ON pos_sale_tenders
  FOR EACH ROW EXECUTE FUNCTION protect_pos_sale_tender_card();

-- ------------------------------------------------------------------ settings
-- LankaQR: the acquiring bank gives the merchant its account template (tag 26–51, the network's globally unique
-- identifier and the merchant ID), the merchant category code, and approves the name and city printed in the code.
-- Every value is printable ASCII (EMVCo "ans"). lankaqr_static_only shows the bank's static code (no amount) instead of
-- a dynamic one.
CREATE TABLE payment_settings (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  lankaqr_enabled boolean NOT NULL DEFAULT false,
  lankaqr_method_id text,
  lankaqr_account_tag text NOT NULL DEFAULT '26' CHECK (lankaqr_account_tag ~ '^(2[6-9]|[34][0-9]|5[01])$'),
  lankaqr_gui text CHECK (lankaqr_gui IS NULL OR lankaqr_gui ~ '^[A-Za-z0-9.-]{1,32}$'),
  lankaqr_merchant_id text CHECK (lankaqr_merchant_id IS NULL OR lankaqr_merchant_id ~ '^[A-Za-z0-9.-]{1,32}$'),
  lankaqr_merchant_name text CHECK (lankaqr_merchant_name IS NULL OR lankaqr_merchant_name ~ '^[ -~]{1,25}$'),
  lankaqr_merchant_city text CHECK (lankaqr_merchant_city IS NULL OR lankaqr_merchant_city ~ '^[ -~]{1,15}$'),
  lankaqr_mcc text NOT NULL DEFAULT '5462' CHECK (lankaqr_mcc ~ '^[0-9]{4}$'),
  lankaqr_static_only boolean NOT NULL DEFAULT false,
  online_enabled boolean NOT NULL DEFAULT false,
  deposit_percent numeric(5,2) NOT NULL DEFAULT 50 CHECK (deposit_percent > 0 AND deposit_percent <= 100),
  link_valid_hours integer NOT NULL DEFAULT 72 CHECK (link_valid_hours BETWEEN 1 AND 720),
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id),
  FOREIGN KEY (tenant_id, lankaqr_method_id) REFERENCES pos_payment_methods(tenant_id, id),
  CHECK (NOT lankaqr_enabled OR (lankaqr_method_id IS NOT NULL AND lankaqr_gui IS NOT NULL
                                 AND lankaqr_merchant_id IS NOT NULL AND lankaqr_merchant_name IS NOT NULL
                                 AND lankaqr_merchant_city IS NOT NULL))
);
CREATE TRIGGER payment_settings_truncate_guard BEFORE TRUNCATE ON payment_settings
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
ALTER TABLE payment_settings ENABLE ROW LEVEL SECURITY;
ALTER TABLE payment_settings FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON payment_settings
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- The LankaQR method is a BANK method whose transfers are verified (V118): the till's QR payment is then recorded
-- pending verification like every bank transfer, and Finance verifies it against the bank statement.
CREATE FUNCTION payment_settings_rules() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.lankaqr_method_id IS NOT NULL AND NOT EXISTS (
      SELECT 1 FROM pos_payment_methods m
      JOIN pos_transfer_settings t ON t.tenant_id = m.tenant_id AND t.method_id = m.id AND t.enabled
      WHERE m.tenant_id = NEW.tenant_id AND m.id = NEW.lankaqr_method_id AND m.type = 'BANK') THEN
    RAISE EXCEPTION 'LankaQR needs a bank transfer method with transfer verification turned on (Point of sale → Registers & payment methods)';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER payment_settings_lankaqr_method BEFORE INSERT OR UPDATE ON payment_settings
  FOR EACH ROW EXECUTE FUNCTION payment_settings_rules();

-- ------------------------------------------------------------------ register tenders
-- A register with no rows takes every active method (the behaviour before V127); with rows, only those.
CREATE TABLE pos_register_methods (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  register_id text NOT NULL,
  method_id text NOT NULL,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, register_id, method_id),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, method_id) REFERENCES pos_payment_methods(tenant_id, id)
);
ALTER TABLE pos_register_methods ENABLE ROW LEVEL SECURITY;
ALTER TABLE pos_register_methods FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON pos_register_methods
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ payouts
-- A provider payout of succeeded intents received in a bank account: gross (the intents) = fees + net (the bank credit).
CREATE TABLE payment_payouts (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  company_id text NOT NULL,
  number text NOT NULL,
  provider text NOT NULL CHECK (provider IN ('PAYHERE')),
  payout_date date NOT NULL,
  bank_account_id text NOT NULL,
  bank_account_code text NOT NULL,
  gross numeric(20,2) NOT NULL CHECK (gross > 0),
  fees numeric(20,2) NOT NULL CHECK (fees >= 0),
  net numeric(20,2) NOT NULL CHECK (net > 0),
  reference text NOT NULL CHECK (length(btrim(reference)) BETWEEN 1 AND 80),
  intents integer NOT NULL CHECK (intents > 0),
  entry_id text NOT NULL,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
  FOREIGN KEY (tenant_id, bank_account_id) REFERENCES bank_accounts(tenant_id, id),
  FOREIGN KEY (tenant_id, bank_account_code) REFERENCES gl_accounts(tenant_id, code),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  CHECK (gross = fees + net)
);
-- A provider's payout reference is recorded once per workspace.
CREATE UNIQUE INDEX payment_payouts_reference_once ON payment_payouts(tenant_id, provider, upper(btrim(reference)));
CREATE INDEX payment_payouts_date ON payment_payouts(tenant_id, payout_date DESC, id DESC);
CREATE TRIGGER payment_payouts_immutable BEFORE UPDATE OR DELETE ON payment_payouts
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER payment_payouts_truncate_guard BEFORE TRUNCATE ON payment_payouts
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER a0_company_fill BEFORE INSERT ON payment_payouts FOR EACH ROW EXECUTE FUNCTION company_fill();
ALTER TABLE payment_payouts ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON payment_payouts
  FOR EACH ROW EXECUTE FUNCTION keep_company_id();
ALTER TABLE payment_payouts ENABLE ROW LEVEL SECURITY;
ALTER TABLE payment_payouts FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON payment_payouts
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ intents
CREATE TABLE payment_intents (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  company_id text NOT NULL,
  number text NOT NULL CHECK (length(number) BETWEEN 3 AND 60),
  provider text NOT NULL CHECK (provider IN ('PAYHERE', 'LANKAQR')),
  purpose text NOT NULL CHECK (purpose IN ('DEPOSIT', 'INVOICE', 'POS_SALE')),
  pickup_id text,
  invoice_id text,
  sale_id text,
  transfer_id text,
  customer_id text,
  amount numeric(20,2) NOT NULL CHECK (amount > 0),
  currency text NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
  reference text CHECK (reference IS NULL OR length(reference) <= 80),
  status text NOT NULL DEFAULT 'CREATED'
    CHECK (status IN ('CREATED', 'PENDING', 'SUCCEEDED', 'FAILED', 'EXPIRED', 'REFUNDED')),
  status_note text CHECK (status_note IS NULL OR length(status_note) <= 400),
  -- PayHere links: SHA-256 (hex) of the link token; the token is derived on the server and never stored.
  token_hash text CHECK (token_hash IS NULL OR token_hash ~ '^[0-9a-f]{64}$'),
  link_version integer NOT NULL DEFAULT 1 CHECK (link_version >= 1),
  expires_at timestamptz,
  -- What the provider reported: its payment id, method (VISA, MASTER, EZCASH, …), amount and currency. No card data.
  provider_payment_id text CHECK (provider_payment_id IS NULL OR provider_payment_id ~ '^[A-Za-z0-9_-]{1,64}$'),
  provider_method text CHECK (provider_method IS NULL OR provider_method ~ '^[A-Z0-9_]{1,20}$'),
  paid_amount numeric(20,2),
  paid_currency text,
  receipt_id text,
  entry_id text,
  succeeded_at timestamptz,
  -- Money taken for an order that was no longer open is kept as the customer's credit and flagged here.
  attention text CHECK (attention IS NULL OR attention IN ('ORDER_CLOSED', 'AMOUNT_MISMATCH', 'DUPLICATE_PAYMENT', 'CHARGEBACK')),
  refund_reference text CHECK (refund_reference IS NULL OR length(btrim(refund_reference)) BETWEEN 1 AND 80),
  refund_note text CHECK (refund_note IS NULL OR length(btrim(refund_note)) BETWEEN 3 AND 400),
  refunded_by text REFERENCES users(id),
  refunded_at timestamptz,
  payout_id text,
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, company_id) REFERENCES companies(tenant_id, id),
  FOREIGN KEY (tenant_id, pickup_id) REFERENCES pos_pickup_orders(tenant_id, id),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES customer_invoices(tenant_id, id),
  FOREIGN KEY (tenant_id, sale_id) REFERENCES pos_sales(tenant_id, id),
  FOREIGN KEY (tenant_id, transfer_id) REFERENCES pos_bank_transfers(tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, receipt_id) REFERENCES customer_receipts(tenant_id, id),
  FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
  FOREIGN KEY (tenant_id, payout_id) REFERENCES payment_payouts(tenant_id, id),
  CHECK ((purpose = 'DEPOSIT') = (pickup_id IS NOT NULL)),
  CHECK ((purpose = 'INVOICE') = (invoice_id IS NOT NULL)),
  CHECK ((purpose = 'POS_SALE') = (sale_id IS NOT NULL)),
  CHECK ((provider = 'LANKAQR') = (transfer_id IS NOT NULL)),
  CHECK (provider <> 'LANKAQR' OR (purpose = 'POS_SALE' AND token_hash IS NULL)),
  CHECK (provider <> 'PAYHERE' OR (purpose IN ('DEPOSIT', 'INVOICE') AND token_hash IS NOT NULL
                                   AND expires_at IS NOT NULL AND customer_id IS NOT NULL)),
  -- MB-27d: the ledger moves only on success.
  CHECK (status <> 'SUCCEEDED' OR succeeded_at IS NOT NULL),
  CHECK (succeeded_at IS NULL OR status IN ('SUCCEEDED', 'REFUNDED')),
  CHECK (entry_id IS NULL OR status IN ('SUCCEEDED', 'REFUNDED')),
  CHECK (provider <> 'PAYHERE' OR (status IN ('SUCCEEDED', 'REFUNDED'))
         = (entry_id IS NOT NULL AND receipt_id IS NOT NULL AND provider_payment_id IS NOT NULL)),
  CHECK ((status = 'REFUNDED') = (refunded_at IS NOT NULL)),
  CHECK (provider <> 'PAYHERE' OR status <> 'REFUNDED' OR (refund_reference IS NOT NULL AND refunded_by IS NOT NULL)),
  CHECK (payout_id IS NULL OR (provider = 'PAYHERE' AND status IN ('SUCCEEDED', 'REFUNDED')))
);
CREATE UNIQUE INDEX payment_intents_token_once ON payment_intents(token_hash) WHERE token_hash IS NOT NULL;
CREATE UNIQUE INDEX payment_intents_provider_payment_once ON payment_intents(tenant_id, provider, provider_payment_id)
  WHERE provider_payment_id IS NOT NULL;
CREATE UNIQUE INDEX payment_intents_transfer_once ON payment_intents(tenant_id, transfer_id) WHERE transfer_id IS NOT NULL;
-- One open payment link per order and per invoice.
CREATE UNIQUE INDEX payment_intents_one_open_deposit ON payment_intents(tenant_id, pickup_id)
  WHERE pickup_id IS NOT NULL AND status IN ('CREATED', 'PENDING', 'FAILED');
CREATE UNIQUE INDEX payment_intents_one_open_invoice ON payment_intents(tenant_id, invoice_id)
  WHERE invoice_id IS NOT NULL AND status IN ('CREATED', 'PENDING', 'FAILED');
CREATE INDEX payment_intents_created ON payment_intents(tenant_id, created_at DESC, id DESC);
CREATE INDEX payment_intents_status ON payment_intents(tenant_id, status, created_at DESC, id DESC);
CREATE INDEX payment_intents_pickup ON payment_intents(tenant_id, pickup_id) WHERE pickup_id IS NOT NULL;
CREATE INDEX payment_intents_unpaid_out ON payment_intents(tenant_id, succeeded_at)
  WHERE provider = 'PAYHERE' AND status = 'SUCCEEDED' AND payout_id IS NULL;

-- MB-27d transitions. A provider-confirmed success is accepted even after a failure or the link's expiry (the money was
-- taken); a refunded intent is final; LankaQR follows its V118 transfer (a pending transfer can be refunded whole).
CREATE FUNCTION protect_payment_intent() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Payment % is a permanent record', OLD.number;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.number, NEW.provider, NEW.purpose, NEW.pickup_id, NEW.invoice_id, NEW.sale_id,
      NEW.transfer_id, NEW.customer_id, NEW.amount, NEW.currency, NEW.created_by, NEW.created_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.number, OLD.provider, OLD.purpose, OLD.pickup_id, OLD.invoice_id, OLD.sale_id,
      OLD.transfer_id, OLD.customer_id, OLD.amount, OLD.currency, OLD.created_by, OLD.created_at) THEN
    RAISE EXCEPTION 'Payment % keeps its amount, currency, provider and what it pays for', OLD.number;
  END IF;
  IF OLD.status = 'REFUNDED' THEN
    RAISE EXCEPTION 'Payment % is refunded; its record is final', OLD.number;
  END IF;
  IF NEW.status IS DISTINCT FROM OLD.status AND NOT (
       (OLD.status = 'CREATED' AND NEW.status IN ('PENDING', 'SUCCEEDED', 'FAILED', 'EXPIRED'))
    OR (OLD.status = 'PENDING' AND NEW.status IN ('SUCCEEDED', 'FAILED', 'EXPIRED'))
    OR (OLD.status = 'PENDING' AND NEW.status = 'REFUNDED' AND OLD.provider = 'LANKAQR')
    OR (OLD.status = 'FAILED' AND NEW.status IN ('PENDING', 'SUCCEEDED', 'EXPIRED') AND OLD.provider = 'PAYHERE')
    OR (OLD.status = 'EXPIRED' AND NEW.status = 'SUCCEEDED' AND OLD.provider = 'PAYHERE')
    OR (OLD.status = 'SUCCEEDED' AND NEW.status = 'REFUNDED')) THEN
    RAISE EXCEPTION 'Payment % cannot go from % to %', OLD.number, lower(OLD.status), lower(NEW.status);
  END IF;
  IF OLD.status IN ('SUCCEEDED') AND (NEW.provider_payment_id, NEW.receipt_id, NEW.entry_id, NEW.succeeded_at,
                                       NEW.paid_amount, NEW.paid_currency)
       IS DISTINCT FROM (OLD.provider_payment_id, OLD.receipt_id, OLD.entry_id, OLD.succeeded_at, OLD.paid_amount,
                         OLD.paid_currency) THEN
    RAISE EXCEPTION 'Payment % succeeded; what the provider confirmed is final', OLD.number;
  END IF;
  IF NEW.payout_id IS DISTINCT FROM OLD.payout_id AND OLD.payout_id IS NOT NULL THEN
    RAISE EXCEPTION 'Payment % is already in payout', OLD.number;
  END IF;
  IF NEW.token_hash IS DISTINCT FROM OLD.token_hash
     AND (OLD.status NOT IN ('CREATED', 'PENDING', 'FAILED') OR NEW.link_version <= OLD.link_version) THEN
    RAISE EXCEPTION 'The link of payment % can only be renewed while it is open', OLD.number;
  END IF;
  NEW.updated_at := now();
  RETURN NEW;
END $$;
CREATE TRIGGER payment_intent_guard BEFORE UPDATE OR DELETE ON payment_intents
  FOR EACH ROW EXECUTE FUNCTION protect_payment_intent();
CREATE TRIGGER payment_intents_truncate_guard BEFORE TRUNCATE ON payment_intents
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER a0_company_fill BEFORE INSERT ON payment_intents FOR EACH ROW EXECUTE FUNCTION company_fill();
ALTER TABLE payment_intents ENABLE ALWAYS TRIGGER a0_company_fill;
CREATE TRIGGER a0_company_fixed BEFORE UPDATE OF company_id ON payment_intents
  FOR EACH ROW EXECUTE FUNCTION keep_company_id();
ALTER TABLE payment_intents ENABLE ROW LEVEL SECURITY;
ALTER TABLE payment_intents FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON payment_intents
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
-- Read only inside workspace_of_payment_link / workspace_of_payment_order below (V120 pattern, owner only).
DO $$
BEGIN
  EXECUTE format('CREATE POLICY platform_access ON payment_intents FOR SELECT TO %I'
                 ' USING (current_setting(''app.platform_access'', true) = ''on'')', current_user);
END $$;

-- ------------------------------------------------------------------ the state history
CREATE TABLE payment_intent_events (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  intent_id text NOT NULL,
  source text NOT NULL CHECK (source IN ('COMMAND', 'WEBHOOK', 'PUBLIC', 'TILL', 'TRANSFER')),
  outcome text NOT NULL CHECK (outcome IN ('CHANGED', 'NOTED', 'IGNORED', 'REJECTED')),
  from_status text,
  to_status text,
  provider_event_key text CHECK (provider_event_key IS NULL OR length(provider_event_key) BETWEEN 1 AND 120),
  provider_status text CHECK (provider_status IS NULL OR length(provider_status) <= 20),
  amount numeric(20,2),
  currency text,
  detail text NOT NULL CHECK (length(detail) BETWEEN 1 AND 400),
  actor_id text,
  -- clock_timestamp, not now(): several events in one transaction must keep their order in the timeline.
  created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, intent_id) REFERENCES payment_intents(tenant_id, id),
  CHECK ((outcome = 'CHANGED') = (to_status IS NOT NULL AND to_status IS DISTINCT FROM from_status))
);
-- A provider notification is processed once (duplicate deliveries find their key).
CREATE UNIQUE INDEX payment_intent_events_provider_once ON payment_intent_events(tenant_id, provider_event_key)
  WHERE provider_event_key IS NOT NULL;
CREATE INDEX payment_intent_events_intent ON payment_intent_events(tenant_id, intent_id, created_at, id);
CREATE TRIGGER payment_intent_events_immutable BEFORE UPDATE OR DELETE ON payment_intent_events
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER payment_intent_events_truncate_guard BEFORE TRUNCATE ON payment_intent_events
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
ALTER TABLE payment_intent_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE payment_intent_events FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON payment_intent_events
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ LankaQR at the till follows its V118 transfer
-- A tender on the workspace's LankaQR method opens a pending transfer (V118); the same transaction records the QR
-- payment as a PENDING intent. Verification, rejection, expiry and a whole refund of the transfer move the intent to
-- SUCCEEDED, FAILED, EXPIRED and REFUNDED, whichever command or path decides the transfer.
CREATE FUNCTION open_lankaqr_intent() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_id text := gen_random_uuid()::text;
BEGIN
  IF NOT EXISTS (SELECT 1 FROM payment_settings s
                 WHERE s.tenant_id = NEW.tenant_id AND s.lankaqr_method_id = NEW.method_id) THEN
    RETURN NULL;
  END IF;
  INSERT INTO payment_intents(id, tenant_id, number, provider, purpose, sale_id, transfer_id, amount, currency,
                              reference, status, created_by)
  SELECT v_id, NEW.tenant_id, 'QR-' || NEW.number, 'LANKAQR', 'POS_SALE', NEW.sale_id, NEW.id, NEW.amount, t.currency,
         NEW.reference, 'PENDING', NEW.cashier_id
  FROM tenants t WHERE t.id = NEW.tenant_id;
  INSERT INTO payment_intent_events(id, tenant_id, intent_id, source, outcome, from_status, to_status, amount, detail,
                                    actor_id)
  VALUES (gen_random_uuid()::text, NEW.tenant_id, v_id, 'TILL', 'CHANGED', NULL, 'PENDING', NEW.amount,
          'LankaQR payment ' || NEW.reference || ' confirmed at the till; awaiting verification against the bank statement',
          NEW.cashier_id);
  RETURN NULL;
END $$;
CREATE TRIGGER pos_bank_transfer_lankaqr_intent AFTER INSERT ON pos_bank_transfers
  FOR EACH ROW EXECUTE FUNCTION open_lankaqr_intent();

CREATE FUNCTION follow_lankaqr_transfer() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v record;
  v_status text;
BEGIN
  IF NEW.status IS NOT DISTINCT FROM OLD.status THEN
    RETURN NULL;
  END IF;
  SELECT * INTO v FROM payment_intents WHERE tenant_id = NEW.tenant_id AND transfer_id = NEW.id FOR UPDATE;
  IF NOT FOUND THEN
    RETURN NULL;
  END IF;
  v_status := CASE NEW.status WHEN 'VERIFIED' THEN 'SUCCEEDED' WHEN 'REJECTED' THEN 'FAILED'
                              WHEN 'EXPIRED' THEN 'EXPIRED' WHEN 'REFUNDED' THEN 'REFUNDED' END;
  IF v_status IS NULL OR v_status = v.status THEN
    RETURN NULL;
  END IF;
  UPDATE payment_intents
  SET status = v_status, status_note = NEW.note,
      succeeded_at = CASE WHEN v_status = 'SUCCEEDED' THEN now() ELSE succeeded_at END,
      refunded_at = CASE WHEN v_status = 'REFUNDED' THEN now() END,
      paid_amount = CASE WHEN v_status = 'SUCCEEDED' THEN NEW.bank_amount ELSE paid_amount END
  WHERE tenant_id = v.tenant_id AND id = v.id;
  INSERT INTO payment_intent_events(id, tenant_id, intent_id, source, outcome, from_status, to_status, amount, detail,
                                    actor_id)
  VALUES (gen_random_uuid()::text, NEW.tenant_id, v.id, 'TRANSFER', 'CHANGED', v.status, v_status,
          COALESCE(NEW.bank_amount, NEW.amount),
          'Bank transfer ' || NEW.number || ' ' || lower(NEW.status) || COALESCE(': ' || left(NEW.note, 300), ''),
          NEW.decided_by);
  RETURN NULL;
END $$;
CREATE TRIGGER pos_bank_transfer_lankaqr_status AFTER UPDATE OF status ON pos_bank_transfers
  FOR EACH ROW EXECUTE FUNCTION follow_lankaqr_transfer();

-- ------------------------------------------------------------------ card settlements
-- The card terminal's end-of-day batch of a register and business date (one current row; a recount supersedes it).
-- till_total and till_count are the register's card tenders less card refunds of that day when it was recorded; the
-- daily reconciliation recomputes them and flags any difference against batch_total.
CREATE TABLE pos_card_settlements (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL,
  register_id text NOT NULL,
  business_date date NOT NULL,
  terminal_id text NOT NULL CHECK (terminal_id ~ '^[A-Za-z0-9_-]{1,20}$'),
  batch_number text NOT NULL CHECK (batch_number ~ '^[A-Za-z0-9_-]{1,20}$'),
  batch_total numeric(20,2) NOT NULL CHECK (batch_total >= 0),
  batch_count integer NOT NULL CHECK (batch_count >= 0),
  till_total numeric(20,2) NOT NULL,
  till_count integer NOT NULL CHECK (till_count >= 0),
  difference numeric(20,2) NOT NULL,
  status text NOT NULL CHECK (status IN ('MATCHED', 'DIFFERENCE', 'SUPERSEDED')),
  note text CHECK (note IS NULL OR length(btrim(note)) BETWEEN 3 AND 400),
  source text NOT NULL DEFAULT 'MANUAL' CHECK (source IN ('MANUAL', 'TERMINAL')),
  recorded_by text NOT NULL REFERENCES users(id),
  recorded_at timestamptz NOT NULL DEFAULT now(),
  superseded_at timestamptz,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  CHECK (difference = batch_total - till_total),
  CHECK (status = 'SUPERSEDED' OR (status = 'MATCHED') = (difference = 0)),
  CHECK (status <> 'DIFFERENCE' OR note IS NOT NULL),
  CHECK ((status = 'SUPERSEDED') = (superseded_at IS NOT NULL))
);
CREATE UNIQUE INDEX pos_card_settlements_current ON pos_card_settlements(tenant_id, register_id, business_date)
  WHERE status <> 'SUPERSEDED';
CREATE INDEX pos_card_settlements_day ON pos_card_settlements(tenant_id, business_date DESC, register_id);

-- A settlement only ever becomes SUPERSEDED (by a recount); never deleted.
CREATE FUNCTION protect_pos_card_settlement() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Card settlement % is a permanent record', OLD.number;
  END IF;
  IF OLD.status = 'SUPERSEDED' OR NEW.status <> 'SUPERSEDED'
     OR (NEW.id, NEW.tenant_id, NEW.number, NEW.register_id, NEW.business_date, NEW.terminal_id, NEW.batch_number,
         NEW.batch_total, NEW.batch_count, NEW.till_total, NEW.till_count, NEW.difference, NEW.note, NEW.source,
         NEW.recorded_by, NEW.recorded_at)
        IS DISTINCT FROM
        (OLD.id, OLD.tenant_id, OLD.number, OLD.register_id, OLD.business_date, OLD.terminal_id, OLD.batch_number,
         OLD.batch_total, OLD.batch_count, OLD.till_total, OLD.till_count, OLD.difference, OLD.note, OLD.source,
         OLD.recorded_by, OLD.recorded_at) THEN
    RAISE EXCEPTION 'Card settlement % is final; record a recount instead', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_card_settlement_guard BEFORE UPDATE OR DELETE ON pos_card_settlements
  FOR EACH ROW EXECUTE FUNCTION protect_pos_card_settlement();
CREATE TRIGGER pos_card_settlements_truncate_guard BEFORE TRUNCATE ON pos_card_settlements
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
ALTER TABLE pos_card_settlements ENABLE ROW LEVEL SECURITY;
ALTER TABLE pos_card_settlements FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON pos_card_settlements
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ public lookups (reviewed, docs/security/RLS.md)
-- The workspace of a payment link: the public page sends the token, the API hashes it and asks here. Only the workspace
-- id is returned; the page then reads the intent inside that workspace's row-level security.
CREATE FUNCTION workspace_of_payment_link(p_token_hash text) RETURNS text
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
  v_workspace text;
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  SELECT i.tenant_id INTO v_workspace FROM public.payment_intents i
  WHERE i.token_hash = p_token_hash AND i.provider = 'PAYHERE' LIMIT 1;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
  RETURN v_workspace;
END $$;

-- The workspace of a PayHere order id (the intent id), asked by the notify webhook only after the notification's
-- md5sig matched the merchant secret.
CREATE FUNCTION workspace_of_payment_order(p_order_id text) RETURNS text
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
  v_workspace text;
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  SELECT i.tenant_id INTO v_workspace FROM public.payment_intents i
  WHERE i.id = p_order_id AND i.provider = 'PAYHERE' LIMIT 1;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
  RETURN v_workspace;
END $$;

REVOKE ALL ON FUNCTION workspace_of_payment_link(text) FROM PUBLIC;
REVOKE ALL ON FUNCTION workspace_of_payment_order(text) FROM PUBLIC;
