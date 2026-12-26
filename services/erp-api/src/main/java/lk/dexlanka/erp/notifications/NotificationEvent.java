package lk.dexlanka.erp.notifications;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The events that send messages: who receives them, on which channels, and the variables their templates may use.
 * Customer events go to the customer's phone; the owner's summary to the workspace owner; the account e-mails (MB-2b)
 * to a user's address and are sensitive (their links are never kept in the log).
 */
public enum NotificationEvent {
    CAKE_ORDER_CONFIRMED(
            "Cake order confirmed",
            "When a cake order is booked at the till, with the deposit taken.",
            Audience.CUSTOMER,
            false,
            "shop",
            "customer",
            "order",
            "pickup_date",
            "pickup_time",
            "total",
            "deposit",
            "balance"),
    CAKE_ORDER_READY(
            "Cake ready for pickup",
            "When the bakery moves a cake order to Ready.",
            Audience.CUSTOMER,
            false,
            "shop",
            "customer",
            "order",
            "pickup_date",
            "pickup_time",
            "balance"),
    CAKE_PICKUP_REMINDER(
            "Pickup reminder (day before)",
            "The day before an open cake order's pickup, at the reminder time.",
            Audience.CUSTOMER,
            false,
            "shop",
            "customer",
            "order",
            "pickup_date",
            "pickup_time",
            "balance"),
    CAKE_REQUEST_RECEIVED(
            "Online cake request received",
            "When a customer sends a cake request from the shop's order page (V131), with their status link.",
            Audience.CUSTOMER,
            true,
            "shop",
            "customer",
            "order",
            "pickup_date",
            "pickup_time",
            "total",
            "link"),
    CAKE_REQUEST_ACCEPTED(
            "Online cake request accepted",
            "When the shop accepts an online cake request (or the customer accepts its proposed change): pay the deposit.",
            Audience.CUSTOMER,
            true,
            "shop",
            "customer",
            "order",
            "total",
            "deposit",
            "link"),
    CAKE_REQUEST_CHANGED(
            "Online cake request: change proposed",
            "When the shop proposes a new price or pickup date for an online cake request.",
            Audience.CUSTOMER,
            true,
            "shop",
            "customer",
            "order",
            "link"),
    CAKE_REQUEST_DECLINED(
            "Online cake request declined",
            "When the shop declines an online cake request, with its reason.",
            Audience.CUSTOMER,
            false,
            "shop",
            "customer",
            "order",
            "reason"),
    COD_DISPATCHED(
            "Delivery dispatched",
            "When a cash-on-delivery order is handed to the courier.",
            Audience.CUSTOMER,
            false,
            "shop",
            "customer",
            "order",
            "courier",
            "tracking",
            "amount_due"),
    COD_DELIVERED(
            "Delivery delivered",
            "When the courier confirms the delivery.",
            Audience.CUSTOMER,
            false,
            "shop",
            "customer",
            "order",
            "amount_due"),
    COD_FAILED(
            "Delivery failed",
            "When a delivery attempt fails.",
            Audience.CUSTOMER,
            false,
            "shop",
            "customer",
            "order",
            "courier"),
    TRANSFER_VERIFIED(
            "Bank transfer verified",
            "When finance matches the customer's bank transfer to the bank statement.",
            Audience.CUSTOMER,
            false,
            "shop",
            "customer",
            "receipt",
            "amount",
            "reference"),
    TRANSFER_REJECTED(
            "Bank transfer rejected",
            "When finance rejects a bank transfer taken at the till.",
            Audience.CUSTOMER,
            false,
            "shop",
            "customer",
            "receipt",
            "amount",
            "reference"),
    POS_RECEIPT(
            "Digital receipt",
            "When the cashier chooses Send receipt after a sale.",
            Audience.CUSTOMER,
            false,
            "shop",
            "receipt",
            "date",
            "lines",
            "items",
            "total",
            "paid",
            "change"),
    STOCK_EXPIRING(
            "Stock expiring soon",
            "When the morning expiry scan (V128) finds lots inside their alert window, to the owner's phone or e-mail.",
            Audience.OWNER,
            false,
            "shop",
            "date",
            "lots",
            "value",
            "products"),
    OWNER_DAILY_SUMMARY(
            "Owner's end-of-day summary",
            "Every day at the summary time, to the owner's phone or e-mail.",
            Audience.OWNER,
            false,
            "shop",
            "date",
            "sales",
            "receipts",
            "cash_difference",
            "low_stock",
            "cakes_tomorrow",
            "pending_transfers",
            "pending_amount"),
    OWNER_CAKE_REQUEST(
            "New online cake request",
            "When a customer sends a cake request from the order page (V131), to the owner's phone or e-mail.",
            Audience.OWNER,
            false,
            "shop",
            "order",
            "customer",
            "product",
            "pickup_date",
            "pickup_time",
            "total"),
    OWNER_SHOP_SERVER_OFFLINE(
            "Shop server offline",
            "When a shop server (V126) has not reached the cloud for three minutes, to the owner's phone or e-mail.",
            Audience.OWNER,
            false,
            "shop",
            "server",
            "since",
            "waiting"),
    ACCOUNT_ACTIVATION(
            "Account activation",
            "Activation link for a new account (MB-2b).",
            Audience.ACCOUNT,
            true,
            "name",
            "workspace",
            "link",
            "expires"),
    USER_INVITATION(
            "User invitation",
            "Invitation to join the workspace (MB-2b).",
            Audience.ACCOUNT,
            true,
            "name",
            "inviter",
            "workspace",
            "link",
            "expires"),
    PASSWORD_RESET(
            "Password reset",
            "Password reset link (MB-2b).",
            Audience.ACCOUNT,
            true,
            "name",
            "workspace",
            "link",
            "expires"),
    EMAIL_VERIFICATION(
            "E-mail verification",
            "Link to confirm a person's e-mail address (MB-2b).",
            Audience.ACCOUNT,
            true,
            "name",
            "workspace",
            "link",
            "expires"),
    TEST_MESSAGE("Test message", "Sent from Administration → Notifications.", Audience.TEST, false, "shop", "channel");

    /** Who receives an event's messages. */
    public enum Audience {
        CUSTOMER,
        OWNER,
        ACCOUNT,
        TEST
    }

    private final String label;
    private final String description;
    private final Audience audience;
    private final boolean sensitive;
    private final List<String> variables;

    NotificationEvent(String label, String description, Audience audience, boolean sensitive, String... variables) {
        this.label = label;
        this.description = description;
        this.audience = audience;
        this.sensitive = sensitive;
        this.variables = List.of(variables);
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }

    public Audience audience() {
        return audience;
    }

    /** The message carries a secret (an activation or reset link): its text is never shown in the log. */
    public boolean sensitive() {
        return sensitive;
    }

    public List<String> variables() {
        return variables;
    }

    /** The channels the event may use. */
    public Set<Channel> channels() {
        return switch (audience) {
            case CUSTOMER -> EnumSet.of(Channel.SMS, Channel.WHATSAPP);
            case OWNER, TEST -> EnumSet.allOf(Channel.class);
            case ACCOUNT -> EnumSet.of(Channel.EMAIL);
        };
    }

    /** The template formats the event needs: TEXT for SMS and WhatsApp, EMAIL for e-mail. */
    public Set<String> formats() {
        var formats = new java.util.LinkedHashSet<String>();
        for (Channel c : channels()) formats.add(c.format());
        return formats;
    }

    /** Events an administrator switches on and off (the account e-mails are sent by their own flows). */
    public boolean toggleable() {
        return audience == Audience.CUSTOMER || audience == Audience.OWNER;
    }

    static NotificationEvent of(String key) {
        try {
            return NotificationEvent.valueOf(key);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "Unknown notification event");
        }
    }

    /** Sample values for previews and test sends (fictional). */
    static final Map<String, String> SAMPLES = samples();

    private static Map<String, String> samples() {
        var m = new LinkedHashMap<String, String>();
        m.put("shop", "Choice Of Collection");
        m.put("customer", "Nethmi Perera");
        m.put("order", "CK-000123");
        m.put("pickup_date", "26 Dec 2026");
        m.put("pickup_time", "4:00 PM");
        m.put("total", "8,500.00");
        m.put("deposit", "3,000.00");
        m.put("balance", "5,500.00");
        m.put("courier", "Lanka Express (demo)");
        m.put("tracking", "LX-204511");
        m.put("amount_due", "4,250.00");
        m.put("amount", "6,000.00");
        m.put("reference", "CRB-1042");
        m.put("receipt", "FC-000231");
        m.put("date", "25 Dec 2026");
        m.put("lines", "1 x Chocolate cake 1kg, 6 x Fish bun");
        m.put("items", "7");
        m.put("paid", "5,000.00");
        m.put("change", "350.00");
        m.put("sales", "84,250.00");
        m.put("receipts", "96");
        m.put("cash_difference", "-150.00");
        m.put("low_stock", "4");
        m.put("cakes_tomorrow", "6");
        m.put("pending_transfers", "2");
        m.put("pending_amount", "12,400.00");
        m.put("server", "Front shop server");
        m.put("since", "25 Dec 2026, 2:05 PM");
        m.put("waiting", "12");
        m.put("name", "Kasun Silva");
        m.put("inviter", "Nimali Fernando");
        m.put("workspace", "Choice Of Collection");
        m.put("link", "https://erp.example.lk/activate#token=sample");
        m.put("expires", "26 Dec 2026, 2:05 PM");
        m.put("channel", "SMS");
        m.put("lots", "3");
        m.put("value", "4,200.00");
        m.put("products", "Fresh milk 1L, Yoghurt cup, Cream cheese");
        m.put("product", "Chocolate fudge cake, 1 kg");
        m.put("reason", "We are fully booked that day");
        return Map.copyOf(m);
    }
}
