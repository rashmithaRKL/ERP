-- V42: customer provisioning and subscription entitlements (ADR-010).
--
-- Platform operators are the service provider's staff. They live in their own table, outside every tenant, so no
-- tenant role, tenant row or tenant foreign key can ever describe one; they provision and suspend workspaces and
-- manage plans, and never read a workspace's business data. Every operator action is recorded in
-- platform_audit_events, separate from the tenants' audit_events.

-- ------------------------------------------------------------------ platform operators
CREATE TABLE platform_operators (
    id text PRIMARY KEY,
    email text NOT NULL CHECK (email = lower(btrim(email)) AND email LIKE '%_@_%'),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 160),
    password_hash text NOT NULL,
    active boolean NOT NULL DEFAULT true,
    session_version integer NOT NULL DEFAULT 0 CHECK (session_version >= 0),
    -- Two-step sign-in (V17 scheme: AES-256-GCM under MFA_ENCRYPTION_KEY). Operators must use it.
    mfa_secret text,
    mfa_enabled_at timestamptz,
    mfa_last_step bigint,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz,
    last_login_at timestamptz,
    password_changed_at timestamptz,
    CONSTRAINT platform_operators_mfa_consistent CHECK ((mfa_secret IS NULL) = (mfa_enabled_at IS NULL))
);
CREATE UNIQUE INDEX platform_operators_email ON platform_operators (lower(email));

CREATE TABLE platform_operator_recovery_codes (
    id text PRIMARY KEY,
    operator_id text NOT NULL REFERENCES platform_operators(id),
    code_hash text NOT NULL,
    used_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX platform_operator_recovery_codes_operator ON platform_operator_recovery_codes (operator_id);

-- One sign-in name space: an email address is either a workspace user's or an operator's, never both.
CREATE FUNCTION reject_shared_sign_in_email() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM pg_advisory_xact_lock(hashtextextended(lower(NEW.email), 42));
  IF TG_TABLE_NAME = 'users' THEN
    IF EXISTS (SELECT 1 FROM platform_operators WHERE lower(email) = lower(NEW.email)) THEN
      RAISE EXCEPTION 'This email address belongs to a platform operator; use another address';
    END IF;
  ELSIF EXISTS (SELECT 1 FROM users WHERE lower(email) = lower(NEW.email)) THEN
    RAISE EXCEPTION 'This email address belongs to a workspace user; use another address for the operator';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER users_email_not_operator BEFORE INSERT OR UPDATE OF email ON users
    FOR EACH ROW EXECUTE FUNCTION reject_shared_sign_in_email();
CREATE TRIGGER platform_operators_email_not_user BEFORE INSERT OR UPDATE OF email ON platform_operators
    FOR EACH ROW EXECUTE FUNCTION reject_shared_sign_in_email();

-- ------------------------------------------------------------------ platform audit log and idempotency
-- operator_id is NULL only for system entries (the environment bootstrap of the first operator).
CREATE TABLE platform_audit_events (
    id text PRIMARY KEY,
    seq bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
    operator_id text REFERENCES platform_operators(id),
    operator_name text NOT NULL,
    action text NOT NULL CHECK (action ~ '^[A-Z][A-Z0-9_]{1,63}$'),
    workspace_id text REFERENCES tenants(id),
    reference text NOT NULL DEFAULT '',
    detail text NOT NULL DEFAULT '',
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX platform_audit_events_workspace ON platform_audit_events (workspace_id, seq DESC);
CREATE INDEX platform_audit_events_action ON platform_audit_events (action, seq DESC);
CREATE TRIGGER platform_audit_events_immutable BEFORE UPDATE OR DELETE ON platform_audit_events
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- Store.once for operator commands: per operator and Idempotency-Key, under one platform-wide advisory lock.
CREATE TABLE platform_idempotency_keys (
    operator_id text NOT NULL REFERENCES platform_operators(id),
    request_key text NOT NULL,
    action text NOT NULL,
    payload_hash text NOT NULL,
    response jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (operator_id, request_key)
);

-- ------------------------------------------------------------------ plans
-- Plans are data. modules lists the optional modules of entitlements/modules.json (CORE is always included and never
-- stored). seat_limit NULL = unlimited active users; trial_days = the default trial length when the plan is assigned.
-- The system plan STANDARD (all modules, unlimited seats) is what every workspace without a subscription row is on,
-- including every workspace that existed before V42; it can never be changed.
CREATE TABLE subscription_plans (
    id text PRIMARY KEY,
    code text NOT NULL UNIQUE CHECK (code ~ '^[A-Z][A-Z0-9_]{1,39}$'),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 120),
    modules text[] NOT NULL CHECK (
        modules <@ ARRAY['SALES_PROCUREMENT', 'QUALITY', 'MAINTENANCE', 'SCHEDULING_PERFORMANCE', 'FINANCE',
                         'ANALYTICS', 'TELEMETRY']::text[]),
    seat_limit integer CHECK (seat_limit IS NULL OR seat_limit BETWEEN 1 AND 100000),
    trial_days integer CHECK (trial_days IS NULL OR trial_days BETWEEN 1 AND 365),
    active boolean NOT NULL DEFAULT true,
    system boolean NOT NULL DEFAULT false,
    created_by text REFERENCES platform_operators(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text REFERENCES platform_operators(id),
    updated_at timestamptz,
    CONSTRAINT subscription_plans_system_unrestricted
        CHECK (NOT system OR (active AND seat_limit IS NULL AND trial_days IS NULL))
);

CREATE FUNCTION protect_subscription_plan() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Plans are never deleted; deactivate the plan instead';
  END IF;
  IF OLD.system THEN
    RAISE EXCEPTION 'The % plan keeps every existing workspace unchanged and cannot be edited', OLD.code;
  END IF;
  IF NEW.code <> OLD.code OR NEW.system THEN
    RAISE EXCEPTION 'A plan keeps its code';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER subscription_plan_guard BEFORE UPDATE OR DELETE ON subscription_plans
    FOR EACH ROW EXECUTE FUNCTION protect_subscription_plan();

INSERT INTO subscription_plans (id, code, name, modules, system)
VALUES ('plan-standard', 'STANDARD', 'Standard (all modules)',
        ARRAY['SALES_PROCUREMENT', 'QUALITY', 'MAINTENANCE', 'SCHEDULING_PERFORMANCE', 'FINANCE', 'ANALYTICS',
              'TELEMETRY'], true);

-- ------------------------------------------------------------------ workspaces (tenants)
-- status: a SUSPENDED workspace's users are signed out on their next request and cannot sign in; its data is
-- untouched. Workspaces are never deleted through the API. tax_regime is the country tax regime code recorded at
-- provisioning (for example LK); the tax module owns what a regime means. first_admin_id is the administrator created
-- by provisioning; an operator may reissue their temporary password only until they choose their own.
ALTER TABLE tenants
    ADD COLUMN status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED')),
    ADD COLUMN status_changed_at timestamptz,
    ADD COLUMN tax_regime text CHECK (tax_regime IS NULL OR tax_regime ~ '^[A-Z]{2}[A-Z0-9_-]{0,18}$'),
    ADD COLUMN provisioned_by text REFERENCES platform_operators(id),
    ADD COLUMN first_admin_id text,
    ADD COLUMN first_admin_password_claimed boolean NOT NULL DEFAULT false;
ALTER TABLE tenants ADD CONSTRAINT tenants_first_admin_fk
    FOREIGN KEY (id, first_admin_id) REFERENCES users(tenant_id, id);
CREATE INDEX tenants_created ON tenants (created_at DESC, id DESC);

-- Once an initial administrator replaces the temporary credential, the operator can never reset it.
CREATE FUNCTION claim_first_admin_password() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE tenants SET first_admin_password_claimed=true
    WHERE id=NEW.tenant_id AND first_admin_id=NEW.id AND NOT first_admin_password_claimed;
  RETURN NEW;
END $$;
CREATE TRIGGER users_claim_first_admin_password AFTER UPDATE OF must_change_password ON users
    FOR EACH ROW WHEN (OLD.must_change_password AND NOT NEW.must_change_password)
    EXECUTE FUNCTION claim_first_admin_password();


-- ------------------------------------------------------------------ subscriptions
-- The history of plan assignments; the active one is the latest effective_from on or before the business date
-- (Asia/Colombo), ties by seq. A future effective_from is a scheduled change. A trial ends on trial_ends_on: from
-- that day on the workspace is read-only. Written only by operator commands (and below for existing workspaces).
CREATE TABLE workspace_subscriptions (
    id text PRIMARY KEY,
    seq bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
    tenant_id text NOT NULL REFERENCES tenants(id),
    plan_id text NOT NULL REFERENCES subscription_plans(id),
    effective_from date NOT NULL,
    trial_ends_on date,
    reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 400),
    created_by text REFERENCES platform_operators(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CONSTRAINT workspace_subscriptions_trial_after_start CHECK (trial_ends_on IS NULL OR trial_ends_on >= effective_from)
);
CREATE INDEX workspace_subscriptions_current ON workspace_subscriptions (tenant_id, effective_from DESC, seq DESC);
CREATE TRIGGER workspace_subscriptions_immutable BEFORE UPDATE OR DELETE ON workspace_subscriptions
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- Every existing workspace keeps all modules and unlimited seats.
INSERT INTO workspace_subscriptions (id, tenant_id, plan_id, effective_from, reason)
SELECT 'v42-' || id, id, 'plan-standard', (created_at AT TIME ZONE 'Asia/Colombo')::date,
       'Existing workspace: all modules, unlimited seats (V42)'
FROM tenants;

-- The business date (ADR-006).
CREATE FUNCTION platform_business_date() RETURNS date LANGUAGE sql STABLE AS $$
  SELECT (now() AT TIME ZONE 'Asia/Colombo')::date
$$;

-- The plan a workspace is on at p_day: its active subscription, or STANDARD when it has none (workspaces created by
-- the first-start bootstrap, the demo seed and test fixtures). The single definition the API and the seat-limit
-- trigger use.
CREATE FUNCTION workspace_plan(p_tenant text, p_day date)
RETURNS TABLE (subscription_id text, plan_id text, plan_code text, plan_name text, modules text[],
               seat_limit integer, effective_from date, trial_ends_on date)
LANGUAGE sql STABLE AS $$
  WITH active AS (
    SELECT w.id, w.plan_id, w.effective_from, w.trial_ends_on
    FROM workspace_subscriptions w
    WHERE w.tenant_id = p_tenant AND w.effective_from <= p_day
    ORDER BY w.effective_from DESC, w.seq DESC
    LIMIT 1)
  SELECT a.id, p.id, p.code, p.name, p.modules, p.seat_limit, a.effective_from, a.trial_ends_on
  FROM subscription_plans p
  LEFT JOIN active a ON true
  WHERE p.id = COALESCE((SELECT plan_id FROM active), 'plan-standard')
$$;

-- ------------------------------------------------------------------ seat limit
-- Creating or reactivating a user beyond the plan's seat limit is refused (every path: user creation, reactivation,
-- provisioning). Existing users are never deactivated when a limit drops.
CREATE FUNCTION enforce_seat_limit() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  seats integer;
  used bigint;
BEGIN
  IF NOT NEW.active OR (TG_OP = 'UPDATE' AND OLD.active) THEN
    RETURN NEW;
  END IF;
  -- Serializes with the tenant's commands (Store.once locks the same row) without blocking foreign-key checks.
  PERFORM 1 FROM tenants WHERE id = NEW.tenant_id FOR NO KEY UPDATE;
  SELECT seat_limit INTO seats FROM workspace_plan(NEW.tenant_id, platform_business_date());
  IF seats IS NULL THEN
    RETURN NEW;
  END IF;
  SELECT count(*) INTO used FROM users WHERE tenant_id = NEW.tenant_id AND active AND id <> NEW.id;
  IF used >= seats THEN
    RAISE EXCEPTION 'Your plan includes % active users and all of them are in use. Deactivate a user or ask your service provider for more seats', seats;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER users_seat_limit BEFORE INSERT OR UPDATE OF active ON users
    FOR EACH ROW EXECUTE FUNCTION enforce_seat_limit();
