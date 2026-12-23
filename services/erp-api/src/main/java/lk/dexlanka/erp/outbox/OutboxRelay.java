package lk.dexlanka.erp.outbox;

import java.util.List;
import java.util.UUID;
import lk.dexlanka.erp.operations.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxDeliveryService deliveries;
    private final List<OutboxConsumer> consumers;

    OutboxRelay(OutboxDeliveryService deliveries, List<OutboxConsumer> consumers) {
        this.deliveries = deliveries;
        this.consumers = consumers;
    }

    @Scheduled(initialDelayString = "PT5S", fixedDelayString = "${app.outbox.poll-interval:PT5S}")
    void poll() {
        if (consumers.isEmpty()) return;
        // MB-14a: one id per relay pass in the logging context; the deliveries themselves run as jobs (their own ids).
        String pass = "outbox-" + UUID.randomUUID();
        for (OutboxConsumer consumer : consumers) {
            try (var context = LogContext.open(pass, null, null, "OUTBOX " + consumer.key())) {
                try {
                    deliveries.relay(consumer);
                } catch (RuntimeException failure) {
                    log.warn(
                            "Outbox relay failed for {} [{}]",
                            consumer.key(),
                            failure.getClass().getSimpleName());
                }
            }
        }
    }
}
