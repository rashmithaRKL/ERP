package lk.dexlanka.erp.workforce;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Shared V82 access rules. Roles:
 *
 * <ul>
 *   <li><b>HR managers</b> ({@link #HR}: ADMIN and HR) keep employee records, leave types and allowances and see the
 *       personal fields (employment type, grade, hire and end date, phone, linked account).
 *   <li><b>Supervisors</b> ({@link #SUPERVISORS}: ADMIN, HR and PLANNER) roster, record attendance for others, and
 *       approve timesheets and leave, never their own (independent approval).
 *   <li><b>Labour rates</b> ({@link #RATES}: ADMIN and FINANCE): rates and the labour cost report.
 *   <li><b>Payroll preparation</b> ({@link #PAYROLL}: ADMIN, HR and FINANCE).
 *   <li>Every signed-in user linked to an employee sees and acts on their own record (clock in/out, own timesheet and
 *       leave). Everyone else sees an employee's name, department, skills and availability only.
 * </ul>
 */
@Component
class WorkforceRules {
    static final String[] HR = {"HR"};
    static final String[] SUPERVISORS = {"HR", "PLANNER"};
    static final String[] RATES = {"FINANCE"};
    static final String[] PAYROLL = {"HR", "FINANCE"};
    static final Set<String> HR_ROLES = Set.of("ADMIN", "HR");
    static final Set<String> SUPERVISOR_ROLES = Set.of("ADMIN", "HR", "PLANNER");

    private final Store s;

    WorkforceRules(Store s) {
        this.s = s;
    }

    static boolean hr(Actor a) {
        return HR_ROLES.contains(a.role());
    }

    static boolean supervisor(Actor a) {
        return SUPERVISOR_ROLES.contains(a.role());
    }

    /** An employee of the actor's tenant (404 otherwise). */
    Map<String, Object> employee(Actor a, String id) {
        return s.one("SELECT * FROM employees WHERE tenant_id=? AND id=?", a.tenant(), id);
    }

    /** The employee record linked to the signed-in user, if any. */
    Optional<Map<String, Object>> own(Actor a) {
        var rows = s.list("SELECT * FROM employees WHERE tenant_id=? AND user_id=?", a.tenant(), a.id());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    static boolean self(Actor a, Map<String, Object> employee) {
        return a.id().equals(employee.get("user_id"));
    }

    /** Supervisors act on anyone; everyone else only on their own record (403). */
    static void selfOrSupervisor(Actor a, Map<String, Object> employee) {
        if (!supervisor(a) && !self(a, employee))
            throw new AccessDeniedException("Your role cannot perform this action");
    }

    /** The employee a command names, or the actor's own record when it names none. */
    Map<String, Object> target(Actor a, String employeeId) {
        if (employeeId == null || employeeId.isBlank()) {
            var own = own(a);
            require(own.isPresent(), "Your account is not linked to an employee record");
            return own.get();
        }
        var employee = employee(a, employeeId);
        selfOrSupervisor(a, employee);
        return employee;
    }

    /** Independent approval: never the employee's own account, never the requester (same text as other approvals). */
    static void independent(Actor a, Map<String, Object> employee, Object requestedBy, String what) {
        require(
                !self(a, employee) && !a.id().equals(requestedBy),
                "A different authorized person must approve this " + what);
    }

    static LocalDate date(String value) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeException | NullPointerException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a valid calendar date (yyyy-mm-dd)");
        }
    }

    static LocalDate monday(String value) {
        var d = date(value);
        require(d.getDayOfWeek().getValue() == 1, "A roster week starts on a Monday");
        return d;
    }

    /** Statuses a list filter may name. */
    static String status(String value, List<String> allowed) {
        if (value == null || value.isBlank() || "all".equals(value)) return null;
        require(allowed.contains(value), "Unknown status filter");
        return value;
    }

    /** 409 when the employee's timesheet of the week containing {@code day} is approved. */
    void weekOpen(Actor a, Map<String, Object> employee, LocalDate day) {
        var monday = WorkforceCalc.monday(day);
        require(
                s.list(
                                "SELECT 1 FROM timesheets WHERE tenant_id=? AND employee_id=? AND week_start=?::date AND status='APPROVED'",
                                a.tenant(),
                                str(employee, "id"),
                                monday.toString())
                        .isEmpty(),
                "The timesheet of the week of " + monday + " is approved; attendance of that week cannot change");
    }
}
