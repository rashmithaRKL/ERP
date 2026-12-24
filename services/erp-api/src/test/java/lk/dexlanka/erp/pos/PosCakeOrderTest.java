package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.receivables.SettlementCommands;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V115: partial collection of reservations through the normal sale path, the payment figures of a booking, cancelling
 * or expiring a partly collected remainder, and the manager calendar.
 */
class PosCakeOrderTest extends PosTestSupport {
    private static final String PICKUPS = "/api/pos/pickups";
    private static final String SALES = "/api/pos/sales";
    private static final String DAILY = "/api/accounting/reconciliation/daily";

    @Autowired
    PosLedger ledger;

    @Autowired
    PosPickupService pickups;

    @Test
    void reservationIsCollectedInPartsWithTheDepositFirstAndOnlyTheSelectedStockLeavesTheHold() throws Exception {
        String caps = lot(cap, "10", "2", null);
        String bottles = lot(bottle, "5", "12", null);
        String customer = customer();
        var cart = new PosCommands.Cart(
                customer,
                List.of(
                        line(cap, "6"),
                        line(bottle, "2"),
                        new PosCommands.Line(null, "DELIVERY", null, bd("1"), bd("300.00"), null, null)),
                null,
                null,
                null);
        var drawerBefore = ledger.drawer(cashier, session);
        var advancesBefore = balance("CUSTOMER_ADVANCES");
        var booked = ok(cashier, PICKUPS, booking("RESERVATION", "40", "390", cart));
        String pickup = str(booked, "id");
        assertThat(booked)
                .containsEntry("payment_status", "DEPOSIT_PAID")
                .containsEntry("fulfilment_status", "HELD")
                .containsEntry("version", 0);
        assertThat(dec(booked.get("balance_due"))).isEqualByComparingTo("350");
        assertThat(reserved(caps)).isEqualByComparingTo("6");
        assertThat(reserved(bottles)).isEqualByComparingTo("2");

        var detail = get(cashier, PICKUPS + "/" + pickup + "?registerId=" + register);
        assertThat(list(detail, "lines"))
                .extracting(l -> l.get("line_id") + " " + l.get("kind") + " "
                        + dec(l.get("booked_amount")).stripTrailingZeros().toPlainString())
                .containsExactly("1 ITEM 30", "2 ITEM 60", "3 CHARGE 300");
        assertThat(list(detail, "collections")).isEmpty();

        // Two caps now: the deposit pays the whole sale and 30 of it stays with the booking.
        String quotePath = "/api/pos/registers/" + register + "/quote?pickupId=" + pickup;
        var quote = ok(cashier, quotePath + "&pickupLines=1:2", cart);
        assertThat(dec(quote.get("total_amount"))).isEqualByComparingTo("10");
        assertThat(dec(quote.get("pickup_advance"))).isEqualByComparingTo("10");
        assertThat(dec(quote.get("balance_due"))).isEqualByComparingTo("0");
        assertThat(dec(quote.get("pickup_advance_remaining"))).isEqualByComparingTo("30");
        assertThat(quote).containsEntry("pickup_final", false).containsEntry("pickup_version", 0);
        assertThat(list(quote, "pickup_remaining"))
                .extracting(r -> r.get("line_id") + "=" + r.get("remaining_quantity"))
                .containsExactly("1=4", "2=2", "3=1");
        command(cashier, quotePath + "&pickupLines=1:x", cart).andExpect(status().isBadRequest());
        command(cashier, quotePath + "&pickupLines=3:1", cart).andExpect(status().isConflict());
        command(cashier, quotePath + "&pickupLines=1:7", cart).andExpect(status().isConflict());
        command(cashier, quotePath + "&pickupLines=4:1", cart).andExpect(status().isConflict());

        var first = collect(pickup, cart, "10", List.of(), List.of(new PosCommands.PickupLine(1, bd("2"))), null);
        command(cashier, SALES, first).andExpect(status().isConflict());
        first = collect(pickup, cart, "10", List.of(), List.of(new PosCommands.PickupLine(1, bd("2"))), 0);
        String key = id();
        var receipt = json(command(cashier, SALES, first, key).andExpect(status().isOk()));
        var replay = json(command(cashier, SALES, first, key).andExpect(status().isOk()));
        assertThat(sale(replay).get("id")).isEqualTo(sale(receipt).get("id"));
        assertThat(sale(receipt).get("pickup_number")).isEqualTo(booked.get("number"));
        assertThat(list(receipt, "tenders").getFirst()).containsEntry("name", "Pickup advance");
        @SuppressWarnings("unchecked")
        var after = (Map<String, Object>) receipt.get("pickup");
        assertThat(after)
                .containsEntry("final", false)
                .containsEntry("order_status", "OPEN")
                .containsEntry("fulfilment_status", "PARTIALLY_COLLECTED")
                .containsEntry("version", 1);
        assertThat(reserved(caps)).isEqualByComparingTo("4");
        assertThat(onHand(caps)).isEqualByComparingTo("8");
        assertThat(reserved(bottles)).isEqualByComparingTo("2");
        command(cashier, SALES, first).andExpect(status().isConflict()); // stale version

        // One bottle: the last 30 of the deposit pays it.
        var second = collect(pickup, cart, "30", List.of(), List.of(new PosCommands.PickupLine(2, bd("1"))), 1);
        ok(cashier, SALES, second);
        var open = get(manager, PICKUPS + "/monitor/" + pickup);
        assertThat(open)
                .containsEntry("payment_status", "DEPOSIT_PAID")
                .containsEntry("fulfilment_status", "PARTIALLY_COLLECTED");
        assertThat(dec(open.get("advance_applied"))).isEqualByComparingTo("40");
        assertThat(dec(open.get("advance_remaining"))).isEqualByComparingTo("0");
        assertThat(dec(open.get("collected_total"))).isEqualByComparingTo("40");
        assertThat(dec(open.get("paid_total"))).isEqualByComparingTo("40");
        assertThat(dec(open.get("balance_due"))).isEqualByComparingTo("350");
        assertThat(list(open, "collections")).hasSize(2);

        // The rest, with the delivery charge, without a selection.
        var last = ok(cashier, quotePath, cart);
        assertThat(dec(last.get("total_amount"))).isEqualByComparingTo("350");
        assertThat(last).containsEntry("pickup_final", true);
        var done = ok(
                cashier,
                SALES,
                new PosCommands.Complete(session, cart, List.of(cash("400")), bd("350"), null, null, pickup));
        @SuppressWarnings("unchecked")
        var closed = (Map<String, Object>) done.get("pickup");
        assertThat(closed).containsEntry("final", true).containsEntry("order_status", "COMPLETED");
        assertThat(reserved(caps)).isEqualByComparingTo("0");
        assertThat(onHand(caps)).isEqualByComparingTo("4");
        assertThat(onHand(bottles)).isEqualByComparingTo("3");
        assertThat(pickupStatus(pickup)).isEqualTo("COLLECTED");

        var complete = get(manager, PICKUPS + "/monitor/" + pickup);
        assertThat(complete)
                .containsEntry("order_status", "COMPLETED")
                .containsEntry("fulfilment_status", "COLLECTED")
                .containsEntry("payment_status", "PAID")
                .containsEntry("sale_number", sale(done).get("number"));
        assertThat(dec(complete.get("balance_due"))).isEqualByComparingTo("0");
        assertThat(dec(complete.get("paid_total"))).isEqualByComparingTo("390");
        assertThat(list(complete, "collections"))
                .extracting(c -> c.get("final"))
                .containsExactly(false, false, true);
        assertThat(list(complete, "lines"))
                .extracting(l -> l.get("collected_quantity") + "/" + l.get("remaining_quantity"))
                .containsExactly("6/0", "2/0", "1/0");
        assertThat(ledger.drawer(cashier, session).subtract(drawerBefore)).isEqualByComparingTo("390");
        assertThat(balance("CUSTOMER_ADVANCES")).isEqualByComparingTo(advancesBefore);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='POS_PICKUP_PARTIALLY_COLLECTED'",
                        t.id()))
                .isEqualTo(2);
        trialBalanceBalances();
        reconciled();
    }

    @Test
    void lineDiscountsAreSharedWithoutDriftAndAFixedOrderDiscountKeepsTheBookingWhole() throws Exception {
        lot(cap, "10", "2", null);
        var discounted = new PosCommands.Line(cap, null, null, bd("4"), null, null, bd("2.00"));
        var cart = cart(customer(), discounted);
        String pickup = str(ok(cashier, PICKUPS, booking("RESERVATION", "0", "18", cart)), "id");
        ok(cashier, SALES, collect(pickup, cart, "4.50", List.of(cash("4.50")), List.of(pickLine(1, "1")), 0));
        var rest = ok(cashier, "/api/pos/registers/" + register + "/quote?pickupId=" + pickup, cart);
        assertThat(dec(rest.get("total_amount"))).isEqualByComparingTo("13.50");
        ok(cashier, SALES, collect(pickup, cart, "13.50", List.of(cash("13.50")), null, null));
        assertThat(pickupStatus(pickup)).isEqualTo("COLLECTED");

        var fixed = new PosCommands.Cart(customer(), List.of(line(cap, "4")), null, bd("2.00"), null);
        String whole = str(ok(cashier, PICKUPS, booking("RESERVATION", "0", "18", fixed)), "id");
        command(cashier, SALES, collect(whole, fixed, "4.50", List.of(cash("5")), List.of(pickLine(1, "1")), 0))
                .andExpect(status().isConflict());
        ok(cashier, SALES, collect(whole, fixed, "18", List.of(cash("18")), null, null));
    }

    @Test
    void cancellingTheRemainderKeepsTheCollectedPartAndCreditsTheDepositLeft() throws Exception {
        String caps = lot(cap, "10", "2", null);
        String customer = customer();
        var cart = cart(customer, line(cap, "4"));
        String pickup = str(ok(cashier, PICKUPS, booking("RESERVATION", "15", "20", cart)), "id");
        ok(cashier, SALES, collect(pickup, cart, "10", List.of(), List.of(pickLine(1, "2")), 0));
        assertThat(reserved(caps)).isEqualByComparingTo("2");

        String cancel = PICKUPS + "/" + pickup + "/cancel";
        command(cashier, cancel, new PosCommands.CancelPickup(session, "Customer changed plans", null, 0))
                .andExpect(status().isConflict());
        String approval = grant("CANCEL_PICKUP", pickup, bd("5"));
        var cancelled =
                ok(cashier, cancel, new PosCommands.CancelPickup(session, "Customer changed plans", approval, 1));
        assertThat(dec(cancelled.get("advance_available_as_credit"))).isEqualByComparingTo("5");
        assertThat(reserved(caps)).isEqualByComparingTo("0");
        assertThat(onHand(caps)).isEqualByComparingTo("8");

        var detail = get(manager, PICKUPS + "/monitor/" + pickup);
        assertThat(detail)
                .containsEntry("order_status", "CANCELLED")
                .containsEntry("fulfilment_status", "RELEASED")
                .containsEntry("payment_status", "CREDIT_AVAILABLE");
        assertThat(dec(detail.get("advance_remaining"))).isEqualByComparingTo("5");
        assertThat(dec(detail.get("balance_due"))).isZero();
        assertThat(list(detail, "lines").getFirst())
                .containsEntry("collected_quantity", 2)
                .containsEntry("released_quantity", 2)
                .containsEntry("remaining_quantity", 0);
        assertThat(list(detail, "collections")).hasSize(1);
        var quote = ok(cashier, "/api/pos/registers/" + register + "/quote", cart);
        assertThat(dec(quote.get("store_credit"))).isEqualByComparingTo("5");

        String receipt =
                str(row("SELECT advance_receipt_id FROM pos_pickup_orders WHERE id=?", pickup), "advance_receipt_id");
        ok(
                finance,
                "/api/receivables/refunds",
                new SettlementCommands.Refund(receipt, Store.today().toString(), bd("5"), "CASH", null, null, null));
        assertThat(get(manager, PICKUPS + "/monitor/" + pickup)).containsEntry("payment_status", "PAID");
        trialBalanceBalances();
    }

    @Test
    void expiryAfterAPartialCollectionReleasesOnlyTheRemainder() throws Exception {
        String caps = lot(cap, "10", "2", null);
        String day = Store.today().plusDays(1).toString();
        var cart = cart(customer(), line(cap, "5"));
        String pickup = str(
                ok(
                        cashier,
                        PICKUPS,
                        new PosCommands.BookPickup(
                                session,
                                "RESERVATION",
                                day + "T10:00",
                                "",
                                bd("0"),
                                bd("25"),
                                cart,
                                "WED-17",
                                null,
                                day + "T18:00")),
                "id");
        assertThat(get(manager, PICKUPS + "/monitor/" + pickup)).containsEntry("payment_status", "UNPAID");
        ok(cashier, SALES, collect(pickup, cart, "15", List.of(cash("20")), List.of(pickLine(1, "3")), 0));
        String past = Store.today().minusDays(1).toString();
        update(
                "UPDATE pos_pickup_orders SET pickup_at=?::timestamp,expires_at=?::timestamp WHERE id=?",
                past + "T10:00",
                past + "T18:00",
                pickup);
        TenantContext.run(cashier.tenant(), () -> pickups.expire(cashier.tenant(), pickup));
        TenantContext.run(cashier.tenant(), () -> pickups.expire(cashier.tenant(), pickup));
        assertThat(pickupStatus(pickup)).isEqualTo("EXPIRED");
        assertThat(reserved(caps)).isEqualByComparingTo("0");
        assertThat(onHand(caps)).isEqualByComparingTo("7");
        var detail = get(manager, PICKUPS + "/monitor/" + pickup);
        assertThat(detail)
                .containsEntry("order_status", "EXPIRED")
                .containsEntry("payment_status", "PAID")
                .containsEntry("customer_reference", "WED-17");
        assertThat(list(detail, "lines").getFirst()).containsEntry("released_quantity", 2);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='POS_PICKUP_EXPIRED'", t.id()))
                .isEqualTo(1);
    }

    @Test
    void cakesAreCollectedWholeAndPrepaidBookingsShowPaid() throws Exception {
        lot(bottle, "5", "12", null);
        var cart = cart(customer(), line(bottle, "1"));
        var cake = ok(cashier, PICKUPS, booking("CAKE", "0", "30", cart));
        assertThat(cake)
                .containsEntry("payment_status", "UNPAID")
                .containsEntry("fulfilment_status", "AWAITING_PRODUCTION");
        command(
                        cashier,
                        "/api/pos/registers/" + register + "/quote?pickupId=" + cake.get("id") + "&pickupLines=1:1",
                        cart)
                .andExpect(status().isConflict());
        command(cashier, SALES, collect(str(cake, "id"), cart, "30", List.of(cash("30")), List.of(pickLine(1, "1")), 0))
                .andExpect(status().isConflict());
        command(
                        cashier,
                        SALES,
                        new PosCommands.Complete(
                                session, cart, List.of(cash("30")), bd("30"), null, null, null, null, 0))
                .andExpect(status().isConflict());

        var prepaid = ok(cashier, PICKUPS, booking("CAKE", "30", "30", cart));
        assertThat(prepaid).containsEntry("payment_status", "PAID");
        assertThat(dec(prepaid.get("balance_due"))).isZero();
        var list = get(cashier, PICKUPS + "?registerId=" + register + "&kind=CAKE");
        assertThat(list(list, "items"))
                .extracting(i -> i.get("payment_status"))
                .containsExactlyInAnyOrder("UNPAID", "PAID");
    }

    @Test
    void calendarSummarisesTheDaysForManagersInTheirScope() throws Exception {
        lot(cap, "20", "2", null);
        lot(bottle, "5", "12", null);
        String day = Store.today().plusDays(1).toString();
        String next = Store.today().plusDays(2).toString();
        String customer = customer();
        ok(
                cashier,
                PICKUPS,
                new PosCommands.BookPickup(
                        session,
                        "CAKE",
                        next + "T11:00",
                        "Two tiers",
                        bd("10"),
                        bd("30"),
                        cart(customer, line(bottle, "1")),
                        null,
                        new PosCommands.CakeDetails(
                                "Wedding", day + "T08:00", "White", "Vanilla", "2 kg", "Nuts", null),
                        null));
        ok(
                cashier,
                PICKUPS,
                new PosCommands.BookPickup(
                        session,
                        "RESERVATION",
                        day + "T09:00",
                        "",
                        bd("5"),
                        bd("25"),
                        cart(customer, line(cap, "5")),
                        null,
                        null,
                        day + "T20:00"));
        ok(cashier, PICKUPS, booking("RESERVATION", "0", "10", cart(customer, line(cap, "2"))));

        String calendar =
                PICKUPS + "/calendar?from=" + day + "&to=" + Store.today().plusDays(4);
        query(cashier, calendar).andExpect(status().isForbidden());
        query(finance, calendar).andExpect(status().isForbidden());
        query(manager, PICKUPS + "/calendar?from=" + day + "&to=2026-1-1").andExpect(status().isBadRequest());
        query(
                        manager,
                        PICKUPS + "/calendar?from=" + day + "&to="
                                + Store.today().plusDays(200))
                .andExpect(status().isConflict());
        var days = list(get(manager, calendar), "days");
        assertThat(days).hasSize(3);
        var first = days.getFirst();
        assertThat(first)
                .containsEntry("date", day)
                .containsEntry("cakes", 0)
                .containsEntry("reservations", 2)
                .containsEntry("production", 1)
                .containsEntry("awaiting_production", 1)
                .containsEntry("expiring", 1);
        assertThat(dec(first.get("balance_due"))).isEqualByComparingTo("30");
        assertThat(days.get(1)).containsEntry("cakes", 1).containsEntry("production", 0);
        assertThat(dec(days.get(1).get("balance_due"))).isEqualByComparingTo("20");
        assertThat(list(get(manager, calendar + "&kind=CAKE"), "days").getFirst())
                .containsEntry("reservations", 0)
                .containsEntry("expiring", 0)
                .containsEntry("production", 1);

        String monitor = PICKUPS + "/monitor?status=ALL&from=" + next + "T00:00&to=" + next + "T23:59";
        var ranged = get(manager, monitor);
        assertThat(list(ranged, "items")).extracting(i -> i.get("kind")).containsExactly("CAKE");
        query(manager, PICKUPS + "/monitor?from=" + next + "T00:00").andExpect(status().isConflict());

        var outsider = createTenant("Other bakery");
        var stranger = createUser(outsider.id(), "SALES");
        assertThat(list(get(stranger, calendar), "days").getFirst()).containsEntry("reservations", 0);
    }

    private PosCommands.Complete collect(
            String pickup,
            PosCommands.Cart cart,
            String total,
            List<PosCommands.Tender> tenders,
            List<PosCommands.PickupLine> lines,
            Integer version) {
        return new PosCommands.Complete(session, cart, tenders, bd(total), null, null, pickup, lines, version);
    }

    private static PosCommands.PickupLine pickLine(int line, String quantity) {
        return new PosCommands.PickupLine(line, bd(quantity));
    }

    private PosCommands.BookPickup booking(String kind, String advance, String total, PosCommands.Cart cart) {
        String pickup = Store.today().plusDays(1) + "T14:00";
        return new PosCommands.BookPickup(session, kind, pickup, "Write Happy Birthday", bd(advance), bd(total), cart);
    }

    private String customer() {
        String customer = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Cake Customer','CUSTOMER')", customer, t.id());
        return customer;
    }

    private BigDecimal reserved(String lot) {
        return decimal("SELECT reserved FROM stock_balances WHERE tenant_id=? AND lot_id=?", t.id(), lot);
    }

    private String pickupStatus(String pickup) {
        return str(row("SELECT status FROM pos_pickup_orders WHERE tenant_id=? AND id=?", t.id(), pickup), "status");
    }

    private void reconciled() throws Exception {
        var report = get(finance, DAILY);
        assertThat(list(report, "sections").stream().flatMap(section -> list(section, "lines").stream()))
                .allSatisfy(l -> assertThat(l).containsEntry("flagged", false));
    }
}
