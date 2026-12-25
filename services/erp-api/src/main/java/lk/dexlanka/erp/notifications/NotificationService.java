package lk.dexlanka.erp.notifications;

import static lk.dexlanka.erp.platform.Store.require;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.notifications.NotificationCommands.CustomerMessaging;
import lk.dexlanka.erp.notifications.NotificationCommands.OptOut;
import lk.dexlanka.erp.notifications.NotificationCommands.SaveEvent;
import lk.dexlanka.erp.notifications.NotificationCommands.SaveSettings;
import lk.dexlanka.erp.notifications.NotificationCommands.SaveTemplate;
import lk.dexlanka.erp.notifications.NotificationCommands.TestSend;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Administration → Notifications (ADMIN): sender details, event switches, templates, test sends, opt-outs and the
 * owner's summary on demand; and a customer's message settings (SALES). Every command is idempotent per key and
 * audited without message text or full addresses.
 */
@Service
public class NotificationService {
    /** Roles that keep customer records and their message settings (ADMIN passes every check). */
    static final String[] CUSTOMER_EDITORS = {"SALES"};

    private final Store s;
    private final NotificationSettings settings;
    private final NotificationQueue queue;
    private final NotificationDailyJob daily;

    NotificationService(Store s, NotificationSettings settings, NotificationQueue queue, NotificationDailyJob daily) {
        this.s = s;
        this.settings = settings;
        this.queue = queue;
        this.daily = daily;
    }

    @Transactional
    public Map<String, Object> saveSettings(Actor a, SaveSettings c, String key) {
        a.allow();
        return s.once(a, key, "notify-settings", c, () -> {
            var current = settings.settings(a.tenant());
            require(
                    c.version() == current.version(),
                    "The settings were changed by someone else. Reload and try again.");
            require(Templates.LANGUAGES.contains(c.defaultLanguage()), "Choose English, Sinhala or Tamil");
            String senderId = blankToNull(c.smsSenderId());
            require(
                    senderId == null || senderId.matches("[A-Za-z0-9][A-Za-z0-9 .-]{0,10}"),
                    "The SMS sender ID is up to 11 letters, digits, spaces, dots or dashes (the one your provider registered)");
            String replyTo = blankToNull(c.replyTo()) == null ? null : Addresses.requireEmail(c.replyTo());
            String ownerEmail = blankToNull(c.ownerEmail()) == null ? null : Addresses.requireEmail(c.ownerEmail());
            String ownerPhone = blankToNull(c.ownerPhone()) == null ? null : Addresses.mobile(c.ownerPhone());
            LocalTime summary = time(c.summaryTime(), "summary");
            LocalTime reminder = time(c.reminderTime(), "reminder");
            s.db().update(
                            """
                    INSERT INTO notification_settings(tenant_id,sender_name,sms_sender_id,reply_to,default_language,owner_phone,
                        owner_email,summary_time,reminder_time,sms_hourly_limit,whatsapp_hourly_limit,email_hourly_limit,
                        version,updated_by,updated_at)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,1,?,now())
                    ON CONFLICT (tenant_id) DO UPDATE SET sender_name=EXCLUDED.sender_name,sms_sender_id=EXCLUDED.sms_sender_id,
                        reply_to=EXCLUDED.reply_to,default_language=EXCLUDED.default_language,owner_phone=EXCLUDED.owner_phone,
                        owner_email=EXCLUDED.owner_email,summary_time=EXCLUDED.summary_time,reminder_time=EXCLUDED.reminder_time,
                        sms_hourly_limit=EXCLUDED.sms_hourly_limit,whatsapp_hourly_limit=EXCLUDED.whatsapp_hourly_limit,
                        email_hourly_limit=EXCLUDED.email_hourly_limit,version=notification_settings.version+1,
                        updated_by=EXCLUDED.updated_by,updated_at=now()
                    """,
                            a.tenant(),
                            blankToNull(c.senderName()),
                            senderId,
                            replyTo,
                            c.defaultLanguage(),
                            ownerPhone,
                            ownerEmail,
                            java.sql.Time.valueOf(summary),
                            java.sql.Time.valueOf(reminder),
                            c.smsHourlyLimit(),
                            c.whatsappHourlyLimit(),
                            c.emailHourlyLimit(),
                            a.id());
            daily.ensure(a.tenant());
            s.audit(
                    a,
                    "NOTIFY_SETTINGS_SAVED",
                    "notifications",
                    "Sender "
                            + (c.senderName() == null || c.senderName().isBlank()
                                    ? "(workspace name)"
                                    : c.senderName().strip())
                            + (senderId == null ? "" : " · SMS sender ID " + senderId) + " · language "
                            + Templates.LANGUAGE_LABELS.get(c.defaultLanguage()) + " · summary " + summary
                            + " · reminders "
                            + reminder,
                    "NOTIFICATION_SETTINGS",
                    a.tenant());
            return Map.of("version", settings.settings(a.tenant()).version());
        });
    }

    @Transactional
    public Map<String, Object> saveEvent(Actor a, String eventKey, SaveEvent c, String key) {
        a.allow();
        var event = NotificationEvent.of(eventKey);
        require(event.toggleable(), event.label() + " is sent by its own flow and has no switch");
        var chosen = EnumSet.noneOf(Channel.class);
        for (String name : c.channels()) chosen.add(Channel.of(name));
        require(
                event.channels().containsAll(chosen),
                event.label() + " can be sent by "
                        + String.join(
                                ", ", event.channels().stream().map(Enum::name).toList()));
        return s.once(a, key, "notify-event:" + event.name(), c, () -> {
            for (Channel channel : event.channels())
                s.db().update("""
                        INSERT INTO notification_event_channels(tenant_id,event_key,channel,enabled,updated_by,updated_at)
                        VALUES(?,?,?,?,?,now())
                        ON CONFLICT (tenant_id,event_key,channel) DO UPDATE SET enabled=EXCLUDED.enabled,
                            updated_by=EXCLUDED.updated_by,updated_at=now()
                        """, a.tenant(), event.name(), channel.name(), chosen.contains(channel), a.id());
            daily.ensure(a.tenant());
            s.audit(
                    a,
                    "NOTIFY_EVENT_SAVED",
                    event.name(),
                    event.label() + ": "
                            + (chosen.isEmpty()
                                    ? "off"
                                    : String.join(
                                            ", ",
                                            chosen.stream().map(Enum::name).toList())),
                    "NOTIFICATION_EVENT",
                    event.name());
            return Map.of(
                    "event",
                    event.name(),
                    "channels",
                    chosen.stream().map(Enum::name).toList());
        });
    }

    @Transactional
    public Map<String, Object> saveTemplate(
            Actor a, String eventKey, String format, String language, SaveTemplate c, String key) {
        a.allow();
        var event = NotificationEvent.of(eventKey);
        require(Templates.LANGUAGES.contains(language), "Choose English, Sinhala or Tamil");
        String subject = "EMAIL".equals(format) ? c.subject() : blankToNull(c.subject());
        Templates.validate(event, format, subject, c.body());
        String whatsapp = blankToNull(c.whatsappTemplate());
        require(
                whatsapp == null || ("TEXT".equals(format) && whatsapp.matches("[a-z0-9_]{1,120}")),
                "The WhatsApp template name is the approved template's name (lower-case letters, digits and _)");
        return s.once(a, key, "notify-template:" + event.name() + ":" + format + ":" + language, c, () -> {
            s.db().update(
                            """
                    INSERT INTO notification_templates(tenant_id,event_key,format,language,subject,body,whatsapp_template,
                        version,updated_by,updated_at)
                    VALUES(?,?,?,?,?,?,?,1,?,now())
                    ON CONFLICT (tenant_id,event_key,format,language) DO UPDATE SET subject=EXCLUDED.subject,body=EXCLUDED.body,
                        whatsapp_template=EXCLUDED.whatsapp_template,version=notification_templates.version+1,
                        updated_by=EXCLUDED.updated_by,updated_at=now()
                    """,
                            a.tenant(),
                            event.name(),
                            format,
                            language,
                            "EMAIL".equals(format) ? subject.strip() : null,
                            c.body().strip(),
                            whatsapp,
                            a.id());
            s.audit(
                    a,
                    "NOTIFY_TEMPLATE_SAVED",
                    event.name(),
                    event.label() + " · " + label(format) + " · " + Templates.LANGUAGE_LABELS.get(language),
                    "NOTIFICATION_TEMPLATE",
                    event.name() + ":" + format + ":" + language);
            return Map.of("event", event.name(), "format", format, "language", language, "custom", true);
        });
    }

    @Transactional
    public Map<String, Object> resetTemplate(Actor a, String eventKey, String format, String language, String key) {
        a.allow();
        var event = NotificationEvent.of(eventKey);
        require(event.formats().contains(format), event.label() + " has no " + label(format) + " template");
        require(Templates.LANGUAGES.contains(language), "Choose English, Sinhala or Tamil");
        return s.once(a, key, "notify-template-reset:" + event.name() + ":" + format + ":" + language, Map.of(), () -> {
            int removed = s.db().update(
                            "DELETE FROM notification_templates WHERE tenant_id=? AND event_key=? AND format=? AND language=?",
                            a.tenant(),
                            event.name(),
                            format,
                            language);
            require(removed == 1, "This template already uses the built-in wording");
            s.audit(
                    a,
                    "NOTIFY_TEMPLATE_RESET",
                    event.name(),
                    event.label() + " · " + label(format) + " · " + Templates.LANGUAGE_LABELS.get(language)
                            + " back to the built-in wording",
                    "NOTIFICATION_TEMPLATE",
                    event.name() + ":" + format + ":" + language);
            return Map.of("event", event.name(), "format", format, "language", language, "custom", false);
        });
    }

    @Transactional
    public Map<String, Object> test(Actor a, TestSend c, String key) {
        a.allow();
        var channel = Channel.of(c.channel());
        String address = channel.phone() ? Addresses.mobile(c.address()) : Addresses.requireEmail(c.address());
        String language = c.language() == null || c.language().isBlank() ? null : c.language();
        require(language == null || Templates.LANGUAGES.contains(language), "Choose English, Sinhala or Tamil");
        return s.once(a, key, "notify-test", c, () -> {
            var message = queue.enqueue(
                    a.tenant(),
                    new NotificationQueue.Request(
                            NotificationEvent.TEST_MESSAGE,
                            channel,
                            address,
                            null,
                            language,
                            Map.of("channel", label(channel)),
                            "TEST",
                            null,
                            null,
                            "test:" + key,
                            a.id()));
            s.audit(
                    a,
                    "NOTIFY_TEST_SENT",
                    "notifications",
                    label(channel) + " test to " + Addresses.mask(address) + " · " + message.get("status"),
                    "NOTIFICATION_MESSAGE",
                    (String) message.get("id"));
            return message;
        });
    }

    @Transactional
    public Map<String, Object> addOptOut(Actor a, OptOut c, String key) {
        a.allow();
        return s.once(a, key, "notify-opt-out", c, () -> optOut(a, c.address(), null, c.reason()));
    }

    @Transactional
    public Map<String, Object> removeOptOut(Actor a, String id, String key) {
        a.allow();
        return s.once(a, key, "notify-opt-out-remove:" + id, Map.of(), () -> {
            var row = s.one(
                    "SELECT address_masked FROM notification_opt_outs WHERE tenant_id=? AND id=? FOR UPDATE",
                    a.tenant(),
                    id);
            s.db().update("DELETE FROM notification_opt_outs WHERE tenant_id=? AND id=?", a.tenant(), id);
            s.audit(
                    a,
                    "NOTIFY_OPT_OUT_REMOVED",
                    Store.str(row, "address_masked"),
                    "Messages allowed again to " + row.get("address_masked"),
                    "NOTIFICATION_OPT_OUT",
                    id);
            return Map.of("id", id, "removed", true);
        });
    }

    /** Sends today's owner summary now (again for a new key) on each channel that is on. */
    @Transactional
    public Map<String, Object> runSummary(Actor a, String key) {
        a.allow();
        require(
                !settings.enabled(a.tenant(), NotificationEvent.OWNER_DAILY_SUMMARY)
                        .isEmpty(),
                "Switch on the owner's end-of-day summary for at least one channel first");
        return s.once(a, key, "notify-summary", Map.of(), () -> {
            LocalDate today = Store.today();
            var messages = daily.summary(a.tenant(), today, "summary:" + today + ":now:" + key, a.id());
            s.audit(
                    a,
                    "NOTIFY_SUMMARY_SENT",
                    today.toString(),
                    "End-of-day summary for " + today + " sent on request (" + messages.size() + " message"
                            + (messages.size() == 1 ? "" : "s") + ")",
                    "NOTIFICATION_SUMMARY",
                    today.toString());
            return Map.of("date", today.toString(), "messages", messages);
        });
    }

    /** A customer's opt-outs and language (SALES, ADMIN). */
    @Transactional
    public Map<String, Object> saveCustomer(Actor a, String partnerId, CustomerMessaging c, String key) {
        a.allow(CUSTOMER_EDITORS);
        require(
                c.language() == null || c.language().isBlank() || Templates.LANGUAGES.contains(c.language()),
                "Choose English, Sinhala or Tamil");
        return s.once(a, key, "notify-customer:" + partnerId, c, () -> {
            var partner = s.one(
                    "SELECT id,name,phone,email FROM partners WHERE tenant_id=? AND id=? AND type='CUSTOMER'",
                    a.tenant(),
                    partnerId);
            var changes = new ArrayList<String>();
            String phone = Addresses.phone((String) partner.get("phone"));
            if (Addresses.messageable(phone)) changes.add(setOptOut(a, partnerId, phone, c.phoneOptOut(), "PHONE"));
            else require(!c.phoneOptOut(), "The customer has no mobile number to opt out");
            String email = Addresses.email((String) partner.get("email"));
            if (email != null) changes.add(setOptOut(a, partnerId, email, c.emailOptOut(), "EMAIL"));
            else require(!c.emailOptOut(), "The customer has no e-mail address to opt out");
            String language = blankToNull(c.language());
            if (language == null)
                s.db().update(
                                "DELETE FROM notification_customer_prefs WHERE tenant_id=? AND partner_id=?",
                                a.tenant(),
                                partnerId);
            else s.db().update("""
                        INSERT INTO notification_customer_prefs(tenant_id,partner_id,language,updated_by,updated_at)
                        VALUES(?,?,?,?,now())
                        ON CONFLICT (tenant_id,partner_id) DO UPDATE SET language=EXCLUDED.language,
                            updated_by=EXCLUDED.updated_by,updated_at=now()
                        """, a.tenant(), partnerId, language, a.id());
            changes.removeIf(String::isEmpty);
            changes.add(
                    "language " + (language == null ? "workspace default" : Templates.LANGUAGE_LABELS.get(language)));
            s.audit(
                    a,
                    "NOTIFY_CUSTOMER_SAVED",
                    Store.str(partner, "name"),
                    String.join(" · ", changes),
                    "PARTNER",
                    partnerId);
            return customer(a.tenant(), partnerId);
        });
    }

    private String setOptOut(Actor a, String partnerId, String address, boolean out, String kind) {
        String hash = Addresses.hash(a.tenant(), address);
        boolean was = queue.optedOut(a.tenant(), hash);
        if (out == was) return "";
        if (out) {
            optOut(a, address, partnerId, "Customer asked not to be messaged");
            return Addresses.mask(address) + " opted out";
        }
        s.db().update("DELETE FROM notification_opt_outs WHERE tenant_id=? AND address_hash=?", a.tenant(), hash);
        return Addresses.mask(address) + " allowed again";
    }

    private Map<String, Object> optOut(Actor a, String raw, String partnerId, String reason) {
        String text = raw == null ? "" : raw.strip();
        String email = Addresses.email(text);
        String address;
        String kind;
        if (email != null) {
            address = email;
            kind = "EMAIL";
        } else {
            address = Addresses.phone(text);
            require(address != null, "Enter a phone number or an e-mail address");
            kind = "PHONE";
        }
        String hash = Addresses.hash(a.tenant(), address);
        require(!queue.optedOut(a.tenant(), hash), Addresses.mask(address) + " has already opted out");
        String id = Store.id();
        s.db().update("""
                INSERT INTO notification_opt_outs(id,tenant_id,address_kind,address_hash,address_masked,partner_id,reason,created_by)
                VALUES(?,?,?,?,?,?,?,?)
                """, id, a.tenant(), kind, hash, Addresses.mask(address), partnerId, blankToNull(reason), a.id());
        s.audit(
                a,
                "NOTIFY_OPT_OUT_ADDED",
                Addresses.mask(address),
                "No more messages to " + Addresses.mask(address)
                        + (blankToNull(reason) == null ? "" : " · " + reason.strip()),
                "NOTIFICATION_OPT_OUT",
                id);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("addressKind", kind);
        out.put("address", Addresses.mask(address));
        return out;
    }

    /** {@code {phone, email, phoneOptOut, emailOptOut, language}} with masked addresses. */
    Map<String, Object> customer(String tenant, String partnerId) {
        var partner = s.one(
                "SELECT phone,email FROM partners WHERE tenant_id=? AND id=? AND type='CUSTOMER'", tenant, partnerId);
        String phone = Addresses.phone((String) partner.get("phone"));
        String email = Addresses.email((String) partner.get("email"));
        var prefs = s.list(
                "SELECT language FROM notification_customer_prefs WHERE tenant_id=? AND partner_id=?",
                tenant,
                partnerId);
        var out = new LinkedHashMap<String, Object>();
        out.put("phone", Addresses.messageable(phone) ? Addresses.mask(phone) : null);
        out.put("email", email == null ? null : Addresses.mask(email));
        out.put("phoneOptOut", Addresses.messageable(phone) && queue.optedOut(tenant, Addresses.hash(tenant, phone)));
        out.put("emailOptOut", email != null && queue.optedOut(tenant, Addresses.hash(tenant, email)));
        out.put("language", prefs.isEmpty() ? null : prefs.getFirst().get("language"));
        return out;
    }

    static String label(String format) {
        return "EMAIL".equals(format) ? "e-mail" : "SMS/WhatsApp";
    }

    static String label(Channel channel) {
        return switch (channel) {
            case SMS -> "SMS";
            case WHATSAPP -> "WhatsApp";
            case EMAIL -> "E-mail";
        };
    }

    private static LocalTime time(String value, String what) {
        try {
            var t = LocalTime.parse(value.strip());
            require(t.getSecond() == 0 && t.getNano() == 0, "Choose the " + what + " time in hours and minutes");
            return t;
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Choose the " + what + " time as HH:mm");
        }
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    static List<String> names(Iterable<Channel> channels) {
        var out = new ArrayList<String>();
        for (Channel c : channels) out.add(c.name());
        return out;
    }
}
