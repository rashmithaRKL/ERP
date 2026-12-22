package lk.dexlanka.erp.sourcing;

import static lk.dexlanka.erp.platform.Store.dec;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/**
 * V111 {@code /api/state} key {@code replenishment} (order 11700; ADMIN, PLANNER, WAREHOUSE): reorder attention counts
 * from {@link ReorderPlanner} with its default filters, lifecycle counts of active items and up to five lines with the
 * largest shortfall.
 */
@Component
class ReplenishmentStateSections implements StateContributor {
    private final Store s;
    private final ReorderPlanner planner;

    ReplenishmentStateSections(Store s, ReorderPlanner planner) {
        this.s = s;
        this.planner = planner;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("replenishment", 11700, this::replenishment)
                .visibleToRoles("ADMIN", "PLANNER", "WAREHOUSE"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> replenishment(StateRequest r) {
        var plan = planner.plan(r.tenant(), null, null, false);
        var lines = new ArrayList<Map<String, Object>>();
        int supplierGroups = 0;
        int withoutSupplier = 0;
        for (var g : (List<Map<String, Object>>) plan.get("groups")) {
            var groupLines = (List<Map<String, Object>>) g.get("lines");
            lines.addAll(groupLines);
            if (g.get("supplier_id") == null) withoutSupplier += groupLines.size();
            else supplierGroups++;
        }
        var counts = s.one("""
                SELECT COUNT(*) FILTER (WHERE lifecycle_status='PHASE_OUT') AS phase_out,
                       COUNT(*) FILTER (WHERE lifecycle_status='DISCONTINUED') AS discontinued,
                       COUNT(*) FILTER (WHERE lifecycle_status='BLOCKED') AS blocked
                FROM items WHERE tenant_id=? AND active AND lifecycle_status<>'ACTIVE'""", r.tenant());
        var out = new LinkedHashMap<String, Object>();
        out.put("below_reorder_point", lines.size());
        out.put(
                "below_min",
                lines.stream()
                        .filter(l -> Boolean.TRUE.equals(l.get("below_min")))
                        .count());
        out.put("supplier_groups", supplierGroups);
        out.put("without_supplier", withoutSupplier);
        out.put("phase_out_items", ((Number) counts.get("phase_out")).longValue());
        out.put("discontinued_items", ((Number) counts.get("discontinued")).longValue());
        out.put("blocked_items", ((Number) counts.get("blocked")).longValue());
        out.put(
                "top",
                lines.stream()
                        .sorted(Comparator.comparing((Map<String, Object> l) -> dec(l.get("shortfall")))
                                .reversed()
                                .thenComparing(l -> String.valueOf(l.get("sku"))))
                        .limit(5)
                        .map(l -> {
                            var t = new LinkedHashMap<String, Object>();
                            t.put("item_id", l.get("item_id"));
                            t.put("sku", l.get("sku"));
                            t.put("name", l.get("name"));
                            t.put("warehouse", l.get("warehouse"));
                            t.put("position", l.get("position"));
                            t.put("reorder_point", l.get("reorder_point"));
                            t.put("suggested_quantity", l.get("suggested_quantity"));
                            t.put("supplier", l.get("supplier"));
                            return t;
                        })
                        .toList());
        return out;
    }
}
