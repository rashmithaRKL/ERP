package lk.dexlanka.erp.notifications;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lk.dexlanka.erp.outbox.OutboxEvent;
import lk.dexlanka.erp.platform.Store;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The customer messages of existing events (V115 cake orders, V116 cash-on-delivery, V118 bank transfers) and the
 * owner's shop-server alert (V126, through {@link NotificationShopServerConsumer}), read from
 * the outbox in the event's workspace context. The events' own logic is unchanged: a hook only reads the record the
 * event names and queues messages on the channels its workspace switched on. Each occurrence sends once per channel
 * and recipient however often the event is delivered.
 */
@Component
class NotificationHooks {
    static final Set<String> EVENT_TYPES = Set.of(
            "POS_PICKUP_BOOKED",
            "POS_CAKE_PRODUCTION_UPDATED",
            "POS_COD_DELIVERY",
            "POS_TRANSFER_VERIFIED",
            "POS_TRANSFER_REJECTED");

    private static final Pattern READY = Pattern.compile("^(\\S+) → READY\\b");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH);

    private final JdbcTemplate db;
    private final NotificationSettings settings;
    private final NotificationQueue queue;

    NotificationHooks(JdbcTemplate db, NotificationSettings settings, NotificationQueue queue) {
        this.db = db;
        this.settings = settings;
        this.queue = queue;
    }

    void handle(OutboxEvent event) {
        String detail =
                event.payload() == null ? "" : event.payload().path("detail").asText("");
        switch (event.type()) {
            case "POS_PICKUP_BOOKED" -> {
                if (detail.equals("CAKE")) cakeOrder(event, NotificationEvent.CAKE_ORDER_CONFIRMED, "confirmed");
            }
            case "POS_CAKE_PRODUCTION_UPDATED" -> {
                Matcher m = READY.matcher(detail);
                if (m.find() && !m.group(1).equals("READY"))
                    cakeOrder(event, NotificationEvent.CAKE_ORDER_READY, "ready");
            }
            case "POS_COD_DELIVERY" -> {
                String status = detail.split("[\\s·]", 2)[0];
                switch (status) {
                    case "DISPATCHED" -> delivery(event, NotificationEvent.COD_DISPATCHED, "dispatched");
                    case "DELIVERED" -> delivery(event, NotificationEvent.COD_DELIVERED, "delivered");
                    case "FAILED" -> delivery(event, NotificationEvent.COD_FAILED, "failed:" + event.id());
                    default -> {}
                }
            }
            case "POS_TRANSFER_VERIFIED" -> transfer(event, NotificationEvent.TRANSFER_VERIFIED);
            case "POS_TRANSFER_REJECTED" -> transfer(event, NotificationEvent.TRANSFER_REJECTED);
            case "SHOP_SERVER_OFFLINE" -> shopServerOffline(event);
            default -> {}
        }
    }

    private void cakeOrder(OutboxEvent e, NotificationEvent kind, String occurrence) {
        String tenant = e.tenantId();
        var channels = settings.enabled(tenant, kind);
        if (channels.isEmpty()) return;
        var rows = db.queryForList("""
                SELECT p.id,p.number,p.customer_id,p.pickup_at,p.quoted_total,p.advance_amount,p.kind,
                       c.name AS customer,c.phone
                FROM pos_pickup_orders p JOIN partners c ON c.tenant_id=p.tenant_id AND c.id=p.customer_id
                WHERE p.tenant_id=? AND p.number=?
                """, tenant, e.reference());
        if (rows.isEmpty() || !"CAKE".equals(rows.getFirst().get("kind"))) return;
        var p = rows.getFirst();
        var values = pickupValues(p);
        for (Channel channel : channels)
            queue.enqueue(
                    tenant,
                    new NotificationQueue.Request(
                            kind,
                            channel,
                            (String) p.get("phone"),
                            (String) p.get("customer_id"),
                            null,
                            values,
                            "POS_PICKUP",
                            Store.str(p, "id"),
                            Store.str(p, "number"),
                            "pickup:" + p.get("id") + ":" + occurrence,
                            null));
    }

    static Map<String, String> pickupValues(Map<String, Object> p) {
        var values = new LinkedHashMap<String, String>();
        LocalDateTime at = ((Timestamp) p.get("pickup_at")).toLocalDateTime();
        BigDecimal total = Store.dec(p.get("quoted_total"));
        BigDecimal deposit = Store.dec(p.get("advance_amount"));
        values.put("customer", Store.str(p, "customer"));
        values.put("order", Store.str(p, "number"));
        values.put("pickup_date", date(at.toLocalDate()));
        values.put("pickup_time", TIME.format(at));
        values.put("total", money(total));
        values.put("deposit", money(deposit));
        values.put("balance", money(total.subtract(deposit).max(BigDecimal.ZERO)));
        return values;
    }

    private void delivery(OutboxEvent e, NotificationEvent kind, String occurrence) {
        String tenant = e.tenantId();
        var channels = settings.enabled(tenant, kind);
        if (channels.isEmpty()) return;
        var rows = db.queryForList("""
                SELECT d.id,d.recipient,d.phone,d.goods_total,d.delivery_charge,p.number,p.customer_id,p.advance_amount,
                       (SELECT k.name FROM pos_cod_events v JOIN pos_cod_couriers k ON k.tenant_id=v.tenant_id AND k.id=v.courier_id
                        WHERE v.tenant_id=d.tenant_id AND v.delivery_id=d.id AND v.event_no=1) AS courier,
                       (SELECT v.tracking FROM pos_cod_events v
                        WHERE v.tenant_id=d.tenant_id AND v.delivery_id=d.id AND v.event_no=1) AS tracking
                FROM pos_cod_deliveries d JOIN pos_pickup_orders p ON p.tenant_id=d.tenant_id AND p.id=d.pickup_id
                WHERE d.tenant_id=? AND p.number=?
                ORDER BY d.created_at DESC,d.id DESC LIMIT 1
                """, tenant, e.reference());
        if (rows.isEmpty()) return;
        var d = rows.getFirst();
        BigDecimal due = Store.dec(d.get("goods_total"))
                .add(Store.dec(d.get("delivery_charge")))
                .subtract(Store.dec(d.get("advance_amount")))
                .max(BigDecimal.ZERO);
        var values = new LinkedHashMap<String, String>();
        values.put("customer", Store.str(d, "recipient"));
        values.put("order", Store.str(d, "number"));
        values.put("courier", d.get("courier") == null ? "our courier" : Store.str(d, "courier"));
        values.put("tracking", d.get("tracking") == null ? "-" : Store.str(d, "tracking"));
        values.put("amount_due", money(due));
        for (Channel channel : channels)
            queue.enqueue(
                    tenant,
                    new NotificationQueue.Request(
                            kind,
                            channel,
                            (String) d.get("phone"),
                            (String) d.get("customer_id"),
                            null,
                            values,
                            "POS_COD_DELIVERY",
                            Store.str(d, "id"),
                            Store.str(d, "number"),
                            "cod:" + d.get("id") + ":" + occurrence,
                            null));
    }

    private void transfer(OutboxEvent e, NotificationEvent kind) {
        String tenant = e.tenantId();
        var channels = settings.enabled(tenant, kind);
        if (channels.isEmpty()) return;
        var rows = db.queryForList("""
                SELECT t.id,t.number,t.amount,t.reference,s.number AS receipt,s.customer_id,c.name AS customer,c.phone
                FROM pos_bank_transfers t JOIN pos_sales s ON s.tenant_id=t.tenant_id AND s.id=t.sale_id
                LEFT JOIN partners c ON c.tenant_id=s.tenant_id AND c.id=s.customer_id
                WHERE t.tenant_id=? AND t.number=?
                """, tenant, e.reference());
        if (rows.isEmpty()) return;
        var t = rows.getFirst();
        var values = new LinkedHashMap<String, String>();
        values.put("customer", t.get("customer") == null ? "" : Store.str(t, "customer"));
        values.put("receipt", Store.str(t, "receipt"));
        values.put("amount", money(Store.dec(t.get("amount"))));
        values.put("reference", Store.str(t, "reference"));
        for (Channel channel : channels)
            queue.enqueue(
                    tenant,
                    new NotificationQueue.Request(
                            kind,
                            channel,
                            (String) t.get("phone"),
                            (String) t.get("customer_id"),
                            null,
                            values,
                            "POS_BANK_TRANSFER",
                            Store.str(t, "id"),
                            Store.str(t, "number"),
                            "transfer:" + t.get("id") + ":" + kind.name(),
                            null));
    }

    /** The owner's alert for a shop server the V126 watch marked offline; none once it is back or revoked. */
    private void shopServerOffline(OutboxEvent e) {
        String tenant = e.tenantId();
        var channels = settings.enabled(tenant, NotificationEvent.OWNER_SHOP_SERVER_OFFLINE);
        if (channels.isEmpty()) return;
        var rows = db.queryForList("""
                SELECT id,name,offline_since,queue_length FROM shop_servers
                WHERE tenant_id=? AND lower(btrim(name))=lower(btrim(?)) AND status='PAIRED' AND connectivity='OFFLINE'
                """, tenant, e.reference());
        if (rows.isEmpty()) return;
        var r = rows.getFirst();
        Instant since = r.get("offline_since") instanceof Timestamp t
                ? t.toInstant()
                : r.get("offline_since") instanceof OffsetDateTime o ? o.toInstant() : e.recordedAt();
        var values = new LinkedHashMap<String, String>();
        values.put("server", Store.str(r, "name"));
        values.put("since", MOMENT.format(since.atZone(Store.BUSINESS_ZONE)));
        values.put("waiting", String.valueOf(((Number) r.get("queue_length")).intValue()));
        var st = settings.settings(tenant);
        for (Channel channel : channels)
            queue.enqueue(
                    tenant,
                    new NotificationQueue.Request(
                            NotificationEvent.OWNER_SHOP_SERVER_OFFLINE,
                            channel,
                            channel == Channel.EMAIL ? st.ownerEmail() : st.ownerPhone(),
                            null,
                            null,
                            values,
                            "SHOP_SERVER",
                            Store.str(r, "id"),
                            Store.str(r, "name"),
                            "shop-server:" + r.get("id") + ":offline:" + since.getEpochSecond(),
                            null));
    }

    static String money(BigDecimal amount) {
        var format = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ENGLISH));
        return format.format(amount.setScale(2, RoundingMode.HALF_UP));
    }

    static String date(LocalDate date) {
        return DATE.format(date);
    }

    static String quantity(BigDecimal q) {
        BigDecimal stripped = q.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0).toPlainString() : stripped.toPlainString();
    }
}
