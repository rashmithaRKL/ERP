# Verification record


## MB-14b deploy and rollback runbook, MB-14c responsibility matrix — 23 December 2026 (branch `mb14bc-ops`)

No migration, no route, no new dependency. New: `docs/operations/DEPLOY_ROLLBACK.md`,
`docs/operations/RESPONSIBILITY_MATRIX.md`, `scripts/predeploy-check.mjs` (read-only: git, migrations, backup folder;
npm `predeploy:check`), `scripts/predeploy-check.test.mjs` (npm `test:predeploy`) and
`services/erp-api/src/test/java/lk/dexlanka/erp/deploy/SchemaMigrateRollbackTest.java`. Pointers added to
`ENVIRONMENTS.md` (Promotion), `OPERATIONS.md` (Updates and failure handling, Restricted deployment credentials) and
`SUPPORT_MODEL.md` §6.

- **Run (23 December 2026, macOS):** `node scripts/maven.mjs -q -f services/erp-api/pom.xml test
  -Dtest=SchemaMigrateRollbackTest`: 4 tests, 0 failures (an older build validates and migrates nothing on a database
  ahead of it; an out-of-order and an edited migration are refused before anything runs; a failed migration keeps the
  earlier ones of the run, leaves no failed history row, and a corrected re-run resumes). `npm run test:predeploy`: 11
  tests, 0 failures (throwaway git repositories). `spotless:check` passes. Dry runs of `predeploy-check.mjs` against
  this repository: the first commit to `main` flags exactly the four historical contract migrations (V3, V6, V8, V46);
  `HEAD~30..HEAD` passes; the reverse direction reports an app-only rollback over V102–V114 with warnings for their
  constraints, triggers and backfills.
- **Not run:** any `docker compose` command of the runbook (no Docker on this host). The Docker deploy, both rollbacks
  and a staged migration failure must be drilled on staging and recorded here before the first production use; that
  drill is the MB-14 acceptance "a failed release rolls back within the RTO". The full API suite and web gates were not
  run (no web file changed; one test class added).
- **Open:** D9, D10, D11, D25 (and D16 for the matrix) are marked TBD in both pages; the expand-then-contract rule for
  migration authors and the 30-minute rollback decision box are proposals for the owner.

## Integration V110–V114 — 22 December 2026 (Claude lead, branch `integration-v110-v114` @ `3b964cb`)

`main` 135339e merged with `mb3a-v110`, `mb6d-v111`, `mb6b-v112` and `mb0-super-admin` (V113 + V114) in slot order.
Integration fixes: `/api/serials/**` and the `serials`/`replenishment` state sections belong to INVENTORY;
`WorkspaceThemeTest` uses the single-operator fixture; Inventory tabs combine Reorder, Serials and the module filter.

- API `npm run test:api`: 1,263 tests, 0 failures, 0 errors, 2 skipped (after fixing the 2 cross-feature failures of the first run).
- Web: typecheck, format check, 78 files / 528 tests, `npm run build` with no chunk-size warning; spotless check passes.
- Brave walkthrough (Playwright driving Brave headless, throwaway demo database at V114): 44/44 checks — admin pages
  without overflow, Reorder/Serials/Transfers tabs, theme settings; the `trial` client (POS + Accounts + Inventory) sees
  only Base, POS, Accounts and Inventory pages, no Transfers/Warehouses, and a manufacturing API route is refused;
  super-admin console Clients/Packages/Activity, Add client, client Sections/Admins/Activity tabs, audit chain intact,
  operator refused on workspace state; workspace admin refused on `/api/operator` (and its encoded spelling); cashier
  POS at 390 px in dark mode; no console errors or 5xx after sign-in.
- Not merged to `main`: V110–V114 follow Codex's unmerged V106–V109 (Flyway `outOfOrder=false`).

## Security hardening review — 22 December 2026

**Test run (22 December 2026, with the owner's permission, branch `sec-hardening` @ `ec6fbbb`, merged with main `f57f4ee` incl. MB-14a):** API `npm run test:api` 1,152 tests, 0 failures, 0 errors, 2 skipped; web typecheck, format check, 71 files / 449 tests and build (no chunk-size warning) pass. nginx/Caddy configs not validated (no Docker here).

Whole-app review of the API, the web app and the nginx/Caddy gateways at `a8c199b`, fixed on branch `sec-hardening`
(no migration, no new or upgraded dependency). Two HIGH findings were release blockers under AGENTS.md rule 11; both
were first reproduced with failing tests, then fixed.

| # | Finding | Fix |
|---|---|---|
| H1 | `LoginRateLimit` compared the raw request URI with `/api/auth/login`, while the form login matches the decoded path: `POST /api/auth/l%6Fgin` escaped the 10-a-minute per-address limit and the account lock (only enforced in that filter), so credential stuffing and bcrypt CPU load were unlimited. `ActivationRateLimit` had the same flaw. | Three layers. (a) `LockAwareAuthentication` (the chain's only authentication manager, no parent, so a password is checked once) refuses a locked name before loading the account; the failure handler answers it with the same 429 `ACCOUNT_LOCKED` and `Retry-After`, records `SIGN_IN_BLOCKED` and does not count another failure. (b) Both limits match with `PathPatternRequestMatcher` (decoded path). (c) `CanonicalApiPath`, a servlet filter right after `RequestCorrelation`, answers 400 problem+json to any request whose decoded path is under `/api` when the raw path has a `%` escape, `;`, `\`, a malformed escape, or differs from the container's normalised path. |
| H2 | `FieldAccessAdvice` skipped cost/price redaction when the raw URI did not start with `/api/` (`/%61pi/state`), while MVC still routed it: OPERATOR and the other restricted roles received `standard_cost`, `unit_cost`, stock values (SEC-004/SEC-050). `SessionGuard` checked `uri.startsWith("/api/operator/")` on the raw URI too. | `FieldAccessAdvice` uses the handler pattern or else the decoded path; `SessionGuard` uses the decoded path for every route check. `CanonicalApiPath` refuses the encoded spellings before any handler. |
| M1 | `GET /api/auth/csrf`, any signed-out write (the deferred CSRF token was saved) and the saved request on a 401 each created a 30-minute Tomcat session: memory exhaustion by unauthenticated requests. | `NullRequestCache` on the API chain; `SessionLimits.CsrfTokens` starts a session only for `GET /api/auth/csrf`, with a 10-minute idle time (`app.security.sessions.anonymous-timeout`, `SESSION_ANONYMOUS_TIMEOUT`) that a sign-in raises to `server.servlet.session.timeout` (form login and `AuthController.signIn`); Tomcat `maxActiveSessions` = `app.security.sessions.max-active` (`SESSION_MAX_ACTIVE`, 10,000), and at the cap the token route answers 503 while signed-in users keep working. nginx: `limit_req` of 20 a minute (burst 10) per client on `/api/auth/{login,csrf,password,activation,activation/check,mfa/verify}`, keyed on the X-Forwarded-For Caddy sets. Caddy has no built-in rate limit (it needs a custom build with a plugin), so none was added there. |
| L1 | No HSTS; `location /assets/` replaced the server's security headers (nginx `add_header` inheritance); the CSP allowed Google Fonts although the fonts are bundled (`@fontsource-variable/dm-sans`, `manrope`). | `Strict-Transport-Security: max-age=31536000` on both Caddy sites (no `includeSubDomains`: the customer's other hostnames are unknown); `/assets/` repeats the three headers; CSP `font-src 'self' data:`, `style-src 'self' 'unsafe-inline'`, as in the packaged web app. `server.forward-headers-strategy` deliberately stays unset: client addresses come from `TrustedProxies`, `native` would let Tomcat's RemoteIpValve rewrite them first with its own trusted list, `framework` believes X-Forwarded-* from anyone, and no code reads the scheme (noted in `application.yml`). |
| L4 | The local demo (persona switching without a password, the platform operator included) would start on any address, and the published demo MFA key was accepted under any profile. | `LoopbackDemo` refuses `app.demo=true` unless `server.address` is a loopback address (the hosted demo is exempt: dedicated database without private workspaces or operators, read-only filter, no admin/operator persona, its own `DEMO_MFA_ENCRYPTION_KEY`). `MfaSecrets` accepts the published demo key only under `demo` and the published test key only under `test` (recognised by SHA-256 of the key bytes). |
| L5 | Ask ERP's report store had one global capacity of 300, so one user could evict every other workspace's reports; `/api/assistant/ask` had no rate limit (database time, AI provider quota). | `ReportStore`: at most 20 reports per user and 60 per workspace, and when all 300 places are taken the largest workspace's oldest report goes. `AskRateLimit`: 30 questions per user per minute (`app.assistant.max-asks-per-minute`), 429 with `Retry-After`, bounded table of 10,000 users. |

Checked and found sound (no change): Spring Security's `StrictHttpFirewall` already refuses encoded `/`, `.`, `%`,
`;`, `\` and `//`; `ReadAccessInterceptor` and `EntitlementInterceptor` decide on the handler pattern; the hosted demo's
read-only filter, the packaged web app's public-page matcher and the operator allow-list in `SessionGuard` failed closed
on encoded paths; `TrustedProxies` reads X-Forwarded-For right to left from trusted proxies only and Caddy replaces a
client-sent X-Forwarded-For; every API route and path variable the web app sends uses unreserved characters only
(UUIDs, unit and defect codes, dates), so the canonical-path rule refuses no legitimate request; session cookies are
HttpOnly, SameSite=Strict and Secure outside the demo.

Tests (targeted runs on the macOS dev machine, embedded PostgreSQL; the full suite is the lead's):

- Before the fix: `EncodedPathTest` 2 of 2 and `EncodedPathFieldAccessTest` 1 of 1 failed (encoded sign-in answered 401
  instead of 400/429; a locked account signed in with 200 through the encoded path; `/%61pi/state` gave an operator
  `hourly_rate`, `standard_cost`, `stock_value`, `unit_cost`, `value_amount`).
- After the fix, one run of 20 classes, 93 tests, 0 failures, 0 errors: the new `SecurityHardeningTest` (13, each layer
  on its own), `AssistantLimitsTest` (4), `EncodedPathTest` (2), `EncodedPathFieldAccessTest` (1), and the existing
  `SignInProtectionTest`, `AccountActivationTest`, `CostFieldVisibilityTest`, `FieldAccessTest`, `MfaTest`,
  `DemoPersonaSwitchTest`, `HostedDemoTest`, `DemoSeedChainTest`, `AssistantIntegrationTest`, `AssistantReportTest`,
  `RequestCorrelationTest`, `TrustedProxiesTest`, `PackagedWebTest`, `ProductionConfigTest`,
  `ReadAccessDenyByDefaultTest`, `RoleAccessMatrixTest`. No new WARN lines (only the negative tests' 404s).
  `spotless:check` and `test-compile` pass. The nginx and Caddy files were not run (`nginx -t` and Caddy are not
  installed here); check them in the next Docker run.

Follow-ups for the owner (out of scope here):

- **M2 dependency upgrades.** The API is on Spring Boot 3.5.7. Spring Boot 3.5's free (OSS) support ended on 30 June
  2026; its last OSS patch is 3.5.16 (25 June 2026), commercial support runs to 2032 (endoflife.date, read 22 December
  2026). Plan: approve 3.5.16 now (patch-level, same APIs), then a migration to 4.1 or 4.2 (Spring Framework 7, Spring
  Security 7, Jackson 3) as its own work item, with the full suite and a Docker run.
- **L2 lockout DoS.** Anyone who knows a sign-in name can keep it locked (5 wrong passwords per 15 minutes). Options:
  lock per name and address pair with a slower global back-off, or a CAPTCHA/second factor before the lock.
- **L3 case-insensitive unique email.** Sign-in matches `lower(email)`, but uniqueness is on `email` as stored; add a
  unique index on `lower(email)` (needs a migration slot).
- **L6 shared devices.** Sign-out ends the session, but data the browser keeps (cached query results, the offline write
  queue) may stay on the device; review and clear it on sign-out for shared tills and kiosks.
- Merging with `mb14a`: both branches change `nginx.conf` (its request-id map is at the top and its header in the
  `/api/` location; the `limit_req` lines here open that location and the rate-limit maps sit at the end of the file),
  the Caddyfiles, `SecurityConfig`, `SessionGuard`, `AuthController`, `application.yml` and this file.

## MB-14a production operations, backend — 22 December 2026 (built, reviewed, tested)

**Test run (22 December 2026, with the owner's permission, branch `mb14a` @ `6f989cb`):** API `npm run test:api` 1,132 tests, 0 failures, 0 errors, 2 skipped (22 min); web 71 files, 449 tests passed; `npm run build` with no chunk-size warning. The notes below saying "not run" were written before this run.

Branch `mb14a-api` (the hosting side, compose and `docs/deployment/`, is branch `mb14a-infra`), combined on `mb14a`
with the review fixes below. No migration, no new
Maven or npm dependency (the `build-info` goal of the existing spring-boot-maven-plugin writes
`META-INF/build-info.properties`). Contract: `docs/api/API.md`, "Production operations (MB-14a)"; conventions:
`services/erp-api/README.md`, "Observability endpoints (MB-14a)".

**Tests are written but have not been run**: the owner put test runs on hold, and the API suite, vitest and the build
wait for the owner's permission. Run only so far, on 22 December 2026: `spotless:check` (pass), `test-compile` (pass:
main and test sources compile), `npm run typecheck` (pass) and `npm run format:check -w apps/erp-web` (pass). Nothing
below is verified behaviour until `npm run test:api` and `npm run test -w apps/erp-web` pass.

Tests waiting for their first run:
- `operations.ReadinessTest`: the migrated test database is ready and the public body names only the three checks; a
  database behind the build is not ready, one ahead is ready with `migrationsAhead`; an unreachable database is `DOWN`
  without the error in the body; a database that hangs is answered within the timeout and two checks share one probe; a
  disk below the threshold or a missing folder is `DOWN`; Flyway version order; the history table name is validated.
- `operations.WorkspaceRateLimitTest` (switches the limit on for itself with a controlled clock): 429 with `Retry-After`,
  `WORKSPACE_RATE_LIMITED` and the response's `requestId` over the burst; other workspaces and the health probes are
  unaffected; waiting the `Retry-After` is enough; one `WORKSPACE_RATE_LIMITED` entry per 10 minutes in the workspace
  audit trail (naming the user) and the platform audit; per-workspace overrides and exemption; signed-out requests and a
  switched-off limit are never refused; continuous refill capped at the bucket size; the bucket table is bounded and
  fails open until idle buckets are dropped.
- `operations.RequestMetricsTest`, `LogContextTest`, `LogFormatEnvironmentTest` (text default, `json`/`ecs`/`logstash`,
  an unknown value stops the start, registered in `spring.factories`, the staging profile turns JSON on with the demo
  off and the secure defaults kept), `BuildVersionTest` (commit validation and override, no build information) and
  `SecretsConfigTreeTest` (application.yml resolved against a real config tree: `DATABASE_PASSWORD`,
  `BOOTSTRAP_PASSWORD`, `MFA_ENCRYPTION_KEY`, `OPENROUTER_API_KEY`, `PLATFORM_OPERATOR_PASSWORD` files fill their
  properties with the trailing new line removed; environment variables still work; absent secrets stay empty).
- `platform.OperationsEndpointsTest`: live and ready open, uncached and `UP`; `/api/health` unchanged; a failed check is
  503; `/api/version` 401 signed out, 200 for a workspace user and a platform operator, `/api/auth/config` carries only
  the release number; health probes are not counted, other requests are counted by workspace.
- `platform.OperatorMetricsEndpointTest`: an operator sees requests, pool, jobs, outbox, readiness with disks, build and
  JVM, never a workspace name or email address, and the view is audited `OPERATIONS_METRICS_VIEWED`; a workspace user
  gets 403 `OPERATOR_ONLY`, a signed-out client 401.
- `platform.RequestLogContextTest`: `requestId` and `route` (no query string, long paths cut) during a request and
  cleared afterwards; `tenantId`/`userId` for a workspace user and an operator, none signed out; the 429 body and
  `Retry-After`; health probes, operators and signed-out requests are never limited.
- `jobs.BackgroundJobLogContextTest` and `outbox.OutboxRelayLogContextTest`: jobs log under `job-<id>-<attempt>` with
  the workspace and kind, the outbox relay under one `outbox-<uuid>` per pass; the thread's context is restored, also
  after a failure.
- `AuditLabelCoverageTest` (existing) now also covers `WORKSPACE_RATE_LIMITED`; `ReadAccessDenyByDefaultTest`
  (existing) covers the new GET routes' read rule.
- Web: `app/BuildVersion.test.ts` (the profile dialog's build line).

### Independent review of the combined branch `mb14a` — 22 December 2026 (fixed; tested in the run above)

The review of the merged backend and hosting branches found no critical issue. Each finding and its fix:

| # | Finding | Fix |
|---|---|---|
| M1 | One principal could exhaust its workspace's bucket and starve everyone in it; MFA-pending and password-change sessions drew on the workspace; `/api/auth/me` and `/api/auth/mfa/verify` could be refused; the hosted demo's visitors shared one bucket | A per-user bucket (600 a minute, burst 200) is checked before the workspace's, and a token taken from it is given back when the workspace refuses, so a refused request takes nothing. A session still finishing its sign-in (code pending, password change, two-step set-up; `SessionGuard` marks the latter two) has a bucket of its own and never touches the workspace's. `/api/auth/**` is never limited. The `hosted-demo` profile sets `per-session: true`: one bucket per session, no workspace bucket. Workspace, user and session tables are bounded (`max-workspaces`, `max-sessions`), drop idle buckets first and fail open; the record of who was throttled is bounded too. Refusals answer `USER_RATE_LIMITED` or `WORKSPACE_RATE_LIMITED`; a throttled user is recorded once per 10 minutes in the workspace audit trail (`USER_RATE_LIMITED`, web label added). |
| M2 | `SessionGuard`'s `users`/`tenants` query ran before the limiter | **Moved the check earlier** (new `RequestRateLimit` filter, right before `SessionGuard`). Safe because the principal comes from the server-side session, the limit needs nothing the revalidation could change, and a revoked session is counted for at most the one request on which `SessionGuard` ends it (then it is signed out, and signed-out requests are not limited). A revalidation cache was rejected: many code paths bump `session_version` (password, MFA, activation, deactivation, suspension), a missed invalidation hook would delay a revocation, and several API processes cannot share it. `WorkspaceRequestContext` now only sets the logging identity. Still unlimited by design: `/api/auth/**`, whose own attempt limits apply. |
| M3 | `/api/health/ready` blocked request threads on the database | Probes run on a probe thread; the result serves for `cache` (3 s); a request waits at most `answer-wait` (100 ms) for a probe it started, otherwise gets the last known answer (up to 60 s old), or 503 with every check `CHECKING` before the first probe. The bean warms up on `ApplicationReadyEvent`. The disk check moved onto the probe thread too (a hung mount). |
| M4 | A probe hung on a dead connection blocked readiness for good (single-thread executor) | `Connection.setNetworkTimeout` (the timeout) on the probe connection, restored afterwards; a probe past its timeout is `DOWN` (`Timeout`); one older than 3× the timeout is abandoned (thread interrupted, late answer ignored) and replaced on a new thread; at most 4 abandoned probes may live, then no new one starts until one ends. Operator metrics show `checkedAt` and probes started, abandoned and still alive. |
| M5 | The hosted gateway waited for `demo-web`, hence for `demo-api`'s health | `compose.hosted.yaml` drops that `depends_on`; Caddy resolves `demo-web` per request, so a broken demo only makes its own hostname answer 502. |
| L1 | `/api/version` gave the commit and build time to every signed-in user | Workspace administrators and platform operators get `{version, commit, buildTime}`; other roles `{version}`; in the hosted demo (any visitor can pick the administrator persona) nobody gets the commit. The profile dialog shows what it receives (`BuildInfo` fields optional). |
| L2 | An inbound `X-Request-Id` was believed from anyone | Kept only when the connection comes from a trusted proxy (`TrustedProxies`), still validated (a line break or an overlong value is replaced). Caddy sets `header_up X-Request-Id {http.request.uuid}` (both Caddyfiles); nginx passes a well-formed id on, else sets `$request_id` (the gateway is the only container that reaches it and always replaces the client's value). |
| L3 | `init-secrets.sh` could generate a new MFA key next to a key still in `.env`; no temp-file clean-up; naive `.env` parsing | Refuses (exit 2, nothing created) while `.env` or `--env-file FILE` sets a non-empty `MFA_ENCRYPTION_KEY`/`DEMO_MFA_ENCRYPTION_KEY`, unless `--adopt-env-file` or `--new-mfa-key`; `trap` removes the temporary file on exit, INT, TERM and HUP; the parser (awk) handles `export`, double quotes with `\"`/`\\`, single quotes, inline ` # comments`, CR line ends, and never puts a value on a command line. |
| L4 | `APP_RATE_LIMIT_*`, `APP_READINESS_*`, `APP_BUILD_COMMIT` did not reach the api | Passed through `compose.yaml` in `${VAR:-default}` form with application.yml's defaults (readiness and commit also for `demo-api`, whose limit stays the profile's). `Dockerfile.api` already has `ARG GIT_COMMIT` and `-Dgit.commit` (874a550); both compose builds pass `GIT_COMMIT`. |
| L5 | `check-cert-expiry.sh` did not check the host name, accepted an empty verify result, had no timeout without `timeout`, globbed targets | `-verify_hostname` with `-servername` (an IP target `-verify_ip`, no SNI), refuses an openssl without `-verify_hostname`; an empty verify result is `CRITICAL`; a background watchdog kills the handshake after 20 s where `timeout` is missing; `set -f`, targets validated (`host`, `host:port`, `[IPv6]`, `[IPv6]:port`) and kept newline-separated and quoted. |
| L6 | A staging command without `--env-file` used production's `DOMAIN` | `compose.staging.yaml` sets the gateway's `DOMAIN` from `${STAGING_DOMAIN:?set STAGING_DOMAIN in .env.staging …}`, which production's `.env` never sets; `.env.staging` also sets `DOMAIN=${STAGING_DOMAIN}` (compose.yaml requires it). ENVIRONMENTS.md, OPERATIONS.md and `.env.example` say so. |

Test disk threshold: the test profile sets `app.operations.readiness.min-free-disk-mb: 1` (and `answer-wait: 2s`, so
the suite never sees `CHECKING` while a connection to the embedded database opens); `ReadinessTest`'s own instances use
0 or a temporary folder.

Tests written for these fixes, **not run** (tests are on hold):
- `operations.WorkspaceRateLimitTest`: the workspace limit reached by a second user (`WORKSPACE_RATE_LIMITED`,
  `Retry-After`, `requestId`, the user's token given back); **per-user bucket isolation** (one user refused
  `USER_RATE_LIMITED` while a colleague still gets the workspace's tokens; recorded once per user in the workspace
  audit trail, not the platform audit); **`/api/auth/**` exempt** (`/api/auth/me`, `/api/auth/csrf` and
  `/api/auth/mfa/verify` never 429 for a throttled session); a password-change session limited on its own, the
  workspace untouched; hosted-demo sessions of one persona isolated; the token given back on a workspace refusal;
  session buckets never touch the workspace; overrides scale user buckets; bounded workspace and session tables.
- `operations.ReadinessTest`: **readiness does not block** (two answers within 1 s against a database that hangs,
  `CHECKING` before the first probe, one probe thread only, `DOWN` with `Timeout` after the timeout); **a hung probe
  recovers** (a connection attempt that ignores interrupts until released: abandoned after 3 timeouts, a new probe
  finds the database, the stuck one counted until it ends and its late failure ignored); the probe connection's
  network timeout set and restored; answers served from the cache without new probes; settings bounds.
- `platform.RequestLogContextTest`: **a CRLF or overlong `X-Request-Id` is replaced**, so is a well-formed one from an
  untrusted client or with no trusted proxy configured; **the MDC is cleared when the filter chain throws** (answered
  500, and rethrown once committed); `RequestRateLimit` asks the user bucket for a signed-in user and the session bucket
  for a code-pending or marked session, answers 429 with the right code and message, and never limits health probes,
  `/api/auth/**`, operators or signed-out requests.
- `platform.OperationsEndpointsTest`: commit and build time for an administrator and an operator, version only for
  OPERATOR, PLANNER and WAREHOUSE users, nobody in the hosted demo.
- Web: `app/BuildVersion.test.ts` adds the version-only label.

Checks run on 22 December 2026 after the fixes: `spotless:check` (pass), `test-compile` (pass), `npm run typecheck`
(pass), `npm run format:check -w apps/erp-web` (pass), `sh -n` and `bash -n` on `init-secrets.sh` and
`check-cert-expiry.sh` (pass), the three compose files parsed as YAML with Ruby (pass). Not run: the API suite, vitest,
the build, Docker (`docker compose config`, nginx `-t`, Caddy `validate`) and the scripts themselves.

Follow-ups (out of scope here):
- Per-tenant quotas (storage, users, documents) need the MB-4 plan entitlements.
- Error monitoring (Sentry or similar) needs a new dependency and the owner's approval.
- Hosted demo: `/api/auth/demo` has no per-address limit, so a client that keeps starting new demo sessions gets a fresh
  session bucket each time; a per-address bucket for that route (or for hosted-demo sessions) would close it.
- Validate the nginx `map`, the Caddy `header_up` placeholder and `STAGING_DOMAIN` with `nginx -t`, `caddy validate`
  and `docker compose config` on the first staging host.

## Bakery POS Phase 2 lot expiry — 20 December 2026

`bakery2-inventory-expiry` uses the existing lot expiry field. No migration is required. In Inventory → Lots,
use the expiry filter to find expired lots, lots expiring within 30 days or lots without a recorded date.
The lot drawer shows the recorded date. Checkout continues to apply its existing stock and expiry rules.
New stock transfers copy the source lot expiry to each destination lot. A data repair for older transfers that
lost the date remains open.

- Fresh disposable PostgreSQL database migrated through V105. All 11 `TransferAndCountTest` cases passed,
  including warehouse scope, the expiry boundaries for yesterday, today, day 30 and day 31, and preservation of
  expiry on a value-neutral transfer. Spotless passed.
- Web typecheck, Prettier and production build passed. All 446 web tests passed.
- Brave desktop on the disposable workspace: imported three test lots through Opening stock. Verified the expired,
  next-30-days and undated filters, lot search combined with a filter, and the same recorded date in the list and drawer.
- On the updated demo API, posted a transfer of one unit from a two-unit expired lot. Both warehouses showed one unit
  with the original expiry. Restarting against the populated V105 demo validated all 59 migrations.
- Independent review confirmed warehouse scope, expiry retention and value-neutral posting. The exact release code
  (`5765004`) passed [GitHub Verify](https://github.com/rashmithaRKL/ERP/actions/runs/50608821485) and the
  [secret scan](https://github.com/rashmithaRKL/ERP/actions/runs/50608821567).

## Bakery POS Phase 2 product intake (V105) — 19 December 2026

Branch `bakery2-v105-imports` (from `8e591d9`). Migration `V105__product_import_jobs.sql`; no /api/state keys and no demo
seed. Ledger, journal and stock posting code is unchanged: opening lots post through the existing `OpeningStockImport` path.

**Automated results**
- Targeted: `XlsxReaderTest` 5, `ProductImportJobTest` 9, `CsvImportTest` 5 (existing V8 behaviour unchanged) and
  `AuditLabelCoverageTest` 1: 20 tests, 0 failures.
- Full API suite (`npm run test:api`): 981 tests, 0 failures, 0 errors, 1 skipped (the gated load test; baseline on main 966 with 1 skipped).
- Web: 391 tests in 65 files (baseline 386; +5 in `features/admin/imports/mapping.test.ts`); `npm run typecheck`,
  `npm run build`, `npm run format:check -w apps/erp-web` and `spotless:check` pass.

**Load test (10,000 products, gated)**
- Run: `export MAVEN_OPTS=-Xmx512m JAVA_TOOL_OPTIONS=-Xmx512m; node scripts/maven.mjs -f services/erp-api/pom.xml test
  -Dtest=ProductImportLoadTest -Derp.importLoad=true`. Without `-Derp.importLoad=true` the class is skipped, so the normal
  suite stays fast. It builds a 10,000-row XLSX (every 10th row with an opening lot, 1,000 lots), validates it, starts the
  job, drains every chunk and checks the totals: 10,000 items, barcodes and prices, 1,000 lots, a stock-ledger value equal to the
  expected opening value and to the job's opening_value, and balanced journals for the import.
- Result on this PC (Windows 11, embedded PostgreSQL, JVM heap capped at 512 MB), chunk size 100:
  `rows=10000 xlsxBytes=359574 validate=1.1s start=1.5s import=94.4s chunks=63 slowestChunk=2.20s heapBefore=47MB
  peakHeap=126MB`; the test took 127 s. The test loop processed 63 chunks and the scheduled V86 runner the rest.
- With 250-row chunks the import took 88.5 s, but the slowest chunk held the workspace lock for 5.4 s (peak heap 178 MB).
  Each chunk holds the tenant lock, which also serializes POS sales, so the default is 100 rows (about 2 s per chunk).

**Covered by tests**: XLSX shared and inline strings, numbers, booleans, cached formula values, date cells,
sheet choice, size, uncompressed-size and entry limits, `.xls` and DTD refusal; CSV and XLSX templates round trip
(leading-zero SKU and barcode kept as text); header suggestions, synonyms, manual mapping and paste; duplicate SKU,
barcode, lot and variant within the file and against existing records; required fields, unit, category, tax-code and
warehouse lookups, number and date formats; a 450-row chunked import with variants and history; a crash in the middle
of a chunk followed by the V86 retry (no duplicate items, lots or journals); failed rows, the failed-row CSV and a retry
of failed rows only; cancel and resume; an idempotent start; ADMIN only (PLANNER and WAREHOUSE 403), cross-tenant 404, and
an administrator demoted while the job runs.

**Not verified here**: a browser walkthrough (the agent may not start the app; see the click path in the agent report),
a real 10,000-row customer spreadsheet, and Excel files saved by LibreOffice or Google Sheets beyond the generated ones.

## MB-1b runtime/migration database roles — 18 December 2026 (built; security review 21 December 2026, findings fixed; suite run pending)

Branch `phase1-mb1b`. No versioned migration (the grants are a Flyway `afterMigrate` callback). Role model, migrate
step, adoption of older volumes and password rotation: `docs/deployment/OPERATIONS.md`, "Database roles and the migrate
step (MB-1b)".

**API suite under the runtime role** (`npm run test:api`, embedded PostgreSQL 14.15): 1,070 tests, 0 failures, 0 errors, 2 skipped (21 December 2026, branch `phase1-mb1b` @ `5404dc6` merged with main `90aae60`; run with the owner's permission). Every integration
test now connects as `dexlanka_app` (non-owner, no elevated attribute) on a database migrated by `dexlanka_owner`
through the same `SchemaMigrate` code and callback as the compose `migrate` service (`TestDatabase`).
- `RuntimeRoleTest` (7): the API's `current_user` is the runtime role; both roles are NOSUPERUSER, NOBYPASSRLS,
  NOCREATEDB, NOCREATEROLE, NOREPLICATION; the runtime role is a member of no role and owns no relation, function, schema
  or database; full DML on every table and view, no TRUNCATE/REFERENCES/TRIGGER anywhere (checked by name on every table
  with a TRUNCATE guard trigger), no CREATE on the schema, no CREATE or TEMPORARY on the database, read-only migration
  history; 13 DDL/TRUNCATE/SET ROLE/`session_replication_role` probes refused; a table and a sequence created later by
  the owner are usable without a re-grant (no `setval`, no TRUNCATE, no ALTER); a re-run migrate removes a drifted
  `GRANT TRUNCATE`; the callback refuses a BYPASSRLS role, a member of the owner, a member of a superuser role, a missing
  role and the owner itself, and the role name is checked before any SQL. After the review (below): views are SELECT-only
  (checked by catalogue, a write through the updatable `machine_downtime` view is refused, a drifted view grant is
  removed by the next migrate), and members of `pg_monitor`, `pg_read_all_data` and `pg_signal_backend` are refused.
- `RuntimeRoleCheckTest` (6, added after the review): the runtime role passes; the migration role, the superuser, a
  BYPASSRLS role and a member of the migration role are refused with the reason; the check is inactive in the test
  context and declared for `!demo & !test`; `application.yml` defaults to `dexlanka_app` with Flyway off and the demo
  profile turns Flyway on.
- `SchemaMigrateSettingsTest` (3): environment and `*_FILE` secrets, role-name validation, password never printed.
- Changes the runtime role forced, all test-only (no production code needed DDL, TRUNCATE, temporary tables, sequence
  resets or ownership): nine scratch-schema migration tests now migrate as the owner into a schema with runtime default
  privileges (`scratchSchema`), and `TaxAccountMigrationTest`'s `VALIDATE CONSTRAINT` runs as the owner; twelve tests
  that switched triggers off with `session_replication_role` (demo-tenant clean-up in ten demo seed tests, planted holds
  in `CreditControlTest`, a damaged journal in `PeriodCloseChecklistTest`) use the test-only superuser helper
  (`withTriggersOff`, `removeTenant`); `AuditTruncationTest` now asserts "permission denied" for the runtime role and the
  V85 guard message for the owner.
- Merge with main on 21 December 2026 (V98–V105 tests and MB-27g), the same treatment, again test-only: seven more
  migration tests (`ReferenceIndexMigrationTest`, `PosControlMigrationTest`, `DocumentSnapshotMigrationTest`,
  `PosShiftRecoveryMigrationTest`, `BackdatingMigrationTest`, `PosReceiptRecoveryMigrationTest`,
  `RetailItemTypesMigrationTest`) and the `LegacyWorkspace` helper of the three V100 backfill tests migrate into owner
  scratch schemas, with `DROP INDEX` as the owner; the `LegacyWorkspace` copy and `force`, `RetailDemoSeedTest`'s
  clean-up and the planted rows in `PosReceiptRecoveryTest` and `PosShiftRecoveryTest` use the superuser helper
  (`TestDatabase.Access` now carries the helpers so classes outside `IntegrationTestBase` can use them);
  `PostedHistoryTruncationTest`, `DocumentSnapshotTest` and `ReferenceIndexMigrationTest` assert "permission denied" for
  the runtime role and the guard message for the owner (in a rolled-back owner transaction on the shared schema);
  `RuntimeRoleTest` checks every V85/V98/V100 guarded table by name plus V102's two. `TaxDemoSeedTest` took main's
  isolated context. The MB-27g race helper (`pg_stat_activity`, `pg_blocking_pids`) needs nothing: every connection in
  it is the runtime role. No production code added since 18 December needs DDL, TRUNCATE, temporary tables, sequence
  resets or ownership (V98–V105 services, demo seeds, imports, receipt recovery, backdating); V98–V105 contain no
  statement the non-superuser migration role cannot run.

**PostgreSQL 17 rehearsal of the Docker path** (this PC's PostgreSQL 17 binaries, two throwaway clusters in a temporary
folder on ports 55433/55434; the Windows service was not touched; script outside the repository):
- New volume: `10-dexlanka-roles.sh` (run with Git Bash and `psql` 17, `POSTGRES_USER=postgres`) created both roles and
  the database; a second run was idempotent; equal passwords were refused; a `DEXLANKA_RUNTIME_PASSWORD_FILE` secret set
  the new password and the old one was then refused; no password appeared in the server log; a role without a grant
  cannot connect to the database. The migrate step, launched exactly as the compose service does
  (`java -Dloader.main=lk.dexlanka.erp.deploy.SchemaMigrate -cp erp-api.jar …PropertiesLauncher`, the packaged jar), applied
  51 migrations to v97 as `dexlanka_owner` and ran the callback; a second run applied 0 and re-granted. As
  `dexlanka_app` over scram: not elevated, owns nothing, 0 relations with TRUNCATE/REFERENCES/TRIGGER, no schema CREATE,
  no TEMPORARY; CREATE TABLE, CREATE TEMP TABLE, TRUNCATE, ALTER, DROP, writes to `flyway_schema_history` and
  `SET ROLE dexlanka_owner` refused; INSERT and UPDATE worked.
- Volume created before MB-1b: a cluster whose bootstrap superuser is `dexlanka`, migrated to v97 as that superuser
  (the old behaviour) and holding a tenant row. The script (`POSTGRES_USER=dexlanka`) adopted it: 214 tables and
  views and 126 functions re-owned to `dexlanka_owner`; the migrate step applied 0 migrations and granted; the same
  runtime checks passed and the old row was readable.

**Also checked:** `docker compose config` (CLI only, no daemon) accepts `compose.yaml` and
`compose.yaml` + `compose.hosted.yaml` with placeholder values and refuses a missing `DATABASE_RUNTIME_PASSWORD` (18
December, before the review moved the passwords to secret files);
`bash -n` / `sh -n` on the init and backup scripts; Spotless.

**Independent security review (21 December 2026, a separate agent; no critical or high findings).** Fixed on the branch
after the merge with main; Spotless and `test-compile` pass; no test, build or `docker compose config` was run for these
fixes (tests on hold by the owner; no Docker CLI on this Mac):
1. *Medium, superuser fallback:* `application.yml` defaulted to `DATABASE_USER=dexlanka` with Flyway on. Now
   `dexlanka_app` with Flyway off; `application-demo.yml` turns Flyway on for the embedded demo (test profile unchanged).
   New `lk.dexlanka.erp.deploy.RuntimeRoleCheck` (active outside `demo` and `test`) refuses to start when `current_user`
   is a superuser, has BYPASSRLS, owns a relation in the schema directly or through a role, or is or belongs to the
   schema or database owner; `RuntimeRoleCheckTest`.
2. *Medium, adoption left the old superuser's password with the API's old value:* adoption step 3 in OPERATIONS now
   rotates it (`\password dexlanka`, then the secret file). `pg_hba.conf` guidance added (no superuser over TCP, the ERP
   roles limited to their database); documented, not wired into compose, not run.
3. *Callback memberships:* the callback now refuses any membership of the runtime role (`pg_auth_members`), which covers
   predefined roles and `INHERIT FALSE`/`SET TRUE` grants; `RuntimeRoleTest` covers `pg_monitor`, `pg_read_all_data` and
   `pg_signal_backend`.
4. *Cluster databases:* `10-dexlanka-roles.sh` revokes `PUBLIC`'s `CONNECT` and `TEMPORARY` on `postgres` and
   `template1`.
5. *Views:* grep confirmed the API only reads `machine_downtime`, `lot_genealogy_links` and `tax_rate_periods`; the
   callback grants them `SELECT` only and checks it as a postcondition. `security_invoker` needs PostgreSQL 15: recorded
   as an MB-1c note in `docs/database/MODEL.md` instead of code.
6. *Password statements in the log:* the init script sets `log_min_error_statement = panic` before `ALTER ROLE … PASSWORD`.
7. *Passwords in container environments:* compose `secrets:` (files in `./secrets` or `DATABASE_SECRETS_DIR`, gitignored)
   for all six database passwords, delivered through `POSTGRES_PASSWORD_FILE`, `DEXLANKA_*_PASSWORD_FILE` and
   `DATABASE_MIGRATION_PASSWORD_FILE`; the API reads `/run/secrets/DATABASE_PASSWORD` as a Spring config tree
   (`SPRING_CONFIG_IMPORT`). `.env.example` and OPERATIONS updated. Both compose files parse (SnakeYAML) and every
   service's secret is declared; `docker compose config` was not run here.
8. *Restore:* `restore-recovery.sh` revokes `PUBLIC`'s `CONNECT` and `TEMPORARY` on the recovery database; OPERATIONS says to
   pass `-e DEXLANKA_DATABASE=<recovery db>` to the init script to re-own it (without it the script works on `dexlanka`).
9. *Callback header:* corrected: the callback runs after the versioned migrations have committed, in its own
   transaction.

**Only a real Docker run can prove:** the postgres image running the script from `/docker-entrypoint-initdb.d` (executed or
sourced, socket-only init server), the TCP healthcheck staying red during init, `service_completed_successfully` ordering
and the API's start as `dexlanka_app` with `SPRING_FLYWAY_ENABLED=false`, the launcher inside the image, the hosted
`demo-migrate` on the internal network, the adoption procedure on a real old volume, and the backup scripts'
`printenv POSTGRES_USER`; since the review also the compose secret files (their permissions for the containers' users,
the API's config-tree import), `RuntimeRoleCheck` passing for `dexlanka_app`, the init script's new `REVOKE`s, and
the `pg_hba.conf` guidance.

## MB-14d supply-chain security — 17 December 2026 (built, awaiting the first GitHub run)

Branch `phase14-ci-supply-chain`. CI, configuration and documentation only; no application code, migration or web file
changed. The settings the owner must apply on GitHub, and the secret-rotation runbook, are in
`docs/deployment/OPERATIONS.md`, "Supply-chain security (MB-14d)".

**Validated on this PC**
- The five new workflows, `verify.yml`, `.github/dependabot.yml` and both compose files parse as YAML (`yaml` 2, installed
  outside the repository). Every `uses:` is a 40-character commit SHA; every workflow has a top-level
  `permissions: contents: read` (CodeQL adds `security-events: write` and `actions: read` on its job only).
- Action SHAs were resolved with `git ls-remote` against github.com (annotated tags dereferenced to the commit). The gitleaks
  archive's SHA-256 was computed and equals the release's published checksum; the Trivy checksum was read from the release's
  `checksums.txt` (the archive was not downloaded).
- `.gitleaks.toml` parses as TOML and every pattern compiles. The two fixture regexes match the real demo and test
  `encryption-key` values; the path patterns match `DevLicenceTool*.java`, the test source trees and `vendor-keys.json` and
  do not match `src/main` Java files. The tracked-file guard from `secret-scan.yml`, run on `git ls-files`, finds no
  forbidden tracked file.
- `npm audit --audit-level=high --omit=dev`: found 0 vulnerabilities (so the new gate starts green).
- Image digests were read from Docker Hub; each is an OCI image index with linux/amd64 and linux/arm64. The compose and
  Dockerfile diff is exactly 7 changed lines (digest suffixes only).
- The CycloneDX plugin 2.9.3 parameters (`projectType`, `schemaVersion`, `outputFormat`, `outputName`, `includeTestScope`,
  goal `makeBom`, phase `package`) were checked in the plugin's own `plugin.xml`. The `sbom` profile is the only change to
  `pom.xml`, inside `<profiles>`, so the default build is unchanged (read, not run).

**Not run here (rules of this task, or only possible on GitHub)**
- Maven, the API suite, the web gates (no web file was touched), Docker builds.
- gitleaks itself: the agent sandbox refused to execute the downloaded binary, so the allow-list was derived by searching the
  repository for fixtures, not by a scan. Expect to adjust `.gitleaks.toml` after the first run.
- Trivy, `@cyclonedx/cyclonedx-npm`, actionlint.

**Only the first GitHub run can prove**
1. All six workflows start, and the job names equal the required-check names listed in OPERATIONS.
2. gitleaks 8.30.1 accepts `.gitleaks.toml` (global `[[allowlists]]` with `targetRules`) and the first pull-request range is
   clean; then one manual full-history run (Actions → Secret scan → Run workflow) to triage old fixtures into `.gitleaksignore`.
3. CodeQL: the `java-kotlin` manual build (`./mvnw … package`) completes within the timeout and the upload is accepted
   (needs code scanning enabled for the repository).
4. SBOM: the profile writes `target/dexlanka-erp-api.cdx.json`; `cyclonedx-npm` 7.0.1 accepts `--omit dev --spec-version 1.6
   --output-reproducible` in this workspace layout; the artifact `sbom-<commit>` holds both files.
5. Trivy: the release download and checksum, the three scans, Docker Hub rate limits, and that no CRITICAL with a fix exists
   today (a first red run would be a real finding, not a workflow defect, unless it fails before scanning).
6. Dependency review (needs the dependency graph) and Dependabot's reading of `compose.hosted.yaml`.
7. `verify.yml` behaves as before with pinned action SHAs.
8. The owner's ruleset, Actions policy and code-scanning settings, and the D24 decision.

## POS pickup monitoring (V95) — 14 December 2026

The API suite ran 875 tests with zero failures or errors and one skip. All 298 web tests, type checking, the production
build, Prettier and Spotless passed.

In Brave, the pickup monitor showed cake orders and a reservation at Front counter and Bakery counter. The Due today
tab listed both pickups scheduled for today, and Overdue listed the cake order whose booking time had passed. The order
opened with its booking notes and advance. Integration tests covered register, type and search filters, paging,
cancellation history and access rules. V95 uses the existing database schema.

## Compact POS and store devices (V94) — 14 December 2026

Claude verified Codex's V94 branch after Codex reached its usage limit. The full API suite ran 874 tests with zero
failures or errors and one skip. All 298 web tests, type checking, the production build, Spotless and Prettier
passed. V94 changes no backend code and needs no migration. It adds the `jsbarcode` 3.12.3 web dependency.

Brave on the isolated demo showed the POS sections under Point of sale in the sidebar at 1440 × 900 and the section
picker at 390 × 844, with no horizontal overflow at either width. A cashier added a product, chose Card and opened
payment review. Complete sale stayed blocked while the card was awaiting approval. After Approve on demo terminal it
showed a simulated approval, and the sale completed as receipt FC-000006. In My shift, Drawer activity recorded a no-sale
opening as PCM-2026-086BE3, and Open demo drawer showed the simulated opening. An admin opened Products → 500ml plastic
bottle → Barcodes → Print label and saw the label stock and copies dialog. No console errors or failed API calls.
Printing to physical receipt, label and drawer hardware was not exercised.

## POS workspace integration (V93) — 14 December 2026

The full API suite ran 874 tests with zero failures or errors and one skip. All 296 web tests, type checking, the
production build, Spotless and Prettier passed. The database requires no V93 migration.

Brave showed Point of sale alongside the other Business links, with the standard page heading, context and tabs.
A Finance-only session showed the review queue under Sessions. A cashier opened a demo register, added a product,
opened a receipt and used Request correction to open Returns with that receipt already selected. New sale restored
the draft cart, and payment review showed Rs. 32.00. The iPhone SE 375 × 667 emulation showed the dark workspace
with the payment shortcut fully above the bottom navigation.

## POS shift monitoring and cash-count review (V92) — 14 December 2026

On macOS the full API suite ran 874 tests with zero failures or errors and one skip. All 296 web tests, the production
build, type checking, Spotless and Prettier passed.

In an isolated Brave demo, the supervisor opened an X report and filtered the live review queue to Front counter.
A demo cashier submitted a blind count of Rs. 4,000 against expected cash of Rs. 5,000. The queue updated without a
reload. The supervisor entered Rs. 4,990 after recounting and approved with a note. The shift left the review queue
and its closed Z report preserved the note and the Rs. 10 shortage. Finance could read a pending report, and the
API returned 403 when that role tried to approve it.

## Cashier terminal and history approvals (V91) — 12 December 2026

On macOS, the API suite ran 873 tests with zero failures or errors and one skip. All 296 web tests, type checking, the
production build, Spotless and Prettier passed.

In Brave, the demo cashier opened New sale, Parked bills, Cake orders, Reservations, Receipts, Returns and My shift
inside the terminal. A parked sale resumed with its items intact. Request correction filled in the selected receipt
number, required an authorized PIN and issued a separate return receipt. The cashier opened a closed shift's Z report
and cancelled a demo reservation after PIN approval and a reason. The cancelled reservation remained in history.

A separate PostgreSQL rehearsal upgraded a seeded V89 database through V91 and matched the IDs, numbers and totals
of all three existing sale receipts.

## Advanced factory operations (Phase 2, V10–V16), Windows merges and Brave checks — 25–27 November 2026

Environment as for the commercial core below (Windows 11, Node 24, Maven 3.9.10 with JDK 21, embedded PostgreSQL 14 for demo and tests, Brave with the Claude browser extension). Features were built by parallel agents in git worktrees in two waves plus an integration pass, merged in migration order (V14 merged after V15 in git, but the live demo database received V14 before V15 on one restart), and every merge was followed by the full gates.

| Step | Commit | Backend tests | Notes |
|---|---|---|---|
| V10 routings, shift calendars, skills, operation tracking | `ae403fc` (fast-forward) | 199 / 0 | Demo database migrated to V10, seed without warnings |
| V11 maintenance and downtime | `9c71ba0` | 225 / 0 | Merge fix: maintenance is refused only where a routed order's operation is in progress (`RoutedOperationMaintenanceTest`); the demo seed pauses and resumes the PK-01 operation around its repair |
| V12 quality: plans, NCRs, dispositions, rework, CAPA | `ecdc624` | 247 / 0 | V11 + V12 migrated the demo database in one restart |
| V13 finite-capacity scheduling | `9a03d6f` (fast-forward), fix `54fe44f` | 268 / 0 | Fix: the capacity heatmap's screen-reader labels widened the page by about 340 px |
| V15 OEE and utilization | `9ce1e36` | 284 / 0 | Live API restart held until V14 was merged |
| V14 genealogy explorer and recalls | `3dd45fc`, fix `adce090` | 294 / 0 | Fix: the recall drawer showed "1 of NaN" customers to notify |
| V16 Phase 2 integration | `a05e4c0` | 303 / 0 | + 30 frontend unit tests (vitest); demo database migrated to V16 |

Every merge also passed `npm run typecheck`, `npm run build` (no chunk-size warning; entry chunk about 215 kB after V16), the vitest suite, `npm run format:check -w apps/erp-web` and `spotless:check`.

Browser checks (demo workspace; no console errors after reload on any checked page):

- Routings & shifts: routing list, drawer and revision compare (R01 → R02, one changed operation); shift-calendar week grid (three shifts on the blow moulders, two-shift plant default, Sunday overtime); skills matrix with an expired licence flagged.
- Shop floor: operation queue per work center with setup timer and skill hints; "Step 2 of 2 · Op 20"; work-center chips count orders without a routing ("incl. 1 order without a routing"). Starting and pausing an operation on IM-02 recorded "Idle → Running (production)" and "Running → Idle (production)" with the order number in the machine history.
- Maintenance: work orders, plans, downtime Pareto and reliability; MTBF on shift working time (BM-01 516.5 h instead of about 704 h on calendar time) with the formula explained. An order without a routing on hold could not resume while a work order ran on its machine ("Machine is under maintenance") and resumed after the work order was completed (checklist results and findings required).
- Quality control: tabs, NCR drawer with scrap and rework dispositions, CAPA with an overdue action.
- Production schedule: Gantt with blocked maintenance/downtime and holidays, selection panel, late and unscheduled orders, capacity heatmap. After operations changed, the page, the Overview and the bell said the published schedule may be out of date; running and publishing a new schedule cleared it.
- Traceability & recalls: lot genealogy graph from a supplier receipt through two production levels to customer deliveries; contained recall with held lots and customer notification status.
- Performance (OEE): plant OEE with availability, performance and quality, trend with today shown as a partial period, loss waterfall, heatmap per work center and day; loss panels aligned with their headings at 390, 760, 1,000 and 1,700 px.
- Attention: the Overview panel, the header bell and the attention center showed the same counts for the administrator (32) and the operator (24, with no purchasing or planning items). Attention links that point to a tab (`/maintenance?tab=plans`) switch tabs on the same page; tabs update the address, survive a reload, and Back leaves the page.
- Roles: the maintenance technician sees the Production schedule read-only (no run, publish or pin actions).
- Phone width: nine new or changed pages at 390 px with no horizontal overflow, measured in a same-origin 390 px frame (this Brave window cannot be resized).

Not verified in this round: real operators and plant data, screen-reader behaviour, scheduler and OEE performance on large data volumes, Docker deployment, backup/restore drills (Phase 3), and creating a VIEWER user for the role check (needs an account the owner approves). Known gaps carried forward: recall containment skips lots already held under another open NCR, and orders without a routing can still run concurrently on one machine.

## Advanced factory operations (Phase 2, V10–V16), macOS re-run — 27 November 2026

Environment: macOS 26.7, Node 24.14.0, Maven 3.9.11 with OpenJDK 21.0.11, embedded PostgreSQL (zonky
`embedded-postgres` 2.1.0) for tests. Run on `main` after the V16 merge (`a05e4c0`), from a clean `npm ci`.

| Check | Result |
|---|---|
| `npm run typecheck` | passed |
| `npm run build` | passed; largest chunk `charts` 414 kB, every chunk below 500 kB before compression |
| `npm run format:check -w apps/erp-web` | passed |
| Frontend unit tests (vitest) | 30 / 0 failures (6 files) |
| `mvn spotless:check` | passed |
| `npm run test:api` (first run) | 303 tests, **1 failure**: `PlanningDemoSeedTest` found 23 demo manufacturing orders after its rollback |
| `npm run test:api` (after the fix below) | **303 / 0 failures**, 3 min 37 s, in the same class order that failed |

Cause of the failure: `SalesDemoSeedTest` (V3) committed the `demo` tenant to the shared test database and left it
there, while every later demo seed test rolls back and expects no demo tenant afterwards. On macOS the sales test runs
just before the planning test; the earlier Windows runs evidently ran them the other way round. The failing test
passed on its own. Fix (test code only): `SalesDemoSeedTest` now removes the `demo` tenant's rows from every table
after it runs, inside one transaction with `session_replication_role = replica` so append-only triggers and foreign
keys do not block the cleanup. No production code changed.

Not verified in this round: the Phase 2 browser walkthroughs in `docs/workflows/ACCEPTANCE.md` (V10–V16 sections),
phone-width layouts of the Phase 2 pages, Docker deployment, backup/restore drills and load targets.

## Commercial core (V3–V9) — 21–25 November 2026

Environment: Windows 11, Node 24.11.1, Maven 3.9.10 with JDK 21, embedded PostgreSQL 14 (zonky) for demo and tests, Brave with the Claude browser extension for visual checks. Work was built by parallel agents in git worktrees and merged in migration order; each merge was followed by the full suite.

| Step | Commit | Backend tests | Notes |
|---|---|---|---|
| Baseline as received (Windows) | `831ebe9` | 21 / 0 failures | macOS `.local/postgres` incompatible (posix shm, `C.UTF-8`); fresh demo DB seeded |
| Frontend + backend restructure (pure refactors) | `b8dadea`, `9870f97` | 21 / 0 | ~110-call API behaviour dump identical before/after |
| V3 sales, V4 item master, V5 inventory | `214fccc`, `1a6aa02`, `4d823dc` | 83 / 0 | V3–V5 migrated the existing demo DB in place |
| V6 procurement, V7 multi-level BOM/MRP, V8 administration | `d799e5e`, `1f20f1b`, `5afee50` | 151 / 0 | MRP incoming supply switched to purchase-order lines at merge |
| V9 integration + frontend polish | `ae80aa8`, `81d6d79` | 174 / 0 | + 8 frontend unit tests (vitest); entry chunk 600 kB → 182 kB, no chunk warning |

Every merge also passed `npm run typecheck`, `npm run build`, `npm run format:check -w apps/erp-web` and `mvn spotless:check`, and the demo API started with all migrations applied and no warnings.

Browser checks (demo workspace, admin persona unless noted; no console errors on any page):

- Sales: multi-line order drawer (lifecycle, per-line dispatch/plan, deliveries with return, linked production, close short); PO-ICP-7790 line shows "40 box × Rs. 1,375 (2,000 pcs)".
- Item master: barcode `14790001000019` opens FG-001 with "1 box = 50 pcs"; semi-finished preform, variant family and categories present.
- Inventory: approved and posted the Rs. 72,750 damage adjustment (created by the warehouse persona) — balanced journal Dr inventory adjustment / Cr raw inventory.
- Purchasing: multi-line order (HDPE 120 bag = 3,000 kg, receipts with QC status, supplier return, match invoice / receive goods).
- BOMs and planning: FG-101 two-level explosion for 1,000 units (1,011 preforms → 24.7695 kg PET resin, Rs. 18,032.64); MRP shows level-1 planned production for SF-001 with pegging and Create MO.
- Administration: users with roles and last sign-in; server-paged audit trail with filters and CSV export.
- Polish: Overview chart marks today as a dashed partial segment; MO drawer shows "WIP cost" and readable activity ("Materials reserved → Released", "WIP 221,301.74"); drawer tables fit at desktop width.

Not verified in this round: phone-width layout of the V9 card tables (the browser window could not be resized), screen-reader behaviour, Docker deployment, backup/restore drills, load/performance targets. Known limitations are listed in each feature's section of `docs/FEATURES.md` and in the agent merge notes.

## Interface motion — 30 October 2026

Executed against the local React workspace and the running PostgreSQL-backed API.

| Check | Result |
|---|---|
| Clean dependency installation | `npm ci --offline --cache .local/npm-cache --include=dev --no-audit --no-fund` passed |
| TypeScript | `npm run typecheck` passed after the final source changes |
| Production web build | `npm run build` passed; app, chart and motion chunks are each below 500 kB before compression |
| Navigation/page transitions | Opened manufacturing, BOM, administration and overview through the application |
| Manufacturing filters | Switching to Draft showed 2 matching records; switching to Active showed 6, with a moving selection indicator |
| Modal entry and keyboard focus | New manufacturing-order dialog focused its product selector; Escape dismissed it through the animated exit |
| Command palette | Opened with focus on the search field; Escape dismissed it |
| Production drawer and nested dialog | Opened `MO-2026-2231E0`, then its output form; the form focused quantity entry |
| Nested labels and focus restoration | Two open dialogs had distinct heading IDs; cancelling output left the drawer open and restored focus to “Record output” |
| BOM component transitions | Added a second material row, removed it and cancelled the draft editor |
| Reduced-motion preference | Selected Reduce motion, reloaded, and confirmed the saved choice and “Reduced motion is active” state |
| Restoring standard motion | Selected Follow device preference; the page reported `data-motion="full"`; the three-stage preview replayed |
| Mobile layout | At 390 × 844, navigation opened, a route selection closed it, the hidden sidebar was inert, and document width equalled the 390 px viewport |
| Browser console | No error entries captured at the end of these checks |

Screenshots: `docs/screenshots/motion-settings-desktop.jpg` and `docs/screenshots/motion-mobile.jpg`. Temporary viewport override was reset after mobile checks. The demo returns to device-controlled motion, not a forced reduced-motion preference.

Scope limits: the device-level reduced-motion branch is implemented but the operating-system preference was not changed during testing. No formal FPS, cross-browser, screen-reader certification or accessibility audit was performed. Current browser checks exercise presentation and cancellation; no new production completion or inventory posting was needed for this interface update.

## Manufacturing foundation baseline — 29 October 2026

The prior implementation ran **21 PostgreSQL integration tests, 0 failures, 0 errors**, including concurrency-safe reservations, idempotent completion, partial WIP reconciliation, immutable BOM approval, exact ratio rounding, cross-tenant denial, restricted self-approval, held-lot dispatch denial, incoming rejection reversal, closed-period rollback, account creation/login, and transactional migration failure rollback. These tests were not rerun for the presentation-only motion update; the backend was unchanged.

The prior browser workflow created `MO-2026-F10B71` for 1,000 units, independently approved it, reserved/issued materials, recorded 400 then 600 good units, passed both final inspections, closed the order and delivered all 1,000 units on `SO-2026-7EA8C4` using two delivery references. After the first posting, WIP was Rs. 10,146 and finished output value Rs. 6,764; after final posting, WIP was zero and cumulative finished output value Rs. 17,910. The final sales row showed 1,000/1,000 delivered.

The backend JAR exists at `services/erp-api/target/erp-api-0.1.0.jar`. Docker deployment, recovery drills, cloud synchronization and commercial Windows installation remain unverified or planned as recorded in the roadmap. Artifact existence is not a production-readiness claim.

## V28 financial statements and period close (2026-12-01, macOS)

- Spotless, web typecheck and format, 56 Vitest tests and the production build passed. The largest build chunk was 414.51 kB, with no chunk-size warning. The full API suite passed 410 tests with zero failures or skips.
- The isolated demo applied migrations through V28 with no startup warnings. Via the Vite API proxy, the finance persona received a comparative profit and loss, a balanced balance sheet with current earnings, cash book balances, and a demo checklist with warnings and completed sign-offs. The planner persona received HTTP 403 for the balance sheet.
- Browser access was unavailable. Visual layout, keyboard interactions, print preview, mobile width and dark mode remain pending, along with the V26/V27 browser walkthroughs.

## V29 finance integration (2026-12-01, macOS)

- Spotless, web typecheck and format, all 56 Vitest tests and the production build passed without chunk-size warnings. The full API suite passed 413 tests with zero failures or skips.
- The new tests verified FINANCE access and denial for other roles, tenant-scoped tax account validation, V29 upgrade of legacy tax references without changing recorded tax lines, and period activity for a backdated posting. The existing posting-date journal API tests also passed.
- Interactive finance-core browser acceptance remains pending until browser access is available.

## Phase 5 first wave (V30–V32), 2 December 2026

- Spotless, web typecheck and format, 63 Vitest tests and the production build passed. The largest
  chunk was 414.51 kB, with no chunk-size warnings. All 422 API tests passed with zero failures or skips.
- The demo used a separate embedded database and applied all migrations through V30 without startup
  warnings. Live smoke checks reconciled 14 days of analytics counts, checked a finished good's 52
  shipment weeks and no-history state, and confirmed both endpoints return 403 for the operator persona.
  The forecast test fixtures cover backtesting and predictions with sufficient history.
- Vite served the analytics, forecast and settings entry routes. Browser control was unavailable, so
  interactive navigation, localization switching, phone layout and visual acceptance remain pending.

## V33 local telemetry, 2 December 2026

- Spotless, typecheck, web formatting, 73 Vitest tests and the production build passed. The complete
  API suite passed 428 tests with zero failures or skips.
- The dedicated Phase 5 demo database migrated from V30 through V33 and the API started without
  warnings. A fictional admin import verified read-only preview, one recorded observation, idempotent
  replay, and duplicate detection on the same file. The work-center status matched its value before
  the import. The planner received HTTP 403 when reading telemetry.
- Vite served the Telemetry imports settings route. Browser control was unavailable, so the interactive
  upload, visual review and phone layout remain pending.

## V34 Phase 5 integration, 2 December 2026

- Merged on `phase5`: shareable analytics dates (`e8923c6`), work-center telemetry history (`4722888`, migration
  V34 adds the `telemetry_observations_machine_recent` index) and shareable forecast filters with forecast links
  (`e0422b1`). Codex started all three; Claude Code finished them while Codex was at its usage limit.
- Spotless, typecheck, web formatting, 98 Vitest tests and the production build passed. The complete API suite
  passed 433 tests with zero failures or skips. `TelemetryObservationsTest` covers the work-center filter,
  cursor scoping, tied receive times, every role's read access, cross-tenant 404s, malformed ids and the
  V34 migration record.
- The Phase 5 demo on 8080/5173 upgraded its dedicated database from V33 to V34 and started without warnings.
  Local smoke checks verified the planner's analytics date window and linked item forecast, admin work-center
  filtering and cursor isolation, and operator access to one work center's history with HTTP 403 for unfiltered
  history. All three shared web routes served the app shell. Interactive browser acceptance remains pending.

## V37 site and warehouse access, 3 December 2026

- Built on upstream `main` at `0486083`. Sites retain the existing factory IDs, including the
  IDs used by V36 signed licences. Company-wide access remains the default.
- Spotless, web typecheck, formatting, 124 Vitest tests and the production web build passed.
  The focused V37 test run and API packaging passed with 14 tests, covering tenant-safe grants,
  revoked sessions, licence enforcement, scoped lookups and count replays. A fresh local demo
  database applied 28 Flyway migrations through V37 and loaded the fictional scoped account.
- At 390 px, Chrome confirmed the site editor retains the licence site ID, the scoped shell
  redirects a company-wide URL to inventory without issuing a company state request, and a
  warehouse user can start a count and send it for review. The API refused scoped posting and
  excluded stock outside the grant. Removing a grant revoked the user's open session and
  a fresh sign-in showed an empty warehouse list.
- At desktop width, Chrome verified the dark theme, keyboard tab selection, ledger layout and
  switching between the administrator and scoped demo personas through the profile menu.
- The complete API suite recorded 549 tests, with 548 passing and one Windows-only test skipped
  on macOS. The OpenAPI JSON and the path parameters for the three new routes were checked.

## V41–V42 wider Phase 4, 3 December 2026

- Updated `phase5` from upstream `main` at `0486083`. V41 adds Sri Lanka statutory tax review and
  supplier withholding. V42 adds workspace provisioning, operator MFA, plans and entitlements.
- Spotless, web typecheck and formatting passed. All 125 web tests passed and the production build
  reported no size warning. OpenAPI path parameters and references were checked for 25 operations.
- Chrome at desktop and 390 px verified tax version preview and application, the persisted version
  history, the seeded withholding certificate, CSV download, keyboard dismissal, and the review
  schedule. The local operator console opened workspace history, plans and audit without making a
  tenant state request. It provisioned a disposable workspace from the narrow dark-mode layout.
- The browser switched from the operator console to the trial workspace. It verified the
  subscription screen, direct-route module hiding, absence of restricted state keys and the
  expired-trial banner. Live API smoke verified expired-trial write denial and continued reads,
  first-administrator credential replay and reissue, the permanent claim lockout, and session
  revocation after suspension and reactivation. All account and tax data used for QA was fictional.
- The complete API suite recorded 558 tests, with 557 passing and one Windows-only test skipped on
  macOS. The API package built. Its separate demo database applied all 29 Flyway migrations through
  V42 in order, including V36 licensing followed by V41 and V42. The demo used its expected
  development licence settings.

## V37 and V41–V42 merge, 3 December 2026 (Windows)

- `origin/phase5` (V41 statutory tax, V42 provisioning and subscriptions) merged onto `main` with V37 site and
  warehouse access; both based on `0486083`. Sixteen files conflicted; `.openapi/openapi.json` was merged
  structurally from the three index stages. The fresh test database applied the migrations in order (V36, V37,
  V41, V42).
- Combined checks: the session guard revalidates the principal (deactivation, session version, suspended
  workspace), keeps operators and workspace users apart and applies the two-step code, forced password change and
  two-step set-up gates; then the warehouse scope, the entitlement and the licence read-only interceptors run in that
  fixed order. `inventory.ScopedSubscriptionAccessTest` proves a scoped account keeps its scope, sees its plan and an
  ended trial on `/api/auth/me`, gets `SUBSCRIPTION_EXPIRED` for a count write, `WAREHOUSE_SCOPE_REQUIRED` for
  company-wide and unentitled routes, `OPERATOR_ONLY` for the console, `PASSWORD_CHANGE_REQUIRED` before anything
  else, and loses its session when the workspace is suspended. `RoleAccessMatrixTest` now covers the site access
  directory, the V41 statutory reads and the closed operator console.
- Fixes found while merging: the V42 lot drawer called `useWorkspace()`, which throws in the V37 scoped inventory
  (no company-wide workspace); the scoped inventory ignored an ended trial; the two new interceptors shared order -1;
  the demo persona map and the OpenAPI persona enum missed the other side's personas; test sign-ins of both
  features shared one client address and tripped the 10-per-minute sign-in limit (429).
- Gates: the complete API suite ran 572 tests with no failures or skips; Spotless, web typecheck, Prettier, 137
  Vitest tests and the production build passed, the build without a chunk-size warning. Browser acceptance of the
  merged demo is still to do: a demo database that applied V41–V42 without V37 (the `phase5` demo) must be
  recreated, because Flyway refuses the lower V37 out of order.

## V43 browser write queue, 4 December 2026

- Updated from upstream `main` at `849fc01`. That baseline integrates V37 and V41–V42 and
  reserves V43 for the LAN write queue. The V43 demo applied 30 migrations through V42.
  V43 uses the existing idempotency records and adds no Flyway migration.
- Spotless, API packaging, web typecheck, formatting and production build passed.
  All 155 Vitest tests passed. The complete API suite ran 575 tests with 574 passes,
  zero failures or errors, and one Windows-only test skipped on macOS.
- In Chrome at 390 px, a fictional scoped account saved count quantities during a simulated
  outage. The pending write survived a reload. Dropping the response after the server saved
  the quantities forced an identical body and key to replay without changing the entry version.
  A stale save reached the review panel and left a newer count intact. Switching to a different
  account kept the earlier queue out of that workspace and stopped delivery.
- Chrome on desktop replayed one shop-floor quantity report and showed a queued notice during
  the outage. Two tabs sharing native IndexedDB received a single lease for the oldest write.
  An expired lease could be reclaimed, and the stale sender could not settle it.

## V44 Windows installer, 4 December 2026 (macOS)

- Codex built V44 (`4a47940`: WinSW services, LAN firewall, Inno Setup wizard, release builder and the
  `windows-package` JAR that serves the web app and API on one origin). Claude verified and hardened it
  (`da3c5c0`, `f14c0da`, `46457ab`): setup now checks the payload against `bundle-manifest.json`,
  the administrator email and `-LanSubnet` (`/8`–`/32`) are validated before any change, HTTPS health
  checks enable TLS 1.2 in Windows PowerShell 5.1, the signing command refuses literal quotes, and the
  packaged web CSP allows the print frame's inline styles and sends `Referrer-Policy: same-origin`.
- Spotless, `-Pwindows-package clean package` (BUILD SUCCESS on macOS; 119 web files in the JAR), the
  complete API suite (585 tests, zero failures, one Windows-only skip), 155 Vitest tests, typecheck, web
  format, the production build without a size warning, and `npm run test:installer` (21 tests with
  fabricated Java, PostgreSQL, WinSW and JAR inputs; no vendor downloads) passed. A staging run of the
  real JAR with fake vendor inputs succeeded.
- Not run: anything that needs Windows. The clean Windows x64 checklist is in
  [ACCEPTANCE](workflows/ACCEPTANCE.md#windows-installation-acceptance-v44); the release stays unsigned
  until the owner supplies a signing certificate.

## V45 Phase 3 integration, 4 December 2026

- Added queue regressions for replay across MFA and subscription renewal and for cached
  responses after warehouse access is revoked and restored. The 23 focused API tests
  passed. The complete API suite ran 587 tests with 586 passes, no failures or errors
  and one Windows-only PowerShell parser test skipped on macOS. V45 adds no migration,
  state contribution or demo seed.
- The Windows setup changes scope the PostgreSQL initializer's temporary file access and
  check executable startup before preparing a fresh installation. The installer accepts
  unattended input and the installed-server check reports service, ACL, network, web
  and schema results without reading the bootstrap password.
- Spotless, typecheck, web formatting, all 155 Vitest tests and the production build
  passed. The Windows-package JAR staged with fabricated vendor inputs. The Python
  builder suite passed 21 tests on macOS and skipped the real Inno Setup compiler test.
- A fresh packaged demo on macOS applied 30 migrations through V42. In Chrome at
  390 px, a count survived an offline reload and the browser replayed the same body and
  idempotency key after an intentionally lost response. The count was recorded once.
  A stale quantity entered review, and a different account could neither see nor send
  the queued write.
- Clean Windows acceptance still needs approved vendor inputs and a disposable host.
  Signing, LAN client access, upgrade rollback, reboot and restore drills remain release checks.

## V46–V48 settlement and collections, 4 December 2026

- Integrated customer refunds and invoice write-offs, dunning, and supplier refunds and
  write-offs from the three feature worktrees. Reconciled the shared approval policies and
  gave customer and supplier write-offs separate attention groups. The combined state uses
  slots 5600, 5700 and 5800, with demo seed offsets +460, +470 and +480.
- Spotless, web typecheck, Prettier, all 174 Vitest tests, the production web build without a
  size warning, the packaged JAR and 21 installer-source tests passed. All 36 focused finance
  API tests passed.
- The packaged demo on macOS used a fresh PostgreSQL data directory. It applied 33 migrations
  through V48 and loaded both settlement seeds and the dunning run.
- Chrome opened customer and supplier refund drawers, recorded and reversed a refund for
  each, and confirmed that each original advance balance was restored. The finance persona
  could not approve its own customer write-off. The administrator approved both seeded
  customer and supplier write-offs. At 390 px, a dunning letter loaded with its recorded
  credit hold. Browser assets and API calls stayed on one origin and the test recorded no
  page errors or CSP violations.
- The complete API suite ran 623 tests with 622 passes, no failures or errors and one
  Windows PowerShell parser test skipped on macOS.

## V43–V48 merge and browser acceptance, 5 December 2026 (Windows)

- `main` was fast-forwarded through V43 (LAN write queue) and `phase3-v45` (V44 installer, V45 integration), then
  `phase4-v46` (V46 customer refunds and write-offs, V47 dunning, V48 supplier settlements) was merged onto it. Both
  sides carry V44; only documentation conflicted and both sides were kept. The new `/api/receivables/**`,
  `/api/dunning/**` and `/api/payables/**` routes and their state sections belong to the FINANCE module in
  `entitlements/modules.json`.
- Gates on the merge: the complete API suite ran 625 tests with no failures, errors or skips; Spotless, web typecheck, Prettier, 174 Vitest tests and the production
  build (entry 133 kB) passed.
- The previous demo database no longer started after an unclean shutdown (PostgreSQL could not find a valid
  checkpoint record; the embedded demo cluster runs without `fsync`). It was set aside unchanged and a fresh demo
  database was created: Flyway applied all 33 migrations up to V48 and every demo seed ran without a warning.
- API checks per demo persona: admin and finance read V46–V48 refunds, write-offs, dunning runs, levels and holds;
  the planner reads supplier refunds only (`403` for customer refunds and dunning); warehouse is refused finance
  reads; the scoped persona sees one warehouse and gets `WAREHOUSE_SCOPE_REQUIRED` elsewhere; the trial workspace
  gets `MODULE_NOT_ENTITLED` for finance; the platform operator gets `OPERATOR_FORBIDDEN` for workspace data and
  tenant users get `OPERATOR_ONLY` for the console.
- Brave (desktop 1280 px and phone 390 px, no horizontal overflow, no failed requests, no console errors):
  Receivables → Refunds, Write-offs and Collections; Payables → Refunds and Write-offs. V46 cycle: the finance
  user's own write-off shows no approval action and `POST …/approve` returns `409` ("A different authorized person
  must approve this document"); the administrator approved and posted it (invoice open balance to Rs. 0) and
  reversed it with a reason (balance reopened at Rs. 286,433.20). V43: with every API call failing, a count entry
  saved as "1 write in the queue", stayed in IndexedDB (`dexlanka-offline-queue`) and blocked **Submit for review**;
  after reconnecting the queue emptied, submit was enabled again and the server recorded the quantity once. V42:
  operator console (workspaces, plans, audit) at both widths and kept on `/operator`; the trial workspace shows
  only core, sales and purchasing pages, "Not included in your plan" on finance pages and 14 trial days on
  Administration → Subscription. V37: the scoped persona is redirected from `/accounting` to its one-warehouse
  inventory at both widths.

## V59 accessibility, 6 December 2026

- Chrome reproduced a forecast table that exposed only eight of 16 fixture weeks with no
  page controls. The updated packaged app exposed all 16 weeks by keyboard. Week and
  quantity sorting used chronological and numeric order, and the horizon survived reload.
- Text contrast for the shared muted token was at least 4.57:1 in light mode and 4.94:1
  in dark mode against the background, surface and soft surface tokens. The keyboard
  outline was visible on the forecast sort control and its minimum contrast against
  those surfaces was 4.60:1 and 6.39:1 respectively. Forecast and telemetry pages fit
  at 390 px. [WCAG text contrast guidance](https://www.w3.org/WAI/WCAG22/Understanding/contrast-minimum.html)
- Chrome exposed distinct telemetry names and descriptions, including a live file
  description. Keyboard preview left the observation list unchanged and confirmation
  recorded one fictional event. The operator received a 403 from the forecast endpoint.
  The test reported no page errors or content security policy violations.
- Chrome retained the Sinhala preference through reload and switched the document language
  back to English. The work-center drawer returned focus to its opener on Escape. Both
  personas could read the observation, and the manage action appeared for the administrator.
- A fresh packaged demo applied 33 migrations through V48. The analytics date range
  survived reload and daily counts matched reported totals. V59 adds no Flyway migration,
  state section or demo seed.
- Spotless, web typecheck and Prettier, all 175 Vitest tests and the packaged production
  build passed. The complete API suite ran 625 tests with 624 passes and one Windows-only
  PowerShell test skipped on macOS.

## V60 operational health monitor, 6 December 2026

- Five Node CLI tests passed. Fixtures verified the anonymous health request,
  redacted errors, refusal to follow redirects, body size and request time limits,
  configuration validation, and one outage and recovery per sustained failure.
- Against the packaged demo on loopback, the monitor emitted an outage before
  startup, a recovery after the API connected to PostgreSQL, and another outage
  after the API stopped. The one-shot probe exited 0 while the API was up. The
  fresh demo applied 33 migrations through V48.
- Web typecheck, Prettier, all 175 Vitest tests and the production web build passed.
  Prettier also checked the two monitor scripts.
- Spotless passed and the API suite ran 625 tests with 624 passes and one
  Windows-only PowerShell test skipped on macOS.

## V61 customer invoice printing, 6 December 2026

- The packaged demo applied 33 migrations through V48. Chrome at 1280 px and
  390 px opened the print document from an issued invoice by keyboard. Paid
  invoices offered the same action, while draft and cancelled invoices did not.
  Printing made no write requests. The planner received HTTP 403 on the invoice.
- The demo's one-page A4 PDF retained the recorded LKR 216,600.00 net, 38,988.00
  tax and 255,588.00 invoice total. A four-page, 48-line fixture retained every
  line in order, including a long description and Sinhala and Tamil text. The
  item table repeated its headings, the invoice number and pagination appeared
  on all four pages, and the tax breakdown and totals appeared once. All five
  rendered pages were visually inspected.
- Typecheck, Prettier, 179 Vitest tests, the production web build, the packaged
  build and Spotless passed. The API suite ran 625 tests with 624 passes and one
  Windows-only PowerShell test skipped on macOS.

## V62 backup and restore-drill monitoring, 6 December 2026

- The packaged JAR ran the check with a temporary status file in a path containing
  spaces. It returned exit 0 for a recent backup and passed drill, 1 for missing
  status or a recorded failure, and 2 for a bad threshold. Custom age limits
  flagged both overdue records. The packaged `status` command wrote the simulated
  drill and failed backup records and could still show the status afterward.
- Five focused CLI tests covered read-only operation, stale and failed attempts,
  missing, incomplete and future-dated records, unreadable and oversized files,
  redacted output and invalid options. Fixtures used fictional records.
- Web typecheck, Prettier, all 179 Vitest tests, the production web build and the
  packaged build passed. The CLI smoke run used macOS. Windows scheduling and
  alert routing remain deployment acceptance steps.
- The API and Spotless gates passed. The API suite passed 629 tests and skipped
  one Windows-only PowerShell test on macOS. All five HTTP monitor tests passed.

## V63 Ask ERP and OpenRouter, 6 December 2026

- Five assistant tests covered the free-only OpenRouter request against a localhost
  fixture, rate-limit fallback, tenant isolation, restricted warehouse and analytics
  access, CSRF, local help and period comparisons. The mock request used a fixture
  key and zero price caps.
- Brave verified keyboard entry and focus return, help and evidence links, a
  real demo lot lookup, navigation to a manufacturing-order drawer, and an
  operations comparison at 390 px using a plain-English prompt. The packaged
  demo applied 33 migrations through V48 and ran with the API key empty.
- All 179 web tests, typecheck, Prettier, the production web build and the
  packaged build passed. The live OpenRouter call can be checked after a key is
  installed.
- Spotless passed. The API suite passed 634 tests and skipped one Windows-only
  PowerShell test on macOS.

## V64 OpenRouter model switching, 6 December 2026

- Checked the requested IDs against the public OpenRouter catalog and provider
  documentation. The pool includes 13 named text-chat models and the free router.
  The specialist IDs are listed by their required API operation.
- The launcher fixture verified that it loads the assistant settings from an
  ignored `.env` and preserves explicit process values. The key authenticated
  against OpenRouter. Brave served a built-in help question from the packaged
  demo through `nvidia/nemotron-3-ultra-550b-a55b:free` and showed the model ID.
  The demo sent no live ERP facts or user-entered question text.
- Local provider fixtures verified switching after HTTP 429 and a truncated
  answer, selecting the last successful model for the next question, capping
  retries, retaining zero-price caps, and stopping on invalid credentials.
  The privacy tests verified built-in help and live fact request separation.
- Typecheck, web and script Prettier checks, 179 Vitest tests, the launcher
  fixture, the production web build, and the packaged build passed.
- Spotless passed. The API suite passed 636 tests with one Windows-only
  PowerShell test skipped on macOS.

## V49–V53 (renumbered V79–V83 on 11 December 2026) merge and browser acceptance, 6 December 2026 (Windows)

- **Merge:** V49 year-end close, V50 bank reconciliation, V51 costing variances, V52 workforce and HR basics
  and V53 industry starter packages merged onto `main` in migration order with Codex's V59–V65 (no
  migrations). Cross-feature tests added: `demo/DemoSeedChainTest` (every demo seed in runner order, no seed
  WARN, previous fiscal year closed with one closing journal, reconciliations, costing data, workforce and
  industry seeds, no postings into the closed year, every journal balanced),
  `accounting/YearEndAndBankReconciliationTest` (year lock and reconciliation locks together, reopen, bank
  charge/interest journals in closed years and periods), HR denials in `RoleAccessMatrixTest`, and the
  WORKFORCE module in `ProvisioningIntegrationTest`. The bank-statement import preview is a read-only
  preview in `EntitlementInterceptor.READ_PREVIEWS` (`BankingAccessTest`).
- **Gates on the merged commit:** `npm run test:api` 740 tests, 0 failures, 0 errors; `spotless:check`;
  `npm run typecheck`; `npm run build` without a chunk-size warning; `npm run test -w apps/erp-web` 211
  tests; `format:check`.
- **Demo database:** the existing v48 demo database migrated to v53 (five migrations) with no seed WARN.
  API checks per persona: finance sees fiscal year 2025/26 closed with `YE-2025-26` and 2026/27 open, one
  bank account with 8 unmatched lines, 10 standard cost versions and 20 order variances; HR sees 13
  employees, 1 timesheet and 1 leave request awaiting approval and gets 403 on year-end, costing and
  banking; planner reads costing but not year-end, banking or industry packages; the trial workspace gets
  `MODULE_NOT_ENTITLED` for workforce and banking.
- **Brave (1280 px and 390 px, dark theme):** Accounting → Year-end (year list, draft label, annual
  statements for 2025/26 with comparatives, every reconciliation "Agrees", profit Rs. 9,741,389.60),
  Bank reconciliation (balances with difference Rs. 0, explained suggestions), Standard costs & variances
  (planner), Workforce (HR: my time, attention tiles, roster with one crew gap), Administration → Industry
  packages (cards, applied 1.0.0 and newer 1.1.0, Food and beverage preview with section selection and
  "Apply 50 records", closed without applying). No horizontal page overflow at 390 px on any new tab and
  no console errors. One defect found and fixed: the roster grid header used the table-head text colour
  as its background in dark mode, which made the day headers unreadable.
- **Not verified in the browser:** the write flows (closing journal approval, finalising a reconciliation,
  approving a standard, timesheet and leave approvals, applying a package); they are covered by the
  integration tests listed above.

## V65 Ask ERP conversations and reviewed actions, 6 December 2026

- In Brave, a help question showed numbered workflow steps and a source link.
  The OpenRouter explanation for the stock question came from
  `liquid/lfm-3-1.7b:free`. When the models were busy on a separate question,
  the local ERP guidance and source were available. The stock link opened
  Inventory Lots, and reopening Ask ERP restored the conversation history.
- An operations chat retained both turns and resolved “What about last week?”
  to the correct dates. The answer displayed the export control and a source
  link with those date filters.
- A cycle-count request opened a review with the active warehouses and kept
  confirmation disabled until a warehouse was selected. Browser verification
  stopped at review. The API integration test verified that asking creates no
  count, an unauthorized user is denied, and repeating an authorized command
  with the same key creates one count.
- Brave's 393 × 852 phone preset showed the composer, close button and task
  suggestions inside the visible viewport after the mobile layout adjustment.
- Typecheck, Prettier, the final production web build, 179 web tests and
  Spotless passed. The API suite passed 637 tests and skipped one Windows-only
  PowerShell test on macOS.

## V66 Ask ERP reply presentation, 7 December 2026

- Brave showed a live OpenRouter stock explanation at the top of the reply,
  followed by numbered steps and the Inventory Lots source. **Copy answer**
  reported success when used by keyboard.
- The operations comparison opened at the question and main answer. The five
  ERP facts were visible in separate rows with their exact values, CSV export,
  date-filtered sources, and the checked timestamp.
- Two formatter tests covered headings, paragraphs, lists, emphasis, and
  treating model HTML and links as text. Typecheck, Prettier, the production web
  build, all 181 web tests, and Spotless passed. The API suite passed 637 tests
  and skipped one Windows-only PowerShell test on macOS.

## V67 adaptive ERP workspace, 7 December 2026

- Brave's 393 × 852 iPhone 16 preset showed the translucent bottom dock. The
  All pages sheet filtered to Traceability and opened it by keyboard.
- The 412 × 924 Pixel 9 preset showed the Android navigation bar and inventory
  record cards. The warehouse sort remained available and could be selected.
- The Galaxy Z Fold 6 preview switched from the 412 px cover layout to the
  744 px folded layout. The two segments held navigation and inventory on
  separate sides. The full inventory total and Ask ERP controls were visible.
- The iPad mini used the rail at 768 × 1024 and 1024 × 768. Inventory remained
  selected after rotation. Production opened from the rail and the new order
  form opened for review. Closing emulation restored the desktop sidebar.
- Typecheck, Prettier, 183 web tests, the final production build, and Spotless
  passed. The API suite passed 637 tests and skipped one Windows-only
  PowerShell test on macOS.

## EP-1a–d integration checkpoint, 11 December 2026

The EP-1 implementation log records the combined run on `93fbb2f`, the same tree as the `phase1-ep1` merge
`dd60eb9`. It covers read gating and cost fields, the audit and sign-in changes (V68), ledger, close and credit
controls (V69), and recall holds, BOM approval and cycle counts (V70).

| Gate | Recorded result |
|---|---|
| `npm run test:api` | 701 tests run, 0 failures, 0 errors, 1 Windows-only PowerShell test skipped |
| `npm run test -w apps/erp-web` | 198 passed across 37 files |
| `npm run typecheck`, `npm run format:check -w apps/erp-web`, Spotless | Passed |
| `npm run build` | Passed without a chunk-size warning |

EP-1e entered integration after this run. In the isolated demo in Brave, the sales customer picker displayed matching
customers, showed an empty result after typing, and accepted a keyboard selection. The Inventory Lots Warehouse
header returned ascending and descending warehouse order. The focused API suite also checked partner 300 among 1,000
partners and exact ordering across all pages of 1,005 lots. A separate request through the compiled demo's API proxy
found both customer 300 and supplier 300 after loading a fixture with 1,000 customers and 1,000 suppliers. Both were
outside the 250 partner rows in the planner's snapshot.

The local `/api/state?days=14` comparison used a planner session with 1,000 synthetic partners and 1,000 items, 30
warmup requests and 60 timed MockMvc requests per commit on macOS with Java 21 and embedded PostgreSQL 14.15.

| Snapshot version | Median | 90th percentile |
|---|---:|---:|
| `dd60eb9` | 157.0 ms | 181.3 ms |
| `3e3d0a4` | 100.0 ms | 106.2 ms |

Each response included 250 partners and 250 items. The candidate returned both truncation flags. Measurements cover
in-process requests on this fixture. Deployment network and concurrent production load are outside this measurement.

### EP-1 release candidate `3e3d0a4`

| Gate | Result |
|---|---|
| `npm run test:api -- -o` | 709 run, 0 failures, 0 errors, 1 Windows-only PowerShell test skipped |
| `npm run test -w apps/erp-web` | 204 passed across 39 files |
| `npm run typecheck`, `npm run format:check -w apps/erp-web`, Spotless | Passed |
| `npm run build` | Passed without a chunk-size warning |
| `npm run test:health` | 5 passed |
| `npm run test:installer` | 22 run, 21 passed, 1 skipped |

The isolated fresh demo applied 36 migrations and started at V70. A browse-through of every large-data form, the
restored-database upgrade rehearsal, and nginx staging acceptance are pending.
[Implementation progress](enterprise-upgrade/14-implementation-progress.md) · [Workflow acceptance](workflows/ACCEPTANCE.md)

## V71 Ask ERP reports with analysis and PDF, 11 December 2026

- `AssistantReportTest` posts an 18% VAT invoice and asks for a tax report in plain
  words. The reply carries net VAT of 180.00, findings and table names. The owner's
  PDF download starts with `%PDF-` and is audited once. A colleague, another
  workspace and an anonymous request get 404 or 401. A viewer is refused the tax
  report and gets an overview without tax or receivables figures. A sales user
  gets receivables but not profit and loss. Period follow-ups, the report list,
  help questions and impossible periods are covered. Every report kind builds and
  renders a PDF for an administrator.
- `ReportPeriodTest` covers period wording, comparison periods, area matching and
  PDF escaping of record text. The tax and business overview PDFs were inspected:
  A4, landscape for wide tables, repeated headers, page numbers.
- Spotless, typecheck, Prettier, 185 web tests and the production build passed (largest
  chunk 408 kB, no warning). The full API run passed 644 of 646 tests, skipped the
  Windows-only test, and failed `AuditLabelCoverageTest`, which needed a label for the
  new audit action. With the label added, that test passed alone. The full suite was
  not rerun.
- Not yet checked: a browser walkthrough on the demo, and a live AI analysis
  with an opted-in workspace.

### V71 IRD filing, 11 December 2026

- `IrdRulesTest` checks IRD period codes (2633 is September 2026, 2630 the third quarter),
  due dates against the IRD Tax Calendar 2026, the SSCL threshold change of 1 July 2026,
  the file-name example of the IRD schedule guide and CSV formula neutralising.
- `IrdFilingTest` posts sales of 1,000 and 500 plus 18% (one buyer with a TIN, one
  without), a 100 credit note and a 200 plus 18% supplier invoice. Cages A 1,400, 0 252,
  I 200, 6 36, 16 216; with 300 brought forward, cage 12 is 252 and 14 is 84. The schedule
  CSVs fail with 409 before a TIN is set and a five-digit TIN is refused. After that, the
  files have the IRD headings, MM/DD/YYYY dates, an INCL01 record under TIN 100902885 and
  the IRD file name; each download is recorded and audited. A planner gets 403. SSCL on
  1,400 of manufacturing turnover is 29.75. An Ask ERP tax report for the month carries
  the IRD tables, and the schedule files once the TIN is set.
- Brave, on the demo data with migration V71 applied: IRD filing page, profile save,
  November 2026 return (cage 16 Rs. 113,877), file names, SSCL and due dates; the Ask ERP
  report card's schedule buttons; the Schedule 01 CSV matches the IRD layout.
- Spotless, typecheck, Prettier, 187 web tests and the build passed (largest chunk
  415 kB, no warning). The full API run passed 654 tests with 0 failures and 1 skipped
  (the Windows-only test), in 8 min 36 s.

### V71 report download walkthrough on main, 11 December 2026

- On `5750b8e`, the compiled app opened in Brave with isolated demo data. Asking for a November 2026 tax
  report returned the date range, key figures, findings and report sections. Download PDF opened the native
  save dialog with `tax-report-2026-11-01-to-2026-11-30.pdf` as the proposed filename.
- A Finance session downloaded the same report through the running app. The four-page PDF opened and rendered
  with readable figures, repeated table headers and page numbers. The download was served as a PDF attachment
  with private caching disabled. A demo operator could neither generate the tax report nor open the Finance
  download. An anonymous request received 401.
- `AssistantReportTest`, `ReportPeriodTest` and `IrdFilingTest` ran 12 tests with zero failures or skips. Web
  typechecking, 208 web tests and the production build passed. The earlier merged-tree run at `57064f0`
  recorded 725 API tests with one Windows-only skip and zero failures.
- The walkthrough used the built-in ERP findings. Live finance explanations through OpenRouter remain subject to
  workspace approval and were outside this walkthrough.

## V79–V83 on main (built as V49–V53), 12 December 2026

Main `2c03a73` (the V79–V83 integration `d68046a` plus a fix: bank reconciliation finalise and approve are audited
with two literal actions, so `AuditLabelCoverageTest` matches each to its label).

| Gate | Result |
|---|---|
| Full backend suite on `d68046a` | 829 run, 1 failure (`AuditLabelCoverageTest`), fixed in `2c03a73`; `AuditLabelCoverageTest`, `BankReconciliationTest` and `YearEndAndBankReconciliationTest` then pass |
| vitest, typecheck, build, Prettier, Spotless | 241 tests pass; entry chunk 141 kB, no chunk-size warning; formatting clean |
| Fresh demo database | Flyway applied 42 migrations to v83; every demo seed ran without a WARN |

Brave, demo personas (Claude lead):

| Check | Result |
|---|---|
| Admin: Accounting (Bank Reconciliation, Period Close, Year-End tabs), Costing (five tabs), Workforce (seven tabs), Administration → Industry Packages | Render, no error banners, no horizontal overflow at 1280 px and at 390 px |
| Navigation by role | HR: Workforce, no Costing or Accounting; planner: Costing, no Accounting; finance: Costing, Accounting, Workforce |
| Pages opened by URL without the role | HR on `/accounting` sees "Accounting requires a finance role"; HR on `/costing` sees "Costing requires a finance, planning or viewer role" |
| API read rules | Finance: banking, year-end, employees 200, industry packages 403. HR: employees 200; banking, year-end, costing 403. Planner: costing 200; banking, industry packages 403. Admin: industry packages 200 |
| Console | No application errors (two extension message-channel errors only) |

Not checked in the browser: the VIEWER cost masking on Costing (there is no viewer demo persona; covered by
`CostingAccessTest` and `FieldAccessTest`) and a closing-journal reversal attempt (the demo year 2026/27 is open; covered
by `YearEndCloseTest`).

## V84 point of sale and Codex V85–V87 on main, 12 December 2026

Main `8899200` = V84 point of sale (`pos-v84` at `ec93ee2`, fast-forward) plus Codex's audit truncation guards,
durable background jobs and outbox relay, built as V76–V78 and renumbered to V85–V87 because V79–V83 reached `main`
first.

| Gate | Result |
|---|---|
| Full backend suite | 867 run, 0 failures, 0 errors |
| vitest, typecheck, build, Prettier, Spotless | 268 tests pass; entry chunk 141.7 kB, no chunk-size warning; formatting clean |
| Demo database | v83 → v84 (POS demo seed, no WARN) → v85, v86, v87 in order, no WARN |

Brave, demo personas (Claude lead):

| Check | Result |
|---|---|
| Cashier (Ishara Gunawardena) | Lands on `/pos` Till; sidebar shows only Business → Point of sale; Till and Receipts tabs only |
| Cash sale | 2 × 500 ml bottle + 28 mm cap = Rs. 71.50 tax-inclusive; on account and store credit disabled for a walk-in customer; Rs. 100.00 tendered, change Rs. 28.50; receipt FC-000004 |
| Card sale after the API restart | 1 L container + cap = Rs. 65.50, card with last 4 digits, receipt FC-000005 (numbering continues without a gap) |
| Money format | Two decimals on quick keys, cart, Pay dialog and receipt dialog |
| Admin | Six tabs (Till, Sessions, Receipts, Price book & quick keys, Registers & payment methods, Reports) load with data and no alerts; Till says "Register in use" while the cashier's session is open |
| 390 px phone width, console | No horizontal overflow on `/pos`; no application console errors |

Not checked in the browser: printing (the browser print dialog blocks automation), the manager PIN override, returns
and session close; they are covered by `PosOverrideTest`, `PosReturnTest` and `PosSessionTest`.

## V88 POS scale labels, 12 December 2026

- The full API suite at `f42ce65` ran 869 tests with zero failures and one Windows-only skip. All 268 web tests passed along with typecheck, build, Prettier and Spotless.
- A disposable demo database upgraded from V87 to V88. The three existing POS receipt identifiers, numbers and totals matched before and after migration.
- Brave posted a cash sale in the isolated ERP demo. The till printed the receipt number `FC-000004` on screen and showed Rs. 68.00 change for a Rs. 32.00 sale paid with Rs. 100.00.
- The cashier scan API resolved demo label `2012345003750` to bananas at `0.375 kg` and Rs. 480.00 per kg. The POS checkout regression verifies the amount charged, stock issued, and the precedence of exact product barcodes.

## V89 cashier pickup orders and V90 POS terminal redesign (12 December 2026)

- V89 (Codex, verified and merged by Claude after Codex's usage limit) at `d0985b3`: Spotless, typecheck, Prettier,
  268 web tests, build, and the full API suite 873 tests with zero failures and one Windows-only skip.
- V90 (frontend only; `git diff -- services` empty) on `main` after the merge: Spotless, typecheck, Prettier,
  54 files / 291 web tests (new `features/pos/sale.test.ts` and `shellNav.test.ts`), build without a chunk warning.
- Browser walkthrough (headless Brave on an isolated demo, fresh database, 48 migrations, no seed warnings), personas
  cashier, admin and finance, at 1440x900, 1024x768, 768x1024 and 390x844, light and dark: no horizontal overflow at any
  size; terminal nav, top bar, product grid, Quick Actions and Current Sale render as designed; role gating correct
  (cashier sees only POS, admin/finance also get Back office).
- Walkthrough findings, fixed in `3336835`: `/pos` is now a full-height terminal page (no page hero; Review & Pay
  visible at 1440x900 without scrolling) with the workspace sidebar collapsed to the rail; the POS top bar stays on one
  row at 1024 px; the phone pay bar sits above the bottom tab bar; a React "did not call use()" console error for the
  cashier (in `app/lazyPage.tsx`) is fixed with a regression test. After the fixes: 56 files / 296 web tests, all
  gates green, console clean for all three personas.
- Not checked in the browser: completing a sale end to end, pickup and return dialogs, and the fullscreen button.

## V96 hosted demo and workspace branding (MB-0a), 16 December 2026

Built by Codex on `phase5-v96` (`12cb902`); verified and merged by Claude.

- Gates on `12cb902`: Spotless, typecheck, web format and build passed; web 57 files / 298 tests passed; API 877 tests with
  one failure (`AuditLabelCoverageTest`: `WORKSPACE_BRANDING_CHANGED` had no label) and one skip. Fixed in `165b5c6`
  (label added); the test passes.
- Lead review: the public demo runs on its own database, API and internal networks and refuses to start if that database
  holds private workspaces or operators; it is read-only (`DEMO_READ_ONLY`) except demo sign-in and sign-out. Logo
  validation decodes PNG/JPEG with size and dimension limits.
- Known, not blocking this merge: the private client stack still connects as the database superuser (MB-1b blocks
  production); the logo data URL travels with every session-info response (performance follow-up).
- Not checked: no browser walkthrough of the hosted compose stack; no deployment.

## V97 operator credential hotfix (MB-0g), 16 December 2026

Backend and web built in parallel on `phase0-v97-api` and `phase0-v97-web` from `phase5-v96`, combined on `phase0-v97`.

- Behaviour: provisioning and "Issue new activation link" return a single-use `/activate#token=…` link (24 h, SHA-256
  hash stored only, earlier links revoked, replay returns `activation: null`); no response contains a password or hash.
  `resend-password` is gone (404). Public check/activate endpoints are CSRF-protected, non-enumerating, rate limited
  (in-memory flood limit and a database limit that refuses only unusable links), refused in the hosted demo. Activation
  sets the password, bumps `session_version`, and the two-step policy still applies at first sign-in.
- Independent security review (separate agent): no critical or high findings. Fixed before merge: unbounded
  `ACTIVATION_BLOCKED` writes (medium); valid links refused from a blocked address; suspension did not revoke open
  links; expired CSRF token made a valid link look dead; pre-existing 500 for passwords over 72 bytes (now a 409 policy
  error in password change, catalogue user creation, operator password change and activation).
- Gates on `phase0-v97` (`d740fef`): Spotless, typecheck, web format, web 60 files / 331 tests, build without chunk
  warning, API 898 tests, 0 failures, 1 skipped.
- Not checked: no browser walkthrough of `/activate` or the operator console; no human security review (launch gate 15).
- Open owner questions: void unclaimed pre-V97 temporary passwords; move the workspace-admin user reset to links too.


## V98 TRUNCATE guards and unique external references (MB-27a, MB-27c), 16-17 December 2026

Built on `phase27-v98` (first commit `ce05685`), reviewed by a separate agent, review findings fixed in the commits after
it. V98 has not reached `main`, so `V98__truncate_guards_unique_references.sql` was edited in place.

- What was built: `BEFORE TRUNCATE` statement guards (`<table>_truncate_guard`, the V85 pattern and function) on 85 tables:
  61 posted financial, stock, period and POS tables from the first version, plus 24 append-only history tables added by
  the review. Seven tenant-scoped partial unique indexes on `upper(btrim(reference))` (customer receipts, customer
  refunds, supplier payments, supplier refunds, POS bank tenders; scopes and exclusions in `docs/database/MODEL.md`), a
  409 `DUPLICATE_REFERENCE` problem (`platform.DuplicateReference`), and receivables document numbers that draw again on
  a taken number.
- Review findings and fixes:
  1. High, the duplicate pre-check silently skipped an index for every workspace when any repeat existed (one Flyway WARN,
     V98 recorded as applied). Now every index is always created. Existing repeats are grandfathered: the earliest row of
     each repeated key stays in the index and each later row is excluded by id (`AND id <> ALL ('{...}'::text[])`, dynamic
     SQL in a `DO` block); no row changes, so the row-mutation guards are untouched. Each excluded row is recorded in the
     workspace's own audit trail (`audit_events`, action `REFERENCE_DUPLICATES_GRANDFATHERED`, one row per workspace and
     index, actor `System`, table and ids in the detail; label added to `features/audit/auditLabel.ts`). The audit trail
     was chosen because it is durable, immutable, per workspace and visible to its administrators, and V80 already writes
     `System` rows from SQL. The table is locked against writes (`SHARE`) from the count to the index build. A new
     startup check, `platform.ReferenceIndexCheck` (`ApplicationRunner`), logs an ERROR for each V98 index that is missing
     or invalid.
  2. Medium, TRUNCATE guards missed 24 tables whose row trigger uses `reject_history_mutation()`: `platform_audit_events`,
     `telemetry_observations`, `machine_status_changes`, `machine_meter_readings`, `schedule_run_orders`,
     `schedule_run_operations`, `schedule_run_blocks`, `inspection_readings`, `inspection_measurements`,
     `mo_operation_reports`, `maintenance_labour`, `labour_rates`, `rework_lot_links`, `tax_regime_applications`,
     `tax_schedule_exports`, `sales_credit_overrides`, `dunning_runs`, `dunning_letters`, `dunning_letter_lines`,
     `import_batches`, `licence_revocations`, `workspace_subscriptions`, `industry_package_applications`,
     `industry_package_objects` (the reviewer named 12 of them; the catalogue query found the other 12). A catalogue
     test over `pg_trigger` now fails for any table with that row trigger and no enabled `BEFORE TRUNCATE` statement
     trigger.
  3. Low, `DuplicateReference` matched the index name inside the error message text (broke with a non-English
     `lc_messages`; user text in the Detail could name an index). It now reads
     `PSQLException.getServerErrorMessage().getConstraint()` through the cause chain and chained `SQLException`s and
     compares exactly. `postgresql` moves from `runtime` to `compile` scope in `pom.xml` for this (same artifact and
     managed version; no new dependency).
  4. Low, the migration starts with `SET LOCAL lock_timeout = '30s'`, and `docs/deployment/OPERATIONS.md` says V98 needs a
     maintenance window on large databases.
- New and changed tests: `ReferenceIndexMigrationTest` (upgrade from V97 with seeded repeats: every index exists, old rows
  unchanged, earliest-by-creation row kept, a new repeat refused, grandfathered rows recorded per workspace and index, 87
  guard triggers, startup check; plus a clean database gets no audit row, and the startup check logs one ERROR per missing
  index and none when all are present), `PostedHistoryTruncationTest` (guarded list extended to 87 tables incl. V85;
  new catalogue test), `DuplicateReferenceTest` (constraint-name matching: other language, wrapped, batch next
  exception, other SQLSTATE, longer name, user text in the Detail, no server message).
- Gates on the review-fix commit: Spotless pass; web format pass; web vitest 60 files / 331 tests pass; API 920 tests in 211 classes, 0 failures, 0 errors, 1 skipped (917 on `ce05685` plus the
  catalogue test and the two new `ReferenceIndexMigrationTest` cases; summed from the surefire reports).
- Known follow-ups, not fixed here:
  - Cross-table cheque numbers are not compared (a cheque number used on a customer refund and on a supplier payment from
    the same account), and supplier payments created by a payment run are not covered by the reference index (reviewer
    finding 4, MB-27f).
  - The transfer and cheque scopes key on tenant and the settlement account code (`BANK`); there is no per-bank-account
    or company dimension yet (MB-28a).
  - No real two-request concurrency test: the indexes make a simultaneous duplicate fail one of the two inserts, but the
    suite only proves the sequential case (MB-27g).
- Not checked: the migration was not run against a copy of a large or production-like database, so lock time and the
  30-second `lock_timeout` are untested at scale; no Windows PostgreSQL 17 run (embedded PostgreSQL only); no demo database
  restart; the grandfather query for POS bank tenders ran against an empty table only (the receipts and supplier
  payments paths ran with seeded repeats); the non-English `lc_messages` path is covered by a synthetic server error, not
  a localised server; no browser check of the audit label.

## V99 POS control fixes (MB-10a), 17 December 2026

Built as `phase10-v99-api` + `phase10-v99-web`, combined on `phase10-v99`; web aligned with the built backend (cash
refund approval now re-quoted with the chosen refunds, so card refunds need none and part-cash approvals match to the cent).

- Independent review (separate agent): no critical or high findings; refund caps, tender binding and two-till
  serialisation verified. Fixed before merge: void threshold split across several voids (now a running total per cart
  line and per cart via `cartId`/`lineKey`); supervisor PIN lockout usable as denial of service (now per requester and
  approver with an overall ceiling and ADMIN unlock `POST /pos/approvers/{id}/unlock`); parked-sale cancel wrote no void
  and skipped the threshold; wrong PINs recorded against ineligible users and 404/403 leak; approvals not bound to line
  or session; a register edit without `voidApprovalAmount` cleared the threshold.
- Gates on `phase10-v99` (`b007f73`): Spotless, typecheck, web format, web 61 files / 358 tests, build without chunk
  warning, API 917 tests, 0 failures, 1 skipped.
- Design limit: the cart lives in the browser, so a client that omits or rotates `cartId`/`lineKey` gets the per-void
  check; the audit trail stays complete.
- Release note: `no_sale_requires_approval` defaults to true; a workspace without a manager PIN must set one or switch
  it off. Not checked: browser walkthrough of the till; human review (launch gates 15/16).


## V100 document snapshots (MB-27b), 18 December 2026

Backend built on `phase27-v100-api` (contract `f947e3b`, published before the web side; as-built differences listed at
the end of the contract in `docs/api/API.md`). Web built separately against the contract.

- What was built: `document_snapshots` and `document_snapshot_lines` capture the party, address, tax registration,
  seller, register texts and per-line item, price, discount, tax code and rate of every posted customer invoice, credit
  note, receipt, supplier invoice (expense and purchase-order), debit note, POS sale and return, in the posting
  transaction (never for drafts), once per document. Detail reads, POS reprints and return receipts print the snapshot;
  lists and statements keep the current partner by design. Documents posted before V100 are backfilled once, flagged
  `BACKFILL`, with one `DOCUMENT_SNAPSHOTS_BACKFILLED` audit event per workspace.
- Tests: scenario 26 per document type (post, then rename the customer or supplier, address, tax id, item, tax code,
  workspace and register texts, and add a later tax rate; reads and reprints show the originals and `party_changed`),
  immutability (UPDATE, DELETE, a late line INSERT and TRUNCATE refused), idempotent replay, two concurrent posts writing
  one snapshot and one journal entry, workspace isolation, and the backfill on a private schema migrated with legacy
  documents (posted only, register tax rate, audit counts, later posting captured as `POSTED`).
- Gates on `phase27-v100-api` (`2c369db` code): Spotless check, typecheck, build without chunk warning, API 947 tests,
  0 failures, 1 skipped. The one demo-seed WARN in the log is `SalesDemoSeedTest` forcing a machine into maintenance on
  purpose; no snapshot warnings or errors.
- Independent review (separate agent): no critical or high findings. Fixed on `phase27-v100-api`:
  1. Medium, POS responses exposed the customer's email, phone, address, tax id and exemption reference to CASHIER and
     SALES: POS reads and commands now return the snapshot with those fields null (keys kept); FINANCE and ADMIN read
     them on the on-account invoice and receipts. Test: cashier reads of sale, lookup, reprint and return.
  2. Low-medium, a document committed between the backfill and the trigger creation got no snapshot: the triggers are
     now created first (CREATE TRIGGER holds writers off until the migration commits).
  3. Low-medium, "tax rates as posted" was false for tax the register does not record: lines record `rate_source`
     (`TAX_REGISTER` or `RATE_TABLE`); a POS on-account invoice takes its receipt's register rate and is captured after
     the receipt's tax is recorded; API.md and the web backfill note no longer claim every rate is as posted. Tests:
     back-dated rate on a code with nothing recorded (non-recoverable supplier tax reads 20 %, `RATE_TABLE`) and a rate
     table changed underneath (register rates stay 18 %). The database already refuses a back-dated rate once tax is
     recorded on a component.
  4. Low, the "lines only in the capturing transaction" guard used `captured_at = now()`: it now compares
     `captured_txid`, stamped by the database on insert. Test: a forged id is overwritten and a later line is refused.
  5. Low, operations: the backfill was quadratic (plans made while the tables were empty read every earlier snapshot;
     40,000 documents took 191 s). It now analyses the snapshot tables as they grow: 40,000 documents with 60,000 lines
     in about 13 s. Locks and run time are in `docs/deployment/OPERATIONS.md`.
  6. Medium, IRD Schedules 01, 02 and 04 read the live partner: they now take the name and TIN from the document
     snapshot (live partner only without one). Test: regenerated after the buyer's and supplier's TIN changed.
  7. Test gaps closed: supplier-return debit note, POS on-account invoice, pickup-advance and store-credit receipts, and
     backfills of every document type, created through the real services and copied into a private schema at V99
     (`snapshots.LegacyWorkspace`).
- Gates after the review fixes (`eaa4319`): Spotless check, typecheck, web format, web 63 files / 371 tests, build
  without chunk warning, API 952 tests, 0 failures, 1 skipped. The one demo-seed WARN is `SalesDemoSeedTest` forcing a
  machine into maintenance on purpose.
- Not covered: the seller's address, tax number and logo (not stored; MB-3d); supplier payments and refunds, customer
  refunds and write-offs; lists and statements. The receivables commands do not answer with the snapshot (read it with
  the document's `GET`). Not checked: browser walkthrough; human review.

## V101 bakery POS Phase 1: earlier-day shift recovery and cashier handover (MB-10f), 18 December 2026

Built on `phase10-v101`: Codex `4cc4841` (merged with main as `8eb01f3`), continued by Claude Code. Not merged; V101
waits for V100.

- Independent review of `8eb01f3` (separate agent): no critical or high findings. Fixed with tests: the recovery count
  was not blind for the manager (the X report of an earlier-day shift is now blind for every reader until submission);
  a shift's own cashier could review their own count on a register without a second person (now refused on every
  register, and never allowed to recover their own shift); the midnight 409 dropped a pending payment (now coded
  `SHIFT_RECOVERY_REQUIRED`, and the till keeps the payment and the cart); the reason minimum counted UTF-16 units
  (now code points, 400); the handover linked only a CLOSED predecessor and had no register check (now the latest
  REVIEW or CLOSED shift of another cashier, with a V101 trigger for the same register); resuming a parked sale skipped
  the business-date check; recovery had no audit action of its own (`POS_SESSION_RECOVERED`,
  `POS_SESSION_RECOVERY_REVIEW`, labelled in the web); the till's stale-shift message hid other errors and sent a
  manager to "ask a POS manager" (now both show, with a Recover shift link, or "ask another manager" on their own
  shift).
- `PosShiftRecoveryTest` (13 tests): independent review then handover; closed earlier period and blocked review;
  concurrent opens; a deactivated cashier's shift recovered by a manager; two recoveries at once and a recovery racing
  an open; a closed current period leaving no partial count; two cashiers on two tills reconciled independently
  (`POS_CASH` back to zero, the shortage in `CASH_OVER_SHORT`); unauthorized, same-day, short-reason and replayed
  recoveries; management queues (Sessions, Pickup monitor, reports) reachable while tills are occupied or stale; 409
  `SHIFT_RECOVERY_REQUIRED` for sale completion, returns, post-void, pickup booking and cancellation, park, parked
  cancel and resume, void events and drawer cash, while a sale recorded before midnight replays its receipt; recovery
  outside the warehouse scope (403 over HTTP, 404 in the service) and on REVIEW and CLOSED shifts; own-shift recovery
  and review refused; handovers from a REVIEW predecessor and none for the same cashier.
- `PosShiftRecoveryMigrationTest`: a V99 database with an open earlier-day and a closed shift upgrades to V101 without
  invented history; the V101 CHECKs, the replaced session guard (recovery reason and handover unchangeable, no reopening)
  and the handover trigger (same register, counted shift) refuse bad rows.
- `PosDemoSeedTest` and audit F02: the demo seed reproduced cash on hand at Rs. −3,836 (two Rs. 5,000 floats from an
  unfunded `CASH`, one Rs. 6,164 count back). The seed now posts one float of opening cash; a fresh demo ends with
  `CASH` 1,164 and `POS_CASH` 5,000. See the [bakery POS audit](workflows/BAKERY_POS_AUDIT.md#f02-trace-v101-18-december-2026).
- Web: `shiftRecovery.test.tsx` (12 tests) covers the till, My shift and session history gating, the reason count, the
  recovery dialog and the midnight completion handling. The register toolbar shows the shift owner and business date.
- Gates on `phase10-v101` (`7b5dfdd`, code unchanged since): Spotless, typecheck, web format, web 62 files / 370 tests, build without chunk
  warning, API 953 tests, 0 failures, 0 errors, 1 skipped (the Windows script case on macOS).
- Not checked: a browser walkthrough of the till, Sessions and toolbar; the live demo database (still at Rs. −3,836
  cash until it is re-seeded or a reviewed correction is posted); a real midnight cut-over on a running register;
  float funding policy and opening balances (owner and accountant).

## MB-32a support model, runbooks and role guides, 18 December 2026

Docs only, branch `mb32a-support`. New pages under `docs/support/`: `SUPPORT_MODEL.md` (tiers, severity levels S1 to S4,
escalation, client versus DexLanka duties, security incident outline), `RUNBOOKS.md` (eight procedures: till offline and
printer failure, shift left open past midnight, card terminal mismatch, sign-in lockout and activation links, period
close blocked, backup and restore drill, wrong posting corrected by reversal, demo reset) and `ROLE_GUIDES.md` (cashier,
shop manager, accountant, administrator).

- **Checked against the code** (read, not run): menu and tab names (`routes.tsx`, `AdministrationPage.tsx`,
  `AccountingPage.tsx`, `shellNav.ts`, `PosHistory.tsx`), the till messages and buttons (`TillView.tsx`, `PayDialog.tsx`,
  `TillActions.tsx`, `ReturnSale.tsx`, `shiftRecovery.ts`), the POS role sets (`pos/api.ts`), the V101 contract in
  `docs/api/API.md`, the period close checklist (`PeriodCloseQuery.java`, `PeriodCloseTab.tsx`), journal reversal
  (`EntryDialog.tsx`) and the post-void rule (`PosReturnService.java`: same session only).
- **Taken from the existing docs and not re-run**: backup, restore, key custody and lockout figures
  (`docs/deployment/OPERATIONS.md`). The 3 December 2026 restore drill numbers are quoted as recorded there.
- **Proposals, not decisions**: all response and resolution targets, hours of cover, tier names and the breach outline.
  The owner confirms them (support model section 9).
- **Planned, not built** and marked as such in the pages: offline selling (MB-29), card payment state machine (MB-27d),
  hardware matrix and receipt recovery (MB-10d, MB-10e), point-in-time recovery (MB-31a), e-mailed activation links
  (MB-20a), status page, a screen to lift a sign-in lock or a supervisor PIN lockout, an in-app demo reset.
- **Not done**: no browser walkthrough of the runbooks on a running register; no gates run (no code or web file
  changed, so Spotless, typecheck, web format, web tests, build and API tests are unaffected).

## Bakery POS Phase 2 cashier till (`bakery2-till`, no migration), 19 December 2026

Faster retail till for a pilot bakery and celebration-supplies shop (P0.2a, P0.2b, P0.2c). Not merged.

- New read class `PosCatalogInsights` with `GET /api/pos/insights/items` (cashier's recent items, register's 30-day
  top sellers, top-N 1–20) and `GET /api/pos/insights/details` (sellable and expired-only stock, reorder level,
  unit factors, category/subcategory, variant family and attributes; 1–100 ids). TILL roles on a register they may
  sell on; `ReadAccess` gains `/api/pos/insights/*` in the till rule (the one hot-spot edit).
- `PosCatalogInsightsTest` (5): recent is the cashier's own, frequent is per register; top-N bounds; inactive and
  unpriced entries dropped; open-priced charges; unassigned cashier, another tenant (404) and FINANCE (403) refused;
  expired lots and reservations excluded from sellable; categories, variants and pack factors; two parallel completions
  with one idempotency key and a resend after a lost answer record one sale. `ReadAccessDenyByDefaultTest` and
  `RoleAccessMatrixTest` pass.
- Web: `scanner.test.ts` (15: quantity prefix, GTIN check digits, leading zeros and UPC-A/EAN-13 twin, unknown and
  misread messages, wedge bursts on tiles, cart fields, dialogs and the search field, person typing, Shift, shortcuts),
  `catalogBrowse.test.ts` (12: ranking, instant merge, categories with and without V104 fields, variants, packs,
  availability, cart shortfall), `till.test.tsx` (16: one completion per double click or Enter, resend with the saved
  key, reload recovery, seeded catalog render with categories, Recent/Top sellers, pack grouping and stock, current
  sale stock notes and shortcut targets, 44 px / 390 px CSS rules, theme tokens only).
- Gates on the branch: full API suite 971 tests, 0 failures; web 429 tests (baseline 386); typecheck, build (no chunk-size warning), Prettier and
  Spotless pass.
- Not verified in a browser in this slice (no app start allowed): the lead's click paths are in the branch report.
  A physical scanner at the counter is still to be tested. Single-sale notes need a `pos_sales` column (slot to reserve).

## V102 backdating approvals, 20 December 2026

- 57 distinct focused API tests passed, including 12 new cases. Spotless passed. A clean schema and a populated
  V101 upgrade both migrated to V102 and passed Flyway validation.
- 435 web tests passed. Typecheck, Prettier and build passed. The UI provides the request dialog, settings and
  decisions in Periods, and attention items for people who can approve.
- Independent review confirmed the fixes for zero-cash recovery in a closed period and separate bulk write-off
  approval. After those fixes, 13 focused API tests and eight web tests passed. Full combined regression and
  browser acceptance remain pending.

## V103 POS receipt recovery, 19 December 2026

The till resumes an unprinted original from the cashier’s open shift. Retry, confirmation and closing without a
receipt leave the posted sale, stock and ledger intact. A retry is marked REPRINT and retains the same receipt number.

- 47 focused POS API tests passed, including a fresh database, V101 upgrade and Flyway validation. The final receipt
  suite passed 8 tests after preserving compatibility with existing copy request keys.
- 431 web tests passed. TypeScript, Prettier and production build passed. Full API and browser acceptance are pending.

## V104/V105 retail intake compatibility, 20 December 2026

- A retry after the original creator loses access uses the current administrator and records both actors in their
  respective places in the audit history. Fifteen focused API tests passed before combining with V104.
- Product previews accept the expanded item types and retail fields. They reject opening stock or planning
  quantities for non-stock items. Twenty-one focused API tests and five web mapping tests passed on the combined
  branch. The disposable database applied V104 and V105. Spotless and changed-file Prettier passed.
- Repeat the 10,000-product run and browser acceptance on the final migration-order candidate before delivery.

### Combined V102–V105 POS candidate, 20 December 2026

- The updated V104/V105 import branch processed 10,000 XLSX products and 1,000 opening lots. Validation took
  0.9 seconds and background import took 75.8 seconds on the disposable database.
- The shared CI regressions passed 21 focused tests with the runner in Pacific/Pago_Pago and the ERP business date in
  Asia/Colombo. The test covered the accounting period and quality-summary date boundaries, the isolated tax fixture
  and the assistant's expected lot and quantity.
- The candidate passed 60 focused API tests, including the populated V101-to-V105 upgrade and Flyway validation.
  A separate disposable demo applied all 59 migrations to a fresh database. Spotless passed.
- The web gates passed TypeScript, Prettier, 446 tests, and a production build without a chunk-size warning.
- Brave on the disposable demo: sold a sample product as cashier, cancelled print preview, reloaded, found the
  same receipt, retried printing, and closed it without a printed receipt. Receipt history showed one sale.
  Confirmed the administrator's 30-day window and request panel. Pasted a retail product with a leading-zero
  barcode, previewed it with zero errors, and observed the background job complete. Grouped variants displayed
  their stock status without empty parentheses. Physical device acceptance is still open.
- The [candidate CI run](https://github.com/rashmithaRKL/ERP/actions/runs/50579537553) passed at `37eae6b`.
  Maven reported 1,053 API tests, zero failures or errors and two skips. The web suite, format checks, TypeScript,
  production build and [secret scan](https://github.com/rashmithaRKL/ERP/actions/runs/50579537676) passed.

## V110 workspace theme tokens (MB-3a), 22 December 2026

Built on `mb3a-v110` (from `a8c199b`). Only targeted API tests ran: the full API suite was running elsewhere on
this Mac at the time, and only one copy may run at once.

- `WorkspaceThemeTest`, 26 tests, 0 failures. The tests cover these points:
  - The defaults come back unchanged and produce no contrast warnings, and sending every default stores `{}`.
  - Saving normalizes the theme, all members get it from `/auth/me`, and it is audited with before and after values.
  - Idempotent replay works, and reusing a key with a different body returns 409.
  - Reset works.
  - A planner gets 403 on reads and on writes.
  - Tenant isolation holds.
  - Low contrast is saved with warnings, and the dark-navigation pair is skipped for light navigation.
  - 19 invalid or injected bodies return 409 and store nothing: CSS in a colour, `rgb()`, `#abc`, an unknown colour or
    mode, a font with a `url()`, out-of-range or fractional numbers, `<script>`, an unknown `css` key, or no `tokens`.
  - The database check refuses 8 unsafe token documents written around the API.
- Related classes passed with 0 failures. Together with `WorkspaceThemeTest`, the 7 classes ran 78 tests:
  - `ProvisioningIntegrationTest`, 14 tests (V96 branding and `/auth/me`).
  - `ManufacturingIntegrationTest`, 21 tests (includes the migration rollback test).
  - `RuntimeRoleTest`, 7 tests (the new table and function under the runtime role's grants).
  - `HostedDemoTest`, `WarehouseScopeTest` and `ScopedSubscriptionAccessTest`.
- `spotless:check` passed.
- The web checks passed:
  - Vitest ran 453 tests in 71 files, including the 7 new `themeTokens.test.ts` cases. These check that the TypeScript
    defaults match the custom properties in `styles.css` in light and dark mode, and that an empty or all-default theme
    sets nothing. They also check that mode-specific colours apply and that cleanup removes only the theme's own
    properties, so the V96 accent survives. Other cases cover sanitising injected values, the sign-in cache (a tampered
    cache is dropped) and the contrast message. The last case checks that `styles.css` has no literal font sizes,
    radii or font names left.
  - `npm run typecheck`, `npm run format:check -w apps/erp-web` and `npm run build` all passed, and the build shows no
    chunk-size warning.
- Same rendered result. A script took the refactored stylesheets, put the default values back in for every new token,
  and compared the result with `a8c199b`. The stylesheets were `styles.css`, `adaptiveWorkspace.css` and the ten
  feature stylesheets whose font names became `var(--font-heading)`/`var(--font-body)`. Only two parts differed:
  - The first `:root` rule. It now reads `var(--font-body)`, `var(--text)` and `var(--bg)` and defines the new tokens
    with today's values.
  - The appended V110 block. Its rules only take effect with `data-density`, `data-nav` or `data-sign-in`, which are
    set only for non-default choices.
  - **Correction (review, 22 December 2026).** The comparison hid a problem: it mapped the sign-in panel's new
    `var(--sidebar)` back to its literal colour. The default look was identical, but `data-nav='light'` redefined
    `--sidebar` on `:root`. That made the sign-in, activation, two-step and password-change panels unreadable, and the
    selected POS tile in `pos-sale.css` as well. The review fixes below correct it.
- Not run:
  - The full API suite (`npm run test:api`).
  - Browser QA in Brave. Still to check: the light and dark themes with and without a theme, the density, light
    navigation and sign-in layouts, the form at phone width, and that the console has no errors.
  - A live demo restart.
- Leave the demo running until V106–V109 are merged, because Flyway applies migrations in order.

### V110 review fixes, 22 December 2026

An independent review found no critical or high issues. These findings were fixed on `mb3a-v110`:

- **The light navigation recoloured other screens.** The sidebar now reads its own variables, `--nav-bg` and
  `--nav-text`. The theme's `sidebar` and `sidebarText` tokens set only these, and `data-nav='light'` redefines them
  on `.sidebar` itself. `--sidebar` never changes, so POS styles are untouched and no POS stylesheet was edited. The
  sign-in panel has its own `--login-panel` (`#111b2b`). With the light navigation the web skips the sidebar tokens.
- **Unreadable themes are now refused.** A core pair below 3:1 returns 409 and names each failing pair. The core pairs
  are `text` on `surface`, `background` and `soft`, `heading` on `background`, and `sidebarText` on `sidebar` with the
  dark navigation. The new pairs `text`/`soft` and `muted`/`background` are checked, and AA warnings stay advisory.
  There are three ways back:
  - `?theme=default` ignores the theme and its cache for one page load.
  - `POST /api/operator/workspaces/{id}/theme/reset` lets the platform operator remove a workspace's theme. It is
    recorded in the platform audit as `WORKSPACE_THEME_RESET`.
  - Signing out, and operator sessions, clear the sign-in cache.
- **Lost updates and empty saves.** `expectedRevision` is optional, and a mismatch returns 409. The admin form sends
  it. An identical save is a no-op: same revision, no audit entry, `changed: false`.
- **Hardening.**
  - Phone form fields stay at 16 px or more at any text size (`max(16px, …)`).
  - Density rules use `:where()`, so a component's own padding takes precedence.
  - The API.md wording now says which stylesheets the font scale covers.
  - `ThemeTokens.colors()` and `luminance()` ignore values that are not hex colours.
  - The V110 database check (not yet merged or applied anywhere) also requires every `colors.<mode>` value to be a
    hex colour string.
- **Tests.** `WorkspaceThemeTest` now has 33 tests, 0 failures. The new cases cover:
  - unreadable pairs are refused, including the sidebar pair accepted with the light navigation;
  - `expectedRevision` and the no-op save;
  - three concurrent saves from revision 0, which give exactly one 200, revision 1 and one audit row;
  - no session, no CSRF token, no `Idempotency-Key`, and an ended trial (403 `SUBSCRIPTION_EXPIRED`, with reads still
    allowed);
  - operator sessions refused on the admin route, and the operator reset with its audit and 404;
  - Java defaults equal to the TypeScript `defaultColors` and `themeDefaults`, read from `themeTokens.ts`;
  - a number stored as a colour, refused by the database and ignored by reads.
- **Other results.**
  - `ProvisioningIntegrationTest` (14) and `RuntimeRoleTest` (7) passed, and `spotless:apply` left nothing to change.
  - Vitest passed 457 tests in 71 files. The four new cases cover: light navigation rules target only `.sidebar` and
    never redefine `--sidebar`, so the sign-in panel and the POS tile are unaffected; sidebar tokens are skipped with
    the light navigation; `?theme=default`; and 16 px phone fields.
  - Typecheck, Prettier and the build passed, with no chunk-size warning.
  - The rerun of the equivalence script differs only in the three `max(16px, …)` field rules (16 px at the default
    scale), the first `:root` rule and the appended attribute-gated block.
- **Still not run:** the full API suite, Brave browser QA and a live demo restart.

## V111 item suppliers and reorder (MB-6d, backend), 22 December 2026

Branch `mb6d-v111-api`. Only targeted tests ran; the lead runs the full suite.

- `ItemSourcingTest`: 6 tests, 0 failures, 0 errors. Covers one preferred supplier per item (promotion on removal,
  write-back to the V104 primary supplier), reorder maths with reserved stock, approved orders as on order and
  drafts as pending (so they are not suggested twice), supplier pack rounding, stock-level validation and list fields (`sku`, `name`,
  `uom`, `warehouse`), lifecycle refusals as 409 problems with a readable `detail` (purchase-order create and submit,
  sales-order create, point-of-sale line insert), one-way substitutes and compatibility search, roles, tenant
  isolation, idempotent retries and the `replenishment` state section.
- `SourcingDemoSeedTest`: 1 test, 0 failures, 0 errors. The base, tax, POS, retail and V111 demo seeds ran on a
  fresh database without the "demo data (V111) was not added" warning, and a second run added nothing.
- Regression of the touched areas in one run: 60 tests, 0 failures, 0 errors (`RoleAccessMatrixTest` 3,
  `ReadAccessDenyByDefaultTest` 6, `DemoSeedChainTest` 1, `PostedHistoryTruncationTest` 3, `RuntimeRoleTest` 7,
  `RetailItemTypesTest` 7, `RetailItemTypesMigrationTest` 1, `PurchaseOrderDocumentsTest` 8,
  `PlanningRecommendationsTest` 2, `PosCheckoutTest` 9, `SalesDocumentsTest` 13).
- Test compile and Spotless passed. `.openapi/openapi.json` still parses after the 16 new paths and 5 schemas.
- Not run: the full API suite, the web gates (the screens are on `mb6d-v111-web`), browser acceptance, a populated
  upgrade from V110 and a migration of the disposable demo database.

### V111 review fixes (MB-6d, combined branch `mb6d-v111`), 22 December 2026

Each review finding, its fix and the test that covers it. `ItemSourcingReviewTest` (sourcing) and `PosLifecycleTest`
(pos) are new.

| Finding | Fix | Covered by |
|---|---|---|
| HIGH: BLOCKED goods could still be sold — the sales trigger fired only on line insert, a draft edit re-inserted its lines (edit refused, confirm passed), confirm and dispatch did not look, kit components were never checked | `SalesService.confirm` and dispatch read the lines' items `FOR SHARE` and refuse BLOCKED; draft lines are checked in the service, and a draft edit keeps a line it already had (same id, same item); the triggers now cover lines of orders past DRAFT. Till pricing (`PosPricing`) refuses a blocked item or a kit with a blocked component for quote, sale, parked cart, pickup booking and collection; `pos_sale_lines_item_lifecycle` checks kit components too | `ItemSourcingReviewTest.blockedGoodsStayOnDraftsButAreNeverConfirmedNorDispatched`, `PosLifecycleTest` (both tests) |
| MEDIUM: conversion drift — a link's purchase unit could lose its conversion or factor | Trigger `item_unit_conversions_purchase_links` refuses changing the factor or purchase flag of, or removing, a conversion a link buys in. The planner keeps the supplier of a drifted link but plans in the base unit without its pack, minimum or price, and sets `link_warning` | `aConversionALinkBuysInKeepsItsFactorAndDriftIsFlagged` (drift planted with triggers off) |
| MEDIUM: V104 primary supplier and links could diverge | `ItemSupplierSync` from `ItemService.writeRetail` (item create, item form, product import): the primary supplier's link is created or promoted, its code follows the supplier SKU; clearing it while links exist is a 409. The first link on an item that names only a V104 supplier first creates that supplier's link. Restricting the preferred flag to PLANNER/ADMIN was **not** applied: the contract grants WAREHOUSE the links and WAREHOUSE already picks the supplier of its purchase orders; recorded in the API contract as an owner decision | `thePrimarySupplierOfTheItemFormIsThePreferredLink`, `ProductImportJobTest.validatesAndImportsRetailTypesFieldsAndStockRules` (link assertion added) |
| MEDIUM: shallow lifecycle hooks | MRP drafts skip DISCONTINUED and BLOCKED materials and list them in `skipped` (the batch is no longer refused); MRP and `/purchases/sources` take the supplier from the V111 preferred link, then the next active link, then the last order; sources add `lifecycle_status`. Pickup bookings and parked carts are refused at booking, so no advance is taken. Web: the contract now says what is enforced — purchase, sales and till screens show the server's 409 `detail`, no pre-warning; the replenish dialog names the skipped items | `discontinuedItemsStayOnDraftsButAreNeverApprovedNorDraftedFromPlanning`, `PosLifecycleTest.aBlockedItemIsNotQuotedSoldParkedBookedOrCollected` |
| MEDIUM: performance — the state key ran the full planner; suggestions were unbounded | `replenishment` is one SQL aggregate of counts on available stock (`top` and `supplier_groups` removed; no screen read them). `GET /purchases/reorder-suggestions` takes `limit` (default 500, 1–2000) and answers `truncated` and `totalLineCount`; the reorder tab says when the list is cut | `suggestionsFallBackFromAnInactiveSupplierPriceForeignTermsAndAreCapped`, `ItemSourcingTest` state assertions |
| LOW: `i.*` exposed lifecycle reason, replacement and author | `ItemQuery.withoutLifecycleDetail` on `/api/state` `items` and `/lookups/items`; the sourcing panel keeps them | `financeAndScopedSessionsAreRefusedAndPricesAndLifecycleDetailsAreGuarded` |
| LOW: lifecycle triggers read items without a lock | `FOR SHARE` on the item in the purchase-line, purchase-order status, sales-line and till-line triggers, and in sales confirm and dispatch | The lifecycle tests above (no concurrent test was run) |
| LOW: an inactive preferred supplier fell back to the V104 field | The next link with an active supplier (`supplier_source: "ALTERNATE"`, its own terms), then the V104 supplier | `suggestionsFallBack…` |
| LOW: `agreed_price`, `last_price`, `estimated_value` not classed; `unit_price` read as a customer price | Added to `FieldAccess.FIELDS` as `PURCHASE_PRICE`; `unit_price` scoped as `PURCHASE_PRICE` on `/api/purchases/reorder-suggestions` | `financeAndScoped…` (hidden for SALES, shown to WAREHOUSE and PLANNER, redaction of a suggestions body) |
| LOW: inactive warehouses planned; no lock timeout; compatibility read by item had no plain index; `to_jsonb(NEW)` in a trigger | Stock-level rows of inactive warehouses skipped; `SET LOCAL lock_timeout = '30s'` like V98; index `item_compatibility_item (tenant_id, item_id)`; per-table trigger functions without `to_jsonb` | `suggestionsFallBack…` (inactive warehouse) |

Also covered: a foreign-currency agreed price is shown but the order is costed at the standard cost, then at the last
purchase price; FINANCE gets 403 on reads and writes; a warehouse-scoped PLANNER gets 403
`WAREHOUSE_SCOPE_REQUIRED` on reads and writes.

**Merge check.** V111 replaces `item_is_referenced` and `item_has_history` (`CREATE OR REPLACE`) with the V104 lists
plus its own tables. V106–V110 are not on `main` yet. If any of them adds a table to either function, the V111
definition must include that table too, or it is silently dropped. Before merging, compare the functions'
final bodies (`grep -n "item_is_referenced\|item_has_history"` over the migrations).

Tests run on the combined branch, targeted only:

- `ItemSourcingReviewTest` 6, `PosLifecycleTest` 2, `ItemSourcingTest` 6: 14 tests, 0 failures, 0 errors.
- Regression in one run, 24 classes, 137 tests, 0 failures, 0 errors: `CostFieldVisibilityTest` 2,
  `ReadAccessDenyByDefaultTest` 6, `RoleAccessMatrixTest` 3, `PostedHistoryTruncationTest` 3, `ProductImportJobTest`
  11, `ItemMasterTest` 13, `LookupSearchTest` 6, `RetailItemTypesMigrationTest` 1, `RetailItemTypesTest` 7,
  `DemoSeedChainTest` 1, `ItemMasterDemoSeedTest` 1, `SourcingDemoSeedTest` 1, `RuntimeRoleTest` 7,
  `WarehouseScopeTest` 6, `FieldAccessTest` 5, `PosCheckoutTest` 9, `PosPickupTest` 5, `PosRetailTypesTest` 9,
  `PlanningRecommendationsTest` 2, `PurchaseOrderDocumentsTest` 8, `CreditControlTest` 6, `SalesDocumentsTest` 13,
  `SalesUnitsTest` 5, `RecallHoldTest` 7.
- Web: vitest 71 files, 457 tests passed; typecheck, Prettier check and production build passed.
- Spotless passed. `.openapi/openapi.json` parses after adding `limit`.
- Not run: the full API suite, browser acceptance, a concurrency test of the share locks, a populated upgrade from V110.
## V112 MB-6b serial numbers and warranty (backend, `mb6b-v112-api`), 22 December 2026

- Targeted API tests on the embedded PostgreSQL: `SerialFormatTest` 3, `SerialTrackingTest` 5, `PosSerialTest` 4,
  `SerialDemoSeedTest` 1 — 13 tests, 0 failures. Covered: IMEI Luhn and serial normalisation, settings rules, count
  must equal the lot's on-hand quantity, uniqueness per item (API and database index), idempotent retry and key reuse,
  transfer assignment/post/cancel, inspection/defect/scrap, database guards on history, tenant isolation, warranty
  dates, sale/return/inspect/resale history, post-void, receipt-line serials and the till catalog flags, and the
  sold-once race: two registers checking out the same IMEI at once give one 200 and one 409, and a direct second open
  `serial_sales` row is refused by `serial_sales_one_open`.
- Regression of the touched flows: `TransferAndCountTest` 11, `ReadAccessDenyByDefaultTest` 6, `RoleAccessMatrixTest`
  3, `PostedHistoryTruncationTest` 3, `PosCheckoutTest` 9, `PosReturnTest` 4, `PosConcurrencyRetryTest` 4,
  `PosDocumentSnapshotTest` 4, `PosPickupTest` 5, `PosRetailTypesTest` 9 — 58 tests, 0 failures. Spotless and
  test-compile passed.
- Not run here: the full API suite (the lead runs it), the web gates and browser acceptance, and the demo database
  start-up log (the seed was exercised through `SerialDemoSeedTest`, not on `.local/postgres`).

### V112 independent review: findings and fixes (combined branch `mb6b-v112`), 22 December 2026

| Finding | Fix | Proved by |
|---|---|---|
| H1 units not tied to the lot their stock comes from (FEFO issue from any lot; QUARANTINE units sellable; transfers from any lot) | Every unit has a `lot_id` (NOT NULL), kept while SOLD; trigger `serial_unit_place` keeps it in its lot's warehouse; the lot changes only with a transfer, return or void. The till issues a tracked line from its units' own lots (`SerialHooks.saleLots` + `PosLedger.issueFrom`, same lock order as FEFO) and refuses units in QUARANTINE, REJECTED, expired or recall-held lots. A transfer line takes only units of its source lot (assign and post). A unit goes back IN_STOCK only while its lot is released. Registration stays allowed on QUARANTINE lots (receiving inspection) and is refused on REJECTED lots. | `PosSerialTest.aTrackedLineIssuesTheLotsOfItsUnitsAndNeverALotOnHold` (newer lot issued, not FEFO; cost from that lot; QUARANTINE unit refused, then sold after release); `SerialTrackingTest` transfer (unit from another lot refused) and status (quarantine IN_STOCK refused, then allowed; DB lot-change guard) |
| M1 receipted return at another warehouse: stock to the original lot, unit to the register's warehouse | A returned unit goes with the lot its stock went back to (read from `pos_return_lots`; its own lot first), in that lot's warehouse | `aReturnAtAnotherRegistersWarehouseKeepsTheUnitWithTheLotItsStockWentBackTo` |
| M2 phantom units (SOLD/RETURNED nulled the lot, so return and transfer lots took new serials) | Units keep their lot; registrable stock = on hand − units in the lot that are not SOLD; pending-lots uses the same rule | `aReturnWithoutAReceipt…`, `aDamagedReturnWaitsInQuarantine…` (registration on the return lot refused, not pending); `SerialTrackingTest` transfer (destination lot refused, not pending) |
| M3 refunds of sales made before tracking always refused | A receipt line with no `serial_sales` rows is returned without serials (409 when serials are sent); the web return form does not ask for them | `aReceiptFromBeforeTrackingIsReturnedWithoutSerials`; vitest `lineSerialProps` |
| M4 a return without a receipt could close another customer's sale | Without a receipt a serial still sold is refused, naming the receipt; an unknown serial is registered RETURNED on the return's lot (one `serial_registrations` row); an in-stock serial is refused | `aReturnWithoutAReceiptCannotCloseASale…` |
| M5 customer data visible to every reading role; the till called `lookup` on every scan | New `GET /api/serials/check` (status, lot, sellable, reason; no customer data); the till and transfer form use it. Customer and receipt fields of sales and warranties, and the references of SOLD/RETURNED/warranty events, are null except for ADMIN, SALES and the receipt's own cashier; a cashier relinks a warranty customer only on their own receipts | `aSaleSellsItsScannedSerials…` (VIEWER, WAREHOUSE and another cashier see nulls; check endpoint), `aReturnedUnitIsInspected…` (other cashier relink 403); vitest `customerHidden` |
| M6 the same IMEI under two items | Column `imei` (set from the item's format at insert) and partial unique index `serial_units_imei (tenant_id, serial_no) WHERE imei`; register and receipt-less returns check it first with a clear 409 | `SerialTrackingTest.registrationTakesValidNewSerials…` (API 409 and raw insert hits `serial_units_imei`; an ANY-format item may reuse the digits) |
| M7 base quantity at the till | Confirmed: web commit 62913d4 counts serials in base units (`lineSerialProblem` with `serialFactor`); the API counts base quantity | `packUnitsCountInBaseUnits…` (1 box of 2 needs 2 serials); vitest `withFactors` |
| L1 lots over 500 units | Registration in parts: at most the lot's unregistered stock per call; response and pending-lots carry `unregistered`; the web dialog takes up to that many | `registrationTakesValidNewSerials…` (2 of 3, then the last one); vitest partial list |
| L2 SALES moving DEFECTIVE → IN_STOCK; cashier relink on any receipt | DEFECTIVE → IN_STOCK needs WAREHOUSE or QUALITY (ADMIN); cashier relink own receipts only | `SerialTrackingTest` status (SALES 403); `aReturnedUnitIsInspected…` |
| L3 untrack while sold | Tracking stays on while any unit is not SCRAPPED (service and trigger) | `SerialTrackingTest` settings, `aSaleSellsItsScannedSerials…` |
| L3 pickups | A pickup cannot hold a tracked item or a kit containing one (409 at booking) | `packUnitsCountInBaseUnits…AndPickupsCannotHoldATrackedItem` |
| L3 spaced IMEIs | API strips whitespace inside an IMEI; `splitSerials` joins digit groups making exactly 15 digits | `registrationTakesValidNewSerials…` (`35 847211 000030 3`); vitest `splitSerials` |
| L3 `lock_timeout`, truncation guard list | `SET LOCAL lock_timeout = '30s'` at the top of V112; the six serial tables added to `PostedHistoryTruncationTest.GUARDED` | `PostedHistoryTruncationTest` 3 |
| L4 race without the workspace lock | Two transactions on one unit: the second waits on the row lock and gets "changed meanwhile"; two open `serial_sales` rows for one unit: the second fails on `serial_sales_one_open` | `SerialUnitRaceTest`, `theOpenSaleIndexHoldsBetweenTwoTransactionsWithoutTheWorkspaceLock` |

Also covered: a kit with a tracked component refused, an untracked line sent with serials refused, a replay with the
same key and body returns the same sale while the same key with other serials is a 409 (one sale, one serial sale).

Tests run (embedded PostgreSQL, targeted; `npm run test:api` not run):
- `SerialFormatTest` 3, `SerialTrackingTest` 5, `SerialUnitRaceTest` 1, `PosSerialTest` 12, `SerialDemoSeedTest` 1,
  `PostedHistoryTruncationTest` 3 — 25 tests, 0 failures (first run: 1 failure in a new `PosSerialTest` assertion that
  read the line cost from a response field the receipt does not carry; fixed to read `pos_sale_lines`, rerun green).
- Regression: `ReadAccessDenyByDefaultTest` 6, `RoleAccessMatrixTest` 3, `DemoSeedChainTest` 1, `TransferAndCountTest`
  11, `PosCheckoutTest` 9, `PosReturnTest` 4, `PosPickupTest` 5, `PosConcurrencyRetryTest` 4, `PosRetailTypesTest` 9,
  `PosDocumentSnapshotTest` 4 — 56 tests, 0 failures. Spotless and test-compile passed.
- Web: vitest 470 tests in 71 files passed; typecheck, format check and production build passed.

Known limits: a SCRAPPED unit keeps counting against its lot until its stock is written off (the unregistered count is
conservative); on a receipted return the units go with the lots the stock went back to, so with several issued lots a
unit can land in another lot of the same line; the web transfer form checks status and warehouse, the source lot is
checked by the API on save. Not run: the full API suite, browser acceptance, the demo database start-up log.
## V113 client modules (MB-0h), 22 December 2026

- Branch `mb0h-v113`, targeted runs only (the lead runs the full suites). New tests: `platform.ModuleRouteCoverageTest`
  (3: every tenant `/api` route belongs to one module or is declared Base, no route claimed twice, every catalog
  pattern and state section reaches something; for each optional module a workspace without it, and without the
  modules that require it, gets 403 `MODULE_NOT_ENTITLED` with that module on every one of its routes and methods,
  over 300 routes, and `/api/state` shows none of its sections or an empty array), `platform.ClientModulesTest` (4:
  catalog, read, set, idempotent replay, no-op, `STALE_REVISION`, `MODULE_DEPENDENCY`, `CORE`/duplicate/unknown codes,
  plan requirements, apply-template, use-plan, platform and workspace audit, data kept while a module is off, the
  delete guard, provisioning with modules, list and detail `modules`/`modulesSource`/`lastActivityAt`),
  `platform.ClientModulesMigrationTest` (1: populated upgrade from the newest earlier migration, every plan and
  workspace keeps the former core, `workspace_plan` prefers the workspace set, the module check) and
  `operator.ClientModulesDemoSeedTest` (1: the trial persona on POS + Accounts + Inventory, idempotent).
- Existing tests updated where they meant "the old core": `ProvisioningIntegrationTest` (three new module rows, core
  check on items and partners), `ScopedSubscriptionAccessTest` and `IndustryPackageTest` (plans with the three
  former-core modules), `AccountActivationTest` (provisioning answer adds `modules`).
- One run of 27 classes, 135 tests: 134 passed, one expected-key failure in `AccountActivationTest`, fixed and rerun
  (15 passed). A second run of 7 classes (operator metrics, request logs, hosted demo, security hardening, encoded
  paths, MFA, manufacturing integration): 58 passed. Spotless check passed.
- Web: TypeScript, Prettier, 451 tests in 71 files (two new module tests: a POS + Accounts + Inventory client's pages,
  Warehouses adding only tabs, the new-order action needing Manufacturing, requirements inside the catalog) and a
  production build without a chunk-size warning.
- Not run: the full API suite, the demo upgrade of `.local` and browser QA (lead steps).

## V114 super-admin hardening and client admins (MB-0i), 22 December 2026

Backend on `mb0i-v114` (from `main` 135339e); the web console is built separately on `mb0-super-admin-web` against the
contract in `docs/api/API.md`, "MB-0i super-admin and client admins (V114 contract)".

- Behaviour: exactly one platform operator (database index and trigger; bootstrap never creates a second; break-glass
  recovery only on the server, `scripts/operator-recovery.sh`); step-up (password and authenticator code within five
  minutes) for every unsafe `/api/operator/**` request and the operator's recovery-code regeneration; operator
  sessions end after 15 idle minutes or 8 hours and a completed sign-in ends the other session; the operator's name is
  never locked, wrong passwords delay only the address that sent them; optional `OPERATOR_HOST` and
  `OPERATOR_ALLOWED_NETWORKS`; hash-chained platform audit with before/after, address and request id, and
  `GET /api/operator/audit/verify`; `GET /api/operator/audit?workspaceId=`; `POST /api/operator/session/keep-alive`;
  client-administrator management under `/api/operator/workspaces/{id}/admins` (links instead of passwords, no
  impersonation).
- Tests on `mb0i-v114`: new `OperatorHardeningTest` (12) and `OperatorClientAdminsTest` (3). Targeted run of every
  `platform`, `operator`, `deploy` and `audit` test class plus `ReadAccessDenyByDefaultTest`, `RoleAccessMatrixTest`,
  `EncodedPathFieldAccessTest`, `PostedHistoryTruncationTest` and `AuditLabelCoverageTest`: 159 tests, 0 failures,
  0 errors, 0 skipped. Spotless clean. The full API suite was not run by the feature agent (lead's serial run).
- Test change: operator tests share the one operator through `platform.OperatorFixture` instead of inserting their own.
- Not checked: the migration on a copy of a production database with several operators; a browser walkthrough of the
  console; the recovery script against a running Docker stack; no human security review.

### MB-0h/0i integration (`mb0-super-admin`), 22 December 2026

Branch `mb0-super-admin`: `main` 135339e merged with `mb0h-v113`, `mb0i-v114` and `mb0-super-admin-web` (3268aca), then
reconciled.

- Web on the final contracts: *Add client* is one `POST /operator/workspaces` with `modules` (the
  provision-then-save fallback is gone); the client list and page use the API's `modules`, `modulesSource` and
  `lastActivityAt`; module headings are the catalog's `group` (the web's own grouping is gone); a client's Activity tab
  uses `GET /operator/audit?workspaceId=` (no page filtering in the browser); *Stay signed in* calls
  `POST /operator/session/keep-alive` (CSRF, no `Idempotency-Key`, nothing on a timer) and keeps its `session`; the
  step-up dialog reads `stepUpValidMinutes` from the 401 `STEP_UP_REQUIRED` problem, `POST /operator/step-up` goes
  without an `Idempotency-Key`, and a command repeated after a step-up reuses its key even when the caller gave none;
  client-administrator calls use the V114 routes and answer types (the pre-V114 404 fallback, the unused
  `WorkspaceDrawer` and the old provisioning and activation-link forms are removed); the header shows
  `previousSignIn` and `lastLoginAddress`. TypeScript failed on a duplicate `WORKSPACE_MODULES_CHANGED` label; one
  label is kept and every V113/V114 platform and workspace audit code has one.
- Backend: `WORKSPACE_MODULES_CHANGED`, `PLAN_CREATED`/`PLAN_UPDATED` and `WORKSPACE_PLAN_CHANGED` write before/after
  to the platform audit; `WORKSPACE_PROVISIONED`'s after adds `modules` and `modulesSource`.
  `ClientModulesDemoSeed` runs as the one operator (`retired_at IS NULL`, as `ProvisioningDemoSeed`).
  `ClientModulesTest` and `ClientModulesDemoSeedTest` use `OperatorFixture` (stepped-up session) and assert the
  module change's before/after. `OperatorClientAdminsTest`'s two-seat plan adds `INVENTORY` (V113 requires it for
  sales and procurement).
- Targeted API run: every `platform`, `operator`, `deploy` and `audit` class (`ModuleRouteCoverageTest`,
  `ProvisioningIntegrationTest`, `AccountActivationTest`, `HostedDemoTest`, `DemoPersonaSwitchTest`,
  `SecurityHardeningTest` and the V113 classes among them) plus `ScopedSubscriptionAccessTest`, `IndustryPackageTest`,
  `ReadAccessDenyByDefaultTest`, `RoleAccessMatrixTest` and `AuditLabelCoverageTest`: 36 classes, 180 tests. First run
  1 failure (the seat-plan test above), after the fix 180 passed, 0 failures, 0 errors, 0 skipped. Spotless check
  passed.
- Web: TypeScript, Prettier, 480 tests in 75 files (31 in the four operator test files) and a production build without
  a chunk-size warning.
- Not run: the full API suite (`npm run test:api`, lead), the demo upgrade and browser QA.

### MB-0h/0i security review fixes (`mb0-super-admin`), 22 December 2026

Each finding of the review, its fix and the test that covers it.

- **M1, Unicode case folding.** The operator checks lower-cased the typed name in Java while the account lookup let
  PostgreSQL's `lower()` fold it, so with a libc-locale database a spelling such as `admİn@…` could load the operator
  while the host/network gate and the address delay missed it. Fix: one folding (`SecurityEvents.account`: NFKC, trim,
  Java root-locale lower case) used by the lookup (`lower(email)=?`), the lockout, the delay and the gate; after the
  account is loaded, `LockAwareAuthentication.additionalAuthenticationChecks` applies the gate and the delay again
  from the loaded account (outside: refused like a wrong password after hashing the password, not counted; waiting:
  429), and a failure of that account is counted as the operator's. Tests: `OperatorSecurityReviewTest`
  (`signInNamesAreFoldedOnce…`, `theOperatorGateAndDelayFollowTheLoadedAccount…` with an `İ` spelling and a lookup
  that folds like such a database, `aCompatibilitySpellingOfTheOperatorsNameMeetsTheSameGate` end to end).
- **M2, recovery link in Docker's logs.** The link went to standard output, which Docker's json-file driver keeps.
  Fix: the script adds `infrastructure/docker/compose.recovery.yaml` (`logging: driver: none`) after the deployment's
  compose files; the runner never logs the link and can write it instead to a new owner-only file
  (`app.operator.recovery.link-file`); OPERATIONS.md no longer claims "never to the log" and says what to do on a
  plain Java install. Test: `theRecoveryLinkFileIsNewAndReadableOnlyByItsOwner` (0600, refuses an existing file). Not
  run: the script against a Docker stack.
- **M3, distributed and IPv6 guessing.** Fix: IPv6 failures counted per `/64`; above 30 failures an hour every address
  waits until the hour's failures are back at 30, except `OPERATOR_ALLOWED_NETWORKS` and the addresses of the
  operator's last two completed sign-ins within 30 days; the name is still never locked. Tests:
  `ipv6FailuresAreCountedPerSlash64` (end to end), `aDistributedAttackDelaysEveryAddressButTheOperatorsOwn`.
- **M4, password change without step-up.** Fix: `AuthController` calls `OperatorStepUp.require` for the operator.
  Test: `theOperatorsPasswordChangeNeedsAFreshStepUp`.
- **M5, operator-issued links as impersonation.** Decision kept: links are still answered until MB-20a. Fix: no
  notification table existed, so the existing attention model is used: the ADMIN-only `subscription` state section
  adds `providerActions` (the last 7 days of the operator's administrator-login actions, from the workspace's own audit
  trail, never the link) and the web shows them in the attention center and overview (*Your service provider changed
  administrator logins*, linking to the audit trail); the console's link dialog says so. Documented as accepted risk in
  API.md and OPERATIONS.md ("deliver to the mailbox only once MB-20a exists"). Tests: `OperatorReviewFixesTest`
  (`everyProviderChangeToAnAdministratorLogin…`: added and link issued reach the admins, not planners, not other
  workspaces, no token), web `attention.test.ts`.
- **L1, chain inserts under REPEATABLE READ.** Fix: `OperatorModules.read` and `OperatorQuery.workspace` read in a
  read-only snapshot (`PlatformAudit.snapshot`) and write their audit entry after it; `PlatformAudit` refuses a write
  inside a REPEATABLE READ or SERIALIZABLE transaction with a clear error instead of a sporadic `chain_no` violation.
  Tests: `thePlatformAuditIsNeverWrittenInsideASnapshot`; `snapshotReadsAuditTheirViewsUnderConcurrentWriters`
  (8 threads, 40 mixed reads and writes, all succeed and the chain verifies).
- **L2, `OPERATOR_SIGN_IN_DELAYED` flooding the chain.** Fix: the chained entry marks only the start of an address's
  wait (once per address and 24 hours, none during a global wait) plus at most one global entry an hour; every failure
  stays a security event. Test: `theChainedAuditGetsOnlyTheStartOfAWaitAndOneGlobalEntryAnHour`.
- **L3, chain head anchor.** Fix, no new dependency: `GET /operator/audit/verify?anchorChainNo=&anchorHash=` checks a
  head written down earlier; OPERATIONS.md has a weekly routine with the backup check. Test:
  `anAnchoredHeadIsCheckedOnVerify`.
- **L4, module gaps.** Fix: without `INVENTORY` the item routes answer no stock figures, `/admin/imports` refuses
  opening stock (403 `MODULE_NOT_ENTITLED`, any spelling of the kind) and product rows with an opening quantity; the
  `metrics` section nulls figures of sections that are off; `ANALYTICS` requires `INVENTORY` and its counts and the
  shipment forecast follow their sections. Test: `aWorkspaceWithoutInventorySeesNoStockFiguresAndCannotImportOpeningStock`.
- **L5, per-process limits.** Documented (API.md, OPERATIONS.md, risk R13).
- **L6, empty `OPERATOR_ALLOWED_NETWORKS`.** Decision: a `SECURITY:` WARN at startup outside the demo profiles; the
  API still starts (ENVIRONMENTS.md). Not covered by a test (log output).
- **Integration gap.** `GET /operator/workspaces` applies `q` (name, code, package, administrator email; text, not a
  pattern) and `status` before paging. Test: `theWorkspaceListFiltersByNameCodeEmailAndStatusBeforePaging`.
- **Owner decision, Base only.** The *Add client* form accepts no ticked section (the API already did). Test: web
  `addClient.test.ts`.
- Targeted API run: the integration run's 36 classes (180 tests) plus the new `OperatorSecurityReviewTest` (10) and
  `OperatorReviewFixesTest` (4) and the classes of the other changed areas (`CsvImportTest`, `ProductImportJobTest`,
  `ItemMasterTest`, `LookupSearchTest`, `OperationsAnalyticsTest`, `ForecastQueryTest`, `PagedListsTest`; 46 tests):
  45 classes, 240 tests, 0 failures, 0 errors, 0 skipped (the 180 among them all pass). Spotless check passed.
- Web: Prettier check, TypeScript, 481 tests in 75 files and a production build without a chunk-size warning.
- Not run: the full API suite (`npm run test:api`, lead), the recovery script against Docker, browser QA of the new
  attention item and the workspace filters, and a database with a libc (non-C) collation for M1 (the test simulates its
  folding).

## V134 Ask ERP in Sinhala and English (D14), 27 December 2026

Branch `ask-sinhala` (from `main` 5b5028b0). No migration, state key or demo seed.

- Behaviour: owner questions in Sinhala script, Singlish and English (sales and receipts today or yesterday, cash
  difference, top sellers, low stock, expiring this week, tomorrow's bake, cake orders due, waste, margin alerts,
  payments to verify, branch comparison, wholesale credit) are answered in the question's language from
  `assistant/phrases/{en,si,si-Latn}.properties` with no model; `GET /api/assistant/settings` adds `examples` per
  language; every answer carries `language`; phone-width replies fold the figures under Details. The OpenRouter
  routing, model and provider settings are unchanged.
- New tests: `AssistantOwnerQuestionsTest` (9: language detection, three or more Sinhala, Singlish and English phrasings
  of each of the 13 questions, periods and days ahead, how-to questions left alone, follow-ups, the example chips read
  back as their question, template keys and slots, Rs. formatting, `NumberCheck` on Sinhala answers) and
  `AssistantOwnerAnswersTest` (1: on the Choice Of Collection demo chain, every owner question in the three languages
  with no model, each figure compared with the page's own endpoint; the role note in Sinhala; the cashier's own
  takings; the examples per language, bakery ones only with recipes). `AssistantAnswersTest` now expects a Sinhala
  answer to a Sinhala sales question, and an English answer with a Sinhala notice to a Sinhala stock question. Seven
  Sinhala and Singlish questions joined the offline evaluation set: 314/314 (language 21/21).
- Full API suite (`npm run test:api`, `MAVEN_OPTS=-Xmx1g`, to the end, 41 min): 1,601 tests, 2 failures, 0 errors, 3
  skipped. Both failures were this branch's: `CompanyScopeScanTest` (the two example-chip checks read `branches` and
  `wholesale_customers` without `in_company(<alias>.company_id)`; now scoped) and `PermissionCatalogueTest`
  (`docs/api/permissions.json` regenerated: it gains `AssistantController#examples` and `AssistantData#role`). After the
  fixes, and two narrower English triggers (bare "pending payments" and "baked goods sales"), a targeted run of every
  `assistant` test class plus `CompanyScopeScanTest`, `PermissionCatalogueTest` and `RoleAccessMatrixTest`: 78 tests,
  0 failures, 0 errors, 0 skipped. The full suite was not run a second time.
- Web: vitest 114 files, 956 tests passed; typecheck, `format:check`, build (no chunk warning) clean; Spotless and
  `check:tables` (325 rows) clean.
- Not checked: a browser walkthrough (agents do not start the app; see ACCEPTANCE.md, V134); a native speaker's review
  of the Sinhala and Singlish wording; the model's Sinhala wording on a live workspace (no real provider in tests).

## V135 Sinhala and Tamil at the shop (B6a), 27 December 2026

Branch `i18n-shop` (from `main` 1026c538). Migration `V135__receipt_language.sql`, demo seed
`pos.ReceiptLanguageDemoSeed` (`ORDER + 1350`), no state key.

- Behaviour: a `ta-LK` locale beside `en-LK` and `si-LK`; a language switcher on the sign-in screen and in the profile,
  remembered per device. The shop screens, listed in FEATURES.md, show Sinhala or Tamil from two lazy catalogs
  (`features/i18n/shop/{si,ta}`, about 1,640 entries and 56 status codes each). The English wording is the key and
  English is unchanged. Each register has a receipt language (EN, SI, TA, EN_SI) for 80 mm and 58 mm sales, returns, the
  drawer slip and the printer test. Everything prints as HTML through the browser and the printer driver with the
  system Sinhala and Tamil fonts. No raw ESC/POS exists, so nothing falls back to English.
- Demo (29 December 2026, owner request): the Choice Of Collection receipts print in English. The seed no longer sets
  Sinhala receipts; on a demo database where it did, it sets the front and cake counters back to English once
  (`demo-v135-english-` keys) and keeps any language the owner picks later.
- New tests:
  - Backend: `ReceiptLanguageTest` (2) and `ReceiptLanguageDemoSeedTest` (2).
  - Web: `receiptLanguage.test.ts` (11: every word per language; no English word left on a Sinhala or Tamil sale,
    return, drawer slip or printer test, on both papers).
  - Web: `shopCatalog.test.ts` (key and status parity, placeholders, script, one area per key, navigation, look-ups,
    the stylesheet's system fonts, word wrapping and 44 px touch targets).
  - Web: `locale.test.ts` (Tamil, the Colombo clock, `dateIn`/`dateTag`).
  - Web: render checks through `shopTesting.tsx` `expectTranslated`. Each screen renders in `si-LK` and `ta-LK`. A check
    fails on a missing key or on any English word left on the page, and the English render must still show English.
    Screens covered:
    - sign-in and profile
    - the till: catalog, search, current sale, key help, void dialog, shift close and recovery, X and Z reports,
      My shift, parked bills and cash movements
    - receipts, returns, sales reports and the pickup monitor
    - the cake calendar, the order form, pickups, partial collection and online cake requests
    - the bake plan and the baker's sheet
    - waste: leftovers, markdowns, expiring, report and settings
    - the business overview
    - notification setup, the delivery log, the test inbox and opt-outs
    - branch orders, transfers and stock; wholesale orders; dispatch and delivery notes
- Full API suite (`npm run test:api`, `MAVEN_OPTS=-Xmx1g`, run to the end, 42:43 min): 1,605 tests, 0 failures,
  0 errors, 3 skipped.
- Web: vitest 118 files and 1,021 tests passed. Typecheck and `format:check` are clean. The build shows no chunk
  warning: the entry is 184.83 kB (177.88 kB before) and PosPage 289.49 kB. The Sinhala (192 kB) and Tamil (221 kB)
  catalogs are lazy chunks that `index.html` does not preload. Spotless and `check:tables` (325 rows) are clean.
- Not checked:
  - a browser walkthrough at 390 px and at till width, and a print on the XP-80A (agents do not start the app; see
    ACCEPTANCE.md, V135)
  - a native speaker's review of the Sinhala and Tamil wording

## Hosted owner demo update, 29 December 2026

erp.dexlanka.com (Cloudflare Worker `erp` building `main`; Railway service `erp-demo-api`) updated to main `d5e51b54`:
English receipts for the Choice Of Collection sample registers (`c5cd2ec9`) and the V136 desktop POS sidebar. The
Railway image was rebuilt from a fresh sample database, so its registers print English.

## V137 direct receipt printer pilot, 1 January 2027

Commit `dbe0a2fe` passed [GitHub verification](https://github.com/rashmithaRKL/ERP/actions/runs/53112967446/job/164470798424)
including the complete API suite, build and web checks. The secret scan also passed. Locally 1,032 web tests passed,
as did type checking, Prettier, the production build, Spotless, Go tests and go vet. The duplicate local API run was
stopped after CI passed. Its log showed Flyway validation, an empty database to V135 and a V116 upgrade to V135.
There is no schema change. The Cloudflare development branch preview check failed separately from CI.

Chrome with synthetic data verified the printer dialog at 1536 and 390 px, the V136 navigation toggle, and the
tablet rail. A simulated LAN picker accepted the 80 mm and 58 mm rasters, reconnected after reload, and refused a
width mismatch. Reviewed the raster images for ruler ends and multilingual text. USB, BLE and paired serial tests
use simulated transports. Physical printer, discovery, paper and cutter checks remain open. See
[the shop guide and verification matrix](clients/RECEIPT_PRINTING.md).

## V138 POS catalog between shifts, 2 January 2027

The online **New sale** screen now shows a searchable, read-only catalog when a shift is unavailable.
A pending payment still takes priority. No backend, permission, migration, posting or sample data changed.
See the [cashier and manager guide](clients/POS_SHIFT_GUIDE.md).

- Chrome with a simulated register at 1366 × 768 and 390 × 844 showed individual products during the
  cashier's own earlier-day shift. Searching, pressing Enter and clearing the search made no writes.
  Checked another cashier's stale shift, recovery awaiting review, a closed register and an active shift.
  The active shift kept its add buttons and payment controls.
- Local web tests passed (1,033), as did type checking, the release build, Prettier and Spotless.
  Flyway validated the schema, migrated an empty database to V135 and upgraded a populated V116 fixture.
  All 21 tests in PosSessionTest, PosShiftRecoveryTest, PosShiftRecoveryMigrationTest and
  LotExpiryBackfillUpgradeTest passed. The [full verification job](https://github.com/rashmithaRKL/ERP/actions/runs/53262284389/job/164943821876)
  was running the full API suite at the time of this record.

## V139 hosted sample counter refresh, 2 January 2027

[Deployment-only helper](../tools/hosted-sample/README.md) compiled against the deployed API JAR with Java 21.
No production application, schema or UI changes. The Railway build applied the 83 migrations up to V135 in an
empty sample cluster, confirmed zero open shop shifts before the snapshot and two open after restoring into a
second cluster and running the open, close and reopen check. The schedule test checked the Colombo midnight
boundary, retry times, leap day and year-end. A live midnight rollover has not yet been observed.

The new container reported the current date. The owner login showed the current Cake shift and the Front shift
belonged to the sample cashier. In Chrome, 34 product buttons, the cart, offline readiness and payment controls
were present. Selecting an item returned a successful quote and enabled Review & Pay. No sale was submitted.

## V140 counter layout and receipt page length, 2 January 2027

Every counter keeps the product grid and the Current Sale panel. A counter that is closed or open under another
cashier shows why selling is blocked, and **Go to** returns the cashier to their own open shift. **My shift** is
beside Current Sale. Receipts printed through the browser now set the page length from their content, with 3 mm of
side space on 80 mm paper. Web only. No backend, schema or sample data changed.

- Local web tests passed (1,035), as did type checking, Prettier and the production build without a size warning.
  The API suite was not run locally.
- Chrome with simulated data opened and closed a shift, checked the other two counters, and checked 390, 768 and
  1024 px widths, recovery awaiting review and an earlier-day shift.
- Chrome produced one page for each 80 mm and 58 mm test slip, and one 353 mm page for a long 80 mm receipt.
- A Technopos XP-T361U with its Windows driver split receipts, cut the left edge and printed upside down before this
  change. The new page length has not been checked on that printer. Rotation is a driver setting.

## V141 driver-free printer bridge, 2 January 2027

The local helper now prints to USB and paired Bluetooth printers on Windows as well as network printers, in ESC/POS or
TSPL, with settings to turn the receipt and move it right. Web and helper only. No backend, schema or sample data changed.

- Go tests and go vet passed, including go vet for Windows. Local web tests passed (1,035), as did type checking,
  Prettier and the production build.
- Chrome used the real helper page with simulated printers: choosing a USB printer, its saved settings after reopening,
  the print request, and a mismatched printer. The helper refused a USB printer that was not connected.
- The Windows USB and Bluetooth code has been compiled but not run. Every connection still needs a real printer.
