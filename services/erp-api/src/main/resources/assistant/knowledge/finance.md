---
id: finance.customer-invoice
title: Create and post a customer invoice
module: FINANCE
page: /receivables
roles: ADMIN, FINANCE, SALES
keywords: customer invoice, sales invoice, create invoice, bill customer, invoice deliveries, tax invoice, raise invoice
---
Customer invoices are built from a customer's delivered, not yet invoiced delivery lines, plus any extra charges such as freight. Sales users prepare drafts; finance posts them.

1. Open Receivables and stay on the Invoices tab.
2. Choose New invoice and pick the Customer.
3. Under Delivered, not yet invoiced, tick the deliveries to bill and adjust the Invoice price if needed.
4. Add Charges (description, quantity, price, income account, tax code) if needed.
5. Set the Invoice date, Due date and Customer reference, check Tax and totals, then choose Save draft.
6. Finance opens the draft and chooses Post invoice.

Tax is worked out on the invoice date. Use Print / Save PDF in the invoice drawer to print it. A draft can be cancelled with Cancel draft.

---
id: finance.customer-invoice-statuses
title: What customer invoice statuses mean
module: FINANCE
page: /receivables
roles: ADMIN, FINANCE, SALES
keywords: invoice status, unpaid invoice, overdue invoice, partly paid, paid invoice, credited invoice, open invoices
---
The Invoices tab filters invoices with Open, Overdue, Drafts, Paid, Cancelled and All. The summary strip shows the overdue and open amounts and how many deliveries are ready to invoice.

Statuses:
- DRAFT: being prepared; editable and not yet posted.
- POSTED: posted to receivables and unchanged since; nothing received yet.
- PARTLY_PAID: some of the amount has been received or credited.
- PAID: fully settled.
- CREDITED: settled by credit notes.
- CANCELLED: a draft cancelled with a reason; nothing was posted.

A posted invoice cannot be edited. Correct it with a credit note or a write-off.

---
id: finance.cancel-customer-invoice
title: Cancel or correct a customer invoice
module: FINANCE
page: /receivables
roles: ADMIN, FINANCE, SALES
keywords: cancel invoice, cancel draft invoice, delete invoice, void invoice, wrong invoice, correct posted invoice
---
An invoice is never deleted. A draft can be cancelled; a posted invoice cannot be changed, so finance corrects it with a credit note or a write-off.

1. Open Receivables and select the invoice on the Invoices tab.
2. For a draft, choose Cancel draft, enter a reason and confirm. Its delivery lines can then be billed again.
3. For a posted invoice with an open amount, a finance user chooses Credit note to reduce it, or Write off for an amount that cannot be collected.

A cancelled draft stays on record with its reason.

---
id: finance.customer-receipt
title: Record a customer receipt (payment received)
module: FINANCE
page: /receivables?tab=receipts
roles: ADMIN, FINANCE
keywords: customer payment, receipt, record receipt, money received, cheque received, collection, payment from customer
---
A customer receipt is posted when recorded. You allocate it to open invoices; whatever is left is kept as the customer's advance.

1. Open Receivables and choose the Receipts tab.
2. Choose Record receipt and pick the Customer.
3. Enter the Receipt date, Amount received, Method (Bank transfer, Cheque, Cash, Card or Other), Received into and Reference.
4. Under Allocation, enter amounts against open invoices, or choose Oldest first.
5. Choose Post receipt.

To use an advance later, open the receipt and choose Apply advance. For a bounced cheque or recalled transfer, choose Reverse receipt: the money goes back and every invoice it paid opens again.

---
id: finance.customer-credit-note
title: Issue a credit note to a customer
module: FINANCE
page: /receivables?tab=credit-notes
roles: ADMIN, FINANCE
keywords: credit note, CN, sales credit, price allowance, discount after invoice, reduce invoice, credit customer
---
A credit note reduces a posted invoice's open amount. It is posted when issued and can never be more than the open amount.

1. Open Receivables and open the posted invoice from the Invoices tab.
2. Choose Credit note.
3. Enter the Credit (net) per invoice line, up to what is Left to credit.
4. Enter the Credit note date and the Reason.
5. Choose Post credit note.

The Credit notes tab lists them with the filters All, Allowances and Returns. Returns are credit notes linked to a customer return posted after the invoice. Tax is credited at the invoice's codes and rates.

---
id: finance.customer-balances-ageing
title: See customer balances, ageing and statements
module: FINANCE
page: /receivables?tab=balances
roles: ADMIN, FINANCE, SALES
keywords: debtors, ageing, aging report, customer balance, outstanding, customer statement, statement of account, receivables ageing
---
Customer balances shows what each customer owes as of a date, split by days past due, with unapplied advances and the value delivered but not yet invoiced.

1. Open Receivables and choose Customer balances.
2. Set the as-of date if you need an earlier date.
3. Select a customer to open their statement.
4. In the statement, set From and To, then choose Print or CSV.

Ageing buckets are Current, 1–30 days, 31–60 days, 61–90 days and Over 90 days. The statement lists posted invoices, credit notes and payments with a running balance, the ageing and a reconciliation to the ledger.

---
id: finance.customer-refund
title: Refund a customer advance
module: FINANCE
page: /receivables?tab=refunds
roles: ADMIN, FINANCE
keywords: customer refund, refund advance, pay back customer, overpayment refund, return money to customer, refund
---
A refund pays back part or all of a customer's unused advance (an unallocated receipt). It is posted when recorded.

1. Open Receivables and open the receipt that holds the advance (or the customer's statement).
2. Choose Refund advance.
3. Check From the advance of, then enter the Refund date, Amount refunded, Method, Paid from and Reference.
4. Choose Record refund.

The Refunds tab lists refunds with All, Posted and Reversed. Refunds and write-offs are visible to finance users and administrators only.

---
id: finance.customer-write-off
title: Write off a customer invoice (bad debt)
module: FINANCE
page: /receivables?tab=write-offs
roles: ADMIN, FINANCE
keywords: write off, bad debt, irrecoverable, small balance, write-off invoice, uncollectible, debt write off
---
A write-off clears what cannot be collected on an open invoice. It posts bad-debt expense against receivables and does not reverse the invoice's output tax.

1. Open the posted invoice and choose Write off.
2. Enter the Write-off date, Amount written off and Reason.
3. Choose Write off, or Submit for approval when the write-off policy needs a second person.
4. For many small remainders, use Small balances on the Write-offs tab, then Find invoices.

Statuses:
- DRAFT: saved, not submitted.
- SUBMITTED: awaiting approval; the approver chooses Approve & post.
- POSTED: posted.
- REVERSED: reversed because the debt was recovered or written off by mistake.
- CANCELLED: cancelled; nothing was posted.

Nobody approves a write-off they created, edited or submitted.

---
id: finance.collections-dunning
title: Send dunning letters and manage collections
module: FINANCE
page: /receivables?tab=collections
roles: ADMIN, FINANCE
keywords: dunning, reminder letter, overdue reminder, collections, chase payment, credit hold, payment reminder, dispute
---
Collections proposes reminder letters for overdue customers by dunning level. No interest or fees are charged and nothing is emailed; you print the letters or open an email draft.

1. Open Receivables and choose Collections.
2. Set the letter levels once with Dunning levels (name, days overdue, minimum overdue, subject and letter).
3. In Due now, pick the as-of date, select customers and choose Issue letters.
4. Open the run under Runs to Print all letters, Print letter, Email draft or Copy text.

Credit holds lists customers placed on hold by a hold level; a credit hold is a warning on sales orders, never a block. Use Blocks & disputes to Block a customer or Open a dispute, which leaves them out of runs.

---
id: finance.supplier-invoice
title: Record a supplier invoice in Payables
module: FINANCE
page: /payables
roles: ADMIN, FINANCE
keywords: supplier invoice, purchase invoice, vendor bill, expense invoice, utility bill, record bill, creditor invoice
---
Payables holds two kinds of supplier invoice: invoices matched to a purchase order, and expense invoices for services and costs without an order.

1. Open Payables and stay on Supplier invoices.
2. For goods on a purchase order, choose Match order invoice, enter the billed quantities and prices of released receipts and choose Match & post invoice.
3. For services or utilities, choose Expense invoice, enter the amounts excluding tax and choose Post invoice.

The due date follows the supplier's payment days. Filter the list with Open, Due in 7 days, Overdue, Paid and All. An invoice shows Open, Part paid, Paid or Overdue.

---
id: finance.supplier-payment
title: Pay a supplier
module: FINANCE
page: /payables?tab=payments
roles: ADMIN, FINANCE
keywords: supplier payment, pay supplier, vendor payment, creditor payment, cheque payment, bank transfer, settle invoice
---
A supplier payment is paid from a bank or cash account and posts once it is approved under the payment policy. Any amount not allocated to invoices becomes a supplier advance.

1. Open Payables and choose Payments, then New payment (or Pay on a supplier invoice).
2. Choose the Supplier, Payment date, Amount (LKR), Method and Paid from.
3. Enter Pay now against each open invoice.
4. Choose Save & submit (or Save draft).
5. A second authorized person opens it and chooses Approve & post.

Statuses: DRAFT, SUBMITTED (awaiting approval), POSTED, REVERSED and CANCELLED. Use Reverse on a posted payment for a returned or void cheque; the invoices it settled open again.

---
id: finance.payment-run
title: Run a supplier payment run
module: FINANCE
page: /payables?tab=runs
roles: ADMIN, FINANCE
keywords: payment run, batch payment, pay due invoices, bulk payment, weekly payments, payment proposal
---
A payment run picks the supplier invoices that fall due and creates one draft payment per supplier. Each payment is then submitted and approved on its own.

1. Open Payables and choose Payment runs.
2. Choose New payment run.
3. Set Invoices due by, the Payment date, Method and Paid from.
4. Review the invoices and amounts proposed for each supplier.
5. Choose Create draft payments.

Open the run to see its payments, or download it with CSV. Submit and approve each draft payment from the Payments tab.

---
id: finance.supplier-debit-note
title: Record a supplier debit note
module: FINANCE
page: /payables?tab=debit-notes
roles: ADMIN, FINANCE
keywords: debit note, supplier credit, price allowance, supplier discount, reduce supplier invoice, DN
---
A debit note reduces what you owe a supplier. Price allowances are entered on a supplier invoice; returns to suppliers create Goods returned debit notes.

1. Open Payables and open the supplier invoice.
2. Choose Debit note.
3. Enter the Allowance (net of tax), Debit note date and Reason.
4. Choose Post debit note.

The Debit notes tab lists every debit note with its kind, Price allowance or Goods returned. Choose Apply on an open debit note to set it against the supplier's invoices.

---
id: finance.supplier-refund-write-off
title: Supplier refunds received and payables write-offs
module: FINANCE
page: /payables?tab=write-offs
roles: ADMIN, FINANCE
keywords: supplier refund, refund received, write off supplier balance, small remainder, unused advance, payables write-off
---
When a supplier pays back an advance or the rest of a debit note, record it with Refund received on the payment or debit note. Small open remainders on supplier invoices, or unused advances, can be written off.

1. For a refund, open the payment and choose Refund received; it is listed under the Refunds tab.
2. For one invoice, open it and choose Write off.
3. For many small remainders, open Write-offs and choose Write off small remainders.

Write-offs follow the supplier write-off approval policy: DRAFT, SUBMITTED (awaiting approval), POSTED, REVERSED or CANCELLED. Input tax is not changed.

---
id: finance.payables-ageing
title: See what you owe suppliers (payables ageing)
module: FINANCE
page: /payables?tab=balances
roles: ADMIN, FINANCE, PLANNER, WAREHOUSE
keywords: creditors, payables ageing, supplier balance, what we owe, supplier statement, accounts payable report, aging
---
Balances & ageing shows each supplier's open balance by days past due, their open credits (debit notes and advances) and goods received but not yet invoiced.

1. Open Payables and choose Balances & ageing.
2. Set the as-of date if needed; use CSV to download.
3. Select a supplier to see what is open and every movement of their account for a period.

The summary strip shows payments awaiting approval, the amount due in the next 7 days and overdue invoices. Planners and warehouse users can read Payables; only finance users and administrators post.

---
id: finance.chart-of-accounts
title: Manage the chart of accounts
module: FINANCE
page: /accounting
roles: ADMIN, FINANCE
keywords: chart of accounts, COA, ledger account, GL account, new account, account codes, nominal ledger
---
The Chart of accounts tab lists every ledger account with its type, status and balance. Select an account to open its ledger.

1. Open Accounting; Chart of accounts is the first tab.
2. Choose New account.
3. Enter the Code, Name and Type, and optionally a Parent header account.
4. Tick Header account for a grouping account that takes no postings, or Contra account for a reversed normal balance.
5. Add a Description and save.

Types are Asset, Liability, Equity, Income and Expense. Assets and expenses are debit accounts; liabilities, equity and income are credit accounts. Use Needs review to see accounts flagged for checking.

---
id: finance.manual-journal
title: Post a manual journal
module: FINANCE
page: /accounting?tab=journals
roles: ADMIN, FINANCE
keywords: journal entry, manual journal, JV, journal voucher, adjusting entry, accrual, GL entry
---
A manual journal posts one balanced entry on its posting date once it is approved. Amounts are in LKR to the cent.

1. Open Accounting and choose Journals.
2. Choose New journal.
3. Enter the Posting date and Narration.
4. Add lines with Account, Debit, Credit and Memo; use Add line, and the difference button to balance.
5. Choose Save & submit (or Save draft).
6. If the approval policy needs it, another person opens it and chooses Approve & post.

Statuses: DRAFT, SUBMITTED (Awaiting approval), POSTED, REVERSED and CANCELLED. Nobody approves a journal they created, edited or submitted.

---
id: finance.reverse-journal
title: Reverse, cancel or return a manual journal
module: FINANCE
page: /accounting?tab=journals
roles: ADMIN, FINANCE
keywords: reverse journal, reversal, undo journal, cancel journal, correct entry, return to draft
---
A posted journal is corrected by reversing it; a journal not yet posted can be cancelled or returned to draft.

1. Open Accounting, choose Journals and select the journal.
2. For a posted journal, choose Reverse, enter the Reversal posting date and a reason. The entry is posted again with debit and credit swapped.
3. For a submitted journal, choose Return to draft so it can be edited and submitted again.
4. To drop an unposted journal, choose Cancel journal with a reason.

A journal is reversed only once. A cancelled journal stays on record.

---
id: finance.trial-balance
title: View the trial balance and account ledgers
module: FINANCE
page: /accounting?tab=trial-balance
roles: ADMIN, FINANCE
keywords: trial balance, TB, account balances, general ledger, GL, ledger report, account ledger
---
The trial balance lists every account with activity, with opening, period and closing debits and credits.

1. Open Accounting and choose Trial balance.
2. Set As of, or switch to a period and set From and To; tick Include accounts without activity if needed.
3. Select an account to open its ledger, then a line to open the journal behind it.
4. Choose CSV to download.

The Export button in the page heading downloads the trial balance as of today.

---
id: finance.financial-statements
title: View the profit and loss statement and balance sheet
module: FINANCE
page: /accounting?tab=profit-and-loss
roles: ADMIN, FINANCE
keywords: profit and loss, P&L, income statement, balance sheet, financial statements, net profit, financial reports
---
Accounting has a Profit & loss tab for a date range and a Balance sheet tab as of a date, both built from every posting.

1. Open Accounting and choose Profit & loss or Balance sheet.
2. For Profit & loss set From and To; for Balance sheet set As of.
3. Optionally choose Compare to show a second period or date.
4. Select a line to open the account ledger.
5. Choose Print or CSV.

Annual statements for a fiscal year are under Year-end, Annual statements.

---
id: finance.cash-book
title: View the cash book
module: FINANCE
page: /accounting?tab=cash-book
roles: ADMIN, FINANCE
keywords: cash book, bank book, cash movements, petty cash, bank account transactions, cash balance
---
The Cash book shows the receipts and payments of one bank or cash account for a date range, with a running balance.

1. Open Accounting and choose Cash book.
2. Choose an account, then set From and To.
3. Read the Opening balance, Debits, Credits and Closing balance.
4. Select a document to open its journal.

---
id: finance.close-period
title: Close an accounting period
module: FINANCE
page: /accounting?tab=periods
roles: ADMIN, FINANCE
keywords: close period, month end, month-end close, lock period, accounting period, reopen period, close month
---
Closing a period stops anything being posted on or before its end date. Each period starts the day after the previous one ends.

1. Open Accounting and choose Periods.
2. Under Close a period, enter the Period end date.
3. Choose Close period.

To correct something, choose Reopen on the latest closed period and give a reason (only the latest closed period can be reopened), post the correction, then close it again. If the closed period covers today, all postings are blocked until it is reopened. For a checklist with sign-offs before closing, use the Period close tab.

---
id: finance.period-close-checklist
title: Use the period close checklist
module: FINANCE
page: /accounting?tab=period-close
roles: ADMIN, FINANCE
keywords: period close checklist, month end checklist, close tasks, sign off, close override, closing checks
---
Period close runs checks and sign-off tasks for a period before you close it.

1. Open Accounting and choose Period close.
2. Pick the Period end.
3. Review Checks; each is OK, WARNING or BLOCKING.
4. Under Sign-offs, choose Sign off on each completed task.
5. Choose Close period and add a Note.

If a blocking check cannot be cleared, choose Request override with a reason; it needs Approve override before the close. Use Manage tasks to add or edit close tasks.

---
id: finance.year-end-close
title: Close the financial year (year-end close)
module: FINANCE
page: /accounting?tab=year-end
roles: ADMIN, FINANCE
keywords: year end, year-end close, close financial year, retained earnings, closing journal, fiscal year, annual close
---
Year-end close moves every income and expense balance of the fiscal year into retained earnings with a closing journal, then locks the year.

1. Open Accounting and choose Year-end, then Close.
2. Select the fiscal year and review the Close checklist.
3. Choose Prepare closing journal and confirm the closing lines.
4. A second finance user chooses Approve and close.

Statuses: OPEN, CLOSING (awaiting approval), CLOSED and REOPENED. Cancel closing journal returns a CLOSING year to open. Only an administrator can Reopen year. The fiscal year start month is set under Periods.

---
id: finance.bank-reconciliation
title: Reconcile a bank account
module: FINANCE
page: /accounting?tab=bank-reconciliation
roles: ADMIN, FINANCE
keywords: bank reconciliation, bank rec, reconcile bank, bank statement, import statement, match transactions, BRS
---
Bank reconciliation matches imported bank statement lines with the ledger, then records a reconciliation to a statement date.

1. Open Accounting and choose Bank reconciliation. Register bank account first if needed.
2. Choose Import statement and map the CSV columns.
3. In Matching, confirm suggested matches, or select lines on both sides and choose Match selected. Use Journal for bank charges or interest not yet in the ledger.
4. In Reconciliations, choose New reconciliation.
5. When the difference is zero, choose Finalise.

Statuses:
- OPEN: in progress.
- PENDING_APPROVAL: awaiting approval; an approver chooses Approve.
- FINALISED: completed.

---
id: finance.vat-return
title: See the tax register and VAT return summary
module: FINANCE
page: /accounting?tab=taxes
roles: ADMIN, FINANCE
keywords: VAT return, tax register, output tax, input tax, VAT report, tax report, VAT payable
---
The Taxes tab in Accounting holds the tax register and a VAT return summary built from recorded tax lines by posting date.

1. Open Accounting and choose Taxes.
2. Choose Tax register to see every tax line by document, partner, tax code and direction; use Export CSV to download.
3. Choose VAT return to compare output tax on sales with input tax on purchases for the period.

The VAT return summary is a working summary for your accountant, not a filed return. Tax codes and rates are set under Tax codes in the same tab.

---
id: finance.ird-filing
title: Prepare IRD VAT, SSCL and withholding filings
module: FINANCE
page: /accounting?tab=taxes
roles: ADMIN, FINANCE
keywords: IRD, Inland Revenue, SSCL, withholding tax, WHT, VAT schedule, tax filing, statutory return
---
Accounting, Taxes has statutory sections for Sri Lanka: Regime versions, Withholding, Statutory schedules and IRD filing.

1. Open Accounting, choose Taxes, then IRD filing.
2. Fill in the IRD filing profile (Company TIN, VAT return, SSCL activity) and save.
3. Review the VAT return cages prepared for form Asmt_VAT_001_E and download the schedule files.
4. Review the SSCL return by month.
5. Use Withholding for supplier withholding profiles and certificates.

These are prepared for review before you file on the IRD e-Services portal; the ERP does not file them for you.
