package lk.dexlanka.erp.sourcing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.catalog.ItemCommands;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.FieldAccess;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.procurement.ProcurementCommands;
import lk.dexlanka.erp.procurement.PurchaseOrderService;
import lk.dexlanka.erp.sales.SalesCommands;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V111 review fixes: lifecycle on approval, draft edits, planning drafts, sales confirmation and dispatch; purchase-unit
 * conversions a link buys in; the V104 primary supplier kept as the preferred link; supplier fallback, foreign prices,
 * the suggestion cap and inactive warehouses; FINANCE and warehouse-scoped sessions; cost fields and lifecycle details.
 */
class ItemSourcingReviewTest extends IntegrationTestBase {
    @Autowired
    PurchaseOrderService orders;

    @Autowired
    ReorderPlanner planner;

    String t, raw, finished, resin, carton, bottle, supplier, supplier2, customer;
    Actor admin, plannerUser, planner2, warehouse, salesRep;

    @BeforeEach
    void fixture() {
        var tenant = createTenant("Sourcing review fixture");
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
                "INSERT INTO item_unit_conversions(id,tenant_id,item_id,unit_code,factor,purchase,sales) VALUES(?,?,?,'bag',25,true,false)",
                id(),
                t,
                resin);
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
    static List<Map<String, Object>> list(Map<String, Object> m, String key) {
        return (List<Map<String, Object>>) m.get(key);
    }

    void lifecycle(String item, String status, String reason) throws Exception {
        post(plannerUser, "/api/items/" + item + "/lifecycle", new SourcingCommands.Lifecycle(status, reason, null));
    }

    static String due() {
        return LocalDate.now().plusDays(7).toString();
    }

    static ProcurementCommands.Order purchase(String supplierId, ProcurementCommands.OrderLine... lines) {
        return new ProcurementCommands.Order(supplierId, null, due(), "", List.of(lines));
    }

    static ProcurementCommands.OrderLine buy(String lineId, String item, String quantity) {
        return new ProcurementCommands.OrderLine(lineId, item, bd(quantity), null, bd("9"), null);
    }

    SalesCommands.Order sale(String notes, SalesCommands.Line... lines) {
        return new SalesCommands.Order(customer, null, due(), notes, List.of(lines));
    }

    static SalesCommands.Line sell(String lineId, String item, String quantity) {
        return new SalesCommands.Line(lineId, item, bd(quantity), bd("20"), null, null);
    }

    String onlyLine(String table, String column, String orderId) {
        return str(row("SELECT id FROM " + table + " WHERE " + column + "=?", orderId), "id");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> line(Map<String, Object> plan, String sku) {
        for (var g : list(plan, "groups"))
            for (var l : (List<Map<String, Object>>) g.get("lines")) if (sku.equals(l.get("sku"))) return l;
        throw new AssertionError("No suggestion for " + sku);
    }

    // ------------------------------------------------------------------ purchasing lifecycle

    @Test
    void discontinuedItemsStayOnDraftsButAreNeverApprovedNorDraftedFromPlanning() throws Exception {
        String submitted = str(orders.create(plannerUser, purchase(supplier, buy(null, resin, "10")), id()), "id");
        orders.submit(plannerUser, submitted, id());
        assertThat(str(row("SELECT status FROM purchase_orders WHERE id=?", submitted), "status"))
                .isEqualTo("SUBMITTED");
        String draft = str(orders.create(plannerUser, purchase(supplier, buy(null, resin, "5")), id()), "id");
        String kept = onlyLine("purchase_order_lines", "purchase_order_id", draft);
        lifecycle(resin, "DISCONTINUED", "Range ended");

        command(planner2, "/api/purchases/orders/" + submitted + "/approve", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value(containsString(
                                "has SKU RM-1, which is discontinued; remove the line before the order is approved")));
        // A draft edit keeps the line it already had; a new line of the item is refused.
        var edit = new ProcurementCommands.Order(supplier, null, due(), "Call first", List.of(buy(kept, resin, "5")));
        command(plannerUser, "/api/purchases/orders/" + draft, edit).andExpect(status().isOk());
        command(
                        plannerUser,
                        "/api/purchases/orders/" + draft,
                        purchase(supplier, buy(kept, resin, "5"), buy(null, resin, "1")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value(containsString("SKU RM-1 is discontinued; it cannot be put on new purchase orders")));
        assertThat(count("SELECT COUNT(*) FROM purchase_order_lines WHERE purchase_order_id=?", draft))
                .isEqualTo(1);

        // Planning drafts leave the discontinued material out and draft the rest from the V111 preferred link.
        post(plannerUser, "/api/items/" + carton + "/suppliers", link(supplier2, null));
        var made = post(
                warehouse,
                "/api/purchases/recommendations",
                new ProcurementCommands.Recommendations(
                        List.of(
                                new ProcurementCommands.Recommendation(resin, bd("5"), null),
                                new ProcurementCommands.Recommendation(carton, bd("10"), null)),
                        null));
        assertThat(made.get("count")).isEqualTo(1);
        assertThat(list(made, "purchases").getFirst()).containsEntry("supplierId", supplier2);
        assertThat(list(made, "skipped"))
                .singleElement()
                .satisfies(s -> assertThat(s)
                        .containsEntry("itemId", resin)
                        .containsEntry("lifecycleStatus", "DISCONTINUED")
                        .containsEntry("reason", "SKU RM-1 is discontinued; it cannot be put on new purchase orders"));
        var none = post(
                warehouse,
                "/api/purchases/recommendations",
                new ProcurementCommands.Recommendations(
                        List.of(new ProcurementCommands.Recommendation(resin, bd("5"), null)), null));
        assertThat(none.get("count")).isEqualTo(0);
        var sources = list(
                json(query(warehouse, "/api/purchases/sources?items=" + carton + "," + resin)
                        .andExpect(status().isOk())),
                "items");
        assertThat(sources)
                .extracting(r -> r.get("sku") + ":" + r.get("supplier_id") + ":" + r.get("lifecycle_status"))
                .containsExactlyInAnyOrder("PK-1:" + supplier2 + ":ACTIVE", "RM-1:" + supplier + ":DISCONTINUED");
    }

    // ------------------------------------------------------------------ sales lifecycle

    @Test
    void blockedGoodsStayOnDraftsButAreNeverConfirmedNorDispatched() throws Exception {
        String lot = openingStock(admin, bottle, finished, "50", "10");
        String draft = str(post(salesRep, "/api/sales/orders", sale("", sell(null, bottle, "5"))), "id");
        String draftLine = onlyLine("sales_order_lines", "sales_order_id", draft);
        String confirmed = str(post(salesRep, "/api/sales/orders", sale("", sell(null, bottle, "4"))), "id");
        post(salesRep, "/api/sales/orders/" + confirmed + "/confirm", null);
        String confirmedLine = onlyLine("sales_order_lines", "sales_order_id", confirmed);
        lifecycle(bottle, "BLOCKED", "Quality hold");

        command(salesRep, "/api/sales/orders/" + draft, sale("Hold for the customer", sell(draftLine, bottle, "5")))
                .andExpect(status().isOk());
        command(salesRep, "/api/sales/orders/" + draft, sale("", sell(draftLine, bottle, "5"), sell(null, bottle, "1")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("SKU FG-1 is blocked; it cannot be sold")));
        command(salesRep, "/api/sales/orders/" + draft + "/confirm", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value(containsString(
                                "has SKU FG-1, which is blocked; remove the line before the order is confirmed")));
        var dispatch = new SalesCommands.DispatchLine("DN-1", List.of(new SalesCommands.Allocation(lot, bd("4"))));
        String path = "/api/sales/orders/" + confirmed + "/lines/" + confirmedLine + "/dispatch";
        command(warehouse, path, dispatch)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("SKU FG-1 is blocked; it cannot be dispatched")));
        assertThat(count("SELECT COUNT(*) FROM deliveries WHERE tenant_id=?", t))
                .isZero();

        // Released again, the confirmed order ships.
        lifecycle(bottle, "ACTIVE", null);
        command(warehouse, path, dispatch).andExpect(status().isOk());
        assertThat(count("SELECT COUNT(*) FROM deliveries WHERE tenant_id=?", t))
                .isEqualTo(1);
    }

    // ------------------------------------------------------------------ conversions

    @Test
    @SuppressWarnings("unchecked")
    void aConversionALinkBuysInKeepsItsFactorAndDriftIsFlagged() throws Exception {
        var linked = post(
                plannerUser,
                "/api/items/" + resin + "/suppliers",
                new SourcingCommands.SupplierLink(
                        supplier, "PT-HD", "bag", bd("1"), bd("2"), bd("250"), null, 5, null, null));
        String conversions = "/api/items/" + resin + "/conversions";
        String refusal =
                "SKU RM-1 is bought in bag from Polymer Traders; change that supplier link's purchase unit first";
        command(plannerUser, conversions, new ItemCommands.Conversion("bag", bd("20"), true, false))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString(refusal)));
        command(plannerUser, conversions, new ItemCommands.Conversion("bag", bd("25"), false, false))
                .andExpect(status().isConflict());
        command(plannerUser, conversions + "/bag/remove", Map.of())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString(refusal)));
        command(plannerUser, conversions, new ItemCommands.Conversion("bag", bd("25"), true, true))
                .andExpect(status().isOk());
        // Once the link buys in kg the bag may change.
        String edit = "/api/items/" + resin + "/suppliers/" + linked.get("id");
        post(
                plannerUser,
                edit,
                new SourcingCommands.SupplierLink(
                        supplier, "PT-HD", "kg", bd("25"), null, bd("10"), null, 5, null, null));
        command(plannerUser, conversions, new ItemCommands.Conversion("bag", bd("20"), true, false))
                .andExpect(status().isOk());

        // Drift planted below the API: the link's unit has no conversion left. The supplier stays, its terms do not.
        post(
                plannerUser,
                edit,
                new SourcingCommands.SupplierLink(
                        supplier, "PT-HD", "bag", bd("1"), bd("2"), bd("250"), null, 5, null, null));
        withTriggersOff(db -> db.update(
                "DELETE FROM item_unit_conversions WHERE tenant_id=? AND item_id=? AND unit_code='bag'", t, resin));
        post(
                warehouse,
                "/api/items/" + resin + "/stock-levels",
                new SourcingCommands.StockLevel(raw, bd("0"), bd("100"), bd("300"), null));
        var l = line(TenantContext.call(t, () -> planner.plan(t, null, null, false)), "RM-1");
        assertThat(l)
                .containsEntry("supplier_id", supplier)
                .containsEntry("supplier_source", "PREFERRED")
                .containsEntry("purchase_unit", "kg")
                .containsEntry("price_source", "STANDARD");
        assertThat(l.get("pack_size")).isNull();
        assertThat(dec(l.get("suggested_purchase_quantity"))).isEqualByComparingTo("300");
        assertThat(dec(l.get("estimated_value"))).isEqualByComparingTo("2400");
        assertThat(str(l, "link_warning")).contains("buys in bag, which SKU RM-1 no longer converts");
    }

    // ------------------------------------------------------------------ V104 primary supplier

    @Test
    void thePrimarySupplierOfTheItemFormIsThePreferredLink() throws Exception {
        String retail = "/api/items/" + resin + "/retail";
        post(plannerUser, retail, new ItemCommands.Retail(null, supplier, "PT-1", "AMBIENT", null, true, true));
        var links = rows(
                "SELECT supplier_id,preferred,supplier_item_code,purchase_unit FROM item_suppliers WHERE item_id=? ORDER BY created_at,id",
                resin);
        assertThat(links)
                .singleElement()
                .satisfies(l -> assertThat(l)
                        .containsEntry("supplier_id", supplier)
                        .containsEntry("preferred", true)
                        .containsEntry("supplier_item_code", "PT-1")
                        .containsEntry("purchase_unit", "kg"));

        post(plannerUser, "/api/items/" + resin + "/suppliers", link(supplier2, false));
        var moved = new ItemCommands.Retail(null, supplier2, "PC-9", "AMBIENT", null, true, true);
        post(plannerUser, retail, moved);
        assertThat(rows("SELECT supplier_id,preferred,supplier_item_code FROM item_suppliers WHERE item_id=?", resin))
                .extracting(l -> l.get("supplier_id") + ":" + l.get("preferred") + ":" + l.get("supplier_item_code"))
                .containsExactlyInAnyOrder(supplier + ":false:PT-1", supplier2 + ":true:PC-9");
        assertThat(row("SELECT primary_supplier_id,supplier_sku FROM items WHERE id=?", resin))
                .containsEntry("primary_supplier_id", supplier2)
                .containsEntry("supplier_sku", "PC-9");
        long linkEvents =
                count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action LIKE 'ITEM_SUPPLIER_%'", t);
        post(plannerUser, retail, moved);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action LIKE 'ITEM_SUPPLIER_%'", t))
                .isEqualTo(linkEvents);
        command(plannerUser, retail, new ItemCommands.Retail(null, null, null, "AMBIENT", null, true, true))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("SKU RM-1 has 2 supplier links")));

        // An item still naming only a V104 supplier keeps it when its first link is added.
        update("UPDATE items SET primary_supplier_id=?,supplier_sku='OLD-1' WHERE id=?", supplier, carton);
        post(warehouse, "/api/items/" + carton + "/suppliers", link(supplier2, null));
        assertThat(rows("SELECT supplier_id,preferred,supplier_item_code FROM item_suppliers WHERE item_id=?", carton))
                .extracting(l -> l.get("supplier_id") + ":" + l.get("preferred") + ":" + l.get("supplier_item_code"))
                .containsExactlyInAnyOrder(supplier + ":true:OLD-1", supplier2 + ":false:null");
        assertThat(str(row("SELECT primary_supplier_id FROM items WHERE id=?", carton), "primary_supplier_id"))
                .isEqualTo(supplier);

        // A new item with a primary supplier gets its link.
        var body = new LinkedHashMap<String, Object>();
        body.put("sku", "RM-2");
        body.put("name", "Recycled resin");
        body.put("type", "RAW_MATERIAL");
        body.put("uom", "kg");
        body.put("standardCost", 6);
        body.put("reorderLevel", 0);
        body.put("primarySupplierId", supplier);
        body.put("supplierSku", "PT-R2");
        String created = str(post(plannerUser, "/api/items", body), "id");
        assertThat(row("SELECT supplier_id,preferred,supplier_item_code FROM item_suppliers WHERE item_id=?", created))
                .containsEntry("supplier_id", supplier)
                .containsEntry("preferred", true)
                .containsEntry("supplier_item_code", "PT-R2");
    }

    // ------------------------------------------------------------------ suggestions

    @Test
    void suggestionsFallBackFromAnInactiveSupplierPriceForeignTermsAndAreCapped() throws Exception {
        post(
                plannerUser,
                "/api/items/" + resin + "/suppliers",
                new SourcingCommands.SupplierLink(supplier, null, null, null, null, bd("10"), "USD", 5, null, null));
        post(
                plannerUser,
                "/api/items/" + resin + "/suppliers",
                new SourcingCommands.SupplierLink(supplier2, null, null, null, null, bd("9"), null, 3, false, null));
        post(
                warehouse,
                "/api/items/" + resin + "/stock-levels",
                new SourcingCommands.StockLevel(raw, bd("0"), bd("100"), bd("300"), null));
        post(
                warehouse,
                "/api/items/" + carton + "/stock-levels",
                new SourcingCommands.StockLevel(finished, bd("0"), bd("10"), null, bd("40")));

        // A foreign agreed price is shown but the order is costed in the workspace currency: standard, then last price.
        var foreign = line(TenantContext.call(t, () -> planner.plan(t, null, null, false)), "RM-1");
        assertThat(foreign).containsEntry("currency", "USD").containsEntry("price_source", "AGREED");
        assertThat(dec(foreign.get("unit_price"))).isEqualByComparingTo("10");
        assertThat(dec(foreign.get("po_unit_cost"))).isEqualByComparingTo("8");
        assertThat(dec(foreign.get("estimated_value"))).isEqualByComparingTo("2400");
        String po = str(orders.create(plannerUser, purchase(supplier, buy(null, resin, "10")), id()), "id");
        orders.submit(plannerUser, po, id());
        orders.approve(planner2, po, id());
        var last = line(TenantContext.call(t, () -> planner.plan(t, null, null, false)), "RM-1");
        assertThat(dec(last.get("po_unit_cost"))).isEqualByComparingTo("9");
        assertThat(dec(last.get("suggested_quantity"))).isEqualByComparingTo("290");
        assertThat(dec(last.get("estimated_value"))).isEqualByComparingTo("2610");

        // The preferred supplier made inactive: the next active link is used, with its own terms.
        update("UPDATE partners SET active=false WHERE id=?", supplier);
        var alternate = line(TenantContext.call(t, () -> planner.plan(t, null, null, false)), "RM-1");
        assertThat(alternate)
                .containsEntry("supplier_id", supplier2)
                .containsEntry("supplier_source", "ALTERNATE")
                .containsEntry("currency", "LKR")
                .containsEntry("lead_time_days", 3);
        assertThat(dec(alternate.get("po_unit_cost"))).isEqualByComparingTo("9");

        // At most `limit` lines in answer order.
        var capped = json(
                query(plannerUser, "/api/purchases/reorder-suggestions?limit=1").andExpect(status().isOk()));
        assertThat(capped)
                .containsEntry("lineCount", 1)
                .containsEntry("totalLineCount", 2)
                .containsEntry("truncated", true);
        assertThat(list(capped, "groups"))
                .singleElement()
                .satisfies(g ->
                        assertThat(g).containsEntry("supplier_id", supplier2).containsEntry("line_count", 1));
        query(plannerUser, "/api/purchases/reorder-suggestions?limit=0").andExpect(status().isConflict());
        assertThat(TenantContext.call(t, () -> planner.plan(t, null, null, false)))
                .containsEntry("truncated", false);

        // Rows of an inactive warehouse are not planned.
        update("UPDATE warehouses SET active=false WHERE id=?", finished);
        assertThat(TenantContext.call(t, () -> planner.plan(t, null, null, false)))
                .containsEntry("lineCount", 1);
    }

    // ------------------------------------------------------------------ roles and fields

    @Test
    @SuppressWarnings("unchecked")
    void financeAndScopedSessionsAreRefusedAndPricesAndLifecycleDetailsAreGuarded() throws Exception {
        var finance = createUser(t, "FINANCE");
        query(finance, "/api/items/" + resin + "/sourcing").andExpect(status().isForbidden());
        query(finance, "/api/purchases/reorder-suggestions").andExpect(status().isForbidden());
        command(finance, "/api/items/" + resin + "/suppliers", link(supplier, null))
                .andExpect(status().isForbidden());
        var scoped = createUser(t, "PLANNER");
        update("UPDATE users SET warehouse_scoped=true WHERE tenant_id=? AND id=?", t, scoped.id());
        query(scoped, "/api/items/" + resin + "/sourcing")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WAREHOUSE_SCOPE_REQUIRED"));
        query(scoped, "/api/purchases/reorder-suggestions")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WAREHOUSE_SCOPE_REQUIRED"));
        command(scoped, "/api/items/" + resin + "/suppliers", link(supplier, null))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WAREHOUSE_SCOPE_REQUIRED"));
        assertThat(count("SELECT COUNT(*) FROM item_suppliers WHERE item_id=?", resin))
                .isZero();

        // Supplier prices are purchase prices; a suggestion's unit_price is one too.
        assertThat(FieldAccess.hiddenFields("SALES")).contains("agreed_price", "last_price", "estimated_value");
        assertThat(FieldAccess.hiddenFields("WAREHOUSE"))
                .doesNotContain("agreed_price", "last_price", "estimated_value");
        var body = Map.of(
                "groups",
                List.of(Map.of(
                        "estimated_value",
                        1,
                        "lines",
                        List.of(Map.of("unit_price", 2, "agreed_price", 3, "sku", "RM-1")))));
        var redacted = (Map<String, Object>) FieldAccess.redact("SALES", "/api/purchases/reorder-suggestions", body);
        var group = (Map<String, Object>) ((List<Object>) redacted.get("groups")).getFirst();
        assertThat(group).doesNotContainKey("estimated_value");
        assertThat((List<Object>) group.get("lines")).containsExactly(Map.of("sku", "RM-1"));
        assertThat(FieldAccess.redact("SALES", "/api/sales/orders/{id}", Map.of("unit_price", 2)))
                .isEqualTo(Map.of("unit_price", 2));
        assertThat(FieldAccess.redact("PLANNER", "/api/purchases/reorder-suggestions", body))
                .isEqualTo(body);

        // Lifecycle reason, replacement and author stay on the sourcing panel; whole-row item reads keep the status.
        lifecycle(resin, "BLOCKED", "Supplier recall");
        var lookup = list(json(query(salesRep, "/api/lookups/items?q=RM-1").andExpect(status().isOk())), "items")
                .getFirst();
        assertThat(lookup)
                .containsEntry("lifecycle_status", "BLOCKED")
                .doesNotContainKeys(
                        "lifecycle_reason", "lifecycle_replacement_id", "lifecycle_changed_by", "lifecycle_changed_at");
        var state = json(query(warehouse, "/api/state").andExpect(status().isOk()));
        var stateItem = list(state, "items").stream()
                .filter(i -> "RM-1".equals(i.get("sku")))
                .findFirst()
                .orElseThrow();
        assertThat(stateItem).containsEntry("lifecycle_status", "BLOCKED").doesNotContainKey("lifecycle_reason");
        var panel = json(query(warehouse, "/api/items/" + resin + "/sourcing").andExpect(status().isOk()));
        assertThat((Map<String, Object>) panel.get("item")).containsEntry("lifecycle_reason", "Supplier recall");
        assertThat((Map<String, Object>) state.get("replenishment")).containsEntry("blocked_items", 1);
    }
}
