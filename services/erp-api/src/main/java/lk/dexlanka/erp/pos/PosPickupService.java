package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import lk.dexlanka.erp.receivables.PosReceivables;
import lk.dexlanka.erp.serials.SerialHooks;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Cashier bookings and stock holds, fulfilled by normal POS checkout in one transaction. Public for the V134 Ask ERP
 * owner question "which cake orders are due" ({@link #monitor}, read-only).
 */
@Service
public class PosPickupService {
    private static final String EFFECTIVE_OPEN = PosCakeProduction.EFFECTIVE_STATUS + "='OPEN'";
    private static final String DEADLINE_REACHED = "expires_at<=(clock_timestamp() AT TIME ZONE 'Asia/Colombo')";
    private final Store s;
    private final PosAccess access;
    private final PosPricing pricing;
    private final PosLedger ledger;
    private final PosOverrideService overrides;
    private final ObjectMapper json;
    private final WarehouseScope warehouseScope;
    private final SerialHooks serials;
    private final PosCakeProduction cakes;

    PosPickupService(
            Store s,
            PosAccess access,
            PosPricing pricing,
            PosLedger ledger,
            PosOverrideService overrides,
            ObjectMapper json,
            WarehouseScope warehouseScope,
            SerialHooks serials,
            PosCakeProduction cakes) {
        this.s = s;
        this.access = access;
        this.pricing = pricing;
        this.ledger = ledger;
        this.overrides = overrides;
        this.json = json;
        this.warehouseScope = warehouseScope;
        this.serials = serials;
        this.cakes = cakes;
    }

    /**
     * What one checkout collects: the cart to sell (the saved cart for a whole first collection, otherwise the selected
     * or remaining quantities), the deposit still held ({@code advance}), and the line quantities it takes.
     */
    record Pickup(
            String id,
            String number,
            PosCommands.Cart cart,
            String advanceReceiptId,
            BigDecimal advance,
            int version,
            boolean finalCollection,
            Map<Integer, BigDecimal> take,
            Map<Integer, BigDecimal> remainingAfter,
            BigDecimal bookedValue) {

        List<Map<String, Object>> selection() {
            return take.entrySet().stream()
                    .map(e -> Map.<String, Object>of(
                            "line_id", e.getKey(), "quantity", PosCakeProduction.quantity(e.getValue())))
                    .toList();
        }

        List<Map<String, Object>> remaining() {
            return remainingAfter.entrySet().stream()
                    .map(e -> Map.<String, Object>of(
                            "line_id", e.getKey(), "remaining_quantity", PosCakeProduction.quantity(e.getValue())))
                    .toList();
        }
    }

    @Transactional(readOnly = true)
    public Map<String, Object> list(Actor a, String registerId, boolean openOnly, String q, String kind) {
        a.allow(PosAccess.TILL);
        access.register(a, registerId, false);
        var scope = warehouseScope.snapshot(a);
        String term = q == null ? "" : q.strip();
        require(term.length() <= 100, "Search using up to 100 characters");
        String orderKind = kind == null ? "" : kind;
        require(List.of("", "CAKE", "RESERVATION").contains(orderKind), "Choose cakes or reservations");
        return Map.of(
                "items",
                s
                        .list(
                                """
                SELECT p.id,p.number,p.kind,%s,TO_CHAR(p.pickup_at,'YYYY-MM-DD"T"HH24:MI') AS pickup_at,
                       p.instructions,p.quoted_total,p.advance_amount,c.name AS customer,r.number AS advance_receipt,
                       sale.number AS sale_number %s
                FROM pos_pickup_orders p
                JOIN partners c ON c.tenant_id=p.tenant_id AND c.id=p.customer_id
                LEFT JOIN customer_receipts r ON r.tenant_id=p.tenant_id AND in_company(r.company_id) AND r.id=p.advance_receipt_id
                LEFT JOIN pos_sales sale ON sale.tenant_id=p.tenant_id AND sale.id=p.sale_id
                WHERE p.tenant_id=? AND p.register_id=? AND p.cod_delivery_id IS NULL AND (NOT ? OR %s)
                  AND COALESCE(p.warehouse_id=ANY(?::text[]), true)
                  AND (?='' OR p.kind=?)
                  AND (p.number ILIKE ? OR c.name ILIKE ?)
                ORDER BY NOT (%s),p.pickup_at,p.id LIMIT 100
                """.formatted(
                                                PosCakeProduction.LEGACY_STATUS,
                                                PosCakeProduction.PROJECTION,
                                                EFFECTIVE_OPEN,
                                                EFFECTIVE_OPEN),
                                a.tenant(),
                                registerId,
                                openOnly,
                                scope.warehouseIds(),
                                orderKind,
                                orderKind,
                                "%" + term + "%",
                                "%" + term + "%")
                        .stream()
                        .map(cakes::unpack)
                        .toList());
    }

    /** The manager's schedule. Cashiers continue to use their register's booking and collection list. */
    @Transactional(readOnly = true)
    public Map<String, Object> monitor(
            Actor a, String status, String registerId, String kind, String query, String after, int limit) {
        return monitor(a, status, registerId, kind, query, after, limit, "", "");
    }

    /** {@code fromTime}/{@code toTime} (V115, both or neither): the half-open local pickup-time range, up to 93 days. */
    @Transactional(readOnly = true)
    public Map<String, Object> monitor(
            Actor a,
            String status,
            String registerId,
            String kind,
            String query,
            String after,
            int limit,
            String fromTime,
            String toTime) {
        a.allow(PosAccess.MANAGERS);
        require(
                List.of("OPEN", "TODAY", "OVERDUE", "COLLECTED", "CANCELLED", "EXPIRED", "ALL")
                        .contains(status),
                "Choose a pickup status from the monitor");
        require(List.of("", "CAKE", "RESERVATION").contains(kind), "Choose cakes or reservations");
        String term = query.strip();
        require(term.length() <= 100, "Search using up to 100 characters");
        require(limit >= 1 && limit <= 100, "Choose a page size between 1 and 100");
        var now = LocalDateTime.now(Store.BUSINESS_ZONE);
        var start = now.toLocalDate().atStartOfDay();
        var end = start.plusDays(1);
        var from = new StringBuilder("""
                FROM pos_pickup_orders p
                JOIN pos_registers r ON r.tenant_id=p.tenant_id AND r.id=p.register_id
                JOIN partners c ON c.tenant_id=p.tenant_id AND c.id=p.customer_id
                WHERE p.tenant_id=?
                """);
        var args = new ArrayList<Object>();
        args.add(a.tenant());
        var scope = warehouseScope.snapshot(a);
        if (scope.restricted()) {
            from.append(" AND p.warehouse_id=ANY(?::text[]) AND r.warehouse_id=ANY(?::text[])");
            args.add(scope.warehouseIds());
            args.add(scope.warehouseIds());
        }
        if (!registerId.isBlank()) {
            from.append(" AND p.register_id=?");
            args.add(registerId);
        }
        if (!kind.isBlank()) {
            from.append(" AND p.kind=?");
            args.add(kind);
        }
        if (!term.isEmpty()) {
            from.append(" AND (p.number ILIKE ? OR c.name ILIKE ?)");
            args.add("%" + term + "%");
            args.add("%" + term + "%");
        }
        require(fromTime.isBlank() == toTime.isBlank(), "Choose both ends of the pickup time range");
        if (!fromTime.isBlank()) {
            LocalDateTime rangeStart = PosCakeProduction.localTime(fromTime);
            LocalDateTime rangeEnd = PosCakeProduction.localTime(toTime);
            require(
                    rangeEnd.isAfter(rangeStart) && !rangeEnd.isAfter(rangeStart.plusDays(93)),
                    "Choose a pickup time range of up to 93 days");
            from.append(" AND p.pickup_at>=? AND p.pickup_at<?");
            args.add(rangeStart);
            args.add(rangeEnd);
        }
        var countArgs = new ArrayList<Object>(List.of(start, end, now));
        countArgs.addAll(args);
        var counts = s.one("""
                SELECT COUNT(*) AS open,
                       COUNT(*) FILTER (WHERE p.pickup_at>=? AND p.pickup_at<?) AS today,
                       COUNT(*) FILTER (WHERE p.pickup_at<?) AS overdue
                """ + from + " AND " + EFFECTIVE_OPEN, countArgs.toArray());
        if (!after.isBlank()) {
            var cursorArgs = new ArrayList<>(args);
            cursorArgs.add(after);
            var cursor = s.list("SELECT p.pickup_at " + from + " AND p.id=?", cursorArgs.toArray());
            if (cursor.isEmpty()) return Map.of("items", List.of(), "next", "", "counts", counts);
            from.append(" AND (p.pickup_at,p.id)>(?,?)");
            args.add(cursor.getFirst().get("pickup_at"));
            args.add(after);
        }
        switch (status) {
            case "TODAY" -> {
                from.append(" AND ").append(EFFECTIVE_OPEN).append(" AND p.pickup_at>=? AND p.pickup_at<?");
                args.add(start);
                args.add(end);
            }
            case "OVERDUE" -> {
                from.append(" AND ").append(EFFECTIVE_OPEN).append(" AND p.pickup_at<?");
                args.add(now);
            }
            case "ALL" -> {}
            case "CANCELLED" ->
                from.append(" AND ").append(PosCakeProduction.EFFECTIVE_STATUS).append(" IN ('CANCELLED','EXPIRED')");
            default -> {
                from.append(" AND ").append(PosCakeProduction.EFFECTIVE_STATUS).append("=?");
                args.add(status);
            }
        }
        args.addFirst(now);
        args.add(limit + 1);
        var rows = s.list(
                """
                SELECT p.id,p.number,p.kind,%s,TO_CHAR(p.pickup_at,'YYYY-MM-DD"T"HH24:MI') AS pickup_at,
                       (%s AND p.pickup_at<?) AS overdue,
                       r.name AS register_name,c.name AS customer,p.quoted_total,p.advance_amount,
                       p.instructions,p.cancellation_reason
                """.formatted(PosCakeProduction.LEGACY_STATUS, EFFECTIVE_OPEN) + PosCakeProduction.PROJECTION
                        + from + " ORDER BY p.pickup_at,p.id LIMIT ?",
                args.toArray());
        var items = rows.subList(0, Math.min(limit, rows.size())).stream()
                .map(cakes::unpack)
                .toList();
        return Map.of(
                "items", items, "next", rows.size() > limit ? items.getLast().get("id") : "", "counts", counts);
    }

    @Transactional
    public Map<String, Object> create(Actor a, PosCommands.BookPickup c, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-pickup:" + c.sessionId(), c, () -> {
            var session = access.openSession(a, c.sessionId());
            String registerId = str(session, "register_id");
            var register = access.register(a, registerId, false);
            LocalDate date = LocalDate.parse(str(session, "business_date"));
            LocalDateTime pickupAt;
            try {
                pickupAt = LocalDateTime.parse(c.pickupAt());
            } catch (DateTimeParseException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid pickup date and time");
            }
            require(pickupAt.isAfter(LocalDateTime.now(ZoneId.of("Asia/Colombo"))), "Pickup must be in the future");
            LocalDateTime expiry = PosCakeProduction.localTime(c.expiresAt());
            require(
                    expiry == null || ("RESERVATION".equals(c.kind()) && !expiry.isBefore(pickupAt)),
                    "Reservation expiry must be at or after pickup time");
            var priced = pricing.price(a, register, date, c.cart());
            require(priced.customer() != null, "Select a named customer for pickup");
            require(priced.total().signum() > 0, "A pickup order needs a total above zero");
            require(
                    priced.total().compareTo(c.expectedTotal()) == 0,
                    "The order total changed. Close the booking form and review it again");
            require(
                    priced.overrides().isEmpty(),
                    "Remove price overrides or discounts that require supervisor approval");
            require(priced.lines().stream().anyMatch(l -> l.kind().equals("ITEM")), "Add at least one product");
            String instructions =
                    c.instructions() == null ? "" : c.instructions().strip();
            require(!c.kind().equals("CAKE") || !instructions.isEmpty(), "Enter the custom cake instructions");
            require(c.advance().compareTo(priced.total()) <= 0, "The advance cannot be more than the order total");
            // V104: made-to-order items have no stock to hold; they are booked as cake orders.
            for (var l : priced.lines())
                require(
                        c.kind().equals("CAKE") || !ItemTypes.madeToOrder(l.itemType()),
                        "Book SKU " + l.sku() + " as a cake order: a reservation holds stock, and made-to-order items"
                                + " have none");
            // V112 (MB-6b): serial-tracked items are sold at the till with their serials, not booked.
            serials.refuseInPickup(
                    a,
                    priced.lines().stream()
                            .filter(l -> l.kind().equals("ITEM"))
                            .map(PosPricing.PricedLine::itemId)
                            .toList());

            String pickupId = id();
            String number = s.number(a, "PKU");
            String warehouse = str(register, "warehouse_id");
            String customer = str(priced.customer(), "id");
            var cake = c.cake();
            require(cake == null || "CAKE".equals(c.kind()), "Cake details require a cake order");
            var productionAt = cake == null ? null : PosCakeProduction.productionTime(cake.productionAt(), pickupAt);
            String maker = cake == null ? null : cakes.validMaker(a, warehouse, cake.makerId());
            String cakeDetails = null;
            if (cake != null) {
                var details = new LinkedHashMap<String, Object>();
                details.put("event", cake.event());
                details.put("design", cake.design());
                details.put("flavour", cake.flavour());
                details.put("size", cake.size());
                details.put("allergens", cake.allergens());
                cakeDetails = s.encode(details);
            }
            String receipt = c.advance().signum() == 0
                    ? null
                    : recordAdvance(a, c.sessionId(), customer, c.advance(), date, number);
            s.db().update(
                            """
                    INSERT INTO pos_pickup_orders(id,tenant_id,number,register_id,warehouse_id,customer_id,kind,
                        pickup_at,instructions,cart,quoted_total,advance_amount,advance_receipt_id,created_by,
                        customer_reference,cake_details,production_at,maker_id,expires_at)
                    VALUES(?,?,?,?,?,?,?,?,?,?::jsonb,?,?,?,?,?,?::jsonb,?,?,?)
                    """,
                            pickupId,
                            a.tenant(),
                            number,
                            registerId,
                            warehouse,
                            customer,
                            c.kind(),
                            pickupAt,
                            instructions,
                            s.encode(c.cart()),
                            priced.total(),
                            c.advance(),
                            receipt,
                            a.id(),
                            c.customerReference() == null
                                    ? null
                                    : c.customerReference().strip(),
                            cakeDetails,
                            productionAt,
                            maker,
                            expiry);
            bookLines(a, pickupId, priced);
            if (c.kind().equals("RESERVATION")) reserve(a, pickupId, warehouse, pickupAt.toLocalDate(), priced);
            s.audit(a, "POS_PICKUP_BOOKED", number, c.kind(), "POS_PICKUP", pickupId);
            var result = new LinkedHashMap<String, Object>();
            result.put("id", pickupId);
            result.put("number", number);
            result.put("quoted_total", priced.total());
            result.put("advance_amount", c.advance());
            result.putAll(pickupState(a, pickupId));
            result.put(
                    "advance_receipt",
                    receipt == null
                            ? null
                            : s.one(
                                            "SELECT number FROM customer_receipts WHERE tenant_id=? AND in_company(customer_receipts.company_id) AND id=?",
                                            a.tenant(),
                                            receipt)
                                    .get("number"));
            return result;
        });
    }

    /** V115: one row per saved cart line, with its share of the booked total. */
    private void bookLines(Actor a, String pickupId, PosPricing.Priced priced) {
        var shares = PosPricing.spread(
                priced.total(),
                priced.lines().stream().map(PosPricing.PricedLine::gross).toList());
        for (int i = 0; i < priced.lines().size(); i++) {
            var l = priced.lines().get(i);
            boolean item = "ITEM".equals(l.kind());
            s.db().update(
                            """
                    INSERT INTO pos_pickup_lines(tenant_id,pickup_id,line_no,kind,item_id,charge_code,unit,
                        booked_quantity,booked_amount)
                    VALUES(?,?,?,?,?,?,?,?,?)
                    """,
                            a.tenant(),
                            pickupId,
                            l.lineNo(),
                            item ? "ITEM" : "CHARGE",
                            item ? l.itemId() : null,
                            item ? null : l.chargeCode(),
                            l.unit(),
                            l.quantity(),
                            shares.get(i));
        }
    }

    private String recordAdvance(
            Actor a, String sessionId, String customer, BigDecimal amount, LocalDate date, String number) {
        require(!s.list("""
                SELECT 1 FROM pos_payment_methods WHERE tenant_id=? AND type='CASH' AND active
                """, a.tenant()).isEmpty(), "Cash payments are disabled");
        advanceMethod(a);
        var postings = PosLedger.postings();
        PosLedger.add(postings, PosLedger.POS_CASH, amount);
        PosLedger.add(postings, PosLedger.ADVANCES, amount.negate());
        String entry = ledger.post(a, number, "Cash advance for pickup " + number, date, postings);
        String receipt = PosReceivables.recordPickupAdvance(s, a, customer, amount, date, number, entry);
        s.db().update(
                        """
                INSERT INTO pos_cash_movements(id,tenant_id,session_id,number,kind,amount,account,reason,
                    entry_id,created_by)
                VALUES(?,?,?,?,'IN',?,?,?,?,?)
                """,
                        id(),
                        a.tenant(),
                        sessionId,
                        s.number(a, "PCM"),
                        amount,
                        PosLedger.ADVANCES,
                        "Advance for " + number,
                        entry,
                        a.id());
        return receipt;
    }

    Map<String, Object> advanceMethod(Actor a) {
        var rows = s.list("""
                SELECT * FROM pos_payment_methods WHERE tenant_id=? AND type='STORE_CREDIT' AND active
                ORDER BY sort_order,code LIMIT 1
                """, a.tenant());
        require(!rows.isEmpty(), "Enable the store credit payment method to take or apply a pickup advance");
        return rows.getFirst();
    }

    /**
     * Holds the stock a reservation takes: stocked items themselves and kits their components (V104), in (item, line)
     * order; services, non-stock and digital items hold nothing.
     */
    private void reserve(Actor a, String pickupId, String warehouse, LocalDate date, PosPricing.Priced priced) {
        for (var line : ledger.demands(a, priced.lines())) {
            BigDecimal left = line.quantity();
            for (var lot : ledger.sellableLots(a, line.itemId(), warehouse, date)) {
                if (left.signum() == 0) break;
                BigDecimal take = left.min(dec(lot.get("available")));
                String lotId = str(lot, "id");
                s.db().update(
                                "UPDATE stock_balances SET reserved=reserved+? WHERE tenant_id=? AND lot_id=?",
                                take,
                                a.tenant(),
                                lotId);
                s.db().update("""
                        INSERT INTO pos_pickup_lots(tenant_id,pickup_id,lot_id,quantity) VALUES(?,?,?,?)
                        ON CONFLICT (tenant_id,pickup_id,lot_id) DO UPDATE
                        SET quantity=pos_pickup_lots.quantity+EXCLUDED.quantity
                        """, a.tenant(), pickupId, lotId, take);
                left = left.subtract(take);
            }
            require(left.signum() == 0, "Not enough available stock of " + line.label() + " for this pickup date");
        }
    }

    /** Caller holds the tenant command lock. The release rolls back if checkout, cancellation, or expiry fails. */
    void release(Actor a, String pickupId) {
        for (var lot : s.list("""
                SELECT lot_id,quantity FROM pos_pickup_lots WHERE tenant_id=? AND pickup_id=? ORDER BY lot_id
                """, a.tenant(), pickupId)) {
            var quantity = lot.get("quantity");
            int updated = s.db().update("""
                    UPDATE stock_balances SET reserved=reserved-?
                    WHERE tenant_id=? AND lot_id=? AND reserved>=?
                    """, quantity, a.tenant(), lot.get("lot_id"), quantity);
            require(updated == 1, "The pickup stock hold needs reconciliation");
        }
    }

    /**
     * Releases what one collection takes from the hold: everything left when it completes the booking, otherwise the
     * base quantities of the selected cart per item (lots in id order). A hold short of the selection is refused.
     */
    void releaseFor(Actor a, Pickup pickup, PosPricing.Priced priced) {
        if (pickup.finalCollection()) {
            release(a, pickup.id());
            return;
        }
        var need = new LinkedHashMap<String, BigDecimal>();
        for (var d : ledger.demands(a, priced.lines())) need.merge(d.itemId(), d.quantity(), BigDecimal::add);
        for (var e : need.entrySet()) {
            BigDecimal left = e.getValue();
            for (var lot : s.list("""
                    SELECT pl.lot_id,pl.quantity FROM pos_pickup_lots pl
                    JOIN lots l ON l.tenant_id=pl.tenant_id AND in_company(l.company_id) AND l.id=pl.lot_id
                    WHERE pl.tenant_id=? AND pl.pickup_id=? AND l.item_id=? ORDER BY pl.lot_id
                    """, a.tenant(), pickup.id(), e.getKey())) {
                if (left.signum() == 0) break;
                BigDecimal held = dec(lot.get("quantity"));
                BigDecimal take = left.min(held);
                int updated = s.db().update("""
                        UPDATE stock_balances SET reserved=reserved-?
                        WHERE tenant_id=? AND lot_id=? AND reserved>=?
                        """, take, a.tenant(), lot.get("lot_id"), take);
                require(updated == 1, "The pickup stock hold needs reconciliation");
                if (take.compareTo(held) == 0)
                    s.db().update(
                                    "DELETE FROM pos_pickup_lots WHERE tenant_id=? AND pickup_id=? AND lot_id=?",
                                    a.tenant(),
                                    pickup.id(),
                                    lot.get("lot_id"));
                else
                    s.db().update(
                                    "UPDATE pos_pickup_lots SET quantity=quantity-? WHERE tenant_id=? AND pickup_id=? AND lot_id=?",
                                    take,
                                    a.tenant(),
                                    pickup.id(),
                                    lot.get("lot_id"));
                left = left.subtract(take);
            }
            require(left.signum() == 0, "The pickup stock hold needs reconciliation");
        }
    }

    /** Marks the uncollected quantities released when the remainder of a booking is cancelled or expires. */
    /**
     * V116: a delivery came back and the manager released its stock: the booking is cancelled like a till cancellation
     * (holds and remaining lines released, the unapplied advance left as customer credit, which it answers).
     */
    BigDecimal cancelReturned(Actor a, Map<String, Object> order, String reason) {
        String pickupId = str(order, "id");
        BigDecimal credit = advanceLeft(a, order);
        release(a, pickupId);
        releaseLines(a, pickupId);
        s.db().update("""
                UPDATE pos_pickup_orders SET status='CANCELLED',closed_by=?,closed_at=now(),cancellation_reason=?,version=version+1
                WHERE tenant_id=? AND id=? AND status='OPEN'
                """, a.id(), reason, a.tenant(), pickupId);
        s.audit(a, "POS_PICKUP_CANCELLED", str(order, "number"), reason, "POS_PICKUP", pickupId);
        return credit;
    }

    private void releaseLines(Actor a, String pickupId) {
        s.db().update("""
                UPDATE pos_pickup_lines SET released_quantity=booked_quantity-collected_quantity
                WHERE tenant_id=? AND pickup_id=?
                """, a.tenant(), pickupId);
    }

    /** The deposit still held for the booking: the advance less what earlier collections applied. */
    private BigDecimal advanceLeft(Actor a, Map<String, Object> order) {
        BigDecimal applied = dec(s.db().queryForObject(
                        "SELECT COALESCE(SUM(advance_applied),0) FROM pos_pickup_collections WHERE tenant_id=? AND pickup_id=?",
                        BigDecimal.class,
                        a.tenant(),
                        order.get("id")));
        return dec(order.get("advance_amount")).subtract(applied);
    }

    private Map<String, Object> order(Actor a, String registerId, String pickupId, boolean lock) {
        String sql = "SELECT *, (" + DEADLINE_REACHED + ") AS deadline_reached FROM pos_pickup_orders"
                + " WHERE tenant_id=? AND register_id=? AND id=?";
        var rows = s.list(sql + (lock ? " FOR UPDATE" : ""), a.tenant(), registerId, pickupId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Pickup order not found");
        var order = rows.getFirst();
        warehouseScope.snapshot(a).requireWarehouse(str(order, "warehouse_id"));
        require(order.get("cod_delivery_id") == null, "This pickup is assigned to cash on delivery");
        require(
                !"EXPIRED".equals(order.get("status"))
                        && !("OPEN".equals(order.get("status")) && Boolean.TRUE.equals(order.get("deadline_reached"))),
                "This reservation has expired");
        require("OPEN".equals(order.get("status")), "This pickup order has already been closed");
        return order;
    }

    private Map<String, Object> pickupState(Actor a, String pickupId) {
        var state = s.one(
                "SELECT p.id " + PosCakeProduction.PROJECTION
                        + " FROM pos_pickup_orders p WHERE p.tenant_id=? AND p.id=?",
                a.tenant(),
                pickupId);
        return cakes.unpack(state);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> load(Actor a, String registerId, String pickupId) {
        a.allow(PosAccess.TILL);
        access.sellingRegister(a, registerId, false);
        var order = order(a, registerId, pickupId, false);
        var customer =
                s.one("SELECT name FROM partners WHERE tenant_id=? AND id=?", a.tenant(), order.get("customer_id"));
        var response = pickupState(a, pickupId);
        response.put("number", order.get("number"));
        response.put("cart", s.decode(str(order, "cart")));
        response.put("customer", customer.get("name"));
        response.put("quoted_total", order.get("quoted_total"));
        response.put("advance_amount", order.get("advance_amount"));
        return cakes.withLines(a, response, pickupId);
    }

    Pickup forCheckout(Actor a, Map<String, Object> register, String pickupId, boolean lock) {
        return forCheckout(a, register, pickupId, lock, null, null);
    }

    /**
     * The collection a checkout makes. {@code selection} (reservations only, with {@code expectedVersion}): item lines and
     * quantities collected now; null collects everything that remains. Charge lines go with the last item units.
     */
    Pickup forCheckout(
            Actor a,
            Map<String, Object> register,
            String pickupId,
            boolean lock,
            List<PosCommands.PickupLine> selection,
            Integer expectedVersion) {
        var order = order(a, str(register, "id"), pickupId, lock);
        require(
                register.get("warehouse_id").equals(order.get("warehouse_id")),
                "Return this register to the original warehouse or cancel the pickup");
        require(
                order.get("cake_details") == null || "READY".equals(order.get("cake_stage")),
                "Mark the cake ready before collecting it");
        return checkout(a, register, order, lock, selection, expectedVersion);
    }

    /**
     * The collection of a booking the caller has checked (V116: cash on delivery, whose booking is assigned to a
     * delivery and checked by the delivery itself). See {@link #forCheckout}.
     */
    Pickup checkout(
            Actor a,
            Map<String, Object> register,
            Map<String, Object> order,
            boolean lock,
            List<PosCommands.PickupLine> selection,
            Integer expectedVersion) {
        String pickupId = str(order, "id");
        int version = ((Number) order.get("version")).intValue();
        if (selection != null) {
            // The quote reads without a version; the sale (which locks) must name the version it saw.
            require(!lock || expectedVersion != null, "Send the pickup version with a partial collection");
            require("RESERVATION".equals(order.get("kind")), "Collect a cake order in full");
        }
        if (expectedVersion != null)
            require(expectedVersion == version, "The pickup changed. Refresh the order and try again");
        PosCommands.Cart saved;
        try {
            saved = json.readValue(str(order, "cart"), PosCommands.Cart.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not open the saved pickup cart", e);
        }
        var lines = s.list(
                "SELECT * FROM pos_pickup_lines WHERE tenant_id=? AND pickup_id=? ORDER BY line_no"
                        + (lock ? " FOR UPDATE" : ""),
                a.tenant(),
                pickupId);
        require(lines.size() == saved.lines().size(), "The pickup lines need reconciliation");
        var take = new TreeMap<Integer, BigDecimal>();
        if (selection == null) {
            for (var l : lines) {
                BigDecimal left = remaining(l);
                if (left.signum() > 0) take.put(((Number) l.get("line_no")).intValue(), left);
            }
        } else {
            for (var pick : selection) {
                int no = pick.lineId();
                require(no >= 1 && no <= lines.size(), "Line " + no + " is not on this pickup");
                var l = lines.get(no - 1);
                require("ITEM".equals(l.get("kind")), "Charges are collected with the last items");
                require(!take.containsKey(no), "Choose line " + no + " once");
                BigDecimal left = remaining(l);
                require(
                        pick.quantity().compareTo(left) <= 0,
                        "Only " + PosCakeProduction.quantity(left).toPlainString() + " of line " + no + " remain");
                take.put(no, pick.quantity());
            }
            boolean itemsDone = lines.stream()
                    .filter(l -> "ITEM".equals(l.get("kind")))
                    .allMatch(l -> remaining(l)
                                    .subtract(
                                            take.getOrDefault(((Number) l.get("line_no")).intValue(), BigDecimal.ZERO))
                                    .signum()
                            == 0);
            if (itemsDone)
                for (var l : lines)
                    if ("CHARGE".equals(l.get("kind")) && remaining(l).signum() > 0)
                        take.put(((Number) l.get("line_no")).intValue(), remaining(l));
        }
        require(!take.isEmpty(), "Nothing is left to collect on this pickup");
        var after = new TreeMap<Integer, BigDecimal>();
        boolean untouched = true;
        for (var l : lines) {
            int no = ((Number) l.get("line_no")).intValue();
            after.put(no, remaining(l).subtract(take.getOrDefault(no, BigDecimal.ZERO)));
            if (dec(l.get("collected_quantity")).signum() > 0) untouched = false;
        }
        boolean last = after.values().stream().allMatch(q -> q.signum() == 0);
        BigDecimal quoted = dec(order.get("quoted_total"));
        PosCommands.Cart cart;
        BigDecimal bookedValue;
        if (untouched && last) {
            cart = saved;
            bookedValue = quoted;
        } else {
            require(
                    saved.saleDiscountAmount() == null
                            || saved.saleDiscountAmount().signum() == 0,
                    "Collect this pickup in full: it has a fixed order discount");
            var part = new ArrayList<PosCommands.Line>();
            for (var e : take.entrySet()) {
                var line = saved.lines().get(e.getKey() - 1);
                var row = lines.get(e.getKey() - 1);
                BigDecimal booked = dec(row.get("booked_quantity"));
                BigDecimal before = dec(row.get("collected_quantity"));
                BigDecimal discount = line.discountAmount() == null
                        ? null
                        : share(line.discountAmount(), before.add(e.getValue()), booked)
                                .subtract(share(line.discountAmount(), before, booked));
                part.add(new PosCommands.Line(
                        line.itemId(),
                        line.chargeCode(),
                        line.unit(),
                        e.getValue(),
                        line.unitPrice(),
                        line.discountPct(),
                        discount,
                        null));
            }
            cart = new PosCommands.Cart(
                    saved.customerId(), part, saved.saleDiscountPct(), saved.saleDiscountAmount(), saved.overrideIds());
            if (last) {
                bookedValue = quoted.subtract(dec(s.db().queryForObject(
                                "SELECT COALESCE(SUM(booked_value),0) FROM pos_pickup_collections WHERE tenant_id=? AND pickup_id=?",
                                BigDecimal.class,
                                a.tenant(),
                                pickupId)));
            } else {
                if (lines.stream().anyMatch(l -> l.get("booked_amount") == null))
                    lines = shareBookedTotal(a, register, saved, lines, quoted, pickupId);
                bookedValue = BigDecimal.ZERO;
                for (var e : take.entrySet()) {
                    var row = lines.get(e.getKey() - 1);
                    BigDecimal booked = dec(row.get("booked_quantity"));
                    BigDecimal before = dec(row.get("collected_quantity"));
                    BigDecimal amount = dec(row.get("booked_amount"));
                    bookedValue = bookedValue
                            .add(share(amount, before.add(e.getValue()), booked))
                            .subtract(share(amount, before, booked));
                }
            }
        }
        return new Pickup(
                pickupId,
                str(order, "number"),
                cart,
                (String) order.get("advance_receipt_id"),
                advanceLeft(a, order),
                version,
                last,
                take,
                after,
                bookedValue.max(BigDecimal.ZERO));
    }

    private static BigDecimal remaining(Map<String, Object> line) {
        return dec(line.get("booked_quantity"))
                .subtract(dec(line.get("collected_quantity")))
                .subtract(dec(line.get("released_quantity")));
    }

    /** {@code amount × part / whole} to the cent; consecutive shares of one amount never drift. */
    private static BigDecimal share(BigDecimal amount, BigDecimal part, BigDecimal whole) {
        return amount.multiply(part).divide(whole, 2, RoundingMode.HALF_UP);
    }

    /**
     * Bookings made before V115 carry no line values. Their first partial collection shares the booked total over the
     * lines in proportion to today's line prices, and records it.
     */
    private List<Map<String, Object>> shareBookedTotal(
            Actor a,
            Map<String, Object> register,
            PosCommands.Cart saved,
            List<Map<String, Object>> lines,
            BigDecimal quoted,
            String pickupId) {
        var priced = pricing.price(a, register, Store.today(), saved);
        var shares = PosPricing.spread(
                quoted,
                priced.lines().stream().map(PosPricing.PricedLine::gross).toList());
        for (int i = 0; i < lines.size(); i++) {
            s.db().update(
                            "UPDATE pos_pickup_lines SET booked_amount=? WHERE tenant_id=? AND pickup_id=? AND line_no=?",
                            shares.get(i),
                            a.tenant(),
                            pickupId,
                            i + 1);
            lines.get(i).put("booked_amount", shares.get(i));
        }
        return lines;
    }

    /** Records the collection; the last one completes the booking and links its sale as before V115. */
    void collected(Actor a, Pickup pickup, String saleId, BigDecimal advanceApplied) {
        int seq = s.db().queryForObject(
                        "SELECT COALESCE(MAX(seq),0)+1 FROM pos_pickup_collections WHERE tenant_id=? AND pickup_id=?",
                        Integer.class,
                        a.tenant(),
                        pickup.id());
        s.db().update(
                        """
                INSERT INTO pos_pickup_collections(id,tenant_id,pickup_id,sale_id,seq,final,lines,booked_value,
                    advance_applied,created_by)
                VALUES(?,?,?,?,?,?,?::jsonb,?,?,?)
                """,
                        id(),
                        a.tenant(),
                        pickup.id(),
                        saleId,
                        seq,
                        pickup.finalCollection(),
                        s.encode(pickup.selection()),
                        pickup.bookedValue(),
                        advanceApplied,
                        a.id());
        for (var e : pickup.take().entrySet()) s.db().update("""
                    UPDATE pos_pickup_lines SET collected_quantity=collected_quantity+?
                    WHERE tenant_id=? AND pickup_id=? AND line_no=?
                    """, e.getValue(), a.tenant(), pickup.id(), e.getKey());
        if (pickup.finalCollection()) {
            s.db().update("""
                    UPDATE pos_pickup_orders SET status='COLLECTED',sale_id=?,closed_by=?,closed_at=now(),version=version+1
                    WHERE tenant_id=? AND id=?
                    """, saleId, a.id(), a.tenant(), pickup.id());
            s.audit(
                    a,
                    "POS_PICKUP_COLLECTED",
                    pickup.number(),
                    seq == 1 ? "Collected through the till" : "Final collection " + seq + " through the till",
                    "POS_SALE",
                    saleId);
        } else {
            s.db().update(
                            "UPDATE pos_pickup_orders SET version=version+1 WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            pickup.id());
            s.audit(
                    a,
                    "POS_PICKUP_PARTIALLY_COLLECTED",
                    pickup.number(),
                    "Collection " + seq + ": "
                            + String.join(
                                    ", ",
                                    pickup.take().entrySet().stream()
                                            .map(e -> "line " + e.getKey() + " × "
                                                    + PosCakeProduction.quantity(e.getValue())
                                                            .toPlainString())
                                            .toList()),
                    "POS_SALE",
                    saleId);
        }
    }

    /** The booking after a collection, for the sale response. */
    Map<String, Object> afterCollection(Actor a, Pickup pickup) {
        var state = pickupState(a, pickup.id());
        var out = new LinkedHashMap<String, Object>();
        out.put("id", pickup.id());
        out.put("number", pickup.number());
        out.put("version", state.get("version"));
        out.put("final", pickup.finalCollection());
        out.put("order_status", state.get("order_status"));
        out.put("fulfilment_status", state.get("fulfilment_status"));
        out.put("remaining", pickup.remaining());
        return out;
    }

    @Transactional
    public void expire(String tenant, String pickupId) {
        var system = new Actor("system", tenant, "", "System", Store.SYSTEM);
        s.lock(system);
        var expired = s.list("""
                UPDATE pos_pickup_orders
                SET status='EXPIRED',closed_at=clock_timestamp(),version=version+1
                WHERE tenant_id=? AND id=? AND status='OPEN' AND kind='RESERVATION' AND cod_delivery_id IS NULL AND
                """ + DEADLINE_REACHED + " RETURNING number", tenant, pickupId);
        if (expired.isEmpty()) return;
        release(system, pickupId);
        releaseLines(system, pickupId);
        s.audit(
                system,
                "POS_PICKUP_EXPIRED",
                str(expired.getFirst(), "number"),
                "Expired reservation stock released. Unapplied advance available as customer credit.",
                "POS_PICKUP",
                pickupId);
    }

    @Transactional
    public Map<String, Object> cancel(Actor a, String pickupId, PosCommands.CancelPickup c, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-pickup-cancel:" + pickupId, c, () -> {
            var session = access.openSession(a, c.sessionId());
            var order = order(a, str(session, "register_id"), pickupId, true);
            if (c.expectedVersion() != null)
                require(
                        c.expectedVersion() == ((Number) order.get("version")).intValue(),
                        "The pickup changed. Refresh the order and try again");
            BigDecimal credit = advanceLeft(a, order);
            if (PosAccess.cashier(a)) {
                overrides.consume(
                        a,
                        str(session, "register_id"),
                        c.sessionId(),
                        c.overrideId() == null ? List.of() : List.of(c.overrideId()),
                        List.of(new PosOverrideService.Requirement(
                                "CANCEL_PICKUP", pickupId, credit, "Cancel pickup " + order.get("number"))),
                        str(order, "number"));
            }
            release(a, pickupId);
            releaseLines(a, pickupId);
            s.db().update("""
                    UPDATE pos_pickup_orders SET status='CANCELLED',closed_by=?,closed_at=now(),cancellation_reason=?,version=version+1
                    WHERE tenant_id=? AND id=?
                    """, a.id(), c.reason().strip(), a.tenant(), pickupId);
            s.audit(a, "POS_PICKUP_CANCELLED", str(order, "number"), c.reason().strip(), "POS_PICKUP", pickupId);
            return Map.of("id", pickupId, "advance_available_as_credit", credit);
        });
    }
}
