package lk.dexlanka.erp.notifications;

import java.util.List;

/**
 * The channel interfaces (MB-20a/b) and what passes through them. A provider adapter implements one or more of them;
 * {@link NotificationChannels} picks the configured one per channel. Adapters never log or return a credential, a
 * message text or a full address: a {@link DeliveryFailure} carries a short code and a safe reason only.
 */
public final class Senders {
    private Senders() {}

    /** An SMS or WhatsApp message. {@code parameters} are the template's values in order of first use. */
    public record Text(
            String messageId,
            String tenantId,
            String to,
            String senderId,
            String body,
            String whatsappTemplate,
            String language,
            List<String> parameters) {}

    /** A plain-text e-mail. {@code fromName} is the workspace's sender name; the address is the platform's. */
    public record Email(
            String messageId,
            String tenantId,
            String to,
            String fromName,
            String replyTo,
            String subject,
            String body) {}

    /** The provider accepted the message. */
    public record Sent(String providerMessageId) {}

    /** Common to every adapter: its name and whether its settings are complete (never their values). */
    public interface Provider {
        String provider();

        boolean configured();

        /** A safe description for the setup screen: host names and modes, never credentials. */
        String detail();
    }

    public interface SmsSender extends Provider {
        Sent send(Text message) throws DeliveryFailure;
    }

    public interface WhatsAppSender extends Provider {
        Sent send(Text message) throws DeliveryFailure;
    }

    public interface EmailSender extends Provider {
        Sent send(Email message) throws DeliveryFailure;
    }

    /**
     * The provider refused or could not be reached. {@code retryable}: a later attempt may succeed (timeouts, 5xx, 429,
     * a temporary SMTP reply); otherwise the message fails at once (a rejected number, bad credentials, 4xx).
     */
    public static final class DeliveryFailure extends Exception {
        private final String code;
        private final boolean retryable;

        public DeliveryFailure(String code, String reason, boolean retryable) {
            super(reason == null ? code : reason, null, false, false);
            this.code = code;
            this.retryable = retryable;
        }

        public String code() {
            return code;
        }

        public boolean retryable() {
            return retryable;
        }
    }
}
