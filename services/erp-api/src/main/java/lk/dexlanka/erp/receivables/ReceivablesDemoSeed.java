package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.Actor;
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

/**
 * V26 demo data (fictional), posted by the accountant persona through the real commands from the existing demo
 * deliveries, so that the Receivables page, ageing and statements show something:
 *
 * <ul>
 *   <li>Ceylon Beverage Industries: an invoice for two bottle deliveries (VAT 18 %), paid by a bank transfer that is
 *       Rs. 150,000 more than the invoice; the rest is held as an advance.
 *   <li>Island Consumer Products: an invoice for the bottle and cap deliveries plus a freight charge line, a price
 *       allowance credit note on the caps, and a part payment (partly paid).
 *   <li>Lanka Fresh Dairy (tax-exempt): an invoice for the food boxes and the bottles kept after the customer return,
 *       dated 40 days back so it is overdue (1-30 days).
 *   <li>Serendib Foods: an invoice dated 75 days back (31-60 days overdue) and a draft for a later delivery.
 * </ul>
 *
 * Backdated invoices are marked as demonstration dates in their notes. Other demo deliveries stay uninvoiced ("ready to
 * invoice"). Idempotent: skipped once any {@code demo-v26-} key exists; runs in its own transaction.
 */
@Component
@Order(DemoSeed.ORDER + 260)
@SeedsWorkspace(DemoPersonas.TENANT)
public class ReceivablesDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(ReceivablesDemoSeed.class);
    private static final Actor FINANCE = DemoPersonas.FINANCE;
    private static final String T = DemoPersonas.TENANT;

    private final Store s;
    private final InvoiceService invoices;
    private final CreditNoteService creditNotes;
    private final ReceiptService receipts;
    private final TransactionTemplate tx;
    private final boolean demo;

    ReceivablesDemoSeed(
            Store s,
            InvoiceService invoices,
            CreditNoteService creditNotes,
            ReceiptService receipts,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.invoices = invoices;
        this.creditNotes = creditNotes;
        this.receipts = receipts;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        if (s.list("SELECT 1 FROM users WHERE id=?", FINANCE.id()).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Receivables demo data (V26) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v26-} command has run. */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v26-%' LIMIT 1", T)
                .isEmpty()) return;
        LocalDate today = Store.today();

        // Ceylon: paid by a transfer that also leaves an advance.
        LocalDate ceylonDate = open(today.minusDays(20));
        String ceylon = invoice(
                "ceylon",
                "ceylon",
                ceylonDate,
                "CBI/PO/2026/0418",
                "",
                List.of(delivery("DN-DEMO-1"), delivery("DN-DEMO-3")));
        var ceylonGross = gross(ceylon);
        receipts.record(
                FINANCE,
                new ReceivablesCommands.Receipt(
                        "ceylon",
                        open(today.minusDays(5)).toString(),
                        ceylonGross.add(new BigDecimal("150000.00")),
                        "BANK_TRANSFER",
                        "BANK",
                        "CBI-TT-55102",
                        "Settles the invoice; the rest is an advance for the next shipment",
                        null),
                "demo-v26-receipt-ceylon");

        // Island: deliveries plus freight, a price allowance on the caps, then a part payment.
        LocalDate islandDate = open(today.minusDays(12));
        String island = invoice(
                "island",
                "island",
                islandDate,
                "PO-ICP-7741",
                "Freight to the Katugastota distribution centre charged separately.",
                List.of(
                        delivery("DN-DEMO-S1"),
                        delivery("DN-DEMO-S2"),
                        new ReceivablesCommands.InvoiceLine(
                                null,
                                "Freight: Ekala to Katugastota, two lorry loads",
                                new BigDecimal("2"),
                                "trip",
                                new BigDecimal("9250.00"),
                                null,
                                null,
                                "SALES_REVENUE")));
        String capsLine = str(
                s.one(
                        "SELECT l.id FROM customer_invoice_lines l JOIN deliveries d ON d.tenant_id=l.tenant_id AND in_company(d.company_id) AND d.id=l.delivery_id WHERE l.tenant_id=? AND in_company(l.company_id) AND l.invoice_id=? AND d.reference='DN-DEMO-S2'",
                        T,
                        island),
                "id");
        creditNotes.issue(
                FINANCE,
                new ReceivablesCommands.CreditNote(
                        island,
                        "ALLOWANCE",
                        null,
                        open(today.minusDays(8)).toString(),
                        "Price allowance agreed for 2,000 caps with faded print",
                        List.of(new ReceivablesCommands.CreditLine(
                                capsLine, new BigDecimal("3900.00"), "Allowance: 2,000 caps at Rs. 1.95"))),
                "demo-v26-credit-island");
        receipts.record(
                FINANCE,
                new ReceivablesCommands.Receipt(
                        "island",
                        open(today.minusDays(2)).toString(),
                        new BigDecimal("120000.00"),
                        "CHEQUE",
                        "BANK",
                        "Cheque 004417",
                        "Part payment",
                        List.of(new ReceivablesCommands.Allocation(island, new BigDecimal("120000.00")))),
                "demo-v26-receipt-island");

        // Lanka Fresh Dairy (exempt): overdue 1-30 days; the 300 returned bottles were deducted before invoicing.
        invoice(
                "lakfood",
                "lakfood",
                open(today.minusDays(40)),
                "LFD-2026-118",
                "Demonstration date: backdated so that the ageing shows an overdue invoice.",
                List.of(delivery("DN-DEMO-S3"), delivery("DN-DEMO-S4")));

        // Serendib: overdue 31-60 days, and a draft for the next delivery.
        invoice(
                "serendib",
                "serendib",
                open(today.minusDays(75)),
                "SF/PUR/54980",
                "Demonstration date: backdated so that the ageing shows an older overdue invoice.",
                List.of(delivery("DN-DEMO-2")));
        invoices.create(
                FINANCE,
                new ReceivablesCommands.Invoice(
                        "serendib", today.toString(), null, "SF/PUR/55020", "", List.of(delivery("DN-DEMO-4"))),
                "demo-v26-invoice-serendib-draft");
    }

    /** Creates and posts an invoice; returns its id. */
    private String invoice(
            String key,
            String customer,
            LocalDate date,
            String reference,
            String notes,
            List<ReceivablesCommands.InvoiceLine> lines) {
        String id = str(
                invoices.create(
                        FINANCE,
                        new ReceivablesCommands.Invoice(customer, date.toString(), null, reference, notes, lines),
                        "demo-v26-invoice-" + key),
                "id");
        invoices.post(FINANCE, id, "demo-v26-invoice-" + key + "-post");
        return id;
    }

    private ReceivablesCommands.InvoiceLine delivery(String reference) {
        var d = s.one(
                "SELECT id FROM deliveries WHERE tenant_id=? AND in_company(deliveries.company_id) AND reference=? ORDER BY created_at,id LIMIT 1",
                T,
                reference);
        return new ReceivablesCommands.InvoiceLine(str(d, "id"), null, null, null, null, null, null, null);
    }

    private BigDecimal gross(String invoice) {
        Map<String, Object> row = s.one(
                "SELECT gross_amount FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=?",
                T,
                invoice);
        return dec(row.get("gross_amount")).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    /** {@code preferred}, or the first day after the last closed accounting period when that is later. */
    private LocalDate open(LocalDate preferred) {
        var closed = new ArrayList<LocalDate>();
        for (var r : s.list(
                "SELECT max(end_date) AS d FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed",
                T)) if (r.get("d") != null) closed.add(LocalDate.parse(String.valueOf(r.get("d"))));
        if (closed.isEmpty() || preferred.isAfter(closed.getFirst())) return preferred;
        LocalDate next = closed.getFirst().plusDays(1);
        return next.isAfter(Store.today()) ? Store.today() : next;
    }
}
