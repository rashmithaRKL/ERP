package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.wholesale.WholesaleCommands;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * V132 wholesale on the till fixture: a price list with a quantity break prices the order; the credit limit holds an
 * order that would go over it until finance overrides it with a reason (and the shop confirms), whatever the workspace's
 * credit policy; the warehouse delivers the whole order from the branch's stock under one delivery note; finance
 * invoices it through receivables (posted, due after the customer's terms) and the statement shows it; a standing order
 * makes one order per delivery day and books the daily job.
 */
class WholesaleTest extends PosTestSupport {
    String branch;
    String customer;
    String list;
    Actor storeman;

    @BeforeEach
    void wholesale() throws Exception {
        storeman = createUser(t.id(), "WAREHOUSE");
        branch = str(list(get(admin, "/api/branches"), "branches").getFirst(), "id");
        customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type,payment_days,credit_limit) VALUES(?,?,'Sunrise Supermarket','CUSTOMER',30,1000)",
                customer,
                t.id());
        list = str(
                ok(
                        manager,
                        "/api/wholesale/price-lists",
                        new WholesaleCommands.PriceList(
                                "MARKET",
                                "Supermarket",
                                true,
                                List.of(
                                        new WholesaleCommands.PriceLine(bottle, bd("1"), bd("25.00")),
                                        new WholesaleCommands.PriceLine(bottle, bd("50"), bd("22.00"))))),
                "id");
        // A cashier does not set up wholesale.
        command(cashier, "/api/wholesale/customers", customerCommand()).andExpect(status().isForbidden());
        ok(manager, "/api/wholesale/customers", customerCommand());
    }

    private WholesaleCommands.Customer customerCommand() {
        return new WholesaleCommands.Customer(customer, list, branch, "Goods entrance", null, true);
    }

    @Test
    void anOrderOverTheLimitWaitsForAnOverrideThenIsDeliveredAndInvoiced() throws Exception {
        lot(bottle, "100", "12", Store.today().plusDays(30));
        String today = Store.today().toString();
        // 60 bottles at the 50+ break: Rs. 1,320, over the Rs. 1,000 limit (the workspace policy only warns).
        var placed = ok(
                manager,
                "/api/wholesale/orders",
                new WholesaleCommands.Order(
                        customer, today, "PO-1", null, List.of(new WholesaleCommands.Line(bottle, bd("60")))));
        assertThat(placed).containsEntry("status", "HELD");
        assertThat(dec(placed.get("total"))).isEqualByComparingTo("1320.00");
        String id = str(placed, "id");
        // 60 is past the 50+ break.
        var detail = get(manager, "/api/wholesale/orders/" + id);
        assertThat(list(detail, "lines"))
                .singleElement()
                .satisfies(l -> assertThat(dec(l.get("unit_price"))).isEqualByComparingTo("22.00"));

        // The shop cannot confirm it, nor deliver it; only finance or an administrator overrides.
        command(manager, "/api/wholesale/orders/" + id + "/confirm", Map.of())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CREDIT_BLOCKED"));
        command(storeman, "/api/wholesale/orders/" + id + "/deliver", Map.of()).andExpect(status().isConflict());
        command(manager, "/api/wholesale/orders/" + id + "/override", new WholesaleCommands.Override("Paid cash"))
                .andExpect(status().isForbidden());
        ok(
                finance,
                "/api/wholesale/orders/" + id + "/override",
                new WholesaleCommands.Override("Owner agreed: cheque collected on delivery"));
        assertThat(get(manager, "/api/wholesale/orders/" + id))
                .containsEntry("status", "HELD")
                .containsEntry("override_reason", "Owner agreed: cheque collected on delivery");
        assertThat(ok(manager, "/api/wholesale/orders/" + id + "/confirm", Map.of()))
                .containsEntry("status", "OPEN");

        // The warehouse delivers everything from the branch's stock under one delivery note.
        command(manager, "/api/wholesale/orders/" + id + "/deliver", Map.of()).andExpect(status().isForbidden());
        var delivered = ok(storeman, "/api/wholesale/orders/" + id + "/deliver", Map.of());
        String note = str(delivered, "deliveryNote");
        assertThat(note).startsWith("DN-");
        assertThat(rows(
                        "SELECT DISTINCT reference FROM deliveries WHERE tenant_id=? AND sales_order_id=?",
                        t.id(),
                        str(placed, "salesOrderId")))
                .extracting(r -> r.get("reference"))
                .containsExactly(note);
        var printed = get(storeman, "/api/wholesale/orders/" + id);
        assertThat(printed).containsEntry("status", "DELIVERED").containsEntry("delivery_note", note);
        assertThat(list(printed, "deliveries")).isNotEmpty();

        // Finance invoices it: posted, due after the customer's 30 days.
        command(manager, "/api/wholesale/orders/" + id + "/invoice", new WholesaleCommands.Invoice(null))
                .andExpect(status().isForbidden());
        var invoiced = ok(finance, "/api/wholesale/orders/" + id + "/invoice", new WholesaleCommands.Invoice(today));
        String invoice = str(invoiced, "invoiceId");
        var row = row(
                "SELECT status,due_date,customer_reference FROM customer_invoices WHERE tenant_id=? AND id=?",
                t.id(),
                invoice);
        assertThat(row).containsEntry("status", "POSTED").containsEntry("customer_reference", note);
        assertThat(LocalDate.parse(String.valueOf(row.get("due_date"))))
                .isEqualTo(Store.today().plusDays(30));
        assertThat(get(finance, "/api/wholesale/orders/" + id)).containsEntry("status", "INVOICED");
        var statement = get(finance, "/api/wholesale/customers/" + customer + "/statement");
        assertThat(statement.toString()).contains(str(invoiced, "invoiceNumber"));
        // Invoicing twice is refused.
        command(finance, "/api/wholesale/orders/" + id + "/invoice", new WholesaleCommands.Invoice(today))
                .andExpect(status().isConflict());
        trialBalanceBalances();
    }

    @Test
    void anAdministratorsOverrideConfirmsAndAnOrderWithinTheLimitGoesStraightThrough() throws Exception {
        String today = Store.today().toString();
        var small = ok(
                manager,
                "/api/wholesale/orders",
                new WholesaleCommands.Order(
                        customer, today, null, null, List.of(new WholesaleCommands.Line(bottle, bd("10")))));
        assertThat(small).containsEntry("status", "OPEN");
        assertThat(dec(small.get("total"))).isEqualByComparingTo("250.00");
        var big = ok(
                manager,
                "/api/wholesale/orders",
                new WholesaleCommands.Order(
                        customer, today, null, null, List.of(new WholesaleCommands.Line(bottle, bd("40")))));
        assertThat(big).containsEntry("status", "HELD");
        assertThat(ok(
                        admin,
                        "/api/wholesale/orders/" + str(big, "id") + "/override",
                        new WholesaleCommands.Override("Regular customer, limit review next week")))
                .containsEntry("status", "OPEN");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='WHOLESALE_CREDIT_OVERRIDE'",
                        t.id()))
                .isEqualTo(1);
        // A product off the price list falls back to the till price; one with no price at all is refused.
        var fallback = ok(
                manager,
                "/api/wholesale/orders",
                new WholesaleCommands.Order(
                        customer,
                        Store.today().plusDays(1).toString(),
                        null,
                        null,
                        List.of(new WholesaleCommands.Line(cap, bd("4")))));
        assertThat(dec(fallback.get("total"))).isEqualByComparingTo("20.00");
        String unpriced = item("FG-X", "Unpriced", "FINISHED_GOOD", "pcs", "1");
        command(
                        manager,
                        "/api/wholesale/orders",
                        new WholesaleCommands.Order(
                                customer, today, null, null, List.of(new WholesaleCommands.Line(unpriced, bd("1")))))
                .andExpect(status().isConflict());
        // Cancelling an open order cancels its sales order.
        ok(
                manager,
                "/api/wholesale/orders/" + str(small, "id") + "/cancel",
                new WholesaleCommands.Cancel("Customer changed the order"));
        assertThat(row(
                        "SELECT status FROM sales_orders WHERE tenant_id=? AND id=?",
                        t.id(),
                        str(small, "salesOrderId")))
                .containsEntry("status", "CANCELLED");
    }

    @Test
    void aStandingOrderMakesOneOrderPerDeliveryDayAndBooksTheDailyJob() throws Exception {
        LocalDate tomorrow = Store.today().plusDays(1);
        int weekday = tomorrow.getDayOfWeek().getValue();
        var standing = ok(
                manager,
                "/api/wholesale/standing-orders",
                new WholesaleCommands.StandingOrder(
                        customer,
                        List.of(weekday),
                        Store.today().toString(),
                        null,
                        "Every week",
                        true,
                        List.of(new WholesaleCommands.Line(bottle, bd("30")))));
        assertThat(str(standing, "number")).startsWith("STO-");
        assertThat(count(
                        "SELECT COUNT(*) FROM background_jobs WHERE tenant_id=? AND kind='WHOLESALE_STANDING_ORDERS'",
                        t.id()))
                .isEqualTo(1);
        var run = ok(manager, "/api/wholesale/standing-orders/run", new WholesaleCommands.Run(tomorrow.toString()));
        assertThat(list(run, "orders")).hasSize(1);
        // The day is made once; a day the standing order does not deliver makes nothing.
        assertThat(list(
                        ok(
                                manager,
                                "/api/wholesale/standing-orders/run",
                                new WholesaleCommands.Run(tomorrow.toString())),
                        "orders"))
                .isEmpty();
        assertThat(list(
                        ok(
                                manager,
                                "/api/wholesale/standing-orders/run",
                                new WholesaleCommands.Run(tomorrow.plusDays(1).toString())),
                        "orders"))
                .isEmpty();
        var orders = get(manager, "/api/wholesale");
        assertThat(list(orders, "standing_orders"))
                .singleElement()
                .satisfies(o -> assertThat(o).containsEntry("weekdays", List.of(weekday)));
        assertThat(count(
                        "SELECT COUNT(*) FROM wholesale_orders WHERE tenant_id=? AND delivery_date=? AND standing_order_id=?",
                        t.id(),
                        tomorrow,
                        str(standing, "id")))
                .isEqualTo(1);
        // Another workspace sees none of it.
        var stranger = createUser(createTenant("Other shop").id(), "SALES");
        query(stranger, "/api/wholesale/standing-orders")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }
}
