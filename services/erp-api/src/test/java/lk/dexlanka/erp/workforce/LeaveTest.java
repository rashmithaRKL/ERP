package lk.dexlanka.erp.workforce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * V82 leave: default types with yearly entitlements, half days, balances per year, approval never by the requester or
 * the employee, cancellation, and approved leave on the timesheet.
 */
class LeaveTest extends WorkforceTestBase {
    private Map<String, Object> balance(String employee, String code) {
        return list(workforce.balances(hr, employee, 2030).get("items")).stream()
                .filter(b -> code.equals(b.get("code")))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void defaultTypesHalfDaysAndBalances() throws Exception {
        query(viewer, "/api/workforce/leave/types")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(4));
        String e = employee("E-001", "Kasun", operator);
        // Wednesday afternoon to Friday morning: 0.5 + 1 + 0.5 = 2 days.
        var request = json(command(
                        operator,
                        "/api/workforce/leave/requests",
                        new WorkforceCommands.LeaveRequest(
                                null, leaveType("annual"), "2030-03-06", "2030-03-08", true, true, "Trip"))
                .andExpect(status().isOk()));
        assertThat(new BigDecimal(request.get("days").toString())).isEqualByComparingTo("2");
        assertThat(balance(e, "ANNUAL"))
                .satisfies(b -> assertThat(dec(b.get("allowance"))).isEqualByComparingTo("14"))
                .satisfies(b -> assertThat(dec(b.get("pending"))).isEqualByComparingTo("2"))
                .satisfies(b -> assertThat(dec(b.get("remaining"))).isEqualByComparingTo("12"));

        // Overlaps and requests beyond the balance are refused.
        command(
                        operator,
                        "/api/workforce/leave/requests",
                        new WorkforceCommands.LeaveRequest(
                                null, leaveType("casual"), "2030-03-08", "2030-03-08", false, false, ""))
                .andExpect(status().isConflict());
        command(
                        operator,
                        "/api/workforce/leave/requests",
                        new WorkforceCommands.LeaveRequest(
                                null, leaveType("casual"), "2030-04-01", "2030-04-10", false, false, ""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Only 7 days of Casual leave are left in 2030"));
        command(
                        operator,
                        "/api/workforce/leave/requests",
                        new WorkforceCommands.LeaveRequest(
                                null, leaveType("casual"), "2030-12-31", "2031-01-02", false, false, ""))
                .andExpect(status().isConflict());
        // A Sunday alone holds no leave days (Monday–Saturday by default).
        command(
                        operator,
                        "/api/workforce/leave/requests",
                        new WorkforceCommands.LeaveRequest(
                                null, leaveType("casual"), "2030-03-10", "2030-03-10", false, false, ""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("These dates contain no leave days"));

        // HR grants a larger allowance; it cannot drop below what is used.
        command(
                        hr,
                        "/api/workforce/leave/allowances",
                        new WorkforceCommands.Allowance(e, leaveType("annual"), 2030, new BigDecimal("1.5"), ""))
                .andExpect(status().isConflict());
        command(
                        hr,
                        "/api/workforce/leave/allowances",
                        new WorkforceCommands.Allowance(
                                e, leaveType("annual"), 2030, new BigDecimal("16"), "Long service"))
                .andExpect(status().isOk());
        command(
                        planner,
                        "/api/workforce/leave/allowances",
                        new WorkforceCommands.Allowance(e, leaveType("annual"), 2030, new BigDecimal("20"), ""))
                .andExpect(status().isForbidden());
        assertThat(dec(balance(e, "ANNUAL").get("remaining"))).isEqualByComparingTo("14");

        // Approved, it shows on the timesheet and roster as leave; cancelled, the days come back.
        String id = str(request, "id");
        command(planner, "/api/workforce/leave/requests/" + id + "/approve", new WorkforceCommands.Decision(null))
                .andExpect(status().isOk());
        var days = list(timesheets.timesheet(hr, e, "2030-03-04").get("days"));
        assertThat(dec(days.get(2).get("leave_fraction"))).isEqualByComparingTo("0.5");
        assertThat(dec(days.get(3).get("leave_fraction"))).isEqualByComparingTo("1");
        assertThat(dec(days.get(4).get("leave_fraction"))).isEqualByComparingTo("0.5");
        assertThat(dec(map(timesheets.timesheet(hr, e, "2030-03-04").get("totals"))
                        .get("leave_days")))
                .isEqualByComparingTo("2");
        assertThat(dec(balance(e, "ANNUAL").get("approved"))).isEqualByComparingTo("2");
        command(
                        operator,
                        "/api/workforce/leave/requests/" + id + "/cancel",
                        new WorkforceCommands.Decision("Plans changed"))
                .andExpect(status().isOk());
        assertThat(dec(balance(e, "ANNUAL").get("remaining"))).isEqualByComparingTo("16");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action IN ('LEAVE_REQUESTED','LEAVE_APPROVED','LEAVE_CANCELLED','LEAVE_ALLOWANCE_SET')",
                        t))
                .isEqualTo(4);
    }

    @Test
    void approvalIsNeverByTheRequesterOrTheEmployee() throws Exception {
        String own = employee("E-001", "HR Officer", hr);
        String worker = employee("E-002", "Worker", null);
        // HR requests for a worker: HR cannot approve it; the planner can.
        String forWorker = str(
                leave.request(
                        hr,
                        new WorkforceCommands.LeaveRequest(
                                worker, leaveType("sick"), "2030-03-04", "2030-03-04", false, false, "Fever"),
                        id()),
                "id");
        command(hr, "/api/workforce/leave/requests/" + forWorker + "/approve", new WorkforceCommands.Decision(null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("A different authorized person must approve this leave request"));
        // HR's own request: the planner requests it on HR's behalf, HR still cannot approve (own record).
        String forHr = str(
                leave.request(
                        planner,
                        new WorkforceCommands.LeaveRequest(
                                own, leaveType("annual"), "2030-03-05", "2030-03-05", false, false, ""),
                        id()),
                "id");
        command(hr, "/api/workforce/leave/requests/" + forHr + "/approve", new WorkforceCommands.Decision(null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("A different authorized person must approve this leave request"));
        command(hr, "/api/workforce/leave/requests/" + forHr + "/reject", new WorkforceCommands.Decision("No"))
                .andExpect(status().isConflict());
        command(
                        operator,
                        "/api/workforce/leave/requests/" + forWorker + "/approve",
                        new WorkforceCommands.Decision(null))
                .andExpect(status().isForbidden());
        // Rejection needs a note.
        command(planner, "/api/workforce/leave/requests/" + forHr + "/reject", new WorkforceCommands.Decision(""))
                .andExpect(status().isConflict());
        command(
                        planner,
                        "/api/workforce/leave/requests/" + forWorker + "/approve",
                        new WorkforceCommands.Decision(null))
                .andExpect(status().isOk());
        command(admin, "/api/workforce/leave/requests/" + forHr + "/approve", new WorkforceCommands.Decision(null))
                .andExpect(status().isOk());
        // The database refuses a self decision too.
        assertThat(count("SELECT COUNT(*) FROM leave_requests WHERE tenant_id=? AND status='APPROVED'", t))
                .isEqualTo(2);
        // The list marks what the viewer may decide.
        query(hr, "/api/workforce/leave/requests?status=all")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2));
        // Another workspace cannot see or decide them.
        var otherHr = createUser(createTenant("Other").id(), "HR");
        command(otherHr, "/api/workforce/leave/requests/" + forWorker + "/cancel", new WorkforceCommands.Decision(""))
                .andExpect(status().isNotFound());
    }
}
