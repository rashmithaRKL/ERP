package lk.dexlanka.erp.industry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TenantContext;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V133 (D15) shop start packs: per pack the preview, the apply (products, till prices and quick keys, reorder levels,
 * the main till, expiry alerts, the shop profile), the re-apply that adds nothing, the opt-in VAT codes, never
 * overwriting the workspace's own records, removing the sample products in one click, the shop pages and overview
 * cards, the first-run flag, the provisioning hook and role access.
 */
class StartPackTest extends IntegrationTestBase {
    private static final String BASE = "/api/admin/industry-packages";
    private static final String START = "/api/admin/start-pack";

    @Autowired
    IndustryPackageService packages;

    TestTenant t;
    Actor admin;

    @BeforeEach
    void tenant() {
        t = createTenant();
        admin = createUser(t.id(), "ADMIN");
    }

    private static String pack(String code) {
        return BASE + "/" + code + "/versions/1.0.0";
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> entries(Map<String, Object> preview, String section) {
        return ((List<Map<String, Object>>) preview.get("entries"))
                .stream().filter(e -> section.equals(e.get("section"))).toList();
    }

    private static String state(Map<String, Object> preview, String key) {
        @SuppressWarnings("unchecked")
        var all = (List<Map<String, Object>>) preview.get("entries");
        return (String) all.stream()
                .filter(e -> key.equals(e.get("key")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No entry " + key))
                .get("status");
    }

    private long count(String table) {
        return count("SELECT COUNT(*) FROM " + table + " WHERE tenant_id=?", t.id());
    }

    private Map<String, Object> apply(String code, List<String> sections) throws Exception {
        return json(command(admin, pack(code) + "/apply", new IndustryCommands.Apply(sections, null, null))
                .andExpect(status().isOk()));
    }

    @ParameterizedTest
    @CsvSource({
        "bakery-shop, PKG-BK-, 23, BAKERY, 2",
        "grocery-shop, PKG-GR-, 22, GROCERY, 2",
        "pharmacy, PKG-PH-, 22, PHARMACY, 5",
        "phone-electronics, PKG-PE-, 19, ELECTRONICS, 0"
    })
    void eachPackPreviewsThenAppliesOnceAndAddsNothingTheSecondTime(
            String code, String prefix, int items, String type, int alerts) throws Exception {
        assertThat(json(query(admin, START)).get("firstRun")).isEqualTo(true);

        var preview = json(query(admin, pack(code) + "/preview").andExpect(status().isOk()));
        assertThat(preview.get("canApply")).isEqualTo(true);
        assertThat(entries(preview, "ITEMS")).hasSize(items).allMatch(e -> "CREATE".equals(e.get("status")));
        assertThat(entries(preview, "PRICES")).hasSize(items).allMatch(e -> "CREATE".equals(e.get("status")));
        assertThat(state(preview, "TILL:MAIN")).isEqualTo("CREATE");
        // The VAT codes are opt-in: only a VAT-registered shop may charge VAT.
        assertThat(entries(preview, "TAXES")).allMatch(e -> "NOT_SELECTED".equals(e.get("status")));
        assertThat(entries(preview, "EXPIRY_ALERTS")).hasSize(alerts);
        assertThat(entries(preview, "SHOP_PROFILE"))
                .singleElement()
                .satisfies(e -> assertThat(e.get("status")).isEqualTo("CREATE"));

        var result = apply(code, null);
        assertThat(((Number) result.get("created")).intValue()).isPositive();
        assertThat(count(
                        "SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku LIKE ? AND active", t.id(), prefix + "%"))
                .isEqualTo(items);
        assertThat(count(
                        "SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku LIKE ? AND name LIKE '%(sample)' AND sold_at_pos",
                        t.id(), prefix + "%"))
                .isEqualTo(items);
        assertThat(count(
                        "SELECT COUNT(*) FROM industry_package_objects WHERE tenant_id=? AND sample AND object_kind='ITEM'",
                        t.id()))
                .isEqualTo(items);
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_price_entries p JOIN items i ON i.tenant_id=p.tenant_id AND i.id=p.item_id WHERE p.tenant_id=? AND p.active AND i.sku LIKE ?",
                        t.id(),
                        prefix + "%"))
                .isEqualTo(items);
        assertThat(count("pos_quick_keys")).isEqualTo(items);
        assertThat(row("SELECT code,header_text,footer_text FROM pos_registers WHERE tenant_id=?", t.id()))
                .containsEntry("code", "MAIN")
                .satisfies(r -> assertThat((String) r.get("header_text")).isNotBlank());
        assertThat(count("waste_expiry_days")).isEqualTo(alerts);
        assertThat(row("SELECT shop_type,package_code FROM shop_profiles WHERE tenant_id=?", t.id()))
                .containsEntry("shop_type", type)
                .containsEntry("package_code", code);
        // No VAT codes without the opt-in.
        assertThat(count("SELECT COUNT(*) FROM tax_settings WHERE tenant_id=? AND regime IS NOT NULL", t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='SHOP_PROFILE_SET'", t.id()))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='INDUSTRY_PACKAGE_APPLIED'",
                        t.id()))
                .isEqualTo(1);

        // Re-applying adds nothing.
        long objects = count("industry_package_objects");
        command(admin, pack(code) + "/apply", new IndustryCommands.Apply(null, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("Nothing to add")));
        assertThat(count("industry_package_objects")).isEqualTo(objects);
        var again = json(query(admin, pack(code) + "/preview"));
        assertThat(entries(again, "ITEMS")).allMatch(e -> "EXISTS".equals(e.get("status")));
        assertThat(state(again, "SHOP_PROFILE:" + type)).isEqualTo("EXISTS");

        var overview = json(query(admin, START).andExpect(status().isOk()));
        assertThat(overview.get("firstRun")).isEqualTo(false);
        @SuppressWarnings("unchecked")
        var samples = (Map<String, Object>) overview.get("samples");
        assertThat(((Number) samples.get("active")).intValue()).isEqualTo(items);
        @SuppressWarnings("unchecked")
        var profile = (Map<String, Object>) overview.get("profile");
        assertThat(profile).containsEntry("package", code).containsEntry("type", type);
    }

    @Test
    void thePharmacyFlagsPrescriptionsAndThePhoneShopTracksImeisWithAWarranty() throws Exception {
        // A VAT-registered pharmacy: medicines are VAT exempt.
        apply(
                "pharmacy",
                List.of(
                        "TAXES",
                        "UNITS",
                        "CATEGORIES",
                        "ITEMS",
                        "PRICES",
                        "REORDER_RULES",
                        "TILL",
                        "EXPIRY_ALERTS",
                        "SHOP_PROFILE"));
        long prescription = count(
                "SELECT COUNT(*) FROM item_sale_controls WHERE tenant_id=? AND prescription_required AND no_discount",
                t.id());
        assertThat(prescription).isPositive();
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ITEM_SALE_CONTROLS_SET'",
                        t.id()))
                .isEqualTo(count("item_sale_controls"));
        assertThat(row(
                        "SELECT c.code FROM items i JOIN tax_codes c ON c.id=i.sales_tax_code_id WHERE i.tenant_id=? AND i.sku='PKG-PH-AMOX-250'",
                        t.id()))
                .containsEntry("code", "VAT-EXEMPT");
        // The till marks the prescription medicine for the cashier.
        String register = (String) row("SELECT id FROM pos_registers WHERE tenant_id=? AND code='MAIN'", t.id())
                .get("id");
        @SuppressWarnings("unchecked")
        var found = (List<Map<String, Object>>)
                json(query(admin, "/api/pos/catalog?registerId=" + register + "&q=PKG-PH-AMOX-250")
                                .andExpect(status().isOk()))
                        .get("items");
        assertThat(found)
                .singleElement()
                .satisfies(r -> assertThat(r.get("prescription_required")).isEqualTo(true));
        @SuppressWarnings("unchecked")
        var otc = (List<Map<String, Object>>)
                json(query(admin, "/api/pos/catalog?registerId=" + register + "&q=PKG-PH-PARA-500"))
                        .get("items");
        assertThat(otc)
                .singleElement()
                .satisfies(r -> assertThat(r.get("prescription_required")).isEqualTo(false));

        var other = createTenant();
        var otherAdmin = createUser(other.id(), "ADMIN");
        json(command(otherAdmin, pack("phone-electronics") + "/apply", new IndustryCommands.Apply(null, null, null))
                .andExpect(status().isOk()));
        assertThat(row(
                        "SELECT serial_tracked,serial_format,warranty_months,warranty_type FROM items WHERE tenant_id=? AND sku='PKG-PE-PH-BASIC-64'",
                        other.id()))
                .containsEntry("serial_tracked", true)
                .containsEntry("serial_format", "IMEI")
                .containsEntry("warranty_months", 12)
                .containsEntry("warranty_type", "MANUFACTURER");
        assertThat(count(
                        "SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku LIKE 'PKG-PE-%' AND serial_tracked",
                        other.id()))
                .isPositive();
    }

    @Test
    void theVatCodesAreAddedOnlyWhenChosen() throws Exception {
        var preview = json(query(admin, pack("grocery-shop") + "/preview?sections=TAXES,UNITS,CATEGORIES,ITEMS"));
        assertThat(state(preview, "TAXES:LK-2025.1")).isEqualTo("CREATE");
        apply("grocery-shop", List.of("TAXES", "UNITS", "CATEGORIES", "ITEMS"));
        assertThat(row("SELECT regime,regime_version FROM tax_settings WHERE tenant_id=?", t.id()))
                .containsEntry("regime", "LK")
                .containsEntry("regime_version", "2025.1");
        // The rest of the pack can follow later; the codes are not added twice.
        var later = json(query(admin, pack("grocery-shop") + "/preview?sections=TAXES"));
        assertThat(state(later, "TAXES:LK-2025.1")).isEqualTo("EXISTS");
        apply("grocery-shop", null);
        assertThat(count("pos_price_entries")).isEqualTo(22);
    }

    @Test
    void theWorkspacesOwnRecordsAreNeverOverwritten() throws Exception {
        String cakes = id();
        update("INSERT INTO item_categories(id,tenant_id,name,description) VALUES(?,?,'cakes','Ours')", cakes, t.id());
        update(
                "INSERT INTO waste_expiry_days(tenant_id,category_id,days,updated_by) VALUES(?,?,5,?)",
                t.id(),
                cakes,
                admin.id());
        String mine = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,'PKG-BK-CK-CHOC-1KG','Our own chocolate cake','FINISHED_GOOD','pcs',3000,9)",
                mine,
                t.id());
        String conflict = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,'PKG-BK-BR-SANDWICH','Our flour','RAW_MATERIAL','kg',200,0)",
                conflict,
                t.id());
        String register = id();
        update(
                "INSERT INTO pos_registers(id,tenant_id,code,name,warehouse_id,receipt_prefix,header_text,created_by,updated_by) VALUES(?,?,'SHOP1','Our till',?,'S','Our header',?,?)",
                register,
                t.id(),
                t.finishedWarehouse(),
                admin.id(),
                admin.id());

        var preview = json(query(admin, pack("bakery-shop") + "/preview"));
        assertThat(state(preview, "CATEGORIES:Cakes")).isEqualTo("EXISTS");
        assertThat(state(preview, "ITEMS:PKG-BK-CK-CHOC-1KG")).isEqualTo("EXISTS");
        assertThat(state(preview, "REORDER_RULES:PKG-BK-CK-CHOC-1KG")).isEqualTo("EXISTS");
        assertThat(state(preview, "ITEMS:PKG-BK-BR-SANDWICH")).isEqualTo("CONFLICT");
        assertThat(state(preview, "TILL:MAIN")).isEqualTo("EXISTS");
        assertThat(state(preview, "EXPIRY_ALERTS:Cakes")).isEqualTo("EXISTS");
        assertThat(preview.get("canApply")).isEqualTo(false);

        command(admin, pack("bakery-shop") + "/apply", new IndustryCommands.Apply(null, null, null))
                .andExpect(status().isConflict());
        json(command(
                        admin,
                        pack("bakery-shop") + "/apply",
                        new IndustryCommands.Apply(null, null, List.of("ITEMS:PKG-BK-BR-SANDWICH")))
                .andExpect(status().isOk()));

        assertThat(row("SELECT name,description FROM item_categories WHERE tenant_id=? AND id=?", t.id(), cakes))
                .containsEntry("name", "cakes")
                .containsEntry("description", "Ours");
        assertThat(row("SELECT days FROM waste_expiry_days WHERE tenant_id=? AND category_id=?", t.id(), cakes))
                .containsEntry("days", 5);
        assertThat(row("SELECT name,type,uom,reorder_level FROM items WHERE tenant_id=? AND id=?", t.id(), mine))
                .containsEntry("name", "Our own chocolate cake")
                .containsEntry("type", "FINISHED_GOOD")
                .satisfies(r -> assertThat((java.math.BigDecimal) r.get("reorder_level"))
                        .isEqualByComparingTo("9"));
        assertThat(row("SELECT name,type,uom FROM items WHERE tenant_id=? AND id=?", t.id(), conflict))
                .containsEntry("name", "Our flour")
                .containsEntry("type", "RAW_MATERIAL");
        assertThat(count("pos_registers")).isEqualTo(1);
        assertThat(row("SELECT header_text FROM pos_registers WHERE tenant_id=? AND id=?", t.id(), register))
                .containsEntry("header_text", "Our header");
        // The workspace's own product is not a sample: removing the samples leaves it alone.
        assertThat(count(
                        "SELECT COUNT(*) FROM industry_package_objects WHERE tenant_id=? AND object_id IN (?,?)",
                        t.id(),
                        mine,
                        conflict))
                .isZero();
        command(admin, START + "/samples/remove", null).andExpect(status().isOk());
        assertThat(row("SELECT active FROM items WHERE tenant_id=? AND id=?", t.id(), mine))
                .containsEntry("active", true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void theSampleProductsAreRemovedInOneClickAndNeverComeBack() throws Exception {
        command(admin, START + "/samples/remove", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("no sample products")));
        apply("grocery-shop", null);
        String key = "samples-" + id().substring(0, 8);
        var removed = json(command(admin, START + "/samples/remove", null, key).andExpect(status().isOk()));
        assertThat(removed.get("removed")).isEqualTo(22);
        assertThat(removed.get("prices_ended")).isEqualTo(22);
        assertThat(removed.get("quick_keys_removed")).isEqualTo(22);
        assertThat((List<String>) removed.get("skus")).hasSize(22).allMatch(s -> s.startsWith("PKG-GR-"));
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku LIKE 'PKG-GR-%' AND active", t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku LIKE 'PKG-GR-%'", t.id()))
                .isEqualTo(22); // deactivated, never deleted
        assertThat(count("SELECT COUNT(*) FROM pos_price_entries WHERE tenant_id=? AND active", t.id()))
                .isZero();
        assertThat(count("pos_quick_keys")).isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='START_PACK_SAMPLES_REMOVED'",
                        t.id()))
                .isEqualTo(1);
        // The same key replays the result; a new key finds nothing left.
        assertThat(json(command(admin, START + "/samples/remove", null, key)).get("removed"))
                .isEqualTo(22);
        command(admin, START + "/samples/remove", null).andExpect(status().isConflict());

        // Re-applying the pack prices nothing again: the removed samples stay removed.
        var preview = json(query(admin, pack("grocery-shop") + "/preview"));
        assertThat(entries(preview, "PRICES")).allMatch(e -> "EXISTS".equals(e.get("status")));
        command(admin, pack("grocery-shop") + "/apply", new IndustryCommands.Apply(null, null, null))
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM pos_price_entries WHERE tenant_id=? AND active", t.id()))
                .isZero();
        assertThat(((Map<String, Object>) json(query(admin, START)).get("samples")).get("active"))
                .isEqualTo(0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void theShopPagesAndOverviewCardsCanBeSwitched() throws Exception {
        var features = new StartPackCommands.Features(List.of("WASTE"), List.of("SALES_TODAY", "LOW_STOCK"));
        command(admin, START + "/features", features)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("Choose your shop type first")));
        assertThat(json(query(admin, "/api/auth/me")).get("shop")).isNull();

        apply("bakery-shop", List.of("SHOP_PROFILE"));
        var me = (Map<String, Object>) json(query(admin, "/api/auth/me")).get("shop");
        assertThat(me.get("type")).isEqualTo("BAKERY");
        assertThat((List<String>) me.get("hiddenPages")).isEmpty();
        assertThat((List<String>) me.get("overviewCards")).contains("CAKE_ORDERS");

        var described = json(command(admin, START + "/features", features).andExpect(status().isOk()));
        assertThat((List<String>) described.get("features")).containsExactly("WASTE");
        assertThat((List<String>) described.get("hiddenPages"))
                .contains("/bake-plan", "/margins", "/branches", "/wholesale")
                .doesNotContain("/waste");
        var cashier = createUser(t.id(), "SALES");
        var theirs = (Map<String, Object>) json(query(cashier, "/api/auth/me")).get("shop");
        assertThat((List<String>) theirs.get("overviewCards")).containsExactly("SALES_TODAY", "LOW_STOCK");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='SHOP_FEATURES_UPDATED'",
                        t.id()))
                .isEqualTo(1);

        command(admin, START + "/features", new StartPackCommands.Features(List.of("NOPE"), List.of("SALES_TODAY")))
                .andExpect(status().isConflict());
        command(admin, START + "/features", new StartPackCommands.Features(List.of(), List.of("NOPE")))
                .andExpect(status().isConflict());
    }

    @Test
    @SuppressWarnings("unchecked")
    void provisioningAppliesThePackWithoutTheVatCodes() throws Exception {
        var result = TenantContext.call(
                t.id(),
                () -> packages.applyForProvisioning(
                        t.id(), admin.id(), "bakery-shop", null, null, "prov-" + id().substring(0, 8)));
        assertThat(result.get("version")).isEqualTo("1.0.0");
        assertThat(count("SELECT COUNT(*) FROM tax_settings WHERE tenant_id=? AND regime IS NOT NULL", t.id()))
                .isZero();
        assertThat(count("shop_profiles")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku LIKE 'PKG-BK-%'", t.id()))
                .isEqualTo(23);
        var state =
                (Map<String, Object>) json(query(admin, "/api/state?days=7")).get("start_pack");
        assertThat(state.get("firstRun")).isEqualTo(false);
        assertThat(((Map<String, Object>) state.get("shop")).get("package")).isEqualTo("bakery-shop");
        assertThat(((Number) state.get("samples")).intValue()).isEqualTo(23);
    }

    @Test
    void onlyAdministratorsAndOnlyTheirOwnWorkspace() throws Exception {
        @SuppressWarnings("unchecked")
        var state =
                (Map<String, Object>) json(query(admin, "/api/state?days=7")).get("start_pack");
        assertThat(state).containsEntry("firstRun", true);
        for (String role : List.of("PLANNER", "SALES", "FINANCE", "VIEWER")) {
            var other = createUser(t.id(), role);
            query(other, START).andExpect(status().isForbidden());
            command(other, START + "/samples/remove", null).andExpect(status().isForbidden());
            command(other, START + "/features", new StartPackCommands.Features(List.of(), List.of("SALES_TODAY")))
                    .andExpect(status().isForbidden());
            command(other, pack("grocery-shop") + "/apply", new IndustryCommands.Apply(null, null, null))
                    .andExpect(status().isForbidden());
            assertThat(json(query(other, "/api/state?days=7"))).doesNotContainKey("start_pack");
        }
        apply("grocery-shop", null);
        var otherTenant = createTenant();
        var otherAdmin = createUser(otherTenant.id(), "ADMIN");
        var theirs = json(query(otherAdmin, START).andExpect(status().isOk()));
        assertThat(theirs.get("profile")).isNull();
        assertThat(theirs.get("firstRun")).isEqualTo(true);
        command(otherAdmin, START + "/samples/remove", null).andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND active", t.id()))
                .isEqualTo(22);
    }
}
