# Phase 0 audit — commercial domain (CRM, HRM, Projects, Portals, DMS, BI, Localization)

Domain key `commercial`. Phases P13 CRM, P14 HRM, P15 PROJECTS, P17 PORTALS, P18 DMS, P19 BI, P21 LOCALIZATION.
Audited on branch `phase0-enterprise-audit` (copy of `main` at V67, commit `ce51523`). Requirement-level detail is in
`commercial.csv` (142 rows). Paths below are relative to the repo root; `J/` = `services/erp-api/src/main/java/lk/dexlanka/erp/`,
`M/` = `services/erp-api/src/main/resources/db/migration/`, `T/` = `services/erp-api/src/test/java/lk/dexlanka/erp/`,
`W/` = `apps/erp-web/src/`.

## Scope & coverage

**Inspected (read or targeted ranges):**
- Backend packages: `sales` (SalesService, SalesCommands, SalesController, SalesQuery, ReturnsService), `catalog`
  (PartnerService, CatalogService partner create), `receivables` (credit-limit consumers, open-balance function,
  statement export), `dunning` (credit holds), `analytics` (OperationsAnalyticsQuery), `reporting` (ReportsController,
  ReportQuery, DashboardStateSections, FinanceStateSections), `forecasting` (ShipmentForecaster, ForecastQuery), `tax`
  (SriLankaTaxRegime, TaxService rate resolution, TaxController/StatutoryController endpoints and role checks), `platform`
  (Actor.allow, Store.openPeriod/today/BUSINESS_ZONE), `admin` (ApprovalPolicyService document types, CSV import limits).
- Migrations: V1 (tenants, users, roles), V3 (partners, sales documents), V4 (unit conversions), V8 (approval policies),
  V10 (skills, shifts, time logs), V24 (FINANCE role), V25 (tax schema, effective-dated rates), V26/V46 (customer open
  balance), V41 (statutory tax), V42 (tenant columns), V47 (dunning holds).
- Frontend: `OverviewPage`, `AnalyticsPage`, `ReportsPage`, `SalesPage`; `lib/format.ts`; `features/i18n/*`;
  `features/sales/*` (credit display); `features/receivables/invoiceDocument.ts`.
- Tests (names read, bodies sampled): `SalesDocumentsTest`, `SalesUnitsTest`, `CustomerReturnsTest`,
  `PartnerManagementTest`, `DunningAccessTest`, `TaxRatesTest`, `TaxTemplateTest`, `StatutoryRegimeTest`,
  `TaxResolutionTest`, `OperationsAnalyticsTest`, `ForecastQueryTest`, `ShipmentForecasterTest`,
  `StatementAndAgeingTest`, `PagedListsTest`, `FinanceRoleTest`, `SkillTest`, `CalendarServiceTest`,
  `W/features/i18n/locale.test.ts`, `W/features/receivables/invoiceDocument.test.ts`.
- Absence checks (grep over backend main + web src, several names each): lead, opportunit, kanban, pipeline,
  commission, sales target/quota, ticket, segment, contract, activity/follow-up, quotation/quote/revision, price list /
  pricing rule / list price; employee, payroll, payslip, EPF/ETF/APIT, attendance, timesheet, leave, recruit/onboard,
  biometric, overtime, loan/advance/expense claim, appraisal; project, milestone, warranty, service contract; portal,
  CUSTOMER/SUPPLIER roles; attachment, upload, multipart, storage/blob/bytea, e-signature, retention, tsvector;
  profitability/margin, budget, @Scheduled, widget/report builder, xlsx/pdf, e-invoicing, privacy/PDPA.

**Not inspected:** receivables/payables posting correctness (finance auditor), InvoiceService tax posting internals,
WithholdingService and StatutoryQuery bodies, RegimeEngine internals, every page other than the four named (other
pages' KPI tiles were only counted), SalesQuery site/warehouse scoping, the assistant package. **No tests were run**:
the brief forbids running the full API suite and a focused Maven or Vitest run would write build output outside
`docs/enterprise-upgrade/audit/`. All "VERIFIED COMPLETE" statuses rest on named existing tests whose names and
assertions I read, not on a fresh run.

## How it actually works

**Order to cash (sales).** `SalesPage`/`SalesOrderEditor` → `POST /api/sales/orders` (`J/sales/SalesController.java:47`)
→ `Actor.allow("SALES","PLANNER")` (`J/sales/SalesService.java:96`; ADMIN always passes, `J/platform/Actor.java:17-20`)
→ Bean Validation on `SalesCommands.Order/Line` (price ≥ 0, discount 0–100, unit) → idempotent `Store.once` →
`writeLines` converts to base units (`SalesService.java:405-460`) → `sales_orders`/`sales_order_lines` → audit
`SO_DRAFT_CREATED`. Confirm (`SalesService.java:150-178`) checks active customer/products and computes a **credit
warning** (`creditWarnings`, `:493-500`) from `customer_open_balance()` (`M/V46__receivables_refunds_write_offs.sql:249-266`)
plus this order; the order is confirmed regardless. Dispatch (`:270-367`, WAREHOUSE) checks period open, lot
RELEASED, unreserved stock and outstanding quantity, writes `deliveries`, posts COGS/FG and AR/revenue journals and
moves the order to PARTIAL/DELIVERED. Returns (`J/sales/ReturnsService.java:33`) post compensating journals and a RETURN
inspection. Tests: `SalesDocumentsTest`, `SalesUnitsTest`, `CustomerReturnsTest`.

**Quotation.** There is no quotation entity: a DRAFT sales order plays the role (`J/demo/SalesDemoSeed.java:156`).
Editing a draft deletes and re-inserts all lines (`SalesService.java:132`), audit records only the line count (`:144`).

**Credit control.** Limit stored on `partners.credit_limit` (`M/V3__sales_documents_partners_returns.sql:11,16`),
editable by SALES (`J/catalog/PartnerService.java:31-38`). Dunning places credit holds (`M/V47__dunning.sql:193-242`),
but the function comment says "sales never blocks on it" (`:241`) and the sales drawer only shows a notice
(`W/features/sales/SalesOrderDrawer.tsx:138`).

**Dashboards/KPIs.** `/api/state` sections: `DashboardStateSections` (trend and metrics, `J/reporting/DashboardStateSections.java:25-50`)
and `FinanceStateSections` (revenue, WIP, actual vs estimated cost; ADMIN/PLANNER/FINANCE, `J/reporting/FinanceStateSections.java:22-38`).
`OverviewPage` renders them (`W/pages/OverviewPage.tsx:86-122`). `AnalyticsPage` → `GET /api/analytics/operations` (PLANNER,
Colombo-day event counts, max 366 days, `J/analytics/OperationsAnalyticsQuery.java:82-120`; `OperationsAnalyticsTest`).
`ReportsPage` → `/api/reports/costs` and `/journal` (PLANNER, FINANCE; `J/reporting/ReportQuery.java:79-80,140`),
cost-register CSV built client-side up to 5,000 rows (`W/pages/ReportsPage.tsx:25,72-96`). No chart uses literal data.

**Tax (Sri Lanka).** Templates in `J/tax/SriLankaTaxRegime.java` (VAT history 15/8/12/15/18 %, zero-rated, exempt;
2025.1 adds opt-in VAT-SSCL and WHT-SVC) are **seed data** applied into `tax_codes`/`tax_components`/`tax_rate_versions`.
At runtime the rate is read from the DB version effective on the document date (`J/tax/TaxService.java:365-386`);
versions used by recorded tax cannot be back-dated (`M/V25__taxes.sql:160`). Management is MANAGERS-only
(`J/tax/TaxAdminService.java:48` etc.). Tests: `TaxRatesTest`, `TaxTemplateTest`, `StatutoryRegimeTest`, `TaxResolutionTest`.

**Localization.** `W/features/i18n` supports `en-LK` and `si-LK` for ~45 shell keys (`catalog.ts:4-50`, used in 5
files). Business screens are English. Money is `Rs.` + `en-LK` grouping (`W/lib/format.ts:4-5,14`); dates use `en-GB`
(`:7-13`); time zone Asia/Colombo is a constant (`J/platform/Store.java:42`) repeated in 48 backend and 18 frontend files.

**Files.** No document storage exists. Uploads are text bodies only: CSV imports (≤ 2,000,000 chars,
`J/admin/AdminCommands.java:24-25,49-50`), licence files, telemetry CSV. Downloads are CSV via `Content-Disposition`
(`J/tax/TaxController.java:125`, `J/receivables/ReceivablesController.java:223`, etc.) with formula-injection
neutralisation (`W/lib/format.ts:155-178`, `DunningAccessTest#theRunExportsAsCsvWithFormulaTextNeutralized`). PDF is
browser print only (`W/features/receivables/InvoiceDrawer.tsx:345`). No Excel.

**HR / Projects / Portals / DMS.** No code or migration. Adjacent pieces only: `skills`/`user_skills`
(`M/V10__routings_shifts_skills_operations.sql:14-43`), work-centre shift calendars (`:187-253`), operator labour
minutes on MO operations (`:348-362`), maintenance work orders (internal EAM). V52 "workforce and HR basics" is listed
as "in progress" in `AGENTS.md:34`, but nothing for it is on `main`; migrations stop at V48 (`M/V48__payables_settlement.sql`).

## Findings

| # | Severity | Finding | Evidence | Proposed fix |
|---|---|---|---|---|
| 1 | **High (P0)** | Credit limit is **not enforced server-side**. Confirm only warns; the legacy `POST /api/sales` skips the check entirely; dispatch, which books AR, never checks; exposure ignores other confirmed-but-undelivered orders, so several orders each under the limit all pass. The test asserts the warning only. | `J/sales/SalesService.java:165,493-500` (warning), `:66-90` (legacy, no check), `:270-330` (dispatch); `T/sales/SalesDocumentsTest#confirmationWarnsWhenTheCreditLimitIsExceeded` | Tenant credit policy WARN / BLOCK / APPROVAL applied at confirm, legacy sale and dispatch; exposure = open AR + open order value; FINANCE/ADMIN override with reason; lock customer row to serialise concurrent confirmations. |
| 2 | **High (P0)** | Segregation of duties: the **SALES role can set or raise a customer's credit limit**, the control it is subject to. The audit records "changed credit limit" without old and new values. | `J/catalog/PartnerService.java:31-38,73`; `J/catalog/CatalogService.java:149-160` | Restrict `credit_limit` changes to FINANCE/ADMIN (403 otherwise); audit before/after. |
| 3 | High (P1) | Dunning **credit hold never blocks sales**: a customer placed on hold can still be confirmed and dispatched. UI notice only. | `M/V47__dunning.sql:241-242`; `W/features/sales/SalesOrderDrawer.tsx:138` | Use `customer_dunning_hold()` inside the credit policy of finding 1. |
| 4 | High (P1) | **No pricing control**: the client sends any `unitPrice` (zero allowed) and up to 100 % discount; no price list, no discount limit, no approval (approval engine covers only MO/PO/stock adjustment). | `J/sales/SalesCommands.java:66-72`; `M/V8__administration.sql:39`; `J/admin/ApprovalPolicyService.java:70` | Price lists with effective dates; server-defaulted price; per-role discount ceiling; SALES_ORDER approval type above thresholds. |
| 5 | High (P1, specialist) | Printed customer invoice is titled "Invoice" and carries only issuer name and currency. **No seller TIN / VAT registration number or address exists anywhere in the schema**, which a Sri Lanka VAT tax invoice requires. | `W/features/receivables/invoiceDocument.ts:25,59,95`; `M/V25__taxes.sql:69-81`; `M/V42__provisioning_subscriptions.sql:134-140` | Tenant legal profile (legal name, address, TIN, VAT number); "Tax Invoice" layout validated by a tax specialist. |
| 6 | Medium | Dashboard KPI correctness. (a) Revenue filters on journal **`created_at`** against DB-session `CURRENT_DATE`, not `posting_date` in the business zone. (b) "Good output" and yield **sum `good_qty` across all products and units** but are labelled "pieces". (c) Revenue tile hardcodes `Rs.`/`LKR`. (d) Values are untested; `PagedListsTest` checks only that the keys exist. | `J/reporting/FinanceStateSections.java:29-33`; `J/reporting/DashboardStateSections.java:43-46`; `W/pages/OverviewPage.tsx:92-96,112`; `T/reporting/PagedListsTest.java:234-235` | KPI catalogue (formula, unit, period, source); `posting_date` in the business zone; output grouped by UoM; value tests. |
| 7 | Medium | Time-zone handling: Asia/Colombo is hardcoded (48 backend + 18 web files), and several SQL statements use `CURRENT_DATE`, which follows the JVM/DB session zone. On a UTC host, the dashboard windows and `Store.openPeriod(a)` disagree with `Store.today()` between 00:00 and 05:30 Colombo time. There is no per-tenant zone. | `J/platform/Store.java:42,238,259-261`; `J/reporting/DashboardStateSections.java:30,44-46` | Bind the business date from Java instead of `CURRENT_DATE`; tenant time-zone setting; a test with the JVM in UTC. |
| 8 | Medium | Currency is hardcoded as `Rs.` in the UI formatter and server messages, although `tenants.currency` exists. No multi-currency (planned V57). | `W/lib/format.ts:14`; `J/sales/SalesService.java:535-536`; `J/receivables/ReceivablesRules.java:74`; `J/procurement/PurchaseRules.java:151`; `J/payables/PayablesRules.java:145`; `J/tax/WithholdingService.java:473`; `J/accounting/PeriodCloseQuery.java:882`; `M/V1__manufacturing_core.sql:1` | One currency-aware formatter from the tenant currency, front and back. |
| 9 | Medium | Quotation revisions are lost: draft edits delete and re-insert all lines, and the audit stores only the line count, so earlier prices and quantities are unrecoverable. | `J/sales/SalesService.java:132,144` | Quotation entity with immutable revisions (finding 4 / subphase C2). |
| 10 | Medium | i18n is shell-only (~45 keys, 5 consumer files); no Tamil; dates hardcoded `en-GB`, numbers `en-LK`. | `W/features/i18n/catalog.ts:4-50`; `W/features/i18n/locale.ts:1`; `W/lib/format.ts:4-13` | String extraction across pages; `ta-LK`; a missing-key CI test. |
| 11 | Medium | PLANNER can read the full posted journal and financial aggregates (accepted by design in `FinanceRoleTest`; field-level cost visibility is planned for V55). | `J/reporting/ReportQuery.java:140`; `J/reporting/FinanceStateSections.java:23`; `T/accounting/FinanceRoleTest.java:79-81` | Decide in V55: journal FINANCE/ADMIN only, planners get cost aggregates. |
| 12 | Medium | No document or attachment storage at all. Every future feature that needs files (DMS, PLM drawings, expense receipts, portals, supplier CoA) lacks storage, size limits, server-side type validation and malware scanning. | absence: no `MultipartFile`, no documents table; `J/admin/AdminCommands.java:24-25` (CSV only) | DMS foundation (subphase C9) before any upload feature. |
| 13 | Low | Overview "factory floor" ring divides by `machines.length`; with zero work centres `strokeDasharray` becomes `NaN`. | `W/pages/OverviewPage.tsx:328` | Guard against zero. |
| 14 | Low | `ShipmentForecaster` uses `BigDecimal.divide` without a `MathContext`. It is safe only because `HOLDOUT_WEEKS = 4` (division by 4 always terminates); changing it to 3 would throw `ArithmeticException`. | `J/forecasting/ShipmentForecaster.java:13,85` | Pass a scale and `RoundingMode`. |
| 15 | Low (specialist) | The VAT-SSCL template starts 2025-04-01 and folds the 85 % liable share into one 2.125 % rate. There is no SSCL history for earlier periods, even though SSCL applied earlier. The WHT LKR 100,000 monthly threshold is a note, not code. Both are labelled "to verify". | `J/tax/SriLankaTaxRegime.java:46-62,129-130` | Specialist validation; extend rate history if earlier periods are used. |
| 16 | Low | Exports: no Excel; PDF via browser print only; the cost-register CSV stops at 5,000 rows (with a notice). | `W/pages/ReportsPage.tsx:25,86-90`; `W/features/receivables/InvoiceDrawer.tsx:345` | Server-side XLSX and background exports (V56). |
| 17 | Info | `AGENTS.md` says V52 (HR) and V53 are "in progress", but neither has code or a migration on `main`. HR is treated as MISSING here. | `AGENTS.md:34` | Lead to confirm whether a V52 worktree exists before planning HRM. |

No hardcoded chart datasets, `Math.random` or mock values were found in pages or features. All dashboard figures come
from the API.

## Gaps vs the master prompt (most valuable first)

1. **Credit and pricing integrity (P13):** server-side credit enforcement, credit-limit SoD, hold enforcement, price
   lists, discount limits/approval. Release-relevant, because revenue and AR post automatically on dispatch.
2. **Sri Lanka statutory presentation (P21):** tax-invoice format with seller VAT number, tenant legal profile, currency
   and time-zone configuration instead of constants, payroll statutory (EPF/ETF/APIT) once HR exists, Tamil, e-invoicing
   when the IRD publishes a specification, PDPA privacy configuration.
3. **KPI governance (P19):** KPI catalogue, correct date basis, UoM-aware output, value tests; then product and customer
   profitability (data exists: deliveries, COGS, credit notes), factory comparison, budget vs actual (needs FIN budgets),
   Excel/server PDF, scheduled reports, then builders.
4. **Quotations (P13):** quotation document, revisions, validity, convert-to-order, and later portal approval.
5. **CRM core (P13):** leads, opportunities, Kanban, contacts, activities/follow-ups, segmentation, teams/targets;
   later commissions, tickets, contracts.
6. **DMS foundation (P18):** a prerequisite for PLM attachments, HR expense receipts and portals.
7. **HRM (P14):** entirely missing apart from skills, shift calendars and labour minutes. Payroll is blocked on a specialist.
8. **Portals (P17):** need an external identity type, partner-scoped authorisation, DMS and quotations first.
9. **Projects / service (P15):** missing. Customer returns are the only after-sales piece.

## Proposed subphases (commercial domain)

| # | Subphase | Objective | Depends on | Size | Migration | Acceptance criteria |
|---|---|---|---|---|---|---|
| C1 | Credit control | Enforce credit limits and holds server-side with an audited override | — | M | Y (tenant credit policy, override records) | 1) BLOCK policy refuses confirm, legacy `/api/sales` and dispatch over limit with 409; 2) exposure includes open orders; 3) dunning hold respected; 4) only FINANCE/ADMIN change `credit_limit`, audit old→new; 5) override requires a reason and is audited; 6) concurrent confirmations cannot jointly exceed the limit (test) |
| C2 | Quotations and revisions | Quotation document with immutable revisions and conversion to sales order | C3 for defaults (can start in parallel) | L | Y | 1) QT number series; 2) each send creates a read-only revision; 3) convert links QT→SO and refuses expired quotes; 4) printable quote; 5) existing draft-order API unchanged |
| C3 | Price lists and discount policy | Server-side price source, effective-dated; discount ceilings with approval | WF approval engine (add SALES_ORDER type) | L | Y | 1) price defaulted from active list by date/customer; 2) override needs permission and reason; 3) discount above role ceiling routes to approval, which cannot be bypassed via API; 4) below-cost warning; 5) legacy orders unaffected |
| C4 | Localization foundation | Tenant legal profile, time zone and currency-driven formatting; SL tax invoice | Tax specialist for invoice layout | M | Y (tenant profile, zone) | 1) no `Rs.` literal outside one formatter (front and back); 2) no `CURRENT_DATE` in business SQL; tests pass with the JVM in UTC; 3) tax invoice shows seller VAT number and buyer TIN; 4) specialist sign-off recorded; 5) LKR tenants see identical output |
| C5 | KPI catalogue and dashboard correctness | Documented, tested KPIs; fix revenue date basis and mixed-unit output | — | M | N | 1) catalogue lists formula, unit, period, filters and source for every tile; 2) revenue by `posting_date` in the business zone; 3) output grouped by UoM; 4) value tests per tile; 5) zero-machine ring guarded |
| C6 | Interface language coverage | All UI strings in the catalogue; Sinhala complete, Tamil added | C4 | L | N | 1) every page uses `t()`; 2) missing-key test fails CI; 3) `ta-LK` locale; 4) native-speaker review recorded |
| C7 | Profitability and exports | Product/customer profitability, factory comparison, XLSX and server PDF | C5; FIN budgets for budget vs actual | L | N (views only) | 1) product margin = revenue − COGS reconciles to GL for the period; 2) customer margin nets credit notes and write-offs; 3) XLSX matches CSV rows; 4) large exports streamed or backgrounded |
| C8 | CRM core | Leads, opportunities, Kanban, contacts, activities/follow-ups, segments, teams/targets | C2 | XL | Y | 1) lead→customer conversion; 2) configurable opportunity stages with weighted pipeline; 3) activities with reminders in the attention center; 4) optional own-records scoping enforced server-side; 5) tenant-isolation and IDOR tests |
| C9 | DMS foundation | Secure attachments with versions, permissions, size/type validation and an AV hook | SEC (secrets, storage), AV approval | L | Y | 1) upload/download streamed, tenant-isolated; 2) server-side type allow-list and size limit; 3) quarantine until scanned (disabled state visible if no scanner); 4) permission checked on every download; 5) immutable versions |
| C10 | HR basics (V52) | Employees separate from users, departments/designations, attendance, leave, rosters | ORG departments; C9 for documents | XL | Y | 1) employee without login; 2) PII restricted by role; 3) leave request/approval via the approval engine with no self-approval; 4) attendance corrections audited; 5) rosters feed scheduling availability |
| C11 | Payroll (Sri Lanka) | Versioned payroll rules, payslips and GL posting | C10; payroll specialist | XL | Y | 1) EPF/ETF/APIT as effective-dated data, not code; 2) pay run locked after approval; reversal not edit; 3) balanced GL posting with source refs; 4) specialist sign-off; 5) statutory return export |
| C12 | Customer and supplier portals | External identities scoped to one partner | C2, C9, SEC | XL | Y | 1) portal users cannot reach internal APIs; 2) cross-partner and cross-tenant tests; 3) quotation approval; 4) invoice/payment history matches the statement; 5) supplier PO confirmation and invoice submission land as drafts |
| C13 | Projects and service | Projects, tasks, timesheets, billing, warranty, service orders | C10, FIN dimensions | XL | Y | 1) project cost dimension on postings; 2) timesheet approval and cost; 3) milestone invoice via InvoiceService; 4) warranty validated against lot; 5) plan vs actual report |

Recommended order: C1 → C5 → C4 → C3 → C2 → C9 → C7 → C8 → C6 → C10 → C12 → C11 → C13.

## External blockers

- **Sri Lanka tax specialist:** VAT rate history, SSCL base/compounding/history and invoice presentation, the WHT
  threshold, tax-invoice mandatory fields, and VAT return box mapping. Everything is marked "to verify" in code.
- **IRD e-invoicing specification:** not available to the code; adapter blocked.
- **Payroll / legal specialist:** EPF, ETF and APIT tables and returns; employment-law constraints on leave and overtime.
- **Privacy/legal:** Sri Lanka Personal Data Protection Act (No. 9 of 2022) review before storing employee PII or
  opening portals.
- **Translators:** Sinhala review of the full catalogue; Tamil from scratch.
- **Hardware/vendors:** biometric attendance devices; malware scanner (for example ClamAV) install approval; object
  storage choice; e-signature provider; SMTP or email service for scheduled reports, follow-up reminders and portal
  invitations.
