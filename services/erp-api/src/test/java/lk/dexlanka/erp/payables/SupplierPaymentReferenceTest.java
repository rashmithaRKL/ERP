package lk.dexlanka.erp.payables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

/**
 * MB-27c (V98): a cheque number or bank transfer reference is used by one supplier payment per paying account and
 * method (drafts included, so a duplicate is caught before approval); cancelling or reversing frees it; payment runs,
 * whose payments share the run number as their default reference, are not affected.
 */
class SupplierPaymentReferenceTest extends PayablesFixture {
    static final String PAYMENTS = "/api/payables/payments";

    ResultActions draft(Actor who, String supplierId, String method, String account, String reference)
            throws Exception {
        return command(
                who,
                PAYMENTS,
                new PayablesCommands.Payment(
                        supplierId, today(), bd("100"), method, account, reference, "", List.of()));
    }

    static void duplicate(ResultActions result) throws Exception {
        result.andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"))
                .andExpect(jsonPath("$.detail").isNotEmpty());
    }

    @Test
    void aChequeNumberIsWrittenOncePerAccountUntilItsPaymentIsCancelled() throws Exception {
        String first = str(
                json(draft(finance, supplier, "CHEQUE", "BANK", "CHQ 100200").andExpect(status().isOk())), "id");
        long payments = count("SELECT COUNT(*) FROM supplier_payments WHERE tenant_id=?", t);

        // Our cheque book: the number is taken for every supplier, in any case.
        duplicate(draft(finance, unregistered, "CHEQUE", "BANK", " chq 100200"));
        duplicate(draft(finance2, supplier, "CHEQUE", null, "CHQ 100200"));
        assertThat(count("SELECT COUNT(*) FROM supplier_payments WHERE tenant_id=?", t))
                .isEqualTo(payments);
        // Editing another draft onto the taken number is refused too.
        String other = str(
                json(draft(finance, unregistered, "BANK_TRANSFER", "BANK", "SLIPS-1")
                        .andExpect(status().isOk())),
                "id");
        duplicate(command(
                finance,
                PAYMENTS + "/" + other,
                new PayablesCommands.Payment(
                        unregistered, today(), bd("100"), "CHEQUE", "BANK", "CHQ 100200", "", List.of())));

        // Another paying account or method is another reference.
        draft(finance, supplier, "CHEQUE", "CASH", "CHQ 100200").andExpect(status().isOk());
        draft(finance, supplier, "BANK_TRANSFER", "BANK", "CHQ 100200").andExpect(status().isOk());

        // A cancelled draft frees its number.
        command(finance, PAYMENTS + "/" + first + "/cancel", new PayablesCommands.Reason("Cheque spoiled"))
                .andExpect(status().isOk());
        draft(finance, unregistered, "CHEQUE", "BANK", "CHQ 100200").andExpect(status().isOk());
    }

    @Test
    void aPostedTransferReferenceIsFreedByItsReversal() throws Exception {
        String paid = postedPayment(
                finance,
                finance2,
                new PayablesCommands.Payment(
                        supplier, today(), bd("100"), "BANK_TRANSFER", "BANK", "SLIPS-2612-0001", "", List.of()));
        duplicate(draft(finance, unregistered, "BANK_TRANSFER", "BANK", "SLIPS-2612-0001"));
        payments.reverse(finance2, paid, new PayablesCommands.Reason("Transfer returned by the bank"), id());
        draft(finance, unregistered, "BANK_TRANSFER", "BANK", "SLIPS-2612-0001").andExpect(status().isOk());
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void cashAndCardReferencesMayRepeatAndAPaymentRunSharesItsNumber() throws Exception {
        for (int i = 0; i < 2; i++) {
            draft(finance, supplier, "CASH", "CASH", "Petty cash").andExpect(status().isOk());
            draft(finance, supplier, "CARD", "BANK", "Company card").andExpect(status().isOk());
        }
        String a = str(
                expenseInvoice(supplier, "RUN-A", daysAgo(10), daysAgo(1), expense("A", "UTILITIES", "100", null)),
                "id");
        String b = str(
                expenseInvoice(unregistered, "RUN-B", daysAgo(10), daysAgo(1), expense("B", "UTILITIES", "50", null)),
                "id");
        var run = json(command(
                        finance,
                        "/api/payables/payment-runs",
                        new PayablesCommands.Run(
                                today(),
                                today(),
                                "BANK_TRANSFER",
                                null,
                                null,
                                null,
                                null,
                                "Weekly run",
                                List.of(
                                        new PayablesCommands.RunPayment(supplier, null, List.of(alloc(a, "118"))),
                                        new PayablesCommands.RunPayment(unregistered, null, List.of(alloc(b, "50"))))))
                .andExpect(status().isOk()));
        assertThat(rows("SELECT reference FROM supplier_payments WHERE tenant_id=? AND run_id=?", t, run.get("id")))
                .hasSize(2)
                .allSatisfy(r -> assertThat(r.get("reference")).isEqualTo(run.get("number")));
    }
}
