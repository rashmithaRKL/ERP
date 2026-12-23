# Cake orders, reservations, production and partial collection

V115 (reserved as V106) extends [POS pickup bookings](API.md) with structured cake details, a manager production schedule
and calendar, optional expiry for reservations, partial collection of reservations, and payment figures on every booking.
Paths below include the `/api` prefix. Local dates and times use Asia/Colombo in `YYYY-MM-DDTHH:mm` format without an
offset; calendar days use `YYYY-MM-DD`. Money is a JSON number with two decimals; quantities are JSON numbers in the
line's sales unit.

**Stable since 23 December 2026.** Later changes are additive only.

## Booking

`POST /api/pos/pickups` retains `{sessionId, kind, pickupAt, instructions, advance, expectedTotal, cart}` and the required
`Idempotency-Key`. It also accepts these optional fields.

| Request field | Rules |
| --- | --- |
| `customerReference` | Up to 120 characters. Permitted for both pickup kinds. |
| `cake` | For `kind: "CAKE"` only. Accepts `{event, productionAt, design, flavour, size, allergens, makerId}`. The event, flavour and size have a 120-character limit. Design and allergens have a 1,000-character limit. Cake instructions remain required at the top level. |
| `cake.productionAt` | Local time at or before `pickupAt`. |
| `cake.makerId` | Up to 80 characters. The maker must be an active user in the same tenant with access to the booking warehouse. |
| `expiresAt` | For `kind: "RESERVATION"` only. Local deadline at or after `pickupAt`. Omission or JSON null creates an undated reservation. |

The deposit (`advance`) is taken in cash at booking, exactly as before: one till cash movement, one journal entry
(Dr POS cash / Cr customer advances) and one customer receipt. Booking returns `id`, `number`, `quoted_total`,
`advance_amount` and `advance_receipt`, plus the status and payment fields below.

## Fields on every pickup read

The booking result, the register list and open detail, the monitor list and detail, the production schedule and the
calendar's bookings all carry these fields.

| Field | Meaning |
| --- | --- |
| `customer_reference` | Booking reference or null. |
| `cake` | Null for reservations. Cakes return `{event, production_at, design, flavour, size, allergens, maker_id, maker_name}`. Legacy cakes may omit the descriptive keys. Schedule, maker and maker name are nullable. |
| `order_status` | `OPEN`, `COMPLETED`, `CANCELLED` or `EXPIRED`. The legacy `status` field still reports `COLLECTED` for completed orders and `CANCELLED` for expired reservations. |
| `fulfilment_status` | `AWAITING_PRODUCTION`, `IN_PRODUCTION`, `READY` (cakes), `HELD` (reservations), `PARTIALLY_COLLECTED` (an open reservation with at least one collection), `COLLECTED` or `RELEASED` (cancelled or expired; any earlier partial collections stay in `collections`). |
| `version` | Integer starting at zero. Production updates, every collection, cancellation and expiry advance it. |
| `expires_at`, `expired_at` | `expires_at` is the configured local deadline. `expired_at` is the recorded close timestamp once the sweep releases the hold. Both are nullable. |

### Payment figures

All are derived from posted records (the deposit receipt, the collection sales, POS returns and receivables refunds);
nothing is stored twice.

| Field | Meaning |
| --- | --- |
| `quoted_total` | The booked total (unchanged). |
| `advance_amount` | The deposit taken at booking (unchanged). |
| `advance_applied` | Deposit applied to collection sales so far. |
| `advance_remaining` | The deposit receipt's unapplied amount. While the booking is open it is held for it; once the booking is closed it is the customer's store credit. |
| `collected_total` | Total of the collection sales (receipt totals at the prices of the collection day). |
| `paid_total` | `advance_amount + collected_total − advance_applied`: the deposit plus what the collection sales took on top of it. |
| `refunded_total` | POS returns against the collection sales plus receivables refunds of the deposit receipt. |
| `balance_due` | Open bookings: the booked value of the uncollected units less `advance_remaining`, never below zero. Closed bookings: `0`. The till quote is authoritative at collection, because collection reprices the cart. |
| `payment_status` | See below. |

`payment_status`, evaluated in this order:

| Order status | Rule | Value |
| --- | --- | --- |
| `OPEN` | `balance_due` is zero | `PAID` |
| `OPEN` | `paid_total` above zero | `DEPOSIT_PAID` |
| `OPEN` | otherwise | `UNPAID` |
| `COMPLETED` | `refunded_total` above zero and at least `paid_total` | `REFUNDED` |
| `COMPLETED` | otherwise | `PAID` |
| `CANCELLED`, `EXPIRED` | `advance_remaining` above zero | `CREDIT_AVAILABLE` |
| `CANCELLED`, `EXPIRED` | `refunded_total` above zero and at least `paid_total` | `REFUNDED` |
| `CANCELLED`, `EXPIRED` | `collected_total` above zero | `PAID` (the collected part was paid) |
| `CANCELLED`, `EXPIRED` | `advance_amount` above zero | `CREDIT_USED` (the deposit credit was spent on later sales) |
| `CANCELLED`, `EXPIRED` | otherwise | `NO_PAYMENT` |

### Lines and collections (detail reads only)

`GET /api/pos/pickups/{id}?registerId=` (open booking, till) and `GET /api/pos/pickups/monitor/{id}` (any booking,
managers) add:

```json
"lines": [
  {"line_id": 1, "kind": "ITEM", "item_id": "…", "charge_code": null, "sku": "TG-BALLOON", "name": "Foil number balloon",
   "unit": "pcs", "booked_quantity": 6, "collected_quantity": 2, "released_quantity": 0, "remaining_quantity": 4,
   "booked_amount": 2100.00}
],
"collections": [
  {"sale_id": "…", "sale_number": "FC-000012", "collected_at": "2026-12-24T10:15", "final": false,
   "sale_total": 700.00, "advance_applied": 500.00, "lines": [{"line_id": 1, "quantity": 2}]}
]
```

- `line_id` is the 1-based position of the line in the saved cart and never changes.
- `kind` is `ITEM` or `CHARGE` (a charge code line such as delivery). `unit` is the saved sales unit, or the item's unit
  when the cart did not name one.
- `remaining_quantity = booked − collected − released`. Released quantities appear when the remainder of a booking is
  cancelled or expires.
- `booked_amount` is the line's share of `quoted_total` at booking. It is null on bookings made before V115 until their
  first partial collection.
- `collections` are in collection order. `collected_at` is local time. `final` marks the collection that completed the
  booking.

## Partial collection (reservations only)

A reservation can be collected in several visits. Cake orders are always collected whole.

**Quote.** `POST /api/pos/registers/{id}/quote?pickupId=<id>&pickupLines=<lineId>:<quantity>,<lineId>:<quantity>` (the
body is still the cart, which is ignored for a pickup). Omit `pickupLines` to quote all remaining units. Additive
response fields:

| Field | Meaning |
| --- | --- |
| `pickup_number`, `pickup_advance`, `balance_due` | As before: the booking number, the deposit this sale would apply (the lesser of `advance_remaining` and the sale total), and the sale total less that deposit. |
| `pickup_version` | The booking's current `version`; send it back as `expectedVersion`. |
| `pickup_final` | `true` when this collection would complete the booking. |
| `pickup_lines` | The resolved selection `[{line_id, quantity}]` (all remaining units when no selection was sent). |
| `pickup_remaining` | `[{line_id, remaining_quantity}]` after this collection. |
| `pickup_advance_remaining` | Deposit left on the booking after this collection. |

**Collect.** `POST /api/pos/sales` with `pickupId`, plus optional `pickupLines: [{lineId, quantity}]` and
`expectedVersion`. `expectedVersion` is required whenever `pickupLines` is sent; whole-collection clients may omit both,
as before. Tenders work exactly as for a whole collection: the server applies the deposit first (the lesser of
`advance_remaining` and the sale total) and the tenders must cover the rest.

The response is the usual receipt plus:

```json
"pickup": {"id": "…", "number": "PKU-000004", "version": 3, "final": false, "order_status": "OPEN",
           "fulfilment_status": "PARTIALLY_COLLECTED",
           "remaining": [{"line_id": 1, "remaining_quantity": 4}]}
```

Rules:

- Select item lines only, each with a quantity above zero and at most its remaining quantity (six decimals). Charge
  lines are collected with the collection that takes the last item units.
- Line discounts are shared out by quantity without rounding drift: the collections of one line add up to its booked
  discount. A booking with a fixed order discount (`saleDiscountAmount`) can only be collected whole; an order
  percentage discount is fine.
- The sale reprices the selected cart with the normal POS pricing, as whole collection does.
- Only the selected quantities are released from the booking's stock hold and issued; the rest stays held. A hold that
  no longer covers the selection returns 409 ("The pickup stock hold needs reconciliation").
- The last collection completes the booking (`order_status: COMPLETED`, legacy `status: COLLECTED`), releases whatever is
  left of the hold, and links its sale as before. Any deposit left over becomes store credit.
- A partial collection keeps the booking open; its sale's receipt shows `pickup_number` and the deposit tender
  "Pickup advance".
- 409 for a stale or missing `expectedVersion`, a selection on a cake, an unknown line, a charge line, a quantity above
  what remains, an expired or closed booking, and the existing whole-collection conflicts. 400 for a malformed
  `pickupLines` query value.
- Audit: `POS_PICKUP_PARTIALLY_COLLECTED` for a partial collection, `POS_PICKUP_COLLECTED` for the final one.

## Cancellation and expiry

`POST /api/pos/pickups/{id}/cancel` accepts `{sessionId, reason, overrideId?, expectedVersion?}`. It cancels the
uncollected remainder: the remaining hold is released, the remaining line quantities are marked released, earlier
collection sales and receipts stay as they are. A cashier's `CANCEL_PICKUP` approval is sized on `advance_remaining`.
The result is `{id, advance_available_as_credit}` where the credit is `advance_remaining`. A stale `expectedVersion`
returns 409.

At the deadline a reservation is reported as `EXPIRED` and can no longer be collected or cancelled. Its fulfilment stays
`HELD` or `PARTIALLY_COLLECTED` until the scheduled job closes it (every minute by default,
`app.pos.pickup-expiry-interval`). The job releases what is still held, marks the remaining quantities released and
writes the `POS_PICKUP_EXPIRED` audit entry in one transaction. It preserves the receipt and the posted deposit and makes
the unapplied deposit available as customer credit. Legacy bookings without a deadline keep the original rules.

Production, collection, cancellation and expiry never create a cash movement other than the collection sale's own
tenders.

## Manager reads

Managers are ADMIN and SALES. These routes require no selling session. Warehouse-restricted managers see only bookings
whose original and current register warehouses are both in scope. 403 for other roles; 404 for a booking outside scope.

| Method and path | Behaviour |
| --- | --- |
| `GET /api/pos/pickups/calendar?from=&to=&registerId=&kind=` | Day summaries for the calendar. `from` and `to` are local days (`YYYY-MM-DD`), half-open, at most 93 days. `kind` is empty, `CAKE` or `RESERVATION`. Returns `{days: [...]}` with one entry per day of the range, zero-filled (see below). |
| `GET /api/pos/pickups/production` | Cakes by production time. Requires `from` and `to` (local times, half-open, at most 93 days). Filters are `registerId`, `makerId` and `fulfilmentStatus` (a cake stage, `COLLECTED` or `RELEASED`). Returns `{items,next}`, ordered by production time with pickup time as fallback, then ID. Default `limit` 30, range 1–100. Send `next` as `after` with the same filters; an empty `next` ends the result. |
| `POST /api/pos/pickups/{id}/production` | Requires `Idempotency-Key` and `{expectedVersion, productionAt?, makerId?, fulfilmentStatus?, reason?}` for an open cake. Send at least one of the three update fields; omit a field to keep it; JSON null clears the schedule or the maker. Stages move `AWAITING_PRODUCTION → IN_PRODUCTION → READY` one step at a time; the current stage may be sent unchanged. `reason` up to 200 characters. Returns the manager detail. Audit `POS_CAKE_PRODUCTION_UPDATED`. |
| `GET /api/pos/pickups/monitor` | Existing filters (`status`, `registerId`, `kind`, `q`, `after`, `limit`) plus `status=EXPIRED` and optional `from`/`to` (local times, half-open, at most 93 days, both or neither) on the pickup time. `CANCELLED` also includes expired bookings for compatibility. Open, today and overdue counts exclude due reservations and honour `from`/`to`. |
| `GET /api/pos/pickups/monitor/{id}` | Manager detail for open and closed bookings: `register_id`, `warehouse_id`, `register_name`, `customer`, `pickup_at`, `instructions`, `quoted_total`, `advance_amount`, `advance_receipt`, `sale_number`, `cancellation_reason`, `advance_available_as_credit` (expired bookings), the status and payment fields, `lines` and `collections`. |

Calendar day entry:

```json
{"date": "2026-12-24", "cakes": 3, "reservations": 2, "production": 2, "awaiting_production": 1, "in_production": 0,
 "ready": 1, "collected": 1, "expiring": 1, "balance_due": 5400.00}
```

| Key | Counts |
| --- | --- |
| `cakes`, `reservations` | Bookings with their pickup time on that day, excluding cancelled and expired ones. |
| `production` | Cakes whose production time (pickup time when unscheduled) is on that day, excluding cancelled and expired ones. |
| `awaiting_production`, `in_production`, `ready` | Open cakes of `production` by stage. |
| `collected` | Bookings with their pickup time on that day that are completed. |
| `expiring` | Open reservations whose deadline is on that day. |
| `balance_due` | Sum of `balance_due` of the open bookings with their pickup time on that day. |

Malformed JSON, invalid dates and malformed text fields return 400. Business-rule conflicts return 409, including a
stale or missing `expectedVersion`, an invalid stage transition, an ineligible maker, invalid scheduling bounds, a
closed pickup and a reused idempotency key with a changed command. Replaying a command with the same key and body
returns the original result.

## Not built yet (owner decisions)

- Further deposits after booking, deposit minimums and whether deposits are refundable: the deposit is still taken
  once, at booking, in cash. A cancelled or expired booking's deposit becomes store credit; a cash refund goes through
  the existing receivables refund (FINANCE).
- What happens to an unpaid reservation at expiry beyond releasing the stock (for example a fee) is not decided.
