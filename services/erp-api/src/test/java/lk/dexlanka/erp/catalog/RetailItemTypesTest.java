package lk.dexlanka.erp.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * V104 (MB-6a and Bakery POS P0.3b): retail item types, the retail catalogue fields, kit components, the type-change
 * command and its refusals, and the stock rules the database enforces for items without stock.
 */
class RetailItemTypesTest extends IntegrationTestBase {
    TestTenant tenant;
    String t;
    Actor admin, planner, warehouse, viewer;
    String supplier;

    @BeforeEach
    void fixture() {
        tenant = createTenant("Retail types fixture");
        t = tenant.id();
        admin = createUser(t, "ADMIN");
        planner = createUser(t, "PLANNER");
        warehouse = createUser(t, "WAREHOUSE");
        viewer = createUser(t, "VIEWER");
        supplier = partner("Harbour Party Supplies", "SUPPLIER");
    }

    // ------------------------------------------------------------------ helpers

    String partner(String name, String type) {
        String id = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,?,?)", id, t, name, type);
        return id;
    }

    CatalogCommands.Item item(String sku, String type, String uom) {
        return new CatalogCommands.Item(sku, sku + " item", type, uom, bd("10"), bd("0"));
    }

    CatalogCommands.Item retailItem(
            String sku,
            String type,
            String uom,
            String brand,
            String supplierId,
            String supplierSku,
            String storage,
            String reorderLevel,
            String reorderPoint,
            Boolean soldAtPos,
            Boolean purchasable) {
        return new CatalogCommands.Item(
                sku,
                sku + " item",
                type,
                uom,
                bd("10"),
                bd(reorderLevel),
                null,
                null,
                bd("0"),
                0,
                brand,
                supplierId,
                supplierSku,
                storage,
                reorderPoint == null ? null : bd(reorderPoint),
                soldAtPos,
                purchasable);
    }

    String create(Actor actor, CatalogCommands.Item c) throws Exception {
        return str(json(command(actor, "/api/items", c).andExpect(status().isOk())), "id");
    }

    Map<String, Object> ok(Actor actor, String path, Object body) throws Exception {
        return json(command(actor, path, body).andExpect(status().isOk()));
    }

    Map<String, Object> item(String id) {
        return row("SELECT * FROM items WHERE tenant_id=? AND id=?", t, id);
    }

    ItemCommands.Retail retail(String brand, String supplierId, String supplierSku, String reorderPoint) {
        return new ItemCommands.Retail(
                brand, supplierId, supplierSku, "CHILLED", reorderPoint == null ? null : bd(reorderPoint), true, true);
    }

    static ItemCommands.Kit kit(Object... idAndQuantity) {
        var lines = new java.util.ArrayList<ItemCommands.KitComponent>();
        for (int i = 0; i < idAndQuantity.length; i += 2)
            lines.add(new ItemCommands.KitComponent((String) idAndQuantity[i], bd((String) idAndQuantity[i + 1])));
        return new ItemCommands.Kit(lines);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Map<String, Object> body, String key) {
        return (List<Map<String, Object>>) body.get(key);
    }

    // ------------------------------------------------------------------ creation and retail fields

    @Test
    void itemCreationReplaysARequestSavedBeforeTheRetailFieldsWereAdded() throws Exception {
        var request = item("FG-LEGACY", "FINISHED_GOOD", "pcs");
        String itemId = create(planner, request);
        String key = id();
        var previousPayload = s.decode("""
                {"sku":"FG-LEGACY","name":"FG-LEGACY item","type":"FINISHED_GOOD","uom":"pcs",
                 "standardCost":10,"reorderLevel":0,"description":null,"categoryId":null,
                 "reorderQuantity":null,"leadTimeDays":null}
                """);
        update(
                "INSERT INTO idempotency_keys(tenant_id,request_key,action,payload_hash,response) VALUES(?,?,'item',?,?::jsonb)",
                t,
                key,
                Store.sha256(s.encode(previousPayload)),
                s.encode(Map.of("id", itemId)));

        command(planner, "/api/items", request, key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(itemId));
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku='FG-LEGACY'", t))
                .isEqualTo(1);
    }

    @Test
    void serviceVariantsRequireZeroSafetyStock() throws Exception {
        String family = str(
                ok(
                        planner,
                        "/api/item-templates",
                        new ItemCommands.Template(
                                "WRAPPING",
                                "Gift wrapping",
                                null,
                                "SERVICE",
                                "pcs",
                                null,
                                List.of(new ItemCommands.Attribute("Style", List.of("Ribbon"))))),
                "id");
        String path = "/api/item-templates/" + family + "/variants";
        var attributes = Map.of("Style", "Ribbon");
        command(
                        planner,
                        path,
                        new ItemCommands.GenerateVariants(
                                List.of(new ItemCommands.Variant(attributes, "SV-WRAP", null, bd("10"), bd("1")))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("holds no stock")));
        ok(
                planner,
                path,
                new ItemCommands.GenerateVariants(
                        List.of(new ItemCommands.Variant(attributes, "SV-WRAP", null, bd("10"), bd("0")))));
        assertThat(row("SELECT type,reorder_level FROM items WHERE tenant_id=? AND sku='SV-WRAP'", t))
                .containsEntry("type", "SERVICE")
                .satisfies(row -> assertThat(dec(row.get("reorder_level"))).isZero());
    }

    @Test
    void eachRetailTypeIsCreatedWithItsDefaultsAndBadCombinationsAreRefused() throws Exception {
        String tool = create(planner, item("TG-NOZ", "TRADING_GOOD", "pcs"));
        String sugar = create(planner, item("CN-SUG", "CONSUMABLE", "kg"));
        String service = create(planner, item("SV-DEC", "SERVICE", "pcs"));
        String delivery = create(planner, item("NS-DEL", "NON_STOCK", "pcs"));
        String voucher = create(planner, item("DG-GV", "DIGITAL", "pcs"));
        String hamper = create(planner, item("KT-HAM", "KIT", "pcs"));
        String cake = create(planner, item("MT-CAKE", "MADE_TO_ORDER", "kg"));
        String bread = create(planner, item("FG-BRD", "FINISHED_GOOD", "pcs"));
        for (var id : List.of(tool, sugar, service, delivery, voucher))
            assertThat(item(id))
                    .containsEntry("storage_condition", "AMBIENT")
                    .containsEntry("sold_at_pos", true)
                    .containsEntry("purchasable", true);
        // Finished goods, kits and made-to-order items are made or assembled here, never bought in.
        for (var id : List.of(hamper, cake, bread))
            assertThat(item(id)).containsEntry("purchasable", false).containsEntry("sold_at_pos", true);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ITEM_CREATED'", t))
                .isEqualTo(8);

        // Full retail fields on creation.
        String nozzle = create(
                planner,
                retailItem(
                        "TG-N2",
                        "TRADING_GOOD",
                        "pcs",
                        "Sugarcraft",
                        supplier,
                        "HPS-118",
                        "AMBIENT",
                        "5",
                        "12",
                        true,
                        true));
        assertThat(item(nozzle))
                .containsEntry("brand", "Sugarcraft")
                .containsEntry("primary_supplier_id", supplier)
                .containsEntry("supplier_sku", "HPS-118");
        assertThat(dec(item(nozzle).get("reorder_point"))).isEqualByComparingTo("12");

        // Refusals: a non-stocked type with planning levels, a reorder point below the safety stock or on a service, an
        // explicitly purchasable kit, a supplier SKU without a supplier, a customer as supplier.
        command(
                        planner,
                        "/api/items",
                        retailItem("SV-X", "SERVICE", "pcs", null, null, null, null, "2", null, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("holds no stock")));
        command(
                        planner,
                        "/api/items",
                        retailItem("SV-Y", "SERVICE", "pcs", null, null, null, null, "0", "3", null, null))
                .andExpect(status().isConflict());
        command(
                        planner,
                        "/api/items",
                        retailItem("TG-X", "TRADING_GOOD", "pcs", null, null, null, null, "5", "4", null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("below the safety stock")));
        command(planner, "/api/items", retailItem("KT-X", "KIT", "pcs", null, null, null, null, "0", null, null, true))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("never purchased")));
        command(
                        planner,
                        "/api/items",
                        retailItem("TG-Y", "TRADING_GOOD", "pcs", null, null, "ABC", null, "0", null, null, null))
                .andExpect(status().isConflict());
        String customer = partner("Walk-in Party", "CUSTOMER");
        command(
                        planner,
                        "/api/items",
                        retailItem("TG-Z", "TRADING_GOOD", "pcs", null, customer, null, null, "0", null, null, null))
                .andExpect(status().isConflict());
        command(
                        planner,
                        "/api/items",
                        retailItem("TG-W", "TRADING_GOOD", "pcs", null, null, null, "WARM", "0", null, null, null))
                .andExpect(status().isBadRequest());
        // Another workspace's supplier is not found.
        var other = createTenant("Other shop");
        String foreign = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Far Away Ltd','SUPPLIER')",
                foreign,
                other.id());
        command(
                        planner,
                        "/api/items",
                        retailItem("TG-V", "TRADING_GOOD", "pcs", null, foreign, null, null, "0", null, null, null))
                .andExpect(status().isNotFound());
        assertThat(count(
                        "SELECT COUNT(*) FROM items WHERE tenant_id=? AND (sku LIKE '%-X' OR sku IN ('SV-Y','TG-Y','TG-Z','TG-W','TG-V'))",
                        t))
                .isZero();
    }

    @Test
    void retailFieldsAreReplacedAuditedIdempotentAndReadBack() throws Exception {
        String cakes =
                str(ok(planner, "/api/item-categories", new ItemCommands.Category("Cake tools", null, null)), "id");
        String piping =
                str(ok(planner, "/api/item-categories", new ItemCommands.Category("Piping", cakes, null)), "id");
        String nozzle = create(
                planner,
                new CatalogCommands.Item(
                        "TG-NOZ",
                        "Piping nozzle",
                        "TRADING_GOOD",
                        "pcs",
                        bd("40"),
                        bd("4"),
                        null,
                        piping,
                        bd("20"),
                        3));
        String other = create(planner, item("TG-BOX", "TRADING_GOOD", "pcs"));
        String key = id();
        var body = retail("Sugarcraft", supplier, "HPS-1", "10");
        var first = json(
                command(planner, "/api/items/" + nozzle + "/retail", body, key).andExpect(status().isOk()));
        assertThat(first).containsEntry("status", "UPDATED");
        var replay = json(
                command(planner, "/api/items/" + nozzle + "/retail", body, key).andExpect(status().isOk()));
        assertThat(replay).isEqualTo(first);
        command(planner, "/api/items/" + nozzle + "/retail", retail("Other", null, null, null), key)
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ITEM_RETAIL_UPDATED'", t))
                .isEqualTo(1);
        var audit = row(
                "SELECT detail,changes::text AS changes FROM audit_events WHERE tenant_id=? AND action='ITEM_RETAIL_UPDATED'",
                t);
        assertThat(str(audit, "detail"))
                .contains("brand none → Sugarcraft")
                .contains("storage condition AMBIENT → CHILLED");
        assertThat(str(audit, "changes")).contains("Harbour Party Supplies");

        // Read model: brand, supplier, storage, top category and subcategory; filters by brand, type and subcategory.
        var detail = json(query(warehouse, "/api/items/" + nozzle).andExpect(status().isOk()));
        @SuppressWarnings("unchecked")
        var row = (Map<String, Object>) detail.get("item");
        assertThat(row)
                .containsEntry("brand", "Sugarcraft")
                .containsEntry("primary_supplier", "Harbour Party Supplies")
                .containsEntry("supplier_sku", "HPS-1")
                .containsEntry("storage_condition", "CHILLED")
                .containsEntry("stocked", true)
                .containsEntry("category", "Piping")
                .containsEntry("subcategory", "Piping")
                .containsEntry("top_category", "Cake tools")
                .containsEntry("sold_at_pos", true)
                .containsEntry("purchasable", true);
        var byBrand = json(query(warehouse, "/api/items?brand=sugarcraft").andExpect(status().isOk()));
        assertThat(list(byBrand, "items")).extracting(i -> i.get("id")).containsExactly(nozzle);
        assertThat(list(byBrand, "brands"))
                .singleElement()
                .satisfies(b -> assertThat(b).containsEntry("brand", "Sugarcraft"));
        assertThat(list(json(query(warehouse, "/api/items?brand=none")), "items"))
                .extracting(i -> i.get("id"))
                .containsExactly(other);
        assertThat(list(json(query(warehouse, "/api/items?category=" + cakes)), "items"))
                .extracting(i -> i.get("id"))
                .containsExactly(nozzle);
        @SuppressWarnings("unchecked")
        var facets = (Map<String, Object>) byBrand.get("facets");
        assertThat(facets).containsKeys("TRADING_GOOD", "KIT", "MADE_TO_ORDER", "SERVICE");
        assertThat(list(json(query(warehouse, "/api/items?type=TRADING_GOOD")), "items"))
                .hasSize(2);

        // Validation: a reorder point below the safety stock (4), a supplier SKU alone; permissions and other tenants.
        command(planner, "/api/items/" + nozzle + "/retail", retail("Sugarcraft", supplier, null, "3"))
                .andExpect(status().isConflict());
        command(planner, "/api/items/" + nozzle + "/retail", retail("Sugarcraft", null, "HPS-1", null))
                .andExpect(status().isConflict());
        command(warehouse, "/api/items/" + nozzle + "/retail", body).andExpect(status().isForbidden());
        command(viewer, "/api/items/" + nozzle + "/retail", body).andExpect(status().isForbidden());
        var stranger = createUser(createTenant("Stranger").id(), "ADMIN");
        command(stranger, "/api/items/" + nozzle + "/retail", body).andExpect(status().isNotFound());
        // The safety stock cannot be raised above the reorder point.
        command(
                        planner,
                        "/api/items/" + nozzle,
                        new ItemCommands.EditItem(
                                "TG-NOZ", "Piping nozzle", null, piping, "pcs", bd("40"), bd("11"), bd("20"), 3))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("reorder point")));
    }

    // ------------------------------------------------------------------ type changes

    @Test
    void theTypeChangesOnlyWhileTheItemHasNoHistory() throws Exception {
        String tool = create(
                planner,
                new CatalogCommands.Item(
                        "TG-1", "Cake leveller", "TRADING_GOOD", "pcs", bd("90"), bd("4"), null, null, bd("12"), 2));
        // Without history the type changes, and the planning levels go with a non-stocked type.
        String key = id();
        var toService = new ItemCommands.SetType("SERVICE");
        var changed = json(
                command(planner, "/api/items/" + tool + "/type", toService, key).andExpect(status().isOk()));
        assertThat(changed).containsEntry("type", "SERVICE");
        assertThat(list(changed, "changes").toString()).contains("cleared");
        assertThat(json(command(planner, "/api/items/" + tool + "/type", toService, key)
                        .andExpect(status().isOk())))
                .isEqualTo(changed);
        assertThat(item(tool)).containsEntry("type", "SERVICE");
        assertThat(dec(item(tool).get("reorder_level"))).isZero();
        assertThat(dec(item(tool).get("reorder_qty"))).isZero();
        var audit = row(
                "SELECT reference,detail,changes::text AS changes FROM audit_events WHERE tenant_id=? AND action='ITEM_TYPE_CHANGED'",
                t);
        assertThat(audit).containsEntry("reference", "TG-1");
        assertThat(str(audit, "changes")).contains("TRADING_GOOD").contains("SERVICE");
        command(planner, "/api/items/" + tool + "/type", toService).andExpect(status().isConflict());
        // To a kit: whole units only, and a kit is never purchased.
        ok(planner, "/api/items/" + tool + "/type", new ItemCommands.SetType("KIT"));
        assertThat(item(tool)).containsEntry("type", "KIT").containsEntry("purchasable", false);
        String sugar = create(planner, item("CN-SUG", "CONSUMABLE", "kg"));
        command(planner, "/api/items/" + sugar + "/type", new ItemCommands.SetType("KIT"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("whole units")));

        // Stock fixes the type, in the command and in the database.
        String stocked = create(planner, item("TG-2", "TRADING_GOOD", "pcs"));
        openingStock(admin, stocked, tenant.rawWarehouse(), "5", "3");
        command(planner, "/api/items/" + stocked + "/type", new ItemCommands.SetType("CONSUMABLE"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("stock movements")));
        assertThatThrownBy(() -> update("UPDATE items SET type='CONSUMABLE' WHERE tenant_id=? AND id=?", t, stocked))
                .hasMessageContaining("keeps its type");
        var detail = json(query(warehouse, "/api/items/" + stocked));
        @SuppressWarnings("unchecked")
        var usage = (Map<String, Object>) detail.get("usage");
        assertThat(usage).containsEntry("typeLocked", true);
        assertThat(str(usage, "typeLockReason")).contains("stock movements");

        // A document (a BOM line) fixes it too.
        String fg = create(planner, item("FG-CAKE", "FINISHED_GOOD", "pcs"));
        String flour = create(planner, item("RM-FL", "RAW_MATERIAL", "kg"));
        ok(
                planner,
                "/api/boms",
                new CatalogCommands.Bom(
                        fg, "R1", bd("1"), bd("1"), List.of(new CatalogCommands.BomLine(flour, bd("0.5")))));
        command(planner, "/api/items/" + flour + "/type", new ItemCommands.SetType("CONSUMABLE"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("documents or postings")));
        var fresh = json(query(warehouse, "/api/items/" + sugar));
        @SuppressWarnings("unchecked")
        var freshUsage = (Map<String, Object>) fresh.get("usage");
        assertThat(freshUsage).containsEntry("typeLocked", false);

        // Permissions and other tenants.
        command(warehouse, "/api/items/" + sugar + "/type", new ItemCommands.SetType("TRADING_GOOD"))
                .andExpect(status().isForbidden());
        var stranger = createUser(createTenant("Stranger").id(), "ADMIN");
        command(stranger, "/api/items/" + sugar + "/type", new ItemCommands.SetType("TRADING_GOOD"))
                .andExpect(status().isNotFound());
        command(planner, "/api/items/" + sugar + "/type", new ItemCommands.SetType("GADGET"))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ kits

    @Test
    void kitComponentsAreStockedItemsInWholeKitsAndLockTheirShape() throws Exception {
        String hamper = create(planner, item("KT-HAM", "KIT", "pcs"));
        String candle = create(planner, item("TG-CAN", "TRADING_GOOD", "pcs"));
        String sugar = create(planner, item("CN-SUG", "CONSUMABLE", "kg"));
        String service = create(planner, item("SV-DEC", "SERVICE", "pcs"));
        String other = create(planner, item("KT-OTH", "KIT", "pcs"));
        String path = "/api/items/" + hamper + "/kit";

        command(planner, "/api/items/" + candle + "/kit", kit(sugar, "1")).andExpect(status().isConflict());
        command(planner, path, kit(hamper, "1")).andExpect(status().isConflict());
        command(planner, path, kit(service, "1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("stocked items")));
        command(planner, path, kit(other, "1")).andExpect(status().isConflict());
        command(planner, path, kit(candle, "1.5"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("decimal")));
        command(planner, path, kit(candle, "1", candle, "2")).andExpect(status().isConflict());
        command(warehouse, path, kit(candle, "2")).andExpect(status().isForbidden());

        String key = id();
        var body = kit(candle, "2", sugar, "0.25");
        var saved = json(command(planner, path, body, key).andExpect(status().isOk()));
        assertThat(list(saved, "components")).extracting(c -> c.get("sku")).containsExactly("TG-CAN", "CN-SUG");
        assertThat(json(command(planner, path, body, key).andExpect(status().isOk())))
                .isEqualTo(saved);
        assertThat(str(
                        row("SELECT detail FROM audit_events WHERE tenant_id=? AND action='ITEM_KIT_UPDATED'", t),
                        "detail"))
                .contains("2 pcs TG-CAN, 0.25 kg CN-SUG");
        openingStock(admin, candle, tenant.finishedWarehouse(), "9", "50");
        openingStock(admin, sugar, tenant.finishedWarehouse(), "0.6", "400");
        var detail = json(query(warehouse, "/api/items/" + hamper));
        assertThat(list(detail, "kit")).hasSize(2);
        // 9 candles make 4 kits, 0.6 kg sugar 2: two whole kits.
        assertThat(dec(detail.get("kitAvailable"))).isEqualByComparingTo("2");
        assertThat(list(json(query(warehouse, "/api/items/" + candle)), "kitOf"))
                .extracting(k -> k.get("sku"))
                .containsExactly("KT-HAM");

        // The kit's components fix its type and unit; a component keeps a stocked type and its unit.
        command(planner, "/api/items/" + hamper + "/type", new ItemCommands.SetType("TRADING_GOOD"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("components")));
        assertThatThrownBy(() -> update("UPDATE items SET uom='box' WHERE tenant_id=? AND id=?", t, hamper))
                .hasMessageContaining("Remove the components");
        String spare = create(planner, item("TG-SP", "TRADING_GOOD", "pcs"));
        ok(planner, "/api/items/" + other + "/kit", kit(spare, "1"));
        command(planner, "/api/items/" + spare + "/type", new ItemCommands.SetType("SERVICE"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("component of kit KT-OTH")));
        // The database refuses a component without stock even outside the command.
        assertThatThrownBy(() -> update(
                        "INSERT INTO item_kit_components(id,tenant_id,kit_item_id,component_item_id,position,quantity) VALUES(?,?,?,?,9,1)",
                        id(),
                        t,
                        hamper,
                        service))
                .hasMessageContaining("stocked");
        // Clearing the list frees the kit again.
        ok(planner, "/api/items/" + other + "/kit", new ItemCommands.Kit(List.of()));
        assertThat(count("SELECT COUNT(*) FROM item_kit_components WHERE tenant_id=? AND kit_item_id=?", t, other))
                .isZero();
        var stranger = createUser(createTenant("Stranger").id(), "ADMIN");
        command(stranger, path, kit(candle, "1")).andExpect(status().isNotFound());
        command(planner, path, kit(stranger.id(), "1")).andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ stock rules

    @Test
    void itemsWithoutStockHaveNoLotsAndAreNoBomMaterial() throws Exception {
        String service = create(planner, item("SV-DEC", "SERVICE", "pcs"));
        String cake = create(planner, item("MT-CAKE", "MADE_TO_ORDER", "kg"));
        String kit = create(planner, item("KT-HAM", "KIT", "pcs"));
        for (var id : List.of(service, cake, kit))
            assertThatThrownBy(() -> openingStock(admin, id, tenant.finishedWarehouse(), "1", "1"))
                    .hasMessageContaining("has no lots, stock movements or counts");
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=?", t)).isZero();
        String fg = create(planner, item("FG-CAKE", "FINISHED_GOOD", "pcs"));
        command(
                        planner,
                        "/api/boms",
                        new CatalogCommands.Bom(
                                fg, "R1", bd("1"), bd("1"), List.of(new CatalogCommands.BomLine(service, bd("1")))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("cannot be a BOM component")));
        // Planning levels stay at zero on an item without stock.
        command(
                        planner,
                        "/api/items/" + service,
                        new ItemCommands.EditItem(
                                "SV-DEC", "Decoration", null, null, "pcs", bd("10"), bd("1"), bd("0"), 0))
                .andExpect(status().isConflict());
        assertThatThrownBy(() -> update("UPDATE items SET reorder_level=1 WHERE tenant_id=? AND id=?", t, service))
                .isInstanceOf(Exception.class);
        BigDecimal level = dec(item(service).get("reorder_level"));
        assertThat(level).isZero();
    }
}
