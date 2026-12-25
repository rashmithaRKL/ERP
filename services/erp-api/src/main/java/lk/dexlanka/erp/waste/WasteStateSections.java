package lk.dexlanka.erp.waste;

import static lk.dexlanka.erp.platform.Store.dec;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/**
 * {@code /api/state} key {@code waste} (order 13000): today's leftovers at the shop (recorded or not, due from the hint
 * time, overdue when their last day has passed), stock expiring this
 * week and already expired, the last seven days' waste, the markdown hints due now and the open expiry alerts. Null for
 * a workspace with none of these.
 */
@Component
class WasteStateSections implements StateContributor {
    private final Store s;
    private final WasteQuery query;
    private final WasteSettings settings;

    WasteStateSections(Store s, WasteQuery query, WasteSettings settings) {
        this.s = s;
        this.query = query;
        this.settings = settings;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(
                StateSection.of("waste", 13000, this::waste).visibleToRoles("ADMIN", "SALES", "PLANNER", "FINANCE"));
    }

    private Map<String, Object> waste(StateRequest r) {
        String tenant = r.tenant();
        var today = Store.today();
        var set = settings.of(tenant);
        String warehouse = settings.warehouse(tenant, set);
        var out = new LinkedHashMap<String, Object>();
        out.put("shop_warehouse_id", warehouse);

        var leftovers = new LinkedHashMap<String, Object>();
        leftovers.put("date", today.toString());
        int lots = 0;
        int overdue = 0;
        BigDecimal units = BigDecimal.ZERO;
        BigDecimal value = BigDecimal.ZERO;
        if (warehouse != null)
            for (var l : query.leftoverLots(tenant, warehouse, today)) {
                lots++;
                if (((java.sql.Date) l.get("last_day")).toLocalDate().isBefore(today)) overdue++;
                BigDecimal q = dec(l.get("quantity"));
                BigDecimal onHand = dec(l.get("on_hand"));
                units = units.add(q);
                if (onHand.signum() > 0)
                    value = value.add(dec(l.get("value_amount")).multiply(q).divide(onHand, 6, RoundingMode.HALF_UP));
            }
        leftovers.put("lots", lots);
        leftovers.put("overdue", overdue);
        // The leftovers are due once the shop is closing (the markdown hint time), or at once when a day was missed.
        leftovers.put("due", !Markdowns.now().isBefore(set.suggestAt()));
        leftovers.put("units", units);
        leftovers.put("value", value.setScale(2, RoundingMode.HALF_UP));
        leftovers.put(
                "recorded",
                warehouse != null
                        && !s.list(
                                        "SELECT 1 FROM waste_records w WHERE w.tenant_id=? AND in_company(w.company_id) AND w.warehouse_id=? AND w.business_date=? AND w.kind='LEFTOVERS' LIMIT 1",
                                        tenant,
                                        warehouse,
                                        today)
                                .isEmpty());
        out.put("leftovers", leftovers);

        var expiring = query.expiring(tenant, today, null);
        var totals = WasteQuery.totals(expiring, today);
        totals.put(
                "top",
                expiring.stream()
                        .filter(l -> ((Number) l.get("days_left")).longValue() >= 0)
                        .limit(5)
                        .map(l -> {
                            var m = new LinkedHashMap<String, Object>();
                            for (String k : List.of(
                                    "lot_id",
                                    "lot_number",
                                    "item_id",
                                    "name",
                                    "uom",
                                    "warehouse_name",
                                    "expiry_date",
                                    "days_left",
                                    "quantity",
                                    "value")) m.put(k, l.get(k));
                            return m;
                        })
                        .toList());
        out.put("expiring", totals);

        var week = s.one("""
                SELECT COALESCE(SUM(wl.quantity),0) AS quantity,COALESCE(SUM(wl.value),0) AS value FROM waste_record_lines wl
                JOIN waste_records w ON w.tenant_id=wl.tenant_id AND in_company(w.company_id) AND w.id=wl.record_id
                WHERE wl.tenant_id=? AND in_company(wl.company_id) AND wl.action='WASTE' AND w.business_date BETWEEN ? AND ?""", tenant, today.minusDays(6), today);
        var wasteWeek = new LinkedHashMap<String, Object>();
        wasteWeek.put("quantity", dec(week.get("quantity")));
        wasteWeek.put("value", dec(week.get("value")).setScale(2, RoundingMode.HALF_UP));
        out.put("waste_week", wasteWeek);
        var hints = warehouse == null
                ? List.of()
                : (List<?>)
                        query.suggestions(tenant, warehouse, Markdowns.now()).get("items");
        out.put("markdown_hints", hints.size());
        out.put(
                "alerts_open",
                ((Number) s.one(
                                        "SELECT COUNT(*) AS n FROM stock_expiry_alerts x WHERE x.tenant_id=? AND in_company(x.company_id) AND x.status='OPEN'",
                                        tenant)
                                .get("n"))
                        .intValue());
        boolean any = lots > 0
                || !expiring.isEmpty()
                || dec(week.get("value")).signum() > 0
                || dec(week.get("quantity")).signum() > 0
                || !s.list("SELECT 1 FROM markdown_rules WHERE tenant_id=? AND active LIMIT 1", tenant)
                        .isEmpty();
        return any ? out : null;
    }
}
