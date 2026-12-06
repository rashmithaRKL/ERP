package lk.dexlanka.erp.workforce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

/**
 * V52 labour cost rates with effective dates (ADMIN, FINANCE only), the labour cost report by work center and week,
 * and the audited payroll preparation export. Actual costing is unchanged.
 */
class LabourCostPayrollTest extends WorkforceTestBase {
    @Test
    void ratesByEffectiveDateGiveTheLabourCostPerWorkCenterAndWeek() throws Exception {
        String e = employee("E-001", "Anura", null); // grade OP1
        String unrated = str(
                employees.create(
                        hr,
                        new WorkforceCommands.Employee(
                                "E-002",
                                "No Rate",
                                "Packing",
                                "",
                                "CONTRACT",
                                null,
                                "2020-01-01",
                                null,
                                null,
                                null,
                                null),
                        id()),
                "id");
        command(
                        finance,
                        "/api/workforce/rates",
                        new WorkforceCommands.Rate(null, "OP1", new BigDecimal("500"), "2020-01-01", "Grade"))
                .andExpect(status().isOk());
        // From Wednesday Anura earns more.
        command(
                        finance,
                        "/api/workforce/rates",
                        new WorkforceCommands.Rate(
                                e,
                                null,
                                new BigDecimal("800"),
                                lastWeek.plusDays(2).toString(),
                                "Promotion"))
                .andExpect(status().isOk());
        command(
                        finance,
                        "/api/workforce/rates",
                        new WorkforceCommands.Rate(
                                e,
                                null,
                                new BigDecimal("900"),
                                lastWeek.plusDays(2).toString(),
                                "Again"))
                .andExpect(status().isConflict());
        command(
                        finance,
                        "/api/workforce/rates",
                        new WorkforceCommands.Rate(e, "OP1", new BigDecimal("900"), "2020-01-01", ""))
                .andExpect(status().isConflict());
        for (var who : List.of(hr, planner, operator, viewer))
            command(
                            who,
                            "/api/workforce/rates",
                            new WorkforceCommands.Rate(null, "OP2", new BigDecimal("1"), "2020-01-01", ""))
                    .andExpect(status().isForbidden());
        for (var who : List.of(hr, planner, viewer)) {
            query(who, "/api/workforce/rates").andExpect(status().isForbidden());
            query(who, "/api/workforce/labour-cost?from=" + lastWeek + "&to=" + lastWeek)
                    .andExpect(status().isForbidden());
        }
        assertThatThrownBy(() -> update("UPDATE labour_rates SET hourly_rate=1 WHERE tenant_id=?", t))
                .isInstanceOf(DataAccessException.class);
        query(finance, "/api/workforce/rates")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2));

        roster(e, lastWeek, bm1, day);
        roster(unrated, lastWeek, pk1, day);
        record(e, lastWeek, "06:00", "14:00"); // Monday: 7.5 h × 500
        record(e, lastWeek.plusDays(3), "06:00", "14:00"); // Thursday: 7.5 h × 800
        record(unrated, lastWeek, "06:00", "10:30"); // 4 h, no rate
        long journals = count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=?", t);

        var report = timesheets.labourCost(finance, lastWeek.toString(), lastWeek.toString());
        var rows = list(report.get("items"));
        var bm = rows.stream()
                .filter(r -> bm1.equals(r.get("machine_id")))
                .findFirst()
                .orElseThrow();
        assertThat(dec(bm.get("attended_hours"))).isEqualByComparingTo("15");
        assertThat(dec(bm.get("attended_cost"))).isEqualByComparingTo("9750");
        assertThat(dec(bm.get("productive_hours"))).isEqualByComparingTo("0");
        var pk = rows.stream()
                .filter(r -> pk1.equals(r.get("machine_id")))
                .findFirst()
                .orElseThrow();
        assertThat(dec(pk.get("unrated_hours"))).isEqualByComparingTo("4");
        assertThat(dec(pk.get("attended_cost"))).isEqualByComparingTo("0");
        var totals = map(report.get("totals"));
        assertThat(dec(totals.get("attended_cost"))).isEqualByComparingTo("9750");
        assertThat(dec(totals.get("idle_cost"))).isEqualByComparingTo("9750");
        // A read model only: nothing posted.
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=?", t))
                .isEqualTo(journals);
        query(admin, "/api/workforce/labour-cost?from=" + lastWeek + "&to=" + lastWeek.plusDays(6))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value(lastWeek.toString()));
    }

    @Test
    void payrollPreparationTotalsAndAnAuditedCsv() throws Exception {
        String e = employee("E-001", "=Anura", null);
        roster(e, lastWeek, bm1, day);
        // Monday–Friday 06:00–16:00 with a 30 min break: 9.5 h a day, 1.5 h daily overtime each.
        for (int i = 0; i < 5; i++) record(e, lastWeek.plusDays(i), "06:00", "16:00");
        // Saturday is rostered: half a day of approved casual leave, the other half absent.
        var request = leave.request(
                hr,
                new WorkforceCommands.LeaveRequest(
                        e,
                        leaveType("casual"),
                        lastWeek.plusDays(5).toString(),
                        lastWeek.plusDays(5).toString(),
                        true,
                        false,
                        "Clinic"),
                id());
        leave.approve(planner, str(request, "id"), new WorkforceCommands.Decision(null), id());

        String period = "?from=" + lastWeek + "&to=" + lastWeek.plusDays(6);
        var payroll = json(query(hr, "/api/workforce/payroll" + period).andExpect(status().isOk()));
        assertThat(payroll.get("label")).isEqualTo("Payroll preparation data — no statutory deductions calculated");
        var row = list(payroll.get("items")).getFirst();
        assertThat(dec(row.get("attended_hours"))).isEqualByComparingTo("47.5");
        assertThat(dec(row.get("overtime_hours"))).isEqualByComparingTo("7.5");
        assertThat(dec(row.get("normal_hours"))).isEqualByComparingTo("40");
        assertThat(dec(map(row.get("leave_days")).get("CASUAL"))).isEqualByComparingTo("0.5");
        assertThat(dec(map(row.get("leave_days")).get("ANNUAL"))).isEqualByComparingTo("0");
        assertThat(dec(row.get("absence_days"))).isEqualByComparingTo("0.5");
        var totals = map(payroll.get("totals"));
        assertThat(dec(totals.get("overtime_hours"))).isEqualByComparingTo("7.5");

        for (var who : List.of(planner, operator, viewer))
            query(who, "/api/workforce/payroll" + period).andExpect(status().isForbidden());
        query(hr, "/api/workforce/payroll?from=2030-01-01&to=2030-06-30").andExpect(status().isConflict());

        var csv = mvc.perform(get("/api/workforce/payroll/export" + period).with(as(finance)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse();
        assertThat(csv.getContentType()).startsWith("text/csv");
        assertThat(csv.getHeader("Content-Disposition")).contains("payroll-preparation-" + lastWeek);
        var lines = csv.getContentAsString().lines().toList();
        assertThat(lines.get(0)).contains("no statutory deductions calculated");
        assertThat(lines.get(1))
                .startsWith("employee_number,employee_name,department,grade,normal_hours,overtime_hours")
                .contains("leave_casual_days");
        // The name starting with "=" is neutralized for spreadsheets.
        assertThat(lines.get(2)).startsWith("\"E-001\",\"'=Anura\",\"Production\",\"OP1\",40,7.5,");
        assertThat(lines).hasSize(3);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='PAYROLL_PREPARATION_EXPORTED' AND actor=?",
                        t,
                        finance.name()))
                .isEqualTo(1);
        mvc.perform(get("/api/workforce/payroll/export" + period).with(as(planner)))
                .andExpect(status().isForbidden());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='PAYROLL_PREPARATION_EXPORTED'",
                        t))
                .isEqualTo(1);
    }
}
