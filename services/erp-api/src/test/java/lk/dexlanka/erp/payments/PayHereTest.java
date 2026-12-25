package lk.dexlanka.erp.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.util.DigestUtils;

/**
 * V127 PayHere adapter. PayHere publishes the hash formulas but no official test vector, so the hashes are checked
 * against the RFC 1321 MD5 vectors and an independent computation of the documented formula (Spring's MD5); the
 * formulas themselves must be verified against PayHere's documentation before going live (docs/security/PAYMENTS.md).
 */
class PayHereTest {
    private static String independent(String text) {
        return DigestUtils.md5DigestAsHex(text.getBytes(StandardCharsets.UTF_8)).toUpperCase(Locale.ROOT);
    }

    @Test
    void md5MatchesTheRfc1321Vectors() {
        assertThat(PayHere.md5("")).isEqualTo("D41D8CD98F00B204E9800998ECF8427E");
        assertThat(PayHere.md5("abc")).isEqualTo("900150983CD24FB0D6963F7D28E17F72");
        assertThat(PayHere.md5("message digest")).isEqualTo("F96B697D7CB7938D525A2F31AAF161D0");
    }

    @Test
    void theCheckoutHashFollowsTheDocumentedFormula() {
        // The documented example's shape: merchant 1211149, order ItemNo12345, Rs. 1,000.00 in LKR.
        String secret = "MjQ4NjQ0ODkyMTM3ODgzNjk2MjY3MzQ0MjY3NTc0MzU1MTA4ODcy";
        String expected = independent("1211149" + "ItemNo12345" + "1000.00" + "LKR" + independent(secret));
        assertThat(PayHere.checkoutHash("1211149", "ItemNo12345", new BigDecimal("1000"), "LKR", secret))
                .isEqualTo(expected)
                .matches("^[0-9A-F]{32}$");
        // Two decimals and no thousands separator, whatever the scale given.
        assertThat(PayHere.amount(new BigDecimal("1234567.5"))).isEqualTo("1234567.50");
        assertThat(PayHere.amount(new BigDecimal("0.005"))).isEqualTo("0.01");
    }

    @Test
    void aNotificationIsAcceptedOnlyWithTheMerchantsSignature() {
        var payhere = new PayHere(PaymentsFixture.MERCHANT, PaymentsFixture.SECRET, "sandbox", false);
        assertThat(payhere.configured()).isTrue();
        assertThat(payhere.sandbox()).isTrue();
        var form = new HashMap<>(PaymentsFixture.notification("order-1", "320027150501", "1500.00", "LKR", "2"));
        assertThat(form.get("md5sig"))
                .isEqualTo(independent(PaymentsFixture.MERCHANT + "order-1" + "1500.00" + "LKR" + "2"
                        + independent(PaymentsFixture.SECRET)));
        var n = payhere.notification(form);
        assertThat(n.orderId()).isEqualTo("order-1");
        assertThat(n.paymentId()).isEqualTo("320027150501");
        assertThat(n.status()).isEqualTo("2");
        assertThat(n.method()).isEqualTo("VISA");
        // Case of the signature does not matter; anything else does.
        form.put("md5sig", form.get("md5sig").toLowerCase(Locale.ROOT));
        assertThat(payhere.notification(form).orderId()).isEqualTo("order-1");

        var tampered = new HashMap<>(form);
        tampered.put("payhere_amount", "15.00");
        assertThatThrownBy(() -> payhere.notification(tampered))
                .isInstanceOf(PaymentProvider.InvalidNotification.class)
                .hasMessageContaining("signature");
        var foreign = new HashMap<>(form);
        foreign.put("merchant_id", "999999");
        assertThatThrownBy(() -> payhere.notification(foreign)).hasMessageContaining("another merchant");
        var missing = new HashMap<>(form);
        missing.remove("md5sig");
        assertThatThrownBy(() -> payhere.notification(missing)).hasMessageContaining("Missing md5sig");
        var status = new HashMap<>(form);
        status.put("status_code", "0");
        assertThatThrownBy(() -> payhere.notification(status)).hasMessageContaining("signature");
    }

    @Test
    void withoutCredentialsOrWithAnUnknownModeItIsNotConfigured() {
        var none = new PayHere("", "", "sandbox", false);
        assertThat(none.configured()).isFalse();
        assertThat(none.status()).containsEntry("configured", false).containsEntry("merchant", null);
        assertThatThrownBy(() -> none.notification(new HashMap<>()))
                .isInstanceOf(PaymentProvider.InvalidNotification.class);
        assertThat(new PayHere("1211149", "x", "production", false).configured())
                .isFalse();

        var live = new PayHere("1211149", "secret-value", "live", false);
        assertThat(live.sandbox()).isFalse();
        assertThat(live.status())
                .containsEntry("mode", "live")
                .containsEntry("merchant", "****1149")
                .containsEntry("checkout_url", PayHere.LIVE_CHECKOUT);
        assertThat(live.status().toString()).doesNotContain("secret-value");
        assertThat(live.toString()).doesNotContain("secret-value");
        // Simulated notifications exist only in the demo's simulated sandbox.
        assertThatThrownBy(() -> live.sandboxNotification("o", "p", BigDecimal.ONE, "LKR", "2", "VISA"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theDemoNeverGoesLiveAndSimulatesWithoutCredentials() {
        assertThat(new PayHere("1211149", "s", "live", true).sandbox()).isTrue();
        var demo = new PayHere("", "", "sandbox", true);
        assertThat(demo.simulated()).isTrue();
        assertThat(demo.configured()).isTrue();
        assertThat(demo.status()).containsEntry("mode", "simulated").containsEntry("checkout_url", null);
        var form = demo.sandboxNotification("order-9", "SIM1", new BigDecimal("250"), "LKR", "2", "VISA");
        assertThat(demo.notification(form).amount()).isEqualTo("250.00");
    }

    @Test
    void theCheckoutFormCarriesTheHashAndNoSecret() {
        var payhere = new PayHere(PaymentsFixture.MERCHANT, PaymentsFixture.SECRET, "sandbox", false);
        var checkout = payhere.checkout(
                "order-1",
                new BigDecimal("2500"),
                "LKR",
                "Deposit for order PKU-1",
                new PaymentProvider.Urls("https://erp.example/pay?r", "https://erp.example/pay?c", "https://n"));
        assertThat(checkout.action()).isEqualTo(PayHere.SANDBOX_CHECKOUT);
        assertThat(checkout.fields())
                .containsEntry("merchant_id", PaymentsFixture.MERCHANT)
                .containsEntry("amount", "2500.00")
                .containsEntry("hash", PaymentsFixture.checkoutHash("order-1", new BigDecimal("2500"), "LKR"));
        assertThat(checkout.fields().values()).noneMatch(v -> v.contains(PaymentsFixture.SECRET));
    }
}
