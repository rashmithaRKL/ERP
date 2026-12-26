package lk.dexlanka.erp.wholesale;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.branches.BranchDirectory;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.receivables.InvoiceService;
import lk.dexlanka.erp.receivables.ReceivablesCommands;
import lk.dexlanka.erp.sales.CreditCommands;
import lk.dexlanka.erp.sales.CreditControl;
import lk.dexlanka.erp.sales.SalesCommands;
import lk.dexlanka.erp.sales.SalesService;
import lk.dexlanka.erp.traceability.RecallHolds;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V132 wholesale on top of sales and receivables (nothing is invoiced twice): price lists with quantity breaks,
 * wholesale customers (their price list and supplying branch; the credit limit and terms stay on the customer), standing
 * daily orders, and wholesale orders. An order is a sales order priced from the customer's price list and confirmed at
 * once while the customer stays within its credit limit and is not on credit hold, whatever the workspace's credit
 * policy; otherwise it is HELD until finance or an administrator overrides it with a reason (an administrator's
 * override confirms it, finance's leaves the confirmation to the shop). Delivery dispatches every line from the
 * branch's stock, first expiry first, under one delivery note; the invoice is a receivables invoice of those deliveries,
 * posted at once.
 */
@Service
public class WholesaleService {
    static final String[] SELLERS = {"SALES"};

    private final Store s;
    private final BranchDirectory branches;
    private final SalesService sales;
    private final CreditControl credit;
    private final InvoiceService invoices;
    private final BackgroundJobQueue jobs;
    private final ObjectMapper json;

    WholesaleService(
            Store s,
            BranchDirectory branches,
            SalesService sales,
            CreditControl credit,
            InvoiceService invoices,
            BackgroundJobQueue jobs,
            ObjectMapper json) {
        this.s = s;
        this.jobs = jobs;
        this.json = json;
        this.branches = branches;
        this.sales = sales;
        this.credit = credit;
        this.invoices = invoices;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    private static String text(String v) {
        return blank(v) ? null : v.strip();
    }

    // ------------------------------------------------------------------ price lists

    @Transactional
    public Map<String, Object> createPriceList(Actor a, WholesaleCommands.PriceList c, String key) {
        a.allow("SALES", "FINANCE");
        return s.once(a, key, "price-list", c, () -> {
            require(
                    s.list("SELECT 1 FROM price_lists WHERE tenant_id=? AND code=?", a.tenant(), c.code())
                            .isEmpty(),
                    "A price list with code " + c.code() + " already exists");
            String id = id();
            s.db().update(
                            "INSERT INTO price_lists(id,tenant_id,code,name,active,created_by,updated_by) VALUES(?,?,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            c.code(),
                            c.name().strip(),
                            !Boolean.FALSE.equals(c.active()),
                            a.id(),
                            a.id());
            int lines = priceLines(a, id, c.lines());
            s.audit(
                    a,
                    "PRICE_LIST_SAVED",
                    c.code(),
                    c.name().strip() + " · " + lines + (lines == 1 ? " price" : " prices"),
                    "PRICE_LIST",
                    id);
            return Map.of("id", id, "code", c.code());
        });
    }

    @Transactional
    public Map<String, Object> updatePriceList(Actor a, String id, WholesaleCommands.PriceList c, String key) {
        a.allow("SALES", "FINANCE");
        return s.once(a, key, "price-list:" + id, c, () -> {
            s.one("SELECT id FROM price_lists WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            var taken = s.list("SELECT id FROM price_lists WHERE tenant_id=? AND code=?", a.tenant(), c.code());
            require(
                    taken.isEmpty() || str(taken.getFirst(), "id").equals(id),
                    "A price list with code " + c.code() + " already exists");
            s.db().update(
                            "UPDATE price_lists SET code=?,name=?,active=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            c.code(),
                            c.name().strip(),
                            !Boolean.FALSE.equals(c.active()),
                            a.id(),
                            a.tenant(),
                            id);
            s.db().update("DELETE FROM price_list_lines WHERE tenant_id=? AND price_list_id=?", a.tenant(), id);
            int lines = priceLines(a, id, c.lines());
            s.audit(
                    a,
                    "PRICE_LIST_SAVED",
                    c.code(),
                    c.name().strip() + " · " + lines + (lines == 1 ? " price" : " prices")
                            + (Boolean.FALSE.equals(c.active()) ? " · inactive" : ""),
                    "PRICE_LIST",
                    id);
            return Map.of("id", id, "code", c.code());
        });
    }

    private int priceLines(Actor a, String list, List<WholesaleCommands.PriceLine> lines) {
        var seen = new HashSet<String>();
        for (var l : lines) {
            BigDecimal min = l.minQuantity() == null ? BigDecimal.ONE : l.minQuantity();
            require(
                    seen.add(l.itemId() + "|" + min.stripTrailingZeros().toPlainString()),
                    "Each product has one price per quantity break");
            var item = s.one("SELECT id,sku,active FROM items WHERE tenant_id=? AND id=?", a.tenant(), l.itemId());
            require(Boolean.TRUE.equals(item.get("active")), item.get("sku") + " is inactive");
            s.db().update(
                            "INSERT INTO price_list_lines(id,tenant_id,price_list_id,item_id,min_quantity,unit_price) VALUES(?,?,?,?,?,?)",
                            id(),
                            a.tenant(),
                            list,
                            l.itemId(),
                            min,
                            l.unitPrice());
        }
        return lines.size();
    }

    /** The price list's unit price for {@code quantity}: the line with the highest break at or below it, or null. */
    BigDecimal listPrice(String tenant, String list, String item, BigDecimal quantity) {
        if (list == null) return null;
        var rows = s.list("""
                SELECT unit_price FROM price_list_lines WHERE tenant_id=? AND price_list_id=? AND item_id=? AND min_quantity<=?
                ORDER BY min_quantity DESC LIMIT 1""", tenant, list, item, quantity);
        return rows.isEmpty() ? null : dec(rows.getFirst().get("unit_price"));
    }

    /** The till's workspace-wide price of the item in its base unit today (no price list), or null. */
    private BigDecimal bookPrice(String tenant, String item) {
        var rows = s.list("""
                SELECT e.price FROM pos_price_entries e JOIN items i ON i.tenant_id=e.tenant_id AND i.id=e.item_id AND e.unit=i.uom
                WHERE e.tenant_id=? AND e.kind='ITEM' AND e.active AND e.item_id=? AND e.register_id IS NULL AND e.branch_id IS NULL
                  AND e.effective_from<=? AND (e.effective_to IS NULL OR e.effective_to>=?)
                ORDER BY e.effective_from DESC,e.created_at DESC,e.id LIMIT 1""", tenant, item, Store.today(), Store.today());
        return rows.isEmpty() ? null : dec(rows.getFirst().get("price"));
    }

    // ------------------------------------------------------------------ wholesale customers

    @Transactional
    public Map<String, Object> saveCustomer(Actor a, WholesaleCommands.Customer c, String key) {
        a.allow("SALES", "FINANCE");
        return s.once(a, key, "wholesale-customer:" + c.customerId(), c, () -> {
            var partner = s.one(
                    "SELECT id,name,type,active FROM partners WHERE tenant_id=? AND id=?", a.tenant(), c.customerId());
            require("CUSTOMER".equals(partner.get("type")), partner.get("name") + " is not a customer");
            require(Boolean.TRUE.equals(partner.get("active")), partner.get("name") + " is inactive");
            var branch = branches.byId(a.tenant(), c.branchId());
            require(branch != null, "Branch not found");
            require(Boolean.TRUE.equals(branch.get("active")), branch.get("name") + " is inactive");
            if (!blank(c.priceListId()))
                require(
                        Boolean.TRUE.equals(s.one(
                                        "SELECT active FROM price_lists WHERE tenant_id=? AND id=?",
                                        a.tenant(),
                                        c.priceListId())
                                .get("active")),
                        "Choose an active price list");
            var existing = s.list(
                    "SELECT company_id FROM wholesale_customers w WHERE w.tenant_id=? AND w.customer_id=?",
                    a.tenant(),
                    c.customerId());
            boolean created = existing.isEmpty();
            if (!created)
                require(
                        str(existing.getFirst(), "company_id").equals(Store.company(a)),
                        partner.get("name") + " is a wholesale customer of another company");
            if (created)
                s.db().update(
                                """
                                INSERT INTO wholesale_customers(tenant_id,customer_id,price_list_id,branch_id,delivery_address,delivery_notes,active,created_by,updated_by)
                                VALUES(?,?,?,?,?,?,?,?,?)""",
                                a.tenant(),
                                c.customerId(),
                                text(c.priceListId()),
                                c.branchId(),
                                text(c.deliveryAddress()),
                                text(c.deliveryNotes()),
                                !Boolean.FALSE.equals(c.active()),
                                a.id(),
                                a.id());
            else
                s.db().update(
                                """
                                UPDATE wholesale_customers SET price_list_id=?,branch_id=?,delivery_address=?,delivery_notes=?,active=?,updated_by=?,updated_at=now()
                                WHERE tenant_id=? AND customer_id=?""",
                                text(c.priceListId()),
                                c.branchId(),
                                text(c.deliveryAddress()),
                                text(c.deliveryNotes()),
                                !Boolean.FALSE.equals(c.active()),
                                a.id(),
                                a.tenant(),
                                c.customerId());
            s.audit(
                    a,
                    "WHOLESALE_CUSTOMER_SAVED",
                    str(partner, "name"),
                    (created ? "Wholesale customer of " : "Supplied by ")
                            + branch.get("name")
                            + (Boolean.FALSE.equals(c.active()) ? " · inactive" : ""),
                    "PARTNER",
                    c.customerId());
            return Map.of("customerId", c.customerId(), "created", created);
        });
    }

    // ------------------------------------------------------------------ standing orders

    @Transactional
    public Map<String, Object> createStandingOrder(Actor a, WholesaleCommands.StandingOrder c, String key) {
        a.allow(SELLERS);
        return s.once(a, key, "standing-order", c, () -> {
            customer(a, c.customerId());
            var dates = dates(c);
            String id = id();
            String number = number(a, "STO", "standing_orders");
            s.db().update(
                            """
                            INSERT INTO standing_orders(id,tenant_id,number,customer_id,weekdays,start_date,end_date,active,notes,created_by,updated_by)
                            VALUES(?,?,?,?,?::integer[],?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            number,
                            c.customerId(),
                            weekdays(c.weekdays()),
                            dates[0],
                            dates[1],
                            !Boolean.FALSE.equals(c.active()),
                            text(c.notes()),
                            a.id(),
                            a.id());
            standingLines(a, id, c.lines());
            StandingOrderJob.book(jobs, json, a.tenant());
            s.audit(a, "STANDING_ORDER_SAVED", number, describe(a, c), "STANDING_ORDER", id);
            return Map.of("id", id, "number", number);
        });
    }

    @Transactional
    public Map<String, Object> updateStandingOrder(Actor a, String id, WholesaleCommands.StandingOrder c, String key) {
        a.allow(SELLERS);
        return s.once(a, key, "standing-order:" + id, c, () -> {
            var so = s.one(
                    "SELECT * FROM standing_orders x WHERE x.tenant_id=? AND in_company(x.company_id) AND x.id=? FOR UPDATE",
                    a.tenant(),
                    id);
            require(c.customerId().equals(so.get("customer_id")), "A standing order keeps its customer");
            var dates = dates(c);
            s.db().update(
                            """
                            UPDATE standing_orders SET weekdays=?::integer[],start_date=?,end_date=?,active=?,notes=?,updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND id=?""",
                            weekdays(c.weekdays()),
                            dates[0],
                            dates[1],
                            !Boolean.FALSE.equals(c.active()),
                            text(c.notes()),
                            a.id(),
                            a.tenant(),
                            id);
            s.db().update("DELETE FROM standing_order_lines WHERE tenant_id=? AND standing_order_id=?", a.tenant(), id);
            standingLines(a, id, c.lines());
            StandingOrderJob.book(jobs, json, a.tenant());
            s.audit(
                    a,
                    "STANDING_ORDER_SAVED",
                    str(so, "number"),
                    describe(a, c) + (Boolean.FALSE.equals(c.active()) ? " · paused" : ""),
                    "STANDING_ORDER",
                    id);
            return Map.of("id", id, "number", so.get("number"));
        });
    }

    private LocalDate[] dates(WholesaleCommands.StandingOrder c) {
        LocalDate start = LocalDate.parse(c.startDate());
        LocalDate end = blank(c.endDate()) ? null : LocalDate.parse(c.endDate());
        require(end == null || !end.isBefore(start), "The end date is before the start date");
        require(new HashSet<>(c.weekdays()).size() == c.weekdays().size(), "Each day of the week once");
        return new LocalDate[] {start, end};
    }

    private static String weekdays(List<Integer> days) {
        return "{"
                + String.join(",", days.stream().sorted().map(String::valueOf).toList()) + "}";
    }

    private void standingLines(Actor a, String id, List<WholesaleCommands.Line> lines) {
        var seen = new HashSet<String>();
        int no = 0;
        for (var l : lines) {
            require(seen.add(l.itemId()), "Each product can appear only once");
            var item = s.one("SELECT id,sku,uom,active FROM items WHERE tenant_id=? AND id=?", a.tenant(), l.itemId());
            require(Boolean.TRUE.equals(item.get("active")), item.get("sku") + " is inactive");
            s.quantity(str(item, "uom"), l.quantity());
            s.db().update(
                            "INSERT INTO standing_order_lines(id,tenant_id,standing_order_id,line_no,item_id,quantity) VALUES(?,?,?,?,?,?)",
                            id(),
                            a.tenant(),
                            id,
                            ++no,
                            l.itemId(),
                            l.quantity());
        }
    }

    private String describe(Actor a, WholesaleCommands.StandingOrder c) {
        String[] names = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
        var days = c.weekdays().stream().sorted().map(d -> names[d - 1]).toList();
        var partner = s.one("SELECT name FROM partners WHERE tenant_id=? AND id=?", a.tenant(), c.customerId());
        return partner.get("name") + " · " + (days.size() == 7 ? "every day" : String.join(", ", days)) + " · "
                + c.lines().size() + (c.lines().size() == 1 ? " product" : " products");
    }

    /**
     * Makes the orders of the active standing orders that deliver on {@code date} and have none for it yet, inside the
     * caller's command (the {@code POST …/standing-orders/run} command, or the daily job). The orders it made.
     */
    public List<Map<String, Object>> runStanding(Actor a, LocalDate date) {
        var made = new ArrayList<Map<String, Object>>();
        int weekday = date.getDayOfWeek().getValue();
        for (var so : s.list("""
                SELECT x.id,x.number,x.customer_id,x.notes FROM standing_orders x
                JOIN wholesale_customers w ON w.tenant_id=x.tenant_id AND in_company(w.company_id) AND w.customer_id=x.customer_id AND w.active
                WHERE x.tenant_id=? AND in_company(x.company_id) AND x.active AND ?=ANY(x.weekdays) AND x.start_date<=?
                  AND (x.end_date IS NULL OR x.end_date>=?)
                  AND NOT EXISTS (SELECT 1 FROM wholesale_orders o WHERE o.tenant_id=x.tenant_id AND in_company(o.company_id)
                                  AND o.standing_order_id=x.id AND o.delivery_date=?)
                ORDER BY x.number""", a.tenant(), weekday, date, date, date)) {
            var lines = new ArrayList<WholesaleCommands.Line>();
            for (var l : s.list(
                    "SELECT item_id,quantity FROM standing_order_lines l WHERE l.tenant_id=? AND in_company(l.company_id) AND l.standing_order_id=? ORDER BY l.line_no",
                    a.tenant(),
                    so.get("id"))) lines.add(new WholesaleCommands.Line(str(l, "item_id"), dec(l.get("quantity"))));
            if (lines.isEmpty()) continue;
            made.add(place(
                    a,
                    str(so, "customer_id"),
                    date,
                    str(so, "number"),
                    text((String) so.get("notes")),
                    lines,
                    str(so, "id"),
                    "wso-" + so.get("id") + "-" + date));
        }
        return made;
    }

    @Transactional
    public Map<String, Object> run(Actor a, WholesaleCommands.Run c, String key) {
        a.allow(SELLERS);
        return s.once(a, key, "standing-orders-run", c, () -> {
            LocalDate date = blank(c.date()) ? Store.today().plusDays(1) : LocalDate.parse(c.date());
            require(!date.isBefore(Store.today()), "Make orders for today or a later day");
            var made = runStanding(a, date);
            return Map.of("date", date.toString(), "orders", made);
        });
    }

    // ------------------------------------------------------------------ orders

    @Transactional
    public Map<String, Object> order(Actor a, WholesaleCommands.Order c, String key) {
        a.allow(SELLERS);
        return s.once(a, key, "wholesale-order", c, () -> {
            LocalDate date = LocalDate.parse(c.deliveryDate());
            require(!date.isBefore(Store.today()), "Deliver today or on a later day");
            var seen = new HashSet<String>();
            for (var l : c.lines()) require(seen.add(l.itemId()), "Each product can appear only once");
            return place(a, c.customerId(), date, c.customerReference(), text(c.notes()), c.lines(), null, key);
        });
    }

    /**
     * One wholesale order: the sales order (priced from the price list, else the till's price), confirmed at once when
     * the customer stays within its credit, else HELD.
     */
    private Map<String, Object> place(
            Actor a,
            String customerId,
            LocalDate date,
            String reference,
            String notes,
            List<WholesaleCommands.Line> lines,
            String standingOrderId,
            String key) {
        var w = customer(a, customerId);
        var branch = branches.byId(a.tenant(), str(w, "branch_id"));
        require(branch != null && Boolean.TRUE.equals(branch.get("active")), "The customer's branch is inactive");
        var orderLines = new ArrayList<SalesCommands.Line>();
        for (var l : lines) {
            var item = s.one("SELECT id,sku FROM items WHERE tenant_id=? AND id=?", a.tenant(), l.itemId());
            BigDecimal price = listPrice(a.tenant(), (String) w.get("price_list_id"), l.itemId(), l.quantity());
            if (price == null) price = bookPrice(a.tenant(), l.itemId());
            require(
                    price != null,
                    item.get("sku") + " has no price on "
                            + (w.get("price_list_name") == null
                                    ? "the price book"
                                    : "price list " + w.get("price_list_name")));
            orderLines.add(new SalesCommands.Line(null, l.itemId(), l.quantity(), price, BigDecimal.ZERO));
        }
        var so = sales.create(
                a,
                new SalesCommands.Order(
                        customerId,
                        blank(reference) ? null : reference.strip(),
                        date.toString(),
                        "Wholesale · " + branch.get("name") + (notes == null ? "" : " · " + notes),
                        orderLines),
                key + "-so");
        String soId = str(so, "id");
        BigDecimal total = dec(so.get("total"));
        var position = credit.position(a, customerId, soId, total, true);
        boolean blocked = Boolean.TRUE.equals(position.get("blocked"));
        if (!blocked) sales.confirm(a, soId, key + "-confirm");
        String id = id();
        s.db().update(
                        """
                        INSERT INTO wholesale_orders(id,tenant_id,sales_order_id,customer_id,branch_id,delivery_date,standing_order_id,status,total,created_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?)""",
                        id,
                        a.tenant(),
                        soId,
                        customerId,
                        branch.get("id"),
                        date,
                        standingOrderId,
                        blocked ? "HELD" : "OPEN",
                        total,
                        a.id());
        String detail = w.get("name") + " for " + date + " · Rs "
                + total.setScale(2, RoundingMode.HALF_UP).toPlainString()
                + (standingOrderId == null ? "" : " · standing order " + reference);
        if (blocked)
            s.audit(
                    a,
                    "WHOLESALE_ORDER_HELD",
                    str(so, "number"),
                    detail + " · " + creditReason(position),
                    "WHOLESALE_ORDER",
                    id);
        else s.audit(a, "WHOLESALE_ORDER_CREATED", str(so, "number"), detail, "WHOLESALE_ORDER", id);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("salesOrderId", soId);
        out.put("number", so.get("number"));
        out.put("status", blocked ? "HELD" : "OPEN");
        out.put("total", total);
        out.put("credit", position);
        return out;
    }

    private static String creditReason(Map<String, Object> position) {
        if (Boolean.TRUE.equals(position.get("over_limit")))
            return "over the credit limit (exposure Rs "
                    + dec(position.get("exposure"))
                            .setScale(2, RoundingMode.HALF_UP)
                            .toPlainString() + ", limit Rs "
                    + dec(position.get("limit"))
                            .setScale(2, RoundingMode.HALF_UP)
                            .toPlainString() + ")";
        return "on credit hold";
    }

    /**
     * A manager lets a HELD order go ahead with a reason: recorded on the order (and as the sales order's credit override
     * when the credit policy blocks confirmation). An administrator's override confirms the order too; after finance's,
     * the shop confirms it.
     */
    @Transactional
    public Map<String, Object> override(Actor a, String id, WholesaleCommands.Override c, String key) {
        a.allow("FINANCE");
        return s.once(a, key, "wholesale-override:" + id, c, () -> {
            var o = locked(a, id);
            require(str(o, "status").equals("HELD"), "Only orders held for credit need an override");
            require(o.get("override_at") == null, "This order already has a credit override");
            var so = s.one(
                    "SELECT id,number,total,status FROM sales_orders x WHERE x.tenant_id=? AND in_company(x.company_id) AND x.id=?",
                    a.tenant(),
                    o.get("sales_order_id"));
            var position = credit.position(a, str(o, "customer_id"), str(so, "id"), dec(so.get("total")), true);
            String policy = credit.policy(a.tenant());
            if (Boolean.TRUE.equals(position.get("blocked")) && !CreditControl.WARN.equals(policy))
                credit.override(
                        a,
                        str(so, "id"),
                        new CreditCommands.OverrideReason(c.reason().strip()),
                        key + "-credit");
            s.db().update(
                            "UPDATE wholesale_orders SET override_reason=?,override_by=?,override_at=now() WHERE tenant_id=? AND id=?",
                            c.reason().strip(),
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "WHOLESALE_CREDIT_OVERRIDE",
                    str(so, "number"),
                    creditReason(position) + " · " + c.reason().strip(),
                    "WHOLESALE_ORDER",
                    id);
            String status = "HELD";
            if ("ADMIN".equals(a.role())) status = confirmHeld(a, o, so, key);
            return Map.of("id", id, "number", so.get("number"), "status", status);
        });
    }

    /** The shop confirms a HELD order once it is within credit again, or after a manager's override. */
    @Transactional
    public Map<String, Object> confirm(Actor a, String id, String key) {
        a.allow(SELLERS);
        return s.once(a, key, "wholesale-confirm:" + id, Map.of(), () -> {
            var o = locked(a, id);
            require(str(o, "status").equals("HELD"), "Only held orders wait for confirmation");
            var so = s.one(
                    "SELECT id,number,total,status FROM sales_orders x WHERE x.tenant_id=? AND in_company(x.company_id) AND x.id=?",
                    a.tenant(),
                    o.get("sales_order_id"));
            if (o.get("override_at") == null) {
                var position = credit.position(a, str(o, "customer_id"), str(so, "id"), dec(so.get("total")), true);
                if (Boolean.TRUE.equals(position.get("blocked"))) {
                    var problem = org.springframework.http.ProblemDetail.forStatusAndDetail(
                            org.springframework.http.HttpStatus.CONFLICT,
                            "The customer is " + creditReason(position)
                                    + ". Finance or an administrator can override the credit limit for this order.");
                    problem.setProperty("code", "CREDIT_BLOCKED");
                    problem.setProperty("credit", position);
                    throw new org.springframework.web.ErrorResponseException(
                            org.springframework.http.HttpStatus.CONFLICT, problem, null);
                }
            }
            String status = confirmHeld(a, o, so, key);
            return Map.of("id", id, "number", so.get("number"), "status", status);
        });
    }

    private String confirmHeld(Actor a, Map<String, Object> o, Map<String, Object> so, String key) {
        sales.confirm(a, str(so, "id"), key + "-confirm");
        s.db().update("UPDATE wholesale_orders SET status='OPEN' WHERE tenant_id=? AND id=?", a.tenant(), o.get("id"));
        return "OPEN";
    }

    /** Delivers the whole order from the branch's stock (first expiry first) under one delivery note. */
    @Transactional
    public Map<String, Object> deliver(Actor a, String id, String key) {
        a.allow("WAREHOUSE");
        return s.once(a, key, "wholesale-deliver:" + id, Map.of(), () -> {
            var o = locked(a, id);
            require(str(o, "status").equals("OPEN"), "Only open orders can be delivered");
            var branch = branches.byId(a.tenant(), str(o, "branch_id"));
            String warehouse = branches.stockWarehouse(a.tenant(), branch);
            require(warehouse != null, branch.get("name") + " has no stock warehouse");
            String note = number(a, "DN", "wholesale_orders", "delivery_note");
            var lines = s.list("""
                    SELECT l.id,l.line_no,l.product_id,l.base_quantity-l.delivered AS open,i.sku,i.uom FROM sales_order_lines l
                    JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.product_id
                    WHERE l.tenant_id=? AND in_company(l.company_id) AND l.sales_order_id=? ORDER BY l.line_no""", a.tenant(), o.get("sales_order_id"));
            for (var line : lines) {
                BigDecimal open = dec(line.get("open"));
                if (open.signum() <= 0) continue;
                var allocations = new ArrayList<SalesCommands.Allocation>();
                BigDecimal left = open;
                for (var lot : s.list(
                        """
                        SELECT l.id,b.quantity-b.reserved AS available FROM lots l
                        JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=? AND l.warehouse_id=? AND l.status='RELEASED'
                          AND b.quantity-b.reserved>0 AND (l.expiry_date IS NULL OR l.expiry_date>=?) AND """ + " " + RecallHolds.free("l") + " " + """
                         ORDER BY l.expiry_date NULLS LAST,l.created_at,l.id""",
                        a.tenant(),
                        line.get("product_id"),
                        warehouse,
                        Store.today())) {
                    if (left.signum() <= 0) break;
                    BigDecimal q = dec(lot.get("available")).min(left);
                    allocations.add(new SalesCommands.Allocation(str(lot, "id"), q));
                    left = left.subtract(q);
                }
                require(
                        left.signum() <= 0,
                        line.get("sku") + ": "
                                + open.subtract(left).stripTrailingZeros().toPlainString() + " "
                                + line.get("uom") + " in stock at " + branch.get("name") + ", "
                                + open.stripTrailingZeros().toPlainString() + " to deliver");
                sales.dispatchLine(
                        a,
                        str(o, "sales_order_id"),
                        str(line, "id"),
                        new SalesCommands.DispatchLine(note, allocations),
                        key + "-l" + line.get("line_no"));
            }
            s.db().update(
                            "UPDATE wholesale_orders SET status='DELIVERED',delivery_note=?,delivered_by=?,delivered_at=now() WHERE tenant_id=? AND id=?",
                            note,
                            a.id(),
                            a.tenant(),
                            id);
            var partner =
                    s.one("SELECT name FROM partners WHERE tenant_id=? AND id=?", a.tenant(), o.get("customer_id"));
            s.audit(
                    a,
                    "WHOLESALE_DELIVERED",
                    note,
                    partner.get("name") + " from " + branch.get("name") + " · " + lines.size()
                            + (lines.size() == 1 ? " product" : " products"),
                    "WHOLESALE_ORDER",
                    id);
            return Map.of("id", id, "deliveryNote", note, "status", "DELIVERED");
        });
    }

    /** Invoices the order's deliveries through receivables (posted at once, due after the customer's payment days). */
    @Transactional
    public Map<String, Object> invoice(Actor a, String id, WholesaleCommands.Invoice c, String key) {
        a.allow("FINANCE");
        return s.once(a, key, "wholesale-invoice:" + id, c, () -> {
            var o = locked(a, id);
            require(str(o, "status").equals("DELIVERED"), "Only delivered orders can be invoiced");
            LocalDate date = blank(c.invoiceDate()) ? Store.today() : LocalDate.parse(c.invoiceDate());
            var deliveries = s.list(
                    "SELECT d.id FROM deliveries d WHERE d.tenant_id=? AND in_company(d.company_id) AND d.sales_order_id=? ORDER BY d.created_at,d.id",
                    a.tenant(),
                    o.get("sales_order_id"));
            require(!deliveries.isEmpty(), "The order has no deliveries to invoice");
            var lines = new ArrayList<ReceivablesCommands.InvoiceLine>();
            for (var d : deliveries)
                lines.add(new ReceivablesCommands.InvoiceLine(str(d, "id"), null, null, null, null, null, null, null));
            var created = invoices.create(
                    a,
                    new ReceivablesCommands.Invoice(
                            str(o, "customer_id"),
                            date.toString(),
                            null,
                            text((String) o.get("delivery_note")),
                            "Wholesale delivery " + o.get("delivery_note"),
                            lines),
                    key + "-create");
            String invoice = str(created, "id");
            var posted = invoices.post(a, invoice, key + "-post");
            s.db().update(
                            "UPDATE wholesale_orders SET status='INVOICED',invoice_id=? WHERE tenant_id=? AND id=?",
                            invoice,
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "WHOLESALE_INVOICED",
                    str(posted, "number").isEmpty() ? str(created, "number") : str(posted, "number"),
                    "Delivery note " + o.get("delivery_note"),
                    "WHOLESALE_ORDER",
                    id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("invoiceId", invoice);
            out.put("invoiceNumber", posted.get("number") != null ? posted.get("number") : created.get("number"));
            out.put("status", "INVOICED");
            return out;
        });
    }

    /** Cancels an order not yet delivered (its sales order too). */
    @Transactional
    public Map<String, Object> cancel(Actor a, String id, WholesaleCommands.Cancel c, String key) {
        a.allow(SELLERS);
        return s.once(a, key, "wholesale-cancel:" + id, c, () -> {
            var o = locked(a, id);
            require(
                    str(o, "status").equals("HELD") || str(o, "status").equals("OPEN"),
                    "Only orders not yet delivered can be cancelled");
            sales.cancel(
                    a,
                    str(o, "sales_order_id"),
                    new SalesCommands.Reason(c.reason().strip()),
                    key + "-so");
            s.db().update("UPDATE wholesale_orders SET status='CANCELLED' WHERE tenant_id=? AND id=?", a.tenant(), id);
            s.audit(a, "WHOLESALE_ORDER_CANCELLED", str(o, "id"), c.reason().strip(), "WHOLESALE_ORDER", id);
            return Map.of("id", id, "status", "CANCELLED");
        });
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> locked(Actor a, String id) {
        return s.one(
                "SELECT * FROM wholesale_orders o WHERE o.tenant_id=? AND in_company(o.company_id) AND o.id=? FOR UPDATE",
                a.tenant(),
                id);
    }

    /** An active wholesale customer of the session company, with its name and price list. */
    private Map<String, Object> customer(Actor a, String customerId) {
        var rows = s.list("""
                SELECT w.*,p.name,p.active AS partner_active,l.name AS price_list_name FROM wholesale_customers w
                JOIN partners p ON p.tenant_id=w.tenant_id AND p.id=w.customer_id
                LEFT JOIN price_lists l ON l.tenant_id=w.tenant_id AND l.id=w.price_list_id AND l.active
                WHERE w.tenant_id=? AND in_company(w.company_id) AND w.customer_id=?""", a.tenant(), customerId);
        require(!rows.isEmpty(), "Set the customer up for wholesale first");
        var w = rows.getFirst();
        require(Boolean.TRUE.equals(w.get("active")), w.get("name") + " is not an active wholesale customer");
        require(Boolean.TRUE.equals(w.get("partner_active")), w.get("name") + " is inactive");
        if (w.get("price_list_name") == null) w.put("price_list_id", null);
        return w;
    }

    private String number(Actor a, String prefix, String table) {
        return number(a, prefix, table, "number");
    }

    private String number(Actor a, String prefix, String table, String column) {
        for (int attempt = 0; attempt < 20; attempt++) {
            String candidate = s.number(a, prefix);
            boolean free = table.equals("standing_orders")
                    ? s.list("SELECT 1 FROM standing_orders WHERE tenant_id=? AND number=?", a.tenant(), candidate)
                            .isEmpty()
                    : s.list(
                                    "SELECT 1 FROM wholesale_orders WHERE tenant_id=? AND delivery_note=?",
                                    a.tenant(),
                                    candidate)
                            .isEmpty();
            if (free) return candidate;
        }
        throw new IllegalStateException("Could not allocate a unique " + column);
    }
}
