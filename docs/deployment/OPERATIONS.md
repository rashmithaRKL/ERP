# Deployment and recovery

## Local development and demonstration

Run `npm ci` then `npm start` with Java 21. Data is persisted in `.local/postgres` by the explicit `demo` profile. Demo PostgreSQL is an embedded test distribution with local trust authentication; HTTP cookies are non-secure only in this loopback profile. The normal profile requires configured PostgreSQL credentials and secure cookies. Never bind the demo API/database to an untrusted network. The demo API connects as the embedded cluster's superuser and runs Flyway itself (a throwaway loopback database, not a deployment path); the integration tests use the deployment role split instead (see *Database roles and the migrate step (MB-1b)*).

The first Maven download is verified against the committed official SHA-512 checksum. npm uses the committed lockfile. Java dependency versions follow the pinned Spring Boot BOM. Re-review security updates before any production release; reproducibility alone is not a security certification.

On macOS/Linux the launcher stops its owned child processes on interruption. Windows development requires Java 21 and Maven on PATH. A signed, commercial Windows installer is not included.

## Docker deployment candidate

Prerequisites: Docker Engine/Compose, reachable DNS name and ports 80/443, protected persistent disk and a secret manager. This configuration has **not been executed here** because Docker is unavailable. Validate it on a staging host first: `compose.staging.yaml` runs this same stack as staging with its own secrets and hostname (`STAGING_DOMAIN` in `.env.staging`; a staging command without `--env-file .env.staging` stops instead of using production's `DOMAIN`; see [ENVIRONMENTS.md](ENVIRONMENTS.md) for the five environments and their data rules).

1. Use `.env.example` as a template for an ignored `.env`, or inject the same variables from your deployment secret manager.
2. Create the secret files (MB-1b, MB-14a): `scripts/init-secrets.sh` creates `./secrets` (mode 700; `DATABASE_SECRETS_DIR` names another folder) with three different random database passwords (`database_superuser_password`, `database_migration_password`, `database_runtime_password`, see *Database roles and the migrate step* below), the initial administrator's `bootstrap_password`, the two-step sign-in key `mfa_encryption_key` (V17; the API refuses to start without it) and an empty `openrouter_api_key`, each mode 444, and prints no value (see *Secrets outside the repository*). It never overwrites a file, so it is safe to re-run. Set `BOOTSTRAP_EMAIL` to the organization administrator and `DOMAIN` to the chosen DNS hostname; read the bootstrap password from its file for the first sign-in. Store a copy of `mfa_encryption_key` in the same custody as the backup keys. No shared/default password or key is provided.
3. Run `docker compose config --quiet`, then `docker compose up --build -d`. On the first start the database container creates the two ERP roles and the database, the one-shot `migrate` container applies the migrations and exits, and only then does the API start (`docker compose ps -a` shows `migrate` as `Exited (0)`; `docker compose logs migrate` ends with `Migrated as dexlanka_owner: … privileges of dexlanka_app re-applied`). To show the commit in `GET /api/version`, build with `GIT_COMMIT=$(git rev-parse HEAD) docker compose build` (otherwise it reads `unknown`).
4. Caddy terminates HTTPS; web/API/database have no published host ports. The gateway reaches only the web container, the web container only the API, and only the API and `migrate` reach PostgreSQL, each over an internal network (MB-14a, *Network layout and firewall*). Caddy certificates need valid DNS and network reachability. For a private LAN use a properly installed customer certificate/trust chain; do not instruct operators to bypass browser certificate warnings.
5. Check `docker compose ps` and logs, then load the HTTPS hostname. Sign in through the normal email/password form; production has no demo role entry.
6. Configure organization, users, items, partners, work centers and BOMs. A second authorized person is required for document approval. Items, customers/suppliers and opening stock can be loaded with **Administration → Imports** (see *Imports* below); otherwise starting inventory enters through approved purchases and incoming QC.
7. Run the workflow acceptance cases, reconciliation and recovery drill before loading real operations.
8. Sign in as the bootstrap administrator and change its password from the profile menu (**Change password**); move the bootstrap credentials into your approved custody process. At that first sign-in the administrator must also set up two-step sign-in (an authenticator app, V17) and store the ten recovery codes safely. Email-based recovery still requires completion before privileged commercial deployment.

## Database roles and the migrate step (MB-1b)

Every deployment path separates the **migration role** (owns the database, the schema and every table; runs Flyway; never
used by the API) from the **runtime role** the API connects as: `NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION
NOBYPASSRLS`, owner of nothing, member of no role, `CONNECT` on the database, `USAGE` on the schema, `SELECT, INSERT,
UPDATE, DELETE` on tables, `SELECT` only on views (`machine_downtime`, `lot_genealogy_links`, `tax_rate_periods`: the
API never writes through them), `USAGE, SELECT` on sequences (no `setval`), `EXECUTE` on functions and read-only access to
`flyway_schema_history`. It has no `CREATE` or `TEMPORARY` on the database, no `CREATE` on the schema and no `TRUNCATE`,
`REFERENCES` or `TRIGGER` on any table, so the TRUNCATE guards (V85, V98, V100, V102) are a second line behind a missing
privilege, and DDL (`CREATE`, `ALTER`, `DROP`) fails with "must be owner" or "permission denied".

**The API refuses a privileged connection.** Outside the loopback demo and the tests, `RuntimeRoleCheck` stops the API at
start, before any startup task touches data, when its database user is a superuser, has `BYPASSRLS`, owns a relation in
the schema (itself or through a role it belongs to), or is or belongs to the owner of the schema or the database. The
message names the problem and says to connect as `dexlanka_app`. The shipped defaults match: `DATABASE_USER` defaults to
`dexlanka_app` and Spring's Flyway is off unless a profile turns it on (only the `demo` profile does).

| Path | Superuser | Migration role (runs Flyway) | Runtime role (the API) | How migrations run |
|---|---|---|---|---|
| Docker (`compose.yaml`) | `postgres` (`DATABASE_SUPERUSER`), first start only | `dexlanka_owner` | `dexlanka_app`, `SPRING_FLYWAY_ENABLED=false` | one-shot `migrate` service before `api` |
| Hosted demo (`compose.hosted.yaml`) | `postgres` (`DEMO_DATABASE_SUPERUSER`) in `demo-db` | `dexlanka_demo_owner` | `dexlanka_demo_app` | `demo-migrate` before `demo-api`; the private service as Docker |
| Windows server (V35/V44) | `postgres` (`keys\db\postgres.password`) | `dexlanka_owner` | `dexlanka_app`, Flyway disabled in the service | `Update-ErpServer.ps1` steps *migrate* (server tool, as the owner) and *grants* (`sql\grants.sql`, as the superuser); unchanged by MB-1b |
| Local demo (`npm start`, `npm run api`) | the embedded superuser | none | none: the superuser | Spring's Flyway at start (loopback only) |
| Integration tests | the embedded superuser | `dexlanka_owner` | `dexlanka_app` (every test) | `TestDatabase` runs the same migrate step before the context starts |

**The database container (first start).** `infrastructure/docker/postgres/initdb/10-dexlanka-roles.sh` runs once, as the
image's superuser, when the postgres image creates a new volume. It creates both login roles with the passwords from the
Docker secret files (`DEXLANKA_MIGRATION_PASSWORD_FILE`, `DEXLANKA_RUNTIME_PASSWORD_FILE`; the plain variables still
work for a manual run), creates the database owned by the migration role, hands it the `public` schema, revokes `PUBLIC`
access to both, and revokes `PUBLIC`'s `CONNECT` and `TEMPORARY` on the cluster's `postgres` and `template1` databases.
Passwords reach `psql` through its environment, not its command line, and the role statements run with statement logging
off and `log_min_error_statement = panic`, so a failing statement is not logged with its password either. The superuser
is not used again by the stack (the Docker backup scripts use it inside the container, over the local socket).

**Secrets.** The three passwords of each database are compose `secrets:` (files, see step 2 of *Docker deployment
candidate*), mounted read-only under `/run/secrets/` in the containers that need them and nowhere else: the database
container gets all three (`POSTGRES_PASSWORD_FILE` and the two `DEXLANKA_*_PASSWORD_FILE`), `migrate` only the migration
password (`DATABASE_MIGRATION_PASSWORD_FILE`), and the API only the runtime password, as the file
`/run/secrets/DATABASE_PASSWORD` that Spring reads as a config tree (`SPRING_CONFIG_IMPORT=configtree:/run/secrets/`).
None of them is an environment value of a container any more, so `docker inspect` and the processes' environments do
not show them. Since MB-14a the API's other secrets (bootstrap password, MFA keys, OpenRouter key, platform operator
password) are secret files too; see *Secrets outside the repository*.

**The migrate step.** The `migrate` service (`demo-migrate` for the demo) is the API image started with another main class,
`lk.dexlanka.erp.deploy.SchemaMigrate`: no Spring context and no web server. It connects as the migration role, applies the
pending migrations (`outOfOrder=false`, validate on migrate, clean disabled), then runs the Flyway callback
`db/callback/afterMigrate__runtime_role_grants.sql`, which revokes everything the runtime role holds in the schema and grants
exactly the privileges above again, sets the migration role's default privileges (so tables of later migrations are granted
automatically), and fails the step when the runtime role is unsafe (superuser or another elevated attribute, the migration
role itself, a member of any role at all, or the owner of anything). Flyway runs the callback after the versioned
migrations have committed, in its own transaction: if it fails, the new migrations stay applied, the step exits with 1
and the next run grants again. The callback runs on every `migrate`, also when nothing was pending, and is not a
versioned migration. The API waits for `migrate` to exit successfully
(`depends_on: condition: service_completed_successfully`); a failed migration leaves the API stopped and
`docker compose logs migrate` shows the reason.

**Upgrades.** Take a backup first (`scripts/backup.sh`), then stop the API so no old code runs against a new schema while
`migrate` works: `docker compose stop api` (hosted: also `demo-api`), then `docker compose up --build -d`. Compose re-runs
`migrate`, which applies the new migrations and re-grants, and then starts the new API.

**Adopting a volume created before MB-1b** (its tables belong to the superuser `dexlanka`, and the API used that superuser):
1. Take a backup (`scripts/backup.sh`).
2. In `.env`: set `DATABASE_SUPERUSER=dexlanka` and remove `DATABASE_PASSWORD`. Create the secret files of step 2 of
   *Docker deployment candidate*: `database_superuser_password` holds the old `DATABASE_PASSWORD` value for now (it is still
   that role's password), `database_migration_password` and `database_runtime_password` new random values. Hosted demo:
   the same with `DEMO_DATABASE_SUPERUSER=dexlanka_demo` and the `demo_database_*_password` files (the superuser file holds
   the old `DEMO_DATABASE_PASSWORD`). `scripts/init-secrets.sh --adopt-env-file .env` (add `--hosted`) does all of this
   before you edit `.env`: it copies `DATABASE_PASSWORD` (`DEMO_DATABASE_PASSWORD`) into the superuser file and the MB-14a
   values (bootstrap, MFA keys, OpenRouter, platform operator) into theirs, and generates the rest.
3. `docker compose stop api`, then `docker compose up -d db` (recreates the database container with the new variables; the
   volume is kept) and `docker compose exec db bash /docker-entrypoint-initdb.d/10-dexlanka-roles.sh`: it creates the roles,
   gives the database, the schema and every table, view, sequence and function in `public` to `dexlanka_owner`, and is safe to
   repeat. Then **rotate the old superuser's password**, which the API held in its environment until now:
   `docker compose exec db psql -U dexlanka -c '\password dexlanka'` (it asks for a new random value and sends only its SCRAM
   verifier) and write the same value into `secrets/database_superuser_password`. Hosted demo:
   `docker compose -f compose.yaml -f compose.hosted.yaml stop demo-api`, `… up -d demo-db`,
   `… exec demo-db bash /docker-entrypoint-initdb.d/10-dexlanka-roles.sh` and
   `… exec demo-db psql -U dexlanka_demo -c '\password dexlanka_demo'` (then `secrets/demo_database_superuser_password`).
4. `docker compose up --build -d` (with `-f compose.yaml -f compose.hosted.yaml` for the hosted stack). Check that `migrate`
   exited with 0 and `/api/health` is UP, then sign in and read a report. No service uses the old superuser any more; with
   its new password it is the break-glass superuser (keep the secret file in the same custody as the backup keys).

**Rotating the two passwords** follows *Secret rotation* below (Database passwords). In Docker, use `docker compose exec db
psql -U <superuser> -c '\password dexlanka_app'` (or `dexlanka_owner`): `psql` asks for the new value and sends only its
SCRAM verifier, so the password reaches no log or command line. Then write the same value into its secret file
(`secrets/database_runtime_password` or `secrets/database_migration_password`; the init script, when re-run, sets both
passwords from them), and recreate what uses it: `docker compose up -d --force-recreate api` for the runtime role (a
file secret is read when the container starts); the migration role is read by the next `migrate` run.

**Network access to PostgreSQL (`pg_hba.conf`, MB-14a).** The database publishes no host port and sits on the internal
`data` network with only `migrate` and the API (`demo-data` with `demo-migrate` and `demo-api`), so no other container
can open a connection to it. The server also uses the committed client-authentication rules instead of the image's
default `host all all all scram-sha-256`: `compose.yaml` mounts `infrastructure/docker/postgres/pg_hba.conf` read-only at
`/etc/postgresql/pg_hba.conf` and starts the server with `-c hba_file=/etc/postgresql/pg_hba.conf` (`demo-db`:
`pg_hba.demo.conf` with the demo names):

```text
# TYPE  DATABASE  USER                         ADDRESS  METHOD
local   all       all                                   trust          # the container's own socket: init script, backups, restores
host    all       postgres,dexlanka            all      reject         # no superuser login over TCP
host    dexlanka  dexlanka_owner,dexlanka_app  all      scram-sha-256  # the two ERP roles, their database only
host    "/^dexlanka_recovery_[0-9]+$"  dexlanka_owner,dexlanka_app  all  scram-sha-256  # restore rehearsal databases
host    all       all                          all      reject
host    replication all                        all      reject
```

The socket line keeps today's access inside the container (`docker compose exec db …` as the superuser, the first-start
script, `scripts/backup.sh` and `scripts/restore-recovery.sh`). The healthcheck still works with the reject rule:
`pg_isready` reports a server that refuses the login as ready. The recovery-database pattern lets the restore rehearsal's
`migrate` run reach `dexlanka_recovery_<timestamp>` (a regular expression, PostgreSQL 16 or later). A volume created
before MB-14a needs nothing: the rules file is read at every start. A changed file takes effect on
`docker compose restart db` (or `SELECT pg_reload_conf()`). **Not yet run in Docker**: prove it on staging with
`docker compose exec db psql -U postgres -h 127.0.0.1` (must be refused), the API healthy, and `migrate` exiting 0.

**Not yet covered:** a separate read-only backup role (the Docker backup scripts use the superuser inside the container) and
the reporting and platform roles of plan section 5 (later MB-1 subphases).

## Hosted public demo and private client workspaces (V96)

Use two DNS names on the same Docker host. For example, point `demo.example.com` and `app.example.com` to the
host and set them as `DEMO_DOMAIN` and `DOMAIN`. Caddy serves the sample workspace and private ERP on separate
HTTPS origins. Each has its own API and PostgreSQL volume. The demo API has its own internal network and accepts
read-only requests from sample personas. It starts with fresh sample records, refuses password sign-in and privileged
demo personas, and refuses to start against a database containing private tenants or platform operator accounts.

1. Copy the variable names in `.env.example` into an ignored `.env` or use the host's secret store. Follow the
   Docker setup above for the private service, running `scripts/init-secrets.sh --hosted`: it also creates the demo
   database's own three password files (`demo_database_superuser_password`, `demo_database_migration_password`,
   `demo_database_runtime_password`; MB-1b), the demo's own `demo_mfa_encryption_key` and `platform_operator_password`.
   Set `PLATFORM_OPERATOR_EMAIL` to a dedicated platform operator account with a different email from the private
   bootstrap administrator (its password is the file, different from the bootstrap password by construction).
2. On the chosen host run the following commands from the repository root. Both DNS names must reach the gateway
   over ports 80 and 443 for automatic HTTPS.

   ```sh
   docker compose -f compose.yaml -f compose.hosted.yaml config --quiet
   docker compose -f compose.yaml -f compose.hosted.yaml up --build -d
   ```

   The gateway does not wait for the demo (no `depends_on` on `demo-web` or `demo-api`): if the demo fails to start,
   the private origin still comes up and only the demo hostname answers 502 until `demo-web` runs.

3. Check `/api/health` on both HTTPS origins. On the demo, confirm the public sample workspace opens and the profile
   offers sample roles. On the private origin, confirm the sign-in screen appears and a workspace session cannot open
   the platform console. Test backups and TLS on the host before admitting client data.
4. Sign in at the private origin with the platform account and set up two-step sign-in. Open **Workspaces → Provision
   workspace**. Set the company name, site, currency, tax regime, plan and initial administrator. Select an industry
   starter package if it fits the client. The package applies its starter data as part of workspace creation.
5. Open that workspace in the operator console and save its logo and accent under **Workspace appearance**. A client
   administrator can also manage appearance under **Administration → Organization**. Branding appears after sign-in.
6. Give the client's administrator the activation link shown after provisioning through a separate, private channel
   (see *First-administrator activation links* below). The administrator opens it, sets their own password, signs in
   and enrolls two-step sign-in, then adds employees under **Administration → Users**. Use separate workspaces for
   separate clients; staff of the same client share that workspace's brand and business records.

Industry packages contain predefined records such as items, routings and quality plans. Configure warehouse and
register settings, approval policies, and optional modules to suit the client. Client workspaces follow the private
service's configured licensing and subscription rules. Arrange production licences before the evaluation expires.

## Health checks and alerts (V60)

**MB-14a endpoints.** `GET /api/health/live` answers 200 while the API process can serve requests, without touching the
database: a failure means the process is hung and should be restarted. `GET /api/health/ready` answers 200 only when the
API can serve real work (the database answers); a failure means "send no traffic", not "restart". It is answered from
the last probe (a probe thread checks the database, migrations and disk; the result is reused for 3 s,
`APP_READINESS_CACHE`), so a burst of probes never queues on a slow database: a request waits at most 100 ms for a new
probe and otherwise gets the last known answer, or 503 with every check `CHECKING` right after start. A probe that hangs
(a network partition) counts as `DOWN` after `APP_READINESS_TIMEOUT` and is abandoned and replaced after three
timeouts, so readiness recovers by itself once the database is reachable again. The API container's
healthcheck in `compose.yaml` is the readiness endpoint, so `docker compose ps` shows `healthy` only when the API is ready
and the web container starts only after it (`depends_on: condition: service_healthy`). Docker Compose does not restart
an unhealthy container by itself; the external monitor below watches liveness and readiness through the public origin,
and a hung API (liveness failing) is restarted by the operator or a supervisor (`docker compose restart api`).
`GET /api/version` reports the deployed build (the commit and build time to workspace administrators and platform
operators only). The paths are those of the MB-14a backend; `/api/health` stays as before.

`GET /api/health` is an anonymous readiness check. It returns HTTP 200 with
`{"status":"UP"}` after the API runs a query against PostgreSQL. Run the monitor
from a host on the network used by operators to check the same ingress, TLS and
database connection. Use the deployed HTTPS URL or the configured loopback URL for
a local check. The monitor needs Node.js 22.12 or later and has no npm dependencies.

```sh
node scripts/health.mjs --url https://erp.example.test/api/health
node scripts/health.mjs --url https://erp.example.test/api/health --watch
```

The one-shot command emits one JSON record and exits with code 0 for healthy, 1 for
unhealthy, or 2 for invalid options. Use this mode in a scheduler or existing
monitoring service. The polling command stays in the foreground. It emits `ready`
on its first healthy check, `outage` after three consecutive failures, and
`recovery` on the first healthy check after an outage. It emits each transition
once. Use `--interval-ms` to change the default 30-second wait between completed
checks, `--timeout-ms` to change the 5-second request deadline, and `--failures`
to change the outage threshold.

Each record includes a UTC timestamp, event, status and elapsed time. Down records
include a reason and, for non-200 replies, the HTTP status. Reported reasons cover
timeouts, unreachable targets, non-200 responses, invalid health replies and an
explicit status other than `UP`. The monitor sends no credentials, refuses redirects
and reports no response bodies or URLs.

For a long-running deployment, configure the service supervisor to restart the
monitor and the log collector to route `outage` events to the on-call channel and
`recovery` events to the corresponding incident. Label records with the site name in
the collector. Exercise both events with a staging endpoint going down and coming
back up before enabling paging. If the ingress check fails, try the server's
loopback health URL to distinguish ingress trouble from API or database trouble.
Use the API and PostgreSQL service logs to narrow down a local failure.

## Network layout and firewall (MB-14a)

Only the gateway is reachable from outside. Every other container sits on internal Docker networks, which have no route
to the outside and publish no port:

| Network (`compose.yaml`) | Internal | Members | Carries |
|---|---|---|---|
| `edge` | no | gateway | published ports 80 and 443; outbound for certificate issuance |
| `frontend` | yes | gateway, web | HTTPS-terminated requests to nginx |
| `backend` | yes | web, api | `/api/` requests from nginx |
| `data` | yes | api, migrate, db | PostgreSQL |
| `egress` | no | api | outbound calls only (OpenRouter today, mail with MB-20a); remove the api from it when none is used |

The hosted overlay adds `demo-ingress` (gateway, demo-web), `demo-private` (demo-web, demo-api) and `demo-data`
(demo-api, demo-migrate, demo-db), all internal, so the demo has no route out and no path to a private container.
Before MB-14a every service of `compose.yaml` shared Compose's `default` network, so the gateway could open a connection
to the private `db`; that is no longer possible. Existing deployments get the new networks on the next
`docker compose up -d` (containers are recreated; volumes are kept).

**Host firewall.** Default deny inbound; allow:

| Direction | Port | From / to | Why |
|---|---|---|---|
| in | 443/tcp | anyone (production, demo); the operators' addresses or VPN (staging) | HTTPS |
| in | 80/tcp | anyone | certificate issuance (HTTP-01) and the redirect to HTTPS; Caddy answers nothing else there |
| in | 22/tcp | the operators' addresses or VPN only, keys only, no root login | administration |
| out | 443/tcp | anywhere (or the named services) | certificate authority, image registries, OpenRouter |
| out | 53, 123 | the resolvers and time servers | DNS, NTP |
| out | 587/tcp | the mail provider | only once MB-20a sends mail |

Nothing else, in particular never 5432 or 8080. A staging host restricted to the operators' addresses keeps port 80
open to everyone for HTTP-01, or uses a DNS-01 challenge (a provider-specific Caddy module, after D9). With a cloud
firewall (security group), apply the same table there as well as on the host.

**Docker and ufw.** Docker publishes ports through its own iptables rules, which bypass ufw's `INPUT` rules: a port
published by a container is open whatever ufw says. That is why only the gateway publishes anything. To restrict even
80/443 by source (staging), filter in the `DOCKER-USER` chain, for example
`iptables -I DOCKER-USER -i <public interface> -p tcp -m multiport --dports 80,443 ! -s <allowed range> -j DROP` (or the
nftables equivalent), persisted by the host's firewall service. On a plain ufw host:

```sh
ufw default deny incoming
ufw default allow outgoing        # or deny, and allow the outbound rows above
ufw allow from <operator range> to any port 22 proto tcp
ufw allow 80/tcp
ufw allow 443/tcp
ufw enable
```

**PostgreSQL.** No host port, the internal `data` network, and the committed `pg_hba.conf` (*Network access to
PostgreSQL* above): no superuser login over TCP, and the two ERP roles only on their own database.

**Operator-only endpoints.** The gateway forwards every `/api/` path. The MB-14a operator metrics endpoint must refuse
anonymous and workspace users itself; if it should not be reachable from the internet at all, add an nginx `location`
that denies its path except from the operators' addresses (`infrastructure/docker/nginx.conf`) once its final path is
fixed.

## Secrets outside the repository (MB-14a)

No secret is a value in a compose file, `.env` or an image. Each is a file in the secrets folder (`./secrets`, or
`DATABASE_SECRETS_DIR`; staging `./secrets/staging`), ignored by git (`/secrets/`) and by the Docker build context
(`.dockerignore`), mounted read-only under `/run/secrets/` only in the containers that need it:

| File | Container | Read as |
|---|---|---|
| `database_superuser_password` | db | `POSTGRES_PASSWORD_FILE` (first start only) |
| `database_migration_password` | db, migrate | `DEXLANKA_MIGRATION_PASSWORD_FILE`, `DATABASE_MIGRATION_PASSWORD_FILE` |
| `database_runtime_password` | db, api | `DEXLANKA_RUNTIME_PASSWORD_FILE`; api: `/run/secrets/DATABASE_PASSWORD` |
| `bootstrap_password` | api | `/run/secrets/BOOTSTRAP_PASSWORD` (first start only) |
| `mfa_encryption_key` | api | `/run/secrets/MFA_ENCRYPTION_KEY` |
| `openrouter_api_key` (may be empty) | api | `/run/secrets/OPENROUTER_API_KEY` |
| `platform_operator_password` (hosted, staging) | api | `/run/secrets/PLATFORM_OPERATOR_PASSWORD` (when no operator exists) |
| `demo_database_*_password` (hosted) | demo-db, demo-migrate, demo-api | as the private three |
| `demo_mfa_encryption_key` (hosted) | demo-api | `/run/secrets/MFA_ENCRYPTION_KEY` |

The API reads `/run/secrets/` as a Spring config tree (`SPRING_CONFIG_IMPORT=configtree:/run/secrets/`): a file named
like a variable fills the `${VARIABLE}` placeholder in `application.yml`, exactly as the variable would. So the API needs
no `*_FILE` support of its own. **An environment variable of the same name wins over the file**, even an empty one: never
set these names in a compose `environment:` block or pass them with `-e`. What stays in `.env` is not secret:
`BOOTSTRAP_EMAIL`, `PLATFORM_OPERATOR_EMAIL`, `DOMAIN`, `DEMO_DOMAIN`, model and assistant
switches, log format, resource limits and the folder names.

**Creating them.** `scripts/init-secrets.sh` (add `--hosted` for `compose.hosted.yaml`, `--dir ./secrets/staging
--hosted` for staging) creates each missing file with 32 random bytes in base64 (the MFA key format), the OpenRouter file
empty, folder 0700 and files 0444, and prints only the names. Files are 0444, not 0600, because Compose bind-mounts a
file secret with its host owner and mode and the containers read it as their own non-root users (`postgres`, `erp`);
the 0700 folder is what keeps other host users out. `SECRETS_FILE_MODE=0600` (or `--mode`) is for hosts that chown the
files to the containers' user ids. `scripts/init-secrets.sh --check [--hosted]` reports missing, empty or
group/world-writable files without changing anything; run it before every deploy.

**Upgrading a deployment from before MB-14a** (its `.env` holds `BOOTSTRAP_PASSWORD`, `MFA_ENCRYPTION_KEY`,
`OPENROUTER_API_KEY`, `PLATFORM_OPERATOR_PASSWORD`, `DEMO_MFA_ENCRYPTION_KEY`):
1. Take a backup. Run `scripts/init-secrets.sh --adopt-env-file .env` (add `--hosted`): it writes the current values into
   the new files, so the MFA key and the operator account keep working. **Do not let it generate a new MFA key for an
   existing database**: every enrolled authenticator would become unreadable (see *Secret rotation*). The script
   refuses to: while `.env` (or the file named with `--env-file`) still sets a non-empty `MFA_ENCRYPTION_KEY` or
   `DEMO_MFA_ENCRYPTION_KEY`, a run without `--adopt-env-file` creates nothing and says why; `--new-mfa-key` overrides
   that on purpose. The adopt step reads the file as Compose does (`export`, `"double"` and `'single'` quotes, an inline
   ` # comment` after an unquoted value), and an interrupted run leaves no temporary file in the secrets folder.
2. Delete those five lines from `.env` (compose no longer passes them; a stray copy is one more place to leak).
3. `docker compose up -d` (recreates the containers with the new networks and secrets). Check `migrate` exited 0, the API
   is healthy, an administrator completes two-step sign-in with the existing authenticator, and Ask ERP still uses the
   model when a key is set.

**Writing a secret file by hand** (a provider key, a rotated password), without the value reaching the shell history or
a process list (bash or zsh):

```sh
( umask 077; IFS= read -rs value && printf '%s' "$value" > secrets/openrouter_api_key.new ) \
  && chmod 444 secrets/openrouter_api_key.new && mv secrets/openrouter_api_key.new secrets/openrouter_api_key
```

`read -s` takes the value from the keyboard without echoing it, `printf` is a shell built-in, and no trailing newline
is written (an MFA key with a newline is not valid base64).

**Still for the backend.** Nothing is required for MB-14a: every secret the API reads is covered by the config tree. A
`*_FILE` variant would be needed only for a consumer outside Spring (the database container and `SchemaMigrate` already
have theirs).

## Monitoring and alerting (MB-14a)

Watch these signals for production and staging (staging alerts are marked as such and page no one at night). Sources:
the external probe (`scripts/health.mjs`), the MB-14a operator metrics endpoint (request rate, errors and latency per
tenant, database pool, jobs, outbox; the exact metric names are in the backend's documentation), the JSON logs, and the
host checks below. Thresholds are starting values: tune them after two weeks of real traffic and record the change.

| Signal | Source | Warning | Critical (pages) | First action |
|---|---|---|---|---|
| Readiness (`/api/health/ready` through the public origin) | `node scripts/health.mjs --url https://<host>/api/health/ready --watch` every 30 s (it expects `{"status":"UP"}`) | one failed check | `outage`: 3 consecutive failures (about 90 s) | `docker compose ps`; check the loopback health, then the `db` and `api` logs |
| Liveness (`/api/health/live`) | the same probe, second target | one failed check | 3 consecutive failures while the container runs | `docker compose restart api`; keep the logs of the hung process |
| Error rate (HTTP 5xx share of `/api/` responses) | metrics endpoint, or the gateway's access log | over 1 % for 5 min | over 5 % for 5 min | find the request ids in the JSON logs; roll back if it started with a release |
| Latency (95th percentile of `/api/` requests) | metrics endpoint | over 1 s for 10 min | over 3 s for 10 min | database pool and slow queries; heavy reports during POS hours |
| Database pool (in use / maximum, waiting threads) | metrics endpoint | in use over 80 % for 5 min | threads waiting or connection timeouts for 5 min | long transactions (`pg_stat_activity`), the runtime role's connection limit (60) |
| Job queue (pending jobs, age of the oldest) | metrics endpoint | oldest over 15 min | oldest over 60 min | the worker's log lines for that job type |
| Outbox backlog (unsent events, age of the oldest) | metrics endpoint | oldest over 15 min | oldest over 60 min | the consumer's log (mail from MB-20a) and the provider's status |
| Rate-limit rejections (HTTP 429 per tenant) | metrics endpoint (`rateLimit.refusedSinceStart`, `refusedUsersSinceStart`; `throttled` per workspace), `WORKSPACE_RATE_LIMITED`/`USER_RATE_LIMITED` WARN lines | a tenant over 50 a minute | sustained over 10 min | a misbehaving client or an attack: `USER_RATE_LIMITED` names the one user (the rest of the workspace still works); contact the tenant |
| Disk (each file system, space and inodes) | `scripts/check-disk.sh` every 15 min | 80 % | 90 % | see *Disk* below |
| Certificate expiry (each public origin) | `scripts/check-cert-expiry.sh` daily | under 21 days | under 7 days, expired or invalid chain | `docker compose logs gateway`, DNS and port 80 reachability |
| Backups (age of the last good backup) | the backup job's exit status and its files | older than 26 h | older than 48 h | re-run `scripts/backup.sh`; check the off-host copy |
| Restore drill (age) | operations log | older than 90 days | older than 120 days | schedule the drill (*Restore rehearsal*) |
| Containers (restarts, `unhealthy`, memory near limit) | `docker compose ps`, `docker stats` | a restart, or memory over 90 % of the limit | a restart loop | the container's last log lines; raise the limit only with a reason |

**Alerts reach a named person** (plan acceptance for MB-14). Fill this in before production and test it:

| Role | Person | Contact (phone, chat channel) | Hours |
|---|---|---|---|
| Primary on call | _OWNER TO FILL_ | _OWNER TO FILL_ | _OWNER TO FILL_ |
| Secondary (escalation after 15 min without acknowledgement) | _OWNER TO FILL_ | _OWNER TO FILL_ | _OWNER TO FILL_ |
| Customer contact for an outage notice | _OWNER TO FILL_ | _OWNER TO FILL_ | business hours |

Critical alerts page the primary person through the chosen alerting tool (any that can call or push to a phone);
warnings go to the operations channel. Every alert names the environment, the host, the check and the first action from
the table. Send a test page monthly and after every change of person or tool; record the delivery and the
acknowledgement time in the operations log. The acceptance is met when a staged outage on staging (stop the API) pages
the named person and the recovery is recorded.

### Log shipping

The API writes one JSON object per line (`APP_LOG_FORMAT=json`) with the timestamp, level, logger, message, the request id
(`X-Request-Id`, also returned to the client in that response header), the tenant and the user. The request id starts at
the gateway: Caddy replaces any client value with its own UUID (`header_up X-Request-Id {http.request.uuid}`), nginx
passes a well-formed id on (or sets its own `$request_id`), and the API keeps an inbound id only from a trusted proxy
(`TRUSTED_PROXIES`); a client that reaches the API directly cannot choose the id its log lines are found by. Containers log through
Docker's `json-file` driver, rotated at 5 files of 20 MB each (`x-logging` in the compose files), so the host keeps
about 100 MB per container and never fills the disk with logs. Ship them off the host; provider-neutral options:

1. **An agent on the host** (Vector, Fluent Bit, Grafana Alloy, or the OpenTelemetry Collector) tails
   `/var/lib/docker/containers/*/*-json.log`, adds the environment, host and compose service name, and sends to a
   self-hosted store (Loki, OpenSearch) or any hosted log service. The compose files need no change; this is the
   default recommendation.
2. **A Docker logging driver** (`journald`, `syslog`, `fluentd`, `gelf`): change the `x-logging` anchor and drop the
   `json-file` options, which other drivers reject (Docker 20.10 and later keep `docker compose logs` working through
   its local cache).
3. **The provider's agent**, once D9 chooses a provider.

Requirements whatever the choice: TLS in transit; retention of at least 30 days for production and 7 for staging (longer
only with a reason: the logs contain user ids and client addresses, which are personal data); access limited to the
named operators; index the request id, tenant, user, level and logger; alert on the error-rate and outage signals above.
Never ship the secrets folder, `.env` or database dumps with the logs. To trace a reported problem, search the request id
the user saw.

### Certificate expiry

Caddy obtains and renews the certificates of `DOMAIN` and `DEMO_DOMAIN` automatically, about 30 days before expiry.
Check from a host outside the server, daily:

```sh
scripts/check-cert-expiry.sh app.example.com demo.example.com        # warning under 21 days, critical under 7
scripts/check-cert-expiry.sh --file /path/to/customer-certificate.pem # a customer-provided LAN certificate
```

It needs only `openssl` (1.1.0 or newer), prints one line per target (`OK`, `WARNING`, `CRITICAL`) and exits 0, 1 or 2
for the scheduler. The chain is verified against the system trust store and the certificate must match the host name
(`-verify_hostname`; an IP target `-verify_ip`); a missing verification result is `CRITICAL`, and each handshake is cut
off after 20 seconds (`timeout`, or a watchdog where that command is missing). Targets are `host`, `host:port`, `[IPv6]`
or `[IPv6]:port`; anything else is refused. Under 21 days means Caddy's renewal has failed for over a week: check `docker compose logs gateway`, that DNS
still points at the host and that port 80 is reachable. A customer certificate is renewed by its owner; put the expiry
in the operations calendar as well.

### Disk

```sh
scripts/check-disk.sh                                   # / and /var/lib/docker
scripts/check-disk.sh --warn 80 --crit 90 / /var/lib/docker /srv/backups
```

Run it every 15 minutes on each host, including the backup destination. It checks space and, on Linux, inodes, and
exits 0, 1 or 2. What fills a disk here: the PostgreSQL volume (growth of the business data and WAL; check
`SELECT pg_size_pretty(pg_database_size('dexlanka'))` weekly and graph it), old images after many releases
(`docker image prune` after a release is accepted, never `docker system prune --volumes`), local backup copies
(keep the agreed number, the rest off the host) and logs (bounded by the rotation above). At the critical level free
space first by removing old images and local backup copies that are already off the host; never delete files inside the
PostgreSQL volume. A database that runs out of space stops accepting writes: treat 90 % as an incident.

## Ask ERP and OpenRouter free models (V63)

**Ask ERP** in the signed-in workspace provides local workflow help, manufacturing
order lookup, stock lot lookup, and operations activity summaries. Its local answers
work with an empty API key. The initial release covers company-wide workspaces.
Operations summaries still require an administrator or planner and the analytics
module.

V65 opens a chat workspace from **Ask ERP**. Recent chats live in the current
browser session until the workspace is reloaded or the signed-in user changes.
Try **Operations this week**, then **What about last week?** to reuse the topic
with a fresh ERP lookup. **Export facts** downloads the rows shown in the answer.
For **Start a cycle count**, an authorized user chooses an active warehouse,
reviews the count options, and confirms before the existing inventory API starts
the count. The resulting count sheet opens from the chat receipt.

| API server setting | Effect |
|---|---|
| `OPENROUTER_API_KEY` | Server credential. Supplying it enables free-model explanations for supported help questions. |
| `APP_ASSISTANT_MODEL` | Starting model for the free chat pool. Defaults to `~recursive/flint-latest:free`. Set `openrouter/free` to start with OpenRouter’s free router. |
| `APP_ASSISTANT_LIVE_TENANTS` | Comma-separated internal workspace IDs approved for sending selected live facts to OpenRouter. An empty value keeps live lookups local. |
| `APP_ASSISTANT_ENABLED` | Defaults to `true`. Set it to `false` to turn off the assistant endpoint. |
| `APP_ASSISTANT_MODELS` | Optional model pool, comma-separated, tried in order. Empty uses the built-in free pool after `APP_ASSISTANT_MODEL`. Models that are not free are dropped unless `APP_ASSISTANT_PAID_MODELS_APPROVED=true`. |
| `APP_ASSISTANT_ACCURATE_MODEL` | Model tried first when rewording an answer with live figures. Defaults to `google/gemma-4-31b-it:free`. Every wording is checked: a number that is not in the ERP's own answer rejects it. |
| `APP_ASSISTANT_PAID_MODELS_APPROVED` | Defaults to `false`. Only the owner may set `true`, after approving the cost (see `docs/assistant/QUALITY.md`). |
| `APP_ASSISTANT_TIMEOUT_SECONDS`, `APP_ASSISTANT_ATTEMPT_TIMEOUT_SECONDS` | Time budget for one answer (default 24) and for one model attempt (default 8). After it, the ERP's own wording is shown. |

For local development, set the key in the ignored repository `.env` and restart
`npm start` or `npm run api`. The launchers forward the assistant options to the
API process. An explicitly supplied process value takes precedence over the file.
With Compose, write the key into the secret file `secrets/openrouter_api_key` (MB-14a,
*Secrets outside the repository*) and recreate the API container. Installed Windows servers can use the
protected `keys\api\app.assistant.openrouter-api-key` file and restart the API
service. The Windows config properties for the other settings are `app.assistant.model`,
`app.assistant.live-tenants`, and `app.assistant.enabled`.

### Automatic model switching (V64)

Ask ERP moves to the next chat model when it receives a rate limit, error,
timeout, empty answer, or truncated answer. It tries up to four models within
24 seconds. Once a model succeeds, the next question starts there. When a turn
exhausts its attempts, the next turn starts farther along the pool. The local
ERP answer and record links remain available throughout. Authentication or
account payment errors end the hosted attempts for that turn.

Every attempt retains zero price caps. For help, the provider receives the
built-in guide selected by the ERP. The typed question stays local. For approved
live record explanations, every attempt also uses zero data retention and
data collection filters. The answer shows the model that served it.
OpenRouter applies shared free-tier account limits. Switching models can recover
from a model-specific problem. For a shared quota, use the local answer until the
provider limit resets. [Provider routing](https://openrouter.ai/docs/guides/routing/provider-selection) · [Free tier limits](https://openrouter.ai/collections/free-models)

The model IDs supplied for V64 were checked against OpenRouter’s public chat
catalog and specialist model pages on 6 December 2026. The chat pool uses these
IDs in order after the configured starting model, followed by `openrouter/free`.

| Use | Model IDs |
|---|---|
| Ask ERP text answers | `~recursive/flint-latest:free`, `google/gemma-4-31b-it:free`, `nvidia/nemotron-3.5-lightning:free`, `liquid/lfm-3-1.7b:free`, `baidu/ernie-5.5-flash-preview:free`, `particle-ai/particle-1:free`, `google/gemma-4-26b-a4b-it:free`, `nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free`, `nvidia/nemotron-3.5-super-vl:free`, `nvidia/nemotron-3-ultra-550b-a55b:free`, `recursive/flint-v1.1:free`, `scaledown/toolcall:free`, `stealth/tinsel-alpha` |
| Speech transcription | `fish-audio/transcribe-2-pro:free` |
| Speech synthesis | `fish-audio/s3-pro:free`, `fish-audio/s2.1-pro-free:free`, `heygen/heygen-voice-1-turbo:free` |
| Search embeddings | `nvidia/nemotron-3.5-embed-1b:free`, `nvidia/nemotron-3.5-embed-8b:free`, `nvidia/nemotron-3-embed-1b:free` |
| Search reranking | `nvidia/nemotron-3.5-rerank-8b:free` |
| Structured scoring decisions | `antdigital/lingdt-decision-fast-1.0:free`, `perplexity/pplx-decider-flash-v1.3:free`, `perplexity/pplx-decider-v1.3:free`, `~perplexity/pplx-decider-flash-latest:free`, `~perplexity/pplx-decider-latest:free`, `respan/span-01-lite`, `respan/span-01-lite:free` |

The specialist groups are cataloged for their own API operations. Ask ERP uses
text chat in this release. [Transcription](https://openrouter.ai/fish-audio/transcribe-2-pro%3Afree/) · [Speech](https://openrouter.ai/fish-audio/s3-pro%3Afree) · [Embeddings and reranking](https://openrouter.ai/docs/guides/evaluate-and-optimize/rag) · [Structured decisions](https://openrouter.ai/respan/span-01-lite-20260925%3Afree)

Before enabling live explanations for a real workspace, review the approved
fields and provider data settings for that workspace. On demo data, open
**Ask ERP** and ask “Where do I check stock?” In V66 the explanation appears at
the top of the reply when the provider is available, and the AI model appears
below the steps and source link. Ask “Stock for PET resin” to check the **ERP
facts** panel and its source link. **Copy answer** is available in browsers that
allow clipboard access. ERP guidance and facts remain available when the
provider is busy.


### Reports with analysis and PDF (V71)

Ask ERP builds a report when a question asks for one, for example **Can you
generate a tax report for last quarter and analyse it as a PDF?**,
**Receivables ageing report**, **P&L for Q3 2026** or **Give me a full business
report for this month**. It covers tax, profit and loss, balance sheet,
receivables, payables, inventory, sales, purchasing, production, quality and
operations activity. A request that names no area gets a business overview of
every area the user can open. **What reports can you generate?** lists the
reports available to the signed-in role. **And last month?** repeats the last
report for another period.

Periods: today, yesterday, this or last week, month, quarter or year, month
names (**November 2026**), quarters (**Q1 2026**), years (**2025**), **last 30
days**, or two ISO dates. Without one, a report covers the calendar year to
date. Balances (receivables, payables, balance sheet) are as of the end of the
period, and inventory always shows the current stock.

Each report reads the same queries as its ERP screen and applies the same role
check. It also checks the workspace plan, because the assistant endpoint is not
module-gated like the screens. Production and quality cost figures follow the
EP-1 cost audience (administrator, finance, planner). The overview leaves out
areas the role cannot open. The rule-based findings work without a model. For
workspaces listed in `APP_ASSISTANT_LIVE_TENANTS`, an **AI analysis** is added.
The model receives only the report's key figures, findings and the first 12
rows of each table, never the typed question, under the zero-retention routing
above. The analysis waits up to 26 seconds.

**Download PDF** renders an A4 PDF on the server with OpenHTMLtoPDF (LGPL 2.1+,
on Apache PDFBox 3). The library loads no external resources. Each download is
audited as `ASSISTANT_REPORT_EXPORTED`. Reports are kept in API memory for one
hour, for the user who asked only; after that, or after an API restart, ask
again. The PDF embeds Arial (Windows, macOS) or DejaVu Sans (Linux) when it is
installed, and Nirmala UI on Windows for Sinhala and Tamil names. Without these
fonts it falls back to Helvetica, which cannot show Sinhala or Tamil text.

### IRD filing, Sri Lanka (V71)

Accounting → Taxes → **IRD filing** (FINANCE and ADMIN, Finance plan). First save the
company's nine-digit TIN, whether VAT is returned monthly or quarterly, and the SSCL
activity (manufacture 85%, import or services 100%, wholesale and retail 50%, registered
distributor 25% of turnover is liable).

- **VAT return**: pick a month or a quarter. The page fills the cages of form
  Asmt_VAT_001_E from the tax register: A and 0 from Schedule 01 less credit notes, E exempt,
  I and 6 from Schedule 02 less supplier debit notes, 8 disallowed VAT, then 9–16. Enter the
  input tax brought forward from the last return in cage 10. Cages H/4 (imports), D1 and the
  deemed supplies stay at zero: the ERP does not record them.
- **Schedules 01, 02, 04**: download CSV files with the IRD column headings and file name,
  ready to upload on the IRD e-Services portal. Sales to buyers without a valid TIN are
  grouped into one record per rate under TIN 100902885, as the IRD guide prescribes. Each
  download is audited and listed with the statutory schedule exports.
- **SSCL return**: 2.5% of the liable share of each month's turnover (posted sales less
  credit notes), payable by the 20th of the next month, returned by the 20th after the quarter.
- **Due dates**: AIT/WHT payment on the 15th, VAT and SSCL payments on the 20th, VAT return by
  the last day of the month after the period. A date on a non-working day must be met on the
  working day before.

Ask Ask ERP for a "tax report for November 2026" (or "for Q3 2026") to get the same view in
the report, its PDF, and the schedule CSV buttons on the report card.

The outputs are prepared for review by a qualified accountant; no certification is claimed.
Sources, read on 11 December 2026: IRD VAT return form Asmt_VAT_001_E and its guide, the
quick guide to filing VAT schedules, notice SEC/PN/VAT/2026-03, the SSCL (Amendment) Act No. 10
of 2026 notice, and the IRD Tax Calendar 2026 (links in `tax/IrdRules.java` and on the page).
Not verified: the tax invoice format in Gazette 2481/22.

## Users and passwords

All user administration is in **Administration → Users** (ADMIN only) and is audited.

- **Passwords**: 16 to 128 characters (a short sentence works well), never the account's email address; stored as bcrypt (cost 12). The same rule applies to the bootstrap password.
- **New accounts** (*Add team member*): the administrator sets an initial password and shares it through the approved channel. At the first sign-in the user must choose their own password before anything else works.
- **Forgotten password**: open the user and choose *Reset password*. The response shows a one-time temporary password exactly once (it is not stored in clear text anywhere, also not in the idempotency record; a repeated request shows nothing — reset again). The user's open sessions end immediately, and at the next sign-in they must replace the temporary password. Administrators change their own password from the profile menu instead.
- **Two-step sign-in (V17)**: every user can turn it on from the profile menu (**Two-step sign-in**); administrators must, and cannot turn it off. Sign-in then asks for the 6-digit code from the authenticator app, or one of ten single-use recovery codes. A user who lost their phone and their recovery codes asks an administrator: open the user and choose *Reset two-step sign-in* (their sessions end; an administrator sets it up again at the next sign-in). Wrong codes are limited to 5 per account in 15 minutes.
- **The two-step sign-in key**: `MFA_ENCRYPTION_KEY` encrypts the authenticator secrets in the database. Back it up with your recovery keys. Without it the stored secrets cannot be read: every affected user needs an administrator reset, and if no administrator can sign in, clearing an administrator's two-step sign-in needs direct database access (`UPDATE users SET mfa_secret=NULL, mfa_enabled_at=NULL, mfa_last_step=NULL, session_version=session_version+1 WHERE email=…; DELETE FROM mfa_recovery_codes WHERE user_id=…`). Key rotation is not supported yet.
- **Leavers**: *Deactivate* blocks sign-in and ends the user's open sessions on their next request; history and documents keep their name. *Reactivate* restores access (old sessions stay ended). You cannot deactivate yourself, and the last active administrator can never be demoted or deactivated (also enforced by a database trigger) — promote another administrator first.
- **Role changes** apply on the user's next request without signing them out.
- **How revocation works**: every account has a `session_version`, copied into the session at sign-in and incremented on deactivation, reset and password change. Every authenticated request compares it with the database (one primary-key lookup), so revocation works across API restarts and several API processes, unlike an in-memory session registry.
- **Lost access to every administrator account**: there is no back door. Restore from backup or, with database access, promote an existing active user (`UPDATE users SET role='ADMIN' WHERE email=…`) under your change-control process and audit it manually.

## Approval policies

**Administration → Approval policies** configures, per document type, whether a second person must approve, above which value, and which roles besides ADMIN may approve. The person who created a document can never approve it, including administrators. In this release the policy is in effect for stock adjustments and cycle-count variances (the Inventory page's threshold chip edits the same policy); manufacturing and purchase order approval keep their fixed rule (always, a different planner or administrator) until the integration release, and the page says so.

## Point-of-sale register controls (V99)

Each register (**Point of sale → Registers & payments**) has two loss-prevention settings, changed by ADMIN or SALES
and audited with their before and after values:

- **Void approval amount** (empty = never): once the voids of one cart line in a till session add up to this amount
  or more, every further void of that line needs a manager's PIN approval at the till; for cancelling a whole cart,
  everything already voided from that cart counts too. Splitting a void into smaller ones therefore does not avoid
  the approval. Cancelling a parked sale counts as cancelling a cart of its total. New and upgraded registers start
  empty. Saving a register from an older client that does not send the field keeps the current amount.
- **No-sale needs approval** (on by default): opening the drawer without a sale needs a manager's PIN approval.

> **Release note (V99 upgrade): no-sale approval is switched on for every existing register.** A workspace where no
> active manager (ADMIN or SALES) has a supervisor PIN must either have a manager set one (*Set supervisor PIN* on the
> same page) or switch **No-sale needs approval** off for its registers; until then cashiers cannot open the drawer
> without a sale. Check this before or right after the upgrade.

Cash refunds against a receipt are limited to the cash that receipt kept (its cash after change, less cash already
refunded against it). Refunding more cash, for example for a card sale, needs a manager's approval of the tender
change. Card, bank and account refunds still go back to the receipt's own payments.

Supervisor PINs: five wrong PINs entered by one till user for one manager within 15 minutes stop that user's requests
to that manager (HTTP 429) until the oldest of those wrong PINs is 15 minutes old; other till users can still ask the
same manager. Twenty wrong PINs for one manager within 15 minutes, from any till users, stop all approvals by that
manager the same way. A correct PIN clears the wrong PINs of that till user for that manager. Approvals are bound to
the till session they were granted in. The counts are kept in the database, so they hold across API restarts and
every API instance. Each counted wrong PIN appears in **Administration → Sign-in activity** as *Supervisor PIN refused*
on the manager's account, and reaching a limit as *Supervisor PIN locked*; the PIN itself is never recorded. Choosing
someone who cannot approve (no PIN, inactive, another role, unknown) is refused exactly like a wrong PIN and is not
counted. A manager who signs in and sets a new PIN clears all of their own count, and an administrator can clear it
with `POST /api/pos/approvers/{userId}/unlock` (audited as *Supervisor PIN lockout cleared*; no screen yet). The limits
are fixed (no setting).

## Imports

**Administration → Imports** (ADMIN only) loads items, customers/suppliers and opening stock from CSV files.

1. Download the template for the import type and fill it in a spreadsheet; save as *CSV UTF-8* (comma or semicolon separated, header in the first row). Limits: 2,000 data rows and 2 MB per file; split larger files.
2. Choose the file. The server validates it by running the whole import in a transaction that is always rolled back and shows every row error (row, column, problem) and a preview of what would be created. Nothing is saved.
3. Fix the spreadsheet and choose the file again until it is valid, then **Import**. The import runs again in one transaction: if any row fails now (for example a SKU was created meanwhile), nothing is imported.
4. Import order for a new installation: items → customers/suppliers → opening stock (opening stock refers to item SKUs and warehouse codes).

Each file's content can be imported once per organization: re-uploading the same content (even re-saved with different line endings) creates nothing and points to the original import (*Import history*). Opening stock is in each item's base unit at the given unit cost: one lot (status `RELEASED`, or `QUARANTINE` with a pending quality inspection) and one ledger receipt per row, and one balanced journal entry per inventory account against `OPENING_EQUITY`. Post opening stock while the current period is open; a closed period rejects the file. Every import is audited (one `IMPORT_COMMITTED` event plus the normal audit event of each created record).

## Audit trail and accounting periods

**Administration → Audit trail** pages through the whole audit history with filters for person, action, text (document number, email, detail) and date range (Asia/Colombo days). *Export CSV* streams the filtered events (up to 50,000 per file; narrow the filters for more); each export is itself audited.

EP-1b (V68, built on branch): new entries also show the person's email, the client address, a short request reference and, for sensitive changes (credit limits and partner details, user roles and activation, approval policies, period close and reopen), the values before and after. Entries made before the upgrade show as before.

**Administration → Sign-in activity** (ADMIN) lists successful sign-ins, wrong passwords, wrong two-step codes, account lockouts and attempts refused while locked, with time, account, client address and result. After 5 failed sign-ins to one account within 15 minutes, from any computer, the account is locked for 15 minutes; it unlocks by itself (an API restart does not unlock it). To lift a lock early, with database access: `DELETE FROM sign_in_lockouts WHERE account=lower('user@example.com');`, then audit the action manually. Settings: `SIGN_IN_MAX_FAILURES`, `SIGN_IN_WINDOW_MINUTES`, `SIGN_IN_LOCK_MINUTES` (defaults 5, 15, 15).

**Client addresses behind a proxy.** The API reads the client address from `X-Forwarded-For` only when the connection comes from an address in `TRUSTED_PROXIES` (comma-separated addresses or CIDR ranges). The default is loopback only (`127.0.0.0/8,::1`), so on a Windows server reached directly over the LAN a forged header is ignored. The Docker candidate sets the private container ranges, because the API publishes no port and only the web container reaches it. Add a reverse proxy's address here if one is placed in front of a Windows server. A wrong value causes no failure, but limits and the audit trail then show the proxy's address instead of the client's.

**Request references.** Every API response carries an `X-Request-Id`. Error messages for a server fault end with *(reference 1a2b3c4d)*. Search the API log for that text: the failing request's lines, with its stack trace, carry the full id in brackets.

**Administration → Accounting periods** closes periods in date order once their end date has been reached. Postings are always dated today, so closing a past period protects it, and closing a period that ends today stops every posting for the rest of the day. Only the most recently closed period can be reopened, with a reason that is kept in the audit trail.

The API binds to `0.0.0.0` only inside its unexposed container. In the Docker candidate the schema owner is used only by the `migrate` step and the API connects as the runtime role (MB-1b); the Windows server (V35, below) likewise separates a schema owner used only for migrations from a least-privilege runtime role and a read-only backup role. Add DB TLS/certificate verification for connections that cross hosts. Enable encryption at rest in the platform/volume layer. Database health details and support access must remain private.

## Licensing

Each company (tenant) on an installation runs on a **signed per-site licence file** (V36). Licensing never deletes, hides or encrypts business data: when a licence ends, the workspace becomes **read-only**, and everything can still be viewed, reported on and exported.

**The licence file** is UTF-8 JSON: `{"payload": {...}, "signature": {"algorithm": "Ed25519", "keyId": "…", "value": "<base64>"}}`. The payload (format version 1, type `DEXLANKA_LICENCE`) names the licence id, the licensee, an optional company (`tenantId`) binding, the **site** (today a factory id of the company; V37 maps it to the new `site_id`), an optional installation binding, edition and feature flags (reserved), `maxActiveUsers`, `issuedAt`, `validFrom`, `expiresAt`, `graceDays` (default 14) and an optional `onlineCheckUrl`. The Ed25519 signature covers the canonical form of the payload (sorted keys, no whitespace), so re-saving or reformatting the file does not break it, while any change to a value does. The full schema is in `.openapi/licensing-server.json` (`LicencePayload`).

**Installing or renewing**: an administrator opens **Administration → Licence**, chooses *Install licence* (or *Replace licence*) and drops the file on the box or picks it. The server checks the file before anything changes: size (64 KB), strict JSON, format version, a trusted key id, the signature, the company/site/installation binding, `validFrom`, and that it is neither past its grace period nor revoked. A rejected file shows the reason and is audited (`LICENCE_REJECTED`); an accepted one replaces the current licence, which is kept as history. Installing works at any time, also in read-only mode. To request a licence, send DexLanka the *Licence request details* shown on the same page (company id, site ids, installation id, active users; no business data).

**States** (shown in Administration → Licence, the header banner and the attention center):

| State | Meaning | Writes |
|---|---|---|
| `VALID` | Between `validFrom` and `expiresAt`. Administrators see a banner from 30 days before expiry. | Allowed |
| `GRACE` | `expiresAt` (or an online revocation) has passed, for `graceDays` (normally 14). Everyone sees a prominent banner. | Allowed |
| `EXPIRED` | The grace period has ended. | **Read-only** |
| `EVALUATION` | No (valid) licence yet, within the first-run evaluation period: `app.licensing.evaluation-days` (default 14) from the company's first start on this installation (for an existing database: from the upgrade to V36). The period never restarts. | Allowed |
| `MISSING` / `INVALID` | No licence, or the installed one does not verify for this installation (wrong key, binding, edited in the database), after the evaluation period. | **Read-only** |
| `DEMO` | Enforcement is off (`app.licensing.enforce=false`) and no licence is installed. | Allowed |

**Read-only mode** refuses business write commands with HTTP 403 `{"code": "LICENCE_READ_ONLY", "message": "Read-only: … Your data is safe and can still be viewed and exported. …"}`; write buttons are disabled with that explanation. It never blocks: sign-in and sign-out, password and MFA routes (`/api/auth/**`), every read (GET), reports and CSV/audit exports, licence install/replace and the online check, user deactivation and an administrator's password or MFA reset of another user, and export/backup routes (`…/export`, `…/backup(s)`, or endpoints annotated `@ReadOnlyAllowed`; more patterns with `app.licensing.read-only-allow`). The check is a Spring MVC interceptor in the `licensing` package and matches the route pattern Spring selected, not the raw URL.

**User limit**: `maxActiveUsers` counts active named accounts. Creating or reactivating an account beyond it is refused (409 *"Your licence allows N active users and N are active. Deactivate a user or install a licence with more users."*; a database trigger, so every writer is covered). A smaller licence never deactivates anyone and deactivation is never blocked. Administration → Users shows the usage ("7 of 10 users").

**Clock integrity**: the server keeps a monotonic *latest trusted time* per company (advanced every five minutes and by signed online answers). Licence dates are evaluated with `max(system clock, latest trusted time)`, so setting the clock back never extends a licence; if the clock is more than `app.licensing.clock-tolerance` (10 minutes) behind, administrators see *Check the computer's clock* and the audit trail records `LICENCE_CLOCK_ROLLBACK`. This never blocks data access. Note the reverse case: if the clock was set **far forward** while the server ran, the trusted time stays there after the clock is corrected and licences are evaluated at that future time. Recovery is a supervised support step (with a database backup first): `ALTER TABLE licence_status DISABLE TRIGGER licence_status_guard; UPDATE licence_status SET latest_trusted_at = now() WHERE tenant_id = '…'; ALTER TABLE licence_status ENABLE TRIGGER licence_status_guard;`, recorded in your change log.

**Online validation** (optional, off unless the licence names an `onlineCheckUrl`): about once a day a background thread posts only the licence id, installation id, application version and active-user count to that URL, and accepts only a response signed with a trusted key for this licence and installation, newer than the last one accepted. The response can confirm (`OK`), renew/extend/change limits (`RENEW`, carrying a new signed licence file) or revoke (`REVOKE`: the grace period starts, then read-only; nothing is deleted). An unreachable server costs nothing: the check backs off (30 minutes, doubling up to the interval) and the licence keeps working offline. Requests never wait for the network (5 s connect, 10 s request timeouts). *Check now* on the Licence page queues a check. The contract for the vendor service, which does not exist yet, is `.openapi/licensing-server.json`. Every result is audited (`LICENCE_ONLINE_CHECK`).

**Settings** (`app.licensing.*`, environment variables such as `APP_LICENSING_ENFORCE`):

| Setting | Normal profile (secure) | Demo profile | Meaning |
|---|---|---|---|
| `enforce` | `true` | `false` | Read-only mode and user limits are applied. Off: the licence is still evaluated and shown (`DEMO` without a licence), nothing is blocked. |
| `trust-dev-keys` | `false` | `true` | Accept files and online answers signed with development (`dev-…`) keys from `dev-keys-dir`. Never in production. |
| `dev-keys-dir` | `dev-licensing` | same | Folder of the dev signing tool (relative paths are looked up from the working directory and its two parents). |
| `evaluation-days` | `14` | same | First-run evaluation period (0–90). |
| `clock-tolerance` | `10m` | same | How far the clock may be behind the trusted time before it counts as set back. |
| `online.enabled` / `online.interval` / `online.connect-timeout` / `online.request-timeout` | `true` / `1d` / `5s` / `10s` | same | Online validation (only for licences with an `onlineCheckUrl`). |
| `read-only-allow` | empty | empty | Extra Ant route patterns that stay writable in read-only mode. |

**Vendor keys**: the application embeds the vendor's Ed25519 **public** keys with key ids in `services/erp-api/src/main/resources/licensing/vendor-keys.json` (`{"keys": [{"keyId", "algorithm": "Ed25519", "publicKey": "<base64 X.509>"}]}`); to rotate, add a key with a new id in a release and keep the old one while licences signed with it are in use. Key ids starting with `dev-` are never accepted there. **No private key is ever in the repository.** This release ships with **no vendor key yet**: until DexLanka creates its production signing key (offline, in its own custody) and adds the public half, a production installation runs its evaluation period and then becomes read-only (data still viewable and exportable). A production signing service is out of scope.

**Development signing tool** (development and demonstrations only; test source set, never in the application jar):

```sh
npm run licence:dev -- keygen                      # dev-local key pair in dev-licensing/ (git-ignored)
npm run licence:dev -- sign --site demo-plant --users 10 --days 365
npm run licence:dev -- sign --site demo-plant --expires 2026-11-20T00:00:00Z   # already expired: GRACE
npm run licence:dev -- inspect dev-licensing/DEV-….licence.json
```

`sign` also takes `--grace`, `--valid-from`, `--licensee`, `--licence-id`, `--tenant`, `--installation`, `--online-url`, `--edition` and `--out`. The private key never leaves `dev-licensing/` (owner-only file permissions where the OS supports them). The demo profile trusts these keys after an API restart; to try read-only mode in the demo, start it with `APP_LICENSING_ENFORCE=true` (and `APP_LICENSING_EVALUATION_DAYS=0` to end the evaluation period at once).

## Windows server (V35): layout, PostgreSQL, backups, restore, upgrade

The scripts in `deploy/windows` (Windows PowerShell 5.1) prepare and operate the installed server. They use the installation's configured directories, ports and service names. Run them in an **elevated** PowerShell. Drills and development can run unelevated against folders the user owns. Use `Get-Help .\Restore-ErpDatabase.ps1 -Full` for parameters and examples.

### Layout

| Location | Contents | Access (inheritance from the parent removed) |
|---|---|---|
| `%ProgramFiles%\DexLanka ERP\` | `app\erp-api.jar`, `pgsql\bin` (PostgreSQL 17), `runtime\bin\java.exe` (Java 21), `service\dexlanka-api.exe` (WinSW), `scripts\` | SYSTEM and Administrators write. ERP services read and execute. |
| `%ProgramData%\DexLankaERP\config\` | `dexlanka.json` (API and scripts) | SYSTEM, Administrators: full; API account: read |
| `…\data\pg17\` | the PostgreSQL cluster | + PostgreSQL service account: full |
| `…\logs\` | `api\` (API: modify), `postgresql\` (PostgreSQL: modify), `backup.log`, `install.log`, `postgres-setup.log` | SYSTEM, Administrators |
| `…\backups\` | `dexlanka-<UTC time>-<label>.dlbk` + `.manifest.json` | SYSTEM, Administrators only |
| `…\status\` | `backup-status.json` (Administration → Backups) | + API account: read |
| `…\keys\` | `backup-public.pem`, `db\postgres.password`, `db\owner.password`, `db\backup.password` | SYSTEM, Administrators only |
| `…\keys\api\` | `spring.datasource.password`, `app.mfa.encryption-key`, (first start) `app.bootstrap-password` | + API account: read |
| `…\drills\`, `…\upgrades\`, `…\run\` | drill/restore reports, upgrade state and previous jars, process ids | SYSTEM, Administrators only |

`Install-ErpLayout.ps1 [-DataRoot] [-ProgramRoot] [-PgBin] [-JavaExe] [-PgPort 5432] [-ApiPort 8080] [-BootstrapEmail] [-ApiServiceAccount 'NT SERVICE\dexlanka-api'] [-PgServiceAccount 'NT SERVICE\dexlanka-postgresql'] [-OperatorAccount] [-Force]` creates the folders, sets the access lists by SID (language-neutral; a service's virtual account is resolved with `sc showsid` before the service exists), writes `dexlanka.json` from `templates\dexlanka.json` and generates every secret that does not exist yet (random 32-byte values; the two-step sign-in key is never replaced, which would lock every authenticator out). Re-running re-applies the access lists and keeps the configuration (unless `-Force`) and every secret.

### The configuration file

`%ProgramData%\DexLankaERP\config\dexlanka.json` is the one production configuration (no secrets in it, only where the secret files are). The API reads it in the normal profile (`application.yml` imports `optional:file:${DEXLANKA_CONFIG:C:/ProgramData/DexLankaERP/config/dexlanka.json}[.yaml]`; JSON is read by the YAML loader); it imports `keys\api\` as a config tree, so each file there is one secret property. The demo and test profiles never read it. Its sections: `server` (bind `127.0.0.1`, port), `spring.datasource` (URL and runtime role, built from `dexlanka.postgres.*`), `logging.file.name`, `app` (bootstrap email, `app.backup.*`), and `dexlanka` for the scripts and the server tool: `installation` (roots), `javaExe`, `appJar`, `postgres` (bin, data folder, host, port, database, service name and account, `listenAddresses`, `lanSubnet`, `sslCertFile`/`sslKeyFile`, `sharedBuffers`, `maxConnections`, `localeProvider`/`icuLocale`, role names and password files), `api` (service name/account, port, `healthUrl`, `processMode`), `backup` (`dir`, `publicKeyFile`, `statusFile`, `logFile`, `keepDaily` 14, `keepWeekly` 8, `dailyAt` "01:30", `taskName`), `drill` (`dir`, `apiPort` 18080), `upgrades.dir`. Set `DEXLANKA_CONFIG` (machine environment) when the file lives elsewhere. Licensing settings (V36, `app.licensing.*`) go in the `app` section when they differ from the secure defaults.

### Hardened PostgreSQL 17

`Initialize-ErpPostgres.ps1 -ConfigFile <file> [-NoService] [-Migrate]` (idempotent):

- `initdb` only for an empty data folder: UTF-8, **data checksums**, ICU collation `en-US` (or `builtin`/`libc`), `scram-sha-256` for every connection type, the superuser password from `keys\db\postgres.password` (`--pwfile`, never on a command line).
- `dexlanka.conf`, included from `postgresql.conf` and rewritten on every run: `listen_addresses = 'localhost'`, the port, `password_encryption = scram-sha-256`, `ssl` (on only with a certificate and key; TLS 1.2 minimum), logging collector to `logs\postgresql` (one file per weekday, 7 days), connections, disconnections, lock waits, checkpoints, DDL and statements over 5 s, `idle_in_transaction_session_timeout = 15min`.
- `pg_hba.conf`: `host all all 127.0.0.1/32` and `::1/128` with `scram-sha-256`; no `trust`, no `local` peer rules. The original is kept as `pg_hba.conf.initdb`.
- Roles and database (`sql\roles.sql`): the script computes SCRAM-SHA-256 verifiers from the password files and hands them to psql through its environment (`\getenv`), so no plain password reaches the server, its log or any command line; role statements run with `log_statement = none`. Then `sql\grants.sql` (below).
- `-Migrate` applies the application's migrations as the schema owner (first installation; the API never migrates).
- Unless `-NoService`: `pg_ctl register` as **`dexlanka-postgresql`** (automatic start, restart on failure) under the virtual account **`NT SERVICE\dexlanka-postgresql`**: no password to store or rotate, and the account has rights only to its data and log folders. Alternatives: `NT AUTHORITY\NetworkService` (what the EDB installer uses; shared with other services) or a dedicated local user (set its password with `Set-Service`/CIM afterwards so it never appears on a command line). Never use LocalSystem or an administrator.

**LAN option** (only when another computer must reach the database directly; normally only the API on the same server does): set `listenAddresses` to `localhost,<server LAN address>` and `lanSubnet` to one subnet in CIDR form (for example `192.168.10.0/24`; `0.0.0.0/0`, `/0` and `*` are refused); with `sslCertFile`/`sslKeyFile` the extra line is `hostssl dexlanka dexlanka_app <subnet> scram-sha-256`, otherwise `host` with a warning. Re-run the script and restart the service; open the port in Windows Firewall for that subnet only (V44 scripts the rule).

**Roles** (details in `docs/database/MODEL.md`): `dexlanka_owner` owns the schema and runs migrations and restores; `dexlanka_app` is the API (data read/write, `TEMPORARY`, execute functions; no DDL, no `TRUNCATE`, read-only migration history; no superuser, CREATEDB or CREATEROLE); `dexlanka_backup` is a member of `pg_read_all_data` only. `sql\grants.sql` (re-applied after every migration, restore and upgrade) revokes `PUBLIC` access to the database and schema, re-owns stray tables to the owner and sets the default privileges. The API runs as the runtime role with Flyway disabled (the V44 service registration passes `--spring.flyway.enabled=false`); migrations run only in the upgrade script's *migrate* step, as the owner. The Docker paths use the same role model with a migrate service instead of the script (*Database roles and the migrate step (MB-1b)*); their runtime role has no `TEMPORARY` and no sequence `UPDATE` (the Windows grants keep both).

### Encrypted backups

`Backup-ErpDatabase.ps1 [-ConfigFile] [-Label daily|manual|pre-upgrade|pre-restore] [-SkipRetention]` runs `ServerTool backup` (Java, inside `erp-api.jar`):

1. As the read-only backup role, it opens one `REPEATABLE READ` transaction, exports its snapshot, reads the Flyway schema version and the **exact row count of every table**, and runs `pg_dump --format=custom --snapshot=<it>`: the dump, the versions and the counts describe the same instant.
2. The dump streams straight into encryption; **no unencrypted dump is ever written**. Format **DLBK1**: a fresh random AES-256 data key per backup, wrapped with the owner's **RSA-OAEP (SHA-256, MGF1-SHA-256) public key** (4096 bits); the dump is encrypted with **AES-256-GCM** in 1 MiB chunks (STREAM construction: per-chunk nonce = 7 random bytes + chunk counter + last-chunk flag; every chunk's associated data is the SHA-256 of the header), so a modified, reordered, dropped, appended or truncated chunk, or an edited header, fails authentication. The header names the key id (SHA-256 of the public key) and carries the metadata.
3. It writes `….dlbk.partial`, flushes it, renames it into place, then writes the **manifest** (`….dlbk.manifest.json`): app version, Flyway schema version, snapshot time (`createdAt`, the recovery point), completion time, database, server version, key id, cipher, encrypted and dump sizes, SHA-256 of the encrypted file, row counts, verification.
4. It **verifies** what is on disk (a second read): SHA-256 and size equal the manifest, the header parses with a whole number of chunks, the key id equals the configured public key and the header metadata equals the manifest (`CHECKSUM_AND_HEADER`). A backup that fails is deleted and the run is recorded as failed. With the private key (owner side, never on the server) `ServerTool verify --list-archive` decrypts and authenticates every chunk and has `pg_restore --list` read the archive (`DECRYPTED_ARCHIVE_LISTED`).
5. It records the run in `status\backup-status.json` (Administration → Backups) and, for daily backups, applies **retention**: the newest backup of each of the last `keepDaily` (14) days that have one plus the newest of each of the last `keepWeekly` (8) ISO weeks, always the newest; days and weeks counted in server time among existing backups (a run of failures never empties the folder); unverified and non-daily backups are never deleted automatically.

`Register-ErpBackupTask.ps1 [-ConfigFile] [-DailyAt HH:mm] [-DryRun]` registers the task **DexLanka ERP daily backup** (daily at `dailyAt`, LocalSystem, highest privileges, starts when available after a missed run, 2 retries 30 minutes apart, 6-hour limit, no overlapping runs) and writes the schedule to the status file. Exit codes: 0 success, 1 failure (recorded in the status file whenever the tool could start; a run that cannot even start shows up as *No successful backup in the last 48 hours*). **Offsite copies** are the customer's: copy `backups\` (encrypted files and manifests) to removable or offsite storage that the server cannot overwrite; the files are safe to store anywhere.

**Threat notes.** The server holds only the public key: a compromised or stolen server cannot read old backups (it can of course read the live database). The manifest checksum detects damage without a key; decryption authenticates everything. Encryption to a public key does **not** prove who made a backup: anyone with the public key can create a well-formed one, so keep `backups\` writable only by SYSTEM/Administrators and offsite copies write-once. The status file is trusted for display only (Administrators and SYSTEM can write it).

### Backup and restore-drill monitoring (V62)

Run the check on the Windows server with read access to the installed backup status
file. It uses the bundled Java runtime and application jar. For a scheduled script,
read the installation paths from the existing configuration and propagate the exit
code to the monitoring agent.

```powershell
$config = Get-Content -Raw -LiteralPath 'C:\ProgramData\DexLankaERP\config\dexlanka.json' | ConvertFrom-Json
& $config.dexlanka.javaExe '-Dloader.main=lk.dexlanka.erp.backup.ServerTool' -cp $config.dexlanka.appJar `
    org.springframework.boot.loader.launch.PropertiesLauncher check-backups `
    --status-file $config.dexlanka.backup.statusFile `
    --max-age-hours $config.app.backup.'max-age-hours' `
    --drill-max-age-days $config.app.backup.'drill-max-age-days'
exit $LASTEXITCODE
```

The CLI defaults to 48 hours for a successful backup and 90 days for a passed
restore drill. Omit a threshold option to use its default. Exit 0 means both
records are current and the latest attempts succeeded. Exit 1 means attention is
needed. Exit 2 means the command options need correction.

The JSON record includes `ok`, `checkedAt`, the configured thresholds, and a
`reasons` array. When the status is valid, it also includes the most recent
attempt and success timestamps. Route alerts using the stable reason codes.

| Reason | Meaning |
|---|---|
| `BACKUP_OVERDUE` | A successful backup has never been recorded or is older than the configured limit. |
| `BACKUP_FAILED` | The latest backup failed even if an earlier successful backup is still current. |
| `DRILL_OVERDUE` | A passed restore drill has never been recorded or is older than the configured limit. |
| `DRILL_FAILED` | The latest drill failed. |
| `STATUS_MISSING` | The configured status file has yet to be written or is missing. |
| `STATUS_UNREADABLE` | The status file could not be read or parsed. |
| `STATUS_INVALID` | A backup or drill record has a missing attempt, an invalid result, or a missing, invalid or future timestamp. |

Compare backup and drill alerts with **Administration → Backups** and the local
backup or restore logs. The check reads recorded evidence. Use the existing archive
verification and restore drill for direct evidence that an encrypted backup can be
restored. Enable the schedule and alert routing with the site's monitoring service.

### Key custody

| Secret | Where it lives | Custody |
|---|---|---|
| Backup **private key** + passphrase | Created by `New-ErpBackupKey.ps1 -OutputDirectory <USB drive> [-InstallPublicKey]` as `dexlanka-backup-<key id>.private.json` (PKCS#8 sealed with AES-256-GCM under PBKDF2-HMAC-SHA256, 600,000 iterations; passphrase at least 16 characters) | **Never on the server.** Two copies on two USB drives in two locked places; the passphrase separately (sealed envelope or company password manager). Without both, no backup can be restored; with both, every backup can be read |
| Backup public key | `keys\backup-public.pem` (and a copy with the private key) | Not secret. Replacing it (key rotation) only affects new backups: keep each old private key until the last backup made with it has left retention and offsite storage |
| Two-step sign-in key (V17) | `keys\api\app.mfa.encryption-key` (32 random bytes, base64) | Copy it offline **at installation** with the backup private key. It is not in the database backup: a restore on new hardware needs it in `keys\api\`, or every authenticator must be reset (see *Users and passwords*) |
| Licence file (V36) | Installed through Administration → Licence and stored in the database (with the installation id), so database backups contain it | Keep the vendor's `.licence.json` file with the company documents as well (re-install after a restore if needed) |
| Database passwords | `keys\db\*.password`, `keys\api\spring.datasource.password` | Not needed for recovery: a new cluster gets new ones from `Install-ErpLayout.ps1` and `Initialize-ErpPostgres.ps1` |
| Bootstrap password | `keys\api\app.bootstrap-password` (first start only, at least 16 characters) | Delete the file after the administrator's first sign-in and password change |
| Configuration | `config\dexlanka.json` | No secrets; keep a copy with the installation records |

### Restore runbook

`Restore-ErpDatabase.ps1 -PrivateKeyFile <USB>\dexlanka-backup-<key id>.private.json [-BackupFile <file>] [-PassphraseFile] [-TargetDatabase] [-Drill | -ReplaceLive] [-SkipApiCheck] [-ApiPort 18080] [-KeepRestoredDatabase]` (newest verified backup by default; the passphrase is asked for and handed to the tool on standard input):

1. creates the target database (`dexlanka_restore_<time>` or, for a drill, `dexlanka_drill_<time>`; an existing database only when it is empty, as on a freshly initialised cluster; never over data);
2. checks the SHA-256 against the manifest, then decrypts chunk by chunk **straight into `pg_restore --single-transaction --exit-on-error --no-owner --no-privileges`** as the schema owner (a chunk's bytes reach pg_restore only after it authenticated; any failure kills pg_restore before it commits; no decrypted dump touches the disk);
3. applies `sql\grants.sql`; runs **Flyway validation** (pending migrations of a newer application are applied as the owner and reported);
4. compares the **row count of every table** with the counts in the backup's own snapshot (all must be equal) and runs the **consistency checks**: every journal entry balances, every stock balance equals its ledger, no failed migration, an active administrator in every company;
5. starts the API on **port 18080** against the restored database as the runtime role and waits for `GET /api/health` = UP (and checks that an anonymous `/api/state` is refused), then stops it;
6. writes `drills\<kind>-<time>\<kind>-report.json` / `.md` (steps with timings, RPO, RTO) and, for `-Drill`, records the result in the status file; a drill database is dropped afterwards unless `-KeepRestoredDatabase`.

- **Drill** (quarterly at least; Administration → Backups warns after 90 days): `-Drill`. Safe at any time; the live database is not touched.
- **Recover the live database**: `-ReplaceLive` additionally makes a `pre-restore` backup of the live database first, and after all checks passed stops the API, renames the live database to `dexlanka_replaced_<time>`, renames the restored one to `dexlanka`, re-applies the privileges, starts the API and waits until it is healthy. The replaced database is kept until an administrator drops it (`DROP DATABASE "dexlanka_replaced_<time>";`).
- **New hardware**: install the program, run `Install-ErpLayout.ps1` and `Initialize-ErpPostgres.ps1` (which creates an empty `dexlanka`), put the **old** `app.mfa.encryption-key` into `keys\api\`, copy the backups from offsite storage, run `Restore-ErpDatabase.ps1 -BackupFile <file> -TargetDatabase dexlanka -PrivateKeyFile …`, then start the API service. The licence and installation id come back with the database.

RPO = age of the backup's snapshot when the restore starts (with the daily task, up to about 24 hours plus the time since the last run); RTO = from the start of the restore until the restored API answered healthy.

### Recorded restore drill (3 December 2026)

Executed on the development PC (Windows 11, 16 GB RAM, about 5.7 GB free) with the owner's PostgreSQL 17.5 programs run **by full path** against a **throwaway cluster** in `%TEMP%` on **port 55432** (the `postgresql-x64-17` service, its data and port 5432 were not touched), the API on **port 18080**; afterwards the cluster was stopped and its folder deleted. The application jar was assembled from the compiled classes and the Maven-resolved dependencies with the JDK `jar` tool in the Spring Boot executable layout, because `mvn package` needs plugin dependencies that are not in the offline repository (nothing was downloaded); the installer build (V44) uses `mvn package`.

| Step | Result |
|---|---|
| `Install-ErpLayout.ps1` (unelevated, `-OperatorAccount` = the current user) | folders, SID access lists (the API's virtual account readable on `keys\api` only), configuration, 5 generated secrets |
| `Initialize-ErpPostgres.ps1 -NoService` | 14 s: initdb (UTF-8, checksums on, ICU en-US), scram only, listening on 127.0.0.1 and ::1 only, three roles without superuser/CREATEDB/CREATEROLE, SCRAM verifiers, no verifier in the server log; re-run idempotent |
| `ServerTool migrate` as the owner | 27 migrations to schema version 36 in 3.5 s; runtime role cannot insert into the migration history, create in `public` or truncate |
| Data | the demo seeds run through the API **as the least-privilege runtime role** (no error): 1 company, 7 users, 39 manufacturing orders, 358 journal lines, 154 stock-ledger rows, 5 customer invoices; 123 tables, 4,025 rows, database 24 MB |
| `New-ErpBackupKey.ps1` | 4096-bit key pair in 2.7 s, key id `f14574f6ad1b65bc…` |
| `Backup-ErpDatabase.ps1` (as the scheduled task runs it) | **2.6 s**; dump 1,030,610 bytes, **encrypted backup 1,034,298 bytes**, verified `CHECKSUM_AND_HEADER`, retention applied, status recorded |
| `ServerTool verify --list-archive` with the private key | every chunk authenticated; `pg_restore --list` read 1,646 table-of-contents lines; a copy with one flipped byte failed (*SHA-256 differs*), a wrong passphrase failed |
| **`Restore-ErpDatabase.ps1 -Drill`** | **PASSED — RPO 28 s, RTO 15.2 s**: database created 0.46 s; checksum + decrypt + restore 4.25 s (pg_restore 2.4 s); privileges 0.13 s; Flyway valid (27 applied, none pending) 1.62 s; 123 tables / 4,025 rows equal to the backup, journals balanced, stock reconciled 1.6 s; API healthy on 18080 as the runtime role after 6.8 s, anonymous `/api/state` 401 |
| `Restore-ErpDatabase.ps1 -TargetDatabase dexlanka` (live, not empty) | refused: *a restore never overwrites data* |
| `Restore-ErpDatabase.ps1 -ReplaceLive` | PASSED in 25 s: pre-restore backup, restore and checks, swap, API healthy; the previous database kept as `dexlanka_replaced_…` |
| `Update-ErpServer.ps1` (same version, process mode) | 15.9 s: pre-upgrade backup, rollback copy `dexlanka_pre_<id>`, jar swap, 0 migrations, grants, API healthy |
| `Undo-ErpServerUpdate.ps1` after a schema change in the upgraded database | 8.6 s: previous jar, rollback copy live again (the change gone), upgraded database kept as `dexlanka_failed_<id>`, API healthy |
| `Register-ErpBackupTask.ps1 -DryRun` | task definition built (registering a SYSTEM task needs elevation, not available here) |

Not executed here (no elevation, and no service may be created on this PC): `pg_ctl register` / the Windows services, the SYSTEM scheduled task, `Set-ErpAcl` as an administrator on `%ProgramData%`. These numbers are for 24 MB of demonstration data; time the drill again on the customer's data and hardware before agreeing an RTO.

### Upgrade and rollback

`Update-ErpServer.ps1 -NewAppJar <new erp-api.jar> [-UpgradeId yyyyMMdd_HHmmss] [-RollbackOnFailure]`: **preflight** (new version, PostgreSQL up, free space for two database copies) → **backup** (`pre-upgrade`, encrypted and verified) → **stop-api** → **snapshot** (`CREATE DATABASE dexlanka_pre_<id> TEMPLATE dexlanka`: a local rollback copy that needs no private key) → **swap** (current jar kept in `upgrades\<id>\previous\`) → **migrate** (the new application's migrations as the schema owner) → **grants** → **start-api** → **health**. Every step is logged (`upgrades\<id>\upgrade.log`) and recorded in `state.json`; re-running with the same `-UpgradeId` resumes after the last completed step. On failure it prints the rollback command (or runs it with `-RollbackOnFailure`).

`Undo-ErpServerUpdate.ps1 -UpgradeId <id> [-PrivateKeyFile …]`: stop the API → put the previous jar back → rename the upgraded database to `dexlanka_failed_<id>` and the rollback copy to `dexlanka` (without the copy: restore the pre-upgrade backup with `-PrivateKeyFile`, through `Restore-ErpDatabase.ps1 -ReplaceLive`) → grants → start → health; logged in `rollback.json`, resumable. After an upgrade is accepted, drop the rollback copy (`DROP DATABASE "dexlanka_pre_<id>";`) and, later, the failed one.

### Windows packaging and installation (V44)

Build the local web assets and package them into the server JAR on a development host.

```sh
npm run build
node scripts/maven.mjs -f services/erp-api/pom.xml -Pwindows-package clean package
python3 deploy/windows/installer/build-release.py \
  --app-jar services/erp-api/target/erp-api-0.1.0.jar \
  --java-zip path/to/java21-x64.zip --java-sha256 JAVA_SHA256 \
  --postgres-zip path/to/postgres17-x64.zip --postgres-sha256 POSTGRES_SHA256 \
  --winsw-exe path/to/winsw-x64.exe --winsw-sha256 WINSW_SHA256 \
  --version 0.1.0 --output-dir windows-release
```

Supply approved Windows x64 redistributables and their independently obtained SHA-256
digests. The builder stages a new `payload` directory and records the shipped files and
digests in `bundle-manifest.json`. On Windows, add `--iscc <path to ISCC.exe>` with
Inno Setup 6.3 or newer to also build the setup executable. Pass `--sign-command` with an
approved signing command containing the Inno Setup `$f` placeholder for a signed release;
write any quote inside it as Inno's `$q`, because the builder refuses literal double quotes.
Test the builder itself with `npm run test:installer` (fabricated inputs, no downloads).
Distribute binaries after the [clean Windows checks](../workflows/ACCEPTANCE.md#windows-installation-acceptance-v44).

- **Single PC.** Run the executable with administrator approval and supply the initial
  administrator's email. The browser opens the local API at `http://127.0.0.1:8080` by
  default. Read the generated initial password from
  `%ProgramData%\DexLankaERP\keys\api\app.bootstrap-password` while elevated. Complete password
  change and two-step setup if prompted, then remove the initial password file after a
  successful sign-in. The login and other pages are served by the API JAR.
- **LAN.** In an elevated Windows PowerShell on a clean host, start from a trusted,
  administrator-controlled staged payload. Use the host's LAN IPv4 address, a client
  subnet and a PKCS#12 certificate trusted by the host and clients.

```powershell
.\payload\scripts\Install-ErpServer.ps1 -BundleRoot .\payload -BootstrapEmail owner@example.lk -LanAddress 192.168.10.20 -LanSubnet 192.168.10.0/24 -LanHost erp.example.lk -TlsKeyStoreFile C:\Setup\erp.p12
```

  The script prompts for the certificate password. Connect on the browser using the
  certificate name, for example `https://erp.example.lk:8080`. The managed firewall rule
  permits the API's HTTPS port on Domain and Private profiles for the supplied subnet.
  PostgreSQL uses loopback for both installation modes.
- **Backup and recovery.** Supply the owner's PEM public key during setup or follow
  the key-custody steps above. With a supplied key, setup takes a first encrypted backup
  and registers the daily task. If you add a key later, run the installed
  `Backup-ErpDatabase.ps1` and `Register-ErpBackupTask.ps1`. Use the recovery key with
  `Restore-ErpDatabase.ps1 -Drill` to prove a restore into a separate database.
- **Upgrade.** Use the next setup package against the managed installation. Configure
  the public backup key first. Setup backs up the database and updates the API and web app
  together through `Update-ErpServer.ps1 -RollbackOnFailure -VerifyWeb`. A failed health
  check triggers rollback. Retry an interrupted install with the same release and
  settings. The application upgrade retains the installed Java and PostgreSQL distributions.
- **Input checks.** Before changing anything, setup verifies every staged file's size and
  SHA-256 against `bundle-manifest.json` and refuses files the manifest does not list. The
  administrator email may not contain whitespace, control characters, `\`, `"`, `$`, `{` or `}`.
  `-LanSubnet` must be a `/8` to `/32` IPv4 prefix and is normalised to its network address.
  On a fresh installation, setup checks that Java and PostgreSQL executables start before
  creating the installation directories. Prepare the prerequisites for the approved
  PostgreSQL build, including the Microsoft Visual C++ x64 runtime if needed.
  Managed PostgreSQL setup grants the elevated operator's user SID access to the bundled
  PostgreSQL programs, cluster directory and superuser password file while `initdb` runs.
  It restores the installation ACLs before starting the PostgreSQL service and applying migrations.
- **Known gap.** No path updates the bundled Java, PostgreSQL or WinSW yet: an upgrade replaces
  only the application JAR and scripts. Plan runtime security updates as a separate release step.

## Backups (Docker/Linux candidate)

This section and the next apply to the Docker deployment candidate only; a Windows installation uses the V35 scripts in *Windows server* above. `scripts/backup.sh` runs `pg_dump` in the database container (as the container's superuser over its local socket; MB-1b) and encrypts the custom-format dump with **age** to a recovery public key. Install age from its official distribution; provision/store the recovery private identity separately. No private recovery key is needed on the live server.

```sh
# BACKUP_RECIPIENT is the recovery age public key, supplied by your backup configuration.
./scripts/backup.sh .local/backups
```

A temporary plaintext dump is created with mode 0600, cleaned on exit, and should be on encrypted storage. The destination directory is mode 0700. Copy the encrypted dump and checksum to independent/offsite storage. Set retention and scheduled execution only after the customer agrees the recovery objective; this repository does not silently create scheduled jobs.

## Restore rehearsal (Docker/Linux candidate)

```sh
# BACKUP_IDENTITY is the protected path to the recovery age identity.
./scripts/restore-recovery.sh /absolute/path/to/backup.dump.age
```

This command verifies checksum/authenticated decryption and restores into a **new** `dexlanka_recovery_<timestamp>` database, owned by the container's superuser and closed to every other role (the script revokes `PUBLIC`'s `CONNECT` and `TEMPORARY` on it). A staging API against it needs the MB-1b roles: hand it to the migration role with the init script, naming the recovery database explicitly, `docker compose exec -e DEXLANKA_DATABASE=dexlanka_recovery_<timestamp> db bash /docker-entrypoint-initdb.d/10-dexlanka-roles.sh` (without `-e` the script works on `dexlanka`, the live database), then run the migrate step against it (`docker compose run --rm -e DATABASE_URL=jdbc:postgresql://db:5432/dexlanka_recovery_<timestamp> migrate`). It never overwrites the running `dexlanka` database. Review unbalanced-journal and unreconciled-lot counts (both must be zero), tenant totals, quantities, WIP and dispatch references. Reconcile active reservation totals independently. Boot a separate staging API against the restored database, test representative workflows and record duration. Production cutover requires a separate reviewed operational decision; the script performs none.

This Docker path has not been drilled (Docker is unavailable in the authoring environment). The Windows path was drilled; see *Recorded restore drill* above. Agree and then prove RPO/RTO on the customer's own data; do not market untested guarantees.

## Updates and failure handling

On Windows use `Update-ErpServer.ps1` and `Undo-ErpServerUpdate.ps1` (*Upgrade and rollback* above). For the Docker stacks follow [DEPLOY_ROLLBACK.md](../operations/DEPLOY_ROLLBACK.md) (MB-14b): release classes, pre-deploy gates with `scripts/predeploy-check.mjs`, backup before migrate, smoke checks, app-only or restore-based rollback and the migration-failure procedure. Back up before deploying. Test each new Flyway migration against a recovery clone (a restore drill of last night's backup is exactly that); the previous checksum is immutable. PostgreSQL runs supported migrations transactionally; a migration error stops startup and rolls back the failing migration's DDL. Never repair a failed production migration by editing posted operational data. Restore/roll forward through a reviewed change and verify schema version before future synchronization.

**V98 (TRUNCATE guards and unique references) needs a maintenance window on large databases:** it locks the guarded tables against writes while it builds seven unique indexes and gives up after 30 seconds of waiting for a lock (`lock_timeout`), so run it with the API stopped (as `Update-ErpServer.ps1` does) and expect it to take longer in proportion to the size of the receipts, payments, refunds and POS tender tables. If it reports repeated references, finance reviews them in the audit trail (action `REFERENCE_DUPLICATES_GRANDFATHERED`, see `docs/database/MODEL.md`, V98).

**V100 (document snapshots) backfills every posted document in one transaction; plan a maintenance window.** It creates
the snapshot tables, then the capture triggers on the seven document tables, then captures a snapshot of every posted
customer invoice, credit note, receipt, supplier invoice, debit note, POS sale and POS return. Measured on a development
Mac (embedded PostgreSQL): 40,000 documents with 60,000 lines in about 13 seconds, so roughly 3,000 documents a second;
a database with a million posted documents needs about six minutes. Until it commits it holds:

- `SHARE ROW EXCLUSIVE` on `tenants`, `users` and `partners` (the snapshot table's foreign keys): reads continue, but
  anything that writes those rows waits, including customer and supplier edits and any sign-in step that updates the
  user row;
- `SHARE ROW EXCLUSIVE` on `customer_invoices`, `customer_credit_notes`, `customer_receipts`, `supplier_invoices`,
  `supplier_debit_notes`, `pos_sales` and `pos_returns` (`CREATE TRIGGER`) and `SHARE` on `pos_sales` (a new index): no
  document can be posted and no till sale completed meanwhile.

It gives up after 30 seconds of waiting for a lock (`lock_timeout`) instead of queueing behind a long transaction, so run
it with the API stopped (as `Update-ErpServer.ps1` does) and the tills closed. An instance left running during the
upgrade is safe: a document it commits is either backfilled or captured by the new trigger. The workspace audit trail
records `DOCUMENT_SNAPSHOTS_BACKFILLED` with the counts per document type.

A persistent local server can keep accepting supported operations without public internet, provided LAN, power, browser assets, local authentication and database remain available. Browser-only disconnection from that local server is **not supported for writes**. Cloud synchronization, version negotiation, partition ownership/transfer and reconciliation are later milestones. Never mark local outbox rows acknowledged unless a future real recipient commits them.

## Supply-chain security (MB-14d)

Built 17 December 2026 (branch `phase14-ci-supply-chain`). The checks run on GitHub and have not run there yet: the first run after the owner's push is the proof (see `docs/VERIFICATION.md`). Nothing here changes the application or a normal local build.

### What CI checks

| Workflow (file) | Check names | Runs on | What it gates |
|---|---|---|---|
| Verify manufacturing foundation (`verify.yml`) | `verify` | every push and pull request | web typecheck, formatting, tests and build; Spotless; the whole API suite. Uses `npm ci` and `./mvnw` |
| CodeQL (`codeql.yml`) | `CodeQL (java-kotlin)`, `CodeQL (javascript-typescript)` | push to `main`, pull requests to `main`, Mondays 03:41 UTC | static analysis, `security-extended` queries; results appear under Security → Code scanning. Needs code scanning: free on a public repository, GitHub Code Security on a private one |
| Secret scan (`secret-scan.yml`) | `Secret scan (gitleaks)` | every push and pull request; by hand for the whole history | gitleaks on the new commits with `.gitleaks.toml`; fails if a git-ignored tool folder or secret file is tracked |
| Dependency checks (`dependency-checks.yml`) | `npm audit (production)`, `Dependency review` | pull requests, `main`, Mondays 04:23 UTC (audit only) | high or critical advisories in production npm dependencies; a pull request that adds a dependency with a high or critical advisory |
| SBOM (`sbom.yml`) | `SBOM (CycloneDX)` | `main`, tags `v*`, published releases, pull requests that change dependencies | produces the SBOMs below; fails if a generator breaks |
| Container scan (`container-scan.yml`) | `Trivy (compose-images)`, `Trivy (api)`, `Trivy (web)` | pull requests and `main` that touch images, compose files or lockfiles; Tuesdays 04:17 UTC | CRITICAL vulnerabilities with a fix available in any image of the compose files and in the two images built from `infrastructure/docker` |

Every workflow declares `permissions: contents: read`; only CodeQL adds `security-events: write` (and `actions: read`) at job level. No workflow uses a repository secret, a personal token or a third-party action: only `actions/*` and `github/codeql-action` (pinned to full commit SHAs, release in a trailing comment), and the gitleaks and Trivy binaries downloaded from their GitHub releases with a SHA-256 pinned in the workflow. `verify.yml` keeps its previous action majors, now pinned; Dependabot proposes the newer majors as pull requests that `verify` tests.

**Reproducible inputs.** `npm ci` (fails when `package-lock.json` and `package.json` disagree), the Maven wrapper (downloads Maven and checks it against `.mvn/maven.sha512`), the Spring Boot BOM for Java versions, base images pinned by digest and actions pinned by SHA. This makes the build inputs fixed; it is not a claim that two builds produce bit-identical jars (not verified).

**SBOM per release.** Open Actions → SBOM → the run for the tag or release (or `main`), artifact `sbom-<commit>`. It holds `dexlanka-erp-api.cdx.json` (CycloneDX 1.6 from the Maven profile `sbom`: `./mvnw -f services/erp-api/pom.xml -Psbom -DskipTests package`, written to `services/erp-api/target/`) and `dexlanka-erp-web.cdx.json` (production npm dependencies, `@cyclonedx/cyclonedx-npm`). Artifacts are kept 90 days: attach both files to the release record or the customer's release dossier when a release is cut.

**Dependency scanning choice.** Dependabot (`.github/dependabot.yml`: Maven `/services/erp-api`, npm `/`, GitHub Actions, Dockerfiles, compose files; weekly, Monday 06:00 Colombo, minor and patch updates grouped) plus `npm audit` plus the dependency-review action. OWASP dependency-check was not chosen: without a free NVD API key (a repository secret) its database download is too slow to run on every pull request. Dependency review and Dependabot need the dependency graph: on for a public repository, part of GitHub Code Security for a private one. If it is unavailable, the `Dependency review` job fails with a clear message: then do not make it a required check, and rely on `npm audit`, Trivy and the weekly Dependabot pull requests. Java advisories are covered by Dependabot, CodeQL and the dependency review; there is no Maven audit in CI.

**Secret scanning.** `.gitleaks.toml` keeps every default gitleaks rule, adds a rule for OpenRouter keys (`sk-or-v1-…`) and allow-lists only known fixtures, each with a comment: the published demo and test `MFA_ENCRYPTION_KEY` values, the dev licence tool's PEM header strings, the (empty) vendor public-key file, and the entropy-based `generic-api-key` rule inside test sources only (provider rules still apply there). When a scan flags a fixture, add an entry with a comment in the same pull request; when it flags anything else, treat it as a leak: remove it, rotate it (see *Secret rotation* below) and note it in the audit log, because git history keeps it. Pull requests and pushes scan only the new commits; the first full-history scan is Actions → Secret scan → Run workflow (leave *full history* on): triage its findings once with `.gitleaksignore` fingerprints for old fixtures. The repository's private local folders (`.claude/`, `.mcp.json`, `CLAUDE*.md`, `.local/`, `dev-licensing/`, `graphify-out/`, `.code-review-graph/`, `.token-savior-*`, `.rtk/`) stay in `.gitignore` and `.dockerignore`, and the secret-scan workflow fails if any of them (or a `.env`, `*.dump`, `*.enc`, `*.age` file) becomes tracked.

**Optional pre-commit hook** (not installed automatically): install gitleaks 8.19 or newer, then from the repository root `cp scripts/pre-commit-secret-scan.sh "$(git rev-parse --git-path hooks)/pre-commit"` (on macOS or Linux also `chmod +x` the copy). It scans the staged changes with the same `.gitleaks.toml`, warns and allows the commit when gitleaks is missing, and `git commit --no-verify` skips it; CI is the backstop.

**Container images.** Every image is pinned as `name:tag@sha256:<index digest>` in `compose.yaml` (`postgres:17`, `caddy:2-alpine`), `compose.hosted.yaml` (`postgres:17`) and both Dockerfiles (`maven`, `eclipse-temurin`, `node`, `nginx-unprivileged`), so a rebuilt tag cannot change what is deployed unreviewed. Dependabot keeps the tag and digest current through weekly pull requests; test each on staging first (a PostgreSQL image bump is a patch release of major 17, never a major upgrade). To refresh a digest by hand: `docker buildx imagetools inspect postgres:17` and copy the `Digest:` line. The Trivy job fails on CRITICAL findings that have a fix; it prints HIGH and unfixed findings without failing, because the only remedy for those is another base image. To accept a CRITICAL finding temporarily, add its id to a `.trivyignore` file with a reason and an expiry date in a comment, in the same reviewed pull request. If Docker Hub rate-limits the job, re-run it.

**Keeping the pins current.** Dependabot updates actions, Maven, npm and images. Two pins it cannot see are the gitleaks and Trivy versions with their SHA-256 values in `secret-scan.yml` and `container-scan.yml`: review them quarterly (new release, new checksum from its `*_checksums.txt`).

### Protected `main` and GitHub settings (the owner applies these)

An agent cannot change GitHub settings. Apply the following in **Settings → Rules → Rulesets → New branch ruleset** (a ruleset replaces classic branch protection; use either, not both). Check names must match the table above exactly, and a check can be selected only after it has run once, so push and open a pull request first.

| Setting | Value |
|---|---|
| Ruleset name, enforcement, target | `protect-main`, **Active**, default branch (`main`) |
| Restrict deletions | on |
| Block force pushes | on |
| Require linear history | **off**: the merge procedure uses merge commits (`--no-ff`) to keep migration slot order visible |
| Require a pull request before merging | on |
| Required approvals | 1 (see the note on a single owner below) |
| Dismiss stale approvals when new commits are pushed | on |
| Require approval of the most recent reviewable push | on |
| Require conversation resolution | on |
| Require review from Code Owners | off for now; plan section 20 rule 6 (independent reviewer for security and financial changes) is a process rule until a `CODEOWNERS` file names reviewers for `platform/`, `accounting/`, `payables/`, `receivables/`, `pos/` |
| Allowed merge methods | merge commit and rebase; squash off (it hides the per-agent history and slot order) |
| Require status checks to pass, and branches up to date before merging | on / on. Required: `verify`, `CodeQL (java-kotlin)`, `CodeQL (javascript-typescript)`, `Secret scan (gitleaks)`, `npm audit (production)`, `Dependency review` (only when the dependency graph is available). **Not required**: `SBOM (CycloneDX)` and `Trivy (…)`, whose path filters skip them on unrelated pull requests; a required check that is skipped never reports and blocks the merge |
| Require code scanning results | CodeQL, security alerts **High or higher**, alerts **Errors** |
| Require signed commits | **off** today: agent sessions cannot sign. GitHub signs merge commits created in its web interface (shown *Verified*), so merging pull requests in the web interface gives verified `main` history. Revisit when every committer can sign |
| Bypass list | the repository owner only, mode **For pull requests only**; no agent or bot account |

Also set: a second ruleset for tags `v*` (restrict creation, updates and deletion to the owner, so a release tag and its SBOM cannot be moved); **Settings → Actions → General**: allow actions created by GitHub only, require actions to be pinned to a full-length commit SHA, default workflow permissions *Read repository contents*, do not allow Actions to create or approve pull requests, require approval for all outside collaborators; **Settings → Code security**: dependency graph, Dependabot alerts and security updates on, secret scanning and push protection on (if available), leave code scanning on *Advanced* (the `CodeQL` workflow; do not also enable the default setup). Require two-step sign-in for every account with access, use passkeys or security keys, and no classic personal access tokens.

**One owner, several agents (D24).** Today `AGENTS.md` says to push a migration slot reservation to `main` immediately. With a protected `main` that stops working, so the recommended resolution of D24 is: the reservation is a small pull request that changes only the claim rows (`AGENTS.md`, the slot table in `services/erp-api/README.md`, plan section 20), labelled `slot-reservation`, and the owner (or the lead session acting as the owner's account) merges it at once using the bypass for pull requests, without waiting for `verify`. Nobody pushes to `main` directly. D24 is still only a recommendation: activate the ruleset after the owner accepts D24 and the lead has changed `AGENTS.md` to the pull-request reservation in the same change; until then the existing push rule stands. **A single human owner:** GitHub never lets an author approve their own pull request, and all agent accounts may share one login. With one required approval, an independent approver is needed: a second GitHub account (for example the reviewer account used for plan rule 6). If none exists, set required approvals to 0 and keep the required checks, and record that the independent review required by plan rule 6 is then a process control, not a technical one.

### Restricted deployment credentials

- CI holds **no deployment credential**: workflows are read-only and nothing deploys from GitHub today. MB-14b's deploy procedure ([DEPLOY_ROLLBACK.md](../operations/DEPLOY_ROLLBACK.md)) is run by a person on the host; keep CI without deployment credentials until a deploy job is reviewed and added.
- When a deploy job is added: use GitHub **Environments** `staging` and `production` (required reviewer = the owner, deployment branches `main` and `v*` tags only, secrets scoped to the environment), and prefer **OIDC** to the cloud provider (short-lived tokens, no stored key). Where a key is unavoidable, one key per environment and per purpose: a registry token that can only push images (CI) and another that can only pull (hosts); an SSH deploy key per host with a dedicated unprivileged `deploy` user (forced command or restricted `sudo` for `docker compose up -d` only); never a database owner or superuser credential outside the migration step.
- No personal access tokens or personal SSH keys in CI or on servers. No credential is shared between staging and production, between the demo and a private workspace, or between customers.
- Secrets live in the host's secret manager or an ignored `.env` readable only by the service account (Windows: `keys\` ACLs as in *Layout*); never in tickets, chat, screenshots, `compose` files or the repository.
- Break-glass: one sealed set of production credentials with the owner; every use is recorded and followed by rotation of what was used.
- Windows servers: services run as virtual accounts (`NT SERVICE\dexlanka-api`, `NT SERVICE\dexlanka-postgresql`), never LocalSystem or an administrator; operators use named accounts.

### Secret rotation

**Inventory and schedule.** Rotate on the schedule, and at once when the secret was exposed, a person with access to it leaves, a laptop or backup drive is lost, or the secret scan flags it.

| Secret | Where it lives | Interval | Restart needed |
|---|---|---|---|
| Database runtime password (`dexlanka_app`; Docker secret `database_runtime_password`, hosted demo `demo_database_runtime_password` for `dexlanka_demo_app`) | Windows `keys\api\spring.datasource.password` and PostgreSQL; Docker secret file (`secrets/`) | 180 days | API |
| Database migration/owner password (`dexlanka_owner`; Docker secret `database_migration_password`, hosted demo `demo_database_migration_password` for `dexlanka_demo_owner`) | Windows `keys\db\owner.password`; used by migration, upgrade and restore scripts only; Docker secret file, read only by the `migrate` services | 180 days | none (next upgrade or `migrate` run reads it) |
| Database backup role password (`dexlanka_backup`), PostgreSQL superuser | Windows `keys\db\backup.password`, `keys\db\postgres.password`; Docker secret `database_superuser_password` (`demo_database_superuser_password`), used only when a volume is created | 180 days | none |
| SMTP credentials | none exists in the code yet; e-mail delivery arrives with MB-20a. From then: the mail setting in the secret store | 90 days | API |
| Provider keys (payment, SMS, e-invoicing, card terminal; none built yet) | the secret store, one key per provider and environment | the provider's limit, at most 180 days | API |
| `OPENROUTER_API_KEY` | Docker secret file `openrouter_api_key` (MB-14a); Windows `keys\api\app.assistant.openrouter-api-key` | 90 days | API |
| `MFA_ENCRYPTION_KEY` (and the demo's) | Docker secret files `mfa_encryption_key`, `demo_mfa_encryption_key` (MB-14a); Windows `keys\api\app.mfa.encryption-key`; a copy offline with the backup key | no calendar: only on exposure or when a key holder leaves (see below) | API |
| Licence signing key (vendor Ed25519 private key) | offline in the vendor's custody; only the public key is in `vendor-keys.json` | 2 years, or on exposure | a release |
| Backup encryption key (Windows RSA-4096 pair; Docker age identity) | private key on two USB drives offline, public key on the server | yearly, or when a custodian changes | none |
| Bootstrap and platform operator passwords | Docker secret files `bootstrap_password`, `platform_operator_password` (MB-14a), read on a start with no tenant (no operator) only; afterwards the people's own passwords with two-step sign-in | after the first sign-in replace the files with unused random values (`rm` the file, re-run `scripts/init-secrets.sh`); operator password 180 days | none |

For each rotation: announce a window, take a fresh backup first (`Backup-ErpDatabase.ps1 -Label manual` or `scripts/backup.sh`), do the steps, run the **Verify** checks, record date, operator, secret name (never the value) and result in the operations log, and keep the old value until verification passes (that is the rollback).

**Database passwords (runtime and migration roles).**
1. Generate a new random password (32 bytes, `openssl rand -base64 32` or the Windows script's generator). Never type it on a command line that is logged.
2. Windows: delete the password file to rotate (`keys\db\owner.password` for the migration role, `keys\api\spring.datasource.password` for the runtime role, `keys\db\backup.password` for the backup role), run `Install-ErpLayout.ps1` (it generates the missing secret and re-applies the access lists), then `Initialize-ErpPostgres.ps1 -ConfigFile <file>`: it re-applies `sql\roles.sql`, which sets each role's password from its file as a SCRAM verifier handed to `psql` through the environment, so no plain password reaches a log or a command line. The superuser password in `keys\db\postgres.password` is used only by `initdb`: change it in `psql` (`\password postgres`) and then replace the file. Docker (MB-1b): the secret files are applied to the roles only when the volume is created (or when `10-dexlanka-roles.sh` is re-run), so changing a file alone does not change a role: run `docker compose exec db psql -U <superuser> -c '\password <role>'` (`dexlanka_app`, `dexlanka_owner`, or the superuser itself; hosted demo: `demo-db` with the `dexlanka_demo_*` roles), which sends only a SCRAM verifier, then write the same value into its file in `secrets/` (`database_runtime_password`, `database_migration_password`, `database_superuser_password`; hosted demo `demo_database_*`) and recreate the API container for the runtime role. See *Database roles and the migrate step (MB-1b)*.
3. Restart the API (it reads the password at start; Docker: `docker compose up -d api`, which also re-runs the idempotent `migrate` step). A migration-role change needs no restart: the next upgrade or `migrate` run reads it. From the moment the role has the new password, new connections made with the old one fail, so the outage is the gap until the API restart finishes: do both back to back (open connections keep running until recycled).
4. **Verify**: `GET /api/health` is UP; sign in; read a report; `Backup-ErpDatabase.ps1 -Label manual` succeeds (backup role); for the owner role run `flyway validate` through the next upgrade or a staging migration; the old password is refused (`psql` with the old value fails).
5. **Rollback**: while the old value is still held, `ALTER ROLE … PASSWORD '<old>'`, restore the old secret file or variable, restart the API. If the API cannot connect after a restore from backup, the clean cluster's passwords from `Install-ErpLayout.ps1` apply (passwords are not part of the backup).

**SMTP and provider keys (from MB-20a and the provider phases).** Issue a second credential at the provider where it allows two live keys (most do), put it in the secret store, restart the API, send a test message or a provider test call (sandbox first), then revoke the old credential. Verify: a delivered test e-mail or a successful provider ping; the audit log shows no failed deliveries. Rollback: re-enable the old credential (do not revoke before verification) and restore the old secret. Where a provider allows only one live key, rotate in a quiet window and queue outgoing messages during the restart.

**OpenRouter key (`OPENROUTER_API_KEY`).** Create a new key in the OpenRouter dashboard with a spend limit of zero or a small cap (only free models are used). Set it (Compose: write it into `secrets/openrouter_api_key` as in *Writing a secret file by hand*, then `docker compose up -d --force-recreate api`; Windows: the protected `keys\api\app.assistant.openrouter-api-key` file, then restart the API service). Verify: Ask ERP answers a help question that needs a model explanation (local answers work with no key, so test one that does not); the OpenRouter dashboard shows the request on the new key. Then delete the old key. Rollback: keep the old key until the verification passes; restoring it is a variable change and a restart. A leaked key costs at most its spend cap and exposes no ERP data (live facts reach OpenRouter only for tenants listed in `APP_ASSISTANT_LIVE_TENANTS`).

**`MFA_ENCRYPTION_KEY`.** This key encrypts the authenticator secrets (`users.mfa_secret`, `platform_operators.mfa_secret`). **Rotation is not supported yet**: there is no key id and no re-encryption job, so replacing the key makes every stored secret unreadable. Do not rotate it on a calendar. When it must change (exposure, or a key holder with access leaves): (1) take a backup and announce that every person with two-step sign-in must enrol again; (2) generate the new key (`openssl rand -base64 32`), store it with the backup keys; (3) with the API stopped, clear every stored secret under change control (for each of the two tables: `UPDATE <table> SET mfa_secret=NULL, mfa_enabled_at=NULL, mfa_last_step=NULL` and `DELETE FROM mfa_recovery_codes`, plus `session_version=session_version+1` on `users`, as in *Users and passwords*; confirm column names in `docs/database/MODEL.md` first); (4) start the API with the new key; (5) each administrator and operator enrols again at sign-in and stores new recovery codes. **Verify**: an administrator and an operator complete two-step sign-in with a new authenticator; no user can sign in with an old authenticator code. **Rollback**: restore the pre-change backup together with the old key (the key is not in the database backup). A key-id based dual-key read and background re-encryption would remove the forced re-enrolment; it is not built and needs its own subphase.

**Licence signing keys (vendor).** Generate the new Ed25519 pair offline on a clean machine (the dev tool is for development only; no private key is ever in the repository). Add the public half to `services/erp-api/src/main/resources/licensing/vendor-keys.json` under a **new** `keyId` and ship it in a release, keeping the old key while licences signed with it exist. Re-issue each active licence with the new key (Administration → Licence → Replace licence), then retire the old key from the next release after the last old licence has been replaced or expired. **Verify**: a licence signed with the new key installs on a staging copy of a customer's installation and shows ACTIVE; a licence signed with an unknown `keyId` is refused (`LICENCE_UNTRUSTED_KEY`). **Rollback**: the old public key is still trusted, so licences signed with it keep working; keep the old private key sealed until retirement.

**Backup encryption keys.** Windows: `New-ErpBackupKey.ps1 -OutputDirectory <USB drive> -InstallPublicKey` creates a new RSA-4096 pair and installs the public key; only new backups use it. Docker: create a new age recovery key pair and set the new `BACKUP_RECIPIENT`. Store the new private key on two drives in two places and the passphrase separately (see *Key custody*). **Verify**: run a backup, then a restore drill (`Restore-ErpDatabase.ps1 -Drill`, or `scripts/restore-recovery.sh`) with the **new** private key and confirm it reports success. **Rollback**: set the old public key again; keep every old private key until the last backup made with it has left retention and offsite storage.

**Rotation drill (target: no downtime).** Run it on staging each half-year, after any change to how secrets are loaded, and before the first production launch.
1. Preconditions: staging mirrors production topology; a recent verified backup; a synthetic probe (one request per second to `/api/health` and a read endpoint) running and logging status and latency; the rotation record template ready.
2. Rotate in this order, one secret at a time, running that secret's **Verify** step each time: OpenRouter key, runtime database password, owner database password, backup role password, backup encryption key (with a restore drill), and a licence key (on a copy of a staging licence). `MFA_ENCRYPTION_KEY` is drilled only on a disposable staging copy because it forces re-enrolment.
3. For the API-restart secrets, the no-downtime procedure needs two API instances behind the gateway: start the new instance with the new secret, wait for `/api/health`, move traffic, stop the old instance, so the probe sees no failed request. With the single-instance topology of today, the same drill records the restart gap instead (the probe's longest run of failures); the plan's acceptance ("a secret rotation drill completes without downtime") is met only on the two-instance topology planned in MB-14a and MB-14b.
4. Pass criteria: the probe shows zero failed requests on the two-instance topology (or a recorded gap under the agreed limit on a single instance); every Verify step passed; old credentials are refused; no secret value appears in logs, the audit trail or the shell history; the record is complete.
5. Record the drill (date, topology, gap measured, findings, follow-ups) in `docs/VERIFICATION.md` and file each finding as a plan item.

## Platform operator bootstrap (V42)

Set `PLATFORM_OPERATOR_EMAIL` and `PLATFORM_OPERATOR_PASSWORD` together in the private API
environment to create the first platform operator (Docker since MB-14a: the email in `.env`, the
password the secret file `platform_operator_password` from `scripts/init-secrets.sh --hosted`;
after the first sign-in replace the file with an unused random value instead of removing it). Use a dedicated email address and a unique
password of at least 16 characters and at most 72 UTF-8 bytes. Startup uses these settings once
and can run without them. Remove both variables from the startup environment after confirming
the operator can sign in and has stored the recovery codes securely. The operator must enroll
an authenticator and use two-step sign-in. Keep the existing workspace administrator bootstrap
settings for the initial tenant. An operator cannot use a tenant address.

### First-administrator activation links (V97)

The console never shows a password. Provisioning a workspace, or **Issue new activation link** on a workspace whose
administrator has not set a password yet, shows a single-use activation link once (it is not stored and cannot be
shown again; issue a new one instead). Hand-over:

- Send the link to the customer's administrator through a channel separate from anything else you send them, for
  example a phone message when the welcome note goes by e-mail. Do not paste it into tickets, chats or shared notes.
- It expires 24 hours after it is issued and works once. Issuing a new link stops the earlier one at once, so issue a
  new link whenever one may have reached the wrong person, has expired or was lost; give a reason, which is audited.
- The administrator opens the link, chooses a password of 16 to 128 characters and at most 72 UTF-8 bytes (a
  passphrase with accented or non-Latin letters reaches 72 bytes sooner than 72 characters; a longer one is refused
  with a message) and then signs in with their e-mail address; administrators of real workspaces set up two-step
  sign-in at that first sign-in. After that the console can no longer issue links for the account: a forgotten
  password is reset by another administrator of the workspace.
- Suspending a workspace revokes its open activation links in the same step, and the suspension entry in the audit
  says how many; a link does not work again after reactivation, so issue a new one then.
- The link's token sits after `#` in the address, so it never reaches the web server's or proxy's access logs. Only a
  hash is kept in the database. Issuing a link and its use are in the platform audit, the workspace's audit trail and
  its **Sign-in activity** (`ACTIVATION_ISSUED`, `ACTIVATION_SUCCEEDED`). A refused attempt is **not** in the platform
  audit: it is a security event (`ACTIVATION_FAILED`, the reason in its detail), the same table as Sign-in activity.
  When the link belongs to a workspace's administrator (used, expired, replaced, or the account no longer eligible) the
  workspace's administrators see it under **Sign-in activity**. A link that matches no account (unknown or malformed)
  and an address block (`ACTIVATION_BLOCKED`) belong to no workspace, so no console lists them: they are in the
  `security_events` table and the API log.
- Limits against guessing, both per client address (the address behind a trusted proxy, `TRUSTED_PROXIES`):
  - **Ten invalid links within 15 minutes** (`ACTIVATION_MAX_FAILURES`, `ACTIVATION_WINDOW_MINUTES`; defaults 10 and
    15) block the address. The window slides: the block ends when the oldest of those failures is 15 minutes old, so
    it lasts up to 15 minutes, not a fixed 15 minutes from the last attempt. While an address is blocked, a link that
    is unknown, expired, used or revoked is answered with 429 and `Retry-After` and nothing is recorded; a link that
    is valid and eligible still works, so one person behind a shared or forged address cannot keep the real
    administrator from activating. The block is recorded once, as `ACTIVATION_BLOCKED`, when the address reaches the
    limit, not for each refused request. Failures are kept in the database (`activation_attempts`), so the limit
    holds across restarts and several API processes; rows older than the window are deleted whenever a new failure is
    recorded, and an address holds at most the limit's number of rows.
  - **30 requests a minute** (`ACTIVATION_MAX_REQUESTS_PER_MINUTE`, default 30; per API process, in memory) to the
    two activation routes together, valid links included. Over it the request is answered with 429 and `Retry-After`
    before anything is read or written, so a flood cannot grow the security events. Waiting a minute is enough.
- E-mail delivery of the link straight to the administrator, so that the operator never sees it, comes with MB-20a.

Workspaces provisioned before V97 whose administrator has not yet replaced the temporary password keep it until they do;
issuing an activation link for such an administrator ends that password and their sessions.

### Exactly one platform operator (V114)

DexLanka is the only platform operator, so the database holds exactly one operator account: a unique index over a
constant (`platform_operators_exactly_one`) refuses a second row whoever inserts it, the API's own database role
included, and a trigger refuses deleting the operator or retiring it to make room for another. No API route creates,
deletes or replaces the operator, and the bootstrap above runs only on a database that has none: a different
`PLATFORM_OPERATOR_EMAIL` on a database that already has its operator is ignored with a warning. To hand the account
to another person, or after a compromise, use the break-glass recovery below with a new e-mail address.

Migration V114 checks this before it adds the index. A database with **more than one active** operator stops the
migration with a message that lists them; decide which account stays, deactivate the others (the message shows the
`UPDATE`), and run the migrate step again. Inactive extra accounts are retired by the migration itself and recorded in
the platform audit (`OPERATOR_RETIRED`). V114 sets `lock_timeout` to 30 seconds: on a busy database a lock wait fails
the migration instead of queuing behind long transactions, and the migrate step can simply be run again.

### Platform operator break-glass recovery (V114)

For a lost password, a lost phone with no recovery codes left, or a compromised operator account. It runs only as a
separate command on the server; no web request can start it.

```sh
scripts/operator-recovery.sh                                   # reset the operator, same e-mail address
scripts/operator-recovery.sh --email new.person@dexlanka.com --name "New Person"   # hand the account over
```

The script runs a one-off API container (`docker compose run --rm --no-deps api`) with
`--app.operator.recovery.enabled=true`, bound to `127.0.0.1` on a random port inside that container, which nothing
reaches. It then:

- ends every operator session, makes the password unusable, turns two-step sign-in off and deletes the recovery codes;
- clears the operator's sign-in delays;
- issues **one** activation link, valid for **30 minutes** (only its hash is stored), printed on the terminal;
  the link never goes through the application's logger, and the script gives the one-off container Docker's `none`
  log driver (`infrastructure/docker/compose.recovery.yaml`, added after the deployment's own compose files), so the
  output is not kept in Docker's json-file logs (security review, 22 December 2026: before that fix the printed link
  also reached `docker logs`; if a recovery ran before it, the link has long expired, but rotate the container logs of
  that run if they are kept);
- records `OPERATOR_RECOVERED` in the platform audit with before and after values, and exits.

Open the link on the operator's own device (`https://<operator host>/activate#token=...`), set a new password, sign
in, set up two-step sign-in again and store the new recovery codes. The use of the link is audited as
`OPERATOR_ACTIVATED`. On a Windows server or a plain Java install, run the same with
`java -jar app.jar --spring.config.import=... --app.operator.recovery.enabled=true --server.address=127.0.0.1
--server.port=0` (the command refuses to run on any address other than loopback) from an interactive terminal, and do
not redirect its output to a file or a log collector (a service manager that captures standard output, such as a
Windows service wrapper or `systemd`, would keep the link). To keep the link off the terminal too, add
`--app.operator.recovery.link-file=<new file>`: the link is then written only to that file, created new and readable by
its owner alone, and the terminal shows the file's path; delete the file once the link is used. Whoever can run commands on the
server can do this, which is why host access is limited to named people (see "Network layout and firewall").

### Operator console hardening (V114)

- **Sessions.** An operator session ends after 15 minutes without a request and 8 hours after sign-in, whatever
  happens in between. Finishing a sign-in (the code step or the two-step set-up) ends the operator's other session, so
  a stolen session cookie stops working at the next real sign-in. The console shows the previous sign-in's time and
  address: an unknown one is a reason to run the recovery above.
- **Step-up.** Provisioning, plan and module changes, suspension and reactivation, every client-administrator action
  and new recovery codes need the password and an authenticator code again if the last confirmation is older than five
  minutes. A stolen session alone cannot change anything.
- **Sign-in delays, never a lock.** The operator's name is never locked, so a stranger cannot lock DexLanka out.
  Wrong operator passwords are counted per client address over 24 hours: after 3 the address waits 1 minute, then 2,
  4, 8 ... up to 60 minutes (`OPERATOR_SIGN_IN_*` settings in `application.yml`); IPv6 addresses are counted per
  `/64`, so rotating addresses inside one network does not reset the count. If more than 30 wrong operator passwords
  arrive in an hour from all addresses together, every address waits until the hour's failures are back under 30,
  except the addresses in `OPERATOR_ALLOWED_NETWORKS` and those of the operator's last two completed sign-ins within
  30 days: from there the operator can still sign in during an attack (set `OPERATOR_ALLOWED_NETWORKS` so this always
  holds; otherwise a sign-in from a new address may have to wait up to an hour, and the break-glass recovery stays
  available). The start of an address's wait, and of a global wait (at most one entry an hour), is in the platform
  audit (`OPERATOR_SIGN_IN_DELAYED`); every wrong password is a security event. A recovery code at the code step is
  accepted even while authenticator codes are refused for too many wrong tries.
- **Per-process limits (risk R13).** The 10-a-minute sign-in limit per address and the password and code attempt
  limits are kept in memory by each API process and start again at zero after a restart; with two API processes each
  counts on its own. The workspace lockout and the operator's address delays are in the database and hold across both.
  Run one API process until MB-14's shared store exists.
- **Startup warning.** Outside the demo profiles the API logs a `SECURITY:` warning at startup while
  `OPERATOR_ALLOWED_NETWORKS` is empty (the console then answers from any address). It still starts.
- **Host and networks.** Set `OPERATOR_HOST` (for example `ops.example.com`) and `OPERATOR_ALLOWED_NETWORKS` (office
  or VPN addresses, CIDR) to answer the console and the operator's sign-in only there; see
  `docs/deployment/ENVIRONMENTS.md`, "Operator console". Both are empty (off) by default.
- **Tamper-evident platform audit.** Each platform audit row stores a SHA-256 hash over its content and the previous
  row's hash; the database refuses changing, deleting or truncating rows. **Verify audit chain** in the console (`GET
  /api/operator/audit/verify`) recomputes the chain and names the first row that does not fit. Someone with the
  database superuser can still rewrite the whole chain consistently. Weekly routine, with the backup check: run the
  verify, write the head (`head.chainNo` and `head.hash`) somewhere outside the server (the owner's password manager
  or the off-site backup log), and check the head written down the previous week with
  `GET /api/operator/audit/verify?anchorChainNo=<number>&anchorHash=<hash>`: `anchor.matches` must be `true` and
  `intact` `true`. A rewritten chain cannot reproduce a hash recorded before the rewrite.
- **Client administrators.** The console lists a workspace's administrators (metadata only) and can add one, disable
  or enable a login, force a password reset, turn off two-step sign-in, clear a sign-in lock and issue a new activation
  link. It never sets or shows a password and cannot sign in as a client: a new administrator, or one whose password
  was reset, sets their own password with a single-use link handed over as above. Each action is in the platform audit
  and the workspace's own audit trail, shown there as done by "(service provider)", and for 7 days in the attention
  list of every administrator of that workspace (*Your service provider changed administrator logins*). Accepted risk
  until e-mail delivery (MB-20a): the operator sees the links it hands over and could use one first; the notice to the
  client's administrators, the audit trail and the owner's own failed sign-in after a reset make that visible. Once
  MB-20a exists, links go to the administrator's mailbox only.

## Industry starter packages: adding or updating a version (V83)

Package files ship inside the API (`services/erp-api/src/main/resources/industry-packages/`) and are read-only at
run time. A published version is never edited: workspaces record the SHA-256 of the file they applied, and a
changed file would make the history misleading.

1. Copy the latest file of the package to a new file named after the new semantic version, for example
   `plastics-packaging/1.1.0.json` → `1.2.0.json`. Set `"version"` to the same value; the `code` must match the folder.
2. Add or change entries. Every code starts with the package's `codePrefix` (`PKG-PL-`, `PKG-FB-`); item, BOM,
   routing, quality-plan and maintenance-plan references must point to entries of the same file; accounts go only
   under existing classes (`ASSETS`, `LIABILITIES`, `EQUITY`, `INCOME`, `EXPENSES` …), never under system accounts or
   other package accounts. Keep the content generic and fictional: no brand or supplier names and no regulatory
   claims. Food quality checks keep the "starter checks to be reviewed by your food-safety lead — not a certified
   HACCP plan" wording.
3. Add the version to `industry-packages/index.json` (`{"code": "...", "versions": ["1.0.0", "1.1.0", "1.2.0"]}`).
   A new package gets its own folder and index entry.
4. Run `node scripts/maven.mjs -f services/erp-api/pom.xml test -Dtest=PackageFormatTest`. The same strict check runs
   at API startup: an unknown field, a bad reference, a wrong prefix or a mismatched file name stops the API with a
   message that names the file and the field, so a broken package can never reach a workspace.
5. Release the API as usual. Administrators see *Newer version available* on the card; applying the new version adds
   only what is missing and never changes or deletes records created earlier or edited since.

To withdraw a version, remove it from `index.json` in a release (keep the file in version control); its applied
history stays in each workspace.
