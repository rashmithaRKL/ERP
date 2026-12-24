package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.receivables.ReceivablesRules.FINANCE;
import static lk.dexlanka.erp.receivables.ReceivablesRules.SALES;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Customer balances, ageing and statements (V26; FINANCE, SALES and ADMIN), all as of a business date.
 *
 * <p>The statement balance is document-based: posted invoices (gross, on the invoice date) less credit notes, less
 * receipts, plus receipt reversals; V46 adds refunds (plus) and their reversals (minus), posted write-offs (minus, on
 * the write-off date) and their reversals (plus). Ageing splits it into the open amount of each invoice as of the date by days past
 * due (current = not yet due, 1-30, 31-60, 61-90, over 90) less the receipts' unapplied advances. The reconciliation
 * adds what is in ACCOUNTS_RECEIVABLE without being invoiced yet (delivered, not invoiced net; returns of invoiced
 * deliveries awaiting a credit note), so that the ledger-basis balance of all customers equals ACCOUNTS_RECEIVABLE less
 * CUSTOMER_ADVANCES as of the same date.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class StatementQuery {
    /** Statement lines of one customer between two dates (named parameters :t, :c, :from, :to). */
    private static final String LINES = """
            SELECT * FROM (
              SELECT i.invoice_date AS date,'INVOICE' AS type,i.id,i.number,COALESCE(i.customer_reference,'') AS reference,
                     'Invoice due ' || i.due_date AS description,i.gross_amount AS debit,0::numeric AS credit,i.posted_at AS at
              FROM customer_invoices i
              WHERE i.tenant_id=:t AND in_company(i.company_id) AND i.customer_id=:c AND i.posted_at IS NOT NULL AND i.invoice_date BETWEEN :from AND :to
              UNION ALL
              SELECT c.credit_date,'CREDIT_NOTE',c.id,c.number,inv.number,
                     CASE c.kind WHEN 'RETURN' THEN 'Credit note (return) on ' ELSE 'Credit note on ' END || inv.number,
                     0,c.gross_amount,c.created_at
              FROM customer_credit_notes c JOIN customer_invoices inv ON inv.tenant_id=c.tenant_id AND in_company(inv.company_id) AND inv.id=c.invoice_id
              WHERE c.tenant_id=:t AND in_company(c.company_id) AND c.customer_id=:c AND c.credit_date BETWEEN :from AND :to
              UNION ALL
              SELECT r.receipt_date,'RECEIPT',r.id,r.number,COALESCE(r.reference,''),
                     'Payment received (' || lower(replace(r.method,'_',' ')) || ')',0,r.amount,r.created_at
              FROM customer_receipts r
              WHERE r.tenant_id=:t AND in_company(r.company_id) AND r.customer_id=:c AND r.receipt_date BETWEEN :from AND :to
              UNION ALL
              SELECT r.reversed_on,'RECEIPT_REVERSAL',r.id,r.number,COALESCE(r.reference,''),
                     'Payment reversed: ' || r.reversal_reason,r.amount,0,r.reversed_at
              FROM customer_receipts r
              WHERE r.tenant_id=:t AND in_company(r.company_id) AND r.customer_id=:c AND r.status='REVERSED' AND r.reversed_on BETWEEN :from AND :to
              UNION ALL
              SELECT f.refund_date,'REFUND',f.id,f.number,COALESCE(f.reference,''),
                     'Refund paid (' || lower(replace(f.method,'_',' ')) || ') from the advance of ' || rr.number,
                     f.amount,0,f.created_at
              FROM customer_refunds f JOIN customer_receipts rr ON rr.tenant_id=f.tenant_id AND in_company(rr.company_id) AND rr.id=f.receipt_id
              WHERE f.tenant_id=:t AND in_company(f.company_id) AND f.customer_id=:c AND f.refund_date BETWEEN :from AND :to
              UNION ALL
              SELECT f.reversed_on,'REFUND_REVERSAL',f.id,f.number,COALESCE(f.reference,''),
                     'Refund reversed: ' || f.reversal_reason,0,f.amount,f.reversed_at
              FROM customer_refunds f
              WHERE f.tenant_id=:t AND in_company(f.company_id) AND f.customer_id=:c AND f.status='REVERSED' AND f.reversed_on BETWEEN :from AND :to
              UNION ALL
              SELECT w.write_off_date,'WRITE_OFF',w.id,w.number,wi.number,
                     'Written off on ' || wi.number || ': ' || w.reason,0,w.amount,w.posted_at
              FROM customer_write_offs w JOIN customer_invoices wi ON wi.tenant_id=w.tenant_id AND in_company(wi.company_id) AND wi.id=w.invoice_id
              WHERE w.tenant_id=:t AND in_company(w.company_id) AND w.customer_id=:c AND w.status IN ('POSTED','REVERSED')
                AND w.write_off_date BETWEEN :from AND :to
              UNION ALL
              SELECT w.reversed_on,'WRITE_OFF_REVERSAL',w.id,w.number,wi.number,
                     'Write-off reversed (debt recovered): ' || w.reversal_reason,w.amount,0,w.reversed_at
              FROM customer_write_offs w JOIN customer_invoices wi ON wi.tenant_id=w.tenant_id AND in_company(wi.company_id) AND wi.id=w.invoice_id
              WHERE w.tenant_id=:t AND in_company(w.company_id) AND w.customer_id=:c AND w.status='REVERSED' AND w.reversed_on BETWEEN :from AND :to
            ) x ORDER BY x.date,x.at,x.number""";

    /** Document-basis balance of one customer at the end of :d. */
    private static final String BALANCE = """
            SELECT COALESCE((SELECT SUM(gross_amount) FROM customer_invoices
                             WHERE tenant_id=:t AND in_company(customer_invoices.company_id) AND customer_id=:c AND posted_at IS NOT NULL AND invoice_date<=:d),0)
                 - COALESCE((SELECT SUM(gross_amount) FROM customer_credit_notes
                             WHERE tenant_id=:t AND in_company(customer_credit_notes.company_id) AND customer_id=:c AND credit_date<=:d),0)
                 - COALESCE((SELECT SUM(amount) FROM customer_receipts
                             WHERE tenant_id=:t AND in_company(customer_receipts.company_id) AND customer_id=:c AND receipt_date<=:d),0)
                 + COALESCE((SELECT SUM(amount) FROM customer_receipts
                             WHERE tenant_id=:t AND in_company(customer_receipts.company_id) AND customer_id=:c AND status='REVERSED' AND reversed_on<=:d),0)
                 + COALESCE((SELECT SUM(amount) FROM customer_refunds
                             WHERE tenant_id=:t AND in_company(customer_refunds.company_id) AND customer_id=:c AND refund_date<=:d),0)
                 - COALESCE((SELECT SUM(amount) FROM customer_refunds
                             WHERE tenant_id=:t AND in_company(customer_refunds.company_id) AND customer_id=:c AND status='REVERSED' AND reversed_on<=:d),0)
                 - COALESCE((SELECT SUM(amount) FROM customer_write_offs
                             WHERE tenant_id=:t AND in_company(customer_write_offs.company_id) AND customer_id=:c AND status IN ('POSTED','REVERSED')
                               AND write_off_date<=:d),0)
                 + COALESCE((SELECT SUM(amount) FROM customer_write_offs
                             WHERE tenant_id=:t AND in_company(customer_write_offs.company_id) AND customer_id=:c AND status='REVERSED' AND reversed_on<=:d),0)""";

    /**
     * What ACCOUNTS_RECEIVABLE holds for one customer beyond the statement balance at the end of :d: dispatch net less
     * returns, less the delivered net taken over by posted invoices, plus the return credits that return credit notes
     * replaced.
     */
    private static final String UNBILLED = """
            SELECT COALESCE((SELECT SUM(d.revenue_amount) FROM deliveries d
                             JOIN sales_orders so ON so.tenant_id=d.tenant_id AND in_company(so.company_id) AND so.id=d.sales_order_id
                             WHERE d.tenant_id=:t AND in_company(d.company_id) AND so.customer_id=:c
                               AND (d.created_at AT TIME ZONE 'Asia/Colombo')::date<=:d),0)
                 - COALESCE((SELECT SUM(r.credit_amount) FROM customer_returns r
                             JOIN sales_orders so ON so.tenant_id=r.tenant_id AND in_company(so.company_id) AND so.id=r.sales_order_id
                             WHERE r.tenant_id=:t AND in_company(r.company_id) AND so.customer_id=:c
                               AND (r.created_at AT TIME ZONE 'Asia/Colombo')::date<=:d),0)
                 - COALESCE((SELECT SUM(i.delivered_net) FROM customer_invoices i
                             WHERE i.tenant_id=:t AND in_company(i.company_id) AND i.customer_id=:c AND i.posted_at IS NOT NULL AND i.invoice_date<=:d),0)
                 + COALESCE((SELECT SUM(r.credit_amount) FROM customer_credit_notes cn
                             JOIN customer_returns r ON r.tenant_id=cn.tenant_id AND in_company(r.company_id) AND r.id=cn.return_id
                             WHERE cn.tenant_id=:t AND in_company(cn.company_id) AND cn.customer_id=:c AND cn.credit_date<=:d),0)""";

    /** Delivered, not invoiced net of one customer at the end of :d (deliveries not on an invoice dated by then). */
    private static final String UNINVOICED = """
            SELECT COALESCE(SUM(d.revenue_amount
                     - COALESCE((SELECT SUM(r.credit_amount) FROM customer_returns r
                                 WHERE r.tenant_id=d.tenant_id AND in_company(r.company_id) AND r.delivery_id=d.id
                                   AND (r.created_at AT TIME ZONE 'Asia/Colombo')::date<=:d),0)),0)
            FROM deliveries d JOIN sales_orders so ON so.tenant_id=d.tenant_id AND in_company(so.company_id) AND so.id=d.sales_order_id
            WHERE d.tenant_id=:t AND in_company(d.company_id) AND so.customer_id=:c AND (d.created_at AT TIME ZONE 'Asia/Colombo')::date<=:d
              AND NOT EXISTS (SELECT 1 FROM customer_invoice_lines l
                              JOIN customer_invoices i ON i.tenant_id=l.tenant_id AND in_company(i.company_id) AND i.id=l.invoice_id
                              WHERE l.tenant_id=d.tenant_id AND in_company(l.company_id) AND l.delivery_id=d.id AND NOT l.cancelled
                                AND i.posted_at IS NOT NULL AND i.invoice_date<=:d)""";

    /**
     * Ageing per customer at the end of :d: open amount of every posted invoice by days past due, unapplied receipt
     * advances and the delivered, not invoiced net. Optional filters :customer and :like; every customer with something
     * open (or every customer when :all).
     */
    private static final String AGEING = """
            WITH inv AS (
              SELECT i.customer_id,(CAST(:d AS date)-i.due_date) AS days,
                     i.gross_amount
                     - COALESCE((SELECT SUM(c.gross_amount) FROM customer_credit_notes c
                                 WHERE c.tenant_id=i.tenant_id AND in_company(c.company_id) AND c.invoice_id=i.id AND c.credit_date<=:d),0)
                     - COALESCE((SELECT SUM(x.amount) FROM customer_receipt_allocations x
                                 WHERE x.tenant_id=i.tenant_id AND in_company(x.company_id) AND x.invoice_id=i.id AND x.allocated_on<=:d),0)
                     - COALESCE((SELECT SUM(w.amount) FROM customer_write_offs w
                                 WHERE w.tenant_id=i.tenant_id AND in_company(w.company_id) AND w.invoice_id=i.id AND w.status IN ('POSTED','REVERSED')
                                   AND w.write_off_date<=:d),0)
                     + COALESCE((SELECT SUM(w.amount) FROM customer_write_offs w
                                 WHERE w.tenant_id=i.tenant_id AND in_company(w.company_id) AND w.invoice_id=i.id AND w.status='REVERSED'
                                   AND w.reversed_on<=:d),0) AS open
              FROM customer_invoices i
              WHERE i.tenant_id=:t AND in_company(i.company_id) AND i.posted_at IS NOT NULL AND i.invoice_date<=:d
            ), buckets AS (
              SELECT customer_id,
                     COALESCE(SUM(open) FILTER (WHERE days<=0),0) AS not_due,
                     COALESCE(SUM(open) FILTER (WHERE days BETWEEN 1 AND 30),0) AS days_1_30,
                     COALESCE(SUM(open) FILTER (WHERE days BETWEEN 31 AND 60),0) AS days_31_60,
                     COALESCE(SUM(open) FILTER (WHERE days BETWEEN 61 AND 90),0) AS days_61_90,
                     COALESCE(SUM(open) FILTER (WHERE days>90),0) AS days_over_90,
                     COUNT(*) FILTER (WHERE open<>0) AS open_invoices,
                     COUNT(*) FILTER (WHERE open<>0 AND days>0) AS overdue_invoices,
                     MAX(days) FILTER (WHERE open<>0) AS oldest_days
              FROM inv GROUP BY customer_id
            ), unapplied AS (
              SELECT r.customer_id,
                     SUM(r.amount
                         - CASE WHEN r.reversed_on IS NOT NULL AND r.reversed_on<=:d THEN r.amount ELSE 0 END
                         - COALESCE((SELECT SUM(x.amount) FROM customer_receipt_allocations x
                                     WHERE x.tenant_id=r.tenant_id AND in_company(x.company_id) AND x.receipt_id=r.id AND x.allocated_on<=:d),0)
                         - COALESCE((SELECT SUM(f.amount) FROM customer_refunds f
                                     WHERE f.tenant_id=r.tenant_id AND in_company(f.company_id) AND f.receipt_id=r.id AND f.refund_date<=:d),0)
                         + COALESCE((SELECT SUM(f.amount) FROM customer_refunds f
                                     WHERE f.tenant_id=r.tenant_id AND in_company(f.company_id) AND f.receipt_id=r.id AND f.status='REVERSED'
                                       AND f.reversed_on<=:d),0)) AS unapplied
              FROM customer_receipts r
              WHERE r.tenant_id=:t AND in_company(r.company_id) AND r.receipt_date<=:d
              GROUP BY r.customer_id
            ), uninvoiced AS (
              SELECT so.customer_id,
                     SUM(d.revenue_amount
                         - COALESCE((SELECT SUM(r.credit_amount) FROM customer_returns r
                                     WHERE r.tenant_id=d.tenant_id AND in_company(r.company_id) AND r.delivery_id=d.id
                                       AND (r.created_at AT TIME ZONE 'Asia/Colombo')::date<=:d),0)) AS uninvoiced,
                     COUNT(*) FILTER (WHERE d.quantity>d.returned) AS deliveries
              FROM deliveries d JOIN sales_orders so ON so.tenant_id=d.tenant_id AND in_company(so.company_id) AND so.id=d.sales_order_id
              WHERE d.tenant_id=:t AND in_company(d.company_id) AND (d.created_at AT TIME ZONE 'Asia/Colombo')::date<=:d
                AND NOT EXISTS (SELECT 1 FROM customer_invoice_lines l
                                JOIN customer_invoices i ON i.tenant_id=l.tenant_id AND in_company(i.company_id) AND i.id=l.invoice_id
                                WHERE l.tenant_id=d.tenant_id AND in_company(l.company_id) AND l.delivery_id=d.id AND NOT l.cancelled
                                  AND i.posted_at IS NOT NULL AND i.invoice_date<=:d)
              GROUP BY so.customer_id
            ), ageing_rows AS (
              SELECT p.id AS customer_id,p.name AS customer,p.active,p.payment_days,p.credit_limit,
                     COALESCE(b.not_due,0) AS not_due,COALESCE(b.days_1_30,0) AS days_1_30,
                     COALESCE(b.days_31_60,0) AS days_31_60,COALESCE(b.days_61_90,0) AS days_61_90,
                     COALESCE(b.days_over_90,0) AS days_over_90,
                     COALESCE(b.days_1_30,0)+COALESCE(b.days_31_60,0)+COALESCE(b.days_61_90,0)+COALESCE(b.days_over_90,0) AS overdue,
                     COALESCE(u.unapplied,0) AS unapplied,
                     COALESCE(b.not_due,0)+COALESCE(b.days_1_30,0)+COALESCE(b.days_31_60,0)+COALESCE(b.days_61_90,0)
                       +COALESCE(b.days_over_90,0)-COALESCE(u.unapplied,0) AS balance,
                     COALESCE(n.uninvoiced,0) AS uninvoiced,COALESCE(n.deliveries,0) AS uninvoiced_deliveries,
                     COALESCE(b.open_invoices,0) AS open_invoices,COALESCE(b.overdue_invoices,0) AS overdue_invoices,
                     GREATEST(COALESCE(b.oldest_days,0),0) AS oldest_days_overdue
              FROM partners p
              LEFT JOIN buckets b ON b.customer_id=p.id
              LEFT JOIN unapplied u ON u.customer_id=p.id
              LEFT JOIN uninvoiced n ON n.customer_id=p.id
              WHERE p.tenant_id=:t AND p.type='CUSTOMER'
                AND (CAST(:customer AS text) IS NULL OR p.id=:customer)
                AND (CAST(:like AS text) IS NULL OR p.name ILIKE :like)
            )
            SELECT * FROM ageing_rows
            WHERE (:all OR not_due<>0 OR overdue<>0 OR unapplied<>0 OR uninvoiced<>0)""";

    private final Store s;
    private final NamedParameterJdbcTemplate named;

    StatementQuery(Store s) {
        this.s = s;
        this.named = new NamedParameterJdbcTemplate(s.db());
    }

    /**
     * Ageing and balances per customer as of {@code asOf} (default today), alphabetical and keyset-paged, with totals
     * over every matching customer. {@code all}: include customers with nothing open.
     */
    public Map<String, Object> ageing(Actor a, String asOf, String q, boolean all, int limit, String before) {
        a.allow(FINANCE, SALES);
        require(limit >= 1 && limit <= 500, "Choose a page size between 1 and 500");
        LocalDate d = asOf(asOf);
        var p = params(a, d).addValue("customer", null).addValue("like", ReceivablesQuery.like(q));
        p.addValue("all", all);
        String cursor = ReceivablesRules.blankToNull(before);
        p.addValue("cursor", cursor);
        p.addValue("limit", limit + 1);
        var rows = named.queryForList(AGEING + """
                         AND (CAST(:cursor AS text) IS NULL OR (customer,customer_id) >
                              (SELECT c.name,c.id FROM partners c WHERE c.tenant_id=:t AND c.id=:cursor))
                        ORDER BY customer,customer_id
                        LIMIT :limit""", p);
        var totals = named.queryForMap("""
                SELECT COUNT(*) AS customers,COALESCE(SUM(not_due),0) AS not_due,COALESCE(SUM(days_1_30),0) AS days_1_30,
                       COALESCE(SUM(days_31_60),0) AS days_31_60,COALESCE(SUM(days_61_90),0) AS days_61_90,
                       COALESCE(SUM(days_over_90),0) AS days_over_90,COALESCE(SUM(overdue),0) AS overdue,
                       COALESCE(SUM(unapplied),0) AS unapplied,COALESCE(SUM(balance),0) AS balance,
                       COALESCE(SUM(uninvoiced),0) AS uninvoiced,COALESCE(SUM(open_invoices),0) AS open_invoices,
                       COALESCE(SUM(overdue_invoices),0) AS overdue_invoices
                FROM (""" + AGEING + ") t", p);
        var more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var out = new LinkedHashMap<String, Object>();
        out.put("asOf", d.toString());
        out.put("items", items);
        out.put("next", more ? items.getLast().get("customer_id") : "");
        out.put("totals", totals);
        return out;
    }

    /**
     * A customer's statement from {@code from} to {@code to} (defaults: the last 90 days to today): opening balance,
     * every document with a running balance, closing balance, ageing at {@code to} and the reconciliation to the
     * ledger basis.
     */
    public Map<String, Object> statement(Actor a, String customerId, String from, String to) {
        a.allow(FINANCE, SALES);
        var customer = s.one("""
                SELECT p.id,p.name,p.email,p.phone,p.billing_address,p.tax_id,p.payment_days,p.credit_limit,p.active
                FROM partners p WHERE p.tenant_id=? AND p.id=? AND p.type='CUSTOMER'""", a.tenant(), customerId);
        LocalDate end = asOf(to);
        LocalDate start = from == null || from.isBlank() ? end.minusDays(90) : ReceivablesRules.date(from, "from date");
        require(!end.isBefore(start), "The statement period ends before it starts");
        require(!start.isBefore(end.minusYears(5)), "Choose a statement period of at most five years");
        var p = params(a, end).addValue("c", customerId);
        BigDecimal opening = balance(p, start.minusDays(1));
        var rows = named.queryForList(
                LINES,
                params(a, end).addValue("c", customerId).addValue("from", start).addValue("to", end));
        BigDecimal running = opening;
        BigDecimal debits = BigDecimal.ZERO;
        BigDecimal credits = BigDecimal.ZERO;
        var lines = new ArrayList<Map<String, Object>>();
        for (var r : rows) {
            BigDecimal dr = dec(r.get("debit"));
            BigDecimal cr = dec(r.get("credit"));
            debits = debits.add(dr);
            credits = credits.add(cr);
            running = running.add(dr).subtract(cr);
            var line = new LinkedHashMap<String, Object>(r);
            line.put("date", String.valueOf(r.get("date")));
            line.put("balance", running);
            line.remove("at");
            lines.add(line);
        }
        BigDecimal closing = balance(p, end);
        BigDecimal unbilled = amount(UNBILLED, p.addValue("d", end));
        BigDecimal uninvoiced = amount(UNINVOICED, p.addValue("d", end));
        var ageing = named.queryForList(
                AGEING,
                params(a, end)
                        .addValue("customer", customerId)
                        .addValue("like", null)
                        .addValue("all", true));
        var reconciliation = new LinkedHashMap<String, Object>();
        reconciliation.put("statement_balance", closing);
        reconciliation.put("uninvoiced", uninvoiced);
        reconciliation.put("returns_awaiting_credit", unbilled.subtract(uninvoiced));
        reconciliation.put("ledger_balance", closing.add(unbilled));
        var out = new LinkedHashMap<String, Object>();
        out.put("customer", customer);
        out.put("from", start.toString());
        out.put("to", end.toString());
        out.put("opening", opening);
        out.put("lines", lines);
        out.put("debits", debits);
        out.put("credits", credits);
        out.put("closing", closing);
        out.put("ageing", ageing.isEmpty() ? null : ageing.getFirst());
        out.put("reconciliation", reconciliation);
        return out;
    }

    /** The statement as CSV: header lines, opening balance, every document with its running balance, closing. */
    public String statementCsv(Actor a, String customerId, String from, String to) {
        var st = statement(a, customerId, from, to);
        @SuppressWarnings("unchecked")
        var customer = (Map<String, Object>) st.get("customer");
        var out = new StringBuilder("﻿");
        out.append("Customer statement,")
                .append(cell(customer.get("name")))
                .append("\r\nPeriod,")
                .append(cell(st.get("from")))
                .append(',')
                .append(cell(st.get("to")))
                .append("\r\n\r\nDate,Document,Type,Reference,Description,Debit,Credit,Balance\r\n");
        out.append(cell(st.get("from")))
                .append(",,,,\"Opening balance\",,,")
                .append(number(st.get("opening")))
                .append("\r\n");
        @SuppressWarnings("unchecked")
        var lines = (List<Map<String, Object>>) st.get("lines");
        for (var l : lines)
            out.append(String.join(
                            ",",
                            cell(l.get("date")),
                            cell(l.get("number")),
                            cell(l.get("type")),
                            cell(l.get("reference")),
                            cell(l.get("description")),
                            number(l.get("debit")),
                            number(l.get("credit")),
                            number(l.get("balance"))))
                    .append("\r\n");
        out.append(cell(st.get("to")))
                .append(",,,,\"Closing balance\",")
                .append(number(st.get("debits")))
                .append(',')
                .append(number(st.get("credits")))
                .append(',')
                .append(number(st.get("closing")))
                .append("\r\n");
        @SuppressWarnings("unchecked")
        var ageing = (Map<String, Object>) st.get("ageing");
        if (ageing != null) {
            out.append("\r\nAgeing at ")
                    .append(cell(st.get("to")))
                    .append("\r\nCurrent,1-30 days,31-60 days,61-90 days,Over 90 days,Unapplied payments,Balance\r\n");
            out.append(String.join(
                            ",",
                            number(ageing.get("not_due")),
                            number(ageing.get("days_1_30")),
                            number(ageing.get("days_31_60")),
                            number(ageing.get("days_61_90")),
                            number(ageing.get("days_over_90")),
                            number(ageing.get("unapplied")),
                            number(ageing.get("balance"))))
                    .append("\r\n");
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ helpers

    private static LocalDate asOf(String value) {
        LocalDate d = ReceivablesRules.optionalDate(value, "date");
        return d == null ? Store.today() : d;
    }

    private static MapSqlParameterSource params(Actor a, LocalDate d) {
        return new MapSqlParameterSource().addValue("t", a.tenant()).addValue("d", d);
    }

    private BigDecimal balance(MapSqlParameterSource p, LocalDate d) {
        return amount(BALANCE, p.addValue("d", d));
    }

    private BigDecimal amount(String sql, MapSqlParameterSource p) {
        return dec(named.queryForObject(sql, p, BigDecimal.class));
    }

    private static String cell(Object value) {
        String raw = value == null ? "" : value.toString();
        if (!raw.isEmpty() && "=+-@\t\r".indexOf(raw.charAt(0)) >= 0) raw = "'" + raw;
        return "\"" + raw.replace("\"", "\"\"") + "\"";
    }

    private static String number(Object value) {
        return value == null ? "" : dec(value).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
