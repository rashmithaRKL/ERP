# Durable roadmap

Status language: **verified** means executed evidence exists; **implemented** means source exists with remaining validation; **planned** means not available. This release is the foundation, the Phase 1 commercial core and the Phase 2 advanced factory operations, plus the first Phase 3 features (V17 two-step sign-in, V35 local server with encrypted backups and restore drills, V36 licensing, V37 site and warehouse access, V43 LAN write queue, V44 Windows installer and V45 integration) and the Phase 4–5 work listed below. Every planned feature slot up to V48 is on `main`; what remains is mostly validation with the pilot plant, clean-host installer acceptance and the release blockers below.

| Milestone | State | Acceptance still required |
|---|---|---|
| Phase 0 architecture, schema, security boundaries, API and local runtime | Implemented | External architecture/security review, target environment sign-off |
| Phase 1 first manufacturing lifecycle | Implemented, integration-tested | Pilot operator acceptance and reconciliation on customer scenarios |
| Phase 1 wider commercial core | Implemented, integration-tested (V3–V9, November 2026) | Pilot acceptance with real operators and data; remaining gaps: supplier invoices in purchase units, warehouse-level permissions (customer credit notes and cash receipts arrive with Phase 4 receivables, V26) (finite capacity is delivered by Phase 2, V13; see `docs/VERIFICATION.md`) |
| Phase 2 advanced factory operations | Implemented, integration-tested (V10–V16, November 2026) | Delivered: versioned routings, shift calendars and skills with operation tracking (V10), maintenance and downtime (V11), quality plans, NCR/dispositions/rework/CAPA (V12), finite-capacity scheduling (V13), genealogy explorer and recalls (V14), OEE and utilization from records (V15), integration (V16: one attention model, URL-driven tabs, complete work-center status history, MTBF on shift working time, shop-floor counts for orders without a routing, a tested role access matrix, the stale-schedule hint). Still required: pilot acceptance with real operators and plant data (routing time standards, calendars and skills; maintenance labour rates and spare parts; planners reviewing scheduler results; time-logging discipline behind OEE; a recall drill with customers). Remaining gaps: no automatic re-scheduling (only an out-of-date hint), no sequence-dependent setups or crew/material constraints in scheduling, no machine telemetry or automatic counts, recall containment skips a lot that is already under another open NCR (it stays as that NCR left it), rework is not routed (see `docs/VERIFICATION.md`) |
| Phase 3 offline commercial deployment | V17, V35 and V36 implemented, integration-tested (two-step sign-in, November 2026; local server with encrypted backups and licensing, December 2026; V35 restore drill verified on a throwaway PostgreSQL 17.5 cluster), V37, V43, V44 and V45 implemented and merged onto `main` (site and warehouse access, LAN write queue, unsigned Windows installer, integration; December 2026) | Delivered: two-step sign-in with authenticator apps and recovery codes, required for administrators (V17; `platform.MfaTest`, `TotpTest`); licensing (V36): signed per-site licence files (Ed25519 over canonical JSON, rotatable embedded vendor keys), user limits, 14-day grace, read-only-but-exportable expiry, first-run evaluation, clock-rollback protection and optional signed online validation (`licensing.*Test`). Licensing still needs: the vendor's production signing key (created offline, public half added to `vendor-keys.json`) and a vendor licensing service implementing `.openapi/licensing-server.json`, a licence-issuing procedure, and pilot validation of the read-only experience. Local server (V35, `deploy/windows`, `backup.*Test`): data layout with SID-based ACLs and secret files, a hardened PostgreSQL 17 cluster (scram-sha-256 only, localhost by default, data checksums, owner / least-privilege runtime / read-only backup roles), encrypted verified backups (AES-256-GCM under the owner's RSA-OAEP public key) with retention and a SYSTEM scheduled task, restore into a new database with Flyway, row-count, ledger and API health checks, timed drills (recorded drill: RPO 28 s, RTO 15.2 s on 24 MB of demo data), scripted upgrade with a rollback copy and rollback, and the Administration → Backups status with attention items. V35 still needs: packaging by the installer (V44: bundled PostgreSQL 17 and Java 21, services under virtual accounts), an elevated end-to-end run of service registration and the SYSTEM task on a clean Windows server, offsite copies, and a pilot drill on customer-sized data. Remaining: the rest of the credential lifecycle (email recovery, MFA key rotation, passkeys), durable browser queue, single-writer partition sync, inbox deduplication, checkpoints/conflict review, signed Windows installer, restore/upgrade drills on the installed product |
| Phase 4 finance/industry/SaaS | V24–V29 implemented, integration-tested (general ledger, taxes, receivables, payables, financial statements and period close on `main`), plus V41–V42 (statutory tax, provisioning and subscriptions; merged onto `main` with V37, December 2026) and V46–V48 (customer refunds and write-offs, dunning with credit holds, supplier refunds and write-offs; merged onto `main` with V45, 5 December 2026), and V79–V83 (year-end close and annual statements, bank reconciliation, costing variance drivers, workforce and HR basics, industry starter packages; merged onto `main` on 6 December 2026) | Delivered: chart of accounts with system accounts, posting dates, manual journals with independent approval, reversals, trial balance and account ledger, FINANCE role (V24; `accounting.*Test`); tax codes with effective-dated rates, the Sri Lanka VAT template and the tax register (V25; `tax.*Test`); customer invoices from deliveries with tax posting, credit notes, cash receipts with allocation and advances, ageing and customer statements (V26; `receivables.*Test`); payables: supplier invoices in purchase units with input tax and due dates, invoices without an order, debit notes, supplier payments with allocation, advances, independent approval and reversal, payment runs, supplier ageing, open items and statements (V27; `payables.*Test`). Delivered in V28: profit and loss, balance sheet, cash book and a period-close checklist with sign-offs. Delivered in V29: FINANCE tax management, tenant-scoped tax-account constraints, and posting dates in period activity and the Posted journal. V46–V48 add customer advance refunds and invoice write-offs with approval, dunning levels, runs, letters and credit holds, and supplier refunds received and supplier balance write-offs. Remaining: pilot acceptance of those workflows, statutory scope beyond the V41 Sri Lanka templates and review schedules, billing automation and industry packages |
| Phase 5 enterprise/AI | V30–V34 implemented and integration-tested on `phase5` | Operations analytics (V30), demand forecasting with shipment provenance and four-week holdout results (V31), English–Sinhala app shell localization (V32), administrator-reviewed local telemetry imports (V33) and the V34 integration pass (shareable analytics dates and forecast filters, forecast links from products and planning, per-work-center telemetry history in the work-center drawer) are integrated. Interactive browser acceptance and live adapter scope for an approved telemetry source remain open. |

### In-app ERP assistant (V63–V65)

Ask ERP provides a chat workspace with session history, follow-up questions,
workflow steps, and source links. It looks up manufacturing orders, inventory
lots, and operations activity. Users can export answer facts to CSV, and
authorized users can review and start a cycle count from chat. An optional
OpenRouter free-model adapter explains approved evidence in plain English.
Live model explanations require workspace opt-in. See the [implementation plan](architecture/AI_ASSISTANT_PLAN.md)
and [operator setup](deployment/OPERATIONS.md#ask-erp-and-openrouter-free-models-v63).

V71 adds reports from chat: tax, financial statements, receivables, payables,
inventory, sales, purchasing, production, quality, operations and a business
overview. Each report has role-checked figures, rule-based findings, an optional AI analysis for
opted-in workspaces, and a server-rendered PDF download. See
[reports with analysis and PDF](deployment/OPERATIONS.md#reports-with-analysis-and-pdf-v71).
Tax reports for an exact month or quarter add the Sri Lanka IRD view: the VAT return
cages of form Asmt_VAT_001_E, Schedules 01, 02 and 04 as IRD upload CSV files, the SSCL
return and the 2026 due dates. The same figures are on Accounting → Taxes → IRD filing. See
[IRD filing](deployment/OPERATIONS.md#ird-filing-sri-lanka-v71).
Open: direct e-filing to the IRD portal, Schedules 03 and 05–07, scheduled or emailed reports, saved report history, charts in the PDF,
and a fiscal year that does not start in January.

### Company, site and warehouse access (V37)

V37 keeps one operational site per installation and reuses the company and site identities
already used by local licensing. Administrators manage scope by site or warehouse. Scoped
warehouse users can browse assigned stock and submit cycle counts for company-wide review.
V37 is integrated on `main` with V41–V43.

### Statutory tax (V41)

V41 adds effective-dated Sri Lanka tax versions, supplier withholding and ledger-linked schedules for finance review.

### Workspace provisioning and subscriptions (V42)

V42 adds an isolated operator console, tenant provisioning, effective-dated
plans, module and seat entitlements, and trial read-only access. Billing automation and industry
packages remain planned. V41–V42 reached `main` before the remaining Phase 3 slots, which were therefore renumbered to V43–V45 (see the slot table in `services/erp-api/README.md`).

### LAN write queue (V43)

V43 on `main` adds durable, ordered replay from the open browser workspace for
shop-floor quantity reports and cycle-count entries. Pending writes use the original account
and idempotency key.

### Windows installer (V44)

Installer source stages an x64 Java 21 runtime, PostgreSQL 17 and WinSW using verified input
checksums. The application JAR serves the web app and the API on one origin. Setup installs the
services, configures encrypted backups when a public key is supplied and upgrades through V35's
backup and rollback flow. Clean Windows acceptance and a signed release remain open.

### Phase 3 integration (V45)

After the Windows acceptance pass, exercise V43 queue recovery on the installed product,
reboot and restore drills, and the release gates for the installed upgrade path. Site-to-site
partition ownership and cloud reconciliation also remain open.

V45 adds automated coverage for MFA, subscription renewal and
warehouse access during queue replay. It also prepares unattended Windows setup and a
read-only installation check. Clean-host acceptance with real vendor inputs is still open.

### Wider Phase 4 settlement and collections (V46–V48)

Merged onto `main` on 5 December 2026, V46–V48 add customer advance refunds and invoice write-offs
(V46), dunning levels, letters and credit holds (V47), and supplier refunds and write-offs
(V48). Verify the finance workflows with the pilot team before rollout.

### Year-end, banking, costing, workforce and industry packages (V79–V83, built as V49–V53)

Merged onto `main` on 6 December 2026: fiscal years with a close checklist, an independently
approved closing journal, a database year lock, ADMIN reopen and annual statements with
comparatives (V79); bank accounts, CSV statement import, explained auto-match suggestions and
reconciliations with locks (V80); standard cost versions from approved BOMs and routings with
order-level variance drivers (V81); employees, rosters, attendance, timesheets, leave, labour
rates and a payroll-preparation export with a new HR role (V82); and versioned plastics/packaging
and food-and-beverage starter packages applied as drafts (V83). Still open: statutory payroll,
multi-currency statements, posting variances to the ledger, a bank-reconciliation item in the
year-end and period-close checklists (a product decision: whether an account not reconciled to the period end blocks
the close, which EP-1c overrides would then waive, or only warns; the reconciliation locks and the year lock already
hold independently of the checklist), and wiring the V83 provisioning hook into new-workspace
setup (planned with V54).

## Production release blockers

- [ ] Production PostgreSQL version and Docker images validated on the target OS; full dependency vulnerability review and update policy. (V35: hardened local PostgreSQL 17 for Windows scripted — scram-sha-256 only, no `trust`, localhost by default with an explicit-subnet LAN option and optional SSL, data checksums, logging, separate schema-owner / least-privilege runtime / read-only backup roles — and exercised on PostgreSQL 17.5 in the recorded drill; still open: the installer's bundled PostgreSQL build, an elevated run of the service registration on a clean server, and the Docker path, which still uses one database role.)
- [ ] Email-based self-service password recovery and centralized rate limiting. (Done in V8: administrator password reset with forced change, self-service change, account deactivation and session revocation. Done in V17: MFA for privileged users — TOTP two-step sign-in required for administrators, optional for other roles, with recovery codes and an administrator reset; its code attempt limit is still in memory per process, there is no `MFA_ENCRYPTION_KEY` rotation, and `MFA_ENCRYPTION_KEY` needs custody alongside the backups.)
- [ ] Configurable company/plant/warehouse permissions with denial tests at every read/write boundary; database RLS or documented equivalent defense.
- [ ] Full role/field access policy; current operational read model includes costs for tenant members. (V16: the page-by-role navigation and the reads behind it are tested for all eight roles in `RoleAccessMatrixTest`; field-level rules are still missing.)
- [ ] Server cursor pagination, background reports/exports, query plans and load evidence on realistic ledger volume. (Phase 2 adds work to measure: scheduler runs over many open operations, live OEE over long date ranges, recursive genealogy traces and the stale-schedule count over the audit trail.)
- [ ] Multi-line procurement/sales, unit conversion and stock variance controls validated with actual manufacturing operators.
- [ ] Shop-floor, maintenance and scheduling procedures validated with the pilot plant: routing time standards, shift calendars and skills entered from the plant, operators logging operation time and quantities consistently (OEE and MTBF are only as good as these records; there is no machine telemetry), maintenance labour rates and spare-part stock, and planners reviewing and publishing scheduler results (V10–V16 implemented and integration-tested).
- [ ] Quality rework/recall/authorized disposition and warehouse reconciliation procedures. (V12: authorized disposition, rework and CAPA; V14: genealogy explorer and recalls with containment, customer notification and close rules — implemented and integration-tested; operator validation and recall drills remain.)
- [ ] Configurable taxes, invoicing/financial controls and localization reviewed with qualified accounting/privacy professionals; no certification claimed. (V61 adds browser print and PDF output for issued customer invoices. E-invoicing submission and statutory review remain open.)
- [ ] Encrypted backup/restore drill with agreed RPO/RTO, recovery runbook, retention/key custody and offsite copies. (V35 delivered for Windows: encrypted, verified daily backups with retention, key custody and restore/upgrade/rollback runbooks in `docs/deployment/OPERATIONS.md`, a timed drill script and one recorded drill on demo data — RPO 28 s, RTO 15.2 s — with the backup status and attention items in Administration → Backups. Still open: an RPO/RTO agreed with the customer and proven by a drill on its own data and hardware, and offsite copy automation.)
- [ ] Accessibility assessment including contrast, keyboard and screen readers; comprehensive automated browser regression suite. (Phase 2 adds SVG views with keyboard alternatives to assess: the schedule Gantt with its pin dialog, the genealogy graph with its indented tree, the OEE heatmap.)
- [ ] Validate installer compatibility, signatures, permissions, firewall rules, encrypted storage and service update rollback on clean Windows. See the [V44 acceptance checklist](workflows/ACCEPTANCE.md#windows-installation-acceptance-v44).
- [ ] Security testing, operational monitoring, alerting and customer-authorized diagnostics. (V60 adds a database-backed readiness probe and outage and recovery events. V62 adds a local backup and restore-drill check with scheduler exit codes. Customer deployment of alert routing, security testing and diagnostic procedures remain open.)
- [ ] Distributed/offline failure cases and inter-factory transfer custody proven before offline/cloud marketing claims.

## Performance and reliability test plan

Agree benchmark hardware before claiming targets: proposed baseline 4 vCPU, 8 GB RAM application host, dedicated 4 vCPU/16 GB RAM PostgreSQL with SSD, one region/LAN, realistic 1M-row stock ledger and 100k manufacturing orders. Test 20/50/100/200 active sessions, mixed reads and 10/25/50 concurrent posting workers. Measure p50/p95/p99, lock wait, errors, DB CPU and reconciliation after concurrent reservations/completions. Target indexed typical list server processing below one second where feasible; do not treat this as a measured guarantee. The broad per-tenant write lock is an expected bottleneck to measure and replace when justified.

Inject API retries, process termination before/after commit, database restart, migration error, low disk space and backup restoration. Report exact hardware/data and accepted errors. Proposed pilot RPO/RTO must be negotiated and proven by a timed restore; no uptime/recovery guarantee exists yet.
