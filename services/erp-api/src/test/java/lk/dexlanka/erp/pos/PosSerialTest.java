package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.concurrency.Race.statuses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import lk.dexlanka.erp.catalog.ItemCommands;
import lk.dexlanka.erp.concurrency.Race;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.serials.SerialCommands;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V112 (MB-6b) serials at the till: a serial-tracked line sells exactly its scanned IMEIs once (two registers racing
 * for one IMEI sell it once, and the database refuses a second open sale), issues the lots of those units (never a lot
 * on quality hold), registers a warranty from the business date; a return brings each unit back with the lot its stock
 * went to for inspection and it can be resold; a post-void puts it straight back. Customer data is shown to SALES, ADMIN
 * and the cashier of the receipt only.
 */
class PosSerialTest extends PosTestSupport {
    static final String IMEI_1 = "358472110000147";
    static final String IMEI_2 = "358472110000220";
    static final String IMEI_3 = "358472110000303";
    static final String IMEI_4 = "358472110000485";
    static final String IMEI_5 = "358472110000550";
    static final String IMEI_6 = "358472110000634";

    @Autowired
    PlatformTransactionManager transactions;

    String phone;
    String lot;

    @BeforeEach
    void phones() throws Exception {
        phone = item("PH-1", "Phone", "TRADING_GOOD", "pcs", "50000");
        price(phone, "pcs", "65000.00");
        ok(admin, "/api/serials/items/" + phone + "/settings", new SerialCommands.Settings(true, "IMEI", 12, "SELLER"));
        lot = lot(phone, "3", "50000", null);
        ok(admin, "/api/serials/registrations", new SerialCommands.Registration(lot, List.of(IMEI_1, IMEI_2, IMEI_3)));
    }

    static PosCommands.Line phoneLine(String item, String... serials) {
        return new PosCommands.Line(
                item, null, null, bd(String.valueOf(serials.length)), null, null, null, List.of(serials));
    }

    PosCommands.Complete checkout(String sessionId, PosCommands.Cart cart) throws Exception {
        BigDecimal total = quote(cashier, cart);
        return new PosCommands.Complete(sessionId, cart, List.of(card(total)), total, null, null);
    }

    String unit(String serial) {
        return str(row("SELECT id FROM serial_units WHERE tenant_id=? AND serial_no=?", t.id(), serial), "id");
    }

    String statusOf(String serial) {
        return str(row("SELECT status FROM serial_units WHERE tenant_id=? AND serial_no=?", t.id(), serial), "status");
    }

    @Test
    void aSaleSellsItsScannedSerialsOnceAndRegistersTheWarranty() throws Exception {
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Kandy Mobile Hub','CUSTOMER')",
                customer,
                t.id());

        // A tracked line needs one serial per piece; an untracked line takes none; nothing is posted on a refusal.
        command(cashier, "/api/pos/sales", checkout(session, cart(null, line(phone, "1"))))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail").value("Line 1: SKU PH-1 is serial-tracked: scan 1 serial number, not 0"));
        command(
                        cashier,
                        "/api/pos/sales",
                        checkout(
                                session,
                                cart(
                                        null,
                                        new PosCommands.Line(
                                                phone, null, null, bd("2"), null, null, null, List.of(IMEI_1)))))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail").value("Line 1: SKU PH-1 is serial-tracked: scan 2 serial numbers, not 1"));
        lot(bottle, "10", "12", null);
        command(cashier, "/api/pos/sales", checkout(session, cart(null, phoneLine(bottle, "B-1"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Line 1: SKU FG-B has no serial numbers"));
        command(cashier, "/api/pos/sales", checkout(session, cart(null, phoneLine(phone, "358472110000148"))))
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isZero();
        assertThat(onHand(lot)).isEqualByComparingTo("3");

        var receipt = sell(cart(customer, phoneLine(phone, IMEI_1), line(bottle, "2")), total -> List.of(card(total)));
        String saleId = str(sale(receipt), "id");
        LocalDate businessDate = LocalDate.parse(
                String.valueOf(row("SELECT business_date FROM pos_sales WHERE tenant_id=? AND id=?", t.id(), saleId)
                        .get("business_date")));
        assertThat(statusOf(IMEI_1)).isEqualTo("SOLD");
        assertThat(row(
                        "SELECT warehouse_id,lot_id FROM serial_units WHERE tenant_id=? AND serial_no=?",
                        t.id(),
                        IMEI_1))
                .containsEntry("warehouse_id", null)
                .containsEntry("lot_id", lot);
        assertThat(row("SELECT * FROM serial_sales WHERE tenant_id=? AND unit_id=?", t.id(), unit(IMEI_1)))
                .containsEntry("pos_sale_id", saleId)
                .containsEntry("customer_id", customer)
                .containsEntry("ended_at", null);
        var warranty =
                row("SELECT * FROM warranty_registrations WHERE tenant_id=? AND unit_id=?", t.id(), unit(IMEI_1));
        assertThat(String.valueOf(warranty.get("starts_on"))).isEqualTo(businessDate.toString());
        assertThat(String.valueOf(warranty.get("ends_on")))
                .isEqualTo(businessDate.plusMonths(12).minusDays(1).toString());
        assertThat(warranty)
                .containsEntry("status", "ACTIVE")
                .containsEntry("customer_id", customer)
                .containsEntry("customer_name", "Kandy Mobile Hub")
                .containsEntry("warranty_type", "SELLER");
        assertThat(onHand(lot)).isEqualByComparingTo("2");
        // The till sees which items are tracked and which serials each receipt line sold.
        var soldLine = list(receipt, "lines").getFirst();
        assertThat(soldLine).containsEntry("serial_tracked", true).containsEntry("serial_format", "IMEI");
        assertThat(soldLine.get("serials")).isEqualTo(List.of(IMEI_1));
        assertThat(soldLine.get("returnable_serials")).isEqualTo(List.of(IMEI_1));
        assertThat(list(receipt, "lines").get(1).get("serials")).isEqualTo(List.of());
        var catalog = get(cashier, "/api/pos/catalog?registerId=" + register + "&q=PH-1&limit=10");
        assertThat(list(catalog, "items").getFirst())
                .containsEntry("serial_tracked", true)
                .containsEntry("serial_format", "IMEI");

        // The same IMEI cannot be sold again.
        command(cashier, "/api/pos/sales", checkout(session, cart(null, phoneLine(phone, IMEI_1))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Serial " + IMEI_1 + " of SKU PH-1 is already sold"));

        // Service desk lookup: the unit with its sale and warranty.
        var lookup = get(cashier, "/api/serials/lookup?serial=" + IMEI_1);
        var unit = list(lookup, "items").getFirst();
        assertThat(unit).containsEntry("status", "SOLD");
        assertThat(list(unit, "warranties").getFirst())
                .containsEntry("coverage", "IN_WARRANTY")
                .containsEntry("sale_id", saleId);
        assertThat(list(unit, "sales")).hasSize(1);
        assertThat(list(unit, "sales").getFirst()).containsEntry("customer_name", "Kandy Mobile Hub");
        // Other roles, and another cashier, see the unit's history but not the customer or the receipt.
        for (var reader :
                List.of(createUser(t.id(), "VIEWER"), createUser(t.id(), "WAREHOUSE"), createUser(t.id(), "CASHIER"))) {
            var seen = list(get(reader, "/api/serials/lookup?serial=" + IMEI_1), "items")
                    .getFirst();
            assertThat(seen).containsEntry("status", "SOLD");
            assertThat(list(seen, "sales").getFirst())
                    .containsEntry("customer_name", null)
                    .containsEntry("customer_id", null)
                    .containsEntry("sale_number", null)
                    .containsEntry("sale_id", null);
            assertThat(list(seen, "warranties").getFirst())
                    .containsEntry("customer_name", null)
                    .containsEntry("sale_id", null)
                    .containsEntry("coverage", "IN_WARRANTY");
            assertThat(list(seen, "events"))
                    .filteredOn(e -> "SOLD".equals(e.get("event")))
                    .allSatisfy(e -> assertThat(e).containsEntry("reference", null));
        }
        // The till's scan check: status and place only, no customer data.
        var check = get(
                cashier,
                "/api/serials/check?itemId=" + phone + "&serial=" + IMEI_1 + "&warehouseId=" + t.finishedWarehouse());
        assertThat(check)
                .containsEntry("found", true)
                .containsEntry("status", "SOLD")
                .containsEntry("sellable", false)
                .containsEntry("reason", "It is sold.")
                .doesNotContainKeys("customer_name", "sales", "warranties");
        assertThat(get(cashier, "/api/serials/check?itemId=" + phone + "&serial=" + IMEI_2))
                .containsEntry("status", "IN_STOCK")
                .containsEntry("sellable", true);
        // Tracking stays on while a unit is sold (it can still come back).
        command(
                        admin,
                        "/api/serials/items/" + phone + "/settings",
                        new SerialCommands.Settings(false, "IMEI", 12, "SELLER"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("SKU PH-1 has serial-tracked units in stock or sold; tracking stays on"));
        command(cashier, "/api/serials/registrations", new SerialCommands.Registration(lot, List.of(IMEI_4)))
                .andExpect(status().isForbidden());
        trialBalanceBalances();
    }

    @Test
    void twoRegistersCannotSellTheSameImei() throws Exception {
        var cashier2 = createUser(t.id(), "CASHIER");
        String other = str(ok(manager, "/api/pos/registers", registerCommand("BC", "BC", true)), "id");
        ok(manager, "/api/pos/registers/" + other + "/cashiers", new PosCommands.Cashiers(List.of(cashier2.id())));
        String session2 = open(cashier2, other);
        var cart = cart(null, phoneLine(phone, IMEI_2));
        var first = checkout(session, cart);
        var second = new PosCommands.Complete(session2, cart, first.tenders(), first.expectedTotal(), null, null);

        var replies = Race.together(
                s,
                t.id(),
                () -> command(cashier, "/api/pos/sales", first),
                () -> command(cashier2, "/api/pos/sales", second));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        var refused = replies.stream().filter(r -> !r.ok()).findFirst().orElseThrow();
        assertThat(refused.get(s, "detail")).isEqualTo("Serial " + IMEI_2 + " of SKU PH-1 is already sold");
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM serial_sales WHERE tenant_id=? AND unit_id=?", t.id(), unit(IMEI_2)))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM warranty_registrations WHERE tenant_id=? AND unit_id=?",
                        t.id(),
                        unit(IMEI_2)))
                .isEqualTo(1);
        assertThat(onHand(lot)).isEqualByComparingTo("2");

        // Even a write that bypasses the API cannot open a second sale of the unit.
        var open = row("SELECT * FROM serial_sales WHERE tenant_id=? AND unit_id=?", t.id(), unit(IMEI_2));
        assertThatThrownBy(() -> update(
                        "INSERT INTO serial_sales(id,tenant_id,unit_id,pos_sale_id,pos_sale_line_id,sold_on,created_by) VALUES(?,?,?,?,?,?,?)",
                        id(),
                        t.id(),
                        open.get("unit_id"),
                        open.get("pos_sale_id"),
                        id(),
                        open.get("sold_on"),
                        open.get("created_by")))
                .hasMessageContaining("serial_sales_one_open");
        assertThat(statusOf(IMEI_2)).isEqualTo("SOLD");
        trialBalanceBalances();
    }

    @Test
    void aReturnedUnitIsInspectedAndResoldWithItsHistoryKept() throws Exception {
        var receipt = sell(cart(null, phoneLine(phone, IMEI_1)), total -> List.of(cash(total.toPlainString())));
        String saleId = str(sale(receipt), "id");
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        BigDecimal gross = dec(sale(receipt).get("total_amount"));

        // The returned serial must be the one sold on that line.
        var wrong = giveBack(saleId, lineId, IMEI_2, gross);
        command(cashier, "/api/pos/returns", approved(wrong))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail").value("Line 1: serial " + IMEI_2 + " of SKU PH-1 is in stock, not sold"));

        var back = giveBack(saleId, lineId, IMEI_1, gross);
        ok(cashier, "/api/pos/returns", approved(back));
        assertThat(statusOf(IMEI_1)).isEqualTo("RETURNED");
        var afterReturn = get(cashier, "/api/pos/sales/" + saleId);
        assertThat(list(afterReturn, "lines").getFirst().get("serials")).isEqualTo(List.of(IMEI_1));
        assertThat(list(afterReturn, "lines").getFirst().get("returnable_serials"))
                .isEqualTo(List.of());
        assertThat(str(
                        row("SELECT warehouse_id FROM serial_units WHERE tenant_id=? AND serial_no=?", t.id(), IMEI_1),
                        "warehouse_id"))
                .isEqualTo(t.finishedWarehouse());
        assertThat(str(
                        row("SELECT lot_id FROM serial_units WHERE tenant_id=? AND serial_no=?", t.id(), IMEI_1),
                        "lot_id"))
                .isEqualTo(lot);
        assertThat(row(
                        "SELECT end_reason,pos_return_id FROM serial_sales WHERE tenant_id=? AND unit_id=?",
                        t.id(),
                        unit(IMEI_1)))
                .containsEntry("end_reason", "RETURNED");
        assertThat(row(
                        "SELECT status,void_reason FROM warranty_registrations WHERE tenant_id=? AND unit_id=?",
                        t.id(),
                        unit(IMEI_1)))
                .containsEntry("status", "VOID")
                .containsEntry("void_reason", "RETURNED");

        // Not resellable before inspection; after it, sold again with a new warranty.
        command(cashier, "/api/pos/sales", checkout(session, cart(null, phoneLine(phone, IMEI_1))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Line 1: serial " + IMEI_1 + " of SKU PH-1 is returned and cannot be sold"));
        ok(
                manager,
                "/api/serials/units/" + unit(IMEI_1) + "/status",
                new SerialCommands.Status("IN_STOCK", "Boxed, tested, as new"));
        var resale = sell(cart(null, phoneLine(phone, IMEI_1)), total -> List.of(card(total)));
        assertThat(statusOf(IMEI_1)).isEqualTo("SOLD");
        assertThat(count("SELECT COUNT(*) FROM serial_sales WHERE tenant_id=? AND unit_id=?", t.id(), unit(IMEI_1)))
                .isEqualTo(2);
        assertThat(rows(
                        "SELECT status FROM warranty_registrations WHERE tenant_id=? AND unit_id=? ORDER BY created_at,id",
                        t.id(),
                        unit(IMEI_1)))
                .extracting(r -> r.get("status"))
                .containsExactly("VOID", "ACTIVE");
        var detail = get(manager, "/api/serials/units/" + unit(IMEI_1));
        assertThat(list(detail, "events"))
                .extracting(e -> e.get("event"))
                .containsExactly("REGISTERED", "SOLD", "RETURNED", "STATUS_CHANGED", "SOLD");
        assertThat(list(detail, "sales"))
                .extracting(e -> e.get("sale_id"))
                .containsExactly(saleId, sale(resale).get("id"));

        // A walk-in's warranty is registered to the customer afterwards.
        String warranty = str(
                row(
                        "SELECT id FROM warranty_registrations WHERE tenant_id=? AND unit_id=? AND status='ACTIVE'",
                        t.id(),
                        unit(IMEI_1)),
                "id");
        // A cashier registers the customer only on their own receipt.
        command(
                        createUser(t.id(), "CASHIER"),
                        "/api/serials/warranties/" + warranty + "/customer",
                        new SerialCommands.WarrantyCustomer(null, "Someone Else", "0770000000"))
                .andExpect(status().isForbidden());
        var linked = ok(
                cashier,
                "/api/serials/warranties/" + warranty + "/customer",
                new SerialCommands.WarrantyCustomer(null, "Nadeesha Perera", "0771234567"));
        assertThat(linked).containsEntry("customer_name", "Nadeesha Perera").containsEntry("coverage", "IN_WARRANTY");
        trialBalanceBalances();
    }

    @Test
    void aPostVoidPutsTheUnitsStraightBackInStock() throws Exception {
        var receipt = sell(cart(null, phoneLine(phone, IMEI_1, IMEI_3)), total -> List.of(card(total)));
        var sale = sale(receipt);
        String approval = grant("VOID_SALE", str(sale, "number"), dec(sale.get("total_amount")));
        ok(
                cashier,
                "/api/pos/sales/" + sale.get("id") + "/void",
                new PosCommands.PostVoid(session, "Wrong phone", approval));
        assertThat(statusOf(IMEI_1)).isEqualTo("IN_STOCK");
        assertThat(statusOf(IMEI_3)).isEqualTo("IN_STOCK");
        assertThat(count(
                        "SELECT COUNT(*) FROM serial_sales WHERE tenant_id=? AND end_reason='VOIDED' AND ended_at IS NOT NULL",
                        t.id()))
                .isEqualTo(2);
        assertThat(count(
                        "SELECT COUNT(*) FROM warranty_registrations WHERE tenant_id=? AND status='VOID' AND void_reason='VOIDED'",
                        t.id()))
                .isEqualTo(2);
        assertThat(onHand(lot)).isEqualByComparingTo("3");
        // Sellable again at once.
        sell(cart(null, phoneLine(phone, IMEI_1)), total -> List.of(card(total)));
        assertThat(statusOf(IMEI_1)).isEqualTo("SOLD");
        trialBalanceBalances();
    }

    // ------------------------------------------------------------------ review fixes (V112 review H1, M1-M6, L1-L4)

    /** A lot of {@code item} in the till's warehouse in {@code status}, with its opening value posted. */
    String lotIn(String item, String quantity, String unitCost, String status) {
        String held = lot(item, quantity, unitCost, null);
        update("UPDATE lots SET status=? WHERE tenant_id=? AND id=?", status, t.id(), held);
        return held;
    }

    String lotNumber(String id) {
        return str(row("SELECT number FROM lots WHERE tenant_id=? AND id=?", t.id(), id), "number");
    }

    String unitLot(String serial) {
        return str(row("SELECT lot_id FROM serial_units WHERE tenant_id=? AND serial_no=?", t.id(), serial), "lot_id");
    }

    @Test
    void aTrackedLineIssuesTheLotsOfItsUnitsAndNeverALotOnHold() throws Exception {
        // FEFO would take the older lot; the sale takes the lot the scanned unit is in.
        String newer = lot(phone, "1", "52000", null);
        ok(admin, "/api/serials/registrations", new SerialCommands.Registration(newer, List.of(IMEI_4)));
        var receipt = sell(cart(null, phoneLine(phone, IMEI_4)), total -> List.of(card(total)));
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        assertThat(onHand(newer)).isEqualByComparingTo("0");
        assertThat(onHand(lot)).isEqualByComparingTo("3");
        assertThat(rows(
                        "SELECT lot_id,quantity FROM pos_sale_line_lots WHERE tenant_id=? AND sale_line_id=?",
                        t.id(),
                        lineId))
                .singleElement()
                .satisfies(l -> assertThat(l).containsEntry("lot_id", newer));
        assertThat(decimal("SELECT cost_amount FROM pos_sale_lines WHERE tenant_id=? AND id=?", t.id(), lineId))
                .isEqualByComparingTo("52000");

        // A lot in quarantine takes serials (receiving), but its units are not sold until quality releases it.
        String held = lotIn(phone, "1", "50000", "QUARANTINE");
        ok(admin, "/api/serials/registrations", new SerialCommands.Registration(held, List.of(IMEI_5)));
        command(cashier, "/api/pos/sales", checkout(session, cart(null, phoneLine(phone, IMEI_5))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Line 1: serial " + IMEI_5 + " of SKU PH-1 is in lot " + lotNumber(held)
                                + ", which is on quality hold (quarantine); it cannot be sold until quality releases"
                                + " the lot"));
        assertThat(get(cashier, "/api/serials/check?itemId=" + phone + "&serial=" + IMEI_5))
                .containsEntry("status", "IN_STOCK")
                .containsEntry("sellable", false)
                .containsEntry("reason", "Its lot " + lotNumber(held) + " is on quality hold (quarantine).");
        assertThat(onHand(held)).isEqualByComparingTo("1");
        update("UPDATE lots SET status='RELEASED' WHERE tenant_id=? AND id=?", t.id(), held);
        sell(cart(null, phoneLine(phone, IMEI_5)), total -> List.of(card(total)));
        assertThat(onHand(held)).isEqualByComparingTo("0");
        assertThat(onHand(lot)).isEqualByComparingTo("3");
        trialBalanceBalances();
    }

    @Test
    void packUnitsCountInBaseUnitsAndKitsAndPickupsCannotHoldATrackedItem() throws Exception {
        String pack = item("PH-P", "Phone twin pack", "TRADING_GOOD", "pcs", "50000");
        update(
                "INSERT INTO item_unit_conversions(id,tenant_id,item_id,unit_code,factor) VALUES(?,?,?,'box',2)",
                id(),
                t.id(),
                pack);
        price(pack, "box", "120000.00");
        ok(admin, "/api/serials/items/" + pack + "/settings", new SerialCommands.Settings(true, "ANY", null, null));
        String packLot = lot(pack, "2", "50000", null);
        ok(admin, "/api/serials/registrations", new SerialCommands.Registration(packLot, List.of("TW-1", "TW-2")));
        command(
                        cashier,
                        "/api/pos/sales",
                        checkout(
                                session,
                                cart(
                                        null,
                                        new PosCommands.Line(
                                                pack, null, "box", bd("1"), null, null, null, List.of("TW-1")))))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail").value("Line 1: SKU PH-P is serial-tracked: scan 2 serial numbers, not 1"));
        sell(
                cart(null, new PosCommands.Line(pack, null, "box", bd("1"), null, null, null, List.of("tw-1", "TW-2"))),
                total -> List.of(card(total)));
        assertThat(statusOf("TW-1")).isEqualTo("SOLD");
        assertThat(statusOf("TW-2")).isEqualTo("SOLD");
        assertThat(onHand(packLot)).isEqualByComparingTo("0");

        // A kit with a tracked component is refused (sell the phone on its own line with its serial).
        String kit = item("KT-PH", "Phone starter kit", "KIT", "pcs", "0");
        ok(
                admin,
                "/api/items/" + kit + "/kit",
                new ItemCommands.Kit(List.of(
                        new ItemCommands.KitComponent(phone, bd("1")), new ItemCommands.KitComponent(cap, bd("1")))));
        price(kit, "pcs", "66000.00");
        lot(cap, "5", "2", null);
        command(cashier, "/api/pos/sales", checkout(session, cart(null, line(kit, "1"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Line 1: kit KT-PH contains a serial-tracked item; sell that item on its own line with"
                                + " its serial number"));
        assertThat(onHand(lot)).isEqualByComparingTo("3");

        // A pickup reservation cannot hold a tracked item.
        String customer = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Galle Phones','CUSTOMER')", customer, t.id());
        var pickupCart = cart(customer, phoneLine(phone, IMEI_1));
        command(
                        cashier,
                        "/api/pos/pickups",
                        new PosCommands.BookPickup(
                                session,
                                "RESERVATION",
                                Store.today().plusDays(1) + "T14:00",
                                "",
                                bd("0"),
                                quote(cashier, pickupCart),
                                pickupCart))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("SKU PH-1 is serial-tracked: sell it at the till with its serial numbers; a pickup order"
                                + " cannot hold it"));
        assertThat(statusOf(IMEI_1)).isEqualTo("IN_STOCK");
    }

    @Test
    void aReplayReturnsTheSaleAndTheKeyCannotCarryOtherSerials() throws Exception {
        var complete = checkout(session, cart(null, phoneLine(phone, IMEI_1)));
        String key = id();
        var first = json(command(cashier, "/api/pos/sales", complete, key).andExpect(status().isOk()));
        var again = json(command(cashier, "/api/pos/sales", complete, key).andExpect(status().isOk()));
        assertThat(sale(again).get("id")).isEqualTo(sale(first).get("id"));
        var other = new PosCommands.Complete(
                session,
                cart(null, phoneLine(phone, IMEI_2)),
                complete.tenders(),
                complete.expectedTotal(),
                null,
                null);
        command(cashier, "/api/pos/sales", other, key).andExpect(status().isConflict());
        assertThat(statusOf(IMEI_2)).isEqualTo("IN_STOCK");
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM serial_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
    }

    PosCommands.Return noReceipt(String serial) throws Exception {
        var lines = List.of(new PosCommands.ReturnLine(null, phone, null, null, bd("1"), null, null, List.of(serial)));
        var quote = ok(cashier, "/api/pos/returns/quote", new PosCommands.ReturnQuote(session, null, null, lines));
        return approved(new PosCommands.Return(
                session,
                null,
                null,
                "Receipt lost",
                null,
                lines,
                List.of(new PosCommands.Refund(methods.get("CASH"), dec(quote.get("total_amount")), null))));
    }

    @Test
    void aReturnWithoutAReceiptCannotCloseASaleAndRegistersAnUnknownSerialOnItsQuarantineLot() throws Exception {
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Kandy Mobile Hub','CUSTOMER')",
                customer,
                t.id());
        var receipt = sell(cart(customer, phoneLine(phone, IMEI_1)), total -> List.of(cash(total.toPlainString())));
        command(cashier, "/api/pos/returns", noReceipt(IMEI_1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Line 1: serial " + IMEI_1 + " of SKU PH-1 was sold on receipt "
                                + sale(receipt).get("number") + "; return it against that receipt"));
        assertThat(statusOf(IMEI_1)).isEqualTo("SOLD");
        command(cashier, "/api/pos/returns", noReceipt(IMEI_2))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail").value("Line 1: serial " + IMEI_2 + " of SKU PH-1 is in stock, not sold"));

        // A handset sold before tracking comes back without a receipt: registered RETURNED on the quarantine lot.
        ok(cashier, "/api/pos/returns", noReceipt(IMEI_6));
        String quarantine = str(row("SELECT lot_id FROM pos_return_lots WHERE tenant_id=?", t.id()), "lot_id");
        assertThat(row(
                        "SELECT status,warehouse_id,lot_id FROM serial_units WHERE tenant_id=? AND serial_no=?",
                        t.id(),
                        IMEI_6))
                .containsEntry("status", "RETURNED")
                .containsEntry("warehouse_id", t.finishedWarehouse())
                .containsEntry("lot_id", quarantine);
        assertThat(count(
                        "SELECT COUNT(*) FROM serial_registrations WHERE tenant_id=? AND lot_id=?", t.id(), quarantine))
                .isEqualTo(1);
        // No phantom second set on that lot, and it is not pending.
        command(admin, "/api/serials/registrations", new SerialCommands.Registration(quarantine, List.of(IMEI_5)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Lot " + lotNumber(quarantine) + ": all 1 pcs already have serial numbers"));
        assertThat(list(get(admin, "/api/serials/pending-lots"), "items")).isEmpty();
        trialBalanceBalances();
    }

    @Test
    void aReturnAtAnotherRegistersWarehouseKeepsTheUnitWithTheLotItsStockWentBackTo() throws Exception {
        var receipt = sell(cart(null, phoneLine(phone, IMEI_1)), total -> List.of(card(total)));
        String saleId = str(sale(receipt), "id");
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        // A manager at a back counter in the raw-materials warehouse (no return approval needed for a manager).
        var clerk = createUser(t.id(), "SALES");
        String back = str(
                ok(
                        manager,
                        "/api/pos/registers",
                        new PosCommands.Register(
                                "RW",
                                "Back counter",
                                t.rawWarehouse(),
                                "RW",
                                "80",
                                "Header",
                                "Footer",
                                true,
                                bd("10"),
                                true,
                                bd("500"),
                                bd("10000"),
                                true)),
                "id");
        ok(manager, "/api/pos/registers/" + back + "/cashiers", new PosCommands.Cashiers(List.of(clerk.id())));
        ok(
                manager,
                "/api/pos/registers/" + register + "/cashiers",
                new PosCommands.Cashiers(List.of(cashier.id(), manager.id(), clerk.id())));
        String session2 = open(clerk, back);
        var lines = List.of(new PosCommands.ReturnLine(lineId, null, null, null, bd("1"), null, null, List.of(IMEI_1)));
        var quote = ok(clerk, "/api/pos/returns/quote", new PosCommands.ReturnQuote(session2, saleId, null, lines));
        ok(
                clerk,
                "/api/pos/returns",
                new PosCommands.Return(
                        session2,
                        saleId,
                        null,
                        "Wrong model",
                        null,
                        lines,
                        List.of(new PosCommands.Refund(methods.get("CARD"), dec(quote.get("total_amount")), null))));
        // The stock went back to the lot it was sold from, so the unit is there, not at the back counter.
        assertThat(onHand(lot)).isEqualByComparingTo("3");
        assertThat(row(
                        "SELECT status,warehouse_id,lot_id FROM serial_units WHERE tenant_id=? AND serial_no=?",
                        t.id(),
                        IMEI_1))
                .containsEntry("status", "RETURNED")
                .containsEntry("warehouse_id", t.finishedWarehouse())
                .containsEntry("lot_id", lot);
        trialBalanceBalances();
    }

    @Test
    void aReceiptFromBeforeTrackingIsReturnedWithoutSerials() throws Exception {
        String older = item("PH-9", "Feature phone", "TRADING_GOOD", "pcs", "5000");
        price(older, "pcs", "6500.00");
        String olderLot = lot(older, "2", "5000", null);
        var receipt = sell(cart(null, line(older, "1")), total -> List.of(cash(total.toPlainString())));
        ok(admin, "/api/serials/items/" + older + "/settings", new SerialCommands.Settings(true, "ANY", null, null));
        String saleId = str(sale(receipt), "id");
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        BigDecimal gross = dec(sale(receipt).get("total_amount"));
        var withSerial = new PosCommands.Return(
                session,
                saleId,
                null,
                "Faulty",
                null,
                List.of(new PosCommands.ReturnLine(lineId, null, null, null, bd("1"), null, null, List.of("FP-1"))),
                List.of(new PosCommands.Refund(methods.get("CASH"), gross, null)));
        command(cashier, "/api/pos/returns", approved(withSerial))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Line 1: SKU PH-9 was sold before its serial numbers were tracked; return it without"
                                + " serial numbers"));
        ok(cashier, "/api/pos/returns", approved(giveBackWithout(saleId, lineId, gross)));
        // The returned piece is stock of the lot without a unit yet: the lot waits for its serials.
        assertThat(onHand(olderLot)).isEqualByComparingTo("2");
        var pending = list(get(admin, "/api/serials/pending-lots"), "items");
        assertThat(pending).singleElement().satisfies(p -> assertThat(p).containsEntry("lot_id", olderLot));
        assertThat(dec(pending.getFirst().get("unregistered"))).isEqualByComparingTo("2");
        trialBalanceBalances();
    }

    PosCommands.Return giveBackWithout(String saleId, String lineId, BigDecimal amount) {
        return new PosCommands.Return(
                session,
                saleId,
                null,
                "Faulty",
                null,
                List.of(new PosCommands.ReturnLine(lineId, null, null, null, bd("1"), null, null)),
                List.of(new PosCommands.Refund(methods.get("CASH"), amount, null)));
    }

    @Test
    void aDamagedReturnWaitsInQuarantineUntilQualityReleasesTheLot() throws Exception {
        var receipt = sell(cart(null, phoneLine(phone, IMEI_1)), total -> List.of(cash(total.toPlainString())));
        String saleId = str(sale(receipt), "id");
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        BigDecimal gross = dec(sale(receipt).get("total_amount"));
        ok(
                cashier,
                "/api/pos/returns",
                approved(new PosCommands.Return(
                        session,
                        saleId,
                        null,
                        "Cracked screen",
                        null,
                        List.of(new PosCommands.ReturnLine(
                                lineId, null, null, null, bd("1"), null, "QUARANTINE", List.of(IMEI_1))),
                        List.of(new PosCommands.Refund(methods.get("CASH"), gross, null)))));
        String quarantine = str(row("SELECT lot_id FROM pos_return_lots WHERE tenant_id=?", t.id()), "lot_id");
        assertThat(unitLot(IMEI_1)).isEqualTo(quarantine);
        assertThat(statusOf(IMEI_1)).isEqualTo("RETURNED");
        command(
                        manager,
                        "/api/serials/units/" + unit(IMEI_1) + "/status",
                        new SerialCommands.Status("IN_STOCK", "Looks fine"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Serial " + IMEI_1 + " is in lot " + lotNumber(quarantine)
                                + ", which is on quality hold (quarantine): release the lot before putting the serial"
                                + " back in stock"));
        command(admin, "/api/serials/registrations", new SerialCommands.Registration(quarantine, List.of(IMEI_5)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Lot " + lotNumber(quarantine) + ": all 1 pcs already have serial numbers"));
        update("UPDATE lots SET status='RELEASED' WHERE tenant_id=? AND id=?", t.id(), quarantine);
        ok(
                manager,
                "/api/serials/units/" + unit(IMEI_1) + "/status",
                new SerialCommands.Status("IN_STOCK", "Screen replaced"));
        sell(cart(null, phoneLine(phone, IMEI_1)), total -> List.of(card(total)));
        assertThat(onHand(quarantine)).isEqualByComparingTo("0");
        assertThat(onHand(lot)).isEqualByComparingTo("2");
        trialBalanceBalances();
    }

    @Test
    void theOpenSaleIndexHoldsBetweenTwoTransactionsWithoutTheWorkspaceLock() throws Exception {
        lot(bottle, "1", "12", null);
        var receipt = sell(cart(null, phoneLine(phone, IMEI_1), line(bottle, "1")), total -> List.of(card(total)));
        String saleId = str(sale(receipt), "id");
        var lineIds = list(receipt, "lines").stream().map(l -> str(l, "id")).toList();
        String unit3 = unit(IMEI_3);
        var tx = new TransactionTemplate(transactions);
        var firstInserted = new CountDownLatch(1);
        var firstPid = new AtomicLong();
        var pool = Executors.newFixedThreadPool(2);
        String insert =
                "INSERT INTO serial_sales(id,tenant_id,unit_id,pos_sale_id,pos_sale_line_id,sold_on,created_by) VALUES(?,?,?,?,?,CURRENT_DATE,?)";
        try {
            var first = pool.submit(() -> TenantContext.call(
                    t.id(),
                    () -> tx.execute(st -> {
                        firstPid.set(db().queryForObject("SELECT pg_backend_pid()", Long.class));
                        db().update(insert, id(), t.id(), unit3, saleId, lineIds.get(0), cashier.id());
                        firstInserted.countDown();
                        long deadline =
                                System.nanoTime() + Duration.ofSeconds(20).toNanos();
                        while (db().queryForObject(
                                                "SELECT COUNT(*) FROM pg_locks l WHERE NOT l.granted AND ? = ANY(pg_blocking_pids(l.pid))",
                                                Long.class,
                                                firstPid.get())
                                == 0) {
                            if (System.nanoTime() > deadline)
                                throw new AssertionError("The second insert never queued");
                            Thread.onSpinWait();
                        }
                        return "inserted";
                    })));
            var second = pool.submit(() -> {
                try {
                    if (!firstInserted.await(20, TimeUnit.SECONDS)) throw new AssertionError("No first insert");
                    return TenantContext.call(
                            t.id(),
                            () -> tx.execute(st -> {
                                db().update(insert, id(), t.id(), unit3, saleId, lineIds.get(1), cashier.id());
                                return "inserted";
                            }));
                } catch (RuntimeException e) {
                    return String.valueOf(e.getMessage());
                }
            });
            assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo("inserted");
            assertThat(second.get(30, TimeUnit.SECONDS)).contains("serial_sales_one_open");
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM serial_sales WHERE tenant_id=? AND unit_id=?", t.id(), unit3))
                .isEqualTo(1);
    }

    PosCommands.Return giveBack(String saleId, String lineId, String serial, BigDecimal amount) {
        return new PosCommands.Return(
                session,
                saleId,
                null,
                "Customer changed their mind",
                null,
                List.of(new PosCommands.ReturnLine(lineId, null, null, null, bd("1"), null, null, List.of(serial))),
                List.of(new PosCommands.Refund(methods.get("CASH"), amount, null)));
    }

    PosCommands.Return approved(PosCommands.Return command) throws Exception {
        var quote = ok(
                cashier,
                "/api/pos/returns/quote",
                new PosCommands.ReturnQuote(
                        command.sessionId(), command.saleId(), command.customerId(), command.lines()));
        @SuppressWarnings("unchecked")
        var requirement = (Map<String, Object>) quote.get("approval");
        if (requirement == null) return command;
        String override =
                grant(str(requirement, "action"), str(requirement, "subject"), dec(requirement.get("amount")));
        return new PosCommands.Return(
                command.sessionId(),
                command.saleId(),
                command.customerId(),
                command.reason(),
                override,
                command.lines(),
                command.refunds());
    }
}
