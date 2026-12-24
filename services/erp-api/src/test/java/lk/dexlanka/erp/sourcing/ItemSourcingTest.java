package lk.dexlanka.erp.sourcing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.procurement.ProcurementCommands;
import lk.dexlanka.erp.procurement.PurchaseOrderService;
import lk.dexlanka.erp.sales.SalesCommands;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V111 (MB-6d): supplier links with exactly one preferred link, warehouse stock levels and the reorder suggestion math
 * (reservations, approved and draft purchase orders shared over warehouses, minimum order and packs), lifecycle blocks
 * on purchase, sales and till lines, substitutes and compatibility, roles, tenant isolation and idempotent retries.
 */
class ItemSourcingTest extends IntegrationTestBase {
    @Autowired
    PurchaseOrderService orders;

    @Autowired
    ReorderPlanner planner;

    String t, raw, finished, resin, carton, bottle, supplier, supplier2, customer;
    Actor admin, plannerUser, planner2, warehouse, salesRep;

    @BeforeEach
    void fixture() {
        var tenant = createTenant("Sourcing fixture");
        t = tenant.id();
        raw = tenant.rawWarehouse();
        finished = tenant.finishedWarehouse();
        update("UPDATE warehouses SET code='A-RAW' WHERE id=?", raw);
        update("UPDATE warehouses SET code='B-FIN' WHERE id=?", finished);
        admin = createUser(t, "ADMIN");
        plannerUser = createUser(t, "PLANNER");
        planner2 = createUser(t, "PLANNER");
        warehouse = createUser(t, "WAREHOUSE");
        salesRep = createUser(t, "SALES");
        resin = id();
        carton = id();
        bottle = id();
        supplier = id();
        supplier2 = id();
        customer = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level,lead_time_days) VALUES(?,?,'RM-1','HDPE resin','RAW_MATERIAL','kg',8,0,7),(?,?,'PK-1','Carton','PACKAGING','pcs',30,0,3),(?,?,'FG-1','Bottle','FINISHED_GOOD','pcs',10,0,0)",
                resin,
                t,
                carton,
                t,
                bottle,
                t);
        update(
                "INSERT INTO item_unit_conversions(id,tenant_id,item_id,unit_code,factor,purchase,sales) VALUES(?,?,?,'bag',25,true,false),(?,?,?,'box',3,false,true)",
                id(),
                t,
                resin,
                id(),
                t,
                carton);
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Polymer Traders','SUPPLIER'),(?,?,'Pack Co','SUPPLIER'),(?,?,'Customer Co','CUSTOMER')",
                supplier,
                t,
                supplier2,
                t,
                customer,
                t);
    }

    static SourcingCommands.SupplierLink link(String supplierId, Boolean preferred) {
        return new SourcingCommands.SupplierLink(supplierId, null, null, null, null, null, null, null, preferred, null);
    }

    Map<String, Object> post(Actor actor, String path, Object body) throws Exception {
        return json(command(actor, path, body).andExpect(status().isOk()));
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> list(Map<String, Object> m, String key) {
        return (List<Map<String, Object>>) m.get(key);
    }

    // ------------------------------------------------------------------ supplier links

    @Test
    void supplierLinksKeepExactlyOnePreferredAndWriteItThroughToTheItem() throws Exception {
        String base = "/api/items/" + resin + "/suppliers";
        var first = post(warehouse, base, link(supplier, false));
        assertThat(first.get("preferred")).isEqualTo(true);
        assertThat(first.get("preferredLinkId")).isEqualTo(first.get("id"));
        var second = post(
                plannerUser,
                base,
                new SourcingCommands.SupplierLink(
                        supplier2, "PC-77", "bag", bd("2"), bd("4"), bd("12000"), "USD", 21, null, "Imported"));
        assertThat(second.get("preferred")).isEqualTo(false);
        assertThat(str(row("SELECT primary_supplier_id FROM items WHERE id=?", resin), "primary_supplier_id"))
                .isEqualTo(supplier);

        // Marking the second preferred moves the flag and the item's primary supplier and supplier SKU.
        var moved = post(plannerUser, base + "/" + second.get("id") + "/preferred", Map.of());
        assertThat(moved.get("preferredLinkId")).isEqualTo(second.get("id"));
        assertThat(row("SELECT primary_supplier_id,supplier_sku FROM items WHERE id=?", resin))
                .containsEntry("primary_supplier_id", supplier2)
                .containsEntry("supplier_sku", "PC-77");
        assertThat(count("SELECT COUNT(*) FROM item_suppliers WHERE item_id=? AND preferred", resin))
                .isEqualTo(1);

        // The preferred link cannot be unflagged; a duplicate supplier, a customer, a finished good and a unit that is
        // not purchased are refused.
        command(plannerUser, base + "/" + second.get("id"), link(supplier2, false))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("mark another supplier preferred instead")));
        command(plannerUser, base, link(supplier, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("already a supplier of SKU RM-1")));
        command(plannerUser, base, link(customer, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("is a customer")));
        command(plannerUser, "/api/items/" + bottle + "/suppliers", link(supplier, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("made, not bought")));
        command(
                        plannerUser,
                        "/api/items/" + carton + "/suppliers",
                        new SourcingCommands.SupplierLink(
                                supplier, null, "box", null, null, null, null, null, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("is not purchased in box")));

        // The panel lists the preferred link first, with its factor.
        var panel = json(query(warehouse, "/api/items/" + resin + "/sourcing").andExpect(status().isOk()));
        var suppliers = list(panel, "suppliers");
        assertThat(suppliers).extracting(r -> r.get("supplier_id")).containsExactly(supplier2, supplier);
        assertThat(dec(suppliers.getFirst().get("purchase_factor"))).isEqualByComparingTo("25");
        assertThat(suppliers.getFirst().get("currency")).isEqualTo("USD");
        assertThat(suppliers.get(1).get("currency")).isEqualTo("LKR");
        assertThat(((Number) suppliers.get(1).get("lead_time_days")).intValue()).isEqualTo(7);

        // Removing the preferred link promotes the remaining one; removing the last clears the item fields.
        var removed = post(plannerUser, base + "/" + second.get("id") + "/remove", Map.of());
        assertThat(removed.get("preferredLinkId")).isEqualTo(first.get("id"));
        assertThat(str(row("SELECT primary_supplier_id FROM items WHERE id=?", resin), "primary_supplier_id"))
                .isEqualTo(supplier);
        post(plannerUser, base + "/" + first.get("id") + "/remove", Map.of());
        assertThat(row("SELECT primary_supplier_id FROM items WHERE id=?", resin)
                        .get("primary_supplier_id"))
                .isNull();
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action LIKE 'ITEM_SUPPLIER_%' AND entity_id=?",
                        t, resin))
                .isEqualTo(5);

        // The database keeps one preferred link per item whatever writes it.
        post(plannerUser, base, link(supplier, null));
        post(plannerUser, base, link(supplier2, null));
        assertThatThrownBy(() -> update("UPDATE item_suppliers SET preferred=true WHERE item_id=?", resin))
                .hasMessageContaining("item_suppliers_one_preferred");
        assertThatThrownBy(() -> update("UPDATE item_suppliers SET preferred=false WHERE item_id=?", resin))
                .hasMessageContaining("needs exactly one preferred supplier");
    }

    // ------------------------------------------------------------------ reorder suggestions

    @Test
    @SuppressWarnings("unchecked")
    void reorderSuggestionsCountReservationsAndOpenOrdersAndRoundToSupplierPacks() throws Exception {
        String lot = openingStock(admin, resin, raw, "100", "8");
        update("UPDATE stock_balances SET reserved=30 WHERE tenant_id=? AND lot_id=?", t, lot);
        post(
                plannerUser,
                "/api/items/" + resin + "/suppliers",
                new SourcingCommands.SupplierLink(
                        supplier, "PT-HD", null, bd("25"), bd("100"), bd("10"), null, 5, null, null));
        post(
                warehouse,
                "/api/items/" + resin + "/stock-levels",
                new SourcingCommands.StockLevel(raw, bd("50"), bd("120"), bd("300"), null));
        post(
                warehouse,
                "/api/items/" + resin + "/stock-levels",
                new SourcingCommands.StockLevel(finished, bd("0"), bd("10"), null, bd("50")));
        // 40 kg approved and open, 10 kg on a draft.
        String approved = str(orders.create(plannerUser, order(supplier, resin, "40"), id()), "id");
        orders.submit(plannerUser, approved, id());
        orders.approve(planner2, approved, id());
        orders.create(plannerUser, order(supplier, resin, "10"), id());
        // Cartons: item-level fields only, no supplier.
        update("UPDATE items SET reorder_level=20,reorder_point=40,reorder_qty=100 WHERE id=?", carton);

        var plan = json(query(plannerUser, "/api/purchases/reorder-suggestions").andExpect(status().isOk()));
        assertThat(plan.get("currency")).isEqualTo("LKR");
        var groups = list(plan, "groups");
        assertThat(groups).extracting(g -> g.get("supplier_id")).containsExactly(supplier, null);
        var lines = (List<Map<String, Object>>) groups.getFirst().get("lines");
        assertThat(lines).extracting(l -> l.get("warehouse_code")).containsExactly("A-RAW", "B-FIN");

        // A-RAW: available 100 - 30 = 70; it takes the 40 on order and the 10 pending (target 300) -> position 120 at
        // the reorder point; 300 - 120 = 180 rounded up to 25 kg packs = 200 kg at the agreed 10.
        var a = lines.getFirst();
        assertThat(dec(a.get("available"))).isEqualByComparingTo("70");
        assertThat(dec(a.get("reserved"))).isEqualByComparingTo("30");
        assertThat(dec(a.get("on_order"))).isEqualByComparingTo("40");
        assertThat(dec(a.get("pending"))).isEqualByComparingTo("10");
        assertThat(dec(a.get("position"))).isEqualByComparingTo("120");
        assertThat(dec(a.get("suggested_quantity"))).isEqualByComparingTo("200");
        assertThat(dec(a.get("suggested_purchase_quantity"))).isEqualByComparingTo("200");
        assertThat(a.get("price_source")).isEqualTo("AGREED");
        assertThat(dec(a.get("estimated_value"))).isEqualByComparingTo("2000");
        assertThat(a.get("supplier_source")).isEqualTo("PREFERRED");
        assertThat(a.get("expected_date"))
                .isEqualTo(LocalDate.now(lk.dexlanka.erp.platform.Store.BUSINESS_ZONE)
                        .plusDays(5)
                        .toString());
        // B-FIN: nothing left to share; position 0, reorder 50 raised to the 100 kg minimum order.
        var b = lines.get(1);
        assertThat(dec(b.get("on_order"))).isEqualByComparingTo("0");
        assertThat(dec(b.get("item_on_order"))).isEqualByComparingTo("40");
        assertThat(dec(b.get("suggested_quantity"))).isEqualByComparingTo("100");
        assertThat(b.get("below_min")).isEqualTo(false);
        // Cartons: item scope, no stock, shortfall 40 -> the reorder quantity 100, standard cost, no supplier.
        var c = ((List<Map<String, Object>>) groups.get(1).get("lines")).getFirst();
        assertThat(c.get("scope")).isEqualTo("ITEM");
        assertThat(c.get("warehouse_id")).isNull();
        assertThat(dec(c.get("suggested_quantity"))).isEqualByComparingTo("100");
        assertThat(c.get("price_source")).isEqualTo("STANDARD");
        assertThat(dec(c.get("po_unit_cost"))).isEqualByComparingTo("30");
        assertThat(plan.get("lineCount")).isEqualTo(3);

        // Without the reservation A-RAW would sit above its reorder point.
        update("UPDATE stock_balances SET reserved=0 WHERE tenant_id=? AND lot_id=?", t, lot);
        var after = TenantContext.call(t, () -> planner.plan(t, raw, null, false));
        assertThat((Integer) after.get("lineCount")).isZero();

        // Filters, and lifecycle: a phase-out item only with includePhaseOut, discontinued never.
        var bySupplier = json(query(warehouse, "/api/purchases/reorder-suggestions?supplierId=" + supplier2)
                .andExpect(status().isOk()));
        assertThat(list(bySupplier, "groups")).isEmpty();
        post(
                plannerUser,
                "/api/items/" + carton + "/lifecycle",
                new SourcingCommands.Lifecycle("PHASE_OUT", "Range change", null));
        assertThat(list(TenantContext.call(t, () -> planner.plan(t, null, null, false)), "groups"))
                .extracting(g -> g.get("supplier_id"))
                .containsExactly(supplier);
        assertThat(((Map<String, Object>) TenantContext.call(t, () -> planner.plan(t, null, null, false))
                                .get("skipped"))
                        .get("phase_out"))
                .isEqualTo(1);
        // B-FIN and, included again, the phase-out cartons (A-RAW is covered since the reservation went).
        assertThat(TenantContext.call(t, () -> planner.plan(t, null, null, true))
                        .get("lineCount"))
                .isEqualTo(2);
        post(
                plannerUser,
                "/api/items/" + carton + "/lifecycle",
                new SourcingCommands.Lifecycle("DISCONTINUED", "Range ended", null));
        assertThat(((Map<String, Object>) TenantContext.call(t, () -> planner.plan(t, null, null, true))
                                .get("skipped"))
                        .get("discontinued"))
                .isEqualTo(1);

        // The state key carries the attention counts for planners and warehouse staff only.
        var state = json(query(warehouse, "/api/state").andExpect(status().isOk()));
        var replenishment = (Map<String, Object>) state.get("replenishment");
        // Cheap counts on available stock before open orders: A-RAW (100 at 120) and B-FIN (0 at 10); cartons are
        // discontinued. The suggestions above net the open orders.
        assertThat(replenishment)
                .containsEntry("below_reorder_point", 2)
                .containsEntry("below_min", 0)
                .containsEntry("without_supplier", 0)
                .containsEntry("discontinued_items", 1)
                .doesNotContainKey("top");
        assertThat(json(query(salesRep, "/api/state").andExpect(status().isOk())))
                .doesNotContainKey("replenishment");
    }

    ProcurementCommands.Order order(String supplierId, String item, String quantity) {
        return new ProcurementCommands.Order(
                supplierId,
                null,
                LocalDate.now().plusDays(7).toString(),
                "",
                List.of(new ProcurementCommands.OrderLine(null, item, bd(quantity), null, bd("9"), null)));
    }

    @Test
    void stockLevelsValidateAndListWithItemAndWarehouseNames() throws Exception {
        String path = "/api/items/" + resin + "/stock-levels";
        command(warehouse, path, new SourcingCommands.StockLevel(raw, bd("50"), bd("40"), bd("100"), null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("cannot be below the minimum")));
        command(warehouse, path, new SourcingCommands.StockLevel(raw, bd("50"), null, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("maximum (order up to) or a reorder quantity")));
        command(warehouse, path, new SourcingCommands.StockLevel(raw, bd("50"), null, bd("20"), null))
                .andExpect(status().isConflict());
        command(
                        warehouse,
                        "/api/items/" + carton + "/stock-levels",
                        new SourcingCommands.StockLevel(raw, bd("1.5"), null, bd("10"), null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("at most 0 decimals")));
        var created = post(warehouse, path, new SourcingCommands.StockLevel(raw, bd("50"), null, bd("100"), null));
        assertThat(created.get("created")).isEqualTo(true);
        var replaced = post(warehouse, path, new SourcingCommands.StockLevel(raw, bd("60"), bd("70"), bd("200"), null));
        assertThat(replaced.get("created")).isEqualTo(false);
        assertThat(replaced.get("id")).isEqualTo(created.get("id"));
        assertThat(dec(row("SELECT reorder_point FROM item_stock_levels WHERE id=?", created.get("id"))
                        .get("reorder_point")))
                .isEqualByComparingTo("70");

        var page = json(
                query(plannerUser, "/api/items/stock-levels?belowOnly=true").andExpect(status().isOk()));
        var row = list(page, "items").getFirst();
        assertThat(row)
                .containsEntry("sku", "RM-1")
                .containsEntry("name", "HDPE resin")
                .containsEntry("uom", "kg")
                .containsEntry("warehouse", "Raw")
                .containsEntry("warehouse_code", "A-RAW")
                .containsEntry("below_reorder_point", true);

        // Warehouse levels are item setup: they neither lock the SKU nor the type, but keep the item stocked.
        assertThat(row("SELECT item_is_referenced(?,?) AS r,item_has_history(?,?) AS h", t, resin, t, resin))
                .containsEntry("r", false)
                .containsEntry("h", false);
        assertThatThrownBy(() -> update("UPDATE items SET type='SERVICE' WHERE id=?", resin))
                .hasMessageContaining("Remove the warehouse stock levels of SKU RM-1");
        post(warehouse, path + "/" + raw + "/remove", Map.of());
        command(warehouse, path + "/" + raw + "/remove", Map.of()).andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ lifecycle

    @Test
    void lifecycleBlocksNewPurchasesAndSalesWithAClearMessage() throws Exception {
        String lifecycle = "/api/items/" + resin + "/lifecycle";
        command(plannerUser, lifecycle, new SourcingCommands.Lifecycle("DISCONTINUED", " ", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("Give a reason")));
        command(plannerUser, lifecycle, new SourcingCommands.Lifecycle("BLOCKED", "Recall", carton))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("names a replacement")));
        command(plannerUser, lifecycle, new SourcingCommands.Lifecycle("ACTIVE", null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("already active")));

        // A draft written while active; then phase-out still buys, discontinued refuses new lines and the submit.
        String draft = str(orders.create(plannerUser, order(supplier, resin, "10"), id()), "id");
        post(plannerUser, lifecycle, new SourcingCommands.Lifecycle("PHASE_OUT", "Moving to PK-1", carton));
        command(plannerUser, "/api/purchases/orders", order(supplier, resin, "5"))
                .andExpect(status().isOk());
        var result = post(plannerUser, lifecycle, new SourcingCommands.Lifecycle("DISCONTINUED", "Range ended", null));
        assertThat(result).containsEntry("status", "DISCONTINUED").containsEntry("previousStatus", "PHASE_OUT");
        assertThat(((Number) result.get("openPurchaseLines")).intValue()).isEqualTo(2);
        command(plannerUser, "/api/purchases/orders", order(supplier, resin, "5"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value(containsString("SKU RM-1 is discontinued; it cannot be put on new purchase orders")));
        command(plannerUser, "/api/purchases/orders/" + draft + "/submit", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value(containsString(
                                "which is discontinued; remove the line before the" + " order is submitted")));

        // An approved order of a blocked item is still received; a blocked finished good is not sold.
        post(
                plannerUser,
                "/api/items/" + bottle + "/lifecycle",
                new SourcingCommands.Lifecycle("BLOCKED", "Quality hold", null));
        command(
                        salesRep,
                        "/api/sales/orders",
                        new SalesCommands.Order(
                                customer,
                                null,
                                LocalDate.now().plusDays(3).toString(),
                                "",
                                List.of(new SalesCommands.Line(null, bottle, bd("10"), bd("20"), null, null))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("SKU FG-1 is blocked; it cannot be sold")));
        assertThatThrownBy(() -> update(
                        "INSERT INTO pos_sale_lines(id,tenant_id,sale_id,line_no,kind,item_id,description,unit,factor) VALUES(?,?,'none',1,'ITEM',?,'Bottle','pcs',1)",
                        id(),
                        t,
                        bottle))
                .hasMessageContaining("SKU FG-1 is blocked; it cannot be sold");

        var panel = json(query(plannerUser, "/api/items/" + resin + "/sourcing").andExpect(status().isOk()));
        @SuppressWarnings("unchecked")
        var item = (Map<String, Object>) panel.get("item");
        assertThat(item)
                .containsEntry("lifecycle_status", "DISCONTINUED")
                .containsEntry("lifecycle_reason", "Range ended");
        assertThat(list(panel, "lifecycleHistory"))
                .extracting(r -> r.get("from_status") + ">" + r.get("to_status"))
                .containsExactly("PHASE_OUT>DISCONTINUED", "ACTIVE>PHASE_OUT");
        assertThatThrownBy(() -> update("DELETE FROM item_lifecycle_events WHERE tenant_id=?", t))
                .hasMessageContaining("immutable");
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ITEM_LIFECYCLE_CHANGED'", t))
                .isEqualTo(3);
        // Lifecycle lookups carry the status for badges.
        var lookup = json(query(salesRep, "/api/lookups/items?q=FG-1").andExpect(status().isOk()));
        assertThat(list(lookup, "items"))
                .extracting(r -> r.get("lifecycle_status"))
                .containsExactly("BLOCKED");
    }

    // ------------------------------------------------------------------ substitutes and compatibility

    @Test
    void substitutesAreOneWayAndCompatibilityIsStoredOncePerPair() throws Exception {
        var sub = post(
                plannerUser,
                "/api/items/" + resin + "/substitutes",
                new SourcingCommands.Substitute(carton, 2, "Emergency only"));
        command(plannerUser, "/api/items/" + resin + "/substitutes", new SourcingCommands.Substitute(carton, 1, null))
                .andExpect(status().isConflict());
        command(plannerUser, "/api/items/" + resin + "/substitutes", new SourcingCommands.Substitute(resin, 1, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("cannot substitute itself")));
        post(
                plannerUser,
                "/api/items/" + resin + "/substitutes/" + sub.get("id"),
                new SourcingCommands.Substitute(carton, 1, null));
        assertThat(((Number) row("SELECT priority FROM item_substitutes WHERE id=?", sub.get("id"))
                                .get("priority"))
                        .intValue())
                .isEqualTo(1);
        var resinPanel = json(query(plannerUser, "/api/items/" + resin + "/sourcing"));
        var cartonPanel = json(query(plannerUser, "/api/items/" + carton + "/sourcing"));
        assertThat(list(resinPanel, "substitutes"))
                .extracting(r -> r.get("sku"))
                .containsExactly("PK-1");
        assertThat(list(cartonPanel, "substitutes")).isEmpty();
        assertThat(list(cartonPanel, "substituteFor"))
                .extracting(r -> r.get("sku"))
                .containsExactly("RM-1");

        post(
                plannerUser,
                "/api/items/" + bottle + "/lifecycle",
                new SourcingCommands.Lifecycle("DISCONTINUED", "Old mould", null));
        command(plannerUser, "/api/items/" + resin + "/substitutes", new SourcingCommands.Substitute(bottle, 1, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("is discontinued; it cannot be a substitute")));

        var pair = post(
                plannerUser,
                "/api/items/" + bottle + "/compatibility",
                new SourcingCommands.Compatibility(carton, null, null));
        command(
                        plannerUser,
                        "/api/items/" + carton + "/compatibility",
                        new SourcingCommands.Compatibility(bottle, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("already compatible with SKU FG-1")));
        post(
                plannerUser,
                "/api/items/" + carton + "/compatibility",
                new SourcingCommands.Compatibility(null, "PCO 1881 28 mm", null));
        command(
                        plannerUser,
                        "/api/items/" + carton + "/compatibility",
                        new SourcingCommands.Compatibility(null, "pco 1881 28 MM", null))
                .andExpect(status().isConflict());
        command(
                        plannerUser,
                        "/api/items/" + carton + "/compatibility",
                        new SourcingCommands.Compatibility(bottle, "X", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("not both")));
        var compat = list(json(query(plannerUser, "/api/items/" + carton + "/sourcing")), "compatibility");
        assertThat(compat)
                .extracting(r -> r.get("compatible_item_id") + "/" + r.get("model"))
                .containsExactly(bottle + "/null", "null/PCO 1881 28 mm");
        var search =
                json(query(warehouse, "/api/items/compatibility/search?q=1881").andExpect(status().isOk()));
        assertThat(list(search, "items")).extracting(r -> r.get("sku")).containsExactly("PK-1");
        // Either side removes the pair.
        post(plannerUser, "/api/items/" + carton + "/compatibility/" + pair.get("id") + "/remove", Map.of());
        assertThat(count("SELECT COUNT(*) FROM item_compatibility WHERE id=?", pair.get("id")))
                .isZero();
    }

    // ------------------------------------------------------------------ roles, tenants, idempotency

    @Test
    void rolesTenantIsolationAndIdempotentRetries() throws Exception {
        command(salesRep, "/api/items/" + resin + "/suppliers", link(supplier, null))
                .andExpect(status().isForbidden());
        query(salesRep, "/api/items/" + resin + "/sourcing").andExpect(status().isForbidden());
        query(salesRep, "/api/purchases/reorder-suggestions").andExpect(status().isForbidden());
        command(warehouse, "/api/items/" + resin + "/lifecycle", new SourcingCommands.Lifecycle("BLOCKED", "x", null))
                .andExpect(status().isForbidden());
        command(warehouse, "/api/items/" + resin + "/substitutes", new SourcingCommands.Substitute(carton, 1, null))
                .andExpect(status().isForbidden());

        var other = createTenant("Other sourcing tenant");
        var otherPlanner = createUser(other.id(), "PLANNER");
        command(otherPlanner, "/api/items/" + resin + "/suppliers", link(supplier, null))
                .andExpect(status().isNotFound());
        query(otherPlanner, "/api/items/" + resin + "/sourcing").andExpect(status().isNotFound());
        String otherSupplier = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Elsewhere','SUPPLIER')",
                otherSupplier,
                other.id());
        command(plannerUser, "/api/items/" + resin + "/suppliers", link(otherSupplier, null))
                .andExpect(status().isNotFound());
        command(
                        plannerUser,
                        "/api/items/" + resin + "/stock-levels",
                        new SourcingCommands.StockLevel(other.rawWarehouse(), bd("1"), null, bd("5"), null))
                .andExpect(status().isNotFound());
        query(plannerUser, "/api/purchases/reorder-suggestions?warehouseId=" + other.rawWarehouse())
                .andExpect(status().isNotFound());

        String key = id();
        var first = json(command(plannerUser, "/api/items/" + resin + "/suppliers", link(supplier, null), key)
                .andExpect(status().isOk()));
        var replay = json(command(plannerUser, "/api/items/" + resin + "/suppliers", link(supplier, null), key)
                .andExpect(status().isOk()));
        assertThat(replay.get("id")).isEqualTo(first.get("id"));
        assertThat(count("SELECT COUNT(*) FROM item_suppliers WHERE item_id=?", resin))
                .isEqualTo(1);
        command(plannerUser, "/api/items/" + resin + "/suppliers", link(supplier2, null), key)
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM item_suppliers WHERE item_id=?", resin))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ITEM_SUPPLIER_LINKED'", t))
                .isEqualTo(1);
    }
}
