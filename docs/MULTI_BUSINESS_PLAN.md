# DexLanka multi-business white-label ERP — master plan V2.0

| | |
|---|---|
| Version | **2.0** (production upgrade of V1.0 committed `164be0b`, 15 December 2026) |
| Status | **Draft for owner review — no phase may start until the owner approves this plan (section 21)** |
| Audit base | `main` at `164be0b`, `upstream/phase5-v96` at `12cb902`, `phase2-ep2` at `6232684` |
| Shared by | Claude Code account A, Claude Code account B, Codex |
| Rules | `AGENTS.md` (claims, slot reservation, merge order) applies to every phase in this plan |

**Goal.** One maintainable ERP codebase in which each paying customer gets an independently configured, fully
white-label workspace — manufacturer, warehouse, wholesaler, grocery, supermarket chain, bakery, café/restaurant,
phone and electronics shop, repair centre, hardware shop, clothing shop, services company, e-commerce, multi-branch
and hybrid businesses — with their own address, sign-in screen, brand, products, images, features, permissions and
data, and with financial and stock records that a real business can rely on every day.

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
12. Waves and parallel development schedule
13. Migration coordination rules
14. Three-agent coordination
15. Production acceptance testing
16. Measurable production targets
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

**Classification:** ✅ Fully implemented and verified (tests exist) · 🟡 Implemented, not sufficiently tested ·
🟠 Partially implemented · ❌ Missing · ⛔ Blocked · 🔧 Requires refactoring · 👤 Requires owner approval · — Not applicable.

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
| Password recovery, e-mail verification, invitations | ❌ | Admin reset only; operator `resend-password` returns the password in the response (`OperatorController.java:82`) |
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
*global* (reference data, e.g. currencies), *platform-owned* (operators, plans, workspaces), *tenant-owned*
(everything with `tenant_id`). A CI test fails if a new tenant-owned table lacks an RLS policy or is unclassified.

**Database.** Separate roles: migration owner (Flyway only, not used at runtime), runtime app role (DML only,
NOSUPERUSER, NOBYPASSRLS), backup role, read-only reporting role, platform/maintenance role (audited, used only by
operator jobs). Policies `USING (tenant_id = current_setting('app.tenant_id')::uuid)` with matching `WITH CHECK`;
missing setting → no rows. Context set with `SET LOCAL` at transaction start by one Spring component, so pooled
connections never carry a previous tenant. Composite FKs including `tenant_id` for all cross-table references,
including the 213 `users(id)` references (expand-and-contract). Views use `security_invoker`; `SECURITY DEFINER`
functions reviewed and allow-listed.

**Beyond the database.** Every asynchronous path carries the tenant from the original request and re-establishes
context: background jobs and outbox consumers (M/V86–V87), scheduled tasks (licensing `tickAll` iterates workspaces
explicitly), exports/imports, e-mails and notifications, files (path + authorization), caches (key prefix),
search indexes, CDN (private files never cached publicly), AI requests (tenant opt-in already exists), analytics,
audit logs, browser storage (all keys tenant+user scoped, cleared on sign-out), service worker and offline data
(per device registration). The frontend never supplies an authoritative tenant ID.

**Identity.** Global person + memberships; invitations by signed single-use links; e-mail verification;
self-service password recovery with rate limits; MFA mandatory for platform operators and workspace administrators
in production; session inventory with per-device revocation; server idle timeout **and** absolute lifetime;
`__Host-` cookies on custom domains; HSTS; no open redirects; generic sign-in errors (no tenant/user enumeration);
login audit (exists, V68). POS: cashier switch by PIN on a registered device, register lock, re-authentication for
sensitive actions.

**Verification target.** OWASP ASVS Level 2. A failure of any cross-tenant test blocks deployment (CI gate).

## 6. Financial and transaction architecture

| Rule | Design | Exists? |
|---|---|---|
| Atomic posting | One DB transaction writes document, stock ledger, journal, audit and outbox (`Store.once`) | ✅ keep |
| Balanced journals | DB deferred trigger + code check | ✅ keep |
| Immutability | Row triggers exist; **add TRUNCATE guards** on journals and stock ledger | 🟠 |
| Corrections | Reversal documents only, never edits; credit/debit notes | ✅ |
| Periods | Locks exist; add approval for backdating beyond a configurable window | 🟠 |
| Idempotency | Every write keyed; extend to external callbacks (webhook event IDs unique) | ✅ / ❌ webhooks |
| Numbering | Gap-free series (MB-ADR-09); existing random numbers kept for history | 🔧 |
| Snapshots | Store party name, address, tax number, prices, tax rates, units on every posted commercial document | 🟠 |
| Money rules | Decimal everywhere; currency precision table; rounding per tax regime documented; web decimal library for non-POS money display | ✅ / 🟠 |
| Concurrency | Benchmark first; then granular locks in a fixed order (series → document → register → stock balances by item) with bounded retry on 40001/40P01 | 🔧 |
| Payments | Explicit states `initiated → authorised → captured / failed / unknown`; external calls outside DB transactions; "unknown" resolved by provider query or manual reconciliation, never auto-marked paid | ❌ |
| Events | Transactional outbox (exists) + idempotent consumers keyed by `(consumer, event)` (exists) — first real consumers: e-mail, notifications, webhooks | 🟡 |
| Reconciliation | Daily subledger-vs-GL report (AR, AP, stock, POS clearing), stock ledger vs balances, POS sessions vs journals | 🟠 (checks inside period close only) |

## 7. Phases

Each phase: **Why** · **Problem solved** · **Exists** · **Change** · **Depends on** · **Priority** (P0 launch-critical,
P1 first profiles, P2 expansion, P3 later) · **Acceptance**. Sub-phase IDs (e.g. MB-1a) are used in the status table.
Migration numbers are reserved only when a phase starts (section 13).

### MB-0 Coordination and project verification — P0
- **Why / problem:** three agents, two in-flight branches and four stranded slots (V72–V75) below main.
- **Exists:** this audit; AGENTS.md rules; V96 in progress.
- **Change:** (a) Codex delivers V96 or hands it back; (b) EP-2 owner releases V72–V75 and EP-2 is re-reserved
  above the top slot as MB-28 (section 13); (c) close superseded branches `phase5-v85`, `phase3-v37-sites` after
  owner confirmation; (d) record ADRs MB-ADR-01..14; (e) add web tests and dependency/secret scanning to CI;
  (f) agree file ownership (section 14).
- **Depends on:** owner approval of this plan.
- **Acceptance:** V96 merged or explicitly paused; slot table has no reserved row below the top delivered slot;
  CI runs all six gates; ADRs committed.

### MB-1 Tenant security hardening — P0
- **Why:** a leak between customers is the worst possible failure. **Problem:** isolation is convention-only;
  Docker runs as superuser; 213 cross-tenant-capable user FKs.
- **Exists:** `tenant_id` everywhere, composite FKs, 41 cross-tenant test classes, Windows role split.
- **Change:** MB-1a table classification + CI check; MB-1b runtime/migration role split in Docker and hosted
  (`compose*.yaml`), Flyway run as a separate step; MB-1c RLS with FORCE on all tenant tables + `SET LOCAL`
  context component + default deny; MB-1d tenant-aware FKs for user references (expand-and-contract); MB-1e async
  paths (jobs, outbox, scheduled, exports, imports, assistant) re-establish context; MB-1f browser storage scoping
  and clear on sign-out; MB-1g full cross-tenant suite (all HTTP methods, async, connection reuse, concurrent
  tenants, missing context, foreign object IDs, file access, admin access).
- **Depends on:** MB-0. **Blocks:** every customer-facing phase.
- **Acceptance:** 100% tenant tables have FORCE RLS; runtime role has no BYPASSRLS; a request without context sees
  zero rows; cross-tenant suite green in CI and blocks merges; pooled-connection test proves no context bleed.

### MB-2 Identity, authentication and workspace domains — P0
- **Why:** customers sign in at their own address; people work for several workspaces. **Problem:** global unique
  e-mail, one tenant per user, no recovery/invitations, no domains, no absolute lifetime.
- **Exists:** sessions, CSRF, MFA, lockout, login audit, operator MFA.
- **Change:** MB-2a person + membership model (migrate existing users 1:1, expand-and-contract); MB-2b invitations,
  e-mail verification, password recovery (needs MB-20 mail adapter, minimal SMTP first); MB-2c session inventory,
  device list, revocation, absolute lifetime, shared session store (DB) so multiple instances work; MB-2d
  `workspace_domains` with subdomains, custom-domain ownership verification (DNS TXT), Caddy on-demand TLS with an
  "ask" endpoint that only approves verified domains, renewal monitoring, removal protection; MB-2e host-scoped
  cookies, unknown host → neutral page; MB-2f POS cashier switch, register lock, re-auth; MB-2g MFA mandatory for
  operators and workspace admins in production.
- **Depends on:** MB-1 (context), MB-28 (company scope on memberships).
- **Acceptance:** two workspaces on two hosts show different sign-in pages; a member of A cannot sign in on B;
  one person with memberships in A and B switches without re-entering the other's data; unknown domain never
  resolves; sessions expire at idle and absolute limits on the server.

### MB-3 Enterprise white-label branding — P1
- **Why / problem:** customers must see their own system; only accent + logo exist (V96, unmerged); fonts, colours,
  ~58 "DexLanka" strings are hard-coded.
- **Change:** MB-3a full token set (section V1.0 list + status colours, density, navigation layout, login layout)
  with light/dark; MB-3b remove hard-coded brand from web, API messages, e-mails, PDFs, receipts, error/loading
  pages, manifest, exports; MB-3c theme editor with draft/publish, version history, rollback, reset, WCAG contrast
  check, responsive preview; MB-3d document/receipt/report branding; MB-3e PWA manifest per workspace.
- **Depends on:** V96, MB-2 (public branding before sign-in), MB-4 (assets).
- **Acceptance:** a workspace publishes a new theme and every page, PDF, e-mail and receipt follows; rollback restores
  the previous version; contrast failures block publish; white-label mode shows no DexLanka text anywhere a customer
  sees; branding input cannot inject CSS or script.

### MB-4 Enterprise file management — P0 (foundation for images, repairs, imports)
- **Problem:** no file storage at all.
- **Change:** MB-4a store abstraction (local disk, S3-compatible), private by default, per-workspace prefix, quota;
  MB-4b upload pipeline: size limits, magic-byte type check, malware scan + quarantine (ClamAV adapter), safe image
  decoding and resizing, SVG rejected or sanitized; MB-4c signed expiring links, access audit; MB-4d retention,
  orphan cleanup, secure delete, backup inclusion; MB-4e migrate V96 logo out of the DB; public classification only
  for branding assets.
- **Depends on:** MB-1. **Acceptance:** files of workspace A are unreachable from B even with a guessed key; a
  malicious file is quarantined; quotas enforced; files restored with their workspace in a restore drill.

### MB-5 Business profiles and capability packs — P1
- **Why / problem:** no business-type concept; V83 packages are manufacturing master data only; modules only per plan.
- **Exists:** V83 schema, preview/apply/audit tables, modules.json, plan entitlements.
- **Change:** MB-5a profile + capability-pack schema (MODULES, SUBMODULES, FEATURE_FLAGS, NAVIGATION, TERMINOLOGY,
  DASHBOARDS, ROLE_TEMPLATES, WORKFLOW_TEMPLATES, DOCUMENT_TEMPLATES, CATEGORIES, POS_SETUP, THEME_DEFAULTS,
  TAX_DEFAULTS, SETUP_STEPS) with dependency and conflict rules, versioning; MB-5b per-workspace capability
  activation within plan (MB-ADR-06) enforced by `EntitlementInterceptor`; MB-5c idempotent apply with preview,
  upgrade preview and rollback of configuration (never touches products, transactions or customized settings);
  MB-5d terminology layer through the i18n catalogue (complete catalogue coverage); MB-5e onboarding checklist per
  profile; MB-5f first profiles: general retail/grocery, phone & electronics + repairs, café/restaurant/bakery,
  plus existing manufacturer.
- **Depends on:** MB-7 (role templates), MB-11 (settings store), MB-3.
- **Acceptance:** creating "Mobile shop" activates retail + serialized inventory + repairs + warranty; switching a
  capability off hides it and its API returns `MODULE_NOT_ENTITLED`/`CAPABILITY_OFF`; re-applying a profile is a no-op;
  a profile upgrade after months of use changes only configuration and shows a preview first.

### MB-6 Universal product and inventory model — P1
- **Problem:** manufacturing-only item types; no serial/IMEI, warranty, price lists, multiple suppliers, in-transit.
- **Exists:** units, conversions, barcodes, variants, lots, FEFO, quarantine, reservations, counts, effective-dated POS prices.
- **Change:** MB-6a item types TRADING_GOOD, SERVICE, NON_STOCK, CONSUMABLE, DIGITAL, KIT/BUNDLE, MADE_TO_ORDER;
  MB-6b serial/IMEI tracking (one unit, one location, unique per item, sold once), warranty terms and registration;
  MB-6c stock states physical/reserved/available/damaged/quarantined/in-transit, two-step transfers; MB-6d
  multiple suppliers, min/max/reorder point, substitutions, compatibility, lifecycle; MB-6e price lists (retail,
  wholesale, customer, quantity breaks, branch, effective dates); MB-6f valuation method per company (FIFO, weighted
  average, standard) kept separate from picking rule (FEFO/FIFO); MB-6g images (MB-4).
- **Depends on:** MB-27 (posting rules), MB-28 (branches), MB-4.
- **Acceptance:** two registers cannot sell the same IMEI (concurrency test); BOM/manufacturing tests unchanged;
  valuation reconciles to GL after transfers and returns.

### MB-7 Roles, permissions and approvals — P0 (before first customer)
- **Problem:** fixed roles in DB CHECK and two hard-coded maps.
- **Exists:** `RoleAccessMatrixTest`, FieldAccess cost masking, approval policies with thresholds and maker-checker.
- **Change:** MB-7a permission catalogue generated from today's access maps (no behaviour change); MB-7b custom roles
  per workspace, built-in roles become templates; MB-7c scopes (workspace, company, branch, warehouse, department,
  assigned, own); MB-7d action permissions (view…configure) and sensitive permissions (cost, margin, price change,
  discount, refund, tax settings, period close, stock adjust, salaries, customer export); MB-7e delegation, expiry,
  effective-permission preview, role-change audit, escalation guard (cannot grant what you do not hold).
- **Depends on:** MB-2a memberships, MB-28 scopes. **Acceptance:** UI visibility and server authorization match for
  every route (generated test); a custom "Technician" role is enforced server-side; privilege-escalation tests fail closed.

### MB-8 Repairs and service management — P1 (phone/electronics profile)
- **Change:** full lifecycle per section V1.0 plus: consent, outsourced repairs, QC step, repeat-repair link,
  uncollected-device policy, collection signature, profitability and technician reports; device passcodes never
  stored readable (not stored at all by default; optional encrypted field with access audit).
- **Depends on:** MB-6 (IMEI, warranty), MB-4 (photos), MB-7 (Technician), MB-20 (notifications), POS for payment.
- **Acceptance:** intake → diagnosis → approval → parts → QC → collection → payment in one flow with stock and ledger
  postings; warranty repair costs no customer money and posts to warranty expense.

### MB-9 Food service, bakery and restaurant — P1 (café profile)
- **Change:** menu categories and images, modifiers with pricing and rules, recipes with versions and yields
  (reusing BOM engine), ingredient deduction **once** per configured trigger (sale, preparation or production),
  wastage, dine-in/takeaway/delivery, tables, transfers, split/combined bills, kitchen and barista displays, allergens,
  food-cost reports; bakery production plan from orders + par levels; extends V89 cake orders and deposits.
- **Depends on:** MB-6, MB-10 POS, MB-27. **Acceptance:** status changes never double-deduct ingredients (test);
  food cost per item reconciles to stock movements.

### MB-10 Production-grade retail and POS — P1
- **Exists:** most POS core (section 2.4). **Change:** MB-10a control fixes (refund method tied to original tender,
  quantity reductions as voids, supervisor rules for voids/no-sale, PIN lockout persisted); MB-10b QR payments,
  wholesale/customer prices, quotation conversion, image grid, cash drops, cashier switch; MB-10c promotions,
  gift cards/vouchers, loyalty; MB-10d hardware adapter layer (ESC/POS printer and drawer via local agent or WebUSB,
  scales, customer display, payment terminals) with a **tested compatibility matrix**; MB-10e receipt recovery:
  printer failure never re-posts or cancels a sale.
- **Depends on:** MB-27, MB-6e, MB-29 for offline. **Acceptance:** failure scenarios 1, 2, 5, 18 (section 15) pass;
  every device in the matrix passes its script.

### MB-11 Configurable business data — P1 (essentials) / P2 (rest)
- **Change:** MB-11a typed settings store with documented defaults, precedence (platform → profile → workspace →
  company → branch → user) and version history; MB-11b **numbering series** (MB-ADR-09, was EP-2c) — P0 for tax
  invoices; MB-11c custom fields with validation, permission-aware visibility; MB-11d safe document/e-mail/receipt
  templates with allow-listed fields, mandatory legal fields protected; MB-11e saved views, filters, columns,
  dashboard widgets, menu order.
- **Depends on:** MB-28 (company/branch), MB-7. **Acceptance:** concurrent invoice posting yields gap-free numbers;
  a template cannot remove mandatory tax-invoice fields; custom fields respect permissions in UI, API and exports.

### MB-12 Platform owner console and customer lifecycle — P0 (admin-created onboarding)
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
- **Change:** environments local/test/staging/demo/production (no real customer data in demo); reproducible
  infrastructure (compose files + scripts in repo); secrets outside the repo; network restrictions; health
  (liveness) and readiness endpoints; structured JSON logs with tenant and correlation IDs; error monitoring;
  metrics (Micrometer + Prometheus/Grafana or hosted equivalent) incl. per-tenant request, DB, queue, storage,
  certificate and disk metrics; per-tenant rate limits and quotas; build version in the app; progressive deploy and
  rollback runbook; documented split of responsibilities for cloud vs on-prem.
- **Acceptance:** staging mirrors production; a failed release rolls back within the RTO; alerts reach a named person.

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

### MB-20 Integration centre — P1 (mail/SMS adapters early)
Versioned public API, webhooks (signed, deduplicated, bounded retries), adapters for payments (hosted/tokenized
only, no card data or CVV stored), banks, delivery, SMS/WhatsApp/e-mail, hardware. First consumers of the V87 outbox.

### MB-21 Mobile and offline operations — P2
Installable PWA, mobile warehouse, scanning, field sales, offline counting. POS offline is MB-29.

### MB-22 Reporting and BI — P2
Builds on assistant reports (V71) and dashboards: configurable dashboards, report builder, scheduled reports,
permission-aware exports, KPIs; read replica or reporting role so heavy reports do not starve POS (scenario 17).

### MB-23 Data migration and import centre — P0 for pilot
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

### MB-27 Financial and transaction integrity (new foundation) — P0
- **Why / problem:** random fiscal numbers, missing TRUNCATE guards, no invoice party snapshots, tenant-wide lock
  without retry, no payment states, little finance concurrency testing.
- **Change:** MB-27a TRUNCATE guards on journals and stock ledger; MB-27b party/price/tax snapshots on posted
  commercial documents; MB-27c unique external references (receipts, bank refs, webhook IDs); MB-27d payment state
  machine and uncertain-outcome recovery; MB-27e benchmark of the tenant lock (small/medium/large tenants), then
  granular locking + bounded retry (MB-ADR-10) only if the benchmark justifies it; MB-27f daily reconciliation
  report; MB-27g concurrency test pack (payments, receipts, allocation, period close vs posting, numbering,
  transfers, last-unit sale); MB-27h backdating approval window. Numbering itself is MB-11b.
- **Acceptance:** retry and concurrency tests produce zero duplicate postings; reconciliation report balances on all
  demo workspaces; reprinting an old invoice after editing the customer shows the original details.

### MB-28 Organization and company structure (new foundation; absorbs EP-2) — P0
- **Exists:** EP-2a V72 on `phase2-ep2` (companies, memberships, company switch, per-company periods).
- **Change:** re-reserve above the top slot, rebase V72 onto main (it was built against main of 11 December, before
  V79–V96), add branches/business units/departments/cost centres (EP-2b), site-correct stock (EP-2d), in-transit
  transfers, branch prices and hours, intercompany basics, simple-mode defaults (section 4).
- **Depends on:** MB-0b (slot release). Can run alongside MB-1: company is a permission scope, not an RLS
  boundary, so RLS policies stay on `tenant_id` only. **Acceptance:** existing single-company workspaces migrate with no visible change; a
  two-branch workspace keeps separate stock, prices and numbering.

### MB-29 Offline POS and synchronization (new) — P1 (required for shops with unreliable internet)
See section 8 for the policies. Registered devices, cached catalogue/prices/tax versions, durable local queue
with device-generated IDs (idempotency keys), sync with duplicate prevention, pending/failed indicators, manual
reconciliation screen, conflict rules, safe update while queue non-empty, revocation on reconnect, configurable limits.

### MB-30 Sri Lankan localization and compliance (new) — P0 for tax invoices, P1 rest
LKR, Asia/Colombo, English/Sinhala/**Tamil** UI, local date/number/phone/address formats, tax registration details
per company, VAT/SSCL incl. exempt and zero-rated (exists V25/V41/V71), effective-dated rates (exists), compliant
tax-invoice numbering and layout (MB-11b/d), credit/debit note formats, payroll statutory rules (MB-18). Privacy:
notices, purposes, retention, subject requests, export, lawful deletion (never delete legally retained financial
records), breach response, processors, hosting location. **Current IRD and Data Protection Authority guidance must
be reviewed at phase start and a qualified accountant/lawyer must sign off before any compliance claim.**

### MB-31 Backup and disaster recovery (new; split from MB-14) — P0
See section 9.

### MB-32 Customer support and operational maintenance (new) — P0 before pilot
See section 18.

## 8. Offline operating policies (MB-29) — recommendations, owner approval required

Offline devices **cannot** guarantee real-time central stock consistency during a network partition. Proposed defaults:

| Situation | Proposed policy |
|---|---|
| Who can sell offline | Only registered, non-revoked devices with a cashier who signed in online within the last N hours (default 12) |
| Duration / volume | Max offline window (default 24 h) and max queued sales (default 500) per device; then selling stops |
| Last unit across registers | Allowed for non-serialized items; oversell recorded as negative-availability exception for manager reconciliation (stock ledger never goes negative: sale posts against a reconciliation bucket) |
| Serialized / IMEI items | **Not sellable offline** unless the serial was allocated to that device before going offline |
| Prices / promotions | Device uses cached price and tax versions; sale records the version used; prices older than 7 days block selling |
| Card / QR payments | Only if the terminal/provider explicitly supports offline authorization; otherwise cash only. Uncertain payments are never marked paid |
| Refunds offline | Cash refunds up to a limit against receipts cached on the device; others wait for connection |
| Gift cards / loyalty / store credit / on-account | Online only |
| Disabled user / revoked device | Takes effect at next sync; queued sales from before revocation are accepted but flagged |
| Device lost or failed | Queued sales unrecoverable unless synced; register close shows unsynced count; policy for cash reconciliation |
| Invoice numbering | Device-specific numbering block per register (gap-free within the block), compliant with IRD rules after legal review |

## 9. Backup and recovery architecture (MB-31)

| Level | Design | Exists |
|---|---|---|
| Platform | Encrypted base backups + continuous WAL archiving → point-in-time recovery; object-storage versioning/backup; configuration backup; off-site copy; integrity checks | Windows encrypted backups, check-backups, V62 monitor (🟠); WAL/PITR ❌ |
| Workspace | Tenant-aware logical export (DB rows + files + manifest + checksums), restore into an isolated environment, integrity and financial reconciliation, selective re-import with conflict detection, audit preserved | ❌ |
| On-prem | Existing V35 scripts and restore drill | 🟠 verified on Windows |
| Offline devices | Unsynced queue is the only copy: show count, warn on close | ❌ |

Proposed initial objectives (owner to approve, section 21): hosted RPO ≤ 15 min, platform RTO ≤ 4 h, single-workspace
recovery ≤ 8 h, retention 30 daily / 12 monthly, restore drill monthly and before the first production customer.
Never restore the whole production database to recover one workspace.

## 10. Customer onboarding strategy

1. **Admin-created workspaces first** (operator console): choose plan, business profile, subdomain, branding.
2. Guided setup checklist from the profile (company, tax registration, branch, registers, users, numbering, templates).
3. Import centre (MB-23): templates → mapping → dry run → import → reconciliation report signed by the customer.
4. Hardware check against the compatibility matrix; training; pilot day with support on call.
5. Optional public self-sign-up only after MB-1, MB-2, MB-12 and abuse controls are verified.

## 11. Dependency graph

```
MB-0 ─► MB-14/MB-26 (continuous)
  │
  ├─► MB-1 tenant security ─┬─► MB-2 identity/domains ─┬─► MB-3 branding ─► MB-5 profiles ─┐
  │                         ├─► MB-4 files ────────────┘                                   │
  │                         └─► MB-31 backup/DR                                            │
  ├─► MB-28 org/company ────┬─► MB-7 permissions ─────────────────────────────────────────►│
  │                         └─► MB-11b numbering ─► MB-30 tax invoices                     │
  └─► MB-27 transaction integrity ─► MB-6 product model ─────────────────────────────────►│
                                                                                           ▼
                         MB-23 import · MB-12 console · MB-20 mail/SMS adapters ─► first profiles:
                         MB-10 retail/POS (+MB-29 offline) · MB-8 repairs · MB-9 food service
                                                                                           │
                                             MB-32 support ─► Wave 5 pilot launch ◄────────┘
                                                                                           │
                         MB-15 · MB-16 · MB-17 · MB-18 · MB-19 · MB-21 · MB-22 · MB-24 · MB-25
```

## 12. Waves and parallel development schedule

Assignments are suggestions; existing valid claims win. "Integration owner" holds the shared hot-spot files for
that wave (`WorkspaceShell.tsx`, `routes.tsx`, `modules.json`, `ReadAccess.java`, `SecurityConfig.java`,
`Store.java`, `styles.css`, `compose*.yaml`).

| Wave | Codex (integration, migrations, security, infra, verification) | Claude A (backend, finance, inventory) | Claude B (frontend, white-label, admin, E2E) | Exit criteria |
|---|---|---|---|---|
| 0 | MB-0: deliver V96, CI gates, ADRs, branch cleanup proposal | MB-0: EP-2 release + rebase plan for MB-28 | MB-0: hot-spot ownership, test inventory | Section 7 MB-0 acceptance |
| 1 | MB-1 (a–c, g) + MB-14 staging + MB-31 WAL/PITR | MB-27 (a–d, f, g) then MB-28 | MB-1f browser storage, MB-14 health/metrics UI, privacy notice drafts (MB-30) | RLS on, integrity tests green, restore drill done |
| 2 | MB-2 (a, c–g) | MB-11b numbering, MB-6 (a–c), MB-1d user FKs | MB-4 (with Codex review), MB-7 UI + effective-permission preview | Hosts, memberships, files, numbering live on staging |
| 3 | MB-12 console, MB-20 mail/SMS adapters | MB-7 backend, MB-6 (d–g), MB-23 backend | MB-3, MB-5 (with Claude A for schema), MB-23 UI | A workspace can be provisioned, branded, profiled, imported |
| 4 | MB-29 offline sync core, MB-10d hardware matrix | MB-10a–c, MB-8 (phone/repair) | POS UX, MB-9 UI, E2E suites | First approved profile complete end to end |
| 5 | Security testing, restore drill, launch gates | Reconciliation, migration of pilot data | Training material, user docs | Section 17 gates signed |
| 6 | MB-20 integrations, MB-22 infra | MB-16, MB-18, MB-17 backend | MB-17/19/21 UI | — |
| 7 | Stamps / scaling | MB-24, MB-25 | MB-24 UI | — |

Rules: one profile is delivered **complete** before the next starts (wave 4); MB-14 and MB-26 run in every wave;
the critical security or financial work of one agent is reviewed by another before merge.

## 13. Migration coordination rules

Existing rules in AGENTS.md stay. Additions:

1. **Never edit an applied migration.** Applied means: on `main`, or applied to any supported environment (hosted,
   staging, demo shown to customers, customer on-prem).
2. **Renumbering** is allowed only for migrations that were never applied to a supported environment. Otherwise
   write a forward migration and, if needed, a documented `flyway_schema_history` reconciliation.
3. **Stranded reservations:** V72–V75 (EP-2, reserved 11 December) are below main's top (V91; V96 pending) and can
   never merge with `outOfOrder=false`. V72 exists only on `phase2-ep2` and in local test databases — never on main or
   a supported environment — so it is **safe to renumber**. Action for MB-0: the EP-2 owner marks V72–V75
   "released (superseded by MB-28)", and MB-28 reserves the next free number(s) when it starts.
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

## 16. Measurable production targets (engineering targets, not customer guarantees)

| Target | Initial value | Validate against |
|---|---|---|
| Monthly availability | 99.9 % | hosting budget, single-region setup |
| Lightweight API p95 | < 500 ms | defined operation list |
| Online POS sale posting p95 | < 2 s (excl. external payment) | reference tenant, 20 registers |
| Barcode lookup p95 | < 200 ms | reference hardware, 50,000-item catalogue |
| RPO (hosted) | ≤ 15 min | WAL archiving |
| Platform RTO | ≤ 4 h | restore drill |
| Workspace recovery | ≤ 8 h | tenant export/restore drill |
| Cross-tenant critical vulnerabilities | 0 known | test suite + external test |
| Duplicate postings in retry/concurrency tests | 0 | MB-27g |
| Unresolved critical reconciliation errors | 0 | MB-27f |
| Accessibility | WCAG 2.2 AA | automated + manual |
| Security | OWASP ASVS L2 | checklist + external review |

Load tests: small (1 branch, 2 registers), medium (5 branches, 15 registers), large (30 branches, 100 registers)
tenants; sustained load, checkout peaks, large imports and heavy reports at the same time. The current tenant-row
lock is benchmarked first (MB-27e). Separate objectives for on-prem and offline devices are set in MB-31/MB-29.

## 17. Production launch gates and pilot

No paying customer is onboarded until every applicable gate is signed in `docs/VERIFICATION.md`:

tenant isolation · authentication security · roles and permissions · migrations validated (empty + upgrade) ·
inventory accuracy · financial reconciliation · payment processing (real provider, no simulation) · backup and
restore drill · tax and invoice requirements reviewed by a qualified accountant · customer data imported and
reconciled · POS hardware tested · monitoring and alerting · incident response documented · support assigned ·
customer training · **owner approval recorded**.

Pilot: one customer, one complete profile, synthetic demo data kept separate, a stabilization period (proposed
4 weeks) with daily reconciliation before the next customer. No placeholder functions, simulated payments (the V94
demo terminal/drawer are demo-only) or incomplete stock/accounting logic in real operations.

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
| R17 | Operator password sent in API response | Certain today | Medium | Invitation/recovery e-mails | MB-2b |

## 20. Status table

Statuses: Planned · Reserved · In progress · Blocked · Implementation complete · Under review · Testing · Approved ·
Merged · Released. Update only from verified repository information; never overwrite another agent's valid claim.

| Phase | Sub | Priority | Status | Depends on | Agent | Slot | Branch | File ownership | Reviewer | Test evidence | Blockers | Prod-eligible | Done | Release |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| MB-0 | a V96 | P0 | In progress | — | Codex | V96 (reserved) | `phase5-v96` | hosted demo, branding | Claude | — | owner review of V96 | no | — | — |
| MB-0 | b EP-2 slots | P0 | Planned | owner approval | EP-2 owner (Claude) | V72–V75 to release | `phase2-ep2` | slot table | Codex | — | V72–V75 below top slot | — | — | — |
| MB-0 | c–f | P0 | Planned | owner approval | — | none | — | AGENTS.md, CI, ADRs | — | — | — | — | — | — |
| MB-1 | a–g | P0 | Planned | MB-0 | — | — | — | — | — | — | — | — | — | — |
| MB-2 | a–g | P0 | Planned | MB-1, MB-28 | — | — | — | — | — | — | — | — | — | — |
| MB-3 | a–e | P1 | Planned | V96, MB-2, MB-4 | — | — | — | — | — | — | V96 | — | — | — |
| MB-4 | a–e | P0 | Planned | MB-1 | — | — | — | — | — | — | — | — | — | — |
| MB-5 | a–f | P1 | Planned | MB-3, MB-7, MB-11 | — | — | — | — | — | — | — | — | — | — |
| MB-6 | a–g | P1 | Planned | MB-27, MB-28, MB-4 | — | — | — | — | — | — | — | — | — | — |
| MB-7 | a–e | P0 | Planned | MB-2a, MB-28 | — | — | — | — | — | — | — | — | — | — |
| MB-8 | — | P1 | Planned | MB-6, MB-4, MB-7, MB-20 | — | — | — | — | — | — | — | — | — | — |
| MB-9 | — | P1 | Planned | MB-6, MB-10, MB-27 | — | — | — | — | — | — | — | — | — | — |
| MB-10 | a–e | P1 | Planned | MB-27, MB-6e | — | — | — | — | — | — | — | — | — | — |
| MB-11 | a–e (b = P0) | P1 | Planned | MB-28, MB-7 | — | — | — | — | — | — | — | — | — | — |
| MB-12 | — | P0 | Planned | MB-1, MB-2 | — | — | — | — | — | — | V54 paused claim | — | — | — |
| MB-13 | alias | — | Moved to MB-17/18/21 | — | — | — | — | — | — | — | — | — | — | — |
| MB-14 | — | P0 | Planned (continuous) | MB-0 | — | — | — | — | — | — | — | — | — | — |
| MB-15–MB-25 | — | P2/P3 | Planned | see §7 | — | — | — | — | — | — | — | — | — | — |
| MB-26 | — | P0 | Planned (continuous) | — | — | — | — | — | — | — | — | — | — | — |
| MB-27 | a–h | P0 | Planned | MB-0 | — | — | — | — | — | — | — | — | — | — |
| MB-28 | — | P0 | Planned | MB-0b | — | — | rebase of `phase2-ep2` | — | — | — | stranded slots | — | — | — |
| MB-29 | — | P1 | Planned | MB-10, MB-2f | — | — | — | — | — | — | owner offline policy | — | — | — |
| MB-30 | — | P0/P1 | Planned | MB-11b | — | — | — | — | — | — | legal/accounting review | — | — | — |
| MB-31 | — | P0 | Planned | MB-14 | — | — | — | — | — | — | RPO/RTO approval | — | — | — |
| MB-32 | — | P0 | Planned | — | — | — | — | — | — | — | support model approval | — | — | — |

## 21. Owner decisions

**Approved so far:** none of the V1.0 questions (Q1–Q7) have been answered; everything below is a recommendation.

| # | Decision | Recommended default | Status |
|---|---|---|---|
| D1 | Approve this V2.0 plan | — | **Pending** |
| D2 | Hosting model | Cloud-first shared SaaS + on-prem with the same code | Recommended |
| D3 | Addresses | Subdomain for every workspace + optional verified custom domains | Recommended |
| D4 | Identity | Global user identity with workspace memberships | Recommended |
| D5 | "Powered by DexLanka" | Shown by default, removable per plan | Recommended |
| D6 | Database model | Shared DB by default, dedicated only when justified | Recommended |
| D7 | Workspace creation | Admin-created first, self-sign-up later | Recommended |
| D8 | First pilot profile | General retail/grocery (then phone+repairs, then café/bakery) | Recommended |
| D9 | Hosting provider and monthly budget | — (needed for targets in §16) | Open |
| D10 | RPO/RTO, backup retention | §9 values | Recommended |
| D11 | Support hours and responsibilities | — | Open |
| D12 | Subscription plans and quotas | — | Open |
| D13 | Payment provider(s) | Provider-independent adapter; provider TBD | Open |
| D14 | SMS/WhatsApp/e-mail provider | Provider-independent adapter; provider TBD | Open |
| D15 | Offline POS restrictions | §8 table | Recommended |
| D16 | Customer data retention | Financial records per legal minimum; other data configurable | Open (legal) |
| D17 | Custom domain and enterprise deployment pricing | — | Open |
| D18 | Localization priority | English, Sinhala, then Tamil | Recommended |
| D19 | Legal and accounting reviewer | — | Open |
| D20 | EP-2 slots V72–V75 released and re-reserved as MB-28 | Yes | Recommended |
| D21 | Archive superseded branches `phase5-v85`, `phase3-v37-sites` | Yes | Recommended |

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
