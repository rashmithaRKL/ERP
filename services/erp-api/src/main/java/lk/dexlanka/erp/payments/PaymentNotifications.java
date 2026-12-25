package lk.dexlanka.erp.payments;

import java.util.Map;
import lk.dexlanka.erp.platform.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * V127: the PayHere notify URL (server to server, no session). Order of checks, each before any database work of the
 * next: the provider is configured; every field is present and the merchant is ours; the {@code md5sig} matches the
 * merchant secret (constant-time comparison); only then is the order's workspace looked up (the reviewed definer
 * {@code workspace_of_payment_order}) and the notification applied in that workspace's row-level security context
 * ({@link PaymentIntents#apply}, one transaction, idempotent per provider event). An unknown order is 404, a bad
 * signature 400; neither writes anything. Nothing from the form (and never the secret) is logged.
 */
@Component
public class PaymentNotifications {
    private static final Logger log = LoggerFactory.getLogger(PaymentNotifications.class);

    private final PayHere payhere;
    private final PaymentIntents intents;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    PaymentNotifications(
            PayHere payhere, PaymentIntents intents, JdbcTemplate db, PlatformTransactionManager transactions) {
        this.payhere = payhere;
        this.intents = intents;
        this.db = db;
        this.tx = new TransactionTemplate(transactions);
    }

    /** Verifies and applies one PayHere notification; returns what happened (never echoing the form). */
    public Map<String, Object> receive(Map<String, String> form) {
        PaymentProvider.Notification n;
        try {
            n = payhere.notification(form);
        } catch (PaymentProvider.InvalidNotification e) {
            log.info("PayHere notification refused: {}", e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid notification");
        }
        String workspace = db.queryForObject("SELECT workspace_of_payment_order(?)", String.class, n.orderId());
        if (workspace == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown order");
        var applied = TenantContext.call(workspace, () -> tx.execute(status -> intents.apply(workspace, n)));
        return Map.of("outcome", applied.outcome(), "status", applied.status());
    }
}
