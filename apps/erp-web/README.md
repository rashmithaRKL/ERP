# DexLanka Manufacturing Pro: web app

React 19 + TypeScript + Vite. The UI talks to the Spring Boot API in `services/erp-api` through the Vite dev proxy (`/api` → `127.0.0.1:8080`).

## Source layout

```text
src/
  main.tsx              providers (react-query, router, motion) and global CSS imports
  styles.css            global styles (class names are shared by every page; do not rename)
  app/
    App.tsx             session gate (login, password change, two-step sign-in and workspace selection)
    WorkspaceShell.tsx  sidebar, header, page heading, <Routes>, toast and shared dialogs
    ScopedWorkspace.tsx warehouse-scoped inventory for accounts with site or warehouse restrictions
    routes.tsx          the page registry (single source for navigation, headings and routes)
    lazyPage.tsx        lazyPage() code-split pages and preloadWhenIdle()
    PageLoader.tsx      PageSkeleton (data and chunk loading) and PageErrorBoundary
    workspace.tsx       useWorkspace() / useStateData(): session, shared data and action helpers
    CommandPalette.tsx, AttentionCenter.tsx, ProfileDialog.tsx, HelpDialog.tsx, Login.tsx
  pages/                one component per route (OverviewPage, SalesPage, ...), each its own lazy chunk
  features/<domain>/    domain pieces shared by several pages (order drawer, BOM editor, form openers, ...)
  components/           generic UI: Badge, Empty, Overlay, FormDialog + field helpers, Panel, Progress, Stat, Table
  motion/               motion constants, MotionProvider, PageTransition, Tabs, motion.css
  lib/                  api.ts (request/session/token, payload types), format.ts (fmt, money, date, humanizeText,
                        codeLabel, csv, ...) with format.test.ts, rows.ts
```

## How to add a feature page

1. **Create the tenant page** in `src/pages/MyPage.tsx` with a default-exported component. Keep the file to the component (put exported helpers in `features/<domain>/`) so Fast Refresh keeps working.

   ```tsx
   import { useQuery } from '@tanstack/react-query';
   import { useWorkspace } from '../app/workspace';
   import { Panel, Table } from '../components';
   import { request } from '../lib/api';
   import type { Row } from '../lib/api';
   import { money } from '../lib/format';

   export default function MaintenancePage() {
     const { can, postForm } = useWorkspace();
     const plans = useQuery({ queryKey: ['maintenance', 'plans'], queryFn: () => request<Row[]>('/maintenance/plans') });
     return (
       <Panel title="Maintenance plans" subtitle="Preventive work per machine">
         <Table rows={plans.data || []} search columns={[{ label: 'Machine', key: 'machine' }, { label: 'Cost', render: (r) => money(r.cost) }]} />
       </Panel>
     );
   }
   ```

2. **Register it** with one entry in `src/app/routes.tsx`. The sidebar, favorites, command palette, breadcrumb, page heading and `<Routes>` are all derived from this array. Pages are code-split: declare the page with `lazyPage` next to the others (never import a page statically, or it is pulled back into the entry chunk):

   ```tsx
   const MaintenancePage = lazyPage(() => import('../pages/MaintenancePage'));
   // …
   {
     path: '/maintenance',
     label: 'Maintenance',            // nav, breadcrumb, title and CSV file name
     icon: Wrench,                    // lucide-react icon
     roles: ['ADMIN', 'PLANNER'],     // who sees it in navigation (omit for everyone)
     group: 'MANUFACTURING',          // sidebar section from navGroups, or null to keep it out of the main nav
     page: MaintenancePage,
     description: 'Keep every machine ready for the next run.',
     exportRows: (data) => data.machines,   // optional: rows for the heading's Export button (default: orders); may be
                                            // async (fetch the page's own endpoint) or null (no Export button)
     action: { label: 'New plan', roles: ['PLANNER'], run: (ws) => createPlan(ws) }, // optional heading button
   },
   ```

   The tenant route's module comes from the shared catalog at
   `services/erp-api/src/main/resources/entitlements/modules.json`. Navigation checks both role and module.
   A URL for an excluded module shows **Not included in your plan** without mounting the page.

   The shell renders the page heading, demo ribbon and context bar (period selector) above your component, and only renders your component once `/api/state` has loaded. Your page starts with the content below the context bar. A full-screen terminal page (only `/pos`) sets `terminal: true`: the shell then keeps the `<h1>` for screen readers only, leaves out the heading, demo ribbon, context bar and footer, collapses the sidebar to the compact rail from 600 px, and lets the page's root fill the viewport below the top bar (a flex column: give the root `flex: 1; min-height: 0`).

   **Lazy loading.** Each page is its own chunk. The current page's chunk downloads while the session and `/api/state` load; afterwards the shell preloads the pages the role can open, one at a time while the browser is idle (skipped with Save-Data). Hovering or focusing a sidebar/favorite link, or a page in the command palette, preloads that page immediately (`preloadRoute(path)`). A page whose chunk has loaded renders synchronously; otherwise the routed area shows `PageSkeleton` (it fades in after 140 ms, so fast loads never flash it). If a chunk cannot be downloaded (offline, a new release replaced the hashed files) or the page throws while rendering, `PageErrorBoundary` shows a "Try again / Reload" panel inside the shell instead of a blank screen; it resets on navigation. Feature CSS is imported once in `main.tsx` (before `styles.css`), so the stylesheet cascade does not depend on which page loaded first; import a new feature stylesheet there too.

## Session boundaries

`App` completes account gates from `/api/auth/me` before mounting a surface (`app/session.ts`). Tenant sessions
get the workspace shell and its `/api/state` query, or the V37 warehouse-scoped inventory when `warehouseScoped`
is set. Platform operator sessions open `/operator`, where the console reads `/api/operator` endpoints. Switching
principal, workspace, role or warehouse scope clears cached queries from the previous session (see
"Super-admin console" below for the operator side). Tenant admin
subscription details are under **Administration → Subscription**. A trial expiry can make the workspace
read-only independently of the signed licence.

The public V97 activation page `/activate` (`pages/ActivationPage.tsx`, `features/activation/`) is the one path
`App` renders before and without a session: it does not read `/api/auth/me`, so opening an activation link never
starts a demo session. The token arrives in the fragment (`/activate#token=…`), is kept only in memory and is removed
from the address bar with `history.replaceState` on first render; a reload therefore shows the invalid-link message.

## Browser storage (MB-1f)

All browser storage is named in `src/lib/browserStorage.ts`. That helper opens `localStorage` for the app and POS
till. Only the offline write queue opens IndexedDB.
`src/lib/browserStorage.test.ts` scans the source tree and fails on a new key or a new caller. To add a key, add a
family or device key there, decide whether it survives sign-out, and add a row below.

**Rule:** only the signed-in account may keep scoped data in the browser. A scoped key is
`<prefix>:<tenant>:<user>[:<suffix>]` (IDs percent-encoded, so a `:` cannot shift the boundary). Everything scoped is
removed

- on sign-out, a demo persona switch and the operator sign-out (`endBrowserSession`, called after the server ended
  the session and before the page reloads);
- after `/api/auth/me` confirms a different account or workspace (`reconcileStorageOwner` in `App`). A 401 clears
  scoped account data before any automatic demo sign-in, including after a reload. A network or server failure
  preserves the data.

**Session caches** (`SESSION_KEYS`) are copies of the signed-in workspace's data that must be readable before
`/api/auth/me` answers, so their key has no owner segment. The value is `{tenant, user, value}`, and the copy is removed
whenever its account is not the one signed in: at every sign-out above, on a 401, for an operator, and when another
account or workspace signs in. A copy without a readable owner (the V110 bare theme) is never shown and is removed.

| Store | Key or name | Written by | Scope | Removed |
|---|---|---|---|---|
| localStorage | `dex-theme` | `app/App.tsx` | device | never (also styles the sign-in screen) |
| localStorage | `dex-locale` | `features/i18n/locale.ts` | device | never (also translates the sign-in screen) |
| localStorage | `dex-motion` | `motion/motion.tsx` | device | never |
| localStorage | `dex-app-style` | `app/platform.ts` | device | never (Settings → Appearance → App style) |
| localStorage | `dex-receipt-printer` | `features/pos/printer/printing.ts` | device | transport, printer identifier and paper width only. Reset with Use system dialog |
| localStorage | `dex-label-size` | `features/products/ProductLabelDialog.tsx` | device | never (the label printer size picked last) |
| localStorage | `dex-workspace-theme` = `{tenant, user, value}` | `features/branding/themeTokens.ts` (`useWorkspaceTheme`) | session cache | sign-out rule above, a 401, an operator, any other account |
| localStorage | `dex-favorites:<tenant>:<user>` | `app/workspace.tsx` | account | sign-out rule above |
| localStorage | `dex-shopfloor-work-center:<tenant>:<user>` | `pages/ShopFloorPage.tsx` | account | sign-out rule above |
| localStorage | `dex-import-mapping:<tenant>:<user>:<import type>` | `features/admin/imports/mapping.ts` | account | sign-out rule above |
| localStorage | `dex-pos-register:<tenant>:<user>` | `features/pos/api.ts` | account | kept at sign-out (see below) |
| localStorage | `dex-pos-till:<tenant>:<user>:<register>` | `features/pos/offline.ts` | account, register | kept at sign-out; removed when the sale completes or is refused |
| IndexedDB | `dexlanka-offline-queue`, store `jobs` (index on owner tenant and user) | `features/offline/store.ts` | account | kept at sign-out; removed when delivered or discarded |
| IndexedDB | `dexlanka-offline-till`, store `records`: `device`; `pack\|`, `counter\|`, `units\|`, `sale\|<tenant>\|<user>\|<register>…`; `unlock\|<tenant>\|<user>` (V123) | `features/pos/offlineTill/store.ts` | device id; the rest account and register | kept at sign-out; a sale is removed once the server confirmed it; pack, counter and unlock are replaced on the next refresh (the unlock code is a salted PBKDF2 hash that expires with the pack) |
| Cache Storage | `dexlanka-shell-<build id>` (V123) | `sw.js`, generated from `app/serviceWorker/shell.ts` | device | replaced by the next build's worker after the user's Reload |

Not storage: the `dexlanka-offline-queue` BroadcastChannel carries only the text `queue-changed`. The session and CSRF
cookies are set by the server (HttpOnly session); the web app writes no cookie and uses no `sessionStorage`. The V123
app-shell worker (production builds) keeps only the built files (index page, hashed scripts, styles, fonts, manifest,
icons) in Cache Storage so the app opens without a network; it never stores an `/api` response. The React Query cache is memory only and is dropped when the account, workspace or role changes. Ask
ERP conversations live in the chat panel's React state (gone on reload); the super-admin console keeps nothing in the
browser (operator session clock, step-up and activation links are memory only, see "Super-admin console").

The unscoped keys `dex-favorites`, `dex-shopfloor-work-center` and `erp.imports.mapping.<type>` were written before
MB-1f. Session reconciliation and sign-out discard these entries because the old keys cannot identify the account or
workspace that wrote them.

The sign-in page therefore always shows the default look: the V110 theme cache used to carry the last workspace's
theme there, which on a shared browser showed one workspace's branding to the next person. MB-2d brands the sign-in
page by host instead.

**What survives sign-out, and why.** Only pending point-of-sale work: the till record (cart and the pending payment
with its idempotency key; the Lock terminal dialog promises both stay for the next sign-in), the register pointer (so
the till holding the pending payment reopens on its register) and the IndexedDB write queue (V43). They stay bound to
the account that created them and are never sent under another:

- the till key contains workspace, user and register, and the till loads only the key of the signed-in account;
- every queue operation takes the owner and the index is `(tenant, user, id)`; an engine only drains its own owner;
- before each send the engine checks `/api/auth/me` against the saved owner (`verifyQueueSession`: another user,
  another workspace, an operator or an account gate holds the write for sign-in) and the request carries
  `X-Dex-Queue-Tenant` and `X-Dex-Queue-User`, which the API compares with the session (`QueuedWriteOwner`, 403
  `QUEUED_SESSION_REQUIRED`).

Consequences: favorites, the last work center, remembered import column mappings and other scoped preferences are
forgotten at every sign-out and session timeout by design. If they should persist they belong in a per-user server setting, not in the browser.

## Super-admin console (MB-0h, MB-0i)

`/operator` (`pages/OperatorPage.tsx`, lazy) is DexLanka's console: **Clients** (search, status, sections, users,
last activity; *Add client*), a client page (`?client=<id>&section=overview|modules|admins|branding|activity`),
**Packages** (subscription plans as reusable section sets) and the **Activity log** with *Verify chain*.

- Every operator call goes through `features/operator/api.ts` → `operatorRequest`. A 401 `STEP_UP_REQUIRED` opens one
  password + code dialog (`StepUpDialog.tsx`, shared by requests refused together) and repeats the request once with
  the same idempotency key (`stepUp.ts`; the dialog states the refusal's `stepUpValidMinutes`). `lib/api.ts` does not
  treat that 401 as a sign-out. `POST /operator/step-up` and `/operator/session/keep-alive` are sent without an
  `Idempotency-Key` (`request(…, { idempotencyKey: false })`).
- *Add client* is one `POST /operator/workspaces`, with `modules` only when sections are hand-picked. The list and
  the client page show the API's `modules`, `modulesSource` and `lastActivityAt`; a client's Activity tab asks the API
  for `GET /operator/audit?workspaceId=` (filtered before paging).
- Sections use the shared catalog's `requires` (`moduleCatalog.ts`, `ModulePicker.tsx`): ticking adds what a module
  needs, a module another one needs cannot be unticked, and a save shows added/removed/unchanged and sends
  `expectedRevision` (409 `STALE_REVISION` shows a reload banner). Group headings are the catalog's own `group`.
- Destructive commands use `ConfirmDialog` naming the client and the administrator, with an audited reason.
- The session clock (`session.ts`, `SessionGuard.tsx`) follows `/auth/me` → `session` (15-minute idle, absolute end)
  and warns one minute before; *Stay signed in* calls `POST /operator/session/keep-alive` (never on a timer: every
  operator request renews the idle period). The header shows `previousSignIn` (and this sign-in's
  `lastLoginAddress`). Sign-out clears the react-query cache. Nothing operator-related is stored in
  `localStorage`, and the activation link lives only in the dialog that shows it once.
- Tenant tabs can carry a `module` (Inventory transfers/warehouses and Administration → Site access are `WAREHOUSE`);
  `hasModule` treats a code the catalog does not list as included.

## Warehouse-scoped inventory (V37)

The session gate uses `/api/auth/me` → `warehouseScoped` to choose the workspace after sign-in requirements
are satisfied. Restricted accounts use `/inventory` with assigned warehouses, lots, the stock ledger and
cycle counts. The scoped workspace uses the inventory endpoints and their own query keys. The warehouse
response supplies the licence banner; together with the session's V42 `entitlements` (an ended trial) it sets the
read-only state for count commands. The full workspace owns
`/api/state`, the global search, exports and company-wide navigation.

Administrators see site details and warehouse membership in **Administration → Site access**. Use
**Administration → Users → Manage access** to grant an entire site or individual warehouses to a
non-administrator. Restricted mode with no grants gives an account an empty warehouse workspace.

## `useWorkspace()`

Shared state and helpers from `src/app/workspace.tsx`. The members pages normally use:

| Member | Purpose |
| --- | --- |
| `user` | Signed-in user (`role`, `name`, `tenant`) |
| `can(...roles)` | `true` for ADMIN or any listed role. `can()` means admin only |
| `allowed(roles)` | Exact role check without the implicit ADMIN (used for navigation) |
| `data` / `useStateData()` | The shared `/api/state` payload. `useStateData()` returns it non-null inside pages |
| `summary` | Derived lists and figures: `active` orders, MRP `shortages`, `pendingQc`, `output`, `scrap`, `yieldPct` |
| `days` / `setDays` | Reporting period from the header selector |
| `mutate(url, body?)` | POST, then refresh data and toast. `busy` is true while it runs. Disable buttons with `disabled={busy}` |
| `postForm(title, url, fields, description?, submit?)` / `openForm(spec)` | Open the shared form dialog |
| `notify(message)` | Toast. Text containing "success" or "downloaded" gets the success style |
| `refresh()` | Invalidate the `['state']` and `['order']` queries and the paged `['manufacturing']`, `['quality']` and `['reports']` lists |
| `openOrder(id)` | Open the manufacturing order drawer |
| `openBomEditor()` | Open the BOM revision editor |
| `search` / `setSearch` | Workspace text filter used with `filterRows()` from `lib/rows.ts`. It resets on navigation |
| `favorites` / `toggleFavorite(path)` | Favorite pages |

Members after the "Overlay state" comment in the `Workspace` type (`toast`, `form`, `orderId`, `actionError`, `bomEditor` and their closers) belong to the shell, which renders those overlays. Pages should use the helpers above instead.

Page-local UI state (selected tab, local filters) belongs in the page with `useState`. Each route remounts on navigation, so it resets the same way the shell's state does.

## Fetching data

- Use `@tanstack/react-query` with `request<T>(url, body?, idempotencyKey?)` from `lib/api.ts`. `request` prefixes `/api`, sends cookies, adds the CSRF header and an `Idempotency-Key` on POST, and throws an `Error` carrying the server's message.
- **New features call their own endpoints with their own query keys** (for example `['maintenance', 'plans']`). Do not grow `/api/state` or its `State` type: that payload is shared by every page and refetched after every transaction. The order drawer (`features/manufacturing/OrderDrawer.tsx`, key `['order', id]`) is the reference example.
- After a write, invalidate your own keys (`queryClient.invalidateQueries({ queryKey: ['maintenance'] })`). `workspace.refresh()` covers `['state']`, `['order']` and the V9 paged lists (`['manufacturing']`, `['quality']`, `['reports']`).
- V10 routings, shift calendars, skills and operations read through `features/routings/api.ts` (query keys `['routings']`, `['calendars']`, `['skills']`, `['operations']`; an order's operations use `['order', id, 'operations']` so `refresh()` covers them). Write with `useRoutingRequest()` (or call `invalidateRoutingData(queryClient)` after `request`), which refreshes all of them. Array-valued fields of a `Row` (`alternates`, `days`, `skills`, `weekday_list`) are read with `listOf<T>(row, key)`.
- V13 production schedule reads through `features/schedule/api.ts` (query key `['schedule', …]`; an order's projection uses `['order', id, 'schedule']` so `refresh()` covers it). Commands posted outside the page call `scheduleChanged(runId?)`, which `useScheduleSync` on the page turns into an invalidation and selects the new run. Times are shown in business time (Asia/Colombo) with `when`/`clock`/`dayLabel`. The Gantt is plain SVG (`features/schedule/Gantt.tsx`); `schedule.css` is imported by the schedule page and the shop-floor component, so its selectors are scoped to `sched-`/`gantt-` names.
- Keyset-paged lists with previous/next paging use `useCursorPage(key, path, filters, limit)` with `PageFooter` and `PageState` from `features/lists/cursorPage.tsx` (Manufacturing orders, Shop floor, Quality control, Costs & reports). The cursor stack resets when the filters change.
- Approve buttons follow the tenant's approval policy: `useApprovalPolicy('MANUFACTURING_ORDER' | 'PURCHASE_ORDER' | 'STOCK_ADJUSTMENT')` from `features/approvals/policies.ts` returns the approver roles (`GET /api/approval-policies`); pass them to `can(...)` and hide the button for the document's creator.
- Formatting helpers live in `lib/format.ts`: `fmt`, `num`, `money`, `date`, `text`, `today`, `labelState`, `codeLabel`, `humanizeText`, `csv`. Show audit action codes with `auditLabel()` from `features/audit/auditLabel.ts`.
- **Server-written prose** (audit/activity `detail`, e.g. `Gross value Rs. 72750.000000 exceeds the Rs. 50000.000000 approval threshold`) is displayed through `humanizeText(detail)`, never `text(detail)`: money after `Rs.` gets at most 2 decimals and no trailing zeros (like `money()`), other numbers are grouped and trimmed without rounding (`WIP 221301.740000` → `WIP 221,301.74`), and `UPPER_SNAKE`/status codes become sentence case (`MATERIALS_RESERVED → RELEASED` → `Materials reserved → Released`). Document numbers, lots, dates, times, barcodes and years are left alone. It is render-time only; stored audit text never changes.
- **Field, account and status codes as labels** use `codeLabel(code)`: `wip_cost` → "WIP cost", `estimated_cost` → "Estimated cost", `COGS` → "COGS". Acronyms (WIP, FIFO, MO, PO, SO, QC, BOM, GRN, GRNI, COGS, MRP, SKU, LKR) stay upper-case; extend `ACRONYMS` in `lib/format.ts` (shared with `auditLabel`). Do not title-case labels with CSS `text-transform: capitalize`; the `.capitalize` class now produces sentence case.
- **Status colours** for text, badges and chips come from the `--tone-green|blue|amber|red|gray|violet|teal` tokens in `styles.css`, which meet WCAG AA (4.5:1) on their tints, `--surface` and `--soft` in both themes. Status must always be readable as text too (a badge label, not only a dot or colour).
- **Theme tokens (V110, MB-3a).** A workspace's theme (`features/branding/themeTokens.ts`, loaded from `theme` in `/api/auth/me` by `useWorkspaceTheme` in `App.tsx`) overrides the custom properties in the first rules of `styles.css` inline on `<html>`, per light/dark mode, and sets `data-density`, `data-nav` and `data-sign-in` only for non-default choices. In new CSS use the tokens rather than literals: colours `--bg`, `--surface`, `--soft`, `--border`, `--text`, `--heading`, `--muted`, `--secondary`, `--focus`, the `--tone-*` status colours, `--nav-bg`/`--nav-text` (the sidebar only; `--sidebar` itself is not themed); `font-family: var(--font-body)` or `var(--font-heading)`; `font-size: calc(12px * var(--font-scale))`; `border-radius: var(--radius-xs|sm|…|2xl)` (3, 4, 5, 6, 7, 8 and 10 px at the default). The defaults are today's values, so a workspace without a theme renders as before; `themeTokens.test.ts` checks that the TypeScript defaults match `styles.css`.

## Forms: `FormDialog`

Describe the fields and let the shell render the dialog:

```ts
import { dateField, option, qtyField, selectField } from '../components';

postForm(
  'New maintenance plan',
  '/maintenance/plans',
  [
    selectField('machineId', 'Work center', option(data.machines, 'name')),
    { ...qtyField('cost', 'Estimated cost (LKR)'), min: '0' },
    { name: 'notes', label: 'Notes', type: 'textarea', optional: true },
    dateField,
  ],
  'Plans require a planner approval.',
  'Create plan',
);
```

`Field` supports `type` (`text` by default, or `number`, `date`, `email`, `password`, `textarea`), `options` (renders a `<select>`), `defaultValue`, `min`, `step`, `hint` and `optional`. The dialog keeps one idempotency key per opening, so retrying after an error cannot double-post. On success it calls `refresh()` and shows the success toast. For non-POST or multi-step flows, call `openForm({ title, fields, run: (values, key) => ... })`. For editors that need dynamic rows, write a dedicated dialog on top of `Overlay` (see `features/boms/BomDialog.tsx`) and render it inside an `<AnimatePresence>`.

### Multi-line documents: `LineItemsEditor`

`components/LineItemsEditor.tsx` is the controlled line editor used by the sales order editor (and meant for purchase orders): item picker, quantity (whole numbers for `pcs` items), unit price, optional discount %, display-only line total and running totals, add/remove rows with motion. Enter moves to the next line (adding one after the last), Ctrl+Delete removes the current line. Helpers (`newLine`, `lineNet`, types) live in `components/lineItems.ts`.

```tsx
const [lines, setLines] = useState<LineItem[]>([newLine()]);
<LineItemsEditor
  lines={lines}
  onChange={setLines}
  options={items.map((i) => ({ value: i.id, label: text(i.name), unit: text(i.uom) }))}
  itemLabel="Material"
  priceLabel="Unit cost"
  discount={false}
/>;
```

Send `lines.map(({ id, itemId, quantity, unitPrice, discountPct }) => …)` to the API; the server recomputes totals.

Optional `units={(line) => UnitChoice[] | undefined}` adds a unit picker to the quantity cell (bound to `line.unit`; the quantity step follows the chosen unit's `decimals`). The purchase-order editor (`features/purchasing/PurchaseOrderEditor.tsx`) feeds it the purchase units of `GET /items/{id}/units` (`purchaseUnits`) and the sales-order editor the sales units (`salesUnits`, V9); both rescale the unit price when the unit changes and show the base quantity.

## Tables: `Table`

```tsx
<Table
  rows={rows}
  search                                   // optional search box plus record count
  placeholder="Search plans…"
  onRow={(r) => openOrder(r.id)}           // optional clickable rows
  compact                                  // no pagination footer
  pageSize={8}
  columns={[
    { label: 'Plan', key: 'number' },      // a key makes the column sortable and renders row[key]
    { label: 'Status', key: 'status', render: (r) => <Badge value={r.status} /> },
  ]}
/>
```

Rows need a unique `id`. Give every column a `label` (it is the header, the `data-label` of each cell and the card label on phones); a column of row buttons may use `''`. Optional `label` names the table for screen readers. Headers have `scope="col"` and sorted columns expose `aria-sort`; rows with `onRow` are focusable and open with Enter or Space.

When a table is the text equivalent of a chart, keep pagination available if the data can
exceed one page. Keep sort values as numbers or ISO dates and format them in the cell renderer.

Layout is handled by the shared table layer (`Table.tsx` + `styles.css`), the same for every page and drawer:

- Inside dialogs and drawers, cells are tighter and headers, `.cell-stack` secondary lines, `.table-progress` captions and `.notes-cell` wrap, so document lines, receipts and returns fit a drawer at 1280 px.
- A table that is still wider than its container scrolls sideways with a sticky first column, a shadow on the scrolled edge and a fade on the edge with more columns; the scroll area becomes a focusable, labelled region only while it scrolls (keyboard users can scroll it with the arrow keys).
- At phone width (≤ 650 px) tables in dialogs and drawers stack into one card per row, each value labelled by its column header. Page tables keep horizontal scrolling with the sticky first column.

Wrap sections in `Panel` (`title`, `subtitle`, `action`, `className`). Use `Stat` inside a `motion.div` with the `stagger` variants for KPI rows, `Tabs` from `motion/motion.tsx` for filter tabs and drawer sections (WAI-ARIA tabs: one tab stop, Arrow Left/Right, Home and End move and select), and `Empty` for empty states.

## Scripts

Run from the repository root:

```sh
npm ci --no-audit --no-fund
npm run typecheck                    # tsc --noEmit
npm run build                        # tsc -b && vite build
npm run test -w apps/erp-web         # vitest run: unit tests next to the code (*.test.ts), e.g. lib/format.test.ts
npm run format -w apps/erp-web       # prettier --write "src/**/*.{ts,tsx}"
npm run format:check -w apps/erp-web
npm run dev                          # Vite on 127.0.0.1:5173 (needs the API on :8080; see the root README)
```

Build output: an entry chunk (shell, shared components, drawers opened from anywhere), vendor chunks `react` (react, react-dom, scheduler), `motion` and `charts` (recharts and its dependencies), and one chunk per page. `manualChunks` in `vite.config.ts` assigns vendor chunks by npm package; React has its own chunk because Rollup otherwise placed React internals in `charts`, which made the entry load the charts chunk eagerly. Keep every chunk under Vite's 500 kB warning, and check that `dist/index.html` preloads only `react` and `motion` (charts load with Overview and Costs & reports).

Prettier is configured in `.prettierrc` (`singleQuote`, `printWidth: 110`). CSS files are not formatted.

## Interface language (V32)

`features/i18n/LocaleProvider` supplies `useLocale()` and a typed `t(key)` function. Keep the English and
Sinhala entries paired when adding controls to the catalog. Use the locale module's `formatLocaleDate`
and `formatLocaleNumber` for new locale-aware display labels. The first pass covers app shell actions,
navigation group labels and the language picker in **Administration → Organization**.

## Shop languages (V135, B6a)

The shop screens show English, Sinhala (`si-LK`) or Tamil (`ta-LK`), chosen per device (`dex-locale`) on the sign-in
screen (`LanguageSwitcher`) and in the profile dialog. The shell messages keep their keys in `features/i18n/catalog.ts`
(English, Sinhala and Tamil for every key). The shop screens use their English wording as the key: `t('Open shift')`,
`t('{count} receipts', { count })`, so English needs no catalog and reads as before.

- **Catalogs**: `features/i18n/shop/si/*.ts` and `shop/ta/*.ts`, one file per area (common, shell, till, history,
  cakes, bake, waste, overview, notifications, branches, wholesale) plus `status.ts` (status codes such as `READY` or
  `IN_TRANSIT`, shown through `status(code)`). Each language is one lazy chunk loaded before the first render and on
  a switch (`loadShopCatalog`); English loads nothing. `ShopText` (`shop/keys.ts`) is the list of Sinhala keys and
  the Tamil files must satisfy it, so a new `t('…')` without both translations fails the typecheck. **Every Sinhala
  and Tamil entry needs a native speaker's review.**
- **Helpers outside a component** take a trailing `t: Translate = englishText` (and `locale?: Locale` for dates), so
  their callers and tests stay English unless the screen passes its own `t`. Label tables are typed
  `Record<string, ShopText>` and shown with `t(label)`. Text from the server or a shared table goes through
  `known(text) ?? text`: it is translated when the catalog has it and otherwise stays as sent, without counting as
  missing.
- **Dates**: `lib/format` `dateIn(value, locale)` and `dateTag(locale)`, `formatLocaleDateTime` for instants (Asia/Colombo).
  Money keeps `Rs. 1,234.00` in every language.
- **What is sent stays English**: void and cancel reasons, filters and codes. Customer-typed text and product names
  are never translated.
- **Printing**: receipts, returns, the drawer slip, the printer test, the baker's sheet and the dispatch and delivery
  notes are HTML printed through the browser (`printHtml`) with `<html lang>` and the system Sinhala and Tamil fonts
  as fallbacks; there is no raw ESC/POS anywhere, so nothing falls back to English.
- **Tests**: `features/i18n/shopTesting.tsx` `expectTranslated(locale, node, render, data)` renders a screen in
  Sinhala and Tamil, fails on a missing key (`onMissingTranslation`) and on any English word left on the page
  (`englishLeft`, which ignores the test data, codes, brand names and key caps), and checks the English render still
  shows English. `shopCatalog.test.ts` checks key parity, placeholders, script, one area per key and the stylesheet.

## Site and warehouse access (V37)

Administrators manage site metadata in **Administration → Site access** and user grants in
**Administration → Users**. A warehouse-scoped account loads the assigned inventory workspace
and its own inventory requests. The same password-change and two-step sign-in gates apply
before either workspace loads.

## LAN write queue (V43)

An open tenant workspace keeps eligible saved writes on the same browser using IndexedDB.
Use **Write queue** to see pending or rejected entries. The API keeps authoritative state and
confirms a replay under the account that saved it. Reloading while the server is reachable
restores that account's queue. The scoped inventory workspace supports count entries in the
same queue.

## Customer invoice PDF (V61)

Open an issued invoice in **Receivables → Invoices** and choose **Print / Save PDF**.
Select **Save as PDF** in the browser print dialog for an A4 copy. The copy shows the
recorded line amounts and tax components, the invoice and due dates, and (V100) the
company name, customer billing details, tax ID and line tax codes and rates as posted.
Draft and cancelled invoices stay in Receivables for internal review.

## Document snapshots (V100, MB-27b)

Posted customer invoices, credit notes, receipts, supplier invoices and POS sales and returns
carry a `snapshot` of the party, seller, register and lines as posted (`docs/api/API.md`,
"MB-27b document snapshots"). Their drawers, prints and reprints read those details through
`features/documents/snapshot.ts` (`withSnapshotParty`, `withSnapshotLines`,
`withSnapshotRegister`), never from live partner, item or company records; drafts have no
snapshot and keep live data. `SnapshotNote` adds a plain note when the snapshot was backfilled
for a document posted before V100 or when the partner's details have changed since. Lists and
statements show current partner details by design.

## Item sourcing and reorder (V111, MB-6d)

`features/sourcing/` holds the web side of `docs/api/API.md`, "MB-6d item suppliers and reorder". The item drawer's
**Suppliers & reorder** tab (ADMIN, PLANNER, WAREHOUSE) reads `GET /api/items/{id}/sourcing` (query key
`['items', 'sourcing', id]`, refreshed by the item master sync) and edits supplier links with the preferred flag and
per-warehouse min / reorder point / max (PLANNER or WAREHOUSE), plus substitutes, compatibility and the lifecycle
status (PLANNER). **Inventory → Reorder** shows the suggestions grouped by supplier (needs the `SALES_PROCUREMENT`
module; key `['purchasing', 'reorder-suggestions', filters]`, so `invalidatePurchasing` refreshes it) with one
**Create draft PO** per group (`draftOrderFor` builds the `POST /api/purchases/orders` body), and every stock level.
The server returns at most 500 suggestion lines; the tab says when `truncated` is set, and shows a line's
`link_warning` and an `ALTERNATE` supplier under the item. Lifecycle refusals on purchase, sales and till screens are
the server's 409 `detail` (no separate pre-warning); the replenish dialog names any items the server `skipped`.
## Serial numbers and warranty (V112, MB-6b)

`features/serials/` reads and writes `/api/serials` (`docs/api/API.md`, "MB-6b serial numbers and warranty").
**Inventory → Serials** has the warranty lookup by exact serial/IMEI, the lots awaiting serials (register them by
scanning) and every unit with search, status and warehouse filters; a unit opens `SerialDrawer` (history, sales,
warranties, inspection and warranty-customer actions). The item drawer's **Serials** tab edits tracking, format and
warranty terms. `SerialEntryDialog` is the one scan/type/paste dialog (count must match the quantity, format and IMEI
check-digit feedback, optional server check per serial); transfers (`TransferSerials` in the transfer drawer), till
lines (`CartLineSerials`, `CartSerialFactors`; tracking comes from the till row, and `cartProblem` asks for one serial
per base unit, quantity × the selling unit's factor, before checkout) and returns (`ReturnLineSerials`, prefilled
from the receipt line's `returnable_serials`, the same serials sent to the quote) only render these components.
Serial queries share the `inventory` query prefix.
