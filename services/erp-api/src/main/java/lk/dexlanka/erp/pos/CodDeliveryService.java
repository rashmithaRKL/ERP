package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/**
 * Operational custody only. Every mutation joins the pickup lock before checking eligibility.
 * No customer sale, payment, journal, or stock balance is posted by these commands.
 */
@Service
@ConditionalOnProperty(name = "app.pos.cod-operations", havingValue = "true")
@Validated
@Transactional
class CodDeliveryService {
    record Courier(@NotBlank @Size(max = 120) String name) {}

    record Cancel(@NotBlank @Size(min = 3, max = 400) String reason) {}

    record Handback(@NotBlank @Size(min = 3, max = 400) String reason, @NotNull @AssertTrue Boolean allCustodyConfirmed) {}

    record Plan(
            @NotBlank @Size(max = 80) String pickupId,
            @NotBlank @Size(max = 120) String recipient,
            @NotBlank @Size(max = 40) String phone,
            @NotBlank @Size(max = 500) String address,
            @Size(max = 500) String instructions,
            @NotNull LocalDateTime promisedAt,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal deliveryCharge,

            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2)
            BigDecimal expectedTotal) {}

    record Dispatch(
            @NotBlank @Size(max = 80) String courierId,
            @NotBlank @Size(max = 120) String tracking,
            @NotNull LocalDateTime handedOverAt) {}

    record Outcome(
            @NotBlank @Pattern(regexp = "FAILED|REFUSED|DISPATCHED")
            String status,

            @NotNull LocalDateTime occurredAt,
            @Size(max = 400) String reason) {}

    record HeldLot(String lotId, BigDecimal quantity) {}

    record HandoverLine(String pickupLineId, BigDecimal quantity, List<HeldLot> lots) {}

    private final Store s;
    private final WarehouseScope warehouses;
    private final PosAccess access;
    private final CodPickupIntegration pickups;

    CodDeliveryService(Store s, WarehouseScope warehouses, PosAccess access, CodPickupIntegration pickups) {
        this.s = s;
        this.warehouses = warehouses;
        this.access = access;
        this.pickups = pickups;
    }

    public Map<String, Object> courier(Actor a, @Valid @NotNull Courier c, String key) {
        a.allow();
        lock(a);
        return s.once(a, key, "cod-courier:" + a.id(), c, () -> {
            String name = c.name().strip();
            require(s.list("SELECT 1 FROM pos_cod_couriers WHERE tenant_id=? AND lower(btrim(name))=lower(?)",
                            a.tenant(), name).isEmpty(), "Choose a distinct courier name");
            String id = Store.id();
            s.db().update("INSERT INTO pos_cod_couriers(id,tenant_id,name,created_by) VALUES(?,?,?,?)",
                    id, a.tenant(), name, a.id());
            s.audit(a, "POS_COD_COURIER", id, "Courier added", "POS_COD_COURIER", id);
            return Map.of("id", id);
        });
    }

    public Map<String, Object> plan(Actor a, @Valid @NotNull Plan c, String key) {
        var scope = lock(a);
        var pickup = pickup(a, scope, c.pickupId());
        return s.once(a, key, "cod-plan:" + a.id(), c, () -> {
            requireOpen(pickup);
            require(c.promisedAt().isAfter(now()), "The promised delivery time must be in the future");
            require(pickup.get("cod_delivery_id") == null, "This pickup already has a delivery");
            require(!Boolean.TRUE.equals(pickup.get("expired")), "This reservation has expired");
            require(c.deliveryCharge().signum() == 0, "Delivery charges require approved posting rules");
            BigDecimal goods = pickups.quote(a, pickup, c.promisedAt().toLocalDate(), false).total();
            require(
                    goods.signum() > 0 && goods.add(c.deliveryCharge()).compareTo(c.expectedTotal()) == 0,
                    "Review the remaining goods and delivery charge before booking");
            String id = Store.id();
            s.db().update(
                            """
                            INSERT INTO pos_cod_deliveries(id,tenant_id,pickup_id,recipient,phone,address,instructions,
                                promised_at,goods_total,delivery_charge,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?)
                            """,
                            id,
                            a.tenant(),
                            c.pickupId(),
                            c.recipient().strip(),
                            c.phone().strip(),
                            c.address().strip(),
                            c.instructions() == null ? "" : c.instructions().strip(),
                            c.promisedAt(),
                            goods,
                            c.deliveryCharge(),
                            a.id());
            return result(a, pickup, id, "PLANNED");
        });
    }

    public Map<String, Object> dispatch(Actor a, String id, @Valid @NotNull Dispatch c, String key) {
        var scope = lock(a);
        var pickup = deliveryPickup(a, scope, id);
        var courier = s.one(
                "SELECT active FROM pos_cod_couriers WHERE tenant_id=? AND id=? FOR SHARE", a.tenant(), c.courierId());
        return s.once(a, key, "cod-dispatch:" + a.id() + ":" + id, c, () -> {
            requireOpen(pickup);
            assigned(pickup, id);
            require(Boolean.TRUE.equals(courier.get("active")), "Choose an active courier");
            var delivery = s.one("""
                    SELECT goods_total,promised_at::date AS promised_date,
                           date_trunc('minute',created_at AT TIME ZONE 'Asia/Colombo') AS planned_at
                    FROM pos_cod_deliveries WHERE tenant_id=? AND id=? FOR UPDATE
                    """, a.tenant(), id);
            require(
                    s.list("SELECT 1 FROM pos_cod_events WHERE tenant_id=? AND delivery_id=?", a.tenant(), id)
                            .isEmpty(),
                    "This delivery has already been handed over");
            checkTime(c.handedOverAt(), delivery, "planned_at");
            String tracking = c.tracking().strip();
            require(
                    s.list("""
                    SELECT 1 FROM pos_cod_events
                    WHERE tenant_id=? AND courier_id=? AND event_no=1 AND lower(btrim(tracking))=lower(?)
                    """, a.tenant(), c.courierId(), tracking).isEmpty(),
                    "This tracking reference is already in use");
            var quote = pickups.quote(a, pickup, ((java.sql.Date) delivery.get("promised_date")).toLocalDate(), true);
            require(quote.total().compareTo(Store.dec(delivery.get("goods_total"))) == 0, "The remaining goods have changed");
            s.db().update("""
                    INSERT INTO pos_cod_events(tenant_id,delivery_id,event_no,status,courier_id,tracking,
                        occurred_at,recorded_by) VALUES(?,?,1,'DISPATCHED',?,?,?,?)
                    """, a.tenant(), id, c.courierId(), tracking, c.handedOverAt(), a.id());
            recordCustody(a, id, quote.lines());
            return result(a, pickup, id, "DISPATCHED");
        });
    }

    private void recordCustody(Actor a, String id, List<HandoverLine> lines) {
        require(!lines.isEmpty(), "There are no remaining pickup lines to hand over");
        for (var line : lines) {
            require(line.quantity().signum() > 0 && line.quantity().scale() <= 6, "Invalid pickup quantity");
            s.db().update("""
                    INSERT INTO pos_cod_handover_lines(tenant_id,delivery_id,pickup_line_id,quantity)
                    VALUES(?,?,?,?)
                    """, a.tenant(), id, line.pickupLineId(), line.quantity());
            for (var lot : line.lots()) {
                require(lot.quantity().signum() > 0 && lot.quantity().scale() <= 6, "Invalid courier stock quantity");
                s.db().update("""
                        INSERT INTO pos_cod_custody(tenant_id,delivery_id,pickup_line_id,lot_id,quantity)
                        VALUES(?,?,?,?,?)
                        """, a.tenant(), id, line.pickupLineId(), lot.lotId(), lot.quantity());
            }
        }
    }

    /** Failure, refusal and retry change neither the assigned courier nor custody. */
    public Map<String, Object> outcome(Actor a, String id, @Valid @NotNull Outcome c, String key) {
        var scope = lock(a);
        var pickup = deliveryPickup(a, scope, id);
        return s.once(a, key, "cod-outcome:" + a.id() + ":" + id, c, () -> {
            assigned(pickup, id);
            var events = s.list("""
                    SELECT event_no,status,occurred_at FROM pos_cod_events
                    WHERE tenant_id=? AND delivery_id=? ORDER BY event_no DESC LIMIT 1
                    """, a.tenant(), id);
            require(!events.isEmpty(), "Hand the delivery to a courier first");
            var previous = events.getFirst();
            boolean retry = "DISPATCHED".equals(c.status());
            require(retry ? exception(previous) : "DISPATCHED".equals(previous.get("status")), "This delivery is not awaiting that outcome");
            if (retry) {
                requireOpen(pickup);
                pickups.checkRetry(a, id, pickup);
            }
            checkTime(c.occurredAt(), previous, "occurred_at");
            String reason = c.reason() == null ? "" : c.reason().strip();
            require(retry ? reason.isEmpty() : reason.length() >= 3, "Only a failure or refusal needs a reason");
            int next = ((Number) previous.get("event_no")).intValue() + 1;
            s.db().update("""
                    INSERT INTO pos_cod_events(tenant_id,delivery_id,event_no,status,occurred_at,reason,recorded_by)
                    VALUES(?,?,?,?,?,?,?)
                    """, a.tenant(), id, next, c.status(), c.occurredAt(), retry ? null : reason, a.id());
            return result(a, pickup, id, c.status());
        });
    }

    private static boolean exception(Map<String, Object> event) {
        return "FAILED".equals(event.get("status")) || "REFUSED".equals(event.get("status"));
    }

    private static void assigned(Map<String, Object> pickup, String id) {
        require(id.equals(pickup.get("cod_delivery_id")), "This pickup is no longer assigned to the delivery");
    }

    public Map<String, Object> cancel(Actor a, String id, @Valid @NotNull Cancel c, String key) {
        return end(a, id, "CANCELLED", c, c.reason(), key);
    }

    public Map<String, Object> handback(Actor a, String id, @Valid @NotNull Handback c, String key) {
        require(Boolean.TRUE.equals(c.allCustodyConfirmed()), "Confirm physical receipt of every line and lot");
        return end(a, id, "RETURNED", c, c.reason(), key);
    }

    private Map<String, Object> end(Actor a, String id, String status, Object body, String reason, String key) {
        var scope = lock(a);
        var pickup = deliveryPickup(a, scope, id);
        return s.once(a, key, "cod-" + status + ":" + a.id() + ":" + id, body, () -> {
            assigned(pickup, id);
            require(reason.strip().length() >= 3, "Provide a reason for ending this delivery");
            var events = s.list("""
                    SELECT event_no,status FROM pos_cod_events
                    WHERE tenant_id=? AND delivery_id=? ORDER BY event_no DESC LIMIT 1
                    """, a.tenant(), id);
            if ("CANCELLED".equals(status)) require(events.isEmpty(), "Only a planned delivery can be cancelled");
            else require(!events.isEmpty() && exception(events.getFirst()), "Only failed or refused deliveries can be handed back");
            int next = events.isEmpty() ? 1 : ((Number) events.getFirst().get("event_no")).intValue() + 1;
            s.db().update("""
                    INSERT INTO pos_cod_events(tenant_id,delivery_id,event_no,status,occurred_at,reason,recorded_by)
                    VALUES(?,?,?,?,clock_timestamp() AT TIME ZONE 'Asia/Colombo',?,?)
                    """, a.tenant(), id, next, status, reason.strip(), a.id());
            return result(a, pickup, id, status);
        });
    }

    private WarehouseScope.Snapshot lock(Actor a) {
        a.allow(PosAccess.MANAGERS);
        s.lock(a);
        return warehouses.lockedSnapshot(a);
    }

    private Map<String, Object> deliveryPickup(Actor a, WarehouseScope.Snapshot scope, String id) {
        var delivery = s.one("SELECT pickup_id FROM pos_cod_deliveries WHERE tenant_id=? AND id=?", a.tenant(), id);
        return pickup(a, scope, str(delivery, "pickup_id"));
    }

    /** Check current access before replay, and mutable eligibility only inside Store.once. */
    private Map<String, Object> pickup(Actor a, WarehouseScope.Snapshot scope, String pickupId) {
        var probe = s.one("SELECT register_id FROM pos_pickup_orders WHERE tenant_id=? AND id=?", a.tenant(), pickupId);
        var register = access.register(a, str(probe, "register_id"), true);
        var pickup = s.one("""
                SELECT p.*,r.active,r.warehouse_id AS register_warehouse,
                       (p.expires_at<=clock_timestamp() AT TIME ZONE 'Asia/Colombo') AS expired
                FROM pos_pickup_orders p JOIN pos_registers r ON r.tenant_id=p.tenant_id AND r.id=p.register_id
                WHERE p.tenant_id=? AND p.id=? AND p.register_id=? FOR UPDATE OF p
                """, a.tenant(), pickupId, register.get("id"));
        scope.requireWarehouse(str(pickup, "warehouse_id"));
        return pickup;
    }

    private static void requireOpen(Map<String, Object> pickup) {
        require("OPEN".equals(pickup.get("status")), "The pickup has already closed");
        require(Boolean.TRUE.equals(pickup.get("active")), "The pickup register is inactive");
        require(
                pickup.get("warehouse_id").equals(pickup.get("register_warehouse")),
                "The register no longer belongs to the pickup warehouse");
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(Store.BUSINESS_ZONE);
    }

    private static void checkTime(LocalDateTime time, Map<String, Object> previous, String field) {
        LocalDateTime start = ((java.sql.Timestamp) previous.get(field)).toLocalDateTime();
        require(!time.isBefore(start) && !time.isAfter(now()), "Choose a time from the last event through now");
    }

    private Map<String, Object> result(Actor a, Map<String, Object> pickup, String id, String status) {
        s.audit(a, "POS_COD_DELIVERY", str(pickup, "number"), status, "POS_COD_DELIVERY", id);
        return Map.of("id", id, "deliveryIds", List.of(id), "journalIds", List.of());
    }
}
