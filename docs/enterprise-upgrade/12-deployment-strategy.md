# 12 — Deployment strategy

**Summary.** The product ships today as a Windows on-premise server. The installer bundles PostgreSQL 17, Java 21 and
the API jar, which also serves the web app. It comes with hardened database setup, encrypted and verified daily
backups, a scripted restore drill and upgrade with rollback. One drill was recorded on demo data. A Docker Compose
path with Caddy exists but has never been executed. A local demo shape runs on embedded PostgreSQL.

These are missing:

- point-in-time recovery: the RPO is up to about 24 hours;
- high availability;
- a staging environment;
- continuous delivery;
- a release workflow tied to versions;
- server-side error logging and metrics.

The installer is unsigned, and its SYSTEM tasks and services were never registered on a clean elevated Windows
machine. This document records the current shapes and their limits, and the steps that EP-1 and EP-13 add. Sources:
`audit/foundation.md` ("How it actually works" step 4, F1, F5, F6, F12, external blockers), `audit/foundation.csv`
rows ARC-013..025 and DEP-001..016, `audit/platform.md` F5, F14 and F17, `docs/deployment/OPERATIONS.md`, `compose.yaml`
and `.github/workflows/verify.yml`.

## Current deployment shapes

| Shape | What it is | Status | Evidence |
|---|---|---|---|
| **Local demo** | `npm start` / `npm run api`. Spring Boot `demo` profile, embedded PostgreSQL in `.local/postgres`, loopback only, demo seeds. | used daily by the lead session; **not for production** | `docs/deployment/OPERATIONS.md` "Local development and demonstration" |
| **Windows server (scripts, V35)** | PowerShell 5.1 scripts in `deploy/windows/`: layout and ACLs, hardened PostgreSQL 17 (scram-sha-256 only, localhost, data checksums, three roles with no superuser), WinSW API service, encrypted backups, restore, upgrade and undo | drilled once without elevation on the development PC; services and the SYSTEM task were **not** registered | OPERATIONS.md "Windows server (V35)", "Recorded restore drill (3 December 2026)" |
| **Windows packaged (V44 installer)** | Inno Setup executable built by `deploy/windows/installer/build-release.py`. The jar serves the web app (`web/PackagedWebConfiguration`). Single-PC or LAN mode with a PKCS#12 certificate and a firewall rule. Upgrade runs `Update-ErpServer.ps1 -RollbackOnFailure -VerifyWeb`. | **unsigned**; clean Windows acceptance pending; the builder has 22 unit tests | README slot V44; OPERATIONS.md "Windows packaging and installation (V44)"; ARC-025, DEP-007 |
| **Docker Compose candidate** | `compose.yaml`: `postgres:17`, API, web (nginx), `caddy:2-alpine` gateway with TLS. Backups by `scripts/backup.sh` (age encryption). | **never executed** ("Docker is unavailable") | OPERATIONS.md "Docker deployment candidate"; ARC-025 |

The primary production path is Windows on-premise (ARC-025). Cloud deployment has not been tried.

## Backups and recovery

| Item | Windows | Docker candidate |
|---|---|---|
| Method | `ServerTool backup`: `pg_dump` from one REPEATABLE READ snapshot, streamed into DLBK1 encryption (AES-256 data key wrapped with RSA-OAEP 4096). No plaintext dump is written. | `pg_dump` in the container, then `age` encryption. A temporary plaintext dump exists (mode 0600). |
| Verification | SHA-256, size, header and key id checked after writing (`CHECKSUM_AND_HEADER`) | checksum |
| Schedule | daily task "DexLanka ERP daily backup" (LocalSystem, 2 retries) | **none** |
| Retention | 14 daily + 8 weekly | not set |
| Offsite copy | **manual** (ARC-016) | manual |
| Restore drill | `Restore-ErpDatabase.ps1 -Drill`: new database, row counts equal the snapshot, journals balance, stock equals ledger, API healthy on port 18080 | `scripts/restore-recovery.sh` into a new database; **never drilled** |
| Recorded result | 3 December 2026: **RPO 28 s, RTO 15.2 s on 24 MB demo data**. These are not customer figures. | none |
| Monitoring | V62: backup freshness and drill age in Administration → Backups | none |

**Gaps.**

- **No PITR** (ARC-017). There is no WAL archiving, and no `archive_mode` anywhere in the repo. Data written since the
  last daily dump is lost in a disaster, so the RPO is up to about 24 hours.
- **No HA** (ARC-023): a single database and a single API.
- **No agreed customer RPO/RTO** (ARC-019).
- **No DR site or communication plan** (ARC-018).
- **No restore job in CI** (ARC-020).

The planned fix is EP-13 (F-6): WAL archiving with pgBackRest or wal-g, a PITR drill, a documented standby tier and a
CI restore job.

## Health, logging and monitoring

| Item | State | Evidence |
|---|---|---|
| `/api/health` | anonymous; runs a database query; returns `UP` | `platform/AuthController.java:78-83`; V60 |
| External monitor | `scripts/health.mjs`, one-shot or `--watch`; emits `outage` and `recovery` events | OPERATIONS.md "Health checks and alerts (V60)" |
| Liveness vs readiness | not split | ARC-021 |
| Metrics (JVM, pool, latency) | **none**: no Actuator or Micrometer | foundation F12 |
| Docker `HEALTHCHECK` | none | `infrastructure/docker/Dockerfile.api:1-14` |
| Server error logging | **5xx responses are not logged**; there is no correlation id | foundation F1; `platform/ApiErrors.java:58-69`; ARC-022 (P0) |
| Sign-in failures | not recorded for workspace users | platform F8 |
| Incident response | no runbook | DEP-016 |

EP-1b adds 5xx logging with a correlation id, and recorded sign-in failures. EP-13 (F-0a remainder) adds Actuator,
metrics, the health split and a Docker `HEALTHCHECK`. F-8 adds an incident runbook.

## Configuration and security of a deployment

| Topic | State | Phase |
|---|---|---|
| TLS | Caddy in Docker. Windows LAN mode uses a PKCS#12 certificate. A single-PC install uses loopback HTTP. | verified on site only (SEC-015 IU) |
| Secrets | Windows: files under `%ProgramData%\DexLankaERP\keys\` with ACLs. Docker: `.env` or a secret manager. | SEC-020 PARTIAL |
| Encryption at rest | depends on the customer platform (BitLocker or volume encryption) | external; SEC-016 |
| Forwarded headers | Spring does not trust `X-Forwarded-For`, so all users behind nginx share one login rate-limit bucket | platform F5 → EP-1b |
| Request body size | no global cap without nginx; the Windows packaged API serves directly | platform F14 → EP-13 |
| Demo MFA key | committed for the demo profile; nothing stops a production start that uses it | platform F17 → EP-13 |
| Assistant | `compose.yaml` passes `OPENROUTER_API_KEY`; the assistant is enabled by default there | foundation F13, platform F16 → EP-13 (PL-12) |
| Runtime role | Windows separates owner, app and backup roles. In Docker the app credential owns the schema. | platform F6 → EP-3 |
| Runtime updates | an upgrade replaces only the jar and scripts; bundled Java, PostgreSQL and WinSW are never updated | OPERATIONS.md "Known gap" → EP-13 |

## CI/CD and releases

- **CI.** `.github/workflows/verify.yml` runs on push and pull request: `npm ci`, typecheck, build, `spotless:check` and
  `npm run test:api`. It does not run vitest, web `format:check`, the installer tests or any security scan (DEP-001;
  details in `10-testing-strategy.md`).
- **CD.** None. The release is built by hand with `build-release.py` (DEP-002).
- **Versions.** `package.json` is 0.1.0, and `AuthController` hardcodes `"0.1.0"`. Neither is tied to git tags
  (DEP-004).
- **Changelog.** None per version. Notes live in `docs/FEATURES.md` and `docs/VERIFICATION.md` (DEP-005).
- **Signing.** The installer is unsigned. Signing is pluggable (`--sign-command`) and needs a certificate.

## Staging

There is none (DEP-003). OPERATIONS.md tells the reader to "validate on a staging host first", but no staging host,
data-refresh procedure or anonymisation step is defined.

**Proposed for EP-13 (F-8):**

1. A staging Windows server built with the same installer.
2. A Docker staging host built from `compose.yaml`.
3. Both refreshed from an anonymised restore of a recent backup.
4. Every release candidate deployed to staging first. There it runs the restore drill, the upgrade and undo
   scripts, and the Playwright scenarios.

## Upgrade and rollback

See `11-migration-strategy.md`. In short:

- `Update-ErpServer.ps1` does the preflight, a verified pre-upgrade backup, a rollback database copy, the jar swap,
  migrations and a health check.
- `Undo-ErpServerUpdate.ps1` restores the previous jar and the rollback copy. Data written after the upgrade is lost.
- Docker has no rollback procedure (ARC-015).
- Both were drilled once, on demo data.

## Target state by phase

| Step | Phase | Outcome |
|---|---|---|
| 5xx logging, correlation id, proxy-aware rate limit, sign-in events | EP-1b | incidents can be diagnosed; sign-in works behind nginx |
| CI equals the local gates plus security scanning | EP-13 (F-0b); may be pulled forward | a failing gate blocks merge |
| Actuator and metrics, health split, `HEALTHCHECK`, structured JSON logs | EP-13 (F-0a) | production monitoring possible |
| PITR, standby tier, Docker backup scheduler and drill, CI restore job | EP-13 (F-6) | RPO in minutes, proven by a drill |
| Tag-driven release, signed installer, changelog, staging, incident runbook | EP-13 (F-8) | repeatable, traceable releases |
| JDBC-backed sessions and rate limits | EP-13 (F-5) | more than one API instance becomes possible |

## External blockers

- A clean, elevated Windows Server or Windows 11 machine, to validate service and SYSTEM task registration (V44
  acceptance).
- A code-signing certificate.
- A staging Linux host with DNS and TLS for the Docker path.
- Customer RPO/RTO agreement and a DR site. Each customer's drill must run on their hardware and data.
- Benchmark hardware for load tests (`docs/ROADMAP.md` performance plan).
- Approval to install PITR tooling (pgBackRest or wal-g). Installing software needs the user's approval (playbook
  section 1).
