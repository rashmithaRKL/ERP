# 15 — Architecture decision log

**Summary.** This log lists the twelve accepted decisions in `docs/architecture/ARCHITECTURE.md` (ADR-001 to
ADR-012). It records where the audit found them stale or under strain. It adds eight proposed enterprise decisions,
ADR-E1 to ADR-E8:

- E1: a company layer under the tenant;
- E2: a permission catalogue;
- E3: a workflow engine;
- E4: an outbox dispatcher and job runner;
- E5: sequential document numbering;
- E6: deny-by-default read authorization;
- E7: an audit trail with actor ids and correlation ids;
- E8: structured source references on journal entries.

All eight are **Proposed**. None is accepted until the owner approves the phase that needs it. When one is accepted,
it moves into `docs/architecture/ARCHITECTURE.md` under its next ADR number. Sources: `docs/architecture/ARCHITECTURE.md`,
`audit/foundation.md` F3, F4, F7 and F13, `audit/platform.md` F1, F3, F4, F7, F9, F12 and F18 and subphases PL-2,
PL-5, PL-8 and PL-9, and `audit/finance.md` F4.

## Existing decisions (accepted, in `docs/architecture/ARCHITECTURE.md`)

| ADR | Decision | Status | Audit notes |
|---|---|---|---|
| ADR-001 | PostgreSQL owns business state. NUMERIC(20,6) and BigDecimal. The ledger insert updates constrained balances. Corrections are compensating entries. Triggers protect history. | Accepted | Confirmed: 0 float columns, 120 triggers (foundation). History tables without guards: F10. |
| ADR-002 | Serialized tenant commands: a tenant row lock per command, and a mandatory `Idempotency-Key` | Accepted, under strain | Throughput ceiling, no lock timeout, no load test (foundation F4; platform F19; supply F7). Revisit in EP-13 (F-5). |
| ADR-003 | Tenant ownership comes from the principal only. Composite FKs. Fixed roles. One plant per tenant. Costs are not a per-field boundary. | Accepted, to be superseded in part | EP-1a makes cost visibility role-based. ADR-E1 and ADR-E2 replace "one plant per tenant" and fixed roles. Isolation is sound but convention-based (platform F18). |
| ADR-004 | Local writer, honest connectivity. The outbox is `LOCAL_ONLY` and nothing simulates delivery. | Accepted | The outbox has no consumer (foundation F7). ADR-E4 adds a dispatcher, without changing the honesty rule. |
| ADR-005 | Cost and quantity policy: FIFO over released lots, operator-entered labour and machine cost, revenue at dispatch | Accepted, partly stale | Line 38 says multi-level BOMs are unsupported, but V7 delivered them (foundation F13). Operator-entered conversion cost is a finding (finance F5, manufacturing F3). |
| ADR-006 | Date semantics: `timestamptz`; business zone Asia/Colombo | Accepted | The zone is hardcoded in 48 backend and 18 web files. `CURRENT_DATE` is used in SQL (commercial finding 7). EP-12. |
| ADR-007 | OEE method (V15): records only, A × P × Q, planned stops excluded | Accepted | Operators can mark stops as planned (manufacturing F4). Replay dating (F5). EP-8. |
| ADR-008 | Two-step sign-in (V17): TOTP, secrets encrypted with an application key | Accepted | Line 27 still lists MFA as a missing blocker (foundation F13). The demo key guard is platform F17. |
| ADR-009 | Tax calculation: effective-dated rates as data, recorded tax freezes inputs | Accepted | Statutory values need specialist validation (commercial finding 15). |
| ADR-010 | Platform identity and subscription enforcement (V42) | Accepted | Not inspected in depth. |
| ADR-011 | Company, site and warehouse access (V37): the tenant stays the company boundary; warehouse scope limits a scoped user | Accepted, to be superseded in part | Scope applies only to the warehouse-scoped account type (platform, P1 gap 2). ADR-E1 generalizes it. |
| ADR-012 | Durable browser writes during brief LAN outages (V43) | Accepted | No capture time is stored (manufacturing F5). |
| "Future integration contracts" | Adapters call validated commands; no fabricated vendor API; "no AI service receives customer data" | Accepted, partly stale | The AI sentence is stale since V63: the OpenRouter assistant receives live data for allowlisted tenants (foundation F13; platform F16). |

**Action (EP-13, F-8):** refresh ADR-005 line 38, line 27 and line 136 so that no ADR contradicts
`docs/FEATURES.md`.

## Proposed enterprise decisions

### ADR-E1 — Company layer under the tenant (Proposed; EP-2)

- **Context.** Today the tenant is the company and the transaction boundary (ADR-003, ADR-011). A user belongs to
  exactly one tenant, because `users.email` is unique installation-wide. Departments, cost centers and branches do
  not exist. The master prompt requires several companies with isolation, intercompany work and consolidation
  (`audit/platform.md` P1 gaps).
- **Decision.**
  - Add `companies` under `tenants`, and `company_id` on company-owned tables, with composite FKs
    `(tenant_id, company_id, …)`.
  - Add memberships (user × company × role), with company switching inside the session.
  - Every existing tenant gets one default company. Master data is marked shared or company-owned per table.
  - Periods, approval policies, numbering series and tax registration become per company.
  - PostgreSQL RLS on `tenant_id` and `company_id` is added as defence in depth after the application checks.
- **Consequences.**
  - It touches most tables. It is a high-risk migration (`11-migration-strategy.md`).
  - Until ADR-E2, a membership carries one of today's fixed roles.
  - The tenant row lock (ADR-002) may narrow to the company.
- **Alternatives considered.** One tenant per company: no shared master data and no consolidation. A company column
  without memberships: no per-company roles.

### ADR-E2 — Permission catalogue and roles as data (Proposed; EP-3)

- **Context.** There are nine roles in a `CHECK` constraint and about 350 `allow("ROLE")` calls. ADMIN passes every
  check, approval included. Policy roles are a regex over names (platform F4, F11, F12).
- **Decision.**
  - A catalogue of permissions, named per module and action (`purchasing.order.read`, `finance.journal.approve`,
    `cost.view` and so on).
  - Roles are permission sets per tenant. Memberships hold one or more roles.
  - `Actor.allow` checks permissions.
  - The nine roles are seeded so that today's matrix reproduces exactly.
  - Approver permissions are never implied by ADMIN.
  - Segregation-of-duties rules list conflicting permission pairs.
- **Consequences.**
  - A large mechanical change across the services.
  - The deny-by-default test from ADR-E6 becomes the regression net.
  - The web navigation reads permissions from `/api/auth/me`.

### ADR-E3 — Workflow engine for approvals (Proposed; EP-4)

- **Context.** `ApprovalPolicyService` has 7 document types with one level, one threshold and a list of roles. Four
  more maker-checker flows are coded by hand. There is no delegation, escalation or history beyond audit rows
  (platform "Approvals"; WF-001..009).
- **Decision.**
  - Generalize approval policies into versioned workflow definitions: ordered steps, a condition per step (amount,
    currency, site, document fields), approver permission, delegation windows and escalation timers.
  - Approval decisions are stored rows with comments.
  - The approver ≠ creator, editor and submitter rule stays, enforced by a DB `CHECK` as today.
  - Today's single-level policies migrate as one-step definitions.
- **Consequences.** It needs the job runner from ADR-E4 for escalation and the permission catalogue from ADR-E2 for
  approvers.

### ADR-E4 — Durable job runner and outbox dispatcher (Proposed; EP-4)

- **Context.** An outbox row is written with every audit event and never read. There is one `@Scheduled` job
  (licensing). Retention, notifications, email and scheduled reports have no runner (foundation F7; platform F9).
- **Decision.**
  - A DB-backed job table with leases, retries with backoff, a dead letter and a run history. Each job runs once
    across instances, through row locks.
  - An outbox relay delivers events at least once to registered consumers: in-app notifications, email, and later
    webhooks.
  - Consumers de-duplicate by event id through an inbox table.
  - A consumer without configuration reports `NOT_CONFIGURED`, as ADR-004 requires.
- **Consequences.** Retention of idempotency keys and outbox rows becomes possible (foundation F16). Webhooks (EP-13)
  build on it.

### ADR-E5 — Sequential document numbering (Proposed; EP-2)

- **Context.** Numbers are `PREFIX-YEAR-<6 random hex>`. They are not sequential and not gap-free. Several document
  types have no collision retry, and the year comes from the JVM zone (foundation F3; platform F7; supply F16).
- **Decision.**
  - A `numbering_series` table per company, document type and fiscal year: prefix, padding, next value.
  - Numbers are allocated under a row lock in the document's own transaction. A rollback therefore releases the
    number and gaps cannot occur.
  - Fiscal documents (invoices, credit notes) must use a gap-free series.
  - Existing numbers are never changed.
- **Consequences.**
  - The series row becomes a hot lock per document type. Measure it under load (EP-13).
  - A Sri Lanka specialist confirms the statutory rule.

### ADR-E6 — Deny-by-default read authorization (Proposed; EP-1a)

- **Context.** Many read services never call `allow()`. `EntitlementInterceptor` checks plan modules, not roles. The
  UI hides pages, but the API still serves them (platform F1).
- **Decision.**
  - Every read endpoint and every `/api/state` section declares its allowed roles (later, permissions).
  - A test generated from the handler mappings fails for any endpoint without a declaration, and asserts 403 for
    every role outside it.
  - Cost and value fields are projected by role.
- **Consequences.** New endpoints cannot ship unguarded. ADR-E2 later swaps roles for permissions behind the same test.

### ADR-E7 — Audit trail v2 and correlation ids (Proposed; EP-1b)

- **Context.** `audit_events.actor` is the display name. There is no entity id, before/after, request id, IP or user
  agent. Server errors are not logged and have no correlation id (platform F3; foundation F1).
- **Decision.**
  - A request filter assigns a correlation id. The id is carried in the logging context, response headers,
    ProblemDetail and audit rows.
  - `Store.audit` records actor id, actor email, entity type, entity id and request context.
  - Sensitive changes record a before/after document. Old rows are left as they are.
  - Every 5xx is logged at ERROR with the id.
- **Consequences.** It is additive. EP-3 adds a TRUNCATE guard and a hash chain on top.

### ADR-E8 — Structured source references on journal entries (Proposed; EP-5, rule used in EP-1c)

- **Context.** Journal entries carry free-text references only. Stock, manufacturing, quality and maintenance postings
  cannot be traced back to a document id. A document-owned entry can be reversed from the GL (finance F1, F4).
- **Decision.**
  - EP-1c: a document-owned entry is reversed only through its document. The GL reversal refuses it.
  - EP-5: add `journal_entries.source_type` and `source_id`, set by `Store.journal` overloads, with an optional unique
    key `(tenant, source_type, source_id, purpose)` so a second posting of the same event fails in the database.
- **Consequences.** It gives drill-down from any ledger line, and DB-level duplicate protection (FIN-040, FIN-041).

## Multi-business architecture decisions (Accepted; plan V2.2)

The fourteen decisions of `docs/MULTI_BUSINESS_PLAN.md` section 3 (MB-ADR-01 to MB-ADR-14), recorded as ADR-E9 to
ADR-E22 in plan order, so ADR-E(n+8) is MB-ADR-n. Each was approved by the owner with plan V2.2 (D1). Evidence
abbreviations: M/ = `services/erp-api/src/main/resources/db/migration/`, J/ = `services/erp-api/src/main/java/lk/dexlanka/erp/`.

### ADR-E9 — Modular monolith on the current stack (MB-ADR-01; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** The code already has clear packages (`lk.dexlanka.erp.*`) and the team is three agents; the stack is Java 21, Spring Boot 3.5, React/Vite/TS and PostgreSQL 17 with Flyway.
- **Decision.**
  - Keep one deployable API and one web app on the current stack. Add modules as packages, not services.
  - No microservices, Kubernetes or distributed database.
- **Consequences.**
  - One transaction still writes document, ledger, journal, audit and outbox (`Store.once`). Operations stay simple.
  - Module boundaries are enforced by package rules and tests, not by the network.
- **Alternatives rejected.** Microservices or a distributed database: operational cost far above what three agents and the pilot need.
- **Governs.** MB-0 to MB-32 (all phases).

### ADR-E10 — Pool model by default, silo for enterprise, stamps later (MB-ADR-02; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** All customers share one schema keyed by `tenant_id` (M/V1:1-10, 385 composite FKs). Large or on-prem customers need isolation the pool cannot give.
- **Decision.**
  - Default is the pool model: shared database, `tenant_id` plus RLS (MB-ADR-03).
  - Silo (dedicated database or server) for enterprise or on-prem, with the same code and migrations.
  - Design provisioning so groups of workspaces can later move to deployment stamps (one DB and app stack per group).
- **Consequences.**
  - No per-customer code fork. Operator tooling must address a workspace by stamp as well as by id.
  - Per-tenant backup and restore must work in both models (MB-31).
- **Alternatives rejected.** Database per tenant for everyone: migration and cost scale with the customer count.
- **Governs.** MB-1, MB-12, MB-14, MB-31.

### ADR-E11 — Row-level security as the second wall (MB-ADR-03; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** No `ROW LEVEL SECURITY` exists in any migration. Isolation is convention only. Docker and `compose.hosted.yaml` connect as the `POSTGRES_USER` superuser and run Flyway (`compose.yaml:6`, `application.yml:16`). Only the Windows roles script is correct (`deploy/windows/sql/roles.sql`).
- **Decision.**
  - Runtime role is NOSUPERUSER, NOBYPASSRLS and not the table owner. Flyway runs under a separate owner role.
  - `ENABLE` and `FORCE ROW LEVEL SECURITY` on every tenant-owned table, with default deny.
  - `tenants.id` is `text` (M/V1:1), so the context function is `app_current_tenant()`, `NULLIF(btrim(current_setting('app.tenant_id', true)), '')`, with no uuid cast. A missing, empty or malformed value matches no row.
  - Context is set only by `set_config('app.tenant_id', <actor tenant>, true)` (transaction-local) from the server-side actor, never from request input. Session-level `SET` is forbidden (CI grep). Access outside a transaction sees nothing.
  - Every table is classified in `docs/database/TABLE_CLASSES.md`; CI fails on an unclassified table or a tenant-owned table without forced RLS. Required tests are listed in plan section 5 (MB-1g).
- **Consequences.**
  - Every code path, job and consumer must run inside a transaction with context. Cross-workspace jobs use the platform role explicitly.
  - Views use `security_invoker = true`; `SECURITY DEFINER` functions are allow-listed.
- **Alternatives rejected.** Application-only filtering (today's state, no second wall); a session-level `SET` (leaks across pooled connections); a uuid-cast context (wrong for `text` ids).
- **Governs.** MB-1b to MB-1g.

### ADR-E12 — Global person identity plus workspace memberships (MB-ADR-04; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** `users.email` is globally UNIQUE and each user has one `tenant_id` (M/V1:2), so an accountant or owner of several shops needs several logins. 213 `REFERENCES users(id)` FKs carry no tenant.
- **Decision.**
  - Keep `users` as the per-workspace account row. Add a global `persons` table for e-mail, password hash, MFA secret and recovery.
  - MB-2a adds `users.person_id`, moves global e-mail uniqueness to `persons` and adds `UNIQUE(tenant_id, person_id)`. Existing users migrate 1:1, so `users.id` never changes and no FK breaks.
  - MB-1d then converts the 213 user FKs to `(tenant_id, user_id) -> users(tenant_id, id)` by expand and contract, after MB-2a is merged so the FK target is final.
  - Roles and company/branch scope belong to the membership.
- **Consequences.**
  - Until MB-1d, RLS on `users` and referencing tables blocks cross-workspace reads; MB-1d adds the integrity guarantee.
  - Replaces the EP-2 V72 membership design (see ADR-E1, MB-28).
- **Alternatives rejected.** Move FKs to a new `memberships` table first: breaks 213 FKs at once.
- **Governs.** MB-1d, MB-2a to MB-2d, MB-7.

### ADR-E13 — Tenant resolved by host before sign-in (MB-ADR-05; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** Tenant resolution is from the signed-in user only (`J/platform/SecurityConfig.java:59-68`). V96 Caddyfile routes two fixed domains. Branded sign-in needs the workspace known first.
- **Decision.**
  - Add `workspace_domains`. The host selects the workspace before authentication.
  - Unknown hosts are rejected. Sign-in errors are generic (no tenant or user enumeration).
  - Host-only cookies, `__Host-` prefix on custom domains, HSTS, no open redirects. Custom domains (MB-2h) are optional in R1.
- **Consequences.**
  - A signed-in user whose workspace differs from the host is refused. Reverse-proxy and TLS automation become part of MB-14.
  - The frontend never supplies an authoritative tenant id.
- **Alternatives rejected.** Tenant chosen by a typed workspace code or a path prefix: weaker branding and easier enumeration.
- **Governs.** MB-2e to MB-2h, MB-3.

### ADR-E14 — Five server-side gates in a fixed order (MB-ADR-06; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** Entitlements exist only per plan module (`resources/entitlements/modules.json`, `EntitlementInterceptor.java:31,84`); there are no per-workspace switches, roles are a fixed list (`ReadAccess.java:17-58`).
- **Decision.**
  - Evaluate server-side, in order: plan entitlement, workspace capability, user permission, organizational scope, deployment feature flag.
  - The UI hides what a gate denies but never replaces the server check.
- **Consequences.**
  - Four different questions stay separate: may buy, has switched on, may do, may do here. Each denial reports which gate failed (audited).
  - Extends ADR-E2 (permission catalogue) and ADR-E6 (deny-by-default).
- **Alternatives rejected.** One merged permission flag: cannot tell a plan limit from a role limit.
- **Governs.** MB-5, MB-7, MB-12.

### ADR-E15 — Business profile and capability packs as versioned data (MB-ADR-07; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** Industries differ (retail, grocery, repairs, food service). Shared screens must not branch on industry. V83 already has a package schema.
- **Decision.**
  - Profiles and capability packs are versioned data extending the V83 package schema, applied at provisioning and upgradable.
  - No `if (industry == ...)` in shared screens or services; behaviour comes from enabled capabilities and configuration.
- **Consequences.**
  - New industries are added as data plus modules, without forking. Pack versions need migration and rollback rules.
  - Profile role templates are named permission bundles (MB-5a), not code.
- **Alternatives rejected.** Per-industry code branches or per-industry builds.
- **Governs.** MB-5, MB-6, MB-11.

### ADR-E16 — Theme is validated tokens only (MB-ADR-08; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** Only accent and logo exist (V96, unmerged); fonts, colours and about 58 'DexLanka' strings are hard-coded. V96 stores the logo inline.
- **Decision.**
  - A theme is a validated token set (colours including status, fonts, sizes, radius, density, layout; light and dark).
  - No customer CSS or JavaScript. Fonts are self-hosted and vetted. Publishing runs a WCAG contrast check.
- **Consequences.**
  - No injection surface, and offline or on-prem installs work without external font hosts.
  - Brand strings must be removed from web, API messages and error pages (MB-3b).
- **Alternatives rejected.** Free-form custom CSS/JS: XSS and support risk; third-party font CDNs: privacy and offline failure.
- **Governs.** MB-3a to MB-3e.

### ADR-E17 — Gap-free numbering series (MB-ADR-09; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** Document numbers are `PREFIX-YEAR-<6 random hex>`: not sequential, not gap-free. Sri Lankan tax-invoice numbering needs a controlled sequence.
- **Decision.**
  - One series per company, document type, branch and fiscal year, allocated inside the posting transaction so a rollback never burns a number.
  - Existing random numbers are kept for history. Offline devices use a pre-allocated block, gap-free within the block (plan section 8).
- **Consequences.**
  - Posting takes a row lock on the series; this is the first lock in the granular order of MB-ADR-10.
  - Supersedes the proposed ADR-E5 where they differ (per-branch dimension).
- **Alternatives rejected.** Database sequences (gaps on rollback); keeping random numbers (fails the legal requirement).
- **Governs.** MB-27, MB-30, MB-29.

### ADR-E18 — Granular locking, only after a benchmark (MB-ADR-10; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** ADR-002 takes a tenant row lock per command: a throughput ceiling with no lock timeout and no load test.
- **Decision.**
  - Replace the tenant-row lock only after a recorded benchmark shows the need and the gain.
  - Then lock per series, document, register and stock balance in a fixed order (series, document, register, stock balances by item) with bounded retry on SQLSTATE 40001 and 40P01.
- **Consequences.**
  - Deadlock and serialization retries become part of every write path and need dedicated tests.
  - Until then ADR-002 stands unchanged.
- **Alternatives rejected.** Optimistic removal of the lock now: unproven and risks ledger correctness.
- **Governs.** MB-27, MB-10, MB-26.

### ADR-E19 — Attachment store with pluggable backends (MB-ADR-11; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** There is no upload or attachment capability, and the V96 logo is stored inline. Images, repair photos and imports need files.
- **Decision.**
  - One attachment service with local-disk and S3-compatible backends, private by default, served only through signed expiring links after an authorization check.
  - Paths include the tenant; files are never publicly cached by a CDN.
- **Consequences.**
  - Works hosted and on-prem. Backup must include the store (MB-31). Needs size, type and malware-scan policy (MB-4).
  - MB-4a depends on MB-1c.
- **Alternatives rejected.** Database blobs (backup size, performance); public buckets (leak risk).
- **Governs.** MB-4a to MB-4d.

### ADR-E20 — Offline POS is bounded, device-registered and allocation-based (MB-ADR-12; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** A network partition cannot guarantee central stock consistency, so an unlimited offline promise is unsafe.
- **Decision.**
  - Registered, non-revoked devices sell only from a central register allocation (items, lots, serials) within limits: 12 h, 200 queued sales, per-register value caps.
  - Cash only by default; refunds disabled by default; cached prices and tax at most 24 h old.
  - Queue lives in IndexedDB scoped to the device, encrypted, with an append-only journal and encrypted recovery file. Sync posts each sale in order through the normal path with the device transaction id as idempotency key.
  - Over-allocation becomes a stock exception, never negative stock (plan section 8.3).
- **Consequences.**
  - Some residual risk remains (device loss before sync) and is documented for customers.
  - Policy values need owner approval (D15); R2 by default, R1 only if D22 requires it.
- **Alternatives rejected.** Unlimited offline selling with later reconciliation: oversells and unrecoverable conflicts.
- **Governs.** MB-29, MB-10, MB-30.

### ADR-E21 — Expand-and-contract migrations (MB-ADR-13; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** Three agents add migrations in parallel. Stranded reservations V72 to V75 sit below main's top and cannot merge with `outOfOrder=false`.
- **Decision.**
  - Never edit an applied migration (on main or applied to any supported environment).
  - Renumber only never-applied branch migrations; otherwise write a forward migration and a documented `flyway_schema_history` reconciliation.
  - Breaking changes (users to memberships, user FKs, item types, numbering) add new structures, backfill, switch reads, and remove old ones in a later slot.
  - Before merge: `flyway validate`, full migrate on an empty database, and upgrade from the previous snapshot with demo data. A higher slot never merges ahead of a reserved lower one.
- **Consequences.**
  - V72 to V75 are released only after the environment inventory (D25) shows no rows in `flyway_schema_history`; status on 15 December 2026 is unverified.
  - Superseded branches `phase5-v85` and `phase3-v37-sites` must not be merged.
- **Alternatives rejected.** Edit-in-place migrations or force-renumbering applied ones: checksum failures on deployed databases.
- **Governs.** All phases; plan section 13.

### ADR-E22 — Provider-independent adapters; no raw card data (MB-ADR-14; Accepted (owner approved plan V2.2, D1, 15 December 2026))

- **Context.** No mail, SMS or payment adapter exists. V94 card payment is manual confirmation. Provider choice (D13, D14) is open.
- **Decision.**
  - Payments, SMS/WhatsApp, e-mail and hardware sit behind adapter interfaces that call validated commands.
  - Hosted or tokenized payments only; no card number or CVV is stored.
  - External calls are never made inside a database transaction. Each attempt is a `payment_attempts` row with its own idempotency key and the MB-27d state machine; unique `(provider, provider_transaction_id)` and webhook event ids.
- **Consequences.**
  - Reduces PCI scope. The `unknown` state is resolved by status query or approved manual reconciliation, never auto-marked paid.
  - Manual card confirmation stays for terminals without integration.
- **Alternatives rejected.** Direct provider SDK calls in domain code; storing card data.
- **Governs.** MB-20b to MB-20e, MB-27d.
