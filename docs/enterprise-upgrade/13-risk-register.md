# 13 — Risk register

**Summary.** This register lists 40 risks to data, controls, operations and delivery found by the Phase 0 audit.
Each has its evidence, a mitigation and the phase that owns it. These risks are the most serious:

- reads open to every signed-in role, cost data included;
- GL reversals that can desync the subledgers;
- a period close that skips its own checklist;
- credit limits that are only warnings;
- recall containment that leaks lots;
- an audit trail that records a display name instead of a user;
- a login rate limit that breaks behind the proxy;
- server errors that leave no log.

EP-1 owns all eight. The main process risk is migration slot ordering against the claims held by another Claude
session. Likelihood and impact are the synthesis writer's judgment from the audit severities and evidence. They were
not measured. Sources: the findings tables in `audit/platform.md`, `audit/finance.md`, `audit/supply.md`,
`audit/manufacturing.md`, `audit/commercial.md` and `audit/foundation.md`, plus `AGENTS.md`.

Scale: **H** high, **M** medium, **L** low.

- Likelihood is how likely the risk is to occur in normal use once the system is live with real users.
- Impact is the harm when it occurs: to financial correctness, to data exposure, or to operations.

## Register

| ID | Risk | Likelihood | Impact | Evidence | Mitigation | Owner phase |
|---|---|---|---|---|---|---|
| R-01 | Any signed-in role reads data its page hides: purchases, invoices, lots, NCRs, recalls, maintenance. The assistant inherits these open reads. | H | H | SEC-017, TST-005 (P0); platform F1; `ProcurementQuery.java:293`; `RoleAccessMatrixTest.java:64-71` | Role allow-list per read endpoint and state section; generated deny-by-default test | EP-1a |
| R-02 | Unit costs, lot values, PO totals and BOM costs reach OPERATOR and VIEWER | H | M | platform F2; `InventoryStateSections.java:22,27` | Remove cost fields by role; test field absence | EP-1a (later EP-3 field permissions) |
| R-03 | A FINANCE user reverses a document-owned GL entry. The GL then diverges from AR, AP or stock, and a later document reversal doubles the effect. | M | H | finance F1; `ReversalService.java:37-56`; `ReversalTest.java:18-22` | Refuse reversal of document-owned entries; point to the document's reversal | EP-1c |
| R-04 | A period is closed while reconciliation checks fail | M | H | finance F2; `PeriodService.java:64-97`; `PeriodCloseChecklistTest.java:324-345` | Close runs the checklist; override needs an independent approver and a reason | EP-1c |
| R-05 | Orders above the credit limit are confirmed and dispatched. Customers on dunning hold still receive goods. SALES raises the limit it is subject to. | H | H | commercial 1–3; `SalesService.java:165,493-500`; `PartnerService.java:31-38`; CRM-024 BROKEN | Tenant credit policy with block options; FINANCE/ADMIN-only limit changes, audited | EP-1c |
| R-06 | A lot in a contained recall is released, reserved and shipped, because containment skipped it | M | H | QMS-015, MAP-018 (both P0); manufacturing F1; `RecallService.java:188-195`; `QualityService.java:71`; `QualityRules.java:112-130` | Recall hold independent of lot status, checked by inspect, settle, reserve, transfer and dispatch | EP-1d |
| R-07 | One PLANNER drafts and approves a BOM that drives cost, MRP and every new MO | M | M | manufacturing F2; `CatalogService.java:119-142` | BOM maker-checker with a DB `CHECK`, ADMIN included | EP-1d |
| R-08 | Audit history cannot be attributed after a rename, or when two users share a name. Entity, before/after and correlation id are missing. | M | H | platform F3; `Store.java:216-224` | `actor_id`, entity, `changes`, `request_id`, IP, user agent | EP-1b |
| R-09 | Behind nginx, every user shares one login bucket of 10 attempts per minute, so one attacker can block all sign-ins. There is no per-account lockout, and failures are not recorded. | H (Docker) / L (Windows direct) | H | platform F5, F8; `LoginRateLimit.java:23-36`; `nginx.conf:13-14` | Trust the forwarded header from the known proxy only; per-account DB-backed lockout; security events | EP-1b |
| R-10 | A production 500 leaves no server log and no correlation id, so incidents cannot be diagnosed | H | H | foundation F1; `ApiErrors.java:58-69`; ARC-022 (P0) | Log every 5xx with a correlation id returned to the client | EP-1b |
| R-11 | Customer or supplier no. 251 cannot be picked, and client-side sorting is wrong, because `/api/state` silently truncates at 250 rows | H (as data grows) | M | foundation F2 | `truncated` flag; server search pickers; cursor paging | EP-1e |
| R-12 | A cycle count posts a phantom gain or loss when stock moves between entry and posting | M | M | supply F6; `CountService.java:258-264` | Variance against the ledger quantity at `counted_at` | EP-1d |
| R-13 | ADMIN approves its own finance documents through a second account it created, or switches policies off | L | H | platform F4; `Actor.java:18`; `ApprovalPolicyService.java:271-302` | Approver permission not implied by ADMIN; SoD rules; audited policy changes | EP-3 |
| R-14 | Tax invoices and credit notes are not sequential (a likely statutory expectation). A random-number collision surfaces as a 409, or in returns as a 500. | M | M | foundation F3; platform F7; supply F16; `Store.java:207-211` | Per-company numbering series under lock; specialist opinion | EP-2 |
| R-15 | Every write in a tenant serializes on one row lock. There is no lock timeout and no load evidence, so a slow command blocks every site. | M | M | foundation F4; supply F7; `Store.java:117-120` | Benchmark; lock timeouts mapped to 503; per-aggregate locks if needed | EP-13 (F-5) |
| R-16 | A disaster loses up to about 24 hours of data. An outage lasts until a restore. | L | H | foundation F5; ARC-017, ARC-023 | WAL archiving, PITR drill, standby tier | EP-13 (F-6) |
| R-17 | A regression in web code or a vulnerable dependency reaches main unnoticed | M | M | foundation F6; platform F13; `verify.yml` | CI runs all gates plus CodeQL, dependency-check and gitleaks | EP-13 (F-0b) |
| R-18 | Notifications, retention and scheduled work cannot be built. Outbox and idempotency rows grow without limit. | H | L | foundation F7, F16; platform F9 | Job runner, outbox dispatcher, retention jobs | EP-4 |
| R-19 | A cross-tenant user id is stored in `created_by`, `approved_by` or similar, because only application checks prevent it | L | M | foundation F8 | Composite `(tenant_id, user)` FKs, `NOT VALID` then validated | EP-13 (F-3) |
| R-20 | Quantities on posted deliveries, receipts, actuals, reservations or inspections are changed or deleted by a future code path | L | H | foundation F10 | Column-level guard triggers; forbid DELETE | EP-13 (F-3) |
| R-21 | Two users edit the same document or master record, and the last write silently wins | M | L | foundation F11 | Version column and If-Match | EP-13 (F-3) |
| R-22 | **Migration slot collision, out-of-order merge or duplicated scope** between enterprise phases and the lead session's V49–V58 claims. V55–V58 (cost visibility, exports and paging, multi-currency, integration pass) overlap EP-1, EP-3, EP-5, EP-12 and EP-13. The result is renumbering, a broken demo database or lost work. | H | M | `AGENTS.md` claims; README slot notes (two earlier renumberings); Flyway `outOfOrder=false` | Reserve on main first; agree merge order; keep migrations small; never restart the demo API between out-of-order merges | every phase; first EP-1 |
| R-23 | **Parallel sessions edit the same files**: `platform`, `reporting`, `accounting`, `RoleAccessMatrixTest`, README slot rows. Conflicts or silent regressions follow. | H | M | `AGENTS.md` "Areas Claude edits heavily today" | Sequence EP-1a, EP-1b and EP-1c after or with the lead's V49–V54 merges; one lead at a time; full gates after each merge | EP-1 |
| R-24 | Operators type labour and machine cost by hand. It flows into FG value and COGS, and `CONVERSION_CLEARING` is never relieved. | H | M | finance F5; manufacturing F3 | Time × rate costing; FINANCE-only override; close warning | EP-5 (MFG-C) |
| R-25 | OEE availability is inflated by operators who flag shortages as planned stops | M | L | manufacturing F4 | Restrict planned flags; stops from calendars | EP-8 (MFG-D) |
| R-26 | Offline quantity reports replayed after midnight land on the wrong day or shift | M | L | manufacturing F5 | `captured_at` with a skew bound | EP-8 (MFG-D) |
| R-27 | Production output and returns go to the first warehouse by id, and reservation takes lots from any site. Multi-site operation is wrong. | H (multi-site tenants) | M | supply F2, F3; `ManufacturingService.java:424-428` | Explicit output warehouse; site-restricted reservation | EP-2 (SUP-2) |
| R-28 | Two suppliers with the same batch code: the second receipt fails | M | L | supply F11 | Separate `supplier_lot` column | EP-6 |
| R-29 | The printed invoice lacks the seller TIN and VAT number that a Sri Lanka tax invoice requires | H | M | commercial 5 | Tenant legal profile; specialist-validated layout | EP-12 (C4) |
| R-30 | On a UTC host, dashboard windows and period checks disagree with the business date between 00:00 and 05:30 Colombo time | M | L | commercial 7; `Store.java:42,238,259-261` | Bind the business date from Java; tenant time zone | EP-12 (C4) |
| R-31 | ERP data sent to free third-party models without a DPA. Prompt injection through item names. No per-user limit. | M | M | platform F16; foundation F13 | Legal review; adversarial tests; per-user limits; opt-in from the DB | EP-13 (PL-12) |
| R-32 | The published demo MFA key is used in a production start | L | H | platform F17; `application-demo.yml:5` | Refuse to start outside the demo profile with that key | EP-13 |
| R-33 | Tax, payroll and statutory statements are relied on without professional validation | M | H | commercial blockers; finance blockers; README labels "prepared for review, not certified" | No certification claims; specialist sign-off recorded before go-live | EP-5, EP-10, EP-12 |
| R-34 | **Audit statuses are overstated,** because five of six auditors read tests without running them one by one | M | M | each audit's scope section; foundation baseline (full suite green) | Re-run the named tests for P0 and P1 rows at the start of each phase; re-audit after each phase | every phase |
| R-35 | Building the company layer (EP-2) before the permission model (EP-3) forces rework of memberships | M | M | `audit/platform.md` PL-5 depends on PL-2; agreed order differs | Memberships carry today's single role; EP-3 attaches permission sets to memberships | EP-2, EP-3 |
| R-36 | EP-1 behaviour changes disrupt current users: strict close, credit block, SALES losing credit-limit edits, removed cost fields | M | M | `09-development-roadmap.md` EP-1 | Defaults equal today where a setting exists; owner sign-off; override paths; release notes | EP-1 |
| R-37 | Large backfills inside one migration transaction lock tables for minutes at real volume | M | M | ARC-014 problem column | Expand, then batch backfill from a job, then validate; rehearse on a restored copy | EP-2, EP-5, EP-13 |
| R-38 | The unsigned installer is blocked by SmartScreen. The SYSTEM backup task or the services fail on a clean elevated machine. | M | M | foundation external blockers; OPERATIONS.md drill notes | Clean Windows acceptance; code-signing certificate | EP-13 (F-8) |
| R-39 | The Docker path fails at a first customer, because it was never executed | M | M | OPERATIONS.md "not executed here"; ARC-025 | Staging Linux host; Docker restore drill | EP-13 (F-6, F-8) |
| R-40 | A very large JSON body exhausts memory in the packaged Windows deployment, which has no proxy cap | L | M | platform F14 | Spring/Tomcat max request size | EP-13 |

## How to use this register

- Review it at the start and the end of every phase. Close a risk only with the evidence that closed it: the test
  name, the run and the commit.
- A new risk found during a phase gets the next id, with evidence. Do not renumber existing risks.
- Risks R-01 to R-12 are the EP-1 exit list. EP-1 is not done while any of them stays open.
