package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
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
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V28 demo data (fictional), for last month's period (ending on the last day of the previous month) and through the
 * real commands as the accountant persona: three accounts for fixed assets (plant and machinery, accumulated
 * depreciation as a contra asset, depreciation expense), the plant's opening balance on the first day of last month and
 * last month's depreciation (both approved by the administrator: posted), a water accrual for last month still in draft
 * (a WARNING on the checklist), and three sign-off tasks ticked with notes (bank reconciliation, depreciation, tax
 * figures). No period is closed. Skipped when the accountant persona is missing, when last month is already closed and
 * once any {@code demo-v28-} key exists; runs in its own transaction.
 */
@Component
@Order(DemoSeed.ORDER + 280)
@SeedsWorkspace(DemoPersonas.TENANT)
public class PeriodCloseDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(PeriodCloseDemoSeed.class);
    private static final Actor FINANCE = DemoPersonas.FINANCE;
    private static final Actor ADMIN = DemoPersonas.ADMIN;

    private final Store s;
    private final ChartService chart;
    private final ManualJournalService journals;
    private final PeriodCloseService close;
    private final TransactionTemplate tx;
    private final boolean demo;

    PeriodCloseDemoSeed(
            Store s,
            ChartService chart,
            ManualJournalService journals,
            PeriodCloseService close,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.chart = chart;
        this.journals = journals;
        this.close = close;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo
                || s.list("SELECT 1 FROM tenants WHERE id=?", DemoPersonas.TENANT)
                        .isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Period-close demo data (V28) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v28-} command has run, without the persona or when last month is closed. */
    public void seed() {
        String tenant = DemoPersonas.TENANT;
        if (!s.list(
                                "SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v28-%' LIMIT 1",
                                tenant)
                        .isEmpty()
                || s.list("SELECT 1 FROM users WHERE id=?", FINANCE.id()).isEmpty()) return;
        LocalDate end = Store.today().withDayOfMonth(1).minusDays(1);
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        tenant,
                        end.withDayOfMonth(1))
                .isEmpty()) {
            log.info("Period-close demo data (V28) skipped: last month is already closed");
            return;
        }
        String month = end.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH));

        account("plant", "PLANT_AND_MACHINERY", "Plant and machinery", "ASSET", false, "ASSETS");
        account("accumulated", "ACCUMULATED_DEPRECIATION", "Accumulated depreciation", "ASSET", true, "ASSETS");
        account("depreciation", "DEPRECIATION_EXPENSE", "Depreciation", "EXPENSE", false, "EXPENSES");

        String opening = journal(
                "plant-opening",
                end.withDayOfMonth(1),
                "Opening balance of moulds and blow-moulding machines (fixed asset register)",
                line("PLANT_AND_MACHINERY", "4800000.00", null, "Injection moulds, blow moulders and the packing line"),
                line("OPENING_EQUITY", null, "4800000.00", null));
        journals.submit(FINANCE, opening, "demo-v28-plant-opening-submit");
        journals.approve(ADMIN, opening, "demo-v28-plant-opening-approve");

        String depreciation = journal(
                "depreciation",
                end,
                "Depreciation of plant and machinery for " + month + " (10 years, straight line)",
                line("DEPRECIATION_EXPENSE", "40000.00", null, "One month of depreciation"),
                line("ACCUMULATED_DEPRECIATION", null, "40000.00", null));
        journals.submit(FINANCE, depreciation, "demo-v28-depreciation-submit");
        journals.approve(ADMIN, depreciation, "demo-v28-depreciation-approve");
        String depreciationNumber = str(
                s.one(
                        "SELECT number FROM manual_journals WHERE tenant_id=? AND in_company(manual_journals.company_id) AND id=?",
                        tenant,
                        depreciation),
                "number");

        // Still in draft on the period end: the checklist warns about it.
        // (The utilities and accrual accounts come from the V24 demo seed.)
        if (s.list(
                                "SELECT 1 FROM gl_accounts WHERE tenant_id=? AND code IN ('UTILITIES_EXPENSE','ACCRUED_EXPENSES')",
                                tenant)
                        .size()
                == 2)
            journal(
                    "water",
                    end,
                    "Accrued water for " + month + " (meter reading still to be confirmed)",
                    line("UTILITIES_EXPENSE", "18600.00", null, "Process and cooling water"),
                    line("ACCRUED_EXPENSES", null, "18600.00", "Water accrual"));

        tick(end, 10, "bank", "Agreed to the bank statement of " + end + "; no unpresented cheques");
        tick(end, 40, "depreciation", "Depreciation posted as " + depreciationNumber);
        tick(end, 60, "tax", "Output and input tax agree with the tax register");
    }

    private void account(String key, String code, String name, String type, boolean contra, String parentCode) {
        if (!s.list("SELECT 1 FROM gl_accounts WHERE tenant_id=? AND code=?", DemoPersonas.TENANT, code)
                .isEmpty()) return;
        String parent = str(
                s.one("SELECT id FROM gl_accounts WHERE tenant_id=? AND code=?", DemoPersonas.TENANT, parentCode),
                "id");
        chart.create(
                FINANCE,
                new AccountingCommands.Account(code, name, type, contra, false, parent, ""),
                "demo-v28-account-" + key);
    }

    private String journal(String key, LocalDate date, String narration, AccountingCommands.Line... lines) {
        return str(
                journals.create(
                        FINANCE,
                        new AccountingCommands.Journal(date.toString(), narration, List.of(lines)),
                        "demo-v28-" + key),
                "id");
    }

    /** Ticks the default task at {@code position} (skipped when the tenant's list has no task there). */
    private void tick(LocalDate end, int position, String key, String note) {
        var task = s.list(
                "SELECT id FROM period_close_tasks WHERE tenant_id=? AND position=? AND active ORDER BY label LIMIT 1",
                DemoPersonas.TENANT,
                position);
        if (task.isEmpty()) return;
        close.signOff(
                FINANCE,
                end.toString(),
                str(task.getFirst(), "id"),
                new PeriodCloseCommands.SignOff(true, note),
                "demo-v28-tick-" + key);
    }

    private static AccountingCommands.Line line(String account, String debit, String credit, String memo) {
        return new AccountingCommands.Line(
                account,
                debit == null ? null : new BigDecimal(debit),
                credit == null ? null : new BigDecimal(credit),
                memo);
    }
}
