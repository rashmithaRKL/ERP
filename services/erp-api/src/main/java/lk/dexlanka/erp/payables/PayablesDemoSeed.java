package lk.dexlanka.erp.payables;

import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.catalog.CatalogCommands;
import lk.dexlanka.erp.catalog.CatalogService;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.SeedsWorkspace;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.procurement.ProcurementCommands;
import lk.dexlanka.erp.procurement.PurchaseOrderService;
import lk.dexlanka.erp.procurement.ReceivingService;
import lk.dexlanka.erp.procurement.SupplierInvoiceService;
import lk.dexlanka.erp.quality.QualityCommands;
import lk.dexlanka.erp.quality.QualityService;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxCommands;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V27 demo data (fictional), through the real commands as the demo personas: a PET resin purchase order in bags from
 * Lanka Polymer Trading (received, released by quality and invoiced in bags with VAT), a utility invoice without a
 * purchase order from a fictional utility supplier (due within the week), an overdue tooling-repair invoice from
 * EcoPack Corrugators, a payment to Lanka Polymer Trading that settles the resin invoice and leaves an advance (created
 * by the accountant, approved by the administrator), and a payment for the overdue invoice awaiting approval.
 * Idempotent: skipped once any {@code demo-v27-} key exists; everything commits in one transaction of its own.
 */
@Component
@Order(DemoSeed.ORDER + 270)
@SeedsWorkspace(DemoPersonas.TENANT)
public class PayablesDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(PayablesDemoSeed.class);
    private static final String T = DemoPersonas.TENANT;

    private final Store s;
    private final PurchaseOrderService orders;
    private final ReceivingService receiving;
    private final QualityService quality;
    private final SupplierInvoiceService poInvoices;
    private final CatalogService catalog;
    private final TaxAdminService taxAdmin;
    private final PayableInvoiceService invoices;
    private final SupplierPaymentService payments;
    private final TransactionTemplate tx;
    private final boolean demo;

    PayablesDemoSeed(
            Store s,
            PurchaseOrderService orders,
            ReceivingService receiving,
            QualityService quality,
            SupplierInvoiceService poInvoices,
            CatalogService catalog,
            TaxAdminService taxAdmin,
            PayableInvoiceService invoices,
            SupplierPaymentService payments,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.orders = orders;
        this.receiving = receiving;
        this.quality = quality;
        this.poInvoices = poInvoices;
        this.catalog = catalog;
        this.taxAdmin = taxAdmin;
        this.invoices = invoices;
        this.payments = payments;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Payables demo data (V27) was not added: {}", e.getMessage());
        }
    }

    /** Seeds the demo tenant once (public for the demo seed test, which runs it inside a rolled-back transaction). */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v27-%' LIMIT 1", T)
                .isEmpty()) return;
        for (String id : List.of("resinco", "packco", "pet"))
            if (s.list(
                            "SELECT 1 FROM partners WHERE tenant_id=? AND id=? UNION ALL SELECT 1 FROM items WHERE tenant_id=? AND id=?",
                            T,
                            id,
                            T,
                            id)
                    .isEmpty()) return;
        var admin = DemoPersonas.ADMIN;
        var finance = DemoPersonas.FINANCE;
        LocalDate today = Store.today();

        // 1. PET resin bought in 25 kg bags, received and released, invoiced in bags with VAT.
        String po = str(
                orders.create(
                        DemoPersonas.PLANNER,
                        new ProcurementCommands.Order(
                                "resinco",
                                "LPT-Q-2611",
                                today.plusDays(3).toString(),
                                "PET resin for the 1.5 L bottle campaign",
                                List.of(new ProcurementCommands.OrderLine(
                                        null, "pet", new BigDecimal("8"), "bag", new BigDecimal("13000"), null))),
                        "demo-v27-po"),
                "id");
        orders.submit(DemoPersonas.PLANNER, po, "demo-v27-po-submit");
        orders.approve(admin, po, "demo-v27-po-approve");
        String line = str(
                s.one(
                        "SELECT id FROM purchase_order_lines WHERE tenant_id=? AND in_company(purchase_order_lines.company_id) AND purchase_order_id=? AND line_no=1",
                        T,
                        po),
                "id");
        String warehouse = str(
                s.one(
                        "SELECT id FROM warehouses WHERE tenant_id=? AND kind='RAW' AND active ORDER BY name,id LIMIT 1",
                        T),
                "id");
        var received = receiving.receive(
                DemoPersonas.WAREHOUSE,
                po,
                new ProcurementCommands.GoodsReceipt(
                        warehouse,
                        "LPT-DN-48211",
                        List.of(new ProcurementCommands.ReceiptLine(line, new BigDecimal("8"), "bag", "LPT-P2611-07"))),
                "demo-v27-receipt");
        @SuppressWarnings("unchecked")
        var receipt = ((List<Map<String, Object>>) received.get("receipts")).getFirst();
        String inspection = str(
                s.one(
                        "SELECT id FROM inspections WHERE tenant_id=? AND in_company(inspections.company_id) AND lot_id=?",
                        T,
                        receipt.get("lotId")),
                "id");
        quality.inspect(
                DemoPersonas.QUALITY,
                inspection,
                new QualityCommands.Inspect("PASSED", "Moisture and IV within specification", null),
                "demo-v27-inspect");
        var resinInvoice = poInvoices.match(
                finance,
                po,
                new ProcurementCommands.SupplierInvoice(
                        "LPT-INV-30917",
                        today.minusDays(2).toString(),
                        "Invoice in bags as delivered",
                        List.of(new ProcurementCommands.InvoiceLine(
                                str(receipt, "id"), new BigDecimal("8"), new BigDecimal("13000"), "bag", null)),
                        null),
                "demo-v27-po-invoice");

        // 2. A utility invoice without a purchase order, from a fictional utility supplier.
        String utility = str(
                catalog.partner(
                        admin,
                        new CatalogCommands.Partner(
                                "Meegoda Power & Water Services (demo)",
                                "SUPPLIER",
                                "billing@meegoda-utilities.example",
                                14,
                                null,
                                null,
                                null,
                                "VAT-DEMO-27001",
                                null),
                        "demo-v27-utility-supplier"),
                "id");
        var vat = s.list("SELECT id FROM tax_codes WHERE tenant_id=? AND code='VAT-STD' AND active", T);
        if (!vat.isEmpty())
            taxAdmin.updatePartnerTax(
                    admin,
                    utility,
                    new TaxCommands.PartnerTax(true, null, null, null, str(vat.getFirst(), "id")),
                    "demo-v27-utility-tax");
        String utilities =
                s.list("SELECT 1 FROM gl_accounts WHERE tenant_id=? AND code='UTILITIES_EXPENSE' AND active", T)
                                .isEmpty()
                        ? "MAINTENANCE_EXPENSE"
                        : "UTILITIES_EXPENSE";
        invoices.createExpense(
                finance,
                new PayablesCommands.ExpenseInvoice(
                        utility,
                        "MPW-2611-0457",
                        today.minusDays(9).toString(),
                        null,
                        "Factory electricity and water, last month",
                        List.of(
                                new PayablesCommands.ExpenseLine(
                                        "Electricity, 41,300 kWh", utilities, new BigDecimal("1652000"), null),
                                new PayablesCommands.ExpenseLine(
                                        "Water and sewerage", utilities, new BigDecimal("86500"), null))),
                "demo-v27-utility-invoice");

        // 3. An overdue service invoice (tooling repair) from EcoPack Corrugators.
        var overdue = invoices.createExpense(
                finance,
                new PayablesCommands.ExpenseInvoice(
                        "packco",
                        "EPC-SRV-1182",
                        today.minusDays(50).toString(),
                        today.minusDays(20).toString(),
                        "Die-cutting tool repair",
                        List.of(new PayablesCommands.ExpenseLine(
                                "Carton die-cutting tool repair",
                                "MAINTENANCE_EXPENSE",
                                new BigDecimal("74500"),
                                null))),
                "demo-v27-overdue-invoice");

        // 4. A posted payment that settles the resin invoice and leaves an advance (approved by the administrator).
        BigDecimal resinTotal = new BigDecimal(resinInvoice.get("totalAmount").toString());
        String paid = str(
                payments.create(
                        finance,
                        new PayablesCommands.Payment(
                                "resinco",
                                today.minusDays(1).toString(),
                                resinTotal.add(new BigDecimal("50000")),
                                "BANK_TRANSFER",
                                "BANK",
                                "SLIPS-2611-0193",
                                "Includes an advance for the next PET delivery",
                                List.of(new PayablesCommands.Allocation(str(resinInvoice, "id"), resinTotal))),
                        "demo-v27-payment-advance"),
                "id");
        payments.submit(finance, paid, "demo-v27-payment-advance-submit");
        payments.approve(admin, paid, "demo-v27-payment-advance-approve");

        // 5. A payment for the overdue invoice, awaiting approval.
        BigDecimal overdueTotal = new BigDecimal(overdue.get("totalAmount").toString());
        String waiting = str(
                payments.create(
                        finance,
                        new PayablesCommands.Payment(
                                "packco",
                                today.toString(),
                                overdueTotal,
                                "CHEQUE",
                                "BANK",
                                "CHQ 004318",
                                "",
                                List.of(new PayablesCommands.Allocation(str(overdue, "id"), overdueTotal))),
                        "demo-v27-payment-waiting"),
                "id");
        payments.submit(finance, waiting, "demo-v27-payment-waiting-submit");
    }
}
