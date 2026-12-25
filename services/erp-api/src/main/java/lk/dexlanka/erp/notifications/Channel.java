package lk.dexlanka.erp.notifications;

/** A delivery channel. SMS and WhatsApp share the TEXT templates and go to a phone number; e-mail has a subject. */
public enum Channel {
    SMS("TEXT", "PHONE"),
    WHATSAPP("TEXT", "PHONE"),
    EMAIL("EMAIL", "EMAIL");

    private final String format;
    private final String addressKind;

    Channel(String format, String addressKind) {
        this.format = format;
        this.addressKind = addressKind;
    }

    /** {@code TEXT} or {@code EMAIL}: the template the channel uses. */
    public String format() {
        return format;
    }

    /** {@code PHONE} or {@code EMAIL}: the kind of address the channel sends to. */
    public String addressKind() {
        return addressKind;
    }

    public boolean phone() {
        return "PHONE".equals(addressKind);
    }

    /** The channel named {@code value}, or a 409. */
    public static Channel of(String value) {
        try {
            return Channel.valueOf(value);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "Choose SMS, WhatsApp or e-mail");
        }
    }
}
