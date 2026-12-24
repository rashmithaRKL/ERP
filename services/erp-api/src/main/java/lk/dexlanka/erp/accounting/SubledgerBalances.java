package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * The subledger balances the V28 period-close checklist and the MB-27f daily reconciliation compare with their control
 * accounts, rebuilt from the documents as of a date on the date each document posted on (tenant {@code :t}, as-of date
 * {@code :e}). One copy of each formula, so the two reports can never disagree.
 */
final class SubledgerBalances {
    private SubledgerBalances() {}

    /** The control accounts the reconciliations read (with WIP and GRNI, which the checklist reports beside them). */
    static final List<String> CONTROL_ACCOUNTS = List.of(
            "ACCOUNTS_RECEIVABLE",
            "CUSTOMER_ADVANCES",
            "ACCOUNTS_PAYABLE",
            "SUPPLIER_ADVANCES",
            "GRNI",
            "RAW_INVENTORY",
            "FG_INVENTORY",
            "WIP",
            "REWORK_WIP");

    /** Posted balances (debits − credits) of {@link #CONTROL_ACCOUNTS} on or before the as-of date. */
    static Map<String, BigDecimal> ledger(NamedParameterJdbcTemplate named, String tenant, LocalDate asOf) {
        var ledger = new HashMap<String, BigDecimal>();
        for (var r : named.queryForList("""
                SELECT l.account,COALESCE(SUM(l.debit-l.credit),0) AS balance
                FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                WHERE l.tenant_id=:t AND in_company(l.company_id) AND e.posting_date<=:e AND l.account IN (:accounts)
                GROUP BY l.account""", params(tenant, asOf).addValue("accounts", CONTROL_ACCOUNTS)))
            ledger.put(str(r, "account"), dec(r.get("balance")));
        return ledger;
    }

    static MapSqlParameterSource params(String tenant, LocalDate asOf) {
        return new MapSqlParameterSource().addValue("t", tenant).addValue("e", asOf);
    }

    static BigDecimal balance(Map<String, BigDecimal> ledger, String account) {
        return ledger.getOrDefault(account, BigDecimal.ZERO);
    }

    /**
     * Customer balances on the ledger basis (V26 statements): posted invoices less credit notes, receipts, refunds and
     * write-offs ({@code documents}), plus deliveries in receivables from dispatch but not yet invoiced ({@code
     * unbilled}). Compared with ACCOUNTS_RECEIVABLE less CUSTOMER_ADVANCES.
     */
    record Receivables(BigDecimal documents, BigDecimal unbilled) {
        BigDecimal total() {
            return documents.add(unbilled);
        }

        /** ACCOUNTS_RECEIVABLE (debit) less CUSTOMER_ADVANCES (a credit balance: debits minus credits is negative). */
        static BigDecimal control(Map<String, BigDecimal> ledger) {
            return balance(ledger, "ACCOUNTS_RECEIVABLE").add(balance(ledger, "CUSTOMER_ADVANCES"));
        }
    }

    static Receivables receivables(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        var r = named.queryForMap("""
                SELECT COALESCE((SELECT SUM(gross_amount) FROM customer_invoices
                                 WHERE tenant_id=:t AND in_company(customer_invoices.company_id) AND posted_at IS NOT NULL AND invoice_date<=:e),0)
                     - COALESCE((SELECT SUM(gross_amount) FROM customer_credit_notes WHERE tenant_id=:t AND in_company(customer_credit_notes.company_id) AND credit_date<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM customer_receipts WHERE tenant_id=:t AND in_company(customer_receipts.company_id) AND receipt_date<=:e),0)
                     + COALESCE((SELECT SUM(amount) FROM customer_receipts
                                 WHERE tenant_id=:t AND in_company(customer_receipts.company_id) AND status='REVERSED' AND reversed_on<=:e),0)
                     + COALESCE((SELECT SUM(amount) FROM customer_refunds WHERE tenant_id=:t AND in_company(customer_refunds.company_id) AND refund_date<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM customer_refunds
                                 WHERE tenant_id=:t AND in_company(customer_refunds.company_id) AND status='REVERSED' AND reversed_on<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM customer_write_offs
                                 WHERE tenant_id=:t AND in_company(customer_write_offs.company_id) AND status IN ('POSTED','REVERSED') AND write_off_date<=:e),0)
                     + COALESCE((SELECT SUM(amount) FROM customer_write_offs
                                 WHERE tenant_id=:t AND in_company(customer_write_offs.company_id) AND status='REVERSED' AND reversed_on<=:e),0) AS documents,
                       COALESCE((SELECT SUM(d.revenue_amount) FROM deliveries d
                                 JOIN sales_orders so ON so.tenant_id=d.tenant_id AND in_company(so.company_id) AND so.id=d.sales_order_id
                                 WHERE d.tenant_id=:t AND in_company(d.company_id) AND (d.created_at AT TIME ZONE 'Asia/Colombo')::date<=:e),0)
                     - COALESCE((SELECT SUM(x.credit_amount) FROM customer_returns x
                                 JOIN sales_orders so ON so.tenant_id=x.tenant_id AND in_company(so.company_id) AND so.id=x.sales_order_id
                                 WHERE x.tenant_id=:t AND in_company(x.company_id) AND (x.created_at AT TIME ZONE 'Asia/Colombo')::date<=:e),0)
                     - COALESCE((SELECT SUM(delivered_net) FROM customer_invoices
                                 WHERE tenant_id=:t AND in_company(customer_invoices.company_id) AND posted_at IS NOT NULL AND invoice_date<=:e),0)
                     + COALESCE((SELECT SUM(x.credit_amount) FROM customer_credit_notes cn
                                 JOIN customer_returns x ON x.tenant_id=cn.tenant_id AND in_company(x.company_id) AND x.id=cn.return_id
                                 WHERE cn.tenant_id=:t AND in_company(cn.company_id) AND cn.credit_date<=:e),0) AS unbilled""", p);
        return new Receivables(dec(r.get("documents")), dec(r.get("unbilled")));
    }

    /**
     * Supplier balances on the ledger's dates (against ACCOUNTS_PAYABLE) and open supplier advances (against
     * SUPPLIER_ADVANCES). V48: invoice write-offs reduce payables, refunds of a debit note's rest restore them, and
     * refunds and write-offs of advances reduce the advances (their payable_allocations rows, dated like their entries).
     */
    record Payables(BigDecimal payables, BigDecimal advances) {
        /** ACCOUNTS_PAYABLE as an amount owed (its credit balance). */
        static BigDecimal control(Map<String, BigDecimal> ledger) {
            return balance(ledger, "ACCOUNTS_PAYABLE").negate();
        }

        static BigDecimal advancesControl(Map<String, BigDecimal> ledger) {
            return balance(ledger, "SUPPLIER_ADVANCES");
        }
    }

    static Payables payables(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        var r = named.queryForMap("""
                SELECT COALESCE((SELECT SUM(total_amount) FROM supplier_invoices WHERE tenant_id=:t AND in_company(supplier_invoices.company_id) AND posting_date<=:e),0)
                     - COALESCE((SELECT SUM(total_amount) FROM supplier_debit_notes
                                 WHERE tenant_id=:t AND in_company(supplier_debit_notes.company_id) AND (created_at AT TIME ZONE 'Asia/Colombo')::date<=:e),0)
                     - COALESCE((SELECT SUM(applied_amount) FROM supplier_payments
                                 WHERE tenant_id=:t AND in_company(supplier_payments.company_id) AND status IN ('POSTED','REVERSED') AND payment_date<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM payable_allocations
                                 WHERE tenant_id=:t AND in_company(payable_allocations.company_id) AND source_type='ADVANCE' AND amount>0 AND allocation_date<=:e),0)
                     + COALESCE((SELECT SUM(reversal_ap_amount) FROM supplier_payments
                                 WHERE tenant_id=:t AND in_company(supplier_payments.company_id) AND status='REVERSED' AND reversal_date<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM payable_allocations
                                 WHERE tenant_id=:t AND in_company(payable_allocations.company_id) AND source_type='WRITE_OFF' AND invoice_id IS NOT NULL
                                   AND allocation_date<=:e),0)
                     + COALESCE((SELECT SUM(amount) FROM payable_allocations
                                 WHERE tenant_id=:t AND in_company(payable_allocations.company_id) AND source_type='REFUND' AND debit_note_id IS NOT NULL
                                   AND allocation_date<=:e),0) AS payables,
                       COALESCE((SELECT SUM(advance_amount) FROM supplier_payments
                                 WHERE tenant_id=:t AND in_company(supplier_payments.company_id) AND status IN ('POSTED','REVERSED') AND payment_date<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM payable_allocations
                                 WHERE tenant_id=:t AND in_company(payable_allocations.company_id) AND source_type='ADVANCE' AND amount>0 AND allocation_date<=:e),0)
                     - COALESCE((SELECT SUM(reversal_advance_amount) FROM supplier_payments
                                 WHERE tenant_id=:t AND in_company(supplier_payments.company_id) AND status='REVERSED' AND reversal_date<=:e),0)
                     - COALESCE((SELECT SUM(amount) FROM payable_allocations
                                 WHERE tenant_id=:t AND in_company(payable_allocations.company_id) AND source_type IN ('REFUND','WRITE_OFF') AND payment_id IS NOT NULL
                                   AND allocation_date<=:e),0) AS advances""", p);
        return new Payables(dec(r.get("payables")), dec(r.get("advances")));
    }

    /**
     * Stock valuation from the stock ledger, split by the inventory account its item posts to (FG_INVENTORY for
     * finished goods, RAW_INVENTORY otherwise). A row is dated when its entry posted: point-of-sale issues and returns
     * on their session's business date (MB-27f; a shift open past midnight or recovered later posts its journal on the
     * business date while the stock row is written the next day), every other row on its Asia/Colombo creation date.
     */
    record Stock(BigDecimal raw, BigDecimal finished) {
        BigDecimal total() {
            return raw.add(finished);
        }

        static BigDecimal control(Map<String, BigDecimal> ledger) {
            return balance(ledger, "RAW_INVENTORY").add(balance(ledger, "FG_INVENTORY"));
        }
    }

    /** The accounting date of a stock-ledger row {@code l} (joins {@code pos_sales ps} and {@code pos_returns pr}). */
    static final String STOCK_DATE = """
            COALESCE(ps.business_date,pr.business_date,(l.created_at AT TIME ZONE 'Asia/Colombo')::date)""";

    static final String STOCK_DATE_JOINS = """
            LEFT JOIN pos_sales ps ON l.reason='POS_SALE' AND ps.tenant_id=l.tenant_id AND ps.number=l.reference
            LEFT JOIN pos_returns pr ON l.reason='POS_RETURN' AND pr.tenant_id=l.tenant_id AND pr.number=l.reference""";

    static Stock stock(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        var split = new HashMap<String, BigDecimal>();
        for (var r : named.queryForList(
                "SELECT CASE WHEN i.type='FINISHED_GOOD' THEN 'FG_INVENTORY' ELSE 'RAW_INVENTORY' END AS account,"
                        + " COALESCE(SUM(l.value_delta),0) AS value"
                        + " FROM stock_ledger l JOIN items i ON i.tenant_id=l.tenant_id AND in_company(l.company_id) AND i.id=l.item_id "
                        + STOCK_DATE_JOINS + " WHERE l.tenant_id=:t AND " + STOCK_DATE + "<=:e GROUP BY 1",
                p)) split.put(str(r, "account"), dec(r.get("value")));
        return new Stock(
                split.getOrDefault("RAW_INVENTORY", BigDecimal.ZERO),
                split.getOrDefault("FG_INVENTORY", BigDecimal.ZERO));
    }
}
