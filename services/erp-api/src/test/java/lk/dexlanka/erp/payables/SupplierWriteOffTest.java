package lk.dexlanka.erp.payables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.admin.AdminCommands;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.tax.StatutoryCommands;
import lk.dexlanka.erp.tax.StatutoryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V48 supplier write-offs: an invoice remainder within the SUPPLIER_WRITE_OFF threshold posts on submit and settles the
 * invoice through a WRITE_OFF allocation; a larger one waits for an independent approver (never its creator, editor or
 * submitter, ADMIN included); return, edit, resubmit and cancel; reversal reopens the amount; the over-settlement
 * trigger; an unused advance written off to SUPPLIER_ADVANCE_LOSS; the bulk remainder write-off and its limit; input
 * tax and withholding tax untouched; closed periods; permissions, entitlement, other tenants and idempotent retries.
 */
class SupplierWriteOffTest extends PayablesFixture {
    private static final String WRITE_OFFS = "/api/payables/write-offs";

    @Autowired
    SupplierWriteOffService writeOffs;

    @Autowired
    StatutoryService statutory;

    /** An expense invoice of {@code net} + 18 % VAT dated 10 days ago, paid {@code paid} today; returns its id. */
    String partPaid(String reference, String net, String paid) {
        String invoice = str(
                expenseInvoice(supplier, reference, daysAgo(10), null, expense("Service", "UTILITIES", net, null)),
                "id");
        postedPayment(finance, finance2, payment(supplier, today(), paid, alloc(invoice, paid)));
        return invoice;
    }

    static SettlementCommands.WriteOff remainder(String invoice, String amount) {
        return new SettlementCommands.WriteOff("INVOICE", invoice, null, bd(amount), null, "Supplier rounding");
    }

    String number(Map<String, Object> result) {
        return str(result, "number");
    }

    @Test
    void aSmallRemainderPostsOnSubmitSettlesTheInvoiceAndReversesOnce() throws Exception {
        String invoice = partPaid("WO-1", "1000", "1170"); // 1,180 owed, 10 open
        long taxLines = count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=?", t);
        BigDecimal inputTax = account("INPUT_TAX", null);

        String key = id();
        var posted =
                json(command(finance, WRITE_OFFS, remainder(invoice, "10"), key).andExpect(status().isOk()));
        assertThat(json(command(finance, WRITE_OFFS, remainder(invoice, "10"), key)
                        .andExpect(status().isOk())))
                .containsEntry("id", posted.get("id"));
        command(finance, WRITE_OFFS, remainder(invoice, "9"), key).andExpect(status().isConflict());
        assertThat(posted).containsEntry("status", "POSTED");
        String wo = str(posted, "id");
        String number = number(posted);
        assertThat(number).startsWith("SWO-");
        assertThat(open(invoice)).isZero();
        assertThat(account("ACCOUNTS_PAYABLE", number)).isEqualByComparingTo("10");
        assertThat(account("PAYABLES_WRITE_OFF_INCOME", number)).isEqualByComparingTo("-10");
        assertThat(row("SELECT * FROM payable_allocations WHERE tenant_id=? AND write_off_id=?", t, wo))
                .containsEntry("source_type", "WRITE_OFF")
                .containsEntry("invoice_id", invoice);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND reference=? AND action='SUPPLIER_WRITE_OFF_AUTO_APPROVED'",
                        t,
                        number))
                .isEqualTo(1);
        // A write-off is not a tax document: the tax register and input tax are untouched.
        assertThat(count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=?", t)).isEqualTo(taxLines);
        assertThat(account("INPUT_TAX", null)).isEqualByComparingTo(inputTax);
        var detail = json(query(planner, "/api/payables/invoices/" + invoice));
        assertThat((List<?>) detail.get("writeOffs")).hasSize(1);
        assertThat(detail.get("settlements").toString()).contains(number);
        assertThat(json(query(warehouse, WRITE_OFFS + "/" + wo))).containsKey("target");

        // Nothing more is open: a second write-off is refused.
        command(finance, WRITE_OFFS, remainder(invoice, "1")).andExpect(status().isConflict());
        command(planner, WRITE_OFFS + "/" + wo + "/reverse", new PayablesCommands.Reason("No"))
                .andExpect(status().isForbidden());
        var reversed = json(command(admin, WRITE_OFFS + "/" + wo + "/reverse", new PayablesCommands.Reason("Mistake"))
                .andExpect(status().isOk()));
        assertThat(reversed).containsEntry("status", "REVERSED");
        assertThat(open(invoice)).isEqualByComparingTo("10");
        assertThat(account("ACCOUNTS_PAYABLE", number)).isZero();
        assertThat(account("PAYABLES_WRITE_OFF_INCOME", number)).isZero();
        command(finance, WRITE_OFFS + "/" + wo + "/reverse", new PayablesCommands.Reason("Again"))
                .andExpect(status().isConflict());
        // Over the open amount, or over what a draft payment leaves unplanned: refused.
        command(finance, WRITE_OFFS, remainder(invoice, "10.01")).andExpect(status().isConflict());
        String draft = draftPayment(finance, payment(supplier, today(), "4", alloc(invoice, "4")));
        command(finance, WRITE_OFFS, remainder(invoice, "7"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("no payment plans")));
        payments.cancel(finance, draft, new PayablesCommands.Reason("Not needed"), id());
        // The database refuses an over-settlement even without the command's checks.
        assertThatThrownBy(() -> update("""
                        INSERT INTO payable_allocations(id,tenant_id,supplier_id,invoice_id,source_type,write_off_id,amount,allocation_date)
                        VALUES(?,?,?,?,'WRITE_OFF',?,11,CURRENT_DATE)""", id(), t, supplier, invoice, wo))
                .hasMessageContaining("exceed the open amount");
        // A write-off row needs its write-off, and a refund row never names an invoice.
        assertThatThrownBy(() -> update(
                        "INSERT INTO payable_allocations(id,tenant_id,supplier_id,invoice_id,source_type,amount,allocation_date) VALUES(?,?,?,?,'WRITE_OFF',1,CURRENT_DATE)",
                        id(),
                        t,
                        supplier,
                        invoice))
                .hasMessageContaining("payable_allocations_source_shape");
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void aLargeWriteOffWaitsForAnIndependentApprover() throws Exception {
        String invoice = partPaid("WO-2", "10000", "5000"); // 11,800 owed, 6,800 open
        var submitted =
                json(command(finance, WRITE_OFFS, remainder(invoice, "6800")).andExpect(status().isOk()));
        String wo = str(submitted, "id");
        assertThat(submitted).containsEntry("status", "SUBMITTED");
        assertThat(open(invoice)).isEqualByComparingTo("6800");
        assertThat(account("PAYABLES_WRITE_OFF_INCOME", null)).isZero();
        // The state key: the other accountant may approve it, its creator may not.
        assertThat(((Number) settlement(finance2).get("awaiting_my_approval")).intValue())
                .isEqualTo(1);
        assertThat(((Number) settlement(finance).get("awaiting_my_approval")).intValue())
                .isZero();
        assertThat(((Number) settlement(finance).get("awaiting_approval")).intValue())
                .isEqualTo(1);
        assertThat(json(query(planner, "/api/state?days=14"))).doesNotContainKey("payables_settlement");
        assertThat(json(query(finance2, WRITE_OFFS + "/" + wo))).containsEntry("mayApprove", true);
        assertThat(json(query(finance, WRITE_OFFS + "/" + wo))).containsEntry("mayApprove", false);
        var mine = json(query(finance2, WRITE_OFFS + "?status=mine"));
        assertThat((List<?>) mine.get("items")).hasSize(1);

        command(finance, WRITE_OFFS + "/" + wo + "/approve", null).andExpect(status().isConflict()); // self-approval
        command(planner, WRITE_OFFS + "/" + wo + "/approve", null).andExpect(status().isForbidden());
        command(warehouse, WRITE_OFFS + "/" + wo + "/approve", null).andExpect(status().isForbidden());
        // Returned with a reason, edited and submitted again by the accountant: still not theirs to approve.
        command(finance2, WRITE_OFFS + "/" + wo + "/return", new PayablesCommands.Reason("Agree 6,000 only"))
                .andExpect(status().isOk());
        command(finance2, WRITE_OFFS + "/" + wo + "/approve", null).andExpect(status().isConflict());
        command(finance, WRITE_OFFS + "/" + wo, new SettlementCommands.WriteOffEdit(bd("6000"), null, "Agreed"))
                .andExpect(status().isOk());
        command(finance, WRITE_OFFS + "/" + wo + "/submit", null).andExpect(status().isOk());
        command(finance, WRITE_OFFS + "/" + wo + "/approve", null).andExpect(status().isConflict());
        String key = id();
        var approved = json(
                command(finance2, WRITE_OFFS + "/" + wo + "/approve", null, key).andExpect(status().isOk()));
        assertThat(json(command(finance2, WRITE_OFFS + "/" + wo + "/approve", null, key)
                        .andExpect(status().isOk())))
                .isEqualTo(approved);
        assertThat(approved).containsEntry("status", "POSTED");
        assertThat(row("SELECT approved_by FROM supplier_write_offs WHERE id=?", wo))
                .containsEntry("approved_by", finance2.id());
        assertThat(open(invoice)).isEqualByComparingTo("800");
        assertThat(account("PAYABLES_WRITE_OFF_INCOME", null)).isEqualByComparingTo("-6000");

        // Finance and administrators only approve write-offs; an administrator never approves its own.
        command(
                        admin,
                        "/api/admin/approval-policies/SUPPLIER_WRITE_OFF",
                        new AdminCommands.Policy(true, null, List.of("PLANNER")))
                .andExpect(status().isConflict());
        command(
                        admin,
                        "/api/admin/approval-policies/SUPPLIER_WRITE_OFF",
                        new AdminCommands.Policy(true, null, List.of("FINANCE")))
                .andExpect(status().isOk());
        var own = json(command(admin, WRITE_OFFS, remainder(invoice, "800")).andExpect(status().isOk()));
        assertThat(own).containsEntry("status", "SUBMITTED"); // every write-off now needs a second person
        command(admin, WRITE_OFFS + "/" + own.get("id") + "/approve", null).andExpect(status().isConflict());
        command(admin2, WRITE_OFFS + "/" + own.get("id") + "/approve", null).andExpect(status().isOk());
        assertThat(open(invoice)).isZero();
        var policy = json(query(planner, WRITE_OFFS + "/policy"));
        assertThat(policy).containsEntry("customized", true).containsEntry("documentType", "SUPPLIER_WRITE_OFF");
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void anUnusedAdvanceIsWrittenOffAndThePaymentCannotBeReversedUnderIt() throws Exception {
        String pay = postedPayment(finance, finance2, payment(supplier, today(), "300")); // a 300 advance
        var advance = new SettlementCommands.WriteOff("ADVANCE", null, pay, bd("100"), null, "Supplier closed down");
        var posted = json(command(finance, WRITE_OFFS, advance).andExpect(status().isOk()));
        assertThat(posted).containsEntry("status", "POSTED");
        String number = number(posted);
        assertThat(account("SUPPLIER_ADVANCE_LOSS", number)).isEqualByComparingTo("100");
        assertThat(account("SUPPLIER_ADVANCES", number)).isEqualByComparingTo("-100");
        @SuppressWarnings("unchecked")
        var payment = (Map<String, Object>)
                json(query(finance, "/api/payables/payments/" + pay)).get("payment");
        assertThat(dec(payment.get("advance_open"))).isEqualByComparingTo("200");
        command(finance, WRITE_OFFS, new SettlementCommands.WriteOff("ADVANCE", null, pay, bd("250"), null, "Too much"))
                .andExpect(status().isConflict());
        command(finance, WRITE_OFFS, new SettlementCommands.WriteOff("ADVANCE", "x", pay, bd("1"), null, "Both"))
                .andExpect(status().isConflict());
        // The payment's reversal waits until the write-off is reversed.
        command(finance, "/api/payables/payments/" + pay + "/reverse", new PayablesCommands.Reason("Bounced"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString(number)));
        writeOffs.reverse(finance, str(posted, "id"), new PayablesCommands.Reason("Supplier reopened"), id());
        payments.reverse(finance, pay, new PayablesCommands.Reason("Bounced"), id());
        assertThat(account("SUPPLIER_ADVANCES", null)).isZero();
        assertThat(account("SUPPLIER_ADVANCE_LOSS", null)).isZero();

        // Only one write-off in progress per invoice; a cancelled one is final.
        String invoice = partPaid("WO-3", "10000", "5000");
        var first =
                json(command(finance, WRITE_OFFS, remainder(invoice, "6000")).andExpect(status().isOk()));
        command(finance2, WRITE_OFFS, remainder(invoice, "100"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString(number(first))));
        command(finance, WRITE_OFFS + "/" + first.get("id") + "/cancel", new PayablesCommands.Reason("Disputed"))
                .andExpect(status().isOk());
        command(finance2, WRITE_OFFS + "/" + first.get("id") + "/approve", null).andExpect(status().isConflict());
        command(finance, WRITE_OFFS + "/" + first.get("id") + "/submit", null).andExpect(status().isConflict());
        assertThat(open(invoice)).isEqualByComparingTo("6800");
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void theBulkActionWritesOffPartPaidRemaindersWithinTheLimit() throws Exception {
        String a = partPaid("B-1", "1000", "1170"); // 10 open
        String b = partPaid("B-2", "1000", "1150"); // 30 open
        String c = partPaid("B-3", "1000", "1000"); // 180 open, above the limit
        String unpaid =
                str(expenseInvoice(supplier, "B-4", daysAgo(3), null, expense("Small", "UTILITIES", "10", null)), "id");
        var candidates = json(query(planner, WRITE_OFFS + "/remainders?maxAmount=50"));
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) candidates.get("items");
        assertThat(items).extracting(r -> r.get("id")).containsExactlyInAnyOrder(a, b);
        assertThat(dec(candidates.get("total"))).isEqualByComparingTo("40");

        var bulk = new SettlementCommands.BulkWriteOff(bd("50"), supplier, null, "Remittance rounding", List.of(a, b));
        command(planner, WRITE_OFFS + "/bulk", bulk).andExpect(status().isForbidden());
        String key = id();
        var done = json(command(finance, WRITE_OFFS + "/bulk", bulk, key).andExpect(status().isOk()));
        assertThat(json(command(finance, WRITE_OFFS + "/bulk", bulk, key).andExpect(status().isOk())))
                .isEqualTo(done);
        assertThat(((Number) done.get("count")).intValue()).isEqualTo(2);
        assertThat(((Number) done.get("posted")).intValue()).isEqualTo(2);
        assertThat(dec(done.get("total"))).isEqualByComparingTo("40");
        assertThat(open(a)).isZero();
        assertThat(open(b)).isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM supplier_write_offs WHERE tenant_id=? AND bulk_limit=50 AND status='POSTED'",
                        t))
                .isEqualTo(2);
        // Above the limit, or never paid at all: the whole batch is refused.
        command(
                        finance,
                        WRITE_OFFS + "/bulk",
                        new SettlementCommands.BulkWriteOff(bd("50"), null, null, "Rounding", List.of(c)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("limit")));
        command(
                        finance,
                        WRITE_OFFS + "/bulk",
                        new SettlementCommands.BulkWriteOff(bd("50"), null, null, "Rounding", List.of(unpaid)))
                .andExpect(status().isConflict());
        assertThat(open(c)).isEqualByComparingTo("180");
        // The CSV export lists them.
        var csv = query(finance, WRITE_OFFS + "/export?status=POSTED")
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(csv.lines().count()).isEqualTo(3);
        assertThat(csv).contains("Invoice remainder").contains("Remittance rounding");
    }

    @Test
    void withholdingAndInputTaxStayUntouched() throws Exception {
        String code = str(
                statutory.createWithholdingCode(
                        finance,
                        new StatutoryCommands.WithholdingCode(
                                "WHT-FICTIONAL", "Fictional service WHT", bd("5"), "2020-01-01", "NET", null),
                        id()),
                "id");
        statutory.updatePartnerWithholding(
                finance, supplier, new StatutoryCommands.PartnerWithholding(true, code, null, null, null), id());
        String invoice = str(
                expenseInvoice(supplier, "WHT-WO", daysAgo(5), null, expense("Service", "UTILITIES", "1000", null)),
                "id");
        postedPayment(finance, finance2, payment(supplier, today(), "1170", alloc(invoice, "1170")));
        long certificates = count("SELECT COUNT(*) FROM wht_certificates WHERE tenant_id=?", t);
        assertThat(certificates).isEqualTo(1);
        BigDecimal wht = account("WHT_PAYABLE", null);
        BigDecimal inputTax = account("INPUT_TAX", null);
        long taxLines = count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=?", t);

        var posted = json(command(finance, WRITE_OFFS, remainder(invoice, "10")).andExpect(status().isOk()));
        assertThat(posted).containsEntry("status", "POSTED");
        assertThat(open(invoice)).isZero();
        assertThat(count("SELECT COUNT(*) FROM wht_certificates WHERE tenant_id=?", t))
                .isEqualTo(certificates);
        assertThat(account("WHT_PAYABLE", null)).isEqualByComparingTo(wht);
        assertThat(account("INPUT_TAX", null)).isEqualByComparingTo(inputTax);
        assertThat(count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=?", t)).isEqualTo(taxLines);
    }

    @Test
    void closedPeriodsOtherTenantsRolesAndTheModule() throws Exception {
        String invoice = partPaid("WO-5", "10000", "5000");
        // A closed period covering the write-off date refuses it, at submit and at approval.
        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?::date,true)", t, daysAgo(8));
        command(
                        finance,
                        WRITE_OFFS,
                        new SettlementCommands.WriteOff("INVOICE", invoice, null, bd("10"), daysAgo(9), "Old"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("closed")));
        var waiting = json(command(
                        finance,
                        WRITE_OFFS,
                        new SettlementCommands.WriteOff("INVOICE", invoice, null, bd("6800"), daysAgo(7), "Dispute"))
                .andExpect(status().isOk()));
        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?::date,true)", t, daysAgo(6));
        String wo = str(waiting, "id");
        command(finance2, WRITE_OFFS + "/" + wo + "/approve", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("closed")));
        assertThat(row("SELECT status FROM supplier_write_offs WHERE id=?", wo)).containsEntry("status", "SUBMITTED");
        command(finance2, WRITE_OFFS + "/" + wo + "/return", new PayablesCommands.Reason("Redate it"))
                .andExpect(status().isOk());
        command(finance, WRITE_OFFS + "/" + wo, new SettlementCommands.WriteOffEdit(bd("6800"), today(), "Dispute"))
                .andExpect(status().isOk());
        command(finance, WRITE_OFFS + "/" + wo + "/submit", null).andExpect(status().isOk());
        command(finance2, WRITE_OFFS + "/" + wo + "/approve", null).andExpect(status().isOk());
        command(
                        finance,
                        WRITE_OFFS,
                        new SettlementCommands.WriteOff(
                                "INVOICE",
                                invoice,
                                null,
                                bd("1"),
                                java.time.LocalDate.parse(today()).plusDays(1).toString(),
                                "Future"))
                .andExpect(status().isConflict());

        // Readers: finance, admin, planner and warehouse; other roles 403; writers: finance and admin only.
        for (var reader : List.of(admin, finance, planner, warehouse))
            for (String path : List.of(
                    WRITE_OFFS,
                    WRITE_OFFS + "/" + wo,
                    WRITE_OFFS + "/policy",
                    WRITE_OFFS + "/remainders?maxAmount=10",
                    WRITE_OFFS + "/export",
                    "/api/payables/refunds",
                    "/api/payables/refunds/export")) query(reader, path).andExpect(status().isOk());
        for (var outsider : List.of(sales, viewer, qa)) {
            query(outsider, WRITE_OFFS).andExpect(status().isForbidden());
            query(outsider, "/api/payables/refunds").andExpect(status().isForbidden());
        }
        for (var noPost : List.of(planner, warehouse, sales))
            command(noPost, WRITE_OFFS, remainder(invoice, "1")).andExpect(status().isForbidden());

        // Another tenant sees nothing of it.
        var other = createUser(createTenant("Other write-off workspace").id(), "FINANCE");
        query(other, WRITE_OFFS + "/" + wo).andExpect(status().isNotFound());
        command(other, WRITE_OFFS + "/" + wo + "/reverse", new PayablesCommands.Reason("No"))
                .andExpect(status().isNotFound());
        command(other, WRITE_OFFS, remainder(invoice, "1")).andExpect(status().isNotFound());
        assertThat((List<?>) json(query(other, WRITE_OFFS)).get("items")).isEmpty();

        // The workspace's plan must include the Finance module.
        String plan = "plan-" + id();
        update(
                "INSERT INTO subscription_plans(id,code,name,modules) VALUES(?,?,'No finance',ARRAY['SALES_PROCUREMENT']::text[])",
                plan,
                "NOFIN_" + id().substring(0, 8).toUpperCase(java.util.Locale.ROOT));
        update(
                "INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,reason) VALUES(?,?,?,platform_business_date(),'No finance')",
                id(),
                t,
                plan);
        query(finance, WRITE_OFFS)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
        command(finance, "/api/payables/refunds/" + wo + "/reverse", new PayablesCommands.Reason("No"))
                .andExpect(status().isForbidden());
        assertThat(json(query(admin, "/api/state?days=14"))).doesNotContainKey("payables_settlement");
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> settlement(Actor viewer) throws Exception {
        return (Map<String, Object>) json(query(viewer, "/api/state?days=14")).get("payables_settlement");
    }
}
