package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.accounting.AccountingRules.FINANCE;
import static lk.dexlanka.erp.accounting.StatementsQuery.cell;
import static lk.dexlanka.erp.accounting.StatementsQuery.number;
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
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Annual statements of a fiscal year with the previous year as comparative (V79, FINANCE and ADMIN), prepared from the
 * ledger for review and not certified. A year that is not CLOSED is labelled "Draft — year not closed".
 *
 * <ul>
 *   <li><b>Statement of profit or loss</b>: the V28 profit and loss of the year (revenue, cost of sales, gross profit,
 *       operating expenses, profit for the year); year-end closing journals and their reversals are left out.
 *   <li><b>Statement of financial position</b> at the year end: non-current assets (cash-flow category INVESTING or
 *       NON_CASH), current assets, equity (each equity account, retained earnings, and income less expenses not yet
 *       closed), non-current liabilities (FINANCING, INVESTING or NON_CASH) and current liabilities.
 *   <li><b>Statement of changes in equity</b> for both years: opening balance, profit for the year, other movements and
 *       closing balance per equity account, retained earnings (with the profit not yet closed) and in total.
 *   <li><b>Statement of cash flows</b> (indirect method): profit for the year, add back non-cash items (NON_CASH
 *       accounts), working-capital changes of OPERATING accounts (inventories, receivables and other current assets,
 *       payables and other current liabilities, other), then INVESTING and FINANCING accounts, each the negated movement
 *       of the account; the net change, and cash (CASH accounts) at the beginning and end of the year.
 * </ul>
 *
 * <p>Reconciliations, each OK or WARNING with the difference: assets equal liabilities plus equity; the profit agrees
 * with the ledger; changes in equity agree with the financial position; the net change in cash agrees with the CASH
 * accounts and with the cash book (the V28 bank and cash accounts). With every account in one cash-flow category the
 * ledger makes all of them hold; a warning means a category or the data needs attention.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class AnnualStatementsQuery {
    static final String BASIS = "Prepared for review — not certified";

    private static final Set<String> INVENTORY =
            Set.of("INVENTORIES", "RAW_INVENTORY", "WIP", "REWORK_WIP", "FG_INVENTORY");

    private final Store s;
    private final YearEndQuery years;
    private final StatementsQuery statements;

    AnnualStatementsQuery(Store s, YearEndQuery years, StatementsQuery statements) {
        this.s = s;
        this.years = years;
        this.statements = statements;
    }

    /** One year's figures from the ledger. */
    private record Figures(
            FiscalCalendar.Year year,
            Map<String, BigDecimal> opening,
            Map<String, BigDecimal> closing,
            Map<String, BigDecimal> movement) {}

    /**
     * The four statements of fiscal year {@code key} beside the previous year: {@code {year, previous, draft,
     * draftLabel, previousDraft, basis, company, statements: [{key, title, lines: [{kind, label, code, depth, amount,
     * compare}]}], changesInEquity: {columns, years: [{label, rows: [{key, label, values, total}]}]}, reconciliations,
     * warnings, balanced}}.
     */
    public Map<String, Object> statements(Actor a, int key, boolean zero) {
        a.allow(FINANCE);
        var y = years.year(a.tenant(), key);
        var p = y.previous();
        var chart = s.list("""
                SELECT id,code,name,type,contra,parent_id,postable,active,cash_flow_category
                FROM gl_accounts WHERE tenant_id=? ORDER BY code""", a.tenant());
        var categories = years.categories(a, chart);
        var cashBook = years.cashBook(a);
        var current = figures(a, y);
        var previous = figures(a, p);
        String status = years.status(a, y);
        String previousStatus = years.status(a, p);

        var pl = statements.profitAndLoss(
                a,
                y.start().toString(),
                y.end().toString(),
                "range",
                p.start().toString(),
                p.end().toString(),
                zero);
        var profitAndLoss = profitAndLoss(pl);
        BigDecimal[] profit = {profit(chart, current), profit(chart, previous)};
        @SuppressWarnings("unchecked")
        var net = (Map<String, Object>) ((Map<String, Object>) pl.get("totals")).get("net_profit");
        BigDecimal[] reportedProfit = {dec(net.get("amount")), dec(net.get("compare"))};

        var position = new Position();
        var financialPosition = financialPosition(chart, categories, current, previous, zero, position);
        var equity = changesInEquity(chart, current, previous);
        var cash = new Cash();
        var cashFlows = cashFlows(chart, categories, cashBook, current, previous, profit, zero, cash);

        var reconciliations = new ArrayList<Map<String, Object>>();
        reconciliations.add(reconciliation(
                "FINANCIAL_POSITION",
                "Assets equal liabilities plus equity",
                minus(position.assets, plus(position.liabilities, position.equity)),
                "Total assets less total equity and liabilities"));
        reconciliations.add(reconciliation(
                "PROFIT",
                "Profit for the year agrees with the ledger",
                minus(reportedProfit, profit),
                "Statement of profit or loss less income and expenses of the year in the ledger"));
        reconciliations.add(
                reconciliation(
                        "EQUITY",
                        "Changes in equity agree with the financial position",
                        minus(equity.closing, position.equity),
                        "Closing equity in the statement of changes in equity less equity in the statement of financial position"));
        reconciliations.add(reconciliation(
                "CASH_LEDGER",
                "Net change in cash agrees with the cash accounts",
                minus(cash.netChange, minus(cash.closing, cash.opening)),
                "Net change in the statement of cash flows less the change of the accounts classified as cash"));
        reconciliations.add(reconciliation(
                "CASH_BOOK",
                "Net change in cash agrees with the cash book",
                minus(cash.netChange, cash.cashBook),
                "Net change in the statement of cash flows less the movement of the bank and cash accounts of the cash"
                        + " book"));
        var warnings = new ArrayList<String>();
        for (var r : reconciliations)
            if (!"OK".equals(r.get("status")))
                warnings.add(r.get("title") + " does not hold: difference Rs. " + number(r.get("amount")) + " ("
                        + y.label() + "), Rs. " + number(r.get("compare")) + " (" + p.label() + ")");

        var out = new LinkedHashMap<String, Object>();
        out.put("year", yearMap(y, status));
        out.put("previous", yearMap(p, previousStatus));
        out.put("draft", !YearEndQuery.CLOSED.equals(status));
        out.put("draftLabel", YearEndQuery.CLOSED.equals(status) ? null : YearEndQuery.DRAFT_LABEL);
        out.put("previousDraft", !YearEndQuery.CLOSED.equals(previousStatus));
        out.put("basis", BASIS);
        out.put("zero", zero);
        out.put("company", s.one("SELECT name,currency FROM tenants WHERE id=?", a.tenant()));
        out.put("statements", List.of(profitAndLoss, financialPosition, cashFlows));
        out.put("changesInEquity", equity.json);
        out.put("reconciliations", reconciliations);
        out.put("warnings", warnings);
        out.put("balanced", warnings.isEmpty());
        return out;
    }

    /** The statements as CSV (UTF-8 with BOM, CRLF): each statement's lines, changes in equity, the reconciliations. */
    public String csv(Actor a, int key, boolean zero) {
        var st = statements(a, key, zero);
        @SuppressWarnings("unchecked")
        var year = (Map<String, Object>) st.get("year");
        @SuppressWarnings("unchecked")
        var previous = (Map<String, Object>) st.get("previous");
        @SuppressWarnings("unchecked")
        var company = (Map<String, Object>) st.get("company");
        var out = new StringBuilder("﻿");
        out.append(cell("Annual statements"))
                .append(',')
                .append(cell(company.get("name")))
                .append("\r\n");
        out.append(cell("Fiscal year " + year.get("label")))
                .append(',')
                .append(cell(year.get("start") + " to " + year.get("end")))
                .append(',')
                .append(cell(st.get("draftLabel") == null ? "Year closed" : st.get("draftLabel")))
                .append("\r\n");
        out.append(cell("Comparative " + previous.get("label")))
                .append(',')
                .append(cell(previous.get("start") + " to " + previous.get("end")))
                .append("\r\n");
        out.append(cell(BASIS)).append("\r\n\r\n");
        out.append("Statement,Line,Code,")
                .append(cell(year.get("label")))
                .append(',')
                .append(cell(previous.get("label")))
                .append("\r\n");
        @SuppressWarnings("unchecked")
        var list = (List<Map<String, Object>>) st.get("statements");
        for (var statement : list) {
            @SuppressWarnings("unchecked")
            var lines = (List<Map<String, Object>>) statement.get("lines");
            for (var l : lines)
                out.append(String.join(
                                ",",
                                cell(statement.get("title")),
                                cell("  ".repeat(((Number) l.get("depth")).intValue()) + l.get("label")),
                                cell(l.get("code")),
                                number(l.get("amount")),
                                number(l.get("compare"))))
                        .append("\r\n");
        }
        @SuppressWarnings("unchecked")
        var equity = (Map<String, Object>) st.get("changesInEquity");
        @SuppressWarnings("unchecked")
        var columns = (List<Map<String, Object>>) equity.get("columns");
        out.append("\r\n")
                .append(cell("Statement of changes in equity"))
                .append("\r\n")
                .append("Year,Line");
        for (var c : columns) out.append(',').append(cell(c.get("label")));
        out.append(",Total\r\n");
        @SuppressWarnings("unchecked")
        var blocks = (List<Map<String, Object>>) equity.get("years");
        for (var b : blocks) {
            @SuppressWarnings("unchecked")
            var rows = (List<Map<String, Object>>) b.get("rows");
            for (var r : rows) {
                out.append(cell(b.get("label"))).append(',').append(cell(r.get("label")));
                @SuppressWarnings("unchecked")
                var values = (List<Object>) r.get("values");
                for (var v : values) out.append(',').append(number(v));
                out.append(',').append(number(r.get("total"))).append("\r\n");
            }
        }
        out.append("\r\n")
                .append(cell("Reconciliation"))
                .append(",Status,")
                .append(cell(year.get("label")))
                .append(',')
                .append(cell(previous.get("label")))
                .append("\r\n");
        @SuppressWarnings("unchecked")
        var reconciliations = (List<Map<String, Object>>) st.get("reconciliations");
        for (var r : reconciliations)
            out.append(String.join(
                            ",",
                            cell(r.get("title")),
                            cell(r.get("status")),
                            number(r.get("amount")),
                            number(r.get("compare"))))
                    .append("\r\n");
        return out.toString();
    }

    // ------------------------------------------------------------------ figures

    private Figures figures(Actor a, FiscalCalendar.Year y) {
        return new Figures(y, balances(a, y.start().minusDays(1)), balances(a, y.end()), movements(a, y));
    }

    /** Every account's balance (debits less credits, all entries) up to {@code date}, by code. */
    private Map<String, BigDecimal> balances(Actor a, LocalDate date) {
        var out = new HashMap<String, BigDecimal>();
        for (var r : s.list("""
                SELECT l.account,SUM(l.debit-l.credit) AS balance FROM journal_lines l
                JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND e.posting_date<=? GROUP BY l.account""", a.tenant(), date)) out.put(str(r, "account"), dec(r.get("balance")));
        return out;
    }

    /** Every account's movement in the year without closing journals and their reversals, by code. */
    private Map<String, BigDecimal> movements(Actor a, FiscalCalendar.Year y) {
        var out = new HashMap<String, BigDecimal>();
        for (var r : s.list("""
                SELECT l.account,SUM(l.debit-l.credit) AS movement FROM journal_lines l
                JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND e.posting_date BETWEEN ? AND ? AND""" + YearEndQuery.NOT_CLOSING + """
                GROUP BY l.account""", a.tenant(), y.start(), y.end()))
            out.put(str(r, "account"), dec(r.get("movement")));
        return out;
    }

    /** Income less expenses of the year (credit-positive), from the ledger. */
    private static BigDecimal profit(List<Map<String, Object>> chart, Figures f) {
        BigDecimal sum = BigDecimal.ZERO;
        for (var r : chart) if (pl(r)) sum = sum.subtract(f.movement().getOrDefault(str(r, "code"), BigDecimal.ZERO));
        return sum;
    }

    /** Retained earnings plus income less expenses not yet closed, at a date (credit-positive). */
    private static BigDecimal unclosed(List<Map<String, Object>> chart, Map<String, BigDecimal> balances) {
        BigDecimal sum = BigDecimal.ZERO;
        for (var r : chart) if (pl(r)) sum = sum.subtract(balances.getOrDefault(str(r, "code"), BigDecimal.ZERO));
        return sum;
    }

    // ------------------------------------------------------------------ profit or loss

    @SuppressWarnings("unchecked")
    private static Map<String, Object> profitAndLoss(Map<String, Object> pl) {
        var lines = new ArrayList<Map<String, Object>>();
        var totals = (Map<String, Object>) pl.get("totals");
        var sections = (List<Map<String, Object>>) pl.get("sections");
        for (var section : sections) {
            lines.add(line("section", str(section, "title"), null, 0, null, null));
            for (var r : (List<Map<String, Object>>) section.get("rows"))
                lines.add(line(
                        Boolean.TRUE.equals(r.get("header")) ? "group" : "account",
                        str(r, "name"),
                        str(r, "code"),
                        ((Number) r.get("depth")).intValue() + 1,
                        dec(r.get("amount")),
                        dec(r.get("compare"))));
            lines.add(line(
                    "subtotal",
                    "Total " + str(section, "title").toLowerCase(java.util.Locale.ROOT),
                    null,
                    0,
                    dec(section.get("total")),
                    dec(section.get("total_compare"))));
            if ("cost_of_sales".equals(section.get("key")))
                lines.add(figureLine("subtotal", "Gross profit", (Map<String, Object>) totals.get("gross_profit")));
        }
        lines.add(figureLine("total", "Profit for the year", (Map<String, Object>) totals.get("net_profit")));
        return statement("profit_or_loss", "Statement of profit or loss", lines);
    }

    // ------------------------------------------------------------------ financial position

    private static final class Position {
        BigDecimal[] assets;
        BigDecimal[] liabilities;
        BigDecimal[] equity;
    }

    private static Map<String, Object> financialPosition(
            List<Map<String, Object>> chart,
            Map<String, String> categories,
            Figures current,
            Figures previous,
            boolean zero,
            Position position) {
        var lines = new ArrayList<Map<String, Object>>();
        var nonCurrentAssets = group(
                lines,
                "Non-current assets",
                chart,
                r -> type(r, "ASSET") && List.of("INVESTING", "NON_CASH").contains(categories.get(str(r, "id"))),
                1,
                current.closing(),
                previous.closing(),
                zero);
        var currentAssets = group(
                lines,
                "Current assets",
                chart,
                r -> type(r, "ASSET") && !List.of("INVESTING", "NON_CASH").contains(categories.get(str(r, "id"))),
                1,
                current.closing(),
                previous.closing(),
                zero);
        position.assets = plus(nonCurrentAssets, currentAssets);
        lines.add(line("total", "Total assets", null, 0, position.assets[0], position.assets[1]));

        lines.add(line("section", "Equity", null, 0, null, null));
        BigDecimal[] equity = zeros();
        for (var r : chart) {
            if (!type(r, "EQUITY") || !postable(r) || YearEndQuery.RETAINED_EARNINGS.equals(r.get("code"))) continue;
            BigDecimal[] v = {
                current.closing().getOrDefault(str(r, "code"), BigDecimal.ZERO).negate(),
                previous.closing().getOrDefault(str(r, "code"), BigDecimal.ZERO).negate()
            };
            equity = plus(equity, v);
            if (visible(v, zero, r)) lines.add(line("account", str(r, "name"), str(r, "code"), 1, v[0], v[1]));
        }
        BigDecimal[] retained = {
            current.closing()
                    .getOrDefault(YearEndQuery.RETAINED_EARNINGS, BigDecimal.ZERO)
                    .negate(),
            previous.closing()
                    .getOrDefault(YearEndQuery.RETAINED_EARNINGS, BigDecimal.ZERO)
                    .negate()
        };
        lines.add(line("account", "Retained earnings", YearEndQuery.RETAINED_EARNINGS, 1, retained[0], retained[1]));
        BigDecimal[] unclosed = {unclosed(chart, current.closing()), unclosed(chart, previous.closing())};
        if (!allZero(unclosed) || zero)
            lines.add(line("account", "Profit not yet closed to retained earnings", null, 1, unclosed[0], unclosed[1]));
        equity = plus(equity, plus(retained, unclosed));
        position.equity = equity;
        lines.add(line("subtotal", "Total equity", null, 0, equity[0], equity[1]));

        var nonCurrentLiabilities = group(
                lines,
                "Non-current liabilities",
                chart,
                r -> type(r, "LIABILITY")
                        && List.of("FINANCING", "INVESTING", "NON_CASH").contains(categories.get(str(r, "id"))),
                -1,
                current.closing(),
                previous.closing(),
                zero);
        var currentLiabilities = group(
                lines,
                "Current liabilities",
                chart,
                r -> type(r, "LIABILITY")
                        && !List.of("FINANCING", "INVESTING", "NON_CASH").contains(categories.get(str(r, "id"))),
                -1,
                current.closing(),
                previous.closing(),
                zero);
        position.liabilities = plus(nonCurrentLiabilities, currentLiabilities);
        lines.add(line("subtotal", "Total liabilities", null, 0, position.liabilities[0], position.liabilities[1]));
        BigDecimal[] both = plus(equity, position.liabilities);
        lines.add(line("total", "Total equity and liabilities", null, 0, both[0], both[1]));
        return statement("financial_position", "Statement of financial position", lines);
    }

    /** A section of postable accounts (sign 1 = debit-positive, -1 = credit-positive) and its subtotal. */
    private static BigDecimal[] group(
            List<Map<String, Object>> lines,
            String title,
            List<Map<String, Object>> chart,
            java.util.function.Predicate<Map<String, Object>> member,
            int sign,
            Map<String, BigDecimal> current,
            Map<String, BigDecimal> previous,
            boolean zero) {
        lines.add(line("section", title, null, 0, null, null));
        BigDecimal[] total = zeros();
        BigDecimal factor = BigDecimal.valueOf(sign);
        for (var r : chart) {
            if (!postable(r) || !member.test(r)) continue;
            BigDecimal[] v = {
                current.getOrDefault(str(r, "code"), BigDecimal.ZERO).multiply(factor),
                previous.getOrDefault(str(r, "code"), BigDecimal.ZERO).multiply(factor)
            };
            total = plus(total, v);
            if (visible(v, zero, r)) lines.add(line("account", str(r, "name"), str(r, "code"), 1, v[0], v[1]));
        }
        lines.add(line("subtotal", "Total " + title.toLowerCase(java.util.Locale.ROOT), null, 0, total[0], total[1]));
        return total;
    }

    // ------------------------------------------------------------------ changes in equity

    private record Equity(Map<String, Object> json, BigDecimal[] closing) {}

    private static Equity changesInEquity(List<Map<String, Object>> chart, Figures current, Figures previous) {
        var accounts = new ArrayList<Map<String, Object>>();
        for (var r : chart) {
            if (!type(r, "EQUITY") || !postable(r) || YearEndQuery.RETAINED_EARNINGS.equals(r.get("code"))) continue;
            String code = str(r, "code");
            boolean used = false;
            for (var f : List.of(previous, current))
                used |= f.opening().getOrDefault(code, BigDecimal.ZERO).signum() != 0
                        || f.closing().getOrDefault(code, BigDecimal.ZERO).signum() != 0
                        || f.movement().getOrDefault(code, BigDecimal.ZERO).signum() != 0;
            if (used) accounts.add(r);
        }
        var columns = new ArrayList<Map<String, Object>>();
        for (var r : accounts) columns.add(Map.of("key", str(r, "code"), "label", str(r, "name")));
        columns.add(Map.of("key", YearEndQuery.RETAINED_EARNINGS, "label", "Retained earnings"));
        var blocks = new ArrayList<Map<String, Object>>();
        BigDecimal[] closing = new BigDecimal[2];
        int index = 1;
        for (var f : List.of(previous, current)) {
            var opening = new ArrayList<BigDecimal>();
            var profit = new ArrayList<BigDecimal>();
            var other = new ArrayList<BigDecimal>();
            var end = new ArrayList<BigDecimal>();
            for (var r : accounts) {
                String code = str(r, "code");
                opening.add(f.opening().getOrDefault(code, BigDecimal.ZERO).negate());
                profit.add(BigDecimal.ZERO);
                other.add(f.movement().getOrDefault(code, BigDecimal.ZERO).negate());
                end.add(f.closing().getOrDefault(code, BigDecimal.ZERO).negate());
            }
            String re = YearEndQuery.RETAINED_EARNINGS;
            opening.add(f.opening().getOrDefault(re, BigDecimal.ZERO).negate().add(unclosed(chart, f.opening())));
            profit.add(profit(chart, f));
            other.add(f.movement().getOrDefault(re, BigDecimal.ZERO).negate());
            end.add(f.closing().getOrDefault(re, BigDecimal.ZERO).negate().add(unclosed(chart, f.closing())));
            var rows = new ArrayList<Map<String, Object>>();
            rows.add(equityRow("opening", "Balance at " + f.year().start(), opening));
            rows.add(equityRow("profit", "Profit for the year", profit));
            rows.add(equityRow("other", "Other movements in equity", other));
            rows.add(equityRow("closing", "Balance at " + f.year().end(), end));
            closing[index--] = sum(end);
            var block = new LinkedHashMap<String, Object>();
            block.put("key", f.year().key());
            block.put("label", f.year().label());
            block.put("rows", rows);
            blocks.add(block);
        }
        var json = new LinkedHashMap<String, Object>();
        json.put("key", "changes_in_equity");
        json.put("title", "Statement of changes in equity");
        json.put("columns", columns);
        json.put("years", blocks);
        return new Equity(json, new BigDecimal[] {closing[0], closing[1]});
    }

    private static Map<String, Object> equityRow(String key, String label, List<BigDecimal> values) {
        var out = new LinkedHashMap<String, Object>();
        out.put("key", key);
        out.put("label", label);
        out.put("values", values);
        out.put("total", sum(values));
        return out;
    }

    // ------------------------------------------------------------------ cash flows

    private static final class Cash {
        BigDecimal[] netChange;
        BigDecimal[] opening;
        BigDecimal[] closing;
        BigDecimal[] cashBook;
    }

    private static Map<String, Object> cashFlows(
            List<Map<String, Object>> chart,
            Map<String, String> categories,
            Set<String> cashBook,
            Figures current,
            Figures previous,
            BigDecimal[] profit,
            boolean zero,
            Cash cash) {
        var lines = new ArrayList<Map<String, Object>>();
        var byId = new HashMap<String, Map<String, Object>>();
        for (var r : chart) byId.put(str(r, "id"), r);
        lines.add(line("section", "Cash flows from operating activities", null, 0, null, null));
        lines.add(line("account", "Profit for the year", null, 1, profit[0], profit[1]));
        BigDecimal[] operating = profit.clone();

        lines.add(line("group", "Adjustments for non-cash items", null, 1, null, null));
        BigDecimal[] adjustments = accountsOf(lines, chart, categories, "NON_CASH", current, previous, zero, 2);
        operating = plus(operating, adjustments);

        lines.add(line("group", "Changes in working capital", null, 1, null, null));
        String[][] groups = {
            {"inventories", "(Increase)/decrease in inventories"},
            {"receivables", "(Increase)/decrease in receivables and other current assets"},
            {"payables", "Increase/(decrease) in payables and other current liabilities"},
            {"other", "Other operating items"}
        };
        var amounts = new LinkedHashMap<String, BigDecimal[]>();
        var members = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (var g : groups) {
            amounts.put(g[0], zeros());
            members.put(g[0], new ArrayList<>());
        }
        for (var r : chart) {
            if (!postable(r) || !"OPERATING".equals(categories.get(str(r, "id")))) continue;
            BigDecimal[] v = flow(r, current, previous);
            String g = type(r, "ASSET")
                    ? (inventory(r, byId) ? "inventories" : "receivables")
                    : type(r, "LIABILITY") ? "payables" : "other";
            amounts.put(g, plus(amounts.get(g), v));
            if (!allZero(v))
                members.get(g)
                        .add(Map.of("code", str(r, "code"), "name", str(r, "name"), "amount", v[0], "compare", v[1]));
        }
        for (var g : groups) {
            BigDecimal[] v = amounts.get(g[0]);
            operating = plus(operating, v);
            if (!allZero(v) || zero) {
                var l = line("account", g[1], null, 2, v[0], v[1]);
                l.put("accounts", members.get(g[0]));
                lines.add(l);
            }
        }
        lines.add(line("subtotal", "Net cash from operating activities", null, 0, operating[0], operating[1]));

        lines.add(line("section", "Cash flows from investing activities", null, 0, null, null));
        BigDecimal[] investing = accountsOf(lines, chart, categories, "INVESTING", current, previous, zero, 1);
        lines.add(line("subtotal", "Net cash from investing activities", null, 0, investing[0], investing[1]));

        lines.add(line("section", "Cash flows from financing activities", null, 0, null, null));
        BigDecimal[] financing = accountsOf(lines, chart, categories, "FINANCING", current, previous, zero, 1);
        lines.add(line("subtotal", "Net cash from financing activities", null, 0, financing[0], financing[1]));

        cash.netChange = plus(operating, plus(investing, financing));
        cash.opening = zeros();
        cash.closing = zeros();
        cash.cashBook = zeros();
        for (var r : chart) {
            if (!postable(r)) continue;
            String code = str(r, "code");
            if ("CASH".equals(categories.get(str(r, "id")))) {
                cash.opening = plus(cash.opening, new BigDecimal[] {
                    current.opening().getOrDefault(code, BigDecimal.ZERO),
                    previous.opening().getOrDefault(code, BigDecimal.ZERO)
                });
                cash.closing = plus(cash.closing, new BigDecimal[] {
                    current.closing().getOrDefault(code, BigDecimal.ZERO),
                    previous.closing().getOrDefault(code, BigDecimal.ZERO)
                });
            }
            if (cashBook.contains(str(r, "id")))
                cash.cashBook = plus(cash.cashBook, new BigDecimal[] {
                    current.closing()
                            .getOrDefault(code, BigDecimal.ZERO)
                            .subtract(current.opening().getOrDefault(code, BigDecimal.ZERO)),
                    previous.closing()
                            .getOrDefault(code, BigDecimal.ZERO)
                            .subtract(previous.opening().getOrDefault(code, BigDecimal.ZERO))
                });
        }
        lines.add(line(
                "total",
                "Net increase/(decrease) in cash and cash equivalents",
                null,
                0,
                cash.netChange[0],
                cash.netChange[1]));
        lines.add(line(
                "account",
                "Cash and cash equivalents at the beginning of the year",
                null,
                0,
                cash.opening[0],
                cash.opening[1]));
        BigDecimal[] end = plus(cash.opening, cash.netChange);
        lines.add(line("total", "Cash and cash equivalents at the end of the year", null, 0, end[0], end[1]));
        lines.add(line(
                "note",
                "Cash and cash equivalents in the ledger at the end of the year",
                null,
                0,
                cash.closing[0],
                cash.closing[1]));
        return statement("cash_flows", "Statement of cash flows", lines);
    }

    /** One line per postable account of a cash-flow category (the negated movement); returns their total. */
    private static BigDecimal[] accountsOf(
            List<Map<String, Object>> lines,
            List<Map<String, Object>> chart,
            Map<String, String> categories,
            String category,
            Figures current,
            Figures previous,
            boolean zero,
            int depth) {
        BigDecimal[] total = zeros();
        for (var r : chart) {
            if (!postable(r) || !category.equals(categories.get(str(r, "id")))) continue;
            BigDecimal[] v = flow(r, current, previous);
            total = plus(total, v);
            if (visible(v, zero, r)) lines.add(line("account", str(r, "name"), str(r, "code"), depth, v[0], v[1]));
        }
        return total;
    }

    /** Cash effect of an account's movement in each year: a debit movement uses cash, a credit movement provides it. */
    private static BigDecimal[] flow(Map<String, Object> r, Figures current, Figures previous) {
        String code = str(r, "code");
        return new BigDecimal[] {
            current.movement().getOrDefault(code, BigDecimal.ZERO).negate(),
            previous.movement().getOrDefault(code, BigDecimal.ZERO).negate()
        };
    }

    private static boolean inventory(Map<String, Object> r, Map<String, Map<String, Object>> byId) {
        Map<String, Object> node = r;
        for (int guard = 0; node != null && guard < 50; guard++) {
            if (INVENTORY.contains(str(node, "code"))) return true;
            var parent = node.get("parent_id");
            node = parent == null ? null : byId.get(parent.toString());
        }
        return false;
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Object> reconciliation(
            String code, String title, BigDecimal[] difference, String detail) {
        var out = new LinkedHashMap<String, Object>();
        out.put("code", code);
        out.put("title", title);
        out.put("status", allZero(difference) ? "OK" : "WARNING");
        out.put("amount", difference[0]);
        out.put("compare", difference[1]);
        out.put("detail", detail);
        return out;
    }

    private static Map<String, Object> statement(String key, String title, List<Map<String, Object>> lines) {
        var out = new LinkedHashMap<String, Object>();
        out.put("key", key);
        out.put("title", title);
        out.put("lines", lines);
        return out;
    }

    private static Map<String, Object> line(
            String kind, String label, String code, int depth, BigDecimal amount, BigDecimal compare) {
        var out = new LinkedHashMap<String, Object>();
        out.put("kind", kind);
        out.put("label", label);
        out.put("code", code);
        out.put("depth", depth);
        out.put("amount", amount);
        out.put("compare", compare);
        return out;
    }

    private static Map<String, Object> figureLine(String kind, String label, Map<String, Object> figure) {
        return line(kind, label, null, 0, dec(figure.get("amount")), dec(figure.get("compare")));
    }

    private static Map<String, Object> yearMap(FiscalCalendar.Year y, String status) {
        var out = new LinkedHashMap<String, Object>(y.toMap());
        out.put("status", status);
        return out;
    }

    private static boolean pl(Map<String, Object> r) {
        return type(r, "INCOME") || type(r, "EXPENSE");
    }

    private static boolean type(Map<String, Object> r, String type) {
        return type.equals(r.get("type"));
    }

    private static boolean postable(Map<String, Object> r) {
        return Boolean.TRUE.equals(r.get("postable"));
    }

    private static boolean visible(BigDecimal[] v, boolean zero, Map<String, Object> r) {
        return !allZero(v) || (zero && Boolean.TRUE.equals(r.get("active")));
    }

    private static BigDecimal[] zeros() {
        return new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO};
    }

    private static BigDecimal[] plus(BigDecimal[] a, BigDecimal[] b) {
        return new BigDecimal[] {a[0].add(b[0]), a[1].add(b[1])};
    }

    private static BigDecimal[] minus(BigDecimal[] a, BigDecimal[] b) {
        return new BigDecimal[] {a[0].subtract(b[0]), a[1].subtract(b[1])};
    }

    private static boolean allZero(BigDecimal[] v) {
        return v[0].signum() == 0 && v[1].signum() == 0;
    }

    private static BigDecimal sum(List<BigDecimal> values) {
        BigDecimal out = BigDecimal.ZERO;
        for (var v : values) out = out.add(v);
        return out;
    }
}
