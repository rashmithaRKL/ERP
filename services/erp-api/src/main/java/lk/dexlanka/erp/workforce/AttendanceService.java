package lk.dexlanka.erp.workforce;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V82 attendance (clock in/out, supervisor entries, append-only corrections) and weekly timesheet approval.
 *
 * <ul>
 *   <li>An employee linked to the signed-in user clocks in and out for themselves at the current time; supervisors
 *       (ADMIN, HR, PLANNER) record entries for anyone, with past times.
 *   <li>A closed entry never changes: a correction is a new entry that replaces it (or voids it), with a reason, and is
 *       audited. Entries of one employee never overlap and last at most 24 hours.
 *   <li>A week is submitted by the employee or a supervisor and approved by a supervisor who is not the employee
 *       ("A different authorized person must approve this timesheet"); an approved week's attendance is frozen.
 * </ul>
 */
@Service
public class AttendanceService {
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final Store s;
    private final WorkforceRules rules;
    private final Timesheets timesheets;

    AttendanceService(Store s, WorkforceRules rules, Timesheets timesheets) {
        this.s = s;
        this.rules = rules;
        this.timesheets = timesheets;
    }

    /** Clocks the signed-in employee in now, or (supervisor) another employee at {@code at}. */
    @Transactional
    public Map<String, Object> clockIn(Actor a, WorkforceCommands.ClockIn c, String key) {
        return s.once(a, key, "workforce-clock-in", c, () -> {
            var e = rules.target(a, c.employeeId());
            require(!"LEFT".equals(e.get("status")), str(e, "name") + " has left");
            boolean self = WorkforceRules.self(a, e);
            var now = Instant.now();
            Instant in = now;
            if (c.at() != null && !c.at().isBlank()) {
                if (!WorkforceRules.supervisor(a))
                    throw new AccessDeniedException("Your role cannot perform this action");
                in = WorkforceCalc.local(c.at());
                require(!in.isAfter(now.plusSeconds(60)), "A clock-in cannot be in the future");
            }
            var open = s.list(
                    "SELECT clock_in FROM attendance_entries WHERE tenant_id=? AND employee_id=? AND clock_out IS NULL",
                    a.tenant(),
                    str(e, "id"));
            require(
                    open.isEmpty(),
                    str(e, "name") + " is already clocked in since "
                            + (open.isEmpty()
                                    ? ""
                                    : local(Timesheets.instant(open.getFirst().get("clock_in")))));
            noOverlap(a, str(e, "id"), in, null, null);
            var day = WorkforceCalc.dateOf(in);
            rules.weekOpen(a, e, day);
            String id = Store.id();
            s.db().update(
                            """
                    INSERT INTO attendance_entries(id,tenant_id,employee_id,work_date,clock_in,source,note,created_by)
                    VALUES(?,?,?,?::date,?,?,?,?)""",
                            id,
                            a.tenant(),
                            str(e, "id"),
                            day.toString(),
                            ts(in),
                            self ? "SELF" : "SUPERVISOR",
                            c.note() == null ? "" : c.note().strip(),
                            a.id());
            s.audit(a, "ATTENDANCE_CLOCKED_IN", str(e, "number"), str(e, "name") + " clocked in at " + local(in));
            return Map.of("id", id, "workDate", day.toString(), "clockIn", in.toString());
        });
    }

    /** Clocks an open entry out now, or (supervisor) at {@code at}. */
    @Transactional
    public Map<String, Object> clockOut(Actor a, String id, WorkforceCommands.ClockOut c, String key) {
        return s.once(a, key, "workforce-clock-out:" + id, c, () -> {
            var entry = s.one("SELECT * FROM attendance_entries WHERE tenant_id=? AND id=?", a.tenant(), id);
            var e = rules.employee(a, str(entry, "employee_id"));
            WorkforceRules.selfOrSupervisor(a, e);
            require(entry.get("clock_out") == null, "This entry is already clocked out");
            var in = Timesheets.instant(entry.get("clock_in"));
            var out = Instant.now();
            if (c.at() != null && !c.at().isBlank()) {
                if (!WorkforceRules.supervisor(a))
                    throw new AccessDeniedException("Your role cannot perform this action");
                out = WorkforceCalc.local(c.at());
                require(!out.isAfter(Instant.now().plusSeconds(60)), "A clock-out cannot be in the future");
            }
            interval(in, out, c.breakMinutes());
            noOverlap(a, str(e, "id"), in, out, id);
            rules.weekOpen(a, e, LocalDate.parse(str(entry, "work_date")));
            s.db().update("""
                    UPDATE attendance_entries SET clock_out=?,break_minutes=?,closed_by=?,closed_at=now()
                    WHERE tenant_id=? AND id=?""", ts(out), c.breakMinutes(), a.id(), a.tenant(), id);
            s.audit(
                    a,
                    "ATTENDANCE_CLOCKED_OUT",
                    str(e, "number"),
                    str(e, "name") + " clocked out at " + local(out) + " (break " + c.breakMinutes() + " min)");
            return Map.of("id", id, "clockOut", out.toString());
        });
    }

    /** A complete entry recorded by a supervisor (for example from a paper sign-in sheet). */
    @Transactional
    public Map<String, Object> record(Actor a, WorkforceCommands.Attendance c, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-attendance", c, () -> {
            var e = rules.employee(a, c.employeeId());
            var in = WorkforceCalc.local(c.clockIn());
            var out = WorkforceCalc.local(c.clockOut());
            interval(in, out, c.breakMinutes());
            require(!out.isAfter(Instant.now().plusSeconds(60)), "Attendance cannot be recorded in the future");
            noOverlap(a, c.employeeId(), in, out, null);
            var day = WorkforceCalc.dateOf(in);
            rules.weekOpen(a, e, day);
            String id = Store.id();
            s.db().update(
                            """
                    INSERT INTO attendance_entries(id,tenant_id,employee_id,work_date,clock_in,clock_out,break_minutes,source,note,
                                                   created_by,closed_by,closed_at)
                    VALUES(?,?,?,?::date,?,?,?,'SUPERVISOR',?,?,?,now())""",
                            id,
                            a.tenant(),
                            c.employeeId(),
                            day.toString(),
                            ts(in),
                            ts(out),
                            c.breakMinutes(),
                            c.note() == null ? "" : c.note().strip(),
                            a.id(),
                            a.id());
            s.audit(
                    a,
                    "ATTENDANCE_RECORDED",
                    str(e, "number"),
                    str(e, "name") + ": " + local(in) + " – " + local(out) + " (break " + c.breakMinutes() + " min)");
            return Map.of("id", id, "workDate", day.toString());
        });
    }

    /** Replaces (or voids) a closed entry with a new, audited correction (supervisors). */
    @Transactional
    public Map<String, Object> correct(Actor a, String id, WorkforceCommands.Correction c, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-attendance-correct:" + id, c, () -> {
            var old = s.one("SELECT * FROM attendance_entries WHERE tenant_id=? AND id=?", a.tenant(), id);
            var e = rules.employee(a, str(old, "employee_id"));
            require(old.get("clock_out") != null, "Clock the entry out before correcting it");
            require(!Boolean.TRUE.equals(old.get("voided")), "This entry is a void; it cannot be corrected");
            require(
                    s.list("SELECT 1 FROM attendance_entries WHERE tenant_id=? AND corrects_id=?", a.tenant(), id)
                            .isEmpty(),
                    "This entry was already corrected; correct its latest version");
            var oldIn = Timesheets.instant(old.get("clock_in"));
            var oldOut = Timesheets.instant(old.get("clock_out"));
            int oldBreak = ((Number) old.get("break_minutes")).intValue();
            rules.weekOpen(a, e, LocalDate.parse(str(old, "work_date")));
            String newId = Store.id();
            String reason = c.reason().strip();
            if (Boolean.TRUE.equals(c.voidEntry())) {
                s.db().update(
                                """
                        INSERT INTO attendance_entries(id,tenant_id,employee_id,work_date,clock_in,clock_out,break_minutes,source,
                                                       corrects_id,voided,note,created_by,closed_by,closed_at)
                        VALUES(?,?,?,?::date,?,?,?,'CORRECTION',?,true,?,?,?,now())""",
                                newId,
                                a.tenant(),
                                str(e, "id"),
                                str(old, "work_date"),
                                ts(oldIn),
                                ts(oldOut),
                                oldBreak,
                                id,
                                reason,
                                a.id(),
                                a.id());
                s.audit(
                        a,
                        "ATTENDANCE_VOIDED",
                        str(e, "number"),
                        str(e, "name") + ": " + local(oldIn) + " – " + local(oldOut) + " voided (" + reason + ")");
                return Map.of("id", newId, "corrects", id, "voided", true);
            }
            var in = c.clockIn() == null || c.clockIn().isBlank() ? oldIn : WorkforceCalc.local(c.clockIn());
            var out = c.clockOut() == null || c.clockOut().isBlank() ? oldOut : WorkforceCalc.local(c.clockOut());
            int brk = c.breakMinutes() == null ? oldBreak : c.breakMinutes();
            interval(in, out, brk);
            require(!out.isAfter(Instant.now().plusSeconds(60)), "Attendance cannot be recorded in the future");
            require(
                    !in.equals(oldIn) || !out.equals(oldOut) || brk != oldBreak,
                    "The correction changes nothing; adjust a time or the break");
            noOverlap(a, str(e, "id"), in, out, id);
            var day = WorkforceCalc.dateOf(in);
            rules.weekOpen(a, e, day);
            s.db().update(
                            """
                    INSERT INTO attendance_entries(id,tenant_id,employee_id,work_date,clock_in,clock_out,break_minutes,source,
                                                   corrects_id,note,created_by,closed_by,closed_at)
                    VALUES(?,?,?,?::date,?,?,?,'CORRECTION',?,?,?,?,now())""",
                            newId,
                            a.tenant(),
                            str(e, "id"),
                            day.toString(),
                            ts(in),
                            ts(out),
                            brk,
                            id,
                            reason,
                            a.id(),
                            a.id());
            s.audit(
                    a,
                    "ATTENDANCE_CORRECTED",
                    str(e, "number"),
                    str(e, "name") + ": " + local(oldIn) + " – " + local(oldOut) + " (break " + oldBreak + ") → "
                            + local(in) + " – " + local(out) + " (break " + brk + ") (" + reason + ")",
                    "ATTENDANCE_ENTRY",
                    id,
                    Map.of("clock_in", oldIn.toString(), "clock_out", oldOut.toString(), "break_minutes", oldBreak),
                    Map.of(
                            "clock_in",
                            in.toString(),
                            "clock_out",
                            out.toString(),
                            "break_minutes",
                            brk,
                            "corrected_by_entry",
                            newId));
            return Map.of("id", newId, "corrects", id, "voided", false);
        });
    }

    private static void interval(Instant in, Instant out, int breakMinutes) {
        require(out.isAfter(in), "The clock-out must be after the clock-in");
        long minutes = Duration.between(in, out).toMinutes();
        require(minutes <= 24 * 60, "An attendance entry lasts at most 24 hours");
        require(breakMinutes < Math.max(minutes, 1), "The break must be shorter than the attended time");
    }

    /**
     * No effective entry of the employee overlaps {@code [in, out)} ({@code out} null = open-ended); {@code ignore} is the
     * entry being closed or corrected.
     */
    private void noOverlap(Actor a, String employee, Instant in, Instant out, String ignore) {
        var clash = s.list(
                """
                SELECT e.clock_in FROM attendance_entries e
                WHERE e.tenant_id=? AND e.employee_id=? AND e.id<>COALESCE(?,'') AND NOT e.voided
                  AND NOT EXISTS (SELECT 1 FROM attendance_entries c WHERE c.tenant_id=e.tenant_id AND c.corrects_id=e.id)
                  AND COALESCE(e.clock_out, 'infinity'::timestamptz) > ? AND (?::timestamptz IS NULL OR e.clock_in < ?)
                LIMIT 1""", a.tenant(), employee, ignore, ts(in), out == null ? null : ts(out), out == null ? null : ts(out));
        require(
                clash.isEmpty(),
                "This overlaps the attendance entry from "
                        + (clash.isEmpty()
                                ? ""
                                : local(Timesheets.instant(clash.getFirst().get("clock_in")))));
    }

    // ------------------------------------------------------------------ timesheets

    /** Submits an employee's week (Monday) for approval: the employee themselves or a supervisor. */
    @Transactional
    public Map<String, Object> submit(Actor a, WorkforceCommands.SubmitTimesheet c, String key) {
        return s.once(a, key, "workforce-timesheet-submit", c, () -> {
            var e = rules.target(a, c.employeeId());
            var week = WorkforceRules.monday(c.weekStart());
            require(!week.isAfter(Store.today()), "A week can be submitted once it has started");
            var existing = s.list(
                    "SELECT id,status FROM timesheets WHERE tenant_id=? AND employee_id=? AND week_start=?::date",
                    a.tenant(),
                    str(e, "id"),
                    week.toString());
            if (!existing.isEmpty()) {
                require(!"APPROVED".equals(existing.getFirst().get("status")), "This timesheet is already approved");
                require(
                        !"SUBMITTED".equals(existing.getFirst().get("status")),
                        "This timesheet is already awaiting approval");
            }
            var w = timesheets.week(a.tenant(), e, week, timesheets.settings(a.tenant()));
            require(!w.open(), "Clock out first: the week has an open attendance entry");
            String id;
            if (existing.isEmpty()) {
                id = Store.id();
                s.db().update(
                                """
                        INSERT INTO timesheets(id,tenant_id,employee_id,week_start,status,rostered_minutes,attended_minutes,
                                               productive_minutes,overtime_minutes,leave_days,submitted_by)
                        VALUES(?,?,?,?::date,'SUBMITTED',?,?,?,?,?,?)""",
                                id,
                                a.tenant(),
                                str(e, "id"),
                                week.toString(),
                                WorkforceCalc.minutes(w.rostered()),
                                WorkforceCalc.minutes(w.attended()),
                                WorkforceCalc.minutes(w.productive()),
                                WorkforceCalc.minutes(w.overtime()),
                                w.leaveDays(),
                                a.id());
            } else {
                id = str(existing.getFirst(), "id");
                s.db().update(
                                """
                        UPDATE timesheets SET status='SUBMITTED',rostered_minutes=?,attended_minutes=?,productive_minutes=?,
                               overtime_minutes=?,leave_days=?,submitted_by=?,submitted_at=now(),decided_by=NULL,
                               decided_at=NULL,decision_note=''
                        WHERE tenant_id=? AND id=?""",
                                WorkforceCalc.minutes(w.rostered()),
                                WorkforceCalc.minutes(w.attended()),
                                WorkforceCalc.minutes(w.productive()),
                                WorkforceCalc.minutes(w.overtime()),
                                w.leaveDays(),
                                a.id(),
                                a.tenant(),
                                id);
            }
            s.audit(
                    a,
                    "TIMESHEET_SUBMITTED",
                    str(e, "number"),
                    str(e, "name") + ": week of " + week + ", " + WorkforceCalc.hours(w.attended()) + " h attended, "
                            + WorkforceCalc.hours(w.overtime()) + " h overtime");
            return Map.of("id", id, "status", "SUBMITTED");
        });
    }

    /** Approves a submitted week (supervisors; never the employee's own). The totals are snapshotted again. */
    @Transactional
    public Map<String, Object> approve(Actor a, String id, WorkforceCommands.Decision c, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-timesheet-approve:" + id, c, () -> {
            var t = s.one("SELECT * FROM timesheets WHERE tenant_id=? AND id=?", a.tenant(), id);
            var e = rules.employee(a, str(t, "employee_id"));
            WorkforceRules.independent(a, e, null, "timesheet");
            require("SUBMITTED".equals(t.get("status")), "Only a submitted timesheet can be approved");
            var week = LocalDate.parse(t.get("week_start").toString());
            var w = timesheets.week(a.tenant(), e, week, timesheets.settings(a.tenant()));
            require(!w.open(), "Clock out first: the week has an open attendance entry");
            s.db().update(
                            """
                    UPDATE timesheets SET status='APPROVED',rostered_minutes=?,attended_minutes=?,productive_minutes=?,
                           overtime_minutes=?,leave_days=?,decided_by=?,decided_at=now(),decision_note=?
                    WHERE tenant_id=? AND id=?""",
                            WorkforceCalc.minutes(w.rostered()),
                            WorkforceCalc.minutes(w.attended()),
                            WorkforceCalc.minutes(w.productive()),
                            WorkforceCalc.minutes(w.overtime()),
                            w.leaveDays(),
                            a.id(),
                            c.note() == null ? "" : c.note().strip(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "TIMESHEET_APPROVED",
                    str(e, "number"),
                    str(e, "name") + ": week of " + week + ", " + WorkforceCalc.hours(w.normal()) + " h normal, "
                            + WorkforceCalc.hours(w.overtime()) + " h overtime");
            return Map.of("id", id, "status", "APPROVED");
        });
    }

    /** Returns a submitted week to the employee with a note (supervisors). */
    @Transactional
    public Map<String, Object> returnTimesheet(Actor a, String id, WorkforceCommands.Decision c, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-timesheet-return:" + id, c, () -> {
            var t = s.one("SELECT * FROM timesheets WHERE tenant_id=? AND id=?", a.tenant(), id);
            var e = rules.employee(a, str(t, "employee_id"));
            require("SUBMITTED".equals(t.get("status")), "Only a submitted timesheet can be returned");
            String note = c.note() == null ? "" : c.note().strip();
            require(!note.isEmpty(), "Say what needs to change");
            s.db().update(
                            "UPDATE timesheets SET status='RETURNED',decided_by=?,decided_at=now(),decision_note=? WHERE tenant_id=? AND id=?",
                            a.id(),
                            note,
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "TIMESHEET_RETURNED",
                    str(e, "number"),
                    str(e, "name") + ": week of " + t.get("week_start") + " returned (" + note + ")");
            return Map.of("id", id, "status", "RETURNED");
        });
    }

    static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, WorkforceCalc.ZONE);
    }

    static String local(Instant instant) {
        return HM.format(instant.atZone(WorkforceCalc.ZONE));
    }
}
