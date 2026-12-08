# 03 — Feature gap analysis by master-prompt phase

**Summary.** The 766 requirement rows split into 211 VERIFIED COMPLETE (28 %), 34 IMPLEMENTED UNVERIFIED (4 %),
252 PARTIALLY IMPLEMENTED (33 %), 259 MISSING (34 %), 1 BROKEN, 5 BLOCKED and 4 NOT APPLICABLE. The manufacturing
core, the ledger and the integration map between existing modules are strong: MFG, FIN, EAM, MES, QMS, DB and MAP
have the highest verified shares. The gaps fall into three groups. First, control defects inside working features:
open reads, reversal of document-owned journal entries, the period-close bypass, credit limits, recall containment.
Second, enterprise structure that does not exist yet: companies, configurable roles, multi-level workflow,
dimensions, multi-currency, bins. Third, whole modules with no code: HR, projects, portals, documents, CRM pipeline.
Counts come from `REQUIREMENTS.csv`; findings from the six `audit/*.md` reports. The right-hand column of each
section names the enterprise phase (EP) of the agreed roadmap that addresses it. Counts include the lead's
reconciliation of six contradictory rows (MAP-003, MAP-018, MAP-022, TST-005, TST-018, TST-020; see `01-codebase-audit.md`).

## Totals across all requirements

| Status | Rows | Share |
|---|---:|---:|
| VERIFIED COMPLETE | 211 | 27.5 % |
| IMPLEMENTED UNVERIFIED | 34 | 4.4 % |
| PARTIALLY IMPLEMENTED | 252 | 32.9 % |
| MISSING | 259 | 33.8 % |
| BROKEN | 1 | 0.1 % |
| BLOCKED | 5 | 0.7 % |
| NOT APPLICABLE | 4 | 0.5 % |
| **Total** | **766** | 100 % |

| Priority | Rows | Verified | Unverified | Partial | Missing | Broken | Blocked | N/A |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| P0 | 17 | 1 | 0 | 12 | 2 | 1 | 0 | 1 |
| P1 | 141 | 28 | 4 | 67 | 40 | 0 | 1 | 1 |
| P2 | 267 | 35 | 14 | 110 | 106 | 0 | 2 | 0 |
| P3 | 341 | 147 | 16 | 63 | 111 | 0 | 2 | 2 |

## Counts per phase

| Phase | Prefix | Rows | Verified | Unverified | Partial | Missing | Broken | Blocked | N/A | P0 | P1 |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| P1 Organization | ORG | 25 | 3 | 0 | 10 | 11 | 0 | 0 | 1 | 1 | 9 |
| P2 Security and audit trail | SEC | 68 | 11 | 5 | 33 | 18 | 0 | 0 | 1 | 6 | 25 |
| P3 Workflow | WF | 31 | 11 | 0 | 9 | 11 | 0 | 0 | 0 | 0 | 12 |
| P4 Finance | FIN | 50 | 21 | 0 | 13 | 16 | 0 | 0 | 0 | 4 | 14 |
| P4 Manufacturing accounting | MFA | 15 | 7 | 0 | 5 | 3 | 0 | 0 | 0 | 0 | 6 |
| P5 Warehouse (WMS) | WMS | 42 | 13 | 0 | 15 | 14 | 0 | 0 | 0 | 0 | 8 |
| P6 Supply chain (SCM) | SCM | 28 | 10 | 1 | 7 | 10 | 0 | 0 | 0 | 0 | 5 |
| P7 Manufacturing (MFG) | MFG | 47 | 21 | 2 | 13 | 11 | 0 | 0 | 0 | 0 | 6 |
| P8 Planning and scheduling (APS) | APS | 27 | 11 | 0 | 7 | 9 | 0 | 0 | 0 | 0 | 1 |
| P9 Shop floor (MES) | MES | 24 | 11 | 2 | 9 | 1 | 0 | 0 | 1 | 0 | 2 |
| P10 Quality (QMS) | QMS | 30 | 14 | 1 | 9 | 6 | 0 | 0 | 0 | 1 | 4 |
| P11 Maintenance (EAM) | EAM | 25 | 13 | 0 | 7 | 5 | 0 | 0 | 0 | 0 | 0 |
| P12 Product lifecycle (PLM) | PLM | 12 | 2 | 0 | 3 | 7 | 0 | 0 | 0 | 0 | 1 |
| P13 CRM | CRM | 24 | 2 | 1 | 6 | 14 | 1 | 0 | 0 | 2 | 5 |
| P14 HR and payroll | HRM | 31 | 0 | 0 | 4 | 23 | 0 | 3 | 1 | 0 | 1 |
| P15 Projects and service | PRJ | 14 | 0 | 0 | 1 | 13 | 0 | 0 | 0 | 0 | 0 |
| P16 Logistics | LOG | 17 | 3 | 0 | 2 | 12 | 0 | 0 | 0 | 0 | 1 |
| P17 Portals | PRT | 14 | 0 | 0 | 0 | 14 | 0 | 0 | 0 | 0 | 1 |
| P18 Documents (DMS) | DMS | 15 | 0 | 0 | 2 | 11 | 0 | 2 | 0 | 0 | 5 |
| P19 BI and reporting | BI | 26 | 2 | 1 | 13 | 10 | 0 | 0 | 0 | 0 | 1 |
| P20 Integration | INT | 28 | 4 | 0 | 10 | 14 | 0 | 0 | 0 | 0 | 3 |
| P21 Localization | L10N | 18 | 4 | 0 | 11 | 3 | 0 | 0 | 0 | 0 | 3 |
| P22 AI | AI | 15 | 5 | 0 | 7 | 3 | 0 | 0 | 0 | 0 | 3 |
| P23 Architecture | ARC | 27 | 4 | 6 | 12 | 5 | 0 | 0 | 0 | 1 | 8 |
| P23 Database integrity | DB | 13 | 8 | 0 | 4 | 1 | 0 | 0 | 0 | 0 | 1 |
| P24 UX | UX | 26 | 3 | 11 | 12 | 0 | 0 | 0 | 0 | 0 | 1 |
| P25 Testing | TST | 24 | 8 | 0 | 12 | 4 | 0 | 0 | 0 | 1 | 11 |
| P25 Deployment | DEP | 16 | 0 | 4 | 6 | 6 | 0 | 0 | 0 | 0 | 2 |
| P26 Integration map | MAP | 34 | 20 | 0 | 10 | 4 | 0 | 0 | 0 | 1 | 2 |
| **Total** | | **766** | **211** | **34** | **252** | **259** | **1** | **5** | **4** | **17** | **141** |

Shares to keep in mind: rows were written per requirement bullet in the master prompt, so a phase with many small
bullets (SEC has 19 "Role: …" and 12 "Audit trail field: …" rows) weighs more than its business importance.

## Phase by phase

Each section lists what exists, what is missing, and the top gaps. Ids refer to `REQUIREMENTS.csv`.

### P1 Organization (ORG) — `audit/platform.md` — EP-2

- **Exists.** Tenant = company. Factories (sites) and warehouses below it. V37 site and warehouse grants. Tenant
  isolation verified by tests (ORG-004, ORG-020, ORG-025).
- **Missing.** Company level under the tenant, branches, departments, cost centres, org switching, company-specific
  numbering, shared vs company master data, intercompany, consolidation (ORG-003, -005 to -008, -012, -014, -018,
  -019, -024).
- **Top gaps.**
  1. No company layer; one user belongs to one tenant because `users.email` is globally unique (ORG-001, ORG-012).
  2. Org-specific access applies only to the warehouse-scoped account type (ORG-021).
  3. Only warehouses, machines and MOs carry a site, so there is no per-factory P&L or filtering (ORG-002).

### P2 Security and audit trail (SEC) — `audit/platform.md` — EP-1, EP-3, EP-13

- **Exists.** Tenant isolation, TOTP MFA, session management, password policy, CSRF, IDOR protection by
  `(tenant_id, id)` lookups, immutable audit rows (SEC-006, -009, -011, -013, -046, -048, -068).
- **Missing.** Configurable roles, field-level permissions, SSO, device management, dependency scanning, pen test,
  security incident monitoring, nine of the requested roles, ASVS mapping, audit correlation id and request context.
- **Top gaps.**
  1. Reads are not role-gated on the server (SEC-017, SEC-047; P0).
  2. Roles are hard-coded and ADMIN passes every check, which breaks segregation of duties (SEC-001, -002, -008; P0).
  3. Audit rows record the display name, not the user id, and have no entity or before/after values (SEC-057, P0;
     SEC-061 to -066).
  4. Cost and value fields reach every role (SEC-004).
  5. The login rate limit collapses to one bucket behind the proxy (SEC-018, SEC-051).

### P3 Workflow (WF) — `audit/platform.md` — EP-4 (numbering in EP-2)

- **Exists.** Single-level approvals with creator ≠ approver for MO, PO, stock adjustment, manual journal, supplier
  payment and write-offs; quality deviations and maintenance work orders; explicit state transitions; no API bypass;
  no duplicate effects (WF-012, -015, -018, -020 to -022, -026, -027, -029 to -031).
- **Missing.** Multi-level approvals, conditional rules, delegation, escalation, email, custom fields, and workflows
  for requisitions, quotations, material requests, leave and payroll (WF-001, -003 to -006, -010, -014, -016, -019,
  -024, -025).
- **Top gaps.**
  1. One level and one threshold per document type, with defaults hard-coded in LKR (WF-001, WF-002).
  2. Refunds, credit notes, period reopen and GL reversals need no second person (WF-023; `audit/finance.md` F3).
  3. Document numbers are random, not sequential (WF-011).
  4. No notifications beyond attention counts; the outbox is never dispatched (WF-006, WF-013).

### P4 Finance (FIN) and manufacturing accounting (MFA) — `audit/finance.md` — EP-1, EP-5

- **Exists.** Double entry with DB-enforced balance, configurable chart, GL, AR, AP, trial balance, P&L, balance
  sheet, tax configuration and register, credit notes, reversals, period locks, immutable history, no floating
  point, GL↔AR, GL↔AP and inventory↔GL reconciliations. Raw material, WIP, scrap, rework, FG and COGS costing
  (21 FIN and 7 MFA verified rows).
- **Missing.** Cash-flow statement, bank reconciliation, treasury, fixed assets and depreciation, budgets,
  dimensions, cost-centre accounting, multi-currency and FX, intercompany, consolidation, recurring journals,
  overhead absorption, subcontracting cost, landed cost.
- **Top gaps.**
  1. The generic GL reversal can reverse document-owned SYSTEM entries, so GL and AR/AP/stock diverge (FIN-006,
     FIN-031, FIN-041; P0).
  2. The admin period close bypasses the reconciliation checklist (FIN-030; P0).
  3. Labour and machine cost are typed by the operator; `CONVERSION_CLEARING` is never relieved (MFA-002, MFA-003).
  4. WIP is never reconciled to open orders (FIN-035, FIN-048).
  5. Journal entries have no structured source reference (FIN-040, MFA-015).
  6. Year-end (V49), bank reconciliation (V50) and costing variances (V51) are reserved by another session and not
     on `main` (FIN-011, MFG-021).

### P5 Warehouse (WMS) — `audit/supply.md` — EP-6 (EP-1 for counts, EP-2 for factory-aware warehouses)

- **Exists.** Lot tracking, receiving, dispatch, transfers, cycle counts, quarantine, safety stock, atomic validated
  movements and approved adjustments, with strong DB guards (13 verified rows; `audit/supply.md` F19).
- **Missing.** Zones, racks, shelves and bins; putaway; pick lists; packing; serials; FEFO; QR; damaged and in-transit
  quantities; label printers and scanners.
- **Top gaps.**
  1. No storage locations below the warehouse (WMS-001 to -004).
  2. Output, returns and new warehouses bind to "the first warehouse by id"; MO reservation ignores site
     (`audit/supply.md` F2, F3).
  3. No expiry, FEFO or serials (WMS-008, WMS-010).
  4. Reservations exist only for MOs, so stock promised to one customer can ship to another (WMS-011, WMS-029).
  5. Cycle-count variance is computed at posting time, not count time (WMS-019).

### P6 Supply chain (SCM) — `audit/supply.md` — EP-7

- **Exists.** PO with independent approval, partial receipts and invoices, three-way match, rejected deliveries,
  purchase returns, MRP-driven draft POs, AP integration (10 verified rows).
- **Missing.** Requisitions, RFQ, quotation comparison, scorecards, contracts, price agreements, landed cost, import
  procurement, supply risk, blanket POs.
- **Top gaps.** Requisitions (SCM-001); match tolerance and payment hold (SCM-009, SCM-021); per-user approval limits
  (SCM-008); supplier lot code collides with the internal lot number (WMS-007).

### P7 Manufacturing (MFG) — `audit/manufacturing.md` — EP-8 (BOM maker-checker in EP-1)

- **Exists.** Multi-level BOMs with revisions, recursion guard, frozen order snapshots, MTS, discrete, partial
  completion, cancellation before issue, scrap rules, and completion that updates stock, WIP, FG, quality, cost and GL
  (21 verified rows).
- **Missing.** Substitutes, ETO, split and merge, subcontracting, co- and by-products, salvage, variance analysis,
  material return after issue, batch size rules.
- **Top gaps.** BOM approval without maker-checker (MFG-003); operator-typed conversion cost (MFG-022, MFG-023);
  no reversal of issued production (MFG-025); no negative test for quarantined consumption (MFG-039); implicit
  active BOM revision (`audit/manufacturing.md` F10).

### P8 Planning and scheduling (APS) — `audit/manufacturing.md` — EP-8

- **Exists.** A deterministic finite-capacity scheduler over machines with calendars, shifts, holidays, maintenance
  windows, priorities, due dates, dependencies, alternates and pins; draft and published runs; interactive Gantt
  (11 verified rows).
- **Missing.** MPS, ATP, CTP, skill and material constraints, automatic rescheduling, changeover optimization,
  efficiency factors.
- **Top gaps.** MRP has no sales or forecast demand and no time buckets (APS-001); the published schedule is advisory
  only (`audit/manufacturing.md` F7); MRP counts quarantine stock as supply (F8).

### P9 Shop floor (MES) — `audit/manufacturing.md` — EP-8

- **Exists.** Operation start, pause, report and finish; append-only time logs; OEE with documented A × P × Q;
  no fake data; idempotent offline replay (11 verified rows).
- **Missing.** Machine counters. Telemetry is import-only.
- **Top gaps.** Operators can mark shortages as planned stops and inflate availability (MES-013); offline reports are
  dated at replay (MES-016); only quantity reports queue offline.

### P10 Quality (QMS) — `audit/manufacturing.md` — EP-1 (recall), EP-8

- **Exists.** Incoming and final inspection, specifications, NCR, CAPA, forward and backward traceability, lot status
  gating, recall closure rules (14 verified rows).
- **Missing.** In-process inspection, AQL, SPC, certificates of analysis, calibration, quality document approval.
- **Top gaps.** Recall containment leaks lots that were already held, awaiting inspection or under NCR (QMS-015, P0);
  recall notifications are recorded, not sent (QMS-029).

### P11 Maintenance (EAM) — `audit/manufacturing.md` — EP-8

- **Exists.** Preventive and corrective work orders with independent approval, spare parts through the ledger,
  downtime, MTBF, MTTR, scheduler blocking, GL posting to `MAINTENANCE_EXPENSE` (13 verified rows).
- **Missing.** Asset hierarchy and lifecycle, predictive maintenance, contracts, warranties.
- **Top gaps.** Asset = machine only (EAM-001); default labour rate hard-coded at 1,500 LKR; no cost-centre dimension
  (EAM-014).

### P12 Product lifecycle (PLM) — `audit/manufacturing.md` — EP-8, EP-11

- **Exists.** BOM revision history; released orders keep their snapshot.
- **Missing.** ECR, ECO, effective-dated versions, drawings, CAD, NPD tracking, controlled attachments.
- **Top gaps.** No engineering change process; lifecycle limited to DRAFT/APPROVED; attachments need a DMS first.

### P13 CRM — `audit/commercial.md` — EP-1 (credit), EP-9

- **Exists.** Customer master, sales orders with partial deliveries and cancellations, a draft order used as a
  quotation, dunning holds, a shipment forecaster.
- **Missing.** Leads, opportunities, Kanban, contact history, quotation revisions, activities, teams, targets,
  commissions, segments, tickets, contracts, price lists.
- **Top gaps.**
  1. Credit limit is a warning only; the legacy `POST /api/sales` and dispatch never check it (CRM-022, P0).
  2. SALES can raise the credit limit it is subject to (CRM-024, BROKEN, P0).
  3. A dunning hold does not block sales (CRM-023).
  4. Any price and up to 100 % discount are accepted (CRM-018, CRM-019).

### P14 HR and payroll (HRM) — `audit/commercial.md` — EP-10

- **Exists.** Only adjacent pieces: skills, shift calendars, operator labour minutes (HRM partial rows).
- **Missing.** Everything else (23 rows). Three rows are BLOCKED on hardware or a payroll specialist.
- **Note.** V52 "workforce and HR basics" is reserved by another session and is not on `main`.

### P15 Projects and service (PRJ) — `audit/commercial.md` — deferred after EP-13

- **Exists.** Customer returns only (after-sales, partial).
- **Missing.** 13 of 14 rows.

### P16 Logistics (LOG) — `audit/supply.md` — EP-6 (delivery documents); rest deferred

- **Exists.** Partial shipments, multiple deliveries per order, customer returns.
- **Missing.** Shipment planning, fleet, drivers, routes, tracking, POD, export documents, delivery scheduling.
- **Top gap.** Delivery is not a document: per-lot rows under a free-text reference, posted line by line, not
  atomically (LOG-001; `audit/supply.md` F12).

### P17 Portals (PRT) — `audit/commercial.md` — EP-11

- All 14 rows MISSING. Portals need external identities, partner-scoped authorization, DMS and quotations first.

### P18 Documents (DMS) — `audit/commercial.md` — EP-11

- No file storage at all. Uploads are text bodies only (CSV import, licence, telemetry JSON). Malware scanning and
  e-signature are BLOCKED on install approval and a vendor decision (DMS-008, DMS-015).

### P19 BI and reporting — `audit/commercial.md` — EP-12

- **Exists.** Role dashboards from real data (no literal chart values), CSV exports with formula neutralization,
  forecast accuracy.
- **Missing.** Dashboard and report builders, scheduled reports, budget vs actual, profitability, factory comparison,
  Excel.
- **Top gaps.** No KPI catalogue; revenue uses journal `created_at` and session `CURRENT_DATE`; output sums mixed
  units (BI-024; `audit/commercial.md` finding 6).

### P20 Integration (INT) — `audit/platform.md` — EP-13 (outbox dispatcher in EP-4)

- **Exists.** Idempotency, error reporting, duplicate detection, CSV import and export.
- **Missing.** Versioned API, webhooks, API credentials and scopes, integration logs, payment, bank, e-commerce and
  POS adapters.
- **Top gaps.** No machine credentials (INT-004); outbox never dispatched (INT-028); OpenAPI spec drifted (INT-002).

### P21 Localization (L10N) — `audit/commercial.md` — EP-12

- **Exists.** Effective-dated tax engine with a Sri Lanka VAT template; units and conversions.
- **Missing.** Payroll rules, e-invoicing, privacy configuration.
- **Top gaps.** `Rs.` and Asia/Colombo hard-coded in dozens of files (L10N-002, L10N-003); the printed invoice has no
  seller TIN or VAT number (L10N-008); i18n covers about 45 shell keys and no Tamil (L10N-001).

### P22 AI — `audit/platform.md` — depends on EP-1

- **Exists.** Demand forecasting with holdout evaluation, permission-scoped evidence, human approval for the one
  action, tenant isolation, source links.
- **Missing.** Predictive maintenance, anomaly detection, OCR.
- **Top gaps.** The assistant inherits the open reads (AI-001); prompt-injection defence is one instruction with no
  adversarial test; one process-wide `Semaphore(3)` rate limit (`audit/platform.md` F16). The agreed roadmap has no
  phase named for AI hardening (platform subphase PL-12).

### P23 Architecture (ARC) and database integrity (DB) — `audit/foundation.md` — EP-1, EP-2, EP-13

- **Exists.** Atomic commands, constraints, idempotency, forward-only migrations; PKs, NOT NULL, unique keys, tenant
  ownership, NUMERIC money and quantities.
- **Missing.** Caching, PITR, centralized error logging, HA, load tests, retention policy.
- **Top gaps.** Unexpected 500s are not logged (ARC-022, P0); `/api/state` truncation at 250 rows (ARC-011);
  random document numbers (ARC-027); no PITR (ARC-017); tenant-wide lock unmeasured (ARC-006, ARC-024); user FKs not
  tenant-composite and 170 business FK sets unindexed (DB-002, DB-005).

### P24 UX — `audit/foundation.md` — EP-1 (paged pickers), EP-12 (exports)

- **Exists.** Branding, sidebar, theme, adaptive layout, loading and empty states — mostly IMPLEMENTED UNVERIFIED
  because no browser check was allowed (11 rows).
- **Top gaps.** Client-side sort and paging over a 250-row snapshot (UX-011, UX-012); no shared confirm dialog
  (UX-021); exports CSV-only and client-side (UX-022); toast kind chosen by regex on English text
  (`audit/foundation.md` F14).

### P25 Testing (TST) and deployment (DEP) — `audit/foundation.md` — EP-13

- **Exists.** Unit, integration, reconciliation, permission, tenant-isolation, migration and offline-queue tests;
  scenarios C (recall), D (breakdown) and E (period close).
- **Missing.** Browser E2E, performance tests, scenario F (multi-company) and H (payroll); CD, staging, knowledge
  base, support process, SLAs, incident response.
- **Top gaps.** CI skips Vitest, web format, installer tests and security scans (TST-007, DEP-001); one race test
  (TST-010); scenarios A and B tested in pieces only (TST-016, TST-017).

### P26 Integration map (MAP) — `audit/foundation.md` — across phases

- 22 of 34 module links are present and tested. Missing: CRM↔sales, HRM↔payroll, HRM↔labour cost, PLM↔ECO.
- Partial: assets, maintenance↔finance, HRM↔scheduling, PLM↔products and BOM, logistics↔dispatch, table ownership,
  durable events (MAP-019, -022, -025, -026, -028, -030, -032, -033).

## The fifteen most important gaps

Ordered by risk to data that already exists, then by how many later phases depend on them.

| # | Gap | Rows | Source | EP |
|---|---|---|---|---|
| 1 | Reads and `/api/state` sections are not role-gated; costs reach every role | SEC-017, SEC-047, SEC-004 | `audit/platform.md` F1, F2 | EP-1 |
| 2 | GL reversal of document-owned entries desyncs subledgers | FIN-006, FIN-031, FIN-041 | `audit/finance.md` F1 | EP-1 |
| 3 | Admin period close bypasses the checklist | FIN-030 | `audit/finance.md` F2 | EP-1 |
| 4 | Recall containment leaks lots | QMS-015 | `audit/manufacturing.md` F1 | EP-1 |
| 5 | Credit limit not enforced; SALES can raise it | CRM-022, CRM-024 | `audit/commercial.md` 1, 2 | EP-1 |
| 6 | Audit trail lacks user id, entity and before/after | SEC-057, SEC-061, SEC-062 | `audit/platform.md` F3 | EP-1 |
| 7 | Unexpected server errors are not logged | ARC-022 | `audit/foundation.md` F1 | EP-1 |
| 8 | Login rate limit broken behind the proxy; no per-account lockout | SEC-018, SEC-051 | `audit/platform.md` F5 | EP-1 |
| 9 | `/api/state` silently truncates at 250 rows | ARC-011, UX-012 | `audit/foundation.md` F2 | EP-1 |
| 10 | ADMIN bypasses segregation of duties; roles hard-coded | SEC-001, SEC-002, SEC-008 | `audit/platform.md` F4, F12 | EP-3 |
| 11 | No company layer, dimensions or org-scoped access | ORG-001, ORG-006, FIN-018 | `audit/platform.md`, `audit/finance.md` | EP-2 |
| 12 | Random, non-sequential document numbers | ORG-014, WF-011, ARC-027 | `audit/foundation.md` F3 | EP-2 |
| 13 | Single-level approvals; outbox never dispatched | WF-001, WF-006, INT-028 | `audit/platform.md` F9 | EP-4 |
| 14 | Operator-typed conversion cost; WIP not reconciled | MFA-002, FIN-035 | `audit/finance.md` F5, F6 | EP-5 |
| 15 | No bins, FEFO, serials or sales reservations | WMS-001, WMS-010, WMS-011 | `audit/supply.md` F1, F4, F5 | EP-6 |
