package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.receivables.SettlementCommands;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PosPickupTest extends PosTestSupport {
    private static final String PICKUPS = "/api/pos/pickups";

    @Autowired
    PosLedger ledger;

    @Autowired
    Store store;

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
