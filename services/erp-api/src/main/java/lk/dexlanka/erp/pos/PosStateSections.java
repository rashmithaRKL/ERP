package lk.dexlanka.erp.pos;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key owned by the point of sale (V84, order 9400; ADMIN, SALES and FINANCE only). */
@Component
class PosStateSections implements StateContributor {
    private final Store s;

    PosStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("pos", 9400, this::pos).visibleToRoles("ADMIN", "SALES", "FINANCE"));
    }

    /**
     * Small attention counts: open sessions, sessions open since an earlier business date (not closed yesterday),
     * sessions waiting for a manager's review, parked carts, and today's receipts with their total.
     */
    private Map<String, Object> pos(StateRequest r) {
        var today = Store.today();
        return s.one("""
                SELECT (SELECT COUNT(*) FROM pos_sessions WHERE tenant_id=? AND status='OPEN') AS open_sessions,
                       (SELECT COUNT(*) FROM pos_sessions WHERE tenant_id=? AND status='OPEN' AND business_date<?) AS stale_sessions,
                       (SELECT COUNT(*) FROM pos_sessions WHERE tenant_id=? AND status='REVIEW') AS review_sessions,
                       (SELECT COUNT(*) FROM pos_parked_sales WHERE tenant_id=? AND status='PARKED') AS parked_sales,
                       (SELECT COUNT(*) FROM pos_sales WHERE tenant_id=? AND business_date=? AND status='COMPLETED') AS receipts_today,
                       (SELECT COALESCE(SUM(total_amount),0) FROM pos_sales WHERE tenant_id=? AND business_date=? AND status='COMPLETED') AS sales_today""", r.tenant(), r.tenant(), today, r.tenant(), r.tenant(), r.tenant(), today, r.tenant(), today);
    }
}
