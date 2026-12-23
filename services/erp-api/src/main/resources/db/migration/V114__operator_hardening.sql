-- V114 (MB-0i): super-admin hardening and client-admin management.
--
-- DexLanka is the one platform operator. This migration makes the database enforce that, records the operator's
-- sign-ins (time and address) and its one current session, keeps failed operator passwords per client address, adds
-- the operator's break-glass activation links and the ADMIN_ACTIVATION purpose of workspace activation links, and
-- turns platform_audit_events into a hash chain (backfilled here).

-- ALTER TABLE ... DISABLE/ENABLE TRIGGER and the new constraints take an exclusive lock on platform_audit_events and
-- platform_operators (small tables, rarely written). Give up after 30 seconds instead of queueing behind a long
-- transaction and stalling every request behind it; run again in a quiet moment (docs/deployment/OPERATIONS.md).
SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ exactly one platform operator
ALTER TABLE platform_operators
    ADD COLUMN retired_at timestamptz,
    -- SHA-256 (hex) of the marker held by the one current operator session; a completed sign-in replaces it.
    ADD COLUMN session_marker text CHECK (session_marker IS NULL OR session_marker ~ '^[0-9a-f]{64}$'),
    ADD COLUMN last_login_ip text CHECK (last_login_ip IS NULL OR length(last_login_ip) <= 64),
    ADD COLUMN previous_login_at timestamptz,
    ADD COLUMN previous_login_ip text CHECK (previous_login_ip IS NULL OR length(previous_login_ip) <= 64);

-- Guard (V98 style): an installation with more than one active operator must choose which one stays. Nothing is
-- guessed; the migration stops with the list and the statement to run.
DO $$
DECLARE
    n integer;
    who text;
BEGIN
    SELECT count(*), string_agg(id || ' <' || email || '>', ', ' ORDER BY created_at, id)
    INTO n, who FROM platform_operators WHERE active;
    IF n > 1 THEN
        RAISE EXCEPTION 'V114: % active platform operators (%). DexLanka has exactly one. Keep one and deactivate the others (UPDATE platform_operators SET active=false, session_version=session_version+1 WHERE id <> ''<id to keep>''), then migrate again. See docs/deployment/OPERATIONS.md, "Exactly one platform operator".', n, who;
    END IF;
END $$;

-- Every other row is retired for good: keep the active operator, or (none active) the newest row, which break-glass
-- recovery can bring back. Retired rows stay for the audit trail's references and can never sign in again.
INSERT INTO platform_audit_events(id, operator_id, operator_name, action, reference, detail)
SELECT gen_random_uuid()::text, o.id, 'System', 'OPERATOR_RETIRED', o.email,
       'V114: DexLanka has exactly one platform operator; this inactive operator account was retired'
FROM platform_operators o
WHERE o.id <> COALESCE((SELECT id FROM platform_operators WHERE active),
                       (SELECT id FROM platform_operators ORDER BY created_at DESC, id DESC LIMIT 1));
UPDATE platform_operators
SET retired_at = now(), active = false, session_version = session_version + 1, updated_at = now()
WHERE id <> COALESCE((SELECT id FROM platform_operators WHERE active),
                     (SELECT id FROM platform_operators ORDER BY created_at DESC, id DESC LIMIT 1));

-- A unique index on a constant: at most one row that is not retired, whoever inserts it.
CREATE UNIQUE INDEX platform_operators_exactly_one ON platform_operators ((true)) WHERE retired_at IS NULL;
ALTER TABLE platform_operators
    ADD CONSTRAINT platform_operators_retired_inactive CHECK (retired_at IS NULL OR NOT active);

-- Retirement happens only in this migration: afterwards no one (the API's runtime role included) can retire the
-- operator to make room for another, bring a retired row back, insert a retired row or delete an operator.
CREATE FUNCTION guard_platform_operator_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'The platform operator cannot be deleted';
    END IF;
    IF TG_OP = 'INSERT' AND NEW.retired_at IS NOT NULL THEN
        RAISE EXCEPTION 'A platform operator cannot be created retired';
    END IF;
    IF TG_OP = 'UPDATE' AND NEW.retired_at IS DISTINCT FROM OLD.retired_at THEN
        RAISE EXCEPTION 'DexLanka has exactly one platform operator; it cannot be retired or replaced';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER platform_operators_identity_guard BEFORE INSERT OR UPDATE OF retired_at OR DELETE ON platform_operators
    FOR EACH ROW EXECUTE FUNCTION guard_platform_operator_identity();
CREATE TRIGGER platform_operators_truncate_guard BEFORE TRUNCATE ON platform_operators
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ break-glass activation links of the operator
-- Issued only by the server-side recovery command (lk.dexlanka.erp.platform.OperatorRecovery), never over HTTP; used
-- through the public POST /api/auth/activation like a workspace link. Same storage rules as V97: SHA-256 of the token,
-- single use, never deleted, only used_at or revoked_at may change, once.
CREATE TABLE platform_operator_activation_tokens (
    id text PRIMARY KEY,
    operator_id text NOT NULL REFERENCES platform_operators(id),
    token_hash text NOT NULL UNIQUE CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    used_at timestamptz,
    revoked_at timestamptz,
    CONSTRAINT platform_operator_activation_tokens_expiry CHECK (expires_at > created_at),
    CONSTRAINT platform_operator_activation_tokens_one_outcome CHECK (used_at IS NULL OR revoked_at IS NULL)
);
CREATE UNIQUE INDEX platform_operator_activation_tokens_open ON platform_operator_activation_tokens (operator_id)
    WHERE used_at IS NULL AND revoked_at IS NULL;

CREATE FUNCTION guard_platform_operator_activation_token() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Activation links are kept as history and cannot be deleted';
    END IF;
    IF NEW.id IS DISTINCT FROM OLD.id OR NEW.operator_id IS DISTINCT FROM OLD.operator_id
       OR NEW.token_hash IS DISTINCT FROM OLD.token_hash OR NEW.created_at IS DISTINCT FROM OLD.created_at
       OR NEW.expires_at IS DISTINCT FROM OLD.expires_at
       OR (OLD.used_at IS NOT NULL AND NEW.used_at IS DISTINCT FROM OLD.used_at)
       OR (OLD.revoked_at IS NOT NULL AND NEW.revoked_at IS DISTINCT FROM OLD.revoked_at) THEN
        RAISE EXCEPTION 'An activation link can only be marked used or revoked, once';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER platform_operator_activation_tokens_guard BEFORE UPDATE OR DELETE ON platform_operator_activation_tokens
    FOR EACH ROW EXECUTE FUNCTION guard_platform_operator_activation_token();

-- ------------------------------------------------------------------ workspace administrators' activation links
-- MB-0i: the operator adds administrators and forces password resets with single-use links (purpose ADMIN_ACTIVATION);
-- FIRST_ADMIN_ACTIVATION stays for the provisioned first administrator (V97).
ALTER TABLE account_activation_tokens DROP CONSTRAINT account_activation_tokens_purpose_check;
ALTER TABLE account_activation_tokens ADD CONSTRAINT account_activation_tokens_purpose_check
    CHECK (purpose IN ('FIRST_ADMIN_ACTIVATION', 'ADMIN_ACTIVATION'));

-- ------------------------------------------------------------------ failed operator passwords per client address
-- Operational state like sign_in_attempts (rows older than 24 hours are deleted by the API): the operator's sign-in name
-- is never hard-locked; an address that keeps failing waits longer and longer (lk.dexlanka.erp.platform.SignInProtection).
CREATE TABLE platform_operator_sign_in_failures (
    id text PRIMARY KEY,
    ip text NOT NULL CHECK (length(ip) BETWEEN 1 AND 64),
    created_at timestamptz NOT NULL
);
CREATE INDEX platform_operator_sign_in_failures_ip ON platform_operator_sign_in_failures (ip, created_at DESC);
CREATE INDEX platform_operator_sign_in_failures_created ON platform_operator_sign_in_failures (created_at);

-- ------------------------------------------------------------------ tamper-evident platform audit
ALTER TABLE platform_audit_events
    ADD COLUMN changes jsonb,
    ADD COLUMN ip text CHECK (ip IS NULL OR length(ip) <= 64),
    ADD COLUMN request_id text CHECK (request_id IS NULL OR length(request_id) <= 128),
    ADD COLUMN chain_no bigint,
    ADD COLUMN prev_hash text,
    ADD COLUMN row_hash text;

-- One field of the canonical row: '-' for null, else its length in characters, ':' and the text, so no value can
-- imitate a field boundary. lk.dexlanka.erp.platform.PlatformAudit#canonical builds the same text in Java.
CREATE FUNCTION platform_audit_field(v text) RETURNS text LANGUAGE sql IMMUTABLE AS $$
    SELECT CASE WHEN v IS NULL THEN '-' ELSE length(v)::text || ':' || v END
$$;

-- The canonical row (version tag, then every stored field in a fixed order, created_at in UTC with microseconds and the
-- previous row's hash) and its SHA-256 in lower-case hex.
CREATE FUNCTION platform_audit_hash(
    p_chain_no bigint, p_id text, p_operator_id text, p_operator_name text, p_action text, p_workspace_id text,
    p_reference text, p_detail text, p_changes jsonb, p_ip text, p_request_id text, p_created_at timestamptz,
    p_prev_hash text) RETURNS text LANGUAGE sql STABLE AS $$
    SELECT encode(sha256(convert_to(
        'dexlanka-platform-audit-v1'
        || '|' || platform_audit_field(p_chain_no::text)
        || '|' || platform_audit_field(p_id)
        || '|' || platform_audit_field(p_operator_id)
        || '|' || platform_audit_field(p_operator_name)
        || '|' || platform_audit_field(p_action)
        || '|' || platform_audit_field(p_workspace_id)
        || '|' || platform_audit_field(p_reference)
        || '|' || platform_audit_field(p_detail)
        || '|' || platform_audit_field(p_changes::text)
        || '|' || platform_audit_field(p_ip)
        || '|' || platform_audit_field(p_request_id)
        || '|' || platform_audit_field(to_char(p_created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'))
        || '|' || platform_audit_field(p_prev_hash), 'UTF8')), 'hex')
$$;

-- Backfill the existing rows in their original order (seq). The append-only trigger is off for these statements only;
-- the migration role owns the table.
ALTER TABLE platform_audit_events DISABLE TRIGGER platform_audit_events_immutable;
UPDATE platform_audit_events e SET chain_no = o.n
FROM (SELECT id, row_number() OVER (ORDER BY seq) AS n FROM platform_audit_events) o
WHERE o.id = e.id;
DO $$
DECLARE
    r record;
    prev text := repeat('0', 64);
    h text;
BEGIN
    FOR r IN SELECT * FROM platform_audit_events ORDER BY chain_no LOOP
        h := platform_audit_hash(r.chain_no, r.id, r.operator_id, r.operator_name, r.action, r.workspace_id,
                                 r.reference, r.detail, r.changes, r.ip, r.request_id, r.created_at, prev);
        UPDATE platform_audit_events SET prev_hash = prev, row_hash = h WHERE id = r.id;
        prev := h;
    END LOOP;
END $$;
ALTER TABLE platform_audit_events ENABLE TRIGGER platform_audit_events_immutable;

ALTER TABLE platform_audit_events
    ALTER COLUMN chain_no SET NOT NULL,
    ALTER COLUMN prev_hash SET NOT NULL,
    ALTER COLUMN row_hash SET NOT NULL,
    ADD CONSTRAINT platform_audit_events_chain_no UNIQUE (chain_no),
    -- A linear chain: no two rows can name the same predecessor (a fork fails the second transaction).
    ADD CONSTRAINT platform_audit_events_prev_hash UNIQUE (prev_hash),
    ADD CONSTRAINT platform_audit_events_chain_shape
        CHECK (chain_no >= 1 AND prev_hash ~ '^[0-9a-f]{64}$' AND row_hash ~ '^[0-9a-f]{64}$');

-- Every insert is chained by the database: whatever the client sends for chain_no, prev_hash or row_hash is replaced.
-- A transaction advisory lock serializes the appends until commit, so the next row always sees the previous one.
CREATE FUNCTION chain_platform_audit_event() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    last_no bigint;
    last_hash text;
BEGIN
    PERFORM pg_advisory_xact_lock(1145395265); -- 0x44455841, distinct from the operator command lock
    SELECT chain_no, row_hash INTO last_no, last_hash FROM platform_audit_events ORDER BY chain_no DESC LIMIT 1;
    NEW.created_at := COALESCE(NEW.created_at, now());
    NEW.chain_no := COALESCE(last_no, 0) + 1;
    NEW.prev_hash := COALESCE(last_hash, repeat('0', 64));
    NEW.row_hash := platform_audit_hash(NEW.chain_no, NEW.id, NEW.operator_id, NEW.operator_name, NEW.action,
                                        NEW.workspace_id, NEW.reference, NEW.detail, NEW.changes, NEW.ip,
                                        NEW.request_id, NEW.created_at, NEW.prev_hash);
    RETURN NEW;
END $$;
CREATE TRIGGER platform_audit_events_chain BEFORE INSERT ON platform_audit_events
    FOR EACH ROW EXECUTE FUNCTION chain_platform_audit_event();
-- UPDATE and DELETE stay refused by platform_audit_events_immutable (V42) and TRUNCATE by
-- platform_audit_events_truncate_guard (V98).

-- Runtime role: the afterMigrate callback grants SELECT, INSERT, UPDATE, DELETE on the new tables and EXECUTE on the
-- new functions (the triggers above refuse what must not change).
