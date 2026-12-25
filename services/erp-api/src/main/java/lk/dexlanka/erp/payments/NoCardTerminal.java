package lk.dexlanka.erp.payments;

import java.time.LocalDate;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** V127: the {@link CardTerminalGateway} until a terminal integration exists: no terminal reports its batch. */
@Component
class NoCardTerminal implements CardTerminalGateway {
    @Override
    public Optional<Batch> batch(String tenant, String terminalId, LocalDate businessDate) {
        return Optional.empty();
    }
}
