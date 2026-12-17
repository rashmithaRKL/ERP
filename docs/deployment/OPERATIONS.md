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

## Hosted public demo and private client workspaces (V96)

Use two DNS names on the same Docker host. For example, point `demo.example.com` and `app.example.com` to the
host and set them as `DEMO_DOMAIN` and `DOMAIN`. Caddy serves the sample workspace and private ERP on separate
HTTPS origins. Each has its own API and PostgreSQL volume. The demo API has its own internal network and accepts
read-only requests from sample personas. It starts with fresh sample records, refuses password sign-in and privileged
demo personas, and refuses to start against a database containing private tenants or platform operator accounts.

1. Copy the variable names in `.env.example` into an ignored `.env` or use the host's secret store. Follow the
   Docker setup above for the private service. Set a separate `DEMO_DATABASE_PASSWORD` and
   `DEMO_MFA_ENCRYPTION_KEY`. Set `PLATFORM_OPERATOR_EMAIL` and `PLATFORM_OPERATOR_PASSWORD` to a dedicated
   platform operator account with a different email and password from the private bootstrap administrator.
2. On the chosen host run the following commands from the repository root. Both DNS names must reach the gateway
   over ports 80 and 443 for automatic HTTPS.

   ```sh
   docker compose -f compose.yaml -f compose.hosted.yaml config --quiet
   docker compose -f compose.yaml -f compose.hosted.yaml up --build -d
   ```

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

For local development, set the key in the ignored repository `.env` and restart
`npm start` or `npm run api`. The launchers forward the assistant options to the
API process. An explicitly supplied process value takes precedence over the file.
With Compose, supply the key through the deployment secret manager or ignored
`.env` and recreate the API container. Installed Windows servers can use the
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

The API binds to `0.0.0.0` only inside its unexposed container. In the Docker candidate the database migration/application credential still owns the schema; the Windows server (V35, below) already separates a schema owner used only for migrations from a least-privilege runtime role and a read-only backup role. Add DB TLS/certificate verification for connections that cross hosts. Enable encryption at rest in the platform/volume layer. Database health details and support access must remain private.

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

**Roles** (details in `docs/database/MODEL.md`): `dexlanka_owner` owns the schema and runs migrations and restores; `dexlanka_app` is the API (data read/write, `TEMPORARY`, execute functions; no DDL, no `TRUNCATE`, read-only migration history; no superuser, CREATEDB or CREATEROLE); `dexlanka_backup` is a member of `pg_read_all_data` only. `sql\grants.sql` (re-applied after every migration, restore and upgrade) revokes `PUBLIC` access to the database and schema, re-owns stray tables to the owner and sets the default privileges. The API runs as the runtime role with Flyway enabled: it validates the schema history at startup and refuses to start if a migration is pending (run the upgrade script) or a checksum differs.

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

This section and the next apply to the Docker deployment candidate only; a Windows installation uses the V35 scripts in *Windows server* above. `scripts/backup.sh` runs `pg_dump` in the database container and encrypts the custom-format dump with **age** to a recovery public key. Install age from its official distribution; provision/store the recovery private identity separately. No private recovery key is needed on the live server.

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

This command verifies checksum/authenticated decryption and restores into a **new** `dexlanka_recovery_<timestamp>` database. It never overwrites the running `dexlanka` database. Review unbalanced-journal and unreconciled-lot counts (both must be zero), tenant totals, quantities, WIP and dispatch references. Reconcile active reservation totals independently. Boot a separate staging API against the restored database, test representative workflows and record duration. Production cutover requires a separate reviewed operational decision; the script performs none.

This Docker path has not been drilled (Docker is unavailable in the authoring environment). The Windows path was drilled; see *Recorded restore drill* above. Agree and then prove RPO/RTO on the customer's own data; do not market untested guarantees.

## Updates and failure handling

On Windows use `Update-ErpServer.ps1` and `Undo-ErpServerUpdate.ps1` (*Upgrade and rollback* above). Back up before deploying. Test each new Flyway migration against a recovery clone (a restore drill of last night's backup is exactly that); the previous checksum is immutable. PostgreSQL runs supported migrations transactionally; a migration error stops startup and rolls back the failing migration's DDL. Never repair a failed production migration by editing posted operational data. Restore/roll forward through a reviewed change and verify schema version before future synchronization.

**V98 (TRUNCATE guards and unique references) needs a maintenance window on large databases:** it locks the guarded tables against writes while it builds seven unique indexes and gives up after 30 seconds of waiting for a lock (`lock_timeout`), so run it with the API stopped (as `Update-ErpServer.ps1` does) and expect it to take longer in proportion to the size of the receipts, payments, refunds and POS tender tables. If it reports repeated references, finance reviews them in the audit trail (action `REFERENCE_DUPLICATES_GRANDFATHERED`, see `docs/database/MODEL.md`, V98).

A persistent local server can keep accepting supported operations without public internet, provided LAN, power, browser assets, local authentication and database remain available. Browser-only disconnection from that local server is **not supported for writes**. Cloud synchronization, version negotiation, partition ownership/transfer and reconciliation are later milestones. Never mark local outbox rows acknowledged unless a future real recipient commits them.

## Platform operator bootstrap (V42)

Set `PLATFORM_OPERATOR_EMAIL` and `PLATFORM_OPERATOR_PASSWORD` together in the private API
environment to create the first platform operator. Use a dedicated email address and a unique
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
