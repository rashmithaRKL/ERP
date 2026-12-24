-- MB-1c: PostgreSQL row-level security on every tenant-owned table (plan section 5, docs/security/RLS.md).
--
-- Every tenant-owned table gets ENABLE and FORCE ROW LEVEL SECURITY and one permissive FOR ALL policy,
-- tenant_isolation, comparing tenant_id with app_current_tenant(): the transaction-local setting app.tenant_id that
-- the API's TenantContextDataSource sets before each statement. Without it the statement fails (fail-closed, loudly).
-- FORCE makes the policy apply to the table owner (the migration role) too: a later migration that reads or writes
-- existing workspace rows lifts FORCE for its own statements (ALTER TABLE … NO FORCE, then FORCE again).
--
-- Work that must find a workspace before it can set the context (sign-in, activation links, the background workers,
-- the operator console) goes through the SECURITY DEFINER functions at the end of this file. They are the reviewed
-- allow-list of section 5: each returns workspace ids or counts only, never a workspace's rows, and runs as the
-- migration role with app.platform_access = on, the only setting under which that role's platform_access policies
-- (SELECT only; one INSERT for security_events rows without a workspace) open. The runtime role is not the owner and
-- not a member of it (afterMigrate), so these policies never apply to it. TableClassificationTest checks the policies,
-- RowLevelSecurityTest the function list.

-- ------------------------------------------------------------------ tenant context (section 5)
-- The workspace of the transaction: app.tenant_id, trimmed. An unknown or malformed id matches no row.
-- Fail closed and loudly: reading or writing a tenant-owned table with the setting missing, empty or blank is an error
-- (SQLSTATE 42501), never an empty result, so a missing context cannot pass for "no rows" (a lockout counter, a credit
-- exposure, a limit). Inside a reviewed SECURITY DEFINER function below (app.platform_access = on) it is NULL instead:
-- the workspace policy matches nothing there and the function's platform_access policy decides.
CREATE FUNCTION app_missing_tenant_context() RETURNS text
  LANGUAGE plpgsql STABLE PARALLEL SAFE
  AS $$
BEGIN
  RAISE EXCEPTION 'No workspace context: tenant-owned rows are read and written only inside a workspace'
    USING ERRCODE = '42501', HINT = 'MB-1c: see docs/security/RLS.md';
END $$;

CREATE FUNCTION app_current_tenant() RETURNS text
  LANGUAGE sql STABLE PARALLEL SAFE
  AS $$
    SELECT CASE
             WHEN btrim(coalesce(current_setting('app.tenant_id', true), '')) <> ''
               THEN btrim(current_setting('app.tenant_id', true))
             WHEN current_setting('app.platform_access', true) = 'on' THEN NULL
             ELSE app_missing_tenant_context()
           END $$;

-- ------------------------------------------------------------------ tables with their own tenant_id
-- Every base table of the schema with a tenant_id column (233 at V120; TABLE_CLASSES.md lists them as tenant-owned).
-- Later migrations enable, force and add the policy for their own tables (TableClassificationTest fails otherwise).
DO $$
DECLARE
  t record;
  n integer := 0;
BEGIN
  FOR t IN
    SELECT c.relname
    FROM pg_class c
    JOIN pg_namespace s ON s.oid = c.relnamespace
    JOIN pg_attribute a ON a.attrelid = c.oid AND a.attname = 'tenant_id' AND NOT a.attisdropped
    WHERE s.nspname = current_schema() AND c.relkind IN ('r', 'p')
    ORDER BY c.relname
  LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t.relname);
    EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t.relname);
    EXECUTE format('CREATE POLICY tenant_isolation ON %I'
                   ' USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant())',
                   t.relname);
    n := n + 1;
  END LOOP;
  RAISE NOTICE 'MB-1c: row-level security on % tables with tenant_id', n;
END $$;

-- ------------------------------------------------------------------ child tables without tenant_id ('via' parent)
-- The run history of a job and the per-consumer delivery state of an outbox event belong to their parent's workspace.
ALTER TABLE background_job_runs ENABLE ROW LEVEL SECURITY;
ALTER TABLE background_job_runs FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON background_job_runs
  USING (EXISTS (SELECT 1 FROM background_jobs j
                 WHERE j.id = background_job_runs.job_id AND j.tenant_id = app_current_tenant()))
  WITH CHECK (EXISTS (SELECT 1 FROM background_jobs j
                      WHERE j.id = background_job_runs.job_id AND j.tenant_id = app_current_tenant()));

ALTER TABLE outbox_deliveries ENABLE ROW LEVEL SECURITY;
ALTER TABLE outbox_deliveries FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON outbox_deliveries
  USING (EXISTS (SELECT 1 FROM outbox_events e
                 WHERE e.id = outbox_deliveries.event_id AND e.tenant_id = app_current_tenant()))
  WITH CHECK (EXISTS (SELECT 1 FROM outbox_events e
                      WHERE e.id = outbox_deliveries.event_id AND e.tenant_id = app_current_tenant()));

-- ------------------------------------------------------------------ views
-- PostgreSQL 15+ (production: PostgreSQL 17) runs them with the caller's rights. PostgreSQL 14 (the embedded test and
-- demo cluster) has no security_invoker: a view runs as its owner, the migration role, which FORCE subjects to the same
-- tenant_isolation policies, and none of these views reads a table with a platform_access policy
-- (TableClassificationTest checks both).
DO $$
BEGIN
  IF current_setting('server_version_num')::integer >= 150000 THEN
    EXECUTE 'ALTER VIEW lot_genealogy_links SET (security_invoker = true)';
    EXECUTE 'ALTER VIEW machine_downtime SET (security_invoker = true)';
    EXECUTE 'ALTER VIEW tax_rate_periods SET (security_invoker = true)';
  END IF;
END $$;

-- ------------------------------------------------------------------ platform access (migration role only)
-- Opened only inside the functions below, for the role that owns them: each sets app.platform_access to on for its own
-- body and restores the previous value before it returns (an error aborts the (sub)transaction, which reverts it).
-- PostgreSQL 14 does not let a non-superuser attach a placeholder setting to a function, hence the explicit calls.
DO $$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['users', 'account_activation_tokens', 'audit_events', 'workspace_modules',
                           'workspace_subscriptions', 'background_jobs', 'outbox_events', 'outbox_deliveries',
                           'pos_pickup_orders', 'licence_status', 'licences'] LOOP
    EXECUTE format('CREATE POLICY platform_access ON %I FOR SELECT TO %I'
                   ' USING (current_setting(''app.platform_access'', true) = ''on'')', t, current_user);
  END LOOP;
  -- Sign-in events of platform operators and of names that match no account have no workspace.
  EXECUTE format('CREATE POLICY platform_access ON security_events FOR INSERT TO %I'
                 ' WITH CHECK (tenant_id IS NULL AND current_setting(''app.platform_access'', true) = ''on'')',
                 current_user);
END $$;

-- ------------------------------------------------------------------ pre-sign-in lookups
-- The workspace of a sign-in name (users.email is unique across workspaces), or NULL. Sign-in, MFA and sign-in events
-- then read the user under that workspace's context.
CREATE FUNCTION workspace_of_account(p_account text) RETURNS text
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
  v_workspace text;
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  SELECT u.tenant_id INTO v_workspace FROM public.users u WHERE lower(u.email) = lower(btrim(p_account)) LIMIT 1;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
  RETURN v_workspace;
END $$;

-- The workspace of an administrator activation link (by the token's SHA-256), or NULL.
CREATE FUNCTION workspace_of_activation_token(p_token_hash text) RETURNS text
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
  v_workspace text;
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  SELECT a.tenant_id INTO v_workspace FROM public.account_activation_tokens a WHERE a.token_hash = p_token_hash LIMIT 1;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
  RETURN v_workspace;
END $$;

-- One sign-in name space (V42): the operator side now asks workspace_of_account, which sees every workspace.
CREATE OR REPLACE FUNCTION reject_shared_sign_in_email() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM pg_advisory_xact_lock(hashtextextended(lower(NEW.email), 42));
  IF TG_TABLE_NAME = 'users' THEN
    IF EXISTS (SELECT 1 FROM platform_operators WHERE lower(email) = lower(NEW.email)) THEN
      RAISE EXCEPTION 'This email address belongs to a platform operator; use another address';
    END IF;
  ELSIF workspace_of_account(NEW.email) IS NOT NULL THEN
    RAISE EXCEPTION 'This email address belongs to a workspace user; use another address for the operator';
  END IF;
  RETURN NEW;
END $$;

-- A sign-in event without a workspace (an operator, or a name that matches no account).
CREATE FUNCTION record_platform_security_event(
    p_id text, p_user_id text, p_kind text, p_account text, p_event text, p_detail text, p_request_id text,
    p_ip text, p_user_agent text) RETURNS void
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  INSERT INTO public.security_events(id, tenant_id, user_id, kind, account, event, detail, request_id, ip, user_agent)
  VALUES (p_id, NULL, p_user_id, p_kind, p_account, p_event, p_detail, p_request_id, p_ip, p_user_agent);
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
END $$;

-- ------------------------------------------------------------------ background workers (MB-1e completes them)
-- Workspaces with a claimable job of these kinds, the most overdue first. The worker claims under each one's context.
CREATE FUNCTION platform_job_workspaces(p_kinds text[], p_limit integer) RETURNS SETOF text
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  RETURN QUERY
    SELECT j.tenant_id FROM public.background_jobs j
    WHERE j.kind = ANY (p_kinds) AND j.status IN ('QUEUED', 'RUNNING') AND j.next_action_at <= statement_timestamp()
    GROUP BY j.tenant_id ORDER BY min(j.next_action_at), j.tenant_id LIMIT p_limit;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
END $$;

-- Workspaces with outbox deliveries for this consumer not yet handed to a job, the oldest first.
CREATE FUNCTION platform_outbox_workspaces(p_consumer text, p_limit integer) RETURNS SETOF text
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  RETURN QUERY
    SELECT e.tenant_id FROM public.outbox_deliveries d JOIN public.outbox_events e ON e.id = d.event_id
    WHERE d.consumer_key = p_consumer AND d.job_id IS NULL
    GROUP BY e.tenant_id ORDER BY min(d.captured_at), e.tenant_id LIMIT p_limit;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
END $$;

-- Workspaces with open POS pickup orders past their expiry, the most overdue first.
CREATE FUNCTION platform_pickup_workspaces(p_limit integer) RETURNS SETOF text
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  RETURN QUERY
    SELECT o.tenant_id FROM public.pos_pickup_orders o
    WHERE o.status = 'OPEN' AND o.cod_delivery_id IS NULL
      AND o.expires_at <= (statement_timestamp() AT TIME ZONE 'Asia/Colombo')
    GROUP BY o.tenant_id ORDER BY min(o.expires_at), o.tenant_id LIMIT p_limit;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
END $$;

-- Operator metrics (MB-14a): counts across every workspace, never a payload or a workspace.
CREATE FUNCTION platform_job_depth()
  RETURNS TABLE (queued bigint, due bigint, oldest_due_at timestamptz, running bigint, dead bigint)
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
#variable_conflict use_column
DECLARE
  v_gate text := current_setting('app.platform_access', true);
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  RETURN QUERY
    SELECT count(*) FILTER (WHERE j.status = 'QUEUED'),
           count(*) FILTER (WHERE j.status = 'QUEUED' AND j.next_action_at <= statement_timestamp()),
           min(j.next_action_at) FILTER (WHERE j.status = 'QUEUED' AND j.next_action_at <= statement_timestamp()),
           count(*) FILTER (WHERE j.status = 'RUNNING'),
           count(*) FILTER (WHERE j.status = 'DEAD')
    FROM public.background_jobs j WHERE j.status IN ('QUEUED', 'RUNNING', 'DEAD');
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
END $$;

CREATE FUNCTION platform_outbox_backlog()
  RETURNS TABLE (unrelayed bigint, oldest_unrelayed_at timestamptz, undelivered bigint)
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
#variable_conflict use_column
DECLARE
  v_gate text := current_setting('app.platform_access', true);
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  RETURN QUERY
    SELECT count(*) FILTER (WHERE d.job_id IS NULL),
           min(d.captured_at) FILTER (WHERE d.job_id IS NULL),
           count(*) FILTER (WHERE d.job_id IS NOT NULL)
    FROM public.outbox_deliveries d WHERE d.delivered_at IS NULL;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
END $$;

-- Companies with a current licence or an enforced user limit (licence start-up sync and online checks).
CREATE FUNCTION platform_licensed_workspaces() RETURNS SETOF text
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
DECLARE
  v_gate text := current_setting('app.platform_access', true);
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  RETURN QUERY
    SELECT st.tenant_id FROM public.licence_status st
    WHERE st.user_limit IS NOT NULL
       OR EXISTS (SELECT 1 FROM public.licences l WHERE l.tenant_id = st.tenant_id AND l.status = 'CURRENT')
    ORDER BY st.tenant_id;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
END $$;

-- ------------------------------------------------------------------ operator console list (V42/V113)
-- One workspace's line of the operator's workspace list: the active plan and modules (workspace_plan, run here as the
-- owner), seats in use, the last activity, and whether an administrator's e-mail address is exactly p_search (lower
-- case; the list's search). It never returns an address, and a part of one matches nothing, so the function cannot be
-- used to guess addresses letter by letter.
CREATE FUNCTION platform_workspace_overview(p_tenant text, p_day date, p_search text)
  RETURNS TABLE (plan_code text, plan_name text, seat_limit integer, trial_ends_on date, modules text[],
                 modules_source text, seats_used bigint, last_activity_at timestamptz, admin_match boolean)
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public
  AS $$
#variable_conflict use_column
DECLARE
  v_gate text := current_setting('app.platform_access', true);
BEGIN
  PERFORM set_config('app.platform_access', 'on', true);
  RETURN QUERY
    SELECT p.plan_code, p.plan_name, p.seat_limit, p.trial_ends_on, p.modules,
           CASE WHEN EXISTS (SELECT 1 FROM public.workspace_modules m
                             WHERE m.tenant_id = p_tenant AND m.modules IS NOT NULL)
                THEN 'CUSTOM' ELSE 'PLAN' END,
           (SELECT count(*) FROM public.users u WHERE u.tenant_id = p_tenant AND u.active),
           GREATEST((SELECT max(a.created_at) FROM public.audit_events a WHERE a.tenant_id = p_tenant),
                    (SELECT max(u.last_login_at) FROM public.users u WHERE u.tenant_id = p_tenant)),
           p_search IS NOT NULL AND EXISTS (SELECT 1 FROM public.users u
                 WHERE u.tenant_id = p_tenant AND u.role = 'ADMIN' AND lower(u.email) = p_search)
    FROM public.workspace_plan(p_tenant, p_day) p;
  PERFORM set_config('app.platform_access', coalesce(v_gate, ''), true);
END $$;

-- The runtime role may call the functions (afterMigrate grants EXECUTE on all functions); nobody else.
DO $$
DECLARE
  f text;
BEGIN
  FOREACH f IN ARRAY ARRAY['workspace_of_account(text)', 'workspace_of_activation_token(text)',
                           'record_platform_security_event(text,text,text,text,text,text,text,text,text)',
                           'platform_job_workspaces(text[],integer)', 'platform_outbox_workspaces(text,integer)',
                           'platform_pickup_workspaces(integer)', 'platform_job_depth()',
                           'platform_outbox_backlog()', 'platform_licensed_workspaces()',
                           'platform_workspace_overview(text,date,text)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION %s FROM PUBLIC', f);
  END LOOP;
END $$;
