package lk.dexlanka.erp.serials;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Component;

/**
 * V122 unit-code rules shared by the commands and reads: whether a code is free to become a unit's own code, and new
 * in-store EAN-13 codes. A unit code is unique across the workspace's units and product barcodes (V112 itself keeps a
 * serial unique only per item). Commands call these under the workspace lock, so two of them never take one code.
 */
@Component
class UnitCodes {
    /** GS1 in-store prefix shared with the product-label codes of the web (20–29 is "restricted circulation"). */
    static final String PREFIX = "29";

    private static final int ATTEMPTS = 20;

    private final Store s;
    private final SecureRandom random = new SecureRandom();

    UnitCodes(Store s) {
        this.s = s;
    }

    /** The EAN-13 check digit of twelve digits. */
    static int checkDigit(String twelve) {
        int sum = 0;
        for (int i = 0; i < 12; i++) sum += (twelve.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        return (10 - sum % 10) % 10;
    }

    /** Whether {@code code} is a 13-digit code with a valid EAN-13 check digit. */
    static boolean ean13(String code) {
        return code != null && code.matches("[0-9]{13}") && checkDigit(code.substring(0, 12)) == code.charAt(12) - '0';
    }

    /**
     * Why {@code code} (normalised) cannot become a new unit code of {@code itemId}, or null when it is free: it is
     * already a unit's code (of this product or another) or a product barcode.
     */
    String problem(Actor a, String itemId, String code) {
        var unit = s.list("""
                SELECT u.item_id,u.status,i.sku FROM serial_units u JOIN items i ON i.tenant_id=u.tenant_id AND i.id=u.item_id
                WHERE u.tenant_id=? AND u.serial_no=? ORDER BY (u.item_id=?) DESC LIMIT 1""", a.tenant(), code, itemId);
        if (!unit.isEmpty()) {
            var u = unit.getFirst();
            if (itemId.equals(u.get("item_id")))
                return "Code " + code + " is already on this product (" + SerialQuery.statusLabel(u.get("status"))
                        + ").";
            return "Code " + code + " is already on another product (SKU " + u.get("sku") + ").";
        }
        var barcode = s.list("""
                SELECT i.sku FROM item_barcodes b JOIN items i ON i.tenant_id=b.tenant_id AND i.id=b.item_id
                WHERE b.tenant_id=? AND upper(b.barcode)=? ORDER BY i.sku LIMIT 1""", a.tenant(), code);
        if (!barcode.isEmpty())
            return "Code " + code + " is the product barcode of SKU "
                    + barcode.getFirst().get("sku") + ", not a unit's own code.";
        return null;
    }

    /** The codes among {@code codes} that are taken: a unit's code or a product barcode in the workspace. */
    Set<String> taken(Actor a, List<String> codes) {
        var out = new HashSet<String>();
        for (var row : s.list(
                "SELECT serial_no AS code FROM serial_units WHERE tenant_id=? AND serial_no = ANY(?::text[])",
                a.tenant(),
                new SqlArrayValue("text", codes.toArray(String[]::new)))) out.add(String.valueOf(row.get("code")));
        for (var row : s.list(
                "SELECT upper(barcode) AS code FROM item_barcodes WHERE tenant_id=? AND upper(barcode) = ANY(?::text[])",
                a.tenant(),
                new SqlArrayValue("text", codes.toArray(String[]::new)))) out.add(String.valueOf(row.get("code")));
        return out;
    }

    /**
     * {@code count} new in-store EAN-13 codes ({@code 29} + ten random digits + check digit), each free in the workspace
     * and none starting with a scale-label prefix (whose labels are 13 digits starting with 2 as well).
     */
    List<String> fresh(Actor a, int count) {
        var prefixes = new HashSet<String>();
        for (var row : s.list("SELECT prefix FROM item_scale_labels WHERE tenant_id=?", a.tenant()))
            prefixes.add(String.valueOf(row.get("prefix")));
        var out = new LinkedHashSet<String>();
        for (int attempt = 0; attempt < ATTEMPTS && out.size() < count; attempt++) {
            var batch = new LinkedHashSet<String>();
            while (batch.size() < (count - out.size()) * 2) {
                var twelve = new StringBuilder(PREFIX);
                for (int i = 0; i < 10; i++) twelve.append((char) ('0' + random.nextInt(10)));
                String code = twelve.toString() + checkDigit(twelve.toString());
                if (!out.contains(code) && !prefixes.contains(code.substring(0, 7))) batch.add(code);
            }
            var list = new ArrayList<>(batch);
            var taken = taken(a, list);
            for (var code : list) {
                if (out.size() == count) break;
                if (!taken.contains(code)) out.add(code);
            }
        }
        if (out.size() < count) throw new IllegalStateException("Could not find free unit codes");
        return new ArrayList<>(out);
    }
}
