package lk.dexlanka.erp.notifications;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.cakeportal.CakePortalLinks;
import lk.dexlanka.erp.outbox.OutboxConsumer;
import lk.dexlanka.erp.outbox.OutboxDeliveryService;
import lk.dexlanka.erp.outbox.OutboxEvent;
import lk.dexlanka.erp.platform.Store;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * V131 online cake requests: the owner's {@code OWNER_CAKE_REQUEST} and the customer's received, accepted, change
 * proposed and declined messages, in the language the customer chose on the order page, with the status link. Its own
 * key because a consumer's event types are fixed at its first relay. The deposit-confirmed and ready-for-pickup messages
 * are the cake order's own ({@code CAKE_ORDER_CONFIRMED}, {@code CAKE_ORDER_READY}) once the request is booked.
 */
@Component
class NotificationCakePortalConsumer extends OutboxConsumer {
    static final String KEY = "NOTIFICATIONS_CAKE_PORTAL";
    static final Set<String> EVENT_TYPES = Set.of(
            "CAKE_REQUEST_RECEIVED",
            "CAKE_REQUEST_ACCEPTED",
            "CAKE_REQUEST_CHANGE_ACCEPTED",
            "CAKE_REQUEST_CHANGE_PROPOSED",
            "CAKE_REQUEST_DECLINED");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);

    private final JdbcTemplate db;
    private final NotificationSettings settings;
    private final NotificationQueue queue;
    private final CakePortalLinks links;

    NotificationCakePortalConsumer(
            OutboxDeliveryService deliveries,
            JdbcTemplate db,
            NotificationSettings settings,
            NotificationQueue queue,
            CakePortalLinks links) {
        super(deliveries, KEY, EVENT_TYPES);
        this.db = db;
        this.settings = settings;
        this.queue = queue;
        this.links = links;
    }

    @Override
    protected void receive(OutboxEvent event) {
        var rows = db.queryForList("""
                SELECT id,number,product_name,customer_name,customer_phone,language,pickup_at,price,deposit_amount,
                       decision_note
                FROM cake_portal_requests WHERE tenant_id=? AND number=?""", event.tenantId(), event.reference());
        if (rows.isEmpty()) return;
        var r = rows.getFirst();
        switch (event.type()) {
            case "CAKE_REQUEST_RECEIVED" -> {
                owner(event, r);
                customer(event, r, NotificationEvent.CAKE_REQUEST_RECEIVED, "received");
            }
            case "CAKE_REQUEST_ACCEPTED", "CAKE_REQUEST_CHANGE_ACCEPTED" ->
                customer(event, r, NotificationEvent.CAKE_REQUEST_ACCEPTED, "accepted");
            case "CAKE_REQUEST_CHANGE_PROPOSED" ->
                customer(event, r, NotificationEvent.CAKE_REQUEST_CHANGED, "proposed:" + event.id());
            case "CAKE_REQUEST_DECLINED" -> customer(event, r, NotificationEvent.CAKE_REQUEST_DECLINED, "declined");
            default -> {}
        }
    }

    private void owner(OutboxEvent e, Map<String, Object> r) {
        String tenant = e.tenantId();
        var channels = settings.enabled(tenant, NotificationEvent.OWNER_CAKE_REQUEST);
        if (channels.isEmpty()) return;
        var values = values(r);
        values.put("product", Store.str(r, "product_name"));
        var st = settings.settings(tenant);
        for (Channel channel : channels)
            queue.enqueue(
                    tenant,
                    new NotificationQueue.Request(
                            NotificationEvent.OWNER_CAKE_REQUEST,
                            channel,
                            channel == Channel.EMAIL ? st.ownerEmail() : st.ownerPhone(),
                            null,
                            null,
                            values,
                            "CAKE_PORTAL_REQUEST",
                            Store.str(r, "id"),
                            Store.str(r, "number"),
                            "cake-request:" + r.get("id") + ":owner",
                            null));
    }

    private void customer(OutboxEvent e, Map<String, Object> r, NotificationEvent kind, String occurrence) {
        String tenant = e.tenantId();
        var channels = settings.enabled(tenant, kind);
        if (channels.isEmpty()) return;
        var values = values(r);
        if (kind.variables().contains("link")) values.put("link", links.statusUrl(Store.str(r, "id")));
        if (kind.variables().contains("reason"))
            values.put("reason", r.get("decision_note") == null ? "" : Store.str(r, "decision_note"));
        for (Channel channel : channels) {
            if (channel == Channel.EMAIL) continue;
            queue.enqueue(
                    tenant,
                    new NotificationQueue.Request(
                            kind,
                            channel,
                            Store.str(r, "customer_phone"),
                            null,
                            Store.str(r, "language"),
                            values,
                            "CAKE_PORTAL_REQUEST",
                            Store.str(r, "id"),
                            Store.str(r, "number"),
                            "cake-request:" + r.get("id") + ":" + occurrence,
                            null));
        }
    }

    private static Map<String, String> values(Map<String, Object> r) {
        var values = new LinkedHashMap<String, String>();
        LocalDateTime at = ((Timestamp) r.get("pickup_at")).toLocalDateTime();
        values.put("customer", Store.str(r, "customer_name"));
        values.put("order", Store.str(r, "number"));
        values.put("pickup_date", NotificationHooks.date(at.toLocalDate()));
        values.put("pickup_time", TIME.format(at));
        values.put("total", NotificationHooks.money(Store.dec(r.get("price"))));
        BigDecimal deposit = r.get("deposit_amount") == null ? BigDecimal.ZERO : Store.dec(r.get("deposit_amount"));
        values.put("deposit", NotificationHooks.money(deposit));
        return values;
    }
}
