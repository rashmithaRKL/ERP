package lk.dexlanka.erp.admin;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * V105: automatic column matching for the mapping step. A source header matches an import column when, ignoring case,
 * spaces, hyphens, underscores, dots and slashes, it equals the column name or one of its synonyms below.
 *
 * <p>To support a new column (for example the V104 retail product fields), add it to the import type's optional columns
 * and add its common spreadsheet names here; nothing else changes.
 */
final class ImportMapping {
    private ImportMapping() {}

    /** Column → other names people use for it in spreadsheets (compared after {@link #key}). */
    static final Map<String, List<String>> SYNONYMS = synonyms();

    private static Map<String, List<String>> synonyms() {
        var m = new LinkedHashMap<String, List<String>>();
        m.put(
                "sku",
                List.of(
                        "item code",
                        "product code",
                        "code",
                        "item no",
                        "item number",
                        "article",
                        "article no",
                        "article number",
                        "plu",
                        "stock code",
                        "sku code",
                        "part number"));
        m.put("item_sku", List.of("sku", "item code", "product code", "code", "item", "stock code"));
        m.put("name", List.of("item name", "product name", "product", "item", "title", "item description"));
        m.put("description", List.of("details", "long description", "notes", "remarks"));
        m.put("type", List.of("item type", "product type", "kind"));
        m.put("uom", List.of("unit", "units", "unit of measure", "base unit", "measure", "unit code"));
        m.put("category", List.of("group", "item group", "product group", "department", "category name", "section"));
        m.put(
                "standard_cost",
                List.of("cost", "cost price", "purchase price", "buying price", "landed cost", "average cost"));
        m.put(
                "selling_price",
                List.of(
                        "price",
                        "sale price",
                        "sales price",
                        "sell price",
                        "retail price",
                        "unit price",
                        "mrp",
                        "rsp",
                        "selling"));
        m.put("tax_code", List.of("tax", "vat", "vat code", "tax rate code"));
        m.put("barcode", List.of("bar code", "ean", "ean13", "ean 13", "upc", "gtin", "barcode no", "barcode number"));
        m.put("reorder_level", List.of("reorder point", "min stock", "minimum stock", "safety stock", "min qty"));
        m.put("reorder_quantity", List.of("reorder qty", "order qty", "order quantity"));
        m.put("lead_time_days", List.of("lead time", "lead days"));
        m.put("variant_family", List.of("family", "template", "variant of", "parent", "style", "family code"));
        m.put("variant_values", List.of("variant", "variants", "attributes", "options", "variant options"));
        m.put(
                "opening_quantity",
                List.of(
                        "qty",
                        "quantity",
                        "stock",
                        "on hand",
                        "qty on hand",
                        "opening stock",
                        "opening qty",
                        "stock qty",
                        "balance",
                        "closing stock"));
        m.put("quantity", List.of("qty", "on hand", "qty on hand", "opening qty", "stock qty", "balance"));
        m.put("unit_cost", List.of("opening cost", "cost per unit", "unit value", "cost"));
        m.put("warehouse_code", List.of("warehouse", "store", "location", "location code", "branch", "outlet"));
        m.put("lot_number", List.of("lot", "lot no", "batch", "batch no", "batch number"));
        m.put("expiry_date", List.of("expiry", "exp date", "expiration", "expiration date", "best before", "use by"));
        m.put("quality_status", List.of("quality", "qc status"));
        m.put("brand", List.of("brand name"));
        m.put("primary_supplier_id", List.of("supplier id", "vendor id"));
        m.put("supplier_sku", List.of("supplier item code", "vendor sku"));
        m.put("storage_condition", List.of("storage", "storage type"));
        m.put("reorder_point", List.of("reorder trigger"));
        m.put("sold_at_pos", List.of("sell at pos", "sold at till"));
        m.put("purchasable", List.of("can purchase"));
        m.put("payment_days", List.of("payment terms", "terms", "credit days", "credit period"));
        m.put("credit_limit", List.of("credit", "limit"));
        m.put("tax_id", List.of("vat number", "vat no", "tin", "tax number", "tax registration"));
        m.put("email", List.of("e mail", "email address", "mail"));
        m.put("phone", List.of("telephone", "tel", "mobile", "contact number", "phone number"));
        m.put("billing_address", List.of("address", "bill to", "billing"));
        m.put("shipping_address", List.of("ship to", "delivery address", "shipping"));
        return Map.copyOf(m);
    }

    /** {@code " Item-Code."} → {@code itemcode}. */
    static String key(String header) {
        return header.toLowerCase(Locale.ROOT).replaceAll("[\\s_\\-./]+", "");
    }

    /**
     * The suggested column per source header ({@code ""} = no match), each column used at most once. An exact name wins
     * over a synonym; among synonyms the first header in file order wins.
     */
    static Map<String, String> suggest(List<String> sourceHeaders, List<String> columns) {
        var byKey = new HashMap<String, String>();
        for (String column : columns) byKey.put(key(column), column);
        var synonyms = new HashMap<String, String>();
        for (String column : columns)
            for (String s : SYNONYMS.getOrDefault(column, List.of())) synonyms.putIfAbsent(key(s), column);
        var used = new java.util.HashSet<String>();
        var out = new LinkedHashMap<String, String>();
        for (String h : sourceHeaders) out.put(h, "");
        for (String h : sourceHeaders) {
            String exact = byKey.get(key(h));
            if (exact != null && used.add(exact)) out.put(h, exact);
        }
        for (String h : sourceHeaders) {
            if (!out.get(h).isEmpty()) continue;
            String synonym = synonyms.get(key(h));
            if (synonym != null && used.add(synonym)) out.put(h, synonym);
        }
        return out;
    }

    /** Ignored when present: the extra columns of a downloaded failed-row file. */
    static final Set<String> EXPORT_COLUMNS = Set.of("source_row", "import_error");
}
