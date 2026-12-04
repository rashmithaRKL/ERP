# Architecture decisions — foundation release

## Scope and boundaries

One React workspace and one Java 21 / Spring Boot modular monolith own the commercial core. The shop-floor view deliberately uses the same typed API and domain services, with a larger control layout. Separate shop-floor and platform-admin applications are later deployment boundaries, not empty services in this repository.

The API is split into domain packages under `lk.dexlanka.erp`, each with its own controller, command records and transactional service (layout and conventions: [backend developer guide](../../services/erp-api/README.md)). `platform` owns identity (`SecurityConfig`, `ErpUser`, `AuthController`), action authorization (`Actor`), error mapping (`ApiErrors`) and the posting primitives (`Store`: tenant lock, idempotency, stock ledger, journals, audit/outbox); `catalog` owns organization, users and master data including BOMs; `procurement` owns purchasing, receipt and invoice matching; `quality` owns incoming/final inspection decisions; `sales` owns customer demand and dispatch; `manufacturing` owns order snapshots, reservations, material issue and output; `maintenance` (V11) owns machine downtime, maintenance work orders, preventive plans, spare-part issues and the machine transitions into and out of MAINTENANCE; `performance` (V15) owns the OEE and utilization read model and the closed-day snapshots; `tax` (V25) owns tax codes, rate versions, country templates, tax settings, partner/item tax defaults, the calculation service and the tax register; `reporting` supplies bounded read models — `StateQuery` composes the `/api/state` snapshot from the `StateContributor` sections that each domain registers, plus MO details and MRP; `demo` owns the embedded demonstration database and seed data. Cost posting is inside the business transaction. Spring transaction proxies surround each domain command; read models use repeatable-read snapshots.

## ADR-001: PostgreSQL owns business state

`NUMERIC(20,6)` and Java `BigDecimal` represent quantities and monetary values. A stock-ledger insert validates its item's unit/location and atomically changes a constrained quantity/value balance. No browser calculation can change authoritative stock. Approved BOMs and their component rows are immutable through database triggers. Order material snapshots remain stable across later revisions.

Every posted mutation records an audit entry and outbox event in the same transaction. A deferred database trigger enforces journal balance. Corrections use compensating ledger/journal transactions; update/delete triggers reject edits to posted stock, journals and audit history. Period-close checks prevent late posting. Since V24 every journal line names an active, postable account of the company's chart of accounts (database foreign key and trigger), entries carry a posting date checked against closed periods, and corrections of posted entries are reversals. This is a general ledger fed by the manufacturing subledgers, not yet a complete statutory accounting product.

## ADR-002: Serialized tenant commands for the first milestone

A tenant row is locked before every command. Quantity balance rows are locked during allocation/depletion. Concurrent commands within a company therefore serialize, including competing stock reservations and repeated completions. This simple, reviewed boundary prevents overselling and makes retry behavior deterministic. It is intentionally conservative: benchmark it before promising hundreds of simultaneous posting operators. A later migration can replace the broad lock with ordered item/warehouse partition locks without changing API semantics.

An `Idempotency-Key` (8–120 ASCII letters/digits/underscore/hyphen) is stored with the action, canonical command hash and result. Successful repeats return the prior result; reuse for a different action/payload conflicts. A failed command rolls back its key, stock, journals, audit and outbox together. Keys are retained for the life of the associated operational history until an archival policy is approved.

## ADR-003: Application isolation + relational constraints

Tenant ownership comes exclusively from the authenticated server principal, never from request JSON. Every operational lookup uses that owner; composite foreign keys prevent cross-tenant references. Sessions contain a user principal, are HTTP-only, expire after 30 minutes, and rotate on login. Unsafe HTTP methods require a CSRF token. Production secure cookies require HTTPS. Login attempts are limited per process/IP.

ADMIN, PLANNER, WAREHOUSE, OPERATOR, QUALITY, SALES and VIEWER roles control backend actions (V11 adds MAINTENANCE, V24 FINANCE, the accountant who keeps the general ledger and accounting periods). An order creator cannot approve their own manufacturing/purchase order, including an administrator. ADMIN can create another authorized account. The explicit demo profile offers fictional persona switching; the production endpoint returns 404.

This release supports **one operational plant per tenant** and two initially provisioned warehouses. Company-wide users have role-based access to the tenant operational read model; costs are not a confidential per-field security boundary, although financial report aggregates and the user directory have role restrictions. Since V8, administrators reset passwords by issuing a one-time temporary password, new and reset accounts must choose their own password before working (forced rotation), and deactivation, resets and password changes revoke existing sessions: every authenticated request compares the session's `session_version` with `users.session_version` (`platform.SessionGuard`, a database check rather than an in-memory session registry, so it holds across restarts and API processes). The last active ADMIN cannot be demoted or deactivated. Database row-level security, MFA, email-based self-service recovery, centralized rate limiting and a separate support/admin console remain release blockers for the full commercial specification. Never advertise them as implemented.

## ADR-004: Local writer, honest connectivity

The explicit demonstration profile uses file-backed embedded PostgreSQL, loopback binding and `.local/postgres`. Production uses an external PostgreSQL service. Browser requests go through a same-origin proxy. A working LAN server can operate without public internet; offline browser writes, distributed replication and licensing are not implemented.

Outbox rows are marked `LOCAL_ONLY`. The UI reports `NOT_CONFIGURED`, zero cloud acknowledgements and no successful synchronization timestamp. No worker changes these fields or simulates cloud acknowledgements. Future synchronization must assign one ledger writer per factory/warehouse partition, include event IDs/schema versions/checkpoints, use transactional inbox deduplication and reject competing cloud writes to an offline-owned partition. Transfers must explicitly use in-transit stock; conflicts require authorized review, never last-write-wins quantity replacement.

## ADR-005: Cost and quantity policy

- FIFO allocation within each item across quality-released lots. Quarantined/rejected lots cannot satisfy demand.
- Flat BOM: required = material quantity × order output / (base output × expected yield). Kilograms round **up** to six decimals; pieces round **up** to a whole piece. No implicit cross-unit conversion. Multi-level subassemblies are not supported, so circular manufacturing references cannot be authored.
- All planned materials are issued before this milestone's order release. Their actual FIFO value enters WIP; material consumption beyond the approved snapshot is blocked pending a controlled additional-issue workflow.
- Each output posting adds explicitly entered labour/machine costs to remaining WIP, allocates WIP proportionally to output quantity versus unfinished quantity, assigns good output to finished inventory and scrap to scrap expense. Remaining WIP stays in WIP.
- The final output absorbs allocation residuals. Stock movements retain six-decimal value deltas independently of display unit cost, so full lot depletion removes the remaining exact value rather than recalculating from a rounded unit price.
- A rejected final lot remains nondispatchable, with its full value retained in held finished inventory pending a future authorized disposition/rework process. An incoming rejected lot is returned through a reversing stock/journal movement and reopens the purchase remainder.
- Dispatch recognizes revenue/receivables and COGS. Tax is calculated and estimated since V25 (ADR-009) but not yet posted; currency conversion and statutory invoicing are not implemented. Tax rates are tenant data with effective dates, never hardcoded in calculations.

## ADR-006: Date and observation semantics

All posting/observation timestamps are PostgreSQL `timestamptz`; the business timezone is Asia/Colombo. Required-by dates are calendar dates. Dashboard output is selected from dated production observations, while revenue follows journal entry dates. Demonstration historical observations are backfilled, explicitly marked as demo, and posted on initialization day. Dashboard yield = good / (good + scrap); it is not OEE or machine efficiency. OEE is measured separately from execution records (ADR-007); its demonstration history is backfilled only by the demo seed, on dedicated orders marked as demo history.

## ADR-007: OEE method (V15)

OEE is measured per **work center and Asia/Colombo business day** (00:00–24:00; today is computed up to now), from records only — no telemetry, no estimates. Package `performance` (`OeeCalculator`, `OeeEngine`) reads `routing.CalendarService` (the only source of working time), the effective downtime view `machine_downtime`, operation time logs and reports, and production actuals; it never writes another domain's tables. Every instant of the day is classified once, in this order:

1. **Calendar time** = the day (1,440 minutes). **Shift time** = the calendar's merged working intervals clipped to the day (breaks excluded; an overnight shift contributes to both days; a work center without any calendar is available around the clock and flagged `NO_CALENDAR`).
2. **Planned stops** = effective downtime flagged *planned*, except CHANGEOVER (PLANNED_MAINTENANCE and any other planned reason). **Planned production time (PPT)** = shift time − planned stops.
3. Inside PPT: **breakdowns** (BREAKDOWN downtime) → **changeover** (CHANGEOVER downtime, planned or not: setup and changeover always count as an availability loss) → **other stops** (any other unplanned downtime) → **setup** (SETUP time logs) → **run** (RUN time logs) → **unrecorded idle** (nothing explains the time). Where a time log overlaps recorded downtime, the downtime wins and the overlap is flagged; run time outside PPT (outside shifts or during a planned stop) is not counted and is flagged.
4. **Availability** = run / PPT. The primary run time is the logged RUN time (ISO 22400 "actual production time"); the stops-based estimate (PPT − stops − setup) is reported next to it, and their difference is the unrecorded idle, flagged when it exceeds 20 % of PPT and 30 minutes.
5. **Performance** = Σ(ideal minutes per unit × (good + scrap)) / run time of operations that have an ideal cycle time (`mo_operations.run_minutes_per_unit` > 0); counts belong to the day they were reported. It is **capped at 100 %** in the OEE; the raw value is kept and flagged. Run time of operations without an ideal cycle time is assumed to perform like the rest and flagged.
6. **Quality** = good / (good + scrap) of the operation reports. Scrap dispositions and rework decided later on nonconformance reports (V12) are **post-production quality losses**, reported apart and never folded into the OEE.
7. **OEE** = A × P × Q (= fully productive time / PPT). Net run = run × P; fully productive = net run × Q.
8. **Utilization** = busy (setup + changeover + run, not overlapped by breakdowns or other stops) within shift time / shift time; **capacity utilization** = busy / calendar time.

**Not measurable is never 0 %.** A day is `NOT_SCHEDULED` without PPT (holiday, no shift, a planned stop all day), `NO_DATA` with PPT but no time log, report or downtime, and `UNTIMED` when its only output comes from orders without a routing (no time records, no ideal cycle time); these days have no OEE and are left out of roll-ups, whose **time coverage** (measured PPT / all PPT) and **output coverage** (output with an ideal cycle time / all output, including untimed) are always reported. A day with PPT and recorded downtime but no run is measured: OEE 0 %.

**Roll-ups are time-weighted**, never averages of percentages: A = Σrun / ΣPPT, P = Σnet run / Σrun, Q = Σfully productive / Σnet run, OEE = Σfully productive / ΣPPT over the measured days, so A × P × Q = OEE for a plant, a week or a range. The six big losses map to the records: breakdowns, setup and adjustments, small stops and reduced speed (run − net run; small stops inside a running log cannot be separated from slow cycles), production rejects (net run − fully productive) are measured; start-up rejects are **not measured** (reports do not separate them); other recorded stops and unrecorded idle are listed as additional availability losses.

**Snapshots.** Calendars keep no history and downtime can be reported or corrected after the fact, so a planner **closes** completed days (`oee_day_snapshots`): the figures and the working intervals used are frozen, closing is idempotent per work center and day, and a recalculation needs a reason and records a new version while the earlier one stays (database guard `oee_snapshot_guard`). Closed days are read from the snapshot; the day view shows when the live calculation (for example after a calendar change) differs.

## ADR-008: Two-step sign-in (V17)

**TOTP, not SMS or email.** The second factor is a time-based one-time password from an authenticator app (RFC 6238 with the apps' defaults: HMAC-SHA1, 6 digits, 30-second steps, one step of drift either way), implemented in `platform.Totp` without a third-party library. It works on a LAN server without internet access or a paid gateway, which suits the planned local deployments, and it avoids SIM-swap and mailbox takeover. Each time step is accepted once per account (`users.mfa_last_step`). Ten one-time recovery codes, stored as SHA-256 digests and shown once, cover a lost phone; after that an administrator resets the user's two-step sign-in (audited). Passkeys/WebAuthn and email recovery are later work.

**Secrets encrypted with an application key.** The authenticator secret must be readable by the server to check codes, so it cannot be hashed. `platform.MfaSecrets` encrypts it with AES-256-GCM under `MFA_ENCRYPTION_KEY` (`app.mfa.encryption-key`, the base64 of 32 bytes), with the user id as associated data so a value copied to another row does not decrypt, stored as `v1:` + base64(IV ‖ ciphertext). A database dump or backup alone therefore does not reveal the secrets. The API refuses to start without a valid key; the demo and test profiles ship fixed, published keys. The `v1:` prefix leaves room for rotation, which is not implemented: losing or changing the key makes every stored secret unreadable, and those users can only sign in again after an administrator resets their two-step sign-in (or, if no administrator can sign in, after the columns are cleared in the database). The key's custody belongs with the backup keys.

**Session-attribute gating in `SessionGuard`.** The password step stays Spring Security's form login; its success handler marks the HTTP session instead of introducing a second authentication type. `dex.mfa.pending` (the time the password was accepted) means the code is still due: `SessionGuard` serves only identity, CSRF, config, sign-out and `/auth/mfa/verify` (403 `MFA_REQUIRED`) and ends the session after 5 minutes. A correct code removes the mark, records the sign-in and changes the session id. `dex.mfa.password-session` marks a session that began with a password; while such a session belongs to a user whom `MfaPolicy` requires to use two-step sign-in and who has not set it up, only identity, password change and the set-up routes are served (403 `MFA_SETUP_REQUIRED`). Because `SessionGuard` already re-reads the user row on every request, the rule follows role changes (a planner promoted to administrator is held on the next request) and the existing `session_version` revocation signs out other sessions when two-step sign-in is turned on or off or reset. Wrong codes are limited per account in memory per process (5 per 15 minutes), like the existing password-change limit; a multi-instance deployment needs a shared limiter.

**Demo exemption.** `MfaPolicy` requires two-step sign-in for `ADMIN` users of a tenant that is not flagged `demo` (`MFA_REQUIRED_FOR_ADMINS`, default `true`); other roles opt in. The demo workspace is exempt, and the demo persona switch (`POST /auth/demo`) is not a password sign-in, so it never asks for a code: the sample workspace stays explorable, while anyone may still try the set-up from the profile menu.

## ADR-009: Tax calculation, rounding and effective-dated rates (V25)

**Rates are data with effective dates, templates are code.** A tax code (package `tax`) stacks up to nine components, calculated in order; each component keeps its own rate versions (`effective_from`, a percentage with four decimals), and a version applies until the day before the next one starts (`effective_to` is derived, never stored, so versions cannot overlap or leave gaps). A document's rates are chosen by its **document date**. Country templates (`tax.TaxRegime`, Sri Lanka first) are Java classes listing default codes, rate history and the default rounding and price convention; applying one writes ordinary rows, is idempotent and never touches a code the tenant created or edited (`edited_at`). Templates are a starting point to be verified by a qualified accountant; no certification is claimed, and the UI and docs say so wherever a template is offered.

**Recorded tax freezes its inputs.** `tax_lines` is posted history (immutable trigger). The database rejects any change to a rate version a tax line used, and any new or moved version starting on or before the latest document date already taxed on that component — otherwise a back-dated rate would silently change which rate applied to recorded tax. Components with recorded tax keep their order and compound flag; codes keep their code and kind and are deactivated, never deleted. Corrections are new documents (credit notes record negative amounts).

**Exact decimals, one division.** `TaxCalculator` uses `BigDecimal` only. Line amount = quantity × unit price × (100 − discount %) / 100, rounded to the currency's decimals (`java.util.Currency`; LKR 2). Component factor c_k = rate_k / 100, multiplied by (1 + Σ earlier factors) when the component is **compound** (charged on base + earlier tax). With **tax-exclusive** prices the base is the line amount; with **tax-inclusive** prices the base is gross / (1 + Σ c_k) — the only division, carried at 34 significant digits before rounding — and the base absorbs the rounding so base + tax = gross exactly. Every rounding is **half-up** to the currency's decimals (negative amounts mirror positive ones).

**Rounding per line or per document** (tenant setting; the template proposes one — Sri Lanka: per document). *Per line*: each component's tax is rounded on each line (a compound component builds on the line's rounded earlier taxes) and document totals are sums of the rounded lines. *Per document*: the exact taxes of each code component are summed over the document and rounded once; each line's share is allocated cumulatively (round(running exact total) − previous rounded running total), so line amounts add up to the document total exactly and can be recorded per line. The two differ by at most a few cents per code: three 0.10 lines at 18 % are 0.06 per line and 0.05 per document.

**Resolution and scope.** A line's code is the explicit one, else the partner's exemption valid on the document date (→ the exemption code), else the item's default, else the partner's default, else the workspace default; inactive and other-direction defaults are skipped. Zero-rated codes are taxable at 0 % (the base is reported as zero-rated supplies); exempt codes are outside the tax (the base is reported separately). V25 calculates and shows estimates only: `TaxService.record` writes `tax_lines` inside the posting transaction of the receivables and payables features (V26/V27), whose general-ledger postings use the code's account (`OUTPUT_TAX` / `INPUT_TAX`, linked to the V24 chart by the finance integration). Withholding taxes, other levies (for example SSCL), reverse charge, multi-currency tax and official return formats are not implemented.

## ADR-010: Platform identity and subscription enforcement (V42)

Platform operators have a separate account store and principal. They share the session and CSRF
infrastructure and complete two-step sign-in before accessing the operator console. Controller
boundaries prevent operators from loading tenant data. Operator commands run under the platform
transaction lock and record an audit event with the change. Suspension increments tenant user
session versions so reactivation requires a new sign-in.

The API and web app read the same module catalogue. Plan state filters mixed state payloads and
the API checks entitlement on direct requests. Existing role checks and signed licences continue
to enforce their own policies. Provisioning uses the existing tenant creation primitives and
records the selected tax regime for later review in the workspace.

## ADR-011: Company, site and warehouse access (V37)

A tenant remains the company and transaction boundary. The existing factory identity is the
operational site and the ID used by signed licences. Assigning warehouse scope limits a tenant
user's existing role to the union of assigned sites and warehouses. A restricted request must
match a scope-aware handler. Company-wide state and reports stay behind company-wide access.

Inventory reads apply the warehouse access set in SQL, including cursor and record lookups.
Count writes check the current scope inside the same transaction that locks the tenant and
reads or writes the idempotency result. The browser uses a dedicated scoped inventory session
view and continues to honor two-step sign-in, password changes and signed-licence read-only mode.

With ADR-010 the checks run in this order: the session guard revalidates the principal (deactivation,
session version, a suspended workspace), keeps operators and workspace users on their own routes, then
applies the two-step code, forced password change and two-step set-up gates. The warehouse-scope
interceptor runs next, then the entitlement interceptor (principal boundary by controller package,
plan modules, an ended trial) and last the signed-licence read-only interceptor. Each refuses on its
own, so a scoped user in a read-only workspace is still limited to assigned warehouses and cannot write.

## ADR-012: Durable browser writes during brief LAN outages (V43)

The local API remains the sole writer. The open browser workspace persists eligible commands
before transmission and reuses the same body and idempotency key every time. IndexedDB grants
one tab an expiring lease on the user's oldest entry. A lease expiry or a lost response can
cause retransmission. The API's idempotency record prevents a second posting.

Replay checks the active account and obtains CSRF protection before sending. The server verifies
the expected owner on the same request as the write. Existing role, warehouse and licence
controls still apply. A conflict stops later writes for that owner until review. Production
state stays on the API. A fresh app load requires the local server and an authenticated account.

## Future integration contracts

Adapters must own external transport and retries and call validated commands; they may never replace ledger quantities. Suitable boundaries include accounting export, barcode input, email delivery, approved business messaging and machine observations. No external vendor or government API is fabricated. No AI service receives customer data in this release.

V33 adds an administrator-reviewed local JSON adapter for work-center observations. The adapter validates
a batch, commits it through the tenant lock and idempotency rules, and records source and ingestion
provenance. The separate observation history can be reviewed in Administration. Existing commands
remain authoritative for operational status and measurements.

## References

- [Spring Security CSRF](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html)
- [PostgreSQL explicit locking](https://www.postgresql.org/docs/current/explicit-locking.html)
