package lk.dexlanka.erp.receivables;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key owned by receivables (V26, order 3600; ADMIN, FINANCE and SALES only). */
@Component
class ReceivablesStateSections implements StateContributor {
    private final Store s;

    ReceivablesStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(
                StateSection.of("receivables", 3600, this::receivables).visibleToRoles("ADMIN", "FINANCE", "SALES"));
    }

    /**
     * Attention counts: overdue invoices (open and past due on today's business date) with their open amount, open
     * invoices, drafts, deliveries ready to invoice (delivered, not on any draft or posted invoice) and their
     * customers, receipts with an unapplied advance, and up to five overdue invoices (oldest due first).
     */
    private Map<String, Object> receivables(StateRequest r) {
        var today = Store.today();
        var out = new LinkedHashMap<String, Object>(s.one("""
                SELECT COUNT(*) FILTER (WHERE i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0 AND i.due_date<?) AS overdue_invoices,
                       COALESCE(SUM(i.open_amount) FILTER (WHERE i.status IN ('POSTED','PARTLY_PAID') AND i.due_date<?),0) AS overdue_amount,
                       COUNT(*) FILTER (WHERE i.status IN ('POSTED','PARTLY_PAID')) AS open_invoices,
                       COALESCE(SUM(i.open_amount) FILTER (WHERE i.status IN ('POSTED','PARTLY_PAID')),0) AS open_amount,
                       COUNT(*) FILTER (WHERE i.status='DRAFT') AS drafts
                FROM customer_invoices i WHERE i.tenant_id=? AND in_company(i.company_id)""", today, today, r.tenant()));
        out.putAll(s.one("""
                SELECT COUNT(*) AS ready_to_invoice,COUNT(DISTINCT so.customer_id) AS ready_customers
                FROM deliveries d JOIN sales_orders so ON so.tenant_id=d.tenant_id AND in_company(so.company_id) AND so.id=d.sales_order_id
                WHERE d.tenant_id=? AND in_company(d.company_id) AND d.quantity>d.returned
                  AND NOT EXISTS (SELECT 1 FROM customer_invoice_lines l
                                  WHERE l.tenant_id=d.tenant_id AND in_company(l.company_id) AND l.delivery_id=d.id AND NOT l.cancelled)""", r.tenant()));
        out.putAll(s.one("""
                SELECT COUNT(*) AS unapplied_receipts,COALESCE(SUM(unallocated_amount),0) AS unapplied_amount
                FROM customer_receipts WHERE tenant_id=? AND in_company(customer_receipts.company_id) AND status='POSTED' AND unallocated_amount>0""", r.tenant()));
        out.put("overdue", s.list("""
                SELECT i.id,i.number,i.customer_id,p.name AS customer,i.due_date::text AS due_date,i.open_amount,
                       ?::date-i.due_date AS days_overdue
                FROM customer_invoices i JOIN partners p ON p.tenant_id=i.tenant_id AND p.id=i.customer_id
                WHERE i.tenant_id=? AND in_company(i.company_id) AND i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0 AND i.due_date<?
                ORDER BY i.due_date,i.number
                LIMIT 5""", today, r.tenant(), today));
        return out;
    }
}
