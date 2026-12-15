# Multi-business, white-label ERP — master plan

Owner goal (15 December 2026): one DexLanka system that **any kind of business** can use — coffee shops, bakeries,
manufacturers, warehouses and distributors, grocery shops, supermarket chains, mobile phone shops, repair shops and
others. Every client signs in with their own credentials and sees **their own system**: their name, logo, colours,
fonts, products, images, features and data, with nothing from DexLanka or from other clients visible.

This file is the single plan shared by the **two Claude Code accounts and the Codex account**. Keep it current:
update the status table in section 9 whenever a phase is reserved, started or delivered. The usual rules in
`AGENTS.md` (reserve the migration slot on `main` first, one branch per slot, merge in migration order) still apply.

---

## 1. What the client experience must be

1. The client opens **their own address**, for example `cafe-aroma.dexlanka.lk` or their own domain `erp.cafearoma.lk`.
2. The **sign-in screen is already theirs**: their logo, name, colours and background. DexLanka appears nowhere (except an optional
   small "powered by" line that the platform owner can switch off per plan).
3. After signing in they see only the **modules, menus and words that fit their business**. A café sees *Menu, Orders,
   Tables, Recipes*. A factory sees *Manufacturing orders, BOMs, Shop floor*. A phone shop sees *Stock with IMEI,
   Repairs, Warranty*.
4. All data is theirs alone: products with images, customers, suppliers, prices, staff, documents and reports.
5. Signing in is **once per visit**. The session ends on sign-out, after the idle timeout or when the browser closes
   (per-workspace setting), and the next visit shows their branded sign-in screen again. "Remember this device" is
   optional and off by default.
6. The workspace administrator can change the theme, fonts, logo, document layouts, labels, numbering and features
   from **Administration** without a developer and without a new release.

## 2. Where the system is today (verified 15 December 2026)

| Area | Today | Gap for this goal |
|---|---|---|
| Tenancy | One PostgreSQL database; every table has `tenant_id`; tenant comes from the signed-in user (`SecurityConfig.java:59-68`) | **No row-level security** — isolation depends on every query filtering by `tenant_id`. No tenant address (subdomain/domain), so the sign-in page cannot be branded before sign-in |
| Users | `users.email` globally unique, one `tenant_id` per user | One person cannot belong to two workspaces (e.g. an accountant serving several clients) |
| Modules | 10 modules in `entitlements/modules.json` (CORE, SALES_PROCUREMENT, QUALITY, MAINTENANCE, SCHEDULING_PERFORMANCE, FINANCE, ANALYTICS, TELEMETRY, WORKFORCE, POS), chosen by **subscription plan** | No per-workspace switches; no business type that changes menus or words |
| Roles | Fixed list (ADMIN, PLANNER, WAREHOUSE, OPERATOR, QUALITY, SALES, VIEWER, FINANCE, MAINTENANCE, HR, CASHIER) hardcoded in DB CHECK, `ReadAccess.java` and `routes.tsx` | No custom roles (a café needs Barista/Shift lead, a repair shop needs Technician) |
| Branding | CSS variables in `styles.css`, light/dark in browser storage, fonts DM Sans/Manrope hardcoded, brand red in ~11 CSS files, "DexLanka" in ~58 places. **V96 (Codex, in progress)** adds accent colour + logo per workspace | Full theme (palette, fonts, radius, density), app name, favicon, sign-in page, documents and e-mails |
| Products | Item types RAW_MATERIAL, SEMI_FINISHED, FINISHED_GOOD, PACKAGING; units, variants, barcodes, lots | No service/non-stock/trading items, no serial/IMEI, no warranty, **no product images** |
| Files | No file storage at all | Product images, logos, attachments, repair photos |
| Industry setup | V83 packages (plastics/packaging, food & beverage) seed master data only | Packages for every business type that also set modules, menus, words, roles, POS and documents |
| Configuration | Fixed settings tables per module; random document numbers; no custom fields; one currency per tenant | Numbering series, custom fields, document templates, general settings store |
| Deployment | On-prem Windows server (V35) and licensing (V36); hosted setup only on V96 branch | Production multi-tenant hosting, per-tenant backup/export |
| Unmerged | EP-2 company layer (V72) sits only on `phase2-ep2` with a number below main's V91 | Must be renumbered before it can merge (Flyway `outOfOrder=false`) |

## 3. Design decisions (proposed — owner confirms in section 10)

- **D1 One system, many workspaces.** Keep the shared database with `tenant_id`, and add **PostgreSQL row-level
  security** as a second wall. A separate database per client is not proposed: it multiplies migrations, backups and
  cost. Clients who must have their own server keep using the on-prem package (V35), with the same code.
- **D2 Tenant by address.** A `workspace_domains` table maps subdomain and custom domain → workspace. The public
  branding (logo, colours, name) is served for the sign-in page **before** sign-in. Sign-in only accepts users of
  that workspace.
- **D3 Business profile = data, not code.** A *business profile* (JSON, versioned like V83 industry packages) bundles:
  modules switched on, menu layout, terminology, role templates, starter data, POS settings, document templates and
  theme defaults. Applying a profile is previewed and audited, exactly like V83. New business types are added by
  writing a profile file, not by changing screens.
- **D4 Plan limits, profile chooses.** The subscription plan says what a workspace *may* use; the workspace's own
  module switches say what it *does* use (always within the plan).
- **D5 Theme tokens.** Every colour, font, radius and spacing the UI uses comes from CSS variables filled from the
  workspace theme. No hardcoded brand colour or product name in code. Fonts come from a vetted, self-hosted list
  (no runtime calls to external font services, so on-prem and offline keep working).
- **D6 Words are configurable.** All visible text goes through the i18n catalogue; a workspace can override labels
  ("Item" → "Menu item", "Customer" → "Guest") per language, on top of the profile's terminology.
- **D7 Generic before specific.** Build shared building blocks (file store, custom fields, numbering, templates,
  configurable roles) before business-specific modules, so each new business type is mostly configuration.

## 4. Business types and what each needs

| Business type | Modules on | New capability needed (phase) |
|---|---|---|
| Manufacturer (current) | All factory modules | — (existing) |
| Warehouse / distributor | Inventory, Purchasing, Sales, Logistics, Finance | Bin locations (EP-6), picking/packing, routes, sales-rep app (MB-13) |
| Grocery shop | POS, Inventory, Purchasing, Finance | Promotions, loyalty, quick reorder (MB-10) |
| Supermarket chain | POS (many registers, many branches), Inventory, Purchasing, Finance | Multi-branch stock and transfers (company/site layer), central price book, promotions (MB-10) |
| Bakery | POS, Recipes/production-lite, Inventory, pickup orders (V89) | Recipe costing for small batches, daily production plan from orders (MB-9) |
| Coffee shop / restaurant | POS, Menu, Recipes, Inventory | Modifiers (size, milk, sugar), table/takeaway orders, kitchen display, ingredient deduction on sale (MB-9) |
| Mobile phone shop | POS, Inventory, Purchasing, Warranty | Serial/IMEI tracking, variants (colour/storage), warranty registration, trade-in (MB-6) |
| Repair shop | Repairs, POS, Inventory (parts) | Job cards, device intake with photos, diagnosis, quote approval, technician board, SMS status (MB-8) |
| Services company | Sales, Finance, HR | Service items, timesheet billing (MB-6, later) |
| Any other retail | POS, Inventory, Purchasing, Finance | Covered by the generic retail profile |

## 5. Phases

Each phase lists its goal, the main work, dependencies and done-criteria. Migration numbers are **not** fixed here:
reserve the next free slot on `main` when you start (AGENTS.md). Phases on different rows of the "can run in
parallel" column can be built by different accounts at the same time.

### MB-0 Coordination and merge backlog (first, small)
- Finish and deliver **V96** (Codex: hosted demo, workspace accent colour and logo, onboarding with industry package).
- Decide the fate of the **EP-2 company layer** (`phase2-ep2`, V72): renumber above the current top slot and merge,
  because supermarket chains and multi-branch clients need companies and sites.
- Add this plan to `AGENTS.md` claims; each account claims MB phases there.
- Done: V96 on main, EP-2 decision recorded, status table in section 9 filled.

### MB-1 Tenant isolation hardening (security, must precede onboarding real clients)
- PostgreSQL row-level security on every tenant table, using a per-transaction `app.tenant_id` setting set by the
  API from the signed-in actor; platform/operator code uses a separate, audited bypass role.
- Automated cross-tenant test suite: two workspaces with the same codes, every list/detail/export endpoint called as
  the other tenant must return nothing; a test that fails if a new table has `tenant_id` but no policy.
- Per-workspace export (all data as a ZIP of CSV/JSON plus files) and per-workspace delete after a retention period.
- Done: RLS on 100% of tenant tables, cross-tenant suite green, export/delete audited.

### MB-2 Workspace address and branded sign-in
- `workspace_domains` (subdomain, custom domain, verified flag); tenant resolved from the request host before sign-in.
- Public `GET /api/public/branding` (name, logo, colours, fonts, sign-in background, support contact) for the host.
- Branded sign-in page; sign-in restricted to that workspace's users; wrong-workspace attempts look like bad
  credentials (no account enumeration).
- Session policy per workspace: idle timeout, end session when the browser closes, optional "remember this device"
  (signed, revocable token, off by default). Existing two-step sign-in (V17) kept.
- **Users in several workspaces:** replace global unique e-mail by a person identity with workspace memberships, or
  keep one account per workspace (owner decides, D-question Q3).
- Custom domains: automatic TLS through Caddy on-demand certificates, limited to verified domains.
- Done: two workspaces on two subdomains show different sign-in screens; a user of one cannot sign in on the other.

### MB-3 Full white-label theme and fonts (builds on V96)
- Theme tokens: primary, accent, sidebar, surface, text, success/warning/danger, radius, density (comfortable/compact),
  font family for headings and body, base font size; light and dark variants, default mode per workspace.
- Replace every hardcoded brand colour and "DexLanka" string in web, API messages, e-mails, PDFs and receipts with the
  workspace's app name and theme. Platform name only where the platform owner wants it.
- Vetted font list (self-hosted, e.g. Inter, Roboto, Poppins, Noto Sans Sinhala, Noto Sans Tamil, DM Sans, Manrope),
  optional uploaded font file with licence confirmation.
- Favicon, browser title, sign-in background image, receipt and invoice header/footer.
- **Theme editor** in Administration with live preview, contrast check (WCAG AA) and reset to profile default.
- Done: a workspace changes colours, fonts and logo in the editor and every page, PDF and receipt follows; no
  "DexLanka" visible in a white-label workspace; contrast checks pass.

### MB-4 File and image storage
- Attachment store with two backends: local disk (on-prem) and S3-compatible (hosted); per-workspace folders and quota;
  virus/type checks; signed, expiring download links; images resized to thumbnails.
- Product images (several per item, one main), workspace logo/backgrounds moved out of the database (V96 data URL
  migrated), attachments on documents, repair photos (MB-8).
- Done: product cards in Products and POS show images; files are isolated per workspace; quota enforced.

### MB-5 Business profiles, module switches and terminology
- Business profile files (D3) for: manufacturer, warehouse/distributor, grocery, supermarket chain, bakery, coffee
  shop/restaurant, mobile phone shop, repair shop, general retail, services. Extend the V83 package schema with
  sections for MODULES, NAVIGATION, TERMINOLOGY, ROLE_TEMPLATES, POS_SETUP, DOCUMENT_TEMPLATES, THEME_DEFAULTS.
- Per-workspace module switches within the plan (D4); menus and dashboard tiles follow the switches.
- Terminology layer: profile terms + workspace overrides through the i18n catalogue (D6); extend the catalogue so all
  screens use it (today only the shell is translated).
- Dashboard per business type (café: today's sales, top items, open orders; factory: current overview).
- Done: creating a workspace as "Coffee shop" gives café menus, words, roles, POS and starter menu items, with the
  factory modules hidden; switching a module off hides it everywhere and its API returns MODULE_NOT_ENTITLED.

### MB-6 General product model
- Item types SERVICE (no stock), NON_STOCK, TRADING_GOOD (bought and sold, not manufactured) and KIT/BUNDLE.
- Serial number / IMEI tracking per item (receive, sell, return, transfer by serial; one IMEI sold once), variant
  attributes (colour, storage, size), warranty terms per item and warranty registration on sale, trade-in purchase.
- Done: a phone shop receives 10 phones by IMEI, sells one at the POS with its IMEI on the receipt, and a warranty
  lookup by IMEI shows the sale.

### MB-7 Configurable roles and permissions (was EP-3)
- Permission catalogue generated from the existing access maps; custom roles per workspace; role templates from the
  business profile (Barista, Shift lead, Technician, Store manager…); the fixed roles become built-in templates.
- Segregation-of-duties rules kept (never approve own document).
- Done: an admin creates "Technician" with Repairs + parts issue only, and the server enforces it.

### MB-8 Repairs and service module
- Job card: customer, device (brand, model, IMEI/serial), reported fault, condition and accessories, photos, intake
  signature, estimate; statuses (received → diagnosing → waiting approval → in repair → ready → collected).
- Quote approval by customer, parts issued from stock, labour as service items, technician assignment board,
  warranty repairs (free under warranty from MB-6), collection and payment at the POS, printed job ticket and label.
- Customer notifications (SMS/WhatsApp gateway adapter) — integration chosen by the owner.
- Done: full repair from intake to paid collection in the demo, with stock and ledger postings.

### MB-9 Food service and bakery
- Menu items with modifiers and options (size, milk, extra shot) and price effects; recipes (ingredients per menu item)
  that deduct stock when sold; order types dine-in/takeaway/delivery; tables; order numbers; kitchen/barista display;
  daily bakery production plan from orders and par levels.
- Done: a café sells "Large latte, oat milk" and milk, coffee and cups are deducted; the order shows on the kitchen
  display.

### MB-10 Retail and supermarket depth
- Promotions and price rules (buy X get Y, % off category, time-based), loyalty points, gift cards/vouchers, central
  price book across branches, branch stock transfers, quick reorder from minimum levels.
- Includes the POS control fixes from the 14 December review: refund method tied to the original tender, quantity
  reductions logged as voids.
- Done: a two-branch grocery runs a promotion in both branches and loyalty points follow the customer.

### MB-11 Configurable data
- Custom fields per entity (item, customer, supplier, job card, order) with type, validation, show-on-print.
- Document numbering series per document type and branch (was EP-2c).
- Document template editor (invoice, receipt, quote, job ticket, label) with logo, colours and field placement.
- General per-workspace settings store with typed keys; locale, timezone, currency and tax regime per workspace.
- Done: a workspace adds "Warranty period" to items, prints it on the receipt, and numbers invoices `AR-INV-0001`.

### MB-12 Self-service onboarding and platform console
- Platform owner console: create/suspend/reactivate workspaces, choose plan and business profile, set domain, see
  usage, impersonate only with audited consent.
- Optional public sign-up wizard: business type → profile preview → branding → import products/customers (CSV,
  images) → invite staff.
- Plans and billing (existing V42 subscriptions), trial periods, quota alerts.
- Done: a new café workspace is ready in under 10 minutes without a developer.

### MB-13 Follow-on modules from the gap analysis
- Sri Lanka payroll (salary, allowances, EPF/ETF, PAYE, payslips, ledger posting) — was EP-10.
- Installable sales/field app (PWA): order taking, customer visits, collections, offline sync.
- Quotations and price lists (EP-9).

### MB-14 Hosting and operations
- Production hosted stack (from V96 `compose.hosted.yaml`): HTTPS, backups per workspace and point-in-time recovery,
  monitoring and alerts per workspace, rate limits per workspace, staged rollouts.
- Load test with 100 workspaces and 20 registers per busy workspace (the POS review noted all writes in one workspace are
  serialized).
- Done: documented runbook, restore drill of one workspace without touching others.

## 6. Order and dependencies

```
MB-0 ──► MB-1 ──► MB-2 ──► MB-12
   │        │
   │        └──► MB-4 ──► MB-3 (images/fonts files) ──► MB-5 ──► MB-8 / MB-9 / MB-10
   │                                                  ▲
   └──► MB-7 (roles) ─────────────────────────────────┤
        MB-6 (product model) ─────────────────────────┤
        MB-11 (custom fields, numbering, templates) ──┘
MB-13 and MB-14 run alongside once MB-1 is done.
```

Suggested waves (one account per stream; swap freely, but claim in AGENTS.md first):

| Wave | Codex | Claude account A | Claude account B |
|---|---|---|---|
| 1 | MB-0 (finish V96) | MB-1 tenant isolation | MB-6 product model |
| 2 | MB-2 address & sign-in | MB-3 theme & fonts | MB-4 file storage |
| 3 | MB-12 onboarding console | MB-5 profiles & terminology | MB-7 configurable roles |
| 4 | MB-14 hosting | MB-8 repairs | MB-9 food service |
| 5 | MB-13 sales app | MB-10 retail depth | MB-11 configurable data |

Rules for parallel work:
- Two streams must not edit the same files in the same wave. Shared hot spots (`WorkspaceShell.tsx`, `routes.tsx`,
  `modules.json`, `ReadAccess.java`, `styles.css`) belong to the stream that claims them; others ask in the hand-off
  file first.
- Every phase keeps the existing tests green and adds its own; every phase ends with a Brave walkthrough recorded in
  `docs/VERIFICATION.md`.
- Hand-offs between accounts go through `.claude/codex-handoff.md` (local) and the claim rows in `AGENTS.md`.

## 7. Demo workspaces to prove "any business"

Each profile phase adds a demo workspace with synthetic data, its own subdomain, logo and theme, so the client demo can
switch between: **Aroma Café** (coffee shop), **Golden Crust** (bakery), **Lanka Precision Packaging** (current factory
demo), **Island Distributors** (warehouse), **FreshMart** (grocery, two branches), **PhoneHub** (mobile shop), **FixIt
Lab** (repair shop). All names are fictional.

## 8. Risks

| Risk | Mitigation |
|---|---|
| Data leak between clients | MB-1 row-level security + cross-tenant tests before any second real client |
| Profiles turn into code forks | D3: profiles are data; screens read switches and terms, never `if (business == 'cafe')` |
| Theme changes break contrast/accessibility | Editor contrast check, fixed accessible focus styles |
| Three tools editing the same files | Claims in AGENTS.md, hot-spot ownership, small phases merged quickly |
| Migration number clashes | Reserve on `main` before code (existing rule) |
| On-prem and hosted drifting apart | Same code; storage and domain features have on-prem backends |
| Scope too large | Waves deliver a usable vertical each time (e.g. wave 2 ends with branded sign-in + theme) |

## 9. Status (update on every change)

| Phase | Status | Owner | Slot | Branch | Notes |
|---|---|---|---|---|---|
| MB-0 | planned | — | — | — | V96 in progress by Codex on `phase5-v96` |
| MB-1 | planned | — | — | — | |
| MB-2 | planned | — | — | — | |
| MB-3 | planned | — | — | — | builds on V96 accent colour + logo |
| MB-4 | planned | — | — | — | |
| MB-5 | planned | — | — | — | |
| MB-6 | planned | — | — | — | |
| MB-7 | planned | — | — | — | replaces EP-3 |
| MB-8 | planned | — | — | — | |
| MB-9 | planned | — | — | — | |
| MB-10 | planned | — | — | — | includes POS refund/void fixes from 14 Dec review |
| MB-11 | planned | — | — | — | includes EP-2c numbering |
| MB-12 | planned | — | — | — | |
| MB-13 | planned | — | — | — | payroll, sales app, quotations |
| MB-14 | planned | — | — | — | |

## 10. Questions for the owner (answer here, then start MB-0)

- **Q1 Hosting:** is the main product hosted by you (one cloud server for all clients), on-prem per client, or both?
  (Plan assumes both, hosted first.)
- **Q2 Addresses:** subdomains of your domain for every client, plus custom domains for clients who want them?
- **Q3 Shared users:** must one person (e.g. an accountant) sign in to several client workspaces with one account?
- **Q4 "Powered by":** should a small platform credit show on white-label workspaces, or never?
- **Q5 First business types:** which three profiles should be built first for upcoming clients? (Suggested: coffee shop,
  mobile phone + repair shop, grocery.)
- **Q6 Notifications:** which SMS/WhatsApp provider for repair and order messages?
- **Q7 Self sign-up:** may new businesses sign up themselves, or does your team always create the workspace?
