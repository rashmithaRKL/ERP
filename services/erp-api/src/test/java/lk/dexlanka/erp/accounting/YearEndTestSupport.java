package lk.dexlanka.erp.accounting;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Fixture of the V79 year-end tests: the period-close fixture (tenant, users, items, partners, VAT) plus helpers for the
 * fiscal years of the default April calendar ({@link #current} contains today, {@link #previous} ended before it), for
 * closing a year's twelve months from the V28 checklist and for the year-end commands.
 */
abstract class YearEndTestSupport extends PeriodCloseTestSupport {
    static final String BASE = "/api/accounting/year-end";

    FiscalCalendar.Year current() {
        return FiscalCalendar.containing(today, FiscalCalendar.DEFAULT_START_MONTH);
    }

    FiscalCalendar.Year previous() {
        return current().previous();
    }

    /** Signs off the required tasks and closes every month of {@code y} from the period-close checklist. */
    void closeMonths(FiscalCalendar.Year y) throws Exception {
        for (LocalDate m = y.start(); m.isBefore(y.end()); m = m.plusMonths(1)) {
            LocalDate end = m.withDayOfMonth(m.lengthOfMonth());
            signRequired(end);
            close(finance, end, id()).andExpect(status().isOk());
        }
    }

    Map<String, Object> year(Actor who, FiscalCalendar.Year y) throws Exception {
        return get(who, BASE + "/years/" + y.key());
    }

    Map<String, Object> preview(Actor who, FiscalCalendar.Year y) throws Exception {
        return get(who, BASE + "/years/" + y.key() + "/preview");
    }

    Map<String, Object> statements(Actor who, FiscalCalendar.Year y) throws Exception {
        return get(who, BASE + "/years/" + y.key() + "/statements");
    }

    ResultActions prepare(Actor who, FiscalCalendar.Year y, String key) throws Exception {
        return command(who, BASE + "/years/" + y.key() + "/prepare", new YearEndCommands.Prepare(null), key);
    }

    ResultActions approve(Actor who, FiscalCalendar.Year y, String key) throws Exception {
        return command(who, BASE + "/years/" + y.key() + "/approve", null, key);
    }

    ResultActions cancel(Actor who, FiscalCalendar.Year y, String reason, String key) throws Exception {
        return command(who, BASE + "/years/" + y.key() + "/cancel", new YearEndCommands.Reason(reason), key);
    }

    ResultActions reopen(Actor who, FiscalCalendar.Year y, String reason, String key) throws Exception {
        return command(who, BASE + "/years/" + y.key() + "/reopen", new YearEndCommands.Reason(reason), key);
    }

    /** Closes {@code y}: its months, then prepared by {@link #finance} and approved by {@link #finance2}. */
    void closeYear(FiscalCalendar.Year y) throws Exception {
        closeMonths(y);
        prepare(finance, y, id()).andExpect(status().isOk());
        approve(finance2, y, id()).andExpect(status().isOk());
    }

    String yearStatus(FiscalCalendar.Year y) {
        var rows = rows("SELECT status FROM fiscal_years WHERE tenant_id=? AND start_date=?", t, y.start());
        return rows.isEmpty() ? "OPEN" : rows.getFirst().get("status").toString();
    }

    /**
     * Marks the CURRENT fiscal year (containing today) CLOSED directly in the database, the way the commands leave it,
     * without closing any period: every refusal then comes from the year lock alone.
     */
    void lockCurrentYear() {
        var y = current();
        String year = id();
        String closing = id();
        update(
                "INSERT INTO fiscal_years(id,tenant_id,label,start_date,end_date) VALUES(?,?,?,?,?)",
                year,
                t,
                y.label(),
                y.start(),
                y.end());
        update("""
                INSERT INTO fiscal_year_closings(id,tenant_id,fiscal_year_id,number,closing_date,retained_earnings_account,
                  income_total,expense_total,profit,line_count,total_debit,total_credit,checks,prepared_by)
                VALUES(?,?,?,?,?,'RETAINED_EARNINGS',0,0,0,0,0,0,'[]'::jsonb,?)""", closing, t, year, "YE-TEST", y.end(), admin.id());
        update("UPDATE fiscal_years SET status='CLOSING' WHERE id=?", year);
        update(
                "UPDATE fiscal_year_closings SET status='POSTED',approved_by=?,approved_at=now() WHERE id=?",
                finance.id(),
                closing);
        update("UPDATE fiscal_years SET status='CLOSED',closed_by=?,closed_at=now() WHERE id=?", finance.id(), year);
    }
}
