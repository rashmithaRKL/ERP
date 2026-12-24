package lk.dexlanka.erp.catalog;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Item master read model: the server-paged item list, item detail (units, conversions, barcodes, variants, stock,
 * where-used, movements), units, categories, variant families and barcode lookup. All signed-in roles may read.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class ItemQuery {
    static final Set<String> TYPES = Set.copyOf(ItemTypes.ALL);

    /**
     * V111 lifecycle details only the item's sourcing panel shows (why, by whom, the replacement); whole-row item reads
     * drop them and keep {@code lifecycle_status}.
     */
    static final List<String> LIFECYCLE_DETAIL =
            List.of("lifecycle_reason", "lifecycle_replacement_id", "lifecycle_changed_at", "lifecycle_changed_by");

    static List<Map<String, Object>> withoutLifecycleDetail(List<Map<String, Object>> rows) {
        for (var r : rows) LIFECYCLE_DETAIL.forEach(r::remove);
        return rows;
    }

    /** Stock figures per item: on hand, reserved, released-and-unreserved, value. */
    static final String STOCK = """
            LEFT JOIN LATERAL (
                SELECT COALESCE(SUM(b.quantity),0) AS on_hand,
                       COALESCE(SUM(b.reserved),0) AS reserved,
                       COALESCE(SUM(CASE WHEN l.status='RELEASED' THEN b.quantity-b.reserved ELSE 0 END),0) AS available,
                       COALESCE(SUM(b.value_amount),0) AS stock_value
                FROM lots l
                JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                WHERE l.tenant_id=i.tenant_id AND in_company(l.company_id) AND l.item_id=i.id) st ON true
            """;

    /**
     * V104: the top-level ancestor of the item's category (sub-categories are categories with a parent) as
     * {@code rc.top_category_id} and {@code rc.top_category}; the item alias is {@code i}.
     */
    public static final String CATEGORY_ROOT = """
            LEFT JOIN LATERAL (
                WITH RECURSIVE up AS (
                    SELECT x.id,x.name,x.parent_id,0 AS depth FROM item_categories x
                    WHERE x.tenant_id=i.tenant_id AND x.id=i.category_id
                    UNION ALL
                    SELECT p.id,p.name,p.parent_id,up.depth+1 FROM item_categories p
                    JOIN up ON p.tenant_id=i.tenant_id AND p.id=up.parent_id WHERE up.depth<20)
                SELECT up.id AS top_category_id,up.name AS top_category FROM up ORDER BY up.depth DESC LIMIT 1) rc ON true
            """;

    /** MB-6g: the version of the item's photo (null without one); the alias of the item is {@code i}. */
    public static final String IMAGE_VERSION = """
            (SELECT x.version FROM item_images x WHERE x.tenant_id=i.tenant_id AND x.item_id=i.id AND x.image IS NOT NULL)""";

    private static final String COLUMNS = """
            i.id,i.sku,i.name,i.description,i.type,i.uom,i.standard_cost,i.reorder_level,i.reorder_qty,
            i.lead_time_days,i.active,i.category_id,i.template_id,i.variant_label,i.created_at,i.updated_at,
            u.name AS unit_name,u.decimals AS unit_decimals,c.name AS category,t.code AS template_code,
            t.name AS template_name,st.on_hand,st.reserved,st.available,st.stock_value,
            (SELECT COUNT(*) FROM item_barcodes x WHERE x.tenant_id=i.tenant_id AND x.item_id=i.id) AS barcodes,
            (SELECT x.barcode FROM item_barcodes x WHERE x.tenant_id=i.tenant_id AND x.item_id=i.id
                AND (x.unit_code IS NULL OR x.unit_code=i.uom) ORDER BY x.created_at,x.barcode LIMIT 1) AS label_barcode,
            (SELECT COUNT(*) FROM item_unit_conversions x WHERE x.tenant_id=i.tenant_id AND x.item_id=i.id) AS conversions,
            i.brand,i.primary_supplier_id,sp.name AS primary_supplier,i.supplier_sku,i.storage_condition,i.reorder_point,
            i.sold_at_pos,i.purchasable,item_type_is_stocked(i.type) AS stocked,
            i.serial_tracked,i.serial_format,i.warranty_months,i.warranty_type,
            CASE WHEN c.parent_id IS NOT NULL THEN c.id END AS subcategory_id,
            CASE WHEN c.parent_id IS NOT NULL THEN c.name END AS subcategory,rc.top_category_id,rc.top_category,
            (SELECT COUNT(*) FROM item_kit_components x WHERE x.tenant_id=i.tenant_id AND x.kit_item_id=i.id) AS kit_components,
            """ + IMAGE_VERSION + """
             AS image_version
            """;

    private static final String JOINS = """
            JOIN units u ON u.tenant_id=i.tenant_id AND u.code=i.uom
            LEFT JOIN item_categories c ON c.tenant_id=i.tenant_id AND c.id=i.category_id
            LEFT JOIN item_templates t ON t.tenant_id=i.tenant_id AND t.id=i.template_id
            LEFT JOIN partners sp ON sp.tenant_id=i.tenant_id AND sp.id=i.primary_supplier_id
            """ + CATEGORY_ROOT;

    private final Store s;
    private final UnitService units;
    private final ItemService items;
    private final VariantService variants;
    private final ScaleLabels scaleLabels;
    private final Entitlements entitlements;

    ItemQuery(
            Store s,
            UnitService units,
            ItemService items,
            VariantService variants,
            ScaleLabels scaleLabels,
            Entitlements entitlements) {
        this.s = s;
        this.units = units;
        this.items = items;
        this.variants = variants;
        this.scaleLabels = scaleLabels;
        this.entitlements = entitlements;
    }

    /** The stock figures of an item row. */
    static final List<String> STOCK_FIELDS = List.of("on_hand", "reserved", "available", "stock_value");

    /**
     * Security review 22 December 2026 (L4): the item master is part of the base, but stock is the Inventory section's.
     * Without it the item routes answer the stock figures as null and the stock, movement and kit-availability lists
     * empty, so a workspace without Inventory sees no on-hand quantities or stock value.
     */
    private boolean stock(Actor a) {
        return entitlements.of(a.tenant()).includes("INVENTORY");
    }

    private static <T extends Map<String, Object>> T withoutStock(T row) {
        for (var field : STOCK_FIELDS) if (row.containsKey(field)) row.put(field, null);
        return row;
    }

    // ------------------------------------------------------------------ item list

    /**
     * One page of items ordered by SKU (keyset cursor {@code after} = last item id of the previous page). Filters:
     * free text over SKU/name/description plus exact barcode, type, category (including sub-categories; {@code none} =
     * uncategorized), active state ({@code true}/{@code false}, omitted = all) and V104 brand (case-insensitive; {@code
     * none} = without a brand). {@code brands} lists the workspace's brands with their item counts. {@code barcode}:
     * {@code none} = items without any barcode (labels still to generate), {@code any} = with one. Each row carries
     * {@code label_barcode}, its first base-unit barcode, for label printing.
     */
    public Map<String, Object> page(
            Actor a,
            String q,
            String type,
            String category,
            String active,
            String brand,
            String barcode,
            int limit,
            String after) {
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        if (type != null && !type.isBlank() && !TYPES.contains(type))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown item type filter");
        if (active != null && !active.isBlank() && !Set.of("true", "false").contains(active))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use active=true or active=false");
        if (barcode != null && !barcode.isBlank() && !Set.of("none", "any").contains(barcode))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use barcode=none or barcode=any");
        var where = new StringBuilder("i.tenant_id=?");
        var args = new ArrayList<Object>(List.of(a.tenant()));
        if (q != null && !q.isBlank()) {
            String pattern =
                    "%" + q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            where.append(" AND (i.sku ILIKE ? OR i.name ILIKE ? OR i.description ILIKE ? OR EXISTS (SELECT 1 FROM"
                    + " item_barcodes x WHERE x.tenant_id=i.tenant_id AND x.item_id=i.id AND x.barcode=?))");
            args.addAll(List.of(pattern, pattern, pattern, q.trim()));
        }
        if (type != null && !type.isBlank()) {
            where.append(" AND i.type=?");
            args.add(type);
        }
        if ("none".equals(category)) where.append(" AND i.category_id IS NULL");
        else if (category != null && !category.isBlank()) {
            where.append("""
                     AND i.category_id IN (
                        WITH RECURSIVE tree AS (
                            SELECT id FROM item_categories WHERE tenant_id=? AND id=?
                            UNION
                            SELECT c.id FROM item_categories c JOIN tree ON c.parent_id=tree.id WHERE c.tenant_id=?)
                        SELECT id FROM tree)""");
            args.addAll(List.of(a.tenant(), category, a.tenant()));
        }
        if (active != null && !active.isBlank()) {
            where.append(" AND i.active=?");
            args.add(Boolean.parseBoolean(active));
        }
        if ("none".equals(brand)) where.append(" AND i.brand IS NULL");
        else if (brand != null && !brand.isBlank()) {
            where.append(" AND lower(i.brand)=lower(?)");
            args.add(brand.trim());
        }
        if (barcode != null && !barcode.isBlank())
            where.append(" AND " + ("none".equals(barcode) ? "NOT " : "")
                    + "EXISTS (SELECT 1 FROM item_barcodes x WHERE x.tenant_id=i.tenant_id AND x.item_id=i.id)");
        long total = s.db().queryForObject("SELECT COUNT(*) FROM items i WHERE " + where, Long.class, args.toArray());
        var pageArgs = new ArrayList<>(args);
        String cursor = "";
        if (after != null && !after.isBlank()) {
            cursor = " AND (i.sku,i.id) > (SELECT k.sku,k.id FROM items k WHERE k.tenant_id=? AND k.id=?)";
            pageArgs.addAll(List.of(a.tenant(), after));
        }
        pageArgs.add(limit + 1);
        var rows = s.list(
                "SELECT " + COLUMNS + " FROM items i " + JOINS + STOCK + " WHERE " + where + cursor
                        + " ORDER BY i.sku,i.id LIMIT ?",
                pageArgs.toArray());
        boolean more = rows.size() > limit;
        var page = more ? rows.subList(0, limit) : rows;
        if (!stock(a)) page.forEach(ItemQuery::withoutStock);
        var facets = new LinkedHashMap<String, Object>();
        long activeCount = 0;
        long inactiveCount = 0;
        for (var t : ItemTypes.ALL) facets.put(t, 0L);
        for (var r : s.list(
                "SELECT type,active,COUNT(*) AS n FROM items WHERE tenant_id=? GROUP BY type,active", a.tenant())) {
            long n = ((Number) r.get("n")).longValue();
            facets.merge(str(r, "type"), n, (x, y) -> (Long) x + (Long) y);
            if (Boolean.TRUE.equals(r.get("active"))) activeCount += n;
            else inactiveCount += n;
        }
        facets.put("active", activeCount);
        facets.put("inactive", inactiveCount);
        var result = new LinkedHashMap<String, Object>();
        result.put("items", page);
        result.put("total", total);
        result.put("next", more ? page.getLast().get("id") : "");
        result.put("facets", facets);
        result.put(
                "brands",
                s.list(
                        "SELECT brand,COUNT(*) AS items FROM items WHERE tenant_id=? AND brand IS NOT NULL GROUP BY brand ORDER BY lower(brand),brand LIMIT 200",
                        a.tenant()));
        return result;
    }

    // ------------------------------------------------------------------ item detail

    public Map<String, Object> detail(Actor a, String id) {
        var t = a.tenant();
        var item = s.one(
                "SELECT " + COLUMNS + ",u.kind AS unit_kind FROM items i " + JOINS + STOCK
                        + " WHERE i.tenant_id=? AND i.id=?",
                t,
                id);
        boolean moved = items.moved(a, id);
        boolean referenced = moved || items.referenced(a, id);
        var usage = new LinkedHashMap<String, Object>();
        usage.put("movements", moved);
        usage.put("referenced", referenced);
        String typeLock = items.typeLock(a, item);
        usage.put("skuLocked", referenced);
        usage.put("unitLocked", referenced || items.kitLinks(a, id) != null);
        usage.put("typeLocked", typeLock != null);
        usage.put("typeLockReason", typeLock);

        var result = new LinkedHashMap<String, Object>();
        result.put("item", item);
        result.put("usage", usage);
        result.put("categoryPath", categoryPath(a, (String) item.get("category_id")));
        var kit = kitComponents(a, id);
        result.put("kit", kit);
        result.put("kitAvailable", ItemTypes.kit(item.get("type")) ? kitAvailable(kit) : null);
        result.put("kitOf", s.list("""
                SELECT k.id,k.sku,k.name,k.active,c.quantity FROM item_kit_components c
                JOIN items k ON k.tenant_id=c.tenant_id AND k.id=c.kit_item_id
                WHERE c.tenant_id=? AND c.component_item_id=? ORDER BY k.sku LIMIT 50""", t, id));
        result.put("units", units.itemUnits(a, item));
        result.put("conversions", s.list("""
                SELECT c.id,c.unit_code,c.factor,c.purchase,c.sales,c.created_at,c.updated_at,u.name AS unit_name,
                       u.kind AS unit_kind,u.decimals AS unit_decimals,u.active AS unit_active
                FROM item_unit_conversions c
                JOIN units u ON u.tenant_id=c.tenant_id AND u.code=c.unit_code
                WHERE c.tenant_id=? AND c.item_id=?
                ORDER BY c.factor,c.unit_code""", t, id));
        result.put("barcodes", barcodes(a, id, str(item, "uom")));
        result.put("scaleLabel", scaleLabels.setting(a, id));
        result.put("variants", family(a, item));
        result.put("stock", stock(a, id));
        result.put("whereUsed", s.list("""
                SELECT b.id AS bom_id,b.revision,b.status,b.output_qty,l.quantity,p.id AS product_id,p.sku AS product_sku,
                       p.name AS product,p.uom AS product_uom,p.active AS product_active
                FROM bom_lines l
                JOIN boms b ON b.tenant_id=l.tenant_id AND b.id=l.bom_id
                JOIN items p ON p.tenant_id=b.tenant_id AND p.id=b.product_id
                WHERE l.tenant_id=? AND l.item_id=?
                ORDER BY p.sku,b.revision DESC
                LIMIT 100""", t, id));
        result.put("producedBy", s.list("""
                SELECT b.id AS bom_id,b.revision,b.status,b.output_qty,b.yield_factor,b.created_at,
                       (SELECT COUNT(*) FROM bom_lines l WHERE l.tenant_id=b.tenant_id AND l.bom_id=b.id) AS components
                FROM boms b
                WHERE b.tenant_id=? AND b.product_id=?
                ORDER BY b.created_at DESC
                LIMIT 50""", t, id));
        result.put("movements", movements(a, id, 15, null).get("items"));
        result.put("activity", s.list("""
                SELECT id,actor,action,reference,detail,created_at FROM audit_events
                WHERE tenant_id=? AND in_company(audit_events.company_id) AND reference=? AND (action LIKE 'ITEM%')
                ORDER BY created_at DESC,id DESC
                LIMIT 25""", t, item.get("sku")));
        if (!stock(a)) {
            withoutStock(item);
            result.put("stock", List.of());
            result.put("movements", List.of());
            result.put("kitAvailable", null);
            kit.forEach(c -> c.put("available", null));
            if (result.get("variants") instanceof Map<?, ?> family
                    && family.get("items") instanceof List<?> variantItems)
                for (var v : variantItems) {
                    @SuppressWarnings("unchecked")
                    var row = (Map<String, Object>) v;
                    withoutStock(row);
                }
        }
        return result;
    }

    /** Ledger movements of the item, newest first (keyset cursor {@code before} = last ledger id of the page). */
    public Map<String, Object> movements(Actor a, String id, int limit, String before) {
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        s.one("SELECT id FROM items WHERE tenant_id=? AND id=?", a.tenant(), id);
        var rows = s.list("""
                SELECT e.id,e.delta,e.uom,e.value_delta,e.unit_cost,e.reference,e.reason,e.actor,e.created_at,
                       l.number AS lot,l.status AS lot_status,w.name AS warehouse
                FROM stock_ledger e
                JOIN lots l ON l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.id=e.lot_id
                JOIN warehouses w ON w.tenant_id=e.tenant_id AND w.id=e.warehouse_id
                WHERE e.tenant_id=? AND in_company(e.company_id) AND e.item_id=?
                  AND (?::text IS NULL OR (e.created_at,e.id) <
                       (SELECT c.created_at,c.id FROM stock_ledger c WHERE c.tenant_id=e.tenant_id AND in_company(c.company_id) AND c.id=?))
                ORDER BY e.created_at DESC,e.id DESC
                LIMIT ?""", a.tenant(), id, before, before, limit + 1);
        boolean more = rows.size() > limit;
        var page = more ? rows.subList(0, limit) : rows;
        if (!stock(a)) page.forEach(ItemQuery::withoutStock);
        return Map.of("items", page, "next", more ? page.getLast().get("id") : "");
    }

    /** Units a quantity of the item can be entered in, with factors to the base unit. */
    public Map<String, Object> itemUnits(Actor a, String id) {
        var item = s.one(
                "SELECT i.id,i.sku,i.uom,u.decimals,u.name AS unit_name FROM items i JOIN units u ON u.tenant_id=i.tenant_id AND u.code=i.uom WHERE i.tenant_id=? AND i.id=?",
                a.tenant(),
                id);
        return Map.of(
                "itemId",
                id,
                "baseUnit",
                item.get("uom"),
                "baseDecimals",
                item.get("decimals"),
                "units",
                units.itemUnits(a, item));
    }

    private Map<String, Object> stock(Actor a, String id) {
        var t = a.tenant();
        var result = new LinkedHashMap<String, Object>();
        result.put("warehouses", s.list("""
                SELECT w.id,w.name AS warehouse,w.kind,
                       SUM(b.quantity) AS on_hand,SUM(b.reserved) AS reserved,
                       SUM(CASE WHEN l.status='RELEASED' THEN b.quantity-b.reserved ELSE 0 END) AS available,
                       SUM(CASE WHEN l.status='QUARANTINE' THEN b.quantity ELSE 0 END) AS quarantine,
                       SUM(b.value_amount) AS stock_value
                FROM lots l
                JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=?
                GROUP BY w.id,w.name,w.kind
                HAVING SUM(b.quantity)<>0 OR SUM(b.reserved)<>0
                ORDER BY w.name""", t, id));
        result.put("lots", s.list("""
                SELECT l.id,l.number,l.status,l.source_type,l.unit_cost,l.created_at,w.name AS warehouse,
                       b.quantity,b.reserved,b.value_amount
                FROM lots l
                JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=? AND b.quantity>0
                ORDER BY l.created_at,l.id
                LIMIT 100""", t, id));
        return result;
    }

    private List<Map<String, Object>> barcodes(Actor a, String id, String baseUnit) {
        var rows = s.list("""
                SELECT b.id,b.barcode,b.unit_code,b.created_at,u.name AS unit_name
                FROM item_barcodes b
                LEFT JOIN units u ON u.tenant_id=b.tenant_id AND u.code=b.unit_code
                WHERE b.tenant_id=? AND b.item_id=?
                ORDER BY b.created_at,b.barcode""", a.tenant(), id);
        for (var r : rows) {
            String unit = r.get("unit_code") == null ? baseUnit : str(r, "unit_code");
            r.put("base_quantity", scanQuantity(a, id, unit));
        }
        return rows;
    }

    /** Base units represented by one scan in {@code unit}, or null when the conversion was removed. */
    private Object scanQuantity(Actor a, String itemId, String unit) {
        try {
            return units.factor(a, itemId, unit);
        } catch (ResponseStatusException e) {
            return null;
        }
    }

    private Map<String, Object> family(Actor a, Map<String, Object> item) {
        if (item.get("template_id") == null) return null;
        var template = variants.template(a, str(item, "template_id"));
        var result = new LinkedHashMap<String, Object>();
        result.put("templateId", template.get("id"));
        result.put("code", template.get("code"));
        result.put("name", template.get("name"));
        result.put("attributes", variants.attributes(str(template, "attributes_json")));
        result.put("items", variantRows(a, str(template, "id")));
        return result;
    }

    private List<Map<String, Object>> variantRows(Actor a, String templateId) {
        var rows = s.list(
                "SELECT i.id,i.sku,i.name,i.active,i.standard_cost,i.uom,i.variant_key,i.variant_label,st.on_hand,st.available,st.stock_value FROM items i "
                        + STOCK
                        + " WHERE i.tenant_id=? AND i.template_id=? ORDER BY i.sku",
                a.tenant(),
                templateId);
        for (var r : rows) r.put("values", variants.values(str(r, "variant_key")));
        return rows;
    }

    private List<Map<String, Object>> categoryPath(Actor a, String categoryId) {
        var path = new ArrayList<Map<String, Object>>();
        String cursor = categoryId;
        for (int depth = 0; cursor != null && depth < 50; depth++) {
            var rows = s.list(
                    "SELECT id,name,parent_id,active FROM item_categories WHERE tenant_id=? AND id=?",
                    a.tenant(),
                    cursor);
            if (rows.isEmpty()) break;
            path.addFirst(rows.getFirst());
            cursor = (String) rows.getFirst().get("parent_id");
        }
        return path;
    }

    // ------------------------------------------------------------------ barcode lookup

    /** The item and quantity one scan of {@code code} represents (404 when no item of the tenant has it). */
    public Map<String, Object> barcode(Actor a, String code) {
        String barcode = code == null ? "" : code.trim();
        var rows = s.list(
                "SELECT unit_code,item_id FROM item_barcodes WHERE tenant_id=? AND barcode=?", a.tenant(), barcode);
        var weighed = rows.isEmpty() ? scaleLabels.resolve(a, barcode) : null;
        if (rows.isEmpty() && weighed == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No item has barcode " + code);
        }
        String itemId = weighed == null ? str(rows.getFirst(), "item_id") : weighed.itemId();
        String scanUnit = weighed == null ? (String) rows.getFirst().get("unit_code") : weighed.unit();
        var item = s.one(
                "SELECT " + COLUMNS + " FROM items i " + JOINS + STOCK + " WHERE i.tenant_id=? AND i.id=?",
                a.tenant(),
                itemId);
        String unit = scanUnit == null ? str(item, "uom") : scanUnit;
        var result = new LinkedHashMap<String, Object>();
        result.put("barcode", barcode);
        result.put("unit", unit);
        result.put("baseQuantity", weighed == null ? scanQuantity(a, itemId, unit) : weighed.quantity());
        result.put("baseUnit", item.get("uom"));
        result.put("item", stock(a) ? item : withoutStock(item));
        if (weighed != null) {
            result.put("quantity", weighed.quantity());
            result.put("barcodeType", "SCALE_WEIGHT");
        }
        return result;
    }

    // ------------------------------------------------------------------ units, categories, families

    public Map<String, Object> units(Actor a) {
        return Map.of("items", s.list("""
                SELECT u.code,u.name,u.kind,u.decimals,u.ratio,u.system,u.active,
                       (SELECT COUNT(*) FROM items i WHERE i.tenant_id=u.tenant_id AND i.uom=u.code) AS base_items,
                       (SELECT COUNT(*) FROM item_unit_conversions c
                        WHERE c.tenant_id=u.tenant_id AND c.unit_code=u.code) AS conversions
                FROM units u
                WHERE u.tenant_id=?
                ORDER BY CASE u.kind WHEN 'COUNT' THEN 0 WHEN 'MASS' THEN 1 WHEN 'VOLUME' THEN 2 WHEN 'LENGTH' THEN 3
                         WHEN 'AREA' THEN 4 ELSE 5 END,u.ratio NULLS LAST,u.code
                LIMIT 500""", a.tenant()));
    }

    /** Categories in tree order with depth, full path and item counts (direct and including sub-categories). */
    public Map<String, Object> categories(Actor a) {
        return Map.of("items", s.list("""
                WITH RECURSIVE tree AS (
                    SELECT c.id,c.tenant_id,c.name,c.description,c.parent_id,c.active,c.created_at,0 AS depth,
                           c.name::text AS path,ARRAY[lower(c.name)] AS sort_path,ARRAY[c.id] AS trail
                    FROM item_categories c
                    WHERE c.tenant_id=? AND c.parent_id IS NULL
                    UNION ALL
                    SELECT c.id,c.tenant_id,c.name,c.description,c.parent_id,c.active,c.created_at,t.depth+1,
                           t.path || ' / ' || c.name,t.sort_path || lower(c.name),t.trail || c.id
                    FROM item_categories c
                    JOIN tree t ON t.tenant_id=c.tenant_id AND c.parent_id=t.id
                    WHERE NOT c.id = ANY(t.trail))
                SELECT t.id,t.name,t.description,t.parent_id,t.active,t.created_at,t.depth,t.path,
                       p.name AS parent,
                       (SELECT COUNT(*) FROM items i WHERE i.tenant_id=t.tenant_id AND i.category_id=t.id) AS items,
                       (SELECT COUNT(*) FROM items i WHERE i.tenant_id=t.tenant_id AND i.category_id IN
                            (SELECT d.id FROM tree d WHERE t.id = ANY(d.trail))) AS total_items
                FROM tree t
                LEFT JOIN item_categories p ON p.tenant_id=t.tenant_id AND p.id=t.parent_id
                ORDER BY t.sort_path
                LIMIT 500""", a.tenant()));
    }

    public Map<String, Object> templates(Actor a) {
        var rows = s.list("""
                SELECT t.id,t.code,t.name,t.description,t.type,t.uom,t.category_id,t.created_at,t.updated_at,
                       t.attributes::text AS attributes_json,c.name AS category,
                       (SELECT COUNT(*) FROM items i WHERE i.tenant_id=t.tenant_id AND i.template_id=t.id) AS variants,
                       (SELECT COUNT(*) FROM items i WHERE i.tenant_id=t.tenant_id AND i.template_id=t.id
                          AND i.active) AS active_variants
                FROM item_templates t
                LEFT JOIN item_categories c ON c.tenant_id=t.tenant_id AND c.id=t.category_id
                WHERE t.tenant_id=?
                ORDER BY t.code
                LIMIT 250""", a.tenant());
        for (var r : rows) r.put("attributes", variants.attributes(Objects.toString(r.remove("attributes_json"))));
        return Map.of("items", rows);
    }

    public Map<String, Object> template(Actor a, String id) {
        var template = s.one("""
                SELECT t.id,t.code,t.name,t.description,t.type,t.uom,t.category_id,t.created_at,t.updated_at,
                       t.attributes::text AS attributes_json,c.name AS category,u.name AS unit_name
                FROM item_templates t
                JOIN units u ON u.tenant_id=t.tenant_id AND u.code=t.uom
                LEFT JOIN item_categories c ON c.tenant_id=t.tenant_id AND c.id=t.category_id
                WHERE t.tenant_id=? AND t.id=?""", a.tenant(), id);
        template.put("attributes", variants.attributes(Objects.toString(template.remove("attributes_json"))));
        return Map.of("template", template, "variants", variantRows(a, id));
    }

    // ------------------------------------------------------------------ V104 kits

    /** A kit's components in order, with each component's released, unreserved stock ({@code available}). */
    List<Map<String, Object>> kitComponents(Actor a, String kitId) {
        return s.list("""
                SELECT c.component_item_id,i.sku,i.name,i.type,i.uom,i.active,c.quantity,c.position,st.available
                FROM item_kit_components c JOIN items i ON i.tenant_id=c.tenant_id AND i.id=c.component_item_id
                """ + STOCK + """
                WHERE c.tenant_id=? AND c.kit_item_id=? ORDER BY c.position""", a.tenant(), kitId);
    }

    /** Whole kits the components' available stock (all warehouses) can make; null without components. */
    static BigDecimal kitAvailable(List<Map<String, Object>> components) {
        BigDecimal kits = null;
        for (var c : components) {
            BigDecimal can = Store.dec(c.get("available"))
                    .divide(Store.dec(c.get("quantity")), 0, java.math.RoundingMode.FLOOR)
                    .max(BigDecimal.ZERO);
            kits = kits == null ? can : kits.min(can);
        }
        return kits;
    }
}
