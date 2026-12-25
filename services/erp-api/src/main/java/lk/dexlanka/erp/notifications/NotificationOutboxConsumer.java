package lk.dexlanka.erp.notifications;

import lk.dexlanka.erp.outbox.OutboxConsumer;
import lk.dexlanka.erp.outbox.OutboxDeliveryService;
import lk.dexlanka.erp.outbox.OutboxEvent;
import org.springframework.stereotype.Component;

/**
 * The notifications centre's outbox subscription (V87; the first production consumer). The key and the event types
 * are recorded at the first relay and must never change: a different set stops the relay ("subscriptions changed").
 * Add a new subscription under a new key instead.
 */
@Component
class NotificationOutboxConsumer extends OutboxConsumer {
    static final String KEY = "NOTIFICATIONS";

    private final NotificationHooks hooks;

    NotificationOutboxConsumer(OutboxDeliveryService deliveries, NotificationHooks hooks) {
        super(deliveries, KEY, NotificationHooks.EVENT_TYPES);
        this.hooks = hooks;
    }

    @Override
    protected void receive(OutboxEvent event) {
        hooks.handle(event);
    }
}
