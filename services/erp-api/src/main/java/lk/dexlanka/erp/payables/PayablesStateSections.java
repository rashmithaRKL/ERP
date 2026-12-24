package lk.dexlanka.erp.payables;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.admin.ApprovalPolicyService;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key owned by payables (V27, order 3700; ADMIN and FINANCE only). */
@Component
class PayablesStateSections implements StateContributor {
    private final Store s;
    private final ApprovalPolicyService policies;

    PayablesStateSections(Store s, ApprovalPolicyService policies) {
        this.s = s;
        this.policies = policies;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("payables", 3700, this::payables).visibleToRoles("ADMIN", "FINANCE"));
    }

    /**
     * Attention counts: supplier payments awaiting approval (all, and those the viewer may approve: an approver role of
     * the SUPPLIER_PAYMENT policy who neither created, last edited nor submitted them), open invoices due in the next
     * seven days and overdue (with amounts), and up to five payments awaiting the viewer's approval.
     */
    private Map<String, Object> payables(StateRequest r) {
        var a = r.actor();
        boolean approver = policies.approverDecision(a.tenant(), ApprovalPolicyService.SUPPLIER_PAYMENT, null)
                .roleMayApprove(a);
        var today = Store.today();
        var out = new LinkedHashMap<String, Object>(s.one(
                """
                SELECT (SELECT COUNT(*) FROM supplier_payments WHERE tenant_id=t.id AND in_company(supplier_payments.company_id) AND status='SUBMITTED') AS awaiting_approval,
                       (SELECT COUNT(*) FROM supplier_payments WHERE tenant_id=t.id AND in_company(supplier_payments.company_id) AND status='SUBMITTED' AND ?
                          AND created_by<>? AND updated_by<>? AND submitted_by<>?) AS awaiting_my_approval,
                       (SELECT COUNT(*) FROM supplier_payments WHERE tenant_id=t.id AND in_company(supplier_payments.company_id) AND status='DRAFT') AS drafts,
                       COUNT(o.id) FILTER (WHERE o.due_date BETWEEN ? AND ?) AS due_soon,
                       COALESCE(SUM(o.open) FILTER (WHERE o.due_date BETWEEN ? AND ?),0) AS due_soon_amount,
                       COUNT(o.id) FILTER (WHERE o.due_date<?) AS overdue,
                       COALESCE(SUM(o.open) FILTER (WHERE o.due_date<?),0) AS overdue_amount
                FROM tenants t
                LEFT JOIN (SELECT si.id,si.tenant_id,si.due_date,""" + PayablesRules.OPEN_SQL + """
                         AS open FROM supplier_invoices si WHERE si.tenant_id=? AND in_company(si.company_id)) o ON o.tenant_id=t.id AND o.open>0
                        WHERE t.id=?
                        GROUP BY t.id""",
                approver,
                a.id(),
                a.id(),
                a.id(),
                today,
                today.plusDays(7),
                today,
                today.plusDays(7),
                today,
                today,
                a.tenant(),
                a.tenant()));
        out.put("awaiting", approver ? s.list("""
                                SELECT p.id,p.number,p.amount,p.payment_date::text AS payment_date,p.submitted_at,s.name AS supplier,
                                       (SELECT name FROM users u WHERE u.id=p.submitted_by) AS submitted_by_name
                                FROM supplier_payments p JOIN partners s ON s.tenant_id=p.tenant_id AND s.id=p.supplier_id
                                WHERE p.tenant_id=? AND in_company(p.company_id) AND p.status='SUBMITTED' AND p.created_by<>? AND p.updated_by<>? AND p.submitted_by<>?
                                ORDER BY p.submitted_at,p.id
                                LIMIT 5""", a.tenant(), a.id(), a.id(), a.id()) : List.of());
        return out;
    }
}
