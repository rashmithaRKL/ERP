package lk.dexlanka.erp.bakery;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/** The workspace's bake plan and margin settings ({@code bake_settings}; the defaults when it has no row). */
@Component
class BakerySettings {
    static final BigDecimal DEFAULT_THRESHOLD = BigDecimal.valueOf(25);

    private final Store s;

    BakerySettings(Store s) {
        this.s = s;
    }

    record Settings(
            int historyWeeks,
            BigDecimal bufferPct,
            BigDecimal trendCapPct,
            BigDecimal soldOutUpliftPct,
            BigDecimal marginThresholdPct,
            String costMethod,
            String warehouseId) {
        Map<String, Object> toMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("history_weeks", historyWeeks);
            m.put("buffer_pct", bufferPct);
            m.put("trend_cap_pct", trendCapPct);
            m.put("sold_out_uplift_pct", soldOutUpliftPct);
            m.put("margin_threshold_pct", marginThresholdPct);
            m.put("cost_method", costMethod);
            m.put("warehouse_id", warehouseId);
            return m;
        }
    }

    Settings of(String tenant) {
        var rows = s.list("SELECT * FROM bake_settings WHERE tenant_id=?", tenant);
        if (rows.isEmpty())
            return new Settings(
                    6, BigDecimal.TEN, BigDecimal.valueOf(25), BigDecimal.TEN, DEFAULT_THRESHOLD, "LATEST", null);
        var r = rows.getFirst();
        return new Settings(
                ((Number) r.get("history_weeks")).intValue(),
                dec(r.get("buffer_pct")),
                dec(r.get("trend_cap_pct")),
                dec(r.get("sold_out_uplift_pct")),
                dec(r.get("margin_threshold_pct")),
                str(r, "cost_method"),
                (String) r.get("warehouse_id"));
    }

    /** Category thresholds by category id. */
    Map<String, BigDecimal> categoryThresholds(String tenant) {
        var out = new HashMap<String, BigDecimal>();
        for (var r : s.list("SELECT category_id,threshold_pct FROM bake_category_thresholds WHERE tenant_id=?", tenant))
            out.put(str(r, "category_id"), dec(r.get("threshold_pct")));
        return out;
    }

    /**
     * The warehouse bakes post into and plans net against: the setting, else the warehouse of the first active till
     * register, else the first finished-goods warehouse, else any warehouse; null when the workspace has none.
     */
    String warehouse(String tenant, Settings settings) {
        if (settings.warehouseId() != null) return settings.warehouseId();
        var rows = s.list(
                "SELECT warehouse_id FROM pos_registers WHERE tenant_id=? AND active ORDER BY code,id LIMIT 1", tenant);
        if (!rows.isEmpty()) return str(rows.getFirst(), "warehouse_id");
        rows = s.list(
                "SELECT id FROM warehouses WHERE tenant_id=? AND active ORDER BY (kind='FINISHED') DESC,id LIMIT 1",
                tenant);
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }
}
