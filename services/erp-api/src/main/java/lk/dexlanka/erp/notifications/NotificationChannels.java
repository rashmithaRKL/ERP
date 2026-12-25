package lk.dexlanka.erp.notifications;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.notifications.Senders.DeliveryFailure;
import lk.dexlanka.erp.notifications.Senders.Email;
import lk.dexlanka.erp.notifications.Senders.Provider;
import lk.dexlanka.erp.notifications.Senders.Sent;
import lk.dexlanka.erp.notifications.Senders.Text;
import lk.dexlanka.erp.platform.Store;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The provider of each channel, chosen by configuration only (app.notifications.*, environment variables
 * NOTIFY_*; see application.yml). {@code none} (the production default) turns a channel off; {@code dev} writes to
 * the development inbox, which exists only where {@code app.notifications.dev-inbox} is on (the demo and test
 * profiles); {@code smtp}, {@code http} and {@code cloud} are the real adapters. Credentials stay in this process's
 * configuration: never in the database, never in a log line or an API answer.
 */
@Component
public class NotificationChannels {
    private final boolean devInbox;
    private final Map<Channel, Provider> providers = new EnumMap<>(Channel.class);
    private final Map<Channel, String> problems = new EnumMap<>(Channel.class);
    private final String defaultSenderId;
    private volatile Map<Channel, Provider> overrides = Map.of();

    NotificationChannels(
            JdbcTemplate db,
            @Value("${app.notifications.dev-inbox:false}") boolean devInbox,
            @Value("${app.notifications.email.provider:none}") String emailProvider,
            @Value("${app.notifications.email.smtp.host:}") String smtpHost,
            @Value("${app.notifications.email.smtp.port:587}") int smtpPort,
            @Value("${app.notifications.email.smtp.security:starttls}") String smtpSecurity,
            @Value("${app.notifications.email.smtp.username:}") String smtpUser,
            @Value("${app.notifications.email.smtp.password:}") String smtpPassword,
            @Value("${app.notifications.email.from:}") String emailFrom,
            @Value("${app.notifications.email.smtp.timeout:20s}") Duration smtpTimeout,
            @Value("${app.notifications.sms.provider:none}") String smsProvider,
            @Value("${app.notifications.sms.default-sender-id:}") String defaultSenderId,
            @Value("${app.notifications.sms.http.url:}") String smsUrl,
            @Value("${app.notifications.sms.http.method:POST}") String smsMethod,
            @Value("${app.notifications.sms.http.content-type:application/json}") String smsContentType,
            @Value("${app.notifications.sms.http.body:}") String smsBody,
            @Value("${app.notifications.sms.http.auth-header:}") String smsAuthHeader,
            @Value("${app.notifications.sms.http.auth-value:}") String smsAuthValue,
            @Value("${app.notifications.sms.http.user:}") String smsUser,
            @Value("${app.notifications.sms.http.secret:}") String smsSecret,
            @Value("${app.notifications.sms.http.success-pattern:}") String smsSuccess,
            @Value("${app.notifications.sms.http.id-pattern:}") String smsId,
            @Value("${app.notifications.sms.http.timeout:15s}") Duration smsTimeout,
            @Value("${app.notifications.whatsapp.provider:none}") String whatsappProvider,
            @Value("${app.notifications.whatsapp.api-url:https://graph.facebook.com/v21.0}") String whatsappUrl,
            @Value("${app.notifications.whatsapp.phone-number-id:}") String whatsappNumber,
            @Value("${app.notifications.whatsapp.access-token:}") String whatsappToken,
            @Value("${app.notifications.whatsapp.timeout:15s}") Duration whatsappTimeout) {
        this.devInbox = devInbox;
        this.defaultSenderId = defaultSenderId == null ? "" : defaultSenderId.strip();
        choose(
                Channel.EMAIL,
                emailProvider,
                "smtp",
                db,
                () -> new SmtpEmailSender(new SmtpEmailSender.Config(
                        smtpHost, smtpPort, smtpSecurity, smtpUser, smtpPassword, emailFrom, smtpTimeout)));
        choose(
                Channel.SMS,
                smsProvider,
                "http",
                db,
                () -> new HttpSmsSender(new HttpSmsSender.Config(
                        smsUrl,
                        smsMethod,
                        smsContentType,
                        smsBody,
                        smsAuthHeader,
                        smsAuthValue,
                        smsUser,
                        smsSecret,
                        smsSuccess,
                        smsId,
                        smsTimeout)));
        choose(
                Channel.WHATSAPP,
                whatsappProvider,
                "cloud",
                db,
                () -> new WhatsAppCloudSender(
                        new WhatsAppCloudSender.Config(whatsappUrl, whatsappNumber, whatsappToken, whatsappTimeout)));
    }

    private void choose(
            Channel channel,
            String setting,
            String real,
            JdbcTemplate db,
            java.util.function.Supplier<Provider> adapter) {
        String name = setting == null ? "none" : setting.strip().toLowerCase(Locale.ROOT);
        if (name.isEmpty() || name.equals("none")) {
            problems.put(channel, "Off (no provider configured)");
        } else if (name.equals("dev")) {
            if (devInbox) providers.put(channel, new DevInbox(db, channel));
            else problems.put(channel, "The development inbox is turned off here");
        } else if (name.equals(real)) {
            providers.put(channel, adapter.get());
        } else {
            problems.put(channel, "Unknown provider '" + name.replaceAll("[^a-z0-9_-]", "") + "'");
        }
    }

    /** The development inbox is shown (demo and development only). */
    public boolean devInbox() {
        return devInbox;
    }

    /** The platform's SMS sender ID when a workspace has none of its own. */
    String defaultSenderId() {
        return defaultSenderId;
    }

    Provider provider(Channel channel) {
        var override = overrides.get(channel);
        return override != null ? override : providers.get(channel);
    }

    /** A provider is chosen and its settings are complete. */
    public boolean ready(Channel channel) {
        var p = provider(channel);
        return p != null && p.configured();
    }

    String providerName(Channel channel) {
        var p = provider(channel);
        return p == null ? "none" : p.provider();
    }

    /** Per channel: provider, ready, and a safe description (never a credential). */
    public List<Map<String, Object>> status() {
        var out = new ArrayList<Map<String, Object>>();
        for (Channel c : Channel.values()) {
            var p = provider(c);
            var row = new LinkedHashMap<String, Object>();
            row.put("channel", c.name());
            row.put("provider", p == null ? "none" : p.provider());
            row.put("ready", p != null && p.configured());
            row.put("development", p instanceof DevInbox);
            row.put("detail", p == null ? problems.getOrDefault(c, "Off") : p.detail());
            out.add(row);
        }
        return out;
    }

    Sent send(Channel channel, Text text) throws DeliveryFailure {
        var p = provider(channel);
        if (p == null || !p.configured())
            throw new DeliveryFailure("NOT_CONFIGURED", channel + " is not configured", false);
        return switch (p) {
            case Senders.SmsSender sms when channel == Channel.SMS -> sms.send(text);
            case Senders.WhatsAppSender wa when channel == Channel.WHATSAPP -> wa.send(text);
            case DevInbox dev -> dev.text(text);
            default -> throw new DeliveryFailure("NOT_CONFIGURED", channel + " has no text provider", false);
        };
    }

    Sent send(Email email) throws DeliveryFailure {
        var p = provider(Channel.EMAIL);
        if (p == null || !p.configured())
            throw new DeliveryFailure("NOT_CONFIGURED", "E-mail is not configured", false);
        if (p instanceof Senders.EmailSender sender) return sender.send(email);
        if (p instanceof DevInbox dev) return dev.email(email);
        throw new DeliveryFailure("NOT_CONFIGURED", "E-mail has no provider", false);
    }

    /** Tests: replace a channel's provider (null clears every replacement). */
    void override(Channel channel, Provider provider) {
        if (channel == null) {
            overrides = Map.of();
            return;
        }
        var next = new EnumMap<Channel, Provider>(Channel.class);
        next.putAll(overrides);
        if (provider == null) next.remove(channel);
        else next.put(channel, provider);
        overrides = Map.copyOf(next);
    }

    /**
     * The development provider: stores what a real provider would have received in {@code notification_dev_inbox} of
     * the message's workspace (same transaction as the delivery log). Only exists with the inbox turned on.
     */
    static final class DevInbox implements Provider {
        private final JdbcTemplate db;
        private final Channel channel;

        DevInbox(JdbcTemplate db, Channel channel) {
            this.db = db;
            this.channel = channel;
        }

        @Override
        public String provider() {
            return "dev";
        }

        @Override
        public boolean configured() {
            return true;
        }

        @Override
        public String detail() {
            return "Development inbox (nothing leaves this computer)";
        }

        Sent text(Text m) {
            return store(m.messageId(), m.tenantId(), m.to(), m.senderId(), null, m.body(), m.whatsappTemplate());
        }

        Sent email(Email m) {
            return store(m.messageId(), m.tenantId(), m.to(), m.fromName(), m.subject(), m.body(), null);
        }

        private Sent store(
                String messageId,
                String tenant,
                String to,
                String sender,
                String subject,
                String body,
                String template) {
            String providerId = "dev-" + channel.name().toLowerCase(Locale.ROOT) + "-" + Store.id();
            db.update(
                    """
                    INSERT INTO notification_dev_inbox(id,tenant_id,message_id,channel,recipient,sender,subject,body,
                        whatsapp_template,provider_message_id)
                    VALUES(?,?,?,?,?,?,?,?,?,?) ON CONFLICT (tenant_id,message_id) DO NOTHING
                    """,
                    Store.id(),
                    tenant,
                    messageId,
                    channel.name(),
                    to,
                    sender == null || sender.isBlank() ? null : sender,
                    subject,
                    body,
                    template,
                    providerId);
            return new Sent(providerId);
        }
    }
}
