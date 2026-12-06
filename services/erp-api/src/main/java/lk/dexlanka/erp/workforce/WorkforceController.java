package lk.dexlanka.erp.workforce;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** V52 workforce and HR basics: {@code /api/workforce/**} (WORKFORCE plan module). */
@RestController
@RequestMapping("/api/workforce")
class WorkforceController {
    private final EmployeeService employees;
    private final RosterService rosters;
    private final AttendanceService attendance;
    private final LeaveService leave;
    private final WorkforceQuery query;
    private final TimesheetQuery timesheets;

    WorkforceController(
            EmployeeService employees,
            RosterService rosters,
            AttendanceService attendance,
            LeaveService leave,
            WorkforceQuery query,
            TimesheetQuery timesheets) {
        this.employees = employees;
        this.rosters = rosters;
        this.attendance = attendance;
        this.leave = leave;
        this.query = query;
        this.timesheets = timesheets;
    }

    // ------------------------------------------------------------------ reads

    @GetMapping("/me")
    Map<String, Object> me(Authentication a) {
        return query.me(Actor.of(a));
    }

    @GetMapping("/settings")
    Map<String, Object> settings(Authentication a) {
        return query.settings(Actor.of(a));
    }

    @GetMapping("/employees")
    Map<String, Object> employees(
            Authentication a,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String department,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.employees(Actor.of(a), q, status, department, limit, before);
    }

    @GetMapping("/employees/{id}")
    Map<String, Object> employee(Authentication a, @PathVariable String id) {
        return query.employee(Actor.of(a), id);
    }

    @GetMapping("/linkable-users")
    Map<String, Object> linkableUsers(Authentication a) {
        return query.linkableUsers(Actor.of(a));
    }

    @GetMapping("/rosters")
    Map<String, Object> roster(
            Authentication a, @RequestParam String week, @RequestParam(required = false) String machineId) {
        return query.roster(Actor.of(a), week, machineId);
    }

    @GetMapping("/attendance")
    Map<String, Object> attendance(
            Authentication a,
            @RequestParam(required = false) String employeeId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.attendance(Actor.of(a), employeeId, from, to, limit, before);
    }

    @GetMapping("/timesheets")
    Map<String, Object> timesheets(
            Authentication a,
            @RequestParam String week,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return timesheets.timesheets(Actor.of(a), week, status, limit, before);
    }

    @GetMapping("/timesheets/awaiting")
    Map<String, Object> awaiting(Authentication a, @RequestParam(defaultValue = "50") int limit) {
        return timesheets.awaiting(Actor.of(a), limit);
    }

    @GetMapping("/timesheets/{employeeId}")
    Map<String, Object> timesheet(Authentication a, @PathVariable String employeeId, @RequestParam String week) {
        return timesheets.timesheet(Actor.of(a), employeeId, week);
    }

    @GetMapping("/leave/types")
    Map<String, Object> leaveTypes(Authentication a) {
        return query.leaveTypes(Actor.of(a));
    }

    @GetMapping("/leave/requests")
    Map<String, Object> leaveRequests(
            Authentication a,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String employeeId,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.leaveRequests(Actor.of(a), status, employeeId, limit, before);
    }

    @GetMapping("/leave/balances")
    Map<String, Object> balances(
            Authentication a, @RequestParam String employeeId, @RequestParam(required = false) Integer year) {
        return query.balances(
                Actor.of(a), employeeId, year == null ? Store.today().getYear() : year);
    }

    @GetMapping("/rates")
    Map<String, Object> rates(
            Authentication a,
            @RequestParam(required = false) String employeeId,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.rates(Actor.of(a), employeeId, limit, before);
    }

    @GetMapping("/labour-cost")
    Map<String, Object> labourCost(Authentication a, @RequestParam String from, @RequestParam String to) {
        return timesheets.labourCost(Actor.of(a), from, to);
    }

    @GetMapping("/payroll")
    Map<String, Object> payroll(Authentication a, @RequestParam String from, @RequestParam String to) {
        return timesheets.payroll(Actor.of(a), from, to);
    }

    /** The payroll preparation CSV; every download is audited. */
    @GetMapping("/payroll/export")
    void payrollExport(Authentication a, @RequestParam String from, @RequestParam String to, HttpServletResponse res)
            throws IOException {
        var actor = Actor.of(a);
        var data = timesheets.payroll(actor, from, to);
        employees.recordPayrollExport(actor, from, to, ((List<?>) data.get("items")).size());
        res.setContentType("text/csv;charset=UTF-8");
        res.setHeader(
                HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"payroll-preparation-" + data.get("from") + "-to-" + data.get("to") + ".csv\"");
        TimesheetQuery.payrollCsv(data, res.getWriter());
    }

    // ------------------------------------------------------------------ employees, rates, settings

    @PostMapping("/employees")
    Map<String, Object> create(
            Authentication a,
            @Valid @RequestBody WorkforceCommands.Employee c,
            @RequestHeader("Idempotency-Key") String k) {
        return employees.create(Actor.of(a), c, k);
    }

    @PostMapping("/employees/{id}")
    Map<String, Object> update(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WorkforceCommands.Employee c,
            @RequestHeader("Idempotency-Key") String k) {
        return employees.update(Actor.of(a), id, c, k);
    }

    @PostMapping("/employees/{id}/skills")
    Map<String, Object> setSkill(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WorkforceCommands.EmployeeSkill c,
            @RequestHeader("Idempotency-Key") String k) {
        return employees.setSkill(Actor.of(a), id, c, k);
    }

    @PostMapping("/employees/{id}/skills/remove")
    Map<String, Object> removeSkill(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WorkforceCommands.RemoveSkill c,
            @RequestHeader("Idempotency-Key") String k) {
        return employees.removeSkill(Actor.of(a), id, c, k);
    }

    @PostMapping("/rates")
    Map<String, Object> addRate(
            Authentication a,
            @Valid @RequestBody WorkforceCommands.Rate c,
            @RequestHeader("Idempotency-Key") String k) {
        return employees.addRate(Actor.of(a), c, k);
    }

    @PostMapping("/settings")
    Map<String, Object> saveSettings(
            Authentication a,
            @Valid @RequestBody WorkforceCommands.Settings c,
            @RequestHeader("Idempotency-Key") String k) {
        return employees.settings(Actor.of(a), c, k);
    }

    // ------------------------------------------------------------------ rosters

    @PostMapping("/rosters")
    Map<String, Object> assign(
            Authentication a,
            @Valid @RequestBody WorkforceCommands.Roster c,
            @RequestHeader("Idempotency-Key") String k) {
        return rosters.assign(Actor.of(a), c, k);
    }

    @PostMapping("/rosters/copy")
    Map<String, Object> copy(
            Authentication a,
            @Valid @RequestBody WorkforceCommands.CopyWeek c,
            @RequestHeader("Idempotency-Key") String k) {
        return rosters.copyWeek(Actor.of(a), c, k);
    }

    @PostMapping("/rosters/{id}/remove")
    Map<String, Object> removeRoster(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return rosters.remove(Actor.of(a), id, k);
    }

    @PostMapping("/roster-exceptions")
    Map<String, Object> addException(
            Authentication a,
            @Valid @RequestBody WorkforceCommands.RosterException c,
            @RequestHeader("Idempotency-Key") String k) {
        return rosters.addException(Actor.of(a), c, k);
    }

    @PostMapping("/roster-exceptions/{id}/remove")
    Map<String, Object> removeException(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return rosters.removeException(Actor.of(a), id, k);
    }

    // ------------------------------------------------------------------ attendance and timesheets

    @PostMapping("/attendance/clock-in")
    Map<String, Object> clockIn(
            Authentication a,
            @Valid @RequestBody WorkforceCommands.ClockIn c,
            @RequestHeader("Idempotency-Key") String k) {
        return attendance.clockIn(Actor.of(a), c, k);
    }

    @PostMapping("/attendance/{id}/clock-out")
    Map<String, Object> clockOut(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WorkforceCommands.ClockOut c,
            @RequestHeader("Idempotency-Key") String k) {
        return attendance.clockOut(Actor.of(a), id, c, k);
    }

    @PostMapping("/attendance")
    Map<String, Object> record(
            Authentication a,
            @Valid @RequestBody WorkforceCommands.Attendance c,
            @RequestHeader("Idempotency-Key") String k) {
        return attendance.record(Actor.of(a), c, k);
    }

    @PostMapping("/attendance/{id}/correct")
    Map<String, Object> correct(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WorkforceCommands.Correction c,
            @RequestHeader("Idempotency-Key") String k) {
        return attendance.correct(Actor.of(a), id, c, k);
    }

    @PostMapping("/timesheets/submit")
    Map<String, Object> submit(
            Authentication a,
            @Valid @RequestBody WorkforceCommands.SubmitTimesheet c,
            @RequestHeader("Idempotency-Key") String k) {
        return attendance.submit(Actor.of(a), c, k);
    }

    @PostMapping("/timesheets/{id}/approve")
    Map<String, Object> approveTimesheet(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WorkforceCommands.Decision c,
            @RequestHeader("Idempotency-Key") String k) {
        return attendance.approve(Actor.of(a), id, c, k);
    }

    @PostMapping("/timesheets/{id}/return")
    Map<String, Object> returnTimesheet(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WorkforceCommands.Decision c,
            @RequestHeader("Idempotency-Key") String k) {
        return attendance.returnTimesheet(Actor.of(a), id, c, k);
    }

    // ------------------------------------------------------------------ leave

    @PostMapping("/leave/types")
    Map<String, Object> createType(
            Authentication a,
            @Valid @RequestBody WorkforceCommands.LeaveType c,
            @RequestHeader("Idempotency-Key") String k) {
        return leave.createType(Actor.of(a), c, k);
    }

    @PostMapping("/leave/types/{id}")
    Map<String, Object> updateType(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WorkforceCommands.LeaveType c,
            @RequestHeader("Idempotency-Key") String k) {
        return leave.updateType(Actor.of(a), id, c, k);
    }

    @PostMapping("/leave/allowances")
    Map<String, Object> allowance(
            Authentication a,
            @Valid @RequestBody WorkforceCommands.Allowance c,
            @RequestHeader("Idempotency-Key") String k) {
        return leave.setAllowance(Actor.of(a), c, k);
    }

    @PostMapping("/leave/requests")
    Map<String, Object> requestLeave(
            Authentication a,
            @Valid @RequestBody WorkforceCommands.LeaveRequest c,
            @RequestHeader("Idempotency-Key") String k) {
        return leave.request(Actor.of(a), c, k);
    }

    @PostMapping("/leave/requests/{id}/approve")
    Map<String, Object> approveLeave(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WorkforceCommands.Decision c,
            @RequestHeader("Idempotency-Key") String k) {
        return leave.approve(Actor.of(a), id, c, k);
    }

    @PostMapping("/leave/requests/{id}/reject")
    Map<String, Object> rejectLeave(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WorkforceCommands.Decision c,
            @RequestHeader("Idempotency-Key") String k) {
        return leave.reject(Actor.of(a), id, c, k);
    }

    @PostMapping("/leave/requests/{id}/cancel")
    Map<String, Object> cancelLeave(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WorkforceCommands.Decision c,
            @RequestHeader("Idempotency-Key") String k) {
        return leave.cancel(Actor.of(a), id, c, k);
    }
}
