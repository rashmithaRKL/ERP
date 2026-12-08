# 02 — Current architecture (as built at V67)

**Summary.** DexLanka Manufacturing Pro is one React workspace and one Java 21 / Spring Boot modular monolith on
PostgreSQL. Every write goes through one command envelope (`Store.once`): a tenant row lock, a mandatory
idempotency key, plain JDBC writes, the stock ledger, balanced journals and an audit row, all in one transaction.
The database enforces much of the integrity: non-negative balances, balanced journals, immutable history and
tenant-composite foreign keys. Reads come mostly from one `/api/state` snapshot, with keyset-paged endpoints for
high-volume lists. The design is sound for one company per tenant. Its weak points are reads that are not role-gated,
a 250-row cap on the snapshot, no server error logging, an outbox that nothing consumes, and a tenant-wide write
lock that has never been load-tested. Sources: `audit/foundation.md`, `audit/platform.md`, `audit/supply.md`,
`audit/finance.md`, `docs/architecture/ARCHITECTURE.md`.

## Stack

| Part | Technology | Notes |
|---|---|---|
| Web app | React 19, TypeScript 5.9, Vite 7, React Router 7, Vitest | `apps/erp-web`: 25 pages, 35 feature folders, a shared shell, `Table`, cursor paging, toasts, error boundary, light/dark theme, V67 adaptive phone/tablet layout |
| API | Java 21, Spring Boot 3.5.7 (web, JDBC, security, validation) | `services/erp-api`, 29 packages under `lk.dexlanka.erp`. No ORM. |
| Database | PostgreSQL, Flyway (`outOfOrder=false`) | 33 migration files V1–V48; 138 tenant tables and 7 platform tables (`audit/foundation.md` positives) |
| Tests | JUnit with embedded PostgreSQL; Vitest; Python unittest for the installer | 638 API, 183 web, 22 installer tests (`01-codebase-audit.md`) |

## Packages

Domain packages each have a controller, command records and a transactional service (`ARCHITECTURE.md:7`).

| Group | Packages |
|---|---|
| Platform | `platform` (identity, `Actor`, `ApiErrors`, `Store`), `admin`, `sites`, `operator`, `licensing`, `web`, `backup`, `demo` |
| Master data and supply | `catalog` (items, partners, BOMs), `inventory`, `procurement`, `sales` |
| Manufacturing | `manufacturing`, `routing`, `scheduling`, `performance`, `quality`, `traceability`, `maintenance`, `telemetry`, `forecasting` |
| Finance | `accounting`, `receivables`, `payables`, `tax`, `dunning` |
| Reporting and AI | `reporting` (`/api/state`, MRP), `analytics`, `assistant` |

Module boundaries are a convention only. There are package cycles (procurement → payables through
`PayablesPostings`), and any package can write any table through `Store.db()`; for example `quality` updates `lots`
(`audit/foundation.md` F17; ARC-001, MAP-032).

## Layering

```
Browser (React)
  │  POST + CSRF token + Idempotency-Key        GET /api/state, GET paged lists
  ▼
Filters: LoginRateLimit (login only) → SessionGuard → Spring CSRF
Interceptors: QueuedWriteOwner (-3) → WarehouseAccessEnforcement (-2) → EntitlementInterceptor (-1) → licence read-only
  ▼
Controller → Actor from the session (tenant never from JSON)
  ▼
@Transactional service → a.allow("ROLE", …) → Store.once(...)
  ▼
Plain JDBC via Store: business rows, Store.ledger (stock), Store.journal (GL), Store.audit (audit + outbox)
  ▼
PostgreSQL: CHECKs, composite tenant FKs, stock trigger, deferred balance trigger, immutability triggers
```

Sources: `audit/platform.md` "How it actually works" 2–4; `audit/foundation.md` flow 1; `ARCHITECTURE.md:115-120`.

- Controllers call services directly. There is no repository layer. Raw SQL lives in services and query classes
  (ARC-002).
- Authorization for writes is inside the services, through about 350 string `allow()` calls. ADMIN passes every
  check (`platform/Actor.java:17-20`; `audit/platform.md` F12).
- Reads go through `*Query` classes. Many of them have no `allow()` call at all (`audit/platform.md` F1).

## The write-command pattern

Every write command follows the same envelope (`audit/foundation.md` flow 1; `platform/Store.java:117-232`):

1. The browser sends a POST with a CSRF token and an `Idempotency-Key` (8–120 safe characters, `ARCHITECTURE.md:19`).
2. The controller resolves the `Actor` (id, tenant, email, name, role) from the session.
3. A `@Transactional` service method calls `Store.once`. It validates the key, takes
   `SELECT … FOR UPDATE` on the tenant row, and replays the stored result for a repeated key or refuses the key if the
   payload differs (409).
4. Business rows are written with plain JDBC.
5. Stock changes go only through `Store.ledger`, which inserts into `stock_ledger`. The trigger `apply_stock_entry`
   checks item, unit and warehouse and updates `stock_balances`. CHECKs refuse negative quantity, negative value and
   reserved > quantity (`V1:15,42-53`; `audit/supply.md` "Stock model").
6. Journals go through `Store.journal`: at least two lines, debits = credits after rounding to 6 decimals, and an
   open period. A deferred trigger refuses an unbalanced entry at commit (`V1:55-61`, `V24:242-243`;
   `audit/finance.md` "Ledger core").
7. `Store.audit` writes an `audit_events` row and a `LOCAL_ONLY` `outbox_events` row.
8. The idempotency result is stored. Everything commits or rolls back together.
9. Posted history is protected by triggers: `stock_ledger`, journals, audit events and about 45 `protect_*`
   functions in later migrations (`audit/foundation.md` flow 1.10).

The pattern is the strongest part of the system. Its known limits:
- The tenant lock serializes every write of a tenant. It is deliberate (ADR-002) but unmeasured: no lock or
  statement timeout, no load test, one multi-threaded test (`audit/foundation.md` F4; `audit/supply.md` F7;
  `audit/finance.md` F14).
- Edits are last-write-wins. Only 3 tables have version columns (`audit/foundation.md` F11).
- Document numbers are `PREFIX-YEAR-<6 random hex>`, not sequential (`audit/foundation.md` F3).

## Errors

`platform/ApiErrors.java:44-69` (`audit/foundation.md` flow 3, F1):
- Validation errors → 400.
- `DataIntegrityViolationException` → a generic 409.
- Trigger messages → 409 with the trigger's text.
- Anything else → 500 ProblemDetail. Nothing is logged and there is no correlation id.

## Tenancy and organization

- A tenant is the company and the transaction boundary (ADR-011). `tenant_id NOT NULL` is on all 138 tenant tables,
  with 278 composite `(tenant_id, id)` foreign keys (`audit/foundation.md` positives; `audit/platform.md` flow 5).
- Tenant isolation is enforced in application SQL. There is no PostgreSQL row-level security. The platform auditor
  scanned every SQL literal and found no unscoped business query; more than 38 test classes probe another tenant
  (`audit/platform.md` F18).
- `users.email` is unique across the installation, so a user belongs to exactly one tenant (`V1:2`).
- Below the tenant: factories (sites) and warehouses. Only warehouses, machines and manufacturing orders carry
  `factory_id` (ORG-002). V37 site and warehouse grants restrict only a special warehouse-scoped account type
  (`audit/platform.md` P1 gap 2).
- There is no company, branch, department or cost-centre level, and no storage location below the warehouse
  (ORG-001, ORG-005, ORG-006; `audit/supply.md` F1).
- Platform operators have a separate account store and console (ADR-010). Plans and modules are checked by
  `EntitlementInterceptor`.

## Identity and sessions

- Form login with bcrypt cost 12, then TOTP two-step sign-in where required (ADMIN in non-demo tenants)
  (`audit/platform.md` flow 1; ADR-008).
- One role per user, from nine fixed roles in a CHECK constraint (ADMIN, PLANNER, WAREHOUSE, OPERATOR, QUALITY,
  SALES, VIEWER, MAINTENANCE, FINANCE) (`V24:17-19`).
- Sessions are in-memory servlet sessions: HttpOnly, SameSite=Strict, 30-minute idle timeout, revoked through
  `users.session_version` (SEC-011).
- Login, MFA and password-change attempt limits are in-process maps (`audit/foundation.md` F12).

## Reads and the `/api/state` snapshot

- `GET /api/state` builds one snapshot from the `StateContributor` sections that each domain registers, in one
  REPEATABLE READ, read-only transaction (`reporting/StateQuery.java:23`).
- Master lists in the snapshot are capped at 250 rows, with no `truncated` flag. About 21 frontend call sites build
  pickers and tables from it (`audit/foundation.md` F2).
- Sections can be limited with `visibleToRoles`. The platform auditor counted 13 of 38 section registrations as
  role-limited. Lots with values, purchases, sales and items are not (`audit/platform.md` flow 6, F2). The foundation
  auditor counted 27 contributor sections; the two counts were taken differently and were not reconciled.
- High-volume lists use keyset-paged endpoints (`features/lists/cursorPage.tsx`, 33 files). Most other tables sort
  and page in the browser over whatever rows they were given (UX-011, UX-012).

## Approvals

- `ApprovalPolicyService` covers 7 document types: MO, PO, stock adjustment, manual journal, supplier payment,
  customer write-off and supplier write-off. Each has one level: a required flag, one amount threshold and a list of
  approver roles. The creator can never approve, even as ADMIN (`audit/platform.md` flow 7).
- Separately coded maker-checker flows exist for NCR concessions, CAPA verification, maintenance work orders and
  routing approval.
- There is no email, escalation or delegation. "Notifications" are attention counts the browser derives from
  `/api/state`.

## Background processing and events

- Spring has one `@Scheduled` job (licensing). There is no job runner for retention, notifications or scheduled
  reports (`audit/foundation.md` F7).
- `outbox_events` gets a row with every audit event. Nothing reads it; its status is hard-coded `NOT_CONFIGURED`
  (`audit/platform.md` F9).

## Offline queue (V43, ADR-012)

- A browser-side IndexedDB queue covers only two endpoints: operation quantity reports and cycle-count entries
  (`features/offline/transport.ts:5`; `platform/QueuedWriteOwner.java:25`).
- Each job keeps its exact body and idempotency key. Replay is FIFO, needs the original tenant and user (checked
  through `X-Dex-Queue-*` headers), and a 409 blocks the head of the queue until the user resolves it.
- The server stamps `created_at` at replay time, so a report replayed after midnight lands on the wrong OEE day
  (`audit/manufacturing.md` F5).
- This is LAN resilience, not offline operation. The API stays the only writer.

## Integrations and AI

- Machine clients have no credentials: the API accepts only a session cookie and CSRF token (INT-004).
- Outbound HTTP: the OpenRouter assistant and the licence online check. Telemetry is an ADMIN uploading a JSON file.
  CSV import covers three kinds; CSV exports neutralize formula cells (`audit/platform.md` flow 9).
- Ask ERP chooses evidence with fixed rules under the caller's `Actor`. An optional free OpenRouter model only
  rephrases it. Live data leaves the server only for allowlisted tenants, with `data_collection=deny` and `zdr`. The
  model gets no tools (`audit/platform.md` flow 8).
- The OpenAPI spec is hand-written and has drifted; the API is unversioned (`audit/platform.md` F15).

## Deployment shapes

| Shape | State | Source |
|---|---|---|
| Demo | Embedded PostgreSQL in `.local/postgres`, loopback only, demo profile with persona switching | ADR-004 |
| Windows server (primary) | PowerShell scripts and installer: hardened PostgreSQL 17, the API JAR serving web and API on one origin, encrypted DLBK1 backups with a verified manifest, retention, a scripted restore drill, upgrade and rollback by database template copy. One recorded drill on demo data. Clean-host acceptance and code signing are open. | `audit/foundation.md` flow 4; `docs/ROADMAP.md` V44 |
| Docker Compose | `postgres:17`, API, web, Caddy gateway. Never executed; backups not scheduled or drilled. | `audit/foundation.md` flow 4, F5 |
| Health | `/api/health` runs `SELECT 1`; `scripts/health.mjs` watches it. No Actuator, metrics or Docker `HEALTHCHECK`. | `audit/foundation.md` F12 |
| Recovery | Daily logical dumps only. No PITR, no standby. | `audit/foundation.md` F5 |
| CI | `.github/workflows/verify.yml` runs typecheck, build, Spotless and the API tests. It does not run Vitest, web format check, installer tests or any security scan. No CD. | `audit/foundation.md` F6 |

## Stale statements in `docs/architecture/ARCHITECTURE.md`

The foundation auditor found three (`audit/foundation.md` F13):

| Line | Says | Reality |
|---|---|---|
| 27 | MFA is a missing release blocker | V17 delivered TOTP two-step sign-in |
| 38 | Multi-level subassemblies are not supported | V7 delivered multi-level BOMs |
| 136 | No AI service receives customer data | V63 added the OpenRouter assistant; `compose.yaml` passes `OPENROUTER_API_KEY` with the assistant enabled by default. The platform auditor found that live data leaves only for allowlisted tenants (`audit/platform.md` flow 8). |

One more, noticed while writing this document and not in any audit: line 31 says "offline browser writes,
distributed replication and licensing are not implemented". ADR-012 in the same file describes the V43 browser write
queue, and V36 delivered licensing. The ADR refresh in foundation subphase F-8 should cover all four lines.
