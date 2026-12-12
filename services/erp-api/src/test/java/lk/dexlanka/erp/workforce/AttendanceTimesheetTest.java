package lk.dexlanka.erp.workforce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

/**
 * V82 attendance and timesheets: clock-in/out by the employee or a supervisor, append-only audited corrections, the
 * daily figures (rostered, attended, productive, idle, overtime) incl. a shift across midnight and the configurable
 * thresholds, and weekly approval by a supervisor who is not the employee.
 */
class AttendanceTimesheetTest extends WorkforceTestBase {
    private Map<String, Object> week(Actor who, String employee) {
        return timesheets.timesheet(who, employee, lastWeek.toString());
    }

    private static BigDecimal minutes(Map<String, Object> row, String key) {
        return new BigDecimal(row.get(key).toString());
    }

    @Test
    void correctionsAreAppendOnlyAndAudited() throws Exception {
        String e = employee("E-001", "Anura", null);
        roster(e, lastWeek, bm1, day);
        String entry = record(e, lastWeek, "06:00", "14:00");
        var monday = list(week(hr, e).get("days")).getFirst();
        assertThat(minutes(monday, "rostered_minutes")).isEqualByComparingTo("450");
        assertThat(minutes(monday, "attended_minutes")).isEqualByComparingTo("450");
        assertThat(minutes(monday, "idle_minutes")).isEqualByComparingTo("450");

        // The supervisor corrects the clock-out: a new CORRECTION row replaces the original.
        var corrected = command(
                        planner,
                        "/api/workforce/attendance/" + entry + "/correct",
                        new WorkforceCommands.Correction(
                                lastWeek + "T06:00", lastWeek + "T16:00", 30, false, "Stayed for the changeover"))
                .andExpect(status().isOk());
        String correction = str(json(corrected), "id");
        monday = list(week(hr, e).get("days")).getFirst();
        assertThat(minutes(monday, "attended_minutes")).isEqualByComparingTo("570");
        assertThat(minutes(monday, "overtime_minutes")).isEqualByComparingTo("90");
        assertThat(row("SELECT source,corrects_id,note FROM attendance_entries WHERE id=?", correction))
                .containsEntry("source", "CORRECTION")
                .containsEntry("corrects_id", entry)
                .containsEntry("note", "Stayed for the changeover");
        assertThat(count("SELECT COUNT(*) FROM attendance_entries WHERE tenant_id=? AND employee_id=?", t, e))
                .isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ATTENDANCE_CORRECTED'", t))
                .isEqualTo(1);
        // EP-1b: the correction names the corrected entry with its times before and after.
        assertThat(row("""
                        SELECT entity_type,entity_id,changes->'after'->>'corrected_by_entry' AS by
                        FROM audit_events WHERE tenant_id=? AND action='ATTENDANCE_CORRECTED'""", t))
                .containsEntry("entity_type", "ATTENDANCE_ENTRY")
                .containsEntry("entity_id", entry)
                .containsEntry("by", correction);
        // The list shows both, the original as superseded.
        var items = list(workforce.attendance(hr, e, null, null, 50, null).get("items"));
        assertThat(items).hasSize(2);
        assertThat(items.stream()
                        .filter(i -> entry.equals(i.get("id")))
                        .findFirst()
                        .orElseThrow())
                .containsEntry("superseded", true);

        // An entry is corrected once; corrections need a reason; operators cannot correct.
        command(
                        planner,
                        "/api/workforce/attendance/" + entry + "/correct",
                        new WorkforceCommands.Correction(lastWeek + "T06:00", lastWeek + "T15:00", 30, false, "Again"))
                .andExpect(status().isConflict());
        command(
                        operator,
                        "/api/workforce/attendance/" + correction + "/correct",
                        new WorkforceCommands.Correction(lastWeek + "T06:00", lastWeek + "T15:00", 30, false, "Mine"))
                .andExpect(status().isForbidden());
        command(planner, "/api/workforce/attendance/" + correction + "/correct", Map.of("voidEntry", false))
                .andExpect(status().isBadRequest());

        // Voiding the correction leaves no attended time; the history stays.
        command(
                        planner,
                        "/api/workforce/attendance/" + correction + "/correct",
                        new WorkforceCommands.Correction(null, null, null, true, "Recorded on the wrong person"))
                .andExpect(status().isOk());
        monday = list(week(hr, e).get("days")).getFirst();
        assertThat(minutes(monday, "attended_minutes")).isEqualByComparingTo("0");
        assertThat(count("SELECT COUNT(*) FROM attendance_entries WHERE tenant_id=? AND employee_id=?", t, e))
                .isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ATTENDANCE_VOIDED'", t))
                .isEqualTo(1);

        // The database refuses edits and deletes of closed entries.
        assertThatThrownBy(() -> update("UPDATE attendance_entries SET break_minutes=0 WHERE id=?", entry))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> update("DELETE FROM attendance_entries WHERE id=?", entry))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void nightShiftAcrossMidnightAndOvertimeThresholds() throws Exception {
        String e = employee("E-001", "Nadeesha", null);
        roster(e, lastWeek, bm1, night);
        // Monday 22:00 to Tuesday 06:30 belongs to Monday: 8 h attended after the break.
        record(e, lastWeek, "22:00", lastWeek.plusDays(1), "06:30", 30);
        var days = list(week(hr, e).get("days"));
        assertThat(days.getFirst())
                .containsEntry("kind", "SHIFT")
                .containsEntry("start", "22:00")
                .containsEntry("end", "06:00");
        assertThat(minutes(days.getFirst(), "rostered_minutes")).isEqualByComparingTo("450");
        assertThat(minutes(days.getFirst(), "attended_minutes")).isEqualByComparingTo("480");
        assertThat(minutes(days.getFirst(), "overtime_minutes")).isEqualByComparingTo("0");
        assertThat(minutes(days.get(1), "attended_minutes")).isEqualByComparingTo("0");

        // A long week on day shifts: 6 × 9 h = 54 h.
        String d = employee("E-002", "Dasun", null);
        roster(d, lastWeek, bm2, day);
        for (int i = 0; i < 6; i++) record(d, lastWeek.plusDays(i), "06:00", "15:30");
        var totals = map(week(hr, d).get("totals"));
        // Defaults: 8 h/day (6 × 1 h daily) and 45 h/week (54 − 6 − 45 = 3 h weekly).
        assertThat(minutes(totals, "attended_minutes")).isEqualByComparingTo("3240");
        assertThat(minutes(totals, "daily_overtime_minutes")).isEqualByComparingTo("360");
        assertThat(minutes(totals, "weekly_overtime_minutes")).isEqualByComparingTo("180");
        assertThat(minutes(totals, "overtime_minutes")).isEqualByComparingTo("540");
        assertThat(minutes(totals, "normal_minutes")).isEqualByComparingTo("2700");

        // Workspace thresholds of 10 h/day and 40 h/week: no daily overtime, 14 h weekly.
        command(hr, "/api/workforce/settings", new WorkforceCommands.Settings(600, 2400, List.of(1, 2, 3, 4, 5)))
                .andExpect(status().isOk());
        command(planner, "/api/workforce/settings", new WorkforceCommands.Settings(600, 2400, List.of(1, 2, 3, 4, 5)))
                .andExpect(status().isForbidden());
        totals = map(week(hr, d).get("totals"));
        assertThat(minutes(totals, "daily_overtime_minutes")).isEqualByComparingTo("0");
        assertThat(minutes(totals, "weekly_overtime_minutes")).isEqualByComparingTo("840");
    }

    @Test
    void productiveTimeComesFromTheLinkedUsersOperationLogs() throws Exception {
        String e = employee("E-001", "Kasun", operator);
        roster(e, lastWeek, bm1, day);
        record(e, lastWeek, "06:00", "14:00");
        approvedRouting(bottle, "R1", op(10, "Blow", bm1));
        String order = releasedOrder("1000", bm1, "NORMAL");
        var operation = row("SELECT id FROM mo_operations WHERE tenant_id=? AND order_id=? LIMIT 1", t, order);
        // Two hours of run time inside the attendance, one hour after clocking out (not productive attendance).
        for (var span : List.of(List.of("08:00", "10:00"), List.of("15:00", "16:00")))
            update(
                    """
                    INSERT INTO mo_operation_time_logs(id,tenant_id,operation_id,order_id,machine_id,user_id,activity,crew_size,
                                                       started_at,ended_at,end_reason)
                    VALUES(?,?,?,?,?,?,'RUN',1,(?::timestamp AT TIME ZONE 'Asia/Colombo'),(?::timestamp AT TIME ZONE 'Asia/Colombo'),'PAUSED')""",
                    id(),
                    t,
                    str(operation, "id"),
                    order,
                    bm1,
                    operator.id(),
                    lastWeek + " " + span.get(0),
                    lastWeek + " " + span.get(1));
        var monday = list(week(operator, e).get("days")).getFirst();
        assertThat(minutes(monday, "productive_minutes")).isEqualByComparingTo("120");
        assertThat(minutes(monday, "idle_minutes")).isEqualByComparingTo("330");
    }

    @Test
    void clockInAndOutByTheEmployeeOrASupervisor() throws Exception {
        String e = employee("E-001", "Kasun", operator);
        String other = employee("E-002", "Nimal", null);
        var in = json(
                command(operator, "/api/workforce/attendance/clock-in", new WorkforceCommands.ClockIn(null, null, "")));
        String entry = str(in, "id");
        command(operator, "/api/workforce/attendance/clock-in", new WorkforceCommands.ClockIn(null, null, ""))
                .andExpect(status().isConflict());
        query(operator, "/api/workforce/me")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.open_entry.id").value(entry));
        // The employee cannot backdate, nor clock in a colleague.
        command(
                        operator,
                        "/api/workforce/attendance/" + entry + "/clock-out",
                        new WorkforceCommands.ClockOut(lastWeek + "T08:00", 0))
                .andExpect(status().isForbidden());
        command(operator, "/api/workforce/attendance/clock-in", new WorkforceCommands.ClockIn(other, null, ""))
                .andExpect(status().isForbidden());
        command(operator, "/api/workforce/attendance/" + entry + "/clock-out", new WorkforceCommands.ClockOut(null, 0))
                .andExpect(status().isOk());
        assertThat(row("SELECT source,clock_out FROM attendance_entries WHERE id=?", entry))
                .containsEntry("source", "SELF")
                .doesNotContainEntry("clock_out", null);

        // A supervisor clocks a colleague in and out at past times.
        var sup = json(command(
                planner,
                "/api/workforce/attendance/clock-in",
                new WorkforceCommands.ClockIn(other, lastWeek + "T06:05", "Forgot the card")));
        command(
                        planner,
                        "/api/workforce/attendance/" + str(sup, "id") + "/clock-out",
                        new WorkforceCommands.ClockOut(lastWeek + "T14:10", 30))
                .andExpect(status().isOk());
        assertThat(str(row("SELECT source FROM attendance_entries WHERE id=?", str(sup, "id")), "source"))
                .isEqualTo("SUPERVISOR");
        // Overlapping times are refused.
        command(
                        hr,
                        "/api/workforce/attendance",
                        new WorkforceCommands.Attendance(other, lastWeek + "T13:00", lastWeek + "T15:00", 0, ""))
                .andExpect(status().isConflict());
        // A user without an employee record cannot clock in.
        command(operator2, "/api/workforce/attendance/clock-in", new WorkforceCommands.ClockIn(null, null, ""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Your account is not linked to an employee record"));
    }

    @Test
    void weeklyApprovalNeverByTheEmployee() throws Exception {
        // The HR officer is also an employee; their own week needs someone else.
        String own = employee("E-001", "HR Officer", hr);
        String worker = employee("E-002", "Worker", operator);
        record(own, lastWeek, "08:00", "16:00");
        record(worker, lastWeek, "06:00", "14:00");
        String mine = str(
                json(command(
                        hr,
                        "/api/workforce/timesheets/submit",
                        new WorkforceCommands.SubmitTimesheet(own, lastWeek.toString()))),
                "id");
        command(hr, "/api/workforce/timesheets/" + mine + "/approve", new WorkforceCommands.Decision(null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("A different authorized person must approve this timesheet"));
        // The operator submits their own week; operators cannot approve.
        String theirs = str(
                json(command(
                        operator,
                        "/api/workforce/timesheets/submit",
                        new WorkforceCommands.SubmitTimesheet(worker, lastWeek.toString()))),
                "id");
        command(operator, "/api/workforce/timesheets/" + theirs + "/approve", new WorkforceCommands.Decision(null))
                .andExpect(status().isForbidden());
        command(
                        operator,
                        "/api/workforce/timesheets/submit",
                        new WorkforceCommands.SubmitTimesheet(own, lastWeek.toString()))
                .andExpect(status().isForbidden());
        // Returning needs a note; then resubmitted and approved by the planner.
        command(planner, "/api/workforce/timesheets/" + theirs + "/return", new WorkforceCommands.Decision(""))
                .andExpect(status().isConflict());
        command(
                        planner,
                        "/api/workforce/timesheets/" + theirs + "/return",
                        new WorkforceCommands.Decision("Missing Friday"))
                .andExpect(status().isOk());
        command(
                        operator,
                        "/api/workforce/timesheets/submit",
                        new WorkforceCommands.SubmitTimesheet(worker, lastWeek.toString()))
                .andExpect(status().isOk());
        var awaiting = timesheets.awaiting(planner, 10);
        assertThat(list(awaiting.get("items"))).hasSize(2);
        command(planner, "/api/workforce/timesheets/" + theirs + "/approve", new WorkforceCommands.Decision("OK"))
                .andExpect(status().isOk());
        command(planner, "/api/workforce/timesheets/" + mine + "/approve", new WorkforceCommands.Decision("OK"))
                .andExpect(status().isOk());
        assertThat(row("SELECT status,attended_minutes FROM timesheets WHERE id=?", theirs))
                .containsEntry("status", "APPROVED");
        assertThat(dec(row("SELECT attended_minutes FROM timesheets WHERE id=?", theirs)
                        .get("attended_minutes")))
                .isEqualByComparingTo("450");
        // The approved week is closed for attendance and immutable.
        command(
                        hr,
                        "/api/workforce/attendance",
                        new WorkforceCommands.Attendance(
                                worker, lastWeek.plusDays(1) + "T06:00", lastWeek.plusDays(1) + "T14:00", 30, ""))
                .andExpect(status().isConflict());
        assertThatThrownBy(() -> update("UPDATE timesheets SET status='SUBMITTED' WHERE id=?", theirs))
                .isInstanceOf(DataAccessException.class);
        // A week not yet started cannot be submitted.
        command(
                        operator,
                        "/api/workforce/timesheets/submit",
                        new WorkforceCommands.SubmitTimesheet(
                                worker, thisWeek.plusWeeks(1).toString()))
                .andExpect(status().isConflict());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action IN ('TIMESHEET_SUBMITTED','TIMESHEET_RETURNED','TIMESHEET_APPROVED')",
                        t))
                .isEqualTo(6);
    }
}
