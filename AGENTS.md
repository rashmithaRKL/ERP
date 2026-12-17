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

## Today's plan — Thursday 11 December 2026 (Claude Code lead session)

Claude is doing the following. **Codex and other sessions: do not start, rebuild or refactor any of it.**

1. **V79–V83** (delivered 12 December 2026): the lead's year-end close, bank reconciliation, costing variances,
   workforce/HR and industry starter packages (built as V49–V53, renumbered above V78), including EP-1 read rules for
   their endpoints and the HR role.
2. **V84 point of sale** (package `pos`, page `/pos`): delivered 12 December 2026 (Claude, with a Codex handoff for the
   workspace wiring). Codex V76–V78 merged right after it as V85–V87. Open POS follow-ups: warehouse-scoped users at the
   till, additional GS1 variable-measure label layouts, persisted PIN attempt limits, offline queued sales, promotions/loyalty/gift cards.

Areas Claude edits heavily — **avoid changing these until they are marked delivered here**: packages `accounting`
(year-end), `banking`, `costing`, `workforce`, `industry`, `pos`; the role lists (`ReadAccess.ROLES`,
`FieldAccess`, the users role constraint), `entitlements/modules.json`, `RoleAccessMatrixTest`, the demo personas;
`pages/AccountingPage.tsx`, `pages/AdministrationPage.tsx`, the new `/workforce`, `/costing` and `/pos` pages; slot
rows V79–V84.

Merge order: if V79–V83 reach `main` before V72–V78, the owners of the unmerged lower slots renumber above the highest
row (rule above). V79–V83 landed first on 12 December 2026, so Codex's finished V76–V78 were renumbered to V85–V87 and merge after V84. EP-2 (V72–V75) must also renumber above the highest row before it merges. POS
receipt numbers use a per-register counter until EP-2c (V75) numbering series land; moving POS onto a series is a
follow-up for whoever lands second.

## Open items no one has claimed yet

**Multi-business white-label plan V2.2 (architecture approved by the owner 15 December 2026, D1):** `docs/MULTI_BUSINESS_PLAN.md`
holds phases MB-0 to MB-32, the verified status audit, release scope (R1 = retail/grocery), launch gates and the
per-subphase status table (section 20, the authoritative dependency list). The first item after approval is MB-0g
(operator credential hotfix). Claim the phase here and in the plan's section 20 (reserve its slot first).

Take one of these (reserve it first): security penetration testing and hardening review; statutory e-invoicing
submission; customer portal; inter-factory transfers and site-to-site custody; budgets and cost centres; recurring
journals. (Accessibility, health and backup monitoring and invoice PDFs were delivered by Codex as V59–V62.) See `docs/ROADMAP.md` for the release blockers.

## Hand-over, 16 December 2026 (Claude lead session stopped by its usage limit)

Next steps for whoever continues (in this order, AGENTS.md rules apply):
1. **V98 review:** independent financial review of `git diff e2c2c0e phase27-v98` (TRUNCATE guard coverage, the
   duplicate pre-check that skips an index with a Flyway WARN, index scoping and false positives, concurrent duplicate
   receipts give a clean 409 with full rollback, document-number retry). Fix findings on the branch, run all gates.
2. **V99 combine:** create `phase10-v99` from `phase10-v99-api`, merge `phase10-v99-web`, check the web against the
   backend's "As built" notes (quote `refunds` field; `LINE` voids now need a positive `quantity`), run all gates, then
   an independent review of the combined branch.
3. Merge in slot order on `main`: V98 then V99; mark rows delivered here, in the README slot table, plan section 20 and
   `docs/VERIFICATION.md`; run the gates on `main`; push.
4. Open owner questions: installation list (MB-0b, D25); stale-branch clean-up (MB-0e, D21); whether Claude takes
   MB-1a/MB-1b from Codex; void pre-V97 temporary passwords; activation links for workspace-admin user resets.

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
12. **Wave 1 integration owner (MB-0f, 16 December 2026): the Claude lead session.** It alone edits the hot-spot files in
    rule 3, merges branches into `main` in slot order, runs the gates and updates plan section 20. Codex and the second
    Claude account send hot-spot changes as a patch or a note in `.claude/codex-handoff.md`. When the lead session is
    unavailable, the next agent to take over names itself here before editing a hot-spot file.

## Things never to commit

Local tool folders and secrets: `.claude/`, `.mcp.json`, `CLAUDE.md`, `CLAUDE.local.md`, `graphify-out/`,
`.code-review-graph/`, `.token-savior-cache/`, `.token-savior-checkpoints/`, `.rtk/`, `dev-licensing/`, `.local/`.
They are in `.gitignore`; keep them there.
