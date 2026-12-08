# 00 — Project overview: DexLanka Manufacturing Pro enterprise upgrade, Phase 0

**Summary.** This folder holds the Phase 0 audit of DexLanka Manufacturing Pro. The audit compares the code on `main`
at V67 (commit `ce51523`) with the enterprise requirements of the owner's transformation prompt (phases P1–P26).
Six auditors read the code. Each wrote a findings report and a requirements CSV. This set of documents combines
them. The documents describe what exists, what is missing, what is risky, and a phased plan. Nothing in the
application was changed. Only the foundation auditor ran tests. The other five auditors read code and test names.
No certification, penetration test or compliance claim is made anywhere in this folder.

## Purpose

- Record, with file and line evidence, how far the current ERP is from the enterprise requirement list.
- Find integrity, security and control defects that must be fixed before new modules are added.
- Give the owner one requirement register (`REQUIREMENTS.csv`) and a phased roadmap (EP-0 to EP-13) to approve.
- Keep to the owner's rules: never rebuild, never delete working features, stay backward compatible, use additive
  migrations, present nothing as done that is not done, and keep DexLanka branding.

## Scope

| In scope | Out of scope |
|---|---|
| All 29 backend packages, 33 Flyway migrations (V1–V48), 25 pages, 35 frontend feature folders, the test suites, CI, Docker and Windows deployment docs (`audit/coverage.csv`) | Changing any code, migration or data |
| Requirements from the master prompt phases P1–P26, split into 766 rows | Starting the app or any browser QA (agents may not start the app) |
| A baseline test run (foundation auditor only) | Penetration testing, statutory or accounting certification |
| Proposals for subphases and acceptance criteria | Building V49–V54, which are reserved by another Claude session and not on `main` |

## Product and stack (as found)

| Layer | What is there | Source |
|---|---|---|
| Frontend | React 19, TypeScript 5.9, Vite 7, React Router 7, Vitest 3. One workspace app in `apps/erp-web`. | `apps/erp-web/package.json` |
| Backend | Java 21, Spring Boot 3.5.7 (web, JDBC, security, validation). A modular monolith in `services/erp-api`, package `lk.dexlanka.erp`. Plain JDBC through `platform/Store`, no ORM. | `services/erp-api/pom.xml`; `audit/foundation.md` "How it actually works" |
| Database | PostgreSQL with Flyway. Embedded PostgreSQL for the demo and for tests. PostgreSQL 17 in Docker Compose and in the Windows installer. | `compose.yaml`; `audit/foundation.md` "Baseline" |
| Deployment | Windows is the primary target (PowerShell scripts, installer, encrypted backups). Docker Compose with Caddy is a candidate path that has never been executed. | `audit/foundation.md` flow 4 |
| Feature slots | V1–V67 in the slot table. Migrations on `main` stop at V48. V49–V54 are reserved by another Claude session and are not built. V59–V67 were delivered without migrations. | `services/erp-api/README.md` slot table; `AGENTS.md` claims table |

## How this audit was done

1. The lead split the master prompt into domains and gave each auditor the same brief: read only, cite `path:line`
   for every status, grep under several names before marking anything MISSING, and name a test class before marking
   anything VERIFIED COMPLETE.
2. Six auditors worked in parallel on branch `phase0-enterprise-audit`:

   | Domain key | Phases | Prefixes | CSV rows |
   |---|---|---|---:|
   | `platform` | P1 Organization, P2 Security and audit trail, P3 Workflow, P20 Integration, P22 AI | ORG, SEC, WF, INT, AI | 167 |
   | `finance` | P4 Finance and manufacturing accounting | FIN, MFA | 65 |
   | `supply` | P5 WMS, P6 SCM, P16 Logistics | WMS, SCM, LOG | 87 |
   | `manufacturing` | P7 MFG, P8 APS, P9 MES, P10 QMS, P11 EAM, P12 PLM | MFG, APS, MES, QMS, EAM, PLM | 165 |
   | `commercial` | P13 CRM, P14 HRM, P15 Projects, P17 Portals, P18 DMS, P19 BI, P21 Localization | CRM, HRM, PRJ, PRT, DMS, BI, L10N | 142 |
   | `foundation` | P23 Architecture and DB, P24 UX, P25 Testing and deployment, P26 Integration map | ARC, DB, UX, TST, DEP, MAP | 140 |

3. The foundation auditor ran the baseline tests (see `01-codebase-audit.md`). The others did not run tests, so
   that two Maven runs would not overwrite each other's `target/` folder (`audit/supply.md` "Not inspected").
4. The lead re-read the most serious findings in the code (see the list in `01-codebase-audit.md`).
5. Two writers combined the audits into the numbered documents in this folder.

## Status vocabulary

The audit brief allowed nine statuses. Seven are used.

| Status | Meaning | Rows |
|---|---|---:|
| VERIFIED COMPLETE | Code exists and a named test exercises it. Five of the six auditors read the test name and some of its body; they did not run it. The foundation run passed the whole API suite at the same commit, so the named backend tests passed then. A passing test does not prove that it checks everything the row claims. | 211 |
| IMPLEMENTED UNVERIFIED | Code exists, but no test was found that exercises it. | 34 |
| PARTIALLY IMPLEMENTED | Some of the requirement exists; the `problems` column says what is missing. | 252 |
| MISSING | No code was found after grepping under several names. | 259 |
| BROKEN | Code exists and defeats the control it should provide. | 1 (CRM-024) |
| BLOCKED | Cannot be built without hardware, credentials or a specialist. | 5 |
| NOT APPLICABLE | Does not apply to the current product (for example, uploads before any upload exists). | 4 |
| UI ONLY, DUPLICATED | Allowed by the brief; no auditor used them. | 0 |

A status describes how much of the feature exists. The priority describes how urgent the remaining gap is. So a
row can be VERIFIED COMPLETE and P0 at the same time (FIN-031: reversing journals work and are tested, but they can
reverse entries that belong to documents).

Priority, from the audit brief: **P0** = release blocker, integrity or security defect; **P1** = needed for an
enterprise release; **P2** = important, planned later; **P3** = keep as is or minor. Complexity: S, M, L, XL.
Migration: Y if the fix needs a schema change. Finding severities in the domain reports use High, Medium, Low and
Info. No auditor reported a Critical finding.

## Where things live

| What | Where |
|---|---|
| Domain audit reports (source for everything here) | `docs/enterprise-upgrade/audit/{platform,finance,supply,manufacturing,commercial,foundation}.md` |
| Domain requirement rows | `docs/enterprise-upgrade/audit/*.csv` |
| File coverage register (199 rows: path, kind, files, lines, auditor) | `docs/enterprise-upgrade/audit/coverage.csv` |
| Combined requirement register (766 rows, sorted by id) | `docs/enterprise-upgrade/REQUIREMENTS.csv` |
| This overview, coverage, architecture, gaps, requirements, target architecture, database, security, workflows | `00-` to `08-` in this folder |
| Roadmap, phase plans and agent handoff | `09-` to `17-` and `AGENT_HANDOFF.md` in this folder (written separately) |
| Product state before this audit | `docs/FEATURES.md`, `docs/ROADMAP.md`, `docs/VERIFICATION.md` |
| Architecture decisions | `docs/architecture/ARCHITECTURE.md` (ADR-001 to ADR-012) |
| Backend conventions and slot table | `services/erp-api/README.md` |
| Work claims between tools | `AGENTS.md` |

## Document map

| File | Content |
|---|---|
| `00-project-overview.md` | This file |
| `01-codebase-audit.md` | What was inspected, what was not, baseline test results, facts the lead checked |
| `02-current-architecture.md` | The system as it works today |
| `03-feature-gap-analysis.md` | Status counts and top gaps per master-prompt phase |
| `04-enterprise-requirements.md` | How `REQUIREMENTS.csv` is organized, and the full P0 list |
| `05-target-architecture.md` | The simplest architecture that meets the goals |
| `06-database-analysis.md` | Schema integrity, gaps and proposed changes |
| `07-security-audit.md` | Security findings ranked, OWASP mapping, what needs a pen test |
| `08-business-workflows.md` | End-to-end business flows as they work today, with breaks marked |
| `09-development-roadmap.md` to `17-production-readiness.md`, `AGENT_HANDOFF.md` | Roadmap (EP-0 to EP-13), testing, migration and deployment strategy, risks, progress, decisions, regression results, production readiness, agent handoff (written separately) |
