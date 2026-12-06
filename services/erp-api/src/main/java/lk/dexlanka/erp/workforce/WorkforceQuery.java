package lk.dexlanka.erp.workforce;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V52 read model: the employee directory (personal fields for ADMIN/HR and the employee only), rosters with gaps,
 * attendance, leave, balances, labour rates, settings and the signed-in employee's own view. Lists are keyset-paged.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class WorkforceQuery {
    /** Fields everyone sees: name, department, skills and availability. */
    static final List<String> PUBLIC = List.of("id", "name", "department", "status");

    private final Store s;
    private final WorkforceRules rules;
    private final Timesheets timesheets;
    private final LeaveService leave;

    WorkforceQuery(Store s, WorkforceRules rules, Timesheets timesheets, LeaveService leave) {
        this.s = s;
        this.rules = rules;
        this.timesheets = timesheets;
        this.leave = leave;
    }

    static void limit(int limit) {
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
    }

    static Map<String, Object> page(List<Map<String, Object>> rows, int limit) {
        boolean more = rows.size() > limit;
        var items = more ? new ArrayList<>(rows.subList(0, limit)) : rows;
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? str(items.getLast(), "id") : "");
        return out;
    }

    // ------------------------------------------------------------------ employees

    private static final String EMPLOYEE = """
            SELECT e.id,e.number,e.name,e.department,e.position,e.employment_type,e.grade,e.hire_date::text AS hire_date,
                   e.end_date::text AS end_date,e.status,e.phone,e.user_id,u.email AS user_email,u.name AS user_name,
                   u.role AS user_role,e.created_at,e.updated_at
            FROM employees e LEFT JOIN users u ON u.tenant_id=e.tenant_id AND u.id=e.user_id""";

    /** The employee directory, by name. {@code status}: ACTIVE, ON_LEAVE, LEFT, current (not LEFT, default) or all. */
    public Map<String, Object> employees(
            Actor a, String q, String status, String department, int limit, String before) {
        limit(limit);
        String filter = status == null || status.isBlank() ? "current" : status;
        require(List.of("current", "all", "ACTIVE", "ON_LEAVE", "LEFT").contains(filter), "Unknown status filter");
        String like = q == null || q.isBlank() ? null : "%" + q.strip().toLowerCase() + "%";
        boolean hr = WorkforceRules.hr(a);
        var rows = s.list(
                EMPLOYEE + """
                 WHERE e.tenant_id=?
                  AND (?::text='all' OR (?::text='current' AND e.status<>'LEFT') OR e.status=?)
                  AND (?::text IS NULL OR lower(e.name) LIKE ? OR lower(e.department) LIKE ?
                       OR (? AND (lower(e.number) LIKE ? OR lower(e.position) LIKE ?)))
                  AND (?::text IS NULL OR e.department=?)
                  AND (?::text IS NULL OR (lower(e.name),e.id) > (SELECT lower(c.name),c.id FROM employees c WHERE c.tenant_id=e.tenant_id AND c.id=?))
                ORDER BY lower(e.name),e.id LIMIT ?""",
                a.tenant(),
                filter,
                filter,
                filter,
                like,
                like,
                like,
                hr,
                like,
                like,
                blank(department),
                blank(department),
                blank(before),
                blank(before),
                limit + 1);
        var out = page(rows, limit);
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) out.get("items");
        decorate(a, items);
        out.put("items", items.stream().map(e -> visible(a, e)).toList());
        out.put(
                "departments",
                s
                        .list(
                                "SELECT DISTINCT department FROM employees WHERE tenant_id=? ORDER BY department",
                                a.tenant())
                        .stream()
                        .map(r -> r.get("department"))
                        .toList());
        out.put(
                "total",
                s.one("SELECT COUNT(*) AS n FROM employees WHERE tenant_id=? AND status<>'LEFT'", a.tenant())
                        .get("n"));
        out.put("personal", hr);
        return out;
    }

    /** One employee: the directory fields, or the full record for ADMIN/HR and the employee, with leave balances. */
    public Map<String, Object> employee(Actor a, String id) {
        var e = s.one(EMPLOYEE + " WHERE e.tenant_id=? AND e.id=?", a.tenant(), id);
        decorate(a, List.of(e));
        boolean full = WorkforceRules.hr(a) || WorkforceRules.self(a, e);
        var out = new LinkedHashMap<String, Object>(visible(a, e));
        if (full || WorkforceRules.supervisor(a))
            out.put("balances", balances(a.tenant(), id, Store.today().getYear()));
        return out;
    }

    /** Adds {@code skills} and today's availability ({@code today}: roster kind, shift and approved leave). */
    private void decorate(Actor a, List<Map<String, Object>> employees) {
        if (employees.isEmpty()) return;
        var ids = Timesheets.ids(employees, "id");
        var skills = new HashMap<String, List<Map<String, Object>>>();
        for (var r : s.list(
                """
                SELECT x.employee_id,k.id AS skill_id,k.code,k.name,MAX(x.level) AS level,bool_or(x.own) AS own
                FROM (SELECT es.employee_id,es.skill_id,es.level,true AS own FROM employee_skills es
                      WHERE es.tenant_id=? AND es.employee_id = ANY(?::text[])
                      UNION ALL
                      SELECT e.id,us.skill_id,us.level,false FROM user_skills us
                      JOIN employees e ON e.tenant_id=us.tenant_id AND e.user_id=us.user_id
                      WHERE us.tenant_id=? AND e.id = ANY(?::text[])
                        AND (us.certified_until IS NULL OR us.certified_until>=?::date)) x
                JOIN skills k ON k.tenant_id=? AND k.id=x.skill_id
                GROUP BY x.employee_id,k.id,k.code,k.name ORDER BY k.code""",
                a.tenant(),
                Timesheets.array(ids),
                a.tenant(),
                Timesheets.array(ids),
                Store.today().toString(),
                a.tenant())) {
            var skill = new LinkedHashMap<String, Object>();
            skill.put("skill_id", r.get("skill_id"));
            skill.put("code", r.get("code"));
            skill.put("name", r.get("name"));
            skill.put("level", r.get("level"));
            skill.put("own", r.get("own"));
            skills.computeIfAbsent(str(r, "employee_id"), k -> new ArrayList<>())
                    .add(skill);
        }
        var today = Store.today();
        var settings = timesheets.settings(a.tenant());
        var plans = timesheets.plans(a.tenant(), ids, today, today);
        var leaves = timesheets.leaves(a.tenant(), ids, today, today, settings.leaveWeekdays());
        for (var e : employees) {
            String id = str(e, "id");
            e.put("skills", skills.getOrDefault(id, List.of()));
            var plan = Timesheets.plan(plans.get(id).get(today));
            var onLeave = leaves.getOrDefault(id, Map.of()).getOrDefault(today, List.of()).stream()
                    .filter(l -> "APPROVED".equals(l.status()))
                    .findFirst();
            plan.put("leave", onLeave.map(Timesheets.Leave::typeName).orElse(null));
            plan.put("leave_fraction", onLeave.map(Timesheets.Leave::fraction).orElse(BigDecimal.ZERO));
            e.put("today", plan);
        }
    }

    /** The row as the actor may see it: everything for ADMIN/HR and the employee, else the public fields. */
    static Map<String, Object> visible(Actor a, Map<String, Object> e) {
        boolean self = WorkforceRules.self(a, e);
        if (WorkforceRules.hr(a) || self) {
            var out = new LinkedHashMap<String, Object>(e);
            out.put("self", self);
            out.put("personal", true);
            return out;
        }
        var out = new LinkedHashMap<String, Object>();
        for (String k : PUBLIC) out.put(k, e.get(k));
        out.put("skills", e.get("skills"));
        out.put("today", e.get("today"));
        out.put("self", false);
        out.put("personal", false);
        return out;
    }

    /** Active users without an employee record, to link (ADMIN, HR). */
    public Map<String, Object> linkableUsers(Actor a) {
        a.allow(WorkforceRules.HR);
        return Map.of("items", s.list("""
                SELECT u.id,u.name,u.email,u.role FROM users u
                WHERE u.tenant_id=? AND u.active
                  AND NOT EXISTS (SELECT 1 FROM employees e WHERE e.tenant_id=u.tenant_id AND e.user_id=u.id)
                ORDER BY u.name LIMIT 500""", a.tenant()));
    }

    // ------------------------------------------------------------------ rosters

    /**
     * The roster of the week starting {@code week} (Monday): one row per employee with an assignment or a day exception
     * that week (optionally only those on {@code machineId}), each day's plan and approved/pending leave, plus the crew
     * gaps of the rostered work-center shifts.
     */
    public Map<String, Object> roster(Actor a, String week, String machineId) {
        var monday = WorkforceRules.monday(week);
        var sunday = monday.plusDays(6);
        var settings = timesheets.settings(a.tenant());
        String machine = blank(machineId);
        var employees = s.list(
                """
                SELECT e.id,e.name,e.department,e.status,e.user_id,r.id AS roster_id,r.machine_id,m.code AS machine_code,
                       r.calendar_id,c.code AS calendar_code,r.pattern_id,p.code AS pattern_code,r.weekdays
                FROM employees e
                LEFT JOIN roster_assignments r ON r.tenant_id=e.tenant_id AND r.employee_id=e.id AND r.week_start=?::date
                LEFT JOIN machines m ON m.tenant_id=r.tenant_id AND m.id=r.machine_id
                LEFT JOIN shift_calendars c ON c.tenant_id=r.tenant_id AND c.id=r.calendar_id
                LEFT JOIN shift_patterns p ON p.tenant_id=r.tenant_id AND p.id=r.pattern_id
                WHERE e.tenant_id=?
                  AND (r.id IS NOT NULL OR EXISTS (SELECT 1 FROM roster_exceptions x WHERE x.tenant_id=e.tenant_id
                       AND x.employee_id=e.id AND x.day BETWEEN ?::date AND ?::date))
                  AND (?::text IS NULL OR r.machine_id=? OR EXISTS (SELECT 1 FROM roster_exceptions x
                       WHERE x.tenant_id=e.tenant_id AND x.employee_id=e.id AND x.machine_id=? AND x.day BETWEEN ?::date AND ?::date))
                ORDER BY m.code NULLS LAST,p.code,lower(e.name),e.id LIMIT 500""",
                monday.toString(),
                a.tenant(),
                monday.toString(),
                sunday.toString(),
                machine,
                machine,
                machine,
                monday.toString(),
                sunday.toString());
        decorate(a, employees);
        var ids = Timesheets.ids(employees, "id");
        var plans = timesheets.plans(a.tenant(), ids, monday, sunday);
        var leaves = timesheets.leaves(a.tenant(), ids, monday, sunday, settings.leaveWeekdays());
        var rows = new ArrayList<Map<String, Object>>();
        for (var e : employees) {
            String id = str(e, "id");
            var row = new LinkedHashMap<String, Object>();
            row.put("employee_id", id);
            row.put("name", e.get("name"));
            row.put("department", e.get("department"));
            row.put("status", e.get("status"));
            row.put("skills", e.get("skills"));
            row.put("roster_id", e.get("roster_id"));
            row.put("machine_id", e.get("machine_id"));
            row.put("machine_code", e.get("machine_code"));
            row.put("calendar_code", e.get("calendar_code"));
            row.put("pattern_id", e.get("pattern_id"));
            row.put("pattern_code", e.get("pattern_code"));
            row.put(
                    "weekdays",
                    e.get("weekdays") == null
                            ? List.of()
                            : WorkforceCalc.weekdays(((Number) e.get("weekdays")).intValue()));
            var days = new ArrayList<Map<String, Object>>();
            for (var d = monday; !d.isAfter(sunday); d = d.plusDays(1)) {
                var day = Timesheets.plan(plans.get(id).get(d));
                day.put("date", d.toString());
                day.put(
                        "rostered_minutes",
                        WorkforceCalc.minutes(plans.get(id).get(d).rosteredSeconds()));
                day.put(
                        "leave",
                        leaves.getOrDefault(id, Map.of()).getOrDefault(d, List.of()).stream()
                                .map(l -> Map.of(
                                        "type", l.typeCode(),
                                        "type_name", l.typeName(),
                                        "status", l.status(),
                                        "fraction", l.fraction()))
                                .toList());
                days.add(day);
            }
            row.put("days", days);
            rows.add(row);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("week_start", monday.toString());
        var dates = new ArrayList<String>();
        for (var d = monday; !d.isAfter(sunday); d = d.plusDays(1)) dates.add(d.toString());
        out.put("days", dates);
        out.put("rows", rows);
        var gaps = gaps(a.tenant(), monday);
        out.put(
                "gaps",
                machine == null
                        ? gaps
                        : gaps.stream()
                                .filter(g -> machine.equals(g.get("machine_id")))
                                .toList());
        out.put("work_centers", workCenters(a.tenant()));
        // The shifts each calendar offers, for the roster forms.
        out.put(
                "calendars",
                s.list(
                        "SELECT id,code,name,plant_default FROM shift_calendars WHERE tenant_id=? ORDER BY code",
                        a.tenant()));
        out.put("shifts", s.list("""
                SELECT cp.calendar_id,p.id,p.code,p.name,p.start_time::text AS start_time,p.end_time::text AS end_time,p.weekdays
                FROM shift_calendar_patterns cp JOIN shift_patterns p ON p.tenant_id=cp.tenant_id AND p.id=cp.pattern_id
                WHERE cp.tenant_id=? ORDER BY cp.calendar_id,p.start_time""", a.tenant()));
        return out;
    }

    /** Work centers with the crew their current routings need (the largest crew of any operation on them). */
    List<Map<String, Object>> workCenters(String tenant) {
        return s.list("""
                SELECT m.id,m.code,m.name,COALESCE(cr.crew,0) AS required_crew,
                       COALESCE(w.calendar_id,(SELECT id FROM shift_calendars WHERE tenant_id=m.tenant_id AND plant_default)) AS calendar_id
                FROM machines m
                LEFT JOIN work_center_calendars w ON w.tenant_id=m.tenant_id AND w.machine_id=m.id
                LEFT JOIN (SELECT ro.machine_id,CEIL(MAX(ro.crew_size))::int AS crew
                           FROM routing_defaults d
                           JOIN routings r ON r.tenant_id=d.tenant_id AND r.id=d.routing_id AND r.status='APPROVED'
                           JOIN routing_operations ro ON ro.tenant_id=r.tenant_id AND ro.routing_id=r.id
                           WHERE d.tenant_id=? GROUP BY ro.machine_id) cr ON cr.machine_id=m.id
                WHERE m.tenant_id=? ORDER BY m.code""", tenant, tenant);
    }

    /**
     * Crew gaps of a week: for every work-center shift someone is rostered on that week (work center + pattern) whose
     * current routings define a crew, each date the shift runs on the work center's calendar (its weekdays, not a CLOSED
     * date) with fewer rostered employees present (not on a full day of approved leave) than the crew.
     */
    List<Map<String, Object>> gaps(String tenant, LocalDate monday) {
        var sunday = monday.plusDays(6);
        var combos = s.list("""
                SELECT DISTINCT r.machine_id,m.code AS machine_code,r.pattern_id,p.code AS pattern_code,p.weekdays,cr.crew,
                       COALESCE(w.calendar_id,(SELECT id FROM shift_calendars WHERE tenant_id=r.tenant_id AND plant_default)) AS calendar_id
                FROM roster_assignments r
                JOIN machines m ON m.tenant_id=r.tenant_id AND m.id=r.machine_id
                JOIN shift_patterns p ON p.tenant_id=r.tenant_id AND p.id=r.pattern_id
                LEFT JOIN work_center_calendars w ON w.tenant_id=r.tenant_id AND w.machine_id=r.machine_id
                JOIN (SELECT ro.machine_id,CEIL(MAX(ro.crew_size))::int AS crew
                      FROM routing_defaults d
                      JOIN routings rt ON rt.tenant_id=d.tenant_id AND rt.id=d.routing_id AND rt.status='APPROVED'
                      JOIN routing_operations ro ON ro.tenant_id=rt.tenant_id AND ro.routing_id=rt.id
                      WHERE d.tenant_id=? GROUP BY ro.machine_id) cr ON cr.machine_id=r.machine_id
                WHERE r.tenant_id=? AND r.week_start=?::date
                ORDER BY m.code,p.code""", tenant, tenant, monday.toString());
        if (combos.isEmpty()) return List.of();
        // Everyone who could be on those shifts that week: assignments of the week and day exceptions.
        var people = new LinkedHashSet<String>();
        for (var r : s.list(
                "SELECT employee_id FROM roster_assignments WHERE tenant_id=? AND week_start=?::date UNION SELECT employee_id FROM roster_exceptions WHERE tenant_id=? AND day BETWEEN ?::date AND ?::date",
                tenant,
                monday.toString(),
                tenant,
                monday.toString(),
                sunday.toString())) people.add(str(r, "employee_id"));
        var settings = timesheets.settings(tenant);
        var plans = timesheets.plans(tenant, people, monday, sunday);
        var leaves = timesheets.leaves(tenant, people, monday, sunday, settings.leaveWeekdays());
        var closed = new HashMap<String, Set<LocalDate>>();
        for (var c : s.list(
                "SELECT calendar_id,exception_date::text AS day FROM shift_calendar_exceptions WHERE tenant_id=? AND kind='CLOSED' AND exception_date BETWEEN ?::date AND ?::date",
                tenant,
                monday.toString(),
                sunday.toString()))
            closed.computeIfAbsent(str(c, "calendar_id"), k -> new java.util.HashSet<>())
                    .add(LocalDate.parse(str(c, "day")));
        var out = new ArrayList<Map<String, Object>>();
        for (var c : combos) {
            int crew = ((Number) c.get("crew")).intValue();
            int mask = ((Number) c.get("weekdays")).intValue();
            String calendar = (String) c.get("calendar_id");
            for (var d = monday; !d.isAfter(sunday); d = d.plusDays(1)) {
                if (!WorkforceCalc.on(mask, d)
                        || closed.getOrDefault(calendar, Set.of()).contains(d)) continue;
                int present = 0;
                var names = new ArrayList<String>();
                for (String e : people) {
                    var p = plans.get(e).get(d);
                    if (!"SHIFT".equals(p.kind())
                            || !str(c, "machine_id").equals(p.machineId())
                            || !str(c, "pattern_id").equals(p.patternId())) continue;
                    var fraction = leaves.getOrDefault(e, Map.of()).getOrDefault(d, List.of()).stream()
                            .filter(l -> "APPROVED".equals(l.status()))
                            .map(Timesheets.Leave::fraction)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
                    if (fraction.compareTo(BigDecimal.ONE) >= 0) continue;
                    present++;
                    names.add(e);
                }
                if (present >= crew) continue;
                var gap = new LinkedHashMap<String, Object>();
                gap.put("date", d.toString());
                gap.put("machine_id", c.get("machine_id"));
                gap.put("machine_code", c.get("machine_code"));
                gap.put("pattern_id", c.get("pattern_id"));
                gap.put("pattern_code", c.get("pattern_code"));
                gap.put("required", crew);
                gap.put("scheduled", present);
                gap.put("missing", crew - present);
                out.add(gap);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ attendance

    /**
     * Attendance entries newest first, corrections and voids included ({@code superseded} = replaced by a later
     * correction). Supervisors see everyone (optionally one employee); others only their own.
     */
    public Map<String, Object> attendance(
            Actor a, String employeeId, String from, String to, int limit, String before) {
        limit(limit);
        String employee = blank(employeeId);
        if (!WorkforceRules.supervisor(a)) {
            var own = rules.own(a).orElseThrow(() -> new AccessDeniedException("Your role cannot perform this action"));
            require(employee == null || employee.equals(own.get("id")), "You can only see your own attendance");
            employee = str(own, "id");
        }
        var rows = s.list(
                """
                SELECT a.id,a.employee_id,e.number,e.name,a.work_date::text AS work_date,a.clock_in,a.clock_out,
                       a.break_minutes,a.source,a.corrects_id,a.voided,a.note,a.created_at,u.name AS created_by_name,
                       EXISTS (SELECT 1 FROM attendance_entries c WHERE c.tenant_id=a.tenant_id AND c.corrects_id=a.id) AS superseded,
                       round((extract(epoch FROM (a.clock_out-a.clock_in))/60)::numeric - a.break_minutes, 2) AS attended_minutes,
                       t.status AS timesheet_status
                FROM attendance_entries a
                JOIN employees e ON e.tenant_id=a.tenant_id AND e.id=a.employee_id
                JOIN users u ON u.id=a.created_by
                LEFT JOIN timesheets t ON t.tenant_id=a.tenant_id AND t.employee_id=a.employee_id
                     AND t.week_start=a.work_date - (extract(isodow FROM a.work_date)::int - 1)
                WHERE a.tenant_id=? AND (?::text IS NULL OR a.employee_id=?)
                  AND (?::date IS NULL OR a.work_date>=?::date) AND (?::date IS NULL OR a.work_date<=?::date)
                  AND (?::text IS NULL OR (a.clock_in,a.id) < (SELECT c.clock_in,c.id FROM attendance_entries c WHERE c.tenant_id=a.tenant_id AND c.id=?))
                ORDER BY a.clock_in DESC,a.id DESC LIMIT ?""",
                a.tenant(),
                employee,
                employee,
                blank(from),
                blank(from),
                blank(to),
                blank(to),
                blank(before),
                blank(before),
                limit + 1);
        return page(rows, limit);
    }

    // ------------------------------------------------------------------ leave

    public Map<String, Object> leaveTypes(Actor a) {
        return Map.of("items", s.list("""
                SELECT id,code,name,yearly_days,paid,active FROM leave_types WHERE tenant_id=? ORDER BY active DESC,code""", a.tenant()));
    }

    /**
     * Leave requests, newest first. Supervisors see everyone's; others only their own. {@code can_decide}: the viewer may
     * approve or reject it (a supervisor who is neither the requester nor the employee).
     */
    public Map<String, Object> leaveRequests(Actor a, String status, String employeeId, int limit, String before) {
        limit(limit);
        String st = WorkforceRules.status(status, List.of("PENDING", "APPROVED", "REJECTED", "CANCELLED"));
        String employee = blank(employeeId);
        if (!WorkforceRules.supervisor(a)) {
            var own = rules.own(a).orElseThrow(() -> new AccessDeniedException("Your role cannot perform this action"));
            require(employee == null || employee.equals(own.get("id")), "You can only see your own leave");
            employee = str(own, "id");
        }
        boolean supervisor = WorkforceRules.supervisor(a);
        var rows = s.list(
                """
                SELECT r.id,r.number,r.employee_id,e.number AS employee_number,e.name,e.department,r.leave_type_id,
                       t.code AS type,t.name AS type_name,r.start_date::text AS start_date,r.end_date::text AS end_date,
                       r.start_half,r.end_half,r.days,r.reason,r.status,r.requested_at,ru.name AS requested_by_name,
                       r.decided_at,du.name AS decided_by_name,r.decision_note,r.cancelled_at,
                       (? AND r.status='PENDING' AND r.requested_by<>? AND e.user_id IS DISTINCT FROM ?) AS can_decide,
                       (r.status IN ('PENDING','APPROVED') AND (? OR r.requested_by=? OR e.user_id=?)) AS can_cancel
                FROM leave_requests r
                JOIN employees e ON e.tenant_id=r.tenant_id AND e.id=r.employee_id
                JOIN leave_types t ON t.tenant_id=r.tenant_id AND t.id=r.leave_type_id
                JOIN users ru ON ru.id=r.requested_by
                LEFT JOIN users du ON du.id=r.decided_by
                WHERE r.tenant_id=? AND (?::text IS NULL OR r.status=?) AND (?::text IS NULL OR r.employee_id=?)
                  AND (?::text IS NULL OR (r.requested_at,r.id) < (SELECT c.requested_at,c.id FROM leave_requests c WHERE c.tenant_id=r.tenant_id AND c.id=?))
                ORDER BY r.requested_at DESC,r.id DESC LIMIT ?""",
                supervisor,
                a.id(),
                a.id(),
                supervisor,
                a.id(),
                a.id(),
                a.tenant(),
                st,
                st,
                employee,
                employee,
                blank(before),
                blank(before),
                limit + 1);
        var out = page(rows, limit);
        out.put(
                "pending",
                s.one(
                                "SELECT COUNT(*) AS n FROM leave_requests WHERE tenant_id=? AND status='PENDING' AND (?::text IS NULL OR employee_id=?)",
                                a.tenant(),
                                employee,
                                employee)
                        .get("n"));
        return out;
    }

    /** Leave balances of an employee for a year (supervisors and the employee). */
    public Map<String, Object> balances(Actor a, String employeeId, int year) {
        require(year >= 2000 && year <= 2100, "Choose a year between 2000 and 2100");
        var e = rules.employee(a, employeeId);
        WorkforceRules.selfOrSupervisor(a, e);
        return Map.of("employee_id", employeeId, "year", year, "items", balances(a.tenant(), employeeId, year));
    }

    List<Map<String, Object>> balances(String tenant, String employee, int year) {
        var out = new ArrayList<Map<String, Object>>();
        for (var t :
                s.list("SELECT id,code,name,paid,active FROM leave_types WHERE tenant_id=? ORDER BY code", tenant)) {
            String type = str(t, "id");
            var allowance = leave.allowance(tenant, employee, type, year);
            var approved = leave.approvedDays(tenant, employee, type, year);
            var used = leave.used(tenant, employee, type, year, null);
            if (!Boolean.TRUE.equals(t.get("active")) && used.signum() == 0) continue;
            var row = new LinkedHashMap<String, Object>();
            row.put("leave_type_id", type);
            row.put("code", t.get("code"));
            row.put("name", t.get("name"));
            row.put("paid", t.get("paid"));
            row.put("allowance", allowance);
            row.put("approved", approved);
            row.put("pending", used.subtract(approved));
            row.put("remaining", allowance.subtract(used));
            out.add(row);
        }
        return out;
    }

    // ------------------------------------------------------------------ rates, settings

    /** Labour rates (ADMIN, FINANCE), newest first, with {@code current} = the rate in force today. */
    public Map<String, Object> rates(Actor a, String employeeId, int limit, String before) {
        a.allow(WorkforceRules.RATES);
        limit(limit);
        var rows = s.list(
                """
                SELECT r.id,r.employee_id,e.number AS employee_number,e.name AS employee_name,r.grade,r.hourly_rate,
                       r.effective_from::text AS effective_from,r.note,r.created_at,u.name AS created_by_name,
                       r.effective_from = (SELECT MAX(x.effective_from) FROM labour_rates x WHERE x.tenant_id=r.tenant_id
                           AND x.employee_id IS NOT DISTINCT FROM r.employee_id AND x.grade IS NOT DISTINCT FROM r.grade
                           AND x.effective_from<=?::date) AS current
                FROM labour_rates r
                LEFT JOIN employees e ON e.tenant_id=r.tenant_id AND e.id=r.employee_id
                JOIN users u ON u.id=r.created_by
                WHERE r.tenant_id=? AND (?::text IS NULL OR r.employee_id=?)
                  AND (?::text IS NULL OR (r.created_at,r.id) < (SELECT c.created_at,c.id FROM labour_rates c WHERE c.tenant_id=r.tenant_id AND c.id=?))
                ORDER BY r.created_at DESC,r.id DESC LIMIT ?""",
                Store.today().toString(),
                a.tenant(),
                blank(employeeId),
                blank(employeeId),
                blank(before),
                blank(before),
                limit + 1);
        var out = page(rows, limit);
        out.put(
                "grades",
                s
                        .list(
                                "SELECT DISTINCT grade FROM employees WHERE tenant_id=? AND grade IS NOT NULL UNION SELECT DISTINCT grade FROM labour_rates WHERE tenant_id=? AND grade IS NOT NULL ORDER BY 1",
                                a.tenant(),
                                a.tenant())
                        .stream()
                        .map(r -> r.get("grade"))
                        .toList());
        return out;
    }

    public Map<String, Object> settings(Actor a) {
        var st = timesheets.settings(a.tenant());
        return Map.of(
                "dailyOvertimeMinutes", st.dailyOvertimeMinutes(),
                "weeklyOvertimeMinutes", st.weeklyOvertimeMinutes(),
                "leaveWeekdays", WorkforceCalc.weekdays(st.leaveWeekdays()));
    }

    // ------------------------------------------------------------------ me

    /**
     * The signed-in user's own view: their employee record (or null), this week's timesheet, the open attendance entry,
     * this year's leave balances and their latest leave requests.
     */
    public Map<String, Object> me(Actor a) {
        var own = rules.own(a);
        var out = new LinkedHashMap<String, Object>();
        if (own.isEmpty()) {
            out.put("employee", null);
            return out;
        }
        var e = own.get();
        String id = str(e, "id");
        out.put("employee", employee(a, id));
        var open = s.list(
                "SELECT id,clock_in,work_date::text AS work_date FROM attendance_entries WHERE tenant_id=? AND employee_id=? AND clock_out IS NULL",
                a.tenant(),
                id);
        out.put("open_entry", open.isEmpty() ? null : open.getFirst());
        out.put("requests", s.list("""
                        SELECT r.id,r.number,t.code AS type,t.name AS type_name,r.start_date::text AS start_date,
                               r.end_date::text AS end_date,r.start_half,r.end_half,r.days,r.status,r.decision_note,r.requested_at
                        FROM leave_requests r JOIN leave_types t ON t.tenant_id=r.tenant_id AND t.id=r.leave_type_id
                        WHERE r.tenant_id=? AND r.employee_id=? ORDER BY r.requested_at DESC,r.id DESC LIMIT 10""", a.tenant(), id));
        return out;
    }

    static String blank(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
