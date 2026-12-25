package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.notifications.NotificationCommands;
import lk.dexlanka.erp.notifications.NotificationTestSupport;
import lk.dexlanka.erp.outbox.OutboxEvent;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * V124 hooks on the till's events: a cake order's confirmation and "ready" messages go out once per channel through
 * the outbox, however often the event is delivered; the till's digital receipt goes to the number the customer gives,
 * only when the workspace switched it on, and only for the cashier's own sale.
 */
class PosNotificationTest extends PosTestSupport {
    private static final String EVENTS = "/api/admin/notifications/events/";

    @Autowired
    ApplicationContext context;

    private String customer(String phone) {
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type,phone) VALUES(?,?,'Nethmi Perera','CUSTOMER',?)",
                customer,
                t.id(),
                phone);
        return customer;
    }

    private long messages(String event) {
        return count("SELECT COUNT(*) FROM notification_messages WHERE tenant_id=? AND event_key=?", t.id(), event);
    }

    @Test
    void cakeOrderMessagesGoOutOncePerChannelThroughTheOutbox() throws Exception {
        NotificationTestSupport.register(context);
        ok(admin, EVENTS + "CAKE_ORDER_CONFIRMED", new NotificationCommands.SaveEvent(List.of("SMS")));
        ok(admin, EVENTS + "CAKE_ORDER_READY", new NotificationCommands.SaveEvent(List.of("SMS", "WHATSAPP")));
        lot(bottle, "2", "12", null);
        String day = Store.today().plusDays(1).toString();
        var cart = cart(customer("077 123 4567"), line(bottle, "2"));
        var total = quote(cashier, cart);
        var booking = new PosCommands.BookPickup(
                session,
                "CAKE",
                day + "T16:00",
                "Birthday order",
                bd("5"),
                total,
                cart,
                null,
                new PosCommands.CakeDetails("Birthday", day + "T09:00", "Pink", "Vanilla", "1 kg", null, null),
                null);
        var pickup = ok(cashier, "/api/pos/pickups", booking);
        String id = str(pickup, "id");
        String number = str(pickup, "number");
        String production = "/api/pos/pickups/" + id + "/production";
        ok(manager, production, Map.of("expectedVersion", 0, "fulfilmentStatus", "IN_PRODUCTION", "reason", "Started"));
        ok(manager, production, Map.of("expectedVersion", 1, "fulfilmentStatus", "READY", "reason", "Boxed"));

        assertThat(NotificationTestSupport.deliver(
                        context,
                        () -> count(
                                        "SELECT COUNT(*) FROM notification_messages WHERE tenant_id=? AND status='SENT'",
                                        t.id())
                                == 3))
                .isTrue();
        assertThat(messages("CAKE_ORDER_CONFIRMED")).isEqualTo(1);
        assertThat(messages("CAKE_ORDER_READY")).isEqualTo(2);
        var inbox = rows(
                "SELECT i.channel,i.recipient,i.body,m.event_key FROM notification_dev_inbox i JOIN notification_messages m ON m.id=i.message_id WHERE i.tenant_id=? ORDER BY m.event_key,i.channel",
                t.id());
        assertThat(inbox).hasSize(3).allSatisfy(m -> assertThat(m).containsEntry("recipient", "+94771234567"));
        assertThat(str(inbox.getFirst(), "body"))
                .contains(number)
                .contains("Deposit received Rs. 5.00, balance Rs. "
                        + NotificationTestSupport.money(total.subtract(bd("5"))))
                .contains("4:00 PM");
        assertThat(str(inbox.get(1), "body")).contains("your cake " + number + " is ready for pickup");

        // A second delivery of each event (an outbox replay) sends nothing more.
        var json = new ObjectMapper();
        for (var e : rows(
                "SELECT id,tenant_id,event_type,reference,payload::text AS payload FROM outbox_events WHERE tenant_id=? AND event_type IN ('POS_PICKUP_BOOKED','POS_CAKE_PRODUCTION_UPDATED')",
                t.id()))
            NotificationTestSupport.replay(
                    context,
                    new OutboxEvent(
                            str(e, "id"),
                            str(e, "tenant_id"),
                            str(e, "event_type"),
                            str(e, "reference"),
                            json.readTree(str(e, "payload")),
                            java.time.Instant.now()));
        assertThat(count("SELECT COUNT(*) FROM notification_messages WHERE tenant_id=?", t.id()))
                .isEqualTo(3);
    }

    @Test
    void eventsThatAreSwitchedOffSendNothing() throws Exception {
        NotificationTestSupport.register(context);
        lot(bottle, "2", "12", null);
        String day = Store.today().plusDays(1).toString();
        var cart = cart(customer("0771234567"), line(bottle, "1"));
        ok(
                cashier,
                "/api/pos/pickups",
                new PosCommands.BookPickup(
                        session,
                        "CAKE",
                        day + "T16:00",
                        "Anniversary",
                        bd("0"),
                        quote(cashier, cart),
                        cart,
                        null,
                        new PosCommands.CakeDetails("Birthday", day + "T09:00", "Pink", "Vanilla", "1 kg", null, null),
                        null));
        assertThat(NotificationTestSupport.deliver(
                        context,
                        () -> count(
                                        "SELECT COUNT(*) FROM outbox_deliveries d JOIN outbox_events e ON e.id=d.event_id WHERE e.tenant_id=? AND d.consumer_key='NOTIFICATIONS' AND d.delivered_at IS NOT NULL",
                                        t.id())
                                >= 1))
                .isTrue();
        assertThat(count("SELECT COUNT(*) FROM notification_messages WHERE tenant_id=?", t.id()))
                .isZero();
    }

    @Test
    void anOfflineSaleSyncedLaterSendsNoReceiptUnlessTheCashierGivesANumber() throws Exception {
        NotificationTestSupport.register(context);
        ok(admin, EVENTS + "POS_RECEIPT", new NotificationCommands.SaveEvent(List.of("SMS", "WHATSAPP")));
        lot(bottle, "100", "12", null);
        String device = "device-notify-0001";
        String block =
                str(ok(cashier, "/api/pos/offline/blocks", new PosOfflineCommands.Block(register, device)), "id");
        var offline = new PosOfflineCommands.Sale(
                register,
                session,
                block,
                device,
                1L,
                "FC-O-000001",
                PosOfflineTest.now(),
                "pack-v1",
                cart(null, line(bottle, "2")),
                List.of(bd("30")),
                List.of(cash("100")),
                bd("60"));
        // The till syncs, the reply is lost, and it sends the same sale again with the same key.
        var imported = json(command(cashier, "/api/pos/offline/sales", offline, "offline-notify-0001")
                .andExpect(status().isOk()));
        assertThat(json(command(cashier, "/api/pos/offline/sales", offline, "offline-notify-0001")
                        .andExpect(status().isOk())))
                .isEqualTo(imported);
        assertThat(imported).containsEntry("status", "POSTED");
        String sale = str(imported, "sale_id");
        // The import completes one sale (audited once, also when re-sent); the notifications consumer does not take
        // sale
        // events, so a relay delivers nothing.
        assertThat(count(
                        "SELECT COUNT(*) FROM outbox_events WHERE tenant_id=? AND event_type='POS_SALE_COMPLETED'",
                        t.id()))
                .isEqualTo(1);
        NotificationTestSupport.deliver(context, () -> true);
        assertThat(count(
                        "SELECT COUNT(*) FROM outbox_deliveries d JOIN outbox_events e ON e.id=d.event_id WHERE e.tenant_id=? AND d.consumer_key='NOTIFICATIONS'",
                        t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM notification_messages WHERE tenant_id=?", t.id()))
                .as("an imported offline sale sends nothing by itself")
                .isZero();

        // Once synced, the cashier may still send it to a number the customer gives, once.
        String path = "/api/pos/sales/" + sale + "/send-receipt";
        post(cashier, path, new NotificationCommands.SendReceipt("SMS", "", null))
                .andExpect(status().isBadRequest());
        var sms = new NotificationCommands.SendReceipt("SMS", "0771234567", null);
        var sent = ok(cashier, path, sms);
        assertThat(sent).containsEntry("status", "QUEUED").containsEntry("duplicate", false);
        assertThat(ok(cashier, path, sms)).containsEntry("id", sent.get("id")).containsEntry("duplicate", true);
        assertThat(count("SELECT COUNT(*) FROM notification_messages WHERE tenant_id=? AND source_id=?", t.id(), sale))
                .isEqualTo(1);
    }

    @Test
    void theTillSendsADigitalReceiptOnlyWhenSwitchedOnAndOnlyForTheCashiersOwnSale() throws Exception {
        lot(bottle, "5", "12", null);
        var cart = cart(null, line(bottle, "2"));
        var receipt = sell(cart, total -> List.of(cash(total.toPlainString())));
        String sale = str(sale(receipt), "id");
        String path = "/api/pos/sales/" + sale + "/send-receipt";
        var sms = new NotificationCommands.SendReceipt("SMS", "077 123 4567", null);

        assertThat(get(cashier, "/api/pos/sales/" + sale + "/receipt-messages").get("channels"))
                .asList()
                .isEmpty();
        post(cashier, path, sms).andExpect(status().isConflict());

        ok(admin, EVENTS + "POS_RECEIPT", new NotificationCommands.SaveEvent(List.of("SMS")));
        assertThat(get(cashier, "/api/pos/sales/" + sale + "/receipt-messages").get("channels"))
                .asList()
                .containsExactly("SMS");
        post(cashier, path, new NotificationCommands.SendReceipt("WHATSAPP", "0771234567", null))
                .andExpect(status().isConflict());
        post(cashier, path, new NotificationCommands.SendReceipt("SMS", "011 234 5678", null))
                .andExpect(status().isConflict());
        var other = createUser(t.id(), "CASHIER");
        post(other, path, sms).andExpect(status().isNotFound());
        post(finance, path, sms).andExpect(status().isForbidden());

        var sent = ok(cashier, path, sms);
        assertThat(sent).containsEntry("status", "QUEUED").containsEntry("recipient", "+9477•••567");
        var again = ok(cashier, path, sms);
        assertThat(again).containsEntry("id", sent.get("id")).containsEntry("duplicate", true);
        assertThat(count(
                        "SELECT COUNT(*) FROM notification_messages WHERE tenant_id=? AND event_key='POS_RECEIPT'",
                        t.id()))
                .isEqualTo(1);
        update(
                "UPDATE background_jobs SET next_action_at=now() + interval '1 hour' WHERE tenant_id=? AND kind='NOTIFY_SEND' AND status='QUEUED'",
                t.id());
        NotificationTestSupport.send(context, t.id(), str(sent, "id"));
        String body = str(row("SELECT body FROM notification_dev_inbox WHERE tenant_id=?", t.id()), "body");
        assertThat(body)
                .contains(str(sale(receipt), "number"))
                .contains("2 x 500ml bottle")
                .contains("Total Rs.");
        assertThat(list(get(manager, "/api/pos/sales/" + sale + "/receipt-messages"), "items"))
                .singleElement()
                .satisfies(m -> assertThat(m).containsEntry("status", "SENT"));
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='POS_RECEIPT_SENT'", t.id()))
                .isEqualTo(1);
    }
}
