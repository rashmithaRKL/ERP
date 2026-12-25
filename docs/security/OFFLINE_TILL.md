# Offline till (V123): design and threat model

The till keeps selling when the internet or the server is down. This page says what the browser keeps, what the server
trusts when the sales arrive, and what is deliberately not possible offline. API: `docs/api/API.md`, "V123 offline
till". Tables: `docs/database/MODEL.md`, "Offline till".

## What happens

1. **While online** the till downloads an **offline pack** (`GET /api/pos/offline/pack`) on opening, every five
   minutes and after each sync: the register's settings, the caller's own open shift, cash and card methods, every
   item sold at the till with its price at the business date, tax rate and barcodes, the units in stock with their own
   codes (V122), and this device's **block of 200 offline receipt numbers** (`<prefix>-O-000201…`). A block is
   reserved (`POST /api/pos/offline/blocks`) when the device has none or fewer than 50 numbers left. Blocks of one
   register never overlap (database check), are tied to the user and the device id that reserved them, and a new block
   retires the device's previous one for that user. The till shows "Offline ready · updated N min ago".
2. **Offline** (the browser reports no network, a request fails without an answer, a gateway error or a timeout) the
   till switches to offline selling with a banner. It prices from the pack, numbers the receipt from its block,
   prints at once ("OFFLINE SALE · WILL SYNC") and saves the sale on the device with its own idempotency key. The
   counter moves before the sale is saved: a crash leaves a gap the block explains, never a reused number.
3. **Back online** the waiting sales go to `POST /api/pos/offline/sales` oldest number first. A sale leaves the device
   only when the server confirmed it (posted, flagged or held). No answer, a server fault, an expired sign-in or a
   rate limit stops the run and keeps the rest; a refusal (4xx) keeps the sale on the device as "refused" and shows
   it to the cashier.
4. **On the server** an imported sale is checked and posted like an online sale (`PosSaleService.sellOffline`, the
   same stock, ledger, tender and audit path) with its offline number, the time it was rung up and the cashier.
   Anything that differs from online selling is **flagged, never dropped**, and listed in **Offline sync review**
   (Point of sale → Sessions).

| Situation | What the server does |
|---|---|
| Price changed since the pack | Charges the till's price (the customer paid it), flags `PRICE_CHANGED` |
| Would have needed a supervisor approval (price override, discount above the limit) | Flags `APPROVAL_SKIPPED` |
| Item switched off, payment method switched off, register switched off | Posts, flags `ITEM_INACTIVE` / `METHOD_INACTIVE` / `REGISTER_INACTIVE` |
| Not enough stock on record | Issues what is free, flags `STOCK_SHORT` (stock never goes negative; the manager counts and adjusts) |
| A unit code sold elsewhere meanwhile | Uses another unit of the same product in stock, flags `UNIT_ALREADY_SOLD`; holds the sale when none is left |
| Device clock outside the shift (15 minutes' grace) | Flags `DEVICE_CLOCK`, keeps the time within the shift |
| The shift was already counted (closed or in review) | **Holds** the sale (`SHIFT_CLOSED`). A manager posts it into its own shift at its business date: its cash settles the counted over (`CASH_OVER_SHORT`), so the shift's count, variance and the daily reconciliation stay balanced; or closes it with a note |
| Anything else that cannot post | Holds it (`NOT_POSTED` with the reason) |

## What the browser keeps

IndexedDB database `dexlanka-offline-till` (`features/pos/offlineTill/store.ts`), every record keyed by tenant, user
and register: the pack, the receipt counter, the units sold offline, the waiting sales and the unlock code. Nothing is
kept for another account; sales are kept at sign-out until the server confirmed them. The app-shell worker keeps only
the built files in Cache Storage and **never stores an `/api` response**. No password and no session token is stored.

**Offline unlock code.** When the app starts without a connection there is no sign-in. A cashier who set an offline
unlock code on this device (on the till, while online) can open the offline till with it. The device keeps a salted
PBKDF2-SHA-256 hash (150 000 iterations, 16-byte random salt); the server never sees the code. Five wrong codes lock
it (a new code is set online); it expires with the pack (24 hours after the last refresh). WebCrypto needs a secure
context, so the unlock code and the app-shell worker work over HTTPS or on localhost only; on plain HTTP on a LAN
address the app still works online, and a till that loses the connection mid-shift still sells offline.

## Threats and answers

| Threat | Answer |
|---|---|
| A forged or edited sale is sent to the sync endpoint | The caller must be signed in (session, CSRF) as a till role. The block must be the caller's own on that register and device (else 404), the offline number inside it and spelled as the block's series (else 409); the shift must be the register's and the caller's own. Prices, tax, totals and stock are recomputed by the server; a total that differs from the till's is repriced at the till's prices only with a flag, and refused when it still differs. Tenders are cash or card only. |
| The same sale is sent twice (retry, two tabs) | Idempotency key per sale (`pos-offline-sale:<register>`); the same body replays the stored answer. An offline number is unique per workspace (database index): another body with a used number is 409 `OFFLINE_NUMBER_USED`. |
| Two devices or a reinstalled browser use the same numbers | Blocks never overlap per register (database guard); a new block retires the device's previous one; the server keeps the last number reported per block. |
| A cashier deletes sales from the device to hide cash | Numbers are gap-checkable: Offline sync review lists each block with numbers used (as last reported), sales received and sales waiting on the till; the Z report and the Sessions queue show offline sales and those waiting. |
| A stolen or shared device | Offline selling needs the unlock code (5 attempts, 24-hour expiry). It can only add sales to the cashier's own open shift, which a manager reviews; it cannot refund, void, pay out or change anything. |
| Another workspace's or user's data on a shared device | Every record is keyed by tenant and user; the sync endpoint checks the register, shift and block belong to the caller's workspace (RLS on both tables, V120). |
| A stale app version swaps in mid-sale | The new build waits; the page shows "A new version … reload" and swaps only when the user clicks Reload. |
| Business data cached by the service worker | The worker passes every `/api` request through and caches only the built files. |

## What is blocked offline, and why

| Blocked | Why |
|---|---|
| Bank transfer, credit / on-account, cash on delivery | Checked against the bank, the customer's credit limit or a courier on the server |
| Cake orders and pickups, made-to-order items | Need the order book and deposits on the server |
| Returns, refunds, exchanges | Need the original receipt and what was already returned |
| Supervisor approvals beyond the cashier's limit | The approval PIN is checked by the server (discounts within the register's limit are allowed) |
| Removing lines, clearing the cart, parked bills | Every removal is a logged void online |
| New or named customers | Customer records are created on the server |

The till names the reason when one of these is tried offline (`OFFLINE_BLOCKED` in `features/pos/offlineTill/core.ts`).

## The hybrid shop server (V126)

Built on this contract: [`docs/deployment/SHOP_SERVER.md`](../deployment/SHOP_SERVER.md). A shop server holds its
own block per register (900 numbers, reserved in the cloud), hands each till 100-number parts of it, accepts the
tills' sales on the LAN with the same checks, claims unit codes across the shop's tills, and forwards the sales
through its device API (`/edge-api/v1/sales`) into the same import, in order, with the tills' keys, so the cloud's
review and reconciliation stay unchanged.
