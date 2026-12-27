import { BookOpen, ShieldCheck } from 'lucide-react';
import { Overlay } from '../components';

/** "Help & resources" dialog (sidebar, demo ribbon and footer links). */
export function HelpDialog({ onClose }: { onClose: () => void }) {
  return (
    <Overlay title="Built around your factory" subtitle="Release 0.1.0" onClose={onClose} wide>
      <div className="help-body">
        <div className="info-banner">
          <BookOpen size={22} />
          <div>
            <strong>A real manufacturing workflow</strong>
            <p>
              Sales order → planning → material reservation & issue → production → quality release → dispatch
              → reconciled costing.
            </p>
          </div>
        </div>
        <h3>Getting started</h3>
        <ol>
          <li>Create a sales order and manufacturing order from an approved BOM.</li>
          <li>
            Ask a different authorized team member to approve the order. Demo roles are available in the
            profile menu.
          </li>
          <li>Reserve materials, issue to WIP, and start the manufacturing order.</li>
          <li>
            On the Shop floor, pick your work center and run the order&apos;s operations (start, pause,
            report, finish) when its product has an approved routing. Routings, shift calendars and skills
            live under Routings &amp; shifts.
          </li>
          <li>
            Record partial or final output on the shop floor. Review each resulting lot in Quality control.
          </li>
          <li>
            Dispatch released finished stock from Sales orders. Review cost allocations and journal postings
            in Costs & reports.
          </li>
        </ol>
        <h3>What’s available in this release</h3>
        <p>
          Authenticated sessions, tenant-scoped records, the manufacturing lifecycle, basic MRP, purchases and
          incoming QC, lot inventory, production costs, audit records and CSV exports. Routings, shift
          calendars and skills drive operations on the Shop floor. Maintenance tracks machine downtime by
          reason, corrective and preventive work orders with checklists, spare parts and labour, and MTBF/MTTR
          per work center on its shift working time. Work-center states follow production and maintenance, and
          every change is kept in the work center&apos;s history.
        </p>
        <p>
          Quality management: inspection plans with measured characteristics, nonconformance reports raised by
          failed inspections or by hand, dispositions (use as is with independent approval, scrap, return to
          supplier, rework into a new re-inspected lot) and CAPA with root-cause analysis and independent
          effectiveness checks.
        </p>
        <p>
          Production schedule: planners run a finite-capacity scheduler over every open operation (shift
          calendars, holidays, overtime, maintenance windows and open downtime, alternate work centers),
          compare the draft with the published schedule, publish it, and pin or drag operations to a work
          center and time. Everyone sees the published Gantt, late orders and capacity load; the Shop floor
          lists the next scheduled operations of each work center. When orders, operations, maintenance,
          downtime or calendars change after a run, the page says the published schedule may be out of date;
          nothing is re-scheduled without a planner.
        </p>
        <p>
          Performance (OEE) measures availability, performance and quality per work center and business day
          from the shift calendar, operation time logs, quantity reports and downtime; days without planned
          time or records are shown as not measured, never as 0 %, and planners close completed days so later
          calendar changes do not rewrite them.
        </p>
        <p>
          Traceability & recalls: trace any lot, manufacturing order, goods receipt, purchase or sales order,
          delivery or supplier backward to its suppliers and forward to the customers who received it, as a
          graph or an indented tree. Quality opens a recall from suspect lots or a supplier’s deliveries,
          contains it (affected stock in hand goes on hold through recall nonconformances), records each
          customer notification, exports the notification list and closes it once everything is dispositioned.
        </p>
        <p>
          Licensing: each site runs on a signed licence file with a number of named users. An administrator
          installs or replaces it under Administration → Licence. When a licence expires there is a grace
          period (normally 14 days); after that the workspace becomes read-only. Your data is never deleted,
          hidden or encrypted: it can always be viewed and exported, and sign-in, password changes and licence
          renewal keep working.
        </p>
        <p>
          Backups (administrators): on a Windows server the database is backed up every night, encrypted with
          the owner’s backup key and checked after writing. Administration → Backups shows the last and next
          backup, the history and the last restore drill; the bell warns when no backup succeeded for 48 hours
          or the last restore drill is more than 90 days old. Restores run on the server with the owner’s
          offline key, never from the browser.
        </p>
        <p>
          Industry starter packages (administrators): Administration → Industry packages offers ready-made
          templates for plastics and packaging, and for food and beverage. The preview lists what would be
          created, what already exists and any conflicts; choose the sections, map work-center types to your
          own work centers and exclude conflicts before applying. Nothing is overwritten, BOMs and routings
          arrive as drafts for review, and the bell reminds planners of drafts still waiting. The food quality
          checks are starter checks to be reviewed by your food-safety lead, not a certified HACCP plan.
        </p>
        <p>
          Shop type (administrators): Settings → Shop type sets up a new shop in minutes from a start pack for
          a bakery and cake shop, a grocery or mini-market, a pharmacy, or a phone and electronics shop:
          categories, sample products with till prices and quick keys, reorder levels, the main till with its
          receipt, expiry alerts, and the pages and overview cards that kind of shop uses. A new, empty
          workspace offers it on the overview. Preview first; your own records are never overwritten and
          applying again adds only what is missing. The Sri Lanka VAT codes are added only when you tick them,
          for a VAT-registered shop. Pharmacy prescription medicines remind the cashier to check the
          prescription and take no cashier discount without a manager. Phone packs track each IMEI and print
          the warranty on the receipt. Remove sample products removes every sample in one click (their history
          stays), and Pages and overview cards switches off the pages your shop does not use.
        </p>
        <p>
          Accounting (finance and administrators): every posting lands in a chart of accounts with asset,
          liability, equity, income and expense accounts, header accounts and balances as of any date. Manual
          journals (accruals, reclassifications, corrections) balance to the cent, post on their own posting
          date in an open period and need a second person&apos;s approval under the manual-journal policy; any
          posted entry can be reversed once with a reason. The trial balance, as of a date or for a period,
          exports to CSV, and each account opens its ledger with opening and running balances. Profit &amp;
          loss and Balance sheet show comparisons and open the ledger for the selected dates. Cash book shows
          receipts, payments and running balances. Period close lists reconciliation checks and sign-offs
          required to close.
        </p>
        <p>
          Year-end: under Accounting → Year-end, a fiscal year (April to March unless changed in
          Administration → Accounting periods) closes once its twelve months are closed from the period-close
          checklist, no journal, write-off, refund or payment run dated in it is pending and the trial balance
          balances. One finance user prepares the closing journal, which moves every income and expense
          balance into retained earnings on the year&apos;s last day; another approves it, which posts it and
          locks the year. Only an administrator can reopen the most recent closed year, with a reason; its
          closing journal is reversed. Annual statements (profit or loss, financial position, changes in
          equity and cash flows) show the previous year beside the selected one, print and export to CSV; they
          are prepared for review, not certified, and a year that is not closed is marked as a draft.
          Cash-flow categories of balance-sheet accounts can be changed there too.
        </p>
        <p>
          Bank reconciliation (finance users and administrators): register a bank ledger account with its bank
          name, the last four digits of the account number and an opening reconciled balance; import a
          statement CSV (your browser reads the file, you map the date, description, reference, amount or
          debit/credit and balance columns once and can save the mapping); duplicates are skipped and running
          balances checked. Confirm suggested matches (same amount with the reference found, or within a few
          days), match one line to several by hand when the amounts add up exactly, and record bank charges,
          interest or other items as manual journals under the journal approval policy; the line matches
          itself when the journal posts. A reconciliation finalises at a zero difference and locks its matched
          lines against reversal; a second person approves when the finaliser recorded adjustment journals,
          and only an administrator reopens it.
        </p>
        <p>
          Taxes: finance users and administrators keep tax codes with stacked (optionally compound) components
          and effective-dated rate history under Accounting → Taxes, apply a country template (Sri Lanka VAT
          first: a starting point to be verified by a qualified accountant; no certification is claimed),
          record partner tax registration and exemptions and item default codes. Sales and purchase order
          drawers show an estimated tax breakdown; customer invoices and credit notes record and post the
          sales tax, supplier invoices and debit notes in Payables the input tax.
        </p>
        <p>
          Receivables (finance, administrators; sales prepares and reads): a customer invoice is built from
          the delivered, not yet invoiced lines of one customer plus charge lines such as freight, with the
          tax worked out on the invoice date. Dispatch already put each delivery&apos;s net into receivables,
          so posting an invoice adds only its tax, its charges and any price difference; a delivery is
          invoiced once. Credit notes give allowances on a posted invoice or credit the tax of a customer
          return; cash receipts settle open invoices (oldest first by default), keep any remainder as an
          advance to apply later and can be reversed when a cheque bounces. Customer balances show ageing
          (current, 1–30, 31–60, 61–90, over 90 days) as of any date and each customer&apos;s statement,
          printable and as CSV.
        </p>
        <p>
          Refunds and write-offs (finance, administrators): an unapplied customer advance can be paid back
          from its receipt or the customer&apos;s statement (customer advances against the bank or cash
          account), never more than is left, and reversed if the transfer comes back. An uncollectable invoice
          balance is written off from the invoice with a reason; small write-offs post when submitted, larger
          ones wait for a second person under the customer write-off approval policy (never the person who
          created, edited or submitted it), and small balances can be cleared in bulk, one write-off per
          invoice. A write-off settles the invoice like a payment and posts bad-debt expense against
          receivables; it does not reverse the output tax of the invoice, so claim any bad-debt tax relief
          separately. Reversing a write-off reopens the invoice. Refunds and write-offs appear on the customer
          statement and in the ageing.
        </p>
        <p>
          Collections (dunning; finance and administrators act, sales reads): ordered dunning levels by days
          overdue, each with a minimum overdue amount, a letter text with placeholders and an optional credit
          hold. A run previews, as of a date, the highest level each customer has reached and not yet been
          sent; blocked customers and disputed invoices are left out. Issuing records the letters and each
          invoice&apos;s level for good; letters print one per page, export as CSV and open as an email draft
          in your own mail program (nothing is sent and no interest or fees are charged). A credit hold shows
          as a warning on sales orders and is lifted by finance with a reason.
        </p>
        <p>
          Payables (finance posts; planners and warehouse users read): supplier invoices are matched to
          quality-released receipts in the purchase unit or the base unit, or recorded without an order for
          services and utilities, with input tax and a due date from the supplier&apos;s payment days. Price
          allowances post as debit notes, goods returned in Purchasing become debit notes too. Supplier
          payments are allocated to open invoices oldest due first (partly if needed; the rest is held as an
          advance), posted on their payment date once a second person approves them under the supplier-payment
          policy, and can be reversed for a returned cheque. A payment run creates one draft payment per
          supplier for everything due by a date. Balances & ageing shows what is owed per supplier by days
          past due; each supplier opens its open items and a statement with a running balance (CSV).
        </p>
        <p>
          Supplier refunds and write-offs (finance and administrators act; planners and warehouse users read):
          money a supplier pays back is recorded against a payment&apos;s open advance, or against a debit
          note&apos;s rest while the supplier owes us, never more than is open, and can be reversed. A small
          invoice remainder the supplier will not claim, or an advance that will not come back, is written
          off; above the supplier write-off threshold a second person approves it (never its creator), below
          it posts on submit. Input tax is not changed. Write off small remainders in bulk from the Write-offs
          tab; advances open over 60 days appear in the attention center.
        </p>
        <p>
          Costing (planners and finance act; viewers read): standard cost versions per finished or
          semi-finished item are computed from an approved BOM and routing (material at standard prices, setup
          and run minutes at the work-center standard rate, overhead per hour or as a percentage, and expected
          scrap), approved with an effective date and kept unchanged; purchased materials get standard prices
          entered or proposed from the last purchase or the average cost. Each manufacturing order with output
          is compared with the standard in effect when it started: material price and usage, substitutions,
          labour rate, setup and run efficiency, overhead, lot size and yield, adding up exactly to actual
          minus standard cost of the good output. Variances are a report only; nothing is posted.
        </p>
        <p>
          Workforce (HR keeps employee records; planners and HR roster and approve; finance keeps labour
          rates): employees carry only what HR needs (no national ID, bank details, salary or date of birth),
          and only HR, administrators and the employee see personal fields. Weekly rosters place people on the
          work center shift calendars and show skills, leave and crew gaps where routings need a crew; they
          never change scheduling or OEE. Everyone linked to an employee clocks in and out under My time &amp;
          leave, submits the week and requests leave (half days count). Corrections are new audited entries,
          never edits. A supervisor who is not the employee approves timesheets and leave. Labour cost
          compares attended and productive hours × rate per work center and week, and the payroll export
          prepares hours, overtime, leave and absences without statutory deductions.
        </p>
        <p>
          Point of sale (cashiers sell on the registers they are assigned to; sales managers set up registers,
          the price book, quick keys and payment methods and approve with their supervisor PIN; finance reads
          receipts, sessions and reports): open a session with a cash float, scan or search products, take
          cash, card, bank/QR, on-account or store-credit payments in any split, and print 80 or 58 mm
          receipts. Discounts above the register limit, price overrides, post-voids, returns without a receipt
          and large cash outs need a different person&apos;s PIN when the register asks for one. The close is
          blind: count first, then see over or short; counts outside the threshold wait for a manager. Every
          sale and return posts stock and the ledger at once, and an interrupted payment is retried with the
          same key, never charged twice.
        </p>
        <p>
          Till shortcuts: <kbd>F2</kbd> search or scan, <kbd>F4</kbd> review and pay, <kbd>F8</kbd> park the
          sale, <kbd>Esc</kbd> clear the search or close a dialog.
        </p>
        <p>
          Barcode scanners, labels and receipt printers: a USB scanner works like a keyboard; set it to US
          keyboard with an Enter suffix (Tab or no suffix also work) and scan into the till, Add product or
          the Products search. Products without a barcode get a store EAN-13 code from Add product (No
          barcode? Generate one), the item&apos;s Barcodes tab, or the Products list (filter Products without
          barcode, then Generate barcodes). Print labels from the Products list or a barcode in 38 × 25 to 100
          × 50 mm label-printer sizes, 72 mm wide on an 80 mm receipt printer such as the Xprinter XP-80A, or
          on A4 sticker sheets; in the print window choose Margins None and Scale 100. A browser cannot open
          the cash drawer itself: turn on &quot;open cash drawer&quot; in the receipt printer&apos;s Windows
          driver. The setup guide for the installer is docs/clients/CAKERBAKERS_DEVICES.md.
        </p>
        <p>
          Bake plan (planners and shop managers): each bakeable product gets a quantity for the day (tomorrow
          by default) from the average of the same weekday over the last weeks (unusual days left out), the
          recent trend, Poya days and events on the calendar, a safety buffer and the cake orders due, less
          the stock still good that day, rounded up to the batch. Every line says why. Change any quantity and
          confirm; the ingredients needed show against stock with what is short, and with purchasing a draft
          purchase order covers the shortages. Print the baker&apos;s sheet on A4. Record bake puts the
          products into the shop&apos;s stock and uses their ingredients at cost (with Manufacturing, products
          made from a BOM go to production orders instead). The day after, Plan vs sold shows the accuracy,
          leftovers at cost and sell-outs, which lift the next suggestion.
        </p>
        <p>
          Recipe margins (planners, shop managers and finance): each recipe product&apos;s cost per unit from
          its ingredients (latest purchase price, average cost of stock or the approved standard), sub-recipes
          and labour and overhead per batch, against its till price without tax. When a supplier price or a
          receipt moves an ingredient, every product that uses it is costed again, and a margin below the
          target (25% by default, per category if set) raises an alert. The what-if tries a new ingredient
          price and suggests a till price for the target margin, rounded to Rs. 5 or 10.
        </p>
        <p>
          Waste &amp; expiry (shop, planners and finance): at close, Leftovers lists every lot whose last
          sellable day has come. Waste each one with a reason (it leaves stock at its cost, posted to Waste
          and shrinkage), mark it down for tomorrow with its day-old rule, or keep it one more day; part of a
          lot can be wasted first. Markdown rules (evening from a time, or day-old, per product or category)
          apply at the till by themselves, online and offline, as a line discount the cashier sees; the
          cashier&apos;s own discount still keeps to the register&apos;s limit. From the hint time the
          Markdowns tab suggests what may not sell before close. Expiring lists stock inside its alert window
          (per category if set); each morning the owner is told what expires soon. The waste report shows the
          money lost by day, week or month, why and on which products, with a CSV export. A day of heavy waste
          never raises the bake plan as a sell-out.
        </p>
        <p>
          Branches (shops, planners, stores and finance): every shop and the central bakery is a branch with
          its address, opening hours, receipt prefix, tills, stock and its own till prices. A workspace with
          one shop sees no branch pickers. Each shop sends its order for tomorrow to the central bakery; a
          submitted order counts on the central bake plan. A transfer leaves the sender when it is dispatched
          and is in transit until the shop receives it; anything short or damaged needs a reason and is
          written off at its cost. Print the dispatch note on the 80 mm printer or on A4. Performance shows
          sales, margin, waste and transfer losses by branch.
        </p>
        <p>
          Wholesale (sales, stores and finance): cafés and supermarkets get a price list with quantity breaks,
          a credit limit and payment terms. An order over the limit is held until finance overrides it with a
          reason. Standing orders (the same products on chosen weekdays) make each delivery day&apos;s order
          at 2 pm the day before and count on the bake plan. The stores deliver under one delivery note;
          finance invoices it and prints the customer&apos;s statement.
        </p>
        <h3>What works offline</h3>
        <p>
          The till keeps selling when the internet or the server is down. While online it keeps an offline
          copy of the prices, barcodes and unit codes and a block of offline receipt numbers (the line under
          the sale says &quot;Offline ready · updated 2 min ago&quot;). When the connection drops it switches
          by itself: scan and search as usual, take cash, or card on the card terminal with the approval code
          typed in. Receipts print at once, numbered like FC-O-000201 and marked &quot;Offline sale · will
          sync&quot;.
        </p>
        <p>
          Offline you cannot take bank transfers, credit or on-account sales, cake orders, pickups, cash on
          delivery, returns or refunds, approvals beyond your limit, remove lines or add customers: the till
          says why. When the connection is back the sales sync in order, exactly once; the till shows how many
          are waiting. Anything that changed meanwhile (a price, stock, a unit sold elsewhere) is flagged for
          the manager in Point of sale → Sessions → Offline sync review, never dropped; a sale whose shift was
          already counted waits there for a manager to post it.
        </p>
        <p>
          The app also opens without internet once it has been opened online. Set an offline unlock code on
          the till (the link next to &quot;Offline ready&quot;): if the app starts without a connection,
          choose Open the offline till and enter it. It works over HTTPS or on this computer, expires a day
          after the last refresh and locks after five wrong codes. When a new version is ready the app asks
          before it reloads.
        </p>
        <h3>Online payments, LankaQR and card batches</h3>
        <p>
          Payment links: a cake order without a deposit gets &quot;Pay deposit online&quot; (Point of sale →
          Pickups), and a posted invoice gets &quot;Payment link&quot;. Send the link; the customer pays by
          card or online banking on PayHere&apos;s page, and the deposit or invoice payment is recorded when
          PayHere confirms it, never before. Point of sale → Online payments lists every payment with its
          history, the link to send again, refunds (made in the PayHere portal, then recorded here) and
          payouts received in the bank. Administration → Payments turns links on and sets the deposit
          percentage; the PayHere merchant ID and secret are set on the server and never shown.
        </p>
        <p>
          LankaQR: with the merchant data from your bank, a bank method shows a QR code for the amount at
          checkout. When the customer&apos;s banking app shows success, tick Paid with the transfer reference;
          the payment is then verified against the bank statement like any bank transfer. Card terminal: type
          the brand and terminal ID with the approval code if you like, and at day end record the
          terminal&apos;s batch in Point of sale → Card settlements; a difference with the till needs a note
          and shows in the daily reconciliation.
        </p>
        <h3>Online cake orders</h3>
        <p>
          Point of sale → Online cakes → Order page turns on the shop&apos;s own order page: its address
          (/order/your-shop), a share link and a QR poster to print for the counter. Set the open days, pickup
          hours, notice, cakes per day, the deposit (a percentage or a fixed amount) and the cakes with their
          sizes, flavours, fillings and icing colours. Customers choose a cake on their phone in English,
          Sinhala or Tamil, add a message and up to three photos, pick a time and send the request; no sign-in
          is needed and the price is always the shop&apos;s own.
        </p>
        <p>
          Each request arrives under Requests (and as a message to the owner). Accept it, decline it with a
          reason, or propose another price or pickup time that the customer accepts on their status link. Once
          accepted the customer pays the deposit online with PayHere or by bank transfer, which Finance
          verifies against the bank statement. Only then does the request become a cake order in Pickups and
          the Cake calendar, with the deposit held as a customer advance.
        </p>
        <h3>Sinhala and Tamil at the shop</h3>
        <p>
          Choose English, සිංහල or தமிழ் on the sign-in screen or under your name in the top bar. The choice
          stays on this device. The shop screens change language: the till with its payments, holds, shifts
          and X and Z reports, receipts, cake orders and online cakes, the bake plan and the baker&apos;s
          sheet, waste and expiry, the business overview, notifications and the test inbox, and branch orders,
          transfers and wholesale orders. Other back-office pages stay in English for now. Names, products and
          notes typed by the shop are shown as they were typed.
        </p>
        <p>
          Each till prints its receipts in its own language: Point of sale → Registers → Receipt language
          (English, Sinhala, Tamil, or English with Sinhala). Receipts print through the browser and the
          computer&apos;s printer driver on 80 mm and 58 mm paper, so the letters come from the
          computer&apos;s fonts. If the printer test shows boxes instead of Sinhala or Tamil letters, install
          the free Noto Sans Sinhala and Noto Sans Tamil fonts. The Sinhala and Tamil wording is awaiting a
          native speaker&apos;s review.
        </p>
        <h3>What remains on the roadmap</h3>
        <p>
          Financial statements, advanced personnel workflows (payroll calculation), machine telemetry,
          extended onboarding, cloud synchronization, signed Windows installation, SaaS billing and AI
          services. The repository documents acceptance criteria and readiness gaps.
        </p>
        <div className="help-callout">
          <ShieldCheck size={18} />
          <p>
            This is an engineering foundation with demonstration data. Production certification, security
            review, installation validation and backup recovery tests remain required before commercial
            operation.
          </p>
        </div>
      </div>
    </Overlay>
  );
}
