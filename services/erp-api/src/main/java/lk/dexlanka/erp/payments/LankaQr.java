package lk.dexlanka.erp.payments;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * LankaQR merchant-presented code (EMVCo QR Code Specification for Payment Systems, merchant-presented mode). Built from
 * the merchant data the client's acquiring bank issues; this class only formats it. <b>Verify the account template
 * (tag, globally unique identifier, merchant ID) against the bank's LankaQR onboarding pack before going live</b>: a real
 * dynamic LankaQR needs the bank's merchant onboarding, and confirming a payment automatically needs a bank API (plan
 * D13), which is not built: the cashier confirms what the customer's banking app shows.
 *
 * <p>Layout (each field ID, two-digit length, value): 00 payload format "01"; 01 point of initiation "11" static or
 * "12" dynamic; the merchant account template (26–51) with 00 the GUI and 01 the merchant ID; 52 MCC; 53 currency
 * (ISO 4217 numeric, 144 = LKR); 54 amount (dynamic only); 58 country "LK"; 59 name; 60 city; 62 additional data with 05
 * reference label and 07 terminal label; 63 the CRC-16/CCITT-FALSE (polynomial 0x1021, initial 0xFFFF) of everything
 * before it including "6304", as four upper-case hex digits.
 */
final class LankaQr {
    private LankaQr() {}

    /** Merchant data from Settings → Payments. */
    record Merchant(String accountTag, String gui, String merchantId, String name, String city, String mcc) {}

    /** ISO 4217 numeric code; LankaQR settles in rupees only. */
    static final String LKR = "144";

    /**
     * The payload: dynamic with {@code amount}, static (the customer types the amount) when it is null. {@code
     * reference} and {@code terminal} are optional labels (letters, digits, - and /; at most 25 characters each).
     */
    static String payload(Merchant m, BigDecimal amount, String reference, String terminal) {
        var b = new StringBuilder();
        b.append(tlv("00", "01"));
        b.append(tlv("01", amount == null ? "11" : "12"));
        b.append(tlv(m.accountTag(), tlv("00", m.gui()) + tlv("01", m.merchantId())));
        b.append(tlv("52", m.mcc()));
        b.append(tlv("53", LKR));
        if (amount != null) {
            if (amount.signum() <= 0)
                throw new IllegalArgumentException("A dynamic LankaQR needs an amount above zero");
            String value = amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
            if (value.length() > 13) throw new IllegalArgumentException("The amount is too large for a QR code");
            b.append(tlv("54", value));
        }
        b.append(tlv("58", "LK"));
        b.append(tlv("59", ascii(m.name(), 25)));
        b.append(tlv("60", ascii(m.city(), 15)));
        String additional = label("05", reference) + label("07", terminal);
        if (!additional.isEmpty()) b.append(tlv("62", additional));
        b.append("6304");
        return b.toString() + crc16(b.toString());
    }

    /** One data object: ID, two-digit length, value (1–99 characters). */
    static String tlv(String id, String value) {
        if (value == null || value.isEmpty() || value.length() > 99)
            throw new IllegalArgumentException("QR field " + id + " needs 1 to 99 characters");
        return id + String.format(Locale.ROOT, "%02d", value.length()) + value;
    }

    /** CRC-16/CCITT-FALSE of the UTF-8 bytes, four upper-case hex digits (check value of "123456789": 29B1). */
    static String crc16(String data) {
        int crc = 0xFFFF;
        for (byte x : data.getBytes(StandardCharsets.UTF_8)) {
            crc ^= (x & 0xFF) << 8;
            for (int i = 0; i < 8; i++) crc = (crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1;
            crc &= 0xFFFF;
        }
        return String.format(Locale.ROOT, "%04X", crc);
    }

    /** True when {@code payload} ends with the CRC of everything before it. */
    static boolean valid(String payload) {
        if (payload == null
                || payload.length() < 8
                || !payload.substring(payload.length() - 8, payload.length() - 4)
                        .equals("6304")) return false;
        String body = payload.substring(0, payload.length() - 4);
        return crc16(body).equals(payload.substring(payload.length() - 4));
    }

    private static String label(String id, String value) {
        if (value == null) return "";
        String clean = value.strip().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9/-]", "");
        if (clean.isEmpty()) return "";
        return tlv(id, clean.length() > 25 ? clean.substring(0, 25) : clean);
    }

    private static String ascii(String value, int max) {
        String clean = value == null ? "" : value.strip().replaceAll("[^ -~]", "");
        if (clean.isEmpty()) throw new IllegalArgumentException("LankaQR merchant name and city are required");
        return clean.length() > max ? clean.substring(0, max) : clean;
    }
}
