package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.payments.CardSettlements;
import lk.dexlanka.erp.payments.PaymentIntents;
import lk.dexlanka.erp.payments.PaymentNotifications;
import lk.dexlanka.erp.payments.PaymentSettings;
import lk.dexlanka.erp.payments.PaymentsCommands;
import lk.dexlanka.erp.payments.PaymentsDemo;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V127 demo data (fictional) for the Choice Of Collection sample client ({@link CakeRBakersDemoSeed}), demo profile only, PayHere
 * in its simulated sandbox (no merchant account, no call to PayHere or a bank): the owner turns on payment links and
 * LankaQR (a "LankaQR" bank method verified like every bank transfer, with fictional merchant data), books a custom cake
 * for later this week and sends the customer the "Pay deposit online" link, whose payment arrives through the notify
 * path with a sandbox signature (SUCCEEDED: the deposit becomes the order's advance); the cashier takes a LankaQR payment
 * that waits for verification against the bank statement; and the front counter's card terminal batch of the latest
 * earlier day with card sales (today's on a fresh demo) is recorded and matches the till.
 *
 * <p>Idempotent: the payments part runs once ({@code demo-payments-} keys), the card settlement once per day it
 * covers; each skipped while the workspace, its open shifts or its items are missing or today's period is closed. One
 * transaction, rolled back and logged on failure.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1270)
public class CakeRBakersPaymentsDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(CakeRBakersPaymentsDemoSeed.class);
    static final String K = "demo-payments-";

    private final Store s;
    private final WorkspaceLookup workspaces;
    private final PosSetupService setup;
    private final PosTransferService transfers;
    private final PosTransferQuery transferQuery;
    private final PosSaleService sales;
    private final PosPickupService pickups;
    private final PaymentSettings settings;
    private final PaymentIntents intents;
    private final PaymentNotifications notifications;
    private final PaymentsDemo payments;
    private final CardSettlements cards;
    private final TransactionTemplate tx;
    private final boolean demo;

    CakeRBakersPaymentsDemoSeed(
            Store s,
            WorkspaceLookup workspaces,
            PosSetupService setup,
            PosTransferService transfers,
            PosTransferQuery transferQuery,
            PosSaleService sales,
            PosPickupService pickups,
            PaymentSettings settings,
            PaymentIntents intents,
            PaymentNotifications notifications,
            PaymentsDemo payments,
            CardSettlements cards,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.workspaces = workspaces;
        this.setup = setup;
        this.transfers = transfers;
        this.transferQuery = transferQuery;
        this.sales = sales;
        this.pickups = pickups;
        this.settings = settings;
        this.intents = intents;
        this.notifications = notifications;
        this.payments = payments;
        this.cards = cards;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (demo) seed();
    }

    /** Both parts, in the Choice Of Collection workspace. */
    public void seed() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant == null) return;
        try {
            TenantContext.run(tenant, () -> tx.executeWithoutResult(status -> data(tenant)));
        } catch (RuntimeException e) {
            log.warn("Choice Of Collection payments demo data (V127) was not added: {}", e.getMessage());
        }
    }

    void data(String t) {
        var owner = actor(t, DemoAccounts.CLIENT_OWNER_EMAIL);
        var cashier = actor(t, DemoAccounts.CLIENT_CASHIER_EMAIL);
        if (owner == null || cashier == null) return;
        LocalDate today = Store.today();
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        t,
                        today)
                .isEmpty()) return;
        if (s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE ? LIMIT 1", t, K + "%")
                .isEmpty()) payments(t, owner, cashier, today);
        cardSettlement(t, owner, today);
    }

    private void payments(String t, Actor owner, Actor cashier, LocalDate today) {
        if (!payments.simulated()) return;
        var front = shift(t, "FRONT", cashier.id(), today);
        var counter = shift(t, "CAKE", owner.id(), today);
        var banks = s.list("SELECT id FROM bank_accounts WHERE tenant_id=? AND active ORDER BY created_at LIMIT 1", t);
        var customers =
                s.list("SELECT id FROM partners WHERE tenant_id=? AND type='CUSTOMER' AND name='Ayesha Jayasinghe'", t);
        String cake = item(t, "MT-CAKE");
        String message = item(t, "SV-MESSAGE");
        String croissant = item(t, "PS-CROISSANT");
        if (front == null
                || counter == null
                || banks.isEmpty()
                || customers.isEmpty()
                || cake == null
                || message == null
                || croissant == null) return;

        // LankaQR: a bank method verified like every bank transfer, and the merchant data (fictional).
        String lankaqr = str(
                setup.createMethod(
                        owner,
                        new PosCommands.PaymentMethod("LANKAQR", "LankaQR", "BANK", "BANK", true, true, 15),
                        K + "lankaqr-method"),
                "id");
        transfers.configure(
                owner,
                lankaqr,
                new PosTransferCommands.Settings(
                        true,
                        str(banks.getFirst(), "id"),
                        PosTransferService.DEFAULT_FORMAT,
                        "Customer scans the LankaQR code; check the success screen and the reference",
                        new BigDecimal("0.00"),
                        3,
                        7,
                        null),
                K + "lankaqr-transfers");
        settings.save(
                owner,
                new PaymentsCommands.Settings(
                        true,
                        lankaqr,
                        "26",
                        "LK.LANKAQR.DEMO",
                        "DEMO0000560731",
                        "Choice Of Collection",
                        "Nugegoda",
                        "5462",
                        false,
                        true,
                        new BigDecimal("50"),
                        72),
                K + "settings");

        // A custom cake booked without an advance; the customer pays the deposit online (simulated sandbox).
        String in3 = today.plusDays(3).toString();
        var cart = new PosCommands.Cart(
                str(customers.getFirst(), "id"),
                List.of(
                        new PosCommands.Line(cake, null, "kg", new BigDecimal("2"), null, null, null),
                        new PosCommands.Line(message, null, "pcs", BigDecimal.ONE, null, null, null)),
                null,
                null,
                null);
        BigDecimal total = dec(sales.quote(owner, counter.register(), cart).get("total_amount"));
        String pickup = str(
                pickups.create(
                        owner,
                        new PosCommands.BookPickup(
                                counter.session(),
                                "CAKE",
                                in3 + "T17:00",
                                "Vanilla sponge, white fondant, gold leaf; write \"Happy Anniversary Ayesha & Dinuk\"",
                                BigDecimal.ZERO,
                                total,
                                cart,
                                "ANNIV-AYESHA",
                                new PosCommands.CakeDetails(
                                        "10th anniversary",
                                        in3 + "T09:00",
                                        "White fondant, gold leaf",
                                        "Vanilla",
                                        "2 kg",
                                        "Egg, dairy",
                                        owner.id()),
                                null),
                        K + "cake-online-deposit"),
                "id");
        var link = intents.depositLink(owner, new PaymentsCommands.DepositLink(pickup, null), K + "deposit-link");
        notifications.receive(payments.signed(
                str(link, "id"), "320027150501", dec(link.get("amount")), str(link, "currency"), "2", "VISA"));

        // LankaQR at the front counter: paid by scanning, waiting for verification against the bank statement.
        var sale = new PosCommands.Cart(
                null,
                List.of(new PosCommands.Line(croissant, null, "pcs", new BigDecimal("6"), null, null, null)),
                null,
                null,
                null);
        BigDecimal due = dec(sales.quote(cashier, front.register(), sale).get("total_amount"));
        @SuppressWarnings("unchecked")
        var offered = (List<Map<String, Object>>)
                transferQuery.methods(cashier, front.session()).get("items");
        String reference = offered.stream()
                .filter(m -> lankaqr.equals(m.get("method_id")))
                .map(m -> str(m, "suggested_reference"))
                .findFirst()
                .orElse("LQR-DEMO-001");
        sales.complete(
                cashier,
                new PosCommands.Complete(
                        front.session(),
                        sale,
                        List.of(new PosCommands.Tender(lankaqr, due, reference, null, null)),
                        due,
                        null,
                        null),
                K + "lankaqr-sale");
    }

    /**
     * The front counter's card batch: the latest earlier business date with card sales (today's on a fresh demo),
     * recorded once per day it covers, matching the till.
     */
    private void cardSettlement(String t, Actor owner, LocalDate today) {
        var registers = s.list("SELECT id FROM pos_registers WHERE tenant_id=? AND code='FRONT'", t);
        if (registers.isEmpty()) return;
        String register = str(registers.getFirst(), "id");
        var days = s.list("""
                SELECT x.business_date::text AS d FROM pos_sale_tenders t
                JOIN pos_sales x ON x.tenant_id=t.tenant_id AND x.id=t.sale_id
                WHERE t.tenant_id=? AND x.register_id=? AND t.type='CARD' AND x.status='COMPLETED'
                  AND x.business_date<?
                ORDER BY x.business_date DESC LIMIT 1""", t, register, today);
        LocalDate day = days.isEmpty() ? today : LocalDate.parse(str(days.getFirst(), "d"));
        if (!s.list(
                        "SELECT 1 FROM pos_card_settlements WHERE tenant_id=? AND register_id=? AND business_date=?",
                        t,
                        register,
                        day)
                .isEmpty()) return;
        var preview = cards.preview(owner, register, day.toString());
        BigDecimal till = dec(preview.get("till_total"));
        if (till.signum() == 0) return;
        cards.record(
                owner,
                new PaymentsCommands.CardSettlement(
                        register,
                        day.toString(),
                        "TID2201",
                        day.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE),
                        till,
                        ((Number) preview.get("till_count")).intValue(),
                        "End-of-day terminal batch"),
                K + "card-" + day);
    }

    private record Shift(String session, String register) {}

    private Shift shift(String t, String registerCode, String cashierId, LocalDate today) {
        var rows = s.list("""
                SELECT x.id,x.register_id FROM pos_sessions x JOIN pos_registers r ON r.tenant_id=x.tenant_id AND r.id=x.register_id
                WHERE x.tenant_id=? AND r.code=? AND x.cashier_id=? AND x.status='OPEN' AND x.business_date=?""", t, registerCode, cashierId, today);
        return rows.isEmpty() ? null : new Shift(str(rows.getFirst(), "id"), str(rows.getFirst(), "register_id"));
    }

    private String item(String t, String sku) {
        var rows = s.list("SELECT id FROM items WHERE tenant_id=? AND sku=?", t, sku);
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }

    private Actor actor(String t, String email) {
        var rows =
                s.list("SELECT id,tenant_id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?", t, email);
        if (rows.size() != 1) return null;
        var u = rows.getFirst();
        return new Actor(str(u, "id"), str(u, "tenant_id"), str(u, "email"), str(u, "name"), str(u, "role"));
    }
}
