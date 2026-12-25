package lk.dexlanka.erp.cakeportal;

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
 * V131 portal tokens, the V127 payment-link pattern: HMAC-SHA256 under a server key, 43 base64url characters, never
 * stored (the database keeps the SHA-256 only) and derived again whenever the owner copies a link or a message is sent.
 * Two kinds: a shop's share link ({@code /order#<token>}, of the workspace and the share version, so rotating it retires
 * the old one) and a request's status link ({@code /cake-order#<token>}, of the request id). The key is {@code
 * app.payments.link-key} when set, else derived from the MFA encryption key under its own label.
 *
 * <p>Tokens travel in the URL fragment, which browsers never send to a server or in a Referer header.
 */
@Component
public class CakePortalLinks {
    static final String ORDER_PATH = "/order";
    static final String STATUS_PATH = "/cake-order";
    static final String TOKEN = "^[A-Za-z0-9_-]{40,64}$";

    private final byte[] key;
    private final String publicUrl;

    CakePortalLinks(
            @Value("${app.payments.link-key:}") String linkKey,
            @Value("${app.mfa.encryption-key:}") String mfaKey,
            @Value("${app.payments.public-url:}") String publicUrl) {
        byte[] secret = null;
        if (linkKey != null && !linkKey.isBlank()) secret = Base64.getDecoder().decode(linkKey.strip());
        else if (mfaKey != null && !mfaKey.isBlank())
            secret = Base64.getDecoder().decode(mfaKey.strip());
        this.key = secret == null ? null : hmac(secret, "dexlanka-cake-portal-v1");
        String url = publicUrl == null ? "" : publicUrl.strip();
        this.publicUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    String shareToken(String tenant, int version) {
        return token("cake-portal-share:" + tenant + ":" + version);
    }

    String statusToken(String requestId) {
        return token("cake-request:" + requestId);
    }

    /**
     * The form ticket the order page gets with the shop: when it was issued and an HMAC of the workspace and that time.
     * A request is accepted only with a ticket of its shop between {@code minSeconds} and two hours old (a form sent
     * faster than a person types is a script).
     */
    String ticket(String tenant, long issuedAtMillis) {
        return issuedAtMillis + "." + token("cake-ticket:" + tenant + ":" + issuedAtMillis);
    }

    boolean validTicket(String tenant, String ticket, long nowMillis, long minSeconds) {
        if (ticket == null) return false;
        int dot = ticket.indexOf('.');
        if (dot <= 0) return false;
        long issued;
        try {
            issued = Long.parseLong(ticket.substring(0, dot));
        } catch (NumberFormatException e) {
            return false;
        }
        long age = nowMillis - issued;
        if (age < minSeconds * 1000 || age > 2 * 60 * 60 * 1000L) return false;
        return java.security.MessageDigest.isEqual(
                ticket(tenant, issued).getBytes(StandardCharsets.UTF_8), ticket.getBytes(StandardCharsets.UTF_8));
    }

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

    String shareUrl(String tenant, int version) {
        return base() + ORDER_PATH + "#" + shareToken(tenant, version);
    }

    String slugUrl(String slug) {
        return slug == null ? null : base() + ORDER_PATH + "/" + slug;
    }

    /** The customer's status page of a request (also used by the notification consumer). */
    public String statusUrl(String requestId) {
        return base() + STATUS_PATH + "#" + statusToken(requestId);
    }

    private String token(String message) {
        if (key == null)
            throw new IllegalStateException("Cake portal links need PAYMENT_LINK_KEY (or MFA_ENCRYPTION_KEY)");
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(key, message));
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
