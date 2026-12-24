package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.traceability.RecallHolds;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Till shortcuts for a busy counter (Bakery POS Phase 2, no migration): the signed-in cashier's recent items and the
 * register's most-sold items of the last 30 days ({@link #items}), and the stock and browse attributes of the items on
 * screen ({@link #details}): sellable quantity (released, unexpired, not on a recall hold, less reservations, exactly
 * what checkout can issue), the quantity only held in expired lots, the reorder level, selling-unit factors, the item
 * category with its parent (category and subcategory), and the variant family and attributes.
 *
 * <p>Both reads follow the till's access rules: TILL roles only, and the register must be one the actor may sell on
 * ({@link PosAccess#sellingRegister}: a cashier's assigned registers within their warehouse scope; another tenant's or
 * an unassigned register is "not found"). Recent items are always the actor's own sales on that register. Every list
 * is top-N bounded and reads through the {@code (tenant_id, completed_at)} sale index.
 */
@Service
@Transactional(readOnly = true)
public class PosCatalogInsights {
    /** Most items one list returns. */
    static final int MAX_ITEMS = 20;
    /** Most items one details read accepts. */
    static final int MAX_DETAILS = 100;
    /** How many of the cashier's latest receipts the recent list looks through. */
    static final int RECENT_RECEIPTS = 50;
    /** The window of the frequent list, in days. */
    static final int FREQUENT_DAYS = 30;

    private final Store s;
    private final PosAccess access;
    private final PosPricing pricing;

    PosCatalogInsights(Store s, PosAccess access, PosPricing pricing) {
        this.s = s;
        this.access = access;
        this.pricing = pricing;
    }

    /** Sellable base quantity of one item's lots: released, unexpired, free of recall holds, less reservations. */
    private static String lotSellable(String item) {
        return "(SELECT COALESCE(SUM(b.quantity-b.reserved),0) FROM lots l JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND in_company(l.company_id) AND b.lot_id=l.id"
                + " WHERE l.tenant_id=i.tenant_id AND l.item_id=" + item
                + " AND l.warehouse_id=? AND l.status='RELEASED'"
                + " AND (l.expiry_date IS NULL OR l.expiry_date>=?) AND " + RecallHolds.free("l") + ")";
    }

    /**
     * V104: what checkout can sell of item {@code i} today: null for a type without stock (service, non-stock, digital,
     * made-to-order: nothing to count), the whole kits its components' sellable stock makes for a kit (0 without
     * components), else its own lots. Parameters: warehouse and date, twice.
     */
    static final String SELLABLE = "CASE WHEN NOT item_type_moves_stock(i.type) THEN NULL"
            + " WHEN i.type='KIT' THEN COALESCE((SELECT MIN(GREATEST(floor(" + lotSellable("k.component_item_id")
            + "/k.quantity),0)) FROM item_kit_components k WHERE k.tenant_id=i.tenant_id AND k.kit_item_id=i.id),0)"
            + " ELSE " + lotSellable("i.id") + " END";

    /** A column value, or null when it is null or blank ({@link Store#str} answers "" for null). */
    private static String opt(Map<String, Object> row, String key) {
        Object v = row.get(key);
        return v == null || v.toString().isBlank() ? null : v.toString();
    }

    /** The register's open business date (the price book and expiry use it), or today. */
    private LocalDate businessDate(Actor a, String registerId) {
        var open = s.list(
                "SELECT business_date FROM pos_sessions WHERE tenant_id=? AND register_id=? AND status='OPEN'",
                a.tenant(),
                registerId);
        return open.isEmpty()
                ? Store.today()
                : LocalDate.parse(String.valueOf(open.getFirst().get("business_date")));
    }

    /**
     * {@code recent}: what the actor sold last on this register (newest first, from their latest 50 completed
     * receipts); {@code frequent}: the register's items by number of receipts in the last 30 days (all cashiers). Only
     * entries still priced on the register today are returned, shaped like catalog rows so the till adds them as is.
     */
    public Map<String, Object> items(Actor a, String registerId, int limit) {
        a.allow(PosAccess.TILL);
        require(limit >= 1 && limit <= MAX_ITEMS, "Choose between 1 and " + MAX_ITEMS + " items");
        var register = access.sellingRegister(a, registerId, false);
        LocalDate date = businessDate(a, registerId);
        // Over-fetch a little: entries no longer priced or active drop out after pricing.
        int fetch = limit * 2;
        var recent = s.list("""
                SELECT l.kind,l.item_id,l.charge_code,l.unit,MAX(x.completed_at) AS last_sold
                FROM (SELECT id,completed_at FROM pos_sales
                      WHERE tenant_id=? AND register_id=? AND cashier_id=? AND status='COMPLETED'
                      ORDER BY completed_at DESC,id DESC LIMIT ?) x
                JOIN pos_sale_lines l ON l.tenant_id=? AND l.sale_id=x.id
                GROUP BY l.kind,l.item_id,l.charge_code,l.unit
                ORDER BY last_sold DESC,l.kind,COALESCE(l.item_id,l.charge_code),l.unit
                LIMIT ?""", a.tenant(), registerId, a.id(), RECENT_RECEIPTS, a.tenant(), fetch);
        var frequent = s.list("""
                SELECT l.kind,l.item_id,l.charge_code,l.unit,COUNT(DISTINCT x.id) AS receipts,SUM(l.quantity) AS quantity
                FROM pos_sales x JOIN pos_sale_lines l ON l.tenant_id=x.tenant_id AND l.sale_id=x.id
                WHERE x.tenant_id=? AND x.register_id=? AND x.status='COMPLETED'
                  AND x.completed_at >= now() - make_interval(days => ?)
                GROUP BY l.kind,l.item_id,l.charge_code,l.unit
                ORDER BY receipts DESC,quantity DESC,l.kind,COALESCE(l.item_id,l.charge_code),l.unit
                LIMIT ?""", a.tenant(), registerId, FREQUENT_DAYS, fetch);
        var out = new LinkedHashMap<String, Object>();
        String warehouse = str(register, "warehouse_id");
        out.put("recent", priced(a, registerId, warehouse, date, recent, limit));
        out.put("frequent", priced(a, registerId, warehouse, date, frequent, limit));
        out.put("frequent_days", FREQUENT_DAYS);
        out.put("business_date", date.toString());
        return out;
    }

    /**
     * Sold entries as catalog rows with today's price and sellable stock; unpriced or inactive ones, and (V104) items no
     * longer sold at the till, are skipped. V104 adds the item {@code type}; {@code available} is null for a type without
     * stock and whole kits for a kit.
     */
    private List<Map<String, Object>> priced(
            Actor a, String registerId, String warehouse, LocalDate date, List<Map<String, Object>> sold, int limit) {
        var ids = sold.stream()
                .map(r -> opt(r, "item_id"))
                .filter(id -> id != null)
                .distinct()
                .toArray(String[]::new);
        var names = new HashMap<String, Map<String, Object>>();
        for (var i : s.list(
                "SELECT id,name,sku,type FROM items WHERE tenant_id=? AND active AND sold_at_pos AND id = ANY(?)",
                a.tenant(),
                new SqlArrayValue("text", (Object[]) ids))) names.put(str(i, "id"), i);
        var stock = sellable(a, warehouse, date, ids);
        var rows = new ArrayList<Map<String, Object>>();
        for (var r : sold) {
            if (rows.size() >= limit) break;
            String item = opt(r, "item_id");
            if (item != null && !names.containsKey(item)) continue;
            var e = pricing.entry(a, registerId, item, opt(r, "unit"), opt(r, "charge_code"), date);
            if (e == null) continue;
            var row = new LinkedHashMap<String, Object>();
            row.put("kind", r.get("kind"));
            row.put("item_id", item);
            row.put("unit", r.get("unit"));
            row.put("charge_code", r.get("charge_code"));
            row.put("name", item != null ? names.get(item).get("name") : e.get("name"));
            row.put("sku", item != null ? names.get(item).get("sku") : null);
            row.put("unit_price", e.get("price"));
            row.put("open_price", Boolean.TRUE.equals(e.get("open_price")));
            row.put("min_price", e.get("min_price"));
            row.put("max_price", e.get("max_price"));
            if (item != null) {
                row.put("type", names.get(item).get("type"));
                row.put("available", stock.containsKey(item) ? stock.get(item) : BigDecimal.ZERO);
            }
            if (r.containsKey("last_sold")) row.put("last_sold", r.get("last_sold"));
            if (r.containsKey("receipts")) row.put("receipts", r.get("receipts"));
            rows.add(row);
        }
        return rows;
    }

    /** Sellable base quantity per item in the warehouse: what checkout's FEFO issue may take today. */
    private Map<String, Object> sellable(Actor a, String warehouse, LocalDate date, String[] ids) {
        var out = new HashMap<String, Object>();
        if (ids.length == 0) return out;
        for (var r : s.list(
                "SELECT i.id AS item_id," + SELLABLE
                        + " AS sellable FROM items i WHERE i.tenant_id=? AND i.id = ANY(?)",
                warehouse,
                date,
                warehouse,
                date,
                a.tenant(),
                new SqlArrayValue("text", (Object[]) ids))) out.put(str(r, "item_id"), r.get("sellable"));
        return out;
    }

    /**
     * Stock and browse attributes of up to 100 items on the register's warehouse: {@code sellable} (what checkout can
     * issue today), {@code expired} (left only in released lots past their expiry date, which checkout never sells),
     * {@code reorder_level}, the base {@code uom} and selling-unit {@code units} factors, {@code category} and
     * {@code subcategory} (a category with a parent is the subcategory of that parent), and the variant
     * {@code family} with its {@code variant} attributes. Unknown, inactive and other tenants' ids are left out. V104
     * adds the item {@code type}; {@code sellable} is null for a type without stock and whole kits for a kit.
     */
    public Map<String, Object> details(Actor a, String registerId, List<String> itemIds) {
        a.allow(PosAccess.TILL);
        var ids = new LinkedHashSet<String>();
        if (itemIds != null) for (var id : itemIds) if (id != null && !id.isBlank()) ids.add(id.strip());
        require(!ids.isEmpty(), "Choose at least one item");
        require(ids.size() <= MAX_DETAILS, "Ask for at most " + MAX_DETAILS + " items at a time");
        var register = access.sellingRegister(a, registerId, false);
        LocalDate date = businessDate(a, registerId);
        var array = ids.toArray(String[]::new);
        var rows = s.list(
                """
                SELECT i.id AS item_id,i.sku,i.type,i.uom,i.reorder_level,i.variant_key,i.variant_label,
                       CASE WHEN p.id IS NULL THEN c.name ELSE p.name END AS category,
                       CASE WHEN p.id IS NULL THEN NULL ELSE c.name END AS subcategory,
                       t.id AS family_id,t.name AS family,
                       """ + SELLABLE + """
                         AS sellable,
                       (SELECT COALESCE(SUM(b.quantity-b.reserved),0) FROM lots l
                          JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                        WHERE l.tenant_id=i.tenant_id AND in_company(l.company_id) AND l.item_id=i.id AND l.warehouse_id=? AND l.status='RELEASED'
                          AND l.expiry_date<?) AS expired
                FROM items i
                LEFT JOIN item_categories c ON c.tenant_id=i.tenant_id AND c.id=i.category_id
                LEFT JOIN item_categories p ON p.tenant_id=c.tenant_id AND p.id=c.parent_id
                LEFT JOIN item_templates t ON t.tenant_id=i.tenant_id AND t.id=i.template_id
                WHERE i.tenant_id=? AND i.active AND i.id = ANY(?)
                ORDER BY i.id""",
                str(register, "warehouse_id"),
                date,
                str(register, "warehouse_id"),
                date,
                str(register, "warehouse_id"),
                date,
                a.tenant(),
                new SqlArrayValue("text", (Object[]) array));
        var units = new HashMap<String, Map<String, Object>>();
        for (var u : s.list(
                "SELECT item_id,unit_code,factor FROM item_unit_conversions WHERE tenant_id=? AND sales AND item_id = ANY(?)"
                        + " ORDER BY item_id,factor,unit_code",
                a.tenant(),
                new SqlArrayValue("text", (Object[]) array)))
            units.computeIfAbsent(str(u, "item_id"), k -> new LinkedHashMap<>())
                    .put(str(u, "unit_code"), u.get("factor"));
        var items = new ArrayList<Map<String, Object>>();
        for (var r : rows) {
            var row = new LinkedHashMap<String, Object>(r);
            String key = opt(row, "variant_key");
            row.remove("variant_key");
            row.put("variant", key == null ? Map.of() : s.decode(key));
            row.put("units", units.getOrDefault(str(r, "item_id"), Map.of()));
            items.add(row);
        }
        return Map.of("items", items, "business_date", date.toString());
    }
}
