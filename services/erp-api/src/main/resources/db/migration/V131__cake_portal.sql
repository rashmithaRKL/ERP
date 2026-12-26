-- V131 (Phase C11): the customer cake design portal. A shop's public order page (/order/<slug>, or a share link
-- /order#<token> for WhatsApp and Facebook) where a customer builds a cake (shape and size, flavour and filling, icing,
-- a message, up to three reference photos, a pickup date and time) and sends it as a request. The price is computed on
-- the server from the owner's portal price list; nothing the browser says about money is trusted.
--
-- * cake_portal_settings: one row per workspace: on/off, the public slug, the share-link version (its token is derived
--   on the server and only its SHA-256 is stored), the register whose warehouse bakes the cakes, lead time, opening
--   days and hours, the daily cake limit, the deposit rule (percentage, default 50 %, or a fixed amount), the message
--   limit and price, and how the deposit is paid (a PayHere link and/or a bank transfer under a V118 BANK method).
-- * cake_portal_products: the orderable cakes with their options and prices (sizes with a base price; shapes,
--   flavours, fillings and icings with extras), checked by the API.
-- * cake_portal_requests: the customer's request: REQUESTED (the owner reviews) → AWAITING_DEPOSIT (accepted) or
--   CHANGE_PROPOSED (a new price or date the customer accepts or turns down on the status page) or DECLINED; then
--   CONFIRMED when the deposit is confirmed (the PayHere notification, or Finance verifying the bank transfer against
--   a bank statement line), which books a normal cake order (pos_pickup_orders) holding the deposit as its advance. The
--   customer's status page is opened by a token whose SHA-256 alone is stored.
-- * cake_portal_photos: up to three reference photos per request (JPEG, PNG or WebP, at most 300 KB each), in the
--   database like the V119 product photos.
-- * cake_portal_events: the request's timeline, append-only.
-- * payment_intents gains the PORTAL_DEPOSIT purpose and portal_request_id (the V127 PayHere link of a request).
--
-- Two reviewed SECURITY DEFINER lookups (the V120/V127 pattern; RLS.md lists them): the workspace of a portal by slug
-- or share-token hash (only while the portal is on), and the workspace of a request by its status-token hash.
-- Workspace-level tables, like the cake orders they become (not company-owned).

SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ settings
CREATE TABLE cake_portal_settings (
  tenant_id text PRIMARY KEY REFERENCES tenants(id),
  enabled boolean NOT NULL DEFAULT false,
  slug text UNIQUE CHECK (slug IS NULL OR slug ~ '^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$'),
  share_version integer NOT NULL DEFAULT 1 CHECK (share_version >= 1),
  share_token_hash text NOT NULL UNIQUE CHECK (share_token_hash ~ '^[0-9a-f]{64}$'),
  shop_name text CHECK (shop_name IS NULL OR length(btrim(shop_name)) BETWEEN 2 AND 80),
  intro text NOT NULL DEFAULT '' CHECK (length(intro) <= 400),
  register_id text,
  lead_days integer NOT NULL DEFAULT 2 CHECK (lead_days BETWEEN 0 AND 60),
  max_days_ahead integer NOT NULL DEFAULT 60 CHECK (max_days_ahead BETWEEN 1 AND 365),
  open_days text NOT NULL DEFAULT '1234567' CHECK (open_days ~ '^[1-7]{1,7}$'),
  opens_at time NOT NULL DEFAULT '09:00',
  closes_at time NOT NULL DEFAULT '19:00',
  slot_minutes integer NOT NULL DEFAULT 30 CHECK (slot_minutes IN (15, 30, 60)),
  daily_limit integer CHECK (daily_limit IS NULL OR daily_limit BETWEEN 1 AND 500),
  hourly_limit integer NOT NULL DEFAULT 20 CHECK (hourly_limit BETWEEN 1 AND 500),
  deposit_kind text NOT NULL DEFAULT 'PERCENT' CHECK (deposit_kind IN ('PERCENT', 'FIXED')),
  deposit_percent numeric(5,2) NOT NULL DEFAULT 50 CHECK (deposit_percent > 0 AND deposit_percent <= 100),
  deposit_fixed numeric(20,2) CHECK (deposit_fixed IS NULL OR deposit_fixed > 0),
  message_max integer NOT NULL DEFAULT 40 CHECK (message_max BETWEEN 0 AND 120),
  message_price numeric(20,2) NOT NULL DEFAULT 0 CHECK (message_price >= 0),
  payhere boolean NOT NULL DEFAULT true,
  transfer_method_id text,
  bank_instructions text NOT NULL DEFAULT '' CHECK (length(bank_instructions) <= 400),
  version integer NOT NULL DEFAULT 1 CHECK (version >= 1),
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, transfer_method_id) REFERENCES pos_transfer_settings(tenant_id, method_id),
  CHECK (closes_at > opens_at),
  CHECK (deposit_kind <> 'FIXED' OR deposit_fixed IS NOT NULL),
  CHECK (NOT enabled OR (register_id IS NOT NULL AND (payhere OR transfer_method_id IS NOT NULL)))
);
CREATE TRIGGER cake_portal_settings_truncate_guard BEFORE TRUNCATE ON cake_portal_settings
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
ALTER TABLE cake_portal_settings ENABLE ROW LEVEL SECURITY;
ALTER TABLE cake_portal_settings FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cake_portal_settings
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
-- Read only inside workspace_of_cake_portal below (V120 pattern, owner only).
DO $$
BEGIN
  EXECUTE format('CREATE POLICY platform_access ON cake_portal_settings FOR SELECT TO %I'
                 ' USING (current_setting(''app.platform_access'', true) = ''on'')', current_user);
END $$;

-- ------------------------------------------------------------------ products
CREATE TABLE cake_portal_products (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  code text NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9-]{1,19}$'),
  name text NOT NULL CHECK (length(btrim(name)) BETWEEN 2 AND 80),
  description text NOT NULL DEFAULT '' CHECK (length(description) <= 400),
  item_id text,
  lead_days integer CHECK (lead_days IS NULL OR lead_days BETWEEN 0 AND 60),
  -- {"sizes":[{"code","label","price"}], "shapes"|"flavours"|"fillings"|"icings":[{"code","label","extra"}]} (API-checked)
  options jsonb NOT NULL CHECK (jsonb_typeof(options) = 'object' AND jsonb_typeof(options -> 'sizes') = 'array'),
  active boolean NOT NULL DEFAULT true,
  sort_order integer NOT NULL DEFAULT 0 CHECK (sort_order BETWEEN 0 AND 9999),
  version integer NOT NULL DEFAULT 1 CHECK (version >= 1),
  created_by text NOT NULL REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by text NOT NULL REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, code),
  FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id)
);
-- Products are switched off, never deleted (their requests keep pointing at them).
CREATE TRIGGER cake_portal_products_undeletable BEFORE DELETE ON cake_portal_products
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER cake_portal_products_truncate_guard BEFORE TRUNCATE ON cake_portal_products
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
ALTER TABLE cake_portal_products ENABLE ROW LEVEL SECURITY;
ALTER TABLE cake_portal_products FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cake_portal_products
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ requests
CREATE TABLE cake_portal_requests (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  number text NOT NULL CHECK (length(number) BETWEEN 3 AND 60),
  status text NOT NULL DEFAULT 'REQUESTED'
    CHECK (status IN ('REQUESTED', 'CHANGE_PROPOSED', 'AWAITING_DEPOSIT', 'CONFIRMED', 'DECLINED', 'CANCELLED')),
  product_id text NOT NULL,
  product_code text NOT NULL,
  product_name text NOT NULL,
  -- The chosen options with their labels and prices as priced at submission (API-built).
  selection jsonb NOT NULL CHECK (jsonb_typeof(selection) = 'object'),
  message text NOT NULL DEFAULT '' CHECK (length(message) <= 120),
  notes text NOT NULL DEFAULT '' CHECK (length(notes) <= 400),
  pickup_at timestamp NOT NULL,
  customer_name text NOT NULL CHECK (length(btrim(customer_name)) BETWEEN 2 AND 80),
  customer_phone text NOT NULL CHECK (customer_phone ~ '^\+[1-9][0-9]{7,14}$'),
  customer_email text CHECK (customer_email IS NULL OR length(customer_email) BETWEEN 3 AND 254),
  language text NOT NULL DEFAULT 'en' CHECK (language IN ('en', 'si', 'ta')),
  quoted_total numeric(20,2) NOT NULL CHECK (quoted_total > 0),
  price numeric(20,2) NOT NULL CHECK (price > 0),
  deposit_amount numeric(20,2) CHECK (deposit_amount IS NULL OR (deposit_amount > 0 AND deposit_amount <= price)),
  proposed_price numeric(20,2) CHECK (proposed_price IS NULL OR proposed_price > 0),
  proposed_pickup_at timestamp,
  proposal_note text CHECK (proposal_note IS NULL OR length(btrim(proposal_note)) BETWEEN 3 AND 400),
  proposed_by text REFERENCES users(id),
  proposed_at timestamptz,
  decision_note text CHECK (decision_note IS NULL OR length(btrim(decision_note)) BETWEEN 3 AND 400),
  decided_by text REFERENCES users(id),
  decided_at timestamptz,
  accepted_by text REFERENCES users(id),
  accepted_at timestamptz,
  partner_id text,
  status_token_hash text NOT NULL UNIQUE CHECK (status_token_hash ~ '^[0-9a-f]{64}$'),
  transfer_reported_at timestamptz,
  transfer_reference text CHECK (transfer_reference IS NULL OR length(btrim(transfer_reference)) BETWEEN 1 AND 80),
  paid_via text CHECK (paid_via IS NULL OR paid_via IN ('PAYHERE', 'BANK_TRANSFER')),
  receipt_id text,
  pickup_id text,
  statement_line_id text,
  confirmed_at timestamptz,
  version integer NOT NULL DEFAULT 1 CHECK (version >= 1),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, product_id) REFERENCES cake_portal_products(tenant_id, id),
  FOREIGN KEY (tenant_id, partner_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, receipt_id) REFERENCES customer_receipts(tenant_id, id),
  FOREIGN KEY (tenant_id, pickup_id) REFERENCES pos_pickup_orders(tenant_id, id),
  FOREIGN KEY (tenant_id, statement_line_id) REFERENCES bank_statement_lines(tenant_id, id),
  CHECK ((status = 'CONFIRMED') = (pickup_id IS NOT NULL)),
  CHECK (status NOT IN ('AWAITING_DEPOSIT', 'CONFIRMED')
         OR (accepted_by IS NOT NULL AND accepted_at IS NOT NULL AND partner_id IS NOT NULL AND deposit_amount IS NOT NULL)),
  CHECK (status <> 'CHANGE_PROPOSED'
         OR (proposed_at IS NOT NULL AND proposed_by IS NOT NULL
             AND (proposed_price IS NOT NULL OR proposed_pickup_at IS NOT NULL))),
  CHECK (status <> 'CONFIRMED' OR (receipt_id IS NOT NULL AND paid_via IS NOT NULL AND confirmed_at IS NOT NULL)),
  CHECK (paid_via IS DISTINCT FROM 'BANK_TRANSFER' OR statement_line_id IS NOT NULL),
  CHECK (status NOT IN ('DECLINED', 'CANCELLED') OR (decision_note IS NOT NULL AND decided_at IS NOT NULL))
);
CREATE UNIQUE INDEX cake_portal_requests_pickup_once ON cake_portal_requests(tenant_id, pickup_id)
  WHERE pickup_id IS NOT NULL;
CREATE UNIQUE INDEX cake_portal_requests_statement_line_once ON cake_portal_requests(tenant_id, statement_line_id)
  WHERE statement_line_id IS NOT NULL;
CREATE INDEX cake_portal_requests_created ON cake_portal_requests(tenant_id, created_at DESC, id DESC);
CREATE INDEX cake_portal_requests_status ON cake_portal_requests(tenant_id, status, created_at DESC, id DESC);
CREATE INDEX cake_portal_requests_pickup_day ON cake_portal_requests(tenant_id, pickup_at)
  WHERE status IN ('REQUESTED', 'CHANGE_PROPOSED', 'AWAITING_DEPOSIT');

-- The lifecycle: what was requested and priced is fixed; a request moves only forward and a closed one is final.
CREATE FUNCTION protect_cake_portal_request() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Cake request % is a permanent record', OLD.number;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.number, NEW.product_id, NEW.product_code, NEW.product_name, NEW.selection,
      NEW.quoted_total, NEW.status_token_hash, NEW.created_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.number, OLD.product_id, OLD.product_code, OLD.product_name, OLD.selection,
      OLD.quoted_total, OLD.status_token_hash, OLD.created_at) THEN
    RAISE EXCEPTION 'Cake request % keeps what the customer asked for', OLD.number;
  END IF;
  IF OLD.status IN ('CONFIRMED', 'DECLINED', 'CANCELLED') AND NEW.status IS DISTINCT FROM OLD.status THEN
    RAISE EXCEPTION 'Cake request % is % and final', OLD.number, lower(OLD.status);
  END IF;
  IF NEW.status IS DISTINCT FROM OLD.status AND NOT (
       (OLD.status = 'REQUESTED' AND NEW.status IN ('CHANGE_PROPOSED', 'AWAITING_DEPOSIT', 'DECLINED', 'CANCELLED'))
    OR (OLD.status = 'CHANGE_PROPOSED' AND NEW.status IN ('AWAITING_DEPOSIT', 'DECLINED', 'CANCELLED'))
    OR (OLD.status = 'AWAITING_DEPOSIT' AND NEW.status IN ('CONFIRMED', 'CANCELLED'))) THEN
    RAISE EXCEPTION 'Cake request % cannot go from % to %', OLD.number, lower(OLD.status), lower(NEW.status);
  END IF;
  IF OLD.status = 'CONFIRMED' AND (NEW.pickup_id, NEW.receipt_id, NEW.paid_via, NEW.statement_line_id, NEW.price,
                                   NEW.deposit_amount, NEW.confirmed_at)
       IS DISTINCT FROM (OLD.pickup_id, OLD.receipt_id, OLD.paid_via, OLD.statement_line_id, OLD.price,
                         OLD.deposit_amount, OLD.confirmed_at) THEN
    RAISE EXCEPTION 'Cake request % is confirmed; its order and deposit are final', OLD.number;
  END IF;
  NEW.updated_at := now();
  RETURN NEW;
END $$;
CREATE TRIGGER cake_portal_request_guard BEFORE UPDATE OR DELETE ON cake_portal_requests
  FOR EACH ROW EXECUTE FUNCTION protect_cake_portal_request();
CREATE TRIGGER cake_portal_requests_truncate_guard BEFORE TRUNCATE ON cake_portal_requests
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
ALTER TABLE cake_portal_requests ENABLE ROW LEVEL SECURITY;
ALTER TABLE cake_portal_requests FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cake_portal_requests
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
-- Read only inside workspace_of_cake_request below (V120 pattern, owner only).
DO $$
BEGIN
  EXECUTE format('CREATE POLICY platform_access ON cake_portal_requests FOR SELECT TO %I'
                 ' USING (current_setting(''app.platform_access'', true) = ''on'')', current_user);
END $$;

-- ------------------------------------------------------------------ reference photos
CREATE TABLE cake_portal_photos (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  request_id text NOT NULL,
  position integer NOT NULL CHECK (position BETWEEN 1 AND 3),
  content_type text NOT NULL CHECK (content_type IN ('image/jpeg', 'image/png', 'image/webp')),
  image bytea NOT NULL CHECK (octet_length(image) BETWEEN 1 AND 307200),
  -- Read from JPEG and PNG headers; a WebP is checked by its signature only (null here).
  width integer CHECK (width IS NULL OR width BETWEEN 1 AND 8000),
  height integer CHECK (height IS NULL OR height BETWEEN 1 AND 8000),
  sha256 text NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, request_id, position),
  FOREIGN KEY (tenant_id, request_id) REFERENCES cake_portal_requests(tenant_id, id)
);
CREATE TRIGGER cake_portal_photos_immutable BEFORE UPDATE OR DELETE ON cake_portal_photos
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER cake_portal_photos_truncate_guard BEFORE TRUNCATE ON cake_portal_photos
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
ALTER TABLE cake_portal_photos ENABLE ROW LEVEL SECURITY;
ALTER TABLE cake_portal_photos FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cake_portal_photos
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ timeline
CREATE TABLE cake_portal_events (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  request_id text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('SUBMITTED', 'ACCEPTED', 'PROPOSED', 'PROPOSAL_ACCEPTED', 'PROPOSAL_REJECTED',
                                     'DECLINED', 'CANCELLED', 'PAY_LINK', 'TRANSFER_REPORTED', 'CONFIRMED')),
  from_status text,
  to_status text,
  note text CHECK (note IS NULL OR length(note) <= 400),
  actor_id text REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, request_id) REFERENCES cake_portal_requests(tenant_id, id)
);
CREATE INDEX cake_portal_events_request ON cake_portal_events(tenant_id, request_id, created_at, id);
CREATE TRIGGER cake_portal_events_immutable BEFORE UPDATE OR DELETE ON cake_portal_events
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER cake_portal_events_truncate_guard BEFORE TRUNCATE ON cake_portal_events
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
ALTER TABLE cake_portal_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE cake_portal_events FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cake_portal_events
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ payment intents: the portal deposit
ALTER TABLE payment_intents ADD COLUMN portal_request_id text;
-- The foreign key's validation reads both tables as the owner; row-level security is lifted for that statement only
-- (as V121 did for its keys) and forced again straight after.
ALTER TABLE payment_intents NO FORCE ROW LEVEL SECURITY;
ALTER TABLE cake_portal_requests NO FORCE ROW LEVEL SECURITY;
ALTER TABLE payment_intents ADD CONSTRAINT payment_intents_portal_request_fk
  FOREIGN KEY (tenant_id, portal_request_id) REFERENCES cake_portal_requests(tenant_id, id);
ALTER TABLE payment_intents FORCE ROW LEVEL SECURITY;
ALTER TABLE cake_portal_requests FORCE ROW LEVEL SECURITY;
ALTER TABLE payment_intents DROP CONSTRAINT payment_intents_purpose_check;
ALTER TABLE payment_intents ADD CONSTRAINT payment_intents_purpose_check
  CHECK (purpose IN ('DEPOSIT', 'INVOICE', 'POS_SALE', 'PORTAL_DEPOSIT'));
-- The V127 PayHere rule names the purposes a link may pay; it is replaced with one that adds PORTAL_DEPOSIT.
DO $$
DECLARE
  r record;
  n integer := 0;
BEGIN
  FOR r IN SELECT conname FROM pg_constraint
           WHERE conrelid = 'public.payment_intents'::regclass AND contype = 'c'
             AND pg_get_constraintdef(oid) LIKE '%PAYHERE%'
             AND pg_get_constraintdef(oid) LIKE '%token_hash IS NOT NULL%' LOOP
    EXECUTE format('ALTER TABLE payment_intents DROP CONSTRAINT %I', r.conname);
    n := n + 1;
  END LOOP;
  IF n <> 1 THEN
    RAISE EXCEPTION 'V131: expected one PayHere link rule on payment_intents, found %', n;
  END IF;
END $$;
ALTER TABLE payment_intents ADD CONSTRAINT payment_intents_payhere_link
  CHECK (provider <> 'PAYHERE' OR (purpose IN ('DEPOSIT', 'INVOICE', 'PORTAL_DEPOSIT') AND token_hash IS NOT NULL
                                   AND expires_at IS NOT NULL AND customer_id IS NOT NULL));
ALTER TABLE payment_intents ADD CONSTRAINT payment_intents_portal_request
  CHECK ((purpose = 'PORTAL_DEPOSIT') = (portal_request_id IS NOT NULL));
CREATE UNIQUE INDEX payment_intents_one_open_portal ON payment_intents(tenant_id, portal_request_id)
  WHERE portal_request_id IS NOT NULL AND status IN ('CREATED', 'PENDING', 'FAILED');

CREATE FUNCTION keep_payment_portal_request() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.portal_request_id IS DISTINCT FROM OLD.portal_request_id THEN
    RAISE EXCEPTION 'Payment % keeps what it pays for', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER payment_intent_portal_fixed BEFORE UPDATE OF portal_request_id ON payment_intents
  FOR EACH ROW EXECUTE FUNCTION keep_payment_portal_request();

-- ------------------------------------------------------------------ public lookups (reviewed, docs/security/RLS.md)
-- The workspace of a shop's order page: the page sends its slug or share token, the API hashes the token and asks
-- here. Only an enabled portal answers, and only the workspace id is returned; the page then reads the portal inside
-- that workspace's row-level security.
CREATE FUNCTION workspace_of_cake_portal(p_slug text, p_share_hash text) RETURNS text
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
  v_workspace text;
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  SELECT s.tenant_id INTO v_workspace FROM public.cake_portal_settings s
  WHERE s.enabled AND ((p_slug IS NOT NULL AND s.slug = p_slug)
                       OR (p_share_hash IS NOT NULL AND s.share_token_hash = p_share_hash))
  LIMIT 1;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
  RETURN v_workspace;
END $$;

-- The workspace of a customer's status page, by the SHA-256 of its token.
CREATE FUNCTION workspace_of_cake_request(p_token_hash text) RETURNS text
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
  v_workspace text;
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  SELECT r.tenant_id INTO v_workspace FROM public.cake_portal_requests r
  WHERE r.status_token_hash = p_token_hash LIMIT 1;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
  RETURN v_workspace;
END $$;

REVOKE ALL ON FUNCTION workspace_of_cake_portal(text, text) FROM PUBLIC;
REVOKE ALL ON FUNCTION workspace_of_cake_request(text) FROM PUBLIC;
