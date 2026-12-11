# Phase 0 audit: supply domain (P5 WMS, P6 SCM, P16 LOGISTICS)

Auditor key `supply`. Repository state: branch `phase0-enterprise-audit` at `ce51523` (a copy of `main` at V67).
Documentation-only audit: no code, migrations or data were changed. Requirement rows are in `supply.csv` (87 rows:
WMS-001..042, SCM-001..028, LOG-001..017).

All paths below are relative to the repository root. `api/` = `services/erp-api/src/main/java/lk/dexlanka/erp/`,
`mig/` = `services/erp-api/src/main/resources/db/migration/`, `test/` = `services/erp-api/src/test/java/lk/dexlanka/erp/`,
`web/` = `apps/erp-web/src/`.

## Scope & coverage

**Read (targeted ranges, not whole large files):**

- Platform posting primitives: `api/platform/Store.java` (whole file, 443 lines: tenant lock, idempotency, `ledger`,
  `journal`, `quantity`), `api/platform/Actor.java`, `api/platform/WarehouseAccessEnforcement.java`.
- `inventory`: `AdjustmentPosting`, `AdjustmentService`, `InventoryRules`, `TransferService`, `CountService` (create,
  submit, post), `WarehouseService.create`, `InventoryController`, `InventoryQuery.valuation`.
- `procurement`: `ReceivingService` (whole), `PurchaseOrderService` (submit/approve/cancel/close/purchase),
  `SupplierInvoiceService` (match rules and postings), `SupplierReturnService` (header and checks), `PurchaseRules.purchasable`.
- `sales` (dispatch/delivery/returns only): `SalesService.confirm`, `dispatch`, `dispatchLine`, `post`, `writeLines`;
  `ReturnsService` (whole); `SalesCommands` dispatch/return records; `SalesController` routes.
- `manufacturing/ManufacturingService.java` lines 195-290 and 395-455 (reservation, material issue, output warehouse) because
  they are the main stock consumers.
- `catalog`: item barcode lookup (`ItemQuery`), BOM component type guards; `sites`: V37 grants; `admin/ApprovalPolicyService` header.
- Migrations: `V1` (core stock tables, trigger, immutability), `V3` (sales documents, customer returns), `V4` (item master:
  reorder qty, lead time, barcodes), `V5` (inventory documents) whole, `V6` (procurement, supplier invoices, returns) lines
  125-254, `V37` whole, `V47` `dunning_holds`.
- Tests (method lists, plus bodies of the two concurrency-relevant ones): `test/inventory/*`, `test/procurement/*`,
  `test/sales/*`, `test/ManufacturingIntegrationTest.java`, `test/catalog/ItemMasterTest.java`,
  `test/reporting/MultiLevelMrpTest.java`, `test/payables/*` (names), `test/RoleAccessMatrixTest.java` (inventory rows).
- Frontend: `web/pages/InventoryPage.tsx` tabs, `web/features/inventory/*` file list, `web/features/sales/DispatchDialog.tsx`,
  `web/features/sales/SalesOrderDrawer.tsx` (returns), `web/features/products/ItemDrawer.tsx` (barcodes tab).
- Docs: `docs/FEATURES.md` rows Inventory (11), Procurement (12), Sales/CRM (25), Payables (31), Dunning (32);
  `services/erp-api/README.md` slot table.

**Not inspected / limits:**

- I did **not run any tests** (the brief reserves the full suite for the testing auditor, and running Maven in the shared
  worktree concurrently with that run risks clobbering `target/`). "VERIFIED COMPLETE" below means a named test exercises
  the behaviour; its pass/fail comes from the testing auditor's run.
- `traceability/TraceService.java` (1,141 lines) and `RecallService` were read only for lot/delivery references; genealogy
  and recall belong to the QMS auditor.
- `InventoryQuery` (718 lines) read only for valuation; scoped-projection SQL was not reviewed line by line.
- `quality/*` (incoming inspection decisions, NCR disposition) read only where it touches stock; payables posting internals
  (`PayablesPostings`) not read.
- Frontend components were checked for presence and role gating, not rendered; no browser QA.

## How it actually works

**Stock model (ledger + trigger-maintained balance).** Stock is held per **lot**; a lot belongs to exactly one item and one
warehouse (`mig/V1__manufacturing_core.sql:14`). There is no bin/zone/location below the warehouse. Every quantity or value
change is an append-only row in `stock_ledger` (`V1:16`) written only by `Store.ledger` (`api/platform/Store.java:405-442`);
an `AFTER INSERT` trigger `apply_stock_entry` updates `stock_balances` (`V1:43-53`), checking that the row's item,
warehouse and unit match the lot and that quantity and value signs agree. `stock_balances` has
`CHECK(quantity>=0)`, `CHECK(reserved>=0 AND reserved<=quantity)` and `CHECK(value_amount>=0)` (`V1:15`), so negative
stock and consuming reserved stock are refused by the database whatever the Java does. `stock_ledger`, journals and
audit events are immutable by trigger (`V1:37-41`). Posted/cancelled adjustment, transfer and count documents and their
lines are immutable (`V5:206-261`). A positive movement into an inactive warehouse is refused (`V5:41-53`). Grep confirms
`Store.ledger` is the only writer of `stock_ledger` (callers: adjustments, transfers, receipts, supplier returns,
dispatch, customer returns, MO issue/output, quality scrap/rework, maintenance spares, opening-stock import, demo seeds).

**Concurrency.** Every write command runs inside `@Transactional` + `Store.once`, which first takes
`SELECT id FROM tenants WHERE id=? FOR UPDATE` (`Store.java:118-120,128-131`): all commands of a tenant are serialized.
On top, issues lock the balance row (`Store.java:418`), MO reservation locks candidate balances `FOR UPDATE OF b`
(`api/manufacturing/ManufacturingService.java:223`), dispatch locks the lot balance (`api/sales/SalesService.java:296`),
headers are locked (`AdjustmentPosting.java:216`, `TransferService.java:93`). Every `@Transactional` command in
inventory/procurement/sales uses `s.once` (counted per file). Concurrency test:
`ManufacturingIntegrationTest.concurrentFinalStockReservationsHaveOneWinner` (`test/ManufacturingIntegrationTest.java:180`).
There is no concurrent dispatch or concurrent adjustment test; the DB check constraints are the backstop.

**Valuation.** Specific-lot actual cost: a receipt is valued at the PO line's base unit cost (`ReceivingService.java:136-137`);
a partial issue removes the lot's average value, a full depletion removes exactly the remaining value (`Store.java:417-425`).
MO reservations pick RELEASED lots oldest first (`ManufacturingService.java:223`), spare parts too
(`api/maintenance/SparePartService.java:68`); dispatch takes whatever lots the user chooses (FIFO is a UI "fill oldest
first" button, `web/features/sales/DispatchDialog.tsx:56`). GL account follows item type, not warehouse
(`InventoryRules.java:81-83`); transfers post no journal. Purchase price variances go to `PURCHASE_PRICE_VARIANCE`; lot
costs are never revalued (`SupplierInvoiceService.java:28-37,303-325`). The period-close checklist reconciles stock
valuation to `RAW_INVENTORY + FG_INVENTORY` (`api/accounting/PeriodCloseQuery.java:536-564`). Method is not configurable.

**Stock states.** Lot status `QUARANTINE | RELEASED | REJECTED` (`V1:14`); reserved quantity on the balance (MO
reservations only, `V1:17` FK to `manufacturing_orders`); available = quantity − reserved
(`InventoryRules.java:49-51`). Goods receipts, production output and customer returns enter QUARANTINE with an
inspection; only RELEASED lots can be reserved, issued or dispatched (`ManufacturingService.java:223,259`,
`SalesService.java:299`); purchase lots awaiting incoming inspection cannot be adjusted, transferred or counted
(`InventoryRules.java:57-66`). Valuation splits released/quarantine/rejected/reserved value per warehouse
(`InventoryQuery.java:103-132`). There is no damaged, in-transit, incoming or outgoing *stock* state.

**Adjustments.** `POST /api/inventory/adjustments` (WAREHOUSE, PLANNER) creates a DRAFT with lines DECREASE / INCREASE /
FOUND, reason-restricted (`AdjustmentPosting.java:39-45,58-140`). `post` re-values and asks the `STOCK_ADJUSTMENT`
approval policy (default gross value above Rs. 50,000, `V5:71`, `ApprovalPolicyService`): either posts or parks as
APPROVAL_REQUIRED; `approve` requires a policy approver role and a person other than creator and submitter
(`AdjustmentPosting.java:186-197`). Posting writes one ledger row per line and balanced journals per inventory account
against `INVENTORY_ADJUSTMENT`, then audits. Reserved stock cannot be adjusted (`AdjustmentPosting.java:256-262`).
No reversal command: a posted adjustment is corrected by another adjustment.

**Transfers.** Single step: DRAFT → POSTED moves each source lot quantity out (`TRANSFER_OUT`) and into a new derived
lot in the destination (`TRANSFER_IN`, same value, same unit cost, same `created_at` so FIFO age is kept, same quality
status) (`TransferService.java:88-150`); quarantine follows the source inspection by trigger (`V5:58-66`). No in-transit.

**Cycle counts.** Start snapshots each lot (`CountService.java` COUNTABLE query), optional blind entry, all lines must be
counted before REVIEW (`CountService.java:205-213`), posting compares the counted quantity with the system quantity *at
posting time* and flags lots that moved (`CountService.java:258-264`), then submits a `COUNT_VARIANCE` adjustment through
the same approval path (`CountService.java:289-299`). A lot is in at most one open count (`V5:203`). Warehouse-scoped
users (V37) may only reach count/lot/ledger routes (`WarehouseAccessEnforcement.java:31-53`) and cannot post counts.

**Procure-to-pay.** PO draft (PLANNER/WAREHOUSE; finished goods are not purchasable, `PurchaseRules.java:60-69`) → submit
→ auto-approved at/below the `PURCHASE_ORDER` policy threshold or independently approved by a policy approver who is not
creator/submitter, ADMIN included (`PurchaseOrderService.java:120-190`) → goods receipt (WAREHOUSE) of one or more lines
under a delivery note into an active RAW warehouse: one QUARANTINE lot + INCOMING inspection per line, ledger
`GOODS_RECEIPT`, Dr `RAW_INVENTORY` / Cr `GRNI` (`ReceivingService.java:79-188`) → QC release, or QC failure that reverses
stock and GRNI and reopens the line → supplier invoice (FINANCE) matched per released receipt, quantity ≤ received not
yet invoiced, price variance to PPV, duplicate supplier reference refused (`SupplierInvoiceService.java:61-82,113-175,303-325`)
→ payables payment (V27/V48). Supplier return of released stock (WAREHOUSE) with debit note, reversing GRNI for the
uninvoiced part and AP for the invoiced part (`SupplierReturnService.java:43-140`). Cancel only while nothing received;
close short with reason (`PurchaseOrderService.java:196-250`). MRP shortages become draft POs per preferred supplier.

**Dispatch and returns.** Sales order (FINISHED_GOOD lines only, `SalesService.java:415-418`) is confirmed with a credit
limit *warning*; dispatch (WAREHOUSE) is per order line from one or more RELEASED lots under a free-text delivery note
reference (`SalesCommands.java:106-108`): each lot is a `deliveries` row, ledger `CUSTOMER_DISPATCH`, and two journals
— Dr COGS / Cr FG_INVENTORY and Dr AR / Cr SALES_REVENUE (revenue is recognised on dispatch) (`SalesService.java:270-372`).
Customer return (SALES, PLANNER or WAREHOUSE) of part of a delivery creates a QUARANTINE lot in the delivery's FINISHED
warehouse (or the first FINISHED warehouse) with a RETURN inspection and compensating journals (`ReturnsService.java:32-150`).
There is no delivery-order document, carrier, POD, shipment planning or logistics cost.

## Findings

| # | Severity | Finding | Evidence | Proposed fix |
|---|---|---|---|---|
| F1 | High | **No storage locations below the warehouse.** A lot has only `warehouse_id`; no zone/rack/bin, so no putaway, pick paths, location counts or bin-level stock. Every WMS location requirement depends on this. | `mig/V1__manufacturing_core.sql:14`; `mig/V5__inventory_operations.sql:6-37` | Additive `storage_locations` (warehouse → zone → rack → bin, typed, active) and nullable `location_id` on lots (or a lot×location balance), defaulting to a per-warehouse "UNASSIGNED" location so existing data keeps working; movements carry location. |
| F2 | High | **Production output, customer returns and new warehouses bind to "the first warehouse by id".** MO output goes to the first `FINISHED` (or `RAW` for semi-finished) warehouse ordered by id, ignoring the MO's `factory_id`; returns fall back the same way; new warehouses are always attached to the first factory, and FINISHED warehouse ids are prefixed with the production warehouse id to keep that ordering. Multi-warehouse/multi-site operation is therefore not possible for production flows. | `api/manufacturing/ManufacturingService.java:426-428`; `api/inventory/InventoryRules.java:89-92`; `api/sales/ReturnsService.java:69-76`; `api/inventory/WarehouseService.java:42-56` | Explicit output warehouse per MO (default from the work center's site), explicit receiving warehouse on returns, site on warehouse create; keep current behaviour as the default when a tenant has one site. |
| F3 | High | **MO reservation ignores warehouse and site.** Reservation takes any RELEASED lot of the item in any warehouse (including a `QUARANTINE`-kind or another site's warehouse); issue then consumes from wherever it reserved. | `ManufacturingService.java:214-246` | Restrict candidates to issuable warehouses of the MO's site (warehouse attribute `issuable`/kind RAW, WIP); add a test with two sites. |
| F4 | High | **No expiry / FEFO, no serials.** Lots carry no manufacture or expiry date and there is no serial table, though V53 (reserved) targets food & beverage. | `V1:14`; grep for `expir`, `serial` in `api/` and `mig/` returns only licence/tax/session hits | Additive lot attributes (`manufactured_on`, `expires_on`, supplier lot), FEFO ordering in reservation/dispatch suggestion, expired-lot block; serial table for serialized items. |
| F5 | Medium | **No sales-order reservation or allocation.** Reservations FK only to manufacturing orders; dispatch takes any unreserved RELEASED lot, so stock promised to one customer can be shipped to another, and there is no ATP for sales. | `V1:17`; `SalesService.java:295-305` | Generalize reservations with a source type (MO, SO line, transfer), reserve on confirm or on release-to-warehouse, honour at dispatch. |
| F6 | Medium | **Cycle-count variance can be wrong when stock moves after counting.** Variance = counted − system quantity *at posting*; a movement between count entry (`counted_at`) and posting changes the variance (e.g. counted 100, then 30 issued, posted: +30 phantom gain). It is flagged as "moved" in the notes but still posted, possibly auto-approved under the threshold. The test covers movement *before* entry only. | `api/inventory/CountService.java:258-264,289-299`; `test/inventory/TransferAndCountTest.java:290` | Compute system quantity as of `counted_at` from the ledger (sum of deltas up to that instant) and add movements after it, or block posting/force approval when `moved`; add a test for movement after entry. |
| F7 | Medium | **Tenant-wide write lock.** Every command locks the `tenants` row, so all stock, sales, purchasing and finance writes of a company are serialized. Correct, but it caps throughput and makes one slow command (e.g. a large count post) block every warehouse and site. | `api/platform/Store.java:118-120,131` | Keep it as the safety net for now; measure under load (P23); later move to row-level locks on balances/headers in a fixed order plus per-document idempotency, keeping DB constraints as the backstop. |
| F8 | Medium | **Customer returns need no authorization.** SALES (as well as PLANNER, WAREHOUSE) posts a return that creates stock and reverses revenue, receivable and COGS immediately; no RMA, no approval, no value threshold. | `api/sales/ReturnsService.java:32-35,120-133` | RMA document (requested → approved → received) with an approval policy (`CUSTOMER_RETURN`), receipt by WAREHOUSE only. |
| F9 | Medium | **Supplier invoice variances post without tolerance or hold.** Any price variance is posted to PPV and AP at once; status `VARIANCE` is informational. No tolerance %, no blocked-for-payment state, no approval. | `api/procurement/SupplierInvoiceService.java:255-262,303-325`; `docs/FEATURES.md:31` ("no ... three-way-match tolerances") | Tenant tolerance (amount/percent) per policy; invoices outside tolerance are held (not payable) until approved by a second FINANCE user. |
| F10 | Medium | **Credit hold does not block dispatch.** Dunning holds are referenced only in the `dunning` package; confirm only warns on credit limit; dispatch checks neither. Documented as a limitation. | `api/sales/SalesService.java:150-176,270-305`; `mig/V47__dunning.sql:193-211`; `docs/FEATURES.md:32` | Configurable credit-control policy (warn/block) checked at confirm and dispatch with an audited override. |
| F11 | Medium | **Supplier lot number becomes the tenant-unique internal lot number.** Two suppliers using the same batch code (or a reused code) make the second receipt fail; the supplier lot is not stored separately. | `api/procurement/ReceivingService.java:120-125`; `V1:14` (`UNIQUE(tenant_id,number)`) | Store `supplier_lot` as its own column, always generate the internal lot number; trace search on both. |
| F12 | Medium | **Delivery is not a document.** `deliveries` are per-lot rows grouped only by a free-text, non-unique `reference` (max 120) that is also used as stock-ledger and journal reference; a multi-line shipment is several independent API calls (non-atomic), with no ship-to, carrier, packages, POD or printable delivery note. | `V1:21`; `V3:82-88`; `api/sales/SalesCommands.java:106-108`; `api/sales/SalesController.java:86-94` | Delivery order header (number from a sequence, ship-to, lines, status picked→packed→shipped→delivered) wrapping today's dispatch posting; keep the line endpoint as a compatibility path. |
| F13 | Medium | **Transfers are instantaneous.** No in-transit state, no receiving confirmation at destination, no inter-site transfer document. | `api/inventory/TransferService.java:88-150`; `docs/FEATURES.md:11` | Two-step transfer (ship → in-transit location/lot → receive) behind a per-transfer flag, single-step kept for same-site moves. |
| F14 | Medium | **One valuation method, no landed cost.** Specific-lot actual cost only; PPV is expensed, lots are not revalued; freight/duty cannot be capitalized. | `api/platform/Store.java:401-426`; `SupplierInvoiceService.java:28-37`; `docs/FEATURES.md:12` | Landed-cost document allocating charges to receipts (by value/qty/weight) that revalues remaining lot value and expenses the consumed part; standard-cost option is a P4/MFA decision. |
| F15 | Low | **Negative-stock policy is not configurable.** Refused unconditionally by DB check; this is the safe default and should stay the default. | `V1:15`; `Store.java:418-419` | If ever needed, a per-warehouse flag with a separate "negative pending" mechanism; do not relax the check globally. |
| F16 | Low | **Document numbers are random, year from the JVM zone.** `PREFIX-YYYY-6 hex chars`; inventory documents retry on collision, but `ReturnsService` uses `s.number` directly (a collision would surface as a 500 on the unique constraint); year uses `Year.now()` not `BUSINESS_ZONE`. Not sequential (an auditor requirement in P3). | `Store.java:208-211`; `ReturnsService.java:77`; `InventoryRules.java:120-127` | Per-tenant, per-document-type gapless sequences (P3 document numbering), business-zone year. |
| F17 | Low | **Goods receipt only into `RAW` warehouses.** Packaging and semi-finished purchases must land in a RAW-kind warehouse; no direct receipt to a quarantine or packaging store. | `ReceivingService.java:87-90` | Allow receiving into warehouses flagged `receivable`, default RAW. |
| F18 | Low | **Supply UI has almost no frontend tests.** Only `LotDrawer.test.tsx` covers the inventory/purchasing/sales features. | `web/features/inventory/LotDrawer.test.tsx`; no tests under `web/features/purchasing`, `web/features/sales` | Add component tests for dispatch allocation, receive dialog unit conversion, count sheet entry. |
| F19 | Info (positive) | Integrity controls are strong: single ledger writer, trigger-maintained balances with item/warehouse/unit match, non-negative quantity/value/reserved checks, immutable history, period guard on postings, idempotent commands, 404 for foreign-tenant rows, independent approval (creator/submitter excluded) for POs and adjustments. | `V1:15,37-53`; `V5:206-261`; `Store.java:128-157`; `AdjustmentPosting.java:186-197`; `PurchaseOrderService.java:166-190` | Keep; any new WMS feature must post through `Store.ledger`. |

## Gaps vs the master prompt (most valuable first)

**WMS (P5)**
1. Storage locations (zone/rack/shelf/bin), putaway, location-level stock and counts — MISSING (F1).
2. Multi-warehouse/site correctness for production, reservation and returns — PARTIALLY (F2, F3).
3. Expiry/FEFO and serial tracking — MISSING (F4).
4. Sales reservations/allocation and pick/pack tasks — MISSING/PARTIAL (F5).
5. Stock states: damaged, in-transit, incoming and outgoing as first-class quantities — MISSING/PARTIAL (F13).
6. Barcode/QR scanning workflows, label printing, handheld receiving/picking — MISSING (only item barcodes + exact search,
   tablet count sheet with offline queue).
7. Count correctness under movement and full physical inventory with cut-off/freeze — PARTIAL (F6).
8. Valuation options and landed-cost revaluation — PARTIAL (F14).
9. Adjustment reversal as a linked document — PARTIAL.

**SCM (P6)**
1. Purchase requisitions with approval → PO — MISSING (only MRP-recommendation drafts).
2. RFQ, supplier quotations and comparison — MISSING.
3. Three-way-match tolerances, invoice hold, price-discrepancy approval — PARTIAL (F9).
4. Supplier price lists/agreements, contracts, blanket POs with releases — MISSING.
5. Approved supplier list per item, supplier scorecards (on-time, quality from NCRs, price) — MISSING/PARTIAL.
6. Landed cost and import procurement (currency, duty, customs) — MISSING.
7. Lead-time analysis (promised vs actual from receipts), supply risk — MISSING/PARTIAL.
8. Per-approver/multi-level purchase approval limits — PARTIAL (single threshold + role list).
9. Supplier claims beyond debit notes — PARTIAL.

**LOGISTICS (P16)**
1. Delivery order document with pick/pack/ship lifecycle and printable delivery note — PARTIAL/MISSING (F12).
2. Delivery confirmation and proof of delivery — MISSING.
3. Customer return authorization (RMA) — PARTIAL (F8).
4. Shipment planning, delivery scheduling, carriers, freight cost and allocation — MISSING.
5. Fleet, drivers, route planning, tracking, export documents — MISSING (external integrations).

## Proposed subphases (supply domain)

Ordered; each is additive and backward compatible (existing endpoints keep working, single-warehouse tenants unchanged).

**SUP-1 Count and dispatch correctness hardening** — objective: fix F6, F11, F16 (returns numbering), credit-hold enforcement option (F10).
Depends on: none. Size M. Migration: Y (supplier_lot column, credit-control setting).
- Count posting computes variance against the ledger quantity as of each line's `counted_at`; a test moves stock after entry and asserts no phantom variance.
- Receipts store the supplier lot separately; two suppliers with the same lot code both receive; trace search finds either.
- Tenant credit-control setting `WARN|BLOCK`; with BLOCK, confirm and dispatch of a held or over-limit customer return 409 unless an audited override by FINANCE/ADMIN.
- Customer return numbers use the collision-safe allocator.

**SUP-2 Multi-warehouse and site-correct stock flows** — objective: fix F2, F3, F17. Depends on P1 org model (site on
warehouse already exists via `factory_id`). Size L. Migration: Y (warehouse flags `receivable`, `issuable`, output warehouse on MO/work center).
- An MO's output warehouse is explicit (default from its site); two FINISHED warehouses on two sites receive the right output.
- Reservation only uses issuable warehouses of the MO's site; a lot in another site's warehouse is never reserved (test).
- Warehouse create takes a site; returns name a receiving warehouse.
- Single-site tenants behave exactly as today (regression suite unchanged).

**SUP-3 Storage locations and putaway** — objective: F1. Depends on SUP-2. Size XL. Migration: Y.
- Zones/racks/shelves/bins per warehouse with codes and active flag; every existing lot lands in an UNASSIGNED location.
- Receipts and transfers can name a destination bin; a putaway task moves stock bin-to-bin through `Store.ledger` (value-neutral).
- Location-level counts and a bin stock report; balances per lot×location reconcile to `stock_balances`.
- Concurrency test: two putaways of the same lot quantity, one wins.

**SUP-4 Lot attributes, FEFO and serials** — objective: F4. Depends on SUP-1. Size L. Migration: Y.
- Lots carry manufactured/expiry dates; reservation and dispatch suggestion order by expiry then age; expired lots blocked from issue/dispatch.
- Expiry report and attention item; adjustment reason EXPIRY links to expired lots.
- Serial table for items flagged serialized; dispatch and returns record serials; trace by serial.

**SUP-5 Reservations, pick/pack and delivery orders** — objective: F5, F12, LOG-001/013/016. Depends on SUP-3 (bins for picking). Size XL. Migration: Y.
- Reservation source types (MO, SO line, transfer); SO confirm (policy) reserves; ATP for a sales line shown.
- Delivery order header with lines, ship-to, status picked → packed → shipped → delivered; posting of stock/journals unchanged and atomic per delivery order.
- Printable delivery note/packing list; delivery confirmation with date, receiver name and optional POD attachment (via DMS).
- Partial shipments and multiple deliveries per order keep passing `SalesDocumentsTest`.

**SUP-6 Two-step transfers and in-transit** — objective: F13. Depends on SUP-2. Size M. Migration: Y.
- Ship moves stock into an in-transit location of the destination site; receive moves it in; value-neutral throughout.
- In-transit quantity and value visible in valuation; period-close inventory reconciliation still balances.
- Cancel of a shipped transfer returns stock to source with a compensating movement.

**SUP-7 Procurement front end: requisitions, RFQ, price agreements** — objective: SCM-001/002/003/007/016. Depends on P3 workflow engine. Size L. Migration: Y.
- Requisition (draft → approved via policy) converts to one or more PO drafts; MRP recommendations can create requisitions.
- RFQ to several suppliers, quotation entry, comparison view, award → PO.
- Supplier price list/agreement with validity dates and quantity breaks defaults PO prices; blanket PO with call-off releases tracking consumed quantity.

**SUP-8 Match tolerances, landed cost and supplier performance** — objective: F9, F14, SCM-004/012. Depends on P4 finance decisions. Size L. Migration: Y.
- Tolerance policy; out-of-tolerance invoices held from payment runs until approved by a second FINANCE user (test).
- Landed-cost document allocates freight/duty to receipts and revalues remaining lot value; consumed share to COGS/variance; GL↔stock reconciliation still passes.
- Supplier scorecard (on-time %, receipt accuracy, QC rejection rate from inspections/NCRs, price variance) with documented formulas.

**SUP-9 Customer returns authorization** — objective: F8. Depends on P3. Size S. Migration: Y.
- RMA request by SALES, approval per `CUSTOMER_RETURN` policy, physical receipt by WAREHOUSE only; existing return endpoint becomes the receipt step for approved RMAs (compatibility mode for tenants that switch the policy off).

**SUP-10 Scanning and labels** — objective: WMS-005/006/041/042. Depends on SUP-3/SUP-5. Size L. Migration: N (Y if label templates are stored).
- Scan-to-act on receiving, putaway, picking and counting (keyboard-wedge scanners first: no driver needed).
- Lot/bin label generation (GS1-128/QR) to PDF; printer adapters (ZPL) behind an integration flag, blocked without hardware.

Logistics extras (fleet, drivers, route planning, tracking, export docs) are deferred until a customer needs them; they
depend on external services (see blockers).

## External blockers

- **Hardware:** barcode/QR scanners (keyboard-wedge or Android handhelds), label printers (Zebra/ZPL or equivalent) and
  label stock for SUP-10 acceptance; rugged tablets for warehouse UI testing.
- **Vendor services / credentials:** route planning and GPS tracking providers, carrier APIs, courier POD apps — none can be
  integrated or accepted without accounts; they must stay "blocked when credentials are missing" (P20).
- **Accounting validation:** landed-cost capitalization, PPV treatment, standard vs actual costing choice, revenue
  recognition at dispatch vs on invoice/delivery confirmation (today revenue posts on dispatch, `SalesService.java:330-336`)
  — need a qualified accountant (P4 auditor overlap).
- **Regulatory:** export documentation (Sri Lanka Customs CusDec, certificates of origin) and any e-invoicing link to
  delivery documents need specialist input.
- **Industry data:** FEFO/expiry rules for the food & beverage starter package (V53, reserved) need customer requirements.
