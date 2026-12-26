package lk.dexlanka.erp.branches;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/**
 * {@code /api/state} key {@code branches} (order 13400): the branches the user sees (with whether the workspace is in
 * simple mode, one branch), tomorrow's branch orders still in draft or submitted, and transfers in transit.
 */
@Component
class BranchStateSections implements StateContributor {
    private final Store s;
    private final BranchQuery query;
    private final BranchDirectory directory;

    BranchStateSections(Store s, BranchQuery query, BranchDirectory directory) {
        this.s = s;
        this.query = query;
        this.directory = directory;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("branches", 13400, this::branches)
                .visibleToRoles("ADMIN", "SALES", "PLANNER", "WAREHOUSE", "FINANCE"));
    }

    private Map<String, Object> branches(StateRequest r) {
        String tenant = r.tenant();
        var out = new LinkedHashMap<String, Object>();
        var list = new ArrayList<Map<String, Object>>();
        for (var b : query.visible(r.actor())) {
            var row = new LinkedHashMap<String, Object>();
            row.put("id", b.get("id"));
            row.put("code", b.get("code"));
            row.put("name", b.get("name"));
            row.put("kind", b.get("kind"));
            row.put("active", b.get("active"));
            row.put("is_default", b.get("is_default"));
            row.put("stock_warehouse_id", directory.stockWarehouse(tenant, b));
            list.add(row);
        }
        out.put("simple", directory.count(tenant) < 2);
        out.put("list", list);
        var tomorrow = Store.today().plusDays(1);
        out.put("tomorrow", tomorrow.toString());
        out.put("orders_tomorrow", s.list("""
                        SELECT o.status,COUNT(*) AS n FROM branch_orders o
                        WHERE o.tenant_id=? AND in_company(o.company_id) AND o.delivery_date=? AND o.status IN ('DRAFT','SUBMITTED')
                        GROUP BY o.status ORDER BY o.status""", tenant, tomorrow));
        out.put(
                "in_transit",
                s.one(
                                "SELECT COUNT(*) AS n FROM branch_transfers t WHERE t.tenant_id=? AND in_company(t.company_id) AND t.status='DISPATCHED'",
                                tenant)
                        .get("n"));
        return out;
    }
}
