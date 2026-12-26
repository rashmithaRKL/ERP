-- V129: the production sign-in foundation (docs/security/SIGN_IN.md, plan MB-2a, MB-2b, MB-2c and MB-2g).
--
-- MB-2a persons, expand-and-contract (plan section 5). A person is a human with one sign-in name, one password and one
-- authenticator; a users row stays the person's membership in one workspace (role, home company, active flag, the 213
-- foreign keys). This migration is the EXPAND step: persons is added and backfilled, users.person_id links every
-- membership to its person, global e-mail uniqueness moves to persons, and the credential columns of users become
-- deprecated copies. The API now reads and writes the credentials on persons. A later CONTRACT slot drops the
-- deprecated columns listed in SIGN_IN.md together with the mirror trigger below; nothing is dropped here.

-- ------------------------------------------------------------------ persons (platform-owned)
CREATE TABLE persons (
    id text PRIMARY KEY,
    email text NOT NULL CHECK (length(btrim(email)) BETWEEN 3 AND 320),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 160),
    password_hash text NOT NULL,
    must_change_password boolean NOT NULL DEFAULT false,
    password_changed_at timestamptz,
    -- The authenticator secret is AES-GCM sealed with an id as associated data (V17 MfaSecrets): the person's id for a
    -- set-up made after V129, the V17 user id for a secret carried over by the backfill.
    mfa_secret text,
    mfa_secret_bound_to text,
    mfa_enabled_at timestamptz,
    mfa_last_step bigint,
    email_verified_at timestamptz,
    -- No foreign key to tenants on the sign-in tables: its key-share lock would queue every sign-in behind the
    -- workspace write lock (Store.lock, SELECT ... FROM tenants FOR UPDATE). Workspaces are never deleted.
    last_workspace_id text,
    last_sign_in_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz,
    CONSTRAINT persons_mfa_consistent CHECK ((mfa_secret IS NULL) = (mfa_enabled_at IS NULL)
                                             AND (mfa_secret IS NULL) = (mfa_secret_bound_to IS NULL))
);
CREATE UNIQUE INDEX persons_email ON persons (lower(email));

-- Recovery codes of a person's authenticator (SHA-256 of the code, single use). Replaces mfa_recovery_codes, which the
-- contract step drops.
CREATE TABLE person_recovery_codes (
    id text PRIMARY KEY,
    person_id text NOT NULL REFERENCES persons(id),
    code_hash text NOT NULL CHECK (code_hash ~ '^[0-9a-f]{64}$'),
    created_at timestamptz NOT NULL DEFAULT now(),
    used_at timestamptz,
    UNIQUE (person_id, code_hash)
);
CREATE INDEX person_recovery_codes_open ON person_recovery_codes (person_id) WHERE used_at IS NULL;

-- ------------------------------------------------------------------ backfill (deterministic merge)
-- One person per lower(email). When several accounts share an address (e-mails differing only in case, the only
-- duplicates the V1 unique constraint allowed), they merge into one person whose credentials come from ONE of them,
-- the first by: two-step sign-in on, latest sign-in, latest password change, oldest account, smallest id. Its
-- password, forced-change flag, authenticator and recovery codes become the person's; the other accounts' passwords and
-- authenticators stop working (their holders use Forgot password). Two such accounts in the SAME workspace cannot
-- become one membership: the migration stops and names the workspace, to be resolved by hand first.
ALTER TABLE users NO FORCE ROW LEVEL SECURITY;
ALTER TABLE mfa_recovery_codes NO FORCE ROW LEVEL SECURITY;

DO $$
DECLARE v_clash text;
BEGIN
  SELECT tenant_id || ' (' || lower(email) || ')' INTO v_clash
  FROM users GROUP BY tenant_id, lower(email) HAVING count(*) > 1 LIMIT 1;
  IF v_clash IS NOT NULL THEN
    RAISE EXCEPTION 'V129: two accounts of one workspace share an e-mail address apart from case: %', v_clash
      USING HINT = 'Give one of them another address, then migrate again (docs/security/SIGN_IN.md)';
  END IF;
END $$;

ALTER TABLE users ADD COLUMN person_id text REFERENCES persons(id);

-- The winner of each address carries its credentials; the person's last workspace is the membership signed in last.
INSERT INTO persons(id, email, name, password_hash, must_change_password, password_changed_at, mfa_secret,
                    mfa_secret_bound_to, mfa_enabled_at, mfa_last_step, last_workspace_id, last_sign_in_at, created_at)
SELECT DISTINCT ON (lower(u.email))
       gen_random_uuid()::text, u.email, u.name, u.password_hash, u.must_change_password, u.password_changed_at,
       u.mfa_secret, CASE WHEN u.mfa_secret IS NOT NULL THEN u.id END, u.mfa_enabled_at, u.mfa_last_step,
       (SELECT o.tenant_id FROM users o WHERE lower(o.email) = lower(u.email)
        ORDER BY o.last_login_at DESC NULLS LAST, o.created_at, o.id LIMIT 1),
       (SELECT max(o.last_login_at) FROM users o WHERE lower(o.email) = lower(u.email)),
       (SELECT min(o.created_at) FROM users o WHERE lower(o.email) = lower(u.email))
FROM users u
ORDER BY lower(u.email), (u.mfa_enabled_at IS NOT NULL) DESC, u.last_login_at DESC NULLS LAST,
         u.password_changed_at DESC NULLS LAST, u.created_at, u.id;

UPDATE users u SET person_id = p.id FROM persons p WHERE lower(u.email) = lower(p.email);

-- The recovery codes of the account whose authenticator the person kept.
INSERT INTO person_recovery_codes(id, person_id, code_hash, created_at, used_at)
SELECT c.id, p.id, c.code_hash, c.created_at, c.used_at
FROM mfa_recovery_codes c JOIN users u ON u.id = c.user_id JOIN persons p ON p.id = u.person_id
WHERE p.mfa_secret_bound_to = u.id;

ALTER TABLE users ALTER COLUMN person_id SET NOT NULL;
ALTER TABLE users ADD CONSTRAINT users_workspace_person UNIQUE (tenant_id, person_id);
-- Global uniqueness moves to persons; within one workspace an address still names one membership.
ALTER TABLE users DROP CONSTRAINT users_email_key;
CREATE UNIQUE INDEX users_workspace_email ON users (tenant_id, lower(email));
CREATE INDEX users_person ON users (person_id);

ALTER TABLE users FORCE ROW LEVEL SECURITY;
ALTER TABLE mfa_recovery_codes FORCE ROW LEVEL SECURITY;

-- ------------------------------------------------------------------ transition triggers on users
-- A membership inserted without a person (every V128-era code path, the demo seeds, the tests) creates its person
-- from its own columns. An address that already belongs to a person is refused, exactly as the V1 unique constraint
-- refused it: joining a second workspace is an invitation (or a deliberate person_id), never an accident.
-- With person_id given (an accepted invitation), the membership's deprecated copies are filled from the person.
CREATE FUNCTION user_person() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE p persons%ROWTYPE;
BEGIN
  IF NEW.person_id IS NULL THEN
    IF EXISTS (SELECT 1 FROM persons WHERE lower(email) = lower(btrim(NEW.email))) THEN
      RAISE EXCEPTION 'This email address already has an account; invite it to the workspace instead'
        USING ERRCODE = '23505';
    END IF;
    NEW.person_id := gen_random_uuid()::text;
    INSERT INTO persons(id, email, name, password_hash, must_change_password, password_changed_at, mfa_secret,
                        mfa_secret_bound_to, mfa_enabled_at, mfa_last_step, created_at)
    VALUES (NEW.person_id, NEW.email, NEW.name, NEW.password_hash, NEW.must_change_password, NEW.password_changed_at,
            NEW.mfa_secret, CASE WHEN NEW.mfa_secret IS NOT NULL THEN NEW.id END, NEW.mfa_enabled_at,
            NEW.mfa_last_step, COALESCE(NEW.created_at, now()));
  ELSE
    SELECT * INTO p FROM persons WHERE id = NEW.person_id;
    IF NOT FOUND THEN
      RAISE EXCEPTION 'Unknown person' USING ERRCODE = '23503';
    END IF;
    NEW.email := p.email;
    NEW.password_hash := p.password_hash;
    NEW.must_change_password := p.must_change_password;
    NEW.password_changed_at := p.password_changed_at;
    NEW.mfa_secret := p.mfa_secret;
    NEW.mfa_enabled_at := p.mfa_enabled_at;
    NEW.mfa_last_step := p.mfa_last_step;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER users_person BEFORE INSERT ON users FOR EACH ROW EXECUTE FUNCTION user_person();
ALTER TABLE users ENABLE ALWAYS TRIGGER users_person;

-- Legacy writes of a deprecated credential column (older code paths, tests, operator scripts) reach the person, so the
-- credential that is read (persons) is never older than one written the old way. A column is taken only when the
-- write changed it and it differs from the person's: the application's own copy-back of the person's credentials into
-- every membership (lk.dexlanka.erp.platform.Persons#sync) therefore changes nothing here. A secret written the old
-- way was sealed with this user's id, which mfa_secret_bound_to records.
CREATE FUNCTION mirror_user_credentials() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE p persons%ROWTYPE;
BEGIN
  SELECT * INTO p FROM persons WHERE id = NEW.person_id FOR UPDATE;
  IF NOT FOUND THEN
    RETURN NULL;
  END IF;
  IF NEW.password_hash IS DISTINCT FROM OLD.password_hash AND NEW.password_hash IS DISTINCT FROM p.password_hash THEN
    p.password_hash := NEW.password_hash;
  END IF;
  IF NEW.must_change_password IS DISTINCT FROM OLD.must_change_password
     AND NEW.must_change_password IS DISTINCT FROM p.must_change_password THEN
    p.must_change_password := NEW.must_change_password;
  END IF;
  IF NEW.password_changed_at IS DISTINCT FROM OLD.password_changed_at
     AND NEW.password_changed_at IS DISTINCT FROM p.password_changed_at THEN
    p.password_changed_at := NEW.password_changed_at;
  END IF;
  IF NEW.mfa_secret IS DISTINCT FROM OLD.mfa_secret AND NEW.mfa_secret IS DISTINCT FROM p.mfa_secret THEN
    p.mfa_secret := NEW.mfa_secret;
    p.mfa_secret_bound_to := CASE WHEN NEW.mfa_secret IS NULL THEN NULL ELSE NEW.id END;
  END IF;
  IF NEW.mfa_enabled_at IS DISTINCT FROM OLD.mfa_enabled_at AND NEW.mfa_enabled_at IS DISTINCT FROM p.mfa_enabled_at THEN
    p.mfa_enabled_at := NEW.mfa_enabled_at;
  END IF;
  IF NEW.mfa_last_step IS DISTINCT FROM OLD.mfa_last_step AND NEW.mfa_last_step IS DISTINCT FROM p.mfa_last_step THEN
    p.mfa_last_step := NEW.mfa_last_step;
  END IF;
  UPDATE persons SET password_hash = p.password_hash, must_change_password = p.must_change_password,
                     password_changed_at = p.password_changed_at, mfa_secret = p.mfa_secret,
                     mfa_secret_bound_to = p.mfa_secret_bound_to, mfa_enabled_at = p.mfa_enabled_at,
                     mfa_last_step = p.mfa_last_step, updated_at = now()
  WHERE id = p.id
    AND (password_hash, must_change_password, password_changed_at, mfa_secret, mfa_secret_bound_to, mfa_enabled_at,
         mfa_last_step)
        IS DISTINCT FROM (p.password_hash, p.must_change_password, p.password_changed_at, p.mfa_secret,
                          p.mfa_secret_bound_to, p.mfa_enabled_at, p.mfa_last_step);
  IF p.mfa_enabled_at IS NULL THEN
    DELETE FROM person_recovery_codes WHERE person_id = p.id;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER users_mirror_credentials
    AFTER UPDATE OF password_hash, must_change_password, password_changed_at, mfa_secret, mfa_enabled_at, mfa_last_step
    ON users FOR EACH ROW
    WHEN (NEW.password_hash IS DISTINCT FROM OLD.password_hash
          OR NEW.must_change_password IS DISTINCT FROM OLD.must_change_password
          OR NEW.password_changed_at IS DISTINCT FROM OLD.password_changed_at
          OR NEW.mfa_secret IS DISTINCT FROM OLD.mfa_secret
          OR NEW.mfa_enabled_at IS DISTINCT FROM OLD.mfa_enabled_at
          OR NEW.mfa_last_step IS DISTINCT FROM OLD.mfa_last_step)
    EXECUTE FUNCTION mirror_user_credentials();
ALTER TABLE users ENABLE ALWAYS TRIGGER users_mirror_credentials;

-- users.email is a copy of the person's address. A legacy write of it (the demo client's rename of its sample sign-ins,
-- operator scripts) moves the person's address too, so the sign-in follows; the address is then unconfirmed and open
-- links sent to the old one are revoked. Refused for a person who belongs to another workspace as well: one
-- workspace never moves a sign-in that another one uses. The memberships are counted through person_memberships,
-- because this workspace's own scope cannot see the others.
CREATE FUNCTION mirror_user_email() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE p persons%ROWTYPE;
BEGIN
  SELECT * INTO p FROM persons WHERE id = NEW.person_id FOR UPDATE;
  IF NOT FOUND OR p.email = NEW.email THEN
    RETURN NULL;
  END IF;
  IF (SELECT count(*) FROM person_memberships(NEW.person_id)) > 1 THEN
    RAISE EXCEPTION 'This sign-in is also used in another workspace; its address cannot be changed here'
      USING ERRCODE = '23514';
  END IF;
  UPDATE persons SET email = NEW.email,
                     email_verified_at = CASE WHEN lower(email) = lower(NEW.email) THEN email_verified_at END,
                     updated_at = now()
  WHERE id = p.id;
  IF lower(p.email) IS DISTINCT FROM lower(NEW.email) THEN
    UPDATE person_tokens SET revoked_at = now()
    WHERE person_id = p.id AND used_at IS NULL AND revoked_at IS NULL;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER users_mirror_email AFTER UPDATE OF email ON users FOR EACH ROW
    WHEN (NEW.email IS DISTINCT FROM OLD.email)
    EXECUTE FUNCTION mirror_user_email();
ALTER TABLE users ENABLE ALWAYS TRIGGER users_mirror_email;

-- A person's sign-in name is not a platform operator's (the V42 single name space), and the reverse.
CREATE OR REPLACE FUNCTION reject_shared_sign_in_email() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM pg_advisory_xact_lock(hashtextextended(lower(NEW.email), 42));
  IF TG_TABLE_NAME IN ('users', 'persons') THEN
    IF EXISTS (SELECT 1 FROM platform_operators WHERE lower(email) = lower(NEW.email)) THEN
      RAISE EXCEPTION 'This email address belongs to a platform operator; use another address';
    END IF;
  ELSIF EXISTS (SELECT 1 FROM persons WHERE lower(email) = lower(NEW.email)) THEN
    RAISE EXCEPTION 'This email address belongs to a workspace user; use another address for the operator';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER persons_email_not_operator BEFORE INSERT OR UPDATE OF email ON persons
    FOR EACH ROW EXECUTE FUNCTION reject_shared_sign_in_email();

-- ------------------------------------------------------------------ MB-2b one-time links of a person
-- Password reset and e-mail verification links: 256 random bits, only the SHA-256 is stored, single use, short-lived.
-- workspace_id is the workspace whose e-mail channel sent the link. Rows are kept as history (no delete) and only
-- used_at or revoked_at may be set, once.
CREATE TABLE person_tokens (
    id text PRIMARY KEY,
    person_id text NOT NULL REFERENCES persons(id),
    purpose text NOT NULL CHECK (purpose IN ('PASSWORD_RESET', 'EMAIL_VERIFICATION')),
    token_hash text NOT NULL UNIQUE CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    email text NOT NULL,
    workspace_id text,
    requested_ip text CHECK (requested_ip IS NULL OR length(requested_ip) <= 64),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    used_at timestamptz,
    revoked_at timestamptz,
    CONSTRAINT person_tokens_expiry CHECK (expires_at > created_at),
    CONSTRAINT person_tokens_one_outcome CHECK (used_at IS NULL OR revoked_at IS NULL)
);
CREATE INDEX person_tokens_person ON person_tokens (person_id, purpose, created_at DESC);

CREATE FUNCTION guard_person_token() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Sign-in links are kept as history and cannot be deleted';
  END IF;
  IF NEW.id IS DISTINCT FROM OLD.id OR NEW.person_id IS DISTINCT FROM OLD.person_id
     OR NEW.purpose IS DISTINCT FROM OLD.purpose OR NEW.token_hash IS DISTINCT FROM OLD.token_hash
     OR NEW.email IS DISTINCT FROM OLD.email OR NEW.workspace_id IS DISTINCT FROM OLD.workspace_id
     OR NEW.created_at IS DISTINCT FROM OLD.created_at OR NEW.expires_at IS DISTINCT FROM OLD.expires_at
     OR (OLD.used_at IS NOT NULL AND NEW.used_at IS DISTINCT FROM OLD.used_at)
     OR (OLD.revoked_at IS NOT NULL AND NEW.revoked_at IS DISTINCT FROM OLD.revoked_at) THEN
    RAISE EXCEPTION 'A sign-in link can only be marked used or revoked, once';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER person_tokens_guard BEFORE UPDATE OR DELETE ON person_tokens
    FOR EACH ROW EXECUTE FUNCTION guard_person_token();

-- ------------------------------------------------------------------ MB-2b invitations (tenant-owned)
-- An administrator invites an address into the workspace with a role and a home company. The link (256 random bits,
-- SHA-256 stored) is accepted once before it expires: by a new person who sets a password, or by the existing person
-- of that address after signing in. Accepting creates the membership (users row) with the invited role and company.
CREATE TABLE user_invitations (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    email text NOT NULL CHECK (length(btrim(email)) BETWEEN 3 AND 320),
    name text CHECK (name IS NULL OR length(name) <= 160),
    role text NOT NULL,
    default_company_id text NOT NULL,
    token_hash text NOT NULL UNIQUE CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    -- EMAIL: the link went to the address (accepting proves the mailbox); LINK: the administrator handed it over.
    delivery text NOT NULL CHECK (delivery IN ('EMAIL', 'LINK')),
    invited_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    accepted_at timestamptz,
    accepted_user_id text,
    revoked_at timestamptz,
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, default_company_id) REFERENCES companies(tenant_id, id),
    FOREIGN KEY (tenant_id, invited_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, accepted_user_id) REFERENCES users(tenant_id, id),
    CONSTRAINT user_invitations_expiry CHECK (expires_at > created_at),
    CONSTRAINT user_invitations_one_outcome CHECK (accepted_at IS NULL OR revoked_at IS NULL),
    CONSTRAINT user_invitations_accepted CHECK ((accepted_at IS NULL) = (accepted_user_id IS NULL))
);
CREATE INDEX user_invitations_workspace ON user_invitations (tenant_id, created_at DESC);
CREATE UNIQUE INDEX user_invitations_open ON user_invitations (tenant_id, lower(email))
    WHERE accepted_at IS NULL AND revoked_at IS NULL;

DO $$
DECLARE v_def text;
BEGIN
  SELECT pg_get_constraintdef(c.oid) INTO v_def FROM pg_constraint c
  WHERE c.conrelid = 'users'::regclass AND c.conname = 'users_role_check';
  IF v_def IS NULL OR position('CHECK' IN v_def) <> 1 THEN
    RAISE EXCEPTION 'V129: unexpected users_role_check definition: %', v_def;
  END IF;
  EXECUTE 'ALTER TABLE user_invitations ADD CONSTRAINT user_invitations_role_check ' || v_def;
END $$;

CREATE FUNCTION guard_user_invitation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Invitations are kept as history and cannot be deleted';
  END IF;
  IF NEW.id IS DISTINCT FROM OLD.id OR NEW.tenant_id IS DISTINCT FROM OLD.tenant_id
     OR NEW.email IS DISTINCT FROM OLD.email OR NEW.role IS DISTINCT FROM OLD.role
     OR NEW.default_company_id IS DISTINCT FROM OLD.default_company_id OR NEW.token_hash IS DISTINCT FROM OLD.token_hash
     OR NEW.invited_by IS DISTINCT FROM OLD.invited_by OR NEW.created_at IS DISTINCT FROM OLD.created_at
     OR NEW.expires_at IS DISTINCT FROM OLD.expires_at OR NEW.delivery IS DISTINCT FROM OLD.delivery
     OR NEW.name IS DISTINCT FROM OLD.name
     OR (OLD.accepted_at IS NOT NULL AND (NEW.accepted_at IS DISTINCT FROM OLD.accepted_at
                                          OR NEW.accepted_user_id IS DISTINCT FROM OLD.accepted_user_id))
     OR (OLD.revoked_at IS NOT NULL AND NEW.revoked_at IS DISTINCT FROM OLD.revoked_at) THEN
    RAISE EXCEPTION 'An invitation can only be accepted or revoked, once';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER user_invitations_guard BEFORE UPDATE OR DELETE ON user_invitations
    FOR EACH ROW EXECUTE FUNCTION guard_user_invitation();

ALTER TABLE user_invitations ENABLE ROW LEVEL SECURITY;
ALTER TABLE user_invitations FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON user_invitations
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
-- Opened only inside workspace_of_invitation_token below (the V120 pattern).
DO $$
BEGIN
  EXECUTE format('CREATE POLICY platform_access ON user_invitations FOR SELECT TO %I'
                 ' USING (current_setting(''app.platform_access'', true) = ''on'')', current_user);
END $$;

-- ------------------------------------------------------------------ MB-2c sessions
-- The sign-in session register: one row per signed-in browser of a person (the device list). The HTTP session holds a
-- random key whose SHA-256 is key_hash; the API ends a session whose row is ended, idle past idle_seconds or past
-- absolute_expires_at. workspace_id and user_id name the membership the session works in now (no foreign key to the
-- tenant-owned users: the register is the person's, across workspaces; none to tenants, see persons).
CREATE TABLE person_sessions (
    id text PRIMARY KEY,
    key_hash text NOT NULL UNIQUE CHECK (key_hash ~ '^[0-9a-f]{64}$'),
    person_id text NOT NULL REFERENCES persons(id),
    workspace_id text NOT NULL,
    user_id text NOT NULL,
    method text NOT NULL CHECK (method IN ('PASSWORD', 'DEMO', 'INVITATION', 'CONTINUED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    last_seen_at timestamptz NOT NULL DEFAULT now(),
    idle_seconds integer NOT NULL CHECK (idle_seconds > 0),
    absolute_expires_at timestamptz NOT NULL,
    ip text CHECK (ip IS NULL OR length(ip) <= 64),
    user_agent text CHECK (user_agent IS NULL OR length(user_agent) <= 400),
    time_zone text CHECK (time_zone IS NULL OR length(time_zone) <= 64),
    ended_at timestamptz,
    end_reason text CHECK (end_reason IN ('SIGNED_OUT', 'REVOKED', 'REVOKED_OTHERS', 'ADMIN_REVOKED',
                                          'PASSWORD_CHANGED', 'PASSWORD_RESET', 'IDLE', 'ABSOLUTE', 'ACCOUNT')),
    CONSTRAINT person_sessions_end CHECK ((ended_at IS NULL) = (end_reason IS NULL)),
    CONSTRAINT person_sessions_lifetime CHECK (absolute_expires_at > created_at)
);
CREATE INDEX person_sessions_person ON person_sessions (person_id, created_at DESC) WHERE ended_at IS NULL;
CREATE INDEX person_sessions_membership ON person_sessions (workspace_id, user_id) WHERE ended_at IS NULL;
CREATE INDEX person_sessions_ended ON person_sessions (ended_at);

-- The shared HTTP session store: every API instance reads and writes the sessions here, so a request may reach any
-- instance. id_hash is the SHA-256 of the session id (the cookie value never reaches the database); data is the
-- serialized session, read back through an allow-list of classes.
CREATE TABLE http_sessions (
    id_hash text PRIMARY KEY CHECK (id_hash ~ '^[0-9a-f]{64}$'),
    data bytea NOT NULL,
    version bigint NOT NULL DEFAULT 1,
    created_at timestamptz NOT NULL,
    last_access_at timestamptz NOT NULL,
    max_inactive_seconds integer NOT NULL,
    expires_at timestamptz NOT NULL
);
CREATE INDEX http_sessions_expires ON http_sessions (expires_at);

-- ------------------------------------------------------------------ security events
ALTER TABLE security_events DROP CONSTRAINT security_events_event_check;
ALTER TABLE security_events ADD CONSTRAINT security_events_event_check
    CHECK (event IN ('SIGN_IN_SUCCEEDED', 'SIGN_IN_FAILED', 'MFA_FAILED', 'ACCOUNT_LOCKED', 'SIGN_IN_BLOCKED',
                     'ACTIVATION_ISSUED', 'ACTIVATION_SUCCEEDED', 'ACTIVATION_FAILED', 'ACTIVATION_BLOCKED',
                     'POS_PIN_FAILED', 'POS_PIN_LOCKED',
                     'PASSWORD_RESET_REQUESTED', 'PASSWORD_RESET_SUCCEEDED', 'PASSWORD_RESET_FAILED',
                     'INVITATION_ACCEPTED', 'INVITATION_FAILED', 'EMAIL_VERIFIED', 'SESSION_REVOKED',
                     'WORKSPACE_SWITCHED'));

-- ------------------------------------------------------------------ reviewed SECURITY DEFINER functions (RLS.md)
-- The workspace of a sign-in name (now the person's e-mail): the person's last workspace when it is still a member,
-- else the oldest membership. Sign-in events and the e-mail checks use it.
CREATE OR REPLACE FUNCTION workspace_of_account(p_account text) RETURNS text
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
  v_workspace text;
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  SELECT u.tenant_id INTO v_workspace
  FROM public.persons p JOIN public.users u ON u.person_id = p.id
  WHERE lower(p.email) = lower(btrim(p_account))
  ORDER BY (u.tenant_id = p.last_workspace_id) DESC NULLS LAST, u.created_at, u.id
  LIMIT 1;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
  RETURN v_workspace;
END $$;

-- A person's memberships: workspace and user ids with the active flag, oldest first. Ids only, never a row of another
-- workspace; the caller reads each membership in its own workspace's context. Called only with the signed-in person
-- (or the person a correct password just named).
CREATE FUNCTION person_memberships(p_person text)
  RETURNS TABLE (workspace_id text, user_id text, active boolean)
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  RETURN QUERY SELECT u.tenant_id, u.id, u.active FROM public.users u
               WHERE u.person_id = p_person ORDER BY u.created_at, u.id;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
END $$;

-- The workspace of an invitation link (by the token's SHA-256), or NULL.
CREATE FUNCTION workspace_of_invitation_token(p_token_hash text) RETURNS text
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
  v_workspace text;
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  SELECT i.tenant_id INTO v_workspace FROM public.user_invitations i WHERE i.token_hash = p_token_hash LIMIT 1;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
  RETURN v_workspace;
END $$;

REVOKE ALL ON FUNCTION person_memberships(text) FROM PUBLIC;
REVOKE ALL ON FUNCTION workspace_of_invitation_token(text) FROM PUBLIC;
REVOKE ALL ON FUNCTION workspace_of_account(text) FROM PUBLIC;
