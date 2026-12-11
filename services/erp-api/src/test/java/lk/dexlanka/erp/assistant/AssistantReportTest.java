package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.receivables.InvoiceService;
import lk.dexlanka.erp.receivables.ReceivablesCommands;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxCommands;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;

@TestPropertySource(properties = "app.assistant.openrouter-api-key=")
class AssistantReportTest extends IntegrationTestBase {
    private static final String BASE = "/api/assistant";
    private final ObjectMapper json = new ObjectMapper();

    @Autowired
    TaxAdminService taxAdmin;

    @Autowired
    InvoiceService invoices;

    String t, customer;
    Actor admin, finance, viewer, salesRep;
    LocalDate today;

    @BeforeEach
    void invoicedSale() {
        t = createTenant("Report fixture").id();
        admin = createUser(t, "ADMIN");
        finance = createUser(t, "FINANCE");
        viewer = createUser(t, "VIEWER");
        salesRep = createUser(t, "SALES");
        today = Store.today();
        customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type,payment_days) VALUES(?,?,'Fictional <Buyer> & Co','CUSTOMER',30)",
                customer,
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
        taxAdmin.updateSettings(admin, new TaxCommands.Settings(false, "PER_LINE", vat, null, null), id());
        var line =
                new ReceivablesCommands.InvoiceLine(null, "Mould trial", bd("1"), "ea", bd("1000"), null, null, null);
        String invoice = str(
                invoices.create(
                        finance,
                        new ReceivablesCommands.Invoice(customer, today.toString(), null, "REF", "", List.of(line)),
                        id()),
                "id");
        invoices.post(finance, invoice, id());
    }

    @Test
    void buildsATaxReportWithFindingsAndAnAuditedPdfForItsOwnerOnly() throws Exception {
        var answer = json(ask(
                        finance, "Can you generate a tax report for this month, analyse the taxes and give me a PDF?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report.kind").value("TAX"))
                .andExpect(jsonPath("$.facts[0].label").value("Net VAT payable"))
                .andExpect(jsonPath("$.facts[0].value").value(containsString("180.00")))
                .andExpect(jsonPath("$.report.findings", hasItem(containsString("Output VAT exceeds input VAT"))))
                .andExpect(jsonPath("$.report.tables", hasItem(containsString("Tax by code"))))
                .andExpect(jsonPath("$.explanation").isEmpty()));
        @SuppressWarnings("unchecked")
        String id = (String) ((java.util.Map<String, Object>) answer.get("report")).get("id");

        var pdf = mvc.perform(get(BASE + "/reports/" + id + "/pdf").with(as(finance)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andExpect(header().string("Content-Disposition", containsString(".pdf")))
                .andReturn()
                .getResponse()
                .getContentAsByteArray();
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ASSISTANT_REPORT_EXPORTED'",
                        t))
                .isEqualTo(1);

        var colleague = createUser(t, "FINANCE");
        mvc.perform(get(BASE + "/reports/" + id + "/pdf").with(as(colleague))).andExpect(status().isNotFound());
        var foreign = createUser(createTenant().id(), "FINANCE");
        mvc.perform(get(BASE + "/reports/" + id + "/pdf").with(as(foreign))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/reports/" + id + "/pdf")).andExpect(status().isUnauthorized());
    }

    @Test
    void refusesFiguresTheRoleCannotOpenAndOffersTheReportsItCan() throws Exception {
        ask(viewer, "Generate a tax report")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report").isEmpty())
                .andExpect(jsonPath("$.facts.length()").value(0))
                .andExpect(jsonPath("$.summary").value(containsString("Your role cannot open")));
        ask(salesRep, "Profit and loss report for last quarter")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report").isEmpty());
        ask(salesRep, "Receivables report")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report.kind").value("RECEIVABLES"))
                .andExpect(jsonPath("$.facts[0].value").value(containsString("1,180.00")));

        // The overview shows only the areas the role can open: no tax or ledger figures for a viewer.
        String overview = ask(viewer, "Give me a full business report")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report.kind").value("OVERVIEW"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(overview).doesNotContain("VAT", "180.00", "Receivables");
    }

    @Test
    void salesReportListsAndFollowUpsKeepTheReport() throws Exception {
        ask(finance, "Sales report this month as pdf")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report.kind").value("SALES"))
                .andExpect(jsonPath("$.facts[0].value").value(containsString("1,000.00")))
                .andExpect(jsonPath("$.report.findings", hasItem(containsString("Fictional <Buyer> & Co"))));
        ask(finance, "and last month?", "Tax report for this month")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report.kind").value("TAX"))
                .andExpect(jsonPath("$.contextQuestion").value("Tax report for last month"));
        ask(finance, "What reports can you generate?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report").isEmpty())
                .andExpect(jsonPath("$.steps", hasItem(containsString("Tax report"))));
        // Help questions about reports still get help, not a report.
        ask(finance, "How do I find the tax report?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report").isEmpty());
        ask(finance, "Tax report from 2026-05-01 to 2026-01-01")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report").isEmpty());
    }

    @Test
    void everyReportBuildsForAnAdministratorAndRendersAsPdf() throws Exception {
        for (ReportKind kind : ReportKind.values()) {
            var answer = json(ask(admin, kind.title + " for this year")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.report.kind").value(kind.name())));
            @SuppressWarnings("unchecked")
            String id = (String) ((java.util.Map<String, Object>) answer.get("report")).get("id");
            byte[] pdf = mvc.perform(get(BASE + "/reports/" + id + "/pdf").with(as(admin)))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray();
            assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
            String dump = System.getProperty("report.dump");
            if (dump != null) java.nio.file.Files.write(java.nio.file.Path.of(dump, kind.name() + ".pdf"), pdf);
        }
    }

    private ResultActions ask(Actor actor, String question) throws Exception {
        return ask(actor, question, null);
    }

    private ResultActions ask(Actor actor, String question, String context) throws Exception {
        var body = new HashMap<String, Object>();
        body.put("question", question);
        if (context != null) body.put("contextQuestion", context);
        return mvc.perform(post(BASE + "/ask")
                .with(as(actor))
                .with(csrf())
                .header("Idempotency-Key", id())
                .contentType("application/json")
                .content(json.writeValueAsString(body)));
    }
}
