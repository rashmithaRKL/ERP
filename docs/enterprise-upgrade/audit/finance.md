# Phase 0 audit: Finance (P4 FIN) and Manufacturing Accounting (P4 MFA)

Auditor domain key: `finance`. Baseline: branch `phase0-enterprise-audit` at `ce51523` (copy of `main`, V67).
Paths below are relative to the repo root; `API` = `services/erp-api/src/main/java/lk/dexlanka/erp`,
`MIG` = `services/erp-api/src/main/resources/db/migration`, `TEST` = `services/erp-api/src/test/java/lk/dexlanka/erp`,
`WEB` = `apps/erp-web/src`.

## Scope & coverage

Inspected (read in ranges, not whole):

- Packages: `accounting` (all 17 files, focus on `ReversalService`, `ManualJournalService`, `PeriodCloseQuery`,
  `StatementsQuery`, `AccountingQuery`), `receivables` (`InvoiceService`, `ReceivablesRules`, `RefundService`, service
  role/approval inventory), `payables` (service role/approval inventory, `PayablesQuery` reconciliation SQL via
  `PeriodCloseQuery`), `tax` (`TaxService`, `TaxCalculator`, controllers), `dunning` (README contract only), `reporting`
  (`ReportQuery` cost report, `FinanceStateSections`), `admin.PeriodService`, `platform.Store` (`once`, `openPeriod`,
  `journal`, `money`), `platform.Actor`.
- Posting paths into the ledger: `manufacturing.ManufacturingService` (issue, complete, close, cancel),
  `sales.SalesService` (dispatch), `procurement.ReceivingService`, `procurement.SupplierInvoiceService`; call-site census
  of every `.journal(` (30 files).
- Migrations: V1 (ledger core), V8 (period audit columns), V24 (GL), V25/V26/V27/V28/V29 headers and constraints,
  V46/V48 `entry_id` constraints; listed V41/V47. Confirmed **V49 (year-end), V50 (bank reconciliation), V51 (costing
  variances) are reserved in `services/erp-api/README.md:169-171` but have no migration on main** (the migration folder
  ends at `V48__payables_settlement.sql`; no file matches `V49*`, `V50*`, `V51*`).
- Tests (names read, not executed): `TEST/accounting/*` (9 classes), `TEST/receivables/*` (8), `TEST/payables/*` (6),
  `TEST/tax/*` (8), `TEST/dunning/*` (2), `ManufacturingIntegrationTest`, `sales/SalesDocumentsTest`,
  `procurement/SupplierInvoiceTest`, `procurement/GoodsReceiptTest`, `inventory/StockAdjustmentTest`,
  `quality/NcrDispositionTest`.
- Frontend: `WEB/pages/AccountingPage.tsx` tab list, `WEB/features/{accounting,receivables,payables,tax,dunning}` money
  arithmetic (grep for `Number(`, `parseFloat`, `reduce(`), `WEB/features/manufacturing/forms.ts`.

Not inspected / not done:

- **No tests were run** (brief: only the testing auditor runs the API suite). Every VERIFIED COMPLETE below rests on a
  named test class whose assertions I read by name/snippet, not on a run.
- `dunning` internals, `tax.WithholdingService`/`StatutoryService`/`RegimeEngine` logic, `maintenance` postings
  (`WorkOrderService`, `SparePartService`), `quality.ReworkService` posting detail, `inventory.AdjustmentPosting`
  internals, `PayablesQuery`/`SettlementQuery` SQL beyond the reconciliation used by period close, demo seeds.
- Frontend components were not exercised in a browser; UI statuses are from file presence and code reading.
- Statutory correctness of Sri Lanka VAT/SSCL/WHT figures (needs a tax specialist).

## How it actually works

**Ledger core.** `journal_entries`/`journal_lines` (`MIG/V1__manufacturing_core.sql:22-23`) hold `numeric(20,6)` debits
and credits with a one-side-only `CHECK`. A deferred constraint trigger (`V1:55-60`, re-created as
`"JOURNAL_MUST_BALANCE"` in `MIG/V24__general_ledger.sql:242-243`) refuses any entry whose lines do not balance at
commit. Entries and lines are immutable (`reject_history_mutation`, `V1:38-40`). V24 adds `posting_date`, `source`
(`SYSTEM|MANUAL|REVERSAL`), `reverses_entry_id` with a one-reversal-per-entry unique index (`V24:200-216`), a
closed-period refusal on entry insert (`V24:219-228`), a deferred FK from lines to the tenant's chart (`V24:234-235`) and a
guard against header/inactive accounts (`V24:246-262`). The chart (`gl_accounts`, `V24:36-108`) is seeded per tenant
with system accounts (`V24:110-178`).

**Posting API.** Every posting goes through `platform.Store#journal` (`API/platform/Store.java:269-386`): the two-line
form posts on today's Asia/Colombo date; the multi-line form validates ≥2 lines, one positive side each, debits = credits
after `money()` (scale 6, HALF_UP, `Store.java:73-74`), then checks the period (`Store.java:247-255`). All writes run inside
`Store#once` (`Store.java:128-157`): tenant row lock `FOR UPDATE` + idempotency key + payload hash.

**Flow examples.**
- Purchase: GRN → Dr `RAW_INVENTORY` / Cr `GRNI` at PO price (`API/procurement/ReceivingService.java:163`); 3-way match
  invoice → Dr `GRNI` / Cr `ACCOUNTS_PAYABLE`, price difference to `PURCHASE_PRICE_VARIANCE`
  (`API/procurement/SupplierInvoiceService.java:303-325`), tax via `payables.PayablesPostings`.
- Manufacturing: issue → Dr `WIP` / Cr `RAW_INVENTORY` at reserved lots' actual cost
  (`API/manufacturing/ManufacturingService.java:249-290`); completion → Dr `WIP` / Cr `CONVERSION_CLEARING` for
  operator-entered labour+machine cost, Dr `FG_INVENTORY` (or `RAW_INVENTORY` for semi-finished) / Cr `WIP`, scrap to
  `SCRAP_EXPENSE` (`ManufacturingService.java:385-480`); close requires `wip_cost = 0` (`:336-340`); cancel after issue is
  refused (`:342-346`).
- Sales: dispatch → Dr `COST_OF_GOODS_SOLD` / Cr `FG_INVENTORY` and Dr `ACCOUNTS_RECEIVABLE` / Cr `SALES_REVENUE`
  (`API/sales/SalesService.java:330-337`); the V26 invoice later posts only tax, charges and price difference
  (`API/receivables/InvoiceService.java:30-41, 216-231`).
- Manual journals: DRAFT → SUBMITTED → POSTED with an independent approver per `MANUAL_JOURNAL` policy
  (`MIG/V24:267-375`, `API/accounting/ManualJournalService.java:91-153`); reversal posts a linked `REVERSAL` entry
  (`API/accounting/ReversalService.java:37-100`).
- Period close: `admin.PeriodService` closes in date order and reopens the latest with a reason
  (`API/admin/PeriodService.java:64-114`); the V28 checklist (`API/accounting/PeriodCloseQuery.java:30-50`) computes
  blocking checks (trial balance, AR/AP/inventory reconciliation, approvals pending) and warnings (GRNI, uninvoiced
  deliveries, advances, review accounts) and refuses to close from the checklist while one blocks
  (`API/accounting/PeriodCloseService.java:195`).
- Statements: P&L, balance sheet with computed "current earnings", cash book and CSV exports
  (`API/accounting/StatementsQuery.java:46-47, 83, 143, 213, 249`); trial balance and account ledger
  (`API/accounting/AccountingQuery.java:145, 233`).
- Authz: service-level `Actor#allow` (`API/platform/Actor.java:17-19`, ADMIN always passes), FINANCE on all accounting
  services. Audit: `Store#audit` into immutable `audit_events`.

## Findings

| # | Severity | Finding | Evidence | Proposed fix |
|---|---|---|---|---|
| F1 | **High** | **Generic GL reversal can reverse subledger-owned SYSTEM entries** (customer invoice, receipt, supplier payment, GRN, dispatch, MO postings). The document stays POSTED with its open amount, so GL and AR/AP/stock diverge; for receipts/payments a later document reversal posts a second opposite entry (subledger reversals use `SYSTEM` source, not `reverses_entry_id`, so the once-only index does not stop it). Only the period-close reconciliation would surface it afterwards. | `API/accounting/ReversalService.java:37-56` (only refuses reversing a reversal); `API/accounting/AccountingQuery.java:400-403` (`can_reverse` for any non-reversal entry); `API/receivables/ReceivablesRules.java:134-143` (subledger postings use `Store.SYSTEM`, null `reverses_entry_id`); test confirms SYSTEM entries are reversible: `TEST/accounting/ReversalTest.java:18-22` | Refuse `/entries/{id}/reverse` when the entry is referenced by any document `entry_id`/`reversal_entry_id` or carries an operational source; route users to the owning document's reversal. Longer term add `source_type/source_id` to `journal_entries` (see F4) and make subledger reversals post `REVERSAL` with `reverses_entry_id`. Add a regression test. |
| F2 | **High** | **Period close bypasses the reconciliation checklist.** `/api/admin/periods/close` closes a period while AR/AP/inventory checks or pending approvals block the checklist; a test asserts this is intended. | `API/admin/PeriodService.java:64-97`; `TEST/accounting/PeriodCloseChecklistTest.java:324-345` (`theExistingClosePathIsUnchangedAndFreezesTheChecklistToo`) | Make the admin close path call the checklist evaluation (or retire it), with an explicit, audited, approver-only override that records the failing checks. |
| F3 | Medium | **No segregation of duties on period reopen, GL reversals, customer credit notes and customer refunds.** One FINANCE (or ADMIN) user can reopen the latest closed period, reverse any entry, issue a credit note and pay a refund without a second person, while manual journals, supplier payments and write-offs do need an independent approver. | `API/admin/PeriodService.java:101-114`; `API/accounting/ReversalService.java:38`; `API/receivables/CreditNoteService.java:63`; `API/receivables/RefundService.java:24-43` (no approval policy used); `API/admin/ApprovalPolicyService.java:40-68` (policy types list) | Add approval-policy types `PERIOD_REOPEN`, `JOURNAL_REVERSAL`, `CUSTOMER_CREDIT_NOTE`, `CUSTOMER_REFUND` with value thresholds and the existing creator≠approver `CHECK` pattern. |
| F4 | Medium | **Journal entries have no structured source reference.** Only free-text `reference` (MO number, PO number, delivery reference). V26+ documents point to their entry (`entry_id` FKs), but stock/manufacturing/quality/maintenance postings cannot be traced from the entry back to a document id. | `MIG/V1__manufacturing_core.sql:22`; `MIG/V24__general_ledger.sql:200-216` (no source columns); `API/manufacturing/ManufacturingService.java:289,421,453`; `API/accounting/StatementsQuery.java:284-300` (source lookup only joins receipts, payments, manual journals) | Additive migration: `journal_entries.source_type`, `source_id` (nullable, indexed), populated by `Store#journal` overloads; backfill not required. Optionally unique `(tenant, source_type, source_id, purpose)` to make duplicate posting impossible at DB level. |
| F5 | Medium | **Conversion costs are typed by the operator and credited to a clearing account that is never relieved.** `labourCost`/`machineCost` are free LKR amounts on the completion form; `machines.hourly_rate` is never used for production; `CONVERSION_CLEARING` (a LIABILITY) only receives credits and is not in the close checks, so under/over-absorption is invisible. | `API/manufacturing/ManufacturingCommands.java:73-85`; `WEB/features/manufacturing/forms.ts:242-243`; `API/manufacturing/ManufacturingService.java:410,421`; `API/quality/ReworkService.java:148`; grep: `CONVERSION_CLEARING` only credited; `PeriodCloseQuery.java:51-60` (not a control account) | Derive conversion cost from operation time logs × work-center/machine/labour rates (V51/V52 scope), keep a manual override for FINANCE only, add a close-check warning on the clearing balance and an absorption-variance posting. |
| F6 | Medium | **WIP is not reconciled to open manufacturing orders.** The inventory check reconciles stock to `RAW_INVENTORY + FG_INVENTORY` and only prints the WIP balance. | `API/accounting/PeriodCloseQuery.java:537-566` | Add a `WIP_RECONCILIATION` blocking check: `WIP + REWORK_WIP` ledger balance vs `SUM(manufacturing_orders.wip_cost)` + open rework cost as of the period end. |
| F7 | Medium | **Posting accounts are hard-coded system codes**, not configurable account determination (per item group, warehouse, company). Violates "no hardcoded business data" for finance. | `API/manufacturing/ManufacturingService.java:289,421,453`; `API/sales/SalesService.java:330-337`; `API/procurement/ReceivingService.java:163`; `API/receivables/ReceivablesRules.java:29` | Posting-profile table (event × item group/warehouse → account) defaulting to today's codes, read by a single `PostingRules` helper. |
| F8 | Medium | **Single implicit currency.** `tenants.currency` exists (default LKR) and tax rounds to its scale, but documents and journal lines have no currency/rate columns and many messages hard-code "Rs." / "LKR". | `MIG/V1__manufacturing_core.sql:1`; `API/tax/TaxService.java:162-164,327-330`; `API/tax/WithholdingService.java:473`; `API/accounting/AccountingRules.java:65`; `WEB/features/manufacturing/forms.ts:242` | Phase plan: currency + rate on documents and lines (transaction and functional amounts), rate tables, realised/unrealised FX postings; format money from tenant currency. |
| F9 | Low | **DB allows lines to be added later to an already-posted entry**, including one dated in a closed period: the period trigger is on `journal_entries` insert only and the balance trigger accepts a later balanced pair. Application code never does this. | `MIG/V24__general_ledger.sql:219-228, 246-262`; `MIG/V1__manufacturing_core.sql:55-60` | `BEFORE INSERT ON journal_lines`: refuse when the parent entry was not created in the current transaction (`xmin` check) or its `posting_date` is in a closed period; also refuse entries with fewer than two lines at commit. |
| F10 | Low | **Revenue recognised at dispatch is debited to `ACCOUNTS_RECEIVABLE` before any invoice exists**, so the AR control account mixes billed and unbilled amounts (statements add an "unbilled" bridge). | `API/sales/SalesService.java:331-337`; `API/receivables/InvoiceService.java:36-41`; `API/receivables/StatementQuery.java:109,300-312` | Post dispatch revenue to an `UNBILLED_RECEIVABLES` (contract asset) account and transfer at invoice; adjust AR reconciliation. |
| F11 | Low | **Some frontend money totals use floating point** (display/preview only; the server re-validates in `BigDecimal`). | `WEB/features/payables/MatchInvoiceDialog.tsx:161-162`; `WEB/features/payables/InvoiceDrawer.tsx:43`; `WEB/features/dunning/PreviewView.tsx:54,342`; `WEB/features/dunning/CustomerDunningDrawer.tsx:44`; `WEB/features/payables/BulkWriteOffDialog.tsx:44`; `WEB/features/tax/TaxEstimate.tsx:105`; `WEB/features/payables/WriteOffDialog.tsx:53` | Use the existing bigint-cents helpers (`WEB/features/accounting/cents.ts:34`, `WEB/features/receivables/money.ts`) everywhere. |
| F12 | Low | **Ledger precision is 6 decimals while the currency has 2**; COGS/WIP/inventory values carry sub-cent residues into statements, and the seeded `ROUNDING` account is never posted to. | `API/platform/Store.java:73-74`; `MIG/V24__general_ledger.sql:150`; grep: no Java posts to `ROUNDING` | Decide policy: round ledger postings to currency scale with residues to `ROUNDING`, keep unit costs at 6 dp. Needs accountant sign-off. |
| F13 | Low | **A single global period lock per tenant**: no per-module (AR/AP/inventory) sub-period locks and no fiscal-year concept; balance sheet uses computed current earnings because there is no year-end close (V49 reserved). | `MIG/V1__manufacturing_core.sql:27`; `API/accounting/StatementsQuery.java:46-47`; `services/erp-api/README.md:169` | Build V49 as reserved; add optional module-level lock dates later. |
| F14 | Info | **Writes serialise per tenant** (`SELECT … FOR UPDATE` on the tenant row in every command). Safe for integrity but a throughput ceiling for posting-heavy tenants. | `API/platform/Store.java:118-131` | Hand to the ARC auditor; consider per-document locks plus the DB-level duplicate guard from F4. |

Things verified as **sound**: no `double`/`float` in any finance, sales, procurement, manufacturing or inventory Java
(grep found none; the only hits are in `performance`, `maintenance/MaintenanceMetrics`, `admin/CsvFile`); every money
column is `numeric` (245 × `numeric(20,6)`, none `real`/`double precision`); posted entries/lines, posted documents,
dunning history and closing records are trigger-protected; reversal is append-only with a once-only index; tax rates
are effective-dated and immutable once used.

## Gaps vs the master prompt (most valuable first)

1. **Control integrity (P0/P1)**: F1 (subledger desync via GL reversal), F2 (close bypass), F3 (SoD on reopen/reversal/
   credit notes/refunds).
2. **Bank reconciliation and year-end** (V50, V49 reserved, not built): statement import, matching, bank charges, locks;
   closing to retained earnings, fiscal years, comparatives.
3. **Manufacturing accounting depth**: standard cost versions, variance decomposition (V51 reserved), rate-based labour
   and machine costing, overhead absorption, WIP reconciliation, landed cost, subcontracting.
4. **Organisation and currency**: company/branch/cost-center dimensions on lines, multi-currency and FX, intercompany,
   consolidation (depends on ORG phase).
5. **Fixed assets and depreciation**: asset register, capitalisation from AP, depreciation runs, FA↔GL reconciliation.
6. **Planning and automation**: budgets and budget control, recurring and auto-reversing journals, prepaid
   amortisation schedules, cash-flow statement, treasury/cash forecasting.
7. **Traceability and configurability**: structured source references (F4), posting profiles (F7), customer debit notes.

## Proposed subphases

| # | Subphase | Objective | Depends on | Size | Migration | Acceptance criteria |
|---|---|---|---|---|---|---|
| FIN-A | Ledger control hardening | Close F1, F2, F3, F9 | — | M | Y (approval policy types, line-insert trigger) | 1) Reversing an entry owned by a document returns 409 naming the document; 2) admin close refuses while a blocking check fails unless an approver override with reason is recorded; 3) period reopen, GL reversal, customer credit note and refund follow approval policies with creator≠approver; 4) inserting a line into a committed entry fails at DB level; 5) existing finance tests stay green plus new regression tests. |
| FIN-B | Source references and posting profiles | F4, F7 | FIN-A | M | Y (`source_type/source_id`, `posting_profiles`) | 1) Every new entry carries source type/id; 2) drill from any ledger line to its document; 3) default profile reproduces today's accounts exactly (golden test); 4) changing a profile changes only future postings; 5) DB unique key blocks a second posting of the same source event. |
| FIN-C | Year-end close (V49, reserved) | Fiscal years, closing journal to retained earnings, year lock, audited reopen, statutory-format statements with comparatives | FIN-A | L | Y | As the README V49 row; plus balance sheet shows retained earnings instead of computed current earnings after close; reopen needs independent approval. |
| FIN-D | Bank reconciliation (V50, reserved) | Statement CSV import, matching, charges/interest entries, reconciliation report, locks | FIN-B | L | Y | 1) Import with column mapping and duplicate-file detection; 2) auto and manual matching to cash-book lines; 3) unmatched items create balanced entries via approval; 4) reconciled lines locked; 5) close check `BANK_RECONCILED` blocks when unreconciled. |
| FIN-E | Costing variances and conversion costing (V51 reserved, with V52 rates) | Standard cost versions, rate-based labour/machine, overhead absorption, variance decomposition, WIP reconciliation (F5, F6) | FIN-B, MFG routing time logs, HR rates (V52) | XL | Y | 1) Standard cost versions effective-dated and frozen on release; 2) conversion cost = time × rate with FINANCE-only override; 3) material price/usage, labour rate/efficiency, overhead and yield variances per MO summing to actual − standard; 4) `CONVERSION_CLEARING` absorption variance posted at period end; 5) `WIP_RECONCILIATION` blocking check. |
| FIN-F | Dimensions and cost centres | Company/branch/factory/cost-centre on journal lines, reports by dimension | ORG phase | L | Y | 1) Lines carry required dimensions per account rule; 2) TB/P&L filter by dimension; 3) existing single-company data defaults to one dimension value; 4) server-side scope enforcement. |
| FIN-G | Fixed assets and depreciation | Register, capitalisation from AP, depreciation runs, disposal, FA↔GL reconciliation | FIN-B, FIN-F | L | Y | 1) Capitalise from a posted AP line; 2) straight-line and declining-balance schedules; 3) monthly run idempotent per period; 4) disposal gain/loss posting; 5) close check FA subledger = asset/accumulated-depreciation accounts. |
| FIN-H | Recurring, auto-reversing and prepaid schedules; budgets | Recurring templates, auto-reversal of accruals, prepaid amortisation, budgets with soft/hard control | FIN-A, FIN-F | L | Y | 1) Recurring templates generate drafts per period once; 2) accruals auto-reverse on day 1 of the next period; 3) prepaid schedules release monthly; 4) budget vs actual by account/dimension; 5) hard control blocks PO approval over budget with override approval. |
| FIN-I | Multi-currency and FX | Currency/rate on documents and lines, revaluation, realised/unrealised FX | FIN-B | XL | Y | 1) Documents in foreign currency post functional amounts with stored rate; 2) settlement posts realised FX; 3) month-end revaluation reverses next period; 4) reports in functional currency, documents in transaction currency; 5) no hard-coded "Rs."/"LKR". |
| FIN-J | Cash-flow statement and treasury | Indirect cash-flow from the chart mapping, cash position and forecast from open AR/AP | FIN-C | M | N (mapping could be Y) | 1) Cash-flow statement reconciles opening→closing cash; 2) classification configurable per account; 3) forecast buckets from due dates; 4) CSV export audited. |
| FIN-K | Intercompany and consolidation | Intercompany due-to/due-from, eliminations, consolidated statements | ORG multi-company, FIN-F, FIN-I | XL | Y | 1) Paired intercompany entries post atomically in both companies; 2) intercompany reconciliation report balances; 3) eliminations on consolidation; 4) users see only authorised companies. |

## External blockers

- **Accountant / auditor validation** of the posting model, rounding policy (F12), revenue-at-dispatch treatment (F10),
  year-end close and statutory-format statements (SLFRS / LKAS presentation).
- **Tax specialist validation** of Sri Lanka VAT, SSCL and WHT regimes and schedules already built (V25/V41); the README
  already labels statements "prepared for review, not certified".
- **Bank statement formats** from the client's banks (sample CSV/MT940 files) for V50.
- **Payroll/HR labour rates** (V52) for rate-based conversion costing; statutory payroll needs official validation.
- **Exchange-rate source** (CBSL or a commercial feed) and credentials for multi-currency.
