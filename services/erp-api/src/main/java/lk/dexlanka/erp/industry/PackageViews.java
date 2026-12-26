package lk.dexlanka.erp.industry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** V83: JSON views of package definitions (headers, per-section content counts and the full contents). */
final class PackageViews {
    private PackageViews() {}

    static Map<String, Object> header(PackageCatalog.Loaded loaded) {
        var d = loaded.definition();
        var m = new LinkedHashMap<String, Object>();
        m.put("code", d.code());
        m.put("name", d.name());
        m.put("version", d.version());
        m.put("description", d.description());
        m.put("disclaimer", d.disclaimer());
        m.put("codePrefix", d.codePrefix());
        m.put("sha256", loaded.sha256());
        // V133: a shop start pack's type and what it switches on (null for a manufacturing package).
        m.put("shop", shop(d));
        return m;
    }

    static Map<String, Object> shop(PackageDefinition d) {
        if (!d.isShop()) return null;
        var shop = d.shop();
        var m = new LinkedHashMap<String, Object>();
        m.put("type", shop.type());
        m.put("tagline", shop.tagline());
        m.put("features", shop.features());
        m.put("modules", shop.modules());
        m.put("overviewCards", shop.overviewCards());
        m.put("roles", shop.roles());
        m.put("receipt", shop.receipt());
        m.put("taxRegimeVersion", shop.taxRegimeVersion());
        m.put(
                "samples",
                d.items().stream().filter(PackageDefinition.Item::isSample).count());
        return m;
    }

    /** Number of template entries per section (only sections the version has). */
    static Map<String, Object> contents(PackageDefinition d) {
        var m = new LinkedHashMap<String, Object>();
        put(m, Section.UNITS, d.units().size());
        put(m, Section.CATEGORIES, d.categories().size());
        put(m, Section.TAXES, d.isShop() && d.shop().taxRegimeVersion() != null ? 1 : 0);
        put(m, Section.ITEMS, d.items().size());
        put(m, Section.PRICES, (int)
                d.items().stream().filter(i -> i.salePrice() != null).count());
        put(m, Section.REORDER_RULES, (int) d.items().stream()
                .filter(PackageDefinition.Item::hasReorderRule)
                .count());
        put(m, Section.TILL, d.isShop() && d.shop().receipt() != null ? 1 : 0);
        put(m, Section.EXPIRY_ALERTS, d.isShop() ? d.shop().expiryAlerts().size() : 0);
        put(m, Section.WORK_CENTERS, d.workCenterTypes().size());
        put(
                m,
                Section.REASON_CODES,
                d.reasonCodes().size() + d.downtimeReasons().size());
        put(m, Section.BOMS, d.boms().size());
        put(m, Section.ROUTINGS, d.routings().size());
        put(m, Section.QUALITY_PLANS, d.qualityPlans().size());
        put(m, Section.MAINTENANCE_PLANS, d.maintenancePlans().size());
        put(m, Section.ACCOUNTS, d.accounts().size());
        put(m, Section.APPROVAL_POLICIES, d.approvalPolicies().size());
        put(m, Section.SHOP_PROFILE, d.isShop() ? 1 : 0);
        return m;
    }

    private static void put(Map<String, Object> m, Section section, int count) {
        if (count > 0) m.put(section.name(), count);
    }

    /** The section labels, in apply order, for the client. */
    static List<Map<String, Object>> sections() {
        var out = new ArrayList<Map<String, Object>>();
        for (Section s : Section.values()) out.add(Map.of("section", s.name(), "label", s.label, "optIn", s.optIn));
        return out;
    }
}
