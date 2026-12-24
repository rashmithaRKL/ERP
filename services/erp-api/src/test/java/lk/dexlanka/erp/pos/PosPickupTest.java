package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.receivables.SettlementCommands;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PosPickupTest extends PosTestSupport {
    private static final String PICKUPS = "/api/pos/pickups";

    @Autowired
    PosLedger ledger;

    @Autowired
    Store store;

    @Autowired
    PosPickupService pickups;

    @Test
    void structuredCakeUsesManagerScheduleAndMustBeReadyForCollection() throws Exception {
        String day = Store.today().plusDays(1).toString();
        lot(bottle, "2", "12", null);
        var cart = cart(customer(), line(bottle, "1"));
        var booking = new PosCommands.BookPickup(
                session,
                "CAKE",
                day + "T14:00",
                "Birthday order",
                bd("0"),
                bd("30"),
                cart,
                "CAKE-SMOKE",
                new PosCommands.CakeDetails("Birthday", day + "T09:00", "Pink", "Vanilla", "Small", null, null),
                null);
        String pickup = str(ok(cashier, PICKUPS, booking), "id");
        String schedule = PICKUPS + "/production?from=" + day + "T00:00&to=" + day + "T23:59";
        query(cashier, schedule).andExpect(status().isForbidden());
        query(manager, schedule)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(pickup))
                .andExpect(jsonPath("$.items[0].fulfilment_status").value("AWAITING_PRODUCTION"));

        var sale = new PosCommands.Complete(session, cart, List.of(cash("30")), bd("30"), null, null, pickup);
        command(cashier, "/api/pos/sales", sale).andExpect(status().isConflict());
        String production = PICKUPS + "/" + pickup + "/production";
        var start = Map.of("expectedVersion", 0, "fulfilmentStatus", "IN_PRODUCTION", "reason", "Started the cake");
        command(cashier, production, start).andExpect(status().isForbidden());
        ok(manager, production, start);
        ok(
                manager,
                production,
                Map.of("expectedVersion", 1, "fulfilmentStatus", "READY", "reason", "Packed and ready"));
        ok(cashier, "/api/pos/sales", sale);
        assertThat(pickupStatus(pickup)).isEqualTo("COLLECTED");
    }

    @Test
    void reservationExpiryReleasesStockExactlyOnceAndKeepsCredit() throws Exception {
        String day = Store.today().plusDays(1).toString();
        String stock = lot(cap, "4", "2", null);
        var cart = cart(customer(), line(cap, "2"));
        String pickup = str(
                ok(
                        cashier,
                        PICKUPS,
                        new PosCommands.BookPickup(
                                session,
                                "RESERVATION",
                                day + "T14:00",
                                "Trial booking",
                                bd("5"),
                                bd("10"),
                                cart,
                                null,
                                null,
                                day + "T15:00")),
                "id");
        assertThat(reserved(stock)).isEqualByComparingTo("2");
        String past = Store.today().minusDays(1).toString();
        update(
                "UPDATE pos_pickup_orders SET pickup_at=?::timestamp,expires_at=?::timestamp WHERE id=?",
                past + "T14:00",
                past + "T15:00",
                pickup);
        var sale = new PosCommands.Complete(session, cart, List.of(cash("5")), bd("10"), null, null, pickup);
        command(cashier, "/api/pos/sales", sale).andExpect(status().isConflict());
        TenantContext.run(cashier.tenant(), () -> pickups.expire(cashier.tenant(), pickup));
        TenantContext.run(cashier.tenant(), () -> pickups.expire(cashier.tenant(), pickup));
        assertThat(pickupStatus(pickup)).isEqualTo("EXPIRED");
        assertThat(reserved(stock)).isEqualByComparingTo("0");
        assertThat(onHand(stock)).isEqualByComparingTo("4");
        var quote = ok(cashier, "/api/pos/registers/" + register + "/quote", cart);
        assertThat(dec(quote.get("store_credit"))).isEqualByComparingTo("5");
    }

    @Test
    void reservationHoldsStockAndCollectionIssuesExactlyOnce() throws Exception {
        String stock = lot(bottle, "4", "12", null);
        var cart = cart(customer(), line(bottle, "3"));
        var booking = booking("RESERVATION", "0", "90", cart);
        String bookKey = id();
        var saved = json(command(cashier, PICKUPS, booking, bookKey).andExpect(status().isOk()));
        var replay = json(command(cashier, PICKUPS, booking, bookKey).andExpect(status().isOk()));
        assertThat(replay.get("id")).isEqualTo(saved.get("id"));
        assertThat(reserved(stock)).isEqualByComparingTo("3");
        assertThat(onHand(stock)).isEqualByComparingTo("4");
        command(cashier, PICKUPS, booking).andExpect(status().isConflict());
        assertThat(reserved(stock)).isEqualByComparingTo("3");

        var another = cart(null, line(bottle, "2"));
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, another, List.of(cash("60")), bd("60"), null, null))
                .andExpect(status().isConflict());
        var outsider = createUser(t.id(), "CASHIER");
        query(outsider, PICKUPS + "?registerId=" + register).andExpect(status().isNotFound());
        String pickup = str(saved, "id");
        query(cashier, PICKUPS + "/" + pickup + "?registerId=" + register).andExpect(status().isOk());

        String checkoutKey = id();
        // The saved items and customer are authoritative even if a caller sends a different cart.
        var done = new PosCommands.Complete(session, another, List.of(cash("100")), bd("90"), null, null, pickup);
        var receipt = json(command(cashier, "/api/pos/sales", done, checkoutKey).andExpect(status().isOk()));
        assertThat(sale(receipt).get("pickup_number")).isEqualTo(saved.get("number"));
        assertThat(list(receipt, "lines").getFirst().get("item_id")).isEqualTo(bottle);
        assertThat(onHand(stock)).isEqualByComparingTo("1");
        assertThat(reserved(stock)).isEqualByComparingTo("0");
        assertThat(pickupStatus(pickup)).isEqualTo("COLLECTED");
        var checkoutReplay =
                json(command(cashier, "/api/pos/sales", done, checkoutKey).andExpect(status().isOk()));
        assertThat(sale(checkoutReplay).get("id")).isEqualTo(sale(receipt).get("id"));
        command(cashier, "/api/pos/sales", done).andExpect(status().isConflict());
        assertThat(onHand(stock)).isEqualByComparingTo("1");
    }

    @Test
    void cakeAdvanceStaysWithTheOrderAndPaysPartOfCollection() throws Exception {
        String customer = customer();
        var cart = cart(customer, line(bottle, "3"));
        var drawerBefore = ledger.drawer(cashier, session);
        var advanceBefore = balance("CUSTOMER_ADVANCES");
        var booking = booking("CAKE", "40", "90", cart);
        String key = id();
        var saved = json(command(cashier, PICKUPS, booking, key).andExpect(status().isOk()));
        command(cashier, PICKUPS, booking, key).andExpect(status().isOk());
        String pickup = str(saved, "id");
        assertThat(saved.get("advance_receipt")).asString().startsWith("RCT-");
        String byRegister = PICKUPS + "?registerId=" + register + "&kind=";
        assertThat(list(json(query(cashier, byRegister + "CAKE")), "items"))
                .extracting(item -> item.get("id"))
                .containsExactly(pickup);
        assertThat(list(json(query(cashier, byRegister + "RESERVATION")), "items"))
                .isEmpty();
        assertThat(ledger.drawer(cashier, session).subtract(drawerBefore)).isEqualByComparingTo("40.00");
        assertThat(balance("CUSTOMER_ADVANCES").subtract(advanceBefore)).isEqualByComparingTo("-40.00");
        var normal = ok(cashier, "/api/pos/registers/" + register + "/quote", cart);
        assertThat(dec(normal.get("store_credit"))).isEqualByComparingTo("0.00");
        var collection = ok(cashier, "/api/pos/registers/" + register + "/quote?pickupId=" + pickup, cart);
        assertThat(dec(collection.get("pickup_advance"))).isEqualByComparingTo("40.00");
        assertThat(dec(collection.get("balance_due"))).isEqualByComparingTo("50.00");
        String advanceReceipt =
                str(row("SELECT advance_receipt_id FROM pos_pickup_orders WHERE id=?", pickup), "advance_receipt_id");
        command(
                        finance,
                        "/api/receivables/refunds",
                        new SettlementCommands.Refund(
                                advanceReceipt, Store.today().toString(), bd("5"), "CASH", null, null, null))
                .andExpect(status().isConflict());

        // A made-to-order cake can be booked without finished stock. Collection waits until the product is stocked.
        var complete = new PosCommands.Complete(session, cart, List.of(cash("100")), bd("90"), null, null, pickup);
        command(cashier, "/api/pos/sales", complete).andExpect(status().isConflict());
        assertThat(pickupStatus(pickup)).isEqualTo("OPEN");
        assertThat(ledger.drawer(cashier, session).subtract(drawerBefore)).isEqualByComparingTo("40.00");
        String stock = lot(bottle, "10", "12", null);
        var receipt = ok(cashier, "/api/pos/sales", complete);
        assertThat(dec(sale(receipt).get("change_amount"))).isEqualByComparingTo("50.00");
        assertThat(list(receipt, "tenders").getFirst()).containsEntry("name", "Pickup advance");
        assertThat(decimal("SELECT unallocated_amount FROM customer_receipts WHERE id=?", advanceReceipt))
                .isEqualByComparingTo("0");
        assertThat(onHand(stock)).isEqualByComparingTo("7");
        assertThat(ledger.drawer(cashier, session).subtract(drawerBefore)).isEqualByComparingTo("90.00");
        assertThat(balance("CUSTOMER_ADVANCES")).isEqualByComparingTo(advanceBefore);
        trialBalanceBalances();
    }

    @Test
    void cancellationReleasesStockAndMakesTheAdvanceAvailableForRefund() throws Exception {
        String stock = lot(cap, "4", "2", null);
        var cart = cart(customer(), line(cap, "4"));
        var saved = ok(cashier, PICKUPS, booking("RESERVATION", "8", "20", cart));
        String advanceReceipt = str(
                row("SELECT advance_receipt_id FROM pos_pickup_orders WHERE id=?", saved.get("id")),
                "advance_receipt_id");
        assertThat(reserved(stock)).isEqualByComparingTo("4");
        String cancelPath = PICKUPS + "/" + saved.get("id") + "/cancel";
        command(cashier, cancelPath, new PosCommands.CancelPickup(session, "Customer cancelled"))
                .andExpect(status().isConflict());
        assertThat(reserved(stock)).isEqualByComparingTo("4");
        String approval = grant("CANCEL_PICKUP", str(saved, "id"), bd("8"));
        var cancelled = ok(cashier, cancelPath, new PosCommands.CancelPickup(session, "Customer cancelled", approval));
        assertThat(dec(cancelled.get("advance_available_as_credit"))).isEqualByComparingTo("8");
        assertThat(reserved(stock)).isEqualByComparingTo("0");
        var quote = ok(cashier, "/api/pos/registers/" + register + "/quote", cart);
        assertThat(dec(quote.get("store_credit"))).isEqualByComparingTo("8");
        ok(
                finance,
                "/api/receivables/refunds",
                new SettlementCommands.Refund(
                        advanceReceipt, Store.today().toString(), bd("8"), "CASH", null, null, null));
        assertThat(decimal("SELECT unallocated_amount FROM customer_receipts WHERE id=?", advanceReceipt))
                .isEqualByComparingTo("0");
        assertThat(pickupStatus(str(saved, "id"))).isEqualTo("CANCELLED");
    }

    @Test
    void fullyPrepaidPickupCanCompleteWithoutAnotherTender() throws Exception {
        lot(cap, "3", "2", null);
        var cart = cart(customer(), line(cap, "2"));
        var saved = ok(cashier, PICKUPS, booking("RESERVATION", "10", "10", cart));
        var ordinary = new PosCommands.Complete(session, cart, List.of(), bd("10"), null, null);
        assertThat(store.encode(ordinary)).doesNotContain("pickupId").doesNotContain("paymentSupplied");
        command(cashier, "/api/pos/sales", ordinary).andExpect(status().isBadRequest());
        var prepaid = new PosCommands.Complete(session, cart, List.of(), bd("10"), null, null, str(saved, "id"));
        var receipt = ok(cashier, "/api/pos/sales", prepaid);
        assertThat(list(receipt, "tenders")).hasSize(1);
        assertThat(dec(sale(receipt).get("change_amount"))).isEqualByComparingTo("0");
    }

    @Test
    void monitorFiltersAndPagesAcrossRegistersForManagersOnly() throws Exception {
        String second = str(ok(manager, "/api/pos/registers", registerCommand("R2", "R2", true)), "id");
        String secondShift = open(manager, second);
        String customer = customer();
        var cake = ok(cashier, PICKUPS, booking("CAKE", "0", "30", cart(customer, line(bottle, "1"))));
        lot(cap, "5", "2", null);
        var reservation = ok(
                manager,
                PICKUPS,
                new PosCommands.BookPickup(
                        secondShift,
                        "RESERVATION",
                        Store.today().plusDays(1) + "T14:00",
                        "",
                        bd("0"),
                        bd("5"),
                        cart(customer, line(cap, "1"))));
        String cakeId = str(cake, "id");
        String reservationId = str(reservation, "id");
        update(
                "UPDATE pos_pickup_orders SET pickup_at=? WHERE id=?",
                Store.today().minusDays(1).atTime(10, 0),
                cakeId);
        update(
                "UPDATE pos_pickup_orders SET pickup_at=? WHERE id=?",
                Store.today().atTime(21, 0),
                reservationId);

        String monitor = PICKUPS + "/monitor";
        query(cashier, monitor).andExpect(status().isForbidden());
        query(finance, monitor).andExpect(status().isForbidden());
        query(manager, monitor + "?status=OVERDUE")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(cakeId))
                .andExpect(jsonPath("$.items[0].overdue").value(true))
                .andExpect(jsonPath("$.counts.open").value(2))
                .andExpect(jsonPath("$.counts.today").value(1));
        query(manager, monitor + "?status=TODAY&kind=RESERVATION&registerId=" + second)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(reservationId))
                .andExpect(jsonPath("$.counts.open").value(1));
        query(manager, monitor + "?limit=1&q=" + cake.get("number"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(cakeId))
                .andExpect(jsonPath("$.next").value(""));
        query(manager, monitor + "?limit=1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.next").value(cakeId));
        query(manager, monitor + "?limit=1&after=" + cakeId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(reservationId))
                .andExpect(jsonPath("$.next").value(""));
        ok(
                manager,
                PICKUPS + "/" + reservationId + "/cancel",
                new PosCommands.CancelPickup(secondShift, "Demo cancellation"));
        query(admin, monitor + "?status=CANCELLED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].cancellation_reason").value("Demo cancellation"))
                .andExpect(jsonPath("$.items[0].overdue").value(false));
    }

    private PosCommands.BookPickup booking(String kind, String advance, String total, PosCommands.Cart cart) {
        String pickup = Store.today().plusDays(1) + "T14:00";
        return new PosCommands.BookPickup(
                session, kind, pickup, "Chocolate, write Happy Birthday", bd(advance), bd(total), cart);
    }

    private String customer() {
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Pickup Customer','CUSTOMER')",
                customer,
                t.id());
        return customer;
    }

    private BigDecimal reserved(String lot) {
        return decimal("SELECT reserved FROM stock_balances WHERE tenant_id=? AND lot_id=?", t.id(), lot);
    }

    private String pickupStatus(String pickup) {
        return str(row("SELECT status FROM pos_pickup_orders WHERE tenant_id=? AND id=?", t.id(), pickup), "status");
    }
}
