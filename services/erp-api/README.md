# erp-api — backend developer guide

Java 21 / Spring Boot 3.5 modular monolith on PostgreSQL (Flyway). One deployable, split into domain packages so that
features can be built in parallel without editing the same files. Architecture decisions: [ARCHITECTURE.md](../../docs/architecture/ARCHITECTURE.md);
data model: [MODEL.md](../../docs/database/MODEL.md); HTTP contract: [API.md](../../docs/api/API.md).

## Everyday commands

Run from the repository root. `scripts/maven.mjs` runs `./mvnw` on macOS/Linux/CI and `mvn` from `PATH` on Windows.

| Task | Command |
|---|---|
| All backend tests (real embedded PostgreSQL, no Docker) | `npm run test:api` |
| One test class | `node scripts/maven.mjs -f services/erp-api/pom.xml test -Dtest=MyFeatureTest` |
| Format the code (palantir-java-format via Spotless) | `node scripts/maven.mjs -f services/erp-api/pom.xml spotless:apply` |
| Check formatting (CI runs this) | `node scripts/maven.mjs -f services/erp-api/pom.xml spotless:check` |
| Demo API on 127.0.0.1:8080 | `npm run api` |

Spotless is not bound to the build lifecycle: `test`/`package` never reformat or fail on style, but CI fails on
unformatted code, so run `spotless:apply` before committing. On a low-memory machine set `MAVEN_OPTS=-Xmx512m` and run
one Maven command at a time. Embedded-Postgres `ERROR:` lines in test output are expected (negative-path tests); judge a
run by `target/surefire-reports/*.xml`.

## Point of sale (V84)

Point of sale is at `/pos` when the workspace plan includes POS. ADMIN and SALES set up registers, price entries,
quick keys and payment methods. Assign each CASHIER to a register before opening a shift. FINANCE can read receipts,
sessions, returns and reports. Use the demo cashier persona to try the seeded till. A checkout is priced and posted by
the API, and retries use the same idempotency key if the browser never receives confirmation.

The POS API is rooted at `/api/pos`. The till reads registers, catalog, scans and customers there. It sends carts to
`POST /registers/{id}/quote` before charging and return lines to `POST /returns/quote` before choosing the refund
tenders. Checkout and refunds update stock and the ledger in the same transaction. The till closes with a blind
cash count and managers review discrepancies above the register threshold.

A shop can run a shop server on its own network (V126, `docs/deployment/SHOP_SERVER.md`): the same application with
`app.edge.enabled=true`, paired with the workspace through `/api/pos/shop-servers` and talking to it only through the
device API `/edge-api/v1/**`. While the cloud is reachable it forwards the tills' requests; while it is not, it answers
the offline pack, receipt numbers and sales itself and forwards them, in order and with the tills' keys, on return.

## Package layout

| Package | Owns |
|---|---|
| `lk.dexlanka.erp` | `ErpApplication` only (component scan root) |
| `jobs` | EP-4a durable background jobs. `BackgroundJobQueue` accepts workspace-scoped requests from backend services. `BackgroundJobRunner` leases ready requests for registered handlers and records all attempts. |
| `operations` | MB-14a production operations, provider-neutral (see "Observability endpoints" below): `OperationsSettings` (`app.operations.*`), `Readiness` (the `/api/health/ready` checks), `BuildVersion` (`/api/version` from build-info), `LogContext` (the MDC keys `requestId`, `tenantId`, `userId`, `route`), `LogFormatEnvironment` (`APP_LOG_FORMAT`, registered in `META-INF/spring.factories`), `RequestMetrics` (bounded in-memory request counters), `WorkspaceRateLimit` (per-workspace token bucket), `OperationsSnapshot` (`/api/operator/metrics`). The HTTP side lives in `platform` (`OperationsController`, `WorkspaceRequestContext`, `RequestCorrelation`) and `operator` (`OperatorMetricsController`). |
| `outbox` | EP-4a event delivery. `OutboxRelay` registers typed subscriptions and enqueues captured deliveries through the job runner. `OutboxDeliveryService` records a receipt for each successful consumer and event. |
| `notifications` | V124 notifications centre (ADMIN; the till's receipt for POS roles; customer settings for SALES): `Channel`, `NotificationEvent` (16 events since V126's `OWNER_SHOP_SERVER_OFFLINE` and V128's `STOCK_EXPIRING`, audience, variables, sample values), `Addresses` (Sri Lankan phone normalisation to E.164, masking, per-workspace hashes), `Templates` (built-in `notifications/templates.json` in en/si/ta, single-pass rendering, validation, SMS parts), `Senders` (the `SmsSender`, `WhatsAppSender`, `EmailSender` interfaces and `DeliveryFailure`), adapters `SmtpEmailSender` (JDK sockets, STARTTLS/SSL, AUTH PLAIN only over TLS), `HttpSmsSender` (JDK `HttpClient`, templated URL/body/auth), `WhatsAppCloudSender`, and `NotificationChannels` (`app.notifications.*`; providers `none`/`dev`/real, the development inbox only where `dev-inbox` is on). `NotificationQueue` (render, dedupe per event occurrence and recipient, opt-out and address checks, `NOTIFY_SEND` job), `NotificationSendJob` (sends in the message's workspace, retries with backoff, hourly limits under an advisory lock), `NotificationHooks` + `NotificationOutboxConsumer` (V87 consumer `NOTIFICATIONS` on cake, COD and bank-transfer audit events), `NotificationShopServerConsumer` (consumer `NOTIFICATIONS_SHOP_SERVERS` on `SHOP_SERVER_OFFLINE`: the owner's V126 shop-server alert), `NotificationStockExpiryConsumer` (V128 consumer `NOTIFICATIONS_STOCK_EXPIRY` on `STOCK_EXPIRING`: a consumer's event types are fixed at its first relay, so a new event needs a new key), `NotificationDailyJob` (`NOTIFY_DAILY` chain per workspace: pickup reminders and the owner's summary), `NotificationService`, `NotificationQuery`, `NotificationController` (`/api/admin/notifications/**`, `/api/partners/{id}/messaging`), `AccountMail` (activation, invitation and password-reset e-mails for MB-2b), `NotificationDemoSeed` (`ORDER + 1240`). `pos.PosReceiptMessageService` + `PosReceiptMessageController` send the till's digital receipt |
| `platform` | `Store` (posting primitives; V24: `journal` posts on a posting date — system postings on today's Asia/Colombo date — and multi-line MANUAL/REVERSAL entries through an overload, `openPeriod(actor, postingDate)`, `today()`), `Actor` (identity + role checks), `ErpUser` (principal with its session version), `SecurityConfig`, `LoginRateLimit`, `SessionGuard` (per-request revocation, role refresh, forced password change; V17: the `MFA_REQUIRED` code step and the `MFA_SETUP_REQUIRED` administrator gate, from session attributes), `Passwords` (the password rule, temporary passwords), `PasswordService` + `AccountCommands` (self-service change), `PasswordAttemptLimit` (V9: 5 wrong current passwords per account in 15 minutes, then 429), `AuthController` (`/api/health`, `/api/auth/*`); V17 two-step sign-in: `Totp` (RFC 6238 codes and Base32), `MfaSecrets` (AES-256-GCM encryption of the secrets under `app.mfa.encryption-key` / `MFA_ENCRYPTION_KEY`; the API refuses to start without it), `MfaPolicy` (administrators of a non-demo workspace must use it, `app.mfa.required-for-admins`), `MfaAttemptLimit` (5 wrong codes per account in 15 minutes, then 429), `MfaService` + `MfaController` (`/api/auth/mfa/*`: set-up, enable, the code step, recovery codes, disable); V97 (MB-0g) first-administrator activation links: `AccountActivation` (issue inside an operator command, check, activate; tokens hashed, single use, 24 hours), `ActivationController` (public `/api/auth/activation`, `/api/auth/activation/check`), `ActivationAttemptLimit` (invalid links per client address, in the database: 10 in 15 minutes block the address, which then gets 429 for a link that is not usable while a valid, eligible link still works; one `ACTIVATION_BLOCKED` event per block; failures older than the window are deleted as `sign_in_attempts` are), `ActivationRateLimit` (30 requests per address per minute to both routes, in memory, 429 before any database access, like `LoginRateLimit`); `ApiErrors` (the single `@RestControllerAdvice`) |
| `catalog` | Organization, user accounts, partners (maintenance and directory in `Partner*` files), items, work centers (machines), BOM revisions; item master (V4: `ItemService`, `UnitService` conversion service, `CategoryService`, `VariantService`, `ItemQuery`); multi-level BOMs (V7: `BomGraph` structure + roll-up, `BomService` copy/edit-draft + approval rules called from `CatalogService.approveBom`, `BomQuery` explosion/where-used/compare/cost, `BomStateSections`); V119 product photos (MB-6g interim): `ItemImages` (upload, replace and remove as JSON data URLs, at most 300 KB, JPEG/PNG/WebP checked by magic bytes, 256 px thumbnail through `javax.imageio`, version-checked and audited `ITEM_IMAGE_ADDED`/`_REPLACED`/`_REMOVED`; a removed photo keeps its row so the version only grows), `ItemImageController` (`GET /api/items/{id}/image?size=full\|thumb&v=` for anyone signed in, cashiers included, with ETag and a year-long immutable cache when `v` matches; `POST …/image`, `POST …/image/remove` for ADMIN and PLANNER); `image_version` in item reads and the POS catalogue and scan. MB-6g/MB-4a will move the bytes to the file store |
| `procurement` | Multi-line purchase orders in purchase units (`PurchaseOrderService`: draft/submit/independent approval/cancel/close short, drafts from MRP shortages), goods receipts per line (`ReceivingService`), supplier invoices with quantity/price variances (`SupplierInvoiceService`), supplier returns (`SupplierReturnService`), the read model (`ProcurementQuery`), open MRP supply (`ProcurementSupply`), shared rules (`PurchaseRules`) and the original single-item contract (`ProcurementService`) |
| `quality` | Incoming and final inspections (including the supplier return of a failed incoming lot and MO completion after the last final release); the paged inspection list (V9: `InspectionQuery`). V12 quality management: inspection plans, defect codes and measurement evaluation (`InspectionPlanService`, `InspectionPlanQuery`), nonconformance reports and dispositions (`NcrService`, `NcrQuery`), rework orders (`ReworkService`), CAPA (`CapaService`, `CapaQuery`), shared rules (`QualityRules`: lot hold settling, MO completion, accounts) and keyset paging (`QualityPaging`). `NcrService` calls `procurement.SupplierReturnService` (joining its transaction) to post RETURN_TO_SUPPLIER dispositions |
| `sales` | Multi-line sales orders in sales units (V9: entered quantity/unit/factor/base quantity through `catalog.UnitService`; draft/confirm/cancel/close short), per-line dispatch (revenue/receivables and COGS per delivery), customer returns (`ReturnsService`), the sales read model (`SalesQuery`); EP-1c `CreditControl` (tenant credit policy, exposure, enforcement inside confirm/legacy sale/dispatch, credit overrides) |
| `manufacturing` | Manufacturing-order lifecycle: snapshot, approval (V9: per the `MANUFACTURING_ORDER` approval policy), reservation, issue, start/pause/resume, output, close/cancel; parent/child orders (V7: `ChildPlanning` shortages, `OrderTreeService` child orders, `OrderTreeQuery` order tree); the paged order list (V9: `ManufacturingQuery`); V10 operations: `OperationPlanner` (routing snapshot at creation and the lifecycle hooks `ManufacturingService` calls: release, pause, cancel, output limits; work-center RUNNING/IDLE for operations and, since V16, orders without a routing, each change recorded in `machine_status_changes` with source OPERATION or ORDER), `OperationService` (shop-floor start/pause/resume/setup-done/report/finish, time logs, skill check), `OperationQuery` (order operations, queue per work center, work-center summary, time logs) |
| `routing` | V10 master data and working time: versioned routings (`RoutingService` draft/approve/copy/make-current, `RoutingQuery` list/detail/compare), shift calendars (`ShiftCalendarService` patterns/calendars/exceptions/assignment, `CalendarQuery`, and **`CalendarService`**, the public working-time service: `availableMinutes(tenant, machineId, date)`, `workingIntervals(tenant, machineId, from, to)`, `availability(...)`), skills (`SkillService`, `SkillQuery`, public `SkillRules.check`) |
| `reporting` | `GET /api/state` (`StateQuery` + the `StateContributor` contract), `GET /api/manufacturing/{id}` (`OrderDetailsQuery`), cross-domain sections: inventory (lots, ledger), MRP, dashboard, audit/sync, finance; multi-level MRP (V7: `MrpPlanner` engine, `PlanningStateSections` with the isolated `incomingPurchaseSupply(tenant)` query, `PlanningQuery`); Costs & reports (V9: `ReportQuery` paged cost register and journal, `ReportsController`) |
| `maintenance` | V11 maintenance and downtime: `DowntimeService` (report/close/correct downtime), `WorkOrderService` (corrective request, independent approval, schedule, start/progress/labour/complete, cancel, labour-rate settings), `SparePartService` (FIFO issue and returns of `SPARE_PART` items), `PlanService` (preventive plans, idempotent generation, run-hour meter), `MachineStatusService` (planner status correction), `MaintenanceRules` (shared rules: machine MAINTENANCE/IDLE transitions and their history, downtime insert/close, checklists), `MaintenanceQuery` + `MaintenanceMetrics` (paged read model, MTBF/MTTR/Pareto; V16: MTBF on `routing.CalendarService` working time less the downtime inside it), `MaintenanceStateSections` |
| `scheduling` | V13 finite-capacity scheduling: `ScheduleEngine` (pure forward scheduler: calendars minus blocks, one operation at a time per work center, splitting, sequence and parent/child precedence, running work, alternates, pins, horizon), `ScheduleInputs` (loads the engine input: `routing.CalendarService` working intervals, maintenance windows and the `machine_downtime` view, open orders/operations with remaining minutes and allowed work centers, estimates, pins), `ScheduleService` (run, publish, discard, pin/unpin validated by scheduling, duration estimates), `ScheduleQuery` (runs, run detail, Gantt, late orders, capacity load, compare, next operations, order projection, pins), `ScheduleStateSections`, `ScheduleChanges` (V16 stale-schedule hint: relevant audited changes since the published run was created) |
| `traceability` | V14 genealogy and recalls: **`TraceService`**, the trace engine and the one public read service recalls use (`forward`/`backward` lot closures over the `lot_genealogy_links` view with depth-limited, cycle-safe recursive CTEs, `origins`, `supplierLots`, plus the `search` and `trace` graph/tree read endpoints), `RecallService` (open/refresh/contain/notify/close/cancel, `outstanding` close check, audited export), `RecallQuery` (paged list, detail, notification CSV), `RecallStateSections`, `TraceController`, `RecallController` |
| `performance` | V15 OEE and utilization (read model plus closed-day snapshots): `OeeCalculator` (pure per-day calculation: time classification, A/P/Q/OEE, losses, warnings; `Spans` interval arithmetic), `OeeEngine` (loads working time through `routing.CalendarService`, the `machine_downtime` view, operation time logs/reports and production actuals; merges closed snapshots with live figures), `Rollup` (time-weighted roll-ups), `PerformanceQuery` (OEE matrix, losses, day detail, the state key), `PerformanceService` (close / recalculate days), `PerformanceStateSections`, `PerformanceDemoSeed` |
| `demo` | `DemoDatabase` (embedded PostgreSQL for the `demo`/`test` profiles), `DemoSeed` (demo tenant, or first-start bootstrap tenant outside demo), `DemoPersonas` (V11 adds `MAINTENANCE`), `IntegrationDemoSeed` (V9), `RoutingDemoSeed` (V10), `MaintenanceDemoSeed` (V11), `QualityDemoSeed` (V12), `ScheduleDemoSeed` (V13), `TraceabilityDemoSeed` (V14); `performance.PerformanceDemoSeed` (V15) lives in its feature package |
| `admin` | V8 administration (ADMIN only): `UserAdminService` + `UserQuery` (edit, deactivate/reactivate, temporary passwords, V17 reset of another user's two-step sign-in, directory with `mfa_enabled`/`mfa_enabled_at`), `ApprovalPolicyService` (public `evaluate(tenant, documentType, amount, creatorId)` → `Decision`, `approverDecision`, `autoApproval`; used by `inventory` for stock adjustments and, since V9, by `manufacturing` and `procurement` for order approval; V24 adds the `MANUAL_JOURNAL` document type, approved by FINANCE/ADMIN only, listed by `GET /api/approval-policies` but not by the administration list) + `ApprovalPolicyController` (`GET /api/approval-policies` for every role), `ImportService` with `ImportKind`s `ItemImport`, `PartnerImport`, `OpeningStockImport` and the `CsvFile` reader; V105 adds `XlsxReader`/`XlsxWriter` (JDK-only workbook read and template write), `ImportSource` (CSV, pasted cells or XLSX with a column mapping), `ImportMapping` (header suggestions and synonyms), `ProductImport` (background kind: item, variant, barcode, price and opening lot per row) and `ImportJobService` + `ImportJobHandler` + `ImportJobController` (chunked V86 jobs, cancel, retry, failed-row CSV), `AuditQuery` (paged trail, facets, streamed CSV export), `PeriodService` (close/reopen accounting periods; V24: ADMIN and FINANCE), `AdminController` |
| `accounting` | V24 general ledger (FINANCE and ADMIN): `ChartService` (chart-of-accounts maintenance: create, edit, deactivate/reactivate under the structural rules), `ManualJournalService` (manual journals `JV-…`: draft/edit, submit, independent approval per the `MANUAL_JOURNAL` policy, return to draft, cancel; posts one MANUAL entry through `Store.journal`), `ReversalService` (reverses a manual journal's entry once with a REVERSAL entry; EP-1c: refuses an entry owned by a document, named by `EntryOwner`), EP-1c `PeriodCloseOverrides` (close overrides; the `admin.PeriodCloseGuard` every period close runs), `AccountingQuery` (chart with balances as of a date and roll-ups, account ledger with opening/running balance, trial balance as of a date or for a period, journal list/detail, entry detail, the policy), `AccountingRules`, `AccountingStateSections` (`accounting` state key), `AccountingController`, `AccountingDemoSeed`. **V79 year-end close**: `FiscalCalendar` (fiscal years from the start month), `YearEndService` (start month, prepare, independent approval, cancel, ADMIN reopen through `ReversalService#reverseClosing`, cash-flow categories), `YearEndQuery` (years, close checklist, closing lines, categories), `AnnualStatementsQuery` (profit or loss, financial position, changes in equity, indirect cash flows with comparatives and reconciliations; CSV), `YearEndCommands`, `YearEndController`, `YearEndStateSections` (`year_end`, 5900), `YearEndDemoSeed`; the year lock is `Store#openYear` in the shared posting guard. **MB-27f daily reconciliation** (read-only, FINANCE and ADMIN): `DailyReconciliationQuery` (`/accounting/reconciliation/daily`, `/days`, CSV export; POS, bank and cash, tax lines), `ControlReconciliation` (receivables and payables control, day and ageing lines; stock valuation per account and the day's movements), `DailyReconciliationChecks` (lots, outgoing references, serial units, open serial sales and warranties), `SubledgerBalances` (shared with `PeriodCloseQuery`), `DailyReconciliationController`, `ReconciliationStateSections` (`reconciliation`, 12100, cached per workspace), `ReconciliationDemoSeed` |
| `tax` | V25 taxes: **`TaxService`**, the public calculation API (`calculate(actor, Document)` → `Result`: per-line base and component taxes, totals per code; `record(actor, Source)` writes `tax_lines` inside the caller's posting transaction, for V26/V27), `TaxCalculator` (pure exact-decimal maths: compound components, inclusive/exclusive prices, per-line/per-document rounding), `TaxRegime` country templates (`SriLankaTaxRegime`), `TaxAdminService` (codes, components, rate versions, settings, template application, partner/item tax profiles; ADMIN and FINANCE from V29), `TaxQuery` (codes with rate history, settings and templates, profiles, order estimates, register, VAT return, CSV exports), `TaxController`, `TaxDemoSeed` |
| `receivables` | V26 receivables (FINANCE and ADMIN act; SALES drafts and reads): `InvoiceService` (customer invoices `INV-…` from delivered, not yet invoiced delivery lines plus charge lines; draft create/update/cancel, read-only preview, posting: tax through `tax.TaxService#calculate`/`#record` and one entry for tax, charges and the price difference), `CreditNoteService` (`CN-…` allowances and return-linked credit notes), `ReceiptService` (`RCT-…` receipts with allocation, advances applied later, reversal), `ReceivablesQuery` (paged invoices, credit notes and receipts with tabs and filters, details, uninvoiced delivery lines, a customer's open items), `StatementQuery` (ageing per customer as of a date with totals, statements with running balance and ledger reconciliation, statement CSV), `ReceivablesRules`, `ReceivablesStateSections` (`receivables` state key), `ReceivablesController`, `ReceivablesDemoSeed` |
| `payables` | V27 payables (FINANCE and ADMIN post; PLANNER/WAREHOUSE read): `PayableInvoiceService` (invoices without a purchase order to expense accounts, price-allowance debit notes, applying a debit note), `SupplierPaymentService` (payments `PAY-…`: draft/edit, submit, independent approval per the `SUPPLIER_PAYMENT` policy, return, cancel, reversal, applying an advance; `insertDraft` for runs), `PaymentRunService` (`PR-…`: one draft payment per supplier), **`PayablesPostings`** (public: input tax of supplier invoices and the payables side of supplier returns, called by `procurement.SupplierInvoiceService`/`SupplierReturnService` inside their transaction), `PayablesRules` (open/pending SQL, numbering, locks), `PayablesQuery` (keyset-paged invoices, debit notes, payments and runs, details, open invoices, run proposal and CSV, ageing, open items, statements and CSV), `PayablesStateSections` (`payables`, 3700), `PayablesDemoSeed`. **V48 settlement**: `SupplierRefundService` (refunds `SRF-…` of an advance or a debit note's rest, reversal), `SupplierWriteOffService` (write-offs `SWO-…` of invoice remainders and unused advances: create/submit, edit a returned draft, independent approval per the `SUPPLIER_WRITE_OFF` policy, return, cancel, reversal, bulk remainders), `SettlementCommands`, `SettlementQuery` (keyset-paged refunds and write-offs, details, CSV, the policy, bulk candidates), `SettlementController`, `SettlementStateSections` (`payables_settlement`, 5800), `SettlementDemoSeed` |
| `banking` | V80 bank reconciliation (FINANCE and ADMIN; reopen ADMIN): `BankAccountService` (register/edit bank accounts on BANK-group ledger accounts; last four digits only), `StatementImportService` (read-only preview and idempotent import of mapped CSV rows `BSI-…`: dates, amounts, running/declared balances, duplicate fingerprints, delete while unmatched), `StatementParser` (pure mapping and amount/date rules), `AutoMatcher` (pure, deterministic one-to-one suggestions: amount + reference or amount + date window, scored and explained), `MatchingService` (manual/suggested matches with equal sums, unmatch, charge/interest/other journals from a statement line through `accounting.ManualJournalService`), `ReconciliationService` (`REC-…`: create, edit, finalise at zero difference or submit for a second person, approve, return, delete, ADMIN reopen; freezes items and locks matches), `ReconciliationFigures`, `BankingRules`, `BankingQuery` (accounts, eligible accounts, keyset-paged imports, statement lines, candidates and reconciliations, suggestions, details, CSV), `BankingController`, `BankingStateSections` (`banking`, 6000), `BankingDemoSeed` |
| `dunning` | V47 dunning (FINANCE and ADMIN act; SALES reads; part of the FINANCE module with receivables): `DunningRules` (package-private engine: active levels, the proposal per customer as of a date from open posted invoices at their current open amount with blocks and disputes left out, single-pass placeholder rendering with `Matcher.quoteReplacement`, letter money and dates), `DunningService` (levels editor, idempotent issue of a run with letters, lines and credit holds, blocks, disputes, lifting a hold), `DunningQuery` (levels, preview, runs, letters, CSV, customer history and hold, blocks, disputes, holds), `DunningStateSections` (`dunning` key), `DunningDemoSeed` (`ORDER + 470`). Reads the receivables tables through SQL only; posts nothing to the ledger and charges no interest or fees. |
| `costing` | V81 standard costs and variances (ADMIN, FINANCE and PLANNER act; VIEWER reads; core module): `StandardCostCalculator` (per-good-unit standard from an approved BOM revision and routing: material at component standards, else a cycle-safe roll-up of their BOM and routing, else the item master standard cost; setup per standard lot and run per unit at work-center standard rates; overhead per hour or % of labour/machine; expected scrap), `StandardCostService` (draft/edit/recompute, approve with supersede, cancel, work-center rates, the audited CSV download), `VarianceEngine` (package-private read model: per order with output, the standard in effect on its start date, material price/usage/substitution, labour rate, setup/run efficiency from time logs, overhead efficiency/spending, lot size, yield, an unexplained line that is zero in normal cases; drivers rounded to 6 decimals with the rounding on the largest so they add up exactly to actual − standard), `CostingQuery` (keyset-paged versions, coverage, proposal, rates, register, drill-down, roll-ups, CSV, attention), `CostingController`, `CostingStateSections` (`costing`, 6100), `CostingDemoSeed` (`ORDER + 510`). Reads manufacturing orders, the stock ledger, production actuals and time logs through SQL only; posts nothing and leaves actual costing unchanged. |
| `backup` | V35 local server (Phase 3): `BackupCrypto` (the DLBK1 encrypted format: AES-256-GCM STREAM chunks under a random data key wrapped with RSA-OAEP-SHA256), `BackupKeys` (the owner's RSA key pair, key ids, the passphrase-sealed private key file), `BackupFiles` + `BackupManifest` (writing, committing and verifying backups and their manifests), `Retention`, `BackupStatusFile` (the status record the scripts write), `BackupHealth` (the attention rules), `BackupMonitor` + `BackupController` + `BackupStateSections` (`GET /api/admin/backups`, state key `backups`), `DemoBackupStatus`; the command-line **`ServerTool`** run by `deploy/windows` from the application jar (`keygen`, `backup`, `verify`, `restore`, `retention`, `migrate`, `validate`, `inspect-db`, `status`, `version`) with `ServerConfig`, `DatabaseTools` (JDBC, Flyway, row counts, consistency checks) and `PgProcess` (pg_dump/pg_restore with the password in the child's environment only). `ServerTool` uses no Spring context |
| `deploy` | MB-1b deploy step: `SchemaMigrate`, run by the compose `migrate` services from the API jar (no Spring context; `java -Dloader.main=lk.dexlanka.erp.deploy.SchemaMigrate -cp app.jar org.springframework.boot.loader.launch.PropertiesLauncher`): Flyway migrations as the schema owner, then the `db/callback/afterMigrate__runtime_role_grants.sql` callback that re-grants the runtime role and refuses an unsafe one. The integration tests migrate through it too (`TestDatabase`). `RuntimeRoleCheck` (outside the `demo` and `test` profiles) stops the API at start on a superuser, BYPASSRLS or owner connection; `DATABASE_USER` defaults to `dexlanka_app` and Spring's Flyway is off except in the `demo` profile |
| `licensing` | V36 licensing (Phase 3): `Licence` (strict format-1 payload), `SignedDocument` + `Canonical` (detached Ed25519 signature over the canonical JSON payload), `KeyRing` (embedded vendor public keys by key id in `licensing/vendor-keys.json`; `dev-` keys only with `app.licensing.trust-dev-keys`), `LicenceEvaluator` (pure state machine VALID → GRACE → EXPIRED, EVALUATION/MISSING/INVALID, DEMO; trusted-time clock), `LicenceService` (install/replace, evaluation, user limits, trusted time, read models; public `readOnly(tenant)`), `LicenceEnforcement` + `ReadOnlyPolicy` (its own Spring MVC interceptor: read-only mode refuses business writes with 403 `LICENCE_READ_ONLY`; `@ReadOnlyAllowed` opts a write endpoint out), `OnlineValidator` (optional signed online check, background only), `LicensingJobs` (startup user-limit sync and the five-minute bookkeeping), `LicenceStateSections`, `LicensingSettings` (`app.licensing.*`). It touches no other package's tables except reading `users`, `tenants` and `factories`; the user limit is the `users_licence_limit` trigger |
| `companies` | V121 (MB-28a) companies and memberships: `CompanyService` (create, edit/deactivate, grant/change/remove memberships; ADMIN in the session company and an ADMIN membership in the target company), `CompanyQuery` (`GET /admin/companies`, `/admin/companies/{id}`), `CompanyController`, `CompanyDemoSeed` (`ORDER + 1210`, factory demo company `EXPORT`). The session company itself lives in `platform`: `Actor.company()`, `CompanyContext` (request company → `app.company_id` on every borrowed connection), `Store.lock` (command company, transaction-local), `CompanySwitch` (`POST /api/auth/company`), `SessionGuard` (membership role, ends sessions of removed memberships and deactivated companies). |
| `workforce` | V82 workforce and HR basics (WORKFORCE plan module; HR role): `WorkforceRules` (role sets, overtime and leave-day arithmetic), `EmployeeService` (employees with minimal personal data, employee skills, labour rates, workspace settings, payroll export audit), `RosterService` (weekly assignments on the V10 calendars, day exceptions, copy week), `AttendanceService` (clock in/out, recorded entries, append-only corrections and voids, timesheet submit/approve/return with the independence rule), `LeaveService` (types, allowances, requests with half days, approve/reject/cancel), `WorkforceQuery` (employees with field-level privacy, rosters with leave and crew gaps, attendance, leave lists and balances, rates), `TimesheetQuery` (daily rostered/attended/productive/idle/overtime, timesheet lists, labour cost by work center and week, payroll preparation and its CSV), `WorkforceController` (`/api/workforce/**`), `WorkforceStateSections` (`workforce`, 6200), `WorkforceDemoSeed` (`ORDER + 520`) |
| `industry` | V83 industry starter packages (ADMIN): `PackageCatalog` (loads `resources/industry-packages/index.json` and every `<code>/<version>.json` at startup through `PackageFormat`, the strict schema check: unknown fields, bad references, prefix, file-name and value errors stop the API), `PackageDefinition` (the file format), `Section` (apply order, plan-module path), `PackagePlanner` (classifies every entry for a workspace: CREATE, EXISTS, CONFLICT, EXCLUDED, UNAVAILABLE, NOT_SELECTED, NOT_ENTITLED; work-center mapping; read-only and entitlement checks), **`IndustryPackageService`** (`apply`, and the provisioning hook `applyForProvisioning`), `IndustryPackageQuery`, `IndustryPackageController`, `IndustryStateSections` (`industry_packages` state key), `IndustryDemoSeed` |
| `pos` | V84 point of sale (POS plan module; CASHIER role; SALES and ADMIN manage; FINANCE reads): `PosAccess` (role sets, the registers a CASHIER is assigned to, the warehouse scope, open-session and register checks), `PosSetupService` (registers with gap-free receipt and session counters, cashier assignment, payment methods, the effective-dated price book with per-register entries, tax codes, open prices and charges, quick keys), `PosPricing` (the server's pricing of a cart: price book on the business date, unit conversion, decimal quantities, line and sale discounts against the register limit, tax inclusive or exclusive through `tax.TaxService`, the overrides a cart needs), `PosOverrideService` + `PinAttempts` (hashed manager PINs of at least 6 digits, attempt lockout, single-use approvals bound to the register, action, subject and amount, second-person rule; V99: wrong PINs counted in `pos_pin_attempts` after the refused request rolls back, 5 per approver and requester and 20 per approver, with `POS_PIN_FAILED` and `POS_PIN_LOCKED` security events; ineligible approvers refused like a wrong PIN; approvals consumed only in the session they were granted in; ADMIN unlock), `PosSessionService` (open with a float, cash in/out and no-sale (V99: a NO_SALE approval unless the register turns it off), blind close, review above the threshold, X and Z reports), `PosSaleService` (quote, idempotent completion in one transaction, park/resume/cancel, line, quantity and cart voids (V99: a VOID_LINE approval once the running total of the line or cart in the session reaches the register's void approval amount; a cancelled parked sale is a cart void), reprints), `PosReturnService` (returns with or without a receipt, exchanges, post-voids, refunds to the original tender, cash, the account or store credit; V99: cash against a receipt capped at the cash it kept unless a REFUND_TENDER_CHANGE approval covers the rest), `PosLedger` (the one balanced entry per document, FEFO/FIFO issue from RELEASED lots off recall hold, restock to the original lots or quarantine), `PosQuery` (till, catalog, scan, customers, keyset-paged sessions, receipts, returns and prices, the sales report and CSV exports), `PosStateSections` (`pos`, 9400), `PosController`, `PosDemoSeed` (`ORDER + 840`); V115: `PosPickupService` (bookings, holds, partial collection, cancel and expiry), `PosCakeProduction` (production schedule, calendar, status and payment projections), `PosPickupExpiryJob`, `CakeDemoSeed` (`ORDER + 1060`). V116: `CodDeliveryService` (couriers, plan, dispatch, outcomes, the delivered-order sale through `PosSaleService#sellDelivery`, collections and reversals, returns to stock and quarantine), `CodRemittanceService` (till remittances with fee, variance, reason and `COD_REMITTANCE` approval), `CodPickupIntegration` (what remains of a booking, its holds and the courier's lots), `CodDeliveryQuery` (detail, outstanding, couriers, collections, remittances), `CodDemoSeed` (`ORDER + 1070`). V118 bank-transfer verification: `PosTransferService` (FINANCE: settings per BANK method, verify against one imported bank credit through `banking.MatchingService`, reject, expire; never the cashier who took it), `PosTransferQuery` (till methods with the suggested reference, the transfer list and detail, settings, candidate credits), `PosTransferStateSections` (`pos_transfers`, 11500), `PosTransferController` (`/api/pos/bank-transfer*`, `/api/banking/pos-transfer*`), `PosTransferDemoSeed` (`ORDER + 1090`). Calls `receivables.PosReceivables` (posted invoices and advances of on-account and store-credit sales) and `sales.CreditControl#requireTillCredit` inside its transactions |
| `bakery` | V125 bake plan and recipe margins (ADMIN, PLANNER and SALES plan and bake; FINANCE reads margins and records prices; INVENTORY plan module): `BakePlanner` (a day's suggestions: same-weekday POS sales and imported history at the bake warehouse, cake pickups due, sellable stock on hand that day respecting lot expiry and, for lots without one, the recipe's shelf life counted from the day the lot came in (1 day: that day only); recipe explosion into ingredient needs), `BakePlanService` (confirm/revise/cancel, record bake, production orders, purchase draft), `RecipeBook` (own recipes or approved BOMs, multi-level explosion, where-used, cycle check), `IngredientCosts` (latest purchase, FIFO average of stock or approved standard), `MarginEngine` (cost per unit, price net of tax, margin, what-if, rounding to Rs. 5/10), `MarginWatch` (snapshots, alerts raised/updated/resolved, deduped), `MarginWatchConsumer` (EP-4a outbox consumer `BAKERY_MARGIN_WATCH` on receipts, matched invoices, adjustments, imports, approved standards, item and price-book edits), `BakeryService`, `BakeryQuery`, `BakeryStateSections`, `BakeryDemoSeed`. Forecast maths: `forecasting.DailyDemandForecaster` (pure). |
| `payments` | V127 Sri Lankan payments (Phase B4, MB-20c and MB-27d; sandbox and test only; `docs/security/PAYMENTS.md`): `PaymentIntents` (PayHere deposit links for cake orders and bookings, the whole total of a planned COD order, invoice links; renew and cancel; `apply` of a verified provider notification, idempotent on the provider event key and tolerant of out-of-order delivery; refunds recorded after the PayHere portal; payouts), `PaymentProvider` + `PayHere` (checkout hash and `md5sig` notification check; credentials from `PAYHERE_MERCHANT_ID`, `PAYHERE_MERCHANT_SECRET`, `PAYHERE_MODE` only; the demo's simulated sandbox), `PaymentLinks` (256-bit HMAC tokens, only their SHA-256 stored), `PaymentNotifications` (the notify URL: signature first, then `workspace_of_payment_order`), `PublicPayments` (the `/pay` page through `workspace_of_payment_link`, 30 requests a minute per address, the demo's simulate), `PaymentSettings` (Administration → Payments, register tender lists), `PaymentsQuery` (log, detail with events, payouts, the till's LankaQR payload), `LankaQr` (EMVCo merchant-presented payload and CRC-16/CCITT-FALSE), `CardSettlements` (end-of-day terminal batch per register against the till), `CardTerminalGateway` + `NoCardTerminal` (ECR hook, not built), `PaymentsController`, `PaymentsDemo`. Also `receivables.OnlineReceipts` (the receipt of a succeeded payment into `ONLINE_PAYMENT_CLEARING`), `accounting.PaymentReconciliation` (MB-27f `POS_CARD_SETTLEMENT`, `ONLINE_PAYMENTS_UNSETTLED`) and `pos.CakeRBakersPaymentsDemoSeed` (`ORDER + 1270`) |
| `waste` | V128 waste and expiry control for bakeries and food shops (SALES and ADMIN record leftovers; ADMIN sets markdown rules, settings and imports a waste book; PLANNER and FINANCE read; INVENTORY module, page `/waste`): `WasteService` (the day's leftovers: WASTE at lot cost through `Store.ledger` reason `WASTE` and a journal Dr `WASTE_EXPENSE` / Cr the inventory account, MARKDOWN or KEEP carry-overs that move the lot's expiry within its shelf life, once per lot; imported waste books; markdown rules; settings; the expiry scan), `WasteQuery` (leftovers, records, rules, markdown hints, expiring stock, settings, the report and its CSV), `Markdowns` (EVENING and DAY_OLD rules priced into a walk-in till line's discount by `pos.PosPricing`, recorded in `pos_markdown_lines`, included in the V123 offline pack; an imported offline sale gets them as an allowance), `ExpiryWatch` (background job `WASTE_EXPIRY_SCAN` at 07:00: `stock_expiry_alerts` raised once per lot and date, cleared, one `STOCK_EXPIRING` audit per scan that raised any), `WasteSettings`, `WasteStateSections`, `WasteController` (`/api/waste/**`), `WasteDemoSeed`. The owner's message: `notifications.NotificationStockExpiryConsumer` (outbox consumer `NOTIFICATIONS_STOCK_EXPIRY`). The bake plan reads the waste: heavy-waste days are not lifted as sell-outs, results show waste per line. |
| `branches` | V132 branches, departments and cost centres (MB-28b) and site-correct stock (MB-28c); INVENTORY module, page `/branches`: `BranchDirectory` (each site's one branch, `branch_of_warehouse`, the branch's stock warehouse, the brief the offline pack and shop server carry), `BranchService` (ADMIN opens and edits branches: code, kind SHOP/CENTRAL/SITE, address, opening hours, receipt prefix, supplier; a new branch gets its own site and stock warehouse; SALES sets a branch's own till price in `pos_price_entries.branch_id`; FINANCE keeps departments and cost centres that manual journals may carry), `BranchOrderService` (a shop's daily order to its central bakery: draft, submitted, dispatched, received; one open order per branch and day), `BranchTransferService` (dispatch moves released, unexpired, recall-free lots FEFO out of the sender into the receiver's in-transit warehouse at the same cost and dates; receive moves the good quantity into the receiver's stock and writes short and damaged quantities off at lot cost with their reason: Dr `TRANSFER_LOSS` (with the receiving branch) / Cr the inventory account; between companies refused), `BranchBakeDemand` (submitted branch orders count on the central bake plan, `bakery.BakeDemand`), `BranchQuery` (branches, orders, demand, transfers with the dispatch note's data, stock by branch, performance: till and wholesale sales, cost and margin for cost roles, waste, transfer losses), `BranchStateSections`, `BranchController` (`/api/branches/**`), `BranchDemoSeed`. Simple mode: with one branch the pages hide branch pickers; the till, prices and receipts are unchanged. |
| `wholesale` | V132 wholesale (C12; POS module, page `/wholesale`): `WholesaleService` (price lists with quantity breaks, SALES and FINANCE; wholesale customers on a partner with their price list and supplying branch; standing orders by weekday, SALES; orders priced from the list's highest break at or under the quantity, else the till price, as a `sales_orders` order; `sales.CreditControl.position` holds an order that would go over the customer's limit (`HELD`) until FINANCE overrides it with a reason, an ADMIN override confirms at once; WAREHOUSE delivers the whole order FEFO from the branch's stock warehouse under one delivery note `DN-…`; FINANCE invoices it through `receivables.InvoiceService`, due after the partner's payment days), `StandingOrderJob` (background job `WHOLESALE_STANDING_ORDERS` at 14:00 each day, per company, making the next day's orders once), `WholesaleBakeDemand` (wholesale and not yet made standing orders count on the bake plan), `WholesaleQuery` (overview, price lists, customers with their credit position, standing orders, orders, the delivery note's data, the statement through `receivables.StatementQuery`), `WholesaleStateSections`, `WholesaleController` (`/api/wholesale/**`). |
| `snapshots` | V100 document snapshots (MB-27b): `DocumentSnapshots` (static helpers; no controller). `capture` calls the SQL function `capture_document_snapshot` inside the posting transaction of `receivables.InvoiceService`, `PosReceivables`, `ReceiptService`, `CreditNoteService`, `payables.PayableInvoiceService`, `PayablesPostings`, `pos.PosSaleService` and `PosReturnService` (insert once per document, a replay or a second post finds the same row); `find` reads a snapshot with `party_changed`; `printed` drops the party's contact and tax details for POS responses; `overlay`/`overlayLines`/`overlayCodes` replace the live names on the detail reads of `ReceivablesQuery`, `PayablesQuery` and `PosQuery` for posted documents; `tax.IrdFiling` Schedules 01, 02 and 04 read the party's name and TIN from it. Other posting paths (procurement purchase-order invoices, demo seeds) are captured at commit by deferred constraint triggers |

A domain package contains, by convention:

```text
<domain>/
  <Domain>Commands.java        public final holder of public request records (JSON + Bean Validation)
  <Domain>Service.java         public @Service; one public @Transactional method per command
  <Domain>Controller.java      package-private @RestController, @RequestMapping("/api")
  <Domain>StateSections.java   optional package-private @Component implements reporting.StateContributor
  <Domain>DemoSeed.java        optional idempotent demo data, ordered after demo.DemoSeed
```

Dependency direction: domain packages → `platform` and `reporting` (contract only); `reporting` → `platform`;
`demo` → domain services. Domains never call each other's services; cross-domain effects are SQL on the shared,
tenant-scoped schema inside the same transaction (for example, `quality` completes a manufacturing order).
`maintenance` writes `machines.status` (only the transitions into and out of `MAINTENANCE` and planner corrections; `manufacturing` writes the production-driven IDLE ↔ RUNNING changes and, since V16, records them in `machine_status_changes` too) and reads `manufacturing_orders` and `mo_operations` (refuses to start maintenance while an order without a routing, or an operation of a routed order, is in progress on the machine) through SQL in its own transactions. Deliberate exceptions: `admin` imports call the public `catalog.ItemService` / `catalog.CatalogService#partner`
commands (joining the import's transaction); `quality.NcrService` posts a RETURN_TO_SUPPLIER disposition through
`procurement.SupplierReturnService#returnToSupplier` (V12, same transaction, warehouse actor); `traceability.RecallService#contain`
holds affected stock by calling the public `quality.NcrService#raise` (V14, `source RECALL`, joining the recall's
transaction with a nested idempotency key per recall and lot; the NCR quarantines the lot — `traceability` never writes
`lots.status`) and reads NCR statuses for its close rule through SQL; and domains that require approvals ask `admin.ApprovalPolicyService`
(non-transactional reads inside the caller's transaction: `inventory` for stock adjustments, `manufacturing` for orders, `procurement` for purchase orders).
V10 adds read-only calls from `manufacturing` to `routing.SkillRules` (operation skill check) and `routing.CalendarService`
(today's available minutes on the shop floor); V13 scheduling, V15 OEE and (V16) `maintenance.MaintenanceMetrics` (MTBF working time) call `CalendarService` the same way. `scheduling` reads `mo_operations`, `mo_operation_time_logs`, `routing_operation_alternates`, `manufacturing_orders`, `maintenance_work_orders` windows, the `machine_downtime` view and (V16, for the stale-schedule hint) `audit_events` through SQL and writes only its own tables. `performance` (V15) reads the V10–V12 execution tables and the `machine_downtime` view through SQL only and writes nothing but `oee_day_snapshots` (its demo seed reports downtime through `maintenance.DowntimeService`). The routing
snapshot itself is SQL on the routing tables inside `ManufacturingService`'s transaction. `tax` (V25) reads `sales_order_lines`/`purchase_order_lines` through SQL for its read-only order estimates and writes `partners`/`items` only in their V25 tax columns; the receivables and payables features (V26/V27) call the public `tax.TaxService` inside their posting transactions. `receivables` (V26) reads `deliveries`, `customer_returns`, `sales_orders`/`sales_order_lines`, `partners`, `tax_lines` and `gl_accounts` through SQL and writes only its own tables (plus journal entries through `Store` and tax lines through `TaxService#record`); the sales credit-limit warning, the sales order drawer (each delivery's invoice) and the partner directory (`open_balance`) read the receivables tables through SQL and the V26 database function `customer_open_balance(tenant, customer)`. V27: `procurement.SupplierInvoiceService` and `SupplierReturnService` call the public `payables.PayablesPostings` (tax plan, tax register and payables postings, the RETURN debit note) and `catalog.UnitService#toBaseExact` inside their own transactions; `payables` reads receipts, purchase orders and partners through SQL and asks `admin.ApprovalPolicyService` for the `SUPPLIER_PAYMENT` policy. V48: `payables` asks it for the `SUPPLIER_WRITE_OFF` policy too, and `accounting.PeriodCloseQuery` reads the V48 `REFUND`/`WRITE_OFF` allocations through SQL for its AP reconciliation and open-advance checks.
V83 `industry` is an orchestrator like the imports: `IndustryPackageService#apply` calls the public create commands of
`catalog` (`UnitService`, `CategoryService`, `ItemService`, `CatalogService` machines and draft BOMs), `quality`
(`InspectionPlanService` defect codes and plans), `routing` (`RoutingService` draft routings), `maintenance`
(`PlanService`), `accounting` (`ChartService` accounts) and `admin` (`ApprovalPolicyService`) inside its own
transaction, each with a nested idempotency key derived from the apply key and the entry; it never writes those tables
itself (only its own `industry_package_*` history) and never approves a BOM or routing.

**Provisioning hook (V83).** First-run provisioning can apply a starter package with
`IndustryPackageService#applyForProvisioning(String tenantId, String adminUserId, String packageCode, String version,
List<String> sections, String key)`: `adminUserId` must be an active ADMIN of the tenant (else 403), `version` null
means the latest, `sections` null or empty means all, `key` is the idempotency key (`[a-zA-Z0-9_-]{8,120}`).
Conflicts are excluded automatically and work-center types use the suggested mapping; the history records source
PROVISIONING. It joins the caller's transaction and refuses read-only workspaces like the HTTP apply. The `operator`
and `setup` packages do not call it yet: wire it in after the workspace and its first administrator exist.

Make a class or method `public` only when another package (or a test in another package) needs it.

Company scope (MB-28a, V121): a table that belongs to one company has `company_id` (V121 lists the 86 tables; see
MODEL.md). Every SQL read of such a table adds `AND in_company(<alias>.company_id)` next to its tenant predicate, in the
same string literal (`CompanyScopeScanTest` fails otherwise; the deliberate workspace-wide reads, such as the shared
plant and the fiscal start-month lock, are listed there with their reason). Inserts need nothing: the `company_fill`
trigger takes the parent document's company or the session company, which `Store.lock` (every command) sets from the
actor: its session company, or the primary company for an actor without one (demo seeds, system jobs, direct service
calls in tests). A background job that acts for a user carries the company in its payload and calls `Store.lock` with
an actor of that company (`ImportJobService`). A new company-owned table adds `company_id`, the foreign key to
`companies` and the `a0_company_fill` / `a0_company_fixed` triggers like V121. A new `GET` endpoint is read from a
second company by `CompanyLeakSweepTest` without changes: it must not show another company's ids or numbers. Use
`Store.company(a)` for the actor's company in Java (per-company keys, `ON CONFLICT` targets).

Read access (EP-1a, built on branch): every new `GET` under `/api` needs a rule in `platform.ReadAccess.RULES` and
every new `/api/state` key a rule in `ReadAccess.STATE`, both taken from the web pages that make the read
(`ReadAccessInterceptor` refuses a `GET` without a rule with 403 for every role, `StateQuery` leaves out a section
without one, and the generated `ReadAccessDenyByDefaultTest` fails for either). A `StateSection.visibleToRoles` list
still narrows a section further. A new cost, value or price field either reuses a name already in
`platform.FieldAccess.FIELDS` or is added there; `FieldAccessAdvice` removes those keys from every JSON response
(Maps and lists; a record body is not walked) for roles outside the field's group, and a query that builds the
figure itself (as `MaintenanceQuery#history` does) checks `FieldAccess.sees`.

Permission catalogue (MB-7a): every route belongs to one permission in `docs/api/permissions.json`. After adding or
changing a route, a role check, a `ReadAccess` rule, a page or a module, regenerate it with
`node scripts/maven.mjs -f services/erp-api/pom.xml test -Dtest=PermissionCatalogueTest -Dpermissions.write=true` and
review the diff. A new write must reach an `Actor.allow` (or approval-policy) check, or be listed with its reason in
`PermissionCatalogue.UNGUARDED_BY_DESIGN` (test sources); `/api/operator/**` routes become `platform.*` permissions.
`PermissionCatalogueCrossCheckTest` holds the catalogue against `RoleAccessMatrixTest` and `modules.json`.

Route ownership:

| Controller | Routes under `/api` |
|---|---|
| `platform.AuthController` | `GET /health`, `GET /auth/config`, `GET /auth/csrf`, `GET /auth/me`, `POST /auth/password`, `POST /auth/demo` (`/auth/login`, `/auth/logout` are Spring Security filters) |
| `platform.MfaController` | V17: `POST /auth/mfa/setup`, `/auth/mfa/enable`, `/auth/mfa/verify`, `/auth/mfa/recovery-codes`, `/auth/mfa/disable` |
| `platform.CompanySwitch.Controller` | V121 (MB-28a): `POST /auth/company` (switch the session's company) |
| `companies.CompanyController` | V121 (MB-28a, ADMIN): `GET /admin/companies`, `/admin/companies/{id}`; `POST /admin/companies`, `/admin/companies/{id}`, `/admin/companies/{id}/members`, `/admin/companies/{id}/members/{userId}/remove` |
| `admin.ApprovalPolicyController` | `GET /approval-policies` (V9, every role) |
| `admin.AdminController` | `GET /admin/users`, `/admin/approval-policies`, `/admin/imports`, `/admin/imports/{kind}/template`, `/admin/audit`, `/admin/audit/facets`, `/admin/audit/export`, `/admin/periods`; `POST /admin/users/{id}`, `/admin/users/{id}/deactivate`, `/reactivate`, `/reset-password`, `/reset-mfa` (V17), `/admin/approval-policies/{documentType}` (V24: also `MANUAL_JOURNAL`), `/admin/imports/{kind}/validate`, `/admin/imports/{kind}/commit`, `/admin/periods/close`, `/admin/periods/reopen` (periods: ADMIN and, since V24, FINANCE) |
| `accounting.AccountingController` | V24 (FINANCE/ADMIN): `GET /accounting/accounts`, `/accounting/accounts/{id}/ledger`, `/accounting/trial-balance`, `/accounting/journals`, `/accounting/journals/{id}`, `/accounting/entries/{id}`, `/accounting/policy`; `POST /accounting/accounts`, `/accounting/accounts/{id}`, `/accounting/accounts/{id}/deactivate`, `/reactivate`, `/accounting/journals`, `/accounting/journals/{id}`, `/accounting/journals/{id}/submit`, `/approve`, `/return`, `/cancel`, `/accounting/entries/{id}/reverse` |
| `accounting.YearEndController` | V79 (FINANCE/ADMIN; reopen ADMIN): `GET /accounting/year-end/years`, `/years/{year}`, `/years/{year}/preview`, `/years/{year}/statements`, `/years/{year}/statements/export`, `/cash-flow-categories`; `POST /accounting/year-end/settings`, `/years/{year}/prepare`, `/approve`, `/cancel`, `/reopen`, `/accounts/{id}/cash-flow` |
| `catalog.CatalogController` | `POST /users`, `/organization`, `/partners`, `/machines`, `/items`, `/boms`, `/boms/{id}/approve` |
| `catalog.PartnerController` | `GET /partners`, `GET /partners/{id}`, `POST /partners/{id}`; EP-1c `POST /partners/{id}/credit-limit` (FINANCE/ADMIN) |
| `sales.CreditController` | EP-1c: `GET /sales/credit-policy`, `/sales/credit/customers/{id}` (FINANCE/SALES/PLANNER/WAREHOUSE/ADMIN); `POST /sales/credit-policy` (ADMIN), `/sales/orders/{id}/credit-override` (FINANCE/ADMIN) |
| `catalog.ItemMasterController` | `GET /items`, `/items/{id}`, `/items/{id}/movements`, `/items/{id}/units`, `/items/{id}/convert`, `/items/by-barcode`, `/units`, `/item-categories`, `/item-templates`, `/item-templates/{id}`; `POST /items/{id}`, `/items/{id}/deactivate`, `/items/{id}/activate`, `/items/{id}/conversions`, `/items/{id}/conversions/{unit}/remove`, `/items/{id}/barcodes`, `/items/{id}/barcodes/{barcodeId}/remove`, `/items/{id}/scale-label`, `/items/{id}/scale-label/remove`, `/units`, `/units/{code}`, `/item-categories`, `/item-categories/{id}`, `/item-templates`, `/item-templates/{id}`, `/item-templates/{id}/variants` |
| `procurement.ProcurementController` | `GET /purchases/orders`, `/purchases/orders/{id}`, `/purchases/receipts`, `/purchases/invoices`, `/purchases/returns`, `/purchases/sources`; `POST /purchases/orders`, `/purchases/orders/{id}`, `/purchases/orders/{id}/submit`, `/approve`, `/cancel`, `/close`, `/receipts`, `/invoices`, `/purchases/receipts/{id}/returns`, `/purchases/recommendations`; original contract `POST /purchases`, `/purchases/{id}/approve`, `/purchases/{id}/receive`, `/receipts/{id}/invoice` |
| `quality.QualityController` | `GET /quality/inspections` (V9); `POST /quality/{id}/inspect` (V12: optional `measurements`) |
| `quality.InspectionPlanController` | `GET /quality/plans`, `/quality/plans/{id}`, `/quality/inspections/{id}/plan`, `/quality/inspections/{id}/measurements`, `/quality/defect-codes`; `POST /quality/plans`, `/quality/plans/{id}`, `/quality/defect-codes`, `/quality/defect-codes/{code}` (V12) |
| `quality.NcrController` | `GET /quality/ncrs`, `/quality/ncrs/{id}`, `/quality/rework`, `/quality/rework/{id}`, `/quality/summary`, `/quality/lots/{id}`, `/quality/people`; `POST /quality/ncrs`, `/quality/ncrs/{id}`, `/quality/ncrs/{id}/dispositions`, `/close`, `/cancel`, `/quality/dispositions/{id}/decision`, `/quality/dispositions/{id}/return`, `/quality/rework/{id}/complete` (V12) |
| `quality.CapaController` | `GET /quality/capas`, `/quality/capas/{id}`, `/quality/capa-actions`; `POST /quality/capas`, `/quality/capas/{id}`, `/quality/capas/{id}/actions`, `/start`, `/submit`, `/verify`, `/cancel`, `/quality/capa-actions/{id}/complete`, `/cancel` (V12) |
| `sales.SalesController` | `GET /sales/orders`, `GET /sales/orders/{id}`; `POST /sales/orders`, `/sales/orders/{id}`, `/sales/orders/{id}/confirm`, `/cancel`, `/close`, `/sales/orders/{id}/lines/{lineId}/dispatch`, `/sales/deliveries/{id}/returns`; original contract `POST /sales`, `/sales/{id}/dispatch` |
| `catalog.BomController` | `GET /boms/{id}/explosion`, `/boms/explosion`, `/boms/where-used`, `/boms/compare`, `/boms/{id}/cost`; `POST /boms/{id}/copy`, `/boms/{id}` (edit draft) |
| `manufacturing.ManufacturingController` | `GET /manufacturing/orders` (V9; V10 adds `routing=none|routed`); `POST /manufacturing`, `/manufacturing/{id}/actions/{action}`, `/manufacturing/{id}/complete` |
| `manufacturing.OperationController` | V10: `GET /manufacturing/{id}/operations`, `/operations/work-centers`, `/operations/queue`, `/operations/time-logs`, `/operations/{id}`; `POST /operations/{id}/start`, `/pause`, `/resume`, `/setup-done`, `/report`, `/finish` |
| `routing.RoutingController` | V10: `GET /routings`, `/routings/compare`, `/routings/{id}`; `POST /routings`, `/routings/{id}`, `/routings/{id}/approve`, `/copy`, `/make-current` |
| `routing.CalendarController` | V10: `GET /calendars`, `/calendars/available-minutes`, `/calendars/{id}`; `POST /calendars`, `/calendars/{id}`, `/calendars/patterns`, `/calendars/patterns/{id}`, `/calendars/assignments`, `/calendars/{id}/exceptions`, `/calendars/{id}/exceptions/{exceptionId}/remove` |
| `routing.SkillController` | V10: `GET /skills`, `/skills/users` (ADMIN/PLANNER), `/skills/mine`; `POST /skills`, `/skills/{id}`, `/skills/assignments`, `/skills/assignments/remove` |
| `manufacturing.OrderTreeController` | `GET /manufacturing/{id}/tree`; `POST /manufacturing/{id}/children` |
| `reporting.ReportingController` | `GET /state`, `GET /manufacturing/{id}` |
| `reporting.PlanningController` | `GET /planning/mrp` |
| `reporting.ReportsController` | `GET /reports/costs`, `/reports/journal` (V9, ADMIN/PLANNER; V24: FINANCE too, and the journal gains `postedFrom`/`postedTo` posting-date and `source` filters) |
| `scheduling.ScheduleController` | V13: `GET /schedule`, `/schedule/runs`, `/schedule/runs/{id}`, `/schedule/runs/{id}/gantt`, `/late`, `/capacity`, `/compare`, `/schedule/next`, `/schedule/orders/{id}`, `/schedule/pins`; `POST /schedule/runs`, `/schedule/runs/{id}/publish`, `/discard`, `/schedule/pins`, `/schedule/pins/{id}/remove`, `/schedule/estimates`, `/schedule/estimates/{orderId}/remove` |
| `traceability.TraceController` | V14: `GET /traceability/search`, `/traceability/trace` |
| `traceability.RecallController` | V14: `GET /recalls`, `/recalls/{id}`, `/recalls/{id}/notifications/export`; `POST /recalls`, `/recalls/{id}/refresh`, `/contain`, `/customers/{customerId}/notify`, `/close`, `/cancel`; V70: `POST /recalls/{id}/lots/{lotId}/release` (`RecallHolds` is the shared hold check used by quality, manufacturing, inventory and sales) |
| `performance.PerformanceController` | V15: `GET /performance/oee`, `/performance/losses`, `/performance/days/{machineId}/{date}` (every role); `POST /performance/close` (PLANNER) |
| `maintenance.MaintenanceController` | V11: `GET /maintenance/work-orders`, `/maintenance/work-orders/{id}`, `/maintenance/plans`, `/maintenance/plans/{id}`, `/maintenance/downtime`, `/maintenance/machines`, `/maintenance/machines/{id}`, `/maintenance/machines/{id}/history`, `/maintenance/metrics`, `/maintenance/spare-parts`, `/maintenance/technicians`, `/maintenance/settings`; `POST /maintenance/work-orders`, `/maintenance/work-orders/{id}/approve`, `/schedule`, `/start`, `/progress`, `/labour`, `/parts`, `/parts/{movementId}/return`, `/complete`, `/cancel`, `/maintenance/plans`, `/maintenance/plans/{id}`, `/maintenance/plans/generate`, `/maintenance/downtime`, `/maintenance/downtime/{id}/close`, `/maintenance/downtime/{id}/correct`, `/maintenance/machines/{id}/status`, `/maintenance/machines/{id}/meter`, `/maintenance/settings` |
| `tax.TaxController` | V25: `GET /tax/codes`, `/tax/settings`, `/tax/partners/{id}`, `/tax/items/{id}`, `/tax/estimates/sales-orders/{id}`, `/tax/estimates/purchase-orders/{id}` (every role), `/tax/register`, `/tax/register/export`, `/tax/return`, `/tax/return/export` (ADMIN and FINANCE from V29); `POST /tax/calculate` (read-only preview, every role), `/tax/codes`, `/tax/codes/{id}`, `/tax/codes/{id}/components`, `/tax/components/{id}`, `/tax/components/{id}/rates`, `/tax/rates/{id}/remove`, `/tax/settings`, `/tax/templates/{regime}/apply`, `/tax/partners/{id}`, `/tax/items/{id}` (ADMIN and FINANCE from V29) |
| `receivables.ReceivablesController` | V26 (reads FINANCE/SALES/ADMIN): `GET /receivables/invoices`, `/receivables/invoices/{id}`, `/receivables/uninvoiced`, `/receivables/credit-notes`, `/receivables/credit-notes/{id}`, `/receivables/receipts`, `/receivables/receipts/{id}`, `/receivables/customers` (ageing), `/receivables/customers/{id}/open-items`, `/receivables/customers/{id}/statement`, `/receivables/customers/{id}/statement/export`; `POST /receivables/invoices/preview` (read-only), `/receivables/invoices`, `/receivables/invoices/{id}`, `/receivables/invoices/{id}/cancel` (FINANCE/SALES/ADMIN), `/receivables/invoices/{id}/post`, `/receivables/credit-notes`, `/receivables/receipts`, `/receivables/receipts/{id}/allocate`, `/receivables/receipts/{id}/reverse` (FINANCE/ADMIN) |
| `payables.PayablesController` | V27: `GET /payables/invoices`, `/invoices/{id}`, `/open-invoices`, `/debit-notes`, `/payments`, `/payments/{id}`, `/payment-runs`, `/payment-runs/proposal`, `/payment-runs/{id}`, `/payment-runs/{id}/export`, `/ageing`, `/suppliers/{id}/open-items`, `/suppliers/{id}/statement`, `/suppliers/{id}/statement/export`, `/policy`, `/accounts`, `/invoiceable-orders` (FINANCE, ADMIN, PLANNER, WAREHOUSE); `POST /payables/invoices`, `/invoices/{id}/debit-notes`, `/debit-notes/{id}/apply`, `/payments`, `/payments/{id}`, `/payments/{id}/submit`, `/approve`, `/return`, `/cancel`, `/reverse`, `/apply`, `/payment-runs` (FINANCE, ADMIN). `POST /purchases/orders/{id}/invoices` (procurement) gains `unit`, `taxCodeId` and `dueDate` and is open to FINANCE |
| `receivables.SettlementController` | V46: `/receivables/refunds` and `/receivables/write-offs` lists, details, exports and posting or reversal commands, the policy and small-balance preview. ADMIN and FINANCE. |
| `dunning.DunningController` | V47 (reads FINANCE/SALES/ADMIN; preview and commands FINANCE/ADMIN): `GET /dunning/levels`, `/dunning/preview`, `/dunning/runs`, `/dunning/runs/{id}`, `/dunning/runs/{id}/letters`, `/dunning/runs/{id}/export`, `/dunning/letters/{id}`, `/dunning/customers/{id}`, `/dunning/customers/{id}/hold`, `/dunning/blocks`, `/dunning/disputes`, `/dunning/holds`; `POST /dunning/levels`, `/dunning/runs`, `/dunning/blocks`, `/dunning/blocks/{id}/end`, `/dunning/disputes`, `/dunning/disputes/{id}/resolve`, `/dunning/holds/{id}/lift` |
| `payables.PayablesSettlementController` | V48: `GET /payables/refunds`, `/refunds/export`, `/refunds/{id}`, `/write-offs`, `/write-offs/export`, `/write-offs/policy`, `/write-offs/remainders`, `/write-offs/{id}` (FINANCE, ADMIN, PLANNER, WAREHOUSE); `POST /payables/refunds`, `/refunds/{id}/reverse`, `/write-offs`, `/write-offs/bulk`, `/write-offs/{id}` (edit a draft), `/write-offs/{id}/submit`, `/approve`, `/return`, `/cancel`, `/reverse` (FINANCE, ADMIN) |
| `banking.BankingController` | V80 (FINANCE, ADMIN): `GET /banking/accounts`, `/eligible-accounts`, `/accounts/{id}`, `/accounts/{id}/imports`, `/imports/{id}`, `/accounts/{id}/statement-lines`, `/accounts/{id}/candidates`, `/accounts/{id}/suggestions`, `/accounts/{id}/reconciliations`, `/reconciliations/{id}`, `/reconciliations/{id}/export`; `POST /banking/accounts`, `/accounts/{id}`, `/accounts/{id}/imports/preview` (read-only), `/accounts/{id}/imports`, `/imports/{id}/delete`, `/accounts/{id}/matches`, `/matches/{id}/unmatch`, `/statement-lines/{id}/journal`, `/accounts/{id}/reconciliations`, `/reconciliations/{id}`, `/reconciliations/{id}/finalise`, `/approve`, `/return`, `/delete`, `/reopen` (ADMIN) |
| `costing.CostingController` | V81 (reads ADMIN/FINANCE/PLANNER/VIEWER; commands ADMIN/FINANCE/PLANNER): `GET /costing/standards`, `/costing/standards/{id}`, `/costing/items`, `/costing/proposal`, `/costing/work-centers`, `/costing/variances/orders`, `/costing/variances/orders/export`, `/costing/variances/orders/{id}`, `/costing/variances/rollup`; `POST /costing/standards`, `/costing/standards/{id}` (edit a draft), `/costing/standards/{id}/approve`, `/costing/standards/{id}/cancel`, `/costing/work-centers/{machineId}` |
| `backup.BackupController` | V35 (ADMIN): `GET /admin/backups` (read-only backup status; there is no restore endpoint) |
| `industry.IndustryPackageController` | V83 (ADMIN): `GET /admin/industry-packages`, `/admin/industry-packages/applications`, `/admin/industry-packages/applications/{id}`, `/admin/industry-packages/{code}/versions/{version}`, `/admin/industry-packages/{code}/versions/{version}/preview`; `POST /admin/industry-packages/{code}/versions/{version}/apply` |
| `pos.PosController` | V84 (till: CASHIER/SALES; managers: SALES; reads: SALES/FINANCE, a CASHIER their own; ADMIN always): `GET /pos/till`, `/pos/catalog`, `/pos/scan`, `/pos/customers`, `/pos/approvers`, `/pos/lookup`, `/pos/sessions`, `/pos/sessions/{id}` (X or Z report), `/pos/sessions/{id}/activity`, `/pos/sales`, `/pos/sales/{id}`, `/pos/returns`, `/pos/returns/{id}`, `/pos/export/sales`, `/pos/registers`, `/pos/payment-methods`, `/pos/prices`, `/pos/quick-keys`, `/pos/reports/summary`, `/pos/export/report`; `POST /pos/registers/{id}/quote`, `/pos/sales`, `/pos/sales/{id}/void`, `/pos/sales/{id}/reprint`, `/pos/parked`, `/pos/parked/{id}/resume`, `/pos/parked/{id}/cancel`, `/pos/voids`, `/pos/overrides`, `/pos/pin`, `/pos/returns`, `/pos/returns/quote`, `/pos/sessions`, `/pos/sessions/{id}/cash`, `/pos/sessions/{id}/close`, `/pos/sessions/{id}/review`, `/pos/registers`, `/pos/registers/{id}`, `/pos/registers/{id}/cashiers`, `/pos/payment-methods`, `/pos/payment-methods/{id}`, `/pos/prices`, `/pos/prices/{id}/end`, `/pos/quick-keys`, `/pos/quick-keys/{id}/delete` |
| `pos.PosPickupController` | V89 pickup orders. `GET /pos/pickups`, `GET /pos/pickups/{id}`, `POST /pos/pickups`, `POST /pos/pickups/{id}/cancel`. Checkout accepts `pickupId` to collect the order and apply its advance. |
| `payments.PaymentsController` | V127: `GET /payments/settings` (FINANCE, ADMIN), `POST /payments/settings`, `/payments/registers/{registerId}/methods` (ADMIN); `POST /payments/deposit-links` (SALES, CASHIER, FINANCE), `/payments/invoice-links` (SALES, FINANCE), `/payments/intents/{id}/renew`, `/payments/intents/{id}/cancel` (link roles), `/payments/intents/{id}/refund`, `/payments/payouts` (FINANCE); `GET /payments/intents`, `/payments/intents/{id}` (SALES, FINANCE), `/payments/payouts` (FINANCE); `GET /pos/lankaqr` (SALES, CASHIER); `GET /pos/card-settlements`, `/pos/card-settlements/preview`, `POST /pos/card-settlements` (SALES, FINANCE); public, no session: `POST /public/payments/view`, `/public/payments/simulate`, `/public/payments/payhere/notify` (form post, CSRF-exempt). ADMIN may call every staff route |
| `licensing.LicenceController` | V36 (ADMIN): `GET /licence`; `POST /licence` (install/replace, 422 with a `LICENCE_…` code when rejected), `/licence/online-check` |

## How to add a feature module

The examples use a hypothetical inventory-adjustment feature (`InventoryCommands.Adjust`, a `stock_adjustments`
table); the existing services follow exactly the same shapes, so `procurement.SupplierReturnService` is a good real
reference.

### 0. Reserve your numbers first

Each feature owns one Flyway version and one `/api/state` order range, so parallel branches never collide:

| Migration | Feature (wave plan) | State order range |
|---|---|---|
| `V1`, `V2` | foundation (applied — never edit) | 100–320 |
| `V3` | sales: multi-line sales orders, customer/supplier (partner) editing, customer returns | 1300–1399 |
| `V4` | item master: editing, units/conversions, categories, barcodes, variants, `SEMI_FINISHED` | 1400–1499 |
| `V5` | inventory: adjustments, transfers, cycle counts, warehouses | 1500–1599 |
| `V6` | procurement: multi-line purchase orders, supplier returns | 1600–1699 |
| `V7` | multi-level BOM and MRP explosion | 1700–1799 |
| `V8` | administration: user management, approval policies, CSV imports, audit pagination | 1800–1899 |
| `V9` | integration: pagination rollout, approval and unit wiring | 1900–1999 |
| `V10` | Phase 2 routings: versioned routings and operations, shift calendars, skills, manufacturing-order operation tracking | 2000–2099 |
| `V11` | Phase 2 maintenance: preventive plans, maintenance work orders, spare parts, downtime events, machine status | 2100–2199 |
| `V12` | Phase 2 quality: inspection plans and measurements, nonconformance reports, dispositions, rework, CAPA | 2200–2299 |
| `V13` | Phase 2 finite-capacity scheduling (builds on V10–V12) | 2300–2399 |
| `V14` | Phase 2 genealogy explorer and recalls (builds on V10–V12) | 2400–2499 |
| `V15` | Phase 2 OEE and utilization (builds on V10–V12) | 2500–2599 |
| `V16` | Phase 2 integration | 2600–2699 |
| `V17` | Phase 3 security: TOTP MFA (required for administrators) with recovery codes, credential lifecycle — **delivered** (`V17__mfa_credentials.sql`; no `/api/state` keys, range unused) | 2700–2799 |
| `V24` | Phase 4 general ledger: chart of accounts (types, hierarchy, system accounts for every existing posting code), posting dates, manual journals with independent approval and reversal, trial balance and account ledger, FINANCE role — **delivered** (`V24__general_ledger.sql`; state key `accounting` at 3400) | 3400–3499 |
| `V25` | Phase 4 taxes: tax codes with effective-dated rates, country tax templates (Sri Lanka first), partner tax registration/exemption, line tax calculation and rounding, tax register — **delivered** (`V25__taxes.sql`; no `/api/state` keys, range unused) | 3500–3599 |
| `V26` | Phase 4 receivables: customer invoices from deliveries, credit notes, cash receipts with allocation, customer statements and ageing (builds on V24–V25) — **delivered** (`V26__receivables.sql`; state key `receivables` at 3600) | 3600–3699 |
| `V27` | Phase 4 payables: supplier invoices in purchase units with tax, supplier payments and payment runs, allocation, supplier statements and ageing (builds on V24–V25) — **delivered** (`V27__payables.sql`, package `payables`, demo seed `ORDER + 270`) | 3700–3799 |
| `V28` | Financial statements and period-close checklist (implemented) | 3800–3899 |
| `V29` | Finance integration: tax account constraints and posting dates | 3900–3999 |
| `V30` | Phase 5 tenant-scoped operations analytics (V30 index migration) | 4000–4099 |
| `V31` | Phase 5 demand forecasting and validation (read-only, no migration) | 4100–4199 |
| `V32` | Phase 5 internationalization foundation (frontend; no schema change) | 4200–4299 |
| `V33` | Phase 5 local telemetry adapter (JSON review and append-only observation history) | 4300–4399 |
| `V34` | Phase 5 integration and work-center telemetry history index | 4400–4499 |
| `V35` | Phase 3 local server: hardened PostgreSQL on Windows, encrypted backup/restore, upgrade and restore drills, backup status (renumbered from V18) — **delivered** without a migration (the scripts write a status file the API reads; package `backup`, `/api/state` key `backups` at 2800, no demo seed: the demo shows a labelled sample) | 2800–2899 |
| `V36` | Phase 3 licensing: signed per-site licence files, user limits, 14-day grace, read-only-but-exportable expiry, optional online validation (renumbered from V19) — **delivered** (`V36__licensing.sql`; `/api/state` key `licence` at 2900) | 2900–2999 |
| `V37` | Phase 3 company/site groundwork and site/warehouse access (`V37__site_warehouse_access.sql`, `site_access`, demo seed `ORDER + 370`) | 3000–3099 |
| `V41` | Wider Phase 4 statutory tax: versioned regimes, supplier withholding and review schedules | 5100–5199 |
| `V42` | Wider Phase 4 workspace provisioning and subscription entitlements | 5200–5299 |
| `V43` | Phase 3 LAN resilience: IndexedDB queue for quantity reports and count entries, using existing idempotency (V43; no migration, state section or seed) | 3100–3199 |
| `V44` | Phase 3 Windows installer: services, firewall, setup wizard, upgrade/rollback (unsigned; signing pluggable) (renumbered from V22, then V39) — **implemented** (no migration; clean Windows acceptance pending) | 3200–3299 |
| `V45` | Phase 3 integration: queue replay across MFA, subscription and warehouse-scope changes, Windows acceptance tooling. No migration, state section or demo seed. | 3300–3399 |
| `V46` | Phase 4 receivables settlement: customer advance refunds and invoice write-offs with approval — **delivered** (`V46__receivables_refunds_write_offs.sql`, state key `receivables_settlement` at 5600, demo seed `ORDER + 460`) | 5600–5699 |
| `V47` | Phase 4 dunning: reminder levels, dunning runs, letters and customer holds (seed `ORDER + 470`) — **delivered** (`V47__dunning.sql`, package `dunning`, state key `dunning` at 5700, demo seed `ORDER + 470`) | 5700–5799 |
| `V48` | Phase 4 payables settlement: supplier refunds received, supplier balance write-offs with approval (seed `ORDER + 480`) — **delivered** (`V48__payables_settlement.sql`, package `payables`; state key `payables_settlement` at 5800) | 5800–5899 |
| `V49` | Phase 4 year-end close: fiscal years, closing journal to retained earnings with independent approval, year lock and audited reopen, statutory-format annual statements with comparatives (prepared for review, not certified) — **renumbered to V79 on 11 December 2026** (Claude lead: built on the lead's PC but not pushed before V68+ reached `main`; demo seed `ORDER + 490`) | 5900–5999 |
| `V50` | Phase 4 bank reconciliation: bank statement CSV import with column mapping, matching to cash-book postings, bank charges and interest entries, reconciliation reports and locks — **renumbered to V80 on 11 December 2026** (Claude lead: built on the lead's PC but not pushed before V68+ reached `main`; demo seed `ORDER + 500`) | 6000–6099 |
| `V51` | Costing variance drivers: standard cost versions, per-order material price/usage, labour rate/efficiency, overhead and yield/scrap variances with period roll-ups (read model; posting unchanged) — **renumbered to V81 on 11 December 2026** (Claude lead: built on the lead's PC but not pushed before V68+ reached `main`; demo seed `ORDER + 510`) | 6100–6199 |
| `V52` | Workforce and HR basics: employee records linked to users and skills, attendance and timesheets from shop-floor time logs, leave, labour cost rates, payroll preparation export (no statutory payroll filing) — **renumbered to V82 on 11 December 2026** (Claude lead: built on the lead's PC but not pushed before V68+ reached `main`; demo seed `ORDER + 520`) | 6200–6299 |
| `V53` | Industry starter packages: versioned templates (items, BOMs, routings, quality plans, maintenance plans, chart-of-accounts additions) for plastics/packaging and food & beverage, previewed and applied to a workspace — **renumbered to V83 on 11 December 2026** (Claude lead: built on the lead's PC but not pushed before V68+ reached `main`; demo seed `ORDER + 530`) | 6300–6399 |
| `V54` | Subscription billing automation on the operator console: billing periods, seat and plan charges, invoices to workspaces, payment recording and dunning hooks (no payment gateway) — **paused 11 December 2026** (Claude lead: work in progress on the local branch `v54-subscription-billing`; reserves a new number above the highest row before it resumes; demo seed `ORDER + 540`) | 6400–6499 |
| `V59` | Accessibility review and fixes for keyboard navigation, screen-reader semantics and contrast — **delivered 6 December 2026** (Codex; no database, state or demo changes) | 6900–6999 |
| `V60` | Operational health checks and outage/recovery alerts — **delivered 6 December 2026** (Codex; no database, state or demo changes) | 7000–7099 |
| `V61` | Phase 4 customer invoice printing and PDF output — **delivered 6 December 2026** (Codex; no database, state or demo changes) | 7100–7199 |
| `V62` | Backup freshness and restore-drill monitoring — **delivered 6 December 2026** (Codex; no database, state or demo changes) | 7200–7299 |
| `V63` | Ask ERP read-only assistant, local help and OpenRouter free model pilot — **delivered 6 December 2026** (Codex; no database, state or demo changes) | 7300–7399 |
| `V64` | Ask ERP OpenRouter model switching and local credential loading — **delivered 6 December 2026** (Codex; no database, state or demo changes) | 7400–7499 |
| `V65` | Ask ERP chat workspace, contextual guidance and reviewed workflow actions — **delivered 6 December 2026** (Codex; no database, state or demo changes) | 7500–7599 |
| `V66` | Ask ERP reply layout and readable answer formatting — **delivered 7 December 2026** (Codex; no database, state or demo changes) | 7600–7699 |
| `V67` | Adaptive mobile and tablet ERP navigation, workspace layout and shared controls — **delivered 7 December 2026** (Codex; no database, state or demo changes) | 7700–7799 |
| `V68` | EP-1b enterprise hardening: audit trail actor id, entity and before/after values, request correlation ids, proxy-aware sign-in limits, per-account lockout and sign-in events (seed `ORDER + 680` unused; no `/api/state` key) — **delivered 11 December 2026** (Claude Code and Codex, EP-1; merged to main) | 7800–7899 |
| `V69` | EP-1c enterprise hardening: guard against manual reversal of document-owned journal entries, period close requires the reconciliation checklist or an approved override, tenant credit policy and credit-limit segregation (`sales_credit_settings`, `sales_credit_overrides`, `period_close_overrides`, `period_closings.override_id`; no seed or state changes, so `ORDER + 690` and 7900–7999 stay unused) — **delivered 11 December 2026** (Claude Code and Codex, EP-1; merged to main) | 7900–7999 |
| `V70` | EP-1d enterprise hardening: recall holds on every affected lot, BOM maker-checker, count variance at count time (no `/api/state` change, seed `ORDER + 700` unused) — **delivered 11 December 2026** (Claude Code and Codex, EP-1; merged to main) | 8000–8099 |
| `V71` | Ask ERP report builder: natural-language report requests (tax, profit and loss, balance sheet, receivables, payables, inventory, sales, purchasing, production, quality, operations, business overview) built from role-checked reads, with analysis and a downloadable PDF; Sri Lanka IRD filing (`V71__ird_filing.sql`: company TIN, VAT filing frequency and SSCL activity on `tax_settings`, IRD schedule kinds on `tax_schedule_exports`) with VAT return cages, Schedules 01/02/04 as IRD CSV files, the SSCL return and 2026 due dates — **delivered 11 December 2026** (Claude Code; no state or demo changes) | 8100–8199 |
| `V72` | EP-2a organization model: companies (legal entities) under the tenant, default company backfill, user company memberships carrying today's role, company switching, per-company periods, approval policies and tax registration (seed `ORDER + 720`) — **reserved 11 December 2026** (Claude Code, EP-2); built on `phase2-ep2` and never merged; rebased as **V121** (MB-28a), so V72 stays unused | 8200–8299 |
| `V73` | EP-2d site-correct stock flows: explicit output and return warehouses per site, site-scoped reservations, warehouses attached to their own factory (seed `ORDER + 730`) — **reserved 11 December 2026** (Claude Code, EP-2) | 8300–8399 |
| `V74` | EP-2b site, department and cost-center scope: branches/departments/cost centers as master data and server-side site scope on lists, details, exports and state (seed `ORDER + 740`) — **reserved 11 December 2026** (Claude Code, EP-2) | 8400–8499 |
| `V75` | EP-2c document numbering series: configurable gap-free sequential numbers per company, series and fiscal year, concurrency-safe allocation (seed `ORDER + 750`) — **reserved 11 December 2026** (Claude Code, EP-2) | 8500–8599 |
| `V79` | Year-end close (built as V49): fiscal years, closing journal to retained earnings with independent approval, year lock and audited reopen, statutory-format annual statements with comparatives (prepared for review, not certified) — **delivered 12 December 2026** (Claude lead; `V79__year_end_close.sql`, package `accounting`, state key `year_end` at 5900, demo seed `ORDER + 490`; EP-1: closing journals are refused by the V24 reversal and named as owned by their year-end close, reversed only by the audited ADMIN reopen; read rules on the Accounting page roles) | 5900–5999 |
| `V80` | Bank reconciliation (built as V50): bank statement CSV import with column mapping, matching to cash-book postings, bank charges and interest entries, reconciliation reports and locks — **delivered 12 December 2026** (Claude lead; `V80__bank_reconciliation.sql`, package `banking`, state key `banking` at 6000 with exact counts, demo seed `ORDER + 500`; statement import preview is a V42 read preview; EP-1b attributed trigger audit rows) | 6000–6099 |
| `V81` | Costing variance drivers (built as V51): standard cost versions, per-order material price/usage, labour rate/efficiency, overhead and yield/scrap variances with period roll-ups (read model; posting unchanged) — **delivered 12 December 2026** (Claude lead; `V81__costing_variances.sql`, package `costing`, page `/costing`, state key `costing` at 6100 with a truncation flag, demo seed `ORDER + 510`; EP-1a: amounts, rates and drivers in the COST group, so VIEWER reads quantities, minutes and percentages only, CSV included) | 6100–6199 |
| `V82` | Workforce and HR basics (built as V52): employees linked to users and skills, attendance and timesheets, leave, labour cost rates, payroll preparation export (no statutory payroll filing) — **delivered 12 December 2026** (Claude lead; `V82__workforce_hr.sql`, package `workforce`, HR role (also in `ReadAccess`), WORKFORCE plan module, page `/workforce`, state key `workforce` at 6200, demo seed `ORDER + 520`, demo HR persona) | 6200–6299 |
| `V83` | Industry starter packages (built as V53): versioned templates (items, BOMs, routings, quality plans, maintenance plans, chart-of-accounts additions) for plastics/packaging and food & beverage, previewed and applied to a workspace — **delivered 12 December 2026** (Claude lead; `V83__industry_starter_packages.sql`, package `industry`, Administration → Industry packages, state key `industry_packages` at 6300, demo seed `ORDER + 530`) | 6300–6399 |
| `V84` | Point of sale: registers (tills) per warehouse, cashier sessions with opening float, cash in/out and blind closing count (X and Z reports, over/short), fast checkout by barcode, search and quick keys, a POS price book (tax-inclusive or exclusive), line and sale discounts with limits and supervisor override, split payments (cash with change, card, bank transfer/QR, on account, store credit), park and resume, printed receipts and reprints, returns and exchanges against a receipt, FIFO stock issue from released lots, ledger postings, CASHIER role, POS plan module and POS reports — **delivered 12 December 2026** (Claude lead with a Codex handoff on `pos-v84`; `V84__point_of_sale.sql`, package `pos`, page `/pos`, demo seed `ORDER + 840`, state key `pos` at 9400) | 9400–9499 |
| `V85` | EP-3c audit and sign-in event truncation guards (no `/api/state` keys, seed `ORDER + 760` unused) — **renumbered from V76 on 12 December 2026** (Codex; built on `phase3-v76`/`phase4-v78`, moved above V84 because V79–V83 reached `main` first) | 8600–8699 |
| `V86` | EP-4a durable background job queue, leases, retries and run history (no `/api/state` keys, seed `ORDER + 770` unused) — **renumbered from V77 on 12 December 2026** (Codex; moved above V84) | 8700–8799 |
| `V87` | EP-4a outbox relay with event subscriptions and per-consumer delivery records (no `/api/state` keys, seed `ORDER + 780` unused) — **renumbered from V78 on 12 December 2026** (Codex; moved above V84) | 8800–8899 |
| `V88` | Retail scale-label setup and weighed-barcode resolution in Products and on the POS till for grocery and bakery checkout (no `/api/state` keys, demo seed `ORDER + 850` unused) — **delivered 12 December 2026** (Codex; `V88__retail_scale_labels.sql`, moved from the original V85 reservation after V85–V87 reached main) | 9500–9599 |
| `V89` | Cashier pickup orders: stock-backed product reservations, custom cake instructions and pickup time, cash advances and collection through the existing till (no `/api/state` keys, demo seed `ORDER + 890` unused) — **delivered 12 December 2026** (Claude verified after Codex limit: API 873, web 268) (Codex) | 9600–9699 |
| `V90` | POS terminal redesign: dedicated cashier shell with terminal navigation, product grid with category chips, current-sale panel, payment tiles and quick actions (frontend only; no migration, no `/api/state` keys, demo seed `ORDER + 900` unused) — **delivered 12 December 2026** (Claude Code; web 291 tests) | 9000–9099 |
| `V91` | Cashier terminal sections and read-only receipt and shift history, with supervisor approval for cashier refunds and pickup cancellation (`V91__pos_history_approvals.sql`; no `/api/state` keys, demo seed `ORDER + 910` unused) — **delivered 12 December 2026** (Codex) | 9700–9799 |
| `V92` | POS supervisor shift monitoring and cash-count review queue (no migration or `/api/state` keys; demo seed `ORDER + 920` unused) — **delivered 14 December 2026** (Codex) | 9800–9899 |
| `V93` | Integrate the POS into the standard ERP workspace navigation, tabs and page layout (no migration or `/api/state` keys; demo seed `ORDER + 930` unused) — **delivered 14 December 2026** (Codex) | 9900–9999 |
| `V94` | Compact POS layout and in-store device workflows: product barcode generation and printing, card-terminal confirmation and printer-driven drawer workflow (no migration or `/api/state` keys; demo seed `ORDER + 940` unused) — **delivered 14 December 2026** (Codex) | 10000–10099 |
| `V95` | POS supervisor pickup monitoring across registers, with due and overdue filters for cake orders and reservations (no migration or `/api/state` keys; demo seed `ORDER + 950` unused) — **delivered 14 December 2026** (Codex) | 10100–10199 |
| `V96` | Hosted public demo and private client workspace onboarding, including workspace branding and existing industry workflows (`V96__workspace_branding.sql`: `tenants.brand_color`, `brand_logo`; no `/api/state` keys; demo seed `ORDER + 960` unused) — **delivered 16 December 2026** (Codex; verified and merged by Claude, MB-0a) | 10200–10299 |
| `V97` | MB-0g operator credential hotfix: single-use, hashed, 24-hour first-administrator activation links replace plaintext temporary passwords in operator provisioning and re-issue (`V97__account_activation_tokens.sql`: `account_activation_tokens`, `activation_attempts`, four `ACTIVATION_*` security events; public `/api/auth/activation/check` and `/api/auth/activation`; no `/api/state` keys; demo seed `ORDER + 970` unused) — **delivered 16 December 2026** (Claude Code) | 10300–10399 |
| `V98` | MB-27a + MB-27c financial integrity: TRUNCATE guards on journals and the stock ledger, unique external references (receipt, bank, provider transaction and event IDs) — **delivered 17 December 2026** (Claude Code; independent financial review, findings fixed) | 10400–10499 |
| `V99` | MB-10a POS control fixes: refund tender tied to the original tender, quantity reductions logged as voids, supervisor rules for line voids and no-sale, persisted and audited PIN lockout — **delivered 17 December 2026** (Claude Code; independent review, findings fixed) | 10500–10599 |
| `V100` | MB-27b financial integrity: party, address, tax-registration, price and tax snapshots stored on posted commercial documents (customer and supplier invoices, credit/debit notes, receipts, POS receipts) so reprints and statements show the details as posted — **delivered 18 December 2026** (Claude Code; independent financial review, findings fixed; no demo seed, `ORDER + 1000` unused; no state section) | 10600–10699 |
| `V101` | Bakery POS Phase 1 register ownership, earlier-day session recovery and cashier handover (no new /api/state keys; demo seed ORDER + 1010 unused) — **delivered 18 December 2026** (Codex, finished by the Claude lead; independent review, findings fixed) | 10700–10799 |
| `V102` | MB-27h backdating approval window: postings dated before the allowed window need an approval — **delivered 20 December 2026** (Claude Code → Codex; demo seed `ORDER + 1020`) | 10800–10899 |
| `V103` | MB-10e POS receipt recovery: a printer failure never repeats or cancels a posted sale — **delivered 20 December 2026** (Claude Code → Codex; demo seed `ORDER + 1030`) | 10900–10999 |
| `V104` | Bakery POS Phase 2 retail product model (MB-6a item types: trading good, service, non-stock, consumable, kit/bundle, made-to-order; retail catalogue fields for the bakery and celebration shop) — **delivered 20 December 2026** (Claude Code → Codex on 19 December; demo seed `ORDER + 1040`) | 11000–11099 |
| `V105` | Bakery POS Phase 2 product intake: CSV/XLSX import jobs with progress, failed-row export and safe retry for 10,000-product catalogues — **delivered 20 December 2026** (Claude Code → Codex on 19 December; `ORDER + 1050` unused) | 11100–11199 |
| `V106` | Bakery POS Phase 4 cake orders and reservations: structured custom-cake details (event, schedule, design, flavour, size, allergens, maker, instructions), separate order, fulfilment and payment status, a production schedule, reservation expiry and partial collection — **reserved 19 December 2026** (Claude Code → Codex; demo seed `ORDER + 1060`) **Moved to V115 on 22 December 2026** (owner asked to merge the finished V110–V114 first; this file was never applied anywhere — rename it to `V115__…` before merging; its state-key and demo-seed numbers are unchanged). | 11200–11299 |
| `V107` | Bakery POS Phase 4 cash on delivery: delivery orders with address and courier custody, delivery events (dispatched, delivered, failed, refused, returned), collections, courier remittance and outstanding balances posted through the journal engine — **reserved 19 December 2026** (Claude Code → Codex; demo seed `ORDER + 1070`) **Moved to V116 on 22 December 2026** (owner asked to merge the finished V110–V114 first; this file was never applied anywhere — rename it to `V116__…` before merging; its state-key and demo-seed numbers are unchanged). | 11300–11399 |
| `V108` | Bakery POS inventory: restore copied expiry dates from posted warehouse transfer lineage and capture supplier lot expiry — **reserved 21 December 2026** (Codex; `ORDER + 1080` unused) **Moved to V117 on 22 December 2026** (owner asked to merge the finished V110–V114 first; this file was never applied anywhere — rename it to `V117__…` before merging; its state-key and demo-seed numbers are unchanged). | 11400–11499 |
| `V109` | Bakery POS bank transfer verification: review imported bank credits, bind approval to the correct till and apply each verified credit once — **reserved 21 December 2026** (Codex; `ORDER + 1090` unused) **Moved to V118 on 22 December 2026** (owner asked to merge the finished V110–V114 first; this file was never applied anywhere — rename it to `V118__…` before merging; its state-key and demo-seed numbers are unchanged). | 11500–11599 |
| `V110` | MB-3a white-label theme tokens: per-workspace colour (incl. status), font, size, radius, density, navigation and sign-in layout tokens for light and dark — **built 22 December 2026** on `mb3a-v110` (Claude lead): `workspace_themes`, `GET`/`POST /api/admin/workspace-theme`, `theme` in `/api/auth/me`; no `/api/state` key and no demo seed (`ORDER + 1100` unused) | 11600–11699 (unused) |
| `V111` | MB-6d multiple suppliers per item, min/max/reorder point, substitutions, compatibility and lifecycle — **reserved 22 December 2026** (Claude lead, `mb6d-v111`; demo seed `ORDER + 1110`) | 11700–11799 |
| `V112` | MB-6b serial/IMEI tracking (one unit, one location, unique per item, sold once) with warranty terms and registration — **reserved 22 December 2026** (Claude lead, `mb6b-v112`; demo seed `ORDER + 1120`) | 11800–11899 |
| `V113` | MB-0h client modules: split the core into Base, Inventory, Warehouse and Manufacturing; per-client module selection (plans become templates) — **built 22 December 2026, awaiting merge** (Claude lead, `mb0h-v113`; demo seed `ClientModulesDemoSeed` at `ORDER + 1130`; no state key) | 11900–11999 |
| `V114` | MB-0i super-admin hardening and client-admin management (`V114__operator_hardening.sql`): exactly one platform operator (`platform_operators_exactly_one`), break-glass links (`platform_operator_activation_tokens`, server-side `OperatorRecovery` only), `ADMIN_ACTIVATION` links, operator sign-in delays per address (`platform_operator_sign_in_failures`), hash-chained `platform_audit_events` with before/after, `ip`, `request_id`; step-up, 15-minute idle and 8-hour operator sessions with one session, optional operator host and networks; `/api/operator/workspaces/{id}/admins/**`; no `/api/state` keys; demo seed `ORDER + 1140` unused — **built 22 December 2026** (Claude, `mb0i-v114`) | 12000–12099 |
| `V115` | The work reserved as `V106` (renumbered 22 December 2026): cake details, production schedule and calendar, reservation expiry, partial collection (`pos_pickup_lines`, `pos_pickup_collections`), payment figures — **built 23 December 2026** (Codex, finished by Claude on `bakery4-v106-cakes`; `CakeDemoSeed` at `ORDER + 1060`; no state key) | as `V106` |
| `V116` | The work reserved as `V107` (renumbered 22 December 2026): cash on delivery (`V116__pos_cod_deliveries.sql`) — couriers, delivery plan/dispatch/outcomes with courier custody of the held lots, the delivered order sold on a system COD tender, collections and their reversal, till remittances with fee, over/short, `COD_REMITTANCE` approval and reason, returns to stock with quarantine, the outstanding report, accounts `COD_RECEIVABLE`/`COURIER_CUSTODY`/`COURIER_FEES` and reconciliation lines `COD_RECEIVABLE_BALANCE`/`COD_CUSTODY_BALANCE` — **built 24 December 2026** (Codex, finished by Claude on `bakery4-v107-cod`, merged with V115; web on `v116-cod-web`; `CodDemoSeed` at `ORDER + 1070`; no state key; contract `docs/api/bakery-cod-operations.md`) | as `V107` |
| `V117` | Codex: the work reserved as `V108` (renumbered 22 December 2026) — **built 23 December 2026** (Claude, `phase2-v108`): `V117__restore_transferred_lot_expiry.sql` (data only), supplier expiry on both receipt APIs; no state key or demo seed | as `V108` |
| `V118` | MB-27d bakery POS bank-transfer verification (the work reserved as `V109`, renumbered 22 December 2026) — **built 23 December 2026** (Claude, taking over from Codex on `phase3-v109`): `V118__pos_bank_transfer_verification.sql` (`pos_transfer_settings`, `pos_bank_transfers`, system account `POS_TRANSFER_CLEARING`), package `pos` (`PosTransferService`, `PosTransferQuery`, `PosTransferController`), MB-27f line `POS_TRANSFERS_PENDING`, state key `pos_transfers` at 11500, demo seed `PosTransferDemoSeed` at `ORDER + 1090`; contract in `docs/api/bakery-bank-transfer.md` | 11500–11599 (11500 used) |
| `V119` | MB-27f daily reconciliation and subledger balances — **built 23 December 2026** (Claude, `mb27f-recon`): no migration of its own; the V119 migration file was taken on 24 December 2026 for MB-6g interim product photos (`V119__item_images.sql`, Claude, `product-images`), state key `reconciliation` at 12100, demo seed `ReconciliationDemoSeed` at `DemoSeed.ORDER + 1190`. **MB-6g interim product photos, 24 December 2026** (Claude, `product-images`, Choice Of Collection demo): `V119__item_images.sql` (`item_images`, one photo and its 256 px thumbnail per item in the database until the MB-4a file store; `item_is_referenced`/`item_has_history` ignore it), package `catalog` (`ItemImages`, `ItemImageController`), no state key, image seed `pos.CakeRBakersImageSeed` at `DemoSeed.ORDER + 1201` (keys `demo-cakerbakers-images-<SKU>`) | state 12100–12199 (12100 used); demo seed `DemoSeed.ORDER + 1190`, `ORDER + 1201` |
| `V120` | MB-1c row-level security on every tenant-owned table, runtime tenant context — **built 24 December 2026** (Claude, `mb1c-rls`; was released unused by MB-27e on 23 December): `V120__row_level_security.sql` (`app_current_tenant()`, ENABLE + FORCE + `tenant_isolation` on every tenant-owned table, owner-only `platform_access` policies, ten reviewed `SECURITY DEFINER` functions), `platform.TenantContext`, `TenantContextDataSource`, `TenantContextConfig`, `WorkspaceLookup`, `@SeedsWorkspace`, `@WorkspaceId`; tests `tenancy.RowLevelSecurityTest`, `tenancy.TenantContextUsageTest`; no state key, no demo seed; `DemoSeed.ORDER + 1200` stays with Choice Of Collection. See `docs/security/RLS.md` | state 12200–12299 (none used) |
| `V121` | MB-28a company layer: the EP-2a V72 work on `phase2-ep2` rebased above the top slot (companies, memberships, company switch, per-company periods) — **built on branch 24 December 2026** (Claude, `mb28a-companies`): `V121__company_layer.sql` (86 company-owned tables, fiscal years included), demo seed `ORDER + 1210` (`companies.CompanyDemoSeed`, factory demo company `EXPORT`); no `/api/state` key, the range stays unused | state 12300–12399 |
| `V122` | Per-unit barcodes (Choice Of Collection): each unit of a product carries its own code on the MB-6b serial units — continuous scan-in, generated in-store EAN-13 codes for the stock, unit labels with a printed mark, the till sells each code once — **built on branch 24 December 2026** (Claude, `unit-barcodes`): `V122__unit_barcodes.sql` (`serial_unit_labels` with the V120 tenant policy, workspace-level like the other serial tables in MB-28a) | state 12400–12499 and demo seed `ORDER + 1220` unused |
| `V123` | Phase A offline-first till: offline pack, per-register and per-device offline receipt blocks, idempotent ordered sync with conflicts flagged and held sales, Offline sync review, app-shell worker — **built on branch 25 December 2026** (Claude lead, `offline-till`): `V123__pos_offline_till.sql` (`pos_offline_blocks`, `pos_offline_sales` with the V120 tenant policy, offline columns on `pos_sales`) | state 12500–12599 and demo seed `ORDER + 1230` unused |
| `V124` | Phase B5 notifications centre: MB-20a e-mail + MB-20b SMS/WhatsApp adapters, outbox delivery, templates, delivery log — **reserved 25 December 2026** (Claude lead, `notify`) — **built on branch 25 December 2026** (Claude, `notify`): `V124__notifications_centre.sql` (`notification_settings`, `notification_event_channels`, `notification_templates`, `notification_messages` with trigger `notification_message_guard`, `notification_opt_outs`, `notification_customer_prefs`, `notification_dev_inbox`, all with the V120 tenant policy), package `notifications`, the first production outbox consumer `NOTIFICATIONS`, jobs `NOTIFY_SEND` and `NOTIFY_DAILY`, demo seed `NotificationDemoSeed` at `ORDER + 1240`; providers in docs/deployment/NOTIFICATIONS.md | state 12600–12699 unused |
| `V125` | Phase C8+C10 bake plan and recipe costing with live margin alerts — **built on branch 25 December 2026** (Claude lead, `bake-plan`): `V125__bake_plan_recipe_margins.sql` (11 tables with the V120 tenant policy; `bake_plans` and `bake_plan_lines` company-owned), package `bakery`, forecaster `forecasting.DailyDemandForecaster`, demo seed `bakery.BakeryDemoSeed` (`ORDER + 1250`, Choice Of Collection only) | state key `bakery` 12700 |
| `V126` | Phase A3 hybrid shop server: in-shop edge server (Windows installer / LAN) that serves tills offline and syncs with the cloud workspace — **built on branch 25 December 2026** (Claude, `shop-server`): `V126__shop_servers.sql` (`shop_servers`, `shop_server_blocks`, `shop_server_syncs`, `shop_server_forwards` with the V120 tenant policy; the shop-server mode's own `edge_*` tables, platform-owned and empty in the cloud); device API `/edge-api/v1/**` (`ShopServerEdgeSecurity`), shop-server mode in `lk.dexlanka.erp.edge` (`app.edge.enabled`); design `docs/deployment/SHOP_SERVER.md`; demo seed `ShopServerDemoSeed` at `ORDER + 1260` | state 12800 (`shop_servers`); 12801–12899 unused |
| `V127` | Phase B4 payments: LankaQR (dynamic QR), PayHere online payments and cake deposits, card-terminal approval records — sandbox only; MB-20c/MB-27d — **built on branch 25 December 2026** (Claude, `payments`): `V127__payments.sql` (`payment_intents`, `payment_intent_events`, `payment_payouts`, `payment_settings`, `pos_register_methods`, `pos_card_settlements`, card brand and terminal ID on `pos_sale_tenders`, system accounts `ONLINE_PAYMENT_CLEARING` and `PAYMENT_PROVIDER_FEES`, definers `workspace_of_payment_link` and `workspace_of_payment_order`), package `payments`, MB-27f lines `POS_CARD_SETTLEMENT` and `ONLINE_PAYMENTS_UNSETTLED`, demo seed `CakeRBakersPaymentsDemoSeed` at `ORDER + 1270`; threat model `docs/security/PAYMENTS.md` | state 12900–12999 unused |
| `V128` | Phase C9 waste and expiry control: end-of-day leftovers (waste at lot cost, day-old markdown or keep), markdown rules at the till and in the offline pack, waste recording with reasons and cost, expiry alerts with the owner's `STOCK_EXPIRING` message, the waste report feeding the bake plan — **built on branch 25 December 2026** (Claude lead, `waste`): `V128__waste_expiry_control.sql` (`waste_settings`, `waste_expiry_days`, `markdown_rules`, `waste_records`, `waste_record_lines`, `pos_markdown_lines`, `stock_expiry_alerts` with the V120 tenant policy; records, lines and alerts company-owned; system account `WASTE_EXPENSE`), package `waste`, demo seed `waste.WasteDemoSeed` (`ORDER + 1280`, Choice Of Collection only, after the V125 seed) | state key `waste` 13000 |
| `V129` | MB-2a persons + MB-2b invitations, e-mail verification and password recovery (on the V124 e-mail channel) + MB-2c shared session store, device list, revocation, absolute lifetime + MB-2g MFA policy — **built on branch 25 December 2026** (Claude, `signin`): `V129__persons_sign_in.sql` (platform-owned `persons`, `person_recovery_codes`, `person_tokens`, `person_sessions`, `http_sessions`; tenant-owned `user_invitations`; `users.person_id`, the deprecated credential columns kept in step by triggers and `Persons.sync`; definers `person_memberships` and `workspace_of_invitation_token`, `workspace_of_account` through persons), `DatabaseSessions` (custom Tomcat store, `app.security.sessions.*`), `Invitations`, `PasswordRecovery`, `PersonLinks`, `SignInSessions`, `WorkspaceSwitch`, `MfaPolicy`; demo seed `platform.InvitationDemoSeed` (`ORDER + 1290`, one open invitation of Choice Of Collection in the Test inbox); design and threat model `docs/security/SIGN_IN.md` (Gate-15 review still required) | state 13100–13199 unused |
| `V130` | MB-1e async tenant context everywhere (jobs, outbox consumers, schedulers, exports, imports, assistant) + MB-1g cross-tenant/RLS test suite (all HTTP methods, async, files) — **reserved 25 December 2026** (Claude lead, `tenancy-hardening`) — **built on branch 25 December 2026** (Claude, `tenancy-hardening`; no migration): `platform.TenantScope` (workspace, company and log context for background work, binding the thread to its workspace), every scheduler, job runner, outbox relay and startup hook through it, inventory `docs/security/ASYNC_TENANCY.md`, guard `TenantContextUsageTest`; suite `tenancy.CrossTenantHttpTest`, `CrossTenantBoundaryTest`, `AsyncTenantIsolationTest` | state 13200–13299 unused |
| `V131` | C11 customer cake design portal: public order page per shop, size/flavour/design builder with photo upload and live price, deposit by PayHere pay link or bank transfer, order lands in cake orders — **reserved 25 December 2026** (Claude lead, `cake-portal`); state 13300–13399, demo seed ORDER + 1310 |
| `V132` | C12 branches and wholesale (MB-28b/28c): several shops under one business with a central bakery, branch transfers and daily branch orders, wholesale customers with price lists, credit terms, delivery notes and invoices — **reserved 26 December 2026** (Claude lead, `branches`) — **built on branch 26 December 2026** (Claude, `branches`): `V132__branches_wholesale.sql` (`branches` one per site, backfilled with the first site the default `MAIN` and a site with a till a `SHOP` on the till's warehouse, a trigger for new sites; `departments`, `cost_centres` and their optional columns on journal lines and manual journal lines; `pos_price_entries.branch_id`; `branch_orders`, `branch_order_lines`, `branch_transfers`, `branch_transfer_lines`, `branch_transfer_lots`, `price_lists`, `price_list_lines`, `wholesale_customers`, `standing_orders`, `standing_order_lines`, `wholesale_orders`, all with the V120 tenant policy; branches and the moving documents company-owned; system account `TRANSFER_LOSS`), packages `branches` and `wholesale`, demo seed `branches.BranchDemoSeed` (`ORDER + 1320`, Choice Of Collection only, after the V128 seed) | state keys `branches` 13400, `wholesale` 13450 |

The unbuilt Phase 3 slots were renumbered from V18–V23 to V35–V40 on 2 December 2026, after Phase 4 (V24–V29) and Phase 5 (V30–V34) reached `main`: Flyway runs with `outOfOrder=false`, so a database that has already applied V24+ would refuse a lower version. Their `/api/state` ranges (2800–3399) are unchanged; their demo seeds use `DemoSeed.ORDER + 350` to `+ 400`. On 3 December 2026 the three still-unbuilt slots moved again, from V38–V40 to V43–V45, because the wider Phase 4 V41–V42 reached `main` first; their `/api/state` ranges (3100–3399) are unchanged and their demo seeds use `+ 430` to `+ 450`.

Branches are merged to `main` in ascending migration order (Flyway runs with `outOfOrder=false`), two features at a
time. The Phase 4 finance core (V24–V29) has landed. A feature that needs a second migration uses a sub-version of its
own number (e.g. `V3_1__…`) so it still sorts inside its slot.

The wider Phase 4 work uses V41–V42 (built on `phase5`), with demo seed offsets +410 and +420. It was merged onto
`main` together with V37 on 3 December 2026. Flyway runs with `outOfOrder=false`, so the remaining Phase 3 slots
(LAN write queue, installer, integration) were renumbered from V38–V40 to V43–V45 the same day, before any of them
was built; V38–V40 stay unused. Use a separate demo database during development.

Phase 5 work starts on `phase5` from the verified Phase 4 finance core. Each feature uses its corresponding demo-seed
offset (`DemoSeed.ORDER + 300`, `+310`, and so on) if it needs one. A read-only or frontend-only feature can leave its
migration, state section and demo seed unused. Integrate Phase 5 into `main` after the prerequisite Phase 3 and Phase 4
branches have landed in migration order.

### 1. Package and files

New capability → new package `lk.dexlanka.erp.<feature>`. Extending an existing domain → still prefer **new files**
(`ReturnsCommands`, `ReturnsService`, `ReturnsController` inside `sales`) over growing `SalesService`; two branches that
append to the same class conflict, two new files never do.

### 2. Command records

```java
public final class InventoryCommands {
    private InventoryCommands() {}

    public record Adjust(
            @NotBlank String lotId,
            @NotNull @Digits(integer = 12, fraction = 6) BigDecimal delta,
            @NotBlank @Size(max = 400) String reason) {}
}
```

- Quantities and money are `BigDecimal` with `@Digits(integer = 12, fraction = 6)`; dates are `yyyy-MM-dd` strings,
  checked again with `s.validDate(...)`. Enumerations are `@Pattern(regexp = "A|B")` strings.
- Record component names are the JSON field names, and the record serialized in declaration order is hashed for
  idempotency. Never rename or reorder components of a released command; add new optional components at the end.
- Never accept `tenantId` (or a user id that grants authority) in a body. Tenant ownership comes from `Actor`.

### 3. Controller

```java
@RestController
@RequestMapping("/api")
class InventoryController {
    private final AdjustmentService adjustments;

    InventoryController(AdjustmentService adjustments) {
        this.adjustments = adjustments;
    }

    @PostMapping("/inventory/adjustments")
    Map<String, Object> adjust(
            Authentication a,
            @Valid @RequestBody InventoryCommands.Adjust c,
            @RequestHeader("Idempotency-Key") String k) {
        return adjustments.adjust(Actor.of(a), c, k);
    }
}
```

Controllers only translate HTTP: `Actor.of(authentication)`, the validated body, path variables and the
`Idempotency-Key` header. Keep the parameter order `Authentication, @PathVariable..., @Valid @RequestBody, @RequestHeader`
(body validation errors win over a missing header). No business rules, no SQL. Every new route is authenticated and
CSRF-protected automatically; only `SecurityConfig` may add `permitAll` routes.

### 4. The write-command pattern

Every mutating command is one public `@Transactional` service method with this shape:

```java
@Transactional
public Map<String, Object> adjust(Actor a, InventoryCommands.Adjust c, String key) {
    a.allow("WAREHOUSE");                                     // (1) role check; ADMIN always passes
    return s.once(a, key, "adjust:" + c.lotId(), c, () -> {   // (2) tenant lock + (3) idempotency
        s.openPeriod(a);                                      //     postings: closed period -> 409
        var lot = s.one("SELECT * FROM lots WHERE tenant_id=? AND id=?", a.tenant(), c.lotId()); // 404 if not ours
        require(lot.get("status").equals("RELEASED"), "Only released lots can be adjusted");     // (4) rules -> 409
        String id = id();
        s.db().update(                                        // (5) domain rows, always with tenant_id
                "INSERT INTO stock_adjustments(id,tenant_id,lot_id,delta,reason,created_by) VALUES(?,?,?,?,?,?)",
                id, a.tenant(), c.lotId(), c.delta(), c.reason(), a.id());
        BigDecimal value = s.ledger(a, c.lotId(), c.delta(), id, "STOCK_ADJUSTMENT"); // (6) stock via the ledger
        s.journal(a, id, "Stock count adjustment", "INVENTORY_ADJUSTMENT", "RAW_INVENTORY", value.abs());
        s.audit(a, "STOCK_ADJUSTED", id, c.delta() + " on lot " + lot.get("number")); // (7) audit + outbox
        return Map.of("id", id, "status", "POSTED");          // (8) stored as the idempotent response
    });
}
```

1. **Permission** — `a.allow(roles...)` throws `AccessDeniedException` (403). Call it before `once` (cheap, before
   locking). When the required role depends on the request (as in `ManufacturingService.transition`), call it inside
   the work lambda.
2. **Tenant lock** — `s.once` validates the key (`[a-zA-Z0-9_-]{8,120}`) and then locks the tenant row
   (`SELECT … FOR UPDATE`): commands of one tenant are serialized (ADR-002). Lock balance rows with `FOR UPDATE` when
   you allocate or deplete them.
3. **Idempotency** — `once` hashes the JSON of `body` and stores `(key, action, hash, result)`. A retry with the same
   key, action and body returns the stored result without running the lambda; anything else with that key is a 409.
   `action` must identify the command *and* its target (`"approve-po:" + id`). Replayed results are decoded from JSON,
   so numbers come back without their database scale.
4. **Business rules and self-approval** — load rows with `s.one` (tenant-scoped; no row → 404), check state with
   `require(condition, message)` (409). Independent approval is a rule, not a role:
   `require(!a.id().equals(row.get("created_by")), "A different authorized person must approve this …")` — it applies
   to ADMIN too, so record `created_by` on anything that is approved later.
5. **Domain writes** — `s.db().update(...)` with `tenant_id` in every statement. IDs come from `Store.id()`;
   document numbers from `s.number(a, "PREFIX")`.
6. **Postings** — stock changes only through `s.ledger(...)` (the DB trigger updates `stock_balances`, enforces
   item/warehouse/unit consistency and non-negative balances); money only through `s.journal(...)` (balanced
   debit/credit pair, rejected in a closed period). Call `s.openPeriod(a)` before posting.
7. **Audit and outbox** — `s.audit(a, ACTION, reference, detail)` writes the audit event and a `LOCAL_ONLY` outbox
   event. Every successful command audits. Since V68 (EP-1b) every call also records the actor's id and email, the
   request id, the client address and the user agent. Name the changed record with
   `s.audit(a, ACTION, reference, detail, "ENTITY_TYPE", id)`. For a sensitive change (credit limits, roles, policies,
   period actions and the like) add before/after maps:
   `s.audit(a, ACTION, reference, detail, "ENTITY_TYPE", id, before, after)`. Build each map with `Store.values(k, v, …)`
   (null for a created record); only the fields that differ are stored. Never put a password, secret or code in them.
8. **One transaction** — everything above runs in the service method's transaction. Any exception rolls back the
   business rows, ledger, journal, audit, outbox *and* the idempotency record. Never catch and swallow inside the
   lambda, never call another domain's `@Transactional` method expecting a separate transaction, never start threads.

Validation that needs no database (`s.validDate`, `s.quantity` for whole pieces) may run before `once`.

### 5. Read endpoints

Prefer a feature's own `GET` endpoints with server-side pagination over growing `/api/state`. The snapshot loads its
accessible sections for every page. Most capped sections return at most 250 rows, while `bomLines` can return 1,000.

```java
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class AdjustmentQuery {
    public Map<String, Object> page(Actor a, int limit, String before) {
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        var rows = s.list("""
                SELECT a.*,l.number AS lot FROM stock_adjustments a
                JOIN lots l ON l.tenant_id=a.tenant_id AND l.id=a.lot_id
                WHERE a.tenant_id=?
                  AND (?::text IS NULL OR (a.created_at,a.id) <
                       (SELECT c.created_at,c.id FROM stock_adjustments c WHERE c.tenant_id=a.tenant_id AND c.id=?))
                ORDER BY a.created_at DESC,a.id DESC
                LIMIT ?""", a.tenant(), before, before, limit + 1);
        var more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        return Map.of("items", items, "next", more ? items.getLast().get("id") : "");
    }
}
```

- Read services are `@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)`; every query is scoped by
  `a.tenant()`; role-restricted data checks `a.role()` explicitly.
- Use keyset (cursor) pagination on an indexed, unique ordering (`created_at, id`), not `OFFSET`.
- Return JSON objects (`Map`), never bare arrays, so fields can be added later.

Use `/api/lookups/partners` and `/api/lookups/items` for picker options. Each supports search, type and active filters,
and returns `{items, next}`. Pass `next` back as `after` to continue a search. Pass a comma-separated `id` list to
resolve selected records, including inactive ones. The same tenant, role and entitlement controls apply to these reads.

For durable background work, register a `BackgroundJobHandler` bean with a stable job kind and call
`BackgroundJobQueue.enqueue` in the producer's transaction. Use a stable deduplication key and keep the payload limited
to the workspace's job inputs. A handler uses the workspace ID on the job and joins the worker's database transaction.
For company-owned records, the handler must also resolve the company and use the feature's scoped command or query.
Jobs with unregistered kinds wait for a worker that supports them. Future external deliveries must deduplicate using
the job or event ID.

For event delivery, register an `OutboxConsumer` bean with a stable key and explicit event types. Keep the event-type
set stable for each key throughout deployment. The database captures each matching event in its producer transaction
after registration. The relay creates a job for each pending delivery. The callback receives the original event and
workspace IDs, and database writes and its delivery receipt share the job transaction. In-app and email channels follow
in EP-4b.

### 6. Adding a key to `/api/state`

Only for small, bounded data the workspace needs on every screen. Implement `StateContributor` in your package:

```java
@Component
class InventoryStateSections implements StateContributor {
    @Override
    public List<StateSection> sections() {
        return List.of(
                StateSection.of("adjustments", 1400, this::adjustments),
                StateSection.of("valuation", 1410, this::valuation).visibleToRoles("ADMIN", "PLANNER"));
    }
    // private loaders: StateRequest -> Map/List, queries scoped by r.tenant(), with LIMIT
}
```

`StateQuery` sorts all sections by `order` (then key), rejects duplicate keys at startup, and runs every loader inside
one read-only repeatable-read snapshot. `visibleToRoles` lists the exact roles (ADMIN is *not* implied). Do not
annotate contributors with `@Transactional`. Register capped lists with `StateSection.capped` and have the loader
fetch up to one extra row. The snapshot strips the extra row and records `truncated[section] = true` when it exists.
Metadata appears only for capped lists included in that caller's snapshot. Existing keys, in order:

| Order | Keys | Owner |
|---|---|---|
| 100–160 | `company`, `factories`, `warehouses`, `partners`, `machines`, `items` (`users` at 110 was removed in V9; use `GET /api/admin/users`) | catalog |
| 170 | `orders` | manufacturing |
| 180–190 | `boms`, `bomLines` | catalog |
| 200 | `sales` (one summary row per order; summed base quantities) | sales |
| 210 | `purchases` (one summary row per order, V6) | procurement |
| 220 | `lots` | reporting (inventory) |
| 230 | `inspections` | quality |
| 260 | `mrp` | reporting (planning) |
| 270–280 | `trend`, `metrics` | reporting (dashboard) |
| 300 | `sync` (the `audit` key at 290 was removed in V8; use `GET /api/admin/audit`) | reporting (audit) |
| 310 | `financial` (ADMIN, PLANNER; V24 adds FINANCE) | reporting (finance) |
| 1300 | `salesLines` (open lines of confirmed orders, for planning; `quantity` is the base quantity, V9 adds `entered_quantity` and `unit`) | sales |
| 1700 | `bomCosts` (multi-level standard-cost roll-up per revision; V7) | catalog |
| 2100 | `maintenance` (V11: `open_breakdowns`, `open_downtime`, `overdue_plans`, `awaiting_approval`, `in_progress` and up to five rows each of open `breakdowns` and `overdue` plans, for the overview and attention center) | maintenance |
| 2200 | `qualityAlerts` (one object of attention counts: `open_ncrs`, `open_critical_ncrs`, `pending_concessions`, `awaiting_returns`, `open_rework`, `overdue_capa_actions`, `my_overdue_capa_actions`; V12) | quality |
| 2300 | `schedule` (V13, every role: `published` run header or null, `late_orders` and `unscheduled_orders` of the published run that are still open, up to five `late` rows for the overview and attention center; V16 adds `changes_since_publish` and `last_change_at`, the stale-schedule hint counted by `scheduling.ScheduleChanges`) | scheduling |
| 2400 | `recalls` (V14: `open` = not yet contained, `contained`, `pending_customers` on contained recalls, and up to five `active` recalls with `pending_customers`, most severe first) | traceability |
| 2500 | `performance` (V15: yesterday's time-weighted plant OEE `{day, oee, availability, performance, quality, timeCoverage, outputCoverage, utilization, measuredDays, closedDays, warningCount, workCenters}`, or `null` when no work center has a measured OEE that day) | performance |
| 2800 | `backups` (V35, ADMIN only: `configured`, `demo`, `last_success_at`, `last_attempt_at`, `last_result`, `last_message`, `last_drill_at`, `last_drill_result`, `last_passed_drill_at`, `next_backup_at`, `backup_overdue` (no success within `app.backup.max-age-hours`, 48), `drill_overdue` (no passed drill within `app.backup.drill-max-age-days`, 90), `last_failed`, `max_age_hours`, `drill_max_age_days`; read from the status file, not the database) | backup |
| 2900 | `licence` (V36, every role: `state`, `readOnly`, `enforced`, `endsAt`, `graceEndsAt`, `daysLeft`, `graceDaysLeft`, `evaluationEndsAt`, `evaluationDaysLeft`, `expiringSoon`, `revoked`, `message` and, for ADMIN, `clockWarning`; the header banner, the attention model and disabled write buttons read it; details `GET /api/licence`) | licensing |
| 3000 | `site_access` (V37, ADMIN only: a bounded preview of sites and their warehouses; the full directory is `GET /api/admin/site-access`) | sites |
| 3400 | `accounting` (V24, ADMIN and FINANCE only: `awaiting_approval` manual journals, `awaiting_my_approval` = those the viewer may approve under the `MANUAL_JOURNAL` policy and the independence rule, `drafts`, `needs_review` active accounts, and up to five `awaiting` rows for the attention center) | accounting |
| 3600 | `receivables` (V26, ADMIN, FINANCE and SALES only: `overdue_invoices` and `overdue_amount` (open and past due on today's business date), `open_invoices`, `open_amount`, `drafts`, `ready_to_invoice` deliveries (delivered, on no draft or posted invoice) and their `ready_customers`, `unapplied_receipts`, `unapplied_amount`, and up to five `overdue` rows, oldest due first) | receivables |
| 3700 | `payables` (V27, ADMIN and FINANCE only: `awaiting_approval` supplier payments, `awaiting_my_approval` = those the viewer may approve under the `SUPPLIER_PAYMENT` policy and the independence rule, `drafts`, open invoices `due_soon` (next 7 days) and `overdue` with `due_soon_amount`/`overdue_amount`, and up to five `awaiting` payments the viewer may approve) | payables |
| 5800 | `payables_settlement` (V48, ADMIN and FINANCE only, FINANCE plan module: `awaiting_approval` supplier write-offs, `awaiting_my_approval` = those the viewer may approve under the `SUPPLIER_WRITE_OFF` policy and the independence rule, `drafts`, `old_advances`/`old_advances_amount` = posted payments dated more than `old_advance_days` (60) days ago with an advance still open, up to five `awaiting` write-offs the viewer may approve and the five oldest such `advances`) | payables |
| 5900 | `year_end` (V79, ADMIN and FINANCE only, FINANCE plan module: `start_month`, `overdue` fiscal years (ended more than 60 days ago, with postings, not closed; `key`, `label`, `start`, `end`, `days`), `awaiting_approval` closing journals, `awaiting_my_approval` and `awaiting` = those the viewer may approve (prepared by someone else)) | accounting |
| 6000 | `banking` (V80, ADMIN and FINANCE only, FINANCE plan module: `accounts` active, `stale_count` and up to five `stale` accounts not reconciled for more than `stale_days` (35) days since the last finalised end date or the opening date, `unmatched_lines` (after the opening date) with up to five `unmatched` accounts, `awaiting_approval` reconciliations and `awaiting_my_approval`/`awaiting` those the viewer did not submit) | banking |
| 5100 | `tax_compliance` (V41, ADMIN and FINANCE only, FINANCE plan module: `regime`, `applied_version`, `pending_version`, expiring withholding exemptions, the statutory schedule period and its unexported schedules, `attention`) | tax |
| 5200 | `subscription` (V42, ADMIN only: the workspace plan, modules, seats used and seat limit, trial end, `readOnly`, `status`, and `attention.trialEnding` / `attention.seatsFull`; MB-0i security review: `providerActions`, the service provider's administrator-login changes of the last 7 days, and `attention.providerActions`) | operator |
| 5700 | `dunning` (V47, ADMIN and FINANCE only, FINANCE plan module: `as_of`, `due_customers` and `due_amount` (customers due for a new dunning level today), `due` (up to five, highest level first), `active_holds`, `holds_clearable` (no overdue invoice left), `holds` (up to five), `active_blocks`, `open_disputes`, `last_run`, `last_run_date`) | dunning |
| 6100 | `costing` (V81, ADMIN, FINANCE, PLANNER and VIEWER, core module: `month`, `threshold_pct` (`app.costing.attention-threshold-pct`, default 5), `completed_orders` this month by last output, `without_standard`, `unfavourable_orders` above the threshold and up to five of them (largest % first), `items_without_standard` (finished/semi-finished items with an approved BOM and no standard in effect today), `drafts`) | costing |
| 6200 | `workforce` (V82, ADMIN, HR and PLANNER only, WORKFORCE plan module: `timesheets_awaiting`, `timesheets_awaiting_my_approval` (submitted timesheets of other employees), `timesheets` (up to five of those), `leave_awaiting`, `leave_awaiting_my_approval` (pending requests the viewer neither requested nor is the employee of), `leave` (up to five), `week_start`, `roster_gaps` (crew gaps this week) and `gaps` (up to five)) | workforce |
| 6300 | `industry_packages` (V83, ADMIN and PLANNER: `boms` and `routings` = drafts created by a starter package that are still drafts, `waiting_drafts` = their sum, `applications`, and up to five `drafts` with `kind`, `id`, `label`, `package_name`, `package_version`, `applied_at`) | industry |
| 11500 | `pos_transfers` (V118, ADMIN, SALES and FINANCE only, POS plan module: `pending` bank transfers taken at the till and `pending_amount`, `overdue` = pending past their expiry date, `awaiting_my_review` = pending ones the viewer may decide (ADMIN and FINANCE, never their own tenders; 0 for SALES), `oldest_business_date`) |
| 12100 | `reconciliation` (MB-27f, ADMIN and FINANCE only, FINANCE plan module: the latest closed day's daily reconciliation `{date, lines, flagged, balanced, flagged_sections}` for yesterday's business date, or null before the first posting; cached per workspace and recomputed when an entry dated on or before that day was posted since, or after 10 minutes) | reconciliation |
| 12700 | `bakery` (V125, ADMIN, PLANNER, SALES and FINANCE, INVENTORY plan module; null without recipes): `tomorrow` `{date, calendar, status (SUGGESTED, CONFIRMED, BAKED or NO_WAREHOUSE), products, units, ingredients_short}` at the bake warehouse, `below_margin` = open margin alerts and up to five `alerts` (lowest margin first). Read by the Business overview and the Attention Center. |
| 13000 | `waste` (V128, ADMIN, SALES, PLANNER and FINANCE, INVENTORY module; null when there is nothing to show): `shop_warehouse_id`, `leftovers` `{date, lots, units, value, recorded}` (today's lots at the shop that cannot sell tomorrow and whether today's leftovers were recorded), `expiring` `{lots, value, week_lots, week_value, expired_lots, expired_value, top}` (released lots inside their alert window, bakery products with a recipe shelf life left to the leftovers), `waste_week` `{quantity, value}` (the last 7 days), `markdown_hints` (products with more left than usually sells after the hint time), `alerts_open`. Read by the Business overview ("Rs. X of stock expires this week") and the Attention Center. |
| 13400 | `branches` (V132, ADMIN, SALES, PLANNER, WAREHOUSE and FINANCE): `simple` (one branch: pages hide branch pickers and the overview's branch filter), `list` `[{id, code, name, kind, active, is_default, stock_warehouse_id}]` (the branches of the session company), `tomorrow`, `orders_tomorrow` `[{status, n}]` (draft and submitted branch orders for tomorrow), `in_transit` (transfers dispatched and not yet received). Read by the Business overview (branch filter, branch line) and the waste page's branch picker. |
| 13450 | `wholesale` (V132, ADMIN, SALES, WAREHOUSE and FINANCE): `customers` (active wholesale customers), `today`, `orders` `[{delivery_date, status, n, total}]` (today's and tomorrow's orders by status, cancelled left out). |

V9 removed keys no screen reads any more: `users` (110), `receipts` (240, `GET /api/purchases/receipts`), `ledger` (250, `GET /api/inventory/ledger`) and `journal` (320, `GET /api/reports/journal`). The Manufacturing orders, Shop floor, Quality control and Costs & reports screens read the V9 paged endpoints; `orders` and `inspections` stay for the dashboard and attention counts. V9 contributes no new keys (range 1900–1999 unused). V10 contributes no keys either (range 2000–2099 unused): routings,
calendars, skills and operations are read from their own endpoints; `orders` rows gain the columns `routing_id` and
`routing_revision`. V16 contributes no keys either (range 2600–2699 unused): it adds `changes_since_publish` and `last_change_at` to `schedule` (2300) and, in `DashboardStateSections`, counts `metrics.overdue` against the Asia/Colombo business date like the attention model. V17 contributes no keys (range 2700–2799 unused): two-step sign-in state is in `GET /api/auth/me`. V25 contributes no keys either (range 3500–3599 unused): taxes are read from `GET /api/tax/**`; `partners` rows (100–160) carry the new V25 tax columns through `p.*`.

V7 also added columns to existing keys: `orders` rows carry `parent_order_id`, and `mrp` rows (now computed by the
multi-level `MrpPlanner`) keep their original columns and add `level`, `independent_demand`, `dependent_demand`,
`inspection`, `on_order`, `safety`, `action`, `bom_id`, `need_date`, `start_date`, `late`, `drivers`.

The frontend depends on these keys and their row shapes: changing an existing section's columns is an API change.

### 7. Migrations

- File: `src/main/resources/db/migration/V<N>__snake_case_summary.sql`, using your reserved `N`. Never edit an applied
  migration (Flyway validates checksums at startup); fix forward with a new version.
- PostgreSQL DDL is transactional: a failing migration rolls back completely (covered by a test).
- Every tenant-owned table has `tenant_id text NOT NULL REFERENCES tenants(id)` and `UNIQUE(tenant_id,id)`; references
  to other tenant-owned rows are composite foreign keys `FOREIGN KEY(tenant_id,x_id) REFERENCES x(tenant_id,id)`, so a
  row can never point into another tenant. Document numbers/codes are unique per tenant.
- Quantities and money are `numeric(20,6)` with `CHECK` constraints; timestamps are `timestamptz DEFAULT now()`;
  statuses are `text` with a `CHECK(status IN (...))`.
- Add indexes for the tenant-scoped list/filter columns your read endpoints use.
- Update [MODEL.md](../../docs/database/MODEL.md) when you add tables.

**Database table classification (MB-1a).** Every table and view a migration creates needs one row in
[TABLE_CLASSES.md](../../docs/database/TABLE_CLASSES.md), in the same change: class (`tenant-owned` for anything with
`tenant_id`), kind, tenant column, RLS, guards, personal data, retention, the creating migration (`From`) and notes;
the file's Vocabulary section defines every value. Dropping or renaming a table updates its row. `npm run check:tables`
(seconds, static, also in CI before the API tests) checks names and `From` against the migration files;
`TableClassificationTest` (in `npm run test:api`) checks every row against the migrated catalogue — tenant column and
its nullability, the `via` parent's foreign key, the RLS state (`enforced`: enabled, forced and the `tenant_isolation`
policy; never half on) and the `truncate`/`immutable`/`undeletable`/`guarded` triggers — and prints one line per
disagreement. A table created inside a `DO` block counts too.

**Row-level security (MB-1c, V120).** Every tenant-owned table has `ENABLE` and `FORCE ROW LEVEL SECURITY` and the
`tenant_isolation` policy on `app_current_tenant()`, so the database itself hides other workspaces' rows from the
runtime role. A new tenant-owned table brings the three statements in its own migration (template and rules in
[docs/security/RLS.md](../../docs/security/RLS.md)); `npm run check:tables` fails when one is missing.

- **Context.** `TenantContextDataSource` sets `app.tenant_id` transaction-locally before each statement from
  `TenantContext`: the signed-in user's workspace, the `Actor` argument of a command method (advisor in
  `TenantContextConfig`), or an explicit `TenantContext.call/run`. Without one, any statement on a tenant-owned table
  fails with SQLSTATE `42501` "No workspace context" (a 500): never an empty result that a check could read as "allow".
  An `Actor` of another workspace than the signed-in user's is refused, and so is a `@WorkspaceId` method outside a
  platform operator's request. A migration that backfills existing workspace rows lifts `FORCE` for its statements.
- **Explicit scopes** are a reviewed list (`tenancy.TenantContextUsageTest`): sign-in, activation, security events and
  global e-mail checks (`WorkspaceLookup`), the operator console (`@WorkspaceId` parameters), demo seeds
  (`@SeedsWorkspace`), and the job, outbox, POS-pickup and licensing workers, which find workspaces through a
  `SECURITY DEFINER` function and then run one transaction per workspace. A bean calling its own method skips the
  advisors: give such an entry point its own scope.
- **Bypasses.** None in Java and none for the runtime role. The ten V120 definer functions (list in RLS.md) are the only
  cross-workspace reads; they return ids or counts. Adding one, or a second permissive policy, needs a security review;
  `RowLevelSecurityTest` and `TableClassificationTest` fail on unlisted ones.
- **Async work (MB-1e).** Jobs and outbox deliveries run in the workspace stored on the job; exports, imports and the
  assistant run inside the request today. Anything made asynchronous later carries its workspace and scopes it.

### 8. Database triggers (do not work around them)

The database, not the Java code, is the last line of defence:

| Trigger (migration) | Effect |
|---|---|
| `stock_history_immutable`, `journal_history_immutable`, `journal_lines_immutable`, `audit_immutable` (V1) | `BEFORE UPDATE OR DELETE` → `reject_history_mutation()` raises *"Posted history is immutable; use a compensating transaction"*. Corrections are new reversing rows. |
| `apply_stock_balance` (V1) | `AFTER INSERT ON stock_ledger`: checks the entry's item/warehouse/unit against its lot (*"Ledger unit, item or warehouse mismatch"*), requires quantity and value signs to agree, and updates `stock_balances`, whose `CHECK`s reject negative stock/value and `reserved > quantity`. |
| `journal_must_balance` (V1; V24 re-creates it as `"JOURNAL_MUST_BALANCE"`) | `DEFERRABLE INITIALLY DEFERRED` constraint trigger: at commit, every journal entry's debits must equal its credits. V24 gives it an upper-case name so that it still fires before the deferred account foreign key (deferred triggers of a row fire in name order and the key's internal trigger is `RI_ConstraintTrigger_…`): an unbalanced entry keeps being reported as unbalanced. |
| `approved_bom_immutable`, `approved_bom_line_immutable` (V2) | An `APPROVED` BOM and its lines cannot be changed or deleted; create a new revision. |
| `customer_returns_immutable` (V3) | Posted customer returns cannot be changed or deleted. |
| `sales_partner_active`, `purchase_partner_active` (V3) | `partner_must_be_active()`: a new sales/purchase order (or a sales order's changed customer) must reference an active partner; raises SQLSTATE 23514 → 409. |
| `purchase_partner_active`, `purchase_partner_changed` (V6) | Replace V3's purchase trigger: `partner_must_be_active()` runs on insert when a supplier is set and when a draft's supplier changes (drafts may have no supplier yet). |
| `supplier_invoices_immutable`, `supplier_invoice_lines_immutable`, `supplier_returns_immutable` (V6) | Posted supplier invoices, their lines and supplier returns cannot be changed or deleted. |
| `tenant_default_units` (V4) | `AFTER INSERT ON tenants`: seeds the standard units of measure for every new tenant (`seed_default_units`). Items reference `units(tenant_id, code)`. |
| `item_identity_guard` (V4) | `BEFORE UPDATE ON items`: the base unit cannot change once stock-ledger rows exist, and SKU/base unit/type cannot change once `item_is_referenced()` finds any row of any table with a foreign key to `items` (new document tables are covered automatically). |
| `mo_parent_immutable` (V7) | `BEFORE UPDATE OF parent_order_id ON manufacturing_orders`: a child order's parent link never changes (SQLSTATE 23514 → 409), so links always point at older orders and cannot form cycles. BOM cycles and missing sub-BOMs are approval rules in `BomService.checkApprovable`, not triggers. |
| `users_keep_an_active_admin` (V8) | `BEFORE UPDATE OF role, active ON users`: the last active ADMIN of a tenant cannot be demoted or deactivated (*"A workspace needs at least one active administrator"*). |
| `import_batches_immutable` (V8) | Committed CSV import batches cannot be changed or deleted (`reject_history_mutation()`). |
| `approved_routing_immutable`, `approved_routing_operation_immutable`, `approved_routing_alternate_immutable` (V10) | An `APPROVED` routing, its operations and alternate work centers cannot be changed or deleted (no operation can be added either); copy the revision into a new draft. |
| `routing_default_approved` (V10) | Only an approved routing can be a product's current revision (`routing_defaults`). |
| `mo_operation_snapshot` (V10) | The planned columns of a manufacturing-order operation (sequence, planned work center, quantity, setup/run minutes, crew, skill) never change; `DONE`/`CANCELLED` operations are immutable; operations are never deleted. |
| `mo_time_log_closed_immutable` (V10) | A closed operation time log cannot change and no time log can be deleted (only an open log gets its end). Partial unique indexes allow one open log per operation and per work center. |
| `mo_operation_reports_immutable` (V10) | Operation quantity reports are posted history (`reject_history_mutation()`). |
| `downtime_event_guard` (V11) | `protect_downtime_event()`: downtime events are never deleted; SUPERSEDED/VOID events are frozen; a CLOSED event may only become SUPERSEDED with every other column unchanged (a correction inserts the corrected event); an OPEN event keeps its machine and start. |
| `downtime_no_overlap` (V11) | `reject_overlapping_downtime()`: effective (OPEN/CLOSED) events of one machine never overlap (`[start, end)`, an open event runs to infinity); *"Downtime overlaps DT-… on the same machine"*. |
| `maintenance_work_order_immutable` (V11) | Completed and cancelled maintenance work orders cannot be changed or deleted. |
| `maintenance_labour_immutable`, `maintenance_part_movements_immutable`, `machine_meter_readings_immutable`, `machine_status_changes_immutable` (V11) | `reject_history_mutation()`: labour entries, spare-part issues/returns, meter readings and machine status history are append-only (V16 widens only `machine_status_changes_source_check` to add the production sources `OPERATION` and `ORDER`). |
| `tenant_default_defect_codes` (V12) | `AFTER INSERT ON tenants`: seeds the default defect codes (`seed_default_defect_codes`: system `INSP` plus DIM, VIS, LEAK, CONT, MAT, PACK, DOC, OTHER). |
| `recall_guard` (V14) | `protect_recall()`: recalls are never deleted; CLOSED/CANCELLED recalls are immutable; a CONTAINED recall may only become CLOSED (closing fields), everything defining its scope and affected set is frozen. A `CHECK` requires an override reason to come from someone other than the recall's creator. |
| `recall_suspects_immutable`, `recall_lots_immutable`, `recall_shipments_immutable`, `recall_customers_guard` (V14) | `protect_recall_snapshot()`: the suspect/affected-lot/shipment snapshot changes only while the recall is OPEN; `protect_recall_customer()`: customers are added/removed only while OPEN, a notification is recorded once (NOTIFIED rows never change), nothing changes after CLOSED/CANCELLED. |
| `recall_holds_guard` (V70) | `protect_recall_hold()`: recall holds are never deleted; they are inserted (HELD) only inside containment while the recall is still OPEN; recall, lot and `held_at` never change; a HELD row only ends once (RELEASED with a note, or ENDED) while the recall is CONTAINED. `CHECK`s tie `released_by/at` to the status and require a note on RELEASED. `active_recall_hold(tenant, lot)` is the one definition of a standing hold the services use (`traceability.RecallHolds`). |
| `boms_independent_approver`, `boms_approval_recorded` (V70, `CHECK`s) | A BOM's `approved_by` differs from its `created_by` and `updated_by` whenever those are known; `approved_by`/`approved_at` are set together and only on APPROVED revisions. |
| `inspection_measurements_immutable`, `inspection_readings_immutable`, `rework_materials_immutable`, `rework_lot_links_immutable` (V12) | Measurements recorded with an inspection decision, rework material issues and rework lot links (genealogy) are posted history (`reject_history_mutation()`). `CHECK`s keep rework value conservation (`output_value = input_value + material_cost + labour_cost`) and a closed CAPA verified by someone other than its owner. |
| `schedule_run_guard` (V13) | `protect_schedule_run()`: schedule runs are never deleted; SUPERSEDED/DISCARDED runs are immutable; only DRAFT → PUBLISHED/DISCARDED and PUBLISHED → SUPERSEDED, with parameters and results frozen. The partial unique index `schedule_runs_one_published` keeps one PUBLISHED run per tenant. |
| `schedule_run_orders_immutable`, `schedule_run_operations_immutable`, `schedule_run_blocks_immutable`, `schedule_pin_guard` (V13) | Run results are written once with their run (`reject_history_mutation()`); pins are never deleted and only their removal is recorded. |
| `journal_lines_account_fk` (V24) | `FOREIGN KEY (tenant_id, account) REFERENCES gl_accounts(tenant_id, code) DEFERRABLE INITIALLY DEFERRED`: every journal line names an account of the tenant's chart (checked at commit). |
| `journal_lines_account_guard` (V24) | `journal_line_account_open()`: a line on a header account (*"Account … is a header account; post to one of its sub-accounts"*) or on an inactive account (*"Account … is inactive and takes no postings"*) is refused. |
| `journal_entries_open_period` (V24) | `journal_entry_open_period()`: no entry is dated (`posting_date`) on or before the end of a closed period (*"The financial period covering … is closed"*). Java keeps its own guards: `Store.openPeriod(actor)` (today's behaviour, before every system posting) and `Store.openPeriod(actor, postingDate)`. |
| `journal_entries_reversed_once` (V24) | Unique partial index on `(tenant_id, reverses_entry_id)`: an entry is reversed at most once; the `CHECK` `journal_entries_reversal_link` requires `source = 'REVERSAL'` exactly when `reverses_entry_id` is set. `journal_history_immutable`/`journal_lines_immutable` (V1) keep covering every column, the new ones included (the migration suspends the trigger only for its own `posting_date` backfill statement). |
| `gl_account_guard` (V24) | `protect_gl_account()`: accounts are never deleted; system accounts keep code, type and contra; a parent is a header account of the same type and never one of the account's own sub-accounts (no cycles); an account with sub-accounts stays a header of its type. A `CHECK` keeps system accounts active and postable. |
| `tenant_chart_of_accounts` (V24) | `AFTER INSERT ON tenants`: seeds the standard chart (`seed_chart_of_accounts`). |
| `manual_journal_guard`, `manual_journal_lines_guard` (V24) | Manual journals are never deleted; a POSTED journal only becomes REVERSED (everything else frozen); CANCELLED and REVERSED journals are immutable; lines change only while their journal is a DRAFT. A `CHECK` repeats the independence rule (the approver is never the creator, the last editor or the submitter). |
| `oee_snapshot_guard` (V15) | `protect_oee_snapshot()`: closed OEE days are never deleted; a CURRENT snapshot may only become SUPERSEDED (with `superseded_at`, every other column unchanged); SUPERSEDED snapshots are frozen. A recalculation inserts the next version. |
| `tax_lines_immutable` (V25) | The tax register is posted history (`reject_history_mutation()`). |
| `tax_rate_version_guard`, `tax_component_guard`, `tax_code_guard` (V25) | `protect_tax_rate_version()`: a rate version used by a tax line cannot be updated or deleted, and no version may be inserted or moved to start on or before the latest document date already taxed on its component. `protect_tax_component()`: a component with recorded tax keeps its order, compound flag and code and is never deleted. `protect_tax_code()`: codes are never deleted; code and kind are fixed once used. |
| `customer_invoice_guard`, `customer_invoice_lines_guard` (V26) | `protect_customer_invoice()`: invoices are never deleted; CANCELLED invoices are frozen; a posted invoice never returns to DRAFT or becomes CANCELLED and keeps its customer, dates, amounts, lines count, posting and entry (only `credited_amount`, `paid_amount`, the derived status and `updated_*` change): *"Invoice … is posted; issue a credit note instead of changing it"*. `protect_customer_invoice_line()`: lines change only while their invoice is a DRAFT. The partial unique index `customer_invoice_lines_delivery_once` keeps every delivery on at most one line of a draft or posted invoice (a cancelled draft's lines are flagged `cancelled`). |
| `customer_credit_notes_immutable`, `customer_credit_note_lines_immutable`, `customer_receipt_allocations_immutable` (V26) | Credit notes, their lines and the receipt allocation history are posted history (`reject_history_mutation()`); a reversal adds negative allocation rows. The partial unique index `customer_credit_notes_return_once` credits a customer return at most once. |
| `customer_receipt_guard` (V26) | `protect_customer_receipt()`: receipts are never deleted; a POSTED receipt changes only its allocated amount or becomes REVERSED with its reversal fields; REVERSED receipts are frozen. `CHECK`s: `allocated_amount` between 0 and the amount, a reversal date on or after the receipt date, invoices' `credited_amount + paid_amount <= gross_amount`. |
| `supplier_payment_guard`, `supplier_payment_lines_guard` (V27) | `protect_supplier_payment()`: payments are never deleted and keep their identity; CANCELLED and REVERSED payments are immutable; a POSTED payment may only become REVERSED without changing what was posted (a CHECK keeps the approver apart from the creator, last editor and submitter). `protect_supplier_payment_line()`: the planned allocation changes only while the payment is a DRAFT. |
| `payable_allocation_guard`, `payable_allocations_immutable`, `supplier_debit_notes_immutable`, `supplier_invoice_expense_lines_immutable`, `payment_runs_immutable` (V27) | `payable_allocation_within_open()` (after insert): an allocation belongs to the invoice's supplier; an invoice is never settled beyond its total nor below zero; a payment never allocates beyond its amount, a debit note never beyond its total. The settlement history, debit notes, expense lines and runs are posted history (`reject_history_mutation()`). V27 suspends `supplier_invoices_immutable` only for the due-date backfill inside its own migration. |
| `supplier_refund_guard`, `supplier_write_off_guard`, `tenant_payables_settlement_accounts` (V48) | `protect_supplier_refund()`: refunds are never deleted and only POSTED → REVERSED (reversal fields), REVERSED is final; `protect_supplier_write_off()`: write-offs are never deleted, keep their identity and target, CANCELLED/REVERSED are final and a POSTED one only becomes REVERSED. A `CHECK` keeps the approver apart from the creator, last editor and submitter; partial unique indexes allow one write-off in progress per invoice and per advance. `payable_allocations` gains the source types `REFUND` and `WRITE_OFF` (`invoice_id` becomes optional; `payable_allocations_source_shape` fixes which document each type names) and V48 replaces `payable_allocation_within_open()`: the invoice checks run only for rows with an invoice, invoice-less rows must belong to the payment's or debit note's supplier, and payments and debit notes are still never consumed beyond their amount. New tenants get the two V48 system accounts. |
| `bank_account_guard`, `bank_reconciliation_guard`, `bank_match_guard`, `bank_statement_line_guard`, `bank_match_ledger_line_guard`, `bank_reconciliation_items_immutable`, `journal_entries_bank_reconciled`, `customer_receipts_bank_reconciled`, `supplier_payments_bank_reconciled`, `customer_refunds_bank_reconciled`, `supplier_refunds_bank_reconciled`, `manual_journals_bank_match`, `tenant_seed_bank_reconciliation_accounts` (V80) | Bank accounts are never deleted and keep their ledger account; the opening is fixed after a finalisation. A reconciliation is deleted only while OPEN; a FINALISED one changes only by a reopen (version + 1); FINALISED needs a zero difference and the approver differs from the submitter. Matches, their statement lines and ledger links cannot be deleted or re-pointed while a finalised reconciliation locks them; statement-line content is immutable; finalised item snapshots are immutable. Reversing a journal entry, customer receipt, supplier payment or refund with a locked bank line is refused. A manual journal recorded from a statement line matches the line when it posts (`BANK_LINE_MATCHED_BY_JOURNAL`) and frees it when cancelled. New tenants get `BANK_CHARGES` and `INTEREST_INCOME`. |
| `<table>_truncate_guard` on 85 tables, `customer_receipts_transfer_reference_once`, `customer_receipts_cheque_once`, `customer_refunds_reference_once`, `supplier_payments_reference_once`, `supplier_refunds_transfer_reference_once`, `supplier_refunds_cheque_once`, `pos_sale_tenders_bank_reference_once` (V98, MB-27a/c) | `BEFORE TRUNCATE … FOR EACH STATEMENT` → `reject_history_mutation()` (the V85 audit pattern) on every ledger, posted finance document, stock movement, period lock and POS history table and on every other table with a `reject_history_mutation()` row trigger (a catalogue test fails for a new one without it); list and reasons in MODEL.md. Partial unique indexes on `upper(btrim(reference))`: a bank transfer reference once per account, a received cheque once per drawer, our cheques and transfers once per paying account; reversed and cancelled rows leave the index. A violation is 409 `DUPLICATE_REFERENCE` (`platform.DuplicateReference`, matched by the PostgreSQL constraint name). Every index is always created: a key that already repeats in an existing database is grandfathered (the earliest row stays in the index, later rows are excluded by id, nothing is changed) and recorded as an `audit_events` row `REFERENCE_DUPLICATES_GRANDFATHERED` per workspace and index, plus a Flyway WARNING; `ReferenceIndexCheck` logs an ERROR at startup for a missing index. |
| `document_snapshots_immutable`, `document_snapshot_lines_immutable`, `document_snapshots_truncate_guard`, `document_snapshot_lines_truncate_guard`, `document_snapshots_stamp`, `document_snapshot_lines_written_once`, `<document>_snapshot` on the seven posted document tables (V100, MB-27b) | Snapshots are posted history: `reject_history_mutation()` on UPDATE, DELETE and TRUNCATE; a line may be inserted only in the transaction that captured its snapshot (`document_snapshot_line_written_once()` against `captured_txid`, which `document_snapshot_stamp()` sets on insert). The `DEFERRABLE INITIALLY DEFERRED` constraint triggers `customer_invoices_snapshot` (insert or `posted_at` set), `customer_credit_notes_snapshot`, `customer_receipts_snapshot`, `supplier_invoices_snapshot`, `supplier_debit_notes_snapshot`, `pos_sales_snapshot` and `pos_returns_snapshot` (insert) call `capture_document_snapshot(..., 'POSTED')` at commit, which does nothing when the posting command already captured the document. |
| `licence_installation_immutable` (V36) | `protect_licence_installation()`: the installation id generated by the migration never changes and is never deleted. |
| `licence_guard` (V36) | `protect_licence()`: installed licences are never deleted; only CURRENT → REPLACED (with `replaced_at`), every other column frozen. The partial unique index `licences_one_current` keeps one CURRENT licence per tenant. |
| `licence_revocations_immutable` (V36) | `reject_history_mutation()`: online revocations are history. |
| `licence_status_guard` (V36) | `protect_licence_status()`: `latest_trusted_at` never moves back (a lower value is silently kept at the old one) and `evaluation_started_at` never moves later (the evaluation period cannot restart). |
| `tenant_licence_status` (V36) | `AFTER INSERT ON tenants`: creates the tenant's `licence_status` row (its evaluation period starts now). |
| `users_licence_limit` (V36) | `enforce_licence_user_limit()`: inserting an active user or reactivating one is refused (*"Your licence allows N active users and N are active. Deactivate a user or install a licence with more users."*, 409) when `licence_status.user_limit` is set and reached; serialized on the tenant row; deactivation and existing users are never affected. |
| `dunning_level_guard` (V47) | `protect_dunning_level()`: dunning levels are never deleted (letters reference them; the editor deactivates) and keep their id, tenant and creation time. Partial unique indexes keep one active level per number and per days overdue. |
| `dunning_runs_immutable`, `dunning_letters_immutable`, `dunning_letter_lines_immutable` (V47) | `reject_history_mutation()`: issued runs, letters and their invoice lines are history; a later payment never rewrites them. |
| `dunning_block_guard`, `dunning_dispute_guard`, `dunning_hold_guard` (V47) | `protect_dunning_closable(closed column, closing columns…)`: blocks, disputes and holds are never deleted; an open row may only be closed once (ended, resolved, lifted) with every other column unchanged. Partial unique indexes allow one open dispute per invoice and one active hold per customer. |
| `tenant_dunning_levels` (V47) | `AFTER INSERT ON tenants`: seeds the default dunning levels (`seed_dunning_levels`; the migration runs it for every existing tenant). `seed_chart_of_accounts` is untouched. |
| `standard_cost_version_guard`, `standard_cost_lines_guard` (V81) | `protect_standard_cost_version()`: versions are never deleted and keep their identity, item and kind; SUPERSEDED and CANCELLED are final and an APPROVED version may only become SUPERSEDED (nothing else changes). `protect_standard_cost_line()`: breakdown lines are written only while their version is a DRAFT, so an approved breakdown never changes. A partial unique index allows one draft per item. |
| `attendance_entry_guard` (V82) | `protect_attendance_entry()`: attendance is never deleted; a closed entry never changes (corrections are new rows with `corrects_id`, unique per corrected entry); an open entry may only be clocked out. |
| `timesheet_guard` (V82) | `protect_timesheet()`: timesheets are never deleted, keep their employee and week, and an APPROVED timesheet is frozen. |
| `leave_request_guard` (V82) | `protect_leave_request()`: leave requests are never deleted (they are cancelled), keep employee, type, dates and days, and REJECTED/CANCELLED requests are frozen; a `CHECK` forbids `decided_by = requested_by`. |
| `labour_rates_immutable` (V82) | `reject_history_mutation()`: labour rates are append-only; a change is a newer rate. |
| `tenant_default_leave_types` (V82) | `AFTER INSERT ON tenants`: seeds the Annual, Casual, Sick and No-pay leave types (`seed_default_leave_types`; the migration runs it for every existing tenant). |
| `tenant_waste_accounts` (V128) | `AFTER INSERT ON tenants`: seeds the system account `WASTE_EXPENSE` (EXPENSE, under `EXPENSES`; `seed_waste_accounts`, run by the migration for every existing tenant). |
| `tenant_transfer_loss_accounts` (V132) | `AFTER INSERT ON tenants`: seeds the system account `TRANSFER_LOSS` (EXPENSE, under `EXPENSES`; `seed_transfer_loss_accounts`, run by the migration for every existing tenant). |
| `site_branch` (V132) | `AFTER INSERT ON factories`: every new site gets its branch (the workspace's first one the default `MAIN`, later ones `Bnn`, kind `SITE`) in the site's company. `branches_company_fill`/`_keep` fill and keep the branch's company. |
| `notification_message_guard` (V124) | `protect_notification_message()`: a sent, failed or skipped message never changes again; event, channel, dedupe key, recipient hash and creation time are fixed; attempts never go down. `CHECK`s clear the address, text and values of a final message and require a reason on FAILED and SKIPPED. |
| `payment_intent_guard` (V127) | `protect_payment_intent()`: a payment is never deleted and keeps its number, provider, purpose, links, customer, amount and currency; status moves only along the MB-27d table (`CREATED` → `PENDING`/`SUCCEEDED`/`FAILED`/`EXPIRED`, `PENDING` → `SUCCEEDED`/`FAILED`/`EXPIRED` (LankaQR also `REFUNDED`), a PayHere `FAILED` → `PENDING`/`SUCCEEDED`/`EXPIRED` and `EXPIRED` → `SUCCEEDED`, `SUCCEEDED` → `REFUNDED`; *"Payment … cannot go from … to …"*); `REFUNDED` is final; what the provider confirmed is final once succeeded; a payout is set once; the link token changes only while open, with a higher version. `payment_intent_events_immutable`, `payment_payouts_immutable` (`reject_history_mutation()`). |
| `pos_card_settlement_guard` (V127) | `protect_pos_card_settlement()`: a card batch is never deleted or changed; it only becomes `SUPERSEDED` by a recount. |
| `pos_sale_tender_card_fixed` (V127) | A tender's `card_brand` and `terminal_id` never change, like the V84 tender columns. |
| `payment_settings_lankaqr_method` (V127) | The LankaQR method must be a BANK method whose transfers are verified (V118). |
| `pos_bank_transfer_lankaqr_intent`, `pos_bank_transfer_lankaqr_status` (V127) | A V118 transfer on the LankaQR method records a `PENDING` `LANKAQR` intent in the same transaction, and the intent follows the transfer: verified → `SUCCEEDED`, rejected → `FAILED`, expired → `EXPIRED`, refunded → `REFUNDED`, each with an event. |
| `tenant_payment_accounts` (V127) | `AFTER INSERT ON tenants`: seeds `ONLINE_PAYMENT_CLEARING` and `PAYMENT_PROVIDER_FEES` (`seed_payment_accounts`; the migration runs it for every existing tenant). |

Ledger reasons and journal accounts written by V12 (`quality.QualityRules`): `QUALITY_SCRAP` (reference = NCR number;
Dr `QUALITY_LOSS` / Cr `FG_INVENTORY` or `RAW_INVENTORY`), `REWORK_ISSUE`, `REWORK_MATERIAL`, `REWORK_OUTPUT` (reference =
`RW-…`; through the new `REWORK_WIP` account, labour credited to `CONVERSION_CLEARING`); returns to the supplier reuse
`SUPPLIER_RETURN` (`SR-…`). Genealogy reads `rework_lot_links` (input lot → output lot) and `lots.source_type='REWORK'`.

A new table of posted history gets the same protection by reusing the function:
`CREATE TRIGGER <table>_immutable BEFORE UPDATE OR DELETE ON <table> FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();`.
Every trigger error rolls back the whole command. A plain `RAISE EXCEPTION '…'` (SQLSTATE P0001) becomes HTTP 409
`application/problem+json` with the trigger's message in `detail` (`ApiErrors`, V8); a trigger raised with
`ERRCODE = 'check_violation'` (23514) or a constraint violation is a `DataIntegrityViolationException` → HTTP 409
*"This transaction violates a record, quantity or accounting constraint…"*. Prefer a plain `RAISE EXCEPTION` with a
readable sentence for business rules.

### 9. Demo data

`demo.DemoSeed` seeds the base demo tenant once, when `app.demo=true`; never edit it for a feature (V3 only moved its
sales orders to the draft → confirm → per-line dispatch commands, V6 its two purchase orders to the draft → submit →
approve → receive-lines commands). `demo.SalesDemoSeed` (`ORDER + 30`) adds the V3 sales documents,
`demo.ItemMasterDemoSeed` (`ORDER + 40`) the V4 item master data, `inventory.InventoryDemoSeed` (`ORDER + 50`) the V5
documents, `demo.ProcurementDemoSeed` (`ORDER + 60`) the V6 purchase orders (one per state), an invoice with a price
variance and a supplier return, and `demo.PlanningDemoSeed` (`ORDER + 70`) the V7 two-level bottle/preform structure,
an R02 draft copy, an approved parent order with a preform child order and a draft parent that drives planned
production, and `demo.IntegrationDemoSeed` (`ORDER + 90`) a confirmed sales order with a bottle line entered in
cartons (`box` = 50 pcs, V9), `demo.RoutingDemoSeed` (`ORDER + 100`) the V10 skills, shift calendars (two-shift
plant default with a Poya holiday and Sunday overtime, three shifts on the blow moulders), approved routings for FG-001,
SF-001 and FG-101 (plus an R02 draft) and released orders on the shop floor (FG-001 with operation 10 done and
operation 20 running; preform and PET-bottle orders with their first operation ready), and
`demo.MaintenanceDemoSeed` (`ORDER + 110`) the V11 maintenance technician persona
(also added to an existing demo database), two spare parts with stock, a week of closed downtime of different reasons,
preventive plans for IM-01 (scheduled order generated) and BM-01 (overdue), a completed corrective order on PK-01 with a
spare part, labour and a closed breakdown, and a corrective order in progress on IM-03 with its breakdown open, and
`demo.QualityDemoSeed` (`ORDER + 120`, own transaction, keys `demo-v12-…`) the V12
quality data: bottle (final) and HDPE (incoming) inspection plans, a resin receipt released with measurements, a returned
bottle lot failed on wall thickness whose NCR is partly scrapped and partly reworked (rework lot re-inspected and
released), an open critical leak NCR, and a CAPA with one done and one overdue action, and `demo.ScheduleDemoSeed` (`ORDER + 130`, own transaction, keys `demo-v13-…`) four more approved routed orders (a 30,000-bottle rush order due today that ends late, a preform batch, a second PET order and a bottle campaign into the Poya week), a duration estimate for the oldest open order without a routing, a published schedule run, then a pin on the PET order's last operation with a re-run that is published too (the first run is superseded). `performance.PerformanceDemoSeed` (`ORDER + 150`, own transaction, keys `demo-v15-…`) adds the V15 OEE history: because operation time logs and quantity reports cannot be posted with past timestamps through the commands, it backfills **clearly marked demo history** (demo mode only) on three dedicated orders `MO-DEMO-OEE-1..3` (CLOSED, execution records only — no stock, cost or production postings; reports and operation instructions carry the note *Demo OEE history (backfilled by the V15 demo seed)*): fourteen days before today of FG-001 blowing on BM-02 (alternate) and packing on PK-01 with a campaign changeover after a week, and SF-001 preform moulding and checks on IM-01, only inside shift time and never overlapping existing time logs or effective downtime; four extra downtime events through `maintenance.DowntimeService` (a 7-hour BM-02 breakdown nine days ago is the bad day, an IM-01 planned mould cleaning, a PK-01 label shortage, an IM-01 quality hold); then it closes days today − 14 … today − 2 through `PerformanceService.close` (yesterday stays open). BM-01 keeps only the base seed's output of orders without a routing (untimed), IM-02/IM-03 only their V11 downtime.
`accounting.AccountingDemoSeed` (`ORDER + 240`, persona and data in their own transactions, keys `demo-v24-…`) adds the accountant persona Sanduni Rajapaksa (`demo.finance@dexlanka.test`, FINANCE; also to an existing demo database), four accounts through the chart command (`UTILITIES_EXPENSE`, `INSURANCE_EXPENSE`, `ACCRUED_EXPENSES`, `PREPAID_EXPENSES`) and four manual journals dated today: an accrued electricity expense (Rs. 182,450; created and submitted by the accountant, approved by the administrator: POSTED), a generator-diesel accrual posted and then reversed as a duplicate (REVERSED), a prepaid insurance premium against `BANK` awaiting approval (SUBMITTED) and an insurance-expense draft (DRAFT). `payables.PayablesDemoSeed` (`ORDER + 270`, one transaction, keys `demo-v27-…`) adds Lanka Polymer Trading PET resin bought, received and invoiced in 25 kg bags with VAT, a utility invoice without an order from the fictional *Meegoda Power & Water Services (demo)* due within the week, an overdue tooling-repair invoice from EcoPack Corrugators, a posted payment to Lanka Polymer Trading with a Rs. 50,000 advance (created by the accountant, approved by the administrator) and the accountant's cheque payment for the overdue invoice awaiting approval. `payables.SettlementDemoSeed` (`ORDER + 480`, one transaction, keys `demo-v48-…`, skipped without the V27 seed) adds a Rs. 20,000 refund of the Lanka Polymer Trading advance (`LPT-RFD-0412`), EcoPack service invoice `EPC-SRV-1207` paid short with its Rs. 37.50 remainder written off and posted (within the policy threshold), and `EPC-SRV-1213` paid for the regrinding only with its disputed express-delivery share written off by the accountant and awaiting the administrator's approval. `banking.BankingDemoSeed` (`ORDER + 500`, one transaction, keys `demo-v50-…`, as the accountant) registers `BANK` at the fictional *Lanka Commerce Bank (demo)* (··4821; opening 40 days back or the day before the first bank posting), imports a statement of the bank postings up to ten days ago, confirms every suggestion and finalises that reconciliation, then imports the current statement (later postings, every second one cleared a day late, the latest payment not yet presented, a Rs. 350 SMS-alert charge and Rs. 1,245.60 interest) with its mapping saved and confirms one suggestion. `accounting.ReconciliationDemoSeed` (`ORDER + 1190`, after every other seed, own transaction, keys `demo-v119-…`, skipped while today's period is closed) posts the one deliberate daily-reconciliation difference: the accountant's manual journal "MB-27f demo: deliberate reconciliation difference…" dated today (Dr `RAW_INVENTORY` / Cr `INVENTORY_ADJUSTMENT` Rs. 1,250, approved by the administrator), which the stock ledger never sees; every other demo day reconciles (`DemoSeedChainTest`). `pos.CakeRBakersDemoSeed` (`ORDER + 1200`, demo profile only, never the hosted demo; two transactions; keys `demo-cakerbakers-…`) has the platform operator provision the separate sample client workspace *Choice Of Collection* (LKR, demo tenant, client modules INVENTORY + FINANCE + POS, caramel accent), adds its cashier and accountant, lets `platform.DemoAccounts` set the three published sample passwords, then records a bakery catalogue, two registers, shifts, sales, bank transfers, cake orders, reservations and cash on delivery through the commands; it reconciles (`CakeRBakersDemoSeedTest`, `DemoSeedChainTest`). `pos.CakeRBakersDayRollover` (`ORDER + 1220`, demo profile only, never the hosted demo; also at 00:01 Asia/Colombo while the demo runs; one transaction; keys `demo-cakerbakers-day-<date>-…`, so a restart the same day does nothing) keeps the sample till usable on every new day: shifts still open (or waiting for a recovery review) from an earlier business date are recovered with the expected count and reviewed by two system POS managers of the workspace (`day-close@` and `day-review@choiceofcollection.demo`, no known password, active only inside the rollover's transaction); then, unless a shift was already opened today, a demo morning bake tops the shelves up through a stock adjustment (`OTHER`, found lots at the last unit cost, below the default approval threshold; cancelled if a lower threshold asks for approval), the cashier opens Front counter and the owner Cake counter with a float, six cash and card sales are rung up from what is on the shelf, cake orders whose pickup day has passed are finished and collected, and two cake orders are booked for tomorrow (in production) and the day after (`CakeRBakersDayRolloverTest` moves the seeded workspace one and then three days back and checks no difference, today's shifts and sales, the owner's till, reconciliation and a no-op rerun). V115's `pos.CakeDemoSeed` uses the demo cashier's open shift only when it is dated today.
`demo.TraceabilityDemoSeed` (`ORDER + 140`, own transaction, keys `demo-v14-…`) adds the V14 recall walkthrough on its own
rPET product line (so FIFO consumption of the other seeds' stock is untouched): items `RM-010` rPET resin, `SF-010`
preform and `FG-010` 1.5 L bottle (+ the existing label) with approved R01 BOMs and no routing or inspection plan, a
Lanka Polymer Trading receipt as supplier lot `LPT-R2611-31`, preform (IM-02) and bottle (BM-02) orders run to released
output, bottles shipped to Ceylon Beverage Industries and Island Consumer Products, and a CRITICAL recall of the resin
lot, contained (resin, preform and bottle lots held by RECALL NCRs) with Ceylon notified and Island pending. V36 adds no demo seed either: its `LicensingJobs` runner takes `ORDER + 360` (startup user-limit sync and licence bookkeeping), and the demo profile runs licensing unenforced (state `DEMO`) while trusting development-signed licences. V16 adds no demo seed (`ORDER + 160` stays free), nor does V17 (`ORDER + 170` stays free; every demo persona starts with two-step sign-in off and the demo workspace is exempt from the administrator requirement); `tax.TaxDemoSeed` (`ORDER + 250`, own transaction, keys `demo-v25-…`, as the demo administrator) applies the Sri Lanka VAT template, sets default codes on FG-001/FG-002/FG-003 (sales) and RM-001/RM-002/PK-001 (purchases), records the tax registration of Ceylon, Serendib, Lanka Fresh Dairy and the three suppliers (Island Consumer Products stays unregistered) and gives Lanka Fresh Dairy the exemption certificate `VAT-EXM-DEMO-0142` valid to the end of next year; it posts no tax lines; `receivables.ReceivablesDemoSeed` (`ORDER + 260`, own transaction, keys `demo-v26-…`, as the accountant persona, skipped when that persona is missing) invoices existing demo deliveries: Ceylon Beverage Industries DN-DEMO-1 and DN-DEMO-3 (dated 20 days back, paid by a bank transfer Rs. 150,000 above the invoice: the rest stays an advance), Island Consumer Products DN-DEMO-S1 and DN-DEMO-S2 plus a freight charge line (12 days back, a Rs. 3,900 price allowance credit note on the caps, a Rs. 120,000 cheque part payment: partly paid), Lanka Fresh Dairy DN-DEMO-S3 and DN-DEMO-S4 (tax-exempt, the 300 returned bottles deducted; 40 days back, overdue 1–30 days) and Serendib Foods DN-DEMO-2 (75 days back, overdue 31–60 days) plus a draft for DN-DEMO-4; backdated invoices say so in their notes and move to the first open day when a closed period covers the date; the other demo deliveries stay ready to invoice; the earlier seeds' production commands record their work-center status changes like any other command. A feature that needs
demo data adds its own runner, ordered after the base seed and idempotent (it also runs against an existing
`.local/postgres` demo database on the next start):

```java
@Component
@Order(DemoSeed.ORDER + 40) // after the base seed; use your migration number x 10
class InventoryDemoSeed implements ApplicationRunner {
    private final Store s;
    private final AdjustmentService adjustments;
    private final boolean demo;

    InventoryDemoSeed(Store s, AdjustmentService adjustments, @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.adjustments = adjustments;
        this.demo = demo;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!demo) return;
        if (!s.list("SELECT 1 FROM stock_adjustments WHERE tenant_id=? LIMIT 1", DemoPersonas.TENANT).isEmpty())
            return; // already seeded
        adjustments.adjust(DemoPersonas.WAREHOUSE, new InventoryCommands.Adjust("opening-hdpe", ...), "demo-v4-adjust-1");
    }
}
```

Create demo records through the public service commands as `DemoPersonas` (so permissions, approvals, ledger, journal
and audit are real), use fixed `Idempotency-Key`s (`demo-v<N>-…`), keep all data fictional, and never seed outside
`app.demo=true`.

`tax.StatutoryDemoSeed` (`ORDER + 410`) creates an idempotent fictional supplier, withholding profile,
invoice and approved payment. It uses the prior month end when available and seeds within an open
accounting period. The statutory version remains available for a manual review and apply in Taxes.

`operator.ProvisioningDemoSeed` (`ORDER + 420`) adds the fictional platform operator, two editable
plans and a separate manufacturing trial workspace. The demo aliases are `platform` and `trial`. V97: the trial
administrator has no password; the seed withdraws its activation link and clears the forced password change, so only
the persona switch opens it.

`dunning.DunningDemoSeed` (`ORDER + 470`, own transaction, keys `demo-v47-…`, skipped without the accountant persona)
issues one dunning run as the accountant as of the day it runs to every customer due (the overdue Lanka Fresh Dairy
invoice gets the second notice, the older Serendib Foods invoice the final notice, which puts Serendib on credit
hold), then opens a dispute on the first Island Consumer Products invoice and blocks Ceylon Beverage Industries for 60
days. The default levels come from the migration and the tenant trigger.

`costing.CostingDemoSeed` (`ORDER + 510`, two transactions, keys `demo-v51-std-…` and `demo-v51-mo-…`) sets work-center standard rates and overhead (BM-01/BM-02 Rs. 1,200/h + Rs. 150/h, PK-01 Rs. 600/h + 20 %, IM-01/IM-02 at their hourly cost + Rs. 200/h), approves standard prices for the resins, colour, cartons and labels (entered, from the last purchase or the average cost; a little off the actual prices) and standards for FG-001, FG-003, SF-001 and FG-101 (rolled up over the preform's own standard), effective from before the oldest demo order, as the accountant (the administrator without that persona), and drafts an FG-002 standard awaiting approval; then runs one SF-001 preform order through its routing on a free injection moulder with logged setup (75 min, standard 60) and run time whose time-log start and end are set directly (historical demo observation), so the closed FG-001 orders and the timed order show favourable and unfavourable price, usage, yield, lot-size, rate and efficiency variances.

`workforce.WorkforceDemoSeed` (`ORDER + 520`, own transactions, keys `demo-v52-…`, fictional people only) adds the HR
persona *demo.hr* (Anjali Gunawardena), employee records for the demo users (Kasun Silva E-010 with a phone number)
and five fictional staff (E-011 to E-015), skills, grade rates (OP1 550, OP2 650, SUP 900, MGR 1400) and Kasun's own
rate history, last week's roster on BM-01 (day and evening), IM-01 and PK-01 copied to this and next week with Sunil
Rathnayake off on this Friday (one crew gap on PK-01), last week's attendance (Kasun with overtime) and timesheets
(Kasun's submitted and awaiting approval, the others approved by the planner), an approved casual leave day and
Kasun's pending annual leave request for next Thursday and Friday morning.

`industry.IndustryDemoSeed` (`ORDER + 530`, own transaction, key `demo-v53-plastics-1`, skipped once a `demo-v53-…`
key exists) applies part of the Plastics and packaging package 1.0.0 as the demo administrator through
`IndustryPackageService#apply`: units, categories, template items, scrap reason codes, quality plans and four draft
BOMs. Work centers, routings, maintenance plans, chart accounts and approval policies stay previewable, so the base
demo's machines, chart and policies are unchanged.

### 10. Tests

Extend `lk.dexlanka.erp.IntegrationTestBase` (in `src/test/java`). Put the class in your feature's package
(`lk.dexlanka.erp.inventory.InventoryAdjustmentTest`) to reach package-private code.

```java
class InventoryAdjustmentTest extends IntegrationTestBase {
    @Autowired AdjustmentService adjustments;

    @Test
    void adjustmentPostsLedgerJournalAndAudit() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        var warehouse = createUser(tenant.id(), "WAREHOUSE");
        String item = id();
        update("INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,'RM','Resin','RAW_MATERIAL','kg',10,0)",
                item, tenant.id());
        String lot = openingStock(admin, item, tenant.rawWarehouse(), "10", "10");

        command(warehouse, "/api/inventory/adjustments", new InventoryCommands.Adjust(lot, bd("-2"), "Count"))
                .andExpect(status().isOk());
        assertThat(decimal("SELECT quantity FROM stock_balances WHERE tenant_id=? AND lot_id=?", tenant.id(), lot))
                .isEqualByComparingTo("8");
    }
}
```

What the base provides:

- The Spring context on a real embedded PostgreSQL (`test` profile, migrations applied, no demo data). All test classes
  share one cached context and **one database**: always create your own tenant (`createTenant()`), scope every
  assertion by tenant, and never assert global row counts. Do not add `@SpringBootTest` properties, profiles or
  `@MockBean`s in a subclass — that starts a second context and a second PostgreSQL.
- Fixtures: `createTenant()` (plant + RAW + FINISHED warehouse), `createUser(tenant, role)` (direct service calls or
  `as(actor)`), `createUser(tenant, role, password)` + `login(email, password)` (real form login, returns the session),
  `openingStock(admin, item, warehouse, qty, unitCost)`.
- HTTP: `command(actor, path, body[, idempotencyKey])` posts JSON with CSRF and an `Idempotency-Key`;
  `command(session, path, body)`; `query(actor, path)`; `commandRequest(...)` to customize; `json(result)` to read a
  JSON object response; `toJson(value)`.
- Database: `update`, `row`, `rows`, `count`, `decimal`; `s` is the `Store` for posting primitives.
- MB-1c: the application connects as the runtime role under row-level security. `db()` (and `update`, `row`, `count` …)
  uses a test-only `BYPASSRLS` fixture role outside a transaction, so fixtures and assertions see every workspace;
  inside an active transaction it uses the application connection. `s.db()` is always the application connection and
  sees only the current workspace. Calling a service directly with a workspace id and no `Actor`? Wrap it in
  `TenantContext.call(tenant, …)`; a test class that works in one workspace only (the demo seed tests) can put
  `@InWorkspace(DemoPersonas.TENANT)` on the class instead. `owner()` and `superuser()` exist for catalogue tests.
- V17: the `test` profile (`src/test/resources/application-test.yml`) ships a fixed `app.mfa.encryption-key` and sets
  `app.mfa.required-for-admins: false`, so administrators created by `createUser` sign in without two-step sign-in;
  `platform.MfaTest` switches the rule on for its own cases with `MfaPolicy.requiredForAdmins(true)` and resets it
  afterwards, and moves time with `MfaService.clock(...)` / `MfaAttemptLimit.clock(...)`.
- V114: the database holds exactly one platform operator, so tests never insert one. `platform.OperatorFixture.operator(
  s.db(), passwordHash)` resets the one operator (creating it on first use) and `OperatorFixture.session(s.db(), op)`
  opens a verified console session with a fresh step-up (`sessionWithoutStepUp` without). Time moves with
  `OperatorSessions.clock(...)` and `OperatorStepUp.clock(...)`; `OperatorAccess.configure(host, networks)` turns the
  host and network gate on for a test (reset it to `("", "")` afterwards).

Cover for every command: the happy path with its ledger/journal/audit effects, role denial (403), another tenant's
record (404), each `require` rule (409), the idempotent replay and key reuse with a different body, and rollback of
partial work on failure.

Opt-in load evidence, skipped in the normal suite: `-Dtest=ProductImportLoadTest -Derp.importLoad=true` (10,000-row
import) and `-Dtest=TenantLockBenchmarkTest -Derp.lockBenchmark=true` (MB-27e: what the workspace lock costs under
concurrent writes; method, numbers and decision in `docs/operations/LOCK_BENCHMARK.md`). Every statement inside
`once` runs while all other commands of the workspace wait, so keep that work short and split long batch work into
bounded transactions.

### Ledger reasons and journal accounts added by features

| Feature | Stock ledger `reason` | Journal accounts |
|---|---|---|
| V11 maintenance | `MAINTENANCE_ISSUE` (spare parts to a work order, FIFO from released lots), `MAINTENANCE_RETURN` (unused parts back into the issuing lot at the issue's unit value) | `MAINTENANCE_EXPENSE` (Dr on issue, Cr on return, against the item's inventory account: `FG_INVENTORY` for finished goods, otherwise `RAW_INVENTORY`); `MAINTENANCE_LABOUR_CLEARING` (Cr on labour at the tenant labour rate, Dr when hours are reversed) |
| V24 general ledger | — | Every account code is an account of the tenant's chart (`gl_accounts`). **System accounts** (the posting code uses them; never deactivated, recoded or retyped): `RAW_INVENTORY`, `WIP`, `REWORK_WIP`, `FG_INVENTORY`, `ACCOUNTS_RECEIVABLE` (ASSET); `ACCOUNTS_PAYABLE`, `GRNI`, `CONVERSION_CLEARING`, `MAINTENANCE_LABOUR_CLEARING` (LIABILITY); `OPENING_EQUITY` (EQUITY); `SALES_REVENUE` (INCOME); `COST_OF_GOODS_SOLD`, `SCRAP_EXPENSE`, `QUALITY_LOSS`, `INVENTORY_ADJUSTMENT`, `PURCHASE_PRICE_VARIANCE`, `MAINTENANCE_EXPENSE` (EXPENSE). **Reserved for Phase 4** (system as well): `BANK`, `CASH`, `INPUT_TAX`, `SUPPLIER_ADVANCES` (ASSET); `OUTPUT_TAX`, `CUSTOMER_ADVANCES` (LIABILITY); `RETAINED_EARNINGS` (EQUITY); `SALES_RETURNS` (INCOME, contra: normal debit); `ROUNDING` (EXPENSE). Headers (not system): `ASSETS` › `INVENTORIES`, `LIABILITIES` › `COST_CLEARING`, `EQUITY`, `INCOME`, `EXPENSES`. A new posting code must first be added to every tenant's chart by a migration (as a system account, and to `seed_chart_of_accounts` for new tenants), or the deferred foreign key refuses the commit. Manual journals post source MANUAL, reversals source REVERSAL (same reference as the reversed entry). |
| V26 receivables | — (dispatch and customer returns keep their V3 postings) | No new account. Source SYSTEM, dated on the document date, reference = document number. **Invoice** `INV-…`: Dr `ACCOUNTS_RECEIVABLE` (gross − the net already posted on dispatch) / Cr the tax code's output account (normally `OUTPUT_TAX`), Cr each charge line's INCOME account, Cr `SALES_REVENUE` for the invoiced net of the delivery lines minus their dispatched net (debited when negative; with tax-inclusive prices this moves the tax out of revenue). **Credit note** `CN-…`: allowance Dr `SALES_RETURNS` (delivery lines) or the charge's income account, Dr output tax / Cr `ACCOUNTS_RECEIVABLE` (gross); return-linked Dr output tax and `SALES_REVENUE` for the invoiced minus the returned net (credited when negative) / Cr `ACCOUNTS_RECEIVABLE`. **Receipt** `RCT-…`: Dr the settlement account (`BANK` by default; any active postable ASSET account except receivables) / Cr `ACCOUNTS_RECEIVABLE` (allocated) and `CUSTOMER_ADVANCES` (rest); advance applied: Dr `CUSTOMER_ADVANCES` / Cr `ACCOUNTS_RECEIVABLE`; reversal: Dr `ACCOUNTS_RECEIVABLE` (allocated) and `CUSTOMER_ADVANCES` (unapplied) / Cr the settlement account. Tax register source types `CUSTOMER_INVOICE` and `CUSTOMER_CREDIT_NOTE` (negative). |
| V27 payables | — (supplier returns keep `SUPPLIER_RETURN`) | No new account. Invoice input tax: Dr the tax code's input account (`INPUT_TAX`) / Cr `ACCOUNTS_PAYABLE` when the supplier is tax-registered, otherwise Dr the cost account (`PURCHASE_PRICE_VARIANCE` for a matched invoice, the line's expense account otherwise); expense invoices Dr the expense accounts / Cr `ACCOUNTS_PAYABLE`; allowance debit notes Dr `ACCOUNTS_PAYABLE` / Cr the cost account and `INPUT_TAX`; payments Dr `ACCOUNTS_PAYABLE` (allocated) + Dr `SUPPLIER_ADVANCES` (rest) / Cr the settlement account (`BANK`, `CASH` or another active postable asset account) on the payment date; an advance applied later Dr `ACCOUNTS_PAYABLE` / Cr `SUPPLIER_ADVANCES`; a reversal the opposite on the reversal day. References: the supplier invoice number (matched), `SINV-…`, `DN-…`, `PAY-…` |
| V46 receivables settlement | — | A customer refund debits `CUSTOMER_ADVANCES` and credits the settlement asset. An invoice write-off debits `BAD_DEBT_EXPENSE` and credits `ACCOUNTS_RECEIVABLE`. Reversals post the opposite entries. |
| V47 dunning | — | None: dunning posts nothing (no interest or fees); runs, letters and holds are records outside the ledger. |
| V48 payables settlement | — | New system accounts `PAYABLES_WRITE_OFF_INCOME` (INCOME, under `INCOME`) and `SUPPLIER_ADVANCE_LOSS` (EXPENSE, under `EXPENSES`). **Refund** `SRF-…` on the refund date: Dr the settlement account (`BANK` by default; any active postable ASSET account) / Cr `SUPPLIER_ADVANCES` (of an advance) or `ACCOUNTS_PAYABLE` (of a debit note's rest while the supplier owes us). **Write-off** `SWO-…` on the write-off date: invoice remainder Dr `ACCOUNTS_PAYABLE` / Cr `PAYABLES_WRITE_OFF_INCOME` (the input tax and tax register are not changed; `PURCHASE_PRICE_VARIANCE` is deliberately not used so purchase costing stays untouched); unused advance Dr `SUPPLIER_ADVANCE_LOSS` / Cr `SUPPLIER_ADVANCES`. Reversals post the opposite entry on the reversal day. `accounting.PeriodCloseQuery`'s AP reconciliation and open-advance checks count the new allocation types. |
| V80 bank reconciliation | — | New system accounts `BANK_CHARGES` (EXPENSE, under `EXPENSES`) and `INTEREST_INCOME` (INCOME, under `INCOME`). A journal from a statement line is an ordinary manual journal (`MANUAL_JOURNAL` approval policy, posting date default the statement date, open period): bank charge Dr `BANK_CHARGES` / Cr the bank account; interest Dr the bank account / Cr `INTEREST_INCOME`; other: the chosen account against the bank account. Matching and reconciliation post nothing. |
| V81 standard costs and variances | — | None: variances are a read model; actual costing (`MATERIAL_ISSUE`, WIP, finished goods and scrap allocation) is unchanged and nothing is posted to variance accounts. |
| V84 point of sale | `POS_SALE` (issue from RELEASED lots off recall hold, first expiring first, then oldest; never below zero, never reserved stock), `POS_RETURN` (back into the issued lots at their issue cost, or a new QUARANTINE lot with a RETURN inspection; without a receipt at the item's standard cost) | New system accounts `POS_CASH` (ASSET, cash in tills), `CARD_CLEARING` (ASSET) and `CASH_OVER_SHORT` (EXPENSE). One SYSTEM entry per document, dated the session's business date (a closed period refuses it), reference = the document number. **Session open**: Dr `POS_CASH` / Cr the float source (`CASH` by default). **Cash in**: Dr `POS_CASH` / Cr the chosen cash account; **cash out**: the reverse; no-sale posts nothing. **Sale** `<prefix>-000001`: Dr each tender's account (cash net of change to `POS_CASH`, card and bank to their clearing account, on account to `ACCOUNTS_RECEIVABLE`, store credit to `CUSTOMER_ADVANCES`) / Cr each line's income account (`SALES_REVENUE`, a charge's own account) for the net and the tax code's output account for the tax; Dr `COST_OF_GOODS_SOLD` / Cr `FG_INVENTORY` or `RAW_INVENTORY` at the issued lots' value. On account and store credit also create a posted receivables invoice pointing at the same entry (store credit applies the customer's advances oldest first). **Return** `<prefix>-R000001`: Dr `SALES_RETURNS` (charges: their income account) and the output tax / Cr the refunds (`POS_CASH`, the original card or bank clearing account, `ACCOUNTS_RECEIVABLE` for the part applied to the open invoice and `CUSTOMER_ADVANCES` for the rest or for store credit); Dr inventory / Cr `COST_OF_GOODS_SOLD` for restocked goods. **Post-void**: the sale's entry reversed exactly (income accounts, tenders, lots). **Close**: Dr the cash destination the counted cash, Dr (short) or Cr (over) `CASH_OVER_SHORT`, Cr `POS_CASH` the expected cash. |
| V118 bank-transfer verification | — | New system account `POS_TRANSFER_CLEARING` (ASSET). A BANK method with verification on posts its tenders to it (the V84 sale entry, unchanged) and each tender opens a PENDING transfer. **Verify** (dated the verification day, reference = the transfer number `<receipt>-T<line>`): Dr the bank account's ledger account the statement amount / Cr `POS_TRANSFER_CLEARING` the transfer amount, a difference within the tolerance to the loss account (`CASH_OVER_SHORT` by default); the statement line is matched to that bank debit. **Reject** and **expire**: Dr the loss account / Cr `POS_TRANSFER_CLEARING`. A whole refund of a pending transfer (return or post-void) credits `POS_TRANSFER_CLEARING` through the V84 return entry. |
| V125 record bake | `BAKE_CONSUMPTION` (ingredients issued from released, unexpired, recall-free lots, the bake warehouse first, then earliest expiry, then oldest; the whole bake is refused when any ingredient is short), `BAKE_OUTPUT` (a new lot `BK-…`, source `BAKE`, RELEASED, expiry = the last day it sells: bake day + the recipe's shelf life − 1, the bake day counting as the first, unit cost = ingredients used ÷ quantity) | No new account. One journal per ingredient account, reference = the plan number: Dr `FG_INVENTORY` (finished goods; `RAW_INVENTORY` for semi-finished, `COST_OF_GOODS_SOLD` for a non-stocked product) / Cr the ingredient's inventory account. Production orders from a plan (Manufacturing) post nothing until the orders run. |
| V127 payments | — | New system accounts `ONLINE_PAYMENT_CLEARING` (ASSET, under `ASSETS`) and `PAYMENT_PROVIDER_FEES` (EXPENSE, under `EXPENSES`). A PayHere payment posts only when the provider confirms it (`SUCCEEDED`): a customer receipt (`receivables.OnlineReceipts`, reference `PayHere <payment id>`) Dr `ONLINE_PAYMENT_CLEARING` / Cr `ACCOUNTS_RECEIVABLE` (the invoice) or `CUSTOMER_ADVANCES` (a deposit, which becomes the order's advance; money for an order closed meanwhile stays as the customer's credit). **Payout** `PPO-…` on the payout date: Dr the bank account (net), Dr `PAYMENT_PROVIDER_FEES` (gross − net) / Cr `ONLINE_PAYMENT_CLEARING` (gross). A **refund** recorded after the PayHere portal reverses the invoice receipt or refunds the deposit's advance through the V46 refund, crediting `ONLINE_PAYMENT_CLEARING`. LankaQR at the till posts as a V118 bank transfer; card batches post nothing (MB-27f compares them). |
| V128 leftovers | `WASTE` (a lot's free stock written off at its balance average, reference = the record number `WS-…`; a MARKDOWN or KEEP carry-over posts nothing and moves the lot's `expiry_date` to its new last day) | New system account `WASTE_EXPENSE` (EXPENSE, under `EXPENSES`). One journal per inventory account, reference = the record number: Dr `WASTE_EXPENSE` / Cr `FG_INVENTORY` or `RAW_INVENTORY`. An imported waste book (`WSH-…`) and till markdowns post nothing of their own (a markdown is part of the sale's line discount). |
| V132 branch transfers | `BRANCH_DISPATCH` (out of the sender, released unexpired recall-free lots first expiring first) and `BRANCH_IN_TRANSIT` (into new lots in the receiver's in-transit warehouse at the same cost, made and expiry dates) at dispatch; at receipt `BRANCH_TRANSIT_OUT` and `BRANCH_RECEIPT` for the good quantity, `BRANCH_SHORT` and `BRANCH_DAMAGED` for the rest; reference = the transfer number `BT-…` | New system account `TRANSFER_LOSS` (EXPENSE). Dispatch and the good quantity post nothing (stock stays at cost, no profit between branches of one company). The loss at lot cost: one journal Dr `TRANSFER_LOSS` (journal line `branch_id` = the receiving branch) / Cr `FG_INVENTORY` or `RAW_INVENTORY`. Wholesale deliveries post as V7 sales deliveries; their invoice as a V26 customer invoice. |

## Error responses (current behaviour)

| Cause | Status | Body |
|---|---|---|
| `Store.require(false, msg)` | 409 | `application/problem+json`, message in `detail` |
| `Store.one(...)` finds nothing | 404 | `application/problem+json`, `detail: "Record not found in your organization"` |
| Bean Validation failure / malformed JSON / missing header | 400 | `application/problem+json` (`detail` is generic) |
| `Actor.allow(...)` denied | 403 | `{"message":"Your role cannot perform this action"}` |
| Missing/expired CSRF token | 403 | `{"message":"Access denied or session token expired. Refresh and try again."}` |
| Temporary password not yet replaced (`SessionGuard`) | 403 | `{"message":"Change your temporary password to continue","code":"PASSWORD_CHANGE_REQUIRED"}` |
| Two-step sign-in code still due (`SessionGuard`, V17) | 403 | `{"message":"Enter the code from your authenticator app to finish signing in","code":"MFA_REQUIRED"}` |
| Administrator without two-step sign-in (`SessionGuard`, V17) | 403 | `{"message":"Set up two-step sign-in to continue","code":"MFA_SETUP_REQUIRED"}` |
| Business write while the licence makes the workspace read-only (`licensing.LicenceEnforcement`, V36) | 403 | `{"message":"Read-only: … Your data is safe and can still be viewed and exported. …","code":"LICENCE_READ_ONLY","state":"EXPIRED"}` |
| Rejected licence file (`POST /api/licence`, V36) | 422 (413 over 256 KB) | `{"message","code"}` with a `LICENCE_…` code |
| Not signed in, account deactivated or session revoked | 401 | `{"message":"Please sign in"}` |
| Too many sign-in attempts (`LoginRateLimit`, per address) | 429 | `{"message":"Too many sign-in attempts. Try again in one minute."}` (EP-1b: the address behind a trusted proxy, `TrustedProxies`) |
| Account locked after repeated failed sign-ins (`SignInProtection`, per account, EP-1b) | 429 | `{"message":"Too many failed sign-ins for this account. Try again in N minutes.","code":"ACCOUNT_LOCKED"}` and `Retry-After` |
| Any other unexpected exception (`ApiErrors.unexpected`, EP-1b) | 500 | `application/problem+json`, generic `detail`; logged at ERROR with the stack trace |
| Too many wrong current passwords (`PasswordAttemptLimit`, per account, V9) | 429 | `application/problem+json`, `detail` "Too many incorrect current passwords. Try again in N minutes." |
| Too many wrong two-step sign-in codes (`MfaAttemptLimit`, per account, V17) | 429 | `application/problem+json`, `detail` "Too many incorrect codes. Try again in N minutes." |
| Unusable activation link (`AccountActivation`, V97) | 400 | `application/problem+json`, `code` `ACTIVATION_INVALID`, the same `detail` for every reason |
| Too many invalid activation links (`ActivationAttemptLimit`, per client address, V97) | 429 | `application/problem+json`, `detail` "Too many invalid activation links. Try again in N minutes." and `Retry-After`; only for a link that is not usable, from an address that has reached the limit; a valid, eligible link is never refused by it |
| User or workspace over its request limit (`RequestRateLimit` before `SessionGuard` + `operations.WorkspaceRateLimit`, per user, then per workspace, or per session; in memory, MB-14a) | 429 | `application/problem+json`, `code` `USER_RATE_LIMITED` (the user's or session's own bucket) or `WORKSPACE_RATE_LIMITED`, `detail` and `message`, `requestId`, and `Retry-After` |
| Too many activation requests (`ActivationRateLimit`, per client address, in memory, V97) | 429 | `application/problem+json`, `detail` and `message` "Too many activation requests. Try again in a minute." and `Retry-After`; nothing is read or written |
| Database trigger `RAISE EXCEPTION` (SQLSTATE P0001) | 409 | `application/problem+json`, the trigger's message in `detail` |
| Repeated bank transfer reference or cheque number (V98 reference indexes) | 409 | `application/problem+json`, `code` `DUPLICATE_REFERENCE`, `field` `reference`, `detail` naming the rule |
| Constraint violation or `check_violation` trigger | 409 | `{"message":"This transaction violates a record, quantity or accounting constraint. …"}` |
| Other database failure | 500 | `application/problem+json`, generic `detail` (no SQL) |

Spring Boot's problem-details handler (`spring.mvc.problemdetails.enabled=true`) answers `ResponseStatusException` and
validation errors before `platform.ApiErrors`; the web client shows `message`, falling back to `detail`. Keep a single
`@RestControllerAdvice`.

EP-1b: `platform.RequestCorrelation` (the first filter) gives every request an id. It keeps a valid inbound
`X-Request-Id` or generates a UUID, returns it in the `X-Request-Id` header and puts it in the logging context: every
log line of the request carries `[id]`. `ApiErrors` adds it to every ProblemDetail as `requestId` and logs every 5xx once at ERROR
with the cause. Do not log a 5xx yourself, and never put SQL or internals in a `detail`. The client address for limits
and audit is `RequestCorrelation.clientAddress(request)`. Read it from there, never from `X-Forwarded-For` directly.
`TRUSTED_PROXIES` (comma-separated addresses or CIDR ranges; default loopback) lists the proxies whose
`X-Forwarded-For` is believed.

### Observability endpoints (MB-14a)

The contract is in `docs/api/API.md`, "Production operations (MB-14a)"; the hosting side (compose healthchecks, log
shipping, alerts) is in `docs/deployment/OPERATIONS.md`. In short:

| Path | Access | Purpose |
|---|---|---|
| `GET /api/health` | open | unchanged V1 check (`{"status":"UP"}`), for existing monitors |
| `GET /api/health/live` | open | liveness, no database |
| `GET /api/health/ready` | open | readiness: database within `APP_READINESS_TIMEOUT` (2 s), migrations at this build's version, `APP_READINESS_MIN_FREE_DISK_MB` (512) free on `APP_READINESS_DISK_PATHS`; 503 when a check is `DOWN` (or `CHECKING` before the first probe); served from a probe thread's last result (3 s cache), never waiting more than 100 ms |
| `GET /api/version` | signed in | `{version}`; administrators and platform operators also get `commit` and `buildTime` (never in the hosted demo), from `META-INF/build-info.properties`; pass `-Dgit.commit=<sha>` to the Maven build or `APP_BUILD_COMMIT` at run time |
| `GET /api/operator/metrics` | verified platform operators | in-memory, per-process metrics: per-workspace request counts and latency buckets, errors, throttling, HikariCP pool, readiness details with disk space, job queue depth, outbox backlog, JVM |

Rules for new code:

- `RequestCorrelation` puts `requestId` and `route` into the logging context (an inbound `X-Request-Id` only from a
  trusted proxy) and `WorkspaceRequestContext` (right after `SessionGuard` in the security chain) adds `tenantId` and
  `userId`. Work on another thread opens its own context with
  `try (var context = LogContext.open(id, tenant, null, "KIND"))`, as `BackgroundJobRunner` (`job-<id>-<attempt>`) and
  `OutboxRelay` (`outbox-<uuid>`) do. Never put a secret, token, email address or request body into it or into a log
  line; the route has no query string.
- `APP_LOG_FORMAT=json` (default in the `staging` profile) gives one ECS JSON object per line with those keys as
  fields; text is the default for local runs, the demo and the tests.
- The request limit (`app.operations.rate-limit.*`: per user 600 a minute, burst 200, checked first; per workspace 3000,
  burst 600; sessions still finishing sign-in, and every hosted-demo session, on their own; off in the test profile)
  runs in `RequestRateLimit`, just before `SessionGuard`, so a throttled principal costs no revalidation query. It never
  applies to health probes, `/api/auth/**`, signed-out requests or platform operators. `WorkspaceRateLimitTest`
  switches it on for itself; a test that sends many requests from one workspace needs nothing.
- Readiness checks run on a probe thread (`Readiness`): a new check must not block a request thread either; the test
  profile sets `min-free-disk-mb: 1` and `answer-wait: 2s`, so the suite neither needs 512 MB free nor sees `CHECKING`.
- New health probes go under `/api/health/` so they stay unlimited and uncounted (`RequestCorrelation.isHealthProbe`).
- Secrets are explicit `${NAME:default}` placeholders in `application.yml`, so an environment variable or a config-tree
  file of that name (`SPRING_CONFIG_IMPORT=configtree:/run/secrets/`) fills them; a new secret follows the same shape.


### V28 financial statements and period close

`accounting.StatementsQuery` reuses the account ledger for the cash book and computes dated financial statements from
journal postings. `StatementsController` serves `/accounting/statements/{profit-and-loss,balance-sheet,cash-accounts,cash-book}`
and the three report exports. `PeriodCloseQuery`, `PeriodCloseService` and `PeriodCloseController` serve
`/accounting/close/**`. The close command locks the tenant through `Store.once`, recomputes its eligibility and
commits the existing period close and immutable checklist record together. State key `period_close` uses order 3800.
`PeriodCloseDemoSeed` runs at `DemoSeed.ORDER + 280` and exercises the checklist using fictional journal and sign-off data.

EP-1c (V69): `admin.PeriodService.close` asks `admin.PeriodCloseGuard` (an interface; `accounting.PeriodCloseOverrides`
implements it and is looked up through an `ObjectProvider`, so `admin` does not depend on `accounting`) before it
writes. The guard recomputes the checklist inside the close command and refuses while a BLOCKING check other than the
period order fails, unless an APPROVED `period_close_overrides` row covers every failing code; it then marks the row
USED. The checklist close waives the covered checks in its own reasons and stores `period_closings.override_id`.


### V29 finance integration

`TaxAdminService` validates new and changed tax-account selections against the active posting accounts of the
tenant. V29 adds tenant-composite foreign keys on both tax account codes. The data model describes remediation for
legacy references. ADMIN and FINANCE may manage tax configuration and use the tax reports. `PeriodService` reports
journal activity by posting date. The Posted journal UI uses the existing `postedFrom` and `postedTo` filters.

### Phase 5 analytics and forecasting

`analytics.OperationsAnalyticsController` serves bounded counts of tenant sales, production, deliveries
and inspections. V30 adds delivery and inspection window indexes. `forecasting.ForecastController`
serves per-item shipment history and a holdout-tested baseline forecast. Both authorize ADMIN or
PLANNER. No state sections or demo seeds are needed. See `docs/api/API.md` for source and date semantics.


### V33 local telemetry

`telemetry.TelemetryController` provides ADMIN-only preview, import and keyset-paged observation history.
Import normalizes timestamps to UTC microseconds and uses `Store.once` before checking existing events.
The V33 migration records each observation with tenant, work center and administrator references.
A batch with new rows records `TELEMETRY_OBSERVATIONS_IMPORTED`. The adapter has no state section or seed.


### V35 local server, backups and restore drills

Backups, restores, drills and upgrades run outside the API, from the Windows scripts in `deploy/windows`, which call
`backup.ServerTool` from the application jar
(`java -cp erp-api.jar -Dloader.main=lk.dexlanka.erp.backup.ServerTool org.springframework.boot.loader.launch.PropertiesLauncher <command> …`;
one JSON result line on standard output, exit 0/1/2). The API only reads the status file they write
(`app.backup.status-file`) for `GET /api/admin/backups` and the `backups` state key; V35 adds no migration and no demo
seed (`DemoSeed.ORDER + 350` stays free; `app.demo=true` shows `DemoBackupStatus`, a labelled sample).

- **Production configuration** (normal profile only): `application.yml` imports
  `optional:file:${DEXLANKA_CONFIG:C:/ProgramData/DexLankaERP/config/dexlanka.json}[.yaml]` (JSON read by the YAML loader),
  which itself imports the secrets folder `keys\api\` as a config tree (`spring.datasource.password`,
  `app.mfa.encryption-key`, `app.bootstrap-password`). The `demo` and `test` profiles never read it
  (`ProductionConfigTest`). Template: `deploy/windows/templates/dexlanka.json`.
- **Database roles**: the API connects as the runtime role (`dexlanka_app`: data read/write only) with Flyway disabled;
  migrations run as the schema owner through `ServerTool migrate` (`Update-ErpServer.ps1`). Docker and the hosted stack
  (MB-1b) do the same with a one-shot `migrate` service (`lk.dexlanka.erp.deploy.SchemaMigrate` plus the
  `db/callback` grants), and the integration tests run as the runtime role (`TestDatabase`). A new
  migration must therefore be applied by the upgrade script before the API starts, and `sql/grants.sql` re-grants new
  tables to the runtime role (default privileges cover tables the owner creates).
- **Settings**: `app.backup.status-file` (`BACKUP_STATUS_FILE`, default `C:/ProgramData/DexLankaERP/status/backup-status.json`),
  `app.backup.max-age-hours` (48), `app.backup.drill-max-age-days` (90). The test profile sets an empty status file.
- **Tests** (`lk.dexlanka.erp.backup`): `BackupCryptoTest`, `BackupFilesTest`, `RetentionTest`, `BackupStatusTest` and
  `ServerToolTest` need no Spring context; `BackupEndpointTest` points `BackupMonitor` at its own status files with the
  package-private `statusFile(…)`, `clock(…)` and `zone(…)` hooks and resets them afterwards; `WindowsScriptsTest`
  parses every script with the Windows PowerShell 5.1 parser (skipped off Windows); `ProductionConfigTest` boots a bare
  environment with the real `application.yml`.
