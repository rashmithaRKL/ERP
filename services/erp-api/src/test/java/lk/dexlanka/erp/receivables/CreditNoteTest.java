package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import lk.dexlanka.erp.sales.SalesCommands;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

/**
 * Credit notes (V26): allowances (Dr SALES_RETURNS or the charge's income account and the output tax / Cr
 * ACCOUNTS_RECEIVABLE, negative tax lines), return-linked credit notes (only the tax and the price difference, since the
 * customer return already reversed the net), and the limits: never more than the invoice's open amount or what is left
 * on a line, a return credited once, returns deducted before posting not creditable.
 */
class CreditNoteTest extends ReceivablesFixture {

    String lineOf(String invoiceId, int lineNo) {
        return str(
                row(
                        "SELECT id FROM customer_invoice_lines WHERE tenant_id=? AND invoice_id=? AND line_no=?",
                        t,
                        invoiceId,
                        lineNo),
                "id");
    }

    ReceivablesCommands.CreditNote allowance(String invoiceId, String lineId, String net) {
        return new ReceivablesCommands.CreditNote(
                invoiceId,
                "ALLOWANCE",
                null,
                today.toString(),
                "Price allowance agreed",
                List.of(new ReceivablesCommands.CreditLine(lineId, bd(net), null)));
    }

    @Test
    void allowancePostsSalesReturnsAndNegativeTax() throws Exception {
        incomeAccount("SERVICE_INCOME");
        String d = delivered(customer, "10", "100", "DN-CN");
        String id = posted(customer, today, dl(d), charge("Design service", "1", "500", "SERVICE_INCOME"));
        assertThat(dec(invoice(id).get("gross_amount"))).isEqualByComparingTo("1770");

        var result = json(command(
                        finance,
                        "/api/receivables/credit-notes",
                        new ReceivablesCommands.CreditNote(
                                id,
                                "ALLOWANCE",
                                null,
                                today.toString(),
                                "Scuffed bottles and a shorter service visit",
                                List.of(
                                        new ReceivablesCommands.CreditLine(lineOf(id, 1), bd("100"), null),
                                        new ReceivablesCommands.CreditLine(lineOf(id, 2), bd("50"), "Shorter visit"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gross_amount").value(177.0))
                .andExpect(jsonPath("$.invoiceStatus").value("POSTED")));
        String number = str(result, "number");
        assertThat(number).startsWith("CN-");
        assertThat(movement("SALES_RETURNS", number)).isEqualByComparingTo("100");
        assertThat(movement("SERVICE_INCOME", number)).isEqualByComparingTo("50");
        assertThat(movement("OUTPUT_TAX", number)).isEqualByComparingTo("27");
        assertThat(movement("ACCOUNTS_RECEIVABLE", number)).isEqualByComparingTo("-177");
        assertThat(journalImbalance()).isZero();
        var inv = invoice(id);
        assertThat(dec(inv.get("credited_amount"))).isEqualByComparingTo("177");
        assertThat(dec(inv.get("open_amount"))).isEqualByComparingTo("1593");
        // The tax register records the credit as negative base and tax.
        var taxes = rows(
                "SELECT base,tax FROM tax_lines WHERE tenant_id=? AND source_type='CUSTOMER_CREDIT_NOTE' AND source_number=? ORDER BY line_no",
                t,
                number);
        assertThat(taxes)
                .extracting(r -> dec(r.get("tax")).stripTrailingZeros().toPlainString())
                .containsExactly("-18", "-9");
        assertThat(taxes)
                .extracting(r -> dec(r.get("base")).stripTrailingZeros().toPlainString())
                .containsExactly("-100", "-50");
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("1593");
        assertThat(openBalance(customer)).isEqualByComparingTo("1593");

        var detail = json(query(salesRep, "/api/receivables/credit-notes/" + result.get("id"))
                .andExpect(status().isOk()));
        assertThat((List<?>) detail.get("lines")).hasSize(2);
        assertThat((List<?>) detail.get("journal")).hasSize(4);
        assertThat(json(query(finance, "/api/receivables/credit-notes?kind=allowance"))
                        .get("items"))
                .asList()
                .hasSize(1);
        // Posted history.
        assertThatThrownBy(() -> update("UPDATE customer_credit_notes SET reason='x' WHERE tenant_id=?", t))
                .hasMessageContaining("immutable");
    }

    @Test
    void aCreditNoteNeverExceedsTheOpenAmountOrTheLine() throws Exception {
        String d = delivered(customer, "10", "100", "DN-LIMIT");
        String id = posted(customer, today, dl(d));
        // More than the line.
        command(finance, "/api/receivables/credit-notes", allowance(id, lineOf(id, 1), "1000.01"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("left to credit")));
        creditNotes.issue(finance, allowance(id, lineOf(id, 1), "600"), id());
        command(finance, "/api/receivables/credit-notes", allowance(id, lineOf(id, 1), "400.01"))
                .andExpect(status().isConflict());
        // A part payment leaves less open than the line: the open amount wins.
        receive(customer, today, "400", List.of(alloc(id, "400")));
        assertThat(open(id)).isEqualByComparingTo("72");
        command(finance, "/api/receivables/credit-notes", allowance(id, lineOf(id, 1), "100"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("open amount")));
        // Crediting exactly the open amount closes it: paid in part, credited for the rest.
        String last = str(
                creditNotes.issue(
                        finance,
                        new ReceivablesCommands.CreditNote(
                                id,
                                "ALLOWANCE",
                                null,
                                today.toString(),
                                "Write the rest down",
                                List.of(new ReceivablesCommands.CreditLine(lineOf(id, 1), bd("61.02"), null))),
                        id()),
                "number");
        assertThat(open(id)).isEqualByComparingTo("0");
        assertThat(statusOf(id)).isEqualTo("PAID");
        command(finance, "/api/receivables/credit-notes", allowance(id, lineOf(id, 1), "1"))
                .andExpect(status().isConflict());
        assertThat(last).startsWith("CN-");
        // A draft cannot be credited; nor can a date before the invoice or in the future.
        String draft = draft(finance, customer, today, charge("Pallets", "1", "100", null));
        command(finance, "/api/receivables/credit-notes", allowance(draft, lineOf(draft, 1), "1"))
                .andExpect(status().isConflict());
        String fresh = posted(customer, today, charge("Pallets", "1", "100", null));
        command(
                        finance,
                        "/api/receivables/credit-notes",
                        new ReceivablesCommands.CreditNote(
                                fresh,
                                "ALLOWANCE",
                                null,
                                today.minusDays(1).toString(),
                                "Back-dated allowance",
                                List.of(new ReceivablesCommands.CreditLine(lineOf(fresh, 1), bd("1"), null))))
                .andExpect(status().isConflict());
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void returnLinkedCreditNotePostsOnlyTaxAndThePriceDifference() throws Exception {
        String so = order(customer, line(bottle, "10", "100"));
        String d = deliver(so, 1, "10", "DN-RCN");
        // Invoiced at 110 a piece: Rs. 100 above the order price on the line.
        String id = posted(customer, today, dl(d, "110"));
        assertThat(dec(invoice(id).get("gross_amount"))).isEqualByComparingTo("1298");
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("1298");
        // 4 pieces come back after invoicing: the return reverses 400 of revenue/receivables at the order price.
        String ret =
                str(returns.customerReturn(salesRep, d, new SalesCommands.Return(bd("4"), "Leaking caps"), id()), "id");
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("898");
        var detail = json(query(finance, "/api/receivables/invoices/" + id));
        assertThat((List<?>) detail.get("returns")).hasSize(1);

        var result = json(command(
                        finance,
                        "/api/receivables/credit-notes",
                        new ReceivablesCommands.CreditNote(
                                id, "RETURN", ret, today.toString(), "Credit for the returned pieces", null))
                .andExpect(status().isOk()));
        String number = str(result, "number");
        // Credit: 4 x 110 = 440 net + 79.20 tax. Posted: tax 79.20 and the difference 440 - 400 = 40 to revenue.
        assertThat(dec(result.get("gross_amount"))).isEqualByComparingTo("519.2");
        assertThat(movement("OUTPUT_TAX", number)).isEqualByComparingTo("79.2");
        assertThat(movement("SALES_REVENUE", number)).isEqualByComparingTo("40");
        assertThat(movement("ACCOUNTS_RECEIVABLE", number)).isEqualByComparingTo("-119.2");
        assertThat(open(id)).isEqualByComparingTo("778.8");
        // Receivables equal the open invoice again.
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("778.8");
        assertThat(openBalance(customer)).isEqualByComparingTo("778.8");
        assertThat(journalImbalance()).isZero();
        var cn = row("SELECT * FROM customer_credit_notes WHERE tenant_id=? AND number=?", t, number);
        assertThat(cn.get("kind")).isEqualTo("RETURN");
        assertThat(dec(cn.get("ar_amount"))).isEqualByComparingTo("119.2");

        // A return is credited once.
        command(
                        finance,
                        "/api/receivables/credit-notes",
                        new ReceivablesCommands.CreditNote(id, "RETURN", ret, today.toString(), "Second credit", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("already credited")));
        // The rest of the line comes back: it credits exactly what is left of the line (6 x 110).
        String rest = str(
                returns.customerReturn(salesRep, d, new SalesCommands.Return(bd("6"), "Customer cancelled"), id()),
                "id");
        creditNotes.issue(
                finance,
                new ReceivablesCommands.CreditNote(id, "RETURN", rest, today.toString(), "Remaining pieces", null),
                id());
        assertThat(open(id)).isZero();
        assertThat(statusOf(id)).isEqualTo("CREDITED");
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isZero();
        assertThat(decimal("SELECT COALESCE(SUM(tax),0) FROM tax_lines WHERE tenant_id=? AND direction='OUTPUT'", t))
                .isZero();
    }

    @Test
    void returnsDeductedBeforePostingOrOnOtherInvoicesCannotBeCredited() throws Exception {
        String d = delivered(customer, "10", "100", "DN-EARLY");
        String early =
                str(returns.customerReturn(salesRep, d, new SalesCommands.Return(bd("2"), "Wrong colour"), id()), "id");
        String id = posted(customer, today, dl(d));
        command(
                        finance,
                        "/api/receivables/credit-notes",
                        new ReceivablesCommands.CreditNote(id, "RETURN", early, today.toString(), "Not allowed", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("before it was posted")));
        String elsewhere = delivered(customer, "5", "100", "DN-ELSE");
        posted(customer, today, dl(elsewhere));
        String foreign = str(
                returns.customerReturn(salesRep, elsewhere, new SalesCommands.Return(bd("1"), "Dented"), id()), "id");
        command(
                        finance,
                        "/api/receivables/credit-notes",
                        new ReceivablesCommands.CreditNote(
                                id, "RETURN", foreign, today.toString(), "Wrong invoice", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("is not for a delivery")));
        // Mixing the kinds' inputs is refused.
        command(
                        finance,
                        "/api/receivables/credit-notes",
                        new ReceivablesCommands.CreditNote(
                                id,
                                "RETURN",
                                foreign,
                                today.toString(),
                                "Mixed inputs",
                                List.of(new ReceivablesCommands.CreditLine(id, bd("1"), null))))
                .andExpect(status().isConflict());
        // Only FINANCE and ADMIN issue credit notes.
        command(salesRep, "/api/receivables/credit-notes", allowance(id, id, "1"))
                .andExpect(status().isForbidden());
        assertThat(count("SELECT COUNT(*) FROM customer_credit_notes WHERE tenant_id=?", t))
                .isZero();
    }
}
