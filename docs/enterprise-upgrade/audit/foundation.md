# Phase 0 audit — foundation (architecture, database integrity, UX, testing, deployment, integration map)

Domain key `foundation`. Phases P23 (ARC, DB), P24 (UX), P25 (TST, DEP), P26 (MAP). Requirement rows:
`foundation.csv` (140 rows). File coverage register for all domains: `coverage.csv` (199 rows).
Audited on branch `phase0-enterprise-audit` at `ce51523` (main at V67). Documentation only: no code, migration or
data was changed.

## Baseline test results (run for this audit)

All commands ran from the worktree on macOS (Java 21, Node from PATH). The worktree has no `node_modules` of its own.
Node resolves dependencies from the parent checkout's `node_modules`, because the worktree lives under the main repo
(`require.resolve('typescript')` resolves to `ERP/node_modules/typescript`). The commit is the same (`ce51523`), so
these results apply to this commit. Nothing was installed.

| Command | Duration | Result |
|---|---|---|
| `npm run typecheck` | 16 s wall | exit 0, no errors |
| `npm run test -w apps/erp-web` (vitest) | 3.6 s (4 s wall) | 34 files, **183 passed**, 0 failed |
| `npm run test:installer` (python unittest) | 0.66 s | **22 run, 21 passed, 1 skipped**, 0 failed |
| `npm run test:api` (Maven, embedded PostgreSQL) | 9 min 08 s (563 s wall) | BUILD SUCCESS. **638 tests, 0 failures, 0 errors, 1 skipped** |

The API counts are summed from the 142 `services/erp-api/target/surefire-reports/TEST-*.xml` files in this worktree
and agree with the Maven summary. The one skip is `WindowsScriptsTest.everyScriptParsesInWindowsPowerShell`, which
needs Windows PowerShell. The log is at `/private/tmp/claude-501/s/040160120203/scratchpad/foundation-api.log`.
These counts match docs/VERIFICATION.md:483-485 (637 passed + 1 skipped, 183 web tests).

Not run: `npm run build`, `format:check` and `spotless:check`. The brief did not ask for them, and Spotless must not
write files.

## Scope & coverage

**Inspected**
- **Migrations.** All 33 Flyway migrations (V1–V48, 5,953 lines) were parsed with a read-only script
  (`/private/tmp/claude-501/s/040160120203/scratchpad/foundation_dbscan.py`, output `foundation-db.json`).
  The script lists, for each table: PK, FKs, unique constraints, index coverage of FK columns, money and quantity
  types, guard triggers, idempotency columns and version columns. V1 was also read in full. Other tables were
  spot-checked.
- **Backend architecture.** `platform/Store.java` (command envelope), `platform/ApiErrors.java`,
  `platform/AuthController.java` (health), `application.yml`, the package import graph of all 29 packages,
  `@Transactional` coverage of every `Store.once` caller, scheduled jobs, the outbox, caching, document numbering,
  `/api/state` contributors and their row limits, and demo-seed gating.
- **Operations.** `docs/deployment/OPERATIONS.md` (backups, restore, drill, upgrade/rollback, Docker, health),
  `docs/architecture/ARCHITECTURE.md` (ADR-001..012), `docs/ROADMAP.md` (release blockers, perf plan),
  `.github/workflows/verify.yml`, `compose.yaml`, `infrastructure/docker/*`, a listing of `deploy/windows/*`, and
  the installer tests.
- **Frontend.** The shell (`app/`, `components/`, `lib/`, `styles.css`), the `Table` component, cursor paging,
  toasts, the error boundary, breadcrumbs, theme tokens, the V67 adaptive layout, and the CSV/print exports.
  Pattern counts were taken across all 35 feature directories.
- **Tests.** Every test class name (154 backend files, 34 vitest files), classified by kind (concurrency, tenant
  isolation, migration, reconciliation, scenario).

**Not inspected**
- Domain business logic beyond the integration points listed in P26. Those belong to the other five auditors.
- The PowerShell script bodies, beyond the documentation.
- The Inno Setup script.
- Every page's JSX.
- The `.openapi` folder (owned by the platform/integration auditors).

The static FK-index analysis is approximate: it compares FK column sets against leading index prefixes and ignores
partial-index predicates. No browser session was run, because starting the app is not allowed.

## How it actually works (foundation flows)

1. **Write command.**
   1. The browser sends a POST with a CSRF token and an `Idempotency-Key`.
   2. The controller resolves an `Actor` from the session; the tenant comes from the principal, never from JSON
      (ADR-003).
   3. Interceptors run in order: session guard, warehouse scope, entitlements, licence read-only
      (docs/architecture/ARCHITECTURE.md:115-120).
   4. A `@Transactional` service method calls `Store.once` (`platform/Store.java:128-157`). That validates the key,
      locks the tenant row with `SELECT … FOR UPDATE` (`Store.java:117-120`), and replays or rejects a reused key.
   5. Business rows are written with plain JDBC.
   6. Stock changes go only through `Store.ledger` (`Store.java:405`), which inserts into `stock_ledger`. The
      trigger `apply_stock_entry` (V1:42-53) validates item, unit and warehouse and updates `stock_balances`.
   7. Journals go through `Store.journal` (`Store.java:269-345`), with a deferred balance trigger (V1:55-61) and
      period checks.
   8. `Store.audit` writes `audit_events` and a `LOCAL_ONLY` `outbox_events` row (`Store.java:215-232`).
   9. The idempotency result is stored, and everything commits or rolls back together.
   10. Posted history is protected by immutability triggers (V1:36-40, plus about 45 `protect_*` functions in
       later migrations).
2. **Reads.**
   - `GET /api/state` builds a snapshot from 27 `StateContributor` sections in one REPEATABLE READ read-only
     transaction (`reporting/StateQuery.java:23`). Master lists in it are capped at 250 rows.
   - High-volume lists use keyset-paged endpoints (`features/lists/cursorPage.tsx`).
   - The frontend `Table` sorts and pages client-side over whatever rows it was given.
3. **Errors.**
   - Validation errors become 400.
   - `DataIntegrityViolationException` becomes a generic 409.
   - Trigger messages become 409 with the trigger's text.
   - Anything else becomes a 500 ProblemDetail with no server log (`platform/ApiErrors.java:44-69`).
4. **Operations.**
   - Windows is the primary deployment: PowerShell scripts, a hardened PostgreSQL 17, encrypted DLBK1 backups with
     a verified manifest, retention, a scripted restore drill with consistency checks, and upgrade/rollback using a
     database template copy.
   - `/api/health` runs `SELECT 1`; `scripts/health.mjs` watches it.
   - Docker Compose with Caddy is a candidate path that has never been executed.

## Findings

| # | Severity | Finding | Evidence | Proposed fix |
|---|---|---|---|---|
| F1 | **High** (P0 for production) | Unexpected server errors are not logged. `ApiErrors.database` turns any `DataAccessException`/`TransactionSystemException` without a trigger message into a 500 with no log statement. There is no correlation id (no MDC or X-Request-Id anywhere) and no logging configuration. Production failures would leave no trace. | `services/erp-api/src/main/java/lk/dexlanka/erp/platform/ApiErrors.java:58-69`; grep for Logger/MDC in `platform/` returns nothing | Log every 5xx at ERROR with a stack trace and a generated correlation id. Return the id in the ProblemDetail and the response header. Use structured JSON logs. |
| F2 | High | `/api/state` silently truncates master data at 250 rows: partners, items, BOMs, lots, sales orders, POs, MOs, inspections. The response has no truncated flag. About 21 frontend call sites build pickers and tables from `state.partners`, so customer or supplier no. 251 cannot be picked, and client-side sorting gives wrong results. | `catalog/CatalogStateSections.java:49,75,89,99`; `reporting/InventoryStateSections.java:34`; `sales/SalesStateSections.java:49,66`; `manufacturing/ManufacturingStateSections.java:35`; `procurement/ProcurementStateSections.java:48`; `quality/QualityStateSections.java:36`; `apps/erp-web/src/components/Table.tsx:80-94` | Server-side search/picker endpoints; a `truncated` flag; move high-volume tables to `useCursorPage`. |
| F3 | High | Document numbers are `PREFIX-YEAR-<6 random hex>`. They are not sequential, not gap-free and not configurable per series. INV, SO, MO, CN, RCT, RFD, RT, DR, SCH and WO have no collision retry, so a collision becomes a generic 409. Sequential fiscal invoice numbering is typically a statutory expectation. The finance auditor should confirm the Sri Lankan rule. | `platform/Store.java:207-211`; `receivables/InvoiceService.java:106`; `sales/SalesService.java:72`; `manufacturing/ManufacturingService.java:89`; retry exists only in e.g. `procurement/PurchaseRules.java:121-128` | A per-tenant (later per-company) numbering-series table allocated under lock; gap-free for fiscal documents; existing numbers kept. |
| F4 | High | Every write command in a tenant serializes on the tenants row lock. This is correct, and ADR-002 says it is deliberate. But it caps throughput, and there is no `lock_timeout` or `statement_timeout`, no load test, and only one multi-threaded test in 638. | `platform/Store.java:117-120`; `docs/architecture/ARCHITECTURE.md:15-19`; `docs/ROADMAP.md:88-92`; `ManufacturingIntegrationTest.java:180` | Benchmark first. Then use ordered per-aggregate locks, set lock timeouts mapped to 503 + Retry-After, and add race tests for payments, period close and transfers. |
| F5 | Medium | No PITR: only daily logical dumps, so RPO is up to about 24 h. No HA or standby. The Docker backup path was never drilled and has no scheduler. | `docs/deployment/OPERATIONS.md:344, 439-459`; no `archive_mode`/WAL hits in the repo | WAL archiving (pgBackRest/wal-g) with a PITR drill; documented HA tier. |
| F6 | Medium | CI does not run the vitest suite, web `format:check`, the installer tests or any security scanning (dependencies, secrets, SAST). There is no CD or release workflow. | `.github/workflows/verify.yml:18-23` | Add the missing gates, CodeQL/dependency-check/gitleaks, and a tag-driven release workflow. |
| F7 | Medium | The outbox is written on every audit event but never dispatched: no worker, no consumers, no inbox dedup. Spring has only one `@Scheduled` job (licensing). Retention, notifications and scheduled reports have no job runner. | `platform/Store.java:225-231`; `licensing/LicensingJobs.java:20,50`; `docs/architecture/ARCHITECTURE.md:31` | A DB-backed job runner with retries and history; an outbox relay when the first real consumer arrives. |
| F8 | Medium | About 80 FK columns that reference `users(id)` (`created_by`, `approved_by`, `assignee_id`, `owner_id`, `technician_id`) are single-column. The DB therefore does not stop a cross-tenant user id; only application checks do. `workspace_subscriptions.plan_id` is platform-level and fine. | e.g. `db/migration/V1__manufacturing_core.sql:11`; app checks `maintenance/MaintenanceRules.java:165`, `quality/QualityRules.java:97` | Composite FKs `(tenant_id,col)` to `users(tenant_id,id)`, added `NOT VALID` and then validated. |
| F9 | Medium | 170 business FK column sets (and 156 audit-user FKs) have no leading index. Examples: `customer_invoices(tenant_id,entry_id)`, `manufacturing_orders(tenant_id,sales_order_id)`, `reservations(tenant_id,item_id)`, subledger `entry_id`/`reversal_entry_id`, and `mfa_recovery_codes` tenant. | static scan, `foundation-db.json`; `V1:12,17`; `V26:15,235` | An additive index migration for business FKs used in joins and drill-downs. |
| F10 | Medium | Posted operational history tables (`deliveries`, `receipts`, `production_actuals`, `reservations`, `inspections`) have no DB guard. They have mutable counter columns (`returned`, `invoiced`), but their identity and quantity columns can be updated and rows deleted. `stock_ledger` and the journals are properly immutable. | scan: 50 unguarded tables; `sales/ReturnsService.java:112`; `procurement/SupplierInvoiceService.java:297` | Column-level guard triggers that allow only the counter columns to change; forbid DELETE. |
| F11 | Medium | Edits are last-write-wins. Only 3 tables have version columns, and only stock count entries check an expected version. | `inventory/CountService.java:170`; scan | A version column plus If-Match on editable documents and master data. |
| F12 | Medium | Health monitoring is minimal: no Actuator or metrics, no Docker `HEALTHCHECK`, and no split between liveness and readiness. Login, MFA and password attempt limits are in-process maps, so they are not shared across instances; sessions are in memory. | `platform/AuthController.java:78-83`; `infrastructure/docker/Dockerfile.api:1-14`; `platform/LoginRateLimit.java:18` | Actuator + Micrometer on a management port; JDBC-backed sessions and limits before scaling out. |
| F13 | Low | Stale ADRs. ARCHITECTURE.md:27 lists MFA as a missing blocker, but V17 delivered it. Line 38 says multi-level BOMs are unsupported, but V7 delivered them. Line 136 says no AI service receives customer data, but V63 added the OpenRouter assistant and `compose.yaml` passes `OPENROUTER_API_KEY` with the assistant enabled by default. | `docs/architecture/ARCHITECTURE.md:27,38,136`; `compose.yaml` api env | Refresh the ADRs. The platform auditor should confirm the assistant's data flow. |
| F14 | Low | Toast styling is chosen by the regex `/success\|downloaded/` on the English message text. Localized success messages (V32 Sinhala/Tamil) show the warning icon. | `apps/erp-web/src/app/WorkspaceShell.tsx:534-538` | A toast API with an explicit kind. |
| F15 | Low | `styles.css` is hand-minified, with lines up to 33k characters, which makes it hard to review. Breadcrumbs are a fixed two levels. There is no shared confirmation dialog. Exports are CSV-only, client-side, and limited to finance/tax/admin/traceability lists. There is no Excel. | `apps/erp-web/src/styles.css:3`; `WorkspaceShell.tsx:281-287`; 17 CSV export files | Un-minify; route breadcrumbs; ConfirmDialog; server-side CSV/XLSX export. |
| F16 | Low | Idempotency keys, outbox rows and audit events have no retention policy (ADR-002 defers it). | `docs/architecture/ARCHITECTURE.md:19` | Configurable retention with archive-before-purge; ledgers excluded. |
| F17 | Low | Module boundaries are a convention only. There are cycles (procurement → payables `PayablesPostings`; payables/tax via demo seeds). Any package can write any table through `Store.db()`; for example, quality updates `lots`. | import graph; `procurement/SupplierInvoiceService.java:21`; `quality/NcrService.java:136` | ArchUnit rules and a table-ownership map. |
| F18 | Low | Demo seeds are beans in every profile, gated by an `app.demo` flag (only `ProvisioningDemoSeed` uses `@ConditionalOnProperty`). The base seed approves BOMs with a raw UPDATE. It is harmless while the flag is false. | `demo/DemoSeed.java:96-97,209` | `@Profile("demo")` on all seeds. |

**Positive findings worth keeping**
- 0 float columns; all money and quantity columns are NUMERIC (`numeric(20,6)`; rates `numeric(9,4)`/`(9,6)`).
- Every table has a PK.
- `tenant_id NOT NULL` on all 138 tenant tables, with composite tenant FKs throughout. The 7 tables without
  `tenant_id` are platform tables by design.
- 120 triggers, of which 95 tables have update/delete guards.
- Mandatory idempotency on every write command.
- An excellent encrypted backup / restore-drill / upgrade-rollback toolchain on Windows, with a recorded drill.
- 638 green API tests on real PostgreSQL.

## Gaps vs the master prompt (most valuable first)

1. **Observability (ARC).** Error logging with correlation ids (F1), metrics, and production monitoring dashboards.
   This is a release blocker.
2. **Scale and correctness of reads (ARC/UX).** The 250-row truncation (F2), client-side sort and paging,
   `/api/state` size, and no load tests or query plans.
3. **Fiscal document numbering (ARC).** Configurable sequential series (F3).
4. **Concurrency (ARC/DB/TST).** The tenant-wide lock, no lock timeouts, last-write-wins edits, and a single race
   test (F4, F11).
5. **Recovery (ARC/DEP).** No PITR or HA; the Docker path is untested; no CI restore job; no agreed RPO/RTO with a
   customer (F5).
6. **Testing (TST).**
   - No browser E2E suite.
   - Scenarios A and B are tested in pieces, not as one chain.
   - Scenarios F (multi-company) and H (payroll) cannot exist yet.
   - No performance, fault-injection or security scanning.
7. **Delivery (DEP).**
   - CI is missing gates (F6).
   - No CD, staging, changelog, SLA, incident runbook, knowledge base or support process.
   - No end-user manual per role.
8. **Background processing and events (ARC/MAP).** No job runner, and the outbox is never delivered (F7).
9. **DB hardening.** Composite user FKs (F8), FK indexes (F9), guards on history tables (F10), retention (F16).
10. **Integration map gaps.** CRM, HRM/payroll/labour cost, PLM/ECO, logistics shipments, asset hierarchy and
    maintenance labour GL posting are missing or partial. 22 of 34 P26 edges are present and tested (see MAP rows).
11. **UX polish.**
    - Breadcrumbs, a shared confirm dialog, sticky table headers and an explicit toast kind.
    - Server-side exports (XLSX/PDF) for all lists.
    - Automated accessibility (axe) and viewport tests.
    - Global record search.

## Proposed subphases (foundation)

| # | Subphase | Objective | Depends on | Size | Migration | Acceptance criteria |
|---|---|---|---|---|---|---|
| F-0a | Observability baseline | Correlation ids, 5xx logging, structured logs, Actuator/metrics, Docker HEALTHCHECK | — | S–M | N | (1) A forced 500 logs one ERROR line with the same id returned to the client. (2) A metrics endpoint exposes latency, DB pool and JVM. (3) Health is split into liveness and readiness. (4) A test asserts the log line. |
| F-0b | CI hardening | CI equals the erp-gates set plus security scanning | — | S | N | (1) vitest, web format:check and installer tests run in CI. (2) CodeQL, dependency-check and gitleaks run. (3) Surefire reports are uploaded. (4) A failing gate blocks merge. |
| F-1 | Bounded reads and pickers | Remove silent truncation; server search; paged high-volume lists | F-0a | L | N | (1) A truncated flag, or no list over its cap. (2) Partner no. 300 is selectable everywhere. (3) Sorting is correct on 1,000 rows. (4) PagedListsTest is extended. |
| F-2 | Numbering series | Configurable per-tenant sequential series; gap-free for fiscal documents | — (coordinate with finance P4) | M | Y | (1) Admin-configurable prefix and pattern. (2) No gaps under 50 concurrent invoice creations. (3) Existing numbers are untouched. (4) Audited series changes. |
| F-3 | DB integrity hardening | Composite user FKs, business FK indexes, history guards, version columns | — | M | Y (additive, NOT VALID then VALIDATE) | (1) Scanner shows 0 single-column tenant-crossing FKs. (2) 0 uncovered business FKs. (3) An UPDATE of `deliveries.quantity` raises. (4) A stale edit returns 409. (5) Migration validated on a restored demo DB. |
| F-4 | Job runner and outbox relay | Durable jobs with retries and history; retention jobs; outbox relay skeleton | F-0a | L | Y | (1) Jobs survive a restart. (2) One run per job across 2 instances. (3) The job history UI shows failures. (4) Retention purges idempotency keys past the policy. |
| F-5 | Concurrency and load | Benchmark the ROADMAP plan; lock timeouts; replace the tenant lock if needed | F-0a, F-3 | XL | maybe | (1) k6/Gatling report at 20/50/100 sessions. (2) No deadlocks at 50 posting workers. (3) Reconciliation is clean afterwards. (4) Race tests for payment, period close and transfer. |
| F-6 | Recovery tier 2 | PITR (WAL archiving), Docker backup scheduling and drill, CI restore job, DR plan | F-0b | L | N | (1) PITR to a timestamp proven by a drill. (2) Docker restore drill recorded. (3) A CI job restores and checks consistency. (4) DR plan signed off. |
| F-7 | E2E and scenario suite | Playwright scenarios A–E, G and I; chained backend scenario tests; axe and viewport checks | F-0b | L | N | (1) Scenarios A–E pass in CI. (2) axe shows 0 serious issues. (3) 390/768/1280 px viewport runs. (4) Keyboard-only SO → dispatch. |
| F-8 | Delivery and operations docs | CD on tag, staging, changelog, incident runbook, support and diagnostic export, role manuals; refresh stale ADRs | F-0a | M | N | (1) A tag builds signed artifacts. (2) Staging refreshed from an anonymised restore. (3) The incident runbook was exercised. (4) No ADR contradicts FEATURES.md. |
| F-9 | UX consistency | Shared ConfirmDialog, action bar, breadcrumbs, explicit toast kinds, sticky headers, server-side XLSX/CSV export, un-minified CSS | F-1 | M | N | (1) Every cancel/reverse is confirmed. (2) 3-level breadcrumbs. (3) A localized success toast renders as success. (4) Every list exports all filtered rows. |

## External blockers

- **Customer RPO/RTO and DR site.** Agreement with each customer and a drill on their hardware and data.
- **Windows.**
  - A clean, elevated Windows Server/11 machine to validate SYSTEM task registration and service install.
  - A code-signing certificate for the installer.
- **Docker.** A staging Linux host with DNS/TLS for the Docker path (Docker was unavailable where the docs were
  written).
- **Benchmark hardware.** As specified in docs/ROADMAP.md:90 for load tests.
- **Security.** Penetration test vendor; an external WCAG 2.2 AA accessibility auditor.
- **Statutory review.** An accounting or legal opinion on sequential invoice numbering and retention periods
  (Sri Lanka).
- **Payroll.** Payroll and HRM statutory validation (EPF/ETF/APIT) before scenario H can exist.
