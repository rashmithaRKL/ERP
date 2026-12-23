package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.require;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Internal operational records. No accounting balance is available until collection, allocation
 * and reversal postings are integrated. A quote is never treated as a receivable or courier debt.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class CodDeliveryQuery {
    private static final Set<String> STATUSES = Set.of("PLANNED", "DISPATCHED", "FAILED", "REFUSED", "RETURNED", "CANCELLED");
    private static final String VISIBLE = """
            WITH visible AS (
                SELECT d.tenant_id,d.id,d.pickup_id,p.number AS pickup_number,p.register_id,p.warehouse_id,
                       d.promised_at,d.goods_total,d.delivery_charge,d.goods_total+d.delivery_charge AS quoted_total,
                       first_event.courier_id,cr.name AS courier,COALESCE(last_event.status,'PLANNED') AS status,
                       (first_event.delivery_id IS NOT NULL AND last_event.status<>'RETURNED') AS in_courier_custody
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
                WHERE d.tenant_id=? AND COALESCE(p.warehouse_id=ANY(?::text[]),true)
                  AND COALESCE(r.warehouse_id=ANY(?::text[]),true)
            )
            """;

    private final Store s;
    private final WarehouseScope warehouses;

    CodDeliveryQuery(Store s, WarehouseScope warehouses) {
        this.s = s;
        this.warehouses = warehouses;
    }

    public Map<String, Object> couriers(Actor a, String after, int limit) {
        a.allow(PosAccess.MANAGERS);
        require(limit >= 1 && limit <= 100, "Choose a page size between 1 and 100");
        var rows = s.list("""
                WITH available AS (SELECT id,name FROM pos_cod_couriers WHERE tenant_id=? AND active)
                SELECT id,name FROM available
                WHERE (?='' OR (name,id)>(SELECT name,id FROM available WHERE id=?))
                ORDER BY name,id LIMIT ?
                """, a.tenant(), after, after, limit + 1);
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        return Map.of("items", items, "next", more ? items.getLast().get("id") : "");
    }

    public Map<String, Object> detail(Actor a, String id) {
        a.allow(PosAccess.MANAGERS);
        var scope = warehouses.snapshot(a);
        var delivery = s.one(VISIBLE + """
                SELECT v.id,v.pickup_id,v.pickup_number,v.register_id,v.warehouse_id,v.status,v.courier_id,v.courier,
                       v.in_courier_custody,v.goods_total,v.delivery_charge,v.quoted_total,
                       to_char(v.promised_at,'YYYY-MM-DD"T"HH24:MI:SS') AS promised_at,
                       d.recipient,d.phone,d.address,d.instructions,d.created_at,d.created_by
                FROM visible v JOIN pos_cod_deliveries d ON d.tenant_id=v.tenant_id AND d.id=v.id
                WHERE v.id=?
                """, a.tenant(), scope.warehouseIds(), scope.warehouseIds(), id);
        var events = s.list("""
                SELECT event_no,status,courier_id,tracking,reason,
                       to_char(occurred_at,'YYYY-MM-DD"T"HH24:MI:SS') AS occurred_at,recorded_at,recorded_by
                FROM pos_cod_events WHERE tenant_id=? AND delivery_id=? ORDER BY event_no
                """, a.tenant(), id);
        var lines = s.list("""
                SELECT pickup_line_id,quantity FROM pos_cod_handover_lines
                WHERE tenant_id=? AND delivery_id=? ORDER BY pickup_line_id
                """, a.tenant(), id);
        var custody = s.list("""
                SELECT c.pickup_line_id,c.lot_id,l.item_id,c.quantity
                FROM pos_cod_custody c JOIN lots l ON l.tenant_id=c.tenant_id AND l.id=c.lot_id
                WHERE c.tenant_id=? AND c.delivery_id=? AND l.warehouse_id=?
                ORDER BY c.pickup_line_id,c.lot_id
                """, a.tenant(), id, delivery.get("warehouse_id"));
        return Map.of(
                "delivery", delivery, "events", events, "lines", lines, "custody", custody, "balancesAvailable", false);
    }

    /** Promised dates are inclusive local business dates. Counts and totals always cover the full filtered set. */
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
        require(limit >= 1 && limit <= 100, "Choose a page size between 1 and 100");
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
        } else sql.append(" AND status NOT IN ('CANCELLED','RETURNED')");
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
                SELECT COUNT(*) AS deliveries,COUNT(*) FILTER (WHERE in_courier_custody) AS with_courier,
                       COUNT(*) FILTER (WHERE status IN ('FAILED','REFUSED')) AS exceptions,
                       COALESCE(SUM(quoted_total),0) AS quoted_total,
                       COALESCE(SUM(delivery_charge),0) AS delivery_charge
                FROM filtered
                """, args.toArray());
        sql.append("""
                SELECT id,pickup_id,pickup_number,register_id,warehouse_id,
                       to_char(promised_at,'YYYY-MM-DD"T"HH24:MI:SS') AS promised_at,status,courier_id,courier,
                       in_courier_custody,goods_total,delivery_charge,quoted_total
                FROM filtered
                """);
        if (after != null && !after.isBlank()) {
            sql.append(" WHERE (promised_at,id)>(SELECT promised_at,id FROM filtered WHERE id=?)");
            args.add(after);
        }
        args.add(limit + 1);
        var rows = s.list(sql + " ORDER BY filtered.promised_at,id LIMIT ?", args.toArray());
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        return Map.of(
                "items",
                items,
                "next",
                more ? items.getLast().get("id") : "",
                "totals",
                totals,
                "balancesAvailable",
                false);
    }
}
