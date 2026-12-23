package lk.dexlanka.erp.admin;

import static lk.dexlanka.erp.admin.ImportKind.choice;
import static lk.dexlanka.erp.admin.ImportKind.decimal;
import static lk.dexlanka.erp.admin.ImportKind.integer;
import static lk.dexlanka.erp.admin.ImportKind.text;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validator;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lk.dexlanka.erp.catalog.CatalogCommands;
import lk.dexlanka.erp.catalog.ItemCommands;
import lk.dexlanka.erp.catalog.ItemService;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.catalog.VariantService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.PosCommands;
import lk.dexlanka.erp.pos.PosSetupService;
import org.springframework.stereotype.Component;

/**
 * V105 retail product intake (Bakery POS Phase 2, P0.5a–c): one row per product, imported as a chunked
 * background job ({@link ImportJobService}). A row creates, each through its existing domain command and with an
 * idempotency key derived from the import job and row:
 *
 * <ol>
 *   <li>the item ({@link ItemService#create}), or a variant of an existing variant family ({@link
 *       VariantService#generate}) when {@code variant_family} and {@code variant_values} are given;
 *   <li>its retail settings ({@link ItemService#setRetail}) when retail fields are supplied;
 *   <li>its barcode ({@link ItemService#addBarcode}), one scan = one base unit;
 *   <li>its selling price in the POS price book from today ({@link PosSetupService#createPrice}), optionally with a
 *       sales tax code;
 *   <li>its opening lot through the existing opening-stock posting ({@link OpeningStockImport}: lot, stock ledger
 *       receipt, and per chunk one balanced journal per inventory account against {@code OPENING_EQUITY}).
 * </ol>
 */
@Component
class ProductImport implements ImportKind {
    static final String KIND = "PRODUCTS";
    static final String DEFAULT_TYPE = "FINISHED_GOOD";
    static final String DEFAULT_UNIT = "pcs";
    static final int PREVIEW_ROWS = 200;
    static final int MAX_ERRORS = 500;
    private static final Pattern BARCODE = Pattern.compile("[!-~]{3,64}");
    private static final List<String> RETAIL_COLUMNS = List.of(
            "brand",
            "primary_supplier_id",
            "supplier_sku",
            "storage_condition",
            "reorder_point",
            "sold_at_pos",
            "purchasable");

    private static final Map<String, String> ITEM_FIELDS = Map.of(
            "sku", "sku",
            "name", "name",
            "type", "type",
            "uom", "uom",
            "standardCost", "standard_cost",
            "reorderLevel", "reorder_level",
            "description", "description",
            "reorderQuantity", "reorder_quantity",
            "leadTimeDays", "lead_time_days");

    private final Store s;
    private final ItemService items;
    private final VariantService variants;
    private final PosSetupService prices;
    private final OpeningStockImport openingStock;
    private final Validator validator;
    private final ObjectMapper json;
    private final Entitlements entitlements;

    ProductImport(
            Store s,
            ItemService items,
            VariantService variants,
            PosSetupService prices,
            OpeningStockImport openingStock,
            Validator validator,
            ObjectMapper json,
            Entitlements entitlements) {
        this.entitlements = entitlements;
        this.s = s;
        this.items = items;
        this.variants = variants;
        this.prices = prices;
        this.openingStock = openingStock;
        this.validator = validator;
        this.json = json;
    }

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public boolean background() {
        return true;
    }

    @Override
    public List<String> required() {
        return List.of("sku", "name");
    }

    @Override
    public List<String> optional() {
        var columns = new ArrayList<>(List.of(
                "type",
                "uom",
                "category",
                "description",
                "barcode",
                "standard_cost",
                "selling_price",
                "tax_code",
                "reorder_level",
                "reorder_quantity",
                "lead_time_days",
                "variant_family",
                "variant_values",
                "opening_quantity",
                "unit_cost",
                "warehouse_code",
                "lot_number",
                "expiry_date",
                "quality_status"));
        columns.addAll(RETAIL_COLUMNS);
        return columns;
    }

    @Override
    public Set<String> codeColumns() {
        return Set.of("sku", "barcode", "lot_number", "variant_family", "primary_supplier_id", "supplier_sku");
    }

    @Override
    public String template() {
        return """
                sku,name,type,uom,category,description,barcode,standard_cost,selling_price,tax_code,reorder_level,reorder_quantity,lead_time_days,variant_family,variant_values,opening_quantity,unit_cost,warehouse_code,lot_number,expiry_date,quality_status,brand,primary_supplier_id,supplier_sku,storage_condition,reorder_point,sold_at_pos,purchasable
                0012345,Chocolate fudge cake 1 kg,FINISHED_GOOD,pcs,Cakes,Example row: replace it with your products,04791234567893,2400.00,3500.00,,2,6,1,,,4,2400.00,FG,,,RELEASED,,,,CHILLED,4,TRUE,FALSE
                """;
    }

    // ------------------------------------------------------------------ lookups and row parsing

    /** A variant family and its attributes ({@code name → allowed values}, in family order). */
    record Family(String id, String code, String type, String uom, Map<String, List<String>> attributes) {}

    /** Reference data of one validation or chunk; {@code existing} sets only for the preview. */
    static final class Lookups {
        final Map<String, Map<String, Object>> units = new HashMap<>();
        final Map<String, Map<String, Object>> categories = new HashMap<>();
        final Map<String, Family> families = new HashMap<>();
        final Map<String, Map<String, Object>> taxCodes = new HashMap<>();
        final Map<String, Map<String, Object>> warehouses = new HashMap<>();
        final Set<String> activeSuppliers = new HashSet<>();
        final Set<String> skus = new HashSet<>();
        final Map<String, String> barcodes = new HashMap<>();
        final Set<String> lots = new HashSet<>();
        final Set<String> variantKeys = new HashSet<>();
        /** L4: whether the workspace has the Inventory section (opening quantities need it). */
        boolean inventory = true;
    }

    Lookups lookups(Actor a, boolean existing) {
        var l = new Lookups();
        String t = a.tenant();
        l.inventory = entitlements.of(t).includes(ImportService.INVENTORY);
        for (var u : s.list("SELECT code,decimals,active FROM units WHERE tenant_id=?", t))
            l.units.put(str(u, "code").toLowerCase(Locale.ROOT), u);
        for (var c : s.list("SELECT id,name,active FROM item_categories WHERE tenant_id=?", t))
            l.categories.put(str(c, "name").toLowerCase(Locale.ROOT), c);
        for (var f : s.list(
                "SELECT id,code,type,uom,attributes::text AS attributes_json FROM item_templates WHERE tenant_id=?", t))
            l.families.put(str(f, "code").toLowerCase(Locale.ROOT), family(f));
        for (var x : s.list("SELECT id,code,applies_to,active FROM tax_codes WHERE tenant_id=?", t))
            l.taxCodes.put(str(x, "code").toUpperCase(Locale.ROOT), x);
        for (var w : s.list("SELECT id,code,name,active FROM warehouses WHERE tenant_id=? AND code IS NOT NULL", t))
            l.warehouses.put(str(w, "code").toUpperCase(Locale.ROOT), w);
        for (var p : s.list("SELECT id FROM partners WHERE tenant_id=? AND type='SUPPLIER' AND active", t))
            l.activeSuppliers.add(str(p, "id"));
        if (existing) {
            for (var i : s.list("SELECT sku,template_id,variant_key FROM items WHERE tenant_id=?", t)) {
                l.skus.add(str(i, "sku").toLowerCase(Locale.ROOT));
                if (i.get("template_id") != null) l.variantKeys.add(i.get("template_id") + "|" + i.get("variant_key"));
            }
            for (var b : s.list(
                    "SELECT b.barcode,i.sku FROM item_barcodes b JOIN items i ON i.tenant_id=b.tenant_id AND i.id=b.item_id WHERE b.tenant_id=?",
                    t)) l.barcodes.put(str(b, "barcode"), str(b, "sku"));
            for (var lot : s.list("SELECT number FROM lots WHERE tenant_id=?", t))
                l.lots.add(str(lot, "number").toLowerCase(Locale.ROOT));
        }
        return l;
    }

    private Family family(Map<String, Object> row) {
        var attributes = new LinkedHashMap<String, List<String>>();
        try {
            List<Map<String, Object>> list =
                    json.readValue(str(row, "attributes_json"), new TypeReference<List<Map<String, Object>>>() {});
            for (var attr : list) {
                var values = new ArrayList<String>();
                if (attr.get("values") instanceof List<?> vs) for (Object v : vs) values.add(String.valueOf(v));
                attributes.put(String.valueOf(attr.get("name")), values);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Variant family attributes could not be read", e);
        }
        return new Family(str(row, "id"), str(row, "code"), str(row, "type"), str(row, "uom"), attributes);
    }

    /** One parsed row: the values its commands use. */
    record Product(
            String sku,
            String name,
            String type,
            String uom,
            String categoryId,
            String category,
            String description,
            String barcode,
            BigDecimal cost,
            BigDecimal price,
            String taxCodeId,
            BigDecimal reorderLevel,
            BigDecimal reorderQuantity,
            Integer leadTimeDays,
            ItemCommands.Retail retail,
            Family family,
            Map<String, String> variantValues,
            BigDecimal openingQuantity,
            BigDecimal unitCost,
            String warehouseCode,
            String lotNumber,
            LocalDate expiry,
            String quality) {
        boolean opening() {
            return openingQuantity != null && openingQuantity.signum() > 0;
        }

        /** The variant combination key (family and canonical values), or null for a plain product. */
        String variantKey(Store s) {
            return family == null ? null : family.id() + "|" + s.encode(new TreeMap<>(variantValues));
        }
    }

    private static <T> T field(List<RowError> errors, Supplier<T> parse) {
        try {
            return parse.get();
        } catch (RowError e) {
            errors.add(e);
            return null;
        }
    }

    /** Parses and checks one row against the lookups; every problem is added to {@code errors}. */
    Product parse(CsvFile.Row row, Lookups l, List<RowError> errors, List<Map<String, Object>> warnings) {
        String sku = field(errors, () -> text(row, "sku", true, 50));
        String name = field(errors, () -> text(row, "name", true, 160));
        String description = field(errors, () -> text(row, "description", false, 2000));
        String familyCode = field(errors, () -> text(row, "variant_family", false, 40));
        String variantText = field(errors, () -> text(row, "variant_values", false, 400));
        Family family = null;
        Map<String, String> variantValues = null;
        if (familyCode != null && !familyCode.isEmpty()) {
            family = l.families.get(familyCode.toLowerCase(Locale.ROOT));
            if (family == null) errors.add(new RowError("variant_family", "No variant family with code " + familyCode));
            else if (variantText != null) {
                final Family f = family;
                variantValues = field(errors, () -> variantValues(f, variantText));
            }
        } else if (variantText != null && !variantText.isEmpty())
            errors.add(new RowError("variant_family", "Name the variant family of these variant values"));

        String typeText = row.get("type");
        String type = field(errors, () -> choice(row, "type", ItemTypes.ALL, DEFAULT_TYPE));
        String unitText = row.get("uom");
        String uom = null;
        Map<String, Object> unit = null;
        String categoryName = field(errors, () -> text(row, "category", false, 80));
        String categoryId = null;
        if (family != null) {
            if (!typeText.isEmpty() && type != null && !type.equals(family.type()))
                errors.add(new RowError("type", "Variants of " + family.code() + " are " + family.type()));
            type = family.type();
            if (!unitText.isEmpty() && !unitText.equalsIgnoreCase(family.uom()))
                errors.add(new RowError("uom", "Variants of " + family.code() + " use the unit " + family.uom()));
            uom = family.uom();
            unit = l.units.get(uom.toLowerCase(Locale.ROOT));
            if (categoryName != null && !categoryName.isEmpty())
                errors.add(new RowError("category", "Variants take the category of their family; leave it empty"));
        } else {
            if (unitText.length() > 12) errors.add(new RowError("uom", "At most 12 characters"));
            else {
                String code = unitText.isEmpty() ? DEFAULT_UNIT : unitText;
                unit = l.units.get(code.toLowerCase(Locale.ROOT));
                if (unit == null)
                    errors.add(new RowError("uom", "No unit " + code + "; add it under Item master → Units first"));
                else if (!Boolean.TRUE.equals(unit.get("active")))
                    errors.add(new RowError("uom", "Unit " + code + " is inactive"));
                else uom = str(unit, "code");
            }
            if (categoryName != null && !categoryName.isEmpty()) {
                var category = l.categories.get(categoryName.toLowerCase(Locale.ROOT));
                if (category == null)
                    errors.add(new RowError(
                            "category",
                            "No category named " + categoryName + "; add it under Item master → Categories first"));
                else if (!Boolean.TRUE.equals(category.get("active")))
                    errors.add(new RowError("category", "Category " + categoryName + " is inactive"));
                else categoryId = str(category, "id");
            }
        }
        int places = unit == null ? 6 : ((Number) unit.get("decimals")).intValue();

        BigDecimal cost = field(errors, () -> decimal(row, "standard_cost", false, BigDecimal.ZERO, false));
        BigDecimal price = field(errors, () -> decimal(row, "selling_price", false, BigDecimal.ZERO, false));
        if (price != null && Math.max(0, price.scale()) > 2)
            errors.add(new RowError("selling_price", "Use at most 2 decimal places for a price"));
        String taxText = row.get("tax_code").toUpperCase(Locale.ROOT);
        String taxCodeId = null;
        if (!taxText.isEmpty()) {
            var tax = l.taxCodes.get(taxText);
            if (row.get("selling_price").isEmpty())
                errors.add(new RowError("tax_code", "A tax code applies to the selling price; add the price"));
            else if (tax == null) errors.add(new RowError("tax_code", "No tax code " + taxText));
            else if (!Boolean.TRUE.equals(tax.get("active")) || "PURCHASES".equals(tax.get("applies_to")))
                errors.add(new RowError("tax_code", "Tax code " + taxText + " is not an active sales tax code"));
            else taxCodeId = str(tax, "id");
        }
        String barcode = field(errors, () -> text(row, "barcode", false, 64));
        if (barcode != null && !barcode.isEmpty() && !BARCODE.matcher(barcode).matches())
            errors.add(new RowError("barcode", "Use 3 to 64 letters, digits or symbols without spaces"));
        BigDecimal reorderLevel = field(errors, () -> decimal(row, "reorder_level", false, BigDecimal.ZERO, false));
        BigDecimal reorderQuantity =
                field(errors, () -> decimal(row, "reorder_quantity", false, BigDecimal.ZERO, false));
        Integer lead = field(errors, () -> integer(row, "lead_time_days", 0, 365));
        String precision = places == 0 ? "Use a whole number" : "Use at most " + places + " decimal places";
        if (reorderLevel != null && Math.max(0, reorderLevel.scale()) > places)
            errors.add(new RowError("reorder_level", precision));
        if (reorderQuantity != null && Math.max(0, reorderQuantity.scale()) > places)
            errors.add(new RowError("reorder_quantity", precision));
        boolean unstocked = type != null && !ItemTypes.stocked(type);
        if (unstocked) {
            String message = "A " + ItemTypes.label(type) + " item holds no stock";
            if (reorderLevel != null && reorderLevel.signum() > 0) errors.add(new RowError("reorder_level", message));
            if (reorderQuantity != null && reorderQuantity.signum() > 0)
                errors.add(new RowError("reorder_quantity", message));
        }
        var retail = parseRetail(row, l, type, reorderLevel, places, precision, errors);

        BigDecimal opening = field(errors, () -> decimal(row, "opening_quantity", false, BigDecimal.ZERO, false));
        BigDecimal unitCost = field(errors, () -> decimal(row, "unit_cost", false, BigDecimal.ZERO, false));
        String warehouseCode = row.get("warehouse_code").toUpperCase(Locale.ROOT);
        String lotNumber = field(errors, () -> text(row, "lot_number", false, 60));
        LocalDate expiry = field(errors, () -> OpeningStockImport.date(row, "expiry_date"));
        String quality =
                field(errors, () -> choice(row, "quality_status", List.of("RELEASED", "QUARANTINE"), "RELEASED"));
        boolean hasOpening = opening != null && opening.signum() > 0;
        if (hasOpening && !l.inventory) {
            errors.add(new RowError(
                    "opening_quantity",
                    "Opening stock needs the Inventory section, which is not in your plan; leave this empty"));
        } else if (hasOpening && unstocked) {
            errors.add(new RowError("opening_quantity", "A " + ItemTypes.label(type) + " item holds no stock"));
        } else if (hasOpening) {
            if (Math.max(0, opening.scale()) > places)
                errors.add(new RowError(
                        "opening_quantity",
                        places == 0
                                ? "Quantities in " + uom + " must be whole numbers"
                                : "Quantities in " + uom + " allow at most " + places + " decimal places"));
            if (warehouseCode.isEmpty())
                errors.add(new RowError("warehouse_code", "Required with an opening quantity"));
            else {
                var warehouse = l.warehouses.get(warehouseCode);
                if (warehouse == null)
                    errors.add(new RowError("warehouse_code", "No warehouse with code " + warehouseCode));
                else if (!Boolean.TRUE.equals(warehouse.get("active")))
                    errors.add(new RowError("warehouse_code", "Warehouse " + warehouseCode + " is inactive"));
            }
            if (expiry != null && expiry.isBefore(Store.today()))
                warnings.add(ImportSource.warning(row.line(), "expiry_date", "This lot has already expired"));
        } else if (!warehouseCode.isEmpty()
                || (lotNumber != null && !lotNumber.isEmpty())
                || !row.get("unit_cost").isEmpty()
                || expiry != null)
            warnings.add(ImportSource.warning(
                    row.line(), "opening_quantity", "No opening quantity: the opening stock columns are ignored"));
        if (price != null && cost != null && price.compareTo(cost) < 0 && price.signum() > 0)
            warnings.add(ImportSource.warning(row.line(), "selling_price", "The selling price is below the cost"));
        if (!errors.isEmpty()) return null;
        BigDecimal standardCost = cost == null ? BigDecimal.ZERO : cost;
        return new Product(
                sku,
                name,
                type,
                uom,
                categoryId,
                categoryName == null || categoryName.isEmpty() ? null : categoryName,
                description == null || description.isEmpty() ? null : description,
                barcode == null || barcode.isEmpty() ? null : barcode,
                standardCost,
                price,
                taxCodeId,
                reorderLevel == null ? BigDecimal.ZERO : reorderLevel,
                reorderQuantity,
                lead,
                retail,
                family,
                variantValues,
                hasOpening ? opening : null,
                hasOpening ? (unitCost == null ? standardCost : unitCost) : null,
                hasOpening ? warehouseCode : null,
                hasOpening && lotNumber != null && !lotNumber.isEmpty() ? lotNumber : null,
                hasOpening ? expiry : null,
                hasOpening ? quality : null);
    }

    private static ItemCommands.Retail parseRetail(
            CsvFile.Row row,
            Lookups lookups,
            String type,
            BigDecimal safetyStock,
            int places,
            String precision,
            List<RowError> errors) {
        if (RETAIL_COLUMNS.stream().allMatch(column -> row.get(column).isEmpty())) return null;
        String brand = field(errors, () -> text(row, "brand", false, 80));
        String supplier = field(errors, () -> text(row, "primary_supplier_id", false, 64));
        String supplierSku = field(errors, () -> text(row, "supplier_sku", false, 60));
        if (supplier != null && !supplier.isEmpty() && !lookups.activeSuppliers.contains(supplier))
            errors.add(new RowError("primary_supplier_id", "No active supplier with that ID in this workspace"));
        if (supplier != null && supplier.isEmpty() && supplierSku != null && !supplierSku.isEmpty())
            errors.add(new RowError("supplier_sku", "Choose the primary supplier for the supplier SKU"));
        String storage = field(
                errors, () -> choice(row, "storage_condition", List.of("AMBIENT", "CHILLED", "FROZEN"), "AMBIENT"));
        BigDecimal point = field(errors, () -> decimal(row, "reorder_point", false, BigDecimal.ZERO, false));
        if (point != null) {
            if (type != null && !ItemTypes.stocked(type))
                errors.add(new RowError("reorder_point", "A " + ItemTypes.label(type) + " item holds no stock"));
            else if (point.scale() > places) errors.add(new RowError("reorder_point", precision));
            else if (safetyStock != null && point.compareTo(safetyStock) < 0)
                errors.add(new RowError("reorder_point", "The reorder point cannot be below the safety stock"));
        }
        boolean canPurchase = type != null && !ItemTypes.NOT_PURCHASABLE.contains(type);
        String purchasable = field(
                errors, () -> choice(row, "purchasable", List.of("TRUE", "FALSE"), canPurchase ? "TRUE" : "FALSE"));
        if (type != null && "TRUE".equals(purchasable) && !canPurchase)
            errors.add(new RowError("purchasable", "A " + ItemTypes.label(type) + " item is never purchased"));
        String soldAtPos = field(errors, () -> choice(row, "sold_at_pos", List.of("TRUE", "FALSE"), "TRUE"));
        return new ItemCommands.Retail(
                brand, supplier, supplierSku, storage, point, "TRUE".equals(soldAtPos), "TRUE".equals(purchasable));
    }

    /** {@code "Size=Large; Flavour=Chocolate"} → values in the family's spelling, one per family attribute. */
    static Map<String, String> variantValues(Family family, String text) {
        if (text.isBlank())
            throw new RowError(
                    "variant_values",
                    "Give a value for " + String.join(", ", family.attributes().keySet()));
        var values = new LinkedHashMap<String, String>();
        for (String part : text.split("[;|]")) {
            if (part.isBlank()) continue;
            int eq = part.indexOf('=') >= 0 ? part.indexOf('=') : part.indexOf(':');
            if (eq <= 0) throw new RowError("variant_values", "Write each value as Attribute=Value, separated by ;");
            String name = part.substring(0, eq).strip();
            String value = part.substring(eq + 1).strip();
            String attribute = family.attributes().keySet().stream()
                    .filter(n -> n.equalsIgnoreCase(name))
                    .findFirst()
                    .orElseThrow(() -> new RowError(
                            "variant_values",
                            "Family " + family.code() + " has no attribute " + name + "; use "
                                    + String.join(", ", family.attributes().keySet())));
            String allowed = family.attributes().get(attribute).stream()
                    .filter(v -> v.equalsIgnoreCase(value))
                    .findFirst()
                    .orElseThrow(() -> new RowError(
                            "variant_values",
                            attribute + " must be one of "
                                    + String.join(", ", family.attributes().get(attribute))));
            if (values.put(attribute, allowed) != null)
                throw new RowError("variant_values", attribute + " is given twice");
        }
        if (values.size() != family.attributes().size())
            throw new RowError(
                    "variant_values",
                    "Give one value for each attribute of " + family.code() + ": "
                            + String.join(", ", family.attributes().keySet()));
        return values;
    }

    // ------------------------------------------------------------------ preview

    /**
     * The validation of a whole file without posting anything: file-level problems (409), then every row against the
     * reference data, existing SKUs, barcodes and lot numbers, and the other rows of the file.
     *
     * @param rowErrors the problems of each failing row, by spreadsheet row number
     */
    record Check(
            int rows,
            Map<Integer, List<RowError>> rowErrors,
            List<Map<String, Object>> errors,
            int errorCount,
            List<Map<String, Object>> warnings,
            int warningCount,
            List<Map<String, Object>> preview,
            Map<String, Object> summary) {
        int validRows() {
            return rows - rowErrors.size();
        }
    }

    void columns(CsvFile table) {
        var missing =
                required().stream().filter(c -> !table.headers().contains(c)).toList();
        require(missing.isEmpty(), "Missing required column(s): " + String.join(", ", missing));
        var known = new ArrayList<>(required());
        known.addAll(optional());
        var unknown = table.headers().stream()
                .filter(c -> !known.contains(c) && !ImportMapping.EXPORT_COLUMNS.contains(c))
                .toList();
        require(
                unknown.isEmpty(),
                "Unknown column(s): " + String.join(", ", unknown) + ". Map them to an import column or ignore them."
                        + " Expected: " + String.join(", ", known));
    }

    Check check(Actor a, CsvFile table, List<Map<String, Object>> sourceWarnings, int sourceWarningCount) {
        columns(table);
        var l = lookups(a, true);
        var rowErrors = new LinkedHashMap<Integer, List<RowError>>();
        var errors = new ArrayList<Map<String, Object>>();
        int errorCount = 0;
        var warnings = new ArrayList<>(sourceWarnings);
        int warningCount = sourceWarningCount;
        var preview = new ArrayList<Map<String, Object>>();
        var skus = new HashMap<String, Integer>();
        var barcodes = new HashMap<String, Integer>();
        var lots = new HashMap<String, Integer>();
        var combos = new HashMap<String, Integer>();
        int products = 0, variantRows = 0, barcodeRows = 0, priceRows = 0, openingRows = 0;
        BigDecimal openingValue = BigDecimal.ZERO;
        var accounts = new TreeMap<String, BigDecimal>();
        for (var row : table.rows()) {
            var rowProblems = new ArrayList<RowError>();
            var rowWarnings = new ArrayList<Map<String, Object>>();
            var p = parse(row, l, rowProblems, rowWarnings);
            String sku = row.get("sku");
            if (!sku.isEmpty()) {
                String key = sku.toLowerCase(Locale.ROOT);
                Integer first = skus.putIfAbsent(key, row.line());
                if (first != null)
                    rowProblems.add(
                            new RowError("sku", "SKU " + sku + " appears more than once (first on row " + first + ")"));
                else if (l.skus.contains(key)) rowProblems.add(new RowError("sku", "SKU " + sku + " already exists"));
            }
            String barcode = row.get("barcode");
            if (!barcode.isEmpty()) {
                Integer first = barcodes.putIfAbsent(barcode, row.line());
                if (first != null)
                    rowProblems.add(new RowError(
                            "barcode", "Barcode " + barcode + " appears more than once (first on row " + first + ")"));
                else if (l.barcodes.containsKey(barcode))
                    rowProblems.add(new RowError(
                            "barcode",
                            "Barcode " + barcode + " is already assigned to SKU " + l.barcodes.get(barcode)));
            }
            if (p != null && p.lotNumber() != null) {
                String key = p.lotNumber().toLowerCase(Locale.ROOT);
                Integer first = lots.putIfAbsent(key, row.line());
                if (first != null)
                    rowProblems.add(new RowError(
                            "lot_number",
                            "Lot " + p.lotNumber() + " appears more than once (first on row " + first + ")"));
                else if (l.lots.contains(key))
                    rowProblems.add(new RowError("lot_number", "Lot number " + p.lotNumber() + " is already used"));
            }
            if (p != null && p.family() != null) {
                String combo = p.variantKey(s);
                Integer first = combos.putIfAbsent(combo, row.line());
                if (first != null)
                    rowProblems.add(new RowError(
                            "variant_values", "The same variant appears more than once (first on row " + first + ")"));
                else if (l.variantKeys.contains(combo))
                    rowProblems.add(new RowError(
                            "variant_values",
                            "This variant already exists in " + p.family().code()));
            }
            warningCount += rowWarnings.size();
            for (var w : rowWarnings) if (warnings.size() < ImportSource.MAX_WARNINGS) warnings.add(w);
            if (!rowProblems.isEmpty()) {
                rowErrors.put(row.line(), rowProblems);
                for (var e : rowProblems) {
                    errorCount++;
                    if (errors.size() < MAX_ERRORS)
                        errors.add(ImportSource.warning(row.line(), e.column, e.getMessage()));
                }
                continue;
            }
            products++;
            if (p.family() != null) variantRows++;
            if (p.barcode() != null) barcodeRows++;
            if (p.price() != null) priceRows++;
            if (p.opening()) {
                openingRows++;
                BigDecimal value = Store.money(p.openingQuantity().multiply(p.unitCost()));
                openingValue = openingValue.add(value);
                accounts.merge(
                        "FINISHED_GOOD".equals(p.type()) ? "FG_INVENTORY" : "RAW_INVENTORY", value, BigDecimal::add);
            }
            if (preview.size() < PREVIEW_ROWS) preview.add(preview(row.line(), p));
        }
        var summary = new LinkedHashMap<String, Object>();
        summary.put("products", products);
        summary.put("variants", variantRows);
        summary.put("barcodes", barcodeRows);
        summary.put("prices", priceRows);
        summary.put("openingLots", openingRows);
        summary.put("openingValue", openingValue);
        summary.put("accounts", accounts);
        summary.put("creditAccount", OpeningStockImport.EQUITY);
        return new Check(table.rows().size(), rowErrors, errors, errorCount, warnings, warningCount, preview, summary);
    }

    private static Map<String, Object> preview(int line, Product p) {
        var m = new LinkedHashMap<String, Object>();
        m.put("row", line);
        m.put("sku", p.sku());
        m.put("name", p.name());
        m.put("type", p.type());
        m.put("uom", p.uom());
        m.put("category", p.category());
        m.put(
                "variant",
                p.family() == null
                        ? null
                        : p.family().code() + " · "
                                + String.join(" · ", p.variantValues().values()));
        m.put("barcode", p.barcode());
        m.put("standard_cost", p.cost());
        m.put("selling_price", p.price());
        m.put("opening_quantity", p.openingQuantity());
        m.put("warehouse_code", p.warehouseCode());
        m.put("unit_cost", p.unitCost());
        return m;
    }

    // ------------------------------------------------------------------ import of one row (inside a chunk)

    @Override
    public void begin(Context c) {
        c.state = lookups(c.actor, false);
    }

    @Override
    public Map<String, Object> row(Context c, CsvFile.Row row) {
        var a = c.actor;
        var problems = new ArrayList<RowError>();
        var p = parse(row, (Lookups) c.state, problems, new ArrayList<>());
        if (!problems.isEmpty()) {
            var first = problems.getFirst();
            throw new RowError(
                    first.column,
                    first.getMessage()
                            + (problems.size() > 1
                                    ? " (and " + (problems.size() - 1) + " more problem"
                                            + (problems.size() > 2 ? "s" : "") + ")"
                                    : ""));
        }
        String key = c.rowKey(row);
        String itemId;
        if (p.family() != null) {
            var command = new ItemCommands.GenerateVariants(List.of(
                    new ItemCommands.Variant(p.variantValues(), p.sku(), p.name(), p.cost(), p.reorderLevel())));
            for (var v : validator.validate(command)) throw new RowError(null, v.getMessage());
            var created = variants.generate(a, p.family().id(), command, key + "-v");
            itemId = String.valueOf(((Map<?, ?>) ((List<?>) created.get("created")).getFirst()).get("id"));
        } else {
            var command = new CatalogCommands.Item(
                    p.sku(),
                    p.name(),
                    p.type(),
                    p.uom(),
                    p.cost(),
                    p.reorderLevel(),
                    p.description(),
                    p.categoryId(),
                    p.reorderQuantity(),
                    p.leadTimeDays());
            for (var v : validator.validate(command))
                throw new RowError(ITEM_FIELDS.get(v.getPropertyPath().toString()), v.getMessage());
            itemId = String.valueOf(items.create(a, command, key + "-i").get("id"));
        }
        if (p.retail() != null) items.setRetail(a, itemId, p.retail(), key + "-r");
        if (p.barcode() != null) items.addBarcode(a, itemId, new ItemCommands.Barcode(p.barcode(), null), key + "-b");
        if (p.price() != null) {
            var price = new PosCommands.PriceEntry(
                    "ITEM",
                    itemId,
                    null,
                    null,
                    null,
                    null,
                    p.price(),
                    false,
                    null,
                    null,
                    p.taxCodeId(),
                    null,
                    Store.today().toString(),
                    null);
            for (var v : validator.validate(price)) throw new RowError("selling_price", v.getMessage());
            prices.createPrice(a, price, key + "-p");
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("item_id", itemId);
        result.put("sku", p.sku());
        if (p.opening()) {
            s.openPeriod(a);
            var stock = new LinkedHashMap<String, String>();
            stock.put("item_sku", p.sku());
            stock.put("warehouse_code", p.warehouseCode());
            stock.put("lot_number", p.lotNumber() == null ? "" : p.lotNumber());
            stock.put("quantity", p.openingQuantity().toPlainString());
            stock.put("unit_cost", p.unitCost().toPlainString());
            stock.put("quality_status", p.quality());
            stock.put("expiry_date", p.expiry() == null ? "" : p.expiry().toString());
            var lot = openingStock.row(c, new CsvFile.Row(row.line(), stock));
            result.put("lot_id", lot.get("id"));
            result.put("lot_number", lot.get("lot_number"));
            result.put("value", lot.get("value"));
        }
        return result;
    }

    @Override
    public void finish(Context c) {
        openingStock.finish(c);
    }
}
