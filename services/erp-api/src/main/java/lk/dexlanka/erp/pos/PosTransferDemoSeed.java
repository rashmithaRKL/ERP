package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.banking.BankingCommands;
import lk.dexlanka.erp.banking.StatementImportService;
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
 * V118 demo data (fictional), recorded through the real commands on top of the V80 banking and V84 till seeds: finance
 * turns on transfer verification for "Bank transfer / QR" with the demo bank account, the cashier takes four transfers
 * in today's open shift with the references the till suggests, and finance imports today's bank credits: the first is
 * verified, the second waits with a credit that lacks the reference (verify it with a note), the third has no credit yet
 * and the fourth is rejected.
 *
 * <p>Idempotent: skipped once any {@code demo-v118-} key exists, when the demo tenant, the bank account, the till or
 * stock is missing, when today's period is closed, or when the cashier's open shift belongs to an earlier day (it then
 * waits for recovery); runs in its own transaction.
 */
@Component
@Order(DemoSeed.ORDER + 1090)
@SeedsWorkspace(DemoPersonas.TENANT)
public class PosTransferDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(PosTransferDemoSeed.class);
    private static final String T = DemoPersonas.TENANT;
    private static final Actor CASHIER = DemoPersonas.CASHIER;
    private static final Actor FINANCE = DemoPersonas.FINANCE;
    private static final BankingCommands.Mapping SIGNED =
            new BankingCommands.Mapping(1, "yyyy-MM-dd", 0, 1, 2, "SIGNED", 3, null, null, null, ".");
    /** Items and quantities of the four transfer sales. */
    private static final String[][] SALES = {{"bottle", "24"}, {"container", "12"}, {"cap", "40"}, {"bottle", "10"}};

    private final Store s;
    private final PosTransferService transfers;
    private final PosTransferQuery query;
    private final PosSaleService sales;
    private final StatementImportService imports;
    private final TransactionTemplate tx;
    private final boolean demo;

    PosTransferDemoSeed(
            Store s,
            PosTransferService transfers,
            PosTransferQuery query,
            PosSaleService sales,
            StatementImportService imports,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.transfers = transfers;
        this.query = query;
        this.sales = sales;
        this.imports = imports;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("POS bank-transfer demo data (V118) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v118-} command has run. */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v118-%' LIMIT 1", T)
                .isEmpty()) return;
        LocalDate today = Store.today();
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        T,
                        today)
                .isEmpty()) return;
        if (s.list("SELECT 1 FROM users WHERE tenant_id=? AND id IN (?,?)", T, CASHIER.id(), FINANCE.id())
                        .size()
                < 2) return;
        var banks = s.list("""
                SELECT b.id,b.bank_name,b.account_last4 FROM bank_accounts b
                JOIN gl_accounts g ON g.tenant_id=b.tenant_id AND g.id=b.gl_account_id
                WHERE b.tenant_id=? AND g.code='BANK' AND b.active AND b.opening_date<?""", T, today);
        var methods = s.list("SELECT id FROM pos_payment_methods WHERE tenant_id=? AND code='BANK_QR' AND active", T);
        var shifts = s.list(
                "SELECT id,register_id,business_date::text AS day FROM pos_sessions WHERE tenant_id=? AND cashier_id=? AND status='OPEN'",
                T,
                CASHIER.id());
        if (banks.isEmpty() || methods.isEmpty() || shifts.isEmpty()) return;
        var shift = shifts.getFirst();
        if (!today.toString().equals(shift.get("day"))) return;
        for (var sale : SALES)
            if (s.list("SELECT 1 FROM items WHERE tenant_id=? AND id=?", T, sale[0])
                    .isEmpty()) return;
        var bank = banks.getFirst();
        String method = str(methods.getFirst(), "id");
        String session = str(shift, "id");
        String register = str(shift, "register_id");

        transfers.configure(
                FINANCE,
                method,
                new PosTransferCommands.Settings(
                        true,
                        str(bank, "id"),
                        PosTransferService.DEFAULT_FORMAT,
                        "Pay to " + bank.get("bank_name") + " ··" + bank.get("account_last4")
                                + " and quote the reference on the screen",
                        new BigDecimal("0.00"),
                        3,
                        7,
                        null),
                "demo-v118-settings");

        var taken = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < SALES.length; i++) {
            @SuppressWarnings("unchecked")
            var offered = ((List<Map<String, Object>>)
                            query.methods(CASHIER, session).get("items"))
                    .stream()
                            .filter(m -> method.equals(m.get("method_id")))
                            .findFirst()
                            .orElseThrow();
            String reference = str(offered, "suggested_reference");
            var cart = new PosCommands.Cart(
                    null,
                    List.of(new PosCommands.Line(
                            SALES[i][0], null, "pcs", new BigDecimal(SALES[i][1]), null, null, null)),
                    null,
                    null,
                    null);
            BigDecimal total = dec(sales.quote(CASHIER, register, cart).get("total_amount"));
            String key = "demo-v118-sale-" + (i + 1);
            var receipt = sales.complete(
                    CASHIER,
                    new PosCommands.Complete(
                            session,
                            cart,
                            List.of(new PosCommands.Tender(method, total, reference, null, null)),
                            total,
                            null,
                            null),
                    key);
            @SuppressWarnings("unchecked")
            String saleId = str((Map<String, Object>) receipt.get("sale"), "id");
            sales.receiptPrint(CASHIER, saleId, new PosCommands.ReceiptPrint("PRINT", null), key + "-print");
            sales.receiptPrint(CASHIER, saleId, new PosCommands.ReceiptPrint("PRINTED", null), key + "-printed");
            taken.add(s.one("SELECT * FROM pos_bank_transfers WHERE tenant_id=? AND sale_id=?", T, saleId));
        }

        // Today's credits: the first quotes its reference, the second only the payer's name.
        var rows = new ArrayList<List<String>>();
        rows.add(List.of("Date", "Description", "Reference", "Amount"));
        rows.add(List.of(
                today.toString(), "CEFT credit N FERNANDO " + taken.get(0).get("reference"), "", amount(taken.get(0))));
        rows.add(List.of(today.toString(), "CEFT credit K PERERA (demo)", "", amount(taken.get(1))));
        imports.importStatement(
                FINANCE,
                str(bank, "id"),
                new BankingCommands.Import("pos-transfers-demo.csv", SIGNED, rows, null, null, false),
                "demo-v118-statement");

        boolean reconciling = !s.list(
                        "SELECT 1 FROM bank_reconciliations WHERE tenant_id=? AND bank_account_id=? AND status='PENDING_APPROVAL'",
                        T,
                        bank.get("id"))
                .isEmpty();
        if (!reconciling) {
            String line = str(
                    s.one(
                            "SELECT id FROM bank_statement_lines WHERE tenant_id=? AND bank_account_id=? AND description=? AND match_id IS NULL",
                            T,
                            bank.get("id"),
                            rows.get(1).get(1)),
                    "id");
            transfers.verify(
                    FINANCE, str(taken.get(0), "id"), new PosTransferCommands.Verify(line, null), "demo-v118-verify-1");
        }
        transfers.reject(
                FINANCE,
                str(taken.get(3), "id"),
                new PosTransferCommands.Reject(
                        "The customer's banking app showed the transfer as failed; no credit on the statement"),
                "demo-v118-reject-4");
    }

    private static String amount(Map<String, Object> transfer) {
        return dec(transfer.get("amount")).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
