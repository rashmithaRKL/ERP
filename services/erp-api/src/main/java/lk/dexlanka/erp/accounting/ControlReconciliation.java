package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.CONTROL;
import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.MAX_REFERENCES;
import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.STOCK;
import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.readable;
import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.workspace;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.accounting.DailyReconciliationQuery.Line;
import lk.dexlanka.erp.payables.PayablesQuery;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.receivables.StatementQuery;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * MB-27f control-account and stock lines: receivables, payables and supplier advances against their control accounts
 * at the end of the day and for the day's change, the receivables and payables ageing totals (the very reports the
 * Receivables and Payables pages show) against the same accounts, and the stock ledger against the inventory accounts
 * (in total, per account and for the day). Manual journals and reversals on these accounts never reach a subledger, so
 * they are listed as {@code JOURNAL_ENTRY} references: on a flagged line they are the usual cause.
 */
final class ControlReconciliation {
    private ControlReconciliation() {}

    static final List<String> INVENTORY = List.of("RAW_INVENTORY", "FG_INVENTORY");
    private static final List<String> RECEIVABLES = List.of("ACCOUNTS_RECEIVABLE", "CUSTOMER_ADVANCES");

    /** The day's postings (debits − credits) of the control and inventory accounts. */
    static Map<String, BigDecimal> dayPostings(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        var out = new HashMap<String, BigDecimal>();
        for (var r : named.queryForList(
                """
                SELECT l.account,COALESCE(SUM(l.debit-l.credit),0) AS amount
                FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                WHERE l.tenant_id=:t AND in_company(l.company_id) AND e.posting_date=:d AND l.account IN (:accounts)
                GROUP BY l.account""", new MapSqlParameterSource(p.getValues()).addValue("accounts", SubledgerBalances.CONTROL_ACCOUNTS)))
            out.put(str(r, "account"), dec(r.get("amount")));
        return out;
    }

    // ------------------------------------------------------------------ receivables and payables

    static List<Line> controls(
            NamedParameterJdbcTemplate named,
            StatementQuery customerAgeing,
            PayablesQuery supplierAgeing,
            Actor a,
            MapSqlParameterSource p,
            Map<String, BigDecimal> ledger,
            Map<String, BigDecimal> day) {
        LocalDate d = (LocalDate) p.getValue("d");
        var before = SubledgerBalances.params((String) p.getValue("t"), d.minusDays(1));
        var receivables = SubledgerBalances.receivables(named, p);
        var receivablesBefore = SubledgerBalances.receivables(named, before);
        var payables = SubledgerBalances.payables(named, p);
        var payablesBefore = SubledgerBalances.payables(named, before);

        var ar = line("AR_CONTROL", "Customer open items against receivables", "BALANCE", RECEIVABLES);
        ar.source = receivables.total();
        ar.ledger = SubledgerBalances.Receivables.control(ledger);
        ar.detail =
                "Invoices and refunds less credit notes, receipts and write-offs " + readable(receivables.documents())
                        + ", plus uninvoiced deliveries less uncredited returns " + readable(receivables.unbilled())
                        + ", against receivables less customer advances";
        ar.link("/receivables?tab=balances", "Open customer balances");
        manualEntries(named, p, ar, false);

        var arDay = line(
                "AR_CONTROL_DAY", "The day's change in customer open items against receivables", "DAY", RECEIVABLES);
        arDay.source = receivables.total().subtract(receivablesBefore.total());
        arDay.ledger = SubledgerBalances.Receivables.control(day);
        arDay.detail = "Customer open items at the end of the day less the day before, against the day's postings to"
                + " receivables and customer advances";
        arDay.link("/receivables?tab=balances", "Open customer balances");
        manualEntries(named, p, arDay, true);

        var totals = totals(customerAgeing.ageing(a, d.toString(), null, false, 1, null));
        var arAgeing = line("AR_AGEING", "Receivables ageing total against receivables", "BALANCE", RECEIVABLES);
        BigDecimal uninvoiced = dec(totals.get("uninvoiced"));
        arAgeing.component("Not yet due", dec(totals.get("not_due")))
                .component("1–30 days overdue", dec(totals.get("days_1_30")))
                .component("31–60 days overdue", dec(totals.get("days_31_60")))
                .component("61–90 days overdue", dec(totals.get("days_61_90")))
                .component("Over 90 days overdue", dec(totals.get("days_over_90")))
                .component("Unapplied receipts", dec(totals.get("unapplied")).negate())
                .component("Delivered, not invoiced", uninvoiced)
                .component(
                        "Returns awaiting a credit note", receivables.unbilled().subtract(uninvoiced));
        arAgeing.source = dec(totals.get("balance")).add(receivables.unbilled());
        arAgeing.ledger = SubledgerBalances.Receivables.control(ledger);
        arAgeing.detail = "The customer ageing (" + readable(dec(totals.get("balance")))
                + " open by days past due, less unapplied receipts) plus " + readable(receivables.unbilled())
                + " delivered but not yet invoiced or credited, against receivables less customer advances";
        arAgeing.link("/receivables?tab=balances", "Open customer balances and ageing");
        manualEntries(named, p, arAgeing, false);

        var ap = line("AP_CONTROL", "Supplier open items against payables", "BALANCE", List.of("ACCOUNTS_PAYABLE"));
        ap.source = payables.payables();
        ap.ledger = SubledgerBalances.Payables.control(ledger);
        ap.detail = "Supplier invoices less debit notes, payments and write-offs, against accounts payable";
        ap.link("/payables?tab=balances", "Open supplier balances");
        manualEntries(named, p, ap, false);

        var apDay = line(
                "AP_CONTROL_DAY",
                "The day's change in supplier open items against payables",
                "DAY",
                List.of("ACCOUNTS_PAYABLE"));
        apDay.source = payables.payables().subtract(payablesBefore.payables());
        apDay.ledger = SubledgerBalances.Payables.control(day);
        apDay.detail = "Supplier open items at the end of the day less the day before, against the day's postings to"
                + " accounts payable";
        apDay.link("/payables?tab=balances", "Open supplier balances");
        manualEntries(named, p, apDay, true);

        var advances = line(
                "AP_ADVANCES",
                "Open supplier advances against supplier advances",
                "BALANCE",
                List.of("SUPPLIER_ADVANCES"));
        advances.source = payables.advances();
        advances.ledger = SubledgerBalances.Payables.advancesControl(ledger);
        advances.detail = "Unapplied supplier payments less refunds and write-offs, against supplier advances";
        advances.link("/payables?tab=balances", "Open supplier balances");
        manualEntries(named, p, advances, false);

        var advancesDay = line(
                "AP_ADVANCES_DAY",
                "The day's change in open supplier advances against supplier advances",
                "DAY",
                List.of("SUPPLIER_ADVANCES"));
        advancesDay.source = payables.advances().subtract(payablesBefore.advances());
        advancesDay.ledger = SubledgerBalances.Payables.advancesControl(day);
        advancesDay.detail = "Open supplier advances at the end of the day less the day before, against the day's"
                + " postings to supplier advances";
        advancesDay.link("/payables?tab=balances", "Open supplier balances");
        manualEntries(named, p, advancesDay, true);

        var owed = totals(supplierAgeing.ageing(a, d.toString()));
        var apAgeing = line(
                "AP_AGEING",
                "Payables ageing total against payables less supplier advances",
                "BALANCE",
                List.of("ACCOUNTS_PAYABLE", "SUPPLIER_ADVANCES"));
        apAgeing.component("Current", dec(owed.get("current")))
                .component("1–30 days overdue", dec(owed.get("days_1_30")))
                .component("31–60 days overdue", dec(owed.get("days_31_60")))
                .component("61–90 days overdue", dec(owed.get("days_61_90")))
                .component("Over 90 days overdue", dec(owed.get("days_over_90")))
                .component("Open debit notes", dec(owed.get("debit_notes")).negate())
                .component("Open advances", dec(owed.get("advances")).negate());
        BigDecimal timing = ageingTiming(named, p);
        if (timing.signum() != 0)
            apAgeing.component("Dated on one side of the day, posted on the other (timing)", timing.negate());
        apAgeing.source = dec(owed.get("balance")).subtract(timing);
        apAgeing.ledger =
                SubledgerBalances.Payables.control(ledger).subtract(SubledgerBalances.Payables.advancesControl(ledger));
        apAgeing.detail = "The supplier ageing (open invoices by days past due, less open debit notes and advances)"
                + (timing.signum() == 0
                        ? ""
                        : ", less " + readable(timing) + " for invoices and debit notes the ageing dates by their own"
                                + " date while the ledger has them on another posting date")
                + ", against accounts payable less supplier advances. Goods received not invoiced ("
                + readable(dec(owed.get("grni"))) + ") are in GRNI and not compared here";
        apAgeing.link("/payables?tab=balances", "Open supplier balances and ageing");
        manualEntries(named, p, apAgeing, false);
        return List.of(ar, arDay, arAgeing, ap, apDay, advances, advancesDay, apAgeing);
    }

    /**
     * The supplier ageing dates invoices by invoice date and debit notes by note date; the ledger has them on their
     * posting date (an invoice entered after its date) and creation date. Everything applied to such a document
     * (payments, advances, debit notes, write-offs, refunds) is on both sides, so a document the ageing counts and the
     * ledger does not yet is its whole amount, and one the ledger counts and the ageing does not yet is its amount less
     * what was applied to it by the day. Returns what the ageing counts less what the ledger counts.
     */
    private static BigDecimal ageingTiming(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        return dec(named.queryForObject("""
                SELECT COALESCE((
                  SELECT SUM(CASE WHEN si.invoice_date<=:d
                                  THEN GREATEST(si.total_amount-COALESCE(a.applied,0),0)+COALESCE(a.applied,0)
                                  ELSE -(si.total_amount-COALESCE(a.applied,0)) END)
                  FROM supplier_invoices si
                  LEFT JOIN LATERAL (
                      SELECT SUM(x.amount) AS applied FROM payable_allocations x
                      WHERE x.tenant_id=si.tenant_id AND in_company(x.company_id) AND x.invoice_id=si.id AND x.allocation_date<=:d) a ON true
                  WHERE si.tenant_id=:t AND in_company(si.company_id) AND (si.invoice_date<=:d)<>(si.posting_date<=:d)),0)
                + COALESCE((
                  SELECT SUM(CASE WHEN n.note_date<=:d
                                  THEN -GREATEST(n.total_amount-COALESCE(a.applied,0),0)-COALESCE(a.applied,0)
                                  ELSE n.total_amount-COALESCE(a.applied,0) END)
                  FROM supplier_debit_notes n
                  LEFT JOIN LATERAL (
                      SELECT SUM(x.amount) AS applied FROM payable_allocations x
                      WHERE x.tenant_id=n.tenant_id AND in_company(x.company_id) AND x.debit_note_id=n.id AND x.allocation_date<=:d) a ON true
                  WHERE n.tenant_id=:t AND in_company(n.company_id)
                    AND (n.note_date<=:d)<>((n.created_at AT TIME ZONE 'Asia/Colombo')::date<=:d)),0)""", p, BigDecimal.class));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> totals(Map<String, Object> ageing) {
        return (Map<String, Object>) ageing.get("totals");
    }

    private static Line line(String code, String title, String basis, List<String> accounts) {
        var line = new Line(CONTROL, code, title, basis);
        line.scope = workspace();
        line.accounts.addAll(accounts);
        return line;
    }

    /**
     * Manual journals and reversals on the line's accounts (of the day, or up to the day newest first), as references.
     */
    static void manualEntries(NamedParameterJdbcTemplate named, MapSqlParameterSource p, Line line, boolean day) {
        var rows = named.queryForList(
                """
                SELECT e.id,e.reference,e.posting_date,COUNT(*) OVER () AS total
                FROM journal_entries e
                WHERE e.tenant_id=:t AND in_company(e.company_id) AND e.source NOT IN ('SYSTEM','CLOSING') AND e.posting_date %s :d
                  AND EXISTS (SELECT 1 FROM journal_lines l
                              WHERE l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id AND l.account IN (:accounts))
                ORDER BY e.posting_date DESC,e.created_at DESC,e.id DESC LIMIT :cap""".formatted(day ? "=" : "<="),
                new MapSqlParameterSource(p.getValues())
                        .addValue("accounts", line.accounts)
                        .addValue("cap", MAX_REFERENCES));
        if (rows.isEmpty()) return;
        long before = line.referenceCount;
        long manual = ((Number) rows.getFirst().get("total")).longValue();
        for (var r : rows) line.entry(r.get("id"), r.get("reference"), r.get("posting_date"));
        line.referenceCount = before + manual;
        line.detail += ". " + manual + " manual journal or reversal" + (manual == 1 ? "" : "s") + " on these accounts "
                + (day ? "this day" : "to date") + (manual == 1 ? " is" : " are")
                + " listed; no subledger includes them";
    }

    // ------------------------------------------------------------------ stock

    static List<Line> stock(
            NamedParameterJdbcTemplate named,
            MapSqlParameterSource p,
            Map<String, BigDecimal> ledger,
            Map<String, BigDecimal> day) {
        var stock = SubledgerBalances.stock(named, p);
        var value = new Line(STOCK, "STOCK_VALUE", "Stock valuation against the inventory accounts", "BALANCE");
        value.scope = workspace();
        value.accounts.addAll(INVENTORY);
        value.source = stock.total();
        value.ledger = SubledgerBalances.Stock.control(ledger);
        value.detail = "Materials " + readable(stock.raw()) + " and finished goods " + readable(stock.finished())
                + " on hand. Work in progress "
                + readable(
                        SubledgerBalances.balance(ledger, "WIP").add(SubledgerBalances.balance(ledger, "REWORK_WIP")))
                + " is held on open orders";
        value.link("/inventory?tab=ledger", "Open the stock ledger");
        manualEntries(named, p, value, false);

        var lines = new ArrayList<Line>(List.of(value));
        for (String account : INVENTORY) {
            BigDecimal source = account.equals("FG_INVENTORY") ? stock.finished() : stock.raw();
            BigDecimal posted = SubledgerBalances.balance(ledger, account);
            if (source.signum() == 0 && posted.signum() == 0) continue;
            var line = new Line(STOCK, "STOCK_VALUE_ACCOUNT", "Stock valuation against " + account, "BALANCE");
            var scope = new java.util.LinkedHashMap<String, Object>();
            scope.put("type", "ACCOUNT");
            scope.put("code", account);
            scope.put("name", account.equals("FG_INVENTORY") ? "Finished goods inventory" : "Materials inventory");
            line.scope = scope;
            line.accounts.add(account);
            line.source = source;
            line.ledger = posted;
            line.detail = account.equals("FG_INVENTORY")
                    ? "Stock-ledger value of finished goods, against the finished-goods inventory account"
                    : "Stock-ledger value of every other stocked type (materials, semi-finished, packaging, spare"
                            + " parts, trading goods, consumables), against the materials inventory account";
            line.link("/inventory?tab=ledger", "Open the stock ledger");
            manualEntries(named, p, line, false);
            lines.add(line);
        }

        var movement = new Line(STOCK, "STOCK_MOVEMENT", "The day's stock movements against inventory postings", "DAY");
        movement.scope = workspace();
        movement.accounts.addAll(INVENTORY);
        var reasons = new ArrayList<String>();
        for (var r : named.queryForList(
                "SELECT l.reason,COUNT(*) AS n,COALESCE(SUM(l.value_delta),0) AS value FROM stock_ledger l %s WHERE l.tenant_id=:t AND in_company(l.company_id) AND %s=:d GROUP BY l.reason ORDER BY abs(SUM(l.value_delta)) DESC,l.reason"
                        .formatted(SubledgerBalances.STOCK_DATE_JOINS, SubledgerBalances.STOCK_DATE),
                p)) {
            movement.source = movement.source.add(dec(r.get("value")));
            reasons.add(r.get("reason") + " " + readable(dec(r.get("value"))));
        }
        movement.ledger =
                SubledgerBalances.balance(day, "RAW_INVENTORY").add(SubledgerBalances.balance(day, "FG_INVENTORY"));
        movement.detail = reasons.isEmpty()
                ? "No stock moved"
                : "Stock-ledger value by reason: " + String.join(", ", reasons.subList(0, Math.min(6, reasons.size())))
                        + (reasons.size() > 6 ? ", …" : "");
        movement.link("/inventory?tab=ledger", "Open the stock ledger");
        if (movement.flagged()) movementBreaks(named, p, movement);
        lines.add(movement);
        return lines;
    }

    /**
     * The drill-down of a flagged day: stock references (document numbers) whose stock-ledger value and inventory
     * postings of the day differ, largest difference first. A manual journal appears as its entry.
     */
    private static void movementBreaks(NamedParameterJdbcTemplate named, MapSqlParameterSource p, Line line) {
        var rows = named.queryForList(
                "WITH s AS (SELECT l.reference,SUM(l.value_delta) AS stock FROM stock_ledger l %s WHERE l.tenant_id=:t AND in_company(l.company_id) AND %s=:d GROUP BY l.reference),"
                                .formatted(SubledgerBalances.STOCK_DATE_JOINS, SubledgerBalances.STOCK_DATE)
                        + """
                         g AS (
                            SELECT e.reference,SUM(jl.debit-jl.credit) AS ledger,MIN(e.id) AS entry_id,
                                   COUNT(DISTINCT e.id) AS entries,bool_or(e.source<>'SYSTEM') AS manual
                            FROM journal_entries e
                            JOIN journal_lines jl ON jl.tenant_id=e.tenant_id AND in_company(jl.company_id) AND jl.entry_id=e.id
                            WHERE e.tenant_id=:t AND in_company(e.company_id) AND e.posting_date=:d AND jl.account IN ('RAW_INVENTORY','FG_INVENTORY')
                            GROUP BY e.reference
                        ), breaks AS (
                            SELECT COALESCE(s.reference,g.reference) AS reference,
                                   COALESCE(s.stock,0)-COALESCE(g.ledger,0) AS difference,
                                   g.entry_id,g.entries,COALESCE(g.manual,false) AS manual
                            FROM s FULL JOIN g ON g.reference=s.reference
                            WHERE COALESCE(s.stock,0)<>COALESCE(g.ledger,0)
                        )
                        SELECT *,COUNT(*) OVER () AS total FROM breaks
                        ORDER BY abs(difference) DESC,reference LIMIT :cap""",
                new MapSqlParameterSource(p.getValues()).addValue("cap", MAX_REFERENCES));
        if (rows.isEmpty()) return;
        long before = line.referenceCount;
        for (var r : rows) {
            var entries = (Number) r.get("entries");
            boolean single = entries != null && entries.intValue() == 1;
            if (Boolean.TRUE.equals(r.get("manual")) && single)
                line.entry(r.get("entry_id"), r.get("reference"), p.getValue("d"));
            else
                line.reference(
                        "STOCK_REFERENCE",
                        null,
                        r.get("reference"),
                        single ? r.get("entry_id") : null,
                        p.getValue("d"));
        }
        line.referenceCount = before + ((Number) rows.getFirst().get("total")).longValue();
        line.detail += ". References are the document numbers whose stock value and inventory postings differ";
    }
}
