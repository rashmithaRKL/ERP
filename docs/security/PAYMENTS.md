# Payments (V127): design and threat model

Phase B4 (plan MB-20c and MB-27d): PayHere payment links, LankaQR at the till and card terminal batches. **Sandbox and
test only.** No merchant account is configured, nothing in the code base calls PayHere or a bank, and the tests use
local stubs. This file is the threat model; the contract is `docs/api/API.md` (V127 payments) and the tables are in
`docs/database/MODEL.md`.

## What happens

1. **A payment link.** Staff press "Pay deposit online" on a cake order or booking without an advance (Point of sale →
   Pickups; also the pay-by-link of a cash-on-delivery order, for its whole total) or "Payment link" on a posted
   invoice. The API creates a `payment_intents` row (`CREATED`, provider `PAYHERE`) with the amount and currency, fixed
   for life, and returns `<public-url>/pay#<token>`.
2. **The customer's page.** `/pay` reads the token from the URL fragment, removes it from the address bar and posts it
   to `POST /api/public/payments/view`. The page shows the business name, what is paid (order or invoice number), the
   amount and the state, nothing else. The payer types their name, e-mail and phone in a form that posts straight to
   PayHere's hosted checkout with the signed fields; card data is typed on PayHere's page only.
3. **The notification.** PayHere posts the result to `POST /api/public/payments/payhere/notify` (server to server). The
   API checks the signature, then applies the result to the intent: `PENDING`, `SUCCEEDED`, `FAILED`, or a charge-back
   flag. On `SUCCEEDED`, and only then, it records a customer receipt into `ONLINE_PAYMENT_CLEARING`: a deposit becomes
   the order's advance (Cr `CUSTOMER_ADVANCES`), an invoice payment settles the invoice (Cr `ACCOUNTS_RECEIVABLE`).
4. **The payout.** When PayHere pays out to the bank, Finance records it (Point of sale → Online payments → Record
   payout): Dr bank (net), Dr `PAYMENT_PROVIDER_FEES` / Cr `ONLINE_PAYMENT_CLEARING` (the payments' total).
5. **A refund** is made in the PayHere portal, then recorded here with PayHere's refund reference: the invoice receipt
   is reversed, or the deposit's advance is refunded (its order closed first). The API never sends money.

LankaQR at the till: the bank method chosen in Administration → Payments shows an EMVCo dynamic code for the amount and
transfer reference. The cashier ticks "Paid" when the customer's banking app shows success; the sale completes with a
V118 bank transfer pending verification, and a `LANKAQR` intent follows that transfer (database triggers): verified →
`SUCCEEDED`, rejected → `FAILED`, expired → `EXPIRED`, refunded whole → `REFUNDED`. The ledger is V118's (the tender
posts to `POS_TRANSFER_CLEARING`, verification moves it to the bank).

Card terminal: the card tender may record brand and terminal ID besides V84's approval code and last four digits. At
day end the terminal's batch (total, count, batch number) is recorded per register (Point of sale → Card settlements)
and compared with the till's card tenders of the day less card refunds; a difference needs a note and the MB-27f daily
reconciliation flags it (`POS_CARD_SETTLEMENT`).

## Secrets and configuration

| Setting | Environment | Notes |
|---|---|---|
| PayHere merchant ID | `PAYHERE_MERCHANT_ID` | Shown in Administration masked to its last four characters. |
| PayHere merchant secret | `PAYHERE_MERCHANT_SECRET` | Environment only. Never logged, returned, stored in the database, audited or sent to the browser. Only its MD5 enters the checkout hash, computed on the server. |
| Mode | `PAYHERE_MODE` | `sandbox` (default) or `live`; anything else is "not configured" (fail closed). The demo profile never runs live; without credentials it runs a **simulated** sandbox (merchant `DEMO-SANDBOX`, a per-process random secret, no checkout URL, "Simulate a successful payment" on the page). |
| Link key | `PAYMENT_LINK_KEY` | Base64 of 32 random bytes. Blank = derived from `MFA_ENCRYPTION_KEY` under its own label (the API cannot start without that key). |
| Public address | `PUBLIC_URL` | The web app's https address used in links and as `notify_url`. Blank = the address of the request that issued the link. |

Administration → Payments shows the provider, the mode and the masked merchant ID only. The audit trail records payment numbers,
amounts and states, never a token, signature or secret.

## Signatures

PayHere's published scheme (**verify against PayHere's current documentation before going live**; there is no
official test vector, so `PayHereTest` checks the MD5 primitive against the RFC 1321 vectors and the formula against
an independent MD5 computation of the documented example's shape, merchant 1211149, order ItemNo12345, LKR 1000.00):

- Checkout hash: `upper(md5(merchant_id + order_id + amount + currency + upper(md5(merchant_secret))))`, the amount
  with two decimals and no thousands separator. The order id is the intent id; the amount and currency are the
  intent's.
- Notification `md5sig`: `upper(md5(merchant_id + order_id + payhere_amount + payhere_currency + status_code +
  upper(md5(merchant_secret))))` over the values exactly as posted. Compared in constant time.

MD5 is PayHere's choice. Its weakness (collisions) does not let an attacker forge a signature over chosen fields
without the merchant secret, which never leaves the server.

## Threats and answers

| Threat | Answer |
|---|---|
| **Forged notification** (someone posts "status 2" for an order) | Checked in this order, each before any database work of the next: provider configured; every field present and `merchant_id` ours; `md5sig` matches (constant time). Only then is the order's workspace looked up. A bad signature is 400 and writes nothing; an unknown order is 404 and writes nothing. CSRF protection is off for this one path only (a server-to-server form post); it carries no session. |
| **Replay and duplicate delivery** | Each notification has an event key (PayHere payment id and status). `payment_intent_events_provider_once` (unique per workspace) records it once: a repeat changes nothing and answers 200. The `SUCCEEDED` transition, the receipt and the journal entry happen once, under the intent's row lock. `payment_intents_provider_payment_once` stops one PayHere payment from paying two intents. |
| **Out-of-order delivery** | `apply` tolerates it: a pending or failed report after a success, or anything after a refund, is recorded as `IGNORED`; a success after a failure or after the link expired is accepted (the money was taken). The database trigger `protect_payment_intent` enforces the same transition table. |
| **Amount or currency tampering** (a payer edits the checkout form) | The checkout hash covers merchant, order, amount and currency, so PayHere refuses an edited form. A notification whose amount or currency differs from the intent's is `REJECTED`, flagged `AMOUNT_MISMATCH` and posts nothing. The intent's amount and currency can never change (trigger). |
| **Second payment of the same order** | One open link per order and per invoice (partial unique indexes). If a customer still pays twice (an old tab), the second payment posts nothing: it is `REJECTED` and the intent flagged `DUPLICATE_PAYMENT`, to be refunded in the PayHere portal. Money for an order closed meanwhile is kept as the customer's credit, flagged `ORDER_CLOSED`. |
| **Guessing or harvesting links** | The token is HMAC-SHA256 under the link key of the intent id and link version: 256 bits, 43 base64url characters. Only its SHA-256 is stored (`token_hash`), so a database copy does not reveal links. It travels in the URL fragment, which browsers never send to a server, a log or a `Referer`. Renewing a link raises the version, which retires the old token. An unknown, malformed or retired token is one 404 whatever the reason, and every page request (view and the demo's simulate) counts against a per-address limit (30 a minute) before the database is asked. |
| **Cross-workspace leakage on the public path** | The public lookups run without a session. Two reviewed `SECURITY DEFINER` functions (`workspace_of_payment_link`, `workspace_of_payment_order`, listed in `RLS.md`) return a workspace id only; the page and the notification then run inside that workspace's row-level security. The page returns business name, description, number, amount and state: no customer data, no other payment. `PosPaymentsTest` checks another workspace's token and order. |
| **The page posting elsewhere** | The Content-Security-Policy (packaged server and `infrastructure/docker/nginx.conf`) allows forms to post only to the app itself and PayHere's two checkout hosts (`form-action 'self' https://sandbox.payhere.lk https://www.payhere.lk`); scripts and connections stay `'self'`. The checkout address comes from the server's mode, never from the page. |
| **A notification sent to a shop server** | Payment links are made in the cloud, so the notify URL PayHere receives is always the cloud's (`PUBLIC_URL`, else the cloud's own address; a V126 shop server forwards the staff call, so the cloud never sees the shop's address). A V126 shop server refuses `/api/public/payments/payhere/**` itself with 404 `CLOUD_ONLY`, online or offline, and never relays it (`EdgeGatewayFilter`, `EdgeGatewayTest`). The customer's `/pay` page and its view call are forwarded like any other request. |
| **Card data in the ERP** | None is stored. PayHere is a hosted checkout; of its notification the API keeps the payment id, method (VISA, MASTER, …), amount, currency and status, and ignores any masked card number or card holder fields. The till keeps V84's approval code and last four digits, and V127's brand and terminal ID. |
| **Staff misuse** | Links: SALES, CASHIER, FINANCE and ADMIN (invoice links SALES, FINANCE, ADMIN). Refunds and payouts: FINANCE and ADMIN. Settings: ADMIN. Every change is a `payment_intent_events` row (append-only) and an audit event. Payouts are immutable; a refunded intent is final. |
| **A LankaQR "paid" that never arrived** | The cashier's tick is not a confirmation: the sale completes with the transfer pending, and Finance verifies it against the bank statement (V118). An unverified transfer expires to the loss account. |
| **Card batch hiding a void** | The daily reconciliation recomputes the till side for the day, so a void or return after the batch was recorded shows as a difference. |
| **The online cake order page (V131)** | A public page and its calls without a session (`PublicCakePortal`): the shop by its enabled page's slug or share-token SHA-256 (`workspace_of_cake_portal`), the status page by a status-token SHA-256 (`workspace_of_cake_request`); tokens are HMAC-SHA256 under the portal key and live in the URL fragment. The work runs in `TenantContext.call` with an empty security context, so a signed-in browser's session never acts for the visitor and no session is created. Limits per address (60 reads and 10 writes a minute, 5 requests an hour) and the shop's own hourly limit; a hidden field and a signed form ticket at least 4 seconds old stop form-filling scripts without a CAPTCHA. The server prices every request from the shop's list and refuses a different total; photos are recognised by their bytes and kept to 300 KB. The status page shows the customer's own request with the mobile number masked and nothing else. `OnlineCakePortalTest`, `CrossTenantHttpTest`, `PackagedWebTest`. |
| **A cake deposit paid before the shop accepted** | A deposit link exists only for an accepted request (`AWAITING_DEPOSIT`), one open link per request (`payment_intents_one_open_portal`), and the intent's request never changes (`payment_intent_portal_fixed`). A success books the cake order once (`PortalDeposits`); a success for a request cancelled or expired meanwhile is kept as the customer's credit and flagged (`ORDER_CLOSED`). A reported bank transfer is only the customer's word: Finance verifies it against a bank statement credit (V118 rules) before the cake is booked. |

## LankaQR: what is and is not built

The code is built from the merchant data the client's acquiring bank issues when it onboards the client to LankaQR:
account template tag (26 to 51), the network's globally unique identifier, the merchant ID, the merchant category
code, and the name and city the bank approved. **A real dynamic LankaQR needs that onboarding**; the demo uses
fictional values, which a banking app will not accept. The payload follows EMVCo merchant-presented mode (payload
format, point of initiation 11 static or 12 dynamic, the account template, MCC, currency 144, amount, country LK,
name, city, additional data with the reference and terminal labels, and the CRC-16/CCITT-FALSE checksum); `LankaQrTest`
checks the CRC against the standard check value and the EMVCo specification's worked example. **Verify the template
against the bank's onboarding pack before going live.**

Confirming a LankaQR payment automatically needs the bank's API (plan D13). It is not built: the cashier confirms what
the customer's app shows, and Finance verifies against the statement. The code is drawn in the browser by our own QR
encoder (`apps/erp-web/src/lib/qr.ts`, byte mode, level M), with no third-party library and no network call.

## Card terminals

No terminal integration (ECR) is built. `CardTerminalGateway` is the hook a bank's ECR or batch-report API would
implement so the batch is taken from the terminal (`source = TERMINAL`); the default answers nothing and the batch is
typed from the slip.

## What the owner must do before going live

1. Open a PayHere merchant account (business registration, bank account), and in the PayHere portal allow the
   domain of `PUBLIC_URL`. Set `PAYHERE_MERCHANT_ID`, `PAYHERE_MERCHANT_SECRET` and `PAYHERE_MODE=live` in the API's
   environment (a secrets store, never a file in the repository), `PUBLIC_URL` to the https address, and
   `PAYMENT_LINK_KEY` (`openssl rand -base64 32`).
2. Test end to end in PayHere's sandbox with a sandbox merchant first (`PAYHERE_MODE=sandbox`), including a refund and
   a payout, and check the signature scheme against PayHere's current documentation. The app sends
   `Referrer-Policy: same-origin`, so PayHere receives no `Referer` from the pay page; confirm PayHere accepts that
   for the allowed domain. The notify URL (`<PUBLIC_URL>/api/public/payments/payhere/notify`) must be reachable from
   the internet over https.
3. Ask the acquiring bank to onboard the business to LankaQR and enter the merchant data it issues in Administration →
   Payments; scan a test code with a banking app before using it at the till.
4. For automatic LankaQR confirmation or terminal batch import, ask the bank for an API (D13), then implement the
   provider or `CardTerminalGateway`.
5. Turn on payment links in Administration → Payments and choose the deposit percentage.
