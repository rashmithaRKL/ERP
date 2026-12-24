package lk.dexlanka.erp.payables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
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
 * V48 demo data (fictional), through the real commands as the demo personas, on top of the V27 payables seed: Lanka
 * Polymer Trading refunds Rs. 20,000 of its Rs. 50,000 advance by bank transfer, and two EcoPack Corrugators service
 * invoices are paid short by the accountant (approved by the administrator): a Rs. 37.50 rounding remainder written off
 * (posted on submit, within the Rs. 5,000 policy threshold) and a disputed delivery charge written off awaiting the
 * administrator's approval. Earlier seeds' documents are not changed. Idempotent: skipped once any {@code demo-v48-}
 * key exists, or when the V27 seed or the accountant persona is missing; everything commits in one transaction.
 */
@Component
@Order(DemoSeed.ORDER + 480)
@SeedsWorkspace(DemoPersonas.TENANT)
public class PayablesSettlementDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(PayablesSettlementDemoSeed.class);
    private static final String T = DemoPersonas.TENANT;

    private final Store s;
    private final PayableInvoiceService invoices;
    private final SupplierPaymentService payments;
    private final SupplierRefundService refunds;
    private final SupplierWriteOffService writeOffs;
    private final TransactionTemplate tx;
    private final boolean demo;

    PayablesSettlementDemoSeed(
            Store s,
            PayableInvoiceService invoices,
            SupplierPaymentService payments,
            SupplierRefundService refunds,
            SupplierWriteOffService writeOffs,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.invoices = invoices;
        this.payments = payments;
        this.refunds = refunds;
        this.writeOffs = writeOffs;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Payables settlement demo data (V48) was not added: {}", e.getMessage());
        }
    }

    /** Seeds the demo tenant once (public for the demo seed test, which runs it inside a rolled-back transaction). */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v48-%' LIMIT 1", T)
                .isEmpty()) return;
        if (s.list("SELECT 1 FROM users WHERE tenant_id=? AND id=?", T, DemoPersonas.FINANCE.id())
                .isEmpty()) return;
        var advance = s.list("""
                SELECT p.id FROM supplier_payments p
                JOIN idempotency_keys k ON k.tenant_id=p.tenant_id AND k.request_key='demo-v27-payment-advance'
                WHERE p.tenant_id=? AND in_company(p.company_id) AND p.supplier_id='resinco' AND p.status='POSTED' AND p.advance_amount>=20000
                ORDER BY p.created_at LIMIT 1""", T);
        if (advance.isEmpty()
                || s.list("SELECT 1 FROM partners WHERE tenant_id=? AND id='packco'", T)
                        .isEmpty()) return;
        var admin = DemoPersonas.ADMIN;
        var finance = DemoPersonas.FINANCE;
        LocalDate today = Store.today();

        // 1. Lanka Polymer Trading returns part of its advance: a refund received into the bank account.
        refunds.record(
                finance,
                new SettlementCommands.Refund(
                        str(advance.getFirst(), "id"),
                        null,
                        today.toString(),
                        new BigDecimal("20000"),
                        "BANK_TRANSFER",
                        "BANK",
                        "LPT-RFD-0412",
                        "Advance partly returned: the next PET delivery was reduced"),
                "demo-v48-refund");

        // 2. A service invoice paid short by a supplier's rounding: the Rs. 37.50 remainder posts on submit.
        String rounding = str(
                invoices.createExpense(
                        finance,
                        new PayablesCommands.ExpenseInvoice(
                                "packco",
                                "EPC-SRV-1207",
                                today.minusDays(6).toString(),
                                null,
                                "Pallet strapping machine service",
                                List.of(new PayablesCommands.ExpenseLine(
                                        "Strapping machine service and parts",
                                        "MAINTENANCE_EXPENSE",
                                        new BigDecimal("18450.75"),
                                        null))),
                        "demo-v48-rounding-invoice"),
                "id");
        BigDecimal roundingOpen = open(rounding);
        BigDecimal roundingPaid = roundingOpen.subtract(new BigDecimal("37.50"));
        pay("rounding", rounding, roundingPaid, "SLIPS-2612-0021", "Paid as per the supplier's remittance advice");
        writeOffs.create(
                finance,
                new SettlementCommands.WriteOff(
                        "INVOICE",
                        rounding,
                        null,
                        open(rounding),
                        today.toString(),
                        "Supplier rounded its remittance advice; remainder not payable"),
                "demo-v48-rounding-write-off");

        // 3. A disputed delivery charge on another service invoice: written off above the threshold, awaiting approval.
        String disputed = str(
                invoices.createExpense(
                        finance,
                        new PayablesCommands.ExpenseInvoice(
                                "packco",
                                "EPC-SRV-1213",
                                today.minusDays(4).toString(),
                                null,
                                "Corrugator roller regrinding with an express delivery charge",
                                List.of(
                                        new PayablesCommands.ExpenseLine(
                                                "Corrugator roller regrinding",
                                                "MAINTENANCE_EXPENSE",
                                                new BigDecimal("52000"),
                                                null),
                                        new PayablesCommands.ExpenseLine(
                                                "Express delivery (disputed: not ordered)",
                                                "MAINTENANCE_EXPENSE",
                                                new BigDecimal("12000"),
                                                null))),
                        "demo-v48-disputed-invoice"),
                "id");
        BigDecimal disputedOpen = open(disputed);
        BigDecimal agreed = disputedOpen
                .multiply(new BigDecimal("52000"))
                .divide(new BigDecimal("64000"), 2, java.math.RoundingMode.HALF_UP);
        pay(
                "disputed",
                disputed,
                agreed,
                "SLIPS-2612-0034",
                "Regrinding paid; the express delivery charge is disputed");
        writeOffs.create(
                finance,
                new SettlementCommands.WriteOff(
                        "INVOICE",
                        disputed,
                        null,
                        open(disputed),
                        today.toString(),
                        "Express delivery was never ordered; EcoPack agreed to waive it"),
                "demo-v48-disputed-write-off");
        log.info("Payables settlement demo data (V48) added for {} by {}", T, admin.name());
    }

    private void pay(String key, String invoice, BigDecimal amount, String reference, String notes) {
        var finance = DemoPersonas.FINANCE;
        String id = str(
                payments.create(
                        finance,
                        new PayablesCommands.Payment(
                                "packco",
                                Store.today().toString(),
                                amount,
                                "BANK_TRANSFER",
                                "BANK",
                                reference,
                                notes,
                                List.of(new PayablesCommands.Allocation(invoice, amount))),
                        "demo-v48-" + key + "-payment"),
                "id");
        payments.submit(finance, id, "demo-v48-" + key + "-payment-submit");
        if (s.one(
                        "SELECT status FROM supplier_payments WHERE tenant_id=? AND in_company(supplier_payments.company_id) AND id=?",
                        T,
                        id)
                .get("status")
                .equals("SUBMITTED")) payments.approve(DemoPersonas.ADMIN, id, "demo-v48-" + key + "-payment-approve");
    }

    private BigDecimal open(String invoice) {
        return dec(s.one(
                        "SELECT " + PayablesRules.OPEN_SQL
                                + " AS open FROM supplier_invoices si WHERE si.tenant_id=? AND in_company(si.company_id) AND si.id=?",
                        T,
                        invoice)
                .get("open"));
    }
}
