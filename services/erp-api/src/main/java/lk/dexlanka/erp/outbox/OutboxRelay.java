package lk.dexlanka.erp.outbox;

import java.util.List;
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
        for (OutboxConsumer consumer : consumers) {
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
