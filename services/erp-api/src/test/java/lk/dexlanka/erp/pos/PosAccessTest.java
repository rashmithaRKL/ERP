package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;

/**
 * V84 access: a cashier sells only on assigned registers and reads only their own sessions and receipts; FINANCE reads
 * the reports and receipts with cost and margin but never sells or sets up; SALES manages without seeing cost; the
 * state key is for the back office; registers outside a warehouse-scoped user's warehouses do not exist for them; a
 * plan without the POS module refuses every route.
 */
class PosAccessTest extends PosTestSupport {
    @Autowired
    PosQuery posQuery;

    @Test
    void aCashierReadsOnlyTheirOwnSessionsAndReceipts() throws Exception {
        lot(bottle, "100", "12", null);
        var mine = sale(sell(cart(null, line(bottle, "1")), x -> List.of(cash(x.toPlainString()))));
        Actor other = createUser(t.id(), "CASHIER");
        String second = str(ok(manager, "/api/pos/registers", registerCommand("R2", "R2", true)), "id");
        ok(manager, "/api/pos/registers/" + second + "/cashiers", new PosCommands.Cashiers(List.of(other.id())));
        // Not assigned to FC: the register does not exist for this cashier.
        command(other, "/api/pos/sessions", new PosCommands.OpenSession(register, bd("0"), null))
                .andExpect(status().isNotFound());
        String otherSession = open(other, second);
        var otherCart = cart(null, line(bottle, "2"));
        BigDecimal otherTotal = dec(
                ok(other, "/api/pos/registers/" + second + "/quote", otherCart).get("total_amount"));
        var theirs = sale(ok(
                other,
                "/api/pos/sales",
                new PosCommands.Complete(
                        otherSession, otherCart, List.of(cash(otherTotal.toPlainString())), otherTotal, null, null)));

        assertThat(list(get(cashier, "/api/pos/sales?limit=25"), "items"))
                .extracting(x -> x.get("id"))
                .containsExactly(mine.get("id"));
        assertThat(list(get(cashier, "/api/pos/sessions?limit=25"), "items"))
                .extracting(x -> x.get("id"))
                .containsExactly(session);
        query(cashier, "/api/pos/sales/" + theirs.get("id")).andExpect(status().isNotFound());
        query(cashier, "/api/pos/sessions/" + otherSession).andExpect(status().isNotFound());
        query(cashier, "/api/pos/lookup?number=" + theirs.get("number")).andExpect(status().isNotFound());
        command(cashier, "/api/pos/sales/" + theirs.get("id") + "/reprint", new PosCommands.Reprint(null))
                .andExpect(status().isNotFound());
        // The manager sees both.
        assertThat(list(get(manager, "/api/pos/sales?limit=25"), "items")).hasSize(2);
        // Cashiers do not set up.
        command(cashier, "/api/pos/registers", registerCommand("R3", "R3", true))
                .andExpect(status().isForbidden());
        command(
                        cashier,
                        "/api/pos/prices",
                        new PosCommands.PriceEntry(
                                "ITEM",
                                bottle,
                                "pcs",
                                null,
                                null,
                                null,
                                bd("1.00"),
                                false,
                                null,
                                null,
                                vat,
                                null,
                                java.time.LocalDate.now().toString(),
                                null))
                .andExpect(status().isForbidden());
        command(cashier, "/api/pos/pin", new PosCommands.Pin("482917")).andExpect(status().isForbidden());
        // The named-customer picker lists customers only, for the roles that sell.
        String supplier = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Till Supplier Ltd','SUPPLIER')",
                supplier,
                t.id());
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Till Customer Ltd','CUSTOMER')",
                customer,
                t.id());
        assertThat(list(get(cashier, "/api/pos/customers?q=till"), "items"))
                .extracting(x -> x.get("id"))
                .containsExactly(customer);
        query(finance, "/api/pos/customers?q=till").andExpect(status().isForbidden());
        // Their receipt shows selling prices, never cost.
        var receipt = get(cashier, "/api/pos/sales/" + mine.get("id"));
        assertThat(list(receipt, "lines").getFirst()).containsKey("unit_price").doesNotContainKey("cost_amount");
    }

    @Test
    void financeReadsReportsWithCostButNeverSellsAndSalesManagesWithoutCost() throws Exception {
        lot(bottle, "100", "12", null);
        sell(cart(null, line(bottle, "5")), x -> List.of(cash(x.toPlainString())));
        var financeList = list(get(finance, "/api/pos/sales?limit=25"), "items");
        assertThat(financeList.getFirst()).containsKeys("cost_amount", "margin_amount");
        var salesList = list(get(manager, "/api/pos/sales?limit=25"), "items");
        assertThat(salesList.getFirst()).doesNotContainKeys("cost_amount", "margin_amount");

        var report = get(finance, "/api/pos/reports/summary");
        assertThat(list(report, "days").getFirst()).containsKey("margin_amount");
        assertThat(list(get(manager, "/api/pos/reports/summary"), "days").getFirst())
                .doesNotContainKeys("cost_amount", "margin_amount");
        String financeCsv = query(finance, "/api/pos/export/report")
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(financeCsv).contains("Net sales,Cost,Margin");
        String salesCsv = query(manager, "/api/pos/export/sales")
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(salesCsv).contains("Receipt,Business date").doesNotContain("Cost");

        command(finance, "/api/pos/sessions", new PosCommands.OpenSession(register, bd("0"), null))
                .andExpect(status().isForbidden());
        command(
                        finance,
                        "/api/pos/sales",
                        new PosCommands.Complete(
                                session, cart(null, line(bottle, "1")), List.of(cash("30")), bd("30"), null, null))
                .andExpect(status().isForbidden());
        command(finance, "/api/pos/registers", registerCommand("R4", "R4", true))
                .andExpect(status().isForbidden());
        query(finance, "/api/pos/till").andExpect(status().isForbidden());

        // The state key: small attention counts for the back office only.
        query(manager, "/api/state?days=14")
                .andExpect(jsonPath("$.pos.open_sessions").value(1))
                .andExpect(jsonPath("$.pos.receipts_today").value(1));
        query(cashier, "/api/state?days=14")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pos").doesNotExist());
    }

    @Test
    void registersOutsideAScopedUsersWarehousesDoNotExistForThem() throws Exception {
        Actor scoped = createUser(t.id(), "SALES");
        update("UPDATE users SET warehouse_scoped=true WHERE tenant_id=? AND id=?", t.id(), scoped.id());
        update(
                "INSERT INTO user_warehouse_grants(tenant_id,user_id,warehouse_id) VALUES(?,?,?)",
                t.id(),
                scoped.id(),
                t.rawWarehouse());
        // The service hides the finished-goods register (defence in depth) ...
        assertThat(list(posQuery.till(scoped, null), "registers")).isEmpty();
        assertThatThrownBy(() -> posQuery.till(scoped, register)).isInstanceOf(ResponseStatusException.class);
        assertThat(list(posQuery.registers(scoped), "items")).isEmpty();
        // ... and today a warehouse-scoped session reaches no POS route at all (the scoped workspace has no till).
        query(scoped, "/api/pos/till")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WAREHOUSE_SCOPE_REQUIRED"));
    }

    @Test
    void aPlanWithoutThePosModuleRefusesEveryRoute() throws Exception {
        String plan = "plan-" + id();
        update(
                "INSERT INTO subscription_plans(id,code,name,modules) VALUES(?,?,'Sales only',ARRAY['SALES_PROCUREMENT']::text[])",
                plan,
                "POS_" + id().substring(0, 8).toUpperCase(Locale.ROOT));
        update("""
                INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,reason)
                VALUES(?,?,?,platform_business_date(),'Sales plan')""", id(), t.id(), plan);
        query(cashier, "/api/pos/till")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
        command(
                        cashier,
                        "/api/pos/sessions/" + session + "/cash",
                        new PosCommands.CashMovement("NO_SALE", bd("0"), null, "Change", null))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
        query(admin, "/api/state?days=14")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pos").doesNotExist());
        // The STANDARD plan includes the module.
        assertThat(
                        count(
                                "SELECT COUNT(*) FROM subscription_plans WHERE system AND code='STANDARD' AND 'POS'=ANY(modules)"))
                .isEqualTo(1);
    }
}
