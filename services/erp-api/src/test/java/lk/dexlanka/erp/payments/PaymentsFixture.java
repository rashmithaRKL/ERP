package lk.dexlanka.erp.payments;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V127 test access to the PayHere adapter (package-private): sandbox credentials made up for the tests (no PayHere
 * account), notifications signed with them, and the checkout hash. Tests that switch the adapter on switch it off again.
 */
public final class PaymentsFixture {
    public static final String MERCHANT = "1211149";
    public static final String SECRET = "TEST-SECRET-not-a-real-merchant";

    private PaymentsFixture() {}

    public static void sandbox(PaymentsDemo demo) {
        demo.payhere().configure(MERCHANT, SECRET, "sandbox");
    }

    public static void off(PaymentsDemo demo) {
        demo.payhere().configure("", "", "sandbox");
    }

    public static void simulated(PaymentsDemo demo) {
        demo.payhere().simulate();
    }

    /** A notification as PayHere would post it, signed with the test secret. */
    public static Map<String, String> notification(
            String orderId, String paymentId, String amount, String currency, String status) {
        var form = new LinkedHashMap<String, String>();
        form.put("merchant_id", MERCHANT);
        form.put("order_id", orderId);
        form.put("payment_id", paymentId);
        form.put("payhere_amount", amount);
        form.put("payhere_currency", currency);
        form.put("status_code", status);
        form.put("method", "VISA");
        form.put("status_message", "Successfully completed the payment.");
        form.put("card_holder_name", "K Perera");
        form.put("card_no", "************1292");
        form.put("md5sig", PayHere.notifySignature(MERCHANT, orderId, amount, currency, status, SECRET));
        return form;
    }

    /** True when an EMVCo payload ends with the CRC of everything before it. */
    public static boolean validQr(String payload) {
        return LankaQr.valid(payload);
    }

    public static String checkoutHash(String orderId, BigDecimal amount, String currency) {
        return PayHere.checkoutHash(MERCHANT, orderId, amount, currency, SECRET);
    }
}
