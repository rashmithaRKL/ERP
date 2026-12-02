package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.sales.SalesCommands;
import org.junit.jupiter.api.Test;

/**
 * Who may do what (FINANCE and ADMIN act, SALES reads and drafts, every other role is refused), another tenant's
 * documents (404, never data), the {@code receivables} state key, and the additive touches elsewhere: the credit-limit
 * warning on the real open balance, the partner directory's open balance and the sales order drawer's invoicing status.
 */
class ReceivablesAccessTest extends ReceivablesFixture {

    @Test
    void financeAndAdminActSalesReadsAndDraftsOthersAreRefused() throws Exception {
        String d = delivered(customer, "10", "100", "DN-ROLES");
        String inv = posted(customer, today, charge("Setup", "1", "100", null));
        String rct = str(receive(customer, today, "50", List.of()), "id");
        var reads = List.of(
                "/api/receivables/invoices",
                "/api/receivables/invoices/" + inv,
                "/api/receivables/uninvoiced?customerId=" + customer,
                "/api/receivables/credit-notes",
                "/api/receivables/receipts",
                "/api/receivables/receipts/" + rct,
                "/api/receivables/customers",
                "/api/receivables/customers/" + customer + "/open-items",
                "/api/receivables/customers/" + customer + "/statement",
                "/api/receivables/customers/" + customer + "/statement/export");
        for (var role : List.of("ADMIN", "FINANCE", "SALES")) {
            Actor who = createUser(t, role);
            for (var path : reads) query(who, path).andExpect(status().isOk());
        }
        for (var role : List.of("PLANNER", "WAREHOUSE", "OPERATOR", "QUALITY", "VIEWER", "MAINTENANCE")) {
            Actor who = createUser(t, role);
            for (var path : reads) query(who, path).andExpect(status().isForbidden());
            command(who, "/api/receivables/invoices", body(customer, today, dl(d)))
                    .andExpect(status().isForbidden());
            command(who, "/api/receivables/invoices/preview", body(customer, today, dl(d)))
                    .andExpect(status().isForbidden());
        }
        // SALES: drafts (create, edit, cancel) and previews, but no posting, credit notes or receipts.
        String draft = str(
                json(command(salesRep, "/api/receivables/invoices", body(customer, today, dl(d)))
                        .andExpect(status().isOk())),
                "id");
        // A preview for a new invoice sees the delivery as taken; the preview of the draft itself does not.
        command(salesRep, "/api/receivables/invoices/preview", body(customer, today, dl(d)))
                .andExpect(status().isConflict());
        command(salesRep, "/api/receivables/invoices/preview?invoiceId=" + draft, body(customer, today, dl(d)))
                .andExpect(status().isOk());
        command(salesRep, "/api/receivables/invoices/" + draft, body(customer, today, dl(d, "99")))
                .andExpect(status().isOk());
        command(salesRep, "/api/receivables/invoices/" + draft + "/post", null).andExpect(status().isForbidden());
        command(
                        salesRep,
                        "/api/receivables/receipts",
                        new ReceivablesCommands.Receipt(
                                customer, today.toString(), bd("1"), "CASH", null, null, null, null))
                .andExpect(status().isForbidden());
        command(
                        salesRep,
                        "/api/receivables/receipts/" + rct + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Not my job"))
                .andExpect(status().isForbidden());
        command(
                        salesRep,
                        "/api/receivables/receipts/" + rct + "/allocate",
                        new ReceivablesCommands.Apply(today.toString(), null))
                .andExpect(status().isForbidden());
        // ADMIN acts like FINANCE.
        command(admin, "/api/receivables/invoices/" + draft + "/post", null).andExpect(status().isOk());
        command(
                        admin,
                        "/api/receivables/receipts/" + rct + "/allocate",
                        new ReceivablesCommands.Apply(today.toString(), null))
                .andExpect(status().isOk());
        command(salesRep, "/api/receivables/invoices/" + draft + "/cancel", Map.of("reason", "Posted already"))
                .andExpect(status().isConflict());
    }

    @Test
    void anotherTenantsDocumentsAreNotFound() throws Exception {
        String d = delivered(customer, "10", "100", "DN-TENANT");
        String inv = posted(customer, today, dl(d));
        String rct = str(receive(customer, today, "50", List.of()), "id");
        var stranger = createTenant("Another company");
        Actor theirFinance = createUser(stranger.id(), "FINANCE");
        query(theirFinance, "/api/receivables/invoices/" + inv).andExpect(status().isNotFound());
        query(theirFinance, "/api/receivables/receipts/" + rct).andExpect(status().isNotFound());
        query(theirFinance, "/api/receivables/customers/" + customer + "/statement")
                .andExpect(status().isNotFound());
        query(theirFinance, "/api/receivables/customers/" + customer + "/open-items")
                .andExpect(status().isNotFound());
        command(theirFinance, "/api/receivables/invoices/" + inv + "/post", null)
                .andExpect(status().isNotFound());
        command(theirFinance, "/api/receivables/invoices", body(customer, today, dl(d)))
                .andExpect(status().isNotFound());
        command(
                        theirFinance,
                        "/api/receivables/receipts",
                        new ReceivablesCommands.Receipt(
                                customer, today.toString(), bd("1"), "CASH", null, null, null, null))
                .andExpect(status().isNotFound());
        command(
                        theirFinance,
                        "/api/receivables/credit-notes",
                        new ReceivablesCommands.CreditNote(inv, "RETURN", "x", today.toString(), "Not theirs", null))
                .andExpect(status().isNotFound());
        command(
                        theirFinance,
                        "/api/receivables/receipts/" + rct + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Not theirs"))
                .andExpect(status().isNotFound());
        // Their lists are empty.
        assertThat((List<?>)
                        json(query(theirFinance, "/api/receivables/invoices")).get("items"))
                .isEmpty();
        assertThat((List<?>) json(query(theirFinance, "/api/receivables/uninvoiced?customerId=" + customer))
                        .get("items"))
                .isEmpty();
        assertThat((List<?>)
                        json(query(theirFinance, "/api/receivables/customers")).get("items"))
                .isEmpty();
        assertThat(statusOf(inv)).isEqualTo("POSTED");
    }

    @Test
    @SuppressWarnings("unchecked")
    void stateKeyCountsOverdueInvoicesAndDeliveriesReadyToInvoice() throws Exception {
        String d = delivered(customer, "10", "100", "DN-STATE");
        delivered(other, "1", "100", "DN-STATE-2");
        String late = str(
                invoices.create(
                        finance,
                        new ReceivablesCommands.Invoice(
                                customer,
                                today.minusDays(40).toString(),
                                null,
                                null,
                                "",
                                List.of(charge("Old work", "1", "100", null))),
                        id()),
                "id");
        invoices.post(finance, late, id());
        draft(finance, customer, today, dl(d));

        var state = json(query(finance, "/api/state?days=14").andExpect(status().isOk()));
        var r = (Map<String, Object>) state.get("receivables");
        assertThat(r.get("overdue_invoices")).isEqualTo(1);
        assertThat(dec(r.get("overdue_amount"))).isEqualByComparingTo("118");
        assertThat(r.get("drafts")).isEqualTo(1);
        // The delivery on the draft is no longer "ready"; the other customer's delivery is.
        assertThat(r.get("ready_to_invoice")).isEqualTo(1);
        assertThat(r.get("ready_customers")).isEqualTo(1);
        assertThat((List<Map<String, Object>>) r.get("overdue"))
                .singleElement()
                .satisfies(row -> assertThat(row.get("days_overdue")).isEqualTo(10));
        assertThat(json(query(salesRep, "/api/state?days=14")).get("receivables"))
                .isNotNull();
        assertThat(json(query(admin, "/api/state?days=14")).get("receivables")).isNotNull();
        assertThat(json(query(planner, "/api/state?days=14"))).doesNotContainKey("receivables");
        assertThat(json(query(viewer, "/api/state?days=14"))).doesNotContainKey("receivables");
        // The overdue tab of the list agrees.
        var overdue = json(query(finance, "/api/receivables/invoices?status=overdue"));
        assertThat((List<?>) overdue.get("items")).hasSize(1);
        assertThat(((Map<String, Object>) overdue.get("counts")).get("draft")).isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void creditLimitDirectoryAndSalesDrawerUseTheReceivables() throws Exception {
        update("UPDATE partners SET credit_limit=2000 WHERE tenant_id=? AND id=?", t, customer);
        String so = order(customer, line(bottle, "10", "100"));
        String d = deliver(so, 1, "10", "DN-LIMIT");
        // Before invoicing the open balance is the delivered net (the V3 figure).
        assertThat(openBalance(customer)).isEqualByComparingTo("1000");
        String inv = posted(customer, today, dl(d));
        assertThat(openBalance(customer)).isEqualByComparingTo("1180");

        // 1,180 open + 900 on this order is above the 2,000 limit.
        String next = str(
                sales.create(
                        salesRep,
                        new lk.dexlanka.erp.sales.SalesCommands.Order(
                                customer, "PO-2", today.plusDays(5).toString(), "", List.of(line(bottle, "9", "100"))),
                        id()),
                "id");
        var warned = sales.confirm(salesRep, next, id());
        assertThat((List<String>) warned.get("warnings"))
                .singleElement()
                .asString()
                .contains("Credit limit exceeded", "Rs. 1,180.00", "Rs. 900.00", "Rs. 2,000.00");
        // After the customer pays, the same order value no longer warns.
        receive(customer, today, "1180", null);
        assertThat(openBalance(customer)).isZero();
        String third = str(
                sales.create(
                        salesRep,
                        new SalesCommands.Order(
                                customer, "PO-3", today.plusDays(5).toString(), "", List.of(line(bottle, "9", "100"))),
                        id()),
                "id");
        assertThat((List<?>) sales.confirm(salesRep, third, id()).get("warnings"))
                .isEmpty();

        // The sales order drawer shows the delivery's invoice; the directory the customer's open balance.
        var detail = json(query(salesRep, "/api/sales/orders/" + so).andExpect(status().isOk()));
        var delivery = ((List<Map<String, Object>>) detail.get("deliveries")).getFirst();
        assertThat(delivery.get("invoice_id")).isEqualTo(inv);
        assertThat(delivery.get("invoice_status")).isEqualTo("PAID");
        assertThat(dec(((Map<String, Object>) detail.get("credit")).get("receivables")))
                .isZero();
        var partners = json(query(salesRep, "/api/partners?type=CUSTOMER").andExpect(status().isOk()));
        var row = ((List<Map<String, Object>>) partners.get("items"))
                .stream().filter(p -> customer.equals(p.get("id"))).findFirst().orElseThrow();
        assertThat(dec(row.get("open_balance"))).isZero();
        command(warehouse, "/api/receivables/invoices", body(customer, today, dl(d)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").exists());
    }
}
