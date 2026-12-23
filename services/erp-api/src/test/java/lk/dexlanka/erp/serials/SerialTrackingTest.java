package lk.dexlanka.erp.serials;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.inventory.InventoryCommands;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * V112 (MB-6b) serial units outside the till: item settings, registration on a lot (partial, never more than the lot's
 * stock without units, valid IMEI, unique per item and IMEIs across items), idempotent retries, transfers that move
 * the assigned units of their source lot, inspection/defect/scrap with the lot's quality status, the database guards on
 * history and tenant isolation.
 */
class SerialTrackingTest extends IntegrationTestBase {
    static final String IMEI_1 = "358472110000147";
    static final String IMEI_2 = "358472110000220";
    static final String IMEI_3 = "358472110000303";
    static final String IMEI_4 = "358472110000485";

    TestTenant t;
    Actor admin;
    Actor planner;
    Actor warehouse;
    String phone;

    @BeforeEach
    void phone() throws Exception {
        t = createTenant("Serial shop");
        admin = createUser(t.id(), "ADMIN");
        planner = createUser(t.id(), "PLANNER");
        warehouse = createUser(t.id(), "WAREHOUSE");
        phone = item("PH-1", "Phone", "TRADING_GOOD", "pcs");
        ok(planner, "/api/serials/items/" + phone + "/settings", imei(12));
    }

    String item(String sku, String name, String type, String uom) {
        String item = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,?,?,?,?,100,0)",
                item,
                t.id(),
                sku,
                name,
                type,
                uom);
        return item;
    }

    static SerialCommands.Settings imei(Integer months) {
        return new SerialCommands.Settings(true, "IMEI", months, months == null ? null : "SELLER");
    }

    Map<String, Object> ok(Actor a, String path, Object body) throws Exception {
        return json(command(a, path, body).andExpect(status().isOk()));
    }

    void refused(Actor a, String path, Object body, String detail) throws Exception {
        command(a, path, body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(detail));
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> items(Map<String, Object> body, String key) {
        return (List<Map<String, Object>>) body.get(key);
    }

    String unit(String serial) {
        return str(row("SELECT id FROM serial_units WHERE tenant_id=? AND serial_no=?", t.id(), serial), "id");
    }

    String statusOf(String serial) {
        return str(row("SELECT status FROM serial_units WHERE tenant_id=? AND serial_no=?", t.id(), serial), "status");
    }

    @Test
    void settingsNeedAStockedItemInWholePiecesAndStayWhileUnitsAreInStock() throws Exception {
        String service = item("SV-1", "Screen fitting", "SERVICE", "pcs");
        String cable = item("CB-1", "Cable", "TRADING_GOOD", "m");
        refused(
                planner,
                "/api/serials/items/" + service + "/settings",
                imei(null),
                "SKU SV-1 is a service item; only stocked items track serial numbers");
        refused(
                planner,
                "/api/serials/items/" + cable + "/settings",
                imei(null),
                "SKU CB-1 needs a whole count base unit (such as pcs) to track serial numbers");
        refused(
                planner,
                "/api/serials/items/" + phone + "/settings",
                new SerialCommands.Settings(true, "IMEI", 12, null),
                "Give both the warranty months and the warranty type, or neither");
        command(warehouse, "/api/serials/items/" + phone + "/settings", imei(6)).andExpect(status().isForbidden());

        assertThat(row(
                        "SELECT serial_tracked,serial_format,warranty_months,warranty_type FROM items WHERE tenant_id=? AND id=?",
                        t.id(),
                        phone))
                .containsEntry("serial_tracked", true)
                .containsEntry("serial_format", "IMEI")
                .containsEntry("warranty_months", 12)
                .containsEntry("warranty_type", "SELLER");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ITEM_SERIAL_SETTINGS_UPDATED'",
                        t.id()))
                .isEqualTo(1);

        String lot = openingStock(admin, phone, t.rawWarehouse(), "1", "100");
        ok(warehouse, "/api/serials/registrations", new SerialCommands.Registration(lot, List.of(IMEI_1)));
        refused(
                planner,
                "/api/serials/items/" + phone + "/settings",
                new SerialCommands.Settings(false, "IMEI", null, null),
                "SKU PH-1 has serial-tracked units in stock or sold; tracking stays on");
        refused(
                planner,
                "/api/serials/items/" + phone + "/settings",
                new SerialCommands.Settings(true, "ANY", null, null),
                "SKU PH-1 already has serial numbers; its serial format is fixed");
        // The database holds the same line outside the API.
        assertThatThrownBy(
                        () -> update("UPDATE items SET serial_tracked=false WHERE tenant_id=? AND id=?", t.id(), phone))
                .hasMessageContaining("has serial-tracked units in stock or sold");
    }

    /** A lot of {@code item} in a status set directly (opening value posted), for quality-status cases. */
    String lot(String item, String warehouseId, String quantity, String status) {
        String lot = id();
        update(
                "INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost) VALUES(?,?,?,?,?,?,'OPENING','TEST',100)",
                lot,
                t.id(),
                "LOT-" + lot.substring(0, 8),
                item,
                warehouseId,
                status);
        s.ledger(admin, lot, bd(quantity), "OPENING", "TEST_OPENING");
        return lot;
    }

    @Test
    void registrationTakesValidNewSerialsForStockWithoutUnits() throws Exception {
        String lot = openingStock(admin, phone, t.rawWarehouse(), "3", "100");
        refused(
                warehouse,
                "/api/serials/registrations",
                new SerialCommands.Registration(lot, List.of(IMEI_1, IMEI_2, IMEI_3, IMEI_4)),
                "Lot " + lotNumber(lot) + " has 3 pcs of SKU PH-1 without serial numbers: enter at most 3, not 4");
        refused(
                warehouse,
                "/api/serials/registrations",
                new SerialCommands.Registration(lot, List.of(IMEI_1, IMEI_2, "358472110000304")),
                "358472110000304 is not a valid IMEI (15 digits, Luhn check) for SKU PH-1");
        refused(
                warehouse,
                "/api/serials/registrations",
                new SerialCommands.Registration(lot, List.of(IMEI_1, IMEI_2, IMEI_1)),
                "Serial " + IMEI_1 + " of SKU PH-1 is entered more than once");
        command(planner, "/api/serials/registrations", new SerialCommands.Registration(lot, List.of(IMEI_1)))
                .andExpect(status().isForbidden());

        // A lot may be registered in parts (a lot of more than 500, or serials captured as boxes are opened).
        var body = new SerialCommands.Registration(lot, List.of(IMEI_1, " " + IMEI_2));
        String key = id();
        var first =
                json(command(warehouse, "/api/serials/registrations", body, key).andExpect(status().isOk()));
        assertThat(first).containsEntry("count", 2).containsEntry("lotId", lot).containsEntry("unregistered", 1);
        // An identical retry returns the stored result; the key cannot be reused for another body.
        var retry =
                json(command(warehouse, "/api/serials/registrations", body, key).andExpect(status().isOk()));
        assertThat(retry.get("id")).isEqualTo(first.get("id"));
        command(
                        warehouse,
                        "/api/serials/registrations",
                        new SerialCommands.Registration(lot, List.of(IMEI_1, IMEI_4)),
                        key)
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM serial_units WHERE tenant_id=?", t.id()))
                .isEqualTo(2);
        // IMEIs printed in digit groups are read without the spaces.
        ok(
                warehouse,
                "/api/serials/registrations",
                new SerialCommands.Registration(lot, List.of("35 847211 000030 3")));
        assertThat(count(
                        "SELECT COUNT(*) FROM serial_units WHERE tenant_id=? AND status='IN_STOCK' AND warehouse_id=? AND lot_id=?",
                        t.id(),
                        t.rawWarehouse(),
                        lot))
                .isEqualTo(3);
        assertThat(count(
                        "SELECT COUNT(*) FROM serial_unit_events WHERE tenant_id=? AND event='REGISTERED' AND seq=1",
                        t.id()))
                .isEqualTo(3);
        refused(
                warehouse,
                "/api/serials/registrations",
                new SerialCommands.Registration(lot, List.of(IMEI_4)),
                "Lot " + lotNumber(lot) + ": all 3 pcs already have serial numbers");

        // Unique per item: another lot of the phone cannot reuse a serial; another item may.
        String second = openingStock(admin, phone, t.rawWarehouse(), "1", "100");
        refused(
                warehouse,
                "/api/serials/registrations",
                new SerialCommands.Registration(second, List.of(IMEI_2)),
                "Serial " + IMEI_2 + " of SKU PH-1 is already registered");
        String tablet = item("TB-1", "Tablet", "TRADING_GOOD", "pcs");
        ok(planner, "/api/serials/items/" + tablet + "/settings", new SerialCommands.Settings(true, "ANY", null, null));
        String tabletLot = openingStock(admin, tablet, t.rawWarehouse(), "1", "100");
        ok(warehouse, "/api/serials/registrations", new SerialCommands.Registration(tabletLot, List.of(IMEI_2)));
        // An IMEI is one handset whatever the SKU: another IMEI item cannot take it.
        String handset = item("PH-2", "Phone, other colour", "TRADING_GOOD", "pcs");
        ok(planner, "/api/serials/items/" + handset + "/settings", imei(null));
        String handsetLot = openingStock(admin, handset, t.rawWarehouse(), "1", "100");
        refused(
                warehouse,
                "/api/serials/registrations",
                new SerialCommands.Registration(handsetLot, List.of(IMEI_2)),
                "IMEI " + IMEI_2 + " is already registered to SKU PH-1");
        // The unique indexes hold outside the API too.
        assertThatThrownBy(() -> update(
                        "INSERT INTO serial_units(id,tenant_id,item_id,serial_no,imei,status,warehouse_id,lot_id,registration_id,created_by) SELECT ?,tenant_id,item_id,serial_no,imei,'IN_STOCK',warehouse_id,lot_id,registration_id,created_by FROM serial_units WHERE tenant_id=? AND item_id=? AND serial_no=?",
                        id(),
                        t.id(),
                        phone,
                        IMEI_1))
                .hasMessageContaining("serial_units_tenant_id_item_id_serial_no_key");
        assertThatThrownBy(() -> update(
                        "INSERT INTO serial_units(id,tenant_id,item_id,serial_no,imei,status,warehouse_id,lot_id,registration_id,created_by) SELECT ?,tenant_id,?,serial_no,true,'IN_STOCK',warehouse_id,?,registration_id,created_by FROM serial_units WHERE tenant_id=? AND item_id=? AND serial_no=?",
                        id(),
                        handset,
                        handsetLot,
                        t.id(),
                        phone,
                        IMEI_1))
                .hasMessageContaining("serial_units_imei");
        // A unit belongs to a lot of its own item.
        assertThatThrownBy(() -> update(
                        "INSERT INTO serial_units(id,tenant_id,item_id,serial_no,imei,status,warehouse_id,lot_id,registration_id,created_by) SELECT ?,tenant_id,item_id,'358472110000550',imei,'IN_STOCK',warehouse_id,?,registration_id,created_by FROM serial_units WHERE tenant_id=? AND item_id=? AND serial_no=?",
                        id(),
                        tabletLot,
                        t.id(),
                        phone,
                        IMEI_1))
                .hasMessageContaining("belongs to a lot of its item");
        // A rejected lot takes no serials; a lot in quarantine does (receiving), but its units cannot be sold.
        String rejected = lot(phone, t.rawWarehouse(), "1", "REJECTED");
        refused(
                warehouse,
                "/api/serials/registrations",
                new SerialCommands.Registration(rejected, List.of("358472110000550")),
                "Lot " + lotNumber(rejected) + " is rejected; its stock takes no serial numbers");

        // An untracked item takes no serials.
        String cover = item("CV-1", "Phone cover", "TRADING_GOOD", "pcs");
        String coverLot = openingStock(admin, cover, t.rawWarehouse(), "1", "10");
        refused(
                warehouse,
                "/api/serials/registrations",
                new SerialCommands.Registration(coverLot, List.of("C1")),
                "SKU CV-1 does not track serial numbers; switch tracking on in its serial settings first");

        // Lookup and reads.
        var lookup =
                json(query(warehouse, "/api/serials/lookup?serial=" + IMEI_2).andExpect(status().isOk()));
        assertThat((List<?>) lookup.get("items")).hasSize(2);
        var page = json(query(warehouse, "/api/serials/units?itemId=" + phone + "&status=IN_STOCK&limit=2")
                .andExpect(status().isOk()));
        assertThat((List<?>) page.get("items")).hasSize(2);
        assertThat(page.get("next")).isNotEqualTo("");
        var pending = json(query(warehouse, "/api/serials/pending-lots").andExpect(status().isOk()));
        assertThat(items(pending, "items")).extracting(r -> r.get("lot_id")).containsExactly(second, handsetLot);
        assertThat(items(pending, "items").getFirst())
                .containsEntry("serial_format", "IMEI")
                .containsEntry("registered", 0);
        assertThat(decimalOf(items(pending, "items").getFirst().get("unregistered")))
                .isEqualByComparingTo("1");
    }

    static java.math.BigDecimal decimalOf(Object v) {
        return new java.math.BigDecimal(String.valueOf(v));
    }

    String lotNumber(String lot) {
        return str(row("SELECT number FROM lots WHERE tenant_id=? AND id=?", t.id(), lot), "number");
    }

    @Test
    void aTransferMovesExactlyItsAssignedUnits() throws Exception {
        String lot = openingStock(admin, phone, t.rawWarehouse(), "3", "100");
        ok(
                warehouse,
                "/api/serials/registrations",
                new SerialCommands.Registration(lot, List.of(IMEI_1, IMEI_2, IMEI_3)));
        var transfer = ok(
                warehouse,
                "/api/inventory/transfers",
                new InventoryCommands.Transfer(
                        t.rawWarehouse(),
                        t.finishedWarehouse(),
                        null,
                        List.of(new InventoryCommands.TransferLine(lot, bd("2")))));
        String id = str(transfer, "id");
        String lineId =
                str(row("SELECT id FROM stock_transfer_lines WHERE tenant_id=? AND transfer_id=?", t.id(), id), "id");
        refused(
                warehouse,
                "/api/inventory/transfers/" + id + "/post",
                Map.of(),
                "Line 1: assign the serial numbers of SKU PH-1 before posting");
        refused(
                warehouse,
                "/api/serials/transfers/" + id,
                new SerialCommands.TransferSerials(List.of(new SerialCommands.TransferLine(lineId, List.of(IMEI_1)))),
                "Line 1: transferring 2 of SKU PH-1 needs 2 serial numbers, not 1");

        // A unit moves with its own lot: a unit of another lot in the same warehouse cannot fill this line.
        String other = openingStock(admin, phone, t.rawWarehouse(), "1", "100");
        ok(warehouse, "/api/serials/registrations", new SerialCommands.Registration(other, List.of(IMEI_4)));
        refused(
                warehouse,
                "/api/serials/transfers/" + id,
                new SerialCommands.TransferSerials(
                        List.of(new SerialCommands.TransferLine(lineId, List.of(IMEI_1, IMEI_4)))),
                "Line 1: serial " + IMEI_4 + " of SKU PH-1 is in lot " + lotNumber(other) + ", not in lot "
                        + lotNumber(lot) + " of this line");
        ok(
                warehouse,
                "/api/serials/transfers/" + id,
                new SerialCommands.TransferSerials(
                        List.of(new SerialCommands.TransferLine(lineId, List.of(IMEI_1, IMEI_2)))));
        assertThat(statusOf(IMEI_1)).isEqualTo("RESERVED");
        // Reassigning releases the unit no longer chosen.
        var assigned = ok(
                warehouse,
                "/api/serials/transfers/" + id,
                new SerialCommands.TransferSerials(
                        List.of(new SerialCommands.TransferLine(lineId, List.of(IMEI_2, IMEI_3)))));
        assertThat(statusOf(IMEI_1)).isEqualTo("IN_STOCK");
        @SuppressWarnings("unchecked")
        var lines = (List<Map<String, Object>>) assigned.get("lines");
        assertThat(lines.getFirst().get("serials")).isEqualTo(List.of(IMEI_2, IMEI_3));

        ok(warehouse, "/api/inventory/transfers/" + id + "/post", Map.of());
        String destination = str(
                row("SELECT destination_lot_id FROM stock_transfer_lines WHERE tenant_id=? AND id=?", t.id(), lineId),
                "destination_lot_id");
        assertThat(rows(
                        "SELECT serial_no,status,warehouse_id,lot_id,reserved_transfer_id FROM serial_units WHERE tenant_id=? AND serial_no IN (?,?) ORDER BY serial_no",
                        t.id(),
                        IMEI_2,
                        IMEI_3))
                .allSatisfy(u -> assertThat(u)
                        .containsEntry("status", "IN_STOCK")
                        .containsEntry("warehouse_id", t.finishedWarehouse())
                        .containsEntry("lot_id", destination)
                        .containsEntry("reserved_transfer_id", null));
        assertThat(str(
                        row("SELECT warehouse_id FROM serial_units WHERE tenant_id=? AND serial_no=?", t.id(), IMEI_1),
                        "warehouse_id"))
                .isEqualTo(t.rawWarehouse());
        var detail = json(query(warehouse, "/api/serials/units/" + unit(IMEI_2)).andExpect(status().isOk()));
        assertThat(items(detail, "events"))
                .extracting(e -> e.get("event"))
                .containsExactly("REGISTERED", "TRANSFER_RESERVED", "TRANSFERRED");
        // The destination lot already has its units: no phantom second set, and it is not pending.
        refused(
                warehouse,
                "/api/serials/registrations",
                new SerialCommands.Registration(destination, List.of("358472110000550")),
                "Lot " + lotNumber(destination) + ": all 2 pcs already have serial numbers");
        var pending = json(query(warehouse, "/api/serials/pending-lots").andExpect(status().isOk()));
        assertThat(items(pending, "items")).isEmpty();
        // A posted transfer's assignment is frozen.
        assertThatThrownBy(() ->
                        update("DELETE FROM serial_transfer_units WHERE tenant_id=? AND transfer_id=?", t.id(), id))
                .hasMessageContaining("The serials of a posted transfer cannot change");

        // Cancelling a draft releases its units; a unit outside the source warehouse cannot be chosen.
        var back = ok(
                warehouse,
                "/api/inventory/transfers",
                new InventoryCommands.Transfer(
                        t.rawWarehouse(),
                        t.finishedWarehouse(),
                        null,
                        List.of(new InventoryCommands.TransferLine(lot, bd("1")))));
        String backId = str(back, "id");
        String backLine = str(
                row("SELECT id FROM stock_transfer_lines WHERE tenant_id=? AND transfer_id=?", t.id(), backId), "id");
        refused(
                warehouse,
                "/api/serials/transfers/" + backId,
                new SerialCommands.TransferSerials(List.of(new SerialCommands.TransferLine(backLine, List.of(IMEI_2)))),
                "Line 1: serial " + IMEI_2 + " of SKU PH-1 is not in Raw");
        ok(
                warehouse,
                "/api/serials/transfers/" + backId,
                new SerialCommands.TransferSerials(
                        List.of(new SerialCommands.TransferLine(backLine, List.of(IMEI_1)))));
        assertThat(statusOf(IMEI_1)).isEqualTo("RESERVED");
        ok(warehouse, "/api/inventory/transfers/" + backId + "/cancel", Map.of());
        assertThat(statusOf(IMEI_1)).isEqualTo("IN_STOCK");
    }

    @Test
    void inspectionDefectsAndScrapFollowTheStatusMachineAndHistoryIsImmutable() throws Exception {
        String lot = openingStock(admin, phone, t.rawWarehouse(), "2", "100");
        ok(warehouse, "/api/serials/registrations", new SerialCommands.Registration(lot, List.of(IMEI_1, IMEI_2)));
        String u1 = unit(IMEI_1);
        var sales = createUser(t.id(), "SALES");
        command(sales, "/api/serials/units/" + u1 + "/status", new SerialCommands.Status("SCRAPPED", "Water damage"))
                .andExpect(status().isForbidden());
        refused(
                warehouse,
                "/api/serials/units/" + u1 + "/status",
                new SerialCommands.Status("IN_STOCK", "Fine"),
                "Serial " + IMEI_1 + " is already in stock");
        var defective =
                ok(sales, "/api/serials/units/" + u1 + "/status", new SerialCommands.Status("DEFECTIVE", "Dead pixel"));
        assertThat(defective).containsEntry("status", "DEFECTIVE");
        // Back in stock is a quality or warehouse decision, not a sales one.
        command(sales, "/api/serials/units/" + u1 + "/status", new SerialCommands.Status("IN_STOCK", "Works now"))
                .andExpect(status().isForbidden());
        ok(warehouse, "/api/serials/units/" + u1 + "/status", new SerialCommands.Status("SCRAPPED", "Not repairable"));
        refused(
                warehouse,
                "/api/serials/units/" + u1 + "/status",
                new SerialCommands.Status("IN_STOCK", "Found it works"),
                "Serial " + IMEI_1 + " is scrapped; it cannot become in stock here");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='SERIAL_STATUS_CHANGED'",
                        t.id()))
                .isEqualTo(2);

        // A unit whose stock is on quality hold does not go back in stock until the lot is released.
        String held = lot(phone, t.rawWarehouse(), "1", "QUARANTINE");
        ok(warehouse, "/api/serials/registrations", new SerialCommands.Registration(held, List.of(IMEI_3)));
        String u3 = unit(IMEI_3);
        ok(warehouse, "/api/serials/units/" + u3 + "/status", new SerialCommands.Status("DEFECTIVE", "Scratched"));
        refused(
                warehouse,
                "/api/serials/units/" + u3 + "/status",
                new SerialCommands.Status("IN_STOCK", "Polished out"),
                "Serial " + IMEI_3 + " is in lot " + lotNumber(held)
                        + ", which is on quality hold (quarantine): release the lot before putting the serial back in"
                        + " stock");
        update("UPDATE lots SET status='RELEASED' WHERE tenant_id=? AND id=?", t.id(), held);
        ok(warehouse, "/api/serials/units/" + u3 + "/status", new SerialCommands.Status("IN_STOCK", "Polished out"));

        // The database refuses what the API would never do.
        assertThatThrownBy(() ->
                        update("UPDATE serial_units SET status='IN_STOCK' WHERE tenant_id=? AND id=?", t.id(), u1))
                .hasMessageContaining("is scrapped; its record is final");
        String u2 = unit(IMEI_2);
        assertThatThrownBy(() -> update(
                        "UPDATE serial_units SET status='SOLD',warehouse_id=NULL WHERE tenant_id=? AND id=?",
                        t.id(),
                        u2))
                .hasMessageContaining("is sold only with its sale record");
        assertThatThrownBy(() -> update(
                        "UPDATE serial_units SET warehouse_id=? WHERE tenant_id=? AND id=?",
                        t.finishedWarehouse(),
                        t.id(),
                        u2))
                .hasMessageContaining("moves between warehouses only with a stock transfer");
        assertThatThrownBy(
                        () -> update("UPDATE serial_units SET lot_id=? WHERE tenant_id=? AND id=?", held, t.id(), u2))
                .hasMessageContaining("changes lot only with a stock transfer, return or void");
        assertThatThrownBy(() ->
                        update("UPDATE serial_units SET status='DEFECTIVE' WHERE tenant_id=? AND id=?", t.id(), u2))
                .hasMessageContaining("changed without its history event");
        assertThatThrownBy(
                        () -> update("UPDATE serial_units SET serial_no='X1' WHERE tenant_id=? AND id=?", t.id(), u2))
                .hasMessageContaining("keeps its item, serial number and registration");
        assertThatThrownBy(() -> update("DELETE FROM serial_units WHERE tenant_id=? AND id=?", t.id(), u2))
                .hasMessageContaining("is history and cannot be deleted");
        assertThatThrownBy(() -> update("UPDATE serial_unit_events SET note='x' WHERE tenant_id=?", t.id()))
                .hasMessageContaining("immutable");
        assertThatThrownBy(() -> update("DELETE FROM serial_registrations WHERE tenant_id=?", t.id()))
                .hasMessageContaining("immutable");
        assertThat(statusOf(IMEI_2)).isEqualTo("IN_STOCK");
    }

    @Test
    void anotherWorkspaceNeitherSeesNorChangesTheUnits() throws Exception {
        String lot = openingStock(admin, phone, t.rawWarehouse(), "1", "100");
        ok(warehouse, "/api/serials/registrations", new SerialCommands.Registration(lot, List.of(IMEI_1)));
        String u1 = unit(IMEI_1);

        var other = createTenant("Other shop");
        var otherWarehouse = createUser(other.id(), "WAREHOUSE");
        var otherPlanner = createUser(other.id(), "PLANNER");
        command(otherWarehouse, "/api/serials/registrations", new SerialCommands.Registration(lot, List.of(IMEI_2)))
                .andExpect(status().isNotFound());
        command(otherPlanner, "/api/serials/items/" + phone + "/settings", imei(null))
                .andExpect(status().isNotFound());
        command(otherWarehouse, "/api/serials/units/" + u1 + "/status", new SerialCommands.Status("DEFECTIVE", "Mine"))
                .andExpect(status().isNotFound());
        query(otherWarehouse, "/api/serials/units/" + u1).andExpect(status().isNotFound());
        var lookup = json(
                query(otherWarehouse, "/api/serials/lookup?serial=" + IMEI_1).andExpect(status().isOk()));
        assertThat((List<?>) lookup.get("items")).isEmpty();
        var units = json(query(otherWarehouse, "/api/serials/units").andExpect(status().isOk()));
        assertThat((List<?>) units.get("items")).isEmpty();
        assertThat(statusOf(IMEI_1)).isEqualTo("IN_STOCK");
        // Roles without the page cannot read serials at all.
        query(createUser(t.id(), "OPERATOR"), "/api/serials/units").andExpect(status().isForbidden());
    }
}
