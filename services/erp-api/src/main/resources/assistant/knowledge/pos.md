---
id: pos.overview
title: What the Point of sale page holds and who sees each section
module: POS
page: /pos
roles: ADMIN, SALES, FINANCE, CASHIER
keywords: point of sale, pos, till, counter sale, cashier screen, billing counter, pos sections, pos access
---
Point of sale is for counter sales on registers. What you see depends on your role: cashiers get the till and their own receipts, SALES users and administrators get the full POS, and FINANCE reads sessions, receipts, the price book, register setup and reports.

Sections:
- New sale, Parked bills, Returns and My shift: the till (ADMIN, SALES, CASHIER).
- Receipts: completed sales (a cashier sees only their own).
- Sessions: every till session, with counts waiting for review (ADMIN, SALES, FINANCE).
- Price book: prices and quick keys (ADMIN, SALES, FINANCE read; ADMIN, SALES change).
- Registers & payments: registers, cashiers, payment methods and the supervisor PIN.
- Reports: daily sales, payments, cashiers and over/short.

On a narrow screen, switch sections with the POS section picker. The POS module must be in your plan; if it is not, ask your service provider.

---
id: pos.open-session
title: Open a till session (start a shift)
module: POS
page: /pos?tab=till
roles: ADMIN, SALES, CASHIER
keywords: open till, open register, start shift, opening float, opening cash, open session, start cashier
---
You must open a session on a register before you can sell. Each register has one open session at a time, and each cashier can have only one open session.

1. Open Point of sale. The till opens on New sale.
2. Pick your register in the Register list at the top. Cashiers only see registers assigned to them.
3. Choose Open session.
4. In Open register session, enter the Opening cash in the drawer.
5. Choose Open session to start selling.

If the screen says Register in use, the register is open under another cashier: ask them to close the shift or pick another register. A session cannot be opened in a closed accounting period. If the shift is from an earlier day, a POS manager must recover it before selling continues.

---
id: pos.make-sale
title: Make a sale at the till
module: POS
page: /pos?tab=till
roles: ADMIN, SALES, CASHIER
keywords: make a sale, ring up, bill a customer, scan barcode, sell item, checkout, new sale, cash sale
---
Add items to Current Sale, then choose Review & Pay and complete the payment. Prices, tax and stock are checked again by the server when the sale completes.

1. On New sale, scan a barcode or type in the search box (name, SKU or brand; F2 jumps to it), or tap a quick key.
2. For loose goods use Weight-based sale under Quick Actions.
3. Tap a line to change its price or discount; use the minus and plus buttons for quantity.
4. Choose the customer button to pick a named customer, or leave it as a walk-in customer (F9).
5. Pick a payment tile (Cash, Card, QR / Bank or Split). For cash, type Cash received to see the change.
6. Choose Review & Pay (F4), check the tenders and choose Complete sale.

The till never completes a sale offline: the cart is kept and Pay is disabled until the connection returns.

---
id: pos.discounts
title: Give a discount or change a price at the till
module: POS
page: /pos?tab=till
roles: ADMIN, SALES, CASHIER
keywords: discount, bill discount, line discount, price override, change price, percentage off, LKR discount, open price
---
You can discount a single line or the whole sale. A discount above the register's discount limit, and every price override, needs a manager's approval before payment.

1. For one line, tap the line in Current Sale and enter a Discount % or a Price override (Unit price for open-price items).
2. For the whole sale, use the Discount field under the subtotal (F7). Choose % or LKR first.
3. If the till shows Supervisor approval needed, a manager approves it with their PIN (see supervisor approval).
4. Continue with Review & Pay.

The register's Discount limit % is set under Registers & payments.

---
id: pos.split-tender
title: Take a split payment (several payment methods)
module: POS
page: /pos?tab=till
roles: ADMIN, SALES, CASHIER
keywords: split payment, split tender, part cash part card, multiple payments, mixed payment, card and cash, QR payment
---
Use the Split tile to pay one sale with more than one method, for example part card and part cash. Non-cash amounts can never exceed the total, and only the cash line gives change.

1. Add the items, then choose the Split tile and Review & Pay.
2. In Payment, tap each method you want to add. Cash stays last and is proposed for whatever is still due.
3. Enter each amount. For card, enter the Last 4 digits and Approval code if asked, run the card on the card machine, then tick Terminal approved.
4. Enter a Reference where the method requires one.
5. When the footer shows Paid in full or Change to give, choose Complete sale.

Split appears only when the register has more than one active payment method.

---
id: pos.on-account-store-credit
title: Sell on account (credit) or with store credit
module: POS
page: /pos?tab=till
roles: ADMIN, SALES, CASHIER
keywords: on account, credit sale, customer account, charge to account, store credit, credit bill, sell on credit, customer advance
---
On account and Store credit are payment methods that need a named customer. An on-account sale creates a posted customer invoice in Receivables; store credit uses the customer's open advances.

1. Choose the customer button in Current Sale and pick the customer.
2. Choose Split, then Review & Pay.
3. In Payment, tap the on-account or store-credit method. The dialog shows Store credit available for the customer.
4. Enter the amount and choose Complete sale.

An on-account sale is refused when it would take the customer over their credit limit or the customer is on credit hold. These methods only appear if a manager has added them under Registers & payments.

---
id: pos.park-bill
title: Hold (park) a bill and resume it later
module: POS
page: /pos?tab=till
roles: ADMIN, SALES, CASHIER
keywords: hold bill, park sale, suspend sale, parked bills, resume bill, recall bill, save cart
---
Parking saves the current cart so you can serve the next customer and finish this one later.

1. With items in Current Sale, choose Hold bill under Quick Actions (or press F8).
2. In Park current sale, add a Reference or note if you like and choose Park sale.
3. To continue it, open Parked bills, pick the bill and choose Resume sale.

Finish or park the current sale before you close your session. The number of parked bills shows under My shift.

---
id: pos.returns-refunds
title: Process a return and refund at the till
module: POS
page: /pos?tab=till
roles: ADMIN, SALES, CASHIER
keywords: return, refund, customer return, exchange, money back, return without receipt, refund bill, sales return
---
Returns are taken in the Returns section of the till against the original receipt, or without a receipt with a manager's approval. You can never return more than was sold less what was already returned.

1. Open Returns, scan or type the Receipt number and choose Find receipt (or choose Return without receipt).
2. Enter the quantity to return on each line and choose where the stock goes: Original stock or Quarantine.
3. Choose Review refund. If Manager approval required appears, choose Request manager approval.
4. In Refund payment, split the refund across the allowed methods so it adds up to the total, then choose Record refund.
5. Choose Print return receipt, or Start exchange to sell replacement items.

Card, bank and on-account refunds go back to the sale's own tenders. Cash above the cash the sale kept needs a manager. Returns without a receipt always go to quarantine.

---
id: pos.post-void
title: Void a whole receipt (post-void)
module: POS
page: /pos?tab=till
roles: ADMIN, SALES, CASHIER
keywords: void receipt, post void, cancel bill, cancel sale, reverse sale, wrong bill, void full receipt
---
A post-void reverses a complete receipt and refunds the original payment methods. It is only allowed in the same open session that made the sale, before anything on it has been returned, and always needs a manager's approval.

1. Open Returns, enter the Receipt number and choose Find receipt.
2. Choose Void full receipt.
3. Choose Request manager approval; a manager picks their name and enters their PIN.
4. Enter the Reason and choose Void receipt.

From Receipts you can also open a receipt and choose Request correction, which opens Returns with that receipt. A voided sale shows the status voided.

---
id: pos.line-voids
title: Remove a line or clear the cart (line and cart voids)
module: POS
page: /pos?tab=till
roles: ADMIN, SALES, CASHIER
keywords: remove item, delete line, void line, clear cart, reduce quantity, cancel item, void reason
---
Removing a line, lowering a quantity or clearing the cart is logged as a void with a reason. Increasing a quantity is not logged.

1. To remove a line, use its remove button; to clear everything, choose Clear in Current Sale.
2. Pick a quick reason, or type one under Other reason.
3. If the register sets a void approval amount and this void reaches it, a manager approves with their PIN first.

Voids appear on the X and Z reports as Line and cart voids, and in Reports under Manager approvals and voids. You must be online to lower a quantity.

---
id: pos.supervisor-approval
title: Supervisor (manager) approval and setting a supervisor PIN
module: POS
page: /pos?tab=setup
roles: ADMIN, SALES
keywords: supervisor override, manager approval, manager pin, supervisor pin, override, approve discount, set pin
---
Some till actions need a manager to enter their PIN on the cashier's screen: discounts above the limit, price overrides, post-voids, returns without a receipt, cash outs above the limit, large voids, cash refunds above the cash taken, and no-sale drawer openings when the register asks for it. Each approval is used once, for exactly that action and amount.

To set your PIN (managers):
1. Open Point of sale and choose Registers & payments.
2. Under Supervisor PIN choose Set supervisor PIN, enter the PIN and choose Save PIN.

To approve at the till:
1. Choose Supervisor approval under Quick Actions, or wait for the Manager approval dialog.
2. Pick the manager in Approved by, enter the Manager PIN and choose Approve.

When the register requires a second person, the signed-in user cannot approve their own action. Repeated wrong PINs lock the approver out for a while.

---
id: pos.drawer-activity
title: Record cash in, cash out or open the drawer without a sale
module: POS
page: /pos?tab=till
roles: ADMIN, SALES, CASHIER
keywords: cash in, cash out, petty cash from till, drawer activity, no sale, open drawer, pay out, float top up
---
Money put into or taken out of the drawer during a shift is recorded as drawer activity with a reason, so the expected cash stays right.

1. Open My shift.
2. Choose Drawer activity.
3. Pick the Activity: Cash in, Cash out or Open drawer without a sale.
4. Enter the Amount (not needed for a no-sale) and a Reason.
5. Choose Record activity.

A cash out above the register's cash out approval limit needs a manager's PIN. Opening the drawer without a sale may also need a supervisor; the button then reads Ask a supervisor.

---
id: pos.close-session
title: Close a till session (blind close, over and short)
module: POS
page: /pos?tab=till
roles: ADMIN, SALES, CASHIER
keywords: close till, end shift, cash up, blind close, over short, cash count, z report, x report, close register
---
Closing is a blind count: you count the drawer first and only then see the expected cash and the over/short. Counts outside the register's review threshold wait for a manager's review.

1. Finish or park the current sale.
2. Open My shift. Choose X report any time to see the shift so far (expected cash stays hidden from the cashier).
3. Choose Close session.
4. In Close register session, enter the counted amount for each method (cash is required) and an optional Note.
5. Choose Submit count.

The session then closes, or moves to review if the over/short is outside the threshold. Open Shift history to see the Z report with Expected cash, Counted cash and Over / short.

---
id: pos.session-review
title: Review a cash count and session statuses
module: POS
page: /pos?tab=sessions
roles: ADMIN, SALES
keywords: review count, needs review, session status, approve count, over short review, earlier day shift, recover shift, stale session
---
Sessions lists every till shift. Managers review counts that fell outside the threshold and recover shifts left open from an earlier day. FINANCE can read Sessions but not review.

1. Open Sessions and pick the Needs review filter (the Sessions count badge shows how many wait).
2. Open the session and choose Review count.
3. In Review cash count, enter Recounted cash only if you recounted, add a Review note, then choose Approve and close shift.

For Open from an earlier day, open the shift and choose Recover shift, enter the counted amounts and a Recovery reason.

Statuses:
- OPEN (open): the shift is selling.
- REVIEW (to review): the count is outside the threshold and waits for a manager.
- CLOSED (closed): counted and closed; the Z report is final.

Under the second-person rule another manager must review your own session.

---
id: pos.reprint-receipt
title: Find a receipt and reprint it
module: POS
page: /pos?tab=receipts
roles: ADMIN, SALES, CASHIER
keywords: reprint receipt, reprint bill, copy receipt, duplicate bill, find receipt, receipt search, print again
---
Receipts lists completed and voided sales. Cashiers see only their own. A reprint is marked COPY and is recorded in the audit.

1. Open Receipts.
2. Type in Search by receipt number and open the receipt.
3. Choose Reprint.
4. In Reprint receipt, enter a reason if you want and choose Print copy.

From the same window, Request correction opens Returns for that receipt. Back-office users can download the list with Export receipts.

Statuses:
- COMPLETED: the sale went through.
- VOIDED: the whole receipt was post-voided.

---
id: pos.price-book
title: Set selling prices in the POS price book
module: POS
page: /pos?tab=prices
roles: ADMIN, SALES
keywords: price book, selling price, change price, pos price, price list, effective date, charge, item price
---
The price book holds effective-dated selling prices for the till, for every register or for one register (a register's own entry wins). FINANCE can read it; SALES users and administrators change it.

1. Open Price book and choose New price.
2. Pick the Register, or All registers.
3. In Applies to choose Stock item (use Find stock item and set the Sales unit) or Charge (a non-stock charge with its Charge code, Charge name and Income account code).
4. Enter the Price and Tax code. For an open price, set a Minimum price and Maximum price.
5. Set Effective from (and Effective to if it should stop) and choose Save price.

To stop a price, choose End price on its row.

---
id: pos.quick-keys
title: Add or remove quick keys on the till
module: POS
page: /pos?tab=prices
roles: ADMIN, SALES
keywords: quick keys, hot keys, favourite items, till buttons, shortcut buttons, fast items, bakery buttons
---
Quick keys are one-tap buttons on the till for items you sell often. They can be for one register or all registers.

1. Open Price book and find the Quick keys card.
2. Choose New quick key.
3. Pick the Register (or All registers) and whether it is a Stock item or a Charge.
4. Enter the Label, the Category it is grouped under and its Position (1 to 99).
5. Choose Save key.

To take one away, choose Remove key on its row and confirm. The item still needs a current price in the price book to sell.

---
id: pos.payment-methods
title: Set up POS payment methods
module: POS
page: /pos?tab=setup
roles: ADMIN, SALES
keywords: payment method, tender type, add card payment, bank transfer, QR payment, on account method, store credit method
---
Payment methods decide which tenders the till offers. Each has a type: Cash, Card, Bank transfer / QR, On account or Store credit.

1. Open Registers & payments.
2. Under Payment methods choose New payment method (or Edit on an existing one).
3. Enter the Code and Name, pick the Type, and for Card or Bank transfer / QR pick the Clearing account.
4. Tick Require payment reference if needed, set the Sort order, keep Active ticked and choose Save method.

The till shows Cash, Card and QR / Bank tiles for the first method of each type, plus Split when there is more than one method.

---
id: pos.registers-cashiers
title: Add a register and assign cashiers to it
module: POS
page: /pos?tab=setup
roles: ADMIN, SALES
keywords: add register, new till, register setup, assign cashier, cashier register, receipt printer, paper width, till settings
---
A register is a till tied to one warehouse, with its own receipt numbers and control limits. Cashiers can only sell on registers assigned to them.

1. Open Registers & payments and choose New register.
2. Enter the Register code and Name, pick the Warehouse and the Receipt prefix (code and prefix cannot change later).
3. Choose the Paper width (80 mm or 58 mm) and set Discount limit %, Count review threshold, Cash out approval limit and Void approval from amount.
4. Tick Prices include tax, Require a second person for approvals and No-sale needs a supervisor as needed, then choose Save register.
5. On the register's row choose Assign cashiers, tick the users and choose Save assignments.

Test receipt printer prints a sample receipt for that register's paper width.

---
id: pos.sales-report
title: POS sales report (daily sales, payments, over and short)
module: POS
page: /pos?tab=reports
roles: ADMIN, SALES, FINANCE
keywords: pos report, daily sales, sales report, cashier report, z report summary, over short report, till report, export sales
---
Reports summarises point-of-sale activity for a date range, the last seven days unless you choose dates.

1. Open Reports.
2. Set From and To.
3. Read the sections: Sales by day and register, Payments, Cashiers, Sessions and over / short, and Manager approvals and voids.
4. Choose Export daily report to download it as CSV.

Sales by day shows receipts, sales, discounts, tax, returns and net sales; cost and margin appear only for users allowed to see cost. Cashiers do not open Reports.
