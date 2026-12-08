# 05 — Target architecture

**Summary.** Keep the modular monolith, the single PostgreSQL database and the `Store` command envelope. They are
the strongest part of the system and the audits found no defect in them that a split into services would fix. Add a
small number of shared platform components, each in an existing or new package of the same application: an
organization layer under the tenant, a permission catalogue that replaces hard-coded roles, a numbering service, a
workflow engine, a DB-backed job runner with an outbox dispatcher, an attachment store, an integration layer, and
observability. Each is added with additive migrations and a default that reproduces today's behaviour, so existing
tenants and the 638 tests keep working. No microservices, message broker, Kubernetes or second database are
proposed: nothing in the requirements or the measured load needs them, and each would multiply operating cost for a
product whose primary target is one Windows server per customer. Sources: the "Proposed subphases" of all six audits,
`audit/foundation.md` F1–F18, `audit/platform.md` PL-1 to PL-12, `docs/architecture/ARCHITECTURE.md`.

## Principles

1. **One writer path.** Every write still goes through `Store.once`, `Store.ledger` and `Store.journal`. New features
   (bins, delivery orders, payroll postings, fixed assets) post through them (`audit/supply.md` F19).
2. **The database guards integrity.** New tables get composite tenant FKs, CHECKs and immutability triggers, as today.
3. **Additive and backward compatible.** Nullable columns with backfill, `NOT VALID` then `VALIDATE` constraints,
   defaults that equal current behaviour, existing endpoints kept (`audit/foundation.md` F-3; `audit/supply.md`
   "Proposed subphases").
4. **Measure before changing concurrency.** The tenant-wide lock stays until a benchmark shows it is the limit
   (ADR-002; `audit/foundation.md` F4, F-5).
5. **No fake integrations.** An adapter without credentials or hardware shows `NOT_CONFIGURED`, never success
   (`ARCHITECTURE.md:33`; INT-027).

## Target picture

```
                 React workspace (same app; navigation driven by permissions)
                                   │
          ┌────────────────────────┼─────────────────────────┐
          │ session + CSRF         │ API key / client cred.  │ portal session
          ▼                        ▼                         ▼
   ┌─────────────────────────────────────────────────────────────────────┐
   │ Spring Boot modular monolith                                         │
   │  request filter: correlation id, structured log, rate limits         │
   │  SessionGuard → OrgScope (tenant, company, sites) → Permission check │
   │                                                                      │
   │  domain packages (catalog, inventory, sales, manufacturing, …)       │
   │      │ commands                         │ queries (permission-gated) │
   │      ▼                                  ▼                            │
   │  Store.once ─ ledger ─ journal ─ audit v2 ─ outbox                   │
   │  platform services: numbering · workflow · permissions · posting     │
   │                     profiles · attachments · integration registry    │
   │  job runner (DB-backed): outbox relay, notifications, retention,     │
   │                          recurring journals, depreciation, reports   │
   └─────────────────────────────────────────────────────────────────────┘
                                   │
                       PostgreSQL (one database; RLS as defence in depth)
                       + file store for attachments (local volume first)
```

## Components to add

### 1. Organization layer (EP-2)

- **What.** `companies` under `tenants`; branches; departments; cost centres; a site on every operational document.
  Memberships let one person work in several companies of a tenant, and the session carries the active company.
- **How.** Every existing tenant gets one default company. Company-owned tables get a nullable `company_id`,
  backfilled, then made required. Company scope comes from the session, never the request body. Periods, numbering
  series, approval policies and tax registration become per company. PostgreSQL RLS on `tenant_id` (later
  `company_id`) is added as defence in depth, not as the main control.
- **Why.** ORG-001, ORG-009, ORG-012, ORG-021, FIN-018, FIN-019 and scenario F (TST-021) all need it. Production
  output, returns and reservations must become site-aware at the same time (`audit/supply.md` F2, F3).
- **Not chosen.** One database or schema per company. It would block consolidation and intercompany postings and
  multiply migrations.
- **Sources.** `audit/platform.md` PL-5, PL-6; `audit/finance.md` FIN-F, FIN-K; `audit/supply.md` SUP-2.

### 2. Permission catalogue (EP-1 for read gating with current roles; EP-3 for the model)

- **What.** `permissions` (module.action and field permissions such as `cost.view`), `roles` as data,
  `role_permissions`, `user_roles` (several per user). The nine current roles are seeded as system roles.
- **How.** `Actor.allow("ROLE")` maps to permissions, so the ~350 call sites change mechanically. Query services and
  `/api/state` sections check read permissions. Projections drop cost fields without `cost.view`. Navigation comes
  from `/api/auth/me`. SoD rules list conflicting permissions and bind ADMIN too.
- **Why.** Closes SEC-001, SEC-002, SEC-004, SEC-008, SEC-017. A deny-by-default test generated from the catalogue
  replaces the hand-picked 403 list in `RoleAccessMatrixTest` (`audit/platform.md` F1).
- **Order.** EP-1 first closes the open reads with the current roles (PL-1). EP-3 then moves to the catalogue (PL-2,
  PL-4) without changing behaviour.

### 3. Audit trail v2 and observability (EP-1)

- **What.** `audit_events` gains `actor_id`, `actor_email`, `entity_type`, `entity_id`, `changes jsonb`,
  `request_id`, `ip`, `user_agent`. A request filter creates a correlation id, puts it in the MDC, the response header
  and every ProblemDetail. Every 5xx is logged at ERROR with a stack trace. Structured JSON logs. A security event log
  for sign-in success, failure, MFA failure and lockout.
- **Later (EP-13).** Actuator and Micrometer on a management port; liveness and readiness split; a TRUNCATE guard and
  a hash chain on the audit table.
- **Sources.** `audit/platform.md` F3, F6, F8, PL-3; `audit/foundation.md` F1, F12, F-0a.

### 4. Numbering service (EP-2)

- **What.** `numbering_series` (company, document type, prefix, pattern, fiscal year, next value), allocated under a
  row lock inside the command transaction. Gap-free for fiscal documents (invoices, credit notes).
- **How.** Existing numbers stay. Documents switch to the series one type at a time. The business-zone year replaces
  `Year.now()`.
- **Why.** ORG-014, WF-011, ARC-027; random numbers also collide without retry in several services
  (`audit/foundation.md` F3; `audit/supply.md` F16). Sri Lanka rules need specialist confirmation.

### 5. Posting profiles and source references (EP-5, with the reversal guard in EP-1)

- **What.** `journal_entries.source_type` and `source_id`, filled by `Store.journal` overloads, with a unique key per
  source event. A `posting_profiles` table (event × item group or warehouse → account) whose default reproduces
  today's hard-coded codes.
- **Why.** FIN-040, FIN-041, MFA-015 and the reversal defect: once entries know their source document, the GL
  reversal can refuse document-owned entries by rule, and a duplicate posting becomes impossible at DB level
  (`audit/finance.md` F1, F4, F7, FIN-B).

### 6. Workflow engine (EP-4)

- **What.** Extend `ApprovalPolicyService` rather than replace it: approval steps (level, condition, amount band,
  currency, approver role or permission), delegation windows, escalation timers, and an `approval_decisions` history.
  New document types: refunds, credit notes, period reopen, GL reversal, price overrides, requisitions, customer
  returns, leave.
- **How.** Today's single-level policies become one-step workflows and stay the default. Creator ≠ approver stays,
  enforced by DB CHECK where it exists today. Escalation runs on the job runner.
- **Why.** WF-001 to WF-009, WF-023; `audit/finance.md` F3; `audit/platform.md` F10, PL-8. A third-party BPM engine is
  not proposed: the required flows are approval chains on documents the application already owns.

### 7. Job runner and outbox dispatcher (EP-4)

- **What.** A DB-backed job table (type, payload, run-at, attempts, status, last error) polled with
  `FOR UPDATE SKIP LOCKED`, so exactly one instance runs each job. An outbox relay delivers `outbox_events` at least
  once with backoff and a dead letter. Consumers: in-app notifications, email (SMTP adapter), webhooks (EP-13),
  retention of idempotency keys and outbox rows, scheduled reports, recurring journals, depreciation runs.
- **Why.** Spring has one scheduled job today and nothing reads the outbox (`audit/foundation.md` F7;
  `audit/platform.md` F9). A broker (Kafka, RabbitMQ) is not needed: volumes are per tenant and PostgreSQL already
  holds the outbox in the same transaction as the business change.
- **Sources.** `audit/foundation.md` F-4; `audit/platform.md` PL-9.

### 8. Attachment store (EP-11)

- **What.** `attachments` and `attachment_versions` (owner entity, file metadata, hash, size, content type, scan
  status) plus a storage port with a local-volume implementation first. Object storage is a later adapter.
- **How.** Streamed upload and download; server-side type allow-list and size limit; quarantine until scanned; the
  scanner is BLOCKED until an install is approved, and the UI shows that state; a permission check on every download;
  immutable versions.
- **Why.** No file storage exists (`audit/commercial.md` finding 12). PLM drawings, proof of delivery, expense receipts,
  certificates of analysis and portals all depend on it (`audit/commercial.md` C9; `audit/supply.md` SUP-5).

### 9. Integration layer (EP-13)

- **What.** Service accounts with API keys or OAuth client credentials and scopes; a `/api/v1` alias; an OpenAPI
  contract test; signed webhooks with timestamps and duplicate detection, fed by the outbox relay; an integration log;
  per-credential rate limits; an adapter interface for bank statements, payment gateways, e-commerce and POS.
- **Why.** INT-001 to INT-028. Today the only credential is a browser session (`audit/platform.md` PL-10).

### 10. Read side (EP-1, then EP-12)

- **What.** A `truncated` flag on capped `/api/state` sections, then server-side search endpoints for pickers and
  keyset-paged lists for high-volume tables. Background exports (CSV, XLSX) on the job runner.
- **Why.** `audit/foundation.md` F2, F15, F-1; `audit/commercial.md` finding 16.

### 11. Warehouse locations (EP-6)

- **What.** `storage_locations` (warehouse → zone → rack → shelf → bin) and a location on lot balances and ledger
  rows, with an UNASSIGNED location per warehouse so existing data keeps working. Generalized reservations with a
  source type (MO, sales order line, transfer). Lot attributes for expiry and supplier lot. Serials.
- **Sources.** `audit/supply.md` F1, F4, F5, SUP-3 to SUP-6.

## What stays as it is

| Keep | Why | Source |
|---|---|---|
| One Spring Boot application and one React app | Package boundaries already exist; ArchUnit rules can enforce them | `audit/foundation.md` F17 |
| `Store.once` with mandatory idempotency keys | Correct; tested; the offline queue depends on it | `audit/foundation.md` positives |
| Trigger-maintained stock balances and non-negative CHECKs | Strong; the only writer is `Store.ledger` | `audit/supply.md` F15, F19 |
| Deferred journal balance trigger and immutable history | Strong | `audit/finance.md` "sound" list |
| The tenant row lock | Correct; replace only after a benchmark | ADR-002; `audit/foundation.md` F-5 |
| Plain JDBC, no ORM | Consistent across 29 packages; no finding blames it | ARC-002 ("acceptable but unenforced") |
| The Windows server deployment with encrypted backups | Primary customer target; add PITR rather than replace | `audit/foundation.md` F5, F-6 |
| The rule-based assistant with an optional rephrasing model | Already permission-scoped; harden after EP-1 | `audit/platform.md` flow 8, PL-12 |

## Explicitly not proposed

| Option | Reason |
|---|---|
| Microservices | No module needs independent scaling or deployment. Splitting would break the single transaction that keeps stock, GL and audit consistent. |
| Kubernetes or a service mesh | The primary target is one Windows server per customer. Docker Compose has not even been executed yet (`audit/foundation.md` flow 4). |
| A message broker | The DB outbox with a relay is enough for the expected volumes and keeps delivery transactional. |
| A second database or a separate reporting warehouse | Not justified before the load test (EP-13). Read replicas can come later for reports. |
| Replacing `Store` with an ORM | High risk across 29 packages for no audited benefit. |
| A third-party workflow/BPM engine | Approval chains on owned documents do not need one. |

## Coordination with work owned by another session

The claims table in `AGENTS.md` and the slot table in `services/erp-api/README.md` reserve slots for another Claude
session. They are not on `main` and this plan must not duplicate them:

| Slot | Scope | Touches |
|---|---|---|
| V49 | Year-end close, fiscal years, retained earnings | EP-5; the period-close fix in EP-1 must leave room for the year lock |
| V50 | Bank reconciliation and statement import | EP-5; INT-007 |
| V51 | Costing variance drivers (read model) | EP-5, EP-8; conversion costing from time logs |
| V52 | Workforce and HR basics | EP-10; labour rates for costing |
| V53 | Industry starter packages | Lot expiry needs (food and beverage) in EP-6 |
| V54 | Subscription billing on the operator console | Operator console |
| V55–V58 (planned, per `AGENTS.md`) | Field-level cost visibility; background exports and cursor paging at scale; multi-currency; integration pass | EP-1/EP-3 cost visibility, EP-1/EP-12 paging and exports, EP-5 multi-currency |

New migrations for this programme must take numbers above the highest slot on `main` at the time and follow the
claiming rules in `AGENTS.md`.
