# Runbooks (MB-32a)

Step-by-step procedures for the incidents a shop is most likely to meet. Each one names the screen, the role that can
do it and what the app does today. Menu names were checked against the code on 18 December 2026 (version after V101).
Anything not built yet is marked **planned (MB-xx)**.

Roles used here: **cashier** (CASHIER), **shop manager** (SALES; the app calls this a "POS manager"), **accountant**
(FINANCE), **administrator** (ADMIN, who can do everything a manager can). See [Role guides](ROLE_GUIDES.md). Severity
words (S1 to S4) are explained in the [support model](SUPPORT_MODEL.md).

Golden rules for every incident:

1. A posted sale, receipt, invoice or journal is **never edited or deleted**. It is corrected by a new entry that
   reverses it (Runbook 7).
2. Do not repeat a sale because a screen was slow or a printer jammed. Look in **Receipts** first.
3. Write down the time, register, user and the exact message, including any `(reference 1a2b3c4d)` at the end of an
   error, before you start fixing.
4. Never share passwords, activation links, recovery codes or backup passphrases in a chat, e-mail or ticket.

---

## 1. Till offline or printer failure

**Who:** cashier first, then shop manager. **Severity:** S2 if every till is down, S3 for one printer.

### 1a. The till says "Offline"

What the app does: the till **never completes a sale offline**. The server is the only place stock, receipt numbers and
the ledger move. The cart stays safe on the device, and the toolbar shows **Offline**. The notice reads *Offline. Your
cart is saved on this device. Reconnect to take payment.* In the payment dialog the sale cannot be completed until the
network is back. Lowering a quantity also needs a connection, because every reduction is logged as a void.
Offline selling is **planned (MB-29)**.

1. Do not close the browser tab and do not clear browser data on that device. The cart is kept in that browser.
2. Check the cause in this order: the shop network (router, cable or Wi-Fi), the browser's connection, then the
   server. If other devices work, the problem is that device's network.
3. Once the toolbar shows **Online**, continue the sale. If you had already pressed pay when the connection dropped, the
   till shows **Payment awaiting confirmation** with the amount and a **Check payment** button. Press it. The server
   either completes the sale once or returns the receipt it had already made. It can never charge twice.
4. If the customer cannot wait, the manager decides: let the customer leave their items and come back, or use the shop's
   paper downtime procedure (a numbered paper note of items and payment, entered as a normal sale after recovery).
   The ERP has no way to back-date such a sale to the paper time. Mention the paper note number in the receipt
   reference field if your register has one.
5. If the whole shop network or server is down, treat it as S1 and go to the [support model](SUPPORT_MODEL.md).
   Administrators of a self-hosted server check the API health at `/api/health` and the service logs (see Operations).

Do not: reopen the register in another browser to ring the same sale again until **Receipts** has been checked.

### 1b. The receipt printer fails

The sale is already posted when the receipt prints. A printer fault never means the sale failed.

1. If payment awaits confirmation, choose **Check payment** first. On an open shift look for **Sale saved · receipt
   not printed** and choose **Resolve receipt**. The same cashier can reopen the till to recover it after a reload.
2. Choose **Print receipt** or **Retry print**, then choose **It printed** once the paper is in hand. A second attempt
   shows **REPRINT** and the attempt number. For a counted shift, find the sale under **Receipts** and print a **COPY**.
3. If the printer itself is at fault: check paper, cover, power and cable or Bluetooth pairing. In the browser print
   dialog check that the correct printer and paper size (58 mm or 80 mm) are selected.
4. A manager can run **Point of sale, Registers & payments, Test receipt printer** to check the roll size and the
   layout after fixing the printer.
5. If the customer leaves or the printer cannot be fixed immediately, choose **No receipt** before taking the next
   payment. Enter a reason if a print was attempted. A copy remains available from **Receipts**.
6. A cash drawer wired through the printer opens only when the printer is working. Use the drawer's spare key, or a
   manager-approved no-sale recorded under **My shift, Drawer activity** (the register asks for a supervisor PIN
   unless **No-sale needs approval** is off).

Record each device's model, driver and operating system on the client's setup sheet for hardware commissioning
(MB-10d).

---

## 2. Shift left open past midnight (V101 recovery)

**Who:** a shop manager or administrator who is **not** the shift's cashier. **Severity:** S3 (S2 if the shop opens soon
and no other manager is available).

What the app does: a shift becomes stale at **00:00 Asia/Colombo**. From then on the cashier can neither sell nor close
it. The till shows **Earlier-day shift** and the register cannot open a new shift until the old one is recovered. Every
selling action on it (sale, return, park, void, pickup booking, drawer cash) is refused with a "recovery required"
message. If the cashier had pressed pay at midnight, the payment is **not recorded**: the till keeps the payment
awaiting confirmation and the cart on the device. Management views (Sessions, Pickup monitor, reports) keep working.

A shift's own cashier can never recover it, and a manager can never recover or review a shift of their own.

1. The cashier (or anyone) opens the register and sees **Earlier-day shift**: *Ask a POS manager to recover ...*.
   The cashier does nothing else on that shift.
2. A different manager signs in. On the register screen the notice shows a **Recover shift** link. (Or go to
   **Point of sale, Sessions**, choose the filter **Open from an earlier day**, and open the shift.) A count on the
   Sessions menu entry shows shifts needing attention.
3. In the shift detail choose **Recover shift**. The dialog is **Recover earlier-day shift**.
4. Count the drawer and enter the counted amount for every payment method that is counted (cash, card, bank). The
   expected amounts are hidden until you submit, so the count stays blind.
5. Enter the **reason** the shift stayed open (5 to 400 characters, for example "Cashier left at 22:30 without closing,
   drawer counted by manager"). Choose **Submit count**.
6. Two outcomes:
   - **Closed**: the shift is closed. It keeps its original cashier and business date. The closing journal posts on
     the **current open accounting date**. Its Z report shows the counts and the reason.
   - **Recovery awaiting review**: the register requires a second person, or the difference is above the register's
     threshold. The register stays unavailable. A third person (not the original cashier, and where a second person is
     required not the manager who counted) opens **Sessions, Needs review**, opens the shift, chooses **Review count**,
     adds a note (and a new amount if the drawer was recounted) and approves. Approving closes the shift.
7. The register is free again. The next cashier chooses **Open session**, enters the opening float, and the new shift
   shows the previous shift's number as **Previous cashier shift** (the handover link).
8. The cashier whose payment was "awaiting confirmation" at midnight: first check **Receipts**. If no receipt exists
   for that customer, the sale did not happen: ring it again in the new shift. If one exists, do nothing.

If the recovery cannot complete:

- *The accounting period is closed*: the closing journal needs an open posting date. The accountant checks
  **Accounting, Periods** (Runbook 5). Nothing is half posted. Try again once a period is open.
- *"Another manager must recover your own shift"*: you are the shift's owner. Ask a different manager.
- *The recovering manager is outside the register's warehouse scope*: ask a manager or administrator with access.

Tell the accountant about the recovery. A shortage or excess appears in the shift review and posts to cash over/short.

---

## 3. Card terminal mismatch

**Who:** cashier to shop manager to accountant. **Severity:** S3 (S2 if many sales are affected).

What the app does: there is **no integration** with the card terminal. The cashier uses the card machine first, then ticks
**Terminal approved [amount]** in the payment dialog and types the reference and approval code where the method needs
them. The ERP records what the cashier confirmed. In the demo workspace **Approve on demo terminal** records a simulated
approval. A card payment state machine with unknown and declined outcomes is **planned (MB-27d)**.

Match these cases:

| Case | What to do |
|---|---|
| Terminal **declined**, nothing ticked | Nothing posted. Offer another method |
| Terminal **approved**, till shows the sale completed and the receipt exists | Normal. Keep the slip |
| Terminal **approved and charged**, but the till has **no receipt** (network dropped, tab closed) | Check **Receipts** and **Check payment** (Runbook 1a). If still no receipt, the sale was not recorded. Ring the sale again and enter the **same reference and approval code** from the terminal slip. Do not charge the card again. Tell the manager |
| Till shows the sale paid by card but the terminal shows **declined or not charged** | The ERP has recorded a card sale that money never backed. The manager asks for another payment from the customer. If the customer has left, the manager voids or returns the sale (below) and tells the accountant |
| The **amount** differs (the terminal charged more or less than the till) | Do not fix it by editing. The manager voids the receipt (same shift) or does a return (a later day), then rings the sale again at the right amount and payment |
| Terminal **refund** done on the machine but not in the ERP | Record the matching return in **Returns**, choosing the original receipt and the card refund |
| End of day: provider settlement total differs from the card total on the Z report | The accountant finds the difference by comparing the provider's settlement report with **Sessions, shift Z report, card** per register and day. Typical causes: a sale entered but declined, a refund on the machine only, provider fees. A fee or timing difference is cleared with a **manual journal** (Accounting, Journals, needs independent approval); a wrong sale is corrected as in Runbook 7 |

Void a receipt in the same shift: **Returns**, find the receipt, choose **Void receipt**, then **Request manager approval**
(the manager enters a supervisor PIN) and give a reason (3 to 200 characters). A void reverses the whole receipt and
refunds the original payment methods. A receipt from an earlier shift cannot be voided: use a return instead.

Cash refunds are limited to the cash that receipt actually kept. Refunding more cash than that (for example for a card
sale) needs a manager's approval of the tender change.

Duplicate references: a **bank transfer or QR** payment reference can pay only one receipt per account (V98). A card
reference is not checked for duplicates, so check the terminal slip carefully. If a bank reference was typed wrongly,
correct it by voiding or returning the sale: a post-void frees the reference for the corrected sale.

---

## 4. Failed sign-in, lockout, activation links and supervisor PIN lockout

**Who:** administrator (client), then DexLanka. **Severity:** S2 if the only administrator is locked out, otherwise S3.

### 4a. A user cannot sign in

1. Ask the exact message. Check the email address and that Caps Lock is off. Passwords are 16 to 128 characters.
2. **Five wrong sign-ins to one account within 15 minutes lock that account for 15 minutes.** It unlocks by itself, an
   API restart does not unlock it, and the lock applies from any computer. Wait 15 minutes.
3. The administrator opens **Administration, Sign-in activity** to see successful sign-ins, wrong passwords, wrong
   two-step codes, lockouts and refused attempts, with time, account and client address. Many attempts from an
   unknown address may be an attack: tell DexLanka (S1 if the account is administrator-level).
4. If the user forgot the password: **Administration, Users**, open the user, **Reset password**. A one-time temporary
   password is shown **once**; give it through the approved private channel. The user's open sessions end at once and
   they must choose their own password at the next sign-in. A repeated reset shows nothing: reset again.
5. Lock lifting early is not a screen today. DexLanka, with database access, can delete the account's row in
   `sign_in_lockouts` and records it in the audit. This needs the client's request and a note of who asked.

### 4b. Lost phone or authenticator (two-step sign-in)

Users with two-step sign-in use the 6-digit code or one of ten single-use recovery codes. Five wrong codes in 15 minutes
stop further attempts. If the phone and the recovery codes are lost, an administrator opens the user and chooses
**Reset two-step sign-in**. The user's sessions end and they set it up again. An administrator must have it on and
cannot turn it off. Keep a **second administrator** so that one can reset the other. If every administrator is locked
out, there is no back door: DexLanka restores from backup or changes the account in the database under change control
(Operations, Users and passwords).

### 4c. Activation link problems (new workspace administrator)

A provisioned workspace's first administrator receives a **single-use activation link**. The link works once and
expires after **24 hours**. The token follows the `#` in the address, so it never reaches server logs.

| Problem | Fix (done by DexLanka's platform operator in the operator console, under **Workspaces**) |
|---|---|
| Link expired, already used, lost, or may have reached the wrong person | Open the workspace and choose **Issue new activation link**, give a reason. The earlier link stops working at once. Send the new link through a separate private channel |
| The administrator already set a password | The console can no longer issue a link. Another workspace administrator resets the password (4a) |
| Workspace was suspended | Suspending revokes open links. After reactivation, issue a new link |
| "Too many attempts" while opening a link | Ten invalid links from one address within 15 minutes block that address for up to 15 minutes. A valid link still works. Wait, then retry |
| The administrator chose a long passphrase and it is refused | The limit is 72 bytes, and accented or non-Latin letters use more than one byte each. Choose a shorter phrase |

E-mail delivery of the link straight to the administrator is **planned (MB-20a)**. Today the operator hands it over.

### 4d. Supervisor PIN lockout at the till

Five wrong PINs for one manager from one till user within 15 minutes stop that user's requests to that manager. Twenty
wrong PINs for one manager from anyone stop all approvals by that manager (15-minute sliding window). Other managers
still work. A manager who signs in and **sets a new PIN** clears their own count. An administrator can also clear it with
`POST /api/pos/approvers/{userId}/unlock` (no screen yet, so DexLanka or an administrator with API access does it).
**Administration, Sign-in activity** shows *Supervisor PIN refused* and *Supervisor PIN locked*. A workspace upgraded to
V99 needs at least one active manager with a supervisor PIN, or **No-sale needs approval** switched off, otherwise
cashiers cannot open the drawer without a sale.

---

## 5. Period close blocked

**Who:** accountant (FINANCE) or administrator. **Severity:** S2 at month end, otherwise S3.

Menus: **Accounting, Period close** (the checklist) and **Administration, Accounting periods** (close and reopen).

1. Open **Accounting, Period close** and choose the period end. The page lists checks as passed, warnings and
   **blocking**. A blocking check stops the close, and the page shows **Close unavailable** with the failing checks.
2. Fix the cause where it lives. The checklist covers: the period can be closed (date order), the trial balance
   balances, receivables, payables and stock valuation reconcile to the ledger, **pending documents** (for example a
   manual journal awaiting approval: **Accounting, Journals, Awaiting approval**), open items (deliveries not yet
   invoiced, goods received not invoiced, unapplied customer and supplier advances) and accounts flagged to review.
   Each failing check shows its own detail text and whether it is blocking or only a warning. Also review the period's POS shifts (**Point of sale, Sessions, Needs review** and
   **Open from an earlier day**, Runbook 2) before closing.
3. Periods close **in date order**, and only after their end date has passed. Closing a period ending today stops every
   posting for the rest of the day.
4. If a blocking check cannot be fixed in time, an accountant uses **Request override** (reason 10 to 400 characters). A
   **different** finance user or administrator must **Approve override** before the period can close. Both are audited.
   Use this rarely: it is a sign-off that the failing checks are understood.
5. To post into a period that was closed too early: **Administration, Accounting periods**, **Reopen**. Only the most
   recently closed period can be reopened, with a reason that is kept in the audit trail. Prefer posting the correction
   dated in the next open period (Runbook 7) when the closed period was already reported.
6. A shift recovery needs an open posting date. If it fails with a closed period message, check this page first.

---

## 6. Backup and restore drill

**Who:** DexLanka (managed hosting) or the client's IT person with DexLanka's guidance; the client administrator watches
the status. **Severity:** a failed backup is S2, an overdue drill is S3.

### 6a. Check that backups run (weekly, administrator)

1. Open **Administration, Backups**. It shows the last backup, the last restore drill and warnings such as *No successful
   backup in the last 48 hours* and the 90-day drill warning.
2. On the Windows server the check can be scripted: `ServerTool check-backups` returns exit 0 when both a backup and a
   drill are current. Reason codes: `BACKUP_OVERDUE`, `BACKUP_FAILED`, `DRILL_OVERDUE`, `DRILL_FAILED`,
   `STATUS_MISSING`, `STATUS_UNREADABLE`, `STATUS_INVALID` (Operations, "Backup and restore-drill monitoring").
3. Make sure someone copies the `backups\` folder (encrypted files and manifests) to offsite storage that the server
   cannot overwrite. Offsite copies belong to the client.
4. Check that the **backup private key** exists on two USB drives in two locked places and that the passphrase is kept
   separately. Without both, no backup can be read.

### 6b. Restore drill (at least quarterly)

Safe at any time: the live database is not touched. On the Windows server, from the owner's side with the private key:

1. Run `Restore-ErpDatabase.ps1 -Drill -PrivateKeyFile <USB>\dexlanka-backup-<key id>.private.json` (the passphrase is
   asked for). It checks the checksum, decrypts straight into a new database, applies grants, validates the schema
   history, compares **row counts of every table** with the backup, runs the consistency checks (every journal entry
   balances, every stock balance equals its ledger, an active administrator in every company) and starts the API on
   port 18080 to check `/api/health`.
2. Read the report in `drills\drill-<time>\drill-report.md`. It records the **recovery point** (age of the data) and the
   **recovery time**. A passed drill is recorded and clears the warning in **Administration, Backups**.
3. Record the numbers. The 3 December 2026 drill on demonstration data (24 MB) gave a recovery point of 28 seconds and
   a recovery time of 15 seconds. Repeat on the client's own data and hardware before agreeing any promise.
4. The Docker or Linux candidate uses `scripts/restore-recovery.sh`. It restores into a **new**
   `dexlanka_recovery_<timestamp>` database and never overwrites the live one. It has **not been drilled**.

### 6c. A real recovery

Declare S1. The restore is performed by DexLanka with the client's approval: a restore with `-ReplaceLive` first takes a
`pre-restore` backup of the live database, restores and checks the copy, then swaps it in and keeps the replaced database
until an administrator drops it. After it: sign in, check that each register's open shift is as expected, run the
POS and accounting reports for the day, and list the sales made since the backup so they can be entered again. Point-in-time
recovery is **planned (MB-31a)**: today the data loss can be up to the age of the last backup (about 24 hours).

Restoring on new hardware also needs the old two-step sign-in encryption key in `keys\api\`, or every authenticator
must be reset.

---

## 7. Wrong posting: correct by reversal, never by editing

**Who:** accountant, administrator, and shop manager for tills. **Severity:** S3 unless the amount is material.

A posted entry is immutable (database triggers refuse changes to the ledger and the document snapshots). To correct,
post an opposite entry, then the right one. The original and the correction both stay visible in the audit trail.

| What is wrong | How to correct it |
|---|---|
| A POS sale, same shift | **Returns**, find the receipt, **Void receipt**, manager PIN approval, reason. Then ring the sale again correctly |
| A POS sale from an earlier shift | **Returns** with the receipt number (refund or exchange) and ring the correct sale. A post-void works only in the shift that sold it |
| A customer invoice | Issue a **credit note** from the invoice (Receivables), then a new invoice if needed |
| A customer receipt (payment) | **Reverse receipt** in the receipt's drawer. It reopens the invoices it paid. A receipt with a refund standing cannot be reversed until the refund is dealt with |
| A supplier invoice or payment | A supplier **debit note** or **reverse** the payment in Payables, as the document allows |
| A manual journal | **Accounting, Journals**, open the posted entry, **Reverse entry**, give a reason. It posts the same lines with debit and credit swapped, dated in an open period on or after the original, and marks the journal reversed. One reversal per entry |
| An entry made by a document (a sale, receipt, stock movement) | It cannot be reversed from the journal list. The entry dialog says *This entry belongs to ... Reverse or correct it through that document*, so the document, the stock and the ledger stay in step |
| An error in a closed period | Post the correction dated in the next open period, or if the period was not yet reported reopen the latest closed period (Runbook 5), correct, and close it again |
| A wrong opening stock import | The same file cannot be imported twice. Correct with a stock adjustment (needs independent approval per the approval policy) and a corrected import file with different content |

Never edit a posted record in the database to "fix" it, and never repair a failed migration by editing posted data
(Operations, "Updates and failure handling"). If a defect in the app produced bad postings, raise it as S2 or S1 so that
engineering can plan the repair as a reviewed change.

---

## 8. Demo reset

**Who:** DexLanka or the person running the demonstration. Never on a customer workspace.

There are two kinds of demo:

- **Local demo** (`npm start`, the `demo` profile, an embedded database under `.local/postgres`, loopback only). Records
  survive restarts. For a fresh demonstration, stop both processes and move `.local/postgres` to another directory, then
  start again. Never use this against operational customer data. A reset is the only way to clear the sample data
  (including the demo's known negative cash on hand from the old seed, which a fresh seed no longer has).
- **Hosted public demo** (separate DNS name and database from the private service). It starts with fresh sample records,
  accepts only read-only requests from sample personas, refuses password sign-in and privileged personas, and refuses to
  start against a database that holds private tenants or platform operator accounts. To refresh it, redeploy or recreate
  the demo service and its volume only (the demo has its own database volume and its own `demo_database_*_password` secret files). Never
  touch the private service's volume. There is no in-app "reset demo" button; one is not planned.

Before a demonstration: check the persona switch (avatar menu), open a shift on the demo register, make sure the demo
terminal button (**Approve on demo terminal**) is visible, and confirm you are on the demo address, not a client's.
