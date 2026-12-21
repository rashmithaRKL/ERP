# Bakery retail POS implementation and acceptance plan

The [baseline audit and requirements tracker](BAKERY_POS_AUDIT.md) cover the CakeRBakers brief. Phases 1 and 2 were approved. On 19 December 2026 the owner asked Codex to take over the remaining POS work that Claude had claimed. After each approved phase, report the candidate commit, API and UI results, migration rehearsal and remaining issues. Obtain approval before starting work outside the existing handover. Use the existing POS controls and DexLanka interface.

## Ownership and sequence

| Phase | Owner | Scope and completion evidence |
| --- | --- | --- |
| 0. Audit | Both | Reconcile shared and local history, inventory current features, record findings, test the baseline and request approval. |
| 1. Register and cashier sessions | Codex | Keep management queues usable regardless of an occupied till. Display owner and business date. Add controlled recovery and dated handovers. Test two cashiers and two tills, abandoned shifts, independent reconciliation, and duplicate and unauthorized actions. |
| 2. Retail cashier, products, intake and inventory (approved by the owner 18 December 2026; V104 `phase6-v104`, V105 `bakery2-v105-imports`, `bakery2-till`) | Codex continuing Claude Code | Build on Products, Imports, Inventory and POS quick keys. Test retail categories, variants, real stock and prices, expiry, unit conversions, 10,000-product import, retries and opening balances. |
| 3. Payment lifecycle and accounting | Codex | Reuse authorization, pricing, tender, advance, journal and refund logic. Add bank proof review, card outcomes, deposits, part payments, settlement and reconciliation. Coordinate MB-27d and independent financial review. [Draft card settlement and bank proof contract](../api/POS_PAYMENT_SETTLEMENT.md) |
| 4. Cake fulfillment, reservations and COD | Codex continuing Claude Code on V106 and V107 | Extend existing pickup records and queues. Add delivery and courier custody, allocation, remittance and outstanding reporting through a shared contract. Demonstrate collection, partial remittance, non-delivery, returned stock and refunds. |
| 5. Retail release acceptance | Both | Complete P0 reliability, role, hardware and restore tests. Coordinate receipt recovery and hardware with MB-10d and MB-10e. Record independent human security and accounting acceptance. |
| 6. P1 improvements | Claude Code owns advanced reports/promotions. Codex owns manager mobile APIs. Domain owners review | Use the [requirement tracker](BAKERY_POS_AUDIT.md#requirement-tracker). Start with mobile read APIs. Agree the authentication contract before adding sensitive actions. Test scope and revoked sessions. |
| 7. P2 expansion | Assign after P0/P1 approval | Storefront, public orders/tracking, messaging, provider integrations, cross-branch inventory and forecasting. |

Existing assignments and migration order are in [AGENTS.md](../../AGENTS.md) and the [multi-business plan](../MULTI_BUSINESS_PLAN.md). Codex integrates the existing POS branches during the handover. Each approved phase gets an owned branch/worktree and slot reservation on main. Share the API contract in [docs/api/API.md](../api/API.md) before dependent screens start.

## Development checkpoint — 21 December 2026

The owner approved starting the remaining POS work. Ask for permission before running tests, CI, migration rehearsals or hardware acceptance.

| Workstream | Development branch | Current work | Still open |
| --- | --- | --- | --- |
| Cake orders and reservations | `bakery4-v106-cakes` | V106 booking details, scoped production schedule and stages, reservation expiry and stock release | Manager calendar and cashier UX, partial collection, complete payment projection |
| COD | `bakery4-v107-cod` | V107 delivery, dispatch, outcomes and custody records | Connect pickup locking, customer collection, returns, remittance, posting and operational screens |
| Card and bank payments | `bakery3-payment-intake` | Card outcome, bank proof and settlement contract | Agree provider and reconciliation inputs and implement MB-27d workflows |
| Lot expiry | `phase2-v108` | Transfer lineage backfill and supplier receipt expiry entry | Ordered migration rehearsal and acceptance |
| POS product images | `bakery-pos-product-photos` | Sample product photos for nine seeded bakery SKUs | Approved client photos and the managed product image workflow (MB-6g) |
| Shop acceptance | `bakery3-payment-intake` | Device, opening balance and restore checklist | Intended installation, hardware and accountant sign-off |

### Preview and regression results — 21 December 2026

- The port 5200 demo runs the admin overview and sample product photos with the V105 API. Headless desktop and phone checks passed for navigation, register settings, and cashier access. A disposable cashier session rendered all nine photos and reached checkout review from a photographed item.
- The local V106–V108 integration passed typecheck, Java and web formatting, the production web build, and all 447 web tests. The full API suite reported 1,054 tests, zero failures, and two skips. Twenty-six focused checks passed, including cake production stages, reservation expiry, supplier receipt expiry, and the multistep transfer backfill.
- Flyway built a fresh V108 database and applied V106–V108 in order on a populated copy of the V105 demo. The integration stays separate from the shared demo release. Live payment settlement, COD remittance, and the hardware workshop remain open.

## Phase 1 technical plan

1. Reproduce the occupied and earlier-day cases on the integrated build. Include a deactivated cashier, two concurrent open requests and a closed accounting period. Keep the partial unique open-session index and tenant/warehouse scope. [POS schema](../../services/erp-api/src/main/resources/db/migration/V84__point_of_sale.sql), [session checks](../../services/erp-api/src/main/java/lk/dexlanka/erp/pos/PosAccess.java)
2. Define allowed transitions for an open shift, recovery/count submitted and closed. Capture the responsible person, reason, original business date, counted amounts and approved posting date. Require independent review where the register's rules call for it. Open the receiving cashier's session after the prior shift reaches the allowed close state.
3. Extend the sessions API and register toolbar with clear owner and earlier-day messages and authorized recovery actions. Keep Sessions, Pickup monitor and future delivery views reachable without a selling session. Reuse count, review and reconciliation screens. [POS controller](../../services/erp-api/src/main/java/lk/dexlanka/erp/pos/PosController.java), [register toolbar](../../apps/erp-web/src/features/pos/PosRegisterToolbar.tsx)
4. Reproduce negative sample cash by tracing float source, opening balances, cash movements and journal references. Agree a funding policy. Use posted, reviewable corrections for real opening balance differences and prove that the cash-on-hand and till balances reconcile after recovery. [Audit finding F02](BAKERY_POS_AUDIT.md#findings)

## Payments, COD and accounting design

- Use separate order, payment and fulfillment states. Give every payment, refund, collection and remittance its own ID and immutable posting history. Model transitions as commands with idempotency, transaction boundaries and replay-safe provider references. Add scoped views for outstanding balances, courier collections, settlement and exceptions.
- Cash records money received, change and the register. Card records the provider's supported authorization/reference and settlement. The POS will store no sensitive card authentication data. Keep actual terminal verification and pending or unknown outcomes visible. [PCI SSC guidance on payment terminals](https://www.pcisecuritystandards.org/faqs/1300/)
- A bank proof stays pending until a permitted reviewer verifies the transfer against the selected account and reference. Restrict proof access and audit decisions. Reuse bank reconciliation, account configuration and V98 reference rules. [Bank reconciliation](../../services/erp-api/src/main/java/lk/dexlanka/erp/banking/ReconciliationService.java)
- For COD, capture customer contact/address, instructions, charge, courier, tracking and promised date. Record failures, refusals, returns and delivery confirmation. Capture partial collection and multiple remittances. Reconcile gross collection, fees and outstanding amounts to allocations. Dispatch and marking delivery complete leave the POS drawer unchanged. A drawer movement requires actual custody of cash.
- Post deposits to the existing customer advances account until approved allocation. Map cash, bank, card clearing, customer receivables, courier clearing, revenue and returns, tax, inventory/COGS, discounts, fees and exceptions through the existing journal engine. The client's accountant signs off account mappings, recognition and taxes. Reconcile each source document to a balanced journal and use reversals for corrections. [IFRS 15 revenue recognition](https://www.ifrs.org/issued-standards/list-of-standards/ifrs-15-revenue-from-contracts-with-customers/)
- Reuse till quote/completion, pickup, allocation and stock-release services where their rules match. Proposed endpoints cover payment attempts and verification, fulfillment transitions, collection, remittance and exception lists. Prove retries, competing requests and authorization at tenant, branch, register and actor boundaries. [Current POS API](../api/API.md)
- Use the existing ERP shell. Place cash/card/transfer status and allocation progress in the payment panel. Show delivery details, event history and outstanding amount in a manager view outside the active till. Apply the current design system to status, error and recovery actions.

## Database and integration

- Reserve future slots before implementation. Use additive migrations for session recovery history, payment attempts and allocations, delivery events and courier remittances with tenant-scoped keys. Preserve posted V98/V99 records and leave V100 to its owner.
- Validate a fresh database and an upgrade from the previous supported release. Compare register history, receipts, advances, stock and ledger balances. Check Flyway validation, indexes, constraints, closed-period rules and duplicate-reference handling.
- Run the full API and web tests, type checking, build, Spotless, Prettier and CI after each phase. Integrate only after approvals and reviews. Rehearse deploy and rollback on staging using the supported restore or forward repair process. [Deployment operations](../deployment/OPERATIONS.md)

## Pilot acceptance

| Area | Evidence required before use |
| --- | --- |
| Register and roles | Two test tills, two cashiers and a distinct reviewer. Open with approved float, verify register isolation, hand over a shift, recover an abandoned earlier-day session and reconcile shortage/excess. |
| Catalog and stock | Use representative shop tools, ingredients, celebration goods, gifts, ready-made cakes, a custom cake and a delivery/packing service. Import units and barcodes. Sell a flour weight, balloon pack and tool from a split box. Reconcile lots and valuation. Try expired, quarantined and competing last-unit sales. |
| Payment and deliveries | Verify cash and card with the real devices. Test unknown and declined authorization, split and partial payments, duplicate references and retries. Reject/verify bank proof. Book and collect a cake. Verify paid, partial, failed, refused and returned COD plus courier fees and remittance. Reconcile the drawer and customer/courier balances. |
| Returns and reliability | Test mixed and partial refunds, a card reversal, damaged food quarantine, a full refund, an exchange and a receipt copy. Disconnect before and after submission, restart the API and recover the existing transaction. Test printer failure after a posted sale. |
| Security | Verify cashier, supervisor, manager and administrator access across tenants and registers. Check branch scope, revocations, different approvers and access to proof/documents. Obtain the independent reviews. |
| Restore and reconciliation | Back up the target installation, restore into a separate test database and compare stock, receipts, journals, permissions and payment balances. Record observed recovery times and obtain client acceptance. [Backup procedure](../deployment/OPERATIONS.md) |

### Hardware

| Device | Current evidence | Client check |
| --- | --- | --- |
| 58 mm and 80 mm thermal printer | Configurable width and browser print | Record model, driver, OS and paper. Test receipt fields and recover a print after outage. |
| USB or Bluetooth barcode scanner | Keyboard-wedge input and a verified sample scan | Record model and connection. Test leading zero, rapid scans, weight labels and invalid barcodes. |
| Label printer | Browser barcode preview and print | Record model, driver and stock size. Print at actual size and rescan the formats used at the shop. |
| Cash drawer | Demo simulation and printer-triggered option | Record model and connection. Test sale, approved no-sale, receipt reprint and audit. |
| Card terminal | Simulated reference | Record provider/terminal and settlement format. Verify test authorization, decline, lookup, refund and settlement. |
| Touchscreen | Existing responsive layout and keyboard controls | Test the actual device, browser, orientation, scanner focus and checkout shortcuts. |

### CakeRBakers physical acceptance workshop

Use the target installation and shop hardware with an isolated staging workspace and an approved test payment setup. Record the candidate commit, workshop date, attendees, register/device assignments and the identified payment setup. Mark each check pass, fail or blocked with sanitized evidence, an owner and the retest result.

- [ ] Use each register's actual browser, scanner, touchscreen, receipt printer, label printer and drawer profile. Scan a retail barcode with a leading zero, a pack and a weighed label. Print and rescan a product label. Print the shop receipt at actual size and record the active paper width and profile.
- [ ] Run a cash sale with change, an approved no-sale opening and a receipt copy. Check drawer behavior against the commissioned profiles. Disconnect the printer after posting, recover the receipt, and verify the same sale, stock issue and journal.
- [ ] On the agreed terminal and test merchant setup, run approval, decline, lost reply and refund. Recover the original transaction, replay once and compare the receipt with the terminal report. Verify one capture and payment, batch fees, net bank credit and clearing balance. Record D13 as a blocker if the real-device flow cannot be exercised.
- [ ] Using test bank evidence, submit one valid and one conflicting proof. Check the cashier and reviewer views, verification or rejection, settlement match and duplicate-reference handling. Attach sanitized references to the evidence record. [Draft payment contract](../api/POS_PAYMENT_SETTLEMENT.md)
- [ ] Count opening stock by SKU, base unit, warehouse and lot. Check expiry and valuation on a sample, reconcile the opening import against the approved counts and inventory accounts, and record the source totals, exceptions and resolution.
- [ ] Count the opening float for each till and agree its funding source with the accountant. Exercise handover, the blind close count and an earlier-day recovery with distinct staff. Compare X/Z totals, the drawer, cash-on-hand and posted journals to the approved opening amounts and actual movements.
- [ ] Restore a verified encrypted backup into a separate staging database. Confirm application sign-in and role scope, then compare stock, prior receipts, balanced journals and payment/clearing balances with the backup evidence. Record the elapsed recovery time and latest restored transaction against the agreed recovery targets. [Supported restore procedures](../deployment/OPERATIONS.md)
- [ ] Have the store representative accept the commissioned workflow and opening records. Record accountant acceptance of opening and tender reconciliation and the independent security and accounting reviews before pilot use.

### Installation and onboarding

- [ ] Confirm hosting or installation type, devices, provider, receipt requirements and courier/remittance method. Prepare a staging workspace with sample data.
- [ ] Provision the client workspace with an activation link. Configure branding, tax, currency, register and warehouse assignments, receipt information and account mapping.
- [ ] Import the approved catalog. Reconcile opening stock and cash to approved records. Train cashiers, supervisors, managers and the administrator on the shop workflow.
- [ ] Record the release commit, migration rehearsal, staging deploy/rollback, restore results and commissioned hardware.
- [ ] Record client sign-off and independent reviews. Deploy after the approved P0 criteria pass. Reconcile the first day's drawer, inventory, card settlement and COD balance.

### Staff walkthrough

- **Cashier**. Open the assigned till and enter the float received. Scan and verify items, select a customer when required, confirm payment and keep the posted receipt reference. Park interrupted sales. Confirm the remaining balance before collecting a pickup. Submit the blind count.
- **Supervisor**. Use Sessions and the X/Z reports. Review exceptions within your authority. Match the receipt and original tender for refunds. Preserve the posted history with a reasoned correction.
- **Manager**. Use Pickup monitor without taking a selling shift. Review outstanding bookings and reconciliation exceptions. Follow the approved earlier-day recovery and delivery procedures as each phase is delivered.
- **Administrator**. Configure registers, tenders, tax and approval rules. Review imports and audit. Manage staff access and verify scheduled backups and restore drills. [Current POS procedures](RETAIL_POS.md)
