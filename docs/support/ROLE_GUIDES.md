# Role guides (MB-32a)

Short guides for the four people who use the shop day to day. They describe what the app does today (checked against the
code on 18 December 2026). For incidents, follow the matching [runbook](RUNBOOKS.md). For who to call, see the
[support model](SUPPORT_MODEL.md).

| Guide | App role | Where they work |
|---|---|---|
| Cashier | CASHIER (or SALES working a till) | **Point of sale**: New sale, Parked bills, Cake orders, Reservations, Receipts, Returns, My shift |
| Shop manager | SALES (called "POS manager" in the app) | Everything a cashier has, plus Sessions, Pickup monitor, Price book & quick keys, Registers & payment methods, Reports |
| Accountant | FINANCE | **Accounting**, **Receivables**, **Payables**, and read access to POS Sessions, Receipts and Reports |
| Administrator | ADMIN | Everything, plus **Administration** |

The ADMIN role can do everything a manager can. The left menu shows only what a role may use. If a menu entry is missing,
the role does not have it: ask the administrator rather than looking for a workaround.

---

## Cashier guide

**Start of the day**

1. Sign in with your own account. Never share it. Passwords are at least 16 characters.
2. Open **Business, Point of sale**. Choose your register at the top (it is locked while a payment is in progress).
3. If the register shows **Earlier-day shift** or **Recovery awaiting review**, you cannot sell yet. Tell the shop manager
   (Runbook 2).
4. Choose **Open session**, enter the **opening float** you actually received, and confirm. The toolbar then shows the
   shift owner and the business date.

**Selling**

1. **New sale**: scan the barcode (click the barcode icon or press **F2** to put the cursor in the scan field), search
   for the product, or press a quick key. Check the quantity and price on the screen. A scale label adds the weighed
   quantity by itself.
2. Choose a customer when the sale is on account, uses store credit or needs a name.
3. Press pay (**F4**). Choose the payment method or **Split** to use more than one. For card, use the card machine first,
   then tick **Terminal approved [amount]** and enter the reference or approval code if asked. For cash, enter the amount
   given and check the change.
4. After the sale is completed, **Print receipt**. Give the customer the receipt.
5. **Park** an interrupted sale (**F8**, or *Park current sale*), and find it later under **Parked bills**.

**Things you cannot do alone.** Lowering a quantity, removing an item, cancelling a sale, a no-sale drawer opening and a
void of a whole receipt all need a **manager** to enter their supervisor PIN. Ask the manager to come to the till. Do not
ask for the PIN.

**Returns**: **Returns**, scan or type the number on the customer's receipt (or return without one if the register
allows it), pick the items and the refund method. Cash refunds are limited to the cash that receipt kept. A manager
approves anything beyond the rules.

**Cake orders and reservations**: add the products, choose a named customer, **Book pickup**, enter the design or
inscription, the pickup time and any advance received. At collection open **Cake orders** from an empty cart and take the
balance.

**Cash movements**: under **My shift, Drawer activity** record cash in, cash out or a no-sale, with a reason.

**End of shift**

1. Open **My shift** and choose **Close register session** (title *Close register session*).
2. Count the drawer and enter what you **counted** for cash, card and bank. You do not see the expected amount until you
   submit. This is a blind count on purpose. Do not try to match a figure.
3. Submit. If your count differs a lot, the shift goes to **Needs review** and a manager reviews it. Hand over the drawer
   to the next cashier, who opens their own session with their own float.
4. **Never leave a shift open overnight.** At midnight (Sri Lanka time) you can no longer close it and a manager must
   recover it.

**If something goes wrong**: network down, printer broken, card machine disagrees with the till: stop, do not ring the
sale again, and tell the manager. The runbooks are written for that situation (Runbooks 1 and 3).

---

## Shop manager guide

You do everything a cashier does, plus oversight and the settings of your registers. Your menu also shows **Sessions**,
**Pickup monitor**, **Price book & quick keys**, **Registers & payment methods** and **Reports**.

**Daily**

1. **Supervisor PIN.** Set yours under **Registers & payment methods, Set supervisor PIN**. Keep it private. A cashier
   asks you to enter it at the till for approvals (voids over the limit, no-sale, cancel a sale, a refund beyond the
   rules). Five wrong PINs in 15 minutes lock your approvals for that cashier. Setting a new PIN clears the count.
2. **Sessions.** Shows each register's current cashier, receipt count and sales total. The menu shows a count of shifts
   needing attention. Filters: **Open**, **Needs review**, **Open from an earlier day**, **Closed**, **All shifts**.
   Open a session number to see its X report (open) or Z report (counted).
3. **Review a count.** In **Needs review**, open the session, choose **Review count**, add a note and, if you recounted
   the drawer, enter the new amount. Approving closes the shift. You can never review your own shift, and where the register
   requires a second person you cannot approve a count you made yourself.
4. **Recover an earlier-day shift** (a cashier left a shift open past midnight): Runbook 2. You cannot recover your own.
5. **Pickup monitor.** Scheduled cake orders and reservations across your registers. Filter by register and type, search
   by pickup number or customer. **Due today** uses Sri Lanka business time. **Overdue** shows orders still open after
   their time. The monitor works even while you are not running a selling shift.
6. **Registers & payment methods** (your registers and their loss-prevention rules): **Void approval amount** (empty means
   never; once a cart line's voids reach it, further voids need your PIN, and splitting a void into smaller ones does not
   avoid it) and **No-sale needs approval** (on by default). Use **Test receipt printer** after any printer change.
7. **Price book & quick keys.** Maintain POS prices (effective-dated), quick keys and item barcodes. **Products,
   Barcodes** is where an internal barcode is generated and where **Print label** prints shelf or product labels at actual
   size. A weight-based item can be set up for **scale labels**.
8. **Reports.** Sales, payments, cashiers and sessions, with CSV. Cost and margin are shown only to finance and
   administrators.

**Corrections.** Void a receipt in the same shift (**Returns, Void receipt**, your PIN, a reason). For a receipt from
an earlier shift use a **return**. Tell the accountant about anything unusual. Never ask anyone to edit records: posted
records are corrected by reversal (Runbook 7).

**Before the pilot or a go-live day**: check each register's float policy, receipt width (58 mm or 80 mm), card
terminal confirmation procedure, the paper downtime procedure, and that at least two managers have PINs so that one can
review the other's count.

---

## Accountant guide

Your role (FINANCE) works in **Accounting**, **Receivables**, **Payables** and **Administration, Accounting periods**.
In **Point of sale** you can read Sessions, Receipts and Reports, but not sell.

**Daily and weekly**

1. **POS shifts.** Look at **Point of sale, Sessions** for **Needs review** and **Open from an earlier day**. Ask the shop
   manager to review or recover them. Over and short amounts post to cash over/short.
2. **Card and bank settlement.** Compare the provider's settlement report with the card and bank tender totals in each shift's
   Z report and the POS payments report. Clear fees and timing differences with a manual journal. Card terminals are
   not integrated: the ERP records what the cashier confirmed (Runbook 3).
3. **Bank reconciliation** (**Accounting, Bank reconciliation**) and the **Cash book**.
4. **Manual journals** (**Accounting, Journals**): draft, submit, and a different approver posts. You can never approve
   a journal you created, edited or submitted, administrators included.

**Month end**

1. Work **Accounting, Period close**: clear blocking checks, sign off the tasks. If a check cannot be cleared, request an
   override with a reason and have a different finance user approve it (Runbook 5).
2. **Administration, Accounting periods**: close the period in date order. After the close, nothing can be posted into it.
3. Statements: **Trial balance**, **Profit & loss**, **Balance sheet**. **Year-end** closes the year.

**Corrections.** Everything posted is immutable. Use a reversal or the document's own correction (credit note, debit note,
reverse receipt or payment, POS return). Journal entries created by a document cannot be reversed from the journal
list. Runbook 7 has the table.

**Things the accountant owns that the system cannot decide**: chart of accounts mappings, tax treatment and invoice
wording signed off for the client, the float funding policy, opening balances. Legal and tax compliance claims are not made
until the legal review planned for MB-30.

---

## Administrator guide

**Users and sign-in** (**Administration, Users**; ADMIN only, audited)

- **Add team member**: set a role and an initial password of at least 16 characters, share it privately. The user must
  choose their own password at the first sign-in.
- **Reset password**: shows a temporary password **once**. The user's sessions end. **Reset two-step sign-in**: for a user
  who lost their phone and recovery codes.
- **Deactivate** a leaver the same day (sessions end on their next request). History keeps their name. You cannot
  deactivate yourself, and the last active administrator can never be demoted or deactivated. Keep **at least two
  administrators**.
- Administrators must use **two-step sign-in** and cannot turn it off. Keep the recovery codes safe.
- Role changes apply on the user's next request. Give each person the least role that lets them work: cashiers get
  CASHIER, shop managers SALES, the bookkeeper FINANCE.
- **Sign-in activity** shows failed and locked sign-ins. Five failures to one account in 15 minutes lock it for 15
  minutes. It unlocks by itself.

**Settings the administrator owns**

- **Organization**: company details, logo and accent colour.
- **Approval policies**: which documents need a second person, above what value, and which roles approve. The creator
  can never approve, administrators included.
- **Site access**: which warehouses and sites each user can reach.
- **Imports** (CSV, up to 2,000 rows and 2 MB a file): items, then customers and suppliers, then opening stock. Each file
  validates first and shows every row error, nothing is saved until you choose **Import**. The same file content cannot be
  imported twice.
- **Registers**: assign cashiers and warehouses, payment methods and receipt width in **Point of sale, Registers &
  payment methods** (with the shop manager).
- **Accounting periods**: close in date order, reopen the latest with a reason.
- **Licence** and **Subscription**: if a licence ends, the workspace becomes read-only. Nothing is deleted. Install the
  renewed licence file under **Administration, Licence**.
- **Audit trail**: every change with person, time and values before and after. Filter, then **Export CSV** (each export is
  itself audited).

**Backups** (**Administration, Backups**): every week, check the last backup and the last restore drill. Ask DexLanka or
your IT person to run a drill at least every quarter. Keep the offsite copy and the two copies of the private key and passphrase
(Runbook 6).

**Staff changes checklist**: new starter: add user, role, register assignment, train from the role guide. Leaver: deactivate
the same day and check their open shift (deactivating a manager also ends their approvals).

**When to call DexLanka**: you cannot sign in as any administrator, a restore is needed, the app is unavailable, data looks
wrong and a reversal cannot fix it, or you suspect a security problem. Give the workspace name, the time, the error
reference and the severity you suggest.
