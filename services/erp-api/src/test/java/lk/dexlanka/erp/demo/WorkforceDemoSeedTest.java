package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.AccountingDemoSeed;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.workforce.WorkforceDemoSeed;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The V52 workforce demo seed on top of the base, item master, planning and routing (V10) seeds: the HR persona,
 * employees for the demo users plus fictional shop-floor staff, rosters with one crew gap this week, last week's
 * attendance with overtime, Kasun Silva's timesheet awaiting approval, leave and rates; idempotent on a second run.
 */
class WorkforceDemoSeedTest extends IntegrationTestBase {
    @Autowired
    DemoSeed base;

    @Autowired
    ItemMasterDemoSeed itemMaster;

    @Autowired
    PlanningDemoSeed planning;

    @Autowired
    RoutingDemoSeed routing;

    @Autowired
    AccountingDemoSeed accounting;

    @Autowired
    WorkforceDemoSeed workforce;

    @Autowired
    PlatformTransactionManager transactions;

    @BeforeEach
    @AfterEach
    void removeDemoTenant() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            update("SET LOCAL session_replication_role = replica");
            for (var table : rows(
                    "SELECT c.table_name FROM information_schema.columns c JOIN information_schema.tables t ON t.table_schema=c.table_schema AND t.table_name=c.table_name WHERE c.table_schema=current_schema() AND c.column_name='tenant_id' AND t.table_type='BASE TABLE'")) {
                update("DELETE FROM " + table.get("table_name") + " WHERE tenant_id=?", DemoPersonas.TENANT);
            }
            update("DELETE FROM tenants WHERE id=?", DemoPersonas.TENANT);
        });
    }

    @Test
    void employeesRostersWithAGapAttendanceTimesheetsLeaveAndRatesOnce() {
        String demo = DemoPersonas.TENANT;
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            base.seedDemo();
            itemMaster.seed();
            planning.seed();
            routing.seed();
            accounting.persona();
        });
        tx.executeWithoutResult(status -> workforce.persona());
        tx.executeWithoutResult(status -> workforce.seed());

        assertThat(str(row("SELECT role FROM users WHERE id='demo-hr'"), "role"))
                .isEqualTo("HR");
        assertThat(count("SELECT COUNT(*) FROM employees WHERE tenant_id=? AND user_id IS NULL", demo))
                .isEqualTo(5);
        assertThat(count(
                        "SELECT COUNT(*) FROM employees WHERE tenant_id=? AND user_id IN ('demo-operator','demo-hr','demo-planner')",
                        demo))
                .isEqualTo(3);
        var monday = Store.today().minusDays(Store.today().getDayOfWeek().getValue() - 1);
        assertThat(count(
                        "SELECT COUNT(*) FROM roster_assignments WHERE tenant_id=? AND week_start=?::date",
                        demo,
                        monday.toString()))
                .isEqualTo(6);
        // The one gap this week: PK-01 day shift on Friday.
        assertThat(rows(
                        "SELECT x.day::text AS day FROM roster_exceptions x WHERE x.tenant_id=? AND x.kind='OFF'",
                        demo))
                .extracting(r -> r.get("day"))
                .containsExactly(monday.plusDays(4).toString());
        // Last week: attendance with overtime, Kasun's timesheet waiting, the others approved.
        assertThat(count(
                        "SELECT COUNT(*) FROM timesheets t JOIN employees e ON e.id=t.employee_id WHERE t.tenant_id=? AND t.status='SUBMITTED' AND e.user_id='demo-operator' AND t.overtime_minutes>0",
                        demo))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM timesheets WHERE tenant_id=? AND status='APPROVED'", demo))
                .isEqualTo(5);
        assertThat(count("SELECT COUNT(*) FROM leave_requests WHERE tenant_id=? AND status='PENDING'", demo))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM leave_requests WHERE tenant_id=? AND status='APPROVED'", demo))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM labour_rates WHERE tenant_id=?", demo))
                .isEqualTo(6);
        // Nothing changed the calendars the scheduler reads.
        assertThat(count("SELECT COUNT(*) FROM shift_calendar_exceptions WHERE tenant_id=?", demo))
                .isEqualTo(3);

        // Idempotent.
        long employees = count("SELECT COUNT(*) FROM employees WHERE tenant_id=?", demo);
        long audits = count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=?", demo);
        tx.executeWithoutResult(status -> workforce.seed());
        tx.executeWithoutResult(status -> workforce.persona());
        assertThat(count("SELECT COUNT(*) FROM employees WHERE tenant_id=?", demo))
                .isEqualTo(employees);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=?", demo))
                .isEqualTo(audits);
        assertThat(count("SELECT COUNT(*) FROM attendance_entries WHERE tenant_id=?", demo))
                .isEqualTo(6 * 5 + 1 - 1);
        assertThat(count("SELECT COUNT(*) FROM timesheets WHERE tenant_id=?", demo))
                .isEqualTo(6);
    }
}
