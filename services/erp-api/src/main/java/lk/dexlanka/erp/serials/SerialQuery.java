package lk.dexlanka.erp.serials;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** V112 (MB-6b) serial reads: units, one unit with its history, the service-desk lookup, pending lots, warranties. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class SerialQuery {
    static final Set<String> STATUSES = Set.of("IN_STOCK", "RESERVED", "SOLD", "RETURNED", "DEFECTIVE", "SCRAPPED");

    private static final String UNIT = """
            SELECT u.id,u.serial_no AS serial,u.item_id,i.sku,i.name AS item_name,u.status,u.warehouse_id,
                   w.name AS warehouse_name,u.lot_id,l.number AS lot_number,u.reserved_transfer_id,u.created_at,u.updated_at
            FROM serial_units u
            JOIN items i ON i.tenant_id=u.tenant_id AND i.id=u.item_id
            LEFT JOIN warehouses w ON w.tenant_id=u.tenant_id AND w.id=u.warehouse_id
            LEFT JOIN lots l ON l.tenant_id=u.tenant_id AND l.id=u.lot_id
            """;

    private static final String WARRANTY = """
            SELECT r.id,r.unit_id,u.serial_no AS serial,r.item_id,i.sku,i.name AS item_name,ss.pos_sale_id AS sale_id,
                   ps.number AS sale_number,r.customer_id,r.customer_name,r.customer_phone,r.warranty_type,r.months,
                   r.starts_on,r.ends_on,r.status,r.void_reason,r.created_at
            FROM warranty_registrations r
            JOIN serial_units u ON u.tenant_id=r.tenant_id AND u.id=r.unit_id
            JOIN items i ON i.tenant_id=r.tenant_id AND i.id=r.item_id
            JOIN serial_sales ss ON ss.tenant_id=r.tenant_id AND ss.id=r.serial_sale_id
            JOIN pos_sales ps ON ps.tenant_id=ss.tenant_id AND ps.id=ss.pos_sale_id
            """;

    private final Store s;

    SerialQuery(Store s) {
        this.s = s;
    }

    /** Readable status for messages: {@code IN_STOCK} → "in stock". */
    static String statusLabel(Object status) {
        return String.valueOf(status).toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    public Map<String, Object> units(
            Actor a, String itemId, String warehouseId, String status, String q, int limit, String before) {
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        require(status == null || STATUSES.contains(status), "Choose a valid serial status");
        String prefix = q == null || q.isBlank() ? null : SerialFormat.normalize(q) + "%";
        var rows = s.list(
                UNIT + """
                WHERE u.tenant_id=?
                  AND (?::text IS NULL OR u.item_id=?)
                  AND (?::text IS NULL OR u.warehouse_id=?)
                  AND (?::text IS NULL OR u.status=?)
                  AND (?::text IS NULL OR u.serial_no LIKE ?)
                  AND (?::text IS NULL OR (u.created_at,u.id) <
                       (SELECT c.created_at,c.id FROM serial_units c WHERE c.tenant_id=u.tenant_id AND c.id=?))
                ORDER BY u.created_at DESC,u.id DESC
                LIMIT ?""",
                a.tenant(),
                blankToNull(itemId),
                blankToNull(itemId),
                blankToNull(warehouseId),
                blankToNull(warehouseId),
                status,
                status,
                prefix,
                prefix,
                blankToNull(before),
                blankToNull(before),
                limit + 1);
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        return out;
    }

    /** One unit row (404 when it is not the actor's). */
    public Map<String, Object> unitRow(Actor a, String unitId) {
        return new LinkedHashMap<>(s.one(UNIT + " WHERE u.tenant_id=? AND u.id=?", a.tenant(), unitId));
    }

    /** One unit with its events, sales and warranties. */
    public Map<String, Object> unit(Actor a, String unitId) {
        return detail(a, unitRow(a, unitId));
    }

    /** Service desk: every unit with exactly this serial (a serial is unique per item, not across items). */
    public Map<String, Object> lookup(Actor a, String serial) {
        String normalized = SerialFormat.normalize(serial);
        require(!normalized.isEmpty(), "Enter a serial number");
        var out = new ArrayList<Map<String, Object>>();
        for (var row : s.list(
                UNIT + " WHERE u.tenant_id=? AND u.serial_no=? ORDER BY i.sku LIMIT 20", a.tenant(), normalized))
            out.add(detail(a, new LinkedHashMap<>(row)));
        return Map.of("items", out);
    }

    private Map<String, Object> detail(Actor a, Map<String, Object> unit) {
        String id = str(unit, "id");
        unit.put(
                "events",
                s.list(
                        """
                        SELECT e.seq,e.event,e.from_status,e.to_status,e.warehouse_id,w.name AS warehouse_name,e.reference,
                               e.source_type,e.source_id,e.note,us.name AS actor_name,e.created_at
                        FROM serial_unit_events e
                        LEFT JOIN warehouses w ON w.tenant_id=e.tenant_id AND w.id=e.warehouse_id
                        LEFT JOIN users us ON us.tenant_id=e.tenant_id AND us.id=e.created_by
                        WHERE e.tenant_id=? AND e.unit_id=? ORDER BY e.seq""",
                        a.tenant(),
                        id));
        unit.put(
                "sales",
                s.list(
                        """
                        SELECT ss.id,ss.pos_sale_id AS sale_id,ps.number AS sale_number,ss.pos_sale_line_id AS sale_line_id,
                               ss.customer_id,ps.customer_name,ss.sold_on,ss.ended_at,ss.end_reason,ss.pos_return_id AS return_id
                        FROM serial_sales ss JOIN pos_sales ps ON ps.tenant_id=ss.tenant_id AND ps.id=ss.pos_sale_id
                        WHERE ss.tenant_id=? AND ss.unit_id=? ORDER BY ss.created_at,ss.id""",
                        a.tenant(),
                        id));
        unit.put(
                "warranties",
                coverage(s.list(
                        WARRANTY + " WHERE r.tenant_id=? AND r.unit_id=? ORDER BY r.created_at,r.id", a.tenant(), id)));
        return unit;
    }

    public Map<String, Object> warranty(Actor a, String warrantyId) {
        return coverage(List.of(new LinkedHashMap<>(
                        s.one(WARRANTY + " WHERE r.tenant_id=? AND r.id=?", a.tenant(), warrantyId))))
                .getFirst();
    }

    /** Adds {@code coverage} and {@code days_left} against today's business date. */
    private static List<Map<String, Object>> coverage(List<Map<String, Object>> rows) {
        LocalDate today = Store.today();
        var out = new ArrayList<Map<String, Object>>();
        for (var r : rows) {
            var row = new LinkedHashMap<>(r);
            LocalDate ends = LocalDate.parse(String.valueOf(row.get("ends_on")));
            boolean active = "ACTIVE".equals(row.get("status"));
            row.put("coverage", !active ? "VOID" : today.isAfter(ends) ? "EXPIRED" : "IN_WARRANTY");
            row.put("days_left", active && !today.isAfter(ends) ? ChronoUnit.DAYS.between(today, ends) + 1 : 0);
            out.add(row);
        }
        return out;
    }

    /** Lots of serial-tracked items with stock on hand and no serials yet (oldest first). */
    public Map<String, Object> pendingLots(Actor a) {
        a.allow("WAREHOUSE", "PLANNER", "QUALITY", "SALES");
        return Map.of(
                "items",
                s.list(
                        """
                        SELECT l.id AS lot_id,l.number AS lot_number,l.item_id,i.sku,i.name AS item_name,l.warehouse_id,
                               w.name AS warehouse_name,b.quantity,l.source_type,l.status AS lot_status,l.created_at
                        FROM lots l
                        JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id AND i.serial_tracked
                        JOIN stock_balances b ON b.tenant_id=l.tenant_id AND b.lot_id=l.id AND b.quantity>0
                        JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id
                        WHERE l.tenant_id=?
                          AND NOT EXISTS (SELECT 1 FROM serial_registrations r WHERE r.tenant_id=l.tenant_id AND r.lot_id=l.id)
                          AND NOT EXISTS (SELECT 1 FROM serial_units u WHERE u.tenant_id=l.tenant_id AND u.lot_id=l.id)
                        ORDER BY l.created_at,l.id
                        LIMIT 200""",
                        a.tenant()));
    }

    /** The serial assignment of a transfer, per line. */
    public Map<String, Object> transfer(Actor a, String transferId) {
        s.one("SELECT id FROM stock_transfers WHERE tenant_id=? AND id=?", a.tenant(), transferId);
        var lines = new ArrayList<Map<String, Object>>();
        for (var line : s.list(
                """
                SELECT tl.id AS line_id,tl.line_no,tl.item_id,i.sku,i.serial_tracked,tl.quantity
                FROM stock_transfer_lines tl JOIN items i ON i.tenant_id=tl.tenant_id AND i.id=tl.item_id
                WHERE tl.tenant_id=? AND tl.transfer_id=? ORDER BY tl.line_no""",
                a.tenant(),
                transferId)) {
            var row = new LinkedHashMap<>(line);
            row.put(
                    "serials",
                    s.db()
                            .queryForList(
                                    """
                                    SELECT u.serial_no FROM serial_transfer_units x
                                    JOIN serial_units u ON u.tenant_id=x.tenant_id AND u.id=x.unit_id
                                    WHERE x.tenant_id=? AND x.transfer_id=? AND x.line_no=? ORDER BY u.serial_no""",
                                    String.class,
                                    a.tenant(),
                                    transferId,
                                    line.get("line_no")));
            lines.add(row);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("transferId", transferId);
        out.put("lines", lines);
        return out;
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.strip();
    }
}
