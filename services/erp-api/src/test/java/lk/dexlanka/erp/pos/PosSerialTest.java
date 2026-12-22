package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.concurrency.Race.statuses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.concurrency.Race;
import lk.dexlanka.erp.serials.SerialCommands;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * V112 (MB-6b) serials at the till: a serial-tracked line sells exactly its scanned IMEIs once (two registers racing
 * for one IMEI sell it once, and the database refuses a second open sale), registers a warranty from the business
 * date, a return brings the unit back for inspection and it can be resold, and a post-void puts it straight back.
 */
class PosSerialTest extends PosTestSupport {
    static final String IMEI_1 = "358472110000147";
    static final String IMEI_2 = "358472110000220";
    static final String IMEI_3 = "358472110000303";

    String phone;
    String lot;

    @BeforeEach
    void phones() throws Exception {
        phone = item("PH-1", "Phone", "TRADING_GOOD", "pcs", "50000");
        price(phone, "pcs", "65000.00");
        ok(
                manager,
                "/api/serials/items/" + phone + "/settings",
                new SerialCommands.Settings(true, "IMEI", 12, "SELLER"));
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
                .containsEntry("warehouse_id", null);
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
