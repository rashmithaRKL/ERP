# Cloud and on-premises responsibility matrix (MB-14c)

Who does what to keep DexLanka Manufacturing Pro running, safe and recoverable, in each way it is installed. It
complements [SUPPORT_MODEL.md](../support/SUPPORT_MODEL.md) section 4 (day-to-day application tasks between the client
administrator and DexLanka) with the infrastructure and operations side.

**Status (23 December 2026): a proposal for the owner to confirm**, written from what the repository contains. Nothing
here is a contractual commitment until it is in a signed agreement. Decisions it depends on:

- **TBD: owner decision D9**: hosting provider, region and budget (everything "provider" below).
- **TBD: owner decision D10**: RPO, RTO and backup retention (recommended default: plan §16 Tier A, 30 daily and 12
  monthly backups).
- **TBD: owner decision D11**: support hours (business hours plus best-effort evenings is the recommended default).
- **TBD: owner decision D25**: the list of supported environments and installations.
- **TBD: owner decision D16** and legal review (MB-30b): data retention, the controller and processor roles, breach
  notification duties.

## The three ways it runs

| | **Hosted (cloud)** | **On-prem, Windows server** | **On-prem, Docker** |
|---|---|---|---|
| What | DexLanka runs `compose.yaml` (+ `compose.hosted.yaml` for many client workspaces and the public demo) on a host at a provider | The customer's PC or server, installed with the Windows installer (V44) and the V35 scripts in `deploy/windows` | The customer's own Linux host running `compose.yaml` for their company only |
| Who owns the hardware and the network | the provider, contracted by DexLanka (D9) | the customer | the customer |
| Who has administrator access to the host | named DexLanka operators only (ENVIRONMENTS.md *Access*) | the customer's IT; DexLanka only in a session the customer opens and watches (proposal) | the customer's IT; DexLanka as for Windows |
| Tested | not yet: no Docker host has run the stack | installer and scripts drilled on 3 December 2026 (unelevated, demo data) | not yet |

**Rule of thumb.** In the hosted service DexLanka is responsible for everything below the application and for running
the application. On-prem, the customer is responsible for everything they own (hardware, operating system, network,
backups and their keys, monitoring), DexLanka ships a tested release with its tooling and documentation and helps
when asked. The application itself (its defects, security fixes and data rules) is DexLanka's in every case.

## Matrix

**R** does it, **A** is accountable and approves, **S** supports or advises, **I** is informed. "Customer" means the
customer's own IT person or contractor; "client admin" the customer's ERP administrator.

### Infrastructure and platform

| Area | Hosted | On-prem (Windows or Docker) | Tooling in the repository | Open |
|---|---|---|---|---|
| Hardware, VM, power, UPS, physical security | provider R; DexLanka A | customer R/A | — | sizing guide for on-prem hardware not written |
| Network, firewall, DNS | DexLanka R/A (provider's firewall) | customer R/A; DexLanka S (ports and rules) | OPERATIONS.md *Network layout and firewall*; Windows `Set-ErpLanFirewall.ps1`; compose internal networks | D9 |
| Operating system patching | DexLanka R/A, monthly and on critical advisories (proposal) | customer R/A | — | patch window and cadence (owner) |
| Container runtime (Docker Engine and Compose) | DexLanka R/A | Docker: customer R/A | — | — |
| PostgreSQL, Java, base images | DexLanka R/A: new image digests arrive in a release (pinned by digest, MB-14d), applied by deploying it | Docker: arrives in a DexLanka release, applied by the customer. Windows: DexLanka ships them in the installer, **but an upgrade replaces only the application jar today** (known gap, OPERATIONS.md *Windows packaging*) | Dependabot and container scanning (MB-14d) | Windows runtime update path not built |
| Time and time zone | DexLanka R (the containers run `Asia/Colombo`) | customer R (host clock in sync) | `TZ` in the compose files | — |
| Capacity: disk, memory, CPU | DexLanka R/A | customer R/A; DexLanka S | `scripts/check-disk.sh`, resource limits in `compose.yaml`, readiness disk check | — |

### Releases and changes

| Area | Hosted | On-prem | Tooling | Open |
|---|---|---|---|---|
| Building, testing and signing off a release | DexLanka R/A | DexLanka R/A | CI (`verify.yml`, MB-14d workflows), `docs/VERIFICATION.md` | first GitHub run of the MB-14d workflows |
| Choosing the window | DexLanka R; client admin I (notice per SUPPORT_MODEL.md §6) | customer A (approves the window); DexLanka S | — | D11; fixed monthly window (proposal) |
| Deploying | DexLanka R/A ([DEPLOY_ROLLBACK.md](DEPLOY_ROLLBACK.md)) | Windows: customer R with the setup package, DexLanka S (SUPPORT_MODEL.md §4: DexLanka guides the client's IT person). Docker: customer R with DEPLOY_ROLLBACK.md, DexLanka S | `scripts/predeploy-check.mjs`, `Update-ErpServer.ps1` | — |
| Database migrations | DexLanka R/A (the `migrate` step) | shipped by DexLanka in the release; run by the deploy (`migrate` or `Update-ErpServer.ps1`) | `SchemaMigrate`, `ServerTool migrate` | — |
| Rollback decision | DexLanka R/A; owner approves a restore-based rollback | customer A; DexLanka R for the advice and the steps | DEPLOY_ROLLBACK.md §7, `Undo-ErpServerUpdate.ps1` | — |
| Version support | latest only | current and previous minor (plan §18) | — | confirm in the contract |
| Configuration (`.env`, `dexlanka.json`) | DexLanka R/A | customer R; DexLanka S | `.env.example`, `config\dexlanka.json` | — |

### Data protection and recovery

| Area | Hosted | On-prem | Tooling | Open |
|---|---|---|---|---|
| Scheduled backups | DexLanka R/A | customer R/A (the installer registers the daily task when given a public key) | `scripts/backup.sh`; `Backup-ErpDatabase.ps1`, `Register-ErpBackupTask.ps1` | hosted schedule not set up: "this repository does not silently create scheduled jobs" (OPERATIONS.md) |
| Off-site copies | DexLanka R/A | customer R/A (SUPPORT_MODEL.md §4) | — | **TBD: owner decision D9** (hosted off-site store) |
| Retention | DexLanka R per agreement | customer R/A | Windows retention in `Backup-ErpDatabase.ps1` | **TBD: owner decision D10** |
| Backup encryption keys (private key, passphrase) | DexLanka R/A: two offline copies in two places, never on the host | customer R/A: two USB drives in two locked places (OPERATIONS.md *Key custody*) | age (Docker), `New-ErpBackupKey.ps1` (Windows) | named key custodians (owner) |
| Two-step sign-in key (`mfa_encryption_key`) copy | DexLanka R/A, with the backup keys | customer R/A, with the backup keys | `scripts/init-secrets.sh` | — |
| Restore drills | DexLanka R/A, at least every 90 days and before a class C release | DexLanka R with the customer's approval; customer A (SUPPORT_MODEL.md §4) | `scripts/restore-recovery.sh`; `Restore-ErpDatabase.ps1 -Drill` | Docker drill not done yet |
| A real restore | DexLanka R; owner A; client admin approves and re-enters lost work | DexLanka R or guides; customer A | DEPLOY_ROLLBACK.md §7.3; `Restore-ErpDatabase.ps1 -ReplaceLive` | point-in-time recovery (MB-31a); single-workspace restore (MB-31b) |
| Backup monitoring | DexLanka R | customer R; DexLanka S | OPERATIONS.md *Monitoring and alerting* (backup age); Windows `check-backups` | — |

### Security

| Area | Hosted | On-prem | Tooling | Open |
|---|---|---|---|---|
| TLS certificates | DexLanka R: Caddy obtains and renews them automatically; DexLanka monitors expiry | customer R/A: a certificate from the customer's trust chain, renewed by its owner (OPERATIONS.md *Certificate expiry*) | `scripts/check-cert-expiry.sh`; Windows `-TlsKeyStoreFile` | — |
| Secrets (database passwords, keys) and rotation | DexLanka R/A on the schedule of OPERATIONS.md *Secret rotation* | customer R/A; DexLanka S | `scripts/init-secrets.sh`; Windows `Install-ErpLayout.ps1` | MFA key rotation unsupported (documented gap) |
| Application security (fixes, dependency and image scanning, SBOM) | DexLanka R/A | DexLanka R/A (ships the fix); customer R (installs it) | MB-14d workflows | — |
| Users, roles, passwords, two-step sign-in inside a workspace | client admin R/A | client admin R/A | Administration → Users | — |
| Platform operator (hosted) | DexLanka R/A: exactly one operator, break-glass on the server | normally not configured (one company per installation) | `scripts/operator-recovery.sh` | `OPERATOR_ALLOWED_NETWORKS` values (ENVIRONMENTS.md *Owner to fill in*) |
| Host access logging | DexLanka R | customer R | — | — |
| Independent penetration test and configuration review (plan §17 gate 15) | DexLanka A (commissions it) | DexLanka A for the product; customer R for their network | — | D19 (named reviewer) |

### Monitoring, incidents and support

| Area | Hosted | On-prem | Tooling | Open |
|---|---|---|---|---|
| Health, error-rate, latency and disk monitoring | DexLanka R/A | customer R/A; DexLanka S. Nothing reports to DexLanka automatically | `scripts/health.mjs`, `/api/health/live`, `/api/health/ready`, `/api/operator/metrics` (hosted operator), `check-disk.sh`, `check-cert-expiry.sh` | remote monitoring of on-prem installations: not built, needs the customer's consent |
| Alert routing to a named person | DexLanka R/A | customer R/A | OPERATIONS.md on-call table | names to fill (owner); D11 |
| Logs: storage, retention, access | DexLanka R/A (30 days production, 7 staging; OPERATIONS.md *Log shipping*) | customer R/A | JSON logs, rotated `json-file` driver; Windows `logs\` | log store (D9) |
| Incident response (outage, data problem) | DexLanka R/A; client admin I | customer R for the first look and the report; DexLanka R for diagnosis and fixes (SUPPORT_MODEL.md §2, §3) | RUNBOOKS.md | — |
| Security incident and breach | DexLanka leads; client admin reports at once and keeps evidence | the same; customer R for their host and network | SUPPORT_MODEL.md §7 | breach notification duties: legal review (MB-30b), D16 |
| Status page and maintenance notices | DexLanka R | DexLanka R for release notes; customer R to tell their staff | — | status page planned (MB-32) |
| Business continuity in the shop (paper fallback) | client admin R | client admin R | RUNBOOKS.md §1 | offline selling (MB-29) |

### Data ownership, export and offboarding

| Area | Hosted | On-prem | Tooling | Open |
|---|---|---|---|---|
| Owner of the business data | the customer | the customer | — | controller and processor roles: legal review (MB-30b) |
| Data export on request | client admin R through reports and CSV exports; DexLanka R for a full database extract of that workspace on request | customer R: the whole database is theirs (`pg_dump`, the encrypted backups and their keys) | reports and CSV exports; audit trail export | full-data export and certified deletion (MB-12c, MB-31b) |
| Licence and subscription end | data stays readable and exportable (read-only); DexLanka R/A for keeping it until the agreed retention ends | licence expiry makes the company read-only, never deletes data (V36) | Administration → Licence | retention period after the end (D16) |
| Deletion at the end of the contract | DexLanka R after the retention period and written confirmation | customer R | — | certified deletion procedure (MB-12c) |
| Anonymised copies for staging | DexLanka R, the owner approves each copy | not applicable (customer data never goes to DexLanka's staging without a separate agreement) | ENVIRONMENTS.md *Making an anonymised staging copy* (script not built) | — |

## What the owner fills in

| Item | Value |
|---|---|
| Hosting provider, region, off-site backup store, log store, registry (D9) | _open_ |
| RPO, RTO, backup retention per environment (D10) | _recommended Tier A; to confirm and prove by a drill_ |
| Support hours and out-of-hours cover (D11) | _open_ |
| Supported environments and on-prem installations (D25) | _open_ |
| Backup key custodians (two people) for the hosted service | _to fill_ |
| Patch window and cadence for hosted hosts | _proposal: monthly, plus critical advisories within 7 days_ |
| Remote-access rule for on-prem support sessions | _proposal: customer opens and watches each session; no standing access_ |
| On-prem hardware sizing guide | _to write after load tests (MB-27e)_ |
