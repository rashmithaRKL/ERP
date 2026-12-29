# Workflow acceptance

A screen alone does not satisfy a business workflow. Each supported command has server authorization, transactional database writes, validation, audit/outbox records and retry deduplication.

| Workflow | Implemented slice | Boundary |
|---|---|---|
| Purchase to stock | Draft multi-line PO in purchase units (exact base conversion) → submit → independent approval (not creator/submitter) → per-line GRN under a delivery note into an active RAW warehouse → quarantine lot per line → incoming QC (fail reverses stock/GRNI and reopens the line) → usable lot → supplier invoice matched to released receipts with quantity/price variances (GRNI released at receipt cost, price variance to PURCHASE_PRICE_VARIANCE, payables = billed) ; cancel with nothing received, close short with reason | Requisitions/RFQs, supplier price lists, payment runs and inventory revaluation of price variances later |
| Supplier return | Return released stock of a receipt lot (≤ received − returned, ≤ unreserved) with reason and debit note → stock out at lot balance value → Dr GRNI (part not yet invoiced) / Dr ACCOUNTS_PAYABLE (part invoiced, debit note), Cr RAW_INVENTORY → PO line returned grows; posted returns immutable | Return shipping documents and supplier credit-note reconciliation later |
| Supplier invoice to payment (V27) | Released receipts → supplier invoice matched in the purchase unit or base unit (exact conversion; price variance vs the order price in that unit) with input tax (recoverable: tax register + Dr INPUT_TAX; unregistered supplier: added to cost) and a due date (default: supplier payment days), or an expense invoice without an order → optional price-allowance debit note (≤ open amount) → payment draft allocated oldest due first or by hand (partial allowed; the rest is a supplier advance) → submit → independent approval per the `SUPPLIER_PAYMENT` policy (not creator, last editor or submitter; threshold/off posts on submit) → posted on the payment date (Dr ACCOUNTS_PAYABLE + Dr SUPPLIER_ADVANCES / Cr bank or cash) → advance applied to later invoices → optional reversal (returned cheque) reopens the invoices | No bank file formats or reconciliation, no withholding tax, no foreign currency, no early-payment discounts |
| Payment run (V27) | Proposal of open invoices due by a date that no other payment plans (one supplier and an amount range optional) → review (untick, pay part) → one draft payment per supplier → each submitted and approved like any payment → CSV of the run; supplier balances and ageing as of a date, open items and statements with a running balance (CSV) | Payments of a run are approved one by one; no bank upload format |
| Planning to purchase | MRP shortages → draft POs in one request, one per preferred supplier (last active supplier the item was ordered from) plus one supplier-less draft the planner completes; MRP incoming = open base quantity of APPROVED/PARTIAL lines | Lead-time offsetting, MOQ and supplier price lists later |
| Sales to delivery | Draft multi-line SO → confirm (credit-limit warning) → MO per SO line from approved BOM → reserve → issue → start → output → final QC → finished stock → per-line partial/full dispatch → revenue/COGS per delivery; cancel (no delivery, no production in progress) or close short | Quotations, blocking credit control and shipping integration later; invoicing, tax posting and receipts are the receivables workflow (V26) |
| Customer return | Return against a delivery (≤ delivered − returned) → quarantine lot at delivered cost → reversing revenue/receivable and COGS journals → RETURN inspection → pass restocks / fail holds | Replacement shipments are new orders; a return posted after its invoice is credited by a return-linked credit note (V26); cash refunds later |
| Material consumption | FIFO reservations → authorized issue → negative raw ledger → positive WIP value | Exact snapshot issue only; unplanned consumption requires a future controlled variance workflow |
| Partial production | Partial good/scrap output → proportional cost allocation → retained WIP → final output → zero WIP | Conversion costs entered per posting; no implicit whole-order cost allocation |
| Quality failure | Incoming failure → supplier return reversal (recorded on an automatic NCR); any failed inspection → held lot + NCR; plan-driven inspections fail on a critical characteristic out of specification | Unsafe dispatch remains blocked until a disposition releases stock |
| Nonconformance disposition (V12) | NCR (automatic or manual; manual on a released lot holds it) → partial dispositions ≤ affected quantity: concession (independent approval) / scrap (QUALITY_SCRAP, QUALITY_LOSS) / return to supplier (warehouse posts the SR document) / rework (RW order → output lot in quarantine → re-inspection releases it) → DISPOSITIONED (hold lifted, MO may complete) → CLOSED | Rework orders cannot be cancelled once opened (recall holds across a genealogy: V14) |
| CAPA (V12) | CAPA from NCRs or standalone → root cause (6M + five whys) → corrective/preventive actions with owners and due dates → start → all actions done → verification by someone other than the owner → closed (or reopened when not effective) | Notifications for overdue actions are attention counts only |
| Genealogy trace (V14) | Any lot, MO, GRN, PO, SO, delivery reference or supplier + receipt dates → backward to receipts/suppliers through every semi-finished level, transfers, rework and customer returns → forward to every order that consumed it, output lots, transfers, rework, deliveries per customer, returns, supplier returns, scrap, maintenance issues and adjustments, with quantity and date per link; depth 1–30, cycle-safe | Serial numbers and expiry/FEFO not modelled; at most 2,000 lots per direction |
| Recall (V14) | Open from suspect lots or supplier receipts (scope forward or forward + siblings) → affected lots/shipments/customers computed → recalculate while open → contain: RECALL NCR per released lot in stock (V12 hold; already-held lots listed) → snapshot frozen → notify each customer (date, contact, notes) → CSV notification list → close when all notified and every held lot dispositioned, or override by a different quality user with a reason. V70: every affected lot carries a recall hold (no QC/NCR release, rework, reservation, issue, transfer or dispatch) until a quality user releases it from the recall with a note or the recall closes | No e-mail sending; lots created after containment (output of orders that consumed the lots earlier, customer returns of earlier deliveries) are not added to the recall |
| Local operations | Same local API/PostgreSQL transaction boundaries | V43 adds a workstation queue for eligible writes. Cloud reconciliation remains planned. |
| Costing | Actual FIFO materials + entered labour/machine → WIP/finished/scrap → dispatch COGS | Manufacturing subledger; full finance and statutory statements later |
| Multi-level BOM | Semi-finished BOM approved first → parent BOM approved (no cycle at any depth) → explosion/where-used/cost roll-up through all levels → copy approved revision to draft → edit → compare → approve | Alternative components, phantom BOMs, effectivity dates and engineering change orders later |
| Parent/child production | Parent MO (draft/approved) → child MOs for semi-finished shortages (due lead time before the parent) → independent approval of each child → reserve/issue/start/output → final QC releases the SF lot into the raw store → parent's ordinary reservation consumes it | Children are not rescheduled or cancelled automatically when the parent changes; capacity is not checked |
| Breakdown to repair (V11) | Operator reports a breakdown (open BREAKDOWN downtime + corrective work order) → a different planner approves (and may schedule) → technician starts (machine MAINTENANCE; refused while an MO is in progress on the machine) → checklist/findings, labour (journalized), spare parts issued FIFO and unused parts returned → complete (machine IDLE, downtime closed) | No approval-policy threshold for maintenance; machine RUNNING/IDLE transitions from production belong to routings (V10) |
| Preventive maintenance (V11) | Plan per machine (calendar days and optional run hours) → due/overdue list → idempotent generation of scheduled preventive orders → start/complete → plan rescheduled from the completion date; cancelling skips the occurrence; meter readings pull run-hour plans forward | Run hours are entered manually (not derived from production yet); generation is a command, not a background job |
| Downtime analysis (V11) | Report/close downtime with reason and planned flag (no overlap per machine) → append-only corrections → Pareto by reason, downtime minutes, MTBF/MTTR per machine for a period | MTBF on shift working time less downtime in it (V16; around the clock without a calendar); OEE availability is V15 |
| OEE and utilization (V15) | Shift calendar + planned stops → planned production time → logged run time (availability) → ideal cycle time × reported count (performance, capped) → good / total (quality) → OEE = A × P × Q per work center and business day; time-weighted plant/week roll-ups; loss waterfall, six big losses, downtime Pareto, quality losses; untimed output and unrecorded days reported as coverage, never as 0 %; planner closes completed days (idempotent) and recalculates with a reason (history kept) | No telemetry or automatic counts; counts belong to the day they are reported; start-up rejects not separable; demo history is backfilled on marked orders |
| Multi-level MRP | Open MO demand → semi-finished netting (stock, QC stock, open/child MOs, safety stock) → planned production → raw/packaging gross demand → netting against stock and incoming purchases → purchase recommendations with order dates, pegged to driving orders → "Create MO" / "Create purchase" | Infinite capacity, lot-for-lot, single bucket per item; sales-line demand for finished goods is not exploded |
| Routing to operations (V10) | Draft routing (operations, work centers, alternates, setup/run minutes, crew, skill, inspection point) → approval by another planner (not author or last editor) → current revision → new MO snapshots it into PENDING operations (planned minutes for the order quantity) → issue readies operation 1 → start (first start starts the order) / setup done / pause / resume / report / finish on the Shop floor, strictly in sequence → time logs per SETUP/RUN interval → output posting limited to the last operation's good quantity, final output after every operation is done | Overlapping operations, splitting an operation across work centers, rescheduling (V13) and labour/machine cost from time logs later |
| Shift calendars (V10) | Shift patterns (overnight, one break) → calendars (plant default, per work-center assignment) → holidays and overtime → available minutes per work center and day from one service (`routing.CalendarService`) | No history of calendar changes; no per-operator rosters |
| Skills (V10) | Skill catalogue → user levels with certification expiry → operations requiring a skill start/resume only for a qualified user; PLANNER/ADMIN override with a recorded, audited reason | No training records or automatic expiry reminders |
| Two-step sign-in (V17) | Profile menu → set up (setup key or `otpauth://` link in an authenticator app) → confirm with password + code → ten recovery codes shown once → next password sign-in stops at the code screen (authenticator or recovery code) → workspace; administrators of a real workspace must set it up before working; an administrator resets a lost phone | No QR image, passkeys or email recovery; no `MFA_ENCRYPTION_KEY` rotation; code attempt limits in memory per process |
| Licensing (V36) | Administrator installs the signed per-site licence file (Administration → Licence) → VALID with "N of M users" → 30-day expiry warning for administrators → GRACE banner for everyone (normally 14 days) → read-only: business writes refused with `LICENCE_READ_ONLY`, every read, report and export still works → a renewed file (upload or signed online renewal) ends read-only mode | No vendor signing key is embedded yet (development keys only, in the demo); no vendor licensing service exists (contract only); the demo runs unenforced |
| Taxes (V25) | Administrator applies a country template (Sri Lanka VAT: standard rate history, zero-rated, exempt; idempotent, edited codes kept) or creates codes → components (optionally compound) with effective-dated rates → settings (prices inclusive/exclusive, rounding per line/document, default and exemption codes) → partner registration/exemption and partner/item default codes → line code resolved (line → valid partner exemption → item → partner → workspace) → `TaxService.calculate` per line and component with document totals per code → estimate in the sales/purchase order drawer; `TaxService.record` writes the register for the invoicing features | Nothing posts tax yet (V26/V27); register and VAT return summary are empty until then; templates are a starting point to be verified by a qualified accountant, no certification is claimed |
| Receivables (V26) | Delivered, not yet invoiced lines of one customer (+ freight/service charge lines) → draft invoice with a live tax preview (SALES or FINANCE) → post (FINANCE): tax recorded, Dr receivables / Cr output tax, charges and the price difference to revenue; dispatch postings unchanged → credit note (allowance per line, or a return posted after the invoice; never above the open amount) → receipt allocated oldest due first (editable, partial) with the rest held as an advance → advance applied later → reversal of a bounced receipt reopens its invoices → ageing as of any date and a customer statement (print, CSV) reconciled to the ledger | A delivery is invoiced whole; no customer refunds, write-offs, dunning, interest, PDF/e-invoices, customer portal or multi-currency |
| Dunning (V47) | Overdue posted invoices → preview as of a date (FINANCE/ADMIN): per customer the highest level reached and not yet sent, blocked customers, below-minimum amounts and disputed invoices left out with the reason → untick customers → issue: run, one letter per customer and each invoice's level recorded append-only, credit hold placed by a hold level → print all letters, CSV, email draft or copied text → hold lifted with a reason; SALES reads runs, histories, holds, blocks and disputes | No interest or fees, no email sending (print, CSV and `mailto:` drafts only); the hold is a warning on the sales order drawer, never a block, and the sales credit-limit warning is unchanged; letters use the tenant's own level texts |

## Defined critical outcomes

1. Competing final-stock reservations: one winner, losing transaction rolls back, no oversell.
2. Duplicate completion key: exact prior result, one production posting.
3. New BOM revisions: approved versions cannot mutate; existing order snapshot remains fixed.
4. Lost HTTP response during material issue: retry same key; successful prior issue is returned. Network fault injection is still pending.
5. Quality-held dispatch: rejected transaction with no stock/accounting side effects.
6. Extra material use: unsupported additional-issue command; no uncontrolled posting path. Consumption variance approval is future scope.
7. Partial output: unfinished quantities/cost remain in WIP; final output clears it.
8. Damaged supplier receipt: incoming failure returns the lot and reverses clearing; PO remainder reopens.
9. Replayed local command: deduplicated by owner/key/action/hash. Distributed inbox replay is future scope.
10. Cross-tenant record/action: 404; cross-tenant foreign keys cannot be formed.
11. Mid-migration failure: PostgreSQL migration transaction rolls back; earlier migration remains applied. Dedicated regression test included.
12. Backup restore: restore script targets a new recovery database and prints reconciliation counts. Execution drill pending because Docker is unavailable here.
13. Closed accounting period: completion/dispatch/receipt postings fail and roll back atomically.
14. Offline inter-factory transfer: unsupported and not advertised. Future implementation must use in-transit custody.
15. Restricted self-approval: denied, including when creator is ADMIN; another authorized user must approve.
16. Purchase invoice above the order price: payables carry the billed amount, GRNI clears at receipt cost, the difference is a balanced purchase price variance; over-billing a receipt is refused.
17. Supplier return after partial invoicing: the uninvoiced part reverses GRNI, the invoiced part reduces payables; GRNI of a fully processed receipt nets to exactly zero (`procurement.SupplierReturnTest`).
18. Legacy single-item purchase orders and receipts migrate to header + line with posted values unchanged (`procurement.ProcurementMigrationTest`).
19. BOM cycle across levels (A → B → A, or deeper): approval rejected with the cycle path; the revision stays a draft.
20. Parent BOM with a semi-finished component that has no approved BOM: approval rejected until the component's revision is approved (bottom-up).
21. Child order for a shortage: quantity = requirement − released stock − open child supply; a second run finds nothing short (409); the same key replays the first result.
22. Child output satisfies the parent: after final QC releases the child's SF lot, the parent's reservation allocates it FIFO with the older stock; issue consumes it.
23. Parent link tampering: changing `parent_order_id` is rejected by the database trigger.
24. Approved routing tampering: updating or deleting an approved routing, its operations or alternates is rejected by database triggers; only an approved revision can be current (`routing.RoutingTest`).
25. Routing self-approval: the author and the last editor of a draft cannot approve it, ADMIN included.
26. Operation sequence: operation N+1 cannot start before N is done; an order not yet released cannot start operations; quantities never exceed the previous operation's good output (`manufacturing.OperationTrackingTest`).
27. One running operation per work center: a second start on a busy work center is refused (also enforced by a unique index on open time logs); a work center under MAINTENANCE refuses starts, and pausing never overwrites MAINTENANCE.
28. Missing, expired or too-low skill: an operator is refused; a planner/administrator starts only with an override reason, recorded on the time log and audited.
29. Orders without a routing keep the exact pre-V10 lifecycle (create → approve → reserve → issue → start → pause/resume → output → QC → close) and never change work-center status.
30. Calendar maths: breaks, overnight shifts split across days, holidays cancelling the shifts that start that day, overtime (including across midnight and on a holiday) counted once, assigned vs plant-default calendars, around-the-clock without a calendar (`routing.CalendarServiceTest`).
31. Overlapping downtime on one machine (a second open event, or a closed event inside another): refused (409); back-to-back events are allowed (`maintenance.DowntimeTest`).
32. Editing or deleting a closed downtime event: refused by the database; a planner's correction supersedes it and records the corrected or withdrawn event, and only effective events count in metrics.
33. Starting maintenance while an MO is in progress or partially completed on the machine (for a routed V10 order: while one of its operations is in progress there, `maintenance.RoutedOperationMaintenanceTest`): refused with the MO number until a planner pauses it; one work order in progress per machine.
34. Self-approval of a maintenance request: refused, also for ADMIN.
35. "Generate due work orders" twice (or retried): one preventive order per plan and due date; a retry with the same key replays the first result.
36. Spare-part issue beyond released, unreserved stock or in a closed period: refused with no ledger or journal rows; returns put parts back into the issuing lot at the issue value and the expense journal nets to the parts actually used.
37. Plan-driven inspection (V12): a critical characteristic out of specification fails the decision even when the inspector chose pass; a non-critical one passes only with a deviation note; inspections without a plan behave as before (`quality.InspectionPlanTest`).
38. Scrap disposition in a closed period: refused, nothing posted (`quality.NcrDispositionTest`).
39. Concession requested and approved by the same person (ADMIN included): refused.
40. Dispositions above the affected quantity: refused; a rejected concession frees its quantity.
41. Rework value conservation: output lot value = input value + material + labour, rework WIP nets to zero per order and the database `CHECK` enforces it; input → output lot links are immutable.
42. CAPA closed by its owner: refused; a different quality user verifies effectiveness (`quality.CapaTest`).
43. Two-step sign-in code step (V17): after a correct password of an account with two-step sign-in on, every route except identity, CSRF, config, sign-out and `/auth/mfa/verify` answers 403 `MFA_REQUIRED`; a correct code completes the sign-in under a new session id; a waiting sign-in expires after 5 minutes (401) (`platform.MfaTest`).
44. Replayed authenticator code: the same 30-second code is refused (409) on a second sign-in; the next code works. A recovery code works once, case-insensitively; replacing the codes makes every earlier code fail.
45. Guessing codes: 5 wrong codes for one account within 15 minutes → further attempts, even with the right code, get 429 until the window passes.
46. Administrator without two-step sign-in in a real workspace: every route except identity, CSRF, config, sign-out, password change and set-up answers 403 `MFA_SETUP_REQUIRED`, also for a user promoted to ADMIN mid-session; an administrator cannot turn it off (409). The demo workspace and the persona switch are exempt.
47. Turning it on needs the set-up secret of this session, the current password and a correct code; the secret is stored only encrypted (`v1:` prefix, never the Base32 secret) and the user's other sessions end.
48. Administrator reset of a lost phone: not for yourself (409), not across tenants (404), not by a non-administrator (403); removes the secret and recovery codes, signs the user out (401 on their next request) and is audited `USER_MFA_RESET`.
49. TOTP arithmetic: the RFC 6238 SHA-1 test vectors, one step of clock drift either way and nothing further (`platform.TotpTest`).
50. Chart of accounts (V24): every company, existing (migration) or new (tenant trigger), has the standard chart with a system account for every posting code and the reserved Phase 4 codes; any other code found in older journal lines becomes a review account (debit balance → expense, credit or zero → liability) (`accounting.ChartOfAccountsTest`).
51. Journal line on an unknown account: refused at commit by the deferred foreign key, the whole transaction rolls back; on a header or inactive account: refused immediately (`accounting.PostingIntegrityTest`). An entry that is both unbalanced and on an unknown code is reported as unbalanced.
52. Posting date inside a closed period (manual journal, reversal, or a direct insert): refused by the service and the database; system postings keep the pre-V24 guard (a closed period covering today refuses them).
53. Manual journal posting rules: fewer than two lines, debits ≠ credits (to the cent), a line with both or neither side, more than two decimals, a header/inactive/unknown account → refused with the line number; drafts may be incomplete (`accounting.ManualJournalTest`).
54. Manual journal self-approval: the creator, the last editor and the submitter cannot approve it, ADMIN included (409; also a database `CHECK`); roles the `MANUAL_JOURNAL` policy does not name get 403; below the policy threshold or with approval off, submitting posts it and audits *auto-approved by policy*.
55. Approve retried with the same key: one MANUAL entry, the stored result is replayed; the key reused for another command → 409.
56. Posted journals are frozen: no edit or cancel (409; the database refuses updates and deletes); a correction is a reversal.
57. Reversal: any posted SYSTEM or MANUAL entry once, never a REVERSAL; same lines with debit and credit swapped, the same reference, dated on or after the original in an open period; a second reversal is refused by the service and the unique index (`accounting.ReversalTest`).
58. Trial balance: total debits = total credits = the sum of every posted line; each account's closing balance equals the sum of its lines; a period trial balance carries opening + movements = closing (`accounting.TrialBalanceAndLedgerTest`).
59. Account ledger: the opening balance before the range and the running balance continue correctly across keyset pages.
60. FINANCE role: reads and writes the Accounting page, closes and reopens periods, reads Costs & reports and the Overview's financial figures; no user administration, policies or operational writes. Every other role gets 403 from `/api/accounting/**` (`accounting.FinanceRoleTest`, `RoleAccessMatrixTest`).
61. Effective-dated rates (V25): the version effective on the document date applies, on both boundary days (the last day of the old rate and the first day of the new one); a document dated before the first version is refused with *no rate effective on …* (estimates show it instead of failing) (`tax.TaxRatesTest`, `TaxTemplateTest`).
62. A rate version used by a recorded tax line cannot be edited or removed, not even directly in the database; no new version may start on or before a document date that already carries tax on that component; a component with recorded tax keeps its compound flag, a code keeps its code and kind; tax lines are immutable; one document records once (`tax.TaxRatesTest`).
63. Rounding: three 0.10 lines at 18 % give 0.06 rounded per line and 0.05 rounded per document; per-document line shares (0.02, 0.02, 0.01) add up to the document total; tax-inclusive prices split the gross so base + tax = gross exactly; compound components are charged on base + earlier tax (`tax.TaxCalculatorTest`).
64. Resolution: an explicit line code wins; a partner exemption applies up to and including its valid-until date and lapses the day after (falling back to the item, partner and workspace defaults in that order); inactive or other-direction defaults are skipped, explicit ones refused (`tax.TaxResolutionTest`).
65. Zero-rated vs exempt: both carry no tax; the VAT return reports zero-rated and exempt bases separately from the standard base, and net payable = output − input tax (`tax.TaxResolutionTest`).
66. Templates: applying twice (any key) creates nothing new; a code the tenant created or edited is kept untouched, and chosen settings stay (`tax.TaxTemplateTest`).
67. Estimates never change an order: totals, `updated_at`, journals and the tax register are untouched (`tax.TaxEstimateAndAccessTest`); only administrators change tax data or read the register/return (403 otherwise), and another tenant's codes, partners, items and orders answer 404.
68. Invoices from deliveries (V26): a delivery is on at most one draft or posted invoice (409 and a partial unique index); its quantity is the delivered quantity less returns posted before posting; posting records the tax per line and component and posts one balanced entry (receivables for the gross less the dispatched net, output tax, charge income, the price difference to sales revenue) while the dispatch entries stay as they were; tax-inclusive prices move the tax out of revenue without changing receivables (`receivables.CustomerInvoiceTest`).
69. Drafts are edited, previewed (nothing stored) and cancelled with a reason, releasing their deliveries; posted invoices are immutable in the database (*issue a credit note instead*); future dates, closed periods, another customer's delivery and a retried key are handled (`receivables.CustomerInvoiceTest`).
70. Credit notes: allowances post sales returns (or the charge's income) and negative tax; never more than what is left on a line or the invoice's open amount; a return posted after the invoice is credited once with only its tax and price difference, a return deducted before posting cannot be credited (`receivables.CreditNoteTest`).
71. Receipts: partial and multiple allocations, oldest due first when none are given, the rest held as an advance (Cr customer advances) and applied later; a reversal on or after the latest allocation reopens every invoice it paid; allocations to another customer's invoice, above the open amount or dated before the invoice are refused (`receivables.ReceiptTest`).
72. Ageing buckets on their boundary days (due today = current; 1, 30, 31, 60, 61, 90 and 91 days past due) and as of past dates (later payments ignored); every customer's statement balance plus delivered-not-invoiced less returns awaiting a credit note equals receivables less customer advances in the ledger (`receivables.StatementAndAgeingTest`).
73. FINANCE and ADMIN act, SALES reads and drafts (403 on post, credit notes and receipts), other roles get 403 and another tenant's documents 404; the `receivables` state key counts overdue invoices and deliveries ready to invoice for those three roles only; the credit-limit warning, the partner directory's open balance and the sales order drawer read the receivables (`receivables.ReceivablesAccessTest`, `RoleAccessMatrixTest`).

74. Profit and loss rolls up chart accounts by posting date with signed contra amounts and comparisons. The balance sheet balances with computed current earnings. Cash book opening plus movements equals closing and agrees with the ledger (`accounting.FinancialStatementsTest`).
75. Period close rejects outstanding blocking checks or required sign-offs, preserves closed sign-offs, and records the checklist snapshot. Test finance/admin roles, tenant isolation and retries (`accounting.PeriodCloseChecklistTest`, `demo.PeriodCloseDemoSeedTest`).
76. Licence signatures (V36): a tampered payload, another key, an unknown or untrusted (`dev-`) key id, a broken signature value, an unknown format version or an online answer offered as a licence is rejected with its code; reformatting or reordering the file keeps it valid (`licensing.LicenceSignatureTest`, `CanonicalTest`).
77. Licence binding: a file for another company, a site that is not one of the company's factories, another installation, or one not yet valid, past its grace period or revoked is refused with 422 and audited `LICENCE_REJECTED`; nothing changes (`LicenceInstallTest`). A licence row edited in the database becomes INVALID, never more valid; installed licences cannot be edited or deleted.
78. States at their boundaries with a fixed clock: VALID until `expiresAt`, GRACE from `expiresAt` for `graceDays`, EXPIRED (read-only) from the end of grace; without a licence EVALUATION for 14 days, then MISSING/INVALID (read-only); a revocation starts the grace period at its revocation time (`LicenceEvaluatorTest`, `LicenceLifecycleTest`).
79. Read-only mode: business writes answer 403 `LICENCE_READ_ONLY` before the controller runs; GET reads, reports, CSV/audit and finance exports, the tax calculation, sign-in/out, password change, every two-step sign-in step (set-up, enable, code, recovery codes, reset), licence install and user deactivation keep working, and no row is deleted or hidden (`ReadOnlyEnforcementTest`).
80. User limit: creating or reactivating an account beyond `maxActiveUsers` is refused with 409 by the database for every writer; deactivation always works; a smaller licence deactivates nobody (`UserLimitTest`).
81. Clock set back: licence dates use the latest trusted time, which never moves back; administrators are warned and `LICENCE_CLOCK_ROLLBACK` is audited; nothing is blocked because of it (`LicenceLifecycleTest`).
82. Online check: only licence id, installation id, app version and active users are sent; a signed OK/RENEW/REVOKE for this licence and installation is applied, a forged, stale (replayed), foreign or oversized answer is rejected, an unreachable or slow server changes nothing and backs off (30 minutes doubling to the interval), and requests never wait for the network (`OnlineCheckTest`).
83. Demo setting: with `app.licensing.enforce=false` nothing is ever read-only and the state is DEMO; the normal profile enforces and never trusts development keys (`ReadOnlyEnforcementTest`).
84. Dunning levels (V47): every tenant starts with three levels (7 days / 1,000, 21 days / 1,000, 45 days / 5,000 with credit hold) from the migration and the tenant trigger; saving replaces the active set in order and refuses duplicate names, days that do not increase and unknown placeholders (409); levels are deactivated, never deleted (`dunning.DunningRunTest`).
85. Level boundaries: an invoice 6 days overdue gets no letter, 7 days the first level, 20 the first, 21 the second, 44 the second and 45 the third; a level whose reaching invoices total less than its minimum falls back to the next lower level or holds the customer back as *below minimum* (`DunningRunTest`).
86. Exclusions: a customer with an active block (until-date on or after the as-of date) and an invoice with an open dispute are left out and listed with the reason; ending the block or resolving the dispute brings them back (`DunningRunTest`).
87. Issue: idempotent (a retry with the same key returns the same run; a second issue of the same customer on the same date is refused with 409 because nothing new is due); runs, letters and lines are append-only in the database; each invoice's level advances, so the next run proposes the next level only when it is reached; a later receipt or reversal changes the next preview, never an issued letter (`DunningRunTest`).
88. Credit hold: a hold level places one active hold per customer, recorded with the letter; FINANCE lifts it with a reason (409 when already lifted); the sales order drawer shows it as a warning only (`DunningAccessTest`).
89. Letters: placeholders are rendered once from tenant and customer data, so a customer name or reference that contains `{{total}}` or markup stays literal; printed letters escape every value (`features/dunning/letters.test.ts`); CSV cells starting with `= + - @` are neutralised; FINANCE and ADMIN act, SALES reads (403 on the preview and every command), other roles get 403, another tenant's records 404, a plan without the FINANCE module 403 `MODULE_NOT_ENTITLED`, and the `dunning` state key reaches ADMIN and FINANCE only (`DunningAccessTest`, `RoleAccessMatrixTest`).
90. Supplier refunds (V48): a refund of a posted payment's advance posts Dr the receiving bank or cash account / Cr SUPPLIER_ADVANCES on its date, never above the open advance (by the command and by the database trigger), never future-dated or dated before the payment; a refund of a debit note's rest posts Dr bank / Cr ACCOUNTS_PAYABLE and is limited to what the supplier owes us (open credits less open invoices) as well as the note's rest; the open advance or note shrinks everywhere (open items, applying the credit, the period-close advance check); a reversal posts the opposite entry today and reopens the credit; the payment cannot be reversed while a refund or write-off of its advance stands (`payables.SupplierRefundTest`).
91. Supplier write-offs: an invoice remainder posts Dr ACCOUNTS_PAYABLE / Cr PAYABLES_WRITE_OFF_INCOME and settles the invoice through a `WRITE_OFF` allocation; an unused advance posts Dr SUPPLIER_ADVANCE_LOSS / Cr SUPPLIER_ADVANCES; neither exceeds what is open (less what draft and submitted payments plan), the tax register and INPUT_TAX are unchanged, and a reversal restores the open amount (`payables.SupplierWriteOffTest`).
92. Write-off approval per the `SUPPLIER_WRITE_OFF` policy (default: above Rs. 5,000, approvers Finance and Admin): at or below the threshold it posts on submit (audited as auto-approved); above it a second person approves, never the creator, last editor or submitter, administrators included (refused by the service and a database CHECK); return to draft, edit, resubmit and cancel with reasons; one write-off in progress per invoice or advance (`payables.SupplierWriteOffTest`).
93. Bulk remainders: only part-paid invoices whose whole remainder is at most the limit, not planned on a payment and without a write-off in progress; one write-off per invoice under the policy; one invalid invoice refuses the whole batch; a retried key returns the same result (`payables.SupplierWriteOffTest`).
94. Statements and ageing still reconcile after refunds and write-offs: the supplier statement's closing balance equals ACCOUNTS_PAYABLE, its advance balance equals SUPPLIER_ADVANCES, and the period-close AP reconciliation check stays OK (`payables.PaymentRunAndBalancesTest`, `demo.SettlementDemoSeedTest`).
95. FINANCE and ADMIN act; PLANNER and WAREHOUSE read refunds and write-offs (403 on every command); other roles get 403 and another tenant's refunds and write-offs 404; the `payables_settlement` state key (write-offs awaiting approval and advances open over 60 days) is sent to ADMIN and FINANCE only; closed periods refuse refunds, write-offs and their reversals (`payables.SupplierRefundTest`, `SupplierWriteOffTest`, `RoleAccessMatrixTest`).

## Multi-level browser acceptance (V7 demo data)

1. **Bills of materials** (planner or admin): filter *Multi-level*; the *PET bottle 500ml · clear* (FG-101) R01 card shows *2 levels*, *1 semi-finished*, a rolled-up cost per unit with the single-level figure below it and level bars. **Structure** opens the drawer: change the quantity, collapse/expand nodes and use *Level 1 / All levels*; **Cost roll-up** and **Where used** tabs. On the preform (SF-001) card, **Structure → Where used** shows FG-101 R01/R02.
2. On FG-101 **Compare** shows R01 → R02: carton changed (20 → 25), yield 99% → 98.5%, cost deltas. On R02 (draft) **Edit** changes a quantity; **Copy to draft** on R01 asks for a new reference (R03 suggested).
3. **Manufacturing orders**: the FG-101 order due in 7 days (approved) shows **Order structure** in its drawer with one child order (SF-001 preform, "Child of …" in the list); the child's drawer shows its parent. The child needs approval by someone other than the planner who created it.
4. **Material planning** (planner, warehouse or admin): the SF-001 preform row (level 1) shows planned production pegged to the draft FG-101 order due in 14 days (and safety stock); **Pegging** lists the orders; *Planned production* → **Create MO** prefills the BOM, quantity, start date and the parent order. *Purchase recommendations* → **Create purchase** prefills the purchasing form.
5. On the draft FG-101 order (due in 14 days), the order structure shows the released preforms already allocated to the earlier order; **Create child orders for shortages** creates a preform child for its full requirement. Material planning then pegs no order demand to the preform; only the safety-stock top-up remains as planned production.

## Routings, shifts and shop-floor browser acceptance (V10 demo data)

1. **Routings & shifts → Routings** (demo.planner): FG-001, SF-001 and FG-101 have approved, *current* R01 revisions; FG-101 also has an R02 draft. Open FG-101 R02: the drawer lists three operations (work center, alternates, setup, run per unit with the rate, crew, skill). **Compare** shows operation 10 changed (run minutes per unit, instructions). The planner authored R02, so the footer says another planner must approve it; as demo.admin **Approve routing** makes R02 current. On R01, **Copy to new draft** suggests R03; **Make current** switches back. The heading's **New routing** opens the operation editor (alternates appear once a work center is chosen).
2. **Shift calendars**: the week grid shows available hours per work center: BM-01/BM-02 on the three-shift *CONTINUOUS* calendar, the others on the *TWO-SHIFT* plant default (day 06:00–14:00 Mon–Sat, evening 14:00–22:00 Mon–Fri, 30-minute breaks); the Poya holiday nine days after seeding is marked, the next Sunday shows 4 h overtime on the plant default. **Exceptions** lists and adds holidays/overtime; the select in each row reassigns the work center's calendar; shift patterns open for editing.
3. **Skills**: catalogue EBM, SBM, IM, QCS, FLT; in the matrix Kasun Silva (operator) holds EBM L3, SBM L2, IM L2, QCS L2 and an expired FLT; click a cell to change the level or expiry, or remove it.
4. **Shop floor** (demo.operator): pick **PK-01**: the FG-001 order's operation 20 *Label, inspect & pack* is running in setup with its elapsed time, planned vs actual minutes and the QCS skill hint; **Setup done**, **Report** (e.g. 2,000 good), **Finish** (remaining of the 4,960 input prefilled). Pick **BM-02**: the urgent FG-101 operation 10 is ready (Start setup / Skip setup); while PK-01 still runs, starting another PK-01 operation is refused. **BM-01** offers FG-101 operation 10 as an *alternate*; **IM-03** (maintenance) offers the preform operation but cannot start it. Orders without a routing keep their order cards below the queue.
5. Open the FG-001 order from its card: the drawer's **Operations** section shows routing R01, operation 10 done (4,960 good, 40 scrap, 295 min planned vs 4 h actual) and operation 20 running. **Record output** above the last operation's good quantity is refused; the final output needs every operation finished.
6. As demo.planner on the Shop floor, **Start** on the FG-101 operation (SBM required, the planner lacks it) asks for an override reason; the time log and audit trail record it. An operator without the skill sees "A qualified operator must start this operation".

## Maintenance browser acceptance (V11 demo data)

1. **Maintenance** as *demo.operator* (Kasun Silva): the summary shows one open breakdown (IM-03) and one overdue plan (BM-01). **Request maintenance** (heading) with "Machine stopped: Yes" on a running machine creates a corrective order *awaiting approval* and an open breakdown; the drawer says it awaits a different planner.
2. As *demo.planner* (Dilini Fernando): open that order → **Approve** (optionally with a window and technician). **Plans** → *Overdue* shows *Monthly blow-moulding service* (BM-01) → **Generate due orders** (*Due today or overdue*) creates one scheduled preventive order; running it again reports that the plan already has an order.
3. As *demo.maintenance* (Ruwan Wickramasinghe): **Work orders** → *In progress* shows the IM-03 hydraulic repair: record checklist/findings, **Log labour**, **Issue parts** (SP-001 bearing), return one, then **Complete work**: IM-03 becomes idle and its breakdown closes. Starting the BM-01 preventive order is refused while BM-01 production is in progress (pause it first as the planner).
4. **Downtime**: the Pareto lists breakdown, changeover, material shortage, quality hold, no operator and utilities minutes for 30 days; reliability shows MTBF/MTTR per work center; as planner **Correct** a closed event and tick *Show corrected events* to see the superseded original.
5. **Work centers**: PK-01 shows its completed repair in **Maintenance & history**; a machine drawer offers **Report breakdown**, **Report downtime**, **Meter reading** and (planner) **Correct status** (refused while a work order is in progress). The **Overview** attention panel and the bell show open breakdowns and overdue preventive work.

## Quality management browser acceptance (V12 demo data)

1. **Quality control → Inspection plans** (any role; quality/admin edit): *500ml bottle · final release* (4 characteristics, 2 critical) and *HDPE resin · incoming*. Open one: characteristics with limits, sample sizes, critical flags and defect codes; below, the defect-code catalogue.
2. **Inspections** (demo.quality): filter *Passed* and type *Incoming*; the 500 kg HDPE resin receipt → **Measurements** shows three readings per variable characteristic and the CoA check. A pending final inspection of a bottle lot shows *Plan applies*: **Inspect lot** asks for 5 wall-thickness readings; entering 0.38 marks it red, disables *Pass* and explains that a nonconformance will be raised.
3. **Nonconformances**: a CRITICAL `DIM` NCR from the failed return inspection, DISPOSITIONED: scrap 100 and rework 200 (link to the RW order, completed; its output lot released after re-inspection). A CRITICAL `LEAK` NCR is OPEN: as demo.quality **Add disposition** (e.g. use as is 20 → pending approval; scrap the rest); switch to demo.admin to **Approve** the concession (demo.quality cannot approve its own). **Open CAPA** from any NCR.
4. **Rework**: the completed RW order shows input/output lots, labour and label material, and the lot genealogy table. **Inventory → Lots** → the rework lot drawer shows *Reworked by RW-…* under *Quality*.
5. **CAPA**: *Bottle wall thickness below specification at the shoulder* is IN_PROGRESS with one action done and one overdue (red). The overview *Needs your attention* panel and the bell list the open critical NCR and the overdue CAPA action. As demo.quality mark the overdue action done and **Send to verification**; as demo.admin **Verify effectiveness** (the owner cannot).
6. Roles: demo.warehouse sees all tabs read-only and posts the supplier return of a RETURN_TO_SUPPLIER disposition (**Post return**) on a purchased lot.

## Production schedule browser acceptance (V13 demo data)

1. **Production schedule** (demo.planner): the summary shows the published run (`SCH-…`), late and unscheduled orders and one pin honoured. The run selector lists the published run and the superseded first run; the toolbar shows who published it, the horizon (28 days from the run time) and *alternates on*.
2. **Gantt, week zoom**: one row per work center (BM-01/02 on the three-shift calendar, IM-01..03 and PK-01 on the plant two-shift calendar). Grey bands are non-working time (nights on two-shift work centers, Sunday), the **Poya holiday** (today + 9 days; use the → arrow) is a labelled band on every row, **IM-03** shows a hatched *DT-…* block (the open breakdown, assumed 8 hours) and **IM-01** the preventive maintenance window. Operation bars are split at breaks and shift ends; the red line marks *now*; the running FG-001 packing operation is striped. **Day** zoom shows hours; the timeline scrolls sideways and the labels stay.
3. **Colour by lateness**: the 30,000-bottle rush order due today is red on BM and PK. **Orders → Late** lists it with its projected finish and *late by*; the **Overview** *Needs your attention* panel and the bell list it too. **Unscheduled** lists orders without a routing; *Estimate duration* (e.g. 240 minutes) and **Run scheduler** → the new draft schedules that order as one bar on its work center.
4. **Pins**: the PET order's *Label & pack* bar has a dashed outline and a pin mark (*Customer collection slot*). Select another not-started bar → **Pin / move** (keyboard: Tab to the bar, Enter, then the button): pick an alternate work center or a later start → *Pin operation* with *Run again* checked → a new draft opens with the bar at the pinned place. A start before the previous operation can finish is refused with the reason; dragging a bar sideways or to another row opens the same dialog prefilled.
5. **Compare with published** on the draft: newly late / later / earlier orders and the moved operations (work center and start before and after). **Publish**: the previous run becomes *Superseded* (still selectable, unchanged); publishing an older draft is refused.
6. **Capacity load**: per work center and day, scheduled vs available minutes (hover a cell); closed days are grey, busy days amber; add a holiday under Routings & shifts and reopen the published run: the affected days turn red (overloaded) until the next run.
7. Roles: demo.operator (and any VIEWER account) sees **Production schedule** read-only (published run only, no run, pin or publish buttons; other roles do not see the page). On the **Shop floor**, each work center lists its next operations from the published schedule with their scheduled start; the order drawer shows *Published schedule (SCH-…): projected to finish …* (planners also see the draft projection).

## Traceability and recall browser acceptance (V14 demo data)

1. **Traceability & recalls → Genealogy** (any role): search `LPT-R2611-31` and pick the lot. Backward: the goods receipt (delivery note `DN-LPT-261126`) of a purchase order from Lanka Polymer Trading. Forward: issued 245 kg to the preform order → SF lot (9,950) → issued 6,000 to the bottle order (with labels) → FG lot (5,980) → deliveries `DN-RCL-2611-01` (Ceylon Beverage Industries, 2,000) and `DN-RCL-2611-02` (Island Consumer Products, 1,500). Quantities show on every link; select a node for its details; switch to **Indented tree**; **Trace sales order** from a delivery node re-roots the explorer.
2. **Inventory → Lots** → any lot → **Trace genealogy** opens the explorer on that lot.
3. **Recalls**: *rPET resin LPT-R2611-31 · non-food-grade flake* is CONTAINED (CRITICAL): 3 lots held by RECALL NCRs (resin, preforms, bottles) — the NCR links open them in Quality control (status QUARANTINE); Customers: Ceylon NOTIFIED (date, contact, notes), Island PENDING; **Export notification list** downloads the CSV. The overview panel and the bell show *1 recalled customer to notify*.
4. As demo.quality: **Record notification** for Island. **Close recall** now asks for an override (held lots without a disposition) and is refused for demo.quality, who opened the recall; as demo.admin close it with an override reason — or disposition the three RECALL NCRs (e.g. scrap) first and close without one.
5. As demo.quality open a new recall from a trace node (**Open recall**) or **Recalls → Open recall** by supplier and dates: the drawer lists the affected lots and customers; **Recalculate**, then **Contain** or **Cancel recall**. demo.warehouse sees recalls read-only (no action buttons).

## Performance (OEE) browser acceptance (V15 demo data)

Figures are those of a fresh demo database (the history is relative to the day the V15 seed ran; it does not move with the calendar afterwards).

1. **Performance (OEE)** as *demo.planner* (14 days, by day): the stat row shows a plant OEE of about 59 % with availability ≈ 71 %, performance ≈ 84 %, quality ≈ 99 % and about "38 of 84 work-center days measured"; the coverage strip shows ≈ 53 % of planned time measured, ≈ 90 % of output timed and 78 closed work-center days (13 days × 6 work centers; yesterday and today are open, dashed outline in the heatmap).
2. **Heatmap**: BM-02 ≈ 72 % with one bad day nine days ago (≈ 51 %: a 7-hour breakdown), IM-01 ≈ 69 %, PK-01 ≈ 40 % (starved by BM-02: high performance, low availability, *Unrecorded idle time* warnings), BM-01 *untimed* (only output of orders without a routing), IM-02 / IM-03 *n/m* (nothing recorded) except IM-02's no-operator day (0 %: scheduled, a recorded stop and no run), Sundays *not scheduled*. No cell shows 0 % for a holiday or an unmeasured day.
3. Select the BM-02 bad day: the drawer shows the time bar (run, setup, breakdown 420 min …), the working intervals of the three-shift calendar, the BREAKDOWN event under *Downtime in shift time*, MO-DEMO-OEE operations with ideal minutes per unit and performance, and *Closing history* (version 1, closed by Dilini Fernando). **Recalculate this day** asks for a reason (a blank one is refused); with a reason it records version 2 and keeps version 1 as superseded.
4. **Close a day** (page heading): pick yesterday → the toast confirms; the heatmap column loses its dashed outline. Closing it again leaves it unchanged. Today cannot be closed.
5. Change a shift pattern in **Routings & shifts** (for example the day shift ending at 15:00), return to Performance: closed days keep their figures; the day drawer warns that the calendar changed since closing and offers the recalculation.
6. **Loss waterfall** (calendar → shift → planned → run → net run → fully productive), **Downtime by reason** (breakdown first), **Six big losses** (start-up rejects *Not measured*), **Quality losses** (good rate from operation reports, untimed output, post-production scrap dispositions and rework from the V12 demo, reported apart from the OEE), **Utilization** per work center and **Data coverage and quality** (untimed output on BM-01, nothing recorded on IM-03, unrecorded idle on PK-01; *Open day* opens the drawer). Switch to *By week* and to 90 days: weekly cells are time-weighted roll-ups.
7. **Overview** (any role): the *Factory floor* panel shows yesterday's plant OEE with A · P · Q and the measured share, or "Not measured". **Work centers** → a machine drawer shows *OEE · last 7 days* with *Open in Performance*.
8. Roles: *demo.operator* and *demo.quality* can read every endpoint (the page is listed for ADMIN, PLANNER, MAINTENANCE, QUALITY and VIEWER); only planners and administrators see **Close a day** / **Recalculate** (the API returns 403 otherwise).

## Phase 2 integration browser acceptance (V16)

1. **One attention model**: the Overview *Needs your attention* panel, the bell's count and the attention center list the same groups and counts for each persona; as *demo.operator* nothing links to a page the operator cannot open (no purchasing or planning items).
2. **Tabs follow the URL**: open **Maintenance → Downtime**; the address shows `?tab=downtime`, a reload keeps the tab, and a link from the attention center opens its tab directly. Switching tabs replaces the URL, so **Back** leaves the page instead of stepping through tabs.
3. **Machine status history**: on the **Shop floor** (demo.operator) pick a work center whose badge says *Idle* and start a ready operation (or start an order without a routing in the cards below), then pause it. **Work centers** → that work center → *Recent history* shows *Idle → Running (production)* and *Running → Idle (production)* with the order number and the operation ("Op 10 …: setup started"), next to maintenance and manual changes.
4. **MTBF on working time**: **Maintenance → Downtime** → *Reliability*: MTBF per work center uses its shift working time less the downtime inside it (BM-01/BM-02 three shifts, the others two shifts); the note under the table explains it, and the work-center drawer's *MTBF · 30 days* agrees.
5. **Shop floor counts**: a work center running an order without a routing shows *1 running* and "incl. 1 order without a routing" in its chip, and its queue says the order is worked below under *Orders without a routing*. Routed operation cards read *Step 2 of 2 · Op 20* (the FG-001 packing operation on PK-01).
6. **Page headings**: every page shows at most one primary action in its heading and exports only where a list is exported.
7. **Roles**: as *demo.maintenance* (Ruwan) the navigation lists Production schedule (read only: no *Run scheduler*), Shop floor, Work centers, Maintenance and Performance; a VIEWER account (create one under **Administration → Users**; the demo has no viewer persona) opens Maintenance read-only. No page shows an access error on load for any persona (the matrix is in `docs/FEATURES.md`; `RoleAccessMatrixTest` covers all eight roles).
8. **Stale schedule**: as *demo.planner* start or pause an operation on the Shop floor, or report downtime on a work center; **Production schedule** then says *The published schedule SCH-… may be out of date: N changes … since it was run*, and the Overview / bell show the same item. **Run scheduler** and **Publish** clear it.
9. **Maintenance and paused orders**: put an order without a routing on hold, start a maintenance work order on its work center (Maintenance → work order → **Start**), then try **Resume** on the order card: it is refused with *Machine is under maintenance* until the work order is completed (routed operations behave the same).

## Two-step sign-in browser acceptance (V17)

The demo workspace is exempt from the administrator requirement and enters through the persona switch, which never asks for a code, so the demo exercises set-up, recovery codes, turning it off and the administrator's reset. The demo personas have random passwords and two-step sign-in needs the current password, so first give one persona a known password:

1. As *demo.admin* (Nimal Perera): **Administration → Users** shows a *Two-step* column; every demo user reads *Off* (administrators of a real workspace read *Required* until they set it up). Open *Dilini Fernando* → **Reset password** → **Reset password** and copy the temporary password.
2. Avatar (**Open profile menu**) → *Dilini Fernando* (Production planner): the *Set a new password* screen asks for the temporary password and a new one (16+ characters) → **Save and continue**.
3. Avatar → **Two-step sign-in** → **Set up two-step sign-in**: the dialog shows a setup key in groups of four, the account (`demo.planner@dexlanka.test`, time-based, 6 digits) and an *Open in an authenticator app on this device* link (there is no QR image). Add the key to an authenticator app, enter its 6-digit code and the new password → **Turn on two-step sign-in**. A wrong code or password shows the error under the fields.
4. Ten recovery codes (`abcde-fghij`) appear with *Shown once* and **Copy codes** → **I saved my codes**: the toast says two-step sign-in is on and other sessions were signed out. The avatar menu now reads *Two-step sign-in · on*; the dialog subtitle shows *On since … · 10 recovery codes left*.
5. **Replace recovery codes**: password + current code → ten new codes are shown once; the earlier ones no longer work.
6. **Turn off** (planner only; administrators of a real workspace do not see it): password + code → the toast confirms and the menu item loses *· on*. Turn it on again for the next step.
7. Avatar → *Nimal Perera*: **Administration → Users** shows Dilini's *Two-step* as *On*; open her: *Two-step sign-in: On since …* and **Reset two-step sign-in** → confirm. The row returns to *Off*. **Audit trail** lists *Two-step sign-in turned on*, *Recovery codes replaced*, *Two-step sign-in turned off* and *Two-step sign-in reset by an administrator*. The button is absent on your own row (use the profile menu).
8. Switching to Dilini again needs no code: the persona switch is not a password sign-in.

Production (or any non-demo workspace, with `MFA_ENCRYPTION_KEY` set and `MFA_REQUIRED_FOR_ADMINS` left at `true`):

1. The bootstrap administrator signs in with email and password: instead of the workspace the *Set up two-step sign-in.* screen appears (*Administrators of … sign in with a password and a code from their phone*). Steps 3–4 above, then **I saved my codes** opens the workspace. Until then every other request answers 403 `MFA_SETUP_REQUIRED`; **Sign out** is available.
2. Sign out and sign in again: after the password the *One more step.* screen asks for the code → **Verify and continue** opens the workspace. **Lost your phone? Use a recovery code** accepts one recovery code once (the audit trail records *Recovery code used to sign in*). Five wrong codes within 15 minutes show *Too many incorrect codes. Try again in N minutes.*; after 5 minutes without a code the sign-in starts over.
3. The administrator's dialog (avatar → **Two-step sign-in**) says administrators must keep it on and offers only **Replace recovery codes**. A second administrator resets a lost phone from **Administration → Users**; the reset administrator sets it up again at the next sign-in. Other roles opt in from the profile menu.

## General ledger browser acceptance (V24 demo data)

Personas: *demo.finance* (Sanduni Rajapaksa, Accountant, new in the profile menu) and *demo.admin* (Nimal Perera). The demo seed created four accounts and four manual journals dated today.

1. Avatar (**Open profile menu**) → *Sanduni Rajapaksa* (Accountant). The sidebar's *Business* group lists **Costs & reports** and **Accounting**; Overview, Inventory, Manufacturing orders, Shop floor, Quality control, Traceability & recalls, Work centers and Administration (organization tab only) open read-only without access errors. The Overview shows *Sales revenue*.
2. **Accounting → Chart of accounts**: an indented tree (Assets › Inventories › Materials inventory …, Liabilities › Cost clearing …, Equity, Income, Expenses) with type, normal side, *System* / *Header* / *Contra* tags and balances as *Rs. … Dr/Cr*. *Electricity and water* (`UTILITIES_EXPENSE`) shows Rs. 182,450 Dr (the diesel accrual was reversed); header rows show their sub-accounts' total. Change *Balances as of* to yesterday: the demo journals disappear from the balances. Type `INSUR` in the search box; tick **Show inactive**.
3. **New account** → code `SECURITY_EXPENSE`, name *Security services*, type *Expense*, parent *EXPENSES · Expenses* → **Create account**: the ledger drawer of the new account opens (*No postings in this range*). **Edit account**: the code is editable while unused, and the parent picker offers only active header accounts of the same type (never the account itself or one of its sub-accounts).
4. Open **GRNI · Goods received not invoiced** (system): **Edit account** keeps code and type disabled (*A system account…*), the name can be changed; there is no **Deactivate** button. Open *Electricity and water* → **Deactivate** → refused: *Account UTILITIES_EXPENSE has a balance of Rs. 182450.00; bring it to zero before deactivating it*.
5. In a ledger drawer: opening balance, debits, credits, closing balance; lines oldest first with a running balance and a *Source* badge (System posting / Manual journal / Reversal). Set *From*/*To* to narrow it: the opening balance changes. Click a line → the entry dialog shows its lines and, for a system posting such as an opening-stock entry on `RAW_INVENTORY`, **Reverse entry** (do not reverse stock entries in the demo unless intended: reversal corrects the ledger only).
6. **Journals** tab (opens on *Awaiting approval*): the prepaid-insurance journal waits for approval; the policy note says every manual journal needs a second person (an administrator or a finance user). Open it: lifecycle *Submitted*, lines with totals, activity; Sanduni created and submitted it, so there is no **Approve** button and the drawer says it waits for someone else.
7. **Drafts** → the insurance-expense draft → **Edit**: add a line, watch the balancing bar (*Out of balance by Rs. …*, **Add balancing line**), remove it again (Ctrl+Delete removes the focused line, Enter on the last line adds one) → **Save draft**. Then **Submit** → the journal moves to *Awaiting approval*.
8. **New journal**: posting date today, narration *Security services for November*, line 1 `SECURITY_EXPENSE` debit 45000, line 2 `ACCRUED_EXPENSES` credit 45000 → the bar shows *Balanced* → **Save & submit** → toast *… submitted successfully; a second authorized person must approve it*. An amount such as `1.005` is outlined in red and saving says *amounts are numbers with at most two decimals*.
9. Avatar → *Nimal Perera*: the bell and the Overview's *Needs your attention* list *3 manual journals await your approval* (prepaid insurance, insurance expense, security services); the card opens **Accounting → Journals**, each attention-center row opens that journal's drawer (`?tab=journals&journal=…`). Open the security-services journal. **Approve & post** → status *Posted*, *Approved … by Nimal Perera*, **View entry of …** shows the posted MANUAL entry. The trial balance now includes it.
10. Back as Sanduni: **Posted** → the electricity accrual → **Reverse**: reversal posting date (today by default, never before the journal's date), reason → the journal becomes *Reversed* and the *Electricity and water* balance drops by Rs. 182,450. Reversing again is not offered; the *Reversed* tab lists the diesel accrual and this one.
11. **Trial balance**: *As of a date* (today) lists every account with activity; the status reads *Debits equal credits* and the totals strip shows equal debit and credit balances. *For a period* with *From* = the first of the month shows opening Dr/Cr, period debits/credits and closing Dr/Cr. **CSV** downloads `trial-balance-…csv`; clicking a row opens the account ledger.
12. **Periods** tab (also for administrators under **Administration → Accounting periods**): close a period ending yesterday → a new journal dated yesterday is refused on submission (*The financial period covering … is closed*); system postings today still work. Reopen it with a reason.
13. As Nimal: **Journals** → **Change** next to the policy note → set *Only above (LKR)* = 50000 → **Save policy**: a new 10,000 journal posts on **Save & submit** (*no second approval needed by policy*); larger ones still wait. **Administration → Audit trail** lists *Manual journal auto-approved by policy*, *Journal entry reversed*, *Ledger account created*, *Approval policy updated*.
14. Roles: as *demo.planner* the sidebar has no Accounting entry and `/accounting` shows *Accounting requires a finance role*; `GET /api/accounting/accounts` answers 403. **Costs & reports** opens for Sanduni and Dilini. At 390 px the journal editor stacks each line into a card (account, debit/credit, memo) and the drawers stack their tables; dark mode keeps tags, badges and the balancing bar readable.

## Taxes browser acceptance (V25 demo data)

The Sri Lanka VAT template is applied to the demo workspace (prices exclusive of tax, rounding per document). Figures below are those of a fresh demo database. No document posts tax in V25: the register and the VAT return are empty by design.

1. As *demo.admin* (Nimal Perera): **Administration → Taxes** (last tab; the address shows `?tab=taxes`). **Tax codes** lists `VAT-EXEMPT` (Exempt, 0 %), `VAT-STD` (Standard, **18 %** today, 1 component) and `VAT-ZERO` (Zero-rated, 0 %), each *Active* and *Template*, accounts `OUTPUT_TAX` / `INPUT_TAX`.
2. Click `VAT-STD`: the drawer shows *From the LK country template*, *Defaults on 6 items · 6 partners*, and component **1. VAT** with its rate history: 18 % from 1 Jan 2024 (*Current*, open-ended), 15 % 1 Sep 2022 – 31 Dec 2023, 12 % 1 Jun 2022 – 31 Aug 2022, 8 % 1 Dec 2019 – 31 May 2022, 15 % from 1 Nov 2016 (*Past*). **Add rate** → 1 Jan 2030, 19 %, note "Test" → a *Scheduled* row appears; **Remove** on it → confirm → gone. The drawer now says the code was edited (re-applying the template leaves it alone).
3. Compound components on a code of your own: **New tax code** → code `TEST-LEVY`, kind Standard, applies to Sales, first component "Levy", 10 %, effective 1 Jan 2026 → **Create tax code**. Open it → **Add component** "Surcharge", *The base plus earlier components (compound)*, 5 %, 1 Jan 2026 → *Rate today* reads 15.5 % (10 % + 5 % of 110 %). **Edit code** → *Inactive* → **Save code** (codes are never deleted).
4. **Settings and templates**: *Tax settings* shows *Exclude tax*, *Per document*, exemption code `VAT-EXEMPT`, sales and purchase defaults `VAT-STD`, "Template LK applied". The *Country template · Sri Lanka VAT* panel carries the amber note **"A starting point to be verified by a qualified accountant; no certification is claimed."**, the three code chips, the rate notes and the *Applied* badge; **Apply again** → toast "…created none, updated none, kept VAT-STD" (the edited code is kept; nothing is overwritten).
5. **Tax register**: the empty state reads *No tax has been recorded yet…* and explains that customer and supplier invoicing (receivables/payables) will fill it; **Export CSV** is disabled. **VAT return**: last month by default; output tax, input tax and net payable all Rs. 0.00 with the same empty-state note. Change the dates to a range ending before it starts → the hint asks for a valid range.
6. **Sales orders** → open *RFQ-CBI-0193* (Ceylon Beverage Industries, draft): below *Order lines* the **Estimated tax** block shows `VAT-STD` (VAT 18 %) base Rs. 660,520.00, tax Rs. 118,893.60, total including tax Rs. 779,413.60, and "Rates effective <today> · prices exclude tax · rounded per document · codes from item default. The order total stays Rs. 660,520.00." **Edit draft**, change a quantity, save: the estimate follows.
7. Open *LFD-2026-118* (Lanka Fresh Dairy): the estimate shows `VAT-EXEMPT` (Exempt) base Rs. 93,800.00, tax Rs. 0.00 and "codes from partner exemption". Open *PO-ICP-7741* (Island Consumer Products): 18 % on the three lines.
8. Scroll to the **Customer directory** on the same page: the *Tax* column shows *tax-registered* chips, *not registered* for Island Consumer Products and *exempt to 31 Dec <next year>* for Lanka Fresh Dairy. **Tax** on Island Consumer Products (administrators only) → *Registered for VAT / tax* → **Save tax profile**; the chip turns green. **Tax** on Lanka Fresh Dairy → clear the certificate reference only → *An exemption needs both a certificate reference and a valid-until date*.
9. **Purchasing** → open any Lanka Polymer Trading order: **Estimated tax** shows *Input tax* at 18 % on the resin lines; the **Supplier directory** has the same *Tax* column and button.
10. **Products & materials** → FG-001 → *Overview* → **Tax defaults**: *Sales tax code VAT-STD*, *Purchase tax code None · workspace or partner default*; **Edit** (administrators) changes them. **Administration → Audit trail** lists *Tax template applied*, *Partner tax profile updated*, *Item tax defaults updated*, *Tax rate version added/removed*.
11. Roles: as *demo.planner* the order drawers show the same estimates, the Products drawer shows the tax defaults without **Edit**, the directories have no **Tax** button, and **Administration** shows only the organization tab. Phone width (390 px): the estimate table and totals stack in one column; the Taxes sub-tabs scroll horizontally.

## Receivables browser acceptance (V26 demo data)

Personas: *demo.finance* (Sanduni Rajapaksa, Accountant) and *demo.admin* (Nimal Perera). The demo seed posted invoices from existing demo deliveries: Ceylon Beverage Industries (DN-DEMO-1 and DN-DEMO-3, paid by a bank transfer Rs. 150,000 above the invoice), Island Consumer Products (DN-DEMO-S1, DN-DEMO-S2 and a freight line of 2 trips at Rs. 9,250; a Rs. 3,900 allowance on the caps; a Rs. 120,000 cheque), Lanka Fresh Dairy (tax-exempt, dated 40 days back), Serendib Foods (75 days back) and a Serendib draft for DN-DEMO-4. Amounts depend on the demo orders; check them against the drawers rather than fixed figures.

1. Avatar → *Sanduni Rajapaksa*. The sidebar's *Business* group lists **Receivables**. The bell and the Overview list *2 customer invoices are overdue* (each row opens its invoice: `/receivables?status=overdue&invoice=…`) and *N deliveries are ready to invoice*.
2. **Receivables**: the summary strip shows the overdue amount, open invoices, deliveries to invoice and unapplied advances (Rs. 150,000). **Invoices** opens on *Open* (Island partly paid, Lanka Fresh Dairy and Serendib posted); *Overdue* lists Lanka Fresh Dairy (*… days overdue*, 1–30) and Serendib (31–60); *Drafts* the Serendib draft; *Paid* Ceylon. Search `PO-ICP` or pick a customer to filter.
3. Open the Island invoice: lifecycle *Draft → Posted → Partly paid → Paid* at *Partly paid*; figures (total, open), facts (*Recognized on dispatch*, *Price difference*, *Charges*, *Credited* Rs. 3,900 + tax, *Paid* Rs. 120,000); lines with tax per line (the freight line shows *Charge · Sales revenue*); **Tax recorded** by code (`VAT-STD`, 18 %); the credit note and the payment rows open their drawers; **Posted entry** shows Dr receivables / Cr output tax, sales revenue.
4. Open the Lanka Fresh Dairy invoice: the tax is `VAT-EXEMPT` (Rs. 0), the bottle line is 1,200 (the 300 returned bottles were deducted). Its *Due* tile reads *… days overdue* in red.
5. **Drafts** → the Serendib draft: *Tax (calculated now)* is a live preview; **Edit**: tick or untick deliveries, change the invoice price of a line, **Add charge** (description, quantity, unit, price, income account, tax code) and watch *Tax and totals* update; **Save draft**. **Post invoice** → toast *INV-… posted successfully*; the invoice moves to *Open* and DN-DEMO-4 no longer appears as ready to invoice. A second draft for the same delivery is refused.
6. **New invoice** → choose a customer marked *· N deliveries to invoice* → tick deliveries → **Save draft** → the draft opens. **Cancel draft** with a reason → *Cancelled*; its deliveries are ready to invoice again.
7. On a posted invoice → **Credit note** → *Price or quantity allowance*: enter a net amount on a line (more than *Left to credit* is outlined in red and refused) and a reason → **Post credit note** → the credit note drawer opens (lines, negative tax, entry Dr sales returns and output tax / Cr receivables); the invoice's open amount drops. When a customer return was posted after the invoice, the dialog offers *Customer return* instead.
8. **Receipts** → **Record receipt**: customer Island, amount above its open balance → the allocation table fills oldest due first; edit an amount (over the open amount → red, refused); *Kept as advance* shows the rest → **Post receipt** → the receipt drawer opens. **With advance** tab: the Ceylon receipt → **Apply advance** (pick a date) once Ceylon has an open invoice. **Reverse receipt** with a date and reason → *Reversed*; the invoices it paid are open again.
9. **Customer balances**: ageing per customer (Current, 1–30, 31–60, 61–90, Over 90, Unapplied, Balance, Not invoiced) with totals; change *As of* to 30 days ago and the later documents disappear; tick *Include customers with nothing open*. Click Island → the **statement**: opening balance, invoices, credit notes and payments with a running balance, closing balance, ageing at the end date and *Reconciliation to the ledger*. **Print** opens the browser's print dialog with only the statement; **CSV** downloads `customer-statement-<date>.csv`; statement lines open their documents.
10. **Sales orders** → an Island order → *Deliveries*: the *Invoice* column shows the invoice number (a link to the Receivables page) and *Invoiced · partly paid*, or a *not invoiced* chip. The **Customer directory** shows *Delivered (net)* and *Open balance*.
11. Avatar → *Nimal Perera*: the same page and actions. **Administration → Audit trail** lists *Customer invoice posted*, *Credit note posted*, *Customer receipt posted*, *Customer receipt reversed*. **Administration → Taxes → Tax register** now lists `CUSTOMER_INVOICE` lines and negative `CUSTOMER_CREDIT_NOTE` lines.
12. Roles: as *demo.planner* the sidebar has no Receivables entry and `/receivables` shows *Receivables require a finance or sales role* (`GET /api/receivables/invoices` answers 403). A SALES user (create one under **Administration → Users**; there is no SALES demo persona) reads every tab, creates, edits and cancels drafts, and sees no **Post invoice**, **Credit note** or **Record receipt** button. At 390 px the summary strip is two-up, the tab strips scroll, page tables scroll sideways with a sticky first column, drawers and dialogs stack their tables into cards and the charge lines into one column; dark mode keeps badges, overdue amounts and the totals bars readable.

## Customer invoice printing (V61)

1. As finance, open the partly paid Island invoice in **Receivables → Invoices**.
   Choose **Print / Save PDF**. Save the A4 document from the browser's print dialog.
2. Compare the PDF's original net, tax and total against the invoice drawer. Check
   the freight description, selling quantities and unit prices, tax breakdown, invoice
   and due dates, and billing details. The PDF contains the customer copy only.
3. Open a draft and a cancelled invoice and check that neither offers printing.
   Open a paid invoice and check that the print action remains available.
4. Print an issued invoice with enough lines to span several pages. Check that
   the column headings repeat, the invoice number appears on every page, and all
   lines appear in order with one set of totals.

## Payables browser acceptance (V27 demo data)

Personas: *demo.finance* (Sanduni Rajapaksa, Accountant) and *demo.admin* (Nimal Perera); *demo.planner* and
*demo.warehouse* read only. The demo seed (dates relative to the day the demo database was created) recorded: a PET
resin order from Lanka Polymer Trading received in 25 kg bags, released by quality and invoiced in bags with VAT
(`LPT-INV-30917`); an electricity and water invoice without an order from *Meegoda Power & Water Services (demo)*
(`MPW-2611-0457`, due within the week); an overdue die-cutting tool repair invoice from EcoPack Corrugators
(`EPC-SRV-1182`); a posted payment to Lanka Polymer Trading that settles the resin invoice and keeps Rs. 50,000 as an
advance; and a cheque payment for the EcoPack invoice submitted by Sanduni and awaiting approval.

1. Avatar → *Sanduni Rajapaksa*: the sidebar's *Business* group lists **Payables**. The summary strip shows payments
   awaiting approval (1, none awaiting *her*: she submitted it), the amount due in the next 7 days and the overdue amount.
2. **Supplier invoices** (opens on *Open*): the EcoPack invoice reads *overdue* in red with the days late; the Meegoda
   invoice is *Due …* in amber; the tab counts show open/due/overdue. Search `EPC` and the supplier filter narrow the list.
3. Open the resin invoice (tab *Paid* or *All*): *Lines* shows `8 bag at Rs. 13,000` and `= 200 kg`; *Input tax* lists
   `VAT-STD`; *Settled by* shows the payment; *Postings* list GRNI/ACCOUNTS_PAYABLE and INPUT_TAX lines.
4. **Match order invoice** → choose an order with released receipts (or none: the select says so) → each receipt starts
   in the purchase unit when it converts exactly; switch a line to the base unit and back; change a price and watch
   the variance; the *Input tax* panel recalculates on the server. **Expense invoice** → Meegoda, two lines to
   *UTILITIES_EXPENSE*, blank due date → **Post invoice**: the invoice opens with its due date = invoice date + 14 days.
5. In the EcoPack invoice drawer → **Debit note** → allowance 5,000, reason *Late repair allowance* → **Post debit
   note**: *Settled by* lists `DN-…`, the open amount falls by the allowance plus tax (an allowance above the open
   amount is refused with a message).
6. **Payments** → **New payment** → Meegoda, amount below the invoice total: the allocation fills oldest due first and
   the bar says *Fully allocated*; raise the amount above the open total: *… held as a supplier advance*; type an
   allocation above *Open to pay*: the field turns red and saving is refused → **Save & submit**: *submitted
   successfully; a second authorized person must approve it*. The drawer shows *Waiting for an administrator or a
   finance user who neither created, edited nor submitted it*.
7. Avatar → *Nimal Perera*: the bell and the Overview list *2 supplier payments await your approval* and
   *1 supplier invoice is overdue*. **Payments → Awaiting you** → the EcoPack cheque →
   **Approve & post**: status *posted*, *Postings* show Dr ACCOUNTS_PAYABLE / Cr BANK on the payment date.
8. The Lanka Polymer payment (*Posted*) shows *Advance open Rs. 50,000*: **Apply advance** → an open invoice of that
   supplier (record one in step 4 if none) → **Apply**. Then **Reverse** a posted payment with a reason: its invoices
   are open again and *Settled by* shows the reversed rows.
9. As Nimal: the policy note → **Change** → *Only above (LKR)* 100000 → **Save policy**: a new 10,000 payment posts on
   **Save & submit** (*no second approval needed by policy*).
10. **Payment runs** → **New payment run** → due by a week ahead: one group per supplier with every open invoice not
    already on a payment; untick one, change an amount → **Create … draft payments** → the run drawer lists one draft
    per supplier; **CSV** downloads the run (lead: do not click Export/CSV on the demo PC unless a file download is
    acceptable).
11. **Balances & ageing**: one row per supplier with anything open, buckets *Not yet due / 1–30 / 31–60 / 61–90 /
    Over 90 days*, credits, balance and *Not invoiced*; the totals strip agrees with the rows. Open Lanka Polymer
    Trading: *Open items* (invoices, the advance under *Credits to apply*, receipts not invoiced) and **Statement**
    (opening balance, invoice credits, payment debits, running balance, closing balance; the note mentions the
    advance held beside it).
12. **Purchasing** → the resin order → *Supplier invoices* shows the due date and *Tax, payments and debit notes in
    Payables*; the **Supplier directory** has a **Payables** button per supplier that opens the supplier drawer.
13. Roles: as *demo.planner* or *demo.warehouse* the page shows every tab read-only (no *New payment*, *Match order
    invoice*, *Debit note*, *Approve*); as *demo.operator* there is no Payables entry and `/payables` says *Payables
    require a finance, planning or warehouse role*. At 390 px wide the tabs scroll, tables scroll sideways inside
    their panel and the dialogs stack their fields; dark theme keeps the overdue/amber colours readable.

## Financial statements browser acceptance (V28 demo data)

1. As **demo.finance** (Sanduni Rajapaksa), open **Accounting → Profit & loss**. Set From and To to the demo period,
   choose **Previous period**, expand a header, then open a ledger and verify its dates. Change the date range and
   use **Show zero balances** to expose unused accounts.
2. Open **Balance sheet**, set the same period end and compare with an earlier date. Find **Current earnings** and
   compare total assets with total liabilities and equity. Use **Print** to view just the statement.
3. Open **Cash book**, select Bank and then Cash, and compare opening, movements and closing against each ledger.
   Open a movement to see its journal entry. **Print page** prints the current page. CSV uses the selected date range.
4. Open **Period close** for the previous period. Follow a check link, return, and sign off an open task with a note.
   Confirm the actor and timestamp appear. If a blocking item remains, confirm the close button stays disabled and
   the reasons are visible.
5. Switch to **demo.admin** to manage task templates. Check the tab layout at desktop and 390 px in both themes.

## Finance integration browser acceptance (V29)

1. As **demo.finance**, open **Accounting → Taxes**. Verify **Tax codes**, **Settings and templates**, **Tax register**
   and **VAT return** load. In a draft code form, enter a missing tax account and confirm the chart-of-accounts error.
   Use a valid posting account to save. As **demo.admin**, confirm **Administration → Taxes** still opens.
2. Post a manual journal dated in an earlier open period. In **Costs & reports → Posted journal**, set both date
   filters to the posting date and check the displayed date. Close the period in the isolated demo, then verify
   **Accounting → Periods** counts the entry and its debit total in the earlier period.

## Phase 5 first-wave browser acceptance

1. As **demo.planner**, open **Operations analytics**. Compare the default range and a single past day.
   Check that the daily counts reconcile to their totals and the controls fit at phone width.
2. Open **Demand forecasts**, choose a finished good, and change the as-of date and horizon. Check shipment
   provenance and coverage. For an item with insufficient history, the page shows the reason and omits predictions.
3. Switch to **demo.operator**. Confirm both navigation entries are hidden and both direct URLs restrict access.
4. In **Administration → Organization**, switch **Interface language** to Sinhala and reload. Check the picker,
   navigation groups, shell actions and document language. Repeat after switching back to English.

## Local telemetry browser acceptance (V33)

1. As **demo.admin**, open **Administration → Telemetry imports**. Select a work center, enter a source
   key, and choose a JSON file using the example in the tab.
2. Choose **Preview import**. Check that the total, new and already-recorded counts match the file.
   Confirm the observations list changes only after **Confirm import**.
3. Preview the same file again and check that the event is already recorded. Change the state while
   keeping the source and event ID and verify the preview reports a conflict.
4. Check the recorded and observed timestamps and find **Telemetry observations imported** in **Audit trail**.
   Compare the work center’s current status before and after import.
5. Switch to **demo.planner** and confirm the Telemetry imports tab is hidden.

## Phase 5 integration browser acceptance (V34)

1. As **demo.planner**, open **Analytics**, apply an earlier 30-day range and copy the address. Open it in a
   new tab: the same range loads. Edit the address to a range over 366 days or ending in the future: the
   page falls back to the last 14 days without an error.
2. Open **Demand forecasts**, choose a finished good, a horizon of 8 weeks and an earlier as-of date. Reload:
   the same item, date and horizon load. Open `/forecasts?item=<id>&asOf=2099-01-01&horizonWeeks=40`: today
   and 4 weeks are used and the address bar drops the two invalid values.
3. In **Products**, open a finished good: **Demand forecast** opens its forecast. A raw material has no link.
   In **Material planning**, open a pegging dialog: an order requirement for a finished good links to its
   forecast. As **demo.warehouse**, neither link appears and `/forecasts` is restricted.
4. As **demo.admin**, import a telemetry file for one work center (V33 steps), then open that work center
   in **Work centers**: **Telemetry observations** lists it, newest first, with **Load more** beyond 10 rows
   and **Manage telemetry imports** opening the filtered Administration tab.
5. As **demo.operator**, open the same work center: the observations are listed without the manage link.
   Check the drawer and the forecast filters at 390 px wide and in the dark theme.

### Forecast and telemetry accessibility (V59)

1. Open a forecast with more than eight displayed weeks. Using the keyboard, move through
   each page of **Historical and forecast weekly quantities** and check that every chart
   value has a table entry. Sort by week and by quantity. Dates sort chronologically and
   quantities numerically.
2. In **Telemetry imports**, check that **Source key** and **Observations file** have short
   accessible names and separate descriptions. Choose a JSON file and check that its name
   and observation count appear in the live description. Use the keyboard to preview and
   confirm the import. Verify that preview does not record observations.
3. Tab through the forecast controls at desktop and phone widths in both themes. Check
   that the focus indicator is visible and secondary instructions remain readable.

## Licensing browser acceptance (V36)

The demo runs licensing unenforced (*Demonstration*) and trusts development-signed licences. Create files with the development tool (repository root; needs Java 21 like the API): `npm run licence:dev -- keygen` once, then restart the demo API so it trusts the new `dev-local` key.

1. As **demo.admin**, open **Administration → Licence**: state *Demonstration*, no licence, *Licence request details* with the company, the site `demo-plant` (Homagama factory), the installation ID and the active users; nothing is blocked. **Administration → Users** shows "N active users".
2. `npm run licence:dev -- sign --site demo-plant --users 25 --days 365`, then **Install licence**: drop the written `dev-licensing/DEV-….licence.json` on the box (or pick it). The page shows *Valid*, the licensee, the site, the expiry and days left, 14 days' grace and "N of 25 users"; the audit trail has *Licence installed*. Change one character of the file and install it again: *The licence signature is not valid…* (`LICENCE_BAD_SIGNATURE`) and *Licence file rejected* in the audit trail; the valid licence stays.
3. Expiry warning: `sign --site demo-plant --days 20` and replace: the admin sees the amber banner *Licence expires soon* with **Manage licence**; switch to **demo.planner**: no banner. The bell lists the same notice for the admin only.
4. Grace: `sign --site demo-plant --valid-from 2026-01-01T00:00:00Z --expires <a date 3 days ago>` and replace: everyone sees *Licence expired: grace period* with the date the workspace becomes read-only and "Your data is safe…"; writes still work.
5. Read-only: stop the demo API and start it with `APP_LICENSING_ENFORCE=true` (and `APP_LICENSING_EVALUATION_DAYS=0`), then sign in again. Install a licence that ends in two minutes with no grace (`sign --site demo-plant --expires <now + 2 minutes, UTC> --grace 0`); after it expires reload: the red *Read-only workspace* banner says the data is safe and can be viewed and exported, **New …** buttons and form **Save** are disabled with that tooltip, and a write that is still attempted answers the same message. Lists, drawers, reports and every CSV export work; **Administration → Users → Deactivate** works, **Add team member** is disabled. Without a licence at all (no file installed) the same start shows *No licence* read-only.
6. Install a renewed file (`sign --site demo-plant --days 365`): the banner disappears and writes work again; the licence history lists every file. With `--users 2`, **Add team member** is disabled with the limit explanation and reactivating a user is refused with *Your licence allows 2 active users…*.
7. Restart the demo normally (without the variables) afterwards. Check the Licence tab and banner at desktop width and 390 px, in dark mode and with the keyboard (the drop box is a button).

## Backups browser acceptance (V35)

The demo shows a clearly labelled sample status (nothing is backed up in the demo). The scripts themselves are accepted on a Windows server (see *Windows server* in `docs/deployment/OPERATIONS.md`, including the recorded drill).

1. As **demo.admin**, open **Administration → Backups** (`/settings?tab=backups`): the note *Demo status: sample values*, four cards (*Last successful backup* "N h ago" with its time and size, *Next backup* tomorrow 01:30 "Daily at 01:30 (server time)", *Last restore drill* "Passed" with RPO and RTO, *Retention* "14 daily · 8 weekly"), **Recent backups** with 14 daily runs (one *Failed* with its message in red), **Last restore drill** (result, RPO, RTO, backup, outcome) and **How to restore** (drill and `-ReplaceLive` commands, no restore button). No attention item about backups in the bell (the sample is healthy).
2. As **demo.planner** or **demo.finance**: Administration shows no Backups tab and `GET /api/admin/backups` answers 403; `/api/state` has no `backups` key.
3. Check the section at desktop width and 390 px (cards stack, tables scroll or stack, commands wrap), in dark mode and with the keyboard (tabs, table paging).
4. On a Windows server (or the drill environment): after the backup task has run, the cards show the real backup; stop the task for two days (or edit `status\backup-status.json` in a test installation) and the bell shows the red *No successful backup in the last 48 hours* item linking to Administration → Backups; a drill older than 90 days shows the amber *Restore drill older than 90 days* item.

## Site and warehouse access browser acceptance (V37)

1. As demo ADMIN, open **Administration → Site access**. Confirm site metadata and the warehouses
   associated with each site. Change the fictional site's display name and confirm the same site ID
   appears in the licence request details.
2. Find the scoped warehouse demo user and review their grants. Set one warehouse directly, save
   and check the audit trail. With the user signed in elsewhere, verify that session must sign in again.
3. As the scoped demo user, verify that the assigned warehouses, lots, ledger and counts are
   available. Use an explicit warehouse ID outside the assignment and confirm access is refused.
   Sign in as ADMIN again and confirm the company-wide dashboard and inventory still open.
4. As the scoped warehouse user, start a whole-warehouse count, record quantities and submit it.
   Review and post it as a company-wide reviewer. Repeat a request with its idempotency key and
   confirm it only records the change once.
5. Use a fresh demo at 390 px and try keyboard navigation. Check the empty grants message and the
   licence read-only notice. Test direct navigation to a company-wide page and the API state route.

## Statutory tax browser acceptance (V41)

1. Sign in as Finance and open **Accounting → Taxes → Regime versions**. Preview the pending Sri
   Lanka version and inspect the effective dates and kept codes. Apply it in the demo, reload and
   check the application history.
2. In **Withholding**, find **Sahana Tooling Services (demo)** and review the code and certificate for
   payment reference `STS-DEMO-PAY`. Check gross, withheld and net amounts in **Payables**. Download
   the certificate as Finance and check the audit record. A planner sees the payment amounts.
3. In **Statutory schedules**, choose the dates covering the demo payment, open the withholding
   schedule, and compare totals and ledger movement with the payment. Download the CSV. Check VAT
   input, VAT output and levy summaries for the same period.
4. Reverse the demo payment in a fresh test database. The certificate changes to *Cancelled* and
   the schedule shows the reversal on its posting date.

## Provisioning and subscriptions browser acceptance (V42)

1. Use the **Platform operator** demo persona. Open **Workspaces**, inspect **Serendib Workshop** and
   its plan history, then open **Plans** and **Audit**.
2. Provision a fictional disposable workspace. Confirm the first administrator's temporary password
   appears once. Reissue it before claim, then sign in as that administrator and change the password.
   The operator's reissue action becomes unavailable.
3. Suspend and reactivate the disposable workspace with reasons. Verify the original admin session
   must sign in again. Confirm both transitions appear in the platform audit.
4. As the trial admin, check **Administration** for plan, seat and trial information. Load a direct URL
   for an excluded module and confirm the module is unavailable. As the original demo admin, load the
   same module and confirm the operator endpoints deny access.
5. Exercise trial expiry with a disposable workspace and confirm the read-only banner, available
   exports and blocked writes. Repeat while signed-licence read-only applies to check both policies.
6. Check the operator and trial screens at 390 px, navigate by keyboard, and verify the demo role switch.

## Site access with subscriptions browser acceptance (V37 with V41–V42)

1. From the profile menu, switch between every persona: the seven workspace roles, **Nimashi Wijesinghe** (scoped),
   **Platform operator** and **Trial workspace**. The scoped persona opens Inventory only, the operator the console
   only, and each switch shows only that account's data.
2. As the scoped persona, open `/operator` and `/accounting` directly: the first shows *Platform operator access
   required*, the second returns to the scoped Inventory. Open a lot: no traceability or quality section appears.
3. As the operator, put the demo workspace on a plan without Quality, then as ADMIN open a lot: *Trace genealogy* is
   hidden and Traceability is not in the navigation. Restore the plan. Give the trial workspace a scoped user in
   **Administration → Users → Manage access**, end its trial, and confirm the scoped user sees the read-only banner and
   cannot start a count, while reads still work.

## LAN write queue browser acceptance (V43)

1. As Warehouse or the scoped warehouse persona, open a count sheet while connected. Disconnect
   the browser, enter quantities and select **Save counts**. Open **Write queue** and confirm that
   the entry is pending. Count submit waits for the saved quantities to be accepted.
2. Reconnect under the same account. Confirm the entry is sent and the count reflects the saved
   quantities. Repeat with a response deliberately dropped after the server accepts the request.
   The second attempt uses the same key and the count is recorded once.
3. Hold a saved write, reload while connected and confirm it survives in the same browser, then
   switch to a different demo account and check its queue is separate.
4. While one account holds a saved count entry, update that line from another session. Reconnect
   the first account, confirm the old value does not overwrite the newer value and review the
   conflict. Discard the old entry and reopen the count to enter any required correction.
5. Repeat with **Shop floor → Report** on an active operation. Check the queue display at 390 px
   and confirm that approved writes, password changes and operation finish still require the API.
   Use fictional data for the entire walkthrough.

## Windows installation acceptance (V44)

Run on a clean Windows x64 host (Windows 10 1809+ or Server 2019+) with the approved Java 21 x64 ZIP,
PostgreSQL 17 x64 binaries ZIP, WinSW x64 executable and Inno Setup 6.3+. macOS covers the builder
(`npm run test:installer`), the packaged JAR and the static script checks; everything below needs Windows.
Keep the Setup log and `logs\install.log` for the record, and confirm neither contains a password or key.

Use the [unattended setup and read-only Windows verification script](../../deploy/windows/installer/README.md#verify-on-a-disposable-windows-host)
to collect the service, ACL, port, firewall, web and schema results on a disposable host.

**Release build**

1. `py -3 -m unittest discover -s deploy/windows/installer -p "test_*.py"` passes (21 tests), and
   `npm run test:api` passes with no skip for `WindowsScriptsTest.everyScriptParsesInWindowsPowerShell`.
2. `build-release.py` succeeds with the real vendor inputs and their SHA-256 values. Confirm the vendor
   ZIPs contain no `~`, `{`, `}`, trailing dot or space, or device names (check EDB's pgAdmin folder),
   and that `%TEMP%\is-XXXXX.tmp\payload\` plus the longest manifest path stays under 260 characters.
3. With `--iscc`, `DexLanka-ERP-<version>-x64.exe` is produced. For a signed build, pass a `$q`-quoted
   `--sign-command` and check that `Get-AuthenticodeSignature` reports `Valid`.

**Fresh single-PC installation**

4. Setup asks for elevation; an x86 or ARM64 Windows is refused. `Assert-StagedBundle` passes, which
   also proves Inno extracted every payload subfolder, and the Setup log shows 64-bit PowerShell.
5. Install with an email containing `+` and the default ports, then rerun with other ports
   (for example 8443 and 5433). A port already in use is refused with a clear message.
6. `sc.exe qc dexlanka-api` shows the WinSW executable under Program Files, `NT SERVICE\dexlanka-api`,
   a dependency on `dexlanka-postgresql` and automatic start; `sc.exe qfailure dexlanka-api` shows
   restarts at 60 s, 60 s and 300 s; PostgreSQL runs as `NT SERVICE\dexlanka-postgresql`. WinSW logs
   appear under `%ProgramData%\DexLankaERP\logs\api` without access errors.
7. `icacls`: the one-time password file is SYSTEM and Administrators full control plus read for
   `NT SERVICE\dexlanka-api` only (a standard user cannot open it); `keys\db` is SYSTEM and
   Administrators only; program files are SYSTEM and Administrators plus read for both services.
8. In the browser at `http://127.0.0.1:<port>/`: the login loads with no CSP errors in DevTools;
   responses carry CSP, `Referrer-Policy: same-origin`, `nosniff` and `X-Frame-Options: DENY`; hashed
   assets are `immutable`, the shell is not cached, scripts are `text/javascript`, fonts `font/woff2`.
   Deep links such as `/accounting?tab=...` reload, `/api/nope` is a JSON 404, `/assets/..%2f..` is a 400.
9. Print a customer statement, a financial statement and a tax schedule: each keeps its styling.
10. Sign in with the one-time password, complete the password change and two-step setup, then delete
    the password file. With no `DexLankaERP-Api-Https-Lan` rule, another PC cannot reach the API.

**Interrupted installation**

11. Stop setup during the service stage and rerun with the same email and ports: it completes without
    new secrets. A different email, or a different release while the install marker exists, is refused.
12. Rerunning on a completed installation takes the upgrade path; without a backup key it stops with
    the "install the public backup key" message.

**Backups**

13. A fresh install with a PEM public key takes the first encrypted backup and registers
    "DexLanka ERP daily backup". A key that is not PEM is refused and leaves no key file behind.

**LAN mode**

14. `Install-ErpServer.ps1 -LanAddress <ip> -LanSubnet <cidr> -LanHost <name> -TlsKeyStoreFile <p12>`
    prompts for the certificate password and its HTTPS health check passes on a stock host (compare
    `[Net.ServicePointManager]::SecurityProtocol` before and after). `/7` and `/0` are refused before
    any change; `192.168.10.20/24` is stored as `192.168.10.0/24`.
15. The firewall rule's address, port and application filters show the LAN IP locally, only the subnet
    remotely, TCP on the API port, Domain and Private profiles, `java.exe` and edge traversal blocked.
    A client inside the subnet on a Private network connects; one outside it, or a Public profile, is
    blocked. Rerunning updates the rule, a same-named rule from someone else is refused, and `-Remove`
    deletes it. The session cookie is `Secure` and HSTS is present.

**Upgrade, rollback and restart**

16. The next release's setup against this installation takes the pre-upgrade backup, swaps the JAR,
    passes the web check, removes `installer-pending.json` and updates the scripts.
17. A forced health-check failure (for example a broken JAR) rolls back the JAR and database; the next
    run starts a new upgrade, and a failed rollback blocks reruns.
18. After a reboot both services start on their own and the API waits for PostgreSQL. Where Group
    Policy enforces `AllSigned`, record whether the unsigned scripts run (they may need signing).

Not settled without Windows: recursive `ExtractTemporaryFiles`, `Set-NetFirewallRule -InputObject` with
filter parameters, the default TLS protocol of Windows PowerShell 5.1, the WinSW v2/v3 XML schema and
log location, and Group Policy execution policy. Record each result here.

## Installed Phase 3 integration (V45)

Use the installed product on a disposable test host. Prepare a scoped warehouse user with
MFA, a trial-enabled workspace and a count sheet. Use fictional records for the walkthrough.

1. Queue a count entry during a workstation outage. Expire the test subscription and let
   the session lapse. Reconnect and sign in with both factors. Before renewal, the write
   must remain unapplied and the count and audit history must show no change.
2. Renew the subscription, then retry the queued entry. Check that the original key and
   quantity are used and that the count and audit history record the entry once.
3. Repeat with a response lost after the server saves the count. Revoke the user's warehouse
   grant, reauthenticate, and retry. The original response is unavailable outside the scope.
   Restore the grant, sign in and retry. The original response is returned without a second write.
4. Repeat the release upgrade, rollback, reboot and restore checks from the Windows acceptance
   checklist. Verify the queue against the same origin after the successful upgrade and rollback.

## Customer refunds and write-offs browser acceptance (V46)

Use the seeded finance and administrator personas and fictional records.

1. As Sanduni, open **Receivables → Refunds**. Open the Ceylon Beverage refund and check
   the advance remaining and its journal. From the source receipt, try refunding more than
   the remaining advance, then record a small refund and reverse it with a reason.
2. Open **Receivables → Write-offs**. Check the posted Island write-off and the Serendib
   write-off awaiting approval. Verify Sanduni cannot approve her own submission.
3. Switch to Nimal, approve the Serendib write-off from its drawer and check the lower
   invoice balance. Reverse the entry and check that the balance reopens.
4. Open the customer statement and compare the postings with **Accounting → Period close**.
   Check the invoice tax lines and the posted and reversed amounts. A SALES user can
   open Receivables but cannot read refunds or write-offs.

## Dunning browser acceptance (V47 demo data)

Personas: *demo.finance* (Sanduni Rajapaksa, Accountant) and *demo.admin* (Nimal Perera). On top of the V26 receivables
demo, the V47 seed issued one run as of the day it ran, as the accountant, to every customer due: Lanka Fresh Dairy
(*Second notice*) and Serendib Foods (*Final notice*, which put Serendib on credit hold). After the run it opened a
dispute on the first Island Consumer Products invoice (the freight charge) and blocked Ceylon Beverage Industries for
60 days. Amounts depend on the demo orders; check them against the drawers rather than fixed figures.

1. Avatar → *Sanduni Rajapaksa* → **Receivables** → **Collections** (`/receivables?tab=collections`). The summary shows
   *Due for a letter today* (Rs. 0.00 on the seeding day), *Credit holds 1*, *Blocks · open disputes 1 · 1* and the
   *Last run* `DR-…` with 2 letters. The note under it says that no interest or fees are charged and nothing is emailed.
2. **Due now** (the default view for finance): *As of* is today and cannot be set in the future. On the seeding day no
   customer is due; *Not proposed* lists Lanka Fresh Dairy and Serendib as *already sent*, and an overdue Island invoice
   with the dispute under *Disputed invoices left out*. Each row opens the customer's dunning history.
3. Make a customer due: **Invoices** → **New invoice** → a customer without a letter (for example Island Consumer
   Products) → **Add charge** Rs. 5,000 → invoice date and **Due date** 30 days back → **Save draft** → **Post**. Back on
   **Collections → Due now** the customer is listed with the level its invoices reached (*L2 · Second notice* for 30
   days), its overdue invoices and the total; untick and tick it (the count and total in the toolbar follow), **Select all** / **Clear**.
4. **Issue letter** → the dialog lists the letters, the total and the holds to be placed → optional notes → **Issue 1
   letter**: the toast names the run and its drawer opens (`?run=`). Retrying is safe; the customer is no longer due.
5. Run drawer: *As of*, letters, total, holds; click a letter row to show it below (*To*, *Subject*, the letter text
   with each invoice line). **Print letter** and **Print all letters** print one letter per page without the app around
   it; **CSV** downloads `dunning-run.csv`; **Email draft** opens the mail program with the subject and text (nothing is
   sent by the application); **Copy text** shows *Letter text copied successfully.*
6. **Runs** lists the seeded run and the new one, newest first; a row opens its drawer.
7. **Credit holds**: Serendib *on hold* with its run and level and *Overdue now* in red. Before lifting, open **Sales
   orders** → a Serendib order: the drawer shows *Credit hold (dunning): …* with a *Dunning history* link; nothing on
   the order is blocked (warning only). Back in **Credit holds** → **Lift** → a reason (5–400 characters) → *Credit
   hold lifted successfully.*; *Include lifted holds* shows it with the reason; the sales order warning is gone.
8. **Blocks & disputes**: Ceylon's block (*active*, until-date, reason) and Island's dispute (*open*). **End** the
   block and **Resolve** the dispute with a reason; **Block a customer** (customer, until-date, reason) and **Open a
   dispute** (customer, then one of its open invoices, note) add new ones. *Include ended* / *Include resolved* show
   the history.
9. A customer's history (`?history=`, from any row): hold and block notices with **Lift hold** / **End block**, open
   invoices with *Level reached* and dispute (**Dispute** / **Resolve** per row; a row opens the invoice drawer),
   letters (a row opens the run), hold and block history; **Statement** opens the customer statement; **Block
   dunning** when no block is active.
10. **Dunning levels**: the three default levels with the placeholder list. Set the second level's days below the
    first → *Level 2: days overdue must be more than level 1's …*; put `{{foo}}` in a letter → the server's message
    names the unknown placeholder; **Add level**, move it up or down, remove it; **Save levels** → *Dunning levels saved
    successfully.* Issued letters keep the text they were sent with.
11. Avatar → *Nimal Perera*: the same tab and actions. **Administration → Audit trail** lists *Dunning run issued*,
    *Customer placed on credit hold*, *Credit hold lifted*, *Dunning block added/ended*, *Invoice dispute
    opened/resolved* and *Dunning levels updated*. The bell lists *N customers are due for a dunning letter* when
    customers are due and *N credit holds can be reviewed* when a customer on hold has nothing overdue left.
12. Roles: a SALES user (create one under **Administration → Users**) sees **Collections** without *Due now*: runs,
    letters (print, CSV, email draft), holds, blocks and disputes read-only, the levels read-only, no summary and no
    action buttons; `GET /api/dunning/preview` answers 403. As *Dilini Fernando* (demo.planner) there is no Receivables
    entry and `GET /api/dunning/runs` answers 403. With the operator persona, a plan without *Finance* gives 403
    `MODULE_NOT_ENTITLED` on `/api/dunning/**`.
13. At 390 px and in dark mode: the summary tiles fall to two columns, the toolbars wrap, tables scroll with the
    customer column (and its checkbox) sticky, drawers stack their tables into cards, and the levels editor stacks its
    fields. Every control is reachable by keyboard (tabs with the arrow keys, rows with Enter).

## Supplier refunds and write-offs browser acceptance (V48)

Personas: *demo.finance* (Sanduni Rajapaksa) and *demo.admin* (Nimal Perera); *demo.planner* reads only. The V48 demo
seed (on top of V27, dates relative to the day the demo database was created) recorded: a Rs. 20,000 bank-transfer
refund of the Lanka Polymer Trading advance (`LPT-RFD-0412`, Rs. 30,000 of the advance stays open); EcoPack service
invoice `EPC-SRV-1207` paid short by Rs. 37.50 with that remainder written off and posted (within the Rs. 5,000
threshold); and `EPC-SRV-1213` paid for the regrinding only, its disputed express-delivery share written off by Sanduni
and awaiting approval.

1. As *Sanduni*: **Payables → Refunds** lists `SRF-…` for Lanka Polymer Trading, *Advance PAY-…*, *Into BANK*,
   *posted*. Open it: *Still open on it* Rs. 30,000, *Postings* Dr BANK / Cr SUPPLIER_ADVANCES; filter by *Debit
   notes* (empty), search `LPT`; **CSV** downloads (lead: only where a download is acceptable).
2. **Payments** → the Lanka Polymer payment: *Refunds and write-offs of the advance* lists the refund. **Refund
   received** → amount above the open advance → *At most Rs. 30,000 can be refunded*; a valid amount and a reference
   → **Record refund**: the refund drawer opens; **Reverse** with a reason: the advance is open again.
3. **Write-offs** → the policy note reads *write-offs above Rs. 5,000 need a second person's approval …* and *Input tax
   … is not changed*. *Awaiting approval* shows the `EPC-SRV-1213` write-off; it is not in *Awaiting you* for Sanduni
   (she created it) and its drawer says *Waiting for an administrator or a finance user who neither created, edited
   nor submitted it*. The posted Rs. 37.50 write-off shows Dr ACCOUNTS_PAYABLE / Cr PAYABLES_WRITE_OFF_INCOME.
4. Open an invoice with an open amount → **Write off** → amount above *open and not planned on a payment* is refused;
   a small amount with a reason → **Write off**: *posted successfully (within the approval policy)*; the invoice's
   *Settled by* shows *Write-off SWO-…*. **Reverse** it from its drawer: the invoice opens again.
5. **Write off small remainders** → limit 100: part-paid invoices with a remainder up to Rs. 100 are listed and ticked;
   untick one, enter a reason → **Write off N**: a toast reports how many posted and how many await approval.
6. Avatar → *Nimal Perera*: the bell lists *1 supplier write-off awaits your approval* (and, where an advance is
   older than 60 days, *… supplier advance is open over 60 days*). **Write-offs → Awaiting you** → the EcoPack
   write-off → **Approve & post**: status *posted*, the invoice is paid. **Return to draft** and **Cancel** on another
   one take a reason; Sanduni edits a returned draft and submits again. As Nimal, **Change** the policy (for example
   *Only above* 20000).
7. The supplier drawer of Lanka Polymer Trading → *Credits to apply*: the advance offers **Refund received** and
   **Write off**; a debit note offers **Refund received** only while the supplier owes us. **Statement** shows
   *Refund received* / *Written off* lines and an *Advance* column; its closing balance still matches *Balances &
   ageing*.
8. Roles: as *demo.planner* the *Refunds* and *Write-offs* tabs read (CSV too) with no *Refund received*, *Write off*,
   *Approve* or bulk button; as *demo.sales* or *demo.operator* there is no Payables entry. At 390 px the tabs
   scroll, the bulk list hides its due and total columns, dialogs stack; dark theme keeps the badges readable.

## Year-end close browser acceptance (V79)

Personas: *demo.finance* (Sanduni Rajapaksa) and *demo.admin* (Nimal Perera); *demo.planner* has no Accounting page.
The V79 demo seed (fictional figures, April fiscal years, dates relative to the day the demo database was created)
posted a toll-moulding year in the previous fiscal year (capital, a term loan, tooling, income, salaries, a utilities
accrual, depreciation, loan repayment and interest: profit Rs. 9,741,389.60), closed its twelve months from the
period-close checklist, and had Sanduni prepare and Nimal approve closing journal `YE-<year>`: the previous year is
*Closed*, the current year *Open*. It is skipped when the demo database already has postings or closed periods in or
before the previous fiscal year, or drafts dated in it.

1. As *Sanduni*: **Accounting → Year-end** lists the fiscal years (current year first) with status, *Year end*
   (*Current year* / *Ended N days ago*) and postings; the note says years start in April. The previous year is
   selected with a *Closed* badge, *Closed … by Nimal Perera*; every checklist line reads *Pass*; *Closing journal*
   shows the stored lines (income accounts, then expenses, then RETAINED_EARNINGS) with debit = credit and *Profit
   for the year* 9,741,389.60; the history lists `YE-…` *Posted* → **Open entry** shows *year-end closing* lines dated
   the year's last day, without **Reverse**.
2. Pick the current year: *Open*, *Draft — year not closed*; *The fiscal year has ended* fails, other checks link to
   their fix (*Period close*, *Journals*, *Write-offs*, *Refunds*, *Payments*, *Trial balance*); **Prepare closing
   journal** is disabled with the reason beside it.
3. **Annual statements**: year picker, both years' columns; profit or loss, financial position (*Total assets* =
   *Total equity and liabilities*), changes in equity per year and cash flows (indirect: profit, depreciation added
   back, working-capital lines that expand to their accounts, investing, financing, opening and closing cash); every
   reconciliation *Agrees*. The current year shows the amber *Draft — year not closed* badge; the previous year does
   not. **Print** opens the four statements with the draft label; **CSV** downloads `annual-statements-….csv` (lead:
   only where a download is acceptable) and the audit log records the export.
4. **Cash-flow categories**: BANK and CASH read *Cash and cash equivalents* (automatic), ACCUMULATED_DEPRECIATION
   *Non-cash item*, TOOLING_EQUIPMENT *Investing* and TERM_LOAN *Financing* (*Set by finance*). **Change** PREPAID or
   another current asset to *Cash and cash equivalents*: the annual statements show a *cash book* warning and the
   reconciliation *Difference*; change it back to *Automatic*.
5. Try a journal dated in the closed year (**Journals → New journal**, posting date inside it, submit): *The fiscal
   year … is closed; no posting can be dated …*. **Administration → Accounting periods**: *Fiscal year* reads
   *April* and is disabled (*fixed while fiscal year … is closed*); reopening the latest closed period inside that
   year is refused with *reopen the fiscal year first*.
6. As *Sanduni* there is no **Reopen year** button. Avatar → *Nimal Perera*: **Reopen year** opens a drawer; the
   button stays disabled until the reason (5+ characters) and the confirmation box are filled; **Reopen fiscal year**:
   *Reopened*, the closing journal *Reversed*, statements of that year are drafts again. **Prepare closing journal**
   (Nimal; the months are still closed) → confirm → *Awaiting approval*, number `YE-…-2`.
7. Avatar → *Sanduni*: the bell lists *1 closing journal awaits your approval* → it opens the year; **Approve and
   close** → drawer with the lines → confirm → *Closed*. As Nimal, the approve button is disabled with *A different
   authorized person must approve this document*. **Cancel closing journal** on a prepared one takes a reason.
8. Roles and layout: *demo.planner*, *demo.sales* and *demo.viewer* have no Accounting entry (and the API answers 403).
   In a read-only (V36) workspace the action buttons are disabled with the licence message. At 390 px the year list
   and statements scroll inside their panels, the view buttons wrap, drawers fill the width; dark theme keeps the
   badges and the warning readable; every control is reachable with Tab and the drawers close with Escape.

## Bank reconciliation browser acceptance (V80)

Personas: *demo.finance* (Sanduni Rajapaksa) and *demo.admin* (Nimal Perera); *demo.planner* has no Accounting
page. The V80 demo seed registered BANK at the fictional *Lanka Commerce Bank (demo)* (··4821), imported and matched
the statement of the earlier bank postings and finalised a reconciliation ten days ago, then imported the current
statement (a Rs. 350 SMS-alert service charge, Rs. 1,245.60 interest, the latest supplier payment not yet presented)
with one suggestion confirmed. Sample file for step 3:
[`samples/bank-statement-sample.csv`](samples/bank-statement-sample.csv) (edit its dates to fall after the last
reconciled date).

1. As *Sanduni*: **Accounting → Bank reconciliation** lists *Lanka Commerce Bank (demo) ··4821* with *Last reconciled*,
   the unmatched line count and today's book balance; the selected account shows book and statement balances,
   outstanding deposits, unpresented payments, unrecorded items and the difference.
2. **Matching**: suggestions carry a score and an explanation (*amount and reference …* or *… 1 day apart*). Tick two
   and **Confirm**: they leave the list and the lines show *Matched … (suggested)*. On a matched line **Unmatch** puts
   it back. Tick one statement line and two ledger lines whose sum differs: **Match selected** stays disabled with
   *The selected amounts are not equal*.
3. **Import statement** → choose the sample CSV: the mapping step guesses *dd/MM/yyyy*, debit/credit columns and the
   balance; the preview shows the rows. **Check statement**: the summary lists rows to import and skipped rows; a row
   edited to *31/02/2026* shows *is not a date in the format dd/MM/yyyy* and disables the import. Import it, then import
   the same file again: *Nothing new to import … already imported*.
4. On *SERVICE CHARGE SMS ALERTS* → **Journal** → *Bank charge* → **Record journal**: the toast says the journal awaits
   approval (default policy). As *Nimal*, approve it under **Journals**: back in Bank reconciliation the line shows
   *Matched … (journal)*. Do the same for the interest line with *Interest received*.
5. **Reconciliations → New reconciliation** at today's date: the drawer shows the figures and *Unpresented payments*
   with the latest supplier payment. **Finalise** (enabled at a zero difference): because Sanduni recorded the
   adjustment journals it becomes *Awaiting approval*; **Approve** is not offered to her. As *Nimal*, the bell lists
   *1 bank reconciliation awaits your approval* → **Approve**: *Finalised*. **Print** opens the report; **CSV**
   downloads it (lead: only where a download is acceptable).
6. Locked lines: as Sanduni, matched lines show *locked by REC-…* without *Unmatch*; reversing the charge journal
   under **Journals** answers *Entry … has bank lines reconciled in REC-…; an administrator must reopen …*. As
   *Nimal*, **Reopen** the reconciliation with a reason: it is open again (version 2) and the lines can be unmatched.
7. Roles and layout: *demo.planner* and *demo.sales* have no Accounting entry and `/api/banking/accounts` answers 403.
   At 390 px the account table scrolls sideways, the statement and books columns stack, dialogs fit and the drawer is
   full width; dark theme keeps badges and figures readable; every control is reachable with Tab and the checkboxes
   toggle with Space.

## Standard costs and variances browser acceptance (V81 demo data)

Personas: *demo.planner* (Dilini Fernando), *demo.finance* (Sanduni Rajapaksa, Accountant) and *demo.admin* (Nimal
Perera); a VIEWER account created under **Administration → Users** (the demo has no viewer persona). The V81 seed set
work-center standard rates (BM-01/BM-02 Rs. 1,200/h + Rs. 150/h overhead, PK-01 Rs. 600/h + 20 %, IM-01/IM-02 their
hourly cost + Rs. 200/h), approved standard prices for RM-001…RM-003, PK-001 and PK-002 and standards for FG-001,
FG-003, SF-001 and FG-101 as the accountant, left an FG-002 draft awaiting approval, and ran one SF-001 preform order
through its routing with logged setup and run time. Amounts depend on the demo orders; check them against the drawers
rather than fixed figures.

1. Avatar → *Dilini Fernando* → **Standard costs & variances** (`/costing`, under Business after Costs & reports). The
   summary shows *Completed this month*, *Unfavourable over 5 %*, *Items without a standard* (FG-004 at least) and
   *Drafts awaiting approval 1*; the **Standard costs** tab carries the draft count.
2. **Standard costs → Versions**: the approved versions and the FG-002 draft, newest first; the status filter shows
   counts; search `FG-001`. Click the FG-001 version: the drawer shows the unit cost split into material, labour &
   machine and overhead, the BOM revision, routing, standard lot 9,000 and 0.5 % scrap, the material lines (each with
   its quantity per unit, price and *Approved standard SC-…*) and the operation lines (setup per lot and run per unit,
   rate and overhead per hour). Approved versions have no action buttons.
3. Open the FG-101 version: the preform line's price comes from *Approved standard* SC-… of SF-001 (multi-level
   roll-up). **Versions of FG-101** lists the item's versions.
4. Open the FG-002 draft (from **Versions** or **Item coverage**): **Recompute** keeps it a draft; **Edit** → change the
   expected scrap → **Recompute draft**; **Approve** → *SC-… approved and in effect.* The version shows *Approved* with
   the approver; *Items without a standard* drops by one after the next refresh.
5. **New standard** → item RM-001 → the dialog offers *Enter a price*, *Last approved purchase* and *Average cost of
   stock* with their amounts (a source without data is disabled) → **Save draft** with an effective date before the approved version's → **Approve** in
   the drawer answers that the date must be on or after the latest approved version's; **Cancel draft** with a reason.
6. **Item coverage**: *Only items without a standard in effect* lists FG-004 (and anything else missing) with a
   **Standard** button that opens the dialog for that item; untick to see every item with its standard in effect.
7. **Work-center rates**: BM-01 at Rs. 1,200 (*hourly cost Rs. 2,400*) with Rs. 150/h overhead; the pencil opens
   **Standard rates · BM-01** (leave the rate empty to use the hourly cost; overhead NONE / per hour / percent). Save:
   *Standard rates of BM-01 saved.*
8. **Variances** tab (`?tab=variances`): the period defaults to the last six months of completed orders. **By month**
   shows the totals (orders, standard cost of good output, actual cost, variance with *U*/*F* and % of standard), a bar
   chart (unfavourable red, favourable green) and a row per month with its top drivers. Click a month: the register
   below narrows to it (chip with the month; × clears it).
9. **By product** (FG-001 and SF-001 with standards), **By work center** (BM-01, PK-01, IM-0x) and **By variance type**
   (diverging bars: material price, usage, labour rate, setup and run efficiency, overhead, lot size, yield): clicking a
   type narrows the register to the orders with that driver. The group totals add up to the strip above.
10. **Order variance register**: FG-001 orders show a mix of favourable and unfavourable variances (small orders carry
    their setup and conversion over fewer units); **Unfavourable only** filters; **CSV** downloads
    `cost-variances-<date>.csv` (*Cost variance register downloaded.*; the download is in **Administration → Audit** as
    *Cost variance register exported*). Change **Orders** to *In progress (partial)* to see partly completed orders
    (labelled *partial*).
11. Click the timed SF-001 order: the drawer shows *Actual cost*, *Standard cost of N good*, the variance and the
    standard used (**Open standard SC-…** switches to it), the drivers, the material lines (quantity and price against
    standard; price, usage and yield) and the operation lines (setup 75 min against 60, run minutes against standard,
    rate, efficiency, overhead, lot/yield) and every driver line. The lines add up to the variance; *Unexplained /
    rounding* does not appear (zero). A closed FG-001 order says that no time was logged, so efficiency is zero.
12. **Manufacturing** → the same SF-001 order → order drawer: **Variances** below *Cost reconciliation* with the totals,
    drivers and *Open the material and operation lines on the Costing page*. A draft or approved order shows no
    Variances section; an order whose product has no standard in effect says so.
13. Attention (bell): *N completed orders this month have an unfavourable cost variance above 5 %* (each order opens its
    drill-down) and *M items have no approved standard cost* (opens Standard costs).
14. Roles: as *Sanduni Rajapaksa* the page acts the same (she approved the seeded standards). As the VIEWER account
    the page and the order drawer section are read only (no New standard, Edit, Approve or rate pencil). *Kasun Silva*
    (operator), *Amal Jayasinghe* (warehouse), sales, quality and maintenance users do not see the page, and the order
    drawer has no Variances section; a warehouse-scoped account never reaches it. In read-only licence mode the
    buttons answer with the licence message; reads and the CSV still work.
15. Dark mode and a 390 px window: the tabs, filters, tables, drawers and bars fit without horizontal page scroll; the
    roll-up and register remain usable with the keyboard (Tab to a row or bar, Enter opens it).

## Workforce and HR basics browser acceptance (V82)

Personas: *demo.hr* (Anjali Gunawardena, HR), *demo.operator* (Kasun Silva, linked to employee E-010),
*demo.planner* (Dilini Fernando), *demo.finance* (Sanduni Rajapaksa) and *demo.admin* (Nimal Perera). The V82 demo seed (dates relative to the day it ran) rostered last week on BM-01 (day and evening),
IM-01 and PK-01, copied it to this and next week with Sunil Rathnayake off on this Friday, recorded last week's
attendance, approved every timesheet except Kasun's (submitted, awaiting approval) and left Kasun's annual leave
request for next Thursday and Friday morning pending.

1. As *Kasun* (avatar → Kasun Silva): **Workforce** opens on **My time & leave**. **Clock in now** → *Clocked in
   since …*; **Clock out** with a 30-minute break. **‹ Previous** week: the timesheet shows days with rostered,
   attended, productive and overtime hours and *Submitted*; no approve button. *Leave this year* shows Annual 16 d
   with 1.5 d pending; **Request leave** → a half day → appears in *My requests*; **Cancel** it with a reason.
   **Employees** lists names, departments, skills and *Today*; opening Chaminda Ekanayake shows *Personal details are
   visible to HR and to the employee only*. **Rosters** shows the grid read-only.
2. As *Anjali* (HR): the bell lists *1 timesheet awaits your approval* and *1 leave request awaits your decision* and
   *1 shift is short of crew this week* (PK-01 DAY on Friday). **Employees → New employee** (no ID, bank, salary or
   birth date fields) → E-016; the drawer shows number, hire date, phone; **Set skill**; **Set allowance**.
   **Attendance & timesheets → Timesheets**, last week → Kasun's row → **Approve**; this week → **Overtime rules**.
   **Attendance entries** → **Correct** an entry with a reason: the original shows *replaced*, the correction appears;
   **Void** another. **Leave → Pending** → Kasun's request → **Approve**. **Payroll export** → last month →
   **Download CSV**: its first line reads *Payroll preparation data — no statutory deductions calculated*;
   as *Nimal*, Administration → Audit shows *Payroll preparation data exported*.
3. As *Dilini* (planner): **Rosters → Assign shift** for Sunil on PK-01 (the shift list is the PK-01 calendar's);
   click a cell → **Day off** with a reason; **Copy a week**; the gap list updates. Submit a timesheet for yourself
   via My time & leave: in *Timesheets* your own row offers no approval (*another supervisor* decides).
4. As *Sanduni* (finance): tabs **Employees**, **Rosters**, **Labour cost**, **Payroll export**. **Labour cost** shows
   attended vs productive cost per work center and week, *Hours without a rate*; **Grade rate** adds OP1 from today;
   the employee drawer offers **Add labour rate**. No attendance or leave tabs.
5. As a VIEWER user (Nimal creates one under Administration → Users): Employees (public fields only) and Rosters, no
   buttons. In the V42 trial workspace (its plan predates the WORKFORCE module) there is no Workforce entry and the
   API answers 403 `MODULE_NOT_ENTITLED`.
6. At 390 px the roster grid scrolls sideways inside its own frame with the employee column sticky; tabs scroll;
   dialogs stack. Keyboard: Tab reaches every roster cell button and the drawer; dark theme keeps badges readable
   (status always in words). With the licence expired (read-only) every write button is disabled with the reason.

## Point of sale browser acceptance (V84)

Personas: *demo.cashier* (Ishara Gunawardena, CASHIER, assigned to the register), *demo.admin* (Nimal Perera, the
sales manager in this walkthrough: the demo has no SALES persona, and ADMIN passes every SALES check; supervisor PIN
**482916**, demo only) and *demo.finance* (Sanduni Rajapaksa). The V84 demo seed (today) set up register **Front
counter** (code FRONT, receipt prefix FC, 80 mm, prices include tax, discount limit 10 %, review threshold Rs. 500,
cash-out limit Rs. 10,000, second person required) on the finished-goods warehouse, prices for the four finished goods
(Rs. 32.00, 58.00, 7.50, 45.00 per pcs, VAT-STD) and an open-price **Delivery charge** (Rs. 250–2,500), quick keys
(Bottles, Food, Services). Ishara's session FRONT-S00001 is closed with a cash sale, a card sale, a cash-and-card sale,
an on-account sale with delivery (when a demo customer has no credit limit or hold), a return of two bottles to the
drawer and a Rs. 20 shortage; session FRONT-S00002 is open with a parked sale *Customer fetching the van*.

1. As *Ishara* (avatar → Ishara Gunawardena): the app opens on **Point of sale → Till**; the navigation shows only
   Point of sale, and typing `/inventory` in the address bar returns to the till. Tabs: **Till** and **Receipts**
   only. The bar shows *FRONT-S00002 · Ishara Gunawardena*. Press **F2**, scan or type `4790001000012` and Enter: *500ml
   plastic bottle* joins the sale; tap the **28mm cap** quick key; set the cap quantity to `2.5` → **F4** answers
   *2.5 pcs is not a whole multiple of pcs at 0 decimal places* (pieces have no decimals; units with decimals such as
   kg accept up to their decimal places); set it to `3`. **F4** (Review & pay) shows the server total with tax; **Payment → Cash** with a quick amount →
   *Change* appears → **Complete sale** → *Receipt FC-0000xx · Change Rs. …* → **Print receipt** (an 80 mm receipt
   without "COPY").
2. Line discount: add a 1L container, enter *Discount %* `15` (above the 10 % limit) → **Review & pay** opens **Manager
   approval** (*Discount above the limit*): Approved by *Nimal Perera*, PIN `111111` → *The supervisor PIN was not
   accepted*; PIN `482916` → **Approve** → Payment (the approval covers exactly that line and amount, once). Remove a
   line with the bin icon → a reason is required (*Remove …*).
3. With a new sale on the screen, **F8** parks it with a note. **Parked sales** → *Customer fetching the van* →
   **Resume sale**: 30 containers and 30 caps become the current sale. **Choose customer** → a demo customer → pay part **On account** and part
   **Cash** → the receipt shows the account part; in Receivables (as Nimal) the posted invoice for that customer
   appears. A customer on credit hold or over the limit answers *… Take another payment method for this sale.*
4. **Return or void** → receipt number from step 1 → enter a returnable quantity → *Stock destination: Original stock*
   → **Review refund** → refund to *Cash* → **Record refund** → **Print return receipt**; **Start exchange** opens a
   new sale linked to the return. Returning more than is left is refused. **Return without receipt** → find a priced
   item → the refund asks for manager approval (*Return without a receipt*) and the goods go to quarantine. Look up the
   step 3 receipt (same session, nothing returned) → **Void full receipt** → manager approval → reason → the receipt
   shows *voided* and its stock, tenders and ledger are reversed.
5. **Drawer activity** → *Cash in* Rs. 1,000 with a reason; *Cash out* above Rs. 10,000 asks for manager approval
   first (and never more than the drawer holds); *Open drawer without a sale* with a reason. **X report**: receipts, sales, tax, returns, voids, cash in/out and parked sales;
   *Expected cash: Shown after the blind count* (blind). **Receipts** lists only Ishara's receipts and returns;
   **Reprint** a receipt → the print shows **COPY** above and below the lines (audited *Receipt reprinted*).
6. Offline: in the browser's developer tools set the network to *Offline*: the banner *Offline. Your cart is saved on
   this device. Reconnect to take payment.* appears and **Review & pay**, **Close session** and every write are
   disabled; reload the page offline-then-online: the cart is still there. Complete a sale while throttling and go
   offline right after **Complete sale**: *Payment awaiting confirmation* stays until online, and **Check payment**
   resends the same request key (one receipt, never two).
7. **Close session** (empty cart) → enter a cash count Rs. 600 below what the drawer should hold (as Nimal, the
   session's X report under **Sessions** shows the expected cash; Ishara's is blind) → **Submit count** → the session
   goes to review (*to review*). Ishara cannot review it.
8. As *Nimal* (manager): tabs **Till, Sessions, Receipts, Price book & quick keys, Registers & payment methods,
   Reports**; the bell lists *1 till count awaits a manager review*. **Sessions** → FRONT-S00002 → the Z report shows
   expected and counted cash, payment methods (taken, refunded, net, expected, counted, over/short), tax and manager
   approvals → **Review count** with a note → *closed*. FRONT-S00001 shows the Rs. 20 shortage. **Price
   book & quick keys** → **New price**: stock item, unit, **Tax code** select, open price with minimum and maximum,
   effective dates; **End price**. **Registers & payment methods** → **Set supervisor PIN**, **Assign cashiers**, edit
   the register (code and prefix are read-only), **New payment method** (Card/Bank need a clearing account).
   **Reports** → sales by day and register with **Cost** and **Margin**, payments, cashiers, sessions with over/short,
   manager approvals and voids → **Export daily report** (CSV with cost and margin).
9. As *Sanduni* (finance): tabs **Sessions, Receipts, Price book & quick keys, Registers & payment methods, Reports**
   (no Till, no edit buttons); the report shows cost and margin. Accounting → Trial balance stays balanced; the
   journal shows the session open and close entries (`POS_CASH`, `CASH_OVER_SHORT`), each receipt's entry (tenders,
   `SALES_REVENUE`, `OUTPUT_TAX`, `COST_OF_GOODS_SOLD`/inventory) and the returns (`SALES_RETURNS`).
10. Ishara's receipt and session views never show cost or margin (the API leaves the fields out). A user of another
    role (for example *demo.warehouse*) has no Point of sale entry and the API answers 403. Closing the current
    accounting period refuses new sessions and sales with the period message.
11. At 1024×768 the till shows products and the current sale side by side; at 390 px they stack, touch targets stay
    large and tables scroll inside their frame; dark theme keeps status badges readable (status in words).
    Keyboard: **F2** search, **F4** review and pay, **F8** park, **Esc** clears the search or closes a dialog.

## Industry starter packages browser acceptance (V83)

Personas: *demo.admin* (Nimal Perera) applies; *demo.planner* reviews the drafts. The V83 demo seed applied part
of **Plastics and packaging 1.0.0** as Nimal: units, categories, template items, scrap reason codes, quality plans
and four draft BOMs. Work centers, routings, maintenance plans, chart accounts and approval policies were not applied
and can still be previewed.

1. As *Nimal*: **Administration → Industry packages** shows two cards. *Plastics and packaging* reads *Applied 1.0.0
   on …* and *Newer version 1.1.0 available*. *Food and beverage* reads *Not applied yet* and shows the amber
   note *Starter checks to be reviewed by your food-safety lead — not a certified HACCP plan*. Each card offers a
   **Version** select where there is more than one version.
2. Plastics → version *1.0.0* → **Preview and apply**. Items, categories, units, reason codes, quality plans and
   BOMs read *Already exists*. The downtime reasons read *Already exists* with *Downtime reasons are built in*.
   *Blow moulding* is mapped to the demo blow moulder (same kind), *Printing and labelling* to *Create new:
   PKG-PL-WC-PR*. Use the result chips (*Will be created (N)*, *Already exists (N)*) and the **Section** select to
   drill down. The chips and **Exclude/Include** buttons are reachable with Tab and show a visible focus ring. Every
   status is written in words.
3. Untick every section: *Choose at least one section* and **Apply** is disabled. Tick *Work centers* and
   *Routings* only, map *Injection moulding* to an existing press, then exclude one routing (it changes to
   *Excluded*, and the totals line updates). **Apply N records** → the warning names what happens →
   **Confirm and apply**. A toast reports the records created and the drafts waiting. The **Applied history** drawer
   opens on the new `IPK-…` entry: expand it to see the created routings. Each one shows *Draft, waiting for
   review*, and the links open Routings and Work centers.
4. Open the preview again with the same choices: the blocker reads *Nothing to add* and **Apply** is disabled.
   Choose version *1.1.0*: only the four new entries read *Will be created*.
5. Conflict: create an item with SKU `PKG-FB-RM-SUGAR` as a *Packaging* item in *pcs* (Products). Then open the
   **Food and beverage** preview: the item reads *Conflict* with *already exists as Packaging in pcs; the package
   expects Raw material in kg*. BOMs that use it read *Cannot be created*, and the red note says *1 conflict blocks
   the apply*. **Exclude** it to clear the blocker. Your item is never changed.
6. Switch to *demo.planner*: the bell lists *N drafts created by a starter package are still waiting for review*
   with up to five BOM and routing rows. **Open BOMs** opens the BOM list, where the PKG BOMs are drafts. Approve
   one through the normal BOM approval, and the count drops by one. The planner has no Industry packages tab
   (Administration shows only Organization), and a direct `GET /api/admin/industry-packages` answers 403.
7. Read-only: with an expired licence (or ended trial), the cards offer **Preview** only. The preview works and
   lists the read-only blocker, and **Apply** stays disabled (the server answers 403 `LICENCE_READ_ONLY` or
   `SUBSCRIPTION_EXPIRED`). A plan without Quality, Maintenance or Finance shows those sections as *not in your
   plan* and skips them.
8. Check the tab at 390 px wide. The cards stack in one column, the work-center mapping stacks its label above the
   select, and entry rows put the status and button below the text. The dialog scrolls with the page, and there is
   no horizontal overflow. In the dark theme, the cards, chips, notes and badges stay readable. The browser console
   shows no errors.

## Read gating and cost visibility browser acceptance (EP-1a)

Demo data; switch personas from the avatar menu. The cost and value table is *proposed, awaiting owner sign-off*
(`docs/FEATURES.md`, Role access matrix).

1. As *demo.operator*: every page in the navigation loads with no *Your role cannot view this information* toast and
   no console error. **Inventory**: the summary strip has no *Inventory value*; *Lots* has no *Value* column; a lot's
   drawer shows *On hand* and *Reserved* but no *Value* or *Unit cost*, and its movements have no *Value* column;
   *Ledger*, *Adjustments*, *Transfers* and a count sheet show no money. **Manufacturing** → an order: no *Cost
   reconciliation*. **Work centers**: no *Machine rate* on the cards or in the drawer. **Maintenance** → *Work
   orders*: no *Cost* column; a work order shows labour hours but no labour, parts or total cost and no rate or cost
   per labour line. No page shows `Rs. 0` where a figure was removed.
2. Still as the operator, open `/api/purchases/orders` and `/api/purchases/invoices` in a new tab: 403
   `{"message":"Your role cannot view this information"}`; `/api/state` has empty `purchases`, `sales`, `mrp`,
   `boms` and `bomLines` and no `bomCosts`, `salesLines` or `financial`.
3. As *demo.quality*: **Quality** has no *Quality cost, 30 days*; *Rework* has no *Rework cost* column and a rework
   drawer shows quantities and lots but no input, rework or output value; an NCR's dispositions have no *Value*
   column. **Performance** → *Losses*: *Scrapped after production* shows the quantity and dispositions without a
   value.
4. As *demo.maintenance*: same as step 1 for Work centers and Maintenance; the plan drawer's order list has no
   *Cost* column.
5. As *demo.warehouse*: Inventory keeps every value (strip, lots, valuation tab, adjustments, transfers); Purchasing
   and Payables keep prices and totals; an order on Manufacturing has no *Cost reconciliation*; Work centers have no
   *Machine rate*; `/api/boms/<id>/cost` answers 403.
6. As *demo.planner*, *demo.finance* and *demo.admin*: every figure above is back (Finance has no Purchasing page, but
   the Payables invoice match still opens the purchase order).
7. Assistant as *demo.operator*: ask *What did we pay for PET resin?* and *Stock value of PET resin*: the answer has
   no money figure and no link to Purchasing.

## Audit trail and sign-in activity browser acceptance (EP-1b, V68)

Personas: *demo.admin* (Nimal Perera) and *demo.planner*. No demo seed: the steps create the entries they check.
Entries made before V68 have no email, values or client address.

1. Sign out. On the sign-in page enter an existing demo email with a wrong password five times. Each attempt says
   *Email or password is incorrect*. The sixth attempt says *Too many failed sign-ins for this account. Try again in
   15 minutes.*, and so does the right password. (In the network panel: `429`, `code` `ACCOUNT_LOCKED`, a `Retry-After` header, and an
   `X-Request-Id` on every response.) Sign in as another persona: it is not affected.
2. As *demo.admin*: **Administration → Sign-in activity**. The newest rows are *Refused while locked*, *Account
   locked* (detail *5 failed sign-ins within 15 min; locked for 15 min*) and five *Sign-in failed* (*Wrong password*),
   each with the client address (`127.0.0.1` locally) and a request reference. The chips show the 24-hour failures and
   lockouts. Filter by *Account locked*, search the email, set a date range, then **Clear filters**. A wrong code at
   the two-step step appears as *Wrong two-step code*. Names that match no account do not appear.
3. **Administration → Users** → change a user's role, then **Deactivate** and **Reactivate** them. **Sales → Customer
   directory** → **Edit** a customer's credit limit. **Approval policies** → change a threshold. **Accounting periods** →
   close a period and reopen it with a reason.
4. **Administration → Audit trail**: each of those entries shows Nimal's name and email under *Actor*. Under the
   detail it shows lines such as *Role: PLANNER → QUALITY*, *Active: Yes → No*, *Credit limit: 500000 → 750000*,
   *Amount threshold: — → 25000*, *Closed: No → Yes* and *Reopen reason: — → …*, and then the client address and a
   request reference. Older entries look as before. Rename a user and check that their older entries still show the
   name used at the time, with *now <new name>* under it. **Export CSV**: the file ends with the columns *Actor email,
   Actor id, Record type, Record id, Changes, Client address, User agent, Request id*.
5. Roles: as *demo.planner* there is no Administration entry, and `GET /api/admin/security-events` answers 403. Dark
   theme keeps the result badges readable; at 390 px the sign-in table scrolls sideways.

## Ledger, period-close and credit controls browser acceptance (EP-1c, V69)

Personas: *demo.finance* (Sanduni Rajapaksa), a second finance user or *demo.admin* (Nimal Perera), *demo.sales*.
EP-1c adds no demo data: the credit policy starts at *Warn only* and no override exists. Run the blocking steps in an
isolated demo database (they change the tenant's policy and close a period).

1. **Document-owned entries.** As *Sanduni*, **Accounting → Chart of accounts** → open *Accounts receivable* (or
   **Cash book** → a receipt movement) → open a dispatch, invoice or receipt entry. The entry dialog shows *This entry
   belongs to dispatch DN-… of sales order SO-…* (or *customer invoice INV-…*, *customer receipt RCT-…*) and no
   **Reverse entry** button. Open a posted manual journal's entry (**Journals** → a posted `JV-…` → its entry): **Reverse
   entry** is offered and works as before. **Receivables → Receipts** → a receipt → **Reverse** still reverses it.
2. **Close refused.** Create and submit a manual journal (do not approve it). **Accounting → Period close** for the
   current period: *Manual journals awaiting approval* is blocking, the **Close override** section explains the rule
   and offers **Request override**. **Administration → Accounting periods** (as *Nimal*) → close the same date: the
   toast reads *The period ending … cannot be closed while a blocking check fails: … Request a close override …*.
3. **Override.** As *Sanduni*, **Request override** with a reason (at least 10 characters): the section shows the
   *Requested* badge, requester and the failing check; Sanduni has no **Approve override** button. As *Nimal* (or a
   second finance user), **Approve override**: badge *Approved*, *Covered by the approved override: …*; sign off the
   required tasks and **Close period**. The closing record and **Administration → Audit trail** show
   *Period close override requested / approved / used* and the close note *closed with an override approved by …*.
4. **Credit policy.** As *Nimal*, **Administration → Approval policies → Customer credit** → **Change** → *Block
   confirmation and dispatch* → **Save policy** (audited *Credit policy changed*). As *Sanduni*, **Receivables →
   Customer balances** → a customer → the statement's **Credit control** panel shows the policy, exposure (open
   receivables + open orders) and **Change credit limit**; set a limit just below the exposure with a reason.
5. **Blocked and overridden.** As *demo.sales*, open a draft order of that customer: the drawer shows *Confirmation
   blocked: exposure …* and **Confirm** returns the same message. As *Sanduni*, the drawer (or the statement's **Credit
   control** row) offers **Approve credit override** / **Approve override** → reason → the drawer lists *Credit
   override for confirmation approved by Sanduni …*; *demo.sales* confirms. Dispatch from **Warehouse** is refused
   until a second override for dispatch is approved. Set the policy back to *Warn only*: confirmation only warns again.
6. **Credit limit roles.** As *demo.sales*, **Sales** → the customer directory → **Add customer** and **Edit** show
   no credit-limit field (the description says finance or an administrator sets it); saving keeps the existing limit.
   As *Nimal* the field is present. Check the dialogs and panels at 390 px and in the dark theme.

## Recall holds, BOM maker-checker and count variance browser acceptance (V70)

Personas: *demo.quality*, *demo.admin*, *demo.planner*, *demo.warehouse*. On an existing demo database V70 backfills
the contained demo recall; on a fresh one the V14 seed contains it through the same code.

1. As *demo.quality*: **Traceability & recalls → Recalls** → *rPET resin LPT-R2611-31 · …* (CONTAINED). The stat
   reads *On recall hold* 3 *(3 by recall NCR)*; the affected lots table has a **Recall hold** column: the three lots
   show *On recall hold* with *since* and a **Release from recall** button. Dark theme and 390 px: the column stacks
   and stays readable.
2. **Release from recall** on the bottle lot → the form needs a reason (empty → refused) → enter one → the row shows
   *Released from recall*, your name, time and the note; the button is gone; the stat drops to 2. The lot stays
   *Quarantine* (its RECALL NCR still holds it). **Quality control → Nonconformances** → the resin lot's RECALL NCR →
   scrap the full quantity: back in the recall, that row shows *Settled by its NCR*.
3. **Close recall** while a customer is pending or a lot is still on hold asks for an override reason; the closing
   form says the holds still standing end with the recall. As *demo.admin* (not the opener) close with an override:
   every remaining row shows *Ended with recall*.
4. As *demo.quality* open a new recall on a lot whose final inspection is still pending (**Quality control →
   Inspections** shows it) and **Contain** it: the form explains that every affected lot is put on recall hold. In
   **Inspections**, record a *Passed* decision on that inspection: the toast says the lot *stays on hold for recall RCL-…*, and the lot
   remains *Quarantine*. Back in the recall, **Release from recall** with a note: the lot becomes *Released*.
5. While a lot is on a recall hold (released by status but listed *On recall hold*), *demo.warehouse* gets *Lot … is
   on hold for recall RCL-…* when dispatching it, transferring it (new transfer or posting an older draft) or issuing
   an order that reserved it; reserving materials skips it.
6. As *demo.planner*: **BOMs → New BOM** → save a draft: its card shows *Created by* and, instead of **Approve
   revision**, *You authored this draft, so another planner approves it* (also in the drawer). As *demo.admin*:
   **Approve revision** works; the card and drawer show *approved by* with the date. Edit a draft as *demo.admin*, then
   its approve button is replaced by the same note for *demo.admin*. Revisions approved before V70 show no names.
7. As *demo.warehouse*: **Inventory → Counts → Start count** for one item → enter a counted quantity equal to the
   system quantity → in another tab post a stock adjustment that decreases the same lot → **Submit for review**: the
   review shows the lot as *moved*, with system quantity = the quantity when it was counted and no variance. **Post**:
   no adjustment is created and the lot keeps the adjusted balance.

## Bounded reads and picker browser acceptance (EP-1e)

Use an isolated demo workspace with at least 1,000 partners and 1,000 lots. Place an active customer, an active
supplier and sellable and purchasable items past the first 250 rows of their respective `/api/state` sections, with
distinctive names or SKUs. Use a second, small workspace to check that flags and lookup results are tenant-scoped.

1. Open `GET /api/state?days=14` as a planner and check that the capped arrays retain their shapes and
   `truncated.partners`, `truncated.items` and `truncated.lots` are `true`. Check an under-cap section for `false`.
   Switch to an operator and check that the response omits flags for sections that role cannot read, including
   `sales`, `purchases` and `boms`. In the small workspace, verify that the same lists show their own data and flags.
2. In Sales → **New sales order**, find the customer beyond the cap and add the sellable item. In Purchasing →
   **New purchase order**, find the supplier beyond the cap and add the purchasable item. As Finance, check the
   same customer in Receivables invoice and receipt forms, and the supplier in Payables document filters. Save and
   reopen a draft to check the selected labels. Repeat for the other migrated customer, supplier and item forms.
3. In a picker, type several characters quickly and check in the network panel that the search waits until typing
   pauses. With more than one page of matches, scroll to the end or use the arrow keys to fetch the next page. Select
   with Enter, dismiss with Escape and leave the field with Tab. Try an unmatched search, clear it, and verify a
   required picker refuses free text. At 390 px, check that the list and its empty state are readable inside a dialog.
4. In **Inventory → Lots**, sort by **Warehouse** in both directions and page through the full list. Compare the
   first, middle and last pages against the fixture order for the selected direction. Verify that a warehouse or
   search filter still applies and that the default sort is newest first. Check that lists still drawn from bounded
   state show their limit and that capped pending-QC counts in Sales and Purchasing carry a `+`.
5. On the same test data and reporting period, warm both builds and record before-and-after timings for repeated
   `GET /api/state?days=14` requests as the same role. Record the fixture size and candidate commit with the result.

## EP-1 release sequence

1. Confirm the V49–V58 reservations and merge order with the lead session before V68–V70 reach main. If EP-1 ships
   first, agree the new numbers for the still-unmerged lower migrations and update their reservations. Keep
   Flyway `outOfOrder=false` and existing applied migration files intact.
2. Rehearse on a restored copy of the previous-release database. Apply the candidate migrations in ascending order,
   run Flyway validation, and verify the API starts and existing audit, ledger, inventory and recall records remain
   readable. Record the schema history and the recovery path before release.
   [Migration strategy](../enterprise-upgrade/11-migration-strategy.md) · [Operations](../deployment/OPERATIONS.md)
3. Run the full gate set and the EP-1 browser scenarios on the exact release candidate. Verify client attribution
   and sign-in limits through nginx on staging. Record the evidence along with the owner's policy decisions.
   [Verification record](../VERIFICATION.md) · [EP-1 acceptance criteria](../enterprise-upgrade/09-development-roadmap.md#ep-1-acceptance-criteria-phase-level)

## Manual browser acceptance

Check each module loads without runtime errors; create an order, switch demo role for independent approval, reserve/issue/start, record partial/final output, finalize QC and dispatch. Test empty searches, validation failures, date filters, CSV download, keyboard dialog dismissal/focus, narrow layouts and theme controls. See the verification record for actions actually executed.

## POS scale label acceptance (V88)

1. Open **Products → Barcodes** for an item stocked in kilograms, configure prefix `2012345` and three decimal places, and test `2012345003750`. Confirm the preview shows `0.375 kg`.
2. Set an active POS price per kg and stock the register’s warehouse. In **Point of sale → Till**, enter the same label and confirm the cart shows `0.375 kg`. Complete a demo payment, then check the receipt and the stock movement.
3. Change the final digit to `1`. Confirm the till rejects the label and the sale remains unchanged.

## Cashier pickup acceptance (V89)

1. Sign in as a cashier and open the till. Add a stocked product, choose a named customer and select **Book pickup → Product reservation**. Set a future pickup time. The saved order appears in **Pickup orders** and its quantity is held in the register warehouse.
2. Book a **Custom cake order** with its inscription and a cash advance. Confirm the booking and advance receipt references. The cash-in movement is visible in the session’s activity.
3. From an empty cart, select **Pickup orders → Review collection**. Compare the booked and current totals if pricing changed. Confirm that the advance is applied, take the balance and inspect the receipt and remaining stock.
4. Cancel a different open reservation with a reason. Check that stock became available again and that any advance is available as customer credit or for Finance refund.
5. Retry the same booking and collection requests with their original keys. Confirm that there is one booking, one cash advance and one sale.


## Cake orders and reservations acceptance (V115)

1. Sign in as **Ishara Gunawardena** (cashier) on Front counter. The demo seed shows three cakes and two reservations.
   Open **Reservations**: the party-supplies booking shows two balloons collected, a deposit and a balance due.
2. Collect two more balloons only: the quote applies no deposit (it was used) and asks for the balance; the booking
   stays open as partly collected and the stock hold drops by two.
3. Collect the rest without a selection: the booking completes, the hold is gone and the payment status is paid.
4. Sign in as **Nimal Perera** (admin) or a SALES manager, open the cake calendar: tomorrow shows the birthday cake in
   production and the anniversary cake ready. Move the wedding cake to in production; the version and audit advance.
5. As finance, open the daily reconciliation: no line is flagged after the collections.
6. Expiry: a reservation past its deadline disappears from the open till list, shows as expired to managers, and its
   stock is released within a minute; its deposit appears as store credit on the customer's next quote.

## Cash on delivery acceptance (V116)

The screens are built on `v116-cod-web`; until it merges, each step can be checked through the API in
`docs/api/bakery-cod-operations.md`.

1. Sign in as **Nimal Perera** (admin) or a SALES manager and open the deliveries list. The demo seed shows two
   couriers and three open deliveries: one planned, one out with Swift Lanka Couriers, one failed with Kandy Road
   Riders. The delivered party order is not outstanding: it was collected in full and remitted.
2. Dispatch the planned delivery to a courier with a new tracking reference. Planning or dispatching a booking twice,
   or reusing a tracking reference, is refused; the booking no longer appears in the till's pickup list.
3. Confirm the out-for-delivery order as delivered. The cashier's open shift on Front counter gets one sale on the
   cash-on-delivery tender for the balance; the drawer does not change and the stock leaves the courier's lots.
4. Record a part of the balance as collected by the courier, then the rest. A collection above what the customer owes
   is refused; an unremitted collection can be reversed.
5. Sign in as **Ishara Gunawardena** (cashier) on Front counter and record the courier's remittance with a courier fee:
   without a reason it is refused, with a reason it asks for supervisor approval (demo PIN `482916`), then the cash
   goes into the drawer as a cash-in.
6. For the failed delivery, record the return with stock released and one unit quarantined: the booking is cancelled,
   its deposit is customer credit and a QUARANTINE lot appears.
7. As finance, open the daily reconciliation: `COD_RECEIVABLE_BALANCE` and `COD_CUSTODY_BALANCE` are not flagged, and
   neither account appears under bank and cash.

## Cashier terminal sections and history (V91)

1. Sign in as **Ishara Gunawardena**. Open each terminal sidebar item. Parked bills, Cake orders, Reservations, Receipts, Returns and My shift should replace New sale inside the terminal. Switch back to New sale and confirm any draft cart is still present.
2. Under **Receipts**, open one of the cashier’s sales. Review its lines and print a copy. Select **Request correction** to open Returns with the number filled in. Return a line and confirm the workflow asks for an authorized approver’s PIN before the cashier can record a refund.
3. Review a proposed refund as an authorized POS manager using the demo PIN. Post the correction and verify the original sale and new return are both visible. Try replaying the permit for a second refund to confirm it is single-use.
4. Open **Reservations**, then try cancelling a booking as the cashier. After approval, enter the reason and check the cancelled booking remains in history. In **My shift**, open a previous shift report and verify it opens for review.

## Lot expiry browser acceptance (V117)

1. Sign in as **Amal Jayasinghe** (warehouse). In **Purchasing**, open an approved order with an open line and choose **Receive**. Each line has an optional **Expiry date**. Enter a quantity and a date, then receive into quarantine.
2. In **Inventory → Lots**, find the new lot: its expiry date is shown in the list and the drawer. A date within 30 days appears under the **Expiry date** filter *Expiring in the next 30 days*, a past one under *Expired*.
3. After quality releases a dated lot, move part of it with **Inventory → Transfers** and post. The destination lot shows the same expiry date.
4. Receive a line without a date: the lot shows — and appears under *No expiry date*.
5. At a phone width the receive lines stack with no sideways scrolling.
6. After upgrading a database that already had transfers of dated lots, **Administration → Audit trail** shows one *Lot expiry dates restored* entry per workspace (none when nothing needed repair).


## Choice Of Collection sample client acceptance (demo profile)

A separate demo workspace for showing a bakery client (`pos.CakeRBakersDemoSeed`, `DemoSeed.ORDER + 1200`). The sign-in
page lists its three accounts under the heading *Choice Of Collection (sample client workspace)*.

1. Sign in as `owner@choiceofcollection.demo` / `CakeR-Owner-2026`. The header reads Choice Of Collection with the caramel accent; the
   navigation shows only Overview, Inventory, Quality control (Inventory's lot release), Products & materials,
   Accounting, Receivables, Payables, Point of sale, Bake plan, Recipe margins (V125), Waste & expiry (V128) and
   Settings (no Manufacturing,
   Sales, Purchasing, Traceability,
   Maintenance, Scheduling, Analytics or Workforce).
   `GET /api/manufacturing/orders` answers 403 `MODULE_NOT_ENTITLED`.
2. **Products & materials → New product**: add a product (for example *Chocolate brownie*, finished good, pcs); it can
   then be priced in the POS price book and sold.
3. Point of sale back office: registers *Front counter* and *Cake counter*, the price book with 33 products, two
   couriers, today's closed morning shift and open afternoon shift. The cake calendar shows four cakes this week (one in
   production, one ready, one scheduled, one wedding cake not yet scheduled) and two reservations.
4. Sign in as `cashier@choiceofcollection.demo` / `CakeR-Cashier-2026` on *Front counter*: sell with cash, card (the demo
   terminal's approve button appears) and bank transfer / QR (the till shows the reference). An approval asks for the
   owner's supervisor PIN **560731** (demo only; cashiers have no PIN of their own).
5. Sign in as `accounts@choiceofcollection.demo` / `CakeR-Accounts-2026` (FINANCE): of today's two bank-transfer sales one is
   verified against the imported credit and one is pending; the daily reconciliation for today flags nothing.
6. The demo workspace and its personas still sign in as before.

## Payments acceptance (V127, Phase B4)

On the Choice Of Collection demo (after the API restart that applies V127). PayHere runs its **simulated sandbox** (no
credentials in the demo; no call leaves the machine). Every amount below is fictional.

1. Sign in as `owner@choiceofcollection.demo`. Administration → **Payments**: the provider card reads PayHere, *Demo sandbox
   (simulated)*, merchant `****DBOX`; no secret field exists. Payment links are on with a 50% deposit and 72 hours;
   LankaQR is on with the *LankaQR* method and the merchant data *Choice Of Collection*, *Nugegoda*, 5462. Clear the
   merchant ID: *Save* is refused with the reason. Each register lists its payment methods (none ticked = all).
2. Point of sale → **Online payments**: the custom cake's deposit (`Order deposit PU-…`, *Paid*, VISA) with its
   history (*Link sent* by the owner, then *Paid* from PayHere's notification) and the LankaQR sale (*Pending*).
   Filter *Needs attention*: empty. Point of sale → **Pickups**: that cake shows its advance; the other open orders
   without an advance show **Pay deposit online**.
3. Press **Pay deposit online** on another open order: a link `/pay#…` and *Copy link* appear. Open it in a private
   window (no sign-in): the page shows Choice Of Collection, the order, the amount and *Test payment*; press **Simulate a
   successful payment**. Back in Online payments the new payment is *Paid*; the order now has its advance. Open the link
   again: *This payment has been received*. Change one character of the token: *not valid*.
4. Accounting → **Reconciliation** for today: `ONLINE_PAYMENTS_UNSETTLED` lists the paid deposits against
   `ONLINE_PAYMENT_CLEARING` and is not flagged. As `accounts@choiceofcollection.demo` (FINANCE), Online payments → **Record
   payout** for the deposits with a net a little below their total: the fees appear in `PAYMENT_PROVIDER_FEES` and the
   line clears.
5. Sign in as `cashier@choiceofcollection.demo` on *Front counter*: sell with **LankaQR**. The checkout shows the QR code for
   the amount; *Complete sale* stays off until the reference is typed and **Paid** is ticked. Scan the code with a
   phone's QR reader: the text begins `000201010212` and ends with `6304` and four hex digits (a banking app refuses
   the fictional merchant). Pay by card choosing *Visa* and terminal `TID1`: the receipt keeps both.
6. As FINANCE, verify the LankaQR transfer against the statement (V118): the payment turns *Paid* in Online payments.
7. Point of sale → **Card settlements**: yesterday's batch for *Front counter* reads *Matched*. Record today's batch with
   a total one rupee off: a note is required; Reconciliation flags `POS_CARD_SETTLEMENT`. Record a recount with the
   right total: the earlier record shows *Recounted* and the flag clears.
8. Check the dark theme and a phone-width frame of the pay page, Online payments and Administration → Payments.

## Online cake orders acceptance (V131, Phase C11)

On the Choice Of Collection demo (after the API restart that applies V131). PayHere runs its simulated sandbox and no SMS,
WhatsApp or e-mail leaves the machine (the messages land in Administration → Notifications → Test inbox). Every name,
number and amount is fictional.

1. Sign in as `owner@choiceofcollection.demo`. Point of sale → **Online cakes** → *Order page*: the page is on, the address
   is `/order/choice-of-collection` with its share link and QR code; **Print QR poster** prints the shop's name, the
   code and the words in English, Sinhala and Tamil. Four cakes are listed (chocolate fudge, red velvet, ribbon, tiered
   wedding cake with 7 days' notice). Clear the register and save with the page on: refused with the reason.
2. *Requests*: three requests. Nimali Perera's is *Awaiting deposit*; Kasun Fernando's is a *Cake order* (paid online,
   with his reference photo) and appears in Pickups and the Cake calendar with its advance; Priya Shanmugam's wedding
   cake shows the *Change proposed* (Rs. 2,500 more) waiting for her.
3. In a private window at phone width (390 px), open `/order/choice-of-collection` (no sign-in). Switch to සිංහල and
   தமிழ், then back to English. Choose the red velvet, a size, a flavour and an icing colour (the price at the bottom
   follows each choice), type a message longer than 40 characters (the counter turns red and *Next* explains why), add
   a photo from the phone, pick a date (Monday-to-Sunday opening, at least 2 days ahead) and a time, enter a name and
   `077 123 4567`, review the total, the 50% deposit and the balance, and **Send request**. The page shows the request
   number and **See my order**; the status page reads *Waiting for the shop to confirm*. Back as the owner: the new
   request is first under *New*, the Attention Center counts it, and the Test inbox holds the owner's message and the
   customer's SMS with the status link.
4. Open the new request: **Propose a change** with a new pickup time and a reason. On the customer's status page
   (reload): the proposal with **Accept the change**; accept it: *Accepted: pay the deposit*. As the owner, the request
   is *Awaiting deposit* at the new time.
5. On the status page press **Pay online with PayHere**, then **Simulate a successful payment** on the pay page. The
   status page now reads *Confirmed · Cake order PU-…*, paid 50%, the balance due at pickup; the request is a *Cake
   order* in Pickups with its advance, and the customer's deposit-confirmed SMS is in the Test inbox. Mark the cake
   ready in the Cake calendar: the status page reads *Ready for pickup*.
6. Send another request and, after it is accepted, press **I have transferred the deposit** on its status page with a
   reference. Sign in as `accounts@choiceofcollection.demo` (FINANCE; on a demo whose `app.demo.sample-accounts` lists
   `cakerbakers-accounts`): the Attention Center lists the transfer to
   verify; with a matching credit on the bank statement (Accounting → Bank), **Verify bank transfer** books the cake
   order. Sign in as `cashier@choiceofcollection.demo` (with `cakerbakers-cashier` listed): there is no Online cakes tab.
7. Decline Priya Shanmugam's request with a reason: her status page shows *Declined by the shop* and the reason.
8. Safety: change one character of a status link: *This link is not valid*; `/order/no-such-shop`: *not available*.
   Turn the order page off: its address and share link answer *not available* until it is turned on again. **New
   share link** retires the old `/order#…` link. Check the dark theme of Online cakes.

## Companies and memberships browser acceptance (MB-28a)

On the factory demo (after the API restart that applies V121), the demo workspace has the primary company `MAIN` with all
existing data and the empty demo company `EXPORT` ("DexLanka Exports (demo)"); the administrator (Nimal Perera) and the
accountant (Sanduni Rajapaksa) are members of both.

1. Sign in as the planner (Dilini Fernando): there is no company switcher in the top bar (one membership), every page
   shows the same data as before V121. Choice Of Collection stays single-company: its owner sees no switcher and
   Administration → Companies lists `MAIN` only.
2. Switch to the administrator. The top bar shows the **Company** switcher on `MAIN · …`. Open Sales and note an order
   number, then open Administration → **Companies**: two companies, `MAIN` (Primary company) and `EXPORT`, both
   "Your role: Administrator". Select **Members** of `EXPORT`: the administrator and the accountant.
3. Choose `EXPORT · DexLanka Exports (demo)` in the switcher. The page reloads without a sign-in; Overview, Sales,
   Purchasing, Manufacturing orders, Inventory → Lots, Accounting → Journals, Receivables and Payables are empty, and
   the noted sales order is not found when opened by its link (404 "Record not found in your organization").
   Administration → Audit trail shows the `Company switched` event only, Administration → Users lists no account
   (every demo account's home company is `MAIN`) and Imports no batch. Production schedule lists no orders; on the
   Gantt, `MAIN`'s operations on the shared work centers show as grey "Booked by another company" time without an
   order number.
4. In `EXPORT`, Administration → Approval policies still shows the defaults (credit policy **Warn**), Accounting
   periods none closed, and Taxes → IRD filing no TIN, whatever `MAIN` has. Create a sales order for an existing customer and product (master
   data is shared); switch back to `MAIN`: the order is not in its list.
5. Administration → Companies → **New company** (code `LOCAL`, name "Local trading"): the company appears with you as
   its administrator and the switcher lists it. **Members** → **Add member**: the warehouse user as Viewer; **Role**
   changes it; **Remove** removes it. The home company's role cannot be changed here ("Role set under Users").
6. Edit `LOCAL` and set it **Inactive**: it disappears from the switcher. `MAIN` has no status choice (the primary
   company stays active). In `EXPORT`, create a user under Administration → Users: it is listed there (home company
   `EXPORT`) and not in `MAIN`'s Users list; `EXPORT` can then not be deactivated until that user is deactivated.
7. Check the dark theme, a phone-width frame and the installed iOS and Android app styles: the switcher shrinks, sits
   in the iOS toolbar capsule without its own border, and the top bar does not scroll sideways.

## Bake plan and recipe margins browser acceptance (V125, Choice Of Collection)

After the API restart that applies V125, the Choice Of Collection demo has 26 recipes (cakes, bread, short eats, pastries and
cake-order products) over 25 baking ingredients and 4 sub-recipes, 56 days of earlier sales, a Poya day five days ahead
(×1.3), the plans of the last seven days, a gateaux category target of 40% and one margin alert: mackerel went up to
Rs. 2,000/kg, so the fish bun is below its 25% target.

1. Sign in as `owner@choiceofcollection.demo`. The Business overview's quick links show *Tomorrow's bake: N products · …* and
   *1 product below target margin*; the Attention Center lists the fish bun's alert with the mackerel price as its
   cause. The sidebar has **Bake plan** and **Recipe margins** after Point of sale.
2. **Bake plan → Plan** (tomorrow): products grouped by section, each with its suggested quantity and a reason such as
   "Avg Sat 24 (6 days) · trend +3.1% · buffer 10% · on hand 0 → bake 30". Change a quantity: the box is marked as
   edited and the ingredients below follow (needed, in stock, short). **Confirm plan**: the status reads *BKP-… ·
   confirmed by …*; change a quantity again and **Save changes** gives version 2. Choose the Poya day: its chip shows
   ×1.3 and the quantities are higher than on the same weekday before it.
3. **Baker's sheet** opens the print dialog with an A4 page in large type, one block per section, a tick box per line
   and only the products with something to bake. **Record bake** (enter what came out; a quantity can be lower than
   planned): the products appear in Inventory as `BK-…` lots expiring after their shelf life, the ingredients are used
   from their lots, and Accounting → Journals shows the bake at cost; recording again is not offered. With an
   ingredient short the whole bake is refused with the shortages listed.
4. **Plan vs sold**: the last seven days with made, sold, left over, leftover cost and accuracy; open a day for its
   products and sell-outs.
5. **Recipes**: each product's batch, ingredients and sub-recipes; edit one as the owner (planner rights), save, and the
   margin follows. **Calendar & settings**: add an event day ×1.2 and see it on that day's plan; the settings show
   6 weeks, buffer 10%, target 25% and the latest-purchase cost method.
6. **Recipe margins**: the fish bun first (lowest margin) with its alert, every product's cost, price, margin and a
   sparkline; open a row for its cost parts. **Supplier price** for flour at a higher price: products using it,
   directly or through a sub-recipe, are costed again, and any that fall below target raise an alert. **What if**:
   flour at Rs. 260/kg lists every product using it with its new margin and a suggested price rounded to Rs. 5 or 10;
   **Targets by category** sets gateaux to 45% and the gateaux margins are judged against it.
7. Sign in as `accounts@choiceofcollection.demo` (FINANCE): Recipe margins opens (prices can be recorded); Bake plan is not
   in the navigation. The cashier sees neither.
8. Check the dark theme and a phone-width frame: the plan lines fold into cards with the reason under the product and
   the quantity box still reachable.

## Waste and expiry browser acceptance (V128, Choice Of Collection)

After the API restart that applies V128, the Choice Of Collection demo has four weeks of waste history (bread and short eats
3–8% of what was made, cakes 1–3%, a bad Poya day at about a quarter), an evening markdown on bread and short eats
(30% from 18:00 to 21:30), a day-old rule on cakes (40%, one more day), a chilled delivery expiring this week (milk,
cream and cream cheese, Rs. 8,880 at cost; eggs outside the window) and this morning's dropped tray already wasted.

1. Sign in as `owner@choiceofcollection.demo`. The Business overview shows **Expiring this week: Rs. 8,880** (3 lots); the
   Attention Center lists the expiring lots, soonest first, and after 17:00 the leftovers to record and any
   "consider a markdown" hints. The sidebar has **Waste & expiry** after Recipe margins.
2. **Waste & expiry → Leftovers**: today's lots on their last day at the shop, each with its cost. Fish buns default to
   Waste (Expired), cake slices to *Mark down −40% to tomorrow*. Waste part of a cake lot first, choose a reason, and
   **Record leftovers**: the summary shows what was wasted; Inventory shows the wasted stock gone and the carried lot
   expiring tomorrow; Accounting → Journals shows Dr Waste and shrinkage / Cr inventory at cost. Recording the same lot
   again is refused.
3. **Point of sale** after 18:00: a fish bun line shows *Evening bread −30%* under its name and the total is 30% less;
   a 10% discount on top needs no supervisor, 15% does. A carried-over cake slice sells at 40% off ("Day-old −40%").
   Take the till offline: the same markdowns apply, and after sync the sale imports without a discount review.
4. **Markdowns**: the two rules with their windows and the markdowns given at the till this week; as the owner add a
   rule for one product, edit it, and switch it off. Two active rules of a kind for the same target are refused.
5. **Expiring**: milk (2 days), cream (3) and cream cheese (5) with their value; **Check now** raises nothing new (one
   alert per lot). Administration → Notifications → Test inbox has the owner's *Stock expiring* message listing them.
6. **Waste report**: the last 28 days by day with the Poya day the worst, waste % against what was sold, the reasons
   (donated on Sundays), the products with the most money lost; switch to week and month; **Export CSV** downloads
   every wasted line.
7. **Bake plan → Plan vs sold** shows what was wasted each day; the Poya day is not counted as a sell-out.
8. Sign in as `accounts@choiceofcollection.demo` (FINANCE): Waste & expiry opens on the report (no Leftovers tab, read-only
   rules and settings). The cashier does not see the page. Check the dark theme and a phone-width frame: the leftover
   rows and the expiring list fold into one column.

## Branches and wholesale browser acceptance (V132, Choice Of Collection)

After the API restart that applies V132, Choice Of Collection Nugegoda is the central bakery and **Choice Of Collection
Maharagama** a second shop with its own till (*MAHARAGAMA*, receipts MH-…) and its own tea-bun price (Rs. 10 above the
price book). Maharagama has submitted tomorrow's order (fish buns, tea buns, chicken rolls, sandwiches); this morning's
transfer from Nugegoda arrived two fish buns short ("Two fish buns missing from the tray when the van arrived").
*Green Cup Café* (7 days, limit Rs. 25,000) has a standing order of 30 tea buns every day and tomorrow's order made from
it; *Sunrise Supermarket* (30 days, limit Rs. 150,000, price list with 50+ and 100+ breaks) had today's order delivered
under a delivery note and invoiced.

1. Sign in as `owner@choiceofcollection.demo`. The sidebar has **Branches** and **Wholesale** after Waste & expiry. The
   Business overview has a **Branch** filter (all branches by default): choosing Maharagama changes *Sales today* to
   that shop's till; *Today by branch* lists both shops with sales, margin and waste; Quick links show the branch line
   (tomorrow's orders, transfers in transit).
2. **Branches → Branches**: Nugegoda (central bakery, default) and Maharagama (shop, supplied by Nugegoda) with address,
   daily hours, receipt prefix, stock room and tills. Edit Maharagama's hours and save. As the owner, **Open a branch**
   with a prefix that is taken is refused.
3. **Branch orders**: Maharagama's submitted order for tomorrow; the banner shows what Nugegoda bakes for the shops.
   **Bake plan** for tomorrow at Nugegoda: the fish bun line's note includes "maharagama order …" and the café's
   wholesale order. Open Maharagama's order and **Make the transfer**: a draft transfer with the order's lines opens
   on Transfers. A second order for the same branch and day is refused.
4. **Transfers**: this morning's transfer *received*, two fish buns short with the reason and the loss at cost
   (Accounting → Journals: Dr Transfer losses / Cr finished goods). **Print 80 mm** and **Print A4** show the dispatch
   note with the lots and three signature lines. Dispatch the transfer made from the order: Stock shows it *in transit* at Maharagama
   and gone from Nugegoda; receive it with one short and one damaged (a reason is required; the three must add up).
5. **Point of sale** on the *MAHARAGAMA* till: a tea bun sells at the branch price, the receipt is MH-…, and the stock
   comes out of Maharagama only (Branches → Stock). On *Front counter* the tea bun keeps the book price.
6. **Wholesale → Orders**: today's supermarket order *invoiced* with its delivery note (**Delivery note 80 mm / A4**).
   Place a large order for the supermarket that goes over Rs. 150,000: it is *on hold*; **Confirm** is refused with the
   credit message. Sign in as `accounts@choiceofcollection.demo`, override it with a reason; as the owner confirm,
   deliver (one delivery note) and, as accounts, invoice: Receivables shows the invoice due in 30 days; Customers →
   **Statement** prints it.
7. **Standing orders**: the café's daily 30 tea buns; **Make tomorrow's orders** says they were already made. Price
   lists: the supermarket's breaks.
8. As `cashier@choiceofcollection.demo`: no Branches or Wholesale page; the till still opens on *Front counter*, and the
   cashier can also choose the *MAHARAGAMA* till, which sells from Maharagama's stock at its prices. As
   accounts (FINANCE) Branches → Performance shows margin; a warehouse user sees no money in the stock table. Check
   the dark theme and a phone-width frame: branch cards, the receive form and the line editors fold to one column.

## Shop start packs browser acceptance (V133, D15)

After the API restart that applies V133, Choice Of Collection shows the bakery and cake shop start pack applied (its
shop type only: every page and card stays on, no sample product joins its catalogue).

1. Sign in as `owner@choiceofcollection.demo`. **Settings → Shop type**: "Your shop is set up as Bakery and cake shop".
   Four pack cards (bakery and cake shop marked *Your shop type*, grocery, pharmacy, phone and electronics) show their
   sample products, team, receipt and overview cards. **Preview what is missing** on the bakery card: the shop's own
   categories show as *Already exists*, the till as existing ("its receipt texts are kept"), the shop type as existing,
   and the sample products and their till prices as new. *VAT codes* is not ticked and says it is only for a
   VAT-registered shop. Close without applying.
2. **Pages and overview cards**: switch off *Wholesale* and untick *Bank transfers to verify*; save. The sidebar loses
   Wholesale; the overview loses that card. Switch both back on.
3. As the operator, provision a new workspace (owner e-mail of your own test address, with the Point of sale module)
   with the *Grocery and mini-market* package; sign in as its owner. Settings → Shop type shows the grocery pack applied; Products lists 22
   sample products ending in "(sample)"; Point of sale has the *Main till* with the grocery receipt and quick keys by
   group (Rice and dhal, …); Bake plan, Branches and Wholesale are not in the sidebar; no VAT codes were added
   (Settings → Taxes). Receive stock of a sample product, sell it at the till and print the receipt.
4. Back on Settings → Shop type, **Remove sample products**: the dialog says 22 products are deactivated; confirm. The
   till's quick keys are empty, Products shows them inactive, the sale stays in Receipts. Preview the grocery pack
   again: nothing to add ("Nothing to add" on apply). The audit trail shows *Sample products removed*.
5. In a second new, empty workspace the overview shows **Choose your shop type**. Choose *Pharmacy*, tick *VAT codes*
   (VAT-registered) and apply. A prescription medicine (for example Amoxicillin) added at the till shows the
   prescription reminder; a cashier discount on it asks for a manager override. Paracetamol takes the usual
   discount. Expiry alerts (Waste & expiry → Settings) are set per medicine category.
6. In a third workspace apply *Phone and electronics*, then receive a sample phone with its IMEI. Selling it asks for
   the IMEI, and the receipt prints the IMEI and "Warranty 12 months (manufacturer) until …".
7. As a cashier, a planner or finance: no Shop type tab and no *Choose your shop type* card. Check the dark theme and a
   phone-width frame: the pack cards, the preview and the checkbox grids fold to one column.

## Ask ERP in Sinhala and English browser acceptance (V134, D14)

No migration: a restart on the merged build is enough. The answers below need no AI model; leave the OpenRouter key
as it is. **The Sinhala and Singlish wording is a first draft for a native speaker to review**: note any phrase that
reads unnaturally rather than failing the step.

1. Sign in as `owner@choiceofcollection.demo` and open **Ask ERP**. Above the example questions choose **සිංහල**: the
   chips change to Sinhala (අද විකුණුම් කීයද?, හෙට මොනවද බේක් කරන්න ඕන?, …); **Singlish** shows *Ada sales keeyada?*,
   …; **English** the English ones.
2. Tap *අද විකුණුම් කීයද?*: the answer is in Sinhala, starts with අද, gives the till sales as `Rs. …` with the receipt
   count, and any invoices or sales orders separately. Open **Point of sale → Reports** for today: the same net sales and
   receipts.
3. Type `ada salli wenasak thiyenawada?`: a Singlish answer (*Ada salli wenasa: …*), the morning shift counted with no
   difference, the open shifts counted. **Point of sale → Sessions** agrees.
4. Ask *හෙට මොනවද බේක් කරන්න ඕන?*, *me sathiye cake orders monawada?*, *What do we bake tomorrow?*: the same products,
   units and date as **Bake plan** for tomorrow, and the cake orders of **Cake orders** for the next 7 days with their
   balance due.
5. Ask *මේ සතියේ නාස්තිය කීයද?*, *margin adu badu monawada?*, *තහවුරු කළ යුතු ගෙවීම් මොනවද?*, *me sathiye shakha
   compare karanna*, *හෝල්සේල් ණය කීයද?*: each figure matches **Waste & expiry → Report** (this week), **Recipe
   margins**, **Bank transfers** (pending), **Branches → Performance** (this week) and **Wholesale → Customers**; each
   answer's **Open** link goes to that page.
6. Ask *තොග කීයද?* (no Sinhala template): the stock answer is in English with a note in Sinhala that says so.
7. Sign in as `accounts@choiceofcollection.demo` and ask *හෙට මොනවද බේක් කරන්න ඕන?*: a Sinhala note that the role
   cannot see it. The cashier has no Ask ERP.
8. Phone-width frame (or a phone): the reply shows two or three sentences, **විස්තර** (Sinhala) or **Details** opens
   the figures, and the Open links stay visible. Check the dark theme and that Sinhala text renders (no boxes).
9. A new workspace without a bake recipe: its owner's examples have no bake, cake or margin questions.

## Sinhala and Tamil at the shop browser acceptance (V135, B6a)

After the API restart that applies V135, the Choice Of Collection registers print English receipts (the owner's
choice; a demo database first seeded with Sinhala receipts is set back to English once). **The Sinhala and Tamil wording is a first draft for a native speaker
to review**: note any phrase that reads unnaturally rather than failing the step. Print to the XP-80A (or the system's
PDF printer) through the browser.

1. On the sign-in screen choose **සිංහල**: the form, the buttons and the sample sign-ins are in Sinhala. Sign in as
   `cashier@choiceofcollection.demo`. The navigation, top bar and profile (name → language, devices, password,
   two-step sign-in) are in Sinhala; the profile's language buttons show the current choice. Reload: Sinhala stays (the
   choice is kept on this device).
2. **Point of sale → New sale**: open a shift (Sinhala dialog), add three products by tile and by search, change a
   quantity (the void dialog shows Sinhala reasons), hold the sale and recall it from **Parked bills**, then pay in
   cash with change. The offline banner (turn the network off for a moment) and the unlock screen are in Sinhala.
3. The receipt of the Front counter prints English; switch the register to **English and Sinhala** and reprint (Sinhala
   beside the English), then to **Sinhala**
   (Registers → Receipt language) and reprint: every word on the paper is Sinhala, the letters print (no boxes) on
   80 mm, and on 58 mm after changing the paper width. Print the **printer test**: the Sinhala and Tamil line prints.
4. **My shift** → X report, then close the shift and count: the count, the Z report and the variance are in Sinhala.
5. Choose **தமிழ்** in the profile and repeat steps 2 and 4 in Tamil; set the register's receipt language to **Tamil**
   and reprint the receipt and a return: every word is Tamil.
6. Sign in as `owner@choiceofcollection.demo` in Sinhala: the business overview cards, **Cake orders** (a booking with
   a deposit), **Cake calendar**, **Online cakes** (a request and its drawer), **Bake plan** (confirm, then print the
   baker's sheet: Sinhala words and date), **Waste & expiry** (leftovers, markdowns, expiring, report), **Settings →
   Notifications** (setup, delivery log, test inbox), **Branches** (orders, transfers with a dispatch note, stock and
   performance) and **Wholesale** (the day's orders and a delivery note) are in Sinhala. Repeat a few in Tamil.
7. At 390 px wide (a phone or a narrow window) and at the till's tablet width in Sinhala and in Tamil: no button or
   table pushes the page wider than the screen, and long words wrap inside their button.
8. Back-office pages outside B6a (Products, Inventory, Accounting, POS setup, Recipes, Margins, COD deliveries, the
   attention list) stay English; switching back to **English** restores every screen exactly as before V135.

## Notifications browser acceptance (V124)

The demo sends nothing outside the computer: every channel uses the development provider, and what it "delivers"
appears in Administration → Notifications → Test inbox.

1. Sign in as the Choice Of Collection owner (`owner@choiceofcollection.demo`) and open Settings → Notifications. Setup shows SMS,
   WhatsApp and E-mail as *Test inbox*, the shop name *Choice Of Collection*, the owner's mobile `+94771230000`, the summary at
   21:00 and the switched-on events. No password, key or token appears anywhere on the page.
2. Test inbox lists the seeded messages: a cake order confirmation, "your cake … is ready for pickup" by SMS and by
   WhatsApp, and yesterday's end-of-day summary by SMS and e-mail. Delivery log shows them as *Sent* with masked numbers
   (`+9477•••000`); filter by channel, status, message and date, and search a cake order number.
3. Templates: choose *Cake ready*, switch to Sinhala, change the wording and insert `{{balance}}`; the preview updates
   and counts SMS parts. Type `{{name}}`: the preview names the unknown variable and Save is refused. Save a valid
   change, then *Use built-in wording* restores the original.
4. Try it: send a test SMS to `077 123 4567` and a test e-mail; both arrive in Test inbox. A landline (`011 …`) is
   refused for SMS. *Send summary now* queues today's summary.
5. In Point of sale, complete a cash sale. Under the change, *Send receipt* takes `077 123 4567`, offers SMS or
   WhatsApp and reports *Sending by SMS to +9477•••567*; the receipt (number, items, total, paid, change) is in Test
   inbox. Sending again to the same number sends no second message. Receipts history offers the same.
6. Mark a cake order *Ready* in the production schedule: within a few seconds the customer's "cake ready" message
   appears in Test inbox, once, however often the page is refreshed.
7. Opt-outs: stop messages to a customer's mobile number. Their next cake message is logged as *Not sent* (*the
   customer asked not to receive messages*); *Allow again* lifts it. In a workspace with Sales (the base demo as
   *Nimal Perera*), Sales → Customers → *Messages* does the same per customer and sets the customer's language.
8. Switch an event off in Setup: its messages stop. Check a phone-width frame and the dark theme: the tabs scroll,
   the channel cards and event switches stack, and the till's Send receipt stays on one line or wraps cleanly.
