package lk.dexlanka.erp.industry;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lk.dexlanka.erp.licensing.LicenceService;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.ModuleCatalog;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * V83: classifies every entry of a package version against one workspace, for the preview and (inside the apply's
 * transaction, after the tenant lock) for the apply itself, so both always agree.
 *
 * <p>An entry is matched by its code (units, items, work centers, reason codes, accounts), its name (categories), its
 * product and revision (BOMs, routings), its subject and inspection type (quality plans), its work center and title
 * (maintenance plans) or its document type (approval policies), and is then:
 *
 * <ul>
 *   <li>{@code CREATE} — missing and will be created;
 *   <li>{@code EXISTS} — already there and compatible: skipped, never changed;
 *   <li>{@code CONFLICT} — the same code with a different kind or unit: blocks the apply until excluded;
 *   <li>{@code EXCLUDED} — left out by the administrator;
 *   <li>{@code UNAVAILABLE} — needs a record that will not exist (not selected, excluded or in conflict);
 *   <li>{@code NOT_SELECTED} — its section was not selected;
 *   <li>{@code NOT_ENTITLED} — its section's module is not part of the workspace's plan (V42).
 * </ul>
 *
 * Later sections only refer to records that exist or will be created, so the apply never fails on a reference; the
 * domain commands still check every rule again (an inactive unit, for example) and any failure rolls the whole apply
 * back.
 */
@Component
class PackagePlanner {
    static final String CREATE = "CREATE";
    static final String EXISTS = "EXISTS";
    static final String CONFLICT = "CONFLICT";
    static final String EXCLUDED = "EXCLUDED";
    static final String UNAVAILABLE = "UNAVAILABLE";
    static final String NOT_SELECTED = "NOT_SELECTED";
    static final String NOT_ENTITLED = "NOT_ENTITLED";
    static final List<String> STATUSES =
            List.of(CREATE, EXISTS, CONFLICT, EXCLUDED, UNAVAILABLE, NOT_SELECTED, NOT_ENTITLED);
    /** Marks a reference to a record the apply creates (its id is known only once created). */
    static final String PENDING = "+";

    private final Store s;
    private final ModuleCatalog modules;
    private final Entitlements entitlements;
    private final LicenceService licences;

    PackagePlanner(Store s, ModuleCatalog modules, Entitlements entitlements, LicenceService licences) {
        this.s = s;
        this.modules = modules;
        this.entitlements = entitlements;
        this.licences = licences;
    }

    /** What the administrator chose: sections (empty = all), work-center mapping and excluded entry keys. */
    record Options(Set<Section> sections, Map<String, String> workCenters, Set<String> exclude) {
        static Options of(List<String> sections, Map<String, String> workCenters, Collection<String> exclude) {
            var chosen = new LinkedHashSet<Section>();
            if (sections != null)
                for (String name : sections) {
                    try {
                        chosen.add(Section.valueOf(name.strip()));
                    } catch (IllegalArgumentException e) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown package section " + name);
                    }
                }
            var map = new LinkedHashMap<String, String>();
            if (workCenters != null) workCenters.forEach((k, v) -> map.put(k.strip(), v.strip()));
            var excluded = new LinkedHashSet<String>();
            if (exclude != null) exclude.forEach(e -> excluded.add(e.strip()));
            return new Options(chosen, map, excluded);
        }

        /** Every section when none is named, except the opt-in TAXES (V133), which only a named choice applies. */
        boolean selected(Section section) {
            return sections.isEmpty() ? !section.optIn : sections.contains(section);
        }

        /** The sections an apply records: the named ones, or every section except the opt-in ones. */
        List<Section> effective() {
            if (!sections.isEmpty()) return List.copyOf(sections);
            return java.util.Arrays.stream(Section.values())
                    .filter(x -> !x.optIn)
                    .toList();
        }
    }

    /** One classified entry. {@code template} is the package record; {@code existingId} the matched record. */
    static final class Entry {
        final Section section;
        final String code;
        final String name;
        final String detail;
        final Object template;
        String status;
        String reason;
        String existingId;
        String existingLabel;

        Entry(Section section, String code, String name, String detail, Object template) {
            this.section = section;
            this.code = code;
            this.name = name;
            this.detail = detail;
            this.template = template;
        }

        String key() {
            return section.name() + ":" + code;
        }

        Map<String, Object> toMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("section", section.name());
            m.put("key", key());
            m.put("code", code);
            m.put("name", name);
            m.put("detail", detail);
            m.put("status", status);
            m.put("reason", reason);
            m.put("existing_id", existingId);
            m.put("existing_label", existingLabel);
            return m;
        }
    }

    /** A template work-center type and the work center it maps to ({@code machineId} null = a new one). */
    record WorkCenterChoice(
            PackageDefinition.WorkCenterType type, String mapping, String machineId, String machineLabel) {}

    /** The classification of one package version for one workspace. */
    static final class Plan {
        final PackageCatalog.Loaded loaded;
        final Options options;
        final List<Entry> entries = new ArrayList<>();
        final Map<Section, String> sectionModules = new EnumMap<>(Section.class);
        final Map<Section, Boolean> entitled = new EnumMap<>(Section.class);
        final Map<String, WorkCenterChoice> workCenters = new LinkedHashMap<>();
        final List<Map<String, Object>> machines = new ArrayList<>();
        /** Resolved references: "KIND:code" → existing id, or {@link #PENDING} for a record this apply creates. */
        final Map<String, String> refs = new HashMap<>();

        boolean licenceReadOnly;
        boolean subscriptionReadOnly;

        Plan(PackageCatalog.Loaded loaded, Options options) {
            this.loaded = loaded;
            this.options = options;
        }

        PackageDefinition definition() {
            return loaded.definition();
        }

        List<Entry> with(String status) {
            return entries.stream().filter(e -> e.status.equals(status)).toList();
        }

        List<Entry> conflicts() {
            return with(CONFLICT);
        }

        int creates() {
            return with(CREATE).size();
        }

        boolean readOnly() {
            return licenceReadOnly || subscriptionReadOnly;
        }

        List<String> blockers() {
            var out = new ArrayList<String>();
            if (licenceReadOnly)
                out.add("The workspace is read-only (licence): nothing can be applied until the licence is renewed");
            if (subscriptionReadOnly)
                out.add("The workspace is read-only (subscription trial ended): nothing can be applied");
            var conflicts = conflicts();
            if (!conflicts.isEmpty())
                out.add(conflicts.size() + (conflicts.size() == 1 ? " conflict blocks" : " conflicts block")
                        + " the apply; exclude "
                        + (conflicts.size() == 1 ? "it" : "them") + " first: "
                        + conflicts.stream().limit(5).map(Entry::key).collect(Collectors.joining(", "))
                        + (conflicts.size() > 5 ? ", …" : ""));
            if (creates() == 0) out.add("Nothing to add: every selected entry already exists or is skipped");
            return out;
        }

        Map<String, Object> counts(Section section) {
            var m = new LinkedHashMap<String, Object>();
            for (String st : STATUSES) m.put(st, 0);
            for (var e : entries)
                if (section == null || e.section == section) m.merge(e.status, 1, (a, b) -> (int) a + (int) b);
            return m;
        }

        Map<String, Object> toMap(List<Map<String, Object>> history) {
            var d = definition();
            var out = new LinkedHashMap<String, Object>();
            out.put("package", PackageViews.header(loaded));
            out.put("readOnly", readOnly());
            var sections = new ArrayList<Map<String, Object>>();
            for (Section section : Section.values()) {
                long total = entries.stream().filter(e -> e.section == section).count();
                if (total == 0) continue;
                var m = new LinkedHashMap<String, Object>();
                m.put("section", section.name());
                m.put("label", section.label);
                m.put("module", sectionModules.get(section));
                m.put("entitled", entitled.get(section));
                m.put("selected", options.selected(section));
                m.put("total", total);
                m.put("counts", counts(section));
                sections.add(m);
            }
            out.put("sections", sections);
            var choices = new ArrayList<Map<String, Object>>();
            for (var c : workCenters.values()) {
                var m = new LinkedHashMap<String, Object>();
                m.put("type", c.type().type());
                m.put("kind", c.type().kind());
                m.put("name", c.type().name());
                m.put("code", c.type().code());
                m.put("mapping", c.mapping());
                m.put("machine_id", c.machineId());
                m.put("machine_label", c.machineLabel());
                choices.add(m);
            }
            out.put("workCenters", choices);
            out.put("machines", machines);
            out.put("entries", entries.stream().map(Entry::toMap).toList());
            out.put("totals", counts(null));
            out.put("blockers", blockers());
            out.put("canApply", blockers().isEmpty());
            out.put("history", history);
            if (d.disclaimer() != null) out.put("disclaimer", d.disclaimer());
            return out;
        }
    }

    // ------------------------------------------------------------------ planning

    /** Classifies {@code loaded} for the tenant. Runs inside the caller's transaction (read-only snapshot or the apply). */
    Plan plan(String tenant, PackageCatalog.Loaded loaded, Options options) {
        var plan = new Plan(loaded, options);
        var d = plan.definition();
        var entitlement = entitlements.of(tenant);
        plan.licenceReadOnly = licences.readOnly(tenant);
        plan.subscriptionReadOnly = entitlement.readOnly();
        for (Section section : Section.values()) {
            String module = modules.moduleFor(section.path)
                    .map(ModuleCatalog.Module::code)
                    .orElse(ModuleCatalog.CORE);
            plan.sectionModules.put(section, module);
            plan.entitled.put(section, entitlement.includes(module));
        }
        var known = new HashSet<String>();
        d.workCenterTypes().forEach(w -> known.add(w.type()));
        for (String type : options.workCenters().keySet())
            require(known.contains(type), "Unknown work-center type " + type + " in this package version");
        new Run(tenant, plan).run();
        return plan;
    }

    /** One planning pass: loads what the workspace has, then classifies section by section. */
    private final class Run {
        private final String tenant;
        private final Plan plan;
        private final PackageDefinition d;
        private final Map<String, Entry> byKey = new HashMap<>();

        Run(String tenant, Plan plan) {
            this.tenant = tenant;
            this.plan = plan;
            this.d = plan.definition();
        }

        void run() {
            units();
            categories();
            taxes();
            items();
            prices();
            reorderRules();
            till();
            expiryAlerts();
            workCenters();
            reasonCodes();
            boms();
            routings();
            qualityPlans();
            maintenancePlans();
            accounts();
            approvalPolicies();
            shopProfile();
        }

        // ---- sections

        private void units() {
            var existing = index(
                    s.list("SELECT code,name,kind,active FROM units WHERE tenant_id=?", tenant),
                    r -> str(r, "code").toLowerCase(Locale.ROOT));
            for (var u : d.units()) {
                var e = new Entry(Section.UNITS, u.code(), u.name(), u.kind().toLowerCase(Locale.ROOT), u);
                var row = existing.get(u.code().toLowerCase(Locale.ROOT));
                if (row == null) raw(e, CREATE, null);
                else if (str(row, "kind").equals(u.kind()))
                    exists(e, str(row, "code"), str(row, "code") + " " + str(row, "name"));
                else
                    raw(
                            e,
                            CONFLICT,
                            "Unit " + str(row, "code") + " already exists as a " + kind(str(row, "kind"))
                                    + " unit; the package needs a " + kind(u.kind()) + " unit");
                finish(e, "UNIT:" + u.code().toLowerCase(Locale.ROOT));
            }
            // Standard units the package does not define: usable when the workspace has them.
            var defined = d.units().stream()
                    .map(u -> u.code().toLowerCase(Locale.ROOT))
                    .collect(Collectors.toSet());
            for (var row : existing.values()) {
                String code = str(row, "code").toLowerCase(Locale.ROOT);
                if (!defined.contains(code)) plan.refs.put("UNIT:" + code, str(row, "code"));
            }
        }

        private void categories() {
            var existing = index(
                    s.list("SELECT id,name FROM item_categories WHERE tenant_id=?", tenant),
                    r -> str(r, "name").toLowerCase(Locale.ROOT));
            for (var c : d.categories()) {
                var e = new Entry(
                        Section.CATEGORIES,
                        c.name(),
                        c.name(),
                        c.parent() == null ? "Top-level category" : "Under " + c.parent(),
                        c);
                var row = existing.get(c.name().toLowerCase(Locale.ROOT));
                if (row != null) exists(e, str(row, "id"), str(row, "name"));
                else if (c.parent() != null && !usable("CATEGORY:" + c.parent().toLowerCase(Locale.ROOT)))
                    raw(e, UNAVAILABLE, needs("category " + c.parent(), "CATEGORIES:" + c.parent()));
                else raw(e, CREATE, null);
                finish(e, "CATEGORY:" + c.name().toLowerCase(Locale.ROOT));
            }
        }

        private void items() {
            var codes = d.items().stream()
                    .map(i -> i.code().toLowerCase(Locale.ROOT))
                    .toList();
            var existing = index(
                    codes.isEmpty()
                            ? List.of()
                            : s.list(
                                    "SELECT id,sku,name,type,uom FROM items WHERE tenant_id=? AND lower(sku) IN ("
                                            + marks(codes.size()) + ")",
                                    args(tenant, codes)),
                    r -> str(r, "sku").toLowerCase(Locale.ROOT));
            for (var it : d.items()) {
                var e = new Entry(
                        Section.ITEMS,
                        it.code(),
                        it.name(),
                        label(it.type()) + " · " + it.unit() + (it.category() == null ? "" : " · " + it.category())
                                + shopDetail(it),
                        it);
                var row = existing.get(it.code().toLowerCase(Locale.ROOT));
                if (row != null) {
                    if (str(row, "type").equals(it.type()) && str(row, "uom").equalsIgnoreCase(it.unit()))
                        exists(e, str(row, "id"), str(row, "sku") + " " + str(row, "name"));
                    else
                        raw(
                                e,
                                CONFLICT,
                                "Item " + str(row, "sku") + " already exists as " + label(str(row, "type"))
                                        + " in " + str(row, "uom") + "; the package expects " + label(it.type())
                                        + " in "
                                        + it.unit());
                } else if (!usable("UNIT:" + it.unit().toLowerCase(Locale.ROOT)))
                    raw(e, UNAVAILABLE, needs("unit " + it.unit(), "UNITS:" + it.unit()));
                else if (it.category() != null
                        && !usable("CATEGORY:" + it.category().toLowerCase(Locale.ROOT)))
                    raw(e, UNAVAILABLE, needs("category " + it.category(), "CATEGORIES:" + it.category()));
                else raw(e, CREATE, null);
                finish(e, "ITEM:" + it.code());
            }
        }

        // ---- V133 shop sections

        /** The opt-in Sri Lanka VAT and SSCL codes: the regime version the shop pack names. */
        private void taxes() {
            var shop = d.shop();
            if (shop == null || shop.taxRegimeVersion() == null) return;
            String version = shop.taxRegimeVersion();
            var e = new Entry(
                    Section.TAXES,
                    "LK-" + version,
                    "Sri Lanka VAT and SSCL codes",
                    "VAT standard 18 %, zero-rated, exempt and the SSCL levy code of regime version " + version
                            + "; prices at the till include VAT. Only for a VAT-registered shop",
                    shop);
            var rows = s.list(
                    "SELECT regime,regime_version FROM tax_settings WHERE tenant_id=? AND in_company(tax_settings.company_id)",
                    tenant);
            String regime = rows.isEmpty() ? null : (String) rows.getFirst().get("regime");
            String applied = rows.isEmpty() ? null : (String) rows.getFirst().get("regime_version");
            if (regime == null) raw(e, CREATE, null);
            else if (!"LK".equals(regime))
                raw(
                        e,
                        CONFLICT,
                        "Your workspace follows the " + regime + " tax regime; Sri Lanka codes cannot be added");
            else if (applied != null && applied.compareTo(version) >= 0) {
                exists(e, "LK", "Sri Lanka VAT " + applied);
                e.reason = "Your workspace already follows Sri Lanka VAT version " + applied + "; its codes are kept";
            } else raw(e, CREATE, null);
            finish(e, null);
        }

        private void prices() {
            if (!d.isShop()) return;
            var priced = new java.util.HashSet<String>();
            for (var r : s.list("""
                    SELECT DISTINCT item_id FROM pos_price_entries WHERE tenant_id=? AND kind='ITEM' AND active
                      AND register_id IS NULL AND branch_id IS NULL AND (effective_to IS NULL OR effective_to >= CURRENT_DATE)""", tenant)) priced.add(str(r, "item_id"));
            var inactive = new java.util.HashSet<String>();
            for (var r : s.list("SELECT id FROM items WHERE tenant_id=? AND NOT active", tenant))
                inactive.add(str(r, "id"));
            for (var it : d.items()) {
                if (it.salePrice() == null) continue;
                var e = new Entry(
                        Section.PRICES,
                        it.code(),
                        it.name(),
                        "Rs. "
                                + it.salePrice()
                                        .setScale(2, java.math.RoundingMode.HALF_UP)
                                        .toPlainString() + " at every till"
                                + (it.till() == null ? "" : " · quick key " + it.till()),
                        it);
                var item = byKey.get("ITEMS:" + it.code());
                if (EXISTS.equals(item.status)) {
                    if (priced.contains(item.existingId)) {
                        exists(e, item.existingId, item.existingLabel);
                        e.reason = "The product already has a till price; it is kept";
                    } else if (!inactive.contains(item.existingId)) raw(e, CREATE, null);
                    else {
                        exists(e, item.existingId, item.existingLabel);
                        e.reason = "The product is inactive (a removed sample); it is not priced again";
                    }
                } else if (CREATE.equals(item.status)) raw(e, CREATE, null);
                else raw(e, UNAVAILABLE, needs("product " + it.code(), "ITEMS:" + it.code()));
                finish(e, null);
            }
        }

        private void reorderRules() {
            if (!d.isShop()) return;
            for (var it : d.items()) {
                if (!it.hasReorderRule()) continue;
                var parts = new ArrayList<String>();
                if (it.reorderLevel() != null) parts.add("safety stock " + plain(it.reorderLevel()));
                if (it.reorderPoint() != null) parts.add("reorder at " + plain(it.reorderPoint()));
                if (it.reorderQuantity() != null) parts.add("order " + plain(it.reorderQuantity()));
                var e = new Entry(
                        Section.REORDER_RULES, it.code(), it.name(), String.join(" · ", parts) + " " + it.unit(), it);
                var item = byKey.get("ITEMS:" + it.code());
                if (CREATE.equals(item.status)) raw(e, CREATE, null);
                else if (EXISTS.equals(item.status)) {
                    exists(e, item.existingId, item.existingLabel);
                    e.reason = "The product already exists; its own reorder levels are kept";
                } else raw(e, UNAVAILABLE, needs("product " + it.code(), "ITEMS:" + it.code()));
                finish(e, null);
            }
        }

        /** The first till, with the pack's receipt texts, when the workspace has none. */
        private void till() {
            var shop = d.shop();
            if (shop == null || shop.receipt() == null) return;
            var e = new Entry(
                    Section.TILL,
                    TILL_CODE,
                    "Main till",
                    "Receipt header and footer of the shop, cash and card payments"
                            + (shop.receipt().maxDiscountPct() == null
                                    ? ""
                                    : ", cashier discounts up to "
                                            + plain(shop.receipt().maxDiscountPct()) + " %"),
                    shop.receipt());
            var registers =
                    s.list("SELECT id,code,name FROM pos_registers WHERE tenant_id=? ORDER BY code,id LIMIT 1", tenant);
            if (!registers.isEmpty()) {
                var r = registers.getFirst();
                exists(e, str(r, "id"), str(r, "code") + " " + str(r, "name"));
                e.reason = "You already have till " + str(r, "code") + "; its receipt texts are kept";
            } else if (shopWarehouse(tenant) == null)
                raw(e, UNAVAILABLE, "Needs an active warehouse for the shop's stock");
            else raw(e, CREATE, null);
            finish(e, null);
        }

        private void expiryAlerts() {
            var shop = d.shop();
            if (shop == null) return;
            var own = new java.util.HashSet<String>();
            for (var r : s.list("SELECT category_id FROM waste_expiry_days WHERE tenant_id=?", tenant))
                own.add(str(r, "category_id"));
            for (var x : shop.expiryAlerts()) {
                var e = new Entry(
                        Section.EXPIRY_ALERTS,
                        x.category(),
                        x.category(),
                        "Alert " + x.days() + (x.days() == 1 ? " day" : " days") + " before the expiry date",
                        x);
                var category = byKey.get("CATEGORIES:" + x.category());
                if (category != null && EXISTS.equals(category.status) && own.contains(category.existingId)) {
                    exists(e, category.existingId, category.existingLabel);
                    e.reason = "The category already has its own alert window; it is kept";
                } else if (usable("CATEGORY:" + x.category().toLowerCase(Locale.ROOT))) raw(e, CREATE, null);
                else raw(e, UNAVAILABLE, needs("category " + x.category(), "CATEGORIES:" + x.category()));
                finish(e, null);
            }
        }

        private void shopProfile() {
            var shop = d.shop();
            if (shop == null) return;
            var on = shop.features().stream()
                    .map(f -> lk.dexlanka.erp.platform.ShopFeatures.FEATURES.stream()
                            .filter(x -> x.code().equals(f))
                            .findFirst()
                            .orElseThrow()
                            .label())
                    .toList();
            var e = new Entry(
                    Section.SHOP_PROFILE,
                    shop.type(),
                    d.name(),
                    (on.isEmpty() ? "No extra shop pages" : "Pages: " + String.join(", ", on)) + " · "
                            + shop.overviewCards().size() + " overview cards · team "
                            + shop.roles().stream()
                                    .map(PackageDefinition.Role::label)
                                    .collect(Collectors.joining(", ")),
                    shop);
            var rows = s.list("SELECT package_name FROM shop_profiles WHERE tenant_id=?", tenant);
            if (!rows.isEmpty()) {
                exists(e, tenant, str(rows.getFirst(), "package_name"));
                e.reason = "Your shop is set up as " + str(rows.getFirst(), "package_name")
                        + "; its pages, overview and roles are kept (change them on the Shop type screen)";
            } else raw(e, CREATE, null);
            finish(e, null);
        }

        private void workCenters() {
            var machines =
                    s.list("SELECT id,code,name,kind,status FROM machines WHERE tenant_id=? ORDER BY code,id", tenant);
            for (var m : machines) {
                var view = new LinkedHashMap<String, Object>();
                view.put("id", m.get("id"));
                view.put("code", m.get("code"));
                view.put("name", m.get("name"));
                view.put("kind", m.get("kind"));
                plan.machines.add(view);
            }
            for (var w : d.workCenterTypes()) {
                var e = new Entry(Section.WORK_CENTERS, w.type(), w.name(), w.kind(), w);
                String requested = plan.options.workCenters().get(w.type());
                Map<String, Object> byCode = machines.stream()
                        .filter(m -> str(m, "code").equalsIgnoreCase(w.code()))
                        .findFirst()
                        .orElse(null);
                Map<String, Object> mapped = null;
                String mapping;
                if (requested != null && !requested.equals(IndustryCommands.NEW)) {
                    mapped = machines.stream()
                            .filter(m -> str(m, "id").equals(requested))
                            .findFirst()
                            .orElseThrow(() -> new ResponseStatusException(
                                    HttpStatus.NOT_FOUND,
                                    "Work center for " + w.type() + " not found in your organization"));
                    mapping = str(mapped, "id");
                } else if (requested == null) {
                    // The suggestion: the template's own work center from an earlier apply, else one of the same kind.
                    mapped = byCode != null
                            ? byCode
                            : machines.stream()
                                    .filter(m -> str(m, "kind").equalsIgnoreCase(w.kind()))
                                    .findFirst()
                                    .orElse(null);
                    mapping = mapped == null ? IndustryCommands.NEW : str(mapped, "id");
                } else mapping = IndustryCommands.NEW;
                if (mapped == null && byCode != null) {
                    // NEW, but the template's code is taken: reuse it when it is the same kind of work center.
                    if (str(byCode, "kind").equalsIgnoreCase(w.kind())) mapped = byCode;
                    else
                        raw(
                                e,
                                CONFLICT,
                                "Work center " + str(byCode, "code") + " already exists as " + str(byCode, "kind")
                                        + "; map " + w.type() + " to an existing work center instead");
                }
                if (e.status == null) {
                    if (mapped != null) {
                        exists(e, str(mapped, "id"), str(mapped, "code") + " " + str(mapped, "name"));
                        e.reason = "Mapped to " + e.existingLabel;
                    } else raw(e, CREATE, null);
                }
                finish(e, "WORK_CENTER:" + w.type());
                plan.workCenters.put(
                        w.type(),
                        new WorkCenterChoice(
                                w,
                                mapping,
                                mapped == null ? null : str(mapped, "id"),
                                mapped == null ? null : e.existingLabel));
            }
        }

        private void reasonCodes() {
            var existing =
                    index(s.list("SELECT code,name FROM defect_codes WHERE tenant_id=?", tenant), r -> str(r, "code"));
            for (var r : d.reasonCodes()) {
                var e = new Entry(Section.REASON_CODES, r.code(), r.name(), "Scrap / defect reason", r);
                var row = existing.get(r.code());
                if (row != null) exists(e, str(row, "code"), str(row, "code") + " " + str(row, "name"));
                else raw(e, CREATE, null);
                finish(e, "DEFECT:" + r.code());
            }
            for (var r : d.downtimeReasons()) {
                var e = new Entry(Section.REASON_CODES, r.code(), r.name(), "Downtime reason", r);
                exists(e, r.category(), label(r.category()));
                e.reason = "Downtime reasons are built in: record it as " + label(r.category());
                finish(e, null);
            }
        }

        private void boms() {
            var existing = index(
                    s.list(
                            "SELECT b.id,i.sku,b.revision,b.status FROM boms b JOIN items i ON i.tenant_id=b.tenant_id AND i.id=b.product_id WHERE b.tenant_id=? AND i.sku LIKE ?",
                            tenant,
                            d.codePrefix() + "%"),
                    r -> str(r, "sku").toLowerCase(Locale.ROOT) + "@"
                            + str(r, "revision").toLowerCase(Locale.ROOT));
            for (var b : d.boms()) {
                var e = new Entry(
                        Section.BOMS,
                        b.product() + "@" + b.revision(),
                        b.product() + " revision " + b.revision(),
                        b.lines().size() + " components · output "
                                + b.outputQuantity().stripTrailingZeros().toPlainString(),
                        b);
                var row = existing.get(b.product().toLowerCase(Locale.ROOT) + "@"
                        + b.revision().toLowerCase(Locale.ROOT));
                var missing = new ArrayList<String>();
                if (!usable("ITEM:" + b.product())) missing.add(b.product());
                for (var l : b.lines()) if (!usable("ITEM:" + l.item())) missing.add(l.item());
                if (row != null)
                    exists(
                            e,
                            str(row, "id"),
                            b.product() + " revision " + str(row, "revision") + " ("
                                    + str(row, "status").toLowerCase(Locale.ROOT) + ")");
                else if (!missing.isEmpty()) raw(e, UNAVAILABLE, needsItems(missing));
                else raw(e, CREATE, null);
                finish(e, null);
            }
        }

        private void routings() {
            var existing = index(
                    s.list(
                            "SELECT r.id,r.number,i.sku,r.revision,r.status FROM routings r JOIN items i ON i.tenant_id=r.tenant_id AND i.id=r.product_id WHERE r.tenant_id=? AND i.sku LIKE ?",
                            tenant,
                            d.codePrefix() + "%"),
                    r -> str(r, "sku").toLowerCase(Locale.ROOT) + "@"
                            + str(r, "revision").toLowerCase(Locale.ROOT));
            for (var r : d.routings()) {
                var e = new Entry(
                        Section.ROUTINGS,
                        r.product() + "@" + r.revision(),
                        r.product() + " revision " + r.revision(),
                        r.operations().size() + " operations",
                        r);
                var row = existing.get(r.product().toLowerCase(Locale.ROOT) + "@"
                        + r.revision().toLowerCase(Locale.ROOT));
                var missingItems = usable("ITEM:" + r.product()) ? List.<String>of() : List.of(r.product());
                var missingTypes = r.operations().stream()
                        .map(PackageDefinition.Operation::workCenterType)
                        .filter(t -> !usable("WORK_CENTER:" + t))
                        .distinct()
                        .toList();
                if (row != null)
                    exists(
                            e,
                            str(row, "id"),
                            str(row, "number") + " (" + str(row, "status").toLowerCase(Locale.ROOT) + ")");
                else if (!missingItems.isEmpty()) raw(e, UNAVAILABLE, needsItems(missingItems));
                else if (!missingTypes.isEmpty())
                    raw(
                            e,
                            UNAVAILABLE,
                            "Needs a work center for " + String.join(", ", missingTypes)
                                    + " (map it to an existing work center or select Work centers)");
                else raw(e, CREATE, null);
                finish(e, null);
            }
        }

        private void qualityPlans() {
            var active = s.list(
                    "SELECT id,number,name,inspection_type,item_id,category_id FROM inspection_plans WHERE tenant_id=? AND active",
                    tenant);
            for (var q : d.qualityPlans()) {
                String subject = q.item() != null ? q.item() : "category " + q.category();
                var e = new Entry(
                        Section.QUALITY_PLANS,
                        q.code(),
                        q.name(),
                        label(q.inspectionType()) + " inspection of " + subject + " · "
                                + q.characteristics().size() + " characteristics",
                        q);
                String ref = q.item() != null
                        ? "ITEM:" + q.item()
                        : "CATEGORY:" + q.category().toLowerCase(Locale.ROOT);
                String subjectId = plan.refs.get(ref);
                var missingDefects = q.characteristics().stream()
                        .map(PackageDefinition.Characteristic::defectCode)
                        .filter(c -> c != null && !usable("DEFECT:" + c))
                        .distinct()
                        .toList();
                var match = subjectId == null || subjectId.equals(PENDING)
                        ? null
                        : active.stream()
                                .filter(p -> str(p, "inspection_type").equals(q.inspectionType())
                                        && subjectId.equals(q.item() != null ? p.get("item_id") : p.get("category_id")))
                                .findFirst()
                                .orElse(null);
                if (match != null) {
                    exists(e, str(match, "id"), str(match, "number") + " " + str(match, "name"));
                    e.reason = "An active " + label(q.inspectionType()).toLowerCase(Locale.ROOT)
                            + " plan already covers " + subject + "; it is kept";
                } else if (subjectId == null)
                    raw(
                            e,
                            UNAVAILABLE,
                            q.item() != null
                                    ? needsItems(List.of(q.item()))
                                    : needs("category " + q.category(), "CATEGORIES:" + q.category()));
                else if (!missingDefects.isEmpty())
                    raw(
                            e,
                            UNAVAILABLE,
                            "Needs reason codes " + String.join(", ", missingDefects)
                                    + " (select Scrap and downtime reasons)");
                else raw(e, CREATE, null);
                finish(e, null);
            }
        }

        private void maintenancePlans() {
            var existing = s.list("SELECT id,number,machine_id,title FROM maintenance_plans WHERE tenant_id=?", tenant);
            for (var m : d.maintenancePlans()) {
                var e = new Entry(
                        Section.MAINTENANCE_PLANS,
                        m.code(),
                        m.title(),
                        "Every " + m.intervalDays() + " days"
                                + (m.intervalHours() == null
                                        ? ""
                                        : " or "
                                                + m.intervalHours()
                                                        .stripTrailingZeros()
                                                        .toPlainString() + " run hours")
                                + " · " + m.workCenterType(),
                        m);
                String machine = plan.refs.get("WORK_CENTER:" + m.workCenterType());
                var match = machine == null || machine.equals(PENDING)
                        ? null
                        : existing.stream()
                                .filter(p -> machine.equals(p.get("machine_id"))
                                        && str(p, "title").equalsIgnoreCase(m.title()))
                                .findFirst()
                                .orElse(null);
                if (match != null) exists(e, str(match, "id"), str(match, "number") + " " + str(match, "title"));
                else if (machine == null)
                    raw(
                            e,
                            UNAVAILABLE,
                            "Needs a work center for " + m.workCenterType()
                                    + " (map it to an existing work center or select Work centers)");
                else raw(e, CREATE, null);
                finish(e, null);
            }
        }

        private void accounts() {
            var existing = index(
                    s.list("SELECT id,code,name,type,postable,active FROM gl_accounts WHERE tenant_id=?", tenant),
                    r -> str(r, "code"));
            for (var a : d.accounts()) {
                var e = new Entry(Section.ACCOUNTS, a.code(), a.name(), label(a.type()) + " under " + a.parent(), a);
                var row = existing.get(a.code());
                var parent = existing.get(a.parent());
                if (row != null) {
                    if (str(row, "type").equals(a.type()))
                        exists(e, str(row, "id"), str(row, "code") + " " + str(row, "name"));
                    else
                        raw(
                                e,
                                CONFLICT,
                                "Account " + a.code() + " already exists as " + label(str(row, "type"))
                                        + "; the package expects " + label(a.type()));
                } else if (parent == null
                        || Boolean.TRUE.equals(parent.get("postable"))
                        || !Boolean.TRUE.equals(parent.get("active"))
                        || !str(parent, "type").equals(a.type()))
                    raw(
                            e,
                            UNAVAILABLE,
                            "Needs the active " + label(a.type()).toLowerCase(Locale.ROOT) + " class (header account) "
                                    + a.parent() + " in your chart");
                else raw(e, CREATE, null);
                finish(e, null);
            }
        }

        private void approvalPolicies() {
            var stored = s
                    .list(
                            "SELECT document_type FROM approval_policies WHERE tenant_id=? AND in_company(approval_policies.company_id)",
                            tenant)
                    .stream()
                    .map(r -> str(r, "document_type"))
                    .collect(Collectors.toSet());
            for (var p : d.approvalPolicies()) {
                String threshold = p.amountThreshold() == null
                        ? "any amount"
                        : "above " + p.amountThreshold().stripTrailingZeros().toPlainString();
                var e = new Entry(
                        Section.APPROVAL_POLICIES,
                        p.documentType(),
                        label(p.documentType()),
                        Boolean.TRUE.equals(p.approvalRequired())
                                ? "Second approval " + threshold + " by " + String.join(", ", p.approverRoles())
                                : "No second approval",
                        p);
                if (stored.contains(p.documentType())) {
                    exists(e, p.documentType(), label(p.documentType()));
                    e.reason = "Your workspace already has its own policy; it is kept";
                } else raw(e, CREATE, null);
                finish(e, null);
            }
        }

        // ---- classification helpers

        private void raw(Entry e, String status, String reason) {
            e.status = status;
            e.reason = reason;
        }

        private void exists(Entry e, String id, String label) {
            e.status = EXISTS;
            e.existingId = id;
            e.existingLabel = label;
        }

        /** Applies plan, selection and exclusion to the raw status and records the entry's reference. */
        private void finish(Entry e, String ref) {
            String rawStatus = e.status;
            String key = e.key();
            if (!plan.entitled.get(e.section)) {
                e.reason = "Your plan does not include the " + plan.sectionModules.get(e.section) + " module"
                        + (EXISTS.equals(rawStatus) ? "; the existing record is kept" : "");
                e.status = NOT_ENTITLED;
            } else if (!plan.options.selected(e.section)) {
                if (!EXISTS.equals(rawStatus)) {
                    e.status = NOT_SELECTED;
                    e.reason = "Section not selected";
                }
            } else if ((CREATE.equals(rawStatus) || CONFLICT.equals(rawStatus))
                    && plan.options.exclude().contains(key)) {
                e.status = EXCLUDED;
                e.reason = CONFLICT.equals(rawStatus) ? "Excluded (" + e.reason + ")" : "Excluded by you";
            }
            if (ref != null) {
                // A compatible existing record stays usable whatever the selection; a new one only when it is created.
                if (EXISTS.equals(rawStatus) && e.existingId != null) plan.refs.put(ref, e.existingId);
                else if (CREATE.equals(e.status)) plan.refs.put(ref, PENDING);
                else plan.refs.remove(ref);
            }
            byKey.put(key, e);
            plan.entries.add(e);
        }

        private boolean usable(String ref) {
            return plan.refs.containsKey(ref);
        }

        private String needsItems(List<String> codes) {
            return codes.stream()
                    .map(c -> c + " (" + why(byKey.get("ITEMS:" + c)) + ")")
                    .collect(Collectors.joining(", ", "Needs item ", ""));
        }

        private String needs(String what, String key) {
            return "Needs " + what + " (" + why(byKey.get(key)) + ")";
        }

        private String why(Entry e) {
            if (e == null) return "missing";
            return switch (e.status) {
                case CONFLICT -> "in conflict";
                case EXCLUDED -> "excluded";
                case NOT_SELECTED -> "section not selected";
                case NOT_ENTITLED -> "not in your plan";
                default -> "not available";
            };
        }
    }

    // ------------------------------------------------------------------ small helpers

    private static Map<String, Map<String, Object>> index(
            List<Map<String, Object>> rows, java.util.function.Function<Map<String, Object>, String> key) {
        var out = new LinkedHashMap<String, Map<String, Object>>();
        for (var r : rows) out.putIfAbsent(key.apply(r), r);
        return out;
    }

    private static String marks(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }

    private static Object[] args(String tenant, List<String> values) {
        var out = new Object[values.size() + 1];
        out[0] = tenant;
        for (int i = 0; i < values.size(); i++) out[i + 1] = values.get(i);
        return out;
    }

    /** V133: the register code of the first till a shop pack creates. */
    static final String TILL_CODE = "MAIN";

    /** The warehouse the first till sells from: the finished-goods warehouse, else the first active one. */
    String shopWarehouse(String tenant) {
        var rows = s.list(
                "SELECT id FROM warehouses WHERE tenant_id=? AND active ORDER BY (kind='FINISHED') DESC,name,id LIMIT 1",
                tenant);
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    /** The retail part of a shop item's preview line. */
    private static String shopDetail(PackageDefinition.Item it) {
        var parts = new ArrayList<String>();
        if (it.isSample()) parts.add("sample");
        if (it.serialFormat() != null) parts.add("IMEI".equals(it.serialFormat()) ? "IMEI tracked" : "serial tracked");
        if (it.warrantyMonths() != null)
            parts.add(it.warrantyMonths() + "-month " + it.warrantyType().toLowerCase(Locale.ROOT) + " warranty");
        if (Boolean.TRUE.equals(it.prescription())) parts.add("prescription item");
        if (Boolean.TRUE.equals(it.noDiscount())) parts.add("no cashier discount");
        if (it.taxCode() != null) parts.add(it.taxCode());
        return parts.isEmpty() ? "" : " · " + String.join(" · ", parts);
    }

    private static String kind(String kind) {
        return kind.toLowerCase(Locale.ROOT);
    }

    /** {@code FINISHED_GOOD} → {@code Finished good}. */
    static String label(String code) {
        if (code == null || code.isEmpty()) return "";
        String text = code.replace('_', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    static BigDecimal zero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
