# 17 — Production readiness

**Summary.** DexLanka Manufacturing Pro is **not enterprise-ready**. This checklist has 44 items. 4 are ready, 9
are partial, 30 are not ready and 1 is blocked on outside specialists. The ready items are real strengths: a
balanced, immutable, NUMERIC ledger; tenant isolation; MFA; and a green regression suite of 638 API tests. They do not
outweigh the 15 open P0 requirement rows:

- reads are not role-gated on the server;
- a GL reversal can desync the subledgers;
- period close can skip its checklist;
- credit limits are warnings only;
- recall containment leaks lots;
- the audit trail does not identify users;
- server errors leave no log.

The operating basics of an enterprise deployment are also missing: point-in-time recovery, high availability, load
evidence, browser end-to-end tests, a penetration test, multi-company and a workflow engine. Statutory tax and payroll
content has not been validated by specialists. This document claims no certification, compliance or penetration test
result. Sources: the six audit reports and CSVs (row ids per item), `docs/ROADMAP.md` ("Production release blockers")
and `docs/deployment/OPERATIONS.md`.

The checklist follows the master prompt's production-readiness section (§44), through the condensed requirement
groups P2 (security), P4 (finance), P10 (quality), P23 (architecture), P25 (testing and deployment) and P1/P3
(organization and workflow). Each item cites the audit row that decides its status.

**Status key.**

- **Ready:** verified by a test that passed in the baseline, with no open defect.
- **Partial:** built, but with a known gap or never verified in a real deployment.
- **Not ready:** missing, or with an open P0/P1 defect.
- **Blocked:** needs an outside party.

## Checklist

### Security and access

| # | Item | Status | Evidence | Closing phase |
|---|---|---|---|---|
| 1 | Server-side authorization on every endpoint, reads included | Not ready | SEC-017, SEC-047, TST-005 (P0); platform F1 | EP-1a |
| 2 | Configurable roles, permissions and segregation of duties that bind ADMIN | Not ready | SEC-001, SEC-002, SEC-008 (P0); platform F4, F12 | EP-3 |
| 3 | Cost and price fields hidden from roles that must not see them | Not ready | SEC-004, SEC-050; platform F2 | EP-1a, EP-3 |
| 4 | Tenant isolation | Ready | SEC-006, SEC-055, ORG-020 verified; 38+ test classes probe another tenant. Caveat: convention-based, no RLS (platform F18). | RLS in EP-2 |
| 5 | Multi-factor authentication | Ready | SEC-009 verified (V17, ADR-008) | — |
| 6 | Brute-force protection that works behind the proxy, with per-account lockout | Not ready | SEC-018, SEC-051; platform F5 | EP-1b |
| 7 | Audit trail with user id, entity, before/after and correlation id; tamper-resistant | Not ready | SEC-057 (P0), SEC-061, 062, 064, 066, SEC-014; platform F3, F6 | EP-1b, EP-3 |
| 8 | Sign-in and security event monitoring | Not ready | SEC-023; platform F8 | EP-1b, EP-13 |
| 9 | Dependency, secret and static scanning in CI | Not ready | SEC-021; platform F13 | EP-13 (PL-11) |
| 10 | External penetration test, findings resolved | Not ready | SEC-022; `AGENTS.md` open items | EP-13 (external) |
| 11 | TLS in transit and managed secrets | Partial | SEC-015 (unverified), SEC-020; Caddy in Docker, PKCS#12 in Windows LAN mode | EP-13 |
| 12 | Encryption at rest | Partial | SEC-016; depends on the customer platform | external |

### Data integrity and finance

| # | Item | Status | Evidence | Closing phase |
|---|---|---|---|---|
| 13 | Balanced, immutable ledger with exact money precision | Ready | FIN-036, FIN-042, FIN-043, DB-007 verified; 0 float columns; deferred balance trigger | — |
| 14 | Subledgers (AR, AP, stock) stay consistent with the GL | Not ready | FIN-006 (P0); finance F1; lead-verified `ReversalService.java:37-56` | EP-1c |
| 15 | Period close enforces its reconciliation checklist | Not ready | FIN-030 (P0); finance F2 | EP-1c |
| 16 | No duplicate posting, enforced by the database | Partial | FIN-041 (P0, partial); idempotency keys verified; no DB source key | EP-1c, EP-5 |
| 17 | Credit control enforced on the server; limit changes segregated | Not ready | CRM-022 (P0), CRM-024 (P0, BROKEN), CRM-023 | EP-1c |
| 18 | Bank reconciliation and year-end close | Not ready | FIN-011, FIN-050; V49 and V50 reserved, not on main | lead session / EP-5 |
| 19 | Sequential, gap-free fiscal document numbering | Not ready | ARC-027, WF-011; foundation F3 | EP-2 |
| 20 | Statutory tax invoice format and validated tax, payroll and privacy content | Blocked | L10N-008, HRM-019 and HRM-031 BLOCKED; commercial findings 5 and 15; finance blockers | EP-12, EP-10 (specialists) |
| 21 | Recall containment holds every affected lot | Not ready | QMS-015, MAP-018 (P0); manufacturing F1 | EP-1d |
| 22 | Production output and reservations respect site and warehouse | Not ready | supply F2, F3; lead-verified `ManufacturingService.java:424-428` | EP-2 |

### Operations

| # | Item | Status | Evidence | Closing phase |
|---|---|---|---|---|
| 23 | Server errors logged with a correlation id | Not ready | ARC-022 (P0); foundation F1 | EP-1b |
| 24 | Health monitoring and metrics | Partial | ARC-021: readiness probe and outage events (V60); no metrics, no liveness/readiness split | EP-13 |
| 25 | Automated, encrypted, verified backups with offsite copies | Partial | ARC-016 (unverified): Windows DLBK1 backups; SYSTEM task never registered on a clean machine; offsite copy manual; Docker unscheduled | EP-13 |
| 26 | Restore drill proven | Partial | ARC-020: one Windows drill on 24 MB demo data (RPO 28 s, RTO 15.2 s); Docker never drilled | EP-13 |
| 27 | Point-in-time recovery | Not ready | ARC-017; RPO up to about 24 h | EP-13 (F-6) |
| 28 | High availability and a DR site | Not ready | ARC-023, ARC-018 | EP-13 |
| 29 | Agreed RPO/RTO with the customer | Not ready | ARC-019 | external |
| 30 | Load and stress evidence | Not ready | ARC-024, TST-009; tenant-wide lock (ADR-002) | EP-13 (F-5) |
| 31 | More than one API instance (shared sessions and limits) | Not ready | ARC-013; in-memory sessions and counters | EP-13 |

### Testing

| # | Item | Status | Evidence | Closing phase |
|---|---|---|---|---|
| 32 | Automated regression suite green | Ready | 638 API tests, 0 failures; 183 web; 22 installer (`16-regression-test-results.md`) | — |
| 33 | CI runs every gate | Partial | DEP-001, TST-007: vitest, web format and installer tests missing | EP-13 (F-0b) |
| 34 | Browser end-to-end scenarios A–I, with accessibility and viewport checks | Not ready | TST-003 missing; scenarios F and H impossible today; only scenario D fully verified | EP-13 (F-7) |
| 35 | Concurrency and fault-injection tests | Not ready | TST-010 (1 race test), TST-022 | EP-1c, EP-13 |
| 36 | User acceptance testing with a customer | Not ready | TST-008: cases exist in `docs/workflows/ACCEPTANCE.md`, none executed with a customer | external |

### Deployment and releases

| # | Item | Status | Evidence | Closing phase |
|---|---|---|---|---|
| 37 | Signed installer accepted on a clean Windows machine | Not ready | V44 unsigned; acceptance pending | EP-13 (external certificate) |
| 38 | Upgrade and rollback procedure | Partial | DEP-013, DEP-014 (unverified); drilled once on demo data; Docker has no rollback | EP-13 |
| 39 | Continuous delivery, staging and versioned releases with a changelog | Not ready | DEP-002, 003, 004, 005; version hardcoded 0.1.0 | EP-13 (F-8) |

### Organization, workflow and support

| # | Item | Status | Evidence | Closing phase |
|---|---|---|---|---|
| 40 | Multi-company with company-level isolation | Not ready | ORG-001, SEC-007; TST-021 missing | EP-2 |
| 41 | Multi-level approvals with notifications | Not ready | WF-001, WF-006 missing | EP-4 |
| 42 | User manuals per role and contextual help | Partial | DEP-009, UX-024 | EP-13 (F-8), EP-12 |
| 43 | Support process, SLAs and incident response | Not ready | DEP-011, DEP-012, DEP-016 | EP-13 (F-8) |
| 44 | Knowledge base | Not ready | DEP-010 | EP-13 (F-8) |

**Tally.** 44 items:

| Status | Count | Items |
|---|---|---|
| Ready | 4 | 4, 5, 13, 32 |
| Partial | 9 | 11, 12, 16, 24, 25, 26, 33, 38, 42 |
| Not ready | 30 | 1, 2, 3, 6, 7, 8, 9, 10, 14, 15, 17, 18, 19, 21, 22, 23, 27, 28, 29, 30, 31, 34, 35, 36, 37, 39, 40, 41, 43, 44 |
| Blocked | 1 | 20 |

## Conclusion

The system is **not enterprise-ready**, and is not ready for unsupervised production use with real financial data.
The reasons, in order of weight:

1. **Controls that should stop errors do not stop them.**
   - Any signed-in role can read purchasing, inventory and sales data through the API.
   - Costs reach every role.
   - A finance user can reverse a document's GL entry and desync the subledgers.
   - Periods close past failing reconciliations.
   - Credit limits only warn, and SALES can raise them.
   - Recalled lots can ship.
   - With the audit-trail and error-logging rows below and the permission-test row TST-005, these are 12 of the 15
     open P0 rows. EP-1 targets all 12.
2. **Accountability is weak.**
   - The audit trail stores a display name, not a user.
   - Sign-in failures are not recorded.
   - Server errors leave no log, so incidents cannot be investigated.
3. **Operations are single-node and unproven at scale.**
   - No PITR, so the RPO is up to a day.
   - No standby and no load test.
   - One restore drill on demo data.
   - An unsigned installer that has not passed clean-machine acceptance.
   - A Docker path that has never run.
4. **Enterprise scope is absent.**
   - No company layer.
   - Fixed roles with an ADMIN that bypasses segregation of duties.
   - No workflow engine, notifications or integration credentials.
   - No HR, portals or document storage.
5. **External validation is missing.** No tax, payroll, accounting or privacy specialist has signed off. There has
   been no penetration test and no customer UAT.

**What the audit does support.** The core is well built for a single company and a single plant:

- an append-only stock ledger and journals guarded by database triggers;
- mandatory idempotency;
- composite tenant keys throughout;
- NUMERIC money;
- an encrypted backup and restore toolchain on Windows;
- a large, green integration suite on real PostgreSQL.

These are the foundations the roadmap builds on, not things to rebuild.

**Smallest credible step toward a supervised pilot.** This is a judgment, not an audit finding. It needs:

- EP-1 complete and re-audited;
- the CI and observability parts of EP-13 (F-0a, F-0b);
- the backup SYSTEM task proven on a clean Windows machine with an offsite copy;
- the owner's written acceptance of the remaining risks in `13-risk-register.md`.

The owner decides.
