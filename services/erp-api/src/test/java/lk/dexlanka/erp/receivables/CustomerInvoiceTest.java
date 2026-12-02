package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.sales.SalesCommands;
import lk.dexlanka.erp.tax.TaxCommands;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Customer invoices (V26): built from delivery lines (each at most once), tax calculated and recorded, the posting of
 * tax, charges and the price difference on top of the unchanged dispatch postings, drafts, cancellation, dates,
 * closed periods and idempotency.
 */
class CustomerInvoiceTest extends ReceivablesFixture {

    @Test
    void invoiceFromDeliveriesPostsTaxChargesAndPriceDifference() throws Exception {
        incomeAccount("FREIGHT_INCOME");
        String so = order(customer, line(bottle, "10", "100"), line(cap, "20", "5"));
        String bottles = deliver(so, 1, "10", "DN-1");
        String caps = deliver(so, 2, "20", "DN-2");
        // Dispatch already put the net (1000 + 100) into receivables and revenue.
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("1100");
        long dispatchLines = count("SELECT COUNT(*) FROM journal_lines WHERE tenant_id=?", t);

        var result = json(command(
                        finance,
                        "/api/receivables/invoices",
                        body(
                                customer,
                                today,
                                dl(bottles, "105"),
                                dl(caps),
                                charge("Freight to the customer's store", "1", "200", "FREIGHT_INCOME")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.gross_amount").value(1593.0)));
        String id = str(result, "id");
        // A draft posts nothing.
        assertThat(count("SELECT COUNT(*) FROM journal_lines WHERE tenant_id=?", t))
                .isEqualTo(dispatchLines);

        var posted = json(command(finance, "/api/receivables/invoices/" + id + "/post", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED")));
        String number = str(posted, "number");
        var inv = invoice(id);
        assertThat(inv.get("status")).isEqualTo("POSTED");
        assertThat(dec(inv.get("net_amount"))).isEqualByComparingTo("1350");
        assertThat(dec(inv.get("tax_amount"))).isEqualByComparingTo("243");
        assertThat(dec(inv.get("gross_amount"))).isEqualByComparingTo("1593");
        assertThat(dec(inv.get("delivered_net"))).isEqualByComparingTo("1100");
        assertThat(dec(inv.get("revenue_adjustment"))).isEqualByComparingTo("50");
        assertThat(dec(inv.get("charges_net"))).isEqualByComparingTo("200");
        assertThat(dec(inv.get("open_amount"))).isEqualByComparingTo("1593");
        assertThat(inv.get("due_date").toString()).isEqualTo(today.plusDays(30).toString());

        // The invoice entry: Dr AR 493 / Cr output tax 243, freight income 200 and the price difference 50.
        assertThat(movement("ACCOUNTS_RECEIVABLE", number)).isEqualByComparingTo("493");
        assertThat(movement("OUTPUT_TAX", number)).isEqualByComparingTo("-243");
        assertThat(movement("FREIGHT_INCOME", number)).isEqualByComparingTo("-200");
        assertThat(movement("SALES_REVENUE", number)).isEqualByComparingTo("-50");
        assertThat(row(
                        "SELECT posting_date,source FROM journal_entries WHERE tenant_id=? AND id=?",
                        t,
                        inv.get("entry_id")))
                .containsEntry("source", "SYSTEM");
        assertThat(row(
                                "SELECT posting_date::text AS d FROM journal_entries WHERE tenant_id=? AND id=?",
                                t,
                                inv.get("entry_id"))
                        .get("d"))
                .isEqualTo(today.toString());
        // Receivables now equal the invoice; the dispatch postings are unchanged.
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("1593");
        assertThat(balance("SALES_REVENUE")).isEqualByComparingTo("-1150");
        assertThat(journalImbalance()).isZero();
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND reference IN ('DN-1','DN-2')", t))
                .isEqualTo(4);

        // Tax register: one row per line (one component each), source CUSTOMER_INVOICE.
        var taxes = rows(
                "SELECT line_no,base,tax,account_code,direction FROM tax_lines WHERE tenant_id=? AND source_type='CUSTOMER_INVOICE' AND source_id=? ORDER BY line_no",
                t,
                id);
        assertThat(taxes).hasSize(3);
        assertThat(taxes)
                .extracting(r -> dec(r.get("tax")).stripTrailingZeros().toPlainString())
                .containsExactly("189", "18", "36");
        assertThat(taxes).allSatisfy(r -> assertThat(r.get("direction")).isEqualTo("OUTPUT"));

        // Detail: lines, recorded tax and the posting.
        var detail = json(query(finance, "/api/receivables/invoices/" + id).andExpect(status().isOk()));
        assertThat((List<?>) detail.get("lines")).hasSize(3);
        assertThat((List<?>) detail.get("taxes")).hasSize(1);
        assertThat((List<?>) detail.get("journal")).hasSize(4);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='INVOICE_POSTED' AND reference=?",
                        t,
                        number))
                .isEqualTo(1);
    }

    @Test
    void aDeliveryLineIsInvoicedAtMostOnce() throws Exception {
        String d = delivered(customer, "10", "100", "DN-ONCE");
        String first = draft(salesRep, customer, today, dl(d));
        command(finance, "/api/receivables/invoices", body(customer, today, dl(d)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("already on invoice")));
        // The same delivery twice on one invoice.
        command(finance, "/api/receivables/invoices", body(customer, today, dl(d), dl(d)))
                .andExpect(status().isConflict());
        // The database refuses a second active line for the delivery even past the service.
        String second = draft(finance, customer, today, charge("Handling", "1", "10", null));
        assertThatThrownBy(() -> update(
                        "INSERT INTO customer_invoice_lines(id,tenant_id,invoice_id,line_no,kind,delivery_id,sales_order_id,sales_order_line_id,description,quantity,unit,unit_price,amount) SELECT ?,tenant_id,?,9,kind,delivery_id,sales_order_id,sales_order_line_id,description,quantity,unit,unit_price,amount FROM customer_invoice_lines WHERE tenant_id=? AND invoice_id=?",
                        id(),
                        second,
                        t,
                        first))
                .isInstanceOf(DataIntegrityViolationException.class);
        // Cancelling the draft releases the delivery.
        command(
                        salesRep,
                        "/api/receivables/invoices/" + first + "/cancel",
                        Map.of("reason", "Wrong customer reference"))
                .andExpect(status().isOk());
        assertThat(statusOf(first)).isEqualTo("CANCELLED");
        String again = posted(customer, today, dl(d));
        assertThat(statusOf(again)).isEqualTo("POSTED");
        // Once posted, no other invoice may take it either.
        assertThatThrownBy(() -> draft(finance, customer, today, dl(d)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("already on invoice");
        assertThat(json(query(finance, "/api/receivables/uninvoiced?customerId=" + customer))
                        .get("items"))
                .asList()
                .isEmpty();
    }

    @Test
    void returnsBeforePostingAreDeductedAndTheQuantityIsRefreshedAtPosting() {
        String d = delivered(customer, "10", "100", "DN-RET");
        String id = draft(finance, customer, today, dl(d));
        assertThat(dec(row("SELECT quantity FROM customer_invoice_lines WHERE tenant_id=? AND invoice_id=?", t, id)
                        .get("quantity")))
                .isEqualByComparingTo("10");
        String ret = str(
                returns.customerReturn(salesRep, d, new SalesCommands.Return(bd("4"), "Crushed in transit"), id()),
                "id");
        invoices.post(finance, id, id());
        var line = row("SELECT * FROM customer_invoice_lines WHERE tenant_id=? AND invoice_id=?", t, id);
        assertThat(dec(line.get("quantity"))).isEqualByComparingTo("6");
        assertThat(dec(line.get("delivered_net"))).isEqualByComparingTo("600");
        assertThat(CreditNoteService.netted(line)).containsExactly(ret);
        assertThat(dec(invoice(id).get("gross_amount"))).isEqualByComparingTo("708");
        // AR: 1000 dispatched - 400 returned + 108 tax = the invoice.
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("708");
        assertThat(openBalance(customer)).isEqualByComparingTo("708");
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void taxInclusivePricesMoveTheTaxOutOfRevenueWithoutChangingReceivables() {
        taxAdmin.updateSettings(admin, new TaxCommands.Settings(true, "PER_LINE", vat, null, null), id());
        String d = delivered(customer, "10", "118", "DN-INCL");
        String id = posted(customer, today, dl(d));
        var inv = invoice(id);
        assertThat(dec(inv.get("gross_amount"))).isEqualByComparingTo("1180");
        assertThat(dec(inv.get("tax_amount"))).isEqualByComparingTo("180");
        assertThat(dec(inv.get("net_amount"))).isEqualByComparingTo("1000");
        assertThat(inv.get("prices_include_tax")).isEqualTo(true);
        String number = str(inv, "number");
        assertThat(movement("ACCOUNTS_RECEIVABLE", number)).isZero();
        assertThat(movement("SALES_REVENUE", number)).isEqualByComparingTo("180");
        assertThat(movement("OUTPUT_TAX", number)).isEqualByComparingTo("-180");
        assertThat(balance("SALES_REVENUE")).isEqualByComparingTo("-1000");
    }

    @Test
    void exemptCustomersAndUntaxedTenantsPostOnlyWhatDiffers() {
        // Without any tax code the invoice of a delivery at its order price posts nothing.
        update("UPDATE tax_settings SET default_sales_code_id=NULL WHERE tenant_id=?", t);
        String d = delivered(customer, "3", "50", "DN-NOTAX");
        String id = posted(customer, today, dl(d));
        var inv = invoice(id);
        assertThat(inv.get("entry_id")).isNull();
        assertThat(dec(inv.get("gross_amount"))).isEqualByComparingTo("150");
        assertThat(count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=? AND source_id=?", t, id))
                .isZero();
        assertThat(statusOf(id)).isEqualTo("POSTED");
    }

    @Test
    void draftsAreEditableAndPreviewedButPostedInvoicesAreImmutable() throws Exception {
        String d = delivered(customer, "10", "100", "DN-EDIT");
        // The preview calculates without storing anything.
        var preview = json(command(finance, "/api/receivables/invoices/preview", body(customer, today, dl(d, "90")))
                .andExpect(status().isOk()));
        assertThat(dec(preview.get("gross_amount"))).isEqualByComparingTo("1062");
        assertThat((List<?>) preview.get("taxes")).hasSize(1);
        assertThat(count("SELECT COUNT(*) FROM customer_invoices WHERE tenant_id=?", t))
                .isZero();

        String id = draft(salesRep, customer, today, dl(d));
        command(
                        salesRep,
                        "/api/receivables/invoices/" + id,
                        body(customer, today, dl(d, "90"), charge("Pallets", "2", "25", null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gross_amount").value(1121.0));
        var detail = json(query(salesRep, "/api/receivables/invoices/" + id).andExpect(status().isOk()));
        assertThat((List<?>) detail.get("lines")).hasSize(2);
        assertThat(((Map<?, ?>) detail.get("preview")).get("gross_amount")).isEqualTo(1121.0);

        // SALES prepares drafts but never posts.
        command(salesRep, "/api/receivables/invoices/" + id + "/post", null).andExpect(status().isForbidden());
        invoices.post(finance, id, id());
        command(finance, "/api/receivables/invoices/" + id, body(customer, today, dl(d)))
                .andExpect(status().isConflict());
        command(finance, "/api/receivables/invoices/" + id + "/cancel", Map.of("reason", "Too late to cancel"))
                .andExpect(status().isConflict());
        assertThatThrownBy(
                        () -> update("UPDATE customer_invoices SET gross_amount=1 WHERE tenant_id=? AND id=?", t, id))
                .hasMessageContaining("issue a credit note");
        assertThatThrownBy(() -> update("DELETE FROM customer_invoice_lines WHERE tenant_id=? AND invoice_id=?", t, id))
                .hasMessageContaining("only drafts can be edited");
        assertThatThrownBy(() -> update("DELETE FROM customer_invoices WHERE tenant_id=? AND id=?", t, id))
                .hasMessageContaining("permanent record");
    }

    @Test
    void rulesForCustomersDatesPeriodsAndRetries() throws Exception {
        String d = delivered(customer, "10", "100", "DN-RULES");
        String otherDelivery = delivered(other, "5", "100", "DN-OTHER");
        // Another customer's delivery.
        command(finance, "/api/receivables/invoices", body(customer, today, dl(otherDelivery)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("another customer")));
        // A charge needs a description and a price; its account must be an income account.
        command(finance, "/api/receivables/invoices", body(customer, today, charge("Freight", "1", "10", "BANK")))
                .andExpect(status().isConflict());
        // Due date before the invoice date.
        command(
                        finance,
                        "/api/receivables/invoices",
                        new ReceivablesCommands.Invoice(
                                customer, today.toString(), today.minusDays(1).toString(), null, "", List.of(dl(d))))
                .andExpect(status().isConflict());
        // A future-dated draft can be prepared but not posted.
        String future = draft(finance, customer, today.plusDays(3), dl(d));
        command(finance, "/api/receivables/invoices/" + future + "/post", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("future")));
        // A closed period refuses the posting.
        command(finance, "/api/receivables/invoices/" + future, body(customer, today.minusDays(40), dl(d)))
                .andExpect(status().isOk());
        closePeriodThrough(today.minusDays(35));
        command(finance, "/api/receivables/invoices/" + future + "/post", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("is closed")));
        assertThat(statusOf(future)).isEqualTo("DRAFT");
        assertThat(count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=?", t)).isZero();

        // Idempotent retries: the same key and body replays, another body with the key is refused.
        command(finance, "/api/receivables/invoices/" + future, body(customer, today, dl(d)))
                .andExpect(status().isOk());
        String key = id();
        command(finance, "/api/receivables/invoices/" + future + "/post", null, key)
                .andExpect(status().isOk());
        command(finance, "/api/receivables/invoices/" + future + "/post", null, key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"));
        assertThat(count(
                        "SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND reference=?",
                        t,
                        invoice(future).get("number")))
                .isEqualTo(1);
        command(finance, "/api/receivables/invoices", body(customer, today, charge("Pallets", "1", "5", null)), key)
                .andExpect(status().isConflict());
        // Posting twice is refused.
        command(finance, "/api/receivables/invoices/" + future + "/post", null).andExpect(status().isConflict());
    }
}
