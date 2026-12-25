package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.notifications.Addresses;
import lk.dexlanka.erp.notifications.Channel;
import lk.dexlanka.erp.notifications.NotificationCommands;
import lk.dexlanka.erp.notifications.NotificationEvent;
import lk.dexlanka.erp.notifications.NotificationQueue;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V124: the till's "Send receipt": a short text summary of a completed sale by SMS or WhatsApp to the phone number the
 * customer gives (the cashier who made the sale, SALES, ADMIN). One message per sale, channel and number; the same
 * number gets another only after the first failed. Off unless the workspace switched on the digital receipt. Nothing is
 * sent by a sale itself: no outbox hook listens to sales, so a V123 offline sale imported on sync (or imported again with
 * the same key) sends nothing until a cashier enters a number for it here.
 */
@Service
public class PosReceiptMessageService {
    private static final int SHOWN_LINES = 5;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final Store s;
    private final PosQuery query;
    private final NotificationQueue queue;

    PosReceiptMessageService(Store s, PosQuery query, NotificationQueue queue) {
        this.s = s;
        this.query = query;
        this.queue = queue;
    }

    @Transactional
    public Map<String, Object> send(Actor a, String saleId, NotificationCommands.SendReceipt c, String key) {
        a.allow(PosAccess.TILL);
        s.lock(a);
        var sale = query.sale(a, saleId);
        var channel = Channel.of(c.channel());
        require(channel.phone(), "Send a receipt by SMS or WhatsApp");
        require("COMPLETED".equals(sale.get("status")), "Receipt " + sale.get("number") + " was voided");
        String phone = Addresses.mobile(c.phone());
        require(
                queue.available(a.tenant(), NotificationEvent.POS_RECEIPT).contains(channel),
                "Digital receipts by " + (channel == Channel.SMS ? "SMS" : "WhatsApp")
                        + " are switched off. An administrator can switch them on in Administration → Notifications.");
        return s.once(a, key, "pos-receipt-send:" + saleId, c, () -> {
            String hash = Addresses.hash(a.tenant(), phone);
            var earlier = s.list("""
                    SELECT id,status,status_reason,recipient_masked,channel FROM notification_messages
                    WHERE tenant_id=? AND source_type='POS_SALE' AND source_id=? AND event_key='POS_RECEIPT'
                      AND channel=? AND recipient_hash=?
                    ORDER BY created_at DESC,id DESC
                    """, a.tenant(), saleId, channel.name(), hash);
            if (!earlier.isEmpty() && !"FAILED".equals(earlier.getFirst().get("status"))) {
                var e = earlier.getFirst();
                var out = new LinkedHashMap<String, Object>();
                out.put("id", e.get("id"));
                out.put("status", e.get("status"));
                out.put("statusReason", e.get("status_reason"));
                out.put("recipient", e.get("recipient_masked"));
                out.put("channel", e.get("channel"));
                out.put("duplicate", true);
                return out;
            }
            var message = queue.enqueue(
                    a.tenant(),
                    new NotificationQueue.Request(
                            NotificationEvent.POS_RECEIPT,
                            channel,
                            phone,
                            (String) sale.get("customer_id"),
                            c.language() == null || c.language().isBlank() ? null : c.language(),
                            values(a, sale),
                            "POS_SALE",
                            saleId,
                            str(sale, "number"),
                            "sale:" + saleId + ":" + (earlier.size() + 1),
                            a.id()));
            s.audit(
                    a,
                    "POS_RECEIPT_SENT",
                    str(sale, "number"),
                    (channel == Channel.SMS ? "SMS" : "WhatsApp") + " receipt to " + Addresses.mask(phone) + " · "
                            + message.get("status")
                            + (message.get("statusReason") == null ? "" : " (" + message.get("statusReason") + ")"),
                    "POS_SALE",
                    saleId);
            return message;
        });
    }

    /** The sale's receipt messages, newest first, and the channels the till may offer now. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> messages(Actor a, String saleId) {
        a.allow(PosAccess.READERS);
        query.sale(a, saleId);
        var out = new LinkedHashMap<String, Object>();
        out.put(
                "channels",
                queue.available(a.tenant(), NotificationEvent.POS_RECEIPT).stream()
                        .map(Enum::name)
                        .toList());
        out.put("items", s.list("""
                SELECT id,channel,recipient_masked,status,status_reason,attempts,created_at,sent_at
                FROM notification_messages
                WHERE tenant_id=? AND source_type='POS_SALE' AND source_id=? AND event_key='POS_RECEIPT'
                ORDER BY created_at DESC,id DESC LIMIT 20
                """, a.tenant(), saleId));
        return out;
    }

    private Map<String, String> values(Actor a, Map<String, Object> sale) {
        var lines = s.list(
                "SELECT description,quantity FROM pos_sale_lines WHERE tenant_id=? AND sale_id=? ORDER BY line_no",
                a.tenant(),
                sale.get("id"));
        var shown = new ArrayList<String>();
        for (var line : lines.subList(0, Math.min(SHOWN_LINES, lines.size())))
            shown.add(quantity(Store.dec(line.get("quantity"))) + " x " + clip(str(line, "description"), 40));
        if (lines.size() > SHOWN_LINES) shown.add("+" + (lines.size() - SHOWN_LINES) + " more");
        var values = new LinkedHashMap<String, String>();
        values.put("receipt", str(sale, "number"));
        values.put("date", DATE.format(LocalDate.parse(str(sale, "business_date"))));
        values.put("lines", String.join(", ", shown));
        values.put("items", String.valueOf(lines.size()));
        values.put("total", money(Store.dec(sale.get("total_amount"))));
        values.put("paid", money(Store.dec(sale.get("tendered_amount"))));
        values.put("change", money(Store.dec(sale.get("change_amount"))));
        return values;
    }

    private static String money(BigDecimal amount) {
        return new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ENGLISH))
                .format(amount.setScale(2, RoundingMode.HALF_UP));
    }

    private static String quantity(BigDecimal q) {
        BigDecimal stripped = q.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0).toPlainString() : stripped.toPlainString();
    }

    private static String clip(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }
}
