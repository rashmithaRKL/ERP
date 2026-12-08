# 11 — Migration strategy

**Summary.** The schema is managed by Flyway, forward-only, with `outOfOrder=false`. Main holds 33 migrations from V1
to V48 (5,953 lines). Some numbers were skipped on purpose when slots moved. Every enterprise phase must stay additive:

- new tables;
- nullable columns or columns with defaults;
- constraints added `NOT VALID`, then validated;
- no edits to an applied migration;
- no down migrations.

Slots are reserved on `main` before any code is written. V49–V54 belong to another Claude session. V55–V58 are planned
by that session. The next free number is V68. Because Flyway refuses out-of-order versions, merge order between
sessions is the main process risk. Rollback is a code revert for additive changes. On Windows, `Undo-ErpServerUpdate`
returns to the pre-upgrade database copy. After go-live the preferred fix is a forward fix. Sources:
`audit/foundation.md` (scope, F8–F10, F-3), `audit/foundation.csv` rows ARC-014, ARC-015 and TST-012,
`services/erp-api/README.md` (slot table and migration notes), `AGENTS.md` (claims) and
`docs/deployment/OPERATIONS.md` (upgrade and rollback).

## Current state

| Fact | Evidence |
|---|---|
| Flyway enabled; `outOfOrder` not set, so the Flyway default `false` applies | `services/erp-api/src/main/resources/application.yml` (`spring.flyway.enabled: true`); README "Flyway runs with `outOfOrder=false`" |
| 33 migration files, V1–V48 | `services/erp-api/src/main/resources/db/migration/` |
| Numbers with no file: V18–V23 and V38–V40 (slots renumbered away); V31, V32, V35 and V43–V45 (features delivered without a migration) | README slot table and notes under it |
| A feature that needs a second migration uses a sub-version (`V3_1__…`) | README, under the slot table |
| Precedent for `NOT VALID` constraints | `V5__inventory_operations.sql:36-37`, `V29__finance_integration.sql:6-8` |
| Migration tests | `ManufacturingIntegrationTest.failingMigrationRollsBackItsPartialDdl`, `ProcurementMigrationTest`, `SalesMigrationTest`, `TaxAccountMigrationTest` (TST-012 VC) |
| Per-tenant seed pattern: an `AFTER INSERT ON tenants` trigger seeds new tenants, and the migration runs the seed for existing tenants | README trigger table (V24 chart of accounts, V47 dunning levels) |
| Windows production: the API account cannot run DDL. Migrations run as `dexlanka_owner` through `ServerTool migrate` or the upgrade script. | `docs/deployment/OPERATIONS.md` (Hardened PostgreSQL 17, Upgrade and rollback) |
| Large backfill `UPDATE`s run inside one migration transaction. Fine at pilot size, risky at millions of rows. | `audit/foundation.csv` ARC-014 |

## Slot reservation

Each feature gets three numbers (README slot table, playbook section 4):

- one Flyway version;
- one `/api/state` order range (V*N* → *N*×100 … *N*×100+99);
- one demo seed offset (`DemoSeed.ORDER + N×10`).

| Slots | Owner (per `AGENTS.md`, 8 December 2026) | State |
|---|---|---|
| V1–V48 | various | on main |
| V49, V50, V51 | Claude Code lead session | reserved; no file on main |
| V52, V53, V54 | Claude Code lead session | reserved; no file on main |
| V55–V58 | Claude Code lead session | "planned"; not yet rows in the README table |
| V59–V67 | Codex | delivered, no migrations |
| **V68 and up** | free | the next enterprise slot |

**Procedure for every enterprise subphase that needs a migration:**

1. Fetch every branch. Read the slot table on `origin/main` and on every branch with new commits (`AGENTS.md`
   "Before starting any work").
2. Take the next free number above the highest row in the table.
3. Add the row (`reserved <date> (<tool/account>)`, with state range and seed offset). Commit that row alone. The user
   pushes it to `main` before any feature code.
4. Build on a branch named `phase<x>-v<N>` or in a worktree.
5. Merge in ascending version order. Mark the row delivered.

**EP-1 needs three slots,** for EP-1b, EP-1c and EP-1d. EP-1a and EP-1e need none. If reserved today, they would be
V68, V69 and V70.

### The out-of-order problem

Flyway refuses to apply a version lower than the highest applied one. If V68 (EP-1b) reaches `main` and a database
applies it before V49–V54 are merged:

- every database that applied V68 would refuse V49–V54;
- the lead session would have to renumber its unmerged migrations above V68 (`AGENTS.md`: "renumber your unmerged
  migration above it").

This has happened before (V18–V23 → V35–V40 → V43–V45).

**Mitigations.**

- Agree a merge order with the lead session before EP-1 starts. The preferred order is V49–V54 first. If they are
  not ready, EP-1 merges first and the lead session renumbers.
- Never restart the live demo API between two out-of-order merges (playbook section 3).
- Keep EP-1 migrations small, so renumbering is cheap for whoever has to move.

## Rules for additive migrations

1. **Never edit an applied migration.** Flyway checksums would fail on every installed database.
2. **Add, do not change.**
   - New tables.
   - New columns that are nullable or have a constant default.
   - New indexes, built `CONCURRENTLY` only outside Flyway's transaction. Inside Flyway, keep index builds on small
     tables or schedule them in a maintenance window.
3. **Constraints on existing data.** Add them `NOT VALID`, then `VALIDATE CONSTRAINT` in a later step, once the data
   is clean. This applies to the composite user FKs (foundation F8) and new `CHECK`s on BOMs (EP-1d).
4. **Keep old code working against the new schema.** A revert of the application must still run (expand, then
   migrate code, then contract much later or never). Dropping a column is a separate, owner-approved step after
   every installation has moved on.
5. **Tenant-scoped everything.**
   - `tenant_id NOT NULL` on every business table.
   - Composite FKs `(tenant_id, …)`.
   - From EP-2, `company_id` follows the same pattern.
   - Keep the positive findings: 0 float columns, NUMERIC money, a PK on every table (`audit/foundation.md`).
6. **History stays immutable.** Every new posted-document table gets a guard trigger in the same migration (the
   README trigger table pattern). Add a row to the README trigger table.
7. **Seeds per tenant.**
   - New system accounts, policies or levels use the `AFTER INSERT ON tenants` trigger.
   - The same migration runs the seed for existing tenants.
   - Demo data goes in the feature's demo seed, never in a migration.
8. **Backfills.** A backfill over a large table (`audit_events`, `stock_ledger`, `journal_lines`) is not done inside
   the DDL migration. Leave the new column null for old rows, or backfill in batches from a job (EP-4 job runner)
   after the migration.
9. **Every migration ships with a test.** It applies cleanly on the test database. Its constraints and triggers
   refuse what they should. Old rows remain readable.

## High-risk migrations ahead

| Migration | Phase | Why it is risky | Extra steps |
|---|---|---|---|
| `audit_events` new columns (`actor_id`, entity, `changes`, `request_id`) | EP-1b | The largest append-only table. A guard trigger refuses UPDATE, so no backfill is possible. | Nullable columns only. Old rows stay as they are, and the UI shows the stored name. |
| BOM approval columns and `CHECK` | EP-1d | The demo seed approves with a raw UPDATE (`demo/DemoSeed.java:96-97`). APPROVED BOMs are trigger-protected. | `CHECK` applies only when both columns are set. Adjust the guard trigger so the new columns can be set once on approval. Fix the demo seed. |
| Company layer: `company_id` on about 138 tenant tables | EP-2 | It touches every business table, every composite FK and every query. | Expand: a nullable column, default company per tenant, batch backfill. Then validate `NOT NULL` with `NOT VALID` → `VALIDATE`. Rehearse on a restored copy with timing. RLS last. |
| Composite user FKs, about 80 columns (foundation F8), and 170 business FK indexes (F9) | EP-13 (F-3) | Validation scans whole tables. Index builds lock writes. | `NOT VALID` then `VALIDATE`. Index builds in a maintenance window. Measure on realistic volume. |
| Numbering series replacing random numbers | EP-2 | Fiscal numbers must stay unique and gap-free. Existing numbers must not change. | A new table and a new allocator. Existing documents untouched. A concurrency test with 50 allocations. |
| Currency and rate on documents and journal lines | EP-5 | Columns on the largest financial tables. Every posting path changes. | Nullable with a functional-currency default. The golden test proves today's postings are unchanged. |
| History guard triggers on `deliveries`, `receipts`, `production_actuals`, `reservations`, `inspections` (F10) | EP-13 (F-3) | Existing code updates counter columns (`returned`, `invoiced`). | Column-level guards that allow only those counters. Run the full suite before merge. |

### Procedure for a high-risk migration

1. **Design review.**
   - Write the expand, backfill and contract steps.
   - List the locks each statement takes.
   - Set `lock_timeout` and `statement_timeout` inside the migration.
2. **Rehearse on a restored database.**
   - Use the Windows drill (`Restore-ErpDatabase.ps1 -Drill`) or the Docker restore script to get a copy of the
     latest backup.
   - Apply the migration and record the duration.
   - Run the consistency checks (journals balance, stock equals ledger).
3. **Rehearse on realistic volume.** Use the benchmark data set proposed in `docs/ROADMAP.md` (1M stock-ledger rows,
   100k MOs) once it exists (EP-13). Until then, state that timings are on demo data.
4. **Upgrade with a safety copy.** `Update-ErpServer.ps1` makes a verified `pre-upgrade` backup and a rollback
   database copy before it migrates.
5. **Rehearse the rollback.** Run `Undo-ErpServerUpdate.ps1` on the rehearsal copy.
6. **Sign-off.** The owner approves the migration before it reaches a customer installation.

## Rollback

| Situation | Rollback | Data written after the upgrade |
|---|---|---|
| Additive migration, code defect found before go-live | Revert the merge commit and redeploy the previous jar. The new tables and columns stay, unused. | kept |
| Windows installation, upgrade failed or must be undone | `Undo-ErpServerUpdate.ps1 -UpgradeId <id>`: the previous jar, and the rollback copy renamed back to `dexlanka`. The upgraded database is kept as `dexlanka_failed_<id>`. | **lost** (the rollback copy predates it). Recovering it is manual. |
| Docker installation | No rollback procedure exists (ARC-015). Restore the pre-upgrade backup with `scripts/restore-recovery.sh` into a new database and switch. | lost |
| Defect found after go-live | **Forward fix:** a new migration and code that corrects the state. | kept |

There are no down migrations, by design (ARC-015). A rollback that loses data written after the upgrade is only
acceptable right after the upgrade. Each upgrade plan must state the window in which `Undo-ErpServerUpdate` is still
acceptable.

## Verification limits

- The migration scan in `audit/foundation.md` is static, and its FK-index analysis is approximate.
- The upgrade and rollback scripts were drilled once on 24 MB of demo data. That was a same-version update, with a
  schema change for the undo (`docs/deployment/OPERATIONS.md`, recorded drill of 3 December 2026). No upgrade from
  one release to the next has been tested with real data (TST-012 problem column).
