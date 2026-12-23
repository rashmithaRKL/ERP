package lk.dexlanka.erp.serials;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;

/**
 * V112 (MB-6b): the serials of till receipt lines, for the receipt read the till already loads. Adds to each line row
 * {@code serials} (every serial sold on the line, in serial order) and {@code returnable_serials} (those still sold on
 * it, not yet returned or voided), so a return can prefill them. Lines without serials get empty lists.
 */
public final class SerialLines {
    private SerialLines() {}

    public static void addSoldSerials(Store s, String tenant, List<Map<String, Object>> saleLines) {
        if (saleLines.isEmpty()) return;
        var all = new LinkedHashMap<Object, List<String>>();
        var open = new LinkedHashMap<Object, List<String>>();
        for (var line : saleLines) {
            all.put(line.get("id"), new ArrayList<>());
            open.put(line.get("id"), new ArrayList<>());
        }
        for (var row : s.list("""
                SELECT ss.pos_sale_line_id,u.serial_no,ss.ended_at IS NULL AS open
                FROM serial_sales ss JOIN serial_units u ON u.tenant_id=ss.tenant_id AND u.id=ss.unit_id
                WHERE ss.tenant_id=? AND ss.pos_sale_id=(SELECT l.sale_id FROM pos_sale_lines l WHERE l.tenant_id=? AND l.id=?)
                ORDER BY u.serial_no""", tenant, tenant, saleLines.getFirst().get("id"))) {
            var line = row.get("pos_sale_line_id");
            if (!all.containsKey(line)) continue;
            all.get(line).add((String) row.get("serial_no"));
            if (Boolean.TRUE.equals(row.get("open"))) open.get(line).add((String) row.get("serial_no"));
        }
        for (var line : saleLines) {
            line.put("serials", all.get(line.get("id")));
            line.put("returnable_serials", open.get(line.get("id")));
        }
    }
}
