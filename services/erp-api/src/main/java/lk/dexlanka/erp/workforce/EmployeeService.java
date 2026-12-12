package lk.dexlanka.erp.workforce;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V82 employee records, their skills, labour cost rates and the workspace settings. Employees are kept by HR (ADMIN,
 * HR); skills also by planners; rates by ADMIN and FINANCE only. Personal data is minimal by design.
 */
@Service
public class EmployeeService {
    private final Store s;
    private final WorkforceRules rules;

    EmployeeService(Store s, WorkforceRules rules) {
        this.s = s;
        this.rules = rules;
    }

    /** Creates an employee record, optionally linked to a user account of the workspace. */
    @Transactional
    public Map<String, Object> create(Actor a, WorkforceCommands.Employee c, String key) {
        a.allow(WorkforceRules.HR);
        return s.once(a, key, "workforce-employee-create", c, () -> {
            check(a, c, null);
            String id = Store.id();
            s.db().update(
                            """
                    INSERT INTO employees(id,tenant_id,number,name,department,position,employment_type,grade,hire_date,
                                          end_date,status,phone,user_id,created_by,updated_by)
                    VALUES(?,?,?,?,?,?,?,?,?::date,?::date,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            c.number(),
                            c.name().strip(),
                            c.department().strip(),
                            c.position() == null ? "" : c.position().strip(),
                            c.employmentType(),
                            blank(c.grade()),
                            c.hireDate(),
                            blank(c.endDate()),
                            status(c),
                            blank(c.phone()),
                            blank(c.userId()),
                            a.id(),
                            a.id());
            s.audit(
                    a,
                    "EMPLOYEE_CREATED",
                    c.number(),
                    c.name().strip() + " (" + c.department().strip() + ")",
                    "EMPLOYEE",
                    id,
                    null,
                    audited(rules.employee(a, id)));
            return Map.of("id", id, "number", c.number());
        });
    }

    /** Replaces an employee's record (every field of the body). */
    @Transactional
    public Map<String, Object> update(Actor a, String id, WorkforceCommands.Employee c, String key) {
        a.allow(WorkforceRules.HR);
        return s.once(a, key, "workforce-employee-update:" + id, c, () -> {
            var before = rules.employee(a, id);
            check(a, c, id);
            s.db().update(
                            """
                    UPDATE employees SET number=?,name=?,department=?,position=?,employment_type=?,grade=?,hire_date=?::date,
                           end_date=?::date,status=?,phone=?,user_id=?,updated_by=?,updated_at=now()
                    WHERE tenant_id=? AND id=?""",
                            c.number(),
                            c.name().strip(),
                            c.department().strip(),
                            c.position() == null ? "" : c.position().strip(),
                            c.employmentType(),
                            blank(c.grade()),
                            c.hireDate(),
                            blank(c.endDate()),
                            status(c),
                            blank(c.phone()),
                            blank(c.userId()),
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "EMPLOYEE_UPDATED",
                    c.number(),
                    c.name().strip() + ": status " + str(before, "status") + " → " + status(c),
                    "EMPLOYEE",
                    id,
                    audited(before),
                    audited(rules.employee(a, id)));
            return Map.of("id", id, "number", c.number());
        });
    }

    /** EP-1b: the employee fields recorded before and after a change (contact details stay out of the audit trail). */
    private static Map<String, Object> audited(Map<String, Object> e) {
        return Store.values(
                "number", e.get("number"),
                "name", e.get("name"),
                "department", e.get("department"),
                "position", e.get("position"),
                "employment_type", e.get("employment_type"),
                "grade", e.get("grade"),
                "hire_date", e.get("hire_date"),
                "end_date", e.get("end_date"),
                "status", e.get("status"),
                "user_id", e.get("user_id"));
    }

    private void check(Actor a, WorkforceCommands.Employee c, String id) {
        var hire = WorkforceRules.date(c.hireDate());
        if (blank(c.endDate()) != null)
            require(!WorkforceRules.date(c.endDate()).isBefore(hire), "The end date cannot be before the hire date");
        require(!"LEFT".equals(status(c)) || blank(c.endDate()) != null, "Record the end date of an employee who left");
        require(
                s.list(
                                "SELECT 1 FROM employees WHERE tenant_id=? AND number=? AND id<>COALESCE(?,'')",
                                a.tenant(),
                                c.number(),
                                id)
                        .isEmpty(),
                "Employee number " + c.number() + " is already used");
        if (blank(c.userId()) != null) {
            s.one("SELECT id FROM users WHERE tenant_id=? AND id=?", a.tenant(), c.userId());
            require(
                    s.list(
                                    "SELECT 1 FROM employees WHERE tenant_id=? AND user_id=? AND id<>COALESCE(?,'')",
                                    a.tenant(),
                                    c.userId(),
                                    id)
                            .isEmpty(),
                    "That user account is already linked to another employee");
        }
    }

    private static String status(WorkforceCommands.Employee c) {
        return c.status() == null || c.status().isBlank() ? "ACTIVE" : c.status();
    }

    static String blank(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** Sets an employee's level of a V10 skill (ADMIN, HR, PLANNER). */
    @Transactional
    public Map<String, Object> setSkill(Actor a, String id, WorkforceCommands.EmployeeSkill c, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-employee-skill:" + id, c, () -> {
            var e = rules.employee(a, id);
            var skill = s.one("SELECT code,active FROM skills WHERE tenant_id=? AND id=?", a.tenant(), c.skillId());
            require(Boolean.TRUE.equals(skill.get("active")), "Skill " + skill.get("code") + " is inactive");
            s.db().update("""
                    INSERT INTO employee_skills(tenant_id,employee_id,skill_id,level,updated_by) VALUES(?,?,?,?,?)
                    ON CONFLICT (tenant_id,employee_id,skill_id) DO UPDATE SET level=EXCLUDED.level,
                        updated_by=EXCLUDED.updated_by,updated_at=now()""", a.tenant(), id, c.skillId(), c.level(), a.id());
            s.audit(
                    a,
                    "EMPLOYEE_SKILL_SET",
                    str(e, "number"),
                    str(e, "name") + ": " + skill.get("code") + " level " + c.level());
            return Map.of("id", id, "skillId", c.skillId(), "level", c.level());
        });
    }

    @Transactional
    public Map<String, Object> removeSkill(Actor a, String id, WorkforceCommands.RemoveSkill c, String key) {
        a.allow(WorkforceRules.SUPERVISORS);
        return s.once(a, key, "workforce-employee-skill-remove:" + id, c, () -> {
            var e = rules.employee(a, id);
            var skill = s.one("SELECT code FROM skills WHERE tenant_id=? AND id=?", a.tenant(), c.skillId());
            int removed = s.db().update(
                            "DELETE FROM employee_skills WHERE tenant_id=? AND employee_id=? AND skill_id=?",
                            a.tenant(),
                            id,
                            c.skillId());
            require(removed == 1, "The employee does not hold that skill");
            s.audit(a, "EMPLOYEE_SKILL_REMOVED", str(e, "number"), str(e, "name") + ": " + skill.get("code"));
            return Map.of("id", id, "skillId", c.skillId());
        });
    }

    /**
     * Adds an hourly labour rate for an employee or a grade from a date (ADMIN, FINANCE). Rates are append-only; a
     * second rate for the same employee or grade and date is refused.
     */
    @Transactional
    public Map<String, Object> addRate(Actor a, WorkforceCommands.Rate c, String key) {
        a.allow(WorkforceRules.RATES);
        return s.once(a, key, "workforce-rate", c, () -> {
            String employee = blank(c.employeeId());
            String grade = blank(c.grade());
            require((employee == null) != (grade == null), "Give either an employee or a grade, not both");
            WorkforceRules.date(c.effectiveFrom());
            String target;
            if (employee != null) {
                var e = rules.employee(a, employee);
                target = str(e, "number") + " " + str(e, "name");
                require(
                        s.list(
                                        "SELECT 1 FROM labour_rates WHERE tenant_id=? AND employee_id=? AND effective_from=?::date",
                                        a.tenant(),
                                        employee,
                                        c.effectiveFrom())
                                .isEmpty(),
                        "This employee already has a rate from " + c.effectiveFrom());
            } else {
                target = "grade " + grade;
                require(
                        s.list(
                                        "SELECT 1 FROM labour_rates WHERE tenant_id=? AND grade=? AND effective_from=?::date",
                                        a.tenant(),
                                        grade,
                                        c.effectiveFrom())
                                .isEmpty(),
                        "Grade " + grade + " already has a rate from " + c.effectiveFrom());
            }
            String id = Store.id();
            s.db().update(
                            """
                    INSERT INTO labour_rates(id,tenant_id,employee_id,grade,hourly_rate,effective_from,note,created_by)
                    VALUES(?,?,?,?,?,?::date,?,?)""",
                            id,
                            a.tenant(),
                            employee,
                            grade,
                            c.hourlyRate(),
                            c.effectiveFrom(),
                            c.note() == null ? "" : c.note().strip(),
                            a.id());
            s.audit(
                    a,
                    "LABOUR_RATE_ADDED",
                    target,
                    "Rs. " + c.hourlyRate().stripTrailingZeros().toPlainString() + "/h from " + c.effectiveFrom(),
                    "LABOUR_RATE",
                    id,
                    null,
                    Store.values(
                            "employee_id",
                            employee,
                            "grade",
                            grade,
                            "hourly_rate",
                            c.hourlyRate(),
                            "effective_from",
                            c.effectiveFrom()));
            return Map.of("id", id);
        });
    }

    /** Audits a payroll preparation download (ADMIN, HR, FINANCE). */
    @Transactional
    public void recordPayrollExport(Actor a, String from, String to, int employees) {
        a.allow(WorkforceRules.PAYROLL);
        s.audit(
                a,
                "PAYROLL_PREPARATION_EXPORTED",
                from + " – " + to,
                "Payroll preparation data (no statutory deductions) for " + employees + " employee(s) exported");
    }

    /** Overtime thresholds and the weekdays leave counts (ADMIN, HR). */
    @Transactional
    public Map<String, Object> settings(Actor a, WorkforceCommands.Settings c, String key) {
        a.allow(WorkforceRules.HR);
        return s.once(a, key, "workforce-settings", c, () -> {
            int mask = WorkforceCalc.mask(c.leaveWeekdays());
            var previous = s.list(
                    "SELECT daily_overtime_minutes,weekly_overtime_minutes,leave_weekdays FROM workforce_settings WHERE tenant_id=?",
                    a.tenant());
            s.db().update("""
                    INSERT INTO workforce_settings(tenant_id,daily_overtime_minutes,weekly_overtime_minutes,leave_weekdays,updated_by)
                    VALUES(?,?,?,?,?)
                    ON CONFLICT (tenant_id) DO UPDATE SET daily_overtime_minutes=EXCLUDED.daily_overtime_minutes,
                        weekly_overtime_minutes=EXCLUDED.weekly_overtime_minutes,leave_weekdays=EXCLUDED.leave_weekdays,
                        updated_by=EXCLUDED.updated_by,updated_at=now()""", a.tenant(), c.dailyOvertimeMinutes(), c.weeklyOvertimeMinutes(), mask, a.id());
            s.audit(
                    a,
                    "WORKFORCE_SETTINGS_UPDATED",
                    "workforce",
                    "Overtime after " + c.dailyOvertimeMinutes() + " min/day and " + c.weeklyOvertimeMinutes()
                            + " min/week",
                    "WORKFORCE_SETTINGS",
                    a.tenant(),
                    previous.isEmpty() ? null : previous.getFirst(),
                    Store.values(
                            "daily_overtime_minutes", c.dailyOvertimeMinutes(),
                            "weekly_overtime_minutes", c.weeklyOvertimeMinutes(),
                            "leave_weekdays", mask));
            return Map.of(
                    "dailyOvertimeMinutes",
                    c.dailyOvertimeMinutes(),
                    "weeklyOvertimeMinutes",
                    c.weeklyOvertimeMinutes(),
                    "leaveWeekdays",
                    WorkforceCalc.weekdays(mask));
        });
    }
}
