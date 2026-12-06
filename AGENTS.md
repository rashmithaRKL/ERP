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
| V49–V51 | Claude Code (lead session) | in progress | year-end close and annual statements; bank reconciliation; costing variance drivers |
| V52–V54 | Claude Code (lead session) | reserved, next | workforce and HR basics; industry starter packages; subscription billing on the operator console |
| V55–V58 | Claude Code (lead session) | planned after V52–V54 | field-level cost visibility by role; background exports and cursor paging at scale; multi-currency; integration pass |

## Open items no one has claimed yet

Take one of these (reserve it first): accessibility review and fixes (contrast, keyboard, screen readers); security
testing and operational monitoring/alerting; e-invoicing and PDF invoices; customer portal; inter-factory transfers
and site-to-site custody; budgets and cost centres; recurring journals. See `docs/ROADMAP.md` for the release blockers.

## Things never to commit

Local tool folders and secrets: `.claude/`, `.mcp.json`, `CLAUDE.md`, `CLAUDE.local.md`, `graphify-out/`,
`.code-review-graph/`, `.token-savior-cache/`, `.token-savior-checkpoints/`, `.rtk/`, `dev-licensing/`, `.local/`.
They are in `.gitignore`; keep them there.
