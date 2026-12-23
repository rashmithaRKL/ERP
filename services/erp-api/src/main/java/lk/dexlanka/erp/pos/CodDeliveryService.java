package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/**
 * V116 cash on delivery. Planning, dispatch, failure, refusal, retry, cancellation and handback are operational: they
 * join the pickup lock and post nothing. DELIVERED sells the pickup through {@link PosSaleService} in the open shift of
 * its register (the balance after the advance on the COD tender, the courier's lots issued). A collection moves the
 * customer's COD balance into courier custody (Dr COURIER_CUSTODY / Cr COD_RECEIVABLE); its reversal moves it back.
 */
@Service
@Validated
@Transactional
class CodDeliveryService {
    static final String COD_RECEIVABLE = "COD_RECEIVABLE";
    static final String COURIER_CUSTODY = "COURIER_CUSTODY";
    static final String COURIER_FEES = "COURIER_FEES";

    record Courier(@NotBlank @Size(max = 120) String name) {}

    record Cancel(@NotBlank @Size(min = 3, max = 400) String reason) {}

    record Damaged(
            @NotBlank @Size(max = 80) String lotId,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6)
            BigDecimal quantity) {}

    record Handback(
            @NotBlank @Size(min = 3, max = 400) String reason,
            @NotNull @AssertTrue Boolean allCustodyConfirmed,
            Boolean releaseStock,
            @Size(max = 50) List<@NotNull @Valid Damaged> quarantine) {}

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
            @NotBlank @Pattern(regexp = "FAILED|REFUSED|DISPATCHED|DELIVERED")
            String status,

            @NotNull LocalDateTime occurredAt,
            @Size(max = 400) String reason,
            @Size(max = 120) String proof) {}

    record Collection(
            @NotNull LocalDateTime collectedAt,

            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2)
            BigDecimal amount,

            @Size(max = 120) String reference) {}

    record Reverse(@NotBlank @Size(min = 3, max = 400) String reason) {}

    record HeldLot(String lotId, BigDecimal quantity) {}

    record HandoverLine(String pickupLineId, BigDecimal quantity, List<HeldLot> lots) {}

    private final Store s;
    private final WarehouseScope warehouses;
    private final PosAccess access;
    private final CodPickupIntegration pickups;
    private final PosPickupService bookings;
    private final PosSaleService sales;
    private final PosLedger ledger;

    CodDeliveryService(
            Store s,
            WarehouseScope warehouses,
            PosAccess access,
            CodPickupIntegration pickups,
            PosPickupService bookings,
            PosSaleService sales,
            PosLedger ledger) {
        this.s = s;
        this.warehouses = warehouses;
        this.access = access;
        this.pickups = pickups;
        this.bookings = bookings;
        this.sales = sales;
        this.ledger = ledger;
    }

    public Map<String, Object> courier(Actor a, @Valid @NotNull Courier c, String key) {
        a.allow();
        s.lock(a);
        return s.once(a, key, "cod-courier:" + a.id(), c, () -> {
            String name = c.name().strip();
            require(
                    s.list(
                                    "SELECT 1 FROM pos_cod_couriers WHERE tenant_id=? AND lower(btrim(name))=lower(?)",
                                    a.tenant(),
                                    name)
                            .isEmpty(),
                    "Choose a distinct courier name");
            String id = Store.id();
            s.db().update(
                            "INSERT INTO pos_cod_couriers(id,tenant_id,name,created_by) VALUES(?,?,?,?)",
                            id,
                            a.tenant(),
                            name,
                            a.id());
            s.audit(a, "POS_COD_COURIER", id, "Courier added: " + name, "POS_COD_COURIER", id);
            return Map.of("id", id);
        });
    }

    public Map<String, Object> plan(Actor a, @Valid @NotNull Plan c, String key) {
        a.allow(PosAccess.MANAGERS);
        var scope = lock(a);
        var pickup = pickup(a, scope, c.pickupId());
        return s.once(a, key, "cod-plan:" + a.id(), c, () -> {
            requireOpen(pickup);
            require(c.promisedAt().isAfter(now()), "The promised delivery time must be in the future");
            require(pickup.get("cod_delivery_id") == null, "This pickup already has a delivery");
            require(!Boolean.TRUE.equals(pickup.get("expired")), "This reservation has expired");
            require(
                    c.deliveryCharge().signum() == 0,
                    "Add a delivery charge as a charge line of the booking; the delivery itself carries none");
            BigDecimal goods = pickups.quote(a, pickup, c.promisedAt().toLocalDate(), false)
                    .total();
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
            return result(a, pickup, id, "PLANNED", List.of());
        });
    }

    public Map<String, Object> dispatch(Actor a, String id, @Valid @NotNull Dispatch c, String key) {
        a.allow(PosAccess.MANAGERS);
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
            require(quote.total().compareTo(dec(delivery.get("goods_total"))) == 0, "The remaining goods have changed");
            s.db().update("""
                    INSERT INTO pos_cod_events(tenant_id,delivery_id,event_no,status,courier_id,tracking,
                        occurred_at,recorded_by) VALUES(?,?,1,'DISPATCHED',?,?,?,?)
                    """, a.tenant(), id, c.courierId(), tracking, c.handedOverAt(), a.id());
            recordCustody(a, id, quote.lines());
            return result(a, pickup, id, "DISPATCHED", List.of());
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

    /**
     * Failure, refusal and retry change neither the courier nor custody. DELIVERED sells the pickup: see
     * {@link #deliver}.
     */
    public Map<String, Object> outcome(Actor a, String id, @Valid @NotNull Outcome c, String key) {
        a.allow(PosAccess.MANAGERS);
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
            if ("DELIVERED".equals(c.status())) return deliver(a, id, pickup, previous, c);
            require(c.proof() == null || c.proof().isBlank(), "Only a delivery confirmation takes a proof reference");
            boolean retry = "DISPATCHED".equals(c.status());
            require(
                    retry ? exception(previous) : "DISPATCHED".equals(previous.get("status")),
                    "This delivery is not awaiting that outcome");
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
            return result(a, pickup, id, c.status(), List.of());
        });
    }

    /**
     * The customer received the goods: one POS sale of the pickup in the open shift of its register (today), priced
     * as dispatched, the advance as store credit and the balance on the COD tender, issuing exactly the courier's
     * lots. The original receipt is closed as not printed (the till did not hand it over); Receipts prints a copy.
     */
    private Map<String, Object> deliver(
            Actor a, String id, Map<String, Object> pickup, Map<String, Object> previous, Outcome c) {
        require("DISPATCHED".equals(previous.get("status")), "Only a delivery out with its courier can be confirmed");
        require(c.reason() == null || c.reason().isBlank(), "A delivered order needs no reason");
        requireOpen(pickup);
        checkTime(c.occurredAt(), previous, "occurred_at");
        String registerId = str(pickup, "register_id");
        var register = access.register(a, registerId, true);
        var shifts = s.list(
                "SELECT * FROM pos_sessions WHERE tenant_id=? AND register_id=? AND status='OPEN' FOR UPDATE",
                a.tenant(),
                registerId);
        require(
                !shifts.isEmpty(),
                "Register " + register.get("code") + " has no open till session. Open one to record the delivery sale");
        var session = shifts.getFirst();
        PosAccess.requireToday(session);
        var delivery = s.one("SELECT goods_total FROM pos_cod_deliveries WHERE tenant_id=? AND id=?", a.tenant(), id);
        var delivered = new HashMap<Integer, List<PosSaleService.DeliveredLot>>();
        for (var lot : s.list("""
                SELECT c.pickup_line_id,c.lot_id,l.item_id,c.quantity
                FROM pos_cod_custody c JOIN lots l ON l.tenant_id=c.tenant_id AND l.id=c.lot_id
                WHERE c.tenant_id=? AND c.delivery_id=? ORDER BY c.pickup_line_id,c.lot_id
                """, a.tenant(), id))
            delivered
                    .computeIfAbsent(Integer.parseInt(str(lot, "pickup_line_id")), k -> new ArrayList<>())
                    .add(new PosSaleService.DeliveredLot(
                            str(lot, "lot_id"), str(lot, "item_id"), dec(lot.get("quantity"))));
        int next = ((Number) previous.get("event_no")).intValue() + 1;
        String proof =
                c.proof() == null || c.proof().isBlank() ? null : c.proof().strip();
        // The DELIVERED event ends the delivery's ownership of the pickup, so the sale can collect it.
        s.db().update("""
                INSERT INTO pos_cod_events(tenant_id,delivery_id,event_no,status,occurred_at,proof,recorded_by)
                VALUES(?,?,?,'DELIVERED',?,?,?)
                """, a.tenant(), id, next, c.occurredAt(), proof, a.id());
        var receipt = sales.sellDelivery(
                a,
                session,
                register,
                pickups.checkout(pickup),
                dec(delivery.get("goods_total")),
                codMethod(a),
                delivered);
        @SuppressWarnings("unchecked")
        var sale = (Map<String, Object>) receipt.get("sale");
        String saleId = str(sale, "id");
        var posted = s.one("""
                SELECT p.number,p.entry_id,
                       COALESCE((SELECT SUM(t.amount) FROM pos_sale_tenders t
                                 WHERE t.tenant_id=p.tenant_id AND t.sale_id=p.id AND t.type='COD'),0) AS cod
                FROM pos_sales p WHERE p.tenant_id=? AND p.id=?""", a.tenant(), saleId);
        BigDecimal cod = Store.money(dec(posted.get("cod")));
        s.db().update("""
                UPDATE pos_sales SET receipt_status='NOT_PRINTED',receipt_resolved_at=now(),receipt_resolved_by=?
                WHERE tenant_id=? AND id=? AND receipt_status='PENDING'
                """, a.id(), a.tenant(), saleId);
        s.db().update(
                        "INSERT INTO pos_cod_sales(tenant_id,delivery_id,sale_id,cod_amount) VALUES(?,?,?,?)",
                        a.tenant(),
                        id,
                        saleId,
                        cod);
        s.audit(
                a,
                "POS_COD_DELIVERY",
                str(pickup, "number"),
                "DELIVERED · sale " + posted.get("number") + " · due on delivery " + PosSessionService.rs(cod),
                "POS_COD_DELIVERY",
                id);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("deliveryIds", List.of(id));
        out.put("journalIds", List.of(str(posted, "entry_id")));
        out.put("saleId", saleId);
        out.put("saleNumber", posted.get("number"));
        out.put("codAmount", cod);
        return out;
    }

    /** The system cash-on-delivery tender (V116), created on first use; the till never offers it. */
    private Map<String, Object> codMethod(Actor a) {
        var rows = s.list("SELECT * FROM pos_payment_methods WHERE tenant_id=? AND type='COD'", a.tenant());
        if (!rows.isEmpty()) return rows.getFirst();
        String code = s.list("SELECT 1 FROM pos_payment_methods WHERE tenant_id=? AND code='COD'", a.tenant())
                        .isEmpty()
                ? "COD"
                : "COD_TENDER";
        s.db().update("""
                INSERT INTO pos_payment_methods(id,tenant_id,code,name,type,account,reference_required,sort_order,
                                                created_by,updated_by)
                VALUES(?,?,?,'Cash on delivery','COD',?,false,90,?,?)""", Store.id(), a.tenant(), code, COD_RECEIVABLE, a.id(), a.id());
        return s.one("SELECT * FROM pos_payment_methods WHERE tenant_id=? AND type='COD'", a.tenant());
    }

    private static boolean exception(Map<String, Object> event) {
        return "FAILED".equals(event.get("status")) || "REFUSED".equals(event.get("status"));
    }

    private static void assigned(Map<String, Object> pickup, String id) {
        require(id.equals(pickup.get("cod_delivery_id")), "This pickup is no longer assigned to the delivery");
    }

    public Map<String, Object> cancel(Actor a, String id, @Valid @NotNull Cancel c, String key) {
        a.allow(PosAccess.MANAGERS);
        return end(a, id, "CANCELLED", c, c.reason(), null, key);
    }

    /**
     * The manager received every handed-over line and lot back. The pickup is open again with its holds, or with
     * {@code releaseStock} cancelled: its holds go back to free stock and the advance stays as customer credit. Damaged
     * units of a courier lot move into a new QUARANTINE lot (a RETURN inspection decides them).
     */
    public Map<String, Object> handback(Actor a, String id, @Valid @NotNull Handback c, String key) {
        a.allow(PosAccess.MANAGERS);
        require(Boolean.TRUE.equals(c.allCustodyConfirmed()), "Confirm physical receipt of every line and lot");
        boolean release = Boolean.TRUE.equals(c.releaseStock());
        var damaged = c.quarantine() == null ? List.<Damaged>of() : c.quarantine();
        require(release || damaged.isEmpty(), "Release the stock to quarantine damaged goods");
        return end(a, id, "RETURNED", c, c.reason(), release ? damaged : null, key);
    }

    private Map<String, Object> end(
            Actor a, String id, String status, Object body, String reason, List<Damaged> release, String key) {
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
            else
                require(
                        !events.isEmpty() && exception(events.getFirst()),
                        "Only failed or refused deliveries can be handed back");
            int next = events.isEmpty() ? 1 : ((Number) events.getFirst().get("event_no")).intValue() + 1;
            s.db().update("""
                    INSERT INTO pos_cod_events(tenant_id,delivery_id,event_no,status,occurred_at,reason,recorded_by)
                    VALUES(?,?,?,?,clock_timestamp() AT TIME ZONE 'Asia/Colombo',?,?)
                    """, a.tenant(), id, next, status, reason.strip(), a.id());
            var quarantined = new ArrayList<String>();
            if (release != null) quarantined.addAll(releaseStock(a, id, pickup, reason.strip(), release));
            var out = result(a, pickup, id, status, List.of());
            if (release == null) return out;
            var released = new LinkedHashMap<>(out);
            released.put("pickupCancelled", true);
            released.put("quarantineLotIds", quarantined);
            return released;
        });
    }

    /** Cancels the returned pickup: holds back to free stock, damaged units into new QUARANTINE lots. */
    private List<String> releaseStock(
            Actor a, String id, Map<String, Object> pickup, String reason, List<Damaged> damaged) {
        String pickupId = str(pickup, "id");
        bookings.release(a, pickupId);
        s.db().update("""
                        UPDATE pos_pickup_orders SET status='CANCELLED',closed_by=?,closed_at=now(),cancellation_reason=?,
                            version=version+1
                        WHERE tenant_id=? AND id=? AND status='OPEN'
                        """, a.id(), "Returned by the courier: " + reason, a.tenant(), pickupId);
        s.audit(
                a,
                "POS_PICKUP_CANCELLED",
                str(pickup, "number"),
                "Returned by the courier: " + reason,
                "POS_PICKUP",
                pickupId);
        var custody = new HashMap<String, BigDecimal>();
        for (var lot : s.list("""
                SELECT lot_id,SUM(quantity) AS quantity FROM pos_cod_custody
                WHERE tenant_id=? AND delivery_id=? GROUP BY lot_id
                """, a.tenant(), id)) custody.put(str(lot, "lot_id"), dec(lot.get("quantity")));
        var seen = new HashSet<String>();
        var lots = new ArrayList<String>();
        String reference = "COD-RETURN-" + pickup.get("number");
        for (var d : damaged) {
            require(seen.add(d.lotId()), "List each damaged lot once");
            BigDecimal held = custody.get(d.lotId());
            require(
                    held != null && d.quantity().compareTo(held) <= 0,
                    "Quarantine only goods the courier took, up to the quantity handed over");
            var lot = s.one("SELECT item_id,warehouse_id FROM lots WHERE tenant_id=? AND id=?", a.tenant(), d.lotId());
            BigDecimal value = s.ledger(a, d.lotId(), d.quantity().negate(), reference, "POS_COD_RETURN");
            String quarantine = ledger.restockQuarantine(
                    a, str(lot, "item_id"), str(lot, "warehouse_id"), d.quantity(), value.negate(), reference);
            s.db().update("""
                            INSERT INTO pos_cod_quarantine(tenant_id,delivery_id,lot_id,quarantine_lot_id,quantity)
                            VALUES(?,?,?,?,?)""", a.tenant(), id, d.lotId(), quarantine, d.quantity());
            lots.add(quarantine);
        }
        return lots;
    }

    // ------------------------------------------------------------------ collections

    /**
     * The courier collected cash from the customer of a delivered order (a part payment too): Dr COURIER_CUSTODY / Cr
     * COD_RECEIVABLE, dated today. Never more than the customer still owes.
     */
    public Map<String, Object> collect(Actor a, String id, @Valid @NotNull Collection c, String key) {
        a.allow(PosAccess.MANAGERS);
        var scope = lock(a);
        var pickup = deliveryPickup(a, scope, id);
        return s.once(a, key, "cod-collect:" + id, c, () -> {
            var sold = s.list(
                    "SELECT cod_amount FROM pos_cod_sales WHERE tenant_id=? AND delivery_id=? FOR UPDATE",
                    a.tenant(),
                    id);
            require(!sold.isEmpty(), "Confirm the delivery before recording what the courier collected");
            var handover = s.one("""
                    SELECT e.courier_id,e.occurred_at,c.name AS courier FROM pos_cod_events e
                    JOIN pos_cod_couriers c ON c.tenant_id=e.tenant_id AND c.id=e.courier_id
                    WHERE e.tenant_id=? AND e.delivery_id=? AND e.event_no=1""", a.tenant(), id);
            checkTime(c.collectedAt(), handover, "occurred_at");
            BigDecimal due = dec(sold.getFirst().get("cod_amount")).subtract(collected(a, id));
            require(
                    c.amount().compareTo(due) <= 0,
                    "The customer owes " + PosSessionService.rs(due) + " on this delivery");
            String number = s.number(a, "CODC");
            var p = PosLedger.postings();
            PosLedger.add(p, COURIER_CUSTODY, c.amount());
            PosLedger.add(p, COD_RECEIVABLE, c.amount().negate());
            String entry = ledger.post(
                    a,
                    number,
                    "Cash on delivery collected by " + handover.get("courier") + " for " + pickup.get("number"),
                    Store.today(),
                    p);
            String collection = Store.id();
            String reference = c.reference() == null || c.reference().isBlank()
                    ? null
                    : c.reference().strip();
            s.db().update(
                            """
                            INSERT INTO pos_cod_collections(id,tenant_id,number,delivery_id,courier_id,amount,collected_at,
                                posting_date,reference,entry_id,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
                            collection,
                            a.tenant(),
                            number,
                            id,
                            handover.get("courier_id"),
                            c.amount(),
                            c.collectedAt(),
                            Store.today(),
                            reference,
                            entry,
                            a.id());
            s.audit(
                    a,
                    "POS_COD_COLLECTED",
                    number,
                    PosSessionService.rs(c.amount()) + " collected by " + handover.get("courier") + " for "
                            + pickup.get("number"),
                    "POS_COD_DELIVERY",
                    id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", collection);
            out.put("number", number);
            out.put("deliveryIds", List.of(id));
            out.put("journalIds", List.of(entry));
            out.put("customerDue", due.subtract(c.amount()));
            return out;
        });
    }

    /** Reverses a collection no remittance has settled: Dr COD_RECEIVABLE / Cr COURIER_CUSTODY, dated today. */
    public Map<String, Object> reverseCollection(Actor a, String collectionId, @Valid @NotNull Reverse c, String key) {
        a.allow(PosAccess.MANAGERS);
        var scope = lock(a);
        var collection = s.one(
                "SELECT * FROM pos_cod_collections WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), collectionId);
        var pickup = deliveryPickup(a, scope, str(collection, "delivery_id"));
        return s.once(a, key, "cod-collection-reverse:" + collectionId, c, () -> {
            require(
                    s.list(
                                    "SELECT 1 FROM pos_cod_collection_reversals WHERE tenant_id=? AND collection_id=?",
                                    a.tenant(),
                                    collectionId)
                            .isEmpty(),
                    "This collection was already reversed");
            require(
                    s.list(
                                    "SELECT 1 FROM pos_cod_remittance_lines WHERE tenant_id=? AND collection_id=?",
                                    a.tenant(),
                                    collectionId)
                            .isEmpty(),
                    "A collection settled by a remittance cannot be reversed");
            BigDecimal amount = dec(collection.get("amount"));
            String number = str(collection, "number");
            var p = PosLedger.postings();
            PosLedger.add(p, COD_RECEIVABLE, amount);
            PosLedger.add(p, COURIER_CUSTODY, amount.negate());
            String entry = ledger.post(
                    a,
                    number + "-R",
                    "Reversal of cash on delivery collection " + number + ": "
                            + c.reason().strip(),
                    Store.today(),
                    p);
            s.db().update("""
                            INSERT INTO pos_cod_collection_reversals(tenant_id,collection_id,reason,posting_date,entry_id,
                                reversed_by)
                            VALUES(?,?,?,?,?,?)""", a.tenant(), collectionId, c.reason().strip(), Store.today(), entry, a.id());
            s.audit(
                    a,
                    "POS_COD_COLLECTION_REVERSED",
                    number,
                    PosSessionService.rs(amount) + " for " + pickup.get("number") + " · "
                            + c.reason().strip(),
                    "POS_COD_DELIVERY",
                    str(collection, "delivery_id"));
            return Map.of("id", collectionId, "number", number, "journalIds", List.of(entry));
        });
    }

    /** Active (unreversed) collections of a delivery. */
    private BigDecimal collected(Actor a, String deliveryId) {
        return dec(s.db().queryForObject("""
                        SELECT COALESCE(SUM(c.amount),0) FROM pos_cod_collections c
                        WHERE c.tenant_id=? AND c.delivery_id=? AND NOT EXISTS (
                            SELECT 1 FROM pos_cod_collection_reversals r WHERE r.tenant_id=c.tenant_id AND r.collection_id=c.id)""", BigDecimal.class, a.tenant(), deliveryId));
    }

    // ------------------------------------------------------------------ shared

    private WarehouseScope.Snapshot lock(Actor a) {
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

    static LocalDateTime now() {
        return LocalDateTime.now(Store.BUSINESS_ZONE);
    }

    static void checkTime(LocalDateTime time, Map<String, Object> previous, String field) {
        LocalDateTime start = ((java.sql.Timestamp) previous.get(field)).toLocalDateTime();
        require(!time.isBefore(start) && !time.isAfter(now()), "Choose a time from the last event through now");
    }

    private Map<String, Object> result(
            Actor a, Map<String, Object> pickup, String id, String status, List<String> journals) {
        s.audit(a, "POS_COD_DELIVERY", str(pickup, "number"), status, "POS_COD_DELIVERY", id);
        return Map.of("id", id, "deliveryIds", List.of(id), "journalIds", journals);
    }
}
