package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.accounting.AccountingRules.FINANCE;
import static lk.dexlanka.erp.accounting.AccountingRules.blankToNull;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Financial statements (V28, FINANCE and ADMIN) over the general ledger: the profit and loss for a range of posting
 * dates, the balance sheet as of a date and the cash book of a bank or cash account, each with a CSV export whose
 * download is audited.
 *
 * <p>Balances come from {@link AccountingQuery#accounts} (every account's posted balance as of a date, the chart in tree
 * order) and the cash book from {@link AccountingQuery#ledger}, so the statements agree with the chart of accounts, the
 * trial balance and the account ledger by construction. Amounts are exact decimals; each section shows them on its
 * natural side (assets and expenses debit-positive; income, liabilities and equity credit-positive), so a contra account
 * appears with its sign (negative). Header accounts roll up their sub-accounts; top-level headers (ASSETS, INCOME, …)
 * are represented by the section itself.
 *
 * <p>Cost of sales (the documented mapping): the system accounts {@link #COST_OF_SALES} and every account below an
 * EXPENSE header coded {@value #COST_OF_SALES_HEADER}; every other expense account is an operating expense, every income
 * account revenue. The balance sheet adds a computed "Current earnings" line under equity: income less expenses posted up
 * to the date and not yet moved to retained earnings by a V79 year-end closing journal, so assets always equal
 * liabilities plus equity. V79: the profit and loss leaves out closing journals and their reversals.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class StatementsQuery {
    /** Cost of sales: cost of goods sold and the production, quality and inventory variance and scrap accounts. */
    public static final List<String> COST_OF_SALES = List.of(
            "COST_OF_GOODS_SOLD", "SCRAP_EXPENSE", "QUALITY_LOSS", "INVENTORY_ADJUSTMENT", "PURCHASE_PRICE_VARIANCE");

    /** Code of an optional EXPENSE header whose sub-accounts are cost of sales too. */
    public static final String COST_OF_SALES_HEADER = "COST_OF_SALES";

    /** The accounts a cash book starts from (with active accounts grouped with them under a non-top-level header). */
    static final List<String> CASH_CODES = List.of("BANK", "CASH");

    static final int EXPORT_CAP = 5000;

    private final Store s;
    private final AccountingQuery accounting;

    StatementsQuery(Store s, AccountingQuery accounting) {
        this.s = s;
        this.accounting = accounting;
    }

    // ------------------------------------------------------------------ profit and loss

    /**
     * The profit and loss for posting dates {@code from}..{@code to} (defaults: the first of {@code to}'s month, today):
     * revenue, cost of sales, gross profit, operating expenses and net profit, each section rolled up through the chart.
     * {@code compare}: {@code none} (default), {@code previous} (the previous period of equal length: whole calendar
     * months move back by the same number of months, other ranges by the same number of days), {@code year} (the same
     * dates a year earlier) or {@code range} ({@code compareFrom}..{@code compareTo}). Rows with a zero amount in every
     * column are left out unless {@code zero}.
     */
    public Map<String, Object> profitAndLoss(
            Actor a, String from, String to, String compare, String compareFrom, String compareTo, boolean zero) {
        a.allow(FINANCE);
        LocalDate t = date(to, Store.today(), "end date");
        LocalDate f = date(from, t.withDayOfMonth(1), "start date");
        require(!t.isBefore(f), "The end date must be on or after the start date");
        Range comparison = comparison(f, t, compare, compareFrom, compareTo);
        var end = asOf(a, t);
        var columns = new ArrayList<Map<String, BigDecimal>>();
        columns.add(withoutClosing(
                a, minus(end.balances(), asOf(a, f.minusDays(1)).balances()), f, t));
        if (comparison != null)
            columns.add(withoutClosing(
                    a,
                    minus(
                            asOf(a, comparison.to()).balances(),
                            asOf(a, comparison.from().minusDays(1)).balances()),
                    comparison.from(),
                    comparison.to()));
        var chart = end.rows();
        Set<String> cost = costOfSales(chart);
        var revenue = section("revenue", "Revenue", chart, r -> type(r, "INCOME"), -1, columns, zero);
        var costOfSales = section(
                "cost_of_sales",
                "Cost of sales",
                chart,
                r -> type(r, "EXPENSE") && cost.contains(str(r, "id")),
                1,
                columns,
                zero);
        var operating = section(
                "operating_expenses",
                "Operating expenses",
                chart,
                r -> type(r, "EXPENSE") && !cost.contains(str(r, "id")),
                1,
                columns,
                zero);
        BigDecimal[] gross = minus(revenue.totals(), costOfSales.totals());
        BigDecimal[] net = minus(gross, operating.totals());
        var totals = new LinkedHashMap<String, Object>();
        totals.put("revenue", figure(revenue.totals()));
        totals.put("cost_of_sales", figure(costOfSales.totals()));
        totals.put("gross_profit", figure(gross));
        totals.put("operating_expenses", figure(operating.totals()));
        totals.put("net_profit", figure(net));
        var out = new LinkedHashMap<String, Object>();
        out.put("from", f.toString());
        out.put("to", t.toString());
        out.put("comparison", comparison == null ? null : comparison.toMap());
        out.put("zero", zero);
        out.put("sections", List.of(revenue.json(), costOfSales.json(), operating.json()));
        out.put("totals", totals);
        out.put("mapping", Map.of("cost_of_sales", COST_OF_SALES, "header", COST_OF_SALES_HEADER));
        out.put("company", company(a));
        return out;
    }

    // ------------------------------------------------------------------ balance sheet

    /**
     * The balance sheet as of {@code asOf} (default today), optionally beside {@code compareAsOf}: assets, liabilities and
     * equity rolled up through the chart, plus the computed current earnings under equity. {@code balanced} is true when
     * assets equal liabilities plus equity in every column (always, for balanced entries).
     */
    public Map<String, Object> balanceSheet(Actor a, String asOf, String compareAsOf, boolean zero) {
        a.allow(FINANCE);
        LocalDate d = date(asOf, Store.today(), "as-of date");
        LocalDate c = AccountingRules.optionalDate(compareAsOf, "comparison date");
        var end = asOf(a, d);
        var columns = new ArrayList<Map<String, BigDecimal>>();
        columns.add(end.balances());
        if (c != null) columns.add(asOf(a, c).balances());
        var chart = end.rows();
        var assets = section("assets", "Assets", chart, r -> type(r, "ASSET"), 1, columns, zero);
        var liabilities = section("liabilities", "Liabilities", chart, r -> type(r, "LIABILITY"), -1, columns, zero);
        var equity = section("equity", "Equity", chart, r -> type(r, "EQUITY"), -1, columns, zero);
        // Income less expenses up to the date (credit-positive): what year-end closing entries would move to equity.
        BigDecimal[] earnings = new BigDecimal[columns.size()];
        for (int i = 0; i < columns.size(); i++) {
            BigDecimal sum = BigDecimal.ZERO;
            for (var r : chart)
                if (type(r, "INCOME") || type(r, "EXPENSE"))
                    sum = sum.subtract(columns.get(i).getOrDefault(str(r, "id"), BigDecimal.ZERO));
            earnings[i] = sum;
        }
        var earningsRow = new LinkedHashMap<String, Object>();
        earningsRow.put("id", "current-earnings");
        earningsRow.put("code", "");
        earningsRow.put("name", "Current earnings");
        earningsRow.put("type", "EQUITY");
        earningsRow.put("contra", false);
        earningsRow.put("header", false);
        earningsRow.put("active", true);
        earningsRow.put("synthetic", true);
        earningsRow.put("depth", 0);
        earningsRow.put("parent_id", null);
        earningsRow.put("children", 0);
        earningsRow.put(
                "description", "Income less expenses posted up to this date and not yet moved to retained earnings");
        put(earningsRow, earnings);
        @SuppressWarnings("unchecked")
        var equityRows = (List<Map<String, Object>>) equity.json().get("rows");
        equityRows.add(earningsRow);
        BigDecimal[] equityTotal = plus(equity.totals(), earnings);
        put(equity.json(), equityTotal, "total");
        BigDecimal[] liabilitiesAndEquity = plus(liabilities.totals(), equityTotal);
        BigDecimal[] difference = minus(assets.totals(), liabilitiesAndEquity);
        boolean balanced = true;
        for (BigDecimal x : difference) balanced &= x.signum() == 0;
        var totals = new LinkedHashMap<String, Object>();
        totals.put("assets", figure(assets.totals()));
        totals.put("liabilities", figure(liabilities.totals()));
        totals.put("equity", figure(equityTotal));
        totals.put("current_earnings", figure(earnings));
        totals.put("liabilities_and_equity", figure(liabilitiesAndEquity));
        totals.put("difference", figure(difference));
        var out = new LinkedHashMap<String, Object>();
        out.put("asOf", d.toString());
        out.put("compareAsOf", c == null ? null : c.toString());
        out.put("zero", zero);
        out.put("sections", List.of(assets.json(), liabilities.json(), equity.json()));
        out.put("totals", totals);
        out.put("balanced", balanced);
        out.put("company", company(a));
        return out;
    }

    // ------------------------------------------------------------------ cash book

    /**
     * The accounts a cash book can show: {@code BANK}, {@code CASH}, any active postable account below them and any
     * active postable asset account grouped with them under the same header (unless that header is a top-level one such
     * as ASSETS), with their balance today. {@code {items, defaultId}}.
     */
    public Map<String, Object> cashAccounts(Actor a) {
        a.allow(FINANCE);
        var items = s.list("""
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
                SELECT g.id,g.code,g.name,g.active,g.system,g.description,
                       COALESCE((SELECT SUM(l.debit-l.credit) FROM journal_lines l
                                 JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                                 WHERE l.tenant_id=g.tenant_id AND in_company(l.company_id) AND l.account=g.code AND e.posting_date<=?),0) AS balance
                FROM gl_accounts g
                WHERE g.tenant_id=? AND g.id IN (SELECT id FROM tree) AND g.postable AND g.type='ASSET'
                  AND (g.active OR g.code IN ('BANK','CASH'))
                ORDER BY g.code<>'BANK',g.code<>'CASH',g.code
                LIMIT 200""", a.tenant(), a.tenant(), a.tenant(), Store.today(), a.tenant());
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("defaultId", items.isEmpty() ? null : items.getFirst().get("id"));
        return out;
    }

    /**
     * The cash book of one bank or cash account ({@link #cashAccounts}; default BANK) for posting dates {@code from}..
     * {@code to} (defaults: the first of {@code to}'s month, today): the account ledger (opening balance, movements oldest
     * first with the running balance, keyset-paged, closing balance) with receipts (debits) and payments (credits), and
     * for each movement its source document (customer receipt, supplier payment or manual journal: number, own
     * reference, customer or supplier) and the other accounts of the entry.
     */
    public Map<String, Object> cashBook(Actor a, String accountId, String from, String to, int limit, String before) {
        a.allow(FINANCE);
        var account = cashAccount(a, accountId);
        LocalDate t = date(to, Store.today(), "end date");
        LocalDate f = date(from, t.withDayOfMonth(1), "start date");
        require(!t.isBefore(f), "The end date must be on or after the start date");
        var out = new LinkedHashMap<String, Object>(
                accounting.ledger(a, str(account, "id"), f.toString(), t.toString(), limit, before));
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) out.get("items");
        out.put("items", documents(a, str(account, "code"), items));
        @SuppressWarnings("unchecked")
        var totals = (Map<String, Object>) out.get("totals");
        out.put("receipts", dec(totals.get("debit")));
        out.put("payments", dec(totals.get("credit")));
        out.put("company", company(a));
        return out;
    }

    private Map<String, Object> cashAccount(Actor a, String accountId) {
        String id = blankToNull(accountId);
        @SuppressWarnings("unchecked")
        var allowed = (List<Map<String, Object>>) cashAccounts(a).get("items");
        if (id == null) {
            require(!allowed.isEmpty(), "The chart of accounts has no bank or cash account");
            return allowed.getFirst();
        }
        s.one("SELECT id FROM gl_accounts WHERE tenant_id=? AND id=?", a.tenant(), id); // 404 when not ours
        return allowed.stream()
                .filter(r -> id.equals(r.get("id")))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.CONFLICT, "Choose a bank or cash account for the cash book"));
    }

    /** Adds each movement's source document and counter accounts (one query for the page). */
    private List<Map<String, Object>> documents(Actor a, String code, List<Map<String, Object>> items) {
        if (items.isEmpty()) return items;
        var ids = items.stream().map(r -> str(r, "entry_id")).distinct().toList();
        var byEntry = new HashMap<String, Map<String, Object>>();
        for (var r : s.list("""
                SELECT e.id AS entry_id,
                       (SELECT string_agg(DISTINCT l.account,', ') FROM journal_lines l
                        WHERE l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id AND l.account<>?) AS counter_accounts,
                       r.id AS receipt_id,r.number AS receipt_number,r.reference AS receipt_reference,rc.name AS customer,
                       p.id AS payment_id,p.number AS payment_number,p.reference AS payment_reference,ps.name AS supplier,
                       m.id AS journal_id,m.number AS journal_number
                FROM journal_entries e
                LEFT JOIN customer_receipts r ON r.tenant_id=e.tenant_id AND in_company(r.company_id) AND (r.entry_id=e.id OR r.reversal_entry_id=e.id)
                LEFT JOIN partners rc ON rc.tenant_id=r.tenant_id AND rc.id=r.customer_id
                LEFT JOIN supplier_payments p ON p.tenant_id=e.tenant_id AND in_company(p.company_id) AND (p.entry_id=e.id OR p.reversal_entry_id=e.id)
                LEFT JOIN partners ps ON ps.tenant_id=p.tenant_id AND ps.id=p.supplier_id
                LEFT JOIN manual_journals m ON m.tenant_id=e.tenant_id AND in_company(m.company_id) AND (m.entry_id=e.id OR m.reversal_entry_id=e.id)
                WHERE e.tenant_id=? AND in_company(e.company_id) AND e.id IN (SELECT jsonb_array_elements_text(?::jsonb))""", code, a.tenant(), s.encode(ids))) byEntry.putIfAbsent(str(r, "entry_id"), r);
        var out = new ArrayList<Map<String, Object>>();
        for (var item : items) {
            var row = new LinkedHashMap<String, Object>(item);
            var doc = byEntry.getOrDefault(str(item, "entry_id"), Map.of());
            row.put("counter_accounts", doc.get("counter_accounts"));
            String type = null;
            Object id = null;
            Object number = item.get("reference");
            Object reference = null;
            Object party = null;
            if (doc.get("receipt_id") != null) {
                type = "CUSTOMER_RECEIPT";
                id = doc.get("receipt_id");
                number = doc.get("receipt_number");
                reference = doc.get("receipt_reference");
                party = doc.get("customer");
            } else if (doc.get("payment_id") != null) {
                type = "SUPPLIER_PAYMENT";
                id = doc.get("payment_id");
                number = doc.get("payment_number");
                reference = doc.get("payment_reference");
                party = doc.get("supplier");
            } else if (doc.get("journal_id") != null) {
                type = "MANUAL_JOURNAL";
                id = doc.get("journal_id");
                number = doc.get("journal_number");
            }
            row.put("document_type", type);
            row.put("document_id", id);
            row.put("document", number);
            row.put("document_reference", reference);
            row.put("party", party);
            row.put("receipt", dec(item.get("debit")));
            row.put("payment", dec(item.get("credit")));
            out.add(row);
        }
        return out;
    }

    // ------------------------------------------------------------------ CSV exports

    /** The profit and loss as CSV: one row per account and section total, then gross and net profit. */
    public String profitAndLossCsv(
            Actor a, String from, String to, String compare, String compareFrom, String compareTo, boolean zero) {
        var pl = profitAndLoss(a, from, to, compare, compareFrom, compareTo, zero);
        @SuppressWarnings("unchecked")
        var comparison = (Map<String, Object>) pl.get("comparison");
        var out = new StringBuilder("﻿");
        header(out, "Profit and loss", pl);
        out.append("Period,")
                .append(cell(pl.get("from")))
                .append(',')
                .append(cell(pl.get("to")))
                .append("\r\n");
        if (comparison != null)
            out.append("Comparison,")
                    .append(cell(comparison.get("from")))
                    .append(',')
                    .append(cell(comparison.get("to")))
                    .append("\r\n");
        statementRows(out, pl, comparison != null);
        @SuppressWarnings("unchecked")
        var totals = (Map<String, Map<String, Object>>) pl.get("totals");
        out.append("\r\n");
        totalLine(out, "Gross profit", totals.get("gross_profit"), comparison != null);
        totalLine(out, "Net profit", totals.get("net_profit"), comparison != null);
        return out.toString();
    }

    /** The balance sheet as CSV: one row per account and section total (current earnings in equity), then the check. */
    public String balanceSheetCsv(Actor a, String asOf, String compareAsOf, boolean zero) {
        var bs = balanceSheet(a, asOf, compareAsOf, zero);
        boolean compare = bs.get("compareAsOf") != null;
        var out = new StringBuilder("﻿");
        header(out, "Balance sheet", bs);
        out.append("As of,").append(cell(bs.get("asOf")));
        if (compare) out.append(",Comparison as of,").append(cell(bs.get("compareAsOf")));
        out.append("\r\n");
        statementRows(out, bs, compare);
        @SuppressWarnings("unchecked")
        var totals = (Map<String, Map<String, Object>>) bs.get("totals");
        out.append("\r\n");
        totalLine(out, "Total liabilities and equity", totals.get("liabilities_and_equity"), compare);
        totalLine(out, "Assets less liabilities and equity", totals.get("difference"), compare);
        return out.toString();
    }

    /**
     * The cash book as CSV (at most {@value #EXPORT_CAP} movements): opening balance, every movement with its document,
     * receipt or payment and running balance, closing balance.
     */
    public String cashBookCsv(Actor a, String accountId, String from, String to) {
        Map<String, Object> first = null;
        var lines = new ArrayList<Map<String, Object>>();
        String cursor = null;
        do {
            var page = cashBook(a, accountId, from, to, 200, cursor);
            if (first == null) first = page;
            @SuppressWarnings("unchecked")
            var items = (List<Map<String, Object>>) page.get("items");
            lines.addAll(items);
            cursor = blankToNull(str(page, "next"));
        } while (cursor != null && lines.size() < EXPORT_CAP);
        @SuppressWarnings("unchecked")
        var account = (Map<String, Object>) first.get("account");
        var out = new StringBuilder("﻿");
        header(out, "Cash book", first);
        out.append("Account,")
                .append(cell(account.get("code")))
                .append(',')
                .append(cell(account.get("name")))
                .append("\r\nPeriod,")
                .append(cell(first.get("from")))
                .append(',')
                .append(cell(first.get("to")))
                .append("\r\n\r\n");
        out.append(
                "Date,Document,Reference,Customer or supplier,Description,Counter accounts,Entry,Receipt,Payment,Balance\r\n");
        out.append(cell(first.get("from")))
                .append(",,,,\"Opening balance\",,,,,")
                .append(number(first.get("opening")))
                .append("\r\n");
        for (var l : lines)
            out.append(String.join(
                            ",",
                            cell(l.get("posting_date")),
                            cell(l.get("document")),
                            cell(l.get("document_reference")),
                            cell(l.get("party")),
                            cell(l.get("description")),
                            cell(l.get("counter_accounts")),
                            cell(l.get("entry_id")),
                            number(l.get("receipt")),
                            number(l.get("payment")),
                            number(l.get("balance"))))
                    .append("\r\n");
        out.append(cell(first.get("to")))
                .append(",,,,\"Closing balance\",,,")
                .append(number(first.get("receipts")))
                .append(',')
                .append(number(first.get("payments")))
                .append(',')
                .append(number(first.get("closing")))
                .append("\r\n");
        if (lines.size() >= EXPORT_CAP && cursor != null)
            out.append("\"Only the first ").append(EXPORT_CAP).append(" movements are listed\"\r\n");
        return out.toString();
    }

    /** Downloads of a statement are audited (which statement, which dates), like the other exports. */
    @Transactional
    public void recordExport(Actor a, String statement, String detail) {
        a.allow(FINANCE);
        s.audit(a, "FINANCIAL_STATEMENT_EXPORTED", statement, detail);
    }

    // ------------------------------------------------------------------ sections and roll-ups

    /** The chart (tree order) and every account's own posted balance (debits minus credits) up to a date. */
    private record Balances(List<Map<String, Object>> rows, Map<String, BigDecimal> balances) {}

    private Balances asOf(Actor a, LocalDate date) {
        @SuppressWarnings("unchecked")
        var rows = (List<Map<String, Object>>)
                accounting.accounts(a, date.toString()).get("items");
        var balances = new HashMap<String, BigDecimal>();
        for (var r : rows) balances.put(str(r, "id"), dec(r.get("balance")));
        return new Balances(rows, balances);
    }

    private record Section(Map<String, Object> json, BigDecimal[] totals) {}

    private static final class Node {
        final Map<String, Object> account;
        final List<Node> children = new ArrayList<>();
        BigDecimal[] amounts;
        boolean visible;

        Node(Map<String, Object> account) {
            this.account = account;
        }
    }

    /**
     * One section: the member postable accounts and the header accounts above them (top-level headers are the section
     * itself), each with its roll-up per column times {@code sign} (+1 debit-positive, −1 credit-positive), in the
     * chart's order (accounts before headers, then by code), depth-first. Rows that are zero in every column are hidden
     * unless {@code zero} (then every active account shows); the totals always include every member.
     */
    private Section section(
            String key,
            String title,
            List<Map<String, Object>> chart,
            Predicate<Map<String, Object>> member,
            int sign,
            List<Map<String, BigDecimal>> columns,
            boolean zero) {
        var byId = new HashMap<String, Map<String, Object>>();
        for (var r : chart) byId.put(str(r, "id"), r);
        var included = new LinkedHashSet<String>();
        for (var r : chart) {
            if (!postable(r) || !member.test(r)) continue;
            included.add(str(r, "id"));
            Object parent = r.get("parent_id");
            while (parent != null) {
                var p = byId.get(parent.toString());
                if (p == null || p.get("parent_id") == null) break; // a top-level header: the section itself
                included.add(str(p, "id"));
                parent = p.get("parent_id");
            }
        }
        var nodes = new LinkedHashMap<String, Node>();
        for (var r : chart) if (included.contains(str(r, "id"))) nodes.put(str(r, "id"), new Node(r));
        var roots = new ArrayList<Node>();
        for (var node : nodes.values()) {
            Node parent = null;
            Object p = node.account.get("parent_id");
            while (p != null && parent == null) {
                parent = nodes.get(p.toString());
                var up = byId.get(p.toString());
                p = up == null ? null : up.get("parent_id");
            }
            if (parent == null) roots.add(node);
            else parent.children.add(node);
        }
        Comparator<Node> order = Comparator.comparing((Node n) -> postable(n.account) ? 0 : 1)
                .thenComparing(n -> str(n.account, "code"));
        BigDecimal[] totals = zeros(columns.size());
        for (var root : roots) totals = plus(totals, roll(root, sign, columns, zero, order));
        roots.sort(order);
        var rows = new ArrayList<Map<String, Object>>();
        for (var root : roots) flatten(root, null, 0, rows);
        var json = new LinkedHashMap<String, Object>();
        json.put("key", key);
        json.put("title", title);
        put(json, totals, "total");
        json.put("rows", rows);
        return new Section(json, totals);
    }

    private static BigDecimal[] roll(
            Node node, int sign, List<Map<String, BigDecimal>> columns, boolean zero, Comparator<Node> order) {
        BigDecimal[] amounts = zeros(columns.size());
        if (postable(node.account)) {
            String id = str(node.account, "id");
            for (int i = 0; i < columns.size(); i++)
                amounts[i] = columns.get(i).getOrDefault(id, BigDecimal.ZERO).multiply(BigDecimal.valueOf(sign));
            node.visible = !allZero(amounts) || (zero && Boolean.TRUE.equals(node.account.get("active")));
        } else {
            for (var child : node.children) {
                amounts = plus(amounts, roll(child, sign, columns, zero, order));
                node.visible |= child.visible;
            }
            node.children.sort(order);
        }
        node.amounts = amounts;
        return amounts;
    }

    private static void flatten(Node node, String parent, int depth, List<Map<String, Object>> rows) {
        if (!node.visible) return;
        var a = node.account;
        var row = new LinkedHashMap<String, Object>();
        row.put("id", a.get("id"));
        row.put("code", a.get("code"));
        row.put("name", a.get("name"));
        row.put("type", a.get("type"));
        row.put("contra", a.get("contra"));
        row.put("header", !postable(a));
        row.put("active", a.get("active"));
        row.put("synthetic", false);
        row.put("depth", depth);
        row.put("parent_id", parent);
        row.put("children", node.children.stream().filter(c -> c.visible).count());
        put(row, node.amounts);
        rows.add(row);
        for (var child : node.children) flatten(child, str(a, "id"), depth + 1, rows);
    }

    /** {@code amount} (first column) and, with a comparison, {@code compare} and {@code difference}. */
    private static void put(Map<String, Object> row, BigDecimal[] amounts) {
        put(row, amounts, "amount");
    }

    private static void put(Map<String, Object> row, BigDecimal[] amounts, String key) {
        row.put(key, amounts[0]);
        if (amounts.length > 1) {
            String prefix = key.equals("amount") ? "" : key + "_";
            row.put(prefix + "compare", amounts[1]);
            row.put(prefix + "difference", amounts[0].subtract(amounts[1]));
        }
    }

    private static Map<String, Object> figure(BigDecimal[] amounts) {
        var out = new LinkedHashMap<String, Object>();
        put(out, amounts);
        return out;
    }

    /**
     * V79: the movements of {@code from}..{@code to} less those of year-end closing journals and their reversals, so that
     * profit or loss never shows the transfer of the year's result to retained earnings.
     */
    private Map<String, BigDecimal> withoutClosing(
            Actor a, Map<String, BigDecimal> movements, LocalDate from, LocalDate to) {
        var closing = s.list("""
                SELECT g.id,SUM(l.debit-l.credit) AS amount
                FROM journal_lines l
                JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                JOIN gl_accounts g ON g.tenant_id=l.tenant_id AND g.code=l.account
                WHERE l.tenant_id=? AND in_company(l.company_id) AND e.posting_date BETWEEN ? AND ?
                  AND EXISTS (SELECT 1 FROM journal_entries c WHERE c.tenant_id=e.tenant_id AND in_company(c.company_id) AND c.source='CLOSING'
                              AND (c.id=e.id OR c.id=e.reverses_entry_id))
                GROUP BY g.id""", a.tenant(), from, to);
        if (closing.isEmpty()) return movements;
        var out = new HashMap<String, BigDecimal>(movements);
        for (var r : closing) out.merge(str(r, "id"), dec(r.get("amount")).negate(), BigDecimal::add);
        return out;
    }

    /** Accounts classified as cost of sales: the fixed codes, a COST_OF_SALES header and everything below it. */
    static Set<String> costOfSales(List<Map<String, Object>> chart) {
        var byId = new HashMap<String, Map<String, Object>>();
        for (var r : chart) byId.put(str(r, "id"), r);
        var out = new HashSet<String>();
        for (var r : chart) {
            if (!type(r, "EXPENSE")) continue;
            if (COST_OF_SALES.contains(str(r, "code"))) {
                out.add(str(r, "id"));
                continue;
            }
            Object p = r.get("id");
            var seen = new HashSet<String>();
            while (p != null && seen.add(p.toString())) {
                var up = byId.get(p.toString());
                if (up == null) break;
                if (COST_OF_SALES_HEADER.equals(str(up, "code")) && !postable(up)) {
                    out.add(str(r, "id"));
                    break;
                }
                p = up.get("parent_id");
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ comparison periods

    /** A comparison range and how it was chosen. */
    record Range(String mode, LocalDate from, LocalDate to) {
        Map<String, Object> toMap() {
            return Map.of("mode", mode, "from", from.toString(), "to", to.toString());
        }
    }

    static Range comparison(LocalDate f, LocalDate t, String compare, String compareFrom, String compareTo) {
        String mode = blankToNull(compare) == null ? "none" : compare.strip().toLowerCase(Locale.ROOT);
        switch (mode) {
            case "none":
                return null;
            case "previous": {
                boolean months = f.getDayOfMonth() == 1 && t.getDayOfMonth() == t.lengthOfMonth();
                if (months) {
                    long count = ChronoUnit.MONTHS.between(f, t.plusDays(1));
                    return new Range(mode, f.minusMonths(count), f.minusDays(1));
                }
                long days = ChronoUnit.DAYS.between(f, t);
                LocalDate end = f.minusDays(1);
                return new Range(mode, end.minusDays(days), end);
            }
            case "year": {
                LocalDate end = t.minusYears(1);
                if (t.getDayOfMonth() == t.lengthOfMonth()) end = end.withDayOfMonth(end.lengthOfMonth());
                return new Range(mode, f.minusYears(1), end);
            }
            case "range": {
                LocalDate cf = AccountingRules.optionalDate(compareFrom, "comparison start date");
                LocalDate ct = AccountingRules.optionalDate(compareTo, "comparison end date");
                if (cf == null || ct == null)
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST, "Choose the start and end dates of the comparison period");
                require(!ct.isBefore(cf), "The comparison period must end on or after its start");
                return new Range(mode, cf, ct);
            }
            default:
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Compare with none, previous, year or range");
        }
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> company(Actor a) {
        return s.one("SELECT name,currency FROM tenants WHERE id=?", a.tenant());
    }

    private static LocalDate date(String value, LocalDate fallback, String what) {
        var parsed = AccountingRules.optionalDate(value, what);
        return parsed == null ? fallback : parsed;
    }

    private static boolean type(Map<String, Object> r, String type) {
        return type.equals(r.get("type"));
    }

    private static boolean postable(Map<String, Object> r) {
        return Boolean.TRUE.equals(r.get("postable"));
    }

    private static Map<String, BigDecimal> minus(Map<String, BigDecimal> a, Map<String, BigDecimal> b) {
        var out = new HashMap<String, BigDecimal>(a);
        b.forEach((k, v) -> out.merge(k, v.negate(), BigDecimal::add));
        return out;
    }

    private static BigDecimal[] zeros(int n) {
        var out = new BigDecimal[n];
        java.util.Arrays.fill(out, BigDecimal.ZERO);
        return out;
    }

    private static BigDecimal[] plus(BigDecimal[] a, BigDecimal[] b) {
        var out = new BigDecimal[a.length];
        for (int i = 0; i < a.length; i++) out[i] = a[i].add(b[i]);
        return out;
    }

    private static BigDecimal[] minus(BigDecimal[] a, BigDecimal[] b) {
        var out = new BigDecimal[a.length];
        for (int i = 0; i < a.length; i++) out[i] = a[i].subtract(b[i]);
        return out;
    }

    private static boolean allZero(BigDecimal[] amounts) {
        for (BigDecimal x : amounts) if (x.signum() != 0) return false;
        return true;
    }

    private static void header(StringBuilder out, String title, Map<String, Object> statement) {
        @SuppressWarnings("unchecked")
        var company = (Map<String, Object>) statement.get("company");
        out.append(cell(title)).append(',').append(cell(company.get("name"))).append("\r\n");
    }

    private static void statementRows(StringBuilder out, Map<String, Object> statement, boolean compare) {
        out.append("\r\nSection,Code,Account,Level,Amount").append(compare ? ",Comparison,Difference" : "");
        out.append("\r\n");
        @SuppressWarnings("unchecked")
        var sections = (List<Map<String, Object>>) statement.get("sections");
        for (var section : sections) {
            @SuppressWarnings("unchecked")
            var rows = (List<Map<String, Object>>) section.get("rows");
            for (var r : rows) {
                out.append(String.join(
                        ",",
                        cell(section.get("title")),
                        cell(r.get("code")),
                        cell(r.get("name")),
                        String.valueOf(((Number) r.get("depth")).intValue() + 1),
                        number(r.get("amount"))));
                if (compare)
                    out.append(',').append(number(r.get("compare"))).append(',').append(number(r.get("difference")));
                out.append("\r\n");
            }
            out.append(String.join(
                    ",",
                    cell(section.get("title")),
                    "",
                    cell("Total " + str(section, "title").toLowerCase(Locale.ROOT)),
                    "",
                    number(section.get("total"))));
            if (compare)
                out.append(',')
                        .append(number(section.get("total_compare")))
                        .append(',')
                        .append(number(section.get("total_difference")));
            out.append("\r\n");
        }
    }

    private static void totalLine(StringBuilder out, String label, Map<String, Object> figure, boolean compare) {
        out.append(String.join(",", "", "", cell(label), "", number(figure.get("amount"))));
        if (compare)
            out.append(',').append(number(figure.get("compare"))).append(',').append(number(figure.get("difference")));
        out.append("\r\n");
    }

    static String cell(Object value) {
        String raw = value == null ? "" : value.toString();
        if (!raw.isEmpty() && "=+-@\t\r".indexOf(raw.charAt(0)) >= 0) raw = "'" + raw;
        return "\"" + raw.replace("\"", "\"\"") + "\"";
    }

    static String number(Object value) {
        return value == null ? "" : dec(value).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
