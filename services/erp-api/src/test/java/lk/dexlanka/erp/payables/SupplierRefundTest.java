package lk.dexlanka.erp.payables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V48 supplier refunds received: of a posted payment's advance (Dr bank / Cr SUPPLIER_ADVANCES) and of a debit note's
 * rest while the supplier owes us (Dr bank / Cr ACCOUNTS_PAYABLE), never more than what is open; reversal; the payment
 * reversal and advance application that respect them; closed periods, dates, permissions, other tenants and
 * idempotent retries.
 */
class SupplierRefundTest extends PayablesFixture {
    private static final String REFUNDS = "/api/payables/refunds";

    @Autowired
    SupplierRefundService refunds;

    static SettlementCommands.Refund ofAdvance(String payment, String amount, String date) {
        return new SettlementCommands.Refund(
                payment, null, date, bd(amount), "BANK_TRANSFER", null, "RF-" + id().substring(0, 8), "");
    }

    static SettlementCommands.Refund ofNote(String note, String amount) {
        return new SettlementCommands.Refund(null, note, today(), bd(amount), "CHEQUE", "BANK", "CHQ-9", "");
    }

    @Test
    void anAdvanceRefundPostsWithinTheOpenAdvanceAndReverses() throws Exception {
        String invoice =
                str(expenseInvoice(supplier, "RF-INV", daysAgo(3), null, expense("A", "UTILITIES", "100", null)), "id");
        String pay = postedPayment(finance, finance2, payment(supplier, today(), "500", alloc(invoice, "118")));
        // 382 is held as an advance.
        command(finance, REFUNDS, ofAdvance(pay, "382.01", today()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("382")));
        command(planner, REFUNDS, ofAdvance(pay, "10", today())).andExpect(status().isForbidden());
        command(warehouse, REFUNDS, ofAdvance(pay, "10", today())).andExpect(status().isForbidden());
        command(finance, REFUNDS, ofAdvance(pay, "10", daysAgo(1))).andExpect(status().isConflict()); // before payment
        command(
                        finance,
                        REFUNDS,
                        ofAdvance(
                                pay,
                                "10",
                                java.time.LocalDate.parse(today()).plusDays(1).toString()))
                .andExpect(status().isConflict());
        command(finance, REFUNDS, new SettlementCommands.Refund(pay, "x", today(), bd("1"), "CASH", null, null, null))
                .andExpect(status().isConflict());
        command(
                        finance,
                        REFUNDS,
                        new SettlementCommands.Refund(
                                pay, null, today(), bd("1"), "CASH", "SUPPLIER_ADVANCES", null, null))
                .andExpect(status().isConflict());

        String key = id();
        var body = ofAdvance(pay, "200", today());
        var refund = json(command(finance, REFUNDS, body, key).andExpect(status().isOk()));
        assertThat(json(command(finance, REFUNDS, body, key).andExpect(status().isOk())))
                .containsEntry("id", refund.get("id"));
        command(finance, REFUNDS, ofAdvance(pay, "201", today()), key).andExpect(status().isConflict());
        String number = str(refund, "number");
        assertThat(number).startsWith("SRF-");
        assertThat(refund).containsEntry("status", "POSTED").containsEntry("sourceType", "ADVANCE");
        assertThat(dec(refund.get("sourceOpen"))).isEqualByComparingTo("182");
        assertThat(account("BANK", number)).isEqualByComparingTo("200");
        assertThat(account("SUPPLIER_ADVANCES", number)).isEqualByComparingTo("-200");
        assertThat(account("SUPPLIER_ADVANCES", null)).isEqualByComparingTo("182");
        // The open advance is 182 everywhere: applying more is refused, by the command and by the database.
        command(
                        finance,
                        "/api/payables/payments/" + pay + "/apply",
                        new PayablesCommands.Apply(List.of(alloc(invoice, "1"))))
                .andExpect(status().isConflict());
        assertThatThrownBy(() -> update(
                        "INSERT INTO payable_allocations(id,tenant_id,supplier_id,source_type,payment_id,refund_id,amount,allocation_date) VALUES(?,?,?,'REFUND',?,?,183,CURRENT_DATE)",
                        id(),
                        t,
                        supplier,
                        pay,
                        refund.get("id")))
                .hasMessageContaining("exceed the amount of the payment");
        var items = json(query(planner, "/api/payables/suppliers/" + supplier + "/open-items"));
        @SuppressWarnings("unchecked")
        var advances = (List<Map<String, Object>>) items.get("advances");
        assertThat(dec(advances.getFirst().get("open_amount"))).isEqualByComparingTo("182");
        var detail = json(query(warehouse, REFUNDS + "/" + refund.get("id")));
        assertThat(dec(((Map<?, ?>) detail.get("source")).get("open_amount"))).isEqualByComparingTo("182");
        assertThat((List<?>) detail.get("entries")).hasSize(1);
        assertThat((List<?>)
                        json(query(finance, "/api/payables/payments/" + pay)).get("refunds"))
                .hasSize(1);

        // The payment cannot be reversed while its advance is partly refunded.
        command(finance, "/api/payables/payments/" + pay + "/reverse", new PayablesCommands.Reason("Bounced"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString(number)));
        var reversed = json(command(
                        finance2,
                        REFUNDS + "/" + refund.get("id") + "/reverse",
                        new PayablesCommands.Reason("Transfer recalled by the bank"))
                .andExpect(status().isOk()));
        assertThat(reversed).containsEntry("status", "REVERSED");
        assertThat(dec(reversed.get("sourceOpen"))).isEqualByComparingTo("382");
        assertThat(account("BANK", number)).isZero();
        command(finance, REFUNDS + "/" + refund.get("id") + "/reverse", new PayablesCommands.Reason("Again"))
                .andExpect(status().isConflict());
        payments.reverse(finance, pay, new PayablesCommands.Reason("Bounced"), id());
        assertThat(account("SUPPLIER_ADVANCES", null)).isZero();
        // A reversed payment has no advance to refund.
        command(finance, REFUNDS, ofAdvance(pay, "1", today())).andExpect(status().isConflict());
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void aDebitNoteRestIsRefundedOnlyUpToTheSuppliersDebitBalance() throws Exception {
        // Two bags invoiced and paid in full, then 4.5 kg returned: a RETURN debit note of 53.10 stays open.
        String po = approvedOrder(supplier, resin, "2", "bag", "225");
        String receipt = releasedReceipt(po, "2", "bag");
        String invoice = str(poInvoice(po, "DB-1", daysAgo(2), null, poLine(receipt, "2", "bag", "225")), "id");
        postedPayment(finance, finance2, payment(supplier, today(), "531", alloc(invoice, "531")));
        returns.returnToSupplier(
                warehouse,
                receipt,
                new lk.dexlanka.erp.procurement.ProcurementCommands.SupplierReturn(bd("4.5"), "Torn bag", "SR-1"),
                id());
        String note = str(row("SELECT id FROM supplier_debit_notes WHERE tenant_id=? AND kind='RETURN'", t), "id");
        // An open invoice of 23.60 leaves a debit balance of 29.50.
        String small =
                str(expenseInvoice(supplier, "DB-2", today(), null, expense("B", "UTILITIES", "20", null)), "id");
        command(finance, REFUNDS, ofNote(note, "29.51"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("29.50")));
        var refund = json(command(finance, REFUNDS, ofNote(note, "29.5")).andExpect(status().isOk()));
        String number = str(refund, "number");
        assertThat(refund).containsEntry("sourceType", "DEBIT_NOTE");
        assertThat(dec(refund.get("sourceOpen"))).isEqualByComparingTo("23.6");
        assertThat(account("BANK", number)).isEqualByComparingTo("29.5");
        assertThat(account("ACCOUNTS_PAYABLE", number)).isEqualByComparingTo("-29.5");
        // The supplier now owes nothing: no further refund; the rest settles the small invoice.
        command(finance, REFUNDS, ofNote(note, "0.01"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("owes us nothing")));
        invoices.applyDebitNote(finance, note, new PayablesCommands.Apply(List.of(alloc(small, "23.6"))), id());
        assertThat(open(small)).isZero();

        var statement = json(query(
                finance, "/api/payables/suppliers/" + supplier + "/statement?from=" + daysAgo(30) + "&to=" + today()));
        assertThat(dec(statement.get("closing")))
                .isEqualByComparingTo(account("ACCOUNTS_PAYABLE", null).negate());
        assertThat(dec(statement.get("closing"))).isZero();
        assertThat(statement.get("lines").toString()).contains(number).contains("REFUND");
        var csv = query(finance, REFUNDS + "/export?source=DEBIT_NOTE")
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(csv).contains(number).contains("Debit note");
        var list = json(query(planner, REFUNDS + "?source=DEBIT_NOTE&status=POSTED"));
        assertThat((List<?>) list.get("items")).hasSize(1);
        query(planner, REFUNDS + "?status=nope").andExpect(status().isConflict());

        // Another tenant cannot see or reverse it; a closed period refuses a refund dated in it.
        var other = createUser(createTenant("Other refund workspace").id(), "FINANCE");
        query(other, REFUNDS + "/" + refund.get("id")).andExpect(status().isNotFound());
        command(other, REFUNDS + "/" + refund.get("id") + "/reverse", new PayablesCommands.Reason("No"))
                .andExpect(status().isNotFound());
        command(other, REFUNDS, ofNote(note, "1")).andExpect(status().isNotFound());
        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?::date,true)", t, today());
        command(finance, REFUNDS + "/" + refund.get("id") + "/reverse", new PayablesCommands.Reason("Closed"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("closed")));
        assertThat(journalImbalance()).isZero();
    }

    /** MB-27c (V98): a transfer reference once per receiving account, a cheque once per supplier. */
    @Test
    void aRefundTransferReferenceIsRecordedOncePerAccountAndAChequeOncePerSupplier() throws Exception {
        String pay = postedPayment(finance, finance2, payment(supplier, today(), "500"));
        command(
                        finance,
                        REFUNDS,
                        new SettlementCommands.Refund(
                                pay, null, today(), bd("100"), "BANK_TRANSFER", null, "IN-55", ""))
                .andExpect(status().isOk());
        command(
                        finance,
                        REFUNDS,
                        new SettlementCommands.Refund(
                                pay, null, today(), bd("50"), "BANK_TRANSFER", null, "in-55 ", ""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"));
        command(
                        finance,
                        REFUNDS,
                        new SettlementCommands.Refund(pay, null, today(), bd("50"), "CHEQUE", "BANK", "IN-55", ""))
                .andExpect(status().isOk());
        command(
                        finance,
                        REFUNDS,
                        new SettlementCommands.Refund(pay, null, today(), bd("50"), "CHEQUE", "CASH", "in-55", ""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"));
        assertThat(count("SELECT COUNT(*) FROM supplier_refunds WHERE tenant_id=?", t))
                .isEqualTo(2);
        assertThat(journalImbalance()).isZero();
    }
}
