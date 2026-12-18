package lk.dexlanka.erp.tax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.payables.PayableInvoiceService;
import lk.dexlanka.erp.payables.PayablesCommands;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.receivables.CreditNoteService;
import lk.dexlanka.erp.receivables.InvoiceService;
import lk.dexlanka.erp.receivables.ReceivablesCommands;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/**
 * V71 IRD filing: VAT return cages, Schedules 01/02/04 in the IRD layout and file names, the SSCL return and the
 * profile, from one month of invoices: a sale of 1,000 + 18% to a buyer with a TIN, a sale of 500 + 18% to a buyer
 * without one, a 100 allowance credit note on the first sale, and a 200 + 18% supplier expense invoice.
 */
class IrdFilingTest extends IntegrationTestBase {
    @Autowired
    TaxAdminService taxAdmin;

    @Autowired
    InvoiceService invoices;

    @Autowired
    CreditNoteService credits;

    @Autowired
    PayableInvoiceService payables;

    @Autowired
    IrdFiling ird;

    String t, period;
    Actor admin, finance, planner;
    LocalDate today;

    @BeforeEach
    void month() {
        t = createTenant("IRD fixture").id();
        admin = createUser(t, "ADMIN");
        finance = createUser(t, "FINANCE");
        planner = createUser(t, "PLANNER");
        today = Store.today();
        period = IrdRules.month(YearMonth.from(today)).code();
        String registered = partner("Registered Buyer (Pvt) Ltd", "CUSTOMER", "114455667");
        String walkIn = partner("Walk-in Buyer", "CUSTOMER", null);
        String supplier = partner("Power Supplier Ltd", "SUPPLIER", "223344556");
        update(
                "INSERT INTO gl_accounts(id,tenant_id,code,name,type) VALUES(?,?,'UTILITIES','Electricity and water','EXPENSE')",
                id(),
                t);
        String vat = str(
                taxAdmin.createCode(
                        admin,
                        new TaxCommands.Code(
                                "VAT18",
                                "VAT 18",
                                "BOTH",
                                "STANDARD",
                                null,
                                null,
                                List.of(new TaxCommands.Component("VAT", false, "2020-01-01", bd("18")))),
                        id()),
                "id");
        taxAdmin.updateSettings(admin, new TaxCommands.Settings(false, "PER_LINE", vat, vat, null), id());
        String first = sale(registered, "Moulded caps", "1000");
        sale(walkIn, "Bottle preforms", "500");
        String line = (String)
                row("SELECT id FROM customer_invoice_lines WHERE tenant_id=? AND invoice_id=? AND line_no=1", t, first)
                        .get("id");
        credits.issue(
                finance,
                new ReceivablesCommands.CreditNote(
                        first,
                        "ALLOWANCE",
                        null,
                        today.toString(),
                        "Price allowance agreed",
                        List.of(new ReceivablesCommands.CreditLine(line, bd("100"), null))),
                id());
        payables.createExpense(
                finance,
                new PayablesCommands.ExpenseInvoice(
                        supplier,
                        "PS-INV-77",
                        today.toString(),
                        null,
                        "Electricity",
                        List.of(new PayablesCommands.ExpenseLine("Electricity", "UTILITIES", bd("200"), vat))),
                id());
    }

    private String partner(String name, String type, String tin) {
        String id = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type,payment_days,tax_id,tax_registered) VALUES(?,?,?,?,30,?,?)",
                id,
                t,
                name,
                type,
                tin,
                tin != null);
        return id;
    }

    private String sale(String customer, String description, String amount) {
        var line = new ReceivablesCommands.InvoiceLine(
                null, description, bd("1"), "ea", new BigDecimal(amount), null, null, null);
        String invoice = str(
                invoices.create(
                        finance,
                        new ReceivablesCommands.Invoice(customer, today.toString(), null, null, "", List.of(line)),
                        id()),
                "id");
        invoices.post(finance, invoice, id());
        return invoice;
    }

    @SuppressWarnings("unchecked")
    private static BigDecimal cage(Map<String, Object> vr, String cage) {
        return ((List<Map<String, Object>>) vr.get("cages"))
                .stream()
                        .filter(c -> cage.equals(c.get("cage")))
                        .map(c -> (BigDecimal) c.get("value"))
                        .findFirst()
                        .orElseThrow();
    }

    @Test
    void schedulesKeepTheBuyerAndSupplierAsPostedAfterTheirTinChanges() {
        String supplierInvoice = str(
                row("SELECT id FROM supplier_invoices WHERE tenant_id=? AND supplier_reference='PS-INV-77'", t), "id");
        String vat = str(row("SELECT id FROM tax_codes WHERE tenant_id=? AND code='VAT18'", t), "id");
        payables.debitNote(
                finance,
                supplierInvoice,
                new PayablesCommands.DebitNote(bd("50"), "Overcharge", "PS-CN-1", today.toString(), vat),
                id());
        // V100: the schedules are regenerated after the buyer and the supplier changed name and TIN.
        update(
                "UPDATE partners SET name=name||' renamed',tax_id=CASE WHEN tax_id IS NULL THEN NULL ELSE '999888777' END WHERE tenant_id=?",
                t);
        var month = IrdRules.month(YearMonth.from(today));
        assertThat(ird.schedule01(finance, month))
                .extracting(r -> r.get("tin") + ":" + r.get("name"))
                .contains("114455667:Registered Buyer (Pvt) Ltd")
                .noneMatch(r -> r.contains("999888777") || r.contains("renamed"));
        assertThat(ird.schedule02(finance, month))
                .extracting(r -> r.get("tin") + ":" + r.get("name"))
                .containsExactly("223344556:Power Supplier Ltd");
        assertThat(ird.schedule04(finance, month))
                .extracting(r -> r.get("tin") + ":" + r.get("issued"))
                .containsExactlyInAnyOrder("114455667:Y", "223344556:N");
    }

    @Test
    void fillsTheVatReturnCagesFromTheSchedules() {
        var vr = ird.vatReturn(finance, period, null);
        // 1,000 + 500 less the 100 credit note; output tax 180 + 90 − 18.
        assertThat(cage(vr, "A")).isEqualByComparingTo("1400");
        assertThat(cage(vr, "0")).isEqualByComparingTo("252");
        assertThat(cage(vr, "3")).isEqualByComparingTo("252");
        assertThat(cage(vr, "I")).isEqualByComparingTo("200");
        assertThat(cage(vr, "6")).isEqualByComparingTo("36");
        assertThat(cage(vr, "13")).isEqualByComparingTo("36");
        assertThat(cage(vr, "16")).isEqualByComparingTo("216");
        assertThat(cage(vr, "15")).isEqualByComparingTo("0");
        // Brought-forward input tax (cage 10) is absorbed up to the output tax.
        var withCarry = ird.vatReturn(finance, period, bd("300"));
        assertThat(cage(withCarry, "12")).isEqualByComparingTo("252");
        assertThat(cage(withCarry, "14")).isEqualByComparingTo("84");
        assertThat(cage(withCarry, "16")).isEqualByComparingTo("0");
        @SuppressWarnings("unchecked")
        var warnings = (List<String>) vr.get("warnings");
        assertThat(warnings)
                .anyMatch(w -> w.contains(IrdRules.INCLUSIVE_TIN))
                .anyMatch(w -> w.contains("company's TIN"));
    }

    @Test
    void writesTheSchedulesInTheIrdLayoutOnceTheTinIsSet() throws Exception {
        mvc.perform(get("/api/tax/ird/schedules/01").param("period", period).with(as(finance)))
                .andExpect(status().isConflict());
        mvc.perform(
                        post("/api/tax/ird/profile")
                                .with(as(finance))
                                .with(csrf())
                                .header("Idempotency-Key", id())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"companyTin\":\"12345\",\"vatFiling\":\"MONTHLY\",\"ssclActivity\":\"MANUFACTURE\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        post("/api/tax/ird/profile")
                                .with(as(finance))
                                .with(csrf())
                                .header("Idempotency-Key", id())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"companyTin\":\"100200300\",\"vatFiling\":\"MONTHLY\",\"ssclActivity\":\"MANUFACTURE\"}"))
                .andExpect(status().isOk());

        String date = today.toString().replace("-", "");
        String us = IrdRules.date(today);
        String sch01 = mvc.perform(
                        get("/api/tax/ird/schedules/01").param("period", period).with(as(finance)))
                .andExpect(status().isOk())
                .andExpect(header().string(
                                "Content-Disposition",
                                containsString("100200300_VAT_SCHEDULE01_" + period + "_" + date + "_ORIGINAL_V1.csv")))
                .andReturn()
                .getResponse()
                .getContentAsString();
        var lines = sch01.strip().split("\r\n");
        assertThat(lines[0])
                .isEqualTo("Serial No,Invoice Date,Tax Invoice No,Purchaser's TIN,Name of the Purchaser,Description,"
                        + "Value of supply,VAT Amount");
        assertThat(lines).hasSize(3);
        assertThat(lines[1])
                .startsWith("1," + us + ",")
                .contains(",114455667,Registered Buyer (Pvt) Ltd,Moulded caps,1000.00,180.00");
        assertThat(lines[2])
                .isEqualTo("2," + IrdRules.date(IrdRules.parse(period).to()) + ",INCL01_" + period + ","
                        + IrdRules.INCLUSIVE_TIN + ",Inclusive Invoices at 18%,Total of VAT-inclusive invoices at 18%,"
                        + "500.00,90.00");

        String sch02 = mvc.perform(
                        get("/api/tax/ird/schedules/02").param("period", period).with(as(finance)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(sch02.strip().split("\r\n")[1])
                .isEqualTo("1," + us + ",PS-INV-77,223344556,Power Supplier Ltd,Electricity,200.00,36.00,0.00");

        String sch04 = mvc.perform(
                        get("/api/tax/ird/schedules/04").param("period", period).with(as(finance)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(sch04.strip().split("\r\n")[1])
                .startsWith("1,114455667," + us + ",")
                .endsWith(",100.00,18.00,Y");

        assertThat(count(
                        "SELECT COUNT(*) FROM tax_schedule_exports WHERE tenant_id=? AND schedule LIKE 'IRD_VAT_SCHEDULE%'",
                        t))
                .isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='IRD_SCHEDULE_EXPORTED'", t))
                .isEqualTo(3);

        mvc.perform(get("/api/tax/ird/vat-return").param("period", period).with(as(planner)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/tax/ird/vat-return").param("period", "2655").with(as(finance)))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/tax/ird/vat-return").param("period", period).with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.company_tin").value("100200300"))
                .andExpect(jsonPath("$.schedules[0].file_name", containsString("_VAT_SCHEDULE01_")));
    }

    @Test
    void computesSsclOnTheLiableShareOfTurnover() {
        var sscl = ird.ssclReturn(finance, period);
        // Turnover 1,500 − 100 = 1,400; manufacture: 85% liable = 1,190; 2.5% = 29.75.
        assertThat((BigDecimal) sscl.get("turnover")).isEqualByComparingTo("1400");
        assertThat((BigDecimal) sscl.get("liable")).isEqualByComparingTo("1190");
        assertThat((BigDecimal) sscl.get("levy")).isEqualByComparingTo("29.75");
        assertThat(sscl.get("registration_required")).isEqualTo(false);
        @SuppressWarnings("unchecked")
        var months = (List<Map<String, Object>>) sscl.get("months");
        assertThat(months).hasSize(3);
    }

    @Test
    void addsTheIrdViewToTheAskErpTaxReport() throws Exception {
        String month = today.getMonth().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) + " "
                + today.getYear();
        mvc.perform(post("/api/assistant/ask")
                        .with(as(finance))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Tax report for " + month + " as a PDF\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report.kind").value("TAX"))
                .andExpect(jsonPath("$.report.tables", hasItem(containsString("IRD VAT return"))))
                .andExpect(jsonPath("$.report.tables", hasItem(containsString("SSCL return"))))
                .andExpect(jsonPath("$.report.tables", hasItem(containsString("IRD due dates"))))
                .andExpect(jsonPath("$.report.findings", hasItem(containsString("cage 16 (tax payable) is"))))
                .andExpect(jsonPath("$.report.files.length()").value(0));
        ird.updateProfile(finance, new TaxCommands.IrdProfile("100200300", "MONTHLY", "MANUFACTURE"), id());
        mvc.perform(post("/api/assistant/ask")
                        .with(as(finance))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Tax report for " + month + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report.files.length()").value(3))
                .andExpect(jsonPath("$.report.files[0].fileName", containsString("100200300_VAT_SCHEDULE01_")));
    }
}
