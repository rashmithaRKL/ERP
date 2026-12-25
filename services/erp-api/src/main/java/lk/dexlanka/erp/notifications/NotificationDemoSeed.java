package lk.dexlanka.erp.notifications;

import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V124: the Choice Of Collection demo client's notifications, so its owner can show "cake ready" and the end-of-day summary in
 * Administration → Notifications → Test inbox. Through the real commands as the owner: sender details, the customer
 * events switched on (SMS, WhatsApp for the cake-ready message and receipts), the summary by SMS and e-mail. Then a
 * few messages delivered through the development provider: the confirmation and "ready" message of a cake order, and
 * the summary of the day before. Keys {@code demo-cakerbakers-notify-*}; messages are keyed like the live hooks, so a
 * second start (or the hook itself) never sends them again. Only with the development inbox on: nothing leaves the
 * computer.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1240)
public class NotificationDemoSeed implements ApplicationRunner {
    static final String KEY = "demo-cakerbakers-notify";
    static final String OWNER_PHONE = "0771230000";
    private static final Logger log = LoggerFactory.getLogger(NotificationDemoSeed.class);

    /** Event and its channels for the demo. */
    static final Map<NotificationEvent, List<String>> EVENTS = Map.of(
            NotificationEvent.CAKE_ORDER_CONFIRMED, List.of("SMS"),
            NotificationEvent.CAKE_ORDER_READY, List.of("SMS", "WHATSAPP"),
            NotificationEvent.CAKE_PICKUP_REMINDER, List.of("SMS"),
            NotificationEvent.COD_DISPATCHED, List.of("SMS"),
            NotificationEvent.COD_DELIVERED, List.of("SMS"),
            NotificationEvent.COD_FAILED, List.of("SMS"),
            NotificationEvent.TRANSFER_VERIFIED, List.of("SMS"),
            NotificationEvent.TRANSFER_REJECTED, List.of("SMS"),
            NotificationEvent.POS_RECEIPT, List.of("SMS", "WHATSAPP"),
            NotificationEvent.OWNER_DAILY_SUMMARY, List.of("SMS", "EMAIL"));

    private final Store s;
    private final boolean demo;
    private final WorkspaceLookup workspaces;
    private final NotificationChannels channels;
    private final NotificationService service;
    private final NotificationQueue queue;
    private final NotificationSendJob sender;
    private final NotificationDailyJob daily;
    private final TransactionTemplate tx;

    NotificationDemoSeed(
            Store s,
            @Value("${app.demo:false}") boolean demo,
            WorkspaceLookup workspaces,
            NotificationChannels channels,
            NotificationService service,
            NotificationQueue queue,
            NotificationSendJob sender,
            NotificationDailyJob daily,
            PlatformTransactionManager transactions) {
        this.s = s;
        this.demo = demo;
        this.workspaces = workspaces;
        this.channels = channels;
        this.service = service;
        this.queue = queue;
        this.sender = sender;
        this.daily = daily;
        this.tx = new TransactionTemplate(transactions);
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || !channels.devInbox()) return;
        String workspace = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (workspace == null) return;
        try {
            TenantContext.run(workspace, () -> {
                var rows = s.list("""
                        SELECT u.id,u.tenant_id,u.email,u.name,u.role FROM users u JOIN tenants t ON t.id=u.tenant_id
                        WHERE lower(u.email)=? AND t.name=? AND t.demo AND u.active""", DemoAccounts.CLIENT_OWNER_EMAIL, DemoAccounts.CLIENT);
                if (rows.size() != 1) return;
                var u = rows.getFirst();
                seed(new Actor(str(u, "id"), str(u, "tenant_id"), str(u, "email"), str(u, "name"), str(u, "role")));
            });
        } catch (RuntimeException e) {
            log.warn(
                    "Choice Of Collection notifications demo was not seeded [{}]",
                    e.getClass().getSimpleName());
        }
    }

    /** Turns the demo's notifications on (once) and delivers the sample messages; returns the messages sent now. */
    int seed(Actor owner) {
        String tenant = owner.tenant();
        if (s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key=?", tenant, KEY + "-settings")
                .isEmpty()) {
            service.saveSettings(
                    owner,
                    new NotificationCommands.SaveSettings(
                            "Choice Of Collection",
                            "ChoiceOfCol",
                            null,
                            "en",
                            OWNER_PHONE,
                            DemoAccounts.CLIENT_OWNER_EMAIL,
                            "21:00",
                            "10:00",
                            200,
                            200,
                            500,
                            0),
                    KEY + "-settings");
            for (NotificationEvent event : NotificationEvent.values())
                if (EVENTS.containsKey(event))
                    service.saveEvent(
                            owner,
                            event.name(),
                            new NotificationCommands.SaveEvent(EVENTS.get(event)),
                            KEY + "-event-" + event.name().toLowerCase().replace('_', '-'));
        }
        var sent = tx.execute(status -> samples(tenant));
        return sent == null ? 0 : sent;
    }

    private int samples(String tenant) {
        var messages = new ArrayList<String>();
        var confirmed = s.list("""
                SELECT p.id,p.number,p.customer_id,p.pickup_at,p.quoted_total,p.advance_amount,c.name AS customer,c.phone
                FROM pos_pickup_orders p JOIN partners c ON c.tenant_id=p.tenant_id AND c.id=p.customer_id
                WHERE p.tenant_id=? AND p.kind='CAKE' AND p.status='OPEN' AND c.phone IS NOT NULL
                ORDER BY p.created_at DESC,p.id LIMIT 20""", tenant);
        for (var p : mobile(confirmed))
            messages.addAll(pickup(tenant, p, NotificationEvent.CAKE_ORDER_CONFIRMED, "confirmed"));
        var ready = s.list("""
                SELECT p.id,p.number,p.customer_id,p.pickup_at,p.quoted_total,p.advance_amount,c.name AS customer,c.phone
                FROM pos_pickup_orders p JOIN partners c ON c.tenant_id=p.tenant_id AND c.id=p.customer_id
                WHERE p.tenant_id=? AND p.kind='CAKE' AND p.status='OPEN' AND p.cake_stage='READY' AND c.phone IS NOT NULL
                ORDER BY p.pickup_at,p.id LIMIT 20""", tenant);
        for (var p : mobile(ready)) messages.addAll(pickup(tenant, p, NotificationEvent.CAKE_ORDER_READY, "ready"));
        LocalDate yesterday = Store.today().minusDays(1);
        for (var m : daily.summary(tenant, yesterday, "summary:" + yesterday, null))
            if ("QUEUED".equals(m.get("status"))) messages.add((String) m.get("id"));
        int sent = 0;
        for (String id : messages) {
            sender.send(tenant, id);
            sent++;
        }
        return sent;
    }

    /** The first order whose customer has a mobile: the guest house's landline (or a day-rollover booking) gets none. */
    private static List<Map<String, Object>> mobile(List<Map<String, Object>> orders) {
        return orders.stream()
                .filter(p -> Addresses.messageable(Addresses.phone(str(p, "phone"))))
                .limit(1)
                .toList();
    }

    private List<String> pickup(String tenant, Map<String, Object> p, NotificationEvent event, String occurrence) {
        var out = new ArrayList<String>();
        var values = NotificationHooks.pickupValues(p);
        for (Channel channel : EVENTS.get(event).stream().map(Channel::valueOf).toList()) {
            var m = queue.enqueue(
                    tenant,
                    new NotificationQueue.Request(
                            event,
                            channel,
                            str(p, "phone"),
                            str(p, "customer_id"),
                            null,
                            values,
                            "POS_PICKUP",
                            str(p, "id"),
                            str(p, "number"),
                            "pickup:" + p.get("id") + ":" + occurrence,
                            null));
            if ("QUEUED".equals(m.get("status"))) out.add((String) m.get("id"));
        }
        return out;
    }
}
