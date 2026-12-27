package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * V135 (B6a): a register's receipt language. English by default (registers created before V135 and commands that
 * leave it out), set on create and edit, kept by an edit that leaves it out, refused when unknown, and carried to
 * everything a till prints from: the till read, the sale receipt and its reprint, the return receipt, the register
 * list and the offline pack.
 */
class ReceiptLanguageTest extends PosTestSupport {

    PosCommands.Register withLanguage(PosCommands.Register c, String language) {
        return new PosCommands.Register(
                c.code(),
                c.name(),
                c.warehouseId(),
                c.receiptPrefix(),
                c.receiptWidth(),
                c.headerText(),
                c.footerText(),
                c.pricesIncludeTax(),
                c.maxDiscountPct(),
                c.secondPersonOverride(),
                c.varianceThreshold(),
                c.cashOutLimit(),
                c.active(),
                null,
                null,
                language);
    }

    String stored(String registerId) {
        return str(
                row("SELECT receipt_language FROM pos_registers WHERE tenant_id=? AND id=?", t.id(), registerId),
                "receipt_language");
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> listed(String registerId) throws Exception {
        return ((List<Map<String, Object>>) get(manager, "/api/pos/registers").get("items"))
                .stream()
                        .filter(r -> registerId.equals(r.get("id")))
                        .findFirst()
                        .orElseThrow();
    }

    @Test
    void aRegisterPrintsInEnglishUntilItsLanguageIsSetAndKeepsItOnLaterEdits() throws Exception {
        assertThat(stored(register)).isEqualTo("EN");
        assertThat(listed(register)).containsEntry("receipt_language", "EN");

        ok(manager, "/api/pos/registers/" + register, withLanguage(registerCommand("FC", "FC", true), "TA"));
        assertThat(stored(register)).isEqualTo("TA");
        // The V84 and V99 shapes leave the language out: an edit keeps it.
        ok(manager, "/api/pos/registers/" + register, registerCommand("FC", "FC", true));
        assertThat(stored(register)).isEqualTo("TA");
        assertThat(listed(register)).containsEntry("receipt_language", "TA");

        command(manager, "/api/pos/registers/" + register, withLanguage(registerCommand("FC", "FC", true), "FR"))
                .andExpect(status().isBadRequest());
        command(manager, "/api/pos/registers", withLanguage(registerCommand("XX", "XX", true), "si"))
                .andExpect(status().isBadRequest());
        assertThat(stored(register)).isEqualTo("TA");

        String bilingual =
                str(ok(manager, "/api/pos/registers", withLanguage(registerCommand("BI", "BI", true), "EN_SI")), "id");
        assertThat(stored(bilingual)).isEqualTo("EN_SI");
        String plain = str(ok(manager, "/api/pos/registers", registerCommand("EN", "EN", true)), "id");
        assertThat(stored(plain)).isEqualTo("EN");
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyPrintedDocumentOfTheTillCarriesTheLanguage() throws Exception {
        ok(manager, "/api/pos/registers/" + register, withLanguage(registerCommand("FC", "FC", true), "SI"));

        var till = get(cashier, "/api/pos/till?registerId=" + register);
        assertThat((Map<String, Object>) till.get("register")).containsEntry("receipt_language", "SI");

        lot(bottle, "50", "12", null);
        var receipt = sell(cart(null, line(bottle, "2")), total -> List.of(cash("100")));
        String saleId = str(sale(receipt), "id");
        assertThat(sale(receipt)).containsEntry("receipt_language", "SI");
        var reprint = ok(cashier, "/api/pos/sales/" + saleId + "/reprint", new PosCommands.Reprint("Customer copy"));
        assertThat(sale(reprint)).containsEntry("receipt_language", "SI");

        var pack = get(cashier, "/api/pos/offline/pack?registerId=" + register + "&deviceId=device-aaaa-0135");
        assertThat((Map<String, Object>) pack.get("register")).containsEntry("receipt_language", "SI");

        // A return of the sale prints in the register's language too.
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        var lines = List.of(new PosCommands.ReturnLine(lineId, null, null, null, bd("1"), null, null));
        var quote = ok(cashier, "/api/pos/returns/quote", new PosCommands.ReturnQuote(session, saleId, null, lines));
        String approval = null;
        if (Boolean.TRUE.equals(quote.get("approval_required"))) {
            var needed = (Map<String, Object>) quote.get("approval");
            approval = grant(str(needed, "action"), str(needed, "subject"), dec(needed.get("amount")));
        }
        var returned = ok(
                cashier,
                "/api/pos/returns",
                new PosCommands.Return(
                        session,
                        saleId,
                        null,
                        "Customer changed their mind",
                        approval,
                        lines,
                        List.of(new PosCommands.Refund(methods.get("CASH"), dec(quote.get("total_amount")), null))));
        var printed = get(manager, "/api/pos/returns/" + str((Map<String, Object>) returned.get("return"), "id"));
        assertThat((Map<String, Object>) printed.get("return")).containsEntry("receipt_language", "SI");
    }
}
