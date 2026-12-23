# Bakery POS bank-transfer verification (V118, MB-27d)

Contract for the web agent (`v118-transfer-web`) and reviewers. Backend branch `phase3-v109`, migration
`V118__pos_bank_transfer_verification.sql`, `/api/state` key `pos_transfers` (order 11500), demo seed
`PosTransferDemoSeed` (`DemoSeed.ORDER + 1090`). No payment provider is involved (D13 is open): the till records the
customer's transfer, finance verifies it against an imported bank statement (V80 Banking).

## Lifecycle and postings

| Step | Who | Ledger (SYSTEM entry) |
| --- | --- | --- |
| Checkout with a verifying bank method | cashier | The tender posts **Dr `POS_TRANSFER_CLEARING`** instead of the bank (the rest of the sale entry is unchanged). The tender opens a transfer `<receipt>-T<line>` in `PENDING`. |
| Verify against an imported bank credit | FINANCE or ADMIN, never the cashier who took it | Dated the day of verification: **Dr bank account** (the statement amount) / **Cr `POS_TRANSFER_CLEARING`** (the transfer amount); a difference within the tolerance goes to the loss account. The statement line is matched in Banking to that bank debit (match kind `SUGGESTED`, rule names the transfer). → `VERIFIED` |
| Reject (no credit, wrong amount, fake reference) | FINANCE or ADMIN, never the cashier | **Dr loss account** (default `CASH_OVER_SHORT`) / **Cr `POS_TRANSFER_CLEARING`**. → `REJECTED` |
| Expire (pending after `expires_on`) | FINANCE or ADMIN, bulk; skips their own tenders | As rejection. → `EXPIRED` |
| Full refund of a pending transfer (return to the original tender, or post-void) | cashier, as today | The return/void credits `POS_TRANSFER_CLEARING` (existing refund path). → `REFUNDED` |

Rules enforced by the database (409 with the message):

- A partial refund to a pending transfer, or any refund to a verified/rejected/expired one, is refused: refund in cash
  (the existing `REFUND_TENDER_CHANGE` approval applies above the receipt's cash).
- Each statement line verifies at most one transfer (unique index); a verified credit cannot get a journal and can
  only be matched to its transfer's bank posting.
- A refund to the clearing account needs a transfer tender: a receipt paid to the bank before verification was turned
  on, and a transfer refunded to any other account, are refused (refund in cash).
- `decided_by` is never the transfer's cashier.
- A method posts to `POS_TRANSFER_CLEARING` exactly while its verification is on, and keeps a required reference.
- Reference uniqueness per receiving account (V98) applies to the clearing account: a reference already used by an
  unrefunded transfer is `409 DUPLICATE_REFERENCE` at checkout, as today.

MB-27f daily reconciliation adds the line **`POS_TRANSFERS_PENDING`** (section POS, kind BALANCE): the balance of
`POS_TRANSFER_CLEARING` at the end of the day against the transfers still pending then. Verification, rejection and
expiry entries are listed as documents (`POS_TRANSFER_VERIFIED`, `POS_TRANSFER_REJECTED`, `POS_TRANSFER_EXPIRED`) on
the bank and clearing account lines of Bank and cash.

## Statuses

`PENDING`, `VERIFIED`, `REJECTED`, `EXPIRED`, `REFUNDED`. A pending transfer is **overdue** when `expires_on` is before
today (the list returns `overdue: true`).

## Endpoints

All paths under `/api`. Writes need CSRF and an `Idempotency-Key`; an identical replay returns the first result.
404 = not found or outside the actor's workspace/register scope; 403 = role; 409 = rule or state conflict; 400 = body.

### Point of sale (POS module)

| Method and path | Roles | Request → result |
| --- | --- | --- |
| `GET /pos/bank-transfer-methods?sessionId=` | ADMIN, SALES, CASHIER | `{items:[{method_id, code, name, bank_account_id, bank_name, account_last4, reference_format, reference_hint, suggested_reference}]}` for active BANK methods with verification on. With `sessionId` (a session the actor may see) `suggested_reference` is the format rendered for that register and business date (`FC-261223-004`), else `null`. Show the bank name, last four digits, hint and suggested reference at checkout; send the tender with `reference` = what the customer used. |
| `GET /pos/bank-transfers?status=&sessionId=&registerId=&q=&limit=25&before=` | ADMIN, SALES, FINANCE, CASHIER (own tenders only) | Keyset page `{items, next}`, newest first. `status` = `ALL` (default), `PENDING`, `OVERDUE`, `VERIFIED`, `REJECTED`, `EXPIRED` or `REFUNDED`. `q` searches number, reference and receipt. Row: `id, number, status, overdue, amount, reference, business_date, expires_on, created_at, sale_id, sale_number, session_id, session_number, register_id, register_code, register_name, method_id, method_name, cashier_id, cashier_name, bank_account_id, bank_name, account_last4, decided_by_name, decided_at, decided_on, note, statement_line_id, bank_amount, difference, reference_matched`. Pass `next` back as `before`. |
| `GET /pos/bank-transfers/{id}` | as the list | The row above plus `statement_line` (`{id, txn_date, description, reference, amount}` or null), `entry_reference`, `journal` (lines of the decision entry: `account, debit, credit`), and `may_decide` (the viewer is FINANCE/ADMIN, not the cashier, status PENDING). |

### Finance (FINANCE module, `Accounting → Banking`)

| Method and path | Roles | Request → result |
| --- | --- | --- |
| `GET /banking/pos-transfer-settings` | ADMIN, FINANCE | `{items:[{method_id, code, name, active, account, enabled, bank_account_id, bank_name, account_last4, settle_account, reference_format, reference_hint, amount_tolerance, match_window_days, expiry_days, loss_account, updated_at, pending}]}` (every BANK method; `enabled` false and defaults when never configured), `bank_accounts:[{id, bank_name, account_last4, account_code}]` (active registered bank accounts), `loss_accounts:[{code, name}]` (active postable EXPENSE accounts). |
| `POST /banking/pos-transfer-settings/{methodId}` | ADMIN, FINANCE | `{enabled, bankAccountId, referenceFormat, referenceHint, amountTolerance, matchWindowDays, expiryDays, lossAccount}`. `enabled:true` needs an active registered bank account and switches the method to `POS_TRANSFER_CLEARING` with a required reference; `enabled:false` restores its previous account, and is refused (409) while the method has pending transfers. Defaults: format `{REGISTER}-{DATE}-{SEQ}` (`""` = no suggestion; otherwise must contain `{SEQ}`, A–Z 0–9 / -, ≤ 40), tolerance 0 (≤ 1000), window 3 days (0–31), expiry 7 days (1–90), loss `CASH_OVER_SHORT`. → the settings row. Audit `POS_TRANSFER_SETTINGS_SAVED`. |
| `GET /banking/pos-transfers/{id}/candidates` | ADMIN, FINANCE | `{transfer:{…row…}, window:{from, to}, tolerance, items:[{id, txn_date, description, reference, amount, difference, days, reference_matched, score}]}`: unmatched credits of the transfer's bank account, not used by a journal, within the date window and the amount tolerance, best first (score 0–100: amount, reference, date). |
| `POST /banking/pos-transfers/{id}/verify` | ADMIN, FINANCE | `{statementLineId, note}`. The credit must be on the transfer's bank account, money in, unmatched and without a journal, dated within `business_date ± match_window_days`, and within the tolerance of the amount. When its reference/description does not contain the transfer reference (letters and digits only, any case), `note` (3–400) is required and recorded. → `{id, number, status:"VERIFIED", statement_line_id, bank_amount, difference, reference_matched, entry_id, match_id}`. Audit `POS_TRANSFER_VERIFIED` (+ Banking's `BANK_LINES_MATCHED`). |
| `POST /banking/pos-transfers/{id}/reject` | ADMIN, FINANCE | `{reason}` (3–400). → `{id, number, status:"REJECTED", entry_id}`. Audit `POS_TRANSFER_REJECTED`. |
| `POST /banking/pos-transfers/expire` | ADMIN, FINANCE | `{note}` (optional; default "No matching bank credit by <expires_on>"). Expires up to 100 pending transfers whose `expires_on` is before today, in the actor's register scope, other than the actor's own tenders. → `{expired, skipped_own, numbers:[…]}`. Audit `POS_TRANSFER_EXPIRED` per transfer. |

Errors worth a UI message: verify on a decided transfer, self-approval ("A different person must …"), statement line
already matched / used by a journal / outside the window / amount outside the tolerance / reference mismatch without a
note, a reconciliation of the bank account awaiting approval, closed period.

### Receipts: `transfer_status` on each tender

Every receipt response (`GET /pos/sales/{id}`, the sale completion, `POST /pos/sales/{id}/reprint` and
`POST /pos/sales/{id}/print`) carries `transfer_status` on each item of `tenders`: `PENDING`, `VERIFIED`, `REJECTED`,
`EXPIRED` or `REFUNDED` for a tender of a verifying bank-transfer method, `null` for every other tender (cash, card,
on account, store credit, and bank tenders taken before verification was turned on). Print "Transfer pending
verification" for `PENDING`. The completion response is stored for idempotent replay, so a replay shows the status at
completion; reprint and print read it fresh.

### `/api/state` → `pos_transfers` (ADMIN, SALES, FINANCE; POS module)

`{pending, pending_amount, overdue, awaiting_my_review, oldest_business_date}`: `awaiting_my_review` counts pending
transfers the viewer did not take (only for ADMIN/FINANCE; 0 for SALES).

## Web scope (for `v118-transfer-web`)

- Till pay dialog: when the chosen BANK method is in `bank-transfer-methods`, show bank name ····last4, hint and the
  suggested reference (editable), require the reference, label the tender "Transfer pending verification" on the receipt.
- POS → a "Bank transfers" tab (sessions view): the list with status chips, a cashier sees their own.
- Accounting → Banking: "POS transfers" queue (`status=PENDING`/`OVERDUE`), a drawer with candidates and Verify /
  Reject, "Expire overdue" action, and the settings form per BANK method.
- Audit labels are added by the backend branch (`features/audit/auditLabel.ts`).
