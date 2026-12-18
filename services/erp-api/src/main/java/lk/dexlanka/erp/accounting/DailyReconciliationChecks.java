package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.BANK_CASH;
import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.MAX_REFERENCES;
import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.STOCK;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.Map;
import lk.dexlanka.erp.accounting.DailyReconciliationQuery.Line;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** Count checks. Each query returns its totals even when there are no exceptions, and a bounded sample for review. */
final class DailyReconciliationChecks {
    private DailyReconciliationChecks() {}

    /**
     * Compare lots individually. Neither offsetting errors nor mixed units can cancel. The balance table is a live
     * projection, so only run this in today's report, in the very same snapshot as the monetary checks.
     */
    static Line lots(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        var line = new Line(STOCK, "STOCK_LOT_BALANCES", "Lots checked against lots matching the stock ledger", "LIVE");
        line.detail = "Each lot must match the stock ledger in both quantity and value. References show mismatched lots.";
        line.link("/inventory?tab=ledger", "Open the stock ledger");
        return check(named, p, line, """
                WITH ledger AS (
                    SELECT lot_id,SUM(delta) AS quantity,SUM(value_delta) AS value_amount
                    FROM stock_ledger WHERE tenant_id=:t GROUP BY lot_id
                ), balances AS (
                    SELECT lot_id,quantity,value_amount FROM stock_balances WHERE tenant_id=:t
                ), checked AS (
                    SELECT COALESCE(l.lot_id,b.lot_id) AS lot_id,
                           b.lot_id IS NOT NULL AND b.quantity=COALESCE(l.quantity,0)
                             AND b.value_amount=COALESCE(l.value_amount,0) AS matches
                    FROM ledger l FULL JOIN balances b USING (lot_id)
                ), totals AS (
                    SELECT COUNT(*) AS checked_count,COUNT(*) FILTER (WHERE matches) AS matched_count,
                           COUNT(*) FILTER (WHERE NOT matches) AS reference_count
                    FROM checked
                )
                SELECT t.*,c.* FROM totals t LEFT JOIN (
                    SELECT 'LOT' AS type,l.number,NULL::text AS entry_id,NULL::date AS posted_on
                    FROM checked c JOIN lots l ON l.tenant_id=:t AND l.id=c.lot_id
                    WHERE NOT c.matches ORDER BY l.number,l.id LIMIT :cap
                ) c ON true ORDER BY c.number""");
    }

    /**
     * V98 indexes are per table and do not cover payment runs. Reconcile outgoing cheques across customer refunds and
     * supplier payments, and supplier transfers including explicit references in payment runs. The auto-filled shared
     * run number is not an external reference. A reversal releases a reference only from its own posting date onward.
     */
    static Line outgoing(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        var line = new Line(BANK_CASH, "OUTGOING_REFERENCES", "Issued references against distinct references", "BALANCE");
        line.detail = "Outgoing cheques and supplier transfers by settlement account and method. "
                + "Blank references and default run numbers are excluded. References list the documents sharing a number.";
        return check(named, p, line, """
                WITH issued AS (
                    SELECT 'CUSTOMER_REFUND' AS type,number,entry_id,refund_date AS posted_on,
                           settlement_account,method,upper(btrim(reference)) AS ref
                    FROM customer_refunds
                    WHERE tenant_id=:t AND method='CHEQUE' AND btrim(reference)<>''
                      AND refund_date<=:d AND (reversed_on IS NULL OR reversed_on>:d)
                    UNION ALL
                    SELECT 'SUPPLIER_PAYMENT',p.number,p.entry_id,p.payment_date,
                           p.settlement_account,p.method,upper(btrim(p.reference))
                    FROM supplier_payments p LEFT JOIN payment_runs r ON r.tenant_id=p.tenant_id AND r.id=p.run_id
                    WHERE p.tenant_id=:t AND p.method IN ('CHEQUE','BANK_TRANSFER') AND btrim(p.reference)<>''
                      AND p.status IN ('POSTED','REVERSED') AND p.payment_date<=:d
                      AND (p.reversal_date IS NULL OR p.reversal_date>:d)
                      AND (r.id IS NULL OR upper(btrim(p.reference))<>upper(btrim(r.number)))
                ), ranked AS (
                    SELECT *,row_number() OVER (PARTITION BY settlement_account,method,ref
                                                 ORDER BY posted_on,type,number) AS ordinal,
                           COUNT(*) OVER (PARTITION BY settlement_account,method,ref) AS copies
                    FROM issued
                ), totals AS (
                    SELECT COUNT(*) AS checked_count,COUNT(*) FILTER (WHERE ordinal=1) AS matched_count,
                           COUNT(*) FILTER (WHERE copies>1) AS reference_count
                    FROM ranked
                )
                SELECT t.*,c.* FROM totals t LEFT JOIN (
                    SELECT type,number,entry_id,posted_on,settlement_account,method,ref FROM ranked WHERE copies>1
                    ORDER BY settlement_account,method,ref,ordinal LIMIT :cap
                ) c ON true ORDER BY c.settlement_account,c.method,c.ref,c.posted_on,c.type,c.number""");
    }

    private static Line check(NamedParameterJdbcTemplate named, MapSqlParameterSource p, Line line, String sql) {
        var rows = named.queryForList(sql, new MapSqlParameterSource(p.getValues()).addValue("cap", MAX_REFERENCES));
        line.count = true;
        line.scope = Map.of("type", "WORKSPACE");
        line.source = dec(rows.getFirst().get("checked_count"));
        line.ledger = dec(rows.getFirst().get("matched_count"));
        for (var r : rows) {
            if (r.get("number") != null)
                line.reference(str(r, "type"), r.get("number"), r.get("entry_id"), r.get("posted_on"));
        }
        line.referenceCount = ((Number) rows.getFirst().get("reference_count")).longValue();
        return line;
    }
}
