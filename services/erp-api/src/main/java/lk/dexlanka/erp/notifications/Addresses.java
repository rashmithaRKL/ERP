package lk.dexlanka.erp.notifications;

import java.util.regex.Pattern;
import lk.dexlanka.erp.platform.Store;

/**
 * Phone numbers and e-mail addresses: normalisation, validation, masking and the per-workspace hash the delivery log
 * and opt-outs keep instead of the address.
 *
 * <p>Sri Lankan numbers are written many ways at a till ({@code 077 123 4567}, {@code 0771234567}, {@code 94771234567},
 * {@code +94 77 123-4567}, {@code 0094771234567}); all become E.164 {@code +94771234567}. SMS and WhatsApp need a mobile
 * number: a Sri Lankan number must be a mobile ({@code 07X}), a foreign one any valid E.164 number.
 */
public final class Addresses {
    private Addresses() {}

    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\-().\\u00a0/]");
    private static final Pattern E164 = Pattern.compile("\\+[1-9][0-9]{7,14}");
    private static final Pattern LK = Pattern.compile("\\+94[0-9]{9}");
    private static final Pattern LK_MOBILE = Pattern.compile("\\+947[0-9]{8}");
    private static final Pattern EMAIL = Pattern.compile(
            "[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]{1,64}@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+");

    /**
     * The E.164 form of {@code raw}, or null when it is not a phone number. Local Sri Lankan forms get {@code +94}; a
     * number with a country code is kept as written.
     */
    public static String phone(String raw) {
        if (raw == null) return null;
        String s = SEPARATORS.matcher(raw.strip()).replaceAll("");
        if (s.isEmpty()) return null;
        if (s.startsWith("00")) s = "+" + s.substring(2);
        String e164;
        if (s.startsWith("+")) e164 = s;
        else if (s.matches("94[0-9]{9}")) e164 = "+" + s;
        else if (s.matches("0[0-9]{9}")) e164 = "+94" + s.substring(1);
        else if (s.matches("[1-9][0-9]{8}")) e164 = "+94" + s;
        else return null;
        if (!E164.matcher(e164).matches()) return null;
        if (e164.startsWith("+94") && !LK.matcher(e164).matches()) return null;
        return e164;
    }

    /** A number SMS and WhatsApp can reach: a Sri Lankan mobile or a foreign number. */
    public static boolean messageable(String e164) {
        return e164 != null
                && (e164.startsWith("+94")
                        ? LK_MOBILE.matcher(e164).matches()
                        : E164.matcher(e164).matches());
    }

    /** The mobile number for SMS and WhatsApp, or a 409 with the reason. */
    public static String mobile(String raw) {
        String e164 = phone(raw);
        Store.require(e164 != null, "Enter a phone number such as 077 123 4567 or +94 77 123 4567");
        Store.require(messageable(e164), "Enter a mobile number (07X) for SMS and WhatsApp");
        return e164;
    }

    /** {@code 0771234567} for a Sri Lankan number (gateways that want the local form), else the digits. */
    public static String local(String e164) {
        return e164.startsWith("+94") ? "0" + e164.substring(3) : e164.substring(1);
    }

    /** The trimmed address with a lower-case domain, or null when it is not an e-mail address. */
    public static String email(String raw) {
        if (raw == null) return null;
        String s = raw.strip();
        if (s.length() < 3 || s.length() > 254 || !EMAIL.matcher(s).matches()) return null;
        int at = s.lastIndexOf('@');
        return s.substring(0, at) + "@" + s.substring(at + 1).toLowerCase(java.util.Locale.ROOT);
    }

    public static String requireEmail(String raw) {
        String email = email(raw);
        Store.require(email != null, "Enter a valid e-mail address");
        return email;
    }

    /** The address for a channel, or null when it is not valid for it. */
    static String forChannel(Channel channel, String raw) {
        if (channel.phone()) {
            String e164 = phone(raw);
            return messageable(e164) ? e164 : null;
        }
        return email(raw);
    }

    /** {@code +9477•••567} / {@code n•••@example.com}: enough to recognise, not enough to use. */
    public static String mask(String address) {
        if (address == null || address.isBlank()) return "—";
        if (address.startsWith("+")) {
            int keep = Math.min(5, address.length() - 3);
            return address.substring(0, Math.max(keep, 1)) + "•••" + address.substring(address.length() - 3);
        }
        int at = address.lastIndexOf('@');
        if (at > 0) return address.charAt(0) + "•••" + address.substring(at);
        return address.length() <= 2 ? "•••" : address.charAt(0) + "•••";
    }

    /**
     * SHA-256 of the workspace and the normalised address (phone numbers as E.164, e-mail addresses in lower case):
     * the same customer matches in one workspace and cannot be linked across workspaces by the hash.
     */
    public static String hash(String tenant, String address) {
        String normal = address == null ? "" : address.strip();
        if (normal.contains("@")) normal = normal.toLowerCase(java.util.Locale.ROOT);
        return Store.sha256(tenant + "|" + normal);
    }
}
