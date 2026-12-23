package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V116 cash on delivery: the delivered order sells on the COD tender from the courier's lots, collections move the
 * balance into courier custody, a remittance brings the cash into the till with a fee and a variance under approval, a
 * refused order comes back to stock, and the daily reconciliation stays clean.
 */
class CodDeliveryTest extends PosTestSupport {
    private static final String DELIVERIES = "/api/pos/deliveries";
    private static final String DAILY = "/api/accounting/reconciliation/daily";

    @Autowired
    PosLedger ledger;

    @Test
    void deliveredOrderSellsOnCodAndIsCollectedAndRemitted() throws Exception {
        String stock = lot(bottle, "5", "12", null);
        var cart = cart(customer(), line(bottle, "3"));
        var pickup = ok(cashier, "/api/pos/pickups", booking("20", "90", cart));
        String pickupId = str(pickup, "id");
        String courier = courier("Speedy Couriers");
        var drawer = ledger.drawer(cashier, session);

        String delivery = plan(pickupId, "90");
        assertThat(str(row("SELECT cod_delivery_id FROM pos_pickup_orders WHERE id=?", pickupId), "cod_delivery_id"))
                .isEqualTo(delivery);
        var tillCheckout = new PosCommands.Complete(session, cart, List.of(cash("70")), bd("90"), null, null, pickupId);
        command(cashier, "/api/pos/sales", tillCheckout).andExpect(status().isConflict());
        ok(
                manager,
                DELIVERIES + "/" + delivery + "/dispatch",
                new CodDeliveryService.Dispatch(courier, "TRK-1", now()));
        assertThat(get(finance, DELIVERIES + "/outstanding").get("items"))
                .asList()
                .hasSize(1);

        // Delivered: one sale in the open shift of the pickup's register, the balance on the COD tender.
        var delivered = new CodDeliveryService.Outcome("DELIVERED", now(), null, "OTP 4411");
        String key = id();
        var sold = json(command(manager, DELIVERIES + "/" + delivery + "/outcomes", delivered, key)
                .andExpect(status().isOk()));
        var replay = json(command(manager, DELIVERIES + "/" + delivery + "/outcomes", delivered, key)
                .andExpect(status().isOk()));
        assertThat(replay.get("saleId")).isEqualTo(sold.get("saleId"));
        assertThat(dec(sold.get("codAmount"))).isEqualByComparingTo("70.00");
        String saleId = str(sold, "saleId");
        var sale = row("SELECT session_id,receipt_status FROM pos_sales WHERE id=?", saleId);
        assertThat(sale).containsEntry("session_id", session).containsEntry("receipt_status", "NOT_PRINTED");
        assertThat(count("SELECT COUNT(*) FROM pos_sale_tenders WHERE sale_id=? AND type='COD'", saleId))
                .isEqualTo(1);
        assertThat(str(row("SELECT status FROM pos_pickup_orders WHERE id=?", pickupId), "status"))
                .isEqualTo("COLLECTED");
        assertThat(onHand(stock)).isEqualByComparingTo("2");
        assertThat(decimal("SELECT reserved FROM stock_balances WHERE lot_id=?", stock))
                .isEqualByComparingTo("0");
        assertThat(balance("COD_RECEIVABLE")).isEqualByComparingTo("70.00");
        // The advance was cash at booking; the delivered sale adds nothing to the drawer.
        assertThat(ledger.drawer(cashier, session).subtract(drawer)).isEqualByComparingTo("0");
        command(
                        manager,
                        DELIVERIES + "/" + delivery + "/outcomes",
                        new CodDeliveryService.Outcome("DELIVERED", now(), null, null))
                .andExpect(status().isConflict());
        command(cashier, "/api/pos/sales/" + saleId + "/void", new PosCommands.PostVoid(session, "Wrong order", "x"))
                .andExpect(status().isConflict());
        // The till never offers the COD tender.
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_payment_methods WHERE tenant_id=? AND type='COD' AND account='COD_RECEIVABLE'",
                        t.id()))
                .isEqualTo(1);

        // Collections: part payments up to what the customer owes; a reversal before remittance.
        String collections = DELIVERIES + "/" + delivery + "/collections";
        var first = ok(manager, collections, new CodDeliveryService.Collection(now(), bd("50"), "Slip 1"));
        assertThat(dec(first.get("customerDue"))).isEqualByComparingTo("20.00");
        command(manager, collections, new CodDeliveryService.Collection(now(), bd("30"), null))
                .andExpect(status().isConflict());
        command(finance, collections, new CodDeliveryService.Collection(now(), bd("5"), null))
                .andExpect(status().isForbidden());
        var second = ok(manager, collections, new CodDeliveryService.Collection(now(), bd("20"), null));
        assertThat(balance("COURIER_CUSTODY")).isEqualByComparingTo("70.00");
        assertThat(balance("COD_RECEIVABLE")).isEqualByComparingTo("0.00");
        String reverse = "/api/pos/cod-collections/" + second.get("id") + "/reverse";
        ok(manager, reverse, new CodDeliveryService.Reverse("Courier did not collect"));
        command(manager, reverse, new CodDeliveryService.Reverse("Again")).andExpect(status().isConflict());
        assertThat(balance("COD_RECEIVABLE")).isEqualByComparingTo("20.00");
        var third = ok(manager, collections, new CodDeliveryService.Collection(now(), bd("20"), null));
        var open = get(cashier, "/api/pos/cod-collections?open=true&courierId=" + courier);
        assertThat(list(open, "items")).extracting(c -> c.get("id")).containsExactly(third.get("id"), first.get("id"));
        assertThat(dec(list(get(cashier, "/api/pos/cod-couriers"), "items")
                        .getFirst()
                        .get("with_courier")))
                .isEqualByComparingTo("70.00");

        // Remittance: 70 collected, fee 5, 64 counted (1 short), approved for 6.
        var remit = new CodRemittanceService.Remittance(
                session,
                courier,
                "RUN-1",
                bd("64"),
                bd("5"),
                List.of(
                        new CodRemittanceService.Allocation(str(first, "id"), bd("50")),
                        new CodRemittanceService.Allocation(str(third, "id"), bd("20"))),
                null,
                null);
        // A fee or an over/short needs a reason first, then the supervisor's approval.
        command(cashier, "/api/pos/cod-remittances", remit)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Give a reason for the courier fee or the cash over or short"));
        String why = "Courier fee per contract; Rs. 1 coin missing";
        var explained = new CodRemittanceService.Remittance(
                session, courier, "RUN-1", bd("64"), bd("5"), remit.allocations(), null, why);
        command(cashier, "/api/pos/cod-remittances", explained)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        String approval = grant("COD_REMITTANCE", courier + ":RUN-1", bd("6"));
        var approved = new CodRemittanceService.Remittance(
                session, courier, "RUN-1", bd("64"), bd("5"), remit.allocations(), approval, why);
        String remitKey = id();
        var remitted = json(
                command(cashier, "/api/pos/cod-remittances", approved, remitKey).andExpect(status().isOk()));
        var remitReplay = json(
                command(cashier, "/api/pos/cod-remittances", approved, remitKey).andExpect(status().isOk()));
        assertThat(remitReplay.get("id")).isEqualTo(remitted.get("id"));
        assertThat(dec(remitted.get("variance"))).isEqualByComparingTo("-1.00");
        assertThat(remitted).containsEntry("varianceReason", why);
        assertThat(str(
                        row("SELECT detail FROM audit_events WHERE tenant_id=? AND action='POS_COD_REMITTED'", t.id()),
                        "detail"))
                .contains("reason: " + why);
        assertThat(balance("COURIER_CUSTODY")).isEqualByComparingTo("0.00");
        assertThat(balance("COURIER_FEES")).isEqualByComparingTo("5.00");
        assertThat(ledger.drawer(cashier, session).subtract(drawer)).isEqualByComparingTo("64.00");
        command(
                        manager,
                        "/api/pos/cod-collections/" + first.get("id") + "/reverse",
                        new CodDeliveryService.Reverse("Too late"))
                .andExpect(status().isConflict());
        command(cashier, "/api/pos/cod-remittances", approved).andExpect(status().isConflict());

        var detail = get(manager, DELIVERIES + "/" + delivery);
        @SuppressWarnings("unchecked")
        var balances = (Map<String, Object>) detail.get("balances");
        assertThat(dec(balances.get("customer_due"))).isEqualByComparingTo("0");
        assertThat(dec(balances.get("with_courier"))).isEqualByComparingTo("0");
        assertThat(dec(balances.get("remitted"))).isEqualByComparingTo("70");
        assertThat(list(get(finance, DELIVERIES + "/outstanding"), "items")).isEmpty();
        var listed = get(finance, "/api/pos/cod-remittances?courierId=" + courier);
        assertThat(list(listed, "items")).hasSize(1);
        var one = get(finance, "/api/pos/cod-remittances/" + remitted.get("id"));
        assertThat(list(one, "allocations")).hasSize(2);
        @SuppressWarnings("unchecked")
        var header = (Map<String, Object>) one.get("remittance");
        assertThat(header).containsEntry("variance_reason", why);
        assertThat(list(listed, "items").getFirst()).containsEntry("variance_reason", why);
        query(cashier, "/api/pos/cod-remittances").andExpect(status().isForbidden());

        trialBalanceBalances();
        var lines = lines(get(finance, DAILY));
        assertThat(lines).allSatisfy(l -> assertThat(l).containsEntry("flagged", false));
        assertThat(lines).extracting(l -> l.get("code")).contains("COD_RECEIVABLE_BALANCE", "COD_CUSTODY_BALANCE");
    }

    @Test
    void refusedOrderComesBackToStockWithDamageQuarantined() throws Exception {
        String stock = lot(bottle, "5", "12", null);
        var cart = cart(customer(), line(bottle, "3"));
        String pickupId = str(ok(cashier, "/api/pos/pickups", booking("0", "90", cart)), "id");
        String courier = courier("Lanka Riders");
        String delivery = plan(pickupId, "90");
        ok(manager, DELIVERIES + "/" + delivery + "/dispatch", new CodDeliveryService.Dispatch(courier, "LR-9", now()));
        command(
                        manager,
                        DELIVERIES + "/" + delivery + "/collections",
                        new CodDeliveryService.Collection(now(), bd("10"), null))
                .andExpect(status().isConflict());
        ok(
                manager,
                DELIVERIES + "/" + delivery + "/outcomes",
                new CodDeliveryService.Outcome("REFUSED", now(), "Customer refused the parcel", null));
        BigDecimal inventory = balance("FG_INVENTORY");
        var damaged = List.of(new CodDeliveryService.Damaged(stock, bd("1")));
        command(
                        manager,
                        DELIVERIES + "/" + delivery + "/returns",
                        new CodDeliveryService.Handback("Box crushed", true, false, damaged))
                .andExpect(status().isConflict());
        var back = ok(
                manager,
                DELIVERIES + "/" + delivery + "/returns",
                new CodDeliveryService.Handback("Box crushed", true, true, damaged));
        assertThat(back).containsEntry("pickupCancelled", true);
        assertThat(str(row("SELECT status FROM pos_pickup_orders WHERE id=?", pickupId), "status"))
                .isEqualTo("CANCELLED");
        assertThat(decimal("SELECT reserved FROM stock_balances WHERE lot_id=?", stock))
                .isEqualByComparingTo("0");
        assertThat(onHand(stock)).isEqualByComparingTo("4");
        String quarantine = str(
                row("SELECT quarantine_lot_id FROM pos_cod_quarantine WHERE delivery_id=?", delivery),
                "quarantine_lot_id");
        assertThat(str(row("SELECT status FROM lots WHERE id=?", quarantine), "status"))
                .isEqualTo("QUARANTINE");
        assertThat(onHand(quarantine)).isEqualByComparingTo("1");
        assertThat(balance("FG_INVENTORY")).isEqualByComparingTo(inventory);
        assertThat(balance("COD_RECEIVABLE")).isEqualByComparingTo("0");
        trialBalanceBalances();
        assertThat(lines(get(finance, DAILY))).allSatisfy(l -> assertThat(l).containsEntry("flagged", false));
    }

    @Test
    void deliveryTakesWhatRemainsOfAPartlyCollectedReservation() throws Exception {
        String caps = lot(cap, "6", "2", null);
        String bottles = lot(bottle, "5", "12", null);
        var cart = cart(customer(), line(cap, "6"), line(bottle, "3"));
        String pickupId = str(ok(cashier, "/api/pos/pickups", booking("30", "120", cart)), "id");
        // Two caps at the till first: the deposit pays them and 20 of it stays with the booking.
        ok(
                cashier,
                "/api/pos/sales",
                new PosCommands.Complete(
                        session,
                        cart,
                        List.of(),
                        bd("10"),
                        null,
                        null,
                        pickupId,
                        List.of(new PosCommands.PickupLine(1, bd("2"))),
                        0));
        command(manager, DELIVERIES, planCommand(pickupId, "120")).andExpect(status().isConflict());
        String delivery = plan(pickupId, "110");
        String courier = courier("Bakery Riders");
        ok(manager, DELIVERIES + "/" + delivery + "/dispatch", new CodDeliveryService.Dispatch(courier, "BR-7", now()));
        assertThat(rows(
                                "SELECT pickup_line_id,quantity FROM pos_cod_handover_lines WHERE delivery_id=? ORDER BY 1",
                                delivery)
                        .stream()
                        .map(r -> r.get("pickup_line_id") + "="
                                + dec(r.get("quantity")).stripTrailingZeros())
                        .toList())
                .containsExactly("1=4", "2=3");

        var sold = ok(
                manager,
                DELIVERIES + "/" + delivery + "/outcomes",
                new CodDeliveryService.Outcome("DELIVERED", now(), null, null));
        assertThat(dec(sold.get("codAmount"))).isEqualByComparingTo("90.00");
        assertThat(onHand(caps)).isEqualByComparingTo("0");
        assertThat(onHand(bottles)).isEqualByComparingTo("2");
        assertThat(str(row("SELECT status FROM pos_pickup_orders WHERE id=?", pickupId), "status"))
                .isEqualTo("COLLECTED");
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_pickup_lines WHERE pickup_id=? AND collected_quantity<>booked_quantity",
                        pickupId))
                .isZero();
        assertThat(balance("COD_RECEIVABLE")).isEqualByComparingTo("90.00");
        trialBalanceBalances();
        assertThat(lines(get(finance, DAILY))).allSatisfy(l -> assertThat(l).containsEntry("flagged", false));
    }

    @Test
    void rolesAndTenantsAreGuarded() throws Exception {
        lot(bottle, "5", "12", null);
        String pickupId =
                str(ok(cashier, "/api/pos/pickups", booking("0", "90", cart(customer(), line(bottle, "3")))), "id");
        command(cashier, "/api/pos/cod-couriers", new CodDeliveryService.Courier("Nope"))
                .andExpect(status().isForbidden());
        String courier = courier("City Express");
        command(cashier, DELIVERIES, planCommand(pickupId, "90")).andExpect(status().isForbidden());
        String delivery = plan(pickupId, "90");
        query(cashier, "/api/pos/cod-couriers").andExpect(status().isOk());
        query(cashier, "/api/pos/cod-collections").andExpect(status().isOk());
        query(cashier, DELIVERIES + "/outstanding").andExpect(status().isForbidden());
        var other = createTenant("Other bakery");
        var outsider = createUser(other.id(), "ADMIN");
        query(outsider, DELIVERIES + "/" + delivery).andExpect(status().isNotFound());
        command(
                        outsider,
                        DELIVERIES + "/" + delivery + "/dispatch",
                        new CodDeliveryService.Dispatch(courier, "X-1", now()))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ helpers

    private static LocalDateTime now() {
        return CodDeliveryService.now().truncatedTo(ChronoUnit.SECONDS);
    }

    private PosCommands.BookPickup booking(String advance, String total, PosCommands.Cart cart) {
        return new PosCommands.BookPickup(
                session,
                "RESERVATION",
                Store.today().plusDays(1) + "T14:00",
                "Deliver to home",
                bd(advance),
                bd(total),
                cart);
    }

    private String courier(String name) throws Exception {
        return str(ok(admin, "/api/pos/cod-couriers", new CodDeliveryService.Courier(name)), "id");
    }

    private CodDeliveryService.Plan planCommand(String pickupId, String total) {
        return new CodDeliveryService.Plan(
                pickupId,
                "Nimal Perera",
                "0771234567",
                "12 Lake Road, Colombo 5",
                "Ring twice",
                Store.today().plusDays(1).atTime(12, 0),
                bd("0"),
                bd(total));
    }

    private String plan(String pickupId, String total) throws Exception {
        return str(ok(manager, DELIVERIES, planCommand(pickupId, total)), "id");
    }

    private String customer() {
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Delivery Customer','CUSTOMER')",
                customer,
                t.id());
        return customer;
    }

    private static List<Map<String, Object>> lines(Map<String, Object> report) {
        return list(report, "sections").stream()
                .flatMap(section -> list(section, "lines").stream())
                .toList();
    }
}
