# 04 — Enterprise requirements register

**Summary.** `REQUIREMENTS.csv` is the single requirement register for the enterprise upgrade. It has 766 rows:
the six domain CSVs concatenated with one header and sorted by id. Each row is one bullet of the master prompt, with
its status at V67, `path:line` evidence, the problem, a proposed solution, a priority, a size, whether a migration
is needed, and acceptance criteria. Fifteen rows are P0. Thirteen are controls inside features that already exist;
two are cross-cutting (server error logging, and keeping single-company data working through the company migration). None of the P0 rows
needs a new module. The register was validated with Python's `csv` module: 16 fields per row, unique ids, every field
quoted. The auditors' text is unchanged.

## File layout

- Path: `docs/enterprise-upgrade/REQUIREMENTS.csv`. UTF-8, comma-separated, every field double-quoted, one header
  row, 766 data rows, sorted by `id`.
- Built from `audit/platform.csv` (167), `audit/finance.csv` (65), `audit/supply.csv` (87),
  `audit/manufacturing.csv` (165), `audit/commercial.csv` (142) and `audit/foundation.csv` (140). The domain CSVs stay
  the source; regenerate the register from them rather than editing both.

| Column | Content |
|---|---|
| `id` | Prefix + three digits, for example `FIN-006`. Unique. |
| `phase` | Master-prompt phase. See the note on labels below. |
| `area` | Sub-area inside the phase, for example "Period close" or "Access control". |
| `requirement` | One requirement, split from a master-prompt bullet. |
| `status` | One of the statuses in `00-project-overview.md`. |
| `evidence` | `path:line` items separated by `;`, or the grep that found nothing. |
| `tables`, `endpoints`, `ui`, `tests` | What exists today. `tests` names the test class or method. |
| `problems` | What is wrong or missing. Often cites the finding number in the domain report (F1, F2 …). |
| `proposed_solution` | The auditor's proposed fix. |
| `priority` | P0–P3. |
| `complexity` | S, M, L or XL. |
| `migration` | Y if the fix needs a schema change, N otherwise. |
| `acceptance_criteria` | Testable conditions, separated by `;`. |

## Id prefixes

| Prefix | Phase | Auditor | Rows | Range |
|---|---|---|---:|---|
| ORG | P1 Organization | platform | 25 | ORG-001–025 |
| SEC | P2 Security and audit trail | platform | 68 | SEC-001–068 |
| WF | P3 Workflow | platform | 31 | WF-001–031 |
| FIN | P4 Finance | finance | 50 | FIN-001–050 |
| MFA | P4 Manufacturing accounting | finance | 15 | MFA-001–015 |
| WMS | P5 Warehouse | supply | 42 | WMS-001–042 |
| SCM | P6 Supply chain | supply | 28 | SCM-001–028 |
| MFG | P7 Manufacturing | manufacturing | 47 | MFG-001–047 |
| APS | P8 Planning and scheduling | manufacturing | 27 | APS-001–027 |
| MES | P9 Shop floor | manufacturing | 24 | MES-001–024 |
| QMS | P10 Quality | manufacturing | 30 | QMS-001–030 |
| EAM | P11 Maintenance | manufacturing | 25 | EAM-001–025 |
| PLM | P12 Product lifecycle | manufacturing | 12 | PLM-001–012 |
| CRM | P13 CRM | commercial | 24 | CRM-001–024 |
| HRM | P14 HR and payroll | commercial | 31 | HRM-001–031 |
| PRJ | P15 Projects and service | commercial | 14 | PRJ-001–014 |
| LOG | P16 Logistics | supply | 17 | LOG-001–017 |
| PRT | P17 Portals | commercial | 14 | PRT-001–014 |
| DMS | P18 Documents | commercial | 15 | DMS-001–015 |
| BI | P19 BI and reporting | commercial | 26 | BI-001–026 |
| INT | P20 Integration | platform | 28 | INT-001–028 |
| L10N | P21 Localization | commercial | 18 | L10N-001–018 |
| AI | P22 AI | platform | 15 | AI-001–015 |
| ARC | P23 Architecture | foundation | 27 | ARC-001–027 |
| DB | P23 Database integrity | foundation | 13 | DB-001–013 |
| UX | P24 UX | foundation | 26 | UX-001–026 |
| TST | P25 Testing | foundation | 24 | TST-001–024 |
| DEP | P25 Deployment | foundation | 16 | DEP-001–016 |
| MAP | P26 Integration map | foundation | 34 | MAP-001–034 |

Ids have no gaps inside a prefix. Sort order is plain text order of the id, so `AI-…` comes first and `WMS-…` last.

## Priority, complexity and migration

| Value | Meaning (from the audit brief) | Rows |
|---|---|---:|
| P0 | Release blocker, integrity or security defect. Fix before adding modules. | 17 |
| P1 | Needed for an enterprise release. | 141 |
| P2 | Important; planned in a later phase. | 267 |
| P3 | Keep as is, or minor. Most VERIFIED COMPLETE rows are P3. | 341 |

| Complexity | Rough size for one agent | Rows |
|---|---|---:|
| S | A few files, no new concept | 294 |
| M | One feature slice across API, DB and UI | 326 |
| L | Several features or a new document type | 117 |
| XL | A new model or module (company layer, RBAC, bins, payroll) | 29 |

`migration`: Y on 376 rows, N on 390. Every proposed migration must be additive and backward compatible, per the
owner's rules.

## Notes on reading the register

- **Status and priority are independent.** FIN-031 "Reversing journals" is VERIFIED COMPLETE and P0: the feature
  works and is tested, but it can reverse entries that belong to documents. QMS-030 "Recall closure" is VERIFIED
  COMPLETE and P1 for the same kind of reason.
- **NOT APPLICABLE with P0.** ORG-022 "Single-company data still works after org changes" is a constraint on the
  future company migration, not a feature. It is P0 because breaking existing tenants would be a release blocker.
- **Phase labels differ by auditor.** Four auditors wrote short labels (`P1`, `P7`). The finance and commercial
  auditors wrote long ones (`P4 FINANCE`, `P4 MANUFACTURING ACCOUNTING`, `P13 CRM`, `P21 LOCALIZATION`). Filter by
  the id prefix, which is consistent. The labels were left as written.
- **List separators.** Most auditors use `; ` inside lists; finance and commercial often use `;` without a space.
- **Overlapping rows.** Some needs appear under more than one prefix because the master prompt repeats them:
  document numbering (ORG-014, WF-011, ARC-027), bins (ORG-011, WMS-001 to WMS-004), cost centres (ORG-006, FIN-019),
  outbox delivery (INT-028, MAP-033, WF-013). Plan them once.
- **Evidence line numbers** refer to commit `ce51523`.

## The P0 list (all 17 rows)

| Id | Requirement | Status | Problem (from the row) | Proposed fix (from the row) | Size | Mig | Source | EP |
|---|---|---|---|---|---|---|---|---|
| ARC-022 | Centralized error logging | MISSING | Unexpected database and server errors become a generic 500 with no log line and no correlation id. Production incidents cannot be diagnosed. | Log every 5xx with a generated correlation id (MDC, `X-Request-Id` echoed in the header and ProblemDetail); JSON logs. | S | N | `audit/foundation.md` F1 | EP-1 |
| CRM-022 | Credit limits (check at order) | PARTIALLY IMPLEMENTED | Warning only; exposure ignores other confirmed, undelivered orders; legacy `POST /api/sales` skips the check; dispatch, which books AR, never checks. | Tenant credit policy WARN / BLOCK / APPROVAL at confirm, legacy sale and dispatch; exposure = open AR + open orders; FINANCE override with reason. | M | Y | `audit/commercial.md` 1 | EP-1 |
| CRM-024 | Credit limit maintenance segregation of duties | BROKEN | SALES can set or raise the credit limit it is subject to; the audit row has no before/after values. | Only FINANCE/ADMIN change `credit_limit`; audit old → new. | S | N | `audit/commercial.md` 2 | EP-1 |
| FIN-006 | Subledgers integrated with the GL | PARTIALLY IMPLEMENTED | Generic GL reversal can reverse subledger-owned SYSTEM entries and desync AR/AP/stock from the GL, and allows a second reversal through the document. | Refuse GL reversal of document-owned entries; subledger reversals post REVERSAL with `reverses_entry_id`. | M | Y | `audit/finance.md` F1 | EP-1 |
| FIN-030 | Period locking | PARTIALLY IMPLEMENTED | The admin close path bypasses blocking checks (asserted by `PeriodCloseChecklistTest`); reopen is single-person; one global lock, no fiscal year. | Admin close evaluates the checklist, with an audited approver override; reopen approval; year lock (V49). | M | Y | `audit/finance.md` F2, F3 | EP-1 (year lock: V49, EP-5) |
| FIN-031 | Reversing journals | VERIFIED COMPLETE | Reaches subledger-owned entries; no approval. | As FIN-006, plus a `JOURNAL_REVERSAL` approval policy. | M | Y | `audit/finance.md` F1, F3 | EP-1 |
| FIN-041 | No duplicate posting | PARTIALLY IMPLEMENTED | GL reversal plus document reversal can reverse the same effect twice; no DB-level unique source key. | Finance subphases FIN-A and FIN-B (unique source key). | M | Y | `audit/finance.md` F1, F4 | EP-1, EP-5 |
| ORG-022 | Single-company data still works after org changes | NOT APPLICABLE | Constraint on the future company migration. | Backfill a default company per tenant; the full suite runs unchanged. | S | N | `audit/platform.md` PL-5 | EP-2 |
| QMS-015 | Recall workflow | PARTIALLY IMPLEMENTED | Containment skips lots awaiting inspection, already held or under NCR; a later pass or NCR disposition releases them while the recall is CONTAINED; close counts only HELD lots. | A recall hold independent of lot status, checked at QC release, `settleLot`, reserve, transfer and dispatch; close requires disposition of every affected lot. | M | Y | `audit/manufacturing.md` F1 | EP-1 |
| SEC-001 | RBAC | PARTIALLY IMPLEMENTED | Nine fixed roles, one per user, about 350 hard-coded `allow()` calls; ADMIN passes every check. | Permission-based RBAC (roles, permission catalogue, role permissions, user roles); current roles seeded as system roles. | XL | Y | `audit/platform.md` F12 | EP-3 |
| SEC-002 | Roles configurable, not hardcoded | MISSING | Roles are a CHECK constraint and string literals; approval roles are a regex-checked CSV. | As SEC-001. | XL | Y | `audit/platform.md` F12 | EP-3 |
| SEC-008 | Financial segregation of duties | PARTIALLY IMPLEMENTED | Maker-checker exists for journals, supplier payments and write-offs, but ADMIN passes every check, creates users and edits policies; refunds need no approval; FINANCE is one role. | SoD rule set; remove implicit ADMIN approval powers; audit and alert on policy changes; refund approval. | L | Y | `audit/platform.md` F4, F10 | EP-3 (refunds: EP-4) |
| SEC-017 | API authorization | PARTIALLY IMPLEMENTED | Many read services never call `allow()` (`ItemQuery`, `InventoryQuery`, `ProcurementQuery`, `SalesQuery`, `MaintenanceQuery`, `NcrQuery`, `RecallQuery` …). OPERATOR and VIEWER can read supplier invoices and sales orders the UI hides. | Read permissions per module in the query services; extend `RoleAccessMatrixTest` to assert 403 for every hidden page. | M | N | `audit/platform.md` F1 | EP-1 |
| SEC-047 | Protection: broken access control | PARTIALLY IMPLEMENTED | Reads not role-gated (SEC-017); ADMIN bypass (SEC-008). | See SEC-017 and SEC-008. | M | N | `audit/platform.md` F1, F4 | EP-1, EP-3 |
| MAP-018 | Quality ↔ traceability integration | PARTIALLY IMPLEMENTED | Reclassified by the lead: the recall containment leak (QMS-015) breaks this integration. | As QMS-015. | M | Y | `audit/manufacturing.md` F1 | EP-1 |
| TST-005 | Permission tests | PARTIALLY IMPLEMENTED | Reclassified by the lead: `RoleAccessMatrixTest` asserts 403 only for a hand-picked list, so open reads went unnoticed (SEC-017). | A deny-by-default sweep: every endpoint × every role, expected matrix generated from the permission model. | M | N | `audit/platform.md` F1 | EP-1 |
| SEC-057 | Audit trail field: user | PARTIALLY IMPLEMENTED | The actor is stored as the display name, not a user id or email; a renamed user's history cannot be attributed and two users with the same name cannot be told apart. | Add `actor_id` (FK users) and `actor_email`; old rows keep the name. | S | Y | `audit/platform.md` F3 | EP-1 |

Eight of the seventeen were confirmed by the lead in the code (FIN-006, FIN-030, FIN-031, FIN-041 through
`ReversalService` and `PeriodService`; CRM-022; QMS-015; SEC-017; SEC-057). See `01-codebase-audit.md`.

## Findings rated High that are not P0 rows

Some High findings in the domain reports map to P1 rows. They belong in EP-1 with the P0 rows because they are
controls on existing data:

| Finding | Rows | EP |
|---|---|---|
| Cost and value fields reach every role (`audit/platform.md` F2) | SEC-004, SEC-050 | EP-1 (field rules in EP-3) |
| Login rate limit broken behind the proxy (`audit/platform.md` F5) | SEC-018, SEC-051 | EP-1 |
| `/api/state` truncates at 250 rows (`audit/foundation.md` F2) | ARC-011, UX-012 | EP-1 |
| BOM approval without maker-checker (`audit/manufacturing.md` F2) | MFG-003, PLM-008 | EP-1 |
| Cycle-count variance against posting-time quantity (`audit/supply.md` F6) | WMS-019 | EP-1 |
| Dunning hold does not block sales (`audit/commercial.md` 3) | CRM-023 | EP-1 |
| Production output, returns and warehouses bind to the first warehouse by id (`audit/supply.md` F2, F3) | ORG-002, WMS-011 | EP-2 |
| Operator-typed conversion cost (`audit/manufacturing.md` F3; `audit/finance.md` F5) | MFA-002, MFA-003, MFG-022, MFG-023 | EP-5 |
| No storage locations; no expiry, FEFO or serials (`audit/supply.md` F1, F4) | WMS-001 to WMS-004, WMS-008, WMS-010 | EP-6 |
| No pricing control (`audit/commercial.md` 4) | CRM-018, CRM-019 | EP-9 |
| No seller TIN or VAT number on the tax invoice (`audit/commercial.md` 5) | L10N-008 | EP-12 (specialist) |
| Random document numbers (`audit/foundation.md` F3) | ORG-014, WF-011, ARC-027 | EP-2 |

## How to keep the register current

1. Change the domain CSV under `audit/` only when re-auditing; otherwise record progress in the phase plans.
2. When a phase delivers a row, update its status in a new register version with the test that now proves it.
   Do not mark a row VERIFIED COMPLETE without naming a test.
3. Regenerate `REQUIREMENTS.csv` with the same rules: one header, rows sorted by id, all fields quoted, 16 fields,
   unique ids.
