package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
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
 * V46 demo data (fictional), recorded by the accountant persona through the real commands on top of the V26 receivables
 * demo data:
 *
 * <ul>
 *   <li>a Rs. 40,000 bank-transfer refund of Ceylon Beverage Industries' advance (the rest stays an advance);
 *   <li>a Rs. 350 write-off of bank charges Island Consumer Products deducted from its cheque, within the default
 *       CUSTOMER_WRITE_OFF threshold, so it posts when submitted (auto-approved by policy);
 *   <li>a bad-debt write-off of Serendib Foods' overdue invoice, above the threshold: it awaits the administrator's
 *       independent approval.
 * </ul>
 *
 * Idempotent: skipped once any {@code demo-v46-} key exists, and when the V26 demo data or the accountant persona is
 * missing; runs in its own transaction, dated today.
 */
@Component
@Order(DemoSeed.ORDER + 460)
@SeedsWorkspace(DemoPersonas.TENANT)
public class SettlementDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(SettlementDemoSeed.class);
    private static final Actor FINANCE = DemoPersonas.FINANCE;
    private static final String T = DemoPersonas.TENANT;

    private final Store s;
    private final RefundService refunds;
    private final WriteOffService writeOffs;
    private final TransactionTemplate tx;
    private final boolean demo;

    SettlementDemoSeed(
            Store s,
            RefundService refunds,
            WriteOffService writeOffs,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.refunds = refunds;
        this.writeOffs = writeOffs;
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
            log.warn("Receivables settlement demo data (V46) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v46-} command has run. */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v46-%' LIMIT 1", T)
                .isEmpty()) return;
        LocalDate today = Store.today();
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        T,
                        today)
                .isEmpty()) return;

        // Ceylon: part of the V26 advance is paid back.
        var advance = s.list(
                "SELECT id FROM customer_receipts WHERE tenant_id=? AND in_company(customer_receipts.company_id) AND customer_id='ceylon' AND status='POSTED' AND unallocated_amount>=40000 ORDER BY receipt_date,number LIMIT 1",
                T);
        if (!advance.isEmpty())
            refunds.record(
                    FINANCE,
                    new SettlementCommands.Refund(
                            str(advance.getFirst(), "id"),
                            today.toString(),
                            new BigDecimal("40000.00"),
                            "BANK_TRANSFER",
                            "BANK",
                            "CBI-RF-2611",
                            "Customer asked for part of its advance back; the rest stays for the next shipment"),
                    "demo-v46-refund-ceylon");

        // Island: bank charges deducted from the cheque, within the policy threshold (posts on submit).
        var island = open("island");
        if (island != null && dec(island.get("open_amount")).compareTo(new BigDecimal("350")) >= 0)
            writeOff(
                    "island",
                    str(island, "id"),
                    new BigDecimal("350.00"),
                    "Bank charges deducted by the customer from cheque 004417");

        // Serendib: the overdue invoice written off as a bad debt; above the threshold, it awaits approval.
        var serendib = open("serendib");
        if (serendib != null)
            writeOff(
                    "serendib",
                    str(serendib, "id"),
                    dec(serendib.get("open_amount")).setScale(2, RoundingMode.HALF_UP),
                    "Customer in administration (demo); recovery of the overdue invoice is unlikely");
    }

    private void writeOff(String key, String invoiceId, BigDecimal amount, String reason) {
        String id = str(
                writeOffs.create(
                        FINANCE,
                        new SettlementCommands.WriteOff(invoiceId, Store.today().toString(), amount, reason),
                        "demo-v46-write-off-" + key),
                "id");
        writeOffs.submit(FINANCE, id, "demo-v46-write-off-" + key + "-submit");
    }

    /** The oldest open posted invoice of a demo customer with nothing waiting to be written off, or null. */
    private java.util.Map<String, Object> open(String customer) {
        var rows = s.list("""
                SELECT i.id,i.open_amount FROM customer_invoices i
                WHERE i.tenant_id=? AND in_company(i.company_id) AND i.customer_id=? AND i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0
                  AND NOT EXISTS (SELECT 1 FROM customer_write_offs w WHERE w.tenant_id=i.tenant_id AND in_company(w.company_id) AND w.invoice_id=i.id)
                ORDER BY i.invoice_date,i.number LIMIT 1""", T, customer);
        return rows.isEmpty() ? null : rows.getFirst();
    }
}
