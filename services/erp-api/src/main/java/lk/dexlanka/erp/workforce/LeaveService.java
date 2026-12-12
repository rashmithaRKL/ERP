package lk.dexlanka.erp.workforce;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V82 leave: configurable types with a yearly allowance (fictional defaults ANNUAL 14, CASUAL 7, SICK 7, UNPAID 30 days;
 * no statutory entitlement is implied), per-employee allowances for a year, and requests with half days. A request is
 * approved or rejected by a supervisor who is neither the requester nor the employee, and may be cancelled by the
 * employee or a supervisor. Balance per year = allowance − approved − pending days; a request never exceeds it.
 */
@Service
public class LeaveService {
    private final Store s;
    private final WorkforceRules rules;
    private final Timesheets timesheets;

    LeaveService(Store s, WorkforceRules rules, Timesheets timesheets) {
        this.s = s;
        this.rules = rules;
        this.timesheets = timesheets;
    }

    @Transactional
    public Map<String, Object> createType(Actor a, WorkforceCommands.LeaveType c, String key) {
        a.allow(WorkforceRules.HR);
        return s.once(a, key, "workforce-leave-type", c, () -> {
            halfDays(c.yearlyDays());
            require(
                    s.list("SELECT 1 FROM leave_types WHERE tenant_id=? AND code=?", a.tenant(), c.code())
                            .isEmpty(),
                    "Leave type " + c.code() + " already exists");
            String id = Store.id();
            s.db().update(
                            "INSERT INTO leave_types(id,tenant_id,code,name,yearly_days,paid,active,created_by) VALUES(?,?,?,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            c.code(),
                            c.name().strip(),
                            c.yearlyDays(),
                            c.paid(),
                            c.active() == null || c.active(),
                            a.id());
            s.audit(
                    a,
                    "LEAVE_TYPE_CREATED",
                    c.code(),
                    c.name().strip() + ": " + days(c.yearlyDays()) + " days a year",
                    "LEAVE_TYPE",
                    id,
                    null,
                    Store.values(
                            "name", c.name().strip(),
                            "yearly_days", c.yearlyDays(),
                            "paid", c.paid(),
                            "active", c.active() == null || c.active()));
            return Map.of("id", id);
        });
    }

    @Transactional
    public Map<String, Object> updateType(Actor a, String id, WorkforceCommands.LeaveType c, String key) {
        a.allow(WorkforceRules.HR);
        return s.once(a, key, "workforce-leave-type-update:" + id, c, () -> {
            var t = s.one(
                    "SELECT code,name,yearly_days,paid,active FROM leave_types WHERE tenant_id=? AND id=?",
                    a.tenant(),
                    id);
            require(t.get("code").equals(c.code()), "A leave type keeps its code");
            halfDays(c.yearlyDays());
            s.db().update(
                            "UPDATE leave_types SET name=?,yearly_days=?,paid=?,active=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            c.name().strip(),
                            c.yearlyDays(),
                            c.paid(),
                            c.active() == null || c.active(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "LEAVE_TYPE_UPDATED",
                    c.code(),
                    c.name().strip() + ": " + days(c.yearlyDays()) + " days a year"
                            + (c.active() == null || c.active() ? "" : ", inactive"),
                    "LEAVE_TYPE",
                    id,
                    Store.values(
                            "name", t.get("name"),
                            "yearly_days", t.get("yearly_days"),
                            "paid", t.get("paid"),
                            "active", t.get("active")),
                    Store.values(
                            "name", c.name().strip(),
                            "yearly_days", c.yearlyDays(),
                            "paid", c.paid(),
                            "active", c.active() == null || c.active()));
            return Map.of("id", id);
        });
    }

    /** One employee's allowance of a type for a year (replaces the type's default for that year). */
    @Transactional
    public Map<String, Object> setAllowance(Actor a, WorkforceCommands.Allowance c, String key) {
        a.allow(WorkforceRules.HR);
        return s.once(a, key, "workforce-leave-allowance", c, () -> {
            var e = rules.employee(a, c.employeeId());
            var t = s.one("SELECT code FROM leave_types WHERE tenant_id=? AND id=?", a.tenant(), c.leaveTypeId());
            halfDays(c.days());
            var previous = s.list(
                    "SELECT days FROM leave_allowances WHERE tenant_id=? AND employee_id=? AND leave_type_id=? AND year=?",
                    a.tenant(),
                    c.employeeId(),
                    c.leaveTypeId(),
                    c.year());
            var used = used(a.tenant(), c.employeeId(), c.leaveTypeId(), c.year(), null);
            require(
                    c.days().compareTo(used) >= 0,
                    days(used) + " days are already approved or requested; the allowance cannot be lower");
            s.db().update(
                            """
                    INSERT INTO leave_allowances(tenant_id,employee_id,leave_type_id,year,days,note,updated_by) VALUES(?,?,?,?,?,?,?)
                    ON CONFLICT (tenant_id,employee_id,leave_type_id,year) DO UPDATE SET days=EXCLUDED.days,note=EXCLUDED.note,
                        updated_by=EXCLUDED.updated_by,updated_at=now()""",
                            a.tenant(),
                            c.employeeId(),
                            c.leaveTypeId(),
                            c.year(),
                            c.days(),
                            c.note() == null ? "" : c.note().strip(),
                            a.id());
            s.audit(
                    a,
                    "LEAVE_ALLOWANCE_SET",
                    str(e, "number"),
                    str(e, "name") + ": " + t.get("code") + " " + c.year() + " = " + days(c.days()) + " days",
                    "EMPLOYEE",
                    c.employeeId(),
                    Store.values(
                            "leave_type", t.get("code"),
                            "year", c.year(),
                            "allowance_days",
                                    previous.isEmpty()
                                            ? null
                                            : previous.getFirst().get("days")),
                    Store.values("leave_type", t.get("code"), "year", c.year(), "allowance_days", c.days()));
            return Map.of("employeeId", c.employeeId(), "leaveTypeId", c.leaveTypeId(), "year", c.year());
        });
    }

    /** Requests leave for the signed-in employee or (supervisor) another employee. */
    @Transactional
    public Map<String, Object> request(Actor a, WorkforceCommands.LeaveRequest c, String key) {
        return s.once(a, key, "workforce-leave-request", c, () -> {
            var e = rules.target(a, c.employeeId());
            require(!"LEFT".equals(e.get("status")), str(e, "name") + " has left");
            var t = s.one("SELECT * FROM leave_types WHERE tenant_id=? AND id=?", a.tenant(), c.leaveTypeId());
            require(Boolean.TRUE.equals(t.get("active")), "Leave type " + t.get("code") + " is inactive");
            var start = WorkforceRules.date(c.startDate());
            var end = WorkforceRules.date(c.endDate());
            require(!end.isBefore(start), "The leave cannot end before it starts");
            require(start.getYear() == end.getYear(), "Split leave across a year end into one request per year");
            var settings = timesheets.settings(a.tenant());
            var days = WorkforceCalc.leaveDays(start, end, c.startHalf(), c.endHalf(), settings.leaveWeekdays());
            require(days.signum() > 0, "These dates contain no leave days");
            require(
                    s.list("""
                                    SELECT 1 FROM leave_requests WHERE tenant_id=? AND employee_id=? AND status IN ('PENDING','APPROVED')
                                      AND start_date<=?::date AND end_date>=?::date""", a.tenant(), str(e, "id"), end.toString(), start.toString())
                            .isEmpty(),
                    "These dates overlap another leave request of " + str(e, "name"));
            var left = remaining(a.tenant(), str(e, "id"), c.leaveTypeId(), start.getYear(), null);
            require(
                    days.compareTo(left) <= 0,
                    "Only " + days(left) + " days of " + t.get("name") + " are left in " + start.getYear());
            String id = Store.id();
            String number = s.number(a, "LV");
            s.db().update(
                            """
                    INSERT INTO leave_requests(id,tenant_id,number,employee_id,leave_type_id,start_date,end_date,start_half,end_half,
                                               days,reason,requested_by)
                    VALUES(?,?,?,?,?,?::date,?::date,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            number,
                            str(e, "id"),
                            c.leaveTypeId(),
                            start.toString(),
                            end.toString(),
                            c.startHalf(),
                            c.endHalf(),
                            days,
                            c.reason() == null ? "" : c.reason().strip(),
                            a.id());
            s.audit(
                    a,
                    "LEAVE_REQUESTED",
                    number,
                    str(e, "name") + ": " + t.get("code") + " " + start + " – " + end + " (" + days(days) + " days)");
            return Map.of("id", id, "number", number, "days", days, "status", "PENDING");
        });
    }

    @Transactional
    public Map<String, Object> approve(Actor a, String id, WorkforceCommands.Decision c, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-leave-approve:" + id, c, () -> {
            var r = request(a, id);
            var e = rules.employee(a, str(r, "employee_id"));
            WorkforceRules.independent(a, e, r.get("requested_by"), "leave request");
            require("PENDING".equals(r.get("status")), "Only a pending leave request can be approved");
            int year = java.time.LocalDate.parse(str(r, "start_date")).getYear();
            var allowance = allowance(a.tenant(), str(e, "id"), str(r, "leave_type_id"), year);
            var approved = approvedDays(a.tenant(), str(e, "id"), str(r, "leave_type_id"), year);
            var days = Store.dec(r.get("days"));
            require(
                    approved.add(days).compareTo(allowance) <= 0,
                    "Approving would exceed the " + year + " allowance of " + days(allowance) + " days");
            s.db().update(
                            "UPDATE leave_requests SET status='APPROVED',decided_by=?,decided_at=now(),decision_note=? WHERE tenant_id=? AND id=?",
                            a.id(),
                            c.note() == null ? "" : c.note().strip(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "LEAVE_APPROVED",
                    str(r, "number"),
                    str(e, "name") + ": " + r.get("code") + " " + r.get("start_date") + " – " + r.get("end_date") + " ("
                            + days(days) + " days)");
            return Map.of("id", id, "status", "APPROVED");
        });
    }

    @Transactional
    public Map<String, Object> reject(Actor a, String id, WorkforceCommands.Decision c, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-leave-reject:" + id, c, () -> {
            var r = request(a, id);
            var e = rules.employee(a, str(r, "employee_id"));
            WorkforceRules.independent(a, e, r.get("requested_by"), "leave request");
            require("PENDING".equals(r.get("status")), "Only a pending leave request can be rejected");
            String note = c.note() == null ? "" : c.note().strip();
            require(!note.isEmpty(), "Give the reason for rejecting the request");
            s.db().update(
                            "UPDATE leave_requests SET status='REJECTED',decided_by=?,decided_at=now(),decision_note=? WHERE tenant_id=? AND id=?",
                            a.id(),
                            note,
                            a.tenant(),
                            id);
            s.audit(a, "LEAVE_REJECTED", str(r, "number"), str(e, "name") + ": " + note);
            return Map.of("id", id, "status", "REJECTED");
        });
    }

    /** Cancels a pending or approved request: the employee, the requester or a supervisor. */
    @Transactional
    public Map<String, Object> cancel(Actor a, String id, WorkforceCommands.Decision c, String key) {
        return s.once(a, key, "workforce-leave-cancel:" + id, c, () -> {
            var r = request(a, id);
            var e = rules.employee(a, str(r, "employee_id"));
            if (!a.id().equals(r.get("requested_by"))) WorkforceRules.selfOrSupervisor(a, e);
            require(
                    "PENDING".equals(r.get("status")) || "APPROVED".equals(r.get("status")),
                    "Only a pending or approved leave request can be cancelled");
            s.db().update(
                            "UPDATE leave_requests SET status='CANCELLED',cancelled_by=?,cancelled_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "LEAVE_CANCELLED",
                    str(r, "number"),
                    str(e, "name") + ": " + r.get("code") + " " + r.get("start_date") + " – " + r.get("end_date")
                            + (c.note() == null || c.note().isBlank()
                                    ? ""
                                    : " (" + c.note().strip() + ")"));
            return Map.of("id", id, "status", "CANCELLED");
        });
    }

    private Map<String, Object> request(Actor a, String id) {
        return s.one("""
                SELECT r.*,r.start_date::text AS start_date,r.end_date::text AS end_date,t.code,t.name AS type_name
                FROM leave_requests r JOIN leave_types t ON t.tenant_id=r.tenant_id AND t.id=r.leave_type_id
                WHERE r.tenant_id=? AND r.id=?""", a.tenant(), id);
    }

    // ------------------------------------------------------------------ balances

    BigDecimal allowance(String tenant, String employee, String type, int year) {
        var rows = s.list(
                "SELECT days FROM leave_allowances WHERE tenant_id=? AND employee_id=? AND leave_type_id=? AND year=?",
                tenant,
                employee,
                type,
                year);
        if (!rows.isEmpty()) return Store.dec(rows.getFirst().get("days"));
        return Store.dec(s.one("SELECT yearly_days FROM leave_types WHERE tenant_id=? AND id=?", tenant, type)
                .get("yearly_days"));
    }

    BigDecimal approvedDays(String tenant, String employee, String type, int year) {
        return sum(tenant, employee, type, year, "APPROVED", null);
    }

    /** Approved and pending days of a year (except request {@code except}). */
    BigDecimal used(String tenant, String employee, String type, int year, String except) {
        return sum(tenant, employee, type, year, "APPROVED", except)
                .add(sum(tenant, employee, type, year, "PENDING", except));
    }

    BigDecimal remaining(String tenant, String employee, String type, int year, String except) {
        return allowance(tenant, employee, type, year).subtract(used(tenant, employee, type, year, except));
    }

    private BigDecimal sum(String tenant, String employee, String type, int year, String status, String except) {
        return Store.dec(
                s.one("""
                SELECT COALESCE(SUM(days),0) AS days FROM leave_requests
                WHERE tenant_id=? AND employee_id=? AND leave_type_id=? AND extract(year FROM start_date)=? AND status=?
                  AND id<>COALESCE(?,'')""", tenant, employee, type, year, status, except).get("days"));
    }

    private static void halfDays(BigDecimal days) {
        require(
                days.multiply(BigDecimal.valueOf(2)).stripTrailingZeros().scale() <= 0,
                "Leave days are whole or half days");
    }

    static String days(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
