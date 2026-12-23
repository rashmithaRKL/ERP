# Deploy and rollback runbook (MB-14b)

How a release of DexLanka Manufacturing Pro reaches a server, how it is checked, how it is taken back, and what to do
when the database migration fails during a deploy (plan scenario 11). Who does each step in the hosted service and in an
on-premises installation is in [RESPONSIBILITY_MATRIX.md](RESPONSIBILITY_MATRIX.md).

**Status (23 December 2026).** Written from the repository as it is: `compose.yaml`, `compose.hosted.yaml`,
`compose.staging.yaml`, `infrastructure/docker/**`, `scripts/backup.sh`, `scripts/restore-recovery.sh`,
`scripts/health.mjs`, the MB-14a endpoints and the Windows scripts in `deploy/windows`. What is proved and what is not:

| Path | Proved | Not proved yet |
|---|---|---|
| Windows server (V35/V44): `Update-ErpServer.ps1`, `Undo-ErpServerUpdate.ps1`, `Restore-ErpDatabase.ps1` | Drilled on 3 December 2026 (OPERATIONS.md, *Recorded restore drill*): upgrade 15.9 s, undo after a schema change 8.6 s, `-ReplaceLive` 25 s, on 24 MB of demo data | Customer-size data; elevated service mode |
| Flyway behaviour this runbook relies on | `SchemaMigrateRollbackTest` (4 tests, MB-14b), `ManufacturingIntegrationTest.failingMigrationRollsBackItsPartialDdl`, `ReadinessTest.aDatabaseBehindTheBuildIsNotReadyAndOneAheadIsReadyWithAFlag` | — |
| `scripts/predeploy-check.mjs` | 11 `node:test` cases on throwaway git repositories (`npm run test:predeploy`) and dry runs against this repository's history | — |
| Docker path (every `docker compose` command below) | Nothing: no Docker host has run this stack yet (OPERATIONS.md, *Docker deployment candidate*) | **Everything.** Run the whole runbook on staging, including both rollbacks and a staged migration failure, before the first production use, and record it in `docs/VERIFICATION.md` |

Open owner decisions this page depends on, marked where they apply:

- **TBD: owner decision D9** (hosting provider, region, budget): where the host runs, the off-host backup store, the
  image registry, the alerting tool.
- **TBD: owner decision D10** (RPO, RTO, backup retention; recommended default Tier A of plan §16: RPO ≤ 15 min with
  WAL archiving, which does not exist yet, platform RTO ≤ 8 h, 30 daily and 12 monthly backups).
- **TBD: owner decision D25** (inventory of supported environments): which hosted stacks, customer demos and on-prem
  installations exist, so the rollout rings below have members.
- **TBD: owner decision D11** (support hours): when a deploy may happen and who is on call during it.

---

## 1. Facts the procedure is built on

| Fact | Where it comes from | What it means for a deploy |
|---|---|---|
| The API never migrates. A one-shot `migrate` service (the API image, main class `lk.dexlanka.erp.deploy.SchemaMigrate`) runs Flyway as the schema owner `dexlanka_owner`, then the `afterMigrate` callback re-grants the runtime role, then exits. | `compose.yaml`, `SchemaMigrate.java`, OPERATIONS.md *Database roles and the migrate step* | The API starts only after `migrate` exited 0 (`depends_on: condition: service_completed_successfully`). A failed migration leaves the API **stopped**. |
| Flyway runs with `outOfOrder=false`, validate on migrate, `cleanDisabled=true`, Flyway's default `ignoreMigrationPatterns` (`*:future`). | `SchemaMigrate.configure` | A migration older than the newest applied one is refused; an edited applied migration is refused (checksum); nothing can wipe the schema; an **older** build accepts a database that is **ahead** of it. Proved by `SchemaMigrateRollbackTest`. |
| Each migration is its own transaction on PostgreSQL. | Flyway default; `failingMigrationRollsBackItsPartialDdl`, `SchemaMigrateRollbackTest` | A failing migration rolls back completely and leaves **no** failed row in `flyway_schema_history`; migrations before it **in the same run stay applied**. A corrected re-run continues from the first unapplied one. |
| Flyway is **forward-only**. There are no undo migrations. | `services/erp-api/README.md` §7: "Never edit an applied migration; fix forward with a new version." | Going back to an older schema means **restoring a backup**; anything else is a **forward fix** (a new migration). |
| `GET /api/health/ready` reports `migrations: UP` only when the newest applied migration equals the newest this build ships and none failed. A database **ahead** of the build is `UP` with `"migrationsAhead": true`; **behind** is `DOWN`. | `Readiness.java`, docs/api/API.md *Production operations (MB-14a)* | After a deploy, `migrationsAhead` must be absent. After an app-only rollback it is expected to be `true`. |
| `GET /api/health/live` touches no database; `GET /api/health` is the V1 check (a query against PostgreSQL). Both anonymous. | API.md | Used by the smoke checks and the external monitor. |
| `GET /api/version` shows the commit and build time to workspace administrators and platform operators only (signed in). `GET /api/auth/config` shows the release number to anyone. | API.md | The commit check after a deploy is done signed in (the profile dialog footer). Build with `GIT_COMMIT` or it reads `unknown`. |
| One API process per stack. Sessions, rate-limit buckets and the report store are in memory (risk R13). | API.md *Production operations*, plan R13 | No canary or blue-green between two API processes today: every deploy restarts the one API, and every signed-in user signs in again. |
| `scripts/backup.sh` dumps the live database (custom format) as the container's superuser and encrypts it with age to `BACKUP_RECIPIENT`, writing `<file>.dump.age` and `<file>.sha256`. `scripts/restore-recovery.sh` restores into a **new** `dexlanka_recovery_<time>` database and never touches `dexlanka`. | the scripts | Backup before migrate; restore-based rollback is a restore into a new database plus a reviewed rename (section 7.3). There is no Docker equivalent of Windows' `-ReplaceLive`. |
| Point-in-time recovery does not exist yet (MB-31a). | plan §9, SUPPORT_MODEL.md §6 | A restore returns the database to the moment of the backup. Anything written after it is lost unless re-entered. |

## 2. Release classes

Every release is put in one class **before** it is scheduled. `scripts/predeploy-check.mjs` (section 3) proposes the
class from the SQL; the release engineer confirms it by reading every new migration.

| Class | What the release contains | Window | Rollback |
|---|---|---|---|
| **A: no migration** | Code, web and configuration only | Any agreed window; the API restarts (about the start period, up to 180 s) | **App-only**: the previous images (section 7.1) |
| **B: expand-only migrations** | New tables, nullable columns or columns with a default, new indexes, constraints and triggers the old build never violates, backfills of new columns | The API is stopped while `migrate` runs | **App-only** is possible: the older build runs on the newer schema (`migrationsAhead`). A predeploy-check `WARNING` on a tightening or data step means: rehearse that rollback on staging first |
| **C: contract or heavy migrations** | Dropped or renamed tables or columns, a changed column type, a `NOT NULL` column without a default, large backfills, long locks (V98- and V100-like, OPERATIONS.md *Updates and failure handling*) | Maintenance window announced in advance (SUPPORT_MODEL.md §6), tills closed, owner sign-off | **Restore from the pre-migration backup** or a **forward fix** (section 7). App-only is unsafe |

**Rule for migration authors (proposal, owner to confirm): expand, then contract.** A change that would be class C is
split where it can be: release N adds the new structure and writes both (class B); release N+1, after N was accepted in
production, removes the old structure (class C, but by then nothing reads it). The older build must always be able to
run on the schema of the release that follows it, except in an explicitly approved class C release. The history has
four contract migrations so far (V3, V6, V8, V46, found by the check below); new ones need the owner's sign-off.

## 3. Pre-deploy checks and gates

All must pass before production. Record each in the operations log (date, person, result, never a secret value).

| # | Gate | How | Blocks the deploy when |
|---|---|---|---|
| 1 | The candidate is a commit on `main` with green checks | GitHub `verify.yml` and the MB-14d workflows (OPERATIONS.md *Supply-chain security*; their first GitHub run is still pending) | any check red, or the commit is not on `main` |
| 2 | Release notes and the verification record | `docs/VERIFICATION.md` has an entry for the candidate; `docs/FEATURES.md` updated | missing |
| 3 | No-exception rule (plan §17) | no open critical security, tenant-isolation or financial-integrity defect | any open |
| 4 | Staging ran the **same commit** | ENVIRONMENTS.md *Promotion*: deploy to staging with this runbook (section 5 with `COMPOSE_FILE=compose.yaml:compose.staging.yaml COMPOSE_ENV_FILES=.env.staging`), acceptance checks, a restore drill when the release migrates | not done, or done on another commit |
| 5 | Migration and git check | `node scripts/predeploy-check.mjs --from <running commit> --to <candidate>` (below) | exit 2 (`FAIL`). Exit 1 (`WARNING`) needs the class C approvals |
| 6 | Class C only: migration rehearsal on production-size data | section 4.2 on the production host: last night's backup restored into an isolated database and the new `migrate` run against it, timed | not done, failed, or slower than the window |
| 7 | Secrets present | `scripts/init-secrets.sh --check` (add `--hosted` for the hosted stack; staging: `--dir ./secrets/staging --hosted`) | any missing, empty or writable file |
| 8 | Compose files valid | `docker compose config --quiet` (with the stack's `COMPOSE_FILE`) | an error |
| 9 | Room on disk | `scripts/check-disk.sh / /var/lib/docker <backup folder>`: the build, a new image set and one more backup must fit | exit 2, or under 2 × the database size free on the backup disk |
| 10 | Certificates | `scripts/check-cert-expiry.sh <DOMAIN> [<DEMO_DOMAIN>]` | exit 2 |
| 11 | People and window | the release engineer, a second person reachable, the on-call person named (OPERATIONS.md *Monitoring and alerting*); customers told per SUPPORT_MODEL.md §6 (proposal: 5 business days for a window) | nobody named. **TBD: owner decision D11** |
| 12 | A fresh backup (section 4) | `predeploy-check.mjs ... --backup-dir <folder> --max-backup-age-hours 2` | no backup, older than the limit, or a checksum mismatch |

**The pre-deploy check script.** `scripts/predeploy-check.mjs` reads git and, with `--backup-dir`, the backup folder.
It starts nothing, connects to no server or database and changes no file. Node 22.12 or later (the same as
`scripts/health.mjs`); run it on the host's checkout or on the release engineer's machine.

```sh
node scripts/predeploy-check.mjs --from "$(git rev-parse HEAD)" --to <candidate>                 # before checkout
node scripts/predeploy-check.mjs --from <running> --to HEAD --backup-dir /srv/dexlanka-backups   # after checkout
node scripts/predeploy-check.mjs --from <running> --to <older commit>                             # is an app-only rollback safe?
```

It prints one line per finding and exits 0 (all fine), 1 (warnings), 2 (failures) or 3 (invalid options):

- the build inputs (`services/erp-api`, `apps/erp-web`, `infrastructure`, the compose files, `package*.json`) have no
  uncommitted or untracked change when `--to` is `HEAD`, and the target is on `main` (`--branch` to change);
- no released migration was edited or deleted, and every new one is newer than the running build's newest
  (`outOfOrder=false`): both are `FAIL`, because the migrate step would refuse them;
- each new migration is classified from its SQL (comments and function bodies ignored): `contract` (an older build may
  fail: `WARNING` on a deploy, `FAIL` on an app-only rollback), `tightening` (constraints, triggers, `SET NOT NULL`),
  `data` (`UPDATE`, `DELETE`, `TRUNCATE`, `INSERT ... SELECT`), `locking` (an index or a validated constraint on an
  existing table, `LOCK TABLE`). It is a heuristic: it proposes the class, a person decides it;
- when `--to` is older than `--from`, it lists the migrations the database keeps ahead of the older build and says
  whether an app-only rollback is safe;
- with `--backup-dir`, the newest `dexlanka-<time>.dump.age` is younger than `--max-backup-age-hours` (default 2) and
  matches its `.sha256`. It cannot prove the backup decrypts: only a restore drill does.

## 4. Backup before migrate

**Every release that migrates (class B and C) takes a backup right before the migrate step.** Class A takes one too
when the last scheduled backup is older than the agreed RPO (it costs minutes and makes every path below available).

### 4.1 The backup

```sh
export BACKUP_RECIPIENT='age1...'        # the recovery public key; the private key is never on this host
./scripts/backup.sh /srv/dexlanka-backups
node scripts/predeploy-check.mjs --from <running> --to HEAD --backup-dir /srv/dexlanka-backups
```

- **Class B:** take it while the old version still serves. Writes made between the backup and the stop are not in it;
  that is acceptable because class B rolls back app-only.
- **Class C:** stop the API **first** (section 5, step 4), then back up. The backup is then exactly the pre-migration
  state: a restore-based rollback loses nothing written before the deploy.
- Copy the `.dump.age` and its `.sha256` off the host before the migrate step. Where to: **TBD: owner decision D9**
  (off-host store) and **D10** (retention). Until then, the release engineer copies them to the store named in the
  operations log.
- Hosted stack: `backup.sh` backs up the private database `dexlanka` only. The public demo is re-seeded at every start
  and is not backed up (ENVIRONMENTS.md).

### 4.2 Class C: rehearse the migration on a copy of production (on the production host)

A production backup never leaves the production host (ENVIRONMENTS.md, data rule 1), so the rehearsal on real data
sizes happens there, in an isolated database, with the **new** images built but not started:

```sh
GIT_COMMIT=$(git rev-parse HEAD) docker compose build                    # new images; nothing restarts
BACKUP_IDENTITY=/path/to/identity ./scripts/restore-recovery.sh /srv/dexlanka-backups/dexlanka-<time>.dump.age
#   -> prints dexlanka_recovery_<ts>; both consistency counts it prints must be 0
docker compose exec -e DEXLANKA_DATABASE=dexlanka_recovery_<ts> db bash /docker-entrypoint-initdb.d/10-dexlanka-roles.sh
time docker compose run --rm -e DATABASE_URL=jdbc:postgresql://db:5432/dexlanka_recovery_<ts> migrate
SU=$(docker compose exec -T db printenv POSTGRES_USER | tr -d '\r\n')
docker compose exec -T db dropdb -U "$SU" dexlanka_recovery_<ts>          # nothing of it is kept
```

The private key must be brought to the host for the restore and removed afterwards (key custody: OPERATIONS.md
*Key custody*). Record the migrate time; the window must be at least twice as long. `10-dexlanka-roles.sh` needs the
`-e DEXLANKA_DATABASE=...`: without it, it works on the live `dexlanka`.

## 5. Deploy steps (Docker)

The same steps on staging and production; only the compose files and env file differ. Run them in the deployment
checkout on the host (`$DEX_HOME`; the path is part of **TBD: owner decision D9**) as the unprivileged deploy user
(OPERATIONS.md *Restricted deployment credentials*).

```sh
cd "$DEX_HOME"
export COMPOSE_FILE=compose.yaml                         # hosted SaaS: compose.yaml:compose.hosted.yaml
#                                                          staging: compose.yaml:compose.staging.yaml and
#                                                          COMPOSE_ENV_FILES=.env.staging
PREV=$(git rev-parse --short=12 HEAD)                    # the running release; write it in the operations log
```

1. **Keep the running images for an app-only rollback.** The compose files build images with no registry
   (**TBD: owner decision D9** for a registry), so the running images are tagged by the commit before the new build
   replaces their names:

   ```sh
   for svc in migrate api web; do
     docker image tag "$(docker inspect --format '{{.Image}}' "$(docker compose ps -a -q "$svc")")" "dexlanka-rollback/$svc:$PREV"
   done
   docker image ls 'dexlanka-rollback/*'
   ```

2. **Check out and check the candidate.**

   ```sh
   git fetch origin
   git checkout --detach <candidate commit>
   node scripts/predeploy-check.mjs --from "$PREV" --to HEAD
   ```

3. **Build while the old version still serves.** `GIT_COMMIT=$(git rev-parse HEAD) docker compose build`. Nothing
   restarts. A build failure ends the deploy here with no effect on the service.

4. **Stop the API** so no old code runs against a changing schema and no migration waits on its locks (V98 gives up
   after a 30-second `lock_timeout`). Hosted: the public demo has its own database and keeps running until step 8.

   ```sh
   docker compose stop web api
   ```

   The gateway now answers 502 for the application. The monitor raises an `outage` after about 90 s: tell the on-call
   person beforehand that it is expected.

5. **Back up** (section 4.1; class C here, class B may have done it before step 4). Then check it:
   `node scripts/predeploy-check.mjs --from "$PREV" --to HEAD --backup-dir /srv/dexlanka-backups`.

6. **Migrate, then start the API and the web container.**

   ```sh
   docker compose up -d --no-build web             # runs migrate, then api (after migrate exits 0), then web
   docker compose ps -a
   docker compose logs migrate | tail -n 20
   ```

   `docker compose ps -a` must show `migrate` as `Exited (0)` and `api` as `healthy` (up to the 180 s start period),
   then `web` as `healthy`. The `migrate` log ends with
   `Migrated as dexlanka_owner: <n> migration(s) applied, schema version <V>; privileges of dexlanka_app re-applied`.
   **If `migrate` exited 1: stop here and go to section 8.**

7. **Smoke checks** (section 6). All must pass before the gateway's traffic counts as served by the new release.

8. **Hosted only: the public demo follows production** once production passed its smoke checks (ENVIRONMENTS.md
   *Promotion*): `docker compose stop demo-web demo-api`, then `docker compose up -d --no-build demo-web` (runs
   `demo-migrate`, then `demo-api`, then `demo-web`). The demo re-seeds itself; a demo failure never blocks production
   (the gateway does not depend on it).

9. **Record and watch.** Operations log: candidate commit, class, backup file name, migrate time, smoke results, start
   and end of the outage. Watch the error rate and latency for the first hour (OPERATIONS.md *Monitoring and
   alerting*). Keep the `dexlanka-rollback/*:<PREV>` images until the next release; remove older ones with
   `docker image rm`, and run `docker image prune` only after the release is accepted (never
   `docker system prune --volumes`).

**Windows server (on-prem).** One command does steps 1 to 7: `Update-ErpServer.ps1 -NewAppJar <jar>
-RollbackOnFailure` (OPERATIONS.md *Upgrade and rollback*): preflight, encrypted pre-upgrade backup, API stop, a local
rollback copy `dexlanka_pre_<id>` of the database, jar swap, migrate as the owner, grants, start, health. The setup
package of a new release runs it with `-VerifyWeb`. Then do the smoke checks of section 6 that apply (the URL is the
installation's own, for example `https://erp.example.lk:8080`).

## 6. Smoke checks

Run them from a host outside the server (the external view), and the database ones on the server. `$DOMAIN` is the
public hostname.

| # | Check | Command | Pass |
|---|---|---|---|
| 1 | Containers | `docker compose ps -a` | `migrate` `Exited (0)`; `api`, `web` `healthy`; `db` `healthy`; `gateway` `Up` |
| 2 | Migration log | `docker compose logs migrate \| tail -n 5` | the `Migrated as dexlanka_owner ... re-applied` line, the expected schema version |
| 3 | Schema history | `docker compose exec -T db psql -U "$SU" -d dexlanka -Atc "SELECT version, success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank DESC LIMIT 5"` (`SU` as in section 4.2) | newest version = the newest file in `services/erp-api/src/main/resources/db/migration`; every row `t` |
| 4 | Readiness through the gateway | `curl -fsS https://$DOMAIN/api/health/ready` | `{"status":"UP","checks":{"database":"UP","migrations":"UP","disk":"UP"}}` and **no** `migrationsAhead` (it would mean an older build runs) |
| 5 | Liveness and the V1 check | `curl -fsS https://$DOMAIN/api/health/live` and `node scripts/health.mjs --url https://$DOMAIN/api/health` | `{"status":"UP"}`; the script exits 0 |
| 6 | Release number | `curl -fsS https://$DOMAIN/api/auth/config` | `version` is the candidate's release number |
| 7 | Exact build | sign in as a workspace administrator (two-step sign-in), open the profile dialog: the footer shows `/api/version` | the commit is `git rev-parse --short=12 HEAD`, not `unknown` |
| 8 | Error log since the start | `docker compose logs --since 15m api \| grep -c '"log.level":"ERROR"'` | 0. `WARN` lines are read too: the `SECURITY:` warning about an empty `OPERATOR_ALLOWED_NETWORKS` is expected until it is set (ENVIRONMENTS.md *Operator console*) |
| 9 | Data integrity (as `restore-recovery.sh` checks a restore) | `docker compose exec -T db psql -U "$SU" -d dexlanka -v ON_ERROR_STOP=1 -c "SELECT COUNT(*) AS unbalanced_journals FROM (SELECT entry_id FROM journal_lines GROUP BY entry_id HAVING SUM(debit)<>SUM(credit)) e;"` | 0 (read-only; required after a class C or data migration) |
| 10 | The application | in a browser: sign in as an administrator, open Overview, one list (Inventory or Sales) and one report; hosted: the platform operator signs in to the console | pages load, no error reference shown |
| 11 | External monitor | the running `node scripts/health.mjs --url https://$DOMAIN/api/health/ready --watch` | it printed `recovery` after the expected `outage` |

A smoke check that fails is a failed deploy: section 7, unless the cause is found and fixed within the window without
changing the release (for example a wrong `.env` value).

A write test in production (post a sale, receive goods) needs a workspace kept for that purpose so no customer's books
change. Proposal: a DexLanka-owned smoke workspace in each hosted stack. **TBD: owner decision** (not in the plan's
decision list yet).

## 7. Rollback

### 7.0 Deciding

Start the clock when the problem is reported. Decide within **30 minutes** (proposal) and act; the whole recovery must
fit the RTO (**TBD: owner decision D10**; recommended Tier A: platform RTO ≤ 8 h within support hours).

1. **Is the new release the cause?** It started with the deploy, the smoke checks fail, or the error rate rose after it.
   If not, it is an ordinary incident (SUPPORT_MODEL.md, RUNBOOKS.md), not a rollback.
2. **Did the release apply migrations?** Smoke check 3, or
   `node scripts/predeploy-check.mjs --from <new commit> --to <previous commit>`.
3. Choose:

| Situation | Rollback | Data written since the deploy |
|---|---|---|
| No migration was applied (class A, or the migrate step failed before applying anything) | **7.1 app-only** | kept |
| Only expand migrations were applied and the check shows no `FAIL` | **7.1 app-only**; the database stays ahead (`migrationsAhead`) | kept |
| A contract migration was applied, or the older build fails on the new schema | **7.2 forward fix** or **7.3 restore**, using the rules below | forward fix: kept. Restore: lost unless re-entered |
| A migration damaged data (wrong backfill, wrong conversion) | **7.3 restore** when no posted business data was written since; otherwise a **7.2 forward fix** that corrects it under review | as above |

**Forward fix or restore (after a contract step):**

- **Forward fix** when the defect is understood, the fix is small, and it can pass the gates of section 3 (an
  expedited review, never a skipped one) within the time left in the RTO; **or** when customers have posted business
  documents (sales, receipts, journals, stock moves) since the deploy, because a restore would remove them.
- **Restore** when the new release cannot run at all and no forward fix fits the RTO, **and** the writes since the deploy
  are none or can be listed and re-entered (MB-31 rule: newer legitimate transactions are never silently overwritten).
  A restore needs the owner's approval, and the affected customers are told what is re-entered.
- When in doubt during a class C window, before the tills reopen: restore. The pre-migration backup was taken with the
  API stopped, so nothing is lost.

**Never, in any rollback:** edit an applied migration; delete or edit rows of `flyway_schema_history`, or run
`flyway repair`, on a production database to make an older build start; run hand-written "down" SQL outside a reviewed
forward migration; edit posted operational data (corrections are reversals, RUNBOOKS.md §7); restore over the live
database without keeping it (the renamed `dexlanka_failed_<ts>` below is that copy).

### 7.1 App-only rollback (Docker)

The database is not touched. The previous `migrate` runs against the newer schema, migrates nothing, validates
(future migrations are ignored, `SchemaMigrateRollbackTest`) and re-grants, so the previous API can start.

```sh
cd "$DEX_HOME"
node scripts/predeploy-check.mjs --from "$(git rev-parse HEAD)" --to "$PREV"   # must not FAIL
docker compose stop web api
for svc in migrate api web; do
  docker image tag "dexlanka-rollback/$svc:$PREV" "$(docker inspect --format '{{.Config.Image}}' "$(docker compose ps -a -q "$svc")")"
done
git checkout --detach "$PREV"                    # the compose files of that release
docker compose up -d --no-build --force-recreate --no-deps migrate
docker wait "$(docker compose ps -a -q migrate)" # prints the exit code: must be 0
docker compose up -d --no-build --force-recreate --no-deps api
docker compose up -d --no-build --force-recreate --no-deps web
docker compose ps -a
```

Then the smoke checks of section 6, with two expected differences: readiness shows `"migrationsAhead": true`, and the
schema history is newer than the build. The next release that contains the same migrations applies nothing new.

Without the tagged images (a host rebuilt, the tags removed): check out `$PREV` and
`GIT_COMMIT=$(git rev-parse HEAD) docker compose build`; the base images are pinned by digest, so the rebuild uses the
same bases, but it takes the build time out of the RTO.

**Windows:** `Undo-ErpServerUpdate.ps1 -UpgradeId <id>` puts the previous jar back **and** the rollback copy
`dexlanka_pre_<id>` of the database (the upgraded one is kept as `dexlanka_failed_<id>`). That is a restore to the moment
before the upgrade, not an app-only rollback: anything written after the upgrade is in `dexlanka_failed_<id>` and must
be re-entered. An app-only rollback on Windows after an expand-only release would be `Update-ErpServer.ps1` with the
previous release's jar (it does not compare versions, and its migrate step uses the same Flyway defaults, so it applies
nothing): **not drilled**, rehearse it on a copy before relying on it.

### 7.2 Forward fix

A new commit through the normal rules: a new migration version (never an edited one), review, tests, staging, this
runbook. The fix release is class B or C on its own merits. While it is prepared:

- if the new API runs but one function is broken, leave it running and tell the affected customers what to avoid;
- if the API cannot run, the service stays down: the forward fix is only the right choice when it fits the RTO.

### 7.3 Restore from the pre-migration backup (Docker)

Not drilled on Docker yet: drill it on staging first (status table above). The Windows equivalent,
`Restore-ErpDatabase.ps1 -ReplaceLive`, was drilled.

```sh
cd "$DEX_HOME"
docker compose stop web api                                    # hosted: the demo stays as it is
SU=$(docker compose exec -T db printenv POSTGRES_USER | tr -d '\r\n')
./scripts/backup.sh /srv/dexlanka-backups                      # the failed state, for the investigation
BACKUP_IDENTITY=/path/to/identity ./scripts/restore-recovery.sh /srv/dexlanka-backups/<pre-migration backup>.dump.age
#   -> dexlanka_recovery_<ts>; both counts must be 0
docker compose exec -T db psql -U "$SU" -d postgres -v ON_ERROR_STOP=1 \
  -c "SELECT pid FROM pg_stat_activity WHERE datname='dexlanka'"           # must list nothing
docker compose exec -T db psql -U "$SU" -d postgres -v ON_ERROR_STOP=1 \
  -c 'ALTER DATABASE dexlanka RENAME TO dexlanka_failed_<ts>' \
  -c 'ALTER DATABASE dexlanka_recovery_<ts> RENAME TO dexlanka'
docker compose exec db bash /docker-entrypoint-initdb.d/10-dexlanka-roles.sh   # hands the restored database to dexlanka_owner
```

Then switch the images and the checkout back to `$PREV` and start them exactly as in section 7.1 (from the
`for svc` loop on). The previous `migrate` now finds the database at its own version, validates and re-grants. Run all
smoke checks; readiness must **not** show `migrationsAhead`.

Afterwards: list what was written between the backup and the stop (nothing for a class C deploy done by this runbook),
re-enter it under approval with new document numbers (plan §9, step 6), keep `dexlanka_failed_<ts>` until the incident
is closed, then drop it with the owner's approval (`dropdb`). Restoring on new hardware also needs the old
`mfa_encryption_key` (it is not in the backup).

## 8. Migration-failure procedure (plan scenario 11)

**Symptom.** In step 6, `docker compose up` reports that `migrate` did not complete successfully; `docker compose ps -a`
shows `migrate` `Exited (1)`; `api` and `web` are not running (they were stopped in step 4 and do not start). The
service is down: declare **S1** (SUPPORT_MODEL.md §2) and tell the on-call person and the customers.

**1. Read the failure** (do not re-run anything yet):

```sh
SU=$(docker compose exec -T db printenv POSTGRES_USER | tr -d '\r\n')
docker compose logs migrate | tail -n 50          # "Migration failed: <reason>" and Flyway's lines before it
docker compose exec -T db psql -U "$SU" -d dexlanka -Atc \
  "SELECT version, description, success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank DESC LIMIT 10"
```

From the history, note **which of this release's migrations were applied** before the failure (each migration commits
on its own; the failing one rolled back and has no row).

**2. Classify and act.**

| Cause (from the log) | State of the database | Action |
|---|---|---|
| **Cannot connect**: wrong password file, `db` not healthy, network (the step retries for about 35 s) | unchanged | Fix the cause (secret file, `docker compose ps db`, `docker compose logs db`), then `docker compose up -d --no-build web`. Nothing else changes |
| **Validation refused before anything ran**: a checksum mismatch (an edited migration), "Detected resolved migration not applied to database" (out of order) | unchanged | The release is wrong, not the database. **App-only rollback** (7.1) to `$PREV`; fix forward in the repository. (`predeploy-check.mjs` exists to catch this before the window) |
| **Lock timeout or statement timeout** (`canceling statement due to lock timeout`): something still held a lock | migrations before the failing one applied; the failing one rolled back | Find the holder: `SELECT pid, usename, state, xact_start, query FROM pg_stat_activity WHERE datname='dexlanka'`. If it is a forgotten session or job, end it (`SELECT pg_terminate_backend(<pid>)`), then re-run `docker compose up -d --no-build web`: Flyway continues with the failing migration |
| **Resource**: disk full, out of memory, the container killed | as above | Free space (OPERATIONS.md *Disk*; never inside the PostgreSQL volume) or raise `MIGRATE_MEMORY_LIMIT` with a reason, then re-run |
| **The afterMigrate callback refused the runtime role** (`MB-1b: the runtime role ...`) | **all** versioned migrations applied; grants not re-applied | Fix the role as the message says (OPERATIONS.md *Database roles and the migrate step*), then re-run; the callback runs again |
| **The migration's SQL fails on this database's data** (a constraint violation, a duplicate, a missing reference) that staging did not have | migrations before it applied; it rolled back | Not fixable in the window by editing data or the migration. **Roll back** by the table below, then fix forward: a reviewed release that makes the migration succeed on this data. If the failing migration was applied in any other environment (staging), it must not be edited: add a new migration instead. Reproduce the data shape in a test before the next attempt |

**Rolling back after a failed migration:**

| What this release applied before the failure | Rollback |
|---|---|
| nothing | **7.1 app-only**: the database is exactly as before |
| expand-only migrations (`predeploy-check.mjs --from <candidate> --to "$PREV"` shows no `FAIL` for them) | **7.1 app-only**: the database stays ahead; the next attempt continues from the failing migration |
| a contract migration | **7.3 restore** from the backup of step 5 (taken with the API stopped: nothing lost), or a forward fix when it fits the RTO |

A migration that runs outside a transaction (none in this repository today: there is no `CREATE INDEX CONCURRENTLY`)
can fail halfway and leave a failed row (readiness: `migrations` `DOWN`). Such a migration must ship with its own
recovery note, reviewed with the migration; without one, the answer is 7.3.

**3. Verify and close.** Run the smoke checks of section 6 on whatever is now running. Record in the operations log and
`docs/VERIFICATION.md`: time of failure, cause, what was applied, the rollback taken, the outage length against the RTO.
Write the S1 summary (SUPPORT_MODEL.md §3, step 5) and add a test or a check that would have caught it.

**On Windows**, `Update-ErpServer.ps1 -RollbackOnFailure` does the rollback by itself after a failed *migrate* or
*health* step (the rollback copy `dexlanka_pre_<id>` becomes `dexlanka` again); without the switch it prints the
`Undo-ErpServerUpdate.ps1` command. A re-run with the same `-UpgradeId` resumes after the last completed step.

**Automated coverage of scenario 11 today:** a failing migration rolls back its own DDL
(`ManufacturingIntegrationTest.failingMigrationRollsBackItsPartialDdl`); earlier migrations of the run stay, no failed
row is left, a corrected re-run resumes; an older build validates against a newer database; an edited or out-of-order
migration is refused before anything runs (`SchemaMigrateRollbackTest`); readiness is `DOWN` on a database behind the
build and `UP` with `migrationsAhead` on one ahead (`ReadinessTest`). **Not automated:** the compose behaviour (API not
started after a failed `migrate`) and the Docker rollback commands; they are proved only by the staging drill.

## 9. Progressive rollout

What exists today, and what each further step needs. A rollout is never faster than the staging gate.

| Option | Available | How | Needs |
|---|---|---|---|
| **Environment order** | Yes | staging → production → public demo, the same commit (ENVIRONMENTS.md *Promotion*) | — |
| **Rings of installations** | Procedure yes; members unknown | ring 0 staging; ring 1 DexLanka's own or a friendly pilot workspace's stack; ring 2 the other hosted stacks; ring 3 on-prem installations through the installer, each in its customer's window. Each ring waits for the previous one to run one business day (proposal) without a rollback | **TBD: owner decision D25** (the list of stacks and installations), D2 (one shared SaaS stack or several) |
| **Per-workspace exposure of a feature** | Yes, for module-gated features | a new module is enabled for one workspace first through its client modules (V113, `entitlements/modules.json`), then for the rest | the feature must be a module; code and migrations still reach every workspace of the stack at once |
| **Canary or blue-green API processes** | No | two API versions behind the gateway, traffic moved gradually or at once | shared sessions, rate-limit buckets and report store (risk R13, MB-2c), a second API instance, gateway routing; every release must then be class A or B (the expand/contract rule), because both versions share one database. Readiness' `migrationsAhead` already supports the older instance during an expand step |
| **Zero-downtime secret rotation** | No | OPERATIONS.md *Secret rotation*, rotation drill step 3 | the same two-instance topology |

Until the two-instance topology exists, every deploy has an outage: the API's start (up to 180 s) plus the backup and
the migrations. Plan windows accordingly (SUPPORT_MODEL.md §6).

## 10. Before the first production deploy

- Drill this whole runbook on staging: a class B deploy, an app-only rollback, a staged migration failure (a migration
  that fails on purpose, on a disposable staging branch), a restore-based rollback; time each against the RTO; record it
  in `docs/VERIFICATION.md`. This is the plan's MB-14 acceptance "a failed release rolls back within the RTO".
- Fill in the owner tables: ENVIRONMENTS.md *Owner to fill in*, OPERATIONS.md on-call table, the responsibility matrix.
- Decide D9, D10, D11 and D25, and update the **TBD** marks on this page.
