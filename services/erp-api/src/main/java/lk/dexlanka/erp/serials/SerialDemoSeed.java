package lk.dexlanka.erp.serials;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import lk.dexlanka.erp.catalog.CatalogCommands;
import lk.dexlanka.erp.catalog.ItemService;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.SeedsWorkspace;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.PosCommands;
import lk.dexlanka.erp.pos.PosSaleService;
import lk.dexlanka.erp.pos.PosSetupService;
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
 * V112 (MB-6b) demo data: the fictional smartphone {@value #SKU} (trading good, pcs) tracked by IMEI with a 12-month
 * seller warranty, five units in the finished-goods warehouse registered on an opening lot, a till price when the
 * VAT template is there and, when the demo cashier's session is open today on the front counter, one phone sold to a
 * walk-in customer with its warranty registered.
 *
 * <p>Idempotent: skipped once any {@code demo-v112-} key exists, when the demo tenant or its finished-goods warehouse
 * is missing, or today's period is closed.
 */
@Component
@Order(DemoSeed.ORDER + 1120)
@SeedsWorkspace(DemoPersonas.TENANT)
public class SerialDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(SerialDemoSeed.class);
    private static final String T = DemoPersonas.TENANT;
    private static final Actor ADMIN = DemoPersonas.ADMIN;
    private static final Actor PLANNER = DemoPersonas.PLANNER;
    private static final Actor WAREHOUSE = DemoPersonas.WAREHOUSE;
    private static final Actor CASHIER = DemoPersonas.CASHIER;
    static final String SKU = "TG-PHONE-X1";
    static final List<String> IMEIS =
            List.of("358472110000147", "358472110000220", "358472110000303", "358472110000485", "358472110000550");

    private final Store s;
    private final ItemService items;
    private final SerialService serials;
    private final PosSetupService pos;
    private final PosSaleService sales;
    private final TransactionTemplate tx;
    private final boolean demo;

    SerialDemoSeed(
            Store s,
            ItemService items,
            SerialService serials,
            PosSetupService pos,
            PosSaleService sales,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.items = items;
        this.serials = serials;
        this.pos = pos;
        this.sales = sales;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Serial number demo data (V112) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v112-} command has run. */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v112-%' LIMIT 1", T)
                .isEmpty()) return;
        LocalDate today = Store.today();
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        T,
                        today)
                .isEmpty()) return;
        String warehouse = T + "-finished";
        if (s.list("SELECT 1 FROM warehouses WHERE tenant_id=? AND id=? AND active", T, warehouse)
                .isEmpty()) return;
        if (!s.list("SELECT 1 FROM items WHERE tenant_id=? AND sku=?", T, SKU).isEmpty()) return;
        for (var persona : List.of(ADMIN, PLANNER, WAREHOUSE))
            if (s.list("SELECT 1 FROM users WHERE tenant_id=? AND id=?", T, persona.id())
                    .isEmpty()) return;

        String item = str(
                items.create(
                        PLANNER,
                        new CatalogCommands.Item(
                                SKU,
                                "Lanka Mobile X1 smartphone 128 GB (demo)",
                                "TRADING_GOOD",
                                "pcs",
                                new BigDecimal("52000"),
                                new BigDecimal("2"),
                                "Fictional demonstration phone, tracked by IMEI",
                                null,
                                new BigDecimal("5"),
                                7,
                                "Lanka Mobile",
                                null,
                                null,
                                null,
                                new BigDecimal("3"),
                                true,
                                null),
                        "demo-v112-item"),
                "id");
        serials.settings(
                PLANNER,
                item,
                new SerialCommands.Settings(true, SerialFormat.IMEI, 12, "SELLER"),
                "demo-v112-settings");

        String lot = "v112-opening-" + item;
        s.db().update(
                        "INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost) VALUES(?,?,?,?,?,'RELEASED','OPENING','V112-OPENING',?)",
                        lot,
                        T,
                        "RT-" + SKU,
                        item,
                        warehouse,
                        new BigDecimal("52000"));
        BigDecimal value = s.ledger(ADMIN, lot, BigDecimal.valueOf(IMEIS.size()), "V112-OPENING", "DEMO_OPENING_STOCK");
        s.journal(ADMIN, "V112-OPENING", "Demonstration phone opening stock", "RAW_INVENTORY", "OPENING_EQUITY", value);
        serials.register(WAREHOUSE, new SerialCommands.Registration(lot, IMEIS), "demo-v112-register");

        var vat = s.list("SELECT id FROM tax_codes WHERE tenant_id=? AND code='VAT-STD' AND active", T);
        var register = s.list(
                "SELECT id FROM pos_registers WHERE tenant_id=? AND warehouse_id=? AND active ORDER BY code LIMIT 1",
                T,
                warehouse);
        if (vat.isEmpty() || register.isEmpty()) return;
        String registerId = str(register.getFirst(), "id");
        pos.createPrice(
                ADMIN,
                new PosCommands.PriceEntry(
                        "ITEM",
                        item,
                        "pcs",
                        null,
                        null,
                        null,
                        new BigDecimal("64900.00"),
                        false,
                        null,
                        null,
                        str(vat.getFirst(), "id"),
                        null,
                        today.minusDays(1).toString(),
                        null),
                "demo-v112-price");

        var session = s.list(
                "SELECT id FROM pos_sessions WHERE tenant_id=? AND register_id=? AND cashier_id=? AND status='OPEN' AND business_date=? LIMIT 1",
                T,
                registerId,
                CASHIER.id(),
                today);
        var card = s.list("SELECT id FROM pos_payment_methods WHERE tenant_id=? AND code='CARD' AND active", T);
        if (session.isEmpty() || card.isEmpty()) return;
        var cart = new PosCommands.Cart(
                null,
                List.of(new PosCommands.Line(
                        item, null, "pcs", BigDecimal.ONE, null, null, null, List.of(IMEIS.getFirst()))),
                null,
                null,
                null);
        BigDecimal total = dec(sales.quote(CASHIER, registerId, cart).get("total_amount"));
        sales.complete(
                CASHIER,
                new PosCommands.Complete(
                        str(session.getFirst(), "id"),
                        cart,
                        List.of(new PosCommands.Tender(str(card.getFirst(), "id"), total, "TID DEMO", "4242", "V112")),
                        total,
                        null,
                        null),
                "demo-v112-sale");
    }
}
