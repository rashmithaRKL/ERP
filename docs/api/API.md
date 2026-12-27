# HTTP contract

Base: `/api`, same origin. Machine-readable OpenAPI: `.openapi/openapi.json` in the repository root.

Authentication uses an HTTP-only session cookie. Fetch `GET /auth/csrf` to receive `{token,headerName}` and attach that header on every unsafe request, including login/logout. Form login is `POST /auth/login` with URL-encoded `email` and `password`; it answers `{authenticated:true, mfaRequired, mustChangePassword}` and records the account's last sign-in. V17: when the account has two-step sign-in on, `mfaRequired` is `true`, the last sign-in is not yet recorded and the session waits for the code step (see Two-step sign-in below). Only active accounts can sign in. Refresh the CSRF token after login/logout. `GET /auth/me` returns the authenticated identity and organization plus `mustChangePassword`, `lastLoginAt` and `passwordChangedAt`; V17 adds `mfaEnabled`, `mfaEnabledAt`, `mfaRequired` (the policy requires two-step sign-in for this account), `recoveryCodesLeft` (0 when off), `mfaPending` (the code step of this sign-in is still due) and `mfaSetupRequired` (a password session of an account the policy requires to use two-step sign-in, without it set up). The explicit demo profile additionally supports `POST /auth/demo?role=admin|planner|warehouse|operator|quality|maintenance|finance|scoped|platform|trial` (V24 adds `finance`; V37 `scoped`, the warehouse-scoped persona; V42 `platform`, the demo platform operator, and `trial`, the trial workspace administrator); this returns 404 outside demo (409 when an administrator deactivated that persona).

Every authenticated request is revalidated against the account (`platform.SessionGuard`): a deactivated account, or a session older than the account's last password reset/change, is signed out (401 on that request); a role or name change made by an administrator applies to the user's next request. While `mustChangePassword` is true (after an administrator reset, and for accounts created through `POST /users`), every route except `/auth/me`, `/auth/csrf`, `/auth/config`, `/auth/logout`, `/auth/password`, `/health` and the public V97 activation routes answers 403 `{"message":"Change your temporary password to continue","code":"PASSWORD_CHANGE_REQUIRED"}`. V17 adds two more gates, checked before (`MFA_REQUIRED`) and after (`MFA_SETUP_REQUIRED`) the password-change gate; see Two-step sign-in.

**Read access (EP-1a).** Every `GET` under `/api` has an explicit role allow-list in `platform.ReadAccess`, derived from the pages each role can open in the web app (`roles` in `routes.tsx`) and the reads those pages make; ADMIN reads everything except the operator console. A read outside the list, and a `GET` endpoint without any rule (deny by default), answers 403 `{"message":"Your role cannot view this information"}` before the controller runs (after the subscription and warehouse-scope checks). Domain services keep their own, sometimes narrower, checks. Reads one page makes for another page's records stay open to that page's roles: `/purchases/orders/{id}` for the Payables roles (invoice matching), `/items/{id}/units` and `/items/{id}/convert` for the Sales and Purchasing roles, `/item-categories`, `/skills/mine`, `/schedule/next`, `/schedule/orders/{id}`, `/performance/oee`, `/maintenance/machines/**`, `/maintenance/work-orders/{id}` and `/telemetry/observations` for every role (work-center and order drawers), `/tax/codes` and `/tax/settings` for every page that edits a taxed document, `/sales/credit/customers/{id}` for the Receivables roles (the statement's credit panel) while `/sales/credit-policy` is read on Administration (ADMIN). **Cost and value fields** (`platform.FieldAccess`; the proposed table is in `docs/FEATURES.md`, Role access matrix) are left out of every JSON response, `/state` and the assistant included, for roles that may not see them: the key is absent, not zero. `/state` sections follow `ReadAccess.STATE`: a section outside the role's pages is left out, except `sales`, `purchases`, `mrp`, `boms` and `bomLines`, which stay as empty lists so older clients keep working.

| Method | Path | Purpose |
|---|---|---|
| POST | `/auth/password` | `{currentPassword, newPassword}` (16–128 characters, not the email address, not the current password); any signed-in role; clears `mustChangePassword`, signs out the user's other sessions and keeps this one (new session id); audited `PASSWORD_CHANGED`. Wrong current password → 409; after 5 wrong current passwords within 15 minutes the account's further attempts (even correct ones) get 429 until the oldest failure is 15 minutes old (V9; in memory per process, like the login limit); a successful change clears the failures |

All business mutations require a unique `Idempotency-Key` header; keep it across retries of the **same** request. Different payload/action with the same key returns 409. Body decimal values may be JSON strings to avoid browser floating-point conversions. Responses use six-decimal PostgreSQL numeric values; UI quantities are display-only. Record IDs are opaque strings. Tenant IDs in request JSON are not accepted or used for authorization.

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/state?days=7|14|30|90` | Tenant read snapshot; all signed-in roles; financial aggregates PLANNER/ADMIN (V24: and FINANCE); V24 `accounting` attention counts ADMIN/FINANCE only (`awaiting_approval`, `awaiting_my_approval`, `drafts`, `needs_review`, up to five `awaiting` journals); V26 `receivables` attention counts ADMIN/FINANCE/SALES only (see Receivables); V46 `receivables_settlement` ADMIN/FINANCE only (see Customer refunds and write-offs); EP-1a: every section follows `ReadAccess.STATE` (see Read access above) and cost and value fields are omitted for roles without them |
| GET | `/approval-policies` | V9: `{items:[{documentType, approvalRequired, amountThreshold, approverRoles}]}` for `MANUFACTURING_ORDER`, `PURCHASE_ORDER`, `STOCK_ADJUSTMENT` and (V24) `MANUAL_JOURNAL`, (V27) `SUPPLIER_PAYMENT` and (V46, last) `CUSTOMER_WRITE_OFF` (built-in default when none is stored); all roles, so screens show approve buttons to the approver roles |
| GET | `/manufacturing/orders?status=&q=&limit=&before=` | V9: manufacturing orders, newest first, keyset-paged (`limit` 1–200, default 25). `status`: `all` (default), a group `active` (not completed/closed/cancelled), `floor` (RELEASED, IN_PROGRESS, ON_HOLD, PARTIALLY_COMPLETED, QUALITY_REVIEW: the shop floor) or `production` (IN_PROGRESS, PARTIALLY_COMPLETED), or one status code; `q` matches number, product name/SKU, work center code and customer. Returns `{items, next, total, counts}`: rows have the `orders` columns of `/state` plus `parent_number`; `total` counts the filter, `counts` are the tenant's orders per status (unfiltered); all roles |
| GET | `/manufacturing/{id}` | Tenant-owned snapshot/materials/actuals/audit |
| POST | `/manufacturing` | Create snapshotted order; optional `parentOrderId` (V7) makes it a child order. V9: when the `MANUFACTURING_ORDER` approval policy needs no second person for the estimated cost (switched off, or cost at/below the threshold) the order is created APPROVED and audited `MO_AUTO_APPROVED` ("Auto-approved by policy…"); otherwise it is a DRAFT awaiting approval; PLANNER |
| POST | `/manufacturing/{id}/children` | V7: child orders for the semi-finished shortages of a DRAFT/APPROVED order `{machineId?, priority?, itemIds?}`; returns `{parentId, created, skipped}`; PLANNER |
| GET | `/manufacturing/{id}/tree` | V7: `{order, parent, ancestors, children (nested), descendants, shortages, canPlanChildren}`; all roles |
| GET | `/planning/mrp` | V7: multi-level plan `{today, summary, rows (with pegging), plannedProduction, purchases}`; ADMIN/PLANNER/WAREHOUSE |
| POST | `/manufacturing/{id}/actions/{action}` | Validated lifecycle transition; roles depend on action |
| POST | `/manufacturing/{id}/complete` | Partial/final output, scrap and actual conversion cost; OPERATOR |
| POST | `/purchases` | Original single-item contract: creates a purchase order with one base-unit line and submits it for approval; PLANNER/WAREHOUSE |
| POST | `/purchases/{id}/approve` | Independent approval (same command as `/purchases/orders/{id}/approve`); PLANNER |
| POST | `/purchases/{id}/receive` | Original single-lot receipt `{quantity, warehouseId, supplierLot, expiryDate?}` of the order's only open line; WAREHOUSE |
| POST | `/receipts/{id}/invoice` | Original whole-receipt match `{reference}` at the order price (creates a matched supplier invoice); ADMIN |
| POST | `/quality/{id}/inspect` | Finalize pending inspection `{result, notes, measurements?}`; V12: measurements are required when an inspection plan governs it, a critical characteristic out of specification fails it, and a FAILED decision raises an NCR (see Quality management below); V70: a PASSED decision on a lot under a recall hold is recorded but leaves the lot's status unchanged and the response adds `recallHold` (the recall number) — releasing the lot from the recall applies it; QUALITY |
| GET | `/quality/inspections?status=&type=&q=&limit=&before=` | V9: inspections, newest first, keyset-paged. `status` `all`/PENDING/PASSED/FAILED, `type` INCOMING/FINAL/RETURN/OPENING/REWORK (V12), `q` matches lot number, item name/SKU and notes. `{items, next, total, counts}`; rows add `sku`, `uom`, `lot_status` and `source_number` (MO, PO, SO or, V12, rework order number), and V12 `plan_id` (pending inspections governed by a plan), `ncr_id`, `ncr_number`; `counts` per status are tenant-wide; all roles |
| GET | `/reports/costs?status=&q=&limit=&before=` | V9: manufacturing cost register, newest first, keyset-paged: estimated, material, conversion, actual, WIP, finished and scrap cost per order; `status` `all`/`active`/a code, `q` matches number, product name/SKU. `{items, next, total, summary}`; `summary` = tenant-wide `{orders, estimated_cost, material_cost, conversion_cost, wip_cost, finished_cost, scrap_cost}`; ADMIN/PLANNER (V24: and FINANCE) |
| GET | `/reports/journal?account=&q=&from=&to=&postedFrom=&postedTo=&source=&limit=&before=` | V9: posted journal lines, newest entry first, debits before credits (keyset on entry `created_at, id`, line `debit, id`; `limit` default 50). `account` exact, `q` matches reference/description, `from`/`to` inclusive Asia/Colombo days the entry was recorded (400 when malformed, 409 when `to` < `from`). V24: `postedFrom`/`postedTo` filter the entries' posting dates (inclusive; 409 when reversed), `source` = `SYSTEM`, `MANUAL` or `REVERSAL` (case-insensitive; 409 otherwise); rows add `posting_date`, `source`, `reverses_entry_id` and the line `memo`. `{items, next, totals:{debit, credit}, accounts}` (`accounts` = posted account codes, first page only); ADMIN/PLANNER (V24: and FINANCE) |
| GET | `/sales/orders?status=&q=&limit=&before=` | Sales orders, newest first, keyset-paged (`limit` 1–200, default 25; `before` = previous page's `next`). `status`: `all` (default), `open` (CONFIRMED+PARTIAL) or a status code; `q` matches number, customer, customer reference, line product name/SKU. Returns `{items, next, total, counts}` (`counts` per status for the same search) |
| GET | `/sales/orders/{id}` | `{order, lines, deliveries, returns, manufacturing, lots, activity, credit}`; `lots` are released, unreserved lots of the open lines' products (FIFO); `credit` = `{limit, receivables, exceeded}` (V26: `receivables` is the customer's open balance, `customer_open_balance`; EP-1c adds `policy, open_orders, exposure, on_hold, hold_level, next_stage, blocked, overridden, overrides`); V26 `deliveries` rows add `invoice_id`, `invoice_number`, `invoice_status` of the draft or posted invoice the delivery is on |
| POST | `/sales/orders` | Create a draft multi-line order `{customerId, customerReference?, dueDate, notes?, lines:[{id?, productId, quantity, unitPrice, discountPct?, unit?}]}`; V9: `quantity`/`unitPrice` are in `unit` (default the base unit; otherwise a conversion flagged for sales or a same-kind standard unit), converted exactly to `base_quantity` (409 when not exact or not a sales unit); SALES/PLANNER |
| POST | `/sales/orders/{id}` | Replace a draft's header and lines (lines that keep their `id` keep their identity); SALES/PLANNER |
| POST | `/sales/orders/{id}/confirm` | DRAFT → CONFIRMED; returns `warnings` when open receivables (V26: the customer's open balance — invoices + delivered-not-invoiced − credit notes − receipts) + order total exceed the customer's credit limit (not blocked under the default `WARN` credit policy; EP-1c blocking policies return 409, see Ledger, period-close and credit controls); SALES/PLANNER |
| POST | `/sales/orders/{id}/cancel` | `{reason}`; DRAFT/CONFIRMED with nothing delivered and no linked MO in progress (RELEASED…QUALITY_REVIEW); returns `warnings` for linked MOs still open; SALES/PLANNER |
| POST | `/sales/orders/{id}/close` | `{reason}`; PARTIAL → CLOSED (close short); SALES/PLANNER |
| POST | `/sales/orders/{id}/lines/{lineId}/dispatch` | `{reference, lots:[{lotId, quantity}]}`; released lots of the line's product; one delivery + COGS and revenue/receivable journals per lot; WAREHOUSE |
| POST | `/sales/deliveries/{id}/returns` | `{quantity, reason}`; customer return ≤ delivered − returned: quarantine lot, reversing journals, RETURN inspection; SALES/PLANNER/WAREHOUSE |
| POST | `/sales` | Original single-item contract: creates a CONFIRMED order with one line; SALES/PLANNER |
| POST | `/sales/{id}/dispatch` | Original single-lot dispatch `{lotId, quantity, reference, lineId?}`; without `lineId` the only open line of the lot's product is used; WAREHOUSE |
| GET | `/partners?type=&q=&status=&limit=&before=` | Partner directory by name, keyset-paged; `type` CUSTOMER/SUPPLIER, `status` all/active/inactive, `q` matches name/email/phone/tax ID; rows include `open_documents` and (customers) `receivables` (dispatched net less return credits) and, since V26, `open_balance` (what the customer owes now) |
| GET | `/partners/{id}` | `{partner, documents, activity}` (last 10 orders or purchases, partner audit events) |
| POST | `/partners/{id}` | Edit name, email, phone, addresses, tax ID, payment days, credit limit (customers), active; audited; SALES(customer), WAREHOUSE(supplier), PLANNER. EP-1c: a changed `creditLimit` is ADMIN only (403 otherwise; resend the current value unchanged), audited old → new |
| POST | `/items` | Create item (`RAW_MATERIAL`/`SEMI_FINISHED`/`FINISHED_GOOD`/`PACKAGING`/`SPARE_PART` (V11: maintenance stock, never a BOM component), V104 `TRADING_GOOD`/`CONSUMABLE`/`SERVICE`/`NON_STOCK`/`DIGITAL`/`KIT`/`MADE_TO_ORDER`, any active tenant unit, optional `description`, `categoryId`, `reorderQuantity`, `leadTimeDays` and the V104 retail fields `brand`, `primarySupplierId`, `supplierSku`, `storageCondition`, `reorderPoint`, `soldAtPos`, `purchasable`; see "Retail item types and kits (V104 contract)"); PLANNER |
| GET | `/items?q=&type=&category=&active=&brand=&limit=&after=` | Item page ordered by SKU (keyset cursor `after` = `next`), `total`, type/active `facets` (all twelve types) and (V104) `brands` `[{brand, items}]`; `q` matches SKU/name/description or an exact barcode; `category` includes sub-categories (`none` = uncategorized); V104 `brand` (case-insensitive, `none` = without a brand); rows add the V104 retail fields, `stocked`, `top_category`, `subcategory` and `kit_components`; all roles |
| GET | `/items/{id}` | Item detail: usage locks (V104: `typeLocked` is computed, with `typeLockReason`), category path, units, conversions, barcodes, variant family, stock by warehouse/lot, where-used, producing BOMs, recent movements, item history; V104 `kit` (components with `available`), `kitAvailable` (whole kits) and `kitOf` (kits using the item); all roles |
| GET | `/items/{id}/movements?limit=&before=` | Stock ledger of the item, newest first, keyset cursor; all roles |
| GET | `/items/{id}/units` | Units a quantity of the item can be entered in (base, item conversions with purchase/sales flags, same-kind standard units) with factors; all roles |
| GET | `/items/{id}/convert?quantity=&unit=` | The conversion service: `{quantity, unit, factor, baseQuantity, baseUnit, baseDecimals, exact}`, half-up at the base unit's precision; 409 when no conversion exists or the quantity has more decimals than the unit allows; all roles |
| GET | `/items/by-barcode?code=` | Barcode lookup returns the item, selling unit and base quantity. A configured scale label adds `barcodeType: SCALE_WEIGHT` and a decoded `quantity`. |
| POST | `/items/{id}` | Edit (full replacement of `sku`, `name`, `description`, `categoryId`, `uom`, `standardCost`, `reorderLevel` = safety stock, `reorderQuantity`, `leadTimeDays`); SKU/base unit only while unused; audited; PLANNER |
| POST | `/items/{id}/deactivate`, `/items/{id}/activate` | Lifecycle; inactive items are rejected on new BOMs, BOM approval, MOs, purchases and sales; PLANNER |
| POST | `/items/{id}/conversions` | Set `{unit, factor, purchase, sales}` (1 unit = factor × base unit); PLANNER |
| POST | `/items/{id}/conversions/{unit}/remove` | Remove a conversion (409 while a barcode scans as that unit); PLANNER |
| POST | `/items/{id}/barcodes`, `/items/{id}/barcodes/{barcodeId}/remove` | Add `{barcode, unit?}` (unique per tenant) / remove; PLANNER |
| POST | `/items/{id}/scale-label`, `/items/{id}/scale-label/remove` | Configure or remove a weight label for an item. Save accepts `{prefix, decimalPlaces}`. ADMIN and PLANNER. |
| POST | `/items/{id}/type` | V104: `{type}`; 409 once the item has stock, documents, postings, an open pickup order, a parked sale, kit components or (to a type without stock) kit use; `{id, type, changes}`; PLANNER |
| POST | `/items/{id}/retail` | V104: full replacement of `{brand, primarySupplierId, supplierSku, storageCondition, reorderPoint, soldAtPos, purchasable}`; `{id, status, changes}`; PLANNER |
| POST | `/items/{id}/kit` | V104: `{components:[{itemId, quantity}]}` replaces a kit's components (empty clears); `{id, components}`; PLANNER |
| GET / POST | `/units`, `/units/{code}` | List; create `{code, name, kind, decimals, ratio?}`; update `{name, decimals, active}` (decimals fixed once used); PLANNER for writes |
| GET / POST | `/item-categories`, `/item-categories/{id}` | Tree-ordered list with paths and item counts; create `{name, parentId?, description?}`; update `{name, parentId, description, active}` (cycles rejected); PLANNER for writes |
| GET / POST | `/item-templates`, `/item-templates/{id}` | Variant families: list/detail; create `{code, name, description, type, uom, categoryId, attributes:[{name, values}]}`; update `{name, description, categoryId, attributes}` (attribute names fixed and used values kept once variants exist); PLANNER for writes |
| POST | `/item-templates/{id}/variants` | Generate variants `{variants:[{values:{attr:value}, sku, name?, standardCost, reorderLevel?}]}` — each becomes an ordinary item; PLANNER |
| POST | `/boms` | Draft material formula (components may be semi-finished items with their own BOM); V70 records the author in `created_by`/`updated_by`; PLANNER |
| POST | `/boms/{id}/approve` | Freeze approved revision; V7: 409 when a semi-finished component has no approved BOM or when the revision would close a cycle at any depth; V70 maker-checker: 409 when the approver is the draft's author (`created_by`) or last editor (`updated_by`), ADMIN included (also a database `CHECK`); records `approved_by`/`approved_at`; PLANNER |
| POST | `/boms/{id}/copy` | V7: `{revision}`: an APPROVED revision becomes a new DRAFT (same output, yield, components; `source_bom_id` recorded); V70: the copier is its author; PLANNER |
| POST | `/boms/{id}` | V7: replace a DRAFT's `{outputQty, yieldFactor, lines}`; approved revisions are immutable (409); V70: the editor becomes `updated_by`; PLANNER |
| GET | `/boms/{id}/explosion?quantity=` | V7: indented multi-level explosion (default quantity = base output); ADMIN/PLANNER/WAREHOUSE |
| GET | `/boms/explosion?productId=&quantity=` | V7: explosion of a product's active (latest approved) revision; ADMIN/PLANNER/WAREHOUSE |
| GET | `/boms/where-used?itemId=` | V7: multi-level where-used up to the end products; ADMIN/PLANNER/WAREHOUSE |
| GET | `/boms/compare?from=&to=` | V7: component diff of two revisions of the same product; ADMIN/PLANNER/WAREHOUSE |
| GET | `/boms/{id}/cost` | V7: standard-cost roll-up (per-unit cost per level, total, direct components); ADMIN/PLANNER/WAREHOUSE |
| POST | `/partners` | Customer/supplier; optional `phone`, `billingAddress`, `shippingAddress`, `taxId`, `creditLimit` (customers); SALES(customer), WAREHOUSE(supplier), PLANNER. EP-1c: a customer `creditLimit` is ADMIN only (403 otherwise) |
| POST | `/machines` | Register idle work center; PLANNER |
| POST | `/organization` | Update current organization/plant; ADMIN |
| POST | `/users` | Create a bcrypt-backed tenant account `{email, name, password (16–128), role}` (roles ADMIN, PLANNER, WAREHOUSE, OPERATOR, QUALITY, SALES, VIEWER, MAINTENANCE); the account must choose its own password at first sign-in; an email already in use → 409; ADMIN |

### Procurement documents (`/purchases/*`, V6)

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/purchases/orders?status=&q=&limit=&before=` | Purchase orders, newest first, keyset-paged. `status`: `all` (default), `open` (APPROVED+PARTIAL), `action` (DRAFT+SUBMITTED) or a status code; `q` matches number, supplier, supplier reference, line item name/SKU. Returns `{items, next, total, counts}`; rows carry `line_count`, `lines_received`, `progress` (average line %), summed `quantity`/`received`/`returned` with `uom` when all lines share one, `awaiting_qc` receipts and `variances` (invoices with variance) |
| GET | `/purchases/orders/{id}` | `{order, lines, receipts, invoices, invoiceLines, returns, activity, warehouses}`; lines add `outstanding`, `received_in_unit`, `awaiting_qc`, `invoiced`, `expected`; receipts add the QC decision, `invoiceable` and `returnable`; `warehouses` = active RAW warehouses for receiving |
| POST | `/purchases/orders` | Create a draft `{supplierId?, supplierReference?, dueDate, notes?, lines:[{id?, itemId, quantity, unit?, unitCost, expectedDate?}]}`; PLANNER/WAREHOUSE |
| POST | `/purchases/orders/{id}` | Replace a draft (lines that keep their `id` keep their identity); PLANNER/WAREHOUSE |
| POST | `/purchases/orders/{id}/submit` | DRAFT → SUBMITTED; needs an active supplier, at least one line and active items. V9: when the `PURCHASE_ORDER` approval policy needs no second person for the order total, the order goes straight to APPROVED (`approved_by` empty, audited `PO_AUTO_APPROVED`) and the response `status` is `APPROVED`; PLANNER/WAREHOUSE |
| POST | `/purchases/orders/{id}/approve` | SUBMITTED → APPROVED by an approver role of the `PURCHASE_ORDER` policy (default PLANNER; ADMIN always; 403 otherwise) who neither created nor submitted it (409); supplier and items must still be active |
| POST | `/purchases/orders/{id}/cancel` | `{reason}`; DRAFT/SUBMITTED/APPROVED (or PARTIAL whose receipts were all rejected) with nothing received; PLANNER, WAREHOUSE for drafts |
| POST | `/purchases/orders/{id}/close` | `{reason}`; PARTIAL → CLOSED (close short); the remainder leaves MRP supply; PLANNER |
| POST | `/purchases/orders/{id}/receipts` | `{warehouseId, deliveryNote, lines:[{lineId, quantity, unit?, supplierLot?, expiryDate?}]}`: one goods receipt (shared `GRN-…` number) into an **active RAW** warehouse; per line a quarantined lot at the line's base unit cost, a `GOODS_RECEIPT` ledger entry, Dr RAW_INVENTORY / Cr GRNI and an INCOMING inspection; WAREHOUSE |
| POST | `/purchases/orders/{id}/invoices` | `{supplierReference, invoiceDate, notes?, lines:[{receiptId, quantity, unitPrice, unit?, taxCodeId?}], dueDate?}`; FINANCE (V27) and ADMIN. `unit` is the item's base unit (default) or the order line's purchase unit (converted exactly; price per that unit, compared with the order price in that unit); `dueDate` defaults to the invoice date + the supplier's payment days (not before the invoice date, 409); input tax is calculated, recorded and posted (see Payables). Returns `{id, number, status, amount, matchedAmount, priceVariance, taxAmount, nonRecoverableTax, totalAmount, dueDate, taxWarnings}` |
| POST | `/purchases/receipts/{id}/returns` | `{quantity, reason, debitNote}`: released stock back to the supplier; WAREHOUSE |
| POST | `/purchases/recommendations` | `{lines:[{itemId, quantity, supplierId?}], dueDate?}`: draft orders from planning shortages, one per supplier; returns `{purchases:[{id, number, supplierId, supplier, lines, total}], count}`; PLANNER/WAREHOUSE |
| GET | `/purchases/receipts?status=&q=&limit=&before=` | Goods receipts; `status` `all`, `QUARANTINE`, `RELEASED`, `REJECTED` or `uninvoiced`; `{items, next}` |
| GET | `/purchases/invoices?status=&q=&limit=&before=` | Supplier invoices; `status` `all`, `MATCHED`, `VARIANCE`; `{items, next}` |
| GET | `/purchases/returns?q=&limit=&before=` | Supplier returns; `{items, next}` |
| GET | `/purchases/sources?items=a,b` | Per item: preferred supplier (the active supplier it was last ordered from; drafts and cancelled orders ignored), that line's base unit cost, standard cost and lead time |

Lifecycle: `DRAFT` (editable; the supplier may be empty, e.g. a planning draft) → `SUBMITTED` (awaiting independent approval) → `APPROVED` → `PARTIAL` → `RECEIVED`; `CANCELLED` while nothing is received; `CLOSED` short from `PARTIAL`. An incoming QC failure returns the lot to the supplier (reversing stock and GRNI exactly as before V6), takes the quantity back from the order line and reopens the order (`PARTIAL`, or `APPROVED` when nothing is left received; closed orders stay closed). Units: a line is entered in the item's base unit, an item conversion flagged for purchasing or a same-kind standard unit (`g` for a `kg` item); `UnitService.toBaseExact` converts it (a quantity that is not exact in the base unit is refused) and `base_unit_cost = unitCost / factor` (6 dp) becomes the lot cost. Inactive suppliers and items are refused on new orders, submission and approval with a 409 naming them.

Invoice matching (three-way: order price, released receipt, invoice): each line bills ≤ the receipt's open quantity (received − invoiced − returned before invoicing). Goods-received clearing is released at the receipt's posted cost (Dr GRNI / Cr ACCOUNTS_PAYABLE — the original posting); the line that invoices the rest of a receipt releases exactly the clearing left. The difference between the billed amount and that cost posts to `PURCHASE_PRICE_VARIANCE` (Dr when billed above the order price, Cr when below) against ACCOUNTS_PAYABLE, so payables equal the supplier's bill; lots and inventory are not revalued. An invoice whose unit price differs from the order or that bills less than the open quantity has status `VARIANCE` (lines show `price_variance` and `quantity_variance`). A supplier reference can be used once per supplier.

Supplier returns: only quality-released receipt lots; quantity ≤ received − returned and ≤ the lot's unreserved stock. The stock leaves at the lot's balance value (`SUPPLIER_RETURN`, a full depletion removes the exact remaining value). The part not yet invoiced reverses clearing like a QC rejection (Dr GRNI / Cr RAW_INVENTORY); the part already invoiced is settled by the debit note (Dr ACCOUNTS_PAYABLE / Cr RAW_INVENTORY). The order line's `returned` grows; received (and MRP supply) is unchanged.

```json
{"supplierId":"opaque-supplier","supplierReference":"Q-2611-04","dueDate":"2026-12-05","notes":"",
 "lines":[{"id":null,"itemId":"opaque-resin","quantity":"4","unit":"bag","unitCost":"12000","expectedDate":null},
          {"id":null,"itemId":"opaque-carton","quantity":"300","unit":null,"unitCost":"30","expectedDate":"2026-12-01"}]}
```

```json
{"warehouseId":"opaque-raw-warehouse","deliveryNote":"DN-7781","lines":[{"lineId":"opaque-line-1","quantity":"2","unit":"bag","supplierLot":"SUP-LOT-1","expiryDate":"2027-06-15"}]}
```

V117: on both receiving routes `expiryDate` is an optional calendar date in `YYYY-MM-DD` format; another format
or an impossible date is refused (400). Omission or `null` leaves the lot date unrecorded, and a retry of a request
made without it before the upgrade still matches its idempotency key. A past date can be recorded for an incoming
inspection: the receipt goes into quarantine and checkout applies its expiry rules after release.

```json
{"supplierReference":"INV-88213","invoiceDate":"2026-11-23","notes":null,"lines":[{"receiptId":"opaque-receipt","quantity":"100","unitPrice":"10.5"}]}
```

### Inventory operations (`/inventory/*`)

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/inventory/warehouses` | Warehouses with lots in stock, quarantined lots, open counts and `production_output` flag; all roles |
| POST | `/inventory/warehouses` | Create `{name, code, kind}` (kind `RAW`, `FINISHED`, `WIP`, `QUARANTINE`, `OTHER`); PLANNER/WAREHOUSE |
| POST | `/inventory/warehouses/{id}` | Edit `{name, code, kind, active}`; PLANNER/WAREHOUSE |
| GET / POST | `/inventory/settings` | Read / set `{approvalThreshold}` (default 50,000) — the threshold of the `STOCK_ADJUSTMENT` approval policy (V8; `0` when the policy has no threshold). The read also returns `approvalRequired` and `approverRoles`; set is ADMIN only and keeps the policy's other fields |
| GET | `/inventory/valuation` | Value per warehouse and quality status, and per inventory account; ADMIN/PLANNER/WAREHOUSE |
| GET | `/inventory/lots?warehouseId&itemId&status&q&includeEmpty&movable&expiry&limit&before` | Lots with balances (available = on hand − reserved) and nullable `expiry_date` in `YYYY-MM-DD` |
| GET | `/inventory/lots/{id}` | Lot with nullable `expiry_date`, movements, lots transferred from it, and inspections |
| GET | `/inventory/ledger?warehouseId&itemId&lotId&reference&q&from&to&limit&before` | Stock ledger; dates are Asia/Colombo calendar days |
| GET | `/inventory/adjustments?status&reason&q&limit&before`, `/inventory/adjustments/{id}` | Adjustments; detail adds lines, ledger, journal (ADMIN/PLANNER only) and audit events |
| POST | `/inventory/adjustments` | Draft `{reason, notes, lines[]}`; WAREHOUSE/PLANNER |
| POST | `/inventory/adjustments/{id}/post` | Post, or `APPROVAL_REQUIRED` when the `STOCK_ADJUSTMENT` approval policy asks for a second person (default: gross value above the threshold); WAREHOUSE/PLANNER |
| POST | `/inventory/adjustments/{id}/approve` | Post an adjustment awaiting approval; a person other than its creator and submitter with one of the policy's approver roles (default WAREHOUSE/PLANNER) |
| POST | `/inventory/adjustments/{id}/cancel` | Cancel a draft or an adjustment awaiting approval; WAREHOUSE/PLANNER |
| GET | `/inventory/transfers?status&warehouseId&q&limit&before`, `/inventory/transfers/{id}` | Transfers; detail adds lines, ledger pair, audit events |
| POST | `/inventory/transfers`, `/inventory/transfers/{id}/post`, `/inventory/transfers/{id}/cancel` | Draft `{fromWarehouseId, toWarehouseId, notes, lines[{lotId, quantity}]}`, post, cancel; WAREHOUSE/PLANNER |
| GET | `/inventory/counts?status&warehouseId&q&limit&before`, `/inventory/counts/{id}` | Counts (`status=OPEN` = COUNTING + REVIEW); detail hides system quantities of a blind count while COUNTING |
| POST | `/inventory/counts` | Start `{warehouseId, itemId?, itemType?, blind, notes, categoryId?}`: snapshots every countable lot; V9: `categoryId` limits the count to items of that category and all of its sub-categories (combinable with `itemType`; list and detail rows carry `category_id`, `category`); WAREHOUSE/PLANNER |
| POST | `/inventory/counts/{id}/entries` | `{entries[{lineId, countedQty}]}` while COUNTING; WAREHOUSE/PLANNER |
| POST | `/inventory/counts/{id}/submit`, `/reopen`, `/post`, `/cancel` | COUNTING → REVIEW → POSTED (variance adjustment), REVIEW → COUNTING, cancel; WAREHOUSE/PLANNER |

The optional `expiry` filter accepts `expired` (earlier than today), `expiring` (today through 30 days
after today, inclusive), or `undated` (no date recorded). Dates use the Asia/Colombo business calendar,
as POS checkout does. A missing or blank filter returns lots of every expiry status. Other values return 409.
Warehouse access, stock filters, sorting and pagination apply in every view.

Lists return `{items, next}`; pass `next` as `before` for the next page (keyset on `created_at, id`; `limit` 1–200, default 50). Adjustment line kinds: `DECREASE` / `INCREASE` (`lotId`, at the lot's current cost; decreases never go below the reserved quantity) and `FOUND` (`itemId`, `warehouseId`, `unitCost`, optional `lotNumber`: a new released lot). Reasons restrict kinds: `DAMAGE`, `EXPIRY`, `SAMPLE` decrease only; `FOUND` increases or adds found stock; `COUNT_VARIANCE`, `OTHER` any. The approval rule compares the **gross** value (increases + decreases) with the threshold. Posting values each line like the existing depletion (balance average value; a full depletion removes the exact remaining value) and posts one balanced journal entry per inventory account and direction against `INVENTORY_ADJUSTMENT`. Transfers post a value-neutral `TRANSFER_OUT`/`TRANSFER_IN` ledger pair and no journal (inventory accounts follow the item type, not the warehouse). The destination lot keeps the source lot's expiry date; V117 restored it on lots moved before that (audited `LOT_EXPIRY_RESTORED`, one event per workspace). Receipts awaiting incoming inspection (quarantined `PURCHASE` lots) cannot be adjusted, transferred or counted. Count posting compares each counted quantity with the lot's ledger quantity when it was counted (V70: the sum of `stock_ledger.delta` up to the line's `counted_at`; before V70 the balance at posting time, which turned movements after counting into phantom variances), applies that variance to the current balance and returns `moved` (lots that changed after the snapshot) and the generated `adjustment`. 409 when later movements leave less than a shortfall to post, or when the result would fall below the reserved quantity. The count detail shows the same `system_qty` while under review (the live balance for lines not yet counted).

```json
{"reason":"COUNT_VARIANCE","notes":"Recount of bay 4","lines":[{"kind":"DECREASE","lotId":"opaque-lot","quantity":"12"},{"kind":"FOUND","itemId":"opaque-item","warehouseId":"opaque-warehouse","quantity":"5","unitCost":"125","lotNumber":null}]}
```

### Multi-level BOMs and planning (V7)

A `SEMI_FINISHED` component whose product has an approved revision is the next level. The **active** revision of a product is its most recently created approved revision; explosion, cost roll-up, child orders and MRP use it. Revisions are approved bottom-up: approval rejects a semi-finished component without an approved BOM and any path of approved revisions that leads back to the product (`"This revision would create a BOM cycle: CMP → PRE → CMP"`).

Explosion quantities follow the manufacturing snapshot at every level: `line quantity × parent quantity / (output × yield)` of that level's revision, rounded up to whole pieces for `pcs` and to 6 decimals otherwise; the next level scales from the rounded quantity (exactly what a child order would snapshot). Nodes carry `level`, `quantity`, `exactQuantity`, `perUnit`, `standardCost`, `extendedCost` (rolled up for expanded nodes), the expanded `bomId`/`revision`, `missingBom`/`cycle` flags and `children`; the response adds `materials` (bought-in totals across levels), `materialCost`, `unitCost`, `depth` and `warnings`. The cost roll-up values bought-in items at standard cost and semi-finished items at their active revision's rolled-up cost (`levels` = bought-in cost per unit of product consumed at each level; they add up to `unitCost`; `singleLevelCost` uses the direct components' item standard costs). Compare reports per-unit quantities (output and yield applied) so a changed base output alone is not a component change; changes are `ADDED`, `REMOVED`, `CHANGED`, `UNCHANGED`.

Child orders: `POST /manufacturing/{id}/children` creates, for each semi-finished material of a DRAFT/APPROVED order with `shortage = required − reserved/issued − released unreserved stock left after earlier-due open orders (their requirements less their own children's supply) − pending supply of its open children (still to produce + output in final QC)`, one draft child order: quantity = shortage, the component's active revision, the parent's work center/priority unless given, due `lead_time_days` of the component before the parent. 409 when nothing is short. An explicit child is `POST /manufacturing` with `parentOrderId`: the parent must be DRAFT/APPROVED, consume the product, be due no earlier than the child, and the child must not be linked to a sales line. The link never changes (DB trigger). Children are ordinary orders: independent approval, and their released output lots satisfy the parent's normal reservation.

MRP (`GET /planning/mrp`, and the `mrp` rows of `/state`): gross demand = unreserved snapshots of DRAFT/APPROVED orders (need date = order due date) + dependent demand of planned production (need date = its start). Per item, by low-level code: `shortage = gross + safety stock (active items) − released unreserved stock − stock in inspection − open MO quantity still to produce − incoming purchase supply`, lot-for-lot, whole pieces rounded up. Open demand is pegged in need-date order before safety stock; a pure safety-stock shortfall is needed today. `action`: `PRODUCE` (semi-finished with an approved BOM → `plannedProduction`, start = need − lead time), `PURCHASE` (bought-in → `purchases`, order date = need − lead time), `NO_BOM` (semi-finished without a BOM; listed as a purchase), `REVIEW` (inactive item with open demand), `NONE`. Rows: `level, gross, independent_demand, dependent_demand, available, inspection, incoming, on_order, safety, shortage, action, bom_id, need_date, start_date, late, drivers, supply_orders, pegging[]`; planned production adds `parent_orders` (DRAFT/APPROVED orders whose uncovered demand drives it, candidates for `parentOrderId`).

```json
{"machineId":null,"priority":"HIGH","itemIds":["opaque-semi-finished-item"]}
```

### Maintenance and downtime (`/maintenance/*`, V11)

Date-times in bodies are ISO-8601 with an offset (`2026-11-25T08:30:00+05:30`, `…Z`); without an offset they are read as Asia/Colombo local time; 400 when malformed. Downtime may not start or end in the future (5 minutes of clock tolerance). Query dates `from`/`to` are inclusive Asia/Colombo calendar days. Lists return `{items, next}` (keyset; pass `next` as `before`; `limit` 1–200, default 25; 409 outside). All reads are open to every signed-in role of the tenant.

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/maintenance/work-orders?status=&type=&machine=&q=&limit=&before=` | Work orders, newest first. `status` = `OPEN` (REQUESTED, APPROVED, SCHEDULED, IN_PROGRESS) or one code; `type` CORRECTIVE/PREVENTIVE; `q` matches number, title, machine code. `{items, next, counts}` (`counts` per status, tenant-wide). Rows: number, type, status, priority, title, machine, plan, due date, window, assignee, requester/approver names, timestamps, `labour_hours, labour_cost, parts_cost, total_cost`, checklist progress, `open_downtime` |
| GET | `/maintenance/work-orders/{id}` | `{order, checklist, parts, labour, downtime, journal, events}`; `parts` rows carry `returnable` for issues |
| POST | `/maintenance/work-orders` | Corrective request `{machineId, title, description?, priority? (NORMAL/HIGH/URGENT; default HIGH with a breakdown), breakdown, downtimeStartedAt?, downtimeEventId?, manufacturingOrderId?}`. `breakdown: true` also opens a BREAKDOWN (unplanned) downtime event linked to the order (409 when the machine already has open downtime: link it with `downtimeEventId` instead); OPERATOR/PLANNER/MAINTENANCE |
| POST | `/maintenance/work-orders/{id}/approve` | `{scheduledStart?, scheduledEnd?, assigneeId?}`: REQUESTED → APPROVED, or SCHEDULED with a window; a different person than the requester (409 also for ADMIN); PLANNER |
| POST | `/maintenance/work-orders/{id}/schedule` | `{scheduledStart, scheduledEnd, assigneeId?}`: APPROVED/SCHEDULED → SCHEDULED (window ≤ 31 days); PLANNER |
| POST | `/maintenance/work-orders/{id}/start` | APPROVED/SCHEDULED → IN_PROGRESS. 409 while an MO is IN_PROGRESS/PARTIALLY_COMPLETED on the machine (pause it first) or another order is in progress there. Machine → MAINTENANCE; the work is covered by open downtime (the order's own, an unlinked open breakdown, or a new event: PLANNED_MAINTENANCE for preventive/scheduled work, BREAKDOWN for unscheduled corrective work; any other open event of the machine is closed at the start); MAINTENANCE |
| POST | `/maintenance/work-orders/{id}/progress` | `{checklist?:[{index, result: PASS/FAIL/NA, note}], findings?, actions?}` while IN_PROGRESS; MAINTENANCE |
| POST | `/maintenance/work-orders/{id}/labour` | `{hours (±, 2 dp), technicianId?, notes?}` while IN_PROGRESS, costed at the tenant labour rate; posts Dr `MAINTENANCE_EXPENSE` / Cr `MAINTENANCE_LABOUR_CLEARING` (reversed for negative hours; total never below 0); closed period → 409; MAINTENANCE |
| POST | `/maintenance/work-orders/{id}/parts` | `{itemId, quantity, notes?}`: issues a `SPARE_PART` item from released, unreserved lots, oldest first (ledger `MAINTENANCE_ISSUE`; Dr `MAINTENANCE_EXPENSE` / Cr the item's inventory account); APPROVED/SCHEDULED/IN_PROGRESS; returns `{movements, value}`; MAINTENANCE |
| POST | `/maintenance/work-orders/{id}/parts/{movementId}/return` | `{quantity, notes?}`: unused parts of one issue back into its lot at the issue's unit value (ledger `MAINTENANCE_RETURN`, reversed journal); before completion; MAINTENANCE |
| POST | `/maintenance/work-orders/{id}/complete` | `{findings, actions?, checklist?, meterReading?}`: every checklist item needs a result; machine → IDLE, the order's open downtime closes now; a preventive order reschedules its plan to today + interval; MAINTENANCE |
| POST | `/maintenance/work-orders/{id}/cancel` | `{reason}` before work starts and after every issued part is returned; cancelling a preventive order skips that occurrence (plan due date + one interval); PLANNER |
| GET | `/maintenance/plans?machine=&due=&horizon=&active=&limit=&before=` | Plans by next due date (keyset on `next_due_date, id`). `due` = `overdue` (before today) or `due` (≤ today + `horizon`, default 7); `active` `true` (default), `false` or `all`. Rows add `days_until_due`, `due_state` (OVERDUE/DUE/UPCOMING/INACTIVE), `open_order`, `meter_reading`, `checklist`; `{items, next, counts:{overdue, due_soon, active}, today}` |
| GET | `/maintenance/plans/{id}` | `{plan, orders (last 20), events}` |
| POST | `/maintenance/plans`, `/maintenance/plans/{id}` | Create `{machineId, title, description?, checklist:[text], intervalDays (1–3650), intervalHours?, nextDueDate, estimatedHours?, priority?}` / update (same without `machineId`, plus `active`); PLANNER |
| POST | `/maintenance/plans/generate` | `{horizonDays (0–31)}`: one PREVENTIVE order per active plan due within the horizon, SCHEDULED on the due date at 08:00 Asia/Colombo (or the next full hour once that passed) for the plan's estimated hours, approved by the caller, checklist copied. Never while the plan has an open order; unique per plan and due date (DB index). `{created, skipped}`; PLANNER |
| GET | `/maintenance/downtime?machine=&reason=&from=&to=&status=&history=&limit=&before=` | Downtime events, newest start first; effective events only unless `history=true` (adds SUPERSEDED/VOID). Rows: number, machine, reason, planned, start/end, status, `minutes` (open: until now), MO/work order links, `corrects`/`corrected_by`, reporter/closer |
| POST | `/maintenance/downtime` | `{machineId, reason, planned?, startedAt?, endedAt?, manufacturingOrderId?, notes?}`; without `endedAt` the event stays OPEN (one per machine). Reasons: BREAKDOWN (always unplanned), PLANNED_MAINTENANCE (always planned), CHANGEOVER (default planned), MATERIAL_SHORTAGE, NO_OPERATOR, QUALITY_HOLD, UTILITIES, OTHER (default unplanned). Overlap with another effective event of the machine → 409; OPERATOR/PLANNER/MAINTENANCE |
| POST | `/maintenance/downtime/{id}/close` | `{endedAt?, notes?}` (default now); refused while the linked work order is in progress; OPERATOR/PLANNER/MAINTENANCE |
| POST | `/maintenance/downtime/{id}/correct` | `{reason, planned?, startedAt, endedAt, notes?, correctionReason, withdraw}`: a CLOSED event becomes SUPERSEDED and the corrected event (CLOSED, or VOID with `withdraw`) is recorded with `corrects_id`; PLANNER |
| GET | `/maintenance/machines`, `/maintenance/machines/{id}` | Every machine with open downtime, open/in-progress orders, next PM due and overdue plans; one machine with `{machine, openDowntime, orders, plans, meter, runningOrders, metrics (last 30 days), history (15)}` |
| GET | `/maintenance/machines/{id}/history?limit=&before=` | Downtime events, work orders, status changes and meter readings of a machine, newest first (`kind`, `at`, `reference`, `code`, `status`, `detail`, `value`, `flag`, `actor`, and V16 `source`: for STATUS rows MAINTENANCE_ORDER, MANUAL, OPERATION or ORDER — production changes carry the order number in `reference` — null for other kinds) |
| POST | `/maintenance/machines/{id}/status` | `{status: IDLE/RUNNING, reason}`: a planner's correction; 409 while a work order is in progress, and RUNNING while downtime is open; MAINTENANCE is entered only by starting an order; PLANNER |
| POST | `/maintenance/machines/{id}/meter` | `{reading, notes?}`: run-hour meter (never backwards); a run-hour plan whose interval is reached since its last service is due today; returns `{plansDue}`; MAINTENANCE/PLANNER/OPERATOR |
| GET | `/maintenance/metrics?from=&to=&machine=` | Default the last 30 days (≤ 366). `{from, to, periodMinutes, machines:[{id, code, events, failures, downtimeMinutes, plannedMinutes, unplannedMinutes, workingMinutes, operatingMinutes, mttrMinutes, mtbfHours}], pareto:[{reason, minutes, events, share, cumulative}], totals}`. Durations are clipped to the period (open events run to now); failures = BREAKDOWN events starting in the period; MTTR = mean full length of closed failures (minutes); V16: `workingMinutes` = the work center's shift working time in the period (`routing.CalendarService`; around the clock without a calendar), `operatingMinutes` = working time − the downtime inside it, MTBF = operating minutes / 60 / failures (hours, null without failures; the fleet figure sums operating time over all failures). `periodMinutes` and downtime minutes stay calendar time |
| GET | `/maintenance/spare-parts`, `/maintenance/technicians` | Active spare parts with released available stock; active MAINTENANCE/ADMIN users (assignees) |
| GET / POST | `/maintenance/settings` | `{labourRate}` (LKR per hour, default 1,500; `customized`, `updatedAt`, `updatedBy`); set is ADMIN only |

```json
{"machineId":"opaque-machine","title":"Hydraulic pressure drops","description":"","priority":"URGENT","breakdown":true,"downtimeStartedAt":"2026-11-25T07:40:00+05:30","downtimeEventId":null,"manufacturingOrderId":null}
```

```json
{"machineId":"opaque-machine","reason":"CHANGEOVER","planned":null,"startedAt":"2026-11-24T13:00:00+05:30","endedAt":"2026-11-24T13:40:00+05:30","manufacturingOrderId":null,"notes":"Mould change"}
```

`/state` key `maintenance` (order 2100): `{open_breakdowns, open_downtime, overdue_plans, awaiting_approval, in_progress, breakdowns (≤ 5 open BREAKDOWN events), overdue (≤ 5 overdue plans)}` for the overview and attention center.

### Quality management (`/quality/*`, V12)

Reads are open to every signed-in role (the Quality control screen gates actions to QUALITY/ADMIN; PLANNER/WAREHOUSE view). Lists are keyset-paged (`limit` 1–200, default 25, `before` = previous `next`) and return `{items, next, total[, counts]}`.

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/quality/plans?status=&type=&q=` | Inspection plans: `status` `active` (default)/`inactive`/`all`, `type` INCOMING/FINAL/RETURN/REWORK; rows add item/category names and characteristic counts |
| GET | `/quality/plans/{id}` | `{plan, characteristics}` (current version) |
| POST | `/quality/plans` | `{name, itemId \| categoryId, inspectionType, notes?, characteristics:[{name, kind VARIABLE\|ATTRIBUTE, unit?, nominal?, lowerLimit?, upperLimit?, sampleSize, critical, defectCode?, method?}]}`; one active plan per item (or category) and type; VARIABLE needs a limit and 1–20 readings; QUALITY |
| POST | `/quality/plans/{id}` | `{name, notes?, active, characteristics}`: replaces the characteristic set (old ones are retired, measurements keep them), `version` + 1; QUALITY |
| GET | `/quality/inspections/{id}/plan` | `{inspection, plan \| null, characteristics}`: the plan that governs the decision (item plan before category plan, nearest category first; RETURN and REWORK inspections fall back to the FINAL plan) |
| GET | `/quality/inspections/{id}/measurements` | `{inspection, items}`: measurements with `readings` and the specification snapshot (`plan_version`, limits, `critical`, `conforming`, `note`) |
| GET / POST | `/quality/defect-codes`, `/quality/defect-codes/{code}` | Catalogue `{items}` (seeded per tenant: INSP, DIM, VIS, LEAK, CONT, MAT, PACK, DOC, OTHER); create/edit `{code, name, description?, active}`; system code `INSP` stays active; QUALITY |
| GET | `/quality/ncrs?status=&severity=&defect=&item=&source=&q=` | NCRs; `status` `all`/`active` (open + dispositioned)/a status; rows add item, lot, defect name, `dispositioned`, `pending`; `counts` per status and `OPEN_<severity>` (tenant-wide) |
| GET | `/quality/ncrs/{id}` | `{ncr, dispositions, capas, activity}`; the NCR row adds lot status/balance, inspection, MO, supplier, customer return and rework source |
| POST | `/quality/ncrs` | Raise `{source PRODUCTION\|SUPPLIER\|CUSTOMER\|INTERNAL\|AUDIT\|RECALL, severity, defectCode, title, description, containment?, itemId?, lotId?, quantity, manufacturingOrderId?, supplierId?}`. With a lot: quantity ≤ its balance, no pending inspection, at most one open NCR per lot, links derived from the lot's source; a RELEASED lot is put on hold (QUARANTINE, `holdApplied`). Without a lot the NCR closes directly; QUALITY |
| POST | `/quality/ncrs/{id}` | Edit an OPEN NCR `{severity, defectCode, title, description, containment?}`; QUALITY |
| POST | `/quality/ncrs/{id}/dispositions` | `{type, quantity, note, instructions?}`; open NCR with a lot; the non-rejected dispositions never exceed the affected quantity. `USE_AS_IS` → PENDING_APPROVAL; `SCRAP` → posted now (ledger `QUALITY_SCRAP`, Dr `QUALITY_LOSS` / Cr inventory account; closed period → 409); `RETURN_TO_SUPPLIER` (purchased lots, ≤ receipt quantity not yet returned) → AWAITING_RETURN; `REWORK` → opens `RW-…` and moves the quantity into rework WIP. Returns `{id, status, value, ncrStatus, reworkOrderId?, reworkNumber?}`; QUALITY |
| POST | `/quality/dispositions/{id}/decision` | `{decision APPROVE\|REJECT, note}` on a pending concession; the approver must differ from the requester (ADMIN included); QUALITY |
| POST | `/quality/dispositions/{id}/return` | `{debitNote, reason?}`: posts the supplier return through `procurement.SupplierReturnService` (same `SR-…` document, `SUPPLIER_RETURN` ledger, GRNI / accounts-payable postings, receipt and order-line `returned`); WAREHOUSE |
| POST | `/quality/ncrs/{id}/close` | `{note}`: DISPOSITIONED (no open rework order), or OPEN with nothing to disposition; QUALITY |
| POST | `/quality/ncrs/{id}/cancel` | `{reason}`: OPEN without dispositions; a containment hold is lifted; QUALITY |
| GET | `/quality/rework?status=&q=` | Rework orders (`all`/OPEN/COMPLETED) with input/output lots and the output inspection status |
| GET | `/quality/rework/{id}` | `{rework, materials, links, activity}` (`links` = `rework_lot_links`) |
| POST | `/quality/rework/{id}/complete` | `{outputQuantity ≤ input, labourCost, materials?:[{lotId, quantity}], note?}`: materials from RELEASED lots (unreserved), output lot `source_type REWORK` in QUARANTINE with a REWORK inspection, value = input + material + labour; QUALITY/OPERATOR/PLANNER |
| GET | `/quality/summary?from=&to=` | Inclusive Asia/Colombo dates (default the last 30 days): `{openBySeverity, raised, scrapValue, scrapDispositions, reworkCost, reworkInputValue, reworkCompleted, concessions, topDefects}` |
| GET | `/quality/lots/{id}` | `{ncrs, reworkOrigin, reworkedInto}` for the lot drawer |
| GET | `/quality/people` | Active users `{items:[{id, name, role}]}` for CAPA owner pickers |
| GET | `/quality/capas?status=&q=&overdue=` | CAPAs (`all`/`active`/a status; `overdue=true` keeps CAPAs past their target or with an overdue action); rows add owner, action counts, `overdue_actions`, linked NCR numbers; `counts` adds `OVERDUE_ACTIONS` |
| GET | `/quality/capas/{id}` | `{capa, ncrs, actions (with overdue), activity}` |
| GET | `/quality/capa-actions?status=&overdue=&mine=` | Actions across CAPAs |
| POST | `/quality/capas` | `{title, problem, source NCR\|AUDIT\|CUSTOMER\|SUPPLIER\|INTERNAL, ownerId, dueDate?, ncrIds?}`; QUALITY |
| POST | `/quality/capas/{id}` | `{title, problem, ownerId, dueDate?, rootCauseCategory? MAN\|MACHINE\|METHOD\|MATERIAL\|MEASUREMENT\|ENVIRONMENT, whys?[≤5], rootCause?, ncrIds?}` (not CLOSED/CANCELLED); QUALITY |
| POST | `/quality/capas/{id}/actions` | `{type CORRECTIVE\|PREVENTIVE, description, ownerId, dueDate}` (OPEN/IN_PROGRESS); QUALITY |
| POST | `/quality/capa-actions/{id}/complete`, `/cancel` | `{note}`; complete: the action's owner (any role) or QUALITY; cancel: QUALITY |
| POST | `/quality/capas/{id}/start`, `/submit`, `/verify`, `/cancel` | `start {note}` OPEN → IN_PROGRESS (root-cause category + analysis and an action needed); `submit {note}` IN_PROGRESS → VERIFICATION (all actions done or cancelled, one done; QUALITY or the owner); `verify {effective, note}` by a different person than the owner: effective → CLOSED, not effective → IN_PROGRESS; `cancel {note}` also cancels open actions; QUALITY |

Inspection decisions with a plan: `POST /quality/{id}/inspect` takes `measurements:[{characteristicId, values?, nonconforming?, note?}]`, one per active characteristic of the governing plan (VARIABLE: exactly `sample_size` readings; ATTRIBUTE: nonconforming units ≤ sample size). A critical characteristic out of specification makes the decision FAILED whatever `result` says; a non-critical one passes only with a `note` on that measurement. Without a plan, measurements are refused and the Phase 1 decision is unchanged. Every FAILED decision raises an NCR (source INSPECTION, severity CRITICAL when a critical characteristic failed, else MAJOR; defect from the failing characteristic, else `INSP`); the response adds `ncrId`, `ncrNumber`. A failed incoming lot is still returned to the supplier in full, and that return is recorded on its NCR as an automatic, posted RETURN_TO_SUPPLIER disposition (NCR DISPOSITIONED).

`/state` key `qualityAlerts` (order 2200, every role): `{open_ncrs, open_critical_ncrs, pending_concessions, awaiting_returns, open_rework, overdue_capa_actions, my_overdue_capa_actions}`.

```json
{"result":"PASSED","notes":"Walls within specification","measurements":[
  {"characteristicId":"opaque-wall","values":["0.45","0.44","0.46"],"nonconforming":null,"note":null},
  {"characteristicId":"opaque-weight","values":["22.9","22.1"],"nonconforming":null,"note":"Heavier neck accepted (drawing rev B)"},
  {"characteristicId":"opaque-leak","values":null,"nonconforming":0,"note":null}]}
```

```json
{"type":"REWORK","quantity":"200","note":"Sound bottles: sort and relabel","instructions":"100% shoulder gauge"}
```

```json
{"outputQuantity":"200","labourCost":"1800","materials":[{"lotId":"opaque-label-lot","quantity":"200"}],"note":"Relabelled"}
```

### Genealogy and recalls (`/traceability/*`, `/recalls/*`, V14)

Every signed-in role may trace and read recalls; recall commands are QUALITY (ADMIN also allowed). The trace engine
(`traceability.TraceService`) walks the `lot_genealogy_links` view with depth-limited, cycle-safe recursive CTEs.

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/traceability/search?q=` | Entry points matching `q` (≥ 2 characters): lots (number), manufacturing orders, goods receipts (GRN number), purchase orders (approved or later), sales orders (number or customer reference), delivery references, suppliers (name) — `{items:[{type, id, label, detail}]}`, a few of each type |
| GET | `/traceability/trace?type=&id=&direction=&depth=&from=&to=` | The genealogy around an entry point. `type` LOT (default; `id` = lot id or number), MO (id or number), RECEIPT (GRN number), PO, SO, DELIVERY (delivery reference) or SUPPLIER (+ receipt dates `from`/`to`, Asia/Colombo, default the last 90 days); `direction` BOTH (default)/BACKWARD/FORWARD; `depth` 1–30 lot-to-lot hops (default 12). Returns `{root, direction, depth, truncated, nodes, edges, tree:{backward, forward}, summary}` (see below); 404 for another tenant's record |
| GET | `/recalls?status=&severity=&q=&limit=&before=` | Recalls, newest first, keyset-paged; `status` `all`/`active` (OPEN + CONTAINED)/a status, `q` matches number, title, reason and suspect lot numbers; rows add `pending_customers`, `suspect_lots`, `created_by_name`, `overridden` |
| GET | `/recalls/{id}` | Header (defect, supplier, item, user names) + `suspects`, `lots` (snapshot `quantity`/`lot_status`, `relation` SUSPECT/DOWNSTREAM/SOURCE/SIBLING, `depth`, `containment`, `ncr`/`ncr_status`, live `current_status`/`current_quantity`; V70 `hold_status` HELD/RELEASED/ENDED, `held_at`, `released_at`, `release_note`, `released_by_name`, `hold_active`), `shipments`, `customers` (contact, notification), `closeCheck {pendingCustomers, unsettledLots, releasedSinceContainment}` (V70: `unsettledLots` = lots in stock whose recall hold is still active; `releasedSinceContainment` leaves out lots released from the recall) |
| GET | `/recalls/{id}/notifications/export` | Notification list as CSV (UTF-8 BOM; one row per affected delivery with the customer's contact and notification status); the download is audited (`RECALL_NOTIFICATIONS_EXPORTED`) |
| POST | `/recalls` | Open `{title, reason, severity, scope FORWARD\|FORWARD_AND_SIBLINGS, basis LOTS\|SUPPLIER, lotIds?, supplierId?, itemId?, receivedFrom?, receivedTo?, defectCode, depth?}`: LOTS takes 1–200 suspect lots; SUPPLIER takes the supplier and receipt dates (409 when nothing was received). Computes and stores the affected set; returns `{id, number, status, suspectLots, affectedLots, inStockLots, shipments, customers, truncated}`; QUALITY |
| POST | `/recalls/{id}/refresh` | Recompute the affected set of an OPEN recall (supplier recalls also re-resolve their suspect lots); QUALITY |
| POST | `/recalls/{id}/contain` | OPEN → CONTAINED: recompute, then raise a `source RECALL` NCR (recall severity and defect code, quantity = the lot's balance) through `quality.NcrService#raise` on every affected **released** lot in stock — the NCR puts it on hold. Lots already quarantined/rejected (ALREADY_HELD), under an open NCR (UNDER_NCR) or awaiting an inspection (AWAITING_INSPECTION) get no new NCR and are listed. V70: **every** affected lot (any status, with or without stock) is also put on a recall hold (`recall_holds`): while it stands, a passed inspection or a settled NCR does not release the lot, rework dispositions, reservation (FIFO skips the lot), issue, transfer (create and post) and dispatch answer 409 "Lot … is on hold for recall RCL-…". The snapshot is frozen afterwards. Returns `{heldLots, skippedLots, recallHolds, …}`; QUALITY |
| POST | `/recalls/{id}/lots/{lotId}/release` | V70: `{note}` (required, ≤ 2000): ends the recall hold of one affected lot of a CONTAINED recall (409 while OPEN, when the hold already ended or the recall is closed; 404 for a lot outside the recall). Quality decisions deferred by the hold take effect: a passed inspection or a dispositioned/closed/cancelled NCR recorded since the hold settles the lot (released when nothing else holds it). Audited `RECALL_LOT_RELEASED`. Returns `{id, lotId, status: RELEASED, lotStatus, stillHeldBy, unsettledLots}` (`stillHeldBy` = another contained recall still holding the lot); QUALITY |
| POST | `/recalls/{id}/customers/{customerId}/notify` | `{notifiedOn, contact, notes?}`: PENDING → NOTIFIED (once, never changed); CONTAINED recalls only; the date may not be in the future; QUALITY |
| POST | `/recalls/{id}/close` | `{note?, overrideReason?}`: CONTAINED → CLOSED when every customer is notified and every affected lot still in stock has a disposition — V70: its RECALL NCR DISPOSITIONED or CLOSED, or (lots without one) a release from the recall. Otherwise `overrideReason` is required and the closing user must differ from the one who opened the recall (also a database `CHECK`). V70: the holds still standing end (`ENDED`, note "Recall closed" / "Recall closed by override") and quality decisions they deferred take effect; QUALITY |
| POST | `/recalls/{id}/cancel` | `{reason}`: OPEN → CANCELLED (nothing was held); QUALITY |

Trace payload: `nodes[]` carry `id` (`lot:…`, `mo:…`, `rw:…`, `receipt:…`, `delivery:…`, `origin:…`, `out:<kind>:<reference>`,
and for document roots `grn:…`, `po:…`, `so:…`, `dref:…`, `supplier:…`), `kind` (LOT, MANUFACTURING_ORDER, REWORK_ORDER,
RECEIPT, DELIVERY, SUPPLIER_RETURN, SCRAP, MAINTENANCE, ADJUSTMENT, OPENING, FOUND, GOODS_RECEIPT, PURCHASE_ORDER,
SALES_ORDER, DELIVERY_NOTE, SUPPLIER), `label`, `detail`, `level` (root 0, backward negative, forward positive: the
left-to-right column), `side` (ROOT/BACKWARD/FORWARD), `ref` and kind-specific fields (lots: item, warehouse, `onHand`,
`status`, `openNcr`, `more` = links beyond the depth limit; orders: status and quantities; receipts: PO and supplier;
deliveries: sales order, customer, quantity, returned). `edges[]` always point in the direction the material moved:
`{from, to, kind RECEIVED|ISSUED|PRODUCED|TRANSFERRED|REWORK_INPUT|REWORK_MATERIAL|REWORKED|DELIVERED|RETURNED|SUPPLIER_RETURN|SCRAP|MAINTENANCE|ADJUSTMENT|OPENING|FOUND, quantity, uom, at, reference}`.
`tree.backward`/`tree.forward` are pre-order rows `{node, indent, edge, quantity, uom, at, reference, repeated}` (a node
reached again is listed once more as `repeated` and not expanded). At most 2,000 lots per direction (`truncated`).

`/state` key `recalls` (order 2400, every role): `{open, contained, pending_customers, active:[{id, number, title, severity, status, created_at, pending_customers}]}` (pending customers counted on contained recalls; up to five active recalls, most severe first).

```json
{"title":"rPET resin LPT-R2611-31 · non-food-grade flake","reason":"Supplier notice","severity":"CRITICAL",
 "scope":"FORWARD","basis":"LOTS","lotIds":["<lot id>"],"supplierId":null,"itemId":null,"receivedFrom":null,
 "receivedTo":null,"defectCode":"CONT","depth":null}
```

### Administration (`/admin/*`, ADMIN only; accounting periods also FINANCE since V24)

V105 product intake accepts V104 item types. A blank `type` uses the variant family's type or defaults to `FINISHED_GOOD` for a standalone item. Opening quantity, safety stock and reorder quantity must be zero or blank for types without their own stock. The optional retail columns are `brand`, `primary_supplier_id` (active supplier in the workspace), `supplier_sku` (requires the supplier), `storage_condition` (`AMBIENT`, `CHILLED`, `FROZEN`), `reorder_point` (stocked items only, at least the safety stock), `sold_at_pos` and `purchasable` (`TRUE` or `FALSE`). Blank retail fields use the item creation defaults.

| Method | Path | Purpose |
|---|---|---|
| GET | `/admin/users?q&role&status&limit&before` | Users by name (keyset on `lower(name), id`); `q` matches name/email, `status` `ACTIVE`/`INACTIVE`. Rows: `id, email, name, role, active, created_at, last_login_at, password_changed_at, deactivated_at, must_change_password, mfa_enabled, mfa_enabled_at` (the last two V17); `summary` = `{total, active, inactive, admins, pending_password}` |
| POST | `/admin/users/{id}` | `{name, role}`; a role change applies to the user's next request; the last active ADMIN cannot be demoted (409); audited `USER_UPDATED` |
| POST | `/admin/users/{id}/deactivate`, `/reactivate` | Deactivation blocks sign-in and signs out open sessions; not yourself, not the last active ADMIN (409); audited |
| POST | `/admin/users/{id}/reset-password` | Issues a one-time temporary password, returned once as `temporaryPassword` (an idempotent replay returns `null`; the password is never stored in clear text); the user must change it at the next sign-in and open sessions end; not for yourself; audited `USER_PASSWORD_RESET` |
| POST | `/admin/users/{id}/reset-mfa` | V17: turns off another user's two-step sign-in (lost phone): removes the encrypted secret and every recovery code and signs out the user's open sessions; returns the user row (`mfa_enabled: false`). Not for yourself (409, use the profile menu), 409 when two-step sign-in is not on, 404 for a user of another tenant; an administrator must set it up again at the next password sign-in; audited `USER_MFA_RESET` |
| GET | `/admin/approval-policies` | `{items}`: one policy per `MANUFACTURING_ORDER`, `PURCHASE_ORDER`, `STOCK_ADJUSTMENT` (the operational documents; the V24 `MANUAL_JOURNAL` policy is read from `GET /accounting/policy` and `GET /approval-policies`) with `approvalRequired, amountThreshold, approverRoles, customized, wired, updatedAt, updatedBy` (`wired` is true for all three since V9) |
| POST | `/admin/approval-policies/{documentType}` | `{approvalRequired, amountThreshold (null = every document), approverRoles ⊆ PLANNER, WAREHOUSE, QUALITY, SALES, OPERATOR}`; ADMIN always approves, a creator never approves their own document; audited `APPROVAL_POLICY_UPDATED`. In effect for every document type (V9): stock adjustments and count variances when posted (gross value), manufacturing orders when created (estimated cost), purchase orders when submitted (order total). A document at or below the threshold, or any document while approval is off, takes effect directly (`MO_AUTO_APPROVED` / `PO_AUTO_APPROVED` / posted adjustment); approve rights always follow the current approver roles, so a document already waiting is never stranded. V24: `documentType` may be `MANUAL_JOURNAL` (manual journals when submitted, amount = total debits; approver roles ⊆ `FINANCE`, 409 otherwise); `FINANCE` is refused (409) as an approver of the other documents. V46: `CUSTOMER_WRITE_OFF` (invoice write-offs when submitted, amount = the write-off; default approval above Rs. 1,000, approver roles ⊆ `FINANCE`, 409 otherwise) |
| POST | `/admin/imports/{kind}/validate` | `kind` = `items`, `partners` or `opening-stock`. Dry run of `{fileName, content, format?, sheet?, mapping?}` (V105 upload body: `format` `CSV` (default), `PASTE` (tab-separated cells copied from a spreadsheet) or `XLSX` (base64 workbook, at most 5 MB, 64 MB uncompressed, 2,000 zip entries; `.xls` is refused); `sheet` picks a worksheet (default the first); `mapping` `{sourceHeader: column | ""}` renames or ignores columns. XLSX formulas read their cached value, dates become `yyyy-MM-dd`, and a number cell in a code column such as `sku` adds a warning because leading zeros may be lost; the response adds `warnings`): runs the whole import in a rolled-back transaction and returns `{rows, validRows, valid, errors:[{row, column, message}], preview, summary, alreadyImported}`; no Idempotency-Key needed, nothing is kept |
| POST | `/admin/imports/{kind}/commit` | Imports the same file in one transaction, only when every row is valid (409 with the first error otherwise). Idempotent per file content: an already imported file returns its batch with `duplicate: true`. Audited `IMPORT_COMMITTED` plus the per-record audit of each created record |
| GET | `/admin/imports?limit&before` | Committed batches, newest first |
| GET | `/admin/imports/{kind}/template` | CSV template (`text/csv` attachment); V105: `?format=xlsx` returns the same headers and example row as an Excel workbook (code columns such as `sku` and `barcode` are formatted as text so leading zeros survive). Kinds include `products` |
| POST | `/admin/imports/{kind}/inspect` | V105, any kind. `{fileName, content, format?, sheet?}` (see the upload body below); nothing is stored. Returns `{kind, fileName, format, sheets, sheet, rows, headers:[{source, key, suggested, samples}], columns:{required, optional, code}, background, limits:{maxRows, maxChars}}`: `suggested` is the import column for each spreadsheet header (exact name ignoring case, spaces and `_-./`, then synonyms such as `Item Code`→`sku`, `Retail Price`→`selling_price`; each column once) |
| POST | `/admin/import-jobs/{kind}/validate` | V105, `kind` = `products` (the background kinds; others 404). Dry run of every row without the workspace lock: `{kind, fileName, format, sheet, contentHash, rows, validRows, errorRows, valid, errors:[{row, column, message}] (first 500), errorCount, warnings (same shape, first 500), warningCount, preview (first 200), summary {products, variants, barcodes, prices, openingLots, openingValue, accounts, creditAccount}, alreadyImported (job or null), columns, limits}`. Checks required fields, units, categories, variant families and values, tax codes, warehouses, number and date formats, and duplicate SKU, barcode, lot and variant combination within the file and against existing records |
| POST | `/admin/import-jobs/{kind}` | V105, Idempotency-Key. Starts a chunked background import of the upload plus `acceptErrors` (boolean). 409 when no row is valid, or when rows have errors and `acceptErrors` is not true (invalid rows are then stored as FAILED). The same mapped table again returns the existing job with `duplicate: true`. Returns the job (fields below). Audited `IMPORT_JOB_STARTED` |
| GET | `/admin/import-jobs?limit=20&before=` | V105 import jobs, newest first, keyset-paged (`{items, next}`, limit 1–200). Job fields: `id, number (IMP-…, shared with the V8 batches), kind, file_name, file_format, status (QUEUED, RUNNING, COMPLETED, COMPLETED_WITH_ERRORS, CANCELLED), total_rows, imported_rows, failed_rows, cancelled_rows, processed_rows, pending_rows, progress (0–100), opening_value, retries, columns, created_by, created_at, updated_at, finished_at, cancelled_by, cancelled_at, worker_status, worker_attempts, stalled` (`stalled`: queued or running while its background job is DEAD) |
| GET | `/admin/import-jobs/{id}` | One job plus `errors` (first 100 failed rows: `row, sku, column, message`); another workspace's job is 404 |
| POST | `/admin/import-jobs/{id}/cancel` | Idempotency-Key. Pending rows become CANCELLED; rows already imported stay imported (409 unless QUEUED or RUNNING). Audited `IMPORT_JOB_CANCELLED` |
| POST | `/admin/import-jobs/{id}/retry` | Idempotency-Key. Failed and cancelled rows go back to PENDING and the job is queued again (409 unless COMPLETED_WITH_ERRORS or CANCELLED with such rows, or stalled). Imported rows are never processed again. Audited `IMPORT_JOB_RETRIED` |
| GET | `/admin/import-jobs/{id}/failed-rows` | CSV (UTF-8 with BOM, `<number>-failed-rows.csv`) of the failed and cancelled rows: `source_row`, the mapped columns and `import_error`; formula-like cells are prefixed with `'`. The file can be corrected and imported again (the two extra columns are ignored) |
| GET | `/admin/audit?actor&action&q&from&to&limit&before` | Audit trail, newest first (keyset on `created_at, id`); `actor` and `action` exact, `q` matches reference or detail, `from`/`to` inclusive Asia/Colombo dates. EP-1b (V68): optional exact filters `actorId`, `entityType`, `entityId`; rows add `actor_id, actor_email, actor_name` (the user's current name), `entity_type, entity_id, changes` (`{before, after}` with only the changed fields, `before` null for a created record), `request_id, ip, user_agent`. All are null on rows written before V68 |
| GET | `/admin/audit/facets` | `{actors, actions}` for the filter pickers; EP-1b adds `people` (`[{id, name, email}]`, users with audit entries) for `actorId` |
| GET | `/admin/audit/export?actor&action&q&from&to` | The same filter as a streamed CSV (UTF-8 with BOM, at most 50,000 rows; header `X-Export-Truncated`); formula-like cells are prefixed with `'`; the export is audited `AUDIT_EXPORTED`. EP-1b appends the columns `Actor email, Actor id, Record type, Record id, Changes, Client address, User agent, Request id` (empty for older rows) and accepts `actorId`, `entityType`, `entityId` |
| GET | `/admin/security-events?event&q&from&to&limit&before` | EP-1b (V68), ADMIN only: the workspace's sign-in history, newest first (keyset on `created_at, id`). `event` is one of `SIGN_IN_SUCCEEDED`, `SIGN_IN_FAILED`, `MFA_FAILED`, `ACCOUNT_LOCKED`, `SIGN_IN_BLOCKED` and (V97) `ACTIVATION_ISSUED`, `ACTIVATION_SUCCEEDED`, `ACTIVATION_FAILED`, `ACTIVATION_BLOCKED` (anything else → 409); `q` matches the account or the user's name; `from`/`to` inclusive Asia/Colombo dates. Rows: `id, created_at, event, account, user_id, user_name, detail, ip, user_agent, request_id`; `summary` = `{failures, lockouts, blocked}` of the last 24 hours (V97: failures include `ACTIVATION_FAILED`, blocked includes `ACTIVATION_BLOCKED`). Sign-in names that match no account, and platform operator events, are not listed. No password or code is recorded |
| GET | `/admin/periods` | `{items, today, latestClosed, postingBlocked}`; items: `end_date, start_date, closed, closed_by, closed_at, reopened_by, reopened_at, reopen_reason, journal_entries, journal_total` |
| POST | `/admin/periods/close` | `{endDate}`: closes the period ending then; periods close in date order, never after today, a reopened earlier period first; EP-1c: 409 (`reasons`, `failingChecks`) while a blocking period-close check fails, unless an approved close override covers it (the result then adds `overrideId`); audited `PERIOD_CLOSED` |
| POST | `/admin/periods/reopen` | `{reason}` (10–400 characters): reopens the most recently closed period; audited `PERIOD_REOPENED` |
| GET | `/admin/backups` | V35, ADMIN only (403 for every other role): the backup status the Windows scripts record (see *Backup status* below) |

#### Backup status (`GET /admin/backups`, V35)

Read-only; backups, restores and drills run on the server (`deploy/windows`), never through the API. Response:
`{demo, configured, statusFile, readError, checkedAt, health, schedule, lastBackup, lastSuccess, lastDrill, lastPassedDrill, retention, updatedAt, history}`.

- `configured` is false when the status file (`app.backup.status-file`) does not exist; `readError` explains a file that cannot be read (larger than 1 MiB, not JSON, another format). Both count as "no successful backup".
- `health` is the `backups` state key (below). `schedule` = `{dailyAt, taskName, registeredAt}` (written by `Register-ErpBackupTask.ps1`).
- A run (`lastBackup`, `lastSuccess`, `history[]`, newest first, at most 60): `{at, startedAt, result: SUCCESS|FAILED, label: daily|manual|pre-upgrade|pre-restore, file, manifest, sizeBytes, durationSeconds, schemaVersion, appVersion, keyId, verification: CHECKSUM_AND_HEADER|DECRYPTED|DECRYPTED_ARCHIVE_LISTED, message}` (failed runs carry `message`, at most 500 characters).
- A drill (`lastDrill`, `lastPassedDrill`): `{at, result: PASSED|FAILED, backupFile, backupCreatedAt, rpoSeconds, rtoSeconds, report, message, database}`.
- `retention` = `{keepDaily, keepWeekly, at, kept, deleted}`.
- In the demo profile (`app.demo=true`) the body is a sample marked `"demo": true` (14 nightly runs, one failed; a passed drill 12 days ago).

`/api/state` key **`backups`** (order 2800, ADMIN only; other roles never receive it): `{configured, demo, last_success_at, last_attempt_at, last_result, last_message, last_drill_at, last_drill_result, last_passed_drill_at, next_backup_at, backup_overdue, drill_overdue, last_failed, max_age_hours, drill_max_age_days}`. `backup_overdue`: no successful backup within `app.backup.max-age-hours` (48); `drill_overdue`: no passed drill within `app.backup.drill-max-age-days` (90); `last_failed`: the latest attempt failed. The attention center turns them into *No successful backup in the last 48 hours* (red), *The last backup attempt failed* (amber) and *Restore drill older than 90 days* / *No restore drill recorded* (amber).

Import columns (header names are matched case-insensitively; spaces and hyphens read as underscores; comma or semicolon separated; at most 2,000 data rows and 2,000,000 characters):

- `items`: `sku, name, type, uom, standard_cost` required; `reorder_level, reorder_quantity, lead_time_days, category` (active category name), `description` optional. Rows go through `ItemService.create`.
- `partners`: `type` (CUSTOMER/SUPPLIER), `name` required; `email, phone, payment_days` (default 30), `credit_limit` (customers), `tax_id, billing_address, shipping_address` optional. A name that already exists for the same type is a row error.
- `opening-stock`: `item_sku, warehouse_code, quantity` (base unit, unit precision), `unit_cost` required; `lot_number` (generated `OPN-…` when blank, unique), `quality_status` (`RELEASED` default or `QUARANTINE`, which adds a pending `OPENING` inspection) optional. Each row creates a lot (`source_type OPENING`, source = batch number) and one `OPENING_STOCK_IMPORT` ledger receipt; the batch posts one balanced journal per inventory account (`RAW_INVENTORY`, `FG_INVENTORY` for finished goods) against `OPENING_EQUITY`. A closed period rejects the file.

Accounting periods: a period ends on `end_date` and starts the day after the previous period's end. System postings are dated today (V24: `posting_date`, the Asia/Colombo date) and `Store.openPeriod` rejects them while a closed period covers the current date, so closing a past period locks it and closing a period that ends today stops all postings for the rest of the day. V24: manual journals and reversals carry their own posting date, which must be after the latest closed period's end (checked by the service and by the database trigger `journal_entries_open_period`). ADMIN and FINANCE close and reopen periods.

### Sites and warehouse access (V37)

Companies continue to use the tenant boundary. Existing factory IDs identify sites and remain
valid for licences. Each warehouse belongs to its existing site.

| Method | Path | Contract |
| --- | --- | --- |
| GET | `/admin/site-access` | ADMIN site directory `{sites:[{id,name,location}],warehouses:[{id,siteId,name,active}]}`. The ADMIN `site_access` section in `/state` uses the same shape. |
| POST | `/admin/site-access/sites/{id}` | ADMIN updates `{name,location}` and receives the updated site. |
| GET, POST | `/admin/site-access/users/{id}` | ADMIN reads or sets `{restricted,siteIds,warehouseIds}` for a tenant user. Changing access revokes their existing sessions. |

Setting `restricted` selects warehouse access using the union of direct grants and warehouses
at granted sites. An empty set in restricted mode grants no stock access. ADMIN keeps
company-wide access. POST commands require CSRF and an idempotency key.

`GET /auth/me` exposes `warehouseScoped`. Scoped sessions use their account and the
scope-aware inventory warehouses, lots, stock ledger and count reads. Warehouse and planning
roles can start an unfiltered count for an assigned warehouse, enter quantities, submit and
cancel. Count posting and variance review remain company-wide. The warehouse directory includes
the standard non-admin licence summary, and the API applies the active licence to writes.
The company-wide state, reports and other business routes refuse restricted sessions with HTTP 403 and
`WAREHOUSE_SCOPE_REQUIRED`. Single
warehouse, lot and count lookups use the normal not-found response for inaccessible records.

### MB-7a permission catalogue

[PERMISSIONS.md](PERMISSIONS.md) and [permissions.json](permissions.json) describe today's fixed-role rules, generated
by `PermissionCatalogueTest` from the handler mappings, `ReadAccess`, the `Actor.allow` and approval-policy checks each
handler reaches, `FieldAccess`, `entitlements/modules.json`, `routes.tsx` and the operator console guards. Every
`/api` route belongs to exactly one permission (726 routes, 544 permissions on 23 December 2026). Kinds: `read` (a `ReadAccess`
rule), `action` (a write), `state` (an `/api/state` section), `page`, `field` (a masked field class), `approval` (an
approval-policy document type) and `platform`. Use `version` to identify the format and `id` to reference a
permission; ids are derived from paths, never typed.

- **Platform permissions.** The 30 operator console routes (`/api/operator/**`) are `platform.*` permissions held by the
  platform operator (`PLATFORM_OPERATOR`) alone: their `roles` are empty, no workspace role holds them (ADMIN
  included; the server answers `OPERATOR_ONLY`), they belong to no plan module, and their writes need a fresh step-up
  (`stepUp`, except the step-up and keep-alive routes themselves).
- **Endpoint rows.** Read `access` (`public`, `workspace` or `platform`), `roles` (when present), `params` (two handlers
  on one path), `checks` (each with the `when` condition it sits under) and `conditional` alongside the parent
  permission. A read row with `narrowedRoles` is narrowed by its service only on some requests (`when`). The server
  still evaluates the session, entitlements, organization and record scope, approval policy and request checks.
- **Failing on an unmapped route.** `PermissionCatalogueTest` fails when a GET has no `ReadAccess` rule, a route is
  missing from (or moved within) the committed `permissions.json`, a workspace write reaches no role check and is not
  listed with its reason in `PermissionCatalogue.UNGUARDED_BY_DESIGN`, a check cannot be read, a page's web roles
  differ from `ReadAccess.PAGES`, or a file is stale. It also probes the API: each role a scanned check leaves out is
  refused on the record-bound actions, and every workspace role is refused every platform endpoint. Regenerate with
  `node scripts/maven.mjs -f services/erp-api/pom.xml test -Dtest=PermissionCatalogueTest -Dpermissions.write=true`
  after adding or changing a route.
- **Cross-check.** `PermissionCatalogueCrossCheckTest` reads the committed catalogue and fails on any contradiction
  with `RoleAccessMatrixTest` (the pages each role sees, the reads those pages make, the refusals it asserts and the
  `/api/state` sections per role) or with `modules.json` (page, route and state-section modules).

Where the running API differs from what a role list alone suggests (listed, not changed; MB-7c/7d decide):

| Difference | Where |
|---|---|
| 12 workspace writes reach no role check: own-account MFA and password, the tax preview, own attendance, leave and timesheets. Every signed-in role may call them, the till-only CASHIER included. | `findings.actionsWithoutRoleCheck` |
| Reads a service narrows below the rule: `/api/pos/pickups/monitor` (ADMIN, SALES; the rule adds CASHIER), `/api/serials/pending-lots` (the rule adds VIEWER, FINANCE and CASHIER), `/api/telemetry/observations` (ADMIN only without `machineId`; with it, every back-office role). | `findings.readsNarrowedByService` |
| Checks on a branch: the owner completes a CAPA action or submits a CAPA whatever the role; manufacturing actions, PO cancel, journal return and serial status checks depend on the action or the record's state. | `checks[].when`, `conditional` |
| 16 page reads belong to another plan module than the page's (Inventory → transfers and warehouses, Quality → NCRs and CAPAs, Machines → OEE and telemetry, Reports → journal, Administration → periods, site access, credit policy, telemetry, Products → serial lookup of a scanned unit code). Without that module the read answers `MODULE_NOT_ENTITLED`; the page hides the tab with `hasModule` (Products skips the lookup). | `PermissionCatalogueCrossCheckTest.CROSS_MODULE_READS` |

[permissions.openapi.json](permissions.openapi.json) (0.2.0) specifies the planned permission API for dependent
phases; `apps/erp-web/src/features/permissions/contract.ts` is its typed client (one function per `operationId`,
not called by the app yet), held equal to the document by `contract.test.ts`. The catalogue is a repository artifact.
See the authentication and V37 warehouse access sections for the current HTTP contracts. The operations and
`/auth/me` fields below are pending implementation.

| Method | Path | Planned contract |
|---|---|---|
| GET | `/auth/me` | Add `permissions` to tenant sessions. Each item has a catalogue `id` and the server-resolved `scopes` for that permission. Operator sessions omit it (the operator holds every `platform.*` permission). |
| GET | `/admin/permissions` | The workspace catalogue a role editor (MB-7f) and role templates (MB-5) choose from: `{version, items}` with `id`, `kind`, `description`, `modules`, `builtInRoles`, `conditional`, `sensitive` (MB-7d). No `platform.*` ids. |
| GET | `/admin/roles` | List built-in roles and workspace custom roles. Custom roles require MB-7b. |
| POST | `/admin/roles`, `/admin/roles/{roleId}` | Create or update a custom role using `{name, permissionIds}` (MB-7b). |
| GET, POST | `/admin/users/{userId}/access` | Read or replace the user's `{assignments}`. Each assignment pairs a `roleId` with explicit scopes (MB-7c). Direct `sensitivePermissionGrants` follow in MB-7d. |

For example, a tenant session could include `"permissions": [{"id": "page.pos.open", "scopes": [{"kind":
"branch", "resourceId": "branch-1"}]}]`. Organizational scopes identify a company, branch, warehouse or department.
Workspace, assigned-record and own-record scopes use the authenticated session and the record being checked.
Clients can use the returned grants to drive navigation. The server authorizes each read and action against
the actual record and scope. Before a tenant session completes the existing sign-in gates, its planned effective
permission list is empty. Platform operator sessions omit the tenant permission list.

Role and scope administration is workspace-bound and requires explicit administrator authorization. The server
rejects assignments that would exceed the caller's delegation authority, and any `platform.*` permission in a role,
assignment or grant. Writes require CSRF and an `Idempotency-Key`. Planned errors include `400` for invalid input,
`401` for a missing session, `403` for an authorization failure (including `PERMISSION_ESCALATION` for grants outside
the caller's authority), `404` for a missing or inaccessible target and `409` for conflicts. The OpenAPI document
includes the payloads and operation-specific errors.

### Replaying browser writes after a LAN outage (V43)

The browser can replay two existing commands:

- `POST /operations/{id}/report` records the submitted good and scrap quantities on an operation.
- `POST /inventory/counts/{id}/entries` records counted quantities. Use each line's
  `entry_version` returned by `GET /inventory/counts/{id}` as the entry's `expectedVersion`.
  A changed version returns 409 and rolls back the entire batch. The value `new` represents an
  uncounted line.

A replay sends the original JSON body and `Idempotency-Key`, a fresh CSRF token, and the
URL-encoded IDs in `X-Dex-Queue-Tenant` and `X-Dex-Queue-User`. The active authenticated
tenant and user must match both headers. A missing or incompatible session pauses the queue
(`QUEUED_SESSION_REQUIRED` for owner or CSRF mismatch). Other tagged routes return
`QUEUED_WRITE_NOT_SUPPORTED`. Existing authorization, warehouse access, subscriptions,
licensing and validation still apply. The existing successful response is returned on a replay
after confirmation was lost. Legacy online count calls can omit `expectedVersion`.

### Licensing (`/licence`, V36, ADMIN)

| Method | Path | Purpose |
|---|---|---|
| GET | `/licence` | `{state, readOnly, enforced, endsAt, graceEndsAt, daysLeft, graceDaysLeft, evaluationEndsAt, evaluationDaysLeft, expiringSoon, revoked, message, clockWarning, licence, problem, revocationReason, users, clock, online, installation, history}`. `licence` = the verified current licence `{licenceId, licensee, tenantId, siteId, siteName, installationId, edition, features, maxActiveUsers, issuedAt, validFrom, expiresAt, graceDays, onlineCheck, keyId, source (UPLOAD/ONLINE), installedAt, installedBy}` or null; `problem` = `{code, message}` when the stored licence does not verify; `users` = `{active, max, enforced}`; `clock` = `{systemTime, trustedTime, behind, behindMinutes}`; `online` = `{configured, enabled, lastCheckAt, lastResult (OK/RENEWED/REVOKED/UNREACHABLE/REJECTED), lastMessage, nextCheckAt, failures}`; `installation` = `{installationId, tenantId, company, sites, activeUsers, devKeysTrusted, vendorKeys}` (what a licence request needs); `history` = the last 10 installed licences. Never contains keys or signatures |
| POST | `/licence` | `{fileName, content}` (the licence file text): verifies size (64 KB), strict JSON, format version, key id, Ed25519 signature over the canonical payload, company/site/installation binding, `validFrom`, not past its grace period and not revoked, then installs it as the current licence (the previous one becomes REPLACED history) and sets the enforced user limit. Returns `{licenceId, licensee, expiresAt, maxActiveUsers, replaced, state}` (`alreadyInstalled: true` for the current file). Rejected: 422 `{message, code}` with `LICENCE_TOO_LARGE`, `LICENCE_MALFORMED`, `LICENCE_UNSUPPORTED_FORMAT`, `LICENCE_UNKNOWN_KEY`, `LICENCE_UNTRUSTED_KEY` (a development key on a production server), `LICENCE_BAD_SIGNATURE`, `LICENCE_WRONG_TENANT`, `LICENCE_WRONG_SITE`, `LICENCE_WRONG_INSTALLATION`, `LICENCE_NOT_YET_VALID`, `LICENCE_EXPIRED` or `LICENCE_REVOKED`, audited `LICENCE_REJECTED`; a request over 256 KB is refused with 413 before it is read. Audited `LICENCE_INSTALLED` / `LICENCE_REPLACED` (and `LICENCE_STATE_CHANGED`) |
| POST | `/licence/online-check` | Queues an online check now and returns `{queued: true}` without waiting for the network; 409 when online checks are off or the licence has no `onlineCheckUrl`. Result in `GET /licence` `online` and the audit trail (`LICENCE_ONLINE_CHECK`) |

The `/state` key `licence` (order 2900, every role) carries the summary fields of `GET /licence` (`state` … `message`, plus `clockWarning` for ADMIN) for the header banner, the attention model and disabled write buttons.

**Read-only mode.** While the state is `EXPIRED`, or `MISSING`/`INVALID` after the evaluation period, and `app.licensing.enforce` is on, every unsafe request (POST/PUT/PATCH/DELETE) under `/api` is refused with 403 `LICENCE_READ_ONLY` before the controller runs, except: `/auth/**` (sign-in/out, password, MFA, demo persona), `/licence` and `/licence/**`, `/admin/users/{id}/deactivate`, `/admin/users/{id}/reset-password` and `/admin/users/{id}/mfa…`, routes ending in `/export(s)` or containing `/backup(s)`, endpoints annotated `@ReadOnlyAllowed`, and `app.licensing.read-only-allow` patterns. GET/HEAD/OPTIONS are never blocked. Patterns match the route Spring MVC selected. **User limit**: `POST /users` and `POST /admin/users/{id}/reactivate` answer 409 when the licence's `maxActiveUsers` active accounts are reached (database trigger `users_licence_limit`); deactivation is never limited. The vendor's online-check contract is `.openapi/licensing-server.json`.

### Routings, shift calendars, skills and operations (V10)

Every role reads these endpoints (the user skill matrix is ADMIN/PLANNER); writes are PLANNER (ADMIN also allowed) except the operation commands (OPERATOR/PLANNER). All writes take an `Idempotency-Key`. Times are local Asia/Colombo `HH:mm`; weekdays are ISO numbers (1 = Monday).

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/routings?status=&productId=&q=&limit=&before=` | Routing revisions, newest first, keyset-paged. `status` `all` (default), `DRAFT`, `APPROVED` or `current`; `q` matches number, revision, product SKU/name. `{items, next, total, counts:{total, draft, approved, current}}`; rows add `sku`, `product`, `uom`, `current`, `operation_count`, summed `setup_minutes` and `run_minutes_per_unit`, author/approver names |
| GET | `/routings/{id}` | `{routing, operations, revisions, orders, events}`: operations in sequence with work center (`machine_code`, `machine_kind`), skill (`skill_code`, `skill_level`) and `alternates:[{id, code, name, status}]`; `revisions` of the same product; `orders` = manufacturing orders that snapshotted it |
| GET | `/routings/compare?from=&to=` | Operations of two revisions of one product matched by sequence: `{from, to, operations:[{seq, status: ADDED/REMOVED/CHANGED/SAME, from, to, changes}], summary}` |
| POST | `/routings` | Draft `{productId, revision, notes?, operations:[{seq, name, machineId, alternateMachineIds?, setupMinutes, runMinutesPerUnit, crewSize, skillId?, skillLevel?, inspectionPoint?, instructions?}]}` for an active FINISHED_GOOD/SEMI_FINISHED product; revision unique per product (case-insensitive); sequences unique; alternates of the same machine kind as the primary; required skills active; PLANNER |
| POST | `/routings/{id}` | Replace a DRAFT's `{revision, notes, operations}` (approved revisions → 409); PLANNER |
| POST | `/routings/{id}/approve` | DRAFT → APPROVED by a person other than its creator and last editor (ADMIN included; 409 otherwise); at least one operation, active product and skills; the revision becomes the product's current routing; PLANNER |
| POST | `/routings/{id}/copy` | `{revision}`: an APPROVED revision copied into a new DRAFT (operations and alternates, `source_routing_id`); PLANNER |
| POST | `/routings/{id}/make-current` | An APPROVED revision becomes the product's current routing (what new manufacturing orders snapshot); PLANNER |
| GET | `/calendars` | `{calendars, patterns, workCenters}`: calendars with `pattern_ids`/`pattern_codes`, `assigned`, `upcoming_exceptions`; patterns with `weekday_list`, `paid_minutes`, `overnight`; every work center with its assigned and effective calendar and `source` (ASSIGNED, PLANT_DEFAULT, NONE) |
| GET | `/calendars/{id}?from=&to=` | `{calendar, patterns, exceptions, workCenters}`; exceptions dated `from`..`to` (default today − 30 days .. today + 365) |
| GET | `/calendars/available-minutes?machineId=&from=&to=` | Available minutes per day `from`..`to` (inclusive, at most 62 days) of one work center or (without `machineId`) all: `{from, to, workCenters:[{machine_id, code, calendar_id, calendar_code, source, minutes, days:[{date, minutes, closed, closedReason, intervals:[{start, end, kind, label}]}]}]}`; same rules as `routing.CalendarService` |
| POST | `/calendars/patterns`, `/calendars/patterns/{id}` | Create `{code, name, startTime, endTime, breakStart?, breakMinutes, weekdays}` / update (code fixed). `endTime <= startTime` = overnight; the break must lie inside the shift (409); `breakStart` empty = centred; PLANNER |
| POST | `/calendars`, `/calendars/{id}` | Create `{code, name, patternIds, plantDefault}` / update `{name, patternIds, plantDefault}`; `plantDefault` replaces the tenant's current plant default; PLANNER |
| POST | `/calendars/{id}/exceptions` | `{date, kind: CLOSED/OVERTIME, startTime?, endTime?, reason}`: a holiday (one per date) or overtime (start and end required, end ≤ start = next day); PLANNER |
| POST | `/calendars/{id}/exceptions/{exceptionId}/remove` | Remove a holiday or overtime; PLANNER |
| POST | `/calendars/assignments` | `{machineId, calendarId?}`: the work center's calendar; empty `calendarId` returns it to the plant default; PLANNER |
| GET | `/skills` | Catalogue `{skills}` with `holders`, `expired`, `expiring` (within 30 days), `routings` requiring it |
| GET | `/skills/users?q=&limit=&before=` | Active users by name (keyset) with `skills:[{skill_id, code, level, certified_until, expired}]`; ADMIN/PLANNER (403 otherwise) |
| GET | `/skills/mine` | The signed-in user's skills |
| POST | `/skills`, `/skills/{id}` | Create `{code, name, description?}` (code unique, upper-cased) / update `{name, description, active}`; PLANNER |
| POST | `/skills/assignments` | `{userId, skillId, level (1–5), certifiedUntil?, notes?}`: creates or replaces a user's skill (active user and skill); `certifiedUntil` is the last valid day; PLANNER |
| POST | `/skills/assignments/remove` | `{userId, skillId}`; 409 when the user does not hold it; PLANNER |
| GET | `/manufacturing/{id}/operations` | `{routing, operations, logs}` of an order (`routing` null and no operations for an order without a routing). Operation rows: plan (`seq`, `name`, `machine_id`, `planned_machine_id`, `planned_quantity`, `setup_minutes`, `run_minutes_per_unit`, `planned_run_minutes`, `planned_minutes`, `crew_size`, skill, `inspection_point`, `instructions`), execution (`status`, `activity`, `good_qty`, `scrap_qty`, `operator_id`, `ready_at`, `started_at`, `finished_at`) and `actual_setup_minutes`, `actual_run_minutes`, `actual_labour_minutes` (closed time logs), `open_since` |
| GET | `/manufacturing/orders?…&routing=` | V10 addition to the V9 list: `routing` `none` (orders without operations: the shop floor's order cards) or `routed`; rows add `operation_count` |
| GET | `/operations/work-centers` | Every work center with `ready`, `running`, `paused` routed-operation counts, `legacy_orders` (open orders without a routing) split by V16 into `legacy_running` (in progress or partially completed), `legacy_paused` (on hold) and `legacy_ready` (released): each such order is one implicit operation, and the Shop floor adds them to the chip counts; `available_minutes_today`, `calendar_code`, `calendar_source` |
| GET | `/operations/queue?machineId=&limit=&before=` | The work center's IN_PROGRESS, PAUSED and READY operations plus READY operations it may run as the routing work center or an alternate (`alternate: true`); order: running → paused → ready, then priority (URGENT, HIGH, NORMAL), due date, order age, sequence; keyset-paged (default 24). Rows add the order (`order_number`, `order_status`, `priority`, `due_date`, `product`, `uom`), `input_qty` (previous operation's good quantity, or the order quantity), `operation_count`, `operation_position` (V16: 1-based position among the order's non-cancelled operations, shown as "Step 2 of 2 · Op 20") and the caller's `skill_check` (QUALIFIED, MISSING, EXPIRED, LEVEL_TOO_LOW, NOT_REQUIRED) |
| GET | `/operations/{id}` | `{operation, order, logs, reports, machines}`; `machines` = the work centers the operation may start on |
| GET | `/operations/time-logs?machineId=&orderId=&operationId=&limit=&before=` | Time log rows newest first (keyset on `started_at, id`): `activity` (SETUP/RUN), `started_at`, `ended_at`, `end_reason`, `minutes` (machine), `labour_minutes`, `crew_size`, `user_name`, `skill_override_reason` |
| POST | `/operations/{id}/start` | `{machineId?, activity?, overrideReason?}`: READY → IN_PROGRESS on the planned work center or an alternate; refused while the work center is MAINTENANCE or already runs an operation, while the order is not RELEASED/IN_PROGRESS/PARTIALLY_COMPLETED (ON_HOLD: resume it first), or when the user lacks the required skill (PLANNER/ADMIN may override with `overrideReason`, recorded and audited `OP_SKILL_OVERRIDDEN`). Default `activity`: SETUP when setup minutes are planned and none were logged, else RUN. The first operation of a RELEASED order starts the order (MO_START). Opens a time log; IDLE work center → RUNNING; OPERATOR/PLANNER |
| POST | `/operations/{id}/pause` | `{reason?}`: IN_PROGRESS → PAUSED; closes the time log; the work center becomes IDLE when nothing else runs there; OPERATOR/PLANNER |
| POST | `/operations/{id}/resume` | `{activity?, overrideReason?}`: PAUSED → IN_PROGRESS (same checks as start; default activity = the paused one); OPERATOR/PLANNER |
| POST | `/operations/{id}/setup-done` | IN_PROGRESS in SETUP: closes the SETUP log, opens a RUN log; OPERATOR/PLANNER |
| POST | `/operations/{id}/report` | `{goodQty, scrapQty, notes?}` on a running or paused operation: whole pieces for `pcs`, scrap needs notes, cumulative good + scrap ≤ input; OPERATOR/PLANNER |
| POST | `/operations/{id}/finish` | `{goodQty, scrapQty, notes?}` (zero when already reported; the operation needs some reported quantity): → DONE, closes the time log, the next operation becomes READY, the work center IDLE when free; OPERATOR/PLANNER |

Operations lifecycle: an order created for a product with a current approved routing snapshots it (`routing_id`, `routing_revision`, PENDING operations with planned minutes for the order quantity; the order's work center replaces the routing's work center where it is that work center or an alternate). Issue (RELEASED) makes the first operation READY; finishing one makes the next READY (strictly sequential, no overlap). Pausing the order (ON_HOLD) pauses its running operations; cancelling it cancels them. Output (`POST /manufacturing/{id}/complete`) stays the stock and cost posting: for a routed order the cumulative good output cannot exceed the last operation's good quantity and the final output needs every operation DONE (409). Orders without a routing behave exactly as before V10. Operations never post stock or journals.

```json
{"productId":"opaque-bottle","revision":"R01","notes":"","operations":[
 {"seq":10,"name":"Extrusion blow moulding","machineId":"bm01","alternateMachineIds":["bm02"],"setupMinutes":"45","runMinutesPerUnit":"0.05","crewSize":"1","skillId":"opaque-skill","skillLevel":2,"inspectionPoint":false,"instructions":"Check wall thickness"},
 {"seq":20,"name":"Label, inspect & pack","machineId":"pk01","alternateMachineIds":[],"setupMinutes":"15","runMinutesPerUnit":"0.02","crewSize":"2","skillId":null,"skillLevel":null,"inspectionPoint":true,"instructions":""}]}
```

```json
{"code":"NIGHT","name":"Night shift","startTime":"22:00","endTime":"06:00","breakStart":"02:00","breakMinutes":30,"weekdays":[1,2,3,4,5]}
```

### Finite-capacity scheduling (`/schedule/*`, V13)

Writes are PLANNER (ADMIN also allowed) and take an `Idempotency-Key`. ADMIN and PLANNER read every run; other roles read only the PUBLISHED run (`/runs/{id}`, `/gantt`, `/late`, `/capacity`; 403 for drafts and superseded runs), `GET /schedule`, `/schedule/next` and `/schedule/orders/{id}`. Times in responses are UTC ISO-8601 instants; query dates `from`/`to` are inclusive Asia/Colombo calendar days (at most 42). Scheduling rules: see the backend README (`scheduling` package) and `ScheduleEngine`.

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/schedule` | `{published, stale, draft, pins, defaults, now}`: the published run header (null when none); V16 `stale` = `{changes, last_change_at}` (null without a published run), the changes a new run would see since the published run was created (see the `schedule` state key); the newest draft and the active pin count (planners only), the run defaults (`horizonDays` 28, `breakdownHours` 8, `useAlternates` true, `includeDrafts` false) |
| GET | `/schedule/runs?status=&limit=&before=` | Runs newest first (keyset on `created_at, id`; `status` DRAFT/PUBLISHED/SUPERSEDED/DISCARDED): number, status, horizon (`horizon_start`, `horizon_end`, `horizon_days`), parameters, `base_run_id`/`base_number`, counts (`orders_count`, `operations_count`, `late_orders`, `unscheduled_orders`, `pins_honoured`, `pin_conflicts`), `makespan_end`, creator/publisher names and times; ADMIN/PLANNER |
| GET | `/schedule/runs/{id}` | `{run, orders, pins}`: every order the run considered in scheduling sequence (`status` SCHEDULED / NO_ROUTING / BEYOND_HORIZON / NO_OPEN_WORK, `projected_start`, `projected_end`, `due_end`, `late`, `lateness_minutes`, `remaining_minutes`, `warnings`, the current order status, `estimate_minutes` used and `current_estimate`), and the pinned operations with `pin_status` HONOURED/CONFLICT and `pin_note` |
| GET | `/schedule/runs/{id}/gantt?from=&to=` | Default: the run's first 7 days. `{run, from, to, now, machines}`; per work center (by code): `working` intervals and `closed` dates (live `routing.CalendarService`), `blocks` the run avoided (MAINTENANCE windows and DOWNTIME, `assumed_end`), `bars` overlapping the window: order, operation (`operation_id` null = the estimated run of an order without a routing), `start_at`, `end_at`, `minutes`, `segments` (working intervals), `late`, `alternate`, `running`, `pin_status`, the current status |
| GET | `/schedule/runs/{id}/late` | `{run, items}`: late orders, latest first, with `projected_end`, `due_date`, `lateness_minutes` (for BEYOND_HORIZON: at least horizon end − due) |
| GET | `/schedule/runs/{id}/capacity?from=&to=` | Default: the run's horizon (≤ 42 days). Per work center and day: `calendar_minutes`, `blocked_minutes` (run blocks inside working time), `available_minutes`, `scheduled_minutes`, `load_pct`, `overloaded` (scheduled > available: only when working time was removed after the run), `closed`; totals per work center |
| GET | `/schedule/runs/{id}/compare?with=` | Against `with`, else the run published when this one was created, else the current published run: `{run, base, summary:{moved, new, dropped, newly_late, no_longer_late, later, earlier}, orders:[{change, delta_minutes, …}], operations:[changes only: MOVED/NEW/DROPPED with work center and start in both runs]}`; ADMIN/PLANNER |
| GET | `/schedule/next?machineId=&limit=` | The published run's operations on a work center that have not ended and are still open, by scheduled start (limit 1–50, default 10): `{run, machine, items}`; every role |
| GET | `/schedule/orders/{id}` | `{published, draft}`: the order's projection (status, projected start/end, lateness, operations with work center and times) in the published run and, for planners, the newest draft |
| GET | `/schedule/pins` | Active pins with order, operation, work center, start, reason, author; ADMIN/PLANNER |
| POST | `/schedule/runs` | `{horizonDays? (1–90), useAlternates?, breakdownHours? (1–168), includeDrafts?, notes?}`: schedules every open operation from now into a new DRAFT run (orders APPROVED … PARTIALLY_COMPLETED, ON_HOLD included; DRAFT orders only with `includeDrafts`); returns `{id, number, status, orders, operations, lateOrders, unscheduledOrders, pinsHonoured, pinConflicts}`; PLANNER |
| POST | `/schedule/runs/{id}/publish` | The newest DRAFT becomes PUBLISHED; the previous PUBLISHED run becomes SUPERSEDED (`superseded_by_run_id`) and older drafts DISCARDED. 409 for a run that is not a draft or when a newer run exists; PLANNER |
| POST | `/schedule/runs/{id}/discard` | DRAFT → DISCARDED; PLANNER |
| POST | `/schedule/pins` | `{orderId?, operationId?, machineId, start, reason?, rerun}`: pins a PENDING/READY operation (or, with `orderId` only, the estimated run of an order without a routing that has not started) to an allowed work center (current, routing or alternate) and start (`yyyy-MM-ddTHH:mm` Asia/Colombo or ISO with offset; moved forward to the next free working minute). Validated by scheduling with it: 409 when the start has passed, is beyond the horizon, the work center cannot run the operation, a predecessor or child order ends later, it overlaps another pin, or another pin would be displaced. Replaces the operation's active pin. `rerun` also creates a DRAFT (`run` in the response); PLANNER |
| POST | `/schedule/pins/{id}/remove` | `{rerun}`: removes an active pin (kept with `removed_at`); 409 when already removed; PLANNER |
| POST | `/schedule/estimates` | `{orderId, minutes (1–525600), notes?}`: remaining-duration estimate of an open order without a routing (409 for routed or closed orders); PLANNER |
| POST | `/schedule/estimates/{orderId}/remove` | Removes the estimate (and the order's pin); 409 when there is none; PLANNER |

```json
{"horizonDays":28,"useAlternates":true,"breakdownHours":8,"includeDrafts":false,"notes":"Week 48"}
```

```json
{"orderId":null,"operationId":"opaque-operation","machineId":"pk01","start":"2026-11-27T14:00","reason":"Customer collection slot","rerun":true}
```

`/state` key `schedule` (V13, every role): `{published: {id, number, created_at, published_at, horizon_start, horizon_end} | null, late_orders, unscheduled_orders, late: [≤ 5 rows: order_id, number, product, priority, due_date, projected_end, lateness_minutes, status], changes_since_publish, last_change_at}`; counts only orders that are still open. V16 stale-schedule hint: `changes_since_publish` counts audited changes after the published run was created (its results are frozen then) that a new run would see — order lifecycle and output, operation start/pause/resume/setup done/report/finish and duration estimates of orders still open or in the run; maintenance work orders approved, scheduled, generated, started, completed or cancelled whose window ends after the run's horizon start (started/completed orders without a window count too); downtime reported, closed, corrected or withdrawn unless it ended before the horizon start; calendars, holidays/overtime, shift-pattern edits, calendar assignments, new work centers and pins. It is tenant-scoped, read from the audit trail (index `audit_tenant_created_id`), 0 without a published run, and a hint only: nothing is re-scheduled automatically.

### Performance: OEE and utilization (`/performance/*`, V15)

Reads are open to every signed-in role of the tenant; closing days is PLANNER (ADMIN also allowed). Dates are Asia/Colombo business days (`yyyy-MM-dd`, inclusive); a range is at most 92 days, default the last 14 days ending today, and never extends past today (today is computed so far). Ratios are `0..1` (6 dp) and `null` when not measurable; minutes have 4 dp. The definitions are in [ARCHITECTURE.md](../architecture/ARCHITECTURE.md#adr-007-oee-method-v15).

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/performance/oee?from=&to=&machine=&bucket=day\|week` | `{from, to, today, bucket, method, periods:[{key, from, to, label, partial}], plant, series, workCenters, coverage, warningTotal, warnings}`. `plant` = time-weighted roll-up of every work-center day in range (`oee, availability, performance, quality, utilization, capacityUtilization, timeCoverage, outputCoverage`, minutes `calendar/scheduled/plannedStop/plannedAll/planned/run/netRun/fullyProductive/setup/changeover/breakdown/otherStop/unrecorded/busy/busyInShift`, counts `good/scrap/total/covered/untimedGood/untimedScrap`, `days, measuredDays, closedDays, statusCounts, warningCount`); `series` = the same per period (trend); `workCenters[]` = `{id, code, name, kind, status, calendarSources, totals, cells[]}` where a day cell is that day's figures (`status` MEASURED/NOT_SCHEDULED/NO_DATA/UNTIMED, `closed`, `version`, `partial`, ratios, minutes, counts, `warnings`) and a week cell is the roll-up of its days; `coverage` = `{timeCoverage, outputCoverage, plannedMinutes, measuredPlannedMinutes, untimedOutput, workCenterDays, closedDays, statusCounts, warningCounts}`; `warnings` (newest day first, ≤ 200) = `{code, severity: warning/info, message, minutes?, quantity?, machineId, machine, day}`. `machine` of another tenant → 404; `bucket` other than day/week, a range over 92 days or ending before it starts → 409; malformed date → 400 |
| GET | `/performance/losses?from=&to=&machine=` | `{from, to, totals, waterfall, sixLosses, pareto, quality}`. `waterfall` = `[{key, label, kind: TOTAL/LOSS, minutes}]` calendar → outside shifts → shift time → planned stops → planned production → availability losses → run → performance losses → net run → quality losses → fully productive (measured work-center days only); `sixLosses` = `[{key, label, category: AVAILABILITY/PERFORMANCE/QUALITY, measured, minutes, source}]` for BREAKDOWNS, SETUP_ADJUSTMENTS, SMALL_STOPS_REDUCED_SPEED, PRODUCTION_REJECTS, STARTUP_REJECTS (`measured: false`, `minutes: null`), OTHER_STOPS, UNRECORDED_IDLE; `pareto` = effective downtime minutes inside shift time by reason `[{reason, minutes, plannedMinutes, events, share, cumulative}]`; `quality` = `{inProcess:{goodCount, scrapCount, goodRate}, untimed:{goodCount, scrapCount}, postProduction:{dispositions, quantity, value, note}, rework:{orders, completed, inputQuantity, outputQuantity, yield}, byWorkCenter}` (post-production = POSTED SCRAP dispositions and rework orders of lots produced by the work centers, attributed to the order's last operation work center) |
| GET | `/performance/days/{machineId}/{date}` | One work center and day: `{machine, date, today, live, snapshot, calendarChanged?, differs?, history}`. `live` = the figures computed now (adds `intervals` = working intervals, `stops` by reason with event numbers, `operations` with run/setup minutes, counts and performance, `warnings`); `snapshot` = the current closed version (same shape plus `closedAt`, `closedBy`, `recalculationReason`) or null; `calendarChanged` / `differs` when the live calculation no longer matches the snapshot; `history` = every version `{version, status: CURRENT/SUPERSEDED, oee_status, ratios, planned_minutes, reason, closed_at, closed_by, superseded_at}`. A future date → 409 |
| POST | `/performance/close` | `{date, machineIds?, recalculate?, reason?}`: freezes the OEE of a completed day (`date` before today, within the last year; 409 otherwise) for the listed work centers (empty = all; a foreign id → 404). Idempotent per work center and day: an already closed day is `unchanged`; with `recalculate: true` and a `reason` (≥ 5 characters, else 409) the current version becomes SUPERSEDED and version n+1 is recorded with the reason. Returns `{date, closed, recalculated, unchanged, snapshots:[{machineId, code, version, result, oee}]}`; audits `OEE_DAY_CLOSED` / `OEE_DAY_RECALCULATED`; PLANNER |

```json
{"date":"2026-11-24","machineIds":null,"recalculate":false,"reason":null}
```

```json
{"date":"2026-11-20","machineIds":["opaque-work-center"],"recalculate":true,"reason":"Late breakdown report corrected"}
```

`/state` key `performance` (order 2500, every role): yesterday's plant roll-up `{day, oee, availability, performance, quality, timeCoverage, outputCoverage, utilization, measuredDays, closedDays, warningCount, workCenters}`, or `null` when no work center has a measured OEE that day.

### Two-step sign-in (`/auth/mfa/*`, V17)

Authenticator-app codes (TOTP, RFC 6238: HMAC-SHA1, 6 digits, 30-second steps, one step either side of the server clock accepted). Each time step is accepted once per account (`users.mfa_last_step`), so a code that already signed someone in is refused until the next one. The secret is stored encrypted (AES-256-GCM under `MFA_ENCRYPTION_KEY`, the user id as associated data, `v1:` + base64), never in clear text. Ten one-time recovery codes (`abcde-fghij`, lower case without `0 o 1 l i`; stored as SHA-256 digests) are issued when two-step sign-in is turned on and when they are replaced; they are returned once only. Recovery codes are accepted case-insensitively and with or without the hyphen.

Sign-in: after a correct password of an account with two-step sign-in on, `POST /auth/login` answers `{"authenticated":true,"mfaRequired":true,"mustChangePassword":…}` and the session is limited to `/auth/me`, `/auth/csrf`, `/auth/config`, `/auth/demo`, `/auth/logout`, `/auth/mfa/verify` and `/health`; everything else answers 403 `{"message":"Enter the code from your authenticator app to finish signing in","code":"MFA_REQUIRED"}`. A waiting sign-in expires 5 minutes after the password was accepted (the session ends; 401). This gate is checked before the temporary-password gate.

Policy (`platform.MfaPolicy`): administrators (role `ADMIN`) of a workspace that is not the demo must use two-step sign-in (`app.mfa.required-for-admins` / `MFA_REQUIRED_FOR_ADMINS`, default `true`). A session that began with a password sign-in of such an administrator without two-step sign-in, including one promoted to ADMIN mid-session, is limited to `/auth/me`, `/auth/csrf`, `/auth/config`, `/auth/demo`, `/auth/logout`, `/auth/password`, `/auth/mfa/setup`, `/auth/mfa/enable` and `/health`; everything else answers 403 `{"message":"Set up two-step sign-in to continue","code":"MFA_SETUP_REQUIRED"}`. Demo workspaces and the demo persona switch (`POST /auth/demo`, not a password sign-in) are not held; anyone may still turn it on. Other roles opt in.

Wrong or reused codes answer 409; after 5 wrong codes (authenticator or recovery) for one account within 15 minutes, further attempts, even correct ones, get 429 until the oldest failure is 15 minutes old (in memory per process, like the password-change limit); a correct code clears the failures. A wrong current password answers 409 and counts toward the password-change attempt limit (V9).

| Method | Path | Purpose |
|---|---|---|
| POST | `/auth/mfa/setup` | Any signed-in role. Starts a set-up: `{secret, uri, issuer, account}` — a new 160-bit Base32 secret, the `otpauth://totp/…` URI (issuer = the workspace's name since MB-3b, with `:` and control characters removed and at most 64 characters; account = email, SHA1, 6 digits, 30 s), kept in this session until `/enable` confirms it; nothing is stored in the database. 409 when two-step sign-in is already on. No `Idempotency-Key` needed |
| POST | `/auth/mfa/enable` | `{currentPassword, code}` with an authenticator code for the secret from `/setup` in this session (409 without a set-up in progress). Stores the encrypted secret, issues 10 recovery codes, signs out the user's other sessions and keeps this one (new session id). Answers `{status:"ENABLED", recoveryCodes:[…10]}`; an idempotent replay answers `recoveryCodes: null`. Audited `MFA_ENABLED`. Requires `Idempotency-Key` |
| POST | `/auth/mfa/verify` | `{code}` (authenticator code or unused recovery code), only while a sign-in is waiting for its code (409 otherwise). Completes the sign-in under a new session id and records the last sign-in. Answers `{method:"TOTP"\|"RECOVERY_CODE", recoveryCodesLeft, authenticated:true, mustChangePassword}`. A recovery code is spent and audited `MFA_RECOVERY_CODE_USED`. No `Idempotency-Key` needed |
| POST | `/auth/mfa/recovery-codes` | `{currentPassword, code}` (authenticator or recovery code); two-step sign-in must be on. The unused codes stop working and 10 new ones are returned once: `{status:"REGENERATED", recoveryCodes}` (`null` on an idempotent replay). Audited `MFA_RECOVERY_CODES_REGENERATED`. Requires `Idempotency-Key` |
| POST | `/auth/mfa/disable` | `{currentPassword, code}` (authenticator or recovery code). Removes the secret and recovery codes, signs out the user's other sessions and keeps this one: `{status:"DISABLED"}`. 409 while the policy requires two-step sign-in for the account ("Administrators must keep two-step sign-in on…"). Audited `MFA_DISABLED`. Requires `Idempotency-Key` |

An administrator resets another user's two-step sign-in with `POST /admin/users/{id}/reset-mfa` (see Administration). `MFA_ENCRYPTION_KEY` (the base64 of 32 random bytes) is required: the API refuses to start without a valid key; the demo and test profiles ship fixed keys. There is no key rotation: if the key is lost or changed, stored secrets cannot be decrypted and the code step of every affected user fails until an administrator resets their two-step sign-in.

```json
{"currentPassword":"the-current-password","code":"492039"}
```

```json
{"code":"k7m2q-x9wde"}
```

### General ledger (`/accounting/*`, V24)

FINANCE and ADMIN only (403 for every other role); every record is tenant-scoped (404 for another tenant's id). Dates are
`yyyy-MM-dd` posting dates (Asia/Colombo), inclusive; balances are debits minus credits (debit positive). Amounts in
manual journals have at most two decimals (400 otherwise). Commands need an `Idempotency-Key`.

| Method | Path | Purpose |
|---|---|---|
| GET | `/accounting/accounts?asOf=` | Chart of accounts in tree order (type, then code; sub-accounts after their header). `{asOf, items, totals:{debit, credit}, counts:{accounts, needs_review, inactive}}`; rows: `id, code, name, type, contra, normal_balance, parent_id, postable, active, system, needs_review, description, depth, children, posted, on_journals, debit, credit, balance` (own lines up to `asOf`, default today) and `total_debit, total_credit, total_balance` (with sub-accounts) |
| POST | `/accounting/accounts` | `{code, name, type, contra?, header?, parentId?, description?}`; `code` matches `[A-Z0-9][A-Z0-9_.-]{0,39}` (400), unique per tenant (409); a parent is an active header account of the same type (409). Audited `GL_ACCOUNT_CREATED` |
| POST | `/accounting/accounts/{id}` | Full replacement with the same body. 409: a system account's code, type or contra changes, or it becomes a header; a code change of an account with postings or manual journal lines; a header with sub-accounts becoming postable; a postable account with postings becoming a header; a type change with sub-accounts; a parent that is not a header of the type, or is the account or one of its sub-accounts. Clears `needs_review`. Audited `GL_ACCOUNT_UPDATED` with the changes |
| POST | `/accounting/accounts/{id}/deactivate`, `/reactivate` | Deactivate: not a system account, a zero balance, no active sub-accounts, not on a DRAFT/SUBMITTED manual journal (409). Reactivate: the parent must be active. Audited `GL_ACCOUNT_DEACTIVATED` / `GL_ACCOUNT_REACTIVATED` |
| GET | `/accounting/accounts/{id}/ledger?from=&to=&limit=&before=` | Posted lines of the account (a header: of all its sub-accounts) with posting dates in the range, oldest first (`posting_date, created_at, entry, line`), keyset-paged (`limit` 1–200, default 50; `before` = the previous page's `next`, the last line id). `{account, from, to, opening, carried, totals:{debit, credit, lines}, closing, items, next}`; `opening` = balance before `from`, each row's `balance` is the running balance after it (carried across pages); rows: `id, entry_id, account, debit, credit, memo, posting_date, reference, description, source, actor, created_at, reverses_entry_id, reversed_by_entry_id` |
| GET | `/accounting/trial-balance?from=&to=&zero=` | As of `to` (default today) without `from`: cumulative `debit`/`credit` per account and the balance in `closing_debit` or `closing_credit`; for the period `from`..`to`: `opening_debit/opening_credit` (before `from`), the period's `debit`/`credit` and the closing balance. Accounts without activity only with `zero=true` (postable accounts). `{mode:"AS_OF"\|"PERIOD", from, to, items, totals:{opening_debit, opening_credit, debit, credit, closing_debit, closing_credit}, balanced}` |
| GET | `/accounting/journals?status=&q=&limit=&before=` | Manual journals, newest first, keyset-paged (`limit` default 25). `status`: `all` (default), `open` (DRAFT + SUBMITTED) or `DRAFT`, `SUBMITTED`, `POSTED`, `REVERSED`, `CANCELLED` (409 otherwise); `q` matches number and narration. `{items, next, total, counts}`; rows add `created_by_name`, `submitted_by_name`, `approved_by_name` and `can_approve` for the viewer |
| GET | `/accounting/journals/{id}` | The journal with `lines` (account name, type, active, postable), `activity` (its audit events), the people's names, `reversal_date`, `approverRoles` and `can: {edit, submit, approve, return, cancel, reverse}` for the viewer |
| POST | `/accounting/journals` | Draft `{postingDate, narration, lines:[{account, debit?, credit?, memo?}]}` (≤ 200 lines; each line exactly one positive amount, 409 "Line N: …"; the account must exist, be postable and active). Drafts may be incomplete or unbalanced. Returns `{id, number, status, posting_date, total_debit, total_credit, entry_id}`; audited `MANUAL_JOURNAL_CREATED` |
| POST | `/accounting/journals/{id}` | Replaces a DRAFT (same body; 409 otherwise); the editor becomes the last editor (`updated_by`); audited `MANUAL_JOURNAL_UPDATED` |
| POST | `/accounting/journals/{id}/submit` | DRAFT → SUBMITTED. 409 unless at least two lines, debits = credits (to the cent, non-zero), active postable accounts and a posting date outside closed periods. The `MANUAL_JOURNAL` policy decides on the total: when no second person is needed the journal posts at once (`approved_by` empty, audited `MANUAL_JOURNAL_AUTO_APPROVED`); audited `MANUAL_JOURNAL_SUBMITTED` |
| POST | `/accounting/journals/{id}/approve` | SUBMITTED → POSTED: one journal entry with source `MANUAL`, reference = the journal number, dated `posting_date`. 403 for a role the policy does not name (ADMIN always may); 409 for the creator, the last editor or the submitter (ADMIN included), and when a posting rule fails now (e.g. the period was closed meanwhile). Audited `MANUAL_JOURNAL_APPROVED` |
| POST | `/accounting/journals/{id}/return` | `{reason}` (5–400): SUBMITTED → DRAFT, by its creator or submitter (withdraw) or an approver role; audited `MANUAL_JOURNAL_RETURNED` |
| POST | `/accounting/journals/{id}/cancel` | `{reason}`: DRAFT or SUBMITTED → CANCELLED (409 for a posted journal: reverse it); audited `MANUAL_JOURNAL_CANCELLED` |
| GET | `/accounting/entries/{id}` | A posted entry: `reference, description, actor, created_at, posting_date, source, total, lines`, what it reverses (`reverses_entry_id`, `reverses_reference`, `reverses_posting_date`), its reversal (`reversed_by_entry_id`, `reversed_on`), its manual journal (`manual_journal_id`, `manual_journal_number`), `can_reverse` and (EP-1c) `owner`, the document that owns the entry (null for a manual journal's entry or a reversal) |
| POST | `/accounting/entries/{id}/reverse` | `{postingDate?, reason}` (5–400): posts a `REVERSAL` entry with the lines' debit and credit swapped, the same reference, dated `postingDate` (default today; on or after the original's posting date, outside closed periods). 409 when the entry is itself a reversal, belongs to a document (EP-1c: `owner` names it, see below), was already reversed, or names an inactive/header account now. Reversing a manual journal's entry marks the journal REVERSED. Returns `{id, reversesEntryId, reference, postingDate, total}`; audited `JOURNAL_REVERSED` |
| GET | `/accounting/policy` | The `MANUAL_JOURNAL` approval policy `{documentType, approvalRequired, amountThreshold, approverRoles, customized, wired, updatedAt, updatedBy}`; ADMIN changes it with `POST /admin/approval-policies/MANUAL_JOURNAL` |

```json
{"postingDate":"2026-11-27","narration":"Accrued electricity for November 2026",
 "lines":[{"account":"UTILITIES_EXPENSE","debit":"182450.00","credit":null,"memo":"Meter readings"},
          {"account":"ACCRUED_EXPENSES","debit":null,"credit":"182450.00","memo":null}]}
```

```json
{"postingDate":null,"reason":"Duplicate: already included in the electricity accrual"}
```

Every journal line names an account of the tenant's chart (deferred foreign key, checked at commit) that is postable and
active (trigger); no entry is dated inside a closed period (trigger); an entry is reversed at most once (unique index).
System accounts (the posting codes) and the codes reserved for later Phase 4 features are listed in
`services/erp-api/README.md` (Ledger reasons and journal accounts).

### Taxes (`/tax/*`, V25)

Tax codes, effective-dated rates, country templates, partner/item tax profiles, estimates, the tax register and the VAT return summary. Reads of codes, settings, profiles and estimates are open to every signed-in role (document screens show tax); tax configuration commands and the register/return require **ADMIN or FINANCE** from V29. Rates are percentages with up to four decimals; amounts are rounded half-up to the workspace currency's decimals (LKR: 2). Method: [ARCHITECTURE.md, ADR-009](../architecture/ARCHITECTURE.md#adr-009-tax-calculation-rounding-and-effective-dated-rates-v25). Country templates are *a starting point to be verified by a qualified accountant; no certification is claimed*.

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/tax/codes` | `{items, today}`: every code `{id, code, name, applies_to (SALES/PURCHASES/BOTH), kind (STANDARD/ZERO_RATED/EXEMPT), output_account_code, input_account_code, active, template_regime, template_code, edited_at, used, item_count, partner_count, current_rate, components:[{id, seq, name, compound, used, current_rate, rates:[{id, effective_from, effective_to, rate, note, used, current}]}]}`; `effective_to` is derived (the day before the next version), rates newest first; `current_rate` of a code is today's combined rate (compound components count on the earlier ones), null when a component has no rate today; every role |
| GET | `/tax/settings` | `{settings:{prices_include_tax, rounding (PER_LINE/PER_DOCUMENT), regime, default_sales_code_id, default_purchase_code_id, exempt_code_id, updated_at}, currency, scale, today, templates:[{code, country, name, rounding, prices_include_tax, notes, disclaimer, applied, codes:[{code, name, applies_to, kind, rates}]}]}`; defaults (exclusive, per line) until saved; every role |
| POST | `/tax/settings` | `{pricesIncludeTax, rounding, defaultSalesCodeId?, defaultPurchaseCodeId?, exemptCodeId?}`: codes must be active and apply to the side (409), the exemption code must be EXEMPT; audited `TAX_SETTINGS_UPDATED` |
| POST | `/tax/codes` | `{code ([A-Z0-9][A-Z0-9_-]{0,19}), name, appliesTo, kind, outputAccountCode? (default OUTPUT_TAX), inputAccountCode? (default INPUT_TAX), components?:[{name, compound, effectiveFrom, rate}]}`: a STANDARD code needs 1–9 components (the first not compound), zero-rated/exempt codes none (409); duplicate code → 409; audited `TAX_CODE_CREATED` |
| POST | `/tax/codes/{id}` | `{name, appliesTo, outputAccountCode, inputAccountCode, active}`; code and kind are fixed. Deactivating or narrowing a code that is a workspace default → 409. Marks a template code as edited. Audited `TAX_CODE_UPDATED` |
| POST | `/tax/codes/{id}/components` | `{name, compound, effectiveFrom, rate}`: appends a component (next `seq`) with its first rate; STANDARD codes only; audited `TAX_COMPONENT_ADDED` |
| POST | `/tax/components/{id}` | `{name, compound}`; the first component is never compound; the compound flag of a component with recorded tax cannot change (409, and a DB guard); audited `TAX_COMPONENT_UPDATED` |
| POST | `/tax/components/{id}/rates` | `{effectiveFrom, rate, note?}`: a new rate version. 409 when a version already starts that day, or when it would start on or before the latest document date already taxed on the component (DB guard too). Audited `TAX_RATE_ADDED` |
| POST | `/tax/rates/{id}/remove` | Removes a version no tax line uses, never the component's last one and never one starting on or before the latest taxed date (409; the DB rejects any change to a used version). Audited `TAX_RATE_REMOVED` |
| POST | `/tax/templates/{regime}/apply` | No body. Applies a country template (`LK` = Sri Lanka VAT): creates missing codes with their rate history, adds missing rate versions to template codes nobody edited, keeps every other code (`kept`); settings take the template's rounding/price convention only when no template was applied before and its defaults only where none are set. Returns `{regime, created, updated, unchanged, kept}`; re-applying changes nothing. Unknown regime → 404. Audited `TAX_TEMPLATE_APPLIED` |
| GET | `/tax/partners/{id}` | `{partner:{id, name, type, tax_id, tax_registered, tax_exemption_reference, tax_exemption_valid_until, exemption_active, sales_tax_code_id, purchase_tax_code_id, sales_tax_code, purchase_tax_code}}`; every role. `GET /partners` rows carry the same columns |
| POST | `/tax/partners/{id}` | `{taxRegistered, exemptionReference?, exemptionValidUntil?, salesTaxCodeId?, purchaseTaxCodeId?}`: an exemption needs both the reference and the date (409); codes must be active and apply to the side. Audited `PARTNER_TAX_UPDATED` (shown in the partner's activity) |
| GET | `/tax/items/{id}` | `{item:{id, sku, name, sales_tax_code_id, purchase_tax_code_id, sales_tax_code, purchase_tax_code}}`; every role |
| POST | `/tax/items/{id}` | `{salesTaxCodeId?, purchaseTaxCodeId?}`; audited `ITEM_TAX_UPDATED`. The columns do not lock the item's SKU/unit/type |
| GET | `/tax/estimates/sales-orders/{id}?date=` | Read-only estimate of a sales order's lines (OUTPUT) at the rates effective on `date` (default today, Asia/Colombo): `{order_id, number, order_total, date, configured, available, message?, estimate}` where `estimate` is a calculation result (below). `configured` false without any tax code; `available` false with the reason in `message` when the codes cannot calculate (for example no rate effective on the date). Nothing is stored; the order's totals are unchanged; every role |
| GET | `/tax/estimates/purchase-orders/{id}?date=` | The same for a purchase order (INPUT); a supplier not recorded as tax-registered adds a warning |
| POST | `/tax/calculate` | Read-only preview, nothing stored: `{direction: OUTPUT\|INPUT, date, partnerId?, pricesIncludeTax? (null = setting), lines:[{lineNo, itemId?, quantity, unitPrice, discountPct?, taxCodeId?}]}` → the calculation result; every role |
| GET | `/tax/register?from=&to=&direction=&code=&q=&limit=&before=` | The tax register (`tax_lines`), newest posting date first, keyset-paged (`limit` 1–200, default 50): `{items, next, summary:{lines, base, output_tax, input_tax}}`; rows add `code, code_name, component, partner, partner_tax_id`; `q` matches document number, partner and document type. Customer invoices and credit notes (V26) write it; supplier invoices follow with V27; ADMIN or FINANCE |
| GET | `/tax/register/export?…` | The same filter as CSV (≤ 50,000 rows); ADMIN or FINANCE |
| GET | `/tax/return?from=&to=` | VAT return summary by posting date: `{from, to, currency, empty, codes:[{id, code, name, kind, output_base, output_tax, input_base, input_tax, documents}], components:[{code, component, rate, direction, base, tax}], totals:{output_standard_base, output_zero_rated_base, output_exempt_base, output_tax, input_standard_base, input_zero_rated_base, input_exempt_base, input_tax, net_payable}}` (a line's base counted once, from its first component); ADMIN or FINANCE |
| GET | `/tax/return/export?from=&to=` | The summary as CSV; ADMIN or FINANCE |

Calculation result (`TaxService.Result`, also the `estimate`): `{currency, scale, date, direction, partnerId, pricesIncludeTax, rounding, net, tax, gross, warnings, lines:[{lineNo, itemId, amount, taxCodeId, code, codeName, kind, source (LINE/EXEMPTION/ITEM/PARTNER/TENANT/NONE), accountCode, base, tax, gross, components:[{componentId, seq, name, compound, rateVersionId, rate, effectiveFrom, base, tax}]}], codes:[{taxCodeId, code, name, kind, accountCode, base, tax, components:[{componentId, seq, name, compound, rateVersionId, rate, base, tax}]}]}`. Code resolution per line: explicit `taxCodeId` (must be active and apply to the direction, else 409) → the partner's exemption valid on the document date (→ the exemption code) → the item's default → the partner's default → the workspace default; inactive or other-direction defaults are skipped; no code = untaxed with a warning.

```json
{"code":"VAT-STD","name":"VAT standard rate","appliesTo":"BOTH","kind":"STANDARD","outputAccountCode":null,"inputAccountCode":null,
 "components":[{"name":"VAT","compound":false,"effectiveFrom":"2024-01-01","rate":"18.0000"}]}
```

```json
{"taxRegistered":true,"exemptionReference":"VAT-EXM-0142","exemptionValidUntil":"2027-12-31","salesTaxCodeId":"opaque-code","purchaseTaxCodeId":null}
```

V29 requires an active posting account in the tenant chart for each new or changed account mapping and for reactivating
a tax code. Invalid selections return 409. The database checks new references using tenant/account-code foreign keys.
See the data model for legacy mapping corrections.

No `/state` keys (range 3500–3599 unused). Nothing in V25 writes `tax_lines`; `tax.TaxService#record` is the writer for V26/V27.

### Statutory tax and withholding (V41)

ADMIN and FINANCE manage versions, supplier withholding profiles and exports, and preview withholding on an
allocation. Payables readers (ADMIN, FINANCE, PLANNER and WAREHOUSE) can see what a payment
withholds. The payment route includes the full certificate only for ADMIN and FINANCE. Apply and
configuration commands use the normal CSRF and idempotency headers. The read-only preview POST uses
CSRF.

| Method | Path | Contract |
| --- | --- | --- |
| GET | `/tax/regimes` | Followed version, pending review, available versions, application history and review notes. |
| GET | `/tax/regimes/{regime}/versions/{version}/preview` | Proposed codes and effective-dated rates, preserved customizations and conflicts. |
| POST | `/tax/regimes/{regime}/versions/{version}/apply` | Apply the selected version after review. Tax lines and used rates retain their history. |
| POST | `/tax/withholding/codes` | `{code,name,rate,effectiveFrom,base,accountCode?}`, with `NET` or `GROSS` as the base and `WHT_PAYABLE` as the default liability account. |
| GET | `/tax/withholding/partners?q=&show=&limit=&after=` | Supplier profiles and withholding codes. Filter by `all`, `subject`, `exempt` or `expiring`. |
| GET, POST | `/tax/withholding/partners/{id}` | Read or update `{subject,taxCodeId?,exemptionReference?,exemptionFrom?,exemptionTo?}`. |
| GET | `/tax/withholding/certificates?from=&to=&supplier=&status=&q=&limit=&before=` | Paged certificate list with totals. |
| GET | `/tax/withholding/certificates/{id}`, `/tax/withholding/certificates/{id}/export` | Certificate and its payment and allocation snapshot, or an audited CSV download. |
| GET | `/tax/withholding/payments/{id}` | Estimate, certificate amounts or no withholding for the payment. |
| POST | `/tax/withholding/preview` | `{supplierId,paymentDate,amount,allocations:[{invoiceId,amount}]}` returns the estimated amount withheld and net disbursement. |
| POST | `/tax/components/{id}/levy` | `{levyCode}` classifies the component for the levy schedule. Use null to clear the code. |
| GET | `/tax/schedules/{schedule}?from=&to=`, `/tax/schedules/{schedule}/export?from=&to=` | Date-bounded `vat-output`, `vat-input`, `wht` or `levies` rows and totals, or audited review CSV. Screen results are capped at 1,000 rows. |

### Receivables (`/receivables/*`, V26)

Customer invoices from deliveries, credit notes, cash receipts with allocation, customer balances with ageing and
statements. Reads are open to **FINANCE** and **SALES** (ADMIN always); drafts are created, edited and cancelled by
FINANCE and SALES; posting, credit notes and receipts are **FINANCE** (and ADMIN) only. Every other role gets 403; a
record of another tenant is 404. Dates are `yyyy-MM-dd` business dates (Asia/Colombo); a document is never dated in the
future or inside a closed accounting period (409). Money is entered to the cent (receipt, allocation and credit amounts;
400 otherwise); prices may carry six decimals like sales order prices. Commands need an `Idempotency-Key`; a retry with
the same key returns the first result. Lists are keyset-paged (`limit` 1–200, default 25; `before` = the previous page's
`next`, `""` on the last page) and return `{items, next, counts}`.

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/receivables/invoices?status=&customerId=&q=&from=&to=&limit=&before=` | Invoices newest first. `status`: `all` (default), `draft`, `open` (POSTED or PARTLY_PAID), `overdue` (open, past due today), `paid` (PAID or CREDITED), `cancelled`; `q` matches number, customer and customer reference; `from`/`to` the invoice date. Rows: `id, number, status, customer_id, customer, customer_reference, invoice_date, due_date, net_amount, tax_amount, gross_amount, credited_amount, paid_amount, open_amount, line_count, days_overdue`; `counts: {all, draft, open, overdue, paid, cancelled, open_amount, overdue_amount}`; FINANCE/SALES |
| GET | `/receivables/invoices/{id}` | `{invoice, lines, taxes, preview?, creditNotes, allocations, returns, journal, activity}`: header with the customer's billing address and tax ID, terms, people and `days_overdue`; lines (`kind` DELIVERY/CHARGE, delivery reference and date, sales order and line, product, `tax_code`, `income_account_name`, `credited_net`); `taxes` = recorded tax per code and component (posted); `preview` = a draft's live figures (the shape of `POST …/preview`) or `{error}` when it cannot be calculated now; `returns` = customer returns of its deliveries posted after the invoice that no credit note credited yet; `journal` = the posted entry's lines; FINANCE/SALES |
| GET | `/receivables/uninvoiced?customerId=&invoiceId=&q=` | Delivered quantities on no draft or posted invoice: `customers: [{customer_id, customer, deliveries, delivered_net, oldest}]` and, with `customerId`, `items` (≤ 500, oldest first: `id, reference, delivered_on, delivered, returned, quantity` (= delivered − returned), `delivered_net` (dispatched net less return credits), the sales order and line with `unit, factor, unit_price, discount_pct`, `sku, product, uom`). `invoiceId` counts that draft's own deliveries as available; FINANCE/SALES |
| POST | `/receivables/invoices/preview?invoiceId=` | Read-only: the invoice body below → `{customer_id, customer, invoice_date, due_date, prices_include_tax, net_amount, tax_amount, gross_amount, delivered_net, revenue_adjustment, charges_net, lines, taxes, warnings}` (tax from `tax.TaxService` on the invoice date; nothing stored); FINANCE/SALES |
| POST | `/receivables/invoices` | Draft `{customerId, invoiceDate, dueDate?, customerReference?, notes?, lines:[{deliveryId?, description?, quantity?, unit?, unitPrice?, discountPct?, taxCodeId?, incomeAccount?}]}` (1–200 lines). A delivery line names a delivered delivery of the customer that is on no other draft or posted invoice (409; a DB unique index too): its quantity is the delivered quantity less returns posted so far, `unitPrice`/`discountPct` default to the sales order line's. A charge line (no `deliveryId`) needs `description` and `unitPrice`; `quantity` defaults to 1, `unit` to `ea`, `incomeAccount` to `SALES_REVENUE` (an active postable INCOME account, 409). `taxCodeId` overrides the resolved code (an active code for sales). `dueDate` null = invoice date + the customer's payment days (never before the invoice date, 409). Returns the preview figures with `id, number (INV-…), status`. Audited `INVOICE_DRAFTED`; FINANCE/SALES |
| POST | `/receivables/invoices/{id}` | Replaces a DRAFT (same body; 409 otherwise). Audited `INVOICE_DRAFT_UPDATED`; FINANCE/SALES |
| POST | `/receivables/invoices/{id}/cancel` | `{reason}` (5–400): DRAFT → CANCELLED; its deliveries become available again; a posted invoice is never cancelled (409: issue a credit note). Audited `INVOICE_CANCELLED`; FINANCE/SALES |
| POST | `/receivables/invoices/{id}/post` | No body. DRAFT → POSTED: recomputes the lines (returns posted since the draft are deducted) and the tax on the invoice date, records the tax (`tax_lines`, source `CUSTOMER_INVOICE`) and posts one entry (below). 409 when the date is in the future or a closed period, a delivery was invoiced elsewhere, or the total is zero. Audited `INVOICE_POSTED`; FINANCE |
| GET | `/receivables/credit-notes?kind=&customerId=&q=&limit=&before=` | Credit notes newest first. `kind`: `all` (default), `allowance`, `return`; `q` matches the number, invoice number and customer; `counts: {all, allowance, return, gross_amount}`; FINANCE/SALES |
| GET | `/receivables/credit-notes/{id}` | `{creditNote, lines, taxes, journal}`: the invoice (`invoice_number`, `invoice_status`, `invoice_open_amount`), the return (`return_number`, `return_quantity`, `return_credit`), `ar_amount`, `revenue_amount`; lines with `invoice_line_no`, `account`, `tax_code`; FINANCE/SALES |
| POST | `/receivables/credit-notes` | `{invoiceId, kind: ALLOWANCE\|RETURN, returnId?, creditDate, reason (5–400), lines?:[{invoiceLineId, netAmount, description?}]}` against a POSTED or PARTLY_PAID invoice, dated on or after the invoice. ALLOWANCE: each invoice line at most once, `netAmount` never more than what is left to credit on the line (409). RETURN: `returnId` = a customer return of one of the invoice's deliveries posted after the invoice and not credited yet (409; a DB unique index too); `lines` empty, the amounts follow from the returned quantity at the invoiced price. Tax at the invoice's codes and rates (negative `tax_lines`, source `CUSTOMER_CREDIT_NOTE`); the gross never exceeds the invoice's open amount (409). Posted when issued; returns `{id, number (CN-…), …}`. Audited `CREDIT_NOTE_POSTED`; FINANCE |
| GET | `/receivables/receipts?status=&customerId=&q=&limit=&before=` | Receipts newest first. `status`: `all` (default), `unallocated` (posted with an advance left), `posted`, `reversed`; `q` matches number, reference and customer. Rows: `id, number, status, customer_id, customer, receipt_date, amount, allocated_amount, unallocated_amount, method, reference, settlement_account, reversed_on`; `counts: {all, unallocated, posted, reversed, unallocated_amount}`; FINANCE/SALES |
| GET | `/receivables/receipts/{id}` | `{receipt, allocations, journal, activity}`; allocations (`kind` RECEIPT/ADVANCE/REVERSAL, `allocated_on`, invoice number, due date and current status) in date order; FINANCE/SALES |
| POST | `/receivables/receipts` | `{customerId, receiptDate, amount, method (BANK_TRANSFER\|CHEQUE\|CASH\|CARD\|OTHER), settlementAccount? (default BANK; an active postable ASSET account other than ACCOUNTS_RECEIVABLE, 409), reference?, notes?, allocations?:[{invoiceId, amount}]}`. `allocations` null = oldest due first; `[]` keeps the whole amount as an advance. Each allocation: an open invoice of the same customer dated on or before the receipt, at most once, never more than its open amount; the total never more than the receipt (409). The rest is held as an advance. Returns `{id, number (RCT-…), status, allocated_amount, unallocated_amount, allocations, entryId}`. Audited `RECEIPT_POSTED`; FINANCE |
| POST | `/receivables/receipts/{id}/allocate` | `{date, allocations?}` applies the unallocated advance of a POSTED receipt on `date` (on or after the receipt and each invoice); null = oldest due first. Audited `RECEIPT_ALLOCATED`; FINANCE |
| POST | `/receivables/receipts/{id}/reverse` | `{date, reason (5–400)}`: POSTED → REVERSED on or after the receipt and its latest allocation (a bounced cheque); every allocation gets a negative REVERSAL row, so the invoices are open again. Audited `RECEIPT_REVERSED`; FINANCE |
| GET | `/receivables/customers?asOf=&q=&all=&limit=&before=` | Ageing per customer as of `asOf` (default today; documents dated up to it): `not_due, days_1_30, days_31_60, days_61_90, days_over_90` (open invoice amounts by days past due on `asOf`), `overdue`, `unapplied` (advances), `balance` (open − unapplied), `uninvoiced` and `uninvoiced_deliveries`, `open_invoices`, `overdue_invoices`, `oldest_days_overdue`, `payment_days`, `credit_limit`, `active`; customers with nothing open are left out unless `all=true`; sorted by name (`limit` 1–200, default 100). `{asOf, items, next, totals}` with `totals` over every matching customer; FINANCE/SALES |
| GET | `/receivables/customers/{id}/open-items` | `{customer (with open_balance), invoices (open, oldest due first, with days_overdue), receipts (posted, with an advance left; V46 adds `settlement_account` and `refunded_amount`)}`; FINANCE/SALES |
| GET | `/receivables/customers/{id}/statement?from=&to=` | Statement (default: the 90 days up to today; at most five years): `{customer, from, to, opening, lines:[{date, type (INVOICE\|CREDIT_NOTE\|RECEIPT\|RECEIPT_REVERSAL; V46: REFUND (debit), REFUND_REVERSAL (credit), WRITE_OFF (credit), WRITE_OFF_REVERSAL (debit)), id, number, reference, description, debit, credit, balance}], debits, credits, closing, ageing (at `to`), reconciliation: {statement_balance, uninvoiced, returns_awaiting_credit, ledger_balance}}`; FINANCE/SALES |
| GET | `/receivables/customers/{id}/statement/export?from=&to=` | The statement as CSV (`customer-statement-<to>.csv`: header, opening, lines with running balance, closing, ageing); FINANCE/SALES |

Postings (source `SYSTEM`, dated on the document date, reference = the document number; no new ledger account):
**invoice** Dr `ACCOUNTS_RECEIVABLE` for the gross less the net dispatch already posted / Cr the tax code's output
account (normally `OUTPUT_TAX`), each charge line's income account, and `SALES_REVENUE` for the invoiced net of the
delivery lines less their dispatched net (a debit when lower; tax-inclusive prices move the tax out of revenue);
**allowance credit note** Dr `SALES_RETURNS` (delivery lines) or the charge's income account and the output tax / Cr
`ACCOUNTS_RECEIVABLE`; **return credit note** Dr the output tax and `SALES_REVENUE` for the invoiced less the returned
net / Cr `ACCOUNTS_RECEIVABLE` (the customer return itself keeps its V3 posting); **receipt** Dr the settlement account
/ Cr `ACCOUNTS_RECEIVABLE` (allocated) and `CUSTOMER_ADVANCES` (rest); **advance applied** Dr `CUSTOMER_ADVANCES` / Cr
`ACCOUNTS_RECEIVABLE`; **reversal** the receipt's entry mirrored on the reversal date.

```json
{"customerId":"opaque-customer","invoiceDate":"2026-12-01","dueDate":null,"customerReference":"PO-7781","notes":"",
 "lines":[{"deliveryId":"opaque-delivery","description":null,"quantity":null,"unit":null,"unitPrice":null,"discountPct":null,"taxCodeId":null,"incomeAccount":null},
          {"deliveryId":null,"description":"Freight to Kandy","quantity":"1","unit":"trip","unitPrice":"8500","discountPct":null,"taxCodeId":null,"incomeAccount":"SALES_REVENUE"}]}
```

```json
{"customerId":"opaque-customer","receiptDate":"2026-12-01","amount":"250000.00","method":"CHEQUE","settlementAccount":"BANK",
 "reference":"CHQ 004512","notes":"","allocations":[{"invoiceId":"opaque-invoice","amount":"177000.00"}]}
```

```json
{"invoiceId":"opaque-invoice","kind":"ALLOWANCE","returnId":null,"creditDate":"2026-12-01","reason":"Price allowance for scuffed cartons",
 "lines":[{"invoiceLineId":"opaque-line","netAmount":"3900.00","description":null}]}
```

`/state` key `receivables` (order 3600, ADMIN/FINANCE/SALES only): `{overdue_invoices, overdue_amount, open_invoices,
open_amount, drafts, ready_to_invoice, ready_customers, unapplied_receipts, unapplied_amount, overdue:[≤ 5 rows: id,
number, customer_id, customer, due_date, open_amount, days_overdue]}` (oldest due first) for the attention center.

#### Customer refunds and write-offs (V46)

Refunds of customer advances and write-offs of invoice balances. **FINANCE and ADMIN only**, reads included (SALES and
every other role 403; another tenant's records 404; the FINANCE module gates them like the rest of `/receivables/**`).
Same rules as above: business dates, never in the future or a closed period, money to the cent, an `Idempotency-Key`
on every command, keyset-paged lists `{items, next, counts}` (`limit` 1–200, default 25), CSV exports of at most 10,000
rows.

| Method | Path | Purpose |
|---|---|---|
| GET | `/receivables/refunds?status=&customerId=&receiptId=&q=&limit=&before=` | Refunds newest first. `status`: `all` (default), `posted`, `reversed`; `q` matches number, reference, receipt number and customer. Rows: `id, number, status, customer_id, customer, receipt_id, receipt_number, refund_date, amount, method, settlement_account, reference, notes, reversed_on, reversal_reason, created_at, created_by_name`; `counts: {all, posted, reversed, posted_amount}` |
| GET | `/receivables/refunds/export?status=&customerId=&receiptId=&q=` | The same rows as CSV (`customer-refunds-<date>.csv`) |
| GET | `/receivables/refunds/{id}` | `{refund, journal, activity}`: the refund with the receipt (`receipt_number`, `receipt_date`, `receipt_amount`, `receipt_status`, `receipt_advance_left`), `settlement_account_name`, people; `journal` = the refund's entry and its reversal |
| POST | `/receivables/refunds` | `{receiptId, refundDate, amount, method (BANK_TRANSFER\|CHEQUE\|CASH\|CARD\|OTHER), settlementAccount? (default: the receipt's; an active postable ASSET account other than ACCOUNTS_RECEIVABLE, 409), reference?, notes?}`: pays back part or all of a POSTED receipt's unapplied advance — never more than is left (409), dated on or after the receipt. Posts Dr `CUSTOMER_ADVANCES` / Cr the settlement account; the receipt's `refunded_amount` grows and its `unallocated_amount` falls. Returns `{id, number (RFD-…), status, receiptId, advanceLeft, entryId}`. Audited `CUSTOMER_REFUND_POSTED` |
| POST | `/receivables/refunds/{id}/reverse` | `{date, reason (5–400)}`: POSTED → REVERSED on or after the refund (a returned transfer): the opposite entry, the advance restored. Audited `CUSTOMER_REFUND_REVERSED`. A receipt is not reversed while a refund of its advance stands (409) |
| GET | `/receivables/write-offs?status=&customerId=&invoiceId=&q=&limit=&before=` | Write-offs newest first. `status`: `all` (default), `mine` (awaiting the viewer's approval), `draft`, `submitted`, `posted`, `reversed`, `cancelled`; `q` matches number, invoice number, customer and reason. Rows: `id, number, status, kind (BAD_DEBT\|SMALL_BALANCE), batch_id, customer_id, customer, invoice_id, invoice_number, invoice_status, invoice_open_amount, due_date, write_off_date, amount, reason, approval_required, submitted_at, posted_at, reversed_on, reversal_reason, created_at, created_by, created_by_name, submitted_by_name, approved_by_name`; `counts: {all, mine, draft, submitted, posted, reversed, cancelled, submitted_amount, posted_amount}` |
| GET | `/receivables/write-offs/export?status=&customerId=&invoiceId=&q=` | CSV (`customer-write-offs-<date>.csv`) |
| GET | `/receivables/write-offs/policy` | The `CUSTOMER_WRITE_OFF` approval policy `{documentType, approvalRequired, amountThreshold, approverRoles, customized, wired, updatedAt, updatedBy}` (changed by ADMIN through `POST /admin/approval-policies/CUSTOMER_WRITE_OFF`; approver roles: FINANCE or none, ADMIN always) |
| GET | `/receivables/write-offs/small-balances?maxAmount=&customerId=&date=` | Preview of the bulk write-off: open invoices whose open amount less write-offs already waiting is above zero and at most `maxAmount` (above zero and at most 10,000, 409; not a number, 400), last settled on or before `date` (default today), oldest due first: `{maxAmount, date, items:[{id, number, customer_id, customer, invoice_date, due_date, status, gross_amount, open_amount, pending, amount, approval_required}], count, total, approvalRequired, more (more than 200), policy}` |
| GET | `/receivables/write-offs/{id}` | `{writeOff, mayApprove, policy, journal, others, activity}`: the write-off with the invoice's figures (`invoice_gross_amount, invoice_tax_amount, invoice_paid_amount, invoice_credited_amount, invoice_written_off_amount, invoice_open_amount`, status, dates) and people; `mayApprove` = SUBMITTED and the viewer is an approver who neither created, last edited nor submitted it; `others` = the invoice's other write-offs (not cancelled) |
| POST | `/receivables/write-offs` | Draft `{invoiceId, writeOffDate, amount, reason (5–400)}` against a POSTED or PARTLY_PAID invoice with an open amount: the date on or after the invoice and its latest allocation, credit note or write-off (409), the amount never more than the open amount less the other DRAFT/SUBMITTED write-offs of the invoice (409). Returns `{id, number (WO-…), status, invoiceId, amount, entryId, invoiceStatus, invoiceOpen}`. Audited `CUSTOMER_WRITE_OFF_CREATED` |
| POST | `/receivables/write-offs/{id}` | Replaces a DRAFT (same body; the same customer). Audited `CUSTOMER_WRITE_OFF_UPDATED` |
| POST | `/receivables/write-offs/{id}/submit` | No body. DRAFT → SUBMITTED, the rules checked again and the policy evaluated on the amount: above the threshold (or any amount without one) it waits for approval; otherwise it posts at once (audited `CUSTOMER_WRITE_OFF_AUTO_APPROVED`). Audited `CUSTOMER_WRITE_OFF_SUBMITTED` |
| POST | `/receivables/write-offs/{id}/approve` | No body. SUBMITTED → POSTED by an approver role of the policy (403 otherwise) who neither created, last edited nor submitted it (409, ADMIN included; a database check too); 409 when the invoice has since been paid below the amount. Audited `CUSTOMER_WRITE_OFF_APPROVED` |
| POST | `/receivables/write-offs/{id}/return` | `{reason}`: SUBMITTED → DRAFT. Audited `CUSTOMER_WRITE_OFF_RETURNED` |
| POST | `/receivables/write-offs/{id}/cancel` | `{reason}`: DRAFT or SUBMITTED → CANCELLED (a posted write-off is reversed instead, 409). Audited `CUSTOMER_WRITE_OFF_CANCELLED` |
| POST | `/receivables/write-offs/{id}/reverse` | `{date, reason}`: POSTED → REVERSED on or after the write-off (the debt was recovered): the opposite entry, the invoice open again. Audited `CUSTOMER_WRITE_OFF_REVERSED` |
| POST | `/receivables/write-offs/small-balances` | `{maxAmount (above zero, at most 10000), writeOffDate, reason, customerId?, invoiceIds? (≤ 200, from the preview)}`: one SMALL_BALANCE write-off per invoice that still qualifies (each listed invoice must, 409; none at all, 409; more than 200, 409), each created and submitted under the policy, grouped by a batch number. Returns `{batch (WOB-…), count, posted, awaitingApproval, total, items}`. Audited `CUSTOMER_WRITE_OFF_BATCH` plus each write-off's own events |

Postings (source `SYSTEM`, reference = the document number, dated on the document or reversal date): **refund** Dr
`CUSTOMER_ADVANCES` / Cr the settlement account; **write-off** Dr `BAD_DEBT_EXPENSE` (a new system EXPENSE account
under `EXPENSES`, created for every tenant) / Cr `ACCOUNTS_RECEIVABLE` for the amount written off, tax included;
reversals mirror them. **A write-off does not reverse output tax**: no tax line is written and `OUTPUT_TAX` is
untouched; bad-debt tax relief is outside the ERP. A posted write-off settles the invoice like an allocation
(`written_off_amount`; the invoice becomes PAID when nothing is left), a refund raises what the customer owes
(`customer_open_balance` adds refunds and subtracts posted write-offs). Refunds and write-offs and their reversals are
statement lines and count in the ageing as of any date; the period-close receivables reconciliation (V28) includes them.

```json
{"receiptId":"opaque-receipt","refundDate":"2026-12-04","amount":"40000.00","method":"BANK_TRANSFER","settlementAccount":"BANK",
 "reference":"CBI-RF-2611","notes":"Part of the advance paid back"}
```

```json
{"invoiceId":"opaque-invoice","writeOffDate":"2026-12-04","amount":"350.00","reason":"Bank charges deducted by the customer"}
```

`/state` key `receivables_settlement` (order 5600, ADMIN/FINANCE only): `{write_offs_awaiting_approval,
write_offs_awaiting_amount, write_offs_awaiting_my_approval, write_off_drafts, refundable_advances, refundable_amount,
refundable_after_days (30), awaiting:[≤ 5: id, number, amount, write_off_date, submitted_at, invoice_number, customer,
submitted_by_name], refundable:[≤ 5 oldest: id, number, customer_id, customer, receipt_date, unallocated_amount,
days_held]}`; `refundable_*` counts posted receipts holding an advance received more than 30 days ago.

Lifecycle actions: `approve` (an approver role of the `MANUFACTURING_ORDER` policy — default PLANNER, ADMIN always — distinct from the creator; orders the policy auto-approves are created APPROVED); `reserve` (PLANNER/WAREHOUSE); `issue` (WAREHOUSE); `start`, `pause`, `resume` (OPERATOR/PLANNER); `close`, `cancel` (PLANNER). Cancellation is available only before material issue, with reservations safely released. Issued order cancellation is blocked until a controlled return/variance procedure exists.

Examples:

```json
{"bomId":"opaque-approved-revision","machineId":"opaque-work-center","salesOrderId":null,"quantity":"1000","priority":"NORMAL","dueDate":"2026-11-05","salesOrderLineId":"opaque-sales-line"}
```

`salesOrderLineId` (optional) plans the order for a line of a CONFIRMED/PARTIAL sales order: the BOM product must match the line's product and planned quantity (non-cancelled orders, less scrap) cannot exceed the line's base quantity. A bare `salesOrderId` still works when that order has exactly one line of the BOM product.

```json
{"customerId":"opaque-customer","customerReference":"PO-4471","dueDate":"2026-12-05","notes":"",
 "lines":[{"id":null,"productId":"opaque-bottle","quantity":"120","unit":"box","unitPrice":"1375","discountPct":"5"},
          {"id":null,"productId":"opaque-cap","quantity":"12000","unit":null,"unitPrice":"7.8","discountPct":"0"}]}
```

```json
{"reference":"DN-2026-01","lots":[{"lotId":"opaque-lot-a","quantity":"4000"},{"lotId":"opaque-lot-b","quantity":"500"}]}
```

Sales lines (V9) store the entered `quantity`, `unit`, `factor` (base units per entered unit), `base_quantity` (exact), `unit_price` per entered unit and `base_unit_price` (= unit price / factor, 6 dp); `line_total` = quantity × unit price × (1 − discount). Dispatch, `delivered`/`returned`, `outstanding`, manufacturing demand and planning are base quantities; the detail's lines add `uom` (base unit). Per delivery, revenue/receivable = base quantity ÷ factor × unit price × (1 − discount), rounded once; the delivery that completes a line absorbs the rounding residual so line revenue equals the line total. A customer return reverses `credit_amount` (Dr SALES_REVENUE / Cr ACCOUNTS_RECEIVABLE) and `cost_amount` (Dr FG_INVENTORY / Cr COST_OF_GOODS_SOLD) for the returned share of the delivery; returning the rest of a delivery reverses exactly what remains.

```json
{"goodQty":"400","scrapQty":"5","labourCost":"2500.00","machineCost":"1800.00","notes":"Five startup rejects; partial run"}
```

```json
{"productId":"opaque-finished-item","revision":"R04","outputQty":"1000","yieldFactor":"0.98","lines":[{"itemId":"opaque-resin","quantity":"22"}]}
```

```json
{"unit":"bag","factor":"25","purchase":true,"sales":false}
```

Units: stock, BOM quantities and documents are stored in the item's base unit. `GET /items/{id}/convert?quantity=3&unit=bag` returns `{"baseQuantity":75,"baseUnit":"kg","exact":true,...}`. Other features convert with `catalog.UnitService.toBase(actor, itemId, quantity, unit)` (or `toBaseExact`, which refuses rounding) inside their own transaction; purchase-order lines and goods receipts use it since V6, sales-order lines since V9 (supplier invoice lines are still entered in the base unit).

Errors use HTTP 400 (invalid input), 401 (unauthenticated), 403 (role/CSRF/password change required/two-step sign-in code or set-up required), 404 (missing/unowned record), 409 (business state/quantity/reference conflict), 429 (login limit; account sign-in lockout, EP-1b; repeated wrong current passwords; repeated wrong two-step sign-in codes; the per-user and per-workspace request limit, MB-14a), and sanitized 500s. The body depends on where the error is raised:

| Cause | Status | Body |
|---|---|---|
| Business rule (`Store.require`), unknown or foreign record (`Store.one`), bad date | 409 / 404 / 400 | `application/problem+json`: `{type, title, status, detail, instance}`; the message is in `detail` |
| Bean Validation failure, malformed JSON, missing `Idempotency-Key` | 400 | `application/problem+json`; `detail` is generic |
| Business rule raised by a database trigger (SQLSTATE P0001, e.g. immutable history, approved BOMs, item identity, last administrator) | 409 | `application/problem+json`; `detail` is the trigger's message |
| Repeated external reference (MB-27c, V98): a bank transfer reference or cheque number already recorded in the workspace within its scope (customer receipt, customer refund, supplier payment, supplier refund, POS bank/QR tender; see `docs/database/MODEL.md`, V98) | 409 | `application/problem+json` `{"code":"DUPLICATE_REFERENCE","field":"reference","detail":"This bank transfer reference is already recorded on a posted receipt into the same account. …",requestId,…}`; nothing is posted. The `detail` names the rule (receipt transfer, receipt cheque, refund, supplier payment, supplier refund transfer or cheque, POS bank tender), never the index or the other workspace. The same key retried with the same `Idempotency-Key` replays the first result instead |
| Other database constraint violation | 409 | `{"message":"This transaction violates a record, quantity or accounting constraint…"}` |
| Role not allowed | 403 | `{"message":"Your role cannot perform this action"}` |
| Read outside the role's pages, or a `GET` without a read rule (EP-1a) | 403 | `{"message":"Your role cannot view this information"}` |
| Missing/expired CSRF token | 403 | `{"message":"Access denied or session token expired. Refresh and try again."}` |
| Temporary password not yet replaced | 403 | `{"message":"Change your temporary password to continue","code":"PASSWORD_CHANGE_REQUIRED"}` |
| Two-step sign-in code still due (V17) | 403 | `{"message":"Enter the code from your authenticator app to finish signing in","code":"MFA_REQUIRED"}` |
| Administrator without two-step sign-in (V17) | 403 | `{"message":"Set up two-step sign-in to continue","code":"MFA_SETUP_REQUIRED"}` |
| Not signed in, or session revoked | 401 | `{"message":"Please sign in"}` |
| Login rate limit | 429 | `{"message":"Too many sign-in attempts. Try again in one minute."}` (EP-1b: per client address, read from `X-Forwarded-For` only when the connection comes from a trusted proxy) |
| Account sign-in lockout (EP-1b) | 429 | `{"message":"Too many failed sign-ins for this account. Try again in N minutes.","code":"ACCOUNT_LOCKED"}` with `Retry-After` (seconds); after 5 failed sign-ins to one account within 15 minutes from any address, for 15 minutes; stored in the database |
| Unexpected server fault (EP-1b) | 500 | `application/problem+json`; `detail` "The request could not be completed. Try again or contact your administrator."; logged once at ERROR with the stack trace and the `requestId` |
| Password change attempt limit (V9) | 429 | `application/problem+json`; `detail` "Too many incorrect current passwords. Try again in N minutes." |
| Two-step sign-in code attempt limit (V17) | 429 | `application/problem+json`; `detail` "Too many incorrect codes. Try again in N minutes." |
| Request limit (MB-14a) | 429 | `application/problem+json` `{"title":"Too Many Requests","status":429,"detail":"Your workspace is sending too many requests. Wait a moment and try again.","message":(same),"code":"WORKSPACE_RATE_LIMITED",requestId}` with `Retry-After` (whole seconds); when the user's (or session's) own bucket refused, `"code":"USER_RATE_LIMITED"` and `"detail":"You are sending too many requests. Wait a moment and try again."`; see Production operations (MB-14a) |
| Business write while the licence makes the workspace read-only (V36) | 403 | `{"message":"Read-only: … Your data is safe and can still be viewed and exported. …","code":"LICENCE_READ_ONLY","state":"EXPIRED"}` (`state` EXPIRED, MISSING or INVALID) |
| Creating or reactivating a user beyond the licence's `maxActiveUsers` (V36, trigger) | 409 | `application/problem+json`; `detail` "Your licence allows N active users and N are active. Deactivate a user or install a licence with more users." |
| Rejected licence file (V36) | 422 / 413 | `{"message","code"}`, `code` `LICENCE_…` (see Licensing) |

Clients should show `message`, falling back to `detail`. A lost response is resolved by retrying with the same key, not creating another logical transaction.

Request ids (EP-1b): every response carries an `X-Request-Id` header. A trusted proxy (`TRUSTED_PROXIES`; MB-14a: the gateway and nginx set it) may send one (8–128 characters: letters, digits, `.`, `_`, `:`, `-`, starting with a letter or digit); any other value, and any id sent by a client directly, is replaced by a generated UUID. Every `application/problem+json` body also carries it as `requestId`, and every server log line of that request carries it in brackets. Audit entries and sign-in events store it as `request_id`. MB-14a: with JSON logs, every log line of the request also carries `tenantId` (the workspace), `userId` (the user or platform operator id, never an email address) and `route` (`METHOD /path`, no query string) as fields; background jobs log under `job-<job id>-<attempt>` and the outbox relay under `outbox-<uuid>`.

`/state` key `purchases` is one summary row per purchase order (supplier, status, total, `line_count`, aggregated item names as `item`, summed base `quantity`/`received`/`returned` with `uom` when all lines share one); it replaces the former single-item rows. MRP `incoming` = open base quantity on lines of APPROVED/PARTIAL orders.
`/state` key `bomCosts` (V7) carries the roll-up of every revision (`bom_id, unitCost, singleLevelCost, levels, depth, missingBoms, cycle, active, source_bom_id, source_revision, semi_finished`); `orders` rows carry `parent_order_id`; `mrp` rows keep their original columns and add the multi-level ones listed above (without `pegging`).

`/state` keys `sales` (one summary row per order: totals, line count, aggregated product names, summed base quantity/delivered/returned with `uom` when all lines share one) and `salesLines` (open lines of confirmed orders with `planned` quantity, for the manufacturing-order dialog; `quantity` is the base quantity, V9 adds `entered_quantity` and `unit`) replace the former single-item `sales` rows.

The workspace snapshot caps each operational list at 250 and BOM lines at 1,000. UI pagination applies inside those bounds; exports contain the loaded records. Lists move to cursor-based endpoints feature by feature. Since V8 the snapshot no longer contains the `audit` key (`GET /admin/audit`); V9 removed `users` (`GET /admin/users`), `receipts` (`GET /purchases/receipts`), `ledger` (`GET /inventory/ledger`) and `journal` (`GET /reports/journal`). The Manufacturing orders, Shop floor, Quality control and Costs & reports screens read `GET /manufacturing/orders`, `/quality/inspections`, `/reports/costs` and `/reports/journal`; `orders`, `inspections`, `lots`, `sales`, `purchases` remain for the dashboard, attention counts, pickers and exports.

### Payables (`/payables/*`, V27)

Reads: FINANCE, ADMIN, PLANNER and WAREHOUSE (403 for other roles); commands: FINANCE and ADMIN. Every record is
tenant-scoped (404 for another tenant's id). Amounts are decimals (at most six places), dates `yyyy-MM-dd` (Asia/Colombo). Commands need an `Idempotency-Key`; a retry with the same key and body
returns the first result. Balances owed to a supplier are positive. Supplier invoices matched to a purchase order are
posted through `POST /purchases/orders/{id}/invoices` (above).

| Method | Path | Purpose |
|---|---|---|
| GET | `/payables/invoices?status=&supplierId=&q=&limit=&before=` | Supplier invoices (both kinds), newest first, keyset-paged. `status`: `all` (default), `open`, `due` (open, due in the next 7 days), `overdue`, `paid`. Rows: `number, kind (PURCHASE_ORDER/EXPENSE), supplier, supplier_reference, purchase_order, invoice_date, due_date, amount, tax_amount, non_recoverable_tax, total_amount, open_amount, payment_status (OPEN/PARTIAL/PAID), overdue, days_past_due`; `counts: {open, due, overdue, open_amount, overdue_amount}` |
| GET | `/payables/invoices/{id}` | `{invoice, lines (order lines with entered unit/quantity/price and tax code, or expense lines), taxLines, debitNotes, settlements (payments, advances, debit notes; negative = reversed), pendingPayments (draft/submitted), entries (journal entries with their lines), activity}` |
| POST | `/payables/invoices` | Invoice without a purchase order `{supplierId, supplierReference, invoiceDate, dueDate?, notes?, lines:[{description, account, amount (net), taxCodeId?}]}` (≤ 50 lines; active postable EXPENSE accounts; a supplier number once per supplier, 409). Posts Dr each expense account / Cr ACCOUNTS_PAYABLE plus the tax. Audited `SUPPLIER_INVOICE_POSTED`; returns `{id, number, status, amount, taxAmount, nonRecoverableTax, totalAmount, dueDate, taxWarnings}` |
| GET | `/payables/open-invoices?supplierId=&paymentId=` | A supplier's open invoices, oldest due first (≤ 200), with `pending_amount` (planned on other draft/submitted payments, excluding `paymentId`) and `available` (open − pending) |
| POST | `/payables/invoices/{id}/debit-notes` | Price allowance `{amount (net), reason, supplierReference?, noteDate?, taxCodeId?}`: net + tax (at the invoice's code unless another purchase code is named) never above the invoice's open amount (409); applied to the invoice at once. Posts Dr ACCOUNTS_PAYABLE / Cr the invoice's cost account and Cr INPUT_TAX for recoverable tax. Audited `SUPPLIER_DEBIT_NOTE_POSTED`; returns `{id, number, netAmount, taxAmount, totalAmount, invoiceOpen}` |
| GET | `/payables/debit-notes?supplierId=&q=&limit=&before=` | Debit notes (ALLOWANCE and RETURN), newest first, keyset-paged, with `invoice_number` and `open_amount` (not yet applied) |
| POST | `/payables/debit-notes/{id}/apply` | `{allocations:[{invoiceId, amount}]}`: applies a note's open rest to open invoices of the same supplier (no posting: both sides are in payables). Audited `SUPPLIER_DEBIT_NOTE_APPLIED` |
| GET | `/payables/payments?status=&supplierId=&q=&limit=&before=` | Payments, newest first, keyset-paged. `status`: `all`, `DRAFT`, `SUBMITTED`, `POSTED`, `REVERSED`, `CANCELLED` or `mine` (submitted and approvable by the viewer). Rows add `supplier, run_number, planned_amount, line_count, advance_open` and people's names; `counts: {draft, submitted, mine}` |
| GET | `/payables/payments/{id}` | `{payment, lines (planned allocation), allocations (what it settled), entries, activity, mayApprove, approverRoles}` |
| POST | `/payables/payments` | Draft `{supplierId, paymentDate, amount, method (BANK_TRANSFER/CHEQUE/CASH/CARD/OTHER), settlementAccount? (default BANK; an active postable ASSET account other than receivables, inventory, advances and input tax), reference?, notes?, allocations:[{invoiceId, amount}]}`: allocations ≤ the amount and ≤ what each invoice has available (409); the rest becomes an advance. Audited `SUPPLIER_PAYMENT_CREATED` |
| POST | `/payables/payments/{id}` | Replaces a DRAFT (same body); the editor becomes the last editor. Audited `SUPPLIER_PAYMENT_UPDATED` |
| POST | `/payables/payments/{id}/submit` | DRAFT → SUBMITTED, or straight to POSTED when the `SUPPLIER_PAYMENT` policy needs no approval for the amount (audited `SUPPLIER_PAYMENT_AUTO_APPROVED`). Re-checks every allocation and the open period |
| POST | `/payables/payments/{id}/approve` | SUBMITTED → POSTED on the payment date: Dr ACCOUNTS_PAYABLE (allocated) + Dr SUPPLIER_ADVANCES (rest) / Cr the settlement account. 403 for a role the policy does not name; 409 for its creator, last editor or submitter (ADMIN included). Audited `SUPPLIER_PAYMENT_APPROVED` |
| POST | `/payables/payments/{id}/return`, `/cancel`, `/reverse` | `{reason}`: SUBMITTED → DRAFT; DRAFT/SUBMITTED → CANCELLED; POSTED → REVERSED today (Dr settlement / Cr ACCOUNTS_PAYABLE for everything it settled, advance applied later included / Cr SUPPLIER_ADVANCES for its advance still open; negative allocations reopen the invoices). Audited `SUPPLIER_PAYMENT_RETURNED/CANCELLED/REVERSED` |
| POST | `/payables/payments/{id}/apply` | `{allocations}`: applies a posted payment's open advance to open invoices (Dr ACCOUNTS_PAYABLE / Cr SUPPLIER_ADVANCES). Audited `SUPPLIER_ADVANCE_APPLIED` |
| GET | `/payables/payment-runs?limit=&before=` | Runs, newest first, with `posted` and `pending` payment counts |
| GET | `/payables/payment-runs/proposal?dueBy=&supplierId=&minAmount=&maxAmount=` | Open invoices due by `dueBy` that no draft/submitted payment covers, per supplier (`{dueBy, total, suppliers:[{supplierId, supplier, total, invoices}]}`, ≤ 1000 invoices); the amount range applies to each invoice's `available` |
| POST | `/payables/payment-runs` | `{dueBy, paymentDate, method, settlementAccount?, supplierId?, minAmount?, maxAmount?, notes?, payments:[{supplierId, reference?, allocations}]}`: one DRAFT payment per supplier paying exactly its allocations (invoices due after `dueBy` → 409). Audited `PAYMENT_RUN_CREATED`; returns `{id, number, total, payments:[{id, number, supplier, amount}]}` |
| GET | `/payables/payment-runs/{id}`, `/{id}/export` | `{run, payments, lines}`; the export is CSV, one row per paid invoice |
| GET | `/payables/ageing?asOf=` | Per supplier with anything open on `asOf` (default today): `current, days_1_30, days_31_60, days_61_90, days_over_90` (open invoices by days past due), `invoices, open_count, oldest_due, debit_notes, advances, balance` (invoices − credits), `grni` (received, not invoiced); `totals` |
| GET | `/payables/suppliers/{id}/open-items?asOf=` | `{asOf, supplier, invoices, debitNotes, advances, receipts (not yet invoiced), owed, credits, balance, grni}` |
| GET | `/payables/suppliers/{id}/statement?from=&to=`, `/statement/export` | `{supplier, from, to, opening, lines:[{date, kind (INVOICE/DEBIT_NOTE/PAYMENT/ADVANCE_APPLIED/PAYMENT_REVERSAL; V48: REFUND/REFUND_REVERSAL/WRITE_OFF/WRITE_OFF_REVERSAL), document, reference, description, debit, credit, advance (V48: the line's change of the supplier advance), balance}], debits, credits, closing, advanceBalance, company}`; the export is CSV with opening and closing rows |
| GET | `/payables/policy`, `/payables/accounts`, `/payables/invoiceable-orders` | The `SUPPLIER_PAYMENT` approval policy (ADMIN changes it with `POST /admin/approval-policies/SUPPLIER_PAYMENT`); settlement and expense accounts for the forms; purchase orders with released receipts still to invoice |

```json
{"supplierId":"resinco","paymentDate":"2026-11-30","amount":"150000.00","method":"BANK_TRANSFER","settlementAccount":"BANK",
 "reference":"SLIPS-2611-0193","notes":null,"allocations":[{"invoiceId":"opaque-invoice","amount":"100000.00"}]}
```

`/api/state` key `payables` (ADMIN and FINANCE, order 3700): `{awaiting_approval, awaiting_my_approval, drafts, due_soon,
due_soon_amount, overdue, overdue_amount, awaiting}` (up to five payments the viewer may approve).

### Dunning (`/dunning/*`, V47)

Dunning levels, runs of reminder letters for overdue customer invoices, credit holds, dunning blocks and invoice
disputes, under the FINANCE module (with receivables; another plan gets 403 `MODULE_NOT_ENTITLED`). **FINANCE** (and
ADMIN) preview and issue runs, keep the levels, blocks and disputes and lift holds; **SALES** reads levels, runs,
letters, customer histories, holds, blocks and disputes, but not the preview. Every other role gets 403; a record of
another tenant is 404. Commands need an `Idempotency-Key`; a retry with the same key and body returns the first
result. Dates are `yyyy-MM-dd` business dates (Asia/Colombo). No interest or fees are charged and nothing is emailed:
letters are printed, exported as CSV or opened as an email draft in the browser.

The engine reads open posted invoices (`POSTED` or `PARTLY_PAID` with an open amount), past their due date on the
as-of date, at their **current** open amount. An invoice reaches the highest level whose days overdue it has reached;
its level so far is the highest level of its letter lines. A customer's proposal is the highest level L that some
eligible invoice has reached and not yet been sent, provided the open amount of the invoices that reached L is at least
L's minimum (otherwise the next lower level is tried). The letter lists every eligible overdue invoice of the customer;
each line's new level is `max(sent, min(L, reached))`. Invoices with an open dispute are left out; a customer with an
active block (not ended, until-date on or after the as-of date) gets no letter.

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/dunning/levels` | `{items:[{id, level_no, name, days_overdue, min_amount, subject, body, place_hold}], placeholders}` (active levels in order); FINANCE/SALES |
| POST | `/dunning/levels` | `{levels:[{id?, name (≤ 60), daysOverdue (1–3650), minAmount (≥ 0, cents), subject (≤ 200), body (≤ 4000), placeHold}]}` (1–9) replaces the active set in order: names unique, days strictly increasing, placeholders known (409 `Level N uses the unknown placeholder {{x}}; …`), `id` an existing level (404). A level left out is deactivated (never deleted; its letters keep it). Audited `DUNNING_LEVELS_UPDATED`; FINANCE |
| GET | `/dunning/preview?asOf=` | Read-only proposal as of `asOf` (default today; 409 in the future): `{asOf, levels, customers:[{customer_id, customer, email, level_id, level_no, level_name, place_hold, on_hold, previous_level_no, invoice_count, total, oldest_due_date, max_days_overdue, invoices:[{invoice_id, number, invoice_date, due_date, customer_reference, days_overdue, open_amount, sent_level_no, reached_level_no, new_level_no}]}], held_back:[{customer_id, customer, reason (BLOCKED\|BELOW_MINIMUM\|UP_TO_DATE), detail, amount, level_no}], disputed:[{dispute_id, invoice_id, number, customer_id, customer, due_date, days_overdue, open_amount, note}], totals:{customers, amount, holds}}`; FINANCE |
| POST | `/dunning/runs` | Issue `{asOf?, customerIds (1–500, each once), notes? (≤ 400)}`: re-evaluates as of `asOf` and records the run (`DR-…`), one letter per customer (customer name and billing address, level, rendered subject and body, invoice count, total) and one line per invoice (open amount, days overdue, new level); 409 when a customer is not due (`… is not due for a dunning letter as of …; refresh the preview`), 404 for an unknown customer. A hold level places a credit hold on a customer not already on hold. Runs, letters and lines are append-only (database triggers). Returns `{id, number, as_of, letter_count, total_amount, holds_placed, letters}`. Audited `DUNNING_RUN_ISSUED` and `DUNNING_HOLD_PLACED` per hold; FINANCE |
| GET | `/dunning/runs?limit=&before=` | Issued runs newest first (keyset-paged, `limit` 1–200, default 25): `{items:[{id, number, as_of, letter_count, total_amount, holds_placed, notes, created_at, created_by_name}], next, total}`; FINANCE/SALES |
| GET | `/dunning/runs/{id}` | `{run, letters:[{id, customer_id, customer, email, level_no, level_name, invoice_count, total_amount, hold_placed, subject}]}`; FINANCE/SALES |
| GET | `/dunning/runs/{id}/letters` | Every letter in full for printing and email drafts: `{run, company:{name, currency}, letters:[{…, billing_address, subject, body, lines:[{invoice_id, invoice_number, invoice_date, due_date, customer_reference, days_overdue, open_amount, level_no}]}]}`; FINANCE/SALES |
| GET | `/dunning/runs/{id}/export` | The run as CSV (`dunning-run.csv`): run number and date, then one row per letter line (customer, email, level, invoice, dates, reference, days overdue, open amount, letter total, credit hold); text cells starting with `= + - @`, tab or CR are prefixed with `'`; FINANCE/SALES |
| GET | `/dunning/letters/{id}` | `{company, letter}` (one letter in full); FINANCE/SALES |
| GET | `/dunning/customers/{id}` | A customer's dunning history: `{customer, hold, holds, block, blocks, letters (≤ 100, newest first), invoices (open, with days_overdue, level_no reached and any open dispute)}`; FINANCE/SALES |
| GET | `/dunning/customers/{id}/hold` | `{customer_id, customer, dunning_hold, hold}`: whether the customer is on dunning credit hold now (the sales order drawer's warning); FINANCE/SALES |
| GET | `/dunning/blocks?status=active\|all` | Blocks (≤ 200, newest first) with `active` (not ended, until-date today or later); FINANCE/SALES |
| POST | `/dunning/blocks` | `{customerId, reason (5–400), untilDate}` (today or later; one active block per customer, 409). Audited `DUNNING_BLOCK_ADDED`; FINANCE |
| POST | `/dunning/blocks/{id}/end` | `{reason}` ends an active block early. Audited `DUNNING_BLOCK_ENDED`; FINANCE |
| GET | `/dunning/disputes?status=active\|all` | Disputes (≤ 200) with the invoice number, due date, open amount and status; FINANCE/SALES |
| POST | `/dunning/disputes` | `{invoiceId, note (5–400)}` on a posted invoice (one open dispute per invoice, 409). Audited `DUNNING_DISPUTE_OPENED`; FINANCE |
| POST | `/dunning/disputes/{id}/resolve` | `{reason}` (the resolution). Audited `DUNNING_DISPUTE_RESOLVED`; FINANCE |
| GET | `/dunning/holds?status=active\|all` | Credit holds (≤ 200, newest first) with the placing letter's run and level, `open_balance` and the customer's `overdue_amount` now; FINANCE/SALES |
| POST | `/dunning/holds/{id}/lift` | `{reason}` lifts an active hold (409 when already lifted). Audited `DUNNING_HOLD_LIFTED`; FINANCE |

Placeholders in a level's subject and body (rendered once, when the run is issued, from the tenant's and the customer's
data; a placeholder inside a value is never expanded again): `{{customer}}`, `{{company}}`, `{{invoices}}` (one line per
invoice: number, date, due date, days overdue, open amount and the customer's reference), `{{total}}`, `{{date}}`,
`{{level}}`, `{{oldest_due}}`, `{{days_overdue}}`. Amounts read `Rs. 1,234.56` for LKR; dates `4 Dec 2026`.

The credit hold is a flag for people, not a block: sales orders are confirmed and delivered as before and the sales
order's credit-limit warning (`credit` on `GET /sales/orders/{id}`) is unchanged; the web app shows the hold as a
separate warning from `GET /dunning/customers/{id}/hold`. The database function `customer_dunning_hold(tenant,
customer)` answers the same question for a later server-side check.

```json
{"asOf":"2026-12-04","customerIds":["lakfood","serendib"],"notes":"Monthly collections run"}
```

`/state` key `dunning` (order 5700, ADMIN and FINANCE only): `{as_of, due_customers, due_amount, due (≤ 5, highest
level first: customer_id, customer, level_no, level_name, invoice_count, total), active_holds, holds_clearable (no
overdue invoice left), holds (≤ 5: id, customer_id, customer, level_name, placed_at, clearable), active_blocks,
open_disputes, last_run, last_run_date}`.

### Supplier refunds and write-offs (`/payables/refunds/*`, `/payables/write-offs/*`, V48)

Same roles, tenancy, amounts, dates and idempotency as Payables above. Refunds and write-offs are stored as
`payable_allocations` rows of source type `REFUND` / `WRITE_OFF`, so every open amount (invoice, advance, debit note)
and the payment-detail `advance_open` reflect them. A payment cannot be reversed while a refund or write-off of its
advance stands (409 naming them). Input tax is never changed by a write-off.

| Method | Path | Purpose |
|---|---|---|
| GET | `/payables/refunds?status=&source=&supplierId=&q=&limit=&before=` | Refunds received, newest first, keyset-paged. `status`: `all` (default), `POSTED`, `REVERSED`; `source`: `all`, `ADVANCE`, `DEBIT_NOTE` (another value: 409). Rows: `number, source_type, payment_id/payment_number or debit_note_id/debit_note_number, supplier, refund_date, amount, method, settlement_account, reference, notes, status`, reversal fields and people's names; `counts: {posted, reversed, posted_amount}` |
| GET | `/payables/refunds/export` | The same filters as CSV |
| GET | `/payables/refunds/{id}` | `{refund, source (the payment or debit note with credit and open_amount now), entries, activity}` |
| POST | `/payables/refunds` | `{paymentId? \| debitNoteId? (exactly one), refundDate, amount, method, settlementAccount? (default BANK; an active postable ASSET account other than receivables, inventory, advances and input tax), reference?, notes?}`. An advance: the payment is POSTED and `amount` ≤ its open advance; posts Dr settlement / Cr SUPPLIER_ADVANCES. A debit note: `amount` ≤ the note's open rest and ≤ what the supplier owes us (open notes and advances less open invoices; *owes us nothing* / *owes us only Rs. …*, 409); posts Dr settlement / Cr ACCOUNTS_PAYABLE. Not future-dated, not before the source document, in an open period. Audited `SUPPLIER_REFUND_RECORDED`; returns `{id, number (SRF-…), status, amount, sourceType, sourceOpen}` |
| POST | `/payables/refunds/{id}/reverse` | `{reason}`: POSTED → REVERSED today with the opposite entry and a negative allocation (the credit is open again). Audited `SUPPLIER_REFUND_REVERSED` |
| GET | `/payables/write-offs?status=&kind=&supplierId=&q=&limit=&before=` | Write-offs, newest first, keyset-paged. `status`: `all`, `DRAFT`, `SUBMITTED`, `POSTED`, `REVERSED`, `CANCELLED` or `mine` (submitted and approvable by the viewer); `kind`: `all`, `INVOICE`, `ADVANCE`. Rows add `supplier, invoice_number, invoice_reference, payment_number` and people's names; `counts: {draft, submitted, mine, posted_amount}` |
| GET | `/payables/write-offs/export` | The same filters as CSV |
| GET | `/payables/write-offs/{id}` | `{writeOff, target (the invoice or payment with open_amount now), entries, activity, mayApprove, approverRoles}` |
| GET | `/payables/write-offs/policy` | The `SUPPLIER_WRITE_OFF` approval policy (default: approval above Rs. 5,000, approvers FINANCE; ADMIN always; ADMIN changes it with `POST /admin/approval-policies/SUPPLIER_WRITE_OFF`, approver roles FINANCE only) |
| GET | `/payables/write-offs/remainders?maxAmount=&supplierId=` | Bulk candidates: part-paid invoices whose open remainder is > 0 and ≤ `maxAmount`, not planned on a draft/submitted payment and without a write-off in progress, oldest due first (≤ 200): `{maxAmount, items, total, needApproval}` |
| POST | `/payables/write-offs` | `{kind (INVOICE \| ADVANCE), invoiceId? \| paymentId?, amount, writeOffDate? (default today; not future, not before the document), reason}`: an invoice remainder ≤ what is open less what draft/submitted payments plan; an advance ≤ the payment's open advance; one write-off in progress per invoice or advance (409). Created and submitted at once: at or below the policy threshold it posts (audited `SUPPLIER_WRITE_OFF_AUTO_APPROVED`), otherwise SUBMITTED (`SUPPLIER_WRITE_OFF_SUBMITTED`). Posting: invoice Dr ACCOUNTS_PAYABLE / Cr PAYABLES_WRITE_OFF_INCOME (a `WRITE_OFF` allocation settles the invoice); advance Dr SUPPLIER_ADVANCE_LOSS / Cr SUPPLIER_ADVANCES. Returns `{id, number (SWO-…), status, kind, amount, invoiceId, paymentId, targetOpen}` |
| POST | `/payables/write-offs/bulk` | `{maxAmount, supplierId?, writeOffDate?, reason, invoiceIds (1–200)}`: writes off each invoice's whole remainder (each part-paid, ≤ `maxAmount`, not planned, no write-off in progress; otherwise the whole batch is refused, 409), one write-off per invoice submitted under the policy. Audited `SUPPLIER_WRITE_OFFS_BULK` (reference `SWO-BULK`); returns `{count, total, posted, awaitingApproval, writeOffs}` |
| POST | `/payables/write-offs/{id}` | Edits a DRAFT (returned) write-off `{amount, writeOffDate?, reason}`; the editor becomes the last editor. Audited `SUPPLIER_WRITE_OFF_UPDATED` |
| POST | `/payables/write-offs/{id}/submit` | DRAFT → SUBMITTED or POSTED per the policy (re-checks the open amount and period) |
| POST | `/payables/write-offs/{id}/approve` | SUBMITTED → POSTED on the write-off date. 403 for a role the policy does not name; 409 for its creator, last editor or submitter (ADMIN included). Audited `SUPPLIER_WRITE_OFF_APPROVED` |
| POST | `/payables/write-offs/{id}/return`, `/cancel`, `/reverse` | `{reason}`: SUBMITTED → DRAFT; DRAFT/SUBMITTED → CANCELLED; POSTED → REVERSED today (opposite entry, negative allocation: the open amount is restored). Audited `SUPPLIER_WRITE_OFF_RETURNED/CANCELLED/REVERSED` |

```json
{"kind":"INVOICE","invoiceId":"opaque-invoice","paymentId":null,"amount":"37.50","writeOffDate":"2026-12-04",
 "reason":"Supplier rounded its remittance advice; remainder not payable"}
```

`/api/state` key `payables_settlement` (ADMIN and FINANCE, order 5800): `{awaiting_approval, awaiting_my_approval,
drafts, old_advances, old_advances_amount, old_advance_days (60), awaiting (up to five write-offs the viewer may
approve), advances (the five oldest posted payments dated more than 60 days ago with an advance still open)}`.

### Financial statements and period close (V28)

All requests require FINANCE or ADMIN. Only ADMIN may create or edit task templates.

| Method and path | Inputs and result |
| --- | --- |
| `GET /accounting/statements/profit-and-loss` | Posting dates `from` and `to`; comparison `none`, `previous`, `year` or `range` (with `compareFrom` and `compareTo`); `zero` to include zero balances. Returns dated sections with hierarchy rows, comparison figures and totals. |
| `GET /accounting/statements/balance-sheet` | `asOf`, optional `compareAsOf` and `zero`. Returns assets, liabilities, equity (including current earnings), comparison and balance check. |
| `GET /accounting/statements/cash-accounts` | Eligible bank and cash accounts with `defaultId`. |
| `GET /accounting/statements/cash-book` | `account`, `from`, `to`, `limit`, `before` cursor. Returns opening, carried, running and closing balances, period receipts and payments, document references, `items` and `next`. |
| `GET /accounting/statements/{report}/export` | Report is `profit-and-loss`, `balance-sheet` or `cash-book`. Use its normal filters, omitting pagination. Returns CSV and records `FINANCIAL_STATEMENT_EXPORTED`. Cash export is capped at 5,000 movements. |
| `GET /accounting/close/periods` | Periods and suggested end date. |
| `GET /accounting/close/checklist?end=YYYY-MM-DD` | Period, computed checks with fix links, manual sign-offs, summary, capabilities, close reasons and latest checklist closing record. |
| `GET /accounting/close/tasks` | Active and retired task templates. |
| `POST /accounting/close/tasks`, `POST /accounting/close/tasks/{id}` | Create or replace a task template with `label`, `description`, `required`, `active` and `position`. |
| `POST /accounting/close/periods/{end}/tasks/{taskId}` | Set `done` with an optional `note`. Closed periods are immutable. |
| `POST /accounting/close/periods/{end}/close` | Optional `note`. Returns 409 when the period cannot be closed or a blocking check or required task remains. |

Writes require CSRF and an idempotency key. Close eligibility checks chronological order, trial balance, receivables,
payables and inventory reconciliation, submitted journals and supplier payments, and required sign-offs. Warnings
include drafts, uninvoiced deliveries, GRNI, unapplied advances and accounts awaiting review. The existing
`/admin/periods` commands remain available. The `period_close` state section exposes previous-month counts to FINANCE
and ADMIN when the period has entries.

### Daily reconciliation (`/accounting/reconciliation/*`, MB-27f)

Read-only. Every request requires FINANCE or ADMIN (403 otherwise) and the Finance and accounting module (`FINANCE`,
covered by `/api/accounting/**`; 403 `MODULE_NOT_ENTITLED` without it), and reads only the caller's workspace (a
`tenantId` parameter is ignored). The report compares each subledger with the general ledger and lists every
difference with drill-down keys; it never posts, corrects or changes anything. An omitted or blank date is the
current business date (Asia/Colombo); an invalid date, a date after today, or (for `/days`) a range longer than 31
days returns 400. No migration (V119 unused).

Compatibility: every field of the 18 December draft (`cfa5094`) keeps its name and meaning. `components`,
`references[].document_id`, the `SERIALS` section, `coverage.serial_units`, the new line codes, `/days` and the
`reconciliation` state key are additive.

| Method and path | Inputs and result |
| --- | --- |
| `GET /accounting/reconciliation/daily?date=YYYY-MM-DD` | One day: `{date, today, workspace: {id, name, currency}, summary: {lines, flagged, balanced}, coverage: {stock_balances, serial_units, provider_settlements}, sections: [Section]}`. |
| `GET /accounting/reconciliation/days?from=YYYY-MM-DD&to=YYYY-MM-DD` | A run of days for a calendar or strip, oldest first: `{from, to, today, days: [{date, lines, flagged, balanced, flagged_sections: [code]}]}`. Defaults: `to` today, `from` 13 days before `to`; at most 31 days. Each day is the full `/daily` report, summarised. |
| `GET /accounting/reconciliation/daily/export?date=YYYY-MM-DD` | The `/daily` report as UTF-8 CSV with a BOM (one row per line). Records the audit action `FINANCIAL_STATEMENT_EXPORTED`. |

**Section** `{code, title, flagged, lines: [Line]}`. Every section is always present, in this order, with an empty
`lines` list when it has nothing to compare: `POS` Point of sale, `BANK_CASH` Bank and cash, `CONTROL` Receivables
and payables, `STOCK` Stock, `SERIALS` Serials and warranty, `TAX` Tax. `flagged` counts its flagged lines.

**Line**

| Field | Meaning |
| --- | --- |
| `section`, `code`, `title` | Section code, line code (table below; a code can repeat with different `scope`s), readable title. |
| `basis` | `DAY` (the movements of the date), `BALANCE` (balances at the end of the date) or `LIVE` (the current balance tables; only in today's report). |
| `unit` | The workspace currency for amounts, `COUNT` for record counts. |
| `scope` | `{type: "WORKSPACE"}`, `{type: "REGISTER", id, code, name, warehouse, site}` or `{type: "ACCOUNT", code, name, bank, account_type}` (`bank`/`account_type` may be null). |
| `accounts` | The GL account codes on the ledger side. |
| `source`, `ledger`, `difference` | Numbers. `source` is the subledger or document side, `ledger` the general-ledger side (for `COUNT` lines: records checked and records that agree), `difference` = `source − ledger`. Amounts keep the ledger's six decimals. |
| `flagged` | `true` when `difference` is not zero. |
| `detail` | One sentence on what is compared and, when relevant, what was excluded. |
| `components` | `[{label, amount}]`: named parts of `source` (for example the ageing buckets); may be empty. |
| `references` | Drill-down keys, at most 20: `{type, number, entry_id, date, document_id}`. `type` is the record type (`POS_SALE`, `POS_RETURN`, `POS_SESSION`, `POS_FLOAT`, `POS_CASH_IN`, `POS_CASH_OUT`, `POS_BANKING`, `CUSTOMER_RECEIPT`, `CUSTOMER_REFUND`, `SUPPLIER_PAYMENT`, `SUPPLIER_REFUND` and their `_REVERSAL`s, the tax register's source types such as `CUSTOMER_INVOICE` or `SUPPLIER_INVOICE`, `LOT`, `SERIAL_UNIT`, `WARRANTY_REGISTRATION`, `STOCK_REFERENCE`), `JOURNAL_ENTRY` (a manual journal or a reversal on the line's accounts) or `UNMATCHED_ENTRY` (as in the first draft: a system entry of the day on a cash or tax account that no document of the line owns). `number` is its number or reference, `entry_id` its journal entry (may be null), `date` its date, and `document_id` (added after the first draft) the id of that record, so a screen can open it: the sale, return, session, cash movement, receipt, refund, payment, lot, serial unit or warranty registration id, the tax register's `source_id`, and the journal entry id for `JOURNAL_ENTRY` and `UNMATCHED_ENTRY`; null only for `STOCK_REFERENCE` (a document number shared by stock-ledger rows and entries). On a flagged line the references point at the likely cause; on a clean line they list what was compared. |
| `reference_count` | How many references exist in total (the list is capped). |
| `link` | `{path, label}` of the web page to review the line, or null. |

**Line codes**

| Section | Code | Basis | Compares |
| --- | --- | --- | --- |
| `POS` | `POS_REVENUE` | DAY | Per register: receipts less returns (net of tax) against the income accounts credited by their own entries. |
| `POS` | `POS_OUTPUT_TAX` | DAY | Per register: output tax of receipts less returns against the tax accounts of their entries. |
| `POS` | `POS_TAKINGS` | DAY | Per register: receipt totals less return totals against everything their entries post to tender accounts (cash, card, bank, receivables and store credit). |
| `POS` | `POS_TENDER` | DAY | Per register and settlement account (on account and store credit together): tenders less refunds against that account's postings in their entries. |
| `POS` | `POS_COST` | DAY | Per register: stock-ledger value issued less restocked (kits through their components) against the inventory credited by their entries. |
| `POS` | `POS_CASH_MOVEMENTS` | DAY | Per register: floats and drawer cash in and out (including pickup advances) against the till account. |
| `POS` | `POS_SHIFT_CLOSE` | DAY | Per shift closed that day: the cash its documents leave in the drawer against the till cash its close cleared. |
| `POS` | `POS_SHIFT_VARIANCE` | DAY | Per shift closed that day: counted − expected cash against cash over/short. |
| `POS` | `POS_SHIFT_COUNT` | DAY | Per shift closed that day and counted card or bank method: the count entered at cash-up (terminal batch or bank total) against that method's tenders less refunds in the shift. Not posted; card settlement is MB-27d. |
| `POS` | `POS_TILL_BALANCE` | BALANCE | The till account against the cash still held in shifts not closed by the end of the day. |
| `POS` | `POS_CARD_SETTLEMENT` | DAY | V127, per register with a card terminal batch recorded for the day (`pos_card_settlements`, not superseded): the batch total against the till's card payments as they stand now (card tenders of completed receipts less card refunds of returns dated that day), so a difference noted at the count, or a void or return after it, is flagged. Reference `POS_CARD_SETTLEMENT`; link `/pos?tab=card-settlements`. |
| `POS` | `ONLINE_PAYMENTS_UNSETTLED` | BALANCE | V127, once the workspace has taken an online payment: `ONLINE_PAYMENT_CLEARING` at the end of the day against the PayHere payments that had succeeded by then and were neither paid out nor refunded by then (`PAYMENT_INTENT` references); link `/pos?tab=online-payments`. |
| `BANK_CASH` | `CASH_ACCOUNT` | DAY | Per bank, cash or tender clearing account: receipts, refunds, payments, POS floats, banking, drawer movements and card or bank tenders against the account's system postings. Manual journals and opening balances (entries against OPENING_EQUITY) are excluded and named in `detail`; other system entries no document owns are `UNMATCHED_ENTRY` references. |
| `BANK_CASH` | `OUTGOING_REFERENCES` | BALANCE | `COUNT`: outgoing cheques and supplier transfers still active, against distinct references per account and method; repeats are referenced. |
| `CONTROL` | `AR_CONTROL` | BALANCE | Customer open items (ledger basis, incl. deliveries not yet invoiced) against ACCOUNTS_RECEIVABLE less CUSTOMER_ADVANCES. |
| `CONTROL` | `AR_CONTROL_DAY` | DAY | The day's change of the same two sides. |
| `CONTROL` | `AR_AGEING` | BALANCE | The receivables ageing total (buckets less unapplied receipts, as `GET /receivables/ageing`) plus deliveries in receivables not yet invoiced or credited, against the same control accounts. `components` lists the buckets. |
| `CONTROL` | `AP_CONTROL` | BALANCE | Supplier open items against ACCOUNTS_PAYABLE. |
| `CONTROL` | `AP_CONTROL_DAY` | DAY | The day's change of the same two sides. |
| `CONTROL` | `AP_ADVANCES` | BALANCE | Open supplier advances against SUPPLIER_ADVANCES. |
| `CONTROL` | `AP_ADVANCES_DAY` | DAY | The day's change of the same two sides. |
| `CONTROL` | `AP_AGEING` | BALANCE | The payables ageing total (open invoices less open debit notes and advances, as `GET /payables/ageing`) against ACCOUNTS_PAYABLE less SUPPLIER_ADVANCES. `components` lists the buckets and, when not zero, a timing item: the ageing dates an invoice by its invoice date and a debit note by its note date, the ledger by the posting date (an invoice entered after its date), so for a date between the two the part that falls on the other side is taken out of `source`. |
| `STOCK` | `STOCK_VALUE` | BALANCE | Stock-ledger value against RAW_INVENTORY plus FG_INVENTORY. |
| `STOCK` | `STOCK_VALUE_ACCOUNT` | BALANCE | Per inventory account: the stock-ledger value of the items that post to it (finished goods to FG_INVENTORY, every other stocked type to RAW_INVENTORY) against its balance. |
| `STOCK` | `STOCK_MOVEMENT` | DAY | The day's stock-ledger value against the day's inventory postings; references are the stock references (document numbers) whose two sides differ and any manual journal on inventory. |
| `STOCK` | `STOCK_LOT_BALANCES` | LIVE | `COUNT`: lots whose live balance matches the stock ledger in quantity and value. Today only. |
| `SERIALS` | `SERIAL_LOT_UNITS` | LIVE | `COUNT`: lots holding serial units in the shop (in stock, reserved, returned or defective) whose units do not exceed the lot's quantity and sit in its warehouse. Today only. |
| `SERIALS` | `SERIAL_SALES` | LIVE | `COUNT`: sold units with exactly one open serial sale on a completed receipt, and no open sale on a unit that is not sold. Today only. |
| `SERIALS` | `WARRANTY_REGISTRATIONS` | LIVE | `COUNT`: warranty registrations that are active exactly while their serial sale is open. Today only. |
| `TAX` | `TAX_ACCOUNT` | DAY | Per tax account: the tax register of the day against the account's system postings. Manual journals (remittances, adjustments) are excluded and named in `detail`. |
| `TAX` | `TAX_ACCOUNT_BALANCE` | BALANCE | Per tax account: the tax register to date against the account's system postings to date (manual journals excluded as above; the account balance including them is in `detail`). |

The `CONTROL` lines, `STOCK_VALUE` and `STOCK_VALUE_ACCOUNT` also list the manual journals and reversals on their
accounts to date (`JOURNAL_ENTRY` references, newest first; the `_DAY` lines those of the day): no subledger includes
them, so they are the first place to look when the line is flagged.

`coverage.stock_balances` and `coverage.serial_units` are `LIVE` in today's report and `NO_HISTORICAL_SNAPSHOT`
for an earlier date (the `LIVE` lines are then left out). `coverage.provider_settlements` stays `UNAVAILABLE`:
provider statements are not imported. V127 compares the card terminal batches recorded by hand
(`POS_CARD_SETTLEMENT`) and the online payments clearing account (`ONLINE_PAYMENTS_UNSETTLED`).

**`/api/state` key `reconciliation`** (order 12100, FINANCE and ADMIN, Finance and accounting module): the latest
closed day's result, `{date, lines, flagged, balanced, flagged_sections: [code]}` for yesterday's business date, or
null when the workspace has posted nothing yet. It is the same report as `/daily?date=<yesterday>`, cached per
workspace and recomputed when an entry dated on or before that day has been posted since, or after 10 minutes, so
an ordinary `/api/state` load costs one indexed query.

**Demo data** (`ReconciliationDemoSeed`, slot `DemoSeed.ORDER + 1190`, keys `demo-v119-`): every demo day reconciles
except today, where the accountant persona's posted manual journal "MB-27f demo: deliberate reconciliation
difference…" (Dr RAW_INVENTORY / Cr INVENTORY_ADJUSTMENT 1,250.00, approved by the administrator) breaks
`STOCK_VALUE`, `STOCK_VALUE_ACCOUNT` (RAW_INVENTORY) and `STOCK_MOVEMENT`, each with the journal as a `JOURNAL_ENTRY`
reference. Reversing the journal clears it; the current month's close checklist shows the same difference until then.

### Year-end close and annual statements (`/accounting/year-end/*`, V79)

All requests require FINANCE or ADMIN (FINANCE module); `{year}` is the calendar year a fiscal year starts in
(1900–2999, else 400), so with an April start `2025` is fiscal year `2025/26`.

| Method and path | Inputs and result |
| --- | --- |
| `GET /accounting/year-end/years` | `today`, `current` (key), `settings` (`startMonth`, `startMonthName`, `default` 4, `changeable`, `lockedBy`), `items` newest first (`key`, `label`, `start`, `end`, `status` OPEN/CLOSING/CLOSED/REOPENED, `current`, `ended`, `daysSinceEnd`, `entries`, `overdue` (ended over 60 days ago with postings, not closed), `draft`, `latestClosed`, `closedAt`/`closedBy`, `reopenedAt`, `reopenReason`, latest `closing`) and `latestClosed`. |
| `GET /accounting/year-end/years/{year}` | The year with `status`, `draft`, the close checklist `checks` (`code`, `title`, `detail`, `status` OK/BLOCKING, `count`, `amount`, `link` {`path`, `label`}: YEAR_ENDED, EARLIER_YEARS, MONTHS_CLOSED, JOURNALS_PENDING, WRITE_OFFS_PENDING, REFUNDS_PENDING, PAYMENTS_PENDING, TRIAL_BALANCE, ACCOUNTS_POSTABLE), `summary`, `reasons` ("title: detail"), close and reopen details, the active `closing`, `history` (every closing journal, newest first) and `actions` (`canPrepare`, `canApprove`, `canCancel`, `canReopen`, each with the reason when not). |
| `GET /accounting/year-end/years/{year}/preview` | Closing journal lines (`line_no`, `account`, `name`, `account_type`, `balance`, `debit`, `credit`; income then expenses by code, retained earnings last, zero balances skipped, exact decimals) and `totals` (`income`, `expense`, `profit`, `debit`, `credit`, `lines`): the stored lines once `prepared` (`number`, `closingStatus`), otherwise computed now. |
| `GET /accounting/year-end/years/{year}/statements?zero=` | Annual statements with the previous year as comparative: `statements` (`profit_or_loss` without closing journals, `financial_position`, `cash_flows` by the indirect method; lines `kind` section/account/group/subtotal/total/note, `label`, `code`, `depth`, `amount`, `compare`, working-capital lines with their `accounts`), `changesInEquity` (`columns`, `years` with opening/profit/other/closing rows), `reconciliations` (FINANCIAL_POSITION, PROFIT, EQUITY, CASH_LEDGER, CASH_BOOK; OK or WARNING), `warnings`, `balanced`, `draft` and `draftLabel` ("Draft — year not closed" while the year is not CLOSED), `basis` ("Prepared for review — not certified"). |
| `GET /accounting/year-end/years/{year}/statements/export?zero=` | The same as CSV (`annual-statements-2025-26.csv`, UTF-8 with BOM); records `FINANCIAL_STATEMENT_EXPORTED`. |
| `GET /accounting/year-end/cash-flow-categories` | Asset, liability and equity accounts with `category` (as set, null = automatic), `effective` and `automatic`; `categories` names CASH, OPERATING, NON_CASH, INVESTING, FINANCING. |
| `POST /accounting/year-end/settings` | `startMonth` 1–12. 409 while any year is CLOSING or CLOSED. Audit `FISCAL_YEAR_START_CHANGED`. |
| `POST /accounting/year-end/years/{year}/prepare` | Optional `note` (≤ 400). 409 with `reasons` while a check is blocking, or when the year is closing or closed. Stores the closing journal (`YE-2025-26`, `-2`… after a cancellation or reopening) and its lines; the year becomes CLOSING. Audit `FISCAL_YEAR_CLOSE_PREPARED`. |
| `POST /accounting/year-end/years/{year}/approve` | No body. Another FINANCE/ADMIN user than the preparer (409 "A different authorized person must approve this document"); re-checks the checklist and that the ledger still gives the stored lines (409 "…changed since closing journal … was prepared; cancel it and prepare a new one"); posts the journal (source CLOSING) on the year's last day; the year becomes CLOSED. Audit `FISCAL_YEAR_CLOSED`. |
| `POST /accounting/year-end/years/{year}/cancel` | `reason` (5–400). Cancels the prepared journal; the year returns to OPEN (or REOPENED). Audit `FISCAL_YEAR_CLOSE_CANCELLED`. |
| `POST /accounting/year-end/years/{year}/reopen` | ADMIN only; `reason` (5–400). Only a CLOSED year with no later year closed or being closed. Reverses the closing journal on the same date (source REVERSAL); the year becomes REOPENED. Audit `FISCAL_YEAR_REOPENED`. |
| `POST /accounting/year-end/accounts/{id}/cash-flow` | `category` AUTO (clears), CASH, OPERATING, NON_CASH, INVESTING or FINANCING; 409 for income and expense accounts, 404 for another workspace's account. Audit `ACCOUNT_CASH_FLOW_CATEGORY_SET`. |

Writes require CSRF and an idempotency key; a retry with the same key returns the first result. Every write records an
audit entry and an outbox event of the same type. **Year lock:** the shared posting guard (`Store`, and the
`journal_entries_open_period` trigger) refuses any journal entry dated in a CLOSED year with 409 "The fiscal year
2025/26 is closed; no posting can be dated 2026-03-28", whichever feature posts it; reopening a period that lies in a
closed year is refused. A closing entry (and its reversal) must be dated on a fiscal year's last day and is exempt from
the period lock only. `POST /accounting/entries/{id}/reverse` refuses a closing entry (reopen its year instead), and
its `can_reverse` is false. The `year_end` state section (order 5900; FINANCE and ADMIN) has `start_month`, `overdue`
years (`key`, `label`, `start`, `end`, `days`), `awaiting_approval`, `awaiting_my_approval` and `awaiting` (those the
viewer may approve).

### Bank reconciliation (`/banking/*`, V80)

FINANCE and ADMIN only (other roles 403; reopening ADMIN only); part of the FINANCE plan module; warehouse-scoped
accounts get `WAREHOUSE_SCOPE_REQUIRED`. Every POST takes an `Idempotency-Key` (a retry answers the stored response)
and is audited; another workspace's ids answer 404. Amounts are signed from the bank account's point of view
(positive = money into the account). Writes are never queued by the browser write queue (V43).

| Method | Path | Purpose |
|---|---|---|
| GET | `/banking/accounts` | Registered bank accounts: `bank_name, account_last4, currency, opening_date, opening_balance, active, account_code/name, last_reconciled, open_reconciliation(_id), open_status, unmatched_lines, statement_to, book_balance (today), days_since_reconciled, stale (> 35 days)` |
| GET | `/banking/eligible-accounts?asOf=` | Ledger accounts that may be registered (BANK and the postable asset accounts of its group, not CASH, not yet registered) with their balance, and the workspace `currency` |
| GET | `/banking/accounts/{id}` | One account: `bankName, accountLast4, accountCode, accountName, currency, openingDate, openingBalance, active, glAccountId, importTemplate, lastReconciled, hasFinalised, today` (today's figures, as below) |
| POST | `/banking/accounts` | `{glAccountId, bankName, accountNumber ([0-9 -]{4,40}; only the last four digits are stored), openingDate (not future), openingBalance}`. Audited `BANK_ACCOUNT_REGISTERED` |
| POST | `/banking/accounts/{id}` | `{bankName, accountNumber?, openingDate, openingBalance, active}`; the opening is fixed once a reconciliation was finalised or matched lines are on or before the new date (409). Audited `BANK_ACCOUNT_UPDATED` |
| POST | `/banking/accounts/{id}/imports/preview` | Validation only (nothing stored): the body of an import; returns `{ok, total, importable, skipped, skippedByReason {ZERO, DUPLICATE, BEFORE_OPENING, RECONCILED}, errors, warnings, periodFrom, periodTo, openingBalance, closingBalance, balanceSource (NONE, RUNNING, DECLARED), rows}`; an ended trial still answers it: it is on the read-only POST list of the entitlement check; the import itself is refused with `SUBSCRIPTION_EXPIRED`. |
| POST | `/banking/accounts/{id}/imports` | `{fileName, mapping {skipRows 0–50, dateFormat (yyyy-MM-dd, dd/MM/yyyy, MM/dd/yyyy, d/M/yyyy, M/d/yyyy, dd-MM-yyyy, dd.MM.yyyy, yyyy/MM/dd, dd MMM yyyy, dd-MMM-yyyy), dateColumn, descriptionColumn?, referenceColumn?, amountMode SIGNED \| DEBIT_CREDIT, amountColumn? \| debitColumn? + creditColumn?, balanceColumn?, decimalSeparator . \| ,}, rows (1–5,000 rows of cells), openingBalance?, closingBalance?, saveTemplate}`. Refused (409) on any row error (date, amount, both debit and credit, future date), a running balance that does not follow or declared balances that do not agree, or nothing new to import; duplicates (same date, amount, reference and description, counted) are skipped and reported. Audited `BANK_STATEMENT_IMPORTED`; returns `{id, number (BSI-…), imported, skipped, duplicates, periodFrom, periodTo, warnings}` |
| GET | `/banking/accounts/{id}/imports?limit=&before=` | Imports, newest first, keyset-paged, with matched and journalled line counts |
| GET | `/banking/imports/{id}` | One import with its mapping and report |
| POST | `/banking/imports/{id}/delete` | `{reason}`: removes its lines while none is matched or journalled (409 otherwise); the import stays as DELETED. Audited `BANK_STATEMENT_IMPORT_DELETED` |
| GET | `/banking/accounts/{id}/statement-lines?status=unmatched\|matched\|all&from=&to=&q=&limit=&before=` | Statement lines in date order, keyset-paged, with match (kind, rule, score, cleared date, `locked_by` reconciliation), `matched_to` documents and journal; `totals {lines, unmatched, unmatched_amount}` |
| GET | `/banking/accounts/{id}/candidates?status=&from=&to=&q=&limit=&before=` | The bank account's ledger lines after the opening date with their source document (receipt, payment, refund, manual journal), party and match |
| GET | `/banking/accounts/{id}/suggestions?days=5` | Auto-match suggestions (nothing stored): one-to-one, exact amount and either a document reference (≥ 4 characters) found in the statement text (`AMOUNT_REFERENCE`, score 90–100) or a date within `days` (0–30; `AMOUNT_DATE`, score 70 − 2 × days). Deterministic: best score, then nearest date, then statement and ledger order; `alternatives` counts equally good candidates. Each has an `explanation` |
| POST | `/banking/accounts/{id}/matches` | `{groups: [{statementLineIds, ledgerLineIds, kind MANUAL \| SUGGESTED, rule?, score?}] (1–200)}`: each group one line on one side, sums exactly equal, lines of this account, unmatched and after the opening date; refused while a reconciliation awaits approval. Audited `BANK_LINES_MATCHED`; returns `{matches}` |
| POST | `/banking/matches/{id}/unmatch` | Undoes a match unless a finalised reconciliation locks it or one awaits approval (409). Audited `BANK_LINES_UNMATCHED` |
| POST | `/banking/statement-lines/{id}/journal` | `{kind CHARGE \| INTEREST \| OTHER, account? (OTHER), postingDate? (default the line date), narration?}`: creates and submits a manual journal (Dr BANK_CHARGES / Cr bank, Dr bank / Cr INTEREST_INCOME, or the given account) under the `MANUAL_JOURNAL` approval policy in an open period; the line is matched (kind JOURNAL, audited `BANK_LINE_MATCHED_BY_JOURNAL`) when the journal posts and freed when it is cancelled. Audited `BANK_JOURNAL_CREATED`; returns `{journalId, number, status, matched}` |
| GET | `/banking/accounts/{id}/reconciliations?limit=&before=` | Reconciliations, newest end date first |
| POST | `/banking/accounts/{id}/reconciliations` | `{endDate (after the opening and the last finalised end date, not future), statementBalance?}`: one in progress per account. Audited `BANK_RECONCILIATION_CREATED` |
| GET | `/banking/reconciliations/{id}` | `{reconciliation, account, company, figures {endDate, bookBalance, statementBalance, statementBalanceSource (DECLARED, RUNNING_BALANCE, STATEMENT_CLOSING, STATEMENT_LINES), statementLinesBalance, outstandingDeposits, unpresentedPayments, unrecordedItems, adjustedBank, adjustedBook, difference, openingDifference, statementGap}, frozen, deposits, payments, unrecorded, adjustments, locked, can {edit, finalise, delete, approve, return, reopen}}` — live while open, the frozen snapshot once finalised. Difference = (statement + outstanding deposits − unpresented payments) − (book + unrecorded items) |
| GET | `/banking/reconciliations/{id}/export` | The report as CSV (audited `BANK_RECONCILIATION_EXPORTED`) |
| POST | `/banking/reconciliations/{id}` | `{endDate, statementBalance?}` while OPEN. Audited `BANK_RECONCILIATION_UPDATED` |
| POST | `/banking/reconciliations/{id}/finalise` | OPEN with a zero difference → FINALISED (items frozen, matches cleared by the end date locked; audited `BANK_RECONCILIATION_FINALISED`), or → PENDING_APPROVAL when the finaliser recorded posted adjustment journals in its period (`BANK_RECONCILIATION_SUBMITTED`) |
| POST | `/banking/reconciliations/{id}/approve` | PENDING_APPROVAL → FINALISED by a different FINANCE/ADMIN who recorded no adjustment in it (409 otherwise). Audited `BANK_RECONCILIATION_APPROVED` |
| POST | `/banking/reconciliations/{id}/return` | `{reason}`: PENDING_APPROVAL → OPEN. Audited `BANK_RECONCILIATION_RETURNED` |
| POST | `/banking/reconciliations/{id}/delete` | An OPEN reconciliation never finalised. Audited `BANK_RECONCILIATION_DELETED` |
| POST | `/banking/reconciliations/{id}/reopen` | ADMIN, `{reason}`: the latest FINALISED one (none in progress) → OPEN, version + 1, matches unlocked (earlier versions' items kept). Audited `BANK_RECONCILIATION_REOPENED` |

Locks: the database refuses unmatching, deleting or changing a match, its statement lines or ledger links while a
finalised reconciliation holds them, and refuses reversing a journal entry (`POST /accounting/entries/{id}/reverse`)
or a customer receipt, supplier payment or refund whose bank line is locked (409 naming the reconciliation).

```json
{"fileName":"lcb-november.csv","mapping":{"skipRows":1,"dateFormat":"dd/MM/yyyy","dateColumn":0,"descriptionColumn":1,
 "referenceColumn":2,"amountMode":"DEBIT_CREDIT","amountColumn":null,"debitColumn":3,"creditColumn":4,"balanceColumn":5,
 "decimalSeparator":"."},"rows":[["Txn date","Narration","Cheque/Ref","Withdrawals","Deposits","Balance"],
 ["03/11/2026","CEFT CREDIT CEYLON BEVERAGES","RCT-2026-AB12CD","","15,000.00","265,000.00"]],
 "openingBalance":"250000.00","closingBalance":null,"saveTemplate":true}
```

`/api/state` key `banking` (ADMIN and FINANCE, order 6000, FINANCE module): `{accounts, stale_days (35), stale_count,
stale (up to five active accounts not reconciled for more than 35 days since the last finalised end date or the opening
date: id, bank_name, account_last4, account_code, since, days), unmatched_lines, unmatched (up to five accounts),
awaiting_approval, awaiting_my_approval, awaiting (reconciliations the viewer may approve)}`.

### Standard costs and variances (`/costing/*`, V81)

Standard cost versions per item, work-center standard rates and overhead, and the variance analysis of manufacturing
orders against them, in the core module (every plan). **ADMIN, FINANCE and PLANNER** read and act; **VIEWER** reads.
Every other role gets 403, a warehouse-scoped session 403 `WAREHOUSE_SCOPE_REQUIRED`, and a record of another tenant
404. Commands need an `Idempotency-Key`; a retry with the same key and body returns the first result. Amounts per
good unit carry up to 12 decimals; order amounts 6. Variances are a read model: nothing is posted and actual costing
is unchanged.

| Method | Path | Purpose / allowed roles (ADMIN also allowed) |
|---|---|---|
| GET | `/costing/standards?status=&itemId=&q=&limit=&before=` | Versions newest first, keyset-paged: `{items:[{id, number, item_id, sku, item_name, kind, status, effective_from, bom_revision, routing_revision, lot_size, scrap_pct, price_source, material_cost, labour_cost, overhead_cost, unit_cost, warning_count, created_by_name, approved_by_name, …}], next, counts:{DRAFT, APPROVED, …}}`; FINANCE/PLANNER/VIEWER |
| GET | `/costing/standards/{id}` | One version with `warnings`, `lines` (MATERIAL: `item_id, sku, quantity, price, price_source` STANDARD/ROLLUP/ITEM_STANDARD, `source_number`; SETUP/RUN: `operation_seq, operation_name, machine_code, minutes, rate, overhead_basis, overhead_rate, overhead_per_hour`; each `cost_per_unit, overhead_per_unit`) and `history` (the item's versions) |
| POST | `/costing/standards` | `{itemId, kind MANUFACTURED\|PURCHASED, effectiveFrom, bomId?, routingId?, lotSize?, scrapPct?, priceSource?, unitCost?, notes?}` drafts and computes a version. MANUFACTURED: a finished or semi-finished item, an approved BOM revision of it (default its latest), an approved routing of it (default the current one; none = material only), lot size (default the BOM output) and expected scrap (0 ≤ x < 100). PURCHASED: `priceSource` MANUAL with `unitCost`, or LAST_PURCHASE / AVERAGE (409 when there is none). One draft per item (409). Audited `STANDARD_COST_CREATED`; FINANCE/PLANNER |
| POST | `/costing/standards/{id}` | Same body: edits and recomputes a draft (item and kind fixed; 409 once approved). `STANDARD_COST_UPDATED` |
| POST | `/costing/standards/{id}/approve` | Puts a draft in effect: its effective date must be on or after the latest approved version's (409); that version becomes SUPERSEDED. Independent approval is not required. `STANDARD_COST_APPROVED` |
| POST | `/costing/standards/{id}/cancel` | `{reason?}` cancels a draft. `STANDARD_COST_CANCELLED` |
| GET | `/costing/items?type=&coverage=missing&q=&limit=&after=` | Items with the standard in effect today (`standard_id, standard_number, unit_cost, effective_from`), a pending draft (`draft_id`) and `has_bom`; `coverage=missing` lists those without a standard in effect; keyset by SKU (`after` or `before` = `next`) |
| GET | `/costing/proposal?itemId=` | What a new version starts from: `{item, kind, boms, default_bom_id, default_lot_size, routings, current_routing_id, in_effect, item_standard_cost, last_purchase_price, average_cost}` |
| GET | `/costing/work-centers` | `{items:[{id, code, name, hourly_rate, standard_rate, rate, overhead_basis, overhead_rate, overhead_per_hour, updated_at, updated_by_name}]}` |
| POST | `/costing/work-centers/{machineId}` | `{standardRate? (null = hourly cost), overheadBasis NONE\|HOUR\|PERCENT, overheadRate?}` (a rate with NONE or above 1,000 % is 409). New and recomputed drafts use it; approved versions keep their rates. `COSTING_RATES_UPDATED`; FINANCE/PLANNER |
| GET | `/costing/variances/orders?from=&to=&productId=&workCenterId=&type=&scope=&unfavourable=&minPct=&limit=&before=` | The order variance register: orders with output, latest output first, keyset-paged. `from`/`to` are months `yyyy-MM` of the last output; `scope` completed (default: QUALITY_REVIEW, COMPLETED, CLOSED), in_progress (labelled `partial`) or all; `type` keeps orders with a non-zero variance of that type. Rows: `{id, number, product_id, sku, product, status, partial, quantity, good_qty, scrap_qty, machine_id, work_center, start_date, completed_on, material_cost, conversion_cost, actual_cost, has_standard, standard_id, standard_number, standard_effective_from, standard_unit_cost, standard_cost, variance, variance_pct, favourable, timed, by_type, unexplained}` |
| GET | `/costing/variances/orders/export?…` | The register for the same filters as CSV (at most 5,000 orders; text cells guarded against formula injection). Audited `COST_VARIANCES_EXPORTED` |
| GET | `/costing/variances/orders/{id}` | One order: the row above plus `analysis` (NO_OUTPUT, NO_STANDARD, PARTIAL, COMPLETE), `materials` (per component: actual and standard quantity and price, price, usage, substitution and yield variances), `operations` (per operation: work center, rate, overhead, standard and actual setup/run minutes, rate, efficiency, overhead, lot size and yield variances) and `lines` (every non-zero driver `{type, work_center_id, key, label, amount}`) |
| GET | `/costing/variances/rollup?groupBy=month\|product\|workCenter\|type&from=&to=&productId=&workCenterId=&scope=` | Totals per group over a period (default the last 6 months, at most 24): `{group_by, from, to, items:[{key, label, orders, standard, actual, variance, variance_pct, favourable, by_type, top_drivers:[{type, label, amount, orders}]}], totals, no_standard_orders, truncated}`. Groups add up to `totals`, and `totals` equal the register's sums of `standard_cost` and `variance` (orders without a standard are counted apart). Per work center, material lines belong to the order's work center and operation lines to the one that logged most minutes |

Variance types (positive = unfavourable, cost above standard; G good, S scrap, Ga = G + S, q standard quantity per
good unit before scrap, p standard price, R standard rate per hour, h overhead per hour):

- `MATERIAL_PRICE` = actual issue cost − issued quantity × p; `MATERIAL_USAGE` = (issued − q × Ga) × p;
  `SUBSTITUTION` = issued quantity of a component the standard does not contain × its own standard price (its whole
  cost without one);
- `LABOUR_RATE` = booked conversion cost − logged minutes at standard rates (per operation by its share; the whole
  conversion when nothing was logged); `SETUP_EFFICIENCY` = (setup minutes − standard setup) × R ÷ 60;
  `RUN_EFFICIENCY` = (run minutes − run minutes per unit × Ga) × R ÷ 60. An order without time logs takes the standard
  minutes for its output, so its efficiency is zero;
- `OVERHEAD_EFFICIENCY` = (logged − standard minutes) × h ÷ 60; `OVERHEAD_SPENDING` = − logged minutes × h ÷ 60
  (actual costing books no overhead);
- `LOT_SIZE` = one setup at standard − G × the setup cost per unit; `YIELD` = standard cost of the gross output − G ×
  the standard unit cost (material and run), positive when more was scrapped than the standard expects;
- `UNEXPLAINED` = (actual − standard) − the drivers at full precision: zero in normal cases. The drivers are rounded to
  6 decimals and that rounding is added to the largest one, so the lines add up exactly to actual − standard.

`/state` key `costing` (order 6100; ADMIN, FINANCE, PLANNER and VIEWER): `{month, threshold_pct (app.costing.attention-threshold-pct,
default 5), completed_orders, without_standard, unfavourable_orders, unfavourable (≤ 5, largest % first: id, number, sku,
product, variance, variance_pct, completed_on), items_without_standard (finished/semi-finished items with an approved
BOM and no standard in effect today), drafts}`.

```json
{"itemId":"bottle","kind":"MANUFACTURED","effectiveFrom":"2026-12-01","lotSize":"9000","scrapPct":"0.5","notes":""}
```

### Workforce and HR basics (`/workforce/*`, V82)

WORKFORCE plan module (403 `MODULE_NOT_ENTITLED` otherwise). Supervisors = ADMIN, HR, PLANNER; HR = ADMIN, HR; rates =
ADMIN, FINANCE; payroll = ADMIN, HR, FINANCE. Every user linked to an employee reads and writes their own time and
leave. Writes take `Idempotency-Key` and CSRF like every command and are audited; they are never queued offline.
Dates are ISO dates, weeks are the Monday (`week`), times are local Asia/Colombo date-times. Lists are keyset-paged
(`limit` 1–200, `before` = the previous page's `next`).

| Method | Path | Purpose |
|---|---|---|
| GET | `/workforce/me` | `{employee (own record with balances) \| null, open_entry, requests (own leave)}` |
| GET | `/workforce/settings` | `{dailyOvertimeMinutes, weeklyOvertimeMinutes, leaveWeekdays}` |
| GET | `/workforce/employees?q=&status=&department=&limit=&before=` | Employees (`status`: `current` default, ACTIVE, ON_LEAVE, LEFT, `all`) with skills and today's availability; personal fields only for ADMIN/HR and the employee (`personal: true`); `departments`, `total` |
| GET | `/workforce/employees/{id}` | One employee; personal fields and leave `balances` for ADMIN/HR and the employee |
| GET | `/workforce/linkable-users` | HR: active users without an employee record |
| GET | `/workforce/rosters?week=&machineId=` | `{week_start, days, rows (employee, skills, days with shift/off/holiday and leave), gaps, work_centers (with calendar and required crew), calendars, shifts}` |
| GET | `/workforce/attendance?employeeId=&from=&to=&limit=&before=` | Supervisors, or own entries: entries with source, corrections, voids and the week's timesheet status |
| GET | `/workforce/timesheets?week=&status=&limit=&before=` | Supervisors: totals per employee for the week (`status`: all, SUBMITTED, APPROVED, RETURNED, NONE), `counts` |
| GET | `/workforce/timesheets/awaiting?limit=` | Submitted timesheets the viewer may approve |
| GET | `/workforce/timesheets/{employeeId}?week=` | `{employee, week_start, days (rostered, attended, productive, idle, overtime minutes, leave), totals, timesheet, settings, can_approve}` |
| GET | `/workforce/leave/types` | Leave types |
| GET | `/workforce/leave/requests?status=&employeeId=&limit=&before=` | Supervisors (or own): requests with `can_decide`, `can_cancel`; `pending` |
| GET | `/workforce/leave/balances?employeeId=&year=` | Allowance, approved, pending and remaining days per type |
| GET | `/workforce/rates?employeeId=&limit=&before=` | ADMIN/FINANCE: labour rates, `current` flag, `grades` |
| GET | `/workforce/labour-cost?from=&to=` | ADMIN/FINANCE: per work center and week attended and productive hours and cost, `unrated_hours`; totals with `idle_cost` (≤ 13 weeks) |
| GET | `/workforce/payroll?from=&to=` | ADMIN/HR/FINANCE: per employee rostered, attended, normal and overtime hours, `leave_days` by type code, `absence_days`, `approved_weeks` of `weeks` (≤ 62 days) |
| GET | `/workforce/payroll/export?from=&to=` | The same as CSV; first line `# Payroll preparation data — no statutory deductions calculated …`; cells starting with `= + - @` are prefixed with `'`; audited `PAYROLL_PREPARATION_EXPORTED` |
| POST | `/workforce/employees`, `/workforce/employees/{id}` | HR: `{number, name, department, position, employmentType, grade?, hireDate, endDate?, status, phone?, userId?}` (no national ID, bank, salary or birth date fields exist) |
| POST | `/workforce/employees/{id}/skills`, `/skills/remove` | Supervisors: `{skillId, level (1–5)}` / `{skillId}` |
| POST | `/workforce/rates` | ADMIN/FINANCE: `{employeeId? \| grade? (exactly one), hourlyRate, effectiveFrom, note?}` (append-only) |
| POST | `/workforce/settings` | HR: `{dailyOvertimeMinutes, weeklyOvertimeMinutes, leaveWeekdays}` |
| POST | `/workforce/rosters` | Supervisors: `{employeeId, weekStart, machineId, patternId, calendarId?, weekdays?}` (replaces the employee's assignment for that week; the pattern must belong to the work center's calendar) |
| POST | `/workforce/rosters/copy` | Supervisors: `{fromWeek, toWeek}`; employees already rostered in `toWeek` keep theirs |
| POST | `/workforce/rosters/{id}/remove`, `/workforce/roster-exceptions/{id}/remove` | Supervisors |
| POST | `/workforce/roster-exceptions` | Supervisors: `{employeeId, day, kind (OFF \| SHIFT), machineId?, patternId?, reason}` |
| POST | `/workforce/attendance/clock-in` | `{employeeId? (supervisors; default own), at?, note?}`; 409 when already clocked in or not linked to an employee |
| POST | `/workforce/attendance/{id}/clock-out` | `{at?, breakMinutes}` |
| POST | `/workforce/attendance` | Supervisors: `{employeeId, clockIn, clockOut, breakMinutes, note?}`; overlaps refused |
| POST | `/workforce/attendance/{id}/correct` | Supervisors: `{clockIn, clockOut, breakMinutes, reason}` or `{voidEntry: true, reason}`: a new entry replaces the original (kept); 409 in an approved week |
| POST | `/workforce/timesheets/submit` | The employee or a supervisor: `{employeeId?, weekStart}` |
| POST | `/workforce/timesheets/{id}/approve`, `/return` | A supervisor who is not the employee: `{note}` (return needs one) |
| POST | `/workforce/leave/types`, `/workforce/leave/types/{id}` | HR: `{code, name, yearlyDays (half days), paid, active}` |
| POST | `/workforce/leave/allowances` | HR: `{employeeId, leaveTypeId, year, days, note?}` (not below the used days) |
| POST | `/workforce/leave/requests` | Own (`employeeId` null) or supervisors for an employee: `{employeeId?, leaveTypeId, startDate, endDate, startHalf, endHalf, reason?}`; overlapping or over-balance requests refused |
| POST | `/workforce/leave/requests/{id}/approve`, `/reject` | A supervisor who neither requested it nor is the employee: `{note}` (reject needs one) |
| POST | `/workforce/leave/requests/{id}/cancel` | The employee, the requester or a supervisor; approved leave only before it starts |

`/api/state` key `workforce` (ADMIN, HR, PLANNER; order 6200): `{timesheets_awaiting, timesheets_awaiting_my_approval,
timesheets, leave_awaiting, leave_awaiting_my_approval, leave, week_start, roster_gaps, gaps}`.

### Ledger, period-close and credit controls (EP-1c, V69)

Built on the EP-1 branch. Commands need an `Idempotency-Key`; 409 bodies are problem details.

| Method | Path | Purpose |
|---|---|---|
| POST | `/accounting/entries/{id}/reverse` | Unchanged for manual journals. An entry owned by a document — every `SYSTEM` posting, and any entry a customer invoice, credit note, receipt (or allocation), refund or write-off, supplier payment (or allocation), debit note, refund or write-off links through `entry_id` or `reversal_entry_id` — returns 409 with `owner` ("customer receipt RCT-…", "goods receipt on purchase order PO-…", "manufacturing order MO-…", "dispatch DN-… of sales order SO-…"); reverse or correct it through that document |
| POST | `/accounting/close/periods/{end}/override` | `{reason}` (10–400); FINANCE and ADMIN. Requests a close override for the period's failing blocking checks (stored in `failing_checks`); 409 when the period is closed or has not ended, or nothing blocks. Replaces an open request (CANCELLED). Returns `{id, periodEnd, status:"REQUESTED", failingChecks}`; audited `PERIOD_CLOSE_OVERRIDE_REQUESTED` |
| POST | `/accounting/close/overrides/{id}/approve` | FINANCE and ADMIN other than the requester (409 for the requester, ADMIN included; 403 for other roles). REQUESTED → APPROVED; audited `PERIOD_CLOSE_OVERRIDE_APPROVED` |
| POST | `/accounting/close/periods/{end}/close` | As V28; blocking checks covered by the APPROVED override no longer refuse it. The close marks the override USED with the checks that still failed (`closed_checks`), returns `overrideId` and stores it in `period_closings.override_id`; audited `PERIOD_CLOSE_OVERRIDE_USED` |
| GET | `/accounting/close/checklist?end=` | Adds `failingChecks`, `overridden` (reasons waived by the approved override), `override` (the latest override with names and `can_approve`) and `can.requestOverride`, `can.approveOverride` |
| GET | `/sales/credit-policy` | `{policy, customized, updatedAt, updatedBy, policies}`; `policy` `WARN` (default), `BLOCK_CONFIRM` or `BLOCK_DISPATCH`; FINANCE, SALES, PLANNER, WAREHOUSE, ADMIN |
| POST | `/sales/credit-policy` | `{policy}`; ADMIN only; audited `CREDIT_POLICY_CHANGED` (old → new) |
| GET | `/sales/credit/customers/{id}` | `{customer, policy, limit, receivables, open_orders, exposure, over_limit, on_hold, hold_level, orders}`; `orders` = the customer's DRAFT, CONFIRMED and PARTIAL orders with `open_value, next_stage, blocked, overridden, overrides`; FINANCE, SALES, PLANNER, WAREHOUSE, ADMIN |
| POST | `/sales/orders/{id}/credit-override` | `{reason}` (5–400); FINANCE and ADMIN. Allows the order's next step: `CONFIRM` for a draft, `DISPATCH` for a confirmed or partly delivered order. 409 when the policy does not block that step, the customer is within the limit and not on hold, or the step already has an override. Returns `{id, salesOrderId, number, stage, exposure, limit, onHold}`; audited `CREDIT_OVERRIDE_APPROVED` |
| POST | `/partners/{id}/credit-limit` | `{creditLimit (null removes it), reason}` (reason 5–400); FINANCE and ADMIN; customers only; 409 when unchanged. Audited `CREDIT_LIMIT_CHANGED` "Credit limit Rs. X → Rs. Y: reason" |

Exposure = the customer's open balance (`customer_open_balance`) + the undelivered value of its CONFIRMED and PARTIAL
orders (line total less dispatched revenue) + at confirmation the order being confirmed. A customer over its limit or on
dunning credit hold is blocked: `BLOCK_CONFIRM` refuses `POST /sales/orders/{id}/confirm` and the legacy `POST /sales`;
`BLOCK_DISPATCH` also refuses both dispatch routes. The 409 carries `code: "CREDIT_BLOCKED"`, `stage`, `policy` and
`credit` (`limit, receivables, open_orders, exposure, over_limit, on_hold, hold_level`). The legacy sale has no
override (create a draft order instead). The checks lock the customer row.

### Finance integration (V29)

`GET /admin/periods` counts entries and sums their debits by `posting_date` within the period, including backdated entries
recorded later. The Posted journal view sends `postedFrom` and `postedTo` and displays `posting_date`.
API clients can filter by creation date with `from` and `to` on `GET /reports/journal`.

### Tenant operations analytics (V30)

`GET /analytics/operations?from=YYYY-MM-DD&to=YYYY-MM-DD` requires ADMIN or PLANNER. Both dates are
inclusive in Asia/Colombo. The default is 14 days ending today. Requests can span up to 366 days and
end no later than today. Invalid dates or ranges return 400.

The response includes `from`, `to`, `timezone`, `totals` and `daily`. Each daily row has a date and
counts with the same fields as `totals`. Empty days are returned with zeros.

| Count | Source and date |
| --- | --- |
| `salesOrders` | Sales orders by creation date, including every status |
| `productionPostings` | Production actuals by posting timestamp |
| `deliveryLines` | Posted delivery records by posting timestamp |
| `inspectionsPassed`, `inspectionsFailed` | Final inspection outcomes by inspection timestamp |

### Demand forecasting (V31)

`GET /forecasting/items/{itemId}?asOf=YYYY-MM-DD&horizonWeeks=4` requires ADMIN or PLANNER. The picker
uses `GET /items?type=FINISHED_GOOD`. The as-of date defaults to today in Asia/Colombo and cannot be
in the future. The horizon is 1–12 weeks. Missing, unsupported or foreign items return 404.

The response includes the item, as-of date and horizon, shipment source, coverage, 52 weeks of
history, sufficiency status, holdout evaluation, selected method and forecast. History uses gross
posted shipment quantities in the item's base unit, grouped by completed Monday-start weeks in
Asia/Colombo. Returns and credits do not restate earlier outbound shipments. Quantities before
shipment evidence are null. Gaps within observed coverage count as zero shipments.

A forecast requires at least 12 observed weeks and four with positive quantities. Otherwise the
status is `NO_HISTORY`, `TOO_FEW_WEEKS` or `SPARSE_HISTORY`. For `AVAILABLE`, two constant baselines
use either the final training week or the mean of the final four training weeks. Both train on
history preceding the latest four completed weeks, then predict that four-week holdout without
refitting. Lower mean absolute error wins, with ties going to the last-week baseline. Weighted
absolute percentage error is null when actual holdout quantity is zero. The selected method refits
on all completed observed weeks. The result represents shipped quantities and excludes unfulfilled
demand. The report is read-only.

### Local telemetry imports (V33)

ADMIN can preview and import work-center observations using `POST /telemetry/preview` and
`POST /telemetry/import`. Both accept the same JSON object. The UI reads a local JSON file of up to
128 KiB containing an array of observations and supplies the selected source and work center.

```json
{
  "source": "plant-demo",
  "machineId": "<work center id>",
  "observations": [
    {"eventId": "shift-001", "observedAt": "2026-10-01T08:15:00+05:30", "state": "RUNNING"}
  ]
}
```

Each batch contains 1–200 observations for one work center owned by the signed-in tenant. Source keys
and event IDs accept ASCII letters, digits, periods, underscores and hyphens. Source keys allow 1–64
characters. Event IDs allow 1–100 characters and must be unique within the batch. The observed time
requires an explicit offset and cannot be in the future. The server truncates timestamps to UTC
microseconds. Allowed states are `RUNNING`, `IDLE` and `STOPPED`.

Both operations return `{accepted, duplicates, total}`. Preview performs validation without recording
observations. Import requires an idempotency key and repeats validation under the tenant lock before
writing. A source/event ID already recorded for the tenant counts as a duplicate if the work center,
normalized time and state agree. Different content for the same source/event ID returns 409 and rolls
back the batch. A successful import with new rows records the importing administrator and an audit event.

`GET /telemetry/observations?limit=25&before=<cursor>` returns `{items, next}`, newest received observations
first. Each item includes `id`, `source`, `machineId`, `machineName`, `eventId`, `observedAt`, `state`
and `receivedAt`. The read is tenant-scoped. The import stores observations in a separate history for review. The ERP’s own commands and
records remain the source for machine status, downtime, production and OEE.

V34 adds `machineId=<work center id>` to the same read for one work center's history, as the Work
centers drawer shows it. Without `machineId` the read stays ADMIN-only, as in V33. With it, every
role may read, because every role sees the Work centers page; the items carry only the stored
observation fields above (no importer and no raw file). A blank or malformed `machineId` (outside
1–100 ASCII letters, digits, periods, underscores and hyphens) returns 400; an unknown work center or
one owned by another tenant returns 404. The `before` cursor stays scoped to the filter: a cursor from
another work center or tenant returns an empty page.

### Platform operators and subscriptions (V42)

`GET /auth/me` identifies an operator with `kind: OPERATOR` and `role: PLATFORM_OPERATOR`.
Production platform operators use two-step sign-in and can access only their own account and the
operator routes. Tenant identities report `kind: TENANT` and
`entitlements: {plan:{code,name},modules,seatLimit,seatsUsed,trialEndsOn,trialDaysLeft,readOnly,status}`.
ADMIN also gets the `subscription` state section. The demo adds the `platform` and `trial` aliases.

All commands below require CSRF and an idempotency key. Lists return `{rows,nextCursor}` with
`limit` and `cursor` query parameters.

| Method | Path | Contract |
| --- | --- | --- |
| GET | `/operator/workspaces` | Paged workspace metadata, current plan, seat usage and trial end. |
| POST | `/operator/workspaces` | `{name,currency,taxRegime,planCode,adminName,adminEmail,trialEndsOn?,location?,industryPackage?}` provisions a workspace. Answers `{id,name,planCode,trialEndsOn,adminId,adminEmail,activation}` with `Cache-Control: no-store`; `activation` is the first administrator's single-use link `{path,expiresAt}` (V97; `null` on an identical replay). No password is ever returned. |
| GET | `/operator/workspaces/{id}` | Workspace details, plan assignment history and first-administrator handoff metadata. |
| POST | `/operator/workspaces/{id}/suspend`, `/reactivate` | `{reason}` changes status. Suspension revokes all workspace sessions. |
| POST | `/operator/workspaces/{id}/activation-link` | V97, replaces `resend-password`: `{reason}` issues a new activation link for the original administrator before they have set their own password (`firstAdmin.canResendPassword` in the workspace detail). Answers `{id,adminId,adminEmail,activation}`; see below. |
| POST | `/operator/workspaces/{id}/change-plan` | `{planCode,effectiveFrom,trialEndsOn?,reason}` appends a dated assignment. |
| GET, POST | `/operator/plans` | List plans or save `{code,name,modules,seatLimit?,trialDays?,active}`. |
| GET | `/operator/audit` | Paged platform audit, including operator access to workspace metadata. |
| GET | `/operator/metrics` | MB-14a: the operations metrics of this API process (see Production operations (MB-14a)); `Cache-Control: no-store`; audited `OPERATIONS_METRICS_VIEWED`. |

Absent modules return HTTP 403 with `MODULE_NOT_ENTITLED` and the module code. The
`/state` response omits unavailable optional sections and keeps sales and purchase arrays empty
for existing readers. An expired trial returns HTTP 403 with `SUBSCRIPTION_EXPIRED` on business
writes. Reads, account actions and eligible previews remain available. Signed licence checks
continue to apply independently.

With V37 a request passes the session checks (revocation, suspended workspace, operator/workspace boundary,
two-step code, forced password change, two-step set-up), then the warehouse scope, then the entitlement checks and
last the licence read-only check. A scoped session therefore receives `WAREHOUSE_SCOPE_REQUIRED` for a company-wide or
unentitled route, and `SUBSCRIPTION_EXPIRED` or `LICENCE_READ_ONLY` for a count write in its scope. Its `GET /auth/me`
carries both `warehouseScoped` and `entitlements`.

### Workspace onboarding and appearance (V96)

`GET /auth/me` includes a workspace's `branding` object with nullable `accentColor` and `logo`. It also exposes
`publicDemo` in the hosted demo. The hosted profile permits sample role sign-in and sign-out and refuses other
unsafe HTTP methods with 403 `DEMO_READ_ONLY`.

| Method | Route | Use |
|---|---|---|
| GET | `/operator/industry-packages` | Lists available starter packages for the operator's provisioning form. |
| GET, POST | `/operator/workspaces/{id}/branding` | Platform operator reads or saves the selected workspace's appearance. |
| POST | `/admin/workspace-branding` | Workspace administrator saves appearance for their authenticated workspace. |

Branding commands take an `Idempotency-Key` and a JSON object with `accentColor` (six-digit hex) and `logo`
(PNG or JPEG data URI, up to 192 KB and 1024 × 1024 pixels). Set either value to null to restore its default.

### Workspace theme tokens (MB-3a, V110)

`GET /auth/me` adds `theme`: the workspace's theme tokens that differ from the defaults (`{}` for today's look). The web
applies them as CSS custom properties in light and dark mode. The V96 accent colour and logo are unchanged and stay in
`branding`.

| Method | Route | Use |
|---|---|---|
| GET | `/admin/workspace-theme` | ADMIN. `{schema: 1, tokens, defaults, revision, updatedAt, updatedBy, warnings, choices}`. `revision` is 0 before the first save; `choices` lists the colour keys, font ids, densities, navigation styles, sign-in layouts and the numeric ranges. |
| POST | `/admin/workspace-theme` | ADMIN, CSRF, `Idempotency-Key`. Body `{tokens: {...}, expectedRevision?}` replaces the whole theme (`{tokens: {}}` resets it). When `expectedRevision` is sent and is not the current revision (0 before the first save), the response is 409 and nothing changes. Returns `{saved: true, changed, revision, tokens, warnings}`. Saving the theme already stored returns `changed: false` with the same revision and writes no audit entry. Any other save writes audit `WORKSPACE_THEME_CHANGED` (entity `WORKSPACE_THEME`) with the changed tokens before and after. Refused with 403 `SUBSCRIPTION_EXPIRED` while the workspace is read-only. |
| POST | `/operator/workspaces/{id}/theme/reset` | Platform operator, CSRF, `Idempotency-Key`, no body. Removes the workspace's theme so it shows the defaults, for a theme that locked its users out. Recorded in the platform audit as `WORKSPACE_THEME_RESET`. Returns 404 for an unknown workspace. |

Token object (schema 1). Every key is optional; a value equal to its default is dropped and not stored:

| Key | Values | Default |
|---|---|---|
| `colors.light`, `colors.dark` | objects keyed by `background`, `surface`, `soft`, `border`, `text`, `heading`, `muted`, `secondary`, `focus`, `success`, `warning`, `danger`, `info`, `sidebar`, `sidebarText`; each a six-digit hex colour (`#1a2b3c`, stored lower case) | today's palette (light `text` `#243047`, dark `background` `#101724`, …; `GET` returns all) |
| `fontBody`, `fontHeading` | `DM_SANS`, `MANROPE`, `SYSTEM`, `HUMANIST`, `SERIF` (ids; the web maps them to its own font stacks, no font URLs) | `DM_SANS`, `MANROPE` |
| `fontScale` | whole number 90–120: per cent of the font sizes in the shell stylesheets (`styles.css`, which holds the navigation, header, tables, forms, dialogs and badges, and `adaptiveWorkspace.css`). The 39 feature stylesheets keep their own sizes for now. Phone form fields stay at 16 px or more. | 100 |
| `radius` | whole number 0–12 (pixels for controls; panels and dialogs scale with it) | 5 |
| `density` | `COMPACT`, `COMFORTABLE`, `SPACIOUS`: the vertical padding of shared table cells, navigation items, buttons and form fields. A component's own padding, such as tables in dialogs, takes precedence. | `COMFORTABLE` |
| `navigation` | `DARK`, `LIGHT`. With `LIGHT`, only the sidebar takes the surface and secondary colours, and the `sidebar`/`sidebarText` tokens are not used. Those two tokens colour only the sidebar, never the sign-in panel or POS screens. | `DARK` |
| `signInLayout` | `SPLIT`, `SPLIT_REVERSED`, `CENTERED` | `SPLIT` |

An unknown key or colour name, a colour in another format (`red`, `#abc`, `rgb()`), a font that is not an id, a
non-integer or out-of-range number, or a missing `tokens` object answers 409 and stores nothing.

**Contrast.** `warnings` lists WCAG 2.2 AA shortfalls in both modes as `{mode, foreground, background, ratio, minimum,
blocking}`:

- 4.5:1 for `text` on `surface`, `background` and `soft`.
- 4.5:1 for `heading` on `surface` and `background`.
- 4.5:1 for `muted` on `surface` and `background`.
- 4.5:1 for `secondary` and the four status colours on `surface`.
- 4.5:1 for `sidebarText` on `sidebar`, checked only with the dark navigation.
- 3:1 for `focus` on `surface`.

The core pairs are `text` on `surface`, `background` and `soft`, `heading` on `background`, and `sidebarText` on
`sidebar` with the dark navigation. A core pair below **3:1** is unreadable: the save is refused with 409, and the
message names each such pair. Every other shortfall is advisory. Secondary buttons are `text` on `surface`. Primary
buttons use the V96 accent with a black or white label chosen for contrast. The defaults produce no warnings.

**Recovery.**

- Opening any page with `?theme=default` shows the default look for that page load. The page ignores both the theme
  and its cached copy.
- The web caches the signed-in workspace's theme (`localStorage` `dex-workspace-theme`, tagged with its workspace and
  user) only so a reload does not flash the default look. MB-1f removes it at sign-out, on a 401, for an operator and
  when another account or workspace signs in, so the sign-in page shows the default look until MB-2d brands it by
  host.
- The platform operator's reset above removes a workspace's theme.

### First-administrator activation links (MB-0g, V97)

No API response contains a password, a password hash or a reusable secret. A provisioned workspace's first
administrator starts with an unusable password and `mustChangePassword: true`; they choose their own password with a
single-use activation link that the operator hands over through a separate channel (e-mail delivery follows with
MB-20a).

**Operator side.** `POST /operator/workspaces` and `POST /operator/workspaces/{id}/activation-link` (both with
`Idempotency-Key`, `Cache-Control: no-store`) return `activation: {path, expiresAt}`: `path` is
`/activate#token=<token>` (prefix it with the web origin), `expiresAt` an ISO-8601 instant 24 hours after issue. The
token (256 random bits, base64url, 43 characters) sits in the URL fragment, so it never reaches a server access log.
Only its SHA-256 is stored (`account_activation_tokens`); the idempotency record keeps no link, so an identical replay
answers `activation: null` (issue a new link instead). Issuing a link revokes the administrator's earlier unused
links. The activation-link command has the V42 resend eligibility (workspace `ACTIVE`, first administrator active,
`ADMIN`, still `mustChangePassword` and not claimed; 409 otherwise), and also replaces a pre-V97 temporary password with
an unusable one and ends the administrator's sessions. `POST /operator/workspaces/{id}/resend-password` no longer
exists (404).

**Administrator side.** Two public routes, no sign-in needed. Send the CSRF header from `GET /auth/csrf` like any
other unsafe request; an `Idempotency-Key` header is accepted and ignored. The token goes in the JSON body only. They
are served whatever the browser's current session (also during the two-step, set-up and forced password-change gates,
and for operator sessions) and never sign anyone in or change that session. The hosted public demo refuses them
(403 `DEMO_READ_ONLY`).

| Method | Path | Contract |
|---|---|---|
| POST | `/auth/activation/check` | `{token}` → 200 `{email, workspaceName, expiresAt}` (`Cache-Control: no-store`) |
| POST | `/auth/activation` | `{token, password}` → 204. Sets the password with the shared encoder, clears `mustChangePassword`, marks the first administrator's password claimed (V42 trigger), increments `session_version` and marks the link used, in one transaction. The administrator then signs in through `POST /auth/login`, where the two-step sign-in policy applies (an administrator of a real workspace sets it up first) |

Errors (all `application/problem+json` with `requestId`):

| Case | Status | Body |
|---|---|---|
| Unknown, malformed, expired, used, replaced or revoked link, or an account no longer eligible (workspace suspended, password already set, deactivated, no longer ADMIN) | 400 | `{"code":"ACTIVATION_INVALID","detail":"This activation link is invalid, has expired or was already used. Ask your service provider for a new link.",…}`: the same body in every case, naming no account |
| Password breaks the rule (16–128 characters, not the email address, at most 72 UTF-8 bytes) | 409 | the rule in `detail` and the same text in `message`; the link stays usable |
| Missing or over 1,024-character password | 400 | Bean Validation problem, no `code` |
| 10 invalid links from one client address within 15 minutes | 429 | `detail` "Too many invalid activation links. Try again in N minutes." and `Retry-After` (seconds); only unusable links from that address are refused (nothing is written while blocked, and one `ACTIVATION_BLOCKED` event is recorded when the limit is reached); a valid, eligible link still works. The block ends when the oldest failure is 15 minutes old. Kept in the database (`activation_attempts`), per address behind a trusted proxy; `app.security.activation.max-failures` / `window-minutes` |
| More than 30 activation requests (check or activate) from one client address within a minute | 429 | `detail`/`message` "Too many activation requests. Try again in a minute." and `Retry-After`; answered in memory before any database access (`app.security.activation.max-requests-per-minute`) |
| Missing or expired CSRF token | 403 | `{"message":"Access denied or session token expired. Refresh and try again."}` |

**Records.** Workspace audit: `WORKSPACE_PROVISIONED`, `WORKSPACE_ADMIN_ACTIVATION_LINK_ISSUED` (with the operator's
reason) and `PASSWORD_CHANGED` by the administrator on activation. Platform audit: the same issue actions and
`WORKSPACE_ADMIN_ACTIVATED`. Sign-in history (`security_events`, listed under Administration → Sign-in activity and
filterable by `event`): `ACTIVATION_ISSUED`, `ACTIVATION_SUCCEEDED`, `ACTIVATION_FAILED` (the internal reason in
`detail`; a link matching no account is recorded without a workspace) and `ACTIVATION_BLOCKED`. The workspace-admin
reset of another user's password (`POST /admin/users/{id}/reset-password`) is unchanged and still returns a one-time
`temporaryPassword`.

### MB-0i super-admin and client admins (V114 contract)

DexLanka is the **one** platform operator ("super admin"). Workspace administrators (role `ADMIN` inside a client's
workspace) can be many; the operator is exactly one, never sees a workspace's business data, never sets or sees a
password, and **cannot sign in as a client: there is no impersonation route and none will be added**. Every rule below
is enforced by the API (and the database where noted); the web console only reflects it.

**Exactly one operator.** The database refuses a second operator (`platform_operators_exactly_one`, a unique index on a
constant over the rows that are not retired). No API route creates, deletes or retires an operator. The environment
bootstrap (`PLATFORM_OPERATOR_EMAIL`/`PASSWORD`) creates the operator only on a database that has none. A lost
password or authenticator is recovered on the server only (break-glass, `scripts/operator-recovery.sh`, see
`docs/deployment/OPERATIONS.md`); it is not reachable over HTTP. It prints one link (30 minutes, single use) that goes
through the same public `POST /auth/activation/check` and `POST /auth/activation` as a workspace link; the check then
answers `workspaceName: "the DexLanka platform"`, and the operator sets up two-step sign-in again at the next sign-in.

**Step-up (fresh password + authenticator code).** Every unsafe request (`POST`, `PUT`, `PATCH`, `DELETE`) under
`/api/operator/**` except `/api/operator/step-up` and `/api/operator/session/keep-alive`, and an operator's
`POST /api/auth/mfa/recovery-codes`, needs a step-up confirmed within the last **5 minutes** in this session. New
console routes (for example MB-0h's module routes) are covered without code of their own. Otherwise (exact shape, as
the tests assert it; clients key on the `code` field and the 401 status, never on the text):

```
401 Unauthorized
Content-Type: application/problem+json
{"type":"about:blank","title":"Unauthorized","status":401,
 "detail":"Confirm your password and authenticator code to continue","instance":"/api/operator/…",
 "code":"STEP_UP_REQUIRED","message":"Confirm your password and authenticator code to continue",
 "stepUpValidMinutes":5,"requestId":"…"}
```

This 401 is not a sign-out: the session stays valid. A signed-out or ended session never answers `STEP_UP_REQUIRED`
(it answers `{"message":"Please sign in"}`, with `code: OPERATOR_SESSION_ENDED` when the operator rules ended it).

The check runs after CSRF and the session checks and before the body is read or the `Idempotency-Key` is looked at, so
an identical replay after the window also needs a new step-up. Completing a sign-in (the code step, or finishing the
two-step set-up) counts as a step-up. The local demo's platform persona (loopback only, no password) is exempt, like its
two-step exemption (ADR-008). Clients: on `STEP_UP_REQUIRED`, ask for the password and a code, call the step-up route,
then repeat the original request **with the same `Idempotency-Key`**. Do not treat this 401 as a sign-out.

| Method | Path | Contract |
|---|---|---|
| POST | `/operator/step-up` | `{password, code}` (code: a 6-digit authenticator code or an unused recovery code, which is then used up). 200 `{stepUpUntil, method: "TOTP"\|"RECOVERY_CODE", recoveryCodesLeft}`, `Cache-Control: no-store`. CSRF required; no `Idempotency-Key` (ignored if sent). Wrong password or code: 409 problem, `detail` names which; too many wrong passwords or codes: 429 (the existing per-account password and code limits). Audited `OPERATOR_STEP_UP`; a refusal is a security event (`MFA_FAILED`). |

**Operator sessions.**

- Idle timeout **15 minutes**, absolute timeout **8 hours** from the password sign-in, whatever the activity.
- **One session.** Completing a sign-in (code step or two-step set-up; not the password step alone, so knowing the
  password cannot sign the operator out) ends every other operator session at its next request.
- A session ended for one of these reasons answers its next request like any signed-out request, 401
  `{"message":"Please sign in","code":"OPERATOR_SESSION_ENDED","reason":"REPLACED"|"IDLE"|"EXPIRED"}`.
- `GET /auth/me` for an operator adds:
  - `lastLoginAddress` (the address of this sign-in; `lastLoginAt` keeps its meaning, the time of this sign-in);
  - `previousSignIn: {at, address}` or `null` (the completed sign-in before this one: show it so the operator notices a
    sign-in that was not theirs);
  - `session: {startedAt, expiresAt, idleTimeoutMinutes: 15, stepUpUntil}` (`stepUpUntil` null when no step-up is
    current).
- Addresses are the client address behind a trusted proxy (`TRUSTED_PROXIES`).
- **Keep-alive.** Every request of a signed-in operator session renews the idle timer, `GET /auth/me` included, so a
  console that polls in the background never goes idle: poll nothing on a timer. "Stay signed in" calls
  `POST /operator/session/keep-alive` (CSRF; no `Idempotency-Key`, no step-up, not audited): 200
  `{session: {startedAt, expiresAt, idleTimeoutMinutes, stepUpUntil}}`, `Cache-Control: no-store`. It renews only the
  idle timer; the 8-hour limit (`expiresAt`) is never extended. An ended session answers it with the 401 above.

**Operator sign-in protection (stricter, but strangers cannot lock DexLanka out).** The operator's sign-in name is
never hard-locked. Instead, failed operator passwords are counted per client address (kept in the database,
`platform_operator_sign_in_failures`, 24 hours): after 3 failures from an address, that address must wait 1 minute
after its last failure, then 2, 4, 8 … up to 60 minutes, before the operator password is checked again from it. While it
waits, a sign-in with the operator's name from that address answers the usual 429 `ACCOUNT_LOCKED` with `Retry-After`
(the password is not checked). When more than 30 operator failures arrive from all addresses within an hour (a
distributed attack), every address waits after its first failure. An address without failures (the operator's own) is
never delayed by other addresses' failures. The per-address limit of 10 sign-in attempts a minute still applies. At the
code step, a valid unused recovery code is accepted even while authenticator codes are refused for too many wrong
codes.

**Operator host and networks (optional, off by default).**

| Setting | Effect |
|---|---|
| `OPERATOR_HOST` (`app.operator.host`), for example `ops.example.com` | `/api/operator/**` answers only on requests whose `Host` is that name, and the operator's sign-in name is accepted only there. On that host, workspace routes (everything except the operator console, `/api/auth/**` and the health probes) are refused and workspace sign-in names are refused. |
| `OPERATOR_ALLOWED_NETWORKS` (`app.operator.allowed-networks`), comma-separated CIDRs or addresses | `/api/operator/**` and the operator's sign-in answer only for client addresses (behind `TRUSTED_PROXIES`) inside these networks. Empty = no network limit. |

A refused console request answers 404 `{"message":"Not found"}` (the console's existence is not revealed). A refused
sign-in answers exactly like a wrong password (401 `{"message":"Email or password is incorrect"}`) without checking
the password or counting a failure. A signed-in operator session seen on another host, or from outside the networks,
is ended.

**Tamper-evident platform audit.** Each `platform_audit_events` row has a `chain_no` (1, 2, 3 …) and stores
`row_hash = sha256(canonical row including prev_hash)` where `prev_hash` is the previous row's `row_hash` (64 zeros for
the first). The database computes it on insert (the client cannot choose it) and refuses UPDATE, DELETE and TRUNCATE.
Operator actions record `changes: {before, after}` (only the fields that changed; never a password, hash, token, code
or secret), plus the client `ip` and the request's `requestId`.

| Method | Path | Contract |
|---|---|---|
| GET | `/operator/audit` | Existing page (`limit` 1–100, default 25; `cursor` = the previous page's `nextCursor`); rows also carry `chainNo`, `changes`, `ip`, `requestId`. Optional `workspaceId` keeps only that workspace's rows, applied before paging (pass the same `workspaceId` with the cursor); a malformed id is 400, an unknown one an empty page. Audited `PLATFORM_AUDIT_VIEWED` (with the workspace when filtered). |
| GET | `/operator/audit/verify` | Recomputes the whole chain in the API: 200 `{intact, rows, head: {chainNo, hash} \| null, firstBroken: null \| {chainNo, id, reason}, checkedAt}`. `reason` is `HASH_MISMATCH` (the row was changed), `LINK_MISMATCH` (its `prev_hash` is not the previous row's hash: a row was removed, inserted or changed before it) or `GAP` (a chain number is missing). Record `head.hash` outside the server now and then: a later rewrite of the whole chain would not match it. Audited `PLATFORM_AUDIT_VERIFIED`. |

**Client administrators** (`OperatorClientAdminsController`). Only users with role `ADMIN` of the workspace in the path
are visible or changeable; an unknown workspace, an unknown user, a user of another workspace or a non-ADMIN user all
answer the same 404 `{"detail":"Not found",…}`. Responses carry metadata only (never business data, never a password
hash, MFA secret or recovery code). Every write needs CSRF, a current step-up (401 `STEP_UP_REQUIRED`) and an
`Idempotency-Key` (missing: 400; reused with a different body: 409; identical replay: the stored answer, with
`activation: null`). Every write body is `{reason}` (5–400 characters) unless noted, and every write is recorded in the
platform audit (with before/after) and in the workspace's own audit trail as done by "<operator name> (service
provider)". Activation links work like V97's (`/activate#token=…`, 24 hours, single use, SHA-256 stored, revoke the
earlier open link), with purpose `ADMIN_ACTIVATION`; the administrator opens it, sets their own password through
`POST /auth/activation`, then signs in, where the two-step policy applies. Sending the link (e-mail) follows with
MB-20a; until then the console shows the link once to hand over through a separate channel.

| Method | Path under `/operator/workspaces/{id}` | Contract |
|---|---|---|
| GET | `/admins` | `{workspaceId, workspaceName, workspaceStatus, seatLimit, seatsUsed, rows: [{id, name, email, status, firstAdmin, mfaEnabled, locked, lockedUntil, lastSignInAt, createdAt, activationExpiresAt}]}`; `status` is `ACTIVE`, `PENDING_ACTIVATION` (must still set a password with a link) or `DISABLED`; `activationExpiresAt` is the open link's expiry or null. Audited `WORKSPACE_ADMINS_VIEWED`. |
| POST | `/admins` | `{name, email, reason}` (name ≤ 160, email ≤ 254) adds an administrator who cannot sign in until they use the link: 200 `{id, workspaceId, name, email, status: "PENDING_ACTIVATION", activation: {path, expiresAt}}`, `Cache-Control: no-store`. 409: the email belongs to a workspace user or the operator; the plan's seat limit is reached (the V42 seat trigger's message); the workspace is not `ACTIVE`. |
| POST | `/admins/{userId}/disable` | The login stops working and every session of that user ends at its next request; open links are revoked. 200 `{id, status: "DISABLED"}`. 409 when already disabled. |
| POST | `/admins/{userId}/enable` | 200 `{id, status}` (`ACTIVE` or `PENDING_ACTIVATION`). 409 when already enabled or when the seat limit is reached. |
| POST | `/admins/{userId}/reset-password` | Forced reset: the old password stops working at once (replaced by an unusable one), sessions end, earlier links are revoked, a new link is issued. 200 `{id, status: "PENDING_ACTIVATION", activation}`, `no-store`. 409 when the workspace is not `ACTIVE` or the login is disabled. |
| POST | `/admins/{userId}/reset-mfa` | Two-step sign-in is turned off, its recovery codes deleted and sessions ended; the administrator sets it up again at the next sign-in. 200 `{id, mfaEnabled: false}`. 409 when it is already off. |
| POST | `/admins/{userId}/unlock` | Clears the sign-in lock and the counted failures of the administrator's sign-in name. 200 `{id, locked: false, wasLocked}`. |
| POST | `/admins/{userId}/activation-link` | Resends: a new link for an administrator still `PENDING_ACTIVATION` (the earlier one stops working). 200 `{id, activation}`, `no-store`. 409 otherwise, or when the workspace is not `ACTIVE`. |

Workspace audit codes (for `features/audit/auditLabel.ts`): `WORKSPACE_ADMIN_ADDED`, `WORKSPACE_ADMIN_DISABLED`,
`WORKSPACE_ADMIN_ENABLED`, `WORKSPACE_ADMIN_PASSWORD_RESET`, `WORKSPACE_ADMIN_MFA_RESET`, `WORKSPACE_ADMIN_UNLOCKED`
and the existing `WORKSPACE_ADMIN_ACTIVATION_LINK_ISSUED`. Platform audit adds the same codes plus
`WORKSPACE_ADMINS_VIEWED`, `OPERATOR_STEP_UP`, `PLATFORM_AUDIT_VERIFIED`, `OPERATOR_RECOVERED`,
`OPERATOR_ACTIVATED` and `OPERATOR_SIGN_IN_DELAYED`.

**Attack surface summary (what the tests prove).** A workspace user (any role, `ADMIN` included) gets 403
`OPERATOR_ONLY` on every `/api/operator/**` route; the operator gets 403 `OPERATOR_FORBIDDEN` on workspace data routes;
unknown workspace ids give 404 with no detail; missing CSRF is 403 and a missing `Idempotency-Key` 400; an encoded
spelling of a route (`/api/%6Fperator/…`, `…/susp%65nd`) meets the same refusal or a 400 (`CanonicalApiPath`); step-up
is required and expires; a second operator session ends the first; a second operator cannot be inserted, retired or
deleted; a changed audit row is reported by `/operator/audit/verify`; host and network limits refuse as above.
(`OperatorHardeningTest`, `OperatorClientAdminsTest`.)

#### Security review fixes (22 December 2026)

- **One folding of sign-in names.** The entered email is NFKC-normalised, trimmed and lower-cased with Java's root
  locale once (`SecurityEvents.account`); the account lookup compares that value with `lower(email)` and the lockout,
  the operator's address delay and the operator host/network gate use the same value. The database never folds what
  was typed. After the account is loaded, and before its password is checked, the operator rules are applied again
  from the loaded account (not the typed spelling): outside `OPERATOR_HOST`/`OPERATOR_ALLOWED_NETWORKS` the sign-in
  answers like a wrong password (the password is still hashed, so the answer takes as long) and is not counted; a
  waiting address answers 429 `ACCOUNT_LOCKED`; a workspace account on the operator host answers like a wrong password.
- **Operator sign-in delays.** Failures are counted per client address, and for IPv6 per `/64`
  (`2001:db8:1:2::/64`). Above `app.operator.sign-in.global-failures-per-hour` (30) failures within an hour from all
  addresses, every address waits (429 `ACCOUNT_LOCKED`, `Retry-After`) until the failures of the last hour fall back to
  the ceiling; refused attempts are not counted, so a distributed attack gets about 30 guesses an hour. Never delayed
  by that global wait: addresses inside `OPERATOR_ALLOWED_NETWORKS` and the addresses of the operator's last two
  completed sign-ins within 30 days (their own failures still count). The operator's name is still never locked.
  The platform audit records only the start of an address's wait (`OPERATOR_SIGN_IN_DELAYED`, once per address and
  24 hours, none during a global wait) and at most one global entry an hour (reference `all addresses`); every
  failure stays a security event.
- **Limits per process (risk R13).** The per-address sign-in limit (`LoginRateLimit`, 10 a minute), the activation
  request limit (`ActivationRateLimit`), and the password and authenticator-code attempt limits (`PasswordAttemptLimit`,
  `MfaAttemptLimit`, used by sign-in codes and the step-up) are kept in memory per API process: they start at zero on
  a restart, and two API processes each allow their own count. The workspace lockout, the operator's address delays and
  the invalid-activation-link limit are in the database and hold across processes and restarts.
- **Operator password change.** `POST /auth/password` by the operator needs a current step-up (401
  `STEP_UP_REQUIRED`, as above), like the console's other dangerous actions.
- **Audit anchor.** `GET /operator/audit/verify?anchorChainNo=&anchorHash=` adds `anchor: {chainNo, found, matches}`:
  whether that row still has the hash written down earlier, outside the server (both parameters or neither, else 400).
- **Workspace list filters.** `GET /operator/workspaces` takes `q` (part of the name, code, package code or name, or an
  administrator's email; case ignored; searched as text, never as a pattern; at most 100 characters, else 400) and
  `status` (`ACTIVE` or `SUSPENDED`, else 400). Both are applied before paging; pass them again with the `cursor`. The
  `WORKSPACES_VIEWED` entry names the filters.
- **Client-administrator notices (accepted risk until MB-20a).** The console still answers activation links for the
  administrators it adds or resets, so the operator could open such a link before the administrator does. Every
  operator action on a workspace's administrator logins (`WORKSPACE_ADMIN_ADDED`, `_DISABLED`, `_ENABLED`,
  `_PASSWORD_RESET`, `_MFA_RESET`, `_UNLOCKED`, `_ACTIVATION_LINK_ISSUED`) is therefore shown to that workspace's
  administrators: the ADMIN-only `subscription` state section adds `providerActions` (the last 7 days, newest first,
  at most 20: `{id, action, account, detail, by, at}`, from the workspace's own audit trail, never the link) and
  `attention.providerActions` (their number); the web lists them in the attention center and on the overview, linking
  to the audit trail. A taken-over login also stops working for its owner (a reset replaces the password), so it is
  noticed. Deliver links to the administrator's mailbox only once MB-20a exists; then stop answering them.
- **Module gaps.** Without `INVENTORY`, `GET /items` and `GET /items/{id}` answer `on_hand`, `reserved`, `available`
  and `stock_value` as null (also on variant rows and `GET /items/by-barcode`), `stock` and `movements` empty and
  `kitAvailable` null; opening-stock imports (`/admin/imports/opening-stock/…` and `/admin/imports/…/inspect` for that
  kind) answer 403 `{"code":"MODULE_NOT_ENTITLED","module":"INVENTORY",…}`, and a product-import row with an opening
  quantity is a row error. The `metrics` state section keeps its keys: `active_orders`, `output`, `scrap` and
  `overdue` are null without `MANUFACTURING`, `pending_qc` null without `INVENTORY`. `ANALYTICS` requires `INVENTORY`;
  its operations counts follow their own sections (sales orders and deliveries zero without `SALES_PROCUREMENT`,
  production zero without `MANUFACTURING`), and a shipment forecast has no history without `SALES_PROCUREMENT`.
- **Base only.** A client may be added with no optional section (`modules: []`): the workspace has the base only.

### Point of sale (`/pos/*`, V84)

POS plan module (403 `MODULE_NOT_ENTITLED` otherwise). Roles: till = CASHIER, SALES (a CASHIER only on the registers
assigned to them, 404 for others); managers = SALES; back office = SALES, FINANCE; ADMIN passes every role check.
A CASHIER reads only its own sessions, receipts and returns (others answer 404) and never sees `cost_amount` or
`margin_amount` (FieldAccess Cost group). Writes take `Idempotency-Key` and CSRF, are audited and are never queued
offline; a completion retried with the same key returns the first result. Money is decimal (2 places), quantities up
to 6 places. Lists are keyset-paged (`limit` 1–200, `before` = the previous page's `next`). A user restricted to some
warehouses (V37) gets 403 `WAREHOUSE_SCOPE_REQUIRED` on every POS call.

| Method | Path | Purpose |
|---|---|---|
| GET | `/pos/till?registerId=` | Till: `{registers (the caller may sell on), register, session (open, or null), session_is_mine, methods, quick_keys (priced on the business date, excluding inactive items and items not sold at the till), parked, denominations, pin_set}` |
| GET | `/pos/catalog?registerId=&q=&limit=` | Priced items (per sales unit) and charges matching `q`: `item_id`/`charge_code`, `name`, `sku`, `unit`, `unit_price`, `open_price`, `min_price`, `max_price`, `tax_code`, `available`; V104 adds, for items, `type`, `stocked`, `brand`, `category` and `subcategory` (an item in a child category has its parent as `category` and its own category as `subcategory`, the rule of `/pos/insights/details`), `category_id`, `top_category`, `storage_condition` and `availability` (`AVAILABLE`, `OUT_OF_STOCK` for a stocked item or kit with no sellable stock in the register's warehouse, `MADE_TO_ORDER` for a cake-order item). The catalog excludes items not sold at the till. `available` follows the sellable stock rule of `/pos/insights/details`. |
| GET | `/pos/scan?registerId=&code=` | The priced entry for an exact barcode or a configured weight label. A weight label adds the decoded `quantity` in the selling unit. Unknown or unpriced items return 404. Invalid configured labels return 409. |
| GET | `/pos/insights/items?registerId=&limit=` | Bakery POS Phase 2 till shortcuts (no migration): `{recent, frequent, frequent_days: 30, business_date}`. `recent` = what the caller sold last on this register (newest first, from their latest 50 completed receipts); `frequent` = the register's entries by number of completed receipts in the last 30 days (all cashiers). Rows are shaped like `/pos/catalog` rows (`kind`, `item_id`/`charge_code`, `unit`, `name`, `sku`, `unit_price`, `open_price`, `min_price`, `max_price`, items also `available` = sellable stock) plus `last_sold` or `receipts`; entries no longer priced today or inactive are left out. `limit` 1–20 (default 12; 409 outside). TILL roles on a register they may sell on (another tenant's or an unassigned register: 404; FINANCE: 403). No cost fields. V104: rows add `type`, `available` follows the `sellable` rule of `/pos/insights/details`, and items not sold at the till are left out. |
| GET | `/pos/insights/details?registerId=&itemIds=a,b,…` | Stock and browse attributes of up to 100 items (409 above, or with none) in the register's warehouse: `{items: [{item_id, sku, uom, reorder_level, category, subcategory, family_id, family, variant (attributes, e.g. `{"Size":"500ml"}`), variant_label, sellable, expired, units}], business_date}`. `sellable` = released, unexpired, off recall hold, less reservations (what checkout can issue on the business date); `expired` = left only in released lots past their expiry date; `units` = sales unit factors (`{"box": 50}`); a category with a parent is reported as that parent's subcategory. Unknown, inactive and other tenants' ids are left out. Same access as above. V104 adds `type`; `sellable` is null for a service, non-stock, digital or made-to-order item (nothing to count) and the whole kits the components' sellable stock makes for a kit. |
| GET | `/pos/pickups?registerId=&openOnly=&q=&kind=`, `/pos/pickups/{id}?registerId=` | Register pickup list and saved cart. Filter by `CAKE` or `RESERVATION` before the result limit. CASHIER and SALES use their authorized registers. |
| GET | `/pos/pickups/monitor?status=&registerId=&kind=&q=&after=&limit=` | Manager-only pickup schedule across authorized registers. Status is `OPEN`, `TODAY`, `OVERDUE`, `COLLECTED`, `CANCELLED`, `EXPIRED` (V115) or `ALL`; V115 adds optional `from`/`to` pickup times. Returns `{items, next, counts: {open, today, overdue}}`. Use `next` as `after` for the next page. Totals reflect register, type and search filters. |
| POST | `/pos/pickups` | Book `{sessionId, kind, pickupAt, instructions, advance, expectedTotal, cart}`. Kind is `CAKE` or `RESERVATION`, and pickup time is local Sri Lanka time. |
| POST | `/pos/pickups/{id}/cancel` | Cancel with `{sessionId, reason, overrideId?, expectedVersion?}`. A cashier must supply a `CANCEL_PICKUP` approval (sized on the deposit still held, V115). Releases the stock still held and makes the deposit left customer credit; earlier partial collections stay. |
| GET | `/pos/pickups/monitor/{id}` | V115 manager detail of any booking: status and payment figures, `lines` (booked, collected, released, remaining) and `collections`. |
| GET | `/pos/pickups/production?from=&to=&registerId=&makerId=&fulfilmentStatus=&after=&limit=` | V115 cake production schedule (ADMIN, SALES), keyset-paged. |
| POST | `/pos/pickups/{id}/production` | V115 `{expectedVersion, productionAt?, makerId?, fulfilmentStatus?, reason?}`: schedule, assign or advance an open cake. |
| GET | `/pos/pickups/calendar?from=&to=&registerId=&kind=` | V115 day summaries for the cake calendar (ADMIN, SALES), local days, up to 93. |
| — | Cash on delivery (V116) | Deliveries of open pickups, couriers, collections, remittances and the outstanding report under `/pos/deliveries`, `/pos/cod-couriers`, `/pos/cod-collections` and `/pos/cod-remittances`: see [bakery-cod-operations.md](bakery-cod-operations.md) for every request, role, posting and balance. A booking assigned to a delivery cannot be collected or cancelled at the till; the system COD payment method is never offered by the till, and receipts paid on it cannot be returned or post-voided yet. |
| — | Partial collection (V115) | `POST /pos/registers/{id}/quote?pickupId=&pickupLines=1:2,3:1` and `POST /pos/sales` with `pickupLines: [{lineId, quantity}]` and `expectedVersion` collect part of a reservation. Every pickup read carries `order_status`, `fulfilment_status`, `payment_status`, `balance_due` and the deposit figures. Full contract: [bakery-cake-operations.md](bakery-cake-operations.md). |
| POST | `/pos/registers/{id}/quote?pickupId=`, `/pos/sales` with `pickupId` | Quote and collect the saved cart. Quote returns `pickup_advance` and `balance_due`. The sale request tenders cover the remaining balance. |
| GET | `/pos/customers?q=&limit=` | Active customers for the named-customer picker |
| GET | `/pos/approvers?registerId=` | Managers with a PIN who may approve on this register |
| GET | `/pos/lookup?number=` | A receipt by number with `lines` (`returnable`), `tenders`, `tax`, `returns` (for returns and post-voids) |
| POST | `/pos/registers/{id}/quote` | Cart `{customerId?, lines [{itemId \| chargeCode, unit?, quantity, unitPrice? (open price or override), discountPct? \| discountAmount?}], saleDiscountPct? \| saleDiscountAmount?, overrideIds?}` → `{lines (net, tax, gross, tax_code), subtotal, discount_total, net_amount, tax_amount, total_amount, overrides (requirements {action, subject, amount, reason} not yet covered), customer, store_credit, business_date}`; writes nothing. V128: a walk-in quote (no `pickupId`) and the sale price the owner's markdowns at the time of day (a line then carries `markdown {label, kind, amount, evening_quantity, evening_pct, day_old_quantity, day_old_pct}`, the amount inside its discount); `?markdowns=false` quotes a pickup booking without them, as the booking prices it |
| POST | `/pos/overrides` | `{registerId, action (DISCOUNT, PRICE_OVERRIDE, VOID_SALE, RETURN_NO_RECEIPT, CASH_OUT), subject, amount, approverId, pin}` → a single-use approval for 15 minutes bound to the register, action, subject and amount. A wrong PIN answers 403; after five wrong PINs within 15 minutes the approver is refused with 429 until the oldest leaves the window (counted in memory per API process); the approver must be a manager other than the requester when the register needs a second person. The PIN is never logged |
| POST | `/pos/pin` | Managers: set their own PIN `{pin}` (6–12 digits, bcrypt) |
| POST | `/pos/sales` | `{sessionId, cart, tenders [{methodId, amount, reference?, cardLast4?, approvalCode?}], expectedTotal, parkedId?, exchangeReturnId?}` → the receipt `{copy:false, sale, lines, tenders, tax, returns}`. 409 `PRICES_CHANGED` when the total differs from `expectedTotal`, 409 `OVERRIDE_REQUIRED` with `overrides` when an approval is missing, 409 `CREDIT_BLOCKED` for an on-account sale over the credit limit or on hold, 409 when stock is short. Tenders: non-cash never above the total, one cash line only when something is due (change = cash − due), on account and store credit need a named customer |
| POST | `/pos/sales/{id}/void` | Post-void in the same open session, nothing returned yet: `{sessionId, reason, overrideId}` (VOID_SALE, subject = receipt number, amount = total) → the return receipt |
| POST | `/pos/sales/{id}/reprint` | `{reason?}` → the receipt with `copy: true` (audited `POS_RECEIPT_REPRINTED`) |
| POST | `/pos/parked`, `/pos/parked/{id}/resume`, `/pos/parked/{id}/cancel` | Park `{sessionId, note?, cart}`; resume `{}` → `{id, cart}`; cancel `{reason}` |
| POST | `/pos/voids` | A removed line or abandoned cart `{sessionId, kind (LINE \| CART), description, quantity?, amount, reason}` (logged, no posting) |
| POST | `/pos/returns/quote` | `{sessionId, saleId?, customerId?, lines}` → `{total_amount, approval_required}`; writes nothing |
| POST | `/pos/returns` | `{sessionId, saleId?, customerId?, reason, overrideId? (RETURN_NO_RECEIPT, subject RETURN, amount = total), lines [{saleLineId, quantity, restock? (ORIGINAL_LOT \| QUARANTINE)} or, without a receipt, {itemId \| chargeCode, unit, quantity, unitPrice?}], refunds [{methodId, amount, reference?}]}` → the return receipt `{return, lines, refunds}`. Never more than sold minus returned; refunds add up to the total; card/bank only up to the original tender less earlier refunds; cash never more than the drawer holds |
| GET | `/pos/returns?registerId=&q=&limit=&before=`, `/pos/returns/{id}` | Returns and post-voids |
| POST | `/pos/sessions` | Open `{registerId, openingFloat, floatSource? (default CASH)}`; one open session per register and per cashier; refused in a closed period |
| POST | `/pos/sessions/{id}/cash` | `{kind (IN | OUT | NO_SALE), amount, account? (default CASH; never POS_CASH), reason,\| OUT \| NO_SALE), amount, account?, reason, overrideId? (CASH_OUT above the register's limit)}` |
| POST | `/pos/sessions/{id}/close` | Blind count `{counts [{methodId, counted, denominations? [{value, count}]}], cashDestination?, note?}` → `{status (CLOSED \| REVIEW), expected_cash, counted_cash, variance, close_entry_id}` |
| POST | `/pos/sessions/{id}/review` | Managers (not of their own session under the second-person rule): `{note, recountedCash?}` closes a session in REVIEW |
| GET | `/pos/sessions?status=&registerId=&limit=&before=` | Paged sessions with sale counts, totals and over/short. Status accepts `open`, `review`, `closed`, `stale` (open on an earlier business date) or `all`. `{items, next, counts: {open, review, closed, stale}}` uses the caller's scope and register filter for every count. |
| GET | `/pos/sessions/{id}` | X report (open) or Z report (counted): `{kind, blind, can_review, session, register, sales, returns, cash, voids, parked, overrides, methods?, expected_cash?, tax?, counts?}`. `can_review` reflects manager access and the register's second-person rule. A cashier's own open report leaves out the expected cash, methods and tax. |
| GET | `/pos/sessions/{id}/activity` | Cash movements and receipts of a session |
| GET | `/pos/sales?status=&registerId=&q=&from=&to=&limit=&before=`, `/pos/sales/{id}` | Receipts; detail as `/pos/lookup` |
| GET | `/pos/export/sales?status=&registerId=&q=&from=&to=` | Receipts CSV |
| GET | `/pos/registers`, `/pos/payment-methods` | Back office: registers with cashiers, users and warehouses; methods with the eligible clearing accounts |
| POST | `/pos/registers`, `/pos/registers/{id}` | Managers: `{code, name, warehouseId, receiptPrefix, receiptWidth (80 \| 58), receiptLanguage? (EN \| SI \| TA \| EN_SI, V135; EN on a new register, unchanged when left out of an update), headerText?, footerText?, pricesIncludeTax, maxDiscountPct?, secondPersonOverride, varianceThreshold?, cashOutLimit?, active}` (code and prefix never change). Register reads (`GET /pos/registers`, the till's register and the offline till's copy) carry `receipt_language`; the receipts print in it (EN_SI: English with Sinhala beside it) |
| POST | `/pos/registers/{id}/cashiers` | Managers: `{userIds}` (CASHIER users) |
| POST | `/pos/payment-methods`, `/pos/payment-methods/{id}` | Managers: `{code, name, type (CASH, CARD, BANK, ON_ACCOUNT, STORE_CREDIT), account? (CARD/BANK clearing account), referenceRequired, active, sortOrder?}` |
| GET | `/pos/prices?q=&registerId=&limit=&before=` | Back office: price-book entries with `tax_code`, `current` |
| POST | `/pos/prices`, `/pos/prices/{id}/end` | Managers: `{kind (ITEM \| CHARGE), itemId?, unit?, chargeCode?, name?, registerId?, price, openPrice?, minPrice?, maxPrice?, taxCodeId?, incomeAccount? (charges), effectiveFrom, effectiveTo?}`; end `{effectiveTo?}` (blank = now) |
| GET | `/pos/quick-keys?registerId=` | Back office: quick keys |
| POST | `/pos/quick-keys`, `/pos/quick-keys/{id}/delete` | Managers: `{registerId?, category, position, label, itemId? + unit? \| chargeCode?}` |
| GET | `/pos/reports/summary?from=&to=&registerId=` | Back office (default the last 7 days, at most a year): `{from, to, days (per business date and register: receipts, sales, discounts, tax, returns, net sales; cost and margin for the Cost group), methods, cashiers, sessions, overrides, voids}` |
| GET | `/pos/export/report?from=&to=&registerId=` | The daily report as CSV (cost and margin columns only for the Cost group) |

`/api/state` key `pos` (ADMIN, SALES, FINANCE; order 9400): `{open_sessions, stale_sessions, review_sessions,
parked_sales, receipts_today, sales_today}`. A CASHIER's `/api/state` carries only `company`, `sync` and `licence` (and the usual empty placeholder arrays).

### Industry starter packages (`/admin/industry-packages/*`, V83)

ADMIN only (other roles 403). Package contents are read-only files shipped with the server; every read is
a GET, so preview and history keep working in read-only mode.

- `GET /admin/industry-packages` returns `{items, sections}`. Each item carries `code`, `name`, `version`
  (latest), `description`, `disclaimer`, `codePrefix`, `sha256`, `contents` (entries per section),
  `versions` (newest first, each with `version`, `sha256`, `contents`), `lastApplied` (this workspace's
  latest apply or null) and `updateAvailable`. `sections` lists the section codes and labels in apply order:
  `UNITS`, `CATEGORIES`, `ITEMS`, `WORK_CENTERS`, `REASON_CODES`, `BOMS`, `ROUTINGS`, `QUALITY_PLANS`,
  `MAINTENANCE_PLANS`, `ACCOUNTS`, `APPROVAL_POLICIES`.
- `GET /admin/industry-packages/{code}/versions/{version}` returns the header, `contents` and the full
  `definition`. An unknown package or version returns 404.
- `GET /admin/industry-packages/{code}/versions/{version}/preview?sections=ITEMS,BOMS&workCenters=BLOW_MOULDING:<machine id>,PRINTING:NEW&exclude=ITEMS:PKG-PL-RM-HDPE`
  classifies every template entry for this workspace without changing anything. All three parameters are
  optional and comma-separated. Leaving out `sections` selects every section. `workCenters` overrides the
  suggested mapping: the suggestion uses a work center with the template code, then one of the same kind, and
  otherwise `NEW`. Another workspace's machine returns 404. The response contains:
  - `package`, `readOnly` and `disclaimer`;
  - `sections` (`section`, `label`, `module`, `entitled`, `selected`, `total`, `counts`);
  - `workCenters` (`type`, `kind`, `name`, `code`, `mapping`, `machine_id`, `machine_label`) and `machines`;
  - `entries` (`section`, `key` = `SECTION:code`, `code`, `name`, `detail`, `status`, `reason`,
    `existing_id`, `existing_label`);
  - `totals`, `blockers`, `canApply` and `history` (earlier applies of this package).

  The `status` of an entry is one of:
  - `CREATE`;
  - `EXISTS`: matched by code, or by name for categories, product and revision for BOMs and routings, and
    built-in categories for downtime reasons;
  - `CONFLICT`: same code but a different item type, unit, unit kind or account type;
  - `EXCLUDED`;
  - `UNAVAILABLE`: it depends on a conflict, an exclusion or an unselected section;
  - `NOT_SELECTED`;
  - `NOT_ENTITLED`: the section's module is not in the workspace's plan.

  Conflicts, read-only mode and "nothing to add" are reported in `blockers`.
- `POST /admin/industry-packages/{code}/versions/{version}/apply` requires an `Idempotency-Key` and the
  body `{"sections": [...], "workCenters": {"TYPE": "<machine id>|NEW"}, "exclude": ["SECTION:code"]}`. All
  fields are optional and use the same meaning as the preview. The server plans again under the tenant lock
  and refuses the apply with 409 when a blocker remains (the detail names it). Then it creates every `CREATE`
  entry in one transaction through the normal commands, and records the application and an
  `INDUSTRY_PACKAGE_APPLIED` audit event.
  - BOMs and routings are created as DRAFT and never approved.
  - An approval policy is set only when the workspace has never stored one for that document.
  - An error rolls everything back.
  - The response is `{id, number, package, version, created, skipped, drafts, counts, objects}`.
  - Read-only workspaces receive 403 `LICENCE_READ_ONLY` or `SUBSCRIPTION_EXPIRED`.
- `GET /admin/industry-packages/applications?limit=25&before=<id>&package=<code>` returns `{items, next}`,
  newest first. Each item carries `id`, `number`, `package_code`, `package_version`, `package_name`, `sections`,
  `created_count`, `skipped_count`, `source`, `applied_by_name`, `applied_at` and `drafts_waiting`.
- `GET /admin/industry-packages/applications/{id}` returns the application with `options`, `counts`, `skipped`
  and `objects`. Each object carries `seq`, `section`, `template_code`, `object_kind`, `object_id`, `label`,
  `created_status` and `current_status`. Another workspace's application returns 404.

`GET /state` key `industry_packages` (order 6300, ADMIN and PLANNER): `{boms, routings, applications,
waiting_drafts, drafts}`. These count the draft BOMs and routings created by a package that are still drafts.
`drafts` holds up to five, each with `kind`, `id`, `label`, `package_name`, `package_version` and `applied_at`.

### Shop start packs (`/admin/start-pack`, V133)

A shop start pack is an industry package of format version 2 (`bakery-shop`, `grocery-shop`, `pharmacy`,
`phone-electronics`). It is previewed and applied through the routes above. Its header carries `shop` (`type`,
`tagline`, `features`, `modules`, `overviewCards`, `roles`, `receipt`, `taxRegimeVersion`, `expiryAlerts`). Its
sections are `UNITS`, `CATEGORIES`, `TAXES`, `ITEMS`, `PRICES`, `REORDER_RULES`, `TILL`, `EXPIRY_ALERTS` and
`SHOP_PROFILE`; `sections` in the list carries `optIn`.

- **`TAXES` is opt-in.** An empty `sections` (or the provisioning hook) means every section except `TAXES`. Choosing it
  applies the Sri Lanka regime version the pack names (VAT standard, zero-rated, exempt and the SSCL code) and so
  makes the till charge VAT: only for a VAT-registered shop. Another regime is a `CONFLICT`; the same or a newer
  version is `EXISTS`. Products get the pack's tax code only when that code exists and is active.
- `ITEMS` makes the sample products (names end in "(sample)", recorded with `sample: true`) through the item command,
  sold at the till, with their serial format and warranty (V112) and sale controls (`prescription`, `noDiscount`).
  `PRICES` adds a workspace-wide till price from today and a quick key in the pack's group. A product that already has
  an active till price, or is inactive (a removed sample), is `EXISTS`. `REORDER_RULES` sets reorder levels only on
  products the apply creates. `TILL` creates the main till `MAIN` (receipt header, footer, discount limit, the default
  payment methods) only when the workspace has no till. `EXPIRY_ALERTS` adds a category's alert window only when it has
  none. `SHOP_PROFILE` records the shop type once.
- `GET /admin/start-pack` (ADMIN) returns `{profile, features, overviewCards, chosenCards, packs, samples, firstRun}`.
  `profile` is null or `{type, package, version, name, application_id, features, overview_cards, receipt_header,
  receipt_footer, roles, applied_at, updated_at}`. `features` lists every switchable page `{code, label, description,
  pages, on}`. `packs` lists the shop packs with their header, `contents` and `lastApplied`. `samples` is `{active,
  items}` (up to 50 `{id, sku, name, package_name, applied_at}`).
- `POST /admin/start-pack/samples/remove` (ADMIN, `Idempotency-Key`, no body) deactivates every active sample product
  (through the item command), ends its till prices and removes its quick keys. Nothing is deleted. Returns `{removed,
  prices_ended, quick_keys_removed, skus}`; 409 when no sample is left. Re-applying the pack never brings a sample
  back.
- `POST /admin/start-pack/features` (ADMIN, `Idempotency-Key`) with `{features, overviewCards}` sets the shop pages
  (`BAKE_PLAN`: `/bake-plan` and `/margins`; `WASTE`; `BRANCHES`; `WHOLESALE`) and the overview cards (`SALES_TODAY`,
  `OPEN_SHIFTS`, `CAKE_ORDERS`, `BANK_TRANSFERS`, `EXPIRING`, `LOW_STOCK`, `REVENUE`, `SHOP_SERVER`). Returns the new
  `/auth/me` `shop`. 409 without a shop type or with an unknown code. A page left out only leaves the navigation; the
  module and role rules of its routes are unchanged.
- `GET /auth/me` carries `shop`: null, or `{type, name, features, hiddenPages, overviewCards}`.
- A product with `no_discount` (`item_sale_controls`) has a cashier discount limit of 0 %. Any discount on it needs
  the manager `DISCOUNT` override. Till catalogue rows, quick keys and scans carry `prescription_required` (the till
  reminds the cashier to check the prescription). A sold serial line on a receipt carries `warranty` `{months, type,
  ends_on}`.

`GET /state` key `start_pack` (order 13500, ADMIN): `{firstRun, shop, samples}`. `firstRun` is true for a workspace
with no shop type, no applied package and no product. `shop` is null or `{type, package, name}`. `samples` counts the
active sample products.

### Cashier receipt corrections (V91)

A return quote supplies an `approval` requirement when the cashier needs a refund against a receipt. Approve that exact action, subject and amount at `POST /pos/overrides`. Send the granted ID as `overrideId` with the return. The server consumes it once and keeps the original posted receipt in history. Voids still use the existing approval and reversal flow.

## MB-10a contract (V99, POS control fixes) — agreed 16 December 2026, contract first

Additive changes; every existing request stays valid unless a register setting below requires an approval.

1. `POST /pos/overrides` `action` also accepts `VOID_LINE`, `NO_SALE` and `REFUND_TENDER_CHANGE`.
2. `POST /pos/voids` `kind` also accepts `QUANTITY`: a quantity reduction on a cart line (`quantity` = units removed,
   required for `LINE` and `QUANTITY`; `amount` = value removed). New optional `overrideId`: an approval for action
   `VOID_LINE`, subject `VOID`, amount = `amount`. It is required when the register's `void_approval_amount` is set and
   `amount` is at or above it (any kind, `CART` included); otherwise 409 `OVERRIDE_REQUIRED` with `overrides`.
3. `POST /pos/sessions/{id}/cash` with `kind` `NO_SALE` requires `overrideId` (action `NO_SALE`, subject `NO_SALE`,
   amount 0) when the register's `no_sale_requires_approval` is true; otherwise 409 `OVERRIDE_REQUIRED`.
4. Registers: `POST /pos/registers` and `POST /pos/registers/{id}` accept `voidApprovalAmount` (decimal ≥ 0 or null =
   never) and `noSaleRequiresApproval` (boolean). `GET /pos/till` and `GET /pos/registers` return
   `void_approval_amount` and `no_sale_requires_approval`. Defaults for new and existing registers: `null` and `true`.
5. Returns against a receipt: the cash refunded may not exceed the cash the sale actually kept (cash tenders minus
   change, minus cash already refunded). Above that, the return needs `tenderOverrideId` (action
   `REFUND_TENDER_CHANGE`, subject = the sale ID, amount = the cash above the limit). `POST /pos/returns/quote` returns
   `cash_refundable` and, when needed, a second requirement `tender_approval` in the same shape as `approval`.
   Card, bank and on-account refunds keep going back to the sale's own tenders.
6. Supervisor PIN failures are stored in the database (5 per approver per 15 minutes, survives restarts and is shared
   by all API instances) and written as security events `POS_PIN_FAILED` and `POS_PIN_LOCKED`. The response stays
   429 as today.

As built (V99 backend), additive to the contract above:

- `POST /pos/returns/quote` also accepts optional `refunds` (`[{methodId, amount, reference?}]`, the same shape as on
  `POST /pos/returns`, at most 10). `tender_approval` (`{action: REFUND_TENDER_CHANGE, subject: <sale id>, amount,
  reason}`) is then sized from the cash among those refunds: the cash above `cash_refundable`. Without `refunds` the
  quote assumes the whole total is refunded in cash. `cash_refundable` is null for a return without a receipt (no
  cap besides the drawer). The refunds never change the `approval` subject (`RETURN_WITH_RECEIPT` binds the lines
  only), and the quote still writes nothing.
- `POST /pos/returns` accepts `tenderOverrideId`. When both approvals are missing, one 409 `OVERRIDE_REQUIRED` lists
  both in `overrides` (the receipt correction first). Every V99 refusal (`VOID_LINE`, `NO_SALE`,
  `REFUND_TENDER_CHANGE`) carries `overrides` with `action`, `subject`, `amount` and `reason`.
- An approval is not tied to an `Idempotency-Key`: a refused void, no-sale or return is retried with the approval
  under a new key. A `LINE` or `QUANTITY` void without a positive `quantity` is a 400.
- `POST /pos/voids` answers `{id, override_id}`. `GET /pos/sessions/{id}/activity` adds `approved_by_name` to
  `voids` and `movements` (null without an approval). `POST /pos/registers/{id}`: see the review fixes below for
  `voidApprovalAmount`; `noSaleRequiresApproval` left out keeps the current value.
- Wrong PINs are counted against the approver per workspace; a correct PIN or a newly set PIN clears the count. The
  security events are listed in `GET /admin/security-events` (`event=POS_PIN_FAILED|POS_PIN_LOCKED`); `summary`
  counts `POS_PIN_FAILED` in `failures` and `POS_PIN_LOCKED` in `lockouts`.

Review fixes (17 December 2026, V99 still unmerged). Where they differ, they replace items 2, 3, 4 and 6 above.

- **Void requests.** `POST /pos/voids` accepts optional `cartId` (the till's UUID for one cart, new after checkout or
  a cancelled cart) and `lineKey` (stable per cart line; `"*"` for `CART`). Both are at most 64 characters matching
  `[A-Za-z0-9:_*-]+`, and both are stored on the void event. With `cartId`, a `LINE` or `QUANTITY` void needs a
  `lineKey` other than `"*"`, and a `CART` void takes `"*"` or no `lineKey` (stored as `"*"`). Anything else is 400.
- **Cumulative threshold.** With `cartId`, the register's `void_approval_amount` is compared with the running total:
  the `amount` of earlier voids in the same session with the same `cartId` and `lineKey`, plus this void. For `CART`
  it is every earlier void in the session with that `cartId`, plus this one. Once the total reaches the threshold,
  this void needs a `VOID_LINE` approval for **its own** `amount`, with subject `<sessionId>:<cartId>:<lineKey>` (for
  `CART`, `<sessionId>:<cartId>:*`). Without `cartId` (older clients) each void is judged alone, with subject
  `<sessionId>:VOID`. The total is read under the register and session row locks the command already takes.
- **Approval binding.** The `NO_SALE` subject is `<sessionId>:NO_SALE`. Every approval is consumed only in the till
  session it was granted in (`pos_overrides.session_id` = the command's session), in addition to the register,
  requester, action, subject and amount.
- **409 body.** `OVERRIDE_REQUIRED` keeps `overrides` (every missing approval) and also carries `action`, `subject` and
  `amount` of the first missing approval at the top level. The till requests exactly those, then retries with
  `overrideId` under a new `Idempotency-Key`.
- **Register edits.** In `POST /pos/registers/{id}`, `voidApprovalAmount` left out keeps the current threshold. An
  explicit JSON `null` clears it (voids never need an approval), and a number sets it. `POST /pos/registers` treats
  left out and `null` alike (no threshold).
- **Parked sales.** `POST /pos/parked/{id}/cancel` body `{reason, overrideId?}` needs the actor's own open session on
  the parked sale's register (409 otherwise). It writes a `CART` void event of the parked total in that session. At or
  above the threshold it needs a `VOID_LINE` approval with subject `<sessionId>:PARKED:<parkedId>` and amount = the
  parked total. It answers `{id, status, void_id, override_id}`.
- **Supervisor PINs.** Wrong PINs count per approver and requester: 5 in 15 minutes stops that requester's requests to
  that approver. There is also a ceiling of 20 per approver in 15 minutes across all requesters. Both answer 429. A
  correct PIN clears that requester's failures with that approver; setting a new PIN clears all of the approver's
  failures. An approver who cannot approve (unknown id, another workspace, inactive, not ADMIN or SALES, no PIN) gets
  the same 403 and `detail` as a wrong PIN, after a bcrypt comparison of the same cost. No attempt or security event
  is recorded for them, and an unknown id is never a 404. `POST /pos/overrides` `subject` is now up to 200 characters.
- **Admin unlock.** `POST /pos/approvers/{userId}/unlock` (ADMIN only, `Idempotency-Key`, no body) clears the user's
  supervisor PIN failures, lifting both limits. It answers `{approverId, cleared}`, where `cleared` = the failures
  still inside the window. It is audited as `POS_PIN_UNLOCKED`. A user outside the workspace answers 404, and other
  roles get 403.

### Bakery POS Phase 1 shift recovery (V101 contract)

- An open till session from an earlier Asia/Colombo business date remains readable. Session-bound sales, returns, drawer transactions and pickup operations return 409 until it is recovered. A replay of an already posted command retains its original result.
- `GET /pos/till` includes `session_stale` and `register_recovery_pending`. They are true for an earlier-day open session and a recovery awaiting review, respectively. The register cannot open a successor session during either condition.
- `POST /pos/sessions/{id}/recover` (POS manager or administrator, CSRF and `Idempotency-Key`) accepts the existing blind close count structure with a required `note` of 5–400 characters after trimming. Cash is required. It only applies to an earlier-day open session within the actor's register scope. The original shift retains its cashier, business date and history.
- Recovery uses the existing count and journal rules. A register that requires a second person, or a variance above its review threshold, sends the recovery to `REVIEW`. When a second person is required, the original cashier and the manager who counted cannot approve it. A recovery awaiting review keeps the register unavailable for a new shift.
- The close journal for recovery posts on the current open accounting date when recovery completes. An unavailable posting period prevents completion. The original business date remains on the shift. No journal is created twice on a retry. Today's normal close and review keep their existing posting date and rules.
- `GET /pos/sessions/{id}` reports `can_recover`, `recovery_methods` for eligible managers, and the session's nullable `recovery_reason`, `close_posting_date` and `handover_from_number`. A new session links to the immediately preceding closed shift at the same register if it had a different cashier. The new session belongs to its opener.

As built (V101, after the independent review of `8eb01f3`), where it differs from or adds to the contract above:

- **Stale-shift refusal.** Every session-bound command on an earlier-day shift answers 409 with `code`
  `SHIFT_RECOVERY_REQUIRED` (plus `session_number` and `business_date`): sale completion, park, resume and cancel of a
  parked sale, void events, returns, post-voids, pickup booking and cancellation, and drawer cash movements. A replay of
  a command recorded before the cut-over answers from its `Idempotency-Key` with the original result (a sale replays its
  receipt).
- **Midnight cut-over.** A shift becomes stale at 00:00 Asia/Colombo. From then on its cashier can neither sell nor
  close it (the close answers 409 "Use shift recovery for a different business date"); another POS manager recovers
  it. The till treats `SHIFT_RECOVERY_REQUIRED` on a payment as "not recorded": it keeps the payment awaiting
  confirmation and the cart on the device, and tells the cashier to ask a manager.
- **Own shift.** A shift's own cashier never recovers it (409 "Another manager must recover your own shift") and never
  reviews any count of their own shift, on every register whatever `second_person_override` says (409 "Another manager
  must review this shift"). This tightens the contract, which only barred them where a second person is required.
- **Reason.** The recovery `note` is trimmed and counted in characters (Unicode code points), as the V101 CHECK counts
  them. Fewer than five answers **400** "Enter a recovery reason of at least five characters", not 409.
- **Blind recovery count.** `GET /pos/sessions/{id}` adds `stale`. The X report of an earlier-day shift is blind for
  every reader, the counting manager included (no `expected_cash`, `variance`, `methods` or `tax`). The expected amounts
  appear in the recover response and in the report once the count is submitted. `can_recover` is false on one's own
  shift.
- **Handover.** A new session links to the register's latest counted shift (`REVIEW` or `CLOSED`) when another cashier
  worked it. A V101 trigger refuses a link to a shift of another register or to an open shift.
- **Audit.** A recovery is audited as `POS_SESSION_RECOVERED` (closed) or `POS_SESSION_RECOVERY_REVIEW` (waiting for
  review), naming the original cashier and business date. `POS_SESSION_REVIEWED` names them too when it approves a
  recovery.
- **Web.** The register toolbar shows the shift owner, the business date and an "Earlier-day shift" or "Recovery
  awaiting review" badge. A manager at a register held by another cashier's earlier-day shift gets a **Recover shift**
  link to Sessions (`?tab=sessions&shiftFilter=stale&shiftRegister=…&shift=…`); on their own stale shift they are told
  to ask another manager.

## MB-27b document snapshots (V100 contract)

Agreed 18 December 2026, contract first. Additive: no request changes, no new `/api/state` keys, every existing field
stays. Names below are stable.

**Documents.** One snapshot per posted document, captured in the transaction that posts it (never for a draft), and
immutable: database triggers refuse `UPDATE`, `DELETE` and `TRUNCATE` on the snapshot tables. Snapshots are scoped to
the workspace like their documents.

| `document_type` | Document | Captured when | Party |
|---|---|---|---|
| `CUSTOMER_INVOICE` | Customer invoice `INV-…` (POS on-account invoices included) | the draft is posted, or the invoice is created posted | customer |
| `CUSTOMER_CREDIT_NOTE` | Credit note `CN-…` | recorded (always posted) | customer |
| `CUSTOMER_RECEIPT` | Cash receipt `RCT-…` | recorded (always posted) | customer |
| `SUPPLIER_INVOICE` | Supplier invoice, purchase-order and expense | recorded (always posted) | supplier |
| `SUPPLIER_DEBIT_NOTE` | Supplier debit note, allowance and return | recorded (always posted) | supplier |
| `POS_SALE` | POS receipt `…-000001` | the sale completes | the named customer; `null` for a walk-in |
| `POS_RETURN` | POS return receipt `…-R000001` | the return posts | as on the return; `null` for a walk-in |

**Snapshot object.** Every endpoint listed below adds a top-level key `snapshot`. It is `null` only for a customer
invoice that is a draft or a cancelled draft. Amounts and quantities are JSON numbers, as everywhere else.

```json
{
  "document_type": "CUSTOMER_INVOICE",
  "document_id": "…",
  "document_number": "INV-000123",
  "snapshot_source": "POSTED",
  "captured_at": "2026-12-18T03:45:02.120Z",
  "party_id": "…",
  "party_type": "CUSTOMER",
  "party_name": "Ceylon Foods Ltd",
  "party_email": "accounts@example.lk",
  "party_phone": "+94 11 234 5678",
  "billing_address": "12 Galle Road, Colombo 03",
  "tax_id": "114567890-7000",
  "tax_registered": true,
  "tax_exemption_reference": null,
  "seller_name": "DexLanka Foods",
  "seller_tax_regime": "LK",
  "currency": "LKR",
  "prices_include_tax": false,
  "register_code": null,
  "register_name": null,
  "receipt_header": null,
  "receipt_footer": null,
  "party_changed": false,
  "lines": [
    {
      "line_no": 1, "line_id": "…", "kind": "DELIVERY", "item_id": "…", "sku": "FG-100", "item_name": "Biscuits 400 g",
      "description": "Biscuits 400 g", "quantity": 10, "unit": "box", "unit_price": 1250.00, "discount_pct": 5,
      "discount_amount": 625.00, "net_amount": 11875.00, "tax_code_id": "…", "tax_code": "VAT18",
      "tax_code_name": "VAT 18 %", "tax_kind": "STANDARD", "tax_rate": 18.0000, "rate_source": "TAX_REGISTER",
      "tax_amount": 2137.50, "gross_amount": 14012.50
    }
  ]
}
```

- `snapshot_source`: `POSTED` (captured when the document posted) or `BACKFILL` (a document posted before V100, see
  below).
- Party fields: the partner as it was. `tax_id` is the partner's VAT/TIN registration number (`partners.tax_id`).
  `party_type` is `CUSTOMER`, `SUPPLIER` or `null` (POS walk-in; `party_name` is then the receipt's customer name).
- Seller fields: the workspace name, tax regime and currency. The workspace has no address or VAT number of its own
  yet, and the logo is not snapshotted (MB-3d); both are added here when they exist.
- `register_code`, `register_name`, `receipt_header` and `receipt_footer`: the register and its printed header and
  footer text, for `POS_SALE` and `POS_RETURN`; `null` otherwise.
- `party_changed` is computed on read: `true` when the partner's current name, billing address or tax ID differs from
  the snapshot. It lets a screen say "customer details have changed since this document was posted".
- `lines`, one per document line in `line_no` order. Customer invoice: every line. Credit note: every credit line
  (`quantity`, `unit` and `unit_price` are `null` for an allowance by amount). Supplier invoice: the purchase-order or
  expense lines. POS sale and return: every line. Receipt and supplier debit note: `[]` (they have no lines).
- `kind`: the line's own kind (`DELIVERY`, `CHARGE`, `ITEM`, `EXPENSE`, `ALLOWANCE`, `RETURN`).
- `unit_price` is per entered unit, as charged. `discount_pct` is the line's percentage discount (`null` where the
  document records discounts as amounts, as POS does). `discount_amount` is the discount in money (POS: line plus
  share of the sale discount).
- `tax_code`, `tax_code_name`, `tax_kind` (`STANDARD`, `ZERO_RATED`, `EXEMPT`): the code as it was. `tax_rate` is the
  combined percentage applied to the line. `rate_source` (V100 review) says where it came from: `TAX_REGISTER`, the
  sum of the component rates the tax register recorded for that line (for a POS on-account invoice, for its receipt's
  line of the same code), the rate as posted; `RATE_TABLE`, the code's rates in force on the document date when the
  snapshot was taken (tax the register does not record, such as a supplier's non-recoverable tax; as of V100 for a
  backfilled document). `0` for zero-rated and exempt lines; both `null` for a line without a tax code.

**Where it is exposed.** When `snapshot` is not `null`, the existing fields named here carry the snapshot's values
instead of live master data, so a screen that already prints them shows the details as posted without changes:

| Endpoint | Existing fields that now come from the snapshot |
|---|---|
| `GET /receivables/invoices/{id}` and the commands that answer with it (`POST /receivables/invoices/{id}/post`) | `invoice.customer`, `invoice.customer_email`, `invoice.billing_address`, `invoice.customer_tax_id`; `lines[].sku`, `lines[].product`, `lines[].tax_code`, `lines[].tax_code_name`; `taxes[].code`, `taxes[].name`. New: `lines[].tax_rate` (`null` on a draft) |
| `GET /receivables/credit-notes/{id}` and `POST /receivables/credit-notes` | `creditNote.customer`; `lines[].tax_code` |
| `GET /receivables/receipts/{id}` and the receipt commands | `receipt.customer` |
| `GET /payables/invoices/{id}` | `invoice.supplier`; `lines[].item`, `lines[].sku`, `lines[].tax_code`; `taxLines[].code`, `taxLines[].code_name` |
| `GET /payables/debit-notes/{id}` (new; same readers as `GET /payables/debit-notes`) | answers `{debitNote, snapshot}`; `debitNote.supplier` from the snapshot |
| `GET /pos/sales/{id}`, `GET /pos/lookup`, `POST /pos/sales`, `POST /pos/sales/{id}/reprint` | `sale.company` (= `seller_name`), `sale.register_name`, `sale.header_text`, `sale.footer_text`; `lines[].tax_code`, `lines[].sku`; `tax[].code` |
| `GET /pos/returns/{id}` and `POST /pos/returns` | `return.company`, `return.register_name`, `return.header_text`, `return.footer_text`, `return.customer_name`; `lines[].tax_code` |

- Lists (`GET /receivables/invoices`, `/credit-notes`, `/receipts`, `/payables/invoices`, `/pos/sales`, …) keep the
  partner's **current** name: lists are for finding documents and filter on the current name.
- Customer and supplier statements are unchanged by design: the statement header is the partner's current details (a
  statement is a new document issued today), and its lines already come from the posted documents' own numbers, dates
  and amounts, which never change.
- A replayed command (same `Idempotency-Key`) answers with the same snapshot. A second or concurrent post of the same
  document finds the existing snapshot: there is never more than one per document.

**Documents posted before V100: backfilled, flagged `BACKFILL`.** The migration captures a snapshot for every
document already posted, from the data current at migration time, with `snapshot_source: "BACKFILL"` and
`captured_at` = the migration time. Tax rates in backfilled lines are the rates as posted where the tax
register recorded them (`rate_source: "TAX_REGISTER"`), otherwise as of the migration
(`RATE_TABLE`); party, seller, code names and item names are as of the migration. Reason: the original details were
never stored, so `null` would leave reprints on live data that keeps changing; a backfill freezes them from now on, and
the flag tells the reader they are "as of V100", not "as posted". One audit event `DOCUMENT_SNAPSHOTS_BACKFILLED` per
workspace records the counts per document type.

As built (V100 backend), against the contract above (published at `f947e3b`; field names unchanged):

- **Correction:** the receivables commands do not answer with the snapshot. `POST /receivables/invoices/{id}/post`,
  `POST /receivables/credit-notes` and the receipt commands keep their short command results; the snapshot is
  captured in the same transaction, and the client reads it with the `GET` of the document. Only the POS commands
  (`POST /pos/sales`, `POST /pos/sales/{id}/reprint`, `POST /pos/returns`) answer with a printable receipt, and those
  carry `snapshot`.
- `sale.customer_name` (POS sale reads and commands) also comes from the snapshot's `party_name`, as
  `return.customer_name` does. A walk-in sale keeps `Walk-in customer`; a return without a named customer keeps
  `customer_name: null`.
- `GET /pos/returns/{id}` and `POST /pos/returns`: `lines[]` now carry `id`. For every document type a snapshot line's
  `line_id` is the document line's own `id` (supplier expense lines: the expense line's `id`), so clients match on
  `line_id = line.id`.
- POS `tax[]` rows carry `tax_code_id` (null for untaxed lines), so `tax[].code` is overlaid per code.
- `GET /payables/debit-notes/{id}` is readable by FINANCE, PLANNER, WAREHOUSE and ADMIN, as the list is.
- Documents posted by paths outside these services (purchase-order invoices from procurement, demo seeds) are captured
  at commit by a deferred trigger with `snapshot_source: "POSTED"`; their command results do not carry the snapshot
  either.
- The backfill audit action `DOCUMENT_SNAPSHOTS_BACKFILLED` is written by the migration (actor `System`, reference
  `V100`, entity type `DOCUMENT_SNAPSHOT`) only in workspaces that had posted documents; the detail ends with the
  counts per type, e.g. `...: 12 customer invoice, 3 customer receipt, 40 pos sale`.

V100 review fixes (as built, 18 December 2026):

- **POS responses carry no customer contact or tax details.** On `POST /pos/sales`, `GET /pos/sales/{id}`,
  `GET /pos/lookup`, `POST /pos/sales/{id}/reprint`, `GET /pos/returns/{id}` and `POST /pos/returns` the snapshot's
  `party_email`, `party_phone`, `billing_address`, `tax_id` and `tax_exemption_reference` are `null` for every role (the
  keys stay, so the type is unchanged). The till never printed them. FINANCE and ADMIN read them on the on-account
  invoice and the receipts (`GET /receivables/...`).
- **`lines[].rate_source`** (new, additive): `TAX_REGISTER` or `RATE_TABLE`, see the field list above. A POS on-account
  invoice is captured after its receipt's tax is recorded, so its rate is the receipt's (`TAX_REGISTER`). A supplier's
  non-recoverable tax is not in the register: `RATE_TABLE`. The database refuses a back-dated rate once tax is
  recorded on a component, so a `TAX_REGISTER` rate cannot drift.
- **IRD Schedules 01, 02 and 04** (`GET /tax/ird/schedules/{01|02|04}`) print the buyer's or supplier's name and TIN
  from the document's snapshot; the live partner only for a document without
  one. Regenerating an old period after a partner's TIN changes gives the TIN the document was issued with.
- The capture-at-commit triggers are created before the backfill, and a snapshot's lines can be added only by the
  transaction that wrote it (`captured_txid`, stamped by the database; internal, not in the API).

## MB-27h backdating window (V102 contract)

Agreed 18 December 2026, contract first. Additive: no existing request changes and no existing response loses a field.
A workspace without the control switched on behaves exactly as before.

**Rule.** A posting whose accounting date is earlier than the workspace's **window start** needs an approval by a
FINANCE user or an administrator **other than the person asking for the posting**. Window start = today's business
date (Asia/Colombo, ADR-006) minus `windowDays`; a date on or after it needs nothing. The existing period and fiscal-year
locks are checked first and keep refusing a date inside a closed period or a closed fiscal year: an approval never
opens a closed period, and a request for such a date is refused. Year-end closing journals (`source = CLOSING`) and
their reversals are exempt: they are dated the year's last day by definition and have their own maker-checker (V79).
Stock movements carry no accounting date (`stock_ledger` is dated when it is written), and every posting dated today
is inside any window, so stock-only and today-dated postings never need an approval.

**Settings** (per workspace). `enabled` (boolean) and `windowDays` (whole days, 0–366; 0 = only today). Default window
**30 days**. Existing workspaces start **switched off** (unchanged behaviour on upgrade) until an administrator turns
the control on; workspaces provisioned by the platform operator after V102 start **on, 30 days**; the demo workspace
is switched on (30 days) by its V102 demo seed.

| Method and path | Who | Body | Answer |
|---|---|---|---|
| `GET /backdating/settings` | ADMIN, FINANCE, SALES | — | `{enabled, windowDays, windowStart, today, defaultWindowDays, updatedAt, updatedByName}`; `windowStart` is null while off |
| `POST /backdating/settings` | ADMIN | `{enabled, windowDays}` (`windowDays` 0–366, required) | the settings as above; audited `BACKDATING_WINDOW_UPDATED` with before/after |
| `GET /backdating/requests?status=&mine=&limit=&before=` | ADMIN, FINANCE, SALES | — | keyset page `{items, next}`, newest first; FINANCE and ADMIN see all requests within their access, SALES only their own POS requests (`mine=true` narrows anyone to their own); `status` one of the states below; `limit` 1–200 (default 50) |
| `POST /backdating/requests` | ADMIN, FINANCE, SALES | `{documentType, subjectId?, postingDate, reason}` | the request (`status: REQUESTED`) |
| `POST /backdating/requests/{id}/approve` | ADMIN, FINANCE; never the requester | — | the request (`APPROVED`) |
| `POST /backdating/requests/{id}/reject` | ADMIN, FINANCE; never the requester | `{reason}` | the request (`REJECTED`) |
| `POST /backdating/requests/{id}/cancel` | the requester | — | the request (`CANCELLED`) |

Every POST needs CSRF and an `Idempotency-Key`. The same user repeating the same command and body with the same key
receives the stored answer while still authorized. Reuse by another user cannot return that answer.

**Access.** ADMIN and FINANCE can request approvals for financial postings. ADMIN and SALES can request POS session
close approvals. Requests, decisions, lists and state respect the workspace's subscribed modules and the viewer's
current warehouse access to a session's register. The inventory-only account restriction still returns 403 before
these handlers run. Inaccessible records return 404. A receipt subject must be a customer.
The `documentTypes` list on settings includes the types the current user can request.

**Request row** (`items[]` and every command answer): `id`, `document_type`, `subject_id` (nullable), `subject_label`
(the document number, customer or supplier name the server resolved; nullable), `posting_date`, `window_start` and
`window_days` when requested, `reason`, `status`, `requested_by`, `requested_by_name`, `requested_at`, `approved_by_name`,
`approved_at`, `rejected_reason`, `used_reference` (the posted document's number), `used_at`, `used_by_name`,
`cancelled_at`, `source` (`REQUEST`, or `DOCUMENT_APPROVAL` for a posting covered by its own independent approval,
see below), and for the reader: `can_approve` (an approver who is not the requester, while `REQUESTED`) and
`can_cancel` (the requester, while `REQUESTED` or `APPROVED`).

**States.** `REQUESTED` → `APPROVED`, `REJECTED` or `CANCELLED`; `APPROVED` → `USED` or `CANCELLED`. `USED`,
`REJECTED` and `CANCELLED` are final. Requests are never deleted or edited (database trigger).

**Request rules** (409 with the reason in `detail` unless stated): `postingDate` must be before the current window
start ("No approval is needed …") and inside an open period and fiscal year; the control must be on; one open
(`REQUESTED` or `APPROVED`) request per requester, document type, subject and date; `subjectId`, when given, must be
a record of this workspace of the kind the document type names (404 otherwise); `reason` 5–400 characters after
trimming (400). `documentType` and its subject:

| `documentType` | Posting it covers | `subjectId` |
|---|---|---|
| `MANUAL_JOURNAL` | a manual journal that posts on submit (its approval policy needs no second person) | the journal |
| `JOURNAL_REVERSAL` | `POST /accounting/entries/{id}/reverse` on a chosen date | the entry reversed |
| `CUSTOMER_INVOICE` | posting an invoice draft | the invoice |
| `CUSTOMER_CREDIT_NOTE` | issuing a credit note | the invoice credited |
| `CUSTOMER_RECEIPT` | recording a receipt | the customer |
| `RECEIPT_ALLOCATION` | applying a receipt's advance | the receipt |
| `RECEIPT_REVERSAL` | reversing a receipt | the receipt |
| `CUSTOMER_REFUND` | refunding a receipt's advance | the receipt |
| `REFUND_REVERSAL` | reversing a customer refund | the refund |
| `CUSTOMER_WRITE_OFF` | one customer write-off that posts on submit | the write-off |
| `CUSTOMER_WRITE_OFF_BATCH` | one small-balance batch of customer write-offs | omit |
| `WRITE_OFF_REVERSAL` | reversing a customer write-off | the write-off |
| `SUPPLIER_PAYMENT` | a supplier payment that posts on submit | the payment |
| `SUPPLIER_WRITE_OFF` | one supplier write-off that posts on submit | the write-off for an existing draft, empty for create-and-submit |
| `SUPPLIER_WRITE_OFF_BATCH` | one batch of supplier write-offs | omit |
| `SUPPLIER_REFUND` | recording a supplier refund | the payment or debit note refunded |
| `POS_SESSION_CLOSE` | a POS manager's review that posts an earlier day's session close | the session |

A request without `subjectId` covers one posting of that type and date by the requester, for any accessible subject.
The posting refusal names the subject when one exists. A supplier write-off created and submitted in one command has
no persistent ID if the command rolls back. The requester uses an empty subject for this case.

A single write-off approval, including one with an empty subject, cannot authorize a batch. The two batch types
require an empty subject (400 if an ID is supplied). A batch approval covers the automatically posted members of one
bulk command by the requester on that date. It does not identify specific invoices or set an amount limit. Members
requiring independent document approval still follow that process. If all members await separate approval, the batch
consumes no backdating approval.

A POS review with no journal consumes no approval. A recovery review still requires today's period and fiscal year
to be open even for an empty drawer. A refusal leaves the shift in review.

**Using an approval.** No posting command changes. When a covered command's date is before the window start, the
server looks for an `APPROVED` request of the **same requester** (the signed-in user posting), document type and
posting date whose subject is the posting's subject or empty (an exact subject first, then the oldest approval). It
marks it `USED` with the posted document's number in the same transaction (audited `BACKDATING_APPROVAL_USED`), so one
approval covers one posting; an idempotent replay of that posting answers from its key and uses nothing. Without
one the command is refused:

```json
HTTP 409 application/problem+json
{"code": "BACKDATING_APPROVAL_REQUIRED",
 "detail": "This customer receipt is dated 2026-10-01, before the backdating window that starts on 2026-11-18 (30 days). Ask a finance user or an administrator other than you to approve a backdating request, then post again.",
 "documentType": "CUSTOMER_RECEIPT", "subjectId": "…", "subjectLabel": "Ceylon Beverage Industries",
 "postingDate": "2026-10-01", "windowStart": "2026-11-18", "windowDays": 30,
 "pendingRequestId": null}
```

`pendingRequestId` names the caller's open `REQUESTED` request for the same posting (the `detail` then says it is
waiting for approval). Nothing of the refused command is written; retry it with the same or a new `Idempotency-Key`
after the approval.

**Postings covered by their own independent approval.** Manual journals, customer write-offs, supplier payments and
supplier write-offs that wait for a second person under their approval policy (FINANCE and ADMIN approvers only, never
the creator, editor or submitter) need no separate request: when such an approval posts a backdated document, the
server records a `USED` row with `source: DOCUMENT_APPROVAL` (requester = the submitter, approver = the approving user)
and audits `BACKDATING_APPROVED_WITH_DOCUMENT`. The same documents posted on submit by policy need a request.

**Approve and reject.** 403 for other roles; 404 for a request of another workspace; 409 with `code`
`BACKDATING_SELF_APPROVAL` for the requester (an administrator included); 409 unless `REQUESTED`; approving also
re-checks that the date is still inside an open period. A request stays valid until used or cancelled, even if the
window or the setting changes later.

**Errors.** 409 `BACKDATING_APPROVAL_REQUIRED` (above), 409 `BACKDATING_SELF_APPROVAL`, 403 roles, 404 other workspace,
409 other rules, 400 validation.

**Database last line.** A trigger on `journal_entries` refuses an entry dated before the window start of a workspace
with the control on unless the same transaction marked a matching approval `USED` and authorized that journal
reference. The trigger clears the permission after each entry. Closing entries and their reversals are exempt.
A refusal answers 409 with its message, like the period lock.

**`/api/state` key `backdating`** (order 10800; ADMIN, FINANCE and SALES): `enabled`, `window_days`, `window_start`,
`awaiting_approval` (all `REQUESTED`; FINANCE and ADMIN, else 0), `awaiting_my_approval` (those the viewer may approve),
`awaiting` (up to five of those, oldest first: `id`, `document_type`, `subject_label`, `posting_date`,
`requested_by_name`, `requested_at`), `my_requested` and `my_approved` (the viewer's own open requests).

**Audit actions:** `BACKDATING_WINDOW_UPDATED`, `BACKDATING_REQUESTED`, `BACKDATING_APPROVED`, `BACKDATING_REJECTED`,
`BACKDATING_CANCELLED`, `BACKDATING_APPROVAL_USED`, `BACKDATING_APPROVED_WITH_DOCUMENT`.

**Web.** Any refused write with `BACKDATING_APPROVAL_REQUIRED` opens a dialog that explains the window and lets the
user request the approval with a reason (or says the request is waiting). Accounting → Periods and Administration →
Periods show the window (administrators change it) and the requests (approve, reject, cancel). The attention center
lists requests waiting for the viewer's approval.

## MB-10e receipt recovery (V103 contract)

A printer failure never repeats, cancels or voids a posted sale. The sale is posted once by `POST /pos/sales` (its
`Idempotency-Key` replays the same receipt); printing its receipt is a separate, audited step that never calls the
completion again. The browser cannot tell a printed page from a cancelled dialog or an offline printer, so the cashier
confirms what came out of the printer.

**Print status of the original receipt** (on the sale; `GET /pos/sales/{id}`, `GET /pos/lookup`, `POST /pos/sales` and
the commands below carry it in `sale`):

| Field | Meaning |
|---|---|
| `receipt_status` | `PENDING` (posted, the original receipt not confirmed yet), `PRINTED` (the cashier confirmed it printed) or `NOT_PRINTED` (closed without a receipt). `null` for sales posted before V103 (not tracked; they print copies only). |
| `print_attempts` | How many times the original was sent to the printer (0 until the first print). |
| `receipt_resolved_at`, `receipt_resolved_by` | When and by whom it became `PRINTED` or `NOT_PRINTED` (null while `PENDING`). |

`POST /pos/sales/{id}/print` (TILL roles: a cashier their own receipts, managers any receipt of a register in scope;
CSRF and `Idempotency-Key`; a replay with the same key answers the first result) with `{action, reason?}`:

| `action` | Allowed when | Effect | Audit |
|---|---|---|---|
| `PRINT` | `PENDING` | `print_attempts` + 1; answers the printable receipt with `copy: false` and `print_attempt` (the new count). Attempt 2 and later print **REPRINT** and the attempt number (an earlier attempt may have printed after all, so two papers never look like two sales). | `POS_RECEIPT_PRINT_RETRIED` from attempt 2 |
| `PRINTED` | `PENDING` with `print_attempts >= 1` | `receipt_status` = `PRINTED` | none (the row records it) |
| `NO_RECEIPT` | `PENDING` | `receipt_status` = `NOT_PRINTED` (`reason` optional, at most 200 characters) | `POS_RECEIPT_NOT_PRINTED` when a print was attempted (a printer problem), with the reason; none when the customer simply wanted no receipt |

- Every action answers the receipt (`{copy, sale, lines, tenders, tax, returns, snapshot}`); only `PRINT` adds
  `print_attempt`.
- 409 `RECEIPT_RESOLVED` (with `receipt_status`) when the original is already `PRINTED` or `NOT_PRINTED`, was posted
  before V103, or the sale was voided: print a copy with `POST /pos/sales/{id}/reprint` (`copy: true`, "COPY",
  `POS_RECEIPT_REPRINTED`, unchanged). 409 when the sale's session is counted (REVIEW or CLOSED): copies only. 409
  `PRINTED` before any `PRINT`. 400 for an unknown action or a reason over 200 characters. 404 for a receipt the actor
  may not read.
- Not session-bound in the V101 sense: an open shift of an earlier business date (after midnight) still prints and
  confirms its receipts; only selling waits for the shift recovery.
- The print status never changes the sale, its stock, tenders, journal, receipt number or `status`. A database trigger
  allows only `PENDING` → `PRINTED` or `NOT_PRINTED`, a rising `print_attempts` while `PENDING`, and the resolution
  fields once.

`GET /pos/till` adds, for the caller's own open session on the register (also an earlier-day one):

- `unprinted_receipt`: the latest `PENDING` sale of that session that is not voided, `{id, number, total_amount,
  change_amount, completed_at, print_attempts}`, or `null`;
- `unprinted_receipts`: how many such sales the session has.

The till shows "Sale … saved · receipt not printed" with **Print receipt** / **Retry print**, **It printed** (after an
attempt) and **No receipt**, recovers it after a reload or on another device from these fields, and asks for it to be
resolved before the next payment. Pending completions (V84 offline key) keep priority: the till confirms the payment
with its key first, which replays the same receipt.

## Retail item types and kits (V104 contract)

Bakery POS Phase 2, product slice, and MB-6a item types, for the pilot bakery and celebration-supplies shop.

**Types.** Next to `RAW_MATERIAL`, `SEMI_FINISHED`, `FINISHED_GOOD`, `PACKAGING` and `SPARE_PART`:

| Type | Stock | At the till |
|---|---|---|
| `TRADING_GOOD` | Stocked, valued in `RAW_INVENTORY` | Issued FEFO, COGS like any stocked item |
| `CONSUMABLE` | Stocked, valued in `RAW_INVENTORY` | Same; sold by weight, volume or count |
| `SERVICE`, `NON_STOCK`, `DIGITAL` | None: no lots, stock movements, counts, COGS or BOM use | Revenue and output tax only; a return restocks nothing |
| `KIT` | None of its own; whole-number base unit; a list of stocked components | Issues each component FEFO; COGS = the components' issue cost, credited to each component's inventory account; returns and post-voids restore the components |
| `MADE_TO_ORDER` | None | Only through a `CAKE` pickup order (no stock held at booking); collection posts revenue and tax, no COGS; a direct sale or a `RESERVATION` booking answers 409 |

**Item fields** (create, `/items/{id}/retail`, reads): `brand` (1–80), `primarySupplierId` (a `SUPPLIER` partner;
404 for another workspace's, 409 for a customer or a newly chosen inactive supplier), `supplierSku` (1–60, needs the
supplier), `storageCondition` `AMBIENT` (default) / `CHILLED` / `FROZEN`, `reorderPoint` (stocked types only, not
below `reorderLevel` = minimum/safety stock; null reorders at the minimum), `soldAtPos` (default true), `purchasable`
(default true; never true for `FINISHED_GOOD`, `KIT`, `MADE_TO_ORDER`). Types without stock keep `reorderLevel` and
`reorderQuantity` at 0 (409). Subcategories are child categories (`/item-categories` with `parentId`); reads add
`top_category` and `subcategory`. Retail changes are audited `ITEM_RETAIL_UPDATED` with before/after values.

**Type change** `POST /items/{id}/type` `{type}` (PLANNER; key action `item-type:{id}`). Refused with 409 and the
reason when the item is a variant, has stock movements, is on an open pickup order or a parked/resumed till sale, is a
kit with components, is a kit component and the new type has no stock, or has any document or posting reference
(price-book entries and quick keys do not count); to `KIT` needs a whole-number base unit. A type without stock clears
the planning levels, `FINISHED_GOOD`/`KIT`/`MADE_TO_ORDER` clear `purchasable`; both are listed in `changes` and in
the `ITEM_TYPE_CHANGED` audit event. The database refuses the same change outside the API.

**Kits** `POST /items/{id}/kit` `{components:[{itemId, quantity}]}` (PLANNER; up to 30; replaces the list).
`quantity` is component base units per kit base unit, at the component unit's precision; components are active,
stocked, distinct and not the kit; audit `ITEM_KIT_UPDATED`. While a kit has components its type and unit are fixed,
and a component keeps its unit and a stocked type. The till checks each component's stock and names the component
and kit in a 409 response. Catalog availability counts the whole kits the register warehouse can make from released,
unexpired components, excluding reservations and recall holds. A receipted return restores each component's share
of what the receipt issued, with the final return restoring the remainder. `QUARANTINE` creates one quarantine lot
per component. A return without a receipt quarantines the current components at standard cost.

**Till availability.** Catalog search and till quick keys exclude items with `soldAtPos` false. Barcode scans and
pricing return 409 with "is not sold at the till" for those items. Pricing applies to quotes, checkout, parked carts,
and pickup bookings. `purchasable` is recorded and shown. Procurement enforcement is pending.

**Units (P0.4).** Prices are whole cents per selling unit: sell decimal kilograms at a per-kg price, or grams at a
per-gram price of at least one cent (0.85 per g = 850 per kg). A quantity with more decimals than its unit allows, or
part of a piece, answers 409. A pack base unit cannot be split into singles (sell singles from a `pcs` base unit with
a `box` conversion instead).

## MB-6d item suppliers and reorder (V111 contract)

Multiple suppliers per item, per-warehouse min/max/reorder point, reorder suggestions grouped by preferred supplier,
one-way substitutions, compatibility and item lifecycle. Package `lk.dexlanka.erp.sourcing`. Paths are under `/api`.
Every write is a `POST` with JSON (bodiless commands send `{}`), the CSRF token and an `Idempotency-Key`; a retry with
the same key and body replays the first answer, the same key with another body or target is 409. Everything is
tenant-scoped: another workspace's item, supplier, warehouse or entry is 404. Quantities are **base units** of the
item unless named `purchase`; decimals follow the usual `@Digits(12,6)` rule (400 beyond). Response rows use
snake_case columns; top-level keys are camelCase. Warehouse-scoped accounts cannot call these routes (403
`WAREHOUSE_SCOPE_REQUIRED`, like every unreviewed route).

**Roles.** Reads: ADMIN, PLANNER, WAREHOUSE (`/items/**` = Products page, `/purchases/**` = Purchasing page; the
read-access table already covers both). Writes: supplier links and stock levels PLANNER or WAREHOUSE (the purchasing
and inventory roles); substitutes, compatibility and lifecycle PLANNER (item master). ADMIN passes every check. Other
roles (FINANCE included) get 403. WAREHOUSE may move the preferred flag, which changes the item's primary supplier
although the retail form is PLANNER-only; this is kept on purpose (WAREHOUSE already picks the supplier of every
purchase order it raises) and is an owner decision to revisit.

### Reads

| Method | Path | Answer |
|---|---|---|
| GET | `/items/{id}/sourcing` | `{item, suppliers, stockLevels, substitutes, substituteFor, compatibility, lifecycleHistory, currency, openPurchaseLines}` for one item (fields below). `currency` is the workspace currency; `openPurchaseLines` counts lines of the item on DRAFT, SUBMITTED, APPROVED or PARTIAL purchase orders |
| GET | `/items/stock-levels?warehouseId=&q=&belowOnly=&limit=50&after=` | Paged `{items, next}` of every stock-level row (sorted by SKU, then warehouse code). Rows: `id, item_id, sku, name, uom, lifecycle_status, warehouse_id, warehouse_code, warehouse` (display name)`, min_qty, reorder_point, max_qty, reorder_qty, on_hand, reserved, available, below_reorder_point, updated_at`. `q` searches SKU/name; `belowOnly=true` keeps rows whose `available` is at or below `reorder_point` (on hand only, see suggestions for the full position); `limit` 1–200; pass `next` back as `after` |
| GET | `/items/compatibility/search?q=&limit=50` | `{items}`: compatibility entries whose model text, or compatible item's SKU/name, matches `q` (1–80 chars, case-insensitive); rows `id, item_id, sku, name, lifecycle_status, model, compatible_item_id, compatible_sku, compatible_name` |
| GET | `/purchases/reorder-suggestions?warehouseId=&supplierId=&includePhaseOut=false&limit=500` | Reorder suggestions grouped by supplier (below); at most `limit` lines (1–2000, default 500) |

`item`: `id, sku, name, type, uom, unit_decimals, stocked, purchasable, active, standard_cost, lead_time_days,
lifecycle_status, lifecycle_reason, lifecycle_replacement_id, lifecycle_replacement_sku, lifecycle_replacement_name,
lifecycle_changed_at, lifecycle_changed_by_name`.

`suppliers[]` (preferred first, then supplier name): `id, supplier_id, supplier, supplier_active, supplier_item_code,
purchase_unit, purchase_factor` (base units in one purchase unit), `pack_size` (purchase units per supplier pack),
`min_order_qty` (purchase units), `agreed_price` (per purchase unit, may be null), `currency, lead_time_days,
preferred, notes, last_price, last_unit, last_price_at, last_order_number` (the latest line of a non-draft,
non-cancelled purchase order from this supplier for the item, read-only), `created_at, updated_at`.

`stockLevels[]` (by warehouse code): `id, warehouse_id, warehouse_code, warehouse, min_qty, reorder_point, max_qty,
reorder_qty, on_hand, reserved, available, updated_at`. Stock is counted on `RELEASED` and `QUARANTINE` lots of that
warehouse (rejected lots never count); `available = on_hand - reserved`.

`substitutes[]` (by priority, then SKU): `id, substitute_item_id, sku, name, uom, priority, notes, lifecycle_status,
active, available` (released stock less reservations, all warehouses). `substituteFor[]`: `id, item_id, sku, name,
priority` — the items this item may replace.

`compatibility[]`: `id, compatible_item_id, sku, name, model, notes, created_at` — an item link is listed on both items
(`compatible_item_id` is always the *other* item); a model entry has `compatible_item_id = null` and `model` set.

`lifecycleHistory[]` (newest first, at most 20): `id, from_status, to_status, reason, replacement_item_id,
replacement_sku, changed_by_name, changed_at`.

### Reorder suggestions

`GET /purchases/reorder-suggestions` answers `{asOf, currency, groups, lineCount, totalLineCount, truncated, skipped}`.
`lineCount` counts the lines returned; when more than `limit` were due, the first `limit` in answer order (supplier
groups, then SKU and warehouse code) are returned, `truncated` is true and `totalLineCount` says how many were due
(a cut group's `line_count` and `estimated_value` cover its returned lines).

- `groups[]`: `{supplier_id, supplier, line_count, estimated_value, lines}`, sorted by supplier name; the group with
  `supplier_id = null` (no supplier known) comes last. `estimated_value` sums the lines' `estimated_value` (always in
  the workspace currency, from `po_unit_cost`).
- `skipped`: `{phase_out, discontinued, blocked, inactive, not_purchasable}` = rows at or below their reorder point
  that were left out (PHASE_OUT only when `includePhaseOut` is not true).
- Filters: `warehouseId` keeps that warehouse's rows; `supplierId` keeps lines whose resolved supplier is that one.

**Levels used.** An item with V111 stock-level rows is planned per warehouse (`scope: "WAREHOUSE"`). An item without
any keeps the item-level V4/V104 fields — `reorder_level` (min), `reorder_point` (null = min), `reorder_qty` — across
all warehouses (`scope: "ITEM"`, `warehouse_id = null`), when its reorder point or minimum is above zero. Rows of an
inactive warehouse are not planned.

**Math (per row).** `on_hand`, `reserved` as above; `available = on_hand - reserved`. Purchase orders carry no
warehouse, so the item's open purchase quantity (`base_quantity - received` of its lines) is shared over its warehouse
rows in warehouse-code order, each row taking up to `target - available` (target = `max_qty`, else
`reorder_point + reorder_qty`): APPROVED/PARTIAL first into `on_order`, then DRAFT/SUBMITTED into `pending`.
`position = available + on_order + pending`. A row is suggested when `position <= reorder_point` and the raw quantity
is above zero. Raw quantity = `max_qty - position` when a maximum is set, else the larger of `reorder_qty` and the
shortfall (an item-level row with `reorder_qty` 0 orders the shortfall). With a supplier link it is then at least
`min_order_qty x purchase_factor` and rounded **up** to whole supplier packs (`pack_size x purchase_factor` base
units); without a link it is rounded up to the unit's decimals. A preferred link whose supplier is inactive is passed
over for the item's next link with an active supplier (oldest first; `supplier_source: "ALTERNATE"`, with that link's
terms), then the V104 primary supplier if active. A link whose purchase unit has no conversion left keeps its supplier
but none of its unit, pack, minimum or agreed price (the line is planned in the base unit) and says so in
`link_warning`.

`lines[]`: `key` (`item_id:warehouse_id` or `item_id:*`), `item_id, sku, name, uom, lifecycle_status, scope,
warehouse_id, warehouse_code, warehouse, on_hand, reserved, available, on_order, pending, item_on_order, item_pending,
position, min_qty, reorder_point, max_qty, reorder_qty, below_min` (position below `min_qty`), `shortfall`
(`reorder_point - position`, at least 0), `suggested_quantity` (base), `supplier_id, supplier, supplier_source`
(`PREFERRED` link, `ALTERNATE` link, `PRIMARY` = the V104 item field when no link has an active supplier, or null),
`supplier_link_id, supplier_item_code, link_warning` (null, or why the link's terms were not used), `purchase_unit, purchase_factor, pack_size, min_order_qty, suggested_purchase_quantity` (in
`purchase_unit`), `unit_price` (per purchase unit), `price_source` (`AGREED`, `LAST` purchase price, or `STANDARD` cost
x factor), `currency, po_unit_cost` (the price when `currency` is the workspace currency, else the last purchase price,
else standard cost x factor),
`estimated_value` (`suggested_purchase_quantity x po_unit_cost`), `lead_time_days` (link, else item), `expected_date`
(today + lead time, Asia/Colombo).

**Creating draft purchase orders** uses the existing command, one call per group: `POST /purchases/orders` with
`{supplierId: group.supplier_id, supplierReference: null, dueDate: <latest expected_date>, notes: "From reorder
suggestions <asOf>", lines: [{itemId, quantity: suggested_purchase_quantity, unit: purchase_unit, unitCost:
po_unit_cost, expectedDate: expected_date}]}` (merge lines of the same item by adding their purchase quantities).
The new drafts count as `pending` on the next read, so the same shortage is not suggested twice.

### Writes

| Path | Body | Rules (409 unless noted) | Answer, audit |
|---|---|---|---|
| `/items/{id}/suppliers` | `SupplierLink` | Item purchasable (not `FINISHED_GOOD`, `KIT`, `MADE_TO_ORDER`, nor `purchasable = false`); supplier is an active `SUPPLIER` partner; one link per supplier and item; `purchaseUnit` is the base unit or a conversion of the item flagged for purchase. The item's first link is always preferred; `preferred: true` moves the flag from the old link | `{id, itemId, supplierId, preferred, preferredLinkId}`; `ITEM_SUPPLIER_LINKED` |
| `/items/{id}/suppliers/{linkId}` | `SupplierLink` | Same rules; `supplierId` must stay the link's supplier; `preferred: false` on the preferred link is refused ("mark another supplier preferred instead") | same; `ITEM_SUPPLIER_UPDATED` (before/after) |
| `/items/{id}/suppliers/{linkId}/preferred` | `{}` | — (already preferred: answers unchanged) | same; `ITEM_SUPPLIER_PREFERRED` |
| `/items/{id}/suppliers/{linkId}/remove` | `{}` | Removing the preferred link promotes the oldest remaining link | `{id, removed: true, preferredLinkId}`; `ITEM_SUPPLIER_REMOVED` |
| `/items/{id}/stock-levels` | `StockLevel` | Item is a stocked type; warehouse of the workspace and active; `minQty >= 0`; `reorderPoint >= minQty`; `maxQty >= reorderPoint` and `> 0` when set; `maxQty` or `reorderQty` (> 0) is required. Sets (creates or replaces) the item+warehouse row | `{id, itemId, warehouseId, created}`; `ITEM_STOCK_LEVEL_SET` (before/after) |
| `/items/{id}/stock-levels/{warehouseId}/remove` | `{}` | The row exists (404 otherwise) | `{id, removed: true}`; `ITEM_STOCK_LEVEL_REMOVED` |
| `/items/{id}/substitutes` | `Substitute` | Not the item itself; one entry per pair; the substitute is active and neither DISCONTINUED nor BLOCKED. One-way: B substituting A says nothing about A substituting B | `{id}`; `ITEM_SUBSTITUTE_ADDED` |
| `/items/{id}/substitutes/{entryId}` | `Substitute` | `substituteItemId` must stay the entry's; changes `priority`, `notes` | `{id}`; `ITEM_SUBSTITUTE_UPDATED` |
| `/items/{id}/substitutes/{entryId}/remove` | `{}` | — | `{id, removed: true}`; `ITEM_SUBSTITUTE_REMOVED` |
| `/items/{id}/compatibility` | `Compatibility` | Exactly one of `compatibleItemId` (not the item; a pair is stored once whichever side adds it) and `model`; no duplicate (model compared case-insensitively) | `{id}`; `ITEM_COMPATIBILITY_ADDED` |
| `/items/{id}/compatibility/{entryId}/remove` | `{}` | The entry names this item on either side | `{id, removed: true}`; `ITEM_COMPATIBILITY_REMOVED` |
| `/items/{id}/lifecycle` | `Lifecycle` | `status` differs from the current one; `reason` required for PHASE_OUT, DISCONTINUED and BLOCKED; `replacementItemId` only for PHASE_OUT/DISCONTINUED, another active item that is ACTIVE | `{id, status, previousStatus, openPurchaseLines}` (open lines stay valid and are still received); `ITEM_LIFECYCLE_CHANGED` (before/after) |

Bodies (camelCase; never rename or reorder — they are hashed for idempotency):

- `SupplierLink {supplierId (required), supplierItemCode (<= 60), purchaseUnit (<= 20; default the base unit),
  packSize (> 0; default 1), minOrderQty (>= 0; default 0), agreedPrice (>= 0, nullable), currency (`^[A-Z]{3}$`;
  default the workspace currency), leadTimeDays (0–365; default the item's lead time), preferred (boolean, nullable),
  notes (<= 400)}`.
- `StockLevel {warehouseId (required), minQty (required, >= 0), reorderPoint (nullable = minQty), maxQty (nullable),
  reorderQty (nullable)}`.
- `Substitute {substituteItemId (required), priority (1–99; default 1), notes (<= 400)}`.
- `Compatibility {compatibleItemId, model (<= 120), notes (<= 400)}`.
- `Lifecycle {status (ACTIVE | PHASE_OUT | DISCONTINUED | BLOCKED), reason (<= 400), replacementItemId}`.

Idempotency actions: `item-supplier-add:{itemId}`, `item-supplier-edit:{linkId}`, `item-supplier-preferred:{linkId}`,
`item-supplier-remove:{linkId}`, `item-stock-level:{itemId}`, `item-stock-level-remove:{itemId}:{warehouseId}`,
`item-substitute-add:{itemId}`, `item-substitute-edit:{entryId}`, `item-substitute-remove:{entryId}`,
`item-compatibility-add:{itemId}`, `item-compatibility-remove:{entryId}`, `item-lifecycle:{itemId}`.

**Exactly one preferred supplier.** An item with supplier links always has exactly one preferred link (a partial
unique index plus a deferred constraint trigger checked at commit). The preferred link is written through to the
V104 item fields `primary_supplier_id` and `supplier_sku` (cleared when the last link is removed). The migration
creates a preferred link for every item that already has a V104 primary supplier, and the other direction is kept too:
when the item form (`POST /items/{id}/retail`), item create (`POST /items`) or the product import sets the primary
supplier, that supplier's link (created in the base unit, workspace currency and item lead time when missing) becomes
the preferred one and takes the supplier SKU as its code (`ITEM_SUPPLIER_LINKED` or `ITEM_SUPPLIER_PREFERRED`).
Clearing the primary supplier of an item with links is a 409 ("SKU … has 2 supplier links; choose the preferred
supplier on its Suppliers & reorder tab, or remove the links there before clearing the primary supplier"). Adding the
first link to an item that still names only a V104 primary supplier first creates the link for that supplier, so the
primary supplier is never replaced silently.

**Purchase units in use.** A unit conversion a link buys in keeps its factor and purchase flag: changing either, or
removing the conversion (`POST /items/{id}/conversions`, `.../conversions/{unit}/remove`), is a 409 ("SKU RM-001 is
bought in bag from Lanka Polymer Traders; change that supplier link's purchase unit first"). The sales flag may change.

### Lifecycle rules

`items.lifecycle_status` (default `ACTIVE`) appears wherever reads return whole item rows: `/api/state` `items`,
`/lookups/items`, and `/items/{id}/sourcing`. The reason, replacement and who changed it (`lifecycle_reason`,
`lifecycle_replacement_id`, `lifecycle_changed_at`, `lifecycle_changed_by`) are only on the sourcing panel. The web
shows the badge on the product drawer, the sourcing tab, the stock-level list and the reorder screen; purchase, sales
and till screens show the server's 409 `detail` when a line is refused (no separate warning before it).

| | ACTIVE | PHASE_OUT | DISCONTINUED | BLOCKED |
|---|---|---|---|---|
| New purchase-order lines (drafts included; a draft edit keeps a line it already had); submitting or approving an order with the item | yes | yes | **409** | **409** |
| Material-planning drafts (`POST /purchases/recommendations`) | yes | yes | left out, listed in `skipped` | left out, listed in `skipped` |
| Receiving, invoicing, returning lines already approved | yes | yes | yes | yes |
| Reorder suggestions | yes | only with `includePhaseOut=true` | no | no |
| New sales-order lines (a draft edit keeps a line it already had); confirming an order; dispatching a line | yes | yes | yes, sell-through | **409** |
| Till: quote, sale, parked cart, pickup booking and collection (a kit also when a component is blocked) | yes | yes | yes | **409** |
| Customer and POS returns | yes | yes | yes | yes |
| Chosen as a new substitute or replacement | yes | substitute only | no | no |

The services check draft lines, sales confirmation and dispatch and the till cart; database triggers cover every line
of an order past DRAFT, submitting and approving, and every till line, share-locking the item so a concurrent
lifecycle change waits. The `detail` reads the same on either path, for example: "SKU RM-001 is discontinued; it cannot
be put on new purchase orders", "Purchase order PO-0007 has SKU RM-001, which is blocked; remove the line before the
order is approved", "Sales order SO-0012 has SKU FG-001, which is blocked; remove the line before the order is
confirmed", "SKU FG-001 is blocked; it cannot be dispatched", "SKU FG-001 is blocked; it cannot be sold", "SKU TG-CARD
in kit KT-HAM is blocked; the kit cannot be sold". A pickup booked before its item was blocked is not collected; cancel
it to return the advance.

**Other endpoints touched.** `POST /purchases/recommendations` answers `{purchases, count, skipped}`; `skipped[]` is
`{itemId, sku, lifecycleStatus, reason}` for each discontinued or blocked material left out (the rest is still drafted;
`count` may be 0). Its supplier, and `GET /purchases/sources`' `supplier_id`, is the item's preferred link, else its
next link with an active supplier, else the active supplier it was last ordered from; `sources` rows add
`lifecycle_status`.

**Field access.** `agreed_price`, `last_price` and `estimated_value` are purchase prices (EP-1a `PURCHASE_PRICE`:
ADMIN, FINANCE, PLANNER, WAREHOUSE), and so is `unit_price` on `/purchases/reorder-suggestions` (elsewhere it is a
customer price).

### `/api/state` key (order 11700)

`replenishment` (ADMIN, PLANNER, WAREHOUSE): `{below_reorder_point, below_min, without_supplier, phase_out_items,
discontinued_items, blocked_items}` — one SQL aggregate per state call. The rows are the planning rows above (stock-level
rows of active warehouses, else item-level fields) of active, purchasable ACTIVE items; `below_reorder_point` counts
those whose **available** stock (on hand less reserved, before open purchase orders) is at or below the reorder point,
`below_min` those below the minimum, `without_supplier` those with no link or V104 primary supplier that is active. The
reorder screen nets the open orders, so it may list fewer lines. Lifecycle counts are of active items.

**Changes after the review (on `mb6d-v111`):** `limit`, `totalLineCount`, `truncated`, `link_warning` and
`supplier_source: "ALTERNATE"` on the suggestions; inactive warehouses not planned; the state key reduced to cheap
counts (`supplier_groups` and `top` removed); the V104 primary-supplier sync, the purchase-unit guard and the lifecycle
rows above; `skipped` on planning drafts; the field-access classes. No existing name changed.

**Changes after the first contract commit (06a74a5), names unchanged:** the stock-level list rows are spelled out
above (they always carried `sku`, `name`, `uom`, `warehouse`); the raw quantity without a maximum is the larger of
`reorder_qty` and the shortfall; `po_unit_cost` for a foreign-currency agreed price falls back to the last purchase
price before the standard cost; a group's `estimated_value` sums all its lines; packs and minimum order apply only with
a supplier link. Every refusal in the tables above is a 409 `application/problem+json` whose `detail` is the sentence
quoted (business rules) or the database trigger's message (lifecycle); PHASE_OUT never refuses anything.
## MB-6b serial numbers and warranty (V112 contract)

MB-6b (R2 electronics): serial/IMEI tracking — one unit, one location, unique per item, sold once — with warranty
terms per item and a warranty registration per sale. Package `lk.dexlanka.erp.serials`; every route is under `/api/serials`,
every write takes an `Idempotency-Key` and answers 403 (role), 404 (another workspace's record) and 409 (rule).
JSON names below are stable.

**Unit statuses.** `IN_STOCK` (in a warehouse, sellable), `RESERVED` (assigned to a draft stock transfer), `SOLD`
(one open sale; keeps the lot it was sold from), `RETURNED` (back from a customer, awaiting inspection), `DEFECTIVE`
(in a warehouse, not sellable), `SCRAPPED` (final). Allowed moves: `IN_STOCK → RESERVED | SOLD | DEFECTIVE | SCRAPPED`;
`RESERVED → IN_STOCK` (transfer posted, cancelled or reassigned); `SOLD → RETURNED` (till return) or `→ IN_STOCK`
(post-void of the receipt); `RETURNED → IN_STOCK | DEFECTIVE` (inspection); `DEFECTIVE → IN_STOCK | SCRAPPED`. The
database refuses every other change, deleting a unit and changing its item or serial; the event history is append-only.

**Units follow lots.** Every unit belongs to one lot of its item (`lot_id`, never null) and, unless sold, sits in that
lot's warehouse (database trigger `serial_unit_place`). A unit changes lot only with a stock transfer (`RESERVED →
IN_STOCK`), a return or a post-void (`SOLD → …`); the stock it stands for moves the same way: a sale issues the units'
own lots, a transfer line moves units of its source lot, a return puts the units with the lots the stock went back to,
a post-void back to the lots it was sold from. A lot's **unregistered** stock is its on-hand quantity minus its units
that are not `SOLD`; a lot that received a transfer or a return already has units for that stock and takes no extra
serials. A `SCRAPPED` unit keeps counting against its lot until its stock is written off with an inventory adjustment.

**Serial format.** Serials are trimmed and upper-cased; `ANY` = 1–60 of `A–Z 0–9 . _ / -`; `IMEI` = exactly 15 digits
with a valid Luhn check digit (409 `"… is not a valid IMEI (15 digits, Luhn check)"`). A serial is unique per item in a
workspace (database unique index); for an item with the `IMEI` format the IMEI is unique across the whole workspace
(partial unique index `serial_units_imei`: the same handset cannot be registered under two SKUs; 409 `"IMEI … is
already registered to SKU …"`). A repeated serial in one request is a 409. An IMEI printed in digit groups
(`35 847211 000014 7`) is read as one serial.

### Item settings

`POST /api/serials/items/{itemId}/settings` (PLANNER; key action `serial-settings:{itemId}`)
`{serialTracked: boolean, serialFormat: "ANY"|"IMEI", warrantyMonths: 1–120 | null, warrantyType: "MANUFACTURER"|"SELLER" | null}`
→ `{itemId, serialTracked, serialFormat, warrantyMonths, warrantyType}`. Rules (409): tracking needs a stocked item type
(not `SERVICE`, `NON_STOCK`, `DIGITAL`, `KIT`, `MADE_TO_ORDER`) with a whole count base unit (a `COUNT` unit with
0 decimals, such as `pcs`); tracking is
switched off only while every unit of the item is `SCRAPPED` (a sold unit may still come back: 409 `"SKU … has
serial-tracked units in stock or sold; tracking stays on"`); `serialFormat` changes only while the
item has no units; `warrantyMonths` and `warrantyType` are both set or both null. Warranty terms apply to sales from
then on (a registration keeps the terms it was sold with). The columns `serial_tracked`, `serial_format`,
`warranty_months`, `warranty_type` appear on `items` rows (state `items`, item reads). Audit `ITEM_SERIAL_SETTINGS_UPDATED`
with before/after.

### Receiving: register serials on a lot

Receipts, opening stock and production output post their lots exactly as before; the serials are then registered
against the lot (best during the incoming inspection, before release):

`POST /api/serials/registrations` (WAREHOUSE; key action `serial-register:{lotId}`)
`{lotId, serials: [string] (1–500)}` → `{id, lotId, lotNumber, itemId, warehouseId, count, unregistered, units: [{id,
serial}]}`. A lot is registered in one go or in parts (a lot of more than 500 needs several): each call registers up
to the lot's unregistered stock, and `unregistered` is what is left after it. Rules (409): the lot's item is
serial-tracked; the lot is not `REJECTED` (a `QUARANTINE` lot takes serials, best during its incoming inspection, but
its units are not sold until it is released); it has stock on hand; **the count is at most its unregistered stock**
(`"Lot … has N pcs of SKU … without serial numbers: enter at most N, not K"`, or `"Lot …: all N pcs already have
serial numbers"`); every serial is valid for the item's format, new for the item and, for an IMEI, new in the
workspace. Units start `IN_STOCK` in the lot's warehouse with `lot_id` = the lot. Audit `SERIALS_REGISTERED`.

`GET /api/serials/pending-lots` (WAREHOUSE, PLANNER, QUALITY, SALES) → `{items: [{lot_id, lot_number, item_id, sku,
item_name, serial_format, warehouse_id, warehouse_name, quantity, registered, unregistered, source_type, lot_status,
created_at}]}`: lots of serial-tracked items (not `REJECTED`) with unregistered stock (up to 200, oldest first);
`quantity` is on hand, `registered` the units in the lot that are not sold.

### Transfers: choose the units that move

A stock transfer is created as before (`POST /api/inventory/transfers`); while it is a DRAFT the serials of each line
of a serial-tracked item are assigned, and posting moves them:

`POST /api/serials/transfers/{transferId}` (WAREHOUSE, PLANNER; key action `serial-transfer:{transferId}`)
`{lines: [{lineId, serials: [string]}]}` → `{transferId, lines: [{line_id, line_no, item_id, sku, serial_tracked,
serial_format, quantity, serials: [string]}]}`. The response (and the read below) lists **every** line of the transfer,
tracked or not; a tracked line without serials yet has `serials: []`.
Replaces the transfer's assignment: units released from it go back to `IN_STOCK`, the new ones become `RESERVED` for
the transfer. Rules (409): the transfer is a DRAFT; each line is of a serial-tracked item; serial count = the line's
quantity; each unit is `IN_STOCK` (or already reserved for this transfer) in the source warehouse **and in the line's
source lot** (`"Line N: serial … of SKU … is in lot L2, not in lot L1 of this line"`), of the line's item, named
once. Audit `TRANSFER_SERIALS_ASSIGNED`.

`GET /api/serials/transfers/{transferId}` → the same shape. **Posting** (`POST /api/inventory/transfers/{id}/post`)
refuses with 409 `"Line N: assign the serial numbers of SKU … before posting"` while a serial-tracked line is not fully
assigned, then moves each unit to the destination warehouse and the line's destination lot (`RESERVED → IN_STOCK`,
event `TRANSFERRED`). **Cancelling** the draft releases its units (`IN_STOCK`).

### Point of sale: sell and return serials

**Sale.** `PosCommands.Line` gains an optional last field `serials: [string]` (0–200; left out of JSON when null, so
existing idempotency hashes are unchanged) on `POST /api/pos/sales` (`cart.lines[]`; also kept with parked carts).
For a line of a serial-tracked item the serial count must equal the line's **base** quantity (entered quantity ×
the unit's factor: 2 of a `box` of 5 needs 10 serials; the till should convert before asking) and each serial must be
`IN_STOCK` in the register's warehouse; a line of an untracked item must not carry serials; a kit whose components
include a serial-tracked item is refused (sell the item on its own line). Each unit's **lot must be sellable**:
released (a `QUARANTINE` lot answers `"Line N: serial … of SKU … is in lot L, which is on quality hold (quarantine);
it cannot be sold until quality releases the lot"`; also `REJECTED`, expired and recall-held lots are refused), and the
line's stock is issued from the units' own lots, not by FEFO. Inside the checkout transaction each unit is locked (`FOR
UPDATE`), becomes `SOLD` (keeping its lot) and gets one open sale row; the partial unique index
`serial_sales_one_open` (one open sale per unit) makes a second sale of the same unit impossible even outside the API,
so two registers can never sell the same IMEI (the second checkout answers 409 `"Serial … of SKU … is already sold"`
and posts nothing). With item warranty terms the sale registers a warranty: `starts_on` = the receipt's business date,
`ends_on` = `starts_on` + `warrantyMonths` − 1 day (the last covered day), customer = the receipt's customer (walk-in:
none until linked).

**Pickup orders** (`POST /api/pos/pickups`) cannot hold a serial-tracked item or a kit containing one (409 `"SKU … is
serial-tracked: sell it at the till with its serial numbers; a pickup order cannot hold it"`): the serials are scanned
when the item is handed over, at the till.

**Till check.** `GET /api/serials/check?itemId=&serial=&warehouseId=` (every role that reads serials) → `{serial,
item_id, sku, found, unit_id, status, warehouse_id, warehouse_name, lot_id, lot_number, lot_status, expiry_date,
reserved_transfer_id, sellable, reason}`: one serial of one item, with no customer or receipt data, for the till's
scan and the transfer form. `sellable` = `IN_STOCK`, in `warehouseId` (when given), its lot released, not expired, not
on a recall hold; `reason` says why not in words (`"Its lot L is on quality hold (quarantine)."`); `found: false` with
`reason` `"Not registered for SKU …"`.

**What the till reads.** `serial_tracked` and `serial_format` are on the rows of `GET /api/pos/catalog`,
`GET /api/pos/scan`, the till's `quick_keys` (`GET /api/pos/till`) and on receipt lines. Receipt lines
(`POST /api/pos/sales` response, `GET /api/pos/sales/{id}`, `GET /api/pos/lookup`) also carry `factor`,
`base_quantity`, `serials` (every serial sold on the line) and `returnable_serials` (still sold on it: not yet returned
or voided), so a return can prefill them; lines without serials have empty lists.

**Return.** `PosCommands.ReturnLine` gains an optional last field `serials: [string]` (same rules, counted against the
returned base quantity) on `POST /api/pos/returns`; send the same `serials` to `POST /api/pos/returns/quote`, because a
receipted return's approval is bound to its lines. A returned line of a serial-tracked item that restocks (`ORIGINAL_LOT` or `QUARANTINE`) names
exactly its base quantity of serials; each unit must be `SOLD` — with a receipt, on that receipt line. The open sale is
closed (`RETURNED`), the warranty becomes `VOID` (reason `RETURNED`), and the unit becomes `RETURNED` **with the lot its
stock went back to** (its own lot when the stock went back there, otherwise another restocked lot of the line) and in
that lot's warehouse, until it is inspected: `ORIGINAL_LOT` puts it back in the lot it was sold from (also at another
register's warehouse), `QUARANTINE` in the return's new quarantine lot (it cannot go back `IN_STOCK` until quality
releases that lot). Further rules (409):
* a receipt line sold **before the item was tracked** (no serials recorded) is returned **without** serials (`"Line N:
  SKU … was sold before its serial numbers were tracked; return it without serial numbers"`); its stock goes back to
  the lot as unregistered stock;
* **without a receipt**, a serial still sold on a receipt is refused (`"Line N: serial … of SKU … was sold on receipt
  R; return it against that receipt"`), so a return cannot close another customer's sale; an unknown serial (a handset
  sold before tracking) is registered `RETURNED` on the return's lot (an IMEI already registered to another SKU is
  refused); a serial in stock is refused (`"… is in stock, not sold"`);
* a line that does not restock (or an untracked item) carries no serials.

**Post-void** (`POST /api/pos/sales/{id}/void`) puts the receipt's units straight back `IN_STOCK` in the lots they were
sold from (sale closed `VOIDED`, warranty `VOID`).

### Inspection, defects and scrap

`POST /api/serials/units/{unitId}/status` (WAREHOUSE, QUALITY, SALES; `SCRAPPED` and `DEFECTIVE → IN_STOCK` WAREHOUSE
and QUALITY only; key action `serial-status:{unitId}`) `{status: "IN_STOCK"|"DEFECTIVE"|"SCRAPPED", note: 3–400}` → the
unit row. Inspection of a `RETURNED` unit = `IN_STOCK` (resellable) or `DEFECTIVE`. A unit goes back `IN_STOCK` only
while its lot is released (409 `"Serial … is in lot L, which is on quality hold (quarantine): release the lot before
putting the serial back in stock"`; a `REJECTED` lot: never). Stock quantities are not changed by this command: write a
scrapped unit's stock off with an inventory adjustment. Audit `SERIAL_STATUS_CHANGED`.

### Warranty

`POST /api/serials/warranties/{warrantyId}/customer` (SALES, CASHIER; key action `warranty-customer:{warrantyId}`)
`{customerId: string|null, customerName: 1–120|null, customerPhone: 3–30|null}` (a customer partner, or a name for a
walk-in) → the warranty row. Only an `ACTIVE` registration; a CASHIER only on their own receipts (403). Audit
`WARRANTY_CUSTOMER_LINKED`.

Warranty row: `{id, unit_id, serial, item_id, sku, item_name, sale_id, sale_number, customer_id, customer_name,
customer_phone, warranty_type, months, starts_on, ends_on, status: "ACTIVE"|"VOID", void_reason, coverage:
"IN_WARRANTY"|"EXPIRED"|"VOID", days_left, created_at}`; `coverage` and `days_left` against today's business date.

### Reads (every role but OPERATOR, MAINTENANCE and HR)

* `GET /api/serials/units?itemId=&warehouseId=&status=&q=&limit=1–200&before=` → `{items, next}` (keyset on
  `created_at, id`, newest first; `q` = serial prefix). Unit row: `{id, serial, item_id, sku, item_name, status,
  warehouse_id, warehouse_name, lot_id, lot_number, reserved_transfer_id, created_at, updated_at}`.
* `GET /api/serials/units/{unitId}` → the unit row plus `events` (oldest first: `{seq, event, from_status, to_status,
  warehouse_id, warehouse_name, reference, source_type, source_id, note, actor_name, created_at}`), `sales`
  (`{id, sale_id, sale_number, sale_line_id, customer_id, customer_name, sold_on, ended_at, end_reason, return_id}`) and
  `warranties` (warranty rows).
* `GET /api/serials/lookup?serial=…` (service desk; exact serial, any item) → `{items: [unit detail as above]}`.

**Customer data.** Customer and receipt fields of `sales` and `warranties` (`customer_id`, `customer_name`,
`customer_phone`, `sale_id`, `sale_number`, `sale_line_id`, `return_id`) are filled for ADMIN, SALES and the
receipt's own CASHIER only; for everyone else they are null, and the `reference` and `source_id` of the unit's
`SOLD`, `RETURNED` and warranty events are null too. The till uses `GET /api/serials/check`, which has none.

Events: `REGISTERED`, `TRANSFER_RESERVED`, `TRANSFER_RELEASED`, `TRANSFERRED`, `SOLD`, `SALE_VOIDED`, `RETURNED`,
`STATUS_CHANGED`, `WARRANTY_CUSTOMER_LINKED`. Audit actions: `ITEM_SERIAL_SETTINGS_UPDATED`, `SERIALS_REGISTERED`,
`TRANSFER_SERIALS_ASSIGNED`, `SERIALS_TRANSFERRED`, `SERIALS_SOLD`, `SERIALS_RETURNED`, `SERIALS_SALE_VOIDED`,
`SERIAL_STATUS_CHANGED`, `WARRANTY_CUSTOMER_LINKED`.

**Not hooked yet** (stock moves, units do not): sales-order dispatch, supplier returns, inventory adjustments and
counts, production issues. Use the status command and an inventory adjustment for a lost or scrapped unit.

**State** `serials` (order 11800; ADMIN, WAREHOUSE, QUALITY, SALES): `{lots_awaiting_serials, returned_awaiting_inspection,
defective}` for the attention center.

**Demo** (`ORDER + 1120`, keys `demo-v112-…`): a serial-tracked phone item with IMEI format and a 12-month seller
warranty, a few registered IMEIs in stock and, when the demo till is set up, one sold with its warranty.

## V122 unit barcodes (Choice Of Collection)

Each unit of a serial-tracked product can carry a barcode of its own, which **is its MB-6b serial** (format `ANY`):
the same status machine, lots, till sale, return and post-void apply. "Each unit has its own barcode" in the item
drawer is `POST /api/serials/items/{id}/settings` with `serialTracked: true, serialFormat: "ANY"`. Package
`lk.dexlanka.erp.serials` (`UnitCodeService`, `UnitCodeQuery`, `UnitCodeController`, `UnitCodeLookup`); every write
takes an `Idempotency-Key` and answers 403 (role), 404 (another workspace's item) and 409 (rule).

**Codes go on existing stock.** Adding or generating codes registers them, as V112 registrations, on the product's
stock that has no unit yet (a lot's on-hand quantity less its units that are not `SOLD`), released lots first, then
the earliest expiry, then the oldest; rejected lots take none; no stock is added (409 `"SKU … has N pcs without a unit
code…: … Receive or count the stock first."`). **A unit code is unique in the workspace**: not another unit's code
(of any product) and not a product barcode; a product barcode equal to a unit's code is refused too (409 `"Barcode …
is the own code of a unit of SKU …; choose another barcode"`).

| Route | Roles | Body / query | Answer |
|---|---|---|---|
| `POST /api/serials/items/{itemId}/unit-codes` | WAREHOUSE | `{warehouseId?: string, codes: string[1..500]}` (scanned codes; key action `unit-codes-add:{itemId}`) | `{itemId, sku, count, withoutCode, lots: [{lotId, lotNumber, count}], units: [{id, code, lotNumber, warehouseId}]}` |
| `POST /api/serials/items/{itemId}/unit-codes/generate` | WAREHOUSE | `{warehouseId?: string, count?: 1..500}` (`count` null = every unit without a code, up to 500; `ANY` format only; key action `unit-codes-generate:{itemId}`) | as above; the codes are in-store EAN-13 (`29` + ten random digits + check digit), free in the workspace and outside every scale-label prefix. A retry with the same key returns the same codes |
| `POST /api/serials/unit-codes/printed` | WAREHOUSE, PLANNER | `{unitIds: string[1..2000]}` (key action `unit-labels-printed`) | `{count, unitIds}`; first/last printed time, count and user in `serial_unit_labels`; 409 when an id is not the workspace's |
| `GET /api/serials/items/{itemId}/unit-codes` | serial readers | `status?`, `printed?=yes\|no`, `q?` (any part of the code), `limit` 1–500 (default 100), `after` (last id of the previous page) | `{item, summary: {total, statuses, not_printed, without_code, locations: [{warehouse_id, warehouse_name, on_hand, without_code}]}, items: [{id, code, status, warehouse_id, warehouse_name, lot_id, lot_number, expiry_date, created_at, first_printed_at, printed_at, print_count, sold_on, sale_id, sale_number}], next}`, oldest batch first and by code within a batch; `sale_id`/`sale_number` only for ADMIN, SALES and the receipt's cashier |
| `GET /api/serials/items/{itemId}/unit-codes/check?code=` | serial readers | one scanned code | `{code, free, reason}` (`reason`: already on this product, on another product, a product barcode, or the format) |

Audit `UNIT_CODES_ADDED`, `UNIT_CODES_GENERATED` (reference: the SKU; entity the item) and `UNIT_LABELS_PRINTED`.

**Till.** `GET /api/pos/scan` looks a code up as a product barcode first, then as a unit's own code, then as a scale
label. A unit that can be sold at the register answers the product row plus `unit_serial`; the till adds that exact
unit (a line of the product still waiting for serials takes it first; the same code twice in one cart is refused on the
till: `"Already in this sale: …"`). Otherwise 409: `"Already sold: <name> (code X) was sold on <date>, receipt <no>."`
(the receipt for ADMIN, SALES and its cashier), returned and waiting to be checked, reserved for a transfer, defective,
scrapped, at another location or its lot on hold/expired; a code on two products is ambiguous unless exactly one is in
stock at the register. The product's own barcode still adds the product, and the cashier picks the unit (the serial
dialog offers the units in stock). Receipts print the codes under their line. Switching tracking on is refused while an
open pickup order holds the product (409 `"SKU … is on an open pickup order…"`); pickup orders cannot hold a tracked
product (V112).

## V125 bake plan and recipe margins

Package `lk.dexlanka.erp.bakery` (INVENTORY plan module). Pages `/bake-plan` (ADMIN, PLANNER, SALES) and `/margins`
(ADMIN, PLANNER, SALES, FINANCE). Every write is a `POST` with an `Idempotency-Key` and answers 403 (role), 404
(another workspace's record) and 409 (rule, with the reason in `detail`). Reads of `/api/bakery/margins/**`,
`/api/bakery/recipes` and `/api/bakery/settings` are open to the margin readers; the rest of `/api/bakery/**` to the
bake roles.

**Suggestion.** For each product on the plan (an active recipe with `planned`, or with Manufacturing an approved BOM
without a recipe here): the same weekday before today over `history_weeks` weeks, from completed POS sales at the bake
warehouse's registers (walk-in only: sales that collected a pickup are left out) and imported history; days before the
product's first sale are skipped, closed days skipped, other days divided by their calendar multiplier and a reviewed
sell-out lifted by `sold_out_uplift_pct`. With four or more days, days outside half to twice the median are left out.
`trend` = recency-weighted mean ÷ mean − 1, capped at ± `trend_cap_pct`; forecast = average × (1 + trend) × the day's
multiplier; need = forecast × (1 + `buffer_pct`) + cake orders due that day − sellable stock that day (released lots
whose expiry, or for lots without one the creation date + the recipe's shelf life, is on or after the day); the
suggestion rounds the need up to `round_to` (default the batch). The `reason` text lists each input.

| Route | Roles | Body / query | Answer |
|---|---|---|---|
| `GET /api/bakery/plan` | bake roles | `date?` (today − 14 … today + 60, default tomorrow), `warehouseId?` | `{date, today, warehouse_id, warehouses, settings, calendar, manufacturing, procurement, machines, plan, suggestions, ingredients}`; `plan` has its `lines` and, for a past day, `made_total`, `sold_total`, `leftover_total`, `leftover_cost_total`, `sold_out_count`, `accuracy_pct` |
| `GET /api/bakery/plan/needs` | bake roles | `item` and `quantity` repeated, `warehouseId?` | `{ingredients}`: needed, available, short and its value, short first |
| `POST /api/bakery/plans` | PLANNER, SALES | `{date, warehouseId?, notes?, lines: [{itemId, quantity}], version?}` (`version` = the confirmed version being revised; null for a new plan) | the plan; audit `BAKE_PLAN_CONFIRMED` or `BAKE_PLAN_REVISED` |
| `POST /api/bakery/plans/{id}/cancel` | PLANNER, SALES | — | the plan; `BAKE_PLAN_CANCELLED` |
| `POST /api/bakery/plans/{id}/bake` | PLANNER, SALES | `{lines: [{itemId, quantity}]}` (own-recipe products; one left out was not baked) | the plan; `BAKE_RECORDED`; 409 `"Not enough stock to record this bake: Wheat flour short 80 kg, …"` |
| `POST /api/bakery/plans/{id}/production-orders` | PLANNER (Manufacturing) | `{machineId}` | the plan (lines carry `production_order`): one draft MO per BOM product, due on the day; `BAKE_PRODUCTION_ORDERED` |
| `POST /api/bakery/plans/{id}/purchase-draft` | PLANNER (purchasing) | — | the plan plus `purchase_order: {id, number}`: a draft PO without a supplier for the shortages of lines not yet baked or ordered; `BAKE_PURCHASE_DRAFTED` |
| `GET /api/bakery/results` | bake roles | `from?`, `to?` (default the 14 days to yesterday; up to 93), `warehouseId?` | `{from, to, plans, days, leftover_cost, accuracy_pct}`; accuracy = 100 − Σ\|made − sold\| ÷ Σ made × 100, leftover at the bake's cost or today's recipe cost |
| `GET /api/bakery/recipes`, `POST /api/bakery/recipes`, `POST /api/bakery/recipes/{itemId}/remove` | margin readers; PLANNER writes | `{itemId, batchQuantity, roundTo?, labourPerBatch, overheadPerBatch, shelfLifeDays?, section?, planned, notes?, lines: [{itemId, quantity}], version?}` | recipes with their source (`RECIPE` or `BOM`) and lines; `RECIPE_SAVED`, `RECIPE_REMOVED`; margins recomputed |
| `GET /api/bakery/calendar`, `POST /api/bakery/calendar`, `POST /api/bakery/calendar/{date}/remove` | bake roles | `{date, kind: POYA\|HOLIDAY\|EVENT\|CLOSED, label, multiplier 0–5}` | `{from, to, days}`; `BAKE_DAY_SAVED`, `BAKE_DAY_REMOVED` |
| `GET /api/bakery/settings`, `POST /api/bakery/settings` | margin readers; PLANNER writes | `{historyWeeks, bufferPct, trendCapPct, soldOutUpliftPct, marginThresholdPct, costMethod: LATEST\|AVERAGE\|STANDARD, warehouseId?}` | settings, `bake_warehouse_id`, warehouses, categories with their thresholds, `history_imported`; `BAKE_SETTINGS_SAVED` |
| `POST /api/bakery/sales-history` | PLANNER | `{lines: [{itemId, date, quantity}]}` (days before today; replaces the same product and day) | `{lines, products}`; `SALES_HISTORY_IMPORTED` |
| `GET /api/bakery/margins` | margin readers | `method?` | `{method, threshold_pct, products, alerts, ingredients}`; products sorted by margin, each with `parts` and up to 12 `history` points |
| `GET /api/bakery/margins/what-if` | margin readers | `item` and `cost` repeated (1–10), `target?` (≤ 95), `method?` | `{method, changes, products}` with `new_unit_cost`, `new_margin_pct`, `below_target`, `suggested_price` (rounded up to Rs. 5, or Rs. 10 from Rs. 1,000) |
| `POST /api/bakery/margins/recompute` | PLANNER, FINANCE | — | `{snapshots, raised, updated, resolved}`; `MARGINS_RECOMPUTED` |
| `POST /api/bakery/ingredient-prices` | PLANNER, FINANCE | `{itemId, unitCost, effectiveFrom?, note?}` | `{id, margins: {snapshots, raised, updated, resolved}}`; `INGREDIENT_PRICE_RECORDED` |
| `POST /api/bakery/margin-thresholds` | PLANNER, FINANCE | `{categoryId, thresholdPct}` (null removes it) | the category; `MARGIN_THRESHOLD_SAVED` |

**Margins.** Cost per unit = the recipe's ingredients per batch at the cost method (`LATEST`: the newer of the recorded
supplier price and the latest lot's cost; `AVERAGE`: the value-weighted cost of the lots in stock, else `LATEST`;
`STANDARD`: the approved V81 standard, else the item master's standard cost), sub-recipes rolled up at any depth, plus labour and overhead per batch,
divided by the batch. Price = the POS price-book price net of tax. A margin below the product's threshold (its
category's, else the workspace's) raises an alert (`MARGIN_ALERT_RAISED`, also the outbox event other modules can
deliver) or updates the open one; recovering resolves it (`MARGIN_ALERT_RESOLVED`). Recorded prices recompute at once;
receipts, matched invoices, adjustments, imports, approved standards and item or price-book changes recompute through
the outbox consumer `BAKERY_MARGIN_WATCH`.

## V128 waste and expiry control

Package `lk.dexlanka.erp.waste` (INVENTORY module). Page `/waste` (ADMIN, SALES, PLANNER, FINANCE). Every write is a
`POST` with an `Idempotency-Key` and answers 403 (role), 404 (another workspace's record) and 409 (rule, with the
reason in `detail`); a malformed date, group or period is 400. Reads are open to SALES, PLANNER and FINANCE (and
ADMIN) except the leftovers screen (SALES).

**Leftovers.** A lot's last sellable day is its expiry date, else the day it came in plus the recipe's shelf life − 1.
On a day, the lots at the shop whose last day has come are the leftovers. Each lot's free stock is wasted (with a
reason, at its balance average cost: ledger `WASTE`, Dr `WASTE_EXPENSE` / Cr the inventory account), carried over at a
day-old markdown (its product's `DAY_OLD` rule: the lot then sells `extra_days` more, first expiry first, at the
rule's percentage) or kept one more day at full price (a correction: it is still good). A carry-over takes exactly what
is not wasted, needs a new last day not before today and happens once per lot. Leftovers are recorded for today or the
last 7 days.

**Markdowns at the till.** A walk-in till line gets the owner's markdown automatically, as part of its discount and
shown on the line: an `EVENING` rule inside its window, day-old units (what is left in carried-over lots) at their
percentage; a unit both day-old and in an evening window gets the larger. The markdown never needs a supervisor; the
cashier's own discount on top is held to the register's limit of what is left. Pickups, COD and bookings are priced
without markdowns. The offline pack carries the rules and the day-old units.

| Route | Roles | Body / query | Answer |
|---|---|---|---|
| `GET /api/waste/leftovers` | SALES | `date?` (default today), `warehouseId?` (default the settings' shop) | `{date, today, warehouse_id, warehouse_name, lines: [{lot_id, lot_number, item_id, sku, name, uom, category, made_on, expiry_date, shelf_life_days, last_day, quantity (free), on_hand, unit_cost, value, days_over, carried, markdown {rule_id, name, percent, extra_days, sellable_until} \| null, can_keep, keep_until}], lots, units, value, records}` |
| `POST /api/waste/leftovers` | SALES | `{date?, warehouseId?, notes?, lines: [{lotId, action: WASTE\|MARKDOWN\|KEEP, reason? (WASTE: EXPIRED\|DAMAGED\|QUALITY\|STAFF_MEAL\|DONATED\|RETURNED), quantity}]}` (≤ 500) | the record with its lines; `WASTE_RECORDED` |
| `GET /api/waste/records`, `GET /api/waste/records/{id}` | readers | `from?`, `to?` (default the 28 days to today), `warehouseId?` | `{from, to, items}` / the record with `lines` |
| `POST /api/waste/history` | ADMIN | `{warehouseId?, notes?, lines: [{date, itemId, reason, quantity, unitCost?}]}` (≤ 3 000, up to 400 days back; cost default the item's latest lot cost) | `{records, days, lines, value}`: one `IMPORTED` record per day, nothing posted; `WASTE_HISTORY_IMPORTED` |
| `GET /api/waste/markdowns` | readers | — | `{items: [{id, name, kind, item_id, sku, item_name, category_id, category_name, percent, starts_at, ends_at, extra_days, active, version, …}], given: {lines, amount, units}}` (markdowns given at the till in the last 7 days) |
| `POST /api/waste/markdowns`, `POST /api/waste/markdowns/{id}` | ADMIN | `{name, kind: EVENING\|DAY_OLD, itemId? \| categoryId?, percent (0, 90], startsAt? (HH:mm; required for EVENING), endsAt?, extraDays? (DAY_OLD 1–3), active, version? (the current one when changing)}` | the rule; `MARKDOWN_RULE_SAVED`; 409 when another active rule of the kind covers the target, the window ends before it starts, or the version moved |
| `GET /api/waste/suggestions` | SALES | `warehouseId?` | `{from, active, items}`: after the hint time (`from`; `active` once it has passed), products whose stock that cannot sell after today is more than the same weekday usually sells after now (last 4 weeks) × (1 + margin), with the evening rule that would apply |
| `GET /api/waste/expiry` | readers | `warehouseId?` | `{default_days, categories, items: [{lot_id, lot_number, item_id, sku, name, uom, category, warehouse_name, expiry_date, quantity, reserved, value, alert_days, days_left}], totals: {lots, value, week_lots, week_value, expired_lots, expired_value}, alerts: {open, last_raised}}`; bakery products with a recipe shelf life are left to the leftovers |
| `POST /api/waste/expiry/scan` | SALES | — | `{date, raised, raised_value, cleared, open}`: the daily scan now (also the background job `WASTE_EXPIRY_SCAN` at 07:00); one alert per lot and date, `STOCK_EXPIRING` audited (and sent to the owner) when it raised any |
| `GET /api/waste/settings`, `POST /api/waste/settings` | readers; ADMIN writes | `{warehouseId?, expiryDays 0–365, heavyWastePct (0, 100], suggestAt (HH:mm), suggestMarginPct 0–500, categories: [{categoryId, days}]}` | the settings, `shop_warehouse_id` (the one in use) and `categories` (`[{category_id, name, days}]`); `WASTE_SETTINGS_SAVED` |
| `GET /api/waste/report` | readers | `from?`, `to?` (default the 28 days to today; up to a year), `group?` (`day`\|`week`\|`month`), `warehouseId?` | `{from, to, group, headline: {money_lost, waste_quantity, sold_quantity, waste_pct, previous_money_lost, change_pct, markdown_amount, markdown_quantity, days}, trend, reasons, products (≤ 50), top (5)}`; waste % = wasted ÷ (sold + wasted), sold = completed till sales and imported history |
| `GET /api/waste/report/export` | readers | `from?`, `to?`, `warehouseId?` | CSV `waste-report-to-<date>.csv`: a comment line, then `date,record,kind,sku,product,reason,quantity,unit,unit_cost,value,lot` per wasted line (every cell quoted; one that starts with `=`, `+`, `-` or `@` gets a leading apostrophe) |

**Bake plan.** The waste of a day feeds the V125 plan: a day whose waste reached `heavy_waste_pct` of what was made is
never lifted as a sell-out, a product with waste that day is not sold out, and the results show `waste_quantity` and
`waste_cost` per line and `waste_total`, `waste_cost_total`, `waste_pct` per plan (`waste_cost` in the totals).

## V132 branches and wholesale

Packages `lk.dexlanka.erp.branches` (INVENTORY module, page `/branches`: ADMIN, SALES, PLANNER, WAREHOUSE, FINANCE) and
`lk.dexlanka.erp.wholesale` (POS module, page `/wholesale`: ADMIN, SALES, WAREHOUSE, FINANCE). Every write is a `POST`
with an `Idempotency-Key` and answers 403 (role), 404 (another workspace's or company's record) and 409 (rule, with
the reason in `detail`). Branches belong to the session company; a user sees the branches of the sites they may reach.

| Endpoint | Roles | Body / query | Result |
|---|---|---|---|
| `GET /api/branches` | readers | — | `{branches: [{id, code, name, kind (SHOP, CENTRAL, SITE), site_id, site_name, company_id, address, phone, opening_hours {mon: {open, close}, …}, receipt_prefix, stock_warehouse_id, stock_warehouse_name, transit_warehouse_id, supplied_by, supplied_by_name, is_default, active, registers [{id, code, name, receipt_prefix, active}]}], simple (one branch), kinds, departments, cost_centres}` |
| `POST /api/branches` | ADMIN | `{code (A-Z0-9-, ≤16), name, kind, address?, phone?, openingHours?, receiptPrefix?, suppliedBy? (a CENTRAL branch)}` | a new site, its stock warehouse and the branch: `{id, siteId, code, stockWarehouseId}` |
| `GET/POST /api/branches/{id}` | readers / ADMIN | update: the create body plus `stockWarehouseId?` (a warehouse of its site), `active` | the branch with its warehouses, tills and prices |
| `POST /api/branches/{id}/prices` | SALES | `{itemId, unit, price, effectiveFrom, effectiveTo?}` | a till price for this branch only (`pos_price_entries.branch_id`); order of precedence at a till: the register's own entry, the branch's, the workspace's |
| `GET /api/branches/stock` | readers | `branchId?` | `{rows: [{branch_id, branch_name, item_id, sku, name, uom, on_hand, in_transit, stock_value (STOCK_VALUE), next_expiry}]}` |
| `GET /api/branches/performance` | readers | `from?`, `to?` (default the last 7 days, at most a year), `branchId?` | `{from, to, branches: [{branch_id, code, name, kind, receipts, till_sales, wholesale_sales, net_sales, branch_cogs, branch_margin, branch_margin_pct (COST roles only), waste_value, loss_value}], totals}` |
| `GET /api/branches/dimensions` | FINANCE | `from?`, `to?` | journal totals by account, branch, department and cost centre |
| `POST /api/branches/departments`, `/departments/{id}`, `/cost-centres`, `/cost-centres/{id}` | FINANCE | `{code, name, branchId?, departmentId? (cost centres), active}` | the dimension; a manual journal line may carry `branchId`, `departmentId`, `costCentreId` |
| `GET /api/branches/orders` | readers | `status?` (`open`, `all` or a status), `branchId?`, `date?`, `limit?` | `{orders: [{id, number (BO-…), branch_id, branch_name, supplier_branch_id, supplier_name, delivery_date, status, notes, lines, transfer_id}]}` |
| `POST /api/branches/orders`, `/orders/{id}` | ADMIN, SALES, PLANNER | `{branchId (supplied by a central), deliveryDate (today or later), notes?, lines [{itemId, quantity}]}` | a DRAFT order (one open order per branch and day); editable while DRAFT or SUBMITTED |
| `POST /api/branches/orders/{id}/submit`, `/cancel` | ADMIN, SALES, PLANNER | `{}`, `{reason}` | SUBMITTED (counts on the central bake plan as `other_orders` label "<branch> order") or CANCELLED |
| `GET /api/branches/orders/{id}` | readers | — | the order, its lines, its transfer and `can {edit, submit, cancel, fill}` |
| `GET /api/branches/demand` | readers | `date?` (default tomorrow), `branchId?` | per central branch the submitted orders and lines by product and branch |
| `GET /api/branches/transfers` | readers | `status?` (`open` = DRAFT and DISPATCHED), `branchId?`, `limit?` | `{transfers: [{id, number (BT-…), status, from/to branch, branch_order_number, delivery_date, dispatched_value, received_value, loss_value (STOCK_VALUE), dates}]}` |
| `POST /api/branches/transfers` | ADMIN, SALES, PLANNER, WAREHOUSE | `{fromBranchId, toBranchId, notes?, lines [{itemId, quantity}]}` or `{branchOrderId}` (from a submitted order: its supplier, branch and lines) | a DRAFT transfer `{id, number}`; branches of two companies are refused |
| `POST /api/branches/transfers/{id}/dispatch` | same | `{}` | DISPATCHED: released, unexpired, recall-free lots first expiring first leave the sender (`BRANCH_DISPATCH`) into the receiver's in-transit warehouse (`BRANCH_IN_TRANSIT`), same cost and dates; no journal |
| `POST /api/branches/transfers/{id}/receive` | same | `{notes?, lines [{lineId, received, shortQuantity, damaged, reason}]}` (an unlisted line arrived in full; the three must add up to what was sent; a reason when anything is short or damaged) | RECEIVED: `BRANCH_TRANSIT_OUT` + `BRANCH_RECEIPT` for the good quantity, `BRANCH_SHORT` / `BRANCH_DAMAGED` for the rest at lot cost; Dr `TRANSFER_LOSS` (line `branch_id` = the receiver) / Cr the inventory account |
| `POST /api/branches/transfers/{id}/cancel` | same | `{reason}` | a DRAFT transfer only |
| `GET /api/branches/transfers/{id}` | readers | — | the transfer with the dispatch note's data (company, both branches with address and phone, lines asked, sent, received, short, damaged with the reason, lots with expiry, who dispatched and received) and `can {dispatch, receive, cancel}` |
| `GET /api/wholesale` | SALES, WAREHOUSE, FINANCE | `date?` (default today) | `{date, price_lists, customers (with `credit`), standing_orders, orders (that day), can {price_lists, customers, orders, override, deliver, invoice}}` |
| `GET/POST /api/wholesale/price-lists`, `POST /price-lists/{id}` | readers / SALES, FINANCE | `{code, name, active, lines [{itemId, minQuantity, unitPrice}]}` | a line's price applies from its minimum quantity; the highest break at or under the ordered quantity wins, else the workspace till price |
| `GET/POST /api/wholesale/customers` | readers / SALES, FINANCE | `{customerId (a CUSTOMER partner), priceListId?, branchId, deliveryAddress?, deliveryNotes?, active}` | the customer with its terms (`payment_days`), `credit_limit` and `credit {limit, receivables, open_orders, exposure (SALES_PRICE), over_limit, on_hold, hold_level}` |
| `GET /api/wholesale/customers/{id}/statement` | SALES, FINANCE | `from?`, `to?` | the receivables statement of the customer |
| `GET/POST /api/wholesale/standing-orders`, `POST /standing-orders/{id}` | readers / SALES | `{customerId, weekdays [1–7, Monday 1], startDate, endDate?, notes?, active, lines}` | `{id, number (STO-…)}`; books the daily job `WHOLESALE_STANDING_ORDERS` (14:00, the next day's orders, once per standing order and day) |
| `POST /api/wholesale/standing-orders/run` | SALES | `{date?}` (default tomorrow) | `{orders: [...]}` made now (none when already made) |
| `GET /api/wholesale/orders`, `/orders/{id}` | readers | `date?`, `customerId?` | orders (`HELD`, `OPEN`, `DELIVERED`, `INVOICED`, `CANCELLED`); one with lines, deliveries (lots), the delivery note's data and `credit` |
| `POST /api/wholesale/orders` | SALES | `{customerId, deliveryDate, customerReference?, notes?, lines}` | a sales order priced from the list; `HELD` when it would take the customer over the credit limit or the customer is on hold, else confirmed `OPEN`: `{id, salesOrderId, status, total}` |
| `POST /api/wholesale/orders/{id}/override` | FINANCE | `{reason (5–400)}` | the credit override (audited `WHOLESALE_CREDIT_OVERRIDE`); an ADMIN's override also confirms the order |
| `POST /api/wholesale/orders/{id}/confirm` | SALES | `{}` | `OPEN`; 409 with `code` `CREDIT_BLOCKED` and `credit` while blocked without an override |
| `POST /api/wholesale/orders/{id}/deliver` | WAREHOUSE | `{}` | the whole order delivered from the branch's stock warehouse (FEFO) under one delivery note: `{deliveryNote (DN-…)}` |
| `POST /api/wholesale/orders/{id}/invoice` | FINANCE | `{invoiceDate?}` | a posted customer invoice of the delivered lines, due after the customer's payment days, reference = the delivery note: `{invoiceId, invoiceNumber}` |
| `POST /api/wholesale/orders/{id}/cancel` | SALES | `{reason}` | a held or open order and its sales order |

Elsewhere: `POST /api/pos/prices` takes `branchId` (not with `registerId`); `GET /api/pos/reports/summary` takes
`branchId`; the offline pack and the shop server's description carry `branch {id, code, name, kind, receipt_prefix}`;
a register's receipt prefix must start with its branch's prefix; `GET /api/bakery/plan` suggestions carry
`other_orders [{label, quantity}]` (branch orders, wholesale and standing orders and, on a central's plan, the supplied
shops' cake orders labelled "<shop> cake orders", inside `orders_quantity`; a supplied shop's plan counts no cake orders); journal
lines read back `branch_id`, `department_id`, `cost_centre_id`. State keys `branches` (13400) and `wholesale` (13450).

## V123 offline till

The till keeps selling without the server (design and threat model: `docs/security/OFFLINE_TILL.md`). Package
`lk.dexlanka.erp.pos` (`PosOfflineService`, `PosOfflineController`, `PosOfflineCommands`; the sale itself goes through
`PosSaleService.sellOffline`, the online checkout path). Every write takes an `Idempotency-Key`; 403 (role), 404
(another workspace's or user's register, block or sale), 409 (rule).

| Route | Roles | Body / query | Answer |
|---|---|---|---|
| `GET /api/pos/offline/pack` | SALES, CASHIER (till) | `registerId`, `deviceId` (`[A-Za-z0-9_-]{8,64}`, the browser's own random id) | `{version, generated_at, expires_at (24 h), cashier {id, name}, register, session (the caller's own open shift or null), business_date, methods (CASH and CARD only), items: [{item_id, unit, sku, name, unit_price, tax_code, tax_rate, availability, barcodes: [{barcode, unit}], serial_tracked, …}], units: [{item_id, serial}] (units in stock with their own codes), markdowns (V128): {evening: [{item_id, uom, rule_id, name, percent, starts_at, ends_at}], day_old: [{item_id, uom, rule_id, percent, quantity, starts_at, ends_at}]} (the till folds them into the line's `discountAmount`, on lines sold in the item's base unit `uom`; on import the markdown the line could have had at `soldAt` widens the cashier's limit instead of being applied again), block: {id, first_no, last_no, last_used_no, prefix} \| null, block_size: 200}`; at most 5 000 items and 20 000 units |
| `POST /api/pos/offline/blocks` | till | `{registerId, deviceId}` (key action `pos-offline-block:{registerId}`) | the new block: the next 200 numbers after the register's highest; the device's earlier block for this user is retired. Audit `POS_OFFLINE_BLOCK_RESERVED` |
| `POST /api/pos/offline/status` | till | `{registerId, deviceId, blockId, lastUsedNo?, queued 0..100000}` | `{queued, reported: true}`: what the device last reported (numbers used, sales waiting); feeds "waiting to sync" on Sessions and the Z report. 404 for another user's block, 409 for a number outside it |
| `POST /api/pos/offline/sales` | till | `{registerId, sessionId, blockId, deviceId, offlineNo, number (^[A-Z0-9]{1,8}-O-[0-9]{6,9}$), soldAt (ISO time), packVersion?, cart (as checkout, walk-in, no overrides), packPrices: decimal[] (one per line), tenders: [{methodId, amount, reference?, cardLast4?, approvalCode?}] 1..10 (cash or card), expectedTotal}` (key action `pos-offline-sale:{registerId}`; the till keeps one key per sale) | `{id, number, status: POSTED\|HELD, review_status: NONE\|OPEN, sale_id, sale_number, business_date, total_amount, conflicts: [{code, detail, …}]}`. The block must be the caller's own on the register and device (404), the number inside it and spelled as its series (409), unused (409 `OFFLINE_NUMBER_USED`), the shift the register's and the caller's own. Open shift: posted as a sale with `offline_no`, `offline_sold_at`, the cashier and the receipt marked printed; conflicts flag it for review. Counted shift: held (`SHIFT_CLOSED`). Audits `POS_SALE_COMPLETED` ("· taken offline"), `POS_OFFLINE_SALE_FLAGGED`, `POS_OFFLINE_SALE_HELD` |
| `GET /api/pos/offline/sales` | SALES, FINANCE | `status=open` (default; `all` for every received sale), `registerId?`, `limit` 1–500 (100) | `{items: [{id, number, status, review_status, sold_at, received_at, business_date, total_amount, conflicts, sale_id, sale_number, register_code, register_name, session_number, session_status, cashier, resolution_note, resolved_at, resolved_by_name}], open, blocks: [{register_code, id, prefix, first_no, last_no, status, last_used_no, queued, reported_at, reserved_at, reserved_by_name, received}]}` |
| `POST /api/pos/offline/sales/{id}/post` | SALES | `{note?}` | a held sale posted into its own shift: while the shift is open as an ordinary offline sale; once counted, at the shift's business date with its cash settling the counted over (`CASH_OVER_SHORT`, `settled_after_close`) and its time clamped to the count; 409 when it still cannot post. Audit `POS_OFFLINE_SALE_POSTED` |
| `POST /api/pos/offline/sales/{id}/resolve` | SALES | `{note}` (required for a held sale) | closes the review (a held sale stays unposted). Audit `POS_OFFLINE_REVIEW_RESOLVED` |

Conflict codes: `PRICE_CHANGED`, `APPROVAL_SKIPPED`, `ITEM_INACTIVE`, `METHOD_INACTIVE`, `REGISTER_INACTIVE`,
`STOCK_SHORT` (issued what was free; stock never goes negative), `UNIT_ALREADY_SOLD` (another unit used, or held),
`DEVICE_CLOCK`, `SHIFT_CLOSED`, `NOT_POSTED`.

**Sessions and reports.** `GET /api/pos/sessions` rows add `offline_sales`, `offline_review` and `waiting_sync` (the
devices' last reported queue, open shifts only). The X/Z report (`GET /api/pos/sessions/{id}/report`) adds
`offline: {sales, amount, settled_after_count, held, to_review, waiting}`. A sale settled after the count is left out
of the shift's expected drawer (`PosLedger` and MB-27f `DailyReconciliationQuery`), so the counted shift and the
reconciliation stay balanced.

### Shop servers (V126)

A shop server is this application installed on a PC in the shop (`app.edge.enabled=true`), paired with one site of the
workspace. Design, threat model and setup: `docs/deployment/SHOP_SERVER.md`. Package `lk.dexlanka.erp.pos`
(`ShopServerService`, `ShopServerController`, `ShopServerEdgeService`, `ShopServerEdgeController`) and, for the
shop-server mode itself, `lk.dexlanka.erp.edge`.

| Route | Roles | Body / query | Answer |
|---|---|---|---|
| `GET /api/pos/shop-servers` | ADMIN, SALES, FINANCE | — | `{items: [{id, name, site_id, site_name, status PENDING\|PAIRED\|REVOKED, connectivity UNKNOWN\|ONLINE\|OFFLINE, offline_since, last_heartbeat_at, last_address, paired_host, version, queue_length, oldest_queued_at, silent, update_required, last_sync: {sent, posted, flagged, held, refused, finished_at} \| null, …}], min_version, silent_after_seconds}` |
| `GET /api/pos/shop-servers/{id}` | ADMIN, SALES, FINANCE | — | the shop server with `syncs` (last 20 forwarding runs) and `blocks` (receipt blocks it holds) |
| `POST /api/pos/shop-servers` | ADMIN | `{name, siteId}` (key action `shop-server-create`) | the shop server with `pairing_code` (`dlsp1_…`, valid 24 hours, shown once: `null` on a replay). One shop server per site. Audit `SHOP_SERVER_CREATED` |
| `POST /api/pos/shop-servers/{id}/pairing-code` | ADMIN | `{note?}` | a new code for a shop server not yet paired; the earlier code stops working. Audit `SHOP_SERVER_PAIRING_CODE_ISSUED` |
| `POST /api/pos/shop-servers/{id}/revoke` | ADMIN | `{reason}` | revoked at once: its credential is refused and its receipt blocks retired; `queued_at_revoke` = the sales it last reported waiting (they stay in its queue backup). Audit `SHOP_SERVER_REVOKED` |

Only hashes of the pairing code and of the device credential are stored; neither appears in idempotency answers or the
audit trail. Audits from the shop server itself: `SHOP_SERVER_PAIRED`, `SHOP_SERVER_OFFLINE` ("Front shop server
offline since 10:42 · 37 sales waiting", from a heartbeat watch job 3 minutes after the last heartbeat),
`SHOP_SERVER_ONLINE`, `SHOP_SERVER_SYNCED` ("37 offline sales synced, 2 need review"); each also lands in
`outbox_events` with that event type. `/api/state` key `shop_servers` (ADMIN, SALES, FINANCE): `[{id, name, site_name,
connectivity, offline_since, last_heartbeat_at, queue_length, silent, update_required, last_sync}]` for the attention
centre and the business overview.

**Device API** `/edge-api/v1` (the shop server only; its own stateless security chain, outside `/api`, no session, no
CSRF). Every call but `pair` carries `Authorization: Bearer dlss1_…`; 401 `SHOP_SERVER_UNAUTHORIZED` /
`SHOP_SERVER_REVOKED`, 403 `WORKSPACE_SUSPENDED` / `MODULE_NOT_ENTITLED`, 404 for a register outside the shop server's
site.

| Route | Body / query | Answer |
|---|---|---|
| `POST /edge-api/v1/pair` | `{pairingCode, version?, host?}` | `{credential, workspace {id, name}, shop_server, min_version, update_required, server_time, registers}`; 401 `PAIRING_CODE_INVALID` for a used, expired or unknown code |
| `POST /edge-api/v1/heartbeat` | `{version?, queued, oldestQueuedAt?, cloudOfflineSince?}` | `{min_version, update_required, server_time, registers}` (the active registers of the site) |
| `GET /edge-api/v1/pack?registerId=` | — | the V123 offline pack of the register for the shop (no cashier; `session` = the register's open shift with `cashier_id`, `cashier_name`), its current block, `block_size` |
| `POST /edge-api/v1/blocks` | `{registerId}` | a new block of 900 receipt numbers for the shop server (device `shop-<id>`); the previous one retired. Audit `POS_OFFLINE_BLOCK_RESERVED` |
| `POST /edge-api/v1/sales` | `{run, cashierId, key, sale}` (`sale` as `POST /api/pos/offline/sales`; `key` the till's own idempotency key) | the V123 import's answer, as the cashier; 409 `CASHIER_INVALID` for a cashier who is not an active seller |
| `POST /edge-api/v1/syncs` | `{run, sent, refused, offlineSince?}` | `{message}` ("N offline sales synced, M need review"); finishes the run. Audit `SHOP_SERVER_SYNCED` |

**App shell.** Production builds register `/sw.js` (written by the build: the built files and a build id). The packaged
server and `infrastructure/docker/nginx.conf` serve `/sw.js` and `/manifest.webmanifest` with `Cache-Control: no-cache`
and `/icons/*.png|svg`; the Content-Security-Policy adds `manifest-src 'self'; worker-src 'self'`.

## V124 notifications centre

SMS, WhatsApp and e-mail for order updates, digital receipts, the owner's end-of-day summary and account e-mails.
Package `lk.dexlanka.erp.notifications`; the till's receipt in `pos` (`PosReceiptMessageService`). Every write takes an
`Idempotency-Key` (except the preview) and answers 403 (role), 404 (another workspace's record) and 409 (rule).
Providers are chosen in the server's configuration (docs/deployment/NOTIFICATIONS.md); no response ever contains a
credential, and finished messages keep only a masked address.

| Route | Roles | Body / query | Answer |
|---|---|---|---|
| `GET /api/admin/notifications` | ADMIN | — | `{channels[{channel,provider,ready,development,detail}], devInbox, settings{…,version}, events[{key,label,description,audience,toggleable,channels,formats,enabled,variables}], languages, last24h}` |
| `POST /api/admin/notifications/settings` | ADMIN | `{senderName?, smsSenderId? (≤11), replyTo?, defaultLanguage, ownerPhone?, ownerEmail?, summaryTime, reminderTime (HH:mm), smsHourlyLimit, whatsappHourlyLimit, emailHourlyLimit (1–10,000), version}` | `{version}`; 409 on a stale version, a landline owner number or an invalid sender ID |
| `POST /api/admin/notifications/events/{event}` | ADMIN | `{channels: ["SMS"\|"WHATSAPP"\|"EMAIL"]}` (empty = off; customer events SMS/WhatsApp, the owner summary any) | `{event, channels}` |
| `GET /api/admin/notifications/templates` | ADMIN | — | `{items[{event,format,language,custom,subject,body,whatsappTemplate,defaultSubject,defaultBody}]}` |
| `POST /api/admin/notifications/templates/{event}/{TEXT\|EMAIL}/{en\|si\|ta}` | ADMIN | `{subject? (e-mail), body, whatsappTemplate?}` | `{event,format,language,custom:true}`; 409 `"Unknown variable {{x}}. Use …"`, `"Keep {{link}} …"` for account e-mails |
| `POST /api/admin/notifications/templates/{event}/{format}/{language}/reset` | ADMIN | — | back to the built-in template; 409 when it already is |
| `POST /api/admin/notifications/preview` | ADMIN | `{event, format, subject?, body}` (no Idempotency-Key) | `{subject, body, sms{characters,unicode,segments}, variables, problem}` rendered with sample values |
| `GET /api/admin/notifications/messages` | ADMIN | `status?`, `channel?`, `event?`, `q?` (reference or masked number), `from?`/`to?` (Asia/Colombo days), `limit` 1–200, `before` | keyset page `{items, next}`; no body or full address |
| `GET /api/admin/notifications/inbox` | ADMIN | `channel?`, `limit`, `before` | the development test inbox in full; 404 where it is off (production) |
| `POST /api/admin/notifications/test` | ADMIN | `{channel, address, language?}` | `{id,status,statusReason,recipient (masked),channel,duplicate}` |
| `GET/POST /api/admin/notifications/opt-outs` | ADMIN | POST `{address, reason?}` | page of `{id,address_kind,address_masked,reason,partner_name,…}` / `{id,addressKind,address}` |
| `POST /api/admin/notifications/opt-outs/{id}/remove` | ADMIN | — | `{id, removed:true}` |
| `POST /api/admin/notifications/summary` | ADMIN | — | today's summary now: `{date, messages[]}`; 409 when the summary is off |
| `GET/POST /api/partners/{id}/messaging` | SALES | POST `{phoneOptOut, emailOptOut, language? (null = default)}` | `{phone, email (masked), phoneOptOut, emailOptOut, language}` |
| `GET /api/pos/sales/{id}/receipt-messages` | POS readers | — | `{channels: [SMS\|WHATSAPP switched on and ready], items[…]}` |
| `POST /api/pos/sales/{id}/send-receipt` | SALES, CASHIER (their own sale) | `{channel, phone, language?}` | the message (masked); the same sale, channel and number returns the earlier one unless it failed; 409 when switched off, not a mobile number or the sale is not completed. A sale never sends a receipt by itself: a V123 offline sale imported on sync (or re-sent with the same key) sends nothing until a cashier enters a number |

**Events.** Hooks read the V87 outbox (consumer `NOTIFICATIONS`, its first production consumer) without changing the
commands: `POS_PICKUP_BOOKED` (CAKE) → `CAKE_ORDER_CONFIRMED`; `POS_CAKE_PRODUCTION_UPDATED` into READY →
`CAKE_ORDER_READY`; `POS_COD_DELIVERY` DISPATCHED/DELIVERED/FAILED → `COD_*`; `POS_TRANSFER_VERIFIED`/`REJECTED` →
`TRANSFER_*`. V128: `STOCK_EXPIRING` (the morning expiry scan raised alerts) → the owner's `STOCK_EXPIRING` message,
through its own consumer `NOTIFICATIONS_STOCK_EXPIRY` (a consumer's event types are fixed at its first relay). A daily job chain per workspace (`NOTIFY_DAILY`, rebooked when the times change) sends the pickup
reminders for tomorrow and the owner's summary. Each message is idempotent per event occurrence and recipient
(`dedupe_key`), so a replayed event or a second start never sends twice.

**Delivery.** `NOTIFY_SEND` jobs send in the message's workspace (no context: nothing is sent; another workspace's
message: nothing happens). Retryable failures (timeouts, 429, 5xx, SMTP 4xx) back off 30 s, 2 min, 10 min, 30 min up to
5 attempts; others fail at once. Over the hourly limit a message waits (no attempt used) and fails `RATE_LIMITED` after a
day. Customer messages to an opted-out address are `SKIPPED` (`OPTED_OUT`); `NO_RECIPIENT`, `INVALID_ADDRESS` and
`NOT_CONFIGURED` likewise. Sri Lankan numbers: `077 123 4567`, `0094…`, `94…` and `77…` become `+94771234567`;
landlines are refused for SMS and WhatsApp.

**Account e-mails (MB-2b).** `AccountMail.activation`, `invitation` and `passwordReset` queue the `ACCOUNT_ACTIVATION`,
`USER_INVITATION` and `PASSWORD_RESET` e-mails (https links; `http://localhost` in development); they are `sensitive`: subject and body are removed once
sent and never listed. The MB-2b flows that call them are not built.

## V127 payments (Phase B4)

PayHere payment links, LankaQR at the till and card terminal batches (MB-20c, MB-27d). Sandbox and test only; design
and threat model in `docs/security/PAYMENTS.md`. Package `lk.dexlanka.erp.payments` (`PaymentsController`,
`PaymentIntents`, `PaymentSettings`, `PaymentsQuery`, `PaymentNotifications`, `PublicPayments`, `PayHere` behind
`PaymentProvider`, `PaymentLinks`, `LankaQr`, `CardSettlements`, `CardTerminalGateway`), `receivables.OnlineReceipts`,
`accounting.PaymentReconciliation`. Every staff write takes an `Idempotency-Key`; 403 (role), 404 (another
workspace's or company's record), 409 (rule). POS plan module for the `/api/pos/*` routes; `/api/payments/**` and
`/api/public/**` are CORE.

**Staff routes**

| Route | Roles | Body / query | Answer |
|---|---|---|---|
| `GET /api/payments/settings` | FINANCE, ADMIN | — | `{settings {lankaqr_enabled, lankaqr_method_id, lankaqr_account_tag, lankaqr_gui, lankaqr_merchant_id, lankaqr_merchant_name, lankaqr_merchant_city, lankaqr_mcc, lankaqr_static_only, online_enabled, deposit_percent, link_valid_hours}, currency, providers: [{provider, name, configured, mode: sandbox\|live\|simulated\|null, merchant (masked to its last four characters), checkout_url, simulated}], lankaqr_methods: [{id, code, name, bank_name, account_last4}] (BANK methods whose transfers are verified), methods, registers: [{id, code, name, active, method_ids}]}`. Never the merchant secret. |
| `POST /api/payments/settings` | ADMIN | `{lankaqrEnabled, lankaqrMethodId?, lankaqrAccountTag? (26–51), lankaqrGui?, lankaqrMerchantId? ([A-Za-z0-9.-]{1,32}), lankaqrMerchantName? (≤ 25 printable), lankaqrMerchantCity? (≤ 15), lankaqrMcc? (4 digits), lankaqrStaticOnly?, onlineEnabled, depositPercent (0 < p ≤ 100), linkValidHours (1–720)}` | the settings. 409 when LankaQR is on without the merchant data or with a method that does not verify its transfers. Audit `PAYMENT_SETTINGS_SAVED` |
| `POST /api/payments/registers/{registerId}/methods` | ADMIN | `{methodIds: [] (≤ 50)}`; empty = every active method | the register's list. `POST /api/pos/sales` then refuses another method (409 "… is not taken at this register") and `GET /api/pos/till` lists only these. Audit `POS_REGISTER_TENDERS_SAVED` |
| `POST /api/payments/deposit-links` | SALES, CASHIER, FINANCE, ADMIN | `{pickupId, amount?}`; null amount = the deposit percentage of the order total (the whole total for an order planned for cash on delivery) | `{id, number, amount, currency, status: CREATED, sandbox, link: "<public-url>/pay#<token>"}`. 409 when links are off or PayHere is not configured, the order is not open, already has an advance, is out for delivery or has an open link, the amount is above the order total, the order has no named customer, or the store credit method (which holds deposits) is not active. Audit `PAYMENT_LINK_ISSUED` |
| `POST /api/payments/invoice-links` | SALES, FINANCE, ADMIN | `{invoiceId, amount?}`; null = the open amount | as above for a posted invoice with an open amount |
| `GET /api/payments/intents` | SALES, FINANCE, ADMIN | `status?`, `provider?` (`PAYHERE`, `LANKAQR`), `purpose?` (`DEPOSIT`, `INVOICE`, `POS_SALE`), `attention=true`, `from?`, `to?` (Colombo dates of creation), `q?` (number, reference, customer or PayHere payment id), `limit` 1–500 (100) | `{items: [{id, number, provider, purpose, amount, currency, status (an open link past its validity reads EXPIRED), recorded_status, attention, reference, provider_payment_id, provider_method, created_at, succeeded_at, expires_at, refunded_at, refund_reference, payout_id, customer, created_by, receipt_number, …}], totals {succeeded, awaiting_payout}}` |
| `GET /api/payments/intents/{id}` | as the list | — | the intent with `pickup_number`, `invoice_number`, `sale_number`, `transfer_number`, `receipt_number`, `payout_number`, `events: [{source, outcome, from_status, to_status, provider_status, amount, currency, detail, created_at, actor}]`, and `link` (the open link, derived again; null when closed). Never `token_hash`. |
| `POST /api/payments/intents/{id}/renew` | link roles | `{}` | a new link and validity; the previous token stops working. Audit `PAYMENT_LINK_RENEWED` |
| `POST /api/payments/intents/{id}/cancel` | link roles | `{reason}` (3–400) | the intent `EXPIRED`; a success PayHere confirms later is still recorded. Audit `PAYMENT_LINK_CANCELLED` |
| `POST /api/payments/intents/{id}/refund` | FINANCE, ADMIN | `{reference ([A-Za-z0-9_./-]{1,80}), note (3–400)}` | record-only, after the refund was made in the PayHere portal: an invoice receipt is reversed (the invoice reopens), a deposit's advance refunded through receivables (its order closed first); both credit `ONLINE_PAYMENT_CLEARING`. `REFUNDED` is final. Audit `PAYMENT_REFUND_RECORDED` |
| `GET /api/payments/payouts` | FINANCE, ADMIN | — | `{items: [{id, number, payout_date, gross, fees, net, reference, intents, bank_name, account_last4, created_by}]}` |
| `POST /api/payments/payouts` | FINANCE, ADMIN | `{intentIds (1–200), payoutDate, bankAccountId, net, reference}` | the payout: Dr the bank account (net), Dr `PAYMENT_PROVIDER_FEES` (gross − net) / Cr `ONLINE_PAYMENT_CLEARING` (gross = the intents), dated `payoutDate`. 409 for an intent that is not a succeeded PayHere payment, is already in a payout or succeeded after the payout date, a date in the future, an inactive bank account, a net above the gross, or a reference already recorded. Audit `PAYMENT_PAYOUT_RECORDED` |
| `GET /api/pos/lankaqr` | SALES, CASHIER, ADMIN | `sessionId?` (the caller's open shift), `amount?`, `reference?` | `{enabled, online_links}`; when enabled also `{method_id, static_only, merchant_name, merchant_city, payload, dynamic, amount, reference}`: the EMVCo payload (dynamic with the amount unless static only; the reference and the register code in the additional data; CRC-16/CCITT-FALSE). The web draws it with its own encoder |
| `GET /api/pos/card-settlements` | SALES, FINANCE, ADMIN | `from?`, `to?` (default the last 30 days), `registerId?` | `{items: [{id, number, register_code, register_name, business_date, terminal_id, batch_number, batch_total, batch_count, till_total, till_count, difference, status: MATCHED\|DIFFERENCE\|SUPERSEDED, note, source, recorded_by, recorded_at, superseded_at}]}` |
| `GET /api/pos/card-settlements/preview` | as above | `registerId`, `businessDate` | `{register, business_date, till_total, till_count, terminals (seen on the day's card tenders), current (the day's record or null)}` |
| `POST /api/pos/card-settlements` | as above | `{registerId, businessDate (not in the future), terminalId, batchNumber ([A-Za-z0-9_-]{1,20}), batchTotal ≥ 0, batchCount, note?}` | `{status, difference, …}`: `MATCHED` when the batch equals the till's card payments less card refunds of the day, else `DIFFERENCE` (a note of 3+ characters required). A second record for the day supersedes the first. Audit `POS_CARD_SETTLEMENT_RECORDED` |

**Card tenders.** `POST /api/pos/sales` tenders accept `cardBrand?` (`VISA`, `MASTERCARD`, `AMEX`, `UNIONPAY`, `JCB`,
`DISCOVER`, `DINERS`, `LANKAPAY`, `OTHER`) and `terminalId?` (`[A-Za-z0-9_-]{1,20}`) on CARD tenders only (409
otherwise); the receipt's tenders return them. A tender on the LankaQR method is a V118 bank transfer: it opens a
pending transfer and a `PENDING` `LANKAQR` intent numbered `QR-<transfer number>`, which follows the transfer's
verification, rejection, expiry or refund.

**Public routes (no session, no CSRF token)**

| Route | Body | Answer |
|---|---|---|
| `POST /api/public/payments/view` | `{token}` (`[A-Za-z0-9_-]{40,64}`) | `{business, description, payment_number, order_id, amount, currency, status, expires_at, payable, sandbox, simulated}` and, when payable outside the simulated sandbox, `{checkout_url, fields (merchant_id, return_url, cancel_url, notify_url, order_id, items, currency, amount, hash), payer_fields}`. 404 "not valid" for an unknown, malformed or retired token; 429 past 30 requests a minute per address |
| `POST /api/public/payments/simulate` | `{token, outcome: SUCCESS\|FAILED}` | the demo's simulated sandbox only (404 otherwise): signs a notification with the per-process demo secret and sends it through the notify path |
| `POST /api/public/payments/payhere/notify` | form (`application/x-www-form-urlencoded`): `merchant_id, order_id, payment_id, payhere_amount, payhere_currency, status_code, md5sig, method?, status_message?` | `{outcome: CHANGED\|NOTED\|IGNORED\|REJECTED, status}`. 400 for a missing field, another merchant or a bad signature, 404 for an unknown order; neither writes anything. A duplicate is answered as before and changes nothing; a report out of order is recorded `IGNORED`; another amount or currency is `REJECTED` and flagged. Status `2` succeeds (posts the receipt), `0` pending, `-1`/`-2` failed, `-3` flags a charge-back. Audits `PAYMENT_PENDING`, `PAYMENT_SUCCEEDED`, `PAYMENT_FAILED`, `PAYMENT_NOTIFICATION_REJECTED`, `PAYMENT_CHARGEBACK` |

The web page is `/pay#<token>` (outside the signed-in app): it reads the token from the fragment, clears it from the
address bar, shows the payment, and posts the payer's details and the signed fields straight to PayHere.

## Production operations (MB-14a)

Provider-neutral endpoints and behaviour for hosting (D9 is open). All in-memory parts are per API process and start
again at zero on every restart; two API processes each count and limit on their own (risk R13).

| Method | Path | Who | Answer |
|---|---|---|---|
| GET | `/health` | anyone | Unchanged V1 answer `{"status":"UP"}` after a query against PostgreSQL; kept for existing monitors (`scripts/health.mjs`). |
| GET | `/health/live` | anyone | Liveness: 200 `{"status":"UP"}` while the process serves requests. Touches no database, so a slow database never gets a healthy process restarted. `Cache-Control: no-store`. |
| GET | `/health/ready` | anyone | Readiness: 200 `{"status":"UP","checks":{"database":"UP","migrations":"UP","disk":"UP"}}`, or 503 with `"status":"DOWN"` and the failed check(s) `DOWN`; right after start, before the first probe has finished, 503 with every check `CHECKING`. Answered from the last probe: a probe thread runs the checks (one at a time) and its result serves for `APP_READINESS_CACHE` (3 s); a later request starts one new probe and waits at most 100 ms for it (`app.operations.readiness.answer-wait`), otherwise it gets the last known answer (up to 60 s old). `database`: `SELECT 1` within `app.operations.readiness.timeout` (`APP_READINESS_TIMEOUT`, 2 s, connection wait included; the probe connection gets that as its network timeout); a probe still running after the timeout is `DOWN`, and after three timeouts it is abandoned and replaced, so readiness recovers after a network partition. `migrations`: the newest successful Flyway migration equals the newest this build ships and none failed; a database ahead of the build (an expand step) is `UP` and adds `"migrationsAhead":true`, one behind is `DOWN`. `disk`: every `APP_READINESS_DISK_PATHS` folder (comma-separated; the JVM temporary folder by default) has `APP_READINESS_MIN_FREE_DISK_MB` (512) free. The body names no version, path, size or error. `Cache-Control: no-store`. |
| GET | `/version` | signed-in users and platform operators | Workspace administrators and platform operators: `{"version":"0.1.0","commit":"1a2b3c4d5e6f","buildTime":"2026-12-22T02:25:38.631Z"}` from `META-INF/build-info.properties` (spring-boot-maven-plugin `build-info`); `commit` is the build's `-Dgit.commit=<sha>` or `APP_BUILD_COMMIT` at run time (7–40 hex digits, shown as 12), else `unknown`; `buildTime` is `null` without build information. Every other role, and everyone in the hosted demo: `{"version":"0.1.0"}`. Signed out: 401. Shown at the foot of the web profile dialog. |
| GET | `/auth/config` | anyone | `version` is now the build's release number (was a fixed `"0.1.0"`); the commit and build time stay behind sign-in. |
| GET | `/auth/config` | anyone | `demoPersonas` (24 December 2026): whether `POST /auth/demo` is open (the `hosted-demo` profile, or the local demo with `app.demo.show-sample-accounts=true`; otherwise it answers 404). Demo sign-in (23 December 2026): the local `demo` profile alone (never `hosted-demo` or any other profile), and only with `app.demo.show-sample-accounts=true`, adds `demoAccounts`, `[{"role":"platform"\|"admin","label","email","password"}]`, the demo's sample sign-ins that still hold their sample password (`platform.DemoAccounts`; see `docs/FEATURES.md`). Outside the demo the key is absent. |
| GET | `/operator/metrics` | verified platform operators | See below. Workspace users 403 `OPERATOR_ONLY`; signed out 401. |

**Why `/version` needs a session.** The release number is public through `/auth/config` (the sign-in page shows it),
but the exact commit and build time tell an attacker which fixes a server lacks, so they are for the people who report
problems and run the service: workspace administrators (the profile dialog, support requests) and platform operators.
In the hosted demo any visitor can pick the administrator persona, so nobody gets them there. The probes are anonymous because load balancers and container
healthchecks cannot sign in; they reveal only UP/DOWN.

**Request ids.** `X-Request-Id` (8–128 characters: letters, digits, `.`, `_`, `:`, `-`, starting with a letter or
digit) is kept when valid and sent by a trusted proxy (`TRUSTED_PROXIES`: the Caddy gateway sets its own UUID and
nginx passes it on, or sets its own), and generated (UUID) otherwise, so a line break, an overlong value or an id a
client chose never reaches the logs. It is echoed in the response header and in every problem body as `requestId` (the
429 below included), and put into the logging context with `tenantId`, `userId` and `route`.

**Logs.** Console text by default; `APP_LOG_FORMAT=json` (or the `staging` profile) switches to one JSON object per line
in Elastic Common Schema (Spring Boot's built-in structured logging, no extra library), carrying the logging-context
keys as fields. `ecs`, `logstash` and `gelf` name a layout directly; any other value stops the start with a message.
Query strings, request bodies, passwords, codes and tokens are never logged.

**Request limit.** Token buckets in memory, per user and per workspace. A signed-in user's request takes a token from
the user's own bucket first (`APP_RATE_LIMIT_USER_BURST`, 200, at once; `APP_RATE_LIMIT_USER_PER_MINUTE`, 600,
sustained), then from the workspace's (`APP_RATE_LIMIT_BURST`, 600; `APP_RATE_LIMIT_PER_MINUTE`, 3000), so one user
reaches their own limit (`USER_RATE_LIMITED`) long before the workspace's (`WORKSPACE_RATE_LIMITED`) and cannot starve
their colleagues. Over either the request is answered 429 with `Retry-After` in whole seconds before the session is
revalidated or a controller runs; a refused request takes no token from either bucket, so waiting the `Retry-After` is
always enough. A session still finishing its sign-in (two-step code pending, forced password change, two-step set-up)
has a bucket of its own at the user rate and never draws on the workspace's. In the hosted demo, where every visitor
shares the demo workspace and its personas, every session has its own bucket instead (`per-session`); the workspace
bucket is not used there. Never limited: health probes, `/api/auth/**` (identity, CSRF, sign-out, password change and
the two-step code always answer; those routes have their own attempt limits), signed-out requests and platform
operators. Per-workspace overrides go in the configuration file (`app.operations.rate-limit.workspaces.<workspace id>:
<per minute>`, the workspace bucket and its users' buckets scaling in proportion; `0` exempts the workspace and its
users); a user bucket is never larger than its workspace's. `APP_RATE_LIMIT_ENABLED=false` switches it off (the test
profile does). At most `app.operations.rate-limit.max-workspaces` (10,000) workspace buckets and `max-sessions`
(50,000) user and session buckets (each table on its own) are kept; idle buckets are dropped first and a key that still
finds no room is let through (fail open, logged at most once a minute). The first refusal per workspace per 10 minutes
is recorded as the rate-limited security event `WORKSPACE_RATE_LIMITED`: in the workspace's audit trail
(Administration → Audit, naming the user whose request hit the limit), in the platform audit (operator console) and as
a WARN log line; the first per user as `USER_RATE_LIMITED` in the workspace's audit trail and the log; a throttled
session only in the log (never with its session id).

**Why the limit runs before the session check.** The principal it counts is the one the server stored in the session
(a client cannot choose it), and counting needs nothing the per-request revalidation could change. A revoked session
is counted for at most the one request on which the session check ends it, and is signed out (never limited)
afterwards; in exchange, a principal over its limit costs no `users`/`tenants` query at all. `/api/auth/**` and
requests within the limit still run that query.

**Operator metrics** (`GET /operator/metrics`): `{generatedAt, processStartedAt, inMemoryCountersResetOnRestart, build,
requests, rateLimit, connectionPool, readiness, jobs, outbox, jvm}`. `requests` has totals, `signedOut`,
`platformOperators`, and per workspace (by id, never by name; at most `app.operations.metrics.max-workspaces`, 500,
then counted together as `otherWorkspaces`) the request count, 4xx, 5xx, 429 (`throttled`), average milliseconds and
latency buckets (`latencyBucketsMillis`: <=50, <=100, <=250, <=500, <=1000, <=2500, <=5000, <=10000, >10000); health
probes are not counted. `rateLimit` has the settings, the bucket counts and the refusals by workspace, user and
session. `connectionPool` is HikariCP's
active/idle/total/waiting (`pooled:false` for the unpooled demo and test data sources). `readiness` adds the migration
versions, the database error class, each disk's free and total MB, when the probe ran (`checkedAt`) and the probes
started, abandoned and still alive after abandonment. `jobs` is the background-job queue depth across
workspaces (`queued`, `due`, `oldestDueAt`, `running`, `dead`) and `outbox` the delivery backlog (`unrelayed`,
`oldestUnrelayedAt`, `undelivered`). No payload, workspace name or email address appears.

## MB-0h client modules (V113 contract)

Owner request, 22 December 2026: DexLanka (the platform operator) sells each client only the parts it pays for, for
example client A *POS + Accounts + Inventory*, client C the same *+ Warehouse*, others full manufacturing. Every
client's data stays in its own workspace; a module only decides what the workspace's users can open.

**Module catalog** (`entitlements/modules.json`, read by the API and the web build). Codes never change; V113 adds
`INVENTORY`, `WAREHOUSE` and `MANUFACTURING`, carved out of the old core, and renames the core to *Base*.

| Code | Label | Requires | Pages | Owns (API, `/api/state` sections) |
|---|---|---|---|---|
| `CORE` | Base (always on) | — | `/`, `/products`, `/settings` | items, categories, templates, units, partners, organization, users, administration, approval policies, taxes, defect and reason codes, imports, audit, Ask ERP, backdating, licence; sections `company`, `factories`, `warehouses`, `partners`, `items`, `metrics`, `sync`, … |
| `INVENTORY` | Inventory | — | `/inventory`, `/quality` | `/inventory/**` except warehouses and transfers (lots, ledger, adjustments, cycle counts, valuation, settings), `/items/{id}/movements`, lot release: `/quality/inspections/**`, `/quality/{id}/inspect`; sections `lots`, `inspections` |
| `WAREHOUSE` | Warehouses | `INVENTORY` | — (tabs: Inventory → Transfers, Warehouses; Administration → Site access) | `/inventory/warehouses/**`, `/inventory/transfers/**`, `/admin/site-access/**`; section `site_access` |
| `MANUFACTURING` | Manufacturing | `INVENTORY` | `/manufacturing`, `/planning`, `/boms`, `/routings`, `/shopfloor`, `/machines`, `/costing`, `/reports` | `/manufacturing/**`, `/operations/**`, `/planning/**`, `/boms/**`, `/routings/**`, `/calendars/**`, `/skills/**`, `/machines/**`, `/maintenance/machines/**` (work-center status and meter), `/schedule/next`, `/schedule/orders/{id}`, `/costing/**`, `/reports/costs`; sections `machines`, `orders`, `boms`, `bomLines`, `bomCosts`, `mrp`, `trend`, `costing`, `industry_packages` |
| `SALES_PROCUREMENT` | Sales and procurement | `INVENTORY` | unchanged | unchanged |
| `QUALITY` | Quality management and traceability | `INVENTORY` | unchanged | unchanged |
| `MAINTENANCE` | Maintenance | `MANUFACTURING` | unchanged | unchanged |
| `SCHEDULING_PERFORMANCE` | Scheduling and performance | `MANUFACTURING` | unchanged | unchanged |
| `FINANCE` | Finance and accounting | — | unchanged | unchanged |
| `ANALYTICS` | Analytics and forecasting | `INVENTORY` (security review, 22 December 2026: every figure it shows comes from stock, sales or production; counts of a section that is off read as zero) | unchanged | unchanged |
| `TELEMETRY` | Telemetry | `MANUFACTURING` | unchanged | unchanged |
| `WORKFORCE` | Workforce and HR basics | `MANUFACTURING` | unchanged | unchanged |
| `POS` | Point of sale | `INVENTORY` | unchanged | unchanged |

Each module in `modules.json` gains `requires` (codes). Every `/api` route of the tenant app belongs to exactly one
module, or is declared core in the `CORE` entry's `api` list; a test walks every Spring mapping and fails otherwise.
A path matching a module's `except` pattern is checked against the next modules (V42 sent it to the core).
Why the less obvious ones: quality *inspections* release every quarantined lot (purchase receipts, opening stock,
sales and till returns), so they are Inventory, not production QC; cycle counts are a shop's stocktake, so Inventory;
`/reports` is the production cost register (the journal stays FINANCE and Accounting has the ledger); calendars and
skills belong to Routings & shifts, which is why Workforce requires Manufacturing.

**Behaviour for workspace users** (unchanged codes): a route of a module the workspace lacks answers 403
`{message, code: "MODULE_NOT_ENTITLED", module}` before the body is read. `/state` omits the sections of a missing
module; sections the web types as required arrays come back as `[]` instead (`orders`, `machines`, `boms`,
`bomLines`, `mrp`, `trend`, `lots`, `inspections`, and as before `sales`, `purchases`). `GET /auth/me`
`entitlements.modules` lists `CORE` and the workspace's effective modules in catalog order. Turning a module off
hides and blocks it at once; no row is deleted, and turning it on again shows everything as it was.

**Effective modules.** A workspace either follows its plan (`source: "PLAN"`: the plan's modules, including later
plan edits and plan changes) or has a custom set chosen by the operator (`source: "CUSTOM"`: stays as chosen when the
plan is edited or changed, until the operator returns it to the plan). Plans are reusable templates (for example
*POS + Accounts + Inventory*); the seat limit and trial always come from the plan. The `STANDARD` plan and workspaces
without a subscription keep every module. V113 gives every existing plan the three new modules, so no workspace loses
anything.

**Operator routes** (platform operators only, `OperatorModulesController`; commands need CSRF and an
`Idempotency-Key`; replaying a key with the same body returns the stored answer).

| Method | Path | Contract |
|---|---|---|
| GET | `/operator/modules` | `{modules:[{code,label,description,group,core,requires,requiredBy,pages}]}` in catalog order, `CORE` first. `group` is a display heading: `Base`, `Stock`, `Production`, `Sales & POS`, `Finance` or `Other`. |
| GET | `/operator/workspaces/{id}/modules` | The workspace's module state (below). Audited `WORKSPACE_MODULES_VIEWED`. 404 for an unknown workspace. |
| POST | `/operator/workspaces/{id}/modules` | `{modules:[code…], expectedRevision, reason}` sets a custom set (optional codes only; `CORE` is implied and refused, like duplicates and unknown codes). |
| POST | `/operator/workspaces/{id}/modules/apply-template` | `{planCode, expectedRevision, reason}` copies an active plan's modules as the workspace's custom set (`templateCode` = that plan). The workspace's own plan, seats and trial do not change. |
| POST | `/operator/workspaces/{id}/modules/use-plan` | `{expectedRevision, reason}` drops the custom set: the workspace follows its plan again. |
| POST | `/operator/plans` | Unchanged body; now accepts the new codes and refuses a set with a missing requirement (409 below). |
| POST | `/operator/workspaces` | Provisioning takes an optional `modules:[code…]` (same rules and 409s as setting modules). Omitted, `null` or exactly the plan's modules: the workspace follows its plan (`source: "PLAN"`). Any other set becomes the workspace's own (`source: "CUSTOM"`, revision 1). The answer adds `modules` (effective, catalog order). |
| GET | `/operator/workspaces`, `/operator/workspaces/{id}` | Each workspace adds `modules` (effective optional codes, catalog order), `modulesSource` (`PLAN` or `CUSTOM`) and `lastActivityAt` (the later of the newest entry in the workspace's audit trail, including service-provider changes, and the newest user sign-in; null if neither). |

`reason` is 5–400 characters; `expectedRevision` is a whole number ≥ 0. The module state (answer of every route
above except the catalog; commands add `changed`):

```json
{
  "workspaceId": "…", "workspaceName": "Lanka Corner Store", "status": "ACTIVE",
  "revision": 3, "source": "CUSTOM", "templateCode": "RETAIL_POS",
  "plan": {"code": "RETAIL_POS", "name": "POS + Accounts + Inventory"},
  "planModules": ["INVENTORY", "FINANCE", "POS"],
  "modules": ["INVENTORY", "WAREHOUSE", "FINANCE", "POS"],
  "updatedAt": "2026-12-22T10:15:00Z", "updatedBy": "DexLanka operator",
  "catalog": [{"code": "CORE", "label": "Base", "description": "…", "group": "Base", "core": true, "requires": [], "requiredBy": [], "enabled": true}, …],
  "changed": true
}
```

`modules` and `planModules` list optional codes in catalog order (`CORE` is always included and never listed).
`revision` starts at 0 and goes up by one with every change; `templateCode` is null for a hand-picked set or
`source: "PLAN"`; `updatedAt`/`updatedBy` are null until the first change.

**Errors.** 409 ProblemDetail (`detail` is the message):
- `code: "MODULE_DEPENDENCY"`, `missing: [{module, requires}]` — for example "Warehouses needs Inventory. Turn on
  Inventory too, or turn off Warehouses." Checked on every save: workspace sets, templates applied and plans.
- `code: "STALE_REVISION"`, `currentRevision` — the set changed since the operator loaded it; reload and retry.
- unknown, duplicate or `CORE` codes, an inactive or unknown template plan: 409 with a message, like plans.

Setting exactly the current custom set is a no-op: 200 with `changed: false`, no new revision, no audit entry, even
with an older `expectedRevision`. Every change is audited in the platform audit (`WORKSPACE_MODULES_CHANGED`, detail
with the modules before and after, the template and the reason) and in the workspace's own audit trail
(`WORKSPACE_MODULES_CHANGED`, by "<operator> (service provider)", with before/after values).

## Companies and memberships (MB-28a, V121)

A workspace (tenant) holds one or more **companies** (legal entities). Documents, stock, production, the ledger,
accounting periods, approval policies, tax registration and the audit trail belong to one company; items, partners,
units, BOMs, routings, sites, warehouses, machines, the chart of accounts and tax codes are shared by the companies of
the workspace (classification: [MODEL.md](../database/MODEL.md#companies-and-memberships-v121__company_layersql-mb-28a)).
Every existing workspace has one **primary company** (code `MAIN`, id = the workspace id) holding all existing data, so a
single-company workspace and its clients work unchanged.

Each signed-in session works in one company: the user's home company at sign-in, another one after a switch. Every
read and write is scoped to that company: a record of another company answers **404** exactly like a record of another
workspace, lists, exports and `/state` leave it out, and the database refuses a row attached to a document of another
company. The session's role is the role of the user's **membership** in that company (the home membership always
carries the user's role from Administration → Users).

| Method | Path | Notes |
|---|---|---|
| GET | `/auth/me` | Adds `company` `{id, code, name, legal_name, primary_company}` (the session company) and `companies[]` `{id, code, name, role, primary_company}` (active memberships). The web shows a company switcher when there is more than one. |
| POST | `/auth/company` | `{company}` switches the session to that membership without signing in again: new session id, same sign-in, the role of that membership; audited as `COMPANY_SWITCHED` in the new company. No `Idempotency-Key` needed. 404 without an active membership in an active company. Allowed in a read-only workspace. |
| GET | `/admin/companies` | ADMIN: `{current, items[]}` with `code, name, legal_name, active, primary_company, members, my_role, manage`. |
| GET | `/admin/companies/{id}` | ADMIN with an ADMIN membership in that company (404 otherwise): the company, `members[]` `{user_id, name, email, active, role, home}` and `candidates[]` (active users without a membership). |
| POST | `/admin/companies` | `{code, name, legalName?}` (code: 1–20 capital letters, digits, `-`, `_`, unique in the workspace). The creator becomes the company's administrator. `COMPANY_CREATED`. |
| POST | `/admin/companies/{id}` | `{name, legalName?, active}`. The primary company stays active; the session's own company and a company that is an active user's home company cannot be deactivated (409; deactivate those users first). A deactivated company ends the sessions working in it. `COMPANY_UPDATED` with before/after values. |
| POST | `/admin/companies/{id}/members` | `{userId, role}` grants a membership or changes its role. Refused (409) in the user's home company (change the role under Users) and for an ADMIN role of a warehouse-scoped user; the last company administrator cannot be demoted. `MEMBERSHIP_GRANTED` / `MEMBERSHIP_CHANGED`. |
| POST | `/admin/companies/{id}/members/{userId}/remove` | Removes a membership (never the home membership or the last active administrator). A session working in that company ends on its next request. `MEMBERSHIP_REMOVED`. |

Company commands need the ADMIN role in the session company and, for an existing company, an ADMIN membership in that
company. Per company: accounting periods (closing a period in one company does not close it in another),
approval policies (`/admin/approval-policies`; a new company starts from the defaults), the credit policy
(`/sales/credit-policy`, `WARN` until set), tax settings (`/tax/settings`, `/tax/ird/profile`: TIN, VAT filing, SSCL
activity, regime), the credit exposure of a customer and the import history (`/admin/imports`; the same opening stock
file can be imported once into each company).

User accounts belong to the workspace, each with a **home company** (the session company of the administrator who
created it; the primary company for every existing account). `GET /admin/users` lists the accounts whose home company
is the session company, and `/admin/users/{id}`, `/deactivate`, `/reactivate`, `/reset-password` and `/reset-mfa`
answer 404 for an account of another company, so an administrator of one company cannot take over an account of
another. An `Idempotency-Key` used in one company is refused with 409 in another (never replayed across companies).

Work centers are shared by the companies of a workspace. A schedule run (`/schedule/**`) plans the whole plant, but
every order, operation, pin and late order it shows belongs to the session company; on the Gantt another company's
operations are `blocks` of kind `COMPANY` (booked time, no order), and `/schedule/orders/{id}`, pins and duration
estimates of another company's order answer 404. Starting an operation or maintenance on a work center that runs
another company's order is refused without naming that order (409). OEE (`/performance/**`) stays per work center.
Document numbers stay unique per workspace; per-company numbering series are MB-11b (the hook is `Store.number`).
`/state` `company` keeps its row shape and adds `company_id` and `company_code`; `name` is the company's name outside
the primary company.

Fiscal years (`/accounting/year-end/**`) are per company: closing a year in one company does not close it in another;
the fiscal-year start month is one per workspace and is locked by a closed or closing year of any company. A product
import (`/admin/import-jobs`) runs its background chunks in the company it was started in, with the role held there.
POS, bank reconciliation, workforce, serials, sourcing and costing stay workspace-level in MB-28a (see MODEL.md).

## V129 sign-in (MB-2a/2b/2c/2g)

One **person** signs in once and may belong to several workspaces. The e-mail is unique on the person, and a `users`
row is the person's membership of one workspace. Design, threat model and the expand-and-contract plan:
[SIGN_IN.md](../security/SIGN_IN.md). **Gate-15 human review is still required before customers.**

| Route | Who | What |
| --- | --- | --- |
| `GET /auth/workspaces`, `POST /auth/workspace {workspace}` | signed in | The person's workspaces; switch, with a new session id (404 not a member, 409 already there) |
| `GET /auth/sessions` | signed in | The person's signed-in browsers (`device`, `browser`, `place`, `workspace`, `method`, `signedInAt`, `lastActiveAt`, `expiresAt`, `current`), `idleMinutes`, `absoluteHours` |
| `POST /auth/sessions/{id}/revoke`, `POST /auth/sessions/revoke-others` | signed in | Sign out one other browser (409 for this one, 404 another person's) or all others (`ended`) |
| `POST /auth/password-reset/request {email}` | public | Always 202 with the same body and the same minimum time; at most 3 links an hour per person; link valid 30 minutes |
| `POST /auth/password-reset/check {token}`, `POST /auth/password-reset {token,password}` | public | Check, then use once; ends every session of the person |
| `POST /auth/email-verification/send`, `POST /auth/email-verification {token}` | signed in, public | Confirm the address (24 hours, 3 an hour) |
| `POST /auth/invitation/check {token}`, `POST /auth/invitation/accept {token,name?,password?,timeZone?}` | public | A new address chooses a name and password; an existing one must be signed in as that person (409 `SIGN_IN_REQUIRED`) |
| `GET/POST /admin/invitations`, `POST /admin/invitations/{id}/resend`, `POST /admin/invitations/{id}/revoke` | ADMIN | Invite with a role and home company (7 days); `link` is in the answer once when it could not be e-mailed |
| `POST /admin/users/{id}/revoke-sessions` | ADMIN | Sign a user out of this workspace on every device (409 yourself) |

How the routes behave:

- **Unusable links.** Every unusable link answers one 400 problem with `code: LINK_INVALID` and counts against the
  client address (429 with `Retry-After` after repeated failures). Tokens travel in the link fragment (`#token=…`).
- **Login time zone.** `POST /auth/login` also accepts `timeZone` (IANA), used for the device list.
- **Account details.** `/auth/me` adds `emailVerified` and `workspaces`.
- **Admin resets.** `reset-password` and `reset-mfa` answer 409 for a person who also belongs to another workspace.
- **Lifetimes.** The server enforces sessions at 30 minutes idle and 12 hours absolute; an ended session answers 401.

## V131 online cake orders (Phase C11)

A shop's own cake order page with a deposit. Package `lk.dexlanka.erp.cakeportal` (`CakePortalController`,
`CakePortalSetup`, `CakePortalRequests`, `PublicCakePortal`, `CakePricing`, `CakeDates`, `CakePhotos`,
`CakePortalLinks`), `pos.OnlineCakeOrders` (the booking), `payments.PortalDeposits` (the PayHere hook),
`notifications.NotificationCakePortalConsumer`. POS plan module. Every staff write takes an `Idempotency-Key`; 403
(role), 404 (another workspace's record), 409 (rule, the message under `detail`).

**Staff routes** (readers ADMIN, SALES, FINANCE; editors SALES and ADMIN; Finance verifies transfers)

| Route | Roles | Body / query | Answer |
|---|---|---|---|
| `GET /api/pos/online-cakes/settings` | readers | — | `{configured, settings {enabled, slug, shop_name, intro, register_id, lead_days, max_days_ahead, open_days, opens_at, closes_at, slot_minutes, daily_limit, hourly_limit, deposit_kind, deposit_percent, deposit_fixed, message_max, message_price, payhere, transfer_method_id, bank_instructions, version}, slug_url, share_url, online_payments_ready, registers, transfer_methods, products}` |
| `POST /api/pos/online-cakes/settings` | editors | `{enabled, slug? ([a-z0-9][a-z0-9-]{1,38}[a-z0-9]), shopName?, intro?, registerId?, leadDays (0–60), maxDaysAhead (1–365), openDays ("1234567", ISO weekdays), opensAt, closesAt (HH:mm), slotMinutes (15, 30 or 60), dailyLimit? (1–500), hourlyLimit (1–500), depositKind PERCENT\|FIXED, depositPercent (0 < p ≤ 100), depositFixed?, messageMax (0–120), messagePrice, payhere, transferMethodId? (a BANK method with V118 verification), bankInstructions?}` | the view. Turning the page on needs a register and at least one way to pay the deposit. 409 "Another shop already uses this order page address". Audit `CAKE_PORTAL_SETTINGS_SAVED` |
| `POST /api/pos/online-cakes/settings/rotate-link` | editors | `{}` | `{share_version}`; the previous `/order#<token>` stops working. Audit `CAKE_PORTAL_LINK_ROTATED` |
| `GET /api/pos/online-cakes/products` | readers | — | `{items}` |
| `POST /api/pos/online-cakes/products`, `POST /api/pos/online-cakes/products/{id}` | editors | `{code, name, description?, itemId? (its photo shows on the page), leadDays? (0–60, else the shop's), options {sizes: [{code, label, price, quantity?}] (≥ 1; quantity: how many of the linked item one cake of the size is, what the bake plan counts, 1 when absent; never shown to the customer), shapes\|flavours\|fillings: [{code, label, extra}], icings: [{code, label, extra, colour? #rrggbb}]} (≤ 12 per group), active, sortOrder?}` | the cake. Codes are stored upper case. Audit `CAKE_PORTAL_PRODUCT_SAVED` |
| `GET /api/pos/online-cakes/requests` | readers | `status?` (`REQUESTED`, `CHANGE_PROPOSED`, `AWAITING_DEPOSIT`, `CONFIRMED`, `DECLINED`, `CANCELLED`, `EXPIRED`: an open request past its pickup), `q?`, `after?`, `limit` 1–100 (50) | `{items, next, counts}` |
| `GET /api/pos/online-cakes/requests/{id}` | readers | — | the request with `photos` (data URLs), `events`, `payments` (its PORTAL_DEPOSIT intents), `order` and `status_url` (to send the customer again) |
| `GET /api/pos/online-cakes/requests/{id}/statement-lines` | FINANCE, ADMIN | — | unmatched credits on the transfer method's bank account inside the V118 match window, best first |
| `POST …/requests/{id}/accept` | editors | `{note?}` | `AWAITING_DEPOSIT` with the deposit (percentage half up, at least Rs. 1, or the fixed amount, never above the price). 409 when the pickup has passed or the day is booked out. The customer is told (`CAKE_REQUEST_ACCEPTED`) |
| `POST …/requests/{id}/decline` | editors | `{reason}` (3–400) | `DECLINED`; the reason goes to the customer |
| `POST …/requests/{id}/propose` | editors | `{price?, pickupDate?, pickupTime?, note}` | `CHANGE_PROPOSED`; the customer accepts (→ `AWAITING_DEPOSIT` at the new price and time) or turns it down (→ `CANCELLED`) on the status page |
| `POST …/requests/{id}/cancel` | editors | `{reason}` | `CANCELLED` (accepted, deposit not paid; an open payment link is closed) |
| `POST …/requests/{id}/verify-transfer` | FINANCE, ADMIN | `{statementLineId, note?}` | `{id, status: CONFIRMED, receipt, order_id, order_number}`: the deposit is received as a customer advance (receipt Dr the bank / Cr `CUSTOMER_ADVANCES`), the statement line matched, and the cake order booked |

**Public routes** (no session, POST with a CSRF token, no session cookie set; one 404 for an unknown, retired or
switched-off address; per-address limits: reads 60 a minute, writes 10 a minute, requests 5 an hour)

| Route | Body | Answer |
|---|---|---|
| `POST /api/public/cake-portal/shop` | `{slug}` or `{token}` | `{shop {name, intro, logo, color}, products [{id, code, name, description, lead_days, options, earliest, image}], rules {today, now, lead_days, max_days_ahead, open_days, opens_at, closes_at, slot_minutes, min_hours, full_days}, message {max, price}, deposit {kind, percent, fixed}, payments {payhere, bank_transfer}, ticket, currency}` |
| `POST /api/public/cake-portal/quote` | `{shop, productId, size?, shape?, flavour?, filling?, icing?, message?}` | `{parts, message_price, total, deposit}` |
| `POST /api/public/cake-portal/requests` | `{shop, ticket, website (must be empty), productId, size?, shape?, flavour?, filling?, icing?, message?, notes?, pickupDate, pickupTime, name, mobile (07X), email?, language en\|si\|ta, expectedTotal, photos (≤ 3 data URLs, JPEG/PNG/WebP ≤ 300 KB), key}` | `{id, number, token, status_url}`. 400 for a filled `website`; 409 for a ticket younger than 4 seconds or older than its validity, a total that differs from the server's price, a pickup time the rules refuse or a booked-out day; 429 past the address or shop limits. The owner is told (`OWNER_CAKE_REQUEST`), the customer receives the status link (`CAKE_REQUEST_RECEIVED`) |
| `POST /api/public/cake-portal/status` | `{token}` | the request as the customer may see it (mobile masked), the proposal, how to pay and the history |
| `POST /api/public/cake-portal/respond` | `{token, accept}` | `{status}` |
| `POST /api/public/cake-portal/pay` | `{token}` | `{link, amount, sandbox}`: a `PORTAL_DEPOSIT` payment link (`/pay#<token>`). PayHere's success books the cake order with the deposit as its advance (`ONLINE_PAYMENT_CLEARING` → `CUSTOMER_ADVANCES`) |
| `POST /api/public/cake-portal/transfer` | `{token, reference?}` | `{status}`; Finance then verifies it (`cake_portal.transfers_reported` in `/api/state`) |

State key `cake_portal` (ADMIN, SALES, FINANCE): `{enabled, requested, change_proposed, awaiting_deposit,
transfers_reported, oldest_requested}`. Pages: `/order/<slug>`, `/order#<share token>` and `/cake-order#<status
token>` (served by the packaged web without a session).

## V134 Ask ERP in Sinhala and English (D14)

Package `lk.dexlanka.erp.assistant`: `AssistantLanguage` (detection), `AssistantIntents` (the owner questions),
`AssistantPhrases` and `resources/assistant/phrases/{en,si,si-Latn}.properties` (the answer templates, UTF-8),
`OwnerAnswers` (the new reads). No new route, table, state key or demo seed; read-only; the tenant scope, the
`AskRateLimit` and the audit are unchanged.

| Route | Change |
|---|---|
| `GET /api/assistant/settings` (every role but CASHIER) | Adds `examples: [{language, label, questions}]`, one set per language: `en` (English), `si` (සිංහල) and `si-Latn` (Singlish), up to 10 tap-to-ask questions each, limited to the plan and the role like the answers (bake plan, cake orders and margins only when the workspace has an active bake recipe; branches only with two or more active branches; wholesale only with wholesale customers). Empty when no owner question applies. |
| `POST /api/assistant/ask` | Adds `language` to the answer: the language `summary` and `facts` are written in (`en`, `si`, `si-Latn`; `ta`/`ta-Latn` only for a model-written answer). A Sinhala or Singlish question that matches an owner question is answered in that language from the templates, with no `notice`; a Sinhala-script question with no template is answered in English with a `notice` in Sinhala (Tamil: in English, as before). |

**Owner questions answered without a model** (each reads what its page reads, gated by the page's plan module,
`ReadAccess` for the role and `FieldAccess` for money; otherwise the answer is the role or plan note, in the
question's language). Amounts are `Rs. 12,450` (cents only when present); dates ISO.

| Question | Read (page) | Default period |
|---|---|---|
| Sales today / yesterday | the till report, invoices and sales orders, each shown on its own (`/pos?tab=reports`) | as asked; "sales" alone: this month (unchanged) |
| Receipts (till takings) | `GET /api/pos/reports/summary` (`/pos?tab=reports`); a cashier: their own | today |
| Cash difference | the counted sessions of the till report (`/pos?tab=sessions`): short, over or exact, plus shifts in review or still open | today |
| Top sellers | till receipt lines and sales order lines by quantity (unchanged, `/sales`) | this month |
| Low stock | items at or below their reorder point (unchanged, `/inventory?tab=reorder`) | — |
| Expiring stock | released lots with stock expiring in the window (`/inventory?tab=lots`) | 30 days; "this week": 7 days; "tomorrow": 1 day |
| Tomorrow's bake | `GET /api/bakery/plan?date=` (`/bake-plan`): the saved plan's lines, else the suggestions; short ingredients | tomorrow ("today" when asked) |
| Cake orders due | `GET /api/pos/pickups/monitor?kind=CAKE&status=OPEN` (`/pos?tab=pickup-monitor`): stage, balance due, overdue pickups | next 7 days ("today", "tomorrow", "this month") |
| Waste | `GET /api/waste/report` (`/waste?tab=report`): cost, units, waste %, top three, change on the period before | last 7 days |
| Margin alerts | open `margin_alerts` (`/margins`) | — |
| Payments to verify | `GET /api/pos/bank-transfers?status=PENDING` (`/pos?tab=bank-transfers`): count, amount, overdue, oldest | — |
| Branch comparison | `GET /api/branches/performance` (`/branches?tab=performance`): net sales and waste per branch | last 7 days |
| Wholesale credit due | `GET /api/wholesale/customers` credit + receivables ageing (`/wholesale?tab=customers`): owed, overdue, over limit or on hold | today |

Questions that match no owner question keep the V63 order (guides, model classification, refusal). The model path is
unchanged (same OpenRouter routing, model and privacy settings); it is told to answer in the question's language
(Singlish in Latin letters) and its numbers still pass `NumberCheck` against the evidence.
