package lk.dexlanka.erp.workforce;

import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.SeedsWorkspace;
import lk.dexlanka.erp.platform.Store;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V82 workforce demo data, through the public commands as the demo personas: the HR officer persona, employees for the
 * demo users plus fictional shop-floor staff with skills and grades, last week's, this week's and next week's roster on
 * the V10 shift calendars (this week with one crew gap on PK-01), last week's attendance with overtime, approved
 * timesheets and Kasun Silva's timesheet awaiting approval, leave balances with one approved and one pending request,
 * and grade and employee labour rates. Every person is fictional.
 *
 * <p>Idempotent: skipped once any {@code demo-v52-} key exists; the persona and the data commit in their own
 * transactions.
 */
@Component
@Order(DemoSeed.ORDER + 520)
@SeedsWorkspace(DemoPersonas.TENANT)
public class WorkforceDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(WorkforceDemoSeed.class);
    private static final Actor HR = DemoPersonas.HR;
    private static final Actor PLANNER = DemoPersonas.PLANNER;
    private static final Actor OPERATOR = DemoPersonas.OPERATOR;
    private static final Actor FINANCE = DemoPersonas.FINANCE;

    private final Store s;
    private final PasswordEncoder passwords;
    private final EmployeeService employees;
    private final RosterService rosters;
    private final AttendanceService attendance;
    private final LeaveService leave;
    private final TransactionTemplate tx;
    private final boolean demo;

    WorkforceDemoSeed(
            Store s,
            PasswordEncoder passwords,
            EmployeeService employees,
            RosterService rosters,
            AttendanceService attendance,
            LeaveService leave,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.passwords = passwords;
        this.employees = employees;
        this.rosters = rosters;
        this.attendance = attendance;
        this.leave = leave;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo
                || s.list("SELECT 1 FROM tenants WHERE id=?", DemoPersonas.TENANT)
                        .isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> persona());
        } catch (RuntimeException e) {
            log.warn("HR demo persona (V82) was not added: {}", e.getMessage());
        }
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Workforce demo data (V82) was not added: {}", e.getMessage());
        }
    }

    /** The HR persona (also added to a demo database created before V82). */
    public void persona() {
        if (!s.list("SELECT 1 FROM users WHERE id=?", HR.id()).isEmpty()) return;
        s.db().update(
                        "INSERT INTO users(id,tenant_id,email,name,password_hash,role) VALUES(?,?,?,?,?,?)",
                        HR.id(),
                        HR.tenant(),
                        HR.email(),
                        HR.name(),
                        passwords.encode(Store.id() + Store.id()),
                        HR.role());
    }

    /** Idempotent: does nothing once a {@code demo-v52-} command has run. */
    public void seed() {
        if (!s.list(
                        "SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v52-%' LIMIT 1",
                        DemoPersonas.TENANT)
                .isEmpty()) return;
        var today = Store.today();
        var thisWeek = WorkforceCalc.monday(today);
        var lastWeek = thisWeek.minusWeeks(1);
        var nextWeek = thisWeek.plusWeeks(1);
        var yearStart = LocalDate.of(lastWeek.getYear(), 1, 1);
        String hired = today.minusYears(3).toString();

        // ---------------------------------------------------------------- employees (fictional)
        var ids = new HashMap<String, String>();
        // key, number, name, department, position, type, grade, user
        String[][] people = {
            {"admin", "E-001", null, "Management", "Plant manager", "FULL_TIME", "MGR", DemoPersonas.ADMIN.id()},
            {"planner", "E-002", null, "Planning", "Production planner", "FULL_TIME", "SUP", PLANNER.id()},
            {"hr", "E-003", null, "Human resources", "HR officer", "FULL_TIME", "SUP", HR.id()},
            {"operator", "E-010", null, "Production", "Machine operator", "FULL_TIME", "OP2", OPERATOR.id()},
            {"warehouse", "E-020", null, "Stores", "Storekeeper", "FULL_TIME", "OP1", DemoPersonas.WAREHOUSE.id()},
            {"quality", "E-030", null, "Quality", "QC inspector", "FULL_TIME", "OP2", DemoPersonas.QUALITY.id()},
            {
                "maintenance",
                "E-040",
                null,
                "Maintenance",
                "Technician",
                "FULL_TIME",
                "OP2",
                DemoPersonas.MAINTENANCE.id()
            },
            {"finance", "E-050", null, "Finance", "Accountant", "FULL_TIME", "SUP", FINANCE.id()},
            {"nimal", "E-011", "Chaminda Ekanayake", "Production", "Machine operator", "FULL_TIME", "OP2", null},
            {"chamari", "E-012", "Ishara Madushani", "Production", "Machine operator", "FULL_TIME", "OP1", null},
            {"ruwan", "E-013", "Pradeep Kumara", "Production", "Injection moulding operator", "FULL_TIME", "OP1", null},
            {"dilani", "E-014", "Sachini Dissanayake", "Packing", "Packer", "PART_TIME", "OP1", null},
            {"sunil", "E-015", "Sunil Rathnayake", "Packing", "Packer", "CONTRACT", "OP1", null}
        };
        for (var p : people) {
            String user = p[7];
            String name = p[2];
            if (user != null) {
                var u = s.list("SELECT name FROM users WHERE tenant_id=? AND id=?", DemoPersonas.TENANT, user);
                if (u.isEmpty()) continue;
                name = str(u.getFirst(), "name");
            }
            ids.put(
                    p[0],
                    str(
                            employees.create(
                                    HR,
                                    new WorkforceCommands.Employee(
                                            p[1],
                                            name,
                                            p[3],
                                            p[4],
                                            p[5],
                                            p[6],
                                            hired,
                                            null,
                                            "ACTIVE",
                                            p[0].equals("operator") ? "077 123 4567" : null,
                                            user),
                                    "demo-v52-employee-" + p[0]),
                            "id"));
        }

        // ---------------------------------------------------------------- skills
        var skill = new HashMap<String, String>();
        for (var r : s.list("SELECT id,code FROM skills WHERE tenant_id=?", DemoPersonas.TENANT))
            skill.put(str(r, "code"), str(r, "id"));
        String[][] skills = {
            {"nimal", "EBM", "3"},
            {"nimal", "SBM", "2"},
            {"chamari", "EBM", "2"},
            {"ruwan", "IM", "3"},
            {"dilani", "QCS", "1"},
            {"sunil", "QCS", "2"}
        };
        for (var k : skills)
            if (skill.containsKey(k[1]) && ids.containsKey(k[0]))
                employees.setSkill(
                        PLANNER,
                        ids.get(k[0]),
                        new WorkforceCommands.EmployeeSkill(skill.get(k[1]), Integer.parseInt(k[2])),
                        "demo-v52-skill-" + k[0] + "-" + k[1].toLowerCase());

        // ---------------------------------------------------------------- labour rates (Rs./hour, fictional)
        String[][] grades = {{"OP1", "550"}, {"OP2", "650"}, {"SUP", "900"}, {"MGR", "1400"}};
        for (var g : grades)
            employees.addRate(
                    FINANCE,
                    new WorkforceCommands.Rate(
                            null, g[0], new BigDecimal(g[1]), yearStart.toString(), "Demo grade rate"),
                    "demo-v52-rate-" + g[0].toLowerCase());
        if (ids.containsKey("operator")) {
            employees.addRate(
                    FINANCE,
                    new WorkforceCommands.Rate(
                            ids.get("operator"),
                            null,
                            new BigDecimal("700"),
                            yearStart.toString(),
                            "Senior operator allowance"),
                    "demo-v52-rate-operator-1");
            employees.addRate(
                    FINANCE,
                    new WorkforceCommands.Rate(
                            ids.get("operator"),
                            null,
                            new BigDecimal("740"),
                            lastWeek.minusWeeks(4).toString(),
                            "Annual increment"),
                    "demo-v52-rate-operator-2");
        }

        // ---------------------------------------------------------------- rosters: last week, copied forward
        String day = pattern("DAY");
        String evening = pattern("EVE");
        Object[][] roster = {
            {"operator", "bm01", day}, {"nimal", "bm01", day}, {"chamari", "bm01", evening},
            {"ruwan", "im01", day}, {"dilani", "pk01", day}, {"sunil", "pk01", day}
        };
        for (var r : roster)
            if (ids.containsKey((String) r[0]) && r[2] != null)
                rosters.assign(
                        PLANNER,
                        new WorkforceCommands.Roster(
                                ids.get((String) r[0]), lastWeek.toString(), (String) r[1], null, (String) r[2], null),
                        "demo-v52-roster-" + r[0]);
        rosters.copyWeek(
                PLANNER,
                new WorkforceCommands.CopyWeek(lastWeek.toString(), thisWeek.toString()),
                "demo-v52-roster-copy-this-week");
        rosters.copyWeek(
                PLANNER,
                new WorkforceCommands.CopyWeek(lastWeek.toString(), nextWeek.toString()),
                "demo-v52-roster-copy-next-week");
        // One crew gap this week: PK-01 needs two packers on the day shift, Sunil is off on Friday.
        if (ids.containsKey("sunil"))
            rosters.addException(
                    PLANNER,
                    new WorkforceCommands.RosterException(
                            ids.get("sunil"),
                            thisWeek.plusDays(4).toString(),
                            "OFF",
                            null,
                            null,
                            null,
                            "Swapped to next Saturday (demo)"),
                    "demo-v52-roster-gap");

        // ---------------------------------------------------------------- last week's attendance
        // Ruwan takes approved casual leave on Wednesday; Kasun works long days on Tuesday and Thursday and Saturday.
        String casual = DemoPersonas.TENANT + "-leave-casual";
        String annual = DemoPersonas.TENANT + "-leave-annual";
        var wednesday = lastWeek.plusDays(2);
        if (ids.containsKey("ruwan")) {
            var lv = leave.request(
                    HR,
                    new WorkforceCommands.LeaveRequest(
                            ids.get("ruwan"),
                            casual,
                            wednesday.toString(),
                            wednesday.toString(),
                            false,
                            false,
                            "Family function"),
                    "demo-v52-leave-ruwan");
            leave.approve(
                    PLANNER,
                    str(lv, "id"),
                    new WorkforceCommands.Decision("Covered by the evening shift"),
                    "demo-v52-leave-ruwan-approve");
        }
        for (var r : roster) {
            String who = (String) r[0];
            if (!ids.containsKey(who)) continue;
            boolean eve = r[2] != null && r[2].equals(evening);
            int days = who.equals("operator") ? 6 : 5;
            for (int i = 0; i < days; i++) {
                var date = lastWeek.plusDays(i);
                if (who.equals("ruwan") && date.equals(wednesday)) continue;
                String in = eve ? "14:00" : i == 0 && who.equals("nimal") ? "06:20" : "06:00";
                String out = eve ? "22:00" : who.equals("operator") && (i == 1 || i == 3) ? "17:00" : "14:00";
                attendance.record(
                        HR,
                        new WorkforceCommands.Attendance(
                                ids.get(who),
                                date + "T" + in,
                                date + "T" + out,
                                30,
                                i == 0 && who.equals("nimal") ? "Bus delay" : "Shift sign-in sheet"),
                        "demo-v52-attendance-" + who + "-" + i);
            }
        }

        // ---------------------------------------------------------------- timesheets of last week
        for (var r : roster) {
            String who = (String) r[0];
            if (!ids.containsKey(who)) continue;
            var key = "demo-v52-timesheet-" + who;
            var ts = who.equals("operator")
                    ? attendance.submit(
                            OPERATOR, new WorkforceCommands.SubmitTimesheet(ids.get(who), lastWeek.toString()), key)
                    : attendance.submit(
                            HR, new WorkforceCommands.SubmitTimesheet(ids.get(who), lastWeek.toString()), key);
            // Kasun's own week waits for a supervisor; the others are approved.
            if (!who.equals("operator"))
                attendance.approve(
                        PLANNER,
                        str(ts, "id"),
                        new WorkforceCommands.Decision("Checked against the sign-in sheet"),
                        key + "-approve");
        }

        // ---------------------------------------------------------------- leave balances and a pending request
        if (ids.containsKey("operator")) {
            leave.setAllowance(
                    HR,
                    new WorkforceCommands.Allowance(
                            ids.get("operator"),
                            annual,
                            nextWeek.getYear(),
                            new BigDecimal("16"),
                            "Long service: two extra days"),
                    "demo-v52-allowance-operator");
            var start = nextWeek.plusDays(3);
            var end = nextWeek.plusDays(4);
            boolean sameYear = start.getYear() == end.getYear();
            leave.request(
                    OPERATOR,
                    new WorkforceCommands.LeaveRequest(
                            null,
                            annual,
                            start.toString(),
                            (sameYear ? end : start).toString(),
                            false,
                            sameYear,
                            "Village temple festival"),
                    "demo-v52-leave-operator");
        }
        log.info("Workforce demo data (V82) seeded");
    }

    private String pattern(String code) {
        List<Map<String, Object>> rows =
                s.list("SELECT id FROM shift_patterns WHERE tenant_id=? AND code=?", DemoPersonas.TENANT, code);
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }
}
