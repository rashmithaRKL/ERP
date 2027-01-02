# DexLanka multi-business white-label ERP — master plan V2.2

| | |
|---|---|
| Version | **2.1** (final planning corrections to V2.0 `c18cbbf`; V1.0 was `164be0b`), 15 December 2026 |
| Status | **Architecture and direction approved by the owner on 15 December 2026 (D1, V2.2 corrections applied). Other owner decisions remain open (section 21)** |
| Audit base | `main` at `c18cbbf` (application code identical to `87f2b3c`), `upstream/phase5-v96` at `12cb902`, `phase2-ep2` at `6232684` |
| Shared by | Claude Code account A, Claude Code account B, Codex |
| Rules | `AGENTS.md` (claims, slot reservation, merge order, programme rules) applies to every phase in this plan |
| Authoritative dependencies | The **status table (section 20)** is the single source for dependencies; the graph (section 11) and schedule (section 12) are derived from it and must be updated in the same commit |

**Goal.** One maintainable ERP codebase in which each paying customer gets an independently configured, fully
white-label workspace — manufacturer, warehouse, wholesaler, grocery, supermarket chain, bakery, café/restaurant,
phone and electronics shop, repair centre, hardware shop, clothing shop, services company, e-commerce, multi-branch
and hybrid businesses — with their own address, sign-in screen, brand, products, images, features, permissions and
data, and with financial and stock records that a real business can rely on every day.

**Release order (section 12).** **R1** = first commercial release: platform foundations + **general retail and
grocery** as the first complete profile, with existing manufacturing preserved. **R2** = electronics/phone shops and
repairs. **R3** = cafés, restaurants and bakeries. Everything else is the long-term enterprise roadmap (R4+).

### What changed in V2.2 (owner's approval corrections, 15 December 2026)

1. **Dependency completion is enforced per subphase**, regardless of wave or agent: a subphase may start only when every
   dependency in its section 20 row is at least *Merged*, and may merge only after them (§12.2 rule, AGENTS.md rule 10).
2. **Legally required document templates are in R1** (MB-11d: fixed tax-invoice, credit/debit-note and receipt layouts with
   protected mandatory fields); the **advanced template editor** moves to new subphase MB-11f in R4.
3. **Payments in R1:** if integrated QR/card payments are offered (D13), the required provider adapter (MB-20c) is in R1;
   otherwise R1 is restricted to **verified manual payment processing** (cash, manually confirmed card with approval code and
   terminal batch reconciliation, QR/bank transfer confirmed by reference) through the MB-27d lifecycle.
4. **No exceptions:** unresolved critical security vulnerabilities, tenant isolation failures and financial integrity
   defects block production deployment; they cannot be risk-accepted (§17).
5. **Role templates vs configurable roles resolved:** in R1, profile role templates (MB-5a) are named bundles of
   **built-in roles + scopes + sensitive-permission grants** from the MB-7a catalogue, so MB-5 does not depend on custom
   roles (MB-7b). When MB-7b lands, the same templates are materialized as editable custom roles by a profile upgrade.

### What changed in V2.1 (owner's 25 corrections)

| # | Correction | Where |
|---|---|---|
| 1 | Dependencies made consistent; status table is the single source | §11, §12, §20 |
| 2 | MB-1 split into MB-1 (no identity dependency) and MB-1d (user FKs after the MB-2a schema decision); identity transition defined | §5, MB-1, MB-2 |
| 3 | Minimal e-mail (MB-20a) before invitations, recovery, verification | MB-20, MB-2 |
| 4 | Permission catalogue and API contracts before dependent screens (MB-7a, contract-first rule) | MB-7, §14 |
| 5 | MB-11a settings before MB-5 profiles | MB-11, MB-5 |
| 6 | MB-10 online POS no longer depends on MB-29 offline | MB-10, MB-29 |
| 7 | RLS context corrected for `text` tenant IDs; missing/empty/invalid/reused context tested; default deny | §5 |
| 8 | Operator plaintext password exposure is the first P0 hotfix (MB-0g) | MB-0 |
| 9 | Offline policies rewritten: no overselling by default, allocations, limits, refunds restricted, durable queue | §8 |
| 10 | Explicit inventory/accounting rules for offline stock conflicts (no undefined bucket) | §8 |
| 11 | Payment lifecycle, settlement reconciliation, chargebacks, partial refunds, duplicate prevention | §6, MB-27d |
| 12 | Workspace recovery with maintenance mode, pre-restore backup, isolated validation, no overwrite of newer data | §9 |
| 13 | Supply-chain security (SBOM, scanning, protected branches, secret rotation, deploy credentials) | MB-14d |
| 14 | Independent **human** security and accounting review for launch | §17 |
| 15 | Inventory and finance acceptance tests expanded, reusing existing tests | §15 |
| 16 | White-label verification expanded (portal, mail domains, PDF metadata, filenames, register config, PWA) | MB-3 |
| 17 | Rules for disabling capabilities; legally required records never hidden or removed | MB-5b |
| 18 | First commercial release separated from the enterprise roadmap | §12 |
| 19 | Retail/grocery → electronics/repairs → food; manufacturing preserved | §12 |
| 20 | Renumbering requires verified environment checks, not Git history | §13 |
| 21 | Evidence levels: source-inspected vs executed vs browser-verified | §2 |
| 22 | Status table rewritten with one row per phase/subphase and full columns | §20 |
| 23 | Availability, RPO and RTO reviewed together and tied to hosting and support model | §16 |
| 24 | Mandatory tax/legal requirements separated from optional configuration | MB-30 |
| 25 | Active claims and working functionality preserved; no new architecture beyond V2.0 | all |

**What changed from V1.0.** V1.0 was a feature plan. V2.0 adds a verified audit of what already exists (section 2),
moves security, transaction integrity, operations and recovery **before** any new business module, adds missing
workstreams (organization model, transaction integrity, offline POS, import centre, Sri Lankan compliance, backup and
recovery, support), defines launch gates, measurable targets and an expanded status table, and fixes the migration
conflicts V1.0 did not mention. All V1.0 phase IDs MB-0 to MB-14 are kept with the same meaning.

---

## Contents

1. Client experience (unchanged goal from V1.0)
2. Verified current status and implementation coverage
3. Architecture decisions (ADR index)
4. Organization and workspace hierarchy
5. Security architecture
6. Financial and transaction architecture
7. Phases MB-0 to MB-32 (why, exists, change, dependencies, priority, acceptance)
8. Offline operating policies
9. Backup and recovery architecture
10. Customer onboarding strategy
11. Dependency graph
12. Release scope (R1 vs roadmap), waves and schedule
13. Migration coordination rules
14. Three-agent coordination
15. Production acceptance testing
16. Measurable production targets (tiers)
17. Production launch gates and pilot
18. Customer support and operational maintenance
19. Risk register
20. Status table
21. Owner decisions
22. References

---

## 1. Client experience

1. The client opens **their own address** (`cafe-aroma.<platform-domain>` or a verified domain such as `erp.cafearoma.lk`).
2. The **sign-in screen is already theirs** (logo, name, colours, background). DexLanka is not visible unless the
   owner keeps a removable "Powered by" line or the law requires it.
3. After signing in they see only the **capabilities, menus and words that fit their business**, within their plan,
   their own permissions and their company/branch scope.
4. All data is theirs alone: products and images, customers, suppliers, prices, staff, documents, reports, files.
5. A session ends on sign-out, on server idle timeout or absolute lifetime; the next visit shows their branded sign-in.
   Browser-close sign-out is **best effort** (browsers can restore session cookies); the server timeouts are the real control.
   POS terminals lock and switch cashiers without a full sign-in for every sale.
6. Workspace administrators change theme, fonts, logo, document layouts, labels, numbering and features themselves,
   with preview, publish and rollback — no developer and no release needed.

## 2. Verified current status and implementation coverage

Evidence comes from reading source on the audit base (15 December 2026); "M/" = `services/erp-api/src/main/resources/db/migration/`,
"J/" = `services/erp-api/src/main/java/lk/dexlanka/erp/`, "W/" = `apps/erp-web/src/`.

**Classification:** ✅ Fully implemented and verified (see evidence levels below) · 🟡 Implemented, not sufficiently tested ·
🟠 Partially implemented · ❌ Missing · ⛔ Blocked · 🔧 Requires refactoring · 👤 Requires owner approval · — Not applicable.

**Evidence levels (V2.1).** A test file existing does not prove it passes. Each status above rests on one of:

| Level | Meaning | Applies to |
|---|---|---|
| **E1 Executed** | Test classes exist on `main` **and** the full suite was executed and passed on a recorded run: `87f2b3c` (V95, Codex, 875 API tests, 0 failures, 1 Windows-only skip; 298 web tests — `docs/VERIFICATION.md`) and `af9c404` (V94, Claude, 874 API / 298 web). Application code on `main` has not changed since `87f2b3c` | Rows marked ✅ that cite a test class |
| **E2 Browser-verified** | Exercised in Brave against a demo and recorded in `docs/VERIFICATION.md` | POS V84–V95 flows, invoice printing, assistant reports |
| **E3 Source-inspected only** | Read in source during the 15 December audit; no dedicated test or not executed | Rows marked 🟡 / 🟠, and every ❌ (absence confirmed by search) |
| **Unverified** | Could not be checked from this machine | GitHub Actions run results and branch protection on `main` (no `gh` CLI); Flyway history of any deployed environment (no `psql`, no access) |

A passing suite proves the tests pass, not that they cover the requirement completely; coverage gaps are listed per phase.

### 2.1 Referenced phases

| Phase | Verified status | Evidence |
|---|---|---|
| V83 industry packages | ✅ on main | M/V83; plastics-packaging 1.0.0/1.1.0, food-beverage 1.0.0 in `resources/industry-packages`; master data only, no navigation/terminology |
| V84–V95 POS | ✅ on main | M/V84, V88, V89, V91 (V90, V92–V95 code only); POS tests PosAccess/Checkout/Override/Pickup/Return/SessionTest |
| V89 pickup orders | ✅ on main | M/V89, `PosPickupTest` |
| V96 hosted demo + workspace branding | 🟠 **in progress (Codex)**, branch `phase5-v96`, not merged | `V96__workspace_branding.sql` adds `tenants.brand_color`, `brand_logo` (data URL ≤ 192 KB PNG/JPEG, `WorkspaceBranding.java:20-23`); `HostedDemo.java`; `compose.hosted.yaml`; `Caddyfile.hosted`; provisioning can apply an industry package |
| EP-2a company layer (V72) | ⛔ **branch only** (`phase2-ep2`, 7 commits, 1,096-line migration), never on main | Slots V72–V75 are still "reserved 11 December 2026 (Claude Code, EP-2)" in `services/erp-api/README.md` but sit **below main's V91**; Flyway `outOfOrder=false` means they cannot merge under these numbers (section 13) |
| EP-2b/c/d (V73–V75) | ❌ not delivered; V73 work exists only in old agent worktrees | numbering series (V75) never built |
| EP-3 configurable permissions | ❌ never built; V85–V87 on main are audit truncate guards, job queue and outbox (renumbered from V76–V78) | M/V85, V86, V87 |
| V54 subscription billing | 🟠 paused local claim (AGENTS.md) | — |
| V61 invoice printing | ✅ browser print from `W/features/receivables/InvoiceDrawer.tsx` (FEATURES.md row for invoices is outdated) | |

**Stale or conflicting branches (no action taken; recommendations in section 13):** `phase5-v85` (duplicate
`V85__retail_scale_labels.sql`, superseded by main's V88), `phase3-v37-sites` (second copy of V37), several
`phase3-*` and `phase5-v42-web` branches 1–2 commits ahead, 11 `worktree-agent-*` branches.

### 2.2 Platform, security and operations

| Requirement | Status | Evidence / note |
|---|---|---|
| Tenant table and `tenant_id` on business tables | ✅ | M/V1:1-10; 385 composite FKs `(tenant_id,id)` |
| Database row-level security | ❌ | No `ROW LEVEL SECURITY` in any migration |
| Tenant-aware unique keys | 🟠 | `UNIQUE(tenant_id,sku)` etc.; **213 `REFERENCES users(id)` FKs carry no tenant** (created_by/approved_by can point across workspaces) |
| Tenant resolution | 🟠 | From the signed-in user only (`J/platform/SecurityConfig.java:59-68`); no host/domain resolution |
| Cross-tenant tests | 🟡 | 41 test classes probe "other tenant" (e.g. `ReceivablesAccessTest`, `CsvImportTest`); convention, not exhaustive |
| Runtime vs migration DB role | 🟠 | Windows: owner/app/backup roles NOSUPERUSER NOBYPASSRLS, Flyway off in API (`deploy/windows/sql/roles.sql`, `Install-ErpServer.ps1:84`). **Docker: API connects as the `POSTGRES_USER` superuser and runs Flyway** (`compose.yaml:6`, `application.yml:16`) — also on V96 `compose.hosted.yaml` |
| Users and memberships | 🔧 | `users.email` globally UNIQUE, one `tenant_id` per user (M/V1:2) |
| Roles | 🔧 | Fixed list in DB CHECK, `J/platform/ReadAccess.java:17-58`, `W/app/routes.tsx`; `RoleAccessMatrixTest`; field masking `FieldAccess` (EP-1a) |
| Modules / entitlements | ✅ | `resources/entitlements/modules.json` (10 modules), plans in M/V42:89, `EntitlementInterceptor.java:31,84`; no per-workspace switches |
| Sessions | 🟠 | Server sessions in memory, 30-min idle (`application.yml:5-6`), fixation protection, `session_version` revoke-all; **no absolute lifetime, no session/device list** |
| CSRF, cookies, CSP | ✅ | `SecurityConfig.java:89,90,187`; HttpOnly, SameSite=Strict, Secure; no `__Host-` prefix, HSTS left to Caddy |
| MFA | ✅ | V17 TOTP; mandatory for ADMIN outside demo (`MfaPolicy.java:19-20`, `MfaTest`); operators must verify (`OperatorMfaService.java:99`, 🟡 no dedicated test) |
| Sign-in protection | ✅ single node | V68 lockout, per-IP map in process (`LoginRateLimit.java:14-25`); `SignInProtectionTest` |
| Password recovery, e-mail verification, invitations | ❌ | Admin reset only; operator provisioning and `resend-password` return a plaintext temporary admin password (`ProvisioningService.java:178-186`, `OperatorController.java:82`) — **MB-0g hotfix** |
| E-mail / notification delivery | ❌ | No mail sender or notification service |
| Audit trail | ✅ | `audit_events`, `security_events` immutable (M/V1:37-41, V68), truncate guard (M/V85), `AuditTrailTest` |
| Background jobs / outbox | 🟡 | M/V86, V87 tenant-filtered; **no production handler or consumer yet** |
| Caches | ✅ | None shared; `assistant/ReportStore.java` in-process, tenant-checked (blocks multi-instance) |
| AI assistant isolation | ✅ | Live model calls only for opted-in tenants (`OpenRouterAssistant.java:92-103`, `AssistantIntegrationTest`) |
| Browser storage | 🟠 | POS and offline queue keyed by tenant+user; `dex-favorites`, `dex-shopfloor-work-center` not scoped; nothing cleared on sign-out |
| File storage | ❌ | No uploads/attachments; V96 logo stored inline |
| Domains / TLS | ❌ | V96 Caddyfile routes two fixed domains only |
| Environments | 🟠 | Profiles default, demo, test (+ hosted-demo on V96); no staging; version hard-coded `0.1.0` |
| Health / metrics / error monitoring | 🟠 | `/api/health` = `SELECT 1`; correlation IDs (`RequestCorrelationTest`); no metrics, readiness or error tracker |
| CI | 🟠 | `.github/workflows/verify.yml`: typecheck, build, Spotless, API tests; **no web tests, dependency, secret or code scanning** |
| Backups | 🟠 | Encrypted Windows backup/restore + drill tooling (V35 scripts, `ServerTool check-backups`, V62 monitor, 9 test classes); **no WAL/PITR, no Docker schedule, no per-tenant export/restore** |
| Licensing / subscriptions | ✅ | V36, V41/V42, operator suspend/reactivate/plan (`OperatorController.java:32-106`, `ProvisioningIntegrationTest`); states only ACTIVE/SUSPENDED, no billing |
| Privacy tooling | ❌ | No data export, subject requests, retention or deletion (only backup retention) |

### 2.3 Finance and transaction integrity

| Requirement | Status | Evidence / note |
|---|---|---|
| Decimal money | ✅ | BigDecimal + `numeric(20,6)`; no `double` for money; web uses BigInt cents in POS |
| Balanced double entry | ✅ | Deferred trigger `JOURNAL_MUST_BALANCE` (M/V24:241) + `Store.java:489`; `PostingIntegrityTest` |
| Immutable journals and stock ledger | 🟠 | UPDATE/DELETE blocked (M/V1:37-41); **no TRUNCATE guard on `journal_entries`, `journal_lines`, `stock_ledger`** (M/V85 covers audit tables only) |
| Reversals | ✅ | Single reversal, document-owned guard (M/V24:208-213, V69); `ReversalTest` and others |
| Credit/debit notes | ✅ | M/V26:171, V27:119; `CreditNoteTest`, `SupplierReturnTest` |
| Period locks | ✅ | M/V24:219-228, V28, V69, V79; `AccountingPeriodTest`, `YearLockTest`; backdating inside an open period needs no approval |
| Idempotent writes | ✅ | `Store.once` (body-hash replay) used by 86 files; `Idempotency-Key` on all writes |
| Document numbering | 🔧 | `Store.number()` = `PREFIX-YEAR-` + 6 random UUID characters (`Store.java:215-217`), used for INV/CN/RCT; no sequence, no collision retry; only POS receipts gap-free (M/V84) |
| Duplicate payment prevention | 🟠 | `UNIQUE(payment_id,invoice_id)`; no uniqueness on receipt/bank references |
| Concurrency | 🔧 | One tenant-row lock per write (`Store.java:125-138`), correct but serializes a whole workspace; no deadlock/serialization retry; 4 latch tests only (stock reservation, credit limit, jobs, outbox) |
| Historical snapshots | 🟠 | Tax rates snapshotted (M/V25:109); **invoices have no customer name/address/TIN snapshot** (M/V26:15-40) |
| Multi-currency | ❌ | `tenants.currency` only |
| External payment states | ❌ | Card tenders post to a clearing account; no authorised/captured/failed or webhook states |
| GL, AR, AP, dunning, statements, close, year-end, cash flow, bank reconciliation, standard costing | ✅ | V24–V28, V46–V48, V79–V81 with tests |
| Taxes incl. Sri Lanka VAT/SSCL/IRD | ✅ | V25, V41, V71; `IrdFilingTest`, `StatutoryRegimeTest` (legal review still required) |
| Fixed assets, budgets, cost centres, consolidation, intercompany | ❌ | — |
| Payroll (EPF/ETF/APIT) | ❌ | V82 workforce has employees, attendance, leave, timesheet export only |

### 2.4 Product, inventory, POS, industry and configuration

| Requirement | Status | Evidence / note |
|---|---|---|
| Item types | 🔧 | RAW_MATERIAL, SEMI_FINISHED, FINISHED_GOOD, PACKAGING only (M/V4:77) |
| Units, conversions, multiple and packaging barcodes, variants | ✅ | M/V4 (`item_unit_conversions`, `item_barcodes`, variant families) |
| Lots, expiry, FEFO, quarantine, reservations | ✅ | V5, V14, V84; FEFO in `J/pos/PosLedger.java:108-110` |
| In-transit, damaged stock | ❌ / 🟠 | transfers post in one step (M/V5:118); damaged only via quarantine |
| Min/max/reorder point | 🟠 | `reorder_qty`, `lead_time_days` only |
| Multiple suppliers per item | ❌ | |
| Price lists (wholesale, customer, quantity) | ❌ | One POS price book, effective-dated, per register (M/V84:180-212) |
| Valuation | 🟠 | Actual lot cost + standard cost (V81); no selectable FIFO/weighted average |
| Serial / IMEI, warranty | ❌ | |
| Product images | ❌ | |
| Stock counts | ✅ | M/V5:156 |
| POS core (scan, quick keys, weighed, multi-unit, customer, discounts, park, split tender, cash/card/bank, on account, deposits, returns against original, reprint, overrides, sessions, float, cash in/out, blind close, X/Z, void reports) | ✅ | V84–V95 (see the 14 December POS review, score 7/10) |
| POS gaps | ❌ | QR type, promotions, gift cards, loyalty, wholesale price, quotation conversion, image grid, customer display, cashier fast switch, registered devices, true offline sale, hardware adapters (browser print only) |
| POS control defects | 🔧 | Refund method not tied to original tender (`J/pos/PosReturnService.java:599`); quantity reduction not logged as void (`W/features/pos/CurrentSale.tsx:165-181`) |
| Food service (modifiers, tables, KDS, recipe deduction) | ❌ | BOMs exist but POS does not consume them |
| Repairs / service tickets | ❌ | V11 maintenance is for machines |
| CRM, quotations, e-commerce | ❌ | |
| HR | ✅ basics | V82 |
| CSV import (items, partners, opening stock) with dry run | ✅ | M/V8:56, `ImportService.java:30,67`, `CsvImportTest` |
| Approvals | ✅ | V8, V24, V27, V46, V48 thresholds and maker-checker; no delegation/escalation |
| Organization: sites, warehouses, site/warehouse grants | ✅ | V1, V5, V37 |
| Companies, departments, cost centres, bins, devices, intercompany | ⛔ / ❌ | V72 branch only; others missing |
| Localization | 🟠 | English + partial Sinhala UI (`W/features/i18n/catalog.ts`, 111 lines); Tamil only as PDF font |
| Custom fields, saved views, configurable numbering, template editor | ❌ | |
| Settings | 🟠 | Fixed per-module tables (tax, inventory, maintenance, workforce, fiscal year, credit) |
| Reports | 🟠 | 12 assistant report kinds + PDF, dashboards; no builder or scheduling |

## 3. Architecture decisions (ADR index)

ADRs live in `docs/enterprise-upgrade/15-architecture-decisions.md` (existing file); add each one there with the
next free ADR number when the owner approves this plan. Status "Proposed" until then.

| ADR | Decision | Why |
|---|---|---|
| MB-ADR-01 | **Modular monolith** on the current stack (Java 21/Spring Boot 3.5, React/Vite/TS, PostgreSQL 17, Flyway). No microservices, Kubernetes or distributed DB. | One team of three agents; the code already has clear packages; operational simplicity |
| MB-ADR-02 | **Pool model by default** (shared DB, `tenant_id` + RLS); **silo** (dedicated DB or server) for enterprise or on-prem; same code and migrations. Design for later **deployment stamps** (groups of workspaces per DB/app stack) | AWS SaaS Lens silo/pool/bridge; Microsoft deployment stamps |
| MB-ADR-03 | **RLS as second wall**: restricted runtime role without BYPASSRLS, `FORCE ROW LEVEL SECURITY`, transaction-scoped `SET LOCAL app.tenant_id`, default deny | OWASP multi-tenant; PostgreSQL RLS docs |
| MB-ADR-04 | **Global person identity + workspace memberships** (roles, company/branch scope per membership) | Accountants, owners of several shops, support |
| MB-ADR-05 | **Tenant by host before sign-in** (`workspace_domains`), unknown hosts rejected, host-only cookies | Branded sign-in; no tenant enumeration |
| MB-ADR-06 | **Five separate gates** evaluated server-side in order: plan entitlement → workspace capability → user permission → organizational scope → deployment feature flag | Avoids mixing "may buy", "has switched on", "may do" |
| MB-ADR-07 | **Business profile + capability packs as versioned data** (extends V83 package schema); no `if (industry == …)` in shared screens | Add industries without forking |
| MB-ADR-08 | **Theme = validated tokens**, no custom CSS/JS; self-hosted vetted fonts | Security (no injection), offline/on-prem |
| MB-ADR-09 | **Gap-free numbering series** per company, document type, branch and fiscal year, allocated in the posting transaction | IRD tax invoice numbering; replaces random numbers |
| MB-ADR-10 | **Granular locking** (per document, per stock balance, per register, per series) replacing the tenant-row lock **only after a benchmark** and with deadlock/serialization retry | Throughput without losing correctness |
| MB-ADR-11 | **Attachment store** with local-disk and S3-compatible backends, private by default, signed expiring links | Works hosted and on-prem |
| MB-ADR-12 | **Offline POS = bounded, device-registered, allocation-based**; no unlimited offline promise | Network partitions cannot guarantee central stock consistency |
| MB-ADR-13 | **Expand-and-contract migrations**, never edit an applied migration, renumber only never-applied branch migrations | Flyway safety across three agents |
| MB-ADR-14 | **Provider-independent adapters** for payments, SMS/WhatsApp, e-mail, hardware; no raw card data stored | PCI scope reduction |

## 4. Organization and workspace hierarchy

```
Platform (DexLanka operator console, separate sign-in)
└── Workspace / tenant            ← SECURITY BOUNDARY (RLS, domain, branding, plan)
    └── Legal company             ← accounts, tax registration, fiscal periods, numbering, currency
        └── Business unit (optional)
            └── Branch / site     ← stock, prices, opening hours, registers
                ├── Department (optional) · Cost centre (optional, finance dimension)
                ├── Warehouse → storage zone (optional) → bin location (optional)
                └── POS register → registered device
```

- The **workspace** is the only isolation boundary. Companies, branches and warehouses are *operational/legal*
  scopes inside it, enforced by permissions (MB-7), not by RLS.
- **Simple by default:** provisioning creates one company, one branch, one warehouse (and one register for retail
  profiles). Optional levels (business unit, department, cost centre, zone, bin) stay hidden until switched on.
- Required behaviours: company-specific accounts, tax registrations, fiscal periods and numbering; branch-specific
  stock, prices and opening hours; warehouse transfers with in-transit state; intercompany transactions with
  matching entries; consolidated reporting.
- **Reuses:** sites/factories and warehouses (V1, V5), site/warehouse grants (V37), EP-2 V72 company layer (to be
  renumbered and merged, MB-28).

## 5. Security architecture

**Table classification.** Every table is classified in a committed register (`docs/database/TABLE_CLASSES.md`):
*global* (reference data), *platform-owned* (operators, plans, workspaces, domains), *tenant-owned* (everything with
`tenant_id`). A CI test fails if a tenant-owned table lacks an enabled and forced RLS policy, or if a table is unclassified.

**Database roles.** Migration owner (Flyway only, never used at runtime) · runtime app role (DML only, NOSUPERUSER,
NOBYPASSRLS, not the table owner) · backup role · read-only reporting role (RLS applies) · platform/maintenance role
(audited, used only by operator jobs that must span workspaces). The Windows installer already separates owner/app/backup
(`deploy/windows/sql/roles.sql`); Docker and hosted compose files must be brought to the same model (MB-1b).

**Tenant context — corrected policy (V2.1).** `tenants.id` is `text` (M/V1:1), so V2.0's `::uuid` cast was wrong.

```sql
-- Returns NULL when the setting is missing, empty or whitespace: every comparison with NULL is false → no rows.
CREATE FUNCTION app_current_tenant() RETURNS text
  LANGUAGE sql STABLE PARALLEL SAFE
  AS $$ SELECT NULLIF(btrim(current_setting('app.tenant_id', true)), '') $$;

ALTER TABLE <t> ENABLE ROW LEVEL SECURITY;
ALTER TABLE <t> FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON <t>
  USING      (tenant_id = app_current_tenant())
  WITH CHECK (tenant_id = app_current_tenant());
```

- `current_setting(..., true)` returns NULL instead of raising when the setting was never defined; an unknown or
  malformed tenant string simply matches no row (deny), so no exception handling is needed.
- Context is set **only** with `set_config('app.tenant_id', <actor tenant>, true)` (transaction-local) by one Spring
  component at the start of every transaction, from the server-side actor — never from request input. Session-level
  `SET` of `app.tenant_id` is forbidden (CI grep check).
- Every database access runs inside a transaction (read-only transactions for queries). Access outside a
  transaction has no context and therefore sees nothing — a deliberate fail-closed behaviour, covered by a test.
  (V120, lead review 24 Dec: stricter — with the setting missing, empty or blank, `app_current_tenant()` raises
  "No workspace context" instead of returning NULL, so a forgotten context is an error, never an empty read that a
  security check could take as "allow". Unknown or malformed ids still match no row.)
- Transaction-local settings disappear at commit or rollback, so a pooled connection never carries a previous tenant.
- Operator and cross-workspace jobs use the platform role explicitly, iterate workspaces, and set context per workspace.
  (V120: no second connection role; the cross-workspace reads are ten reviewed `SECURITY DEFINER` functions that
  return workspace ids or counts, and the work then runs per workspace in its context — `docs/security/RLS.md`.)
- Views use `security_invoker = true`; `SECURITY DEFINER` functions are allow-listed and reviewed. (V120: on
  PostgreSQL 15+; the embedded 14 has no such option and relies on `FORCE` applying to the view owner.)

**Required RLS tests (MB-1g):** setting missing · empty string · whitespace · unknown tenant id · malformed value ·
context of tenant A then tenant B on the **same physical connection** (pool size 1) · context after rollback ·
query outside a transaction · concurrent requests of two tenants · INSERT/UPDATE with a foreign `tenant_id` rejected by
`WITH CHECK` · cross-tenant FK creation rejected · runtime role proven non-owner and non-BYPASSRLS.

**Beyond the database.** Every asynchronous path carries the tenant from the original request and re-establishes
context: background jobs and outbox consumers (M/V86–V87), scheduled tasks (licensing `tickAll` iterates workspaces
explicitly), exports/imports, e-mails and notifications, files (path + authorization), caches (key prefix), search
indexes, CDN (private files never publicly cached), AI requests (tenant opt-in exists), analytics, audit logs,
browser storage (all keys tenant+user scoped, cleared on sign-out except the offline POS queue — §8), service worker
and offline data (per registered device). The frontend never supplies an authoritative tenant ID.

**Identity transition (V2.1, correction 2).** Keep `users` as the **per-workspace account row** (it already has
`tenant_id` and is referenced by 213 FKs) and add a global **`persons`** table for the login identity (e-mail,
password hash, MFA secret, recovery). MB-2a links each `users` row to one person (`users.person_id`), moves global
e-mail uniqueness from `users` to `persons` and adds `UNIQUE(tenant_id, person_id)`. Existing users migrate 1:1
(one person per existing user). Because `users.id` values do not change, **no existing FK breaks** during the move.
MB-1d then converts the 213 `REFERENCES users(id)` FKs to composite `(tenant_id, user_id) → users(tenant_id, id)` in
expand-and-contract steps, after the MB-2a schema is merged so the FK target is final. Until MB-1d, RLS on `users` and
on the referencing tables already prevents reading another workspace's rows; MB-1d adds the integrity guarantee.

**Identity features.** Invitations by signed, single-use, expiring links (after MB-20a mail); e-mail verification;
self-service password recovery with rate limits; MFA mandatory for platform operators and workspace administrators in
production; session inventory and per-device revocation; server idle timeout and absolute lifetime; shared session
store so several API instances work; `__Host-` cookies on custom domains; HSTS; no open redirects; generic sign-in
errors (no tenant or user enumeration); login audit (exists, V68). **No credential is ever returned in an API
response** (MB-0g). POS: cashier switch by PIN on a registered device, register lock, re-authentication for
sensitive actions.

**Verification target.** OWASP ASVS Level 2 plus an independent human penetration test before launch (§17).
A failure of any cross-tenant test blocks merge and deployment.

## 6. Financial and transaction architecture

| Rule | Design | Exists? |
|---|---|---|
| Atomic posting | One DB transaction writes document, stock ledger, journal, audit and outbox (`Store.once`) | ✅ keep |
| Balanced journals | DB deferred trigger + code check | ✅ E1 keep |
| Immutability | Row triggers exist; **add TRUNCATE guards** on `journal_entries`, `journal_lines`, `stock_ledger` | 🟠 |
| Corrections | Reversal documents only, never edits; credit/debit notes | ✅ E1 |
| Periods | Locks exist; add approval for backdating beyond a configurable window | 🟠 |
| Idempotency | Every write keyed; extend to external callbacks (provider event IDs unique) | ✅ / ❌ webhooks |
| Numbering | Gap-free series (MB-ADR-09); existing random numbers kept for history | 🔧 |
| Snapshots | Party name, address, tax number, prices, tax rates, units stored on every posted commercial document | 🟠 (tax only) |
| Money rules | Decimal everywhere; currency precision table; rounding per tax regime documented; decimal library for non-POS web money | ✅ / 🟠 |
| Concurrency | Benchmark first; then granular locks in a fixed order (series → document → register → stock balances by item) with bounded retry on 40001/40P01 | 🔧 |
| Events | Transactional outbox + idempotent consumers keyed by `(consumer, event)` (exist); first real consumer is e-mail (MB-20a) | 🟡 |
| Reconciliation | Daily subledger-vs-GL (AR, AP, stock, POS clearing, card clearing), stock ledger vs balances, POS sessions vs journals, provider settlements vs clearing | 🟠 |

### Payment lifecycle (MB-27d, correction 11)

External calls (terminals, gateways, banks) are **never** made inside a database transaction. Each tender attempt is a
`payment_attempts` row with its own idempotency key sent to the provider.

| State | Meaning | Ledger effect |
|---|---|---|
| `created` | Attempt recorded, nothing sent | none |
| `pending` | Sent to provider/terminal, awaiting answer | none |
| `authorised` | Funds held (gateways) | none, or memo |
| `captured` / `partially_captured` | Money taken | Dr card/QR clearing, Cr sale tender (sale completes) |
| `settled` | Matched to a provider settlement line | Dr bank, Dr fees expense, Cr clearing |
| `declined` / `failed` / `cancelled` / `expired` | No money taken | none; sale stays open |
| `unknown` | Timeout or lost response | none; sale **not** completed; resolved by provider status query, terminal report or manual reconciliation with reason and approval — never auto-marked paid |
| `refund_pending` → `refunded` / `partially_refunded` / `refund_failed` | Refunds bounded by captured − already refunded, to the original method unless an approved exception | reversal of clearing |
| `chargeback_opened` → `chargeback_won` / `chargeback_lost` | Dispute | lost: Dr chargeback expense or customer receivable, Cr clearing |

**Duplicate prevention:** one active attempt per sale and tender line; unique `(provider, provider_transaction_id)`;
unique provider webhook event IDs; the same idempotency key on retries; a captured attempt cannot be captured again.
**Settlement reconciliation:** import provider settlement reports (file or API), match lines to attempts, post fees,
list unmatched items both ways, alert when clearing accounts do not net to zero after the settlement window.
Manual card confirmation (today's V94 flow) remains for terminals without integration and is recorded as `captured`
with the approval code; its settlement is reconciled from the terminal's batch report.

## 7. Phases

Each phase: **Why** · **Problem solved** · **Exists** · **Change** · **Depends on** · **Priority** (P0 launch-critical,
P1 first profiles, P2 expansion, P3 later) · **Acceptance**. Sub-phase IDs (e.g. MB-1a) are used in the status table.
Migration numbers are reserved only when a phase starts (section 13).

### MB-0 Coordination, verification and immediate security hotfix — P0, R1
- **Why / problem:** three agents, two in-flight branches, four stranded slots (V72–V75) below main, and a live
  credential exposure in the operator API.
- **Exists:** this audit; AGENTS.md rules; V96 in progress; CI `verify.yml` (typecheck, build, Spotless, API tests).
- **Subphases:**
  - **MB-0g Operator credential hotfix — first item, start immediately after approval.** Today
    `POST /api/operator/workspaces/{id}/resend-password` and workspace provisioning return a plaintext temporary
    administrator password (`J/operator/ProvisioningService.java:178-186`, `OperatorController.java:82`). Replace with a
    **single-use activation token** (random, stored only as a hash, expires in 24 h, invalidated on use or re-issue,
    audited): the operator receives an activation link to hand over through a separate channel; when MB-20a exists the
    link is e-mailed directly and the operator never sees it. No password or reusable secret in any response.
    Independent review required (security). Acceptance: no API response contains a password or hash; token reuse,
    expiry and cross-workspace use rejected (tests); existing first-admin flow keeps working.
  - **MB-0a** V96 delivered by Codex or explicitly paused; **MB-0b** EP-2 slots V72–V75 released after the environment
    check in §13 rule 3; **MB-0c** CI runs all gates incl. web tests (supply-chain checks follow in MB-14d);
    **MB-0d** ADRs MB-ADR-01..14 recorded; **MB-0e** superseded branches archived after owner confirmation (D21);
    **MB-0f** hot-spot ownership and integration owner for wave 1 recorded in AGENTS.md.
- **Depends on:** owner approval (D1). MB-0g has no technical dependency.
- **Acceptance:** MB-0g merged and reviewed; V96 merged or paused; no reserved row below the top delivered slot; CI runs
  the six gates; ADRs committed.

### MB-1 Tenant security hardening (no identity dependency) — P0, R1
- **Why:** a leak between customers is the worst possible failure. **Problem:** isolation is convention-only;
  Docker/hosted connect as the DB superuser; 213 user FKs lack a tenant.
- **Exists:** `tenant_id` everywhere, 385 composite FKs, 41 cross-tenant test classes (E1), Windows role split.
- **Subphases:** **MB-1a** table classification + CI check · **MB-1b** runtime/migration role split in `compose.yaml`
  and V96 `compose.hosted.yaml`, Flyway as a separate deploy step · **MB-1c** RLS on all tenant-owned tables with the
  corrected context policy (§5) · **MB-1e** async paths (jobs, outbox, scheduled, exports, imports, assistant)
  re-establish context · **MB-1f** browser storage scoping and clear on sign-out (offline POS queue excepted) ·
  **MB-1g** RLS and cross-tenant test suite (§5 list, all HTTP methods, async, files) — grows with every later phase.
- **MB-1d tenant-aware user FKs** is scheduled **after MB-2a** (identity transition, §5).
- **Depends on:** MB-0d (MB-1a), MB-0a (MB-1b, hosted compose). **Blocks:** MB-2, MB-4, MB-12, every customer-facing phase.
- **Acceptance:** 100% tenant tables ENABLE+FORCE RLS; runtime role non-owner, NOSUPERUSER, NOBYPASSRLS; every §5
  context test passes; cross-tenant suite in CI blocks merges; existing 875 API tests still pass under the runtime role.

### MB-2 Identity, authentication and workspace domains — P0, R1 (MB-2h custom domains optional in R1)
- **Why:** customers sign in at their own address; people work for several workspaces. **Problem:** global unique
  e-mail on `users`, no recovery/invitations, no domains, no absolute lifetime, in-memory sessions.
- **Exists:** sessions, CSRF, MFA, lockout, login audit, operator MFA (E1 except operator MFA E3).
- **Subphases:** **MB-2a** `persons` + `users.person_id` transition (§5), expand-and-contract · **MB-2b** invitations,
  e-mail verification, self-service password recovery — **needs MB-20a**, replaces the MB-0g interim hand-over ·
  **MB-2c** session inventory, device list, revocation, absolute lifetime, shared DB session store · **MB-2d**
  `workspace_domains` with platform subdomains, public branding endpoint, branded sign-in, sign-in limited to the
  host's workspace · **MB-2e** host-only cookies, unknown host → neutral page, no enumeration · **MB-2f** POS
  registered devices, cashier switch by PIN, register lock, re-auth (needs MB-10a) · **MB-2g** MFA mandatory for
  operators and workspace admins in production · **MB-2h** verified custom domains (DNS TXT), Caddy on-demand TLS with an
  `ask` endpoint approving verified domains only, renewal monitoring, removal protection.
- **Depends on:** MB-1c, MB-28a (memberships carry company scope), MB-20a (MB-2b only), MB-10a (MB-2f only).
- **Acceptance:** two workspaces on two subdomains show different sign-in pages; a member of A cannot sign in on B;
  one person with accounts in A and B switches workspaces; unknown host never resolves to a workspace; idle and
  absolute limits enforced server-side; two API instances share sessions.

### MB-3 Enterprise white-label branding — P1, R1
- **Why / problem:** customers must see their own system; only accent + logo exist (V96, unmerged); fonts, colours and
  ~58 "DexLanka" strings are hard-coded.
- **Subphases:** **MB-3a** full token set (colours incl. status, fonts, sizes, radius, density, navigation and login
  layout; light/dark) · **MB-3b** remove hard-coded brand from web, API messages, error/loading pages · **MB-3c** theme
  editor: draft/publish, version history, rollback, reset to profile default, WCAG contrast check, responsive preview,
  safe asset upload · **MB-3d** branded documents and communications · **MB-3e** PWA manifest and install branding.
- **White-label verification checklist (correction 16) — all must pass in white-label mode:** sign-in, every page,
  browser title, favicon, loading and error pages · e-mail **sender domain** (SPF/DKIM/DMARC per verified domain) and
  from-name · SMS sender ID where supported · invoices, receipts, quotations, statements, reports · **PDF metadata**
  (Title, Author, Producer, Creator — no DexLanka) · **download filenames** (no `dexlanka-` prefixes) · CSV/Excel export
  headers · **register-specific POS configuration** (receipt header/footer, logo per branch or register) · customer
  display · **customer portal** pages (when MB-17 exists) · **mobile/PWA install name, icons and splash** · push/web
  notification titles · API error messages shown to users. Allowed exceptions: legally required text and the
  removable "Powered by" line (D5).
- **Depends on:** MB-0a (V96), MB-2d (public branding before sign-in), MB-4a (assets), MB-11a (versioned settings),
  MB-20a (e-mail branding, MB-3d).
- **Acceptance:** checklist passes in an automated E2E plus Brave run; publishing a theme updates every surface; rollback
  restores the previous version; contrast failures block publish; branding input cannot inject CSS or script; active
  sessions pick up a new theme on next navigation without errors (scenario 20).

### MB-4 Enterprise file management — P0, R1 (foundation for images, repairs, imports; MB-4a depends MB-1c)
- **Problem:** no file storage at all.
- **Change:** MB-4a store abstraction (local disk, S3-compatible), private by default, per-workspace prefix, quota;
  MB-4b upload pipeline: size limits, magic-byte type check, malware scan + quarantine (ClamAV adapter), safe image
  decoding and resizing, SVG rejected or sanitized; MB-4c signed expiring links, access audit; MB-4d retention,
  orphan cleanup, secure delete, backup inclusion; MB-4e migrate V96 logo out of the DB; public classification only
  for branding assets.
- **Depends on:** MB-1. **Acceptance:** files of workspace A are unreachable from B even with a guessed key; a
  malicious file is quarantined; quotas enforced; files restored with their workspace in a restore drill.

### MB-5 Business profiles and capability packs — P1, R1 (retail/grocery profile)
- **Why / problem:** no business-type concept; V83 packages seed manufacturing master data only; modules only per plan.
- **Exists:** V83 schema, preview/apply/audit tables (E1), `modules.json`, plan entitlements.
- **Subphases:** **MB-5a** profile + capability-pack schema (sections as in V2.0) with dependency/conflict rules and
  versioning · **MB-5b** per-workspace capability activation within plan, enforced server-side, **with disable rules
  below** · **MB-5c** idempotent apply with preview, upgrade preview and configuration rollback (never touches products,
  transactions or customized settings) · **MB-5d** terminology layer through a complete i18n catalogue · **MB-5e**
  onboarding checklist · **MB-5f** **general retail/grocery profile** (R1); phone/electronics + repairs (R2, with
  MB-6b/MB-8); café/restaurant/bakery (R3, with MB-9); existing manufacturer profile kept.
- **Capability disable and plan downgrade rules (correction 17):**
  1. Disabling stops **new** activity only: creation screens hide and write APIs return `CAPABILITY_OFF`.
  2. Existing records stay readable by permitted users in a read-only view, and remain in historical reports, audit
     trails, exports and statutory returns. Nothing is deleted.
  3. The preview lists blockers that must be finished or cancelled first: open POS sessions and parked sales, open
     repair jobs, open orders and deliveries, pending payments in `pending`/`unknown`, unsynced offline devices.
  4. Outstanding financial obligations — receivables, payables, customer deposits and advances, store credit, gift-card
     and voucher liabilities, warranties — either block the disable or put the capability into **wind-down mode**
     (only settling, refunding and closing actions allowed) until they reach zero.
  5. Legally required records (invoices, credit notes, tax records, payroll records) are never hidden from authorized
     users and never removed, regardless of capability or subscription state.
  6. Re-enabling restores full use with no data loss. Plan downgrades and suspensions follow the same rules (MB-12a).
- **Role templates (V2.2):** in R1 a template = built-in role + scopes + sensitive-permission grants from the MB-7a catalogue;
  after MB-7b the next profile upgrade materializes templates as editable custom roles (preview shown, existing
  assignments kept).
- **Depends on:** MB-11a (settings store), MB-7a + MB-7d (catalogue and sensitive permissions for role templates), MB-3a (theme defaults);
  MB-5f also MB-6a, MB-6e, MB-10a.
- **Acceptance:** creating a "Grocery" workspace yields retail menus, words, roles, POS and starter data with factory
  modules hidden; disabling a capability with open obligations is refused or enters wind-down; re-applying a profile
  is a no-op; a profile upgrade after months of use changes only configuration and shows a preview (scenario 9).

### MB-6 Universal product and inventory model — P1
- **Problem:** manufacturing-only item types; no serial/IMEI, warranty, price lists, multiple suppliers, in-transit.
- **Exists:** units, conversions, barcodes, variants, lots, FEFO, quarantine, reservations, counts, effective-dated POS prices.
- **Change:** MB-6a item types TRADING_GOOD, SERVICE, NON_STOCK, CONSUMABLE, DIGITAL, KIT/BUNDLE, MADE_TO_ORDER;
  MB-6b serial/IMEI tracking (one unit, one location, unique per item, sold once), warranty terms and registration;
  MB-6c stock states physical/reserved/available/damaged/quarantined/in-transit, two-step transfers; MB-6d
  multiple suppliers, min/max/reorder point, substitutions, compatibility, lifecycle; MB-6e price lists (retail,
  wholesale, customer, quantity breaks, branch, effective dates); MB-6f valuation method per company (FIFO, weighted
  average, standard) kept separate from picking rule (FEFO/FIFO); MB-6g images (MB-4).
- **Depends on:** MB-27b (MB-6a); MB-28c (MB-6c); MB-6a + MB-28b (MB-6e); MB-4b (MB-6g); MB-27f (MB-6f). **Release:** a, c, d, e, g in R1; b in R2; f in R4.
- **Acceptance:** two registers cannot sell the same IMEI (concurrency test); BOM/manufacturing tests unchanged;
  valuation reconciles to GL after transfers and returns.

### MB-7 Roles, permissions and approvals — P0, R1 (MB-7b/7e custom roles may slip to R2)
- **Problem:** fixed roles in a DB CHECK and two hard-coded maps (`ReadAccess.java`, `routes.tsx`).
- **Exists:** `RoleAccessMatrixTest` (E1), FieldAccess cost masking, approval policies with thresholds and maker-checker.
- **Contract first (correction 4):** **MB-7a** produces the permission catalogue generated from today's access maps
  (no behaviour change) **and** the API contract (OpenAPI in `docs/api/`, typed client) for `/api/auth/me`
  permissions, role and scope administration, before any dependent screen is built.
- **Subphases:** MB-7a catalogue + contract · **MB-7b** custom roles per workspace, built-in roles become templates ·
  **MB-7c** scopes (workspace, company, branch, warehouse, department, assigned, own) · **MB-7d** action and sensitive
  permissions (cost, margin, price change, discount, refund, tax settings, period close, stock adjust, salaries,
  customer export) · **MB-7e** delegation, expiry, effective-permission preview, role-change audit, escalation guard ·
  **MB-7f** role and permission administration UI (built against the merged MB-7a contract).
- **Depends on:** MB-0d (MB-7a); MB-2a (MB-7b); MB-28b (MB-7c); MB-7a + MB-7c (MB-7f; its custom-role editor follows MB-7b).
- **Acceptance:** generated test proves UI visibility equals server authorization for every route; a branch-scoped
  cashier cannot read another branch (scenario 7); escalation attempts fail closed.

### MB-8 Repairs and service management — P1, R2 (phone/electronics profile)
- **Change:** full lifecycle per section V1.0 plus: consent, outsourced repairs, QC step, repeat-repair link,
  uncollected-device policy, collection signature, profitability and technician reports; device passcodes never
  stored readable (not stored at all by default; optional encrypted field with access audit).
- **Depends on:** MB-6b (IMEI, warranty), MB-4b (photos), MB-7c (Technician scope), MB-20b (notifications), POS for payment. **Release:** R2.
- **Acceptance:** intake → diagnosis → approval → parts → QC → collection → payment in one flow with stock and ledger
  postings; warranty repair costs no customer money and posts to warranty expense.

### MB-9 Food service, bakery and restaurant — P1, R3 (café profile)
- **Change:** menu categories and images, modifiers with pricing and rules, recipes with versions and yields
  (reusing BOM engine), ingredient deduction **once** per configured trigger (sale, preparation or production),
  wastage, dine-in/takeaway/delivery, tables, transfers, split/combined bills, kitchen and barista displays, allergens,
  food-cost reports; bakery production plan from orders + par levels; extends V89 cake orders and deposits.
- **Depends on:** MB-6a, MB-10b, MB-27d. **Release:** R3. **Acceptance:** status changes never double-deduct ingredients (test);
  food cost per item reconciles to stock movements.

### MB-10 Production-grade online retail and POS — P1, R1
- **Exists:** most POS core (section 2.4, E1 + E2). **Online first (correction 6):** MB-10 has **no dependency on
  MB-29**; offline selling is built only on top of a stable online POS.
- **Subphases:** **MB-10a** control fixes: refund method tied to original tender (`PosReturnService.java:599`),
  quantity reductions logged as voids (`CurrentSale.tsx:165-181`), supervisor rules for voids and no-sale, PIN lockout
  persisted and audited · **MB-10b** QR payments (manual reference verification unless an MB-20c adapter is in R1 per D13), wholesale/customer prices, cash drops, cashier switch UI, image grid,
  quotation conversion (when MB-17 quotations exist) · **MB-10c** promotions (R1 if D23), gift cards/vouchers and
  loyalty (R2) · **MB-10d** hardware adapter layer and **tested compatibility matrix** for the pilot's devices ·
  **MB-10e** receipt recovery: a printer failure never repeats or cancels a posted sale.
- **Depends on:** none (MB-10a, MB-10e); MB-6e, MB-6g, MB-27d (MB-10b); MB-10a + MB-27d (MB-10c); MB-10a (MB-10d).
- **Acceptance:** scenarios 1, 2, 5 pass; every device in the matrix passes its script; existing POS tests stay green.

### MB-11 Configurable business data — P0/P1, R1 (MB-11c–e R4)
- **Subphases:** **MB-11a** typed settings store with documented defaults, precedence (platform → profile → workspace →
  company → branch → register → user), validation and version history — **delivered before MB-5 (correction 5)** ·
  **MB-11b** gap-free numbering series per company, document type, branch and fiscal year (was EP-2c) — P0 for tax
  invoices · **MB-11c** custom fields · **MB-11d** (R1) legally required document templates: fixed tax-invoice, credit/debit-note,
  receipt and statement layouts with workspace/company details and logo, protected mandatory fields, per-register receipt
  header/footer · **MB-11f** (R4) advanced template editor for documents, e-mails and receipts with allow-listed fields · **MB-11e** saved views, filters, columns, widgets, menu order.
- **Depends on:** MB-28a (MB-11a, company level); MB-11a + MB-28a (MB-11b); MB-7d (MB-11c); MB-11a + MB-11b + MB-27b + MB-3a (MB-11d); MB-11a (MB-11e); MB-11d (MB-11f).
- **Acceptance:** concurrent invoice posting yields gap-free numbers; a template cannot remove mandatory tax-invoice
  fields; custom fields respect permissions in UI, API and exports.

### MB-12 Platform owner console and customer lifecycle — P0, R1 (admin-created onboarding)
- **Subphases:** MB-12a lifecycle states and read-only mode (depends MB-1c) · MB-12b support access (MB-12a, MB-7a) · MB-12c export and offboarding (MB-31b) · MB-12d limits and metering (MB-12a).
- **Exists:** operator console, provisioning, plans, suspend/reactivate (V42), licensing (V36), paused V54 billing.
- **Change:** lifecycle states provisioning → active → overdue → suspended (read-only) → cancellation pending →
  terminated, with grace periods; limits (users, branches, registers, storage); usage metering; domains; support
  access that is authorized, time-limited, reason-based, least-privileged, audited and revocable (no invisible
  impersonation); announcements; workspace health; explicit export and offboarding; no automatic data deletion on
  non-payment; self-sign-up only after MB-1/2 and abuse controls.
- **Acceptance:** suspension makes a workspace read-only without data loss; support access appears in the
  customer's audit log; export produces a complete, verifiable package.

### MB-13 Follow-on modules — P2
Payroll, sales/field app and quotations move to MB-18, MB-21 and MB-17 (kept here as an alias so V1.0 references
stay valid).

### MB-14 Production hosting and operations — P0, continuous
- **Subphases:** **MB-14a** environments local/test/staging/demo/production (no real customer data in demo),
  reproducible infrastructure in the repo, secrets outside the repo, network restrictions, liveness and readiness
  endpoints, structured JSON logs with tenant and correlation IDs, error monitoring, metrics incl. per-tenant request,
  DB, queue, storage, certificate and disk, per-tenant rate limits and quotas, build version in the app · **MB-14b**
  progressive deploy and rollback runbook; migration-failure procedure (scenario 11) · **MB-14c** cloud vs on-prem
  responsibility matrix · **MB-14d supply-chain security (correction 13):** SBOM (CycloneDX for Maven and npm) per
  release; dependency scanning (Dependabot or OWASP dependency-check + `npm audit`); SAST (CodeQL); secret scanning in
  CI and pre-commit; container image scanning (e.g. Trivy) with pinned base images; reproducible builds from lockfiles
  (`npm ci`, Maven wrapper); **protected `main`** (required status checks and reviews, no force push, signed or verified
  commits where practical — see D24 for slot-reservation commits); restricted deployment credentials (short-lived OIDC
  or per-environment keys, least privilege, no personal tokens); **secret rotation** schedule and runbook for DB
  passwords, SMTP, provider keys, MFA encryption key and signing keys.
- **Depends on:** MB-0c.
- **Acceptance:** staging mirrors production; a failed release rolls back within the RTO; alerts reach a named person;
  every release has an SBOM and clean critical scans; a secret rotation drill completes without downtime.

### MB-15 Workflow and approval engine — P2
Generalises existing approval policies (V8 onward): configurable transitions, thresholds, delegation, escalation,
reminders, versioning. Depends on MB-7, MB-20 notifications. No duplicate of existing approvals: migrate them.

### MB-16 Advanced finance — P2
Exists: GL, AR, AP, bank rec, statements, close, year-end, cash flow, costing, taxes. Add: fixed assets and
depreciation runs, budgets, cost centres (MB-28 dimension), multi-currency with rates and revaluation,
consolidation and intercompany elimination. Depends on MB-28, MB-27.

### MB-17 CRM — P2
Leads, opportunities, communication history, **quotations** (convert to SO/POS), contracts, support tickets,
customer portal. Depends on MB-7, MB-11.

### MB-18 HRM and payroll — P2 (P1 if the pilot needs payroll)
Extends V82. Payroll with effective-dated rules (EPF/ETF/APIT per MB-30), overtime, loans, expenses, payslips,
ledger posting, self-service. Requires accounting/legal review.

### MB-19 E-commerce — P3
White-label storefront, catalogue, cart, click-and-collect, online payments (MB-20), delivery, stock sync.

### MB-20 Integration centre — MB-20a P0 (R1), rest P1/P2
- **MB-20a Minimal e-mail infrastructure (correction 3) — before MB-2b:** SMTP adapter behind an interface, first
  production consumer of the V87 outbox (tenant context per MB-1e), plain transactional templates (activation,
  invitation, verification, password reset, security alerts), per-workspace sender name, platform sender domain with
  SPF/DKIM/DMARC, bounce/complaint handling, rate limits, local mail catcher for development, delivery log without
  message secrets. Depends on MB-1e and MB-14a.
- **MB-20b** SMS/WhatsApp adapter (provider per D14) · **MB-20c** payment adapters — **R1 only if integrated QR/card payments are offered (D13)**, otherwise R4 — (hosted/tokenized only, no card data or
  CVV stored; uses MB-27d states) · **MB-20d** versioned public API and signed webhooks (deduplicated, bounded retries) ·
  **MB-20e** banks, delivery, hardware integrations.

### MB-21 Mobile and offline operations — P2
Installable PWA, mobile warehouse, scanning, field sales, offline counting. POS offline is MB-29.

### MB-22 Reporting and BI — P2
Builds on assistant reports (V71) and dashboards: configurable dashboards, report builder, scheduled reports,
permission-aware exports, KPIs; read replica or reporting role so heavy reports do not starve POS (scenario 17).

### MB-23 Data migration and import centre — P0, R1 (MB-23a import centre depends MB-11a, MB-6a, MB-4b; MB-23b opening balances and reconciliation depends MB-23a, MB-27f)
Exists: CSV import with dry run for items, partners, opening stock (V8). Add: Excel, templates, column mapping,
images, batches/serials, opening AR/AP/GL balances, prices, employees, duplicate detection, row errors, progress,
audit, retry, all-or-nothing batches, reconciliation report that must balance before go-live.

### MB-24 AI and automation — P3
Extends V63–V71: tenant-isolated search, NL reporting, forecasting, stock recommendations, anomaly detection. Never
bypasses permissions or posts transactions without explicit approval; external providers only under an approved
privacy policy (opt-in exists).

### MB-25 Industry expansion — P3
Hardware, clothing (size/colour matrices via MB-6 variants), wholesale, services, others — driven by real demand.

### MB-26 Enterprise quality assurance — P0, continuous
Test strategy in section 15 enforced in CI per phase; independent review for security/finance changes.

### MB-27 Financial and transaction integrity (foundation) — P0, R1
- **Why / problem:** random fiscal numbers, missing TRUNCATE guards, no invoice party snapshots, tenant-wide lock without
  retry, no payment states, little finance concurrency testing.
- **Subphases:** **MB-27a** TRUNCATE guards on journals and stock ledger · **MB-27b** party/price/tax snapshots on posted
  commercial documents · **MB-27c** unique external references (receipts, bank refs, provider transaction and event
  IDs) · **MB-27d** payment lifecycle, settlement reconciliation, partial refunds, chargebacks (§6) · **MB-27e**
  benchmark of the tenant lock on small/medium/large tenants, then granular locks + bounded retry only if justified ·
  **MB-27f** daily reconciliation report (§6) · **MB-27g** concurrency and retry test pack (§15) · **MB-27h** backdating
  approval window. Numbering itself is MB-11b.
- **Depends on:** none (27a, 27b, 27c, 27f, 27g, 27h); MB-27c (27d); MB-14a (27e, needs a load environment).
- **Acceptance:** retry and concurrency tests produce zero duplicate postings; reconciliation balances on all demo
  workspaces; reprinting an old invoice after editing the customer shows the original details (scenario 26).

### MB-28 Organization and company structure (new foundation; absorbs EP-2) — P0, R1 (MB-28a rebased V72 depends MB-0b; MB-28b branches/departments/cost centres and MB-28c site-correct stock depend MB-28a)
- **Exists:** EP-2a V72 on `phase2-ep2` (companies, memberships, company switch, per-company periods).
- **Change:** re-reserve above the top slot, rebase V72 onto main (it was built against main of 11 December, before
  V79–V96), add branches/business units/departments/cost centres (EP-2b), site-correct stock (EP-2d), in-transit
  transfers, branch prices and hours, intercompany basics, simple-mode defaults (section 4).
- **Depends on:** MB-0b (slot release). Can run alongside MB-1: company is a permission scope, not an RLS
  boundary, so RLS policies stay on `tenant_id` only. **Acceptance:** existing single-company workspaces migrate with no visible change; a
  two-branch workspace keeps separate stock, prices and numbering.

### MB-29 Offline POS and synchronization — P1, R2 by default (R1 only if D22 says the pilot needs it)
- Built **on top of** a stable online POS; MB-10 does not depend on it (correction 6). Policies in §8.
- **Subphases:** **MB-29a** device registration and revocation (extends MB-2f) · **MB-29b** register stock
  allocations (central reservation per device) · **MB-29c** cached catalogue, price and tax versions · **MB-29d** durable,
  encrypted, device-scoped queue with device-generated IDs used as idempotency keys · **MB-29e** sync, duplicate
  prevention, pending/failed indicators, manual reconciliation screen, stock-exception workflow (§8) · **MB-29f** limits,
  safe updates and recovery export.
- **Depends on:** MB-10a, MB-10b, MB-2f, MB-6c, MB-27d.
- **Acceptance:** scenarios 6 and 14 pass; no duplicate or lost sale across logout, app update, reconnect and replay;
  stock exceptions follow §8 accounting rules.

### MB-30 Sri Lankan localization and compliance — mandatory part P0 (R1), optional part P1/P2
**Mandatory (legal) — status "not claimed" until a qualified Sri Lankan accountant/lawyer signs off (correction 24):**

| Requirement | Builds on | Exists |
|---|---|---|
| Tax invoice content and **sequential numbering** | MB-11b, MB-27b, MB-11d protected fields | 🔧 |
| VAT and SSCL calculation, exempt and zero-rated supplies, effective-dated rates, returns | V25, V41, V71 | ✅ E1 (legal review pending) |
| Credit and debit note formats linked to the original invoice | V26, V27 | ✅ E1 (format review pending) |
| Record retention for financial and tax records; deletion never removes them | MB-12c, MB-31 | ❌ policy |
| Personal Data Protection Act obligations: privacy notice, lawful purpose, data-subject requests, export, lawful deletion, breach notification, processor agreements, hosting location | MB-12c, MB-32 | ❌ |
| Payroll statutory (EPF, ETF, APIT) — **only if payroll is offered** | MB-18 | ❌ |

Current IRD and Data Protection Authority guidance must be re-read at phase start; rates and rules are stored as
effective-dated configuration, never hard-coded.

**Optional configuration:** Tamil UI (Sinhala exists partially), date/number/phone/address formats, document wording
beyond legal fields, language per document, local holiday calendars.
- **Depends on:** MB-11b, MB-27b (invoices); MB-12c (privacy); MB-5d (Tamil terminology).

### MB-31 Backup and disaster recovery (new; split from MB-14) — P0
See section 9.

### MB-32 Customer support and operational maintenance (new) — P0 before pilot
See section 18.

## 8. Offline operating policies (MB-29) — revised V2.1, owner approval required (D15)

Offline devices cannot guarantee real-time central stock consistency during a network partition. The policies below
therefore **prevent overselling by default** instead of reconciling it afterwards.

### 8.1 Selling rules

| Topic | Default policy |
|---|---|
| Eligible devices | Registered, non-revoked devices only; cashier signed in online on that device within the last 12 h |
| Stock | Sell only from the **register allocation**: quantities of specific items/lots reserved centrally for the device while online (existing reservations mechanism). Items without allocation cannot be sold offline. Selling beyond allocation is **off** and can only be enabled per item category by the owner (D15) |
| Serialized / IMEI items | Only serials allocated to the device before going offline |
| Limits | Max offline duration 12 h; max 200 queued sales; max total queued value and max single-sale value per register (set per workspace, e.g. LKR 250,000 / 25,000); when any limit is reached the device stops selling |
| Prices, promotions, tax | Cached versions only; each sale stores the version used; versions older than 24 h block selling |
| Payments | Cash only by default. Card/QR only where the terminal/provider explicitly supports offline authorization (D13); otherwise blocked. Uncertain payments are never marked paid |
| Refunds and returns | **Disabled offline by default.** Optional (owner): cash refunds against receipts issued by the same device in the current session, below a per-refund limit, with a manager PIN verified against a cached, expiring hash |
| Store credit, gift cards, loyalty, on-account, pickups | Online only |
| Discounts and overrides | Only within the cashier's offline discount limit; overrides needing a second person are blocked |
| Disabled user / revoked device | Takes effect at next sync; sales made before revocation are accepted and flagged for review |
| Invoice numbering | Pre-allocated numbering block per device (gap-free within the block), subject to the legal review in MB-30 |

### 8.2 Durability and recovery

- The queue lives in IndexedDB scoped to the **device registration**, not the user session, encrypted with a device key;
  sign-out **does not** clear it, and signing out is blocked (with an explanation) while unsynced sales exist unless a
  manager confirms.
- Application updates are deferred while the queue is non-empty (service worker waits; no forced reload); queue schema is
  versioned and migrated forward on update.
- Every queued sale is also written to an append-only local journal; the device can export an encrypted recovery file
  that a manager imports centrally (deduplicated by device transaction ID).
- Register close and session end require a completed sync, or record the unsynced count and value on the Z report.
- Device loss before sync: sales are lost unless the recovery file exists; printed receipts can be entered centrally by
  a manager as **late entries** with reference, reason and approval. This residual risk is documented for customers.

### 8.3 Inventory and accounting rules for offline conflicts (correction 10)

Sync posts each queued sale in its original order, dated in the business day and register session it occurred in,
through the normal online posting path (same idempotency key = device transaction ID).

| Conflict at sync | Inventory rule | Accounting rule |
|---|---|---|
| None (allocation covers the sale) | Issue from the allocated lots (FEFO within the allocation); release the consumed reservation | Normal: revenue, tax, tender, COGS at lot cost in the sale's period |
| Allocated lot was recalled, quarantined or expired centrally after allocation | Goods have already left: issue from that lot anyway; raise a recall/traceability case with the customer receipt | Normal posting; recall case tracked separately |
| Allocation was reduced centrally while the device was offline | Not allowed: allocations cannot be reduced while a device is offline except by revoking the device; revocation sales still post from the original allocation | Normal posting |
| Sale exceeds allocation (only possible where the owner enabled over-allocation, §8.1) | Issue all available stock at the register's location; the uncovered quantity becomes a **stock exception** record (item, quantity, sale, device). **No negative stock is ever posted.** | Revenue, tax and tender post at sync. COGS for the uncovered quantity is **not** estimated; it posts when the exception is resolved |
| Exception resolution (manager, with reason and approval) | (a) count adjustment that finds the stock, or (b) transfer from another location, then the deferred issue posts | Adjustment/transfer and the deferred COGS post together on the resolution date, referencing the original sale. **Period close is blocked while exceptions for that period are open** (checklist item), so COGS lands in the correct period |
| Serialized item already sold elsewhere | Cannot happen with serial allocation; if detected, sale posts and a serial conflict case blocks the serial until resolved | Normal posting; case resolution may require a return or write-off with approval |

## 9. Backup and recovery architecture (MB-31)

| Level | Design | Exists |
|---|---|---|
| Platform | Encrypted base backups + continuous WAL archiving to off-site object storage → point-in-time recovery; object-storage versioning/backup; configuration backup; integrity checks; monthly restore drill | Windows encrypted backups, check-backups, V62 monitor (🟠 E1 for scripts' tests); WAL/PITR ❌ |
| Workspace | Tenant-aware logical export (rows + files + manifest + checksums) and controlled restore (below) | ❌ |
| On-prem | Existing V35 scripts and restore drill | 🟠 verified on Windows |
| Offline devices | Unsynced queue + recovery file (§8.2) | ❌ |

**Workspace restore procedure (MB-31b, correction 12)** — never restore the whole production database to recover one workspace:

1. **Request and approval:** reason, target point in time, scope (whole workspace or selected objects), customer and
   owner approval recorded.
2. **Maintenance mode** for that workspace only: sign-ins blocked with a notice, API writes refused, POS devices told to
   stop selling (offline queues keep their sales), background jobs for the workspace paused. Other workspaces keep running.
3. **Pre-restore backup:** a full logical export of the workspace's current state, retained for at least 90 days.
4. **Isolated restore:** the target snapshot is restored into a separate recovery environment, never directly into production.
5. **Validation there:** referential integrity, journal balance, stock ledger vs balances, subledger vs GL, document counts and
   numbering continuity, file manifest checksums.
6. **Delta analysis:** every transaction and master-data change in production **after** the restore point is listed.
   Newer legitimate transactions are **never silently overwritten**: either the restore is selective (only the lost or
   damaged objects are copied back and merged) or, for a full rollback, the delta is exported and re-entered/re-posted
   under approval, keeping new document numbers.
7. **Apply** the approved plan in one controlled operation; numbering series continue from the highest number ever issued.
8. **Reconciliation** after apply (same checks as step 5) and customer sign-off; audit history preserved, including the
   restore event itself.
9. **Exit maintenance mode**; offline devices sync; incident record closed (MB-32).

Objectives are in §16 and must be approved together with hosting and support (D9–D11).

## 10. Customer onboarding strategy

1. **Admin-created workspaces first** (operator console): choose plan, business profile, subdomain, branding.
2. Guided setup checklist from the profile (company, tax registration, branch, registers, users, numbering, templates).
3. Import centre (MB-23): templates → mapping → dry run → import → reconciliation report signed by the customer.
4. Hardware check against the compatibility matrix; training; pilot day with support on call.
5. Optional public self-sign-up only after MB-1, MB-2, MB-12 and abuse controls are verified.

## 11. Dependency graph (derived from section 20)

R1 critical path. Arrows mean "must be merged before". Subphases not shown depend only on their parent's first subphase.

```
MB-0g (credential hotfix, immediate)      MB-0a V96   MB-0b slot release   MB-0c CI   MB-0d ADRs
                                             │             │                │          │
          ┌──────────────────────────────────┤             │                │          │
          ▼                                  ▼             ▼                ▼          ▼
MB-1a ◄── MB-0d        MB-1b ◄── MB-0a      MB-28a ◄── MB-0b       MB-14a ◄── MB-0c   MB-7a ◄── MB-0d
   └──────┬──────────────┘                     │                      │   └► MB-14d       │
          ▼                                    ├─► MB-28b ─► MB-28c   ├─► MB-31a          │
        MB-1c ─► MB-1e ─► MB-20a ◄─ MB-14a     ├─► MB-11a ─► MB-11b   └─► MB-27e          │
          │                 │                  │      │                                   │
          ├─► MB-1g         │                  │      └───────────────► MB-5a ◄───────────┤
          ├─► MB-2d ─► MB-2e│                  │                          ▲   (also MB-3a)│
          ├─► MB-4a ─► MB-4b/4c                │                                          │
          ├─► MB-12a ─► MB-12b ◄────────────── │ ─────────────────────────────────────────┤
          └─► MB-2a ◄──────────────────────────┘                                          │
                │  └─► MB-1d    └─► MB-2b ◄── MB-20a                                      │
                ├─► MB-2c ─► MB-2f ◄── MB-10a                                             │
                └─► MB-7b ◄── MB-7a ; MB-7c ◄── MB-7a + MB-28b ; MB-7f ◄── MB-7a + MB-7c ─┘

MB-27a/b/c/f/g/h (no deps) ─► MB-27d ─► MB-10b, MB-10c
MB-27b ─► MB-6a ─► MB-6d, MB-6e (◄ MB-28b) ;  MB-28c ─► MB-6c ;  MB-4b ─► MB-6g
MB-10a, MB-10e (no deps) ─► MB-10d
MB-11a + MB-6a + MB-4b ─► MB-23a ─► MB-23b (◄ MB-27f)
MB-31a + MB-1c + MB-4a ─► MB-31b ─► MB-12c ─► MB-30b
MB-11b + MB-27b ─► MB-30a
MB-5a ─► MB-5b, MB-5c, MB-5d ; MB-5c + MB-6a + MB-6e + MB-10a ─► MB-5f (retail/grocery profile)
MB-3a ◄ MB-0a ; MB-3c ◄ MB-3a + MB-11a + MB-4a ; MB-3d ◄ MB-3a + MB-20a ; MB-3e ◄ MB-3a + MB-2d

R1 launch (§17) needs all R1 rows in §20 at "Released" on staging + human reviews.
R2: MB-6b ─► MB-8 ; MB-10a/b + MB-2f + MB-6c + MB-27d ─► MB-29 ; MB-10c gift cards/loyalty.  R3: MB-6 + MB-10 + MB-27 ─► MB-9.
```

No cycles: MB-10 does not depend on MB-29; MB-1 does not depend on MB-2; MB-5 depends on MB-11a, never the reverse.

## 12. Release scope, waves and parallel development schedule

### 12.1 First commercial release (R1) — minimum, not the full roadmap (correction 18)

R1 = a secure, reliable platform plus **one complete profile: general retail and grocery** (correction 19), with every
existing manufacturing feature preserved (the full existing test suite and the manufacturing demo must stay green).

| R1 includes | R1 excludes (later releases) |
|---|---|
| MB-0 all · MB-1 a–g + MB-1d · MB-2 a–g (MB-2h optional) · MB-3 a–e · MB-4 a–e · MB-5 a–f (retail/grocery) · MB-6 a, c, d, e, g · MB-7 a, c, d, f (b, e if time) · MB-11d legal templates · MB-20c if D13 integrated · MB-10 a, b, d, e (+ promotions if D23) · MB-11 a, b · MB-12 a–d · MB-14 a–d · MB-20a · MB-23 a, b · MB-26 · MB-27 a–h · MB-28 a–c · MB-30a (mandatory) + MB-30b · MB-31 a, b · MB-32 | **R2 electronics and repairs:** MB-6b serial/IMEI/warranty, MB-8 repairs, MB-29 offline POS (unless D22), MB-10c gift cards/loyalty, MB-20b SMS. **R3 food:** MB-9. **R4+ enterprise roadmap:** MB-6f valuation methods, MB-11c, MB-11e, MB-11f advanced editor, MB-15 workflow engine, MB-16 advanced finance, MB-17 CRM, MB-18 payroll, MB-19 e-commerce, MB-20c–e, MB-21 mobile, MB-22 BI, MB-24 AI, MB-25 industries, MB-30 optional part |

### 12.2 Waves

Assignments follow the suggested roles (Codex: integration, migrations, security, infrastructure, verification;
Claude A: backend, finance, inventory; Claude B: frontend, white-label, administration, E2E). Existing valid claims win.
Every row depends only on rows in earlier waves or earlier in the same agent's column (checked against §20).

| Wave | Codex | Claude A | Claude B | Exit criteria |
|---|---|---|---|---|
| 0 | **MB-0g** credential hotfix; MB-0a V96; MB-0e branch archive (after D21) | MB-0b EP-2 slot release (after env check) | MB-0c CI web tests; MB-0d ADRs; MB-0f ownership | MB-0 acceptance |
| 1 | MB-1a → MB-1b → MB-1c → MB-1e → MB-1g; MB-14a | MB-27a, b, c, f, g, h; MB-28a → MB-28b | MB-7a catalogue + API contract; MB-10a; MB-10e; MB-1f; MB-32a drafts | RLS on; integrity tests green; contracts merged |
| 2 | MB-20a; MB-2d → MB-2e; MB-4a → MB-4b, 4c; MB-14d; MB-31a | MB-2a → MB-1d; MB-11a → MB-11b; MB-27d; MB-28c | MB-7c, MB-7d (backend with Claude A review); MB-3a → MB-3b; MB-10d hardware matrix | Hosts, persons, files, numbering, mail live on staging |
| 3 | MB-2b; MB-2c; MB-2g; MB-12a → MB-12b; MB-31b; MB-14b, MB-14c | MB-6a → MB-6d, 6e; MB-6c; MB-27e; MB-23a | MB-7f UI; MB-3c, 3d, 3e; MB-11d legal templates; MB-5a (schema reviewed by Claude A) | Provision → brand → configure works end to end |
| 4 | MB-2f; MB-12c, 12d; MB-4d, 4e; MB-30b; MB-2h (optional) | MB-6g → MB-10b; MB-10c promotions (if D23); MB-23b; MB-30a; MB-7b → MB-7e (if time, else R2) | MB-5b, 5c, 5d, 5e, **5f retail/grocery profile**; full E2E and white-label checklist | Complete retail/grocery profile on staging |
| 5 | Launch gates (§17): external human pen test support, restore drill | Accountant review support, pilot data migration and reconciliation | Training material, user/admin guides | §17 signed → pilot |
| 6 (R2) | MB-20b SMS; MB-29 (offline) | MB-6b, MB-8 repairs | R2 UI, MB-10c gift cards/loyalty | R2 profile launch gates |
| 7 (R3+) | MB-20c–e, MB-22 infra | MB-9, MB-16, MB-18 | MB-9 UI, MB-17, MB-19, MB-21 | per release |

Rules: **a subphase starts only when every dependency in its §20 row is Merged, even if both are in the same wave or
assigned to the same agent; a wave can therefore finish late but never out of order**; one profile is delivered complete before the next starts; MB-14 and MB-26 run in every wave; security and
financial work is reviewed by a different agent before merge and by humans before launch (§17).

## 13. Migration coordination rules

Existing rules in AGENTS.md stay. Additions:

1. **Never edit an applied migration.** Applied means: on `main`, or applied to any supported environment (hosted,
   staging, demo shown to customers, customer on-prem).
2. **Renumbering** is allowed only for migrations that were never applied to a supported environment. Otherwise
   write a forward migration and, if needed, a documented `flyway_schema_history` reconciliation.
3. **Stranded reservations (correction 20):** V72–V75 (EP-2, reserved 11 December) are below main's top and cannot merge
   with `outOfOrder=false`. Git history shows V72 only on `phase2-ep2`, but **Git history alone is not proof**. Before the
   EP-2 owner releases the slots, run and record in `docs/VERIFICATION.md`:
   - an inventory of supported environments (hosted production, staging, customer-facing demos, every customer on-prem
     installation from the V35/V44 installer) confirmed by the owner (D25);
   - in each one: `SELECT version, description, installed_on FROM flyway_schema_history WHERE version IN ('72','73','74','75');`
     — expected result: no rows;
   - local developer and agent demo databases that ran `phase2-ep2` are declared disposable and recreated.
   Only if every check returns no rows are V72–V75 marked "released (superseded by MB-28)". If any environment applied
   them, MB-28 instead ships a forward migration that adopts the existing objects plus a documented
   `flyway_schema_history` reconciliation for that environment. **Status 15 December 2026: not verified** (no deployed
   environment access and no `psql` on the audit machine).
4. **Superseded branches:** `phase5-v85` (old scale labels, duplicate V85) and `phase3-v37-sites` (duplicate V37) must
   not be merged; archive after owner confirmation.
5. **Code-only versions** (e.g. V90, V92–V95) keep their number in the slot table even without a migration file.
6. **Expand and contract** for every breaking change (users → memberships, user FKs → tenant-aware FKs, item types,
   numbering): add new structures, dual-write/backfill, switch reads, remove old ones in a later slot.
7. **Before merge:** `flyway validate` + full migrate on an empty DB + upgrade from the previous release snapshot with
   demo data (as done for V87→V88 and V89→V91).
8. A higher slot never merges ahead of a reserved lower slot unless the lower owner releases it in the slot table.

## 14. Three-agent coordination

- **Source of truth:** committed repository documents — `AGENTS.md` claims, this plan's status table, the slot table
  in `services/erp-api/README.md`, `docs/VERIFICATION.md`. Local hand-off files (`.claude/codex-handoff.md`) are
  helpers only.
- **Per phase:** own git worktree, own branch `phase<x>-v<N>` (or `mb<N>-v<slot>`), reserved slot pushed to `main`
  first, explicit file ownership listed in the claim row, deliverables and dependencies written in the claim.
- **Hot spots:** only the wave's integration owner edits shared files; others send a patch request in the claim
  thread or hand-off.
- **Independent review:** security (MB-1, MB-2, MB-4, MB-7) and financial (MB-27, MB-11b, MB-16, MB-29) changes need
  approval from a different agent/account plus green CI before merge. No agent approves its own critical work.
- **Status updates:** whoever changes state updates section 20 in the same commit.
- **Contract first (correction 4):** a phase that has both API and UI work merges its API contract (OpenAPI document in
  `docs/api/`, typed client, example payloads, error codes) before dependent screens start; UI work may use mocks of a
  merged contract only. Contract changes after that need the consuming agent's agreement.

## 15. Production acceptance testing

Mandatory test types per phase as applicable: unit, integration, PostgreSQL integration (embedded Postgres exists),
API contract, browser E2E (Brave walkthrough stays mandatory, plus automated Playwright/CDP suites), authentication,
authorization (generated route matrix), cross-tenant, financial reconciliation, inventory reconciliation, payment,
concurrency, offline sync, hardware scripts, data migration, backup restore, upgrade compatibility, accessibility
(WCAG 2.2 AA), responsive, performance, security scanning (dependencies, secrets, SAST, DAST on staging).

Failure scenarios that must have automated tests before launch (owner phase in brackets):

| # | Scenario | Phase |
|---|---|---|
| 1 | Two cashiers sell the last unit | MB-27/MB-10 |
| 2 | Checkout retried after timeout | MB-27 (exists for POS) |
| 3 | Duplicate payment-provider notification | MB-20/MB-27 |
| 4 | Payment succeeds, app loses connectivity | MB-27d |
| 5 | Receipt printer fails after sale | MB-10e |
| 6 | POS loses internet mid-transaction | MB-29 |
| 7 | Cashier opens another branch | MB-7 |
| 8 | User requests another tenant's invoice or file | MB-1/MB-4 |
| 9 | Profile upgraded after months of use | MB-5 |
| 10 | Invalid or malicious upload | MB-4 |
| 11 | Deployment fails during migration | MB-14 |
| 12 | Background job restarts mid-processing | MB-27 (job queue tested) |
| 13 | Connection reused between tenants | MB-1 |
| 14 | Subscription expires with pending POS sales | MB-12/MB-29 |
| 15 | Admin edits a closed period | exists (V28/V69) — keep |
| 16 | One workspace restored while others run | MB-31 |
| 17 | Heavy report during POS rush | MB-22/MB-14 |
| 18 | Two registers sell the same IMEI | MB-6 |
| 19 | Tax rate changes, old invoices unchanged | MB-27b (rates exist) |
| 20 | Theme updated during active sessions | MB-3 |

Additional inventory and finance scenarios (correction 15), reusing existing tests where they exist:

| # | Scenario | Existing coverage to extend | Phase |
|---|---|---|---|
| 21 | Damaged customer return goes to quarantine, then write-off or rework with correct stock value | POS returns to quarantine (`PosReturnTest`), quality dispositions (V12) | MB-10a |
| 22 | Partial deliveries and partial invoicing of a sales order | Per-line partial dispatch (Logistics, V3–V9 tests) | MB-27g |
| 23 | Landed costs (freight, duty) added to receipt cost and stock value | ❌ new | MB-16 (R4); R1 test only if pilot imports goods |
| 24 | Valuation or standard-cost change at a period boundary posts a revaluation entry and keeps history | Standard cost versions (`StandardCostTest`) | MB-6f (R4) |
| 25 | Serialized item returned, inspected and resold; warranty and sale history kept per serial | ❌ new | MB-6b (R2) |
| 26 | Historical document accuracy: reprint invoice/receipt after customer, price, tax rate and logo changes shows original values | Tax rate snapshots (`TaxRatesTest`) | MB-27b, MB-3d |
| 27 | Subledger ↔ GL reconciliation after a day of mixed activity balances to zero | `PeriodCloseChecklistTest`, `DailyReconciliationTest`, `PosDailyReconciliationTest`, `DemoSeedChainTest` (every demo day) | MB-27f |
| 28 | Partial refund, second partial refund, attempt to exceed captured amount | POS returns limits (`PosReturnTest`) | MB-27d |
| 29 | Chargeback opened and lost after settlement | ❌ new | MB-27d |
| 30 | Settlement file with fees, missing and duplicate lines | Bank statement matching (`AutoMatcherTest`) | MB-27d |
| 31 | Concurrent receipt allocation to the same invoice from two users | `CreditControlTest` latch pattern | MB-27g |
| 32 | Offline stock exception resolved in the same period; period close blocked while open | ❌ new | MB-29 (R2) |

## 16. Measurable production targets (tiers) — reviewed together (correction 23)

Availability, RPO and RTO only mean something together with the hosting setup and who is on call. Two tiers are
proposed; the owner chooses one with the hosting budget and support model (D9, D11, D26). Neither is a customer
guarantee until demonstrated and commercially approved.

| Target | **Tier A — pilot** (one region, one app server + one DB server, WAL to off-site storage, business-hours support with best-effort evenings) | **Tier B — scale** (two app instances, primary + streaming standby DB, 24/7 on-call rota) |
|---|---|---|
| Monthly availability | 99.5 % (~3.6 h downtime) excl. announced maintenance | 99.9 % (~43 min) |
| RPO, hosted | ≤ 15 min (WAL archiving every ≤ 5 min) | ≤ 5 min (standby + WAL) |
| Platform RTO | ≤ 8 h within support hours; next business morning outside them | ≤ 2 h (standby promotion), 4 h full rebuild |
| Single-workspace restore (§9) | ≤ 1 business day | ≤ 8 h |
| On-prem | Customer's own backups; RPO = backup interval (default daily); vendor support in business hours | same |
| Offline POS devices | Data loss limited to unsynced sales without a recovery file (§8.2) | same |

Engineering targets for both tiers: lightweight API p95 < 500 ms; online POS sale posting p95 < 2 s excl. external
payment; barcode lookup p95 < 200 ms on reference hardware with a 50,000-item catalogue; 0 known cross-tenant critical
vulnerabilities; 0 duplicate postings in retry/concurrency tests; 0 unresolved critical reconciliation errors; WCAG 2.2
AA; OWASP ASVS L2. Load tests use small (1 branch, 2 registers), medium (5 branches, 15 registers) and large (30
branches, 100 registers) tenants with sustained load, checkout peaks, large imports and heavy reports together; the
current tenant-row lock is benchmarked first (MB-27e).

## 17. Production launch gates and pilot

No paying customer is onboarded until every applicable gate is signed in `docs/VERIFICATION.md`, each with the
evidence link and the name of the person who signed it:

1. Tenant isolation verified (RLS suite, connection-reuse tests, file access tests).
2. Authentication security verified; MB-0g fixed; MFA enforced for operators and admins.
3. Roles and permissions verified (generated route matrix).
4. Migrations validated (empty database, upgrade from previous release, `flyway validate`); V72–V75 environment check recorded.
5. Inventory accuracy verified (stock ledger vs balances, count test with the pilot's data).
6. Financial reconciliation verified (subledger ↔ GL, POS sessions ↔ journals, settlement ↔ clearing).
7. Payment processing verified with the real provider (no simulated terminal or drawer in real operations).
8. Backup and restore drill completed: platform PITR and one single-workspace restore.
9. Mandatory tax and invoice requirements (MB-30 mandatory table) reviewed.
10. Customer data imported and reconciled; opening balances signed by the customer.
11. POS hardware for the pilot tested against the compatibility matrix.
12. Monitoring and alerting enabled with named recipients.
13. Incident response and support responsibilities documented and assigned (MB-32).
14. Customer training completed.
15. **Independent human security review (correction 14):** a penetration test and configuration review by a qualified
    person or firm who did not build the system, with all critical and high findings fixed; only medium or lower findings may be formally accepted by the owner.
16. **Independent human accounting review:** a qualified accountant (Sri Lanka) reviews posting rules, tax calculation,
    invoice and credit-note formats, reconciliation reports and the pilot's opening balances.
17. **Owner approval recorded.**

AI-agent review (Claude or Codex) is required during development but **does not satisfy gates 15 and 16**.

**No-exception rule (V2.2):** any unresolved critical security vulnerability, any failing tenant-isolation test or
known cross-tenant defect, and any open financial-integrity defect (unbalanced or duplicate posting, stock/ledger
mismatch, numbering gap in a legal series, reconciliation error) blocks production deployment. These cannot be
waived, risk-accepted or deferred by anyone, including the owner; the only resolution is a verified fix.

Pilot: one customer, the complete retail/grocery profile, synthetic demo data kept separate, a 4-week stabilization
period with daily reconciliation before the next customer. No placeholder functions, simulated payments (the V94 demo
terminal and drawer are demo-only) or incomplete stock/accounting logic in real operations.

## 18. Customer support and operational maintenance (MB-32)

Support channels and hours; severity levels (S1 outage/data risk → S4 question) with response targets; escalation
path; security incident and breach response (incl. DPA notification duties after legal review); status page and
maintenance windows; release notes; version support policy (hosted: latest; on-prem: current and previous minor);
update procedures (hosted progressive deploy, on-prem installer upgrade with backup first); emergency fix process
that still follows migration and review rules; training; user, administrator and troubleshooting guides; business
continuity; offboarding with export.

## 19. Risk register

| # | Risk | Likelihood | Impact | Mitigation | Phase |
|---|---|---|---|---|---|
| R1 | Data leak between customers | Medium | Critical | RLS + role split + cross-tenant CI gate | MB-1 |
| R2 | Docker/hosted runs as DB superuser | High today | Critical | Role split before any hosted customer | MB-1b |
| R3 | Non-sequential tax invoice numbers | High today | High (compliance) | Numbering series | MB-11b |
| R4 | Ledger history truncated | Low | Critical | TRUNCATE guards | MB-27a |
| R5 | Reprinted invoice shows changed customer data | Medium | High | Snapshots | MB-27b |
| R6 | Workspace-wide lock limits busy stores | Medium | Medium | Benchmark then granular locks | MB-27e |
| R7 | Stranded V72–V75 block EP-2 forever | Certain today | Medium | Release + re-reserve | MB-0 |
| R8 | Profiles become code forks | Medium | High | Profiles as data, review rule | MB-5 |
| R9 | Three agents edit the same files | High | Medium | Hot-spot owner, small phases | §14 |
| R10 | Offline oversell / duplicate sync | Medium | High | Section 8 policies, idempotent sync | MB-29 |
| R11 | Unproven hardware compatibility claims | Medium | Medium | Tested matrix only | MB-10d |
| R12 | No PITR → up to 24 h data loss | High today | High | WAL archiving | MB-31 |
| R13 | Multi-instance impossible (in-memory sessions, rate limits, report store) | Certain today | Medium | Shared store | MB-2c/MB-14 |
| R14 | Compliance claims without legal review | Medium | High | Sign-off gate | MB-30 |
| R15 | Scope too large before first revenue | High | High | One complete profile first (wave 4) | §12 |
| R16 | Payment marked paid when outcome unknown | Medium | High | Payment state machine | MB-27d |
| R17 | Operator API returns plaintext temporary admin password | Certain today | High | Activation tokens now, e-mail later | MB-0g, MB-2b |
| R18 | Compromised dependency, image or leaked secret | Medium | Critical | SBOM, scanning, protected branches, rotation | MB-14d |
| R19 | Unsynced offline sales lost on device failure | Low (R2) | Medium | Durable queue, recovery file, sync limits | MB-29 |
| R20 | Launch on AI review alone | Medium | Critical | Human security and accounting gates | §17 |

## 20. Status table

One row per phase or subphase (correction 22). **This table is the authoritative dependency list.** Statuses: Planned ·
Reserved · In progress · Blocked · Implementation complete · Under review · Testing · Approved · Merged · Released.
Agent and reviewer columns are proposals until the agent claims the row in AGENTS.md. Slot and branch are filled at
reservation. **Evidence** names the test classes, CI run and `docs/VERIFICATION.md` section. **Prod-eligible** becomes
"yes" only after the row is Released on staging and its §17 gates are signed. Never overwrite another agent's valid claim.

| ID | Release | Pri | Status | Depends on | Agent | Slot | Branch | Owned files | Reviewer | Evidence | Blockers | Prod-eligible | Done |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| MB-0g | R1 | P0 | Merged 16 Dec 2026 | D1 | Claude (Opus backend + web agents; Sonnet fix agents) | V97 | `phase0-v97` | `operator/`, `platform/AccountActivation*`, operator web, `/activate` | independent Claude review (human review at gate 15) | `docs/VERIFICATION.md` V97 section | open owner questions: void pre-V97 temporary passwords; workspace-admin user reset still shows a temporary password | no | 16 Dec 2026 |
| MB-0a | R1 | P0 | Merged 16 Dec 2026 (pushed `72d94d7`) | — | Codex → Claude | V96 | `phase5-v96` | V96 files (hosted demo, branding) | Claude (lead review) | `docs/VERIFICATION.md` V96 section | client stack still uses DB superuser (fixed by MB-1b; blocks production) | no | 16 Dec 2026 |
| MB-0b | R1 | P0 | Planned | D1, D25 | Claude A (EP-2 owner) | — | — | slot table | Codex | — | env check §13.3 not done | no | — |
| MB-0c | R1 | P0 | Merged 16 Dec 2026 (pushed `72d94d7`) | D1 | Claude (Sonnet helper) | — | `phase0-ci` | `.github/workflows/` | Claude lead | CI now runs web format, web tests and chunk check; first GitHub run pending push | — | n/a | 16 Dec 2026 |
| MB-0d | R1 | P0 | Merged 16 Dec 2026 (pushed `72d94d7`) | D1 | Claude (Sonnet helper) | — | `phase0-adrs` | `docs/enterprise-upgrade/15-architecture-decisions.md` | Claude lead | ADR-E9 to ADR-E22 = MB-ADR-01 to 14 | — | n/a | 16 Dec 2026 |
| MB-0e | R1 | P2 | Planned | D21 | Codex | — | — | branches only | owner | — | owner confirmation | no | — |
| MB-0f | R1 | P0 | Merged 16 Dec 2026, POS handover 19 Dec 2026 | D1 | Codex, continuing Claude lead | — | `main` | `AGENTS.md` | — | AGENTS.md rule 12 | — | n/a | 16 Dec 2026 |
| MB-0h | R1 | P0 | Delivered 22 Dec 2026 (merged to main with V113; full API 1,263/0, web 528, Brave QA 44/44) | MB-0g | Claude lead (Opus backend + web agents) | V113 | `mb0h-v113` | `entitlements/modules.json`, `Entitlements`, `ModuleCatalog`, operator plans and workspace modules, web navigation | independent reviewer | — | none | no | — |
| MB-0i | R1 | P0 | Delivered 22 Dec 2026 (merged to main with V114; full API 1,263/0, web 528, Brave QA 44/44) | MB-0g | Claude lead (Opus backend + web agents) | V114 (reserved) | `mb0i-v114` | `operator/`, `OperatorUser`, `OperatorMfaService`, `PlatformAudit`, operator web, Caddy/nginx operator host | independent security reviewer | — | passkeys deferred (needs a dependency approval); console IP allow-list off until the owner gives addresses | no | — |
| MB-1a | R1 | P0 | Delivered 23 Dec 2026 (wave 23 Dec; full API 1,332/0) | MB-0d | Codex | — | `mb1a-tables` | `docs/database/TABLE_CLASSES.md`, `scripts/table-classes*.mjs`, `TableClassificationTest`, CI step | Independent reviewer (Claude review 23 Dec, findings fixed) | 235 rows / 234 relations at V114; `TableClassificationTest` 3/3 incl. probe test; `table-classes` node tests 6/6 (targeted runs 23 Dec) | full API suite at merge; MB-1c must enforce every tenant table in one change (rule switches on with `app_current_tenant()`) | no | — |
| MB-1b | R1 | P0 | Merged 21 Dec 2026 (`eeb98ea`; adapted to V98–V109; independent security review, no critical or high, medium findings fixed; API 1,070 tests, 0 failures, 2 skips; real Docker run still to prove) (Claude lead, carrying Codex's queue; Opus xhigh) | MB-0a | Claude A for Codex | — (no migration: Flyway `afterMigrate` callback) | `phase1-mb1b` | `compose*.yaml`, `infrastructure/docker/**`, `.env.example`, `scripts/backup.sh`, `scripts/restore-recovery.sh`, `lk.dexlanka.erp.deploy`, `db/callback/`, `DemoDatabase` (profile), test infrastructure (`TestDatabase`, `IntegrationTestBase`) | a different agent (security review, rule 6; done 21 Dec 2026) | `docs/VERIFICATION.md` MB-1b section; `RuntimeRoleTest`, `RuntimeRoleCheckTest`, `SchemaMigrateSettingsTest`; whole API suite runs as the runtime role | not yet run in Docker (init script, `migrate` service, adoption of a pre-MB-1b volume) | no | — |
| MB-1c | R1 | P0 | Built 24 Dec 2026 on `mb1c-rls`, awaiting review and merge (Claude, Opus) | MB-1a, MB-1b | Claude for Codex | V120 | `mb1c-rls` | `V120__row_level_security.sql`, `platform/TenantContext*`, `WorkspaceLookup`, `@SeedsWorkspace`, `@WorkspaceId`, workers (`jobs`, `outbox`, `licensing`, `PosPickupExpiryJob`), operator console, `docs/security/RLS.md`, `scripts/table-classes*.mjs` | Claude A + human (gate 15) | `tenancy.RowLevelSecurityTest`, `tenancy.TenantContextUsageTest`, `TableClassificationTest`; numbers in the merge note | demo profile still runs as the embedded superuser (RLS bypassed there); views need PostgreSQL 15+ for `security_invoker` (14 relies on FORCE on the owner); `tenants` has no own-row policy | no | — |
| MB-1d | R1 | P0 | Planned | MB-2a | Claude A | — | — | FK migrations (expand/contract) | Codex | — | — | no | — |
| MB-1e | R1 | P0 | Built 25 Dec 2026 on `tenancy-hardening`, awaiting review and merge (Claude, Opus) | MB-1c | Claude for Codex | V130 (no migration) | `tenancy-hardening` | `platform/TenantScope`, `jobs/`, `outbox/`, licensing, POS pickup expiry, demo rollover; inventory `docs/security/ASYNC_TENANCY.md`; guard `TenantContextUsageTest` | Claude A | — | — | no | — |
| MB-1f | R1 | P1 | Delivered 23 Dec 2026 (wave 23 Dec; full API 1,332/0) | — | Codex | — | `mb1f-storage` | web storage helper, owner scoping, offline queue and tests; 23 Dec: V110 theme cache (owner-bound session cache), V105 import mappings scoped | Independent reviewer | `691777f`, `fdd06bf`; vitest 579/579, static inventory tests | Test approval pending | no | — |
| MB-1g | R1 | P0 | Built 25 Dec 2026 on `tenancy-hardening`, awaiting review and merge (Claude, Opus); grows with every later phase | MB-1c | Claude for Codex | V130 (no migration) | `tenancy-hardening` | `src/test/.../tenancy/` (`CrossTenantHttpTest`, `CrossTenantBoundaryTest`, `AsyncTenantIsolationTest`) | Claude A | — | — | no | — |
| MB-2a | R1 | P0 | Planned | MB-1c, MB-28a | Claude A | — | — | `persons`, users migration, auth | Codex + human | — | — | no | — |
| MB-2b | R1 | P0 | Planned | MB-2a, MB-20a | Codex | — | — | invitation/recovery/verification | Claude A | — | — | no | — |
| MB-2c | R1 | P0 | Planned | MB-2a | Codex | — | — | session store, devices | Claude A | — | — | no | — |
| MB-2d | R1 | P0 | Planned | MB-1c | Codex | — | — | `workspace_domains`, host resolver, sign-in page | Claude B | — | — | no | — |
| MB-2e | R1 | P0 | Planned | MB-2d | Codex | — | — | cookie/host config | Claude A | — | — | no | — |
| MB-2f | R1 | P1 | Planned | MB-2c, MB-10a | Codex | — | — | POS devices, cashier switch | Claude B | — | — | no | — |
| MB-2g | R1 | P0 | Planned | MB-2a | Codex | — | — | `MfaPolicy`, operator MFA | Claude A | — | — | no | — |
| MB-2h | R1 opt. | P1 | Planned | MB-2d | Codex | — | — | domain verification, Caddy `ask` | Claude A | — | D3, D17 | no | — |
| MB-3a | R1 | P1 | Delivered 22 Dec 2026 (merged to main with V110; full API 1,263/0, web 528, Brave QA 44/44) | MB-0a | Claude B | V110 | `mb3a-v110` | `styles.css`, theme tokens | Codex | `WorkspaceThemeTest`, `themeTokens.test.ts`, `docs/VERIFICATION.md` V110 section | full API suite and browser QA run at merge | no | — |
| MB-3b | R1 | P1 | Delivered 23 Dec 2026 (wave 23 Dec; full API 1,332/0) | MB-3a | Claude B | — (no migration) | `mb3b-brand` | brand strings web + API: `features/branding/brand.ts` (workspace brand, monogram, tab title and favicon), sign-in style pages, loading/error pages, footer, Manufacturing-module wording and icon; `platform.PlatformBrand` (platform-only name, workspace-named TOTP issuer); neutral Ask ERP texts and prompts. Kept: super-admin console, licence messages (licensor), backup tooling, demo seeds, removable "Powered by" line (D5) | Claude A | `brand.test.tsx`, `PlatformBrandTest`, `MfaTest` issuer case | — | no | — |
| MB-3c | R1 | P1 | Planned | MB-3a, MB-11a, MB-4a | Claude B | — | — | theme editor | Codex | — | — | no | — |
| MB-3d | R1 | P1 | Planned | MB-3a, MB-20a | Claude B | — | — | PDF/receipt/e-mail branding | Claude A | — | — | no | — |
| MB-3e | R1 | P1 | Planned | MB-3a, MB-2d | Claude B | — | — | manifest, icons | Codex | — | — | no | — |
| MB-4a | R1 | P0 | Planned | MB-1c | Codex | — | — | `files/` store | Claude A | — | — | no | — |
| MB-4b | R1 | P0 | Planned | MB-4a | Codex | — | — | upload pipeline, scanning | Claude A + human | — | D9 (scanner host) | no | — |
| MB-4c | R1 | P0 | Planned | MB-4a | Codex | — | — | signed links, audit | Claude A | — | — | no | — |
| MB-4d | R1 | P1 | Planned | MB-4a, MB-31a | Codex | — | — | retention, backup | Claude A | — | — | no | — |
| MB-4e | R1 | P1 | Planned | MB-4a, MB-0a | Codex | — | — | logo migration | Claude B | — | — | no | — |
| MB-5a | R1 | P1 | Planned | MB-11a, MB-7a, MB-7d, MB-3a | Claude B | — | — | profile schema (`industry/`) | Claude A | — | — | no | — |
| MB-5b | R1 | P1 | Planned | MB-5a | Claude B | — | — | capability switches, disable rules | Claude A | — | — | no | — |
| MB-5c | R1 | P1 | Planned | MB-5a | Claude B | — | — | apply/preview/rollback | Claude A | — | — | no | — |
| MB-5d | R1 | P1 | Planned | MB-5a | Claude B | — | — | i18n catalogue | Codex | — | — | no | — |
| MB-5e | R1 | P1 | Planned | MB-5c | Claude B | — | — | onboarding checklist | Codex | — | — | no | — |
| MB-5f | R1 | P1 | Planned | MB-5c, MB-6a, MB-6e, MB-10a | Claude B | — | — | retail/grocery profile files | Claude A | — | D8 | no | — |
| MB-6a | R1 | P1 | Merged 20 Dec 2026 | MB-27b | Codex, continuing Claude lead | V104 | `phase6-v104` | item types (expand) | Independent reviewer | Focused API, migration and Brave catalogue checks passed; candidate CI [50579537553](https://github.com/rashmithaRKL/ERP/actions/runs/50579537553) | Phase 2 inventory acceptance remains open | no | 20 Dec 2026 |
| MB-6b | R2 | P1 | Delivered 22 Dec 2026 (merged to main with V112; full API 1,263/0, web 528, Brave QA 44/44) | MB-6a | Claude A | V112 (reserved) | `mb6b-v112` | serial/IMEI/warranty | Codex | — | — | no | — |
| MB-6c | R1 | P1 | Planned | MB-28c | Claude A | — | — | stock states, in-transit | Codex | — | — | no | — |
| MB-6d | R1 | P1 | Delivered 22 Dec 2026 (merged to main with V111; full API 1,263/0, web 528, Brave QA 44/44) | MB-6a | Claude A | V111 (reserved) | `mb6d-v111` | suppliers per item, reorder | Codex | — | — | no | — |
| MB-6e | R1 | P1 | Planned | MB-6a, MB-28b | Claude A | — | — | price lists | Codex | — | — | no | — |
| MB-6f | R4 | P2 | Planned | MB-27f | Claude A | — | — | valuation methods | Codex + human | — | — | no | — |
| MB-6g | R1 | P1 | Interim built 24 Dec 2026 (one photo per item in the database, V119; the MB-4a/4b file store, several images and variants remain) | MB-4b | Claude A | V119 | `product-images` | product images | Claude B | — | — | no | — |
| MB-7a | R1 | P0 | Delivered 23 Dec 2026 (wave 23 Dec; full API 1,332/0) | MB-0d | Codex | — | `mb7a-perms` | permission catalogue, scanner and cross-check tests, `docs/api/` contract, typed client `features/permissions/contract.ts` | Independent reviewer | `f95a995` catalogue regenerated on main `445c516` (726 routes, 544 permissions, 30 `platform.*` for the operator console); `3c9b6c0` contract 0.2.0 + typed client; `PermissionCatalogueTest` 9/9, `PermissionCatalogueCrossCheckTest` 5/5 (no contradiction with `RoleAccessMatrixTest`, `ReadAccess`, `modules.json`), contract vitest 3/3 | Every later branch that adds a route regenerates the catalogue (`-Dpermissions.write=true`) at merge; runtime differences listed in `API.md`, unchanged | no | — |
| MB-7b | R1/R2 | P1 | Planned | MB-7a, MB-2a | Claude A | — | — | custom roles | Codex + human | — | — | no | — |
| MB-7c | R1 | P0 | Planned | MB-7a, MB-28b | Claude B (backend reviewed) | — | — | scopes | Claude A | — | — | no | — |
| MB-7d | R1 | P0 | Planned | MB-7a | Claude B (backend reviewed) | — | — | sensitive permissions | Claude A | — | — | no | — |
| MB-7e | R1/R2 | P1 | Planned | MB-7b | Claude A | — | — | delegation, preview, audit | Codex | — | — | no | — |
| MB-7f | R1 | P1 | Planned | MB-7a, MB-7c | Claude B | — | — | role admin UI | Codex | — | — | no | — |
| MB-8 | R2 | P1 | Planned | MB-6b, MB-4b, MB-7c, MB-20b | Claude A | — | — | repairs module | Codex | — | — | no | — |
| MB-9 | R3 | P1 | Planned | MB-6a, MB-10b, MB-27d | Claude A | — | — | food service | Codex | — | — | no | — |
| MB-10a | R1 | P0 | Merged 17 Dec 2026 | — | Claude (Opus agents; Opus/Sonnet fix agents) | V99 | `phase10-v99` | POS control services, `features/pos` | independent Claude review (human review at gate 15/16) | `docs/VERIFICATION.md` V99 section | release note: no-sale approval on by default | no | 17 Dec 2026 |
| MB-10b | R1 | P1 | Planned | MB-6e, MB-6g, MB-27d | Claude A | — | — | QR, prices, cash drops, image grid | Claude B | — | — | no | — |
| MB-10c | R1 (promotions) / R2 | P1 | Planned | MB-10a, MB-27d | Claude A | — | — | promotions, gift cards, loyalty | Codex | — | D23 | no | — |
| MB-10d | R1 | P1 | Merged (receipt adapter) 1 Jan 2027 | MB-10a | Codex | V137 | `phase10-v137` | receipt printing in `features/pos/`, `tools/receipt-printer/` and printer docs | — | V137 in `docs/VERIFICATION.md` | physical device matrix pending | no | receipt software only |
| MB-10e | R1 | P0 | Merged 20 Dec 2026 | — | Codex | V103 | `phase10-v103` | receipt print state, POS API and UI, migration and tests | Independent reviewer | API, V101 upgrade and Brave retry walkthrough passed; candidate CI [50579537553](https://github.com/rashmithaRKL/ERP/actions/runs/50579537553) | Physical printer commissioning (MB-10d) | no | 20 Dec 2026 |
| MB-10f | R1 | P0 | Merged 18 Dec 2026 (V101; independent review, findings fixed) | MB-10a | Codex | V101 | `phase10-v101` | register ownership, earlier-day recovery, independent count review and handover. POS sessions API, till UI and tests | Claude lead | — | merged after V100 | no | — |
| POS catalog | R1 | P1 | Merged 2 Jan 2027 | MB-10f | Codex | V138 | `phase10-v138` | TillView, SaleCatalog, pos-sale.css, tests, shop labels and shift guide | — | V138 in `docs/VERIFICATION.md` | — | no | Web only |
| Hosted sample shifts | R1 | P1 | Merged 2 Jan 2027 | MB-10f | Codex | V139 | `phase10-v139` | tools/hosted-sample and private demo deploy settings | — | V139 in `docs/VERIFICATION.md` | — | no | demo only |
| Counter layout | R1 | P1 | Merged 2 Jan 2027 | MB-10f | Codex | V140 | `phase10-v140` | POS layout, shift controls, translations, tests and shift guide | — | V140 in `docs/VERIFICATION.md` | — | no | web only |
| POS sidebar | R1 | P1 | Reserved 29 Dec 2026 | — | Codex | V136 | `phase10-v136` | `WorkspaceShell.tsx`, `adaptiveWorkspace.css`, sidebar tests | — | — | — | no | — |
| MB-11a | R1 | P0 | Planned | MB-28a | Claude A | — | — | settings store | Codex | — | — | no | — |
| MB-11b | R1 | P0 | Planned | MB-11a, MB-28a | Claude A | — | — | numbering series | Codex + human (gate 16) | — | — | no | — |
| MB-11c | R4 | P2 | Planned | MB-7d | Claude A | — | — | custom fields | Codex | — | — | no | — |
| MB-11d | R1 | P0 | Planned | MB-11a, MB-11b, MB-27b, MB-3a | Claude B | — | — | legal document templates | Claude A + human (gate 16) | — | — | no | — |
| MB-11f | R4 | P2 | Planned | MB-11d | Claude B | — | — | advanced template editor | Claude A | — | — | no | — |
| MB-11e | R4 | P2 | Planned | MB-11a | Claude B | — | — | saved views | Codex | — | — | no | — |
| MB-12a | R1 | P0 | Planned | MB-1c | Codex | — | — | lifecycle states, read-only mode | Claude A | — | — | no | — |
| MB-12b | R1 | P0 | Planned | MB-12a, MB-7a | Codex | — | — | support access | Claude A + human | — | — | no | — |
| MB-12c | R1 | P0 | Planned | MB-31b | Codex | — | — | export, offboarding | Claude A | — | D16 | no | — |
| MB-12d | R1 | P1 | Planned | MB-12a | Codex | — | — | limits, metering | Claude B | — | D12 | no | — |
| MB-14a | R1 | P0 | Delivered 22 Dec 2026 (merged to main; API 1,132 tests 0 failures, web 449; Docker/nginx/Caddy rendering not yet run) | MB-0c | Claude A for Codex | — | `mb14a` (from `mb14a-api` + `mb14a-infra`) | backend: health, version, request-id logging, JSON logs, metrics, rate limits; infra: `compose*.yaml` (incl. `compose.staging.yaml`), `infrastructure/docker/**`, `.env.example`, `scripts/init-secrets.sh`, `scripts/check-*.sh`, `docs/deployment/ENVIRONMENTS.md`, `OPERATIONS.md` | Claude A | — | D9 (stays provider-neutral); a real Docker host for staging | no | — |
| MB-14b | R1 | P0 | Delivered 23 Dec 2026 (wave 23 Dec; full API 1,332/0) | MB-14a | Claude (wave 23 Dec) | — | `mb14bc-ops` | `docs/operations/DEPLOY_ROLLBACK.md`, `scripts/predeploy-check.mjs` (+ test, npm `predeploy:check`, `test:predeploy`), `deploy/SchemaMigrateRollbackTest` | Claude A | `SchemaMigrateRollbackTest` (4), `predeploy-check.test.mjs` (11); `docs/VERIFICATION.md` MB-14b/14c section | Docker path not drilled (no Docker host): staging drill of deploy, both rollbacks and a staged migration failure is the MB-14 acceptance; D9, D10, D11, D25 | no | — |
| MB-14c | R1 | P1 | Delivered 23 Dec 2026 (wave 23 Dec; full API 1,332/0) | MB-14a | Claude (wave 23 Dec) | — | `mb14bc-ops` | `docs/operations/RESPONSIBILITY_MATRIX.md` | owner | docs only; `docs/VERIFICATION.md` MB-14b/14c section | a proposal until the owner confirms it; D9, D10, D11, D16 (legal), D25 | no | — |
| MB-14d | R1 | P0 | Merged 18 Dec 2026 (local main; push pending owner; first GitHub run pending) | MB-0c | Claude A for Codex (Sonnet) | — | `phase14-ci-supply-chain` | `.github/` (5 new workflows, `dependabot.yml`, `verify.yml` pins), `.gitleaks.toml`, `scripts/pre-commit-secret-scan.sh`, pom profile `sbom`, base-image digest pins, OPERATIONS "Supply-chain security" | Claude lead (SHAs verified against GitHub tags) | `docs/VERIFICATION.md` MB-14d section; all workflow YAML and `.gitleaks.toml` parse; every action pinned to a SHA; nothing run on GitHub yet, no Maven run | the owner applies the GitHub settings in OPERATIONS (ruleset, Actions policy, code scanning) and decides D24; first GitHub run; MFA key rotation is unsupported (documented gap); two-instance rotation drill needs MB-14a/b | no | — |
| MB-15 | R4 | P2 | Planned | MB-7e, MB-20a | — | — | — | workflow engine | — | — | — | no | — |
| MB-16 | R4 | P2 | Planned | MB-28b, MB-27f | — | — | — | advanced finance | human accountant | — | — | no | — |
| MB-17 | R4 | P2 | Planned | MB-7c, MB-11a | — | — | — | CRM, quotations, portal | — | — | — | no | — |
| MB-18 | R4 | P2 | Planned | MB-30a, MB-7d | — | — | — | HRM, payroll | human accountant | — | D19 | no | — |
| MB-19 | R4 | P3 | Planned | MB-20c, MB-6g | — | — | — | e-commerce | — | — | — | no | — |
| MB-20a | R1 | P0 | Planned | MB-1e, MB-14a | Codex | — | — | mail adapter, outbox consumer | Claude A | — | D14 (SMTP provider) | no | — |
| MB-20b | R2 | P1 | Planned | MB-20a | Codex | — | — | SMS/WhatsApp | Claude A | — | D14 | no | — |
| MB-20c | R1 if D13 integrated, else R4 | P0/P2 | Planned | MB-27d | Codex | — | — | payment gateways | Claude A + human | — | D13 | no | — |
| MB-20d | R4 | P2 | Planned | MB-7a | Codex | — | — | public API, webhooks | Claude A | — | — | no | — |
| MB-20e | R4 | P3 | Planned | MB-20d | Codex | — | — | bank/delivery/hardware | Claude A | — | — | no | — |
| MB-21 | R4 | P2 | Planned | MB-29 | — | — | — | mobile operations | — | — | — | no | — |
| MB-22 | R4 | P2 | Planned | MB-14a, MB-7d | — | — | — | BI, report builder | — | — | — | no | — |
| MB-23a | R1 | P0 | Planned | MB-11a, MB-6a, MB-4b | Claude A | — | — | import centre | Claude B | — | — | no | — |
| MB-23b | R1 | P0 | Planned | MB-23a, MB-27f | Claude A | — | — | opening balances, reconciliation | Codex + human (gate 16) | — | — | no | — |
| MB-24 | R4 | P3 | Planned | MB-7d, MB-22 | — | — | — | AI | — | — | privacy policy | no | — |
| MB-25 | R4 | P3 | Planned | MB-5c | — | — | — | industry packs | — | — | demand | no | — |
| MB-26 | all | P0 | Planned (continuous) | — | all | — | — | tests in every phase | — | — | — | no | — |
| MB-27a | R1 | P0 | Merged 17 Dec 2026 (`phase27-v98` @ `6dba047`, independent financial review, findings fixed) | — | Claude (Opus agents) | V98 (reserved) | `phase27-v98` | TRUNCATE guard migration | Codex | API 917 tests, 0 failures, 1 skip on branch | independent financial review done 17 Dec 2026, findings fixed; API 939 tests on merged main | no | — |
| MB-27b | R1 | P0 | Merged 18 Dec 2026 (V100; independent financial review, findings fixed) | — | Claude A | V100 (reserved) | `phase27-v100` | document snapshots | a different Claude agent (Codex weekly limit) + human | — | — | no | — |
| MB-27c | R1 | P0 | Merged 17 Dec 2026 (`phase27-v98` @ `6dba047`, independent financial review, findings fixed) | — | Claude (Opus agents) | V98 (reserved) | `phase27-v98` | unique references | Codex | API 917 tests, 0 failures, 1 skip on branch | independent financial review done 17 Dec 2026, findings fixed; API 939 tests on merged main | no | — |
| MB-27d | R1 | P0 | In progress (bank transfer verification delivered 24 Dec 2026 as V118; card lifecycle and settlement remain) | MB-27c | Codex | V109 | `phase3-v109` | bank transfer verification and single-use POS allocation; card lifecycle and settlement still open | Independent reviewer + human (gate 16) | — | D13 for live card settlement | no | — |
| MB-27e | R1 | P1 | Delivered 23 Dec 2026 (wave 23 Dec; full API 1,332/0) | MB-14a | Claude A | — | `mb27e-locks` | lock benchmark (+ granular locks if justified) | Codex | `docs/operations/LOCK_BENCHMARK.md`: granular locks not justified (V120 unused); import chunk time-boxed to 500 ms; large peak + import on a separate DB server p95 2.15 s vs 2 s | Repeat on the pilot hosting (embedded PostgreSQL, one dev machine so far) | no | — |
| MB-27f | R1 | P0 | Delivered 23 Dec 2026 (wave 23 Dec; full API 1,332/0) | — | Codex | V119 unused (no migration); state `reconciliation` 12100; seed `ORDER + 1190` | `mb27f-recon` | daily reconciliation and subledger balances (`accounting.DailyReconciliation*`, `ControlReconciliation`, `SubledgerBalances`, `ReconciliationStateSections`, `ReconciliationDemoSeed`) | Independent reviewer + human | `cfa5094` draft; backend built 23 Dec on `mb27f-recon` (ageing, day and per-account control lines, POS takings and cash-up counts, serial and warranty checks, tax balances, `/days`, `document_id` on references, state key, labelled demo difference); `DailyReconciliationTest`, `PosDailyReconciliationTest`, `DemoSeedChainTest` | UI on `mb27f-web` (Accounting → Daily reconciliation); lead merge and browser check; V118 bank-transfer and MB-27d provider settlements not reconciled yet | no | — |
| MB-27g | R1 | P0 | Merged 20 Dec 2026 | — | Codex | — | `mb27g-tests` | concurrency and retry test pack | Independent reviewer | 18 focused tests and isolated fixture check passed; candidate CI [50579537553](https://github.com/rashmithaRKL/ERP/actions/runs/50579537553) | — | no | 20 Dec 2026 |
| MB-27h | R1 | P1 | Merged 20 Dec 2026 | — | Codex | V102 | `phase27-v102` | posting approval window, posting hooks, migration and tests | Independent reviewer | Reviewed fixes, focused tests, V101 upgrade and Brave settings check passed; candidate CI [50579537553](https://github.com/rashmithaRKL/ERP/actions/runs/50579537553) | Customer accounting sign-off at launch | no | 20 Dec 2026 |
| MB-28a | R1 | P0 | Built on branch 24 Dec 2026 (EP-2a rebased, merged with V120 RLS: the two new tables enforced; browser acceptance pending) | MB-0b | Claude A | V121; seed `ORDER + 1210` | `mb28a-companies` | company layer: companies, memberships, company switch, per-company periods and fiscal years | Codex | `CompanyMigrationTest`, `CompanyLayerTest`, `CompanyLeakSweepTest` | — | no | — |
| MB-28b | R1 | P0 | Built on branch 26 Dec 2026 (V132 C12: one branch per site with simple mode, branch prices, hours and receipt prefixes, departments and cost centres on journals; browser acceptance pending) | MB-28a | Claude A | V132; seed `ORDER + 1320` | `branches` | branches, departments, cost centres | Codex | `BranchMigrationTest`, `BranchTillTest`, `BranchDemoSeedTest` | — | no | — |
| MB-28c | R1 | P1 | Built on branch 26 Dec 2026 (V132 C12: the till sells from its branch's stock, branch orders feed the central bake plan, transfers in transit and received short or damaged at cost; intercompany transfers refused for now) | MB-28a | Claude A | V132 | `branches` | site-correct stock, transfers | Codex | `BranchTillTest`, `BranchTransferTest`, `WholesaleTest` | — | no | — |
| MB-29 | R2 (R1 if D22) | P1 | Planned | MB-10a, MB-10b, MB-2f, MB-6c, MB-27d | Codex | — | — | offline POS | Claude A + human | — | D15, D22 | no | — |
| MB-30a | R1 | P0 | Planned | MB-11b, MB-11d, MB-27b | Claude A | — | — | tax invoice compliance | human accountant/lawyer | — | D19 | no | — |
| MB-30b | R1 | P0 | Planned | MB-12c | Codex | — | — | privacy obligations | human lawyer | — | D16, D19 | no | — |
| MB-30c | R4 | P2 | Planned | MB-5d | Claude B | — | — | Tamil, formats | — | — | — | no | — |
| MB-31a | R1 | P0 | Planned | MB-14a | Codex | — | — | WAL/PITR, off-site | Claude A | — | D9, D10 | no | — |
| MB-31b | R1 | P0 | Planned | MB-31a, MB-1c, MB-4a | Codex | — | — | workspace export/restore | Claude A + human | — | — | no | — |
| MB-32a | R1 | P0 | Merged 18 Dec 2026 (docs; targets are proposals awaiting the owner) | — | Claude B | — | — | support model, runbooks, guides | owner | — | D11 | no | — |

Completion criteria per row are the phase **Acceptance** bullets in section 7 plus: all gates green in CI, Brave walkthrough
recorded, reviewer approval recorded in the claim row, and the row's evidence column filled.

## 21. Owner decisions

**Approved so far:** D1 only (15 December 2026). Every other row stays a recommendation or open question until the
owner explicitly confirms it here (with date).

| # | Decision | Recommended default | Status | Blocks |
|---|---|---|---|---|
| D1 | Approve the master plan architecture and development direction | — | **Approved 15 December 2026** (V2.1 with the V2.2 corrections) | — |
| D2 | Hosting model | Cloud-first shared SaaS + on-prem with the same code | Recommended | MB-14a |
| D3 | Addresses | Subdomain for every workspace; verified custom domains optional (R1 optional) | Recommended | MB-2d, MB-2h |
| D4 | Identity | Global person identity with per-workspace accounts (§5 transition) | Recommended | MB-2a |
| D5 | "Powered by DexLanka" | Shown by default, removable per plan | Recommended | MB-3 |
| D6 | Database model | Shared DB by default; dedicated only when justified | Recommended | MB-1 |
| D7 | Workspace creation | Admin-created first; self-sign-up later | Recommended | MB-12 |
| D8 | First pilot profile | General retail/grocery; then electronics + repairs; then food | Recommended | MB-5f |
| D9 | Hosting provider and monthly budget | — | **Open** | MB-14a, MB-31a, §16 |
| D10 | RPO/RTO and backup retention | Tier A in §16; 30 daily / 12 monthly backups | Recommended | MB-31 |
| D11 | Support hours and responsibilities | Business hours + best-effort evenings for the pilot | **Open** | MB-32, §16 |
| D12 | Subscription plans and quotas | — | **Open** | MB-12d |
| D13 | Payment provider(s) and terminals | Provider-independent adapter; provider TBD | **Open** | MB-27d, MB-20c |
| D14 | E-mail (SMTP), SMS/WhatsApp providers | Provider-independent adapters | **Open** (SMTP needed in wave 2) | MB-20a, MB-20b |
| D15 | Offline POS policies | §8 defaults (no overselling, allocations, limits, no offline refunds) | Recommended | MB-29 |
| D16 | Customer data retention | Financial records per legal minimum; other data configurable | **Open** (legal) | MB-12c, MB-30b |
| D17 | Custom domain and enterprise pricing | — | **Open** | MB-2h |
| D18 | Localization priority | English, Sinhala, then Tamil | Recommended | MB-30c |
| D19 | Named human security reviewer and Sri Lankan accountant/lawyer | — | **Open** | §17 gates 15–16, MB-30 |
| D20 | Release EP-2 slots V72–V75 and rebuild as MB-28 | Yes, after the §13.3 environment check | Recommended | MB-0b |
| D21 | Archive superseded branches `phase5-v85`, `phase3-v37-sites` | Yes | Recommended | MB-0e |
| D22 | Does the pilot shop have unreliable internet (offline POS in R1)? | No → MB-29 in R2 | **Open** | MB-29 |
| D23 | Promotions in R1 for grocery | Yes (simple % / buy-X-get-Y); gift cards and loyalty in R2 | Recommended | MB-10c |
| D24 | Protected `main` vs today's "push the reservation to main immediately" rule | Protect `main`; slot reservations via small PRs with fast-track review | Recommended | MB-14d, AGENTS.md |
| D25 | Inventory of supported environments (hosted, demos shown to customers, every on-prem install) | Owner provides list | **Open** | MB-0b |
| D26 | Availability tier | Tier A for pilot; Tier B when revenue supports 24/7 on-call | Recommended | §16 |
| D27 | Interim activation hand-over channel for MB-0g (before e-mail exists) | Activation link given to the customer admin by phone/in person, expires 24 h | Recommended | MB-0g |

## 22. References

Architecture guidance; verify against the repository's actual versions at phase start. Sri Lankan regulatory
sources must be re-read at implementation time because rules change.

- AWS SaaS Lens, silo/pool/bridge — https://docs.aws.amazon.com/wellarchitected/latest/saas-lens/silo-pool-and-bridge-models.html
- Microsoft multitenant checklist — https://learn.microsoft.com/en-us/azure/architecture/guide/multitenant/checklist
- Microsoft deployment stamps — https://learn.microsoft.com/en-us/azure/architecture/patterns/deployment-stamp
- OWASP Multi-Tenant Security Cheat Sheet — https://cheatsheetseries.owasp.org/cheatsheets/Multi_Tenant_Security_Cheat_Sheet.html
- OWASP Session Management Cheat Sheet — https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet
- OWASP ASVS — https://owasp.org/www-project-application-security-verification-standard/
- PostgreSQL Row Security Policies — https://www.postgresql.org/docs/current/ddl-rowsecurity.html
- PostgreSQL continuous archiving and PITR — https://www.postgresql.org/docs/current/continuous-archiving.html
- Redgate Flyway — https://documentation.red-gate.com/flyway
- Caddy automatic HTTPS (on-demand TLS with `ask`) — https://caddyserver.com/docs/automatic-https
- ERPNext immutable ledger — https://docs.frappe.io/erpnext/immutable-ledger-in-erpnext
- Odoo Point of Sale — https://www.odoo.com/documentation/19.0/applications/sales/point_of_sale.html
- PCI Security Standards Council — https://www.pcisecuritystandards.org/
- Google SRE, service level objectives — https://sre.google/sre-book/service-level-objectives/
- Sri Lanka Data Protection Authority — https://www.dpa.gov.lk/
- Sri Lanka Inland Revenue Department — https://www.ird.gov.lk/

Internal: `docs/enterprise-upgrade/` (EP-0 to EP-13 roadmap, which MB phases supersede where they overlap:
EP-2 → MB-28/MB-11b, EP-3 → MB-7, EP-4 → MB-15/MB-20, EP-5 → MB-16/MB-27, EP-6 → MB-6/MB-28, EP-9 → MB-17/MB-6e,
EP-10 → MB-18, EP-11 → MB-4/MB-17, EP-12 → MB-22/MB-30, EP-13 → MB-20/MB-14), `docs/workflows/RETAIL_POS.md`,
`docs/FEATURES.md`, `docs/VERIFICATION.md`, 14 December 2026 POS review (summarized in section 2.4).
