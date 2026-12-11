# 14 — Implementation progress

**Summary.** EP-0, the Phase 0 audit, is done and waits for the owner's approval. EP-1 to EP-13 have not started. No
enterprise code, migration or test has been written. At the audit baseline, 211 of the 766 requirement rows are
VERIFIED COMPLETE (28%). Another 34 are implemented but unverified. 252 are partial, 259 are missing, 5 are blocked on
outside parties and 1 is broken. Of the 17 P0 rows, 15 are open. EP-1 targets 12 of them. These counts include the
lead's reconciliation of six contradictory rows (MAP-003, MAP-018, MAP-022, TST-005, TST-018, TST-020 set to PARTIALLY
IMPLEMENTED; MAP-018 and TST-005 raised to P0). Every figure below is a
count of audit rows, or a number from the baseline run. None is an estimate. Sources: the six `audit/*.csv` files
(statuses and priorities), `audit/coverage.csv`, the baseline in `audit/foundation.md` and the phase assignment in
`09-development-roadmap.md`.

## Phase status

| Phase | Status | Evidence | Next action |
|---|---|---|---|
| EP-0 Phase 0 audit | **Done, awaiting owner approval** | six audit reports and CSVs (766 rows); `coverage.csv` (199 paths); baseline run at `ce51523`; documents 00–17 | owner reviews and approves EP-1 or changes its scope |
| EP-1 Integrity and access hardening | Not started | — | reserve slots on main; agree merge order with the lead session |
| EP-2 Organization model | Not started | — | — |
| EP-3 Configurable roles and SoD | Not started | — | — |
| EP-4 Workflow engine and notifications | Not started | — | — |
| EP-5 Finance completion | Not started; V49–V51 reserved by the lead session, not on main | `AGENTS.md`; README slot table | wait for or coordinate with the lead session |
| EP-6 Warehouse management | Not started | — | — |
| EP-7 Procurement | Not started | — | — |
| EP-8 Manufacturing, planning, MES, quality | Not started | — | — |
| EP-9 CRM and pricing | Not started | — | — |
| EP-10 HR and payroll | Not started; V52 reserved by the lead session, not on main | `AGENTS.md` | coordinate |
| EP-11 Documents and portals | Not started | — | — |
| EP-12 Reporting, BI, localization | Not started | — | — |
| EP-13 Integration and operations | Not started | — | CI part may be pulled forward with approval |

### EP-1 subphase tracker

| Subphase | Slot | Branch | Status | Tests added (count, run) | Commit |
|---|---|---|---|---|---|
| EP-1a Read gating and cost fields | none needed | `worktree-agent-a44784ae4577e5b96` (from `phase1-ep1`) | built on branch, awaiting merge and owner sign-off of the cost table | 12 API + 4 web (see EP-1a below) | see EP-1a below |
| EP-1b Audit, sign-in, error logging | to reserve | — | not started | — | — |
| EP-1c Ledger, close and credit controls | V69 (state 7900–7999 and seed `ORDER + 690` unused) | `worktree-agent-a0d4ecb2fe58c5bbc` | built on branch, not merged | 13 new API tests (5 new classes, 2 in existing classes), 5 changed; 5 new web tests; full suite 651 tests, 0 failures, 1 Windows-only skip | `5643fea…ec7f0ff` |
| EP-1d Recall hold, BOM maker-checker, count variance | to reserve | — | not started | — | — |
| EP-1e Bounded reads and pickers | none needed | — | not started | — | — |

## Requirement status at the baseline

| Domain (audit file) | Rows | Verified complete | Implemented, unverified | Partial | Missing | Blocked | Broken | N/A |
|---|---|---|---|---|---|---|---|---|
| platform (ORG, SEC, WF, INT, AI) | 167 | 34 | 5 | 69 | 57 | 0 | 0 | 2 |
| finance (FIN, MFA) | 65 | 28 | 0 | 18 | 19 | 0 | 0 | 0 |
| supply (WMS, SCM, LOG) | 87 | 26 | 1 | 24 | 36 | 0 | 0 | 0 |
| manufacturing (MFG, APS, MES, QMS, EAM, PLM) | 165 | 72 | 5 | 48 | 39 | 0 | 0 | 1 |
| commercial (CRM, HRM, PRJ, PRT, DMS, BI, L10N) | 142 | 8 | 2 | 37 | 88 | 5 | 1 | 1 |
| foundation (ARC, DB, UX, TST, DEP, MAP) | 140 | 43 | 21 | 56 | 20 | 0 | 0 | 0 |
| **Total** | **766** | **211** | **34** | **252** | **259** | **5** | **1** | **4** |

**Priorities.** All 766 rows: P0 17, P1 141, P2 267, P3 341. The 551 open rows: P0 15, P1 112, P2 232, P3 192 (by
phase in `09-development-roadmap.md`).

## Metrics (master prompt §43)

Each metric is a count of audit rows or a measured number. A percentage is given only where it is a plain ratio of
counted rows.

### 1. Verified functionality

- 211 of 766 rows are VERIFIED COMPLETE (28%). A named test exercises each one, and the full suite passed at
  `ce51523`. Only the foundation auditor ran the suite. The other auditors read the test names and assertions
  (`10-testing-strategy.md`, verification limits).
- Strongest areas by VERIFIED COMPLETE share:
  - integration map (MAP): 20 of 34;
  - DB integrity (DB): 8 of 13;
  - EAM: 13 of 25;
  - MFG: 21 of 47;
  - finance GL (FIN): 21 of 50.
- Weakest areas: portals (PRT 0 of 14), projects (PRJ 0 of 14), HRM (0 of 31), DMS (0 of 15), deployment (DEP 0 of
  16).

### 2. Workflow coverage

| Measure | Count | Source rows |
|---|---|---|
| Workflow requirements (WF) | 31 rows: 11 verified, 9 partial, 11 missing | WF-001..031 |
| Approval flows coded today | 7 policy-driven document types, plus 4 coded maker-checker flows | `audit/platform.md` "Approvals" |
| Cross-module integration edges (MAP) | 34 edges: 20 verified, 10 partial, 4 missing | MAP-001..034 |
| End-to-end scenarios A–I | 1 verified (D), 6 partial (A, B, C, E, G, I), 2 missing (F, H) | TST-016..024 |
| Multi-level approvals, delegation, escalation, email | all missing | WF-001, 004, 005, 006 |

### 3. Security readiness

| Measure | Count | Source |
|---|---|---|
| Security requirements (SEC) | 68 rows: 11 verified, 5 unverified, 33 partial, 18 missing, 1 N/A | SEC-001..068 |
| Open P0 security rows | 6: SEC-001, 002, 008, 017, 047, 057 | `audit/platform.csv` |
| Open P0 security rows targeted by EP-1 | 3: SEC-017, 047, 057. The other 3 need EP-3. EP-1a also targets TST-005 (P0 permission tests). | `09-development-roadmap.md` |
| Tenant isolation | verified: SEC-006, SEC-055, ORG-020; more than 38 test classes probe another tenant; no unscoped business query found | `audit/platform.md` F18 |
| Read endpoints with no role check | query classes with 0 `allow()` calls include ItemQuery, InventoryQuery, ProcurementQuery, SalesQuery, MaintenanceQuery, NcrQuery, RecallQuery, ManufacturingQuery, RoutingQuery | platform F1 |
| Dependency scanning, secret scanning, SAST, pen test | none | SEC-021, SEC-022 |
| MFA | verified (SEC-009) | V17 |

Nothing here claims certification or compliance. No penetration test has been done.

### 4. Data integrity

| Measure | Count | Source |
|---|---|---|
| DB integrity requirements (DB) | 13 rows: 8 verified, 4 partial, 1 missing | DB-001..013 |
| Posting integrity rows FIN-036..044 | 9 rows: 5 verified (balanced, closed periods, immutable, money precision, reversal not edit), 4 partial (organisation, currency, source refs, duplicate posting) | `audit/finance.csv` |
| Open P0 integrity rows | 7: FIN-006, FIN-030, FIN-041, QMS-015, MAP-018, CRM-022, CRM-024 | all targeted by EP-1 |
| Float money columns | 0 | `audit/foundation.md` positive findings |
| Tenant tables with `tenant_id NOT NULL` | 138 of 138 | same |
| Triggers / tables with update or delete guards | 120 / 95 | same |
| Composite tenant FKs | 278 | `audit/platform.md` "Database protection" |
| Business FK column sets without a leading index | 170 | foundation F9 (approximate static scan) |
| Single-column FKs to `users(id)` | about 80 | foundation F8 |

### 5. Test coverage

| Measure | Count | Source |
|---|---|---|
| API tests at baseline | 638 run, 0 failures, 0 errors, 1 skipped | `16-regression-test-results.md` |
| Web unit tests | 34 files, 183 passed | same |
| Installer tests | 22 run, 21 passed, 1 skipped | same |
| Testing requirements (TST) | 24 rows: 8 verified, 12 partial, 4 missing | TST-001..024 |
| Multi-threaded tests | 1 | TST-010 |
| Browser E2E, load and fault-injection tests | 0 | TST-003, TST-009, TST-022 |
| Gates CI runs, of the 6 local gates | 4 (typecheck, build, spotless, API tests); missing vitest, web format, installer | DEP-001 |

No code-coverage percentage is reported. No coverage tool runs in the build.

### 6. Integration readiness

| Measure | Count | Source |
|---|---|---|
| Integration requirements (INT) | 28 rows: 4 verified, 10 partial, 14 missing | INT-001..028 |
| Machine credentials (API keys or OAuth clients) | none; session cookie only | INT-004, INT-018 |
| Webhooks, integration log, versioned API | none | INT-001, 003, 016 |
| Outbox | written on every audit event, never dispatched | INT-028, MAP-033 |
| Outbound HTTP | 2: OpenRouter assistant and licence check | `audit/platform.md` "Integrations" |
| AI requirements (AI) | 15 rows: 5 verified, 7 partial, 3 missing | AI-001..015 |

### 7. Deployment readiness

| Measure | Count | Source |
|---|---|---|
| Deployment requirements (DEP) | 16 rows: 0 verified, 4 unverified, 6 partial, 6 missing | DEP-001..016 |
| Operations rows ARC-013, ARC-015..025 | 12 rows: 0 verified, 3 unverified, 5 partial, 4 missing (PITR, error logging, HA, load tests) | `audit/foundation.csv` |
| Recorded restore drills | 1 on Windows: 3 December 2026, 24 MB demo data, RPO 28 s, RTO 15.2 s. 0 on Docker. | `docs/deployment/OPERATIONS.md` |
| Deployment shapes ever executed | 2 of 3 (local demo; Windows scripts without elevation). Docker never. | `12-deployment-strategy.md` |
| Signed installer, staging, CD | none | DEP-002, DEP-003 |

### 8. Onboarding readiness

| Measure | Count | Source |
|---|---|---|
| Onboarding rows DEP-006..012 | 7 rows: 2 unverified (imports, setup wizard), 2 partial (onboarding, user manuals), 3 missing (knowledge base, support process, SLAs) | `audit/foundation.csv` |
| CSV import kinds | 3 (items, partners, opening stock) | `audit/platform.md` "Integrations" |
| Interface languages | `en-LK` and `si-LK` for about 45 shell keys; business screens in English; no Tamil | `audit/commercial.md` finding 10 |
| Contextual help | partial (UX-024) | `audit/foundation.csv` |
| End-user manual per role | none | DEP-009 |

## How to update this document

- Update the phase and subphase rows when work starts, when it merges and when it is verified. Each update cites the
  commit, the slot and the test run (command, counts, log path).
- Re-count a domain's rows only from a re-audit of its CSV rows. Do not edit statuses by hand without evidence.
- When a P0 or P1 row reaches VERIFIED COMPLETE, name the test that proves it.

## EP-1a

Server-side read gating and cost-field visibility, built on branch `worktree-agent-a44784ae4577e5b96` (from
`phase1-ep1`). No migration, no `/api/state` range, no demo seed.

**Built**

- `platform.ReadAccess`: one table of who may read what. Every `GET` mapping under `/api` and every `/api/state`
  section has a role list taken from the pages in each role's navigation (`routes.tsx`) and the reads those pages
  make (checked with the web import graph); ADMIN reads everything except the operator console.
  `ReadAccessInterceptor` (order 0, after the entitlement and warehouse-scope interceptors) refuses a read outside the
  list, and any `GET` without a rule, with 403 `Your role cannot view this information`. `StateQuery` leaves out the
  sections of pages the role cannot open (`sales`, `purchases`, `mrp`, `boms`, `bomLines` stay as empty lists).
- `platform.FieldAccess` + `FieldAccessAdvice`: the proposed cost and value table (four groups: cost, stock value,
  purchase price, sales price). The advice removes those keys from every JSON response for roles outside the group;
  `MaintenanceQuery` omits the work-order journal and the history cost for those roles. The table is in
  `docs/FEATURES.md` (Role access matrix) and is **proposed, awaiting owner sign-off**.
- The assistant uses `ReadAccess` for its guides and analytics access and redacts its order and lot evidence through
  `FieldAccess`.
- The web hides a cost column or figure when the API leaves the field out (`lib/rows.ts` `shows`), on Inventory, the
  order detail, Quality, rework and NCR drawers, Work centers, Maintenance and Performance.

**Acceptance criteria and tests**

| Criterion | Test |
|---|---|
| 1. Generated test covers every GET mapping and fails without a rule | `ReadAccessDenyByDefaultTest.everyReadMappingHasARuleAndAdminReadsEverything`, `aReadWithoutARuleIsDeniedToEveryRoleAndNoRuleIsStale`, `everyRoleIsRefusedEveryReadItsPagesDoNotMake` (every role × every GET outside its pages answers 403 from the read table), `pageTableMatchesTheRoleAccessMatrix`, `everyStateSectionHasARule`, `stateOmitsSectionsOutsideEachRolesPages` |
| 2. OPERATOR and VIEWER get 403 on purchase invoices and orders | `RoleAccessMatrixTest.gatedReadsStayGatedForOtherRoles` (EP-1a rows), `CostFieldVisibilityTest.operatorAndViewerReceiveNoCostOrValueField` |
| 3. No cost or value field reaches a role outside the table | `CostFieldVisibilityTest` (both tests), `FieldAccessTest` (3), `NcrDispositionTest`, `WorkOrderLifecycleTest`; web `rows.test.ts`, `LotDrawer.test.tsx` |
| 4. Assistant question by VIEWER about purchase costs returns no cost figure | `AssistantIntegrationTest.viewerAskingAboutPurchaseAndStockCostsGetsNoCostFigure` |
| 5. Full API suite green | see the run below |

**Existing tests changed** (reads moved to a role whose pages make them; where the test was about access it also
asserts the new 403 or the omitted cost fields): `ItemMasterTest`, `PartnerManagementTest`, `MultiLevelBomTest`,
`MultiLevelMrpTest`, `WorkOrderLifecycleTest`, `LicenceLifecycleTest`, `OeeCalculationTest`, `OeeSnapshotTest`,
`PurchaseOrderDocumentsTest`, `SupplierInvoiceTest`, `SupplierReturnTest`, `NcrDispositionTest`,
`CalendarServiceTest`, `RoutingTest`, `SkillTest`, `CustomerReturnsTest`, `SalesDocumentsTest`,
`TaxEstimateAndAccessTest`; web `LotDrawer.test.tsx` (the ADMIN fixture now carries the cost fields the API sends).

**Runs** (logs in the agent scratchpad, `ep1a-*.log`): `npm run test:api` 650 tests, 0 failures, 0 errors, 1 skipped (Windows-only `WindowsScriptsTest`), baseline 638; `npm run test -w apps/erp-web` 187 passed (35 files), baseline 183; `spotless:check`, `npm run typecheck`, `format:check` and `npm run build` (no chunk-size warning) pass. The first full run, before the existing tests were moved, had 26 failures and 6 errors in the 18 classes listed above, all reads by roles that no longer have the page or the cost fields.

**Open**

- The cost and value table awaits the owner's sign-off, including the WAREHOUSE exceptions and the decision point for
  QUALITY, OPERATOR and MAINTENANCE (they enter labour but no longer see its cost).
- A record (non-Map) response body is not walked by the redaction; every current endpoint returns Maps.
- EP-1b to EP-1d add `GET` endpoints: each needs a rule in `ReadAccess.RULES` at merge, or the generated test fails.

**Integration with EP-1b, EP-1c and EP-1d** (merge of `phase1-ep1` at `f55ca00`): new read rules
`/api/sales/credit/customers/*` (Receivables roles: the statement's credit panel) and `/api/sales/credit-policy`
(ADMIN: Administration → Approval policies); `/api/admin/security-events` falls under `/api/admin/**` (ADMIN). No new
`/api/state` keys. Customer credit (`credit_limit`, a sales order's credit exposure, receivables, open orders and
limit) joins the sales price group. `CreditControlTest` now reads the policy as ADMIN and asserts 403 for SALES;
`RoleAccessMatrixTest` lists the two Administration reads. Integrated run: `npm run test:api` 701 tests, 0 failures,
0 errors, 1 skipped (Windows-only); web 198 passed (37 files); `spotless:check`, `typecheck`, `format:check` and
`build` (no chunk-size warning) pass.

## EP-1b progress — audit trail, sign-in protection and error logging

**Status: built on branch `worktree-agent-acb9a30f6d1e1f3e5` (from `phase1-ep1` at `2f78111`), not merged.** Slot
V68 (`V68__enterprise_audit_signin.sql`). The `/api/state` range 7800–7899 and the demo seed `ORDER + 680` were not
needed. The lead updates the tracker row above when merging.

| Acceptance criterion | Built | Proving tests |
|---|---|---|
| 1. Every 5xx has a log line whose id equals the response header and the ProblemDetail | `RequestCorrelation` filter (valid inbound `X-Request-Id` or a UUID, MDC `requestId`, response header). `ApiErrors` adds `requestId` to every ProblemDetail, logs every 5xx once at ERROR with the stack trace, and turns any unexpected exception into a generic 500. Filter-level failures are also answered 500 with the id. Log pattern `[%X{requestId}]` | `RequestCorrelationTest` (4): forced database 500, unexpected exception with an inbound id, failure outside the controllers, inbound id rules and `requestId` on 404/409 |
| 2. New audit rows carry `actor_id`; sensitive actions have before/after | `Store.audit` (signature unchanged) records actor id and email, request id, client address and user agent. New overloads add the entity type and id, and before/after values. Used for partner create and update (credit limit), user create, update (name and role), deactivate, reactivate, password reset and two-step reset, approval policies, and period close and reopen | `AuditTrailTest.newRowsRecordTheActorIdEmailRequestIdClientAddressAndUserAgent`, `aRenameDoesNotChangeWhoDidWhat`, `sensitiveChangesRecordTheirBeforeAndAfterValues` |
| 3. Old audit rows display unchanged | New columns nullable. Document activity feeds select the pre-V68 columns only | `AuditTrailTest.oldRowsDisplayUnchangedAndDocumentFeedsDoNotExposeTheRequestContext` |
| 4. Per-IP limit uses the client behind a trusted proxy only | `TrustedProxies` (`TRUSTED_PROXIES`, default loopback; the Docker stack adds its private ranges) walks `X-Forwarded-For` right to left | `TrustedProxiesTest` (3); `SignInProtectionTest.clientsBehindTheTrustedProxyAreLimitedSeparatelyAndSpoofedHeadersAreIgnored` |
| 5. Per-account lockout survives a restart | `sign_in_attempts` and `sign_in_lockouts` in the database. After 5 failures within 15 minutes from any address, the account is locked for 15 minutes (429 `ACCOUNT_LOCKED`, `Retry-After`). It unlocks by time. Unknown names lock the same way | `SignInProtectionTest.oneAccountIsLockedAfterFiveFailuresFromAnyAddressAndUnlocksByItself` (a fresh `SignInProtection` still refuses), `aCorrectPasswordClearsEarlierFailures`, `namesThatMatchNoAccountLockTheSameWaySoTheAnswerRevealsNothing`; `PasswordAttemptLimitTest.wrongCurrentPasswordsDoNotCountTowardsTheSignInLockout` |
| 6. Sign-in failures listed for ADMIN with time, account, IP and result | `security_events` (append-only); `GET /api/admin/security-events`; Administration → Sign-in activity | `SignInProtectionTest.administratorsListTheirWorkspacesSignInsWithTimeAccountAddressAndResult`, `wrongTwoStepCodesAreRecordedThoughTheCodeCheckRollsBack`; `features/admin/security.test.ts` (6) |

Requirement rows addressed (to be re-audited at merge): ARC-022 (logging and correlation id; JSON logs and a log
collector are not done), SEC-018 and SEC-051 (proxy-aware per-address limit and a per-account lockout; the per-address
limit is still in memory per process), SEC-057, SEC-061, SEC-062, SEC-064, SEC-066, and toward SEC-023 (failures and
lockouts recorded and listed; no alerting).

Test runs (11 December 2026, macOS, embedded PostgreSQL):

| Gate | Result |
|---|---|
| `node scripts/maven.mjs -q -f services/erp-api/pom.xml spotless:check` | pass |
| `npm run typecheck` | pass |
| `npm run format:check -w apps/erp-web` | pass |
| `npm run test -w apps/erp-web` | 35 files, 189 passed (baseline 183; +6) |
| `npm run build` | pass, no chunk-size warning |
| `npm run test:api` | 656 run, 0 failures, 0 errors, 1 skipped (Windows-only `WindowsScriptsTest`); baseline 638; +18. Log `/private/tmp/claude-501/s/040160120203/scratchpad/ep1b-api.log` |

Limits: the per-address sign-in limit and the two-step code limit stay in memory per process. Operator (platform
console) sign-in events are recorded but not yet listed. There is no alerting on lockouts and no JSON log format. An
administrator cannot unlock an account from the screen; it unlocks by time, or through the SQL in
`docs/deployment/OPERATIONS.md`.

## EP-1c

Ledger, period-close and credit controls (spec `09-development-roadmap.md` "EP-1c"), migration V69, built on branch
`worktree-agent-a0d4ecb2fe58c5bbc` from `phase1-ep1`; not merged, not browser-verified. The smallest change that meets
the acceptance criteria: no new state key, demo seed or approval-policy document type.

| Criterion | Built | Tests |
|---|---|---|
| 1. Manual reversal of a document-owned entry returns 409 naming the document; the document's own reversal still works | `accounting.EntryOwner` (links through `entry_id` / `reversal_entry_id`, then every `SYSTEM` entry, named from its reference); `ReversalService` 409 with `owner`; `AccountingQuery.entry` `owner`, `can_reverse` false; entry dialog note | `ReversalTest` (changed), `receivables.DocumentEntryReversalTest` (dispatch, invoice, receipt, receipt reversal), `payables.DocumentEntryReversalPayablesTest` (GRN, supplier invoice, supplier payment), `sales.OperationalEntryReversalTest` (MO issue, stock posting) |
| 2. No close while a blocking check fails, unless an independent approver records an override with a reason | `period_close_overrides`; `admin.PeriodCloseGuard` in `PeriodService.close`, implemented by `accounting.PeriodCloseOverrides` (request, approve by a different FINANCE/ADMIN user, used by the close, cancelled by a clean close); checklist close waives covered checks; Period close tab section | `PeriodCloseChecklistTest.theAdministrationCloseRunsTheChecklistGateAndFreezesTheChecklistToo` (changed), `PeriodCloseOverrideTest` (2) |
| 3. Under BLOCK, confirm, legacy sale and dispatch over the limit return 409; WARN unchanged | `sales_credit_settings`, `sales.CreditControl` inside `SalesService.confirm`, `sale`, dispatch; customer row locked | `CreditControlTest` (WARN, policy roles, BLOCK_CONFIRM, BLOCK_DISPATCH and overrides, concurrent confirmations) |
| 4. Dunning hold counts as over limit under BLOCK | exposure reads `dunning_holds` | `CreditControlTest.aDunningCreditHoldCountsAsOverTheLimit` |
| 5. Only FINANCE and ADMIN change a credit limit; audit shows old and new | `PartnerService` / `CatalogService` 403 for other roles; `POST /partners/{id}/credit-limit` (`CREDIT_LIMIT_CHANGED`); partner forms hide the field | `PartnerManagementTest` (3 changed, 1 new), `features/partners/forms.test.ts` |
| 6. Existing finance and sales suites stay green apart from the listed changes | — | full suite 651 tests, 0 failures, 1 Windows-only skip; web 188 passed (35 files) |

Run: `npm run test:api` (log `/private/tmp/claude-501/s/040160120203/scratchpad/ep1c-api.log`), `npm run test -w
apps/erp-web`, typecheck, format checks and build. Known limits: the override covers check codes, not amounts; the
admin close path does not require the sign-off tasks (it never did); the legacy single-item sale cannot be overridden.

## EP-1d

Recall containment, BOM maker-checker and count variance. Slot V70 (`V70__recall_holds_bom_maker_checker.sql`); no
`/api/state` key and no demo-seed offset used. Branch `worktree-agent-a4ffa3d0c02544c6f` (from `phase1-ep1` at
`2f78111`). Status: **built on branch, awaiting the lead's merge and browser QA**.

| Acceptance criterion (roadmap 09, EP-1d) | Built | Proof |
|---|---|---|
| 1. No lot of a contained recall is released, reserved, issued, transferred or dispatched until the recall dispositions it | `recall_holds` row per affected lot (any status) at containment, backfilled for contained recalls; `active_recall_hold()` checked by QC pass, NCR settle, rework, FIFO reserve, issue, transfer create/post and dispatch; `POST /recalls/{id}/lots/{lotId}/release` with a note | `RecallHoldTest` (7 cases), `RecallHoldMigrationTest` |
| 2. Close needs every affected lot with stock dispositioned, else the second-person override | `unsettledLots` counts lots in stock with an active hold; close ends the remaining holds | `RecallHoldTest.closingNeedsADispositionOfEveryAffectedLotIncludingOnesAlreadyHeld`, `…anOverrideCloseEndsTheHolds…`; `RecallTest` (unchanged cases green) |
| 3. BOM approval by the creator or last editor refused at service and DB level | `boms.created_by/updated_by/approved_by/approved_at`, `CHECK boms_independent_approver`, demo seed approves as a different user | `BomMakerCheckerTest` (6 cases) |
| 4. Count variance = counted − ledger quantity at `counted_at`; existing count tests green | `CountService.post` and the review read use the ledger sum up to `counted_at` | `CountVarianceAtCountTimeTest` (5 cases), `TransferAndCountTest` (10, unchanged) |
| 5. `RecallTest` line 74 updated | the skipped lot now asserts a standing recall hold | `RecallTest.opensFromARawLotAndContainsThroughRecallNcrs` |

Gates run on 11 December 2026: `spotless:check` pass; `npm run typecheck` pass; web `format:check` pass; web tests
183 passed (34 files); `npm run build` pass, no chunk-size warning; `npm run test:api` **657 tests, 0 failures,
0 errors, 1 skipped** (baseline 638 + 19 new).

Open limitations: lots created after containment (output of orders that consumed affected lots earlier, customer
returns of earlier deliveries) are not added to the recall; spare-part issues, MRP availability and the dispatch lot
picker still read lot status only (dispatch itself refuses); BOMs approved before V70 keep no names, and pre-V70
drafts without a unique audit author can be approved by anyone; `updated_by` is not backfilled.
