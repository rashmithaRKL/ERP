# Implemented data model

Migrations: `V1__manufacturing_core.sql`, `V2__approved_bom_integrity.sql`, `V3__sales_documents_partners_returns.sql`, `V4__item_master.sql` (item master; see below), `V5__inventory_operations.sql` (inventory operations, below), `V6__procurement_documents.sql` (procurement documents, below), `V7__multi_level_bom_planning.sql` (multi-level BOMs and parent/child orders, below), `V8__administration.sql` (administration, below), `V9__integration.sql` (integration, below), `V10__routings_shifts_skills_operations.sql` (routings, shift calendars, skills and operations, below), `V11__maintenance_downtime.sql` (maintenance and downtime, below), `V12__quality_management.sql` (quality management, below), `V13__finite_capacity_scheduling.sql` (finite-capacity scheduling, below), `V14__genealogy_recalls.sql` (genealogy and recalls, below), `V15__oee_utilization.sql` (OEE and utilization snapshots, below), `V16__phase2_integration.sql` (Phase 2 integration, below), `V17__mfa_credentials.sql` (two-step sign-in, below), `V24__general_ledger.sql` (general ledger, below), `V25__taxes.sql` (taxes, below), `V26__receivables.sql` (receivables, below), `V27__payables.sql` (payables, below), `V28__financial_statements_period_close.sql` (financial statements and period close, below), `V29__finance_integration.sql` (finance integration, below), `V30__operations_analytics.sql` (operations indexes, below), `V33__telemetry_observations.sql` (local telemetry, below), `V34__telemetry_work_center_history.sql` (work-center telemetry index, below), `V36__licensing.sql` (licensing, below), `V37__site_warehouse_access.sql` (sites and warehouse access, below), `V41__statutory_tax.sql` (statutory tax and withholding, below), `V42__provisioning_subscriptions.sql` (provisioning and subscriptions, below), `V46__receivables_refunds_write_offs.sql` (customer settlements, below), `V47__dunning.sql` (dunning, below), `V48__payables_settlement.sql` (supplier settlements, below), `V68__enterprise_audit_signin.sql` (audit trail attribution and sign-in protection, EP-1b, below), `V69__ledger_close_credit_controls.sql` (ledger, close and credit controls, below; EP-1c, built on branch), `V70__recall_holds_bom_maker_checker.sql` (EP-1d recall holds and BOM maker-checker, below), `V79__year_end_close.sql` (year-end close, below), `V80__bank_reconciliation.sql` (bank reconciliation, below), `V81__costing_variances.sql` (standard costs and variances, below), `V82__workforce_hr.sql` (workforce and HR basics, below), `V83__industry_starter_packages.sql` (industry starter packages, below), `V84__point_of_sale.sql` (point of sale, below), `V88__retail_scale_labels.sql` (store scale labels, below), `V89__pos_pickup_orders.sql` (cashier pickup orders, below), `V91__pos_history_approvals.sql` (cashier history approvals, below), `V98__truncate_guards_unique_references.sql` (TRUNCATE guards and unique external references, below), `V104__retail_item_types_and_kits.sql` (retail item types, retail fields and kits, below), `V110__theme_tokens.sql` (workspace theme tokens, MB-3a, below), `V121__company_layer.sql` (companies, memberships and company-owned tables, MB-28a, below), `V125__bake_plan_recipe_margins.sql` (bake plan and recipe margins, below), `V127__payments.sql` (payment intents, PayHere links, LankaQR and card settlements, Phase B4, below). Primary IDs are UUID strings except readable demonstration master IDs. Every tenant-owned table carries `tenant_id`; references use owner/id composites where operational records cross domains. Tenant-scoped document/SKU/lot/BOM revision uniqueness prevents duplicates.
Migrations: `V1__manufacturing_core.sql`, `V2__approved_bom_integrity.sql`, `V3__sales_documents_partners_returns.sql`, `V4__item_master.sql` (item master; see below), `V5__inventory_operations.sql` (inventory operations, below), `V6__procurement_documents.sql` (procurement documents, below), `V7__multi_level_bom_planning.sql` (multi-level BOMs and parent/child orders, below), `V8__administration.sql` (administration, below), `V9__integration.sql` (integration, below), `V10__routings_shifts_skills_operations.sql` (routings, shift calendars, skills and operations, below), `V11__maintenance_downtime.sql` (maintenance and downtime, below), `V12__quality_management.sql` (quality management, below), `V13__finite_capacity_scheduling.sql` (finite-capacity scheduling, below), `V14__genealogy_recalls.sql` (genealogy and recalls, below), `V15__oee_utilization.sql` (OEE and utilization snapshots, below), `V16__phase2_integration.sql` (Phase 2 integration, below), `V17__mfa_credentials.sql` (two-step sign-in, below), `V24__general_ledger.sql` (general ledger, below), `V25__taxes.sql` (taxes, below), `V26__receivables.sql` (receivables, below), `V27__payables.sql` (payables, below), `V28__financial_statements_period_close.sql` (financial statements and period close, below), `V29__finance_integration.sql` (finance integration, below), `V30__operations_analytics.sql` (operations indexes, below), `V33__telemetry_observations.sql` (local telemetry, below), `V34__telemetry_work_center_history.sql` (work-center telemetry index, below), `V36__licensing.sql` (licensing, below), `V37__site_warehouse_access.sql` (sites and warehouse access, below), `V41__statutory_tax.sql` (statutory tax and withholding, below), `V42__provisioning_subscriptions.sql` (provisioning and subscriptions, below), `V46__receivables_refunds_write_offs.sql` (customer settlements, below), `V47__dunning.sql` (dunning, below), `V48__payables_settlement.sql` (supplier settlements, below), `V68__enterprise_audit_signin.sql` (audit trail attribution and sign-in protection, EP-1b, below), `V69__ledger_close_credit_controls.sql` (ledger, close and credit controls, below; EP-1c, built on branch), `V70__recall_holds_bom_maker_checker.sql` (EP-1d recall holds and BOM maker-checker, below), `V79__year_end_close.sql` (year-end close, below), `V80__bank_reconciliation.sql` (bank reconciliation, below), `V81__costing_variances.sql` (standard costs and variances, below), `V82__workforce_hr.sql` (workforce and HR basics, below), `V83__industry_starter_packages.sql` (industry starter packages, below), `V84__point_of_sale.sql` (point of sale, below), `V88__retail_scale_labels.sql` (store scale labels, below), `V89__pos_pickup_orders.sql` (cashier pickup orders, below), `V91__pos_history_approvals.sql` (cashier history approvals, below), `V98__truncate_guards_unique_references.sql` (TRUNCATE guards and unique external references, below), `V104__retail_item_types_and_kits.sql` (retail item types, retail fields and kits, below), `V111__item_suppliers_reorder.sql` (item suppliers, stock levels, substitutes, compatibility and lifecycle, below). Primary IDs are UUID strings except readable demonstration master IDs. Every tenant-owned table carries `tenant_id`; references use owner/id composites where operational records cross domains. Tenant-scoped document/SKU/lot/BOM revision uniqueness prevents duplicates.
Migrations: `V1__manufacturing_core.sql`, `V2__approved_bom_integrity.sql`, `V3__sales_documents_partners_returns.sql`, `V4__item_master.sql` (item master; see below), `V5__inventory_operations.sql` (inventory operations, below), `V6__procurement_documents.sql` (procurement documents, below), `V7__multi_level_bom_planning.sql` (multi-level BOMs and parent/child orders, below), `V8__administration.sql` (administration, below), `V9__integration.sql` (integration, below), `V10__routings_shifts_skills_operations.sql` (routings, shift calendars, skills and operations, below), `V11__maintenance_downtime.sql` (maintenance and downtime, below), `V12__quality_management.sql` (quality management, below), `V13__finite_capacity_scheduling.sql` (finite-capacity scheduling, below), `V14__genealogy_recalls.sql` (genealogy and recalls, below), `V15__oee_utilization.sql` (OEE and utilization snapshots, below), `V16__phase2_integration.sql` (Phase 2 integration, below), `V17__mfa_credentials.sql` (two-step sign-in, below), `V24__general_ledger.sql` (general ledger, below), `V25__taxes.sql` (taxes, below), `V26__receivables.sql` (receivables, below), `V27__payables.sql` (payables, below), `V28__financial_statements_period_close.sql` (financial statements and period close, below), `V29__finance_integration.sql` (finance integration, below), `V30__operations_analytics.sql` (operations indexes, below), `V33__telemetry_observations.sql` (local telemetry, below), `V34__telemetry_work_center_history.sql` (work-center telemetry index, below), `V36__licensing.sql` (licensing, below), `V37__site_warehouse_access.sql` (sites and warehouse access, below), `V41__statutory_tax.sql` (statutory tax and withholding, below), `V42__provisioning_subscriptions.sql` (provisioning and subscriptions, below), `V46__receivables_refunds_write_offs.sql` (customer settlements, below), `V47__dunning.sql` (dunning, below), `V48__payables_settlement.sql` (supplier settlements, below), `V68__enterprise_audit_signin.sql` (audit trail attribution and sign-in protection, EP-1b, below), `V69__ledger_close_credit_controls.sql` (ledger, close and credit controls, below; EP-1c, built on branch), `V70__recall_holds_bom_maker_checker.sql` (EP-1d recall holds and BOM maker-checker, below), `V79__year_end_close.sql` (year-end close, below), `V80__bank_reconciliation.sql` (bank reconciliation, below), `V81__costing_variances.sql` (standard costs and variances, below), `V82__workforce_hr.sql` (workforce and HR basics, below), `V83__industry_starter_packages.sql` (industry starter packages, below), `V84__point_of_sale.sql` (point of sale, below), `V88__retail_scale_labels.sql` (store scale labels, below), `V89__pos_pickup_orders.sql` (cashier pickup orders, below), `V91__pos_history_approvals.sql` (cashier history approvals, below), `V98__truncate_guards_unique_references.sql` (TRUNCATE guards and unique external references, below), `V104__retail_item_types_and_kits.sql` (retail item types, retail fields and kits, below), `V112__serial_numbers_warranty.sql` (serial/IMEI tracking and warranty, below), `V115__pos_cake_production.sql` (cake orders, reservation expiry and partial collection, below), `V116__pos_cod_deliveries.sql` (cash on delivery, below), `V117__restore_transferred_lot_expiry.sql` (expiry of transferred lots restored, below), `V124__notifications_centre.sql` (notifications centre, below). Primary IDs are UUID strings except readable demonstration master IDs. Every tenant-owned table carries `tenant_id`; references use owner/id composites where operational records cross domains. Tenant-scoped document/SKU/lot/BOM revision uniqueness prevents duplicates.

```mermaid
erDiagram
    TENANTS ||--o{ USERS : authenticates
    TENANTS ||--o{ FACTORIES : owns
    FACTORIES ||--o{ WAREHOUSES : contains
    FACTORIES ||--o{ MACHINES : operates
    ITEMS ||--o{ BOMS : defines
    BOMS ||--|{ BOM_LINES : contains
    ITEMS ||--o{ BOM_LINES : component
    BOMS ||--o{ MANUFACTURING_ORDERS : snapshots
    MACHINES ||--o{ MANUFACTURING_ORDERS : executes
    SALES_ORDERS ||--o{ MANUFACTURING_ORDERS : demands
    SALES_ORDERS ||--|{ SALES_ORDER_LINES : contains
    ITEMS ||--o{ SALES_ORDER_LINES : sells
    SALES_ORDER_LINES ||--o{ MANUFACTURING_ORDERS : "planned for"
    SALES_ORDER_LINES ||--o{ DELIVERIES : "fulfilled by"
    DELIVERIES ||--o{ CUSTOMER_RETURNS : "returned by"
    CUSTOMER_RETURNS ||--|| LOTS : "quarantines into"
    CUSTOMER_RETURNS ||--|| INSPECTIONS : "gated by"
    MANUFACTURING_ORDERS ||--|{ ORDER_MATERIALS : freezes
    MANUFACTURING_ORDERS ||--o{ RESERVATIONS : allocates
    LOTS ||--o{ RESERVATIONS : supplies
    ITEMS ||--o{ LOTS : tracks
    WAREHOUSES ||--o{ LOTS : stores
    LOTS ||--|| STOCK_BALANCES : materializes
    LOTS ||--o{ STOCK_LEDGER : posts
    LOTS ||--o{ INSPECTIONS : gates
    MANUFACTURING_ORDERS ||--o{ PRODUCTION_ACTUALS : records
    PARTNERS ||--o{ PURCHASE_ORDERS : supplies
    PURCHASE_ORDERS ||--o{ RECEIPTS : receives
    RECEIPTS ||--|| LOTS : creates
    PARTNERS ||--o{ SALES_ORDERS : purchases
    SALES_ORDERS ||--o{ DELIVERIES : fulfills
    LOTS ||--o{ DELIVERIES : ships
    JOURNAL_ENTRIES ||--|{ JOURNAL_LINES : balances
    TENANTS ||--o{ FINANCIAL_PERIODS : controls
    TENANTS ||--o{ AUDIT_EVENTS : audits
    TENANTS ||--o{ OUTBOX_EVENTS : queues
    TENANTS ||--o{ IDEMPOTENCY_KEYS : deduplicates
```

### Sales documents, partners and customer returns (V3)

- `partners` gains `phone`, `billing_address`, `shipping_address`, `tax_id`, `credit_limit` (customers only, `CHECK`), `active`, `created_at`, `updated_at`. The `partner_must_be_active()` trigger (`BEFORE INSERT` on `purchase_orders`, `BEFORE INSERT OR UPDATE OF customer_id` on `sales_orders`) rejects inactive partners on new documents with SQLSTATE 23514 (HTTP 409).
- `sales_orders` is a document header: `customer_reference`, `notes`, `subtotal`/`discount_total`/`total` (maintained from the lines), `status` ∈ `DRAFT, CONFIRMED, PARTIAL, DELIVERED, CLOSED, CANCELLED` (default `DRAFT`), `status_reason` (cancel/close-short reason), `created_by`, `confirmed_by/at`, `closed_by/at`, `updated_at`. `due_date` is the required-by date. The single-item columns `product_id`, `quantity`, `unit_price`, `delivered` were removed; their values moved to line 1.
- `sales_order_lines`: `line_no` (unique per order), `product_id`, `quantity > 0`, `unit_price ≥ 0`, `discount_pct` 0–100, `line_total` (generated: `round(quantity × unit_price × (100 − discount) / 100, 6)`), `delivered ≤ quantity`, `returned ≤ delivered`. `UNIQUE(tenant_id, sales_order_id, id)` lets children prove a line belongs to their order. V9 adds sales units (`unit`, `factor`, `base_quantity`, `base_unit_price`) and bounds `delivered` by `base_quantity`; see below.
- `deliveries` gains `sales_order_line_id`, `revenue_amount` and `cost_amount` (the posted revenue and COGS of that delivery), `returned ≤ quantity`, `created_by`. `manufacturing_orders` gains `sales_order_line_id`. Both use a composite foreign key `(tenant_id, sales_order_id, sales_order_line_id)` → `sales_order_lines(tenant_id, sales_order_id, id)`, so a line always belongs to the referenced order (nullable: make-to-stock orders have neither).
- `customer_returns` (posted history, `customer_returns_immutable` trigger): `number` (also the quarantine lot number and journal reference), `delivery_id`, `sales_order_id`, `sales_order_line_id`, `lot_id` (the new `QUARANTINE` lot, `source_type = 'CUSTOMER_RETURN'`), `inspection_id` (type `RETURN`), `quantity`, `unit_cost`, `cost_amount`, `credit_amount`, `reason`, `created_by`. The return status shown to users is derived from the inspection: pending → awaiting QC, passed → restocked, failed → rejected (held, value retained).
- Migration of existing data: each single-item order becomes a header plus line 1 (same product, quantity, price, delivered), header totals are computed, existing deliveries and manufacturing orders get the line id, delivery revenue is `round(quantity × price, 6)` and delivery cost is taken from the matching posted `CUSTOMER_DISPATCH` ledger row (lot unit cost as fallback). Posted ledger/journal/audit rows are untouched.
- Indexes: `sales_orders(tenant_id, created_at DESC, id DESC)` (keyset list), `(tenant_id, status, created_at DESC)`, `(tenant_id, customer_id)`; `sales_order_lines(tenant_id, product_id)`; `deliveries(tenant_id, sales_order_id, created_at)`; `customer_returns` by order and delivery; `partners(tenant_id, type, active, name)`; `manufacturing_orders(tenant_id, sales_order_line_id)`; `audit_events(tenant_id, reference, created_at)` for document activity feeds.

## Item master (V4)

```mermaid
erDiagram
    TENANTS ||--|{ UNITS : "seeds standard units"
    UNITS ||--o{ ITEMS : "base unit (uom)"
    ITEM_CATEGORIES ||--o{ ITEM_CATEGORIES : parent
    ITEM_CATEGORIES ||--o{ ITEMS : groups
    ITEM_TEMPLATES ||--o{ ITEMS : "variants"
    ITEMS ||--o{ ITEM_UNIT_CONVERSIONS : "alternate units"
    UNITS ||--o{ ITEM_UNIT_CONVERSIONS : unit
    ITEMS ||--o{ ITEM_BARCODES : identifies
    UNITS ||--o{ ITEM_BARCODES : "scans as"
```

| Table / change | Purpose and rules |
|---|---|
| `units` (PK `tenant_id, code`) | Tenant units of measure: `kind` MASS/VOLUME/LENGTH/AREA/COUNT/PACKAGE, `decimals` 0–6 (quantity precision and the rounding scale of conversions), optional `ratio` to the kind's reference unit (kg, l, m, m², pcs) for fixed conversions such as g→kg; PACKAGE units (box, bag, roll…) have no ratio. The trigger `tenant_default_units` (AFTER INSERT ON tenants) seeds 15 standard units for every new tenant; V4 seeded them for existing tenants. Codes are unique case-insensitively. A unit's `decimals` is fixed once items, conversions, barcodes or families use it. |
| `items` (altered) | `uom` now references `units(tenant_id, code)` (the `kg/pcs` CHECK is gone); `type` adds `SEMI_FINISHED`; new `description`, `category_id`, `reorder_qty`, `lead_time_days`, `template_id` + `variant_key` (canonical JSON of the attribute values, unique per family) + `variant_label`, `created_at`, `updated_at`. `reorder_level` remains the safety stock used by MRP. |
| `item_unit_conversions` | 1 `unit_code` = `factor` × the item's base unit (`numeric(24,12)`, > 0), with `purchase`/`sales` usage flags; one per item and unit. Never the base unit, never a unit with a fixed same-kind ratio, and a whole number for count-precision (0-decimal) base units. Conversions never change posted quantities: documents and the ledger store base units. |
| `item_categories` | Optional `parent_id` hierarchy (cycles rejected by the service), names unique per tenant (case-insensitive), `active`. |
| `item_barcodes` | Barcodes unique per tenant (`[!-~]{3,64}`), many per item; optional `unit_code` (one scan = one of that unit, e.g. a shipper GTIN = 1 box = 50 pcs; NULL = one base unit). |
| `item_templates` | Variant families: code (unique per tenant), shared type, base unit, category and `attributes` (`[{"name","values"}]`). Families are not items and are never stocked or used on documents; each variant is an ordinary item linked by `items.template_id`. |
| `item_is_referenced(tenant, item)` | True when any table with a foreign key to `items` (ledger, lots, BOMs, orders, documents — including tables added by later migrations, discovered from `pg_constraint`) references the item; item master tables do not count. |
| `item_identity_guard` (BEFORE UPDATE ON items) | Rejects changing `uom` once stock-ledger rows exist, and `sku`/`uom`/`type` once `item_is_referenced`. The V1 ledger trigger still compares each ledger row's unit with the item's base unit. |

Indexes `im_*` cover the item list filters (type/active, category, family, name), BOM where-used (`bom_lines(tenant_id,item_id)`) and per-item ledger history (`stock_ledger(tenant_id,item_id,created_at)`).

Semi-finished output (an order whose product is `SEMI_FINISHED`) creates an `SF-…` lot in the tenant's RAW warehouse and is valued in `RAW_INVENTORY` (material issue credits `RAW_INVENTORY` when the intermediate is consumed); finished output keeps `FG-…` lots in the FINISHED warehouse and `FG_INVENTORY`.

`lots.source_type/source_id` identify the document that created a lot: `PURCHASE` → purchase order id (the `receipts` row has `lot_id`), `MANUFACTURING` → manufacturing order id, `TRANSFER` → source lot id (V5), `CUSTOMER_RETURN` → customer return id (V3), `REWORK` → rework order id (V12), `ADJUSTMENT` → stock adjustment id (found stock, V5), `OPENING` → import batch number or demo reference. Source IDs are polymorphic application-validated references rather than cross-table foreign keys. Genealogy follows receipt → lot → reservation (ISSUED = consumed by the order) → manufacturing order → output lot (semi-finished lots repeat the step one level up) → transfer lots → delivery → customer-return lot, plus rework (`rework_lot_links`) and terminal outflows read from the stock ledger (supplier returns, quality scrap, maintenance issues, adjustments). V14 walks these links (`lot_genealogy_links` view, below) in the genealogy explorer and recalls. Serial tracking and expiry/FEFO are later scope.

`stock_balances` is a materialized projection maintained only by the stock-ledger trigger for quantity/value; reservation updates are transactional application commands. Reconcile `SUM(delta)`/`SUM(value_delta)` per owner/lot against balances, and active reservation totals against `reserved`. `quantity >= reserved >= 0` and nonnegative value constraints reject unauthorized negative stock.

## Inventory operations (`V5__inventory_operations.sql`)

```mermaid
erDiagram
    WAREHOUSES ||--o{ STOCK_TRANSFERS : "from / to"
    STOCK_TRANSFERS ||--|{ STOCK_TRANSFER_LINES : moves
    LOTS ||--o{ STOCK_TRANSFER_LINES : "source / destination"
    STOCK_ADJUSTMENTS ||--|{ STOCK_ADJUSTMENT_LINES : contains
    LOTS ||--o{ STOCK_ADJUSTMENT_LINES : adjusts
    WAREHOUSES ||--o{ STOCK_COUNTS : counts
    STOCK_COUNTS ||--|{ STOCK_COUNT_LINES : snapshots
    LOTS ||--o{ STOCK_COUNT_LINES : counted
    STOCK_COUNTS |o--o| STOCK_ADJUSTMENTS : "variance posted as"
    TENANTS ||--|| INVENTORY_SETTINGS : configures
```

| Table / change | Purpose and rules |
|---|---|
| `warehouses` + `code`, `active`, `created_at` | `code` unique per tenant (`^[A-Z0-9][A-Z0-9-]{0,19}$`); inserts without a code get `RM`/`FG`/`RM-2`… (trigger `warehouse_default_code`); `kind` checked against `RAW, FINISHED, WIP, QUARANTINE, OTHER` (`NOT VALID`, new and changed rows). Triggers `lot_requires_active_warehouse` / `stock_in_requires_active_warehouse` reject new lots and positive ledger movements in an inactive warehouse (409), whichever domain posts them. |
| `inventory_settings` | One row per tenant: `approval_threshold` (default 50,000), last editor. Backfilled for existing tenants; a missing row means the default. |
| `stock_adjustments`, `stock_adjustment_lines` | Reason `DAMAGE/EXPIRY/FOUND/COUNT_VARIANCE/SAMPLE/OTHER`; status `DRAFT → (APPROVAL_REQUIRED →) POSTED`, or `CANCELLED`; `created_by`, `submitted_by`, `approved_by` for independent approval; `value_increase`/`value_decrease` (estimates until posted, then actual); applied `approval_threshold`. Lines: `INCREASE`/`DECREASE` of an existing lot, or `FOUND` (item, warehouse, unit cost, optional lot number; `lot_id` set to the created lot on posting); `value_delta` is the posted ledger value. |
| `stock_transfers`, `stock_transfer_lines` | `from_warehouse_id <> to_warehouse_id`; status `DRAFT → POSTED` or `CANCELLED`. Lines record `source_lot_id`, the `destination_lot_id` created on posting and the moved `value_amount`. |
| `stock_counts`, `stock_count_lines` | Status `COUNTING → REVIEW → POSTED` or `CANCELLED`; optional `item_id` / `item_type` scope; `blind`. Lines snapshot `snapshot_qty` and `unit_cost` at start; `counted_qty`/`counted_by`; on posting `system_qty` (at posting time), `variance_qty`, `variance_value`, `moved`. Partial unique index `stock_count_lines_one_open_count (tenant_id, lot_id) WHERE open` keeps a lot in at most one open count. `adjustment_id` links the generated `COUNT_VARIANCE` adjustment. |

Posted and cancelled adjustments, transfers and counts — and their lines — are immutable (`protect_closed_inventory_document`, `protect_closed_*_line` triggers, SQLSTATE `23514` → HTTP 409). Stock still changes only through `stock_ledger`: adjustments post `ADJUSTMENT_<reason>` entries; transfers post a value-neutral `TRANSFER_OUT`/`TRANSFER_IN` pair. A transfer creates a destination lot (`source_type='TRANSFER'`, `source_id` = source lot) with the same item, quality status, unit cost and `created_at`, so FIFO allocation keeps the original receipt age. Trigger `transferred_lots_follow_quality` copies a quality decision (QUARANTINE → RELEASED/REJECTED) recorded on a lot to the still-quarantined lots transferred from it, recursively, so the source lot's single pending inspection decides all of them. Receipts awaiting incoming inspection (quarantined `PURCHASE` lots, whose rejection returns the receiving lot's quantity to the supplier) cannot be adjusted, transferred or counted. Inventory GL accounts follow the item type (`FINISHED_GOOD` → `FG_INVENTORY`, others → `RAW_INVENTORY`), not the warehouse; adjustments post against `INVENTORY_ADJUSTMENT` (debit = loss, credit = gain).

Indexes added for the read endpoints: lots by `(tenant_id, created_at DESC, id DESC)`, `(tenant_id, warehouse_id, status)`, `(tenant_id, source_type, source_id)`; ledger by lot, item, warehouse (each with `created_at DESC`) and by reference; documents by `(tenant_id, created_at DESC, id DESC)` and status; lines by document and lot.

## Procurement documents (`V6__procurement_documents.sql`)

```mermaid
erDiagram
    PARTNERS ||--o{ PURCHASE_ORDERS : supplies
    PURCHASE_ORDERS ||--|{ PURCHASE_ORDER_LINES : contains
    ITEMS ||--o{ PURCHASE_ORDER_LINES : buys
    UNITS ||--o{ PURCHASE_ORDER_LINES : "entered in"
    PURCHASE_ORDER_LINES ||--o{ RECEIPTS : "received by"
    RECEIPTS ||--|| LOTS : "quarantines into"
    PURCHASE_ORDERS ||--o{ SUPPLIER_INVOICES : billed
    SUPPLIER_INVOICES ||--|{ SUPPLIER_INVOICE_LINES : matches
    RECEIPTS ||--o{ SUPPLIER_INVOICE_LINES : "matched by"
    RECEIPTS ||--o{ SUPPLIER_RETURNS : "returned by"
    LOTS ||--o{ SUPPLIER_RETURNS : "stock out of"
```

| Table / change | Purpose and rules |
|---|---|
| `purchase_orders` (header) | Adds `supplier_reference`, `notes`, `total` (sum of line totals), `status_reason` (cancel/close-short), `submitted_by/at`, `approved_by/at`, `closed_by/at`, `updated_at`. `due_date` is the expected delivery date. `status` ∈ `DRAFT, SUBMITTED, APPROVED, PARTIAL, RECEIVED, CLOSED, CANCELLED` (default `DRAFT`). `supplier_id` is nullable only while `DRAFT`/`CANCELLED` (`purchase_orders_supplier_required`; planning drafts without a known supplier). The single-item columns `item_id`, `quantity`, `unit_cost`, `received` were removed; their values moved to line 1. Triggers `purchase_partner_active` (insert with a supplier) and `purchase_partner_changed` (supplier changed) reuse V3's `partner_must_be_active()`. |
| `purchase_order_lines` | `line_no`, `item_id`, `quantity` + `unit` (entered purchase unit, FK `units`), `factor` (base units per unit, `numeric(24,12)`), `base_quantity` (exact conversion), `unit_cost` (per entered unit), `base_unit_cost` (`unit_cost / factor`, 6 dp; the lot cost of receipts), `line_total` (generated `round(quantity × unit_cost, 6)`), `received ≤ base_quantity` and `returned ≤ received` (base units), optional `expected_date`. `UNIQUE(tenant_id, purchase_order_id, id)` lets children prove a line belongs to their order. |
| `receipts` (altered) | One row per received line and lot: adds `purchase_order_line_id` (composite FK to the order's line), `number` (the goods-receipt `GRN-…` number shared by lines received together), `delivery_note`, `entered_quantity`/`entered_unit`, `unit_cost` and `value_amount` (the posted `GOODS_RECEIPT` value), `invoiced`, `returned`, `credited` (returned after invoicing, settled against payables) and `created_by`; `CHECK(credited ≤ invoiced, credited ≤ returned, returned ≤ quantity, invoiced + returned − credited ≤ quantity)`. `invoice_reference` keeps the last matched supplier reference. |
| `supplier_invoices`, `supplier_invoice_lines` (posted history, immutable triggers) | Header: internal `number` (`SINV-…`), `purchase_order_id`, `supplier_id`, `supplier_reference`, `invoice_date`, `amount` (billed = accounts payable), `matched_amount` (GRNI released at receipt cost), `price_variance = amount − matched_amount`, `status` `MATCHED`/`VARIANCE`. Lines: one per receipt with `quantity`/`unit_price` (base unit), `amount`, `po_unit_cost`, `matched_amount`, `price_variance`, `open_quantity` (what the receipt still had to invoice) and `quantity_variance = quantity − open_quantity ≤ 0`; FKs prove receipt → line → order consistency. |
| `supplier_returns` (posted history, immutable trigger) | `number` (`SR-…`, also the ledger/journal reference), receipt, lot, line, supplier, item, `quantity`, `value_amount` (ledger value at the lot's balance average), `clearing_quantity/amount` (part not yet invoiced → Dr GRNI) + `payable_quantity/amount` (part invoiced → Dr ACCOUNTS_PAYABLE) summing to the totals, `debit_note`, `reason`, `created_by`. |

Migration of existing data: every single-item order becomes a header plus line 1 in the item's base unit (factor 1, same quantity, cost and received); legacy `DRAFT` (which meant "awaiting approval") becomes `SUBMITTED` with `submitted_by = created_by`; header `total = round(quantity × unit_cost, 6)`. Receipts get their line, a `GRN-…` number, `entered_*` = base quantity/unit, `unit_cost` from the lot and `value_amount` from the lot's `GOODS_RECEIPT` ledger row; receipts with an `invoice_reference` become one `MATCHED` supplier invoice each (dated by the matching journal entry) and `invoiced = quantity`. Posted ledger/journal/audit rows are untouched. Indexes: orders by `(tenant_id, created_at DESC, id DESC)`, status and supplier; lines by item (MRP supply); receipts by created/order/lot; invoices and returns by created/order/receipt and invoices by supplier reference.

Money/quantity precision is six decimal places (maximum 14 integer digits in the database, stricter API amount limits). UI formatting never changes stored values. SQL indexes cover owner/status/date list and allocation access. Current workspace list snapshots cap at 250 rows (BOM lines 1,000; audit 100), with pagination inside that bound. This is explicitly not the large-ledger reporting solution; replace capped lists with server cursor pagination and background export before scale.

Flyway validates checksums at startup and runs PostgreSQL transactional DDL. Never edit an applied migration. Add a new numbered migration and rehearse it against a restored backup. Posted financial and inventory rows have no delete/overwrite path. Retention/archive cutoffs, erasure handling and access to old records require an organization-approved policy and implementation before commercial data retention commitments.

## Multi-level BOMs and parent/child orders (`V7__multi_level_bom_planning.sql`)

```mermaid
erDiagram
    MANUFACTURING_ORDERS ||--o{ MANUFACTURING_ORDERS : "parent of (child supplies a semi-finished material)"
    BOMS ||--o{ BOMS : "copied into (source_bom_id)"
    ITEMS ||--o{ BOMS : "semi-finished product = next level"
```

| Table / change | Purpose and rules |
|---|---|
| Multi-level structure (no new table) | A `bom_lines` component of type `SEMI_FINISHED` whose product has an approved revision is the next level. The **active** revision of a product is its most recently created approved revision (`mlb_boms_product_status` index). Approval (service rule, inside the tenant lock) requires an approved revision for every semi-finished component and rejects any path of approved revisions back to the product, so the approved structure is acyclic and complete. Approved revisions and their lines stay immutable (V2). |
| `boms.source_bom_id` | Nullable composite FK `(tenant_id, source_bom_id)` → `boms`: the approved revision a draft was copied from. Adding the column fires no row trigger, so approved revisions were not touched. Drafts can be edited (output, yield, lines) until approved. |
| `manufacturing_orders.parent_order_id` | Nullable composite FK `(tenant_id, parent_order_id)` → `manufacturing_orders` (same tenant), `CHECK (parent_order_id <> id)`, partial index `mlb_mo_parent`. Set when a child order is created (parent DRAFT/APPROVED, consuming the child's product, due no earlier than the child); the trigger `mo_parent_immutable` (`BEFORE UPDATE OF parent_order_id`) rejects any change with SQLSTATE 23514 → HTTP 409, so a child always points at an older order and links cannot form a cycle. Children are ordinary orders: their own snapshot, approval, reservation and output. |
| `mlb_order_materials_item` | `order_materials(tenant_id, item_id)` for MRP demand by material. |

Planning is a read model: MRP (low-level codes, netting, pegging, planned production and purchase recommendations) is computed per request from open orders, approved revisions, stock, open orders and purchase supply; nothing is stored.

Money/quantity precision is six decimal places (maximum 14 integer digits in the database, stricter API amount limits). UI formatting never changes stored values. SQL indexes cover owner/status/date list and allocation access. Current workspace list snapshots cap at 250 rows (BOM lines 1,000; audit 100), with pagination inside that bound. This is explicitly not the large-ledger reporting solution; replace capped lists with server cursor pagination and background export before scale.

Flyway validates checksums at startup and runs PostgreSQL transactional DDL. Never edit an applied migration. Add a new numbered migration and rehearse it against a restored backup. Posted financial and inventory rows have no delete/overwrite path. Retention/archive cutoffs, erasure handling and access to old records require an organization-approved policy and implementation before commercial data retention commitments.

## Administration (`V8__administration.sql`)

```mermaid
erDiagram
    TENANTS ||--o{ USERS : authenticates
    TENANTS ||--o{ APPROVAL_POLICIES : configures
    TENANTS ||--o{ IMPORT_BATCHES : imports
    IMPORT_BATCHES ||--o{ LOTS : "opening stock (source_id = number)"
    USERS ||--o{ FINANCIAL_PERIODS : "closes / reopens"
```

| Table / change | Purpose and rules |
|---|---|
| `users` + `created_at`, `updated_at`, `last_login_at`, `password_changed_at`, `deactivated_at`, `must_change_password`, `session_version` | `session_version` is copied into the session principal at sign-in and incremented on deactivation, administrator password reset and self-service change; `platform.SessionGuard` ends sessions with an older version on their next request (works across restarts and API processes). `must_change_password` is set by a reset and for accounts created through `POST /users`. Index `users_tenant_name (tenant_id, lower(name), id)` for the paged directory. Trigger `users_keep_an_active_admin` (`BEFORE UPDATE OF role, active`) rejects demoting or deactivating a tenant's last active ADMIN. |
| `approval_policies` | PK `(tenant_id, document_type)`, `document_type` ∈ `MANUFACTURING_ORDER`, `PURCHASE_ORDER`, `STOCK_ADJUSTMENT`; `approval_required`, `amount_threshold` (NULL = every document), `approver_roles` (comma list ⊆ `PLANNER, WAREHOUSE, QUALITY, SALES, OPERATOR`; ADMIN always approves), `updated_by/at`. A missing row means the built-in default (orders: always, PLANNER; adjustments: above 50,000, PLANNER/WAREHOUSE). Migration: every V5 `inventory_settings` row became a `STOCK_ADJUSTMENT` policy with the same threshold and editor; `inventory_settings` was dropped. |
| `import_batches` | One row per committed CSV file: `number` (`IMP-…`), `kind` (`ITEMS`, `PARTNERS`, `OPENING_STOCK`), `file_name`, `content_hash` (SHA-256 of the normalized text), `row_count`, `total_value` (opening stock), `summary` (JSON text), `created_by`. `UNIQUE (tenant_id, kind, content_hash)` makes an import idempotent per file content; immutable (`import_batches_immutable`). Opening-stock lots carry `source_type='OPENING'`, `source_id` = batch number; their ledger rows use reason `OPENING_STOCK_IMPORT` and reference the batch number, as do the `RAW_INVENTORY`/`FG_INVENTORY` ↔ `OPENING_EQUITY` journal entries. |
| `financial_periods` + `closed_by`, `closed_at`, `reopened_by`, `reopened_at`, `reopen_reason`, `created_at` | A period ends on `end_date` and starts the day after the previous row's `end_date`. Closing is in date order and never in the future; only the latest closed period can be reopened (reason kept; audited). `Store.openPeriod` is unchanged. |
| `audit_events` indexes | `audit_tenant_created` replaced by `audit_tenant_created_id (tenant_id, created_at DESC, id DESC)` for keyset paging; plus `(tenant_id, action, created_at DESC)` and `(tenant_id, actor, created_at DESC)` for the filters. |

## Integration (`V9__integration.sql`)

| Table / change | Purpose and rules |
|---|---|
| `sales_order_lines` + `unit`, `factor numeric(24,12)`, `base_quantity`, `base_unit_price` | Mirrors V6 purchase-order lines: `quantity` and `unit_price` are in the entered sales unit (the product's base unit, an item conversion flagged for sales or a same-kind standard unit; composite FK `(tenant_id, unit)` → `units`); `base_quantity = quantity × factor` exactly at the base unit's precision (`UnitService.toBaseExact`), `base_unit_price = unit_price / factor` (6 dp). `line_total` stays `quantity × unit_price` less the discount. `delivered` (and so `returned`) is a base quantity: the inline V3 bound `delivered ≤ quantity` was replaced by `sales_order_lines_delivered_check (delivered ≤ base_quantity)`; `CHECK`s keep `factor > 0`, `base_quantity > 0`, `base_unit_price ≥ 0`. Migration: every existing line gets its product's base unit, factor 1, `base_quantity = quantity`, `base_unit_price = unit_price`. |
| `stock_counts.category_id` | Optional composite FK `(tenant_id, category_id)` → `item_categories`: the count covered that category and all of its sub-categories (resolved when the count starts; later category moves do not change the snapshot). |
| Keyset indexes | `mo_tenant_created_id`, `inspections_tenant_created_id`, `journal_entries_tenant_created_id` on `(tenant_id, created_at DESC, id DESC)`; `journal_lines(tenant_id, entry_id)` and `(tenant_id, account)` for `GET /manufacturing/orders`, `/quality/inspections`, `/reports/costs` and `/reports/journal`. |
| Approval policies (no schema change) | The V8 `approval_policies` rows now also govern manufacturing orders (evaluated on creation with `estimated_cost`) and purchase orders (on submission with `total`). An order the policy auto-approves is stored `APPROVED`; a purchase order then has `approved_at` set and `approved_by` empty, and the audit trail records `MO_AUTO_APPROVED` / `PO_AUTO_APPROVED`. |

## Routings, shift calendars, skills and operations (`V10__routings_shifts_skills_operations.sql`)

```mermaid
erDiagram
    ITEMS ||--o{ ROUTINGS : "made by"
    ROUTINGS ||--|{ ROUTING_OPERATIONS : sequences
    ROUTINGS ||--o{ ROUTINGS : "copied into (source_routing_id)"
    ITEMS ||--o| ROUTING_DEFAULTS : "current revision"
    ROUTING_DEFAULTS }o--|| ROUTINGS : points
    MACHINES ||--o{ ROUTING_OPERATIONS : "work center"
    ROUTING_OPERATIONS ||--o{ ROUTING_OPERATION_ALTERNATES : "may also run on"
    SKILLS ||--o{ ROUTING_OPERATIONS : requires
    USERS ||--o{ USER_SKILLS : holds
    SKILLS ||--o{ USER_SKILLS : "held as"
    SHIFT_CALENDARS ||--o{ SHIFT_CALENDAR_PATTERNS : contains
    SHIFT_PATTERNS ||--o{ SHIFT_CALENDAR_PATTERNS : "used by"
    SHIFT_CALENDARS ||--o{ SHIFT_CALENDAR_EXCEPTIONS : "holidays / overtime"
    MACHINES ||--o| WORK_CENTER_CALENDARS : "works to"
    ROUTINGS ||--o{ MANUFACTURING_ORDERS : "snapshotted by"
    MANUFACTURING_ORDERS ||--o{ MO_OPERATIONS : "plans"
    ROUTING_OPERATIONS ||--o{ MO_OPERATIONS : "frozen into"
    MO_OPERATIONS ||--o{ MO_OPERATION_TIME_LOGS : "timed by"
    MO_OPERATIONS ||--o{ MO_OPERATION_REPORTS : "quantities"
```

| Table / change | Purpose and rules |
|---|---|
| `users_tenant_id_unique` (index) | `UNIQUE (tenant_id, id)` on `users` (`IF NOT EXISTS`), so V10 rows reference a user of the same tenant through a composite key. |
| `skills` | Catalogue: `code` (`^[A-Z0-9][A-Z0-9-]{0,19}$`, unique per tenant), `name`, `description`, `active`, `created_by`. Inactive skills cannot be required by new routings or recorded for users. |
| `user_skills` | PK `(tenant_id, user_id, skill_id)`: `level` 1 (trainee) … 5 (expert), `certified_until` (last valid day, Asia/Colombo; NULL = no expiry), `notes`, `updated_by/at`. A user qualifies for an operation when level ≥ the required level and the certification has not expired (`routing.SkillRules`). |
| `routings` | Revision of how a FINISHED_GOOD or SEMI_FINISHED product is made: `number` (`RT-…`, the audit reference), `revision` (unique per product, case-insensitive), `status` `DRAFT`/`APPROVED`, `notes`, `source_routing_id` (copied from), `created_by`, `updated_by` (last editor), `approved_by/at` (`CHECK`: set exactly when approved). Approval needs a person other than `created_by` and `updated_by`. Keyset index `(tenant_id, created_at DESC, id DESC)`. |
| `routing_operations` | `seq` 1–9999 (unique per routing), `name`, `machine_id` (work center), `setup_minutes` (once per order), `run_minutes_per_unit` `numeric(24,12)` (minutes per base unit of the product: 1,200 pcs/h = 0.05), `crew_size` `numeric(6,2)` > 0 (labour minutes = machine minutes × crew), optional `skill_id` + `skill_level` 1–5, `inspection_point`, `instructions`. |
| `routing_operation_alternates` | Other work centers an operation may run on (same machine kind as the primary, checked by the service). |
| `routing_defaults` | PK `(tenant_id, product_id)` → `routing_id` (composite FK proves the routing belongs to the product): the **current** revision, at most one per product. Approval sets it to the new revision; `make-current` switches to an older approved revision. New manufacturing orders snapshot this revision. |
| `shift_patterns` | One shift: `code`, `start_time`, `end_time` (≤ start = ends the next day; a shift belongs to its start date), one unpaid break (`break_minutes`, `break_start`, NULL = centred), `weekdays` bit mask (bit 0 = Monday … bit 6 = Sunday). |
| `shift_calendars`, `shift_calendar_patterns` | A calendar is a set of patterns; `plant_default` (partial unique index: one per tenant) applies to every work center without its own calendar. |
| `shift_calendar_exceptions` | `exception_date`, `kind` `CLOSED` (holiday: no shift starts that day; one per date, partial unique index) or `OVERTIME` (`start_time`–`end_time`, required, different; ends the next day when not after the start), `reason`, `created_by`. Overtime counts even on a closed date; overlaps with shifts count once. |
| `work_center_calendars` | PK `(tenant_id, machine_id)` → `calendar_id`; no row = plant default; no plant default = available around the clock. |
| `manufacturing_orders` + `routing_id`, `routing_revision` | The routing revision an order snapshotted at creation (NULL = no routing: the single implicit operation of earlier releases). Composite FK to `routings`; partial index `mo_routing`. |
| `mo_operations` | One row per routing operation, frozen at order creation: `routing_operation_id`, `seq`, `name`, `planned_machine_id` and `machine_id` (the work center that runs it: planned, or an alternate chosen at start), `planned_quantity` (the order quantity), `setup_minutes`, `run_minutes_per_unit`, `planned_run_minutes` (= quantity × run minutes per unit, 6 dp), generated `planned_minutes` (setup + run), `crew_size`, skill, `inspection_point`, `instructions`; execution: `status` `PENDING → READY → IN_PROGRESS ⇄ PAUSED → DONE` or `CANCELLED`, `activity` (`SETUP`/`RUN` exactly while IN_PROGRESS), cumulative `good_qty`/`scrap_qty`, `operator_id`, `ready_at`, `started_at` (first start), `finished_at` (exactly when DONE). Trigger `mo_operation_snapshot`: the planned columns never change, DONE/CANCELLED rows are immutable, no row is deleted. Indexes `(tenant_id, machine_id, status)` (shop-floor queue, scheduling) and `(tenant_id, status)`. |
| `mo_operation_time_logs` | Actual machine time for OEE: one row per uninterrupted `SETUP` or `RUN` interval of an operation on a work center (`machine_id`), with `user_id`, `crew_size`, `started_at`, `ended_at` (NULL while running), `end_reason` (`PAUSED`, `FINISHED`, `SWITCHED` = setup done, `ORDER_PAUSED`), generated `minutes` (machine) and `labour_minutes` (× crew), `skill_override_reason`. Partial unique indexes: one open interval per operation **and per work center** (one running operation per machine). Trigger `mo_time_log_closed_immutable`: closed rows cannot change, rows cannot be deleted. Indexes by tenant, work center, operation and order with `started_at`. |
| `mo_operation_reports` | Good/scrap reports per operation (`machine_id`, `notes`, `reported_by`, `created_at`; `good + scrap > 0`); posted history (`reject_history_mutation()`). Execution records only: stock and cost move through the order's output command. |

Triggers: `approved_routing_immutable` (BEFORE UPDATE/DELETE on `routings`: an APPROVED row cannot change), `approved_routing_operation_immutable` and `approved_routing_alternate_immutable` (no insert/update/delete of the operations or alternates of an approved routing), `routing_default_approved` (only an approved routing can be current), `mo_operation_snapshot`, `mo_time_log_closed_immutable`, `mo_operation_reports_immutable`. All raise plain exceptions (HTTP 409 with the message).

Working time is not stored: `routing.CalendarService` computes it from patterns, exceptions and assignments on every call (calendar changes apply to past and future dates; a consumer that needs frozen planned time stores its own snapshot). Operations never post stock ledger or journal rows.

## Maintenance and downtime (`V11__maintenance_downtime.sql`)

```mermaid
erDiagram
    MACHINES ||--o{ DOWNTIME_EVENTS : "stops"
    MACHINES ||--o{ MAINTENANCE_PLANS : "preventive plans"
    MACHINES ||--o{ MAINTENANCE_WORK_ORDERS : "maintained by"
    MACHINES ||--o{ MACHINE_METER_READINGS : "run hours"
    MACHINES ||--o{ MACHINE_STATUS_CHANGES : "status history"
    MAINTENANCE_PLANS ||--o{ MAINTENANCE_WORK_ORDERS : "generates (one per due date)"
    MAINTENANCE_WORK_ORDERS ||--o{ DOWNTIME_EVENTS : "covers"
    MAINTENANCE_WORK_ORDERS ||--o{ MAINTENANCE_LABOUR : "labour"
    MAINTENANCE_WORK_ORDERS ||--o{ MAINTENANCE_PART_MOVEMENTS : "spare parts"
    LOTS ||--o{ MAINTENANCE_PART_MOVEMENTS : "issued from / returned to"
    DOWNTIME_EVENTS ||--o| DOWNTIME_EVENTS : "corrects"
```

| Table / change | Purpose and rules |
|---|---|
| `users.role` | `users_role_check` adds `MAINTENANCE` (executes work orders, issues spare parts). Approver roles of `approval_policies` are unchanged. |
| `items.type`, `item_templates.type` | `items_type_check` / `item_templates_type_check` add `SPARE_PART`: ordinary stock items (lots, ledger, receipts with incoming inspection, counts; valued in `RAW_INVENTORY`). The catalog refuses them as BOM components, so MRP only replenishes them to their reorder level (action `PURCHASE`). |
| `downtime_events` | One stop of a machine: `number` (`DT-…`), `machine_id`, `reason` ∈ `BREAKDOWN`, `PLANNED_MAINTENANCE`, `CHANGEOVER`, `MATERIAL_SHORTAGE`, `NO_OPERATOR`, `QUALITY_HOLD`, `UTILITIES`, `OTHER`; `planned` (`BREAKDOWN` never, `PLANNED_MAINTENANCE` always: `CHECK`s); `started_at`, `ended_at timestamptz` (NULL while `OPEN`; `ended_at > started_at`); `status` ∈ `OPEN`, `CLOSED`, `SUPERSEDED`, `VOID`; optional `manufacturing_order_id`, `work_order_id`; `notes`, `reported_by`, `closed_by/at`; `corrects_id` + `correction_reason` (a correcting entry; unique per corrected event). Trigger `downtime_event_guard`: no deletes; SUPERSEDED/VOID rows are frozen; a CLOSED row may only become SUPERSEDED (all other columns unchanged); an OPEN row keeps its machine and start. Trigger `downtime_no_overlap`: effective events (OPEN/CLOSED) of one machine never overlap (`[start, end)`, open = infinity). Indexes by `(tenant, started_at, id)`, machine, reason, open events and work order. |
| `machine_downtime` (view) | The effective downtime record: `downtime_events` with status `OPEN` or `CLOSED` (`id, tenant_id, number, machine_id, reason, planned, started_at, ended_at, status, manufacturing_order_id, work_order_id, notes, reported_by, created_at, closed_by, closed_at, corrects_id`). **Finite-capacity scheduling (V13) and OEE (V15) read this view**, never the raw table. |
| `maintenance_work_orders` | `number` (`MWO-…`), `type` `CORRECTIVE`/`PREVENTIVE` (preventive ⇔ `plan_id` and `due_date` set), `machine_id`, `title`, `description`, `priority` (`NORMAL`/`HIGH`/`URGENT`), `status` `REQUESTED` → `APPROVED` → `SCHEDULED` → `IN_PROGRESS` → `COMPLETED`, or `CANCELLED`; `scheduled_start/scheduled_end timestamptz` (both or neither, end after start; required for SCHEDULED), `assignee_id`, `checklist jsonb` (`[{task, result: PASS/FAIL/NA/null, note}]`, a snapshot of the plan), `findings`, `actions`, `labour_hours`, `labour_cost`, `parts_cost` (net of returns), `meter_reading`, requester/approver/starter/completer/canceller with timestamps, `cancel_reason`. Unique `(tenant, plan_id, due_date)` (generation is idempotent per occurrence) and one `IN_PROGRESS` order per machine (partial unique index). Trigger `maintenance_work_order_immutable` freezes COMPLETED and CANCELLED orders. **V13 blocks capacity with `scheduled_start/scheduled_end` of APPROVED/SCHEDULED/IN_PROGRESS orders** (index `maintenance_work_orders_tenant_window`). |
| `maintenance_plans` | `number` (`PM-…`), `machine_id`, `title`, `description`, `checklist jsonb` (`["task", …]`), `interval_days` (1–3,650, always set) and optional `interval_hours` (run hours: whichever comes first), `estimated_hours` (window length of generated orders), `priority`, `next_due_date`, `meter_at_last_service`, `last_completed_at`, `active`. Completion sets `next_due_date` = completion day (Asia/Colombo) + interval and the meter baseline to the latest reading; cancelling a generated order moves the due date on by one interval; a meter reading reaching `interval_hours` pulls `next_due_date` to today. |
| `maintenance_labour` | Immutable labour entries: `technician_id`, `hours` (± ≤ 1,000; negatives reverse), `rate` (snapshot of the tenant rate), `cost`, `notes`. Each posts Dr `MAINTENANCE_EXPENSE` / Cr `MAINTENANCE_LABOUR_CLEARING` (reversed for negative hours). |
| `maintenance_part_movements` | Immutable `ISSUE` / `RETURN` (`returns_id` → the issue) rows: `lot_id`, `item_id`, `quantity`, `value_amount`. Issues consume released unreserved lots oldest first through `stock_ledger` reason `MAINTENANCE_ISSUE` and post Dr `MAINTENANCE_EXPENSE` / Cr the item's inventory account; returns put the quantity back into the same lot at the issue's unit value (reason `MAINTENANCE_RETURN`) with the reversed journal. Both are refused in a closed period. |
| `machine_meter_readings` | Immutable run-hour readings per machine (never decreasing). |
| `machine_status_changes` | Immutable history of every status change of a work center: `from_status`, `to_status`, `source` (`MAINTENANCE_ORDER`: start → MAINTENANCE, completion → IDLE; `MANUAL`: a planner's correction to IDLE/RUNNING with a reason; since V16 also `OPERATION` and `ORDER`, the production-driven IDLE ↔ RUNNING changes, see below), `reference`, `reason`, `changed_by/at`. |
| `maintenance_settings` | Per tenant `labour_rate` (LKR per hour; default 1,500 when no row exists), `updated_by/at`. |

Downtime does not change `machines.status`; only maintenance work orders (start/complete), planner corrections and (IDLE ↔ RUNNING only, never into or out of MAINTENANCE) production do. `ManufacturingService` still refuses issue/start of an MO on a MAINTENANCE machine; starting maintenance is refused while an MO is `IN_PROGRESS`/`PARTIALLY_COMPLETED` on the machine.

Money/quantity precision is six decimal places (maximum 14 integer digits in the database, stricter API amount limits). UI formatting never changes stored values. SQL indexes cover owner/status/date list and allocation access. Current workspace list snapshots cap at 250 rows (BOM lines 1,000), with pagination inside that bound. This is explicitly not the large-ledger reporting solution; replace capped lists with server cursor pagination and background export before scale.

Flyway validates checksums at startup and runs PostgreSQL transactional DDL. Never edit an applied migration. Add a new numbered migration and rehearse it against a restored backup. Posted financial and inventory rows have no delete/overwrite path. Retention/archive cutoffs, erasure handling and access to old records require an organization-approved policy and implementation before commercial data retention commitments.

## Quality management (`V12__quality_management.sql`)

```mermaid
erDiagram
    ITEMS ||--o{ INSPECTION_PLANS : "planned per item"
    ITEM_CATEGORIES ||--o{ INSPECTION_PLANS : "or per category"
    INSPECTION_PLANS ||--|{ INSPECTION_CHARACTERISTICS : "versioned set"
    INSPECTIONS ||--o{ INSPECTION_MEASUREMENTS : "measured with the decision"
    INSPECTION_CHARACTERISTICS ||--o{ INSPECTION_MEASUREMENTS : "snapshot of"
    INSPECTION_MEASUREMENTS ||--o{ INSPECTION_READINGS : "one per sample"
    DEFECT_CODES ||--o{ NCRS : classifies
    INSPECTIONS ||--o| NCRS : "failed inspection raises"
    LOTS ||--o{ NCRS : "affected lot"
    NCRS ||--o{ NCR_DISPOSITIONS : "split into"
    NCR_DISPOSITIONS ||--o| REWORK_ORDERS : "REWORK opens"
    NCR_DISPOSITIONS ||--o| SUPPLIER_RETURNS : "RETURN_TO_SUPPLIER posts"
    REWORK_ORDERS ||--o{ REWORK_MATERIALS : "extra material"
    REWORK_ORDERS ||--o{ REWORK_LOT_LINKS : genealogy
    LOTS ||--o{ REWORK_LOT_LINKS : "input lot"
    LOTS ||--o{ REWORK_LOT_LINKS : "output lot"
    CAPAS ||--o{ CAPA_NCRS : addresses
    NCRS ||--o{ CAPA_NCRS : "linked to"
    CAPAS ||--|{ CAPA_ACTIONS : "corrective / preventive"
```

| Table / change | Purpose and rules |
|---|---|
| `defect_codes` | PK `(tenant_id, code)`, `code` `^[A-Z0-9][A-Z0-9_-]{0,19}$`, `name`, `description`, `active`, `system`. Seeded for every existing and new tenant by `seed_default_defect_codes` (trigger `tenant_default_defect_codes` `AFTER INSERT ON tenants`): `INSP` (system: failed inspection, unclassified), `DIM`, `VIS`, `LEAK`, `CONT`, `MAT`, `PACK`, `DOC`, `OTHER`. |
| `inspection_plans` | `number` (`QP-…`), `name`, exactly one of `item_id` / `category_id` (composite FKs), `inspection_type` ∈ `INCOMING, FINAL, RETURN, REWORK`, `active`, `version` (+1 per edit), `notes`, `created_by`, `updated_by`. Partial unique indexes: one active plan per (item, type) and per (category, type). |
| `inspection_characteristics` | `plan_id`, `seq`, `name`, `kind` ∈ `VARIABLE` (unit, optional nominal, at least one of `lower_limit`/`upper_limit` with lower ≤ upper, `sample_size` 1–20 readings) / `ATTRIBUTE` (pass/fail of `sample_size` units, no limits), `critical`, optional `defect_code` (FK), `method`, `active`. Editing a plan retires the current rows (`active = false`) and inserts the new set, so measurements keep their characteristic. |
| `applicable_inspection_plan(tenant, item, type)` | SQL function, used by the decision and the read model: the active plan of exactly that type (RETURN and REWORK fall back to FINAL), the item's own plan before a category plan, the nearest category (walking `item_categories.parent_id`) first. |
| `inspection_measurements` + `inspection_readings` | Posted history (`inspection_measurements_immutable`, `inspection_readings_immutable`), written in the same transaction as the decision: one row per characteristic with a snapshot of its specification (`plan_version`, `name`, `kind`, `unit`, `nominal`, limits, `sample_size`, `critical`), `min/max/mean_value` or `nonconforming`, `conforming`, `note`, `recorded_by`; one reading row per sample. `UNIQUE (tenant_id, inspection_id, characteristic_id)`. |
| `ncrs` | `number` (`NCR-…`), `status` ∈ `OPEN, DISPOSITIONED, CLOSED, CANCELLED`, `source` ∈ `INSPECTION, PRODUCTION, SUPPLIER, CUSTOMER, INTERNAL, AUDIT, RECALL`, `severity` ∈ `MINOR, MAJOR, CRITICAL`, `defect_code`, `title`, `description`, `containment`; links (all optional, composite FKs) `item_id`, `lot_id`, `inspection_id`, `manufacturing_order_id`, `supplier_id`, `customer_return_id`, `rework_order_id` (the rework order that produced the lot); `quantity ≥ 0` (affected), `uom`, `hold_applied` (raising it quarantined a released lot), close/cancel fields. `ncrs_failed_inspection`: one NCR per failed inspection; `ncrs_open_lot`: at most one OPEN NCR per lot. |
| `ncr_dispositions` | `line_no`, `type` ∈ `USE_AS_IS, SCRAP, RETURN_TO_SUPPLIER, REWORK`, `status` ∈ `PENDING_APPROVAL` (concessions only), `AWAITING_RETURN` (returns only), `POSTED`, `REJECTED`; `lot_id`, `quantity > 0`, `value_amount` (value that left the lot), `note`, `reference` (ledger/journal reference: NCR number for scrap, `RW-…`, `SR-…`), `receipt_id`, `rework_order_id`, `supplier_return_id`, `automatic` (the Phase 1 return of a failed incoming lot), `created_by`, `decided_by/at`, `decision_note`, `posted_at`. Non-rejected dispositions never exceed the NCR quantity (service rule under the NCR row lock); the NCR becomes DISPOSITIONED when POSTED dispositions equal it. |
| `rework_orders` | `number` (`RW-…`), `ncr_id`, `disposition_id`, `status` ∈ `OPEN, COMPLETED`, `item_id`, `input_lot_id`, `input_quantity`, `input_value`, `material_cost`, `labour_cost`, `output_lot_id`, `output_quantity`, `output_value`, instructions, completion note. `CHECK`: an open order has no output; a completed one has `output_value = input_value + material_cost + labour_cost` (value conservation enforced by the database). |
| `rework_materials` | Extra material issued from released lots into a rework order (`lot_id`, `item_id`, `quantity`, `value_amount`); immutable. |
| `rework_lot_links` | **Genealogy of rework** (immutable, `rework_lot_links_immutable`): one row per lot consumed by a completed rework order → the lot it produced: `rework_order_id`, `input_lot_id`, `output_lot_id`, `role` ∈ `REWORKED` (the held nonconforming lot) / `MATERIAL` (extra material), `quantity` consumed, `value_amount`. Indexed by input and by output lot, so a trace can walk forwards and backwards. The output lot itself carries `source_type = 'REWORK'`, `source_id` = the rework order. |
| `capas` | `number` (`CAPA-…`), `title`, `problem`, `source` ∈ `NCR, AUDIT, CUSTOMER, SUPPLIER, INTERNAL`, `status` ∈ `OPEN, IN_PROGRESS, VERIFICATION, CLOSED, CANCELLED`, `owner_id`, `due_date`, `root_cause_category` ∈ `MAN, MACHINE, METHOD, MATERIAL, MEASUREMENT, ENVIRONMENT`, `why_1`…`why_5`, `root_cause`, `effective`, `verification_note`, `verified_by/at`. `CHECK`: a CLOSED CAPA was verified effective by someone other than its owner. |
| `capa_ncrs`, `capa_actions` | Links CAPA ↔ NCR (many to many). Actions: `seq`, `type` ∈ `CORRECTIVE, PREVENTIVE`, `description`, `owner_id`, `due_date`, `status` ∈ `OPEN, DONE, CANCELLED`, completion fields; overdue = OPEN and `due_date < CURRENT_DATE` (index `(tenant_id, status, due_date)`). |
| Lot status (no schema change) | A lot is held while QUARANTINE or REJECTED. Raising an NCR on a RELEASED lot sets QUARANTINE (manufacturing issue already refuses reserved lots that are not released). When the lot's open NCR is dispositioned or cancelled, a QUARANTINE lot without a pending inspection is released; a REJECTED lot is released only when its remaining balance is covered by approved concessions. The V5 trigger `transferred_lots_follow_quality` carries a release to lots transferred while quarantined. |

Postings (all through `Store.ledger` / `Store.journal`, period-checked, in the command's transaction):

| Movement | Ledger reason (reference) | Journal |
|---|---|---|
| Scrap disposition | `QUALITY_SCRAP` (NCR number) | Dr `QUALITY_LOSS` / Cr `FG_INVENTORY` or `RAW_INVENTORY` (by item type) |
| Rework input | `REWORK_ISSUE` (RW number) | Dr `REWORK_WIP` / Cr the input lot's inventory account |
| Rework material | `REWORK_MATERIAL` (RW number) | Dr `REWORK_WIP` / Cr the material's inventory account |
| Rework labour | — | Dr `REWORK_WIP` / Cr `CONVERSION_CLEARING` |
| Rework output | `REWORK_OUTPUT` (RW number), explicit value = input + material + labour | Dr inventory account / Cr `REWORK_WIP` (`REWORK_WIP` nets to zero per order) |
| Return to supplier | `SUPPLIER_RETURN` (`SR-…`), via `procurement.SupplierReturnService` | Dr `GRNI` (uninvoiced part) and Dr `ACCOUNTS_PAYABLE` (invoiced part, debit note) / Cr `RAW_INVENTORY` |
| Failed incoming inspection (unchanged) | `SUPPLIER_RETURN_QC` (purchase order id) | Dr `GRNI` / Cr `RAW_INVENTORY`; recorded on the NCR as an automatic RETURN_TO_SUPPLIER disposition |

For genealogy/recall (V14): follow `rework_lot_links` (input lot → output lot) and `lots.source_type='REWORK'`; NCRs reference the lot, inspection, MO, supplier and customer return, and `ncrs.source` already accepts `RECALL` (raising an NCR on a released lot holds it). For OEE (V15): quality losses are `ncr_dispositions` of type SCRAP (quantity, `value_amount`, `posted_at`) and the `QUALITY_SCRAP` ledger rows; rework yield is `rework_orders.output_quantity / input_quantity`; a manufacturing order whose failed final lot is fully dispositioned now completes (V12 generalization of the Phase 1 completion rule).

## Finite-capacity scheduling (`V13__finite_capacity_scheduling.sql`)

```mermaid
erDiagram
    SCHEDULE_RUNS ||--o{ SCHEDULE_RUN_ORDERS : "orders considered"
    SCHEDULE_RUN_ORDERS ||--o{ SCHEDULE_RUN_OPERATIONS : "placed operations"
    SCHEDULE_RUNS ||--o{ SCHEDULE_RUN_BLOCKS : "blocked time avoided"
    SCHEDULE_RUNS |o--o| SCHEDULE_RUNS : "base / superseded by"
    MANUFACTURING_ORDERS ||--o{ SCHEDULE_RUN_ORDERS : "projected"
    MO_OPERATIONS ||--o{ SCHEDULE_RUN_OPERATIONS : "scheduled as"
    MO_OPERATIONS ||--o{ SCHEDULE_PINS : "pinned"
    SCHEDULE_PINS ||--o{ SCHEDULE_RUN_OPERATIONS : "honoured / conflict"
    MANUFACTURING_ORDERS ||--o| SCHEDULE_ESTIMATES : "duration estimate (no routing)"
```

A run is a frozen result of the forward finite-capacity scheduler (`scheduling.ScheduleEngine`, inputs loaded by `ScheduleInputs` from V10 operations, time logs and alternates, `routing.CalendarService` working time, V11 maintenance windows and the `machine_downtime` view). No existing table changes.

| Table | Purpose and rules |
|---|---|
| `schedule_runs` | `number` (`SCH-…`), `status` ∈ `DRAFT, PUBLISHED, SUPERSEDED, DISCARDED`; the scheduler's "now" (`horizon_start`, whole minute) and `horizon_end`, parameters (`horizon_days` 1–90, `use_alternates`, `breakdown_hours` 1–168, `include_drafts`), `notes`, `base_run_id` (the run published when it was created), result counts (`orders_count`, `operations_count`, `late_orders`, `unscheduled_orders`, `pins_honoured`, `pin_conflicts`), `makespan_end`, `created_by/at` (`clock_timestamp()`, so runs created in one transaction keep their order), `published_by/at`, `superseded_by_run_id/at`, `discarded_by/at`. Partial unique index `schedule_runs_one_published`: one PUBLISHED run per tenant. Trigger `schedule_run_guard` (`protect_schedule_run()`): never deleted; SUPERSEDED and DISCARDED runs are immutable; only DRAFT → PUBLISHED/DISCARDED and PUBLISHED → SUPERSEDED, with every parameter and result column frozen. |
| `schedule_run_orders` | One row per order the run considered, PK `(tenant_id, run_id, order_id)`: `sequence` (scheduling order), order status, priority and due date at run time, `due_end` (end of the due date, Asia/Colombo), `parent_order_id`, `routed`, `estimate_minutes` used, `status` ∈ `SCHEDULED, NO_ROUTING, BEYOND_HORIZON, NO_OPEN_WORK`, `projected_start/end`, `late`, `lateness_minutes` (for BEYOND_HORIZON: at least horizon end − due end), `remaining_minutes`, `warnings`. |
| `schedule_run_operations` | One row per placed operation: `operation_id` (NULL = the estimated run of an order without a routing; FK `(tenant_id, order_id, operation_id)` → `mo_operations`), `seq`, `name`, `operation_status` at run time, `machine_id` (the chosen work center), `planned_machine_id`, `alternate`, `start_at`, `end_at`, `minutes` (whole working minutes), `remaining_minutes`, `planned_minutes`, `actual_minutes`, `segments` jsonb (the working intervals it runs in, split across breaks, shift ends, days and blocked time), `late` (ends after the order's due end), `running`, `pin_id` + `pin_status` ∈ `HONOURED, CONFLICT` + `pin_note`. Unique per `(run, order, operation)`. |
| `schedule_run_blocks` | Blocked time the run avoided: `kind` `MAINTENANCE` (window of an APPROVED, SCHEDULED or IN_PROGRESS work order) or `DOWNTIME` (an open or future `machine_downtime` row), `reference` (MWO/DT number), `label`, `start_at`, `end_at`, `assumed_end` (open downtime without a later maintenance window end, blocked for `breakdown_hours`). |
| `schedule_pins` | Planner input to later runs: `order_id`, `operation_id` (NULL = the estimated run of an order without a routing), `machine_id`, `start_at`, `reason`, `created_by/at`, `removed_by/at`. `schedule_pins_one_active`: one active pin per operation. Trigger `schedule_pin_guard`: never deleted, removed pins are immutable, only removal changes a pin. |
| `schedule_estimates` | PK `(tenant_id, order_id)`: the planner's remaining-duration estimate (`minutes` 1–525,600, `notes`, `updated_by/at`) of an order without a routing. The scheduler places such an order as one operation on its own work center; without an estimate it is listed as NO_ROUTING and never scheduled. |

`schedule_run_orders`, `schedule_run_operations` and `schedule_run_blocks` are written once with their run (`reject_history_mutation()` triggers). Capacity load is computed on read: scheduled minutes from the run's `segments` against the live calendar minus the run's blocks. For OEE (V15): published `schedule_run_operations` give the planned start and end per work center and operation; planned production time still comes from `routing.CalendarService`.

## Genealogy and recalls (`V14__genealogy_recalls.sql`)

```mermaid
erDiagram
    LOTS ||--o{ LOT_GENEALOGY_LINKS : "from (consumed / source)"
    LOTS ||--o{ LOT_GENEALOGY_LINKS : "to (produced / destination)"
    RECALLS ||--|{ RECALL_SUSPECTS : "starts from"
    LOTS ||--o{ RECALL_SUSPECTS : suspect
    RECALLS ||--o{ RECALL_LOTS : "affected-lot snapshot"
    LOTS ||--o{ RECALL_LOTS : affected
    NCRS ||--o| RECALL_LOTS : "RECALL NCR holds"
    RECALLS ||--o{ RECALL_SHIPMENTS : "shipment snapshot"
    DELIVERIES ||--o{ RECALL_SHIPMENTS : shipped
    RECALLS ||--o{ RECALL_CUSTOMERS : "notification per customer"
    PARTNERS ||--o{ RECALL_CUSTOMERS : customer
    DEFECT_CODES ||--o{ RECALLS : classifies
```

| Table / change | Purpose and rules |
|---|---|
| Genealogy indexes | `reservations(tenant_id, lot_id) WHERE status='ISSUED'`, `deliveries(tenant_id, lot_id)` and `(tenant_id, reference)`, `stock_transfer_lines(tenant_id, destination_lot_id)`, `customer_returns(tenant_id, lot_id)`, `rework_orders(tenant_id, input_lot_id)`, `rework_materials(tenant_id, lot_id)`, `supplier_returns(tenant_id, lot_id)`, `maintenance_part_movements(tenant_id, lot_id)`, `receipts(tenant_id, number)`. With the V5 `lots(tenant_id, source_type, source_id)`, `stock_transfer_lines(tenant_id, source_lot_id)` and `stock_ledger(tenant_id, lot_id, …)` indexes and the V12 `rework_lot_links` indexes, every link is an index lookup in both directions. |
| `lot_genealogy_links` (view) | One row per material-flow link between two lots: `tenant_id`, `from_lot_id` (consumed/source lot), `to_lot_id` (the lot it went into), `via` (`MANUFACTURING`: a reservation ISSUED to a manufacturing order → every output lot of that order; `TRANSFER`: a posted transfer line; `REWORK`: `rework_lot_links`; `CUSTOMER_RETURN`: the delivered lot → the quarantine lot of a return of that delivery), `via_id`. Every link points at a lot created by the linking event, so posted data is a DAG; `traceability.TraceService` walks it with recursive CTEs that keep one row per (lot, depth) and discard duplicates (`UNION`), so a walk is cycle-safe and bounded by lots × depth; it is depth-limited (1–30) and capped at 2,000 lots per direction. |
| `recalls` | `number` (`RCL-…`), `title`, `reason`, `severity` MINOR/MAJOR/CRITICAL, `scope` (`FORWARD`: the suspect lots and everything made from them; `FORWARD_AND_SIBLINGS`: also the lots the suspects were made from and every lot made from their origin lots — purchased, opening or found stock), `basis` (`LOTS`, or `SUPPLIER` with `supplier_id`, optional `item_id`, `received_from`/`received_to` Asia/Colombo dates — `CHECK`ed), `defect_code` (of the RECALL NCRs), `status` `OPEN` → `CONTAINED` → `CLOSED`, or `OPEN` → `CANCELLED`; `trace_depth`; snapshot counts `affected_lots`, `in_stock_lots`, `held_lots`, `shipments`, `customers`, `truncated`, `computed_at`; `created_by`, `contained_by/at`, `closed_by/at`, `close_note`, `override_reason`, `cancelled_by/at`, `cancel_reason` (`CHECK`s tie each to its status). `CHECK`: an override reason only on a CLOSED recall closed by someone other than `created_by`. Indexes `(tenant_id, created_at DESC, id DESC)` (keyset list) and `(tenant_id, status, created_at DESC)`. |
| `recall_suspects` | PK `(tenant_id, recall_id, lot_id)`: the chosen lots, or the lots received from the supplier in the date range. |
| `recall_lots` | Affected-lot snapshot (recomputed at open, refresh and containment): `lot_id`, `item_id`, `warehouse_id`, `relation` SUSPECT/DOWNSTREAM/SOURCE/SIBLING, `depth` (lot hops from the suspects, or from the origin lots for siblings), `quantity`/`reserved`/`value_amount`/`uom`/`lot_status` at the snapshot, and `containment` for lots in stock at containment — `HELD` (by this recall's RECALL NCR `ncr_id`), `ALREADY_HELD` (quarantined/rejected), `UNDER_NCR` (released but under an open NCR, `ncr_id` = that NCR) or `AWAITING_INSPECTION`. `UNIQUE (tenant_id, recall_id, lot_id)`. |
| `recall_shipments` | Every delivery of an affected lot: `delivery_id`, `sales_order_id`, `customer_id`, `lot_id`, `item_id`, `reference`, `quantity`, `returned` (at the snapshot), `delivered_at`. |
| `recall_customers` | PK `(tenant_id, recall_id, customer_id)`: `status` PENDING → NOTIFIED with `notified_on`, `contact`, `notes`, `notified_by`, `recorded_at` (`CHECK`: all set exactly when NOTIFIED). |

Triggers (plain `RAISE EXCEPTION`, HTTP 409 with the message): `recall_guard` (`protect_recall()`: recalls are never deleted; CLOSED/CANCELLED rows are immutable; a CONTAINED recall may only move to CLOSED with its closing fields — scope, basis, counts and containment fields are frozen), `recall_suspects_immutable`, `recall_lots_immutable`, `recall_shipments_immutable` (`protect_recall_snapshot()`: insert/update/delete only while the recall is OPEN) and `recall_customers_guard` (`protect_recall_customer()`: rows are added or removed only while OPEN; a NOTIFIED row never changes; nothing changes once the recall is CLOSED or CANCELLED).

Containment never writes `lots.status`: it raises a `source = 'RECALL'` NCR per released lot in stock through the public `quality.NcrService#raise` (same transaction, a nested idempotency key per recall and lot), and the V12 rule "an NCR on a released lot holds it" quarantines the lot. Closing requires every customer NOTIFIED and every `HELD` lot's NCR DISPOSITIONED or CLOSED (dispositions post through V12: scrap, rework, return to supplier, concession), unless overridden. V14 writes no stock ledger or journal rows.

## OEE and utilization (`V15__oee_utilization.sql`)

```mermaid
erDiagram
    MACHINES ||--o{ OEE_DAY_SNAPSHOTS : "closed days"
    OEE_DAY_SNAPSHOTS ||--o| OEE_DAY_SNAPSHOTS : "supersedes"
    USERS ||--o{ OEE_DAY_SNAPSHOTS : "closed by"
```

OEE is **computed, not stored**, from records that already exist: shift working time (`routing.CalendarService`), the
effective downtime view `machine_downtime` (V11), operation time logs and quantity reports (`mo_operation_time_logs`,
`mo_operation_reports`, the ideal cycle time `mo_operations.run_minutes_per_unit`, V10), production actuals of orders
without a routing (Phase 1, "untimed output") and, reported apart from the OEE, posted SCRAP dispositions and rework
orders of produced lots (V12). The method (precedence of planned stops, breakdowns, changeover, other stops, setup,
run and unrecorded idle; capping; statuses; roll-ups) is
[ADR-007 in ARCHITECTURE.md](../architecture/ARCHITECTURE.md#adr-007-oee-method-v15).

| Table / change | Purpose and rules |
|---|---|
| `oee_day_snapshots` | A closed business day (Asia/Colombo) of one work center: `machine_id`, `day`, `version` (1, 2, … per machine and day), `status` `CURRENT` / `SUPERSEDED`, `method` (calculation method version), `oee_status` ∈ `MEASURED`, `NOT_SCHEDULED`, `NO_DATA`, `UNTIMED`; the calendar it was computed with (`calendar_source` ASSIGNED/PLANT_DEFAULT/NONE, `calendar_code`); minutes `calendar`, `scheduled`, `planned_stop`, `planned` (planned production time), `run`, `setup` (setup + changeover), `breakdown`, `other_stop`, `unrecorded`, `net_run`, `fully_productive` (`numeric(12,4)`); `good_count`, `total_count`; ratios `availability`, `performance` (capped at 1), `quality`, `oee` (`numeric(9,6)`, 0..1, NULL = not measurable; only a MEASURED day can carry an OEE); `figures jsonb` = the complete read-model figures (working intervals, downtime by reason with event numbers, per-operation run/setup/counts, warnings, uncapped performance); `reason` (required, ≥ 5 characters, for versions after the first), `supersedes_id` (set exactly for versions after the first), `closed_by`, `closed_at`, `superseded_at` (set exactly when SUPERSEDED). Partial unique index: one CURRENT version per `(tenant, machine, day)`; indexes by day (current) and by machine/day/version. |
| `oee_snapshot_guard` (trigger) | `protect_oee_snapshot()`: snapshots are never deleted; SUPERSEDED rows are frozen; a CURRENT row may only become SUPERSEDED with `superseded_at` set and every other column unchanged (compared as `to_jsonb(row)` without those two). Raises plain exceptions (HTTP 409). |
| `production_actuals_tenant_created` (index) | `(tenant_id, created_at)` on `production_actuals` (`IF NOT EXISTS`): untimed output per day. |

Closing (`POST /api/performance/close`, PLANNER) is idempotent per work center and day: a CURRENT snapshot is left
unchanged; a recalculation (with a reason) supersedes it and inserts version n + 1, so the earlier figures stay
auditable. Days that are not closed are always computed live. The demo seed's backfilled history is execution data
only (see the backend README): dedicated orders `MO-DEMO-OEE-1..3` (CLOSED, no stock or cost postings) whose time logs
and reports carry the note "Demo OEE history (backfilled by the V15 demo seed)".

## Phase 2 integration (`V16__phase2_integration.sql`)

V16 adds no table. It makes the six Phase 2 features agree with each other:

| Table / change | Purpose and rules |
|---|---|
| `machine_status_changes.source` | `machine_status_changes_source_check` widened to `MAINTENANCE_ORDER`, `MANUAL`, `OPERATION`, `ORDER`. `OPERATION`: a routed operation started, resumed, paused or finished, or its order was put on hold; `ORDER`: an order without a routing (one implicit operation) started, resumed, was put on hold or posted its final output. `reference` = the order number, `reason` names the operation and event (e.g. *Op 10 Blow: run started*). Only real changes are recorded (IDLE → RUNNING when the first job starts, RUNNING → IDLE when the last one stops), so an idempotent retry or a second job on a busy work center adds nothing. Existing rows, `to_status` and the append-only trigger are unchanged. |
| `machines.status` (rule) | One rule for every producer: a work center is RUNNING while a routed operation or an order without a routing is in progress on it, otherwise IDLE; MAINTENANCE is owned by maintenance work orders and never changed by production. Before V16 orders without a routing did not change the status at all although they kept a work center RUNNING; now they drive it like an operation. |

## Two-step sign-in (`V17__mfa_credentials.sql`)

Phase 3 security. Authenticator-app codes (TOTP, RFC 6238) and one-time recovery codes; the session state of a sign-in (code still due, set-up in progress) lives in the HTTP session, not in the database.

```mermaid
erDiagram
    TENANTS ||--o{ MFA_RECOVERY_CODES : owns
    USERS ||--o{ MFA_RECOVERY_CODES : "recovers with"
```

| Table / change | Purpose and rules |
|---|---|
| `users` + `mfa_secret text`, `mfa_enabled_at timestamptz`, `mfa_last_step bigint` | `mfa_secret` is the authenticator secret encrypted with AES-256-GCM under the server's `MFA_ENCRYPTION_KEY` (`platform.MfaSecrets`; the user id is the associated data, so a value copied to another account does not decrypt), stored as `v1:` + base64(12-byte IV ‖ ciphertext and tag), never in clear text. `mfa_enabled_at` is set when the user confirms the set-up; two-step sign-in is on exactly when it is not NULL. `CHECK users_mfa_consistent ((mfa_secret IS NULL) = (mfa_enabled_at IS NULL))`. `mfa_last_step` is the last accepted 30-second time step: a code whose step is not later is refused, so each code works once. Turning it on or off and an administrator's reset increment the V8 `session_version` (other sessions end); turning it off and the reset set all three columns back to NULL. |
| `mfa_recovery_codes` | `id`, `tenant_id` → `tenants`, `user_id` → `users`, `code_hash` (hex SHA-256 of the code without its hyphen, lower case), `created_at`, `used_at`. `UNIQUE (user_id, code_hash)`; partial index `mfa_recovery_codes_user (tenant_id, user_id) WHERE used_at IS NULL` for the unused codes. Ten rows per user when two-step sign-in is turned on or the codes are replaced (the previous rows are deleted); a code is spent by setting `used_at` (an `UPDATE … WHERE used_at IS NULL` that must touch one row). Rows are deleted when the user turns it off or an administrator resets it. |

No `/api/state` key and no demo seed were added; the demo workspace starts with two-step sign-in off for every persona. Losing or changing `MFA_ENCRYPTION_KEY` makes every stored `mfa_secret` unreadable (there is no key rotation): the code step of those users fails until an administrator resets their two-step sign-in (`POST /admin/users/{id}/reset-mfa`), and if no administrator can then sign in, clearing the three `users` columns and the user's `mfa_recovery_codes` rows needs direct database access.

## General ledger (`V24__general_ledger.sql`)

Phase 4 finance core, built on the `phase4` branch (merged into `main` after V23). A chart of accounts per tenant, posting
dates and sources on journal entries, manual journals with independent approval, reversals, and the `FINANCE` role.
Money still moves only through balanced journal entries; the new constraints make every line name an active, postable
account of the tenant's chart.

```mermaid
erDiagram
    TENANTS ||--o{ GL_ACCOUNTS : "chart of"
    GL_ACCOUNTS ||--o{ GL_ACCOUNTS : "header of"
    GL_ACCOUNTS ||--o{ JOURNAL_LINES : "posted to (code)"
    JOURNAL_ENTRIES ||--o{ JOURNAL_LINES : contains
    JOURNAL_ENTRIES ||--o| JOURNAL_ENTRIES : "reversed by"
    MANUAL_JOURNALS ||--o{ MANUAL_JOURNAL_LINES : contains
    GL_ACCOUNTS ||--o{ MANUAL_JOURNAL_LINES : "names (code)"
    MANUAL_JOURNALS |o--o| JOURNAL_ENTRIES : "posts / is reversed by"

## Taxes (`V25__taxes.sql`)

Phase 4 finance core. Tax codes with stacked components and effective-dated rates, tenant settings, partner and item tax defaults, and the tax register written by the later invoicing features (V26 receivables, V27 payables). V25 itself posts no tax: the register stays empty and the order drawers only show estimates. Account codes (`OUTPUT_TAX`, `INPUT_TAX`) are plain text; the general ledger's chart (V24) is linked by the finance integration. Calculation and rounding: [ARCHITECTURE.md, ADR-009](../architecture/ARCHITECTURE.md#adr-009-tax-calculation-rounding-and-effective-dated-rates-v25).

```mermaid
erDiagram
    TAX_CODES ||--o{ TAX_COMPONENTS : "stacks"
    TAX_COMPONENTS ||--o{ TAX_RATE_VERSIONS : "rate history"
    TAX_SETTINGS }o--o| TAX_CODES : "defaults"
    PARTNERS }o--o| TAX_CODES : "default codes"
    ITEMS }o--o| TAX_CODES : "default codes"
    TAX_LINES }o--|| TAX_CODES : "taxed by"
    TAX_LINES }o--o| TAX_COMPONENTS : "component"
    TAX_LINES }o--o| TAX_RATE_VERSIONS : "rate used"
    TAX_LINES }o--o| PARTNERS : "partner"
```

| Table / change | Purpose and rules |
|---|---|
| `users.role` | `users_role_check` adds `FINANCE` (the accountant). |
| `approval_policies` | `document_type` adds `MANUAL_JOURNAL`; `approver_roles` may name `FINANCE`. Without a row the built-in default applies: approval required for every manual journal, approvers FINANCE (and ADMIN). The service allows only FINANCE as a named approver of manual journals and never FINANCE for the operational documents. |
| `gl_accounts` | `id`, `tenant_id`, `code` (the posting key, `UNIQUE (tenant_id, code)`), `name` (1–120), `type` (`ASSET`, `LIABILITY`, `EQUITY`, `INCOME`, `EXPENSE`), `contra`, `normal_balance` (generated: `DEBIT` for assets and expenses, `CREDIT` for the others, the other side for a contra account), `parent_id` (composite FK to a header account of the tenant), `postable` (false = header account), `active`, `system`, `needs_review`, `description`, `created_by/at`, `updated_by/at`. `CHECK (NOT system OR (active AND postable))`. Trigger `gl_account_guard`: never deleted; system accounts keep code, type and contra (name editable); a parent is a header of the same type and never one of the account's sub-accounts (recursive check, no cycles); an account with sub-accounts stays a header and keeps its type. Trigger `tenant_chart_of_accounts` (`AFTER INSERT ON tenants`) seeds the standard chart (`seed_chart_of_accounts`). |
| standard chart | Headers `ASSETS` (› `INVENTORIES`), `LIABILITIES` (› `COST_CLEARING`), `EQUITY`, `INCOME`, `EXPENSES`; system accounts for every code the posting code uses — `RAW_INVENTORY`, `WIP`, `REWORK_WIP`, `FG_INVENTORY`, `ACCOUNTS_RECEIVABLE` (asset), `ACCOUNTS_PAYABLE`, `GRNI`, `CONVERSION_CLEARING`, `MAINTENANCE_LABOUR_CLEARING` (liability), `OPENING_EQUITY` (equity), `SALES_REVENUE` (income), `COST_OF_GOODS_SOLD`, `SCRAP_EXPENSE`, `QUALITY_LOSS`, `INVENTORY_ADJUSTMENT`, `PURCHASE_PRICE_VARIANCE`, `MAINTENANCE_EXPENSE` (expense) — and the codes reserved for later Phase 4 features, also system: `BANK`, `CASH`, `INPUT_TAX`, `SUPPLIER_ADVANCES` (asset), `OUTPUT_TAX`, `CUSTOMER_ADVANCES` (liability), `RETAINED_EARNINGS` (equity), `SALES_RETURNS` (income, contra), `ROUNDING` (expense). The two clearing accounts are balance-sheet clearing accounts (credit balance, cleared when the actual labour or overhead is booked). |
| existing data | Every tenant that existed before V24 gets the standard chart. Any other distinct `journal_lines.account` of a tenant becomes a postable account with `needs_review = true`, its type chosen conservatively from its net balance: debit → `EXPENSE` (never an asset), credit or zero → `LIABILITY` (never income); nothing is reclassified automatically. Saving the account on the Accounting page clears the flag. |
| `journal_entries` + `posting_date date NOT NULL`, `source text`, `reverses_entry_id text` | `posting_date` is the accounting date (Asia/Colombo calendar day): backfilled from `created_at` in Asia/Colombo (the immutability trigger is suspended for that one statement inside the migration), defaulting to today's Asia/Colombo date for system postings. `source` ∈ `SYSTEM` (posting code), `MANUAL` (an approved manual journal), `REVERSAL`; `CHECK journal_entries_reversal_link ((source = 'REVERSAL') = (reverses_entry_id IS NOT NULL))`; `reverses_entry_id` is a composite FK to the reversed entry and the unique partial index `journal_entries_reversed_once` allows one reversal per entry. Trigger `journal_entries_open_period`: no entry dated on or before the end of a closed period. Indexes `(tenant_id, posting_date, created_at, id)` (ledgers, trial balance) and `(tenant_id, source, created_at DESC)`. `journal_history_immutable` (V1) still refuses every update and delete. |
| `journal_lines` + `memo text` | Composite FK `journal_lines_account_fk (tenant_id, account) → gl_accounts(tenant_id, code)`, `DEFERRABLE INITIALLY DEFERRED` (checked at commit); trigger `journal_lines_account_guard` refuses header and inactive accounts immediately. The V1 balance check is re-created as the constraint trigger `"JOURNAL_MUST_BALANCE"` (same function and timing) so that it fires before the deferred foreign key. Index `(tenant_id, account, entry_id)`. |
| `manual_journals` | `id`, `tenant_id`, `number` (`JV-YYYY-XXXXXX`, unique per tenant), `status` (`DRAFT`, `SUBMITTED`, `POSTED`, `REVERSED`, `CANCELLED`), `posting_date`, `narration` (1–400), `total_debit`, `total_credit`, `line_count`, `created_by/at`, `updated_by/at` (last draft editor), `submitted_by/at`, `approval_required`, `approval_threshold` (the policy decision at submission), `approved_by/at` (NULL when auto-approved by policy), `posted_at`, `entry_id` (FK to the posted entry), `returned_by/at/return_reason`, `cancelled_by/at/cancel_reason`, `reversal_entry_id`, `reversed_by/at/reversal_reason`. `CHECK`s: an entry exactly when POSTED or REVERSED, a reversal exactly when REVERSED, debits equal credits once posted, and `approved_by` never the creator, last editor or submitter. Trigger `manual_journal_guard`: never deleted; POSTED only → REVERSED with everything else frozen; CANCELLED and REVERSED immutable. Indexes `(tenant_id, created_at DESC, id DESC)` and `(tenant_id, status, created_at DESC)`. |
| `manual_journal_lines` | `id`, `tenant_id`, `journal_id` (composite FK), `line_no` (unique per journal), `account` (composite FK to `gl_accounts(tenant_id, code)`), `debit`, `credit` (`CHECK ((debit = 0) <> (credit = 0))`, both ≥ 0; the API accepts two decimals), `memo` (≤ 200). Trigger `manual_journal_lines_guard`: lines change only while the journal is a DRAFT. |

Posting rules enforced by the service on submission and again on approval: at least two lines, debits equal to credits to
the cent, active postable accounts, a posting date outside closed periods. Reversal (`accounting.ReversalService`):
any SYSTEM or MANUAL entry, once, never a REVERSAL; same lines with debit and credit swapped, the original reference, a
posting date in an open period on or after the original (default today); reversing a manual journal's entry marks the
journal REVERSED. Reversing a system posting corrects the ledger only — stock balances, documents and subledgers are not
changed.

Read by later Phase 4 features: `gl_accounts` (code, type, normal_balance, parent_id, postable, active, system), the
system and reserved codes above, `journal_entries.posting_date` / `source` / `reverses_entry_id`, and the
`Store.journal(actor, reference, description, debit, credit, amount, postingDate)` and multi-line
`Store.journal(actor, reference, description, postingDate, source, reversesEntryId, lines)` overloads. A new posting
code is added to every tenant's chart (and to `seed_chart_of_accounts`) by that feature's migration as a system account.
The `accounting` `/api/state` key (order 3400) carries the attention counts; the Accounting page reads
`GET /api/accounting/**`.
| `tax_codes` | `code` (`^[A-Z0-9][A-Z0-9_-]{0,19}$`, unique per tenant), `name`, `applies_to` SALES/PURCHASES/BOTH, `kind` STANDARD (taxed by its components), ZERO_RATED (0 %, base reported as zero-rated) or EXEMPT (outside the tax, base reported separately), `output_account_code` (default `OUTPUT_TAX`) and `input_account_code` (default `INPUT_TAX`), `active`, `template_regime`/`template_code` (set when a country template created it), `edited_at` (set by every administrator change to the code, its components or rates: re-applying the template then keeps it), `created_by`. Trigger `tax_code_guard`: codes are never deleted; `code` and `kind` cannot change once a tax line uses the code. |
| `tax_components` | `tax_code_id` → `tax_codes`, `seq` 1–9 (unique per code: calculation order), `name`, `compound` (charged on the base plus the earlier components' tax; `CHECK (seq > 1 OR NOT compound)`). Trigger `tax_component_guard`: a component with recorded tax keeps its `seq`, `compound` flag and code and is never deleted. |
| `tax_rate_versions` | `component_id` → `tax_components`, `effective_from` (unique per component), `rate numeric(9,4)` 0–100, `note`, `created_by`. A version applies from its date until the day before the next version; the view **`tax_rate_periods`** adds that derived `effective_to` (`lead(effective_from) - 1`, NULL = open-ended). Trigger `tax_rate_version_guard`: a version used by a tax line cannot be updated or deleted (*"This rate version is used by recorded tax lines and cannot be changed"*), and no version may be inserted or moved to start on or before the latest `document_date` already taxed on its component (it would change the rate that applied). |
| `tax_settings` | One row per tenant (absent = defaults): `prices_include_tax` (false), `rounding` PER_LINE/PER_DOCUMENT (PER_LINE), `regime` (the applied template, e.g. `LK`), `default_sales_code_id`, `default_purchase_code_id`, `exempt_code_id` (all → `tax_codes`, composite FKs), `updated_by`, `updated_at`. |
| `partners` + `tax_registered boolean NOT NULL DEFAULT false`, `tax_exemption_reference`, `tax_exemption_valid_until date`, `sales_tax_code_id`, `purchase_tax_code_id` | Registration (the existing V3 `tax_id` stays the VAT number), an exemption certificate (`CHECK partners_tax_exemption_check`: reference and valid-until together), default codes (composite FKs to `tax_codes`). Additive: existing partner commands, imports and triggers are unchanged; `GET /partners` rows carry the columns. |
| `items` + `sales_tax_code_id`, `purchase_tax_code_id` | Default codes (composite FKs). The FKs point from `items` to `tax_codes`, so `item_is_referenced()` and the item identity guard are unaffected. |
| `tax_lines` | The tax register, posted history (`tax_lines_immutable` → `reject_history_mutation()`). One row per document line and component (`component_seq` = the component's `seq`), or one row without a component (`component_seq` 0) for a zero-rated or exempt line: `source_type` (`^[A-Z][A-Z_]{1,39}$`, e.g. `CUSTOMER_INVOICE`), `source_id`, `source_number`, `line_no`, `tax_code_id`, `kind` (copied at posting), `component_id`, `rate_version_id`, `rate`, `account_code` (the code's account for the direction), `base`, `tax` (signed: credit notes are negative), `direction` OUTPUT/INPUT, `posting_date`, `document_date` (the date the rates were chosen by), `partner_id` → `partners`, `created_by`. `UNIQUE (tenant_id, source_type, source_id, line_no, component_seq)`; `CHECK`s: STANDARD ⇔ a component, component ⇔ rate version, zero-rated/exempt rows carry no tax. Indexes on `(tenant_id, posting_date, id)` (register paging), code, rate version and component. Written only by `tax.TaxService#record` inside the posting command's transaction. |

Reports read `tax_lines` by `posting_date`: the VAT return sums the base of each line once (its first component, or its single zero-rated/exempt row) and the tax of every component, per code and direction, and splits bases into standard, zero-rated and exempt. Country templates (`tax.TaxRegime`, first `SriLankaTaxRegime`: `VAT-STD` with 15 % from 2016-11-01, 8 % from 2019-12-01, 12 % from 2022-06-01, 15 % from 2022-09-01, 18 % from 2024-01-01; `VAT-ZERO`; `VAT-EXEMPT`) live in code, not in the database; applying one writes ordinary rows. No `/api/state` key was added (range 3500–3599 unused). The demo seed (`tax.TaxDemoSeed`) applies the Sri Lanka template to the demo tenant, sets default codes on FG-001/FG-002/FG-003 (sales) and RM-001/RM-002/PK-001 (purchases), registers most partners and gives Lanka Fresh Dairy an exemption certificate valid to the end of next year; it writes no tax lines.

## Receivables (`V26__receivables.sql`)

Phase 4 customer side of the ledger: customer invoices built from delivered, not yet invoiced delivery lines plus
non-stock charge lines, credit notes against posted invoices, cash receipts with allocation history, and the
`customer_open_balance` function used by statements, ageing, the partner directory and the sales credit-limit warning.
The dispatch and customer-return postings of the sales feature (V3) are unchanged: each delivery already put its net into
`ACCOUNTS_RECEIVABLE`/`SALES_REVENUE`, so an invoice posts only its tax, its charges and the difference between the
invoiced and the dispatched net. No ledger account is added (`BANK`, `CASH`, `OUTPUT_TAX`, `SALES_RETURNS` and
`CUSTOMER_ADVANCES` were reserved by V24), so the migration adds no chart seed function or tenant trigger. Tax is
recorded in `tax_lines` (V25) with source types `CUSTOMER_INVOICE` and `CUSTOMER_CREDIT_NOTE` (negative).

```mermaid
erDiagram
    PARTNERS ||--o{ CUSTOMER_INVOICES : "billed"
    CUSTOMER_INVOICES ||--|{ CUSTOMER_INVOICE_LINES : "lines"
    CUSTOMER_INVOICE_LINES }o--o| DELIVERIES : "invoices once"
    CUSTOMER_INVOICE_LINES }o--o| SALES_ORDER_LINES : "price from"
    CUSTOMER_INVOICE_LINES }o--o| GL_ACCOUNTS : "charge income"
    CUSTOMER_INVOICES ||--o{ CUSTOMER_CREDIT_NOTES : "credited by"
    CUSTOMER_CREDIT_NOTES ||--|{ CUSTOMER_CREDIT_NOTE_LINES : "lines"
    CUSTOMER_CREDIT_NOTE_LINES }o--|| CUSTOMER_INVOICE_LINES : "credits"
    CUSTOMER_CREDIT_NOTES }o--o| CUSTOMER_RETURNS : "credits once"
    PARTNERS ||--o{ CUSTOMER_RECEIPTS : "pays"
    CUSTOMER_RECEIPTS ||--o{ CUSTOMER_RECEIPT_ALLOCATIONS : "allocated"
    CUSTOMER_RECEIPT_ALLOCATIONS }o--|| CUSTOMER_INVOICES : "settles"
    CUSTOMER_INVOICES }o--o| JOURNAL_ENTRIES : "posted"
    CUSTOMER_CREDIT_NOTES }o--o| JOURNAL_ENTRIES : "posted"
    CUSTOMER_RECEIPTS }o--o| JOURNAL_ENTRIES : "posted / reversed"
```

| Table / object | Purpose and rules |
|---|---|
| `customer_invoices` | `number` (`INV-YYYY-XXXXXX`, unique per tenant), `customer_id` (composite FK to `partners`), `status` `DRAFT` → `POSTED` → `PARTLY_PAID` → `PAID`, or `CREDITED` (closed by credit notes), or `CANCELLED` (drafts only); `invoice_date`, `due_date` (`CHECK due_date >= invoice_date`), `customer_reference` (≤ 80), `notes` (≤ 1000), `prices_include_tax`, `line_count`; `net_amount`, `tax_amount`, `gross_amount`; `delivered_net` (the net already in receivables from dispatch, less returns netted before posting), `revenue_adjustment` (invoiced net of the delivery lines minus `delivered_net`, signed, posted to `SALES_REVENUE`), `charges_net`; `credited_amount`, `paid_amount` and the generated `open_amount = gross − credited − paid`; `created_by/at`, `updated_by/at`, `posted_by/at`, `entry_id` (composite FK to `journal_entries`), `cancelled_by/at`, `cancel_reason`. `CHECK`s: `credited + paid <= gross`, posted statuses ⇔ `posted_at`, `CANCELLED` ⇔ `cancelled_at`, a draft has no credit or payment. Trigger `customer_invoice_guard` (`protect_customer_invoice()`): never deleted; cancelled invoices frozen; once posted the invoice never returns to DRAFT or becomes CANCELLED and keeps its customer, dates, reference, notes, amounts, line count, posting and entry (only `credited_amount`, `paid_amount`, the derived status and `updated_*` change). Indexes `(tenant_id, created_at DESC, id DESC)`, `(tenant_id, status, due_date)`, `(tenant_id, customer_id, invoice_date)`. |
| `customer_invoice_lines` | `invoice_id`, `line_no` (unique per invoice), `kind` `DELIVERY` (one delivery: its delivered quantity less returns, at the sales order line's unit, factor, price and discount unless changed) or `CHARGE` (non-stock: freight, services), `delivery_id`, `sales_order_id`/`sales_order_line_id` (composite FK to `sales_order_lines`), `item_id`, `description` (1–200), `quantity` (> 0), `unit`, `factor`, `unit_price` (≥ 0, per entered unit), `discount_pct` (0–100), `amount` (= quantity ÷ factor × price × (1 − discount), to the cent), `net_amount`, `tax_amount`, `gross_amount`, `tax_code_id` (chosen; null = resolved) and `applied_tax_code_id`, `income_account` (charges: composite FK to `gl_accounts(tenant_id, code)`), `delivered_net` (delivery lines only), `netted_returns text[]` (returns deducted when saved/posted), `cancelled` (set when the draft is cancelled). `CHECK`s tie `kind` to `delivery_id`/`sales_order_line_id` (DELIVERY) and `income_account` (CHARGE). Partial unique index **`customer_invoice_lines_delivery_once`** `(tenant_id, delivery_id) WHERE delivery_id IS NOT NULL AND NOT cancelled`: a delivery is on at most one draft or posted invoice. Trigger `customer_invoice_lines_guard` (`protect_customer_invoice_line()`): lines never move to another invoice and change only while their invoice is a DRAFT. |
| `customer_credit_notes` | `number` (`CN-YYYY-XXXXXX`), `invoice_id`, `customer_id`, `kind` `ALLOWANCE` or `RETURN` (`CHECK (kind = 'RETURN') = (return_id IS NOT NULL)`), `return_id` (composite FK to `customer_returns`), `credit_date`, `reason` (5–400), `net_amount`, `tax_amount`, `gross_amount` (> 0, `= net + tax`), `revenue_amount` (allowance: to `SALES_RETURNS`/income; return: the invoiced minus the returned net to `SALES_REVENUE`), `ar_amount` (credited to receivables), `entry_id`, `created_by/at`. Posted history (`customer_credit_notes_immutable` → `reject_history_mutation()`). Partial unique index **`customer_credit_notes_return_once`**: a customer return is credited at most once. |
| `customer_credit_note_lines` | `credit_note_id`, `line_no`, `invoice_line_id` (composite FK), `description`, `quantity` (returns), `net_amount`, `tax_amount`, `gross_amount`, `tax_code_id`, `account` (the account debited for the net). Immutable (`customer_credit_note_lines_immutable`). |
| `customer_receipts` | `number` (`RCT-YYYY-XXXXXX`), `customer_id`, `receipt_date`, `amount` (> 0), `method` (`BANK_TRANSFER`, `CHEQUE`, `CASH`, `CARD`, `OTHER`), `settlement_account` (composite FK to `gl_accounts`; the service allows active postable ASSET accounts other than receivables), `reference` (≤ 80), `notes` (≤ 400), `status` `POSTED` or `REVERSED`, `allocated_amount` (0 … amount), generated `unallocated_amount` (0 once reversed), `entry_id`, `created_by/at`, `reversed_on`, `reversal_reason`, `reversed_by/at`, `reversal_entry_id`. `CHECK`s: REVERSED ⇔ `reversed_on`, a reversed receipt has no allocation left and a reason, `reversed_on >= receipt_date`. Trigger `customer_receipt_guard` (`protect_customer_receipt()`): never deleted; a POSTED receipt changes only its allocated amount or becomes REVERSED; REVERSED receipts frozen. Indexes `(tenant_id, created_at DESC, id DESC)`, `(tenant_id, customer_id, receipt_date)`. |
| `customer_receipt_allocations` | Append-only allocation history (`customer_receipt_allocations_immutable`): `receipt_id`, `invoice_id`, `kind` `RECEIPT` (with the receipt), `ADVANCE` (the advance applied later, its own entry) or `REVERSAL` (negative rows of a reversed receipt; `CHECK (kind = 'REVERSAL') = (amount < 0)`), `amount` (≠ 0), `allocated_on`, `entry_id`, `created_by/at`. An invoice's paid amount as of a date is the sum of its rows dated on or before it (ageing and statements as of past dates). Indexes by invoice and by receipt with `allocated_on`. |
| `customer_open_balance(tenant, customer)` | `STABLE` SQL function: dispatch revenue less return credits (what the sales feature put in receivables) + what posted invoices added (`gross_amount − delivered_net`) − credit notes (`ar_amount`) − every receipt that is not reversed. It equals invoices − credit notes − receipts + delivered-not-invoiced net − returns awaiting a credit note, and without receivables documents it is the V3 figure. Read by `SalesService` (credit-limit warning), `SalesQuery` (order drawer), `PartnerQuery` (`open_balance`) and the receivables read model. |

Postings (through `Store.journal`, source `SYSTEM`, dated on the document date, reference = the document number):
invoice Dr `ACCOUNTS_RECEIVABLE` (gross − `delivered_net`) / Cr output tax per code, charge income accounts and
`SALES_REVENUE` (`revenue_adjustment`, a debit when negative); allowance credit note Dr `SALES_RETURNS` (or the charge's
income account) and output tax / Cr `ACCOUNTS_RECEIVABLE`; return credit note Dr output tax and `SALES_REVENUE` (the
invoiced minus the returned net) / Cr `ACCOUNTS_RECEIVABLE`; receipt Dr the settlement account / Cr
`ACCOUNTS_RECEIVABLE` (allocated) and `CUSTOMER_ADVANCES` (rest); advance applied Dr `CUSTOMER_ADVANCES` / Cr
`ACCOUNTS_RECEIVABLE`; reversal mirrors the receipt's entry on the reversal date. Statements use the document basis
(posted invoices − credit notes − receipts + reversed receipts); the reconciliation adds the delivered-not-invoiced net
and subtracts returns awaiting a credit note; summed over all customers this ledger basis equals
`ACCOUNTS_RECEIVABLE − CUSTOMER_ADVANCES` as of the same date (`receivables.StatementAndAgeingTest`). The `receivables` `/api/state` key (order 3600, ADMIN,
FINANCE and SALES) carries the attention counts; the Receivables page reads `GET /api/receivables/**`. The demo seed
(`receivables.ReceivablesDemoSeed`, `ORDER + 260`) invoices existing demo deliveries (paid with an advance left, partly
paid after an allowance, overdue 1–30 and 31–60 days, a draft) and leaves the other deliveries ready to invoice.

## Payables (`V27__payables.sql`)

The accounts-payable subledger: supplier invoices credit the supplier, debit notes and payment allocations debit it, and
`payable_allocations` records exactly what settled each invoice. An invoice's open amount is `total_amount` less the sum
of its allocations. Every money movement still posts through balanced journal entries on accounts that V24 already
seeds (`ACCOUNTS_PAYABLE`, `INPUT_TAX`, `SUPPLIER_ADVANCES`, `BANK`, `CASH`, `GRNI`, `PURCHASE_PRICE_VARIANCE` and the
expense accounts), so the migration adds no posting code, does not touch `seed_chart_of_accounts` and needs no chart
trigger.

```mermaid
erDiagram
    PARTNERS ||--o{ SUPPLIER_INVOICES : "supplier"
    PURCHASE_ORDERS |o--o{ SUPPLIER_INVOICES : "matched (kind PURCHASE_ORDER)"
    SUPPLIER_INVOICES ||--o{ SUPPLIER_INVOICE_LINES : "order lines"
    SUPPLIER_INVOICES ||--o{ SUPPLIER_INVOICE_EXPENSE_LINES : "expense lines"
    SUPPLIER_INVOICES |o--o{ SUPPLIER_DEBIT_NOTES : "allowance against"
    SUPPLIER_RETURNS |o--o| SUPPLIER_DEBIT_NOTES : "return note"
    PAYMENT_RUNS |o--o{ SUPPLIER_PAYMENTS : "created"
    SUPPLIER_PAYMENTS ||--o{ SUPPLIER_PAYMENT_LINES : "planned allocation"
    SUPPLIER_PAYMENT_LINES }o--|| SUPPLIER_INVOICES : "pays"
    SUPPLIER_INVOICES ||--o{ PAYABLE_ALLOCATIONS : "settled by"
    SUPPLIER_PAYMENTS |o--o{ PAYABLE_ALLOCATIONS : "payment or advance"
    SUPPLIER_DEBIT_NOTES |o--o{ PAYABLE_ALLOCATIONS : "debit note"
    PAYABLE_ALLOCATIONS |o--o| PAYABLE_ALLOCATIONS : "reverses"
    GL_ACCOUNTS ||--o{ SUPPLIER_INVOICE_EXPENSE_LINES : "expense account"
    TAX_CODES |o--o{ SUPPLIER_INVOICE_LINES : "tax code"
```

| Table / change | Purpose and rules |
|---|---|
| `approval_policies` | `document_type` adds `SUPPLIER_PAYMENT` (appended to whatever the constraint allows when the migration runs). Without a row the default applies: approval required for every payment, approvers FINANCE (ADMIN always). |
| `supplier_invoices` + `kind` (`PURCHASE_ORDER`/`EXPENSE`), `due_date`, `tax_amount`, `non_recoverable_tax`, `expense_account`, `posting_date`, `total_amount` (generated: `amount + tax_amount`) | `purchase_order_id` becomes nullable. Shape check: a PURCHASE_ORDER invoice has an order, no expense account and status MATCHED/VARIANCE; an EXPENSE invoice has no order, an expense account (FK to `gl_accounts`), status `POSTED` and `matched_amount = amount`. `due_date >= invoice_date`; `0 <= non_recoverable_tax <= tax_amount`. Existing invoices are backfilled with `due_date = invoice_date + payment_days` and the posting date of their creation day (the immutability trigger is suspended for exactly that update). Indexes per supplier and due date. |
| `supplier_invoice_lines` + `entered_quantity`, `entered_unit`, `entered_unit_price`, `factor`, `tax_code_id`, `tax_amount` | What was entered in the purchase-order line's unit (`quantity`/`unit_price` stay base units as in V6); the four `entered_*`/`factor` columns are all set or all NULL (NULL = entered in the base unit); FKs to `units` and `tax_codes`. |
| `supplier_invoice_expense_lines` | Lines of an EXPENSE invoice: `line_no`, `description` (1–200), `account` (FK to `gl_accounts`), `amount > 0` (net), `tax_code_id`, `tax_amount`. Immutable. |
| `supplier_debit_notes` | `number` (unique per tenant), `kind` `ALLOWANCE` (needs `invoice_id`) or `RETURN` (needs `supplier_return_id`, unique), `note_date`, `supplier_reference`, `reason`, `account` (credited cost account), `net_amount`, `tax_amount`, `non_recoverable_tax`, `total_amount` (generated). Immutable. Supplier returns posted before V27 that settled an invoiced part become RETURN notes without tax (open credits until applied). |
| `payment_runs` | `number` (`PR-…`), `due_by`, `payment_date`, `method`, `settlement_account`, optional `supplier_id`, `min_amount`/`max_amount`, `notes`, `payment_count`, `total`, `created_by`. Immutable record of what the run created. |
| `supplier_payments` | `number` (`PAY-…`), `supplier_id`, `payment_date`, `amount > 0`, `method` (BANK_TRANSFER, CHEQUE, CASH, CARD, OTHER), `settlement_account` (FK to `gl_accounts`), `reference`, `notes`, `status` (DRAFT, SUBMITTED, POSTED, REVERSED, CANCELLED), `run_id`, people and times of each step (`updated_by`, `submitted_by`, `approved_by`, `returned_*`, `cancelled_*`, `reversed_*`), the policy evaluated at submission (`approval_required`, `approval_threshold`), `entry_id`, `applied_amount` + `advance_amount` (= amount when posted), `reversal_date`, `reversal_reason`, `reversal_entry_id`, `reversal_ap_amount`, `reversal_advance_amount`. Trigger `supplier_payment_guard`: never deleted; identity fixed; CANCELLED and REVERSED rows immutable; a POSTED row may only become REVERSED without changing what was posted. A CHECK keeps the approver different from the creator, last editor and submitter. |
| `supplier_payment_lines` | The planned allocation of a payment: `invoice_id` once per payment, `amount > 0`. Trigger `supplier_payment_lines_guard`: inserted, changed or deleted only while the payment is a DRAFT. |
| `payable_allocations` | Posted settlement history: `source_type` `PAYMENT` (a payment's allocation when it posted), `ADVANCE` (an advance applied later, with its entry) or `DEBIT_NOTE`; `supplier_id`, `invoice_id`, `payment_id`/`debit_note_id` matching the source type, `amount <> 0`, `allocation_date`, `entry_id`; a negative row reverses exactly one earlier row (`reverses_allocation_id`, unique). Immutable. Trigger `payable_allocation_guard` (after insert): the allocation belongs to the invoice's supplier; an invoice is never settled beyond its total nor below zero; a payment never allocates beyond its amount and a debit note never beyond its total. |

Open amounts as of a date use `allocation_date` (statements and ageing), so a payment reversed later still settled the
invoice on earlier dates. Input tax of supplier documents is recorded in `tax_lines` with `source_type`
`SUPPLIER_INVOICE` or `SUPPLIER_DEBIT_NOTE` only when it is recoverable (a tax-registered supplier); tax that cannot be
claimed is added to the cost and kept on the invoice as `non_recoverable_tax`. The `payables` `/api/state` key (order
3700) carries the attention counts; the Payables page reads `GET /api/payables/**`.

## Financial statements and period close (`V28__financial_statements_period_close.sql`)

Statements read tenant-scoped journal lines by posting date. Profit and loss groups expense accounts
`COST_OF_GOODS_SOLD`, `SCRAP_EXPENSE`, `QUALITY_LOSS`, `INVENTORY_ADJUSTMENT`, `PURCHASE_PRICE_VARIANCE`
and accounts below an optional `COST_OF_SALES` header as cost of sales. Other expenses go to operating
expenses. The balance sheet computes cumulative current earnings as income less expenses, alongside
recorded equity. The cash book uses the account ledger, including its posting order and running balance.

`period_close_tasks` holds tenant templates and required flags. Seeded defaults apply to existing and new tenants.
Templates are retired through their active flag. `period_close_signoffs` stores one tenant/period/task row with
the task label and required flag at sign-off, completion, note and actor/timestamps. The database guards
sign-off writes for closed periods. Each checklist close writes an immutable `period_closings` snapshot
of checks, counts, note and actor in the same transaction as the period close. This migration adds no
journal entries or accounts. The existing period guard continues to enforce posting-date boundaries.


## Finance integration (`V29__finance_integration.sql`)

Each `tax_codes` account mapping has a foreign key from `(tenant_id, <direction>_account_code)` to
`gl_accounts(tenant_id, code)`. New or changed mappings and reactivated codes also require active posting accounts
through the tax command. Finance and administrators can correct a mapping using **Accounting → Taxes → Tax codes**.

The migration validates each constraint immediately when every existing mapping for that direction resolves. Where a
legacy mapping still points to a missing account, the constraint starts as `NOT VALID` and still checks new references.
The migration preserves the selected account and immutable `tax_lines` snapshots. After correcting the affected
mappings, a database operator can run `ALTER TABLE tax_codes VALIDATE CONSTRAINT tax_codes_output_account_fk` or
`ALTER TABLE tax_codes VALIDATE CONSTRAINT tax_codes_input_account_fk` for the direction that needed repair.

## Phase 5 analytics and forecasting

V30 adds tenant/time indexes on `deliveries(tenant_id, created_at)` and
`inspections(tenant_id, inspected_at)`. The latter includes rows with a decision timestamp.
Analytics uses source timestamps in the Asia/Colombo business timezone.

V31 computes forecasts and validation from existing delivery quantities. The lot-to-item join
shares the delivery's tenant. V32 stores a browser language preference. Neither feature needs a
schema migration or a new state section.


## Local work-center observations (V33)

`telemetry_observations` stores the administrator-imported source, event ID, observed UTC timestamp,
state, received timestamp and importer. Both machine and importer references include the tenant.
The unique key is `(tenant_id, source, event_id)`. The table is append-only and has an index on
tenant, received timestamp and ID for stable newest-first paging. Operational status transitions
and performance measures use the existing ERP event tables.

V34 adds `telemetry_observations_machine_recent` on `(tenant_id, machine_id, received_at DESC, id
DESC)`, so one work center's history pages newest-first without scanning other work centers'
observations. The migration adds no table or column.

## Licensing (`V36__licensing.sql`)

Phase 3 licensing (planned as V19). The tables only describe the licence; licensing never deletes, hides or encrypts business data. Read-only mode is a request interceptor (`licensing.LicenceEnforcement`), the user limit a trigger on `users`.

```mermaid
erDiagram
    TENANTS ||--o{ LICENCES : "is licensed by"
    FACTORIES ||--o{ LICENCES : "is the licensed site of"
    TENANTS ||--|| LICENCE_STATUS : "has state"
    TENANTS ||--o{ LICENCE_REVOCATIONS : "receives"
```

| Table | Purpose and rules |
|---|---|
| `licence_installation` | One row per database (`singleton` boolean primary key): the random `installation_id` (UUID text) generated by the migration, `created_at`. Never changes or disappears (`licence_installation_immutable`); it travels with backups, so a restore onto replacement hardware keeps its licence. A licence may bind to it. |
| `licences` | Every installed licence file: `id`, `tenant_id`, `licence_id`, the signed `document` as received (2–65,536 characters) and its `document_sha256`, `key_id`, copies for the history list (`licensee`, `site_id` → `factories(tenant_id, id)`, `edition`, `max_active_users`, `valid_from`, `expires_at` > `valid_from`, `grace_days` 0–90, `online_check_url`), `source` UPLOAD/ONLINE, `status` CURRENT/REPLACED with `replaced_at` exactly when REPLACED, `installed_by` → `users` (null for an online renewal), `installed_by_name`, `installed_at`. One CURRENT licence per tenant (`licences_one_current`). The signed document is the only authority: it is re-verified on every evaluation, so an edited row makes the licence INVALID, never more valid. Never deleted; only CURRENT → REPLACED (`licence_guard`). |
| `licence_revocations` | Revocations received from the signed online check: `tenant_id`, `licence_id` (primary key together), `revoked_at`, `reason`, `received_at`. Append-only (`reject_history_mutation()`); a revoked licence id cannot be installed again. |
| `licence_status` | One row per tenant (created for existing tenants by the migration and for new ones by `tenant_licence_status`): `evaluation_started_at` (start of the first-run evaluation period; only moves earlier), `latest_trusted_at` (monotonic latest trusted time; never moves back), `user_limit` (the enforced `maxActiveUsers`, null without a verified licence or with enforcement off; read by `users_licence_limit`), `last_state` / `last_state_at` (for auditing state changes), `clock_rollback_at` (set while the clock is behind the trusted time), the online check log `online_last_check_at`, `online_last_result` (OK/RENEWED/REVOKED/UNREACHABLE/REJECTED), `online_last_message`, `online_last_response_at` (replay guard), `online_next_check_at`, `online_failures`, `updated_at`. Guarded by `licence_status_guard`. |
| `users` (trigger only) | `users_licence_limit` refuses inserting an active user or reactivating one beyond `licence_status.user_limit` (serialized on the tenant row); deactivation is never limited. |

The licensed **site** is a factory id today; V37 (company/site groundwork) maps it to the new `site_id`. `/api/state` key `licence` at 2900; no demo seed.

## Local server and backups (V35, no migration)

V35 adds no table. Backup runs, retention and restore drills are recorded in a status file outside the database
(`%ProgramData%\DexLankaERP\status\backup-status.json`, written by the Windows scripts, read by `GET /api/admin/backups`), so
the record survives restoring an older backup and is available while the API is stopped.

Database roles (created by `deploy/windows/sql/roles.sql`, privileges in `sql/grants.sql`, re-applied after every
migration and restore):

| Role | Purpose | Privileges |
|---|---|---|
| `dexlanka_owner` | Owns the schema and every object; migrations (`ServerTool migrate`), restores (`pg_restore --no-owner` as this role) and upgrades | Owner; no superuser, CREATEDB, CREATEROLE or replication |
| `dexlanka_app` | The API at runtime | `CONNECT`, `TEMPORARY`; `SELECT, INSERT, UPDATE, DELETE` on all tables (default privileges cover new tables), sequences, `EXECUTE` on functions; only `SELECT` on `flyway_schema_history`; no DDL, no `TRUNCATE` |
| `dexlanka_backup` | `pg_dump` | `CONNECT`, member of `pg_read_all_data`; no write access |

Passwords are SCRAM-SHA-256 verifiers computed by the scripts; every connection, local or LAN, uses `scram-sha-256`
(`pg_hba.conf` has no `trust` line).

Docker and the hosted stack (MB-1b) use the same owner/runtime split (`dexlanka_owner`/`dexlanka_app`; the hosted demo
database `dexlanka_demo_owner`/`dexlanka_demo_app`), created by `infrastructure/docker/postgres/initdb/10-dexlanka-roles.sh`
when the volume is created. Their runtime privileges come from the Flyway callback
`db/callback/afterMigrate__runtime_role_grants.sql`, run by the `migrate` service after every migrate: the table above
without `TEMPORARY`, with `USAGE, SELECT` only on sequences and with `SELECT` only on the three views
(`machine_downtime`, `lot_genealogy_links`, `tax_rate_periods`; the API never writes through them); no role membership
and no backup role yet. The integration tests use the same split (`TestDatabase`), so the whole suite runs as the
runtime role.

*MB-1c note (row-level security):* a view reads its tables with its owner's privileges, and the owner
(`dexlanka_owner`) is exempt from row-level security on its own tables unless they are `FORCE ROW LEVEL SECURITY`.
`security_invoker` views, which check the caller instead, need PostgreSQL 15 (the embedded test database is 14), so
MB-1c must either force RLS on the tables behind these views, give the views a tenant predicate of their own, or move to
`security_invoker` once every path runs on PostgreSQL 15 or later.

## Sites and warehouse access (`V37__site_warehouse_access.sql`)

The tenant is the company boundary. The existing `factories` rows identify sites and carry
their existing signed-licence IDs. `warehouses.factory_id` retains the site membership. The
existing primary-site selection is stable when the site is renamed.

`users.warehouse_scoped` selects whether the effective access set is constrained by two
tenant-keyed grant tables. `user_site_grants` grants every warehouse in an assigned site.
`user_warehouse_grants` adds individual warehouses. Composite foreign keys keep both kinds
of grant within the account's company. Existing accounts keep company-wide access and
ADMIN accounts always use company-wide mode. Scope changes revoke the user's sessions.

Scoped queries apply the effective warehouse set before filtering, pagination and aggregation.
Count commands authorize the warehouse within the locked tenant transaction before checking
the idempotency result. The command uses the existing stock count snapshots and review path.

## Statutory tax and withholding (`V41__statutory_tax.sql`)

- `tax_settings.regime_version` and append-only `tax_regime_applications` record reviewed versions.
  Existing rates and posting snapshots retain their effective dates. Components can carry a levy code.
- Tenant-scoped `partner_withholding` links suppliers to withholding codes and dated exemptions.
  Allocations to invoices form the withholding base. Payment posting credits the withholding liability
  (`WHT_PAYABLE` by default) and credits cash or bank for the net disbursement. Unallocated advances stay outside the base.
- `wht_certificates` keeps the posted amount, supplier snapshot, rate and cancellation history.
  Reversal writes offsetting `WITHHELD` tax lines and cancels the existing certificate. The original
  certificate and payment references remain available.
- `tax_schedule_exports` is an append-only record of the schedule or certificate CSV exports.

## Provisioning and subscriptions (`V42__provisioning_subscriptions.sql`)

- `platform_operators` isolates operator accounts and encrypted MFA data. Separate recovery codes,
  immutable platform audit and platform idempotency records keep operator activity outside tenant
  business data. Email uniqueness spans both account stores.
- Workspace status and session versions enforce suspension. The first administrator's durable
  claim flag controls temporary password reissue. `tenants.tax_regime` is provisioning metadata.
  An authorized tenant user applies a tax version through the versioned tax workflow.
- `subscription_plans` records modules, optional seat cap and trial length.
  `workspace_subscriptions` keeps immutable effective dates, trial end dates and reasons. Plans
  are selected by Colombo business date, with an immutable sequence breaking ties. The system
  `STANDARD` plan provides all modules to existing tenants.
- The active-user limit trigger checks the active subscription cap alongside signed-licence limits.

### V114 operator hardening (`V114__operator_hardening.sql`, MB-0i)

- `platform_operators` gains `retired_at`, `session_marker` (SHA-256 hex of the current session's marker: one operator
  session), `last_login_ip`, `previous_login_at`, `previous_login_ip`. **Exactly one** row has `retired_at IS NULL`
  (`platform_operators_exactly_one`, a unique index on the constant `true` over those rows); `retired_at` is set only by
  this migration (extra inactive accounts, audited `OPERATOR_RETIRED`) and a trigger
  (`guard_platform_operator_identity`) refuses deletes, inserting a retired row and any later change of `retired_at`.
  A check keeps retired rows inactive. TRUNCATE is refused (`platform_operators_truncate_guard`).
- `platform_operator_activation_tokens`: the operator's break-glass links, issued only by the server-side recovery
  command: `operator_id`, `token_hash` (SHA-256 hex, unique), `created_at`, `expires_at` (30 minutes), `used_at`,
  `revoked_at`; one open link per operator; never deleted, only `used_at` or `revoked_at` set once (trigger).
- `account_activation_tokens.purpose` also allows `ADMIN_ACTIVATION` (administrators the operator added or whose
  password it reset).
- `platform_operator_sign_in_failures` (`ip`, `created_at`): wrong operator passwords per client address for the
  progressive delay; operational state, rows older than 24 hours are deleted by the API. The operator's name is never
  locked in `sign_in_lockouts`.
- `platform_audit_events` gains `changes jsonb` (`{before, after}`), `ip`, `request_id`, and the hash chain:
  `chain_no` (unique, 1, 2, 3 …), `prev_hash` (unique; 64 zeros for the first row) and `row_hash`, all set by the
  `BEFORE INSERT` trigger `platform_audit_events_chain` under a transaction advisory lock. `row_hash` is
  `platform_audit_hash(...)`: SHA-256 of a versioned, length-prefixed text of every column plus `prev_hash`
  (`PlatformAudit.canonical` recomputes the same in Java for `GET /api/operator/audit/verify`). Existing rows were
  chained in `seq` order by the migration. UPDATE, DELETE (V42) and TRUNCATE (V98) stay refused.
  A verified state payload includes only sections available to both the user role and the plan.

## Browser write queue (V43)

V43 adds browser storage and uses the existing server idempotency records. It has no Flyway
migration. Browser entries contain the company and user IDs, original request body and key,
creation time, review state and an expiring delivery lease. IndexedDB transactions insert,
claim and settle each entry. Session cookies, passwords and CSRF tokens stay out of this storage.

The count detail returns an opaque version derived from each line's existing `counted_at`.
Count writes check that version within the tenant transaction, after the idempotency lookup
for an already successful delivery. Another user's newer entry produces a conflict for review.

## Customer refunds and write-offs (`V46__receivables_refunds_write_offs.sql`)

- A posted `customer_refunds` row refunds an unapplied customer receipt advance. The receipt tracks
  `refunded_amount`. Its remaining advance is the receipt amount less allocations and posted refunds.
  Reverse the refund before reversing its source receipt.
- `customer_write_offs` tracks invoice write-off drafts, submissions, posted entries and reversals.
  Posted write-offs reduce the invoice's generated open amount. The `CUSTOMER_WRITE_OFF` policy
  determines when a different approver is required, with a default threshold of Rs. 1,000.
- Bank refunds debit `CUSTOMER_ADVANCES` and credit the selected settlement account. Invoice
  write-offs debit `BAD_DEBT_EXPENSE` and credit `ACCOUNTS_RECEIVABLE`. Reversals post the opposite
  entries. Customer statements, historical ageing and period-close reconciliation include both.
  The invoice's output tax and tax lines stay as posted.

## Dunning (`V47__dunning.sql`)

Reminder letters for overdue customer invoices. Dunning reads the V26 receivables tables (`customer_invoices`,
`partners`) and never writes them: it posts nothing to the ledger and charges no interest or fees. Letters are rendered
when a run is issued and kept as append-only history; a later receipt, credit note or reversal never rewrites them, the
next preview re-evaluates the invoices at their current open amounts. Nothing is emailed (no SMTP): the web app offers a
`mailto:` draft, copy text, print and CSV.

```mermaid
erDiagram
    TENANTS ||--o{ DUNNING_LEVELS : "ordered levels"
    DUNNING_RUNS ||--|{ DUNNING_LETTERS : "one per customer"
    DUNNING_LETTERS ||--|{ DUNNING_LETTER_LINES : "one per invoice"
    DUNNING_LETTERS }o--|| DUNNING_LEVELS : "level sent"
    DUNNING_LETTER_LINES }o--|| CUSTOMER_INVOICES : "level reached"
    DUNNING_LETTERS ||--o| DUNNING_HOLDS : "may place"
    PARTNERS ||--o{ DUNNING_HOLDS : "credit hold"
    PARTNERS ||--o{ DUNNING_BLOCKS : "left out until"
    CUSTOMER_INVOICES ||--o{ DUNNING_DISPUTES : "left out while open"
```

- `dunning_levels`: per tenant, `level_no` 1–9, `name`, `days_overdue` (1–3650), `min_amount`, `subject`, `body`
  (placeholders `{{customer}}`, `{{company}}`, `{{invoices}}`, `{{total}}`, `{{date}}`, `{{level}}`, `{{oldest_due}}`,
  `{{days_overdue}}`), `place_hold` and `active`. Partial unique indexes keep one active level per number and per days
  overdue; the save command keeps the days strictly increasing with the number. Levels are never deleted
  (`protect_dunning_level`; letters reference them): the editor deactivates the ones it drops and keeps the ids it is
  given. `seed_dunning_levels(tenant)` adds the default set (7 days / 1,000 friendly reminder, 21 days / 1,000 second
  notice, 45 days / 5,000 final notice with hold) once per tenant: run for every existing tenant by the migration and
  for new tenants by the `tenant_dunning_levels` trigger. `seed_chart_of_accounts` is not touched.
- `dunning_runs` (`DR-…`, `as_of`, `letter_count`, `total_amount`, `holds_placed`, `notes`, `created_by`),
  `dunning_letters` (one per run and customer: snapshot of the customer name and billing address, the level id, number
  and name, the rendered `subject` and `body`, `invoice_count`, `total_amount`, `hold_placed`) and
  `dunning_letter_lines` (one per letter and invoice: number, dates, customer reference, `days_overdue` > 0,
  `open_amount` > 0 at issue and the `level_no` the invoice reached with this letter) are append-only
  (`reject_history_mutation`). An invoice's current dunning level is the highest `level_no` of its lines.
- `dunning_blocks` (customer, `reason`, `until_date`, ended by/at/reason), `dunning_disputes` (invoice and customer,
  `note`, resolved by/at and `resolution`; one open dispute per invoice) and `dunning_holds` (customer, the placing
  letter, level number and name, placed by/at, lifted by/at and `lift_reason`; one active hold per customer).
  `protect_dunning_closable` (with the closing column names as trigger arguments) forbids deletes and allows only the
  one-time close: setting the closing columns on an open row and nothing else.
- `customer_dunning_hold(tenant, customer)` returns whether the customer has an active hold, for a later server-side
  check; today the sales order drawer shows the hold as a warning only and the sales credit-limit warning is unchanged.

## Supplier refunds and write-offs (`V48__payables_settlement.sql`)

- Two system accounts for every tenant (backfilled; new tenants through the `tenant_payables_settlement_accounts`
  trigger): `PAYABLES_WRITE_OFF_INCOME` (INCOME, under `INCOME`) and `SUPPLIER_ADVANCE_LOSS` (EXPENSE, under
  `EXPENSES`). The approval-policy document types gain `SUPPLIER_WRITE_OFF`.
- `supplier_refunds` (`SRF-…`): money a supplier paid back, of a posted payment's advance (`source_type` ADVANCE,
  `payment_id`) or of a debit note's rest (DEBIT_NOTE, `debit_note_id`); `refund_date`, `amount`, `method`,
  `settlement_account` (chart foreign key), `reference`, `notes`, `entry_id`; POSTED → REVERSED with
  `reversed_by/at`, `reversal_date`, `reversal_reason`, `reversal_entry_id`. The `supplier_refund_guard` trigger
  forbids deletes and every change except that reversal.
- `supplier_write_offs` (`SWO-…`): `kind` INVOICE (`invoice_id`, account `PAYABLES_WRITE_OFF_INCOME`) or ADVANCE
  (`payment_id`, account `SUPPLIER_ADVANCE_LOSS`), `write_off_date`, `amount`, `reason`, optional `bulk_limit` (a bulk
  invoice write-off never exceeds it); DRAFT → SUBMITTED → POSTED → REVERSED or CANCELLED with the submit, approval
  (`approval_required`, `approval_threshold` as decided), return, cancel and reversal fields. A `CHECK` keeps the
  approver apart from the creator, the last editor and the submitter; partial unique indexes allow one DRAFT or
  SUBMITTED write-off per invoice and per advance; the `supplier_write_off_guard` trigger forbids deletes, keeps the
  identity and target, freezes CANCELLED/REVERSED rows and lets a POSTED one only become REVERSED.
- `payable_allocations` gains the source types `REFUND` (no invoice; `refund_id` and the payment or debit note it
  consumes) and `WRITE_OFF` (`write_off_id` and either the invoice it settles or the payment whose advance it consumes);
  `invoice_id` becomes optional and `payable_allocations_source_shape` fixes the columns each source type names.
  Reversals add a negative row pointing at the reversed one, as for payments. Because refunds and write-offs are
  allocations, every existing "document total less its allocations" open amount (invoices, advances, debit notes,
  the period-close open-advance check) includes them.
- `payable_allocation_within_open()` is replaced: invoice-level checks (supplier match, never above the total or
  below zero) run only for rows with an invoice; rows without one must belong to the supplier of their payment or
  debit note; payments and debit notes are still never consumed beyond their amount.
- The tax register and input tax are not touched by refunds or write-offs.

## Year-end close (`V79__year_end_close.sql`, built as V49)

- `journal_entries.source` gains `CLOSING` (a year-end closing entry). `journal_entry_open_period()` is replaced: an
  entry dated in a CLOSED fiscal year is refused ("The fiscal year … is closed; no posting can be dated …"), whatever
  its source; a CLOSING entry, and a REVERSAL of one, must be dated on the `end_date` of a fiscal year of the tenant
  and is exempt from the period lock only; every other entry keeps the period check. The same rules run in Java in
  the shared posting guard (`Store#openYear`, called by `Store#openPeriod`).
- A system equity account `RETAINED_EARNINGS` (under `EQUITY`) for every tenant (backfilled; new tenants through the
  `tenant_year_end_accounts` trigger and `seed_year_end_accounts()`).
- `gl_accounts.cash_flow_category` (nullable: automatic) `CASH`, `OPERATING`, `NON_CASH`, `INVESTING` or `FINANCING`;
  read by the statement of cash flows.
- `fiscal_year_settings` (`tenant_id` key, `start_month` 1–12, `updated_by/at`); no row means April. The
  `protect_fiscal_year_settings` trigger forbids deletes and refuses a new start month while any fiscal year of the
  tenant is CLOSING or CLOSED.
- `fiscal_years` (`label`, `start_date` on a month's first day, `end_date` = start + 1 year − 1 day, unique per tenant
  by start and by end; `status` OPEN, CLOSING, CLOSED or REOPENED; `closed_by/at`; `reopened_by/at` and
  `reopen_reason` 5–400): rows are created when a year is first prepared. The `protect_fiscal_year` trigger forbids
  deletes, keeps the identity and dates, allows only OPEN/REOPENED → CLOSING → OPEN/REOPENED/CLOSED and CLOSED →
  REOPENED, and requires a PENDING closing for CLOSING and a POSTED one for CLOSED.
- `fiscal_year_closings` (`number` unique per tenant, `closing_date`, `retained_earnings_account`, `income_total`,
  `expense_total`, `profit`, `line_count`, `total_debit` = `total_credit`, `checks` (the checklist as prepared),
  `note` ≤ 400, `prepared_by/at`, `approved_by/at` (a `CHECK` keeps the approver apart from the preparer), `entry_id`,
  cancel and reversal fields with reasons and `reversal_entry_id`): PENDING → POSTED or CANCELLED, POSTED → REVERSED;
  a partial unique index allows one PENDING or POSTED closing per fiscal year; the `protect_fiscal_year_closing`
  trigger keeps the prepared fields and forbids every other transition and deletes.
- `fiscal_year_closing_lines` (`line_no`, `account`, `account_type` INCOME/EXPENSE/EQUITY, `balance`, `debit`,
  `credit`): the lines as prepared, immutable (`reject_history_mutation()`).
- `financial_periods_closed_year` (before update of `closed`) refuses reopening a period that overlaps a CLOSED
  fiscal year ("reopen the fiscal year first").

## Bank reconciliation (`V80__bank_reconciliation.sql`, built as V50)

- Two system accounts for every tenant (backfilled; new tenants through the `tenant_seed_bank_reconciliation_accounts`
  trigger): `BANK_CHARGES` (EXPENSE, under `EXPENSES`) and `INTEREST_INCOME` (INCOME, under `INCOME`).
  `journal_lines` gains `UNIQUE (tenant_id, id)` for composite foreign keys.
- `bank_accounts`: one per ledger account (`gl_account_id`, unique per tenant), `bank_name`, `account_last4` (four
  digits; the full number is never stored), `currency` (the workspace currency), `opening_date`, `opening_balance`,
  `active`, `import_template` (the saved column mapping). The `bank_account_guard` trigger forbids deletes and a
  change of ledger account, and fixes the opening once a reconciliation was finalised.
- `bank_statement_imports` (`BSI-…`): `file_name`, `period_from/to`, `line_count`, `skipped_count`,
  `total_amount`, `opening/closing_balance`, `balance_source` (NONE, RUNNING, DECLARED), `mapping` and `report`
  (skipped rows and warnings) as JSON; IMPORTED → DELETED with `deleted_by/at` and `delete_reason`.
- `bank_statement_lines`: `import_id`, `line_no`, `row_no` (row in the file), `txn_date`, `description`,
  `reference`, `amount` (signed, never zero), `running_balance`, `fingerprint` (SHA-256 of date, amount, reference
  and description, for duplicates), `match_id`, `journal_id` (the manual journal recorded from it). Content is
  immutable; a line is deleted or its match changed only while no finalised reconciliation locks it.
- `bank_matches`: `kind` MANUAL, SUGGESTED or JOURNAL, `rule`, `score` (0–100), `amount`, `cleared_on` (the latest
  date in the group), `reconciliation_id` (set when a finalised reconciliation locks it), `created_by`; and
  `bank_match_ledger_lines` (primary key `(tenant_id, journal_line_id)`: a ledger line is matched once; composite
  foreign key to `journal_lines`). Guards forbid deleting or re-pointing a locked match and keep amount and date.
- `bank_reconciliations` (`REC-…`): `end_date`, `status` OPEN → PENDING_APPROVAL → FINALISED (reopened to OPEN with
  `version` + 1), `declared_balance`, the frozen figures (`statement_balance`, `book_balance`,
  `outstanding_deposits`, `unpresented_payments`, `unrecorded_items`, `difference`), submit/approval/return/reopen
  fields. CHECKs: the approver is not the submitter; FINALISED needs `difference = 0`. Partial unique indexes allow one
  reconciliation in progress per account and one per account and end date. The guard trigger deletes only OPEN rows
  and lets a FINALISED one change only by a reopen.
- `bank_reconciliation_items`: the immutable snapshot of each finalised version (OUTSTANDING_DEPOSIT,
  UNPRESENTED_PAYMENT, UNRECORDED_ITEM with date, document, description, amount and the ledger or statement line).
- Reversal locks: a `BEFORE INSERT` trigger on `journal_entries` refuses a reversal of an entry with a locked bank
  line, and `BEFORE UPDATE OF reversal_entry_id` triggers refuse reversing a customer receipt, supplier payment or
  customer/supplier refund whose bank line is locked.
- `bank_match_posted_journal()` (`AFTER UPDATE OF status` on `manual_journals`): when a journal recorded from a
  statement line posts, it creates the JOURNAL match (score 100) for its bank lines and writes the audit event
  `BANK_LINE_MATCHED_BY_JOURNAL`; when it is cancelled, the line is freed.

## Standard costs and variances (`V81__costing_variances.sql`, built as V51)

Standard cost versions per item and the work-center standard rates they are computed with. Variances are a read
model computed on request from the manufacturing orders, the stock ledger and operation time logs; nothing is stored
for them and nothing is posted, so actual costing (V1/V7 `material_cost`, `conversion_cost`, WIP allocation and
journals) is unchanged.

```mermaid
erDiagram
    ITEMS ||--o{ STANDARD_COST_VERSIONS : "versions"
    STANDARD_COST_VERSIONS ||--|{ STANDARD_COST_LINES : "breakdown"
    STANDARD_COST_VERSIONS }o--o| BOMS : "approved revision"
    STANDARD_COST_VERSIONS }o--o| ROUTINGS : "approved routing"
    STANDARD_COST_LINES }o--o| STANDARD_COST_VERSIONS : "component standard used"
    MACHINES ||--o| COSTING_WORK_CENTER_RATES : "standard rate, overhead"
```

- `costing_work_center_rates` (PK tenant + machine): optional `standard_rate` per hour (null = the machine's
  `hourly_rate`), `overhead_basis` NONE / HOUR (rupees per work-center hour) / PERCENT (of the labour/machine
  cost, at most 1,000 %) and `overhead_rate`, `updated_by`/`updated_at`. Changing rates affects new and recomputed
  drafts only.
- `standard_cost_versions` (`SC-…`): `item_id`, `kind` MANUFACTURED (with `bom_id`/`bom_revision`, optional
  `routing_id`/`routing_revision`, `lot_size` = good units one setup is spread over, `scrap_pct` expected on top of the
  BOM yield, 0 ≤ x < 100) or PURCHASED (`price_source` MANUAL, LAST_PURCHASE or AVERAGE), `effective_from`, per good
  unit `material_cost`, `labour_cost`, `overhead_cost` and `unit_cost` (`numeric(28,12)`), `warnings` (jsonb list,
  e.g. a component priced from the item master), `notes`; lifecycle DRAFT → APPROVED → SUPERSEDED, or DRAFT →
  CANCELLED, with who/when columns enforced by CHECKs. One draft per item (`standard_cost_versions_one_draft`).
  Approval needs an effective date on or after the latest approved version's and supersedes the earlier approved
  version (`superseded_by`). `protect_standard_cost_version`: never deleted, identity fixed, SUPERSEDED and
  CANCELLED rows frozen, an APPROVED row may only become SUPERSEDED.
- `standard_cost_lines` (per version, `line_no`): `element` MATERIAL (`item_id`, `quantity` per good unit, `price`,
  `price_source` STANDARD / ROLLUP / ITEM_STANDARD and `source_version_id` of the component standard used) or SETUP /
  RUN (operation `operation_seq`/`operation_name`, `machine_id`, `minutes` per lot or per unit, `rate`,
  `overhead_basis`, `overhead_rate`, `overhead_per_hour`), with `cost_per_unit` and `overhead_per_unit`.
  `protect_standard_cost_line`: lines change only while their version is a draft, so an approved breakdown is
  immutable.
- Computation, with y = 1 − scrap % / 100: material = Σ BOM quantity ÷ (output × yield) × price ÷ y; setup per unit =
  setup minutes × rate ÷ 60 ÷ lot size; run per unit = run minutes × rate ÷ 60 ÷ y; overhead the same with the overhead
  per hour (HOUR: the rate; PERCENT: rate × % ÷ 100). A component's price is its approved standard in effect on the
  effective date, else a roll-up of its own latest approved BOM and current routing (depth ≤ 8, cycle-safe), else
  `items.standard_cost` (with a warning).
- The standard of an order is the APPROVED or SUPERSEDED version of its product with the latest `effective_from` on or
  before the order's start date (`started_at` in Asia/Colombo, else `created_at`), ties by `approved_at`.
- Indexes for the read model: `stock_ledger_reference_reason` (tenant, reference, reason: an order's material issues)
  and `production_actuals_order_created` (an order's last output, the register order and month).

## Workforce and HR basics (`V82__workforce_hr.sql`, built as V52)

Minimal personal data by design: no national ID numbers, bank details, salary or date of birth are stored anywhere.
Rosters only read the V10 calendars, so the V13 scheduler and V15 OEE planned time are unchanged. Nothing posts to the
ledger.

- `users.role` also allows `HR`; `subscription_plans.modules` also allows `WORKFORCE`, and the system STANDARD plan
  gains it (other plans only when edited).
- `workforce_settings` (one row per tenant, created on first write): `daily_overtime_minutes` (default 480),
  `weekly_overtime_minutes` (default 2,700) and `leave_weekdays` (ISO weekday bit mask; default Monday–Saturday).
- `employees`: number (unique per tenant), name, department, position, employment type (FULL_TIME, PART_TIME,
  CONTRACT, TEMPORARY), grade, hire/end date, status (ACTIVE, ON_LEAVE, LEFT), phone, optional `user_id` (one employee
  per user, partial unique index).
- `employee_skills`: V10 skills with a level 1–5 per employee (the linked user's `user_skills` count as well).
- `roster_assignments`: employee × ISO week (`week_start` a Monday) × work center × shift pattern of that work
  center's calendar, with an optional weekday mask; one assignment per employee and week.
- `roster_exceptions`: one per employee and day: OFF or a different SHIFT (work center + pattern), with a reason.
- `attendance_entries`: clock-in/clock-out, unpaid break minutes, `work_date` (business date of the clock-in),
  source (SELF, SUPERVISOR, CORRECTION), `corrects_id` (a correction or void replaces exactly one entry, unique),
  `voided`; one open entry per employee (partial unique index). `attendance_entry_guard` forbids deletes and any
  change of a closed entry; an open entry may only be clocked out.
- `timesheets`: employee × week, status SUBMITTED, APPROVED or RETURNED, minute totals snapshotted on submit and
  approval, submitter and decider; `timesheet_guard` forbids deletes and freezes APPROVED weeks.
- `leave_types` (code, name, `yearly_days` in half days, paid, active; Annual 14, Casual 7, Sick 7 and No pay 0
  seeded per tenant by `tenant_default_leave_types`), `leave_allowances` (employee × type × year override),
  `leave_requests` (`LV-…` number, dates within one year, `start_half`/`end_half`, `days`, PENDING → APPROVED,
  REJECTED or CANCELLED; `decided_by <> requested_by`; `leave_request_guard` keeps the facts and freezes closed
  requests).
- `labour_rates`: hourly rate per employee *or* grade from `effective_from` (unique per subject and date),
  append-only (`labour_rates_immutable`); the latest rate on or before a day applies, an employee rate before the grade
  rate.

## Industry starter packages (`V83__industry_starter_packages.sql`, built as V53)

- The package contents are not stored in the database. They are read-only, versioned JSON files on the class path
  (`industry-packages/index.json`, `industry-packages/<code>/<version>.json`), validated at startup. Applying a package
  creates ordinary records (units, item categories, items, machines, defect codes, BOMs, routings, inspection plans,
  maintenance plans, chart accounts, approval policies) through the existing commands, so their own tables, triggers
  and audit events apply unchanged.
- `industry_package_applications` (`IPK-…`, unique per tenant): `package_code`, `package_version` (semantic version),
  `package_name`, `content_sha256` of the applied file, `sections` (text array), `options` (work-center mapping and
  exclusions, jsonb), `counts` per section and status (jsonb), `skipped` entries with their reason (jsonb),
  `created_count` (at least 1), `skipped_count`, `source` ADMINISTRATION or PROVISIONING, `applied_by` (users),
  `applied_by_name`, `applied_at`. Indexed by (tenant, applied_at desc, id desc) and (tenant, package_code,
  applied_at desc).
- `industry_package_objects`: one row per created record: `application_id` (composite tenant foreign key), `seq`,
  `section`, `template_code`, `object_kind` (UNIT, ITEM_CATEGORY, ITEM, WORK_CENTER, DEFECT_CODE, BOM, ROUTING,
  INSPECTION_PLAN, MAINTENANCE_PLAN, GL_ACCOUNT, APPROVAL_POLICY), `object_id`, `label`, `created_status` (DRAFT for
  BOMs and routings and only for them, by a CHECK). Indexed by (tenant, object_kind, object_id) for the
  waiting-drafts count.
- Both tables are append-only history: the `reject_history_mutation()` trigger forbids updates and deletes.

## Point of sale (`V84__point_of_sale.sql`)

- Shared changes: the `CASHIER` role in `users_role_check` and the `POS` module in `subscription_plans_modules_check`
  (both extended from their current definitions, so the V82 HR role and WORKFORCE module stay); the STANDARD plan gains
  POS. System accounts `POS_CASH` and `CARD_CLEARING` (ASSET) and `CASH_OVER_SHORT` (EXPENSE) for every tenant, from a
  seed function and an `AFTER INSERT ON tenants` trigger (the V46 pattern). `lots.expiry_date` (nullable): the issue
  order is first expiring first, lots without expiry last, then oldest.
- `pos_registers`: code and receipt prefix (unique per tenant, never changed), warehouse, receipt width 80 or 58,
  header and footer text, `prices_include_tax`, `max_discount_pct`, `variance_threshold`, `cash_out_limit`,
  `second_person_override`, `active`, and the gap-free counters `last_receipt_no`, `last_return_no`,
  `last_session_no`, incremented on the locked row inside the completing transaction (a failed completion rolls its
  number back). A trigger forbids deletes and backward counters. `pos_register_cashiers` assigns CASHIER users.
- `pos_payment_methods`: code, name, type CASH, CARD, BANK, ON_ACCOUNT or STORE_CREDIT and the settlement account
  (CHECKs: CASH → `POS_CASH`, ON_ACCOUNT → `ACCOUNTS_RECEIVABLE`, STORE_CREDIT → `CUSTOMER_ADVANCES`, CARD/BANK never
  one of those; the service checks an active postable ASSET account); one CASH, ON_ACCOUNT and STORE_CREDIT method per
  tenant (partial unique index); `reference_required`, `sort_order`, `active`.
- `pos_price_entries`: ITEM (item and sales unit) or CHARGE (charge code, name, income account), `register_id` null
  for every register (the register's own entry wins), `price` per unit, `open_price` with `min_price`/`max_price`,
  `tax_code_id`, `effective_from`/`effective_to` (inclusive), `active`. `pos_quick_keys`: label, category and position
  (unique slot per register or for all), an item and unit or a charge code.
- `pos_manager_pins`: one bcrypt hash per manager (ADMIN or SALES), at least six digits; the PIN is never stored or
  logged. `pos_overrides`: single-use approvals bound to register, action (DISCOUNT, PRICE_OVERRIDE, VOID_SALE,
  RETURN_NO_RECEIPT, CASH_OUT, NO_SALE; later RETURN_WITH_RECEIPT, CANCEL_PICKUP, VOID_LINE and REFUND_TENDER_CHANGE),
  subject and amount, the requester and approver, valid for 15 minutes; a trigger
  allows only GRANTED → USED and never a change of the binding.
- `pos_sessions` (`<register>-S00001`): register, cashier, `business_date` (drives every posting), opening float and
  its entry, status OPEN → CLOSED or OPEN → REVIEW → CLOSED, expected and counted cash, variance, cash destination,
  close and review notes, the open and close entries. One OPEN session per register (partial unique index); a trigger freezes the
  opening, forbids reopening and makes closed sessions immutable. `pos_session_counts`: the blind count per payment
  method (expected filled by the server after the count; denominations as jsonb); replaced only by a manager's recount
  in REVIEW. `pos_cash_movements`: IN, OUT or NO_SALE with amount, account, reason, override and entry; append-only.
- `pos_sales` (`<prefix>-000001`, unique per tenant and per register by `receipt_no`): session, register, cashier,
  business date, customer or walk-in name, `prices_include_tax`, subtotal, discounts, net, tax, total, tendered,
  change (`tendered − change = total` by CHECK), cost, entry, receivables invoice, parked and exchange links, status
  COMPLETED or VOIDED, `print_count`. A trigger allows only the post-void and a rising print count to change it.
  `pos_sale_lines`: ITEM or CHARGE, entered quantity, unit and factor, base quantity, list and unit price, line and
  sale discount, amount, net, tax and gross from the tax engine, tax code, income account, cost and
  `returned_quantity` (only this changes, never above the quantity). `pos_sale_line_lots`: the lots issued per line in
  base units with their ledger value. `pos_sale_tenders`: method, type, amount settled (cash after change), tendered,
  reference, card last four, approval code, `refunded_amount`.
- `pos_parked_sales`: the cart as jsonb, line count, total, PARKED → RESUMED or CANCELLED once (trigger).
  `pos_void_events`: removed lines and abandoned carts with quantity, amount and reason (no posting; append-only).
- `pos_returns` (`<prefix>-R000001`, kind RETURN or POST_VOID): session, register, sale (null without a receipt),
  customer, reason, override, net, tax, total, cost, entry; `pos_return_lines` (sale line, quantity, amounts, tax
  code, restock ORIGINAL_LOT, QUARANTINE or NONE, cost), `pos_return_lots` (lots restocked) and `pos_refunds` (method,
  type, amount, reference, the customer receipt of an account or store-credit refund). All append-only.
- Every completed document posts one balanced SYSTEM journal entry dated its session's business date and owns its
  stock-ledger rows (`POS_SALE`, `POS_RETURN`, reference = the document number); the posting table is in
  `services/erp-api/README.md`. State key `pos` (9400).

## Audit trail attribution and sign-in protection (`V68__enterprise_audit_signin.sql`, EP-1b)

Built on branch; additive only. Older code still runs against this schema: the new `audit_events` columns are
nullable and unconstrained by actor, and the three new tables are unused by it.

| Table / change | Purpose and rules |
|---|---|
| `audit_events` + `actor_id`, `actor_email`, `entity_type`, `entity_id`, `changes jsonb`, `request_id`, `ip`, `user_agent` | Written by every `Store.audit` call since V68: the user id and email of the actor (`actor` stays the display name at the time), the request's `X-Request-Id`, the client address behind a trusted proxy and the browser (at most 400 characters). `entity_type` (an upper-case code such as `PARTNER`, `USER`, `APPROVAL_POLICY`, `FINANCIAL_PERIOD`) and `entity_id` name the changed record. `changes` is `{"before": {...}, "after": {...}}` with only the changed fields (`before` null for a created record). It is recorded for partner details and credit limit, user name, role, activation and two-step reset, approval policies, and period close and reopen. All are NULL on older rows, which display unchanged. No foreign key on `actor_id`, so audit history never blocks a change to `users`. Partial indexes `audit_tenant_actor_id (tenant_id, actor_id, created_at DESC, id DESC)` and `audit_tenant_entity (tenant_id, entity_type, entity_id, created_at DESC)`. Document activity feeds select only the pre-V68 columns. |
| `security_events` | Sign-in history: `id`, `tenant_id` → `tenants` (only for `kind` USER), `user_id`, `kind` (`USER`, `OPERATOR`, or `UNKNOWN` for a name matching no account), `account` (the sign-in name as entered, trimmed and lower case), `event` (`SIGN_IN_SUCCEEDED`, `SIGN_IN_FAILED`, `MFA_FAILED`, `ACCOUNT_LOCKED`, `SIGN_IN_BLOCKED`; V97 adds the activation events, V99 `POS_PIN_FAILED` and `POS_PIN_LOCKED`), `detail`, `request_id`, `ip`, `user_agent`, `created_at`. Never a password, code or session id. Append-only (`security_events_immutable` → `reject_history_mutation()`); indexed by tenant and by account. Written in its own transaction, so a wrong two-step code is recorded even though the code check's transaction rolled back. |
| `sign_in_attempts` | Failed password sign-ins per sign-in name (`account`, `ip`, `created_at`). Rows older than the window are deleted when the next failure is counted; a successful sign-in deletes the account's rows. Keyed by name, not user, so unknown names lock exactly like real ones. Counting runs under a transaction-scoped advisory lock per name. Not tenant data. |
| `account_activation_tokens` | V97 (MB-0g). Single-use first-administrator activation links issued by a platform operator: `tenant_id`, `user_id` (composite FK to users), `purpose` `FIRST_ADMIN_ACTIVATION`, `token_hash` (SHA-256 hex, unique; the token itself is never stored), `created_by_operator`, `created_at`, `expires_at` (24 h), `used_at`, `revoked_at`. One open token per user and purpose; a trigger refuses deletes and any change except setting `used_at` or `revoked_at` once. |
| `activation_attempts` | V97. Failed activation-link attempts per client address (`ip`, `created_at`) for the activation rate limit. Not tenant data. |
| `platform_operator_sign_in_failures` | V114. Wrong platform-operator passwords per client address (`ip`, `created_at`, 24 hours) for the operator's progressive sign-in delay. Not tenant data. |
| `platform_operator_activation_tokens` | V114. The operator's break-glass activation links (server-side recovery only); same storage rules as `account_activation_tokens`. |
| `sign_in_lockouts` | `account` (primary key), `failures`, `locked_at`, `locked_until` (`> locked_at`). Inserted or extended when the failures within the window reach the limit. The account is refused until `locked_until` passes (time-based unlock that survives a restart). The next successful sign-in removes an expired row. |

Settings: `app.security.sign-in.max-failures` (5), `window-minutes` (15) and `lock-minutes` (15); environment
`SIGN_IN_MAX_FAILURES`, `SIGN_IN_WINDOW_MINUTES`, `SIGN_IN_LOCK_MINUTES`. No `/api/state` key and no demo seed were
added.

## Ledger, close and credit controls (`V69__ledger_close_credit_controls.sql`, EP-1c)

Additive only; older code never reads these tables. The refusal of manual reversals of document-owned entries needs no
schema change (`accounting.EntryOwner` reads the existing `entry_id` / `reversal_entry_id` links and the entry source).

- `sales_credit_settings` (one row per tenant; none = `WARN`): `policy` `WARN`, `BLOCK_CONFIRM` or `BLOCK_DISPATCH`,
  `updated_by`, `updated_at`.
- `sales_credit_overrides`: a FINANCE or ADMIN approval for one sales order and one step (`stage` `CONFIRM` or
  `DISPATCH`; unique per order and stage) with `policy`, `reason` (5–400), the `credit_limit`, `exposure` and
  `on_hold` at approval, `approved_by/at`. Immutable (`reject_history_mutation`).
- `period_close_overrides`: `period_end`, `reason` (10–400), `failing_checks` (the blocking checks `[{code, title,
  detail}]` when requested), `status` REQUESTED → APPROVED → USED, or CANCELLED (superseded, or the period closed
  cleanly), `requested_by/at`, `approved_by/at` (`CHECK` approver ≠ requester), `used_by/at`, `closed_checks` (the
  blocking checks that still failed at the close). One open (REQUESTED or APPROVED) override per period (partial unique
  index). The `protect_period_close_override` trigger forbids deletes, freezes USED and CANCELLED rows and the request
  columns, and allows only the transitions above.
- `period_closings.override_id` (nullable, foreign key): the override a checklist close used.

## Recall holds and BOM maker-checker (`V70__recall_holds_bom_maker_checker.sql`, EP-1d)

- `recall_holds` (PK `tenant_id, recall_id, lot_id`; foreign keys to the recall, the lot, its `recall_lots` row and
  `users` for `released_by`): one row per affected lot of a contained recall, whatever the lot's status or stock —
  `status` HELD → RELEASED (a quality user released the lot from the recall; `release_note` required) or ENDED (the
  recall closed while it stood), `held_at`, `released_by`, `released_at`. `CHECK`s tie `released_by/at` to a
  non-HELD status. Partial index `recall_holds_active_lot (tenant_id, lot_id) WHERE status = 'HELD'`.
- Backfill: every `recall_lots` row of a CONTAINED recall gets a HELD row (OPEN recalls get theirs at containment;
  CLOSED and CANCELLED recalls none). No lot status, stock or NCR changes.
- `recall_holds_guard` (`protect_recall_hold()`): no deletes; inserts only as HELD while the recall is still OPEN
  (inside containment); recall, lot and `held_at` never change; a HELD row ends once, while the recall is CONTAINED.
- `active_recall_hold(tenant, lot)` (SQL, `STABLE`) returns the number of the first contained recall whose hold on the
  lot stands, or NULL. A lot held through the recall's own RECALL NCR (`recall_lots.containment = 'HELD'`) is free once
  that NCR is DISPOSITIONED or CLOSED — the NCR is the recall's disposition of it. Services call it through
  `traceability.RecallHolds`: QC release (`QualityService.inspect`), NCR settlement (`QualityRules.settleLot`), rework
  dispositions and rework material, FIFO reservation, issue, transfer create/post and dispatch.
- `boms` gains `created_by`, `updated_by` (draft author and last editor), `approved_by`, `approved_at` (foreign keys to
  `users`). `boms_approval_recorded`: `approved_by`/`approved_at` are set together, only on APPROVED revisions.
  `boms_independent_approver`: `approved_by` differs from `created_by` and `updated_by` whenever they are known.
  Approved revisions from before V70 keep NULLs (they are immutable); drafts get `created_by` from their creation or
  copy audit event when it names exactly one user and shares the draft's timestamp and revision.
- Cycle-count variance needs no schema: posting compares the counted quantity with `SUM(stock_ledger.delta)` up to the
  line's `counted_at`.

## Retail scale labels (`V88__retail_scale_labels.sql`)

`item_scale_labels` stores one configuration per tenant and item with the item’s mass unit, a tenant-unique seven-digit prefix and the weight precision. The printed EAN-13 code uses that prefix, five weight digits and a check digit. The tenant-scoped item and unit references protect the relationship. The catalog requires removal before changing the item’s base unit.

## Cashier pickup orders (`V89__pos_pickup_orders.sql`)

`pos_pickup_orders` stores register, warehouse, customer, pickup time, instructions, quoted cart, order status and optional advance receipt. A collected booking points to its sale. Tenant-scoped references protect access, and each advance receipt and each completed sale can belong to only one booking.

`pos_pickup_lots` records the lot quantities held for a reservation. The shared inventory balances carry those reserved quantities until collection or cancellation. Cake orders can be taken ahead of production. Their finished stock is checked at collection.

The booking advance posts debit to `POS_CASH` and credit to `CUSTOMER_ADVANCES`, with a cash-in movement on the session. The receivables advance remains held until checkout applies it to the sale or cancellation makes it available to the customer. Refunds of released pickup advances use Finance cash or bank accounts.

## Cashier history approvals (`V91__pos_history_approvals.sql`)

`pos_overrides` accepts `RETURN_WITH_RECEIPT` and `CANCEL_PICKUP`. A one-use return grant binds to the chosen session, receipt, customer and returned lines through a digest and binds to the refund amount. A cancellation grant binds to the pickup ID and advance amount. Posted receipts remain in history and the authorised correction records a separate transaction.

## TRUNCATE guards and unique external references (`V98__truncate_guards_unique_references.sql`, MB-27a, MB-27c)

No new table. Two kinds of control on existing tables.

**TRUNCATE guards (MB-27a).** Row triggers refuse UPDATE and DELETE of posted rows, but `TRUNCATE` fires no row trigger.
V98 adds the V85 pattern, a `BEFORE TRUNCATE … FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation()` trigger
named `<table>_truncate_guard`, to 85 tables: 61 posted financial, stock, period and POS tables, and 24 other append-only
history tables whose row trigger already refuses UPDATE and DELETE. A `TRUNCATE` fails with *"Posted history is immutable; use a compensating
transaction"* (409 through the API, like every P0001 trigger). With `CASCADE`, PostgreSQL fires the trigger of every table
it would empty, so truncating a parent such as `tenants`, `lots` or `partners` is refused as well.

| Area | Guarded tables |
|---|---|
| General ledger | `journal_entries`, `journal_lines`, `manual_journals`, `manual_journal_lines` |
| Period close and year end (emptying them would reopen closed periods and years) | `financial_periods`, `period_closings`, `period_close_signoffs`, `period_close_overrides`, `fiscal_years`, `fiscal_year_closings`, `fiscal_year_closing_lines` |
| Tax | `tax_lines`, `wht_certificates` |
| Stock | `stock_ledger`, `stock_balances` (kept by the ledger trigger), `stock_adjustments`, `stock_adjustment_lines`, `stock_transfers`, `stock_transfer_lines`, `stock_counts`, `stock_count_lines`, `maintenance_part_movements`, `rework_materials` |
| Receivables | `customer_returns`, `customer_invoices`, `customer_invoice_lines`, `customer_credit_notes`, `customer_credit_note_lines`, `customer_receipts`, `customer_receipt_allocations`, `customer_refunds`, `customer_write_offs` |
| Payables | `supplier_returns`, `supplier_invoices`, `supplier_invoice_lines`, `supplier_invoice_expense_lines`, `supplier_debit_notes`, `supplier_payments`, `supplier_payment_lines`, `payable_allocations`, `payment_runs`, `supplier_refunds`, `supplier_write_offs` |
| Bank reconciliation | `bank_statement_lines`, `bank_matches`, `bank_match_ledger_lines`, `bank_reconciliations`, `bank_reconciliation_items` |
| Point of sale | `pos_sessions`, `pos_session_counts`, `pos_cash_movements`, `pos_sales`, `pos_sale_lines`, `pos_sale_line_lots`, `pos_sale_tenders`, `pos_returns`, `pos_return_lines`, `pos_return_lots`, `pos_refunds`, `pos_void_events`, `pos_overrides` |
| Platform audit log (V42) | `platform_audit_events` (the operators' actions across every workspace) |
| Telemetry and machine history | `telemetry_observations`, `machine_status_changes`, `machine_meter_readings` |
| Scheduling | `schedule_run_orders`, `schedule_run_operations`, `schedule_run_blocks` |
| Quality and shop-floor reports | `inspection_readings`, `inspection_measurements`, `mo_operation_reports` |
| Labour and rework | `maintenance_labour`, `labour_rates`, `rework_lot_links` |
| Tax and statutory history | `tax_regime_applications`, `tax_schedule_exports` |
| Credit overrides, dunning, imports, licensing, subscriptions, industry packages | `sales_credit_overrides`, `dunning_runs`, `dunning_letters`, `dunning_letter_lines`, `import_batches`, `licence_revocations`, `workspace_subscriptions`, `industry_package_applications`, `industry_package_objects` |

The rule: every table that already refuses row changes through `reject_history_mutation()` gets its statement guard,
plus `financial_periods` and `stock_balances`, whose loss would reopen periods or zero stock without a ledger entry. It
is enforced as a catalogue test, not a list: `PostedHistoryTruncationTest` reads `pg_trigger` and fails for any table that
has the row trigger but no enabled `BEFORE TRUNCATE` statement trigger on the same function, so a table added later
cannot be forgotten. The review of the first version of V98 found 24 tables the posted-money list had missed (the
platform audit log, telemetry, schedule runs, inspection and operation reports, labour, tax applications and exports,
credit overrides, dunning, import batches, licence revocations, subscriptions, industry packages). Not guarded: tables with
other row guards that are not append-only history (drafts and settings such as `period_close_tasks`,
`fiscal_year_settings`, POS registers, methods, prices, parked carts and pickup orders), master data (guarded children
make a `CASCADE` fail anyway), and the V1 documents `receipts`, `deliveries` and `production_actuals`, which have no
row-level guard either (a separate gap). Draft-line `DELETE`s used by the services still work. Test clean-up deletes rows
under `session_replication_role = replica` and never truncates; on Windows the API role has no `TRUNCATE` privilege at
all (`deploy/windows/sql/grants.sql`), so the guard covers the owner and hosted deployments. The migration starts with
`SET LOCAL lock_timeout = '30s'`: creating the triggers and indexes takes table locks, so on a large or busy database
run it in a maintenance window (`docs/deployment/OPERATIONS.md`).

**Unique external references (MB-27c).** Tenant-scoped partial unique indexes on the trimmed, upper-cased reference
(`upper(btrim(reference))`); blank and NULL references are not indexed. A violation answers 409 problem
`code: "DUPLICATE_REFERENCE"` (`platform.DuplicateReference`, mapped in `ApiErrors`); nothing is posted.

| Index | Key | Rows indexed | Why this scope |
|---|---|---|---|
| `customer_receipts_transfer_reference_once` | tenant, `settlement_account`, reference | POSTED, method BANK_TRANSFER | A bank's transaction reference is unique per receiving account, not globally. One transfer paying several customers is recorded as separate references (for example a `/1`, `/2` suffix) or one receipt |
| `customer_receipts_cheque_once` | tenant, `customer_id`, reference | POSTED, method CHEQUE | A cheque number belongs to the drawer's cheque book, so two customers can present the same number. REVERSED leaves the index: a returned cheque can be presented again |
| `customer_refunds_reference_once` | tenant, `settlement_account`, method, reference | POSTED, method BANK_TRANSFER or CHEQUE | Our own transfer references and cheque numbers are unique per paying account |
| `supplier_payments_reference_once` | tenant, `settlement_account`, method, reference | DRAFT, SUBMITTED or POSTED, not created by a payment run, method BANK_TRANSFER or CHEQUE | Our cheque book and transfers, caught at draft time; CANCELLED and REVERSED free the reference. A payment run gives each of its payments the run number as default reference, so run payments are left out |
| `supplier_refunds_transfer_reference_once` | tenant, `settlement_account`, reference | POSTED, method BANK_TRANSFER | As customer receipts (money comes in) |
| `supplier_refunds_cheque_once` | tenant, `supplier_id`, reference | POSTED, method CHEQUE | The supplier's cheque book |
| `pos_sale_tenders_bank_reference_once` | tenant, `account`, reference | type BANK, `refunded_amount < amount` | A bank transfer or QR reference pays one receipt. A post-void refunds every tender in full, which frees the reference for the corrected sale |

Not indexed, with the reason:

- CASH and OTHER references: receipt-book numbers and free text; the POS writes pickup numbers (CASH) and return
  numbers (OTHER) there.
- CARD references and POS `approval_code`: terminal slips carry terminal IDs and batch trace numbers that restart, and
  issuer approval codes are short codes that repeat across cards and days. A provider transaction ID per provider is
  the unique card key; it arrives with the payment-attempt states of MB-27d.
- `pos_refunds.reference`: a POS refund carries the sale number and repeats on partial refunds; `pos_sale_tenders` of
  types ON_ACCOUNT and STORE_CREDIT carry a customer PO or a pickup number.
- `bank_statement_lines.reference`: bank-supplied text (charges, standing orders, blanks) that legitimately repeats.
  Re-imported lines are caught by the V80 line fingerprint (date, amount, reference, description) per bank account.
- `customer_invoices.customer_reference` (a customer PO spans partial deliveries) and `supplier_debit_notes.supplier_reference`.
  `supplier_invoices.supplier_reference` stays unique per supplier in Java (`PayablesRules.uniqueReference`).
- Provider event IDs: `telemetry_observations` already has `UNIQUE (tenant_id, source, event_id)` (V33) and
  `outbox_deliveries` its primary key `(consumer_key, event_id)` (V87). No payment-provider table exists yet.
- A reference is not compared across tables (a POS bank tender and a receivables receipt into the same account).

**Existing data.** Every index is always created, in every database. For each index the migration locks the table
against writes (`SHARE`), finds the keys that already repeat among the rows the index would cover, and **grandfathers**
the repeats: the earliest row of each repeated key (by `created_at`, then `id`; for POS tenders the sale's
`completed_at`) stays in the index and every later row of that key is excluded from the index predicate by id
(`… AND id <> ALL ('{id1,id2}'::text[])`, built with dynamic SQL). The index therefore refuses every new repeat, including
a repeat of a kept row, and tolerates only the old ones. No row is changed, so the row-mutation guards are not touched. The
excluded ids stay in the index definition (`pg_indexes.indexdef`); a later migration may drop an id once the pair is
resolved. Because a repeat is accepted again once its kept row leaves the index (a reversal), the exclusion is a
tolerance for history, not a second unique key.

Each grandfathered group is recorded durably in the workspace's own audit trail: one `audit_events` row per workspace
and index with action `REFERENCE_DUPLICATES_GRANDFATHERED` (actor `System`, no actor id, as the V80 bank-match audit rows
are written), `reference` = the index name and `detail` naming the table, the number of excluded rows and each excluded
id with the earlier id it repeats. It appears in Administration → Audit trail (label in
`features/audit/auditLabel.ts`) and is immutable like every audit row. The migration also logs one Flyway `WARNING` per
index. A database without repeats (every demo and test database) gets no audit row and no `WARNING`. **Follow-up for
finance when such a row exists:** for each listed pair decide whether it is a real duplicate (reverse the later
document) or two different payments (nothing to do).

`ReferenceIndexCheck` (an `ApplicationRunner`) verifies on every start that all seven indexes exist and are valid unique
partial indexes in the current schema and logs an ERROR naming each missing one. It never stops the start. An index can
disappear later (dropped by hand, restored from an older dump, an interrupted rebuild); without the check duplicate
references would be accepted silently. A violation is recognised by the PostgreSQL constraint name delivered with the
error (`PSQLException.getServerErrorMessage().getConstraint()`), not by the message text, so it works in any
`lc_messages` language and text a user typed cannot name an index.

**Document numbers.** `customer_invoices`, `customer_credit_notes`, `customer_receipts`, `customer_refunds` and
`customer_write_offs` already have `UNIQUE (tenant_id, number)`. `Store.number` draws six random hex characters, so a
busy workspace meets a taken number within a year; `ReceivablesRules.number` now draws again (at most 20 times, under the
tenant lock) instead of failing the command on that key, as payables, banking and inventory already did. Gap-free
numbering is MB-11b.

## POS control fixes (`V99__pos_control_fixes.sql`, MB-10a)

| Table / change | Purpose and rules |
|---|---|
| `pos_registers` + `void_approval_amount numeric(14,2)`, `no_sale_requires_approval boolean` | `void_approval_amount` (NULL = never, CHECK `>= 0`): a void of this amount or more (line, quantity reduction or whole cart) needs a `VOID_LINE` approval. `no_sale_requires_approval` (NOT NULL, default true, also for existing registers): a no-sale drawer opening needs a `NO_SALE` approval. Register audit rows carry the before and after of the loss-prevention settings. |
| `pos_overrides.action` | Also `VOID_LINE` (subject `<session>:<cartId>:<lineKey>`, `<session>:PARKED:<parkedId>` or `<session>:VOID` without a cart id; amount = the value voided), `NO_SALE` (subject `<session>:NO_SALE`, amount 0) and `REFUND_TENDER_CHANGE` (subject = the sale id, amount = the cash refunded above what the receipt can still refund in cash). Still single use and bound by the V84 trigger. |
| `pos_void_events` + `override_id` | `kind` also `QUANTITY` (a line's quantity reduced; CHECK `quantity > 0`); `override_id` → `pos_overrides` is the `VOID_LINE` approval of a void whose running total reaches the register's amount; `cart_id` and `line_key` (nullable, client keys) group the running total per cart line (`*` = whole cart) within the session. Still append-only. |
| `pos_returns` + `tender_override_id` | The `REFUND_TENDER_CHANGE` approval of a return whose cash refund is above the receipt's cash limit: its CASH tenders as settled (after change, `pos_sale_tenders.amount`) less the CASH `pos_refunds` of its earlier returns. Computed from those rows, so it needs no counter and covers returns posted before V99. Card, bank and account refunds still go back to the receipt's own tenders. |
| `pos_pin_attempts` | Wrong supervisor PINs: `tenant_id`, `approver_id` (composite FK to users), `register_id`, `requested_by`, `created_at`; indexed by tenant, approver and time. Five within 15 minutes from one requester, or twenty across all requesters, refuse that approver's approvals for that requester or for everyone respectively (429); `POST /pos/approvers/{id}/unlock` (ADMIN, audited) clears them. Wrong PINs aimed at ineligible or unknown approvers are not recorded. Previously: five within 15 minutes refused that approver's approvals (429) until the oldest leaves the window. Rows older than the window are deleted when the next failure is counted; a correct PIN or a newly set PIN deletes the approver's rows. Counted in its own transaction after the refused request rolls back, under a transaction advisory lock per approver, and only while under the limit, so it holds at most five rows per approver. Shared by every API process and kept across restarts. Never the PIN. |
| `security_events.event` | Also `POS_PIN_FAILED` (each counted wrong PIN, on the approver's account, with the register, action and requester in `detail`) and `POS_PIN_LOCKED` (once, by the failure that reaches the limit). |

No `/api/state` key (range 10500–10599 unused) and no demo seed (`ORDER + 990` unused): the demo register gets the
column defaults, and its administrator already has a supervisor PIN to approve no-sales at the till.

## Document snapshots (`V100__document_snapshots.sql`, MB-27b)

| Table / change | Purpose and rules |
|---|---|
| `document_snapshots` | One row per posted commercial document (`UNIQUE (tenant_id, document_type, document_id)`): `CUSTOMER_INVOICE` (including POS on-account invoices), `CUSTOMER_CREDIT_NOTE`, `CUSTOMER_RECEIPT` (including POS pickup advances and refunds of them), `SUPPLIER_INVOICE` (expense and purchase-order), `SUPPLIER_DEBIT_NOTE`, `POS_SALE`, `POS_RETURN`. Holds the document number; the party (`party_id`/`party_type`, null for a POS walk-in, whose `party_name` is the receipt's name), name, email, phone, billing address, tax id, registration and exemption reference; the seller (workspace name and tax regime), currency and whether prices include tax; for POS documents only (CHECK) the register code and name and the printed header and footer. `snapshot_source` `POSTED` (captured in the posting transaction, `captured_by` the poster) or `BACKFILL` (posted before V100). `captured_txid` is the capturing transaction, stamped by `document_snapshot_stamp()` on insert whatever the caller sends. No `document_id` foreign key: the seven types live in seven tables. |
| `document_snapshot_lines` | Per document line (`UNIQUE (tenant_id, snapshot_id, line_no)`), copies without foreign keys to items or tax codes: `line_id` = the document line's own id, `kind`, item id, SKU and name, description, quantity, unit, unit price, discount percent and amount, net, the tax code id, code, name and kind, `tax_rate` (the combined percentage) with `rate_source`: `TAX_REGISTER` when the tax register recorded the line (a POS on-account invoice: its receipt's line of that code), the rate as posted, or `RATE_TABLE`, the code's component rates in force on the document date when captured (tax the register does not record, such as a supplier's non-recoverable tax); both null without a code (CHECK). Tax and gross. Receipts and supplier debit notes (one amount, no line table) have header snapshots only. |
| Immutability | `reject_history_mutation()` on UPDATE and DELETE (row) and TRUNCATE (statement) of both tables; `document_snapshot_line_written_once()` refuses a line unless its snapshot's `captured_txid` is the current transaction. Both tables are in the TRUNCATE guard catalogue test. |
| `capture_document_snapshot(tenant, type, document, source)` | The one definition, used by the posting commands, the deferred constraint triggers and the backfill. Returns the snapshot id; inserts with `ON CONFLICT DO NOTHING` and returns the existing id on a replay or a concurrent post; returns null for a draft or an unknown document (and for another workspace's document). |
| `document_line_tax_rate(...)` | Helper of the capture, returning the rate and its source: the summed `tax_lines.rate` of the document line and code; for a customer invoice without its own, the summed rate of its POS receipt's first line of that code (`pos_sales.invoice_id`); else the summed component rates in force on the date (`tax_rate_periods`). The database refuses a back-dated rate once tax is recorded on a component, so register rates cannot drift. |
| `<document>_snapshot` constraint triggers | `DEFERRABLE INITIALLY DEFERRED` on `customer_invoices` (insert or `posted_at` set), `customer_credit_notes`, `customer_receipts`, `supplier_invoices`, `supplier_debit_notes`, `pos_sales`, `pos_returns` (insert): capture at commit for posting paths that do not call it themselves, once the lines exist. |
| Backfill | Runs after the triggers above are created (CREATE TRIGGER waits for open writers on each document table and holds new ones until the migration commits), so a document an older instance commits during the upgrade is either backfilled or captured by its trigger. Every document posted before V100 is captured once, flagged `BACKFILL`, from the partner, item, tax-code, workspace and register details current at migration time (tax rates as posted where the register recorded them, `RATE_TABLE` otherwise). One `audit_events` row `DOCUMENT_SNAPSHOTS_BACKFILLED` (actor `System`, reference `V100`, entity type `DOCUMENT_SNAPSHOT`) per workspace that had posted documents, with the counts per type. `SET LOCAL lock_timeout = '30s'`. One loop over all seven document tables; the snapshot tables are analysed as they grow (the capture's cached plans would otherwise read every earlier snapshot), about 3,000 documents a second; locks and run time in `docs/deployment/OPERATIONS.md`. |
| `pos_sales_invoice` | Partial index `(tenant_id, invoice_id) WHERE invoice_id IS NOT NULL`, for a POS on-account invoice's receipt. |

Reads: the detail reads of posted documents print the snapshot (party, address, tax id, register texts, item and
tax-code names, rate) and add a `snapshot` key with `party_changed`; POS responses leave out the party's contact and
tax details; IRD Schedules 01, 02 and 04 take the party's name and TIN from it; lists and statements keep the current
partner.
Not stored (MB-3d): the seller's address, tax number and logo. Not covered: supplier payments and refunds, customer
refunds and write-offs (no printed party block beyond the partner name). No `/api/state` key (range 10600–10699
unused) and no demo seed (`ORDER + 1000` unused): the demo seeds post through the same paths and are captured at commit.

## Retail item types and kits (`V104__retail_item_types_and_kits.sql`, MB-6a, Bakery POS Phase 2)

| Table / change | Purpose and rules |
|---|---|
| `items.type`, `item_templates.type` | CHECK widened to twelve types: the five manufacturing types plus `TRADING_GOOD`, `CONSUMABLE` (stocked), `SERVICE`, `NON_STOCK`, `DIGITAL`, `KIT`, `MADE_TO_ORDER` (no stock of their own). Helper functions `item_type_is_stocked(type)`, `item_type_moves_stock(type)` (stocked types plus `KIT`, whose components move) and `item_type_label(type)`. |
| `items` retail columns | `brand` (1–80, trimmed), `primary_supplier_id` (composite FK to `partners`, a `SUPPLIER` checked by the service), `supplier_sku` (1–60; CHECK `items_supplier_sku_needs_supplier`), `storage_condition` `AMBIENT`/`CHILLED`/`FROZEN` (default `AMBIENT`), `reorder_point` (CHECK `items_reorder_point_check`: not below `reorder_level`), `sold_at_pos` (default true), `purchasable` (default true; trigger `items_purchasable_by_type` (`default_item_purchasable()`) sets false when a row is written or retyped as `FINISHED_GOOD`/`KIT`/`MADE_TO_ORDER`; CHECK `items_never_purchased`). CHECK `items_unstocked_no_planning`: types without stock keep `reorder_level`, `reorder_qty` at 0 and `reorder_point` null. Partial indexes `items_brand` `(tenant_id, lower(brand))` and `items_primary_supplier`. FK `items_primary_supplier_fk`. |
| Backfill | Every existing item keeps its type (the five old types are all stocked); new columns take their defaults (ambient, sold at the till, purchasable) except finished goods, set `purchasable = false` (purchase orders already refused them). One `audit_events` row `ITEM_TYPES_BACKFILLED` (actor `System`, reference `V104`, entity type `ITEM`) per workspace with items, with the counts per type. Deterministic; checked from V101 by `RetailItemTypesMigrationTest`. |
| `item_kit_components` | `(tenant_id, kit_item_id, component_item_id)` unique, `quantity > 0` (numeric 18,6), `position`; composite FKs to `items`; index `item_kit_components_component`; trigger `item_kit_component_check` (`check_item_kit_component()`): the kit is a `KIT`, the component stocked and not the kit, both in the workspace. |
| `item_referenced_outside(tenant, item, setup[])`, `item_is_referenced`, `item_has_history` | Checks every table with a foreign key to `items.id` (found in `pg_constraint`, so future tables count automatically), except the listed setup tables. `item_is_referenced` (SKU and unit lock) leaves out `items`, conversions, barcodes, scale labels and kit components; `item_has_history` (type lock) also leaves out `pos_price_entries` and `pos_quick_keys`. |
| `protect_item_identity` (replaced) | Keeps the V4 SKU/unit rules and adds the type: once `item_has_history` (or stock movements, or the item is a variant) the type is fixed ("SKU … keeps its type: it already has stock, documents or postings"). |
| `item_kit_shape_guard` (`protect_item_kit_shape()`) | A kit with components keeps type `KIT` and its unit; a component keeps its unit and a stocked type. |
| `lots_stocked_item`, `pos_sale_line_lot_item`, `pos_return_line_restock` | A lot needs a stocked item (so stock movements and counts, which name lots, do too); a receipt line issues lots of its own item, or of components for a kit, never of a kit itself; a returned item line restocks exactly when its type moves stock. The old `pos_return_lines` charge CHECK is replaced by `pos_return_lines_charge_no_restock`. |

Posting (no new ledger accounts or reasons): a kit sale issues each component FEFO (`pos_sale_line_lots`, `ISSUE` movements) and credits each component's inventory account (`FG_INVENTORY` for finished goods, `RAW_INVENTORY` otherwise, including `TRADING_GOOD` and `CONSUMABLE`), Dr `COGS` with the components' issue cost; a return debits the same accounts. `SERVICE`, `NON_STOCK`, `DIGITAL` and `MADE_TO_ORDER` post revenue and output tax only. No `/api/state` key (range 11000–11099 unused); demo seed `RetailDemoSeed` at `DemoSeed.ORDER + 1040`.

## Product import jobs (`V105__product_import_jobs.sql`, Bakery POS Phase 2 intake)

| Table / change | Purpose and rules |
|---|---|
| `import_jobs` | One chunked background import (kind `PRODUCTS`): `number` (`IMP-…`, shared with `import_batches`), `file_name`, `file_format` (`CSV`, `XLSX`, `PASTE`), `content_hash` (SHA-256 of the mapped table; `UNIQUE (tenant_id, kind, content_hash)` starts the same file and mapping once per workspace), `columns` (mapped column names in file order, repeated by the failed-row export), `status` (`QUEUED`, `RUNNING`, `COMPLETED`, `COMPLETED_WITH_ERRORS`, `CANCELLED`), `total_rows`, `imported_rows`, `failed_rows`, `cancelled_rows`, `opening_value` (opening stock posted so far), `chunks` (sequence of the next chunk's V86 background job, used in its deduplication key), `retries`, `background_job_id` (the latest chunk job), `created_by`, `cancelled_by`/`cancelled_at`, `finished_at`. Checks: counters never exceed `total_rows`; `cancelled_at` set exactly when CANCELLED; `finished_at` set exactly in a final status. Index `(tenant_id, created_at DESC, id DESC)` for the keyset-paged history. |
| `import_job_rows` | Every data row of the file (`PRIMARY KEY (tenant_id, job_id, line)`, `line` = spreadsheet row, header = 1): `row_key` (lower-case SKU; the row's domain commands use idempotency keys derived from job and line), `cells` (mapped values as JSON), `status` (`PENDING`, `IMPORTED`, `FAILED`, `CANCELLED`), `error_column`/`error_message` (set exactly when FAILED), `result` (item id, SKU, lot; set exactly when IMPORTED), `attempts`. Invalid rows of a file started with `acceptErrors` are stored as FAILED. Index `(tenant_id, job_id, status, line)` for the next chunk. |
| `import_job_rows_imported_guard` | `BEFORE UPDATE OR DELETE`: an IMPORTED row can never be changed, reset or deleted, so a crash, a V86 retry or a user retry cannot import it twice (no duplicate items, stock or journals). |

Processing (`admin.ImportJobService`, `ImportJobHandler` for the V86 job kind `ADMIN_IMPORT_CHUNK`): each chunk (100
rows) runs in one transaction that locks the tenant row and then the job; every row runs in a savepoint, so a failing row
is marked FAILED with its message while the others commit; the chunk's opening-stock journals post once per chunk through
the existing opening-stock path (`OpeningStockImport`, debit `RAW_INVENTORY`/`FG_INVENTORY`, credit `OPENING_EQUITY`).
An unexpected error rolls the whole chunk back and the V86 retry repeats it; after five attempts the job shows as
stalled until an administrator retries it. Each chunk checks that its run requester remains an active administrator
in the workspace. A retry records the administrator who requested that run while preserving the original creator.
`lots.expiry_date` is now filled by opening-stock and product imports (`expiry_date` column, optional).
No `/api/state` key (range 11100–11199 unused) and no demo seed (`ORDER + 1050` unused).

## Workspace theme tokens (`V110__theme_tokens.sql`, MB-3a)

| Table / change | Purpose and rules |
|---|---|
| `workspace_themes` | One row per workspace (`tenant_id` primary key, references `tenants`): `tokens` (jsonb, only the theme tokens that differ from the defaults; see the token table in [API.md](../api/API.md#workspace-theme-tokens-mb-3a-v110)), `token_schema` (catalogue version, 1), `revision` (counts changing saves, from 1; the operator reset removes the row), `updated_by` (composite foreign key to `users`), `updated_at`. No row is the default look. |
| `workspace_theme_tokens_safe(jsonb)` | Immutable check on `tokens`: an object of at most 4 KB whose every leaf is a number or a string of 1–32 letters, digits, `_` or `#` (hex colours and ids); no arrays, booleans or nulls; `colors` is an object of mode objects whose every value is a six-digit hex colour string. A second guard behind the API's catalogue validation, so no stored value can carry CSS, URLs or markup. |

MB-3c (draft, publish, history, rollback) adds a versions table keyed by `(tenant_id, revision)` and treats this row as
the published theme. The V96 `tenants.brand_color` and `tenants.brand_logo` columns are unchanged. No `/api/state`
key (range 11600–11699 unused; the tokens travel in `GET /api/auth/me`) and no demo seed (`ORDER + 1100` unused): the
demo workspace keeps the default look.

## Item suppliers, stock levels, substitutes, compatibility and lifecycle (`V111__item_suppliers_reorder.sql`, MB-6d)

| Table / change | Purpose and rules |
|---|---|
| `items` lifecycle columns | `lifecycle_status` `ACTIVE` (default) / `PHASE_OUT` / `DISCONTINUED` / `BLOCKED`, `lifecycle_reason` (1–400; CHECK `items_lifecycle_reason_required` for every status but ACTIVE), `lifecycle_replacement_id` (composite FK to `items`; CHECK: another item, only for PHASE_OUT/DISCONTINUED), `lifecycle_changed_at`, `lifecycle_changed_by` (composite FK to `users`). Partial index `items_lifecycle` on non-active rows. |
| `item_lifecycle_events` | Append-only history `(item_id, from_status, to_status, reason, replacement_item_id, changed_by, changed_at)`, `from_status <> to_status`; `item_lifecycle_events_immutable` (`reject_history_mutation()`) and `item_lifecycle_events_truncate_guard`. |
| `item_suppliers` | One row per item and supplier (`UNIQUE (tenant_id, item_id, supplier_id)`): `supplier_item_code` (1–60), `purchase_unit` (FK to `units`; the service allows the base unit or a purchase conversion), `pack_size` (> 0, purchase units per pack), `min_order_qty` (>= 0, purchase units), `agreed_price` (nullable, per purchase unit), `currency` (`^[A-Z]{3}$`), `lead_time_days` (0–365), `preferred`, `notes`, `created_by`/`updated_by` (null for migrated rows; set by the item-form sync too). Partial unique index `item_suppliers_one_preferred` (at most one preferred per item) and the deferred constraint trigger `item_suppliers_preferred_check` (`check_item_preferred_supplier()`: an item with links has exactly one preferred link at commit). `item_suppliers_identity` keeps a link's item and supplier. |
| Backfill | Every item with a V104 `primary_supplier_id` gets it as its preferred link (supplier item code = `supplier_sku`, purchase unit = base unit, workspace currency, the item's lead time); one `ITEM_SUPPLIERS_BACKFILLED` audit event per workspace. The service writes the preferred link back to `primary_supplier_id`/`supplier_sku`. |
| `item_stock_levels` | One row per stocked item and warehouse (`UNIQUE (tenant_id, item_id, warehouse_id)`), base units: `min_qty >= 0`, `reorder_point >= min_qty`, `max_qty` (> 0 and >= reorder point) and/or `reorder_qty` (> 0), at least one of them. `item_stock_levels_stocked` (`check_item_stock_level()`) refuses types without stock; `item_stock_levels_type_guard` on `items` refuses a change to a type without stock while levels exist. |
| `item_substitutes` | One-way `(item_id, substitute_item_id)` unique, not the same item, `priority` 1–99, `notes`. |
| `item_compatibility` | Either `compatible_item_id` (another item; unique index `item_compatibility_pair` on the unordered pair) or `model` (1–120; unique per item case-insensitively, `item_compatibility_model`), never both; search index on `lower(model)`; plain index `item_compatibility_item (tenant_id, item_id)` for the item's own entries. |
| `item_unit_conversions_purchase_links` (`protect_purchase_unit_conversion()`) | `BEFORE UPDATE OR DELETE` on `item_unit_conversions`: a conversion a supplier link buys in keeps its unit, factor and purchase flag ("SKU … is bought in bag from …; change that supplier link's purchase unit first"); the sales flag may change. |
| `item_is_referenced`, `item_has_history` (replaced) | The V104 setup lists gain `item_suppliers`, `item_stock_levels`, `item_substitutes`, `item_compatibility` and `item_lifecycle_events`: none of them fixes an item's SKU, unit or type. |
| `purchase_order_lines_item_lifecycle` (`check_purchase_line_lifecycle()`) | `BEFORE INSERT OR UPDATE OF item_id` on a line of an order past DRAFT: no DISCONTINUED or BLOCKED item ("SKU … is discontinued; it cannot be put on new purchase orders"). Draft lines are checked by the service, which lets a draft edit keep a line it already had. The item row is read `FOR SHARE`, so a concurrent lifecycle change waits. |
| `purchase_orders_item_lifecycle` (`check_purchase_order_lifecycle()`) | `BEFORE UPDATE OF status`: DRAFT/SUBMITTED → SUBMITTED/APPROVED share-locks the order's items, then is refused while a line names a DISCONTINUED or BLOCKED item ("Purchase order … has SKU …, which is blocked; remove the line before the order is approved"). Receipts, invoices, returns, closing and cancelling are untouched. |
| `sales_order_lines_item_lifecycle` (`check_sales_line_sellable()`) | `BEFORE INSERT OR UPDATE OF product_id` on a line of an order past DRAFT, `FOR SHARE` on the item: no BLOCKED item ("SKU … is blocked; it cannot be sold"). Draft lines, confirmation ("Sales order … has SKU …, which is blocked; remove the line before the order is confirmed") and dispatch ("SKU … is blocked; it cannot be dispatched") are checked by the service with the item share-locked. |
| `pos_sale_lines_item_lifecycle` (`check_pos_line_sellable()`) | `BEFORE INSERT` on point-of-sale lines with an item, `FOR SHARE`: no BLOCKED item, and no kit with a BLOCKED component ("SKU … in kit … is blocked; the kit cannot be sold"). The till's pricing applies the same rule to quotes, parked carts and pickup bookings. |

Reads compute reorder suggestions in Java (`sourcing.ReorderPlanner`) from `item_stock_levels` of active warehouses
(or the V4/V104 item fields for items without warehouse levels), `stock_balances` of released and quarantined lots and
open purchase-order lines (APPROVED/PARTIAL as on order, DRAFT/SUBMITTED as pending, shared over the item's warehouse
rows in code order), at most 500 lines by default (2000 at most). `/api/state` key `replenishment` at order 11700 is one
SQL aggregate of counts (`sourcing.ReplenishmentStateSections`); demo seed `sourcing.SourcingDemoSeed` at
`ORDER + 1110`. The migration sets `lock_timeout` to 30 s, like V98.
## Serial numbers and warranty (`V112__serial_numbers_warranty.sql`, MB-6b)

| Table / change | Purpose and rules |
|---|---|
| `items` serial columns | `serial_tracked` (default false), `serial_format` `ANY`/`IMEI` (default `ANY`), `warranty_months` (1–120) and `warranty_type` `MANUFACTURER`/`SELLER`, both set or both null (CHECK `items_warranty_terms_pair`). CHECK `items_serial_tracked_stocked`: only stocked types (`item_type_is_stocked`). Trigger `item_serial_settings_guard` (`protect_item_serial_settings()`): tracking needs a `COUNT` base unit with 0 decimals; it cannot be switched off while any unit is not `SCRAPPED` (a sold unit may still come back); the format is fixed once the item has units. |
| `serial_registrations` | Serials captured on one lot, in one go or in parts (index `serial_registrations_lot`; no longer unique per lot), `quantity` 1–500 (at most the lot's unregistered stock, checked by the service under the unit locks), item and warehouse of the lot; a return without a receipt that brings back an unknown serial also writes one, on its restock lot. Posted history (`reject_history_mutation()` on UPDATE, DELETE, TRUNCATE). |
| `serial_units` | One physical unit: `UNIQUE (tenant_id, item_id, serial_no)` (unique per item), `serial_no` normalised (`^[A-Z0-9._/-]{1,60}$`), `status` `IN_STOCK`/`RESERVED`/`SOLD`/`RETURNED`/`DEFECTIVE`/`SCRAPPED`, `warehouse_id` (CHECK `serial_units_one_location`: null exactly when SOLD), `lot_id` **NOT NULL** (the lot whose stock the unit is: registration lot, the destination lot of a transfer, the restock lot of a return; kept while SOLD, and the till issues exactly these lots), `imei` (true when the item's format is IMEI; set at insert and frozen), `registration_id`, `reserved_transfer_id` (CHECK `serial_units_reservation`: set exactly when RESERVED), `version`. **Partial unique index `serial_units_imei (tenant_id, serial_no) WHERE imei`: an IMEI belongs to one unit in the workspace, whatever the SKU.** Indexes on serial, `(item, warehouse, status)`, `(lot, status)`, `(created_at, id)` and RETURNED/DEFECTIVE. Trigger `serial_unit_place` (`check_serial_unit_place()`, insert and changes of lot, warehouse or status): the lot is of the unit's item and, unless SOLD, in the unit's warehouse; on insert `imei` matches the item's format. Trigger `serial_unit_guard` (`protect_serial_unit()`): never deleted; item, serial, registration and creation frozen; SCRAPPED final; status moves only `IN_STOCK → RESERVED/SOLD/DEFECTIVE/SCRAPPED`, `RESERVED → IN_STOCK`, `SOLD → RETURNED/IN_STOCK`, `RETURNED → IN_STOCK/DEFECTIVE`, `DEFECTIVE → IN_STOCK/SCRAPPED`; the warehouse changes only with a transfer (`RESERVED → IN_STOCK`) or a sale/return; the lot changes only with a transfer (`RESERVED → IN_STOCK`) or when leaving SOLD (return, post-void); SOLD needs an open `serial_sales` row and leaving SOLD needs it closed; bumps `version` and `updated_at`. Deferred constraint trigger `serial_unit_event_recorded`: at commit every version has its event (`seq = version`). TRUNCATE guard. |
| `serial_unit_events` | Append-only history per unit: `UNIQUE (tenant_id, unit_id, seq)`, `event` (`REGISTERED`, `TRANSFER_RESERVED`, `TRANSFER_RELEASED`, `TRANSFERRED`, `SOLD`, `SALE_VOIDED`, `RETURNED`, `STATUS_CHANGED`, `WARRANTY_CUSTOMER_LINKED`), from/to status, warehouse, reference, source type/id, note (≤ 400), actor. `reject_history_mutation()` on UPDATE, DELETE, TRUNCATE. |
| `serial_sales` | One unit sold on one till receipt line: `UNIQUE (tenant_id, pos_sale_line_id, unit_id)`, customer, `sold_on` (business date); closed once with `ended_at`, `ended_by`, `end_reason` `RETURNED`/`VOIDED` and `pos_return_id` (CHECK `serial_sales_end_shape`). **Partial unique index `serial_sales_one_open (tenant_id, unit_id) WHERE ended_at IS NULL`: a unit has at most one open sale**, so two registers cannot sell the same serial even outside the API. Trigger `serial_sale_guard`: never deleted; only the closing columns change, once. TRUNCATE guard. |
| `warranty_registrations` | The warranty registered with a sale (`UNIQUE (tenant_id, serial_sale_id)`): terms copied from the item (`warranty_type`, `months`), `starts_on` (sale business date), `ends_on` (CHECK `warranty_registrations_period`: `starts_on + months − 1 day`, month ends clamp as in `java.time`), customer id/name/phone, `status` `ACTIVE`/`VOID` with `void_reason` `RETURNED`/`VOIDED` and `voided_at` (CHECK `warranty_registrations_void_shape`). Trigger `warranty_registration_guard`: never deleted; VOID final; unit, sale and terms frozen; the customer changes only while ACTIVE. TRUNCATE guard. |
| `serial_transfer_units` | Units assigned to a draft stock transfer line: composite FK `(tenant_id, transfer_id, line_no)` to `stock_transfer_lines`, `UNIQUE (tenant_id, transfer_id, unit_id)`. Trigger `serial_transfer_unit_guard`: rows are inserted or deleted only while the transfer is a DRAFT, never updated. TRUNCATE guard. |

No ledger reasons or journal accounts: stock and money still move only through the existing receipt, transfer and till
postings; serial units follow them through `serials.SerialHooks` (till sale, return, post-void; transfer post and
cancel), and the till issues a tracked line from its units' lots (`PosLedger.issueFrom`). The migration starts with
`SET LOCAL lock_timeout = '30s'` (it alters `items`). All six tables are in `PostedHistoryTruncationTest`'s guarded
list. State key `serials` (order 11800; ADMIN, WAREHOUSE, QUALITY, SALES). Demo seed `serials.SerialDemoSeed` at
`DemoSeed.ORDER + 1120`.
## Client modules (`V113__client_modules.sql`, MB-0h)

The V42 core is split: **Base** (`CORE`, always on: overview, products and the item master, settings and
administration, users, partners, taxes, approval policies, units, lookups, Ask ERP) and three optional modules,
`INVENTORY` (lots, ledger, adjustments, counts, receipt inspections), `WAREHOUSE` (requires Inventory: creating and
editing warehouses, transfers, warehouse access per user) and `MANUFACTURING` (requires Inventory: orders, planning,
BOMs, routings, shop floor, work centers, costing and the cost register). The catalog (`entitlements/modules.json`)
now lists each module's `requires` and a display `group`; `SALES_PROCUREMENT`, `QUALITY` and `POS` require Inventory,
`MAINTENANCE`, `SCHEDULING_PERFORMANCE`, `TELEMETRY` and `WORKFORCE` require Manufacturing. Every plan, workspace set
and provisioning request is checked against the requirements (409 `MODULE_DEPENDENCY`).

| Table / change | Purpose and rules |
|---|---|
| `subscription_plans_modules_check` | Extended in place (V84 pattern) with `INVENTORY`, `WAREHOUSE`, `MANUFACTURING`. |
| backfill | Every existing plan, the protected `STANDARD` plan included, gets the three modules (appended), so no workspace loses anything. Workspaces without a subscription keep `STANDARD` (everything). |
| `workspace_modules` | One row per workspace whose modules the operator chose: `tenant_id` (primary key, FK `tenants`), `modules` (optional codes; `NULL` = follow the plan again), `revision` (≥ 1, +1 per change, never reset; the operator's `expectedRevision`), `template_plan_id` (FK `subscription_plans`, the plan copied by apply-template, only with `modules`), `reason` (5–400), `updated_by` (FK `platform_operators`), `updated_at`. `workspace_modules_modules_check` allows the same codes as plans. Written only by operator commands (`OperatorModules`, provisioning); `BEFORE DELETE` row and `BEFORE TRUNCATE` statement guards (`reject_history_mutation()`) stop a lost row from widening a workspace back to its plan's modules. |
| `workspace_plan(tenant, day)` | Same signature and plan resolution; `modules` is now `COALESCE(workspace_modules.modules, plan.modules)`. Seat limit and trial still come from the plan, so `enforce_seat_limit` and the trial rules are unchanged. |

Design: the per-workspace set **persists** across plan edits and plan changes until the operator chooses *use plan*
(`modules = NULL`); a workspace that never had a set follows its plan, later edits included. Turning a module off only
hides its pages and state sections and refuses its routes (403 `MODULE_NOT_ENTITLED`); no data is deleted, and turning
it on again shows everything as before. History of changes is in the platform audit and the workspace's own audit
trail (`WORKSPACE_MODULES_CHANGED`, before/after), so there is no separate history table. The runtime role's grants
come from the `afterMigrate` callback (MB-1b), which already covers new tables. `/api/state` answers `[]` instead of
omitting `orders`, `machines`, `boms`, `bomLines`, `mrp`, `trend`, `lots`, `inspections`, `sales` and `purchases`
when their module is off (the web types them as required arrays). No new `/api/state` key (range 11900–11999 unused);
demo seed `ClientModulesDemoSeed` at `DemoSeed.ORDER + 1130` (templates `RETAIL_POS` and `RETAIL_POS_WAREHOUSE`, the
`trial` persona's workspace on `RETAIL_POS`).

## Table classification (MB-1a)

Every table and view is classified exactly once in [TABLE_CLASSES.md](TABLE_CLASSES.md) (plan section 5): class
(`platform-owned` 13, `global` 1, `tenant-owned` 218 tables and 3 views at V114), kind, tenant column (`tenant_id`,
nullable `tenant_id`, or `via <parent>` for the two child tables without their own column), RLS state, history guards,
personal data, retention and the creating migration. Its hand-over section lists the tables MB-1c and MB-1e must treat
specially (pre-sign-in lookups, nullable tenant, cross-workspace workers, operator writes into workspaces, functions
that read tenant tables). No migration: MB-1a adds checks only.

- `scripts/table-classes.mjs` (`npm run check:tables`, CI step *Check table classification*) compares the register
  with the migration files without a database.
- `TableClassificationTest` compares it with the migrated catalogue and fails on an unclassified or stale table, a
  relation with `tenant_id` (or a foreign key to, or view over, a tenant-owned table) that is not tenant-owned, a
  tenant-owned table with neither `tenant_id` nor a tenant-owned parent, row-level security half on, an `enforced`
  row the catalogue does not show (enabled, forced, exactly one permissive policy with section 5's expression), or
  guards that differ from `pg_trigger`. Once MB-1c creates `app_current_tenant()`, every tenant-owned table without
  enabled and forced RLS fails (plan section 5).

## Daily reconciliation (MB-27f, slot V119 unused)

No migration: the report reads existing tables only (`journal_entries`/`journal_lines`, `stock_ledger`,
`stock_balances`, `lots`, the receivables and payables documents and allocations, `pos_sales`, `pos_returns`,
`pos_sale_tenders`, `pos_refunds`, `pos_sessions`, `pos_session_counts`, `pos_cash_movements`, `tax_lines`,
`serial_units`, `serial_sales`, `warranty_registrations`) through the existing indexes
(`journal_entries_tenant_posting`, `journal_entries(tenant_id, created_at DESC, id DESC)`, `tax_lines_tenant_period`,
`stock_ledger_reference_reason`). Nothing is stored: the `/api/state` key `reconciliation` (12100) keeps its summary in
an in-memory cache per workspace, keyed by the newest journal entry dated on or before the day.

## Cake orders, reservation expiry and partial collection (`V115__pos_cake_production.sql`, reserved as V106)

`pos_pickup_orders` gains `customer_reference`, `cake_details` (jsonb: event, design, flavour, size, allergens),
`production_at` (at or before `pickup_at`), `maker_id` (a user of the tenant), `cake_stage` (`AWAITING_PRODUCTION`,
`IN_PRODUCTION`, `READY`; cakes only), `version` (optimistic concurrency), `expires_at` (reservations only, at or
after `pickup_at`) and `cod_delivery_id` (reserved for V116). The V89 status checks are replaced: status is `OPEN`,
`COLLECTED`, `CANCELLED` or `EXPIRED`; an expired booking has a deadline and no closer.

`pos_pickup_lines` (tenant-owned, business): one row per saved cart line (`line_no` = its 1-based position),
`ITEM` or `CHARGE`, with `booked_quantity`, `collected_quantity`, `released_quantity` (collected + released never above
booked) and `booked_amount` (the line's share of the booked total; null on V89 bookings with several lines until
their first partial collection). `pos_pickup_collections` (tenant-owned, history, append-only with a TRUNCATE guard):
one row per collection sale (`UNIQUE (tenant_id, sale_id)`), its sequence, whether it completed the booking, the
collected `lines` (jsonb), the `booked_value` of those units and the deposit it applied.

The migration builds lines for every existing booking from its saved cart (collected bookings fully collected,
cancelled ones released) and records each collected booking's sale as its one final collection, with the deposit its
checkout applied (the lesser of the advance and the sale total). Payment figures are projections over the deposit
receipt, the collection sales, POS returns and receivables refunds; nothing is stored twice.

## Cash on delivery (`V116__pos_cod_deliveries.sql`, reserved as V107)

Accounts: the migration seeds `COD_RECEIVABLE` (asset: what customers owe on delivered orders), `COURIER_CUSTODY`
(asset: cash couriers collected and still hold) and `COURIER_FEES` (expense) for every tenant, through
`seed_pos_cod_accounts()` and the `tenant_pos_cod_accounts` trigger. `pos_payment_methods` and `pos_sale_tenders`
accept type `COD`; a `COD` method always posts to `COD_RECEIVABLE`, and no method may post to `COURIER_CUSTODY`.
`pos_overrides` accepts the `COD_REMITTANCE` action.

`pos_cod_couriers` (reference): a courier per workspace, unique by name. `pos_cod_deliveries` (history, append-only):
one delivery of an open pickup with recipient, phone, address (personal data), promised time and the goods total
it was planned at; inserting it assigns the pickup (`pos_pickup_orders.cod_delivery_id`), which the till then refuses
to collect, cancel or expire. `pos_cod_events` (history): the numbered status log (`DISPATCHED`, `FAILED`, `REFUSED`,
`DELIVERED`, `RETURNED`, `CANCELLED`; no event means planned), checked by `check_pos_cod_event()` for transitions and
times; event 1 fixes the courier and tracking reference, `DELIVERED` may carry a `proof` reference, and `DELIVERED`,
`RETURNED` and `CANCELLED` release the pickup. `pos_cod_handover_lines` and `pos_cod_custody` (history): the pickup
lines (by pickup line number) and lots handed to the courier, written only in the dispatch transaction.

`pos_cod_sales` (history): the POS sale of a delivered order and its COD amount, written only in the transaction that
records `DELIVERED` and only when it equals the sale's COD tenders. `pos_cod_collections` (history): cash a courier
collected (`CODC-…`, posting date, journal entry), never more than the customer still owes, by the delivery's
courier; `pos_cod_collection_reversals` (history): one per collection no remittance has settled. `pos_cod_remittances`
(history): cash a courier handed over in a till shift (`CODR-…`): gross (the collections settled, checked by a
deferred trigger against its lines), fee, received, `variance = received − (gross − fee)`, `variance_reason` and
`override_id` (both required with a fee or a variance), the cash-in movement when cash was received, and the journal
entry; the reference is unique per courier. `pos_cod_remittance_lines` (history): the part of each collection a
remittance settles, never above what the courier still holds. `pos_cod_quarantine` (history): damaged units of a
returned delivery moved from a courier lot into a new QUARANTINE lot.

Balances are projections: customer due = COD amount − active collections; with the courier = active collections −
remittance lines; nothing is stored twice.

## Lot expiry on transferred and received lots (`V117__restore_transferred_lot_expiry.sql`, Bakery POS inventory)

No schema change: `lots.expiry_date` (V84) already exists. A warehouse transfer copies it to the destination lot and
goods receipts now record the supplier's date on the quarantined lot.

Data repair for transfers posted before the copy existed: a recursive walk over `POSTED` `stock_transfers` whose line,
source lot (in the from-warehouse) and destination lot (in the to-warehouse, `source_type='TRANSFER'`,
`source_id` = source lot) agree on tenant and item gives each undated destination the date of its nearest dated
ancestor. A date already recorded on a destination is kept and anchors its own onward moves; lots without such a line
are not touched. Only `expiry_date` changes, so balances, ledger, serial units, journals and the MB-27f checks are as
before. A lot whose restored date has passed is no longer sold or held at the till (pickup collection releases its hold
and issues from unexpired lots). One `LOT_EXPIRY_RESTORED` audit event per workspace gives the number of lots dated,
how many are already past their date and up to 20 lot numbers.

## Companies and memberships (`V121__company_layer.sql`, MB-28a)

A **company** is a legal entity inside a tenant (workspace): `companies(id, tenant_id, code, name, legal_name, active,
created_*, updated_*)`, `UNIQUE(tenant_id, code)`. Every tenant has a **primary company** whose id equals the tenant id
(code `MAIN`); the migration creates it for every existing tenant and the trigger `a0_tenant_primary_company` for every
new one. The primary company is never deactivated (`companies_primary_active`); companies are never deleted
(`company_guard`).

`company_memberships(tenant_id, company_id, user_id, role)` (primary key `(company_id, user_id)`) gives a user a role
in a company; MB-2a/EP-3 attach persons and permission sets here. `users.default_company_id` (NOT NULL, the primary company for every
existing user; for a new user the creating administrator's session company) is the user's **home company**. The
trigger `users_home_membership` keeps the home membership's role equal to `users.role`, so a user with one membership
behaves exactly as before; `company_membership_guard` refuses removing the home membership or changing its role there.
A sign-in starts in the home company; `POST /api/auth/company` switches to another active membership.

**Company scope.** Each company-owned table carries `company_id text NOT NULL` with the composite foreign key
`(tenant_id, company_id) → companies(tenant_id, id)`, backfilled to the primary company. The API sets the database
setting `app.company_id` to the session company (`platform.CompanyContext` on every borrowed connection;
`Store.lock` transaction-local for every command: the actor's company, or the primary company for an actor without one,
such as a demo seed or a system job). SQL functions:

| Function | Purpose |
|---|---|
| `in_company(company_id)` | The read scope used in every query of a company-owned table (`AND in_company(x.company_id)`): true for the session company's rows, and for every row when no session company is set (reads outside a request and outside a command: demo seed checks, start-up jobs, migrations). True for a null argument, so it never turns an outer join into an inner one. Inlined by the planner. |
| `session_company()` | The session company or null. |
| `company_fill()` | `BEFORE INSERT` trigger `a0_company_fill` (enabled `ALWAYS`, so it also runs with `session_replication_role = replica`): a child row takes its parent document's company (trigger arguments name the parent table and column); a root row the session company, else the primary company. A row naming another company than its parent's, or inside a session another company than the session's, is refused (*"A record of one company cannot be added to a document of another company"*). |
| `keep_company_id()` | `a0_company_fixed`: a row never changes company (not a lifecycle guard; the table keeps its own rules). |

`journal_entry_open_period()` (closed periods and closed fiscal years, V79), `financial_period_outside_closed_year()` and
`protect_period_close_signoff()` now compare periods and fiscal years of the row's company;
`customer_open_balance()` (credit exposure) and `customer_dunning_hold()` count the session company only.
Per-company keys: `financial_periods` primary key `(tenant_id, company_id, end_date)` (and `period_closings` references
it with its company), `approval_policies` `(tenant_id, company_id, document_type)`, `tax_settings`
`(tenant_id, company_id)`, `sales_credit_settings` (the credit policy) `(tenant_id, company_id)`; `period_close_signoffs`
unique per company, period and task; `fiscal_years` unique per company and start or end date (the start month,
`fiscal_year_settings`, stays one per workspace, and a closed year of any company locks it); `import_batches` unique per company, kind and file content (the same opening stock
file can be imported into each company once; import numbers stay unique per tenant); the partial unique indexes
`period_close_overrides_open` and `dunning_holds_one_active` include `company_id`.

**Table classification.** `CompanyScopeScanTest` reads this classification from the migrations (every table that gets a
`company_id`) and fails when a SQL literal reads one without `in_company`.

| Classification | Tables | Parent (child rows take its company) |
|---|---|---|
| Company-owned: ledger and periods | `journal_entries`, `journal_lines`, `manual_journals`, `manual_journal_lines`, `financial_periods`, `period_close_signoffs`, `period_closings`, `period_close_overrides`, `fiscal_years`, `fiscal_year_closings`, `fiscal_year_closing_lines` | lines → their entry or journal; closings → fiscal year; closing lines → closing |
| Company-owned: receivables | `customer_invoices`, `customer_invoice_lines`, `customer_credit_notes`, `customer_credit_note_lines`, `customer_receipts`, `customer_receipt_allocations`, `customer_refunds`, `customer_write_offs`, `dunning_runs`, `dunning_letters`, `dunning_letter_lines`, `dunning_blocks`, `dunning_disputes`, `dunning_holds` | lines, allocations, letters → their document; disputes → invoice |
| Company-owned: payments (V127) | `payment_intents`, `payment_payouts` | — |
| Company-owned: payables | `supplier_invoices`, `supplier_invoice_lines`, `supplier_invoice_expense_lines`, `supplier_debit_notes`, `payment_runs`, `supplier_payments`, `supplier_payment_lines`, `payable_allocations`, `supplier_refunds`, `supplier_write_offs`, `wht_certificates` | lines → invoice or payment; certificates → payment |
| Company-owned: sales | `sales_orders`, `sales_order_lines`, `deliveries`, `customer_returns`, `sales_credit_overrides` | lines, overrides → order; deliveries → lot; returns → delivery |
| Company-owned: procurement | `purchase_orders`, `purchase_order_lines`, `receipts`, `supplier_returns` | lines, receipts → order; returns → receipt |
| Company-owned: stock | `lots`, `stock_balances`, `stock_ledger`, `reservations`, `stock_adjustments`, `stock_adjustment_lines`, `stock_transfers`, `stock_transfer_lines`, `stock_counts`, `stock_count_lines` | balances, ledger → lot; reservations → order; lines → their document |
| Company-owned: production | `manufacturing_orders`, `order_materials`, `production_actuals`, `mo_operations`, `mo_operation_time_logs`, `mo_operation_reports` | → manufacturing order |
| Company-owned: quality and recalls | `inspections`, `inspection_measurements`, `inspection_readings`, `ncrs`, `ncr_dispositions`, `rework_orders`, `rework_materials`, `rework_lot_links`, `capas`, `capa_ncrs`, `capa_actions`, `recalls`, `recall_suspects`, `recall_lots`, `recall_shipments`, `recall_customers`, `recall_holds` | inspections → lot; measurements → inspection; dispositions, rework → NCR; CAPA lines → CAPA; recall rows → recall |
| Company-owned: configuration and tax | `approval_policies`, `sales_credit_settings` (credit policy), `tax_settings` (registration: TIN, VAT filing, SSCL activity, regime, defaults), `tax_lines` (tax register), `tax_regime_applications`, `tax_schedule_exports`, `import_batches` (import history) | — |
| Company-owned: audit | `audit_events` (the trail of each company; tenant-level actions are recorded in the session company) | — |
| Tenant-shared master data | `items`, `item_categories`, `item_templates`, `item_unit_conversions`, `item_barcodes`, `units`, `partners`, `partner_withholding`, `boms`, `bom_lines`, `routings` and their operations, alternates and defaults, `skills`, `user_skills`, `defect_codes`, `inspection_plans`, `inspection_characteristics`, `gl_accounts` (one chart), `tax_codes`, `tax_components`, `tax_rate_versions`, `dunning_levels`, `period_close_tasks` (one checklist) | — |
| Tenant-level plant (shared work centers) | `factories`, `warehouses`, `machines`, `shift_*`, `work_center_calendars`, `maintenance_*`, `downtime_events`, `machine_*`, `oee_day_snapshots`, `telemetry_observations`, `schedule_*` (one published schedule per tenant) | — |
| Tenant-level settings and platform | `tenants`, `users` (each with a home company, `default_company_id`; Administration → Users manages the accounts whose home is the session company), `user_site_grants`, `user_warehouse_grants`, `inventory_settings`, `maintenance_settings`, `idempotency_keys` (a key is recorded with its company outside the primary company, so it never replays across companies), `outbox_events`, `security_events`, `sign_in_*`, `mfa_recovery_codes`, licence, subscription and platform tables | — |

The plant-level engines read manufacturing orders of every company sharing the work centers: the scheduler's inputs
(one schedule run plans the whole plant), OEE and its quality losses per work center, the routing usage count and the
busy checks of a work center (Shop floor start, maintenance start). What they show of another company is reduced to
booked time (Gantt `COMPANY` blocks, capacity load) or "another company"; its orders, operations and pins are left
out of every schedule list and answer 404. `CompanyScopeScanTest` lists those reads exactly.

```mermaid
erDiagram
    tenants ||--|{ companies : "primary company id = tenant id"
    companies ||--o{ company_memberships : members
    users ||--o{ company_memberships : "role per company"
    companies ||--o{ users : "home company"
    companies ||--o{ sales_orders : owns
    companies ||--o{ journal_entries : owns
    companies ||--o{ financial_periods : owns
    companies ||--o{ approval_policies : owns
    companies ||--o{ tax_settings : owns
```

**Migration (V121 on a live database).** Additive. For each existing tenant it creates the primary company and a home
membership per user with the user's role (`CompanyMigrationTest`: V119 with data, then V120, then V121; every row of
the 86 company-owned tables backfilled to the primary company). The backfill runs with each table's enabled triggers off
and restores each trigger's exact state (enabled, `ALWAYS`, `REPLICA` or disabled). Row-level security (MB-1c, V120)
forced on a table applies to the migration role too, so V121 lifts `FORCE` from each table it changes (`users` and the
86 company-owned tables) just before its own statements, for the backfill and the new foreign keys' validation, and
forces all of them again at the end of the same transaction; tables it does not change keep `FORCE` throughout
([RLS.md](../security/RLS.md)). The helper functions are dropped. `companies` and `company_memberships` are enabled,
forced and get the plain `tenant_isolation` policy (TABLE_CLASSES.md `enforced`). The primary company of a new
workspace is written by the `tenants` trigger inside the new workspace's context (`TenantSetup`), and the home
membership by the `users` triggers in the context of the request or seed that writes the user.

**Workspace-level in MB-28a (not company-owned yet).** POS (registers, shifts, sales, returns, pickups, cake orders, COD,
transfers), bank accounts and bank reconciliation, workforce, serial numbers, sourcing, costing, product imports, document
snapshots and backdating requests keep `tenant_id` only; their reads of company-owned tables are company-scoped.
Making them company-owned (and per-company numbering, MB-11b; branches, departments and cost centres, MB-28b;
site-correct stock, MB-28c) is follow-up work.

## Unit barcodes (`V122__unit_barcodes.sql`, Choice Of Collection)

A unit's own barcode is its V112 serial (`serial_units.serial_no`, format `ANY`); codes scanned in or generated
(in-store EAN-13, prefix `29`) are registered on the product's stock without a unit through `serial_registrations`, so
the V112 tables, triggers and till hooks are unchanged. Unit codes are kept unique across the workspace's units and
`item_barcodes` by the commands under the workspace lock (V112 itself keeps a serial unique per item). Like the other
serial tables, `serial_unit_labels` is workspace-level in MB-28a (no `company_id`).

| Table | Purpose and rules |
|---|---|
| `serial_unit_labels` | One row per unit whose label was printed: `PRIMARY KEY (tenant_id, unit_id)`, composite FKs to `serial_units` and `users` (`last_printed_by`), `first_printed_at`, `last_printed_at` (CHECK not before the first), `print_count` > 0; a reprint updates the row. No row = not yet printed. Not part of the unit's versioned history (printing changes neither status nor place). Row-level security as every tenant table since V120 (`tenant_isolation`, enabled and forced). |

No ledger reasons, journal accounts or `/api/state` key (range 12400–12499 unused); no demo seed (`ORDER + 1220`
unused). Audit `UNIT_CODES_ADDED`, `UNIT_CODES_GENERATED`, `UNIT_LABELS_PRINTED`.

## Bake plan and recipe margins (`V125__bake_plan_recipe_margins.sql`, Phase C8+C10)

Every table carries `tenant_id`, composite foreign keys, a `tenant_id`-led index and the V120 `tenant_isolation`
policy (ENABLE + FORCE). The plans are company-owned (MB-28a: `company_id`, `company_fill` trigger, reads through
`in_company`); recipes, prices, the calendar, history, cost snapshots and alerts are workspace-level like the item
master they describe.

| Table | Purpose and rules |
|---|---|
| `bake_settings` | One row per workspace (`PRIMARY KEY tenant_id`): `history_weeks` 2–12 (default 6), `buffer_pct` (10), `trend_cap_pct` (25), `sold_out_uplift_pct` (10), `margin_threshold_pct` 0–95 (25), `cost_method` `LATEST`/`AVERAGE`/`STANDARD`, the bake `warehouse_id` (null = the first active till register's warehouse, else a finished-goods warehouse). |
| `bake_category_thresholds` | A product category's own target margin (`PRIMARY KEY (tenant_id, category_id)`). |
| `bake_recipes` | A product's recipe (`PRIMARY KEY (tenant_id, item_id)`): `batch_quantity`, `round_to` (null = a whole batch), labour and overhead per batch, `shelf_life_days`, `section` on the baker's sheet, `planned` (false for a sub-recipe), `active`, `version` (optimistic concurrency). |
| `bake_recipe_lines` | Ingredients per batch in the ingredient's base unit; an ingredient with its own recipe is a sub-recipe (cycles refused by the command). |
| `bake_ingredient_prices` | Supplier prices per base unit from a date (append-only history; the latest effective price is the `LATEST` cost when newer than the last receipt). |
| `bake_calendar_days` | `PRIMARY KEY (tenant_id, day)`: `kind` `POYA`/`HOLIDAY`/`EVENT`/`CLOSED`, `label`, `multiplier` 0–5 (0 exactly when closed). |
| `bake_sales_history` | Daily sales imported from an earlier till (`PRIMARY KEY (tenant_id, item_id, day)`), read with the POS sales. |
| `bake_plans` | Company-owned: one plan per company, warehouse and day that is not cancelled (`bake_plans_one_per_day`), `number` `BKP-…`, status `CONFIRMED → BAKED` or `CANCELLED`, `version`, `bake_kind` `RECORDED`/`ORDERS`, `bake_value`, `reviewed_at` (sold-out review the day after). |
| `bake_plan_lines` | Company-owned (filled from the plan): suggested and planned quantity, the reasoning text, `baked_quantity`, `bake_value`, the output lot, the production order, and after the day `sold_quantity`/`leftover_quantity`/`sold_out`. |
| `recipe_cost_snapshots` | A product's cost, price and margin each time it changed (the sparkline), with the cause. |
| `margin_alerts` | One `OPEN` alert per product at most (`margin_alerts_one_open`), updated while open, `RESOLVED` with `resolved_at` when the margin recovers or the recipe goes. |

Ledger reasons `BAKE_CONSUMPTION` and `BAKE_OUTPUT` (lots with `source_type = 'BAKE'`); journals at cost from the
ingredient accounts to finished goods, reference = the plan number (see `services/erp-api/README.md`). State key
`bakery` (12700). Audit `BAKE_PLAN_CONFIRMED`, `BAKE_PLAN_REVISED`, `BAKE_PLAN_CANCELLED`, `BAKE_RECORDED`,
`BAKE_PRODUCTION_ORDERED`, `BAKE_PURCHASE_DRAFTED`, `BAKE_DAY_SAVED`, `BAKE_DAY_REMOVED`, `BAKE_SETTINGS_SAVED`,
`SALES_HISTORY_IMPORTED`, `RECIPE_SAVED`, `RECIPE_REMOVED`, `INGREDIENT_PRICE_RECORDED`, `MARGIN_THRESHOLD_SAVED`,
`MARGINS_RECOMPUTED`, `MARGIN_ALERT_RAISED` and `MARGIN_ALERT_RESOLVED`; each is also an outbox event, so the
notifications centre can deliver `MARGIN_ALERT_RAISED` without depending on this package.

## Offline till (`V123__pos_offline_till.sql`)

The till sells without the server and syncs later (`docs/security/OFFLINE_TILL.md`). An imported sale is an ordinary
`pos_sales` row posted by the online checkout path; two tables keep what the offline path adds.

| Table | Purpose and rules |
|---|---|
| `pos_sales` (new columns) | `offline_no` (unique per workspace), `offline_sold_at` (when it was rung up), `settled_after_close` (its cash settled a counted shift's over); `receipt_no` is null for an offline sale (one series per sale: online number or offline number, `pos_sales_one_series`); the three offline columns never change after insert (`pos_sales_offline_fixed`); a sale settled after the count is an offline sale (`pos_sales_after_close_offline`). |
| `pos_offline_blocks` | Offline receipt number ranges per register, device and user: at most 1 000 numbers, never overlapping on a register (guard trigger), `ACTIVE` or `RETIRED` (a new block retires the device's previous one for that user), `last_used_no` only moves forward and stays inside the range, `queued` and `reported_at` as the device last reported. Never deleted; truncate refused. |
| `pos_offline_sales` | Every offline sale received, as rung up (`payload` jsonb with the cart, pack prices and tenders, idempotency key, offline number, `sold_at`, device, pack version), `status` `POSTED` (with `sale_id`) or `HELD`, `conflicts` jsonb array, `review_status` `NONE`/`OPEN`/`RESOLVED` (a held sale is always reviewed; closing a held sale without posting needs a note), received/posted/resolved by and at. Guard trigger: never deleted, the rung-up columns fixed, a posted sale final, a closed review final; truncate refused. |

Both tables have the V120 tenant policy (`tenant_isolation`, enabled and forced) and are workspace-level in MB-28a (no
`company_id`, like the other `pos_*` tables). No new ledger reasons or accounts: a sale settled after the count posts
its cash tender to `CASH_OVER_SHORT` instead of `POS_CASH`. No `/api/state` key (range 12500–12599 unused); no demo
seed (`ORDER + 1230` unused). Audit `POS_OFFLINE_BLOCK_RESERVED`, `POS_OFFLINE_SALE_FLAGGED`, `POS_OFFLINE_SALE_HELD`,
`POS_OFFLINE_SALE_POSTED`, `POS_OFFLINE_REVIEW_RESOLVED`.

## Notifications centre (`V124__notifications_centre.sql`)

Seven tenant-owned tables, each with `tenant_id`, composite foreign keys, a tenant-led index and the V120
`tenant_isolation` policy (ENABLE + FORCE). No provider credential is stored: providers and secrets come from the
server's configuration (`app.notifications.*`, docs/deployment/NOTIFICATIONS.md). Addresses are normalised (phones to
E.164, e-mail domains lower-cased) and hashed per workspace (`sha256(tenant|address)`) wherever a lookup is needed.

| Table | Purpose and rules |
|---|---|
| `notification_settings` | One row per workspace (`PRIMARY KEY tenant_id`): sender name, SMS sender ID (`^[A-Za-z0-9][A-Za-z0-9 .-]{0,10}$`), reply-to, default language `en`/`si`/`ta`, owner phone (E.164) and e-mail for the daily summary, summary time (default 21:00) and reminder time (10:00, Asia/Colombo), hourly limits per channel (200 SMS, 200 WhatsApp, 500 e-mail; 1–10,000), `version`. No row = defaults. |
| `notification_event_channels` | `PRIMARY KEY (tenant_id, event_key, channel)`, `enabled`: which customer and owner events send on which channel. No row = off. |
| `notification_templates` | A workspace's own wording, `PRIMARY KEY (tenant_id, event_key, format, language)`; `format` `TEXT` (SMS and WhatsApp) or `EMAIL`; a subject exactly for e-mail; body up to 5,000 characters; an approved WhatsApp template name (`^[a-z0-9_]{1,120}$`) for text only. No row = the built-in template (`notifications/templates.json`). |
| `notification_messages` | The delivery log and queue: event, channel, audience (`CUSTOMER`, `OWNER`, `ACCOUNT`, `TEST`), source (type, id, reference), `dedupe_key` unique per workspace (event, channel, occurrence and recipient hash), partner, recipient hash and masked form, language, subject, body, WhatsApp template and values, `sensitive`, status `QUEUED → RETRYING → SENT / FAILED / SKIPPED` with a reason code, attempts (bounded by `max_attempts` 1–10), deferrals for the hourly limit, next attempt, provider and its message id, last error (code and short reason, at most 300 characters). CHECKs: a final message has `finished_at`, a SENT one `sent_at`, a FAILED or SKIPPED one a reason, and a final message keeps no recipient, body or values; an open one has them. Trigger `notification_message_guard` (`protect_notification_message()`): a final message never changes; identity, recipient hash and creation time are fixed; attempts never go down. |
| `notification_opt_outs` | Numbers and e-mail addresses that receive no customer messages: `address_kind` `PHONE`/`EMAIL`, `address_hash` unique per workspace, masked form, optional partner and reason, who and when. |
| `notification_customer_prefs` | `PRIMARY KEY (tenant_id, partner_id)`: a customer's message language. No row = the workspace default. |
| `notification_dev_inbox` | What the development provider received (demo, development and tests only; empty in production): message (unique), channel, full recipient, sender, subject, body, WhatsApp template, provider message id. |

No ledger reasons, journal accounts or `/api/state` key (range 12600–12699 unused). Demo seed
`NotificationDemoSeed` at `ORDER + 1240`. Audit `NOTIFY_SETTINGS_SAVED`, `NOTIFY_EVENT_SAVED`, `NOTIFY_TEMPLATE_SAVED`,
`NOTIFY_TEMPLATE_RESET`, `NOTIFY_TEST_SENT`, `NOTIFY_OPT_OUT_ADDED`, `NOTIFY_OPT_OUT_REMOVED`, `NOTIFY_SUMMARY_SENT`,
`NOTIFY_CUSTOMER_SAVED` and `POS_RECEIPT_SENT` (addresses masked).

## Shop servers (`V126__shop_servers.sql`, Phase A3)

A shop server is this application running on a PC in a shop (`app.edge.enabled=true`) for one site of a workspace;
`docs/deployment/SHOP_SERVER.md` has the design. The cloud keeps four tenant-owned tables; the shop-server mode keeps
its own `edge_*` tables in its local database (platform-owned: an installation runs for one workspace, and they stay
empty in the cloud).

| Table | Purpose and rules |
|---|---|
| `shop_servers` | One per site (non-revoked), named per workspace: `status` `PENDING` (a pairing code's hash and expiry), `PAIRED` (the device credential's SHA-256 only; host and time of pairing) or `REVOKED` (who, when, why; final). Last heartbeat, address, version, queue length, oldest queued sale and the cloud outage the shop server reports; `connectivity` `UNKNOWN`/`ONLINE`/`OFFLINE` with `offline_since`; the heartbeat watch's sequence and pending flag; last sync. Guard trigger: never deleted, site and creator fixed, revoked final, the credential set only by pairing and cleared only by revoking; truncate refused. |
| `shop_server_blocks` | The V123 offline receipt blocks reserved for a shop server (block, register); the V123 import accepts a forwarded sale numbered from them. Immutable; truncate refused. |
| `shop_server_syncs` | One per forwarding run (`run_key` unique per shop server): `RUNNING`, then `FINISHED` with sent, posted, flagged, held and refused counts and the outage it followed. A finished run is final. |
| `shop_server_forwards` | Which offline sale (`pos_offline_sales`, unique) arrived in which run. Immutable. |
| `edge_link` | The shop server's single pairing row: workspace, shop server, site, cloud address, cloud state `ONLINE`/`OFFLINE`/`REVOKED` and since when, last contact, heartbeat and sync (with its summary), the cloud's minimum version and `update_required`, last error. The credential itself is a file in the data folder, never in the database. |
| `edge_registers` | The site's registers: the cloud's offline pack (`pack` jsonb, version, time), the shop block (`block_id`, first, last) and `next_no`, the next number not yet handed to a till. |
| `edge_device_blocks` | The 100-number parts of the shop block handed to a till device and user, `ACTIVE` or `RETIRED`, the last number the till used and its reported queue. |
| `edge_sales` | Every offline sale a till handed to the shop server, in arrival order (`seq` identity): the till's idempotency key (unique) and payload hash, number (unique per register), cashier, device, body, `QUEUED`, `FORWARDED` (with the cloud's answer) or `REFUSED` (a 4xx from the cloud, with its reason), attempts. |
| `edge_unit_claims` | A unit code (item, serial) a till's cart took: one till at a time across the shop, released when the cart is abandoned (15 minutes) and kept once the sale is queued, until the cloud has it. |
| `edge_sessions` | Sessions the cloud confirmed for a workspace user who sells (SHA-256 of the session cookie and of its CSRF token, user, role), so the shop server can answer the tills while the cloud is unreachable. |
| `edge_sync_runs` | The shop server's own forwarding runs and their summary. |

The four `shop_server*` tables have the V120 tenant policy (`tenant_isolation`, enabled and forced) and are
workspace-level (no `company_id`, like `pos_*`). `/api/state` key `shop_servers` at 12800 (12801–12899 unused); demo
seed `ShopServerDemoSeed` at `ORDER + 1260` (Choice Of Collection's "Front shop server", online, two finished runs). Audit
`SHOP_SERVER_CREATED`, `SHOP_SERVER_PAIRING_CODE_ISSUED`, `SHOP_SERVER_PAIRED`, `SHOP_SERVER_REVOKED`,
`SHOP_SERVER_OFFLINE`, `SHOP_SERVER_ONLINE`, `SHOP_SERVER_SYNCED` (each also an `outbox_events` row of that type).
`SHOP_SERVER_OFFLINE` is also the V124 owner event `OWNER_SHOP_SERVER_OFFLINE` (outbox consumer
`NOTIFICATIONS_SHOP_SERVERS`; `notification_messages` with source type `SHOP_SERVER`).
Background job kind `SHOP_SERVER_WATCH` (the heartbeat watch).

## Payments (`V127__payments.sql`, Phase B4)

PayHere payment links, LankaQR at the till and card terminal batches (MB-20c, MB-27d), sandbox and test only. Design and
threat model: `docs/security/PAYMENTS.md`.

| Table | Purpose and rules |
|---|---|
| `payment_intents` | One row per online (`PAYHERE`) or QR (`LANKAQR`) payment, company-owned. `purpose` `DEPOSIT` (a `pos_pickup_orders` cake order or booking, also a COD order paid ahead), `INVOICE` (`customer_invoices`) or `POS_SALE` (`pos_sales` and its V118 `pos_bank_transfers` row, LankaQR only), each with exactly its own reference (CHECKs). `amount` > 0 and `currency` never change. `status` `CREATED` → `PENDING` → `SUCCEEDED` / `FAILED` / `EXPIRED` / `REFUNDED`, enforced by `protect_payment_intent` (a PayHere success is accepted after a failure or expiry; `REFUNDED` is final; what the provider confirmed is final once succeeded; never deleted). PayHere rows keep `token_hash` (SHA-256 of the link token, unique; the token is never stored), `link_version`, `expires_at` and the customer; the provider's payment id (unique per workspace and provider), method, paid amount and currency; `receipt_id` and `entry_id` exactly when succeeded or refunded; `attention` `ORDER_CLOSED`, `AMOUNT_MISMATCH`, `DUPLICATE_PAYMENT` or `CHARGEBACK`; refund reference, note, by and at; `payout_id`. One open link (`CREATED`, `PENDING`, `FAILED`) per order and per invoice (partial unique indexes). No card data. |
| `payment_intent_events` | Append-only history of every intent: `source` `COMMAND`, `WEBHOOK`, `PUBLIC`, `TILL` or `TRANSFER`, `outcome` `CHANGED` (exactly when the status changed), `NOTED`, `IGNORED` or `REJECTED`, from and to status, the provider's status and amount, a detail, the actor. `provider_event_key` (PayHere payment id and status) is unique per workspace, so a duplicate notification is recorded once. |
| `payment_payouts` | A PayHere payout received in a bank account, company-owned: `gross` = `fees` + `net`, the bank account and its ledger code, the payout reference (once per workspace and provider), the number of intents, its journal entry. Immutable. |
| `payment_settings` | One row per workspace: payment links on or off, the deposit percentage (above 0, at most 100; default 50), link validity (1 to 720 hours; default 72), and the LankaQR merchant data from the acquiring bank (account template tag 26 to 51, network identifier, merchant ID, name up to 25 and city up to 15 printable characters, MCC, static code only) with the BANK method that carries it, which must verify its transfers (V118; trigger `payment_settings_lankaqr_method`). LankaQR cannot be on without all of the merchant data. |
| `pos_register_methods` | The payment methods a register takes; a register without rows takes every active method (as before V127). |
| `pos_card_settlements` | A card terminal's end-of-day batch per register and business date: terminal ID, batch number, batch total and count, the till's card total and count when recorded, `difference` = batch − till, `status` `MATCHED` (difference 0), `DIFFERENCE` (with a note) or `SUPERSEDED` (by a recount; one current row per register and day), `source` `MANUAL` (or `TERMINAL` for a future ECR import). Only ever superseded, never changed or deleted. |
| `pos_sale_tenders` (new columns) | `card_brand` (VISA, MASTERCARD, AMEX, UNIONPAY, JCB, DISCOVER, DINERS, LANKAPAY, OTHER) and `terminal_id`, card tenders only, fixed after insert like the V84 columns. |

**LankaQR follows its transfer.** A tender on the LankaQR method opens a V118 pending transfer; the trigger
`pos_bank_transfer_lankaqr_intent` records a `PENDING` `LANKAQR` intent in the same transaction, and
`pos_bank_transfer_lankaqr_status` moves it with the transfer (verified → `SUCCEEDED`, rejected → `FAILED`, expired →
`EXPIRED`, refunded → `REFUNDED`), with an event each time.

**Ledger.** Two system accounts per workspace (seeded for existing workspaces and by the `tenants` trigger
`tenant_payment_accounts`): `ONLINE_PAYMENT_CLEARING` (ASSET) and `PAYMENT_PROVIDER_FEES` (EXPENSE). A PayHere intent
posts only when it succeeds: a customer receipt Dr `ONLINE_PAYMENT_CLEARING` / Cr `ACCOUNTS_RECEIVABLE` (the invoice)
or `CUSTOMER_ADVANCES` (a deposit, which becomes the order's advance). A payout: Dr the bank account (net), Dr
`PAYMENT_PROVIDER_FEES` (fees) / Cr `ONLINE_PAYMENT_CLEARING` (gross). A refund recorded after the PayHere portal
reverses the invoice receipt or refunds the deposit through receivables, crediting `ONLINE_PAYMENT_CLEARING`. LankaQR
posts as any V118 bank transfer. MB-27f adds `POS_CARD_SETTLEMENT` (each recorded batch against the till's card
payments as they stand) and `ONLINE_PAYMENTS_UNSETTLED` (the clearing account against succeeded intents not paid out
or refunded).

**Security.** All six tables have the V120 tenant policy (`tenant_isolation`, enabled and forced). `payment_intents`
also has an owner-only `platform_access` `SELECT` policy for the two reviewed definer functions
`workspace_of_payment_link` and `workspace_of_payment_order` ([RLS.md](../security/RLS.md)). `payment_intents` and
`payment_payouts` are company-owned (`a0_company_fill`, `a0_company_fixed`); the other four are workspace-level like the
other `pos_*` tables. No `/api/state` key (range 12900–12999 unused). Demo seed `CakeRBakersPaymentsDemoSeed` at
`ORDER + 1270`. Audit `PAYMENT_SETTINGS_SAVED`, `POS_REGISTER_TENDERS_SAVED`, `PAYMENT_LINK_ISSUED`,
`PAYMENT_LINK_RENEWED`, `PAYMENT_LINK_CANCELLED`, `PAYMENT_PENDING`, `PAYMENT_SUCCEEDED`, `PAYMENT_FAILED`,
`PAYMENT_NOTIFICATION_REJECTED`, `PAYMENT_CHARGEBACK`, `PAYMENT_REFUND_RECORDED`, `PAYMENT_PAYOUT_RECORDED`,
`POS_CARD_SETTLEMENT_RECORDED`.

## Waste and expiry control (`V128__waste_expiry_control.sql`, Phase C9)

Every table carries `tenant_id`, composite foreign keys, a `tenant_id`-led index and the V120 `tenant_isolation`
policy (ENABLE + FORCE). Waste records, their lines and the expiry alerts are company-owned (MB-28a: `company_id`,
`company_fill` trigger from the record or the lot, reads through `in_company`); settings and markdown rules are
workspace-level like the price book, and `pos_markdown_lines` like the till sales they belong to.

| Table | Purpose and rules |
|---|---|
| `waste_settings` | One row per workspace (`PRIMARY KEY tenant_id`, absent = defaults): the shop `warehouse_id` (else the bake warehouse, else the first register's), `expiry_days` 0–365 (7), `heavy_waste_pct` (15: a day whose waste reached this share of what was made is not lifted as a sell-out by the bake plan), `suggest_at` (17:00) and `suggest_margin_pct` (20) for the markdown hints. |
| `waste_expiry_days` | A product category's own expiry alert window (`PRIMARY KEY (tenant_id, category_id)`); sub-categories inherit the nearest. |
| `markdown_rules` | `kind` `EVENING` (from `starts_at`, until `ends_at` or the end of the day) or `DAY_OLD` (`extra_days` 1–3 more days for carried-over stock, optional window); one product (`item_id`) or one category (`category_id`), `percent` (0, 90], `active`, `version`. One active rule of a kind per product or category (`markdown_rules_one_active`); a product's own rule beats its category's, the nearest category its parents. |
| `waste_records` | Company-owned. `number` `WS-…` (`LEFTOVERS`: the leftovers screen, stock and journal posted) or `WSH-…` (`IMPORTED` paper waste book, one per day, nothing posted); `business_date`, `warehouse_id`, `notes`, totals `waste_quantity`, `waste_value`, `markdown_quantity`, `kept_quantity`. |
| `waste_record_lines` | Company-owned (filled from the record). `action` `WASTE` (with `reason` `EXPIRED`/`DAMAGED`/`QUALITY`/`STAFF_MEAL`/`DONATED`/`RETURNED`, `unit_cost`, `value`), `MARKDOWN` (`rule_id`, `markdown_pct`, `sellable_until`) or `KEEP` (`sellable_until`); `last_day` the lot's last sellable day before. A lot is carried over (MARKDOWN or KEEP) once (`waste_record_lines_one_carry_over`). |
| `pos_markdown_lines` | One row per till sale line a markdown priced (`PRIMARY KEY (tenant_id, sale_id, line_no)`): `kind` `EVENING`/`DAY_OLD`/`BOTH`, the rules, `evening_quantity`, `day_old_quantity` (base units), `label` and `discount_amount` (already inside the line's discount). |
| `stock_expiry_alerts` | Company-owned (filled from the lot). One alert per lot and expiry date (`UNIQUE (tenant_id, lot_id, expiry_date)`): `quantity`, `value`, `alert_days`, `status` `OPEN` → `CLEARED` (lot empty, expired or its date moved). |

Ledger reason `WASTE`; journal Dr `WASTE_EXPENSE` (new system account, seeded by `seed_waste_accounts` and the trigger
`tenant_waste_accounts`) / Cr the inventory account, reference = the record number (see `services/erp-api/README.md`).
A carry-over moves the lot's `expiry_date`. Partial index `lots_tenant_expiry` on `lots (tenant_id, expiry_date)` for
the expiry scan. State key `waste` (13000). Background job `WASTE_EXPIRY_SCAN` (07:00 daily per workspace, booked by
the settings and the scan). Outbox consumer `NOTIFICATIONS_STOCK_EXPIRY` (`STOCK_EXPIRING` → the owner's message).
Audit `WASTE_RECORDED`, `WASTE_HISTORY_IMPORTED`, `MARKDOWN_RULE_SAVED`, `WASTE_SETTINGS_SAVED` and `STOCK_EXPIRING`.

## Online cake orders (`V131__cake_portal.sql`, Phase C11)

Five tenant-owned tables with the V120 tenant policy (enabled and forced); requests and their photos and history are
permanent records.

| Table | Contents |
|---|---|
| `cake_portal_settings` | One row per workspace: `enabled`, `slug` (unique across workspaces, the `/order/<slug>` address), `share_version` and `share_token_hash` (SHA-256 of the HMAC share token; a new version retires the old link), `shop_name`, `intro`, `register_id` (the shop whose cake orders the requests become), pickup rules (`lead_days`, `max_days_ahead`, `open_days` as ISO weekdays, `opens_at`, `closes_at`, `slot_minutes` 15/30/60), `daily_limit`, `hourly_limit`, the deposit (`deposit_kind` PERCENT or FIXED, `deposit_percent`, `deposit_fixed`), message rules (`message_max`, `message_price`), `payhere`, `transfer_method_id` (a V118 bank method) and `bank_instructions`. |
| `cake_portal_products` | The cakes on the page: `code` (unique per workspace), `name`, `description`, `item_id` (its image shows on the page), `lead_days` (else the shop's), `options` (jsonb price list: `sizes` with `price` and an optional `quantity` of the linked item for the bake plan, `shapes`, `flavours`, `fillings`, `icings` with `extra` and an icing `colour`), `active`, `sort_order`. Never deleted. |
| `cake_portal_requests` | One customer request: `number`, `status` (`REQUESTED`, `CHANGE_PROPOSED`, `AWAITING_DEPOSIT`, `CONFIRMED`, `DECLINED`, `CANCELLED`; an open one past its pickup reads `EXPIRED` without a write), the cake and `selection` as priced, `message`, `notes`, `pickup_at` (Colombo wall-clock time), the customer (`customer_name`, `customer_phone` E.164, `customer_email`, `language`), `quoted_total`, `price`, `deposit_amount`, the proposal (`proposed_price`, `proposed_pickup_at`, `proposal_note`, by and at), the decision (`decision_note`, by and at), `accepted_by`/`accepted_at` and `partner_id` (the customer, created or matched by phone on acceptance), `status_token_hash` (SHA-256 of the status token, unique), the customer's transfer report, and once confirmed `paid_via` (PAYHERE or BANK_TRANSFER), `receipt_id`, `pickup_id` (the cake order, once per order) and `statement_line_id` (once per line). `protect_cake_portal_request` fixes what was asked and the allowed moves (see `services/erp-api/README.md`). |
| `cake_portal_photos` | Up to three reference photos per request: `position` 1–3, `content_type` (JPEG, PNG or WebP by the bytes), `image` (≤ 300 KB), `width`, `height`, `sha256`. Immutable. |
| `cake_portal_events` | The request's history: `kind` (`SUBMITTED`, `ACCEPTED`, `PROPOSED`, `PROPOSAL_ACCEPTED`, `PROPOSAL_REJECTED`, `DECLINED`, `CANCELLED`, `PAY_LINK`, `TRANSFER_REPORTED`, `CONFIRMED`), from and to status, note, actor (null for the customer). Immutable. |

`payment_intents` gains `portal_request_id` (foreign key to the request, fixed once set by `payment_intent_portal_fixed`)
and the purpose `PORTAL_DEPOSIT` (exactly with a request), which a PayHere link may pay; one open link per request
(`payment_intents_one_open_portal`). A success records the receipt into `ONLINE_PAYMENT_CLEARING` as the customer's
advance and books the cake order; a bank transfer verified by Finance records it from the bank account. The booked
order is an ordinary `pos_pickup_orders` row of kind `CAKE` with one open-price `ONLINE_CAKE` charge line.

**Security.** Two `SECURITY DEFINER` functions find the workspace of the public pages: `workspace_of_cake_portal(slug,
share_hash)` (enabled pages only) and `workspace_of_cake_request(token_hash)`; each reads through an owner-only
`platform_access` `SELECT` policy on `cake_portal_settings` and `cake_portal_requests` ([RLS.md](../security/RLS.md)).
State key `cake_portal` (13300). Outbox consumer `NOTIFICATIONS_CAKE_PORTAL`. Audit `CAKE_PORTAL_SETTINGS_SAVED`,
`CAKE_PORTAL_LINK_ROTATED`, `CAKE_PORTAL_PRODUCT_SAVED` and `CAKE_REQUEST_RECEIVED`, `_ACCEPTED`, `_DECLINED`,
`_CHANGE_PROPOSED`, `_CHANGE_ACCEPTED`, `_CHANGE_REJECTED`, `_CANCELLED`, `_TRANSFER_REPORTED`, `_TRANSFER_VERIFIED`,
`_CONFIRMED`.

## Branches and wholesale (`V132__branches_wholesale.sql`, C12; MB-28b/28c)

Every new table carries `tenant_id`, composite foreign keys, a `tenant_id`-led index and the V120 `tenant_isolation`
policy (ENABLE + FORCE). Branches, departments, cost centres, branch orders, transfers (with their lines and lots),
standing orders and wholesale orders are company-owned (MB-28a: `company_id`, `company_fill` from the parent, reads
through `in_company`); price lists and the wholesale customer row follow their partner and the price book. The company
stays a permission scope: RLS stays on `tenant_id`.

| Table | Purpose and rules |
|---|---|
| `branches` | One branch per site (`UNIQUE (tenant_id, site_id)`, its own id): `code` (`MAIN` for the first site, `Bnn` after; unique per workspace), `name`, `kind` `SHOP`/`CENTRAL`/`SITE`, `address`, `phone`, `opening_hours` jsonb `{mon: {open, close}, …}`, `receipt_prefix` (unique when set; each till's prefix at the branch starts with it), `stock_warehouse_id` (where its till sells from; else the site's first register's warehouse, else its first finished-goods warehouse), `transit_warehouse_id` (made on the first transfer to it), `supplied_by` (its central bakery), `is_default` (one per workspace), `active`. The migration backfills one branch per existing site (a site with an active till becomes a `SHOP` on the till's warehouse); trigger `site_branch` adds one for every new site. `branch_of_warehouse(tenant, warehouse)` names a warehouse's branch. |
| `departments`, `cost_centres` | Optional dimensions (`code` unique per workspace, optional `branch_id`; a cost centre's optional `department_id`). `journal_lines` and `manual_journal_lines` gain nullable `branch_id`, `department_id`, `cost_centre_id` (foreign keys; existing lines unchanged). |
| `pos_price_entries.branch_id` | A till price for one branch (CHECK: not with `register_id`); the version index includes it. |
| `branch_orders`, `branch_order_lines` | A shop's daily order to its central bakery: `number` `BO-…`, `branch_id`, `supplier_branch_id`, `delivery_date`, `status` `DRAFT` → `SUBMITTED` → `DISPATCHED` → `RECEIVED` or `CANCELLED` (one open order per branch and day); lines one per product. |
| `branch_transfers`, `branch_transfer_lines`, `branch_transfer_lots` | `number` `BT-…`, from and to branch, optional `branch_order_id`, `status` `DRAFT` → `DISPATCHED` → `RECEIVED` or `CANCELLED`, the warehouses used, `dispatched_value`, `received_value`, `loss_value`, who and when; lines with `quantity`, `dispatched_quantity`, `received_quantity`, `short_quantity`, `damaged_quantity`, `reason` (required when anything is short or damaged), values; lots: source lot, in-transit lot, received lot, quantities. |
| `price_lists`, `price_list_lines` | Trade price lists (`code` unique per workspace); lines per product and `min_quantity` (unique) with `unit_price`. |
| `wholesale_customers` | `PRIMARY KEY (tenant_id, customer_id)` on a CUSTOMER partner (whose `payment_days` and `credit_limit` are the terms): `price_list_id`, supplying `branch_id`, `delivery_address`, `delivery_notes`, `active`. |
| `standing_orders`, `standing_order_lines` | `number` `STO-…`, customer, `weekdays` int[] (1 Monday … 7 Sunday), `start_date`, `end_date`, `active`; lines per product. |
| `wholesale_orders` | One per wholesale `sales_orders` row: customer, branch, `delivery_date`, `status` `HELD`/`OPEN`/`DELIVERED`/`INVOICED`/`CANCELLED`, `total`, the credit override (`override_reason`, by, at), `delivery_note` (`DN-…`, unique), `invoice_id`, `standing_order_id` (unique with the day: a standing order makes a day's order once), `created_by` nullable (the daily job). |

Ledger reasons `BRANCH_DISPATCH`, `BRANCH_IN_TRANSIT`, `BRANCH_TRANSIT_OUT`, `BRANCH_RECEIPT`, `BRANCH_SHORT`,
`BRANCH_DAMAGED`; journal Dr `TRANSFER_LOSS` (new system account, seeded by `seed_transfer_loss_accounts` and the
trigger `tenant_transfer_loss_accounts`) / Cr the inventory account for losses only. State keys `branches` (13400) and
`wholesale` (13450). Background job `WHOLESALE_STANDING_ORDERS` (14:00 daily per workspace). Audit `BRANCH_CREATED`,
`BRANCH_UPDATED`, `BRANCH_PRICE_SAVED`, `DEPARTMENT_*`, `COST_CENTRE_*`, `BRANCH_ORDER_*`, `BRANCH_TRANSFER_*`,
`PRICE_LIST_SAVED`, `WHOLESALE_CUSTOMER_SAVED`, `STANDING_ORDER_SAVED`, `WHOLESALE_ORDER_CREATED`,
`WHOLESALE_ORDER_HELD`, `WHOLESALE_CREDIT_OVERRIDE`, `WHOLESALE_DELIVERED`, `WHOLESALE_INVOICED` and
`WHOLESALE_ORDER_CANCELLED`.

## Shop start packs (`V133__shop_start_packs.sql`, D15)

A shop start pack is a V83 industry package of format version 2 (`bakery-shop`, `grocery-shop`, `pharmacy`,
`phone-electronics`): its `shop` block names the shop type, pages, overview cards, receipt texts, team roles, the Sri
Lanka tax regime version and category expiry alerts, and its items carry a sale price, quick-key group, reorder levels,
tax code, storage, serial format and warranty, and the prescription and no-discount flags. Applying one runs the V83
apply; every record is made by its own domain command.

| Table or change | Purpose and rules |
|---|---|
| `industry_package_objects` | Sections gain `TAXES`, `PRICES`, `REORDER_RULES`, `TILL`, `EXPIRY_ALERTS` and `SHOP_PROFILE`; object kinds gain `TAX_REGIME`, `POS_PRICE`, `REORDER_RULE`, `POS_REGISTER`, `EXPIRY_ALERT` and `SHOP_PROFILE`. New `sample` boolean (CHECK: only on an `ITEM`), with a partial index: the sample products the Shop type screen removes in one click (deactivated, till prices ended, quick keys removed; nothing deleted). |
| `shop_profiles` | `PRIMARY KEY (tenant_id)`: `shop_type`, `package_code`, `package_version`, `package_name`, `application_id` (the apply that set it), `features` text[] (`BAKE_PLAN`, `WASTE`, `BRANCHES`, `WHOLESALE`: pages left out leave the navigation only), `overview_cards` text[], `receipt_header`, `receipt_footer` (400 each), `roles` jsonb (the suggested team), created and updated by and at. |
| `item_sale_controls` | `PRIMARY KEY (tenant_id, item_id)`: `prescription_required`, `no_discount` (the till treats the product's discount limit as 0 %), updated by and at. |

Both new tables carry the V120 `tenant_isolation` policy (ENABLE + FORCE). State key `start_pack` (13500). Audit
`SHOP_PROFILE_SET`, `SHOP_FEATURES_UPDATED`, `START_PACK_SAMPLES_REMOVED`, `ITEM_SALE_CONTROLS_SET` and
`WASTE_EXPIRY_ALERTS_ADDED`.

## Receipt language (`V135__receipt_language.sql`, B6a)

| Table or change | Purpose and rules |
|---|---|
| `pos_registers` + `receipt_language text` | The language the register prints customer receipts in: `EN` (default, also for existing registers, so they print as before), `SI` (Sinhala), `TA` (Tamil) or `EN_SI` (English with Sinhala beside it). NOT NULL, CHECK in the four codes. Set by managers on the register (`receiptLanguage`), read by the till with the register (`receipt_language`) and kept in the offline till's register copy; the register audit row carries the before and after. |

Receipts, returns, the drawer slip and the printer test print as HTML through the browser and the operating system's
printer driver, so Sinhala and Tamil letters come from the computer's system fonts; nothing sends raw ESC/POS code
pages. The till's interface language (English, Sinhala or Tamil) is a per-device choice in the browser and is not
stored in the database. No state key and no new table.
