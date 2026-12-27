package lk.dexlanka.erp.platform;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V133 (D15): the shop pages a start pack switches on or off within the workspace's plan, and the Business overview
 * cards. A workspace without a shop profile ({@code shop_profiles}) keeps every page and card, as before V133. A page
 * switched off is only hidden from the navigation, the command palette and the overview: its data stays readable at
 * its address and in reports, and every API keeps its own module and role checks (disabling stops nothing that is
 * legally required, MB-5 rule 5).
 */
public final class ShopFeatures {
    private ShopFeatures() {}

    /** One shop feature: its label for the Shop type screen and the web pages it shows. */
    public record Feature(String code, String label, String description, List<String> pages) {}

    public static final List<Feature> FEATURES = List.of(
            new Feature(
                    "BAKE_PLAN",
                    "Bake plan and recipe margins",
                    "Tomorrow's bake from past sales and cake orders; recipe cost against the till price",
                    List.of("/bake-plan", "/margins")),
            new Feature(
                    "WASTE",
                    "Waste and expiry",
                    "Leftovers, markdowns and stock near its expiry date",
                    List.of("/waste")),
            new Feature(
                    "BRANCHES",
                    "Branches",
                    "Several shops or a central kitchen with branch orders and transfers",
                    List.of("/branches")),
            new Feature(
                    "WHOLESALE",
                    "Wholesale",
                    "Trade customers on price lists and credit, standing orders",
                    List.of("/wholesale")));

    /** The Business overview cards, in display order. */
    public static final List<String> OVERVIEW_CARDS = List.of(
            "SALES_TODAY",
            "OPEN_SHIFTS",
            "CAKE_ORDERS",
            "BANK_TRANSFERS",
            "EXPIRING",
            "LOW_STOCK",
            "REVENUE",
            "SHOP_SERVER");

    public static boolean known(String code) {
        return FEATURES.stream().anyMatch(f -> f.code().equals(code));
    }

    /** A {@code text[]} column as a list (empty for null). */
    public static List<String> strings(Object value) {
        if (value == null) return List.of();
        if (value instanceof java.sql.Array array) {
            try {
                return List.of((String[]) array.getArray());
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
        }
        if (value instanceof String[] values) return List.of(values);
        throw new IllegalStateException("Not a text array: " + value.getClass());
    }

    /** The pages hidden by a profile whose switched-on features are {@code on}. */
    public static List<String> hiddenPages(List<String> on) {
        var out = new ArrayList<String>();
        for (var f : FEATURES) if (!on.contains(f.code())) out.addAll(f.pages());
        return out;
    }

    /**
     * {@code /api/auth/me} {@code shop}: the workspace's shop type, switched-on features, hidden pages and overview
     * cards, or null without a shop profile (every page and card shown).
     */
    public static Map<String, Object> describe(Store s, String tenant) {
        var rows = s.list(
                "SELECT shop_type,package_name,features,overview_cards FROM shop_profiles WHERE tenant_id=?", tenant);
        if (rows.isEmpty()) return null;
        var r = rows.getFirst();
        var features = strings(r.get("features"));
        var m = new LinkedHashMap<String, Object>();
        m.put("type", r.get("shop_type"));
        m.put("name", r.get("package_name"));
        m.put("features", features);
        m.put("hiddenPages", hiddenPages(features));
        m.put("overviewCards", strings(r.get("overview_cards")));
        return m;
    }
}
