# Workspace context outside a request (MB-1e, V130)

Every path that runs without a signed-in workspace user, and how it gets its workspace. Row-level security (V120,
[RLS.md](RLS.md)) refuses a tenant-owned statement without a workspace (`42501 No workspace context`), so a path
missing from this list fails closed rather than leaking. The list is enforced: `tenancy.TenantContextUsageTest` fails
when a new `@Scheduled` method, job handler, outbox consumer, worker thread or startup hook appears without a reviewed
entry, or when background code opens a workspace other than through `TenantScope`.

## The one mechanism: `platform.TenantScope`

| Call | Use |
| --- | --- |
| `TenantScope.run/call(tenant, worker, work)` | One unit of background work for one workspace, as `Actor(null, tenant, null, worker, SYSTEM)` |
| `TenantScope.run/call(actor, work)` | The same for an actor (a job acting as its requester, in its company) |
| `TenantScope.forEachTenant(tenants, worker, work)` | One scope per workspace; a failure is logged and ends only that workspace's turn; returns the failed ones |

Inside a scope: `TenantContext.current()` is the workspace (so `TenantContextDataSource` sets `app.tenant_id` for each
transaction), `CompanyContext` is the actor's company (none means the whole workspace), and the log carries the
workspace and the worker (`LogContext`: `tenantId`, `userId`, `route`). Everything is restored in `finally`, also after
an exception. The scope **binds** the thread to its workspace: while it runs, opening another workspace by
`TenantScope`, `TenantContext.call/run/open` or an `Actor` method of another workspace is refused
(`AccessDeniedException`), so a job, message or loop turn of A cannot act for B even if its payload names B. Nesting
for the same workspace is allowed.

## Inventory

Counts on 25 Dec 2026 (main at V129 plus V130).

### Scheduled methods (7)

| Method | Interval | Workspaces | Context | On failure |
| --- | --- | --- | --- | --- |
| `outbox.OutboxRelay.poll` | 5 s | `platform_outbox_workspaces()` definer | `TenantScope.call` per workspace and consumer (`OUTBOX <key>`), one transaction | logged; that workspace's events wait for the next poll; others go on |
| `jobs.BackgroundJobRunner.poll` | 5 s | `platform_job_workspaces()` definer | claim: `TenantScope.call` (`Job worker`); run and failure bookkeeping: `TenantScope.run(job's tenant, "JOB <kind>")` | the job is retried with back-off or dead-lettered in its own workspace |
| `pos.PosPickupExpiryJob.expireDue` | 1 min | `platform_pickup_workspaces(limit)` definer | `TenantScope.forEachTenant` (`POS pickup expiry`) | **changed**: a workspace that fails is logged and skipped; before, it ended the run for all later workspaces |
| `licensing.LicensingJobs.tick` | 5 min | `tenants` (platform table) and `platform_licensed_workspaces()` | `LicenceService.tickAll/syncUserLimits` via `TenantScope.forEachTenant` (`Licence bookkeeping`) | **changed**: one workspace's failure no longer stops bookkeeping for the rest |
| `pos.CakeRBakersDayRollover.midnight` | 00:01 Asia/Colombo | the Choice Of Collection sample (`workspace_of_account`), demo tenants only | `TenantScope.call` (`Demo day rollover`) | logged |
| `pos.ShopServerDemoSeed.heartbeat` | 1 min, demo only | the Choice Of Collection sample | `TenantScope.run` (`Demo shop server heartbeat`) | logged |
| `edge.EdgeConfiguration.EdgeTicker.tick` | 10 s, shop-server mode only | none: `edge_*` tables of the installation (no workspace column) | none needed | logged; retried next tick |

### Job handlers and outbox consumers (11, on 2 entry points)

Every handler runs inside the job runner's `TenantScope.run(job.tenant_id, "JOB <kind>")`, so the job's workspace is
the only one it can open; every outbox consumer is also a handler, so each event is delivered in the event's workspace
(`OutboxDeliveryService.deliver`, `TenantScope.run(event's tenant, "OUTBOX <key>")`).

| Handler | Kind | Notes |
| --- | --- | --- |
| `admin.ImportJobHandler` | background import chunks | acts as the requester in the import's company (`ImportJobService.processChunk`) |
| `pos.ShopServerWatch` | V126 offline shop server watch | system actor of the job's workspace |
| `notifications.NotificationSendJob` | V124 message delivery | also checks `tenant == TenantContext.current()` |
| `notifications.NotificationDailyJob` | V124 owner summary and pickup reminders | the job's workspace only |
| `bakery.MarginWatchConsumer` | outbox `MARGIN_WATCH` | event's workspace |
| `notifications.NotificationOutboxConsumer` | outbox `NOTIFICATIONS` | event's workspace |
| `notifications.NotificationShopServerConsumer` | outbox shop server alerts | event's workspace |
| `waste.ExpiryWatch` | V128 `WASTE_EXPIRY_SCAN`, 07:00 Asia/Colombo | the job's workspace, all its companies (a system actor without a company) |
| `wholesale.StandingOrderJob` | V132 `WHOLESALE_STANDING_ORDERS`, 14:00 Asia/Colombo (tomorrow's orders) | the job's workspace, one company at a time (a system actor in each company with active standing orders) |
| `notifications.NotificationStockExpiryConsumer` | V128 outbox `STOCK_EXPIRING` to the owner | event's workspace |
| `notifications.NotificationCakePortalConsumer` | V131 outbox `CAKE_REQUEST_*` (consumer `NOTIFICATIONS_CAKE_PORTAL`): the owner's new-request message and the customer's received, accepted, change-proposed and declined messages with the status link | event's workspace; the request is read by the event's reference in it |

### Worker threads (3)

| Thread | Context |
| --- | --- |
| `licensing.OnlineValidator` executor (online licence check) | `TenantScope.run(tenant, "Licence online check")` per request; `runDue` uses `forEachTenant` |
| `operations.Readiness` probe | none needed: `SELECT 1` and the Flyway history only |
| `platform.DatabaseSessions` (V129 session store), Tomcat's background expiry | none needed: deletes expired `http_sessions` rows, a platform table |

### Startup hooks (9, plus 51 demo seeds)

| Hook | Context |
| --- | --- |
| `licensing.LicensingJobs` | through `LicenceService` (above) |
| `pos.CakeRBakersDayRollover` | demo only, as above |
| `platform.DemoAccounts` | reviewed explicit scope (sample sign-ins recorded at start) |
| `pos.CakeRBakersRename` | demo only: `TenantScope.call` (`Sample client rename`) on the sample client's workspace |
| `operations.Readiness`, `platform.HostedDemo`, `platform.OperatorBootstrap`, `platform.OperatorRecoveryRunner`, `platform.ReferenceIndexCheck` | none needed: platform tables or the catalogue only |

Demo seeds (`*Seed.java`) run only with `app.demo=true` and scope their own sample workspace (`@SeedsWorkspace` or a
reviewed explicit scope; `TenantContextUsageTest.EXPLICIT_SCOPES`).

### Requests without a workspace user (reviewed explicit scopes)

| Entry point | How it finds the workspace |
| --- | --- |
| Sign-in, activation links, security events | `WorkspaceLookup` (`workspace_of_account`, `workspace_of_activation_token`) |
| V129 persons: sign-in, workspace switch, invitations, password reset | `Persons` (each membership in its own workspace), `Invitations` (`workspace_of_invitation_token`), `PasswordRecovery` (the person's memberships); `persons`, `person_tokens`, `person_sessions` and `http_sessions` are platform tables. The switch moves only to an active membership of the signed-in person (404 otherwise) |
| Operator console | `@WorkspaceId` methods and `OperatorQuery`, operator sessions only |
| Public payment page (V127) | `workspace_of_payment_link` of the token's SHA-256 |
| PayHere notify (V127) | `workspace_of_payment_order`, asked only after the platform merchant signature matched |
| Cake order page and status page (V131) | `workspace_of_cake_portal` (an enabled page's slug, or the SHA-256 of its share-link token) and `workspace_of_cake_request` (the SHA-256 of a status token); one 404 for an unknown, retired or switched-off address. `PublicCakePortal` then works with an empty security context (a signed-in browser's session plays no part) inside `TenantContext.call` of that workspace. A PayHere deposit for a request is confirmed inside the notify's scope (above) |
| Shop server edge API (V126) | the credential names workspace and server; its secret hash is compared under that workspace's RLS (401 otherwise) |

### Other non-request work

| Path | Context |
| --- | --- |
| CSV exports, PDFs, import templates | signed-in requests: the user's workspace and company |
| Ask ERP report PDFs | in memory (`ReportStore`), returned only to the same workspace **and** user |
| Product photos (V119) | in the database under RLS (`item_images`) |
| State caches | `ReconciliationStateSections`: **changed** to one entry per workspace and company (was per workspace; safe before only because every session carries a company) |
| Backups and restore | the separate server tool (`backup.DatabaseTools`, backup role), not the API runtime |

## Tests

- `tenancy.TenantContextUsageTest`: the reviewed lists above (scheduled methods, handlers, consumers, threads, startup
  hooks; every route ends in a reviewed scope) and that background code opens workspaces through `TenantScope` only.
- `tenancy.AsyncTenantIsolationTest`: an outbox message of B is delivered in B's context only (interleaved with A's)
  and cannot reach A by SQL, actor or scope; a job of A whose payload names B cannot see or change B; a per-workspace
  loop gives each workspace a clean scope and a failure ends only its own turn; scopes are restored after exceptions.
- The cross-tenant HTTP suite (`CrossTenantHttpTest`, `CrossTenantBoundaryTest`), see [RLS.md](RLS.md#testing).
