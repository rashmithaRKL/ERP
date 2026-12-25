package lk.dexlanka.erp.notifications;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Set;
import lk.dexlanka.erp.outbox.OutboxConsumer;
import lk.dexlanka.erp.outbox.OutboxDeliveryService;
import lk.dexlanka.erp.outbox.OutboxEvent;
import lk.dexlanka.erp.platform.Store;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The owner's expiry alert (V128): {@code STOCK_EXPIRING}, audited by a morning expiry scan that raised new alerts,
 * under its own key because the {@code NOTIFICATIONS} subscription's event types are fixed at its first relay. Reads the
 * open alerts in the event's workspace context and queues one message per channel switched on, once per event.
 */
@Component
class NotificationStockExpiryConsumer extends OutboxConsumer {
    static final String KEY = "NOTIFICATIONS_STOCK_EXPIRY";
    static final Set<String> EVENT_TYPES = Set.of("STOCK_EXPIRING");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final JdbcTemplate db;
    private final NotificationSettings settings;
    private final NotificationQueue queue;

    NotificationStockExpiryConsumer(
            OutboxDeliveryService deliveries, JdbcTemplate db, NotificationSettings settings, NotificationQueue queue) {
        super(deliveries, KEY, EVENT_TYPES);
        this.db = db;
        this.settings = settings;
        this.queue = queue;
    }

    @Override
    protected void receive(OutboxEvent event) {
        String tenant = event.tenantId();
        var channels = settings.enabled(tenant, NotificationEvent.STOCK_EXPIRING);
        if (channels.isEmpty()) return;
        var rows = db.queryForList("""
                SELECT a.lot_id,a.value,i.name FROM stock_expiry_alerts a
                JOIN items i ON i.tenant_id=a.tenant_id AND i.id=a.item_id
                WHERE a.tenant_id=? AND in_company(a.company_id) AND a.status='OPEN'
                ORDER BY a.expiry_date,i.name,a.lot_id""", tenant);
        if (rows.isEmpty()) return;
        BigDecimal value = BigDecimal.ZERO;
        var products = new ArrayList<String>();
        for (var r : rows) {
            value = value.add(Store.dec(r.get("value")));
            String name = Store.str(r, "name");
            if (!products.contains(name) && products.size() < 3) products.add(name);
        }
        var values = new LinkedHashMap<String, String>();
        values.put("date", DATE.format(LocalDate.ofInstant(event.recordedAt(), Store.BUSINESS_ZONE)));
        values.put("lots", String.valueOf(rows.size()));
        values.put("value", NotificationHooks.money(value));
        values.put("products", String.join(", ", products) + (rows.size() > products.size() ? " and more" : ""));
        var st = settings.settings(tenant);
        for (Channel channel : channels)
            queue.enqueue(
                    tenant,
                    new NotificationQueue.Request(
                            NotificationEvent.STOCK_EXPIRING,
                            channel,
                            channel == Channel.EMAIL ? st.ownerEmail() : st.ownerPhone(),
                            null,
                            null,
                            values,
                            "STOCK_EXPIRY",
                            null,
                            event.reference(),
                            "stock-expiring:" + event.id(),
                            null));
    }
}
