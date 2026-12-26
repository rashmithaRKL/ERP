package lk.dexlanka.erp.payments;

import java.math.BigDecimal;
import lk.dexlanka.erp.platform.Actor;

/**
 * V131: what a confirmed deposit of an online cake request does (the cake portal implements it). Called inside the
 * payment's own transaction, with the tenant lock held, after the deposit's customer receipt was recorded.
 */
public interface PortalDeposits {
    /**
     * Books the request's cake order holding {@code receiptId} as its advance. False (and nothing changed) when the
     * request can no longer take the deposit, e.g. it was cancelled or its pickup has passed: the money then stays the
     * customer's credit and the payment is flagged. Never throws for such a refusal.
     */
    boolean confirm(Actor a, String requestId, String receiptId, BigDecimal amount, String via);
}
