package lk.dexlanka.erp.serials;

import static lk.dexlanka.erp.platform.Store.require;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * V112 serial number rules: serials are trimmed and upper-cased; {@code ANY} accepts 1–60 of {@code A–Z 0–9 . _ / -};
 * {@code IMEI} accepts exactly 15 digits (spaces between digit groups are dropped) whose last digit is the Luhn check
 * digit of the first fourteen.
 */
public final class SerialFormat {
    private SerialFormat() {}

    public static final String ANY = "ANY";
    public static final String IMEI = "IMEI";

    /** The stored form of a serial: trimmed and upper-case. */
    public static String normalize(String serial) {
        return serial == null ? "" : serial.strip().toUpperCase(Locale.ROOT);
    }

    /** Whether {@code digits} is 15 digits with a valid Luhn check digit. */
    public static boolean validImei(String digits) {
        if (digits == null || !digits.matches("[0-9]{15}")) return false;
        int sum = 0;
        for (int i = 0; i < 15; i++) {
            int d = digits.charAt(14 - i) - '0';
            if (i % 2 == 1) {
                d *= 2;
                if (d > 9) d -= 9;
            }
            sum += d;
        }
        return sum % 10 == 0;
    }

    /** Normalises one serial and checks it against the item's format (409 with the reason). */
    public static String check(String serial, String format, String sku) {
        String s = normalize(serial);
        // IMEIs are often printed in groups ("35 847211 000014 7"): the spaces are not part of the number.
        if (IMEI.equals(format)) s = s.replaceAll("\\s+", "");
        if (IMEI.equals(format))
            require(validImei(s), s + " is not a valid IMEI (15 digits, Luhn check) for SKU " + sku);
        else
            require(
                    s.matches("[A-Z0-9._/-]{1,60}"),
                    "Serial " + s + " of SKU " + sku
                            + " may use only letters, digits and . _ / - (1 to 60 characters)");
        return s;
    }

    /** Normalises and checks a list of serials of one item; a serial named twice is a 409. */
    public static List<String> checkAll(List<String> serials, String format, String sku) {
        var out = new ArrayList<String>();
        var seen = new HashSet<String>();
        for (var raw : serials == null ? List.<String>of() : serials) {
            String s = check(raw, format, sku);
            require(seen.add(s), "Serial " + s + " of SKU " + sku + " is entered more than once");
            out.add(s);
        }
        return out;
    }
}
