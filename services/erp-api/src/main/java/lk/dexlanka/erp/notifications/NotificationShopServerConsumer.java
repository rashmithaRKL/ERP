package lk.dexlanka.erp.notifications;

import java.util.Set;
import lk.dexlanka.erp.outbox.OutboxConsumer;
import lk.dexlanka.erp.outbox.OutboxDeliveryService;
import lk.dexlanka.erp.outbox.OutboxEvent;
import org.springframework.stereotype.Component;

/**
 * The owner's shop-server alert (V126): {@code SHOP_SERVER_OFFLINE} under its own key, because the {@code NOTIFICATIONS}
 * subscription's event types are fixed at its first relay.
 */
@Component
class NotificationShopServerConsumer extends OutboxConsumer {
    static final String KEY = "NOTIFICATIONS_SHOP_SERVERS";
    static final Set<String> EVENT_TYPES = Set.of("SHOP_SERVER_OFFLINE");

    private final NotificationHooks hooks;

    NotificationShopServerConsumer(OutboxDeliveryService deliveries, NotificationHooks hooks) {
        super(deliveries, KEY, EVENT_TYPES);
        this.hooks = hooks;
    }

    @Override
    protected void receive(OutboxEvent event) {
        hooks.handle(event);
    }
}
