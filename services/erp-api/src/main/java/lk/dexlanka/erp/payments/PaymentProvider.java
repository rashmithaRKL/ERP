package lk.dexlanka.erp.payments;

import java.math.BigDecimal;
import java.util.Map;

/**
 * MB-20c: a hosted online-payment provider. The browser is sent to the provider's own checkout page (so card data never
 * touches this system) and the provider confirms the outcome to a server-to-server notification URL. PayHere is the
 * first implementation ({@link PayHere}); a WebXPay or bank IPG adapter implements the same four methods.
 */
public interface PaymentProvider {
    /** The provider code stored on intents ({@code PAYHERE}). */
    String code();

    /** True when the merchant id and secret are set and the mode is known. */
    boolean configured();

    /** True for the provider's sandbox (test) environment. */
    boolean sandbox();

    /** What Settings → Payments shows: configured or not, mode, a masked merchant id. Never a secret. */
    Map<String, Object> status();

    /** The form the payer's browser posts to the provider's hosted checkout. */
    Checkout checkout(String orderId, BigDecimal amount, String currency, String items, Urls urls);

    /**
     * Checks a notification's signature against the merchant secret and parses it. Throws {@link
     * InvalidNotification} for a missing field, a foreign merchant or a signature that does not match.
     */
    Notification notification(Map<String, String> form);

    record Urls(String returnUrl, String cancelUrl, String notifyUrl) {}

    record Checkout(String action, Map<String, String> fields) {}

    /**
     * A verified notification: what the provider says happened to {@code orderId}. {@code status} is the provider's
     * own status code; {@code method} its payment-method label (VISA, MASTER, EZCASH …), never a card number.
     */
    record Notification(
            String orderId,
            String paymentId,
            String amount,
            String currency,
            String status,
            String method,
            String message) {
        BigDecimal amountValue() {
            return new BigDecimal(amount);
        }
    }

    /** A notification that must not be processed (no state change, nothing recorded). */
    final class InvalidNotification extends RuntimeException {
        InvalidNotification(String message) {
            super(message);
        }
    }
}
