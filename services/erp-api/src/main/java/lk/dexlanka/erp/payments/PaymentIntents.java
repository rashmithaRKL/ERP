package lk.dexlanka.erp.payments;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.receivables.OnlineReceipts;
import lk.dexlanka.erp.receivables.ReceiptService;
import lk.dexlanka.erp.receivables.ReceivablesCommands;
import lk.dexlanka.erp.receivables.RefundService;
import lk.dexlanka.erp.receivables.SettlementCommands;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V127 payment intents (MB-27d): one row per online (PayHere) or QR (LankaQR) payment. This class holds the staff
 * commands on PayHere links (a cake-order deposit, a cash-on-delivery order paid ahead, a customer invoice), the
 * provider's state changes ({@link #apply}, reached only through a verified notification), refunds recorded after they
 * were made in the provider's portal, and payouts. LankaQR intents follow their V118 bank transfer in the database
 * (V127 triggers).
 *
 * <p>The ledger moves only when an intent succeeds: a customer receipt into {@value #CLEARING} (Dr clearing / Cr the
 * invoice or CUSTOMER_ADVANCES), which a deposit then holds as the order's advance; a payout moves the clearing account
 * to the bank less the provider's fee. Every state change is an {@code payment_intent_events} row and an audit event.
 */
@Service
public class PaymentIntents {
    static final String CLEARING = "ONLINE_PAYMENT_CLEARING";
    static final String FEES = "PAYMENT_PROVIDER_FEES";
    /** Who may send a deposit link: the till roles and Finance. */
    static final String[] LINK_ROLES = {"SALES", "CASHIER", "FINANCE"};
    /** Who may send an invoice link. */
    static final String[] INVOICE_ROLES = {"SALES", "FINANCE"};
    /** PayHere's currencies. */
    static final Set<String> CURRENCIES = Set.of("LKR", "USD", "GBP", "EUR", "AUD");
    /** PayHere payment methods recorded on the receipt as a card payment. */
    static final Set<String> CARD_METHODS = Set.of("VISA", "MASTER", "MASTERCARD", "AMEX", "DISCOVER", "DINERS", "JCB");
    /** An open link (a new one is refused while one is open for the same order or invoice). */
    static final String OPEN = "('CREATED','PENDING','FAILED')";

    private final Store s;
    private final PayHere payhere;
    private final PaymentLinks links;
    private final PaymentSettings settings;
    private final RefundService refunds;
    private final ReceiptService receipts;
    private final ObjectProvider<PortalDeposits> portal;

    PaymentIntents(
            Store s,
            PayHere payhere,
            PaymentLinks links,
            PaymentSettings settings,
            RefundService refunds,
            ReceiptService receipts,
            ObjectProvider<PortalDeposits> portal) {
        this.s = s;
        this.payhere = payhere;
        this.links = links;
        this.settings = settings;
        this.refunds = refunds;
        this.receipts = receipts;
        this.portal = portal;
    }

    // ------------------------------------------------------------------ links

    /** "Pay deposit online": a link for an open cake order or booking that has no advance yet. */
    @Transactional
    public Map<String, Object> depositLink(Actor a, PaymentsCommands.DepositLink c, String key) {
        a.allow(LINK_ROLES);
        var result = s.once(a, key, "payment-deposit-link:" + c.pickupId(), c, () -> {
            var config = online(a);
            var p = s.one("""
                    SELECT p.*,(p.expires_at IS NOT NULL AND p.expires_at<=(clock_timestamp() AT TIME ZONE 'Asia/Colombo'))
                               AS deadline_reached,
                           EXISTS (SELECT 1 FROM pos_cod_events e WHERE e.tenant_id=p.tenant_id AND e.delivery_id=p.cod_delivery_id)
                               AS dispatched
                    FROM pos_pickup_orders p WHERE p.tenant_id=? AND p.id=? FOR UPDATE""", a.tenant(), c.pickupId());
            String number = str(p, "number");
            require(
                    "OPEN".equals(p.get("status")) && !Boolean.TRUE.equals(p.get("deadline_reached")),
                    "Order " + number + " is no longer open");
            require(
                    dec(p.get("advance_amount")).signum() == 0,
                    "Order " + number + " already has its advance; take the balance at collection");
            require(
                    !Boolean.TRUE.equals(p.get("dispatched")),
                    "Order " + number + " is out for delivery; the courier collects the balance");
            require(
                    !s.list("""
                            SELECT 1 FROM pos_payment_methods WHERE tenant_id=? AND type='STORE_CREDIT' AND active""", a.tenant()).isEmpty(),
                    "Enable the store credit payment method to take or apply a deposit");
            expireStale(a, "pickup_id", c.pickupId());
            requireNoOpen(a, "pickup_id", c.pickupId(), "order " + number);
            BigDecimal total = dec(p.get("quoted_total"));
            BigDecimal amount;
            if (c.amount() != null) amount = c.amount();
            else if (p.get("cod_delivery_id") != null) amount = total;
            else
                amount = total.multiply(dec(config.get("deposit_percent")))
                        .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
            amount = amount.setScale(2, RoundingMode.HALF_UP);
            require(amount.signum() > 0, "The deposit must be above zero");
            require(
                    amount.compareTo(total) <= 0,
                    "The deposit cannot be more than the order total (" + rs(total) + ")");
            String kind = p.get("cod_delivery_id") != null ? "Payment" : "Deposit";
            return issue(
                    a,
                    config,
                    "DEPOSIT",
                    "pickup_id",
                    c.pickupId(),
                    str(p, "customer_id"),
                    amount,
                    number,
                    kind + " for order " + number);
        });
        return withLink(a, result);
    }

    /** Pay-by-link for a posted customer invoice (its open amount by default). */
    @Transactional
    public Map<String, Object> invoiceLink(Actor a, PaymentsCommands.InvoiceLink c, String key) {
        a.allow(INVOICE_ROLES);
        var result = s.once(a, key, "payment-invoice-link:" + c.invoiceId(), c, () -> {
            var config = online(a);
            var inv = s.one("""
                    SELECT id,number,customer_id,status,open_amount FROM customer_invoices
                    WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=? FOR UPDATE""", a.tenant(), c.invoiceId());
            String number = str(inv, "number");
            BigDecimal open = dec(inv.get("open_amount")).setScale(2, RoundingMode.HALF_UP);
            require(
                    Set.of("POSTED", "PARTLY_PAID").contains(str(inv, "status")) && open.signum() > 0,
                    "Invoice " + number + " has nothing left to pay");
            expireStale(a, "invoice_id", c.invoiceId());
            requireNoOpen(a, "invoice_id", c.invoiceId(), "invoice " + number);
            BigDecimal amount = c.amount() == null ? open : c.amount().setScale(2, RoundingMode.HALF_UP);
            require(amount.compareTo(open) <= 0, "The amount cannot be more than the invoice's open " + rs(open));
            return issue(
                    a,
                    config,
                    "INVOICE",
                    "invoice_id",
                    c.invoiceId(),
                    str(inv, "customer_id"),
                    amount,
                    number,
                    "Invoice " + number);
        });
        return withLink(a, result);
    }

    /** A fresh link for an open intent (the previous one stops working) with a new validity period. */
    @Transactional
    public Map<String, Object> renew(Actor a, String id, String key) {
        a.allow(LINK_ROLES);
        var result = s.once(a, key, "payment-link-renew:" + id, Map.of("id", id), () -> {
            var config = online(a);
            var i = locked(a, id);
            require("PAYHERE".equals(i.get("provider")), "Only an online payment has a link");
            require(
                    Set.of("CREATED", "FAILED").contains(str(i, "status")),
                    "Payment " + i.get("number") + " is " + str(i, "status").toLowerCase(Locale.ROOT)
                            + "; its link cannot be renewed");
            int version = ((Number) i.get("link_version")).intValue() + 1;
            int hours = ((Number) config.get("link_valid_hours")).intValue();
            s.db().update("""
                    UPDATE payment_intents SET link_version=?,token_hash=?,
                        expires_at=clock_timestamp()+make_interval(hours => ?)
                    WHERE tenant_id=? AND id=?""", version, PaymentLinks.hash(links.token(id, version)), hours, a.tenant(), id);
            event(
                    a,
                    id,
                    "COMMAND",
                    "NOTED",
                    str(i, "status"),
                    null,
                    null,
                    null,
                    dec(i.get("amount")),
                    "New link issued (valid " + hours + " hours); the previous link no longer works");
            s.audit(
                    a,
                    "PAYMENT_LINK_RENEWED",
                    str(i, "number"),
                    "New payment link for " + rs(dec(i.get("amount"))) + ", valid " + hours + " hours",
                    "PAYMENT_INTENT",
                    id);
            return Map.of("id", id);
        });
        return withLink(a, result);
    }

    /** Closes an open link: the intent becomes EXPIRED (a payment the provider confirms later is still recorded). */
    @Transactional
    public Map<String, Object> cancel(Actor a, String id, PaymentsCommands.CancelLink c, String key) {
        a.allow(LINK_ROLES);
        return s.once(a, key, "payment-link-cancel:" + id, c, () -> {
            var i = locked(a, id);
            require("PAYHERE".equals(i.get("provider")), "A LankaQR payment follows its bank transfer");
            require(
                    Set.of("CREATED", "FAILED").contains(str(i, "status")),
                    "Payment " + i.get("number") + " is " + str(i, "status").toLowerCase(Locale.ROOT)
                            + (("PENDING".equals(i.get("status")))
                                    ? " at the provider; wait for its result"
                                    : "; there is no open link to cancel"));
            s.db().update(
                            "UPDATE payment_intents SET status='EXPIRED',status_note=? WHERE tenant_id=? AND id=?",
                            c.reason().strip(),
                            a.tenant(),
                            id);
            event(
                    a,
                    id,
                    "COMMAND",
                    "CHANGED",
                    str(i, "status"),
                    "EXPIRED",
                    null,
                    null,
                    null,
                    "Link cancelled: " + c.reason().strip());
            s.audit(a, "PAYMENT_LINK_CANCELLED", str(i, "number"), c.reason().strip(), "PAYMENT_INTENT", id);
            return Map.of("id", id, "status", "EXPIRED");
        });
    }

    /**
     * The customer's link of an open PayHere intent (for staff to copy or send again, and for a notification sender);
     * null when the intent has no open link.
     */
    @Transactional(readOnly = true)
    public String link(Actor a, String id) {
        a.allow(LINK_ROLES);
        var i = s.one(
                "SELECT provider,status,link_version,expires_at>clock_timestamp() AS valid FROM payment_intents WHERE tenant_id=? AND in_company(payment_intents.company_id) AND id=?",
                a.tenant(),
                id);
        if (!"PAYHERE".equals(i.get("provider"))
                || !Set.of("CREATED", "PENDING", "FAILED").contains(str(i, "status"))
                || !Boolean.TRUE.equals(i.get("valid"))) return null;
        return links.url(links.token(id, ((Number) i.get("link_version")).intValue()));
    }

    /**
     * V131: the PayHere link of an accepted online cake request's deposit, asked from the customer's status page. The
     * cake portal has checked the request (its own transaction, tenant lock held); {@code a} acts for the user who
     * accepted it. An open link is returned again; a lapsed one is expired first.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<String, Object> portalDepositLink(
            Actor a, String requestId, String customerId, BigDecimal amount, String requestNumber) {
        var config = online(a);
        expireStale(a, "portal_request_id", requestId);
        var open = s.list(
                "SELECT id FROM payment_intents WHERE tenant_id=? AND in_company(payment_intents.company_id)"
                        + " AND portal_request_id=? AND status IN " + OPEN,
                a.tenant(),
                requestId);
        Map<String, Object> result = open.isEmpty()
                ? issue(
                        a,
                        config,
                        "PORTAL_DEPOSIT",
                        "portal_request_id",
                        requestId,
                        customerId,
                        amount,
                        requestNumber,
                        "Online cake request " + requestNumber + " deposit")
                : reissued(a, str(open.getFirst(), "id"));
        return withLink(a, result);
    }

    /** An open intent in the shape {@link #issue} returns, marked {@code reused}. */
    private Map<String, Object> reissued(Actor a, String id) {
        var i = s.one(
                "SELECT id,number,amount,currency,status FROM payment_intents WHERE tenant_id=? AND in_company(payment_intents.company_id) AND id=?",
                a.tenant(),
                id);
        var out = new LinkedHashMap<String, Object>(i);
        out.put("sandbox", payhere.sandbox());
        out.put("reused", true);
        return out;
    }

    /** V131: whether PayHere links can be issued now (links on in Administration → Payments, PayHere configured). */
    public boolean onlineReady(Actor a) {
        return Boolean.TRUE.equals(settings.row(a).get("online_enabled")) && payhere.configured();
    }

    /**
     * V131: closes the open links of a cancelled or declined cake request (a payment PayHere confirms later is still
     * recorded, kept as the customer's credit and flagged).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void closePortalLinks(Actor a, String requestId, String reason) {
        for (var r : s.list(
                "SELECT id,number,status FROM payment_intents WHERE tenant_id=? AND in_company(payment_intents.company_id)"
                        + " AND portal_request_id=? AND status IN ('CREATED','FAILED') FOR UPDATE",
                a.tenant(),
                requestId)) {
            s.db().update(
                            "UPDATE payment_intents SET status='EXPIRED',status_note=? WHERE tenant_id=? AND id=?",
                            reason,
                            a.tenant(),
                            r.get("id"));
            event(a, str(r, "id"), "COMMAND", "CHANGED", str(r, "status"), "EXPIRED", null, null, null, reason);
            s.audit(a, "PAYMENT_LINK_CANCELLED", str(r, "number"), reason, "PAYMENT_INTENT", str(r, "id"));
        }
    }

    private Map<String, Object> issue(
            Actor a,
            Map<String, Object> config,
            String purpose,
            String column,
            String target,
            String customer,
            BigDecimal amount,
            String document,
            String description) {
        require(customer != null, "A payment link needs a named customer");
        String currency = str(s.one("SELECT currency FROM tenants WHERE id=?", a.tenant()), "currency");
        require(CURRENCIES.contains(currency), "PayHere does not take payments in " + currency);
        String id = Store.id();
        int hours = ((Number) config.get("link_valid_hours")).intValue();
        String number = number(a);
        s.db().update(
                        "INSERT INTO payment_intents(id,tenant_id,number,provider,purpose," + column
                                + ",customer_id,amount,currency,reference,token_hash,expires_at,created_by)"
                                + " VALUES(?,?,?,'PAYHERE',?,?,?,?,?,?,?,clock_timestamp()+make_interval(hours => ?),?)",
                        id,
                        a.tenant(),
                        number,
                        purpose,
                        target,
                        customer,
                        amount,
                        currency,
                        document,
                        PaymentLinks.hash(links.token(id, 1)),
                        hours,
                        a.id());
        event(
                a,
                id,
                "COMMAND",
                "CHANGED",
                null,
                "CREATED",
                null,
                null,
                amount,
                description + ": link issued for " + rs(amount) + ", valid " + hours + " hours");
        // The outbox event (V124 notifications) carries the intent, never the link: a sender asks link() for it.
        s.audit(
                a,
                "PAYMENT_LINK_ISSUED",
                number,
                description + ": " + rs(amount) + " by PayHere" + (payhere.sandbox() ? " (sandbox)" : ""),
                "PAYMENT_INTENT",
                id);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("number", number);
        out.put("amount", amount);
        out.put("currency", currency);
        out.put("status", "CREATED");
        out.put("sandbox", payhere.sandbox());
        return out;
    }

    /** Adds the link (derived again, never stored) to a command's stored result. */
    private Map<String, Object> withLink(Actor a, Map<String, Object> result) {
        var out = new LinkedHashMap<String, Object>(result);
        String id = str(result, "id");
        var i = s.one(
                "SELECT link_version FROM payment_intents WHERE tenant_id=? AND in_company(payment_intents.company_id) AND id=?",
                a.tenant(),
                id);
        out.put("link", links.url(links.token(id, ((Number) i.get("link_version")).intValue())));
        return out;
    }

    /** The workspace's settings, refusing when links are off or the provider is not configured. */
    private Map<String, Object> online(Actor a) {
        var config = settings.row(a);
        require(
                Boolean.TRUE.equals(config.get("online_enabled")),
                "Online payment links are off (Administration → Payments)");
        require(
                payhere.configured(),
                "PayHere is not configured on this server (PAYHERE_MERCHANT_ID, PAYHERE_MERCHANT_SECRET,"
                        + " PAYHERE_MODE)");
        return config;
    }

    /** Open links past their validity become EXPIRED (they are shown as expired before that anyway). */
    private void expireStale(Actor a, String column, String target) {
        for (var r : s.list(
                "SELECT id,status FROM payment_intents WHERE tenant_id=? AND in_company(payment_intents.company_id) AND "
                        + column + "=? AND status IN ('CREATED','FAILED')"
                        + " AND expires_at<=clock_timestamp() FOR UPDATE",
                a.tenant(),
                target)) {
            s.db().update(
                            "UPDATE payment_intents SET status='EXPIRED',status_note='Link expired' WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            r.get("id"));
            event(a, str(r, "id"), "COMMAND", "CHANGED", str(r, "status"), "EXPIRED", null, null, null, "Link expired");
        }
    }

    private void requireNoOpen(Actor a, String column, String target, String what) {
        var open = s.list(
                "SELECT number,status FROM payment_intents WHERE tenant_id=? AND in_company(payment_intents.company_id) AND "
                        + column + "=? AND status IN " + OPEN,
                a.tenant(),
                target);
        require(
                open.isEmpty(),
                open.isEmpty()
                        ? ""
                        : "Payment " + open.getFirst().get("number") + " is already open for " + what
                                + "; copy its link or cancel it first");
    }

    private String number(Actor a) {
        for (int attempt = 0; attempt < 5; attempt++) {
            String candidate = s.number(a, "PAY");
            if (s.list("SELECT 1 FROM payment_intents WHERE tenant_id=? AND number=?", a.tenant(), candidate)
                    .isEmpty()) return candidate;
        }
        throw new IllegalStateException("Could not allocate a payment number");
    }

    // ------------------------------------------------------------------ the provider's word

    /** What a verified notification did. */
    record Applied(String outcome, String status, String detail) {}

    /**
     * Applies a verified provider notification to its intent (the caller runs it in the intent's workspace, in one
     * transaction). Idempotent on the provider's event key (payment id and status): a duplicate changes nothing.
     * Tolerates out-of-order delivery: a pending or failed report after a success, or anything after a refund, is
     * recorded as IGNORED; a success after a failure or the link's expiry is accepted (the money was taken). An amount or
     * currency other than the intent's is REJECTED and flagged; nothing is posted.
     */
    Applied apply(String tenant, PaymentProvider.Notification n) {
        var probe = s.list(
                "SELECT company_id,created_by FROM payment_intents WHERE tenant_id=? AND id=? AND provider=?",
                tenant,
                n.orderId(),
                payhere.code());
        if (probe.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown order");
        var a = new Actor(
                str(probe.getFirst(), "created_by"),
                tenant,
                "",
                "PayHere notification",
                Store.SYSTEM,
                str(probe.getFirst(), "company_id"));
        s.lock(a);
        var i = s.one(
                "SELECT * FROM payment_intents WHERE tenant_id=? AND in_company(payment_intents.company_id) AND id=? FOR UPDATE",
                tenant,
                n.orderId());
        String id = str(i, "id");
        String number = str(i, "number");
        String eventKey = payhere.code() + ":" + n.paymentId() + ":" + n.status();
        if (!s.list("SELECT 1 FROM payment_intent_events WHERE tenant_id=? AND provider_event_key=?", tenant, eventKey)
                .isEmpty()) return new Applied("DUPLICATE", str(i, "status"), "Already processed");
        String from = str(i, "status");
        BigDecimal amount = dec(i.get("amount")).setScale(2, RoundingMode.HALF_UP);
        BigDecimal reported = n.amountValue().setScale(2, RoundingMode.HALF_UP);
        String label = "PayHere " + statusName(n.status()) + " (payment " + n.paymentId()
                + (n.method() == null ? "" : ", " + n.method()) + ")";

        if (!n.currency().equals(i.get("currency")) || reported.compareTo(amount) != 0) {
            providerEvent(
                    a,
                    id,
                    "REJECTED",
                    from,
                    null,
                    eventKey,
                    n,
                    reported,
                    label + " reported " + n.currency() + " " + reported.toPlainString() + " for a payment of "
                            + i.get("currency") + " " + amount.toPlainString() + "; not applied");
            flag(a, i, "AMOUNT_MISMATCH");
            s.audit(
                    a,
                    "PAYMENT_NOTIFICATION_REJECTED",
                    number,
                    "Amount or currency mismatch: " + label,
                    "PAYMENT_INTENT",
                    id);
            return new Applied("REJECTED", from, "Amount or currency does not match the payment");
        }
        String known = str(i, "provider_payment_id");
        if (known != null
                && !known.equals(n.paymentId())
                && Set.of("SUCCEEDED", "REFUNDED").contains(from)) {
            boolean paid = "2".equals(n.status());
            providerEvent(
                    a,
                    id,
                    paid ? "REJECTED" : "IGNORED",
                    from,
                    null,
                    eventKey,
                    n,
                    reported,
                    label + " is a second payment for an order already paid by " + known
                            + (paid ? "; refund it in the PayHere portal" : ""));
            if (paid) {
                flag(a, i, "DUPLICATE_PAYMENT");
                s.audit(
                        a,
                        "PAYMENT_NOTIFICATION_REJECTED",
                        number,
                        "Second payment " + n.paymentId(),
                        "PAYMENT_INTENT",
                        id);
            }
            return new Applied(paid ? "REJECTED" : "IGNORED", from, "The order is already paid");
        }

        String to = switch (n.status()) {
            case "2" -> "SUCCEEDED";
            case "0" -> "PENDING";
            case "-1", "-2" -> "FAILED";
            default -> null; // -3 charged back, or a code PayHere adds later
        };
        if ("-3".equals(n.status()) && Set.of("SUCCEEDED").contains(from)) {
            providerEvent(
                    a,
                    id,
                    "IGNORED",
                    from,
                    null,
                    eventKey,
                    n,
                    reported,
                    label + ": record the refund here once it is settled with PayHere");
            flag(a, i, "CHARGEBACK");
            s.audit(a, "PAYMENT_CHARGEBACK", number, label, "PAYMENT_INTENT", id);
            return new Applied("IGNORED", from, "Charge-back flagged");
        }
        if (to == null || !allowed(from, to)) {
            providerEvent(
                    a,
                    id,
                    "IGNORED",
                    from,
                    null,
                    eventKey,
                    n,
                    reported,
                    label + " arrived after the payment was " + from.toLowerCase(Locale.ROOT) + "; nothing changed");
            return new Applied("IGNORED", from, "Nothing changed");
        }
        if (to.equals("SUCCEEDED")) {
            succeed(a, i, n, reported);
        } else {
            s.db().update(
                            "UPDATE payment_intents SET status=?,status_note=?,provider_payment_id=?,provider_method=? WHERE tenant_id=? AND id=?",
                            to,
                            n.message() == null || n.message().isBlank() ? null : n.message(),
                            n.paymentId(),
                            n.method(),
                            tenant,
                            id);
        }
        providerEvent(a, id, "CHANGED", from, to, eventKey, n, reported, label);
        String text = label + " · " + rs(amount) + (payhere.sandbox() ? " (sandbox)" : "");
        switch (to) {
            case "SUCCEEDED" -> s.audit(a, "PAYMENT_SUCCEEDED", number, text, "PAYMENT_INTENT", id);
            case "PENDING" -> s.audit(a, "PAYMENT_PENDING", number, text, "PAYMENT_INTENT", id);
            default -> s.audit(a, "PAYMENT_FAILED", number, text, "PAYMENT_INTENT", id);
        }
        return new Applied("CHANGED", to, label);
    }

    /** MB-27d transitions a provider report may make (the database trigger enforces the same table). */
    static boolean allowed(String from, String to) {
        return switch (from) {
            case "CREATED" -> Set.of("PENDING", "SUCCEEDED", "FAILED").contains(to);
            case "PENDING" -> Set.of("SUCCEEDED", "FAILED").contains(to);
            case "FAILED" -> Set.of("PENDING", "SUCCEEDED").contains(to);
            case "EXPIRED" -> to.equals("SUCCEEDED");
            default -> false;
        };
    }

    /**
     * SUCCEEDED: the receipt into the clearing account. A deposit becomes the order's advance while the order is still
     * open without one; otherwise (and for an invoice's surplus) it stays as the customer's credit, flagged.
     */
    private void succeed(Actor a, Map<String, Object> i, PaymentProvider.Notification n, BigDecimal amount) {
        String id = str(i, "id");
        LocalDate today = Store.today();
        String method = n.method() != null && CARD_METHODS.contains(n.method()) ? "CARD" : "OTHER";
        String reference = "PayHere " + n.paymentId();
        String attention = null;
        OnlineReceipts.Recorded receipt;
        if ("DEPOSIT".equals(i.get("purpose"))) {
            var p = s.one("""
                    SELECT p.id,p.number,p.status,p.advance_amount,p.quoted_total,
                           (p.expires_at IS NOT NULL AND p.expires_at<=(clock_timestamp() AT TIME ZONE 'Asia/Colombo'))
                               AS deadline_reached,
                           EXISTS (SELECT 1 FROM pos_cod_events e WHERE e.tenant_id=p.tenant_id AND e.delivery_id=p.cod_delivery_id)
                               AS dispatched
                    FROM pos_pickup_orders p WHERE p.tenant_id=? AND p.id=? FOR UPDATE""", a.tenant(), i.get("pickup_id"));
            boolean holds = "OPEN".equals(p.get("status"))
                    && !Boolean.TRUE.equals(p.get("deadline_reached"))
                    && !Boolean.TRUE.equals(p.get("dispatched"))
                    && dec(p.get("advance_amount")).signum() == 0
                    && amount.compareTo(dec(p.get("quoted_total"))) <= 0;
            receipt = OnlineReceipts.record(
                    s,
                    a,
                    str(i, "customer_id"),
                    amount,
                    today,
                    method,
                    CLEARING,
                    reference,
                    "Online deposit for order " + p.get("number") + " (" + i.get("number") + ")",
                    null);
            if (holds) s.db().update("""
                        UPDATE pos_pickup_orders SET advance_amount=?,advance_receipt_id=?,version=version+1
                        WHERE tenant_id=? AND id=? AND status='OPEN' AND advance_amount=0""", amount, receipt.id(), a.tenant(), p.get("id"));
            else attention = "ORDER_CLOSED";
        } else if ("PORTAL_DEPOSIT".equals(i.get("purpose"))) {
            // V131: the deposit of an online cake request books its cake order, which holds the receipt as its advance.
            receipt = OnlineReceipts.record(
                    s,
                    a,
                    str(i, "customer_id"),
                    amount,
                    today,
                    method,
                    CLEARING,
                    reference,
                    "Online deposit for cake request " + i.get("reference") + " (" + i.get("number") + ")",
                    null);
            if (!portal.getObject().confirm(a, str(i, "portal_request_id"), receipt.id(), amount, "PAYHERE"))
                attention = "ORDER_CLOSED";
        } else {
            receipt = OnlineReceipts.record(
                    s,
                    a,
                    str(i, "customer_id"),
                    amount,
                    today,
                    method,
                    CLEARING,
                    reference,
                    "Online payment " + i.get("number"),
                    str(i, "invoice_id"));
            if (receipt.allocated().compareTo(amount) < 0) attention = "ORDER_CLOSED";
        }
        s.db().update(
                        """
                UPDATE payment_intents SET status='SUCCEEDED',status_note=NULL,provider_payment_id=?,provider_method=?,
                    paid_amount=?,paid_currency=?,receipt_id=?,entry_id=?,succeeded_at=clock_timestamp(),
                    attention=COALESCE(?,attention)
                WHERE tenant_id=? AND id=?""",
                        n.paymentId(),
                        n.method(),
                        amount,
                        n.currency(),
                        receipt.id(),
                        receipt.entryId(),
                        attention,
                        a.tenant(),
                        id);
    }

    private void flag(Actor a, Map<String, Object> i, String attention) {
        if ("REFUNDED".equals(i.get("status"))) return;
        s.db().update(
                        "UPDATE payment_intents SET attention=? WHERE tenant_id=? AND id=?",
                        attention,
                        a.tenant(),
                        i.get("id"));
    }

    private void providerEvent(
            Actor a,
            String id,
            String outcome,
            String from,
            String to,
            String key,
            PaymentProvider.Notification n,
            BigDecimal amount,
            String detail) {
        s.db().update(
                        """
                        INSERT INTO payment_intent_events(id,tenant_id,intent_id,source,outcome,from_status,to_status,provider_event_key,
                            provider_status,amount,currency,detail,actor_id)
                        VALUES(?,?,?,'WEBHOOK',?,?,?,?,?,?,?,?,NULL)""",
                        Store.id(),
                        a.tenant(),
                        id,
                        outcome,
                        from,
                        to,
                        key,
                        n.status(),
                        amount,
                        n.currency(),
                        cut(detail));
    }

    void event(
            Actor a,
            String id,
            String source,
            String outcome,
            String from,
            String to,
            String providerStatus,
            String currency,
            BigDecimal amount,
            String detail) {
        s.db().update(
                        """
                        INSERT INTO payment_intent_events(id,tenant_id,intent_id,source,outcome,from_status,to_status,provider_status,
                            amount,currency,detail,actor_id)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
                        Store.id(),
                        a.tenant(),
                        id,
                        source,
                        outcome,
                        from,
                        to,
                        providerStatus,
                        amount,
                        currency,
                        cut(detail),
                        Store.SYSTEM.equals(a.role()) ? null : a.id());
    }

    // ------------------------------------------------------------------ refunds and payouts

    /**
     * Records a refund made in the PayHere portal (no call to PayHere). A deposit's advance is refunded through the
     * receivables refund (its order must be closed first, so the till's history stays whole); an invoice payment is
     * reversed (the invoice reopens). Both credit {@value #CLEARING}.
     */
    @Transactional
    public Map<String, Object> refund(Actor a, String id, PaymentsCommands.Refund c, String key) {
        a.allow("FINANCE");
        return s.once(a, key, "payment-refund:" + id, c, () -> {
            var i = locked(a, id);
            String number = str(i, "number");
            require("PAYHERE".equals(i.get("provider")), "A LankaQR payment is refunded through its bank transfer");
            require("SUCCEEDED".equals(i.get("status")), "Only a succeeded payment can be refunded");
            String receipt = str(i, "receipt_id");
            BigDecimal amount = dec(i.get("amount"));
            String today = Store.today().toString();
            String note = c.note().strip();
            if (OnlineReceipts.allocated(s, a, receipt)) {
                receipts.reverse(
                        a,
                        receipt,
                        new ReceivablesCommands.Reverse(
                                today, "PayHere refund " + c.reference().strip() + ": " + note),
                        "payrefund-" + id);
            } else {
                var open = s.list(
                        "SELECT number FROM pos_pickup_orders WHERE tenant_id=? AND advance_receipt_id=? AND status='OPEN'",
                        a.tenant(),
                        receipt);
                require(
                        open.isEmpty(),
                        open.isEmpty()
                                ? ""
                                : "Order " + open.getFirst().get("number")
                                        + " still holds this deposit; cancel the order first, then record the refund");
                require(
                        OnlineReceipts.refundable(s, a, receipt).compareTo(amount) >= 0,
                        "Part of this payment was already used on a sale; return the sale first");
                refunds.record(
                        a,
                        new SettlementCommands.Refund(
                                receipt,
                                today,
                                amount,
                                CARD_METHODS.contains(String.valueOf(i.get("provider_method"))) ? "CARD" : "OTHER",
                                CLEARING,
                                c.reference().strip(),
                                "PayHere refund of " + number + ": " + note),
                        "payrefund-" + id);
            }
            s.db().update("""
                    UPDATE payment_intents SET status='REFUNDED',refund_reference=?,refund_note=?,refunded_by=?,
                        refunded_at=clock_timestamp()
                    WHERE tenant_id=? AND id=?""", c.reference().strip(), note, a.id(), a.tenant(), id);
            event(
                    a,
                    id,
                    "COMMAND",
                    "CHANGED",
                    "SUCCEEDED",
                    "REFUNDED",
                    null,
                    str(i, "currency"),
                    amount,
                    "Refund " + c.reference().strip() + " recorded: " + note);
            s.audit(
                    a,
                    "PAYMENT_REFUND_RECORDED",
                    number,
                    rs(amount) + " refunded in the PayHere portal ("
                            + c.reference().strip() + "): " + note,
                    "PAYMENT_INTENT",
                    id);
            return Map.of("id", id, "status", "REFUNDED");
        });
    }

    /** A provider payout received in a bank account: Dr bank (net), Dr fees / Cr clearing (the intents' total). */
    @Transactional
    public Map<String, Object> payout(Actor a, PaymentsCommands.Payout c, String key) {
        a.allow("FINANCE");
        return s.once(a, key, "payment-payout", c, () -> {
            LocalDate date = LocalDate.parse(c.payoutDate());
            require(!date.isAfter(Store.today()), "A payout cannot be dated in the future");
            var bank = s.one("""
                    SELECT b.id,b.active,g.code FROM bank_accounts b
                    JOIN gl_accounts g ON g.tenant_id=b.tenant_id AND g.id=b.gl_account_id
                    WHERE b.tenant_id=? AND b.id=?""", a.tenant(), c.bankAccountId());
            require(Boolean.TRUE.equals(bank.get("active")), "The bank account is inactive");
            var ids = List.copyOf(new java.util.LinkedHashSet<>(c.intentIds()));
            BigDecimal gross = BigDecimal.ZERO;
            var numbers = new ArrayList<String>();
            for (String id : ids) {
                var i = locked(a, id);
                require(
                        "PAYHERE".equals(i.get("provider")) && "SUCCEEDED".equals(i.get("status")),
                        "Payment " + i.get("number") + " is not a succeeded online payment");
                require(i.get("payout_id") == null, "Payment " + i.get("number") + " is already in a payout");
                LocalDate paid = LocalDate.parse(str(
                        s.one(
                                "SELECT ((succeeded_at AT TIME ZONE 'Asia/Colombo')::date)::text AS d FROM payment_intents WHERE tenant_id=? AND in_company(payment_intents.company_id) AND id=?",
                                a.tenant(),
                                id),
                        "d"));
                require(!date.isBefore(paid), "Payment " + i.get("number") + " succeeded after " + date);
                gross = gross.add(dec(i.get("amount")));
                numbers.add(str(i, "number"));
            }
            BigDecimal net = c.net().setScale(2, RoundingMode.HALF_UP);
            gross = gross.setScale(2, RoundingMode.HALF_UP);
            require(
                    net.compareTo(gross) <= 0,
                    "The payout (" + rs(net) + ") is more than the payments (" + rs(gross) + ")");
            BigDecimal fees = gross.subtract(net);
            require(
                    s.list(
                                    "SELECT 1 FROM payment_payouts WHERE tenant_id=? AND provider='PAYHERE' AND upper(btrim(reference))=upper(btrim(?))",
                                    a.tenant(),
                                    c.reference())
                            .isEmpty(),
                    "Payout " + c.reference().strip() + " is already recorded");
            String id = Store.id();
            String number = s.number(a, "PPO");
            s.openPeriod(a, date);
            var lines = new ArrayList<Store.JournalLine>();
            lines.add(
                    new Store.JournalLine(str(bank, "code"), net, BigDecimal.ZERO, "PayHere payout " + c.reference()));
            if (fees.signum() > 0) lines.add(new Store.JournalLine(FEES, fees, BigDecimal.ZERO, "PayHere fees"));
            lines.add(new Store.JournalLine(CLEARING, BigDecimal.ZERO, gross, null));
            String entry =
                    s.journal(a, number, "PayHere payout " + c.reference().strip(), date, Store.SYSTEM, null, lines);
            s.db().update(
                            """
                            INSERT INTO payment_payouts(id,tenant_id,number,provider,payout_date,bank_account_id,bank_account_code,gross,
                                fees,net,reference,intents,entry_id,created_by)
                            VALUES(?,?,?,'PAYHERE',?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            number,
                            date,
                            c.bankAccountId(),
                            str(bank, "code"),
                            gross,
                            fees,
                            net,
                            c.reference().strip(),
                            ids.size(),
                            entry,
                            a.id());
            for (String intent : ids)
                s.db().update(
                                "UPDATE payment_intents SET payout_id=? WHERE tenant_id=? AND id=?",
                                id,
                                a.tenant(),
                                intent);
            s.audit(
                    a,
                    "PAYMENT_PAYOUT_RECORDED",
                    number,
                    "PayHere payout " + c.reference().strip() + ": " + rs(gross) + " less fees " + rs(fees) + " = "
                            + rs(net) + " (" + String.join(", ", numbers) + ")",
                    "PAYMENT_PAYOUT",
                    id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("gross", gross);
            out.put("fees", fees);
            out.put("net", net);
            out.put("entryId", entry);
            return out;
        });
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> locked(Actor a, String id) {
        return s.one(
                "SELECT * FROM payment_intents WHERE tenant_id=? AND in_company(payment_intents.company_id) AND id=? FOR UPDATE",
                a.tenant(),
                id);
    }

    static String statusName(String code) {
        return switch (code) {
            case "2" -> "success";
            case "0" -> "pending";
            case "-1" -> "cancelled";
            case "-2" -> "failed";
            case "-3" -> "charged back";
            default -> "status " + code;
        };
    }

    static String rs(BigDecimal v) {
        var f = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ROOT));
        return "Rs. " + f.format(v);
    }

    private static String cut(String v) {
        return v.length() <= 400 ? v : v.substring(0, 399) + "…";
    }
}
