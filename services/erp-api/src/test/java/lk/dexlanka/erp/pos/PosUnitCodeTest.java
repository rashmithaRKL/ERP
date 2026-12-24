package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.catalog.ItemCommands;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.serials.SerialCommands;
import lk.dexlanka.erp.serials.UnitCodeCommands;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * V122 unit barcodes: each unit of a cake carries its own code (its V112 serial). Codes are generated for the stock
 * without one (unique in-store EAN-13 codes, retried safely) or scanned in one after another (duplicates, another
 * product's codes and product barcodes refused); labels record when they were printed; the till adds the exact unit of
 * a scanned code, sells each code once and says when and on which receipt it was sold; a return brings it back for a
 * check and a post-void straight into stock. Other workspaces and roles without the right see and change nothing.
 */
class PosUnitCodeTest extends PosTestSupport {
    String cake;
    String lot;

    @BeforeEach
    void cakes() throws Exception {
        cake = item("CK-1", "Chocolate cake", "FINISHED_GOOD", "pcs", "1800");
        price(cake, "pcs", "3000.00");
        ok(admin, "/api/serials/items/" + cake + "/settings", new SerialCommands.Settings(true, "ANY", null, null));
        lot = lot(cake, "3", "1800", null);
    }

    String path(String item) {
        return "/api/serials/items/" + item + "/unit-codes";
    }

    @SuppressWarnings("unchecked")
    List<String> codes(Map<String, Object> result) {
        return ((List<Map<String, Object>>) result.get("units"))
                .stream().map(u -> str(u, "code")).toList();
    }

    @SuppressWarnings("unchecked")
    List<String> unitIds(Map<String, Object> result) {
        return ((List<Map<String, Object>>) result.get("units"))
                .stream().map(u -> str(u, "id")).toList();
    }

    static boolean ean13(String code) {
        if (!code.matches("[0-9]{13}")) return false;
        int sum = 0;
        for (int i = 0; i < 12; i++) sum += (code.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        return (10 - sum % 10) % 10 == code.charAt(12) - '0';
    }

    String statusOf(String code) {
        return str(row("SELECT status FROM serial_units WHERE tenant_id=? AND serial_no=?", t.id(), code), "status");
    }

    String unitOf(String code) {
        return str(row("SELECT id FROM serial_units WHERE tenant_id=? AND serial_no=?", t.id(), code), "id");
    }

    static PosCommands.Line unitLine(String item, String... codes) {
        return new PosCommands.Line(
                item, null, null, bd(String.valueOf(codes.length)), null, null, null, List.of(codes));
    }

    Map<String, Object> scan(String code) throws Exception {
        return get(cashier, "/api/pos/scan?registerId=" + register + "&code=" + code);
    }

    @Test
    void generatingGivesEveryUnitInStockItsOwnUniqueCodeOnceEvenWhenRetried() throws Exception {
        var body = new UnitCodeCommands.Generate(null, null);
        var first = json(
                command(admin, path(cake) + "/generate", body, "gen-all-0001").andExpect(status().isOk()));
        var codes = codes(first);
        assertThat(first).containsEntry("count", 3).containsEntry("withoutCode", 0);
        assertThat(codes).hasSize(3).allSatisfy(code -> {
            assertThat(code).startsWith("29");
            assertThat(ean13(code)).as(code + " is a valid EAN-13").isTrue();
        });
        assertThat(new HashSet<>(codes)).hasSize(3);
        // A retry with the same key returns the same codes and adds nothing.
        var again = json(
                command(admin, path(cake) + "/generate", body, "gen-all-0001").andExpect(status().isOk()));
        assertThat(codes(again)).isEqualTo(codes);
        assertThat(count("SELECT COUNT(*) FROM serial_units WHERE tenant_id=? AND item_id=?", t.id(), cake))
                .isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM serial_registrations WHERE tenant_id=? AND lot_id=?", t.id(), lot))
                .isEqualTo(1);
        // No stock is added: the codes go on the stock that was there.
        assertThat(onHand(lot)).isEqualByComparingTo("3");
        command(admin, path(cake) + "/generate", body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("All stock of SKU CK-1 already has unit codes"));

        // New stock: a chosen number of codes, never more than the units without one.
        String second = lot(cake, "2", "1800", null);
        command(admin, path(cake) + "/generate", new UnitCodeCommands.Generate(null, 3))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("SKU CK-1 has 2 pcs without a unit code: generate at most 2, not 3"));
        var one = ok(admin, path(cake) + "/generate", new UnitCodeCommands.Generate(t.finishedWarehouse(), 1));
        assertThat(one).containsEntry("count", 1).containsEntry("withoutCode", 1);
        assertThat(str(
                        row(
                                "SELECT lot_id FROM serial_units WHERE tenant_id=? AND serial_no=?",
                                t.id(),
                                codes(one).getFirst()),
                        "lot_id"))
                .isEqualTo(second);
        command(admin, path(cake) + "/generate", new UnitCodeCommands.Generate(t.rawWarehouse(), null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", startsWith("All stock of SKU CK-1 at ")));

        var listed = get(admin, path(cake));
        @SuppressWarnings("unchecked")
        var summary = (Map<String, Object>) listed.get("summary");
        assertThat(summary)
                .containsEntry("total", 4)
                .containsEntry("not_printed", 4)
                .containsEntry("without_code", 1);
        assertThat(list(listed, "items")).hasSize(4);
        // Oldest batch first, by code within a batch.
        assertThat(list(listed, "items").subList(0, 3))
                .extracting(r -> r.get("code"))
                .containsExactlyElementsOf(codes.stream().sorted().toList());
        var page = get(admin, path(cake) + "?limit=3");
        assertThat(list(page, "items")).hasSize(3);
        var rest = get(admin, path(cake) + "?limit=3&after=" + page.get("next"));
        assertThat(list(rest, "items"))
                .extracting(r -> r.get("code"))
                .containsExactly(codes(one).getFirst());
        assertThat(rest).containsEntry("next", "");

        // Products whose units have no codes of their own, and IMEI products, are refused.
        command(admin, path(bottle) + "/generate", body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", startsWith("SKU FG-B does not give each unit its own barcode")));
        String phone = item("PH-1", "Phone", "TRADING_GOOD", "pcs", "50000");
        ok(admin, "/api/serials/items/" + phone + "/settings", new SerialCommands.Settings(true, "IMEI", null, null));
        lot(phone, "1", "50000", null);
        command(admin, path(phone) + "/generate", body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", startsWith("SKU PH-1 takes IMEI numbers")));
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='UNIT_CODES_GENERATED'",
                        t.id()))
                .isEqualTo(2);
    }

    @Test
    void scannedCodesAreAddedOnceAndClashesAreRefused() throws Exception {
        String other = item("CK-2", "Ribbon cake", "FINISHED_GOOD", "pcs", "1500");
        ok(admin, "/api/serials/items/" + other + "/settings", new SerialCommands.Settings(true, "ANY", null, null));
        lot(other, "1", "1500", null);
        String taken = codes(ok(admin, path(other) + "/generate", new UnitCodeCommands.Generate(null, null)))
                .getFirst();
        ok(admin, "/api/items/" + bottle + "/barcodes", new ItemCommands.Barcode("4791234567896", null));

        // The scan session checks each code as it is scanned.
        assertThat(get(admin, path(cake) + "/check?code=cake-001"))
                .containsEntry("code", "CAKE-001")
                .containsEntry("free", true);
        assertThat(get(admin, path(cake) + "/check?code=" + taken))
                .containsEntry("free", false)
                .containsEntry("reason", "Code " + taken + " is already on another product (SKU CK-2).");
        assertThat(get(admin, path(cake) + "/check?code=4791234567896"))
                .containsEntry("free", false)
                .containsEntry(
                        "reason", "Code 4791234567896 is the product barcode of SKU FG-B, not a unit's own code.");
        assertThat(get(admin, path(cake) + "/check?code=a%20b")).containsEntry("free", false);

        var added = ok(admin, path(cake), new UnitCodeCommands.Add(null, List.of("cake-001", "CAKE-002")));
        assertThat(codes(added)).containsExactly("CAKE-001", "CAKE-002");
        assertThat(added).containsEntry("withoutCode", 1);
        assertThat(statusOf("CAKE-001")).isEqualTo("IN_STOCK");
        assertThat(get(admin, path(cake) + "/check?code=CAKE-001"))
                .containsEntry("free", false)
                .containsEntry("reason", "Code CAKE-001 is already on this product (in stock).");

        command(admin, path(cake), new UnitCodeCommands.Add(null, List.of("CAKE-001")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Code CAKE-001 is already on this product (in stock)."));
        command(admin, path(cake), new UnitCodeCommands.Add(null, List.of("CAKE-003", "cake-003")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Serial CAKE-003 of SKU CK-1 is entered more than once"));
        command(admin, path(cake), new UnitCodeCommands.Add(null, List.of(taken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Code " + taken + " is already on another product (SKU CK-2)."));
        command(admin, path(cake), new UnitCodeCommands.Add(null, List.of("4791234567896")))
                .andExpect(status().isConflict());
        command(admin, path(cake), new UnitCodeCommands.Add(null, List.of("CAKE-003", "CAKE-004")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", startsWith("SKU CK-1 has 1 pcs without a unit code: 2 codes")));
        command(admin, path(cake), new UnitCodeCommands.Add(t.rawWarehouse(), List.of("CAKE-003")))
                .andExpect(status().isConflict());
        ok(admin, path(cake), new UnitCodeCommands.Add(null, List.of("CAKE-003")));
        assertThat(count("SELECT COUNT(*) FROM serial_units WHERE tenant_id=? AND item_id=?", t.id(), cake))
                .isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='UNIT_CODES_ADDED'", t.id()))
                .isEqualTo(2);

        // A unit's code never becomes a product barcode.
        command(admin, "/api/items/" + bottle + "/barcodes", new ItemCommands.Barcode("cake-002", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Barcode cake-002 is the own code of a unit of SKU CK-1; choose another barcode"));
    }

    @Test
    void printedLabelsAreCountedAndListedAsPrintedOrNot() throws Exception {
        var generated = ok(admin, path(cake) + "/generate", new UnitCodeCommands.Generate(null, null));
        var ids = unitIds(generated);
        var codes = codes(generated);

        var printed = ok(
                admin,
                "/api/serials/unit-codes/printed",
                new UnitCodeCommands.Printed(List.of(ids.get(0), ids.get(1))));
        assertThat(printed).containsEntry("count", 2);
        var notYet = get(admin, path(cake) + "?printed=no");
        assertThat(list(notYet, "items")).extracting(r -> r.get("code")).containsExactly(codes.get(2));
        assertThat(list(get(admin, path(cake) + "?printed=yes"), "items")).hasSize(2);

        Actor planner = createUser(t.id(), "PLANNER");
        ok(planner, "/api/serials/unit-codes/printed", new UnitCodeCommands.Printed(List.of(ids.getFirst())));
        var row = row("SELECT * FROM serial_unit_labels WHERE tenant_id=? AND unit_id=?", t.id(), ids.getFirst());
        assertThat(((Number) row.get("print_count")).intValue()).isEqualTo(2);
        assertThat(row).containsEntry("last_printed_by", planner.id());
        @SuppressWarnings("unchecked")
        var summary = (Map<String, Object>) get(admin, path(cake)).get("summary");
        assertThat(summary).containsEntry("not_printed", 1);
        assertThat(list(get(admin, path(cake) + "?q=" + codes.get(1).substring(5)), "items"))
                .extracting(r -> r.get("code"))
                .contains(codes.get(1));

        // A cashier does not print unit labels; units of another workspace are not found.
        command(cashier, "/api/serials/unit-codes/printed", new UnitCodeCommands.Printed(List.of(ids.getFirst())))
                .andExpect(status().isForbidden());
        command(admin, "/api/serials/unit-codes/printed", new UnitCodeCommands.Printed(List.of(ids.getFirst(), id())))
                .andExpect(status().isConflict());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='UNIT_LABELS_PRINTED'", t.id()))
                .isEqualTo(2);
    }

    @Test
    void theTillSellsEachCodeOnceAndAReturnOrVoidMakesItAvailableAgain() throws Exception {
        var codes = codes(ok(admin, path(cake) + "/generate", new UnitCodeCommands.Generate(null, null)));
        String first = codes.get(0);
        String second = codes.get(1);

        // Scanning a unit's code adds that exact unit of the product, at the till's price.
        var scanned = scan(first);
        assertThat(scanned)
                .containsEntry("item_id", cake)
                .containsEntry("unit_serial", first)
                .containsEntry("unit", "pcs")
                .containsEntry("serial_tracked", true);
        assertThat(dec(scanned.get("unit_price"))).isEqualByComparingTo("3000.00");

        var receipt = sell(cart(null, unitLine(cake, first)), total -> List.of(cash(total.toPlainString())));
        var sale = sale(receipt);
        assertThat(statusOf(first)).isEqualTo("SOLD");
        assertThat(onHand(lot)).isEqualByComparingTo("2");
        assertThat(list(receipt, "lines").getFirst().get("serials")).isEqualTo(List.of(first));
        String soldOn = str(
                row("SELECT sold_on FROM serial_sales WHERE tenant_id=? AND unit_id=?", t.id(), unitOf(first)),
                "sold_on");

        // The same code again: already sold, with the date and the receipt.
        query(cashier, "/api/pos/scan?registerId=" + register + "&code=" + first)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Already sold: Chocolate cake (code " + first + ") was sold on " + soldOn + ", receipt "
                                + sale.get("number") + "."));
        // The database still refuses a second sale of the unit.
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(
                                session,
                                cart(null, unitLine(cake, first)),
                                List.of(cash("3000.00")),
                                bd("3000.00"),
                                null,
                                null))
                .andExpect(status().isConflict());

        // The code list shows the sale and its receipt to the owner, not to the store keeper.
        var sold = list(get(admin, path(cake) + "?status=SOLD"), "items").getFirst();
        assertThat(sold).containsEntry("code", first).containsEntry("sale_number", sale.get("number"));
        assertThat(str(sold, "sold_on")).isEqualTo(soldOn);
        Actor keeper = createUser(t.id(), "WAREHOUSE");
        assertThat(list(get(keeper, path(cake) + "?status=SOLD"), "items").getFirst())
                .containsEntry("sale_number", null)
                .containsEntry("sale_id", null);

        // A return brings the unit back for a check; once in stock again the till sells it again.
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        var back = new PosCommands.Return(
                session,
                str(sale, "id"),
                null,
                "Wrong flavour",
                null,
                List.of(new PosCommands.ReturnLine(lineId, null, null, null, bd("1"), null, null, List.of(first))),
                List.of(new PosCommands.Refund(methods.get("CASH"), dec(sale.get("total_amount")), null)));
        ok(cashier, "/api/pos/returns", approved(back));
        assertThat(statusOf(first)).isEqualTo("RETURNED");
        query(cashier, "/api/pos/scan?registerId=" + register + "&code=" + first)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", startsWith("Chocolate cake (code " + first + ") was returned")));
        ok(
                keeper,
                "/api/serials/units/" + unitOf(first) + "/status",
                new SerialCommands.Status("IN_STOCK", "Box sealed"));
        assertThat(scan(first)).containsEntry("unit_serial", first);

        // A post-void puts its units straight back.
        var voided = sale(sell(cart(null, unitLine(cake, first, second)), total -> List.of(card(total))));
        assertThat(statusOf(second)).isEqualTo("SOLD");
        String approval = grant("VOID_SALE", str(voided, "number"), dec(voided.get("total_amount")));
        ok(
                cashier,
                "/api/pos/sales/" + voided.get("id") + "/void",
                new PosCommands.PostVoid(session, "Rang twice", approval));
        assertThat(statusOf(first)).isEqualTo("IN_STOCK");
        assertThat(statusOf(second)).isEqualTo("IN_STOCK");
        assertThat(scan(second)).containsEntry("unit_serial", second);

        // The product's own barcode adds the product without a unit: the cashier still scans which unit it is.
        ok(admin, "/api/items/" + cake + "/barcodes", new ItemCommands.Barcode("4791234567896", null));
        assertThat(scan("4791234567896")).doesNotContainKey("unit_serial").containsEntry("serial_tracked", true);
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(
                                session,
                                cart(null, line(cake, "1")),
                                List.of(cash("3000.00")),
                                bd("3000.00"),
                                null,
                                null))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail").value("Line 1: SKU CK-1 is serial-tracked: scan 1 serial number, not 0"));
        // An unknown code is still "no item has barcode".
        query(cashier, "/api/pos/scan?registerId=" + register + "&code=2999999999994")
                .andExpect(status().isNotFound());
        trialBalanceBalances();
    }

    @Test
    void otherWorkspacesAndRolesWithoutTheRightCannotReadOrChangeUnitCodes() throws Exception {
        var codes = codes(ok(admin, path(cake) + "/generate", new UnitCodeCommands.Generate(null, 1)));
        var other = createTenant("Other bakery");
        Actor stranger = createUser(other.id(), "ADMIN");
        query(stranger, path(cake)).andExpect(status().isNotFound());
        query(stranger, path(cake) + "/check?code=X1").andExpect(status().isNotFound());
        command(stranger, path(cake) + "/generate", new UnitCodeCommands.Generate(null, null))
                .andExpect(status().isNotFound());
        command(stranger, path(cake), new UnitCodeCommands.Add(null, List.of("X1")))
                .andExpect(status().isNotFound());
        command(
                        stranger,
                        "/api/serials/unit-codes/printed",
                        new UnitCodeCommands.Printed(List.of(unitOf(codes.getFirst()))))
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM serial_unit_labels WHERE tenant_id=?", t.id()))
                .isZero();
        // The other workspace's lookup does not find this workspace's code.
        query(stranger, "/api/serials/lookup?serial=" + codes.getFirst())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));

        // Only the store (WAREHOUSE) and the owner add or generate codes.
        Actor planner = createUser(t.id(), "PLANNER");
        command(manager, path(cake) + "/generate", new UnitCodeCommands.Generate(null, null))
                .andExpect(status().isForbidden());
        command(planner, path(cake), new UnitCodeCommands.Add(null, List.of("X1")))
                .andExpect(status().isForbidden());
        command(cashier, path(cake), new UnitCodeCommands.Add(null, List.of("X1")))
                .andExpect(status().isForbidden());
        Actor keeper = createUser(t.id(), "WAREHOUSE");
        assertThat(ok(keeper, path(cake), new UnitCodeCommands.Add(null, List.of("X1"))))
                .containsEntry("count", 1);
    }

    @Test
    void anItemOnAnOpenPickupOrderCannotStartGivingUnitsTheirOwnCodes() throws Exception {
        String bun = item("BR-1", "Tea bun", "FINISHED_GOOD", "pcs", "40");
        String customer = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Nimali','CUSTOMER')", customer, t.id());
        String pickup = id();
        update("""
                INSERT INTO pos_pickup_orders(id,tenant_id,number,register_id,warehouse_id,customer_id,kind,pickup_at,cart,
                                              quoted_total,created_by)
                VALUES(?,?,'PU-1',?,?,?,'RESERVATION',now()+interval '1 day','{}'::jsonb,80,?)""", pickup, t.id(), register, t.finishedWarehouse(), customer, admin.id());
        update(
                "INSERT INTO pos_pickup_lines(tenant_id,pickup_id,line_no,kind,item_id,unit,booked_quantity) VALUES(?,?,1,'ITEM',?,'pcs',2)",
                t.id(),
                pickup,
                bun);
        command(admin, "/api/serials/items/" + bun + "/settings", new SerialCommands.Settings(true, "ANY", null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", startsWith("SKU BR-1 is on an open pickup order")));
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
