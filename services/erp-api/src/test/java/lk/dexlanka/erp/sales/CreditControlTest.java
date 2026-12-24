package lk.dexlanka.erp.sales;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.ErrorResponseException;

/**
 * EP-1c credit control: the tenant policy (WARN by default, set by ADMIN), the exposure (open receivables + confirmed
 * undelivered orders + the order being confirmed, dunning hold counting as over the limit), enforcement at
 * confirmation, at the legacy single-item sale and at dispatch, FINANCE/ADMIN overrides with a reason, and serialized
 * confirmations.
 */
class CreditControlTest extends SalesFixture {
    @Autowired
    CreditControl credit;

    Actor finance;

    @BeforeEach
    void creditFixture() {
        finance = createUser(t, "FINANCE");
        limit("1000");
    }

    void limit(String amount) {
        update(
                "UPDATE partners SET credit_limit=? WHERE tenant_id=? AND id=?",
                amount == null ? null : bd(amount),
                t,
                customer);
    }

    void policy(String policy) throws Exception {
        command(admin, "/api/sales/credit-policy", new CreditCommands.Policy(policy))
                .andExpect(status().isOk());
    }

    ResultActions confirm(String so) throws Exception {
        return command(salesRep, "/api/sales/orders/" + so + "/confirm", null);
    }

    ResultActions dispatchHttp(String so, String reference, String lot, String quantity) throws Exception {
        return command(
                warehouse,
                "/api/sales/orders/" + so + "/lines/" + lineId(so, 1) + "/dispatch",
                new SalesCommands.DispatchLine(reference, List.of(new SalesCommands.Allocation(lot, bd(quantity)))));
    }

    ResultActions override(Actor who, String so, String reason) throws Exception {
        return command(who, "/api/sales/orders/" + so + "/credit-override", new CreditCommands.OverrideReason(reason));
    }

    BigDecimal total(String so) {
        return dec(header(so).get("total"));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> creditOf(Map<String, Object> m) {
        return (Map<String, Object>) m.get("credit");
    }

    /** A dunning credit hold on the customer (the letter it came from is not part of these tests). */
    void hold(String level) {
        withTriggersOff(db -> {
            db.update(
                    "INSERT INTO dunning_holds(id,tenant_id,customer_id,letter_id,level_no,level_name,placed_by) VALUES(?,?,?,?,3,?,?)",
                    id(),
                    t,
                    customer,
                    id(),
                    level,
                    admin.id());
        });
    }

    void liftHold() {
        withTriggersOff(db -> {
            db.update(
                    "UPDATE dunning_holds SET lifted_at=now(),lifted_by=?,lift_reason='Paid in full today' WHERE tenant_id=? AND lifted_at IS NULL",
                    admin.id(),
                    t);
        });
    }

    @Test
    void theDefaultPolicyOnlyWarnsAsBefore() throws Exception {
        assertThat(json(query(admin, "/api/sales/credit-policy").andExpect(status().isOk())))
                .containsEntry("policy", "WARN")
                .containsEntry("customized", false);
        // EP-1a: the policy is read on Administration → Approval policies (ADMIN); sales orders carry their own.
        query(salesRep, "/api/sales/credit-policy").andExpect(status().isForbidden());
        String so = draft(line(bottle, "15", "100", null));
        var confirmed = json(confirm(so).andExpect(status().isOk()));
        assertThat(confirmed).containsEntry("status", "CONFIRMED");
        assertThat(String.valueOf(confirmed.get("warnings"))).contains("Credit limit exceeded");
        dispatchHttp(so, "DN-WARN", finishedLot(bottle, "15", "10"), "15").andExpect(status().isOk());
        assertThat(header(so)).containsEntry("status", "DELIVERED");
        assertThat(count("SELECT COUNT(*) FROM sales_credit_overrides WHERE tenant_id=?", t))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action LIKE 'CREDIT_%'", t))
                .isZero();
        // No override is needed while the policy only warns.
        override(finance, draft(line(bottle, "20", "100", null)), "Customer pays on delivery")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("The credit policy (warn only) does not block confirmation; no override is needed"));
    }

    @Test
    void onlyAnAdministratorSetsThePolicy() throws Exception {
        var body = new CreditCommands.Policy("BLOCK_CONFIRM");
        for (Actor who : List.of(finance, salesRep, planner, warehouse, viewer))
            command(who, "/api/sales/credit-policy", body).andExpect(status().isForbidden());
        command(admin, "/api/sales/credit-policy", new CreditCommands.Policy("STRICT"))
                .andExpect(status().isBadRequest());
        String key = id();
        command(admin, "/api/sales/credit-policy", body, key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policy").value("BLOCK_CONFIRM"))
                .andExpect(jsonPath("$.customized").value(true))
                .andExpect(jsonPath("$.updatedBy").value(admin.name()));
        command(admin, "/api/sales/credit-policy", body, key).andExpect(status().isOk());
        command(admin, "/api/sales/credit-policy", new CreditCommands.Policy("BLOCK_DISPATCH"))
                .andExpect(status().isOk());
        assertThat(rows(
                        "SELECT detail FROM audit_events WHERE tenant_id=? AND action='CREDIT_POLICY_CHANGED' ORDER BY created_at",
                        t))
                .extracting(r -> r.get("detail"))
                .containsExactly(
                        "Credit policy warn only → block confirmation",
                        "Credit policy block confirmation → block confirmation and dispatch");
        assertThat(json(query(admin, "/api/sales/credit-policy").andExpect(status().isOk())))
                .containsEntry("policy", "BLOCK_DISPATCH");
        query(viewer, "/api/sales/credit-policy").andExpect(status().isForbidden());
        var stranger = createUser(createTenant("Other credit").id(), "ADMIN");
        assertThat(json(query(stranger, "/api/sales/credit-policy").andExpect(status().isOk())))
                .containsEntry("policy", "WARN");
    }

    @Test
    void blockConfirmRefusesConfirmationAndTheLegacySaleOverTheLimit() throws Exception {
        policy("BLOCK_CONFIRM");
        String first = draft(line(bottle, "6", "100", null));
        confirm(first).andExpect(status().isOk());
        BigDecimal firstTotal = total(first);

        // Exposure counts the confirmed, undelivered order and the order being confirmed.
        String second = draft(line(bottle, "5", "100", null));
        var refused = json(confirm(second)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CREDIT_BLOCKED"))
                .andExpect(jsonPath("$.stage").value("CONFIRM"))
                .andExpect(jsonPath("$.policy").value("BLOCK_CONFIRM"))
                .andExpect(jsonPath("$.detail").value(startsWith("Credit limit exceeded for Customer Co: exposure ")))
                .andExpect(jsonPath("$.detail")
                        .value(endsWith(". The credit policy (block confirmation) blocks confirmation. Finance or an"
                                + " administrator can approve a credit override for this order."))));
        var x = creditOf(refused);
        assertThat(dec(x.get("open_orders"))).isEqualByComparingTo(firstTotal);
        assertThat(dec(x.get("receivables"))).isZero();
        assertThat(dec(x.get("exposure"))).isEqualByComparingTo(firstTotal.add(total(second)));
        assertThat(x).containsEntry("over_limit", true).containsEntry("on_hold", false);
        assertThat(header(second)).containsEntry("status", "DRAFT");

        // Dispatched, the first order moves from open orders to open receivables: still over the limit.
        dispatchHttp(first, "DN-1", finishedLot(bottle, "6", "10"), "6").andExpect(status().isOk());
        var after = creditOf(json(confirm(second).andExpect(status().isConflict())));
        assertThat(dec(after.get("receivables"))).isEqualByComparingTo(firstTotal);
        assertThat(dec(after.get("open_orders"))).isZero();

        // The legacy single-item sale confirms in one call: refused, and nothing of it remains.
        long orders = count("SELECT COUNT(*) FROM sales_orders WHERE tenant_id=?", t);
        command(
                        salesRep,
                        "/api/sales",
                        new SalesCommands.Sale(
                                customer,
                                bottle,
                                bd("5"),
                                bd("100"),
                                LocalDate.now().toString()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CREDIT_BLOCKED"))
                .andExpect(jsonPath("$.detail")
                        .value(endsWith("Create the order as a draft so that finance or an administrator can approve"
                                + " a credit override.")));
        assertThat(count("SELECT COUNT(*) FROM sales_orders WHERE tenant_id=?", t))
                .isEqualTo(orders);

        // Within the limit again, both confirm; BLOCK_CONFIRM never blocks a dispatch.
        limit("5000");
        confirm(second).andExpect(status().isOk());
        command(
                        salesRep,
                        "/api/sales",
                        new SalesCommands.Sale(
                                customer,
                                bottle,
                                bd("1"),
                                bd("100"),
                                LocalDate.now().toString()))
                .andExpect(status().isOk());
        limit("1");
        dispatchHttp(second, "DN-2", finishedLot(bottle, "5", "10"), "5").andExpect(status().isOk());
    }

    @Test
    void financeOverridesOneBlockedStepWithAReasonAndBlockDispatchChecksDispatch() throws Exception {
        policy("BLOCK_DISPATCH");
        String small = draft(line(bottle, "1", "100", null));
        override(finance, small, "Customer pays on delivery")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Customer Co is within the credit limit and not on credit hold; no override is needed"));

        String so = draft(line(bottle, "12", "100", null));
        confirm(so)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.stage").value("CONFIRM"));
        var drawer = creditOf(json(query(salesRep, "/api/sales/orders/" + so).andExpect(status().isOk())));
        assertThat(drawer)
                .containsEntry("policy", "BLOCK_DISPATCH")
                .containsEntry("next_stage", "CONFIRM")
                .containsEntry("blocked", true)
                .containsEntry("overridden", false);

        override(salesRep, so, "Customer pays on delivery").andExpect(status().isForbidden());
        override(planner, so, "Customer pays on delivery").andExpect(status().isForbidden());
        override(finance, so, "ok").andExpect(status().isBadRequest());
        String key = id();
        var approved = json(command(
                        finance,
                        "/api/sales/orders/" + so + "/credit-override",
                        new CreditCommands.OverrideReason("Customer pays half in advance"),
                        key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stage").value("CONFIRM"))
                .andExpect(jsonPath("$.onHold").value(false)));
        assertThat(json(command(
                                finance,
                                "/api/sales/orders/" + so + "/credit-override",
                                new CreditCommands.OverrideReason("Customer pays half in advance"),
                                key)
                        .andExpect(status().isOk())))
                .containsEntry("id", approved.get("id"));
        override(admin, so, "A second approval")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("was already approved")));
        String number = str(header(so), "number");
        assertThat(rows(
                        "SELECT reference,detail FROM audit_events WHERE tenant_id=? AND action='CREDIT_OVERRIDE_APPROVED'",
                        t))
                .singleElement()
                .satisfies(r -> assertThat(r)
                        .containsEntry("reference", number)
                        .containsEntry(
                                "detail",
                                "Credit override for the confirmation of " + number
                                        + " for Customer Co: exposure Rs. 1,200.00, limit Rs. 1,000.00 · Customer"
                                        + " pays half in advance"));

        confirm(so).andExpect(status().isOk());
        assertThat(str(
                        row(
                                "SELECT detail FROM audit_events WHERE tenant_id=? AND action='SALE_CONFIRMED' AND reference=?",
                                t,
                                number),
                        "detail"))
                .endsWith(" · credit override by " + finance.name());

        // The confirmation override does not cover dispatch; both dispatch routes are refused.
        String lot = finishedLot(bottle, "12", "10");
        dispatchHttp(so, "DN-BLOCKED", lot, "12")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.stage").value("DISPATCH"))
                .andExpect(jsonPath("$.detail").value(containsString("blocks dispatch")));
        command(warehouse, "/api/sales/" + so + "/dispatch", new SalesCommands.Dispatch(lot, bd("12"), "DN-LEGACY"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.stage").value("DISPATCH"));
        assertThat(stock(lot)).isEqualByComparingTo("12");

        override(admin, so, "Goods are needed for the customer's launch")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stage").value("DISPATCH"));
        dispatchHttp(so, "DN-OK", lot, "12").andExpect(status().isOk());
        assertThat(str(
                        row(
                                "SELECT detail FROM audit_events WHERE tenant_id=? AND action='DISPATCH_POSTED' AND reference=?",
                                t,
                                number),
                        "detail"))
                .endsWith(" · credit override by " + admin.name());
        assertThat(rows(
                        "SELECT stage,approved_by,policy FROM sales_credit_overrides WHERE tenant_id=? AND sales_order_id=? ORDER BY approved_at",
                        t,
                        so))
                .extracting(r -> r.get("stage") + "/" + r.get("approved_by") + "/" + r.get("policy"))
                .containsExactly(
                        "CONFIRM/" + finance.id() + "/BLOCK_DISPATCH", "DISPATCH/" + admin.id() + "/BLOCK_DISPATCH");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='CREDIT_OVERRIDE_APPROVED'", t))
                .isEqualTo(2);
        // Overrides are history: never edited or deleted.
        assertThat(org.assertj.core.api.Assertions.catchThrowable(
                        () -> update("UPDATE sales_credit_overrides SET reason='Changed later' WHERE tenant_id=?", t)))
                .isNotNull();
        assertThat(org.assertj.core.api.Assertions.catchThrowable(
                        () -> update("DELETE FROM sales_credit_overrides WHERE tenant_id=?", t)))
                .isNotNull();
    }

    @Test
    void aDunningCreditHoldCountsAsOverTheLimit() throws Exception {
        policy("BLOCK_CONFIRM");
        limit(null);
        hold("Final");
        String so = draft(line(bottle, "1", "10", null));
        var refused = json(confirm(so)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("Customer Co is on dunning credit hold (Final). The credit policy (block confirmation)"
                                + " blocks confirmation. Finance or an administrator can approve a credit override for"
                                + " this order.")));
        assertThat(creditOf(refused))
                .containsEntry("on_hold", true)
                .containsEntry("hold_level", "Final")
                .containsEntry("over_limit", false);
        var view =
                json(query(salesRep, "/api/sales/credit/customers/" + customer).andExpect(status().isOk()));
        assertThat(view).containsEntry("policy", "BLOCK_CONFIRM").containsEntry("on_hold", true);
        @SuppressWarnings("unchecked")
        var orders = (List<Map<String, Object>>) view.get("orders");
        assertThat(orders)
                .singleElement()
                .satisfies(o -> assertThat(o)
                        .containsEntry("id", so)
                        .containsEntry("next_stage", "CONFIRM")
                        .containsEntry("blocked", true));
        query(viewer, "/api/sales/credit/customers/" + customer).andExpect(status().isForbidden());

        liftHold();
        confirm(so).andExpect(status().isOk());
    }

    @Test
    void concurrentConfirmationsCannotTogetherPassTheLimit() throws Exception {
        policy("BLOCK_CONFIRM");
        String a = draft(line(bottle, "6", "100", null));
        String b = draft(line(bottle, "6", "100", null));
        var pool = Executors.newFixedThreadPool(2);
        var gate = new CountDownLatch(1);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (String so : List.of(a, b))
                results.add(pool.submit(() -> {
                    gate.await();
                    try {
                        sales.confirm(salesRep, so, id());
                        return true;
                    } catch (ErrorResponseException e) {
                        return false;
                    }
                }));
            gate.countDown();
            int wins = 0;
            for (var r : results) if (r.get(30, TimeUnit.SECONDS)) wins++;
            assertThat(wins).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM sales_orders WHERE tenant_id=? AND status='CONFIRMED'", t))
                .isEqualTo(1);
        assertThat(TenantContext.call(
                                t,
                                () -> credit.exposure(
                                        t, row("SELECT * FROM partners WHERE id=?", customer), null, BigDecimal.ZERO))
                        .total())
                .isEqualByComparingTo("600");
        // MB-1c: without a workspace context the exposure is not read as zero: it fails closed.
        var partner = row("SELECT * FROM partners WHERE id=?", customer);
        assertThatThrownBy(() -> credit.exposure(t, partner, null, BigDecimal.ZERO))
                .hasStackTraceContaining("No workspace context");
    }
}
