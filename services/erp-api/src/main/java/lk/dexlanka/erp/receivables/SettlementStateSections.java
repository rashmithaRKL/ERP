package lk.dexlanka.erp.receivables;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.admin.ApprovalPolicyService;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key owned by the V46 receivables settlement (order 5600; ADMIN and FINANCE only). */
@Component
class SettlementStateSections implements StateContributor {
    /** Advances older than this many days are listed as refundable. */
    static final int REFUNDABLE_AFTER_DAYS = 30;

    private final Store s;
    private final ApprovalPolicyService policies;

    SettlementStateSections(Store s, ApprovalPolicyService policies) {
        this.s = s;
        this.policies = policies;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("receivables_settlement", 5600, this::settlement)
                .visibleToRoles("ADMIN", "FINANCE"));
    }

    /**
     * Attention counts: write-offs awaiting approval (all, with their amount, and those the viewer may approve: an
     * approver role of the CUSTOMER_WRITE_OFF policy who neither created, last edited nor submitted them), draft
     * write-offs, receipts holding an advance for more than 30 days (refundable advances) with their amount, up to five
     * write-offs awaiting the viewer's approval and up to five of the oldest refundable advances.
     */
    private Map<String, Object> settlement(StateRequest r) {
        var a = r.actor();
        boolean approver = policies.approverDecision(a.tenant(), ApprovalPolicyService.CUSTOMER_WRITE_OFF, null)
                .roleMayApprove(a);
        var cutoff = Store.today().minusDays(REFUNDABLE_AFTER_DAYS);
        var out = new LinkedHashMap<String, Object>(s.one("""
                SELECT COUNT(*) FILTER (WHERE w.status='SUBMITTED') AS write_offs_awaiting_approval,
                       COALESCE(SUM(w.amount) FILTER (WHERE w.status='SUBMITTED'),0) AS write_offs_awaiting_amount,
                       COUNT(*) FILTER (WHERE w.status='SUBMITTED' AND ? AND w.created_by<>? AND w.updated_by<>?
                                          AND w.submitted_by<>?) AS write_offs_awaiting_my_approval,
                       COUNT(*) FILTER (WHERE w.status='DRAFT') AS write_off_drafts
                FROM customer_write_offs w WHERE w.tenant_id=? AND in_company(w.company_id)""", approver, a.id(), a.id(), a.id(), a.tenant()));
        out.putAll(s.one("""
                SELECT COUNT(*) AS refundable_advances,COALESCE(SUM(unallocated_amount),0) AS refundable_amount
                FROM customer_receipts WHERE tenant_id=? AND in_company(customer_receipts.company_id) AND status='POSTED' AND unallocated_amount>0 AND receipt_date<?""", a.tenant(), cutoff));
        out.put("refundable_after_days", REFUNDABLE_AFTER_DAYS);
        out.put("awaiting", approver ? s.list("""
                                SELECT w.id,w.number,w.amount,w.write_off_date::text AS write_off_date,w.submitted_at,
                                       i.number AS invoice_number,p.name AS customer,
                                       (SELECT name FROM users u WHERE u.id=w.submitted_by) AS submitted_by_name
                                FROM customer_write_offs w
                                JOIN customer_invoices i ON i.tenant_id=w.tenant_id AND in_company(i.company_id) AND i.id=w.invoice_id
                                JOIN partners p ON p.tenant_id=w.tenant_id AND p.id=w.customer_id
                                WHERE w.tenant_id=? AND in_company(w.company_id) AND w.status='SUBMITTED' AND w.created_by<>? AND w.updated_by<>?
                                  AND w.submitted_by<>?
                                ORDER BY w.submitted_at,w.id
                                LIMIT 5""", a.tenant(), a.id(), a.id(), a.id()) : List.of());
        out.put("refundable", s.list("""
                        SELECT r.id,r.number,r.customer_id,p.name AS customer,r.receipt_date::text AS receipt_date,
                               r.unallocated_amount,?::date-r.receipt_date AS days_held
                        FROM customer_receipts r JOIN partners p ON p.tenant_id=r.tenant_id AND p.id=r.customer_id
                        WHERE r.tenant_id=? AND in_company(r.company_id) AND r.status='POSTED' AND r.unallocated_amount>0 AND r.receipt_date<?
                        ORDER BY r.receipt_date,r.number
                        LIMIT 5""", Store.today(), a.tenant(), cutoff));
        return out;
    }
}
