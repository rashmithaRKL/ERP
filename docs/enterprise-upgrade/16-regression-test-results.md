# 16 — Regression test results

**Summary.** This is the baseline every enterprise phase is compared against. On 7 December 2026 the foundation
auditor ran four suites at commit `ce51523`, which is main at V67, from the `phase0-enterprise-audit` worktree on
macOS:

| Suite | Result |
|---|---|
| Typecheck | exit 0 |
| Web unit tests | 34 files, 183 passed |
| Installer tests | 22 run, 21 passed, 1 skipped |
| API suite | 638 tests, 0 failures, 0 errors, 1 skipped, in 9 min 08 s |

The two skips are platform-specific and expected. Build, web `format:check` and `spotless:check` were not run. Each
phase records its own run below, in the same format. Sources: `audit/foundation.md` ("Baseline test results"), the
Maven and vitest logs named below, and `docs/VERIFICATION.md:483-485` (an earlier run with the same counts).

## Baseline run (EP-0)

- **Commit:** `ce51523`. The Phase 0 audit changed no code or data.
- **Branch:** `phase0-enterprise-audit`.
- **Where:** the worktree `.claude/worktrees/phase0-enterprise-audit`, on macOS, with Java 21 and Node from PATH.
- **Node modules:** the worktree has no `node_modules`. Node resolves the parent checkout's `node_modules` (same
  commit). Nothing was installed.
- **Who:** the foundation auditor. No other auditor ran tests.

| # | Command (from the worktree root) | Duration | Result | Log |
|---|---|---|---|---|
| 1 | `npm run typecheck` | 16 s wall | exit 0, no errors | not kept (console) |
| 2 | `npm run test -w apps/erp-web` | 3.61 s reported (about 4 s wall) | **34 files, 183 tests passed**, 0 failed | `/private/tmp/claude-501/s/040160120203/scratchpad/foundation-vitest.log` |
| 3 | `npm run test:installer` | 0.66 s | **22 run, 21 passed, 1 skipped**, 0 failed | not kept (console) |
| 4 | `npm run test:api` (`node scripts/maven.mjs -f services/erp-api/pom.xml test`, embedded PostgreSQL) | **9 min 08 s** (563 s wall; finished 2026-12-07 16:21:14 +05:30) | BUILD SUCCESS. **638 tests, 0 failures, 0 errors, 1 skipped** | `/private/tmp/claude-501/s/040160120203/scratchpad/foundation-api.log` |

**Cross-checks.**

- The API counts were also summed from the 142 `services/erp-api/target/surefire-reports/TEST-*.xml` files in the
  worktree. They agree with the Maven summary (log line 2036: `Tests run: 638, Failures: 0, Errors: 0, Skipped: 1`).
- `docs/VERIFICATION.md:483-485` records the same counts from an earlier run: 637 passed plus 1 skipped, and 183 web
  tests.

**Log durability.** Both logs are in a session scratchpad, which a reboot or routine cleanup can clear. The counts
above, and the matching surefire XML files, are the durable record. Rebuild the logs by re-running the commands.

## Known skips

| Suite | Test | Why it skips | Where it runs |
|---|---|---|---|
| API | `lk.dexlanka.erp.backup.WindowsScriptsTest.everyScriptParsesInWindowsPowerShell` | needs Windows PowerShell | a Windows machine (the playbook's Windows PC) |
| Installer | 1 of 22 (python unittest skip) | platform-specific; recorded as a skip in `audit/foundation.md` without its name | on Windows |

No test is skipped for being flaky. No test was disabled to get green.

## Not run in the baseline

| Gate | Command | Why not run |
|---|---|---|
| Web build, with no chunk-size warning | `npm run build` | not requested by the audit brief |
| Web formatting | `npm run format:check -w apps/erp-web` | not requested |
| Java formatting | `node scripts/maven.mjs -f services/erp-api/pom.xml spotless:check` | not requested. Spotless must not write files in an audit. |
| Health monitor tests | `npm run test:health` | not requested |

The first run of EP-1 must include these, so that the baseline for the full gate set exists before any change.

## Expected test-count changes in EP-1

These assertions are expected to change on purpose. The owner confirms each one before the change
(`09-development-roadmap.md`).

| Test | Today | After EP-1 |
|---|---|---|
| `accounting/ReversalTest` lines 18–22 | asserts SYSTEM entries are reversible | asserts document-owned entries are refused with 409 |
| `accounting/PeriodCloseChecklistTest.theExistingClosePathIsUnchangedAndFreezesTheChecklistToo` | asserts the admin close bypasses blocking checks | asserts refusal, or an approved override |
| `catalog/PartnerManagementTest` (SALES edits credit limit) | allowed | 403 |
| `traceability/RecallTest` line 74 | asserts the containment skip | asserts the skipped lots are recall-held |
| `RoleAccessMatrixTest` | positive matrix plus a hand-picked 403 list | unchanged, plus a generated deny-by-default test |

## Run log template (each phase appends)

| Date | Phase / subphase | Commit | Command | Duration | Result | Skips | Log |
|---|---|---|---|---|---|---|---|
| 2026-12-07 | EP-0 baseline | `ce51523` | the four commands above | see above | see above | 2 (platform) | scratchpad logs above |

Rules:

- Record exact numbers from the tool output.
- Name every skip and every failure.
- Never round, estimate or reuse an earlier run's numbers for a new commit.
