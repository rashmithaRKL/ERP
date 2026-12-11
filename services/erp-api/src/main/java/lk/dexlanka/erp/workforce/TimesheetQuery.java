package lk.dexlanka.erp.workforce;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.io.PrintWriter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V82 timesheets, the labour cost report and payroll preparation, computed by {@link Timesheets}. Nothing here posts
 * to the ledger: actual costing and the V81 standards are unchanged.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class TimesheetQuery {
    /** Longest labour cost range (weeks) and payroll period (days). */
    static final int MAX_WEEKS = 13;

    static final int MAX_PERIOD_DAYS = 62;

    private final Store s;
    private final WorkforceRules rules;
    private final Timesheets timesheets;

    TimesheetQuery(Store s, WorkforceRules rules, Timesheets timesheets) {
        this.s = s;
        this.rules = rules;
        this.timesheets = timesheets;
    }

    /** One employee's week: each day's roster, leave, attendance, productive and overtime time, totals and approval. */
    public Map<String, Object> timesheet(Actor a, String employeeId, String week) {
        var e = rules.employee(a, employeeId);
        WorkforceRules.selfOrSupervisor(a, e);
        var monday = WorkforceRules.monday(week);
        var settings = timesheets.settings(a.tenant());
        var w = timesheets.week(a.tenant(), e, monday, settings);
        var out = new LinkedHashMap<String, Object>();
        out.put("employee", WorkforceQuery.visible(a, e));
        out.put("week_start", monday.toString());
        out.put("days", w.days().stream().map(Timesheets::json).toList());
        out.put("totals", Timesheets.totals(w));
        out.put("timesheet", record(a, str(e, "id"), monday));
        out.put(
                "settings",
                Map.of(
                        "dailyOvertimeMinutes", settings.dailyOvertimeMinutes(),
                        "weeklyOvertimeMinutes", settings.weeklyOvertimeMinutes()));
        out.put("can_approve", WorkforceRules.supervisor(a) && !WorkforceRules.self(a, e));
        return out;
    }

    private Map<String, Object> record(Actor a, String employee, LocalDate monday) {
        var rows = s.list("""
                SELECT t.id,t.status,t.submitted_at,su.name AS submitted_by_name,t.decided_at,du.name AS decided_by_name,
                       t.decision_note,t.attended_minutes,t.overtime_minutes
                FROM timesheets t JOIN users su ON su.id=t.submitted_by LEFT JOIN users du ON du.id=t.decided_by
                WHERE t.tenant_id=? AND t.employee_id=? AND t.week_start=?::date""", a.tenant(), employee, monday.toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /**
     * The week's timesheets of current employees (supervisors), by name: totals and approval status. {@code status}:
     * SUBMITTED, APPROVED, RETURNED, NONE (not submitted) or all.
     */
    public Map<String, Object> timesheets(Actor a, String week, String status, int limit, String before) {
        a.allow(WorkforceRules.SUPERVISORS);
        WorkforceQuery.limit(limit);
        var monday = WorkforceRules.monday(week);
        String st = WorkforceRules.status(status, List.of("SUBMITTED", "APPROVED", "RETURNED", "NONE"));
        var rows = s.list(
                """
                SELECT e.id,e.number,e.name,e.department,e.user_id,e.status AS employee_status,t.id AS timesheet_id,
                       t.status,t.submitted_at,t.decided_at,t.decision_note
                FROM employees e
                LEFT JOIN timesheets t ON t.tenant_id=e.tenant_id AND t.employee_id=e.id AND t.week_start=?::date
                WHERE e.tenant_id=? AND e.hire_date<=?::date AND (e.end_date IS NULL OR e.end_date>=?::date)
                  AND (?::text IS NULL OR (?::text='NONE' AND t.id IS NULL) OR t.status=?)
                  AND (?::text IS NULL OR (lower(e.name),e.id) > (SELECT lower(c.name),c.id FROM employees c WHERE c.tenant_id=e.tenant_id AND c.id=?))
                ORDER BY lower(e.name),e.id LIMIT ?""",
                monday.toString(),
                a.tenant(),
                monday.plusDays(6).toString(),
                monday.toString(),
                st,
                st,
                st,
                WorkforceQuery.blank(before),
                WorkforceQuery.blank(before),
                limit + 1);
        var out = WorkforceQuery.page(rows, limit);
        var settings = timesheets.settings(a.tenant());
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) out.get("items");
        for (var row : items) {
            var w = timesheets.week(a.tenant(), row, monday, settings);
            row.putAll(Timesheets.totals(w));
            row.put("can_approve", "SUBMITTED".equals(row.get("status")) && !a.id().equals(row.get("user_id")));
            row.remove("user_id");
        }
        out.put("week_start", monday.toString());
        out.put("counts", s.one("""
                SELECT COUNT(*) FILTER (WHERE status='SUBMITTED') AS submitted,
                       COUNT(*) FILTER (WHERE status='APPROVED') AS approved,
                       COUNT(*) FILTER (WHERE status='RETURNED') AS returned
                FROM timesheets WHERE tenant_id=? AND week_start=?::date""", a.tenant(), monday.toString()));
        return out;
    }

    /** Submitted timesheets of any week awaiting approval (supervisors), oldest week first. */
    public Map<String, Object> awaiting(Actor a, int limit) {
        a.allow(WorkforceRules.SUPERVISORS);
        WorkforceQuery.limit(limit);
        return Map.of("items", s.list("""
                SELECT t.id,t.employee_id,e.number,e.name,e.department,t.week_start::text AS week_start,t.attended_minutes,
                       t.overtime_minutes,t.submitted_at,su.name AS submitted_by_name,
                       (e.user_id IS DISTINCT FROM ?) AS can_approve
                FROM timesheets t JOIN employees e ON e.tenant_id=t.tenant_id AND e.id=t.employee_id
                JOIN users su ON su.id=t.submitted_by
                WHERE t.tenant_id=? AND t.status='SUBMITTED' ORDER BY t.week_start,lower(e.name) LIMIT ?""", a.id(), a.tenant(), limit));
    }

    // ------------------------------------------------------------------ rates

    /** Rates of the tenant, newest effective date first, grouped by employee and by grade. */
    private record Rates(Map<String, List<Object[]>> employees, Map<String, List<Object[]>> grades) {
        BigDecimal on(Map<String, Object> employee, LocalDate date) {
            var rate = find(employees.get(str(employee, "id")), date);
            if (rate == null && employee.get("grade") != null) rate = find(grades.get(str(employee, "grade")), date);
            return rate;
        }

        private static BigDecimal find(List<Object[]> rates, LocalDate date) {
            if (rates == null) return null;
            for (var r : rates) if (!((LocalDate) r[0]).isAfter(date)) return (BigDecimal) r[1];
            return null;
        }
    }

    private Rates rates(String tenant) {
        var employees = new HashMap<String, List<Object[]>>();
        var grades = new HashMap<String, List<Object[]>>();
        for (var r : s.list(
                "SELECT employee_id,grade,effective_from::text AS effective_from,hourly_rate FROM labour_rates WHERE tenant_id=? ORDER BY effective_from DESC",
                tenant)) {
            var entry = new Object[] {LocalDate.parse(str(r, "effective_from")), Store.dec(r.get("hourly_rate"))};
            if (r.get("employee_id") != null)
                employees
                        .computeIfAbsent(str(r, "employee_id"), k -> new ArrayList<>())
                        .add(entry);
            else grades.computeIfAbsent(str(r, "grade"), k -> new ArrayList<>()).add(entry);
        }
        return new Rates(employees, grades);
    }

    /** Employees employed at any time {@code from}..{@code to}. */
    private List<Map<String, Object>> employed(String tenant, LocalDate from, LocalDate to) {
        return s.list("""
                SELECT id,number,name,department,grade,user_id,employment_type FROM employees
                WHERE tenant_id=? AND hire_date<=?::date AND (end_date IS NULL OR end_date>=?::date)
                ORDER BY lower(name),id""", tenant, to.toString(), from.toString());
    }

    // ------------------------------------------------------------------ labour cost

    /**
     * Labour cost by work center and ISO week (ADMIN, FINANCE): attended hours (on the work center the employee was
     * rostered on that day; "not rostered" otherwise) and productive hours (on the work center of the operation time
     * logs) × the employee's hourly rate on that day (employee rate, else grade rate). Hours without a rate are counted
     * separately and cost nothing. Read model only: actual costing and the V81 standards are unchanged.
     */
    public Map<String, Object> labourCost(Actor a, String from, String to) {
        a.allow(WorkforceRules.RATES);
        var first = WorkforceCalc.monday(WorkforceRules.date(from));
        var last = WorkforceCalc.monday(WorkforceRules.date(to)).plusDays(6);
        require(!last.isBefore(first), "The end of the range must not be before its start");
        require(ChronoUnit.DAYS.between(first, last) < MAX_WEEKS * 7, "Choose at most " + MAX_WEEKS + " weeks");
        var settings = timesheets.settings(a.tenant());
        var rates = rates(a.tenant());
        var machines = new HashMap<String, Map<String, Object>>();
        for (var m : s.list("SELECT id,code,name FROM machines WHERE tenant_id=?", a.tenant()))
            machines.put(str(m, "id"), m);
        // (week, machine or "") -> [attended s, attended cost, productive s, productive cost, unrated attended s]
        var cells = new TreeMap<String, Object[]>();
        long unratedAttended = 0;
        for (var e : employed(a.tenant(), first, last)) {
            for (var d : timesheets.days(a.tenant(), e, first, last, settings)) {
                if (d.attended() == 0) continue;
                var rate = rates.on(e, d.date());
                String week = WorkforceCalc.monday(d.date()).toString();
                String machine = d.plan().machineId() == null ? "" : d.plan().machineId();
                var cell = cell(cells, week, machine);
                cell[0] = (long) cell[0] + d.attended();
                if (rate == null) {
                    cell[4] = (long) cell[4] + d.attended();
                    unratedAttended += d.attended();
                } else cell[1] = ((BigDecimal) cell[1]).add(cost(d.attended(), rate));
                for (var p : d.productiveByMachine().entrySet()) {
                    var pc = cell(cells, week, p.getKey());
                    pc[2] = (long) pc[2] + p.getValue();
                    if (rate != null) pc[3] = ((BigDecimal) pc[3]).add(cost(p.getValue(), rate));
                }
            }
        }
        var rows = new ArrayList<Map<String, Object>>();
        var totals = new long[3];
        var totalCost = new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO};
        for (var c : cells.entrySet()) {
            var key = c.getKey().split("\\|", -1);
            var v = c.getValue();
            var m = machines.get(key[1]);
            var row = new LinkedHashMap<String, Object>();
            row.put("id", c.getKey());
            row.put("week_start", key[0]);
            row.put("machine_id", key[1].isEmpty() ? null : key[1]);
            row.put("machine_code", m == null ? null : m.get("code"));
            row.put("machine_name", m == null ? "Not rostered to a work center" : m.get("name"));
            row.put("attended_hours", WorkforceCalc.hours((long) v[0]));
            row.put("attended_cost", money((BigDecimal) v[1]));
            row.put("productive_hours", WorkforceCalc.hours((long) v[2]));
            row.put("productive_cost", money((BigDecimal) v[3]));
            row.put("unrated_hours", WorkforceCalc.hours((long) v[4]));
            rows.add(row);
            totals[0] += (long) v[0];
            totals[1] += (long) v[2];
            totalCost[0] = totalCost[0].add((BigDecimal) v[1]);
            totalCost[1] = totalCost[1].add((BigDecimal) v[3]);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("from", first.toString());
        out.put("to", last.toString());
        out.put("items", rows);
        out.put(
                "totals",
                Map.of(
                        "attended_hours", WorkforceCalc.hours(totals[0]),
                        "attended_cost", money(totalCost[0]),
                        "productive_hours", WorkforceCalc.hours(totals[1]),
                        "productive_cost", money(totalCost[1]),
                        "idle_cost", money(totalCost[0].subtract(totalCost[1]).max(BigDecimal.ZERO)),
                        "unrated_hours", WorkforceCalc.hours(unratedAttended)));
        return out;
    }

    private static Object[] cell(Map<String, Object[]> cells, String week, String machine) {
        return cells.computeIfAbsent(
                week + "|" + machine, k -> new Object[] {0L, BigDecimal.ZERO, 0L, BigDecimal.ZERO, 0L});
    }

    private static BigDecimal cost(long seconds, BigDecimal rate) {
        return rate.multiply(BigDecimal.valueOf(seconds)).divide(BigDecimal.valueOf(3600), 6, RoundingMode.HALF_UP);
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ payroll preparation

    /**
     * Payroll preparation for a pay period (ADMIN, HR, FINANCE; at most {@value #MAX_PERIOD_DAYS} days): per employee the
     * normal and overtime hours, approved leave days by type and absences (rostered past days without attendance or
     * leave). Daily overtime counts on the day; a week's weekly overtime counts in the period containing its Sunday.
     * Preparation data only: no statutory deductions are calculated.
     */
    public Map<String, Object> payroll(Actor a, String from, String to) {
        a.allow(WorkforceRules.PAYROLL);
        var first = WorkforceRules.date(from);
        var last = WorkforceRules.date(to);
        require(!last.isBefore(first), "The period cannot end before it starts");
        require(
                ChronoUnit.DAYS.between(first, last) < MAX_PERIOD_DAYS,
                "Choose a pay period of at most " + MAX_PERIOD_DAYS + " days");
        var settings = timesheets.settings(a.tenant());
        var types = s.list("SELECT id,code,name,paid FROM leave_types WHERE tenant_id=? ORDER BY code", a.tenant());
        var today = Store.today();
        var weekFrom = WorkforceCalc.monday(first);
        var weekTo = WorkforceCalc.monday(last).plusDays(6);
        var rows = new ArrayList<Map<String, Object>>();
        long[] sum = new long[3];
        var leaveTotals = new LinkedHashMap<String, BigDecimal>();
        var absenceTotal = BigDecimal.ZERO;
        for (var e : employed(a.tenant(), first, last)) {
            var days = timesheets.days(a.tenant(), e, weekFrom, weekTo, settings);
            long attended = 0, overtime = 0, rostered = 0;
            var leave = new LinkedHashMap<String, BigDecimal>();
            for (var t : types) leave.put(str(t, "code"), BigDecimal.ZERO);
            var absence = BigDecimal.ZERO;
            for (int i = 0; i < days.size(); i += 7) {
                var week = Timesheets.week(days.get(i).date(), days.subList(i, i + 7), settings);
                var sunday = week.start().plusDays(6);
                if (!sunday.isBefore(first) && !sunday.isAfter(last)) overtime += week.weeklyOvertime();
                for (var d : week.days()) {
                    if (d.date().isBefore(first) || d.date().isAfter(last)) continue;
                    attended += d.attended();
                    overtime += d.dailyOvertime();
                    rostered += d.plan().rosteredSeconds();
                    for (var l : d.leave())
                        if ("APPROVED".equals(l.status())) leave.merge(l.typeCode(), l.fraction(), BigDecimal::add);
                    if (d.plan().rosteredSeconds() > 0 && d.date().isBefore(today) && d.attended() == 0 && !d.open())
                        absence = absence.add(
                                BigDecimal.ONE.subtract(d.leaveFraction()).max(BigDecimal.ZERO));
                }
            }
            if (attended == 0 && rostered == 0 && leave.values().stream().allMatch(v -> v.signum() == 0)) continue;
            var approved = s.one(
                    """
                    SELECT COUNT(*) FILTER (WHERE status='APPROVED') AS approved, COUNT(*) AS submitted
                    FROM timesheets WHERE tenant_id=? AND employee_id=? AND week_start BETWEEN ?::date AND ?::date""",
                    a.tenant(),
                    str(e, "id"),
                    weekFrom.toString(),
                    WorkforceCalc.monday(last).toString());
            var row = new LinkedHashMap<String, Object>();
            row.put("id", e.get("id"));
            row.put("number", e.get("number"));
            row.put("name", e.get("name"));
            row.put("department", e.get("department"));
            row.put("grade", e.get("grade"));
            row.put("rostered_hours", WorkforceCalc.hours(rostered));
            row.put("attended_hours", WorkforceCalc.hours(attended));
            row.put("normal_hours", WorkforceCalc.hours(Math.max(0, attended - overtime)));
            row.put("overtime_hours", WorkforceCalc.hours(overtime));
            row.put("leave_days", leave);
            row.put("absence_days", absence);
            row.put("weeks", ChronoUnit.WEEKS.between(weekFrom, weekTo.plusDays(1)));
            row.put("approved_weeks", approved.get("approved"));
            rows.add(row);
            sum[0] += attended;
            sum[1] += overtime;
            sum[2] += rostered;
            leave.forEach((k, v) -> leaveTotals.merge(k, v, BigDecimal::add));
            absenceTotal = absenceTotal.add(absence);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("from", first.toString());
        out.put("to", last.toString());
        out.put("label", LABEL);
        out.put("leave_types", types);
        out.put("items", rows);
        out.put(
                "totals",
                Map.of(
                        "attended_hours", WorkforceCalc.hours(sum[0]),
                        "normal_hours", WorkforceCalc.hours(Math.max(0, sum[0] - sum[1])),
                        "overtime_hours", WorkforceCalc.hours(sum[1]),
                        "rostered_hours", WorkforceCalc.hours(sum[2]),
                        "leave_days", leaveTotals,
                        "absence_days", absenceTotal));
        return out;
    }

    static final String LABEL = "Payroll preparation data — no statutory deductions calculated";

    /** The payroll preparation CSV of a {@link #payroll} result (the caller audits the download). */
    @SuppressWarnings("unchecked")
    static void payrollCsv(Map<String, Object> data, PrintWriter out) {
        var types = (List<Map<String, Object>>) data.get("leave_types");
        out.println("# " + LABEL + ". Period " + data.get("from") + " to " + data.get("to") + ".");
        var header = new ArrayList<>(List.of(
                "employee_number",
                "employee_name",
                "department",
                "grade",
                "normal_hours",
                "overtime_hours",
                "rostered_hours",
                "attended_hours"));
        for (var t : types) header.add("leave_" + str(t, "code").toLowerCase() + "_days");
        header.add("absence_days");
        header.add("approved_weeks");
        header.add("weeks");
        out.println(String.join(",", header));
        for (var r : (List<Map<String, Object>>) data.get("items")) {
            var cells = new ArrayList<String>();
            cells.add(cell(r.get("number")));
            cells.add(cell(r.get("name")));
            cells.add(cell(r.get("department")));
            cells.add(cell(r.get("grade")));
            cells.add(plain(r.get("normal_hours")));
            cells.add(plain(r.get("overtime_hours")));
            cells.add(plain(r.get("rostered_hours")));
            cells.add(plain(r.get("attended_hours")));
            var leave = (Map<String, BigDecimal>) r.get("leave_days");
            for (var t : types) cells.add(plain(leave.getOrDefault(str(t, "code"), BigDecimal.ZERO)));
            cells.add(plain(r.get("absence_days")));
            cells.add(String.valueOf(r.get("approved_weeks")));
            cells.add(String.valueOf(r.get("weeks")));
            out.println(String.join(",", cells));
        }
        out.flush();
    }

    /** CSV text cell: quoted, with formula-like leading characters neutralized. */
    static String cell(Object value) {
        String raw = value == null ? "" : value.toString();
        if (!raw.isEmpty() && "=+-@\t\r".indexOf(raw.charAt(0)) >= 0) raw = "'" + raw;
        return "\"" + raw.replace("\"", "\"\"") + "\"";
    }

    private static String plain(Object value) {
        return value == null
                ? "0"
                : new BigDecimal(value.toString()).stripTrailingZeros().toPlainString();
    }
}
