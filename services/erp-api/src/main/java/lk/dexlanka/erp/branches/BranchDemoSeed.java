package lk.dexlanka.erp.branches;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.catalog.CatalogCommands;
import lk.dexlanka.erp.catalog.CatalogService;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import lk.dexlanka.erp.pos.PosCommands;
import lk.dexlanka.erp.pos.PosSetupService;
import lk.dexlanka.erp.wholesale.WholesaleCommands;
import lk.dexlanka.erp.wholesale.WholesaleService;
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
 * V132 demo data of the Choice Of Collection sample client (demo profile only, after its seed, day rollover, bake plan
 * and waste book): the Nugegoda shop becomes the central bakery, a second shop opens in Maharagama (its own till with
 * receipt prefix MH, opening hours and a tea-bun price of its own) supplied by Nugegoda, Maharagama's order for
 * tomorrow (on Nugegoda's bake plan), this morning's transfer to Maharagama received two fish buns short, and two
 * wholesale customers: a café with a standing order of 30 tea buns every morning and a supermarket on 30-day credit
 * with a price list with quantity breaks, whose order today was delivered (delivery note) and invoiced.
 *
 * <p>Everything goes through the real commands with {@code demo-v132-} keys; skipped once one exists in the workspace
 * or today's period is closed. Quantities taken from the Nugegoda counter are at most a quarter of what it holds, so
 * the day's till sales and the waste book keep working. One transaction, rolled back and logged on failure.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1320)
public class BranchDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(BranchDemoSeed.class);
    static final String K = "demo-v132-";
    static final String SECOND_SHOP = "Choice Of Collection Maharagama";
    static final String CAFE = "Green Cup Café";
    static final String SUPERMARKET = "Sunrise Supermarket";

    /** Maharagama's order for tomorrow: sku, quantity. */
    static final String[][] TOMORROW = {
        {"PS-FISHBUN", "40"}, {"BR-TEABUN", "30"}, {"PS-CHKROLL", "24"}, {"BR-SANDWICH", "8"}
    };

    /** This morning's transfer to Maharagama: sku, quantity wanted (a quarter of the counter at most). */
    static final String[][] TRANSFER = {{"PS-FISHBUN", "30"}, {"BR-TEABUN", "24"}, {"PS-CHKROLL", "18"}};

    /** The supermarket's order today: sku, quantity wanted. */
    static final String[][] SUPERMARKET_ORDER = {{"BR-SANDWICH", "12"}, {"BR-TEABUN", "20"}};

    private final Store s;
    private final WorkspaceLookup workspaces;
    private final BranchService branches;
    private final BranchOrderService orders;
    private final BranchTransferService transfers;
    private final PosSetupService pos;
    private final CatalogService catalog;
    private final WholesaleService wholesale;
    private final TransactionTemplate tx;
    private final boolean demo;

    BranchDemoSeed(
            Store s,
            WorkspaceLookup workspaces,
            BranchService branches,
            BranchOrderService orders,
            BranchTransferService transfers,
            PosSetupService pos,
            CatalogService catalog,
            WholesaleService wholesale,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.workspaces = workspaces;
        this.branches = branches;
        this.orders = orders;
        this.transfers = transfers;
        this.pos = pos;
        this.catalog = catalog;
        this.wholesale = wholesale;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (demo) seed();
    }

    /** Seeds the Choice Of Collection workspace once; false when it is missing, already seeded, or the run failed. */
    public boolean seed() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant == null) return false;
        // tenants has no row-level security; only the demo workspace is ever seeded.
        if (s.list("SELECT 1 FROM tenants WHERE id=? AND demo AND name=?", tenant, DemoAccounts.CLIENT)
                .isEmpty()) return false;
        try {
            return Boolean.TRUE.equals(TenantContext.call(tenant, () -> tx.execute(status -> data(tenant))));
        } catch (RuntimeException e) {
            log.warn("Choice Of Collection branches and wholesale demo data was not added: {}", e.getMessage());
            return false;
        }
    }

    boolean data(String tenant) {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE ? LIMIT 1", tenant, K + "%")
                .isEmpty()) return false;
        LocalDate today = Store.today();
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        tenant,
                        today)
                .isEmpty()) return false;
        Actor owner = actor(tenant, DemoAccounts.CLIENT_OWNER_EMAIL);
        Actor accounts = actor(tenant, DemoAccounts.CLIENT_ACCOUNTS_EMAIL);
        if (owner == null || accounts == null) return false;
        var defaults = s.list(
                "SELECT * FROM branches b WHERE b.tenant_id=? AND in_company(b.company_id) AND b.is_default", tenant);
        if (defaults.isEmpty()) return false;
        String central = str(defaults.getFirst(), "id");
        String counter = s
                .list(
                        "SELECT warehouse_id FROM pos_registers WHERE tenant_id=? AND active ORDER BY code,id LIMIT 1",
                        tenant)
                .stream()
                .map(r -> str(r, "warehouse_id"))
                .findFirst()
                .orElse(null);
        if (counter == null) return false;
        var sku = items(tenant);
        for (var row : TOMORROW) if (!sku.containsKey(row[0])) return false;

        // Nugegoda becomes the central bakery; its tills keep their receipt prefixes.
        var hours = new LinkedHashMap<String, BranchCommands.Hours>();
        for (String d : List.of("mon", "tue", "wed", "thu", "fri", "sat"))
            hours.put(d, new BranchCommands.Hours("06:30", "21:00"));
        hours.put("sun", new BranchCommands.Hours("07:00", "20:00"));
        branches.update(
                owner,
                central,
                new BranchCommands.BranchUpdate(
                        "NUGEGODA",
                        "Choice Of Collection Nugegoda",
                        "CENTRAL",
                        "128 High Level Road, Nugegoda (demo)",
                        "011 000 0000",
                        hours,
                        null,
                        null,
                        counter,
                        true),
                K + "central");

        // The second shop, supplied by Nugegoda, with its own till and receipt prefix.
        var shopHours = new LinkedHashMap<String, BranchCommands.Hours>();
        for (String d : List.of("mon", "tue", "wed", "thu", "fri", "sat", "sun"))
            shopHours.put(d, new BranchCommands.Hours("07:00", "20:00"));
        var shop = branches.create(
                owner,
                new BranchCommands.Branch(
                        "MAHARAGAMA",
                        SECOND_SHOP,
                        "SHOP",
                        "52 High Level Road, Maharagama (demo)",
                        "011 000 0050",
                        shopHours,
                        "MH",
                        central),
                K + "maharagama");
        String maharagama = str(shop, "id");
        String shopWarehouse = str(shop, "stockWarehouseId");
        var register = pos.createRegister(
                owner,
                new PosCommands.Register(
                        "MAHARAGAMA",
                        "Maharagama counter",
                        shopWarehouse,
                        "MH",
                        "80",
                        "Choice Of Collection · Maharagama\n52 High Level Road, Maharagama · 011 000 0050 (demo)",
                        "Thank you! Fresh from our Nugegoda bakery every morning.",
                        true,
                        new BigDecimal("10"),
                        true,
                        new BigDecimal("500"),
                        new BigDecimal("10000"),
                        true),
                K + "register");
        Actor cashier = actor(tenant, DemoAccounts.CLIENT_CASHIER_EMAIL);
        pos.cashiers(
                owner,
                str(register, "id"),
                new PosCommands.Cashiers(cashier == null ? List.of(owner.id()) : List.of(cashier.id(), owner.id())),
                K + "cashiers");
        BigDecimal teaBun = bookPrice(tenant, sku.get("BR-TEABUN"));
        if (teaBun != null)
            branches.price(
                    owner,
                    maharagama,
                    new BranchCommands.Price(
                            sku.get("BR-TEABUN"), null, teaBun.add(BigDecimal.TEN), today.toString(), null),
                    K + "price");

        // Maharagama asks Nugegoda for tomorrow (on Nugegoda's bake plan).
        var tomorrowLines = new ArrayList<BranchCommands.Line>();
        for (var row : TOMORROW) tomorrowLines.add(new BranchCommands.Line(sku.get(row[0]), new BigDecimal(row[1])));
        var order = orders.create(
                owner,
                new BranchCommands.Order(
                        maharagama, today.plusDays(1).toString(), "Weekend crowd expected", tomorrowLines),
                K + "order");
        orders.submit(owner, str(order, "id"), K + "order-submit");

        // This morning's transfer, received two fish buns short.
        var transferLines = new ArrayList<BranchCommands.Line>();
        for (var row : TRANSFER) {
            BigDecimal q = share(tenant, sku.get(row[0]), counter, new BigDecimal(row[1]));
            if (q.compareTo(new BigDecimal("4")) >= 0) transferLines.add(new BranchCommands.Line(sku.get(row[0]), q));
        }
        if (!transferLines.isEmpty()) {
            var transfer = transfers.create(
                    owner,
                    new BranchCommands.Transfer(central, maharagama, null, "Morning van to Maharagama", transferLines),
                    K + "transfer");
            String transferId = str(transfer, "id");
            transfers.dispatch(owner, transferId, K + "transfer-dispatch");
            var receipts = new ArrayList<BranchCommands.Receipt>();
            for (var l : s.list("""
                    SELECT l.id,l.dispatched_quantity,l.line_no FROM branch_transfer_lines l
                    WHERE l.tenant_id=? AND in_company(l.company_id) AND l.transfer_id=? ORDER BY l.line_no""", tenant, transferId)) {
                BigDecimal sent = dec(l.get("dispatched_quantity"));
                if (((Number) l.get("line_no")).intValue() == 1)
                    receipts.add(new BranchCommands.Receipt(
                            str(l, "id"),
                            sent.subtract(BigDecimal.TWO),
                            BigDecimal.TWO,
                            BigDecimal.ZERO,
                            "Two fish buns missing from the tray when the van arrived"));
                else receipts.add(new BranchCommands.Receipt(str(l, "id"), sent, null, null, null));
            }
            transfers.receive(
                    owner,
                    transferId,
                    new BranchCommands.Receive("Counted at the Maharagama counter", receipts),
                    K + "transfer-receive");
        }

        // Wholesale: a café on a standing order and a supermarket on 30-day credit with quantity breaks.
        var cafeList = new ArrayList<WholesaleCommands.PriceLine>();
        var marketList = new ArrayList<WholesaleCommands.PriceLine>();
        for (String code : List.of("BR-TEABUN", "PS-FISHBUN", "PS-CHKROLL", "BR-SANDWICH")) {
            BigDecimal price = bookPrice(tenant, sku.get(code));
            if (price == null) continue;
            cafeList.add(new WholesaleCommands.PriceLine(sku.get(code), BigDecimal.ONE, pct(price, 85)));
            marketList.add(new WholesaleCommands.PriceLine(sku.get(code), BigDecimal.ONE, pct(price, 85)));
            marketList.add(new WholesaleCommands.PriceLine(sku.get(code), new BigDecimal("50"), pct(price, 80)));
            marketList.add(new WholesaleCommands.PriceLine(sku.get(code), new BigDecimal("100"), pct(price, 75)));
        }
        String cafePrices = str(
                wholesale.createPriceList(
                        owner,
                        new WholesaleCommands.PriceList("CAFE", "Café wholesale", true, cafeList),
                        K + "list-cafe"),
                "id");
        String marketPrices = str(
                wholesale.createPriceList(
                        owner,
                        new WholesaleCommands.PriceList(
                                "SUPERMARKET", "Supermarket (quantity breaks)", true, marketList),
                        K + "list-market"),
                "id");
        String cafe = str(
                catalog.partner(
                        owner,
                        new CatalogCommands.Partner(
                                CAFE,
                                "CUSTOMER",
                                null,
                                7,
                                "011 000 0101",
                                "45 Station Road, Maharagama (demo)",
                                "45 Station Road, Maharagama (demo)",
                                null,
                                new BigDecimal("25000")),
                        K + "customer-cafe"),
                "id");
        String market = str(
                catalog.partner(
                        owner,
                        new CatalogCommands.Partner(
                                SUPERMARKET,
                                "CUSTOMER",
                                null,
                                30,
                                "011 000 0202",
                                "9 Stanley Thilakaratne Mawatha, Nugegoda (demo)",
                                "Goods entrance, 9 Stanley Thilakaratne Mawatha, Nugegoda (demo)",
                                null,
                                new BigDecimal("150000")),
                        K + "customer-market"),
                "id");
        wholesale.saveCustomer(
                owner,
                new WholesaleCommands.Customer(cafe, cafePrices, central, null, "Before 07:30 at the side door", true),
                K + "wholesale-cafe");
        wholesale.saveCustomer(
                owner,
                new WholesaleCommands.Customer(
                        market, marketPrices, central, null, "Ask for the bakery section manager", true),
                K + "wholesale-market");
        wholesale.createStandingOrder(
                owner,
                new WholesaleCommands.StandingOrder(
                        cafe,
                        List.of(1, 2, 3, 4, 5, 6, 7),
                        today.toString(),
                        null,
                        "Every morning",
                        true,
                        List.of(new WholesaleCommands.Line(sku.get("BR-TEABUN"), new BigDecimal("30")))),
                K + "standing-cafe");
        wholesale.run(owner, new WholesaleCommands.Run(today.plusDays(1).toString()), K + "standing-run");

        var marketLines = new ArrayList<WholesaleCommands.Line>();
        for (var row : SUPERMARKET_ORDER) {
            BigDecimal q = share(tenant, sku.get(row[0]), counter, new BigDecimal(row[1]));
            if (q.signum() > 0) marketLines.add(new WholesaleCommands.Line(sku.get(row[0]), q));
        }
        if (!marketLines.isEmpty()) {
            var placed = wholesale.order(
                    owner,
                    new WholesaleCommands.Order(market, today.toString(), "PO-SS-1042", null, marketLines),
                    K + "market-order");
            if ("OPEN".equals(placed.get("status"))) {
                wholesale.deliver(owner, str(placed, "id"), K + "market-deliver");
                wholesale.invoice(
                        accounts,
                        str(placed, "id"),
                        new WholesaleCommands.Invoice(today.toString()),
                        K + "market-invoice");
            }
        }
        log.info("Choice Of Collection branches and wholesale demo data added");
        return true;
    }

    private Actor actor(String tenant, String email) {
        var rows = s.list(
                "SELECT id,tenant_id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?", tenant, email);
        if (rows.size() != 1) return null;
        var u = rows.getFirst();
        return new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
    }

    private Map<String, String> items(String tenant) {
        var out = new LinkedHashMap<String, String>();
        for (var r : s.list("SELECT id,sku FROM items WHERE tenant_id=? AND active", tenant))
            out.put(str(r, "sku"), str(r, "id"));
        return out;
    }

    /** The workspace-wide till price of the item in its base unit today, or null. */
    private BigDecimal bookPrice(String tenant, String item) {
        if (item == null) return null;
        var rows = s.list("""
                SELECT e.price FROM pos_price_entries e JOIN items i ON i.tenant_id=e.tenant_id AND i.id=e.item_id AND e.unit=i.uom
                WHERE e.tenant_id=? AND e.kind='ITEM' AND e.active AND e.item_id=? AND e.register_id IS NULL AND e.branch_id IS NULL
                  AND e.effective_from<=? AND (e.effective_to IS NULL OR e.effective_to>=?)
                ORDER BY e.effective_from DESC,e.created_at DESC,e.id LIMIT 1""", tenant, item, Store.today(), Store.today());
        return rows.isEmpty() ? null : dec(rows.getFirst().get("price"));
    }

    private static BigDecimal pct(BigDecimal price, int pct) {
        return price.multiply(BigDecimal.valueOf(pct)).divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP);
    }

    /** {@code wanted}, at most a quarter (whole pieces) of the sellable stock of the item at the warehouse. */
    private BigDecimal share(String tenant, String item, String warehouse, BigDecimal wanted) {
        if (item == null) return BigDecimal.ZERO;
        BigDecimal available =
                dec(s.one("""
                        SELECT COALESCE(SUM(b.quantity-b.reserved),0) AS q FROM lots l
                        JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=? AND l.warehouse_id=? AND l.status='RELEASED'
                          AND (l.expiry_date IS NULL OR l.expiry_date>=?)""", tenant, item, warehouse, Store.today()).get("q"));
        BigDecimal quarter = available.divide(BigDecimal.valueOf(4), 0, RoundingMode.DOWN);
        return wanted.min(quarter).max(BigDecimal.ZERO);
    }
}
