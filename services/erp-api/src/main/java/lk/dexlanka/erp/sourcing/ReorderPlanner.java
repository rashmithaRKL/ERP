package lk.dexlanka.erp.sourcing;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V111 reorder suggestions. Each planning row is an item in a warehouse (its {@code item_stock_levels} row) or, for an
 * item without warehouse levels, the item across all warehouses (the V4/V104 item fields). Stock counts released and
 * quarantined lots; {@code available = on_hand - reserved}. Purchase orders carry no warehouse, so an item's open
 * purchase quantity is shared over its rows in warehouse-code order, each row taking up to {@code target - available}:
 * approved/partial lines first ({@code on_order}), then draft/submitted lines ({@code pending}). A row is suggested when
 * {@code position = available + on_order + pending} is at or below its reorder point; the quantity brings it to the
 * maximum (else the reorder quantity, at least the shortfall), at least the supplier's minimum order, in whole supplier
 * packs. The supplier is the item's preferred link, else its next link with an active supplier, else its V104 primary
 * supplier, else none. Rows of inactive warehouses are not planned. A link whose purchase unit has lost its conversion
 * keeps its supplier but none of its unit, pack, minimum or agreed price, and the line says so in {@code link_warning}.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class ReorderPlanner {
    private static final String ITEM_COLUMNS = """
            i.sku,i.name,i.uom,u.decimals,i.type,i.active,i.purchasable,i.lifecycle_status,i.standard_cost,
            i.lead_time_days,i.primary_supplier_id,pp.name AS primary_supplier,pp.active AS primary_supplier_active
            """;
    private static final String ITEM_JOINS = """
            JOIN units u ON u.tenant_id=i.tenant_id AND u.code=i.uom
            LEFT JOIN partners pp ON pp.tenant_id=i.tenant_id AND pp.id=i.primary_supplier_id
            """;
    private static final String LEVEL_ROWS = "SELECT l.item_id,l.warehouse_id,w.code AS warehouse_code,"
            + "w.name AS warehouse,l.min_qty,l.reorder_point,l.max_qty,l.reorder_qty,"
            + "COALESCE(st.on_hand,0) AS on_hand,COALESCE(st.reserved,0) AS reserved," + ITEM_COLUMNS + """
            FROM item_stock_levels l
            JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id
            JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
            """ + ITEM_JOINS
            + """
            LEFT JOIN LATERAL (
                SELECT SUM(b.quantity) AS on_hand,SUM(b.reserved) AS reserved
                FROM lots lt JOIN stock_balances b ON b.tenant_id=lt.tenant_id AND in_company(b.company_id) AND b.lot_id=lt.id
                WHERE lt.tenant_id=l.tenant_id AND in_company(lt.company_id) AND lt.item_id=l.item_id AND lt.warehouse_id=l.warehouse_id
                  AND lt.status IN ('RELEASED','QUARANTINE')) st ON true
            WHERE l.tenant_id=? AND w.active
            ORDER BY l.item_id,w.code,l.id""";
    private static final String ITEM_ROWS = "SELECT i.id AS item_id,NULL::text AS warehouse_id,"
            + "NULL::text AS warehouse_code,NULL::text AS warehouse,i.reorder_level AS min_qty,"
            + "COALESCE(i.reorder_point,i.reorder_level) AS reorder_point,NULL::numeric AS max_qty,"
            + "CASE WHEN i.reorder_qty>0 THEN i.reorder_qty END AS reorder_qty,"
            + "COALESCE(st.on_hand,0) AS on_hand,COALESCE(st.reserved,0) AS reserved," + ITEM_COLUMNS
            + "FROM items i " + ITEM_JOINS + """
            LEFT JOIN LATERAL (
                SELECT SUM(b.quantity) AS on_hand,SUM(b.reserved) AS reserved
                FROM lots lt JOIN stock_balances b ON b.tenant_id=lt.tenant_id AND in_company(b.company_id) AND b.lot_id=lt.id
                WHERE lt.tenant_id=i.tenant_id AND in_company(lt.company_id) AND lt.item_id=i.id AND lt.status IN ('RELEASED','QUARANTINE')) st ON true
            WHERE i.tenant_id=? AND item_type_is_stocked(i.type)
              AND (COALESCE(i.reorder_point,0)>0 OR i.reorder_level>0)
              AND NOT EXISTS (SELECT 1 FROM item_stock_levels x WHERE x.tenant_id=i.tenant_id AND x.item_id=i.id)
            ORDER BY i.id""";
    private static final String SUPPLY = """
            SELECT l.item_id,
                   COALESCE(SUM(l.base_quantity-l.received) FILTER (WHERE po.status IN ('APPROVED','PARTIAL')),0) AS on_order,
                   COALESCE(SUM(l.base_quantity-l.received) FILTER (WHERE po.status IN ('DRAFT','SUBMITTED')),0) AS pending
            FROM purchase_order_lines l
            JOIN purchase_orders po ON po.tenant_id=l.tenant_id AND in_company(po.company_id) AND po.id=l.purchase_order_id
            WHERE l.tenant_id=? AND in_company(l.company_id) AND po.status IN ('DRAFT','SUBMITTED','APPROVED','PARTIAL')
            GROUP BY l.item_id""";
    private static final String LINKS = """
            SELECT s.id,s.item_id,s.supplier_id,p.name AS supplier,s.preferred,s.supplier_item_code,
                   s.purchase_unit,CASE WHEN s.purchase_unit=i.uom THEN 1 ELSE c.factor END AS purchase_factor,
                   s.pack_size,s.min_order_qty,s.agreed_price,s.currency,s.lead_time_days
            FROM item_suppliers s
            JOIN partners p ON p.tenant_id=s.tenant_id AND p.id=s.supplier_id
            JOIN items i ON i.tenant_id=s.tenant_id AND i.id=s.item_id
            LEFT JOIN item_unit_conversions c
              ON c.tenant_id=s.tenant_id AND c.item_id=s.item_id AND c.unit_code=s.purchase_unit
            WHERE s.tenant_id=? AND p.active
            ORDER BY s.item_id,s.preferred DESC,s.created_at,s.id""";
    static final int DEFAULT_LIMIT = 500;
    static final int MAX_LIMIT = 2000;
    private static final String LAST_PRICES = """
            SELECT DISTINCT ON (l.item_id,po.supplier_id) l.item_id,po.supplier_id,l.base_unit_cost
            FROM purchase_order_lines l
            JOIN purchase_orders po ON po.tenant_id=l.tenant_id AND in_company(po.company_id) AND po.id=l.purchase_order_id
            WHERE l.tenant_id=? AND in_company(l.company_id) AND po.supplier_id IS NOT NULL AND po.status NOT IN ('DRAFT','CANCELLED')
              AND l.item_id=ANY(string_to_array(?,','))
            ORDER BY l.item_id,po.supplier_id,po.created_at DESC,po.id DESC,l.line_no""";

    private final Store s;
    private final SourcingRules rules;

    ReorderPlanner(Store s, SourcingRules rules) {
        this.s = s;
        this.rules = rules;
    }

    /** {@link #plan(String, String, String, boolean, int)} with the default line cap. */
    public Map<String, Object> plan(String tenant, String warehouseId, String supplierId, boolean includePhaseOut) {
        return plan(tenant, warehouseId, supplierId, includePhaseOut, DEFAULT_LIMIT);
    }

    /**
     * {@code GET /api/purchases/reorder-suggestions} for the tenant (role checks are the caller's): at most {@code limit}
     * lines in answer order (supplier, then SKU and warehouse), {@code truncated} when more were due.
     */
    public Map<String, Object> plan(
            String tenant, String warehouseId, String supplierId, boolean includePhaseOut, int limit) {
        String currency = rules.currency(tenant);
        var today = Store.today();
        var supply = new HashMap<String, BigDecimal[]>();
        for (var r : s.list(SUPPLY, tenant))
            supply.put(str(r, "item_id"), new BigDecimal[] {dec(r.get("on_order")), dec(r.get("pending"))});
        // The first link with an active supplier: the preferred one, else the oldest other.
        var chosenLinks = new HashMap<String, Map<String, Object>>();
        for (var r : s.list(LINKS, tenant)) chosenLinks.putIfAbsent(str(r, "item_id"), r);

        var byItem = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (var r : s.list(LEVEL_ROWS, tenant))
            byItem.computeIfAbsent(str(r, "item_id"), k -> new ArrayList<>()).add(r);
        for (var r : s.list(ITEM_ROWS, tenant))
            byItem.computeIfAbsent(str(r, "item_id"), k -> new ArrayList<>()).add(r);

        var candidates = new ArrayList<Map<String, Object>>();
        for (var entry : byItem.entrySet()) {
            var open = supply.getOrDefault(entry.getKey(), new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
            BigDecimal onOrderLeft = open[0];
            BigDecimal pendingLeft = open[1];
            for (var r : entry.getValue()) {
                BigDecimal min = dec(r.get("min_qty"));
                BigDecimal point = dec(r.get("reorder_point"));
                BigDecimal max = r.get("max_qty") == null ? null : dec(r.get("max_qty"));
                BigDecimal reorderQty = r.get("reorder_qty") == null ? null : dec(r.get("reorder_qty"));
                BigDecimal onHand = dec(r.get("on_hand"));
                BigDecimal reserved = dec(r.get("reserved"));
                BigDecimal available = onHand.subtract(reserved);
                BigDecimal target = max != null ? max : point.add(reorderQty == null ? BigDecimal.ZERO : reorderQty);
                BigDecimal need = target.subtract(available).max(BigDecimal.ZERO);
                BigDecimal onOrder = onOrderLeft.min(need);
                onOrderLeft = onOrderLeft.subtract(onOrder);
                need = need.subtract(onOrder);
                BigDecimal pending = pendingLeft.min(need);
                pendingLeft = pendingLeft.subtract(pending);
                BigDecimal position = available.add(onOrder).add(pending);
                if (position.compareTo(point) > 0) continue;
                BigDecimal shortfall = point.subtract(position).max(BigDecimal.ZERO);
                BigDecimal raw = max != null
                        ? max.subtract(position)
                        : (reorderQty == null ? shortfall : reorderQty.max(shortfall));
                if (raw.signum() <= 0) continue;
                var line = new LinkedHashMap<String, Object>();
                line.put("key", entry.getKey() + ":" + (r.get("warehouse_id") == null ? "*" : r.get("warehouse_id")));
                line.put("item_id", entry.getKey());
                line.put("sku", r.get("sku"));
                line.put("name", r.get("name"));
                line.put("uom", r.get("uom"));
                line.put("lifecycle_status", r.get("lifecycle_status"));
                line.put("scope", r.get("warehouse_id") == null ? "ITEM" : "WAREHOUSE");
                line.put("warehouse_id", r.get("warehouse_id"));
                line.put("warehouse_code", r.get("warehouse_code"));
                line.put("warehouse", r.get("warehouse"));
                line.put("on_hand", q(onHand));
                line.put("reserved", q(reserved));
                line.put("available", q(available));
                line.put("on_order", q(onOrder));
                line.put("pending", q(pending));
                line.put("item_on_order", q(open[0]));
                line.put("item_pending", q(open[1]));
                line.put("position", q(position));
                line.put("min_qty", q(min));
                line.put("reorder_point", q(point));
                line.put("max_qty", max == null ? null : q(max));
                line.put("reorder_qty", reorderQty == null ? null : q(reorderQty));
                line.put("below_min", position.compareTo(min) < 0);
                line.put("shortfall", q(shortfall));
                line.put("_raw", raw);
                line.put("_row", r);
                candidates.add(line);
            }
        }

        var skipped = new LinkedHashMap<String, Object>();
        for (String k : List.of("phase_out", "discontinued", "blocked", "inactive", "not_purchasable"))
            skipped.put(k, 0);
        var lines = new ArrayList<Map<String, Object>>();
        for (var line : candidates) {
            if (warehouseId != null && !warehouseId.equals(line.get("warehouse_id"))) continue;
            @SuppressWarnings("unchecked")
            var r = (Map<String, Object>) line.get("_row");
            String status = str(r, "lifecycle_status");
            String skip = !Boolean.TRUE.equals(r.get("active"))
                    ? "inactive"
                    : SourcingRules.BLOCKED.equals(status)
                            ? "blocked"
                            : SourcingRules.DISCONTINUED.equals(status)
                                    ? "discontinued"
                                    : !Boolean.TRUE.equals(r.get("purchasable"))
                                            ? "not_purchasable"
                                            : SourcingRules.PHASE_OUT.equals(status) && !includePhaseOut
                                                    ? "phase_out"
                                                    : null;
            if (skip != null) {
                skipped.put(skip, (Integer) skipped.get(skip) + 1);
                continue;
            }
            lines.add(line);
        }

        var lastPrices = new HashMap<String, BigDecimal>();
        if (!lines.isEmpty()) {
            String ids = String.join(
                    ",", lines.stream().map(l -> str(l, "item_id")).distinct().toList());
            for (var r : s.list(LAST_PRICES, tenant, ids))
                lastPrices.put(str(r, "item_id") + "|" + str(r, "supplier_id"), dec(r.get("base_unit_cost")));
        }

        var groups = new LinkedHashMap<String, Map<String, Object>>();
        int count = 0;
        for (var line : lines) {
            @SuppressWarnings("unchecked")
            var r = (Map<String, Object>) line.remove("_row");
            BigDecimal raw = (BigDecimal) line.remove("_raw");
            String itemId = str(line, "item_id");
            var link = chosenLinks.get(itemId);
            String supplier = null;
            String supplierName = null;
            String source = null;
            if (link != null) {
                supplier = str(link, "supplier_id");
                supplierName = str(link, "supplier");
                source = Boolean.TRUE.equals(link.get("preferred")) ? "PREFERRED" : "ALTERNATE";
            } else if (r.get("primary_supplier_id") != null && Boolean.TRUE.equals(r.get("primary_supplier_active"))) {
                supplier = str(r, "primary_supplier_id");
                supplierName = str(r, "primary_supplier");
                source = "PRIMARY";
            }
            if (supplierId != null && !supplierId.equals(supplier)) continue;

            int decimals = ((Number) r.get("decimals")).intValue();
            String linkWarning = null;
            var terms = link;
            if (link != null && link.get("purchase_factor") == null) {
                linkWarning = "The supplier link buys in " + link.get("purchase_unit") + ", which SKU " + r.get("sku")
                        + " no longer converts; fix the link's purchase unit";
                terms = null;
            }
            BigDecimal factor = terms != null ? dec(terms.get("purchase_factor")) : BigDecimal.ONE;
            String unit = terms != null ? str(terms, "purchase_unit") : str(r, "uom");
            BigDecimal pack = terms == null ? null : dec(terms.get("pack_size"));
            BigDecimal minOrder = terms == null ? BigDecimal.ZERO : dec(terms.get("min_order_qty"));
            BigDecimal purchaseQty;
            BigDecimal baseQty;
            if (terms != null) {
                BigDecimal packBase = pack.multiply(factor);
                BigDecimal wanted = raw.max(minOrder.multiply(factor));
                purchaseQty = wanted.divide(packBase, 0, RoundingMode.CEILING).multiply(pack);
                baseQty = purchaseQty.multiply(factor).setScale(decimals, RoundingMode.CEILING);
            } else {
                baseQty = raw.setScale(decimals, RoundingMode.CEILING);
                purchaseQty = baseQty;
            }

            BigDecimal last = supplier == null ? null : lastPrices.get(itemId + "|" + supplier);
            BigDecimal lastPerUnit = last == null ? null : last.multiply(factor);
            BigDecimal standardPerUnit = dec(r.get("standard_cost")).multiply(factor);
            BigDecimal unitPrice;
            String priceSource;
            String priceCurrency = currency;
            if (terms != null && terms.get("agreed_price") != null) {
                unitPrice = dec(terms.get("agreed_price"));
                priceSource = "AGREED";
                priceCurrency = str(terms, "currency");
            } else if (lastPerUnit != null) {
                unitPrice = lastPerUnit;
                priceSource = "LAST";
            } else {
                unitPrice = standardPerUnit;
                priceSource = "STANDARD";
            }
            BigDecimal poUnitCost =
                    priceCurrency.equals(currency) ? unitPrice : (lastPerUnit != null ? lastPerUnit : standardPerUnit);
            int lead = link != null
                    ? ((Number) link.get("lead_time_days")).intValue()
                    : ((Number) r.get("lead_time_days")).intValue();
            BigDecimal value = purchaseQty.multiply(poUnitCost).setScale(2, RoundingMode.HALF_UP);

            line.put("suggested_quantity", q(baseQty));
            line.put("supplier_id", supplier);
            line.put("supplier", supplierName);
            line.put("supplier_source", source);
            line.put("supplier_link_id", link == null ? null : link.get("id"));
            line.put("supplier_item_code", link == null ? null : link.get("supplier_item_code"));
            line.put("link_warning", linkWarning);
            line.put("purchase_unit", unit);
            line.put("purchase_factor", q(factor));
            line.put("pack_size", pack == null ? null : q(pack));
            line.put("min_order_qty", q(minOrder));
            line.put("suggested_purchase_quantity", q(purchaseQty));
            line.put("unit_price", q(unitPrice));
            line.put("price_source", priceSource);
            line.put("currency", priceCurrency);
            line.put("po_unit_cost", q(poUnitCost));
            line.put("estimated_value", value);
            line.put("lead_time_days", lead);
            line.put("expected_date", today.plusDays(lead).toString());

            var group = groups.computeIfAbsent(supplier == null ? "" : supplier, k -> {
                var g = new LinkedHashMap<String, Object>();
                g.put("supplier_id", null);
                g.put("supplier", null);
                g.put("line_count", 0);
                g.put("estimated_value", BigDecimal.ZERO.setScale(2));
                g.put("lines", new ArrayList<Map<String, Object>>());
                return g;
            });
            group.put("supplier_id", supplier);
            group.put("supplier", supplierName);
            group.put("line_count", (Integer) group.get("line_count") + 1);
            group.put("estimated_value", ((BigDecimal) group.get("estimated_value")).add(value));
            @SuppressWarnings("unchecked")
            var groupLines = (List<Map<String, Object>>) group.get("lines");
            groupLines.add(line);
            count++;
        }

        var sorted = new ArrayList<>(groups.values());
        sorted.sort(
                Comparator.comparing((Map<String, Object> g) -> g.get("supplier_id") == null, Comparator.naturalOrder())
                        .thenComparing(g -> str(g, "supplier").toLowerCase()));
        int kept = 0;
        var returned = new ArrayList<Map<String, Object>>();
        for (var g : sorted) {
            @SuppressWarnings("unchecked")
            var groupLines = (List<Map<String, Object>>) g.get("lines");
            groupLines.sort(Comparator.comparing((Map<String, Object> l) -> str(l, "sku"))
                    .thenComparing(l -> str(l, "warehouse_code")));
            if (kept >= limit) continue;
            if (kept + groupLines.size() > limit) {
                var head = new ArrayList<>(groupLines.subList(0, limit - kept));
                g.put("lines", head);
                g.put("line_count", head.size());
                g.put(
                        "estimated_value",
                        head.stream()
                                .map(l -> (BigDecimal) l.get("estimated_value"))
                                .reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add));
            }
            kept += ((List<?>) g.get("lines")).size();
            returned.add(g);
        }

        var out = new LinkedHashMap<String, Object>();
        out.put("asOf", today.toString());
        out.put("currency", currency);
        out.put("groups", returned);
        out.put("lineCount", kept);
        out.put("totalLineCount", count);
        out.put("truncated", kept < count);
        out.put("skipped", skipped);
        return out;
    }

    private static BigDecimal q(BigDecimal v) {
        return v.setScale(6, RoundingMode.HALF_UP);
    }
}
