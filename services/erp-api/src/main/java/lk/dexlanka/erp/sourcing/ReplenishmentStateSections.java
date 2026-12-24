package lk.dexlanka.erp.sourcing;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/**
 * V111 {@code /api/state} key {@code replenishment} (order 11700; ADMIN, PLANNER, WAREHOUSE): cheap attention counts in
 * one SQL aggregate, every state call. The planning rows are those of {@link ReorderPlanner} (stock-level rows of
 * active warehouses, else item-level fields) for active, purchasable items in lifecycle ACTIVE, counted on available
 * stock (on hand less reserved) before open purchase orders; the reorder screen nets those.
 */
@Component
class ReplenishmentStateSections implements StateContributor {
    private static final String COUNTS = """
            WITH rows AS (
                SELECT l.item_id,l.min_qty,l.reorder_point,COALESCE(st.on_hand,0)-COALESCE(st.reserved,0) AS available
                FROM item_stock_levels l
                JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id AND w.active
                JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                LEFT JOIN LATERAL (
                    SELECT SUM(b.quantity) AS on_hand,SUM(b.reserved) AS reserved
                    FROM lots lt JOIN stock_balances b ON b.tenant_id=lt.tenant_id AND in_company(b.company_id) AND b.lot_id=lt.id
                    WHERE lt.tenant_id=l.tenant_id AND in_company(lt.company_id) AND lt.item_id=l.item_id AND lt.warehouse_id=l.warehouse_id
                      AND lt.status IN ('RELEASED','QUARANTINE')) st ON true
                WHERE l.tenant_id=:t AND i.active AND i.purchasable AND i.lifecycle_status='ACTIVE'
                UNION ALL
                SELECT i.id,i.reorder_level,COALESCE(i.reorder_point,i.reorder_level),
                       COALESCE(st.on_hand,0)-COALESCE(st.reserved,0)
                FROM items i
                LEFT JOIN LATERAL (
                    SELECT SUM(b.quantity) AS on_hand,SUM(b.reserved) AS reserved
                    FROM lots lt JOIN stock_balances b ON b.tenant_id=lt.tenant_id AND in_company(b.company_id) AND b.lot_id=lt.id
                    WHERE lt.tenant_id=i.tenant_id AND in_company(lt.company_id) AND lt.item_id=i.id AND lt.status IN ('RELEASED','QUARANTINE')) st ON true
                WHERE i.tenant_id=:t AND i.active AND i.purchasable AND i.lifecycle_status='ACTIVE'
                  AND item_type_is_stocked(i.type) AND (COALESCE(i.reorder_point,0)>0 OR i.reorder_level>0)
                  AND NOT EXISTS (SELECT 1 FROM item_stock_levels x WHERE x.tenant_id=i.tenant_id AND x.item_id=i.id)
            ), low AS (SELECT * FROM rows WHERE available<=reorder_point)
            SELECT (SELECT COUNT(*) FROM low) AS below_reorder_point,
                   (SELECT COUNT(*) FROM low WHERE available<min_qty) AS below_min,
                   (SELECT COUNT(*) FROM low WHERE NOT EXISTS (
                        SELECT 1 FROM item_suppliers s JOIN partners p ON p.tenant_id=s.tenant_id AND p.id=s.supplier_id
                        WHERE s.tenant_id=:t AND s.item_id=low.item_id AND p.active)
                      AND NOT EXISTS (
                        SELECT 1 FROM items i JOIN partners p ON p.tenant_id=i.tenant_id AND p.id=i.primary_supplier_id
                        WHERE i.tenant_id=:t AND i.id=low.item_id AND p.active)) AS without_supplier,
                   c.phase_out,c.discontinued,c.blocked
            FROM (SELECT COUNT(*) FILTER (WHERE lifecycle_status='PHASE_OUT') AS phase_out,
                         COUNT(*) FILTER (WHERE lifecycle_status='DISCONTINUED') AS discontinued,
                         COUNT(*) FILTER (WHERE lifecycle_status='BLOCKED') AS blocked
                  FROM items WHERE tenant_id=:t AND active AND lifecycle_status<>'ACTIVE') c""".replace(":t", "?");
    /** The tenant binds every placeholder. */
    private static final int PARAMETERS =
            COUNTS.length() - COUNTS.replace("?", "").length();

    private final Store s;

    ReplenishmentStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("replenishment", 11700, this::replenishment)
                .visibleToRoles("ADMIN", "PLANNER", "WAREHOUSE"));
    }

    private Map<String, Object> replenishment(StateRequest r) {
        var args = new Object[PARAMETERS];
        Arrays.fill(args, r.tenant());
        var counts = s.one(COUNTS, args);
        var out = new LinkedHashMap<String, Object>();
        out.put("below_reorder_point", ((Number) counts.get("below_reorder_point")).longValue());
        out.put("below_min", ((Number) counts.get("below_min")).longValue());
        out.put("without_supplier", ((Number) counts.get("without_supplier")).longValue());
        out.put("phase_out_items", ((Number) counts.get("phase_out")).longValue());
        out.put("discontinued_items", ((Number) counts.get("discontinued")).longValue());
        out.put("blocked_items", ((Number) counts.get("blocked")).longValue());
        return out;
    }
}
