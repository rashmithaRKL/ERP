package lk.dexlanka.erp.backdating;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key {@code backdating} (MB-27h, V102, order 10800; ADMIN, FINANCE and SALES). */
@Component
class BackdatingStateSections implements StateContributor {
    private final Store s;
    private final BackdatingControl control;
    private final BackdatingQuery query;

    BackdatingStateSections(Store s, BackdatingControl control, BackdatingQuery query) {
        this.s = s;
        this.control = control;
        this.query = query;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("backdating", 10800, this::backdating).visibleToRoles("ADMIN", "FINANCE", "SALES"));
    }

    /**
     * The window, the requests waiting for approval (all of them and those the viewer may approve, with up to five of
     * the latter for the attention center; approvers only) and the viewer's own open requests.
     */
    private Map<String, Object> backdating(StateRequest r) {
        var a = r.actor();
        var w = control.window(a.tenant());
        boolean approver = BackdatingControl.approverRole(a);
        var counts = s.one(
                """
                SELECT COUNT(*) FILTER (WHERE status='REQUESTED') AS awaiting_approval,
                       COUNT(*) FILTER (WHERE status='REQUESTED' AND requested_by<>?) AS awaiting_my_approval,
                       COUNT(*) FILTER (WHERE status='REQUESTED' AND requested_by=?) AS my_requested,
                       COUNT(*) FILTER (WHERE status='APPROVED' AND requested_by=?) AS my_approved
                FROM backdating_approvals WHERE tenant_id=? AND status IN ('REQUESTED','APPROVED')""",
                a.id(),
                a.id(),
                a.id(),
                a.tenant());
        var out = new LinkedHashMap<String, Object>();
        out.put("enabled", w.enabled());
        out.put("window_days", w.days());
        out.put("window_start", w.start() == null ? null : w.start().toString());
        out.put("awaiting_approval", approver ? counts.get("awaiting_approval") : 0);
        out.put("awaiting_my_approval", approver ? counts.get("awaiting_my_approval") : 0);
        out.put("awaiting", query.awaiting(a, 5));
        out.put("my_requested", counts.get("my_requested"));
        out.put("my_approved", counts.get("my_approved"));
        return out;
    }
}
