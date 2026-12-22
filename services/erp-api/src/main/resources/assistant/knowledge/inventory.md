---
id: inventory.overview
title: What the Inventory page shows
module: INVENTORY
page: /inventory?tab=lots
roles: ALL
keywords: inventory, stock, inventory page, stock overview, lots, inventory tabs, where is stock
---
The Inventory page keeps every material and product by lot: what is on hand, reserved and available, in which warehouse, and every movement behind it. The summary strip shows active warehouses, lots in stock, adjustments awaiting approval and, for roles that see costs, the inventory value.

Tabs:
- Lots: stock on hand lot by lot.
- Ledger: every stock movement.
- Adjustments: stock corrections with approval.
- Counts: cycle counts (stocktakes).
- Reorder: stock levels and reorder suggestions (planners, warehouse users and administrators).
- Serials: serial numbers, IMEIs and warranty lookup.
- Transfers and Warehouses appear when the Warehouses module is in your plan.

---
id: inventory.stock-on-hand
title: Check stock on hand
module: INVENTORY
page: /inventory?tab=lots
roles: ALL
keywords: stock on hand, how much stock, available stock, check stock, stock balance, qty on hand, reserved stock, stock in warehouse
---
Stock on hand is listed lot by lot on the Lots tab of Inventory. Each row shows On hand, Reserved (held for orders) and Available (on hand minus reserved).

1. Open Inventory. The Lots tab opens first.
2. Type a lot, item or SKU in the search box.
3. Pick a warehouse, or keep All warehouses.
4. Tick Include empty lots if you also want lots that are used up.
5. Select a row to open the lot and see its quantities, expiry date, inspections and movements.

You can also open an item in Products & materials and choose its Stock tab to see all lots of that one item.

---
id: inventory.lot-quality-status
title: What lot statuses QUARANTINE, RELEASED and REJECTED mean
module: INVENTORY
page: /inventory?tab=lots
roles: ALL
keywords: lot status, quarantine, released, rejected, quality status, on hold stock, held lot, QC status
---
Every lot carries a quality status. Only released stock is free to use; quarantined stock waits for an inspection decision.

Statuses:
- QUARANTINE: the lot is on quality hold, for example a new goods receipt, opening stock or a customer return awaiting inspection.
- RELEASED: the lot passed inspection (or needed none) and can be reserved, issued, transferred, sold or dispatched.
- REJECTED: the lot failed inspection and cannot be used.

To filter by status, open Inventory, stay on the Lots tab and pick Released, Quarantine or Rejected in the status filter. To release a quarantined lot, record its inspection under Quality control.

---
id: inventory.expiry-dates
title: Find expired and expiring lots
module: INVENTORY
page: /inventory?tab=lots
roles: ALL
keywords: expiry date, expiring lots, expired stock, best before, shelf life, near expiry, expiry report, out of date stock
---
Each lot can carry an expiry date, shown in the Expiry date column of the Lots tab and in the lot details.

1. Open Inventory and stay on the Lots tab.
2. In the expiry filter choose Expired, Expiring in the next 30 days or No expiry date.
3. Optionally pick a warehouse or search for an item.
4. Select a lot to see its quantities and movements.

To write off expired stock, create a stock adjustment with the reason Expiry on the Adjustments tab.

---
id: inventory.lot-details
title: Open a lot and see its history
module: INVENTORY
page: /inventory?tab=lots
roles: ALL
keywords: lot details, lot history, batch, batch number, lot number, unit cost, lot movements, where did this lot come from
---
Selecting a lot on the Lots tab opens its details: item, warehouse, On hand, Reserved, Available, Expiry date and, for roles that see costs, Value and Unit cost.

The details also show where the lot came from (its source, or the lot it was transferred from), the lots it was transferred to, its inspections and every movement with the reference, reason and person. When the Quality management module is in your plan, Trace genealogy opens the lot in Traceability & recalls.

---
id: inventory.stock-ledger
title: View the stock ledger (stock movements)
module: INVENTORY
page: /inventory?tab=ledger
roles: ALL
keywords: stock ledger, stock movements, movement history, stock card, bin card, item movements, audit stock, who moved stock
---
The Ledger tab lists every stock movement: when it happened, the item and lot, warehouse, the quantity in or out, its value (for roles that see costs), the reference document, the reason and who did it. Ledger entries cannot be edited or deleted.

1. Open Inventory and choose the Ledger tab.
2. Search a lot, item or reason, or type a reference such as ADJ-.
3. Narrow it with the warehouse, item and From / To date filters.

For a single item, open it in Products & materials and choose its Movements tab.

---
id: inventory.stock-adjustment
title: Make a stock adjustment
module: INVENTORY
page: /inventory?tab=adjustments
roles: ADMIN, PLANNER, WAREHOUSE
keywords: stock adjustment, adjust stock, write off stock, damaged stock, found stock, correct stock, stock correction, wastage
---
A stock adjustment corrects stock up or down with a reason and posts the value change to the accounts. Quantities are in each item's base unit.

1. Open Inventory and choose the Adjustments tab.
2. Choose New adjustment.
3. Pick the Reason: Damage, Expiry, Found, Count variance, Sample or Other. Add Notes if needed.
4. For each line choose Decrease, Increase or Found stock, then the lot (or item, warehouse and unit cost for found stock) and the quantity. Use Add line for more lines.
5. Choose Save & post, or Save draft to finish later.

Reserved stock cannot be adjusted down. Adjustments above the approval threshold wait for a second person.

---
id: inventory.adjustment-approval
title: Approve a stock adjustment
module: INVENTORY
page: /inventory?tab=adjustments
roles: ADMIN, PLANNER, WAREHOUSE
keywords: approve adjustment, adjustment approval, approval threshold, awaiting approval, reject adjustment, second approval, maker checker
---
When an adjustment's gross value (increases plus decreases) is above the approval threshold, posting sends it to Approval required and a different authorized person must approve it. The person who created it cannot approve it.

1. Open Inventory, choose the Adjustments tab and pick the Approval required filter.
2. Select the adjustment to open it.
3. Review the lines and values, then choose Approve & post, or Reject & cancel.

Statuses:
- DRAFT: saved, not posted.
- APPROVAL_REQUIRED: waiting for a second person.
- POSTED: stock and accounts updated.
- CANCELLED: discarded or rejected.

An administrator can change the threshold with the pencil on the approval chip. Who may approve follows the stock adjustment policy in Administration, Approval policies.

---
id: inventory.cycle-count
title: Start a cycle count (stocktake)
module: INVENTORY
page: /inventory?tab=counts
roles: ADMIN, PLANNER, WAREHOUSE
keywords: cycle count, stock count, stocktake, stock take, physical count, count stock, blind count, inventory count
---
A cycle count compares what you physically count with the quantities the ERP recorded when the count started.

1. Open Inventory and choose the Counts tab.
2. Choose Start count.
3. Pick the Warehouse and, optionally, Only this item, Only this item type or Only this category.
4. Choose the Counting mode: Blind count (hide system quantity) or Show system quantity to counters. Add Instructions for counters if needed.
5. Choose Start count. The system quantities are snapshotted per lot.

Lots already in an open count and receipts awaiting incoming inspection cannot be included.

---
id: inventory.cycle-count-review
title: Enter counts, review and post variances
module: INVENTORY
page: /inventory?tab=counts
roles: ADMIN, PLANNER, WAREHOUSE
keywords: enter count, count sheet, count variance, post count, stock variance, recount, stocktake variance, submit count
---
Counted quantities are entered on the count sheet, then reviewed and posted as a variance adjustment.

1. On the Counts tab, select the count to open its sheet.
2. Enter the counted quantity for each lot and choose Save counts.
3. Choose Submit for review.
4. In Variance review, check the gain, loss and net value per lot.
5. Choose Post variances, or Reopen for recount.

Posting creates a variance adjustment; if it is above the approval threshold it waits for a second person. Stock that moved after the snapshot is flagged, not counted as a variance.

Statuses:
- COUNTING: quantities are being entered.
- REVIEW: submitted, waiting to be posted or reopened.
- POSTED: variances posted.
- CANCELLED: the count was cancelled.

---
id: inventory.stock-valuation
title: See the stock value (valuation)
module: INVENTORY
page: /inventory?tab=lots
roles: ADMIN, PLANNER, WAREHOUSE
keywords: stock value, stock valuation, inventory value, value of stock, stock worth, closing stock value, unit cost, inventory valuation
---
Stock is valued lot by lot at each lot's unit cost, and every movement in the ledger carries its value change. Cost and value figures are shown only to roles allowed to see costs.

- The Inventory summary strip shows the total Inventory value.
- The Lots tab has a Value column, and each lot shows its Value and Unit cost.
- The Ledger tab shows the value of each movement.
- With the Warehouses module, the Warehouses tab shows Stock value and Reserved value per warehouse and the Total stock value.

---
id: inventory.inspection-release-lot
title: Release a quarantined lot (record an inspection)
module: INVENTORY
page: /quality
roles: ADMIN, QUALITY
keywords: release lot, quarantine release, inspect lot, QC inspection, incoming inspection, pass inspection, reject lot, quality check, GRN inspection
---
A quarantined lot is released or rejected by recording its inspection on the Quality control page.

1. Open Quality control. The Inspections tab opens first.
2. Choose the Pending filter, or search the lot, item or SKU.
3. On the lot's row choose Inspect lot.
4. If an inspection plan applies, enter each characteristic's readings. A critical failure fails the inspection.
5. Under Inspection decision choose Pass — release lot, or Fail — hold lot and raise NCR.
6. Write the Findings and reason and choose Finalize inspection.

A passed lot becomes RELEASED; a failed lot becomes REJECTED. A failed incoming lot is returned to the supplier in full.

---
id: inventory.inspection-queue
title: Inspection types and statuses
module: INVENTORY
page: /quality
roles: ALL
keywords: inspection queue, pending inspection, awaiting inspection, inspection status, incoming inspection, final inspection, return inspection, QC queue
---
The Inspections tab of Quality control lists every inspection with its item, lot, type, quantity in stock, status and decision. Anyone can read it; quality inspectors and administrators record decisions.

Inspection types: Incoming, Final, Return, Rework and Opening.

Statuses:
- PENDING: waiting for an inspector; the lot stays in quarantine.
- PASSED: the lot was released.
- FAILED: the lot was rejected.

For a finished inspection, choose Measurements on its row to see the readings recorded.

---
id: inventory.serial-tracking-setup
title: Turn on serial or IMEI tracking and warranty for an item
module: INVENTORY
page: /products
roles: ADMIN, PLANNER
keywords: serial tracking, IMEI tracking, enable serial numbers, track serials, warranty months, warranty terms, serialised item, serial format
---
Serial tracking and warranty terms are set per item in Products & materials. A tracked item needs one serial per unit when stock is received, transferred, sold or returned.

1. Open Products & materials and select the item.
2. Choose the Serials tab.
3. In Serials & warranty choose Edit.
4. Set Track serial numbers to Yes and pick the Serial format: Any serial, or IMEI (15 digits with check digit).
5. Optionally set Warranty (months) and the warranty type: Seller (this business) or Manufacturer.
6. Choose Save serial settings.

Tracking needs a stocked item counted in whole units, such as pcs. Warranty terms apply to sales from then on.

---
id: inventory.register-serials
title: Register (receive) serial numbers or IMEIs on a lot
module: INVENTORY
page: /inventory?tab=serials
roles: ADMIN, WAREHOUSE
keywords: register serials, receive IMEI, scan serial numbers, enter IMEI, serial receiving, GRN serials, add serial numbers, lots awaiting serials
---
Receipts, opening stock and production output post their lots as usual; the serials are then registered on the lot, best during the incoming inspection.

1. Open Inventory and choose the Serials tab.
2. Under Lots awaiting serials, find the lot. Without serials shows how many units still need one.
3. Choose Register serials.
4. Scan or type one serial per unit. IMEIs must be 15 digits with a valid check digit.
5. Choose Register serials to save.

A lot can be registered in parts. A serial must be new for the item, and an IMEI new in the whole workspace. Units in a quarantined lot cannot be sold until the lot is released.

---
id: inventory.serial-lookup
title: Look up a serial number or IMEI
module: INVENTORY
page: /inventory?tab=serials
roles: ADMIN, PLANNER, WAREHOUSE, QUALITY, SALES, VIEWER, FINANCE
keywords: find serial, IMEI lookup, search serial number, check IMEI, where is this serial, serial history, warranty check, lookup IMEI
---
The Serials tab finds any serial or IMEI, where it is now and what happened to it.

1. Open Inventory and choose the Serials tab.
2. In Warranty lookup, scan or type the exact serial and choose Look up. The result shows the item, status and warranty coverage.
3. Or search the list with Search serial or IMEI (starts with), and filter by status or warehouse.
4. Select a serial to see its location, lot, warranty, sales and full history.

Customer and receipt details are shown only to sales users and administrators.

---
id: inventory.serial-statuses
title: What serial number statuses mean
module: INVENTORY
page: /inventory?tab=serials
roles: ADMIN, PLANNER, WAREHOUSE, QUALITY, SALES, VIEWER, FINANCE
keywords: serial status, IMEI status, in stock serial, sold serial, returned serial, defective serial, scrapped serial, reserved serial
---
Each serial unit has one status, shown on the Serials tab and in the serial details.

Statuses:
- IN_STOCK: in a warehouse and sellable.
- RESERVED: assigned to a draft warehouse transfer.
- SOLD: sold on a receipt.
- RETURNED: back from a customer, waiting for inspection.
- DEFECTIVE: in a warehouse but not sellable.
- SCRAPPED: final; the unit is out of use.

A post-void puts sold units straight back to In stock.

---
id: inventory.serial-inspect-scrap
title: Inspect a returned serial or mark it defective or scrapped
module: INVENTORY
page: /inventory?tab=serials
roles: ADMIN, WAREHOUSE, QUALITY, SALES
keywords: returned IMEI, inspect returned unit, defective serial, scrap serial, change serial status, faulty unit, mark defective
---
A unit returned by a customer stays Returned until someone inspects it.

1. Open Inventory, choose the Serials tab and select the serial.
2. Choose Inspect (for a returned unit) or Change status.
3. Pick the new status: In stock, Defective or Scrapped.
4. Write a Note of what was found and choose Change status.

Scrapping, and moving a defective unit back to In stock, is for warehouse and quality users. A unit goes back In stock only while its lot is released. Changing a serial's status does not change stock quantities; write a scrapped unit off with a stock adjustment.

---
id: inventory.warranty
title: How warranty registration works
module: INVENTORY
page: /inventory?tab=serials
roles: ADMIN, PLANNER, WAREHOUSE, QUALITY, SALES, VIEWER, FINANCE
keywords: warranty, warranty registration, warranty check, warranty period, warranty expiry, guarantee, link warranty customer, warranty status
---
When a serial-tracked item with warranty terms is sold at the till, the sale registers a warranty for that unit. It starts on the receipt's business date and ends on the last covered day, the warranty months later.

Coverage shows as In warranty (with days left), Expired, Void or No warranty. A return or post-void makes the warranty Void.

To check a warranty, use Warranty lookup on the Serials tab. A walk-in sale has no customer on the warranty until one is linked: open the serial and choose Link customer (or Change customer), then pick a customer or enter a walk-in name and phone. Sales users, cashiers (their own receipts) and administrators can link customers.

---
id: inventory.reorder-levels
title: Set a reorder point, minimum and maximum for an item
module: INVENTORY
page: /products
roles: ADMIN, PLANNER, WAREHOUSE
keywords: reorder point, reorder level, min max, minimum stock, maximum stock, reorder quantity, safety stock, stock levels
---
Reorder levels are set per item and warehouse in Products & materials, in the base unit.

1. Open Products & materials and select the item.
2. Choose the Suppliers & reorder tab.
3. Under Stock levels by warehouse choose Set levels (or the edit icon on a warehouse's row).
4. Pick the warehouse and enter Minimum, Reorder point, Maximum or Reorder quantity.
5. Choose Save levels.

Fields:
- Minimum: below this the item is short.
- Reorder point: suggest an order when stock plus open orders falls to this; empty means the minimum.
- Maximum: order up to this level.
- Reorder quantity: a fixed quantity to order when Maximum is left empty.

---
id: inventory.below-reorder
title: See items at or below their reorder point
module: INVENTORY
page: /inventory?tab=reorder
roles: ADMIN, PLANNER, WAREHOUSE
keywords: below reorder point, low stock, items to reorder, short items, stock levels report, reorder report, running low, out of stock
---
The Reorder tab of Inventory lists every item's stock levels per warehouse next to what is available.

1. Open Inventory and choose the Reorder tab.
2. Choose Stock levels.
3. Tick At or below reorder point.
4. Optionally search a SKU or name, or pick a warehouse.

Each row shows Minimum, Reorder point, Max or order quantity and Available (with on hand). Available at or below the reorder point is shown in red.

---
id: inventory.reorder-suggestions
title: Use reorder suggestions to create purchase orders
module: INVENTORY
page: /inventory?tab=reorder
roles: ADMIN, PLANNER, WAREHOUSE
keywords: reorder suggestions, suggested purchase, auto reorder, replenishment, create PO from reorder, purchase suggestions, what to order
---
Reorder suggestions group the items that need ordering by supplier and can turn each group into a draft purchase order. They need the Sales and procurement module.

1. Open Inventory, choose the Reorder tab and then Suggestions.
2. Optionally filter by warehouse or Supplier, or tick Include phase-out items.
3. Review each line's position, levels, suggested quantity and price, and change the quantity or untick lines.
4. Choose Create draft PO for the supplier group.
5. Review and submit the draft in Purchasing.

A group with no supplier known creates a draft that needs a supplier before it is submitted. Supplier minimums and pack sizes round quantities up.

---
id: inventory.item-suppliers
title: Link an item to its suppliers
module: INVENTORY
page: /products
roles: ADMIN, PLANNER, WAREHOUSE
keywords: item supplier, link supplier, preferred supplier, supplier price, lead time, supplier item code, pack size, minimum order quantity
---
Each purchased item can list its suppliers with their item code, price and lead time. The preferred supplier is used by reorder suggestions.

1. Open Products & materials and select the item.
2. Choose the Suppliers & reorder tab.
3. Under Suppliers choose Add supplier.
4. Pick the Supplier and fill in Supplier's item code, Purchase unit, Pack size (purchase units per pack), Minimum order (purchase units), Agreed price per purchase unit, Currency and Lead time (days).
5. Set Preferred supplier and choose Add supplier.

The first supplier is always preferred. Use Make preferred (the star) on another row to move the flag. Leave the agreed price empty to use the last purchase price.
