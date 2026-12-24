package lk.dexlanka.erp.serials;

import static lk.dexlanka.erp.platform.Store.require;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V122 unit-barcode reads: a product's unit codes with their status, place, label printing and sale (the receipt only
 * for {@link SerialQuery#sees}), a summary of its stock with and without codes, and whether a scanned code is free.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class UnitCodeQuery {
    private static final String ROW = """
            SELECT u.id,u.serial_no AS code,u.status,u.warehouse_id,w.name AS warehouse_name,u.lot_id,
                   l.number AS lot_number,l.expiry_date,u.created_at,lb.first_printed_at,lb.last_printed_at AS printed_at,
                   COALESCE(lb.print_count,0) AS print_count,ss.sold_on,ss.pos_sale_id AS sale_id,ps.number AS sale_number,
                   ps.cashier_id AS receipt_cashier_id
            FROM serial_units u
            LEFT JOIN warehouses w ON w.tenant_id=u.tenant_id AND w.id=u.warehouse_id
            LEFT JOIN lots l ON l.tenant_id=u.tenant_id AND in_company(l.company_id) AND l.id=u.lot_id
            LEFT JOIN serial_unit_labels lb ON lb.tenant_id=u.tenant_id AND lb.unit_id=u.id
            LEFT JOIN serial_sales ss ON ss.tenant_id=u.tenant_id AND ss.unit_id=u.id AND ss.ended_at IS NULL
            LEFT JOIN pos_sales ps ON ps.tenant_id=ss.tenant_id AND ps.id=ss.pos_sale_id
            """;

    private final Store s;
    private final UnitCodes codes;

    UnitCodeQuery(Store s, UnitCodes codes) {
        this.s = s;
        this.codes = codes;
    }

    /**
     * One page of a product's unit codes, oldest first and by code within a batch ({@code after} = the last id of the
     * previous page; a code is unique within its product), with the
     * product and the summary. {@code printed} is {@code yes} or {@code no}; {@code q} matches any part of the code.
     */
    public Map<String, Object> list(
            Actor a, String itemId, String status, String printed, String q, int limit, String after) {
        require(limit >= 1 && limit <= 500, "Choose a page size between 1 and 500");
        require(status == null || status.isBlank() || SerialQuery.STATUSES.contains(status), "Choose a valid status");
        require(printed == null || printed.isBlank() || printed.matches("yes|no"), "Choose printed yes or no");
        var item = s.one(
                "SELECT id,sku,name,uom,serial_tracked,serial_format FROM items WHERE tenant_id=? AND id=?",
                a.tenant(),
                itemId);
        String st = blankToNull(status);
        String pr = blankToNull(printed);
        String part = q == null || q.isBlank() ? null : SerialFormat.normalize(q);
        String cursor = blankToNull(after);
        var rows = s.list(ROW + """
                WHERE u.tenant_id=? AND u.item_id=?
                  AND (?::text IS NULL OR u.status=?)
                  AND (?::text IS NULL OR (lb.unit_id IS NOT NULL) = (?='yes'))
                  AND (?::text IS NULL OR strpos(u.serial_no,?)>0)
                  AND (?::text IS NULL OR (u.created_at,u.serial_no) >
                       (SELECT c.created_at,c.serial_no FROM serial_units c WHERE c.tenant_id=u.tenant_id AND c.id=?))
                ORDER BY u.created_at,u.serial_no
                LIMIT ?""", a.tenant(), itemId, st, st, pr, pr, part, part, cursor, cursor, limit + 1);
        boolean more = rows.size() > limit;
        var page = (more ? rows.subList(0, limit) : rows)
                .stream().map(r -> guard(a, r)).toList();
        var out = new LinkedHashMap<String, Object>();
        out.put("item", item);
        out.put("summary", summary(a, itemId));
        out.put("items", page);
        out.put("next", more ? page.getLast().get("id") : "");
        return out;
    }

    /** Units by status, how many in-stock units were never printed, and stock without a code per location. */
    Map<String, Object> summary(Actor a, String itemId) {
        var counts = new LinkedHashMap<String, Object>();
        for (var st : List.of("IN_STOCK", "RESERVED", "SOLD", "RETURNED", "DEFECTIVE", "SCRAPPED")) counts.put(st, 0L);
        long total = 0;
        for (var row : s.list(
                "SELECT status,COUNT(*) AS n FROM serial_units WHERE tenant_id=? AND item_id=? GROUP BY status",
                a.tenant(),
                itemId)) {
            long n = ((Number) row.get("n")).longValue();
            counts.put(String.valueOf(row.get("status")), n);
            total += n;
        }
        long notPrinted = ((Number) s.one("""
                        SELECT COUNT(*) AS n FROM serial_units u
                        WHERE u.tenant_id=? AND u.item_id=? AND u.status='IN_STOCK'
                          AND NOT EXISTS (SELECT 1 FROM serial_unit_labels lb WHERE lb.tenant_id=u.tenant_id AND lb.unit_id=u.id)""", a.tenant(), itemId).get("n")).longValue();
        var places = s.list("""
                SELECT x.warehouse_id,w.name AS warehouse_name,SUM(x.on_hand)::bigint AS on_hand,
                       SUM(GREATEST(x.on_hand-x.registered,0))::bigint AS without_code
                FROM (SELECT l.warehouse_id,FLOOR(COALESCE(b.quantity,0)) AS on_hand,
                             (SELECT COUNT(*) FROM serial_units u
                              WHERE u.tenant_id=l.tenant_id AND u.lot_id=l.id AND u.status<>'SOLD') AS registered
                      FROM lots l
                      LEFT JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                      WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=? AND l.status<>'REJECTED') x
                JOIN warehouses w ON w.tenant_id=? AND w.id=x.warehouse_id
                GROUP BY x.warehouse_id,w.name
                HAVING SUM(x.on_hand)>0
                ORDER BY w.name,x.warehouse_id""", a.tenant(), itemId, a.tenant());
        long without = places.stream()
                .mapToLong(p -> ((Number) p.get("without_code")).longValue())
                .sum();
        var out = new LinkedHashMap<String, Object>();
        out.put("total", total);
        out.put("statuses", counts);
        out.put("not_printed", notPrinted);
        out.put("without_code", without);
        out.put("locations", places);
        return out;
    }

    /** Whether a scanned code can become a new unit code of the product: {@code {code, free, reason}}. */
    public Map<String, Object> check(Actor a, String itemId, String code) {
        var item = s.one("SELECT sku,serial_format FROM items WHERE tenant_id=? AND id=?", a.tenant(), itemId);
        var out = new LinkedHashMap<String, Object>();
        String normalized;
        try {
            normalized = SerialFormat.check(
                    code, String.valueOf(item.get("serial_format")), String.valueOf(item.get("sku")));
        } catch (ResponseStatusException e) {
            out.put("code", SerialFormat.normalize(code));
            out.put("free", false);
            out.put("reason", e.getReason());
            return out;
        }
        String problem = codes.problem(a, itemId, normalized);
        out.put("code", normalized);
        out.put("free", problem == null);
        out.put("reason", problem == null ? "" : problem);
        return out;
    }

    private static Map<String, Object> guard(Actor a, Map<String, Object> row) {
        var out = new LinkedHashMap<>(row);
        if (!SerialQuery.sees(a, out.remove("receipt_cashier_id"))) {
            out.put("sale_id", null);
            out.put("sale_number", null);
        }
        return out;
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.strip();
    }
}
