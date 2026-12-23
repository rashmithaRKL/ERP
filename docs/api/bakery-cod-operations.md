# V116 cash on delivery (Bakery POS Phase 4)

V116 was reserved as V107 and renumbered on 22 December 2026. Codex built the delivery, dispatch and custody records.
Claude added delivery confirmation, collections, remittances, settlement journals, the outstanding report, returns to
stock and the reconciliation checks. The routes are part of the POS module (`/api/pos/**`) and are always on.

One V89/V115 pickup owns the cart, the stock holds and the advance. A delivery takes the whole open pickup. Delivery
status, the customer's payment and the courier's cash change independently:

| Step | Command | Stock | Journal |
| --- | --- | --- | --- |
| Plan, dispatch, failure, refusal, retry, cancel | `/deliveries…` | Holds stay on the pickup; dispatch records the courier's lots | None |
| Delivered | `/deliveries/{id}/outcomes` `DELIVERED` | Issues the courier's lots | One POS sale entry: Dr `COD_RECEIVABLE` (and `CUSTOMER_ADVANCES` for the advance), Cr revenue and output tax; Dr `COST_OF_GOODS_SOLD`, Cr inventory |
| Customer pays the courier | `/deliveries/{id}/collections` | None | Dr `COURIER_CUSTODY`, Cr `COD_RECEIVABLE` |
| Collection entered by mistake | `/cod-collections/{id}/reverse` | None | Dr `COD_RECEIVABLE`, Cr `COURIER_CUSTODY` |
| Courier hands cash to the till | `/cod-remittances` | None | Dr `POS_CASH` (cash received), Dr `COURIER_FEES` (fee kept), Dr or Cr `CASH_OVER_SHORT` (variance), Cr `COURIER_CUSTODY` (collections settled) |
| Goods back after a failure or refusal | `/deliveries/{id}/returns` | Holds stay, or are released to free stock; damaged units move to a new QUARANTINE lot | None (a quarantine move is value-neutral) |

## Accounts (proposed mapping, owner sign-off required)

V116 adds three system accounts to every workspace, in the V84 chart style (seed function and tenant trigger):

| Code | Name | Type | Parent | Used for |
| --- | --- | --- | --- | --- |
| `COD_RECEIVABLE` | Cash on delivery receivable | ASSET | ASSETS | The customer's balance on a delivered order until the courier collects it |
| `COURIER_CUSTODY` | Cash held by couriers | ASSET | ASSETS | Cash a courier has collected and not yet handed over |
| `COURIER_FEES` | Courier fees | EXPENSE | EXPENSES | Fees a courier keeps from the cash it collected |

A remittance variance uses the existing `CASH_OVER_SHORT`. A COD sale's revenue, tax, cost of goods sold and advance
use the same accounts as any POS sale. Open questions for the owner and accountant are at the end of this page.

## Commands

All paths are relative to `/api/pos` and use POST with CSRF and an `Idempotency-Key`. A replay by the same actor with
the same body returns the recorded result. A changed body under a used key, an invalid transition, an amount above
what is outstanding, or a closed accounting period returns 409. A record outside the actor's workspace, register or
warehouse scope returns 404. Times are Asia/Colombo local times such as `2026-12-21T14:30`. Money has two decimals.
Reasons are 3–400 trimmed characters.

Every delivery command returns `{id, deliveryIds:[id], journalIds:[...]}` plus the fields listed below.

| POST | Who | Body | Effect |
| --- | --- | --- | --- |
| `/cod-couriers` | ADMIN | `{name}` (unique, 1–120 characters) | `{id}` |
| `/deliveries` | ADMIN, SALES | `{pickupId, recipient, phone, address, instructions?, promisedAt, deliveryCharge, expectedTotal}` | One PLANNED delivery on an open pickup. `deliveryCharge` must be `0`: add a delivery charge as a charge line of the booking cart. `expectedTotal` is the server's current total, before advances, of what remains of the booking (V115: after any partial collections at the till; the remaining lines keep their pickup line numbers, which `lines[].pickup_line_id` and `custody[].pickup_line_id` use). The delivery takes everything that remains; a partly collected booking with a fixed order discount cannot be delivered. The promise must be in the future. |
| `/deliveries/{id}/dispatch` | ADMIN, SALES | `{courierId, tracking, handedOverAt}` | DISPATCHED. Records the courier's lines and lots once. Tracking is unique per courier, ignoring case and spaces. A cake must be READY. |
| `/deliveries/{id}/outcomes` | ADMIN, SALES | `{status, occurredAt, reason?, proof?}` | From DISPATCHED: `FAILED` or `REFUSED` with a reason, or `DELIVERED` without a reason (optional `proof`, up to 120 characters, such as a signature or OTP reference). From FAILED or REFUSED: `DISPATCHED` without a reason retries with the same courier and lots. |
| `/deliveries/{id}/cancel` | ADMIN, SALES | `{reason}` | Before dispatch only. CANCELLED returns the pickup to the till. |
| `/deliveries/{id}/returns` | ADMIN, SALES | `{reason, allCustodyConfirmed:true, releaseStock?, quarantine?:[{lotId, quantity}]}` | From FAILED or REFUSED. RETURNED: the manager received every handed-over line and lot. Without `releaseStock` the pickup is open again with its holds, so it can be collected at the shop or delivered again. With `releaseStock:true` the pickup is also cancelled like a till cancellation (holds and remaining lines released), and the unapplied advance stays as customer credit; the response adds `{pickupCancelled:true, advanceAvailableAsCredit, quarantineLotIds}`. `quarantine` (only with `releaseStock`) moves damaged units of a courier lot, in base units, into a new QUARANTINE lot with a RETURN inspection. |
| `/deliveries/{id}/collections` | ADMIN, SALES | `{collectedAt, amount, reference?}` | The courier collected `amount` from the customer. Repeatable for part payments, up to the customer's due. Returns also `{number, customerDue}`. |
| `/cod-collections/{id}/reverse` | ADMIN, SALES | `{reason}` | Reverses a collection that no remittance has settled. Returns `{id, number, journalIds}`. |
| `/cod-remittances` | CASHIER, SALES, ADMIN | `{sessionId, courierId, reference, received, fee, allocations:[{collectionId, amount}], overrideId?, varianceReason?}` | The courier hands over cash at the till (`reference` up to 100 characters, unique per courier). `sessionId` is the actor's own open shift of today. Each allocation settles part or all of one collection of that courier that is still with the courier. `gross` = sum of allocations; `0 ≤ fee ≤ gross`; `variance = received − (gross − fee)`. `received` goes into the drawer as a cash-in. If `fee + |variance| > 0`, `varianceReason` (3 to 200 characters) is required first (409 `Give a reason for the courier fee or the cash over or short`), then a supervisor approval `COD_REMITTANCE` is required (subject `<courierId>:<reference>`, amount `fee + |variance|`), through the usual 409 `OVERRIDE_REQUIRED` and `/overrides` flow. The reason is stored, shown in the approval prompt and the audit, and returned; without a fee or over/short a reason sent anyway is not kept (`null`). Returns `{id, number, gross, fee, received, variance, varianceReason, cashMovementId, journalIds}`. |

### Delivered: the sale

`DELIVERED` records one POS sale of the whole pickup in the **open till session of the pickup's register** (today's
business date; 409 if the register has no open shift). The sale belongs to that shift. Its cashier is the manager who
confirmed the delivery. The cart is priced again and must equal the delivery's `goods_total` (409 `PRICES_CHANGED`
otherwise). Tenders: the pickup advance as store credit, then the balance as a system **Cash on delivery** tender
(method code `COD`, type `COD`, account `COD_RECEIVABLE`), which the workspace gets on first use. The till never offers
it. The stock issued is exactly the courier's lots, even if a lot has since expired. The receipt is closed as not
printed; print a copy from Receipts. The pickup becomes COLLECTED.

POS returns and post-voids of a sale with a COD tender are refused for now (owner question 4).

## Reads

| GET | Who | Result |
| --- | --- | --- |
| `/cod-couriers?after=&limit=30` | ADMIN, SALES, FINANCE, CASHIER | `{items:[{id,name,with_courier}],next}` for active couriers. `with_courier` is the cash the courier still holds. |
| `/cod-collections?courierId=&open=true&after=&limit=30` | ADMIN, SALES, FINANCE, CASHIER | `{items:[{id,number,delivery_id,pickup_number,courier_id,courier,amount,remitted,with_courier,collected_at,reference,status}],next}`. `open=true` lists only ACTIVE collections with cash still with the courier (the remittance form). Newest first. |
| `/deliveries/{id}` | ADMIN, SALES | `{delivery, events, lines, custody, sale, collections, balances, balancesAvailable:true}`. `balances` is `{cod_amount, collected, customer_due, with_courier, remitted}`. `sale` is `{id, number}` or null. Events carry `proof`. |
| `/deliveries/outstanding?registerId=&courierId=&status=&from=&to=&after=&limit=30` | ADMIN, SALES, FINANCE | `{items,next,totals,balancesAvailable:true}`. Without `status`: every delivery still in operation (PLANNED, DISPATCHED, FAILED, REFUSED) and every DELIVERED one with money still due from the customer or held by the courier. With `status`: that status alone (also DELIVERED, CANCELLED, RETURNED). Items add `sale_id, sale_number, cod_amount, collected, customer_due, with_courier, remitted`. Totals over every matching row add `cod_amount, customer_due, collected, with_courier, remitted`. |
| `/cod-remittances?courierId=&from=&to=&after=&limit=30` | ADMIN, SALES, FINANCE | `{items:[{id,number,courier_id,courier,register_id,register,session_id,session_number,business_date,reference,gross,fee,received,variance,variance_reason,entry_id,override_id,created_by,created_at}],next,totals}`. Dates filter the business date inclusively. |
| `/cod-remittances/{id}` | ADMIN, SALES, FINANCE | `{remittance, allocations:[{collection_id,number,delivery_id,pickup_number,amount}]}`; `remittance` has the list item fields, including `variance_reason`. |

List limits are 1–100. Pass the previous page's `next` as `after`; an empty `next` ends the list.

## Reconciliation (MB-27f)

The daily reconciliation's Point of sale section gains two workspace lines once COD is used:

- `COD_RECEIVABLE_BALANCE`: COD tenders of delivered sales less collections plus reversed collections, to the end of
  the day, against the `COD_RECEIVABLE` balance.
- `COD_CUSTODY_BALANCE`: collections less reversals less remitted gross, to the end of the day, against the
  `COURIER_CUSTODY` balance.

The COD sale is an ordinary POS sale: its revenue, tax, tenders (a `COD_RECEIVABLE` tender line) and cost of goods
reconcile in the register's lines. A remittance's cash-in reconciles in the register's cash movements and the shift's
drawer. `COD_RECEIVABLE` and `COURIER_CUSTODY` are left out of the bank and cash section.

## Demo data

`CodDemoSeed` (`DemoSeed.ORDER + 1070`, keys `demo-v116-`) adds, at Front counter: couriers Swift Lanka Couriers and
Kandy Road Riders; a planned delivery (candles), one out with Swift Lanka Couriers (balloons), one failed with Kandy
Road Riders (card and candles), and a delivered party order (Rs. 500 deposit, Rs. 1,260 on delivery) collected in
full and remitted by the cashier with a Rs. 150 courier fee approved with the demo PIN. COD receivable and courier
custody end at zero. Money amounts in responses are cents (two decimals) for COD amounts and balances.

## Owner questions

1. **Account mapping.** Approve `COD_RECEIVABLE`, `COURIER_CUSTODY` and `COURIER_FEES` as above, or name existing
   accounts. Should a remittance shortfall go to `CASH_OVER_SHORT` (as now), or stay as a receivable from the courier?
2. **Posting event.** Revenue is recognised when the delivery is confirmed, not at dispatch. Confirm.
3. **Delivery charges.** The plan still requires `deliveryCharge = 0`; a charge is a charge line of the booking cart
   and posts as revenue with its tax code. Confirm, or name a separate income account.
4. **Returns after delivery.** A customer returning a delivered COD order is refused at the till. Decide how a refund
   should treat a balance the courier has not collected yet.
5. **Bank remittances.** Couriers paying by bank deposit are not supported; only cash handed over at a till. Courier
   remittance reversals are not supported; correct them with a manual journal.
