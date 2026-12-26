package lk.dexlanka.erp.industry;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * V83: the schema check of a package file, in Java (no schema library). The JSON is read strictly (unknown fields,
 * trailing content and nulls for numbers are refused) and then every field is checked: lengths and patterns that match
 * the domain commands' own validation, the code prefix, unique codes, and every reference inside the package (a BOM
 * line to a package item, a routing operation to a work-center type, a quality characteristic to a package reason code,
 * ...). All problems are collected into one {@link PackageFormatException}.
 */
final class PackageFormat {
    private PackageFormat() {}

    static final Pattern PACKAGE_CODE = Pattern.compile("[a-z][a-z0-9-]{1,39}");
    static final Pattern VERSION = Pattern.compile("(\\d{1,4})\\.(\\d{1,4})\\.(\\d{1,4})");
    static final Pattern PREFIX = Pattern.compile("PKG-[A-Z]{2,4}-");
    static final Pattern CODE = Pattern.compile("[A-Z0-9][A-Z0-9._-]{0,49}");
    static final Pattern DEFECT_CODE = Pattern.compile("[A-Z0-9][A-Z0-9_-]{0,19}");
    static final Pattern ACCOUNT_CODE = Pattern.compile("[A-Z0-9][A-Z0-9_.-]{0,39}");
    static final Pattern UNIT_CODE = Pattern.compile("[A-Za-z0-9]{1,12}");
    static final Pattern TYPE = Pattern.compile("[A-Z][A-Z0-9_]{1,39}");
    static final Set<String> UNIT_KINDS = Set.of("MASS", "VOLUME", "LENGTH", "AREA", "COUNT", "PACKAGE");
    static final Set<String> ITEM_TYPES =
            Set.of("RAW_MATERIAL", "SEMI_FINISHED", "FINISHED_GOOD", "PACKAGING", "SPARE_PART");
    /** V133: the retail item types a shop start pack (format version 2) may also use (V104). */
    static final Set<String> SHOP_ITEM_TYPES = Set.of(
            "RAW_MATERIAL",
            "SEMI_FINISHED",
            "FINISHED_GOOD",
            "PACKAGING",
            "SPARE_PART",
            "TRADING_GOOD",
            "CONSUMABLE",
            "SERVICE",
            "NON_STOCK",
            "MADE_TO_ORDER");
    /** Types without stock: no reorder levels and no serial numbers. */
    static final Set<String> UNSTOCKED_TYPES = Set.of("SERVICE", "NON_STOCK", "MADE_TO_ORDER");

    static final Set<String> STORAGE = Set.of("AMBIENT", "CHILLED", "FROZEN");
    static final Pattern SHOP_TYPE = Pattern.compile("[A-Z][A-Z_]{1,29}");
    static final Pattern TAX_CODE = Pattern.compile("[A-Z0-9][A-Z0-9_-]{0,29}");
    static final Pattern REGIME_VERSION = Pattern.compile("\\d{4}\\.\\d{1,2}");
    static final Pattern MODULE = Pattern.compile("[A-Z][A-Z_]{1,39}");
    static final Set<String> ROLES = Set.of(
            "ADMIN",
            "PLANNER",
            "WAREHOUSE",
            "OPERATOR",
            "QUALITY",
            "SALES",
            "VIEWER",
            "MAINTENANCE",
            "FINANCE",
            "HR",
            "CASHIER");
    static final Set<String> INSPECTION_TYPES = Set.of("INCOMING", "FINAL", "RETURN", "REWORK");
    static final Set<String> PRIORITIES = Set.of("NORMAL", "HIGH", "URGENT");
    static final Set<String> DOWNTIME_CATEGORIES = Set.of(
            "BREAKDOWN",
            "PLANNED_MAINTENANCE",
            "CHANGEOVER",
            "MATERIAL_SHORTAGE",
            "NO_OPERATOR",
            "QUALITY_HOLD",
            "UTILITIES",
            "OTHER");
    static final Set<String> ACCOUNT_TYPES = Set.of("ASSET", "LIABILITY", "EQUITY", "INCOME", "EXPENSE");
    static final Set<String> POLICY_TYPES = Set.of("MANUFACTURING_ORDER", "PURCHASE_ORDER", "STOCK_ADJUSTMENT");
    static final Set<String> POLICY_ROLES = Set.of("PLANNER", "WAREHOUSE", "QUALITY", "SALES", "OPERATOR");

    /** The standard units every workspace starts with (V4 {@code seed_default_units}) and their decimals. */
    static final Map<String, Integer> STANDARD_UNITS = Map.ofEntries(
            Map.entry("kg", 6),
            Map.entry("g", 3),
            Map.entry("t", 6),
            Map.entry("pcs", 0),
            Map.entry("box", 0),
            Map.entry("bag", 0),
            Map.entry("roll", 0),
            Map.entry("pallet", 0),
            Map.entry("drum", 0),
            Map.entry("l", 6),
            Map.entry("ml", 3),
            Map.entry("m", 6),
            Map.entry("cm", 3),
            Map.entry("mm", 3),
            Map.entry("m2", 6));

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    /** A package file that does not meet the format; {@code errors} lists every problem found. */
    static final class PackageFormatException extends RuntimeException {
        final List<String> errors;

        PackageFormatException(String source, List<String> errors) {
            super(source + ": " + String.join("; ", errors));
            this.errors = List.copyOf(errors);
        }
    }

    /**
     * Parses and checks one package file. {@code expectedCode} and {@code expectedVersion} come from the file's location
     * ({@code <code>/<version>.json}) and must match its content.
     */
    static PackageDefinition parse(String source, String json, String expectedCode, String expectedVersion) {
        PackageDefinition d;
        try {
            d = JSON.readValue(json, PackageDefinition.class);
        } catch (UnrecognizedPropertyException e) {
            throw new PackageFormatException(
                    source, List.of("unknown field '" + e.getPropertyName() + "' at " + path(e)));
        } catch (JsonMappingException e) {
            throw new PackageFormatException(
                    source, List.of("invalid value at " + path(e) + ": " + e.getOriginalMessage()));
        } catch (JsonProcessingException e) {
            throw new PackageFormatException(source, List.of("not valid JSON: " + e.getOriginalMessage()));
        }
        if (d == null) throw new PackageFormatException(source, List.of("the file is empty"));
        var errors = new ArrayList<String>();
        new Checker(d, errors).check(expectedCode, expectedVersion);
        if (!errors.isEmpty()) throw new PackageFormatException(source, errors);
        return d;
    }

    private static String path(JsonMappingException e) {
        var out = new StringBuilder();
        for (var ref : e.getPath()) {
            if (ref.getFieldName() != null) out.append(out.isEmpty() ? "" : ".").append(ref.getFieldName());
            else if (ref.getIndex() >= 0) out.append('[').append(ref.getIndex()).append(']');
        }
        return out.isEmpty() ? "the top level" : out.toString();
    }

    /** Compares two {@code major.minor.patch} versions numerically. */
    static int compareVersions(String a, String b) {
        var x = VERSION.matcher(a);
        var y = VERSION.matcher(b);
        if (!x.matches() || !y.matches()) return a.compareTo(b);
        for (int i = 1; i <= 3; i++) {
            int c = Integer.compare(Integer.parseInt(x.group(i)), Integer.parseInt(y.group(i)));
            if (c != 0) return c;
        }
        return 0;
    }

    private static final class Checker {
        private final PackageDefinition d;
        private final List<String> errors;
        private final Map<String, Integer> unitDecimals = new HashMap<>(STANDARD_UNITS);
        private final Map<String, PackageDefinition.Item> items = new HashMap<>();
        private final Set<String> categories = new HashSet<>();
        private final Set<String> types = new HashSet<>();
        private final Set<String> reasonCodes = new HashSet<>();
        private final Set<String> codes = new HashSet<>();

        Checker(PackageDefinition d, List<String> errors) {
            this.d = d;
            this.errors = errors;
        }

        void check(String expectedCode, String expectedVersion) {
            if (d.formatVersion() != 1 && d.formatVersion() != 2) error("formatVersion", "must be 1 or 2");
            else if (d.formatVersion() == 2 && d.shop() == null)
                error("shop", "is required in format version 2 (a shop start pack)");
            else if (d.formatVersion() == 1 && d.shop() != null) error("shop", "needs format version 2");
            if (!matches(PACKAGE_CODE, d.code())) error("code", "must be lower-case letters, digits and dashes");
            else if (expectedCode != null && !expectedCode.equals(d.code()))
                error("code", "must match the folder name " + expectedCode);
            if (!matches(VERSION, d.version())) error("version", "must be major.minor.patch, e.g. 1.0.0");
            else if (expectedVersion != null && !expectedVersion.equals(d.version()))
                error("version", "must match the file name " + expectedVersion + ".json");
            text("name", d.name(), 120, true);
            text("description", d.description(), 1000, true);
            text("disclaimer", d.disclaimer(), 1000, false);
            if (!matches(PREFIX, d.codePrefix())) error("codePrefix", "must look like PKG-XX- (two to four letters)");
            if (d.units().isEmpty()
                    && d.categories().isEmpty()
                    && d.items().isEmpty()
                    && d.reasonCodes().isEmpty()
                    && d.accounts().isEmpty()) error("the package", "has no content");
            units();
            categories();
            items();
            workCenterTypes();
            reasonCodes();
            boms();
            routings();
            qualityPlans();
            maintenancePlans();
            accounts();
            approvalPolicies();
            shop();
        }

        private void units() {
            var seen = new HashSet<String>();
            for (int i = 0; i < d.units().size(); i++) {
                var u = d.units().get(i);
                String at = "units[" + i + "]";
                if (!matches(UNIT_CODE, u.code())) {
                    error(at + ".code", "must be 1 to 12 letters or digits");
                    continue;
                }
                if (!seen.add(u.code().toLowerCase(Locale.ROOT))) error(at + ".code", u.code() + " appears twice");
                if (STANDARD_UNITS.containsKey(u.code().toLowerCase(Locale.ROOT)))
                    error(at + ".code", u.code() + " is a standard unit; do not redefine it");
                text(at + ".name", u.name(), 60, true);
                if (!UNIT_KINDS.contains(u.kind())) error(at + ".kind", "must be one of " + sorted(UNIT_KINDS));
                if (u.decimals() == null || u.decimals() < 0 || u.decimals() > 6)
                    error(at + ".decimals", "must be 0 to 6");
                if ("PACKAGE".equals(u.kind()) && u.ratio() != null)
                    error(at + ".ratio", "package units have no fixed size");
                if (u.ratio() != null && u.ratio().signum() <= 0) error(at + ".ratio", "must be positive");
                unitDecimals.put(u.code(), u.decimals() == null ? 6 : u.decimals());
            }
        }

        private void categories() {
            for (int i = 0; i < d.categories().size(); i++) {
                var c = d.categories().get(i);
                String at = "categories[" + i + "]";
                if (!text(at + ".name", c.name(), 80, true)) continue;
                if (c.parent() != null && !categories.contains(c.parent().toLowerCase(Locale.ROOT)))
                    error(at + ".parent", "must name an earlier category of the package");
                if (!categories.add(c.name().toLowerCase(Locale.ROOT)))
                    error(at + ".name", c.name() + " appears twice");
                text(at + ".description", c.description(), 400, false);
            }
        }

        private void items() {
            for (int i = 0; i < d.items().size(); i++) {
                var it = d.items().get(i);
                String at = "items[" + i + "]";
                if (!code(at + ".code", it.code(), CODE)) continue;
                items.put(it.code(), it);
                text(at + ".name", it.name(), 160, true);
                var types = d.formatVersion() == 2 ? SHOP_ITEM_TYPES : ITEM_TYPES;
                if (!types.contains(it.type())) error(at + ".type", "must be one of " + sorted(types));
                if (it.unit() == null || !unitDecimals.containsKey(it.unit()))
                    error(
                            at + ".unit",
                            "must be a package unit or a standard unit (" + sorted(STANDARD_UNITS.keySet()) + ")");
                if (it.category() != null && !categories.contains(it.category().toLowerCase(Locale.ROOT)))
                    error(at + ".category", "must name a package category");
                money(at + ".standardCost", it.standardCost(), true);
                text(at + ".description", it.description(), 2000, false);
                shopItem(at, it);
            }
        }

        /** V133: the till and retail fields of a shop item (format version 2 only). */
        private void shopItem(String at, PackageDefinition.Item it) {
            boolean retail = it.salePrice() != null
                    || it.till() != null
                    || it.sample() != null
                    || it.taxCode() != null
                    || it.hasReorderRule()
                    || it.storage() != null
                    || it.brand() != null
                    || it.serialFormat() != null
                    || it.warrantyMonths() != null
                    || it.warrantyType() != null
                    || it.prescription() != null
                    || it.noDiscount() != null;
            if (!retail) return;
            if (d.formatVersion() != 2) {
                error(at, "till and retail fields need format version 2 (a shop start pack)");
                return;
            }
            boolean stocked = !UNSTOCKED_TYPES.contains(it.type());
            if (it.salePrice() != null) {
                money(at + ".salePrice", it.salePrice(), true);
                if (it.salePrice().stripTrailingZeros().scale() > 2)
                    error(at + ".salePrice", "has more than 2 decimals");
            }
            if (it.till() != null) {
                text(at + ".till", it.till(), 40, true);
                if (it.salePrice() == null) error(at + ".till", "needs a salePrice (a quick key sells a priced item)");
            }
            if (it.taxCode() != null && !matches(TAX_CODE, it.taxCode()))
                error(at + ".taxCode", "must be a tax code such as VAT-STD or VAT-EXEMPT");
            if (it.hasReorderRule()) {
                if (!stocked) error(at, "a " + it.type() + " item keeps no reorder levels");
                if (it.reorderLevel() != null) money(at + ".reorderLevel", it.reorderLevel(), true);
                if (it.reorderQuantity() != null) money(at + ".reorderQuantity", it.reorderQuantity(), true);
                if (it.reorderPoint() != null) {
                    money(at + ".reorderPoint", it.reorderPoint(), true);
                    if (it.reorderLevel() != null && it.reorderPoint().compareTo(it.reorderLevel()) < 0)
                        error(at + ".reorderPoint", "must be at least the reorderLevel");
                }
                for (var v : new BigDecimal[] {it.reorderLevel(), it.reorderQuantity(), it.reorderPoint()})
                    if (v != null && it.unit() != null) precision(at, it.unit(), v);
            }
            if (it.storage() != null && !STORAGE.contains(it.storage()))
                error(at + ".storage", "must be one of " + sorted(STORAGE));
            text(at + ".brand", it.brand(), 80, false);
            if (it.serialFormat() != null) {
                if (!Set.of("ANY", "IMEI").contains(it.serialFormat()))
                    error(at + ".serialFormat", "must be ANY or IMEI");
                if (!stocked) error(at + ".serialFormat", "only stocked items track serial numbers");
                Integer decimals = it.unit() == null ? null : unitDecimals.get(it.unit());
                if (decimals == null || decimals != 0)
                    error(at + ".serialFormat", "needs a whole count unit such as pcs");
            }
            if ((it.warrantyMonths() == null) != (it.warrantyType() == null))
                error(at + ".warrantyMonths", "give both warrantyMonths and warrantyType, or neither");
            if (it.warrantyMonths() != null && (it.warrantyMonths() < 1 || it.warrantyMonths() > 120))
                error(at + ".warrantyMonths", "must be 1 to 120");
            if (it.warrantyType() != null && !Set.of("MANUFACTURER", "SELLER").contains(it.warrantyType()))
                error(at + ".warrantyType", "must be MANUFACTURER or SELLER");
            if (it.warrantyMonths() != null && it.serialFormat() == null)
                error(at + ".warrantyMonths", "a warranty is registered per serial: give a serialFormat too");
        }

        /** V133: the shop block of a start pack. */
        private void shop() {
            var shop = d.shop();
            if (shop == null) return;
            if (!matches(SHOP_TYPE, shop.type())) error("shop.type", "must be upper-case letters and _ (e.g. GROCERY)");
            text("shop.tagline", shop.tagline(), 200, true);
            var features = new HashSet<String>();
            for (String f : shop.features()) {
                if (!lk.dexlanka.erp.platform.ShopFeatures.known(f))
                    error("shop.features", f + " is not a shop feature");
                if (!features.add(f)) error("shop.features", f + " appears twice");
            }
            for (String m : shop.modules()) if (!matches(MODULE, m)) error("shop.modules", m + " is not a module code");
            var cards = new HashSet<String>();
            for (String c : shop.overviewCards()) {
                if (!lk.dexlanka.erp.platform.ShopFeatures.OVERVIEW_CARDS.contains(c))
                    error("shop.overviewCards", c + " is not an overview card");
                if (!cards.add(c)) error("shop.overviewCards", c + " appears twice");
            }
            if (shop.overviewCards().isEmpty()) error("shop.overviewCards", "must list at least one card");
            if (shop.receipt() != null) {
                text("shop.receipt.header", shop.receipt().header(), 400, false);
                text("shop.receipt.footer", shop.receipt().footer(), 400, false);
                var pct = shop.receipt().maxDiscountPct();
                if (pct != null && (pct.signum() < 0 || pct.compareTo(BigDecimal.valueOf(100)) > 0))
                    error("shop.receipt.maxDiscountPct", "must be 0 to 100");
            }
            var keys = new HashSet<String>();
            for (int i = 0; i < shop.roles().size(); i++) {
                var r = shop.roles().get(i);
                String at = "shop.roles[" + i + "]";
                if (!matches(SHOP_TYPE, r.key())) error(at + ".key", "must be upper-case letters and _");
                else if (!keys.add(r.key())) error(at + ".key", r.key() + " appears twice");
                text(at + ".label", r.label(), 40, true);
                if (!ROLES.contains(r.role())) error(at + ".role", "must be one of " + sorted(ROLES));
                text(at + ".description", r.description(), 200, true);
            }
            if (shop.roles().stream().noneMatch(r -> "ADMIN".equals(r.role())))
                error("shop.roles", "must include the owner (role ADMIN)");
            if (shop.taxRegimeVersion() != null && !matches(REGIME_VERSION, shop.taxRegimeVersion()))
                error("shop.taxRegimeVersion", "must be a Sri Lanka regime version such as 2025.1");
            var alerts = new HashSet<String>();
            for (int i = 0; i < shop.expiryAlerts().size(); i++) {
                var x = shop.expiryAlerts().get(i);
                String at = "shop.expiryAlerts[" + i + "]";
                if (x.category() == null || !categories.contains(x.category().toLowerCase(Locale.ROOT)))
                    error(at + ".category", "must name a package category");
                else if (!alerts.add(x.category().toLowerCase(Locale.ROOT)))
                    error(at + ".category", x.category() + " appears twice");
                if (x.days() == null || x.days() < 0 || x.days() > 365) error(at + ".days", "must be 0 to 365");
            }
        }

        private void workCenterTypes() {
            for (int i = 0; i < d.workCenterTypes().size(); i++) {
                var w = d.workCenterTypes().get(i);
                String at = "workCenterTypes[" + i + "]";
                if (!matches(TYPE, w.type())) error(at + ".type", "must be upper-case letters, digits and _");
                else if (!types.add(w.type())) error(at + ".type", w.type() + " appears twice");
                text(at + ".kind", w.kind(), 80, true);
                text(at + ".name", w.name(), 160, true);
                if (code(at + ".code", w.code(), CODE) && w.code().length() > 30)
                    error(at + ".code", "must be at most 30 characters");
                money(at + ".hourlyRate", w.hourlyRate(), true);
            }
        }

        private void reasonCodes() {
            for (int i = 0; i < d.reasonCodes().size(); i++) {
                var r = d.reasonCodes().get(i);
                String at = "reasonCodes[" + i + "]";
                if (!code(at + ".code", r.code(), DEFECT_CODE)) continue;
                reasonCodes.add(r.code());
                text(at + ".name", r.name(), 120, true);
                text(at + ".description", r.description(), 400, false);
            }
            for (int i = 0; i < d.downtimeReasons().size(); i++) {
                var r = d.downtimeReasons().get(i);
                String at = "downtimeReasons[" + i + "]";
                code(at + ".code", r.code(), CODE);
                text(at + ".name", r.name(), 120, true);
                if (!DOWNTIME_CATEGORIES.contains(r.category()))
                    error(
                            at + ".category",
                            "must be one of the built-in downtime reasons " + sorted(DOWNTIME_CATEGORIES));
            }
        }

        private void boms() {
            var seen = new HashSet<String>();
            for (int i = 0; i < d.boms().size(); i++) {
                var b = d.boms().get(i);
                String at = "boms[" + i + "]";
                var product = product(at + ".product", b.product());
                text(at + ".revision", b.revision(), 30, true);
                if (b.product() != null
                        && b.revision() != null
                        && !seen.add(b.product() + "@" + b.revision().toLowerCase(Locale.ROOT)))
                    error(at, "BOM " + b.product() + " " + b.revision() + " appears twice");
                if (positive(at + ".outputQuantity", b.outputQuantity())
                        && b.outputQuantity().stripTrailingZeros().scale() > 0)
                    error(at + ".outputQuantity", "must be a whole number");
                if (b.yieldFactor() == null
                        || b.yieldFactor().signum() <= 0
                        || b.yieldFactor().compareTo(BigDecimal.ONE) > 0)
                    error(at + ".yieldFactor", "must be above 0 and at most 1");
                if (b.lines() == null || b.lines().isEmpty() || b.lines().size() > 100) {
                    error(at + ".lines", "must list 1 to 100 components");
                    continue;
                }
                var components = new HashSet<String>();
                for (int j = 0; j < b.lines().size(); j++) {
                    var l = b.lines().get(j);
                    String lat = at + ".lines[" + j + "]";
                    if (l == null) {
                        error(lat, "is empty");
                        continue;
                    }
                    var item = items.get(l.item());
                    if (item == null) error(lat + ".item", "must be a package item");
                    else if ("FINISHED_GOOD".equals(item.type()) || "SPARE_PART".equals(item.type()))
                        error(lat + ".item", "finished goods and spare parts cannot be BOM components");
                    else if (product != null && l.item().equals(product.code()))
                        error(lat + ".item", "a product cannot be a component of its own BOM");
                    if (l.item() != null && !components.add(l.item()))
                        error(lat + ".item", l.item() + " appears twice");
                    if (positive(lat + ".quantity", l.quantity()) && item != null)
                        precision(lat + ".quantity", item.unit(), l.quantity());
                }
            }
        }

        private void routings() {
            var seen = new HashSet<String>();
            for (int i = 0; i < d.routings().size(); i++) {
                var r = d.routings().get(i);
                String at = "routings[" + i + "]";
                product(at + ".product", r.product());
                text(at + ".revision", r.revision(), 30, true);
                if (r.product() != null
                        && r.revision() != null
                        && !seen.add(r.product() + "@" + r.revision().toLowerCase(Locale.ROOT)))
                    error(at, "routing " + r.product() + " " + r.revision() + " appears twice");
                text(at + ".notes", r.notes(), 2000, false);
                if (r.operations() == null
                        || r.operations().isEmpty()
                        || r.operations().size() > 50) {
                    error(at + ".operations", "must list 1 to 50 operations");
                    continue;
                }
                var seqs = new HashSet<Integer>();
                for (int j = 0; j < r.operations().size(); j++) {
                    var op = r.operations().get(j);
                    String oat = at + ".operations[" + j + "]";
                    if (op == null) {
                        error(oat, "is empty");
                        continue;
                    }
                    if (op.seq() == null || op.seq() < 1 || op.seq() > 9999) error(oat + ".seq", "must be 1 to 9999");
                    else if (!seqs.add(op.seq())) error(oat + ".seq", op.seq() + " is used twice");
                    text(oat + ".name", op.name(), 120, true);
                    if (!types.contains(op.workCenterType()))
                        error(oat + ".workCenterType", "must be a package work-center type");
                    money(oat + ".setupMinutes", op.setupMinutes(), true);
                    money(oat + ".runMinutesPerUnit", op.runMinutesPerUnit(), true);
                    if (op.crewSize() == null || op.crewSize().compareTo(new BigDecimal("0.01")) < 0)
                        error(oat + ".crewSize", "must be at least 0.01");
                    text(oat + ".instructions", op.instructions(), 4000, false);
                }
            }
        }

        private void qualityPlans() {
            var subjects = new HashSet<String>();
            for (int i = 0; i < d.qualityPlans().size(); i++) {
                var q = d.qualityPlans().get(i);
                String at = "qualityPlans[" + i + "]";
                code(at + ".code", q.code(), CODE);
                text(at + ".name", q.name(), 120, true);
                if ((q.item() == null) == (q.category() == null))
                    error(at, "must name either an item or a category, not both");
                else if (q.item() != null && !items.containsKey(q.item()))
                    error(at + ".item", "must be a package item");
                else if (q.category() != null
                        && !categories.contains(q.category().toLowerCase(Locale.ROOT)))
                    error(at + ".category", "must be a package category");
                if (!INSPECTION_TYPES.contains(q.inspectionType()))
                    error(at + ".inspectionType", "must be one of " + sorted(INSPECTION_TYPES));
                else if (!subjects.add(q.inspectionType() + ":" + q.item() + ":" + q.category()))
                    error(at, "a second " + q.inspectionType() + " plan for the same subject");
                text(at + ".notes", q.notes(), 2000, false);
                if (q.characteristics() == null
                        || q.characteristics().isEmpty()
                        || q.characteristics().size() > 40) {
                    error(at + ".characteristics", "must list 1 to 40 characteristics");
                    continue;
                }
                var names = new HashSet<String>();
                for (int j = 0; j < q.characteristics().size(); j++) {
                    var c = q.characteristics().get(j);
                    String cat = at + ".characteristics[" + j + "]";
                    if (c == null) {
                        error(cat, "is empty");
                        continue;
                    }
                    if (text(cat + ".name", c.name(), 120, true)
                            && !names.add(c.name().toLowerCase(Locale.ROOT)))
                        error(cat + ".name", c.name() + " appears twice");
                    text(cat + ".unit", c.unit(), 20, false);
                    text(cat + ".method", c.method(), 200, false);
                    if (c.sampleSize() == null || c.sampleSize() < 1 || c.sampleSize() > 100000)
                        error(cat + ".sampleSize", "must be 1 to 100000");
                    if (c.critical() == null) error(cat + ".critical", "is required");
                    if (c.defectCode() != null && !reasonCodes.contains(c.defectCode()))
                        error(cat + ".defectCode", "must be a reason code of the package");
                    if ("VARIABLE".equals(c.kind())) {
                        if (c.lowerLimit() == null && c.upperLimit() == null)
                            error(cat, "a measured characteristic needs a lower or upper limit");
                        if (c.lowerLimit() != null
                                && c.upperLimit() != null
                                && c.lowerLimit().compareTo(c.upperLimit()) > 0)
                            error(cat, "the lower limit is above the upper limit");
                        if (c.nominal() != null
                                && ((c.lowerLimit() != null && c.nominal().compareTo(c.lowerLimit()) < 0)
                                        || (c.upperLimit() != null
                                                && c.nominal().compareTo(c.upperLimit()) > 0)))
                            error(cat + ".nominal", "lies outside the limits");
                        if (c.sampleSize() != null && c.sampleSize() > 20)
                            error(cat + ".sampleSize", "a measured characteristic takes at most 20 readings");
                    } else if ("ATTRIBUTE".equals(c.kind())) {
                        if (c.nominal() != null || c.lowerLimit() != null || c.upperLimit() != null)
                            error(cat, "a pass/fail check has no nominal value or limits");
                    } else error(cat + ".kind", "must be VARIABLE or ATTRIBUTE");
                }
            }
        }

        private void maintenancePlans() {
            for (int i = 0; i < d.maintenancePlans().size(); i++) {
                var m = d.maintenancePlans().get(i);
                String at = "maintenancePlans[" + i + "]";
                code(at + ".code", m.code(), CODE);
                if (!types.contains(m.workCenterType()))
                    error(at + ".workCenterType", "must be a package work-center type");
                text(at + ".title", m.title(), 160, true);
                text(at + ".description", m.description(), 2000, false);
                if (m.checklist() == null || m.checklist().size() > 40)
                    error(at + ".checklist", "must list up to 40 steps");
                else
                    for (int j = 0; j < m.checklist().size(); j++)
                        text(at + ".checklist[" + j + "]", m.checklist().get(j), 200, true);
                if (m.intervalDays() == null || m.intervalDays() < 1 || m.intervalDays() > 3650)
                    error(at + ".intervalDays", "must be 1 to 3650");
                if (m.intervalHours() != null && m.intervalHours().signum() <= 0)
                    error(at + ".intervalHours", "must be positive");
                if (m.estimatedHours() != null
                        && (m.estimatedHours().signum() <= 0
                                || m.estimatedHours().compareTo(new BigDecimal("720")) > 0))
                    error(at + ".estimatedHours", "must be above 0 and at most 720");
                if (m.priority() != null && !PRIORITIES.contains(m.priority()))
                    error(at + ".priority", "must be one of " + sorted(PRIORITIES));
                if (m.firstDueInDays() == null || m.firstDueInDays() < 0 || m.firstDueInDays() > 3650)
                    error(at + ".firstDueInDays", "must be 0 to 3650");
            }
        }

        private void accounts() {
            for (int i = 0; i < d.accounts().size(); i++) {
                var a = d.accounts().get(i);
                String at = "accounts[" + i + "]";
                if (code(at + ".code", a.code(), ACCOUNT_CODE) && a.code().length() > 40)
                    error(at + ".code", "must be at most 40 characters");
                text(at + ".name", a.name(), 120, true);
                if (!ACCOUNT_TYPES.contains(a.type())) error(at + ".type", "must be one of " + sorted(ACCOUNT_TYPES));
                if (!matches(ACCOUNT_CODE, a.parent()))
                    error(at + ".parent", "must be the code of an existing class (header account) of the chart");
                else if (d.codePrefix() != null && a.parent().startsWith(d.codePrefix()))
                    error(
                            at + ".parent",
                            "accounts go under existing classes of the chart, not under package accounts");
                text(at + ".description", a.description(), 400, false);
            }
        }

        private void approvalPolicies() {
            var seen = new HashSet<String>();
            for (int i = 0; i < d.approvalPolicies().size(); i++) {
                var p = d.approvalPolicies().get(i);
                String at = "approvalPolicies[" + i + "]";
                if (!POLICY_TYPES.contains(p.documentType()))
                    error(at + ".documentType", "must be one of " + sorted(POLICY_TYPES));
                else if (!seen.add(p.documentType())) error(at + ".documentType", p.documentType() + " appears twice");
                if (p.approvalRequired() == null) error(at + ".approvalRequired", "is required");
                if (p.amountThreshold() != null
                        && (p.amountThreshold().signum() < 0
                                || p.amountThreshold().stripTrailingZeros().scale() > 2))
                    error(at + ".amountThreshold", "must be zero or more, to the cent");
                if (p.approverRoles() == null
                        || p.approverRoles().size() > 6
                        || !POLICY_ROLES.containsAll(p.approverRoles()))
                    error(at + ".approverRoles", "must be up to six of " + sorted(POLICY_ROLES));
            }
        }

        // ------------------------------------------------------------------ helpers

        private PackageDefinition.Item product(String at, String code) {
            var item = items.get(code);
            if (item == null) error(at, "must be a package item");
            else if (!"FINISHED_GOOD".equals(item.type()) && !"SEMI_FINISHED".equals(item.type()))
                error(at, "must be a finished or semi-finished package item");
            return item;
        }

        private boolean code(String at, String value, Pattern pattern) {
            if (value == null || !pattern.matcher(value).matches()) {
                error(at, "must be upper-case letters, digits, '.', '_' or '-' (" + pattern.pattern() + ")");
                return false;
            }
            if (d.codePrefix() != null && !value.startsWith(d.codePrefix())) {
                error(at, value + " must start with the package prefix " + d.codePrefix());
                return false;
            }
            if (!codes.add(at.replaceAll("\\[\\d+]\\.code$", "") + ":" + value)) {
                error(at, value + " appears twice");
                return false;
            }
            return true;
        }

        private boolean text(String at, String value, int max, boolean required) {
            if (value == null || value.isBlank()) {
                if (required) error(at, "is required");
                return false;
            }
            if (value.length() > max) {
                error(at, "must be at most " + max + " characters");
                return false;
            }
            return true;
        }

        private void money(String at, BigDecimal value, boolean required) {
            if (value == null) {
                if (required) error(at, "is required");
            } else if (value.signum() < 0) error(at, "must be zero or more");
            else if (value.stripTrailingZeros().scale() > 6 || value.precision() - value.scale() > 12)
                error(at, "has too many digits");
        }

        private boolean positive(String at, BigDecimal value) {
            if (value == null || value.signum() <= 0) {
                error(at, "must be positive");
                return false;
            }
            return true;
        }

        private void precision(String at, String unit, BigDecimal value) {
            Integer decimals = unitDecimals.get(unit);
            if (decimals != null && value.stripTrailingZeros().scale() > decimals)
                error(at, "has more decimals than unit " + unit + " allows (" + decimals + ")");
        }

        private void error(String at, String message) {
            errors.add(at + ": " + message);
        }
    }

    private static boolean matches(Pattern p, String value) {
        return value != null && p.matcher(value).matches();
    }

    private static String sorted(Set<String> values) {
        return values.stream().sorted().collect(Collectors.joining(", "));
    }
}
