package lk.dexlanka.erp.industry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.catalog.CatalogService;
import lk.dexlanka.erp.licensing.LicenceService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;

/**
 * V83 industry starter packages: preview classification (create / exists / conflict / unavailable), section selection
 * and work-center mapping, the apply (drafts only, idempotent, transactional, never overwriting), newer versions,
 * plan entitlements, read-only mode, permissions, tenant isolation, the state key and the provisioning hook.
 */
class IndustryPackageTest extends IntegrationTestBase {
    private static final String BASE = "/api/admin/industry-packages";
    private static final String PLASTICS = BASE + "/plastics-packaging/versions/1.0.0";

    @Autowired
    IndustryPackageService packages;

    @Autowired
    CatalogService catalog;

    @Autowired
    LicenceService licences;

    TestTenant t;
    Actor admin;

    @BeforeEach
    void tenant() {
        t = createTenant();
        admin = createUser(t.id(), "ADMIN");
    }

    private Map<String, Object> preview(String query) throws Exception {
        return json(query(admin, PLASTICS + "/preview" + query).andExpect(status().isOk()));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> entry(Map<String, Object> preview, String key) {
        return ((List<Map<String, Object>>) preview.get("entries"))
                .stream()
                        .filter(e -> key.equals(e.get("key")))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("No entry " + key));
    }

    private static String state(Map<String, Object> preview, String key) {
        return (String) entry(preview, key).get("status");
    }

    private static IndustryCommands.Apply all() {
        return new IndustryCommands.Apply(null, null, null);
    }

    private long count(String table) {
        return count("SELECT COUNT(*) FROM " + table + " WHERE tenant_id=?", t.id());
    }

    private String conflictingItem() {
        String id = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,'PKG-PL-RM-HDPE','Customer HDPE','PACKAGING','pcs',7,0)",
                id,
                t.id());
        return id;
    }

    @Test
    void previewClassifiesCreatedExistingAndConflictingEntries() throws Exception {
        String hdpe = conflictingItem();
        update(
                "INSERT INTO item_categories(id,tenant_id,name,description) VALUES(?,?,'pkg plastics - resins and polymers','Ours')",
                id(),
                t.id());
        String blow = (String) catalog.machine(
                        admin,
                        new lk.dexlanka.erp.catalog.CatalogCommands.Machine(
                                "BM-9", "Our blow moulder", "Blow moulding", bd("1000")),
                        id())
                .get("id");
        var p = preview("");
        assertThat(state(p, "ITEMS:PKG-PL-RM-HDPE")).isEqualTo("CONFLICT");
        assertThat((String) entry(p, "ITEMS:PKG-PL-RM-HDPE").get("reason"))
                .contains("already exists as Packaging in pcs")
                .contains("Raw material in kg");
        assertThat(state(p, "ITEMS:PKG-PL-RM-PP")).isEqualTo("CREATE");
        assertThat(state(p, "CATEGORIES:PKG Plastics - Resins and polymers")).isEqualTo("EXISTS");
        assertThat(state(p, "UNITS:ctn")).isEqualTo("CREATE");
        // The work-center type of the same kind is mapped to the existing machine; the others become new ones.
        assertThat(state(p, "WORK_CENTERS:BLOW_MOULDING")).isEqualTo("EXISTS");
        assertThat(entry(p, "WORK_CENTERS:BLOW_MOULDING").get("existing_id")).isEqualTo(blow);
        assertThat(state(p, "WORK_CENTERS:PRINTING")).isEqualTo("CREATE");
        // A BOM using the conflicting item cannot be created; the others can.
        assertThat(state(p, "BOMS:PKG-PL-FG-JAR1L@R01")).isEqualTo("UNAVAILABLE");
        assertThat((String) entry(p, "BOMS:PKG-PL-FG-JAR1L@R01").get("reason"))
                .contains("PKG-PL-RM-HDPE (in conflict)");
        assertThat(state(p, "BOMS:PKG-PL-SF-PRF@R01")).isEqualTo("CREATE");
        assertThat(state(p, "REASON_CODES:PKG-PL-DT-MOULD")).isEqualTo("EXISTS");
        assertThat(p.get("canApply")).isEqualTo(false);
        assertThat(p.get("blockers").toString())
                .contains("1 conflict blocks the apply")
                .contains("ITEMS:PKG-PL-RM-HDPE");

        // Excluding the conflict unblocks the apply and leaves the customer's item exactly as it was.
        var excluded = preview("?exclude=ITEMS:PKG-PL-RM-HDPE");
        assertThat(state(excluded, "ITEMS:PKG-PL-RM-HDPE")).isEqualTo("EXCLUDED");
        assertThat(excluded.get("canApply")).isEqualTo(true);
        command(admin, PLASTICS + "/apply", all()).andExpect(status().isConflict());
        command(admin, PLASTICS + "/apply", new IndustryCommands.Apply(null, null, List.of("ITEMS:PKG-PL-RM-HDPE")))
                .andExpect(status().isOk());
        var item = row("SELECT sku,name,type,uom,standard_cost FROM items WHERE tenant_id=? AND id=?", t.id(), hdpe);
        assertThat(item)
                .containsEntry("name", "Customer HDPE")
                .containsEntry("type", "PACKAGING")
                .containsEntry("uom", "pcs");
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND lower(sku)='pkg-pl-rm-hdpe'", t.id()))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM machines WHERE tenant_id=? AND code='PKG-PL-WC-BM'", t.id()))
                .isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM item_categories WHERE tenant_id=? AND lower(name)='pkg plastics - resins and polymers'",
                        t.id()))
                .isEqualTo(1);
    }

    @Test
    void sectionSelectionAndWorkCenterMappingShapeThePreview() throws Exception {
        String press = (String) catalog.machine(
                        admin,
                        new lk.dexlanka.erp.catalog.CatalogCommands.Machine(
                                "IM-7", "Press 7", "Moulding press", bd("900")),
                        id())
                .get("id");
        var p = preview("?sections=UNITS,CATEGORIES,ITEMS,WORK_CENTERS,ROUTINGS&workCenters=INJECTION_MOULDING:" + press
                + ",BLOW_MOULDING:NEW");
        assertThat(state(p, "ITEMS:PKG-PL-RM-PP")).isEqualTo("CREATE");
        assertThat(state(p, "BOMS:PKG-PL-SF-PRF@R01")).isEqualTo("NOT_SELECTED");
        assertThat(state(p, "QUALITY_PLANS:PKG-PL-QP-JAR-FINAL")).isEqualTo("NOT_SELECTED");
        assertThat(state(p, "WORK_CENTERS:INJECTION_MOULDING")).isEqualTo("EXISTS");
        assertThat((String) entry(p, "WORK_CENTERS:INJECTION_MOULDING").get("reason"))
                .contains("IM-7");
        assertThat(state(p, "WORK_CENTERS:BLOW_MOULDING")).isEqualTo("CREATE");
        assertThat(state(p, "ROUTINGS:PKG-PL-SF-PRF@R01")).isEqualTo("CREATE");

        // Without Work centers selected, a NEW mapping cannot be satisfied: routings that need it are unavailable.
        var noCenters = preview("?sections=UNITS,CATEGORIES,ITEMS,ROUTINGS&workCenters=INJECTION_MOULDING:" + press);
        assertThat(state(noCenters, "ROUTINGS:PKG-PL-SF-PRF@R01")).isEqualTo("CREATE");
        assertThat(state(noCenters, "ROUTINGS:PKG-PL-FG-JAR1L@R01")).isEqualTo("UNAVAILABLE");
        // Without Template items, nothing that needs a new item can be created.
        var noItems = preview("?sections=BOMS");
        assertThat(state(noItems, "BOMS:PKG-PL-SF-PRF@R01")).isEqualTo("UNAVAILABLE");
        assertThat(noItems.get("canApply")).isEqualTo(false);

        var result = json(command(
                        admin,
                        PLASTICS + "/apply",
                        new IndustryCommands.Apply(
                                List.of("UNITS", "CATEGORIES", "ITEMS", "WORK_CENTERS", "ROUTINGS"),
                                Map.of("INJECTION_MOULDING", press, "BLOW_MOULDING", "NEW"),
                                List.of()))
                .andExpect(status().isOk()));
        assertThat(count("SELECT COUNT(*) FROM boms WHERE tenant_id=?", t.id())).isZero();
        assertThat(count("SELECT COUNT(*) FROM machines WHERE tenant_id=? AND code LIKE 'PKG-PL-WC-%'", t.id()))
                .isEqualTo(3); // blow moulding, printing, packing; injection moulding mapped to IM-7
        assertThat(count(
                        "SELECT COUNT(*) FROM routing_operations o JOIN routings r ON r.tenant_id=o.tenant_id AND r.id=o.routing_id JOIN items i ON i.tenant_id=r.tenant_id AND i.id=r.product_id WHERE o.tenant_id=? AND i.sku='PKG-PL-SF-PRF' AND o.machine_id=?",
                        t.id(),
                        press))
                .isEqualTo(1);
        assertThat(row(
                                "SELECT sections FROM industry_package_applications WHERE tenant_id=? AND id=?",
                                t.id(),
                                result.get("id"))
                        .get("sections")
                        .toString())
                .isNotEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void applyCreatesThroughTheDomainCommandsAsDraftsOnceAndIdempotently() throws Exception {
        String key = "ipk-test-" + id().substring(0, 8);
        var result = json(command(admin, PLASTICS + "/apply", all(), key).andExpect(status().isOk()));
        assertThat(result.get("created")).isEqualTo(51);
        assertThat(result.get("skipped")).isEqualTo(4); // the built-in downtime reasons
        assertThat(result.get("drafts")).isEqualTo(8);
        // BOMs and routings are drafts, never approved.
        assertThat(count("SELECT COUNT(*) FROM boms WHERE tenant_id=? AND status='DRAFT'", t.id()))
                .isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM boms WHERE tenant_id=? AND status<>'DRAFT'", t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM routings WHERE tenant_id=? AND status='DRAFT'", t.id()))
                .isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM routings WHERE tenant_id=? AND status<>'DRAFT'", t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku LIKE 'PKG-PL-%'", t.id()))
                .isEqualTo(14);
        assertThat(count("SELECT COUNT(*) FROM inspection_plans WHERE tenant_id=?", t.id()))
                .isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM maintenance_plans WHERE tenant_id=?", t.id()))
                .isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM gl_accounts WHERE tenant_id=? AND code LIKE 'PKG-PL-%'", t.id()))
                .isEqualTo(3);
        assertThat(row("SELECT parent_id FROM gl_accounts WHERE tenant_id=? AND code='PKG-PL-ENERGY'", t.id())
                        .get("parent_id"))
                .isEqualTo(row("SELECT id FROM gl_accounts WHERE tenant_id=? AND code='EXPENSES'", t.id())
                        .get("id"));
        assertThat(row(
                                "SELECT approver_roles FROM approval_policies WHERE tenant_id=? AND document_type='STOCK_ADJUSTMENT'",
                                t.id())
                        .get("approver_roles"))
                .isEqualTo("PLANNER,QUALITY");
        // Every record was audited by its own command, plus the apply itself.
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ITEM_CREATED'", t.id()))
                .isEqualTo(14);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='BOM_DRAFT_CREATED'", t.id()))
                .isEqualTo(4);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='INDUSTRY_PACKAGE_APPLIED'",
                        t.id()))
                .isEqualTo(1);
        assertThat(count("industry_package_objects")).isEqualTo(51);

        // Same key, same body: the stored result, nothing new. Same key, other body: 409.
        long items = count("items");
        var replay = json(command(admin, PLASTICS + "/apply", all(), key).andExpect(status().isOk()));
        assertThat(replay.get("id")).isEqualTo(result.get("id"));
        assertThat(count("items")).isEqualTo(items);
        assertThat(count("industry_package_applications")).isEqualTo(1);
        command(admin, PLASTICS + "/apply", new IndustryCommands.Apply(List.of("ITEMS"), null, null), key)
                .andExpect(status().isConflict());
        // A new key finds nothing missing.
        command(admin, PLASTICS + "/apply", all())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Nothing to add")));

        // History and detail.
        var history = json(query(admin, BASE + "/applications").andExpect(status().isOk()));
        assertThat((List<Object>) history.get("items")).hasSize(1);
        var detail =
                json(query(admin, BASE + "/applications/" + result.get("id")).andExpect(status().isOk()));
        var objects = (List<Map<String, Object>>) detail.get("objects");
        assertThat(objects).hasSize(51);
        assertThat(objects.stream().filter(o -> "BOM".equals(o.get("object_kind"))))
                .allMatch(o -> "DRAFT".equals(o.get("current_status")) && "DRAFT".equals(o.get("created_status")));
        var list = json(query(admin, BASE).andExpect(status().isOk()));
        var plastics = ((List<Map<String, Object>>) list.get("items")).getFirst();
        assertThat(plastics.get("code")).isEqualTo("plastics-packaging");
        assertThat(plastics.get("updateAvailable")).isEqualTo(true);
        query(admin, PLASTICS)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.definition.items.length()").value(14));
    }

    @Test
    void existingRecordsAreNeverOverwrittenAndANewerVersionAddsOnlyWhatIsMissing() throws Exception {
        update(
                "INSERT INTO approval_policies(tenant_id,document_type,approval_required,amount_threshold,approver_roles,updated_by) VALUES(?,'PURCHASE_ORDER',false,NULL,'',?)",
                t.id(),
                admin.id());
        var first = json(command(admin, PLASTICS + "/apply", all()).andExpect(status().isOk()));
        assertThat(first.get("created")).isEqualTo(50);
        assertThat(row(
                                "SELECT approval_required FROM approval_policies WHERE tenant_id=? AND document_type='PURCHASE_ORDER'",
                                t.id())
                        .get("approval_required"))
                .isEqualTo(false);
        // The customer edits a template item; a later version must not touch it.
        update("UPDATE items SET name='Our resin',standard_cost=999 WHERE tenant_id=? AND sku='PKG-PL-RM-PET'", t.id());

        var newer = json(query(admin, BASE + "/plastics-packaging/versions/1.1.0/preview")
                .andExpect(status().isOk()));
        assertThat(newer.get("totals").toString()).contains("CREATE=4");
        var second = json(command(admin, BASE + "/plastics-packaging/versions/1.1.0/apply", all())
                .andExpect(status().isOk()));
        assertThat(second.get("created")).isEqualTo(4);
        assertThat(rows(
                        "SELECT template_code FROM industry_package_objects WHERE tenant_id=? AND application_id=? ORDER BY seq",
                        t.id(),
                        second.get("id")))
                .extracting(r -> r.get("template_code"))
                .containsExactly("PKG-PL-RM-PCR", "PKG-PL-WARP", "PKG-PL-QP-CAP-FINAL", "PKG-PL-PM-PK-M");
        assertThat(row("SELECT name,standard_cost FROM items WHERE tenant_id=? AND sku='PKG-PL-RM-PET'", t.id()))
                .containsEntry("name", "Our resin");
        assertThat(dec(row("SELECT standard_cost FROM items WHERE tenant_id=? AND sku='PKG-PL-RM-PET'", t.id())
                        .get("standard_cost")))
                .isEqualByComparingTo("999");
        assertThat(count("SELECT COUNT(*) FROM boms WHERE tenant_id=?", t.id())).isEqualTo(4);
    }

    @Test
    void aFailingDomainRuleRollsTheWholeApplyBack() throws Exception {
        // kg exists but is inactive: the preview cannot know, ItemService refuses it in the middle of the apply.
        update("UPDATE units SET active=false WHERE tenant_id=? AND code='kg'", t.id());
        long audit = count("audit_events");
        String key = "ipk-fail-" + id().substring(0, 8);
        command(admin, PLASTICS + "/apply", all(), key)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Unit kg is inactive"));
        assertThat(count("SELECT COUNT(*) FROM units WHERE tenant_id=? AND code IN ('ctn','kpc')", t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM item_categories WHERE tenant_id=? AND name LIKE 'PKG %'", t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku LIKE 'PKG-%'", t.id()))
                .isZero();
        assertThat(count("industry_package_applications")).isZero();
        assertThat(count("industry_package_objects")).isZero();
        assertThat(count("audit_events")).isEqualTo(audit);
        assertThat(count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=?", t.id()))
                .isZero();
        // Fixing the cause lets the same key run.
        update("UPDATE units SET active=true WHERE tenant_id=? AND code='kg'", t.id());
        command(admin, PLASTICS + "/apply", all(), key).andExpect(status().isOk());
    }

    @Test
    void sectionsOutsideThePlanAreSkippedWithAReason() throws Exception {
        String plan = "plan-" + id();
        update(
                // V113: the former core (Base, Inventory, Warehouses, Manufacturing) without the optional modules.
                "INSERT INTO subscription_plans(id,code,name,modules) VALUES(?,?,'Core only',ARRAY['INVENTORY','WAREHOUSE','MANUFACTURING'])",
                plan,
                "V53_" + id().substring(0, 8).toUpperCase(Locale.ROOT));
        update(
                "INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,reason) VALUES(?,?,?,platform_business_date(),'Core plan')",
                id(),
                t.id(),
                plan);
        var p = preview("");
        assertThat(state(p, "QUALITY_PLANS:PKG-PL-QP-JAR-FINAL")).isEqualTo("NOT_ENTITLED");
        assertThat((String) entry(p, "QUALITY_PLANS:PKG-PL-QP-JAR-FINAL").get("reason"))
                .contains("QUALITY");
        assertThat(state(p, "MAINTENANCE_PLANS:PKG-PL-PM-BM-W")).isEqualTo("NOT_ENTITLED");
        assertThat(state(p, "ACCOUNTS:PKG-PL-ENERGY")).isEqualTo("NOT_ENTITLED");
        assertThat(state(p, "BOMS:PKG-PL-SF-PRF@R01")).isEqualTo("CREATE");
        var result = json(command(admin, PLASTICS + "/apply", all()).andExpect(status().isOk()));
        assertThat(result.get("created")).isEqualTo(42);
        assertThat(count("inspection_plans")).isZero();
        assertThat(count("maintenance_plans")).isZero();
        assertThat(count("SELECT COUNT(*) FROM gl_accounts WHERE tenant_id=? AND code LIKE 'PKG-%'", t.id()))
                .isZero();
        assertThat(row("SELECT skipped::text AS s FROM industry_package_applications WHERE tenant_id=?", t.id())
                        .get("s")
                        .toString())
                .contains("NOT_ENTITLED");
    }

    @Test
    void readOnlyWorkspacesCanPreviewButNotApply() throws Exception {
        update("UPDATE licence_status SET evaluation_started_at=now()-interval '400 days' WHERE tenant_id=?", t.id());
        assertThat(TenantContext.call(t.id(), () -> licences.readOnly(t.id()))).isTrue();
        var p = preview("");
        assertThat(p.get("readOnly")).isEqualTo(true);
        assertThat(p.get("canApply")).isEqualTo(false);
        command(admin, PLASTICS + "/apply", all())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("LICENCE_READ_ONLY"));
        // The service refuses it too (the provisioning hook has no HTTP interceptor in front of it).
        assertThatThrownBy(() ->
                        packages.apply(admin, "plastics-packaging", "1.0.0", all(), "ipk-ro-" + id().substring(0, 8)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Read-only");
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku LIKE 'PKG-%'", t.id()))
                .isZero();
    }

    @Test
    void anEndedTrialRefusesTheApply() throws Exception {
        String plan = "plan-" + id();
        update(
                "INSERT INTO subscription_plans(id,code,name,modules) VALUES(?,?,'Trial',ARRAY[]::text[])",
                plan,
                "V53T_" + id().substring(0, 8).toUpperCase(Locale.ROOT));
        update(
                "INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,trial_ends_on,reason) VALUES(?,?,?,platform_business_date(),platform_business_date(),'Trial ended')",
                id(),
                t.id(),
                plan);
        preview("");
        command(admin, PLASTICS + "/apply", all())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_EXPIRED"));
    }

    @Test
    void onlyAdministratorsAndOnlyTheirOwnWorkspace() throws Exception {
        for (String role : List.of("PLANNER", "FINANCE", "QUALITY", "VIEWER")) {
            var other = createUser(t.id(), role);
            query(other, BASE).andExpect(status().isForbidden());
            query(other, PLASTICS + "/preview").andExpect(status().isForbidden());
            query(other, BASE + "/applications").andExpect(status().isForbidden());
            command(other, PLASTICS + "/apply", all()).andExpect(status().isForbidden());
        }
        query(admin, BASE + "/unknown/versions/1.0.0/preview").andExpect(status().isNotFound());
        var applied = json(
                command(admin, PLASTICS + "/apply", new IndustryCommands.Apply(List.of("REASON_CODES"), null, null))
                        .andExpect(status().isOk()));
        var otherTenant = createTenant();
        var otherAdmin = createUser(otherTenant.id(), "ADMIN");
        query(otherAdmin, BASE + "/applications/" + applied.get("id")).andExpect(status().isNotFound());
        assertThat(json(query(otherAdmin, BASE + "/applications")).get("items").toString())
                .isEqualTo("[]");
        // Another workspace's work center cannot be used in a mapping.
        String theirs = (String) catalog.machine(
                        admin,
                        new lk.dexlanka.erp.catalog.CatalogCommands.Machine("XM-1", "Mine", "Blow moulding", bd("1")),
                        id())
                .get("id");
        query(otherAdmin, PLASTICS + "/preview?workCenters=BLOW_MOULDING:" + theirs)
                .andExpect(status().isNotFound());
        command(
                        otherAdmin,
                        PLASTICS + "/apply",
                        new IndustryCommands.Apply(null, Map.of("BLOW_MOULDING", theirs), null))
                .andExpect(status().isNotFound());
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", otherTenant.id()))
                .isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theStateKeyCountsDraftsWaitingForReviewAndTheProvisioningHookApplies() throws Exception {
        var planner = createUser(t.id(), "PLANNER");
        String conflict = conflictingItem();
        assertThatThrownBy(() -> TenantContext.call(
                        t.id(),
                        () -> packages.applyForProvisioning(
                                t.id(), planner.id(), "food-beverage", null, null, "prov-" + id().substring(0, 8))))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("administrator");
        // The hook maps work centers to suggestions and excludes conflicts on its own.
        var result = TenantContext.call(
                t.id(),
                () -> packages.applyForProvisioning(
                        t.id(), admin.id(), "plastics-packaging", null, null, "prov-" + id().substring(0, 8)));
        assertThat(result.get("version")).isEqualTo("1.1.0");
        assertThat(row("SELECT source,options::text AS o FROM industry_package_applications WHERE tenant_id=?", t.id()))
                .containsEntry("source", "PROVISIONING");
        assertThat(row("SELECT type FROM items WHERE tenant_id=? AND id=?", t.id(), conflict))
                .containsEntry("type", "PACKAGING");
        long drafts = count("SELECT COUNT(*) FROM boms WHERE tenant_id=? AND status='DRAFT'", t.id())
                + count("SELECT COUNT(*) FROM routings WHERE tenant_id=? AND status='DRAFT'", t.id());
        assertThat(drafts).isPositive();

        var state =
                (Map<String, Object>) json(query(planner, "/api/state?days=7")).get("industry_packages");
        assertThat(((Number) state.get("waiting_drafts")).longValue()).isEqualTo(drafts);
        assertThat((List<Object>) state.get("drafts"))
                .hasSizeLessThanOrEqualTo(5)
                .isNotEmpty();
        assertThat(json(query(createUser(t.id(), "SALES"), "/api/state?days=7")))
                .doesNotContainKey("industry_packages");

        // Approving one draft BOM through the normal command removes it from the count.
        String bom = (String) row(
                        "SELECT b.id FROM boms b JOIN items i ON i.tenant_id=b.tenant_id AND i.id=b.product_id WHERE b.tenant_id=? AND i.sku='PKG-PL-SF-PRF'",
                        t.id())
                .get("id");
        catalog.approveBom(planner, bom, id());
        var after =
                (Map<String, Object>) json(query(planner, "/api/state?days=7")).get("industry_packages");
        assertThat(((Number) after.get("waiting_drafts")).longValue()).isEqualTo(drafts - 1);
    }
}
