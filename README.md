# DexLanka Manufacturing Pro

A React/TypeScript application and Java 21 / Spring Boot modular monolith, backed by PostgreSQL and versioned Flyway migrations. This repository implements the **foundation, the Phase 1 commercial core and the Phase 2 advanced factory operations** (routings and shifts, maintenance, quality management, finite-capacity scheduling, genealogy and recalls, OEE), not the entire commercial product described in the master brief.

## Run locally

Prerequisites: Node.js 22.12+ (Node 24 used for verification), npm, Java 21, and internet access for the first dependency download. macOS/Linux demo uses a checksum-verified Maven bootstrap and embedded **real PostgreSQL**, with data persisted under `.local/postgres`. Windows development requires Maven on PATH. See [Windows packaging and installation](docs/deployment/OPERATIONS.md#windows-packaging-and-installation-v44) for the V44 installer source and release inputs.

```sh
npm ci
npm start
```

Open **http://127.0.0.1:5173**. The API runs at `127.0.0.1:8080`. The explicit `demo` profile opens a clearly labelled sample workspace with demo-only role switching. Its database uses local trust authentication and must remain loopback-only. Never deploy that profile to a customer environment.

Demo sign-in and sign-out: **Sign out** sits in the header (next to the avatar) and in the profile dialog; in the demo it opens the sign-in page (`/sign-in`) instead of starting a new persona session, and **Restart demo session** in the profile dialog keeps the old behaviour. **Shared links (24 December 2026):** by default every visitor of the demo lands on a bare sign-in page: no sample accounts are listed, nothing signs a persona in automatically, the profile dialog has no persona switch or *Restart demo session*, and `POST /api/auth/demo` answers 404 (`app.demo.show-sample-accounts`, env `APP_DEMO_SHOW_SAMPLE_ACCOUNTS`, default `false`; the public `hosted-demo` keeps its password-less personas). The session cookie is a browser-session cookie (no `max-age`). Start the demo with `APP_DEMO_SHOW_SAMPLE_ACCOUNTS=true` for the old walkthrough, where the sign-in page lists these sample accounts (fictional, demo profile only, reset at every demo start; hand them out privately otherwise):

| Account | Email | Password | Opens |
|---|---|---|---|
| Super admin (platform operator) | `superadmin@demo.dexlanka.test` | `DexDemo-SuperAdmin-2026` | the operator console at `/operator` |
| Workspace administrator | `demo.admin@dexlanka.test` | `DexDemo-Admin-2026` | the demo workspace |
| CakeRBakers owner (administrator) | `owner@cakerbakers.demo` | `CakeR-Owner-2026` | the CakeRBakers client workspace |
| CakeRBakers cashier | `cashier@cakerbakers.demo` | `CakeR-Cashier-2026` | the CakeRBakers client workspace (till) |
| CakeRBakers accountant | `accounts@cakerbakers.demo` | `CakeR-Accounts-2026` | the CakeRBakers client workspace (Accounting) |

**Private demo passwords.** This repository is public, so the passwords in the table above (and the CakeRBakers owner's supervisor PIN) are public too. Before sharing a demo link, replace them at start with these properties (environment variables in brackets); each one set is applied at every start, also on an existing demo database, and an unset one keeps the committed default. Values are never logged; a password shorter than 12 characters, or a PIN that is not 6 digits (or is one repeated digit or a sequence), stops the start with a message naming the property.

| Property | Account |
|---|---|
| `app.demo.passwords.operator` (`APP_DEMO_PASSWORDS_OPERATOR`) | Super admin (platform operator) |
| `app.demo.passwords.admin` (`APP_DEMO_PASSWORDS_ADMIN`) | Workspace administrator |
| `app.demo.passwords.cakerbakers-owner` (`APP_DEMO_PASSWORDS_CAKERBAKERS_OWNER`) | CakeRBakers owner |
| `app.demo.passwords.cakerbakers-cashier` (`APP_DEMO_PASSWORDS_CAKERBAKERS_CASHIER`) | CakeRBakers cashier |
| `app.demo.passwords.cakerbakers-accounts` (`APP_DEMO_PASSWORDS_CAKERBAKERS_ACCOUNTS`) | CakeRBakers accountant |
| `app.demo.passwords.cakerbakers-pin` (`APP_DEMO_PASSWORDS_CAKERBAKERS_PIN`) | CakeRBakers owner's supervisor PIN |

**CakeRBakers sample client.** A second, separate demo workspace (`pos.CakeRBakersDemoSeed`, `DemoSeed.ORDER + 1200`, keys `demo-cakerbakers-…`, demo profile only): a fictional bakery and cake shop in Nugegoda, LKR, caramel accent, provisioned by the platform operator on client modules *POS + Accounts + Inventory* (V113), so its navigation shows only Overview, Inventory, Quality control (Inventory's release of quarantined lots), Products & materials, Accounting, Receivables, Payables, Point of sale and Settings, and manufacturing, sales/procurement and the other modules answer 403. It holds 33 bakery products with opening stock, registers *Front counter* and *Cake counter* (cash, card, bank transfer / QR with verification on), two couriers, four cake orders and two reservations this week, cash-on-delivery bookings (one delivered and remitted), a closed morning shift and an open afternoon shift with today's sales, and it reconciles. The owner's supervisor PIN at both tills is **560731**; cashiers have no PIN of their own. It is a demo workspace (demo ribbon, demo card terminal and drawer, two-step sign-in optional). The existing demo workspace and personas are unchanged.

The public hosted demo (`hosted-demo` profile) has neither account: it has no platform operator and refuses password sign-ins.

Separate terminals are also supported:

```sh
npm run api
npm run dev
```

`Ctrl+C` stops the owned processes. Demo records survive restarts. For a fresh demonstration, stop both processes and move `.local/postgres` to a different directory before restarting. Do not remove operational customer data using this procedure.

## What works

The release covers three layers: the platform, the Phase 1 commercial core (V1–V9) and the Phase 2 advanced factory
operations (V10–V15), made to work together by the V16 integration pass; Phase 4 finance starts with the general
ledger (V24), taxes (V25), receivables (V26) and payables (V27). Everything below runs against the real
database with tests; limits are listed in [the feature register](docs/FEATURES.md) and [the roadmap](docs/ROADMAP.md).

### Platform and administration

- Responsive workspace, light/dark themes, keyboard search (`⌘/Ctrl+K`), favorites, table search/sort/paging and CSV export; shared spring motion with saved reduced-motion preferences ([motion guide](docs/architecture/MOTION.md)). Tabbed pages follow the URL (`?tab=`), so links into a tab and the browser history work.
- One attention model: the Overview "Needs your attention" panel, the attention center and the header bell show the same counts and items (shortages, overdue orders, approvals, quality alerts, open breakdowns and overdue preventive work, late and stale schedules, recalls), each linking only to pages the user's role can open.
- Session authentication, bcrypt passwords, CSRF protection, rate-limited login and password changes, per-request session revalidation (deactivation or a password reset signs out existing sessions; role changes apply on the next request), two-step sign-in with an authenticator app (V17: TOTP codes, secrets encrypted at rest, ten one-time recovery codes; required for administrators of a real workspace, optional for everyone else, the demo exempt), backend action permissions, tenant-scoped lookups and composite foreign keys. Roles ADMIN, PLANNER, WAREHOUSE, OPERATOR, QUALITY, SALES, VIEWER, MAINTENANCE, FINANCE, (V82) HR and (V84) the till-only CASHIER with a tested page-by-role access matrix.
- Administration: organization settings; a server-paged user directory (edit, deactivate/reactivate, one-time temporary passwords with a forced change, a Two-step column and a reset of another user's two-step sign-in for a lost phone, last-administrator protection; everyone changes their own password and manages their own two-step sign-in from the profile menu); approval policies per document type (stock adjustments and counts, manufacturing orders, purchase orders; nobody approves their own document); CSV imports of items, customers/suppliers and opening stock with templates, dry run and one-transaction commit; a server-paged audit trail with an audited CSV export; accounting-period close and reopen.
- **Industry starter packages** (V83, Administration → Industry packages): versioned, read-only templates for plastics and packaging and for food and beverage (units, categories, PKG- items, draft BOMs and routings, quality and maintenance plans, reason codes, chart-account additions, approval defaults). A preview shows what would be created, what already exists and any conflicts, with section selection and work-center mapping; the apply runs once through the normal commands, never overwrites, leaves BOMs and routings as drafts, respects read-only mode and the plan, and keeps an applied history. Planners are reminded of drafts waiting for review. The food quality checks are starter checks for review by a food-safety lead, not a certified HACCP plan.

### Commercial core (Phase 1, V1–V9)

- Item master: server-paged items with barcode search, audited editing, deactivation, SKU/unit/type locked once used; tenant units with exact item conversions (`UnitService.toBase`); categories, barcodes, variant families and `SEMI_FINISHED` intermediates.
- Customers and suppliers with contacts, terms, credit limits and deactivation. Multi-line sales orders in sales units (draft → confirm → per-line dispatch from released lots → delivered; close short), customer returns with compensating journals and a `RETURN` inspection.
- Multi-line purchase orders in purchase units (draft → submit → independent approval → partial/full receipt; close short), goods receipts into quarantined lots with incoming inspection, supplier invoices with quantity/price variances, supplier returns with debit notes.
- Inventory: lots with quarantine/released status, an immutable quantity/value ledger, FIFO allocation and atomic reservations; warehouses, stock adjustments with threshold approval, transfers that keep quality status, cost and FIFO age, and blind cycle counts.
- Multi-level BOMs (immutable approved revisions, explosion, where-used, compare, cost roll-up) and multi-level MRP (low-level netting, planned production and purchase recommendations pegged to their demand, **Create MO** / **Create purchase**); parent/child manufacturing orders.
- Manufacturing orders: approval → reservation → issue to WIP → start/pause/resume → partial/final output → final quality release → close, with decimal-safe actual costing (materials + conversion reconcile to WIP, output and scrap), balanced journals and server-paged cost register and journal.

### Advanced factory operations (Phase 2, V10–V16)

- **Routings & shifts** (V10): versioned routings (operations, alternate work centers, setup/run minutes, crew, skills, inspection points), approved by a second planner and immutable; shift calendars with breaks, overnight shifts, holidays, overtime and per-work-center assignment behind one working-time service; a skill matrix with certification expiry.
- **Shop floor** (V10): orders snapshot their routing into operations; operators pick a work center and start (setup or run), pause, resume, report and finish operations in sequence with time logs and skill checks; cards read "Step 2 of 2 · Op 20"; orders without a routing keep their order cards and count as one implicit operation in the work-center chips.
- **Work centers and maintenance** (V11): a work center is RUNNING while an operation or an order without a routing runs on it, IDLE otherwise, and MAINTENANCE only through a maintenance work order; every change (production, maintenance, planner correction) is in the machine's history. Downtime with stable reason codes (never overlapping, append-only corrections); corrective requests with independent approval, preventive plans with idempotent generation, checklists, journalized labour and FIFO spare parts; a reason Pareto, MTTR and MTBF on shift working time less downtime.
- **Quality management** (V12): inspection plans with measured and pass/fail characteristics; nonconformance reports from failed inspections or by hand; partial dispositions (concession with independent approval, scrap, return to supplier, rework into a re-inspected lot carrying its cost); CAPA with root cause, owned actions and independent effectiveness checks.
- **Production schedule** (V13): forward finite-capacity scheduling inside shift calendars, maintenance windows and downtime, with alternates, precedence, pins (also by dragging a Gantt bar), draft/publish/compare, late orders, capacity heatmap, next operations on the Shop floor and projected completion in the order drawer; the page, the `schedule` state key and the planners' attention items say when orders, operations, maintenance, downtime or calendars changed since the published run (V16).
- **Traceability & recalls** (V14): a genealogy explorer (graph or tree) from any lot, order, receipt, delivery or supplier, backward to suppliers and forward to customers through every level, transfer, rework and return; recalls that compute affected stock and shipments, contain them through RECALL nonconformances, track customer notifications and close only when everything is notified and dispositioned (or by an independent override).
- **Performance (OEE)** (V15): OEE per work center and business day from records only (shift time, downtime, operation time logs and reports), never a fabricated 0 %; time-weighted roll-ups, loss waterfall, heatmap, six big losses, utilization, data-coverage warnings and closed days that later calendar edits never rewrite.

### Finance core (Phase 4)

- **General ledger** (V24, Accounting page for the new `FINANCE` role and administrators): a chart of accounts per company (asset, liability, equity, income and expense accounts with header accounts, normal balances and contra accounts; system accounts for every posting code and the codes reserved for taxes, receivables and payables; older unknown codes flagged for review), enforced by the database for every journal line; posting dates and sources on every entry with the closed-period guard on the posting date; manual journals (`JV-…`) balanced to the cent with independent approval under a `MANUAL_JOURNAL` approval policy; one reversal per posted entry; chart balances as of any date, account ledgers with running balances and a trial balance as of a date or for a period with CSV export; attention items for journals awaiting the viewer's approval.
- **Taxes** (V25): tax codes with stacked, optionally compound components and effective-dated rate history (a rate used by recorded tax is locked); a Sri Lanka VAT country template (18 % from 1 Jan 2024 and its history, zero-rated and exempt codes; *a starting point to be verified by a qualified accountant; no certification is claimed*) applied idempotently without overwriting edited codes; prices inclusive or exclusive of tax and rounding per line or per document; partner tax registration and exemption certificates, partner and item default codes; exact-decimal `TaxService` calculation with an estimated tax block on sales and purchase orders (nothing is posted yet), and a tax register and VAT return summary with CSV export under **Accounting → Taxes** (FINANCE and ADMIN, V29). Administrators can also use **Administration → Taxes**.
- **Receivables** (V26, Receivables page for finance users and administrators; sales users prepare draft invoices and read): customer invoices (`INV-…`) built from delivered, not yet invoiced delivery lines plus freight or service charge lines, with a live tax preview and tax recorded and posted on the invoice date (dispatch postings stay as they are, so posting adds only the tax, the charges and any price difference; each delivery is invoiced once); credit notes (`CN-…`) as allowances or for customer returns posted after the invoice; cash receipts (`RCT-…`) allocated oldest due first (editable) with advances applied later and reversal of a bounced receipt; customer balances with ageing as of any date and printable/CSV customer statements reconciled to the ledger; attention items for overdue invoices and deliveries ready to invoice; the sales credit check, the order drawer and the customer directory use the customer's open balance.
- **Payables** (V27, Payables page; FINANCE and administrators post, planners and warehouse users read): supplier invoices matched to released receipts in the purchase unit or the base unit, or recorded without a purchase order for services and utilities, each with input tax (recorded and posted to INPUT_TAX for a tax-registered supplier, added to cost otherwise) and a due date from the supplier's payment days; price-allowance and return debit notes; supplier payments (`PAY-…`) allocated to open invoices oldest due first or by hand, partly if needed, with the rest held as a supplier advance and applied later, posted on the payment date after independent approval under a `SUPPLIER_PAYMENT` policy, and reversible for a returned cheque; payment runs creating one draft payment per supplier for everything due by a date; supplier balances and ageing as of a date, open items and statements with running balances and CSV export; attention items for payments awaiting the viewer's approval and overdue invoices.
- **Customer refunds and write-offs** (V46, Receivables): finance users refund unapplied receipt advances, write off invoice balances under an approval policy and review the postings and reversals in customer statements.
- **Dunning** (V47, Receivables → **Collections**; finance users and administrators act, sales users read): ordered dunning levels per company (days overdue, minimum amount, letter text with placeholders, optional credit hold; three defaults seeded for every company); a preview as of a date of each customer's highest level reached and not yet sent, with blocked customers and disputed invoices left out; issued runs (`DR-…`) whose letters and invoice levels are kept as append-only history, printed one per page, exported as CSV or opened as an email draft (no email is sent and no interest or fees are charged); credit holds shown as a warning on sales orders and lifted with a reason; a dunning history per customer and attention items for customers due and holds ready to review.
- **Supplier refunds and write-offs** (V48, Payables page; FINANCE and administrators act, planners and warehouse users read): refunds received (`SRF-…`) of a supplier advance or of a debit note's rest while the supplier owes us, never more than is open and reversible; write-offs (`SWO-…`) of invoice remainders (to payables write-off income, input tax unchanged) and unused advances (to supplier advance loss) under a `SUPPLIER_WRITE_OFF` approval policy with independent approval above a threshold, reversal and a bulk "write off remainders up to a limit" action; Refunds and Write-offs tabs with CSV; statements, ageing and the period-close AP check still reconcile; attention items for write-offs awaiting the viewer and advances open over 60 days.
- **Year-end close and annual statements** (V79, Accounting → **Year-end**; finance users and administrators act, only administrators reopen): fiscal years from a start month (April by default, set in Administration → Accounting periods while no year is closed); a close checklist with pass/fail and links (all months closed from the period-close checklist, no pending journals, write-offs, refunds or payments in the year, balanced trial balance); a closing journal on the year's last day moving every income and expense balance into retained earnings, prepared by one person and approved by another, after which nothing dated in the year can be posted by any feature; an audited reopen of the most recent closed year that reverses the closing journal; annual statements beside the previous year (profit or loss, financial position, changes in equity, cash flows by the indirect method with editable cash-flow categories) with reconciliation warnings, a "Draft — year not closed" label, print and audited CSV — prepared for review, not certified; attention items for years left unclosed over 60 days and closing journals awaiting the viewer.
- **Bank reconciliation** (V80, Accounting → Bank reconciliation; FINANCE and administrators): bank ledger accounts registered with the bank name, the last four digits and an opening reconciled balance; statement CSV files read in the browser with a saved column mapping, validated (dates, amounts, running and declared balances) and imported idempotently with duplicates skipped; scored, explainable auto-match suggestions confirmed by the user, manual one-to-many and many-to-one matches at equal sums, bank charges and interest journalled from a statement line under the manual-journal approval policy and matched when posted; reconciliations (book and statement balance, outstanding deposits, unpresented payments, unrecorded items, difference) finalised at zero with a second person when the finaliser made adjustments, locking matched lines against reversal until an administrator reopens; print and audited CSV; attention items for accounts not reconciled for over 35 days and unmatched lines.
- **Standard costs and variance drivers** (V81, **Costing** page; finance users, planners and administrators act, viewers read): standard cost versions per finished or semi-finished item computed from an approved BOM revision and routing (material at component standard prices, setup and run minutes at work-center standard rates, overhead per hour or as a percentage, expected scrap; multi-level roll-up over components' own approved standards), approved with an effective date and stored unchanged, and standard prices for purchased materials entered or proposed from the last purchase or the average cost. Every manufacturing order with output is compared with the standard in effect when it started: material price, usage and substitution, labour rate, setup and run efficiency, overhead, lot size and yield variances that add up exactly to actual minus standard cost, in-progress orders marked partial; roll-ups by month, product, work center and type with drill-down to the order's material and operation lines, an audited CSV, a Variances section in the order drawer and attention items. A report only: nothing is posted and actual costing is unchanged.

- **Financial statements and period close** (V28, FINANCE and ADMIN): posting-date profit and loss, balance sheet with computed current earnings, cash book with running balances, and a period-close checklist with reconciliation, manual sign-offs and an audited close. Statements support printing and CSV.

- **Finance integration** (V29): tax codes reference the tenant’s chart of accounts. Accounting period activity and the Posted journal date filters use the posting date.

### Enterprise foundation (Phase 5)

- **Operations analytics** (V30) shows daily sales order, production posting, delivery and inspection counts for ADMIN and PLANNER.
- **Demand forecasts** (V31) compares two shipment baselines on completed weeks and shows the source, coverage and backtest results per item.
- **Interface language** (V32) offers English and Sinhala for navigation groups, common shell controls and the language selector. The browser remembers the selection.
- **Telemetry imports** (V33) lets administrators preview local JSON files and record work-center observations with duplicate checks and an audit trail.
- **Phase 5 integration** (V34): analytics date ranges and forecast filters are kept in shareable links; finished goods link to their demand forecast from Products and from Material planning pegging; every work-center drawer lists that work center's imported telemetry observations.

- **Site and warehouse access** (V37) gives administrators a site directory and lets them assign individual warehouses or a whole site. Scoped inventory users see their assigned stock and can record cycle counts for review.
- **Statutory tax** (V41): review effective-dated Sri Lanka templates, configure supplier withholding, review or export certificates, and reconcile statutory schedules in Taxes.
- **Provisioning and subscriptions** (V42): platform operators provision workspaces, assign plans, manage initial administrator handoff, and suspend or reactivate workspace access. Tenant administrators see plan modules, seats and trial status in Administration.
- **Workforce and HR basics** (V82, `/workforce`, WORKFORCE plan module; new HR role): employee records with minimal personal data (personal fields only for HR, administrators and the employee), weekly rosters on the work-center shift calendars with skills, leave and crew gaps (scheduling and OEE unchanged), clock in/out with append-only corrections, weekly timesheets approved by a supervisor who is not the employee, leave with half days, balances and independent approval, labour rates per employee or grade with a labour cost report by work center and week, and an audited payroll preparation CSV (no statutory deductions calculated).
- **Point of sale** (V84, `/pos`, POS plan module; new CASHIER role and demo persona *demo.cashier*): registers per warehouse with gap-free receipt numbers, an effective-dated price book with a tax code per entry, open prices, charges and quick keys; till sessions with an opening float, cash in/out, X reports, a blind close with over/short and manager review above a threshold; checkout by barcode, search or quick key with unit conversion, line and sale discounts within limits, park/resume and logged voids; split payments in cash with change, card, bank/QR, on account (credit limit and hold checked, posted as a receivables invoice) and store credit; single-use supervisor PIN approvals; returns, exchanges and same-session post-voids; 80/58 mm receipts with "COPY" on reprints; sales, payment, cashier and session reports with CSV (cost and margin for finance and administrators only). Each sale and return issues or restocks stock and posts one balanced journal entry on the session's business date in one idempotent transaction; the till never sells offline but keeps the cart and a pending payment safe until the connection returns. Shortcuts F2, F4, F8 and Esc.
- **Retail scale labels** (V88) let staff configure a store’s EAN-13 weight labels in Products and add the exact weight to the POS cart with a scan.
- **Cashier pickup orders** (V89) hold stock for product reservations and record custom cake instructions and cash advances. Cashiers collect the order through the same till and print its sale receipt.
- **Cashier history controls** (V91) show receipts and shifts for review. Cashier refunds and pickup cancellations require approval through an authorized POS manager or administrator.
- **Cake orders and reservations** (V115) add structured cake details, a production schedule and calendar, reservation expiry, collection of reservations in several visits, and deposit, balance-due and payment status on every booking.
- **Cash on delivery** (V116) delivers a booking through a courier: planning, dispatch with courier custody of the held stock, failure, refusal, retry and return to stock, the delivered order sold on a COD tender, courier collections, till remittances with fee, over/short and approval, an outstanding report and COD checks in the daily reconciliation.

## Try the complete workflow

1. Create a customer and a multi-line sales order under **Sales orders**, then confirm it.
2. In the order drawer, **Plan** a line: the manufacturing order takes the line's product (approved BOM) and unplanned quantity. Assign a work center.
3. Approve as a **different** administrator/planner. In the demo, switch users from the avatar menu. Self-approval is blocked.
4. In the order drawer, reserve materials, issue and release, then start production. Resolve raw-material shortages through **Purchasing → From shortages** (or **Material planning → Create purchase**), approve the order as a different user, **Receive goods**, then pass the lot in **Quality control**; for a semi-finished material use **Create child orders for shortages** in the order drawer (or **Create MO** in Material planning).
5. Record output on **Shop floor**; partial output retains unfinished WIP cost. Output lots remain quarantined. For a product with an approved routing (**Routings & shifts**), first run its operations on the Shop floor (pick the work center, start, report, finish); output follows the last operation.
6. Pass each final inspection in **Quality control**.
7. Dispatch released goods per line from the sales order drawer; record a customer return against a delivery if needed (it waits in **Quality control**). As a finance user, invoice the deliveries and record the customer's payment under **Receivables**. Review **Costs & reports**, **Inventory → Ledger** and **Administration → Audit trail**.
8. Close the fully reconciled manufacturing order.

The Phase 2 walkthroughs (routings and the shop floor, maintenance, quality management, the production schedule,
traceability and recalls, OEE) use the demo data and are listed step by step in
[workflow acceptance](docs/workflows/ACCEPTANCE.md).

## Verify

```sh
npm run typecheck
npm run build
npm run test:api
```

Database tests launch an isolated real PostgreSQL process; Docker is not required. Browser QA and verification evidence are recorded in [docs/VERIFICATION.md](docs/VERIFICATION.md). Build output and runtime data are ignored.

## Production deployment

A Docker Compose configuration includes PostgreSQL, the API, a built web app and Caddy HTTPS. It intentionally publishes **only** HTTP/HTTPS ports. Create the secret files with `scripts/init-secrets.sh` (they live in the git-ignored `./secrets/`, never in `.env`), and set a valid DNS hostname in your environment or an ignored `.env`; see `.env.example` and [deployment instructions](docs/deployment/OPERATIONS.md). This Docker configuration requires validation on the target host before use; Docker was unavailable in the build environment.

Production uses an external database and disables the demo login. First startup requires `BOOTSTRAP_EMAIL` and a unique `BOOTSTRAP_PASSWORD` of at least 16 characters. The API also requires `MFA_ENCRYPTION_KEY` (the base64 of 32 random bytes, for example `openssl rand -base64 32`) and refuses to start without it; it encrypts the two-step sign-in secrets, so keep it with the database backups: it cannot be rotated, and losing it means every user's two-step sign-in must be reset by an administrator (or, if no administrator can sign in, cleared in the database). At the first sign-in the bootstrap administrator must set up two-step sign-in with an authenticator app before using the workspace, and so must every later administrator (`MFA_REQUIRED_FOR_ADMINS`, default `true`). Create a second authorized user for independent approvals, and a second administrator who can reset a lost phone. Production is initially empty: configure the organization, then create items, customers/suppliers and opening stock by hand or with **Administration → Imports**, register work centers and BOMs, and procure and quality-release further materials.

## Project map

```text
apps/erp-web/                 React + TypeScript + Vite UI
services/erp-api/             Spring Boot API, domain services, migrations, DB tests
infrastructure/docker/       API/web images, reverse proxy, HTTPS gateway
scripts/                     Local development, encrypted backup, isolated recovery
.github/workflows/           CI checks
.openapi/                    Machine-readable API contract
docs/                       Architecture, ERD, workflow acceptance, readiness, roadmap
```

See [architecture](docs/architecture/ARCHITECTURE.md), [database model](docs/database/MODEL.md), [API contract](docs/api/API.md), [feature register](docs/FEATURES.md), and [roadmap](docs/ROADMAP.md). The production-readiness checklist explicitly tracks email self-service recovery, granular plant/warehouse permissions, full accounting, multi-factory operations, offline synchronization, licensing, Windows installation, security assessment, backup drills and load testing. No claim of regulatory compliance or commercial readiness is made.
