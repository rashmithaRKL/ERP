# 06 — Database analysis

**Summary.** The schema is the strongest layer of the product. The 33 migrations (V1–V48, 5,953 lines) create 145
tables: 138 carry `tenant_id NOT NULL` and 7 are platform tables by design. Every table has a primary key. Money and
quantities are `NUMERIC`, never floating point. There are 120 triggers: stock balances are maintained and checked by
trigger, journals must balance at commit, and posted history is immutable. The weaknesses are specific and fixable
with additive migrations: about 80 user-reference FKs are not tenant-composite, 170 business FK column sets have no
leading index, some posted operational tables (deliveries, receipts, production actuals) have no guard, only 3 tables
carry a version column, nothing is ever purged, a journal line can in theory be appended to a posted entry, and
entries carry no structured source reference. Structural gaps follow the feature gaps: no company, location, expiry,
serial, currency, dimension or attachment columns. Sources: `audit/foundation.md` (DB scan, F3, F8–F11, F16, DB rows),
domain findings in `audit/finance.md`, `audit/supply.md`, `audit/manufacturing.md`, `audit/platform.md` and
`audit/commercial.md`. The scan output is `foundation-db.json` in the session scratchpad; its FK-index check is
approximate (it ignores partial-index predicates).

## Inventory

| Measure | Value | Source |
|---|---|---|
| Migration files on `main` | 33 (V1–V17, V24–V30, V33, V34, V36, V37, V41, V42, V46–V48) | `audit/coverage.csv` |
| Migration lines | 5,953 | `audit/foundation.md` "Scope & coverage" |
| Tables | 145 (138 tenant, 7 platform); one table (`inventory_settings`) created and later dropped | foundation DB scan |
| Indexes | 275 | foundation DB scan |
| Triggers | 120; 95 tables have update or delete guards | `audit/foundation.md` positives |
| Functions | 85, including about 45 `protect_*` guards | foundation DB scan; `audit/foundation.md` flow 1 |
| Composite `(tenant_id, id)` FKs | 278 | `audit/platform.md` flow 5 |
| Money columns | 245 × `numeric(20,6)`; rates `numeric(9,4)` and `(9,6)`; no `real` or `double precision` | `audit/finance.md` "sound"; `audit/foundation.md` positives |
| Version columns | 3 tables (`inspection_plans`, `oee_day_snapshots`, `tax_regime_applications`) | `audit/foundation.md` F11 |
| Primary keys | Every table; text UUIDs (36 characters) | DB-001 |

Version numbers have gaps because feature slots were renumbered or delivered without a migration: V18–V23 moved to
V35–V40, V38–V40 stay unused, and V31, V32, V35, V43–V45 and V59–V67 have no schema change
(`services/erp-api/README.md` slot table). Flyway runs with `outOfOrder=false`, so a new migration must take a number
above the highest one on `main`. V49–V54 are reserved by another session and not on `main`.

## What the database enforces today

| Control | Mechanism | Source |
|---|---|---|
| Tenant ownership | `tenant_id NOT NULL` on 138 tables; composite FKs keep references inside a tenant | DB-006; `audit/platform.md` flow 5 |
| Stock integrity | `stock_ledger` insert trigger `apply_stock_entry` checks item, unit and warehouse against the lot and updates `stock_balances`; CHECK quantity ≥ 0, value ≥ 0, 0 ≤ reserved ≤ quantity | `V1:15,42-53`; `audit/supply.md` "Stock model" |
| Single stock writer | `Store.ledger` is the only code that inserts into `stock_ledger` (grep) | `audit/supply.md` |
| Journal balance | Deferred constraint trigger `JOURNAL_MUST_BALANCE`; one-side-only CHECK per line | `V1:55-60`; `V24:242-243` |
| Chart validity | Deferred FK from lines to the tenant's chart; header and inactive accounts refused | `V24:234-235,246-262` |
| Closed periods | Entry insert refused in a closed period | `V24:219-228` |
| One reversal per entry | Unique index on `reverses_entry_id` | `V24:200-216` |
| Immutable history | `reject_history_mutation` on audit events, stock ledger and journals; guards on posted adjustments, transfers, counts, dunning history, closings, schedule runs, recalls, OEE snapshots and downtime corrections | `V1:36-41`; `V5:206-261`; `audit/manufacturing.md` positives |
| Approved engineering data | Approved BOMs and lines immutable; MO operation snapshot frozen | `V2:7,22`; `V10:341` |
| Tax history | A rate version used by recorded tax cannot change or be back-dated | `V25:160` |
| Maker-checker | DB CHECK creator ≠ approver on journals, supplier payments and write-offs | WF-030; SEC-008 |
| Idempotency | `idempotency_keys` unique on the key, with action and payload hash | `V1:26`; DB-010 |

## Findings

Ranked by risk to existing data first.

| # | Severity | Finding | Evidence | Proposed change | Source |
|---|---|---|---|---|---|
| D1 | Medium | A journal line can be appended to an already-posted entry, including one dated in a closed period. The period trigger fires on entry insert only, and the balance trigger accepts a later balanced pair. Application code never does this. | `V24:219-228,246-262`; `V1:55-60` | `BEFORE INSERT ON journal_lines` refusing lines for entries not created in the current transaction or dated in a closed period; refuse entries with fewer than two lines at commit | `audit/finance.md` F9; FIN-001 |
| D2 | Medium | Journal entries have no structured source. Only free-text `reference`. Stock, manufacturing, quality and maintenance postings cannot be traced back to a document id, and nothing at DB level prevents posting the same source event twice. | `V1:22`; `V24:200-216` | `journal_entries.source_type`, `source_id` (nullable, indexed); optional unique `(tenant, source_type, source_id, purpose)` | `audit/finance.md` F4; FIN-040, FIN-041 |
| D3 | Medium | About 80 FK columns referencing `users(id)` (`created_by`, `approved_by`, `assignee_id`, `owner_id`, `technician_id`) are single-column, so only application code stops a cross-tenant user id. | `V1:11`; app checks `MaintenanceRules.java:165`, `QualityRules.java:97` | Composite FKs `(tenant_id, col)` → `users(tenant_id, id)`, added `NOT VALID`, then validated | `audit/foundation.md` F8; DB-002 |
| D4 | Medium | 170 business FK column sets (plus 156 audit-user FKs) have no leading index. Examples: `customer_invoices(tenant_id, entry_id)`, `manufacturing_orders(tenant_id, sales_order_id)`, `reservations(tenant_id, item_id)`, subledger `entry_id` and `reversal_entry_id`, `mfa_recovery_codes` tenant. | foundation DB scan; `V1:12,17`; `V26:15,235` | One additive index migration for FKs used in joins and drill-downs | `audit/foundation.md` F9; DB-005 |
| D5 | Medium | Posted operational history has no DB guard: `deliveries`, `receipts`, `production_actuals`, `reservations`, `inspections`. They have legitimately mutable counters (`returned`, `invoiced`), but identity and quantity columns can be updated and rows deleted. 50 tables are unguarded in total. | scan; `ReturnsService.java:112`; `SupplierInvoiceService.java:297` | Column-level guard triggers allowing only the counter columns to change; forbid DELETE | `audit/foundation.md` F10; DB-013 |
| D6 | Medium | Edits are last-write-wins. Only stock count entries check an expected version. | `CountService.java:170` | A `version` column and If-Match on editable documents and master data; 409 on a stale edit | `audit/foundation.md` F11; DB-011 |
| D7 | Medium | Audit rows store the actor's display name. No actor id, entity type or id, structured changes, request id, IP or user agent. | `V1:24`; `Store.java:216-224` | Additive columns; old rows keep the name | `audit/platform.md` F3; SEC-057 |
| D8 | Medium | Audit tamper resistance is partial: no TRUNCATE trigger, no hash chain; in Docker the application credential owns the schema and can disable triggers. Windows already separates schema owner and runtime role. | `V1:41`; `OPERATIONS.md:169` | Statement-level TRUNCATE guard, `prev_hash` chain with a verification job, non-owner runtime role everywhere | `audit/platform.md` F6; SEC-014 |
| D9 | Medium | No retention. `idempotency_keys`, `outbox_events` and `audit_events` grow forever; there is no legal retention setting. | ADR-002 (`ARCHITECTURE.md:19`) | Configurable retention with archive-before-purge, run by the job runner; ledgers excluded | `audit/foundation.md` F16; DB-012 |
| D10 | Medium | Supplier lot code is stored as the tenant-unique internal lot number. Two suppliers with the same batch code make the second receipt fail. | `ReceivingService.java:120-125`; `V1:14` `UNIQUE(tenant_id, number)` | A separate `supplier_lot` column; always generate the internal number | `audit/supply.md` F11; WMS-007 |
| D11 | Medium | BOMs have no `created_by`, `approved_by` or `approved_at`; status is only DRAFT or APPROVED; the active revision is implicit (newest approved). | `V1:8`; `BomGraph.java:99` | Add the columns with a CHECK approver ≠ creator; a current-revision pointer; OBSOLETE status; effective dates | `audit/manufacturing.md` F2, F10; MFG-002, MFG-003 |
| D12 | Low | `order_materials.required_qty` has no freeze trigger; only Java never updates it. | `ManufacturingService.java:127` | Trigger after APPROVED | `audit/manufacturing.md` F15 |
| D13 | Low | Ledger precision is 6 decimals while LKR has 2. Sub-cent residues reach statements; the seeded `ROUNDING` account is never posted. | `Store.java:73-74`; `V24:150` | Policy decision with an accountant: round postings to currency scale, residue to `ROUNDING`, keep unit costs at 6 dp | `audit/finance.md` F12; DB-007 |
| D14 | Low | Document numbers rely on a unique constraint and a random suffix. Most services do not retry on collision. | `Store.java:207-211`; `audit/supply.md` F16 | `numbering_series` table allocated under a row lock | `audit/foundation.md` F3 |
| D15 | Low | Downtime reasons and role names are fixed CHECK constraints; approval policy roles are a regex-checked CSV. | `V11:153`; `V24:17-19`; `V8:43-44` | Reason table; roles and permissions as data (EP-3) | `audit/manufacturing.md` F11; `audit/platform.md` F11, F12 |
| D16 | Info | No PostgreSQL row-level security. Isolation is application SQL plus composite FKs; the platform scan found no unscoped business query. | `Store.java:58` | RLS on `tenant_id` as defence in depth, with a SQL lint test | `audit/platform.md` F18 |

## Structural gaps (columns and tables that do not exist)

| Missing | Needed for | Source |
|---|---|---|
| `companies`, `company_id`, branches, departments, cost centres; site on documents | ORG, FIN dimensions, scenario F | `audit/platform.md` PL-5, PL-6; ORG-001, ORG-002 |
| Currency and rate on documents and journal lines | Multi-currency, FX | `audit/finance.md` F8; FIN-038 |
| Dimensions on journal lines | Cost-centre accounting, budgets | FIN-018, FIN-019 |
| `storage_locations` and a location on balances and ledger rows | Bins, putaway, picking | `audit/supply.md` F1 |
| Lot `manufactured_on`, `expires_on`; a serial table | FEFO, serials, food and beverage | `audit/supply.md` F4 |
| Reservation source type (MO, sales line, transfer) | Sales allocation, ATP | `audit/supply.md` F5 |
| Delivery order header | Pick, pack, POD | `audit/supply.md` F12 |
| Recall hold independent of lot status (`recall_lots`) | Recall containment | `audit/manufacturing.md` F1 |
| `captured_at` on queued operation reports | Correct OEE day after offline replay | `audit/manufacturing.md` F5 |
| Tenant legal profile (legal name, address, TIN, VAT number) | Sri Lanka tax invoice | `audit/commercial.md` finding 5 |
| Credit policy setting and override records | Credit control | `audit/commercial.md` C1 |
| Numbering series | Sequential fiscal numbers | `audit/foundation.md` F3 |
| Permissions, roles, user roles | Configurable RBAC | `audit/platform.md` PL-2 |
| Jobs, approval decisions, notifications | Workflow, outbox relay | `audit/platform.md` PL-8, PL-9; `audit/foundation.md` F-4 |
| Attachments and versions | DMS, PLM, POD, portals | `audit/commercial.md` finding 12 |
| HR tables (employees, attendance, leave, payroll) | HRM | `audit/commercial.md`; V52 reserved |

## Migration rules for the programme

1. Additive only: new tables and nullable columns, backfill, then `NOT NULL`. New constraints `NOT VALID`, then
   `VALIDATE` (`audit/foundation.md` F-3).
2. A default that reproduces today's behaviour: one default company per tenant, an UNASSIGNED location per
   warehouse, today's account codes as the default posting profile, today's roles as system roles.
3. Every new table: `tenant_id NOT NULL`, composite FKs, PK, index on FK prefixes, guard triggers on posted rows.
4. Validate each migration on a restored demo database before merge. There is no upgrade test from a previous
   release's database yet (TST-012).
5. Claim the migration number on `main` first (`AGENTS.md`).
