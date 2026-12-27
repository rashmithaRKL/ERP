# Table classification register (MB-1a)

Every table and view the Flyway migrations create is listed here exactly once, with the facts MB-1c (row-level
security), MB-1e (async paths), MB-12c/MB-30 (privacy) and MB-31 (backup) build on. Plan section 5 defines the three
classes; this register is the "committed register" it requires.

**Checked automatically.** Two checks fail the build when this file and the schema disagree:

- `scripts/table-classes.mjs` (CI step *Check table classification*, `npm run check:tables`, seconds, no database)
  parses every `CREATE TABLE`/`CREATE VIEW`/`DROP TABLE`/`ALTER TABLE … RENAME TO` in
  `services/erp-api/src/main/resources/db/migration` (including the bodies of `DO` blocks, not function bodies or
  `EXECUTE` strings) and fails when a created table or view is missing here, when a
  row names a table no migration creates (or one a later migration dropped), or when **From** is not the migration
  that creates it.
- `TableClassificationTest` (part of `npm run test:api`) reads the migrated embedded PostgreSQL catalogue and fails
  when a table or view is unlisted or no longer exists, a row is listed twice, a value is outside the vocabulary
  below, or **Class**, **Tenant column**, **RLS** or **Guards** contradict the catalogue (columns, foreign keys,
  `relrowsecurity`/`relforcerowsecurity`, `pg_policy` and triggers). In particular it fails when a tenant-owned table
  has neither `tenant_id` nor a foreign key to a tenant-owned parent; when a table with `tenant_id`, a foreign key to
  a tenant-owned table, or a view over one is not tenant-owned (one reviewed exception: `tenants.first_admin_id`);
  when a tenant-owned relation is a materialized view (RLS cannot apply); when row-level security is half on (enabled
  without forced, or without the `tenant_isolation` policy); and when an `enforced` table has any other permissive
  policy or a policy expression other than section 5's (`(tenant_id = app_current_tenant())`, or an `EXISTS` through
  the parent without `OR` for a `via` table). Its second test proves each of these on probe tables created in a
  rolled-back transaction. **The plan's full rule is on since V120 (MB-1c):** `app_current_tenant()` exists, so every
  tenant-owned table that is not `enforced` fails (a view needs `security_invoker` on PostgreSQL 15+; on 14 its owner
  must not bypass RLS and no table it reads may have an unlisted `platform_access` policy), and so does a
  `platform_access` policy outside the reviewed list. `npm run check:tables` also fails when a tenant-owned table
  created after V120 lacks its own `ENABLE`, `FORCE` and `CREATE POLICY tenant_isolation` statements.

How to add a table: see "Database table classification" in `services/erp-api/README.md`.

## Vocabulary

**Class** (plan section 5)

| Class | Meaning | Rule the test enforces |
|---|---|---|
| `tenant-owned` | Workspace data: everything with `tenant_id`, and child rows that reach a workspace only through their parent. | Has a `tenant_id` column, or **Tenant column** is `via <parent>` and the table has a foreign key to that tenant-owned parent. **RLS** is `enforced` (since V120). |
| `platform-owned` | Operators, plans, workspaces, installation and pre-sign-in security state; spans or precedes workspaces. | No `tenant_id` column; **RLS** `no`. |
| `global` | Reference data shared by every workspace and written by code, not by a workspace. | No `tenant_id` column; **RLS** `no`. |

**Kind** — what the rows are: `business` (documents and workflow that change while open), `history` (ledgers, posted
documents and append-only logs: never deleted, posted content frozen — see **Guards**), `reference` (master data and
settings of a workspace, many seeded per workspace by `AFTER INSERT ON tenants` triggers), `security` (identities,
credentials, grants, sign-in state), `operational` (jobs, outbox, idempotency, licence state), `platform`
(installation and operator registry), `view`.

**Tenant column** — `` `tenant_id` `` (NOT NULL), `` `tenant_id` (nullable) ``, `` via `<parent>` `` (no own column; the
workspace is the parent row's), or `—`.

**RLS** — `required`: MB-1c must `ENABLE` and `FORCE` row-level security with the section 5 `tenant_isolation`
policy (permissive, `FOR ALL`, `USING`/`WITH CHECK` on `app_current_tenant()`); `invoker`: a view MB-1c must
re-create `WITH (security_invoker = true)`; `enforced`: done, and the catalogue must show it (table: enabled, forced
and the policy; view: `security_invoker` on PostgreSQL 15+); `no`: not workspace data, and row-level security must
stay off. Since V120 every tenant-owned row is `enforced`; `required` and `invoker` only described the state before
MB-1c. A new table must not be half done: enabling RLS in one migration and forcing it or adding the policy in a later
one fails in between.

**Guards** — database protection against rewriting history, read from `pg_trigger`: `truncate` (V85/V98/V100
`BEFORE TRUNCATE … FOR EACH STATEMENT` → `reject_history_mutation()`), `immutable` (row trigger
`reject_history_mutation()` on UPDATE, usually with DELETE: append-only), `undeletable` (row trigger
`reject_history_mutation()` on DELETE only: rows change but never disappear), `guarded` (a `protect_*`/`guard_*` row trigger that
allows only defined lifecycle changes, see the trigger table in `services/erp-api/README.md`), `—` none.

**Personal data** — `yes` when the table stores direct identifiers or personal attributes (names, e-mail, phone,
address, IP address, user agent, credentials, employee time/pay/leave, card digits); the **Notes** say which.
`no` tables can still hold pseudonymous user ids in actor columns (`created_by`, `approved_by` …) and free-text notes
a user typed; erasure and subject-access export (MB-12c, MB-30 PDPA) work from `users`, `employees` and `partners`
outwards.

**Retention** — `financial` (accounting, tax, stock, POS and order records: statutory minimum, D16 open; workspace
deletion never removes them before it expires, MB-12c/MB-30), `audit` (audit, sign-in, licence and import history:
kept at least as long as `financial`), `hr` (employee records: employment-law period, D16 open), `workspace` (lives
with the workspace; exported and deleted with it, MB-12c), `secret` (credential hashes and tokens: never exported;
unusable once used, expired or revoked, and removed then unless a guard keeps them as history, as the activation
tokens), `transient` (operational state, safe to purge after its window), `platform`
(installation and operator records). A row that a longer-lived row references through a foreign key is kept as long
as that row.

**Backup** — both backup paths dump the whole database (`scripts/backup.sh`: `pg_dump --format=custom`;
`deploy/windows/Backup-ErpDatabase.ps1`: snapshot `pg_dump` plus per-table row counts), so every table below is in
every backup, `secret` hashes included (backups are encrypted on Windows; MB-31 defines hosted encryption and the
30 daily / 12 monthly retention of D10). Restore is whole-database: there is no per-workspace restore yet (MB-31).

**From** — the migration that creates the table (`Flyway` for its own history table).

## Platform-owned (25)

| Table | Class | Kind | Tenant column | RLS | Guards | Personal data | Retention | From | Notes |
|---|---|---|---|---|---|---|---|---|---|
| `activation_attempts` | platform-owned | security | — | no | — | yes | transient | V97 | Personal: IP address. Pre-authentication rate limit; purged by code after the window. |
| `edge_device_blocks` | platform-owned | operational | — | no | — | no | transient | V126 | Shop-server mode only (empty in the cloud): parts of a register's cloud receipt block handed to one till device and user while the cloud is unreachable. |
| `edge_link` | platform-owned | platform | — | no | — | no | platform | V126 | Shop-server mode only: the one paired workspace, site and cloud URL and the link's state. The device credential is a file in the data folder, never a column. |
| `edge_registers` | platform-owned | operational | — | no | — | no | transient | V126 | Shop-server mode only: each register of the shop with its cached V123 offline pack and the shop server's receipt block. |
| `edge_sales` | platform-owned | operational | — | no | — | no | transient | V126 | Shop-server mode only: the queue of offline sales the shop's tills handed over, with the tills' idempotency keys; forwarded in order to the cloud, where `pos_offline_sales` keeps them. Walk-in sales only (no customer). |
| `edge_sessions` | platform-owned | security | — | no | — | yes | transient | V126 | Shop-server mode only. Personal: user id, name and role of a signed-in till user; SHA-256 of the session cookie and CSRF token, never the values. |
| `edge_sync_runs` | platform-owned | operational | — | no | — | no | transient | V126 | Shop-server mode only: each forwarding run, for the health page. |
| `edge_unit_claims` | platform-owned | operational | — | no | — | no | transient | V126 | Shop-server mode only: unit codes claimed by one till so no other till of the shop sells them; unbound claims lapse. |
| `flyway_schema_history` | platform-owned | platform | — | no | — | no | platform | Flyway | Created by Flyway itself; owned by the migration role (MB-1b). |
| `http_sessions` | platform-owned | security | — | no | — | yes | transient | V129 | MB-2c shared HTTP session store (`app.security.sessions.store=database`): SHA-256 of the session id (never the id), the serialized session attributes (signed-in principal, CSRF token) and its expiry, so several API instances share sessions. Expired rows are deleted by the store. Personal: the principal's e-mail and name inside `data`. |
| `licence_installation` | platform-owned | platform | — | no | guarded | no | platform | V36 | One row per installation (singleton). |
| `person_recovery_codes` | platform-owned | security | — | no | — | yes | secret | V129 | MB-2a/2g. Personal: two-step recovery-code hashes of a person (SHA-256 only). Replaces the per-membership `mfa_recovery_codes` (copied by the V129 backfill). |
| `person_sessions` | platform-owned | security | — | no | — | yes | audit | V129 | MB-2c sign-in register and device list. Personal: person, membership user id (no foreign key: a platform row never references a tenant-owned one), IP address, user agent, browser time zone; SHA-256 of the session's register key. Kept as sign-in history; ended rows say why (`end_reason`). |
| `person_tokens` | platform-owned | security | — | no | guarded | yes | secret | V129 | MB-2b password reset and e-mail verification links. Personal: e-mail, requesting IP address; SHA-256 of the token only, single use, short-lived, never deleted; only `used_at` or `revoked_at` may be set, once (`guard_person_token()`). |
| `persons` | platform-owned | security | — | no | — | yes | platform | V129 | MB-2a: the human who signs in. Personal: e-mail (globally unique, case-insensitive), name, password hash, sealed MFA secret, e-mail verification and last sign-in time. A `users` row is the person's membership in one workspace (`users.person_id`); memberships are listed only through `person_memberships` (V129). |
| `platform_audit_events` | platform-owned | history | — | no | truncate, immutable | yes | audit | V42 | Personal: operator name and e-mail, workspace administrator e-mails in `reference`/`detail`, client IP address (V114). Hash-chained since V114 (`chain_platform_audit_event()`). `workspace_id` names a workspace but this is the operator log, never shown to workspaces. |
| `platform_idempotency_keys` | platform-owned | operational | — | no | — | yes | transient | V42 | Personal: cached operator responses (workspace administrator e-mail). No purge yet. |
| `platform_operator_activation_tokens` | platform-owned | security | — | no | guarded | yes | secret | V114 | Personal: activation-token hash of the operator. Break-glass links: SHA-256 only, single use, never deleted; only `used_at` or `revoked_at` may be set, once. |
| `platform_operator_recovery_codes` | platform-owned | security | — | no | — | yes | secret | V42 | Personal: recovery-code hashes of an operator. |
| `platform_operator_sign_in_failures` | platform-owned | security | — | no | — | yes | transient | V114 | Personal: client IP address. Pre-authentication operator throttle (like `sign_in_attempts`); the API deletes rows older than 24 hours. |
| `platform_operators` | platform-owned | security | — | no | truncate, guarded | yes | platform | V42 | Personal: e-mail, name, password hash, MFA secret, last and previous sign-in IP address (V114). Exactly one active operator (V114 `guard_platform_operator_identity()`). |
| `sign_in_attempts` | platform-owned | security | — | no | — | yes | transient | V68 | Personal: sign-in name, IP address. Pre-authentication rate limit, keyed by sign-in name; purged by code after the window. |
| `sign_in_lockouts` | platform-owned | security | — | no | — | yes | transient | V68 | Personal: sign-in name. Pre-authentication lockout; expired rows deleted by code. |
| `subscription_plans` | platform-owned | platform | — | no | guarded | no | platform | V42 | Plan catalogue shared by all workspaces, edited by operators. |
| `tenants` | platform-owned | platform | — | no | — | no | platform | V1 | Workspace registry. `first_admin_id` references the workspace's own `users` row (V42; the one reviewed platform-to-tenant foreign key, `REVIEWED_PLATFORM_REFERENCES` in the test). Workspace users read their own row: MB-1c decides an own-row policy (`id = app_current_tenant()`). |

## Global (1)

| Table | Class | Kind | Tenant column | RLS | Guards | Personal data | Retention | From | Notes |
|---|---|---|---|---|---|---|---|---|---|
| `outbox_consumers` | global | operational | — | no | — | no | platform | V87 | Consumer registry written by code; no workspace data. |

## Tenant-owned tables (296)

| Table | Class | Kind | Tenant column | RLS | Guards | Personal data | Retention | From | Notes |
|---|---|---|---|---|---|---|---|---|---|
| `account_activation_tokens` | tenant-owned | security | `tenant_id` | enforced | guarded | yes | secret | V97 | Personal: activation-token hash of a user. Looked up by token hash before sign-in: `workspace_of_activation_token` (V120), then read in that workspace. |
| `approval_policies` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V8 |  |
| `attendance_entries` | tenant-owned | business | `tenant_id` | enforced | guarded | yes | hr | V82 | Personal: clock-in/out of a named employee. |
| `audit_events` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | yes | audit | V1 | Personal: actor name and e-mail, IP address, user agent, before/after values. |
| `backdating_approvals` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V102 | Authorises journal entries dated before the window (`journal_entries_window_approval`): kept with the financial records; never deleted, final states frozen. |
| `backdating_settings` | tenant-owned | reference | `tenant_id` | enforced | truncate | no | workspace | V102 | One row per workspace (no row = off); a truncate would silently switch the window off. |
| `background_job_runs` | tenant-owned | operational | via `background_jobs` | enforced | — | no | transient | V86 | No own `tenant_id`: V120 policy through `background_jobs`; the worker runs each job in its workspace. |
| `background_jobs` | tenant-owned | operational | `tenant_id` | enforced | — | no | transient | V86 | The worker finds workspaces with due jobs through `platform_job_workspaces`, then claims and runs each in its workspace (V120). |
| `bake_calendar_days` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V125 | Poya days, holidays, closures and events the owner maintains; the multiplier scales the bake plan's forecast of that day. |
| `bake_category_thresholds` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V125 | Margin threshold per product category, overriding the workspace threshold in `bake_settings`. |
| `bake_ingredient_prices` | tenant-owned | history | `tenant_id` | enforced | — | no | financial | V125 | Supplier prices of ingredients recorded by the owner (shops without purchasing); the latest one drives the LATEST recipe cost. |
| `bake_plan_lines` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V125 | Company-owned (MB-28a, company of its plan). The suggestion's reasoning, the planned and baked quantity with its value and lot or manufacturing order, and after the day what was sold and left over. |
| `bake_plans` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V125 | Company-owned (MB-28a). One confirmed plan per company, warehouse and day; BAKED once the bake was recorded (stock posted) or its production orders created. |
| `bake_recipe_lines` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V125 | Ingredient quantities per batch of a recipe, in the ingredient's base unit. |
| `bake_recipes` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V125 | The bakery's own recipe per product (batch quantity, rounding, labour and overhead per batch, shelf life, baker's-sheet section); workspace-level master data like BOMs. |
| `bake_sales_history` | tenant-owned | history | `tenant_id` | enforced | — | no | financial | V125 | Daily sales per product imported from the till a shop used before, so the bake plan forecasts from the first day. |
| `bake_settings` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V125 | One row per workspace (absent = defaults): forecast weeks, buffer, trend cap, sold-out uplift, margin threshold, cost method, bake warehouse. |
| `bank_accounts` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | financial | V80 |  |
| `bank_match_ledger_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V80 |  |
| `bank_matches` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V80 |  |
| `bank_reconciliation_items` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | yes | financial | V80 | Personal: statement description copied into `description` (counterparty names). |
| `bank_reconciliations` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V80 |  |
| `bank_statement_imports` | tenant-owned | business | `tenant_id` | enforced | — | yes | financial | V80 | Personal: descriptions and references of skipped statement rows in `report` (counterparty names, as `bank_statement_lines`). |
| `bank_statement_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | yes | financial | V80 | Personal: counterparty names in bank descriptions. |
| `bom_lines` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V1 |  |
| `boms` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V1 |  |
| `branch_order_lines` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V132 | Company-owned (MB-28c, company of its order). |
| `branch_orders` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V132 | Company-owned (MB-28c). A shop's daily order to its central bakery for one delivery day (one open order per branch and day); submitted orders feed the central's bake plan. |
| `branch_transfer_lines` | tenant-owned | history | `tenant_id` | enforced | — | no | financial | V132 | Company-owned (MB-28c, company of its transfer). Sent, received, short and damaged quantities with the reason for a loss. |
| `branch_transfer_lots` | tenant-owned | history | `tenant_id` | enforced | — | no | financial | V132 | Company-owned (MB-28c, company of its line). The source, in-transit and received lot of each quantity sent (traceability across branches). |
| `branch_transfers` | tenant-owned | history | `tenant_id` | enforced | — | no | financial | V132 | Company-owned (MB-28c). Stock moved between branches at cost: dispatched into the receiver's in-transit warehouse, received with short and damaged quantities written off (Dr TRANSFER_LOSS). |
| `branches` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V132 | Company-owned (MB-28b). A shop or outlet of a company at one site (one branch per site; the site trigger adds it): address, opening hours, receipt prefix, stock and in-transit warehouses, the central bakery that supplies it; one default per workspace (simple mode while there is one). |
| `cake_portal_events` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V131 | The timeline of an online cake request (submitted, accepted, change proposed and answered, declined, pay link, transfer reported, confirmed), append-only; the customer's status page shows it. |
| `cake_portal_photos` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | workspace | V131 | Up to three reference photos per online cake request (JPEG, PNG or WebP, at most 300 KB each), in the database like the V119 product photos. A customer's photo can show people. |
| `cake_portal_products` | tenant-owned | reference | `tenant_id` | enforced | truncate, undeletable | no | workspace | V131 | The cakes orderable online and their price list (sizes with a base price; shapes, flavours, fillings and icings with extras); switched off, never deleted. |
| `cake_portal_requests` | tenant-owned | business | `tenant_id` | enforced | truncate, guarded | yes | financial | V131 | Online cake requests (C11): what the customer built, the server's price, the deposit, the owner's decision or proposed change, and the cake order (`pos_pickup_orders`) it became once the deposit was confirmed. Personal: the customer's name, mobile number and e-mail. The status link token is stored as its SHA-256 only; looked up before sign-in by that hash (`workspace_of_cake_request`, V131). |
| `cake_portal_settings` | tenant-owned | reference | `tenant_id` | enforced | truncate | no | workspace | V131 | One row per workspace: the public order page on or off, its slug (globally unique) and share-link version (token stored as its SHA-256 only), lead time, opening days and hours, daily cake limit, deposit rule and payment options. Looked up before sign-in by slug or share-token hash, only while on (`workspace_of_cake_portal`, V131). |
| `capa_actions` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V12 |  |
| `capa_ncrs` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V12 |  |
| `capas` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V12 |  |
| `companies` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V121 | MB-28a legal companies inside a workspace; the primary company (`id = tenant_id`) is created by the `a0_tenant_primary_company` trigger on `tenants` (which runs in the new workspace's context) and holds every row from before V121. Never deleted, deactivated instead. A permission scope, not an RLS boundary: the policy is the plain section 5 one on `tenant_id`. |
| `company_memberships` | tenant-owned | security | `tenant_id` | enforced | guarded | no | workspace | V121 | MB-28a user x company with the role held there; the home-company row mirrors `users.role` (triggers on `users`). Read by `SessionGuard` on every request inside the request's tenant context, like `users`. |
| `cost_centres` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V132 | Company-owned (MB-28b). Optional dimension that journal lines can carry, optionally of one branch and department. |
| `costing_work_center_rates` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V81 |  |
| `customer_credit_note_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V26 |  |
| `customer_credit_notes` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V26 |  |
| `customer_invoice_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V26 |  |
| `customer_invoices` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V26 |  |
| `customer_receipt_allocations` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V26 |  |
| `customer_receipts` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V26 |  |
| `customer_refunds` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V46 |  |
| `customer_returns` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V3 |  |
| `customer_write_offs` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V46 |  |
| `defect_codes` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V12 |  |
| `deliveries` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V1 |  |
| `departments` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V132 | Company-owned (MB-28b). Optional dimension that journal lines can carry, optionally of one branch. |
| `document_snapshot_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V100 |  |
| `document_snapshots` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | yes | financial | V100 | Personal: party name, e-mail, phone, billing address, tax id (posted, immutable). Legal copy of the posted document; kept with the financial records. |
| `downtime_events` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V11 |  |
| `dunning_blocks` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V47 |  |
| `dunning_disputes` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V47 |  |
| `dunning_holds` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V47 |  |
| `dunning_letter_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V47 |  |
| `dunning_letters` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | yes | financial | V47 | Personal: customer name, billing address, letter body. |
| `dunning_levels` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V47 |  |
| `dunning_runs` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V47 |  |
| `employee_skills` | tenant-owned | reference | `tenant_id` | enforced | — | yes | hr | V82 | Personal: skill levels of an employee. |
| `employees` | tenant-owned | reference | `tenant_id` | enforced | — | yes | hr | V82 | Personal: name, phone, position, grade, employment dates. |
| `factories` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V1 |  |
| `financial_periods` | tenant-owned | business | `tenant_id` | enforced | truncate | no | financial | V1 |  |
| `fiscal_year_closing_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V79 |  |
| `fiscal_year_closings` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V79 |  |
| `fiscal_year_settings` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V79 |  |
| `fiscal_years` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V79 |  |
| `gl_accounts` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | financial | V24 |  |
| `idempotency_keys` | tenant-owned | operational | `tenant_id` | enforced | — | yes | transient | V1 | Personal: cached command responses can echo names and e-mails. No purge yet. |
| `import_batches` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | audit | V8 |  |
| `import_job_rows` | tenant-owned | operational | `tenant_id` | enforced | — | no | audit | V105 | Every data row of an import file (product cells). IMPORTED rows cannot be changed or deleted (`import_job_rows_imported_guard()`, not a `protect_`/`guard_` name, so **Guards** shows —); only rows that never imported could be purged. |
| `import_jobs` | tenant-owned | operational | `tenant_id` | enforced | — | no | audit | V105 | Chunked product imports on the V86 job queue; the record of where opening stock and its journals came from. The worker runs each chunk in the job's workspace (V120). |
| `industry_package_applications` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | yes | audit | V83 | Personal: name of the applying user. |
| `industry_package_objects` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | audit | V83 |  |
| `inspection_characteristics` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V12 |  |
| `inspection_measurements` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | workspace | V12 |  |
| `inspection_plans` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V12 |  |
| `inspection_readings` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | workspace | V12 |  |
| `inspections` | tenant-owned | business | `tenant_id` | enforced | — | yes | workspace | V1 | Personal: inspector name in `inspected_by`. |
| `item_barcodes` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V4 |  |
| `item_categories` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V4 |  |
| `item_compatibility` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V111 |  |
| `item_images` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V119 | MB-6g interim: one product photo and its thumbnail per item, in the database until the MB-4a file store; a removed photo keeps its row (image cleared) so the version only grows |
| `item_kit_components` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V104 |  |
| `item_lifecycle_events` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | audit | V111 | Append-only history of `items.lifecycle_status`. |
| `item_sale_controls` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V133 | Per product: prescription required (shown to the cashier) and no cashier discount (the till treats its discount limit as 0 %, so any discount needs the manager override). Set by a shop start pack. |
| `item_scale_labels` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V88 |  |
| `item_stock_levels` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V111 |  |
| `item_substitutes` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V111 |  |
| `item_suppliers` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V111 |  |
| `item_templates` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V4 |  |
| `item_unit_conversions` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V4 | A conversion used as a supplier purchase unit cannot change or go (V111 `protect_purchase_unit_conversion()`). |
| `items` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V1 |  |
| `journal_entries` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | yes | financial | V1 | Personal: actor name (posted, immutable). Erasure conflicts with immutability: pseudonymisation is a privacy-tooling decision (MB-12c, MB-30). |
| `journal_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V1 |  |
| `labour_rates` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | yes | hr | V82 | Personal: individual hourly pay rate. |
| `leave_allowances` | tenant-owned | reference | `tenant_id` | enforced | — | yes | hr | V82 | Personal: leave entitlement of an employee. |
| `leave_requests` | tenant-owned | business | `tenant_id` | enforced | guarded | yes | hr | V82 | Personal: leave dates and reason (can reveal health). |
| `leave_types` | tenant-owned | reference | `tenant_id` | enforced | — | no | hr | V82 |  |
| `licence_revocations` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | audit | V36 |  |
| `licence_status` | tenant-owned | operational | `tenant_id` | enforced | guarded | no | audit | V36 | Scheduled `tickAll` runs each workspace in its own context; `platform_licensed_workspaces` lists those with a limit (V120). |
| `licences` | tenant-owned | reference | `tenant_id` | enforced | guarded | yes | audit | V36 | Personal: licensee and installing user name. |
| `lots` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V1 |  |
| `machine_meter_readings` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | workspace | V11 |  |
| `machine_status_changes` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | workspace | V11 |  |
| `machines` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V1 |  |
| `maintenance_labour` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | yes | workspace | V11 | Personal: technician hours. |
| `maintenance_part_movements` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V11 |  |
| `maintenance_plans` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V11 |  |
| `maintenance_settings` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V11 |  |
| `maintenance_work_orders` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V11 |  |
| `manual_journal_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V24 |  |
| `manual_journals` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V24 |  |
| `manufacturing_orders` | tenant-owned | business | `tenant_id` | enforced | guarded | no | financial | V1 |  |
| `margin_alerts` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V125 | A product whose recipe margin fell below its threshold: at most one open alert per product, resolved when the margin recovers. |
| `markdown_rules` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V128 | The owner's markdown rules per product or category: EVENING (a time window of the day) and DAY_OLD (leftovers carried over sell 1–3 more days at the percentage); workspace-level like the price book. One active rule of a kind per product or category. |
| `mfa_recovery_codes` | tenant-owned | security | `tenant_id` | enforced | — | yes | secret | V17 | Personal: recovery-code hashes of a user. Deprecated since V129 (copied to `person_recovery_codes`; no longer read); dropped by the MB-2 contract step. |
| `mo_operation_reports` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | workspace | V10 |  |
| `mo_operation_time_logs` | tenant-owned | business | `tenant_id` | enforced | guarded | yes | workspace | V10 | Personal: shop-floor working time of a user. |
| `mo_operations` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V10 |  |
| `ncr_dispositions` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V12 |  |
| `ncrs` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V12 |  |
| `notification_customer_prefs` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V124 | A customer's message language; no row = the workspace default. |
| `notification_dev_inbox` | tenant-owned | operational | `tenant_id` | enforced | — | yes | transient | V124 | Personal: phone number or e-mail and the full text of messages the development provider received. Only written where the development inbox is on (demo, development, tests); empty in production. |
| `notification_event_channels` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V124 | Which events send on which channel; no row = off. |
| `notification_messages` | tenant-owned | history | `tenant_id` | enforced | guarded | yes | audit | V124 | The delivery log. Personal: the address and text only while the message is open (cleared when sent, failed or skipped); afterwards a masked address and a per-workspace hash. No provider credentials. |
| `notification_opt_outs` | tenant-owned | reference | `tenant_id` | enforced | — | yes | workspace | V124 | Personal: masked phone number or e-mail (the address itself is only a per-workspace hash). |
| `notification_settings` | tenant-owned | reference | `tenant_id` | enforced | — | yes | workspace | V124 | Personal: the owner's phone and e-mail for the daily summary. Sender name, SMS sender ID, times, hourly limits; never a provider credential. |
| `notification_templates` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V124 | A workspace's own wording; no row = the built-in template. |
| `oee_day_snapshots` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V15 |  |
| `order_materials` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V1 |  |
| `outbox_deliveries` | tenant-owned | operational | via `outbox_events` | enforced | — | no | transient | V87 | No own `tenant_id`: V120 policy through `outbox_events`. |
| `outbox_events` | tenant-owned | operational | `tenant_id` | enforced | — | yes | transient | V1 | Personal: actor name and audit `detail` in the payload (can carry customer names, e.g. warranty links). The relay finds workspaces with pending events through `platform_outbox_workspaces`, then relays each in its workspace (V120). No purge yet. |
| `partner_withholding` | tenant-owned | reference | `tenant_id` | enforced | — | no | financial | V41 |  |
| `partners` | tenant-owned | reference | `tenant_id` | enforced | — | yes | workspace | V1 | Personal: contact e-mail, phone, addresses, tax id (sole traders and walk-in customers are people). |
| `payable_allocations` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V27 |  |
| `payment_intent_events` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V127 | Every state change and provider notification of a payment (MB-27d); a provider event key is recorded once. |
| `payment_intents` | tenant-owned | business | `tenant_id` | enforced | truncate, guarded | no | financial | V127 | Online (PayHere) and LankaQR payments (MB-27d); never card data; the link token is stored as its SHA-256 only. Looked up before sign-in by token hash or order id (`workspace_of_payment_link`, `workspace_of_payment_order`, V127), then read in that workspace. Company-owned. V131: the PORTAL_DEPOSIT purpose (`portal_request_id`, the deposit of an online cake request). |
| `payment_payouts` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V127 | Provider payouts received in a bank account. Company-owned. |
| `payment_runs` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V27 |  |
| `payment_settings` | tenant-owned | reference | `tenant_id` | enforced | truncate | no | workspace | V127 | One row per workspace: LankaQR merchant data, deposit percentage, link validity. No secrets (PayHere credentials are environment only). |
| `period_close_overrides` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V69 |  |
| `period_close_signoffs` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V28 |  |
| `period_close_tasks` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V28 |  |
| `period_closings` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V28 |  |
| `pos_bank_transfers` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V118 | Bank transfers taken at the till awaiting or after verification; decided rows are final. |
| `pos_cash_movements` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V84 |  |
| `pos_card_settlements` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V127 | Card terminal end-of-day batches per register and business date; a recount supersedes, never deletes. |
| `pos_cod_collection_reversals` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V116 | Cash on delivery: one reversal per unremitted collection. |
| `pos_cod_collections` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V116 | Cash on delivery: cash a courier collected (Dr courier custody / Cr COD receivable). |
| `pos_cod_couriers` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V116 | Delivery companies or riders by business name. |
| `pos_cod_custody` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V116 | Cash on delivery: the lots handed to the courier. |
| `pos_cod_deliveries` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | yes | financial | V116 | Personal: recipient name, phone and delivery address. |
| `pos_cod_events` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V116 | Cash on delivery status log (dispatch, outcomes, return); `proof` is a reference, not an image. |
| `pos_cod_handover_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V116 | |
| `pos_cod_quarantine` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V116 | Damaged returned goods moved into quarantine lots. |
| `pos_cod_remittance_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V116 | |
| `pos_cod_remittances` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V116 | Courier cash handed over at a till (fee, variance, approval). |
| `pos_cod_sales` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V116 | The POS sale of a delivered order and its COD amount. |
| `pos_manager_pins` | tenant-owned | security | `tenant_id` | enforced | — | yes | secret | V84 | Personal: PIN hash of a user. |
| `pos_markdown_lines` | tenant-owned | history | `tenant_id` | enforced | — | no | financial | V128 | One row per till sale line a markdown priced: the evening and day-old rules, the base units each marked down and the discount given (already inside the line discount); the waste report's markdown figures. |
| `pos_offline_blocks` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V123 | Offline receipt number ranges reserved per register, device and user; never overlap, never deleted. |
| `pos_offline_sales` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V123 | Offline sales received from tills, as rung up, with conflicts and the manager review; never deleted. |
| `pos_overrides` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V84 |  |
| `pos_parked_sales` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V84 |  |
| `pos_payment_methods` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V84 |  |
| `pos_pickup_collections` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V115 | One row per collection sale of a pickup booking (partial collection). |
| `pos_pickup_lines` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V115 | Booked, collected and released quantities per saved cart line of a pickup booking. |
| `pos_pickup_lots` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V89 |  |
| `pos_pickup_orders` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V89 |  |
| `pos_pin_attempts` | tenant-owned | security | `tenant_id` | enforced | — | no | transient | V99 | Purged by code after the lockout window. |
| `pos_price_entries` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V84 |  |
| `pos_quick_keys` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V84 |  |
| `pos_refunds` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V84 |  |
| `pos_register_methods` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V127 | The payment methods a register takes (none = all). |
| `pos_register_cashiers` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V84 |  |
| `pos_registers` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V84 |  |
| `pos_return_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V84 |  |
| `pos_return_lots` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V84 |  |
| `pos_returns` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V84 |  |
| `pos_sale_line_lots` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V84 |  |
| `pos_sale_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V84 |  |
| `pos_sale_tenders` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | yes | financial | V84 | Personal: card last four digits and approval code. |
| `pos_sales` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | yes | financial | V84 | Personal: customer name. |
| `pos_session_counts` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V84 |  |
| `pos_sessions` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V84 |  |
| `pos_transfer_settings` | tenant-owned | reference | `tenant_id` | enforced | truncate, guarded | no | workspace | V118 | Turned off, never deleted. |
| `pos_void_events` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V84 |  |
| `price_list_lines` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V132 | One unit price per product and quantity break (from `min_quantity` on). |
| `price_lists` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V132 | Workspace-level like the price book. A wholesale price list. |
| `production_actuals` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V1 |  |
| `purchase_order_lines` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V6 |  |
| `purchase_orders` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V1 |  |
| `recall_customers` | tenant-owned | business | `tenant_id` | enforced | guarded | yes | workspace | V14 | Personal: customer contact. |
| `recall_holds` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V70 |  |
| `recall_lots` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V14 |  |
| `recall_shipments` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V14 |  |
| `recall_suspects` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V14 |  |
| `recalls` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V14 |  |
| `receipts` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V1 |  |
| `recipe_cost_snapshots` | tenant-owned | history | `tenant_id` | enforced | — | no | workspace | V125 | A product's recipe cost, price and margin each time one of them changed (the Margins sparkline and alert evidence). |
| `reservations` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V1 |  |
| `rework_lot_links` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V12 |  |
| `rework_materials` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V12 |  |
| `rework_orders` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V12 |  |
| `roster_assignments` | tenant-owned | business | `tenant_id` | enforced | — | yes | hr | V82 | Personal: work schedule of an employee. |
| `roster_exceptions` | tenant-owned | business | `tenant_id` | enforced | — | yes | hr | V82 | Personal: absence/exception of an employee with reason. |
| `routing_defaults` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V10 |  |
| `routing_operation_alternates` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V10 |  |
| `routing_operations` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V10 |  |
| `routings` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | workspace | V10 |  |
| `sales_credit_overrides` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V69 |  |
| `sales_credit_settings` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V69 |  |
| `sales_order_lines` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V3 |  |
| `sales_orders` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V1 |  |
| `schedule_estimates` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V13 |  |
| `schedule_pins` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V13 |  |
| `schedule_run_blocks` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | workspace | V13 |  |
| `schedule_run_operations` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | workspace | V13 |  |
| `schedule_run_orders` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | workspace | V13 |  |
| `schedule_runs` | tenant-owned | business | `tenant_id` | enforced | guarded | no | workspace | V13 |  |
| `security_events` | tenant-owned | security | `tenant_id` (nullable) | enforced | truncate, immutable | yes | audit | V68 | Personal: sign-in name, IP address, user agent. Operator and unknown-name rows have no tenant: written through `record_platform_security_event` (V120), invisible to every workspace. |
| `serial_registrations` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V112 |  |
| `serial_sales` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V112 | `customer_id` only; the person is in `partners`. |
| `serial_transfer_units` | tenant-owned | business | `tenant_id` | enforced | truncate, guarded | no | financial | V112 | Serials on a stock transfer: deletable while the transfer is a draft, frozen once it moves. |
| `serial_unit_events` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | yes | financial | V112 | Personal: customer name in `note` of WARRANTY_CUSTOMER_LINKED events (immutable: erasure needs pseudonymisation, MB-12c). |
| `serial_unit_labels` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V122 | When each unit's own barcode label was first and last printed, how often and by whom (reprints update the row); no row = not yet printed. Not part of the unit's versioned history. |
| `serial_units` | tenant-owned | business | `tenant_id` | enforced | truncate, guarded | no | financial | V112 | Serial numbers and IMEIs identify devices, not people; a sold unit reaches its buyer only through `serial_sales` and `warranty_registrations`. |
| `shift_calendar_exceptions` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V10 |  |
| `shift_calendar_patterns` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V10 |  |
| `shift_calendars` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V10 |  |
| `shift_patterns` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V10 |  |
| `shop_profiles` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V133 | One row per workspace (absent = no shop type chosen): the shop start pack applied, the shop pages switched on (hidden pages leave the navigation only), the overview cards, receipt texts and suggested team roles. |
| `shop_server_blocks` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V126 | The V123 receipt blocks reserved for a shop server, per register. |
| `shop_server_forwards` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V126 | Which offline sales each forwarding run of a shop server brought (one row per sale). |
| `shop_server_syncs` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | audit | V126 | Forwarding runs of a shop server with their counts; frozen once finished. |
| `shop_servers` | tenant-owned | security | `tenant_id` | enforced | truncate, guarded | yes | workspace | V126 | Personal: IP address and host name of the shop PC. SHA-256 of the pairing code and device credential only; both cleared on revoke. Never deleted. |
| `skills` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V10 |  |
| `standard_cost_lines` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | financial | V81 |  |
| `standard_cost_versions` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | financial | V81 |  |
| `standing_order_lines` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V132 | Company-owned (company of its standing order). |
| `standing_orders` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V132 | Company-owned. A wholesale customer's repeating order on chosen weekdays; the 14:00 job makes tomorrow's orders. |
| `stock_adjustment_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V5 |  |
| `stock_adjustments` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V5 |  |
| `stock_balances` | tenant-owned | business | `tenant_id` | enforced | truncate | no | financial | V1 |  |
| `stock_count_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V5 |  |
| `stock_counts` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V5 |  |
| `stock_expiry_alerts` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V128 | Company-owned (MB-28a, company of its lot). One alert per lot and expiry date once the date is inside the lot's alert window (the owner's STOCK_EXPIRING message); cleared when the lot is empty, past its date or its date moved. |
| `stock_ledger` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | yes | financial | V1 | Personal: actor name (posted, immutable). Erasure conflicts with immutability: pseudonymisation is a privacy-tooling decision (MB-12c, MB-30). |
| `stock_transfer_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V5 |  |
| `stock_transfers` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V5 |  |
| `supplier_debit_notes` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V27 |  |
| `supplier_invoice_expense_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V27 |  |
| `supplier_invoice_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V6 |  |
| `supplier_invoices` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V6 |  |
| `supplier_payment_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V27 |  |
| `supplier_payments` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V27 |  |
| `supplier_refunds` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V48 |  |
| `supplier_returns` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V6 |  |
| `supplier_write_offs` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | no | financial | V48 |  |
| `tax_codes` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | financial | V25 |  |
| `tax_components` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | financial | V25 |  |
| `tax_lines` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V25 |  |
| `tax_rate_versions` | tenant-owned | reference | `tenant_id` | enforced | guarded | no | financial | V25 |  |
| `tax_regime_applications` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | audit | V41 |  |
| `tax_schedule_exports` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | financial | V41 |  |
| `tax_settings` | tenant-owned | reference | `tenant_id` | enforced | — | no | financial | V25 |  |
| `telemetry_observations` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | workspace | V33 |  |
| `timesheets` | tenant-owned | business | `tenant_id` | enforced | guarded | yes | hr | V82 | Personal: worked and overtime minutes of an employee. |
| `units` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V4 |  |
| `user_invitations` | tenant-owned | security | `tenant_id` | enforced | guarded | yes | secret | V129 | MB-2b. Personal: invited e-mail and name; SHA-256 of the link token only. Single use, expiring, never deleted; only acceptance or revocation may be recorded, once (`guard_user_invitation()`). Looked up by token hash before sign-in: `workspace_of_invitation_token` (V129), then read in that workspace. |
| `user_site_grants` | tenant-owned | security | `tenant_id` | enforced | — | no | audit | V37 |  |
| `user_skills` | tenant-owned | reference | `tenant_id` | enforced | — | yes | hr | V10 | Personal: skill levels and certification dates of a user. |
| `user_warehouse_grants` | tenant-owned | security | `tenant_id` | enforced | — | no | audit | V37 |  |
| `users` | tenant-owned | security | `tenant_id` | enforced | — | yes | audit | V1 | A person's membership in one workspace (V129 `person_id`, unique per workspace): name, role, home company, session version. Personal: e-mail and name; the credential columns (`password_hash`, `must_change_password`, `password_changed_at`, `mfa_*`) are deprecated copies of the person's since V129 (expand-and-contract, `docs/security/SIGN_IN.md`). E-mail unique per workspace since V129 (globally on `persons`). Sign-in finds the person, then reads each membership in its own workspace. Never deleted (213 FKs); deactivated instead. |
| `warehouses` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V1 |  |
| `warranty_registrations` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | yes | financial | V112 | Personal: customer name and phone (walk-in buyers without a `partners` row). |
| `waste_expiry_days` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V128 | The expiry alert window of a product category (its sub-categories inherit it unless they have their own). |
| `waste_record_lines` | tenant-owned | history | `tenant_id` | enforced | — | no | financial | V128 | Company-owned (MB-28a, company of its record). WASTE (stock out at lot cost, with a reason), MARKDOWN (carried over at a day-old rule's percentage) or KEEP (still good, one more day); a lot is carried over once. |
| `waste_records` | tenant-owned | history | `tenant_id` | enforced | — | no | financial | V128 | Company-owned (MB-28a). A day's leftovers at a shop (stock and journal posted: Dr WASTE_EXPENSE / Cr inventory) or an IMPORTED paper waste book (no postings), with its totals. |
| `waste_settings` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V128 | One row per workspace (absent = defaults): the shop warehouse, expiry alert days, heavy-waste share for the bake plan forecast, markdown hint time and margin. |
| `wholesale_customers` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V132 | Company-owned (MB-28b). A customer sold to wholesale: its price list and supplying branch (credit limit and terms stay on the partner). |
| `wholesale_orders` | tenant-owned | business | `tenant_id` | enforced | — | no | financial | V132 | Company-owned (company of its sales order). A wholesale sales order's delivery day, branch, credit hold and manager override, delivery note and invoice. |
| `wht_certificates` | tenant-owned | history | `tenant_id` | enforced | truncate, guarded | yes | financial | V41 | Personal: supplier name and tax id. |
| `work_center_calendars` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V10 |  |
| `workforce_settings` | tenant-owned | reference | `tenant_id` | enforced | — | no | hr | V82 |  |
| `workspace_modules` | tenant-owned | operational | `tenant_id` | enforced | truncate, undeletable | no | audit | V113 | Licence state: the modules the operator chose for the workspace, read through `workspace_plan()`. Written only by operator commands (platform role, context per write, as `workspace_subscriptions`); never deleted, because a lost row would widen the workspace back to its plan; kept like `workspace_subscriptions`. |
| `workspace_subscriptions` | tenant-owned | history | `tenant_id` | enforced | truncate, immutable | no | audit | V42 | Written by the operator console: the platform role sets the workspace context per write. |
| `workspace_themes` | tenant-owned | reference | `tenant_id` | enforced | — | no | workspace | V110 | Theme tokens. Read before sign-in once MB-2d brands the sign-in page: same pre-authentication question as `tenants` branding. |

## Views (3)

| Table | Class | Kind | Tenant column | RLS | Guards | Personal data | Retention | From | Notes |
|---|---|---|---|---|---|---|---|---|---|
| `lot_genealogy_links` | tenant-owned | view | `tenant_id` | enforced | — | no | workspace | V14 | Over `reservations`, `lots`, `stock_transfer_lines`, `rework_lot_links`, `customer_returns` and `deliveries`. |
| `machine_downtime` | tenant-owned | view | `tenant_id` | enforced | — | no | workspace | V11 | Over `downtime_events`. |
| `tax_rate_periods` | tenant-owned | view | `tenant_id` | enforced | — | no | financial | V25 | Over `tax_rate_versions`. |

## How MB-1c (V120) handled the special cases

Every tenant-owned row is `enforced`. Details in [docs/security/RLS.md](../security/RLS.md):

- **Pre-authentication reads** (`users`, `account_activation_tokens`): `workspace_of_account(email)` and
  `workspace_of_activation_token(hash)` return only the owning workspace; the request then runs in that workspace.
- **Read before sign-in once MB-2d brands the sign-in page** (`workspace_themes`, `tenants` branding columns): still
  open. MB-2d resolves the workspace from the host, then reads in that workspace's context.
- **Nullable tenant** (`security_events`): the `tenant_isolation` policy never matches a `NULL` workspace. Events for an
  unknown name or an operator go through `record_platform_security_event`; no workspace can read them.
- **No own `tenant_id`** (`background_job_runs`, `outbox_deliveries`): an `EXISTS` policy through the parent.
- **Cross-workspace workers** (jobs, outbox, POS pickup expiry, licensing): a definer function lists the workspaces
  with work, then one transaction per workspace in its context. No platform role.
- **Operator console writes into workspaces**: provisioning, modules, subscriptions, administrators, branding and theme
  run in the target workspace's context (`@WorkspaceId`); the `AFTER INSERT ON tenants` reference seeding runs inside
  `TenantSetup`'s scope. The operator list reads plan, seats and last activity through
  `platform_workspace_overview`.
- **Functions that read tenant tables** (`workspace_plan()`, `journal_entry_backdating_window()`): run as the caller,
  so they see the current workspace only, as intended.
- **`tenants`** stays platform-owned without RLS: the runtime role can read every workspace's row (name, currency,
  branding, status). Every query filters by the caller's id; an own-row policy is left to MB-1g/MB-2d, which must keep
  the operator list and the sign-in branding working.
