-- V97 (MB-0g): single-use activation links replace the temporary first-administrator passwords that workspace
-- provisioning and the operator's resend command used to return in clear text.

-- ------------------------------------------------------------------ activation tokens
-- One row per issued link. The token itself (256 random bits, base64url) exists only in the operator's API response
-- and in the link's URL fragment; the database keeps its SHA-256 (hex) and lookups go by that hash. A token is usable
-- while used_at and revoked_at are null and expires_at (24 hours after issue) has not passed; issuing a new one
-- revokes the user's earlier unused ones, so at most one is open per user and purpose. Rows are never deleted, and only
-- used_at or revoked_at may change, once (trigger below).
CREATE TABLE account_activation_tokens (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    user_id text NOT NULL,
    purpose text NOT NULL CHECK (purpose IN ('FIRST_ADMIN_ACTIVATION')),
    token_hash text NOT NULL UNIQUE CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    created_by_operator text NOT NULL REFERENCES platform_operators(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    used_at timestamptz,
    revoked_at timestamptz,
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, user_id) REFERENCES users(tenant_id, id),
    CONSTRAINT account_activation_tokens_expiry CHECK (expires_at > created_at),
    CONSTRAINT account_activation_tokens_one_outcome CHECK (used_at IS NULL OR revoked_at IS NULL)
);
CREATE INDEX account_activation_tokens_user ON account_activation_tokens (tenant_id, user_id, created_at DESC);
CREATE UNIQUE INDEX account_activation_tokens_open ON account_activation_tokens (tenant_id, user_id, purpose)
    WHERE used_at IS NULL AND revoked_at IS NULL;

CREATE FUNCTION guard_account_activation_token() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Activation links are kept as history and cannot be deleted';
  END IF;
  IF NEW.id IS DISTINCT FROM OLD.id OR NEW.tenant_id IS DISTINCT FROM OLD.tenant_id
     OR NEW.user_id IS DISTINCT FROM OLD.user_id OR NEW.purpose IS DISTINCT FROM OLD.purpose
     OR NEW.token_hash IS DISTINCT FROM OLD.token_hash
     OR NEW.created_by_operator IS DISTINCT FROM OLD.created_by_operator
     OR NEW.created_at IS DISTINCT FROM OLD.created_at OR NEW.expires_at IS DISTINCT FROM OLD.expires_at
     OR (OLD.used_at IS NOT NULL AND NEW.used_at IS DISTINCT FROM OLD.used_at)
     OR (OLD.revoked_at IS NOT NULL AND NEW.revoked_at IS DISTINCT FROM OLD.revoked_at) THEN
    RAISE EXCEPTION 'An activation link can only be marked used or revoked, once';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER account_activation_tokens_guard BEFORE UPDATE OR DELETE ON account_activation_tokens
    FOR EACH ROW EXECUTE FUNCTION guard_account_activation_token();

-- ------------------------------------------------------------------ failed activation attempts
-- Failed activation requests per client address (sliding window, operational state like sign_in_attempts: rows older
-- than the window are deleted). Keyed by address because a wrong token names no account. Not tenant data.
CREATE TABLE activation_attempts (
    id text PRIMARY KEY,
    ip text NOT NULL CHECK (length(ip) BETWEEN 1 AND 64),
    created_at timestamptz NOT NULL
);
CREATE INDEX activation_attempts_ip ON activation_attempts (ip, created_at DESC);
CREATE INDEX activation_attempts_created ON activation_attempts (created_at);

-- ------------------------------------------------------------------ security events
-- The sign-in history also records activation links: issued (by an operator), used, refused and blocked.
ALTER TABLE security_events DROP CONSTRAINT security_events_event_check;
ALTER TABLE security_events ADD CONSTRAINT security_events_event_check
    CHECK (event IN ('SIGN_IN_SUCCEEDED', 'SIGN_IN_FAILED', 'MFA_FAILED', 'ACCOUNT_LOCKED', 'SIGN_IN_BLOCKED',
                     'ACTIVATION_ISSUED', 'ACTIVATION_SUCCEEDED', 'ACTIVATION_FAILED', 'ACTIVATION_BLOCKED'));
