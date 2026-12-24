package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.catalog.KitService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.traceability.RecallHolds;
import org.springframework.stereotype.Component;

/**
 * Stock and journal postings of POS documents (V84). Every document posts one balanced SYSTEM entry dated its
 * session's business date ({@link Store#journal} refuses a closed period) and owns its stock-ledger rows (reference =
 * the receipt or return number).
 */
@Component
class PosLedger {
    static final String POS_CASH = "POS_CASH";
    static final String AR = "ACCOUNTS_RECEIVABLE";
    static final String ADVANCES = "CUSTOMER_ADVANCES";
    static final String COGS = "COST_OF_GOODS_SOLD";
    static final String OVER_SHORT = "CASH_OVER_SHORT";
    static final String RETURNS = "SALES_RETURNS";

    /** One issued lot: base quantity and its ledger value (positive). */
    record Issue(String lotId, String lotNumber, BigDecimal quantity, BigDecimal cost) {}

    private final Store s;
    private final KitService kits;

    PosLedger(Store s, KitService kits) {
        this.s = s;
        this.kits = kits;
    }

    static String inventoryAccount(Object itemType) {
        return "FINISHED_GOOD".equals(itemType) ? "FG_INVENTORY" : "RAW_INVENTORY";
    }

    static Map<String, BigDecimal> postings() {
        return new LinkedHashMap<>();
    }

    /** Adds a signed amount (debit positive, credit negative). */
    static void add(Map<String, BigDecimal> signed, String account, BigDecimal amount) {
        if (amount.signum() != 0) signed.merge(account, amount, BigDecimal::add);
    }

    /** Posts one balanced entry from signed amounts per account; null when nothing is left after netting. */
    String post(Actor a, String reference, String description, LocalDate date, Map<String, BigDecimal> signed) {
        var lines = new ArrayList<Store.JournalLine>();
        for (var e : signed.entrySet()) {
            BigDecimal v = Store.money(e.getValue());
            if (v.signum() > 0) lines.add(new Store.JournalLine(e.getKey(), v, BigDecimal.ZERO, null));
            else if (v.signum() < 0) lines.add(new Store.JournalLine(e.getKey(), BigDecimal.ZERO, v.negate(), null));
        }
        if (lines.isEmpty()) return null;
        return s.journal(a, reference, description, date, Store.SYSTEM, null, lines);
    }

    /**
     * Issues {@code quantity} base units of the item from the register's warehouse: RELEASED lots not on a recall hold
     * and not expired on {@code date}, first expiring first (FEFO; lots without expiry last), then oldest first
     * (FIFO). The stock balances are locked in that order ({@code FOR UPDATE OF b}); reserved stock is not sold. 409
     * when the free stock is short.
     */
    List<Issue> issue(
            Actor a,
            String itemId,
            String sku,
            String warehouseId,
            BigDecimal quantity,
            LocalDate date,
            String reference) {
        var lots = sellableLots(a, itemId, warehouseId, date);
        BigDecimal free = BigDecimal.ZERO;
        for (var l : lots) free = free.add(dec(l.get("available")));
        require(
                free.compareTo(quantity) >= 0,
                "Not enough stock of SKU " + sku + " at this register: "
                        + free.stripTrailingZeros().toPlainString() + " free, "
                        + quantity.stripTrailingZeros().toPlainString() + " needed");
        var out = new ArrayList<Issue>();
        BigDecimal left = quantity;
        for (var l : lots) {
            if (left.signum() <= 0) break;
            BigDecimal take = left.min(dec(l.get("available")));
            BigDecimal value = s.ledger(a, str(l, "id"), take.negate(), reference, "POS_SALE");
            out.add(new Issue(str(l, "id"), str(l, "number"), take, value.negate()));
            left = left.subtract(take);
        }
        return out;
    }

    /**
     * V123: issues as much of {@code quantity} as is free here, in the order of {@link #issue}, and returns what it
     * issued. An offline sale's goods have already left the shop, so the import records the rest as stock still due
     * (flagged for the manager) instead of refusing the sale; {@code reason} is the stock-ledger reason.
     */
    List<Issue> issueAvailable(
            Actor a,
            String itemId,
            String warehouseId,
            BigDecimal quantity,
            LocalDate date,
            String reference,
            String reason) {
        var out = new ArrayList<Issue>();
        BigDecimal left = quantity;
        for (var l : sellableLots(a, itemId, warehouseId, date)) {
            if (left.signum() <= 0) break;
            BigDecimal take = left.min(dec(l.get("available")));
            BigDecimal value = s.ledger(a, str(l, "id"), take.negate(), reference, reason);
            out.add(new Issue(str(l, "id"), str(l, "number"), take, value.negate()));
            left = left.subtract(take);
        }
        return out;
    }

    /**
     * V112 (MB-6b): issues exactly {@code wanted} (lot id → base units) for a serial-tracked line, whose scanned units
     * name their lots. Each lot must be sellable here as in {@link #issue} (released, not expired, not on a recall hold)
     * with enough free stock; the balances are locked in the same order.
     */
    List<Issue> issueFrom(
            Actor a,
            String itemId,
            String sku,
            String warehouseId,
            Map<String, BigDecimal> wanted,
            LocalDate date,
            String reference) {
        var left = new LinkedHashMap<>(wanted);
        var out = new ArrayList<Issue>();
        for (var l : sellableLots(a, itemId, warehouseId, date)) {
            BigDecimal take = left.remove(str(l, "id"));
            if (take == null) continue;
            require(
                    dec(l.get("available")).compareTo(take) >= 0,
                    "Not enough free stock of SKU " + sku + " in lot " + l.get("number") + " for its serial numbers: "
                            + dec(l.get("available")).stripTrailingZeros().toPlainString() + " free, "
                            + take.stripTrailingZeros().toPlainString() + " needed");
            BigDecimal value = s.ledger(a, str(l, "id"), take.negate(), reference, "POS_SALE");
            out.add(new Issue(str(l, "id"), str(l, "number"), take, value.negate()));
        }
        for (var lot : left.keySet())
            require(
                    false,
                    "SKU " + sku + ": lot "
                            + s.one(
                                            "SELECT number FROM lots WHERE tenant_id=? AND in_company(lots.company_id) AND id=?",
                                            a.tenant(),
                                            lot)
                                    .get("number")
                            + " of its serial numbers is on a recall hold or has no free stock at this register");
        return out;
    }

    /**
     * V104: base units of one stocked item that a receipt line issues (or a pickup reserves). {@code label} names it in
     * messages: the SKU, and for a kit component also the kit.
     */
    record Demand(int lineNo, String itemId, String itemType, String label, BigDecimal quantity) {}

    /**
     * What the item lines of a cart take from stock, in (item, line) order: a stocked item its own base quantity, a kit
     * each component's quantity per kit times the kit's base quantity; services, non-stock and digital items, made-to-
     * order items and charges take nothing (V104). 409 for a kit without components.
     */
    List<Demand> demands(Actor a, List<PosPricing.PricedLine> lines) {
        var out = new ArrayList<Demand>();
        for (var l : lines) {
            if (!l.kind().equals("ITEM")) continue;
            if (ItemTypes.stocked(l.itemType()))
                out.add(new Demand(l.lineNo(), l.itemId(), l.itemType(), l.sku(), l.baseQuantity()));
            else if (ItemTypes.kit(l.itemType())) {
                var parts = kits.components(a, l.itemId());
                require(!parts.isEmpty(), "Kit " + l.sku() + " has no components; set them up in Products first");
                for (var p : parts)
                    out.add(new Demand(
                            l.lineNo(),
                            str(p, "component_item_id"),
                            str(p, "type"),
                            p.get("sku") + " (kit " + l.sku() + ")",
                            dec(p.get("quantity")).multiply(l.baseQuantity())));
            }
        }
        out.sort(Comparator.comparing(Demand::itemId).thenComparingInt(Demand::lineNo));
        return out;
    }

    /** Locks sellable balances in the same order for both issues and pickup holds. */
    List<Map<String, Object>> sellableLots(Actor a, String itemId, String warehouseId, LocalDate date) {
        return s.list(
                "SELECT l.id,l.number,b.quantity-b.reserved AS available FROM lots l JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND in_company(l.company_id) AND b.lot_id=l.id"
                        + " WHERE l.tenant_id=? AND l.item_id=? AND l.warehouse_id=? AND l.status='RELEASED'"
                        + " AND (l.expiry_date IS NULL OR l.expiry_date>=?) AND b.quantity-b.reserved>0 AND "
                        + RecallHolds.free("l")
                        + " ORDER BY l.expiry_date NULLS LAST,l.created_at,l.id FOR UPDATE OF b",
                a.tenant(),
                itemId,
                warehouseId,
                date);
    }

    /** Puts returned stock back into the lot it was issued from, at the issue cost of the returned share. */
    void restockOriginal(Actor a, String lotId, BigDecimal quantity, BigDecimal cost, String reference) {
        s.ledger(a, lotId, quantity, reference, "POS_RETURN", Store.money(cost));
    }

    /**
     * Receives returned stock into a new QUARANTINE lot in the register's warehouse (damaged goods, or a return without
     * a receipt) with a RETURN inspection; quality releases or rejects it. Returns the lot id.
     */
    String restockQuarantine(
            Actor a, String itemId, String warehouseId, BigDecimal quantity, BigDecimal cost, String reference) {
        String lot = id();
        BigDecimal unitCost = quantity.signum() == 0 ? BigDecimal.ZERO : cost.divide(quantity, 6, RoundingMode.HALF_UP);
        s.db().update(
                        "INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost) VALUES(?,?,?,?,?,'QUARANTINE','POS_RETURN',?,?)",
                        lot,
                        a.tenant(),
                        s.number(a, "LOT"),
                        itemId,
                        warehouseId,
                        reference,
                        unitCost);
        s.ledger(a, lot, quantity, reference, "POS_RETURN", Store.money(cost));
        s.db().update(
                        "INSERT INTO inspections(id,tenant_id,lot_id,type) VALUES(?,?,?,'RETURN')",
                        id(),
                        a.tenant(),
                        lot);
        return lot;
    }

    /**
     * The cash in the session's drawer now: opening float + cash taken (after change) + cash in − cash out − cash
     * refunds. V123: an offline sale posted after its shift was counted is left out (its cash settled the over).
     */
    BigDecimal drawer(Actor a, String sessionId) {
        return dec(s.db().queryForObject(
                        DRAWER_SQL,
                        BigDecimal.class,
                        sessionId,
                        sessionId,
                        sessionId,
                        sessionId,
                        a.tenant(),
                        sessionId));
    }

    static final String DRAWER_SQL = """
            SELECT x.opening_float
                 + COALESCE((SELECT SUM(t.amount) FROM pos_sale_tenders t JOIN pos_sales p ON p.tenant_id=t.tenant_id AND p.id=t.sale_id
                             WHERE p.tenant_id=x.tenant_id AND p.session_id=? AND t.type='CASH' AND NOT p.settled_after_close),0)
                 + COALESCE((SELECT SUM(m.amount) FROM pos_cash_movements m WHERE m.tenant_id=x.tenant_id AND m.session_id=? AND m.kind='IN'),0)
                 - COALESCE((SELECT SUM(m.amount) FROM pos_cash_movements m WHERE m.tenant_id=x.tenant_id AND m.session_id=? AND m.kind='OUT'),0)
                 - COALESCE((SELECT SUM(f.amount) FROM pos_refunds f JOIN pos_returns r ON r.tenant_id=f.tenant_id AND r.id=f.return_id
                             WHERE r.tenant_id=x.tenant_id AND r.session_id=? AND f.type='CASH'),0)
            FROM pos_sessions x WHERE x.tenant_id=? AND x.id=?""";
}
