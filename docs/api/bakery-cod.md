# V107 cash on delivery (draft)

Proposed additions under `/api/pos`. Keep the [existing POS contracts](API.md) and payload hashes intact.
One V89/V106 pickup owns the cart, reservation, advances and sale history. A delivery covers only quantities that
remain after any earlier collection. Delivery status,
customer payment and courier settlement change independently. Accountant approval of posting
events, mappings, fees, recognition and taxes is pending. Block unconfigured financial transitions.

## Commands

All paths below use POST. Require CSRF, `Idempotency-Key`, tenant and register/warehouse scope
on every linked record and replay. Proposed access is ADMIN or SALES for operations, ADMIN for
settlement and reversals. Use opaque IDs, money to cents and Asia/Colombo business dates.
Return `{id, deliveryIds, saleId?, journalIds[]}` with the immutable command result.

| Path | Body and effect |
|---|---|
| `/deliveries` | `{pickupId, recipient, phone, address, instructions?, promisedAt, deliveryCharge, expectedTotal}` creates one PLANNED delivery on an open pickup. Recheck total including the customer charge. Block competing till completion, expiry and cancellation while assigned. |
| `/deliveries/{id}/dispatch` | `{courierId, tracking, handedOverAt}` moves PLANNED to DISPATCHED. Transfer reserved goods to courier custody once, retaining line and lot identity. |
| `/deliveries/{id}/outcomes` | `{status, occurredAt, proofRef?, reason?}` accepts DELIVERED with confirmation or FAILED / REFUSED with reason from DISPATCHED. A failed attempt may retry with the same courier using `{status: "DISPATCHED", occurredAt}`. Keep custody until confirmed delivery or physical return. |
| `/deliveries/{id}/returns` | `{reason, lines:[{pickupLineId, quantity, disposition}], returnId?}` receives failed/refused goods into saleable stock or quarantine. Check quantities against custody. Mark RETURNED only on full receipt. For delivered goods link the existing POS return and its stock movement once. Preserve refund approvals and tender controls. |
| `/deliveries/{id}/collections` | `{courierId, collectedAt, reference, payments:[{methodId, amount, reference?}]}` records verified customer payments at handover or after delivery. Assign each payment an ID and custodian. Permit repeated partial collections up to the locked balance. |
| `/courier-remittances` | `{courierId, date, reference, bankAccountId?, sessionId?, net, allocations:[{collectionId, gross, fee}]}` settles one courier across collections. Require a verified bank destination or actual cash handover to an authorized open till. Allow multiple remittances per collection. |
| `/courier-remittances/{id}/reverse`, `/deliveries/{id}/collections/{collectionId}/reverse` | `{date, reason}` appends a linked reversal. Reverse dependent allocations first. Never delete posted history. |

## Balances and receipts

- Apply eligible advances once. Customer due equals the server total less credits, allocated
  advances and confirmed payments, adjusted for reversals and refunds. Show credits owed separately.
  Exclude pending or failed payments. A failed delivery never implies a refund or cash receipt.
- Only courier-held payments increase courier outstanding. Direct bank or card payments reduce
  customer due once verified. Remittances reduce courier outstanding by allocated gross only.
  Each gross must be positive and within remaining custody. Require `0 ≤ fee ≤ gross` and
  `net = sum(gross − fee)`. Keep courier fees separate from the customer delivery charge.
- Dispatch and confirmation leave the drawer unchanged. Issue at most one sale and V100 receipt
  snapshot at the approved posting event. Reuse V103 print recovery. Never repeat stock issue,
  revenue or customer payment on remittance. Link each financial event to balanced journals
  through the existing ledger and enforce period controls.
- Lock affected orders and allocations, validate aggregate amounts and commit events, stock,
  journals and audit together. Replay identical requests. Return 409 for changed key use,
  conflicting transitions, over-allocation or duplicate scoped courier/provider references
  even under a fresh key. Retain V98 reference checks. Return 404 for foreign tenant IDs.

## Reads

`GET /deliveries/{id}` returns delivery detail, pickup and sale links, event history, payments,
allocations, reversals and balances. Restrict contact data to authorized delivery detail.
`GET /deliveries/outstanding?registerId=&courierId=&status=&from=&to=&after=&limit=` returns
`{items, next, totals}` across authorized registers. Include unsettled and exception rows even
after delivery or return. Report customer due, gross courier collections, fees, net remitted
and courier outstanding by delivery with totals over the full filtered set before pagination.
