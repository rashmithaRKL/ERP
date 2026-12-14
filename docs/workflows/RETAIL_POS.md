# Café, bakery and grocery POS

All three counters use the existing ERP theme. V84 covers register sessions, product scanning and quick keys, price books, discounts, parking sales, split tenders, receipts, returns, stock and ledger postings, and POS reporting. The workflows below identify the extensions needed for each counter.

| Counter | Staff workflow | Delivery |
| --- | --- | --- |
| Grocery and food city | Scan packed items or weighed labels and see the selling unit and quantity before payment. Use product lookup and edit the quantity for loose items. | V88 adds printed weight labels to the catalog and the register. The till can also take a manually entered weight using its existing quantity field. |
| Café | Pick the size and extras, capture item notes, record dine-in or takeaway, and route ordered items to the kitchen. Let staff reopen a table ticket, then split its items across checks or use multiple tenders on a check. | V84 owns parked sales and split tenders. Modifiers, kitchen routing, table service and splitting a check by item are follow-ups. |
| Bakery and cake shop | Sell ready-made items from quick keys or printed labels. For a custom cake, record the design, inscription, pickup time and deposit, then take the balance and mark it collected. | V84 provides quick keys and V88 adds weighed labels. V89 takes custom orders, ties cash advances to pickup and records collection. Bakery production scheduling remains a follow-up. |

Square’s retail guide covers selling by weight from a scale label. Its restaurant guides document order modifiers, kitchen tickets, and splitting or merging open tickets. Shopify documents split payment methods on one sale. [Square weighed items](https://js.squareup.com/help/us/en/article/6694-sell-items-by-weight) · [Square item modifiers](https://squareup.com/help/us/en/article/5119-create-and-manage-item-modifiers) · [Square kitchen tickets](https://squareup.com/help/us/en/article/5194-print-order-tickets) · [Square split and merge tickets](https://squareup.com/help/us/en/article/8439-split-and-merge-open-tickets) · [Shopify split payments](https://help.shopify.com/en/manual/sell-in-person/shopify-pos/payment-management/multiple-partial-payments)

## V88 scale labels

1. In **Products**, open a weight-based item and select **Barcodes → Set up scale label**.
2. Enter the first seven digits of the store’s label, starting with `2`, and the number of decimal places the scale uses for the item’s base unit.
3. Scan or type a label in **Test a printed label**. For example, `2012345003750` with prefix `2012345` and three decimals resolves to `0.375 kg` for an item stocked in kilograms.
4. Add a POS price for the item in its base unit and make it available in the register’s warehouse. In **Point of sale → Till**, scan the label to add the decoded weight to the cart.

The supported store format uses seven item-prefix digits, five weight digits and the EAN-13 check digit. Verify the layout against the scale before configuring the item. GS1 variable-measure numbering depends on the regional setup. [GS1 variable-measure items](https://support.gs1.org/support/solutions/articles/43000734396-what-is-a-variable-measure-trade-item-)

`GET /api/items/by-barcode?code=…` preserves exact barcode lookup first. For a weight label, its additional `barcodeType` is `SCALE_WEIGHT` and `quantity` is the decoded sale quantity. Since labels use the item’s base unit, `baseQuantity` is the same value. Unknown codes receive a 404. Recognized labels with an invalid check digit, zero weight, or an inactive item receive a 409. Each organization maintains its own prefixes.

`GET /api/pos/scan?registerId=…&code=…` uses the register’s price book and the same exact-barcode precedence. For a weight label it includes `quantity` in the returned selling unit. The till uses that quantity for the existing quote, payment, receipt and inventory posting flow.

In the isolated Brave demo, saving the example prefix for a kilogram item made the valid label display `0.375 kg`. Changing the final digit displayed the check-digit error. Scanning the valid code in Products search opened the configured item.

## Terminal integration checks

- Require the terminal’s existing register, session and permissions at checkout. Resolve the barcode under the cashier’s organization and use the returned quantity with the existing pricing and stock posting.
- Scan a packed barcode and two labels for the same weighed item. Confirm that the pack quantity follows its conversion, the weighed quantities remain exact, and receipt and stock movement agree with the cart.
- Check invalid labels, inactive items, unknown prefixes, a packed barcode that matches a label exactly, and a return of part of a weighed purchase.
- Use supported shop hardware for the final counter test. Include the store’s own scale labels, a barcode scanner, receipt printing and confirmation of each configured payment method.

## Cashier pickup orders

Add products to the till cart, choose a named customer and select **Book pickup**. A product reservation holds available stock in that register’s warehouse. A custom cake booking records the design or inscription and can be taken ahead of production. Enter the pickup time and any cash advance received.

At collection, open **Pickup orders** from an empty cart. The till shows the payable balance after applying the advance and shows both totals if pricing changed. Collection uses the normal cashier receipt and stock posting. Cancellation releases reservations and makes any remaining advance available as customer credit or for refund by Finance.

## Point of sale workspace (V93)

Open **Business → Point of sale** from the ERP navigation. POS sections are listed under Point of sale in the left
sidebar. On a narrow screen, select a section from the picker above the register. Cashier sections include New sale,
Parked bills, Cake orders, Reservations, Receipts, Returns and My shift. The available back-office sections depend
on the signed-in role. The existing `/pos?panel=parked` and `/pos?tab=sessions` links still
open their respective tabs.

Use the register selector above checkout to switch registers. It stays locked during payment confirmation. Payment
tiles follow the register's configured methods, and Split appears when more than one method is available.

## Supervisor shift review (V92)

Open **Point of sale → Sessions** as a POS manager or administrator. **Open** shows the current cashier, receipt count
and sales total for each register. Filter by register, or choose **Open from an earlier day** to find shifts still open
from a previous business date. Select a session number to open its X report. This view refreshes while visible.

When a cashier’s blind count exceeds the register’s variance threshold, open **Needs review** and select the session to
check the expected cash, the submitted count and the difference. Choose **Review count**, add a note, and enter a new
amount if you recounted the drawer. Approving closes the shift. Its Z report is available under **Closed**, with the
count, the reviewer and the note. Finance can read the reports. A manager’s own shift goes to another reviewer when
the register requires a second person.

## Supervisor pickup monitor (V95)

Open **Point of sale → Pickup monitor** as a POS manager or administrator to see scheduled cake orders and reservations
across your registers. Filter by register and order type, or search by pickup number or customer. **Due today** uses
Sri Lanka business time. **Overdue** shows orders still open after their pickup time. Select an order to see its
booking notes, advance and booked balance. Staff collect and cancel pickups from their existing register workflow.

## Store devices and demo checkout (V94)

- **Scanner**. Configure the scanner to type the barcode and send Enter. In **New sale**, click the barcode icon or press F2 to focus the scan field. Keep UPC or EAN output in the same form as the saved item barcode. Scale labels use the register's existing variable-weight workflow.
- **Product labels**. In **Products → Barcodes**, generate an internal barcode or enter a supplier barcode. Save it against the selling unit, then choose **Print label**. Select the physical label stock and copy count, then use actual size in the printer dialog. Internal codes use Code 128. Valid UPC and EAN codes use their retail formats. [JsBarcode formats](https://github.com/lindell/JsBarcode#supported-barcodes)
- **Card terminal**. For a live sale, enter the card amount on the shop terminal and confirm the amount in POS after the terminal approves it. Record the terminal reference where configured. In the demo workspace, use **Approve on demo terminal**. The ERP records a simulated approval.
- **Receipt printer**. Configure the register for its 58 mm or 80 mm roll. Use **Test receipt printer** under **Registers & payments**, then choose the actual printer and paper stock in the print dialog. Use **Print receipt** after a sale or open a copy from **Receipts**. [Browser print settings](https://developer.mozilla.org/en-US/docs/Web/CSS/Guides/Media_queries/Printing)
- **Cash drawer**. In **My shift → Drawer activity**, record a no-sale opening and give a reason. Use **Open demo drawer** to simulate it. On a supported printer-connected drawer, choose **Print drawer slip** and select the printer profile configured to open the drawer on printing. Keep a separate profile for receipt copies when those should print with the drawer closed. [Epson driver example](https://files.support.epson.com/pdf/pos/bulk/apd6_printer_en_revc.pdf#page=15)
