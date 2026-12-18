# Table classification register (MB-1a)

Every table and view that the Flyway migrations create is classified here, so that MB-1c can put row-level security
(RLS, plan section 5) on every workspace table and on nothing else. Built 18 December 2026 on `main` at `feb6348`
(migrations V1–V97), plus the tables of V98, V99 and V100, which are on branches not yet merged.

- **Source of truth (machine-readable):** [`table-classes.json`](table-classes.json) — one entry per table and view.
- **CI check:** `services/erp-api/src/test/java/lk/dexlanka/erp/TableClassificationTest.java`, part of the normal API
  suite (`npm run test:api`, so `verify.yml` gates it). It migrates an empty private schema with every migration and
  compares the result with the register.
- This file is the human summary. When the JSON changes, update the counts and the risk list here.

## Categories

| Category | Meaning | MB-1c treatment |
|---|---|---|
| tenant-owned | Has `tenant_id`; every row belongs to exactly one workspace | `ENABLE` + `FORCE ROW LEVEL SECURITY`, policy `tenant_id = app_current_tenant()` |
| tenant-child | No `tenant_id`; owned by a workspace only through a parent foreign key | Risk: needs a `tenant_id` column (recommended) or a parent-joined policy |
| platform-owned | Operators, plans and the workspaces themselves (section 5) | Not workspace data; operator console through the platform role |
| global | Reference data shared by every workspace | None today |
| system | Migration history and infrastructure | Each entry names the roles that may read it |

## Counts

| Category | On `main` (V1–V97) | Pending merge (V98–V100) | Total |
|---|---|---|---|
| tenant-owned | 195 | 4 | 199 |
| tenant-child | 2 | 0 | 2 |
| platform-owned | 6 | 0 | 6 |
| global | 0 | 0 | 0 |
| system | 6 (includes `flyway_schema_history`) | 0 | 6 |
| **Tables** | **209** | **4** | **213** |
| Views | 3 | 0 | 3 |

Pending merge: `reference_index_exceptions` (V98, `phase27-v98`), `pos_pin_attempts` (V99, `phase10-v99`),
`document_snapshots` and `document_line_snapshots` (V100, `phase27-v100`). Their entries carry `"pendingMerge"`, so the
check accepts that they do not exist yet; once merged they are checked like every other table. Remove `pendingMerge`
from an entry when its migration reaches `main`.

## Tenant-owned tables: `tenant_id` facts

Recorded per table in the JSON (`tenantIdNotNull`, `tenantIdIndexed`, `tenantCompositeFk`) and verified by the check.

- **NOT NULL:** 198 of 199. Exception: `security_events` (V68) keeps `tenant_id` NULL for events about unknown or
  mistyped accounts (recorded in `tenantIdNullableReason`; see risk 3).
- **Indexed** (an index or primary key whose first column is `tenant_id`): 199 of 199.
- **Part of a composite foreign key** (`(tenant_id, x) → parent(tenant_id, id)`): 163 of 199. The 36 without one are
  roots or settings tables whose only foreign keys are `tenant_id → tenants(id)` and single-column `→ users(id)`:
  `approval_policies`, `audit_events`, `background_jobs`, `capas`, `defect_codes`, `dunning_levels`, `dunning_runs`,
  `factories`, `financial_periods`, `fiscal_year_settings`, `fiscal_years`, `idempotency_keys`, `import_batches`,
  `industry_package_applications`, `leave_types`, `licence_revocations`, `licence_status`, `maintenance_settings`,
  `mfa_recovery_codes`, `outbox_events`, `period_close_overrides`, `period_close_tasks`, `pos_manager_pins`,
  `reference_index_exceptions`, `sales_credit_settings`, `security_events`, `shift_calendars`, `shift_patterns`,
  `skills`, `stock_adjustments`, `tax_regime_applications`, `tax_schedule_exports`, `units`, `users`,
  `workforce_settings`, `workspace_subscriptions`.
- **Single-column foreign keys that skip the tenant** (V97 schema): 212 to `users(id)` (MB-1d), 2 to
  `platform_operators(id)` (`account_activation_tokens.created_by_operator`, `workspace_subscriptions.created_by`) and
  1 to `subscription_plans(id)` (`workspace_subscriptions.plan_id`); the last three point at platform tables and are
  correct as they are.

| Created in | Tables | Tenant-owned tables |
|---|---|---|
| V1 | 26 | `audit_events`, `bom_lines`, `boms`, `deliveries`, `factories`, `financial_periods`, `idempotency_keys`, `inspections`, `items`, `journal_entries`, `journal_lines`, `lots`, `machines`, `manufacturing_orders`, `order_materials`, `outbox_events`, `partners`, `production_actuals`, `purchase_orders`, `receipts`, `reservations`, `sales_orders`, `stock_balances`, `stock_ledger`, `users`, `warehouses` |
| V3 | 2 | `customer_returns`, `sales_order_lines` |
| V4 | 5 | `item_barcodes`, `item_categories`, `item_templates`, `item_unit_conversions`, `units` |
| V5 | 6 | `stock_adjustment_lines`, `stock_adjustments`, `stock_count_lines`, `stock_counts`, `stock_transfer_lines`, `stock_transfers` |
| V6 | 4 | `purchase_order_lines`, `supplier_invoice_lines`, `supplier_invoices`, `supplier_returns` |
| V8 | 2 | `approval_policies`, `import_batches` |
| V10 | 14 | `mo_operation_reports`, `mo_operation_time_logs`, `mo_operations`, `routing_defaults`, `routing_operation_alternates`, `routing_operations`, `routings`, `shift_calendar_exceptions`, `shift_calendar_patterns`, `shift_calendars`, `shift_patterns`, `skills`, `user_skills`, `work_center_calendars` |
| V11 | 8 | `downtime_events`, `machine_meter_readings`, `machine_status_changes`, `maintenance_labour`, `maintenance_part_movements`, `maintenance_plans`, `maintenance_settings`, `maintenance_work_orders` |
| V12 | 13 | `capa_actions`, `capa_ncrs`, `capas`, `defect_codes`, `inspection_characteristics`, `inspection_measurements`, `inspection_plans`, `inspection_readings`, `ncr_dispositions`, `ncrs`, `rework_lot_links`, `rework_materials`, `rework_orders` |
| V13 | 6 | `schedule_estimates`, `schedule_pins`, `schedule_run_blocks`, `schedule_run_operations`, `schedule_run_orders`, `schedule_runs` |
| V14 | 5 | `recall_customers`, `recall_lots`, `recall_shipments`, `recall_suspects`, `recalls` |
| V15 | 1 | `oee_day_snapshots` |
| V17 | 1 | `mfa_recovery_codes` |
| V24 | 3 | `gl_accounts`, `manual_journal_lines`, `manual_journals` |
| V25 | 5 | `tax_codes`, `tax_components`, `tax_lines`, `tax_rate_versions`, `tax_settings` |
| V26 | 6 | `customer_credit_note_lines`, `customer_credit_notes`, `customer_invoice_lines`, `customer_invoices`, `customer_receipt_allocations`, `customer_receipts` |
| V27 | 6 | `payable_allocations`, `payment_runs`, `supplier_debit_notes`, `supplier_invoice_expense_lines`, `supplier_payment_lines`, `supplier_payments` |
| V28 | 3 | `period_close_signoffs`, `period_close_tasks`, `period_closings` |
| V33 | 1 | `telemetry_observations` |
| V36 | 3 | `licence_revocations`, `licence_status`, `licences` |
| V37 | 2 | `user_site_grants`, `user_warehouse_grants` |
| V41 | 4 | `partner_withholding`, `tax_regime_applications`, `tax_schedule_exports`, `wht_certificates` |
| V42 | 1 | `workspace_subscriptions` |
| V46 | 2 | `customer_refunds`, `customer_write_offs` |
| V47 | 7 | `dunning_blocks`, `dunning_disputes`, `dunning_holds`, `dunning_letter_lines`, `dunning_letters`, `dunning_levels`, `dunning_runs` |
| V48 | 2 | `supplier_refunds`, `supplier_write_offs` |
| V68 | 1 | `security_events` |
| V69 | 3 | `period_close_overrides`, `sales_credit_overrides`, `sales_credit_settings` |
| V70 | 1 | `recall_holds` |
| V79 | 4 | `fiscal_year_closing_lines`, `fiscal_year_closings`, `fiscal_year_settings`, `fiscal_years` |
| V80 | 7 | `bank_accounts`, `bank_match_ledger_lines`, `bank_matches`, `bank_reconciliation_items`, `bank_reconciliations`, `bank_statement_imports`, `bank_statement_lines` |
| V81 | 3 | `costing_work_center_rates`, `standard_cost_lines`, `standard_cost_versions` |
| V82 | 11 | `attendance_entries`, `employee_skills`, `employees`, `labour_rates`, `leave_allowances`, `leave_requests`, `leave_types`, `roster_assignments`, `roster_exceptions`, `timesheets`, `workforce_settings` |
| V83 | 2 | `industry_package_applications`, `industry_package_objects` |
| V84 | 20 | `pos_cash_movements`, `pos_manager_pins`, `pos_overrides`, `pos_parked_sales`, `pos_payment_methods`, `pos_price_entries`, `pos_quick_keys`, `pos_refunds`, `pos_register_cashiers`, `pos_registers`, `pos_return_lines`, `pos_return_lots`, `pos_returns`, `pos_sale_line_lots`, `pos_sale_lines`, `pos_sale_tenders`, `pos_sales`, `pos_session_counts`, `pos_sessions`, `pos_void_events` |
| V86 | 1 | `background_jobs` |
| V88 | 1 | `item_scale_labels` |
| V89 | 2 | `pos_pickup_lots`, `pos_pickup_orders` |
| V97 | 1 | `account_activation_tokens` |
| V98 (pending merge) | 1 | `reference_index_exceptions` |
| V99 (pending merge) | 1 | `pos_pin_attempts` |
| V100 (pending merge) | 2 | `document_line_snapshots`, `document_snapshots` |

## Tables without `tenant_id`

| Table | Category | Created in | Why / who reads it |
|---|---|---|---|
| `tenants` | platform-owned | V1 | One row per workspace: the isolation boundary itself (`tenants.id` is the `tenant_id` of every other table). A workspace reads only its own row; the operator console reads all. MB-1c: policy on `id = app_current_tenant()`, operator through the platform role. |
| `platform_operators` | platform-owned | V42 | DexLanka operator accounts (password hash, MFA secret). Never readable by workspace code paths. |
| `platform_operator_recovery_codes` | platform-owned | V42 | Operator MFA recovery codes. |
| `platform_idempotency_keys` | platform-owned | V42 | Idempotency records of operator console commands. |
| `platform_audit_events` | platform-owned | V42 | Operator audit trail. Its `workspace_id` references `tenants(id)`, but the trail belongs to the platform and holds other operators' activity, so workspaces must not read it. The column is not named `tenant_id`, so the `tenant_id` check cannot see it (risk 7). |
| `subscription_plans` | platform-owned | V42 | Plan catalogue shared by all workspaces; no workspace data. A workspace reaches its own plan through `workspace_subscriptions`. |
| `flyway_schema_history` | system | Flyway | Migration owner writes; runtime role reads only if Flyway validates at start-up (MB-1b); backup role; restore smoke check. |
| `licence_installation` | system | V36 | Singleton installation id for on-premises licensing; runtime role reads and inserts once. |
| `outbox_consumers` | system | V87 | Registry of outbox consumers and their event types; runtime role and outbox relay read it. |
| `sign_in_attempts` | system | V68 | Pre-authentication rate limit by account e-mail and IP; runtime sign-in code only, never exposed through a workspace API (holds e-mail addresses of every workspace). |
| `sign_in_lockouts` | system | V68 | Lockout state by account e-mail; runtime sign-in code only. |
| `activation_attempts` | system | V97 | Activation-link rate limit by IP; runtime activation code only. |
| `background_job_runs` | **tenant-child** | V86 | Parent `job_id → background_jobs(id)`. Written by the job worker (`jobs/BackgroundJobQueue.java:123`). |
| `outbox_deliveries` | **tenant-child** | V87 | Parents `event_id → outbox_events(id)`, `job_id → background_jobs(id)`; rows are inserted by the V87 trigger `capture_outbox_deliveries` inside the writer's transaction. |

**Tenant-child recommendation (MB-1c risk).** Add `tenant_id text NOT NULL` to both tables, backfilled from the parent,
with composite foreign keys `(tenant_id, job_id) → background_jobs(tenant_id, id)` and
`(tenant_id, event_id) → outbox_events(tenant_id, id)`. That needs `UNIQUE (tenant_id, id)` on `background_jobs` and
`outbox_events` first (neither has one today). Then both tables get the standard policy. Until then they must be
readable only by the job worker and outbox relay running as the platform role (MB-1e), and the outbox capture trigger
must still be able to insert into `outbox_deliveries` under the writer's tenant context.

## Views

| View | Created in | Reads | `security_invoker` |
|---|---|---|---|
| `machine_downtime` | V11 | `downtime_events` | no |
| `lot_genealogy_links` | V14 | `customer_returns`, `deliveries`, `lots`, `reservations`, `rework_lot_links`, `stock_transfer_lines` | no |
| `tax_rate_periods` | V25 | `tax_rate_versions` | no |

All three read only tenant-owned tables and pass `tenant_id` through. Section 5 requires `security_invoker = true`; the
check records the flag so that MB-1c's change shows up as a register update.

## What the check catches

`TableClassificationTest` fails, with a message that names the table and the exact entry to add or change, when:

1. a table or view exists that the register does not list (the message prints a ready-to-paste entry with the facts
   read from the schema);
2. the register lists a table or view that no migration creates, unless the entry has `pendingMerge`;
3. a tenant-owned table has no `tenant_id`, or a nullable one without `tenantIdNullableReason` (or keeps a reason after
   the column became NOT NULL);
4. a platform-owned, global, system or tenant-child table gains a `tenant_id` column (reclassify it as tenant-owned, or
   record `tenantColumnReason`);
5. a recorded fact drifts: `tenantIdNotNull`, `tenantIdIndexed`, `tenantCompositeFk`, a tenant-child `parent` foreign
   key, a view's `baseTables` or `securityInvoker`;
6. an entry has an unknown category or lacks its justification, `readers` (system) or `recommendation` (tenant-child).

A second test method feeds a synthetic register and schema through the same checks and proves that each failure mode
fires.

**Adding a table:** give it `tenant_id text NOT NULL REFERENCES tenants(id)`, a `(tenant_id, …)` index and composite
foreign keys, then add a tenant-owned entry to `table-classes.json` (the failure message prints it) and update the
counts above. Anything else needs a category and a written justification, and a reviewer's agreement.

## MB-1c / MB-1d / MB-1e / MB-1g inputs (risk list)

The static scan behind this list looked at every SQL string in `services/erp-api/src/main/java` that touches a
tenant-owned table without a `tenant_id` condition. It found **no query that lets a workspace user read another
workspace's rows**: every workspace query filters on the actor's tenant. The scan cannot follow every dynamically
built query, so MB-1g's cross-tenant tests remain the real proof. File references are relative to
`services/erp-api/src/main/java/lk/dexlanka/erp/`.

1. **Cross-workspace e-mail disclosure (real, low severity).** `users.email` is globally unique (`users_email_key`),
   and creating a workspace user checks every workspace (`catalog/CatalogService.java:53`): a workspace administrator
   learns that an address exists in some other workspace. Fixed by MB-2a (`persons`, `UNIQUE (tenant_id, person_id)`).
   The operator-side check (`operator/ProvisioningService.java:96`) is legitimate.
2. **Pre-authentication reads of tenant tables (break under RLS).** Sign-in by e-mail (`platform/SecurityConfig.java:46`),
   failed-sign-in attribution (`platform/SecurityEvents.java:61`) and activation links by token hash
   (`platform/AccountActivation.java:75`, `:261`) run before any workspace is known. With RLS and no context they see
   nothing. MB-1c needs a reviewed, allow-listed `SECURITY DEFINER` lookup (or the platform role) for exactly these
   reads, until MB-2a moves login identity to `persons`.
3. **`security_events.tenant_id` is nullable.** Rows for unknown accounts have no workspace and are inserted before any
   context exists (`platform/SecurityEvents.java:116`). The standard `WITH CHECK (tenant_id = app_current_tenant())`
   rejects those inserts; MB-1c must write them through the platform role or a definer function, and NULL rows stay
   platform-only.
4. **Cross-workspace system paths (MB-1e).** The job worker (`jobs/BackgroundJobQueue.java:91`, `:119`, `:134`, `:154`,
   `:173`), the outbox relay (`outbox/OutboxDeliveryService.java:51`), the licensing scheduler
   (`licensing/LicenceService.java:330-331`, `tickAll`), the operator console (`operator/OperatorQuery.java:22`, `:65`;
   `operator/WorkspaceSubscriptions.java`) and the restore smoke check (`backup/DatabaseTools.java:87`, `:90`, `:92`,
   `:96`) read or update rows of every workspace. They must run as the platform/maintenance role, or iterate workspaces
   and set the context per workspace.
5. **Tenant-child tables** `background_job_runs` and `outbox_deliveries` (see above).
6. **Views without `security_invoker`** (all three). If the view owner bypasses RLS, a view would return every
   workspace's rows; MB-1c sets `security_invoker = true`.
7. **`platform_audit_events.workspace_id`** is a tenant reference under another name; keep the table platform-only and
   never expose it through a workspace API.
8. **Single-column foreign keys to `users(id)`** (212) allow a row to name a user of another workspace at the database
   level (for example `mfa_recovery_codes.user_id`, `licences.installed_by`). Known and scheduled as MB-1d after MB-2a.
9. **Id-only statements** on tenant-owned tables where the id comes from the signed-in actor or from a row already
   read in the same workspace (`platform/SecurityConfig.java:153`, `platform/AuthController.java:268`,
   `platform/MfaController.java:130`, `:133`, `platform/MfaService.java:93`, `accounting/PeriodCloseOverrides.java:231`,
   demo seeds). Not a leak today; RLS adds the missing tenant condition.
10. **Trigger functions** run with the caller's RLS context. Any trigger whose correctness needs rows of every
    workspace would change behaviour under RLS; MB-1c's full suite under the runtime role (plan MB-1 acceptance) is
    the check.
