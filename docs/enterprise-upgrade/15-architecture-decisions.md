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
