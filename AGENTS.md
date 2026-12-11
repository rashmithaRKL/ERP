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
| V49–V51 | Claude Code (lead session) | V50 and V51 built, merging after V49 | year-end close and annual statements; bank reconciliation; costing variance drivers |
| V52–V54 | Claude Code (lead session) | V52 and V53 in progress, V54 reserved | workforce and HR basics; industry starter packages; subscription billing on the operator console |
| V55–V58 | Claude Code (lead session) | planned after V52–V54 | field-level cost visibility by role; background exports and cursor paging at scale; multi-currency; integration pass |
| V59–V62 | Codex | delivered 6 December 2026 | accessibility fixes; operational health monitoring; customer invoice PDF output; backup and restore-drill monitoring |
| V63 | Codex | delivered 6 December 2026 | Ask ERP read-only assistant, local help and OpenRouter free model pilot |
| V68–V70 | Claude Code and Codex (EP-1 handoff) | delivered 11 December 2026 | EP-1 integrity and access hardening from `docs/enterprise-upgrade/09-development-roadmap.md`: read gating and cost fields (no migration), audit and sign-in (V68), ledger/close/credit controls (V69), recall/BOM/count (V70), bounded reads (no migration) |
| V71 | Claude Code | delivered 11 December 2026 | Ask ERP report builder with analysis and PDF download (package `assistant`, `features/assistant`; no migration) |
| V72–V75 | Claude Code (EP-2 session) | reserved 11 December 2026 | EP-2 organization model from `docs/enterprise-upgrade/09-development-roadmap.md`: company layer and memberships (V72), site-correct stock flows (V73), site/department/cost-center scope (V74), numbering series (V75). Note: V49–V54 claims are below V71 and must be renumbered above the highest delivered migration before they are built (Flyway `outOfOrder=false`) |

## Today's plan — Saturday 6 December 2026 (Claude Code lead session)

Claude is doing all of the following today. **Codex: do not start, rebuild or refactor any of it.**

1. Finish and merge wave 1 in migration order: **V49** year-end close and annual statements (package `accounting`,
   Accounting → Year-end), **V50** bank reconciliation (package `banking`, Accounting → Bank reconciliation),
   **V51** costing variance drivers (package `costing`, `/costing`). Includes adding the bank-statement import
   preview to `EntitlementInterceptor.READ_PREVIEWS`.
2. Run all gates on `main`, recreate the demo database if needed, check the new screens in Brave, push.
3. Start wave 2: **V52** workforce and HR basics, **V53** industry starter packages, **V54** subscription billing on
   the operator console.

Areas Claude edits heavily today — **Codex, avoid changing these files until Claude marks the waves delivered here**:
packages `accounting`, `banking`, `costing`, `operator`, `platform` (entitlements, session guard), `reporting`;
`pages/AccountingPage.tsx`, `pages/OperatorPage.tsx`, `pages/AdministrationPage.tsx`, the manufacturing-order drawer,
`entitlements/modules.json`, `RoleAccessMatrixTest`, `services/erp-api/README.md` slot table rows V49–V58, and the
docs sections for V49–V54.

**Codex today:** pick from the open items below, use migration numbers **V64 and up** (V59–V63 are Codex's), reserve the slot on `main`
first (rule above), and keep away from the files listed. If a migration with a higher number than yours reaches `main`
before yours is merged, renumber your unmerged migration above it (rename the file and the slot row) before merging —
Flyway refuses out-of-order versions. Claude does the same for V55–V58.

## Open items no one has claimed yet

Take one of these (reserve it first): security penetration testing and hardening review; statutory e-invoicing
submission; customer portal; inter-factory transfers and site-to-site custody; budgets and cost centres; recurring
journals. (Accessibility, health and backup monitoring and invoice PDFs were delivered by Codex as V59–V62.) See `docs/ROADMAP.md` for the release blockers.

## Things never to commit

Local tool folders and secrets: `.claude/`, `.mcp.json`, `CLAUDE.md`, `CLAUDE.local.md`, `graphify-out/`,
`.code-review-graph/`, `.token-savior-cache/`, `.token-savior-checkpoints/`, `.rtk/`, `dev-licensing/`, `.local/`.
They are in `.gitignore`; keep them there.
