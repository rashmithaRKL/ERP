package lk.dexlanka.erp.branches;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V132 daily branch orders: a shop asks its central bakery for a day's quantities (shop managers and planners). A
 * submitted order counts on the central's bake plan for that day; it is filled by one branch transfer (dispatched, then
 * received). One open order per branch and day; drafts and submitted orders can be edited or cancelled until the
 * transfer is dispatched.
 */
@Service
public class BranchOrderService {
    static final String[] ROLES = {"SALES", "PLANNER"};

    private final Store s;
    private final BranchDirectory directory;

    BranchOrderService(Store s, BranchDirectory directory) {
        this.s = s;
        this.directory = directory;
    }

    @Transactional
    public Map<String, Object> create(Actor a, BranchCommands.Order c, String key) {
        a.allow(ROLES);
        return s.once(a, key, "branch-order", c, () -> {
            var branch = branch(a, c.branchId());
            LocalDate day = LocalDate.parse(c.deliveryDate());
            require(!day.isBefore(Store.today()), "Order for today or a later day");
            require(
                    s.list(
                                    "SELECT 1 FROM branch_orders o WHERE o.tenant_id=? AND in_company(o.company_id) AND o.branch_id=? AND o.delivery_date=? AND o.status<>'CANCELLED'",
                                    a.tenant(),
                                    c.branchId(),
                                    day)
                            .isEmpty(),
                    branch.get("name") + " already has an order for " + day + "; edit that one");
            String id = id();
            String number = number(a);
            s.db().update(
                            "INSERT INTO branch_orders(id,tenant_id,number,branch_id,supplier_branch_id,delivery_date,notes,created_by) VALUES(?,?,?,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            number,
                            c.branchId(),
                            branch.get("supplied_by"),
                            day,
                            notes(c.notes()),
                            a.id());
            int lines = lines(a, id, c.lines());
            s.audit(
                    a,
                    "BRANCH_ORDER_CREATED",
                    number,
                    branch.get("name") + " for " + day + " · " + lines + (lines == 1 ? " product" : " products"),
                    "BRANCH_ORDER",
                    id);
            return Map.of("id", id, "number", number, "status", "DRAFT");
        });
    }

    @Transactional
    public Map<String, Object> update(Actor a, String id, BranchCommands.Order c, String key) {
        a.allow(ROLES);
        return s.once(a, key, "branch-order-update:" + id, c, () -> {
            var o = locked(a, id);
            require(
                    Set.of("DRAFT", "SUBMITTED").contains(str(o, "status")),
                    "Only draft and submitted orders can be changed");
            require(c.branchId().equals(o.get("branch_id")), "An order keeps its branch");
            require(
                    LocalDate.parse(c.deliveryDate()).equals(((java.sql.Date) o.get("delivery_date")).toLocalDate()),
                    "An order keeps its delivery day; cancel it and order for the other day");
            s.db().update("DELETE FROM branch_order_lines WHERE tenant_id=? AND order_id=?", a.tenant(), id);
            int lines = lines(a, id, c.lines());
            if (str(o, "status").equals("SUBMITTED")) require(lines > 0, "A submitted order needs at least one line");
            s.db().update(
                            "UPDATE branch_orders SET notes=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            notes(c.notes()),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "BRANCH_ORDER_UPDATED",
                    str(o, "number"),
                    lines + (lines == 1 ? " product" : " products"),
                    "BRANCH_ORDER",
                    id);
            return Map.of("id", id, "number", o.get("number"), "status", o.get("status"));
        });
    }

    @Transactional
    public Map<String, Object> submit(Actor a, String id, String key) {
        a.allow(ROLES);
        return s.once(a, key, "branch-order-submit:" + id, Map.of(), () -> {
            var o = locked(a, id);
            require(str(o, "status").equals("DRAFT"), "Only draft orders can be submitted");
            long lines = ((Number) s.one(
                                    "SELECT COUNT(*) AS n FROM branch_order_lines l WHERE l.tenant_id=? AND in_company(l.company_id) AND l.order_id=?",
                                    a.tenant(),
                                    id)
                            .get("n"))
                    .longValue();
            require(lines > 0, "Add at least one product before submitting the order");
            s.db().update(
                            "UPDATE branch_orders SET status='SUBMITTED',submitted_by=?,submitted_at=now(),updated_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            a.tenant(),
                            id);
            var supplier = directory.byId(a.tenant(), str(o, "supplier_branch_id"));
            s.audit(
                    a,
                    "BRANCH_ORDER_SUBMITTED",
                    str(o, "number"),
                    "To " + (supplier == null ? "the central bakery" : supplier.get("name")) + " for "
                            + o.get("delivery_date"),
                    "BRANCH_ORDER",
                    id);
            return Map.of("id", id, "number", o.get("number"), "status", "SUBMITTED");
        });
    }

    @Transactional
    public Map<String, Object> cancel(Actor a, String id, BranchCommands.Cancel c, String key) {
        a.allow(ROLES);
        return s.once(a, key, "branch-order-cancel:" + id, c, () -> {
            var o = locked(a, id);
            require(
                    Set.of("DRAFT", "SUBMITTED").contains(str(o, "status")),
                    "Only draft and submitted orders can be cancelled");
            s.db().update(
                            "UPDATE branch_orders SET status='CANCELLED',cancelled_by=?,cancelled_at=now(),updated_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(a, "BRANCH_ORDER_CANCELLED", str(o, "number"), c.reason().strip(), "BRANCH_ORDER", id);
            return Map.of("id", id, "number", o.get("number"), "status", "CANCELLED");
        });
    }

    // ------------------------------------------------------------------ helpers

    public Map<String, Object> locked(Actor a, String id) {
        return s.one(
                "SELECT * FROM branch_orders o WHERE o.tenant_id=? AND in_company(o.company_id) AND o.id=? FOR UPDATE",
                a.tenant(),
                id);
    }

    /** An active branch with a central bakery to order from. */
    private Map<String, Object> branch(Actor a, String id) {
        var b = directory.byId(a.tenant(), id);
        require(b != null, "Branch not found");
        require(Boolean.TRUE.equals(b.get("active")), b.get("name") + " is inactive");
        require(
                b.get("supplied_by") != null,
                b.get("name") + " has no central bakery to order from; choose one in its branch settings");
        return b;
    }

    /** Writes the lines (stocked, active items, each once); how many. */
    public int lines(Actor a, String orderId, List<BranchCommands.Line> lines) {
        var seen = new HashSet<String>();
        int no = 0;
        for (var l : lines) {
            require(seen.add(l.itemId()), "Each product can appear only once");
            var item = s.one(
                    "SELECT id,sku,uom,active,item_type_is_stocked(type) AS stocked FROM items WHERE tenant_id=? AND id=?",
                    a.tenant(),
                    l.itemId());
            require(Boolean.TRUE.equals(item.get("active")), item.get("sku") + " is inactive");
            require(Boolean.TRUE.equals(item.get("stocked")), item.get("sku") + " is not a stocked product");
            s.quantity(str(item, "uom"), l.quantity());
            s.db().update(
                            "INSERT INTO branch_order_lines(id,tenant_id,order_id,line_no,item_id,quantity) VALUES(?,?,?,?,?,?)",
                            id(),
                            a.tenant(),
                            orderId,
                            ++no,
                            l.itemId(),
                            l.quantity());
        }
        return no;
    }

    /** The order's lines as {item_id → quantity}. */
    public Map<String, BigDecimal> quantities(Actor a, String orderId) {
        var out = new LinkedHashMap<String, BigDecimal>();
        for (var r : s.list(
                "SELECT item_id,quantity FROM branch_order_lines l WHERE l.tenant_id=? AND in_company(l.company_id) AND l.order_id=? ORDER BY l.line_no",
                a.tenant(),
                orderId)) out.put(str(r, "item_id"), dec(r.get("quantity")));
        return out;
    }

    private String number(Actor a) {
        for (int attempt = 0; attempt < 20; attempt++) {
            String candidate = s.number(a, "BO");
            if (s.list("SELECT 1 FROM branch_orders WHERE tenant_id=? AND number=?", a.tenant(), candidate)
                    .isEmpty()) return candidate;
        }
        throw new IllegalStateException("Could not allocate a unique branch order number");
    }

    private static String notes(String v) {
        return v == null || v.isBlank() ? null : v.strip();
    }
}
