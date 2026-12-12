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
| V84 | Claude Code → Codex handoff | in validation on `pos-v84` | point of sale: registers, cashier sessions, checkout, payments, receipts, returns, stock and ledger postings (package `pos`, page `/pos`, CASHIER role, POS plan module). Keep the slot reserved until release verification and merge. |

## Today's plan — Thursday 11 December 2026 (Claude Code lead session)

Claude is doing the following. **Codex and other sessions: do not start, rebuild or refactor any of it.**

1. **V79–V83** (delivered 12 December 2026): the lead's year-end close, bank reconciliation, costing variances,
   workforce/HR and industry starter packages (built as V49–V53, renumbered above V78), including EP-1 read rules for
   their endpoints and the HR role.
2. **V84 point of sale** (package `pos`, page `/pos`): Claude's backend and cart components were handed off to Codex
   on 12 December 2026. Continue validation on `pos-v84`, which includes the V79–V83 integration and connects the till,
   register setup, receipts, returns and reports to the POS API.

Areas Claude edits heavily — **avoid changing these until they are marked delivered here**: packages `accounting`
(year-end), `banking`, `costing`, `workforce`, `industry`, `pos`; the role lists (`ReadAccess.ROLES`,
`FieldAccess`, the users role constraint), `entitlements/modules.json`, `RoleAccessMatrixTest`, the demo personas;
`pages/AccountingPage.tsx`, `pages/AdministrationPage.tsx`, the new `/workforce`, `/costing` and `/pos` pages; slot
rows V79–V84.

Merge order: if V79–V83 reach `main` before V72–V78, the owners of the unmerged lower slots renumber above the highest
row (rule above). Claude fetches first and merges finished V76–V78 branches before V79–V83 when they are ready. POS
receipt numbers use a per-register counter until EP-2c (V75) numbering series land; moving POS onto a series is a
follow-up for whoever lands second.

## Open items no one has claimed yet

Take one of these (reserve it first): security penetration testing and hardening review; statutory e-invoicing
submission; customer portal; inter-factory transfers and site-to-site custody; budgets and cost centres; recurring
journals. (Accessibility, health and backup monitoring and invoice PDFs were delivered by Codex as V59–V62.) See `docs/ROADMAP.md` for the release blockers.

## Things never to commit

Local tool folders and secrets: `.claude/`, `.mcp.json`, `CLAUDE.md`, `CLAUDE.local.md`, `graphify-out/`,
`.code-review-graph/`, `.token-savior-cache/`, `.token-savior-checkpoints/`, `.rtk/`, `dev-licensing/`, `.local/`.
They are in `.gitignore`; keep them there.
