package lk.dexlanka.erp.payments;

import java.math.BigDecimal;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * V127: what the demo seeds may use of the PayHere adapter: whether it runs the simulated sandbox, and a notification
 * signed with its per-process demo secret (refused outside the simulated sandbox).
 */
@Component
public class PaymentsDemo {
    private final PayHere payhere;

    PaymentsDemo(PayHere payhere) {
        this.payhere = payhere;
    }

    /** Tests configure the adapter through this. */
    PayHere payhere() {
        return payhere;
    }

    public boolean simulated() {
        return payhere.simulated();
    }

    public Map<String, String> signed(
            String orderId, String paymentId, BigDecimal amount, String currency, String status, String method) {
        return payhere.sandboxNotification(orderId, paymentId, amount, currency, status, method);
    }
}
