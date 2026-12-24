package lk.dexlanka.erp.tax;

import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import lk.dexlanka.erp.catalog.CatalogCommands;
import lk.dexlanka.erp.catalog.CatalogService;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.payables.PayableInvoiceService;
import lk.dexlanka.erp.payables.PayablesCommands;
import lk.dexlanka.erp.payables.SupplierPaymentService;
import lk.dexlanka.erp.platform.SeedsWorkspace;
import lk.dexlanka.erp.platform.Store;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Fictional V41 supplier, invoice, WHT profile and certificate. The newer LK version remains available for preview. */
@Component
@Order(DemoSeed.ORDER + 410)
@SeedsWorkspace(DemoPersonas.TENANT)
class StatutoryDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(StatutoryDemoSeed.class);
    private static final String TENANT = DemoPersonas.TENANT;
    private static final String PREFIX = "demo-v41-";

    private final Store store;
    private final CatalogService catalog;
    private final TaxAdminService taxAdmin;
    private final StatutoryService statutory;
    private final PayableInvoiceService invoices;
    private final SupplierPaymentService payments;
    private final TransactionTemplate transaction;
    private final boolean demo;

    StatutoryDemoSeed(
            Store store,
            CatalogService catalog,
            TaxAdminService taxAdmin,
            StatutoryService statutory,
            PayableInvoiceService invoices,
            SupplierPaymentService payments,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.store = store;
        this.catalog = catalog;
        this.taxAdmin = taxAdmin;
        this.statutory = statutory;
        this.invoices = invoices;
        this.payments = payments;
        this.transaction = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || store.list("SELECT 1 FROM tenants WHERE id=?", TENANT).isEmpty()) return;
        try {
            transaction.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Statutory tax demo data (V41) was not added: {}", e.getMessage());
        }
    }

    void seed() {
        if (!store.list(
                        "SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE ? LIMIT 1",
                        TENANT,
                        PREFIX + "%")
                .isEmpty()) return;
        if (store.list("SELECT 1 FROM users WHERE tenant_id=? AND id=?", TENANT, DemoPersonas.FINANCE.id())
                .isEmpty()) return;

        var admin = DemoPersonas.ADMIN;
        var finance = DemoPersonas.FINANCE;
        LocalDate today = Store.today();
        LocalDate previousMonth = today.withDayOfMonth(1).minusDays(1);
        LocalDate date = store.list(
                                "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                                TENANT,
                                previousMonth)
                        .isEmpty()
                ? previousMonth
                : today;
        String paidOn = date.toString();
        if (store.list(
                        "SELECT 1 FROM tax_settings WHERE tenant_id=? AND in_company(tax_settings.company_id) AND regime IS NOT NULL",
                        TENANT)
                .isEmpty()) {
            taxAdmin.applyTemplate(admin, SriLankaTaxRegime.CODE, PREFIX + "template");
        }
        String supplier = str(
                catalog.partner(
                        admin,
                        new CatalogCommands.Partner(
                                "Sahana Tooling Services (demo)",
                                "SUPPLIER",
                                "billing@sahana-tooling.example",
                                14,
                                null,
                                null,
                                null,
                                "TIN-DEMO-41001",
                                null),
                        PREFIX + "supplier"),
                "id");
        String withholdingCode = str(
                statutory.createWithholdingCode(
                        finance,
                        new StatutoryCommands.WithholdingCode(
                                "WHT-DEMO", "Fictional demo withholding", new BigDecimal("5"), paidOn, "NET", null),
                        PREFIX + "code"),
                "id");
        statutory.updatePartnerWithholding(
                finance,
                supplier,
                new StatutoryCommands.PartnerWithholding(true, withholdingCode, null, null, null),
                PREFIX + "profile");
        var invoice = invoices.createExpense(
                finance,
                new PayablesCommands.ExpenseInvoice(
                        supplier,
                        "STS-DEMO-41001",
                        paidOn,
                        null,
                        "Fictional tooling calibration",
                        List.of(new PayablesCommands.ExpenseLine(
                                "Calibration service", "MAINTENANCE_EXPENSE", new BigDecimal("120000"), null))),
                PREFIX + "invoice");
        BigDecimal gross = new BigDecimal(invoice.get("totalAmount").toString());
        String payment = str(
                payments.create(
                        finance,
                        new PayablesCommands.Payment(
                                supplier,
                                paidOn,
                                gross,
                                "BANK_TRANSFER",
                                "BANK",
                                "STS-DEMO-PAY",
                                "Fictional withholding example",
                                List.of(new PayablesCommands.Allocation(str(invoice, "id"), gross))),
                        PREFIX + "payment"),
                "id");
        var submitted = payments.submit(finance, payment, PREFIX + "submit");
        if ("SUBMITTED".equals(submitted.get("status"))) {
            payments.approve(admin, payment, PREFIX + "approve");
        }
    }
}
