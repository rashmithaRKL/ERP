package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.accounting.AccountingRules.FINANCE;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Year-end close (V79, FINANCE and ADMIN): the fiscal years of the workspace with their status, the close checklist of a
 * year and its closing-journal preview.
 *
 * <p>A year is OPEN until a closing journal is prepared (CLOSING), CLOSED once another authorized person approved it
 * (the journal posts on the year's last day and no posting can be dated in the year any more) and REOPENED after an
 * administrator reversed the closing journal. Years nobody prepared have no row and are OPEN.
 *
 * <p><b>Checklist</b> (every check BLOCKING when it fails): the year has ended; earlier years with postings are closed;
 * every month of the year is a period closed from the V28 period-close checklist; no manual journal, write-off, refund or
 * supplier payment (including payment runs) dated in the year is in draft or awaiting approval; the trial balance at the
 * year end balances; the income and expense accounts to close and retained earnings can take postings.
 *
 * <p><b>Closing journal</b>: one line per postable income or expense account with a balance for the year (the movements
 * dated in the year, without earlier closing journals and their reversals), on the opposite side and for exactly that
 * balance, income accounts first, then expenses, each by code; then retained earnings for the result (credit for a
 * profit, debit for a loss). Amounts are the ledger's exact decimals, never rounded.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class YearEndQuery {
    static final String OK = "OK";
    static final String BLOCKING = "BLOCKING";

    static final String OPEN = "OPEN";
    static final String CLOSING = "CLOSING";
    static final String CLOSED = "CLOSED";
    static final String REOPENED = "REOPENED";

    /** A year that ended this many days ago and has postings but is not closed is an attention item. */
    static final int OVERDUE_DAYS = 60;

    static final String RETAINED_EARNINGS = "RETAINED_EARNINGS";
    static final String DRAFT_LABEL = "Draft — year not closed";
    private static final int MAX_YEARS = 30;
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);

    /**
     * Movements of year-end closing journals and their reversals: left out of a year's balances, profit and cash flow.
     * Expects the entry alias {@code e}.
     */
    static final String NOT_CLOSING =
            " NOT EXISTS (SELECT 1 FROM journal_entries c WHERE c.tenant_id=e.tenant_id AND in_company(c.company_id) AND c.source='CLOSING'"
                    + " AND (c.id=e.id OR c.id=e.reverses_entry_id)) ";

    private final Store s;
    private final AccountingQuery accounting;

    YearEndQuery(Store s, AccountingQuery accounting) {
        this.s = s;
        this.accounting = accounting;
    }

    /** The computed checklist of one year: its status, the checks and why it cannot be closed (empty = it can). */
    record Checklist(FiscalCalendar.Year year, String status, List<Map<String, Object>> checks, List<String> reasons) {
        long count(String state) {
            return checks.stream().filter(c -> state.equals(c.get("status"))).count();
        }
    }

    /** The closing journal of a year: its lines (retained earnings last) and totals. */
    record ClosingLines(
            List<Map<String, Object>> lines,
            BigDecimal income,
            BigDecimal expense,
            BigDecimal profit,
            BigDecimal debit,
            BigDecimal credit) {}

    // ------------------------------------------------------------------ endpoints

    /**
     * The fiscal years from the one of the earliest posting to the current one, newest first, each with its status,
     * dates, postings count, latest closing journal and whether it is overdue (ended more than {@value #OVERDUE_DAYS}
     * days ago with postings and not closed); the start month setting and whether it can still change.
     */
    public Map<String, Object> years(Actor a) {
        a.allow(FINANCE);
        int month = FiscalCalendar.startMonth(s, a.tenant());
        LocalDate today = Store.today();
        var current = FiscalCalendar.containing(today, month);
        var entries = entriesByYear(a, month);
        int first = current.key();
        for (int key : entries.keySet()) first = Math.min(first, key);
        for (var r : s.list(
                "SELECT start_date FROM fiscal_years WHERE tenant_id=? AND in_company(fiscal_years.company_id) AND EXTRACT(MONTH FROM start_date)=?",
                a.tenant(),
                month))
            first = Math.min(
                    first, LocalDate.parse(r.get("start_date").toString()).getYear());
        first = Math.max(first, current.key() - MAX_YEARS + 1);
        var rows = rows(a);
        var latest = latestClosings(a);
        Integer latestClosed = null;
        for (var r : rows.values())
            if (CLOSED.equals(r.get("status"))) {
                int key = LocalDate.parse(r.get("start_date").toString()).getYear();
                if (latestClosed == null || key > latestClosed) latestClosed = key;
            }
        var items = new ArrayList<Map<String, Object>>();
        for (int key = current.key(); key >= first; key--) {
            var y = FiscalCalendar.of(key, month);
            var row = rows.get(y.start());
            String status = row == null ? OPEN : str(row, "status");
            long count = entries.getOrDefault(key, 0L);
            long days = ChronoUnit.DAYS.between(y.end(), today);
            var item = new LinkedHashMap<String, Object>(y.toMap());
            item.put("status", status);
            item.put("current", key == current.key());
            item.put("ended", days >= 0);
            item.put("daysSinceEnd", days >= 0 ? days : null);
            item.put("entries", count);
            item.put("overdue", count > 0 && !CLOSED.equals(status) && days > OVERDUE_DAYS);
            item.put("draft", !CLOSED.equals(status));
            item.put("latestClosed", latestClosed != null && latestClosed == key);
            item.put("closedAt", row == null ? null : row.get("closed_at"));
            item.put("closedBy", row == null ? null : row.get("closed_by_name"));
            item.put("reopenedAt", row == null ? null : row.get("reopened_at"));
            item.put("reopenReason", row == null ? null : row.get("reopen_reason"));
            item.put("closing", row == null ? null : latest.get(str(row, "id")));
            items.add(item);
        }
        // MB-28a: the start month is one per workspace, so a closed year of any company locks it.
        var locked = s.list(
                "SELECT label FROM fiscal_years WHERE tenant_id=? AND status IN ('CLOSING','CLOSED') ORDER BY start_date LIMIT 1",
                a.tenant());
        var settings = new LinkedHashMap<String, Object>();
        settings.put("startMonth", month);
        settings.put("startMonthName", FiscalCalendar.monthName(month));
        settings.put("default", FiscalCalendar.DEFAULT_START_MONTH);
        settings.put("changeable", locked.isEmpty());
        settings.put("lockedBy", locked.isEmpty() ? null : locked.getFirst().get("label"));
        var out = new LinkedHashMap<String, Object>();
        out.put("today", today.toString());
        out.put("current", current.key());
        out.put("settings", settings);
        out.put("items", items);
        out.put("latestClosed", latestClosed);
        return out;
    }

    /**
     * One fiscal year: status, the close checklist ({@code checks}, {@code summary}, {@code reasons}), its closing
     * journals newest first and what the viewer may do ({@code actions}: prepare, approve, cancel, reopen, each with the
     * reason when not).
     */
    public Map<String, Object> year(Actor a, int key) {
        a.allow(FINANCE);
        var y = year(a.tenant(), key);
        var checklist = compute(a, y);
        var row = row(a, y);
        var history = s.list("""
                SELECT c.id,c.number,c.status,c.closing_date::text AS closing_date,c.income_total,c.expense_total,c.profit,
                       c.line_count,c.total_debit,c.note,c.entry_id,c.reversal_entry_id,
                       c.prepared_by,c.prepared_at,(SELECT name FROM users u WHERE u.id=c.prepared_by) AS prepared_by_name,
                       c.approved_at,(SELECT name FROM users u WHERE u.id=c.approved_by) AS approved_by_name,
                       c.cancelled_at,c.cancel_reason,(SELECT name FROM users u WHERE u.id=c.cancelled_by) AS cancelled_by_name,
                       c.reversed_at,c.reversal_reason,(SELECT name FROM users u WHERE u.id=c.reversed_by) AS reversed_by_name,
                       (SELECT reference FROM journal_entries e WHERE e.tenant_id=c.tenant_id AND in_company(e.company_id) AND e.id=c.entry_id) AS entry_reference
                FROM fiscal_year_closings c JOIN fiscal_years f ON f.tenant_id=c.tenant_id AND in_company(f.company_id) AND f.id=c.fiscal_year_id
                WHERE c.tenant_id=? AND in_company(c.company_id) AND f.start_date=?
                ORDER BY c.prepared_at DESC,c.number DESC""", a.tenant(), y.start());
        Map<String, Object> active = history.stream()
                .filter(c -> List.of("PENDING", "POSTED").contains(str(c, "status")))
                .findFirst()
                .orElse(null);
        var out = new LinkedHashMap<String, Object>(y.toMap());
        out.put("status", checklist.status());
        out.put("draft", !CLOSED.equals(checklist.status()));
        out.put("today", Store.today().toString());
        out.put("checks", checklist.checks());
        out.put(
                "summary",
                Map.of(
                        "ok",
                        checklist.count(OK),
                        "blocking",
                        checklist.count(BLOCKING),
                        "total",
                        checklist.checks().size()));
        out.put("reasons", checklist.reasons());
        out.put("closedAt", row == null ? null : row.get("closed_at"));
        out.put("closedBy", row == null ? null : row.get("closed_by_name"));
        out.put("reopenedAt", row == null ? null : row.get("reopened_at"));
        out.put("reopenedBy", row == null ? null : row.get("reopened_by_name"));
        out.put("reopenReason", row == null ? null : row.get("reopen_reason"));
        out.put("closing", active);
        out.put("history", history);
        out.put("actions", actions(a, y, checklist, active));
        return out;
    }

    /**
     * The closing journal of a year: the prepared (or posted) one when there is one, otherwise what preparing it now would
     * create ({@code prepared} false). {@code {key, label, end, status, prepared, number, closingStatus, retainedEarnings,
     * lines, totals}}.
     */
    public Map<String, Object> preview(Actor a, int key) {
        a.allow(FINANCE);
        var y = year(a.tenant(), key);
        String status = status(a, y);
        var stored = s.list("""
                SELECT c.* FROM fiscal_year_closings c JOIN fiscal_years f ON f.tenant_id=c.tenant_id AND in_company(f.company_id) AND f.id=c.fiscal_year_id
                WHERE c.tenant_id=? AND in_company(c.company_id) AND f.start_date=? AND c.status IN ('PENDING','POSTED')""", a.tenant(), y.start());
        var out = new LinkedHashMap<String, Object>(y.toMap());
        out.put("status", status);
        var re = s.list(
                "SELECT code,name,active,postable FROM gl_accounts WHERE tenant_id=? AND code=?",
                a.tenant(),
                RETAINED_EARNINGS);
        out.put("retainedEarnings", re.isEmpty() ? null : re.getFirst());
        if (!stored.isEmpty()) {
            var c = stored.getFirst();
            var lines = s.list("""
                    SELECT l.line_no,l.account,g.name,l.account_type,l.balance,l.debit,l.credit
                    FROM fiscal_year_closing_lines l JOIN gl_accounts g ON g.tenant_id=l.tenant_id AND g.code=l.account
                    WHERE l.tenant_id=? AND in_company(l.company_id) AND l.closing_id=? ORDER BY l.line_no""", a.tenant(), c.get("id"));
            out.put("prepared", true);
            out.put("number", c.get("number"));
            out.put("closingStatus", c.get("status"));
            out.put("lines", lines);
            out.put(
                    "totals",
                    totals(
                            dec(c.get("income_total")),
                            dec(c.get("expense_total")),
                            dec(c.get("profit")),
                            dec(c.get("total_debit")),
                            dec(c.get("total_credit")),
                            lines.size()));
        } else {
            var lines = closingLines(a, y);
            out.put("prepared", false);
            out.put("number", null);
            out.put("closingStatus", null);
            out.put("lines", lines.lines());
            out.put(
                    "totals",
                    totals(
                            lines.income(),
                            lines.expense(),
                            lines.profit(),
                            lines.debit(),
                            lines.credit(),
                            lines.lines().size()));
        }
        return out;
    }

    /**
     * Balance-sheet accounts with their cash-flow category: {@code category} as set (null = automatic) and {@code
     * effective}, the category the statement of cash flows uses ({@link #categories}).
     */
    public Map<String, Object> cashFlowCategories(Actor a) {
        a.allow(FINANCE);
        var chart = s.list("""
                SELECT id,code,name,type,contra,parent_id,postable,active,system,cash_flow_category
                FROM gl_accounts WHERE tenant_id=? ORDER BY code""", a.tenant());
        var effective = categories(a, chart);
        var items = new ArrayList<Map<String, Object>>();
        for (var r : chart) {
            if (List.of("INCOME", "EXPENSE").contains(str(r, "type"))) continue;
            var item = new LinkedHashMap<String, Object>(r);
            item.put("category", r.get("cash_flow_category"));
            item.remove("cash_flow_category");
            item.put("effective", effective.get(str(r, "id")));
            item.put("automatic", r.get("cash_flow_category") == null);
            items.add(item);
        }
        items.sort((x, y) -> {
            int t = TYPES.indexOf(str(x, "type")) - TYPES.indexOf(str(y, "type"));
            return t != 0 ? t : str(x, "code").compareTo(str(y, "code"));
        });
        return Map.of("items", items, "categories", CATEGORY_NAMES);
    }

    private static final List<String> TYPES = List.of("ASSET", "LIABILITY", "EQUITY");

    static final Map<String, String> CATEGORY_NAMES = orderedMap(
            "CASH", "Cash and cash equivalents",
            "OPERATING", "Operating (working capital)",
            "NON_CASH", "Non-cash item (operating adjustment)",
            "INVESTING", "Investing",
            "FINANCING", "Financing");

    // ------------------------------------------------------------------ checklist

    /** The fiscal year {@code key} of the tenant's calendar (400 outside 1900–2999). */
    FiscalCalendar.Year year(String tenant, int key) {
        if (key < 1900 || key > 2999)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a fiscal year between 1900 and 2999");
        return FiscalCalendar.of(key, FiscalCalendar.startMonth(s, tenant));
    }

    /** The stored row of a year ({@code fiscal_years}, with user names), or null while it was never prepared. */
    Map<String, Object> row(Actor a, FiscalCalendar.Year y) {
        var rows = s.list("""
                SELECT f.*,(SELECT name FROM users u WHERE u.id=f.closed_by) AS closed_by_name,
                       (SELECT name FROM users u WHERE u.id=f.reopened_by) AS reopened_by_name
                FROM fiscal_years f WHERE f.tenant_id=? AND in_company(f.company_id) AND f.start_date=?""", a.tenant(), y.start());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    String status(Actor a, FiscalCalendar.Year y) {
        var row = row(a, y);
        return row == null ? OPEN : str(row, "status");
    }

    /** The checks of a year as of now; {@code reasons} lists the failing ones (title: detail). */
    Checklist compute(Actor a, FiscalCalendar.Year y) {
        String tenant = a.tenant();
        LocalDate today = Store.today();
        var checks = new ArrayList<Map<String, Object>>();
        String yearPath = "/accounting?tab=year-end&year=";

        boolean ended = !y.end().isAfter(today);
        checks.add(check(
                "YEAR_ENDED",
                "The fiscal year has ended",
                ended,
                null,
                null,
                ended
                        ? "The year ended on " + y.end()
                        : "The year ends on " + y.end() + "; it can be closed from that day",
                null,
                null));

        int month = y.start().getMonthValue();
        var open = new ArrayList<String>();
        Integer firstOpen = null;
        var closed = new HashSet<LocalDate>();
        for (var r : s.list(
                "SELECT start_date FROM fiscal_years WHERE tenant_id=? AND in_company(fiscal_years.company_id) AND status='CLOSED'",
                tenant)) closed.add(LocalDate.parse(r.get("start_date").toString()));
        for (var e : entriesByYear(a, month).entrySet()) {
            if (e.getKey() >= y.key()) continue;
            var earlier = FiscalCalendar.of(e.getKey(), month);
            if (!closed.contains(earlier.start())) {
                open.add(earlier.label());
                if (firstOpen == null || e.getKey() < firstOpen) firstOpen = e.getKey();
            }
        }
        open.sort(String::compareTo);
        checks.add(check(
                "EARLIER_YEARS",
                "Earlier fiscal years are closed",
                open.isEmpty(),
                open.size(),
                null,
                open.isEmpty()
                        ? "No earlier fiscal year with postings is open"
                        : "Close fiscal year " + String.join(", ", open) + " first",
                open.isEmpty() ? null : yearPath + firstOpen,
                "Open fiscal year " + (open.isEmpty() ? "" : open.getFirst())));

        var closedMonths = new HashSet<LocalDate>();
        for (var r : s.list("""
                SELECT p.end_date FROM financial_periods p
                WHERE p.tenant_id=? AND in_company(p.company_id) AND p.closed AND p.end_date BETWEEN ? AND ?
                  AND EXISTS (SELECT 1 FROM period_closings c WHERE c.tenant_id=p.tenant_id AND in_company(c.company_id) AND c.period_end=p.end_date
                              AND c.closed_at>=p.closed_at)""", tenant, y.start(), y.end()))
            closedMonths.add(LocalDate.parse(r.get("end_date").toString()));
        var missing = new ArrayList<LocalDate>();
        for (LocalDate m = y.start(); m.isBefore(y.end()); m = m.plusMonths(1)) {
            LocalDate end = m.withDayOfMonth(m.lengthOfMonth());
            if (!closedMonths.contains(end)) missing.add(end);
        }
        checks.add(check(
                "MONTHS_CLOSED",
                "Every month is closed from the period-close checklist",
                missing.isEmpty(),
                missing.size(),
                null,
                missing.isEmpty()
                        ? "All 12 months are closed from the period-close checklist"
                        : missing.size() + (missing.size() == 1 ? " month is" : " months are")
                                + " not closed from the checklist: " + months(missing),
                missing.isEmpty() ? null : "/accounting?tab=period-close&period=" + missing.getFirst(),
                "Open the period-close checklist"));

        pending(
                checks,
                "JOURNALS_PENDING",
                "No manual journal is in draft or awaiting approval",
                s.one("""
                        SELECT COUNT(*) AS n,COALESCE(SUM(total_debit),0) AS amount FROM manual_journals
                        WHERE tenant_id=? AND in_company(manual_journals.company_id) AND status IN ('DRAFT','SUBMITTED') AND posting_date BETWEEN ? AND ?""", tenant, y.start(), y.end()),
                "manual journal",
                "/accounting?tab=journals&status=open",
                "Open manual journals");
        var customer = s.one("""
                SELECT COUNT(*) AS n,COALESCE(SUM(amount),0) AS amount FROM customer_write_offs
                WHERE tenant_id=? AND in_company(customer_write_offs.company_id) AND status IN ('DRAFT','SUBMITTED') AND write_off_date BETWEEN ? AND ?""", tenant, y.start(), y.end());
        var supplier = s.one("""
                SELECT COUNT(*) AS n,COALESCE(SUM(amount),0) AS amount FROM supplier_write_offs
                WHERE tenant_id=? AND in_company(supplier_write_offs.company_id) AND status IN ('DRAFT','SUBMITTED') AND write_off_date BETWEEN ? AND ?""", tenant, y.start(), y.end());
        long customerCount = ((Number) customer.get("n")).longValue();
        var writeOffs = new HashMap<String, Object>();
        writeOffs.put("n", customerCount + ((Number) supplier.get("n")).longValue());
        writeOffs.put("amount", dec(customer.get("amount")).add(dec(supplier.get("amount"))));
        pending(
                checks,
                "WRITE_OFFS_PENDING",
                "No write-off is in draft or awaiting approval",
                writeOffs,
                "write-off",
                customerCount > 0 ? "/receivables?tab=write-offs" : "/payables?tab=write-offs",
                customerCount > 0 ? "Open customer write-offs" : "Open supplier write-offs");
        var refunds = s.one("""
                SELECT (SELECT COUNT(*) FROM customer_refunds WHERE tenant_id=t.id AND in_company(customer_refunds.company_id) AND status NOT IN ('POSTED','REVERSED')
                          AND refund_date BETWEEN ? AND ?)
                     + (SELECT COUNT(*) FROM supplier_refunds WHERE tenant_id=t.id AND in_company(supplier_refunds.company_id) AND status NOT IN ('POSTED','REVERSED')
                          AND refund_date BETWEEN ? AND ?) AS n,
                       0 AS amount
                FROM tenants t WHERE t.id=?""", y.start(), y.end(), y.start(), y.end(), tenant);
        pending(
                checks,
                "REFUNDS_PENDING",
                "No refund is awaiting approval",
                refunds,
                "refund",
                "/receivables?tab=refunds",
                "Open refunds");
        pending(
                checks,
                "PAYMENTS_PENDING",
                "No supplier payment or payment run is in draft or awaiting approval",
                s.one("""
                        SELECT COUNT(*) AS n,COALESCE(SUM(amount),0) AS amount FROM supplier_payments
                        WHERE tenant_id=? AND in_company(supplier_payments.company_id) AND status IN ('DRAFT','SUBMITTED') AND payment_date BETWEEN ? AND ?""", tenant, y.start(), y.end()),
                "supplier payment",
                "/payables?tab=payments",
                "Open supplier payments");

        var trial = accounting.trialBalance(a, null, y.end().toString(), false);
        boolean balanced = Boolean.TRUE.equals(trial.get("balanced"));
        @SuppressWarnings("unchecked")
        var tb = (Map<String, Object>) trial.get("totals");
        BigDecimal difference = dec(tb.get("closing_debit")).subtract(dec(tb.get("closing_credit")));
        checks.add(check(
                "TRIAL_BALANCE",
                "The trial balance balances",
                balanced,
                null,
                difference,
                balanced
                        ? "Debits equal credits at " + y.end()
                        : "Debits and credits differ by Rs. " + PeriodCloseQuery.rupees(difference.abs()) + " at "
                                + y.end(),
                "/accounting?tab=trial-balance&to=" + y.end(),
                "Open the trial balance"));

        var blocked = s.list("""
                SELECT g.code FROM gl_accounts g
                WHERE g.tenant_id=? AND g.type IN ('INCOME','EXPENSE') AND NOT (g.active AND g.postable)
                  AND EXISTS (SELECT 1 FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                              WHERE l.tenant_id=g.tenant_id AND in_company(l.company_id) AND l.account=g.code AND e.posting_date BETWEEN ? AND ? AND""" + NOT_CLOSING + """
                              GROUP BY l.account HAVING SUM(l.debit-l.credit)<>0)
                ORDER BY g.code""", tenant, y.start(), y.end());
        var problems = new ArrayList<String>();
        for (var r : blocked) problems.add(str(r, "code"));
        var re = s.list(
                "SELECT active,postable,type FROM gl_accounts WHERE tenant_id=? AND code=?", tenant, RETAINED_EARNINGS);
        boolean reOk = !re.isEmpty()
                && Boolean.TRUE.equals(re.getFirst().get("active"))
                && Boolean.TRUE.equals(re.getFirst().get("postable"))
                && "EQUITY".equals(re.getFirst().get("type"));
        if (!reOk) problems.add(RETAINED_EARNINGS);
        checks.add(check(
                "ACCOUNTS_POSTABLE",
                "The accounts to close can take the closing journal",
                problems.isEmpty(),
                problems.size(),
                null,
                problems.isEmpty()
                        ? "Every income and expense account with a balance and retained earnings is active"
                        : "Inactive or header accounts: " + String.join(", ", problems),
                problems.isEmpty() ? null : "/accounting?tab=chart",
                "Open the chart of accounts"));

        var reasons = new ArrayList<String>();
        for (var c : checks) if (BLOCKING.equals(c.get("status"))) reasons.add(c.get("title") + ": " + c.get("detail"));
        return new Checklist(y, status(a, y), checks, reasons);
    }

    /** The closing journal the ledger gives for a year now (see the class comment). */
    ClosingLines closingLines(Actor a, FiscalCalendar.Year y) {
        var rows = s.list("""
                SELECT g.code,g.name,g.type,SUM(l.debit-l.credit) AS balance
                FROM journal_lines l
                JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                JOIN gl_accounts g ON g.tenant_id=l.tenant_id AND g.code=l.account
                WHERE l.tenant_id=? AND in_company(l.company_id) AND e.posting_date BETWEEN ? AND ? AND g.type IN ('INCOME','EXPENSE') AND""" + NOT_CLOSING + """

                GROUP BY g.code,g.name,g.type
                HAVING SUM(l.debit-l.credit)<>0
                ORDER BY CASE g.type WHEN 'INCOME' THEN 0 ELSE 1 END,g.code""", a.tenant(), y.start(), y.end());
        var lines = new ArrayList<Map<String, Object>>();
        BigDecimal income = BigDecimal.ZERO;
        BigDecimal expense = BigDecimal.ZERO;
        BigDecimal net = BigDecimal.ZERO;
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        for (var r : rows) {
            BigDecimal balance = dec(r.get("balance"));
            BigDecimal dr = balance.signum() < 0 ? balance.negate() : BigDecimal.ZERO;
            BigDecimal cr = balance.signum() > 0 ? balance : BigDecimal.ZERO;
            lines.add(line(lines.size() + 1, str(r, "code"), str(r, "name"), str(r, "type"), balance, dr, cr));
            if ("INCOME".equals(r.get("type"))) income = income.subtract(balance);
            else expense = expense.add(balance);
            net = net.add(balance);
            debit = debit.add(dr);
            credit = credit.add(cr);
        }
        if (net.signum() != 0) {
            var re = s.list("SELECT name FROM gl_accounts WHERE tenant_id=? AND code=?", a.tenant(), RETAINED_EARNINGS);
            BigDecimal dr = net.signum() > 0 ? net : BigDecimal.ZERO;
            BigDecimal cr = net.signum() < 0 ? net.negate() : BigDecimal.ZERO;
            lines.add(line(
                    lines.size() + 1,
                    RETAINED_EARNINGS,
                    re.isEmpty() ? "Retained earnings" : str(re.getFirst(), "name"),
                    "EQUITY",
                    net,
                    dr,
                    cr));
            debit = debit.add(dr);
            credit = credit.add(cr);
        }
        return new ClosingLines(lines, income, expense, income.subtract(expense), debit, credit);
    }

    /** Number of journal entries per fiscal-year key ({@code month} = start month). */
    Map<Integer, Long> entriesByYear(Actor a, int month) {
        var out = new java.util.TreeMap<Integer, Long>();
        for (var r : s.list("""
                SELECT EXTRACT(YEAR FROM (posting_date - make_interval(months => ?)))::int AS key,COUNT(*) AS n
                FROM journal_entries WHERE tenant_id=? AND in_company(journal_entries.company_id) GROUP BY 1""", month - 1, a.tenant()))
            out.put(((Number) r.get("key")).intValue(), ((Number) r.get("n")).longValue());
        return out;
    }

    /**
     * The effective cash-flow category of every account of {@code chart} (rows with id, code, type, contra, parent_id,
     * cash_flow_category) by id: the account's own category; else CASH for the cash-book accounts (BANK, CASH, the
     * accounts below them and the asset accounts grouped with them under a non-top-level header, as in V28); else
     * NON_CASH for a contra asset; else the nearest header's category; else OPERATING for assets and liabilities and
     * FINANCING for equity. Income and expense accounts have none.
     */
    Map<String, String> categories(Actor a, List<Map<String, Object>> chart) {
        var byId = new HashMap<String, Map<String, Object>>();
        for (var r : chart) byId.put(str(r, "id"), r);
        Set<String> cash = cashBook(a);
        var out = new HashMap<String, String>();
        for (var r : chart) {
            String type = str(r, "type");
            if (!TYPES.contains(type)) continue;
            String category = (String) r.get("cash_flow_category");
            if (category == null && cash.contains(str(r, "id"))) category = "CASH";
            if (category == null && "ASSET".equals(type) && Boolean.TRUE.equals(r.get("contra"))) category = "NON_CASH";
            var parent = r.get("parent_id");
            int guard = 0;
            while (category == null && parent != null && guard++ < 50) {
                var p = byId.get(parent.toString());
                if (p == null) break;
                category = (String) p.get("cash_flow_category");
                parent = p.get("parent_id");
            }
            if (category == null) category = "EQUITY".equals(type) ? "FINANCING" : "OPERATING";
            out.put(str(r, "id"), category);
        }
        return out;
    }

    /**
     * Ids of the cash-book asset accounts (V28 structure, active or not): BANK, CASH, the accounts below them and the
     * accounts grouped with them under a header that is not top-level.
     */
    Set<String> cashBook(Actor a) {
        Set<String> cash = new HashSet<>();
        for (var r : s.list("""
                WITH RECURSIVE base AS (
                    SELECT id,parent_id FROM gl_accounts WHERE tenant_id=? AND code IN ('BANK','CASH')),
                groups AS (
                    SELECT id FROM base
                    UNION
                    SELECT p.id FROM base b JOIN gl_accounts p ON p.tenant_id=? AND p.id=b.parent_id
                    WHERE p.parent_id IS NOT NULL),
                tree(id) AS (
                    SELECT id FROM groups
                    UNION
                    SELECT g.id FROM gl_accounts g JOIN tree ON g.tenant_id=? AND g.parent_id=tree.id)
                SELECT g.id FROM gl_accounts g WHERE g.tenant_id=? AND g.id IN (SELECT id FROM tree) AND g.type='ASSET'""", a.tenant(), a.tenant(), a.tenant(), a.tenant())) cash.add(str(r, "id"));
        return cash;
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> actions(
            Actor a, FiscalCalendar.Year y, Checklist checklist, Map<String, Object> active) {
        String status = checklist.status();
        boolean finance = a.role().equals("ADMIN") || a.role().equals("FINANCE");
        var out = new LinkedHashMap<String, Object>();
        String prepare = null;
        if (!finance) prepare = "Only finance and administrators close fiscal years";
        else if (CLOSING.equals(status)) prepare = "The closing journal is awaiting approval";
        else if (CLOSED.equals(status)) prepare = "The fiscal year is closed";
        else if (!checklist.reasons().isEmpty()) prepare = "Resolve the blocking checks first";
        out.put("canPrepare", prepare == null);
        out.put("prepareBlocked", prepare);
        String approve = null;
        if (!CLOSING.equals(status) || active == null) approve = "No closing journal is awaiting approval";
        else if (!finance) approve = "Only finance and administrators approve closing journals";
        else if (a.id().equals(active.get("prepared_by")))
            approve = "You prepared this closing journal; a different authorized person must approve it";
        out.put("canApprove", approve == null);
        out.put("approveBlocked", approve);
        out.put("canCancel", finance && CLOSING.equals(status));
        String reopen = null;
        if (!"ADMIN".equals(a.role())) reopen = "Only an administrator can reopen a fiscal year";
        else if (!CLOSED.equals(status)) reopen = "The fiscal year is not closed";
        else {
            var later = s.list(
                    "SELECT label,status FROM fiscal_years WHERE tenant_id=? AND in_company(fiscal_years.company_id) AND start_date>? AND status IN ('CLOSING','CLOSED') ORDER BY start_date LIMIT 1",
                    a.tenant(),
                    y.start());
            if (!later.isEmpty())
                reopen = "Fiscal year " + later.getFirst().get("label") + " is "
                        + (CLOSED.equals(later.getFirst().get("status")) ? "closed" : "being closed")
                        + "; only the most recent closed year can be reopened";
        }
        out.put("canReopen", reopen == null);
        out.put("reopenBlocked", reopen);
        return out;
    }

    private Map<LocalDate, Map<String, Object>> rows(Actor a) {
        var out = new HashMap<LocalDate, Map<String, Object>>();
        for (var r : s.list("""
                SELECT f.*,(SELECT name FROM users u WHERE u.id=f.closed_by) AS closed_by_name
                FROM fiscal_years f WHERE f.tenant_id=? AND in_company(f.company_id)""", a.tenant()))
            out.put(LocalDate.parse(r.get("start_date").toString()), r);
        return out;
    }

    /** The newest closing journal of every year row, by fiscal_years id. */
    private Map<String, Map<String, Object>> latestClosings(Actor a) {
        var out = new HashMap<String, Map<String, Object>>();
        for (var r : s.list("""
                SELECT DISTINCT ON (c.fiscal_year_id) c.fiscal_year_id,c.id,c.number,c.status,c.profit,c.prepared_at,c.prepared_by,
                       (SELECT name FROM users u WHERE u.id=c.prepared_by) AS prepared_by_name,c.approved_at,
                       (SELECT name FROM users u WHERE u.id=c.approved_by) AS approved_by_name
                FROM fiscal_year_closings c WHERE c.tenant_id=? AND in_company(c.company_id)
                ORDER BY c.fiscal_year_id,c.prepared_at DESC,c.number DESC""", a.tenant())) out.put(str(r, "fiscal_year_id"), r);
        return out;
    }

    private static void pending(
            List<Map<String, Object>> checks,
            String code,
            String title,
            Map<String, Object> row,
            String noun,
            String path,
            String linkLabel) {
        long n = ((Number) row.get("n")).longValue();
        BigDecimal amount = dec(row.get("amount"));
        checks.add(check(
                code,
                title,
                n == 0,
                n,
                n == 0 ? null : amount,
                n == 0
                        ? "None dated in the year"
                        : n + " " + noun + (n == 1 ? " is" : "s are") + " dated in the year and not posted"
                                + (amount.signum() == 0 ? "" : " (Rs. " + PeriodCloseQuery.rupees(amount) + ")"),
                n == 0 ? null : path,
                linkLabel));
    }

    private static Map<String, Object> check(
            String code,
            String title,
            boolean ok,
            Object count,
            BigDecimal amount,
            String detail,
            String path,
            String linkLabel) {
        var out = new LinkedHashMap<String, Object>();
        out.put("code", code);
        out.put("title", title);
        out.put("status", ok ? OK : BLOCKING);
        out.put("count", count);
        out.put("amount", amount);
        out.put("detail", detail);
        out.put("link", path == null ? null : Map.of("path", path, "label", linkLabel));
        return out;
    }

    private static Map<String, Object> line(
            int no, String account, String name, String type, BigDecimal balance, BigDecimal debit, BigDecimal credit) {
        var out = new LinkedHashMap<String, Object>();
        out.put("line_no", no);
        out.put("account", account);
        out.put("name", name);
        out.put("account_type", type);
        out.put("balance", balance);
        out.put("debit", debit);
        out.put("credit", credit);
        return out;
    }

    private static Map<String, Object> totals(
            BigDecimal income, BigDecimal expense, BigDecimal profit, BigDecimal debit, BigDecimal credit, int lines) {
        var out = new LinkedHashMap<String, Object>();
        out.put("income", income);
        out.put("expense", expense);
        out.put("profit", profit);
        out.put("debit", debit);
        out.put("credit", credit);
        out.put("lines", lines);
        return out;
    }

    private static String months(List<LocalDate> ends) {
        var names = new ArrayList<String>();
        for (int i = 0; i < Math.min(3, ends.size()); i++) names.add(ends.get(i).format(MONTH));
        return String.join(", ", names) + (ends.size() > 3 ? " and " + (ends.size() - 3) + " more" : "");
    }

    private static Map<String, String> orderedMap(String... pairs) {
        var out = new LinkedHashMap<String, String>();
        for (int i = 0; i < pairs.length; i += 2) out.put(pairs[i], pairs[i + 1]);
        return out;
    }
}
