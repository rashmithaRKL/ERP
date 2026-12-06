package lk.dexlanka.erp.workforce;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.RoutingTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.routing.CalendarCommands;
import lk.dexlanka.erp.routing.ShiftCalendarService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V52 fixture on top of the routing fixture: an HR officer and an accountant, a DAY (06:00–14:00, 30 min break,
 * Mon–Sat) and a NIGHT (22:00–06:00, 30 min break, Mon–Fri) shift on the plant-default calendar, and the current and
 * previous ISO weeks.
 */
abstract class WorkforceTestBase extends RoutingTestBase {
    @Autowired
    protected EmployeeService employees;

    @Autowired
    protected RosterService rosters;

    @Autowired
    protected AttendanceService attendance;

    @Autowired
    protected LeaveService leave;

    @Autowired
    protected WorkforceQuery workforce;

    @Autowired
    protected TimesheetQuery timesheets;

    @Autowired
    protected ShiftCalendarService calendars;

    protected Actor hr, finance;
    protected String day, night, calendar;
    protected LocalDate thisWeek, lastWeek;

    @BeforeEach
    void workforceFixture() {
        hr = createUser(t, "HR");
        finance = createUser(t, "FINANCE");
        day = pattern("DAY", "06:00", "14:00", List.of(1, 2, 3, 4, 5, 6));
        night = pattern("NIGHT", "22:00", "06:00", List.of(1, 2, 3, 4, 5));
        calendar = str(
                calendars.createCalendar(
                        planner, new CalendarCommands.Calendar("PLANT", "Plant", List.of(day, night), true), id()),
                "id");
        thisWeek = WorkforceCalc.monday(Store.today());
        lastWeek = thisWeek.minusWeeks(1);
    }

    protected String pattern(String code, String start, String end, List<Integer> weekdays) {
        return str(
                calendars.createPattern(
                        planner,
                        new CalendarCommands.ShiftPattern(code, code + " shift", start, end, null, 30, weekdays),
                        id()),
                "id");
    }

    protected WorkforceCommands.Employee employeeCommand(String number, String name, Actor user) {
        return new WorkforceCommands.Employee(
                number,
                name,
                "Production",
                "Operator",
                "FULL_TIME",
                "OP1",
                "2020-01-01",
                null,
                "ACTIVE",
                "077 555 0101",
                user == null ? null : user.id());
    }

    protected String employee(String number, String name, Actor user) {
        return str(employees.create(hr, employeeCommand(number, name, user), id()), "id");
    }

    protected String roster(String employee, LocalDate week, String machine, String pattern) {
        return str(
                rosters.assign(
                        planner,
                        new WorkforceCommands.Roster(employee, week.toString(), machine, null, pattern, null),
                        id()),
                "id");
    }

    protected String record(String employee, LocalDate date, String in, LocalDate outDate, String out, int breakMin) {
        return str(
                attendance.record(
                        hr,
                        new WorkforceCommands.Attendance(
                                employee, date + "T" + in, outDate + "T" + out, breakMin, "Sign-in sheet"),
                        id()),
                "id");
    }

    protected String record(String employee, LocalDate date, String in, String out) {
        return record(employee, date, in, date, out, 30);
    }

    @SuppressWarnings("unchecked")
    protected static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    protected static List<Map<String, Object>> list(Object value) {
        return (List<Map<String, Object>>) value;
    }

    protected String leaveType(String code) {
        return t + "-leave-" + code;
    }
}
