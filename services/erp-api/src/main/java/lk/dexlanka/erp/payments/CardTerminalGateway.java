package lk.dexlanka.erp.payments;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

/**
 * V127 hook for a card terminal integration (ECR), not built: today the cashier keys the terminal's approval code, last
 * four digits, brand and terminal ID into the card tender, and the end-of-day batch total by hand ({@link
 * CardSettlements}). A bank's ECR or batch-report API would implement this interface so {@link CardSettlements} can take
 * the batch from the terminal ({@code source = TERMINAL}). The default bean answers nothing.
 */
public interface CardTerminalGateway {
    /** The terminal's settled batch for a business date, when the terminal can report it. */
    Optional<Batch> batch(String tenant, String terminalId, LocalDate businessDate);

    record Batch(String batchNumber, BigDecimal total, int count) {}
}
