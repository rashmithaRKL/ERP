package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.banking.BankingCommands;
import lk.dexlanka.erp.payments.PaymentsCommands;
import lk.dexlanka.erp.payments.PaymentsDemo;
import lk.dexlanka.erp.payments.PaymentsFixture;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.util.LinkedMultiValueMap;

/**
 * V127 payments (Phase B4, MB-20c/MB-27d) through the HTTP commands, PayHere in its sandbox with made-up test credentials
 * and no call to PayHere: payment links for a cake order deposit and an invoice; the notify webhook (signature, unknown
 * order, duplicate and out-of-order delivery, amount mismatch); the ledger moving only on success; refunds and payouts;
 * LankaQR at the till following its bank transfer; card terminal settlement in the daily reconciliation; the register's
 * tender list; roles and another workspace.
 */
class PosPaymentsTest extends PosTestSupport {
    private static final String NOTIFY = "/api/public/payments/payhere/notify";
    private static final String CLEARING = "ONLINE_PAYMENT_CLEARING";
    private static final BankingCommands.Mapping SIGNED =
            new BankingCommands.Mapping(1, "yyyy-MM-dd", 0, 1, 2, "SIGNED", 3, null, null, null, ".");

    @Autowired
    PaymentsDemo payments;

    LocalDate today;

    @BeforeEach
    void payhere() {
        PaymentsFixture.sandbox(payments);
        today = Store.today();
    }

    @AfterEach
    void payhereOff() {
        PaymentsFixture.off(payments);
    }

    // ------------------------------------------------------------------ helpers

    void online() throws Exception {
        ok(
                admin,
                "/api/payments/settings",
                new PaymentsCommands.Settings(
                        false, null, null, null, null, null, null, null, false, true, bd("50"), 72));
    }

    String customer(String name) {
        String customer = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,?,'CUSTOMER')", customer, t.id(), name);
        return customer;
    }

    /** A cake order of ten bottles (Rs. 300) without an advance. */
    String cakeOrder(String customer) throws Exception {
        String day = today.plusDays(2).toString();
        var booking = new PosCommands.BookPickup(
                session,
                "CAKE",
                day + "T14:00",
                "Anniversary cake",
                bd("0"),
                bd("300"),
                cart(customer, line(bottle, "10")),
                "ANNIV",
                new PosCommands.CakeDetails("Anniversary", day + "T09:00", "White", "Vanilla", "2 kg", null, null),
                null);
        return str(ok(cashier, "/api/pos/pickups", booking), "id");
    }

    ResultActions notify(Map<String, String> form) throws Exception {
        var params = new LinkedMultiValueMap<String, String>();
        form.forEach(params::add);
        return mvc.perform(MockMvcRequestBuilders.post(NOTIFY)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .params(params));
    }

    Map<String, Object> notified(Map<String, String> form) throws Exception {
        return json(notify(form).andExpect(status().isOk()));
    }

    /** The signed-out page, each request from its own address (the per-address limit is shared by every test). */
    ResultActions page(String token) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.post("/api/public/payments/view")
                .with(csrf())
                .with(request -> {
                    request.setRemoteAddr(
                            "10.127." + (int) (Math.random() * 250) + "." + (1 + (int) (Math.random() * 250)));
                    return request;
                })
                .contentType(MediaType.APPLICATION_JSON)
                .content(toJson(Map.of("token", token))));
    }

    static String token(Map<String, Object> link) {
        String url = str(link, "link");
        return url.substring(url.indexOf('#') + 1);
    }

    Map<String, Object> intent(String id) {
        return row("SELECT * FROM payment_intents WHERE tenant_id=? AND id=?", t.id(), id);
    }

    List<String> outcomes(String id) {
        return rows(
                        "SELECT outcome||' '||COALESCE(to_status,'-') AS o FROM payment_intent_events WHERE tenant_id=? AND intent_id=? ORDER BY created_at,id",
                        t.id(),
                        id)
                .stream()
                .map(r -> str(r, "o"))
                .toList();
    }

    String bankAccount() throws Exception {
        String gl = str(row("SELECT id FROM gl_accounts WHERE tenant_id=? AND code='BANK'", t.id()), "id");
        return str(
                ok(
                        finance,
                        "/api/banking/accounts",
                        new BankingCommands.Account(
                                gl,
                                "Lanka Test Bank",
                                "1234 5678 9012",
                                today.minusDays(30).toString(),
                                bd("0"))),
                "id");
    }

    // ------------------------------------------------------------------ PayHere: a cake order deposit

    @Test
    void aDepositLinkIsPaidThroughTheSignedNotifyPathAndOnlySuccessMovesTheLedger() throws Exception {
        lot(bottle, "50", "10", null);
        String customer = customer("Nethmi Perera");
        String pickup = cakeOrder(customer);
        // Links are off until Administration turns them on.
        post(cashier, "/api/payments/deposit-links", new PaymentsCommands.DepositLink(pickup, null))
                .andExpect(status().isConflict());
        online();
        post(cashier, "/api/payments/deposit-links", new PaymentsCommands.DepositLink(pickup, bd("301")))
                .andExpect(status().isConflict());

        var link = ok(cashier, "/api/payments/deposit-links", new PaymentsCommands.DepositLink(pickup, null));
        String id = str(link, "id");
        String token = token(link);
        assertThat(link).containsEntry("status", "CREATED").containsEntry("sandbox", true);
        assertThat(dec(link.get("amount"))).isEqualByComparingTo("150.00");
        assertThat(token).matches("^[A-Za-z0-9_-]{43}$");
        // A second link for the same order is refused while one is open.
        post(manager, "/api/payments/deposit-links", new PaymentsCommands.DepositLink(pickup, null))
                .andExpect(status().isConflict());
        // Only the token's hash is stored: not in the intent, the idempotency record, the audit trail or the outbox.
        assertThat(intent(id)).containsEntry("token_hash", Store.sha256(token)).containsEntry("status", "CREATED");
        assertThat(count(
                        "SELECT count(*) FROM idempotency_keys WHERE tenant_id=? AND response::text LIKE ?",
                        t.id(),
                        "%" + token + "%"))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND detail LIKE ?",
                        t.id(),
                        "%" + token + "%"))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM outbox_events WHERE tenant_id=? AND event_type='PAYMENT_LINK_ISSUED'",
                        t.id()))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT count(*) FROM outbox_events WHERE tenant_id=? AND payload::text LIKE ?",
                        t.id(),
                        "%" + token + "%"))
                .isZero();
        assertThat(balance(CLEARING)).isZero();

        // The customer's page, signed out: minimal information and the checkout form with PayHere's hash.
        var view = json(page(token).andExpect(status().isOk()));
        assertThat(view)
                .containsEntry("business", "POS fixture")
                .containsEntry("status", "CREATED")
                .containsEntry("payable", true)
                .containsEntry("currency", "LKR")
                .containsEntry("checkout_url", "https://sandbox.payhere.lk/pay/checkout");
        assertThat(toJson(view))
                .doesNotContain("Nethmi")
                .doesNotContain(customer)
                .doesNotContain(PaymentsFixture.SECRET);
        @SuppressWarnings("unchecked")
        var fields = (Map<String, Object>) view.get("fields");
        assertThat(fields)
                .containsEntry("order_id", id)
                .containsEntry("amount", "150.00")
                .containsEntry("hash", PaymentsFixture.checkoutHash(id, bd("150"), "LKR"));
        page("x".repeat(43)).andExpect(status().isNotFound());
        page("bad token").andExpect(status().isBadRequest());

        // Refused before the database: a wrong signature (400) and an order nobody issued (404).
        var tampered = PaymentsFixture.notification(id, "320027150501", "150.00", "LKR", "2");
        tampered.put("payhere_amount", "1.00");
        notify(tampered).andExpect(status().isBadRequest());
        notify(PaymentsFixture.notification("not-an-order", "320027150501", "150.00", "LKR", "2"))
                .andExpect(status().isNotFound());
        assertThat(outcomes(id)).containsExactly("CHANGED CREATED");

        // Pending at PayHere: no posting yet.
        assertThat(notified(PaymentsFixture.notification(id, "320027150501", "150.00", "LKR", "0")))
                .containsEntry("outcome", "CHANGED")
                .containsEntry("status", "PENDING");
        assertThat(balance(CLEARING)).isZero();
        assertThat(count("SELECT count(*) FROM customer_receipts WHERE tenant_id=?", t.id()))
                .isZero();

        // Success: the receipt into the clearing account becomes the order's advance.
        var success = PaymentsFixture.notification(id, "320027150501", "150.00", "LKR", "2");
        assertThat(notified(success)).containsEntry("outcome", "CHANGED").containsEntry("status", "SUCCEEDED");
        var paid = intent(id);
        assertThat(paid)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("provider_payment_id", "320027150501")
                .containsEntry("provider_method", "VISA");
        assertThat(balance(CLEARING)).isEqualByComparingTo("150.00");
        assertThat(balance("CUSTOMER_ADVANCES")).isEqualByComparingTo("-150.00");
        var order = row(
                "SELECT advance_amount,advance_receipt_id FROM pos_pickup_orders WHERE tenant_id=? AND id=?",
                t.id(),
                pickup);
        assertThat(dec(order.get("advance_amount"))).isEqualByComparingTo("150.00");
        assertThat(order).containsEntry("advance_receipt_id", paid.get("receipt_id"));
        assertThat(row(
                        "SELECT method,settlement_account,customer_id FROM customer_receipts WHERE tenant_id=? AND id=?",
                        t.id(),
                        paid.get("receipt_id")))
                .containsEntry("method", "CARD")
                .containsEntry("settlement_account", CLEARING)
                .containsEntry("customer_id", customer);
        // Card data PayHere posts (holder name, masked number) is never kept.
        assertThat(count(
                        "SELECT count(*) FROM payment_intent_events WHERE tenant_id=? AND detail LIKE '%1292%'",
                        t.id()))
                .isZero();
        assertThat(toJson(rows("SELECT * FROM payment_intents WHERE tenant_id=?", t.id())))
                .doesNotContain("K Perera");

        // A duplicate delivery changes nothing; a late failure or pending report is ignored.
        assertThat(notified(success)).containsEntry("outcome", "DUPLICATE");
        assertThat(notified(PaymentsFixture.notification(id, "320027150501", "150.00", "LKR", "-2")))
                .containsEntry("outcome", "IGNORED")
                .containsEntry("status", "SUCCEEDED");
        // An amount other than the payment's is rejected and flagged, never posted.
        assertThat(notified(PaymentsFixture.notification(id, "320027150599", "15.00", "LKR", "2")))
                .containsEntry("outcome", "REJECTED");
        assertThat(intent(id)).containsEntry("status", "SUCCEEDED").containsEntry("attention", "AMOUNT_MISMATCH");
        assertThat(count("SELECT count(*) FROM customer_receipts WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(balance(CLEARING)).isEqualByComparingTo("150.00");
        assertThat(outcomes(id))
                .containsExactly("CHANGED CREATED", "CHANGED PENDING", "CHANGED SUCCEEDED", "IGNORED -", "REJECTED -");

        var detail = get(finance, "/api/payments/intents/" + id);
        assertThat(detail).containsEntry("status", "SUCCEEDED").doesNotContainKey("token_hash");
        assertThat(detail.get("link")).isNull();
        assertThat(list(detail, "events")).hasSize(5);
        assertThat(json(page(token).andExpect(status().isOk())))
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("payable", false)
                .doesNotContainKey("fields");
        assertThat(list(get(manager, "/api/payments/intents?status=SUCCEEDED&purpose=DEPOSIT"), "items"))
                .extracting(r -> r.get("id"))
                .containsExactly(id);
        trialBalanceBalances();
    }

    @Test
    void theIntentStateMachineIsEnforcedByTheDatabase() throws Exception {
        lot(bottle, "50", "10", null);
        online();
        String pickup = cakeOrder(customer("Kasun Fernando"));
        String id =
                str(ok(cashier, "/api/payments/deposit-links", new PaymentsCommands.DepositLink(pickup, null)), "id");
        assertThatThrownBy(() -> update("UPDATE payment_intents SET amount=1 WHERE tenant_id=? AND id=?", t.id(), id))
                .hasMessageContaining("keeps its amount");
        assertThatThrownBy(() -> update(
                        "UPDATE payment_intents SET status='REFUNDED',refunded_at=now() WHERE tenant_id=? AND id=?",
                        t.id(),
                        id))
                .hasMessageContaining("cannot go from created to refunded");
        // Succeeded only with its receipt and entry (MB-27d: the ledger moves on success only).
        assertThatThrownBy(() -> update(
                        "UPDATE payment_intents SET status='SUCCEEDED',succeeded_at=now() WHERE tenant_id=? AND id=?",
                        t.id(),
                        id))
                .hasMessageContaining("check constraint");
        assertThatThrownBy(() -> update("DELETE FROM payment_intents WHERE tenant_id=? AND id=?", t.id(), id))
                .hasMessageContaining("permanent record");
        assertThatThrownBy(() -> update(
                        "UPDATE payment_intent_events SET detail='x' WHERE tenant_id=? AND intent_id=?", t.id(), id))
                .isInstanceOf(Exception.class);

        // Cancelling closes the link; a late success is still recorded (the money was taken).
        ok(cashier, "/api/payments/intents/" + id + "/cancel", new PaymentsCommands.CancelLink("Customer pays cash"));
        assertThat(intent(id)).containsEntry("status", "EXPIRED");
        assertThat(notified(PaymentsFixture.notification(id, "320000000001", "150.00", "LKR", "2")))
                .containsEntry("status", "SUCCEEDED");
        // A renewed link retires the old token.
        String other = cakeOrder(customer("Ruwan Wickramasinghe"));
        var first = ok(cashier, "/api/payments/deposit-links", new PaymentsCommands.DepositLink(other, bd("100")));
        var renewed = ok(cashier, "/api/payments/intents/" + first.get("id") + "/renew", null);
        assertThat(token(renewed)).isNotEqualTo(token(first));
        page(token(first)).andExpect(status().isNotFound());
        page(token(renewed)).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ PayHere: an invoice, its refund and the payout

    @Test
    void anInvoicePaidByLinkIsRefundedRecordOnlyAndAPayoutMovesClearingToTheBank() throws Exception {
        lot(bottle, "50", "10", null);
        online();
        String bank = bankAccount();
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type,credit_limit) VALUES(?,?,'Lagoon View Guest House','CUSTOMER',1000)",
                customer,
                t.id());
        var sold = sale(sell(cart(customer, line(bottle, "5")), total -> List.of(method("ON_ACCOUNT", total))));
        var invoice = row(
                "SELECT id,number,open_amount FROM customer_invoices WHERE tenant_id=? AND id=?",
                t.id(),
                sold.get("invoice_id"));
        assertThat(dec(invoice.get("open_amount"))).isEqualByComparingTo("150.00");
        BigDecimal receivable = balance("ACCOUNTS_RECEIVABLE");

        post(cashier, "/api/payments/invoice-links", new PaymentsCommands.InvoiceLink(str(invoice, "id"), null))
                .andExpect(status().isForbidden());
        var link =
                ok(finance, "/api/payments/invoice-links", new PaymentsCommands.InvoiceLink(str(invoice, "id"), null));
        String id = str(link, "id");
        notified(PaymentsFixture.notification(id, "320027150777", "150.00", "LKR", "2"));
        assertThat(row(
                        "SELECT status,open_amount FROM customer_invoices WHERE tenant_id=? AND id=?",
                        t.id(),
                        invoice.get("id")))
                .containsEntry("status", "PAID");
        assertThat(balance(CLEARING)).isEqualByComparingTo("150.00");
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo(receivable.subtract(bd("150")));

        // Refund: recorded after it was made in the PayHere portal; Finance only; the receipt is reversed.
        var refund = new PaymentsCommands.Refund("RF-20261225-01", "Customer cancelled the booking");
        post(manager, "/api/payments/intents/" + id + "/refund", refund).andExpect(status().isForbidden());
        ok(finance, "/api/payments/intents/" + id + "/refund", refund);
        assertThat(intent(id)).containsEntry("status", "REFUNDED").containsEntry("refund_reference", "RF-20261225-01");
        assertThat(row("SELECT status FROM customer_invoices WHERE tenant_id=? AND id=?", t.id(), invoice.get("id")))
                .containsEntry("status", "POSTED");
        assertThat(balance(CLEARING)).isZero();
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo(receivable);
        // A refunded payment is final: no second refund, no payout, and later reports are ignored.
        post(finance, "/api/payments/intents/" + id + "/refund", refund).andExpect(status().isConflict());
        assertThat(notified(PaymentsFixture.notification(id, "320027150777", "150.00", "LKR", "0")))
                .containsEntry("outcome", "IGNORED");

        // A deposit paid online and paid out: Dr bank (net), Dr fees / Cr clearing (gross).
        String pickup = cakeOrder(customer("Ayesha Jayasinghe"));
        String deposit =
                str(ok(cashier, "/api/payments/deposit-links", new PaymentsCommands.DepositLink(pickup, null)), "id");
        var payout = new PaymentsCommands.Payout(List.of(deposit), today.toString(), bank, bd("145.50"), "PH-PAYOUT-1");
        post(finance, "/api/payments/payouts", payout).andExpect(status().isConflict());
        notified(PaymentsFixture.notification(deposit, "320027150888", "150.00", "LKR", "2"));
        post(
                        finance,
                        "/api/payments/payouts",
                        new PaymentsCommands.Payout(List.of(id), today.toString(), bank, bd("1"), "PH-X"))
                .andExpect(status().isConflict());
        var paidOut = ok(finance, "/api/payments/payouts", payout);
        assertThat(dec(paidOut.get("fees"))).isEqualByComparingTo("4.50");
        assertThat(balance(CLEARING)).isZero();
        assertThat(balance("PAYMENT_PROVIDER_FEES")).isEqualByComparingTo("4.50");
        assertThat(intent(deposit)).containsEntry("payout_id", paidOut.get("id"));
        post(finance, "/api/payments/payouts", payout).andExpect(status().isConflict());
        assertThat(list(get(finance, "/api/payments/payouts"), "items")).hasSize(1);
        trialBalanceBalances();
    }

    // ------------------------------------------------------------------ LankaQR at the till

    String credit(String bank, String description, BigDecimal amount) throws Exception {
        var rows = new ArrayList<List<String>>();
        rows.add(List.of("Date", "Description", "Reference", "Amount"));
        rows.add(List.of(
                today.toString(),
                description,
                "",
                amount.setScale(2, RoundingMode.HALF_UP).toPlainString()));
        ok(
                finance,
                "/api/banking/accounts/" + bank + "/imports",
                new BankingCommands.Import("statement.csv", SIGNED, rows, null, null, false));
        return str(
                row(
                        "SELECT id FROM bank_statement_lines WHERE tenant_id=? AND bank_account_id=? AND description=?",
                        t.id(),
                        bank,
                        description),
                "id");
    }

    @Test
    void aLankaQrPaymentWaitsForVerificationAgainstTheBankStatement() throws Exception {
        lot(bottle, "50", "10", null);
        String bank = bankAccount();
        String qr = methods.get("BANK_QR");
        var lankaqr = new PaymentsCommands.Settings(
                true,
                qr,
                "26",
                "LK.LANKAQR.TEST",
                "MID0001234",
                "POS Fixture Shop",
                "Colombo",
                "5462",
                false,
                false,
                bd("50"),
                72);
        // LankaQR needs a bank method whose transfers are verified.
        post(admin, "/api/payments/settings", lankaqr).andExpect(status().isConflict());
        ok(
                finance,
                "/api/banking/pos-transfer-settings/" + qr,
                new PosTransferCommands.Settings(true, bank, null, "Scan and pay", bd("0"), 3, 7, null));
        post(finance, "/api/payments/settings", lankaqr).andExpect(status().isForbidden());
        ok(admin, "/api/payments/settings", lankaqr);

        var config = get(cashier, "/api/pos/lankaqr?sessionId=" + session);
        assertThat(config)
                .containsEntry("enabled", true)
                .containsEntry("method_id", qr)
                .containsEntry("online_links", false);
        String reference = str(
                list(get(cashier, "/api/pos/bank-transfer-methods?sessionId=" + session), "items")
                        .getFirst(),
                "suggested_reference");
        var code = get(cashier, "/api/pos/lankaqr?sessionId=" + session + "&amount=60.00&reference=" + reference);
        String payload = str(code, "payload");
        assertThat(PaymentsFixture.validQr(payload)).isTrue();
        assertThat(payload)
                .startsWith("000201010212")
                .contains("5303144")
                .contains("540560.00")
                .contains("5802LK")
                .contains(reference);
        query(createUser(t.id(), "PLANNER"), "/api/pos/lankaqr").andExpect(status().isForbidden());

        var receipt = sell(
                cart(null, line(bottle, "2")),
                total -> List.of(new PosCommands.Tender(qr, total, reference, null, null)));
        var transfer = row(
                "SELECT * FROM pos_bank_transfers WHERE tenant_id=? AND sale_id=?",
                t.id(),
                sale(receipt).get("id"));
        var pending =
                row("SELECT * FROM payment_intents WHERE tenant_id=? AND transfer_id=?", t.id(), transfer.get("id"));
        assertThat(pending)
                .containsEntry("provider", "LANKAQR")
                .containsEntry("purpose", "POS_SALE")
                .containsEntry("status", "PENDING")
                .containsEntry("reference", reference)
                .containsEntry("token_hash", null);
        String line = credit(bank, "LANKAQR " + reference, dec(transfer.get("amount")));
        ok(
                finance,
                "/api/banking/pos-transfers/" + transfer.get("id") + "/verify",
                new PosTransferCommands.Verify(line, null));
        assertThat(intent(str(pending, "id"))).containsEntry("status", "SUCCEEDED");
        assertThat(outcomes(str(pending, "id"))).containsExactly("CHANGED PENDING", "CHANGED SUCCEEDED");

        // A second one the bank never shows is rejected: the intent fails.
        String next = str(
                list(get(cashier, "/api/pos/bank-transfer-methods?sessionId=" + session), "items")
                        .getFirst(),
                "suggested_reference");
        var second = sell(
                cart(null, line(bottle, "1")), total -> List.of(new PosCommands.Tender(qr, total, next, null, null)));
        var rejected = row(
                "SELECT id FROM pos_bank_transfers WHERE tenant_id=? AND sale_id=?",
                t.id(),
                sale(second).get("id"));
        ok(
                finance,
                "/api/banking/pos-transfers/" + rejected.get("id") + "/reject",
                new PosTransferCommands.Reject("No credit on the statement"));
        assertThat(row(
                        "SELECT status FROM payment_intents WHERE tenant_id=? AND transfer_id=?",
                        t.id(),
                        rejected.get("id")))
                .containsEntry("status", "FAILED");
        assertThat(list(get(finance, "/api/payments/intents?provider=LANKAQR"), "items"))
                .hasSize(2);
    }

    // ------------------------------------------------------------------ card terminal settlement

    @Test
    void aCardBatchIsMatchedAgainstTheTillAndADifferenceIsFlaggedInTheDailyReconciliation() throws Exception {
        lot(bottle, "50", "10", null);
        var receipt = sell(
                cart(null, line(bottle, "2")),
                total -> List.of(
                        new PosCommands.Tender(methods.get("CARD"), total, "TID 1", "4242", "AB12", "VISA", "TID1")));
        assertThat(row(
                        "SELECT card_brand,terminal_id,card_last4 FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=?",
                        t.id(),
                        sale(receipt).get("id")))
                .containsEntry("card_brand", "VISA")
                .containsEntry("terminal_id", "TID1")
                .containsEntry("card_last4", "4242");
        // A cash tender never carries card fields.
        var cash = sell(
                cart(null, line(bottle, "1")),
                total -> List.of(
                        new PosCommands.Tender(methods.get("CASH"), bd("100"), null, null, null, "VISA", "TID1")));
        assertThat(row(
                        "SELECT card_brand,terminal_id FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=?",
                        t.id(),
                        sale(cash).get("id")))
                .containsEntry("card_brand", null)
                .containsEntry("terminal_id", null);

        String day = today.toString();
        var preview = get(manager, "/api/pos/card-settlements/preview?registerId=" + register + "&businessDate=" + day);
        assertThat(dec(preview.get("till_total"))).isEqualByComparingTo("60.00");
        assertThat(preview).containsEntry("till_count", 1);
        assertThat(preview.get("terminals")).isEqualTo(List.of("TID1"));
        // V130: a day that is not a date is the caller's mistake (it used to be a 500).
        mvc.perform(MockMvcRequestBuilders.get(
                                "/api/pos/card-settlements/preview?registerId=" + register + "&businessDate=today")
                        .with(as(manager)))
                .andExpect(status().isBadRequest());

        var batch = new PaymentsCommands.CardSettlement(register, day, "TID1", "000123", bd("60.00"), 1, null);
        post(cashier, "/api/pos/card-settlements", batch).andExpect(status().isForbidden());
        assertThat(ok(manager, "/api/pos/card-settlements", batch)).containsEntry("status", "MATCHED");
        var flagged = daily().stream()
                .filter(l -> "POS_CARD_SETTLEMENT".equals(l.get("code")))
                .toList();
        assertThat(flagged).singleElement().satisfies(l -> assertThat(l).containsEntry("flagged", false));

        // A recount with a difference needs a note, supersedes the first and is flagged.
        var short5 = new PaymentsCommands.CardSettlement(register, day, "TID1", "000124", bd("55.00"), 1, null);
        post(manager, "/api/pos/card-settlements", short5).andExpect(status().isConflict());
        var noted = new PaymentsCommands.CardSettlement(
                register, day, "TID1", "000124", bd("55.00"), 1, "Terminal shows a Rs. 5 reversal");
        assertThat(ok(finance, "/api/pos/card-settlements", noted)).containsEntry("status", "DIFFERENCE");
        assertThat(rows("SELECT status FROM pos_card_settlements WHERE tenant_id=? ORDER BY recorded_at", t.id()))
                .extracting(r -> r.get("status"))
                .containsExactly("SUPERSEDED", "DIFFERENCE");
        assertThat(daily().stream()
                        .filter(l -> "POS_CARD_SETTLEMENT".equals(l.get("code")))
                        .toList())
                .singleElement()
                .satisfies(l -> assertThat(l).containsEntry("flagged", true));
        assertThat(list(get(finance, "/api/pos/card-settlements"), "items")).hasSize(2);
        assertThatThrownBy(() -> update("DELETE FROM pos_card_settlements WHERE tenant_id=?", t.id()))
                .hasMessageContaining("permanent record");
    }

    List<Map<String, Object>> daily() throws Exception {
        return list(get(finance, "/api/accounting/reconciliation/daily"), "sections").stream()
                .flatMap(section -> list(section, "lines").stream())
                .toList();
    }

    // ------------------------------------------------------------------ register tenders, roles, another workspace

    @Test
    void aRegisterTakesOnlyItsTenderListAndOnlyAdministrationSetsIt() throws Exception {
        lot(bottle, "50", "10", null);
        String path = "/api/payments/registers/" + register + "/methods";
        post(manager, path, new PaymentsCommands.RegisterMethods(List.of(methods.get("CASH"))))
                .andExpect(status().isForbidden());
        post(admin, path, new PaymentsCommands.RegisterMethods(List.of(methods.get("CARD"))))
                .andExpect(status().isConflict());
        ok(admin, path, new PaymentsCommands.RegisterMethods(List.of(methods.get("CASH"), methods.get("BANK_QR"))));
        assertThat(list(get(cashier, "/api/pos/till?registerId=" + register), "methods"))
                .extracting(m -> m.get("code"))
                .containsExactlyInAnyOrder("CASH", "BANK_QR");
        BigDecimal total = quote(cashier, cart(null, line(bottle, "1")));
        post(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(
                                session, cart(null, line(bottle, "1")), List.of(card(total)), total, null, null))
                .andExpect(status().isConflict());
        ok(admin, path, new PaymentsCommands.RegisterMethods(List.of()));
        sell(cart(null, line(bottle, "1")), t2 -> List.of(card(t2)));
        var settings = get(finance, "/api/payments/settings");
        assertThat(list(settings, "providers"))
                .singleElement()
                .satisfies(p -> assertThat(p)
                        .containsEntry("configured", true)
                        .containsEntry("mode", "sandbox")
                        .containsEntry("merchant", "****1149"));
        assertThat(toJson(settings)).doesNotContain(PaymentsFixture.SECRET);
        query(manager, "/api/payments/settings").andExpect(status().isForbidden());
        query(cashier, "/api/payments/intents").andExpect(status().isForbidden());
    }

    @Test
    void anotherWorkspaceSeesNoPaymentAndThePublicPageServesOnlyItsOwnLink() throws Exception {
        lot(bottle, "50", "10", null);
        online();
        String pickup = cakeOrder(customer("Dilini"));
        var link = ok(cashier, "/api/payments/deposit-links", new PaymentsCommands.DepositLink(pickup, null));
        String id = str(link, "id");

        var other = createTenant("Other bakery");
        Actor otherFinance = createUser(other.id(), "FINANCE");
        query(otherFinance, "/api/payments/intents/" + id).andExpect(status().isNotFound());
        assertThat(list(get(otherFinance, "/api/payments/intents"), "items")).isEmpty();
        post(otherFinance, "/api/payments/intents/" + id + "/refund", new PaymentsCommands.Refund("RF-1", "Not mine"))
                .andExpect(status().isNotFound());
        // Signed in elsewhere or not at all, the page shows this workspace's link and nothing else.
        var view = json(mvc.perform(MockMvcRequestBuilders.post("/api/public/payments/view")
                        .with(csrf())
                        .with(as(otherFinance))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("token", token(link)))))
                .andExpect(status().isOk()));
        assertThat(view).containsEntry("business", "POS fixture").containsEntry("order_id", id);
        // The demo's simulation is not available outside the simulated sandbox.
        mvc.perform(MockMvcRequestBuilders.post("/api/public/payments/simulate")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("token", token(link), "outcome", "SUCCESS"))))
                .andExpect(status().isNotFound());
        assertThat(intent(id)).containsEntry("status", "CREATED");
    }
}
