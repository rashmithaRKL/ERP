package lk.dexlanka.erp.accounting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lk.dexlanka.erp.admin.AdminCommands;
import org.junit.jupiter.api.Test;

/**
 * EP-1c period close overrides: a blocking check refuses both close paths until a FINANCE or ADMIN user requests an
 * override with a reason and a different FINANCE or ADMIN user approves it; the close that uses it records it; a check
 * that fails after the approval is not covered; a clean close cancels an open override; every step is audited and the
 * history cannot be rewritten.
 */
class PeriodCloseOverrideTest extends PeriodCloseTestSupport {
    String overridePath() {
        return "/api/accounting/close/periods/" + today + "/override";
    }

    String approvePath(String override) {
        return "/api/accounting/close/overrides/" + override + "/approve";
    }

    /** A manual journal submitted by {@link #finance} and not yet approved: JOURNALS_AWAITING_APPROVAL blocks. */
    String awaitingApproval() throws Exception {
        String submitted = draft(finance, today, dr("MAINTENANCE_EXPENSE", "10"), cr("BANK", "10"));
        command(finance, "/api/accounting/journals/" + submitted + "/submit", null)
                .andExpect(status().isOk());
        return submitted;
    }

    String request(org.springframework.test.web.servlet.ResultActions result) throws Exception {
        return str(json(result.andExpect(status().isOk())), "id");
    }

    @Test
    void anOverrideRequestedByOneUserAndApprovedByAnotherLetsTheChecklistClose() throws Exception {
        var reason = new PeriodCloseCommands.OverrideRequest("Approver away; journal agreed to the invoice by hand");
        // Nothing fails yet: no override is needed. A future period cannot be overridden either.
        command(finance, overridePath(), reason)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Every blocking check passes for the period ending " + today
                                + "; close it without an override"));
        command(finance, "/api/accounting/close/periods/" + today.plusDays(3) + "/override", reason)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("The period ends on " + today.plusDays(3) + "; it can be closed from that day"));

        awaitingApproval();
        signRequired(today);
        var blocked = checklist(finance, today);
        assertThat(blocked.get("canClose")).isEqualTo(false);
        assertThat(map(blocked, "can")).containsEntry("requestOverride", true).containsEntry("approveOverride", false);
        assertThat(list(blocked, "failingChecks"))
                .extracting(c -> c.get("code"))
                .containsExactly("JOURNALS_AWAITING_APPROVAL");
        close(finance, today, id())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasons.length()").value(1));

        // Roles and input.
        command(planner, overridePath(), reason).andExpect(status().isForbidden());
        command(viewer, overridePath(), reason).andExpect(status().isForbidden());
        command(finance, overridePath(), new PeriodCloseCommands.OverrideRequest("too short"))
                .andExpect(status().isBadRequest());

        String key = id();
        String first = request(command(finance, overridePath(), reason, key));
        assertThat(request(command(finance, overridePath(), reason, key))).isEqualTo(first);
        var requested = map(checklist(finance, today), "override");
        assertThat(requested)
                .containsEntry("id", first)
                .containsEntry("status", "REQUESTED")
                .containsEntry("requested_by_name", finance.name())
                .containsEntry("can_approve", false);
        assertThat(map(checklist(finance2, today), "override")).containsEntry("can_approve", true);
        assertThat(map(checklist(finance2, today), "can")).containsEntry("approveOverride", true);

        // A new request replaces the open one; an administrator who requested cannot approve their own request.
        String second = request(command(
                admin,
                overridePath(),
                new PeriodCloseCommands.OverrideRequest("Requested again with the controller's note")));
        assertThat(row("SELECT status FROM period_close_overrides WHERE id=?", first))
                .containsEntry("status", "CANCELLED");
        command(finance2, approvePath(first), null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Only a requested override can be approved"));
        command(admin, approvePath(second), null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("A different finance user or administrator must approve this override"));
        command(planner, approvePath(second), null).andExpect(status().isForbidden());
        var stranger = createUser(createTenant("Other ledger").id(), "FINANCE");
        command(stranger, approvePath(second), null).andExpect(status().isNotFound());

        command(finance, approvePath(second), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        var approved = checklist(finance, today);
        assertThat(approved.get("canClose")).isEqualTo(true);
        assertThat(strings(approved, "reasons")).isEmpty();
        assertThat(strings(approved, "overridden"))
                .singleElement()
                .asString()
                .startsWith("Manual journals awaiting approval: ");
        assertThat(map(approved, "override"))
                .containsEntry("status", "APPROVED")
                .containsEntry("approved_by_name", finance.name());

        String closing = str(
                json(close(finance2, today, id())
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.overrideId").value(second))),
                "closingId");
        assertThat(row("SELECT override_id FROM period_closings WHERE id=?", closing))
                .containsEntry("override_id", second);
        var used = row("SELECT * FROM period_close_overrides WHERE id=?", second);
        assertThat(used)
                .containsEntry("status", "USED")
                .containsEntry("requested_by", admin.id())
                .containsEntry("approved_by", finance.id())
                .containsEntry("used_by", finance2.id());
        assertThat(String.valueOf(used.get("closed_checks"))).contains("JOURNALS_AWAITING_APPROVAL");
        assertThat(rows(
                        "SELECT action FROM audit_events WHERE tenant_id=? AND action LIKE 'PERIOD_CLOSE_OVERRIDE_%' ORDER BY created_at",
                        t))
                .extracting(r -> r.get("action"))
                .containsExactly(
                        "PERIOD_CLOSE_OVERRIDE_REQUESTED",
                        "PERIOD_CLOSE_OVERRIDE_REQUESTED",
                        "PERIOD_CLOSE_OVERRIDE_APPROVED",
                        "PERIOD_CLOSE_OVERRIDE_USED");
        assertThat(str(
                        row(
                                "SELECT detail FROM audit_events WHERE tenant_id=? AND action='PERIOD_CLOSED_FROM_CHECKLIST'",
                                t),
                        "detail"))
                .contains("blocking checks overridden with an approved override");
        assertThat(str(
                        row("SELECT detail FROM audit_events WHERE tenant_id=? AND action='PERIOD_CLOSED'", t),
                        "detail"))
                .contains("closed with an override approved by " + finance.name());
        var closed = checklist(finance, today);
        assertThat(map(closed, "closing")).containsEntry("override_id", second);
        assertThat(map(closed, "can")).containsEntry("requestOverride", false);

        // The override history is permanent.
        assertThat(catchThrowable(
                        () -> update("UPDATE period_close_overrides SET reason='Rewritten later' WHERE id=?", second)))
                .hasMessageContaining("final; its history is immutable");
        assertThat(catchThrowable(() -> update("DELETE FROM period_close_overrides WHERE id=?", first)))
                .hasMessageContaining("cannot be deleted");
    }

    @Test
    void aCheckThatFailsAfterTheApprovalIsNotCoveredAndACleanCloseCancelsTheOverride() throws Exception {
        String submitted = awaitingApproval();
        String override = request(command(
                finance,
                overridePath(),
                new PeriodCloseCommands.OverrideRequest("Journal approver is on leave this week")));
        command(finance2, approvePath(override), null).andExpect(status().isOk());

        // A direct posting to the receivables control account breaks the reconciliation after the approval.
        String journal = posted(today, dr("ACCOUNTS_RECEIVABLE", "500"), cr("SALES_REVENUE", "500"));
        command(admin, "/api/admin/periods/close", new AdminCommands.ClosePeriod(today.toString()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value(containsString("The approved override does not cover Receivables reconcile to the"
                                + " ledger, which failed after it was approved; request a new override.")))
                .andExpect(jsonPath("$.failingChecks.length()").value(2));
        assertThat(row("SELECT status FROM period_close_overrides WHERE id=?", override))
                .containsEntry("status", "APPROVED");
        assertThat(count("SELECT COUNT(*) FROM financial_periods WHERE tenant_id=?", t))
                .isZero();

        // Fixed at the source: nothing blocks, the close is clean and the unused override is cancelled.
        command(
                        finance,
                        "/api/accounting/entries/" + entryOf(journal) + "/reverse",
                        new AccountingCommands.Reverse(null, "Posted to a control account by mistake"))
                .andExpect(status().isOk());
        command(finance2, "/api/accounting/journals/" + submitted + "/approve", null)
                .andExpect(status().isOk());
        var result = json(command(admin, "/api/admin/periods/close", new AdminCommands.ClosePeriod(today.toString()))
                .andExpect(status().isOk()));
        assertThat(result).doesNotContainKey("overrideId");
        assertThat(row("SELECT status,cancelled_at FROM period_close_overrides WHERE id=?", override))
                .containsEntry("status", "CANCELLED")
                .doesNotContainEntry("cancelled_at", null);
        assertThat(str(
                        row("SELECT detail FROM audit_events WHERE tenant_id=? AND action='PERIOD_CLOSED'", t),
                        "detail"))
                .doesNotContain("override");
        command(finance2, approvePath(override), null).andExpect(status().isConflict());
    }
}
