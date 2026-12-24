package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.accounting.AccountingRules.FINANCE;
import static lk.dexlanka.erp.accounting.AccountingRules.amount;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.admin.ApprovalPolicyService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

/**
 * Year-end close commands (V79). Each runs once per {@code Idempotency-Key} under the tenant lock, writes an audit entry
 * (and its outbox event) in the same transaction and returns the year's new state.
 *
 * <ul>
 *   <li><b>settings</b> (FINANCE, ADMIN): the fiscal-year start month; refused while a year is closed or being closed.
 *   <li><b>prepare</b> (FINANCE, ADMIN): 409 with {@code reasons} while a check of the close checklist fails; otherwise
 *       records the closing journal (PENDING, with its lines and the checks as they were) and the year becomes CLOSING.
 *   <li><b>approve</b> (FINANCE, ADMIN; never the person who prepared it, ADMIN included: 409 "A different authorized
 *       person must approve this document"): the checklist must still pass and the ledger still give the same lines;
 *       the closing journal posts (source CLOSING, on the year's last day), the year is CLOSED and locked.
 *   <li><b>cancel</b> (FINANCE, ADMIN, with a reason): the prepared journal is cancelled and the year is open again.
 *   <li><b>reopen</b> (ADMIN only, with a reason): only the most recent closed year and only while the next year is
 *       neither closed nor being closed; the closing journal is reversed (on the year's last day) and the year becomes
 *       REOPENED. Closing it again prepares a new closing journal.
 *   <li><b>cash-flow category</b> (FINANCE, ADMIN): of a balance-sheet account ({@code AUTO} = the automatic default).
 * </ul>
 */
@Service
public class YearEndService {
    private final Store s;
    private final YearEndQuery query;
    private final ReversalService reversals;

    YearEndService(Store s, YearEndQuery query, ReversalService reversals) {
        this.s = s;
        this.query = query;
        this.reversals = reversals;
    }

    @Transactional
    public Map<String, Object> settings(Actor a, YearEndCommands.Settings c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "fiscal-year-settings", c, () -> {
            int before = FiscalCalendar.startMonth(s, a.tenant());
            int month = c.startMonth();
            var out = new LinkedHashMap<String, Object>();
            out.put("startMonth", month);
            out.put("startMonthName", FiscalCalendar.monthName(month));
            out.put("changed", month != before);
            if (month == before) return out;
            // MB-28a: the start month is one per workspace, so a closed year of any company locks it.
            var locked = s.list(
                    "SELECT label FROM fiscal_years WHERE tenant_id=? AND status IN ('CLOSING','CLOSED') ORDER BY start_date LIMIT 1",
                    a.tenant());
            require(
                    locked.isEmpty(),
                    "The fiscal-year start month cannot change while fiscal year "
                            + locked.stream()
                                    .findFirst()
                                    .map(r -> str(r, "label"))
                                    .orElse("")
                            + " is closed or being closed");
            s.db().update("""
                            INSERT INTO fiscal_year_settings(tenant_id,start_month,updated_by) VALUES(?,?,?)
                            ON CONFLICT (tenant_id) DO UPDATE SET start_month=EXCLUDED.start_month,updated_by=EXCLUDED.updated_by,updated_at=now()""", a.tenant(), month, a.id());
            s.audit(
                    a,
                    "FISCAL_YEAR_START_CHANGED",
                    "Fiscal year",
                    "Fiscal years start in " + FiscalCalendar.monthName(month) + " (was "
                            + FiscalCalendar.monthName(before) + ")",
                    "FISCAL_YEAR_SETTINGS",
                    a.tenant(),
                    Map.of("start_month", before),
                    Map.of("start_month", month));
            return out;
        });
    }

    @Transactional
    public Map<String, Object> prepare(Actor a, int year, YearEndCommands.Prepare c, String key) {
        a.allow(FINANCE);
        var y = query.year(a.tenant(), year);
        return s.once(a, key, "fiscal-year-prepare:" + y.key(), c, () -> {
            var row = query.row(a, y);
            String status = row == null ? YearEndQuery.OPEN : str(row, "status");
            require(
                    !YearEndQuery.CLOSING.equals(status),
                    "The closing journal of fiscal year " + y.label() + " is already awaiting approval");
            require(!YearEndQuery.CLOSED.equals(status), "Fiscal year " + y.label() + " is already closed");
            var checklist = query.compute(a, y);
            refuse(y, checklist, "cannot be closed yet");
            var lines = query.closingLines(a, y);
            String yearId;
            if (row == null) {
                yearId = Store.id();
                s.db().update(
                                "INSERT INTO fiscal_years(id,tenant_id,label,start_date,end_date) VALUES(?,?,?,?,?)",
                                yearId,
                                a.tenant(),
                                y.label(),
                                y.start(),
                                y.end());
            } else yearId = str(row, "id");
            long earlier = ((Number) s.one(
                                    "SELECT COUNT(*) AS n FROM fiscal_year_closings WHERE tenant_id=? AND in_company(fiscal_year_closings.company_id) AND fiscal_year_id=?",
                                    a.tenant(),
                                    yearId)
                            .get("n"))
                    .longValue();
            String number = "YE-" + y.label().replace('/', '-') + (earlier == 0 ? "" : "-" + (earlier + 1));
            String note = c.note() == null ? "" : c.note().strip();
            String id = Store.id();
            s.db().update(
                            """
                            INSERT INTO fiscal_year_closings(id,tenant_id,fiscal_year_id,number,closing_date,retained_earnings_account,
                              income_total,expense_total,profit,line_count,total_debit,total_credit,checks,note,prepared_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?)""",
                            id,
                            a.tenant(),
                            yearId,
                            number,
                            y.end(),
                            YearEndQuery.RETAINED_EARNINGS,
                            lines.income(),
                            lines.expense(),
                            lines.profit(),
                            lines.lines().size(),
                            lines.debit(),
                            lines.credit(),
                            s.encode(checklist.checks()),
                            note,
                            a.id());
            for (var l : lines.lines())
                s.db().update(
                                """
                                INSERT INTO fiscal_year_closing_lines(id,tenant_id,closing_id,line_no,account,account_type,balance,debit,credit)
                                VALUES(?,?,?,?,?,?,?,?,?)""",
                                Store.id(),
                                a.tenant(),
                                id,
                                l.get("line_no"),
                                l.get("account"),
                                l.get("account_type"),
                                l.get("balance"),
                                l.get("debit"),
                                l.get("credit"));
            s.db().update(
                            "UPDATE fiscal_years SET status='CLOSING',updated_at=now() WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            yearId);
            s.audit(
                    a,
                    "FISCAL_YEAR_CLOSE_PREPARED",
                    number,
                    "Closing journal of fiscal year " + y.label() + " prepared: "
                            + lines.lines().size() + " lines, " + result(lines.profit()) + " to retained earnings"
                            + (note.isEmpty() ? "" : " · " + note),
                    "FISCAL_YEAR",
                    y.label());
            return result(a, y, number, id);
        });
    }

    @Transactional
    public Map<String, Object> approve(Actor a, int year, String key) {
        a.allow(FINANCE);
        var y = query.year(a.tenant(), year);
        return s.once(a, key, "fiscal-year-approve:" + y.key(), Map.of(), () -> {
            var closing = pending(a, y);
            // The rule and the message of every independent approval (V22/V24): never the preparer, ADMIN included.
            new ApprovalPolicyService.Decision(
                            "FISCAL_YEAR_CLOSE", true, null, List.of("FINANCE"), str(closing, "prepared_by"))
                    .requireApprover(a);
            var checklist = query.compute(a, y);
            refuse(y, checklist, "cannot be closed");
            var lines = query.closingLines(a, y);
            var stored = s.list(
                    "SELECT account,debit,credit FROM fiscal_year_closing_lines WHERE tenant_id=? AND in_company(fiscal_year_closing_lines.company_id) AND closing_id=? ORDER BY line_no",
                    a.tenant(),
                    closing.get("id"));
            require(
                    same(stored, lines.lines()),
                    "The ledger of fiscal year " + y.label() + " changed since closing journal " + closing.get("number")
                            + " was prepared; cancel it and prepare a new one");
            String entry = null;
            if (!lines.lines().isEmpty()) {
                var journal = new ArrayList<Store.JournalLine>();
                for (var l : lines.lines())
                    journal.add(new Store.JournalLine(
                            str(l, "account"),
                            dec(l.get("debit")),
                            dec(l.get("credit")),
                            "Close fiscal year " + y.label() + " to retained earnings"));
                entry = s.journal(
                        a,
                        str(closing, "number"),
                        "Year-end closing journal of fiscal year " + y.label(),
                        y.end(),
                        Store.CLOSING,
                        null,
                        journal);
            }
            s.db().update(
                            "UPDATE fiscal_year_closings SET status='POSTED',approved_by=?,approved_at=now(),entry_id=? WHERE tenant_id=? AND id=?",
                            a.id(),
                            entry,
                            a.tenant(),
                            closing.get("id"));
            s.db().update(
                            "UPDATE fiscal_years SET status='CLOSED',closed_by=?,closed_at=now(),updated_at=now() WHERE tenant_id=? AND start_date=?",
                            a.id(),
                            a.tenant(),
                            y.start());
            s.audit(
                    a,
                    "FISCAL_YEAR_CLOSED",
                    str(closing, "number"),
                    "Fiscal year " + y.label() + " closed: closing journal posted on " + y.end() + " ("
                            + result(lines.profit()) + " to retained earnings); no posting can be dated "
                            + y.start() + " to " + y.end() + " any more",
                    "FISCAL_YEAR",
                    y.label(),
                    Map.of("status", "CLOSING"),
                    Map.of("status", YearEndQuery.CLOSED));
            return result(a, y, str(closing, "number"), str(closing, "id"));
        });
    }

    @Transactional
    public Map<String, Object> cancel(Actor a, int year, YearEndCommands.Reason c, String key) {
        a.allow(FINANCE);
        var y = query.year(a.tenant(), year);
        return s.once(a, key, "fiscal-year-cancel:" + y.key(), c, () -> {
            var closing = pending(a, y);
            String reason = c.reason().strip();
            s.db().update(
                            "UPDATE fiscal_year_closings SET status='CANCELLED',cancelled_by=?,cancelled_at=now(),cancel_reason=? WHERE tenant_id=? AND id=?",
                            a.id(),
                            reason,
                            a.tenant(),
                            closing.get("id"));
            s.db().update("""
                            UPDATE fiscal_years SET status=CASE WHEN reopened_at IS NULL THEN 'OPEN' ELSE 'REOPENED' END,updated_at=now()
                            WHERE tenant_id=? AND start_date=?""", a.tenant(), y.start());
            s.audit(
                    a,
                    "FISCAL_YEAR_CLOSE_CANCELLED",
                    str(closing, "number"),
                    "Closing journal of fiscal year " + y.label() + " cancelled: " + reason,
                    "FISCAL_YEAR",
                    y.label());
            return result(a, y, str(closing, "number"), str(closing, "id"));
        });
    }

    @Transactional
    public Map<String, Object> reopen(Actor a, int year, YearEndCommands.Reason c, String key) {
        a.allow(); // ADMIN only
        var y = query.year(a.tenant(), year);
        return s.once(a, key, "fiscal-year-reopen:" + y.key(), c, () -> {
            var row = query.row(a, y);
            require(
                    row != null && YearEndQuery.CLOSED.equals(row.get("status")),
                    "Fiscal year " + y.label() + " is not closed");
            var later = s.list(
                    "SELECT label,status FROM fiscal_years WHERE tenant_id=? AND in_company(fiscal_years.company_id) AND start_date>? AND status IN ('CLOSING','CLOSED') ORDER BY start_date LIMIT 1",
                    a.tenant(),
                    y.start());
            require(
                    later.isEmpty(),
                    "Fiscal year "
                            + later.stream()
                                    .findFirst()
                                    .map(r -> str(r, "label") + " is "
                                            + (YearEndQuery.CLOSED.equals(r.get("status")) ? "closed" : "being closed"))
                                    .orElse("")
                            + "; only the most recent closed year can be reopened");
            var closing = s.one(
                    "SELECT * FROM fiscal_year_closings WHERE tenant_id=? AND in_company(fiscal_year_closings.company_id) AND fiscal_year_id=? AND status='POSTED' FOR UPDATE",
                    a.tenant(),
                    row.get("id"));
            String reason = c.reason().strip();
            // First the year: the reversal is dated in it, and nothing posts into a closed year.
            s.db().update(
                            "UPDATE fiscal_years SET status='REOPENED',reopened_by=?,reopened_at=now(),reopen_reason=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            reason,
                            a.tenant(),
                            row.get("id"));
            String reversal = null;
            if (closing.get("entry_id") != null)
                reversal = str(
                        reversals.reverseClosing(
                                a,
                                str(closing, "entry_id"),
                                y.end(),
                                "fiscal year " + y.label() + " reopened: " + reason),
                        "id");
            s.db().update("""
                            UPDATE fiscal_year_closings SET status='REVERSED',reversed_by=?,reversed_at=now(),reversal_reason=?,reversal_entry_id=?
                            WHERE tenant_id=? AND id=?""", a.id(), reason, reversal, a.tenant(), closing.get("id"));
            s.audit(
                    a,
                    "FISCAL_YEAR_REOPENED",
                    str(closing, "number"),
                    "Fiscal year " + y.label() + " reopened"
                            + (reversal == null ? "" : "; closing journal reversed on " + y.end()) + ": " + reason,
                    "FISCAL_YEAR",
                    y.label(),
                    Map.of("status", YearEndQuery.CLOSED),
                    Map.of("status", "REOPENED", "reopen_reason", reason));
            return result(a, y, str(closing, "number"), str(closing, "id"));
        });
    }

    @Transactional
    public Map<String, Object> cashFlowCategory(Actor a, String accountId, YearEndCommands.CashFlow c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "account-cash-flow:" + accountId, c, () -> {
            var account = s.one(
                    "SELECT id,code,name,type,cash_flow_category FROM gl_accounts WHERE tenant_id=? AND id=? FOR UPDATE",
                    a.tenant(),
                    accountId);
            require(
                    !List.of("INCOME", "EXPENSE").contains(str(account, "type")),
                    "Income and expense accounts have no cash-flow category: together they are the profit for the year");
            String category = "AUTO".equals(c.category()) ? null : c.category();
            Object before = account.get("cash_flow_category");
            var out = new LinkedHashMap<String, Object>();
            out.put("id", accountId);
            out.put("code", account.get("code"));
            out.put("category", category);
            if (java.util.Objects.equals(before, category)) return out;
            s.db().update(
                            "UPDATE gl_accounts SET cash_flow_category=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            category,
                            a.id(),
                            a.tenant(),
                            accountId);
            s.audit(
                    a,
                    "ACCOUNT_CASH_FLOW_CATEGORY_SET",
                    str(account, "code"),
                    "Cash-flow category " + name(category) + " (was " + name((String) before) + ")",
                    "GL_ACCOUNT",
                    accountId,
                    Store.values("cash_flow_category", before),
                    Store.values("cash_flow_category", category));
            return out;
        });
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> pending(Actor a, FiscalCalendar.Year y) {
        var rows = s.list("""
                SELECT c.* FROM fiscal_year_closings c JOIN fiscal_years f ON f.tenant_id=c.tenant_id AND in_company(f.company_id) AND f.id=c.fiscal_year_id
                WHERE c.tenant_id=? AND in_company(c.company_id) AND f.start_date=? AND c.status='PENDING' FOR UPDATE OF c""", a.tenant(), y.start());
        require(!rows.isEmpty(), "No closing journal of fiscal year " + y.label() + " is awaiting approval");
        return rows.getFirst();
    }

    /** 409 with the checklist's reasons when a check fails. */
    private static void refuse(FiscalCalendar.Year y, YearEndQuery.Checklist checklist, String what) {
        if (checklist.reasons().isEmpty()) return;
        var problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                "Fiscal year " + y.label() + " " + what + ": " + String.join("; ", checklist.reasons()));
        problem.setProperty("reasons", checklist.reasons());
        throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    private static boolean same(List<Map<String, Object>> stored, List<Map<String, Object>> computed) {
        if (stored.size() != computed.size()) return false;
        for (int i = 0; i < stored.size(); i++) {
            var x = stored.get(i);
            var y = computed.get(i);
            if (!str(x, "account").equals(str(y, "account"))
                    || dec(x.get("debit")).compareTo(dec(y.get("debit"))) != 0
                    || dec(x.get("credit")).compareTo(dec(y.get("credit"))) != 0) return false;
        }
        return true;
    }

    private Map<String, Object> result(Actor a, FiscalCalendar.Year y, String number, String closingId) {
        var out = new LinkedHashMap<String, Object>(y.toMap());
        out.put("status", query.status(a, y));
        out.put("number", number);
        out.put("closingId", closingId);
        return out;
    }

    private static String result(BigDecimal profit) {
        return profit.signum() >= 0 ? "profit Rs. " + amount(profit) : "loss Rs. " + amount(profit.negate());
    }

    private static String name(String category) {
        return category == null ? "automatic" : YearEndQuery.CATEGORY_NAMES.getOrDefault(category, category);
    }
}
