package lk.dexlanka.erp.industry;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.accounting.AccountingCommands;
import lk.dexlanka.erp.accounting.ChartService;
import lk.dexlanka.erp.admin.AdminCommands;
import lk.dexlanka.erp.admin.ApprovalPolicyService;
import lk.dexlanka.erp.catalog.CatalogCommands;
import lk.dexlanka.erp.catalog.CatalogService;
import lk.dexlanka.erp.catalog.CategoryService;
import lk.dexlanka.erp.catalog.ItemCommands;
import lk.dexlanka.erp.catalog.ItemService;
import lk.dexlanka.erp.catalog.UnitService;
import lk.dexlanka.erp.maintenance.MaintenanceCommands;
import lk.dexlanka.erp.maintenance.PlanService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.quality.InspectionPlanCommands;
import lk.dexlanka.erp.quality.InspectionPlanService;
import lk.dexlanka.erp.routing.RoutingCommands;
import lk.dexlanka.erp.routing.RoutingService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V83: applies an industry starter package version to a workspace. ADMIN only, one transaction, idempotent per key.
 *
 * <p>Every record is created through the existing public domain command (units, categories, items, work centers,
 * defect codes, BOM drafts, routing drafts, inspection plans, maintenance plans, accounts, approval policies), joining
 * this transaction with a nested idempotency key derived from the apply's key, so every domain rule, audit event and
 * database trigger applies exactly as if the administrator had entered the record by hand. BOMs and routings arrive
 * as DRAFT revisions and are never approved here. Nothing that exists is changed or deleted: an entry whose record
 * already exists is skipped, so re-applying (or applying a newer version) only adds what is missing. Any failure rolls
 * the whole apply back, including the records already created and the history row.
 *
 * <p>Deliberate cross-package calls (like the V8 CSV imports): {@code catalog}, {@code routing}, {@code quality},
 * {@code maintenance}, {@code accounting} and {@code admin} public commands, all inside this transaction.
 */
@Service
public class IndustryPackageService {
    static final String SOURCE_ADMINISTRATION = "ADMINISTRATION";
    static final String SOURCE_PROVISIONING = "PROVISIONING";

    private final Store s;
    private final PackageCatalog catalog;
    private final PackagePlanner planner;
    private final UnitService units;
    private final CategoryService categories;
    private final ItemService items;
    private final CatalogService catalogService;
    private final InspectionPlanService inspections;
    private final RoutingService routings;
    private final PlanService maintenancePlans;
    private final ChartService chart;
    private final ApprovalPolicyService policies;
    private final ShopPackSteps shop;

    IndustryPackageService(
            Store s,
            PackageCatalog catalog,
            PackagePlanner planner,
            UnitService units,
            CategoryService categories,
            ItemService items,
            CatalogService catalogService,
            InspectionPlanService inspections,
            RoutingService routings,
            PlanService maintenancePlans,
            ChartService chart,
            ApprovalPolicyService policies,
            ShopPackSteps shop) {
        this.s = s;
        this.catalog = catalog;
        this.planner = planner;
        this.units = units;
        this.categories = categories;
        this.items = items;
        this.catalogService = catalogService;
        this.inspections = inspections;
        this.routings = routings;
        this.maintenancePlans = maintenancePlans;
        this.chart = chart;
        this.policies = policies;
        this.shop = shop;
    }

    /** {@code POST /api/admin/industry-packages/{code}/versions/{version}/apply} (ADMIN). */
    @Transactional
    public Map<String, Object> apply(Actor a, String code, String version, IndustryCommands.Apply c, String key) {
        a.allow();
        var loaded = catalog.get(code, version);
        return s.once(a, key, "industry-package-apply:" + code + ":" + version, c, () -> {
            var options = PackagePlanner.Options.of(c.sections(), c.workCenters(), c.exclude());
            return run(a, loaded, options, key, SOURCE_ADMINISTRATION);
        });
    }

    /** The idempotency body of {@link #applyForProvisioning}. */
    record Provision(String packageCode, String version, List<String> sections) {}

    /**
     * <b>Provisioning hook</b> for a new workspace's first run (the V44 setup wizard and the V42 operator console may call
     * it; neither does yet). Applies {@code packageCode} at {@code version} (null = the latest) as the workspace's
     * active administrator {@code adminUserId}, with every work-center type mapped to its suggestion (an existing work
     * center of the same kind, else a new one) and every conflicting entry excluded automatically, so a fresh workspace
     * always gets the whole package and an existing one only what is missing. {@code sections} null or empty = all.
     * Joins the caller's transaction (or starts one); idempotent per {@code key} within the workspace; the history row
     * is marked {@code PROVISIONING}. Throws 404 for an unknown package, version or user, 403 for a user who is not an
     * active administrator or a read-only workspace, and 409 when nothing is left to add.
     */
    @Transactional
    public Map<String, Object> applyForProvisioning(
            String tenantId,
            String adminUserId,
            String packageCode,
            String version,
            List<String> sections,
            String key) {
        var user = s.one(
                "SELECT id,tenant_id,email,name,role,active FROM users WHERE tenant_id=? AND id=?",
                tenantId,
                adminUserId);
        if (!"ADMIN".equals(user.get("role")) || !Boolean.TRUE.equals(user.get("active")))
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Only an active administrator of the workspace can apply a package");
        var a = new Actor(str(user, "id"), str(user, "tenant_id"), str(user, "email"), str(user, "name"), "ADMIN");
        var loaded = version == null
                ? catalog.latest(packageCode)
                        .orElseThrow(() -> new ResponseStatusException(
                                HttpStatus.NOT_FOUND, "Industry package " + packageCode + " does not exist"))
                : catalog.get(packageCode, version);
        String resolved = loaded.definition().version();
        var body = new Provision(packageCode, resolved, sections == null ? List.of() : sections);
        return s.once(a, key, "industry-package-provision:" + packageCode + ":" + resolved, body, () -> {
            var first = planner.plan(a.tenant(), loaded, PackagePlanner.Options.of(sections, Map.of(), List.of()));
            var exclude =
                    first.conflicts().stream().map(PackagePlanner.Entry::key).toList();
            var options = PackagePlanner.Options.of(sections, Map.of(), exclude);
            return run(a, loaded, options, key, SOURCE_PROVISIONING);
        });
    }

    // ------------------------------------------------------------------ the apply

    private Map<String, Object> run(
            Actor a, PackageCatalog.Loaded loaded, PackagePlanner.Options options, String key, String source) {
        var plan = planner.plan(a.tenant(), loaded, options);
        if (plan.licenceReadOnly)
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Read-only: the licence does not allow changes; nothing was applied");
        if (plan.subscriptionReadOnly)
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Read-only: the workspace trial has ended; nothing was applied");
        var blockers = plan.blockers();
        require(blockers.isEmpty(), String.join(". ", blockers));
        var d = plan.definition();
        String applicationId = Store.id();
        String number = s.number(a, "IPK");
        var objects = new ArrayList<Map<String, Object>>();
        boolean profile = false;
        for (var e : plan.entries) {
            if (!PackagePlanner.CREATE.equals(e.status)) continue;
            String nested = nestedKey(key, e.key());
            String id;
            String label = e.code + " " + e.name;
            String status = null;
            boolean sample = false;
            switch (e.section) {
                case UNITS -> {
                    var u = (PackageDefinition.Unit) e.template;
                    id = str(
                            units.create(
                                    a,
                                    new ItemCommands.Unit(u.code(), u.name(), u.kind(), u.decimals(), u.ratio()),
                                    nested),
                            "code");
                    plan.refs.put("UNIT:" + u.code().toLowerCase(Locale.ROOT), id);
                }
                case CATEGORIES -> {
                    var c = (PackageDefinition.Category) e.template;
                    String parent = c.parent() == null
                            ? null
                            : ref(plan, "CATEGORY:" + c.parent().toLowerCase(Locale.ROOT));
                    id = str(
                            categories.create(a, new ItemCommands.Category(c.name(), parent, c.description()), nested),
                            "id");
                    plan.refs.put("CATEGORY:" + c.name().toLowerCase(Locale.ROOT), id);
                    label = c.name();
                }
                case ITEMS -> {
                    var it = (PackageDefinition.Item) e.template;
                    String category = it.category() == null
                            ? null
                            : ref(plan, "CATEGORY:" + it.category().toLowerCase(Locale.ROOT));
                    String description =
                            (it.description() == null ? "" : it.description().strip() + " ")
                                    + (it.isSample()
                                            ? "Sample product from the " + d.name()
                                                    + " start pack: remove it on Settings → Shop type."
                                            : "Starter template from " + d.name() + " " + d.version() + ".");
                    var rule = plan.entries.stream()
                            .filter(x -> x.section == Section.REORDER_RULES
                                    && x.code.equals(it.code())
                                    && PackagePlanner.CREATE.equals(x.status))
                            .findFirst();
                    String unit = ref(plan, "UNIT:" + it.unit().toLowerCase(Locale.ROOT));
                    id = str(
                            items.create(
                                    a,
                                    d.isShop()
                                            ? new CatalogCommands.Item(
                                                    it.code(),
                                                    it.name(),
                                                    it.type(),
                                                    unit,
                                                    it.standardCost(),
                                                    rule.isPresent()
                                                            ? PackagePlanner.zero(it.reorderLevel())
                                                            : BigDecimal.ZERO,
                                                    description,
                                                    category,
                                                    rule.isPresent()
                                                            ? PackagePlanner.zero(it.reorderQuantity())
                                                            : BigDecimal.ZERO,
                                                    0,
                                                    it.brand(),
                                                    null,
                                                    null,
                                                    it.storage(),
                                                    rule.isPresent() ? it.reorderPoint() : null,
                                                    true,
                                                    null)
                                            : new CatalogCommands.Item(
                                                    it.code(),
                                                    it.name(),
                                                    it.type(),
                                                    unit,
                                                    it.standardCost(),
                                                    BigDecimal.ZERO,
                                                    description,
                                                    category,
                                                    BigDecimal.ZERO,
                                                    0),
                                    nested),
                            "id");
                    plan.refs.put("ITEM:" + it.code(), id);
                    if (d.isShop()) shop.itemSetup(a, id, it, nested);
                    sample = it.isSample();
                }
                case TAXES -> {
                    id = shop.taxes(a, d.shop().taxRegimeVersion(), nested);
                    label = "Sri Lanka VAT and SSCL codes, regime version "
                            + d.shop().taxRegimeVersion();
                }
                case PRICES -> {
                    var it = (PackageDefinition.Item) e.template;
                    id = shop.price(a, ref(plan, "ITEM:" + it.code()), it, nested);
                    label = it.code() + " Rs. "
                            + it.salePrice()
                                    .setScale(2, java.math.RoundingMode.HALF_UP)
                                    .toPlainString();
                }
                case REORDER_RULES -> {
                    var it = (PackageDefinition.Item) e.template;
                    id = ref(plan, "ITEM:" + it.code());
                    label = it.code() + " " + e.detail;
                }
                case TILL -> {
                    id = shop.till(a, d.shop().receipt(), nested);
                    label = PackagePlanner.TILL_CODE + " Main till";
                }
                case EXPIRY_ALERTS -> {
                    var x = (PackageDefinition.ExpiryAlert) e.template;
                    id = ref(plan, "CATEGORY:" + x.category().toLowerCase(Locale.ROOT));
                    shop.expiryAlert(a, id, x.days(), nested);
                    label = x.category() + " " + x.days() + " days";
                }
                case SHOP_PROFILE -> {
                    // Written after the history row below (the profile refers to it).
                    profile = true;
                    id = a.tenant();
                    label = d.name();
                }
                case WORK_CENTERS -> {
                    var w = (PackageDefinition.WorkCenterType) e.template;
                    id = str(
                            catalogService.machine(
                                    a,
                                    new CatalogCommands.Machine(w.code(), w.name(), w.kind(), w.hourlyRate()),
                                    nested),
                            "id");
                    plan.refs.put("WORK_CENTER:" + w.type(), id);
                    label = w.code() + " " + w.name();
                }
                case REASON_CODES -> {
                    var r = (PackageDefinition.ReasonCode) e.template;
                    id = str(
                            inspections.createDefectCode(
                                    a,
                                    new InspectionPlanCommands.DefectCode(r.code(), r.name(), r.description(), true),
                                    nested),
                            "code");
                    plan.refs.put("DEFECT:" + r.code(), id);
                }
                case BOMS -> {
                    var b = (PackageDefinition.Bom) e.template;
                    var lines = b.lines().stream()
                            .map(l -> new CatalogCommands.BomLine(ref(plan, "ITEM:" + l.item()), l.quantity()))
                            .toList();
                    var result = catalogService.bom(
                            a,
                            new CatalogCommands.Bom(
                                    ref(plan, "ITEM:" + b.product()),
                                    b.revision(),
                                    b.outputQuantity(),
                                    b.yieldFactor(),
                                    lines),
                            nested);
                    require("DRAFT".equals(result.get("status")), "A package BOM must arrive as a draft");
                    id = str(result, "id");
                    status = "DRAFT";
                    label = b.product() + " BOM revision " + b.revision();
                }
                case ROUTINGS -> {
                    var r = (PackageDefinition.Routing) e.template;
                    var ops = r.operations().stream()
                            .map(op -> new RoutingCommands.Operation(
                                    op.seq(),
                                    op.name(),
                                    ref(plan, "WORK_CENTER:" + op.workCenterType()),
                                    null,
                                    op.setupMinutes(),
                                    op.runMinutesPerUnit(),
                                    op.crewSize(),
                                    null,
                                    null,
                                    Boolean.TRUE.equals(op.inspectionPoint()),
                                    op.instructions()))
                            .toList();
                    String notes = trim(
                            "Starter routing from " + d.name() + " " + d.version() + "; review times and work centers."
                                    + (r.notes() == null ? "" : " " + r.notes().strip()),
                            2000);
                    var result = routings.create(
                            a,
                            new RoutingCommands.Routing(ref(plan, "ITEM:" + r.product()), r.revision(), notes, ops),
                            nested);
                    require("DRAFT".equals(result.get("status")), "A package routing must arrive as a draft");
                    id = str(result, "id");
                    status = "DRAFT";
                    label = str(result, "number") + " " + r.product() + " revision " + r.revision();
                }
                case QUALITY_PLANS -> {
                    var q = (PackageDefinition.QualityPlan) e.template;
                    var characteristics = q.characteristics().stream()
                            .map(ch -> new InspectionPlanCommands.Characteristic(
                                    ch.name(),
                                    ch.kind(),
                                    ch.unit(),
                                    ch.nominal(),
                                    ch.lowerLimit(),
                                    ch.upperLimit(),
                                    ch.sampleSize(),
                                    ch.critical(),
                                    ch.defectCode() == null ? null : ref(plan, "DEFECT:" + ch.defectCode()),
                                    ch.method()))
                            .toList();
                    String notes = trim(
                            "Starter plan " + q.code() + " from " + d.name() + " " + d.version() + "."
                                    + (q.notes() == null ? "" : " " + q.notes().strip()),
                            2000);
                    var result = inspections.create(
                            a,
                            new InspectionPlanCommands.Plan(
                                    q.name(),
                                    q.item() == null ? null : ref(plan, "ITEM:" + q.item()),
                                    q.category() == null
                                            ? null
                                            : ref(
                                                    plan,
                                                    "CATEGORY:" + q.category().toLowerCase(Locale.ROOT)),
                                    q.inspectionType(),
                                    notes,
                                    characteristics),
                            nested);
                    id = str(result, "id");
                    label = str(result, "number") + " " + q.name();
                }
                case MAINTENANCE_PLANS -> {
                    var m = (PackageDefinition.MaintenancePlan) e.template;
                    String description = trim(
                            (m.description() == null ? "" : m.description().strip() + " ") + "Starter plan " + m.code()
                                    + " from " + d.name() + " " + d.version() + ".",
                            2000);
                    var result = maintenancePlans.create(
                            a,
                            new MaintenanceCommands.Plan(
                                    ref(plan, "WORK_CENTER:" + m.workCenterType()),
                                    m.title(),
                                    description,
                                    m.checklist(),
                                    m.intervalDays(),
                                    m.intervalHours(),
                                    Store.today().plusDays(m.firstDueInDays()).toString(),
                                    m.estimatedHours(),
                                    m.priority()),
                            nested);
                    id = str(result, "id");
                    label = str(result, "number") + " " + m.title();
                }
                case ACCOUNTS -> {
                    var acc = (PackageDefinition.Account) e.template;
                    String parent = str(
                            s.one("SELECT id FROM gl_accounts WHERE tenant_id=? AND code=?", a.tenant(), acc.parent()),
                            "id");
                    id = str(
                            chart.create(
                                    a,
                                    new AccountingCommands.Account(
                                            acc.code(),
                                            acc.name(),
                                            acc.type(),
                                            false,
                                            false,
                                            parent,
                                            acc.description()),
                                    nested),
                            "id");
                }
                case APPROVAL_POLICIES -> {
                    var p = (PackageDefinition.ApprovalPolicy) e.template;
                    policies.update(
                            a,
                            p.documentType(),
                            new AdminCommands.Policy(p.approvalRequired(), p.amountThreshold(), p.approverRoles()),
                            nested);
                    id = p.documentType();
                    label = e.name + " approval policy";
                }
                default -> throw new IllegalStateException("Unknown section " + e.section);
            }
            var object = new LinkedHashMap<String, Object>();
            object.put("seq", objects.size() + 1);
            object.put("section", e.section.name());
            object.put("template_code", e.code);
            object.put("object_kind", e.section.objectKind);
            object.put("object_id", id);
            object.put("label", trim(label, 300));
            object.put("created_status", status);
            object.put("sample", sample);
            objects.add(object);
        }

        var skipped = plan.entries.stream()
                .filter(e -> !PackagePlanner.CREATE.equals(e.status))
                .map(e -> {
                    var m = new LinkedHashMap<String, Object>();
                    m.put("section", e.section.name());
                    m.put("code", e.code);
                    m.put("name", e.name);
                    m.put("status", e.status);
                    m.put("reason", e.reason);
                    m.put("existing_label", e.existingLabel);
                    return m;
                })
                .toList();
        var counts = new LinkedHashMap<String, Object>();
        for (Section section : Section.values()) {
            var c = plan.counts(section);
            if (plan.entries.stream().anyMatch(e -> e.section == section)) counts.put(section.name(), c);
        }
        var sections = options.effective().stream().map(Section::name).toArray(String[]::new);
        var optionsJson = new LinkedHashMap<String, Object>();
        var mapping = new LinkedHashMap<String, Object>();
        plan.workCenters.forEach((type, choice) -> mapping.put(type, choice.mapping()));
        optionsJson.put("workCenters", mapping);
        optionsJson.put("exclude", List.copyOf(options.exclude()));
        s.db().update(
                        """
                        INSERT INTO industry_package_applications(id,tenant_id,number,package_code,package_version,package_name,
                          content_sha256,sections,options,counts,skipped,created_count,skipped_count,source,applied_by,applied_by_name)
                        VALUES(?,?,?,?,?,?,?,?,?::jsonb,?::jsonb,?::jsonb,?,?,?,?,?)""",
                        applicationId,
                        a.tenant(),
                        number,
                        d.code(),
                        d.version(),
                        d.name(),
                        loaded.sha256(),
                        sections,
                        s.encode(optionsJson),
                        s.encode(counts),
                        s.encode(skipped),
                        objects.size(),
                        skipped.size(),
                        source,
                        a.id(),
                        a.name());
        for (var o : objects)
            s.db().update(
                            """
                            INSERT INTO industry_package_objects(id,tenant_id,application_id,seq,section,template_code,object_kind,
                              object_id,label,created_status,sample)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
                            Store.id(),
                            a.tenant(),
                            applicationId,
                            o.get("seq"),
                            o.get("section"),
                            o.get("template_code"),
                            o.get("object_kind"),
                            o.get("object_id"),
                            o.get("label"),
                            o.get("created_status"),
                            o.get("sample"));
        if (profile) shop.profile(a, d, applicationId);
        long drafts =
                objects.stream().filter(o -> o.get("created_status") != null).count();
        s.audit(
                a,
                "INDUSTRY_PACKAGE_APPLIED",
                number,
                d.name() + " " + d.version() + " · " + objects.size() + " created, " + skipped.size() + " skipped"
                        + (drafts == 0 ? "" : " · " + drafts + " drafts to review")
                        + (SOURCE_PROVISIONING.equals(source) ? " · provisioning" : ""),
                "INDUSTRY_PACKAGE_APPLICATION",
                applicationId);
        var result = new LinkedHashMap<String, Object>();
        result.put("id", applicationId);
        result.put("number", number);
        result.put("package", d.code());
        result.put("version", d.version());
        result.put("created", objects.size());
        result.put("skipped", skipped.size());
        result.put("drafts", drafts);
        result.put("counts", counts);
        result.put("objects", objects);
        return result;
    }

    /** The id of a resolved reference; the planner guarantees it exists or was created earlier in this apply. */
    private static String ref(PackagePlanner.Plan plan, String key) {
        String id = plan.refs.get(key);
        if (id == null || id.equals(PackagePlanner.PENDING))
            throw new IllegalStateException("Unresolved package reference " + key);
        return id;
    }

    /** The idempotency key of one nested domain command: derived from the apply's key and the entry. */
    static String nestedKey(String key, String entry) {
        return "ipk-" + PackageCatalog.sha256(key + "|" + entry).substring(0, 48);
    }

    private static String trim(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }
}
