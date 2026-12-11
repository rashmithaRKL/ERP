# 09 — Enterprise development roadmap (EP-0 to EP-13)

**Summary.** This is the agreed order of work for the enterprise upgrade. EP-0 is the Phase 0 audit, which is done
and waits for the owner's approval. EP-1 is the first proposed implementation phase. It adds no new module. It addresses
12 of the 15 open P0 requirement rows: server-side read gating, ledger and period-close controls, credit control,
recall containment, the audit trail, sign-in protection and error logging. 9 of those 12 can close in full. SEC-047
keeps its ADMIN-bypass part for EP-3, FIN-041 its database-level duplicate key for EP-5, and TST-005 its record-level
permission tests for EP-2 and EP-3. The other 3 open P0 rows
(SEC-001, SEC-002, SEC-008) need the configurable role model in EP-3. EP-2 to EP-13 then add the organization model, roles and
segregation of duties, workflow, finance, warehouse, procurement, manufacturing, CRM, HR, documents and portals,
reporting and localization, and integration and operations. Each phase maps its audit requirement rows, its
dependencies, its subphases from the audit files, its size, whether it needs a migration, testable acceptance
criteria and external blockers. Sources: `audit/platform.md`, `audit/finance.md`, `audit/supply.md`,
`audit/manufacturing.md`, `audit/commercial.md`, `audit/foundation.md` and their `.csv` files (766 requirement rows).
Counts use the lead's reconciled `REQUIREMENTS.csv`: six contradictory rows were set to PARTIALLY IMPLEMENTED, and two
of them (MAP-018, TST-005) were raised to P0. Nothing here is approved to build until the owner approves EP-1.

## How to read this roadmap

- **Requirement ids** come from the audit CSVs. Each open row (status PARTIALLY IMPLEMENTED, MISSING, IMPLEMENTED
  UNVERIFIED, BLOCKED or BROKEN) has one primary phase. That phase is where the row can reach VERIFIED COMPLETE.
  Other phases may touch the row too. VERIFIED COMPLETE rows are not listed. The exception is a VERIFIED COMPLETE
  row with a known defect that a phase fixes; it is marked `(VC)`. The full assignment is in the appendix.
- **Subphase codes** are the audit files' own proposals:
  - `PL-*` from `audit/platform.md`;
  - `FIN-A..K` from `audit/finance.md`;
  - `SUP-*` from `audit/supply.md`;
  - `MFG-A..J` from `audit/manufacturing.md`;
  - `C1..C13` from `audit/commercial.md`;
  - `F-*` from `audit/foundation.md`.
- **Size** uses the audits' scale: S, M, L, XL. One agent can take an S or M subphase. An L subphase is one agent at
  the top of its range. An XL subphase must be split before launch.
- **Migration** means a new Flyway version is needed (see `11-migration-strategy.md`).
- **Verification limit.** The auditors read code and test names. Only the foundation auditor ran tests. A status of
  VERIFIED COMPLETE means a named test exercises the behaviour, and the full suite passed at `ce51523`.

## Migration slots: read before any phase starts

`AGENTS.md` ("Current claims") and the slot table in `services/erp-api/README.md` say:

| Slots | Owner | State on main (8 December 2026) |
|---|---|---|
| V49–V51 | Claude Code lead session | reserved. Year-end close, bank reconciliation, costing variances. No migration file on main. |
| V52–V54 | Claude Code lead session | reserved. HR basics, industry starter packages, subscription billing. No migration file on main. |
| V55–V58 | Claude Code lead session | listed as "planned after V52–V54" in `AGENTS.md`. They cover field-level cost visibility, background exports and cursor paging at scale, multi-currency and an integration pass. These are not rows in the README table. |
| V59–V67 | Codex | delivered. None of them has a migration. |

Migrations on main stop at `V48__payables_settlement.sql`. The highest row in the slot table is V67. So the next free
number is **V68**.

Rules for every phase:

1. Do not build or reuse V49–V54. Another Claude session owns them.
2. Treat V55–V58 as claimed. **Coordination is needed**, because their scope overlaps four enterprise phases:

   | Slot | Claimed scope | Overlaps |
   |---|---|---|
   | V55 | field-level cost visibility by role | EP-1a (cost fields), EP-3 (field permissions) |
   | V56 | background exports and cursor paging at scale | EP-1e (paged pickers), EP-12 (exports) |
   | V57 | multi-currency | EP-5 (FIN-I) |
   | V58 | integration pass | EP-13 (PL-10) |

   The owner and the lead session must agree who builds each overlapping item before the affected subphase starts.
3. Before writing code, reserve the next free slot on `main`. Add the slot-table row, commit that row alone and push
   it (the user pushes). Follow `AGENTS.md` "Claiming work".
4. Flyway runs with `outOfOrder=false`. A V68 that reaches main before V49–V58 forces the owners of those slots to
   renumber above it. Agree the merge order with the lead session first. See `11-migration-strategy.md`.

## Dependency diagram

```mermaid
flowchart TD
  EP0["EP-0 Phase 0 audit (done, awaiting approval)"]
  EP1["EP-1 Integrity and access hardening"]
  EP2["EP-2 Organization model"]
  EP3["EP-3 Configurable roles and SoD"]
  EP4["EP-4 Workflow engine and notifications"]
  EP5["EP-5 Finance completion"]
  EP6["EP-6 Warehouse management"]
  EP7["EP-7 Procurement"]
  EP8["EP-8 Manufacturing, planning, MES, quality"]
  EP9["EP-9 CRM and pricing"]
  EP10["EP-10 HR and payroll"]
  EP11["EP-11 Documents and portals"]
  EP12["EP-12 Reporting, BI, localization"]
  EP13["EP-13 Integration and operations"]
  LEAD["Lead session slots V49–V58"]

  EP0 --> EP1
  EP1 --> EP2
  EP1 --> EP3
  EP2 --> EP3
  EP3 --> EP4
  EP1 --> EP4
  EP2 --> EP5
  LEAD -.-> EP5
  EP2 --> EP6
  EP4 --> EP7
  EP5 --> EP7
  EP1 --> EP8
  EP4 --> EP8
  EP5 --> EP8
  EP2 --> EP9
  EP4 --> EP9
  EP2 --> EP10
  EP4 --> EP10
  LEAD -.-> EP10
  EP3 --> EP11
  EP4 --> EP11
  EP9 --> EP11
  EP2 --> EP12
  EP4 --> EP12
  EP5 --> EP12
  EP3 --> EP13
  EP4 --> EP13
```

The CI and observability parts of EP-13 (F-0a remainder, F-0b) depend on nothing. The owner may pull them forward
beside any phase.

## Phase summary

Counts are open requirement rows by primary phase (appendix). P0 and P1 are the audit priorities.

| Phase | Objective | Open rows | Open P0 / P1 | Depends on | Size | Migration |
|---|---|---|---|---|---|---|
| EP-0 | Phase 0 audit | — | — | — | done | N |
| EP-1 | Integrity and access hardening | 27 (+2 VC with defects) | 12 / 14 | EP-0 approval | L (5 × S–L subphases) | Y |
| EP-2 | Organization model | 24 | 0 / 12 | EP-1 | XL | Y |
| EP-3 | Configurable roles and SoD | 30 | 3 / 7 | EP-1, EP-2 | XL | Y |
| EP-4 | Workflow engine and notifications | 17 | 0 / 10 | EP-1, EP-3 | L | Y |
| EP-5 | Finance completion | 42 | 0 / 15 | EP-2, lead V49–V51 | XL | Y |
| EP-6 | Warehouse management | 38 | 0 / 7 | EP-2 | XL | Y |
| EP-7 | Procurement | 19 | 0 / 5 | EP-4, EP-5 | L | Y |
| EP-8 | Manufacturing, planning, MES, quality | 92 | 0 / 9 | EP-1, EP-4, EP-5 | XL | Y |
| EP-9 | CRM and pricing | 22 | 0 / 4 | EP-2, EP-4 | XL | Y |
| EP-10 | HR and payroll | 38 | 0 / 0 | EP-2, EP-4, lead V52 | XL | Y |
| EP-11 | Documents and portals | 31 | 0 / 6 | EP-3, EP-4, EP-9 | XL | Y |
| EP-12 | Reporting, BI, localization | 63 | 0 / 4 | EP-2, EP-4, EP-5 | XL | Y (small) |
| EP-13 | Integration and operations | 84 | 0 / 19 | EP-3, EP-4 (CI part: none) | XL | Y |
| Deferred | Projects/service (P15), logistics beyond delivery documents (P16) | 24 | 0 / 0 | after EP-13 | — | — |

Total open rows: 551 of 766. The other 215 rows are 211 VERIFIED COMPLETE and 4 NOT APPLICABLE.

---

## EP-0 — Phase 0 audit

- **Objective.** Measure the system against the master prompt before changing it.
- **Covers.** All 766 rows in the six audit CSVs, and the 199-row file register `audit/coverage.csv`.
- **State.** Done, waiting for the owner's approval. See `14-implementation-progress.md`.
- **Acceptance criteria.**
  1. Each of the six domains has a findings file and a requirement CSV.
  2. Every requirement row has a status and evidence, or an explicit absence check.
  3. A baseline test run is recorded with exact commands and counts (`16-regression-test-results.md`).
  4. The roadmap, testing, migration, deployment, risk and readiness documents (09–17) cite the audit.
  5. The owner approves EP-1 or changes its scope in writing.
- **External blockers.** None.

---

## EP-1 — Integrity and access hardening (first proposed implementation phase)

**Objective.** Close the control gaps that let data leak or let the books and stock drift. Use the existing nine
roles and the existing modules, with no new module. Every change is additive. Today's behaviour stays the default
wherever a tenant setting is introduced. The exceptions are changes the owner approves as intended: SALES loses the
right to edit credit limits, manual GL reversal of document entries is refused, and period close requires the
checklist.

**Requirement ids (primary).** SEC-017, SEC-018, SEC-047, SEC-050, SEC-051, SEC-057, SEC-061, SEC-062, SEC-064,
SEC-066, AI-001, FIN-006, FIN-030, FIN-041, MFG-003, QMS-015, CRM-022, CRM-023, CRM-024, ARC-011, ARC-022, UX-011,
UX-012, TST-005, TST-018, TST-020 (its close-bypass part; year-end stays with V49), MAP-018. Two VERIFIED COMPLETE
rows have defects that EP-1 fixes: FIN-031 (reaches document-owned entries) and WMS-019 (variance at posting time).
**Partly advanced, finished later:** SEC-004 (cost fields only; EP-3), SEC-008 (BOM only; EP-3), SEC-023 (sign-in
failures recorded; alerting in EP-13), PLM-008 (BOM approver; ECO in EP-8).

**Audit subphases mapped in.**

| Audit subphase | Part taken into EP-1 | Remainder goes to |
|---|---|---|
| PL-1 Access-control hardening | all | — |
| PL-3 Audit trail v2 and security events | actor id, entity, before/after on sensitive changes, request id, IP, user agent, sign-in events | TRUNCATE guard, hash chain, non-owner runtime role: EP-3 |
| FIN-A Ledger control hardening | F1 (reversal of document entries), F2 (close bypass) | F3 approvals: EP-4. F9 line-insert trigger: EP-5 |
| MFG-A Recall and quality hold integrity | F1 recall hold | F6 negative tests, F12 found stock in QC: EP-8 |
| MFG-B Engineering approval parity | F2 maker-checker | F10 current pointer, effectivity, OBSOLETE; F15: EP-8 |
| C1 Credit control | all | — |
| SUP-1 Count and dispatch hardening | F6 count variance; F10 credit hold (with C1) | F11 supplier lot: EP-6. F16 numbering: EP-2 |
| F-0a Observability baseline | 5xx logging and correlation id | Actuator, metrics, health split, HEALTHCHECK: EP-13 |
| F-1 Bounded reads and pickers | truncation flag, paged pickers | remaining client-side sort and page on other tables: EP-12 |

**Depends on.** Owner approval of EP-0. Coordination with the lead session. `AGENTS.md` lists `platform`,
`reporting`, `accounting` and `RoleAccessMatrixTest` as files that session edits heavily for V49–V54. V55 (cost
visibility) and V56 (cursor paging at scale) overlap EP-1a and EP-1e.

**Size.** L overall, in five subphases sized for one agent each. At most three agents run at once (playbook
section 4).

**Migration.** Yes, for EP-1b, EP-1c and EP-1d (three slots, reserved on main first). EP-1a and EP-1e need none.

### EP-1 subphases

Recommended order: **EP-1b first** (it provides the request id and the audit fields the others use). Then **EP-1a,
EP-1c and EP-1d in parallel**. Then **EP-1e** after EP-1a, because both edit the `*StateSections` files.

#### EP-1a — Server-side read gating and cost-field visibility

- **Closes.** Platform F1 and F2, manufacturing F14 (trace reads). Rows SEC-017, SEC-047, SEC-050, AI-001, TST-005
  (deny-by-default and cost-field tests; record-level tests stay for EP-2 and EP-3); cost-field part of SEC-004.
- **What.**
  - Give every read endpoint and every `/api/state` section an explicit role allow-list, matching the pages each role
    can open today. Query services such as `ProcurementQuery`, `InventoryQuery`, `SalesQuery`, `ItemQuery`,
    `MaintenanceQuery`, `NcrQuery`, `RecallQuery`, `ManufacturingQuery` and `RoutingQuery` have zero `allow()` calls
    today. `EntitlementInterceptor` checks plan modules, not roles.
  - Remove cost and value fields for roles that must not see them: `lots.unit_cost` and `value_amount`, PO `total`,
    `bomCosts`, item costs. The owner signs off the role-by-field table first.
  - The assistant (`AssistantEvidence`) inherits the gating, because it reads through the same Actor.
- **Files likely touched.** `platform/Actor.java` (a read-permission helper), the `*Query.java` read services in
  `catalog`, `inventory`, `procurement`, `sales`, `maintenance`, `quality`, `traceability`, `manufacturing` and
  `routing`; `reporting/StateQuery.java` and the `*StateSections.java` registrations (`visibleToRoles`) in
  `reporting`, `catalog`, `procurement` and `manufacturing`; `traceability/TraceController.java`. Web: only where a
  page relied on a field that is now absent.
- **Tests to add.**
  - A generated deny-by-default test. For every role and every read endpoint behind a page the role cannot see,
    assert 403. Build it from the controller mappings, so a new endpoint without a rule fails the test.
  - Assert that `/api/state` omits restricted sections per role.
  - Assert that OPERATOR and VIEWER responses for state, items, lots and purchases carry no cost or value field.
  - Keep `RoleAccessMatrixTest` green.
- **Acceptance criteria.**
  1. The generated test covers every `GET` mapping and fails when a mapping has no rule.
  2. OPERATOR and VIEWER get 403 on `/api/purchases/invoices` and `/api/purchases/orders`.
  3. No cost or value field reaches a role outside the approved table, in any list, detail, export or state section.
  4. An assistant question by VIEWER about purchase costs returns no cost figure.
  5. The full API suite stays green.
- **Size.** L. **Migration.** N.
- **Rollback.** Revert the merge commit. There is no schema change. To relax one role, change the allow-list in code.

#### EP-1b — Audit trail, sign-in protection and error logging

- **Closes.** Platform F3, F5 and F8 (part); foundation F1. Rows SEC-018, SEC-051, SEC-057, SEC-061, SEC-062,
  SEC-064, SEC-066, ARC-022; sign-in failures toward SEC-023.
- **What.**
  - A request filter assigns a correlation id (or accepts a valid inbound `X-Request-Id`). It puts the id in the
    logging context and returns it in a response header.
  - `ApiErrors` logs every 5xx at ERROR, with the stack trace and the id, and puts the id in the ProblemDetail.
  - `Store.audit` records `actor_id`, `actor_email`, `entity_type`, `entity_id`, `request_id`, IP and user agent.
    Old rows keep the display name. Sensitive changes also record a `changes` before/after document: credit limit,
    role, approval policy, user activation and period actions.
  - Trust `X-Forwarded-For` only from the configured proxy. Add a per-account sliding-window lockout backed by the
    database, and keep the per-IP limit.
  - Record sign-in success, failure, MFA failure and lockout as security events.
- **Files likely touched.** `platform/Store.java` (`audit`), `platform/ApiErrors.java`, a new request-id filter in
  `platform`, `platform/LoginRateLimit.java`, `platform/SecurityConfig.java`, `platform/AuthController.java`,
  `admin/AuditQuery.java` (new columns in the audit view and export), `application.yml` (forward-header strategy and
  a logging pattern), `infrastructure/docker/nginx.conf` (check only). Web: `features/audit/*` to show actor and
  entity.
- **Tests to add.**
  - A forced 500 produces one ERROR log line that carries the id returned to the client.
  - New audit rows carry `actor_id` and `request_id`. A user rename does not change attribution.
  - Two clients behind the proxy are limited separately. One account is throttled after N failures from any IP.
  - Failures and lockouts appear in the security event list.
  - Extend `AuditTrailTest` and `PasswordAttemptLimitTest`.
- **Acceptance criteria.**
  1. Every 5xx has a server log line with a correlation id equal to the response header and ProblemDetail.
  2. Every new `audit_events` row has `actor_id`. Rows of the listed sensitive actions have a before/after document.
  3. Old audit rows still display unchanged.
  4. The per-IP limit uses the client address behind the trusted proxy only. A spoofed header from an untrusted
     address is ignored.
  5. The per-account lockout survives an API restart, because it is stored in the database.
  6. Sign-in failures are listed for ADMIN with time, account, IP and result.
- **Size.** M–L. **Migration.** Y (columns on `audit_events`; a security events table; a sign-in attempts table).
- **Rollback.** Revert the merge commit. The new columns are nullable, and the new tables are unused by older code.
  The forward-header setting is configuration and can be switched off.

#### EP-1c — Ledger, period-close and credit controls

- **Closes.** Finance F1 and F2; commercial findings 1, 2 and 3; supply F10. Rows FIN-006, FIN-030, FIN-041, FIN-031
  (VC), CRM-022, CRM-023, CRM-024, TST-020 (close-bypass part).
- **What.**
  - `ReversalService` refuses an entry that a document references by `entry_id` or `reversal_entry_id`, or that
    carries an operational source. The response names the owning document, so the user reverses through it.
    `AccountingQuery` stops offering `can_reverse` for such entries.
  - `PeriodService.close` runs the V28 checklist. It refuses while a blocking check fails, unless an override is
    recorded with a reason, the failing checks and an approver other than the requester.
  - A tenant credit policy: `WARN` (default, today's behaviour), `BLOCK_CONFIRM` or `BLOCK_DISPATCH`. It is applied
    at confirm, at the legacy `POST /api/sales` and at dispatch. Exposure is open AR plus confirmed, undelivered order
    value. The customer row is locked to serialize concurrent confirmations. The dunning hold counts as over limit.
    FINANCE or ADMIN may override with a reason, and the override is audited.
  - Only FINANCE and ADMIN may change `partners.credit_limit`. The before and after values are audited through
    EP-1b.
- **Files likely touched.** `accounting/ReversalService.java`, `accounting/AccountingQuery.java`,
  `admin/PeriodService.java`, `accounting/PeriodCloseService.java`, `accounting/PeriodCloseQuery.java`,
  `sales/SalesService.java` (confirm, legacy sale, dispatch, `creditWarnings`), `catalog/PartnerService.java`,
  `catalog/CatalogService.java`, the dunning hold function (read only). Web: `features/accounting/JournalDrawer.tsx`
  (reverse action), the period close screen, `features/sales/*` (block message, override dialog),
  `features/partners/*` (credit limit read-only for SALES).
- **Tests to add.**
  - Reversing a customer invoice, receipt, supplier payment, GRN, dispatch or MO entry returns 409 naming the
    document.
  - Admin close with a failing check returns 409. With an approved override, it closes and records the failing
    checks.
  - BLOCK refuses confirm, legacy sale and dispatch over the limit. Two concurrent confirmations cannot together
    exceed the limit.
  - SALES gets 403 when changing a credit limit.
- **Tests that change on purpose** (owner to confirm):
  - `ReversalTest` lines 18–22 assert that SYSTEM entries are reversible.
  - `PeriodCloseChecklistTest.theExistingClosePathIsUnchangedAndFreezesTheChecklistToo` asserts the bypass.
  - `PartnerManagementTest` cases where SALES edits a credit limit.
  - `SalesDocumentsTest#confirmationWarnsWhenTheCreditLimitIsExceeded` stays valid under the WARN default.
- **Acceptance criteria.**
  1. A manual reversal of any document-owned entry returns 409 and names the document. The document's own reversal
     still works.
  2. A period cannot be closed while a blocking check fails, unless an independent approver records an override with
     a reason.
  3. Under BLOCK, confirm, legacy sale and dispatch over the limit return 409. Under WARN, behaviour is identical to
     today.
  4. A customer on dunning hold is treated as over limit under BLOCK.
  5. Only FINANCE and ADMIN can change a credit limit, and the audit shows old and new values.
  6. The existing finance and sales suites stay green, apart from the listed intended changes.
- **Size.** L. **Migration.** Y (a credit-policy setting per tenant; credit override records; period-close override
  records).
- **Rollback.** Revert the merge commit. The new tables and columns are unused by older code. Credit blocking can be
  switched off per tenant by setting `WARN`. Operational fallback for the strict close: approve an override.

#### EP-1d — Recall containment, BOM maker-checker and count variance

- **Closes.** Manufacturing F1 and F2; supply F6. Rows QMS-015, MAP-018, TST-018, MFG-003, WMS-019 (VC); BOM part of SEC-008 and
  PLM-008.
- **What.**
  - Add a recall hold that does not depend on `lots.status`, for example `recall_lots` with `hold_active`. Today
    `RecallService.java:188-195` classifies lots as ALREADY_HELD, AWAITING_INSPECTION or UNDER_NCR without holding
    them. Containment ties every affected lot with stock to the recall.
  - `QualityService.inspect`, `QualityRules.settleLot`, MO reservation and issue, transfer and dispatch refuse a lot
    with an active recall hold.
  - Recall close requires a disposition of every affected lot with stock, or the existing second-person override.
  - Add `created_by`, `approved_by` and `approved_at` to `boms`. The approver must differ from the creator and the
    last editor, ADMIN included, with a DB `CHECK` when both are set.
  - The demo seed approves BOMs with a raw UPDATE (`demo/DemoSeed.java:96-97`). Give it a distinct approver.
  - Count posting computes each line's variance against the ledger quantity as of `counted_at`. Movements after
    entry no longer create phantom variance.
- **Files likely touched.** `traceability/RecallService.java`, `quality/QualityService.java`,
  `quality/QualityRules.java`, `quality/NcrService.java`, `manufacturing/ManufacturingService.java` (reserve and
  issue checks), `inventory/TransferService.java`, `sales/SalesService.java` (dispatch check, one line; coordinate
  with EP-1c), `catalog/CatalogService.java` (`approveBom`), `catalog/BomService.java`, `inventory/CountService.java`,
  `demo/DemoSeed.java`. Web: `features/traceability/*` (held lots), `features/boms/*` (approver shown; self-approve
  disabled).
- **Tests to add.**
  - A recall-affected lot awaiting inspection stays blocked after a PASSED inspection.
  - Disposition of a pre-existing NCR does not release a lot under a contained recall.
  - Reserve, transfer and dispatch refuse recall-held lots. Close requires every affected lot with stock to be
    dispositioned.
  - The creator of a BOM, including ADMIN, gets 409 on approve.
  - Counted 100, then 30 issued, then posted: no +30 phantom variance.
- **Acceptance criteria.**
  1. No lot linked to a contained recall can be released, reserved, issued, transferred or dispatched until the
     recall dispositions it.
  2. A recall cannot close while an affected lot with stock is undispositioned, except by the existing second-person
     override.
  3. BOM approval by the creator or last editor is refused at service and DB level.
  4. Count variance equals counted minus the ledger quantity at `counted_at`. The existing count tests stay green.
  5. `RecallTest` line 74 is updated: the skip is replaced by a recall hold.
- **Size.** L. **Migration.** Y (`recall_lots` or equivalent; BOM approval columns with a backfill of `created_by`
  from the audit log where known, otherwise null).
- **Rollback.** Revert the merge commit. The recall hold table becomes unused. The BOM `CHECK` applies only when both
  columns are set, so older code that does not set them is unaffected.

#### EP-1e — Bounded reads: truncation flag and paged pickers

- **Closes.** Foundation F2. Rows ARC-011, UX-011, UX-012.
- **What.**
  - Capped `/api/state` sections report `truncated: true` when they hit the 250-row cap. Affected: partners, items,
    BOMs, lots, sales orders, POs, MOs, inspections.
  - Add server-side search endpoints for partners and items, which the pickers need most (keyset-paged and
    tenant-scoped, under EP-1a read rules).
  - A shared picker component replaces the pickers built from `state.partners` and `state.items`. The audit counts
    about 21 call sites. High-volume tables move to `useCursorPage`.
- **Files likely touched.** `catalog/CatalogStateSections.java`, `reporting/InventoryStateSections.java`,
  `sales/SalesStateSections.java`, `manufacturing/ManufacturingStateSections.java`,
  `procurement/ProcurementStateSections.java`, `quality/QualityStateSections.java`, `catalog/ItemQuery.java` and a
  partner query (search). Web: `features/lists/cursorPage.tsx`, `components/Table.tsx`, a new picker component, and
  the forms in `sales`, `purchasing`, `manufacturing`, `receivables` and `payables` that pick partners or items.
- **Tests to add.**
  - Extend `PagedListsTest`: a section past the cap reports `truncated`.
  - Partner no. 300 is found by search.
  - A vitest for the picker: it debounces, pages and shows an empty state.
- **Acceptance criteria.**
  1. No capped section is silently truncated.
  2. With 1,000 partners, partner no. 300 can be picked in every sales, purchasing and finance form.
  3. Sorting a migrated table over 1,000 rows is correct, because it is done by the server.
  4. Response time of `/api/state` does not grow with the new flags (measured before and after on the test data).
- **Size.** L. **Migration.** N.
- **Rollback.** Revert the merge commit. The flags are additive JSON fields, and the old state arrays remain.

### EP-1 acceptance criteria (phase level)

1. All five subphases meet their own criteria, and the full gate set passes (`10-testing-strategy.md`).
2. The 12 P0 rows assigned to EP-1 are re-audited, and each EP-1 defect is closed with a named test.
   9 rows reach VERIFIED COMPLETE. SEC-047 keeps its ADMIN-bypass part (EP-3), FIN-041 keeps its database-level
   source key (EP-5), and TST-005 keeps its record-level permission tests (EP-2, EP-3).
3. No existing endpoint changes its request shape. Response changes are additive, except removed cost fields.
4. Every tenant setting introduced defaults to today's behaviour, unless the owner approved the change.
5. Every new migration is additive and applied in slot order (`11-migration-strategy.md`).
6. `docs/FEATURES.md`, `docs/VERIFICATION.md` and `14-implementation-progress.md` are updated with the run evidence.

### EP-1 external blockers

- The owner's decisions: the role-by-field cost table; which roles may override credit; the close-override approver
  role; whether SALES keeps read access to credit limits.
- A Docker staging host to prove proxy-aware rate limiting behind nginx. The Windows packaged deployment has no
  proxy, so its behaviour is unchanged.
- Agreement with the lead session on V55/V56 scope and on migration merge order.

---

## EP-2 — Organization model

- **Objective.**
  - Add a company (legal entity) under the tenant, with branches, departments and cost centers as master data.
  - Make warehouses factory-aware in production, returns and reservations.
  - Add configurable sequential document numbering per company and series.
  - A single-company tenant keeps working unchanged.
- **Requirement ids.** ORG-001, 002, 003, 005, 006, 009, 010, 012–019, 021, 023; SEC-005, SEC-007, SEC-058; WF-011;
  FIN-037; ARC-027; TST-021. Also ORG-022 (N/A today, but it becomes the regression rule "single-company data still
  works").
- **Subphases.**
  - EP-2a: PL-5 company layer and memberships.
  - EP-2b: PL-6 site, department and cost-center scope.
  - EP-2c: PL-7 and F-2 numbering series, including supply F16 (returns numbering, business-zone year).
  - EP-2d: SUP-2 multi-warehouse and site-correct stock flows (supply F2, F3, F17).
- **Design note.** `audit/platform.md` proposed PL-5 after PL-2 (permission RBAC). The agreed order puts the company
  layer first. So memberships in EP-2 must carry today's single role per membership. EP-3 then attaches permission
  sets to the membership, not to the user.
- **Depends on.** EP-1.
- **Size.** XL (four subphases, M to XL). **Migration.** Y.
- **Acceptance criteria.**
  1. Every existing tenant gets one default company, and the full suite passes untouched.
  2. Two companies in one tenant are isolated: 404 across companies on every read and write (scenario F test).
  3. A user switches company without signing in again.
  4. Periods, approval policies, tax registration and numbering series are per company.
  5. A user granted site A sees no site-B orders, stock or machines in lists, details, exports or `/api/state`.
  6. MO output goes to an explicit warehouse of the MO's site. Reservation uses only issuable warehouses of that
     site.
  7. INV and CN numbers are gap-free and sequential per company and fiscal year. 50 concurrent allocations produce no
     duplicate. Existing numbers are unchanged.
- **External blockers.** A Sri Lanka accounting or tax opinion on sequential invoice numbering (platform F7,
  foundation F3).

## EP-3 — Configurable roles and segregation of duties

- **Objective.**
  - Roles become data: a permission catalogue, custom roles, several roles per user and field-level cost visibility.
  - Add segregation-of-duties rules that bind ADMIN too.
  - Finish tamper resistance of the audit log.
- **Requirement ids.** SEC-001, 002, 003, 004, 008, 010, 012, 014, 024–043, 065, 067. Includes the 3 remaining open
  P0 rows: SEC-001, SEC-002, SEC-008.
- **Coordination.** The lead session's planned V55 (field-level cost visibility by role) overlaps the field
  permissions here. Agree ownership before EP-3a starts.
- **Subphases.**
  - EP-3a: PL-2 permission-based RBAC.
  - EP-3b: PL-4 segregation of duties (platform F4, F11). Refund policies move to EP-4.
  - EP-3c: PL-3 remainder (TRUNCATE guard, hash chain, non-owner runtime role in Docker).
  - EP-3d: SSO with OIDC, and session and device management.
- **Depends on.** EP-1 (read gating in place), EP-2 (memberships).
- **Size.** XL. **Migration.** Y.
- **Acceptance criteria.**
  1. The 9 existing roles are seeded as permission sets and reproduce `RoleAccessMatrixTest` and the EP-1a
     deny-by-default test unchanged.
  2. An admin creates a custom role from permissions without a deploy.
  3. `approval_policies` references roles by id, not by a regex over names.
  4. ADMIN without the approver permission gets 403 on journal and payment approval.
  5. A policy change needs a reason and is audited. An optional rule requires a second admin.
  6. TRUNCATE on `audit_events` is refused, and a hash-chain verification job reports intact.
  7. Auditor, finance manager and purchasing roles exist as seeded permission sets.
  8. The web navigation is driven by permissions from `/api/auth/me`.
- **External blockers.** For SSO: customer identity-provider tenants (Entra ID or Google) and credentials.

## EP-4 — Workflow engine and notifications

- **Objective.**
  - Multi-level, conditional approvals, with delegation and escalation.
  - A persisted approval history.
  - A durable job runner and an outbox dispatcher.
  - In-app and email notifications.
  - Approvals extended to customer refunds, supplier refunds, credit notes, period reopen, GL reversal and price
    overrides.
- **Requirement ids.** WF-001–010, WF-013, WF-023; SEC-063; INT-028; ARC-009; DB-012; MAP-033.
- **Subphases.**
  - EP-4a: F-4 job runner and outbox relay.
  - EP-4b: PL-9 dispatcher, notifications and email.
  - EP-4c: PL-8 workflow engine v2.
  - EP-4d: FIN-A part F3 (PERIOD_REOPEN, JOURNAL_REVERSAL, CUSTOMER_CREDIT_NOTE, CUSTOMER_REFUND policies), PL-4 part
    F10 (refund policies; BOM part done in EP-1d), and a price-override policy type for EP-9.
- **Depends on.** EP-1 (audit and correlation id), EP-3 (approvers by permission).
- **Size.** L. **Migration.** Y.
- **Acceptance criteria.**
  1. A PO above a configured value needs two approvals in order.
  2. A delegate approves inside the delegation window, and the audit names both people.
  3. An overdue step escalates on schedule. Jobs survive a restart, and run once across two instances.
  4. Outbox rows are delivered at least once, with backoff and a dead letter.
  5. Without SMTP settings, email shows NOT_CONFIGURED, not a fake success.
  6. Refunds, credit notes, period reopen and GL reversal follow their policies, with creator ≠ approver.
  7. Existing single-level policies behave exactly as today by default.
  8. Retention jobs purge idempotency keys and outbox rows past the policy. Ledgers are excluded.
- **External blockers.** Customer SMTP or relay credentials.

## EP-5 — Finance completion

- **Objective.** Complete the ledger without duplicating the lead session's reserved work. V49 (year-end close), V50
  (bank reconciliation) and V51 (costing variances) belong to that session. EP-5 waits for them, or the owner
  re-assigns them. Then:
  - source-document links on journal entries, and posting profiles;
  - dimensions and cost-center accounting;
  - fixed assets and depreciation;
  - budgets;
  - recurring and accrual journals;
  - the cash-flow statement;
  - multi-currency and FX (coordinate with V57);
  - actual labour and machine costing from time logs;
  - landed cost;
  - intercompany and consolidation, after EP-2.
- **Requirement ids.** FIN-010–023, 027–029, 032, 033, 035, 038, 040, 048–050; MFA-002, 003, 004, 006, 008, 011, 012,
  015; MFG-020–023; SCM-010; ORG-007, 008, 024; MAP-022.
- **Subphases.**
  - FIN-B: source references and posting profiles. Includes the F9 line-insert trigger.
  - FIN-C (V49), FIN-D (V50) and FIN-E (V51): reserved by the lead session. Coordinate; do not duplicate.
  - FIN-F: dimensions and cost centres.
  - FIN-G: fixed assets.
  - FIN-H: recurring, accruals, prepaid and budgets.
  - FIN-I: multi-currency and FX.
  - FIN-J: cash flow and treasury.
  - FIN-K: intercompany and consolidation.
  - MFG-C: conversion costing from the shop floor.
  - SUP-8 landed-cost part.
  - Finance F10 (unbilled receivables), F11 (frontend floats) and F12 (rounding policy).
- **Depends on.** EP-2 (company, dimensions); lead V49–V51 delivered; EP-1c.
- **Size.** XL. **Migration.** Y.
- **Acceptance criteria.**
  1. Every new journal entry carries a source type and id. A DB unique key blocks a second posting of the same source
     event.
  2. The default posting profile reproduces today's accounts exactly (golden test).
  3. Conversion cost = logged minutes × rate. An OPERATOR cannot post an arbitrary amount. A manual override needs a
     role and a reason.
  4. A `WIP_RECONCILIATION` blocking check compares WIP ledger to open MO cost.
  5. Depreciation runs are idempotent per period. The FA subledger reconciles to the GL at close.
  6. Foreign-currency documents post functional amounts with a stored rate. Settlement posts realised FX.
  7. The cash-flow statement reconciles opening to closing cash.
  8. Intercompany pairs post atomically in both companies. Users see only authorised companies.
- **External blockers.**
  - Accountant sign-off on the rounding policy, revenue at dispatch, landed-cost capitalization and standard versus
    actual costing.
  - An exchange-rate source.
  - Bank statement samples (for V50, owned by the lead session).

## EP-6 — Warehouse management

- **Objective.**
  - Bins and locations, putaway and picking.
  - Expiry and FEFO, and serials.
  - In-transit transfers.
  - Sales reservations.
  - Delivery documents with pick, pack and proof of delivery.
  - Scanning and labels.
- **Requirement ids.** WMS-001–006, 008–012, 014–016, 020, 022–024, 026, 029–031, 033–035, 038, 040–042; ORG-011;
  WF-019; INT-010, 011; LOG-001, 007, 013, 016; MAP-030.
- **Subphases.**
  - SUP-3: storage locations.
  - SUP-4: lot attributes, FEFO and serials. Includes the supplier lot code collision from SUP-1 (supply F11): a
    separate `supplier_lot` column, so two suppliers with the same batch code can both receive.
  - SUP-5: reservations, pick/pack and delivery orders.
  - SUP-6: two-step transfers.
  - SUP-10: scanning and labels.
  - Material requests (WF-019).
- **Depends on.** EP-2 (SUP-2 site-correct flows in EP-2d).
- **Size.** XL. **Migration.** Y.
- **Acceptance criteria.**
  1. Every existing lot lands in an UNASSIGNED location. Balances per lot and location reconcile to `stock_balances`.
  2. Two concurrent putaways of the same quantity: one wins.
  3. Reservation and dispatch suggestions order by expiry. Expired lots are blocked.
  4. SO confirm can reserve, and dispatch honours the reservation.
  5. A delivery order posts stock and journals atomically, and prints a delivery note.
  6. In-transit quantity is visible, and the period-close inventory reconciliation still balances.
  7. Single-warehouse tenants behave as today.
- **External blockers.** Barcode scanners, label printers and rugged tablets. FEFO rules from the V53 food and
  beverage customer.

## EP-7 — Procurement

- **Objective.**
  - Requisitions, RFQ and quotation comparison.
  - Price agreements and blanket orders.
  - Invoice tolerance and payment holds.
  - Supplier scorecards.
  - Return authorizations (customer RMA, SUP-9).
- **Requirement ids.** SCM-001–008, 011–013, 015–017, 021, 022, 026; WF-014; QMS-011.
- **Subphases.**
  - SUP-7: requisitions, RFQ and price agreements.
  - SUP-8: tolerances and supplier performance. The landed-cost part is in EP-5.
  - SUP-9: customer returns authorization.
- **Depends on.** EP-4 (workflow), EP-5 (tolerance and finance decisions).
- **Size.** L. **Migration.** Y.
- **Acceptance criteria.**
  1. A requisition is approved by policy and converts into one or more PO drafts.
  2. An RFQ to several suppliers produces a comparison view, and the award creates a PO.
  3. Price agreements with validity and quantity breaks default PO prices.
  4. Out-of-tolerance invoices are held from payment runs until a second FINANCE user approves.
  5. Scorecard formulas are documented and tested.
  6. An RMA is approved by policy before WAREHOUSE receives it. Tenants with the policy off keep today's flow.
- **External blockers.** None beyond EP-4 and EP-5.

## EP-8 — Manufacturing, planning, MES and quality upgrades

- **Objective.** Deepen manufacturing:
  - MRP demand from sales and forecasts;
  - issued-material returns;
  - BOM effectivity;
  - offline capture time;
  - planned-stop authorization;
  - quarantined-material negative tests;
  - schedule enforcement;
  - then QMS, APS, EAM and PLM depth.
- **Requirement ids.** All open MFG, APS, MES, QMS (except QMS-011 and QMS-015), EAM and PLM rows; WF-028; AI-005;
  MAP-003, MAP-019, 026–028. 92 open rows, 9 of them P1: WF-028, MFG-025, MFG-039, APS-001, MES-013, MES-016, QMS-002,
  QMS-024, PLM-008.
- **Subphases.**
  - MFG-A remainder: F6 negative tests, F12 found stock in QC.
  - MFG-B remainder: current pointer, effectivity, OBSOLETE, F15 freeze.
  - MFG-D: OEE data integrity (planned-stop authorization, `captured_at`).
  - MFG-E: production reversals.
  - MFG-F: in-process QMS depth.
  - MFG-G: planning backbone (MPS, sales and forecast demand, ATP, schedule enforcement).
  - MFG-H: APS constraints.
  - MFG-I: EAM depth.
  - MFG-J: PLM. Needs EP-11 DMS.
- **Depends on.** EP-1 (EP-1d), EP-4 (publish approval, ECO workflow), EP-5 (MFG-C costing).
- **Size.** XL. **Migration.** Y.
- **Acceptance criteria.**
  1. A QUARANTINE or REJECTED lot cannot be reserved or issued (new negative tests).
  2. An obsolete BOM revision is refused for new MOs. MRP uses the revision effective on the need date.
  3. An operator cannot flag a shortage as a planned stop. A report captured before midnight and replayed after lands
     on the capture day.
  4. A material return reverses value at the issued cost. Ledger and journal stay balanced.
  5. Sales orders and forecasts feed the MPS. MRP is time-phased. The operation queue follows the published schedule.
  6. An operation with a hold point cannot proceed until its inspection passes.
  7. An ECO releases BOM and routing revisions atomically. Released orders keep their snapshot.
- **External blockers.**
  - PLC/IoT gateway and machine counters.
  - Pilot plant time standards and rates.
  - A cost accountant (variances).
  - A QA specialist (AQL, CoA formats, recall reporting).
  - Metrology input for calibration.

## EP-9 — CRM and pricing

- **Objective.**
  - Price lists and discount approval.
  - Quotations with immutable revisions.
  - Leads, opportunities and activities.
- **Requirement ids.** CRM-001–019 (except the EP-1 rows CRM-022–024); WF-016, WF-017; MAP-001.
- **Subphases.**
  - C3: price lists and discount policy.
  - C2: quotations and revisions.
  - C8: CRM core.
- **Depends on.** EP-2 (QT numbering series), EP-4 (SALES_ORDER and price-override approval).
- **Size.** XL. **Migration.** Y.
- **Acceptance criteria.**
  1. The price is defaulted from the active list by date and customer. An override needs a permission and a reason.
  2. A discount above the role ceiling routes to approval and cannot be bypassed through the API.
  3. Each sent quotation creates a read-only revision. Conversion links QT to SO and refuses expired quotes.
  4. A lead converts to a customer. Opportunity stages are configurable, with a weighted pipeline.
  5. The existing draft-order API is unchanged.
- **External blockers.** None.

## EP-10 — HR and payroll

- **Objective.**
  - Employees separate from users, with departments and designations.
  - Attendance, leave and rosters.
  - Labour rates.
  - Payroll, once statutory rules are validated.
- **Requirement ids.** HRM-001–029, 031; WF-024, 025; MAP-023–025; TST-023; L10N-007; BI-010.
- **Subphases.**
  - C10: HR basics. Coordinate with the lead's reserved V52; do not duplicate it.
  - C11: payroll (Sri Lanka).
- **Depends on.** EP-2 (departments), EP-4 (leave and payroll approvals), lead V52, EP-11 (documents, for expense
  receipts).
- **Size.** XL. **Migration.** Y.
- **Acceptance criteria.**
  1. An employee can exist without a login, and PII is restricted by role.
  2. Leave approval goes through the workflow engine, with no self-approval.
  3. Attendance corrections are audited.
  4. EPF, ETF and APIT are effective-dated data, not code.
  5. A pay run is locked after approval. Corrections are reversals, not edits.
  6. Payroll posts balanced GL entries with source references (scenario H test).
- **External blockers.**
  - Payroll and legal specialist validation of EPF, ETF and APIT: HRM-019 and HRM-031 are BLOCKED.
  - Biometric devices: HRM-008 BLOCKED.
  - PDPA review before storing employee PII.

## EP-11 — Documents and portals

- **Objective.**
  - Attachment storage with validation and scanning, and a DMS.
  - Customer and supplier portals with strict isolation.
- **Requirement ids.** DMS-001–015; PRT-001–014; SEC-019; AI-008.
- **Subphases.**
  - C9: DMS foundation.
  - C12: customer and supplier portals.
- **Depends on.** EP-3 (permissions and external identity type), EP-4 (notifications and invitations), EP-9
  (quotations for portal approval).
- **Size.** XL. **Migration.** Y.
- **Acceptance criteria.**
  1. Upload and download are streamed, tenant-isolated and permission-checked on every download.
  2. A server-side type allow-list and a size limit apply.
  3. Files are quarantined until scanned. Without a scanner, the state shows disabled.
  4. Versions are immutable.
  5. Portal users cannot reach internal APIs. Cross-partner and cross-tenant tests pass.
  6. Invoice and payment history in the portal matches the statement.
- **External blockers.**
  - Malware scanner install approval (DMS-015 BLOCKED).
  - Object storage choice.
  - E-signature provider (DMS-008 BLOCKED).
  - SMTP.
  - PDPA review.

## EP-12 — Reporting, BI and localization

- **Objective.**
  - KPI definitions and corrections.
  - Exports (XLSX, server PDF), profitability reports and a report builder.
  - Currency and time-zone de-hardcoding.
  - Full translations.
  - Sri Lanka tax invoice fields.
  - UX consistency.
- **Requirement ids.** BI-001–009, 011–020, 022–025; L10N-001–005, 008–010, 012–014, 017, 018; UX-001–010, 013, 015,
  016, 017, 019–022, 024–026; AI-002, 004, 006, 007, 009, 013.
- **Subphases.**
  - C5: KPI catalogue.
  - C4: localization foundation.
  - C6: language coverage.
  - C7: profitability and exports.
  - F-9: UX consistency.
  - Builders last.
- **Depends on.** EP-2 (report scope), EP-4 (scheduled reports via the job runner), EP-5 (budget versus actual).
- **Size.** XL. **Migration.** Y (tenant legal profile, time zone).
- **Acceptance criteria.**
  1. A catalogue lists formula, unit, period, filters and source for every dashboard tile, and each tile has a value
     test.
  2. Revenue uses `posting_date` in the business zone. Output is grouped by UoM.
  3. No `Rs.` literal exists outside one formatter. No `CURRENT_DATE` appears in business SQL. Tests pass with the JVM
     in UTC.
  4. The tax invoice shows the seller VAT number and buyer TIN, with specialist sign-off recorded.
  5. Every page uses `t()`. A missing-key test fails CI. `ta-LK` exists.
  6. Every list exports all filtered rows to CSV and XLSX.
  7. A localized success toast renders as success.
- **External blockers.**
  - A Sri Lanka tax specialist.
  - The IRD e-invoicing specification (L10N-009).
  - Sinhala and Tamil translators.

## EP-13 — Integration and operations

- **Objective.**
  - A versioned API, API keys and scopes, webhooks and an integration log.
  - Structured logging and metrics.
  - DB integrity hardening.
  - PITR, a standby tier and a documented DR plan (explicitly here, not in an earlier phase).
  - A browser E2E suite with accessibility (axe) and viewport checks.
  - CI with web tests and dependency scanning.
  - A release workflow, staging and load tests.
  - AI hardening.
- **Requirement ids.** INT-001–009, 012–014, 016–020, 023, 025–027; ARC-001, 002, 005–007, 010, 012, 013, 015–021,
  023–026; DB-002, 005, 011, 013; TST-003, 007–011, 013, 016, 017, 022, 024; DEP-001–016; SEC-015, 016, 020–023,
  044, 045, 049, 052, 056; AI-014; MAP-032.
- **Subphases.**
  - F-0a remainder: Actuator, metrics, health split, HEALTHCHECK.
  - F-0b: CI hardening.
  - F-3: DB integrity hardening. It covers:
    - composite `(tenant_id, user)` FKs on about 80 user columns;
    - indexes on 170 uncovered business FKs;
    - history guards on `deliveries`, `receipts`, `production_actuals`, `reservations` and `inspections`;
    - version columns with If-Match.

    The lead asked whether it fits in EP-1. It does not: the foundation audit sizes it M with a migration, and its
    validation and index builds need a maintenance window (`11-migration-strategy.md`). So it stays here. It has no
    dependency and may be pulled forward on its own.
  - F-5: concurrency and load.
  - F-6: recovery tier 2. This is PITR (WAL archiving), a Docker backup scheduler and drill, a CI restore job and a
    DR plan.
  - F-7: E2E scenario suite. This is Playwright scenarios A–E, G and I, plus axe accessibility and 390, 768 and
    1280 px viewport runs.
  - F-8: delivery and operations docs.
  - PL-10: integration platform.
  - PL-11: security assurance.
  - PL-12: AI hardening.
- **Coordination.** The lead session's planned V58 (integration pass) may overlap PL-10. Agree scope first.
- **Depends on.**
  - CI and observability: nothing.
  - Integration platform: EP-3 (scopes) and EP-4 (dispatcher).
  - F-5: F-3.
- **Size.** XL. **Migration.** Y (F-3 additive constraints `NOT VALID` then `VALIDATE`; API credentials; integration
  log).
- **Acceptance criteria.**
  1. CI runs vitest, web `format:check`, the installer tests, CodeQL, dependency-check and gitleaks. A failing gate
     blocks merge.
  2. Metrics expose latency, DB pool and JVM. Liveness and readiness are split.
  3. PITR to a chosen timestamp is proven by a recorded drill. A CI job restores a backup and checks consistency.
  4. A k6 or Gatling report exists at 20, 50 and 100 sessions, with no deadlocks at 50 posting workers.
  5. Playwright scenarios A–E, G and I pass in CI.
  6. A service account with an API key gets 403 outside its scope. Webhooks are HMAC-signed and de-duplicated.
  7. An item name containing instructions does not change an assistant answer or produce an action.
  8. A tag builds a versioned release with a changelog.
- **External blockers.**
  - A penetration test vendor.
  - Benchmark hardware (`docs/ROADMAP.md` performance plan).
  - A staging Linux host with DNS and TLS.
  - A clean elevated Windows machine and a code-signing certificate.
  - Customer RPO/RTO agreement.
  - A DPA or legal review of OpenRouter.
  - Vendor sandboxes for payment, bank, e-commerce and POS.

## Deferred after EP-13

- **P15 Projects and service.** PRJ-001–014. Commercial subphase C13. Depends on EP-10 and EP-5 dimensions.
- **P16 Logistics beyond delivery documents.** LOG-002–006, 008–010, 014, 017. Fleet, drivers, routing, tracking,
  export documents and freight allocation all need external services (`audit/supply.md` blockers).

The owner may reprioritize either.

## Appendix — primary phase of every open requirement row

How the rows were assigned:

- Defaults by id prefix: ORG→EP-2, SEC→EP-3, WF→EP-4, FIN/MFA→EP-5, WMS/LOG→EP-6, SCM→EP-7,
  MFG/APS/MES/QMS/EAM/PLM→EP-8, CRM→EP-9, HRM→EP-10, PRT/DMS→EP-11, BI/L10N/UX/AI→EP-12,
  INT/ARC/DB/TST/DEP/MAP→EP-13, PRJ→deferred.
- The overrides are the ids listed under each phase above.
- An open row has status PARTIALLY IMPLEMENTED, MISSING, IMPLEMENTED UNVERIFIED, BLOCKED or BROKEN.

| Phase | Rows | Open | Open by status | Open by priority |
|---|---|---|---|---|
| EP-1 | 29 | 27 | 23 PARTIAL, 3 MISSING, 1 BROKEN | P0 12, P1 14, P2 1 |
| EP-2 | 28 | 24 | 16 PARTIAL, 8 MISSING | P1 12, P2 9, P3 3 |
| EP-3 | 41 | 30 | 18 PARTIAL, 12 MISSING | P0 3, P1 7, P2 20 |
| EP-4 | 28 | 17 | 10 PARTIAL, 7 MISSING | P1 10, P2 6, P3 1 |
| EP-5 | 69 | 42 | 18 PARTIAL, 24 MISSING | P1 15, P2 20, P3 7 |
| EP-6 | 53 | 38 | 19 PARTIAL, 19 MISSING | P1 7, P2 22, P3 9 |
| EP-7 | 29 | 19 | 8 PARTIAL, 10 MISSING, 1 UNVERIFIED | P1 5, P2 7, P3 7 |
| EP-8 | 165 | 92 | 47 PARTIAL, 40 MISSING, 5 UNVERIFIED | P1 9, P2 45, P3 38 |
| EP-9 | 24 | 22 | 5 PARTIAL, 16 MISSING, 1 UNVERIFIED | P1 4, P2 9, P3 9 |
| EP-10 | 39 | 38 | 5 PARTIAL, 30 MISSING, 3 BLOCKED | P2 22, P3 16 |
| EP-11 | 32 | 31 | 3 PARTIAL, 26 MISSING, 2 BLOCKED | P1 6, P2 7, P3 18 |
| EP-12 | 77 | 63 | 39 PARTIAL, 12 MISSING, 12 UNVERIFIED | P1 4, P2 15, P3 44 |
| EP-13 | 128 | 84 | 39 PARTIAL, 30 MISSING, 15 UNVERIFIED | P1 19, P2 49, P3 16 |
| Deferred | 24 | 24 | 2 PARTIAL, 22 MISSING | P3 24 |
| **Total** | **766** | **551** | 252 PARTIAL, 259 MISSING, 34 UNVERIFIED, 5 BLOCKED, 1 BROKEN | P0 15, P1 112, P2 232, P3 192 |

Across all 766 rows, open or not, the priorities are P0 17, P1 141, P2 267 and P3 341. The 2 P0 rows that are not
open are ORG-022 (NOT APPLICABLE) and FIN-031 (VERIFIED COMPLETE, with a defect EP-1 fixes).

The "Rows" column includes VERIFIED COMPLETE and NOT APPLICABLE rows that sit in the phase's area. This assignment is the roadmap's own. The merged `REQUIREMENTS.csv` carries the same 766 rows, with the master
prompt's phase (P1–P26) and no EP column. This appendix is therefore the authoritative mapping from requirement row to
enterprise phase.
