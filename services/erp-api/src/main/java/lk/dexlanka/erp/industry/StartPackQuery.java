package lk.dexlanka.erp.industry;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.ShopFeatures;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V133 (D15) read model of the Shop type screen (ADMIN): the shop start packs, the workspace's shop profile with its
 * pages and overview cards, the active sample products and whether this is a new, empty workspace (the first-run
 * "Choose your shop type" step).
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class StartPackQuery {
    private final Store s;
    private final PackageCatalog catalog;
    private final StartPackService service;
    private final ObjectMapper json;

    StartPackQuery(Store s, PackageCatalog catalog, StartPackService service, ObjectMapper json) {
        this.s = s;
        this.catalog = catalog;
        this.service = service;
        this.json = json;
    }

    /** {@code GET /api/admin/start-pack}. */
    public Map<String, Object> overview(Actor a) {
        a.allow();
        String tenant = a.tenant();
        var profileRows = s.list("SELECT * FROM shop_profiles WHERE tenant_id=?", tenant);
        Map<String, Object> profile = null;
        List<String> on = null;
        List<String> cards = null;
        if (!profileRows.isEmpty()) {
            var r = profileRows.getFirst();
            on = ShopFeatures.strings(r.get("features"));
            cards = ShopFeatures.strings(r.get("overview_cards"));
            profile = new LinkedHashMap<>();
            profile.put("type", r.get("shop_type"));
            profile.put("package", r.get("package_code"));
            profile.put("version", r.get("package_version"));
            profile.put("name", r.get("package_name"));
            profile.put("application_id", r.get("application_id"));
            profile.put("features", on);
            profile.put("overview_cards", cards);
            profile.put("receipt_header", r.get("receipt_header"));
            profile.put("receipt_footer", r.get("receipt_footer"));
            profile.put("roles", roles(String.valueOf(r.get("roles"))));
            profile.put("applied_at", r.get("created_at"));
            profile.put("updated_at", r.get("updated_at"));
        }
        var features = new ArrayList<Map<String, Object>>();
        for (var f : ShopFeatures.FEATURES) {
            var m = new LinkedHashMap<String, Object>();
            m.put("code", f.code());
            m.put("label", f.label());
            m.put("description", f.description());
            m.put("pages", f.pages());
            m.put("on", on == null || on.contains(f.code()));
            features.add(m);
        }
        var packs = new ArrayList<Map<String, Object>>();
        for (String code : catalog.codes()) {
            var latest = catalog.latest(code).orElseThrow();
            if (!latest.definition().isShop()) continue;
            var m = new LinkedHashMap<String, Object>(PackageViews.header(latest));
            m.put("contents", PackageViews.contents(latest.definition()));
            var last = s.list("""
                    SELECT id,number,package_version,created_count,skipped_count,applied_by_name,applied_at
                    FROM industry_package_applications WHERE tenant_id=? AND package_code=?
                    ORDER BY applied_at DESC,id DESC LIMIT 1""", tenant, code);
            m.put("lastApplied", last.isEmpty() ? null : last.getFirst());
            packs.add(m);
        }
        var samples = service.activeSamples(tenant);
        var out = new LinkedHashMap<String, Object>();
        out.put("profile", profile);
        out.put("features", features);
        out.put("overviewCards", ShopFeatures.OVERVIEW_CARDS);
        out.put("chosenCards", cards == null ? ShopFeatures.OVERVIEW_CARDS : cards);
        out.put("packs", packs);
        out.put(
                "samples",
                Map.of(
                        "active",
                        samples.size(),
                        "items",
                        samples.stream().limit(50).toList()));
        out.put("firstRun", firstRun(s, tenant));
        return out;
    }

    private List<Object> roles(String json) {
        try {
            return this.json.readValue(json, new TypeReference<List<Object>>() {});
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A new, empty workspace: no shop profile, no applied package and no product yet. */
    static boolean firstRun(Store s, String tenant) {
        return s.list("""
                        SELECT 1 WHERE EXISTS (SELECT 1 FROM shop_profiles WHERE tenant_id=?)
                          OR EXISTS (SELECT 1 FROM industry_package_applications WHERE tenant_id=?)
                          OR EXISTS (SELECT 1 FROM items WHERE tenant_id=?)""", tenant, tenant, tenant).isEmpty();
    }
}
