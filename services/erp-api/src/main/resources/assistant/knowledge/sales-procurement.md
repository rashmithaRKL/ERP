---
id: sales-procurement.create-sales-order
title: Create a sales order
module: SALES_PROCUREMENT
page: /sales
roles: ADMIN, PLANNER, SALES
keywords: new sales order, create sales order, SO, customer order, take an order, book an order, sales entry
---
A sales order records what a customer wants, line by line, and stays an editable draft until you confirm it.

1. Open Sales orders and choose New order (or New sales order in the page heading).
2. Pick the Customer, then add Customer PO / reference and Required by.
3. Add a line for each finished product with its quantity, sales unit, price and any discount.
4. Add Notes if needed.
5. Choose Save draft to keep it editable, or Save & confirm to confirm it now.

Only finished goods can be sold on a sales order. A draft can be changed later with Edit draft in the order drawer, then confirmed with Confirm order.

---
id: sales-procurement.sales-order-statuses
title: What sales order statuses mean
module: SALES_PROCUREMENT
page: /sales
roles: ADMIN, PLANNER, SALES, WAREHOUSE
keywords: sales order status, SO status, draft order, confirmed order, partially delivered, closed short, order cancelled
---
The Sales orders page filters orders by status with the tabs All orders, Open, Draft, Confirmed, Partial, Delivered, Closed and Cancelled. Open shows Confirmed and Partial orders together.

Statuses:
- DRAFT: being prepared; still editable and not yet committed.
- CONFIRMED: accepted for the customer; nothing delivered yet.
- PARTIAL: some quantity has been dispatched, the rest is outstanding.
- DELIVERED: every line has been dispatched in full.
- CLOSED: closed short with a reason after a partial delivery; the remainder will not be delivered.
- CANCELLED: cancelled with a reason before anything was delivered.

The order drawer also shows a step bar, the delivered and returned quantities, linked manufacturing orders and the document activity.

---
id: sales-procurement.cancel-close-sales-order
title: Cancel a sales order or close it short
module: SALES_PROCUREMENT
page: /sales
roles: ADMIN, PLANNER, SALES
keywords: cancel sales order, close short, close order, stop order, customer cancelled, short delivery, remaining quantity
---
You can cancel a sales order only while nothing has been delivered; once part is delivered you close it short instead. Both need a reason.

1. Open Sales orders and select the order to open its drawer.
2. For a Draft or Confirmed order with no deliveries, choose Cancel order, enter the Cancellation reason and confirm.
3. For a Partial order, choose Close short, enter the Reason for closing short and choose Close order short.

The status becomes CANCELLED or CLOSED. Linked manufacturing orders that are still open are shown in the drawer so they can be dealt with separately.

---
id: sales-procurement.dispatch-sales-order
title: Dispatch (deliver) a sales order line
module: SALES_PROCUREMENT
page: /sales
roles: ADMIN, WAREHOUSE
keywords: dispatch, deliver, delivery, delivery note, ship order, issue goods to customer, despatch, DN
---
The warehouse dispatches each confirmed order line from released lots of the product. Dispatching posts revenue and cost of goods sold per lot.

1. Open Sales orders and select a Confirmed or Partial order.
2. In Order lines, choose Dispatch on the line with an outstanding quantity.
3. Enter the Delivery note reference.
4. Under Released lots, enter the quantity from each lot, or choose Fill oldest first.
5. Choose Post dispatch & invoice.

Only RELEASED stock can be dispatched; quarantined or rejected lots are not offered. The delivery then appears under Deliveries in the drawer, marked not invoiced until finance puts it on a customer invoice in Receivables.

---
id: sales-procurement.customer-return
title: Record a customer return
module: SALES_PROCUREMENT
page: /sales
roles: ADMIN, PLANNER, SALES, WAREHOUSE
keywords: customer return, sales return, goods returned, return from customer, returned goods, RMA, return delivery
---
A customer return is posted against one delivery. The returned goods go back into a quarantined lot and wait for a quality decision before they can be sold again.

1. Open Sales orders and select the order.
2. Under Deliveries, choose Return on the delivery.
3. Enter the return quantity (up to what is still out) and the Reason for the return.
4. Choose Post customer return.

The return reverses the revenue, receivable and cost of goods sold for that quantity. It is listed under Customer returns in the drawer.

Statuses:
- AWAITING_QC: in quarantine, waiting for the return inspection.
- RESTOCKED: the inspection passed and the stock was released.
- REJECTED: the inspection failed and the stock is held.

---
id: sales-procurement.customer-credit-control
title: Customer credit limits and credit overrides
module: SALES_PROCUREMENT
page: /receivables?tab=balances
roles: ADMIN, FINANCE
keywords: credit limit, credit control, credit block, credit override, customer over limit, credit hold, exposure
---
Credit exposure is a customer's open receivables plus confirmed orders not yet delivered. Depending on the credit policy, exceeding the limit only warns, blocks confirmation, or blocks confirmation and dispatch.

1. To change a limit, open Receivables, choose Customer balances and select the customer.
2. In the statement's Credit control section choose Change credit limit, enter the Credit limit (LKR) and a Reason. Leave the amount empty to remove the limit.
3. When an order is blocked, a finance user chooses Approve override on that order under Open sales orders in the same section (an administrator can also use Approve credit override in the sales order drawer), giving a reason.

Policy options are Warn only, Block confirmation, and Block confirmation and dispatch. Overrides and their reasons are audited.

---
id: sales-procurement.create-purchase-order
title: Create a purchase order
module: SALES_PROCUREMENT
page: /purchasing
roles: ADMIN, PLANNER, WAREHOUSE
keywords: new purchase order, create PO, purchase order, PO, order from supplier, buy materials, raise PO
---
A purchase order orders materials from a supplier in the units you buy them in. It stays an editable draft until it is submitted for approval.

1. Open Purchasing and choose New order (or New purchase order in the page heading).
2. Choose the Supplier, then add the Supplier quotation / reference, Expected delivery and Notes.
3. Add a line for each material with quantity, purchase unit, price and expected date.
4. Choose Save draft to keep editing, or Save & submit to send it for approval.

A draft without a supplier cannot be submitted; edit it with Edit draft and choose a supplier first. Inactive suppliers and items are refused.

---
id: sales-procurement.purchase-from-shortages
title: Draft purchase orders from material shortages
module: SALES_PROCUREMENT
page: /purchasing
roles: ADMIN, PLANNER, WAREHOUSE
keywords: shortages, reorder, auto purchase, draft PO from MRP, material shortage, replenish, buy shortages
---
When materials are short, Purchasing offers a From shortages button that drafts purchase orders for you, one per supplier.

1. Open Purchasing and choose From shortages (the number shows how many materials are short).
2. In Draft orders from material shortages, tick the materials to buy, and adjust the Buy quantity and Supplier.
3. Choose Create draft orders.

Each draft is priced at the last purchase price and due after each material's lead time. Review and submit the drafts like any other purchase order.

---
id: sales-procurement.approve-purchase-order
title: Submit and approve a purchase order
module: SALES_PROCUREMENT
page: /purchasing
roles: ADMIN, PLANNER
keywords: approve PO, purchase approval, submit for approval, PO approval, authorise purchase order, awaiting approval
---
A submitted purchase order needs approval by someone other than the person who created or submitted it, under the purchase-order approval policy.

1. Open Purchasing and select the draft order.
2. Choose Submit for approval. The status becomes SUBMITTED (shown as awaiting approval).
3. Another approver opens the order and chooses Approve order.

By default planners and administrators approve; Administration sets the approver roles and an amount threshold. Orders at or below the threshold, or when approval is switched off, are auto-approved by policy. Approval commits the order and adds it to material planning supply.

---
id: sales-procurement.cancel-close-purchase-order
title: Cancel a purchase order or close it short
module: SALES_PROCUREMENT
page: /purchasing
roles: ADMIN, PLANNER, WAREHOUSE
keywords: cancel purchase order, cancel PO, discard draft purchase order, close short purchase order, delete purchase order, stop supplier order
---
A purchase order is never deleted. While nothing has been received it can be discarded or cancelled; once part is received you close it short instead. Both need a reason.

1. Open Purchasing and select the order to open its drawer.
2. For a Draft, choose Discard draft (planners and warehouse users).
3. For a Submitted or Approved order with nothing received, a planner chooses Cancel order, enters the Cancellation reason and confirms.
4. For a partially received order, a planner chooses Close short, enters the Reason for closing short and chooses Close order short.

The status becomes CANCELLED or CLOSED. The quantity no longer expected leaves material planning supply; receipts, invoices and returns are kept, and a cancelled order cannot be reopened.

---
id: sales-procurement.purchase-order-statuses
title: What purchase order statuses mean
module: SALES_PROCUREMENT
page: /purchasing
roles: ADMIN, PLANNER, WAREHOUSE
keywords: PO status, purchase order status, awaiting approval, partially received, closed short, cancel purchase order
---
Purchasing lists orders under the tabs All orders, Open, Draft, Awaiting approval, Approved, Partially received, Received, Closed and Cancelled. Open shows Approved and Partially received orders.

Statuses:
- DRAFT: editable; can be discarded with Discard draft.
- SUBMITTED: awaiting approval.
- APPROVED: committed; goods can be received.
- PARTIAL: partially received.
- RECEIVED: every line received in full.
- CLOSED: closed short with a reason after a partial receipt (Close short, planners).
- CANCELLED: cancelled with a reason while nothing was received (Cancel order, planners).

---
id: sales-procurement.goods-receipt
title: Receive goods against a purchase order (GRN)
module: SALES_PROCUREMENT
page: /purchasing
roles: ADMIN, WAREHOUSE
keywords: GRN, goods receipt, goods received note, receive goods, receive PO, supplier delivery, inward, receiving
---
The warehouse receives an approved purchase order into a raw-material warehouse. Each received line becomes a quarantined lot waiting for incoming quality control.

1. Open Purchasing and select an Approved or Partially received order.
2. Choose Receive goods.
3. Pick the Raw-material warehouse and enter the Delivery note reference.
4. Enter the quantity received on each open line, or choose Receive everything outstanding.
5. Choose Receive into quarantine.

The lots stay in QUARANTINE until the incoming inspection releases them in Quality control. If QC fails, the receipt is reversed and the line reopens.

---
id: sales-procurement.match-supplier-invoice
title: Match a supplier invoice to a purchase order
module: SALES_PROCUREMENT
page: /purchasing
roles: ADMIN, FINANCE
keywords: supplier invoice, match invoice, three way match, bill matching, price variance, supplier bill, purchase invoice
---
A supplier invoice for a purchase order is matched to its released receipts. Any difference from the order price is recorded as a price variance.

1. Finance opens Payables and chooses Match order invoice (an administrator can also use Match invoice in the purchase order drawer).
2. Enter the Supplier invoice number and Invoice date.
3. For each released receipt, enter the billed quantity and price.
4. Choose Match & post invoice.

Only released (QC-passed) receipts can be invoiced. The invoice shows as MATCHED, or VARIANCE when the billed price differs. Accounts payable carries what the supplier billed.

---
id: sales-procurement.supplier-return
title: Return goods to a supplier
module: SALES_PROCUREMENT
page: /purchasing
roles: ADMIN, WAREHOUSE
keywords: supplier return, return to supplier, purchase return, debit note, send back goods, rejected goods return
---
You can return released stock from a goods receipt to the supplier against your debit note.

1. Open Purchasing and select the purchase order.
2. Under Goods receipts, choose Return on the receipt.
3. Enter the Return quantity, the Debit note reference and the Reason for the return.
4. Choose Post supplier return.

The stock leaves the lot at its current value. The part not yet invoiced reverses goods-received clearing; the invoiced part is settled against payables. Returns are listed under Supplier returns in the drawer and in the Receipts, invoices & returns register.

---
id: sales-procurement.purchasing-registers
title: Find goods receipts, supplier invoices and supplier returns
module: SALES_PROCUREMENT
page: /purchasing
roles: ADMIN, PLANNER, WAREHOUSE
keywords: GRN list, receipt register, invoice register, returns register, receipts awaiting QC, to invoice, purchase history
---
The Receipts, invoices & returns panel on the Purchasing page lists every goods receipt with its quality decision, the matched supplier invoices and the returns to suppliers.

1. Open Purchasing and scroll to Receipts, invoices & returns.
2. Choose Goods receipts, Supplier invoices or Supplier returns.
3. Narrow receipts with All, In QC, To invoice or Rejected; narrow invoices with All, With variance or Matched.

The summary strip at the top also shows Awaiting approval, Open orders, Drafts and Receipts awaiting QC.
