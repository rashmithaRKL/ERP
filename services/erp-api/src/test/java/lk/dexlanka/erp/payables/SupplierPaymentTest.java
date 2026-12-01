package lk.dexlanka.erp.payables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.admin.AdminCommands;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

/**
 * V27 supplier debit notes and payments: allowances never above the open amount, independent approval per the
 * SUPPLIER_PAYMENT policy (threshold, policy off), partial and multiple allocations, advances applied later, reversal
 * reopening the invoices, closed periods and idempotent replays.
 */
class SupplierPaymentTest extends PayablesFixture {
    @Test
    void priceAllowancesAreNeverAboveTheOpenAmountAndCreditTheirTax() throws Exception {
        String po = approvedOrder(supplier, resin, "2", "bag", "225");
        String receipt = releasedReceipt(po, "2", "bag");
        String invoice = str(poInvoice(po, "AL-1", today(), null, poLine(receipt, "2", "bag", "225")), "id");
        var note = json(command(
                        finance,
                        "/api/payables/invoices/" + invoice + "/debit-notes",
                        new PayablesCommands.DebitNote(bd("50"), "Late delivery allowance", "CN-5", null, null))
                .andExpect(status().isOk()));
        assertThat(dec(note.get("taxAmount"))).isEqualByComparingTo("9");
        assertThat(dec(note.get("totalAmount"))).isEqualByComparingTo("59");
        String number = str(note, "number");
        assertThat(number).startsWith("DN-");
        assertThat(account("ACCOUNTS_PAYABLE", number)).isEqualByComparingTo("59");
        assertThat(account("PURCHASE_PRICE_VARIANCE", number)).isEqualByComparingTo("-50");
        assertThat(account("INPUT_TAX", number)).isEqualByComparingTo("-9");
        assertThat(decimal(
                        "SELECT tax FROM tax_lines WHERE tenant_id=? AND source_type='SUPPLIER_DEBIT_NOTE' AND source_id=?",
                        t,
                        note.get("id")))
                .isEqualByComparingTo("-9");
        assertThat(open(invoice)).isEqualByComparingTo("472");
        // 400 + 72 tax = 472 is the most that can still be allowed; 401 is refused.
        command(
                        finance,
                        "/api/payables/invoices/" + invoice + "/debit-notes",
                        new PayablesCommands.DebitNote(bd("401"), "Too much", null, null, null))
                .andExpect(status().isConflict());
        invoices.debitNote(
                finance, invoice, new PayablesCommands.DebitNote(bd("400"), "Write down", null, null, null), id());
        assertThat(open(invoice)).isZero();
        command(
                        planner,
                        "/api/payables/invoices/" + invoice + "/debit-notes",
                        new PayablesCommands.DebitNote(bd("1"), "x", null, null, null))
                .andExpect(status().isForbidden());
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void paymentsNeedAnIndependentApproverPerThePolicy() throws Exception {
        String inv =
                str(expenseInvoice(supplier, "E-1", today(), null, expense("Water", "UTILITIES", "1000", null)), "id");
        String payment = draftPayment(finance, payment(supplier, today(), "1180", alloc(inv, "1180")));
        command(finance, "/api/payables/payments/" + payment + "/approve", null).andExpect(status().isConflict());
        payments.submit(finance, payment, id());
        assertThat(row("SELECT status,approval_required FROM supplier_payments WHERE id=?", payment))
                .containsEntry("status", "SUBMITTED")
                .containsEntry("approval_required", true);
        assertThat(open(inv)).isEqualByComparingTo("1180"); // nothing posts before approval
        // The creator never approves (also an administrator who created it); planners are no approvers.
        assertThatThrownBy(() -> payments.approve(finance, payment, id()))
                .hasMessageContaining("A different authorized person");
        assertThatThrownBy(() -> payments.approve(planner, payment, id())).isInstanceOf(AccessDeniedException.class);
        String byAdmin = draftPayment(admin, payment(supplier, today(), "10"));
        payments.submit(admin, byAdmin, id());
        assertThatThrownBy(() -> payments.approve(admin, byAdmin, id()))
                .hasMessageContaining("A different authorized person");
        // Another accountant approves: the payment posts on its date and settles the invoice.
        var approved = json(command(finance2, "/api/payables/payments/" + payment + "/approve", null)
                .andExpect(status().isOk()));
        assertThat(approved).containsEntry("status", "POSTED");
        String number = str(approved, "number");
        assertThat(account("ACCOUNTS_PAYABLE", number)).isEqualByComparingTo("1180");
        assertThat(account("BANK", number)).isEqualByComparingTo("-1180");
        assertThat(open(inv)).isZero();
        assertThat(row("SELECT approved_by FROM supplier_payments WHERE id=?", payment))
                .containsEntry("approved_by", finance2.id());
        // The database repeats the independence rule.
        assertThatThrownBy(() -> update("UPDATE supplier_payments SET approved_by=created_by WHERE id=?", byAdmin))
                .hasMessageContaining("supplier_payments_check");
        // Posted payments are not edited or cancelled, only reversed.
        assertThatThrownBy(() -> payments.cancel(finance, payment, new PayablesCommands.Reason("x"), id()))
                .hasMessageContaining("only drafts and payments awaiting approval can be cancelled");
        assertThatThrownBy(() -> update("UPDATE supplier_payments SET amount=1 WHERE id=?", payment))
                .hasMessageContaining("is posted; reverse it");
    }

    @Test
    void aThresholdOrAPolicyWithoutApprovalPostsOnSubmit() throws Exception {
        command(
                        admin,
                        "/api/admin/approval-policies/SUPPLIER_PAYMENT",
                        new AdminCommands.Policy(true, bd("1000"), List.of("FINANCE")))
                .andExpect(status().isOk());
        command(
                        admin,
                        "/api/admin/approval-policies/SUPPLIER_PAYMENT",
                        new AdminCommands.Policy(true, null, List.of("PLANNER")))
                .andExpect(status().isConflict());
        var policy = json(query(finance, "/api/payables/policy"));
        assertThat(dec(policy.get("amountThreshold"))).isEqualByComparingTo("1000");
        String small = draftPayment(finance, payment(supplier, today(), "1000"));
        assertThat(payments.submit(finance, small, id())).containsEntry("status", "POSTED");
        assertThat(str(
                        row(
                                "SELECT detail FROM audit_events WHERE tenant_id=? AND action='SUPPLIER_PAYMENT_AUTO_APPROVED'",
                                t),
                        "detail"))
                .contains("within the Rs. 1000.00 approval threshold");
        String large = draftPayment(finance, payment(supplier, today(), "1000.01"));
        assertThat(payments.submit(finance, large, id())).containsEntry("status", "SUBMITTED");
        // A waiting payment keeps waiting when the policy is switched off; new ones post directly.
        command(
                        admin,
                        "/api/admin/approval-policies/SUPPLIER_PAYMENT",
                        new AdminCommands.Policy(false, null, List.of()))
                .andExpect(status().isOk());
        assertThat(row("SELECT status FROM supplier_payments WHERE id=?", large))
                .containsEntry("status", "SUBMITTED");
        String off = draftPayment(finance, payment(supplier, today(), "999999"));
        assertThat(payments.submit(finance, off, id())).containsEntry("status", "POSTED");
        // Return to draft and cancel.
        payments.returnToDraft(finance2, large, new PayablesCommands.Reason("Wrong amount"), id());
        assertThat(row("SELECT status,return_reason FROM supplier_payments WHERE id=?", large))
                .containsEntry("status", "DRAFT")
                .containsEntry("return_reason", "Wrong amount");
        payments.cancel(finance, large, new PayablesCommands.Reason("Duplicate"), id());
        assertThatThrownBy(() -> payments.submit(finance, large, id())).hasMessageContaining("is cancelled");
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void partialAndMultipleAllocationsWithAnAdvanceAppliedLaterAndAReversal() throws Exception {
        String a1 = str(
                expenseInvoice(supplier, "M-1", daysAgo(20), null, expense("Water", "UTILITIES", "1000", null)),
                "id"); // 1180
        String a2 = str(
                expenseInvoice(supplier, "M-2", daysAgo(10), null, expense("Water", "UTILITIES", "500", null)),
                "id"); // 590
        // 1,500 paid: all of M-1, 200 of M-2, 120 held as an advance.
        String key = id();
        var body = payment(supplier, today(), "1500", alloc(a1, "1180"), alloc(a2, "200"));
        var created = json(command(finance, "/api/payables/payments", body, key).andExpect(status().isOk()));
        var replay = json(command(finance, "/api/payables/payments", body, key).andExpect(status().isOk()));
        assertThat(replay.get("id")).isEqualTo(created.get("id"));
        command(finance, "/api/payables/payments", payment(supplier, today(), "1"), key)
                .andExpect(status().isConflict());
        String payment = str(created, "id");
        // Other drafts cannot plan more than what this draft leaves open.
        assertThatThrownBy(() -> draftPayment(finance2, payment(supplier, today(), "400", alloc(a2, "391"))))
                .hasMessageContaining("has only Rs. 390.00 open that no other payment plans to settle");
        payments.submit(finance, payment, id());
        payments.approve(finance2, payment, id());
        String number = str(row("SELECT number FROM supplier_payments WHERE id=?", payment), "number");
        assertThat(account("ACCOUNTS_PAYABLE", number)).isEqualByComparingTo("1380");
        assertThat(account("SUPPLIER_ADVANCES", number)).isEqualByComparingTo("120");
        assertThat(account("BANK", number)).isEqualByComparingTo("-1500");
        assertThat(open(a1)).isZero();
        assertThat(open(a2)).isEqualByComparingTo("390");
        var detail = json(query(planner, "/api/payables/payments/" + payment));
        assertThat((List<?>) detail.get("allocations")).hasSize(2);

        // A later invoice takes 100 of the advance: Dr payables / Cr advances.
        String a3 = str(
                expenseInvoice(supplier, "M-3", today(), null, expense("Water", "UTILITIES", "100", null)),
                "id"); // 118
        var applied =
                payments.applyAdvance(finance, payment, new PayablesCommands.Apply(List.of(alloc(a3, "100"))), id());
        assertThat(dec(applied.get("advanceOpen"))).isEqualByComparingTo("20");
        assertThat(account("SUPPLIER_ADVANCES", null)).isEqualByComparingTo("20");
        assertThat(open(a3)).isEqualByComparingTo("18");
        assertThatThrownBy(() -> payments.applyAdvance(
                        finance, payment, new PayablesCommands.Apply(List.of(alloc(a3, "18.01"))), id()))
                .hasMessageContaining("has only Rs. 18.00 open");
        assertThatThrownBy(() -> payments.applyAdvance(
                        finance, payment, new PayablesCommands.Apply(List.of(alloc(a2, "21"))), id()))
                .hasMessageContaining("more than the Rs. 20.00 open on the advance");

        // The cheque bounced: everything it settled opens again and the bank is restored.
        payments.reverse(finance, payment, new PayablesCommands.Reason("Returned cheque"), id());
        assertThat(open(a1)).isEqualByComparingTo("1180");
        assertThat(open(a2)).isEqualByComparingTo("590");
        assertThat(open(a3)).isEqualByComparingTo("118");
        assertThat(account("BANK", null)).isZero();
        assertThat(account("SUPPLIER_ADVANCES", null)).isZero();
        assertThat(account("ACCOUNTS_PAYABLE", null)).isEqualByComparingTo("-1888");
        var reversed = row("SELECT * FROM supplier_payments WHERE id=?", payment);
        assertThat(reversed).containsEntry("status", "REVERSED").containsEntry("reversal_reason", "Returned cheque");
        assertThat(dec(reversed.get("reversal_ap_amount"))).isEqualByComparingTo("1480");
        assertThat(dec(reversed.get("reversal_advance_amount"))).isEqualByComparingTo("20");
        assertThatThrownBy(() -> payments.reverse(finance, payment, new PayablesCommands.Reason("again"), id()))
                .hasMessageContaining("is reversed");
        assertThatThrownBy(() -> update("DELETE FROM payable_allocations WHERE tenant_id=?", t))
                .hasMessageContaining("immutable");
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void paymentsDatedInAClosedPeriodAreRefused() {
        String inv =
                str(expenseInvoice(supplier, "C-1", today(), null, expense("Water", "UTILITIES", "100", null)), "id");
        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?::date,true)", t, daysAgo(30));
        String payment = draftPayment(finance, payment(supplier, daysAgo(31), "118", alloc(inv, "118")));
        payments.submit(finance, payment, id());
        assertThatThrownBy(() -> payments.approve(finance2, payment, id())).hasMessageContaining("is closed");
        assertThat(row("SELECT status FROM supplier_payments WHERE id=?", payment))
                .containsEntry("status", "SUBMITTED");
        assertThat(open(inv)).isEqualByComparingTo("118");
        assertThat(count("SELECT COUNT(*) FROM payable_allocations WHERE tenant_id=?", t))
                .isZero();
    }

    @Test
    void settlementAccountsAreAssetAccountsAndOtherTenantsSeeNothing() throws Exception {
        assertThatThrownBy(() -> draftPayment(
                        finance,
                        new PayablesCommands.Payment(
                                supplier, today(), bd("1"), "CASH", "UTILITIES", "", "", List.of())))
                .hasMessageContaining("Settlement account UTILITIES is an expense account");
        assertThatThrownBy(() -> draftPayment(
                        finance,
                        new PayablesCommands.Payment(
                                supplier, today(), bd("1"), "CASH", "SUPPLIER_ADVANCES", "", "", List.of())))
                .hasMessageContaining("cannot settle a payment");
        String cash = draftPayment(
                finance,
                new PayablesCommands.Payment(supplier, today(), bd("5"), "CASH", "CASH", "PC-1", "", List.of()));
        assertThat(row("SELECT settlement_account FROM supplier_payments WHERE id=?", cash))
                .containsEntry("settlement_account", "CASH");
        String inv =
                str(expenseInvoice(supplier, "X-1", today(), null, expense("Water", "UTILITIES", "100", null)), "id");
        // Allocations to another supplier's invoice are refused.
        assertThatThrownBy(() -> draftPayment(finance, payment(unregistered, today(), "10", alloc(inv, "10"))))
                .hasMessageContaining("belongs to another supplier");
        var stranger = createUser(createTenant("Payables stranger").id(), "FINANCE");
        query(stranger, "/api/payables/invoices/" + inv).andExpect(status().isNotFound());
        query(stranger, "/api/payables/payments/" + cash).andExpect(status().isNotFound());
        command(stranger, "/api/payables/payments/" + cash + "/submit", null).andExpect(status().isNotFound());
        command(stranger, "/api/payables/payments", payment(supplier, today(), "1"))
                .andExpect(status().isNotFound());
        assertThat(((List<?>) json(query(stranger, "/api/payables/invoices")).get("items")))
                .isEmpty();
        @SuppressWarnings("unchecked")
        var page = (List<Map<String, Object>>)
                json(query(finance, "/api/payables/invoices?status=open")).get("items");
        assertThat(page).extracting(r -> r.get("id")).containsExactly(inv);
    }
}
