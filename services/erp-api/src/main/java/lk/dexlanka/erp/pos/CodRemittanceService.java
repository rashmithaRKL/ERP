package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.server.ResponseStatusException;

/**
 * V116: a courier hands the cash on delivery it collected over at a till. The cashier records it in their own open
 * shift of today: the collections it settles (gross), the fee the courier kept and the cash received into the drawer.
 * One entry: Dr POS_CASH the cash received, Dr COURIER_FEES the fee, Dr/Cr CASH_OVER_SHORT the variance (received −
 * (gross − fee)), Cr COURIER_CUSTODY the gross; the cash received is a cash-in movement of the shift on
 * COURIER_CUSTODY, so the drawer, the close and the reconciliation count it. A fee or a variance needs a supervisor's
 * COD_REMITTANCE approval for their sum, under the register's second-person rule, and a reason ({@code varianceReason}).
 */
@Service
@Validated
@Transactional
class CodRemittanceService {
    static final String APPROVAL = "COD_REMITTANCE";

    record Allocation(
            @NotBlank @Size(max = 80) String collectionId,

            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2)
            BigDecimal amount) {}

    record Remittance(
            @NotBlank @Size(max = 80) String sessionId,
            @NotBlank @Size(max = 80) String courierId,
            @NotBlank @Size(max = 100) String reference,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal received,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal fee,

            @NotNull @Size(min = 1, max = 100) List<@NotNull @Valid Allocation> allocations,
            @Size(max = 80) String overrideId,
            @Size(max = 200) String varianceReason) {}

    private final Store s;
    private final PosAccess access;
    private final PosLedger ledger;
    private final PosOverrideService overrides;

    CodRemittanceService(Store s, PosAccess access, PosLedger ledger, PosOverrideService overrides) {
        this.s = s;
        this.access = access;
        this.ledger = ledger;
        this.overrides = overrides;
    }

    public Map<String, Object> remit(Actor a, @Valid @NotNull Remittance c, String key) {
        a.allow(PosAccess.TILL);
        s.lock(a);
        return s.once(a, key, "cod-remittance:" + c.sessionId(), c, () -> {
            var session = access.openSession(a, c.sessionId());
            String sessionId = str(session, "id");
            String registerId = str(session, "register_id");
            var register = access.register(a, registerId, false);
            var couriers = s.list(
                    "SELECT id,name FROM pos_cod_couriers WHERE tenant_id=? AND id=? FOR SHARE",
                    a.tenant(),
                    c.courierId());
            if (couriers.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Courier not found");
            var courier = couriers.getFirst();
            String reference = c.reference().strip();
            require(
                    s.list("""
                                    SELECT 1 FROM pos_cod_remittances
                                    WHERE tenant_id=? AND courier_id=? AND lower(btrim(reference))=lower(?)""", a.tenant(), c.courierId(), reference).isEmpty(),
                    "Remittance " + reference + " of " + courier.get("name") + " is already recorded");

            BigDecimal gross = BigDecimal.ZERO;
            var seen = new HashSet<String>();
            for (var line : c.allocations()) {
                require(seen.add(line.collectionId()), "List each collection once");
                var rows = s.list("""
                        SELECT c.amount,c.courier_id,p.warehouse_id,
                               EXISTS (SELECT 1 FROM pos_cod_collection_reversals r
                                       WHERE r.tenant_id=c.tenant_id AND r.collection_id=c.id) AS reversed,
                               c.amount-COALESCE((SELECT SUM(l.amount) FROM pos_cod_remittance_lines l
                                                  WHERE l.tenant_id=c.tenant_id AND l.collection_id=c.id),0) AS held
                        FROM pos_cod_collections c
                        JOIN pos_cod_deliveries d ON d.tenant_id=c.tenant_id AND d.id=c.delivery_id
                        JOIN pos_pickup_orders p ON p.tenant_id=d.tenant_id AND p.id=d.pickup_id
                        WHERE c.tenant_id=? AND c.id=? FOR UPDATE OF c""", a.tenant(), line.collectionId());
                if (rows.isEmpty()
                        || !register.get("warehouse_id").equals(rows.getFirst().get("warehouse_id")))
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Collection not found");
                var collection = rows.getFirst();
                require(
                        c.courierId().equals(collection.get("courier_id")),
                        "A remittance settles only its own courier's collections");
                require(!Boolean.TRUE.equals(collection.get("reversed")), "That collection was reversed");
                require(
                        line.amount().compareTo(dec(collection.get("held"))) <= 0,
                        "The courier holds " + PosSessionService.rs(dec(collection.get("held")))
                                + " of that collection");
                gross = gross.add(line.amount());
            }
            BigDecimal fee = c.fee();
            BigDecimal received = c.received();
            require(fee.compareTo(gross) <= 0, "The courier fee cannot be more than the collections it settles");
            BigDecimal variance = received.subtract(gross.subtract(fee));
            String number = s.number(a, "CODR");
            String override = null;
            BigDecimal approval = fee.add(variance.abs());
            String given = c.varianceReason() == null ? "" : c.varianceReason().strip();
            require(
                    approval.signum() == 0 || given.length() >= 3,
                    "Give a reason for the courier fee or the cash over or short");
            // Without a fee or an over/short there is nothing to explain, so a reason sent anyway is not kept.
            String reason = approval.signum() == 0 ? null : given;
            if (approval.signum() > 0)
                override = overrides
                        .consume(
                                a,
                                registerId,
                                sessionId,
                                c.overrideId() == null || c.overrideId().isBlank()
                                        ? List.of()
                                        : List.of(c.overrideId()),
                                List.of(new PosOverrideService.Requirement(
                                        APPROVAL,
                                        c.courierId() + ":" + reference,
                                        approval,
                                        courier.get("name") + " keeps a fee of " + PosSessionService.rs(fee)
                                                + " and the cash differs by " + PosSessionService.rs(variance) + ": "
                                                + reason)),
                                number)
                        .getFirst();

            LocalDate date = PosAccess.businessDate(session);
            var p = PosLedger.postings();
            PosLedger.add(p, PosLedger.POS_CASH, received);
            PosLedger.add(p, CodDeliveryService.COURIER_FEES, fee);
            PosLedger.add(p, PosLedger.OVER_SHORT, variance.negate());
            PosLedger.add(p, CodDeliveryService.COURIER_CUSTODY, gross.negate());
            String entry = ledger.post(
                    a,
                    number,
                    "Cash on delivery remitted by " + courier.get("name") + " (" + reference + ") into till session "
                            + session.get("number"),
                    date,
                    p);
            String movement = null;
            if (received.signum() > 0) {
                movement = id();
                s.db().update(
                                """
                                INSERT INTO pos_cash_movements(id,tenant_id,session_id,number,kind,amount,account,reason,
                                    entry_id,created_by)
                                VALUES(?,?,?,?,'IN',?,?,?,?,?)""",
                                movement,
                                a.tenant(),
                                sessionId,
                                s.number(a, "PCM"),
                                received,
                                CodDeliveryService.COURIER_CUSTODY,
                                "COD remittance " + number,
                                entry,
                                a.id());
            }
            String remittance = id();
            s.db().update(
                            """
                            INSERT INTO pos_cod_remittances(id,tenant_id,number,courier_id,register_id,session_id,
                                business_date,reference,gross,fee,received,variance,variance_reason,override_id,
                                cash_movement_id,entry_id,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            remittance,
                            a.tenant(),
                            number,
                            c.courierId(),
                            registerId,
                            sessionId,
                            date,
                            reference,
                            gross,
                            fee,
                            received,
                            variance,
                            reason,
                            override,
                            movement,
                            entry,
                            a.id());
            for (var line : c.allocations())
                s.db().update("""
                                INSERT INTO pos_cod_remittance_lines(tenant_id,remittance_id,collection_id,amount)
                                VALUES(?,?,?,?)""", a.tenant(), remittance, line.collectionId(), line.amount());
            s.audit(
                    a,
                    "POS_COD_REMITTED",
                    number,
                    courier.get("name") + " · " + reference + " · collections " + PosSessionService.rs(gross)
                            + " · fee " + PosSessionService.rs(fee) + " · cash " + PosSessionService.rs(received)
                            + (variance.signum() == 0 ? "" : " · variance " + PosSessionService.rs(variance))
                            + (reason == null ? "" : " · reason: " + reason)
                            + " · " + session.get("number"),
                    "POS_COD_REMITTANCE",
                    remittance);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", remittance);
            out.put("number", number);
            out.put("gross", gross);
            out.put("fee", fee);
            out.put("received", received);
            out.put("variance", variance);
            out.put("varianceReason", reason);
            out.put("cashMovementId", movement);
            out.put("journalIds", entry == null ? List.of() : List.of(entry));
            return out;
        });
    }
}
