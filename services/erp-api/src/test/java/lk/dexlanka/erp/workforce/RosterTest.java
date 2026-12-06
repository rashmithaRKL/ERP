package lk.dexlanka.erp.workforce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * V52 rosters on the shift calendars: weekly assignments, day exceptions, crew gaps where routings define a crew,
 * approved leave on the roster, and no change to the calendars the scheduler and OEE read.
 */
class RosterTest extends WorkforceTestBase {
    private static final LocalDate WEEK = LocalDate.of(2030, 3, 4);

    @Test
    void gapsWhereFewerPeopleAreRosteredThanTheRoutingCrew() throws Exception {
        approvedRouting(bottle, "R1", op(10, "Label & pack", pk1, List.of(), "0", "0.01", "2", null, null, false));
        String a = employee("E-001", "Anura", null);
        String b = employee("E-002", "Bimal", null);
        roster(a, WEEK, pk1, day);

        // One packer on a two-person shift: a gap on every day the DAY shift runs (Monday–Saturday).
        var gaps = list(workforce.roster(planner, WEEK.toString(), null).get("gaps"));
        assertThat(gaps).hasSize(6);
        assertThat(gaps.getFirst())
                .containsEntry("date", "2030-03-04")
                .containsEntry("pattern_code", "DAY")
                .containsEntry("required", 2)
                .containsEntry("scheduled", 1)
                .containsEntry("missing", 1);

        roster(b, WEEK, pk1, day);
        assertThat(list(workforce.roster(planner, WEEK.toString(), null).get("gaps")))
                .isEmpty();

        // Bimal off on Wednesday, Anura on approved leave on Friday: two gaps.
        rosters.addException(
                planner, new WorkforceCommands.RosterException(b, "2030-03-06", "OFF", null, null, null, "Swap"), id());
        var request = leave.request(
                hr,
                new WorkforceCommands.LeaveRequest(
                        a, leaveType("casual"), "2030-03-08", "2030-03-08", false, false, "Family"),
                id());
        leave.approve(planner, str(request, "id"), new WorkforceCommands.Decision(null), id());
        var roster = workforce.roster(planner, WEEK.toString(), pk1);
        assertThat(list(roster.get("gaps"))).extracting(g -> g.get("date")).containsExactly("2030-03-06", "2030-03-08");
        var anura = list(roster.get("rows")).stream()
                .filter(r -> a.equals(r.get("employee_id")))
                .findFirst()
                .orElseThrow();
        var friday = list(anura.get("days")).get(4);
        assertThat(friday.get("kind")).isEqualTo("SHIFT");
        assertThat(list(friday.get("leave")).getFirst())
                .containsEntry("type", "CASUAL")
                .containsEntry("status", "APPROVED");
        var bimal = list(roster.get("rows")).stream()
                .filter(r -> b.equals(r.get("employee_id")))
                .findFirst()
                .orElseThrow();
        assertThat(list(bimal.get("days")).get(2)).containsEntry("kind", "OFF");

        // No routing crew on BM-1: no gaps there however few are rostered.
        roster(employee("E-003", "Chathura", null), WEEK, bm1, night);
        assertThat(list(workforce.roster(planner, WEEK.toString(), bm1).get("gaps")))
                .isEmpty();
    }

    @Test
    void holidaysAndTheWorkCenterCalendarDecideTheShifts() throws Exception {
        String a = employee("E-001", "Anura", null);
        calendars.addException(
                planner,
                calendar,
                new lk.dexlanka.erp.routing.CalendarCommands.DateException("2030-03-05", "CLOSED", null, null, "Poya"),
                id());
        roster(a, WEEK, bm1, day);
        var days = list(list(workforce.roster(hr, WEEK.toString(), null).get("rows"))
                .getFirst()
                .get("days"));
        assertThat(days)
                .extracting(d -> d.get("kind"))
                .containsExactly("SHIFT", "HOLIDAY", "SHIFT", "SHIFT", "SHIFT", "SHIFT", "NONE");
        assertThat(days.getFirst()).containsEntry("start", "06:00").containsEntry("end", "14:00");

        // A shift outside the work center's calendar is refused; so is a week not starting on Monday.
        String evening = pattern("EVE", "14:00", "22:00", List.of(1, 2, 3, 4, 5));
        command(
                        planner,
                        "/api/workforce/rosters",
                        new WorkforceCommands.Roster(a, WEEK.toString(), bm1, null, evening, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Shift EVE is not part of calendar PLANT"));
        command(planner, "/api/workforce/rosters", new WorkforceCommands.Roster(a, "2030-03-05", bm1, null, day, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("A roster week starts on a Monday"));
        // Operators and viewers cannot roster.
        for (var who : List.of(operator, viewer, finance))
            command(
                            who,
                            "/api/workforce/rosters",
                            new WorkforceCommands.Roster(a, WEEK.toString(), bm1, null, day, null))
                    .andExpect(status().isForbidden());
    }

    @Test
    void copyWeekAndTheSchedulerCalendarsStayUntouched() throws Exception {
        String a = employee("E-001", "Anura", null);
        String b = employee("E-002", "Bimal", null);
        long calendarRows = count("SELECT COUNT(*) FROM shift_calendar_patterns WHERE tenant_id=?", t)
                + count("SELECT COUNT(*) FROM shift_calendar_exceptions WHERE tenant_id=?", t)
                + count("SELECT COUNT(*) FROM work_center_calendars WHERE tenant_id=?", t)
                + count("SELECT COUNT(*) FROM shift_patterns WHERE tenant_id=?", t);
        roster(a, WEEK, bm1, day);
        rosters.assign(
                planner,
                new WorkforceCommands.Roster(b, WEEK.toString(), null, calendar, night, List.of(1, 2, 3)),
                id());
        var copied = rosters.copyWeek(
                planner,
                new WorkforceCommands.CopyWeek(
                        WEEK.toString(), WEEK.plusWeeks(1).toString()),
                id());
        assertThat(((Number) copied.get("copied")).intValue()).isEqualTo(2);
        assertThat(count(
                        "SELECT COUNT(*) FROM roster_assignments WHERE tenant_id=? AND week_start=?::date",
                        t,
                        "2030-03-11"))
                .isEqualTo(2);
        assertThat(str(
                        row(
                                "SELECT weekdays::text AS w FROM roster_assignments WHERE tenant_id=? AND employee_id=? AND week_start='2030-03-11'",
                                t,
                                b),
                        "w"))
                .isEqualTo(String.valueOf(WorkforceCalc.mask(List.of(1, 2, 3))));
        long after = count("SELECT COUNT(*) FROM shift_calendar_patterns WHERE tenant_id=?", t)
                + count("SELECT COUNT(*) FROM shift_calendar_exceptions WHERE tenant_id=?", t)
                + count("SELECT COUNT(*) FROM work_center_calendars WHERE tenant_id=?", t)
                + count("SELECT COUNT(*) FROM shift_patterns WHERE tenant_id=?", t);
        assertThat(after).isEqualTo(calendarRows);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action IN ('ROSTER_ASSIGNED','ROSTER_WEEK_COPIED')",
                        t))
                .isEqualTo(3);

        // Changing a calendar's patterns later still works with rosters on it (no foreign key on the membership).
        calendars.updateCalendar(
                planner,
                calendar,
                new lk.dexlanka.erp.routing.CalendarCommands.CalendarUpdate("Plant", List.of(day, night), true),
                id());
        var otherTenant = createTenant("Other");
        command(
                        createUser(otherTenant.id(), "ADMIN"),
                        "/api/workforce/rosters/"
                                + str(row("SELECT id FROM roster_assignments WHERE tenant_id=? LIMIT 1", t), "id")
                                + "/remove",
                        null)
                .andExpect(status().isNotFound());
    }
}
