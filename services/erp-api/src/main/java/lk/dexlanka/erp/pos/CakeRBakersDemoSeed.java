package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.banking.BankAccountService;
import lk.dexlanka.erp.banking.BankingCommands;
import lk.dexlanka.erp.banking.StatementImportService;
import lk.dexlanka.erp.catalog.CatalogCommands;
import lk.dexlanka.erp.catalog.CatalogService;
import lk.dexlanka.erp.catalog.CategoryService;
import lk.dexlanka.erp.catalog.ItemCommands;
import lk.dexlanka.erp.catalog.ItemService;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.operator.OperatorCommands;
import lk.dexlanka.erp.operator.ProvisioningService;
import lk.dexlanka.erp.platform.AccountActivation;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.WorkspaceBranding;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Demo client (fictional): <b>Choice Of Collection</b>, a bakery and cake shop in Nugegoda, provisioned by the platform operator
 * as its own workspace (LKR) on <i>POS + Accounts + Inventory</i> (V113 client modules: INVENTORY, FINANCE, POS; the
 * base gives the overview and product adding), with a warm caramel accent (MB-3b). Its owner, cashier and accountant
 * sign in with the published sample passwords of {@link DemoAccounts}; the owner's supervisor PIN is {@value #PIN}.
 *
 * <p>Everything else is recorded through the real commands, like the V84, V104, V115, V116 and V118 demo seeds: a
 * bakery catalogue (cakes, cupcakes, bread, short eats, party supplies, cake boxes, services) with categories, LKR prices
 * and quick keys, opening stock (Dr inventory / Cr opening equity) and opening cash, registers "Front counter" and
 * "Cake counter", a morning shift closed today and an afternoon shift open with sales by cash, card and bank transfer
 * (one verified against an imported bank credit, one pending), custom cakes and reservations this week, and cash on
 * delivery through two couriers (one delivered, collected and remitted today).
 *
 * <p>Demo profile only (never the hosted demo). Two transactions: the workspace and its users (skipped once the owner
 * exists), then the data (skipped once any {@code demo-cakerbakers-} key exists in the workspace or today's period is
 * closed). {@link CakeRBakersDayRollover} carries the till over to each new day.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1200)
public class CakeRBakersDemoSeed implements ApplicationRunner {
    /** The owner's supervisor PIN at both tills (demo only; documented in ACCEPTANCE.md). */
    public static final String PIN = "560731";

    /** The PIN this start uses: {@code app.demo.passwords.cakerbakers-pin} when set ({@link DemoAccounts}). */
    private String pin() {
        var sample = accounts.getIfAvailable();
        return sample != null ? sample.clientPin() : PIN;
    }

    public static final List<String> MODULES = List.of("INVENTORY", "FINANCE", "POS");
    static final String ACCENT = "#b0602a";

    private static final Logger log = LoggerFactory.getLogger(CakeRBakersDemoSeed.class);
    private static final String K = "demo-cakerbakers-";
    private static final BankingCommands.Mapping SIGNED =
            new BankingCommands.Mapping(1, "yyyy-MM-dd", 0, 1, 2, "SIGNED", 3, null, null, null, ".");

    /**
     * sku, name, type, unit, unit cost, category, opening quantity, price, shelf life in days (the day it came in
     * counting as the first), quick-key group and label.
     */
    private static final String[][] ITEMS = {
        {
            "CK-CHOC-1KG",
            "Chocolate fudge cake 1 kg",
            "FINISHED_GOOD",
            "pcs",
            "2600",
            "gateaux",
            "6",
            "5200",
            "3",
            "Cakes",
            "Choc fudge 1kg"
        },
        {
            "CK-RV-1KG",
            "Red velvet cake 1 kg",
            "FINISHED_GOOD",
            "pcs",
            "2900",
            "gateaux",
            "4",
            "5800",
            "3",
            "Cakes",
            "Red velvet 1kg"
        },
        {
            "CK-BF-1KG",
            "Black forest gateau 1 kg",
            "FINISHED_GOOD",
            "pcs",
            "2800",
            "gateaux",
            "4",
            "5600",
            "2",
            "Cakes",
            "Black forest 1kg"
        },
        {
            "CK-RIBBON-1KG",
            "Ribbon cake 1 kg",
            "FINISHED_GOOD",
            "pcs",
            "1700",
            "gateaux",
            "8",
            "3400",
            "3",
            "Cakes",
            "Ribbon cake 1kg"
        },
        {
            "CK-BUTTER-500",
            "Butter cake 500 g",
            "FINISHED_GOOD",
            "pcs",
            "750",
            "gateaux",
            "12",
            "1450",
            "3",
            "Cakes",
            "Butter cake 500g"
        },
        {
            "CK-CHOC-SLC",
            "Chocolate cake slice",
            "FINISHED_GOOD",
            "pcs",
            "220",
            "slices",
            "30",
            "450",
            "3",
            "Cakes",
            "Choc slice"
        },
        {
            "CK-CHEESE-SLC",
            "Baked cheesecake slice",
            "FINISHED_GOOD",
            "pcs",
            "380",
            "slices",
            "20",
            "750",
            "3",
            "Cakes",
            "Cheesecake slice"
        },
        {"CC-VAN", "Vanilla cupcake", "FINISHED_GOOD", "pcs", "110", "cupcakes", "48", "250", "3", "Cupcakes", "Vanilla"
        },
        {
            "CC-CHOC",
            "Chocolate cupcake",
            "FINISHED_GOOD",
            "pcs",
            "120",
            "cupcakes",
            "48",
            "280",
            "3",
            "Cupcakes",
            "Chocolate"
        },
        {
            "CC-RV",
            "Red velvet cupcake",
            "FINISHED_GOOD",
            "pcs",
            "140",
            "cupcakes",
            "36",
            "320",
            "3",
            "Cupcakes",
            "Red velvet"
        },
        {
            "BR-SANDWICH",
            "Sandwich bread loaf",
            "FINISHED_GOOD",
            "pcs",
            "140",
            "bread",
            "40",
            "260",
            "1",
            "Bread",
            "Sandwich loaf"
        },
        {"BR-BROWN", "Brown bread loaf", "FINISHED_GOOD", "pcs", "160", "bread", "25", "300", "1", "Bread", "Brown loaf"
        },
        {
            "BR-TEABUN",
            "Tea buns (pack of 4)",
            "FINISHED_GOOD",
            "pcs",
            "120",
            "bread",
            "30",
            "240",
            "1",
            "Bread",
            "Tea buns x4"
        },
        {
            "BR-ROLLS",
            "Dinner rolls (pack of 6)",
            "FINISHED_GOOD",
            "pcs",
            "150",
            "bread",
            "20",
            "320",
            "1",
            "Bread",
            "Dinner rolls x6"
        },
        {"BR-BAGUETTE", "French baguette", "FINISHED_GOOD", "pcs", "180", "bread", "15", "380", "1", "Bread", "Baguette"
        },
        {"PS-FISHBUN", "Fish bun", "FINISHED_GOOD", "pcs", "55", "shorteats", "60", "120", "1", "Short eats", "Fish bun"
        },
        {
            "PS-CHKROLL",
            "Chicken roll",
            "FINISHED_GOOD",
            "pcs",
            "70",
            "shorteats",
            "50",
            "150",
            "1",
            "Short eats",
            "Chicken roll"
        },
        {
            "PS-SAUSAGE",
            "Sausage roll",
            "FINISHED_GOOD",
            "pcs",
            "60",
            "shorteats",
            "40",
            "130",
            "1",
            "Short eats",
            "Sausage roll"
        },
        {
            "PS-CROISSANT",
            "Butter croissant",
            "FINISHED_GOOD",
            "pcs",
            "110",
            "pastries",
            "30",
            "240",
            "1",
            "Short eats",
            "Croissant"
        },
        {
            "PS-DANISH",
            "Apple danish",
            "FINISHED_GOOD",
            "pcs",
            "120",
            "pastries",
            "24",
            "260",
            "1",
            "Short eats",
            "Apple danish"
        },
        {
            "PS-ECLAIR",
            "Chocolate eclair",
            "FINISHED_GOOD",
            "pcs",
            "90",
            "pastries",
            "30",
            "200",
            "1",
            "Short eats",
            "Eclair"
        },
        {
            "TG-CANDLES",
            "Birthday candles (pack of 12)",
            "TRADING_GOOD",
            "pcs",
            "70",
            "candles",
            "80",
            "220",
            null,
            "Party",
            "Candles x12"
        },
        {
            "TG-NUMCANDLE",
            "Number candle (0-9)",
            "TRADING_GOOD",
            "pcs",
            "90",
            "candles",
            "60",
            "250",
            null,
            "Party",
            "Number candle"
        },
        {
            "TG-SPARKLER",
            "Cake sparkler candle",
            "TRADING_GOOD",
            "pcs",
            "60",
            "candles",
            "50",
            "180",
            null,
            "Party",
            "Sparkler"
        },
        {
            "TG-TOPPER",
            "Happy Birthday cake topper",
            "TRADING_GOOD",
            "pcs",
            "150",
            "toppers",
            "30",
            "450",
            null,
            "Party",
            "Cake topper"
        },
        {
            "TG-CARD",
            "Greeting card",
            "TRADING_GOOD",
            "pcs",
            "60",
            "toppers",
            "100",
            "180",
            null,
            "Party",
            "Greeting card"
        },
        {
            "PK-BOX-1KG",
            "Cake box 1 kg (white)",
            "TRADING_GOOD",
            "pcs",
            "65",
            "boxes",
            "150",
            "150",
            null,
            "Boxes",
            "Cake box 1kg"
        },
        {
            "PK-BOX-2KG",
            "Cake box 2 kg (white)",
            "TRADING_GOOD",
            "pcs",
            "95",
            "boxes",
            "80",
            "220",
            null,
            "Boxes",
            "Cake box 2kg"
        },
        {
            "PK-CUPBOX6",
            "Cupcake box (6 cups)",
            "TRADING_GOOD",
            "pcs",
            "80",
            "boxes",
            "60",
            "180",
            null,
            "Boxes",
            "Cupcake box 6"
        },
        {
            "MT-CAKE",
            "Custom celebration cake (per kg)",
            "MADE_TO_ORDER",
            "kg",
            "0",
            "custom",
            null,
            "6500",
            null,
            "Cake orders",
            "Custom cake kg"
        },
        {
            "MT-TIERED",
            "Tiered wedding cake (per kg)",
            "MADE_TO_ORDER",
            "kg",
            "0",
            "custom",
            null,
            "8500",
            null,
            "Cake orders",
            "Wedding cake kg"
        },
        {
            "SV-MESSAGE",
            "Message or name on cake",
            "SERVICE",
            "pcs",
            "0",
            "services",
            null,
            "300",
            null,
            "Cake orders",
            "Cake message"
        },
        {
            "NS-DELIVERY",
            "Delivery charge (Colombo and suburbs)",
            "NON_STOCK",
            "pcs",
            "0",
            "services",
            null,
            "600",
            null,
            "Cake orders",
            "Delivery"
        }
    };

    /** name, phone, address. */
    private static final String[][] CUSTOMERS = {
        {"Nethmi Perera", "0771234501", "12 Stanley Thilakaratne Mawatha, Nugegoda"},
        {"Kasun Fernando", "0712234502", "45/3 Old Kesbewa Road, Gangodawila"},
        {"Ayesha Jayasinghe", "0763234503", "8 Lake Drive, Kotte"},
        {"Ruwan Wickramasinghe", "0754234504", "221 High Level Road, Maharagama"},
        {"Lagoon View Guest House (demo)", "0115234505", "3 Lake Road, Boralesgamuwa"}
    };

    private final Store s;
    private final PasswordEncoder passwords;
    private final ProvisioningService provisioning;
    private final AccountActivation activations;
    private final WorkspaceBranding branding;
    private final ObjectProvider<DemoAccounts> accounts;
    private final CategoryService categories;
    private final CatalogService catalog;
    private final ItemService items;
    private final PosSetupService setup;
    private final PosSessionService sessions;
    private final PosSaleService sales;
    private final PosOverrideService overrides;
    private final PosLedger ledger;
    private final PosPickupService pickups;
    private final PosCakeProduction cakes;
    private final CodDeliveryService deliveries;
    private final CodRemittanceService remittances;
    private final PosTransferService transfers;
    private final PosTransferQuery transferQuery;
    private final BankAccountService banks;
    private final StatementImportService imports;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final boolean demo;
    private final WorkspaceLookup workspaces;

    CakeRBakersDemoSeed(
            Store s,
            PasswordEncoder passwords,
            ProvisioningService provisioning,
            AccountActivation activations,
            WorkspaceBranding branding,
            ObjectProvider<DemoAccounts> accounts,
            CategoryService categories,
            CatalogService catalog,
            ItemService items,
            PosSetupService setup,
            PosSessionService sessions,
            PosSaleService sales,
            PosOverrideService overrides,
            PosLedger ledger,
            PosPickupService pickups,
            PosCakeProduction cakes,
            CodDeliveryService deliveries,
            CodRemittanceService remittances,
            PosTransferService transfers,
            PosTransferQuery transferQuery,
            BankAccountService banks,
            StatementImportService imports,
            ObjectMapper json,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo,
            WorkspaceLookup workspaces) {
        this.s = s;
        this.workspaces = workspaces;
        this.passwords = passwords;
        this.provisioning = provisioning;
        this.activations = activations;
        this.branding = branding;
        this.accounts = accounts;
        this.categories = categories;
        this.catalog = catalog;
        this.items = items;
        this.setup = setup;
        this.sessions = sessions;
        this.sales = sales;
        this.overrides = overrides;
        this.ledger = ledger;
        this.pickups = pickups;
        this.cakes = cakes;
        this.deliveries = deliveries;
        this.remittances = remittances;
        this.transfers = transfers;
        this.transferQuery = transferQuery;
        this.banks = banks;
        this.imports = imports;
        this.json = json;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    /** The workspace's three users. */
    record People(String tenant, Actor owner, Actor cashier, Actor accounts) {}

    @Override
    public void run(ApplicationArguments args) {
        if (!demo) return;
        seed();
    }

    /** Both steps; each logs and rolls back on its own failure. */
    public void seed() {
        People people;
        try {
            people = tx.execute(status -> workspace());
        } catch (RuntimeException e) {
            log.warn("Choice Of Collection demo workspace was not added: {}", e.getMessage());
            return;
        }
        if (people == null) return;
        var sample = accounts.getIfAvailable();
        if (sample != null) sample.applyClient();
        try {
            TenantContext.run(people.tenant(), () -> tx.executeWithoutResult(status -> data(people)));
        } catch (RuntimeException e) {
            log.warn("Choice Of Collection demo data was not added: {}", e.getMessage());
        }
    }

    /** The workspace and its users, provisioned once by the platform operator; returns its people (or null). */
    People workspace() {
        // MB-1c: the workspace is found by its owner's sign-in name, then read under its own context.
        String existing = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        String tenant = existing != null ? existing : provisioned();
        if (tenant == null) return null;
        return TenantContext.call(tenant, () -> {
            var owner = actor(DemoAccounts.CLIENT_OWNER_EMAIL);
            var cashier = actor(DemoAccounts.CLIENT_CASHIER_EMAIL);
            var finance = actor(DemoAccounts.CLIENT_ACCOUNTS_EMAIL);
            if (owner == null || cashier == null || finance == null) return null;
            return new People(owner.tenant(), owner, cashier, finance);
        });
    }

    /** Provisions the workspace through the only platform operator; its id, or null without exactly one operator. */
    private String provisioned() {
        var operators = s.list("SELECT id,email,name FROM platform_operators WHERE retired_at IS NULL");
        if (operators.size() != 1) return null;
        var row = operators.getFirst();
        var op = new Operator(str(row, "id"), str(row, "email"), str(row, "name"));
        var workspace = provisioning.provision(
                op,
                new OperatorCommands.Provision(
                        DemoAccounts.CLIENT,
                        "LKR",
                        "LK",
                        "STANDARD",
                        "Dilini Wijesekera",
                        DemoAccounts.CLIENT_OWNER_EMAIL,
                        null,
                        "Nugegoda, Sri Lanka",
                        null,
                        MODULES),
                K + "workspace");
        String tenant = str(workspace, "id");
        String owner = str(workspace, "adminId");
        TenantContext.run(tenant, () -> {
            // A sample workspace: it signs in with the published password, so no activation link stays open.
            s.db().update("UPDATE users SET must_change_password=false WHERE tenant_id=? AND id=?", tenant, owner);
            activations.revokeOpen(tenant, owner);
            s.db().update("UPDATE tenants SET demo=true WHERE id=?", tenant);
            s.db().update("UPDATE factories SET name='Choice Of Collection shop' WHERE tenant_id=?", tenant);
            s.db().update(
                            "UPDATE warehouses SET name='Bakery store room' WHERE tenant_id=? AND id=?",
                            tenant,
                            tenant + "-raw");
            s.db().update(
                            "UPDATE warehouses SET name='Shop counter' WHERE tenant_id=? AND id=?",
                            tenant,
                            tenant + "-finished");
            branding.save(op, tenant, new WorkspaceBranding.Appearance(ACCENT, null), K + "branding");
            user(tenant, DemoAccounts.CLIENT_CASHIER_EMAIL, "Tharindu Silva", "CASHIER");
            user(tenant, DemoAccounts.CLIENT_ACCOUNTS_EMAIL, "Malsha Fernando", "FINANCE");
        });
        return tenant;
    }

    private void user(String tenant, String email, String name, String role) {
        s.db().update(
                        "INSERT INTO users(id,tenant_id,email,name,password_hash,role) VALUES(?,?,?,?,?,?)",
                        Store.id(),
                        tenant,
                        email,
                        name,
                        passwords.encode(Store.id() + Store.id()),
                        role);
    }

    private Actor actor(String email) {
        var rows = s.list("""
                SELECT u.id,u.tenant_id,u.email,u.name,u.role FROM users u JOIN tenants t ON t.id=u.tenant_id
                WHERE lower(u.email)=? AND t.name=? AND t.demo""", email, DemoAccounts.CLIENT);
        if (rows.size() != 1) return null;
        var u = rows.getFirst();
        return new Actor(str(u, "id"), str(u, "tenant_id"), str(u, "email"), str(u, "name"), str(u, "role"));
    }

    /** Idempotent: does nothing once a {@code demo-cakerbakers-} command has run in the workspace. */
    void data(People p) {
        String t = p.tenant();
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE ? LIMIT 1", t, K + "%")
                .isEmpty()) return;
        LocalDate today = Store.today();
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        t,
                        today)
                .isEmpty()) return;
        String shop = t + "-finished";
        Actor owner = p.owner();
        Actor cashier = p.cashier();
        Actor finance = p.accounts();

        // Catalogue: categories, customers, products, prices and quick keys.
        var category = new HashMap<String, String>();
        String cakesTop = category(owner, category, "cakes", "Cakes", null);
        category(owner, category, "gateaux", "Whole cakes and gateaux", cakesTop);
        category(owner, category, "slices", "Cake slices", cakesTop);
        category(owner, category, "cupcakes", "Cupcakes", cakesTop);
        category(owner, category, "custom", "Custom and wedding cakes", cakesTop);
        String bakery = category(owner, category, "bakery", "Bread and short eats", null);
        category(owner, category, "bread", "Bread and buns", bakery);
        category(owner, category, "shorteats", "Short eats", bakery);
        category(owner, category, "pastries", "Pastries", bakery);
        String party = category(owner, category, "party", "Party supplies", null);
        category(owner, category, "candles", "Candles", party);
        category(owner, category, "toppers", "Toppers and cards", party);
        category(owner, category, "boxes", "Cake boxes and packaging", null);
        category(owner, category, "services", "Cake services and delivery", null);

        var customers = new ArrayList<String>();
        for (int i = 0; i < CUSTOMERS.length; i++) {
            var c = CUSTOMERS[i];
            customers.add(str(
                    catalog.partner(
                            owner,
                            new CatalogCommands.Partner(
                                    c[0], "CUSTOMER", null, i == 4 ? 14 : 0, c[1], c[2], c[2], null, null),
                            K + "customer-" + (i + 1)),
                    "id"));
        }

        var ids = new HashMap<String, String>();
        var quickKeyPositions = new HashMap<String, Integer>();
        String from = today.minusDays(30).toString();
        for (var r : ITEMS) {
            boolean stocked = ItemTypes.stocked(r[2]);
            String id = str(
                    items.create(
                            owner,
                            new CatalogCommands.Item(
                                    r[0],
                                    r[1],
                                    r[2],
                                    r[3],
                                    new BigDecimal(r[4]),
                                    stocked ? new BigDecimal("5") : BigDecimal.ZERO,
                                    null,
                                    category.get(r[5]),
                                    stocked ? new BigDecimal("20") : BigDecimal.ZERO,
                                    stocked ? 1 : 0,
                                    null,
                                    null,
                                    null,
                                    r[8] != null ? "CHILLED" : "AMBIENT",
                                    stocked ? new BigDecimal("10") : null,
                                    true,
                                    null),
                            K + "item-" + r[0]),
                    "id");
            ids.put(r[0], id);
            setup.createPrice(
                    owner,
                    new PosCommands.PriceEntry(
                            "ITEM",
                            id,
                            r[3],
                            null,
                            null,
                            null,
                            new BigDecimal(r[7]),
                            false,
                            null,
                            null,
                            null,
                            null,
                            from,
                            null),
                    K + "price-" + r[0]);
            int position = quickKeyPositions.merge(r[9], 1, Integer::sum);
            setup.createQuickKey(
                    owner, new PosCommands.QuickKey(null, r[9], position, r[10], id, r[3], null), K + "key-" + r[0]);
            if (r[6] != null) opening(owner, shop, id, r[0], r[2], r[4], r[6], r[8], today);
        }

        // The cash in the safe that funds both floats (demo opening balance, Dr CASH / Cr opening equity).
        s.journal(
                owner,
                "CAKER-OPENING-CASH",
                "Choice Of Collection opening cash in the shop safe",
                "CASH",
                "OPENING_EQUITY",
                new BigDecimal("10000.00"));

        // Registers, cashiers and the owner's supervisor PIN.
        String front = register(
                owner,
                "FRONT",
                "Front counter",
                "FC",
                "Thank you for visiting Choice Of Collection! Fresh bakes daily from 7 am.",
                shop,
                "register-front");
        String counter = register(
                owner,
                "CAKE",
                "Cake counter",
                "CK",
                "Custom cakes: order 2 days ahead. Balance due on collection.",
                shop,
                "register-cake");
        setup.cashiers(owner, front, new PosCommands.Cashiers(List.of(cashier.id(), owner.id())), K + "cashiers-front");
        setup.cashiers(
                owner, counter, new PosCommands.Cashiers(List.of(owner.id(), cashier.id())), K + "cashiers-cake");
        overrides.setPin(owner, new PosCommands.Pin(pin()), K + "owner-pin");
        String cash = method(t, "CASH");
        String card = method(t, "CARD");
        String transfer = method(t, "BANK_QR");

        // Bank account and transfer verification (the accountant).
        String gl = str(s.one("SELECT id FROM gl_accounts WHERE tenant_id=? AND code='BANK'", t), "id");
        String bank = str(
                banks.register(
                        finance,
                        new BankingCommands.Account(
                                gl,
                                "Lanka Commercial Bank (demo), Nugegoda",
                                "1045 0021 7788",
                                today.minusDays(30).toString(),
                                BigDecimal.ZERO.setScale(2)),
                        K + "bank-account"),
                "id");
        transfers.configure(
                finance,
                transfer,
                new PosTransferCommands.Settings(
                        true,
                        bank,
                        PosTransferService.DEFAULT_FORMAT,
                        "Pay to Choice Of Collection, Lanka Commercial Bank (demo) ··7788, and quote the reference on the screen",
                        new BigDecimal("0.00"),
                        3,
                        7,
                        null),
                K + "transfer-settings");

        String swift = str(
                deliveries.courier(
                        owner, new CodDeliveryService.Courier("Colombo Swift Couriers (demo)"), K + "courier-1"),
                "id");
        String riders = str(
                deliveries.courier(
                        owner, new CodDeliveryService.Courier("Nugegoda Rider Express (demo)"), K + "courier-2"),
                "id");

        // Morning shift at the front counter, closed with an exact count.
        String morning = str(
                sessions.open(
                        cashier, new PosCommands.OpenSession(front, new BigDecimal("5000.00"), null), K + "shift-1"),
                "id");
        sale(
                cashier,
                morning,
                front,
                null,
                cashTenders(cash),
                "sale-1",
                ids,
                "PS-FISHBUN",
                "6",
                "PS-CHKROLL",
                "4",
                "BR-SANDWICH",
                "2");
        sale(
                cashier,
                morning,
                front,
                customers.get(1),
                cardTenders(card, "TID 2201", "4417", "C11Q7A"),
                "sale-2",
                ids,
                "CK-CHOC-1KG",
                "1",
                "PK-BOX-1KG",
                "1",
                "TG-CANDLES",
                "1");
        sale(cashier, morning, front, null, cashTenders(cash), "sale-3", ids, "BR-TEABUN", "2", "CK-BUTTER-500", "1");
        sale(
                cashier,
                morning,
                front,
                null,
                total -> List.of(
                        new PosCommands.Tender(cash, new BigDecimal("1000.00"), null, null, null),
                        new PosCommands.Tender(
                                card, total.subtract(new BigDecimal("1000.00")), "TID 2202", "0938", "D42K9P")),
                "sale-4",
                ids,
                "CK-RIBBON-1KG",
                "1",
                "CC-VAN",
                "6",
                "PK-CUPBOX6",
                "1");
        BigDecimal drawer = ledger.drawer(cashier, morning);
        BigDecimal cards = dec(s.db().queryForObject("""
                SELECT COALESCE(SUM(t.amount-t.refunded_amount),0) FROM pos_sale_tenders t
                JOIN pos_sales p ON p.tenant_id=t.tenant_id AND p.id=t.sale_id
                WHERE t.tenant_id=? AND p.session_id=? AND t.type='CARD'""", BigDecimal.class, t, morning));
        sessions.close(
                cashier,
                morning,
                new PosCommands.CloseSession(
                        List.of(new PosCommands.Count(cash, drawer, null), new PosCommands.Count(card, cards, null)),
                        null,
                        "Morning shift, drawer balanced"),
                K + "shift-1-close");

        // Afternoon shift, open: cash, card and two bank transfers.
        String afternoon = str(
                sessions.open(
                        cashier, new PosCommands.OpenSession(front, new BigDecimal("5000.00"), null), K + "shift-2"),
                "id");
        sale(cashier, afternoon, front, null, cashTenders(cash), "sale-5", ids, "PS-CROISSANT", "4", "PS-ECLAIR", "4");
        sale(
                cashier,
                afternoon,
                front,
                customers.get(2),
                cardTenders(card, "TID 2203", "7720", "F09L2M"),
                "sale-6",
                ids,
                "CC-RV",
                "6",
                "PK-CUPBOX6",
                "1");
        var taken = new ArrayList<Map<String, Object>>();
        String[][] transferSales = {{"CK-BF-1KG", "1", "PK-BOX-1KG", "1"}, {"CK-CHEESE-SLC", "4", "CK-CHOC-SLC", "2"}};
        for (int i = 0; i < transferSales.length; i++) {
            @SuppressWarnings("unchecked")
            var offered = ((List<Map<String, Object>>)
                            transferQuery.methods(cashier, afternoon).get("items"))
                    .stream()
                            .filter(m -> transfer.equals(m.get("method_id")))
                            .findFirst()
                            .orElseThrow();
            String reference = str(offered, "suggested_reference");
            String saleId = sale(
                    cashier,
                    afternoon,
                    front,
                    null,
                    total -> List.of(new PosCommands.Tender(transfer, total, reference, null, null)),
                    "sale-transfer-" + (i + 1),
                    ids,
                    transferSales[i]);
            taken.add(s.one("SELECT * FROM pos_bank_transfers WHERE tenant_id=? AND sale_id=?", t, saleId));
        }

        // The owner at the cake counter: a counter sale, custom cakes this week and reservations.
        String cakeShift = str(
                sessions.open(
                        owner, new PosCommands.OpenSession(counter, new BigDecimal("3000.00"), null), K + "shift-cake"),
                "id");
        sale(
                owner,
                cakeShift,
                counter,
                null,
                cashTenders(cash),
                "sale-cake-counter",
                ids,
                "TG-NUMCANDLE",
                "2",
                "TG-SPARKLER",
                "2",
                "TG-CARD",
                "1");
        String tomorrow = today.plusDays(1).toString();
        String inTwo = today.plusDays(2).toString();
        String inFour = today.plusDays(4).toString();

        String birthday = book(
                owner,
                cakeShift,
                counter,
                "CAKE",
                tomorrow + "T16:00",
                "Chocolate sponge, pink buttercream, write \"Happy 7th Birthday Sanuli\"",
                "5000",
                cart(customers.get(0), line(ids.get("MT-CAKE"), "kg", "1.5"), line(ids.get("SV-MESSAGE"), "pcs", "1")),
                "BDAY-SANULI",
                new PosCommands.CakeDetails(
                        "7th birthday",
                        tomorrow + "T09:00",
                        "Unicorn, pink and gold",
                        "Chocolate",
                        "1.5 kg",
                        "Nuts",
                        owner.id()),
                null,
                "cake-birthday");
        stage(owner, birthday, 0, "IN_PRODUCTION", "Sponges baked, filling tonight", "cake-birthday-start");

        String anniversary = book(
                owner,
                cakeShift,
                counter,
                "CAKE",
                tomorrow + "T11:00",
                "Red velvet, white roses, \"Happy 25th Anniversary\"",
                null,
                cart(customers.get(1), line(ids.get("MT-CAKE"), "kg", "1"), line(ids.get("SV-MESSAGE"), "pcs", "1")),
                "ANNIV-25",
                new PosCommands.CakeDetails(
                        "Silver anniversary",
                        tomorrow + "T07:30",
                        "White roses",
                        "Red velvet",
                        "1 kg",
                        null,
                        owner.id()),
                null,
                "cake-anniversary");
        stage(owner, anniversary, 0, "IN_PRODUCTION", "Iced", "cake-anniversary-start");
        stage(owner, anniversary, 1, "READY", "Boxed in the chiller", "cake-anniversary-ready");

        book(
                owner,
                cakeShift,
                counter,
                "CAKE",
                inTwo + "T14:00",
                "Office farewell, vanilla with mango filling, company colours blue and white",
                "3000",
                cart(customers.get(4), line(ids.get("MT-CAKE"), "kg", "2"), line(ids.get("SV-MESSAGE"), "pcs", "1")),
                "FAREWELL-LV",
                new PosCommands.CakeDetails(
                        "Farewell",
                        inTwo + "T08:00",
                        "Blue and white, logo topper",
                        "Vanilla mango",
                        "2 kg",
                        null,
                        owner.id()),
                null,
                "cake-farewell");

        book(
                owner,
                cakeShift,
                counter,
                "CAKE",
                inFour + "T15:00",
                "Three tiers, ivory fondant, fresh flowers supplied by the customer",
                "15000",
                cart(customers.get(3), line(ids.get("MT-TIERED"), "kg", "5")),
                "WED-WICKRAMA",
                new PosCommands.CakeDetails(
                        "Wedding", null, "Ivory fondant, three tiers", "Butter", "5 kg", "Egg", null),
                null,
                "cake-wedding");

        // Party supplies reserved with a deposit; the candles are collected today, the rest held.
        var partyCart = cart(
                customers.get(0),
                line(ids.get("TG-CANDLES"), "pcs", "2"),
                line(ids.get("TG-TOPPER"), "pcs", "1"),
                line(ids.get("TG-CARD"), "pcs", "1"),
                line(ids.get("PK-BOX-2KG"), "pcs", "1"));
        String reservation = book(
                owner,
                cakeShift,
                counter,
                "RESERVATION",
                tomorrow + "T16:00",
                "Collect with the birthday cake",
                "500",
                partyCart,
                "BDAY-SANULI",
                null,
                inTwo + "T18:00",
                "reservation-party");
        var collected = List.of(new PosCommands.PickupLine(1, new BigDecimal("2")));
        var quote = sales.quote(owner, counter, partyCart, reservation, collected);
        BigDecimal due = dec(quote.get("balance_due"));
        var receipt = sales.complete(
                owner,
                new PosCommands.Complete(
                        cakeShift,
                        partyCart,
                        due.signum() == 0 ? List.of() : List.of(new PosCommands.Tender(cash, due, null, null, null)),
                        dec(quote.get("total_amount")),
                        null,
                        null,
                        reservation,
                        collected,
                        0),
                K + "reservation-party-collect");
        printed(owner, saleId(receipt), K + "reservation-party");

        book(
                owner,
                cakeShift,
                counter,
                "RESERVATION",
                inTwo + "T10:00",
                "Two dozen cupcakes for a school party",
                "0",
                cart(customers.get(2), line(ids.get("CC-VAN"), "pcs", "12"), line(ids.get("CC-CHOC"), "pcs", "12")),
                null,
                null,
                inTwo + "T19:00",
                "reservation-cupcakes");

        // Cash on delivery, booked at the front counter: planned, out with a courier, and delivered and remitted.
        LocalDateTime tomorrowStart = today.plusDays(1).atStartOfDay();
        delivery(
                cashier,
                owner,
                afternoon,
                front,
                customers.get(3),
                "0",
                "cod-1",
                "Ruwan Wickramasinghe",
                "0754234504",
                "221 High Level Road, Maharagama",
                "Leave with the security desk",
                tomorrowStart.plusHours(15),
                line(ids.get("CK-RIBBON-1KG"), "pcs", "1"),
                line(ids.get("PK-BOX-1KG"), "pcs", "1"),
                line(ids.get("NS-DELIVERY"), "pcs", "1"));
        String out = delivery(
                cashier,
                owner,
                afternoon,
                front,
                customers.get(2),
                "0",
                "cod-2",
                "Ayesha Jayasinghe",
                "0763234503",
                "8 Lake Drive, Kotte",
                null,
                tomorrowStart.plusHours(10),
                line(ids.get("CC-CHOC"), "pcs", "6"),
                line(ids.get("PK-CUPBOX6"), "pcs", "1"),
                line(ids.get("NS-DELIVERY"), "pcs", "1"));
        dispatch(owner, out, riders, "NRE-3307", "cod-2-dispatch");
        String delivered = delivery(
                cashier,
                owner,
                afternoon,
                front,
                customers.get(0),
                "500",
                "cod-3",
                "Nethmi Perera",
                "0771234501",
                "12 Stanley Thilakaratne Mawatha, Nugegoda",
                "Birthday surprise: please call, do not ring the bell",
                now().plusHours(2).truncatedTo(ChronoUnit.MINUTES),
                line(ids.get("CK-CHOC-1KG"), "pcs", "1"),
                line(ids.get("PK-BOX-1KG"), "pcs", "1"),
                line(ids.get("NS-DELIVERY"), "pcs", "1"));
        dispatch(owner, delivered, swift, "CSC-10421", "cod-3-dispatch");
        var sold = deliveries.outcome(
                owner,
                delivered,
                new CodDeliveryService.Outcome("DELIVERED", now(), null, "Signed by N. Perera"),
                K + "cod-3-delivered");
        BigDecimal codDue = dec(sold.get("codAmount"));
        var collection = deliveries.collect(
                owner,
                delivered,
                new CodDeliveryService.Collection(now(), codDue, "Rider slip 10421"),
                K + "cod-3-collect");
        BigDecimal fee = new BigDecimal("250.00").min(codDue);
        String run = "CSC-RUN-" + today.getDayOfMonth();
        var approval = overrides.grant(
                cashier,
                new PosCommands.OverrideRequest(
                        front, CodRemittanceService.APPROVAL, swift + ":" + run, fee, owner.id(), pin()),
                K + "remittance-approval");
        remittances.remit(
                cashier,
                new CodRemittanceService.Remittance(
                        afternoon,
                        swift,
                        run,
                        codDue.subtract(fee),
                        fee,
                        List.of(new CodRemittanceService.Allocation(str(collection, "id"), codDue)),
                        str(approval, "id"),
                        "Courier fee per the agreed rate card"),
                K + "remittance");

        // Today's bank credits: the first transfer quotes its reference and is verified; the second is still pending.
        var rows = new ArrayList<List<String>>();
        rows.add(List.of("Date", "Description", "Reference", "Amount"));
        rows.add(List.of(
                today.toString(),
                "CEFT credit A SENEVIRATNE " + taken.get(0).get("reference"),
                "",
                amount(taken.get(0))));
        imports.importStatement(
                finance,
                bank,
                new BankingCommands.Import("choiceofcollection-bank-today.csv", SIGNED, rows, null, null, false),
                K + "statement");
        String line = str(
                s.one(
                        "SELECT id FROM bank_statement_lines WHERE tenant_id=? AND bank_account_id=? AND description=? AND match_id IS NULL",
                        t,
                        bank,
                        rows.get(1).get(1)),
                "id");
        transfers.verify(
                finance, str(taken.get(0), "id"), new PosTransferCommands.Verify(line, null), K + "transfer-verify-1");
    }

    private String category(Actor owner, Map<String, String> ids, String key, String name, String parent) {
        String id = str(
                categories.create(owner, new ItemCommands.Category(name, parent, null), K + "category-" + key), "id");
        ids.put(key, id);
        return id;
    }

    /**
     * A released opening lot in the shop at unit cost, expiring on its last selling day: the shelf life counts today, so
     * 1-day bread and short eats sell today only (Dr inventory / Cr opening equity).
     */
    private void opening(
            Actor owner,
            String shop,
            String item,
            String sku,
            String type,
            String cost,
            String quantity,
            String shelfLife,
            LocalDate today) {
        String lot = "cakerbakers-opening-" + item;
        s.db().update(
                        "INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost,expiry_date) VALUES(?,?,?,?,?,'RELEASED','OPENING','CAKER-OPENING',?,?)",
                        lot,
                        owner.tenant(),
                        "OPEN-" + sku,
                        item,
                        shop,
                        new BigDecimal(cost),
                        shelfLife == null ? null : today.plusDays(Math.max(Long.parseLong(shelfLife) - 1, 0)));
        BigDecimal value = s.ledger(owner, lot, new BigDecimal(quantity), "CAKER-OPENING", "DEMO_OPENING_STOCK");
        s.journal(
                owner,
                "CAKER-OPENING",
                "Choice Of Collection opening stock",
                PosLedger.inventoryAccount(type),
                "OPENING_EQUITY",
                value);
    }

    private String register(
            Actor owner, String code, String name, String prefix, String footer, String shop, String key) {
        return str(
                setup.createRegister(
                        owner,
                        new PosCommands.Register(
                                code,
                                name,
                                shop,
                                prefix,
                                "80",
                                "Choice Of Collection · " + name
                                        + "\n128 High Level Road, Nugegoda · 011 000 0000 (demo)",
                                footer,
                                true,
                                new BigDecimal("10"),
                                true,
                                new BigDecimal("500"),
                                new BigDecimal("10000"),
                                true),
                        K + key),
                "id");
    }

    private String method(String tenant, String code) {
        return str(s.one("SELECT id FROM pos_payment_methods WHERE tenant_id=? AND code=?", tenant, code), "id");
    }

    private interface Tenders {
        List<PosCommands.Tender> of(BigDecimal total);
    }

    /** Cash rounded up to the next Rs. 100 (change given), or the exact total when it is a round hundred. */
    private static Tenders cashTenders(String cash) {
        return total -> List.of(new PosCommands.Tender(
                cash,
                total.divide(new BigDecimal("100"), 0, RoundingMode.CEILING).multiply(new BigDecimal("100")),
                null,
                null,
                null));
    }

    private static Tenders cardTenders(String card, String terminal, String last4, String approval) {
        return total -> List.of(new PosCommands.Tender(card, total, terminal, last4, approval));
    }

    /** Quotes and completes a till sale of {@code skuQuantities} (sku, quantity, ...), then prints it; returns its ID. */
    private String sale(
            Actor actor,
            String session,
            String register,
            String customer,
            Tenders tenders,
            String key,
            Map<String, String> ids,
            String... skuQuantities) {
        var lines = new ArrayList<PosCommands.Line>();
        for (int i = 0; i < skuQuantities.length; i += 2)
            lines.add(line(ids.get(skuQuantities[i]), "pcs", skuQuantities[i + 1]));
        var cart = new PosCommands.Cart(customer, lines, null, null, null);
        BigDecimal total = dec(sales.quote(actor, register, cart).get("total_amount"));
        var receipt = sales.complete(
                actor, new PosCommands.Complete(session, cart, tenders.of(total), total, null, null), K + key);
        String id = saleId(receipt);
        printed(actor, id, K + key);
        return id;
    }

    @SuppressWarnings("unchecked")
    private static String saleId(Map<String, Object> receipt) {
        return str((Map<String, Object>) receipt.get("sale"), "id");
    }

    private void printed(Actor actor, String sale, String key) {
        sales.receiptPrint(actor, sale, new PosCommands.ReceiptPrint("PRINT", null), key + "-print");
        sales.receiptPrint(actor, sale, new PosCommands.ReceiptPrint("PRINTED", null), key + "-printed");
    }

    /** Books at the till for the quoted total; {@code advance} null pays the whole total as the deposit. */
    private String book(
            Actor actor,
            String session,
            String register,
            String kind,
            String pickupAt,
            String instructions,
            String advance,
            PosCommands.Cart cart,
            String reference,
            PosCommands.CakeDetails cake,
            String expiresAt,
            String key) {
        BigDecimal total = dec(sales.quote(actor, register, cart).get("total_amount"));
        return str(
                pickups.create(
                        actor,
                        new PosCommands.BookPickup(
                                session,
                                kind,
                                pickupAt,
                                instructions,
                                advance == null ? total : new BigDecimal(advance),
                                total,
                                cart,
                                reference,
                                cake,
                                expiresAt),
                        K + key),
                "id");
    }

    private void stage(Actor owner, String pickup, int version, String stage, String reason, String key) {
        var command = json.createObjectNode();
        command.put("expectedVersion", version);
        command.put("fulfilmentStatus", stage);
        command.put("reason", reason);
        cakes.update(owner, pickup, command, K + key);
    }

    /** A reservation booked at the till for delivery tomorrow, with its delivery planned; returns the delivery ID. */
    private String delivery(
            Actor cashier,
            Actor owner,
            String session,
            String register,
            String customer,
            String advance,
            String key,
            String recipient,
            String phone,
            String address,
            String instructions,
            LocalDateTime promised,
            PosCommands.Line... lines) {
        var cart = new PosCommands.Cart(customer, List.of(lines), null, null, null);
        BigDecimal total = dec(sales.quote(cashier, register, cart).get("total_amount"));
        String pickup = str(
                pickups.create(
                        cashier,
                        new PosCommands.BookPickup(
                                session,
                                "RESERVATION",
                                Store.today().plusDays(1) + "T16:00",
                                "Home delivery, cash on delivery",
                                new BigDecimal(advance),
                                total,
                                cart),
                        K + key + "-booking"),
                "id");
        return str(
                deliveries.plan(
                        owner,
                        new CodDeliveryService.Plan(
                                pickup, recipient, phone, address, instructions, promised, BigDecimal.ZERO, total),
                        K + key + "-plan"),
                "id");
    }

    private void dispatch(Actor owner, String delivery, String courier, String tracking, String key) {
        deliveries.dispatch(owner, delivery, new CodDeliveryService.Dispatch(courier, tracking, now()), K + key);
    }

    private static LocalDateTime now() {
        return CodDeliveryService.now().truncatedTo(ChronoUnit.SECONDS);
    }

    private static PosCommands.Cart cart(String customer, PosCommands.Line... lines) {
        return new PosCommands.Cart(customer, List.of(lines), null, null, null);
    }

    private static PosCommands.Line line(String item, String unit, String quantity) {
        return new PosCommands.Line(item, null, unit, new BigDecimal(quantity), null, null, null);
    }

    private static String amount(Map<String, Object> transfer) {
        return dec(transfer.get("amount")).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
