package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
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
 * V79 demo data (fictional), through the real commands: the previous fiscal year is CLOSED with a posted closing journal
 * and the current year stays OPEN (its close checklist is the working draft). For the previous year the accountant
 * persona records a small set of manual journals approved by the administrator (share capital, a term loan, tooling,
 * toll-moulding income, salaries, an electricity accrual, depreciation, loan repayment and interest), sets the cash-flow
 * categories of the tooling, plant and loan accounts, closes its twelve months from the period-close checklist, and
 * prepares the closing journal, which the administrator approves.
 *
 * <p>Skipped when the accountant persona is missing, once any {@code demo-v49-} key exists, when a period from the start
 * of the previous fiscal year on is already closed, when postings exist before it (that earlier year would have to be
 * closed first) or when the previous year was already prepared. Runs in its own transaction: if a step fails (for
 * example, another feature's draft dated in the previous year) nothing of it is kept and a warning is logged.
 */
@Component
@Order(DemoSeed.ORDER + 490)
@SeedsWorkspace(DemoPersonas.TENANT)
public class YearEndDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(YearEndDemoSeed.class);
    private static final Actor FINANCE = DemoPersonas.FINANCE;
    private static final Actor ADMIN = DemoPersonas.ADMIN;

    private final Store s;
    private final ChartService chart;
    private final ManualJournalService journals;
    private final PeriodCloseService close;
    private final YearEndService yearEnd;
    private final TransactionTemplate tx;
    private final boolean demo;

    YearEndDemoSeed(
            Store s,
            ChartService chart,
            ManualJournalService journals,
            PeriodCloseService close,
            YearEndService yearEnd,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.chart = chart;
        this.journals = journals;
        this.close = close;
        this.yearEnd = yearEnd;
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
            log.warn("Year-end demo data (V79) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v49-} command has run or when the previous year cannot be closed. */
    public void seed() {
        String tenant = DemoPersonas.TENANT;
        if (!s.list(
                                "SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v49-%' LIMIT 1",
                                tenant)
                        .isEmpty()
                || s.list("SELECT 1 FROM users WHERE id=?", FINANCE.id()).isEmpty()
                || s.list("SELECT 1 FROM users WHERE id=?", ADMIN.id()).isEmpty()) return;
        int month = FiscalCalendar.startMonth(s, tenant);
        var year = FiscalCalendar.containing(Store.today(), month).previous();
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        tenant,
                        year.start())
                .isEmpty()) {
            log.info("Year-end demo data (V79) skipped: a period of fiscal year {} is already closed", year.label());
            return;
        }
        if (!s.list(
                        "SELECT 1 FROM journal_entries WHERE tenant_id=? AND in_company(journal_entries.company_id) AND posting_date<? LIMIT 1",
                        tenant,
                        year.start())
                .isEmpty()) {
            log.info("Year-end demo data (V79) skipped: postings exist before fiscal year {}", year.label());
            return;
        }
        if (!s.list(
                        "SELECT 1 FROM fiscal_years WHERE tenant_id=? AND in_company(fiscal_years.company_id) AND start_date=?",
                        tenant,
                        year.start())
                .isEmpty()) return;
        // Another seed's draft dated in that year (the V28 accrual when the demo starts in the year's first month)
        // would block the close: leave the year open rather than touch it.
        if (!s.list("""
                        SELECT 1 FROM manual_journals WHERE tenant_id=? AND in_company(manual_journals.company_id) AND status IN ('DRAFT','SUBMITTED') AND posting_date BETWEEN ? AND ?
                        UNION ALL
                        SELECT 1 FROM supplier_payments WHERE tenant_id=? AND in_company(supplier_payments.company_id) AND status IN ('DRAFT','SUBMITTED') AND payment_date BETWEEN ? AND ?
                        LIMIT 1""", tenant, year.start(), year.end(), tenant, year.start(), year.end())
                .isEmpty()) {
            log.info("Year-end demo data (V79) skipped: drafts are dated in fiscal year {}", year.label());
            return;
        }

        account("capital", "STATED_CAPITAL", "Stated capital", "EQUITY", false, "EQUITY");
        account("loan", "TERM_LOAN", "Term loan", "LIABILITY", false, "LIABILITIES");
        account("tooling", "TOOLING_EQUIPMENT", "Tooling and test equipment", "ASSET", false, "ASSETS");
        account("accumulated", "ACCUMULATED_DEPRECIATION", "Accumulated depreciation", "ASSET", true, "ASSETS");
        account("depreciation", "DEPRECIATION_EXPENSE", "Depreciation", "EXPENSE", false, "EXPENSES");
        account("toll", "TOLL_MOULDING_INCOME", "Toll moulding income", "INCOME", false, "INCOME");
        account("salaries", "SALARIES_AND_WAGES", "Salaries and wages", "EXPENSE", false, "EXPENSES");
        account("interest", "LOAN_INTEREST_EXPENSE", "Interest on the term loan", "EXPENSE", false, "EXPENSES");
        account("utilities", "UTILITIES_EXPENSE", "Electricity and water", "EXPENSE", false, "EXPENSES");
        account("accrued", "ACCRUED_EXPENSES", "Accrued expenses", "LIABILITY", false, "LIABILITIES");
        category("tooling", "TOOLING_EQUIPMENT", "INVESTING");
        category("plant", "PLANT_AND_MACHINERY", "INVESTING");
        category("loan", "TERM_LOAN", "FINANCING");

        LocalDate start = year.start();
        LocalDate end = year.end();
        LocalDate half = start.plusMonths(6).minusDays(1);
        journal(
                "capital",
                start,
                "Shares issued to the founders (fictional)",
                line("BANK", "10000000.00", null, "Share capital received"),
                line("STATED_CAPITAL", null, "10000000.00", null));
        journal(
                "loan",
                start.plusDays(14),
                "Term loan drawn for tooling (fictional lender, 5 years)",
                line("BANK", "6000000.00", null, "Loan proceeds"),
                line("TERM_LOAN", null, "6000000.00", null));
        journal(
                "tooling",
                start.plusMonths(1).plusDays(9),
                "Tooling and test equipment bought (preform moulds, leak tester)",
                line("TOOLING_EQUIPMENT", "3600000.00", null, "Fixed asset register additions"),
                line("BANK", null, "3600000.00", null));
        journal(
                "toll-first-half",
                half,
                "Toll moulding income, first half-year (summary of cash sales)",
                line("BANK", "9226375.25", null, null),
                line("TOLL_MOULDING_INCOME", null, "9226375.25", "Toll moulding for regional bottlers"));
        journal(
                "toll-second-half",
                end,
                "Toll moulding income, second half-year (summary of cash sales)",
                line("BANK", "9874120.50", null, null),
                line("TOLL_MOULDING_INCOME", null, "9874120.50", "Toll moulding for regional bottlers"));
        journal(
                "salaries",
                end,
                "Salaries and wages for the year (payroll summary)",
                line("SALARIES_AND_WAGES", "7200000.00", null, "Twelve monthly payrolls"),
                line("BANK", null, "7200000.00", null));
        journal(
                "utilities",
                end,
                "Electricity and water for the year, accrued at the year end",
                line("UTILITIES_EXPENSE", "1245680.40", null, "Moulding and blowing halls"),
                line("ACCRUED_EXPENSES", null, "1245680.40", "Year-end utilities accrual"));
        journal(
                "depreciation",
                end,
                "Depreciation of tooling and test equipment (10 years, straight line)",
                line("DEPRECIATION_EXPENSE", "360000.00", null, "One year of depreciation"),
                line("ACCUMULATED_DEPRECIATION", null, "360000.00", null));
        journal(
                "loan-repayment",
                end,
                "Term loan: first annual repayment and interest",
                line("TERM_LOAN", "1000000.00", null, "Capital repayment"),
                line("LOAN_INTEREST_EXPENSE", "553425.75", null, "Interest for the year"),
                line("BANK", null, "1553425.75", null));

        var tasks = s.list(
                "SELECT id FROM period_close_tasks WHERE tenant_id=? AND active AND required ORDER BY position,label",
                tenant);
        for (LocalDate m = start; m.isBefore(end); m = m.plusMonths(1)) {
            LocalDate monthEnd = m.withDayOfMonth(m.lengthOfMonth());
            String suffix = monthEnd.toString().substring(0, 7);
            for (int i = 0; i < tasks.size(); i++)
                close.signOff(
                        FINANCE,
                        monthEnd.toString(),
                        str(tasks.get(i), "id"),
                        new PeriodCloseCommands.SignOff(true, "Reviewed for the year-end close"),
                        "demo-v49-tick-" + suffix + "-" + (i + 1));
            close.close(
                    FINANCE,
                    monthEnd.toString(),
                    new PeriodCloseCommands.Close("Month closed for the year-end close of " + year.label()),
                    "demo-v49-close-" + suffix);
        }

        yearEnd.prepare(
                FINANCE,
                year.key(),
                new YearEndCommands.Prepare("Fictional demo year: closing journal for review"),
                "demo-v49-prepare");
        yearEnd.approve(ADMIN, year.key(), "demo-v49-approve");
    }

    private void account(String key, String code, String name, String type, boolean contra, String parentCode) {
        if (!s.list("SELECT 1 FROM gl_accounts WHERE tenant_id=? AND code=?", DemoPersonas.TENANT, code)
                .isEmpty()) return;
        String parent = str(
                s.one("SELECT id FROM gl_accounts WHERE tenant_id=? AND code=?", DemoPersonas.TENANT, parentCode),
                "id");
        chart.create(
                FINANCE,
                new AccountingCommands.Account(code, name, type, contra, false, parent, "Fictional demo account (V79)"),
                "demo-v49-account-" + key);
    }

    private void category(String key, String code, String category) {
        var rows = s.list("SELECT id FROM gl_accounts WHERE tenant_id=? AND code=?", DemoPersonas.TENANT, code);
        if (rows.isEmpty()) return;
        yearEnd.cashFlowCategory(
                FINANCE,
                str(rows.getFirst(), "id"),
                new YearEndCommands.CashFlow(category),
                "demo-v49-cash-flow-" + key);
    }

    private void journal(String key, LocalDate date, String narration, AccountingCommands.Line... lines) {
        String id = str(
                journals.create(
                        FINANCE,
                        new AccountingCommands.Journal(date.toString(), narration, List.of(lines)),
                        "demo-v49-journal-" + key),
                "id");
        journals.submit(FINANCE, id, "demo-v49-journal-" + key + "-submit");
        String status = str(
                s.one(
                        "SELECT status FROM manual_journals WHERE tenant_id=? AND in_company(manual_journals.company_id) AND id=?",
                        DemoPersonas.TENANT,
                        id),
                "status");
        if ("SUBMITTED".equals(status)) journals.approve(ADMIN, id, "demo-v49-journal-" + key + "-approve");
    }

    private static AccountingCommands.Line line(String account, String debit, String credit, String memo) {
        return new AccountingCommands.Line(
                account,
                debit == null ? null : new BigDecimal(debit),
                credit == null ? null : new BigDecimal(credit),
                memo);
    }
}
