package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import jakarta.validation.Valid;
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
import java.util.Optional;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.server.ResponseStatusException;

/**
 * Internal only. No checkout, sale, payment, journal or return endpoint is enabled by V107.
 * Writes require the shared pickup integration. Never substitute the original V89 cart or
 * aggregate lot holds for the uncollected lines of a partially fulfilled booking.
 */
@Service
@Validated
@Transactional
class CodDeliveryService {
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

    /**
     * Implement only once till completion, cancellation and expiry check delivery ownership
     * under the same lock. The implementation must join this transaction and reject any
     * unconfigured posting event. No client-provided amount or lot list authorizes a change.
     */
    interface PickupIntegration {
        /** Reprice the eligible remainder and validate the customer delivery charge. */
        BigDecimal remainingGoodsTotal(Actor actor, String pickupId, BigDecimal deliveryCharge);

        /** Validate readiness and move the remainder once. Return sales units by line and base units by lot. */
        List<HandoverLine> handOver(Actor actor, String pickupId, String deliveryId, LocalDateTime occurredAt);
    }

    private final Store s;
    private final WarehouseScope warehouses;
    private final PosAccess access;
    private final Optional<PickupIntegration> pickups;

    CodDeliveryService(Store s, WarehouseScope warehouses, PosAccess access, Optional<PickupIntegration> pickups) {
        this.s = s;
        this.warehouses = warehouses;
        this.access = access;
        this.pickups = pickups;
    }

    private PickupIntegration integration() {
        return pickups.orElseThrow(() -> new ResponseStatusException(
                HttpStatus.CONFLICT, "COD requires the shared pickup controls and approved posting rules"));
    }

    public Map<String, Object> plan(Actor a, @Valid @NotNull Plan c, String key) {
        var scope = lock(a);
        var pickup = pickup(a, scope, c.pickupId());
        return s.once(a, key, "cod-plan:" + a.id(), c, () -> {
            requireOpen(pickup);
            require(c.promisedAt().isAfter(now()), "The promised delivery time must be in the future");
            require(
                    s.list(
                                    "SELECT 1 FROM pos_cod_deliveries WHERE tenant_id=? AND pickup_id=?",
                                    a.tenant(),
                                    c.pickupId())
                            .isEmpty(),
                    "This pickup already has a delivery");
            BigDecimal goods = integration().remainingGoodsTotal(a, c.pickupId(), c.deliveryCharge());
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
            require(Boolean.TRUE.equals(courier.get("active")), "Choose an active courier");
            var delivery = s.one("""
                    SELECT goods_total,delivery_charge,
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
            String pickupId = str(pickup, "id");
            BigDecimal goods =
                    integration().remainingGoodsTotal(a, pickupId, Store.dec(delivery.get("delivery_charge")));
            require(goods.compareTo(Store.dec(delivery.get("goods_total"))) == 0, "The remaining goods have changed");
            s.db().update("""
                    INSERT INTO pos_cod_events(tenant_id,delivery_id,event_no,status,courier_id,tracking,
                        occurred_at,recorded_by) VALUES(?,?,1,'DISPATCHED',?,?,?,?)
                    """, a.tenant(), id, c.courierId(), tracking, c.handedOverAt(), a.id());
            recordCustody(a, id, integration().handOver(a, pickupId, id, c.handedOverAt()));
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
            requireOpen(pickup);
            var events = s.list("""
                    SELECT event_no,status,occurred_at FROM pos_cod_events
                    WHERE tenant_id=? AND delivery_id=? ORDER BY event_no DESC LIMIT 1
                    """, a.tenant(), id);
            require(!events.isEmpty(), "Hand the delivery to a courier first");
            var previous = events.getFirst();
            boolean retry = "DISPATCHED".equals(c.status());
            require(retry != "DISPATCHED".equals(previous.get("status")), "This delivery is not awaiting that outcome");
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

    private WarehouseScope.Snapshot lock(Actor a) {
        a.allow(PosAccess.MANAGERS);
        integration();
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
                SELECT p.id,p.number,p.status,p.warehouse_id,r.active,r.warehouse_id AS register_warehouse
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
