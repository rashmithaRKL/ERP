package lk.dexlanka.erp.workforce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;

/**
 * V52 access: the WORKFORCE plan module (a trial plan without it is refused, the Standard plan includes it), the role
 * matrix of the workforce routes, the {@code workforce} state key (ADMIN, HR, PLANNER) and warehouse-scoped accounts.
 */
class WorkforceAccessTest extends WorkforceTestBase {
    @Test
    void trialPlanWithoutWorkforceIsRefusedAndStandardIncludesIt() throws Exception {
        assertThat(
                        count(
                                "SELECT COUNT(*) FROM subscription_plans WHERE code='STANDARD' AND system AND 'WORKFORCE' = ANY(modules)"))
                .isEqualTo(1);
        String trial = "plan-" + id();
        update(
                "INSERT INTO subscription_plans(id,code,name,modules,trial_days) VALUES(?,?,'Trial',ARRAY['SALES_PROCUREMENT','QUALITY']::text[],30)",
                trial,
                "TRIAL_" + id().substring(0, 8).toUpperCase(Locale.ROOT));
        update("""
                INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,trial_ends_on,reason)
                VALUES(?,?,?,platform_business_date(),platform_business_date()+30,'Trial')""", id(), t, trial);
        query(hr, "/api/workforce/employees")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
        command(hr, "/api/workforce/employees", employeeCommand("E-001", "Refused", null))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
        query(admin, "/api/state")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workforce").doesNotExist());

        update("""
                INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,reason)
                VALUES(?,?,'plan-standard',platform_business_date(),'Standard')""", id(), t);
        command(hr, "/api/workforce/employees", employeeCommand("E-001", "Allowed", null))
                .andExpect(status().isOk());
        query(admin, "/api/state")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workforce").exists());
    }

    @Test
    void routesPerRole() throws Exception {
        String e = employee("E-001", "Anura", null);
        var sales = createUser(t, "SALES");
        var maintenance = createUser(t, "MAINTENANCE");
        String week = "?week=" + lastWeek;
        String period = "?from=" + lastWeek + "&to=" + lastWeek.plusDays(6);
        // path -> roles allowed (everyone else 403); ADMIN always passes.
        Map<String, List<String>> reads = Map.of(
                "/api/workforce/employees",
                List.of("*"),
                "/api/workforce/employees/" + e,
                List.of("*"),
                "/api/workforce/leave/types",
                List.of("*"),
                "/api/workforce/rosters" + week,
                List.of("*"),
                "/api/workforce/timesheets" + week,
                List.of("HR", "PLANNER"),
                "/api/workforce/timesheets/" + e + week,
                List.of("HR", "PLANNER"),
                "/api/workforce/rates",
                List.of("FINANCE"),
                "/api/workforce/labour-cost" + period,
                List.of("FINANCE"),
                "/api/workforce/payroll" + period,
                List.of("HR", "FINANCE"),
                "/api/workforce/linkable-users",
                List.of("HR"));
        for (Actor who : List.of(admin, hr, planner, finance, operator, viewer, warehouse, quality, sales, maintenance))
            for (var r : reads.entrySet()) {
                boolean allowed = who.role().equals("ADMIN")
                        || r.getValue().contains("*")
                        || r.getValue().contains(who.role());
                var result =
                        mvc.perform(get(r.getKey()).with(as(who))).andReturn().getResponse();
                assertThat(result.getStatus())
                        .as(who.role() + " GET " + r.getKey())
                        .isEqualTo(allowed ? 200 : 403);
            }
        // Writes: employees by ADMIN/HR, rosters by supervisors.
        for (Actor who : List.of(planner, finance, operator, viewer, sales))
            command(who, "/api/workforce/employees/" + e, employeeCommand("E-001", "Anura", null))
                    .andExpect(status().isForbidden());
        command(admin, "/api/workforce/employees/" + e, employeeCommand("E-001", "Anura Perera", null))
                .andExpect(status().isOk());
    }

    @Test
    void stateKeyForSupervisorsWithAwaitingItemsAndGaps() throws Exception {
        approvedRouting(bottle, "R1", op(10, "Pack", pk1, List.of(), "0", "0.01", "2", null, null, false));
        String a = employee("E-001", "Anura", operator);
        roster(a, thisWeek, pk1, day);
        record(a, lastWeek, "06:00", "14:00");
        attendance.submit(operator, new WorkforceCommands.SubmitTimesheet(a, lastWeek.toString()), id());
        leave.request(
                operator,
                new WorkforceCommands.LeaveRequest(
                        null,
                        leaveType("annual"),
                        thisWeek.plusWeeks(2).toString(),
                        thisWeek.plusWeeks(2).toString(),
                        false,
                        false,
                        ""),
                id());
        query(hr, "/api/state")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workforce.timesheets_awaiting").value(1))
                .andExpect(
                        jsonPath("$.workforce.timesheets_awaiting_my_approval").value(1))
                .andExpect(jsonPath("$.workforce.leave_awaiting").value(1))
                .andExpect(jsonPath("$.workforce.leave_awaiting_my_approval").value(1))
                .andExpect(jsonPath("$.workforce.roster_gaps").value(6))
                .andExpect(jsonPath("$.workforce.gaps.length()").value(5));
        query(planner, "/api/state")
                .andExpect(jsonPath("$.workforce.timesheets_awaiting").value(1));
        for (Actor who : List.of(operator, finance, viewer, warehouse))
            query(who, "/api/state").andExpect(jsonPath("$.workforce").doesNotExist());
    }

    @Test
    void warehouseScopedAccountsNeverReachWorkforce() throws Exception {
        var scoped = createUser(t, "HR", "Scoped-pass-1234");
        update("UPDATE users SET warehouse_scoped=true WHERE tenant_id=? AND id=?", t, scoped.id());
        var session = login(scoped.email(), "Scoped-pass-1234");
        mvc.perform(get("/api/workforce/employees").session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/api/workforce/me").session(session)).andExpect(status().isForbidden());
    }
}
