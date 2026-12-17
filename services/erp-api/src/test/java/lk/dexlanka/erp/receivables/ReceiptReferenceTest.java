package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * MB-27c (V98): a bank transfer reference is recorded once per receiving account and a cheque number once per customer
 * (trimmed, any case); a repeat answers 409 with code DUPLICATE_REFERENCE and posts nothing; another workspace, another
 * account, a reversed receipt and cash references are not repeats.
 */
class ReceiptReferenceTest extends ReceivablesFixture {
    static final String RECEIPTS = "/api/receivables/receipts";

    ResultActions receipt(Actor who, String customerId, String method, String account, String reference)
            throws Exception {
        return command(
                who,
                RECEIPTS,
                new ReceivablesCommands.Receipt(
                        customerId, today.toString(), bd("100"), method, account, reference, "", List.of()));
    }

    static void duplicate(ResultActions result) throws Exception {
        result.andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"))
                .andExpect(jsonPath("$.field").value("reference"))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    long receipts() {
        return count("SELECT COUNT(*) FROM customer_receipts WHERE tenant_id=?", t);
    }

    long entries() {
        return count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=?", t);
    }

    @Test
    void aBankTransferReferenceIsRecordedOncePerReceivingAccount() throws Exception {
        var first = json(
                receipt(finance, customer, "BANK_TRANSFER", "BANK", "TT-9001").andExpect(status().isOk()));
        long receipts = receipts();
        long entries = entries();

        // The same transfer again, for any customer, in any case and with spaces: refused, nothing posted.
        duplicate(receipt(finance, other, "BANK_TRANSFER", "BANK", "  tt-9001 "));
        duplicate(receipt(finance2, customer, "BANK_TRANSFER", null, "TT-9001"));
        assertThat(receipts()).isEqualTo(receipts);
        assertThat(entries()).isEqualTo(entries);

        // Another receiving account and another method are different references.
        receipt(finance, customer, "BANK_TRANSFER", "CASH", "TT-9001").andExpect(status().isOk());
        receipt(finance, customer, "CHEQUE", "BANK", "TT-9001").andExpect(status().isOk());

        // Another workspace may hold the same reference.
        var elsewhere = createTenant("Other workspace");
        var foreignFinance = createUser(elsewhere.id(), "FINANCE");
        String foreignCustomer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Foreign customer','CUSTOMER')",
                foreignCustomer,
                elsewhere.id());
        receipt(foreignFinance, foreignCustomer, "BANK_TRANSFER", "BANK", "TT-9001")
                .andExpect(status().isOk());

        // Once the first receipt is reversed, the transfer can be recorded correctly.
        command(
                        finance,
                        RECEIPTS + "/" + first.get("id") + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Recorded against the wrong customer"))
                .andExpect(status().isOk());
        receipt(finance, other, "BANK_TRANSFER", "BANK", "TT-9001").andExpect(status().isOk());
        duplicate(receipt(finance, customer, "BANK_TRANSFER", "BANK", "tt-9001"));
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void aChequeNumberIsRecordedOncePerCustomerAndMayBePresentedAgainAfterItBounces() throws Exception {
        var first = json(
                receipt(finance, customer, "CHEQUE", "BANK", "Cheque 004417").andExpect(status().isOk()));
        // Another customer's cheque book may use the same number.
        receipt(finance, other, "CHEQUE", "BANK", "CHEQUE 004417").andExpect(status().isOk());
        // The same customer's cheque again, even into another account: refused.
        duplicate(receipt(finance, customer, "CHEQUE", "CASH", "cheque 004417"));

        command(
                        finance,
                        RECEIPTS + "/" + first.get("id") + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Cheque returned unpaid by the bank"))
                .andExpect(status().isOk());
        receipt(finance, customer, "CHEQUE", "BANK", "Cheque 004417").andExpect(status().isOk());
        assertThat(count(
                        "SELECT COUNT(*) FROM customer_receipts WHERE tenant_id=? AND customer_id=? AND upper(reference)='CHEQUE 004417'",
                        t,
                        customer))
                .isEqualTo(2);
    }

    @Test
    void cashOtherAndCardReferencesAndBlankReferencesMayRepeat() throws Exception {
        for (int i = 0; i < 2; i++) {
            receipt(finance, customer, "CASH", "CASH", "Counter book 12").andExpect(status().isOk());
            receipt(finance, customer, "OTHER", "BANK", "Adjustment").andExpect(status().isOk());
            receipt(finance, customer, "CARD", "BANK", "TID 0042").andExpect(status().isOk());
            receipt(finance, customer, "BANK_TRANSFER", "BANK", null).andExpect(status().isOk());
            receipt(finance, customer, "BANK_TRANSFER", "BANK", "   ").andExpect(status().isOk());
        }
        assertThat(receipts()).isEqualTo(10);
    }

    /** A retry with the same Idempotency-Key returns the stored receipt; it is not a repeated reference. */
    @Test
    void theRetryOfARecordedReceiptReplaysInsteadOfRefusingItsOwnReference() throws Exception {
        var body = new ReceivablesCommands.Receipt(
                customer, today.toString(), bd("100"), "BANK_TRANSFER", "BANK", "TT-7001", "", List.of());
        String key = id();
        Map<String, Object> first = json(command(finance, RECEIPTS, body, key).andExpect(status().isOk()));
        Map<String, Object> replay = json(command(finance, RECEIPTS, body, key).andExpect(status().isOk()));
        assertThat(replay.get("id")).isEqualTo(first.get("id"));
        assertThat(receipts()).isEqualTo(1);
    }
}
