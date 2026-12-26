package lk.dexlanka.erp.sales;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

/**
 * EP-1c credit control: the tenant credit policy, a customer's credit exposure and the credit overrides of sales orders.
 *
 * <p><b>Policy</b> ({@code sales_credit_settings}, ADMIN; no row = {@value #WARN}): {@value #WARN} keeps the behaviour
 * before EP-1c (confirmation only warns); {@value #BLOCK_CONFIRM} refuses confirming an order ({@code POST
 * /api/sales/orders/{id}/confirm} and the legacy single-item {@code POST /api/sales}) for a customer over the limit or
 * on dunning credit hold; {@value #BLOCK_DISPATCH} refuses that confirmation and dispatch as well. The levels are
 * cumulative: a stricter level keeps the checks of the looser one.
 *
 * <p><b>Exposure</b> = open receivables ({@code customer_open_balance}) + the undelivered value of the customer's
 * confirmed and partly delivered orders (line total less the revenue already dispatched) + at confirmation the order
 * being confirmed. Over the limit means exposure above {@code partners.credit_limit} (no limit: never over); a customer
 * on dunning credit hold ({@code customer_dunning_hold}) counts as over the limit. The checks lock the customer row, so
 * two confirmations for one customer are serialized and cannot together pass the limit.
 *
 * <p><b>Override</b> ({@code sales_credit_overrides}, FINANCE and ADMIN, with a reason, audited): allows one blocked step
 * of one order: CONFIRM while the order is a draft, DISPATCH (every dispatch of it) while it is confirmed or partly
 * delivered. The legacy single-item sale creates and confirms in one call, so it has no override: use a draft order.
 */
@Service
public class CreditControl {
    public static final String WARN = "WARN";
    public static final String BLOCK_CONFIRM = "BLOCK_CONFIRM";
    public static final String BLOCK_DISPATCH = "BLOCK_DISPATCH";
    static final String CONFIRM = "CONFIRM";
    static final String DISPATCH = "DISPATCH";

    private final Store s;

    CreditControl(Store s) {
        this.s = s;
    }

    /** A customer's credit position at one moment. {@code addition}: the order being confirmed (zero otherwise). */
    record Exposure(
            BigDecimal limit,
            BigDecimal receivables,
            BigDecimal openOrders,
            BigDecimal addition,
            boolean onHold,
            String holdLevel) {
        BigDecimal total() {
            return receivables.add(openOrders).add(addition);
        }

        boolean overLimit() {
            return limit != null && total().compareTo(limit) > 0;
        }

        boolean blocked() {
            return overLimit() || onHold;
        }

        Map<String, Object> toMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("limit", limit);
            m.put("receivables", receivables);
            m.put("open_orders", openOrders);
            m.put("exposure", total());
            m.put("over_limit", overLimit());
            m.put("on_hold", onHold);
            m.put("hold_level", holdLevel);
            return m;
        }
    }

    // ------------------------------------------------------------------ policy

    /** The session company's credit policy ({@value #WARN} without a stored setting; MB-28a: per company). */
    public String policy(String tenant) {
        var rows = s.list(
                "SELECT policy FROM sales_credit_settings c WHERE c.tenant_id=? AND in_company(c.company_id)", tenant);
        return rows.isEmpty() ? WARN : str(rows.getFirst(), "policy");
    }

    /** Whether {@code policy} refuses {@code stage} (CONFIRM or DISPATCH) for a customer over the limit or on hold. */
    static boolean blocks(String policy, String stage) {
        return switch (stage) {
            case CONFIRM -> BLOCK_CONFIRM.equals(policy) || BLOCK_DISPATCH.equals(policy);
            case DISPATCH -> BLOCK_DISPATCH.equals(policy);
            default -> false;
        };
    }

    /** {@code GET /api/sales/credit-policy}: the policy and who set it last. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> settings(Actor a) {
        a.allow("FINANCE", "SALES", "PLANNER", "WAREHOUSE");
        return settings(a.tenant());
    }

    private Map<String, Object> settings(String tenant) {
        var rows = s.list("""
                SELECT c.policy,c.updated_at,u.name AS updated_by FROM sales_credit_settings c
                LEFT JOIN users u ON u.id=c.updated_by WHERE c.tenant_id=? AND in_company(c.company_id)""", tenant);
        var out = new LinkedHashMap<String, Object>();
        out.put("policy", rows.isEmpty() ? WARN : rows.getFirst().get("policy"));
        out.put("customized", !rows.isEmpty());
        out.put("updatedAt", rows.isEmpty() ? null : rows.getFirst().get("updated_at"));
        out.put("updatedBy", rows.isEmpty() ? null : rows.getFirst().get("updated_by"));
        out.put("policies", List.of(WARN, BLOCK_CONFIRM, BLOCK_DISPATCH));
        return out;
    }

    /** ADMIN: sets the session company's credit policy (audited with the old and new value). */
    @Transactional
    public Map<String, Object> setPolicy(Actor a, CreditCommands.Policy c, String key) {
        a.allow();
        return s.once(a, key, "credit-policy", c, () -> {
            String before = policy(a.tenant());
            s.db().update("""
                            INSERT INTO sales_credit_settings(tenant_id,policy,updated_by,updated_at) VALUES(?,?,?,now())
                            ON CONFLICT (tenant_id,company_id) DO UPDATE SET policy=EXCLUDED.policy,updated_by=EXCLUDED.updated_by,updated_at=now()""", a.tenant(), c.policy(), a.id());
            s.audit(
                    a,
                    "CREDIT_POLICY_CHANGED",
                    "Credit policy",
                    "Credit policy " + label(before) + " → " + label(c.policy()));
            return settings(a.tenant());
        });
    }

    // ------------------------------------------------------------------ exposure

    /**
     * The exposure of {@code customer} (a {@code partners} row): open receivables + the undelivered value of its
     * confirmed and partly delivered orders other than {@code excludeOrder} + {@code addition}.
     */
    Exposure exposure(String tenant, Map<String, Object> customer, String excludeOrder, BigDecimal addition) {
        Object id = customer.get("id");
        BigDecimal receivables = dec(s.db().queryForObject(SalesService.RECEIVABLES_SQL, BigDecimal.class, tenant, id));
        BigDecimal open = dec(s.db().queryForObject("""
                        SELECT COALESCE(SUM(GREATEST(l.line_total-COALESCE(d.revenue,0),0)),0)
                        FROM sales_orders so
                        JOIN sales_order_lines l ON l.tenant_id=so.tenant_id AND in_company(l.company_id) AND l.sales_order_id=so.id
                        LEFT JOIN (SELECT sales_order_line_id,SUM(revenue_amount) AS revenue FROM deliveries
                                   WHERE tenant_id=? AND in_company(deliveries.company_id) GROUP BY sales_order_line_id) d ON d.sales_order_line_id=l.id
                        WHERE so.tenant_id=? AND in_company(so.company_id) AND so.customer_id=? AND so.status IN ('CONFIRMED','PARTIAL')
                          AND so.id IS DISTINCT FROM ?""", BigDecimal.class, tenant, tenant, id, excludeOrder));
        var hold = s.list(
                "SELECT level_name FROM dunning_holds WHERE tenant_id=? AND in_company(dunning_holds.company_id) AND customer_id=? AND lifted_at IS NULL",
                tenant,
                id);
        return new Exposure(
                customer.get("credit_limit") == null ? null : dec(customer.get("credit_limit")),
                receivables,
                open,
                addition == null ? BigDecimal.ZERO : addition,
                !hold.isEmpty(),
                hold.isEmpty() ? null : str(hold.getFirst(), "level_name"));
    }

    // ------------------------------------------------------------------ enforcement (inside sales commands)

    /**
     * Applies the policy to one step of a sales command, inside its transaction. Returns an audit note ("" when there
     * is nothing to add, or the credit override used); throws HTTP 409 ({@code code} CREDIT_BLOCKED) when the policy
     * blocks {@code stage} for a customer over the limit or on hold and the order has no override for it.
     *
     * @param order the sales order (null for the legacy single-item sale, which cannot be overridden)
     * @param excludeOrder the order whose open value is already counted in {@code addition}
     */
    String enforce(
            Actor a,
            Map<String, Object> customer,
            Map<String, Object> order,
            String stage,
            String excludeOrder,
            BigDecimal addition) {
        String policy = policy(a.tenant());
        if (!blocks(policy, stage)) return "";
        // Serializes credit decisions per customer (the tenant lock of Store.once already orders the commands).
        s.one("SELECT id FROM partners WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), customer.get("id"));
        var x = exposure(a.tenant(), customer, excludeOrder, addition);
        if (!x.blocked()) return "";
        if (order != null) {
            var override = override(a.tenant(), str(order, "id"), stage);
            if (override != null) return " · credit override by " + override.get("approved_by_name");
        }
        throw blocked(customer, order, stage, policy, x);
    }

    /**
     * V84 point of sale: refuses (HTTP 409, {@code code} CREDIT_BLOCKED) a sale of {@code amount} on account to a
     * customer that would go over its credit limit or is on dunning credit hold, whatever the tenant policy (a till
     * cannot wait for an order credit override). Locks the customer row; runs inside the caller's command.
     */
    public void requireTillCredit(Actor a, String customerId, BigDecimal amount) {
        var customer = s.one(
                "SELECT * FROM partners WHERE tenant_id=? AND id=? AND type='CUSTOMER' FOR UPDATE",
                a.tenant(),
                customerId);
        var x = exposure(a.tenant(), customer, null, amount);
        if (!x.blocked()) return;
        String why = x.onHold() && !x.overLimit()
                ? customer.get("name") + " is on dunning credit hold"
                        + (x.holdLevel() == null ? "" : " (" + x.holdLevel() + ")")
                : "Credit limit exceeded for " + customer.get("name") + ": exposure " + amount(x.total())
                        + " is above the limit of " + amount(x.limit());
        var problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, why + ". Take another payment method for this sale.");
        problem.setProperty("code", "CREDIT_BLOCKED");
        problem.setProperty("stage", "POS");
        problem.setProperty("credit", x.toMap());
        throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    /**
     * V132 wholesale: the customer's credit position with {@code addition} on top (limit, open receivables and orders
     * other than {@code excludeOrder}, exposure, over the limit, on hold, and {@code blocked}), whatever the policy.
     * {@code lock} serializes credit decisions per customer (inside a command only).
     */
    public Map<String, Object> position(
            Actor a, String customerId, String excludeOrder, BigDecimal addition, boolean lock) {
        var customer = s.one(
                "SELECT * FROM partners WHERE tenant_id=? AND id=? AND type='CUSTOMER'" + (lock ? " FOR UPDATE" : ""),
                a.tenant(),
                customerId);
        var x = exposure(a.tenant(), customer, excludeOrder, addition);
        var out = x.toMap();
        out.put("blocked", x.blocked());
        return out;
    }

    private Map<String, Object> override(String tenant, String order, String stage) {
        var rows = s.list("""
                SELECT o.*,u.name AS approved_by_name FROM sales_credit_overrides o JOIN users u ON u.id=o.approved_by
                WHERE o.tenant_id=? AND in_company(o.company_id) AND o.sales_order_id=? AND o.stage=?""", tenant, order, stage);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static ErrorResponseException blocked(
            Map<String, Object> customer, Map<String, Object> order, String stage, String policy, Exposure x) {
        String step = CONFIRM.equals(stage) ? "confirmation" : "dispatch";
        String why = x.onHold() && !x.overLimit()
                ? customer.get("name") + " is on dunning credit hold"
                        + (x.holdLevel() == null ? "" : " (" + x.holdLevel() + ")")
                : "Credit limit exceeded for " + customer.get("name") + ": exposure " + amount(x.total())
                        + " (open receivables " + amount(x.receivables()) + ", open orders "
                        + amount(x.openOrders())
                        + (x.addition().signum() > 0 ? ", this order " + amount(x.addition()) : "")
                        + ") is above the limit of " + amount(x.limit())
                        + (x.onHold() ? ", and the customer is on dunning credit hold" : "");
        String next = order == null
                ? "Create the order as a draft so that finance or an administrator can approve a credit override."
                : "Finance or an administrator can approve a credit override for this order.";
        var problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, why + ". The credit policy (" + label(policy) + ") blocks " + step + ". " + next);
        problem.setProperty("code", "CREDIT_BLOCKED");
        problem.setProperty("stage", stage);
        problem.setProperty("policy", policy);
        problem.setProperty("credit", x.toMap());
        return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    // ------------------------------------------------------------------ override (FINANCE and ADMIN)

    /**
     * Approves a credit override for the next step of a sales order: CONFIRM for a draft, DISPATCH for a confirmed or
     * partly delivered order. Only while the policy blocks that step and the customer is over the limit or on hold;
     * once per order and step.
     */
    @Transactional
    public Map<String, Object> override(Actor a, String orderId, CreditCommands.OverrideReason c, String key) {
        a.allow("FINANCE");
        return s.once(a, key, "credit-override:" + orderId, c, () -> {
            var so = s.one(
                    "SELECT * FROM sales_orders WHERE tenant_id=? AND in_company(sales_orders.company_id) AND id=? FOR UPDATE",
                    a.tenant(),
                    orderId);
            String status = str(so, "status");
            require(
                    Set.of("DRAFT", "CONFIRMED", "PARTIAL").contains(status),
                    "Only draft orders and confirmed orders with an open quantity can get a credit override");
            String stage = status.equals("DRAFT") ? CONFIRM : DISPATCH;
            String step = stage.equals(CONFIRM) ? "confirmation" : "dispatch";
            String policy = policy(a.tenant());
            require(
                    blocks(policy, stage),
                    "The credit policy (" + label(policy) + ") does not block " + step + "; no override is needed");
            require(
                    override(a.tenant(), orderId, stage) == null,
                    "A credit override for the " + step + " of " + so.get("number") + " was already approved");
            var customer = s.one(
                    "SELECT * FROM partners WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), so.get("customer_id"));
            var x = stage.equals(CONFIRM)
                    ? exposure(a.tenant(), customer, orderId, dec(so.get("total")))
                    : exposure(a.tenant(), customer, null, BigDecimal.ZERO);
            require(
                    x.blocked(),
                    customer.get("name") + " is within the credit limit and not on credit hold; no override is needed");
            String id = Store.id();
            String reason = c.reason().strip();
            s.db().update(
                            """
                            INSERT INTO sales_credit_overrides(id,tenant_id,sales_order_id,customer_id,stage,policy,reason,credit_limit,exposure,on_hold,approved_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            orderId,
                            customer.get("id"),
                            stage,
                            policy,
                            reason,
                            x.limit(),
                            x.total(),
                            x.onHold(),
                            a.id());
            s.audit(
                    a,
                    "CREDIT_OVERRIDE_APPROVED",
                    str(so, "number"),
                    "Credit override for the " + step + " of " + so.get("number") + " for " + customer.get("name")
                            + ": exposure " + amount(x.total()) + ", limit "
                            + (x.limit() == null ? "none" : amount(x.limit()))
                            + (x.onHold() ? ", on dunning credit hold" : "") + " · " + reason);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("salesOrderId", orderId);
            out.put("number", so.get("number"));
            out.put("stage", stage);
            out.put("exposure", x.total());
            out.put("limit", x.limit());
            out.put("onHold", x.onHold());
            return out;
        });
    }

    // ------------------------------------------------------------------ reads

    /**
     * {@code GET /api/sales/credit/customers/{id}}: the policy, the customer's exposure and its open orders (drafts,
     * confirmed, partly delivered) with the next step, whether the policy would block it, and the overrides on record.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> customer(Actor a, String customerId) {
        a.allow("FINANCE", "SALES", "PLANNER", "WAREHOUSE");
        var customer =
                s.one("SELECT * FROM partners WHERE tenant_id=? AND id=? AND type='CUSTOMER'", a.tenant(), customerId);
        String policy = policy(a.tenant());
        var x = exposure(a.tenant(), customer, null, BigDecimal.ZERO);
        var orders = new ArrayList<Map<String, Object>>();
        for (var o : s.list("""
                SELECT so.id,so.number,so.status,so.due_date::text AS due_date,so.total,
                       (SELECT COALESCE(SUM(GREATEST(l.line_total-COALESCE(
                                 (SELECT SUM(d.revenue_amount) FROM deliveries d
                                  WHERE d.tenant_id=l.tenant_id AND in_company(d.company_id) AND d.sales_order_line_id=l.id),0),0)),0)
                        FROM sales_order_lines l WHERE l.tenant_id=so.tenant_id AND in_company(l.company_id) AND l.sales_order_id=so.id) AS open_value
                FROM sales_orders so
                WHERE so.tenant_id=? AND in_company(so.company_id) AND so.customer_id=? AND so.status IN ('DRAFT','CONFIRMED','PARTIAL')
                ORDER BY so.created_at DESC,so.id DESC LIMIT 50""", a.tenant(), customerId)) {
            var row = new LinkedHashMap<String, Object>(o);
            row.putAll(step(a.tenant(), customer, o, policy));
            orders.add(row);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("customer", Map.of("id", customer.get("id"), "name", customer.get("name")));
        out.put("policy", policy);
        out.putAll(x.toMap());
        out.put("orders", orders);
        return out;
    }

    /** EP-1c fields of the sales order drawer's {@code credit} block (the order is a {@code sales_orders} row). */
    Map<String, Object> orderCredit(String tenant, Map<String, Object> order) {
        var customer = s.one("SELECT * FROM partners WHERE tenant_id=? AND id=?", tenant, order.get("customer_id"));
        String policy = policy(tenant);
        var out = new LinkedHashMap<String, Object>();
        out.put("policy", policy);
        var x = exposure(tenant, customer, null, BigDecimal.ZERO);
        out.put("open_orders", x.openOrders());
        out.put("exposure", x.total());
        out.put("on_hold", x.onHold());
        out.put("hold_level", x.holdLevel());
        out.putAll(step(tenant, customer, order, policy));
        return out;
    }

    /** The order's next credit-checked step, whether the policy blocks it now, and the overrides of the order. */
    private Map<String, Object> step(
            String tenant, Map<String, Object> customer, Map<String, Object> order, String policy) {
        String status = str(order, "status");
        String stage = status.equals("DRAFT")
                ? CONFIRM
                : Set.of("CONFIRMED", "PARTIAL").contains(status) ? DISPATCH : null;
        var overrides = s.list("""
                SELECT o.id,o.stage,o.reason,o.exposure,o.credit_limit,o.on_hold,o.approved_at,u.name AS approved_by
                FROM sales_credit_overrides o JOIN users u ON u.id=o.approved_by
                WHERE o.tenant_id=? AND in_company(o.company_id) AND o.sales_order_id=? ORDER BY o.approved_at""", tenant, order.get("id"));
        boolean overridden = stage != null && overrides.stream().anyMatch(o -> stage.equals(o.get("stage")));
        boolean blocked = false;
        if (stage != null && blocks(policy, stage) && !overridden) {
            var x = stage.equals(CONFIRM)
                    ? exposure(tenant, customer, str(order, "id"), dec(order.get("total")))
                    : exposure(tenant, customer, null, BigDecimal.ZERO);
            blocked = x.blocked();
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("next_stage", stage);
        out.put("blocked", blocked);
        out.put("overridden", overridden);
        out.put("overrides", overrides);
        return out;
    }

    static String label(String policy) {
        return switch (policy) {
            case BLOCK_CONFIRM -> "block confirmation";
            case BLOCK_DISPATCH -> "block confirmation and dispatch";
            default -> "warn only";
        };
    }

    private static String amount(BigDecimal value) {
        return "Rs. " + String.format(Locale.ROOT, "%,.2f", value.setScale(2, RoundingMode.HALF_UP));
    }
}
