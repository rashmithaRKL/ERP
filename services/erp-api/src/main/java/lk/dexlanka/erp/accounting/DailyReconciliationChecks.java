package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.BANK_CASH;
import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.MAX_REFERENCES;
import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.POS;
import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.SERIALS;
import static lk.dexlanka.erp.accounting.DailyReconciliationQuery.STOCK;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.List;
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
        line.detail =
                "Each lot must match the stock ledger in both quantity and value. References show mismatched lots.";
        line.link("/inventory?tab=ledger", "Open the stock ledger");
        return check(named, p, line, """
                WITH ledger AS (
                    SELECT lot_id,SUM(delta) AS quantity,SUM(value_delta) AS value_amount
                    FROM stock_ledger WHERE tenant_id=:t AND in_company(stock_ledger.company_id) GROUP BY lot_id
                ), balances AS (
                    SELECT lot_id,quantity,value_amount FROM stock_balances WHERE tenant_id=:t AND in_company(stock_balances.company_id)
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
                    SELECT 'LOT' AS type,l.number,NULL::text AS entry_id,NULL::date AS posted_on,l.id AS document_id
                    FROM checked c JOIN lots l ON l.tenant_id=:t AND in_company(l.company_id) AND l.id=c.lot_id
                    WHERE NOT c.matches ORDER BY l.number,l.id LIMIT :cap
                ) c ON true ORDER BY c.number""");
    }

    /**
     * V98 indexes are per table and do not cover payment runs. Reconcile outgoing cheques across customer refunds and
     * supplier payments, and supplier transfers including explicit references in payment runs. The auto-filled shared
     * run number is not an external reference. A reversal releases a reference only from its own posting date onward.
     */
    static Line outgoing(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        var line =
                new Line(BANK_CASH, "OUTGOING_REFERENCES", "Issued references against distinct references", "BALANCE");
        line.detail = "Outgoing cheques and supplier transfers by settlement account and method. "
                + "Blank references and default run numbers are excluded. References list the documents sharing a number.";
        return check(named, p, line, """
                WITH issued AS (
                    SELECT 'CUSTOMER_REFUND' AS type,number,entry_id,refund_date AS posted_on,
                           settlement_account,method,upper(btrim(reference)) AS ref,id AS document_id
                    FROM customer_refunds
                    WHERE tenant_id=:t AND in_company(customer_refunds.company_id) AND method='CHEQUE' AND btrim(reference)<>''
                      AND refund_date<=:d AND (reversed_on IS NULL OR reversed_on>:d)
                    UNION ALL
                    SELECT 'SUPPLIER_PAYMENT',p.number,p.entry_id,p.payment_date,
                           p.settlement_account,p.method,upper(btrim(p.reference)),p.id
                    FROM supplier_payments p LEFT JOIN payment_runs r ON r.tenant_id=p.tenant_id AND in_company(r.company_id) AND r.id=p.run_id
                    WHERE p.tenant_id=:t AND in_company(p.company_id) AND p.method IN ('CHEQUE','BANK_TRANSFER') AND btrim(p.reference)<>''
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
                    SELECT type,number,entry_id,posted_on,settlement_account,method,ref,document_id FROM ranked WHERE copies>1
                    ORDER BY settlement_account,method,ref,ordinal LIMIT :cap
                ) c ON true ORDER BY c.settlement_account,c.method,c.ref,c.posted_on,c.type,c.number""");
    }

    /**
     * V112 serial and warranty records against stock and sales, from the live tables (today only; none when the
     * workspace has no serial units). The database guards each change; these totals show the whole picture at once.
     */
    static List<Line> serials(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        if (named.queryForList("SELECT 1 FROM serial_units WHERE tenant_id=:t LIMIT 1", p)
                .isEmpty()) return List.of();
        var lots = new Line(
                SERIALS, "SERIAL_LOT_UNITS", "Lots with serial units checked against lots that hold them", "LIVE");
        lots.detail = "Units in the shop (in stock, reserved, returned or defective) must sit in their lot's warehouse"
                + " and never outnumber the lot's quantity. References show the lots where they do not.";
        lots.link("/inventory?tab=serials", "Open serial numbers");
        var sales = new Line(SERIALS, "SERIAL_SALES", "Sold units checked against units with one open sale", "LIVE");
        sales.detail =
                "A sold unit has exactly one open serial sale on a completed receipt, and only sold units have an"
                        + " open sale. References show the units that do not.";
        sales.link("/inventory?tab=serials", "Open serial numbers");
        var warranties = new Line(
                SERIALS, "WARRANTY_REGISTRATIONS", "Warranty registrations checked against their sales", "LIVE");
        warranties.detail = "A warranty registration is active exactly while its serial sale is open (a return or void"
                + " ends both). References show the registrations that disagree.";
        warranties.link("/inventory?tab=serials", "Open serial numbers");
        return List.of(check(named, p, lots, """
                        WITH units AS (
                            SELECT u.lot_id,COUNT(*) AS units,bool_and(u.warehouse_id=l.warehouse_id) AS placed
                            FROM serial_units u JOIN lots l ON l.tenant_id=u.tenant_id AND in_company(l.company_id) AND l.id=u.lot_id
                            WHERE u.tenant_id=:t AND u.status IN ('IN_STOCK','RESERVED','RETURNED','DEFECTIVE')
                            GROUP BY u.lot_id
                        ), checked AS (
                            SELECT x.lot_id,x.placed AND x.units<=COALESCE(b.quantity,0) AS matches
                            FROM units x LEFT JOIN stock_balances b ON b.tenant_id=:t AND in_company(b.company_id) AND b.lot_id=x.lot_id
                        ), totals AS (
                            SELECT COUNT(*) AS checked_count,COUNT(*) FILTER (WHERE matches) AS matched_count,
                                   COUNT(*) FILTER (WHERE NOT matches) AS reference_count
                            FROM checked
                        )
                        SELECT t.*,c.* FROM totals t LEFT JOIN (
                            SELECT 'LOT' AS type,l.number,NULL::text AS entry_id,NULL::date AS posted_on,l.id AS document_id
                            FROM checked c JOIN lots l ON l.tenant_id=:t AND in_company(l.company_id) AND l.id=c.lot_id
                            WHERE NOT c.matches ORDER BY l.number,l.id LIMIT :cap
                        ) c ON true ORDER BY c.number"""), check(named, p, sales, """
                        WITH units AS (
                            SELECT id AS unit_id FROM serial_units WHERE tenant_id=:t AND status='SOLD'
                            UNION
                            SELECT unit_id FROM serial_sales WHERE tenant_id=:t AND ended_at IS NULL
                        ), checked AS (
                            SELECT x.unit_id,u.serial_no,
                                   u.status='SOLD' AND (
                                       SELECT COUNT(*) FROM serial_sales ss
                                       JOIN pos_sales ps ON ps.tenant_id=ss.tenant_id AND ps.id=ss.pos_sale_id
                                       WHERE ss.tenant_id=:t AND ss.unit_id=x.unit_id AND ss.ended_at IS NULL
                                         AND ps.status='COMPLETED')=1 AS matches
                            FROM units x JOIN serial_units u ON u.tenant_id=:t AND u.id=x.unit_id
                        ), totals AS (
                            SELECT COUNT(*) AS checked_count,COUNT(*) FILTER (WHERE matches) AS matched_count,
                                   COUNT(*) FILTER (WHERE NOT matches) AS reference_count
                            FROM checked
                        )
                        SELECT t.*,c.* FROM totals t LEFT JOIN (
                            SELECT 'SERIAL_UNIT' AS type,serial_no AS number,NULL::text AS entry_id,NULL::date AS posted_on,
                                   unit_id AS document_id
                            FROM checked WHERE NOT matches ORDER BY serial_no,unit_id LIMIT :cap
                        ) c ON true ORDER BY c.number"""), check(named, p, warranties, """
                        WITH checked AS (
                            SELECT w.id,u.serial_no,w.starts_on,(w.status='ACTIVE')=(ss.ended_at IS NULL) AS matches
                            FROM warranty_registrations w
                            JOIN serial_sales ss ON ss.tenant_id=w.tenant_id AND ss.id=w.serial_sale_id
                            JOIN serial_units u ON u.tenant_id=w.tenant_id AND u.id=w.unit_id
                            WHERE w.tenant_id=:t
                        ), totals AS (
                            SELECT COUNT(*) AS checked_count,COUNT(*) FILTER (WHERE matches) AS matched_count,
                                   COUNT(*) FILTER (WHERE NOT matches) AS reference_count
                            FROM checked
                        )
                        SELECT t.*,c.* FROM totals t LEFT JOIN (
                            SELECT 'WARRANTY_REGISTRATION' AS type,serial_no AS number,NULL::text AS entry_id,
                                   starts_on AS posted_on,id AS document_id
                            FROM checked WHERE NOT matches ORDER BY serial_no,id LIMIT :cap
                        ) c ON true ORDER BY c.number"""));
    }

    private static Line check(NamedParameterJdbcTemplate named, MapSqlParameterSource p, Line line, String sql) {
        var rows = named.queryForList(sql, new MapSqlParameterSource(p.getValues()).addValue("cap", MAX_REFERENCES));
        line.count = true;
        line.scope = Map.of("type", "WORKSPACE");
        line.source = dec(rows.getFirst().get("checked_count"));
        line.ledger = dec(rows.getFirst().get("matched_count"));
        for (var r : rows) {
            if (r.get("number") != null)
                line.reference(
                        str(r, "type"), r.get("document_id"), r.get("number"), r.get("entry_id"), r.get("posted_on"));
        }
        line.referenceCount = ((Number) rows.getFirst().get("reference_count")).longValue();
        return line;
    }
    /**
     * V116 cash on delivery at the end of the day: the COD tenders of delivered sales less collections (net of their
     * reversals) against COD_RECEIVABLE, and the collections less what remittances settled against COURIER_CUSTODY. No
     * lines while the workspace has never planned a delivery and both accounts are empty.
     */
    static List<Line> cod(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        var r = named.queryForMap("""
                SELECT
                  COALESCE((SELECT SUM(t.amount) FROM pos_sale_tenders t
                            JOIN pos_sales x ON x.tenant_id=t.tenant_id AND x.id=t.sale_id
                            WHERE t.tenant_id=:t AND t.type='COD' AND x.business_date<=:d),0) AS sold,
                  COALESCE((SELECT SUM(amount) FROM pos_cod_collections
                            WHERE tenant_id=:t AND posting_date<=:d),0) AS collected,
                  COALESCE((SELECT SUM(c.amount) FROM pos_cod_collection_reversals v
                            JOIN pos_cod_collections c ON c.tenant_id=v.tenant_id AND c.id=v.collection_id
                            WHERE v.tenant_id=:t AND v.posting_date<=:d),0) AS reversed,
                  COALESCE((SELECT SUM(gross) FROM pos_cod_remittances
                            WHERE tenant_id=:t AND business_date<=:d),0) AS remitted,
                  COALESCE((SELECT SUM(l.debit-l.credit) FROM journal_lines l
                            JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                            WHERE l.tenant_id=:t AND in_company(l.company_id) AND l.account='COD_RECEIVABLE' AND e.posting_date<=:d),0) AS receivable,
                  COALESCE((SELECT SUM(l.debit-l.credit) FROM journal_lines l
                            JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                            WHERE l.tenant_id=:t AND in_company(l.company_id) AND l.account='COURIER_CUSTODY' AND e.posting_date<=:d),0) AS custody,
                  EXISTS (SELECT 1 FROM pos_cod_deliveries WHERE tenant_id=:t) AS used""", p);
        BigDecimal receivable = dec(r.get("receivable"));
        BigDecimal custody = dec(r.get("custody"));
        if (!Boolean.TRUE.equals(r.get("used")) && receivable.signum() == 0 && custody.signum() == 0) return List.of();
        BigDecimal sold = dec(r.get("sold"));
        BigDecimal collected = dec(r.get("collected"));
        BigDecimal reversed = dec(r.get("reversed"));
        BigDecimal remitted = dec(r.get("remitted"));

        var due = new Line(POS, "COD_RECEIVABLE_BALANCE", "Cash on delivery still due from customers", "BALANCE");
        due.scope = DailyReconciliationQuery.workspace();
        due.accounts.add("COD_RECEIVABLE");
        due.source = sold.subtract(collected).add(reversed);
        due.ledger = receivable;
        due.component("COD tenders of delivered sales", sold)
                .component("Collected by couriers", collected.negate())
                .component("Collections reversed", reversed);
        due.detail = "COD tenders of delivered orders less what couriers collected (net of reversals), against the"
                + " cash on delivery receivable";
        due.link("/pos?tab=deliveries", "Open deliveries");

        var held = new Line(POS, "COD_CUSTODY_BALANCE", "Cash on delivery held by couriers", "BALANCE");
        held.scope = DailyReconciliationQuery.workspace();
        held.accounts.add("COURIER_CUSTODY");
        held.source = collected.subtract(reversed).subtract(remitted);
        held.ledger = custody;
        held.component("Collected by couriers", collected)
                .component("Collections reversed", reversed.negate())
                .component("Settled by remittances", remitted.negate());
        held.detail = "Collections (net of reversals) less what remittances settled, against the cash held by couriers";
        held.link("/pos?tab=deliveries", "Open deliveries");
        return List.of(due, held);
    }
}
