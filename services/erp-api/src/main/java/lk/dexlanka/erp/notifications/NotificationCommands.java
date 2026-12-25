package lk.dexlanka.erp.notifications;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Request bodies of the notifications centre (V124). */
public final class NotificationCommands {
    private NotificationCommands() {}

    /** Workspace sender details, owner addresses, daily times (HH:mm) and hourly limits. */
    public record SaveSettings(
            @Size(max = 60) String senderName,
            @Size(max = 11) String smsSenderId,
            @Size(max = 254) String replyTo,
            @NotBlank String defaultLanguage,
            @Size(max = 40) String ownerPhone,
            @Size(max = 254) String ownerEmail,
            @NotBlank String summaryTime,
            @NotBlank String reminderTime,
            @Min(1) @Max(10000) int smsHourlyLimit,
            @Min(1) @Max(10000) int whatsappHourlyLimit,
            @Min(1) @Max(10000) int emailHourlyLimit,
            @NotNull @Min(0) Integer version) {}

    /** The channels an event sends on (an empty list switches it off). */
    public record SaveEvent(@NotNull @Size(max = 3) List<String> channels) {}

    /** A workspace's own wording; {@code subject} for e-mail only. */
    public record SaveTemplate(
            @Size(max = 200) String subject,
            @NotBlank @Size(max = 5000) String body,
            @Size(max = 120) String whatsappTemplate) {}

    /** Renders text with the event's sample values (nothing is saved or sent). */
    public record Preview(
            @NotBlank String event,
            @NotBlank String format,
            @Size(max = 200) String subject,
            @NotNull @Size(max = 5000) String body) {}

    /** A test message to an address of the administrator's choice. */
    public record TestSend(
            @NotBlank String channel,
            @NotBlank @Size(max = 254) String address,
            String language) {}

    /** A phone number or e-mail address that must not be messaged. */
    public record OptOut(
            @NotBlank @Size(max = 254) String address,
            @Size(max = 200) String reason) {}

    /** The till's digital receipt: SMS or WhatsApp to the customer's phone. */
    public record SendReceipt(
            @NotBlank String channel,
            @NotBlank @Size(max = 40) String phone,
            String language) {}

    /** A customer's message settings: opt-outs of their phone and e-mail, and their language (null = default). */
    public record CustomerMessaging(boolean phoneOptOut, boolean emailOptOut, String language) {}
}
