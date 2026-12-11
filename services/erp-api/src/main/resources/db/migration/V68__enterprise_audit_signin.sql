-- V68 EP-1b enterprise hardening: attributable audit rows, sign-in security events and a per-account sign-in lockout
-- that survives a restart.
--
-- Every column and table here is additive. Older code keeps working against this schema: the new audit columns are
-- nullable and have no constraint that an older Store.audit (which writes only actor, action, reference and detail)
-- could violate, and the three new tables are unused by it.

-- ------------------------------------------------------------------ audit_events: who, what, from where
-- actor stays the display name at the time of the action (old rows keep only that). actor_id is the users.id (or the
-- licence "system" actor and a service provider's operator id), so a rename or two users with one name no longer blur
-- attribution. entity_type/entity_id name the changed record where the reference (a document number or an email) is
-- not a stable key. changes is {"before": {...}, "after": {...}} with only the fields that differ, written for the
-- sensitive changes (credit limit, role and user activation, approval policies, period close and reopen). request_id
-- is the X-Request-Id of the HTTP request (also in the server log), ip the client address behind a trusted proxy.
-- No foreign key on actor_id: audit history must never block or follow a change to users.
ALTER TABLE audit_events
    ADD COLUMN actor_id text,
    ADD COLUMN actor_email text,
    ADD COLUMN entity_type text CHECK (entity_type IS NULL OR entity_type ~ '^[A-Z][A-Z0-9_]{1,63}$'),
    ADD COLUMN entity_id text CHECK (entity_id IS NULL OR length(entity_id) <= 200),
    ADD COLUMN changes jsonb CHECK (changes IS NULL OR jsonb_typeof(changes) = 'object'),
    ADD COLUMN request_id text CHECK (request_id IS NULL OR length(request_id) <= 128),
    ADD COLUMN ip text CHECK (ip IS NULL OR length(ip) <= 64),
    ADD COLUMN user_agent text CHECK (user_agent IS NULL OR length(user_agent) <= 400);

CREATE INDEX audit_tenant_actor_id ON audit_events (tenant_id, actor_id, created_at DESC, id DESC)
    WHERE actor_id IS NOT NULL;
CREATE INDEX audit_tenant_entity ON audit_events (tenant_id, entity_type, entity_id, created_at DESC)
    WHERE entity_type IS NOT NULL;

-- ------------------------------------------------------------------ security events (sign-in history)
-- One row per sign-in outcome: SIGN_IN_SUCCEEDED, SIGN_IN_FAILED, MFA_FAILED, ACCOUNT_LOCKED and SIGN_IN_BLOCKED (an
-- attempt refused while the account is locked). account is the sign-in name as entered (trimmed, lower case). A row
-- carries the tenant and user when the name belongs to a workspace user (kind USER), so that workspace's
-- administrators can list it; platform operators (kind OPERATOR) and names that match no account (kind UNKNOWN) have
-- no tenant. Never a password, code or session id. Append-only like audit_events.
CREATE TABLE security_events (
    id text PRIMARY KEY,
    tenant_id text REFERENCES tenants(id),
    user_id text,
    kind text NOT NULL CHECK (kind IN ('USER', 'OPERATOR', 'UNKNOWN')),
    account text NOT NULL CHECK (length(account) BETWEEN 1 AND 320),
    event text NOT NULL CHECK (event IN ('SIGN_IN_SUCCEEDED', 'SIGN_IN_FAILED', 'MFA_FAILED', 'ACCOUNT_LOCKED',
                                         'SIGN_IN_BLOCKED')),
    detail text NOT NULL DEFAULT '' CHECK (length(detail) <= 400),
    request_id text CHECK (request_id IS NULL OR length(request_id) <= 128),
    ip text CHECK (ip IS NULL OR length(ip) <= 64),
    user_agent text CHECK (user_agent IS NULL OR length(user_agent) <= 400),
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((kind = 'USER') = (tenant_id IS NOT NULL)),
    CHECK (kind = 'UNKNOWN' OR user_id IS NOT NULL)
);
CREATE INDEX security_events_tenant ON security_events (tenant_id, created_at DESC, id DESC) WHERE tenant_id IS NOT NULL;
CREATE INDEX security_events_account ON security_events (account, created_at DESC);
CREATE TRIGGER security_events_immutable BEFORE UPDATE OR DELETE ON security_events
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ per-account sign-in lockout
-- Failed password sign-ins per sign-in name (sliding window, operational state: rows older than the window are
-- deleted). Keyed by name rather than user so unknown names lock exactly like real ones and the answer never reveals
-- whether an account exists. Not tenant data: sign-in names are unique across workspaces and operators.
CREATE TABLE sign_in_attempts (
    id text PRIMARY KEY,
    account text NOT NULL CHECK (length(account) BETWEEN 1 AND 320),
    ip text CHECK (ip IS NULL OR length(ip) <= 64),
    created_at timestamptz NOT NULL
);
CREATE INDEX sign_in_attempts_account ON sign_in_attempts (account, created_at DESC);
CREATE INDEX sign_in_attempts_created ON sign_in_attempts (created_at);

-- An account locked after too many failures, until locked_until (time-based unlock; a later lock extends it).
CREATE TABLE sign_in_lockouts (
    account text PRIMARY KEY CHECK (length(account) BETWEEN 1 AND 320),
    failures integer NOT NULL CHECK (failures > 0),
    locked_at timestamptz NOT NULL,
    locked_until timestamptz NOT NULL CHECK (locked_until > locked_at)
);
