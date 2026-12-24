package lk.dexlanka.erp.catalog;

import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.SeedsWorkspace;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.PosCommands;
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
 * V104 demo data (fictional) for the pilot bakery and celebration-supplies shop, recorded through the real commands:
 * retail categories with subcategories, a fictional supplier, cake tools (trading goods with brands and supplier
 * SKUs), retail ingredients (consumables sold by weight and volume, cream chilled), foil balloons sold singly or by
 * the box of 6, a celebration hamper kit, a cake decoration service, a local delivery (non-stock) and a custom
 * celebration cake made to order. Every item is priced on all registers with standard VAT and has a quick key, so all
 * of them can be sold at the demo till ("Front counter"); the made-to-order cake is booked there as a cake order.
 *
 * <p>Stocked items get a small opening lot in the shop warehouse (Dr raw-materials inventory, where trading goods
 * and consumables are valued, / Cr opening equity), like the V84 demo opening stock.
 *
 * <p>Idempotent: skipped once any {@code demo-v104-} key exists, when the demo tenant, the shop warehouse or the
 * standard VAT code is missing, or today's period is closed; runs in its own transaction after the V84 till seed.
 */
@Component
@Order(DemoSeed.ORDER + 1040)
@SeedsWorkspace(DemoPersonas.TENANT)
public class RetailDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(RetailDemoSeed.class);
    private static final String T = DemoPersonas.TENANT;
    private static final Actor ADMIN = DemoPersonas.ADMIN;
    private static final Actor PLANNER = DemoPersonas.PLANNER;

    /** sku, name, type, unit, standard cost, category key, brand, supplier SKU, storage, opening quantity. */
    private static final String[][] ITEMS = {
        {
            "TG-NOZ-1M",
            "Piping nozzle 1M open star",
            "TRADING_GOOD",
            "pcs",
            "120",
            "piping",
            "Sugarcraft Pro",
            "ISS-1M",
            "AMBIENT",
            "60"
        },
        {
            "TG-SPAT-23",
            "Offset spatula 23 cm",
            "TRADING_GOOD",
            "pcs",
            "450",
            "tools",
            "Sugarcraft Pro",
            "ISS-SP23",
            "AMBIENT",
            "25"
        },
        {
            "TG-MOULD-12",
            "Silicone cupcake mould (12 cups)",
            "TRADING_GOOD",
            "pcs",
            "650",
            "moulds",
            "BakeCraft",
            null,
            "AMBIENT",
            "15"
        },
        {"CN-ICING", "Icing sugar", "CONSUMABLE", "kg", "380", "sugar", "Island Pantry", "ISS-IC1", "AMBIENT", "40"},
        {"CN-CREAM", "Whipping cream", "CONSUMABLE", "l", "1100", "dairy", "Hill Country Dairy", null, "CHILLED", "20"},
        {
            "TG-BALLOON",
            "Foil number balloon",
            "TRADING_GOOD",
            "pcs",
            "140",
            "balloons",
            "PartyGlow",
            "ISS-FB",
            "AMBIENT",
            "120"
        },
        {
            "TG-CANDLES",
            "Birthday candles (pack of 12)",
            "TRADING_GOOD",
            "pcs",
            "70",
            "candles",
            "PartyGlow",
            null,
            "AMBIENT",
            "80"
        },
        {"TG-CARD", "Greeting card", "TRADING_GOOD", "pcs", "60", "candles", null, null, "AMBIENT", "100"},
        {"KT-HAMPER", "Celebration hamper", "KIT", "pcs", "0", "hampers", null, null, "AMBIENT", null},
        {"SV-DECOR", "Cake decoration (custom message)", "SERVICE", "pcs", "0", "services", null, null, "AMBIENT", null
        },
        {"NS-DELIVERY", "Local delivery", "NON_STOCK", "pcs", "0", "services", null, null, "AMBIENT", null},
        {"MT-CAKE", "Custom celebration cake", "MADE_TO_ORDER", "kg", "0", "cakes", null, null, "CHILLED", null}
    };

    /** sku, unit, price; quick key category, position and label (none for the second unit of an item). */
    private static final String[][] PRICES = {
        {"TG-NOZ-1M", "pcs", "290.00", "Cake tools", "1", "Nozzle 1M"},
        {"TG-SPAT-23", "pcs", "1250.00", "Cake tools", "2", "Spatula"},
        {"TG-MOULD-12", "pcs", "1650.00", "Cake tools", "3", "Cupcake mould"},
        {"CN-ICING", "kg", "850.00", "Ingredients", "1", "Icing sugar kg"},
        {"CN-ICING", "g", "0.85", "Ingredients", "2", "Icing sugar g"},
        {"CN-CREAM", "l", "1950.00", "Ingredients", "3", "Cream litre"},
        {"CN-CREAM", "ml", "1.95", null, null, null},
        {"TG-BALLOON", "pcs", "350.00", "Celebration", "1", "Balloon"},
        {"TG-BALLOON", "box", "1950.00", "Celebration", "2", "Balloons box 6"},
        {"TG-CANDLES", "pcs", "220.00", "Celebration", "3", "Candles"},
        {"TG-CARD", "pcs", "180.00", "Celebration", "4", "Greeting card"},
        {"KT-HAMPER", "pcs", "2950.00", "Celebration", "5", "Hamper"},
        {"SV-DECOR", "pcs", "1500.00", "Cake orders", "1", "Decoration"},
        {"NS-DELIVERY", "pcs", "600.00", "Cake orders", "2", "Local delivery"},
        {"MT-CAKE", "kg", "6500.00", "Cake orders", "3", "Custom cake kg"}
    };

    private final Store s;
    private final CategoryService categories;
    private final CatalogService catalog;
    private final ItemService items;
    private final KitService kits;
    private final PosSetupService pos;
    private final TransactionTemplate tx;
    private final boolean demo;

    RetailDemoSeed(
            Store s,
            CategoryService categories,
            CatalogService catalog,
            ItemService items,
            KitService kits,
            PosSetupService pos,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.categories = categories;
        this.catalog = catalog;
        this.items = items;
        this.kits = kits;
        this.pos = pos;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Retail catalogue demo data (V104) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v104-} command has run. */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v104-%' LIMIT 1", T)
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
        var vat = s.list("SELECT id FROM tax_codes WHERE tenant_id=? AND code='VAT-STD' AND active", T);
        if (vat.isEmpty()) return;
        for (var row : ITEMS)
            if (!s.list("SELECT 1 FROM items WHERE tenant_id=? AND sku=?", T, row[0])
                    .isEmpty()) return;

        // Categories: top level, then subcategories (children).
        var category = new HashMap<String, String>();
        String tools = category(category, "cake-tools", "Cake tools", null);
        category(category, "piping", "Piping and nozzles", tools);
        category(category, "tools", "Spatulas and smoothers", tools);
        category(category, "moulds", "Moulds and cutters", tools);
        String ingredients = category(category, "ingredients", "Baking ingredients", null);
        category(category, "sugar", "Sugar and icing", ingredients);
        category(category, "dairy", "Dairy and cream", ingredients);
        String party = category(category, "party", "Party and gifts", null);
        category(category, "balloons", "Balloons", party);
        category(category, "candles", "Candles and cards", party);
        category(category, "hampers", "Gift hampers", party);
        category(category, "services", "Cake services", null);
        category(category, "cakes", "Celebration cakes", null);

        String supplier = str(
                catalog.partner(
                        ADMIN,
                        new CatalogCommands.Partner(
                                "Island Sugarcraft Supplies (demo)",
                                "SUPPLIER",
                                "orders@sugarcraft.example",
                                30,
                                null,
                                null,
                                null,
                                null,
                                null),
                        "demo-v104-supplier"),
                "id");

        var ids = new HashMap<String, String>();
        for (var r : ITEMS) {
            boolean stocked = ItemTypes.stocked(r[2]);
            String id = str(
                    items.create(
                            PLANNER,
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
                                    stocked ? 7 : 0,
                                    r[6],
                                    r[7] == null ? null : supplier,
                                    r[7],
                                    r[8],
                                    stocked ? new BigDecimal("10") : null,
                                    true,
                                    null),
                            "demo-v104-item-" + r[0]),
                    "id");
            ids.put(r[0], id);
        }
        items.setConversion(
                PLANNER,
                ids.get("TG-BALLOON"),
                new ItemCommands.Conversion("box", new BigDecimal("6"), true, true),
                "demo-v104-balloon-box");
        kits.set(
                PLANNER,
                ids.get("KT-HAMPER"),
                new ItemCommands.Kit(List.of(
                        new ItemCommands.KitComponent(ids.get("TG-BALLOON"), new BigDecimal("2")),
                        new ItemCommands.KitComponent(ids.get("TG-CANDLES"), BigDecimal.ONE),
                        new ItemCommands.KitComponent(ids.get("TG-CARD"), BigDecimal.ONE))),
                "demo-v104-hamper-kit");

        String vatId = str(vat.getFirst(), "id");
        String from = today.minusDays(30).toString();
        for (var p : PRICES) {
            pos.createPrice(
                    ADMIN,
                    new PosCommands.PriceEntry(
                            "ITEM",
                            ids.get(p[0]),
                            p[1],
                            null,
                            null,
                            null,
                            new BigDecimal(p[2]),
                            false,
                            null,
                            null,
                            vatId,
                            null,
                            from,
                            null),
                    "demo-v104-price-" + p[0] + "-" + p[1]);
            if (p[3] != null)
                pos.createQuickKey(
                        ADMIN,
                        new PosCommands.QuickKey(null, p[3], Integer.valueOf(p[4]), p[5], ids.get(p[0]), p[1], null),
                        "demo-v104-key-" + p[0] + "-" + p[1]);
        }

        for (var r : ITEMS) if (r[9] != null) opening(warehouse, ids.get(r[0]), r[0], r[4], r[9], today);
    }

    private String category(Map<String, String> ids, String key, String name, String parent) {
        String id = str(
                categories.create(ADMIN, new ItemCommands.Category(name, parent, null), "demo-v104-category-" + key),
                "id");
        ids.put(key, id);
        return id;
    }

    /**
     * A released opening lot in the shop warehouse at standard cost (Dr raw-materials inventory, where trading goods and
     * consumables are valued / Cr opening equity).
     */
    private void opening(String warehouse, String item, String sku, String cost, String quantity, LocalDate today) {
        String lot = "v104-opening-" + item;
        s.db().update(
                        "INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost,expiry_date) VALUES(?,?,?,?,?,'RELEASED','OPENING','V104-OPENING',?,?)",
                        lot,
                        T,
                        "RT-" + sku,
                        item,
                        warehouse,
                        new BigDecimal(cost),
                        sku.equals("CN-CREAM") ? today.plusDays(21) : null);
        BigDecimal value = s.ledger(ADMIN, lot, new BigDecimal(quantity), "V104-OPENING", "DEMO_OPENING_STOCK");
        s.journal(
                ADMIN, "V104-OPENING", "Demonstration retail opening stock", "RAW_INVENTORY", "OPENING_EQUITY", value);
    }
}
