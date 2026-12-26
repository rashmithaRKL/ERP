package lk.dexlanka.erp.wholesale;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/**
 * {@code /api/state} key {@code wholesale} (order 13450): how many wholesale customers there are, and today's and
 * tomorrow's wholesale orders by status (held for credit, open, delivered, invoiced).
 */
@Component
class WholesaleStateSections implements StateContributor {
    private final Store s;

    WholesaleStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("wholesale", 13450, this::wholesale)
                .visibleToRoles("ADMIN", "SALES", "WAREHOUSE", "FINANCE"));
    }

    private Map<String, Object> wholesale(StateRequest r) {
        String tenant = r.tenant();
        var out = new LinkedHashMap<String, Object>();
        out.put(
                "customers",
                s.one(
                                "SELECT COUNT(*) AS n FROM wholesale_customers w WHERE w.tenant_id=? AND in_company(w.company_id) AND w.active",
                                tenant)
                        .get("n"));
        out.put("today", Store.today().toString());
        out.put("orders", s.list("""
                        SELECT o.delivery_date::text AS delivery_date,o.status,COUNT(*) AS n,COALESCE(SUM(o.total),0) AS total
                        FROM wholesale_orders o
                        WHERE o.tenant_id=? AND in_company(o.company_id) AND o.delivery_date BETWEEN ? AND ? AND o.status<>'CANCELLED'
                        GROUP BY o.delivery_date,o.status ORDER BY o.delivery_date,o.status""", tenant, Store.today(), Store.today().plusDays(1)));
        return out;
    }
}
