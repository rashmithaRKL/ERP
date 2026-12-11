# 07 — Security audit

**Summary.** This is a code-reading review, not a penetration test. No tool scanned the running system and nobody
attacked it. Within that limit, the foundations are good: tenant isolation held under a scan of every SQL literal,
sessions, CSRF, passwords and TOTP MFA are well built, and SQL uses placeholders. The serious problems are about
authorization and accountability inside a tenant. Reads are not role-gated on the server, so any signed-in role can
fetch purchasing, sales and cost data that the UI hides. ADMIN can defeat segregation of duties. Audit rows name a
display name rather than a user. Unexpected errors leave no log. The login rate limit collapses to one bucket behind
the Docker proxy. Several business controls can be bypassed by one person (SALES raising a credit limit, single-person
refunds and reversals). No dependency, secret or static scanning runs in CI. Every finding below comes from
`audit/platform.md`, `audit/foundation.md`, `audit/finance.md`, `audit/commercial.md`, `audit/supply.md` or
`audit/manufacturing.md`; eight were re-checked by the lead in the code (`01-codebase-audit.md`). No compliance,
certification or ASVS level is claimed.

## Findings, ranked

Severity is the domain auditor's. "Lead" marks findings the lead confirmed in the code. OWASP refers to the
OWASP Top 10 (2021) category used for the mapping below.

### High

| # | Finding | Evidence | Fix | OWASP | Rows | Source |
|---|---|---|---|---|---|---|
| S1 | **Reads are not role-gated on the server.** `ItemQuery`, `InventoryQuery`, `ProcurementQuery`, `SalesQuery`, `MaintenanceQuery`, `NcrQuery`, `RecallQuery`, `ManufacturingQuery`, `RoutingQuery` and others have no `allow()` call. `EntitlementInterceptor` checks plan modules, not roles. OPERATOR and VIEWER can call `GET /api/purchases/invoices`. `RoleAccessMatrixTest` asserts 403 only for a hand-picked list. Traces (suppliers, customers, costs) are readable by every role; PLANNER reads the full journal by design. (Lead) | `procurement/ProcurementController.java:68`; `ProcurementQuery.java:293`; `RoleAccessMatrixTest.java:64-71,419-467`; `traceability/TraceController.java:11`; `reporting/ReportQuery.java:140` | Read permissions per module in query services; generated deny-by-default test for every hidden page | A01 | SEC-017, SEC-047, SEC-048 | `audit/platform.md` F1; `audit/manufacturing.md` F14; `audit/commercial.md` 11 |
| S2 | **Cost and value data reach every role.** The `/api/state` sections `lots` (unit cost, value), `purchases` (PO totals), `sales`, `items` and `bomCosts` have no role filter; no field-level control exists. | `reporting/InventoryStateSections.java:22,27`; `procurement/ProcurementStateSections.java:26-31`; `catalog/BomStateSections.java:22` | Field permissions (`cost.view`, `price.view`) in projections, with tests that the fields are absent for OPERATOR and VIEWER | A01 | SEC-004, SEC-050 | `audit/platform.md` F2 |
| S3 | **ADMIN breaks segregation of duties.** ADMIN passes every `allow()`, can approve journals and payments, create users and reset passwords (so can create and use a second approver), and switch an approval policy off or raise its threshold. The self-approval ban stops only the literal creator. | `platform/Actor.java:18`; `admin/ApprovalPolicyService.java:146,271-302`; `admin/UserAdminService.java:100-118` | Finance approval as a permission ADMIN does not hold implicitly; SoD conflict rules; alerts and optional second-admin approval for policy changes | A01, A04 | SEC-008 (P0) | `audit/platform.md` F4 |
| S4 | **Login rate limit breaks behind the proxy; no account lockout.** `LoginRateLimit` keys on `getRemoteAddr()`. nginx sets `X-Forwarded-For` but Spring does not trust it, so all users share one bucket of 10 attempts per minute: one attacker can lock everyone out. The counter is in memory per process. (Lead) | `platform/LoginRateLimit.java:23-36`; `infrastructure/docker/nginx.conf:13-14`; `application.yml:1-10` | Trust forwarded headers from the known proxy only; DB-backed per-account sliding window; keep per-IP | A07 | SEC-018, SEC-051 | `audit/platform.md` F5; `audit/foundation.md` F12 |
| S5 | **Unexpected server errors are not logged.** `ApiErrors.database` turns any unexpected data-access error into a 500 with no log statement; there is no correlation id and no logging configuration. Production failures, including attacks that trigger errors, leave no trace. | `platform/ApiErrors.java:58-69` | Log every 5xx at ERROR with a correlation id returned to the client; structured logs | A09 | ARC-022 (P0) | `audit/foundation.md` F1 |
| S6 | **Audit rows cannot reliably attribute actions.** `audit_events.actor` is `a.name()`, the display name. No user id, entity id, before/after values, correlation id, IP or user agent. After a rename, or with two users of the same name, history cannot be attributed. (Lead) | `platform/Store.java:216-224`; `V1:24` | Additive columns `actor_id`, `actor_email`, `entity_type`, `entity_id`, `changes`, `request_id`, `ip`, `user_agent` | A09 | SEC-057 (P0), SEC-061 to SEC-066 | `audit/platform.md` F3 |
| S7 | **SALES can set or raise a customer's credit limit,** the control SALES is subject to. The audit row has no old and new values. | `catalog/PartnerService.java:31-38,73`; `catalog/CatalogService.java:149-160` | Restrict to FINANCE/ADMIN (403 otherwise); audit before/after | A01 | CRM-024 (BROKEN, P0) | `audit/commercial.md` 2 |

### Medium

| # | Finding | Evidence | Fix | OWASP | Rows | Source |
|---|---|---|---|---|---|---|
| S8 | Workspace user sign-ins and failures are not audited; only operator sign-ins are. Nothing to detect brute force from. | `SecurityConfig.java:121-136`; `AuthController.java:245` | Security event log (success, failure, MFA failure, lockout) with threshold alerts | A09 | SEC-023, SEC-024 | `audit/platform.md` F8 |
| S9 | Audit tamper resistance is partial: no TRUNCATE trigger, no hash chain; in Docker the application credential owns the schema and can disable triggers. | `V1:41`; `OPERATIONS.md:169` | TRUNCATE guard; `prev_hash` chain and verification job; non-owner runtime role everywhere | A08, A09 | SEC-014 | `audit/platform.md` F6 |
| S10 | No dependency, vulnerability, secret or static scanning. CI runs `npm ci --no-audit`; no Dependabot, OWASP dependency-check, SBOM, CodeQL or gitleaks. | `.github/workflows/verify.yml:18-23` | Add these to CI; fail on a critical CVE | A06 | SEC-021, TST-013 | `audit/platform.md` F13; `audit/foundation.md` F6 |
| S11 | Single-person financial actions: customer and supplier refunds post immediately; period reopen, GL reversal and customer credit notes need no second person. | `RefundService.java:43-47`; `SupplierRefundService.java:46-47`; `PeriodService.java:101-114`; `ReversalService.java:38`; `CreditNoteService.java:63` | Approval policy types with creator ≠ approver | A04 | WF-023, FIN-026, FIN-031 | `audit/platform.md` F10; `audit/finance.md` F3 |
| S12 | Roles are hard-coded: nine roles in a CHECK, about 350 string checks; no auditor, finance-manager or purchasing role. | `V24:17-19`; `Actor.java:11-20` | Permission-based RBAC | A01 | SEC-001, SEC-002 (P0), SEC-037, SEC-040 | `audit/platform.md` F12 |
| S13 | Approval defaults are LKR constants (Rs 50,000, 1,000, 5,000); policy roles are a regex CHECK over role names. | `ApprovalPolicyService.java:88-92`; `V8:43-44` | Defaults as data per company and currency; roles by id | A04 | WF-002 | `audit/platform.md` F11 |
| S14 | Login, MFA and password-change limits and sessions live in process memory; they are not shared across instances. | `LoginRateLimit.java:18`; ADR-008 | JDBC-backed sessions and limits before scaling out | A07 | SEC-018 | `audit/foundation.md` F12 |
| S15 | Business controls one person can bypass: customer returns post stock and reverse revenue with no authorization; supplier invoice price variances post with no tolerance or hold; a credit hold does not block dispatch. | `ReturnsService.java:32-35,120-133`; `SupplierInvoiceService.java:255-262,303-325`; `SalesService.java:150-176,270-305` | RMA with approval; tolerance and payment hold; credit policy at confirm and dispatch | A04 | LOG-015, SCM-021, CRM-023 | `audit/supply.md` F8, F9, F10 |

### Low and informational

| # | Finding | Evidence | Fix | OWASP | Source |
|---|---|---|---|---|---|
| S16 | No global request-body size cap when the Windows packaged API serves directly; only imports are capped (2M characters). | `nginx.conf:6`; `AdminCommands.java:25` | Tomcat/Spring max request size | A05 | `audit/platform.md` F14 |
| S17 | Assistant guards are thin: prompt-injection defence is one instruction with no adversarial test; one process-wide `Semaphore(3)`; live data to free third-party models needs a DPA even with `zdr`. | `OpenRouterAssistant.java:35-41,48,134-139` | Adversarial tests; per-user and per-tenant limits; legal review | A04 | `audit/platform.md` F16 |
| S18 | The committed demo MFA key could be used in production; nothing refuses to start with it outside the demo profile. | `application-demo.yml:5` | Refuse to start with the demo key outside the demo profile | A02, A05 | `audit/platform.md` F17 |
| S19 | The OpenAPI spec is hand-written and missing endpoints (`/api/assistant/*`); the API is unversioned. | `.openapi/openapi.json`; `AssistantController.java:21` | Contract test; `/api/v1` | A05 | `audit/platform.md` F15 |
| S20 | Demo seeds are beans in every profile, gated by a flag; the base seed approves BOMs with a raw UPDATE. Harmless while the flag is false. | `demo/DemoSeed.java:96-97,209` | `@Profile("demo")` on all seeds | A05 | `audit/foundation.md` F18 |
| S21 | MFA is enforced for ADMIN and operators only; FINANCE is not forced. No MFA key rotation. | `MfaSecrets.java:14-41` | Policy per role or permission; key rotation | A07 | SEC-009, SEC-020 |
| S22 | Password policy has no breached-password check; sessions have no absolute lifetime; no device list or revoke; no SSO. | `Passwords.java:10-30`; `application.yml:4-10` | Breached-list check; absolute timeout; device management; OIDC | A07 | SEC-010 to SEC-013 |
| S23 | Tenant isolation is sound but convention-based: no RLS and no lint, so the next unscoped query would go unnoticed. | `Store.java:58` | RLS as defence in depth; SQL lint test | A01 | `audit/platform.md` F18 |
| S24 | No file uploads exist yet. When the DMS arrives it needs type allow-listing, size limits, malware scanning and per-download permission checks. | absence of `MultipartFile` | Design in EP-11 | A04 | `audit/commercial.md` 12; SEC-053 |

### Integrity findings with a security dimension

These are business-control defects rather than classic vulnerabilities. They are covered in detail in
`08-business-workflows.md`.

| Finding | Effect | Source |
|---|---|---|
| GL reversal of document-owned entries (Lead) | One FINANCE user can desync AR/AP/stock from the GL, or reverse the same effect twice | `audit/finance.md` F1 |
| Admin period close bypasses the checklist (Lead) | A period can be closed with failing reconciliations | `audit/finance.md` F2 |
| Credit limit warning only (Lead) | Orders over the limit confirm and dispatch | `audit/commercial.md` 1 |
| BOM approval without maker-checker | One PLANNER changes material cost and every new MO | `audit/manufacturing.md` F2 |
| Operator-typed conversion cost | Arbitrary amounts reach FG value and COGS | `audit/manufacturing.md` F3 |
| Operators can mark shortages as planned stops | Inflated OEE | `audit/manufacturing.md` F4 |
| Recall containment leak (Lead) | Recalled lots can be released and shipped | `audit/manufacturing.md` F1 |

## OWASP Top 10 (2021) mapping

| Category | Status | Findings | Requirement rows |
|---|---|---|---|
| A01 Broken access control | **Weak** inside a tenant; strong across tenants | S1, S2, S3, S7, S12, S23 | SEC-017, SEC-047 (P0), SEC-004, SEC-005, SEC-048 |
| A02 Cryptographic failures | Good: bcrypt 12, AES-256-GCM for MFA secrets, encrypted backups, TLS via Caddy or a customer certificate; disk encryption delegated to the platform | S18 | SEC-015, SEC-016 |
| A03 Injection | Good by reading: JdbcTemplate placeholders; dynamic fragments are class constants; React escaping; no `dangerouslySetInnerHTML`; CSV formula neutralization. No automated SQLi or XSS test. | — | SEC-044, SEC-045 (IMPLEMENTED UNVERIFIED) |
| A04 Insecure design | **Weak** for financial and commercial controls | S11, S13, S15, S17, S24 and the integrity table | SEC-008, FIN-006, FIN-030, CRM-022, QMS-015 |
| A05 Security misconfiguration | Mostly good: CSP `script-src 'self'`, loopback default binding, hardened PostgreSQL on Windows; gaps listed | S16, S18, S19, S20 | SEC-020 |
| A06 Vulnerable and outdated components | **Not assessed**: no scanning exists and none was run in this audit | S10 | SEC-021 |
| A07 Identification and authentication failures | Good core; rate limiting and lockout weak | S4, S14, S21, S22 | SEC-009 to SEC-013, SEC-018, SEC-051 |
| A08 Software and data integrity failures | Good for ledger data (immutable triggers, idempotency, signed licences with Ed25519); audit log not tamper-evident; no signed release builds yet | S9 | SEC-014 |
| A09 Security logging and monitoring failures | **Weak** | S5, S6, S8, S9 | ARC-022, SEC-057, SEC-023, SEC-064, SEC-066 |
| A10 Server-side request forgery | Good by reading: two outbound clients, URLs from configuration or a signed licence, redirects not followed; no user-supplied URL is fetched | — | SEC-052 (IMPLEMENTED UNVERIFIED) |

## Positive findings worth keeping

- **Tenant isolation.** Tenant comes from the session principal, never from JSON. Every lookup is by
  `(tenant_id, id)`, so foreign ids answer 404. 278 composite FKs. A scan of all SQL literals found no unscoped
  business query, and more than 38 test classes probe another tenant (`audit/platform.md` F18; SEC-006, SEC-055).
- **Sessions.** HttpOnly, Secure, SameSite=Strict, fixation protection, a 30-minute idle timeout, and revocation
  through `users.session_version` checked on every request, which holds across restarts (SEC-011; ADR-003).
- **CSRF.** A session token on every unsafe method (SEC-046).
- **Passwords.** 16–128 characters, not the email, bcrypt cost 12, forced change of temporary passwords, the last
  active ADMIN protected (SEC-013).
- **MFA.** TOTP with single-use time steps, AES-256-GCM secrets bound to the user id, SHA-256 recovery codes,
  required for administrators (ADR-008; SEC-009).
- **Operator separation.** Platform operators have their own account store and MFA; controller boundaries keep them
  out of tenant data (ADR-010).
- **Mass assignment.** Commands are explicit records; tenant and actor never come from the body (SEC-049).
- **Error hygiene.** SQL details are hidden from clients (SEC-050).
- **Assistant.** Evidence chosen by rules under the caller's permissions; the model gets no tools; live data only for
  allowlisted tenants with `data_collection=deny` and `zdr` (AI-010, AI-011).
- **Backups.** Encrypted, verified, with key custody documented and a separate least-privilege runtime role on
  Windows (`audit/foundation.md` positives).

## What needs independent penetration testing

A code audit cannot prove the following. They need an external tester on a deployed instance, after EP-1. A pen test
is an open, unclaimed item in `AGENTS.md`.

1. **Authorization matrix.** Every endpoint against every role, including IDOR between records of the same tenant and
   between warehouse-scoped accounts.
2. **Tenant and operator boundaries** on a multi-tenant installation, including suspended tenants and the operator
   console.
3. **Session and CSRF handling** through the real proxy (Caddy and nginx) and on the Windows packaged deployment.
4. **Brute force and lockout** behind the proxy, after the S4 fix.
5. **XSS** in printed documents (they allow inline styles) and in every free-text field rendered back.
6. **CSV import** (injection, size, encoding) and, once it exists, the file upload pipeline.
7. **Assistant prompt injection** through item names, notes and other stored text.
8. **Licence file tampering** and the online licence check.
9. **Host hardening.** Windows service accounts, firewall rules, PostgreSQL configuration, backup key storage, TLS
   configuration; the Docker deployment once it has been executed.
10. **Dependencies.** A full CVE review of Maven and npm dependencies (S10).

Also needed from outside the team: a DPA or legal review for OpenRouter data flows; an accessibility auditor (WCAG
2.2 AA); a Sri Lanka tax specialist for invoice numbering and tax-invoice fields (`audit/platform.md` and
`audit/foundation.md` "External blockers").

## Order of work

| Step | Findings | EP |
|---|---|---|
| 1 | S1, S2 (with current roles), S4, S5, S6, S7, S8 | EP-1 |
| 2 | S3, S12, S13, S21 | EP-3 |
| 3 | S11, S15 | EP-1 (credit, returns policy) and EP-4 (approval types) |
| 4 | S9, S10, S16, S18, S19, S20, S22, S23 | EP-13 (S18 and S20 are small and can ride with EP-1) |
| 5 | S17 | after EP-1 (AI hardening, platform subphase PL-12) |
| 6 | S24 | EP-11 |
| 7 | External pen test | after EP-1, repeated after EP-3 |
