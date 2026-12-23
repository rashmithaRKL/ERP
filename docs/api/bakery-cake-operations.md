# Cake production and reservation expiry

V106 extends [POS pickup bookings](API.md) with structured cake details, a manager production schedule, and optional expiry for reservations. Paths below include the `/api` prefix. Local dates and times use Asia/Colombo in `YYYY-MM-DDTHH:mm` format without an offset.

## Booking and pickup reads

`POST /api/pos/pickups` retains `{sessionId, kind, pickupAt, instructions, advance, expectedTotal, cart}` and the required `Idempotency-Key`. It also accepts these optional fields.

| Request field | Rules |
| --- | --- |
| `customerReference` | Up to 120 characters. Permitted for both pickup kinds. |
| `cake` | For `kind: "CAKE"` only. Accepts `{event, productionAt, design, flavour, size, allergens, makerId}`. The event, flavour and size have a 120-character limit. Design and allergens have a 1,000-character limit. Cake instructions remain required at the top level. |
| `cake.productionAt` | Local time at or before `pickupAt`. |
| `cake.makerId` | Up to 80 characters. The maker must be an active user in the same tenant with access to the booking warehouse. |
| `expiresAt` | For `kind: "RESERVATION"` only. Local deadline at or after `pickupAt`. Omission or JSON null creates an undated reservation. |

Booking retains the current named-customer, quote, tender and open-session rules. It returns `id`, `number`, `quoted_total`, `advance_amount` and `advance_receipt`, plus the fields below. The same fields are added to the register list and open detail, monitor list and detail, and production results.

| Response field | Meaning |
| --- | --- |
| `customer_reference` | Booking reference or null. |
| `cake` | Null for reservations. Cakes return `{event, production_at, design, flavour, size, allergens, maker_id}`. Legacy cakes may omit the descriptive keys. Schedule and maker are nullable. |
| `order_status` | `OPEN`, `COMPLETED`, `CANCELLED` or `EXPIRED`. Reads that include the existing `status` field continue to report `COLLECTED` for completed orders and `CANCELLED` for expired reservations. |
| `fulfilment_status` | `AWAITING_PRODUCTION`, `IN_PRODUCTION`, `READY`, `HELD`, `COLLECTED` or `RELEASED`. |
| `version` | Integer starting at zero. Production updates, collection, cancellation and expiry advance it. |
| `expires_at`, `expired_at` | `expires_at` is the configured local deadline. `expired_at` is the recorded close timestamp once the sweep releases the hold. Both are nullable. |

`GET /api/pos/pickups?registerId=&openOnly=&q=&kind=` and `GET /api/pos/pickups/{id}?registerId=` use the actor's authorized register scope. The default open-only list omits due reservations. The open detail, checkout quote, sale completion and cancellation reject a due or expired reservation with 409. A structured cake booking requires `READY` for quote and collection. Legacy cakes without structured details retain their collection eligibility.

## Manager production and history

Managers are ADMIN and SALES. These routes require no active selling session. Warehouse-restricted managers can see only bookings whose original and current register warehouses are both in scope.

| Method and path | Behavior |
| --- | --- |
| `GET /api/pos/pickups/production` | Requires `from` and `to`. The half-open local interval is at most 93 days. Filters are `registerId`, `makerId` and `fulfilmentStatus`. The fulfilment filter accepts cake stages, `COLLECTED` and `RELEASED`. Returns `{items,next}`, ordered by production time with pickup time as fallback, then ID. Default `limit` is 30 and the allowed range is 1–100. Send `next` as `after` with the same filters. An empty `next` ends the result. |
| `POST /api/pos/pickups/{id}/production` | Requires `Idempotency-Key` and `{expectedVersion, productionAt?, makerId?, fulfilmentStatus?, reason?}` for an open cake. Send at least one of the three update fields. Omit a field to preserve it. JSON null clears the schedule or the maker. Stage transitions follow `AWAITING_PRODUCTION → IN_PRODUCTION → READY` one step at a time. The current stage may be sent unchanged. Optional `reason` is up to 200 characters. Returns the updated manager detail. |
| `GET /api/pos/pickups/monitor` | Retains the existing filters and adds `status=EXPIRED`. The `CANCELLED` filter also includes expired bookings for compatibility. Open, today and overdue counts exclude due reservations. |
| `GET /api/pos/pickups/monitor/{id}` | Returns manager detail for open and closed bookings, including `register_id`, `warehouse_id`, `register_name`, `customer`, `pickup_at`, `instructions`, `quoted_total`, `advance_amount`, `advance_receipt`, `sale_number` and `cancellation_reason`, alongside the status fields. For completed expiry, `advance_available_as_credit` is the original receipt’s current unallocated balance. |

The endpoint returns 403 for roles without access and 404 when a scoped pickup detail or update is inaccessible. Malformed JSON, invalid date syntax, and malformed text fields return 400. Business-rule conflicts return 409, including stale or missing `expectedVersion`, an invalid stage transition, an ineligible maker, invalid scheduling bounds, a closed pickup and a reused idempotency key with a changed command. A production replay with the same key and request by the same manager returns the original result while the pickup remains in scope.

## Expiry and collection

At the deadline a reservation is reported as `EXPIRED` and can no longer be collected or cancelled. Its fulfilment can remain `HELD` until the scheduled job closes it. The job releases held stock and writes the expiry audit entry in the same transaction. It preserves the existing receipt and posted advance, and makes the unallocated advance available as customer credit after closure. Legacy bookings without a deadline remain eligible under the original rules.

Collection still posts one sale for the entire booking. Partial collection, per-line hold tracking and a separate payment status are pending. Existing quote, advance, tender and refund behavior applies.
