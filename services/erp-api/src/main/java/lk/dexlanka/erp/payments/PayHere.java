package lk.dexlanka.erp.payments;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * PayHere hosted checkout (MB-20c). Sandbox until the owner opens a merchant account. Credentials come from the
 * environment only ({@code PAYHERE_MERCHANT_ID}, {@code PAYHERE_MERCHANT_SECRET}, {@code PAYHERE_MODE} = {@code
 * sandbox} or {@code live}); they are never logged, returned or stored. The demo profile always runs in sandbox.
 *
 * <p>Implemented from PayHere's published integration scheme (<b>verify against the PayHere documentation before going
 * live</b>):
 *
 * <ul>
 *   <li>Checkout hash: {@code upper(md5(merchant_id + order_id + amount + currency + upper(md5(merchant_secret))))},
 *       the amount with two decimals and no thousands separator ({@link #checkoutHash}).
 *   <li>Notification signature {@code md5sig}: {@code upper(md5(merchant_id + order_id + payhere_amount +
 *       payhere_currency + status_code + upper(md5(merchant_secret))))} over the values as posted ({@link
 *       #notifySignature}).
 *   <li>{@code status_code}: 2 success, 0 pending, -1 cancelled, -2 failed, -3 charged back.
 * </ul>
 *
 * <p>MD5 is PayHere's choice, not ours: the secret never leaves the server and the signature is compared in constant
 * time.
 */
@Component
class PayHere implements PaymentProvider {
    static final String CODE = "PAYHERE";
    static final String SANDBOX_CHECKOUT = "https://sandbox.payhere.lk/pay/checkout";
    static final String LIVE_CHECKOUT = "https://www.payhere.lk/pay/checkout";
    static final String SIMULATED = "simulated";

    private volatile String merchantId;
    private volatile String secret;
    private volatile String mode;
    private final boolean demo;

    PayHere(
            @Value("${app.payments.payhere.merchant-id:}") String merchantId,
            @Value("${app.payments.payhere.merchant-secret:}") String secret,
            @Value("${app.payments.payhere.mode:sandbox}") String mode,
            @Value("${app.demo:false}") boolean demo) {
        this.demo = demo;
        configure(merchantId, secret, mode);
    }

    /**
     * Tests switch the credentials; production reads them once from the environment. The local demo without credentials
     * runs {@value #SIMULATED}: a per-process random secret signs simulated notifications, and no page ever posts to
     * PayHere.
     */
    void configure(String merchantId, String secret, String mode) {
        this.merchantId = merchantId == null ? "" : merchantId.strip();
        this.secret = secret == null ? "" : secret.strip();
        String m = mode == null ? "" : mode.strip().toLowerCase(Locale.ROOT);
        // Fail closed: an unknown mode is not configured; the demo never goes live.
        this.mode = demo && m.equals("live") ? "sandbox" : m;
        if (demo && (this.merchantId.isEmpty() || this.secret.isEmpty())) simulate();
    }

    /** The demo's simulated sandbox (also used by tests): fixed demo merchant, random secret, no checkout URL. */
    void simulate() {
        var random = new byte[32];
        new SecureRandom().nextBytes(random);
        this.merchantId = "DEMO-SANDBOX";
        this.secret = HexFormat.of().formatHex(random);
        this.mode = SIMULATED;
    }

    /** True in the demo's simulated sandbox: the public page offers "simulate payment" instead of PayHere. */
    boolean simulated() {
        return mode.equals(SIMULATED);
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public boolean configured() {
        return !merchantId.isEmpty()
                && !secret.isEmpty()
                && (mode.equals("sandbox") || mode.equals("live") || mode.equals(SIMULATED));
    }

    @Override
    public boolean sandbox() {
        return !mode.equals("live");
    }

    @Override
    public Map<String, Object> status() {
        var out = new LinkedHashMap<String, Object>();
        out.put("provider", CODE);
        out.put("name", "PayHere");
        out.put("configured", configured());
        out.put("mode", configured() ? mode : null);
        out.put("merchant", configured() ? mask(merchantId) : null);
        out.put("checkout_url", configured() ? action() : null);
        out.put("simulated", simulated());
        return out;
    }

    @Override
    public Checkout checkout(String orderId, BigDecimal amount, String currency, String items, Urls urls) {
        if (!configured()) throw new IllegalStateException("PayHere is not configured");
        var fields = new LinkedHashMap<String, String>();
        fields.put("merchant_id", merchantId);
        fields.put("return_url", urls.returnUrl());
        fields.put("cancel_url", urls.cancelUrl());
        fields.put("notify_url", urls.notifyUrl());
        fields.put("order_id", orderId);
        fields.put("items", items);
        fields.put("currency", currency);
        fields.put("amount", amount(amount));
        fields.put("hash", checkoutHash(merchantId, orderId, amount, currency, secret));
        return new Checkout(action(), fields);
    }

    @Override
    public Notification notification(Map<String, String> form) {
        if (!configured()) throw new InvalidNotification("PayHere is not configured");
        String merchant = field(form, "merchant_id");
        String orderId = field(form, "order_id");
        String paymentId = field(form, "payment_id");
        String amount = field(form, "payhere_amount");
        String currency = field(form, "payhere_currency");
        String status = field(form, "status_code");
        String signature = field(form, "md5sig");
        if (!merchant.equals(merchantId)) throw new InvalidNotification("Notification for another merchant");
        String expected = notifySignature(merchant, orderId, amount, currency, status, secret);
        if (!MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                signature.toUpperCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII)))
            throw new InvalidNotification("Notification signature does not match");
        if (!orderId.matches("^[A-Za-z0-9-]{1,64}$")) throw new InvalidNotification("Unexpected order id");
        if (!paymentId.matches("^[A-Za-z0-9_-]{1,64}$")) throw new InvalidNotification("Unexpected payment id");
        if (!currency.matches("^[A-Z]{3}$")) throw new InvalidNotification("Unexpected currency");
        if (!status.matches("^-?[0-9]{1,2}$")) throw new InvalidNotification("Unexpected status code");
        try {
            if (new BigDecimal(amount).signum() <= 0) throw new InvalidNotification("Unexpected amount");
        } catch (NumberFormatException e) {
            throw new InvalidNotification("Unexpected amount");
        }
        String method = form.getOrDefault("method", "");
        method = method == null ? "" : method.strip().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "");
        String message = form.getOrDefault("status_message", "");
        message = message == null ? "" : message.strip().replaceAll("[\\p{Cntrl}]", " ");
        if (message.length() > 120) message = message.substring(0, 120);
        return new Notification(
                orderId,
                paymentId,
                amount,
                currency,
                status,
                method.isEmpty() ? null : method.substring(0, Math.min(20, method.length())),
                message);
    }

    /**
     * Signs a notification as PayHere would, for the demo's simulated payment and the tests; only in the simulated
     * sandbox.
     */
    Map<String, String> sandboxNotification(
            String orderId, String paymentId, BigDecimal amount, String currency, String status, String method) {
        if (!configured() || !simulated()) throw new IllegalStateException("Only the demo sandbox can be simulated");
        var form = new LinkedHashMap<String, String>();
        form.put("merchant_id", merchantId);
        form.put("order_id", orderId);
        form.put("payment_id", paymentId);
        form.put("payhere_amount", amount(amount));
        form.put("payhere_currency", currency);
        form.put("status_code", status);
        form.put("method", method);
        form.put("status_message", "Sandbox simulation");
        form.put("md5sig", notifySignature(merchantId, orderId, amount(amount), currency, status, secret));
        return form;
    }

    private String action() {
        if (simulated()) return null;
        return sandbox() ? SANDBOX_CHECKOUT : LIVE_CHECKOUT;
    }

    static String checkoutHash(String merchantId, String orderId, BigDecimal amount, String currency, String secret) {
        return md5(merchantId + orderId + amount(amount) + currency + md5(secret));
    }

    static String notifySignature(
            String merchantId, String orderId, String amount, String currency, String status, String secret) {
        return md5(merchantId + orderId + amount + currency + status + md5(secret));
    }

    /** Two decimals, no grouping: {@code 1500.00}. */
    static String amount(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    static String md5(String text) {
        try {
            return HexFormat.of()
                    .withUpperCase()
                    .formatHex(MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String field(Map<String, String> form, String name) {
        String v = form.get(name);
        if (v == null || v.isBlank()) throw new InvalidNotification("Missing " + name);
        return v.strip();
    }

    private static String mask(String id) {
        return id.length() <= 4 ? "****" : "****" + id.substring(id.length() - 4);
    }

    @Override
    public String toString() {
        return "PayHere[" + (configured() ? mode : "not configured") + "]";
    }
}
