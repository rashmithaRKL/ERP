# 10 — Testing strategy

**Summary.** The project has a strong backend integration suite, run against real embedded PostgreSQL. At `ce51523`
it ran 638 API tests with 0 failures and 1 skip, plus 183 web unit tests and 22 installer tests. Most of the suite
proves that permitted actions work. It proves much less about what must be refused. There are 7 main gaps:

- No generated deny-by-default permission test.
- One multi-threaded test in 638.
- No load test.
- No browser end-to-end suite, and no automated accessibility or viewport checks.
- No fault-injection test.
- No security scanning.
- CI skips three of the six local gates.

The master prompt's scenarios A–I: 1 is covered, 6 are covered in pieces, and 2 cannot exist yet. This document sets
out the baseline, the gaps, the scenario map and the test rules every enterprise phase must follow. Sources:
`audit/foundation.md` (baseline, F4, F6, gaps 6–7), `audit/foundation.csv` rows TST-001..024 and DEP-001,
`audit/platform.md` F1, `audit/supply.md` F6 and F18, `audit/commercial.md` finding 6 and
`audit/manufacturing.md` F6.

## Baseline

The foundation auditor ran these commands at `ce51523` (main at V67). Exact commands, durations and the log path are
in `16-regression-test-results.md`.

| Suite | Tool | Result at baseline | What it covers |
|---|---|---|---|
| Backend | JUnit 5, Spring Boot test, embedded PostgreSQL (`IntegrationTestBase`) | 638 tests, 0 failures, 0 errors, 1 skipped, 9 min 08 s | 154 test files in 28 test packages. Commands, ledgers, journals, triggers, migrations, role matrix, tenant probes, reconciliations, backup tooling. |
| Web | vitest | 34 files, 183 passed | pure logic (money in cents, offline queue engine, i18n, invoice document), some components |
| Installer | python unittest | 22 run, 21 passed, 1 skipped | Windows release build script |
| Typecheck | `tsc` through `npm run typecheck` | exit 0 | web types |
| Not run at baseline | — | — | `npm run build`, web `format:check`, `spotless:check` |

**Strengths to keep** (`audit/foundation.md` positive findings, TST rows):

- Tests run on real PostgreSQL, so triggers, constraints and deferred balance checks are exercised.
- Reconciliation tests exist. For example, `ManufacturingIntegrationTest.fullPurchaseToCustomerWorkflowReconciles`,
  `PeriodCloseChecklistTest` and `PaymentRunAndBalancesTest`.
- Migration tests exist: `failingMigrationRollsBackItsPartialDdl`, `ProcurementMigrationTest`, `SalesMigrationTest`
  and `TaxAccountMigrationTest`.
- Tenant probes: 37 or more test classes try another tenant's data.
- Offline replay is tested: `QueuedWritesTest` and `engine.test.ts`.

## Gaps

| # | Gap | Evidence | Rows | Closing phase |
|---|---|---|---|---|
| G1 | **No deny-by-default permission test** (TST-005, now P0). `RoleAccessMatrixTest` proves that permitted roles are not refused, and asserts 403 only for a hand-picked list. Read endpoints without `allow()` therefore pass unnoticed. | `audit/platform.md` F1; `RoleAccessMatrixTest.java:64-71,419-467` | TST-005, SEC-017 | EP-1a |
| G2 | No field-level or record-level permission tests. | `audit/foundation.csv` TST-005 | SEC-004, SEC-005 | EP-1a (cost fields), EP-2, EP-3 |
| G3 | **Concurrency: one race test.** Only `concurrentFinalStockReservationsHaveOneWinner` is multi-threaded. Payments, receipts, period close, transfers, dispatch and credit confirmation are not raced. | `audit/foundation.md` F4; TST-010, TST-024; `audit/supply.md` (no concurrent dispatch or adjustment test) | TST-010, TST-024, ARC-006 | EP-1c (credit), EP-2 (numbering), EP-13 (F-5) |
| G4 | **No load or stress test.** A plan exists in `docs/ROADMAP.md`. No k6, Gatling or JMeter source is in the repo. | ARC-024, TST-009 | ARC-024, TST-009 | EP-13 (F-5) |
| G5 | **No browser E2E suite.** Browser QA is manual. | TST-003 | TST-003 | EP-13 (F-7) |
| G6 | No fault injection: kill before or after commit, database restart, low disk. | TST-022 | TST-022 | EP-13 (F-7) |
| G7 | Security testing: no SAST, DAST, dependency or secret scan, no pen test, no adversarial assistant test. | TST-013, SEC-021, SEC-022; `audit/platform.md` F16 | TST-013 | EP-13 (PL-11, PL-12) |
| G8 | No upgrade test from a restored previous-release database. | TST-012 problem column | TST-012 | EP-13 (F-6) |
| G9 | Backup restore is drilled by hand, not in CI. | TST-011, ARC-020 | TST-011 | EP-13 (F-6) |
| G10 | Supply UI has almost no component tests. Only `LotDrawer.test.tsx` covers inventory, purchasing and sales. | `audit/supply.md` F18 | — | EP-6, EP-12 |
| G11 | KPI values are untested. `PagedListsTest` checks only that the keys exist. | `audit/commercial.md` finding 6 | BI-024 | EP-12 (C5) |
| G12 | Tenant isolation is probed per feature, not systematically per endpoint. There is no SQL lint and no RLS. | TST-006; `audit/platform.md` F18 | TST-006 | EP-2 (RLS), EP-13 |
| G13 | Negative tests for consuming quarantined or rejected material are missing. Only dispatch blocking is tested. | `audit/manufacturing.md` F6 | MFG-039, QMS-024 | EP-8 |
| G14 | Count variance under movement after entry is untested. | `audit/supply.md` F6; `TransferAndCountTest.java:290` | WMS-019 | EP-1d |
| G15 | Accessibility and viewport checks are not automated. There is no axe run. | `audit/foundation.md` gap 11 | UX-019, UX-020 | EP-13 (F-7) |

### Deny-by-default permission test (G1), design for EP-1a

1. Enumerate every `@GetMapping` and `@PostMapping` from the Spring handler mappings at test start.
2. Hold one table: role → allowed endpoint patterns. It is derived from the page-by-role navigation that
   `RoleAccessMatrixTest` already encodes.
3. For every role and every endpoint not allowed, assert 403. For every allowed pair, assert not 403. This keeps the
   existing positive half.
4. An endpoint missing from the table fails the test. Every new endpoint must therefore declare its roles.
5. Add the same check for `/api/state` sections and for cost and value fields in projections.

## Scenarios A–I

| Scenario | Master prompt | Exists today | Missing | Row | Phase that completes it |
|---|---|---|---|---|---|
| A | Sales → manufacturing → invoice → payment | `ManufacturingIntegrationTest.fullPurchaseToCustomerWorkflowReconciles` (purchase → MO → dispatch reconciles); `ReceiptTest` (invoice → receipt) | One chained test: SO → MO → dispatch → invoice → receipt → GL reconciliation. A browser run. | TST-016 PARTIAL | EP-13 (F-7). The backend chain can be added in EP-1. |
| B | Purchase → receipt → QC → invoice → payment | `GoodsReceiptTest`, `SupplierInvoiceTest`, `SupplierPaymentTest` (separate fixtures) | One chained test. A browser run. | TST-017 PARTIAL | EP-13 (F-7) |
| C | Recall | `RecallTest`, which asserts the containment skip instead of catching the leak | Lots skipped by containment and released later (EP-1d) | TST-018 PARTIAL | EP-1d |
| D | Machine breakdown | `DowntimeTest`, `RoutedOperationMaintenanceTest`, `ScheduleStalenessTest` | — | TST-019 VC | — |
| E | Period close | `PeriodCloseChecklistTest` (asserts the admin close bypass), `AccountingPeriodTest` | Close with failing checks is refused (EP-1c). Year-end (V49, lead session). | TST-020 PARTIAL | EP-1c; year-end with V49 |
| F | Multi-company security | none: there is no company below the tenant | Everything | TST-021 MISSING | EP-2 |
| G | Failure recovery | `failingMigrationRollsBackItsPartialDdl`, `QueuedWritesTest`, manual drill in `docs/deployment/OPERATIONS.md` | Fault injection: kill, DB restart, disk | TST-022 PARTIAL | EP-13 (F-7) |
| H | Payroll | none: there is no HR or payroll | Everything | TST-023 MISSING | EP-10 (blocked on statutory validation) |
| I | Concurrency | `concurrentFinalStockReservationsHaveOneWinner` | Races on payments, close, transfers, credit, numbering | TST-024 PARTIAL | EP-1c, EP-2, EP-13 (F-5) |

## CI gaps

`.github/workflows/verify.yml` runs on push and pull request. It runs `npm ci --no-audit --no-fund`, typecheck,
build, `spotless:check` and `npm run test:api`.

| Gate (local `erp-gates`) | In CI | Gap |
|---|---|---|
| Backend format (`spotless:check`) | yes | — |
| Typecheck | yes | — |
| Build without chunk warning | build yes; the chunk-warning check no | CI does not fail on a chunk-size warning |
| Web `format:check` | **no** | DEP-001 |
| Web vitest | **no** | DEP-001, TST-007 |
| API tests | yes | Surefire reports are not uploaded |
| Installer tests | **no** | DEP-001 |
| `scripts/health.test.mjs` | **no** | — |
| Dependency, secret and SAST scans | **no** (`--no-audit`) | SEC-021, `audit/platform.md` F13 |
| Branch protection | no evidence | DEP-001 |

EP-13 (F-0b) closes these. It has no dependency, so the owner may pull it forward.

## Rules for every enterprise phase

1. **Before work starts,** run the full gate set on the phase's base commit and record it, as in
   `16-regression-test-results.md`. Re-run the named tests behind the phase's P0 and P1 rows. Auditors read most of
   those tests but did not run them one by one.
2. **Each subphase adds the tests named in `09-development-roadmap.md`.** A subphase is not done until those tests
   exist and pass.
3. **A test that asserts old behaviour is changed only on purpose.** The change must be listed in the brief and
   approved by the owner. EP-1 has three such changes:
   - `ReversalTest` lines 18–22;
   - `PeriodCloseChecklistTest.theExistingClosePathIsUnchangedAndFreezesTheChecklistToo`;
   - the SALES credit-limit edit cases in `PartnerManagementTest`.

   Never delete or skip a failing test to get green.
4. **Every new write command gets:**
   - a positive test;
   - a refused-role test (in the generated matrix);
   - a foreign-tenant test (404);
   - an idempotency replay test.
   - From EP-2 on, also a foreign-company test.
5. **Every new posting gets** a balance and reconciliation assertion. From EP-5 on, it also gets a source-reference
   assertion.
6. **Every new race-prone command gets** a two-thread test with one expected winner. This applies to credit
   confirmation, numbering, putaway, payments and period close.
7. **Migrations:**
   - the migration test pattern (partial DDL rolls back);
   - from EP-2 on, an upgrade test from a restored previous-release database;
   - see `11-migration-strategy.md`.
8. **Report real numbers only.** Agents report the counts they ran, with the command and the log path.

## Verification limits

- Only the foundation auditor ran tests. The finance, platform, supply, manufacturing and commercial statuses rest on
  test names and on assertions read in the source, not on per-test runs. The full suite did pass at the same commit.
- No browser session was run in Phase 0. UI statuses come from reading the code.
- `npm run build`, web `format:check` and `spotless:check` were not part of the baseline.
