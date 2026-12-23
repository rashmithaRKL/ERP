# Workspace lock benchmark (MB-27e), 23 December 2026

Every write command of a workspace starts with `Store.once`, which locks the workspace's `tenants` row
(`SELECT ... FOR UPDATE`) until the transaction commits. Writes of one workspace therefore run one at a time.
This page records what that costs and what was decided.

## Decision

- **Granular locks (per register, per document type) are not built. Migration V120 is unused.** With no import running,
  checkout meets the plan's target at every tenant size on the shipped single-host deployment, and also with the
  database on a separate server 0.5 ms away when a basket averages about 8 lines.
- **One change was made: a product import chunk now stops taking rows after 500 ms of holding the lock.** A 100-row
  chunk held it for 0.8 to 4.5 s and sales queued behind it.
- **One case still misses the target, by 7 %:** large tenant at peak, product import running, separate database server
  (sale p95 2.15 s against 2 s). On one host the same case is 0.79 s.

Where it would not hold:

| Condition | Result |
|---|---|
| Separate server, twice the large tenant's peak (6.7 sales/s) | p95 5.7 s, lock busy 99 % |
| 1 ms round trip and 5 ms commit, large tenant's peak | p95 8.7 s, lock busy 98 % |
| Separate server, large tenant's peak with 25-line baskets (computed from the hold time, not load-tested) | one workspace can post 2.1 such sales/s, the peak is 3.3/s |
| The one-request CSV import (items, partners, opening stock) | holds the lock for the whole file, see below |
| Separate server, large peak with back-office work | three of six back-office commands p95 0.51 to 0.66 s (target 0.5 s) |
| 16 writes in flight at once in one workspace | barcode scan p95 0.43 s on one host, 1.6 s separate (target 0.2 s), see "Connection pool" |

So before a large tenant is hosted with the database on its own server: keep the round trip at or under 0.5 ms, and
reduce the statements a sale runs under the lock (see "First lever").

## Threshold

From `docs/MULTI_BUSINESS_PLAN.md` §16: online POS sale posting p95 under 2 s excluding external payment, under
sustained load, checkout peaks and large imports; lightweight API p95 under 500 ms; barcode lookup p95 under 200 ms.
Tenant sizes: small 2 registers, medium 15, large 100.

The plan gives no arrival rates, so these were assumed: per register one sale a minute sustained and one every 30 s at
peak, 8 lines a basket. Large tenant: 1.67 sales/s sustained, 3.33/s peak. Medium: 0.5/s at peak, covered by the
8-till run (0.8/s). That run also has a stricter check of its own: p95 under 300 ms.

## Method

`services/erp-api/src/test/java/lk/dexlanka/erp/pos/TenantLockBenchmarkTest.java`, skipped in the normal suite:

```
node scripts/maven.mjs -f services/erp-api/pom.xml test -Dtest=TenantLockBenchmarkTest -Derp.lockBenchmark=true -DargLine=-Xmx768m
```

About 23 minutes; add `-Derp.lockBenchmark.only=import` for the import scenarios alone (about 4 minutes). Markdown
tables are written to `services/erp-api/target/lock-benchmark.md`.

- Real HTTP commands through MockMvc (security, module check, validation, service, database), one workspace, 16 tills,
  25 goods.
- Embedded PostgreSQL 14.15, `synchronous_commit` on, `fsync` off (the embedded server is started that way), Hikari pool
  of 10 (the production default).
- Database distance is added as a delay per statement and per commit:
  - **same host**: none (the shipped compose files run the API and PostgreSQL on one host);
  - **separate server**: 0.5 ms per round trip, 2 ms more per commit;
  - **slow link**: 1 ms per round trip, 5 ms more per commit.
- Per command: request latency, wait for the lock, time the lock was held (from the `FOR UPDATE` returning until the
  commit returned), statements run, wait for a pooled connection.
- Mixes: POS only; back office (goods receipts, sales orders create and confirm, journals create, submit and approve);
  mixed (60 % sales, 15 % receipts, 15 % sales orders, 10 % journals). Saturation runs 1, 4, 8 and 16 writers with no
  pause. Paced runs use random (Poisson) arrivals and count latency from the arrival.
- Machine: macOS, Intel i9-9980HK (16 logical processors), 32 GB, JVM 21 with `-Xmx768m`. One-minute load average 6.3 to
  6.1 in the first run and 6.1 to 9.3 in the second; other builds were running.
- Each run ends by checking that the books balance, no stock is negative, receipt numbers are gap-free on every
  register and no request failed. Both runs passed (5,222 and 716 sales).

Two runs were made. The first ran everything. Its import figures are not used: the application's scheduled job runner
also took chunks, so two workers imported at once. The second ran the imports with one worker, before and after the
change.

## How long a sale holds the lock

One till, 25 sales each. A sale runs about 48 statements plus 18 per line, all under the lock.

| Database | Lines | Statements | Lock held ms (mean) | Sales/s one workspace can post |
|---|---|---|---|---|
| same host | 1 | 66 | 15 | 69 |
| same host | 8 | 192 | 52 | 19 |
| same host | 25 | 498 | 135 | 7.4 |
| separate server | 1 | 66 | 58 | 17 |
| separate server | 8 | 192 | 177 | 5.7 |
| separate server | 25 | 498 | 478 | 2.1 |
| slow link | 1 | 66 | 110 | 9.1 |
| slow link | 8 | 192 | 328 | 3.0 |
| slow link | 25 | 498 | 819 | 1.2 |

## Paced load (the decision table)

POS sale posting, 8 lines. "Busy" is the share of the run the lock was held.

| Database | Scenario | Sales | p50 ms | p95 ms | max ms | Busy | Under 2 s |
|---|---|---|---|---|---|---|---|
| same host | 8 tills, 1 sale each 10 s | 85 | 57 | 95 | 120 | 5 % | yes (and under 300 ms) |
| same host | large sustained, 1.67/s | 99 | 58 | 102 | 134 | 9 % | yes |
| same host | large peak, 3.33/s | 214 | 62 | 121 | 158 | 19 % | yes |
| same host | large peak plus back office 1/s | 190 | 58 | 109 | 213 | 17 % | yes |
| same host | twice the large peak | 301 | 59 | 148 | 381 | 34 % | yes |
| separate server | 8 tills | 51 | 184 | 290 | 339 | 16 % | yes (under 300 ms, only just) |
| separate server | large sustained | 99 | 207 | 595 | 792 | 31 % | yes |
| separate server | large peak | 214 | 249 | 689 | 840 | 62 % | yes |
| separate server | large peak plus back office | 190 | 204 | 804 | 1108 | 57 % | yes |
| separate server | twice the large peak | 301 | 3711 | 5710 | 9558 | 99 % | **no** |
| slow link | 8 tills | 51 | 321 | 624 | 912 | 26 % | yes (over 300 ms) |
| slow link | large sustained | 99 | 404 | 1326 | 1736 | 51 % | yes |
| slow link | large peak | 214 | 2942 | 8651 | 9385 | 98 % | **no** |

Back-office writes queue behind sales. At the large peak with one back-office operation a second, their p95 was at most
116 ms on one host and 200 to 660 ms with a separate server, where three of the six command types were over 500 ms
(16 to 24 samples each).

## Saturation

Writers sending back to back, which is harsher than any till: 16 tills paying without pause is more than twice the
large peak. Commands per second stay flat as writers are added, as a single lock predicts.

| Database and mix | Commands/s at 1 / 4 / 8 / 16 writers | Sale p95 ms at 1 / 4 / 8 / 16 | Barcode scan p95 ms at 1 / 4 / 8 / 16 |
|---|---|---|---|
| same host, POS | 21 / 18 / 17 / 15 | 51 / 303 / 659 / 1186 | 4 / 5 / 7 / 431 |
| same host, back office | 101 / 142 / 120 / 123 | (no sales; slowest command 19 / 60 / 96 / 211) | 7 / 5 / 9 / 95 |
| same host, mixed | 21 / 32 / 41 / 32 | 141 / 277 / 347 / 747 | 9 / 5 / 4 / 271 |
| separate server, POS | 5.4 / 5.7 / 4.8 / 4.8 | 199 / 751 / 1926 / 3913 | 13 / 12 / 19 / 1570 |
| separate server, mixed | 10 / 12 / 10 / 11 | 202 / 575 / 1401 / 2032 | 12 / 12 / 15 / 881 |

With 16 tills paying without pause on a separate server a sale takes 3.3 s at the median and 3.9 s at p95.

## Imports

### Product import job (large peak, 1,000 rows)

| Database | Chunks | Import time | Lock held per chunk, p50 / max | Sale p95 | Sales |
|---|---|---|---|---|---|
| same host | 100 rows (before) | 10 s, 10 chunks | 849 / 944 ms | 935 ms | 22 |
| same host | 500 ms (now) | 15 s, 24 chunks | 509 / 515 ms | 793 ms | 35 |
| separate server | 100 rows (before) | 69 s, 10 chunks | 3025 / 4461 ms | **17.3 s** | 225 |
| separate server | 500 ms (now) | 76 s, 59 chunks | 524 / 541 ms | **2.15 s** (max 2.6 s) | 254 |

- The change is one constant, `ImportJobService.DEFAULT_CHUNK_TIME`. A chunk still takes at most 100 rows and at least
  one; rows not taken stay `PENDING` for the next chunk. Each chunk is still one transaction.
- The measurement runs chunks without pause. The real job runner takes at most 12 chunks per poll and then waits 5 s,
  which gives sales room but makes imports of many chunks take longer than shown. Shorter chunks mean more of them,
  so more of those rests.
- `ProductImportLoadTest` (10,000 rows, one host) passes with the change: 112 s, slowest chunk call 1.05 s.
- Starting a job checks every row under the lock: 0.13 to 0.25 s for 1,000 rows. A 20,000-row file was not measured.
- If the remaining 7 % matters before launch: lower the constant (slower imports), import outside the peak, or take the
  first lever below.

### One-request CSV import (500 items)

`/api/admin/imports/{kind}` validates and then commits the whole file in one transaction each, both under the lock.

| Database | Validate | Commit | Per row |
|---|---|---|---|
| same host | 2.6 s | 2.6 s | 5 ms |
| separate server | 7.1 s | 7.2 s | 14 ms |

Files may have up to 2,000 rows; scaled linearly (not measured) that is about 10 s (one host) or 29 s (separate
server) for each of the two steps, during which no sale of the workspace posts. It is an all-or-nothing import, so it was not split. Run it outside
opening hours; during trading use the product import job.

## Other findings

- **Connection pool.** With 16 writers, waiting commands hold all 10 pooled connections, and reads wait too: barcode
  scan p95 0.43 s on one host and 1.6 s with a separate server (target 200 ms). Reads never take the workspace lock
  (under 20 ms p95 up to 8 writers). The pool is shared by all workspaces, so one busy workspace can slow the others;
  granular locks would shorten the queue but not remove that. Nothing was changed. Options: a larger
  `spring.datasource.hikari.maximum-pool-size` (the Windows server sets `max_connections` 50), or a limit on writes in
  flight per workspace before they take a connection.
- **No `lock_timeout` or `statement_timeout`** is set for the API, so a stuck command would hold up its workspace until
  it ends.

## First lever

Fewer statements per sale: load the items, units, prices and lifecycle of all lines in one query each and batch the line,
lot and ledger inserts. On a separate server more than half of the hold is round trips (8 lines: 177 ms against 52 ms on
one host), so this raises what one workspace can post without changing any locking. The gain was not measured.

## If granular locks are needed later (design, not built)

Revisit when a workspace's peak sales per second times the lock hold in seconds passes 0.6, or sale p95 passes 1 s.

1. Sales take the workspace lock **shared**, every other command **exclusive**, both inside `Store.lock`. Use
   transaction advisory locks (`pg_advisory_xact_lock_shared` / `pg_advisory_xact_lock`): a waiting exclusive request
   goes ahead of later shared ones, while shared row locks (`FOR SHARE`) can starve a waiting writer. Every direct
   `SELECT ... FROM tenants ... FOR UPDATE` (imports, branding, theme, activation) has to go through `Store.lock`.
2. Sales against each other already use finer locks in a fixed order: register (receipt counter), session, customer,
   stock balances by (item, first expiry, first in), advances. Still needed: a per-key advisory lock (or the register
   lock) before the idempotency lookup, so a retry in flight cannot run twice.
3. A bounded retry on deadlock (`40P01`) and serialization failure (`40001`), outside the transaction (MB-ADR-10).
4. More race tests first: two registers selling the last unit, one key sent twice, period close against a sale, price
   change against a sale.

No schema change is needed for this design.

## Limits of this evidence

- One developer machine, embedded PostgreSQL 14 (production targets 17), `fsync` off, no Tomcat or real network. Treat
  the numbers as comparative; repeat on the pilot's hosting.
- A small data set (25 goods, a few thousand sales). The plan's 50,000-item catalogue was not loaded.
- Not measured: MRP runs, schedule publishing, year-end close and other long manufacturing or finance commands, and
  heavy reports running at the same time (they read without the workspace lock).
- Small sample counts for back-office commands in the paced runs, and for sales during the same-host import.
