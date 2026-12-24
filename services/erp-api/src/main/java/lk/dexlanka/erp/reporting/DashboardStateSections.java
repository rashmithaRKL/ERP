package lk.dexlanka.erp.reporting;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * Dashboard series and KPIs for the requested period ({@link StateRequest#days()}); dates use Asia/Colombo (V16: also
 * the overdue-order count, so it matches the attention model, which compares due dates with the Colombo business day).
 */
@Component
class DashboardStateSections implements StateContributor {
    private final Store s;
    private final Entitlements entitlements;

    DashboardStateSections(Store s, Entitlements entitlements) {
        this.s = s;
        this.entitlements = entitlements;
    }

    /** The {@code metrics} figures that belong to Manufacturing; {@code pending_qc} belongs to Inventory. */
    static final List<String> MANUFACTURING_METRICS = List.of("active_orders", "output", "scrap", "overdue");

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("trend", 270, this::trend), StateSection.of("metrics", 280, this::metrics));
    }

    private List<Map<String, Object>> trend(StateRequest r) {
        return s.list("""
                SELECT to_char(d,'DD Mon') AS day,
                       COALESCE(SUM(p.good_qty),0) AS completed,
                       COALESCE(SUM(p.scrap_qty),0) AS scrap
                FROM generate_series(CURRENT_DATE-(? - 1),CURRENT_DATE,interval '1 day') d
                LEFT JOIN production_actuals p
                       ON p.tenant_id=? AND in_company(p.company_id) AND (p.created_at AT TIME ZONE 'Asia/Colombo')::date=d::date
                GROUP BY d
                ORDER BY d""", r.days(), r.tenant());
    }

    /**
     * Security review 22 December 2026 (L4): {@code metrics} is shared by every workspace, so each figure follows its
     * own section: without Manufacturing the order and production figures are null, without Inventory {@code
     * pending_qc} is null.
     */
    private Map<String, Object> metrics(StateRequest r) {
        var row = figures(r);
        var entitlement = entitlements.of(r.tenant());
        if (!entitlement.includes("MANUFACTURING")) MANUFACTURING_METRICS.forEach(k -> row.put(k, null));
        if (!entitlement.includes("INVENTORY")) row.put("pending_qc", null);
        return row;
    }

    private Map<String, Object> figures(StateRequest r) {
        var t = r.tenant();
        var days = r.days();
        return s.one("""
                SELECT (SELECT COUNT(*) FROM manufacturing_orders
                        WHERE tenant_id=? AND in_company(manufacturing_orders.company_id) AND status NOT IN ('CLOSED','CANCELLED','COMPLETED')) AS active_orders,
                       (SELECT COALESCE(SUM(good_qty),0) FROM production_actuals
                        WHERE tenant_id=? AND in_company(production_actuals.company_id) AND created_at>=CURRENT_DATE-(? - 1)) AS output,
                       (SELECT COALESCE(SUM(scrap_qty),0) FROM production_actuals
                        WHERE tenant_id=? AND in_company(production_actuals.company_id) AND created_at>=CURRENT_DATE-(? - 1)) AS scrap,
                       (SELECT COUNT(*) FROM inspections WHERE tenant_id=? AND in_company(inspections.company_id) AND status='PENDING') AS pending_qc,
                       (SELECT COUNT(*) FROM manufacturing_orders
                        WHERE tenant_id=? AND in_company(manufacturing_orders.company_id) AND due_date<(now() AT TIME ZONE 'Asia/Colombo')::date
                          AND status NOT IN ('CLOSED','CANCELLED','COMPLETED')) AS overdue""", t, t, days, t, days, t, t);
    }
}
