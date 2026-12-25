# Hybrid shop server (V126, Phase A step 3)

A shop server is a PC in a shop running this same release in shop-server mode (`app.edge.enabled=true`). The tills
of that shop open the shop server's address instead of the cloud's. While the internet works, the shop server
forwards every request to the cloud workspace, and the cloud stays the only source of truth. When the internet drops,
the tills keep selling through the shop server: it answers the V123 offline calls itself, holds the sales, and
forwards them in order with the tills' own keys when the cloud is back.

It builds on the V123 offline till contract ([`docs/security/OFFLINE_TILL.md`](../security/OFFLINE_TILL.md)): the
pack, receipt blocks, the idempotent import with its conflict codes, and the held-sale rule. The cloud review and
the daily reconciliation do not change.

## Architecture

```
 till browsers ──LAN──▶ shop server (same jar, app.edge.enabled)            cloud workspace
                        ├─ web app (packaged)                               ├─ /api/**  (users, as today)
                        ├─ /api/** gateway ── online: proxy ──HTTPS──────▶  │
                        │     offline: answers the offline calls locally    ├─ /edge-api/v1/** (device API)
                        ├─ queue (edge_sales), packs, blocks, unit claims   │     pair, heartbeat, pack,
                        ├─ ticker: pair, heartbeat, packs, forward ─HTTPS─▶ │     blocks, sales, syncs
                        └─ /edge/status, /edge/backup, queue backups        └─ shop_servers, syncs, watch job
```

| Part | Where | What |
|---|---|---|
| `ShopServerService`, `ShopServerController` | cloud, `lk.dexlanka.erp.pos` | Create, pairing code, revoke, list, detail; the `shop_servers` state key; the heartbeat watch job (`SHOP_SERVER_WATCH`) |
| `ShopServerEdgeService`, `ShopServerEdgeController`, `ShopServerEdgeSecurity` | cloud | The device API `/edge-api/v1/**` with its own stateless security chain |
| `EdgeService`, `EdgeGatewayFilter`, `HttpCloudLink`, `EdgeConfiguration` | shop server, `lk.dexlanka.erp.edge` | Link state, packs and blocks, the queue and forwarding, the LAN gateway, the health page |

There is no split brain. The shop server answers locally only while it cannot reach the cloud, and then only these
calls:

- `GET /api/pos/offline/pack` and `POST /api/pos/offline/blocks`: the register's pack, the shop server's own block.
- `POST /api/pos/offline/sales` and `POST /api/pos/offline/claims`: these are always local, so every offline sale of
  the shop goes through one ordered queue.
- `POST /api/pos/offline/status`.

Everything else answers 503 `CLOUD_UNREACHABLE`. The till treats that answer as "sell offline through the shop
server", not as "nobody there". `GET /api/health` stays local so the installation's own checks work without
internet.

The V127 PayHere notify path (`/api/public/payments/payhere/**`) is never taken or forwarded by a shop server: it
answers 404 `CLOUD_ONLY` whether the cloud is reachable or not. Payment links are made in the cloud, so PayHere only
knows the cloud's address (`docs/security/PAYMENTS.md`).

## The shift rule

Shifts are opened, closed and counted only while the cloud is reachable. During an outage, only selling continues.
This rule keeps one cash truth:

- The drawer count, the over/short and the Z report are computed once, by the cloud, from every sale.
- A shift counted in the cloud while its offline sales were still on the shop server is the V123 case. Those sales
  arrive later, are held (`SHIFT_CLOSED`), and a manager posts them without breaking the count or the daily
  reconciliation.
- The shop server never opens or counts a shift itself, so two systems never hold different expected cash for the
  same drawer.

During an outage, the tills sell into the shift that was open when the cloud was last reachable. A cashier with no
open shift gets 409 `NO_SHIFT` for receipt numbers. The rule's limit is that a shift cannot be opened or closed
during an outage.

## Numbers, stock and unit codes across tills

- **Receipt numbers.** The shop server keeps one V123 block of 900 numbers per register in the cloud (device
  `shop-<id>`, `shop_server_blocks`). It reserves a new block when fewer than 300 numbers are left. It hands each
  till device and user its own part of 100 numbers. A till numbers only from its own part (409 `OUTSIDE_RANGE`
  otherwise). The cloud accepts a forwarded sale from a block that is the till's own or the forwarding shop
  server's.
- **Unit codes.** Before numbering a sale with unit codes, the till claims them at the shop server
  (`POST /api/pos/offline/claims`). A unit claimed by another till's cart is refused with 409 `UNIT_TAKEN`. Each
  till's pack leaves out units claimed by other tills. A cart's claim lapses after 15 minutes. Once the sale is
  queued, the claim is bound to it until the cloud has the sale.
- **Stock.** Each till's pack shows availability shop-wide: the cloud's figure minus what the shop's queued sales
  took. As in V123, selling past it is allowed; the cloud flags `STOCK_SHORT`.

## Pairing and security

| Item | Rule |
|---|---|
| Pairing code | `dlsp1_<workspace and shop server>.<32 random bytes>`. Created by an ADMIN for one site, shown once (`null` on a replay), valid for 24 hours, usable once, and only while the shop server is `PENDING`. A new code replaces the old one. Only its SHA-256 is stored. It never appears in idempotency answers, the audit trail or logs. |
| Device credential | `dlss1_…`, returned by `POST /edge-api/v1/pair` once. The cloud keeps only its SHA-256 and compares hashes in constant time. On the shop server it is a file in the data folder (`credential`, owner-only on POSIX, the API service account only on Windows), never in the database and never logged. |
| Scope | Only `/edge-api/v1/**`. That path has its own stateless security chain: no session, no CSRF, no other route. On `/api/**` the bearer credential is ignored (401). It covers the registers of its own site only (404 otherwise). The workspace comes from the credential, and a credential naming another workspace is unknown there (401). A suspended workspace or a plan without POS is refused (403). |
| Revoke | Revoking takes effect at once: the hash is cleared and every call gets 401 `SHOP_SERVER_REVOKED`. The shop server's blocks are retired. Sales it still holds stay in its queue backups, and the owner sees how many there were (`queued_at_revoke`). A revoked row stays revoked (database trigger). |
| Transport | Shop server to cloud is HTTPS only (`http` is accepted only for a loopback cloud, in development). Redirects are not followed. The log shows the method, the path without its query, and the status. |
| Tills | Tills use normal user sessions. While the cloud is reachable, the cloud signs users in and checks roles and CSRF on every request. The shop server notes the sessions the cloud confirmed (`/api/auth/me` of its own workspace, a selling role) and their CSRF token (`/api/auth/csrf`), as SHA-256 only, kept 7 days from last use and forgotten at sign-out. During an outage it answers only those sessions, and a change also needs the session's CSRF token. A user deactivated in the cloud during an outage can still sell until the cloud is back. |
| Cookies | Cloud cookies come back without `Domain`. `Secure` is dropped only when the till reaches the shop server over plain HTTP: a till on the same PC, or a LAN without a certificate. Use the installer's LAN/TLS setup for tills on other PCs. |
| Database | `shop_servers` and its three companion tables have the V120 tenant policy and are workspace-level. The shop-server mode's `edge_*` tables are platform-owned: one installation serves one workspace, and these tables stay empty in the cloud. |

Threats considered:

- **A stolen shop PC.** Revoke it, and the credential stops at once. Its local queue holds sales and no passwords.
- **A leaked pairing code.** It expires in 24 hours, works once, and a pairing nobody expected shows in the list.
  Revoke that server and create a new one.
- **Another workspace's register.** Refused with 404.
- **A replay of a forwarded sale.** It gets the stored answer and no duplicate.
- **A till on the LAN without a session the cloud confirmed.** Refused with 401.
- **A cross-site request to the shop server.** No cookie is sent (SameSite) and no CSRF token is present.

## Sync and conflicts

- Each sale a till hands over is stored with the till's idempotency key and a hash of its body. A repeat with the
  same key returns the same answer. The same key with a different body gets 409 `KEY_REUSED`. A number already used
  gets 409 `OFFLINE_NUMBER_USED`.
- Forwarding runs in arrival order (`edge_sales.seq`), one run at a time, at every tick while the cloud is
  reachable, and right after a sale when it is online. Each sale goes to the V123 import as its cashier, with the
  till's key.
- A sale the cloud refuses (4xx) is kept as `REFUSED` with the reason; its claims are released and the run goes on.
  No answer, or 401, stops the run, and the rest waits.
- The run ends with `POST /edge-api/v1/syncs`. The cloud counts posted, flagged and held sales and records the run,
  for example "37 offline sales synced, 2 need review". A replay is idempotent, and sales the cloud already had
  read "already synced".
- Flagged and held sales go to the V123 **Offline sync review**, unchanged.

## Owner visibility

- **Point of sale → Setup → Shop servers** lists each shop server with:
  - its site, status ("Online · heard 1 min ago", "Offline since 10:42", "Waiting for pairing", "Revoked");
  - its computer and version, the sales waiting, and the last sync;
  - an "Update shop server" badge when the cloud needs a newer version;
  - sync history and the receipt blocks it holds.
- **Attention centre** (`shop_servers` state key; ADMIN, SALES, FINANCE) raises:
  - "Front shop server offline since 10:42 · 37 sales waiting" (red);
  - "37 offline sales synced, 2 need review" for a day after the run (amber);
  - "Update shop server …" (blue).
- **Business overview** shows a "Shop servers" badge with the worst state in one line.
- **Offline detection:**
  - The shop server sends a heartbeat every 30 seconds (every tick while offline).
  - Each heartbeat schedules a watch job 3 minutes and 5 seconds after it.
  - A watch that finds the server silent marks it `OFFLINE` from its last heartbeat and audits `SHOP_SERVER_OFFLINE`.
  - The next heartbeat audits `SHOP_SERVER_ONLINE`.
- **Outbox events** `SHOP_SERVER_OFFLINE` and `SHOP_SERVER_SYNCED`, with every other shop-server audit, land in
  `outbox_events`.
- **Owner alert (V124):** the outbox consumer `NOTIFICATIONS_SHOP_SERVERS` turns `SHOP_SERVER_OFFLINE` into the owner
  event "Shop server offline" (`OWNER_SHOP_SERVER_OFFLINE`), sent to the owner's phone or e-mail on the channels an
  administrator switches on in Administration → Notifications (off by default; templates in English, Sinhala and
  Tamil). One message per outage and channel; none if the server is back or revoked before delivery.
- **On the shop server:** the `/edge/status` page (and `/edge/status.json`) shows the cloud link, the queue, the
  registers, refused sales, recent runs and the update notice.

## Operations

- **No automatic update.** The cloud's `app.shop-server.min-version` (`SHOP_SERVER_MIN_VERSION`) only marks older
  shop servers "Update shop server", in the cloud and on `/edge/status`. An old shop server keeps selling and
  syncing. Update it with the normal installer when convenient.
- **Queue backups.**
  - Every 15 minutes the unforwarded sales, with their keys, go to `<data>/queue-backups` (the newest 20 files are
    kept).
  - `GET /edge/backup` downloads the same backup, only on the shop server itself.
  - The files hold sales data and no secrets, and the folder belongs to the API service account.
- **The local database** is the installation's PostgreSQL, so the V35 encrypted backups apply when the owner's
  public key is installed.
- **Replacing a shop PC:**
  1. Revoke the old shop server.
  2. Create a new one for the site.
  3. Install with its code, or run `Set-ErpShopServer.ps1 -PairingTokenFile …` on a reinstalled PC.

## Installer

The Windows installer's installation-type page offers **Install as shop server**. It asks for the cloud workspace
address (`https://…`) and the pairing code; no administrator email is needed.

- The wizard passes the code through a file in its private temporary folder and deletes it after the run.
- `Install-ErpServer.ps1 -ShopServer -CloudUrl … -PairingTokenFile …`:
  - writes `app.edge` into `dexlanka.json`;
  - stores the code in `keys\api\app.edge.pairing-token`, read by the API's config tree;
  - creates `edge\`, which only the service account can modify.
- The wizard installs for this PC only (loopback). For tills on other PCs, run `Install-ErpServer.ps1` with the LAN
  parameters and a certificate (V44), so the tills reach it over HTTPS.

Settings, all under `app.edge`:

| Setting | Meaning |
|---|---|
| `enabled` | Turns on shop-server mode |
| `cloud-url` | The cloud workspace address (HTTPS) |
| `pairing-token` | The one-time pairing code (a config-tree file) |
| `data-dir` | The credential and the queue backups (required; the installer uses `<DataRoot>\edge`) |
| `tick` | The ticker interval (default `PT10S`) |

## Setting up a real shop

1. In the cloud workspace, check that the plan includes POS, the shop's site and its registers exist, and cashiers
   are assigned.
2. Choose the shop PC: always on, wired to the router. For tills on other PCs, it needs a fixed LAN address and a
   certificate the tills trust (the shop's own or a local CA), installed per the V44 LAN instructions.
3. An administrator opens **Point of sale → Setup → Shop servers → Add shop server**, picks the site, and copies the
   pairing code. It is shown once and valid for 24 hours.
4. On the shop PC, run the installer and choose **Install as shop server**, or run `Install-ErpServer.ps1 -ShopServer`
   with the LAN parameters. Enter the address and the code.
5. Open `/edge/status` on the shop PC: it shows "Online" with the workspace and registers. In the cloud, the shop
   server shows "Online".
6. On each till, open the shop server's address (e.g. `https://shop-server.local:8443/`), sign in as usual, open the
   shift, and let the offline pack download ("Offline ready").
7. Test once: unplug the router's internet line, sell one cash sale on two tills, plug it back in, and check
   "2 offline sales synced" in the cloud.
8. Install the owner's backup key, so the shop PC's database is backed up too.

## Known limits

- Shifts are opened and counted only while the cloud is reachable.
- A till opened during an outage with the offline unlock code (V123 offline start, no sign-in) sells from its own
  pack on its own. Its unit codes are not claimed at the shop server, and it syncs when the till next signs in.
- If the pairing answer is lost on the way (the code is spent but no credential was saved), revoke that shop server
  and create a new one.
- One shop server per site. Tills of one register all go through it.
- The till's app-shell worker and offline unlock code need HTTPS (or the same PC), as in V123.
