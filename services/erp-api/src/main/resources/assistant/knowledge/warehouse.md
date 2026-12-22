---
id: warehouse.add-warehouse
title: Add a warehouse
module: WAREHOUSE
page: /inventory?tab=warehouses
roles: ADMIN, PLANNER, WAREHOUSE
keywords: add warehouse, new warehouse, create warehouse, new store, new location, stores, godown, warehouse code
---
Warehouses are managed on the Warehouses tab of Inventory, which appears when the Warehouses module is in your plan.

1. Open Inventory and choose the Warehouses tab.
2. Choose New warehouse.
3. Enter the Warehouse name and a Code (up to 20 letters, digits or hyphens, unique in your organization).
4. Pick the Kind: Raw materials, Finished goods, Work in progress, Quarantine or Other.
5. Choose Create warehouse.

Only raw-material warehouses can receive purchase deliveries.

---
id: warehouse.edit-warehouse
title: Edit or deactivate a warehouse
module: WAREHOUSE
page: /inventory?tab=warehouses
roles: ADMIN, PLANNER, WAREHOUSE
keywords: edit warehouse, rename warehouse, deactivate warehouse, inactive warehouse, close warehouse, change warehouse kind
---
Select a warehouse's row on the Warehouses tab to edit it.

1. Open Inventory and choose the Warehouses tab.
2. Select the warehouse.
3. Change the Warehouse name, Code, Kind or Status (Active, or Inactive, where no stock may enter).
4. Choose Save warehouse.

A warehouse can be deactivated or change kind only while it holds no stock. The warehouse that receives production output stays an active finished-goods warehouse.

The tab also shows, per warehouse, lots with stock, quarantined lots, open counts and, for planners, warehouse users and administrators, the Stock value and Reserved value.

---
id: warehouse.transfer-stock
title: Transfer stock between warehouses
module: WAREHOUSE
page: /inventory?tab=transfers
roles: ADMIN, PLANNER, WAREHOUSE
keywords: stock transfer, transfer between warehouses, move stock, inter-store transfer, warehouse transfer, stock movement, send stock to branch, transfer note
---
A warehouse transfer moves lots from one warehouse to another at their current value; quality status and cost travel with the stock.

1. Open Inventory and choose the Transfers tab.
2. Choose New transfer.
3. Pick the From warehouse and To warehouse, and add Notes if needed.
4. For each line pick the lot and the quantity (up to its unreserved quantity). Use Add lot for more lines.
5. Choose Save & post, or Save draft to post later.
6. To post a draft, open it and choose Post transfer.

Posting creates new lots in the destination warehouse, linked to the lots they came from. For serial-tracked items, open the draft and use Scan serials on each line before posting.

---
id: warehouse.transfer-statuses
title: What transfer statuses mean
module: WAREHOUSE
page: /inventory?tab=transfers
roles: ALL
keywords: transfer status, draft transfer, posted transfer, cancelled transfer, cancel transfer, transfer pending
---
Each warehouse transfer has one status. Filter the Transfers tab by status, warehouse or a search for the number, notes or warehouse.

Statuses:
- DRAFT: saved, nothing has moved yet. It can be posted or cancelled (Cancel transfer).
- POSTED: the stock moved; the destination lots were created and the stock ledger shows both movements.
- CANCELLED: the draft was cancelled and nothing moved. Serials reserved for it go back to In stock.

A transfer needs no journal entry, because stock keeps its value.

---
id: warehouse.site-access
title: Limit a user to certain sites or warehouses (site access)
module: WAREHOUSE
page: /settings?tab=site-access
roles: ADMIN
keywords: site access, warehouse access, restrict user, user warehouses, branch access, assign warehouse to user, location permission
---
Administrators can limit a user to chosen sites or individual warehouses. A restricted user opens a simpler Inventory screen with only their assigned warehouses, lots, stock ledger and cycle counts.

1. Open Administration and choose the Users tab.
2. On the user's row, in the Site access column, choose Manage access.
3. Set Access mode to Restricted (or Unrestricted).
4. Tick whole sites, or individual warehouses.
5. Choose Save site access.

Administrators are always unrestricted. The Site access tab of Administration lists the company's sites and their warehouses, where you can edit a site's name and location.

---
id: warehouse.scoped-counts
title: Count stock as a user with assigned warehouses
module: WAREHOUSE
page: /inventory?tab=lots
roles: ADMIN, PLANNER, WAREHOUSE
keywords: assigned warehouses, my warehouses, restricted inventory, branch stock count, count my warehouse, no warehouses assigned
---
A user restricted to certain warehouses sees an Inventory screen with Warehouses, Lots, Stock ledger and Cycle counts for those warehouses only.

Warehouse users and planners can start and enter cycle counts there and submit them for review; an authorized reviewer with company-wide access then posts the count. If the screen says No warehouses assigned, ask an administrator to grant site access.
