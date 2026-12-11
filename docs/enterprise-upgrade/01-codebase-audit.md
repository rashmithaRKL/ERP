# 01 — Codebase audit: coverage, limits and baseline

**Summary.** Six auditors covered the whole repository at commit `ce51523` (main at V67): 29 backend packages
(343 files, 66,233 lines), 33 migrations (5,953 lines), 25 pages, 35 frontend feature folders (319 files,
60,135 lines), 157 backend test files, CI, Docker and Windows deployment files, and 15 documents
(`audit/coverage.csv`). Large files were read in ranges, not whole. Only the foundation auditor ran tests. The
baseline is green: 638 API tests with 0 failures, 0 errors and 1 skip (Windows-only), 183 web tests passed, 21 of
22 installer tests passed with 1 skip, and the typecheck exits 0. Build, format and Spotless checks were not run.
Nobody ran the app or a browser. The lead re-read the eight most serious findings in the code and confirmed them.

## Coverage register

`audit/coverage.csv` has 199 rows. Each row names a path, its kind, file and line counts, and the auditor who owns
it. Ownership means primary responsibility. Auditors also read across packages where a flow crossed them; those
reads are listed in the next section.

| Auditor | Backend packages owned | Frontend owned | Other paths owned |
|---|---|---|---|
| `platform` | `admin`, `assistant`, `licensing`, `operator`, `platform`, `sites`, `telemetry`, `web` (83 files, 10,121 lines); `entitlements` and `licensing` resources | 8 feature folders (admin, approvals, assistant, audit, licensing, operator, subscription, telemetry; 49 files, 7,236 lines); Administration and Operator pages | — |
| `finance` | `accounting`, `dunning`, `payables`, `receivables`, `tax` (76 files, 20,530 lines) | 5 feature folders (108 files, 21,678 lines); Accounting, Payables and Receivables pages | — |
| `supply` | `catalog`, `inventory`, `procurement` (42 files, 8,566 lines) | inventory, partners, products, purchasing (38 files, 7,978 lines); Inventory, Products and Purchasing pages | — |
| `manufacturing` | `forecasting`, `maintenance`, `manufacturing`, `performance`, `quality`, `routing`, `scheduling`, `traceability` (87 files, 18,271 lines) | 11 feature folders (93 files, 17,976 lines); 12 pages (2,613 lines) | — |
| `commercial` | `analytics`, `reporting`, `sales` (24 files, 2,520 lines) | analytics, sales (11 files, 1,483 lines); Analytics, Reports and Sales pages | — |
| `foundation` | `backup`, `demo`, `ErpApplication` (32 files, 6,236 lines) | app shell, components, lib, motion (44 files, 6,044 lines); attention, backups, i18n, lists, offline; Overview and NotFound pages | All 33 migrations; 28 test packages and 6 top-level test files (163 files); `application*.yml`; `pom.xml`, scripts, `mvnw`; CI workflow; `compose.yaml`, `infrastructure/docker`, `deploy/windows` (24 files); 15 documents |

## What each auditor inspected

Taken from the "Scope & coverage" section of each report.

**Platform** (`audit/platform.md`)
- Read in full: `Store`, `SecurityConfig`, `SessionGuard`, `Actor`, `ErpUser`, `LoginRateLimit`,
  `EntitlementInterceptor`, `WarehouseAccessEnforcement`, `Passwords`, `MfaPolicy`.
- Read in part: `ApprovalPolicyService`, `UserAdminService`, `AuditQuery`, `AdminController`, import limits, every
  `*StateSections` registration, `PackagedWebConfiguration`, configuration files, nginx and Caddy files, the CI
  workflow, migrations V1, V8, V11, V24, V37 and V42, and `RoleAccessMatrixTest`.
- Own checks: a static scan of every SQL literal for a missing tenant predicate (63 literals without "tenant", all
  reviewed and explained), a count of `allow()` calls per `*Query` class, and a diff of controller mappings against
  `.openapi/openapi.json`.
- Two read-only search agents swept workflows and integrations; the auditor re-read the cited lines.

**Finance** (`audit/finance.md`)
- All 17 files of `accounting`, focusing on reversal, manual journals, period close, statements and queries.
- `receivables`, `payables`, `tax`, `dunning` (README contract only), finance read models, `PeriodService`, and the
  posting parts of `Store`.
- Every posting path into the ledger: a census of all 30 files that call `.journal(`.
- Migrations V1, V8, V24–V29, V46 and V48. It confirmed that no V49, V50 or V51 migration exists on `main`.
- Test classes by name and snippet; frontend money arithmetic by grep.

**Supply** (`audit/supply.md`)
- `Store` in full, `inventory` services, `procurement` (receiving in full, PO, supplier invoice, supplier return),
  `sales` dispatch and returns, the stock-consuming parts of `ManufacturingService`, item barcodes, and V37 grants.
- Migrations V1, V3, V4, V5 (whole), V6, V37 and V47.
- Test method lists, and the bodies of the two concurrency-relevant tests.

**Manufacturing** (`audit/manufacturing.md`)
- Targeted reads of `catalog` BOM code, `manufacturing`, `MrpPlanner`, `scheduling`, `performance` (OEE body),
  `quality`, `traceability`, `maintenance`, `telemetry`, `QueuedWriteOwner`, and the dispatch lot check.
- Migrations V1, V2, V7, V10–V15 and V33.
- Offline queue code, the labour cost form, Gantt dragging and route roles in the web app.
- Every test method name in the domain classes; the bodies of key manufacturing, child-order and recall tests.

**Commercial** (`audit/commercial.md`)
- `sales`, partner code in `catalog`, credit-limit consumers in `receivables`, `dunning` holds, `analytics`,
  `reporting`, `forecasting`, `tax` regime and rate resolution, and time-zone helpers in `Store`.
- Migrations V1, V3, V4, V8, V10, V24–V26, V41, V42, V46 and V47.
- The Overview, Analytics, Reports and Sales pages, `lib/format.ts`, i18n, and the invoice document.
- Absence checks by grep under several names for CRM, HR, projects, portals, documents, BI and privacy terms.

**Foundation** (`audit/foundation.md`)
- All 33 migrations parsed by a read-only script (PKs, FKs, unique keys, FK index coverage, money and quantity types,
  guard triggers, idempotency and version columns). V1 read in full.
- Backend architecture: the command envelope, error mapping, health, configuration, the import graph of all 29
  packages, `@Transactional` coverage of every `Store.once` caller, scheduled jobs, the outbox, caching, numbering,
  `/api/state` contributors and their row limits, and demo-seed gating.
- Operations documents, ADRs, the roadmap, CI, Docker files, the Windows deploy listing and installer tests.
- The frontend shell, `Table`, cursor paging, toasts, error boundary, breadcrumbs, theme, the V67 adaptive layout,
  and the CSV and print exports. Pattern counts across all 35 feature folders.
- Every test class name (154 backend files, 34 vitest files), classified by kind.

## What was not inspected

Stated by the auditors themselves. Anything here may still hold defects.

| Area | Not inspected | Source |
|---|---|---|
| Platform | `licensing` beyond the key algorithm; `ProvisioningService` internals; `MfaService` and `OperatorMfaService` line by line; `routes.tsx` role table in detail; Windows scripts; each controller's read path one by one | `audit/platform.md` |
| Finance | `dunning` internals; `WithholdingService`, `StatutoryService`, `RegimeEngine` logic; maintenance postings; rework posting detail; `AdjustmentPosting` internals; most of `PayablesQuery` and `SettlementQuery`; demo seeds; statutory correctness of VAT, SSCL and WHT | `audit/finance.md` |
| Supply | `TraceService` and `RecallService` beyond lot references; most of `InventoryQuery`'s scoped SQL; `quality` beyond stock effects; `PayablesPostings` | `audit/supply.md` |
| Manufacturing | Most `*Query` and `*StateSections` classes; `PerformanceQuery`, `Rollup`, `CapaService`, inspection-plan evaluation, plan generation, spare-part returns; `ForecastQuery` and `ShipmentForecaster` beyond headers; demo seeds; report and dashboard accuracy | `audit/manufacturing.md` |
| Commercial | Receivables and payables posting correctness; tax posting internals; `WithholdingService`, `StatutoryQuery`, `RegimeEngine`; pages other than the four named; `SalesQuery` scoping; the assistant | `audit/commercial.md` |
| Foundation | Domain logic beyond integration points; PowerShell script bodies; the Inno Setup script; every page's JSX; the `.openapi` folder | `audit/foundation.md` |
| Everyone | Any running app or browser session; rendering, layout and touch behaviour (V67 adaptive layout is unverified); load, concurrency at volume, fault injection; penetration testing | all six reports |

Two further limits:
- The foundation FK-index scan is approximate. It compares FK column sets with leading index prefixes and ignores
  partial-index predicates (`audit/foundation.md` "Scope & coverage").
- Statuses for UI features come from file presence and code reading, not from use (`audit/finance.md`,
  `audit/supply.md`).

## Baseline test results

Run by the foundation auditor on macOS (Java 21) in the audit worktree at `ce51523`. The worktree used the parent
checkout's `node_modules`; nothing was installed (`audit/foundation.md` "Baseline test results").

| Command | Duration | Result |
|---|---|---|
| `npm run typecheck` | 16 s | exit 0, no errors |
| `npm run test -w apps/erp-web` (Vitest) | 4 s | 34 files, 183 passed, 0 failed |
| `npm run test:installer` (Python unittest) | 0.66 s | 22 run, 21 passed, 1 skipped, 0 failed |
| `npm run test:api` (Maven, embedded PostgreSQL) | 9 min 08 s | BUILD SUCCESS: 638 tests, 0 failures, 0 errors, 1 skipped |

- The API counts were summed from 142 surefire XML reports and match the Maven summary.
- The single API skip is `WindowsScriptsTest.everyScriptParsesInWindowsPowerShell`, which needs Windows PowerShell.
- The counts match `docs/VERIFICATION.md` (637 passed + 1 skipped, 183 web tests).
- Not run: `npm run build`, `format:check`, `spotless:check`.

What the green baseline does and does not show:
- It shows that the code at `ce51523` passes its own tests. During synthesis, every backend test class cited in the
  `tests` column of a VERIFIED COMPLETE row was matched against the 142 surefire reports of this run: all 399 class
  references exist, and 244 of 245 method references match exactly. The one exception (ORG-020,
  `AuditTrailTest.anotherTenantsEventsStayInvisible`) is an abbreviation of
  `anotherTenantsEventsStayInvisibleAndTheStateSnapshotNoLongerCarriesThem`. So every cited backend test ran and
  passed. Three VERIFIED COMPLETE rows cite the suite as a whole rather than a test name (SEC-055, TST-001, TST-002).
- It does not show that those tests cover the gaps found. Several High findings sit next to passing tests that
  assert the current, defective behaviour. Examples: `PeriodCloseChecklistTest.theExistingClosePathIsUnchangedAndFreezesTheChecklistToo`
  asserts that the admin close bypasses the checklist (`audit/finance.md` F2). `ReversalTest` asserts that SYSTEM
  entries are reversible (F1). `SalesDocumentsTest#confirmationWarnsWhenTheCreditLimitIsExceeded` asserts a warning
  only (`audit/commercial.md` finding 1). `RecallTest` line 74 asserts that containment skips lots
  (`audit/manufacturing.md` F1).
- Only one of 638 tests is multi-threaded (`audit/foundation.md` F4).

## Facts the lead checked in the code

The lead re-read these findings directly before synthesis. They are confirmed, not only reported.

| Fact | Location | Audit finding |
|---|---|---|
| Any journal entry, including system-sourced ones, can be reversed; only reversal of a reversal is refused | `accounting/ReversalService.java:37-56` | `audit/finance.md` F1; FIN-006, FIN-031, FIN-041 |
| The admin `PeriodService.close` closes a period without checking the reconciliation checklist | `admin/PeriodService.java` | `audit/finance.md` F2; FIN-030 |
| The credit limit is a warning only (`SalesService.creditWarnings`) | `sales/SalesService.java` | `audit/commercial.md` 1; CRM-022 |
| Production output goes to the first RAW or FINISHED warehouse by id | `manufacturing/ManufacturingService.java:424-428` | `audit/supply.md` F2 |
| `ProcurementQuery`, `InventoryQuery` and `SalesQuery` have no `allow()` calls; `EntitlementInterceptor` checks plan modules, not roles; so reads are not role-gated on the server | `procurement/ProcurementQuery.java`, `inventory/InventoryQuery.java`, `sales/SalesQuery.java`, `platform/EntitlementInterceptor.java` | `audit/platform.md` F1; SEC-017 |
| `Store.audit` stores the display name `a.name()` as the actor; no user id, entity id or before/after values | `platform/Store.java` | `audit/platform.md` F3; SEC-057 |
| `LoginRateLimit` keys on `getRemoteAddr()` | `platform/LoginRateLimit.java` | `audit/platform.md` F5; SEC-018 |
| Recall containment classifies lots as ALREADY_HELD, AWAITING_INSPECTION or UNDER_NCR without holding them under the recall | `traceability/RecallService.java:188-195` | `audit/manufacturing.md` F1; QMS-015 |

## Where the audits disagree

Found while combining the six reports. Where one auditor read the code in more depth, that reading is preferred.

| # | Topic | One audit says | Another says | Reading used here |
|---|---|---|---|---|
| 1 | MRP demand from sales | MAP-003 "Sales ↔ planning (MRP demand)" is VERIFIED COMPLETE (foundation) | MRP gross demand is only the material snapshot of DRAFT/APPROVED MOs; sales orders and forecasts are not demand (APS-001; `audit/manufacturing.md` F8, which read `MrpPlanner`) | Manufacturing. MAP-003 should be PARTIALLY IMPLEMENTED. |
| 2 | Maintenance cost to GL | MAP-022 is PARTIAL: "posting to GL not evidenced here" (foundation) | Labour and parts post to `MAINTENANCE_EXPENSE` (`WorkOrderService.java:350`; EAM-014; README posting table V11) | Manufacturing. Posting exists; the row stays partial for the missing dimension and hard-coded rate. |
| 3 | Recall | MAP-018 and TST-018 (scenario C) are VERIFIED COMPLETE, P3 | Recall containment leaks lots (QMS-015, P0, confirmed by the lead) | Both are true: the tested path works; the leak is untested. QMS-015 governs. |
| 4 | Period close | TST-020 (scenario E) is VERIFIED COMPLETE | The admin close bypasses the checklist, and the same test class asserts it (FIN-030, P0, confirmed by the lead) | FIN-030 governs. |
| 5 | Permission tests | TST-005 is VERIFIED COMPLETE | `RoleAccessMatrixTest` asserts 403 only for a hand-picked list; reads are open (SEC-017, P0) | SEC-017 governs. |
| 6 | Approval coverage | "The approval engine covers only MO/PO/stock adjustment" (`audit/commercial.md` finding 4, citing V8) | 7 types: also manual journal, supplier payment, customer and supplier write-off (`audit/platform.md` flow 7; `audit/finance.md` F3) | Platform and finance; commercial read only V8. |
| 7 | Number collision outcome | A random-number collision becomes a generic 409 (`audit/foundation.md` F3, `audit/platform.md` F7) | In `ReturnsService` it "would surface as a 500" (`audit/supply.md` F16) | Not resolved. `ApiErrors` maps `DataIntegrityViolationException` to 409, which supports 409; nobody tested it. |
| 8 | `/api/state` size | 27 contributor sections (`audit/foundation.md` flow 2) | 13 of 38 sections are role-limited (`audit/platform.md` flow 6) | Different counting bases; not reconciled. |
| 9 | Double AR | MAP-005 asks the finance auditor to confirm there is no double AR | Dispatch posts AR; the invoice posts only tax, charges and price difference, so no double AR, but the AR account mixes billed and unbilled (`audit/finance.md` F10) | Finance. Resolved. |
| 10 | Severity of the tenant lock | High (`audit/foundation.md` F4) | Medium (`audit/supply.md` F7); Info (`audit/platform.md` F19, `audit/finance.md` F14) | All agree it is correct and unmeasured; treated as a measurement task (EP-13). |
| 11 | Severity of random numbering | High (`audit/foundation.md` F3) | Medium (`audit/platform.md` F7), Low (`audit/supply.md` F16) | High for fiscal documents (invoices, credit notes), pending a specialist. |
| 12 | HR status | `AGENTS.md:34` says V52 and V53 are "in progress"; V50 and V51 "built" | No migration or package for any of them on `main` (`audit/commercial.md` finding 17; `audit/finance.md` "Scope") | Both true: they are on another session's branches. Treated as reserved, not built. |

Several rows are VERIFIED COMPLETE while their `problems` column describes a serious gap (FIN-026, FIN-031, QMS-025,
QMS-030). That is consistent with the status rules (see `00-project-overview.md`) but easy to misread.

## How to read the evidence

- Paths in the audits use short prefixes. `J/` or `api/` or `API` = `services/erp-api/src/main/java/lk/dexlanka/erp/`.
  `M/`, `mig/` or `MIG` = the migration folder. `T/` or `TEST` = the backend test folder. `W/` or `web/` = `apps/erp-web/src/`.
- Line numbers refer to commit `ce51523`. They will drift as code changes.
- Each requirement row has its own evidence column. `REQUIREMENTS.csv` keeps the auditors' text unchanged.

## Lead reconciliation (applied to REQUIREMENTS.csv and audit/foundation.csv)

Six rows contradicted the domain audits and were changed by the lead: MAP-003 (MRP does not take sales or forecast
demand), MAP-018 (recall containment leak, now P0), MAP-022 (maintenance cost does post, `WorkOrderService.java:350`),
TST-005 (no deny-by-default permission sweep, now P0), TST-018 (`RecallTest` asserts the skip), TST-020
(`PeriodCloseChecklistTest` asserts the bypass). All six are now PARTIALLY IMPLEMENTED. Totals after reconciliation:
211 verified, 34 unverified, 252 partial, 259 missing, 1 broken, 5 blocked, 4 not applicable; P0 17.
