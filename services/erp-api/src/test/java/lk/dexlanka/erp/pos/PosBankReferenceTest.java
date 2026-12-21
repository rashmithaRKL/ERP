package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * MB-27c (V98): a bank transfer or QR reference pays one receipt per receiving account. A repeat at the till answers
 * 409 DUPLICATE_REFERENCE and sells nothing; a post-void refunds the tender in full and frees the reference for the
 * corrected sale. Card terminal references and approval codes are not unique and may repeat.
 */
class PosBankReferenceTest extends PosTestSupport {
    PosCommands.Tender bank(BigDecimal amount, String reference) {
        return new PosCommands.Tender(methods.get("BANK_QR"), amount, reference, null, null);
    }

    @Test
    void aBankTransferPaysOneReceiptUntilThatReceiptIsPostVoided() throws Exception {
        String lot = lot(bottle, "100", "10", null);
        var first = sale(sell(cart(null, line(bottle, "2")), total -> List.of(bank(total, "QR-55102"))));
        long sales = count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id());
        BigDecimal bankBefore = balance("BANK");

        var again = cart(null, line(bottle, "1"));
        BigDecimal total = quote(cashier, again);
        post(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, again, List.of(bank(total, " qr-55102 ")), total, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("bank transfer")));
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(sales);
        assertThat(onHand(lot)).isEqualByComparingTo("98");
        assertThat(balance("BANK")).isEqualByComparingTo(bankBefore);

        // Card slips repeat terminal references and approval codes.
        sell(cart(null, line(bottle, "1")), amount -> List.of(card(amount)));
        sell(cart(null, line(bottle, "1")), amount -> List.of(card(amount)));

        String approval = grant("VOID_SALE", str(first, "number"), dec(first.get("total_amount")));
        ok(
                cashier,
                "/api/pos/sales/" + first.get("id") + "/void",
                new PosCommands.PostVoid(session, "Rang the wrong size", approval));
        sell(cart(null, line(bottle, "3")), amount -> List.of(bank(amount, "QR-55102")));
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_sale_tenders WHERE tenant_id=? AND type='BANK' AND reference='QR-55102'",
                        t.id()))
                .isEqualTo(2);
        trialBalanceBalances();
    }
}
