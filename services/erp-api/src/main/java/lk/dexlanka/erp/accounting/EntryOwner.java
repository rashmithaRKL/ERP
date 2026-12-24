package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.platform.Store.str;

import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * EP-1c: the document that owns a posted journal entry, if any. A manual GL reversal of such an entry would correct the
 * ledger only, leaving the document, its open amount, the stock or the subledger out of step, so {@link
 * ReversalService} refuses it and {@link AccountingQuery#entry} stops offering it.
 *
 * <p>Ownership is decided by the entry itself, never by its reference text: every {@code SYSTEM} entry is posted by an
 * operational or subledger command (dispatch, goods receipt, production, invoices, receipts, payments, refunds,
 * write-offs, returns, adjustments, maintenance, quality), and an entry of any source that a document links through
 * {@code entry_id} or {@code reversal_entry_id} belongs to that document. A {@code MANUAL} entry belongs to its manual
 * journal, which stays reversible. The reference only <em>names</em> the owning document of older postings that store
 * no entry link (V1–V23); when nothing matches, the message falls back to "the operational document" with the
 * reference.
 *
 * <p>V79: a year-end closing journal (source {@code CLOSING}) belongs to its year-end close ({@code
 * fiscal_year_closings.entry_id}); only reopening the fiscal year reverses it. V80 charge and interest journals created
 * from bank statement lines are manual journals and stay reversible like any other, unless their bank lines are in a
 * finalised reconciliation (refused by the database trigger {@code journal_entries_bank_reconciled}).
 */
final class EntryOwner {
    private EntryOwner() {}

    /** Documents that link an entry through {@code entry_id} / {@code reversal_entry_id}, in this order. */
    private static final String LINKED = """
            SELECT 'customer invoice ' || number FROM customer_invoices WHERE tenant_id=:t AND in_company(customer_invoices.company_id) AND entry_id=:e
            UNION ALL SELECT 'customer credit note ' || number FROM customer_credit_notes WHERE tenant_id=:t AND in_company(customer_credit_notes.company_id) AND entry_id=:e
            UNION ALL SELECT 'customer receipt ' || number FROM customer_receipts
                WHERE tenant_id=:t AND in_company(customer_receipts.company_id) AND (entry_id=:e OR reversal_entry_id=:e)
            UNION ALL SELECT 'customer receipt ' || r.number FROM customer_receipt_allocations x
                JOIN customer_receipts r ON r.tenant_id=x.tenant_id AND in_company(r.company_id) AND r.id=x.receipt_id
                WHERE x.tenant_id=:t AND in_company(x.company_id) AND x.entry_id=:e
            UNION ALL SELECT 'customer refund ' || number FROM customer_refunds
                WHERE tenant_id=:t AND in_company(customer_refunds.company_id) AND (entry_id=:e OR reversal_entry_id=:e)
            UNION ALL SELECT 'customer write-off ' || number FROM customer_write_offs
                WHERE tenant_id=:t AND in_company(customer_write_offs.company_id) AND (entry_id=:e OR reversal_entry_id=:e)
            UNION ALL SELECT 'supplier payment ' || number FROM supplier_payments
                WHERE tenant_id=:t AND in_company(supplier_payments.company_id) AND (entry_id=:e OR reversal_entry_id=:e)
            UNION ALL SELECT COALESCE('supplier payment ' || p.number,'supplier debit note ' || n.number)
                FROM payable_allocations x
                LEFT JOIN supplier_payments p ON p.tenant_id=x.tenant_id AND in_company(p.company_id) AND p.id=x.payment_id
                LEFT JOIN supplier_debit_notes n ON n.tenant_id=x.tenant_id AND in_company(n.company_id) AND n.id=x.debit_note_id
                WHERE x.tenant_id=:t AND in_company(x.company_id) AND x.entry_id=:e AND (p.id IS NOT NULL OR n.id IS NOT NULL)
            UNION ALL SELECT 'supplier refund ' || number FROM supplier_refunds
                WHERE tenant_id=:t AND in_company(supplier_refunds.company_id) AND (entry_id=:e OR reversal_entry_id=:e)
            UNION ALL SELECT 'supplier write-off ' || number FROM supplier_write_offs
                WHERE tenant_id=:t AND in_company(supplier_write_offs.company_id) AND (entry_id=:e OR reversal_entry_id=:e)
            UNION ALL SELECT 'year-end close ' || number FROM fiscal_year_closings
                WHERE tenant_id=:t AND in_company(fiscal_year_closings.company_id) AND (entry_id=:e OR reversal_entry_id=:e)
            LIMIT 1""";

    /** Names the document of a SYSTEM entry without an entry link, from its reference (document number). */
    private static final String BY_REFERENCE = """
            SELECT label FROM (
              SELECT 1 AS o,'customer invoice ' || number AS label FROM customer_invoices WHERE tenant_id=:t AND in_company(customer_invoices.company_id) AND number=:r
              UNION ALL SELECT 2,'customer credit note ' || number FROM customer_credit_notes WHERE tenant_id=:t AND in_company(customer_credit_notes.company_id) AND number=:r
              UNION ALL SELECT 3,'customer receipt ' || number FROM customer_receipts WHERE tenant_id=:t AND in_company(customer_receipts.company_id) AND number=:r
              UNION ALL SELECT 4,'supplier payment ' || number FROM supplier_payments WHERE tenant_id=:t AND in_company(supplier_payments.company_id) AND number=:r
              UNION ALL SELECT 5,'supplier debit note ' || number FROM supplier_debit_notes WHERE tenant_id=:t AND in_company(supplier_debit_notes.company_id) AND number=:r
              UNION ALL SELECT 6,'supplier invoice ' || supplier_reference FROM supplier_invoices
                  WHERE tenant_id=:t AND in_company(supplier_invoices.company_id) AND supplier_reference=:r
              UNION ALL SELECT 7,'dispatch ' || d.reference || ' of sales order ' || so.number FROM deliveries d
                  JOIN sales_orders so ON so.tenant_id=d.tenant_id AND in_company(so.company_id) AND so.id=d.sales_order_id
                  WHERE d.tenant_id=:t AND in_company(d.company_id) AND d.reference=:r
              UNION ALL SELECT 8,'customer return ' || number FROM customer_returns WHERE tenant_id=:t AND in_company(customer_returns.company_id) AND number=:r
              UNION ALL SELECT 9,'supplier return ' || number FROM supplier_returns WHERE tenant_id=:t AND in_company(supplier_returns.company_id) AND number=:r
              UNION ALL SELECT 10,'goods receipt on purchase order ' || number FROM purchase_orders WHERE tenant_id=:t AND in_company(purchase_orders.company_id) AND number=:r
              UNION ALL SELECT 11,'manufacturing order ' || number FROM manufacturing_orders WHERE tenant_id=:t AND in_company(manufacturing_orders.company_id) AND number=:r
              UNION ALL SELECT 12,'stock adjustment ' || number FROM stock_adjustments WHERE tenant_id=:t AND in_company(stock_adjustments.company_id) AND number=:r
              UNION ALL SELECT 13,'nonconformance report ' || number FROM ncrs WHERE tenant_id=:t AND in_company(ncrs.company_id) AND number=:r
              UNION ALL SELECT 14,'rework order ' || number FROM rework_orders WHERE tenant_id=:t AND in_company(rework_orders.company_id) AND number=:r
              UNION ALL SELECT 15,'maintenance work order ' || number FROM maintenance_work_orders WHERE tenant_id=:t AND number=:r
              UNION ALL SELECT 16,'opening stock import ' || number FROM import_batches WHERE tenant_id=:t AND in_company(import_batches.company_id) AND number=:r
              UNION ALL SELECT 17,'stock posting ' || reference FROM stock_ledger WHERE tenant_id=:t AND in_company(stock_ledger.company_id) AND reference=:r
            ) x ORDER BY o LIMIT 1""";

    /**
     * The owning document of {@code entry} (a {@code journal_entries} row of the tenant), as "customer receipt
     * RCT-…", or null when the entry may be reversed manually (a manual journal's own entry). Reversal entries are
     * refused separately.
     */
    static String of(Store s, String tenant, Map<String, Object> entry) {
        var named = new NamedParameterJdbcTemplate(s.db());
        var params = new MapSqlParameterSource()
                .addValue("t", tenant)
                .addValue("e", str(entry, "id"))
                .addValue("r", str(entry, "reference"));
        var linked = named.queryForList(LINKED, params, String.class);
        if (!linked.isEmpty()) return linked.getFirst();
        if (!Store.SYSTEM.equals(entry.get("source"))) return null;
        var byReference = named.queryForList(BY_REFERENCE, params, String.class);
        return byReference.isEmpty() ? "the operational document " + str(entry, "reference") : byReference.getFirst();
    }
}
