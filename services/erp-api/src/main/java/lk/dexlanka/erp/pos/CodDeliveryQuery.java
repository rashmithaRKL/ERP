package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.require;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V116 cash-on-delivery reads, scoped to the actor's warehouses. Balances come from the posted records: the COD tender of
 * the delivery's sale, the active collections, and the remittance lines that settled them.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class CodDeliveryQuery {
    private static final Set<String> STATUSES =
            Set.of("PLANNED", "DISPATCHED", "FAILED", "REFUSED", "DELIVERED", "RETURNED", "CANCELLED");

    /** Active collections with what each still has with the courier (collection {@code c}). */
    private static final String HELD = """
            (c.amount-COALESCE((SELECT SUM(l.amount) FROM pos_cod_remittance_lines l
                                WHERE l.tenant_id=c.tenant_id AND l.collection_id=c.id),0))""";

    private static final String ACTIVE = """
            (NOT EXISTS (SELECT 1 FROM pos_cod_collection_reversals r
                         WHERE r.tenant_id=c.tenant_id AND r.collection_id=c.id))""";

    private static final String VISIBLE = """
            WITH visible AS (
                SELECT d.tenant_id,d.id,d.pickup_id,p.number AS pickup_number,p.register_id,p.warehouse_id,
                       d.promised_at,d.goods_total,d.delivery_charge,d.goods_total+d.delivery_charge AS quoted_total,
                       first_event.courier_id,cr.name AS courier,COALESCE(last_event.status,'PLANNED') AS status,
                       (first_event.delivery_id IS NOT NULL AND last_event.status NOT IN ('RETURNED','DELIVERED'))
                           AS in_courier_custody,
                       cs.sale_id,ps.number AS sale_number,COALESCE(cs.cod_amount,0) AS cod_amount,
                       money.collected,COALESCE(cs.cod_amount,0)-money.collected AS customer_due,
                       money.with_courier,money.collected-money.with_courier AS remitted
                FROM pos_cod_deliveries d
                JOIN pos_pickup_orders p ON p.tenant_id=d.tenant_id AND p.id=d.pickup_id
                JOIN pos_registers r ON r.tenant_id=p.tenant_id AND r.id=p.register_id
                LEFT JOIN pos_cod_events first_event
                  ON first_event.tenant_id=d.tenant_id AND first_event.delivery_id=d.id AND first_event.event_no=1
                 AND first_event.status='DISPATCHED'
                LEFT JOIN pos_cod_couriers cr ON cr.tenant_id=d.tenant_id AND cr.id=first_event.courier_id
                LEFT JOIN LATERAL (
                    SELECT status FROM pos_cod_events e
                    WHERE e.tenant_id=d.tenant_id AND e.delivery_id=d.id ORDER BY event_no DESC LIMIT 1
                ) last_event ON true
                LEFT JOIN pos_cod_sales cs ON cs.tenant_id=d.tenant_id AND cs.delivery_id=d.id
                LEFT JOIN pos_sales ps ON ps.tenant_id=cs.tenant_id AND ps.id=cs.sale_id
                LEFT JOIN LATERAL (
                    SELECT COALESCE(SUM(c.amount),0) AS collected,COALESCE(SUM(%s),0) AS with_courier
                    FROM pos_cod_collections c
                    WHERE c.tenant_id=d.tenant_id AND c.delivery_id=d.id AND %s
                ) money ON true
                WHERE d.tenant_id=? AND COALESCE(p.warehouse_id=ANY(?::text[]),true)
                  AND COALESCE(r.warehouse_id=ANY(?::text[]),true)
            )
            """.formatted(HELD, ACTIVE);

    private final Store s;
    private final WarehouseScope warehouses;

    CodDeliveryQuery(Store s, WarehouseScope warehouses) {
        this.s = s;
        this.warehouses = warehouses;
    }

    private static void limit(int limit) {
        require(limit >= 1 && limit <= 100, "Choose a page size between 1 and 100");
    }

    private static Map<String, Object> page(List<Map<String, Object>> rows, int limit, Map<String, Object> extra) {
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        out.putAll(extra);
        return out;
    }

    /** Active couriers and the cash each still holds in the actor's warehouses. */
    public Map<String, Object> couriers(Actor a, String after, int limit) {
        a.allow(PosAccess.READERS);
        limit(limit);
        var scope = warehouses.snapshot(a);
        var rows = s.list("""
                WITH available AS (
                    SELECT k.id,k.name,
                           COALESCE((SELECT SUM(%s) FROM pos_cod_collections c
                                     JOIN pos_cod_deliveries d ON d.tenant_id=c.tenant_id AND d.id=c.delivery_id
                                     JOIN pos_pickup_orders p ON p.tenant_id=d.tenant_id AND p.id=d.pickup_id
                                     WHERE c.tenant_id=k.tenant_id AND c.courier_id=k.id AND %s
                                       AND COALESCE(p.warehouse_id=ANY(?::text[]),true)),0) AS with_courier
                    FROM pos_cod_couriers k WHERE k.tenant_id=? AND k.active)
                SELECT id,name,with_courier FROM available
                WHERE (?='' OR (name,id)>(SELECT name,id FROM available WHERE id=?))
                ORDER BY name,id LIMIT ?
                """.formatted(HELD, ACTIVE), scope.warehouseIds(), a.tenant(), after, after, limit + 1);
        return page(rows, limit, Map.of());
    }

    public Map<String, Object> detail(Actor a, String id) {
        a.allow(PosAccess.MANAGERS);
        var scope = warehouses.snapshot(a);
        var delivery = s.one(VISIBLE + """
                SELECT v.id,v.pickup_id,v.pickup_number,v.register_id,v.warehouse_id,v.status,v.courier_id,v.courier,
                       v.in_courier_custody,v.goods_total,v.delivery_charge,v.quoted_total,
                       to_char(v.promised_at,'YYYY-MM-DD"T"HH24:MI:SS') AS promised_at,
                       d.recipient,d.phone,d.address,d.instructions,d.created_at,d.created_by,
                       v.cod_amount,v.collected,v.customer_due,v.with_courier,v.remitted,v.sale_id,v.sale_number
                FROM visible v JOIN pos_cod_deliveries d ON d.tenant_id=v.tenant_id AND d.id=v.id
                WHERE v.id=?
                """, a.tenant(), scope.warehouseIds(), scope.warehouseIds(), id);
        var events = s.list("""
                SELECT event_no,status,courier_id,tracking,reason,proof,
                       to_char(occurred_at,'YYYY-MM-DD"T"HH24:MI:SS') AS occurred_at,recorded_at,recorded_by
                FROM pos_cod_events WHERE tenant_id=? AND delivery_id=? ORDER BY event_no
                """, a.tenant(), id);
        var lines = s.list("""
                SELECT pickup_line_id,quantity FROM pos_cod_handover_lines
                WHERE tenant_id=? AND delivery_id=? ORDER BY pickup_line_id
                """, a.tenant(), id);
        var custody = s.list("""
                SELECT c.pickup_line_id,c.lot_id,l.item_id,c.quantity
                FROM pos_cod_custody c JOIN lots l ON l.tenant_id=c.tenant_id AND in_company(l.company_id) AND l.id=c.lot_id
                WHERE c.tenant_id=? AND c.delivery_id=? AND l.warehouse_id=?
                ORDER BY c.pickup_line_id,c.lot_id
                """, a.tenant(), id, delivery.get("warehouse_id"));
        var collections = s.list("""
                SELECT c.id,c.number,c.amount,%s AS with_courier,
                       to_char(c.collected_at,'YYYY-MM-DD"T"HH24:MI:SS') AS collected_at,c.posting_date,c.reference,
                       c.entry_id,c.created_by,CASE WHEN %s THEN 'ACTIVE' ELSE 'REVERSED' END AS status
                FROM pos_cod_collections c WHERE c.tenant_id=? AND c.delivery_id=? ORDER BY c.created_at,c.id
                """.formatted(HELD, ACTIVE), a.tenant(), id);
        var balances = new LinkedHashMap<String, Object>();
        for (String k : List.of("cod_amount", "collected", "customer_due", "with_courier", "remitted"))
            balances.put(k, delivery.get(k));
        var out = new LinkedHashMap<String, Object>();
        out.put("delivery", delivery);
        out.put("events", events);
        out.put("lines", lines);
        out.put("custody", custody);
        out.put(
                "sale",
                delivery.get("sale_id") == null
                        ? null
                        : Map.of("id", delivery.get("sale_id"), "number", delivery.get("sale_number")));
        out.put("collections", collections);
        out.put("balances", balances);
        out.put("balancesAvailable", true);
        return out;
    }

    /**
     * Deliveries still in operation, and delivered ones with money due from the customer or held by the courier
     * (without {@code status}); or one status. Promised dates are inclusive local business dates. Totals cover the full
     * filtered set.
     */
    public Map<String, Object> outstanding(
            Actor a,
            String registerId,
            String courierId,
            String status,
            LocalDate from,
            LocalDate to,
            String after,
            int limit) {
        a.allow(PosAccess.BACK_OFFICE);
        limit(limit);
        require(status == null || status.isBlank() || STATUSES.contains(status), "Choose a delivery status");
        require(from == null || to == null || !from.isAfter(to), "Choose dates in order");
        var scope = warehouses.snapshot(a);
        var args = new ArrayList<Object>();
        args.add(a.tenant());
        args.add(scope.warehouseIds());
        args.add(scope.warehouseIds());
        var sql = new StringBuilder(VISIBLE).append(", filtered AS (SELECT * FROM visible WHERE true");
        if (registerId != null && !registerId.isBlank()) {
            sql.append(" AND register_id=?");
            args.add(registerId);
        }
        if (courierId != null && !courierId.isBlank()) {
            sql.append(" AND courier_id=?");
            args.add(courierId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND status=?");
            args.add(status);
        } else
            sql.append(" AND (status IN ('PLANNED','DISPATCHED','FAILED','REFUSED')"
                    + " OR (status='DELIVERED' AND (customer_due>0 OR with_courier>0)))");
        if (from != null) {
            sql.append(" AND promised_at>=?");
            args.add(from.atStartOfDay());
        }
        if (to != null) {
            sql.append(" AND promised_at < ?::date + 1");
            args.add(to);
        }
        sql.append(") ");
        var totals = s.one(sql + """
                SELECT COUNT(*) AS deliveries,COUNT(*) FILTER (WHERE in_courier_custody) AS with_courier_goods,
                       COUNT(*) FILTER (WHERE status IN ('FAILED','REFUSED')) AS exceptions,
                       COALESCE(SUM(quoted_total),0) AS quoted_total,
                       COALESCE(SUM(delivery_charge),0) AS delivery_charge,
                       COALESCE(SUM(cod_amount),0) AS cod_amount,COALESCE(SUM(customer_due),0) AS customer_due,
                       COALESCE(SUM(collected),0) AS collected,COALESCE(SUM(with_courier),0) AS with_courier,
                       COALESCE(SUM(remitted),0) AS remitted
                FROM filtered
                """, args.toArray());
        sql.append("""
                SELECT id,pickup_id,pickup_number,register_id,warehouse_id,
                       to_char(promised_at,'YYYY-MM-DD"T"HH24:MI:SS') AS promised_at,status,courier_id,courier,
                       in_courier_custody,goods_total,delivery_charge,quoted_total,
                       sale_id,sale_number,cod_amount,collected,customer_due,with_courier,remitted
                FROM filtered
                """);
        if (after != null && !after.isBlank()) {
            sql.append(" WHERE (promised_at,id)>(SELECT promised_at,id FROM filtered WHERE id=?)");
            args.add(after);
        }
        args.add(limit + 1);
        var rows = s.list(sql + " ORDER BY filtered.promised_at,id LIMIT ?", args.toArray());
        var extra = new LinkedHashMap<String, Object>();
        extra.put("totals", totals);
        extra.put("balancesAvailable", true);
        return page(rows, limit, extra);
    }

    /** Collections, newest first; {@code open}: active ones the courier still holds (the remittance form). */
    public Map<String, Object> collections(Actor a, String courierId, boolean open, String after, int limit) {
        a.allow(PosAccess.READERS);
        limit(limit);
        var scope = warehouses.snapshot(a);
        var where = new StringBuilder(
                "c.tenant_id=? AND COALESCE(p.warehouse_id=ANY(?::text[]),true) AND (?='' OR c.courier_id=?)");
        if (open)
            where.append(" AND ").append(ACTIVE).append(" AND ").append(HELD).append(">0");
        var rows = s.list(
                """
                WITH listed AS (
                    SELECT c.id,c.number,c.delivery_id,p.number AS pickup_number,p.register_id,c.courier_id,
                           k.name AS courier,c.amount,c.amount-%s AS remitted,%s AS with_courier,
                           to_char(c.collected_at,'YYYY-MM-DD"T"HH24:MI:SS') AS collected_at,c.reference,
                           CASE WHEN %s THEN 'ACTIVE' ELSE 'REVERSED' END AS status,c.created_at
                    FROM pos_cod_collections c
                    JOIN pos_cod_couriers k ON k.tenant_id=c.tenant_id AND k.id=c.courier_id
                    JOIN pos_cod_deliveries d ON d.tenant_id=c.tenant_id AND d.id=c.delivery_id
                    JOIN pos_pickup_orders p ON p.tenant_id=d.tenant_id AND p.id=d.pickup_id
                    WHERE %s)
                SELECT id,number,delivery_id,pickup_number,register_id,courier_id,courier,amount,remitted,with_courier,
                       collected_at,reference,status
                FROM listed
                WHERE (?='' OR (created_at,id)<(SELECT created_at,id FROM listed WHERE id=?))
                ORDER BY created_at DESC,id DESC LIMIT ?
                """.formatted(HELD, HELD, ACTIVE, where),
                a.tenant(),
                scope.warehouseIds(),
                courierId,
                courierId,
                after,
                after,
                limit + 1);
        return page(rows, limit, Map.of());
    }

    private static final String REMITTANCES = """
            SELECT m.id,m.number,m.courier_id,k.name AS courier,m.register_id,g.code AS register,m.session_id,
                   x.number AS session_number,m.business_date,m.reference,m.gross,m.fee,m.received,m.variance,
                   m.variance_reason,
                   m.entry_id,m.override_id,m.created_by,m.created_at
            FROM pos_cod_remittances m
            JOIN pos_cod_couriers k ON k.tenant_id=m.tenant_id AND k.id=m.courier_id
            JOIN pos_registers g ON g.tenant_id=m.tenant_id AND g.id=m.register_id
            JOIN pos_sessions x ON x.tenant_id=m.tenant_id AND x.id=m.session_id
            WHERE m.tenant_id=? AND COALESCE(g.warehouse_id=ANY(?::text[]),true)""";

    public Map<String, Object> remittances(
            Actor a, String courierId, LocalDate from, LocalDate to, String after, int limit) {
        a.allow(PosAccess.BACK_OFFICE);
        limit(limit);
        require(from == null || to == null || !from.isAfter(to), "Choose dates in order");
        var scope = warehouses.snapshot(a);
        var args = new ArrayList<Object>();
        args.add(a.tenant());
        args.add(scope.warehouseIds());
        var sql = new StringBuilder("WITH listed AS (" + REMITTANCES);
        if (courierId != null && !courierId.isBlank()) {
            sql.append(" AND m.courier_id=?");
            args.add(courierId);
        }
        if (from != null) {
            sql.append(" AND m.business_date>=?");
            args.add(from);
        }
        if (to != null) {
            sql.append(" AND m.business_date<=?");
            args.add(to);
        }
        sql.append(") ");
        var totals = s.one(sql + """
                SELECT COUNT(*) AS remittances,COALESCE(SUM(gross),0) AS gross,COALESCE(SUM(fee),0) AS fee,
                       COALESCE(SUM(received),0) AS received,COALESCE(SUM(variance),0) AS variance FROM listed""", args.toArray());
        sql.append("SELECT * FROM listed");
        if (after != null && !after.isBlank()) {
            sql.append(
                    " WHERE (business_date,created_at,id)<(SELECT business_date,created_at,id FROM listed WHERE id=?)");
            args.add(after);
        }
        args.add(limit + 1);
        var rows = s.list(sql + " ORDER BY business_date DESC,created_at DESC,id DESC LIMIT ?", args.toArray());
        return page(rows, limit, Map.of("totals", totals));
    }

    public Map<String, Object> remittance(Actor a, String id) {
        a.allow(PosAccess.BACK_OFFICE);
        var scope = warehouses.snapshot(a);
        var rows = s.list(REMITTANCES + " AND m.id=?", a.tenant(), scope.warehouseIds(), id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Remittance not found");
        var allocations = s.list("""
                SELECT l.collection_id,c.number,c.delivery_id,p.number AS pickup_number,l.amount
                FROM pos_cod_remittance_lines l
                JOIN pos_cod_collections c ON c.tenant_id=l.tenant_id AND c.id=l.collection_id
                JOIN pos_cod_deliveries d ON d.tenant_id=c.tenant_id AND d.id=c.delivery_id
                JOIN pos_pickup_orders p ON p.tenant_id=d.tenant_id AND p.id=d.pickup_id
                WHERE l.tenant_id=? AND l.remittance_id=? ORDER BY c.number
                """, a.tenant(), id);
        return Map.of("remittance", rows.getFirst(), "allocations", allocations);
    }
}
