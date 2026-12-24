# Row-level security (MB-1c, V120)

PostgreSQL itself keeps every workspace's rows apart: the API's own queries already filter by `tenant_id`, and row-level
security (RLS) is the second wall behind them. Plan: [MULTI_BUSINESS_PLAN.md](../MULTI_BUSINESS_PLAN.md) §5. Register:
[TABLE_CLASSES.md](../database/TABLE_CLASSES.md).

## Model

- **Every tenant-owned table** (every table with `tenant_id`, 235 at V120, plus `background_job_runs` and
  `outbox_deliveries`, which reach theirs through the parent) has `ENABLE` and `FORCE ROW LEVEL SECURITY` and one
  permissive `FOR ALL` policy:

  ```sql
  CREATE POLICY tenant_isolation ON <t>
    USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
  ```

  `app_current_tenant()` is `NULLIF(btrim(current_setting('app.tenant_id', true)), '')`. Missing, empty, blank or
  unknown settings match no row: nothing is visible and every insert or update fails (`42501`, fail-closed).
  `FORCE` applies the policy to the owner (the migration role) too. The policy is a plain equality on `tenant_id`, so
  the existing `(tenant_id, …)` indexes serve it.
- **Platform-owned and global tables** (operators, plans, `tenants`, installation and pre-sign-in state) have no RLS.
- **Views** (`lot_genealogy_links`, `machine_downtime`, `tax_rate_periods`) get `security_invoker` on PostgreSQL 15+
  (production is 17). The embedded 14 used by tests and the demo has no such option: a view runs as its owner, which
  `FORCE` subjects to the same policies, so it shows the current workspace only.
- **Roles.** The API connects as the runtime role (`dexlanka_app`): not the owner, `NOSUPERUSER`, `NOBYPASSRLS`, DML
  only (MB-1b). Flyway runs as the owner (`dexlanka_owner`), also `NOBYPASSRLS`. The demo profile still runs as the
  embedded superuser, so RLS does not apply in the demo cluster; tests and Docker/hosted deployments use the split.

## Where the context comes from

`platform.TenantContext.current()` is the workspace of, in order: an explicit scope (`TenantContext.call/run`), else
the signed-in workspace user (`ErpUser`). Never request input. `platform.TenantContextDataSource` wraps the pool and,
before each statement, runs `SELECT set_config('app.tenant_id', ?, true)` when the transaction's value differs from the
context. The setting is transaction-local, so it ends at commit or rollback and a pooled connection never carries a
workspace into the next borrower. A statement outside a Spring transaction runs in a database transaction of its own
when a context exists; without one it sees nothing. Session-level `SET app.tenant_id` is never used
(`TenantContextUsageTest`).

Explicit scopes, all reviewed (`TenantContextUsageTest.EXPLICIT_SCOPES` is the list):

| Path | How it gets its workspace |
| --- | --- |
| Command services | `TenantContextConfig` advisor: a method in `lk.dexlanka.erp` with an `Actor` parameter runs in that actor's workspace. |
| Operator console | Methods with a `@WorkspaceId` parameter (`ClientAdmins`, `OperatorModules`, `WorkspaceSubscriptions`, branding, theme, provisioning); `OperatorQuery.workspace`. Operator-only endpoints, so an id from the operator is allowed. |
| Demo seeds | `@SeedsWorkspace(DemoPersonas.TENANT)` on the class; the CakeRBakers and trial seeds scope their own workspace. |
| Sign-in, activation links, security events | `WorkspaceLookup` (`workspace_of_account`, `workspace_of_activation_token`), then a scope. |
| Background jobs, outbox, POS pickup expiry, licensing | Find workspaces with a definer function, then one transaction per workspace in its scope. |

A bean's call to its own method skips the advisors: an entry point without an `Actor` must scope itself.

## Bypasses (the allow-list)

Nothing in Java opens a bypass. The runtime role has none. The only cross-workspace reads are ten `SECURITY DEFINER`
functions in V120, each `SET search_path = pg_catalog, public`, `EXECUTE` revoked from `PUBLIC` and granted to the
runtime role only, returning workspace ids or counts and never another workspace's rows:

| Function | Caller |
| --- | --- |
| `workspace_of_account(email)` | sign-in, lockout events, global e-mail uniqueness checks |
| `workspace_of_activation_token(hash)` | activation link check and use |
| `record_platform_security_event(…)` | security events with no workspace (unknown account) |
| `platform_job_workspaces(kinds, limit)`, `platform_job_depth()` | job worker, health |
| `platform_outbox_workspaces(consumer, limit)`, `platform_outbox_backlog()` | outbox relay, health |
| `platform_pickup_workspaces(limit)` | POS pickup expiry |
| `platform_licensed_workspaces()` | licence user-limit sync |
| `platform_workspace_overview(tenant, day, search)` | operator workspace list (plan, seats, last activity, admin match) |

Inside each, the owner sets `app.platform_access = on` for its own statements (and restores it), which opens owner-only
`platform_access` policies (`SELECT` on the tables they read; `INSERT` of a `NULL`-workspace `security_events` row).
These policies name the owner role, so the runtime role setting the flag gets nothing (`RowLevelSecurityTest`).
`TableClassificationTest` fails on any `platform_access` policy not on its list; `RowLevelSecurityTest` fails on any
definer function not on the list above.

## Adding a table

1. Give it `tenant_id text NOT NULL REFERENCES tenants(id)` and `UNIQUE(tenant_id, id)` (an index led by `tenant_id`).
2. In the same migration:

   ```sql
   ALTER TABLE <t> ENABLE ROW LEVEL SECURITY;
   ALTER TABLE <t> FORCE ROW LEVEL SECURITY;
   CREATE POLICY tenant_isolation ON <t>
     USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
   ```
3. Classify it `tenant-owned`, RLS `enforced`, in TABLE_CLASSES.md.

`npm run check:tables` (static, CI) fails when a tenant-owned table created after V120 lacks any of the three
statements or a tenant-owned row is not `enforced`; `TableClassificationTest` checks the migrated catalogue.
A child without `tenant_id` needs a policy through its parent (see `background_job_runs`). Never add a second
permissive policy or a definer function without a security review.

## New code paths

- A request by a signed-in user: nothing to do.
- A service method taking an `Actor`: nothing to do.
- A scheduler, worker or anything else that spans workspaces: find the workspaces through a reviewed definer function,
  then `TenantContext.run(workspace, …)` with one transaction per workspace, and add the file to
  `TenantContextUsageTest`.
- Before sign-in: `WorkspaceLookup`, then a scope.

## Testing

Tests connect as the runtime role. `IntegrationTestBase.db()` (fixtures and assertions) uses a test-only
`BYPASSRLS` fixture role outside a transaction, and the application connection inside one; `s.db()` is always the
application connection. A test calling a service directly with a workspace id and no `Actor` wraps the call in
`TenantContext.call(tenant, …)`; a single-workspace test class may use `@InWorkspace(tenant)` instead. `tenancy.RowLevelSecurityTest` covers the catalogue, the roles, isolation, no
context, malformed settings, a pool of one connection, the definer list, sign-in and the operator list;
`tenancy.TenantContextUsageTest` pins where scopes are opened.
