package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;

/**
 * V131: the cake order an online cake request becomes once its deposit is confirmed (the customer portal, {@code
 * cakeportal}). A normal CAKE pickup order on the portal's register, as the till books one: the agreed price as one line
 * of the open-price charge {@value #CHARGE} (re-priced at collection like every saved cart), the deposit's receipt as
 * its advance, the design in its cake details and the request number as the customer's reference. Its {@code
 * POS_PICKUP_BOOKED} event sends the customer's "cake order confirmed" message (V124).
 *
 * <p>Called inside the caller's transaction with the tenant lock held.
 */
@Service
public class OnlineCakeOrders {
    /** The price-book charge an online cake is sold under (open price, all registers, no tax code). */
    public static final String CHARGE = "ONLINE_CAKE";

    static final BigDecimal MIN = new BigDecimal("1.00");
    static final BigDecimal MAX = new BigDecimal("10000000.00");

    private final Store s;
    private final PosPricing pricing;

    OnlineCakeOrders(Store s, PosPricing pricing) {
        this.s = s;
        this.pricing = pricing;
    }

    /** The cake order to book: who, when, for how much, the deposit receipt and what to make. */
    public record Booking(
            String registerId,
            String customerId,
            LocalDateTime pickupAt,
            BigDecimal price,
            BigDecimal deposit,
            String receiptId,
            String reference,
            String instructions,
            String size,
            String flavour,
            String design) {}

    /** The open-price charge online cakes are booked under; created once, when the owner first sets up the portal. */
    public void ensureCharge(Actor a) {
        if (!s.list(
                        "SELECT 1 FROM pos_price_entries WHERE tenant_id=? AND kind='CHARGE' AND charge_code=? AND active",
                        a.tenant(),
                        CHARGE)
                .isEmpty()) return;
        String entry = id();
        s.db().update("""
                        INSERT INTO pos_price_entries(id,tenant_id,kind,item_id,unit,charge_code,name,register_id,price,open_price,
                            min_price,max_price,tax_code_id,income_account,effective_from,effective_to,created_by,updated_by)
                        VALUES(?,?,'CHARGE',NULL,NULL,?,'Online cake order',NULL,?,true,?,?,NULL,?,DATE '2020-01-01',NULL,?,?)""", entry, a.tenant(), CHARGE, MIN, MIN, MAX, PosPricing.REVENUE, a.id(), a.id());
        s.audit(a, "POS_PRICE_SAVED", CHARGE, "Open price for online cake orders (V131)", "POS_PRICE", entry);
    }

    /**
     * Why the cake order cannot be booked on this register today (no open price, a price the charge does not allow, a
     * register that is inactive), or null. Never throws: a deposit's notification must not fail on it.
     */
    public String problem(Actor a, String registerId, BigDecimal price) {
        var register = s.list("SELECT active FROM pos_registers WHERE tenant_id=? AND id=?", a.tenant(), registerId);
        if (register.isEmpty() || !Boolean.TRUE.equals(register.getFirst().get("active")))
            return "The online order register is inactive";
        var entry = pricing.entry(a, registerId, null, null, CHARGE, Store.today());
        if (entry == null || !Boolean.TRUE.equals(entry.get("open_price")))
            return "The price book has no open price " + CHARGE + " for this register";
        if (price.compareTo(dec(entry.get("min_price"))) < 0 || price.compareTo(dec(entry.get("max_price"))) > 0)
            return "The price is outside the open price range of " + CHARGE;
        if (entry.get("tax_code_id") != null) return "The charge " + CHARGE + " must have no tax code";
        return null;
    }

    /** Books the cake order; returns its id and number. Check {@link #problem} first. */
    public Map<String, Object> book(Actor a, Booking b) {
        var register = s.one(
                "SELECT r.*,w.name AS warehouse_name FROM pos_registers r JOIN warehouses w ON w.tenant_id=r.tenant_id AND w.id=r.warehouse_id WHERE r.tenant_id=? AND r.id=?",
                a.tenant(),
                b.registerId());
        var cart = new PosCommands.Cart(
                b.customerId(),
                List.of(new PosCommands.Line(null, CHARGE, null, BigDecimal.ONE, b.price(), null, null)),
                null,
                null,
                null);
        LocalDate today = Store.today();
        var priced = pricing.price(a, register, today, cart);
        Store.require(
                priced.total().compareTo(b.price()) == 0 && priced.overrides().isEmpty(),
                "The online cake price does not book as Rs. " + b.price().toPlainString() + " on this register");
        String pickupId = id();
        String number = s.number(a, "PKU");
        var details = new LinkedHashMap<String, Object>();
        details.put("event", "Online order " + b.reference());
        details.put("design", b.design());
        details.put("flavour", b.flavour());
        details.put("size", b.size());
        details.put("allergens", null);
        s.db().update(
                        """
                        INSERT INTO pos_pickup_orders(id,tenant_id,number,register_id,warehouse_id,customer_id,kind,
                            pickup_at,instructions,cart,quoted_total,advance_amount,advance_receipt_id,created_by,
                            customer_reference,cake_details)
                        VALUES(?,?,?,?,?,?,'CAKE',?,?,?::jsonb,?,?,?,?,?,?::jsonb)
                        """,
                        pickupId,
                        a.tenant(),
                        number,
                        b.registerId(),
                        str(register, "warehouse_id"),
                        b.customerId(),
                        b.pickupAt(),
                        b.instructions(),
                        s.encode(cart),
                        priced.total(),
                        b.deposit(),
                        b.receiptId(),
                        a.id(),
                        b.reference(),
                        s.encode(details));
        var line = priced.lines().getFirst();
        s.db().update("""
                        INSERT INTO pos_pickup_lines(tenant_id,pickup_id,line_no,kind,item_id,charge_code,unit,
                            booked_quantity,booked_amount)
                        VALUES(?,?,?,'CHARGE',NULL,?,?,?,?)
                        """, a.tenant(), pickupId, line.lineNo(), CHARGE, line.unit(), line.quantity(), priced.total());
        s.audit(a, "POS_PICKUP_BOOKED", number, "CAKE", "POS_PICKUP", pickupId);
        return Map.of("id", pickupId, "number", number);
    }
}
