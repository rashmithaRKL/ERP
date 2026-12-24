package lk.dexlanka.erp.serials;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V122 unit barcodes: each unit of a serial-tracked product carries its own code, which is its V112 serial number. Codes
 * are added by scanning labels one after another, or generated as in-store EAN-13 codes; either way each code is
 * registered on one unit of the product's existing stock that has no code yet (no stock is added: the lots' on-hand
 * quantity less their units that are not sold, as {@link SerialService#register} counts it), oldest released lot first,
 * one V112 registration per lot. Printing a unit's label is recorded in {@code serial_unit_labels}.
 */
@Service
public class UnitCodeService {
    private final Store s;
    private final SerialUnits units;
    private final UnitCodes codes;

    UnitCodeService(Store s, SerialUnits units, UnitCodes codes) {
        this.s = s;
        this.units = units;
        this.codes = codes;
    }

    /** Scanned codes, each on one unit without a code. */
    @Transactional
    public Map<String, Object> add(Actor a, String itemId, UnitCodeCommands.Add c, String key) {
        a.allow("WAREHOUSE");
        return s.once(a, key, "unit-codes-add:" + itemId, c, () -> {
            var item = item(a, itemId);
            String sku = str(item, "sku");
            var list = SerialFormat.checkAll(c.codes(), str(item, "serial_format"), sku);
            for (var code : list) {
                String problem = codes.problem(a, itemId, code);
                require(problem == null, problem);
                String owner = SerialFormat.IMEI.equals(item.get("serial_format")) ? units.imeiOwner(a, code) : null;
                require(owner == null, "IMEI " + code + " is already registered to SKU " + owner);
            }
            var out = place(a, item, c.warehouseId(), list);
            s.audit(
                    a,
                    "UNIT_CODES_ADDED",
                    sku,
                    list.size() + " unit code" + (list.size() == 1 ? "" : "s") + " scanned onto SKU " + sku
                            + where(out),
                    "ITEM",
                    itemId);
            return out;
        });
    }

    /** New in-store codes for {@code count} units without a code, or for all of them (up to 500). */
    @Transactional
    public Map<String, Object> generate(Actor a, String itemId, UnitCodeCommands.Generate c, String key) {
        a.allow("WAREHOUSE");
        return s.once(a, key, "unit-codes-generate:" + itemId, c, () -> {
            var item = item(a, itemId);
            String sku = str(item, "sku");
            require(
                    SerialFormat.ANY.equals(item.get("serial_format")),
                    "SKU " + sku + " takes IMEI numbers; scan each unit's IMEI instead of generating codes");
            int open = 0;
            for (var lot : lots(a, itemId, c.warehouseId())) open += ((Number) lot.get("open")).intValue();
            require(open > 0, "All stock of SKU " + sku + scope(a, c.warehouseId()) + " already has unit codes");
            int count = c.count() == null ? Math.min(open, UnitCodeCommands.MAX_CODES) : c.count();
            require(
                    count <= open,
                    "SKU " + sku + " has " + open + " " + item.get("uom") + " without a unit code"
                            + scope(a, c.warehouseId()) + ": generate at most " + open + ", not " + count);
            var list = codes.fresh(a, count);
            var out = place(a, item, c.warehouseId(), list);
            s.audit(
                    a,
                    "UNIT_CODES_GENERATED",
                    sku,
                    list.size() + " unit code" + (list.size() == 1 ? "" : "s") + " generated for SKU " + sku
                            + where(out),
                    "ITEM",
                    itemId);
            return out;
        });
    }

    /** Records that these units' labels were printed (first time, last time, count). */
    @Transactional
    public Map<String, Object> printed(Actor a, UnitCodeCommands.Printed c, String key) {
        a.allow("WAREHOUSE", "PLANNER");
        return s.once(a, key, "unit-labels-printed", c, () -> {
            var ids = new ArrayList<>(new LinkedHashSet<>(c.unitIds()));
            var found = s.list("""
                    SELECT u.id,i.sku FROM serial_units u JOIN items i ON i.tenant_id=u.tenant_id AND i.id=u.item_id
                    WHERE u.tenant_id=? AND u.id = ANY(?::text[]) ORDER BY i.sku""", a.tenant(), array(ids));
            require(found.size() == ids.size(), "Some of these units are not in your organization");
            s.db().update("""
                            INSERT INTO serial_unit_labels(tenant_id,unit_id,last_printed_by)
                            SELECT ?,u.id,? FROM serial_units u WHERE u.tenant_id=? AND u.id = ANY(?::text[])
                            ON CONFLICT (tenant_id,unit_id) DO UPDATE SET last_printed_at=now(),
                                print_count=serial_unit_labels.print_count+1,last_printed_by=EXCLUDED.last_printed_by""", a.tenant(), a.id(), a.tenant(), array(ids));
            var bySku = new LinkedHashMap<String, Integer>();
            for (var row : found) bySku.merge(str(row, "sku"), 1, Integer::sum);
            var parts = new ArrayList<String>();
            bySku.forEach((sku, n) -> parts.add(n + " × " + sku));
            s.audit(
                    a,
                    "UNIT_LABELS_PRINTED",
                    bySku.size() == 1 ? bySku.keySet().iterator().next() : bySku.size() + " products",
                    ids.size() + " unit label" + (ids.size() == 1 ? "" : "s") + " printed: "
                            + String.join(", ", parts.subList(0, Math.min(parts.size(), 20)))
                            + (parts.size() > 20 ? " and more" : ""));
            var out = new LinkedHashMap<String, Object>();
            out.put("count", ids.size());
            out.put("unitIds", ids);
            return out;
        });
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> item(Actor a, String itemId) {
        var item = s.one(
                "SELECT id,sku,name,uom,serial_tracked,serial_format FROM items WHERE tenant_id=? AND id=?",
                a.tenant(),
                itemId);
        require(
                Boolean.TRUE.equals(item.get("serial_tracked")),
                "SKU " + item.get("sku")
                        + " does not give each unit its own barcode; switch on \"Each unit has its own barcode\" first");
        return item;
    }

    /**
     * The product's lots that hold stock without a unit code ({@code open} > 0), locked, in the order codes go to them:
     * released lots first, then the earliest expiry, then the oldest. Rejected lots take no codes.
     */
    private List<Map<String, Object>> lots(Actor a, String itemId, String warehouseId) {
        String warehouse = warehouseId == null || warehouseId.isBlank() ? null : warehouseId.strip();
        if (warehouse != null) s.one("SELECT id FROM warehouses WHERE tenant_id=? AND id=?", a.tenant(), warehouse);
        var out = new ArrayList<Map<String, Object>>();
        for (var lot : s.list("""
                SELECT l.id,l.number,l.warehouse_id,COALESCE(b.quantity,0) AS on_hand,
                       (SELECT COUNT(*) FROM serial_units u
                        WHERE u.tenant_id=l.tenant_id AND u.lot_id=l.id AND u.status<>'SOLD') AS registered
                FROM lots l
                LEFT JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=? AND l.status<>'REJECTED'
                  AND (?::text IS NULL OR l.warehouse_id=?)
                  AND COALESCE(b.quantity,0)>0
                ORDER BY (l.status<>'RELEASED'),l.expiry_date NULLS LAST,l.created_at,l.id
                FOR UPDATE OF l""", a.tenant(), itemId, warehouse, warehouse)) {
            // Whole units only (tracked items count in a whole base unit; the database refuses anything else).
            long open = dec(lot.get("on_hand")).longValue() - ((Number) lot.get("registered")).longValue();
            if (open <= 0) continue;
            var row = new LinkedHashMap<>(lot);
            row.put("open", open);
            out.add(row);
        }
        return out;
    }

    /** Registers each code on one unit of stock without a code, lot by lot; 409 when there are fewer such units. */
    private Map<String, Object> place(Actor a, Map<String, Object> item, String warehouseId, List<String> list) {
        String itemId = str(item, "id");
        String sku = str(item, "sku");
        var lots = lots(a, itemId, warehouseId);
        long open = lots.stream()
                .mapToLong(l -> ((Number) l.get("open")).longValue())
                .sum();
        require(
                open >= list.size(),
                "SKU " + sku + " has " + open + " " + item.get("uom") + " without a unit code" + scope(a, warehouseId)
                        + ": " + list.size() + " code" + (list.size() == 1 ? "" : "s")
                        + " need as many units in stock. Receive or count the stock first.");
        boolean imei = SerialFormat.IMEI.equals(item.get("serial_format"));
        var created = new ArrayList<Map<String, Object>>();
        var perLot = new ArrayList<Map<String, Object>>();
        int next = 0;
        for (var lot : lots) {
            if (next == list.size()) break;
            int take = (int) Math.min(((Number) lot.get("open")).longValue(), list.size() - next);
            String registration = id();
            s.db().update(
                            "INSERT INTO serial_registrations(id,tenant_id,lot_id,item_id,warehouse_id,quantity,created_by) VALUES(?,?,?,?,?,?,?)",
                            registration,
                            a.tenant(),
                            lot.get("id"),
                            itemId,
                            lot.get("warehouse_id"),
                            take,
                            a.id());
            for (int i = 0; i < take; i++) {
                String code = list.get(next++);
                String unit = units.create(
                        a,
                        itemId,
                        code,
                        imei,
                        "IN_STOCK",
                        str(lot, "warehouse_id"),
                        str(lot, "id"),
                        registration,
                        str(lot, "number"),
                        "LOT",
                        str(lot, "id"));
                var u = new LinkedHashMap<String, Object>();
                u.put("id", unit);
                u.put("code", code);
                u.put("lotNumber", lot.get("number"));
                u.put("warehouseId", lot.get("warehouse_id"));
                created.add(u);
            }
            var l = new LinkedHashMap<String, Object>();
            l.put("lotId", lot.get("id"));
            l.put("lotNumber", lot.get("number"));
            l.put("count", take);
            perLot.add(l);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("itemId", itemId);
        out.put("sku", sku);
        out.put("count", created.size());
        out.put("withoutCode", open - created.size());
        out.put("lots", perLot);
        out.put("units", created);
        return out;
    }

    private String scope(Actor a, String warehouseId) {
        if (warehouseId == null || warehouseId.isBlank()) return "";
        var w = s.list("SELECT name FROM warehouses WHERE tenant_id=? AND id=?", a.tenant(), warehouseId.strip());
        return w.isEmpty() ? "" : " at " + w.getFirst().get("name");
    }

    @SuppressWarnings("unchecked")
    private static String where(Map<String, Object> out) {
        var lots = (List<Map<String, Object>>) out.get("lots");
        var numbers = lots.stream().map(l -> String.valueOf(l.get("lotNumber"))).toList();
        return " (lot" + (numbers.size() == 1 ? " " : "s ")
                + String.join(", ", numbers.subList(0, Math.min(numbers.size(), 10)))
                + (numbers.size() > 10 ? " and more" : "") + ")";
    }

    private static SqlArrayValue array(List<String> values) {
        return new SqlArrayValue("text", values.toArray(String[]::new));
    }
}
