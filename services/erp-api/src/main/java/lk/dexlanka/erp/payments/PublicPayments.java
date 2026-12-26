package lk.dexlanka.erp.payments;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * V127 the customer's payment page ({@code /pay#<token>}, no sign-in). The token is looked up by its SHA-256 through
 * the reviewed definer {@code workspace_of_payment_link}, which returns the workspace id only; the page then reads the
 * intent inside that workspace's row-level security. It shows the business name, what is being paid (order or invoice
 * number), the amount and the state: no customer data, no other payment. The checkout form posts the payer's own
 * details straight to PayHere; this server never sees them, nor any card data.
 *
 * <p>An unknown, malformed or retired token is one 404 ("not valid") whatever the reason, and every request counts
 * against a per-address limit ({@value #PER_MINUTE} a minute) before the database is asked.
 */
@Component
public class PublicPayments {
    static final int PER_MINUTE = 30;
    private static final long WINDOW = 60_000;

    private final PayHere payhere;
    private final PaymentLinks links;
    private final PaymentNotifications notifications;
    private final Store s;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Map<String, ArrayDeque<Long>> requests = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    PublicPayments(
            PayHere payhere,
            PaymentLinks links,
            PaymentNotifications notifications,
            Store s,
            JdbcTemplate db,
            PlatformTransactionManager transactions) {
        this.payhere = payhere;
        this.links = links;
        this.notifications = notifications;
        this.s = s;
        this.db = db;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setReadOnly(true);
    }

    /** The page's content for a link token. */
    public Map<String, Object> view(String token, String address) {
        admit(address);
        String workspace = workspace(token);
        return TenantContext.call(workspace, () -> tx.execute(status -> page(workspace, token)));
    }

    /**
     * The demo's simulated payment: signs a PayHere notification with the per-process demo secret and sends it through
     * the same notify path ({@link PaymentNotifications#receive}). Refused outside the simulated sandbox.
     */
    public Map<String, Object> simulate(String token, String outcome, String address) {
        admit(address);
        if (!payhere.simulated()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not available");
        String workspace = workspace(token);
        var page = TenantContext.call(workspace, () -> tx.execute(status -> page(workspace, token)));
        if (!Boolean.TRUE.equals(page.get("payable")))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This payment is no longer open");
        String paymentId = "SIM" + (100000000L + Math.abs(random.nextLong() % 900000000L));
        var form = payhere.sandboxNotification(
                str(page, "order_id"),
                paymentId,
                dec(page.get("amount")),
                str(page, "currency"),
                "SUCCESS".equals(outcome) ? "2" : "-2",
                "VISA");
        var result = notifications.receive(form);
        var out = new LinkedHashMap<String, Object>(result);
        out.put("payment_id", paymentId);
        return out;
    }

    private String workspace(String token) {
        if (token == null || !token.matches("^[A-Za-z0-9_-]{40,64}$")) throw notValid();
        String workspace =
                db.queryForObject("SELECT workspace_of_payment_link(?)", String.class, PaymentLinks.hash(token));
        if (workspace == null) throw notValid();
        return workspace;
    }

    private Map<String, Object> page(String tenant, String token) {
        var rows = s.list("""
                SELECT i.id,i.number,i.purpose,i.amount,i.currency,i.status,i.expires_at,i.reference,
                       i.expires_at<=clock_timestamp() AS lapsed,t.name AS business
                FROM payment_intents i JOIN tenants t ON t.id=i.tenant_id
                WHERE i.tenant_id=? AND i.token_hash=? AND i.provider='PAYHERE'""", tenant, PaymentLinks.hash(token));
        if (rows.isEmpty()) throw notValid();
        var i = rows.getFirst();
        String status = str(i, "status");
        if (Set.of("CREATED", "FAILED").contains(status) && Boolean.TRUE.equals(i.get("lapsed"))) status = "EXPIRED";
        boolean payable = Set.of("CREATED", "FAILED").contains(status) && payhere.configured();
        String what = switch (str(i, "purpose")) {
            case "DEPOSIT" -> "Order " + i.get("reference");
            case "PORTAL_DEPOSIT" -> "Cake order " + i.get("reference") + " deposit";
            default -> "Invoice " + i.get("reference");
        };
        var out = new LinkedHashMap<String, Object>();
        out.put("business", i.get("business"));
        out.put("description", what);
        out.put("payment_number", i.get("number"));
        out.put("order_id", i.get("id"));
        out.put("amount", ((BigDecimal) i.get("amount")).setScale(2));
        out.put("currency", i.get("currency"));
        out.put("status", status);
        out.put(
                "expires_at",
                i.get("expires_at") == null ? null : i.get("expires_at").toString());
        out.put("payable", payable);
        out.put("sandbox", payhere.sandbox());
        out.put("simulated", payhere.simulated());
        if (payable && !payhere.simulated()) {
            String base = links.base();
            var checkout = payhere.checkout(
                    str(i, "id"),
                    (BigDecimal) i.get("amount"),
                    str(i, "currency"),
                    what + " (" + i.get("number") + ")",
                    new PaymentProvider.Urls(
                            base + "/pay?result=return", base + "/pay?result=cancel", links.notifyUrl()));
            out.put("checkout_url", checkout.action());
            out.put("fields", checkout.fields());
            // The payer types these on the page; they go to PayHere only.
            out.put("payer_fields", List.of("first_name", "last_name", "email", "phone", "address", "city", "country"));
        }
        return out;
    }

    private void admit(String address) {
        long now = System.currentTimeMillis();
        String key = address == null ? "unknown" : address;
        var q = requests.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() >= WINDOW) q.pollFirst();
            if (q.size() >= PER_MINUTE)
                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS, "Too many requests. Try again in a minute.");
            q.addLast(now);
        }
        if (requests.size() > 10_000)
            requests.entrySet().removeIf(e -> {
                synchronized (e.getValue()) {
                    return e.getValue().isEmpty() || now - e.getValue().peekLast() >= WINDOW;
                }
            });
    }

    private static ResponseStatusException notValid() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "This payment link is not valid");
    }
}
