package lk.dexlanka.erp.waste;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/** V128 waste settings of a workspace (the defaults while it has none) and the alert window of each category. */
@Component
class WasteSettings {
    static final int DEFAULT_EXPIRY_DAYS = 7;
    static final BigDecimal DEFAULT_HEAVY_WASTE_PCT = BigDecimal.valueOf(15);
    static final LocalTime DEFAULT_SUGGEST_AT = LocalTime.of(17, 0);
    static final BigDecimal DEFAULT_SUGGEST_MARGIN_PCT = BigDecimal.valueOf(20);

    private final Store s;

    WasteSettings(Store s) {
        this.s = s;
    }

    record Settings(
            String warehouseId,
            int expiryDays,
            BigDecimal heavyWastePct,
            LocalTime suggestAt,
            BigDecimal suggestMarginPct,
            String updatedAt) {
        Map<String, Object> toMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("warehouse_id", warehouseId);
            m.put("expiry_days", expiryDays);
            m.put("heavy_waste_pct", heavyWastePct);
            m.put("suggest_at", suggestAt.toString());
            m.put("suggest_margin_pct", suggestMarginPct);
            m.put("updated_at", updatedAt);
            return m;
        }
    }

    Settings of(String tenant) {
        var rows = s.list("SELECT * FROM waste_settings WHERE tenant_id=?", tenant);
        if (rows.isEmpty())
            return new Settings(
                    null,
                    DEFAULT_EXPIRY_DAYS,
                    DEFAULT_HEAVY_WASTE_PCT,
                    DEFAULT_SUGGEST_AT,
                    DEFAULT_SUGGEST_MARGIN_PCT,
                    null);
        var r = rows.getFirst();
        return new Settings(
                (String) r.get("warehouse_id"),
                ((Number) r.get("expiry_days")).intValue(),
                dec(r.get("heavy_waste_pct")),
                Markdowns.time(r.get("suggest_at")),
                dec(r.get("suggest_margin_pct")),
                String.valueOf(r.get("updated_at")));
    }

    /**
     * The shop whose leftovers are recorded: the settings' warehouse, else the bake plan's, else the first active
     * till's, else the first finished-goods warehouse.
     */
    String warehouse(String tenant, Settings settings) {
        if (settings.warehouseId() != null) return settings.warehouseId();
        var rows =
                s.list("SELECT warehouse_id FROM bake_settings WHERE tenant_id=? AND warehouse_id IS NOT NULL", tenant);
        if (!rows.isEmpty()) return str(rows.getFirst(), "warehouse_id");
        rows = s.list(
                "SELECT warehouse_id FROM pos_registers WHERE tenant_id=? AND active ORDER BY code,id LIMIT 1", tenant);
        if (!rows.isEmpty()) return str(rows.getFirst(), "warehouse_id");
        rows = s.list(
                "SELECT id FROM warehouses WHERE tenant_id=? AND active ORDER BY (kind='FINISHED') DESC,id LIMIT 1",
                tenant);
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }

    /** The categories with their own alert window. */
    List<Map<String, Object>> categories(String tenant) {
        return s.list("""
                SELECT d.category_id,c.name,d.days FROM waste_expiry_days d
                JOIN item_categories c ON c.tenant_id=d.tenant_id AND c.id=d.category_id
                WHERE d.tenant_id=? ORDER BY c.name,d.category_id""", tenant);
    }

    /** The alert window of each category that has one, by category id. */
    Map<String, Integer> categoryDays(String tenant) {
        var out = new HashMap<String, Integer>();
        for (var r : s.list("SELECT category_id,days FROM waste_expiry_days WHERE tenant_id=?", tenant))
            out.put(str(r, "category_id"), ((Number) r.get("days")).intValue());
        return out;
    }

    /** A category chain's window: the nearest category with its own, else the workspace default. */
    static int days(List<String> chain, Map<String, Integer> categoryDays, int fallback) {
        for (String c : chain) if (categoryDays.containsKey(c)) return categoryDays.get(c);
        return fallback;
    }
}
