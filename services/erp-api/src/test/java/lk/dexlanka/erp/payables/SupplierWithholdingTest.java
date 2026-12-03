package lk.dexlanka.erp.payables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.tax.StatutoryCommands;
import lk.dexlanka.erp.tax.StatutoryService;
import lk.dexlanka.erp.tax.TaxCommands;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SupplierWithholdingTest extends PayablesFixture {
    private static final String TAX = "/api/tax/withholding";

    @Autowired
    StatutoryService statutory;

    @Test
    void approvalPostsNetBankAndOneCertificateThenReversalClearsTheLiability() throws Exception {
        profile("NET", null, null, null);
        String invoice = invoice("WHT-EXAMPLE-41");
        var allocation = alloc(invoice, "590");
        var preview = json(command(
                        finance,
                        TAX + "/preview",
                        new StatutoryCommands.WithholdingPreview(
                                supplier,
                                today(),
                                bd("700"),
                                List.of(new StatutoryCommands.Allocation(invoice, bd("590")))))
                .andExpect(status().isOk()));
        assertThat(dec(preview.get("tax"))).isEqualByComparingTo("25");
        assertThat(dec(preview.get("net"))).isEqualByComparingTo("675");

        String id = draftPayment(finance, payment(supplier, today(), "700", allocation));
        payments.submit(finance, id, id());
        assertThat(count("SELECT COUNT(*) FROM wht_certificates WHERE tenant_id=?", t))
                .isZero();

        String key = id();
        String approvePath = "/api/payables/payments/" + id + "/approve";
        var posted = json(command(finance2, approvePath, null, key).andExpect(status().isOk()));
        assertThat(json(command(finance2, approvePath, null, key).andExpect(status().isOk())))
                .isEqualTo(posted);
        String reference = str(posted, "number");
        assertThat(account("ACCOUNTS_PAYABLE", reference)).isEqualByComparingTo("590");
        assertThat(account("SUPPLIER_ADVANCES", reference)).isEqualByComparingTo("110");
        assertThat(account("BANK", reference)).isEqualByComparingTo("-675");
        assertThat(account("WHT_PAYABLE", reference)).isEqualByComparingTo("-25");
        var certificate = row("SELECT * FROM wht_certificates WHERE tenant_id=? AND payment_id=?", t, id);
        String certificateId = str(certificate, "id");
        String certificateNumber = str(certificate, "number");
        assertThat(certificateNumber).matches("WHT-[0-9]{4}-000001");
        assertThat(dec(certificate.get("base"))).isEqualByComparingTo("500");
        assertThat(decimal(
                        "SELECT SUM(tax) FROM tax_lines WHERE tenant_id=? AND source_type='SUPPLIER_PAYMENT_WHT'", t))
                .isEqualByComparingTo("25");

        var wht = json(query(finance, "/api/tax/schedules/wht" + dates()));
        assertThat(dec(map(wht, "totals").get("tax"))).isEqualByComparingTo("25");
        assertThat(dec(map(wht, "ledger").get("difference"))).isZero();
        assertThat(wht.get("rows").toString()).contains(certificateNumber);
        var input = json(query(finance, "/api/tax/schedules/vat-input" + dates()));
        assertThat(dec(map(input, "totals").get("vat"))).isEqualByComparingTo("180");
        assertThat(dec(map(input, "ledger").get("difference"))).isZero();

        query(finance, TAX + "/certificates/" + certificateId + "/export")
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(certificateNumber)));
        query(finance, "/api/tax/schedules/wht/export" + dates()).andExpect(status().isOk());
        assertThat(count("SELECT COUNT(*) FROM tax_schedule_exports WHERE tenant_id=?", t))
                .isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='TAX_SCHEDULE_EXPORTED'", t))
                .isEqualTo(1);
        query(planner, TAX + "/certificates/" + certificateId).andExpect(status().isForbidden());
        query(planner, "/api/tax/schedules/wht" + dates()).andExpect(status().isForbidden());
        assertThat(json(query(planner, TAX + "/payments/" + id))).doesNotContainKey("certificate");
        var outsider = createUser(createTenant("Other WHT workspace").id(), "FINANCE");
        query(outsider, TAX + "/certificates/" + certificateId).andExpect(status().isNotFound());
        query(outsider, TAX + "/payments/" + id).andExpect(status().isNotFound());
        command(
                        outsider,
                        TAX + "/partners/" + supplier,
                        new StatutoryCommands.PartnerWithholding(false, null, null, null, null))
                .andExpect(status().isNotFound());

        payments.reverse(finance2, id, new PayablesCommands.Reason("Fictional bank reversal"), id());
        assertThat(account("WHT_PAYABLE", null)).isZero();
        assertThat(account("BANK", null)).isZero();
        assertThat(open(invoice)).isEqualByComparingTo("1180");
        assertThat(row("SELECT status FROM wht_certificates WHERE id=?", certificateId))
                .containsEntry("status", "CANCELLED");
        assertThat(decimal("SELECT SUM(tax) FROM tax_lines WHERE tenant_id=? AND direction='WITHHELD'", t))
                .isZero();
        var reversed = json(query(finance, "/api/tax/schedules/wht" + dates()));
        assertThat(dec(map(reversed, "totals").get("tax"))).isZero();
        assertThat(dec(map(reversed, "ledger").get("difference"))).isZero();
        assertThat(reversed.get("rows").toString()).contains("REVERSAL");
    }

    @Test
    void withholdingLiabilityCannotBeRemappedToAnAsset() throws Exception {
        profile("NET", null, null, null);
        String code = str(row("SELECT id FROM tax_codes WHERE tenant_id=? AND code='WHT-FICTIONAL'", t), "id");
        command(
                        finance,
                        "/api/tax/codes/" + code,
                        new TaxCommands.CodeUpdate("Fictional WHT", "PURCHASES", "BANK", "BANK", true))
                .andExpect(status().isConflict());
        assertThat(row("SELECT input_account_code FROM tax_codes WHERE id=?", code))
                .containsEntry("input_account_code", "WHT_PAYABLE");
    }

    @Test
    void exemptionDatesAndGrossBasisFollowThePaymentDate() throws Exception {
        String date = daysAgo(2);
        profile("GROSS", "EXEMPT-FICTIONAL-41", daysAgo(3), date);
        String invoice = invoice("WHT-EXEMPT-41");
        var allocation = alloc(invoice, "100");
        String exempt = postedPayment(finance, finance2, payment(supplier, date, "100", allocation));
        assertThat(count("SELECT COUNT(*) FROM wht_certificates WHERE payment_id=?", exempt))
                .isZero();
        String exemptNumber = str(row("SELECT number FROM supplier_payments WHERE id=?", exempt), "number");
        assertThat(account("BANK", exemptNumber)).isEqualByComparingTo("-100");
        String after = postedPayment(finance, finance2, payment(supplier, today(), "100", allocation));
        assertThat(decimal("SELECT tax FROM wht_certificates WHERE payment_id=?", after))
                .isEqualByComparingTo("5");

        String advance = postedPayment(finance, finance2, payment(supplier, today(), "100"));
        assertThat(count("SELECT COUNT(*) FROM wht_certificates WHERE payment_id=?", advance))
                .isZero();
        assertThat(journalImbalance()).isZero();
    }

    private String invoice(String reference) {
        return str(
                expenseInvoice(
                        supplier,
                        reference,
                        daysAgo(5),
                        null,
                        expense("Fictional maintenance service", "UTILITIES", "1000", null)),
                "id");
    }

    private void profile(String base, String reference, String from, String to) {
        String code = str(
                statutory.createWithholdingCode(
                        finance,
                        new StatutoryCommands.WithholdingCode(
                                "WHT-FICTIONAL", "Fictional service WHT", bd("5"), "2020-01-01", base, null),
                        id()),
                "id");
        statutory.updatePartnerWithholding(
                finance, supplier, new StatutoryCommands.PartnerWithholding(true, code, reference, from, to), id());
    }

    private static String dates() {
        return "?from=" + daysAgo(6) + "&to=" + today();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> value, String key) {
        return (Map<String, Object>) value.get(key);
    }
}
