# Phase 0 audit — platform (P1 Organization, P2 Security and audit trail, P3 Workflow, P20 Integration, P22 AI)

Branch `phase0-enterprise-audit` (main at V67). This is a documentation-only audit: no code, migrations or data were changed, and no tests were run.
Path prefixes used below:

- `J/` = `services/erp-api/src/main/java/lk/dexlanka/erp/`
- `M/` = `services/erp-api/src/main/resources/db/migration/`
- `W/` = `apps/erp-web/src/`

Requirement rows are in `platform.csv`: 167 rows in total.

## Scope & coverage

**What I read**

- **Platform package**, in full: `J/platform/Store.java`, `SecurityConfig.java`, `SessionGuard.java`, `Actor.java`, `ErpUser.java`, `LoginRateLimit.java`, `EntitlementInterceptor.java`, `WarehouseAccessEnforcement.java`, `Passwords.java` and `MfaPolicy.java`.
- **Platform package**, in part: `Entitlements.java`, `AuthController.java`, `QueuedWriteOwner.java` and `MfaSecrets.java`.
- **Admin package:** `J/admin/ApprovalPolicyService.java` (header, policy model, `evaluate`, `requireApprover`), `UserAdminService.java` (role and last-admin rules), `AuditQuery.java`, `AdminController.java`, and the import limits in `ImportService.java`, `CsvFile.java` and `AdminCommands.java`.
- **Reporting:** `J/reporting/StateSection.java`, `StateQuery.java` and every `*StateSections` registration (who sees which `/api/state` key).
- **Web:** `J/web/PackagedWebConfiguration.java`.
- **Configuration and deployment:** `application.yml`, `application-demo.yml`, `.env.example`, `infrastructure/docker/{Caddyfile,nginx.conf}`, `.github/workflows/verify.yml`, and the TLS, encryption and secrets sections of `docs/deployment/OPERATIONS.md`.
- **Migrations:** `M/V1` (tenants, users, audit, outbox, idempotency, immutability triggers), `M/V8` (approval policies), `M/V37` (site and warehouse grants), `M/V42` (platform audit), and the role CHECK changes in V11 and V24.
- **Tests:** `RoleAccessMatrixTest`. I also listed the security, tenant-isolation, MFA, audit and approval test classes (named per row in the CSV).

**Checks I ran myself**

- **Unscoped SQL:** a static scan of every SQL string literal in `J/` for a missing tenant predicate. It found 63 literals without the word "tenant". Every one was reviewed: they are installation-level (users and operators at sign-in, licensing, backup, operator console), primary-key lookups, or fragments whose `WHERE tenant_id=?` sits in a concatenated constant.
- **Read checks:** a count of `allow()` calls per `*Query` class.
- **Spec drift:** a diff of controller mappings against `.openapi/openapi.json`.

**Delegated to two read-only search agents, then spot-checked**

I re-read the cited lines of `CatalogService.approveBom`, `ManufacturingService` approve, `SalesService.confirm`, `RefundService`, `OpenRouterAssistant` and `AssistantEvidence` myself.

- A sweep of workflows and approvals across the domain packages.
- A sweep of integrations and the assistant (`J/assistant/*`, telemetry, forecasting, outbound HTTP clients).

**Not inspected**

- `licensing/*` beyond the key algorithm (Ed25519, `J/licensing/KeyRing.java:107`).
- `operator/ProvisioningService` internals.
- `MfaService` and `OperatorMfaService` line by line.
- The frontend route and role table (`routes.tsx`) in detail.
- Windows deployment scripts (`deploy/windows/*`).
- Every individual controller's read paths. The "reads not gated" finding is based on the per-class count plus `ProcurementController`/`ProcurementQuery`, which I read.

No test suite was run; test names are cited from source only.

## How it actually works

**1. Sign-in**

- Form login at `/api/auth/login` (`J/platform/SecurityConfig.java:84-131`): bcrypt cost 12, then either MFA pending or a password session.
- The principal is an `ErpUser(Actor(id, tenant, email, name, role))` held in the HTTP session.
- One role per user. `users.email` is unique across the whole installation (`M/V1__manufacturing_core.sql:2`), so a user belongs to exactly one tenant.

**2. Each request**

Filters run in this order:

1. `LoginRateLimit` (login only).
2. `SessionGuard`. It looks up the user row and refuses deactivated users, suspended tenants and a changed `session_version`. It refreshes the role in place, and applies the MFA-pending, forced password change and MFA set-up gates (`J/platform/SessionGuard.java:116-183`).
3. Spring CSRF (session token).

Then the interceptors run:

1. `QueuedWriteOwner` (order -3).
2. `WarehouseAccessEnforcement` (order -2): an allowlist for warehouse-scoped accounts.
3. `EntitlementInterceptor` (order -1): the operator/workspace boundary, plan modules and the expired-trial read-only rule.
4. The licence read-only interceptor.

**3. Authorization**

- It happens inside services through `a.allow("ROLE", ...)` (`J/platform/Actor.java:17-20`). ADMIN passes every check.
- Approvals call `ApprovalPolicyService.approverDecision(...).requireApprover(a)`, which bans the creator even when the creator is ADMIN (`J/admin/ApprovalPolicyService.java:155-158`).

**4. Commands**

- `Store.once` locks the tenant row (`SELECT … FOR UPDATE`) and checks the `Idempotency-Key` against `idempotency_keys`: a replay returns the stored result, and a different body with the same key gets 409.
- Business rows, `Store.ledger` (stock), `Store.journal` (balanced, period-checked) and `Store.audit` (an `audit_events` row plus an `outbox_events` row) all commit in one transaction (`J/platform/Store.java:118-232`).

**5. Database protection**

- Row triggers refuse UPDATE and DELETE on `audit_events`, `stock_ledger`, `journal_*` and other history tables (`M/V1__manufacturing_core.sql:37-41`).
- 278 composite `(tenant_id, id)` foreign keys keep references inside a tenant.

**6. Reads**

- Every query is scoped by `tenant_id` from the Actor.
- `/api/state` assembles sections. Each section can be limited with `visibleToRoles`; only 13 of 38 are, and the unrestricted ones include lots with values, purchases, sales and items (`J/reporting/StateQuery.java:48-52`).
- Many list and detail queries never call `allow()`, so any signed-in role can read them.

**7. Approvals**

- There are 7 document types on `ApprovalPolicyService`: MO, PO, stock adjustment, manual journal, supplier payment, customer write-off and supplier write-off.
- Each has one level: a yes/no "required" flag, one amount threshold and a list of approver roles.
- Separately coded maker-checker flows: NCR concession, CAPA verification, maintenance work order and routing approval.
- There is no email, escalation or delegation. Notifications are attention counts the browser derives from `/api/state`.

**8. Assistant (Ask ERP)**

- Fixed rules choose evidence using the caller's Actor (`J/assistant/AssistantEvidence.java:157-187`).
- An optional free OpenRouter model only rephrases that evidence.
- Live data leaves the server only for allowlisted tenants, with `data_collection=deny` and `zdr` (`J/assistant/OpenRouterAssistant.java:88-92,134-139`).
- The model gets no tools. The only action the assistant offers is a cycle-count proposal that the user submits through the normal command.

**9. Integrations**

- Session cookie only; no machine credentials.
- Outbound HTTP: OpenRouter and the licence online check.
- Telemetry is an ADMIN uploading a JSON file.
- CSV import covers three kinds. CSV exports escape formula cells.
- The outbox is written but never dispatched.

## Findings

| # | Severity | Finding | Evidence | Proposed fix |
|---|---|---|---|---|
| F1 | **High** | **Reads are not role-gated on the server; only the UI hides them.** `ItemQuery`, `InventoryQuery`, `ProcurementQuery`, `SalesQuery`, `MaintenanceQuery`, `NcrQuery`, `RecallQuery`, `ManufacturingQuery`, `RoutingQuery` and others have 0 `allow()` calls. For example, OPERATOR and VIEWER can call `GET /api/purchases/invoices` and `/api/purchases/orders`, although `/purchasing` is hidden from them. `RoleAccessMatrixTest` only proves permitted roles are *not* refused; it asserts 403 for a hand-picked list. | `J/procurement/ProcurementController.java:68`; `J/procurement/ProcurementQuery.java:293`; `services/erp-api/src/test/java/lk/dexlanka/erp/RoleAccessMatrixTest.java:64-71,419-467` | Add read permissions per module in the query services. Generate the negative half of the matrix: for every page a role cannot see, each read endpoint answers 403. |
| F2 | **High** | **Cost and value data reach every role.** These `/api/state` sections have no role filter: `lots` (`l.*` including `unit_cost`, plus `value_amount`), `purchases` (PO `total`), `sales`, `items`, `bomCosts`. No field-level control exists. | `J/reporting/InventoryStateSections.java:22,27`; `J/procurement/ProcurementStateSections.java:26-31`; `J/catalog/BomStateSections.java:22`; `J/catalog/CatalogStateSections.java:26-33` | Add field permissions (`cost.view`, `price.view`) to the projections and tests that assert those fields are absent for OPERATOR and VIEWER. |
| F3 | **High** | **Audit rows record the actor's display name, not the user id.** `audit_events.actor = a.name()`. After a rename, or with two users of the same name, history cannot be attributed. There is also no entity id, before/after values, correlation id, IP or user agent. | `J/platform/Store.java:216-224`; `M/V1__manufacturing_core.sql:24` | Add `actor_id`, `actor_email`, `entity_type`, `entity_id`, `changes jsonb`, `request_id`, `ip` and `user_agent` (additive migration; old rows keep the name). |
| F4 | **High** | **ADMIN breaks segregation of duties.** ADMIN passes every `allow()` and can approve journals and payments. It can also create users and reset passwords (so it can create and sign in as a second approver), and switch an approval policy off or raise its threshold. The self-approval ban stops only the literal creator. | `J/platform/Actor.java:18`; `J/admin/ApprovalPolicyService.java:146,271-302`; `J/admin/UserAdminService.java:100-118` | Make finance approval a permission ADMIN does not hold implicitly. Add SoD conflict rules and alerts on policy changes, and consider requiring a second admin to change policies. |
| F5 | **High** | **The login rate limit breaks behind the Docker proxy.** `LoginRateLimit` keys on `req.getRemoteAddr()`. nginx sets `X-Forwarded-For`, but Spring is not configured to trust it (no `server.forward-headers-strategy`), so every user shares one bucket of 10 attempts per minute. A single attacker can lock everyone out of sign-in. There is no per-account login lockout, and the counter is in memory per process. | `J/platform/LoginRateLimit.java:23-36`; `infrastructure/docker/nginx.conf:13-14`; `services/erp-api/src/main/resources/application.yml:1-10` | Trust forwarded headers from the known proxy only. Add a per-account sliding window backed by the DB; keep per-IP. |
| F6 | Medium | **Tamper resistance of the audit log is partial.** There is no TRUNCATE trigger and no hash chain. In the Docker deployment the application credential owns the schema, so it can disable triggers. | `M/V1__manufacturing_core.sql:41`; `docs/deployment/OPERATIONS.md:169` | Add a statement-level TRUNCATE guard, a `prev_hash` chain with a verification job, and a non-owner runtime role everywhere (Windows already separates roles). |
| F7 | Medium | **Tax invoices and credit notes get random, non-sequential numbers.** Numbers are `INV-2026-1A2B3C`. Sequential invoice numbering is normally a statutory expectation. `Store.number` has no collision retry, so a birthday collision is likely after a few thousand documents of one prefix in a year; it surfaces as a 409 the user must retry. | `J/platform/Store.java:207-211`; `J/receivables/InvoiceService.java:106`; `J/receivables/CreditNoteService.java:194` | Add numbering series (company, document type, prefix, next value) allocated under a row lock. Tax/accounting specialist to confirm the requirement. |
| F8 | Medium | **Workspace user sign-ins and failures are not audited.** Only operator sign-ins are logged, so there is nothing to detect brute force or suspicious access from. | `J/platform/SecurityConfig.java:121-136`; `J/platform/AuthController.java:245` | Write a security event log (success, failure, MFA failure, lockout) and alert on thresholds. |
| F9 | Medium | **The outbox is never consumed.** `outbox_events` gets a row with every audit event; nothing reads it, the status is hard-coded `NOT_CONFIGURED`, and there is no retention. `idempotency_keys` is never purged either. | `J/platform/Store.java:225-231`; `J/reporting/AuditStateSections.java:27`; `M/V1__manufacturing_core.sql:25-26` | Add a dispatcher (email, webhooks, notifications) with retries and a dead letter, plus retention jobs. |
| F10 | Medium | **Refunds post with no second person.** Customer and supplier refunds post immediately for FINANCE. Sales order confirmation has no approval. BOM approval has no maker-checker, although routing approval does. | `J/receivables/RefundService.java:43-47`; `J/payables/SupplierRefundService.java:46-47`; `J/catalog/CatalogService.java:119-142`; `J/routing/RoutingService.java:110-112` | Add `CUSTOMER_REFUND` and `SUPPLIER_REFUND` policies and an author ≠ approver rule on BOMs. |
| F11 | Medium | **Approval policy defaults are hardcoded in LKR.** Thresholds of Rs 50,000, 1,000 and 5,000 are constants. Policy roles are a regex CHECK over role names. | `J/admin/ApprovalPolicyService.java:88-92`; `M/V8__administration.sql:43-44` | Seed defaults as data per company and currency; reference roles by id. |
| F12 | Medium | **Roles are hardcoded.** There are nine roles in a CHECK constraint and around 350 string `allow()` calls. Roles cannot be configured, combined or customised. Missing roles: auditor, finance manager, purchasing, factory manager, HR, portal users. | `M/V24__general_ledger.sql:17-19`; `J/platform/Actor.java:11-20` | Permission model as described in subphase PL-2. |
| F13 | Medium | **No dependency or vulnerability scanning.** CI runs `npm ci --no-audit` and has no Dependabot, OWASP dependency-check or SBOM. | `.github/workflows/verify.yml:18` | Add these to CI. |
| F14 | Low | **No global request-body size cap without nginx.** In the Windows packaged deployment the API serves directly. Imports are capped at 2M characters, but other JSON bodies are not. | `infrastructure/docker/nginx.conf:6`; `J/admin/AdminCommands.java:25` | Set a Tomcat/Spring max request size. |
| F15 | Low | **The OpenAPI spec is hand-written and drifting.** `POST /api/assistant/ask` and `GET /api/assistant/settings` are missing. The API is unversioned. | `.openapi/openapi.json`; `J/assistant/AssistantController.java:21` | Add a contract test (mappings against the spec) and a `/api/v1` alias. |
| F16 | Low | **Assistant guards are thin.** Prompt-injection defence is a single prompt instruction with no adversarial test. The only rate limit is a process-wide `Semaphore(3)`, with no per-user or per-tenant limit. Live data goes to free third-party models; `zdr` is set, but this still needs a DPA. | `J/assistant/OpenRouterAssistant.java:35-41,48,134-139` | Add adversarial tests, a per-user limit, and legal review of the data processing terms. |
| F17 | Low | **The published demo MFA key could be used in production.** The key is committed, scoped to the demo profile, but nothing stops a production start that uses it. | `services/erp-api/src/main/resources/application-demo.yml:5` | Refuse to start outside the demo profile when this key is configured. |
| F18 | Info | **Tenant isolation is sound but convention-based.** I found no unscoped business query, and more than 38 test classes probe another tenant. There is no PostgreSQL RLS and no lint, so the next unscoped query would go unnoticed. | `J/platform/Store.java:58`; e.g. `SalesDocumentsTest.anotherTenantsDocumentsAreNotFound` | Add RLS as defence in depth and a SQL lint test. |
| F19 | Info | **The tenant-wide row lock serializes every write command of a tenant.** It is correct, but it limits throughput for a busy multi-site tenant. | `J/platform/Store.java:118-119` | Measure first (ARC audit); later move to per-document or per-aggregate locks. |

## Gaps vs the master prompt (most valuable first)

**P2 Security**

1. A configurable permission model: roles as data, several roles per user, module, field and record permissions. Today there are 9 fixed roles and reads are gated only for some endpoints (F1, F2, F12).
2. Segregation-of-duties hardening, so ADMIN is not an implicit approver (F4).
3. Audit trail completeness: actor id, entity, before/after values, correlation id, request context (F3).
4. A security event log and per-account brute-force protection that works behind the proxy (F5, F8).
5. Dependency scanning and a pen test (F13; the pen test is an open item in `AGENTS.md:64`).
6. SSO (OIDC) and session/device management.

**P3 Workflow**

1. A multi-level, conditional, currency-aware approval engine with delegation and escalation. Today there is one level and one threshold per type.
2. A persisted approval history and notifications, plus email through an outbox dispatcher (F9).
3. Missing document workflows: purchase requisitions, material requests, sales quotations, refunds (F10), ECR/ECO, leave, payroll.
4. Configurable sequential numbering series (F7).
5. Custom fields and configurable forms.

**P1 Organization**

1. A company level under the tenant, with memberships and org switching. Today company = tenant and one user belongs to one tenant.
2. Org-scoped access for all roles. Today site and warehouse grants only restrict a special warehouse-scoped account type (`J/platform/WarehouseAccessEnforcement.java:31-53`).
3. Departments, cost centers, branches, and warehouse zones and bins.
4. Intercompany transactions and consolidation (these depend on 1 and on FIN multi-currency).

**P20 Integration**

1. Machine credentials (API keys or OAuth client credentials with scopes).
2. Webhooks with signatures, built on an outbox dispatcher.
3. An integration log, an adapter SPI, rate limits per credential.
4. Bank statement import (V50 reserved), then scanners and labels, payment gateways and e-commerce/POS adapters.
5. API versioning and an OpenAPI contract test.

**P22 AI**

1. Fix F1 first: the assistant inherits the open reads.
2. Adversarial prompt-injection tests.
3. Rule-based financial anomaly checks.
4. Predictive maintenance only after real telemetry ingestion.
5. OCR with human review.

## Proposed subphases

| # | Subphase | Objective | Depends on | Size | Migration | Acceptance criteria |
|---|---|---|---|---|---|---|
| PL-1 | Access-control hardening (no model change) | Close F1, F2 and F5 with the current roles | — | M | N | (1) A generated test asserts 403 for every read endpoint of every page hidden from a role. (2) OPERATOR and VIEWER responses (state, items, lots, purchases) carry no cost or value fields. (3) Two clients behind the proxy are rate-limited independently, and an account is throttled after N failures from any IP. (4) The full suite stays green. |
| PL-2 | Permission-based RBAC | Roles as data; several roles per user; permission catalogue per module; field permissions | PL-1 | XL | Y | (1) The 9 existing roles are seeded and reproduce `RoleAccessMatrixTest` unchanged. (2) An admin creates a custom role from permissions without a deploy. (3) `approval_policies` references roles by id. (4) Auditor, finance manager and purchasing roles are seeded. (5) The web navigation is driven by permissions from `/api/auth/me`. |
| PL-3 | Audit trail v2 and security events | F3, F6, F8 | — | M | Y | (1) Each new audit row has `actor_id`, entity type and id, `request_id`, IP, user agent and a `changes` diff where it applies. (2) TRUNCATE is refused and a hash chain verifies. (3) Sign-in success and failure are recorded and an alert fires on a threshold. (4) Audit export includes the new columns. |
| PL-4 | Segregation of duties | F4, F10, F11 | PL-2 | M | Y | (1) ADMIN without the approver permission gets 403 on journal and payment approval. (2) Policy changes need a reason and are audited, with an optional second-admin rule. (3) Refund policies are added. (4) BOM approval enforces author ≠ approver. (5) An SoD conflict report is available. |
| PL-5 | Company layer and memberships | Tenant → Company; memberships; org switching; company-scoped settings, periods and numbering | PL-2 | XL | Y | (1) Every existing tenant gets one default company and the suite passes untouched. (2) Two companies in one tenant are isolated (404 across). (3) A user switches company without re-login. (4) Approval policies, periods and tax registration are per company. (5) Postgres RLS is enforced on the tenant (and later company) column. |
| PL-6 | Site, department and cost-center scope | Org-specific access for all roles; departments; cost centers (with FIN) | PL-5 | L | Y | (1) A user granted site A sees no site-B orders, stock or machines in lists, details, exports or `/api/state`. (2) Departments and cost centers can be assigned to documents and journal lines. (3) Reports filter by site and cost center. |
| PL-7 | Numbering series | F7 | PL-5 | M | Y | (1) INV and CN numbers are gap-free sequential per company and fiscal year. (2) Prefix and padding are configurable. (3) 50 concurrent allocations produce no duplicates. (4) Existing numbers are unchanged. |
| PL-8 | Workflow engine v2 | Multi-level, conditional, delegation, escalation, approval history | PL-2, PL-3 | L | Y | (1) A PO above 1M needs two approvals in order. (2) A delegate approves during the delegation window and the audit names both people. (3) An overdue step escalates on schedule. (4) The approval history lists every decision with comments. (5) Existing single-level behaviour is the default. |
| PL-9 | Outbox dispatcher, notifications and email | F9 | PL-3 | M | Y | (1) Outbox rows are delivered at least once with backoff and a dead letter. (2) Persisted in-app notifications with unread counts. (3) SMTP adapter; without SMTP settings the state is NOT_CONFIGURED, not faked. (4) Retention jobs purge old outbox and idempotency rows. |
| PL-10 | Integration platform | API credentials and scopes, webhooks, integration log, `/api/v1`, OpenAPI contract test | PL-2, PL-9 | L | Y | (1) A service account calls a scoped endpoint with an API key and gets 403 outside its scope. (2) Webhooks are HMAC-signed with timestamp and duplicates are detected. (3) Every call is logged in the integration log. (4) The contract test fails on spec drift. |
| PL-11 | Security assurance | Dependency scanning, SBOM, ASVS self-assessment, pen test | PL-1 | M | N | (1) CI fails on a critical CVE. (2) An SBOM is published. (3) The ASVS L2 checklist is documented. (4) The external pen-test findings are resolved. |
| PL-12 | AI hardening | Adversarial tests, per-user limits, DPA, anomaly rules | PL-1 | S | N | (1) An item name containing instructions does not change the answer or produce an action. (2) Per-user and per-tenant limits are enforced. (3) Live tenants are opted in from the DB with a recorded consent. (4) The first three anomaly rules each have tests. |

## External blockers

- **Penetration test:** needs an external tester.
- **SSO:** needs customer identity-provider tenants (Entra ID or Google) and their credentials.
- **Email:** needs customer SMTP or relay credentials.
- **Integration adapters:** payment gateway, bank statement formats, e-commerce and POS each need vendor credentials and sandbox accounts.
- **Assistant:** a DPA or legal review of sending ERP data to OpenRouter and its free model providers, even with `zdr`.
- **Invoice numbering:** a Sri Lanka tax/accounting specialist must confirm the sequential tax-invoice numbering and retention rules (F7).
- **Encryption at rest:** depends on the customer platform (BitLocker or volume encryption); this can only be verified on site.
- **Hardware integrations:** barcode scanners, label printers and biometric or IoT devices need physical devices for testing.
- **Planned, not built:** V50 (bank reconciliation) and V52 (HR) are reserved slots and block the bank-import and leave/payroll workflow rows.
