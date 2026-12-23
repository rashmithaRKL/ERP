package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class PosCakeProduction {
    private static final List<String> STAGES = List.of("AWAITING_PRODUCTION", "IN_PRODUCTION", "READY");
    private static final String DUE_FOR_READ =
            "p.cod_delivery_id IS NULL AND p.expires_at<=(transaction_timestamp() AT TIME ZONE 'Asia/Colombo')";
    static final String EFFECTIVE_STATUS =
            "(CASE WHEN p.status='OPEN' AND " + DUE_FOR_READ + " THEN 'EXPIRED' ELSE p.status END)";
    static final String LEGACY_STATUS =
            "CASE " + EFFECTIVE_STATUS + " WHEN 'EXPIRED' THEN 'CANCELLED' ELSE p.status END AS status";
    static final String PROJECTION = """
            , p.version, p.customer_reference, p.cod_delivery_id,
              CASE WHEN p.status='COLLECTED' THEN 'COMPLETED' ELSE %s END AS order_status,
              TO_CHAR(p.expires_at,'YYYY-MM-DD"T"HH24:MI') AS expires_at,
              CASE WHEN p.status='EXPIRED' THEN p.closed_at END AS expired_at,
              CASE WHEN p.status='COLLECTED' THEN 'COLLECTED'
                   WHEN p.status IN ('CANCELLED','EXPIRED') THEN 'RELEASED'
                   WHEN p.kind='RESERVATION' THEN 'HELD'
                   ELSE COALESCE(p.cake_stage,'AWAITING_PRODUCTION') END AS fulfilment_status,
              CASE WHEN p.kind='CAKE' THEN
                  (COALESCE(p.cake_details,'{}'::jsonb) || jsonb_build_object(
                      'production_at', TO_CHAR(p.production_at,'YYYY-MM-DD"T"HH24:MI'),
                      'maker_id', p.maker_id))::text
              END AS cake_json
            """.formatted(EFFECTIVE_STATUS);
    private static final String SCOPED_ORDERS = """
            FROM pos_pickup_orders p
            JOIN pos_registers r ON r.tenant_id=p.tenant_id AND r.id=p.register_id
            JOIN partners c ON c.tenant_id=p.tenant_id AND c.id=p.customer_id
            LEFT JOIN customer_receipts receipt ON receipt.tenant_id=p.tenant_id AND receipt.id=p.advance_receipt_id
            LEFT JOIN pos_sales sale ON sale.tenant_id=p.tenant_id AND sale.id=p.sale_id
            WHERE p.tenant_id=?
              AND COALESCE(p.warehouse_id=ANY(?::text[]), true)
              AND COALESCE(r.warehouse_id=ANY(?::text[]), true)
            """;
    private static final String SUMMARY = """
            SELECT p.id,p.number,p.kind,%s,p.register_id,p.warehouse_id,r.name AS register_name,c.name AS customer,
                   TO_CHAR(p.pickup_at,'YYYY-MM-DD"T"HH24:MI') AS pickup_at,p.instructions,p.quoted_total,
                   p.advance_amount,receipt.number AS advance_receipt,sale.number AS sale_number,p.cancellation_reason,
                   CASE WHEN p.status='EXPIRED' THEN COALESCE(receipt.unallocated_amount,0) END AS advance_available_as_credit
            """.formatted(LEGACY_STATUS) + PROJECTION;
    private static final String SCHEDULE_TIME = "COALESCE(p.production_at,p.pickup_at)";

    private final Store s;
    private final WarehouseScope warehouses;

    PosCakeProduction(Store s, WarehouseScope warehouses) {
        this.s = s;
        this.warehouses = warehouses;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> schedule(
            Actor a, String from, String to, String registerId, String makerId, String stage, String after, int limit) {
        a.allow(PosAccess.MANAGERS);
        require(limit >= 1 && limit <= 100, "Choose a page size between 1 and 100");
        require(
                stage.isEmpty()
                        || STAGES.contains(stage)
                        || List.of("COLLECTED", "RELEASED").contains(stage),
                "Choose a cake fulfilment status");
        LocalDateTime start = localTime(from);
        LocalDateTime end = localTime(to);
        require(
                start != null && end != null && end.isAfter(start) && !end.isAfter(start.plusDays(93)),
                "Choose a production date range of up to 93 days");
        var scope = warehouses.snapshot(a);
        String filtered = "SELECT * FROM (" + SUMMARY + ", " + SCHEDULE_TIME + " AS scheduled_at " + SCOPED_ORDERS
                + " AND p.kind='CAKE' AND " + SCHEDULE_TIME + ">=? AND " + SCHEDULE_TIME + "<?"
                + " AND (?='' OR p.register_id=?) AND (?='' OR p.maker_id=?)) schedule"
                + " WHERE (?='' OR fulfilment_status=?)";
        var args = scopeArgs(a, scope);
        args.addAll(List.of(start, end, registerId, registerId, makerId, makerId, stage, stage));
        if (!after.isBlank()) {
            var cursorArgs = new ArrayList<>(args);
            cursorArgs.add(after);
            var cursor = s.list("SELECT scheduled_at FROM (" + filtered + ") page WHERE id=?", cursorArgs.toArray());
            if (cursor.isEmpty()) return Map.of("items", List.of(), "next", "");
            filtered += " AND (scheduled_at,id)>(?,?)";
            args.add(cursor.getFirst().get("scheduled_at"));
            args.add(after);
        }
        args.add(limit + 1);
        var rows = s.list(filtered + " ORDER BY scheduled_at,id LIMIT ?", args.toArray());
        var items = rows.subList(0, Math.min(limit, rows.size()));
        for (var item : items) {
            item.remove("scheduled_at");
            unpack(item);
        }
        return Map.of(
                "items", items, "next", rows.size() > limit ? items.getLast().get("id") : "");
    }

    @Transactional(readOnly = true)
    public Map<String, Object> detail(Actor a, String id) {
        a.allow(PosAccess.MANAGERS);
        return unpack(find(a, warehouses.snapshot(a), id, false));
    }

    @Transactional
    public Map<String, Object> update(Actor a, String id, ObjectNode command, String key) {
        a.allow(PosAccess.MANAGERS);
        JsonNode version = command.path("expectedVersion");
        require(
                version.isIntegralNumber() && version.canConvertToInt() && version.intValue() >= 0,
                "Send the current pickup version");
        require(
                command.has("productionAt") || command.has("makerId") || command.has("fulfilmentStatus"),
                "Choose a production change");
        String action = "pos-cake-production:" + a.id() + ":" + id;
        s.lock(a);
        var scope = warehouses.lockedSnapshot(a);
        var order = find(a, scope, id, true);
        return s.once(a, key, action, command, () -> {
            require(
                    "CAKE".equals(order.get("kind")) && "OPEN".equals(order.get("status")),
                    "Only an open cake order can be updated");
            require(
                    version.intValue() == ((Number) order.get("version")).intValue(),
                    "The pickup changed. Refresh the order and try again");
            var productionAt = command.has("productionAt")
                    ? productionTime(text(command, "productionAt", 16), localTime(str(order, "pickup_at")))
                    : order.get("production_at");
            String maker = command.has("makerId")
                    ? validMaker(a, str(order, "warehouse_id"), text(command, "makerId", 80))
                    : (String) order.get("maker_id");
            String currentStage = str(order, "fulfilment_status");
            String stage = command.has("fulfilmentStatus") ? text(command, "fulfilmentStatus", 24) : currentStage;
            require(
                    stage != null
                            && (stage.equals(currentStage)
                                    || STAGES.indexOf(stage) == STAGES.indexOf(currentStage) + 1),
                    "Move the cake to the next production stage");
            String reason = text(command, "reason", 200);
            s.db().update("""
                    UPDATE pos_pickup_orders SET production_at=?,maker_id=?,cake_stage=?,version=version+1
                    WHERE tenant_id=? AND id=?
                    """, productionAt, maker, stage, a.tenant(), id);
            String audit = currentStage + " → " + stage;
            if (command.has("productionAt"))
                audit += ". Production time: " + (productionAt == null ? "cleared" : productionAt);
            if (command.has("makerId")) audit += ". Maker: " + (maker == null ? "cleared" : maker);
            if (reason != null && !reason.isBlank()) audit += ". " + reason;
            s.audit(a, "POS_CAKE_PRODUCTION_UPDATED", str(order, "number"), audit, "POS_PICKUP", id);
            return unpack(find(a, scope, id, false));
        });
    }

    private Map<String, Object> find(Actor a, WarehouseScope.Snapshot scope, String id, boolean lock) {
        var args = scopeArgs(a, scope);
        args.add(id);
        var rows = s.list(
                SUMMARY + ", p.production_at,p.maker_id " + SCOPED_ORDERS + " AND p.id=?"
                        + (lock ? " FOR UPDATE OF p,r" : ""),
                args.toArray());
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Pickup order not found");
        return rows.getFirst();
    }

    private static ArrayList<Object> scopeArgs(Actor a, WarehouseScope.Snapshot scope) {
        var args = new ArrayList<Object>();
        args.add(a.tenant());
        args.add(scope.warehouseIds());
        args.add(scope.warehouseIds());
        return args;
    }

    Map<String, Object> unpack(Map<String, Object> row) {
        Object cake = row.remove("cake_json");
        row.remove("production_at");
        row.remove("maker_id");
        row.put("cake", cake == null ? null : s.decode(cake.toString()));
        return row;
    }

    String validMaker(Actor a, String warehouse, String maker) {
        if (maker == null || maker.isBlank()) return null;
        String makerId = maker.strip();
        require(
                !s.list("""
                SELECT u.id
                FROM users u JOIN warehouses w ON w.tenant_id=u.tenant_id AND w.id=?
                WHERE u.tenant_id=? AND u.id=? AND u.active
                  AND (NOT u.warehouse_scoped
                       OR EXISTS (SELECT 1 FROM user_site_grants g
                                  WHERE g.tenant_id=u.tenant_id AND g.user_id=u.id AND g.site_id=w.factory_id)
                       OR EXISTS (SELECT 1 FROM user_warehouse_grants g
                                  WHERE g.tenant_id=u.tenant_id AND g.user_id=u.id AND g.warehouse_id=w.id))
                """, warehouse, a.tenant(), makerId).isEmpty(),
                "Choose an active maker assigned to this warehouse");
        return makerId;
    }

    static LocalDateTime productionTime(String value, LocalDateTime pickup) {
        LocalDateTime time = localTime(value);
        require(time == null || !time.isAfter(pickup), "Production must be scheduled by the pickup time");
        return time;
    }

    static LocalDateTime localTime(String value) {
        if (value == null) return null;
        try {
            if (value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}")) {
                return LocalDateTime.parse(value);
            }
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid local date and time");
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use YYYY-MM-DDTHH:mm in Asia/Colombo time");
    }

    private static String text(ObjectNode command, String field, int limit) {
        JsonNode value = command.get(field);
        if (value == null || value.isNull()) return null;
        if (!value.isTextual() || value.textValue().length() > limit)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid " + field);
        return value.textValue().strip();
    }
}
