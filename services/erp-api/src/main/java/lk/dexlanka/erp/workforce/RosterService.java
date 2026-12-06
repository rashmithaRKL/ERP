package lk.dexlanka.erp.workforce;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V52 weekly rosters on the V10 shift calendars (ADMIN, HR, PLANNER). A roster assigns an employee one shift pattern
 * for a week, on a work center (whose calendar then applies) or under a named calendar; day exceptions take a day off or
 * move it to another shift. Rosters are read-only towards production: they never change work-center calendars, the
 * V13 scheduler or V15 OEE planned time.
 */
@Service
public class RosterService {
    private final Store s;
    private final WorkforceRules rules;

    RosterService(Store s, WorkforceRules rules) {
        this.s = s;
        this.rules = rules;
    }

    /** A shift pattern resolved against the calendar it must belong to. */
    private record Placement(String machineId, String machineCode, String calendarId, String patternId, String patternCode,
            int patternWeekdays) {}

    private Placement place(Actor a, String machineId, String calendarId, String patternId) {
        String machine = EmployeeService.blank(machineId);
        String calendar = EmployeeService.blank(calendarId);
        String machineCode = null;
        if (machine != null) {
            machineCode = str(s.one("SELECT code FROM machines WHERE tenant_id=? AND id=?", a.tenant(), machine), "code");
            var resolved = s.list("""
                    SELECT COALESCE(
                        (SELECT calendar_id FROM work_center_calendars WHERE tenant_id=? AND machine_id=?),
                        (SELECT id FROM shift_calendars WHERE tenant_id=? AND plant_default)) AS calendar_id""",
                    a.tenant(),
                    machine,
                    a.tenant());
            String own = (String) resolved.getFirst().get("calendar_id");
            require(
                    own != null,
                    "Work center " + machineCode
                            + " has no shift calendar; assign one under Routings & shifts first");
            require(
                    calendar == null || calendar.equals(own),
                    "Choose a shift of work center " + machineCode + "'s own calendar");
            calendar = own;
        }
        require(calendar != null, "Choose a work center or a shift calendar");
        var c = s.one("SELECT id,code FROM shift_calendars WHERE tenant_id=? AND id=?", a.tenant(), calendar);
        var p = s.one("SELECT id,code,weekdays FROM shift_patterns WHERE tenant_id=? AND id=?", a.tenant(), patternId);
        require(
                !s.list(
                                "SELECT 1 FROM shift_calendar_patterns WHERE tenant_id=? AND calendar_id=? AND pattern_id=?",
                                a.tenant(),
                                calendar,
                                patternId)
                        .isEmpty(),
                "Shift " + p.get("code") + " is not part of calendar " + c.get("code"));
        return new Placement(
                machine,
                machineCode,
                calendar,
                patternId,
                str(p, "code"),
                ((Number) p.get("weekdays")).intValue());
    }

    /** Sets (or replaces) an employee's shift for a week. */
    @Transactional
    public Map<String, Object> assign(Actor a, WorkforceCommands.Roster c, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-roster", c, () -> {
            var e = rules.employee(a, c.employeeId());
            require(!"LEFT".equals(e.get("status")), str(e, "name") + " has left; rosters are for current employees");
            var week = WorkforceRules.monday(c.weekStart());
            var p = place(a, c.machineId(), c.calendarId(), c.patternId());
            int mask = c.weekdays() == null || c.weekdays().isEmpty()
                    ? p.patternWeekdays()
                    : WorkforceCalc.mask(c.weekdays());
            String id = Store.id();
            var row = s.one("""
                    INSERT INTO roster_assignments(id,tenant_id,employee_id,week_start,machine_id,calendar_id,pattern_id,weekdays,
                                                   created_by,updated_by)
                    VALUES(?,?,?,?::date,?,?,?,?,?,?)
                    ON CONFLICT (tenant_id,employee_id,week_start) DO UPDATE SET machine_id=EXCLUDED.machine_id,
                        calendar_id=EXCLUDED.calendar_id,pattern_id=EXCLUDED.pattern_id,weekdays=EXCLUDED.weekdays,
                        updated_by=EXCLUDED.updated_by,updated_at=now()
                    RETURNING id""",
                    id,
                    a.tenant(),
                    c.employeeId(),
                    week.toString(),
                    p.machineId(),
                    p.calendarId(),
                    p.patternId(),
                    mask,
                    a.id(),
                    a.id());
            s.audit(
                    a,
                    "ROSTER_ASSIGNED",
                    str(e, "number"),
                    str(e, "name") + ": " + p.patternCode() + (p.machineCode() == null ? "" : " on " + p.machineCode())
                            + ", week of " + week);
            return Map.of("id", str(row, "id"), "weekStart", week.toString(), "weekdays", WorkforceCalc.weekdays(mask));
        });
    }

    @Transactional
    public Map<String, Object> remove(Actor a, String id, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-roster-remove:" + id, Map.of("id", id), () -> {
            var r = s.one("""
                    SELECT r.week_start::text AS week_start,e.number,e.name FROM roster_assignments r
                    JOIN employees e ON e.tenant_id=r.tenant_id AND e.id=r.employee_id
                    WHERE r.tenant_id=? AND r.id=?""", a.tenant(), id);
            s.db().update("DELETE FROM roster_assignments WHERE tenant_id=? AND id=?", a.tenant(), id);
            s.audit(
                    a,
                    "ROSTER_REMOVED",
                    str(r, "number"),
                    str(r, "name") + ": week of " + str(r, "week_start") + " cleared");
            return Map.of("id", id, "removed", true);
        });
    }

    /** Copies every assignment of {@code fromWeek} into {@code toWeek}; employees already rostered there keep theirs. */
    @Transactional
    public Map<String, Object> copyWeek(Actor a, WorkforceCommands.CopyWeek c, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-roster-copy", c, () -> {
            var from = WorkforceRules.monday(c.fromWeek());
            var to = WorkforceRules.monday(c.toWeek());
            require(!from.equals(to), "Choose a different week to copy into");
            int copied = s.db().update("""
                    INSERT INTO roster_assignments(id,tenant_id,employee_id,week_start,machine_id,calendar_id,pattern_id,weekdays,
                                                   created_by,updated_by)
                    SELECT gen_random_uuid()::text,r.tenant_id,r.employee_id,?::date,r.machine_id,r.calendar_id,r.pattern_id,
                           r.weekdays,?,?
                    FROM roster_assignments r JOIN employees e ON e.tenant_id=r.tenant_id AND e.id=r.employee_id
                    WHERE r.tenant_id=? AND r.week_start=?::date AND e.status<>'LEFT'
                      AND NOT EXISTS (SELECT 1 FROM roster_assignments x WHERE x.tenant_id=r.tenant_id
                                      AND x.employee_id=r.employee_id AND x.week_start=?::date)""",
                    to.toString(),
                    a.id(),
                    a.id(),
                    a.tenant(),
                    from.toString(),
                    to.toString());
            require(copied > 0, "Nothing to copy: the week of " + from + " has no roster for employees not yet rostered");
            s.audit(a, "ROSTER_WEEK_COPIED", to.toString(), copied + " roster(s) copied from the week of " + from);
            return Map.of("copied", copied, "weekStart", to.toString());
        });
    }

    /** Adds (or replaces) a day exception: OFF, or another SHIFT that day. */
    @Transactional
    public Map<String, Object> addException(Actor a, WorkforceCommands.RosterException c, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-roster-exception", c, () -> {
            var e = rules.employee(a, c.employeeId());
            var day = WorkforceRules.date(c.day());
            Placement p = null;
            if ("SHIFT".equals(c.kind())) {
                require(c.patternId() != null && !c.patternId().isBlank(), "Choose the shift worked that day");
                p = place(a, c.machineId(), c.calendarId(), c.patternId());
            }
            s.db().update(
                            "DELETE FROM roster_exceptions WHERE tenant_id=? AND employee_id=? AND day=?::date",
                            a.tenant(),
                            c.employeeId(),
                            day.toString());
            String id = Store.id();
            s.db().update("""
                    INSERT INTO roster_exceptions(id,tenant_id,employee_id,day,kind,machine_id,calendar_id,pattern_id,reason,created_by)
                    VALUES(?,?,?,?::date,?,?,?,?,?,?)""",
                    id,
                    a.tenant(),
                    c.employeeId(),
                    day.toString(),
                    c.kind(),
                    p == null ? null : p.machineId(),
                    p == null ? null : p.calendarId(),
                    p == null ? null : p.patternId(),
                    c.reason().strip(),
                    a.id());
            s.audit(
                    a,
                    "ROSTER_EXCEPTION_ADDED",
                    str(e, "number"),
                    str(e, "name") + " on " + day + ": "
                            + (p == null
                                    ? "off"
                                    : p.patternCode() + (p.machineCode() == null ? "" : " on " + p.machineCode()))
                            + " (" + c.reason().strip() + ")");
            return Map.of("id", id);
        });
    }

    @Transactional
    public Map<String, Object> removeException(Actor a, String id, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-roster-exception-remove:" + id, Map.of("id", id), () -> {
            var r = s.one("""
                    SELECT x.day::text AS day,e.number,e.name FROM roster_exceptions x
                    JOIN employees e ON e.tenant_id=x.tenant_id AND e.id=x.employee_id
                    WHERE x.tenant_id=? AND x.id=?""", a.tenant(), id);
            s.db().update("DELETE FROM roster_exceptions WHERE tenant_id=? AND id=?", a.tenant(), id);
            s.audit(a, "ROSTER_EXCEPTION_REMOVED", str(r, "number"), str(r, "name") + " on " + str(r, "day"));
            return Map.of("id", id, "removed", true);
        });
    }

    static final List<String> KINDS = List.of("OFF", "SHIFT");
}
