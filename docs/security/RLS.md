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

  `app_current_tenant()` is the trimmed `app.tenant_id`. **Fail closed, loudly:** when the setting is missing, empty
  or blank, any statement on a tenant-owned table fails with SQLSTATE `42501` "No workspace context", so a forgotten
  context can never read as "no rows" (a lockout counter at zero, no credit exposure, no approval policy, no seats in
  use). An unknown or malformed id matches no row.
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
when a context exists; without one, a statement on a tenant-owned table fails. Session-level `SET app.tenant_id` is never used
(`TenantContextUsageTest`).

Explicit scopes, all reviewed (`TenantContextUsageTest.EXPLICIT_SCOPES` is the list):

| Path | How it gets its workspace |
| --- | --- |
| Command services | `TenantContextConfig` advisor: a method in `lk.dexlanka.erp` with an `Actor` parameter runs in that actor's workspace. |
| Operator console | Methods with a `@WorkspaceId` parameter (`ClientAdmins`, `OperatorModules`, `WorkspaceSubscriptions`, branding, theme, provisioning); `OperatorQuery.workspace`. Operator-only endpoints, so an id from the operator is allowed. |
| Demo seeds | `@SeedsWorkspace(DemoPersonas.TENANT)` on the class; the Choice Of Collection seeds (`pos.CakeRBakersImageSeed`, `notifications.NotificationDemoSeed`, `platform.InvitationDemoSeed`) and trial seeds scope their own workspace, and so does the Choice Of Collection demo day rollover (`CakeRBakersDayRollover`, demo start and 00:01 Asia/Colombo; the workspace from `workspace_of_account`, demo tenants only). |
| Sign-in, activation links, security events | `WorkspaceLookup` (`workspace_of_account`, `workspace_of_activation_token`), then a scope. V129: `Persons` lists a person's memberships (`person_memberships`) and reads each in its own scope; `Invitations` finds a link's workspace (`workspace_of_invitation_token`); `PasswordRecovery` scopes each membership. The person tables (`persons`, `person_sessions`, `person_tokens`, `person_recovery_codes`, `http_sessions`) are platform-owned and hold no workspace rows (`docs/security/SIGN_IN.md`). |
| Cake order page and status page (V131) | `PublicCakePortal` (`workspace_of_cake_portal`, `workspace_of_cake_request`), then `TenantContext.call` with an empty security context, so a signed-in browser's session plays no part; no session is created. |
| Public payment page and PayHere notify URL (V127) | `PublicPayments` (`workspace_of_payment_link` of the token's SHA-256) and `PaymentNotifications` (`workspace_of_payment_order`, asked only after the notification's `md5sig` matched), then a scope; no session. See [PAYMENTS.md](PAYMENTS.md). |
| Background jobs, outbox, POS pickup expiry, licensing | Find workspaces with a definer function, then one transaction per workspace in a `TenantScope` (MB-1e, V130), which binds the thread to that workspace. Inventory: [ASYNC_TENANCY.md](ASYNC_TENANCY.md). |

A bean's call to its own method skips the advisors: an entry point without an `Actor` must scope itself.

Guards on the advisors: during a workspace user's request, a method called with an `Actor` of another workspace is
refused (`AccessDeniedException`); a `@WorkspaceId` method is refused in any request that is not a platform operator's
(server-side work without a request, such as seeds, may call it). The operator commands write the platform audit.

## Bypasses (the allow-list)

Nothing in Java opens a bypass. The runtime role has none. The only cross-workspace reads are sixteen `SECURITY
DEFINER` functions (ten in V120, two in V127, two in V129, two in V131), each `SET search_path = pg_catalog, public`, `EXECUTE`
revoked from `PUBLIC` and granted to the runtime role only, returning workspace ids or counts and never another
workspace's rows:

| Function | Caller |
| --- | --- |
| `workspace_of_account(email)` | sign-in, lockout events, global e-mail uniqueness checks (V129: through `persons`, the person's last workspace first) |
| `person_memberships(person)` | V129: a person's memberships (workspace id, user id, active), never their rows; each is then read in its own workspace (`Persons`) |
| `workspace_of_invitation_token(hash)` | V129: invitation link check and acceptance |
| `workspace_of_activation_token(hash)` | activation link check and use |
| `record_platform_security_event(…)` | security events with no workspace (unknown account) |
| `platform_job_workspaces(kinds, limit)`, `platform_job_depth()` | job worker, health |
| `platform_outbox_workspaces(consumer, limit)`, `platform_outbox_backlog()` | outbox relay, health |
| `platform_pickup_workspaces(limit)` | POS pickup expiry |
| `platform_licensed_workspaces()` | licence user-limit sync |
| `workspace_of_payment_link(hash)` (V127) | public payment page: the workspace of a payment link token's SHA-256 (PayHere intents only) |
| `workspace_of_payment_order(order_id)` (V127) | PayHere notify URL, after the signature check: the workspace of a PayHere order id (the intent id) |
| `workspace_of_cake_portal(slug, share_hash)` (V131) | the shop's cake order page: the workspace of an enabled page's slug or share-link token SHA-256 |
| `workspace_of_cake_request(token_hash)` (V131) | the customer's cake status page: the workspace of a status token's SHA-256 |
| `platform_workspace_overview(tenant, day, search)` | operator workspace list (plan, seats, last activity, whether an administrator's whole e-mail address equals the search; a part of an address matches nothing) |

Inside each, the owner sets `app.platform_access = on` for its own statements (and restores it). There
`app_current_tenant()` is NULL instead of an error, and owner-only `platform_access` policies open (`SELECT` on the tables they read; `INSERT` of a `NULL`-workspace `security_events` row).
V127 adds one such policy, `SELECT` on `payment_intents`, for its two functions; V131 two, `SELECT` on
`cake_portal_settings` and `cake_portal_requests`, for its two.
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

A migration runs as the owner, which `FORCE` subjects to the policies with no context: a migration that reads or
updates existing workspace rows (a backfill) fails until it lifts `FORCE` for its own statements
(`ALTER TABLE t NO FORCE ROW LEVEL SECURITY; … ALTER TABLE t FORCE ROW LEVEL SECURITY;` in the same migration).

## New code paths

- A request by a signed-in user: nothing to do.
- A service method taking an `Actor`: nothing to do.
- A scheduler, worker or anything else that spans workspaces: find the workspaces through a reviewed definer function,
  then `TenantScope.forEachTenant(workspaces, worker, …)` (or `TenantScope.run` for one) with one transaction per
  workspace, and add the file to `TenantContextUsageTest` (`BACKGROUND_SCOPES` and its `SCHEDULED`, `JOB_HANDLERS`,
  `THREADS` or `STARTUP` list). A job handler or outbox consumer needs nothing: the runner scopes it.
- Before sign-in: `WorkspaceLookup`, then a scope.

## Testing

Tests connect as the runtime role. `IntegrationTestBase.db()` (fixtures and assertions) uses a test-only
`BYPASSRLS` fixture role outside a transaction, and the application connection inside one; `s.db()` is always the
application connection. A test calling a service directly with a workspace id and no `Actor` wraps the call in
`TenantContext.call(tenant, …)`; a single-workspace test class may use `@InWorkspace(tenant)` instead. `tenancy.RowLevelSecurityTest` covers the catalogue, the roles, isolation, no
context, malformed settings, a pool of one connection, the definer list, sign-in and the operator list;
`tenancy.FailClosedTest` every tenant-owned table and view without a context, the security checks, and the advisor
guards; `tenancy.TenantContextUsageTest` pins where scopes are opened.

MB-1g (V130), the cross-tenant suite, against the Choice Of Collection sample with every demo seed (B) and a fresh workspace on
every module with an administrator (A), one fixture for the family (`CrossTenantTestBase`):

- `CrossTenantHttpTest`: every mapping Spring registers under `/api` and `/edge-api` (848 on 25 Dec 2026; a superset of
  `.openapi/openapi.json`, which supplies the request schemas). B's own reads first calibrate each templated read on
  an object B can open; then A reads every list (with every `...Id` filter set to B's ids), every templated read with
  B's object, and sends every POST with B's ids in the path and in every `...Id` field of a body generated from the
  OpenAPI schema. No answer may carry an id of B's, no request may answer 5xx, a read or write of B's proven object
  must be refused, B's rows (count and hash per table) must not change, and no row in the database may reference a row
  of another workspace through a foreign key.
- `CrossTenantBoundaryTest`: the runtime role is `dexlanka_app`, not superuser, not `BYPASSRLS`, owns no table; A's
  shop server credential reaches none of B's registers, blocks or sales, and credentials naming B's workspace or server
  are unknown (401); B's photos (with `If-None-Match`, no 304 oracle), exports and documents carry nothing of B to A
  (ids, its name, its users' e-mail addresses, its SKUs).
- `AsyncTenantIsolationTest`: outbox, jobs and per-workspace loops ([ASYNC_TENANCY.md](ASYNC_TENANCY.md)).
- Elsewhere: report PDFs (`AssistantReportTest`), the public payment page (`PosPaymentsTest`), companies inside one
  workspace (`CompanyIsolationTest`, `CompanyLeakSweepTest`), the edge credential (`ShopServerTest`).
