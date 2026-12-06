package lk.dexlanka.erp.workforce;

import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.workforce.WorkforceCalc.Shift;
import lk.dexlanka.erp.workforce.WorkforceCalc.Span;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Component;

/**
 * The V52 read engine behind rosters, timesheets, labour cost and payroll preparation: resolves each employee's rostered
 * shift per day (weekly assignment, day exceptions, holidays of the shift calendar), approved leave, effective
 * attendance and productive time (the linked user's shop-floor operation time logs inside the attended time), and the
 * overtime rules of {@link WorkforceCalc}. Reads only; callers own the transaction.
 *
 * <p>Rules per day (the date a shift or a clock-in starts on):
 *
 * <ul>
 *   <li><b>Rostered</b>: the day exception (OFF = none; SHIFT = its pattern) or else the week's assignment when the
 *       weekday is in its mask, unless the assignment's calendar is CLOSED that date (holiday). Minutes = shift length
 *       less its unpaid break.
 *   <li><b>Attended</b>: each effective entry's clock-out − clock-in − its break (an open entry runs to now).
 *   <li><b>Productive</b>: the union of the linked user's operation time logs (SETUP and RUN) that lies inside the day's
 *       attendance intervals, at most the attended time. Idle = attended − productive.
 * </ul>
 */
@Component
class Timesheets {
    private final Store s;

    Timesheets(Store s) {
        this.s = s;
    }

    record Settings(int dailyOvertimeMinutes, int weeklyOvertimeMinutes, int leaveWeekdays) {}

    /** The rostered plan of one employee on one date. {@code kind}: SHIFT, OFF, HOLIDAY or NONE (not rostered). */
    record DayPlan(
            LocalDate date,
            String kind,
            String patternId,
            String patternCode,
            String calendarId,
            String machineId,
            String machineCode,
            Shift shift,
            String note,
            boolean exception) {
        long rosteredSeconds() {
            return "SHIFT".equals(kind) && shift != null ? shift.rosteredMinutes() * 60 : 0;
        }

        static DayPlan none(LocalDate date) {
            return new DayPlan(date, "NONE", null, null, null, null, null, null, null, false);
        }
    }

    /** One leave request's share of a date. */
    record Leave(
            String requestId,
            String typeId,
            String typeCode,
            String typeName,
            boolean paid,
            String status,
            BigDecimal fraction) {}

    /** Everything known about one employee on one date. */
    record Day(
            LocalDate date,
            DayPlan plan,
            List<Leave> leave,
            BigDecimal leaveFraction,
            List<Map<String, Object>> entries,
            long attended,
            long productive,
            Map<String, Long> productiveByMachine,
            boolean open,
            long dailyOvertime) {
        long idle() {
            return Math.max(0, attended - productive);
        }
    }

    /** An ISO week of one employee. */
    record Week(
            LocalDate start,
            List<Day> days,
            long rostered,
            long attended,
            long productive,
            long dailyOvertime,
            long weeklyOvertime,
            BigDecimal leaveDays,
            boolean open) {
        long overtime() {
            return dailyOvertime + weeklyOvertime;
        }

        long normal() {
            return Math.max(0, attended - overtime());
        }
    }

    // ------------------------------------------------------------------ settings

    Settings settings(String tenant) {
        var rows = s.list(
                "SELECT daily_overtime_minutes,weekly_overtime_minutes,leave_weekdays FROM workforce_settings WHERE tenant_id=?",
                tenant);
        if (rows.isEmpty()) return new Settings(480, 2700, 63);
        var r = rows.getFirst();
        return new Settings(
                ((Number) r.get("daily_overtime_minutes")).intValue(),
                ((Number) r.get("weekly_overtime_minutes")).intValue(),
                ((Number) r.get("leave_weekdays")).intValue());
    }

    // ------------------------------------------------------------------ rosters

    /** The plan of every date {@code from}..{@code to} for each employee. */
    Map<String, Map<LocalDate, DayPlan>> plans(
            String tenant, Collection<String> employees, LocalDate from, LocalDate to) {
        var out = new HashMap<String, Map<LocalDate, DayPlan>>();
        for (String e : employees) {
            var days = new LinkedHashMap<LocalDate, DayPlan>();
            for (var d = from; !d.isAfter(to); d = d.plusDays(1)) days.put(d, DayPlan.none(d));
            out.put(e, days);
        }
        if (employees.isEmpty()) return out;
        var ids = array(employees);
        var assignments = s.list(
                """
                SELECT a.id,a.employee_id,a.week_start::text AS week_start,a.weekdays,a.calendar_id,a.machine_id,
                       m.code AS machine_code,p.id AS pattern_id,p.code AS pattern_code,p.start_time::text AS start_time,
                       p.end_time::text AS end_time,p.break_minutes
                FROM roster_assignments a
                JOIN shift_patterns p ON p.tenant_id=a.tenant_id AND p.id=a.pattern_id
                LEFT JOIN machines m ON m.tenant_id=a.tenant_id AND m.id=a.machine_id
                WHERE a.tenant_id=? AND a.employee_id = ANY(?::text[]) AND a.week_start BETWEEN ?::date AND ?::date""",
                tenant,
                ids,
                WorkforceCalc.monday(from).toString(),
                WorkforceCalc.monday(to).toString());
        var calendars = new HashSet<String>();
        for (var a : assignments) calendars.add(str(a, "calendar_id"));
        var closed = new HashMap<String, Map<LocalDate, String>>();
        if (!calendars.isEmpty())
            for (var c : s.list(
                    "SELECT calendar_id,exception_date::text AS day,reason FROM shift_calendar_exceptions WHERE tenant_id=? AND kind='CLOSED' AND calendar_id = ANY(?::text[]) AND exception_date BETWEEN ?::date AND ?::date",
                    tenant,
                    array(calendars),
                    from.toString(),
                    to.toString()))
                closed.computeIfAbsent(str(c, "calendar_id"), k -> new HashMap<>())
                        .put(LocalDate.parse(str(c, "day")), str(c, "reason"));
        for (var a : assignments) {
            var days = out.get(str(a, "employee_id"));
            var monday = LocalDate.parse(str(a, "week_start"));
            int mask = ((Number) a.get("weekdays")).intValue();
            for (int i = 0; i < 7; i++) {
                var d = monday.plusDays(i);
                if (d.isBefore(from) || d.isAfter(to) || !WorkforceCalc.on(mask, d)) continue;
                String holiday =
                        closed.getOrDefault(str(a, "calendar_id"), Map.of()).get(d);
                days.put(
                        d,
                        new DayPlan(
                                d,
                                holiday == null ? "SHIFT" : "HOLIDAY",
                                str(a, "pattern_id"),
                                str(a, "pattern_code"),
                                str(a, "calendar_id"),
                                (String) a.get("machine_id"),
                                (String) a.get("machine_code"),
                                shift(a),
                                holiday,
                                false));
            }
        }
        for (var x : s.list("""
                SELECT x.employee_id,x.day::text AS day,x.kind,x.reason,x.calendar_id,x.machine_id,m.code AS machine_code,
                       p.id AS pattern_id,p.code AS pattern_code,p.start_time::text AS start_time,
                       p.end_time::text AS end_time,p.break_minutes
                FROM roster_exceptions x
                LEFT JOIN shift_patterns p ON p.tenant_id=x.tenant_id AND p.id=x.pattern_id
                LEFT JOIN machines m ON m.tenant_id=x.tenant_id AND m.id=x.machine_id
                WHERE x.tenant_id=? AND x.employee_id = ANY(?::text[]) AND x.day BETWEEN ?::date AND ?::date""", tenant, ids, from.toString(), to.toString())) {
            var d = LocalDate.parse(str(x, "day"));
            var days = out.get(str(x, "employee_id"));
            if ("OFF".equals(x.get("kind")))
                days.put(d, new DayPlan(d, "OFF", null, null, null, null, null, null, str(x, "reason"), true));
            else
                days.put(
                        d,
                        new DayPlan(
                                d,
                                "SHIFT",
                                str(x, "pattern_id"),
                                str(x, "pattern_code"),
                                str(x, "calendar_id"),
                                (String) x.get("machine_id"),
                                (String) x.get("machine_code"),
                                shift(x),
                                str(x, "reason"),
                                true));
        }
        return out;
    }

    private static Shift shift(Map<String, Object> r) {
        return new Shift(
                LocalTime.parse(str(r, "start_time")),
                LocalTime.parse(str(r, "end_time")),
                ((Number) r.get("break_minutes")).intValue());
    }

    // ------------------------------------------------------------------ leave

    /** Leave of PENDING and APPROVED requests per employee and date (dates the leave counts on only). */
    Map<String, Map<LocalDate, List<Leave>>> leaves(
            String tenant, Collection<String> employees, LocalDate from, LocalDate to, int leaveWeekdays) {
        var out = new HashMap<String, Map<LocalDate, List<Leave>>>();
        if (employees.isEmpty()) return out;
        for (var r : s.list("""
                SELECT r.id,r.employee_id,r.start_date::text AS start_date,r.end_date::text AS end_date,r.start_half,
                       r.end_half,r.status,t.id AS type_id,t.code,t.name,t.paid
                FROM leave_requests r JOIN leave_types t ON t.tenant_id=r.tenant_id AND t.id=r.leave_type_id
                WHERE r.tenant_id=? AND r.employee_id = ANY(?::text[]) AND r.status IN ('PENDING','APPROVED')
                  AND r.start_date<=?::date AND r.end_date>=?::date""", tenant, array(employees), to.toString(), from.toString())) {
            var start = LocalDate.parse(str(r, "start_date"));
            var end = LocalDate.parse(str(r, "end_date"));
            for (var d = start.isBefore(from) ? from : start; !d.isAfter(end) && !d.isAfter(to); d = d.plusDays(1)) {
                var fraction = WorkforceCalc.leaveFraction(
                        d, start, end, (Boolean) r.get("start_half"), (Boolean) r.get("end_half"), leaveWeekdays);
                if (fraction.signum() == 0) continue;
                out.computeIfAbsent(str(r, "employee_id"), k -> new HashMap<>())
                        .computeIfAbsent(d, k -> new ArrayList<>())
                        .add(new Leave(
                                str(r, "id"),
                                str(r, "type_id"),
                                str(r, "code"),
                                str(r, "name"),
                                (Boolean) r.get("paid"),
                                str(r, "status"),
                                fraction));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ days and weeks

    /** Every date {@code from}..{@code to} of one employee (a row of {@code employees}). */
    List<Day> days(String tenant, Map<String, Object> employee, LocalDate from, LocalDate to, Settings settings) {
        String id = str(employee, "id");
        var plans = plans(tenant, List.of(id), from, to).get(id);
        var leave =
                leaves(tenant, List.of(id), from, to, settings.leaveWeekdays()).getOrDefault(id, Map.of());
        var now = Instant.now();
        var entriesByDay = new HashMap<LocalDate, List<Map<String, Object>>>();
        for (var e : effectiveEntries(tenant, id, from, to))
            entriesByDay
                    .computeIfAbsent(LocalDate.parse(str(e, "work_date")), k -> new ArrayList<>())
                    .add(e);
        // Time logs from the first clock-in to the last possible clock-out (entries last at most 24 hours).
        var logs = new ArrayList<Map<String, Object>>();
        String user = (String) employee.get("user_id");
        if (user != null)
            logs.addAll(s.list(
                    """
                    SELECT l.machine_id,l.started_at,COALESCE(l.ended_at, now()) AS ended_at
                    FROM mo_operation_time_logs l
                    WHERE l.tenant_id=? AND l.user_id=? AND l.started_at < ? AND COALESCE(l.ended_at, now()) > ?""",
                    tenant,
                    user,
                    OffsetDateTime.ofInstant(
                            to.plusDays(2).atStartOfDay(WorkforceCalc.ZONE).toInstant(), WorkforceCalc.ZONE),
                    OffsetDateTime.ofInstant(
                            from.atStartOfDay(WorkforceCalc.ZONE).toInstant(), WorkforceCalc.ZONE)));
        var out = new ArrayList<Day>();
        for (var d = from; !d.isAfter(to); d = d.plusDays(1)) {
            var entries = entriesByDay.getOrDefault(d, List.of());
            var spans = new ArrayList<Span>();
            long attended = 0;
            boolean open = false;
            for (var e : entries) {
                var in = instant(e.get("clock_in"));
                var outAt = e.get("clock_out") == null ? now : instant(e.get("clock_out"));
                open |= e.get("clock_out") == null;
                if (!outAt.isAfter(in)) continue;
                var span = new Span(in, outAt);
                spans.add(span);
                attended += Math.max(0, span.seconds() - ((Number) e.get("break_minutes")).longValue() * 60);
            }
            long productive = 0;
            var byMachine = new LinkedHashMap<String, Long>();
            if (!spans.isEmpty() && !logs.isEmpty()) {
                var all = new ArrayList<Span>();
                var perMachine = new LinkedHashMap<String, List<Span>>();
                for (var l : logs) {
                    var span = new Span(instant(l.get("started_at")), instant(l.get("ended_at")));
                    all.add(span);
                    perMachine
                            .computeIfAbsent(str(l, "machine_id"), k -> new ArrayList<>())
                            .add(span);
                }
                productive = Math.min(attended, WorkforceCalc.overlap(all, spans));
                for (var m : perMachine.entrySet()) {
                    long seconds = Math.min(productive, WorkforceCalc.overlap(m.getValue(), spans));
                    if (seconds > 0) byMachine.put(m.getKey(), seconds);
                }
            }
            var dayLeave = leave.getOrDefault(d, List.of());
            var fraction = dayLeave.stream()
                    .filter(l -> "APPROVED".equals(l.status()))
                    .map(Leave::fraction)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .min(BigDecimal.ONE);
            out.add(new Day(
                    d,
                    plans.get(d),
                    dayLeave,
                    fraction,
                    entries,
                    attended,
                    productive,
                    byMachine,
                    open,
                    WorkforceCalc.dailyOvertime(attended, settings.dailyOvertimeMinutes())));
        }
        return out;
    }

    /** The ISO week starting Monday {@code monday} of one employee. */
    Week week(String tenant, Map<String, Object> employee, LocalDate monday, Settings settings) {
        return week(monday, days(tenant, employee, monday, monday.plusDays(6), settings), settings);
    }

    static Week week(LocalDate monday, List<Day> days, Settings settings) {
        long rostered = 0, attended = 0, productive = 0, daily = 0;
        var leave = BigDecimal.ZERO;
        boolean open = false;
        for (var d : days) {
            rostered += d.plan().rosteredSeconds();
            attended += d.attended();
            productive += d.productive();
            daily += d.dailyOvertime();
            leave = leave.add(d.leaveFraction());
            open |= d.open();
        }
        long weekly = WorkforceCalc.weeklyOvertime(attended, daily, settings.weeklyOvertimeMinutes());
        return new Week(monday, days, rostered, attended, productive, daily, weekly, leave, open);
    }

    /**
     * Effective attendance entries of an employee whose work date is {@code from}..{@code to}: not replaced by a later
     * correction and not a void.
     */
    List<Map<String, Object>> effectiveEntries(String tenant, String employee, LocalDate from, LocalDate to) {
        return s.list("""
                SELECT e.id,e.work_date::text AS work_date,e.clock_in,e.clock_out,e.break_minutes,e.source,e.corrects_id,
                       e.note,u.name AS created_by_name
                FROM attendance_entries e JOIN users u ON u.id=e.created_by
                WHERE e.tenant_id=? AND e.employee_id=? AND e.work_date BETWEEN ?::date AND ?::date AND NOT e.voided
                  AND NOT EXISTS (SELECT 1 FROM attendance_entries c WHERE c.tenant_id=e.tenant_id AND c.corrects_id=e.id)
                ORDER BY e.clock_in,e.id""", tenant, employee, from.toString(), to.toString());
    }

    // ------------------------------------------------------------------ JSON

    static Map<String, Object> json(Day d) {
        var out = new LinkedHashMap<String, Object>();
        out.put("date", d.date().toString());
        out.putAll(plan(d.plan()));
        out.put("rostered_minutes", WorkforceCalc.minutes(d.plan().rosteredSeconds()));
        out.put("leave_fraction", d.leaveFraction());
        out.put(
                "leave",
                d.leave().stream()
                        .map(l -> {
                            var m = new LinkedHashMap<String, Object>();
                            m.put("request_id", l.requestId());
                            m.put("type", l.typeCode());
                            m.put("type_name", l.typeName());
                            m.put("status", l.status());
                            m.put("fraction", l.fraction());
                            return m;
                        })
                        .toList());
        out.put("attended_minutes", WorkforceCalc.minutes(d.attended()));
        out.put("productive_minutes", WorkforceCalc.minutes(d.productive()));
        out.put("idle_minutes", WorkforceCalc.minutes(d.idle()));
        out.put("overtime_minutes", WorkforceCalc.minutes(d.dailyOvertime()));
        out.put("open", d.open());
        out.put("entries", d.entries());
        return out;
    }

    static Map<String, Object> plan(DayPlan p) {
        var out = new LinkedHashMap<String, Object>();
        out.put("kind", p.kind());
        out.put("pattern_id", p.patternId());
        out.put("pattern_code", p.patternCode());
        out.put("machine_id", p.machineId());
        out.put("machine_code", p.machineCode());
        out.put("start", p.shift() == null ? null : p.shift().start().toString());
        out.put("end", p.shift() == null ? null : p.shift().end().toString());
        out.put("note", p.note());
        out.put("exception", p.exception());
        return out;
    }

    static Map<String, Object> totals(Week w) {
        var out = new LinkedHashMap<String, Object>();
        out.put("rostered_minutes", WorkforceCalc.minutes(w.rostered()));
        out.put("attended_minutes", WorkforceCalc.minutes(w.attended()));
        out.put("productive_minutes", WorkforceCalc.minutes(w.productive()));
        out.put("idle_minutes", WorkforceCalc.minutes(Math.max(0, w.attended() - w.productive())));
        out.put("daily_overtime_minutes", WorkforceCalc.minutes(w.dailyOvertime()));
        out.put("weekly_overtime_minutes", WorkforceCalc.minutes(w.weeklyOvertime()));
        out.put("overtime_minutes", WorkforceCalc.minutes(w.overtime()));
        out.put("normal_minutes", WorkforceCalc.minutes(w.normal()));
        out.put("leave_days", w.leaveDays());
        out.put("open", w.open());
        return out;
    }

    // ------------------------------------------------------------------ helpers

    static SqlArrayValue array(Collection<String> values) {
        return new SqlArrayValue("text", values.toArray(String[]::new));
    }

    static Instant instant(Object value) {
        if (value instanceof java.sql.Timestamp t) return t.toInstant();
        if (value instanceof OffsetDateTime t) return t.toInstant();
        if (value instanceof Instant t) return t;
        return OffsetDateTime.parse(value.toString()).toInstant();
    }

    static Set<String> ids(List<Map<String, Object>> rows, String key) {
        var out = new java.util.LinkedHashSet<String>();
        for (var r : rows) out.add(str(r, key));
        return out;
    }
}
