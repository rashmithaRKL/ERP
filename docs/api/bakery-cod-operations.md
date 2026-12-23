# V107 delivery operations

The operational subset of the [COD design](bakery-cod.md) uses the POS module and is disabled by default.
Enable `app.pos.cod-operations=true` only on a disposable installation with the V106 pickup ownership checks.
Planning, dispatch, exception recording and physical handback are operational records. They leave on-hand and
reserved quantities, stock value, the drawer, advances, sales and journals unchanged. A failed attempt keeps
the courier in custody. There is no customer delivery confirmation, payment, settlement or refund in this subset.

## Commands

Paths are relative to `/api/pos`. All writes require CSRF and an `Idempotency-Key`. A replay by the original
actor with identical input returns the recorded response after current access checks. Conflicting reuse or
an invalid transition returns 409. Inaccessible records return 404. ADMIN and SALES manage delivery records.
Only ADMIN can create a courier. Use Asia/Colombo local timestamps such as `2026-12-21T14:30`.

| POST | Input | Result |
| --- | --- | --- |
| `/cod-couriers` | `{name}` with a unique, trimmed display name of up to 120 characters | `{id}` |
| `/deliveries` | `{pickupId,recipient,phone,address,instructions?,promisedAt,deliveryCharge,expectedTotal}` | Assign one PLANNED delivery to an eligible open pickup. The promise must be in the future. Send zero for deliveryCharge and the server's current whole-cart total before advances for expectedTotal. |
| `/deliveries/{id}/dispatch` | `{courierId,tracking,handedOverAt}` | DISPATCHED. Record the line quantities and reserved lots once. Tracking references are unique per tenant and courier ignoring case and surrounding spaces. |
| `/deliveries/{id}/outcomes` | `{status,occurredAt,reason?}` | From DISPATCHED choose FAILED or REFUSED with a reason. From either exception choose DISPATCHED without a reason to retry with the original courier. |
| `/deliveries/{id}/cancel` | `{reason}` | Before dispatch only. CANCELLED releases assignment back to the pickup. |
| `/deliveries/{id}/returns` | `{reason,allCustodyConfirmed:true}` | From FAILED or REFUSED only. RETURNED records that the manager physically received every handed-over line and lot. This returns custody to the original pickup. It cannot record a partial, damaged or customer sales return. |

Delivery commands return `{id,deliveryIds:[id],journalIds:[]}`. Required reasons are 3–400 trimmed characters.
Recipient, phone, address, instructions and tracking allow up to 120, 40, 500, 500 and 120 characters respectively.
The first four are visible only in manager detail. A delivery takes exclusive ownership under the pickup lock.
Normal pickup checkout, cancellation and automatic expiry cannot consume or release assigned stock. Cancellation
or full handback resumes the original expiry rules. A due reservation remains uncollectable until the expiry
worker releases its holds. Closed delivery history survives reassignment.

Only whole, uncollected orders with verifiable stock holds are eligible. Each pickup line is identified by its
saved cart position within the order. A structured cake must be ready at dispatch. A cake needing stock without
a matching hold is ineligible. Dispatch and retry reject expired, quarantined or recalled stock. A manager
can still record a failure, refusal or handback if stock later becomes ineligible. No operation creates a sale.

## Reads

- `GET /cod-couriers?after=&limit=30` returns `{items:[{id,name}],next}` for active couriers.
- `GET /deliveries/{id}` returns `{delivery,events,lines,custody,balancesAvailable:false}`. Delivery includes
  list fields, recipient, phone, address, instructions, created_at and created_by. Events list status, occurred_at,
  reason, courier_id, tracking and recorded_by. The initial handover fixes the courier and tracking. Lines
  contain pickup_line_id and quantity in sales units. Custody contains pickup_line_id, lot_id, item_id and quantity
  in the component's base units. The original handover remains visible after handback.
- `GET /deliveries/outstanding?registerId=&courierId=&status=&from=&to=&after=&limit=30` is also available to
  FINANCE. Return `{items,next,totals,balancesAvailable:false}`. Items include id, pickup_id, pickup_number,
  register_id, warehouse_id, promised_at, status, courier_id, courier, in_courier_custody, goods_total,
  delivery_charge and quoted_total. Omit status for PLANNED, DISPATCHED, FAILED and REFUSED together. Supply
  one status including CANCELLED or RETURNED for that status alone. Dates filter the promised date inclusively.
  Totals include deliveries, with_courier, exceptions, quoted_total and delivery_charge across all matching
  rows before pagination. A quoted total is never a customer or courier balance.

List limits range from 1 to 100. Pass the previous page's next ID as after. An empty next ends the list.
