package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.accounting.AccountingRules.FINANCE;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The period-close checklist (V28, FINANCE and ADMIN): for an accounting period (identified by its end date; it starts
 * the day after the previous period's end) the computed checks, each OK, WARNING or BLOCKING with a count or amount and
 * a link to the screen that fixes it, and the manual sign-off tasks with who ticked them and when.
 *
 * <p><b>Blocking</b> (closing from the checklist is refused): the period cannot be closed yet (its end date is not
 * reached, an earlier reopened period is still open, or it is already closed); the trial balance does not balance; the
 * receivables subledger differs from ACCOUNTS_RECEIVABLE less CUSTOMER_ADVANCES; the payables subledger differs from
 * ACCOUNTS_PAYABLE or its open advances from SUPPLIER_ADVANCES; the stock valuation differs from RAW_INVENTORY plus
 * FG_INVENTORY; manual journals or supplier payments dated in the period are awaiting approval (they are queued to post
 * into the period and could no longer be approved once it is closed).
 *
 * <p><b>Warning</b> (shown, accepted on close and kept on the closing record): drafts dated in the period (manual
 * journals, supplier payments, customer invoices: still being prepared, they cannot post into a closed period and need
 * a date in an open one), deliveries not yet invoiced at the period end, goods received not invoiced (GRNI), unapplied
 * customer and supplier advances, and accounts flagged for review that carry a balance.
 *
 * <p>Every check is as of the period end and on the ledger's dates: the subledgers are rebuilt from their documents
 * with the date each document posted on, so that a reconciliation that holds today also holds for any earlier end
 * date.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class PeriodCloseQuery {
    static final String OK = "OK";
    static final String WARNING = "WARNING";
    static final String BLOCKING = "BLOCKING";

    private static final List<String> CONTROL_ACCOUNTS = List.of(
            "ACCOUNTS_RECEIVABLE",
            "CUSTOMER_ADVANCES",
            "ACCOUNTS_PAYABLE",
            "SUPPLIER_ADVANCES",
            "GRNI",
            "RAW_INVENTORY",
            "FG_INVENTORY",
            "WIP",
            "REWORK_WIP");

    private final Store s;
    private final AccountingQuery accounting;
    private final NamedParameterJdbcTemplate named;

    PeriodCloseQuery(Store s, AccountingQuery accounting) {
        this.s = s;
        this.accounting = accounting;
        this.named = new NamedParameterJdbcTemplate(s.db());
    }

    /** A period by its end date: where it starts, whether it is open, reopened or closed, and what came before it. */
    record Period(
            LocalDate end,
            LocalDate start,
            String status,
            LocalDate latestClosed,
            LocalDate reopenedEarlier,
            LocalDate coveredBy,
            LocalDate today,
            Map<String, Object> row) {
        boolean closed() {
            return status.equals("CLOSED");
        }

        boolean ended() {
            return !end.isAfter(today);
        }

        Map<String, Object> toMap() {
            var out = new LinkedHashMap<String, Object>();
            out.put("end", end.toString());
            out.put("start", start == null ? null : start.toString());
            out.put("status", status);
            out.put("ended", ended());
            out.put("today", today.toString());
            out.put("latestClosed", latestClosed == null ? null : latestClosed.toString());
            out.put("coveredBy", coveredBy == null ? null : coveredBy.toString());
            out.put("closedAt", row == null ? null : row.get("closed_at"));
            out.put("closedBy", row == null ? null : row.get("closed_by_name"));
            out.put("reopenedAt", row == null ? null : row.get("reopened_at"));
            out.put("reopenedBy", row == null ? null : row.get("reopened_by_name"));
            out.put("reopenReason", row == null ? null : row.get("reopen_reason"));
            return out;
        }
    }

    /** The computed checklist of one period: checks, sign-off tasks and why it cannot be closed (empty = it can). */
    record Checklist(
            Period period, List<Map<String, Object>> checks, List<Map<String, Object>> tasks, List<String> reasons) {
        long count(String status) {
            return checks.stream().filter(c -> status.equals(c.get("status"))).count();
        }

        long tasksDone() {
            return tasks.stream()
                    .filter(t -> Boolean.TRUE.equals(t.get("done")))
                    .count();
        }

        /** EP-1c: the BLOCKING checks other than the period order, as {code, title, detail}. */
        List<Map<String, Object>> failing() {
            return checks.stream()
                    .filter(c -> BLOCKING.equals(c.get("status")) && !"PERIOD".equals(c.get("code")))
                    .<Map<String, Object>>map(c -> {
                        var m = new LinkedHashMap<String, Object>();
                        m.put("code", c.get("code"));
                        m.put("title", c.get("title"));
                        m.put("detail", c.get("detail"));
                        return m;
                    })
                    .toList();
        }

        /** EP-1c: {@link #reasons} with the BLOCKING checks of {@code waived} left out. */
        List<String> reasonsWaiving(Set<String> waived) {
            return PeriodCloseQuery.reasons(period, checks, tasks, waived);
        }

        long requiredOpen() {
            return tasks.stream()
                    .filter(t -> Boolean.TRUE.equals(t.get("required")) && !Boolean.TRUE.equals(t.get("done")))
                    .filter(t -> !Boolean.TRUE.equals(t.get("retired")))
                    .count();
        }
    }

    // ------------------------------------------------------------------ endpoints

    /**
     * The periods to choose from, newest first: recorded periods (closed or reopened), the month ends after the latest
     * closed period up to this month's end, and any other end date that has sign-offs. {@code suggested} is the period to
     * close next (last month's end when it is not closed yet).
     */
    public Map<String, Object> periods(Actor a) {
        a.allow(FINANCE);
        var info = s.one("""
                SELECT CURRENT_DATE::text AS today,
                       (SELECT MAX(end_date)::text FROM financial_periods WHERE tenant_id=? AND closed) AS latest_closed""", a.tenant());
        LocalDate today = LocalDate.parse(str(info, "today"));
        LocalDate latest = info.get("latest_closed") == null ? null : LocalDate.parse(str(info, "latest_closed"));
        var ends = new TreeMap<LocalDate, Map<String, Object>>();
        for (var r : s.list("""
                SELECT x.end_date::text AS end_date,x.start_date::text AS start_date,x.closed,x.closed_at,x.reopened_at,
                       (SELECT name FROM users u WHERE u.id=x.closed_by) AS closed_by_name
                FROM (SELECT p.*,lag(p.end_date) OVER (ORDER BY p.end_date)+1 AS start_date
                      FROM financial_periods p WHERE p.tenant_id=?) x
                ORDER BY x.end_date DESC
                LIMIT 36""", a.tenant())) {
            var item = new LinkedHashMap<String, Object>();
            item.put("end", r.get("end_date"));
            item.put("start", r.get("start_date"));
            item.put("status", Boolean.TRUE.equals(r.get("closed")) ? "CLOSED" : "REOPENED");
            item.put("closedAt", r.get("closed_at"));
            item.put("closedBy", r.get("closed_by_name"));
            ends.put(LocalDate.parse(str(r, "end_date")), item);
        }
        LocalDate first = latest == null ? today.minusMonths(11) : latest.plusDays(1);
        LocalDate month = first.withDayOfMonth(first.lengthOfMonth());
        LocalDate last = today.withDayOfMonth(today.lengthOfMonth());
        for (int i = 0; i < 36 && !month.isAfter(last); i++) {
            ends.putIfAbsent(month, open(month));
            month = month.plusMonths(1);
            month = month.withDayOfMonth(month.lengthOfMonth());
        }
        for (var r : s.list(
                "SELECT DISTINCT period_end::text AS end_date FROM period_close_signoffs WHERE tenant_id=? ORDER BY 1 DESC LIMIT 24",
                a.tenant())) {
            LocalDate end = LocalDate.parse(str(r, "end_date"));
            if (latest == null || end.isAfter(latest)) ends.putIfAbsent(end, open(end));
        }
        var progress = new HashMap<String, Map<String, Object>>();
        for (var r : s.list("""
                SELECT period_end::text AS end_date,COUNT(*) FILTER (WHERE done) AS done
                FROM period_close_signoffs WHERE tenant_id=? GROUP BY period_end""", a.tenant())) progress.put(str(r, "end_date"), r);
        long activeTasks = s.db().queryForObject(
                        "SELECT COUNT(*) FROM period_close_tasks WHERE tenant_id=? AND active", Long.class, a.tenant());
        var items = new ArrayList<Map<String, Object>>();
        for (var e : ends.descendingMap().entrySet()) {
            var item = e.getValue();
            if (item.get("start") == null
                    && !"CLOSED".equals(item.get("status"))
                    && !"REOPENED".equals(item.get("status"))) {
                var before = ends.headMap(e.getKey()).keySet().stream()
                        .filter(k -> !"OPEN".equals(ends.get(k).get("status")))
                        .reduce((x, y) -> y);
                item.put("start", before.map(d -> d.plusDays(1).toString()).orElse(null));
            }
            var p = progress.get(e.getKey().toString());
            item.put("tasksDone", p == null ? 0 : ((Number) p.get("done")).longValue());
            item.put("tasksTotal", activeTasks);
            item.put("ended", !e.getKey().isAfter(today));
            items.add(item);
        }
        LocalDate previousMonthEnd = today.withDayOfMonth(1).minusDays(1);
        LocalDate suggested = latest == null || previousMonthEnd.isAfter(latest)
                ? previousMonthEnd
                : ends.keySet().stream()
                        .filter(d -> d.isAfter(latest))
                        .findFirst()
                        .orElse(last);
        var out = new LinkedHashMap<String, Object>();
        out.put("today", today.toString());
        out.put("latestClosed", latest == null ? null : latest.toString());
        out.put("suggested", suggested.toString());
        out.put("items", items);
        return out;
    }

    private static Map<String, Object> open(LocalDate end) {
        var item = new LinkedHashMap<String, Object>();
        item.put("end", end.toString());
        item.put("start", null);
        item.put("status", "OPEN");
        item.put("closedAt", null);
        item.put("closedBy", null);
        return item;
    }

    /**
     * The checklist of the period ending {@code end}: the period, every check, the sign-off tasks, whether it can be
     * closed (and why not), what the viewer may do, and the record of its latest closing from the checklist.
     */
    public Map<String, Object> checklist(Actor a, String end) {
        a.allow(FINANCE);
        var cl = compute(a, AccountingRules.date(end == null ? "" : end.strip(), "period end date"));
        var out = new LinkedHashMap<String, Object>();
        out.put("period", cl.period().toMap());
        out.put("checks", cl.checks());
        out.put("summary", Map.of("ok", cl.count(OK), "warning", cl.count(WARNING), "blocking", cl.count(BLOCKING)));
        out.put("tasks", cl.tasks());
        out.put(
                "taskSummary",
                Map.of("done", cl.tasksDone(), "total", cl.tasks().size(), "requiredOpen", cl.requiredOpen()));
        // EP-1c: blocking checks covered by an approved override leave the reasons (they are listed in "overridden").
        var waived =
                PeriodCloseOverrides.approvedCodes(s, a.tenant(), cl.period().end());
        var reasons = cl.reasonsWaiving(waived);
        out.put("canClose", reasons.isEmpty());
        out.put("reasons", reasons);
        out.put(
                "overridden",
                cl.reasons().stream().filter(r -> !reasons.contains(r)).toList());
        boolean open = !cl.period().closed();
        var override = PeriodCloseOverrides.latest(s, a, cl.period().end());
        out.put("override", override);
        out.put("failingChecks", cl.failing());
        out.put(
                "can",
                Map.of(
                        "signOff",
                        open,
                        "close",
                        open && reasons.isEmpty(),
                        "editTasks",
                        a.role().equals("ADMIN"),
                        "requestOverride",
                        open && cl.period().ended() && !cl.failing().isEmpty(),
                        "approveOverride",
                        override != null && Boolean.TRUE.equals(override.get("can_approve"))));
        var closings = s.list("""
                SELECT c.id,c.period_start::text AS period_start,c.period_end::text AS period_end,c.checks::text AS checks,
                       c.warnings,c.tasks_done,c.tasks_total,c.note,c.closed_at,u.name AS closed_by,c.override_id
                FROM period_closings c LEFT JOIN users u ON u.id=c.closed_by
                WHERE c.tenant_id=? AND c.period_end=? ORDER BY c.closed_at DESC LIMIT 1""", a.tenant(), cl.period().end());
        if (closings.isEmpty()) out.put("closing", null);
        else {
            var closing = new LinkedHashMap<String, Object>(closings.getFirst());
            closing.put(
                    "checks",
                    s.decode("{\"checks\":" + str(closing, "checks") + "}").get("checks"));
            out.put("closing", closing);
        }
        return out;
    }

    /** The tenant's sign-off task list (active and retired), in list order. */
    public Map<String, Object> tasks(Actor a) {
        a.allow(FINANCE);
        return Map.of("items", s.list("""
                SELECT t.id,t.label,t.description,t.required,t.position,t.active,t.created_at,t.updated_at,
                       (SELECT name FROM users u WHERE u.id=t.updated_by) AS updated_by_name,
                       (SELECT COUNT(*) FROM period_close_signoffs o WHERE o.tenant_id=t.tenant_id AND o.task_id=t.id AND o.done) AS times_done
                FROM period_close_tasks t WHERE t.tenant_id=?
                ORDER BY t.active DESC,t.position,t.label""", a.tenant()));
    }

    // ------------------------------------------------------------------ the checklist

    Period period(Actor a, LocalDate end) {
        var r = s.one("""
                SELECT CURRENT_DATE::text AS today,
                       (SELECT MAX(end_date)::text FROM financial_periods WHERE tenant_id=? AND closed) AS latest_closed,
                       (SELECT MAX(end_date)::text FROM financial_periods WHERE tenant_id=? AND end_date<?) AS previous_end,
                       (SELECT MIN(end_date)::text FROM financial_periods WHERE tenant_id=? AND NOT closed AND end_date<?) AS reopened_earlier,
                       (SELECT MIN(end_date)::text FROM financial_periods WHERE tenant_id=? AND closed AND end_date>=?) AS covered_by""", a.tenant(), a.tenant(), end, a.tenant(), end, a.tenant(), end);
        var rows = s.list("""
                SELECT p.closed,p.closed_at,p.reopened_at,p.reopen_reason,
                       (SELECT name FROM users u WHERE u.id=p.closed_by) AS closed_by_name,
                       (SELECT name FROM users u WHERE u.id=p.reopened_by) AS reopened_by_name
                FROM financial_periods p WHERE p.tenant_id=? AND p.end_date=?""", a.tenant(), end);
        var row = rows.isEmpty() ? null : rows.getFirst();
        LocalDate covered = optional(r.get("covered_by"));
        String status = covered != null ? "CLOSED" : row != null ? "REOPENED" : "OPEN";
        LocalDate previous = optional(r.get("previous_end"));
        return new Period(
                end,
                previous == null ? null : previous.plusDays(1),
                status,
                optional(r.get("latest_closed")),
                optional(r.get("reopened_earlier")),
                covered,
                LocalDate.parse(str(r, "today")),
                row);
    }

    /** Computes the checklist of the period ending {@code end} (inside the caller's transaction when there is one). */
    Checklist compute(Actor a, LocalDate end) {
        var period = period(a, end);
        var p = new MapSqlParameterSource()
                .addValue("t", a.tenant())
                .addValue("e", end)
                .addValue("s", period.start());
        var ledger = new HashMap<String, BigDecimal>();
        for (var r : named.queryForList(
                """
                SELECT l.account,COALESCE(SUM(l.debit-l.credit),0) AS balance
                FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND e.id=l.entry_id
                WHERE l.tenant_id=:t AND e.posting_date<=:e AND l.account IN (:accounts)
                GROUP BY l.account""", new MapSqlParameterSource(p.getValues()).addValue("accounts", CONTROL_ACCOUNTS)))
            ledger.put(str(r, "account"), dec(r.get("balance")));
        var checks = new ArrayList<Map<String, Object>>();
        checks.add(sequence(period));
        checks.add(trialBalance(a, end));
        checks.add(receivables(p, ledger));
        checks.add(payables(p, ledger));
        checks.add(inventory(p, ledger));
        pending(checks, p, period);
        openItems(checks, p, ledger);
        checks.add(review(p));

        var tasks = tasks(a, period);
        return new Checklist(period, checks, tasks, reasons(period, checks, tasks, Set.of()));
    }

    /**
     * Why the period cannot be closed from its checklist (empty = it can): it is closed, a check is BLOCKING or a
     * required task is open. EP-1c: BLOCKING checks whose code is in {@code waived} (covered by an approved close
     * override) are left out; the period order check is never waived.
     */
    static List<String> reasons(
            Period period, List<Map<String, Object>> checks, List<Map<String, Object>> tasks, Set<String> waived) {
        var reasons = new ArrayList<String>();
        if (period.closed())
            reasons.add(
                    period.coveredBy().equals(period.end())
                            ? "The period is already closed"
                            : "The period is covered by the closed period ending " + period.coveredBy());
        for (var c : checks)
            if (BLOCKING.equals(c.get("status")) && !"PERIOD".equals(c.get("code"))) {
                if (!waived.contains(str(c, "code"))) reasons.add(c.get("title") + ": " + c.get("detail"));
            } else if (BLOCKING.equals(c.get("status"))) reasons.add(str(c, "detail"));
        if (!period.closed())
            for (var t : tasks)
                if (Boolean.TRUE.equals(t.get("required"))
                        && !Boolean.TRUE.equals(t.get("done"))
                        && !Boolean.TRUE.equals(t.get("retired")))
                    reasons.add("Required task not signed off: " + t.get("label"));
        return reasons;
    }

    // ------------------------------------------------------------------ checks

    private static Map<String, Object> check(
            String code,
            String group,
            String title,
            String status,
            String severity,
            Object count,
            BigDecimal amount,
            String detail,
            String path,
            String linkLabel) {
        var out = new LinkedHashMap<String, Object>();
        out.put("code", code);
        out.put("group", group);
        out.put("title", title);
        out.put("status", status);
        out.put("severity", severity);
        out.put("count", count);
        out.put("amount", amount);
        out.put("detail", detail);
        out.put("link", path == null ? null : Map.of("path", path, "label", linkLabel));
        return out;
    }

    private static Map<String, Object> sequence(Period period) {
        String status = OK;
        String detail;
        if (period.closed()) {
            detail = period.coveredBy().equals(period.end())
                    ? "The period is closed"
                    : "Covered by the closed period ending " + period.coveredBy();
        } else if (!period.ended()) {
            status = BLOCKING;
            detail = "The period ends on " + period.end() + "; it can be closed from that day";
        } else if (period.reopenedEarlier() != null) {
            status = BLOCKING;
            detail = "Close the reopened period ending " + period.reopenedEarlier() + " first";
        } else {
            detail = period.status().equals("REOPENED")
                    ? "Reopened; it can be closed again"
                    : period.latestClosed() == null
                            ? "Ended; no earlier period is closed, so this closes every posting up to " + period.end()
                            : "Ended; the next period after the one closed on " + period.latestClosed();
        }
        return check(
                "PERIOD",
                "Period",
                "Period can be closed",
                status,
                BLOCKING,
                null,
                null,
                detail,
                "/accounting?tab=periods",
                "Open periods");
    }

    private Map<String, Object> trialBalance(Actor a, LocalDate end) {
        var tb = accounting.trialBalance(a, null, end.toString(), false);
        @SuppressWarnings("unchecked")
        var totals = (Map<String, Object>) tb.get("totals");
        BigDecimal debit = dec(totals.get("closing_debit"));
        BigDecimal credit = dec(totals.get("closing_credit"));
        boolean balanced = Boolean.TRUE.equals(tb.get("balanced"));
        BigDecimal difference = debit.subtract(credit).abs();
        return check(
                "TRIAL_BALANCE",
                "Ledger",
                "Trial balance balances",
                balanced ? OK : BLOCKING,
                BLOCKING,
                null,
                difference,
                balanced
                        ? "Debit and credit balances agree at " + rupees(debit)
                        : "Debit balances " + rupees(debit) + " differ from credit balances " + rupees(credit),
                "/accounting?tab=trial-balance&to=" + end,
                "Open the trial balance");
    }

    /** Receivables: customer balances on the ledger basis (V26 statements) against AR less customer advances. */
    private Map<String, Object> receivables(MapSqlParameterSource p, Map<String, BigDecimal> ledger) {
        var r = named.queryForMap("""
                SELECT COALESCE((SELECT SUM(gross_amount) FROM customer_invoices
                                 WHERE tenant_id=:t AND posted_at IS NOT NULL AND invoice_date<=:e),0)
                     - COALESCE((SELECT SUM(gross_amount) FROM customer_credit_notes WHERE tenant_id=:t AND credit_date<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM customer_receipts WHERE tenant_id=:t AND receipt_date<=:e),0)
                     + COALESCE((SELECT SUM(amount) FROM customer_receipts
                                 WHERE tenant_id=:t AND status='REVERSED' AND reversed_on<=:e),0)
                     + COALESCE((SELECT SUM(amount) FROM customer_refunds WHERE tenant_id=:t AND refund_date<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM customer_refunds
                                 WHERE tenant_id=:t AND status='REVERSED' AND reversed_on<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM customer_write_offs
                                 WHERE tenant_id=:t AND status IN ('POSTED','REVERSED') AND write_off_date<=:e),0)
                     + COALESCE((SELECT SUM(amount) FROM customer_write_offs
                                 WHERE tenant_id=:t AND status='REVERSED' AND reversed_on<=:e),0) AS documents,
                       COALESCE((SELECT SUM(d.revenue_amount) FROM deliveries d
                                 JOIN sales_orders so ON so.tenant_id=d.tenant_id AND so.id=d.sales_order_id
                                 WHERE d.tenant_id=:t AND (d.created_at AT TIME ZONE 'Asia/Colombo')::date<=:e),0)
                     - COALESCE((SELECT SUM(x.credit_amount) FROM customer_returns x
                                 JOIN sales_orders so ON so.tenant_id=x.tenant_id AND so.id=x.sales_order_id
                                 WHERE x.tenant_id=:t AND (x.created_at AT TIME ZONE 'Asia/Colombo')::date<=:e),0)
                     - COALESCE((SELECT SUM(delivered_net) FROM customer_invoices
                                 WHERE tenant_id=:t AND posted_at IS NOT NULL AND invoice_date<=:e),0)
                     + COALESCE((SELECT SUM(x.credit_amount) FROM customer_credit_notes cn
                                 JOIN customer_returns x ON x.tenant_id=cn.tenant_id AND x.id=cn.return_id
                                 WHERE cn.tenant_id=:t AND cn.credit_date<=:e),0) AS unbilled""", p);
        BigDecimal subledger = dec(r.get("documents")).add(dec(r.get("unbilled")));
        // ACCOUNTS_RECEIVABLE (debit) less CUSTOMER_ADVANCES (a credit balance: debits minus credits is negative).
        BigDecimal control = balance(ledger, "ACCOUNTS_RECEIVABLE").add(balance(ledger, "CUSTOMER_ADVANCES"));
        BigDecimal difference = subledger.subtract(control);
        boolean ok = difference.signum() == 0;
        return check(
                "AR_RECONCILIATION",
                "Reconciliations",
                "Receivables reconcile to the ledger",
                ok ? OK : BLOCKING,
                BLOCKING,
                null,
                difference.abs(),
                ok
                        ? "Customer balances " + rupees(subledger) + " equal receivables less customer advances"
                        : "Customer balances " + rupees(subledger)
                                + " differ from receivables less customer advances " + rupees(control) + " by "
                                + rupees(difference.abs()),
                "/receivables?tab=balances",
                "Open customer balances");
    }

    /**
     * Payables: supplier balances on the ledger's dates against ACCOUNTS_PAYABLE; open advances against
     * SUPPLIER_ADVANCES. V48: invoice write-offs reduce payables, refunds of a debit note's rest restore them, and
     * refunds and write-offs of advances reduce the advances (their payable_allocations rows, dated like their entries).
     */
    private Map<String, Object> payables(MapSqlParameterSource p, Map<String, BigDecimal> ledger) {
        var r = named.queryForMap("""
                SELECT COALESCE((SELECT SUM(total_amount) FROM supplier_invoices WHERE tenant_id=:t AND posting_date<=:e),0)
                     - COALESCE((SELECT SUM(total_amount) FROM supplier_debit_notes
                                 WHERE tenant_id=:t AND (created_at AT TIME ZONE 'Asia/Colombo')::date<=:e),0)
                     - COALESCE((SELECT SUM(applied_amount) FROM supplier_payments
                                 WHERE tenant_id=:t AND status IN ('POSTED','REVERSED') AND payment_date<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM payable_allocations
                                 WHERE tenant_id=:t AND source_type='ADVANCE' AND amount>0 AND allocation_date<=:e),0)
                     + COALESCE((SELECT SUM(reversal_ap_amount) FROM supplier_payments
                                 WHERE tenant_id=:t AND status='REVERSED' AND reversal_date<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM payable_allocations
                                 WHERE tenant_id=:t AND source_type='WRITE_OFF' AND invoice_id IS NOT NULL
                                   AND allocation_date<=:e),0)
                     + COALESCE((SELECT SUM(amount) FROM payable_allocations
                                 WHERE tenant_id=:t AND source_type='REFUND' AND debit_note_id IS NOT NULL
                                   AND allocation_date<=:e),0) AS payables,
                       COALESCE((SELECT SUM(advance_amount) FROM supplier_payments
                                 WHERE tenant_id=:t AND status IN ('POSTED','REVERSED') AND payment_date<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM payable_allocations
                                 WHERE tenant_id=:t AND source_type='ADVANCE' AND amount>0 AND allocation_date<=:e),0)
                     - COALESCE((SELECT SUM(reversal_advance_amount) FROM supplier_payments
                                 WHERE tenant_id=:t AND status='REVERSED' AND reversal_date<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM payable_allocations
                                 WHERE tenant_id=:t AND source_type IN ('REFUND','WRITE_OFF') AND payment_id IS NOT NULL
                                   AND allocation_date<=:e),0) AS advances""", p);
        BigDecimal payables = dec(r.get("payables"));
        BigDecimal advances = dec(r.get("advances"));
        BigDecimal ap = balance(ledger, "ACCOUNTS_PAYABLE").negate(); // a credit balance, owed
        BigDecimal held = balance(ledger, "SUPPLIER_ADVANCES");
        BigDecimal difference =
                payables.subtract(ap).abs().add(advances.subtract(held).abs());
        boolean ok = difference.signum() == 0;
        return check(
                "AP_RECONCILIATION",
                "Reconciliations",
                "Payables reconcile to the ledger",
                ok ? OK : BLOCKING,
                BLOCKING,
                null,
                difference,
                ok
                        ? "Supplier balances " + rupees(payables) + " equal accounts payable; advances "
                                + rupees(advances) + " equal supplier advances"
                        : "Supplier balances " + rupees(payables) + " against accounts payable " + rupees(ap)
                                + ", open advances " + rupees(advances) + " against supplier advances "
                                + rupees(held),
                "/payables?tab=balances",
                "Open supplier balances");
    }

    /** Stock valuation (the stock ledger up to the period end) against RAW_INVENTORY plus FG_INVENTORY. */
    private Map<String, Object> inventory(MapSqlParameterSource p, Map<String, BigDecimal> ledger) {
        var split = new HashMap<String, BigDecimal>();
        for (var r : named.queryForList("""
                SELECT CASE WHEN i.type='FINISHED_GOOD' THEN 'FG_INVENTORY' ELSE 'RAW_INVENTORY' END AS account,
                       COALESCE(SUM(l.value_delta),0) AS value
                FROM stock_ledger l JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                WHERE l.tenant_id=:t AND (l.created_at AT TIME ZONE 'Asia/Colombo')::date<=:e
                GROUP BY 1""", p)) split.put(str(r, "account"), dec(r.get("value")));
        BigDecimal stock = split.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal accounts = balance(ledger, "RAW_INVENTORY").add(balance(ledger, "FG_INVENTORY"));
        BigDecimal difference = stock.subtract(accounts);
        boolean ok = difference.signum() == 0;
        String wip = rupees(balance(ledger, "WIP").add(balance(ledger, "REWORK_WIP")));
        return check(
                "INVENTORY_RECONCILIATION",
                "Reconciliations",
                "Stock valuation reconciles to the inventory accounts",
                ok ? OK : BLOCKING,
                BLOCKING,
                null,
                difference.abs(),
                (ok
                                ? "Stock on hand " + rupees(stock) + " equals materials and finished goods inventory"
                                : "Stock on hand " + rupees(stock)
                                        + " differs from materials and finished goods inventory " + rupees(accounts)
                                        + " by " + rupees(difference.abs()))
                        + "; work in progress " + wip + " is held on open orders",
                "/inventory?tab=ledger",
                "Open the stock ledger");
    }

    /** Documents dated in the period that are not posted: submitted ones block, drafts warn. */
    private void pending(List<Map<String, Object>> checks, MapSqlParameterSource p, Period period) {
        String range = (period.start() == null ? "" : " from " + period.start()) + " up to " + period.end();
        checks.add(document(
                p,
                "manual_journals",
                "posting_date",
                "SUBMITTED",
                "total_debit",
                new Pending(
                        "JOURNALS_AWAITING_APPROVAL",
                        "Manual journals awaiting approval",
                        BLOCKING,
                        "manual journal",
                        range,
                        "await approval: approve, return or cancel them before closing",
                        "/accounting?tab=journals&status=SUBMITTED",
                        "Open journals")));
        checks.add(document(
                p,
                "supplier_payments",
                "payment_date",
                "SUBMITTED",
                "amount",
                new Pending(
                        "PAYMENTS_AWAITING_APPROVAL",
                        "Supplier payments awaiting approval",
                        BLOCKING,
                        "supplier payment",
                        range,
                        "await approval: approve, return or cancel them before closing",
                        "/payables?tab=payments",
                        "Open payments")));
        checks.add(document(
                p,
                "manual_journals",
                "posting_date",
                "DRAFT",
                "total_debit",
                new Pending(
                        "JOURNAL_DRAFTS",
                        "Draft manual journals",
                        WARNING,
                        "draft manual journal",
                        range,
                        "will need a later posting date once the period is closed",
                        "/accounting?tab=journals&status=DRAFT",
                        "Open drafts")));
        checks.add(document(
                p,
                "supplier_payments",
                "payment_date",
                "DRAFT",
                "amount",
                new Pending(
                        "PAYMENT_DRAFTS",
                        "Draft supplier payments",
                        WARNING,
                        "draft supplier payment",
                        range,
                        "will need a later payment date once the period is closed",
                        "/payables?tab=payments",
                        "Open payments")));
        checks.add(document(
                p,
                "customer_invoices",
                "invoice_date",
                "DRAFT",
                "gross_amount",
                new Pending(
                        "INVOICE_DRAFTS",
                        "Draft customer invoices",
                        WARNING,
                        "draft customer invoice",
                        range,
                        "will need a later invoice date once the period is closed",
                        "/receivables?status=draft",
                        "Open draft invoices")));
    }

    /** What one pending-document check is called, how severe it is and where it links. */
    private record Pending(
            String code,
            String title,
            String severity,
            String noun,
            String range,
            String consequence,
            String path,
            String linkLabel) {}

    private Map<String, Object> document(
            MapSqlParameterSource p, String table, String dateColumn, String status, String amountColumn, Pending c) {
        // Table and column names are constants of this class, never request input.
        String where = " FROM " + table + " WHERE tenant_id=:t AND status='" + status + "' AND " + dateColumn
                + "<=:e AND (CAST(:s AS date) IS NULL OR " + dateColumn + ">=:s)";
        var r = named.queryForMap(
                "SELECT COUNT(*) AS n,COALESCE(SUM(" + amountColumn + "),0) AS amount,"
                        + "(SELECT string_agg(number,', ') FROM (SELECT number" + where + " ORDER BY " + dateColumn
                        + ",number LIMIT 3) x) AS numbers" + where,
                p);
        long n = ((Number) r.get("n")).longValue();
        String detail = n == 0
                ? "None dated" + c.range()
                : n + " " + c.noun() + (n == 1 ? "" : "s") + " (" + str(r, "numbers") + (n > 3 ? ", …" : "") + ") dated"
                        + c.range() + " " + c.consequence();
        return check(
                c.code(),
                "Pending documents",
                c.title(),
                n == 0 ? OK : c.severity(),
                c.severity(),
                n,
                dec(r.get("amount")),
                detail,
                c.path(),
                c.linkLabel());
    }

    /** Open items at the period end: uninvoiced deliveries, GRNI and unapplied advances (warnings). */
    private void openItems(List<Map<String, Object>> checks, MapSqlParameterSource p, Map<String, BigDecimal> ledger) {
        var deliveries = named.queryForMap("""
                SELECT COUNT(*) FILTER (WHERE x.net>0) AS n,COALESCE(SUM(x.net),0) AS amount FROM (
                  SELECT d.revenue_amount
                         - COALESCE((SELECT SUM(r.credit_amount) FROM customer_returns r
                                     WHERE r.tenant_id=d.tenant_id AND r.delivery_id=d.id
                                       AND (r.created_at AT TIME ZONE 'Asia/Colombo')::date<=:e),0) AS net
                  FROM deliveries d JOIN sales_orders so ON so.tenant_id=d.tenant_id AND so.id=d.sales_order_id
                  WHERE d.tenant_id=:t AND (d.created_at AT TIME ZONE 'Asia/Colombo')::date<=:e
                    AND NOT EXISTS (SELECT 1 FROM customer_invoice_lines l
                                    JOIN customer_invoices i ON i.tenant_id=l.tenant_id AND i.id=l.invoice_id
                                    WHERE l.tenant_id=d.tenant_id AND l.delivery_id=d.id AND NOT l.cancelled
                                      AND i.posted_at IS NOT NULL AND i.invoice_date<=:e)) x""", p);
        long delivered = ((Number) deliveries.get("n")).longValue();
        checks.add(check(
                "UNINVOICED_DELIVERIES",
                "Open items",
                "Deliveries not yet invoiced",
                delivered == 0 ? OK : WARNING,
                WARNING,
                delivered,
                dec(deliveries.get("amount")),
                delivered == 0
                        ? "Every delivery up to the period end is invoiced"
                        : delivered + " deliver" + (delivered == 1 ? "y" : "ies") + " worth "
                                + rupees(dec(deliveries.get("amount")))
                                + " net are in receivables from dispatch but not on a posted invoice",
                "/receivables",
                "Create invoices"));

        BigDecimal grni = balance(ledger, "GRNI").negate();
        long receipts = named.queryForObject("""
                SELECT COUNT(*) FROM (
                  SELECT r.value_amount
                         - COALESCE((SELECT SUM(l.matched_amount) FROM supplier_invoice_lines l
                                     JOIN supplier_invoices si ON si.tenant_id=l.tenant_id AND si.id=l.invoice_id
                                     WHERE l.tenant_id=r.tenant_id AND l.receipt_id=r.id AND si.posting_date<=:e),0)
                         - COALESCE((SELECT SUM(sr.clearing_amount) FROM supplier_returns sr
                                     WHERE sr.tenant_id=r.tenant_id AND sr.receipt_id=r.id
                                       AND (sr.created_at AT TIME ZONE 'Asia/Colombo')::date<=:e),0) AS open
                  FROM receipts r JOIN lots lt ON lt.tenant_id=r.tenant_id AND lt.id=r.lot_id
                  WHERE r.tenant_id=:t AND lt.status<>'REJECTED' AND (r.created_at AT TIME ZONE 'Asia/Colombo')::date<=:e) x
                WHERE x.open>0.000001""", p, Long.class);
        checks.add(check(
                "GRNI_OPEN",
                "Open items",
                "Goods received not invoiced",
                grni.signum() == 0 ? OK : WARNING,
                WARNING,
                receipts,
                grni,
                grni.signum() == 0
                        ? "No receipt is waiting for its supplier invoice"
                        : rupees(grni) + " of goods received (" + receipts + " receipt" + (receipts == 1 ? "" : "s")
                                + ") is accrued in GRNI until the supplier invoices arrive",
                "/payables?tab=balances",
                "Open supplier balances"));

        var customer = named.queryForMap("""
                SELECT COUNT(*) FILTER (WHERE x.open>0) AS n,COALESCE(SUM(x.open),0) AS amount FROM (
                  SELECT r.amount
                         - CASE WHEN r.reversed_on IS NOT NULL AND r.reversed_on<=:e THEN r.amount ELSE 0 END
                         - COALESCE((SELECT SUM(x.amount) FROM customer_receipt_allocations x
                                     WHERE x.tenant_id=r.tenant_id AND x.receipt_id=r.id AND x.allocated_on<=:e),0)
                         - COALESCE((SELECT SUM(f.amount) FROM customer_refunds f
                                     WHERE f.tenant_id=r.tenant_id AND f.receipt_id=r.id AND f.refund_date<=:e),0)
                         + COALESCE((SELECT SUM(f.amount) FROM customer_refunds f
                                     WHERE f.tenant_id=r.tenant_id AND f.receipt_id=r.id AND f.status='REVERSED'
                                       AND f.reversed_on<=:e),0) AS open
                  FROM customer_receipts r WHERE r.tenant_id=:t AND r.receipt_date<=:e) x""", p);
        long customers = ((Number) customer.get("n")).longValue();
        checks.add(check(
                "CUSTOMER_ADVANCES",
                "Open items",
                "Unapplied customer advances",
                customers == 0 ? OK : WARNING,
                WARNING,
                customers,
                dec(customer.get("amount")),
                customers == 0
                        ? "Every customer receipt is applied to invoices"
                        : customers + " receipt" + (customers == 1 ? "" : "s") + " hold "
                                + rupees(dec(customer.get("amount")))
                                + " not yet applied to an invoice; apply them or refund the customer",
                "/receivables?tab=balances",
                "Open customer balances"));

        var supplier = named.queryForMap("""
                SELECT COUNT(*) FILTER (WHERE x.open>0) AS n,COALESCE(SUM(x.open),0) AS amount FROM (
                  SELECT p.amount - COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                                              WHERE x.tenant_id=p.tenant_id AND x.payment_id=p.id
                                                AND x.allocation_date<=:e),0) AS open
                  FROM supplier_payments p
                  WHERE p.tenant_id=:t AND p.payment_date<=:e
                    AND (p.status='POSTED' OR (p.status='REVERSED' AND p.reversal_date>:e))) x""", p);
        long suppliers = ((Number) supplier.get("n")).longValue();
        checks.add(check(
                "SUPPLIER_ADVANCES",
                "Open items",
                "Unapplied supplier advances",
                suppliers == 0 ? OK : WARNING,
                WARNING,
                suppliers,
                dec(supplier.get("amount")),
                suppliers == 0
                        ? "No supplier payment holds an unapplied advance"
                        : suppliers + " payment" + (suppliers == 1 ? "" : "s") + " hold "
                                + rupees(dec(supplier.get("amount")))
                                + " paid in advance; apply them when the supplier invoices arrive",
                "/payables?tab=balances",
                "Open supplier balances"));
    }

    /** Accounts created from unknown codes (V24) that still need review and carry a balance at the period end. */
    private Map<String, Object> review(MapSqlParameterSource p) {
        var r = named.queryForMap("""
                SELECT COUNT(*) AS n,COALESCE(SUM(ABS(b.balance)),0) AS amount,
                       string_agg(b.code,', ' ORDER BY b.code) AS codes FROM (
                  SELECT g.code,COALESCE(SUM(l.debit-l.credit),0) AS balance
                  FROM gl_accounts g
                  LEFT JOIN (journal_lines l JOIN journal_entries e
                             ON e.tenant_id=l.tenant_id AND e.id=l.entry_id AND e.posting_date<=:e)
                         ON l.tenant_id=g.tenant_id AND l.account=g.code
                  WHERE g.tenant_id=:t AND g.needs_review AND g.active
                  GROUP BY g.code) b
                WHERE b.balance<>0""", p);
        long n = ((Number) r.get("n")).longValue();
        return check(
                "ACCOUNTS_TO_REVIEW",
                "Ledger",
                "Accounts to review",
                n == 0 ? OK : WARNING,
                WARNING,
                n,
                dec(r.get("amount")),
                n == 0
                        ? "No account with a balance is waiting for review"
                        : n + " account" + (n == 1 ? "" : "s") + " created from posted codes (" + str(r, "codes")
                                + ") still need their name and type checked",
                "/accounting",
                "Open the chart of accounts");
    }

    // ------------------------------------------------------------------ sign-off tasks

    /**
     * The sign-off tasks of a period: active tasks and any task already signed for it (an open period shows the current
     * label and required flag; a closed one the values its sign-offs recorded, and only those).
     */
    private List<Map<String, Object>> tasks(Actor a, Period period) {
        var rows = s.list("""
                SELECT t.id AS task_id,t.label AS task_label,t.description,t.required AS task_required,t.position,t.active,
                       o.id AS signoff_id,o.label AS signed_label,o.required AS signed_required,COALESCE(o.done,false) AS done,
                       o.note,o.done_at,o.updated_at,
                       (SELECT name FROM users u WHERE u.id=o.done_by) AS done_by_name,
                       (SELECT name FROM users u WHERE u.id=o.updated_by) AS updated_by_name
                FROM period_close_tasks t
                LEFT JOIN period_close_signoffs o ON o.tenant_id=t.tenant_id AND o.task_id=t.id AND o.period_end=?
                WHERE t.tenant_id=? AND (t.active OR o.id IS NOT NULL)
                ORDER BY t.position,t.label""", period.end(), a.tenant());
        var out = new ArrayList<Map<String, Object>>();
        for (var r : rows) {
            boolean signed = r.get("signoff_id") != null;
            if (period.closed() && !signed) continue;
            boolean frozen = period.closed() && signed;
            var item = new LinkedHashMap<String, Object>();
            item.put("id", r.get("task_id"));
            item.put("label", frozen ? r.get("signed_label") : r.get("task_label"));
            item.put("description", r.get("description"));
            item.put("required", frozen ? r.get("signed_required") : r.get("task_required"));
            item.put("position", r.get("position"));
            item.put("retired", !Boolean.TRUE.equals(r.get("active")));
            item.put("done", r.get("done"));
            item.put("note", r.get("note") == null ? "" : r.get("note"));
            item.put("doneBy", r.get("done_by_name"));
            item.put("doneAt", r.get("done_at"));
            item.put("updatedBy", signed ? r.get("updated_by_name") : null);
            item.put("updatedAt", signed ? r.get("updated_at") : null);
            out.add(item);
        }
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private static BigDecimal balance(Map<String, BigDecimal> ledger, String account) {
        return ledger.getOrDefault(account, BigDecimal.ZERO);
    }

    private static LocalDate optional(Object value) {
        return value == null ? null : LocalDate.parse(value.toString());
    }

    static String rupees(BigDecimal value) {
        return "Rs. " + AccountingRules.amount(value);
    }
}
