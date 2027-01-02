# Working on this repository with several AI coding tools

Codex and more than one Claude Code account develop this repository **at the same time**. To avoid building the same
thing twice, every tool follows these rules.

## Before starting any work

1. `git fetch origin --prune`, then look at **every** branch, not only `main`:
   `git log --oneline main..origin/<branch>` for each remote branch.
2. Read the migration slot table in `services/erp-api/README.md` on `origin/main` **and** on any branch with new commits.
   A row marked **reserved** or **in progress** belongs to another tool: do not build it, and do not reuse its
   migration number, `/api/state` order range or demo seed offset.
3. Merge anything new that is finished before you start, so you build on the latest code.

## Claiming work

1. Pick the next free migration number above the highest row in the table.
2. Add or update the row: `— **reserved <date>** (<tool/account>)`, with the state range and demo seed offset.
3. Commit that row alone and **push it to `main` immediately**, before writing feature code. A reservation that only
   exists on a feature branch or a local machine does not protect anyone.
4. Build on a branch named `phase<x>-v<N>` (or a worktree); push the branch often so others can see progress.
5. When done, merge to `main` in ascending migration order (Flyway runs with `outOfOrder=false`), mark the row
   **delivered**, run the gates (`npm run test:api`, `npm run typecheck`, `npm run build`, `npm run test -w apps/erp-web`,
   Spotless and Prettier checks) and push.

If you find that the work you intended is already reserved, choose something else from the open items below or from
`docs/ROADMAP.md`, and reserve it first.

## Current claims (keep this list short and current)

| Slots | Owner | Status | Scope |
|---|---|---|---|
| V79–V83 (built as V49–V53) | Claude Code (lead session) | delivered 12 December 2026 (branch `integration-v79-v83`) | year-end close and annual statements (V79); bank reconciliation (V80); costing variance drivers (V81); workforce and HR basics with the HR role (V82); industry starter packages (V83), integrated with EP-1 read rules, cost-field masking, audit form, reversal guard and bounded reads. State ranges and demo seed offsets keep their V49–V53 values |
| V54 | Claude Code (lead session) | paused 11 December 2026 | subscription billing on the operator console; work in progress on a local branch; a new number above the highest row is reserved before it resumes |
| V55–V58 | — | released 11 December 2026 | V55 field-level cost visibility was delivered by EP-1a. Background exports and cursor paging, multi-currency and the integration pass are left to EP-12, EP-5 and EP-13. These numbers stay unused |
| V59–V62 | Codex | delivered 6 December 2026 | accessibility fixes; operational health monitoring; customer invoice PDF output; backup and restore-drill monitoring |
| V63 | Codex | delivered 6 December 2026 | Ask ERP read-only assistant, local help and OpenRouter free model pilot |
| V68–V70 | Claude Code and Codex (EP-1 handoff) | delivered 11 December 2026 | EP-1 integrity and access hardening from `docs/enterprise-upgrade/09-development-roadmap.md`: read gating and cost fields (no migration), audit and sign-in (V68), ledger/close/credit controls (V69), recall/BOM/count (V70), bounded reads (no migration) |
| V71 | Claude Code | delivered 11 December 2026 | Ask ERP report builder with analysis and PDF download (package `assistant`, `features/assistant`; no migration) |
| V72–V75 | Claude Code (EP-2 session) | reserved 11 December 2026 | EP-2 organization model from `docs/enterprise-upgrade/09-development-roadmap.md`: company layer and memberships (V72), site-correct stock flows (V73), site/department/cost-center scope (V74), numbering series (V75). Note: V49–V54 claims are below V71 and must be renumbered above the highest delivered migration before they are built (Flyway `outOfOrder=false`) |
| V84 | Claude Code lead with a Codex handoff | delivered 12 December 2026 (854 backend / 268 web tests; Brave-checked as cashier and admin) | point of sale: registers, cashier sessions, checkout, payments, receipts, returns, stock and ledger postings (package `pos`, page `/pos`, CASHIER role, POS plan module). Keep the slot reserved until release verification and merge. |
| V85–V87 (built as V76–V78) | Codex | renumbered by the Claude lead 12 December 2026 on branch `phase4-v85-v87`; merged to `main` right after V84 on 12 December 2026 | EP-3c audit and sign-in truncation guards (V85), EP-4a durable background jobs (V86), EP-4a outbox relay (V87). A database that applied V76–V78 from the Codex branches must be recreated |
| V88 | Codex | delivered 12 December 2026 | configurable weight labels in Products and priced weighed scans at the POS till. Tested V87 upgrade and receipt preservation. |
| V89 | Codex (verified and merged by Claude) | delivered 12 December 2026 (873 backend / 268 web tests) | cashier pickup orders: reservations, custom cake orders, advances and collection at the till |
| V90 | Claude Code | delivered 12 December 2026 (296 web tests; browser walkthrough done, fixes in 3336835) | POS terminal UI redesign (frontend only), built on V89 |
| V91 | Codex | delivered 12 December 2026 (873 API tests, one skipped; 296 web tests; Brave walkthrough) | cashier terminal sections, read-only receipt and shift history, and PIN approval for cashier refunds and pickup cancellations |
| V92 | Codex | delivered 14 December 2026 (874 API tests, one skipped; 296 web tests; Brave walkthrough) | live register monitoring and POS cash-count review, with X and Z reports and manager recounts |
| V93 | Codex | delivered 14 December 2026 (874 API tests, one skipped; 296 web tests; Brave desktop and phone emulation) | POS inside the normal ERP workspace, with shared navigation, tabs and responsive checkout |
| V94 | Codex (verified by Claude) | delivered 14 December 2026 (874 API tests, one skipped; 298 web tests; Brave desktop and phone) | Compact POS sections in the ERP sidebar, product barcode labels, card-terminal confirmation, printer-driven drawer slips and demo device simulation |
| V95 | Codex | delivered 14 December 2026 (875 API tests, one skipped; 298 web tests; Brave walkthrough) | Read-only pickup monitor for POS managers and administrators, with cake orders and reservations across registers |
| V96 | Codex (verified and delivered by Claude, MB-0a) | delivered 16 December 2026 (877 API tests with one skip after the audit-label fix; 298 web tests; independent review) | hosted demo, workspace accent colour and logo, provisioning with an industry package |
| V97 | Claude Code (MB-0g) | delivered 16 December 2026 (898 API tests with one skip; 331 web tests; independent security review, findings fixed) | operator credential hotfix: activation links instead of plaintext temporary passwords |
| V98 | Claude Code (MB-27a, MB-27c) | delivered 17 December 2026 (920 API tests with one skip; 331 web tests; independent financial review, findings fixed) | TRUNCATE guards on 85 posted and history tables, unique external references with grandfathered repeats recorded in the audit trail |
| V99 | Claude Code (MB-10a) | delivered 17 December 2026 (917 API tests with one skip; 358 web tests; independent review, findings fixed) | POS control fixes: cumulative void approvals per cart line, session-bound approvals, per-requester PIN limits with admin unlock, refund tender rules, register control settings |
| V100 | Claude Code lead (MB-27b) | delivered 18 December 2026 (966 API tests with one skip and 386 web tests on merged main; independent financial review, findings fixed) | party, address, tax-registration, price and tax snapshots on posted commercial documents; backfill of earlier documents; IRD schedules read the snapshot |
| V101 | Codex, finished by the Claude lead (Bakery POS Phase 1, MB-10f) | delivered 18 December 2026 (same gates; independent review, findings fixed) | earlier-day shift recovery with a blind count, cashier handover, shift owner and business date on the till |
| V102 | Codex, continuing Claude's MB-27h | delivered 20 December 2026 (candidate `37eae6b`) | Backdating approval. Owns V102 SQL, `backdating/`, the V102 hooks in accounting, receivables, payables, POS and provisioning, and their tests on `phase27-v102`. Codex lead coordinates `ReadAccess.java`. |
| V103 | Codex, continuing Claude's MB-10e | delivered 20 December 2026 (candidate `37eae6b`) | POS receipt recovery. Owns V103 SQL, receipt print actions and audit history, POS tests and the receipt printing UI on `phase10-v103`. |
| V104 | Codex, continuing Claude (Bakery POS Phase 2, MB-6a) | delivered 20 December 2026 (candidate `37eae6b`) | retail product model and item types on `phase6-v104`: V104 SQL, `catalog/` item commands and queries, Products page, their tests and contract |
| V105 | Codex, continuing Claude (Bakery POS Phase 2 intake) | delivered 20 December 2026 (candidate `37eae6b`) | CSV/XLSX product intake on `bakery2-v105-imports`: `admin/` import service and commands, Imports tab, import tests and contract |
| V106 | Codex, continuing Claude (Bakery POS Phase 4 cakes and reservations) | reserved 19 December 2026 | structured cake orders, order/fulfilment/payment status, production schedule, reservation expiry on `bakery4-v106-cakes`: V106 SQL, pickup services and the cake/pickup UI **Moved to V115 on 22 December 2026** (owner asked to merge the finished V110–V114 first; this file was never applied anywhere — rename it to `V115__…` before merging; its state-key and demo-seed numbers are unchanged). |
| V107 | Codex, continuing Claude (Bakery POS Phase 4 COD) | reserved 19 December 2026 | cash on delivery on `bakery4-v107-cod`: V107 SQL, delivery and courier custody, collections, remittance, outstanding report and journals **Moved to V116 on 22 December 2026** (owner asked to merge the finished V110–V114 first; this file was never applied anywhere — rename it to `V116__…` before merging; its state-key and demo-seed numbers are unchanged). Built as V116 (see that row). |
| V108 | Codex (Bakery POS inventory) | reserved 21 December 2026 | restore expiry on historical transfer lots and receive supplier lot expiry on `phase2-v108`: V108 SQL, procurement receipt commands and service, and the purchasing receive dialog **Moved to V117 on 22 December 2026** (owner asked to merge the finished V110–V114 first; this file was never applied anywhere — rename it to `V117__…` before merging; its state-key and demo-seed numbers are unchanged). |
| V109 | Codex (Bakery POS payment verification) | reserved 21 December 2026 | Bank-statement-backed tender review on `phase3-v109`: V109 SQL, POS bank transfer service/controller, bank-payment configuration and checkout/verification UI **Moved to V118 on 22 December 2026** (owner asked to merge the finished V110–V114 first; this file was never applied anywhere — rename it to `V118__…` before merging; its state-key and demo-seed numbers are unchanged). |
| V110 | Claude Code lead (MB-3a) | reserved 22 December 2026 | white-label theme tokens on `mb3a-v110` |
| V111 | Claude Code lead (MB-6d) | reserved 22 December 2026 | suppliers per item, reorder points, substitutions, lifecycle on `mb6d-v111-api` / `mb6d-v111-web`; must not touch V108's procurement receipt files |
| V112 | Claude Code lead (MB-6b) | reserved 22 December 2026 | serial/IMEI and warranty on `mb6b-v112-api` / `mb6b-v112-web` |
| V113 | Claude Code lead (MB-0h) | reserved 22 December 2026 | core split + per-client modules on `mb0h-v113` (touches `entitlements/modules.json`, `Entitlements`, `ModuleCatalog`, operator plans) |
| V114 | Claude Code lead (MB-0i) | reserved 22 December 2026 | super-admin hardening + client-admin management on `mb0i-v114` (touches `operator/`, `OperatorUser`, `OperatorMfaService`, `PlatformAudit`) |
| V115 | Claude, continuing Codex (was V106; taken over 23 December 2026 at the owner's request) | merged to main 24 December 2026 | see the V106 row: same work, new number. Adds partial collection, payment figures, the calendar read and `CakeDemoSeed` (`ORDER + 1060`); contract in `docs/api/bakery-cake-operations.md` |
| V116 | Claude, continuing Codex (was V107; taken over 23 December 2026 at the owner's request) | merged to main 24 December 2026 | see the V107 row: same work, new number. Adds the delivered-order POS sale on a COD tender, collections and reversals, till remittances (fee, over/short, approval, reason), returns to stock with quarantine, COD reconciliation lines and `CodDemoSeed` (`ORDER + 1070`); contract in `docs/api/bakery-cod-operations.md`. Merge after V115 |
| V117 | Claude, continuing Codex (was V108; taken over 23 December 2026 at the owner's request) | merged to main 24 December 2026 | see the V108 row: same work, new number |
| V118 | Claude, continuing Codex (was V109; taken over 23 December 2026 at the owner's request) | merged to main 24 December 2026 | see the V109 row: same work, new number |
| V119 | Claude lead wave 23 Dec (MB-27f); migration reused by Claude (MB-6g interim, `product-images`) | reserved 23 December 2026; migration taken 24 December 2026 | MB-27f daily reconciliation used state 12100 and demo seed ORDER + 1190 with no migration; `V119__item_images.sql` is MB-6g interim product photos (CakeRBakers demo), image seed ORDER + 1201 |
| V120 | Claude (MB-1c RLS, `mb1c-rls`) | reserved 24 December 2026 (MB-27e released it unused 23 Dec); built 24 December 2026 | `V120__row_level_security.sql`: ENABLE + FORCE + `tenant_isolation` on every tenant-owned table, ten reviewed `SECURITY DEFINER` functions, tenant context in `platform.TenantContext*`; state 12200–12299 unused; no demo seed; `docs/security/RLS.md` |
| V121 | Claude lead (MB-28a company layer, `mb28a-companies`) | reserved 24 December 2026; built on branch 24 December 2026 | rebased EP-2a V72 companies/memberships/company switch (`V121__company_layer.sql`, 86 company-owned tables); state 12300–12399 unused (no state key), demo seed ORDER + 1210 (factory demo company `EXPORT`) |
| V122 | Claude (per-unit barcodes for CakeRBakers, `unit-barcodes`) | reserved 24 December 2026; built on branch 24 December 2026 | unit barcodes on MB-6b serial units (`V122__unit_barcodes.sql`, table `serial_unit_labels`): continuous scan-in, generate in-store EAN-13 codes for the stock, label printing with a printed mark per code, the till sells each code once; state 12400–12499 and demo seed ORDER + 1220 unused; `serial_unit_labels` has the V120 tenant policy and is workspace-level like the other serial tables (branch merged with V120 and V121) |
| V123 | Claude lead (Phase A offline-first till, `offline-till`) | reserved 25 December 2026; built on branch 25 December 2026 | offline-first till (`V123__pos_offline_till.sql`, tables `pos_offline_blocks`, `pos_offline_sales`, offline columns on `pos_sales`): offline pack, per-register and per-device offline receipt blocks, idempotent ordered sync with conflicts flagged (never dropped) and held sales posted by a manager, Offline sync review, app-shell service worker so the app opens without internet, offline unlock code; state 12500–12599 and demo seed ORDER + 1230 unused; both tables have the V120 tenant policy and are workspace-level like the other `pos_*` tables |
| V124 | Claude lead (Phase B5 notifications, `notify`) | reserved 25 December 2026; built on branch 25 December 2026 | MB-20a e-mail + MB-20b SMS/WhatsApp adapters (SMTP, HTTP gateway, WhatsApp Cloud API; off until configured, a development inbox in the demo), outbox delivery (consumer `NOTIFICATIONS`), templates in en/si/ta, delivery log, opt-outs, the till's Send receipt (`V124__notifications_centre.sql`, seven tables with the V120 tenant policy); state 12600–12699 unused, demo seed ORDER + 1240 (`NotificationDemoSeed`) |
| V125 | Claude lead (Phase C8+C10 bake plan and recipe margins, `bake-plan`) | reserved 25 December 2026; built on branch 25 December 2026 | bake plan from same-weekday sales, cake orders and stock with the baker's sheet and record bake, recipe costing with margin alerts and what-if (`V125__bake_plan_recipe_margins.sql`, 11 tables, `bake_plans` and `bake_plan_lines` company-owned); state key `bakery` 12700, demo seed ORDER + 1250 (`BakeryDemoSeed`, CakeRBakers) |
| V126 | Claude lead (Phase A3 hybrid shop server, `shop-server`) | reserved 25 December 2026; built on branch 25 December 2026 | in-shop edge server syncing with the cloud, reuses the V123 offline contract; state 12800–12899, demo seed ORDER + 1260 |
| V127 | Claude lead (Phase B4 payments, `payments`) | reserved 25 December 2026; built on branch 25 December 2026 | payments (`V127__payments.sql`, tables `payment_intents`, `payment_intent_events`, `payment_payouts`, `payment_settings`, `pos_register_methods`, `pos_card_settlements`, card brand and terminal ID on `pos_sale_tenders`): PayHere deposit, COD and invoice links (sandbox; simulated in the demo), signed idempotent notify URL, LankaQR dynamic code at the till verified like a V118 transfer, card terminal batches in the MB-27f reconciliation, payouts and recorded refunds, Administration → Payments; threat model `docs/security/PAYMENTS.md`; state 12900–12999 unused, demo seed ORDER + 1270 (`CakeRBakersPaymentsDemoSeed`); every table has the V120 tenant policy, `payment_intents` and `payment_payouts` are company-owned |
| V128 | Claude lead (Phase C9 waste and expiry, `waste`) | reserved 25 December 2026; built on branch 25 December 2026 | end-of-day leftovers (waste at lot cost to `WASTE_EXPENSE`, day-old markdown or keep), markdown rules at the till and in the offline pack, expiry alerts with the owner's `STOCK_EXPIRING` message (consumer `NOTIFICATIONS_STOCK_EXPIRY`, job `WASTE_EXPIRY_SCAN`), waste report and CSV, heavy-waste days kept out of the bake plan's sell-outs (`V128__waste_expiry_control.sql`, 7 tables, records, lines and expiry alerts company-owned); page `/waste`; state key `waste` (13000), demo seed `WasteDemoSeed` ORDER + 1280 |
| V129 | Claude lead (MB-2a/2b/2c/2g sign-in, `signin`) | reserved 25 December 2026 | persons, invitations/recovery, DB session store and devices, MFA policy; state 13100–13199, demo seed ORDER + 1290 |
| V130 | Claude lead (MB-1e/MB-1g tenancy hardening, `tenancy-hardening`) | reserved 25 December 2026 | async tenant context everywhere, cross-tenant suite; state 13200–13299 |
| V131 | Claude lead (C11 customer cake design portal, `cake-portal`) | reserved 25 December 2026; built and merged 26 December 2026 | public order page per shop (`/order/<slug>`, `/order#token`) and status page (`/cake-order#token`) in en/si/ta, server-priced cake builder with photos, deposit by PayHere link (`PORTAL_DEPOSIT`) or verified bank transfer, accepted requests become cake orders (`V131__cake_portal.sql`, 5 tables, definers `workspace_of_cake_portal`, `workspace_of_cake_request`); POS view `online-cakes`; consumer `NOTIFICATIONS_CAKE_PORTAL`; state key `cake_portal` (13300), demo seed `CakePortalDemoSeed` ORDER + 1310 |
| V132 | Claude lead (C12 branches and wholesale, `branches`) | reserved 26 December 2026; built on branch 26 December 2026 | branches, departments and cost centres (MB-28b) with site-correct stock and tills (MB-28c): branch prices, receipt prefixes, per-branch bake plan and waste, branch orders and wholesale on the central bake plan, transfers dispatched → in transit → received (short/damaged at cost, `TRANSFER_LOSS`), wholesale price lists with breaks, credit limits with override, standing orders → delivery notes → invoices → statements (`V132__branches_wholesale.sql`, 14 tables); pages `/branches`, `/wholesale`; job `WHOLESALE_STANDING_ORDERS`; state keys `branches` (13400), `wholesale` (13450); demo seed `BranchDemoSeed` ORDER + 1320 |
| V133 | Claude lead (D15 industry start packs, `startpacks`) | reserved 27 December 2026; built on branch 27 December 2026 | four shop start packs on the V83 package framework (bakery and cake shop, grocery, pharmacy, phone and electronics): sample products with till prices and quick keys, reorder levels, the main till and receipt, expiry alerts, opt-in Sri Lanka VAT codes, prescription and no-discount controls, warranty on the receipt; Settings → Shop type with sample removal and switchable pages and overview cards (`V133__shop_start_packs.sql`, `shop_profiles`, `item_sale_controls`); state key `start_pack` (13500), demo seed `StartPackDemoSeed` ORDER + 1330 |
| V134 | Claude lead (D14 Ask ERP Sinhala/English, `ask-sinhala`) | reserved 27 December 2026 | Sinhala/Singlish/English questions over the read-only assistant tools; state 13600–13699, demo seed ORDER + 1340 |
| V135 | Claude lead (B6a Sinhala/Tamil shop screens and receipts, `i18n-shop`) | reserved 27 December 2026 | ta-LK, shop screens and receipts translated; state 13700–13799, demo seed ORDER + 1350 |
| V136 | Codex (POS sidebar integration owner, `phase10-v136`) | reserved 29 December 2026 | Desktop POS navigation in `WorkspaceShell.tsx`, `adaptiveWorkspace.css` and sidebar tests. No migration, state key or seed. |
| V137 | Codex (MB-10d receipt printing, `phase10-v137`) | delivered 1 January 2027, hardware pilot pending | POS receipt printer discovery, setup, transport and tests in `features/pos/`, `tools/receipt-printer/` and printer documentation. No migration, state or seed. |
| V138 | Codex (POS visibility, `phase10-v138`) | delivered 2 January 2027 | Read-only POS catalog between shifts. Owns `TillView.tsx`, `SaleCatalog.tsx`, `pos-sale.css`, related tests, translations and guide. No migration, state key or seed. |
| V139 | Codex (hosted sample shifts, `phase10-v139`) | delivered 2 January 2027 | Hosted sample-only shift lifecycle in `tools/hosted-sample/` and deployment configuration. No migration, state or seed. |
| V140 | Codex, finished by Claude Code (counter layout, `phase10-v140`) | delivered 2 January 2027 | Consistent POS layout, shift actions and screenshots guide. Owns TillView, TillActions, CurrentSale, pos-sale.css, tests and shop translations. No migration, state or seed. |
| V141 | Claude Code (printer bridge, `phase10-v141`) | delivered 2 January 2027, hardware pilot pending | Driver-free receipt printing through the local helper over USB, Bluetooth and network. Owns `tools/receipt-printer/`, `features/pos/printer/` and `docs/clients/RECEIPT_PRINTING.md`. No migration, state or seed. |
| — (MB-1b, no slot) | Claude Code lead (carrying Codex's queue) | delivered 21 December 2026 (merged `eeb98ea`; 1,070 API tests, 0 failures, 2 skips; independent security review, findings fixed; real Docker run still to prove) | runtime/migration database role split: `compose.yaml`, `compose.hosted.yaml`, `infrastructure/docker/postgres/`, the `migrate` deploy step (`lk.dexlanka.erp.deploy.SchemaMigrate`, `db/callback/`), integration tests under the runtime role; branch `phase1-mb1b` |

## Previous plan — 17 December 2026 (Claude Code lead session)

These were the Claude lead's assignments before the 18 December handover. The current ownership is recorded below and in the plan's section 20.

1. **V98 independent financial review** (MB-27a/c, hand-over step 1): a separate Claude review agent that did not
   build V98 reviews `git diff e2c2c0e phase27-v98`, fixes findings on `phase27-v98`, runs all gates.
2. **V99 combine and review** (MB-10a, hand-over step 2): `phase10-v99` from `phase10-v99-api` + `phase10-v99-web`,
   all gates, then an independent review of the combined branch.
3. Merge V98 then V99 on `main` in slot order, mark them delivered (slot table, plan section 20, VERIFICATION), push.
4. **MB-27b** party/price/tax snapshots on posted commercial documents — **V100 reserved**, branch `phase27-v100`
   (owned: snapshot columns/tables in V100, the posting paths of receivables, payables, POS receipts and their print
   views). Reviewer: Codex (plan section 20).

5. **Codex's queue while Codex's weekly limit is exhausted** (owner's instruction, 17 December 2026): the Claude lead
   continues Codex's planned items without redoing anything Codex delivered — MB-14d supply-chain security in CI
   (started), then MB-1a table classification + CI check, MB-1b runtime/migration role split, MB-14a environments and
   observability (queued; they start as agent slots free up). Codex has no unfinished code (`phase5-v85` was delivered
   as V88). **Codex, when you are back:** read section 20 of the plan; take an item only if its row still names you.
   MB-27b's review moves to a different Claude agent unless Codex is back before it is built.

Next for the lead after these: MB-27f (daily reconciliation report), MB-27g (concurrency and retry test pack), MB-27h
(backdating approval window). Codex: MB-1a, MB-1b, MB-14a, MB-14d are unblocked for you. Claude B: MB-1f, MB-3a, MB-7a,
MB-10e, MB-32a are unblocked. Owner decisions still open: D25 (MB-0b installation list) and D21 (MB-0e branch clean-up).

## Open items no one has claimed yet

**Multi-business white-label plan V2.2 (architecture approved by the owner 15 December 2026, D1):** `docs/MULTI_BUSINESS_PLAN.md`
holds phases MB-0 to MB-32, the verified status audit, release scope (R1 = retail/grocery), launch gates and the
per-subphase status table (section 20, the authoritative dependency list). The first item after approval is MB-0g
(operator credential hotfix). Claim the phase here and in the plan's section 20 (reserve its slot first).

Take one of these (reserve it first): security penetration testing and hardening review; statutory e-invoicing
submission; customer portal; inter-factory transfers and site-to-site custody; budgets and cost centres; recurring
journals. (Accessibility, health and backup monitoring and invoice PDFs were delivered by Codex as V59–V62.) See `docs/ROADMAP.md` for the release blockers.

## 19 December 2026 — owner: finish the POS side for the client demo

The owner transferred all unfinished Bakery POS work to Codex after the Claude lead reached its usage limit. The existing V104 and V105 branches are the starting points. Codex also owns the existing inventory claim on `bakery2-inventory`, V106 on `bakery4-v106-cakes` and V107 on `bakery4-v107-cod`. At handover, no tip for those three branches was visible on GitHub or this machine. Recover any work from the Claude lead's machine before replacing it. V108 is the next free slot.

## 20 December 2026 — Bakery POS verification and integration

V102 through V105 landed in migration order through `bakery-pos-v105-candidate` (`37eae6b`). The combined build
passed GitHub verification, a fresh database, the populated V101-to-V105 upgrade and Brave demo checks for the till,
backdating controls and product intake. See [the verification record](docs/VERIFICATION.md). Phase 2 inventory and
the V106/V107 implementations remain open. The [draft cake and COD contracts](https://github.com/rashmithaRKL/ERP/tree/bakery4-pos-contracts/docs/api)
are on `bakery4-pos-contracts`. Keep the original migration slots for their implementation.

Codex delivered the Phase 2 expiry slice on 20 December 2026 from `bakery2-inventory-expiry` (`5765004`). Inventory
Lots shows and filters expiry dates, and new warehouse transfers preserve the source date. GitHub Verify, the secret
scan, the focused inventory tests and the Brave walkthrough passed. The remaining inventory work, including repair of
historical transferred lots with missing dates, keeps its original claim.

## Evening, 18 December 2026 — Claude lead resumes (owner's instruction)

- The owner approved **Bakery POS Phase 2** (retail cashier, products, CSV/XLSX intake, inventory) and agents may run tests and gates without asking each time (one full API suite at a time).
- Merged on 19 December 2026: the cashier till improvements with no migration (`bakery2-till`: scanning, search, recent and top sellers, packs, live stock, double-submit protection; 971 API and 429 web tests) and the V99 till-control test port (`phase10-v99-tests`). A note on a single sale requires a later migration.
- The afternoon branches `mb1a-tables`, `mb1f-storage`, `mb7a-perms`, `mb27f-recon`, `mb27g-tests`, `phase27-v102` and `phase10-v103` exist only on the other computer. The owner will push them and the Claude lead continues them from their tips. Phase 2 inventory contention tests wait for `mb27g-tests` (scenario 1, two cashiers sell the last unit).

## Hand-over, 18 December 2026 (afternoon)

V98–V101 and MB-32a are merged. At the owner's request, Codex takes over from the Claude lead on the existing V102 and V103 branches and the existing MB-1a, MB-1f, MB-7a, MB-27f and MB-27g worktrees. See section 20 for the branch and scope of each claim. V104 remains the next free slot. Confirm the existing MB-1b work before taking that branch over. The owner requests approval before running tests, including CI. Keep development branches separate from release integration until approval and verification.

Next steps for whoever continues (dependency order, AGENTS.md rules apply):
1. Wave 1, no open dependencies: MB-1f, MB-7a, MB-10e, MB-14a, MB-27f, MB-27g, MB-27h, MB-32a, MB-1a
   (MB-1b is in progress; MB-14d and MB-27b are merged). MB-27d follows MB-27c.
2. Follow-ups recorded in `docs/VERIFICATION.md`: cross-table cheque numbers (MB-27f), bank/company scope of references
   (MB-28a), two-request concurrency tests (MB-27g).
3. Open owner questions: installation list (MB-0b, D25); stale-branch clean-up (MB-0e, D21); whether Claude takes
   further Codex items; void pre-V97 temporary passwords; activation links for workspace-admin user resets.

## Model and effort for agent work (owner's rule, 17 December 2026)

Claude sessions on any account pick the model by difficulty: **super hard** (security, tenant isolation, money and
ledger integrity, migrations with backfill, concurrency, financial or security reviews) → Opus, xhigh effort; **hard**
(multi-file features following existing patterns) → Opus, high or medium; **easy** (contained fixes, merges with known
conflicts, contract checks) → Sonnet, xhigh; **simple and long-running** (docs, gates, status tables, mechanical
changes) → Sonnet, low or medium. Keep briefs and reports short; every token counts on this long programme.

## Bakery retail POS handoff

Use the [baseline audit and requirement tracker](docs/workflows/BAKERY_POS_AUDIT.md) and the
[implementation and acceptance plan](docs/workflows/BAKERY_POS_PLAN.md). Both accounts audit and test.
Codex owns register sessions, payments and COD, accounting integration and manager mobile APIs. Claude Code owns
cashier UI, retail products, Excel/CSV import, cakes and reservations, inventory/expiry and advanced reports/promotions.
Wait for the owner's approval before each implementation phase. Coordinate shared contracts and claims through the
multi-business programme. Codex coordinates the existing Wave 1 claims during this handover.

V101 (bakery Phase 1, approved 18 December 2026) was delivered on 18 December 2026; the Claude lead finished it after Codex.
Owned files are the V101 shift migration, POS access/session/query/controller and recovery tests,
the POS till/shift/history UI and the shift recovery contract. V100 remains with the Claude lead.
Cashier catalogs, imports, cakes, and inventory remain in Claude's workstream.

## Multi-business programme rules (in addition to the rules above)

Binding since the owner approved the plan on 15 December 2026.

1. Committed documents are the source of truth: this file, `docs/MULTI_BUSINESS_PLAN.md` section 20, the slot table in
   `services/erp-api/README.md` and `docs/VERIFICATION.md`. Local hand-off files are helpers only.
2. Every phase uses its own worktree and branch, a slot reserved on `main` first, and lists its owned files in its claim.
3. Shared hot-spot files (`WorkspaceShell.tsx`, `routes.tsx`, `modules.json`, `ReadAccess.java`, `SecurityConfig.java`,
   `Store.java`, `styles.css`, `compose*.yaml`) are edited only by the wave's integration owner named in the plan.
4. Never edit an applied migration. Renumber only migrations that never reached `main` or a supported environment;
   otherwise write a forward migration. A reserved slot below the top delivered slot must be released before it is reused.
5. Run `flyway validate`, a full migrate on an empty database and an upgrade from the previous release before merging.
6. Security (MB-1, MB-2, MB-4, MB-7) and financial (MB-27, MB-11b, MB-16, MB-29) changes need review by a different
   agent or account and green CI. No agent approves its own critical work. Production launch additionally needs the
   independent human security and accounting reviews in plan section 17; AI review alone is not enough.
7. Contract first: a phase with API and UI work merges its API contract (`docs/api/`) before dependent screens start.
8. Before renumbering any reserved migration, record the supported-environment Flyway check from plan section 13 rule 3.
   Git history alone is not proof that a migration was never applied.
9. Whoever changes a phase's state updates the plan's section 20 row in the same commit.
10. A subphase starts only when every dependency in its section 20 row is Merged, regardless of wave or agent.
11. Unresolved critical security vulnerabilities, tenant-isolation failures and financial-integrity defects block
    production deployment without exception.
12. **Wave 1 integration owner (MB-0f): Codex for the Bakery POS handover on 19 December 2026.** It alone edits the hot-spot files in
    rule 3, merges branches into `main` in slot order, runs the gates and updates plan section 20. Codex and the second
    Claude account send hot-spot changes as a patch or a note in `.claude/codex-handoff.md`. When the lead session is
    unavailable, the next agent to take over names itself here before editing a hot-spot file.

## Things never to commit

Local tool folders and secrets: `.claude/`, `.mcp.json`, `CLAUDE.md`, `CLAUDE.local.md`, `graphify-out/`,
`.code-review-graph/`, `.token-savior-cache/`, `.token-savior-checkpoints/`, `.rtk/`, `dev-licensing/`, `.local/`.
They are in `.gitignore`; keep them there.
