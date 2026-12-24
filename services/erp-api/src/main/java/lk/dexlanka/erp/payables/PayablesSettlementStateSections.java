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

/** {@code /api/state} key {@code payables_settlement} (V48, order 5800; ADMIN and FINANCE only). */
@Component
class PayablesSettlementStateSections implements StateContributor {
    /** An advance still open this many days after its payment is an attention item. */
    static final int OLD_ADVANCE_DAYS = 60;

    private final Store s;
    private final ApprovalPolicyService policies;

    PayablesSettlementStateSections(Store s, ApprovalPolicyService policies) {
        this.s = s;
        this.policies = policies;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(
                StateSection.of("payables_settlement", 5800, this::settlement).visibleToRoles("ADMIN", "FINANCE"));
    }

    /**
     * Attention counts: supplier write-offs awaiting approval (all, and those the viewer may approve: an approver role
     * of the SUPPLIER_WRITE_OFF policy who neither created, last edited nor submitted them) with up to five of the
     * latter, and supplier advances still open more than 60 days after their payment (count, amount and the five
     * oldest), to refund, apply or write off.
     */
    private Map<String, Object> settlement(StateRequest r) {
        var a = r.actor();
        boolean approver = policies.approverDecision(a.tenant(), ApprovalPolicyService.SUPPLIER_WRITE_OFF, null)
                .roleMayApprove(a);
        var cutoff = Store.today().minusDays(OLD_ADVANCE_DAYS);
        String advances = """
                SELECT p.id,p.number,p.payment_date::text AS payment_date,p.amount,s.name AS supplier,p.supplier_id,
                       p.amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                          WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id) AND x.payment_id=p.id),0) AS open_amount
                FROM supplier_payments p JOIN partners s ON s.tenant_id=p.tenant_id AND s.id=p.supplier_id
                WHERE p.tenant_id=? AND in_company(p.company_id) AND p.status='POSTED' AND p.payment_date<?""";
        var out = new LinkedHashMap<String, Object>(s.one(
                """
                SELECT (SELECT COUNT(*) FROM supplier_write_offs WHERE tenant_id=t.id AND in_company(supplier_write_offs.company_id) AND status='SUBMITTED') AS awaiting_approval,
                       (SELECT COUNT(*) FROM supplier_write_offs WHERE tenant_id=t.id AND in_company(supplier_write_offs.company_id) AND status='SUBMITTED' AND ?
                          AND created_by<>? AND updated_by<>? AND submitted_by<>?) AS awaiting_my_approval,
                       (SELECT COUNT(*) FROM supplier_write_offs WHERE tenant_id=t.id AND in_company(supplier_write_offs.company_id) AND status='DRAFT') AS drafts,
                       (SELECT COUNT(*) FROM (""" + advances + """
                        ) o WHERE o.open_amount>0) AS old_advances,
                       (SELECT COALESCE(SUM(o.open_amount),0) FROM (""" + advances + """
                        ) o WHERE o.open_amount>0) AS old_advances_amount
                FROM tenants t WHERE t.id=?""",
                approver,
                a.id(),
                a.id(),
                a.id(),
                a.tenant(),
                cutoff,
                a.tenant(),
                cutoff,
                a.tenant()));
        out.put("old_advance_days", OLD_ADVANCE_DAYS);
        out.put("awaiting", approver ? s.list("""
                                SELECT w.id,w.number,w.kind,w.amount,w.write_off_date::text AS write_off_date,w.submitted_at,
                                       s.name AS supplier,(SELECT name FROM users u WHERE u.id=w.submitted_by) AS submitted_by_name
                                FROM supplier_write_offs w JOIN partners s ON s.tenant_id=w.tenant_id AND s.id=w.supplier_id
                                WHERE w.tenant_id=? AND in_company(w.company_id) AND w.status='SUBMITTED' AND w.created_by<>? AND w.updated_by<>? AND w.submitted_by<>?
                                ORDER BY w.submitted_at,w.id
                                LIMIT 5""", a.tenant(), a.id(), a.id(), a.id()) : List.of());
        out.put(
                "advances",
                s.list(
                        "SELECT * FROM (" + advances
                                + ") o WHERE o.open_amount>0 ORDER BY o.payment_date,o.number LIMIT 5",
                        a.tenant(),
                        cutoff));
        return out;
    }
}
