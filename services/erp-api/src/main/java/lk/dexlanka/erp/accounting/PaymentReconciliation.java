package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.platform.Store.dec;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import lk.dexlanka.erp.accounting.DailyReconciliationQuery.Line;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * V127 payments in the MB-27f daily reconciliation.
 *
 * <ul>
 *   <li>{@code POS_CARD_SETTLEMENT}: each register's card terminal batch recorded for the day against the till's card
 *       payments of that day as they stand now (card tenders of completed receipts less card refunds of returns dated
 *       that day), so a difference noted at the count, or a void or return after it, is flagged.
 *   <li>{@code ONLINE_PAYMENTS_UNSETTLED}: {@value #CLEARING} at the end of the day against the online payments that
 *       had succeeded by then and were neither paid out nor refunded by then.
 * </ul>
 */
final class PaymentReconciliation {
    static final String CLEARING = "ONLINE_PAYMENT_CLEARING";

    private PaymentReconciliation() {}

    static List<Line> cardSettlements(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        var out = new ArrayList<Line>();
        for (var c : named.queryForList("""
                SELECT c.id,c.number,c.register_id,c.terminal_id,c.batch_number,c.batch_total,c.note,
                       r.code,r.name,w.name AS warehouse,f.name AS site,
                       COALESCE((SELECT SUM(t.amount) FROM pos_sale_tenders t
                                 JOIN pos_sales x ON x.tenant_id=t.tenant_id AND x.id=t.sale_id
                                 WHERE t.tenant_id=c.tenant_id AND x.register_id=c.register_id AND x.business_date=c.business_date
                                   AND x.status='COMPLETED' AND t.type='CARD'),0)
                     - COALESCE((SELECT SUM(fd.amount) FROM pos_refunds fd
                                 JOIN pos_returns rt ON rt.tenant_id=fd.tenant_id AND rt.id=fd.return_id
                                 WHERE fd.tenant_id=c.tenant_id AND rt.register_id=c.register_id
                                   AND rt.business_date=c.business_date AND fd.type='CARD'),0) AS till
                FROM pos_card_settlements c
                JOIN pos_registers r ON r.tenant_id=c.tenant_id AND r.id=c.register_id
                JOIN warehouses w ON w.tenant_id=r.tenant_id AND w.id=r.warehouse_id
                LEFT JOIN factories f ON f.tenant_id=w.tenant_id AND f.id=w.factory_id
                WHERE c.tenant_id=:t AND c.business_date=:d AND c.status<>'SUPERSEDED'
                ORDER BY r.code""", p)) {
            var line = new Line(
                    DailyReconciliationQuery.POS,
                    "POS_CARD_SETTLEMENT",
                    "Card terminal batch against the till's card payments",
                    "DAY");
            var scope = new LinkedHashMap<String, Object>();
            scope.put("type", "REGISTER");
            scope.put("id", c.get("register_id"));
            scope.put("code", c.get("code"));
            scope.put("name", c.get("name"));
            scope.put("warehouse", c.get("warehouse"));
            scope.put("site", c.get("site"));
            line.scope = scope;
            line.source = dec(c.get("batch_total"));
            line.ledger = dec(c.get("till"));
            line.reference("POS_CARD_SETTLEMENT", c.get("id"), c.get("number"), null, p.getValue("d"));
            line.detail = "Terminal " + c.get("terminal_id") + " batch " + c.get("batch_number")
                    + (line.flagged()
                            ? " differs from the till's card payments"
                                    + (c.get("note") == null ? "" : ": " + c.get("note"))
                            : " matches the till's card payments");
            line.link("/pos?tab=card-settlements", "Open card settlements");
            out.add(line);
        }
        return out;
    }

    /** Null when the workspace never took an online payment and the clearing account is empty. */
    static Line onlineClearing(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        BigDecimal balance = dec(named.queryForObject("""
                SELECT COALESCE(SUM(l.debit-l.credit),0)
                FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                WHERE l.tenant_id=:t AND in_company(l.company_id) AND l.account='ONLINE_PAYMENT_CLEARING' AND e.posting_date<=:d""", p, BigDecimal.class));
        var open = named.queryForList("""
                SELECT i.id,i.number,i.amount,i.receipt_id,(i.succeeded_at AT TIME ZONE 'Asia/Colombo')::date AS paid_on
                FROM payment_intents i
                LEFT JOIN payment_payouts o ON o.tenant_id=i.tenant_id AND in_company(o.company_id) AND o.id=i.payout_id
                WHERE i.tenant_id=:t AND in_company(i.company_id) AND i.provider='PAYHERE' AND i.succeeded_at IS NOT NULL
                  AND (i.succeeded_at AT TIME ZONE 'Asia/Colombo')::date<=:d
                  AND (o.id IS NULL OR o.payout_date>:d)
                  AND (i.refunded_at IS NULL OR (i.refunded_at AT TIME ZONE 'Asia/Colombo')::date>:d)
                ORDER BY i.succeeded_at,i.number""", p);
        if (open.isEmpty() && balance.signum() == 0) return null;
        var line = new Line(
                DailyReconciliationQuery.POS,
                "ONLINE_PAYMENTS_UNSETTLED",
                "Online payments awaiting the provider's payout at the end of the day",
                "BALANCE");
        line.scope = DailyReconciliationQuery.workspace();
        line.accounts.add(CLEARING);
        for (var i : open) {
            line.source = line.source.add(dec(i.get("amount")));
            line.reference("PAYMENT_INTENT", i.get("id"), i.get("number"), null, i.get("paid_on"));
        }
        line.ledger = balance;
        line.detail = open.isEmpty()
                ? "Every online payment is paid out or refunded; the clearing account should be empty"
                : open.size() + " online payment" + (open.size() == 1 ? "" : "s")
                        + " confirmed by the provider await its payout to the bank";
        line.link("/pos?tab=online-payments", "Open online payments");
        return line;
    }
}
