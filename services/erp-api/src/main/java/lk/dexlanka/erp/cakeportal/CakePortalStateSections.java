package lk.dexlanka.erp.cakeportal;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/**
 * {@code /api/state} key of the V131 online cake orders (order 13300; ADMIN, SALES and FINANCE): whether the order page
 * is on, requests awaiting the shop's answer, accepted ones waiting for their deposit and those whose customer reported
 * a bank transfer (Finance's to verify), the customers' answers pending on a proposed change, and the oldest new one.
 */
@Component
class CakePortalStateSections implements StateContributor {
    private final Store s;

    CakePortalStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("cake_portal", 13300, this::portal).visibleToRoles("ADMIN", "SALES", "FINANCE"));
    }

    private Map<String, Object> portal(StateRequest r) {
        return s.one(
                "SELECT COALESCE((SELECT enabled FROM cake_portal_settings WHERE tenant_id=?),false) AS enabled,"
                        + "COUNT(*) FILTER (WHERE t.status='REQUESTED') AS requested,"
                        + "COUNT(*) FILTER (WHERE t.status='CHANGE_PROPOSED') AS change_proposed,"
                        + "COUNT(*) FILTER (WHERE t.status='AWAITING_DEPOSIT') AS awaiting_deposit,"
                        + "COUNT(*) FILTER (WHERE t.status='AWAITING_DEPOSIT' AND t.transfer_reported_at IS NOT NULL)"
                        + " AS transfers_reported,"
                        + "MIN(t.created_at) FILTER (WHERE t.status='REQUESTED') AS oldest_requested"
                        + " FROM (SELECT " + CakePortalRequests.EFFECTIVE
                        + " AS status,r.transfer_reported_at,r.created_at"
                        + " FROM cake_portal_requests r WHERE r.tenant_id=?) t",
                r.tenant(),
                r.tenant());
    }
}
