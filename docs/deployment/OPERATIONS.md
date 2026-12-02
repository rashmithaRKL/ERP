# Deployment and recovery

## Local development and demonstration

Run `npm ci` then `npm start` with Java 21. Data is persisted in `.local/postgres` by the explicit `demo` profile. Demo PostgreSQL is an embedded test distribution with local trust authentication; HTTP cookies are non-secure only in this loopback profile. The normal profile requires configured PostgreSQL credentials and secure cookies. Never bind the demo API/database to an untrusted network.

The first Maven download is verified against the committed official SHA-512 checksum. npm uses the committed lockfile. Java dependency versions follow the pinned Spring Boot BOM. Re-review security updates before any production release; reproducibility alone is not a security certification.

On macOS/Linux the launcher stops its owned child processes on interruption. Windows development requires Java 21 and Maven on PATH. A signed, commercial Windows installer is not included.

## Docker deployment candidate

Prerequisites: Docker Engine/Compose, reachable DNS name and ports 80/443, protected persistent disk and a secret manager. This configuration has **not been executed here** because Docker is unavailable. Validate it on a staging host first.

1. Use `.env.example` as a template for an ignored `.env`, or inject the same variables from your deployment secret manager.
2. Generate a unique random `DATABASE_PASSWORD` and an initial `BOOTSTRAP_PASSWORD` of at least 16 characters. Set `BOOTSTRAP_EMAIL` to the organization administrator and `DOMAIN` to the chosen DNS hostname. Generate `MFA_ENCRYPTION_KEY` with `openssl rand -base64 32` (V17; the API refuses to start without it) and store it in the same custody as the backup keys. No shared/default password or key is provided.
3. Run `docker compose config --quiet`, then `docker compose up --build -d`.
4. Caddy terminates HTTPS; web/API/database have no published host ports. PostgreSQL is accessible only on the internal deployment network. Caddy certificates need valid DNS and network reachability. For a private LAN use a properly installed customer certificate/trust chain; do not instruct operators to bypass browser certificate warnings.
5. Check `docker compose ps` and logs, then load the HTTPS hostname. Sign in through the normal email/password form; production has no demo role entry.
6. Configure organization, users, items, partners, work centers and BOMs. A second authorized person is required for document approval. Items, customers/suppliers and opening stock can be loaded with **Administration → Imports** (see *Imports* below); otherwise starting inventory enters through approved purchases and incoming QC.
7. Run the workflow acceptance cases, reconciliation and recovery drill before loading real operations.
8. Sign in as the bootstrap administrator and change its password from the profile menu (**Change password**); move the bootstrap credentials into your approved custody process. At that first sign-in the administrator must also set up two-step sign-in (an authenticator app, V17) and store the ten recovery codes safely. Email-based recovery still requires completion before privileged commercial deployment.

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

## Imports

**Administration → Imports** (ADMIN only) loads items, customers/suppliers and opening stock from CSV files.

1. Download the template for the import type and fill it in a spreadsheet; save as *CSV UTF-8* (comma or semicolon separated, header in the first row). Limits: 2,000 data rows and 2 MB per file; split larger files.
2. Choose the file. The server validates it by running the whole import in a transaction that is always rolled back and shows every row error (row, column, problem) and a preview of what would be created. Nothing is saved.
3. Fix the spreadsheet and choose the file again until it is valid, then **Import**. The import runs again in one transaction: if any row fails now (for example a SKU was created meanwhile), nothing is imported.
4. Import order for a new installation: items → customers/suppliers → opening stock (opening stock refers to item SKUs and warehouse codes).

Each file's content can be imported once per organization: re-uploading the same content (even re-saved with different line endings) creates nothing and points to the original import (*Import history*). Opening stock is in each item's base unit at the given unit cost: one lot (status `RELEASED`, or `QUARANTINE` with a pending quality inspection) and one ledger receipt per row, and one balanced journal entry per inventory account against `OPENING_EQUITY`. Post opening stock while the current period is open; a closed period rejects the file. Every import is audited (one `IMPORT_COMMITTED` event plus the normal audit event of each created record).

## Audit trail and accounting periods

**Administration → Audit trail** pages through the whole audit history with filters for person, action, text (document number, email, detail) and date range (Asia/Colombo days). *Export CSV* streams the filtered events (up to 50,000 per file; narrow the filters for more); each export is itself audited.

**Administration → Accounting periods** closes periods in date order once their end date has been reached. Postings are always dated today, so closing a past period protects it, and closing a period that ends today stops every posting for the rest of the day. Only the most recently closed period can be reopened, with a reason that is kept in the audit trail.

The API binds to `0.0.0.0` only inside its unexposed container. The database migration/application credential currently owns the schema; separate migration and restricted runtime roles are a production hardening requirement. Add DB TLS/certificate verification for connections that cross hosts. Enable encryption at rest in the platform/volume layer. Database health details and support access must remain private.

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

## Backups

`scripts/backup.sh` runs `pg_dump` in the database container and encrypts the custom-format dump with **age** to a recovery public key. Install age from its official distribution; provision/store the recovery private identity separately. No private recovery key is needed on the live server.

```sh
# BACKUP_RECIPIENT is the recovery age public key, supplied by your backup configuration.
./scripts/backup.sh .local/backups
```

A temporary plaintext dump is created with mode 0600, cleaned on exit, and should be on encrypted storage. The destination directory is mode 0700. Copy the encrypted dump and checksum to independent/offsite storage. Set retention and scheduled execution only after the customer agrees the recovery objective; this repository does not silently create scheduled jobs.

## Restore rehearsal

```sh
# BACKUP_IDENTITY is the protected path to the recovery age identity.
./scripts/restore-recovery.sh /absolute/path/to/backup.dump.age
```

This command verifies checksum/authenticated decryption and restores into a **new** `dexlanka_recovery_<timestamp>` database. It never overwrites the running `dexlanka` database. Review unbalanced-journal and unreconciled-lot counts (both must be zero), tenant totals, quantities, WIP and dispatch references. Reconcile active reservation totals independently. Boot a separate staging API against the restored database, test representative workflows and record duration. Production cutover requires a separate reviewed operational decision; the script performs none.

No backup/restore drill was executed in the authoring environment. Agree and then prove RPO/RTO; do not market untested guarantees.

## Updates and failure handling

Back up before deploying. Test each new Flyway migration against a recovery clone; the previous checksum is immutable. PostgreSQL runs supported migrations transactionally; a migration error stops startup and rolls back the failing migration's DDL. Never repair a failed production migration by editing posted operational data. Restore/roll forward through a reviewed change and verify schema version before future synchronization.

A persistent local server can keep accepting supported operations without public internet, provided LAN, power, browser assets, local authentication and database remain available. Browser-only disconnection from that local server is **not supported for writes**. Cloud synchronization, version negotiation, partition ownership/transfer and reconciliation are later milestones. Never mark local outbox rows acknowledged unless a future real recipient commits them.

## Installation milestone

The commercial Windows single-PC/LAN installer must check compatibility, request OS permissions at action time, securely provision PostgreSQL/services/firewall, configure the organization, provision encrypted backups, run health checks, sign packages and support controlled upgrade/rollback. The current Docker/local setup is not that installer.
