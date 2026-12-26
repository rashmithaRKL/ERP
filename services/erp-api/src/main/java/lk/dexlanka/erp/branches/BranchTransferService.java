package lk.dexlanka.erp.branches;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.money;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.traceability.RecallHolds;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V132 branch transfers (MB-28c), by shop managers, planners and the warehouse: stock moves from one branch of the
 * company to another at its lot cost, never at a profit.
 *
 * <ul>
 *   <li><b>Dispatch</b>: per line, released lots of the sender's stock warehouse, first expiry first (none on a recall
 *       hold or past its expiry), out of the sender ({@code BRANCH_DISPATCH}) into new lots in the receiver's in-transit
 *       warehouse ({@code BRANCH_IN_TRANSIT}) with the same cost, made and expiry dates. Value-neutral: no journal.
 *   <li><b>Receive</b>: per line the good, short and damaged quantities (all of what was sent; a reason when anything
 *       did not arrive in good order). The good quantity moves into the receiver's stock ({@code BRANCH_RECEIPT});
 *       the rest leaves in transit ({@code BRANCH_SHORT}, {@code BRANCH_DAMAGED}) and is written off at cost in one
 *       journal: Dr TRANSFER_LOSS (carrying the receiving branch) / Cr the inventory accounts.
 * </ul>
 *
 * A transfer between branches of different companies is refused (a sale between the companies is the way for now).
 */
@Service
public class BranchTransferService {
    static final String[] ROLES = {"SALES", "PLANNER", "WAREHOUSE"};
    static final String LOSS_ACCOUNT = "TRANSFER_LOSS";

    private final Store s;
    private final BranchDirectory directory;
    private final BranchOrderService orders;

    BranchTransferService(Store s, BranchDirectory directory, BranchOrderService orders) {
        this.s = s;
        this.directory = directory;
        this.orders = orders;
    }

    @Transactional
    public Map<String, Object> create(Actor a, BranchCommands.Transfer c, String key) {
        a.allow(ROLES);
        return s.once(a, key, "branch-transfer", c, () -> {
            String from = c.fromBranchId();
            String to = c.toBranchId();
            String orderId = blank(c.branchOrderId()) ? null : c.branchOrderId();
            Map<String, BigDecimal> lines = new LinkedHashMap<>();
            Map<String, Object> order = null;
            if (orderId != null) {
                order = orders.locked(a, orderId);
                require(str(order, "status").equals("SUBMITTED"), "Only submitted branch orders can be filled");
                require(
                        s.list(
                                        "SELECT 1 FROM branch_transfers t WHERE t.tenant_id=? AND in_company(t.company_id) AND t.branch_order_id=? AND t.status<>'CANCELLED'",
                                        a.tenant(),
                                        orderId)
                                .isEmpty(),
                        order.get("number") + " already has a transfer");
                require(
                        blank(from) || from.equals(order.get("supplier_branch_id")),
                        "The order's central bakery sends it");
                require(blank(to) || to.equals(order.get("branch_id")), "The order's branch receives it");
                from = str(order, "supplier_branch_id");
                to = str(order, "branch_id");
                lines.putAll(orders.quantities(a, orderId));
            }
            require(!blank(from) && !blank(to), "Choose the branch that sends and the branch that receives");
            require(!from.equals(to), "A branch cannot send stock to itself");
            if (c.lines() != null && !c.lines().isEmpty()) {
                lines.clear();
                for (var l : c.lines()) {
                    require(!lines.containsKey(l.itemId()), "Each product can appear only once");
                    lines.put(l.itemId(), l.quantity());
                }
            }
            require(!lines.isEmpty(), "Add at least one product");
            var sender = active(a, from);
            var receiver = active(a, to);
            require(
                    str(sender, "company_id").equals(str(receiver, "company_id")),
                    "Transfers between companies are not supported yet; sell between the companies instead");
            String id = id();
            String number = number(a);
            s.db().update(
                            "INSERT INTO branch_transfers(id,tenant_id,number,from_branch_id,to_branch_id,branch_order_id,notes,created_by) VALUES(?,?,?,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            number,
                            from,
                            to,
                            orderId,
                            blank(c.notes()) ? null : c.notes().strip(),
                            a.id());
            int no = 0;
            for (var e : lines.entrySet()) {
                var item = s.one(
                        "SELECT id,sku,uom,active,serial_tracked,item_type_is_stocked(type) AS stocked FROM items WHERE tenant_id=? AND id=?",
                        a.tenant(),
                        e.getKey());
                require(Boolean.TRUE.equals(item.get("stocked")), item.get("sku") + " is not a stocked product");
                require(
                        !Boolean.TRUE.equals(item.get("serial_tracked")),
                        item.get("sku") + " is serial-tracked; move it with a warehouse transfer");
                s.quantity(str(item, "uom"), e.getValue());
                s.db().update(
                                "INSERT INTO branch_transfer_lines(id,tenant_id,transfer_id,line_no,item_id,quantity) VALUES(?,?,?,?,?,?)",
                                id(),
                                a.tenant(),
                                id,
                                ++no,
                                e.getKey(),
                                e.getValue());
            }
            s.audit(
                    a,
                    "BRANCH_TRANSFER_CREATED",
                    number,
                    sender.get("name") + " → " + receiver.get("name") + " · " + no
                            + (no == 1 ? " product" : " products")
                            + (order == null ? "" : " · for " + order.get("number")),
                    "BRANCH_TRANSFER",
                    id);
            return Map.of("id", id, "number", number, "status", "DRAFT");
        });
    }

    @Transactional
    public Map<String, Object> dispatch(Actor a, String id, String key) {
        a.allow(ROLES);
        return s.once(a, key, "branch-transfer-dispatch:" + id, Map.of(), () -> {
            s.openPeriod(a);
            var t = locked(a, id);
            require(str(t, "status").equals("DRAFT"), "Only draft transfers can be dispatched");
            var sender = active(a, str(t, "from_branch_id"));
            var receiver = active(a, str(t, "to_branch_id"));
            String source = directory.stockWarehouse(a.tenant(), sender);
            String destination = directory.stockWarehouse(a.tenant(), receiver);
            require(source != null, sender.get("name") + " has no stock warehouse");
            require(destination != null, receiver.get("name") + " has no stock warehouse");
            String transit = transit(a, receiver);
            String number = str(t, "number");
            BigDecimal total = BigDecimal.ZERO;
            var sent = new ArrayList<String>();
            for (var line : s.list("""
                    SELECT l.*,i.sku,i.uom FROM branch_transfer_lines l JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                    WHERE l.tenant_id=? AND in_company(l.company_id) AND l.transfer_id=? ORDER BY l.line_no""", a.tenant(), id)) {
                BigDecimal wanted = dec(line.get("quantity"));
                BigDecimal left = wanted;
                BigDecimal value = BigDecimal.ZERO;
                var lots = s.list(
                        """
                        SELECT l.id,l.number,l.status,l.unit_cost,l.created_at,l.expiry_date,b.quantity-b.reserved AS available
                        FROM lots l JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=? AND l.warehouse_id=? AND l.status='RELEASED'
                          AND b.quantity-b.reserved>0 AND (l.expiry_date IS NULL OR l.expiry_date>=?) AND """ + " " + RecallHolds.free("l") + " " + """
                         ORDER BY l.expiry_date NULLS LAST,l.created_at,l.id FOR UPDATE OF b""",
                        a.tenant(),
                        line.get("item_id"),
                        source,
                        Store.today());
                BigDecimal available =
                        lots.stream().map(r -> dec(r.get("available"))).reduce(BigDecimal.ZERO, BigDecimal::add);
                require(
                        available.compareTo(wanted) >= 0,
                        line.get("sku") + ": " + plain(available) + " " + line.get("uom") + " in stock at "
                                + sender.get("name") + ", " + plain(wanted) + " to send");
                for (var lot : lots) {
                    if (left.signum() <= 0) break;
                    BigDecimal q = dec(lot.get("available")).min(left);
                    BigDecimal v = s.ledger(a, str(lot, "id"), q.negate(), number, "BRANCH_DISPATCH")
                            .abs();
                    String moved = id();
                    s.db().update(
                                    """
                                    INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,
                                                     unit_cost,created_at,expiry_date)
                                    VALUES(?,?,?,?,?,?,'BRANCH_TRANSFER',?,?,?,?)""",
                                    moved,
                                    a.tenant(),
                                    lotNumber(a, str(lot, "number")),
                                    line.get("item_id"),
                                    transit,
                                    lot.get("status"),
                                    id,
                                    lot.get("unit_cost"),
                                    lot.get("created_at"),
                                    lot.get("expiry_date"));
                    s.ledger(a, moved, q, number, "BRANCH_IN_TRANSIT", v);
                    s.db().update(
                                    "INSERT INTO branch_transfer_lots(id,tenant_id,line_id,source_lot_id,transit_lot_id,quantity,value) VALUES(?,?,?,?,?,?,?)",
                                    id(),
                                    a.tenant(),
                                    line.get("id"),
                                    lot.get("id"),
                                    moved,
                                    q,
                                    v);
                    left = left.subtract(q);
                    value = value.add(v);
                }
                s.db().update(
                                "UPDATE branch_transfer_lines SET dispatched_quantity=?,dispatched_value=? WHERE tenant_id=? AND id=?",
                                wanted,
                                value,
                                a.tenant(),
                                line.get("id"));
                total = total.add(value);
                sent.add(plain(wanted) + " " + line.get("uom") + " " + line.get("sku"));
            }
            s.db().update("""
                            UPDATE branch_transfers SET status='DISPATCHED',from_warehouse_id=?,transit_warehouse_id=?,to_warehouse_id=?,
                                   dispatched_value=?,dispatched_by=?,dispatched_at=now()
                            WHERE tenant_id=? AND id=?""", source, transit, destination, total, a.id(), a.tenant(), id);
            if (t.get("branch_order_id") != null)
                s.db().update(
                                "UPDATE branch_orders SET status='DISPATCHED',updated_at=now() WHERE tenant_id=? AND id=?",
                                a.tenant(),
                                t.get("branch_order_id"));
            s.audit(
                    a,
                    "BRANCH_TRANSFER_DISPATCHED",
                    number,
                    sender.get("name") + " → " + receiver.get("name") + " (in transit) · " + String.join(", ", sent),
                    "BRANCH_TRANSFER",
                    id);
            return Map.of("id", id, "number", number, "status", "DISPATCHED");
        });
    }

    @Transactional
    public Map<String, Object> receive(Actor a, String id, BranchCommands.Receive c, String key) {
        a.allow(ROLES);
        return s.once(a, key, "branch-transfer-receive:" + id, c, () -> {
            s.openPeriod(a);
            var t = locked(a, id);
            require(str(t, "status").equals("DISPATCHED"), "Only dispatched transfers can be received");
            var receiver = directory.byId(a.tenant(), str(t, "to_branch_id"));
            String destination = str(t, "to_warehouse_id");
            String number = str(t, "number");
            var receipts = new HashMap<String, BranchCommands.Receipt>();
            for (var r : c.lines()) require(receipts.put(r.lineId(), r) == null, "Each line can be received once");
            var lines = s.list("""
                    SELECT l.*,i.sku,i.uom,i.type FROM branch_transfer_lines l JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                    WHERE l.tenant_id=? AND in_company(l.company_id) AND l.transfer_id=? ORDER BY l.line_no""", a.tenant(), id);
            var known = new HashSet<String>();
            for (var l : lines) known.add(str(l, "id"));
            require(known.containsAll(receipts.keySet()), "A received line is not on this transfer");
            BigDecimal receivedValue = BigDecimal.ZERO;
            BigDecimal lossValue = BigDecimal.ZERO;
            var credits = new TreeMap<String, BigDecimal>();
            var notes = new ArrayList<String>();
            for (var line : lines) {
                BigDecimal sent = dec(line.get("dispatched_quantity"));
                var r = receipts.get(str(line, "id"));
                BigDecimal good = r == null ? sent : r.received();
                BigDecimal shortQty = r == null || r.shortQuantity() == null ? BigDecimal.ZERO : r.shortQuantity();
                BigDecimal damaged = r == null || r.damaged() == null ? BigDecimal.ZERO : r.damaged();
                String where = line.get("sku") + ": ";
                s.quantity(str(line, "uom"), good);
                s.quantity(str(line, "uom"), shortQty);
                s.quantity(str(line, "uom"), damaged);
                require(
                        good.add(shortQty).add(damaged).compareTo(sent) == 0,
                        where + "received, short and damaged must add up to the " + plain(sent) + " " + line.get("uom")
                                + " sent");
                String reason = r == null || r.reason() == null || r.reason().isBlank()
                        ? null
                        : r.reason().strip();
                boolean loss = shortQty.signum() > 0 || damaged.signum() > 0;
                require(!loss || reason != null, where + "say why some did not arrive in good order");
                BigDecimal goodLeft = good;
                BigDecimal shortLeft = shortQty;
                BigDecimal lineLoss = BigDecimal.ZERO;
                for (var lot : s.list("""
                        SELECT x.*,l.number,l.status,l.unit_cost,l.created_at,l.expiry_date FROM branch_transfer_lots x
                        JOIN lots l ON l.tenant_id=x.tenant_id AND in_company(l.company_id) AND l.id=x.transit_lot_id
                        WHERE x.tenant_id=? AND in_company(x.company_id) AND x.line_id=? ORDER BY l.expiry_date NULLS LAST,l.created_at,x.id""", a.tenant(), line.get("id"))) {
                    BigDecimal inLot = dec(lot.get("quantity"));
                    BigDecimal in = goodLeft.min(inLot);
                    String transitLot = str(lot, "transit_lot_id");
                    String received = null;
                    if (in.signum() > 0) {
                        BigDecimal v = s.ledger(a, transitLot, in.negate(), number, "BRANCH_TRANSIT_OUT")
                                .abs();
                        received = id();
                        s.db().update(
                                        """
                                        INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,
                                                         unit_cost,created_at,expiry_date)
                                        VALUES(?,?,?,?,?,?,'BRANCH_TRANSFER',?,?,?,?)""",
                                        received,
                                        a.tenant(),
                                        lotNumber(a, str(lot, "number")),
                                        line.get("item_id"),
                                        destination,
                                        lot.get("status"),
                                        id,
                                        lot.get("unit_cost"),
                                        lot.get("created_at"),
                                        lot.get("expiry_date"));
                        s.ledger(a, received, in, number, "BRANCH_RECEIPT", v);
                        receivedValue = receivedValue.add(v);
                        goodLeft = goodLeft.subtract(in);
                    }
                    BigDecimal rest = inLot.subtract(in);
                    if (rest.signum() > 0) {
                        BigDecimal asShort = shortLeft.min(rest);
                        BigDecimal asDamaged = rest.subtract(asShort);
                        if (asShort.signum() > 0)
                            lineLoss = lineLoss.add(s.ledger(a, transitLot, asShort.negate(), number, "BRANCH_SHORT")
                                    .abs());
                        if (asDamaged.signum() > 0)
                            lineLoss =
                                    lineLoss.add(s.ledger(a, transitLot, asDamaged.negate(), number, "BRANCH_DAMAGED")
                                            .abs());
                        shortLeft = shortLeft.subtract(asShort);
                    }
                    s.db().update(
                                    "UPDATE branch_transfer_lots SET destination_lot_id=?,received_quantity=? WHERE tenant_id=? AND id=?",
                                    received,
                                    in,
                                    a.tenant(),
                                    lot.get("id"));
                }
                s.db().update("""
                                UPDATE branch_transfer_lines SET received_quantity=?,short_quantity=?,damaged_quantity=?,reason=?,loss_value=?
                                WHERE tenant_id=? AND id=?""", good, shortQty, damaged, reason, lineLoss, a.tenant(), line.get("id"));
                if (lineLoss.signum() > 0) {
                    credits.merge(inventoryAccount(line.get("type")), lineLoss, BigDecimal::add);
                    lossValue = lossValue.add(lineLoss);
                }
                if (loss)
                    notes.add(line.get("sku") + (shortQty.signum() > 0 ? " " + plain(shortQty) + " short" : "")
                            + (damaged.signum() > 0 ? " " + plain(damaged) + " damaged" : "") + " (" + reason + ")");
            }
            if (money(lossValue).signum() > 0) {
                var journal = new ArrayList<Store.JournalLine>();
                journal.add(new Store.JournalLine(
                        LOSS_ACCOUNT,
                        money(lossValue),
                        BigDecimal.ZERO,
                        "Short and damaged on " + number,
                        str(t, "to_branch_id"),
                        null,
                        null));
                credits.forEach((account, v) -> journal.add(new Store.JournalLine(
                        account,
                        BigDecimal.ZERO,
                        money(v),
                        "Branch transfer " + number,
                        str(t, "to_branch_id"),
                        null,
                        null)));
                s.journal(a, number, "Branch transfer losses", Store.today(), Store.SYSTEM, null, journal);
            }
            s.db().update(
                            """
                            UPDATE branch_transfers SET status='RECEIVED',received_value=?,loss_value=?,receive_notes=?,received_by=?,received_at=now()
                            WHERE tenant_id=? AND id=?""",
                            receivedValue,
                            lossValue,
                            blank(c.notes()) ? null : c.notes().strip(),
                            a.id(),
                            a.tenant(),
                            id);
            if (t.get("branch_order_id") != null)
                s.db().update(
                                "UPDATE branch_orders SET status='RECEIVED',updated_at=now() WHERE tenant_id=? AND id=?",
                                a.tenant(),
                                t.get("branch_order_id"));
            s.audit(
                    a,
                    "BRANCH_TRANSFER_RECEIVED",
                    number,
                    "At " + (receiver == null ? "the branch" : receiver.get("name"))
                            + (notes.isEmpty()
                                    ? " in full"
                                    : " · " + String.join("; ", notes) + " · written off Rs "
                                            + lossValue
                                                    .setScale(2, RoundingMode.HALF_UP)
                                                    .toPlainString()),
                    "BRANCH_TRANSFER",
                    id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("status", "RECEIVED");
            out.put("loss_value", lossValue.setScale(2, RoundingMode.HALF_UP));
            return out;
        });
    }

    @Transactional
    public Map<String, Object> cancel(Actor a, String id, BranchCommands.Cancel c, String key) {
        a.allow(ROLES);
        return s.once(a, key, "branch-transfer-cancel:" + id, c, () -> {
            var t = locked(a, id);
            require(str(t, "status").equals("DRAFT"), "Only draft transfers can be cancelled");
            s.db().update(
                            "UPDATE branch_transfers SET status='CANCELLED',cancelled_by=?,cancelled_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(a, "BRANCH_TRANSFER_CANCELLED", str(t, "number"), c.reason().strip(), "BRANCH_TRANSFER", id);
            return Map.of("id", id, "number", t.get("number"), "status", "CANCELLED");
        });
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> locked(Actor a, String id) {
        return s.one(
                "SELECT * FROM branch_transfers t WHERE t.tenant_id=? AND in_company(t.company_id) AND t.id=? FOR UPDATE",
                a.tenant(),
                id);
    }

    private Map<String, Object> active(Actor a, String id) {
        var b = directory.byId(a.tenant(), id);
        require(b != null, "Branch not found");
        require(Boolean.TRUE.equals(b.get("active")), b.get("name") + " is inactive");
        return b;
    }

    /** The receiver's in-transit warehouse, made at its site on the first transfer. */
    private String transit(Actor a, Map<String, Object> branch) {
        if (branch.get("transit_warehouse_id") != null) return str(branch, "transit_warehouse_id");
        String id = id();
        s.db().update(
                        "INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES(?,?,?,?,'OTHER')",
                        id,
                        a.tenant(),
                        branch.get("site_id"),
                        left(branch.get("name") + " in transit", 120));
        s.db().update(
                        "UPDATE branches SET transit_warehouse_id=?,updated_at=now() WHERE tenant_id=? AND id=?",
                        id,
                        a.tenant(),
                        branch.get("id"));
        branch.put("transit_warehouse_id", id);
        return id;
    }

    private String lotNumber(Actor a, String base) {
        for (int attempt = 0; attempt < 20; attempt++) {
            String candidate =
                    base + "-B" + UUID.randomUUID().toString().substring(0, 4).toUpperCase(Locale.ROOT);
            // Lot numbers are unique in the workspace (the database's constraint), across its companies.
            if (s.list("SELECT 1 FROM lots WHERE tenant_id=? AND number=?", a.tenant(), candidate)
                    .isEmpty()) return candidate;
        }
        throw new IllegalStateException("Could not allocate a unique lot number");
    }

    private String number(Actor a) {
        for (int attempt = 0; attempt < 20; attempt++) {
            String candidate = s.number(a, "BT");
            if (s.list("SELECT 1 FROM branch_transfers WHERE tenant_id=? AND number=?", a.tenant(), candidate)
                    .isEmpty()) return candidate;
        }
        throw new IllegalStateException("Could not allocate a unique transfer number");
    }

    static String inventoryAccount(Object itemType) {
        return "FINISHED_GOOD".equals(itemType) ? "FG_INVENTORY" : "RAW_INVENTORY";
    }

    static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    private static String left(String v, int n) {
        return v.length() <= n ? v : v.substring(0, n);
    }

    static List<String> reasons() {
        return List.of(
                "BRANCH_DISPATCH",
                "BRANCH_IN_TRANSIT",
                "BRANCH_TRANSIT_OUT",
                "BRANCH_RECEIPT",
                "BRANCH_SHORT",
                "BRANCH_DAMAGED");
    }
}
