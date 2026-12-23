-- V113 (MB-0h): client modules. The V42 core is split into Base (always on) and three optional modules, INVENTORY,
-- WAREHOUSE and MANUFACTURING (entitlements/modules.json), and the platform operator can choose each workspace's
-- modules directly; plans stay as reusable templates that also carry the seat limit and the trial.
--
-- Locks: the constraint swap and the backfill take short locks on subscription_plans (a few rows) and CREATE OR
-- REPLACE FUNCTION waits for transactions that use workspace_plan. Give up after 30 seconds instead of queueing behind
-- a long transaction (as V98).
SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ module codes
-- Extend the plan constraint in place (V84 pattern), so codes added by earlier migrations stay allowed; the
-- workspace set below gets the very same list. A later module must extend both constraints.
DO $$
DECLARE
  v_def text;
  v_code text;
BEGIN
  SELECT pg_get_constraintdef(c.oid) INTO v_def FROM pg_constraint c
  WHERE c.conrelid = 'subscription_plans'::regclass AND c.conname = 'subscription_plans_modules_check';
  IF v_def IS NULL OR position('::text]' IN v_def) = 0 OR position('modules <@ ARRAY[' IN v_def) = 0 THEN
    RAISE EXCEPTION 'V113: unexpected subscription_plans_modules_check definition: %', v_def;
  END IF;
  FOREACH v_code IN ARRAY ARRAY['INVENTORY', 'WAREHOUSE', 'MANUFACTURING'] LOOP
    IF position(quote_literal(v_code) IN v_def) = 0 THEN
      v_def := regexp_replace(v_def, '::text\]', '::text, ' || quote_literal(v_code) || '::text]');
    END IF;
  END LOOP;
  ALTER TABLE subscription_plans DROP CONSTRAINT subscription_plans_modules_check;
  EXECUTE 'ALTER TABLE subscription_plans ADD CONSTRAINT subscription_plans_modules_check ' || v_def;

  -- ---------------------------------------------------------------- per-workspace module sets
  -- One row per workspace whose modules the operator has chosen. modules NULL = the workspace follows its plan again
  -- (the row stays so that revision only ever grows: an operator's stale expectedRevision can never match again).
  -- template_plan_id = the plan whose modules were copied (apply-template), NULL for a hand-picked set. Written only
  -- by operator commands (OperatorModules); never deleted, so a lost row can never widen a workspace's modules back to
  -- its plan's.
  CREATE TABLE workspace_modules (
      tenant_id text PRIMARY KEY REFERENCES tenants(id),
      modules text[],
      revision integer NOT NULL CHECK (revision >= 1),
      template_plan_id text REFERENCES subscription_plans(id),
      reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 5 AND 400),
      updated_by text REFERENCES platform_operators(id),
      updated_at timestamptz NOT NULL DEFAULT now(),
      CONSTRAINT workspace_modules_template_needs_modules CHECK (template_plan_id IS NULL OR modules IS NOT NULL)
  );
  EXECUTE 'ALTER TABLE workspace_modules ADD CONSTRAINT workspace_modules_modules_check ' || v_def;
END $$;

CREATE INDEX workspace_modules_template ON workspace_modules (template_plan_id) WHERE template_plan_id IS NOT NULL;

-- A deleted or truncated row would silently hand the workspace its plan's modules again: refuse both (V98 guard; test
-- cleanup runs under session_replication_role = replica, which skips them like every other guard).
CREATE TRIGGER workspace_modules_no_delete BEFORE DELETE ON workspace_modules
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER workspace_modules_truncate_guard BEFORE TRUNCATE ON workspace_modules
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ nobody loses anything
-- Inventory, warehouses and manufacturing were part of every plan's core: every plan keeps them, the protected
-- STANDARD plan included (the migration, not an operator, extends it, as V82 and V84 did).
ALTER TABLE subscription_plans DISABLE TRIGGER subscription_plan_guard;
UPDATE subscription_plans p
SET modules = p.modules || ARRAY(
        SELECT m FROM unnest(ARRAY['INVENTORY', 'WAREHOUSE', 'MANUFACTURING']::text[]) WITH ORDINALITY AS n(m, i)
        WHERE NOT (m = ANY (p.modules)) ORDER BY i)
WHERE NOT (p.modules @> ARRAY['INVENTORY', 'WAREHOUSE', 'MANUFACTURING']::text[]);
ALTER TABLE subscription_plans ENABLE TRIGGER subscription_plan_guard;

-- ------------------------------------------------------------------ the single definition of a workspace's plan
-- Unchanged signature and plan resolution (V42); modules is now the workspace's own set when the operator chose one,
-- else the plan's. The seat limit and the trial still come from the plan, so the seat-limit trigger is unaffected.
CREATE OR REPLACE FUNCTION workspace_plan(p_tenant text, p_day date)
RETURNS TABLE (subscription_id text, plan_id text, plan_code text, plan_name text, modules text[],
               seat_limit integer, effective_from date, trial_ends_on date)
LANGUAGE sql STABLE AS $$
  WITH active AS (
    SELECT w.id, w.plan_id, w.effective_from, w.trial_ends_on
    FROM workspace_subscriptions w
    WHERE w.tenant_id = p_tenant AND w.effective_from <= p_day
    ORDER BY w.effective_from DESC, w.seq DESC
    LIMIT 1)
  SELECT a.id, p.id, p.code, p.name,
         COALESCE((SELECT m.modules FROM workspace_modules m WHERE m.tenant_id = p_tenant), p.modules),
         p.seat_limit, a.effective_from, a.trial_ends_on
  FROM subscription_plans p
  LEFT JOIN active a ON true
  WHERE p.id = COALESCE((SELECT plan_id FROM active), 'plan-standard')
$$;
