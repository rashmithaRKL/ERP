package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.CodDeliveryService.HandoverLine;
import lk.dexlanka.erp.pos.CodDeliveryService.HeldLot;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs under the tenant, register and pickup locks. V89 holds are aggregated by lot.
 * Reconstruct a whole pickup in the original reservation order and require exact agreement
 * before accepting custody. No stock is released, re-reserved, issued or journaled.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
class CodPickupIntegration {
    record Quote(BigDecimal total, List<HandoverLine> lines) {}

    private final Store s;
    private final PosAccess access;
    private final PosPricing pricing;
    private final PosLedger ledger;
    private final PosPickupService bookings;

    CodPickupIntegration(Store s, PosAccess access, PosPricing pricing, PosLedger ledger, PosPickupService bookings) {
        this.s = s;
        this.access = access;
        this.pricing = pricing;
        this.ledger = ledger;
        this.bookings = bookings;
    }

    public Quote quote(Actor a, Map<String, Object> pickup, LocalDate promised, boolean dispatch) {
        if (dispatch && pickup.get("cake_details") != null)
            require("READY".equals(pickup.get("cake_stage")), "Mark the cake ready before dispatch");
        var register = access.sellingRegister(a, str(pickup, "register_id"), false);
        // V115: what remains of the booking after any partial collections; its cart lines follow the pickup lines.
        var remaining = bookings.checkout(a, register, pickup, false, null, null);
        var cart = remaining.cart();
        var pickupLines = new ArrayList<>(remaining.take().keySet());
        require(pickup.get("customer_id").equals(cart.customerId()), "Review the pickup customer");
        var priced = pricing.price(a, register, Store.today(), cart);
        require(priced.overrides().isEmpty(), "Review the pickup prices at the till");
        var lots = holds(a, pickup, promised);
        var left = new LinkedHashMap<String, BigDecimal>();
        for (var lot : lots) left.put(str(lot, "lot_id"), dec(lot.get("quantity")));
        var byLine = new HashMap<Integer, List<HeldLot>>();
        for (var demand : ledger.demands(a, priced.lines())) {
            BigDecimal needed = demand.quantity();
            for (var lot : lots) {
                if (needed.signum() == 0) break;
                if (!demand.itemId().equals(lot.get("item_id"))) continue;
                String lotId = str(lot, "lot_id");
                BigDecimal take = left.get(lotId).min(needed);
                if (take.signum() == 0) continue;
                byLine.computeIfAbsent(demand.lineNo(), ignored -> new ArrayList<>())
                        .add(new HeldLot(lotId, take.stripTrailingZeros()));
                left.put(lotId, left.get(lotId).subtract(take));
                needed = needed.subtract(take);
            }
            require(needed.signum() == 0, "This pickup does not have the reserved stock needed for dispatch");
        }
        require(left.values().stream().allMatch(v -> v.signum() == 0), "The pickup holds need reconciliation");
        var lines = new ArrayList<HandoverLine>();
        for (var line : priced.lines()) {
            if (!"ITEM".equals(line.kind())) continue;
            lines.add(new HandoverLine(
                    Integer.toString(pickupLines.get(line.lineNo() - 1)),
                    line.quantity(),
                    byLine.getOrDefault(line.lineNo(), List.of())));
        }
        require(!lines.isEmpty(), "There are no goods for delivery");
        return new Quote(priced.total(), lines);
    }

    /** V116: the delivered booking as the sale collects it: everything that remains, the deposit still held. */
    PosPickupService.Pickup checkout(Actor a, Map<String, Object> register, Map<String, Object> pickup) {
        return bookings.checkout(a, register, pickup, true, null, null);
    }

    /** The courier's lots of a delivery by the line number of the sale's cart ({@code pickup.take()} order). */
    Map<Integer, List<PosSaleService.DeliveredLot>> delivered(
            Actor a, String deliveryId, PosPickupService.Pickup pickup) {
        var pickupLines = new ArrayList<>(pickup.take().keySet());
        var out = new HashMap<Integer, List<PosSaleService.DeliveredLot>>();
        for (var lot : s.list("""
                SELECT c.pickup_line_id,c.lot_id,l.item_id,c.quantity
                FROM pos_cod_custody c JOIN lots l ON l.tenant_id=c.tenant_id AND in_company(l.company_id) AND l.id=c.lot_id
                WHERE c.tenant_id=? AND c.delivery_id=? ORDER BY c.pickup_line_id,c.lot_id
                """, a.tenant(), deliveryId)) {
            int line = pickupLines.indexOf(Integer.parseInt(str(lot, "pickup_line_id"))) + 1;
            require(line > 0, "The courier's goods do not match the order");
            out.computeIfAbsent(line, n -> new ArrayList<>())
                    .add(new PosSaleService.DeliveredLot(
                            str(lot, "lot_id"), str(lot, "item_id"), dec(lot.get("quantity"))));
        }
        return out;
    }

    private List<Map<String, Object>> holds(Actor a, Map<String, Object> pickup, LocalDate promised) {
        var holds =
                s.list("""
                SELECT h.lot_id,h.quantity,l.item_id,l.warehouse_id,
                       (l.status='RELEASED' AND active_recall_hold(l.tenant_id,l.id) IS NULL
                        AND (l.expiry_date IS NULL OR l.expiry_date>=?)
                        AND b.reserved>=h.quantity AND b.quantity>=b.reserved) AS eligible
                FROM pos_pickup_lots h
                JOIN lots l ON l.tenant_id=h.tenant_id AND in_company(l.company_id) AND l.id=h.lot_id
                JOIN stock_balances b ON b.tenant_id=h.tenant_id AND in_company(b.company_id) AND b.lot_id=h.lot_id
                WHERE h.tenant_id=? AND h.pickup_id=?
                ORDER BY l.item_id,l.expiry_date NULLS LAST,l.created_at,l.id
                FOR UPDATE OF h,b
                """, promised.isAfter(Store.today()) ? promised : Store.today(), a.tenant(), pickup.get("id"));
        for (var lot : holds) {
            require(
                    pickup.get("warehouse_id").equals(lot.get("warehouse_id"))
                            && Boolean.TRUE.equals(lot.get("eligible")),
                    "A held lot is unavailable, expired or on hold");
        }
        return holds;
    }

    /** A retry keeps the sealed manifest. Never replace an ineligible lot with a different one. */
    public void checkRetry(Actor a, String id, Map<String, Object> pickup) {
        s.one("""
                SELECT 1 FROM pos_cod_events e JOIN pos_cod_couriers c
                  ON c.tenant_id=e.tenant_id AND c.id=e.courier_id
                WHERE e.tenant_id=? AND e.delivery_id=? AND e.event_no=1 AND c.active FOR SHARE OF c
                """, a.tenant(), id);
        var held = new HashMap<String, BigDecimal>();
        for (var lot : holds(a, pickup, Store.today())) held.put(str(lot, "lot_id"), dec(lot.get("quantity")));
        for (var lot : s.list("""
                SELECT lot_id,SUM(quantity) AS quantity FROM pos_cod_custody
                WHERE tenant_id=? AND delivery_id=? GROUP BY lot_id
                """, a.tenant(), id)) {
            var quantity = held.remove(str(lot, "lot_id"));
            require(
                    quantity != null && quantity.compareTo(dec(lot.get("quantity"))) == 0,
                    "Delivery holds have changed");
        }
        require(held.isEmpty(), "Delivery holds have changed");
    }
}
