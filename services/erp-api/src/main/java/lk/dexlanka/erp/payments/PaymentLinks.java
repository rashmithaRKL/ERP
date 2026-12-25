package lk.dexlanka.erp.payments;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lk.dexlanka.erp.platform.Store;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Payment link tokens. A token is HMAC-SHA256 under a server key of the intent id and the link version, as 43 base64url
 * characters (256 bits): unguessable, never stored (the database keeps its SHA-256 only, {@code payment_intents.
 * token_hash}), and derivable again on the server whenever staff copy the link or a notification is sent. Renewing a
 * link raises the version, which retires the old token. The key is {@code app.payments.link-key} ({@code
 * PAYMENT_LINK_KEY}, base64 of 32 random bytes), else derived from the MFA encryption key under its own label, which
 * the API cannot start without.
 *
 * <p>The page is {@code <public-url>/pay#<token>}: the token travels in the URL fragment, which browsers never send to a
 * server or in a Referer header. {@code app.payments.public-url} ({@code PUBLIC_URL}) is the web app's address; blank =
 * the address of the request that created the link.
 */
@Component
public class PaymentLinks {
    static final String NOTIFY_PATH = "/api/public/payments/payhere/notify";

    private final byte[] key;
    private final String publicUrl;

    PaymentLinks(
            @Value("${app.payments.link-key:}") String linkKey,
            @Value("${app.mfa.encryption-key:}") String mfaKey,
            @Value("${app.payments.public-url:}") String publicUrl) {
        this.key = key(linkKey, mfaKey);
        String url = publicUrl == null ? "" : publicUrl.strip();
        this.publicUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static byte[] key(String linkKey, String mfaKey) {
        if (linkKey != null && !linkKey.isBlank()) return Base64.getDecoder().decode(linkKey.strip());
        if (mfaKey == null || mfaKey.isBlank()) return null;
        return hmac(Base64.getDecoder().decode(mfaKey.strip()), "dexlanka-payment-links-v1");
    }

    /** The link token of an intent's current link version. */
    String token(String intentId, int version) {
        if (key == null) throw new IllegalStateException("Payment links need PAYMENT_LINK_KEY (or MFA_ENCRYPTION_KEY)");
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(hmac(key, "payment-link:" + intentId + ":" + version));
    }

    /** What the database stores and looks up. */
    static String hash(String token) {
        return Store.sha256(token);
    }

    /** The web app's address: the configured public URL, else the current request's. */
    String base() {
        if (!publicUrl.isEmpty()) return publicUrl;
        if (RequestContextHolder.getRequestAttributes() != null)
            return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
        return "";
    }

    /** The customer's page for {@code token}. */
    String url(String token) {
        return base() + "/pay#" + token;
    }

    /** The PayHere notify URL (absolute; PayHere posts to it server to server). */
    String notifyUrl() {
        return base() + NOTIFY_PATH;
    }

    private static byte[] hmac(byte[] secret, String message) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
