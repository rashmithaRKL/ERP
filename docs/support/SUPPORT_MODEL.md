# Support model (MB-32a)

This page says who helps whom, how fast we aim to respond, and who does what when something goes wrong. It covers
the shop-floor and back-office product as it exists today. Anything marked **proposal** needs the owner's decision
before it is promised to a customer. Anything marked **planned (MB-xx)** is not built yet.

Related pages: [Runbooks](RUNBOOKS.md) for step-by-step incident procedures, [Role guides](ROLE_GUIDES.md) for
cashiers, shop managers, accountants and administrators, [Operations](../deployment/OPERATIONS.md) for deployment and
recovery, and section 18 of the [multi-business plan](../MULTI_BUSINESS_PLAN.md) for the full programme scope.

## 1. Support tiers

| Tier | Who | Handles | Hands up when |
|---|---|---|---|
| 0. Self-service | Everyone | This documentation, the role guides, the in-app help, the messages the app shows (for example "Earlier-day shift") | The guide does not solve it |
| 1. Client administrator | The customer's own ADMIN user (see section 4) | Users, passwords, registers, price book, approval rules, day-to-day questions from staff, first look at any incident | The problem is outside the client's own settings, data looks wrong in a way a reversal cannot fix, the app is unavailable, or a security concern |
| 2. DexLanka support | DexLanka support desk (proposal: one named contact per client plus a shared desk) | Reproduce, diagnose, explain, workaround, platform operator actions (activation links, workspace suspension and reactivation), restore drills, upgrades | A defect, data repair, or anything needing code or database changes |
| 3. DexLanka engineering | Developers on the product | Fixes, emergency patches, database repair under change control, security incident lead | n/a |

A staff member talks to their shop manager or client administrator first. Only the client administrator (and one
named deputy; proposal) contacts DexLanka. That keeps one history per client and stops duplicate tickets.

## 2. Severity levels and response targets

> **Proposal for the owner to confirm.** These numbers are targets to discuss, not commitments. Hours are
> **Asia/Colombo business time** unless marked 24x7. The owner must decide the hours of cover (business hours only, or
> extended trading hours for shops that trade evenings and weekends) before any contract quotes them. No on-call
> rota exists today.

| Severity | Meaning | Example | First response (target) | Update every | Workaround or fix target |
|---|---|---|---|---|---|
| S1 Critical | The business cannot trade or data or money is at risk. Includes any suspected data leak between customers and any suspected security incident | All tills cannot sell, the app is down, a restore is needed, suspected cross-customer data exposure, posted money wrong in bulk | 1 hour, including outside business hours when the contract includes extended cover | 2 hours | Workaround within 4 hours, fix or restore plan within 1 business day |
| S2 High | A core function fails for some users or one site, a workaround exists but is costly | One register cannot close its shift, card terminal mismatch cannot be reconciled, period close blocked on the last day of the month, administrator locked out | 4 business hours | 1 business day | 2 business days |
| S3 Normal | A function fails with a simple workaround, or a report or screen is wrong without financial effect | A label prints at the wrong size, a filter shows the wrong rows, a user cannot reset a password themselves | 1 business day | 3 business days | Next scheduled release |
| S4 Question | How do I, a feature request, a documentation gap | "How do I add a second register?" | 2 business days | n/a | Answer or backlog item |

Rules for severity:

- The client suggests a severity. DexLanka may change it with a reason, and tells the client when it does.
- Anything that could expose one customer's data to another, or lets money post incorrectly without a visible
  correction path, is S1 and a release blocker (programme rule 11 in `AGENTS.md`).
- A cash or card difference that is already visible and explainable (a count shortage on a closed shift) is S3, not
  S1. It is an accounting matter, handled through the shift review, see Runbook 3.

## 3. Escalation path

1. **Staff member** tells the **shop manager** (the SALES role in the app) or, for accounts and settings, the
   **client administrator**.
2. **Client administrator** works the matching [runbook](RUNBOOKS.md) and, if it does not resolve the problem, opens a
   request with DexLanka support. Include: workspace name, register, user (email, not password), time of the event,
   what was on screen, the **reference** at the end of any server error message (it looks like `(reference 1a2b3c4d)`),
   and the severity the client suggests.
3. **DexLanka support (tier 2)** acknowledges within the target, reproduces, and either gives a workaround or
   escalates to engineering. For S1 the support lead is told at once, and the owner is told if data or security is
   involved.
4. **Engineering (tier 3)** fixes under the normal rules: a code change reviewed and tested, migrations never edited
   after release, emergency fixes still go through review (section 6).
5. **Closing**: DexLanka confirms with the client administrator that the fix works. An S1 or S2 gets a short written
   summary (what happened, impact, cause, what changed, what the client should do differently).

Never send passwords, activation links, backup passphrases, two-step recovery codes or card numbers by e-mail, chat
or ticket. See the handling rules in section 5.

## 4. Who handles what

| Area | Client administrator and shop manager | DexLanka |
|---|---|---|
| Users, roles, passwords, deactivation | **Client**: Administration, Users (add, role change, reset password, reset two-step sign-in, deactivate) | Only when no administrator can sign in |
| First administrator of a new workspace | Client sets own password from the activation link | Platform operator provisions the workspace and issues or re-issues the activation link |
| Registers, payment methods, price book, quick keys, supervisor PINs, void and no-sale limits | **Client** (SALES or ADMIN) | Advice |
| Daily till problems: parked sales, reprints, drawer, count differences | **Shop manager** | Advice, defects |
| Earlier-day shifts and shift reviews | **Shop manager** (a different manager from the shift's owner) | Defects only |
| Approval policies, accounting periods, journal reversals | **Client** (ADMIN, FINANCE) | Advice, defects |
| Imports (items, customers, opening stock) | **Client** prepares and runs CSVs | Template defects, large or failed imports |
| Backups: confirm that they run, copy to offsite storage, keep the private key and passphrase safe | **Client** (they own the offsite copies and the keys; see Operations, Key custody) | Install and monitor on managed hosting, run restore drills, perform restores |
| Restores and upgrades | Approves the window | **DexLanka** performs (self-hosted installations: DexLanka guides the client's IT person) |
| Hardware (printers, scanners, drawer, card terminal, scale) | **Client** supplies and installs; keeps a record of model and driver | Compatibility advice. A tested compatibility matrix is **planned (MB-10d)** |
| Card terminal provider and settlement | **Client** with the card provider | No integration is built: the till records the approval the cashier confirms. A payment state machine is **planned (MB-27d)** |
| Platform: hosting, TLS, workspace suspension, licensing files, database roles | n/a | **DexLanka** (or the client's IT on a self-hosted installation, guided by Operations) |
| Security incident | Reports at once, preserves evidence, does not delete anything | Leads the response (section 7) |
| Training | Trains new staff using the [role guides](ROLE_GUIDES.md) | Initial training and pilot-day support (proposal) |

## 5. Handling sensitive information

- Activation links are single use and expire after 24 hours. Send one through a channel separate from the welcome
  note. Never put one in a ticket, chat or shared note. If one is lost or may have reached the wrong person, issue a
  new one (the old one then stops working).
- A temporary password from an administrator's *Reset password* is shown **once**. Share it through the approved
  private channel. If it is lost, reset again.
- Backup private keys, passphrases and the two-step sign-in encryption key stay with the client's key custodians, never
  on the server and never with DexLanka unless the client hands them over for a specific restore.
- Support staff never ask for a user's password. They ask for the workspace name, time, screen and error reference.
- A support person who must look at customer data asks the client administrator first and records why.

## 6. Maintenance windows, releases and updates

| Topic | Today | Planned or proposal |
|---|---|---|
| Version support | Hosted: the latest version. Self-hosted: the current and previous minor version (policy from the plan) | Confirm in the contract |
| Release notes | `docs/FEATURES.md` and `docs/VERIFICATION.md` hold what changed | A short customer-facing release note per release (proposal) |
| Upgrade procedure | Windows server: `Update-ErpServer.ps1` takes an encrypted pre-upgrade backup and a local rollback copy first, with `Undo-ErpServerUpdate.ps1` for rollback. Docker candidate: back up, then deploy. See Operations, "Upgrade and rollback" and "Updates and failure handling" | Hosted deploy, rollback and the migration-failure procedure: [DEPLOY_ROLLBACK.md](../operations/DEPLOY_ROLLBACK.md) (MB-14b; Docker path not yet drilled). Infrastructure duties hosted vs on-prem: [RESPONSIBILITY_MATRIX.md](../operations/RESPONSIBILITY_MATRIX.md) (MB-14c). Canary or blue-green needs two API instances (not built) |
| Maintenance windows | Some migrations (V98, V100) need the API stopped and the tills closed. Operations says which | Fixed monthly window and 5 business days' notice (proposal) |
| Status page | None | **Planned (rest of MB-32, not yet a row)**. Until then DexLanka tells the client administrator directly |
| Emergency fix | Same review, tests and migration rules as any change. Never edit an existing migration. Never repair posted data by editing it | Named approver for an out-of-hours deploy (proposal) |
| Backups and restore drill | Windows path drilled on 3 December 2026 (RPO 28 s, RTO 15 s on 24 MB of demo data). Docker path not drilled. Point-in-time recovery (WAL archiving) is **planned (MB-31a)**: today the recovery point is the last daily backup | Drill on each customer's own data before agreeing an RTO (see Runbook 6) |
| Business continuity | The local server keeps working without internet if LAN, power and database are up. The till never sells offline (see Runbook 1). Offline selling is **planned (MB-29)** | Downtime procedure card for each shop: paper receipts, entered after recovery (proposal) |
| Customer offboarding and data export | Reports and CSV exports exist (audit trail, ledgers, reports). Licence expiry makes the workspace read-only, never deletes data | A full-data export and certified deletion procedure after legal review is **planned (MB-12c, MB-31b)** |

## 7. Security incident and breach response

Today there is no automated breach tooling. The procedure is manual and a proposal until the owner and legal advice
confirm it:

1. **Contain**: the client administrator deactivates affected users (Administration, Users, Deactivate) and resets
   two-step sign-in or passwords where an account may be compromised. Evidence stays untouched.
2. **Report**: to DexLanka as S1, by phone where possible. Say what is suspected and since when.
3. **Investigate**: DexLanka reads **Administration, Sign-in activity**, the **Audit trail** and the API log (search the
   error reference). Platform-level events (blocked activation attempts) are in the `security_events` table.
4. **Decide**: the owner and legal advice decide whether personal data was affected and whether the Data Protection
   Authority and the customers concerned must be told, and by when. The statutory duties and timelines are
   **planned for review (MB-30b)**. Do not promise a notification time to a client before that review.
5. **Recover and learn**: rotate affected secrets, restore from backup if data was damaged, and write the summary.

## 8. What is not built yet

| Need | Status |
|---|---|
| Public status page and maintenance notices | Planned (rest of MB-32) |
| Ticketing tool and support portal | Not chosen (owner decision). Until then a shared mailbox and a log kept by the support lead |
| E-mail delivery of activation links straight to the administrator | Planned (MB-20a) |
| Offline selling on a till | Planned (MB-29) |
| Tested hardware matrix and receipt recovery after a printer fault | Planned (MB-10d, MB-10e) |
| Card payment state machine and terminal integration | Planned (MB-27d) |
| Point-in-time recovery | Planned (MB-31a) |
| Self-service unlock of a locked sign-in account | Not built. Locks end by themselves after 15 minutes; early release needs database access |
| Screen to clear a supervisor PIN lockout | Not built (an administrator API call exists, see Runbook 4) |
| In-app guides and tours | Not built. These pages are the guides |

## 9. Decisions for the owner

1. Confirm or change the severity table and the hours of cover (section 2).
2. Decide whether S1 cover outside business hours is offered, and at what price.
3. Name the support lead, a deputy, and the shared mailbox or ticket tool.
4. Confirm the version support policy and the monthly maintenance window.
5. Decide who signs off the breach procedure with legal advice (section 7).
