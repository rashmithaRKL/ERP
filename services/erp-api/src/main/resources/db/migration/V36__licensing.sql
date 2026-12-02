-- V36 (planned as V19) Phase 3 licensing: signed per-site licence files, configurable user limits, a grace period, read-only (but
-- exportable) expiry and optional online validation. Package lk.dexlanka.erp.licensing.
--
-- Licensing never deletes, hides or encrypts business data: these tables only describe the licence; enforcement is a
-- request filter that refuses business write commands in read-only mode and a user-activation trigger.

-- ---------------------------------------------------------------- installation identity
-- One row per installation (database), created at first start by this migration. A licence may be bound to it. The id
-- travels with backups, so a restore onto replacement hardware keeps its licence.
CREATE TABLE licence_installation (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    installation_id text NOT NULL UNIQUE CHECK (installation_id ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'),
    created_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO licence_installation(installation_id) VALUES (gen_random_uuid()::text);

CREATE FUNCTION protect_licence_installation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'The installation id never changes';
END $$ LANGUAGE plpgsql;
CREATE TRIGGER licence_installation_immutable BEFORE UPDATE OR DELETE ON licence_installation
    FOR EACH ROW EXECUTE FUNCTION protect_licence_installation();

-- ---------------------------------------------------------------- installed licence documents
-- The signed document is the only authority: the application re-verifies it whenever it evaluates the licence. The
-- copied columns (licensee, expiry, limits...) serve the history list only.
CREATE TABLE licences (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    licence_id text NOT NULL,
    document text NOT NULL CHECK (length(document) BETWEEN 2 AND 65536),
    document_sha256 text NOT NULL CHECK (document_sha256 ~ '^[0-9a-f]{64}$'),
    key_id text NOT NULL,
    licensee text NOT NULL,
    site_id text NOT NULL,
    edition text NOT NULL,
    max_active_users integer NOT NULL CHECK (max_active_users > 0),
    valid_from timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at > valid_from),
    grace_days integer NOT NULL CHECK (grace_days BETWEEN 0 AND 90),
    online_check_url text,
    source text NOT NULL CHECK (source IN ('UPLOAD', 'ONLINE')),
    status text NOT NULL CHECK (status IN ('CURRENT', 'REPLACED')),
    installed_by text REFERENCES users(id),
    installed_by_name text NOT NULL,
    installed_at timestamptz NOT NULL DEFAULT now(),
    replaced_at timestamptz,
    CHECK ((status = 'REPLACED') = (replaced_at IS NOT NULL)),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, site_id) REFERENCES factories(tenant_id, id)
);
CREATE UNIQUE INDEX licences_one_current ON licences(tenant_id) WHERE status = 'CURRENT';
CREATE INDEX licences_tenant_installed ON licences(tenant_id, installed_at DESC, id DESC);
CREATE INDEX licences_online ON licences(tenant_id) WHERE status = 'CURRENT' AND online_check_url IS NOT NULL;

-- Installed licences are history: never deleted; only CURRENT -> REPLACED (with replaced_at), everything else frozen.
CREATE FUNCTION protect_licence() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Installed licences are kept as history and cannot be deleted';
    END IF;
    IF OLD.status = 'REPLACED'
       OR NEW.status <> 'REPLACED'
       OR (to_jsonb(NEW) - 'status' - 'replaced_at') <> (to_jsonb(OLD) - 'status' - 'replaced_at') THEN
        RAISE EXCEPTION 'An installed licence cannot be changed; install a new licence file instead';
    END IF;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER licence_guard BEFORE UPDATE OR DELETE ON licences FOR EACH ROW EXECUTE FUNCTION protect_licence();

-- ---------------------------------------------------------------- revocations received from the online check
CREATE TABLE licence_revocations (
    tenant_id text NOT NULL REFERENCES tenants(id),
    licence_id text NOT NULL,
    revoked_at timestamptz NOT NULL,
    reason text NOT NULL,
    received_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, licence_id)
);
CREATE TRIGGER licence_revocations_immutable BEFORE UPDATE OR DELETE ON licence_revocations
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ---------------------------------------------------------------- per-company licence state
-- evaluation_started_at: start of the first-run evaluation period (writes allowed without a licence); only moves
-- earlier. latest_trusted_at: monotonic "latest trusted time seen" (clock-rollback protection); never moves back.
-- user_limit: the enforced maximum of active named accounts (NULL = no limit: no verified licence, or enforcement off),
-- maintained by the application and enforced by users_licence_limit below.
CREATE TABLE licence_status (
    tenant_id text PRIMARY KEY REFERENCES tenants(id),
    evaluation_started_at timestamptz NOT NULL DEFAULT now(),
    latest_trusted_at timestamptz NOT NULL DEFAULT now(),
    user_limit integer CHECK (user_limit > 0),
    last_state text CHECK (last_state IN ('VALID', 'GRACE', 'EXPIRED', 'EVALUATION', 'MISSING', 'INVALID', 'DEMO')),
    last_state_at timestamptz,
    clock_rollback_at timestamptz,
    online_last_check_at timestamptz,
    online_last_result text CHECK (online_last_result IN ('OK', 'RENEWED', 'REVOKED', 'UNREACHABLE', 'REJECTED')),
    online_last_message text,
    online_last_response_at timestamptz,
    online_next_check_at timestamptz,
    online_failures integer NOT NULL DEFAULT 0 CHECK (online_failures >= 0),
    updated_at timestamptz
);
INSERT INTO licence_status(tenant_id) SELECT id FROM tenants;

CREATE FUNCTION protect_licence_status() RETURNS trigger AS $$
BEGIN
    IF NEW.tenant_id <> OLD.tenant_id THEN
        RAISE EXCEPTION 'The licence state belongs to its company';
    END IF;
    IF NEW.evaluation_started_at > OLD.evaluation_started_at THEN
        RAISE EXCEPTION 'The evaluation period cannot be restarted';
    END IF;
    IF NEW.latest_trusted_at < OLD.latest_trusted_at THEN
        NEW.latest_trusted_at := OLD.latest_trusted_at;
    END IF;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER licence_status_guard BEFORE UPDATE ON licence_status FOR EACH ROW EXECUTE FUNCTION protect_licence_status();

CREATE FUNCTION licence_status_for_tenant() RETURNS trigger AS $$
BEGIN
    INSERT INTO licence_status(tenant_id) VALUES (NEW.id) ON CONFLICT DO NOTHING;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER tenant_licence_status AFTER INSERT ON tenants FOR EACH ROW EXECUTE FUNCTION licence_status_for_tenant();

-- ---------------------------------------------------------------- user limit
-- Creating or reactivating an account beyond the licence's maximum of active named accounts is refused. Existing
-- active accounts are never deactivated and deactivation is never blocked. Serialized on the tenant row (ADR-002), so
-- concurrent activations cannot both pass.
CREATE FUNCTION enforce_licence_user_limit() RETURNS trigger AS $$
DECLARE
    maximum integer;
    active_users integer;
BEGIN
    IF NOT NEW.active OR (TG_OP = 'UPDATE' AND OLD.active) THEN
        RETURN NEW;
    END IF;
    SELECT user_limit INTO maximum FROM licence_status WHERE tenant_id = NEW.tenant_id;
    IF maximum IS NULL THEN
        RETURN NEW;
    END IF;
    PERFORM 1 FROM tenants WHERE id = NEW.tenant_id FOR UPDATE;
    SELECT count(*) INTO active_users FROM users WHERE tenant_id = NEW.tenant_id AND active AND id <> NEW.id;
    IF active_users >= maximum THEN
        RAISE EXCEPTION 'Your licence allows % active users and % are active. Deactivate a user or install a licence with more users.', maximum, active_users;
    END IF;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER users_licence_limit BEFORE INSERT OR UPDATE OF active ON users
    FOR EACH ROW EXECUTE FUNCTION enforce_licence_user_limit();
