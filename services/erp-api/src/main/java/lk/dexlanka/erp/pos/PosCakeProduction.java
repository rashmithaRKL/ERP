package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.LocalDate;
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
    private static final String COLLECTIONS =
            "FROM pos_pickup_collections pc WHERE pc.tenant_id=p.tenant_id AND pc.pickup_id=p.id";
    private static final String ADVANCE_RECEIPT =
            "FROM customer_receipts ar WHERE ar.tenant_id=p.tenant_id AND in_company(ar.company_id) AND ar.id=p.advance_receipt_id";
    private static final String ADVANCE_REMAINING =
            "COALESCE((SELECT ar.unallocated_amount " + ADVANCE_RECEIPT + "),0)";
    /** Open bookings: the booked value of the uncollected units less the deposit still held; closed ones owe nothing. */
    static final String BALANCE_DUE = "(CASE WHEN " + EFFECTIVE_STATUS + "='OPEN' THEN GREATEST(0,p.quoted_total"
            + "-COALESCE((SELECT SUM(pc.booked_value) " + COLLECTIONS + "),0)-" + ADVANCE_REMAINING
            + ") ELSE 0 END)";

    static final String PROJECTION =
            """
            , p.version, p.customer_reference, p.cod_delivery_id,
              CASE WHEN p.status='COLLECTED' THEN 'COMPLETED' ELSE %1$s END AS order_status,
              TO_CHAR(p.expires_at,'YYYY-MM-DD"T"HH24:MI') AS expires_at,
              CASE WHEN p.status='EXPIRED' THEN p.closed_at END AS expired_at,
              CASE WHEN p.status='COLLECTED' THEN 'COLLECTED'
                   WHEN p.status IN ('CANCELLED','EXPIRED') THEN 'RELEASED'
                   WHEN p.kind='RESERVATION' AND EXISTS (SELECT 1 %2$s) THEN 'PARTIALLY_COLLECTED'
                   WHEN p.kind='RESERVATION' THEN 'HELD'
                   ELSE COALESCE(p.cake_stage,'AWAITING_PRODUCTION') END AS fulfilment_status,
              CASE WHEN p.kind='CAKE' THEN
                  (COALESCE(p.cake_details,'{}'::jsonb) || jsonb_build_object(
                      'production_at', TO_CHAR(p.production_at,'YYYY-MM-DD"T"HH24:MI'),
                      'maker_id', p.maker_id,
                      'maker_name', (SELECT mu.name FROM users mu WHERE mu.tenant_id=p.tenant_id AND mu.id=p.maker_id)))::text
              END AS cake_json,
              p.advance_amount AS pay_advance,
              COALESCE((SELECT SUM(pc.advance_applied) %2$s),0) AS advance_applied,
              ROUND(%3$s,2) AS advance_remaining,
              ROUND(COALESCE((SELECT SUM(cs.total_amount) FROM pos_pickup_collections pc
                  JOIN pos_sales cs ON cs.tenant_id=pc.tenant_id AND cs.id=pc.sale_id
                  WHERE pc.tenant_id=p.tenant_id AND pc.pickup_id=p.id),0),2) AS collected_total,
              ROUND(COALESCE((SELECT SUM(rt.total_amount) FROM pos_pickup_collections pc
                  JOIN pos_returns rt ON rt.tenant_id=pc.tenant_id AND rt.sale_id=pc.sale_id
                  WHERE pc.tenant_id=p.tenant_id AND pc.pickup_id=p.id),0)
                  + COALESCE((SELECT ar.refunded_amount %4$s),0),2) AS refunded_total,
              ROUND(%5$s,2) AS balance_due
            """.formatted(EFFECTIVE_STATUS, COLLECTIONS, ADVANCE_REMAINING, ADVANCE_RECEIPT, BALANCE_DUE);
    private static final String SCOPED_ORDERS = """
            FROM pos_pickup_orders p
            JOIN pos_registers r ON r.tenant_id=p.tenant_id AND r.id=p.register_id
            JOIN partners c ON c.tenant_id=p.tenant_id AND c.id=p.customer_id
            LEFT JOIN customer_receipts receipt ON receipt.tenant_id=p.tenant_id AND in_company(receipt.company_id) AND receipt.id=p.advance_receipt_id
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
    private final ObjectMapper json;

    PosCakeProduction(Store s, WarehouseScope warehouses, ObjectMapper json) {
        this.s = s;
        this.warehouses = warehouses;
        this.json = json;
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
        return withLines(a, unpack(find(a, warehouses.snapshot(a), id, false)), id);
    }

    /**
     * V115: day summaries for the manager calendar over the local days {@code [from, to)} (up to 93), one entry per day,
     * zero-filled: bookings by pickup day, cakes by production day and reservations by expiry day.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> calendar(Actor a, String from, String to, String registerId, String kind) {
        a.allow(PosAccess.MANAGERS);
        LocalDate start = day(from);
        LocalDate end = day(to);
        require(end.isAfter(start) && !end.isAfter(start.plusDays(93)), "Choose a calendar range of up to 93 days");
        require(List.of("", "CAKE", "RESERVATION").contains(kind), "Choose cakes or reservations");
        var scope = warehouses.snapshot(a);
        var days = new java.util.LinkedHashMap<String, Map<String, Object>>();
        for (var d = start; d.isBefore(end); d = d.plusDays(1)) {
            var entry = new java.util.LinkedHashMap<String, Object>();
            entry.put("date", d.toString());
            for (String key : List.of(
                    "cakes",
                    "reservations",
                    "production",
                    "awaiting_production",
                    "in_production",
                    "ready",
                    "collected",
                    "expiring")) entry.put(key, 0);
            entry.put("balance_due", BigDecimal.ZERO.setScale(2));
            days.put(d.toString(), entry);
        }
        String live = EFFECTIVE_STATUS + " NOT IN ('CANCELLED','EXPIRED')";
        String filters = " AND (?='' OR p.register_id=?) AND (?='' OR p.kind=?)";
        var args = scopeArgs(a, scope);
        args.addAll(List.of(start.atStartOfDay(), end.atStartOfDay(), registerId, registerId, kind, kind));
        merge(
                days,
                s.list(
                        """
                SELECT TO_CHAR(p.pickup_at,'YYYY-MM-DD') AS day,
                       COUNT(*) FILTER (WHERE p.kind='CAKE' AND %1$s) AS cakes,
                       COUNT(*) FILTER (WHERE p.kind='RESERVATION' AND %1$s) AS reservations,
                       COUNT(*) FILTER (WHERE p.status='COLLECTED') AS collected,
                       ROUND(COALESCE(SUM(%2$s),0),2) AS balance_due
                """.formatted(live, BALANCE_DUE) + SCOPED_ORDERS + " AND p.pickup_at>=? AND p.pickup_at<?"
                                + filters
                                + " GROUP BY 1",
                        args.toArray()));
        if (!"RESERVATION".equals(kind)) {
            var production = scopeArgs(a, scope);
            production.addAll(List.of(start.atStartOfDay(), end.atStartOfDay(), registerId, registerId));
            String stage = "COALESCE(p.cake_stage,'AWAITING_PRODUCTION')";
            merge(
                    days,
                    s.list(
                            """
                    SELECT TO_CHAR(%1$s,'YYYY-MM-DD') AS day,
                           COUNT(*) FILTER (WHERE %2$s) AS production,
                           COUNT(*) FILTER (WHERE %3$s='OPEN' AND %4$s='AWAITING_PRODUCTION') AS awaiting_production,
                           COUNT(*) FILTER (WHERE %3$s='OPEN' AND %4$s='IN_PRODUCTION') AS in_production,
                           COUNT(*) FILTER (WHERE %3$s='OPEN' AND %4$s='READY') AS ready
                    """.formatted(SCHEDULE_TIME, live, EFFECTIVE_STATUS, stage) + SCOPED_ORDERS
                                    + " AND p.kind='CAKE' AND " + SCHEDULE_TIME + ">=? AND " + SCHEDULE_TIME + "<?"
                                    + " AND (?='' OR p.register_id=?) GROUP BY 1",
                            production.toArray()));
        }
        if (!"CAKE".equals(kind)) {
            var expiring = scopeArgs(a, scope);
            expiring.addAll(List.of(start.atStartOfDay(), end.atStartOfDay(), registerId, registerId));
            merge(
                    days,
                    s.list(
                            """
                    SELECT TO_CHAR(p.expires_at,'YYYY-MM-DD') AS day, COUNT(*) AS expiring
                    """ + SCOPED_ORDERS
                                    + " AND p.kind='RESERVATION' AND p.status='OPEN' AND p.cod_delivery_id IS NULL"
                                    + " AND p.expires_at>=? AND p.expires_at<? AND (?='' OR p.register_id=?) GROUP BY 1",
                            expiring.toArray()));
        }
        return Map.of("days", List.copyOf(days.values()));
    }

    private static void merge(Map<String, Map<String, Object>> days, List<Map<String, Object>> rows) {
        for (var row : rows) {
            var entry = days.get(str(row, "day"));
            if (entry == null) continue;
            for (var e : row.entrySet())
                if (!e.getKey().equals("day"))
                    entry.put(
                            e.getKey(),
                            e.getValue() instanceof Number n && !(e.getValue() instanceof BigDecimal)
                                    ? n.intValue()
                                    : e.getValue());
        }
    }

    private static LocalDate day(String value) {
        if (value != null && value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            try {
                return LocalDate.parse(value);
            } catch (DateTimeParseException e) {
                // falls through to the 400 below
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use YYYY-MM-DD for the calendar days");
    }

    /** V115: the saved lines with their collected, released and remaining quantities, and the collections so far. */
    Map<String, Object> withLines(Actor a, Map<String, Object> row, String pickupId) {
        var lines = s.list("""
                SELECT pl.line_no AS line_id,pl.kind,pl.item_id,pl.charge_code,i.sku,
                       COALESCE(i.name,pl.charge_code) AS name,COALESCE(pl.unit,i.uom,'each') AS unit,
                       pl.booked_quantity,pl.collected_quantity,pl.released_quantity,
                       pl.booked_quantity-pl.collected_quantity-pl.released_quantity AS remaining_quantity,
                       pl.booked_amount
                FROM pos_pickup_lines pl LEFT JOIN items i ON i.tenant_id=pl.tenant_id AND i.id=pl.item_id
                WHERE pl.tenant_id=? AND pl.pickup_id=? ORDER BY pl.line_no
                """, a.tenant(), pickupId);
        for (var line : lines)
            for (String key :
                    List.of("booked_quantity", "collected_quantity", "released_quantity", "remaining_quantity"))
                line.put(key, quantity(dec(line.get(key))));
        var collections = s.list("""
                SELECT pc.sale_id,cs.number AS sale_number,
                       TO_CHAR(pc.created_at AT TIME ZONE 'Asia/Colombo','YYYY-MM-DD"T"HH24:MI') AS collected_at,
                       pc.final,ROUND(cs.total_amount,2) AS sale_total,pc.advance_applied,pc.lines::text AS lines
                FROM pos_pickup_collections pc JOIN pos_sales cs ON cs.tenant_id=pc.tenant_id AND cs.id=pc.sale_id
                WHERE pc.tenant_id=? AND pc.pickup_id=? ORDER BY pc.seq
                """, a.tenant(), pickupId);
        for (var collection : collections) {
            try {
                collection.put("lines", json.readValue(str(collection, "lines"), List.class));
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("Could not read a pickup collection", e);
            }
        }
        row.put("lines", lines);
        row.put("collections", collections);
        return row;
    }

    /** A quantity without trailing zeros and never in exponent form (2.000000 becomes 2). */
    static BigDecimal quantity(BigDecimal value) {
        BigDecimal plain = value.stripTrailingZeros();
        return plain.scale() < 0 ? plain.setScale(0) : plain;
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
        BigDecimal advance = PosPricing.round2(dec(row.remove("pay_advance")));
        BigDecimal collected = dec(row.get("collected_total"));
        BigDecimal paid = advance.add(collected).subtract(dec(row.get("advance_applied")));
        row.put("paid_total", PosPricing.round2(paid));
        row.put(
                "payment_status",
                paymentStatus(
                        str(row, "order_status"),
                        dec(row.get("balance_due")),
                        paid,
                        dec(row.get("refunded_total")),
                        collected,
                        advance,
                        dec(row.get("advance_remaining"))));
        return row;
    }

    /** V115: the payment status of a booking from its posted figures (docs/api/bakery-cake-operations.md). */
    static String paymentStatus(
            String order,
            BigDecimal balanceDue,
            BigDecimal paid,
            BigDecimal refunded,
            BigDecimal collected,
            BigDecimal advance,
            BigDecimal advanceRemaining) {
        boolean refundedAll = refunded.signum() > 0 && refunded.compareTo(paid) >= 0;
        return switch (order) {
            case "OPEN" -> balanceDue.signum() == 0 ? "PAID" : paid.signum() > 0 ? "DEPOSIT_PAID" : "UNPAID";
            case "COMPLETED" -> refundedAll ? "REFUNDED" : "PAID";
            default -> {
                if (advanceRemaining.signum() > 0) yield "CREDIT_AVAILABLE";
                if (refundedAll) yield "REFUNDED";
                if (collected.signum() > 0) yield "PAID";
                yield advance.signum() > 0 ? "CREDIT_USED" : "NO_PAYMENT";
            }
        };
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
