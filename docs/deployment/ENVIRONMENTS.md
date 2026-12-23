# Environments (MB-14a)

DexLanka Manufacturing Pro runs in five environments from one codebase. This page says what each one is for, which data
it may hold, how it is configured, where its secrets come from, who may use it and how it is backed up. Operations
details (networks, firewall, monitoring, log shipping, secret files) are in [OPERATIONS.md](OPERATIONS.md).

The hosting provider and budget are **open (plan decision D9)**, so everything here is provider-neutral: one Linux host
(or VM) per environment running Docker Compose, a DNS name per origin, and a firewall in front. When D9 is decided, map
each row to the provider's equivalent (a VM, a firewall or security group, a secret manager, object storage for
backups) without changing the rules below.

Status: written 21 December 2026 with the infrastructure files. **No Docker run has proved it yet** (no Docker on the
authoring host). The first staging host is the proof; record it in `docs/VERIFICATION.md`.

## Matrix

| | Local | Test | Staging | Demo | Production |
|---|---|---|---|---|---|
| **Purpose** | development on a developer's machine | automated checks: unit and integration tests, CI | rehearse every release, migration, restore and secret rotation exactly as production will run it | the public sample workspace for prospects (V96) | real customers' work |
| **Runs as** | `npm start` (API, web dev server, embedded PostgreSQL in `.local/postgres`) | `./mvnw test` and `npm test`, locally and in GitHub Actions (`verify.yml`); embedded PostgreSQL per run | `compose.yaml` + `compose.staging.yaml` | the `demo-*` services of `compose.hosted.yaml` | `compose.yaml` (single customer or on-premises) or `compose.yaml` + `compose.hosted.yaml` (hosted SaaS); Windows servers use the V35 scripts |
| **Spring profile** | `demo` | the test configuration (`TestDatabase`, runtime role) | `staging`, `APP_DEMO=false` (pinned in the overlay) | `hosted-demo` | none (the secure defaults of `application.yml`) |
| **Logs** | console text | console text | JSON (`APP_LOG_FORMAT=json`, pinned) | JSON | JSON (default; `APP_LOG_FORMAT=text` only for a local support session) |
| **Data** | demo seed only | fixtures created and dropped by each test | synthetic data, or an anonymised copy of production (below); never real customer data | sample records, re-seeded at every start; the API refuses to start on a database with private tenants or operator accounts | real customer data |
| **Secrets** | none real: the demo profile's published development key; no customer credential ever | published test fixtures only (allow-listed in `.gitleaks.toml`); CI holds no secret | own folder `./secrets/staging` (`STAGING_SECRETS_DIR`), created by `scripts/init-secrets.sh --dir ./secrets/staging --hosted`; never a copy of a production value | the `demo_*` secret files, separate from the private service's | `./secrets` (or `DATABASE_SECRETS_DIR`) on the host, created by `scripts/init-secrets.sh`, master copies in the owner's secret manager |
| **Access** | the developer | developers, CI | the owner, named operators and the release engineer; reached only from the operators' addresses or VPN | anyone (read-only sample personas); operators administer the host | customers' own users (two-step sign-in for administrators); the owner and named operators on the host; agents never |
| **Backup and restore** | none: disposable (`.local/` is never backed up or shared) | none | daily encrypted backup, kept 7 days; a restore drill on every release candidate and before each production migration that needs a maintenance window | configuration only: the data is re-seeded, so a lost volume is recreated, not restored | daily encrypted backup (`scripts/backup.sh`) copied off the host, retention agreed with the customer; restore drill at least every 90 days; WAL archiving and point-in-time recovery arrive with MB-31a |
| **URL pattern** | `http://localhost:5173` (loopback only) | none | `https://staging.<domain>` (`STAGING_DOMAIN` in `.env.staging`) | `https://demo.<domain>` (`DEMO_DOMAIN`) | `https://app.<domain>` (`DOMAIN`) or the customer's own hostname |

`<domain>` is the operator's DNS domain. Each origin is a separate DNS name with its own certificate; staging and demo
never share a hostname, cookie scope or certificate with production.

## Data rules

1. **No real customer data outside production.** Local, test, demo and staging hold synthetic data. The only exception
   is staging with an **anonymised** copy, made as described below. A production backup is restored only into
   production or into an isolated recovery database on the production host (the restore rehearsal), never onto a
   staging, demo or developer machine.
2. **The demo is sample data only.** It is re-seeded at start and its API refuses a database that contains private
   tenants or platform operator accounts (V96). Never point the demo at a copy of anything.
3. **Logs are data.** Production logs carry user ids, tenant ids and client addresses: keep them in production's log
   store with production's access rules, and do not paste them into tickets or chats without removing those fields.
4. **Agents and developers** never connect to production or receive production data, logs or secrets.

### Making an anonymised staging copy

Use this only when synthetic data cannot reproduce a problem (volume, a migration's run time on real sizes). The
owner approves each copy and records it in the operations log.

1. On the **production host**, restore last night's backup into an isolated recovery database
   (`scripts/restore-recovery.sh`, OPERATIONS.md *Restore rehearsal*). Nothing leaves the host yet.
2. Run the anonymisation against that recovery database: replace every person's and partner's name, e-mail, phone,
   address, tax and bank identifiers and free-text notes with generated values; clear password hashes (set a known
   staging password), two-step sign-in secrets, recovery codes and sessions; remove uploaded files and logos; null the
   client addresses and user agents in the audit trail; drop rows of tenants that did not consent. Keep quantities,
   amounts, dates and keys, which are what make the copy useful.
3. Check it: search the anonymised database for a sample of real e-mail domains, names and tax numbers taken from
   production; all must be absent. A second person reviews the result.
4. Dump it, encrypt it to the **staging** backup key, copy it to the staging host, restore it there, and drop the
   recovery database on the production host.

**Not built yet:** the anonymisation script itself (a reviewed SQL file per schema version, listing every column that
holds personal data; `docs/database/MODEL.md` is the column inventory). Until it exists, staging uses synthetic data
only. It belongs with MB-31 (restore tooling) or a small follow-up of MB-14a.

## Staging mirrors production

Staging is the production stack with a different name, not a lookalike. `compose.staging.yaml` is an overlay on the
same `compose.yaml`, so these are identical by construction, and must stay so:

- the git commit (staging deploys a candidate first; production deploys the **same** commit, never a rebuild of a
  different one), the Dockerfiles and every pinned base image digest;
- PostgreSQL major version and image, the database role split (superuser on first start only, `migrate` as the schema
  owner, the API as `dexlanka_app`), `pg_hba.conf`, the migrate step and its grants;
- the network layout (only the gateway published; internal frontend, backend and data networks), healthchecks,
  resource limits, log format and log rotation;
- HTTPS through the gateway with a real certificate (no self-signed certificates, no HTTP);
- the backup and restore scripts and the monitoring checks of OPERATIONS.md *Monitoring and alerting*, with alerts
  routed to the same people (marked as staging).

What may and must differ:

| Differs | Why |
|---|---|
| hostname (`STAGING_DOMAIN` in staging's own `.env.staging`) | staging never answers on the production name or shares its certificate; a command that forgets `--env-file .env.staging` stops at the missing `STAGING_DOMAIN` instead of using production's `DOMAIN` |
| every secret (`./secrets/staging`) | a leaked staging secret opens nothing in production |
| data (synthetic or anonymised) | data rule 1 |
| compose project name `dexlanka-staging` | separate volumes and networks even on a shared Docker host |
| Spring profile `staging`, `APP_DEMO=false`, `APP_ASSISTANT_LIVE_TENANTS` empty | no demo behaviour, and no tenant facts sent to the assistant model |
| platform operator account | a staging-only operator |
| host size | may be smaller, but the same CPU architecture and operating system family; performance figures from a smaller host are not production figures |
| inbound access | restricted to the operators' addresses or VPN (OPERATIONS.md *Network layout and firewall*) |

**The staging env file.** `compose.staging.yaml` takes the gateway's hostname from `STAGING_DOMAIN` only
(`${STAGING_DOMAIN:?…}`), a variable production's `.env` never sets. Without `--env-file .env.staging` (or
`COMPOSE_ENV_FILES=.env.staging`) Compose reads `.env`, finds no `STAGING_DOMAIN` and stops before creating anything.
`compose.yaml` itself still requires `DOMAIN`, so `.env.staging` sets both:

```sh
STAGING_DOMAIN=staging.example.com
DOMAIN=${STAGING_DOMAIN}
```

Do not run the public demo (`compose.hosted.yaml`) with staging: the demo is its own environment. To rehearse a hosted
SaaS release, staging still runs the private service with its platform operator, which is what production's client
workspaces use.

## Promotion

1. A change merges to `main` with green checks (CI, `docs/VERIFICATION.md`).
2. The release candidate (a commit or tag) deploys to **staging**: backup, `docker compose ... up --build -d`, the
   migrate step, then the release's acceptance checks and a restore drill when it carries migrations.
3. The **same** commit deploys to **production** in the agreed window. The step-by-step deploy and rollback runbook,
   including a failed migration, is [DEPLOY_ROLLBACK.md](../operations/DEPLOY_ROLLBACK.md) (MB-14b); who does what in
   the hosted service and on-prem is [RESPONSIBILITY_MATRIX.md](../operations/RESPONSIBILITY_MATRIX.md) (MB-14c).
4. The demo follows production (same commit), after production is healthy.

## Operator console (V114)

DexLanka's platform operator console can be fenced off from the client workspaces in two optional ways, set on the
private API (both empty, that is off, by default; `compose.yaml` passes them through):

| Setting | Example | Effect |
|---|---|---|
| `OPERATOR_HOST` (`app.operator.host`) | `ops.example.com` | The console (`/api/operator/**`) and the operator's sign-in answer only on this host name. On it, workspace routes answer 404 and workspace users cannot sign in. A client's address (`app.<domain>`) shows no console at all. |
| `OPERATOR_ALLOWED_NETWORKS` (`app.operator.allowed-networks`) | `203.0.113.0/24,2001:db8::/48` | The console and the operator's sign-in accept only these client addresses (IP or CIDR, comma-separated). The client address is the one the API already uses for sign-in limits and audit (`TRUSTED_PROXIES`), so keep that list exact. |

A console request that fails either check is answered `404 {"message":"Not found"}`, the same as a route that does not
exist; an operator session that arrives on the wrong host or from the wrong address is ended. The operator's sign-in
from outside is answered like a wrong password and is not counted. This is decided from the account the sign-in name
resolves to, so another spelling of the operator's e-mail (upper case, full-width or other Unicode forms) meets the
same check (security review, 22 December 2026).

Outside the demo profiles the API logs a `SECURITY:` warning at every startup while `OPERATOR_ALLOWED_NETWORKS` is
empty; it still starts. Set it in production: addresses inside it are also never held back by the global operator
sign-in delay during a distributed password-guessing attack (`docs/deployment/OPERATIONS.md`, "Operator console
hardening").

To use a host of its own: add a DNS name, set `OPERATOR_HOST` to it, set `OPERATOR_DOMAIN` in `.env` and uncomment the
operator block in `infrastructure/docker/Caddyfile` (or `Caddyfile.hosted`). That block can also refuse other
addresses at the gateway (`remote_ip`), a second wall in front of `OPERATOR_ALLOWED_NETWORKS`. nginx passes the host
name through (`proxy_set_header Host $host`); keep that line. Staging should use the same settings as production with
its own host name, so a release rehearses them.

Before setting `OPERATOR_ALLOWED_NETWORKS`, confirm the operator's office or VPN addresses with
`GET /api/auth/me` (`lastLoginAddress`) while signed in from them: a wrong range locks the console away until the
setting is fixed on the server (no web route can change it).

## Owner to fill in

| Item | Value |
|---|---|
| Hosting provider and region (D9) | _open_ |
| Production hostname(s) | _to fill_ |
| Staging hostname and allowed source addresses | _to fill_ |
| Operator console host (`OPERATOR_HOST`) and allowed networks (`OPERATOR_ALLOWED_NETWORKS`), V114 | _to fill_ |
| Who has host access per environment (named people) | _to fill_ |
| Backup retention per environment and off-host location | _to fill_ |
| Agreed RPO and RTO for production | _to fill_ (to be proved by a drill) |
