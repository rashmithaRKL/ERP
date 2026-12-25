package lk.dexlanka.erp.bakery;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.catalog.CatalogCommands;
import lk.dexlanka.erp.catalog.ItemService;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.forecasting.DailyDemandForecaster;
import lk.dexlanka.erp.inventory.AdjustmentService;
import lk.dexlanka.erp.inventory.InventoryCommands;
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
 * V125 demo data of the Choice Of Collection sample client (demo profile only, after its seed and day rollover): the bakery's
 * ingredients with opening stock in the store room (stock adjustments), recipes for every bakery product with
 * buttercream, sponges and bread dough as sub-recipes, eight weeks of daily sales imported from "the old till", a Poya day
 * coming up (and the two before it in the history), a week of past bake plans (the Results tab), and a supplier price
 * rise of canned mackerel that pushes the fish bun below its margin target (a margin alert).
 *
 * <p>Everything goes through the real commands with {@code demo-v125-} keys; skipped once one exists in the workspace or
 * today's period is closed. One transaction, rolled back and logged on failure.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1250)
public class BakeryDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(BakeryDemoSeed.class);
    static final String K = "demo-v125-";
    static final String MACKEREL = "RM-MACKEREL";
    static final BigDecimal MACKEREL_NEW_PRICE = new BigDecimal("2000");

    /** sku, name, uom, cost per unit, opening stock, storage. */
    static final String[][] INGREDIENTS = {
        {"RM-FLOUR", "Wheat flour", "kg", "240", "60", "AMBIENT"},
        {"RM-WWFLOUR", "Wholemeal flour", "kg", "320", "10", "AMBIENT"},
        {"RM-SUGAR", "White sugar", "kg", "280", "25", "AMBIENT"},
        {"RM-ICING", "Icing sugar", "kg", "520", "10", "AMBIENT"},
        {"RM-BUTTER", "Butter (unsalted)", "kg", "2600", "10", "CHILLED"},
        {"RM-MARG", "Margarine", "kg", "900", "12", "CHILLED"},
        {"RM-EGG", "Eggs", "pcs", "55", "300", "CHILLED"},
        {"RM-MILK", "Fresh milk", "l", "480", "10", "CHILLED"},
        {"RM-COCOA", "Cocoa powder", "kg", "3200", "2", "AMBIENT"},
        {"RM-CHOC", "Dark cooking chocolate", "kg", "4200", "3", "AMBIENT"},
        {"RM-YEAST", "Instant yeast", "kg", "1800", "1", "AMBIENT"},
        {"RM-SALT", "Salt", "kg", "120", "3", "AMBIENT"},
        {"RM-OIL", "Vegetable oil", "l", "900", "10", "AMBIENT"},
        {"RM-CREAMCH", "Cream cheese", "kg", "3800", "3", "CHILLED"},
        {"RM-CREAM", "Whipping cream", "l", "2200", "0.4", "CHILLED"},
        {MACKEREL, "Canned mackerel", "kg", "1400", "6", "AMBIENT"},
        {"RM-CHICKEN", "Chicken (boneless)", "kg", "1900", "5", "FROZEN"},
        {"RM-SAUSAGE", "Chicken sausages", "pcs", "45", "60", "FROZEN"},
        {"RM-POTATO", "Potatoes", "kg", "380", "15", "AMBIENT"},
        {"RM-ONION", "Onions", "kg", "320", "6", "AMBIENT"},
        {"RM-SPICE", "Curry spice mix", "kg", "2400", "1", "AMBIENT"},
        {"RM-CHERRY", "Cherry filling", "kg", "2800", "2", "AMBIENT"},
        {"RM-APPLE", "Apple pie filling", "kg", "1600", "3", "AMBIENT"},
        {"RM-COLOUR", "Red food colour", "ml", "3", "500", "AMBIENT"},
        {"RM-VANILLA", "Vanilla essence", "ml", "4", "500", "AMBIENT"}
    };

    /** Sub-recipes (semi-finished, kept in no stock): sku, name. */
    static final String[][] INTERMEDIATES = {
        {"SF-BUTTERCREAM", "Buttercream"},
        {"SF-SPONGE-CHOC", "Chocolate sponge"},
        {"SF-SPONGE-VAN", "Vanilla sponge"},
        {"SF-DOUGH", "Bread dough"}
    };

    /**
     * Recipes: product sku, batch, round to (null: whole batches), labour and overhead per batch, shelf life (days),
     * section, planned, then ingredient sku and quantity per batch pairs.
     */
    static final String[][] RECIPES = {
        {
            "SF-BUTTERCREAM",
            "1",
            null,
            "0",
            "0",
            null,
            "",
            "false",
            "RM-BUTTER",
            "0.4",
            "RM-ICING",
            "0.6",
            "RM-VANILLA",
            "5"
        },
        {
            "SF-SPONGE-CHOC",
            "1",
            null,
            "0",
            "0",
            null,
            "",
            "false",
            "RM-FLOUR",
            "0.25",
            "RM-SUGAR",
            "0.25",
            "RM-EGG",
            "5",
            "RM-BUTTER",
            "0.15",
            "RM-COCOA",
            "0.06",
            "RM-MILK",
            "0.1"
        },
        {
            "SF-SPONGE-VAN",
            "1",
            null,
            "0",
            "0",
            null,
            "",
            "false",
            "RM-FLOUR",
            "0.3",
            "RM-SUGAR",
            "0.28",
            "RM-EGG",
            "5",
            "RM-BUTTER",
            "0.2",
            "RM-MILK",
            "0.1",
            "RM-VANILLA",
            "5"
        },
        {
            "SF-DOUGH",
            "10",
            null,
            "0",
            "0",
            null,
            "",
            "false",
            "RM-FLOUR",
            "6",
            "RM-SUGAR",
            "0.3",
            "RM-YEAST",
            "0.08",
            "RM-SALT",
            "0.1",
            "RM-MARG",
            "0.3"
        },
        {
            "CK-CHOC-1KG",
            "4",
            "1",
            "800",
            "400",
            "3",
            "Cakes",
            "true",
            "SF-SPONGE-CHOC",
            "2.8",
            "SF-BUTTERCREAM",
            "1.2",
            "RM-CHOC",
            "0.4",
            "RM-COCOA",
            "0.05"
        },
        {
            "CK-RV-1KG",
            "4",
            "1",
            "800",
            "400",
            "3",
            "Cakes",
            "true",
            "SF-SPONGE-VAN",
            "2.8",
            "RM-COCOA",
            "0.03",
            "RM-COLOUR",
            "40",
            "RM-CREAMCH",
            "0.6",
            "RM-ICING",
            "0.4",
            "RM-BUTTER",
            "0.2"
        },
        {
            "CK-BF-1KG",
            "4",
            "1",
            "800",
            "400",
            "2",
            "Cakes",
            "true",
            "SF-SPONGE-CHOC",
            "2.6",
            "RM-CREAM",
            "1.2",
            "RM-CHERRY",
            "0.6",
            "RM-CHOC",
            "0.2"
        },
        {
            "CK-RIBBON-1KG",
            "4",
            "1",
            "600",
            "400",
            "3",
            "Cakes",
            "true",
            "SF-SPONGE-VAN",
            "3",
            "SF-BUTTERCREAM",
            "1",
            "RM-COLOUR",
            "20"
        },
        {
            "CK-BUTTER-500",
            "8",
            "2",
            "400",
            "300",
            "3",
            "Cakes",
            "true",
            "RM-FLOUR",
            "1",
            "RM-SUGAR",
            "1",
            "RM-BUTTER",
            "1",
            "RM-EGG",
            "16",
            "RM-MILK",
            "0.2",
            "RM-VANILLA",
            "10"
        },
        {
            "CK-CHOC-SLC",
            "16",
            "4",
            "200",
            "100",
            "3",
            "Cakes",
            "true",
            "SF-SPONGE-CHOC",
            "1.4",
            "SF-BUTTERCREAM",
            "0.5",
            "RM-CHOC",
            "0.1"
        },
        {
            "CK-CHEESE-SLC",
            "12",
            "4",
            "300",
            "200",
            "3",
            "Cakes",
            "true",
            "RM-CREAMCH",
            "1",
            "RM-SUGAR",
            "0.25",
            "RM-EGG",
            "4",
            "RM-BUTTER",
            "0.15",
            "RM-FLOUR",
            "0.2",
            "RM-CREAM",
            "0.2"
        },
        {"CC-VAN", "24", "6", "300", "200", "3", "Cakes", "true", "SF-SPONGE-VAN", "1.2", "SF-BUTTERCREAM", "0.6"},
        {
            "CC-CHOC",
            "24",
            "6",
            "300",
            "200",
            "3",
            "Cakes",
            "true",
            "SF-SPONGE-CHOC",
            "1.2",
            "SF-BUTTERCREAM",
            "0.6",
            "RM-COCOA",
            "0.02"
        },
        {
            "CC-RV",
            "24",
            "6",
            "300",
            "200",
            "3",
            "Cakes",
            "true",
            "SF-SPONGE-VAN",
            "1.2",
            "RM-COLOUR",
            "15",
            "RM-COCOA",
            "0.015",
            "RM-CREAMCH",
            "0.4",
            "RM-ICING",
            "0.3"
        },
        {"BR-SANDWICH", "20", "5", "400", "300", "1", "Bread", "true", "SF-DOUGH", "12", "RM-MARG", "0.2"},
        {
            "BR-BROWN",
            "20",
            "5",
            "400",
            "300",
            "1",
            "Bread",
            "true",
            "RM-WWFLOUR",
            "5",
            "RM-FLOUR",
            "2",
            "RM-YEAST",
            "0.07",
            "RM-SALT",
            "0.1",
            "RM-SUGAR",
            "0.2",
            "RM-MARG",
            "0.3"
        },
        {
            "BR-TEABUN",
            "20",
            "5",
            "300",
            "200",
            "1",
            "Bread",
            "true",
            "SF-DOUGH",
            "6",
            "RM-SUGAR",
            "0.6",
            "RM-MARG",
            "0.3",
            "RM-EGG",
            "6"
        },
        {"BR-ROLLS", "20", "5", "300", "200", "1", "Bread", "true", "SF-DOUGH", "7.2", "RM-BUTTER", "0.3", "RM-EGG", "4"
        },
        {
            "BR-BAGUETTE",
            "15",
            "5",
            "300",
            "300",
            "1",
            "Bread",
            "true",
            "RM-FLOUR",
            "4.5",
            "RM-YEAST",
            "0.05",
            "RM-SALT",
            "0.09"
        },
        {
            "PS-FISHBUN",
            "40",
            "10",
            "300",
            "200",
            "1",
            "Short eats",
            "true",
            "SF-DOUGH",
            "3.2",
            MACKEREL,
            "0.9",
            "RM-POTATO",
            "1.2",
            "RM-ONION",
            "0.3",
            "RM-SPICE",
            "0.04",
            "RM-OIL",
            "0.15",
            "RM-EGG",
            "2"
        },
        {
            "PS-CHKROLL",
            "40",
            "10",
            "300",
            "200",
            "1",
            "Short eats",
            "true",
            "RM-FLOUR",
            "1.6",
            "RM-EGG",
            "6",
            "RM-MILK",
            "0.3",
            "RM-CHICKEN",
            "0.8",
            "RM-POTATO",
            "1",
            "RM-ONION",
            "0.3",
            "RM-SPICE",
            "0.05",
            "RM-OIL",
            "0.6"
        },
        {
            "PS-SAUSAGE",
            "40",
            "10",
            "300",
            "200",
            "1",
            "Short eats",
            "true",
            "RM-FLOUR",
            "1.6",
            "RM-MARG",
            "0.8",
            "RM-SALT",
            "0.02",
            "RM-SAUSAGE",
            "40",
            "RM-EGG",
            "2"
        },
        {
            "PS-CROISSANT",
            "30",
            "6",
            "400",
            "300",
            "1",
            "Pastries",
            "true",
            "RM-FLOUR",
            "1.5",
            "RM-BUTTER",
            "0.75",
            "RM-SUGAR",
            "0.15",
            "RM-YEAST",
            "0.03",
            "RM-SALT",
            "0.03",
            "RM-MILK",
            "0.4",
            "RM-EGG",
            "2"
        },
        {
            "PS-DANISH",
            "24",
            "6",
            "300",
            "200",
            "1",
            "Pastries",
            "true",
            "RM-FLOUR",
            "1.2",
            "RM-BUTTER",
            "0.6",
            "RM-SUGAR",
            "0.15",
            "RM-YEAST",
            "0.025",
            "RM-EGG",
            "2",
            "RM-APPLE",
            "1.2"
        },
        {
            "PS-ECLAIR",
            "30",
            "6",
            "300",
            "200",
            "1",
            "Pastries",
            "true",
            "RM-FLOUR",
            "0.4",
            "RM-BUTTER",
            "0.3",
            "RM-EGG",
            "8",
            "RM-MILK",
            "0.5",
            "RM-CREAM",
            "0.5",
            "RM-CHOC",
            "0.2"
        },
        {
            "MT-CAKE",
            "1",
            "0.5",
            "500",
            "200",
            null,
            "Cake orders",
            "true",
            "SF-SPONGE-VAN",
            "0.7",
            "SF-BUTTERCREAM",
            "0.4"
        }
    };

    /** Typical daily sales of each product on an ordinary day (the imported history scales it by weekday). */
    /**
     * The shelf lives the first V125 seed gave (days after baking) where they differ from {@link #RECIPES}, which count
     * the bake day: bread, buns, short eats and pastries sell the day they are baked.
     */
    static final Map<String, Integer> V125_SHELF_LIFE = Map.of(
            "CK-RIBBON-1KG", 4,
            "CK-BUTTER-500", 5,
            "BR-SANDWICH", 2,
            "BR-BROWN", 2,
            "BR-TEABUN", 2,
            "BR-ROLLS", 2,
            "PS-CROISSANT", 2,
            "PS-DANISH", 2,
            "PS-ECLAIR", 2);

    static final Map<String, Integer> DAILY = new LinkedHashMap<>();

    static {
        DAILY.put("CK-CHOC-1KG", 2);
        DAILY.put("CK-RV-1KG", 2);
        DAILY.put("CK-BF-1KG", 2);
        DAILY.put("CK-RIBBON-1KG", 2);
        DAILY.put("CK-BUTTER-500", 4);
        DAILY.put("CK-CHOC-SLC", 10);
        DAILY.put("CK-CHEESE-SLC", 6);
        DAILY.put("CC-VAN", 10);
        DAILY.put("CC-CHOC", 10);
        DAILY.put("CC-RV", 8);
        DAILY.put("BR-SANDWICH", 12);
        DAILY.put("BR-BROWN", 6);
        DAILY.put("BR-TEABUN", 8);
        DAILY.put("BR-ROLLS", 5);
        DAILY.put("BR-BAGUETTE", 4);
        DAILY.put("PS-FISHBUN", 20);
        DAILY.put("PS-CHKROLL", 18);
        DAILY.put("PS-SAUSAGE", 12);
        DAILY.put("PS-CROISSANT", 8);
        DAILY.put("PS-DANISH", 6);
        DAILY.put("PS-ECLAIR", 8);
    }

    /** Days between full-moon Poya days in the demo calendar. */
    static final int LUNAR = 30;

    /** The coming Poya day in the demo calendar, days after the seed. */
    static final int POYA_AHEAD = 5;

    static final BigDecimal POYA = new BigDecimal("1.3");

    private final Store s;
    private final WorkspaceLookup workspaces;
    private final ItemService items;
    private final AdjustmentService adjustments;
    private final BakeryService bakery;
    private final BakePlanService plans;
    private final BakePlanner planner;
    private final TransactionTemplate tx;
    private final boolean demo;

    BakeryDemoSeed(
            Store s,
            WorkspaceLookup workspaces,
            ItemService items,
            AdjustmentService adjustments,
            BakeryService bakery,
            BakePlanService plans,
            BakePlanner planner,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.workspaces = workspaces;
        this.items = items;
        this.adjustments = adjustments;
        this.bakery = bakery;
        this.plans = plans;
        this.planner = planner;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (demo) seed();
    }

    /** Seeds the Choice Of Collection workspace once; false when it is missing, already seeded, or the run failed (logged). */
    public boolean seed() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant == null) return false;
        // tenants has no row-level security; only the demo workspace is ever seeded.
        if (s.list("SELECT 1 FROM tenants WHERE id=? AND demo AND name=?", tenant, DemoAccounts.CLIENT)
                .isEmpty()) return false;
        boolean seeded;
        try {
            seeded = Boolean.TRUE.equals(TenantContext.call(tenant, () -> tx.execute(status -> data(tenant))));
        } catch (RuntimeException e) {
            log.warn("Choice Of Collection bake plan demo data was not added: {}", e.getMessage());
            return false;
        }
        try {
            TenantContext.call(tenant, () -> tx.execute(status -> shelfLifeFix(tenant)));
        } catch (RuntimeException e) {
            log.warn("Choice Of Collection shelf lives were not corrected: {}", e.getMessage());
        }
        return seeded;
    }

    /**
     * Corrects a workspace seeded with the first V125 shelf lives: each recipe still on its old value is saved through
     * the recipe command ({@code demo-v125-shelf-life-fix-<sku>}), and the sample's opening lots stop selling after
     * their last day, or today when that has passed. A no-op on a fresh seed, a rerun, and a recipe a visitor changed.
     */
    int shelfLifeFix(String tenant) {
        var owners = s.list(
                "SELECT id,tenant_id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?",
                tenant,
                DemoAccounts.CLIENT_OWNER_EMAIL);
        if (owners.size() != 1) return 0;
        var u = owners.getFirst();
        Actor owner = new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
        int fixed = 0;
        for (var r : RECIPES) {
            Integer before = V125_SHELF_LIFE.get(r[0]);
            if (before == null) continue;
            var rows = s.list("""
                    SELECT b.id,b.item_id,b.batch_quantity,b.round_to,b.labour_per_batch,b.overhead_per_batch,b.section,
                           b.planned,b.notes,b.version
                    FROM bake_recipes b JOIN items i ON i.tenant_id=b.tenant_id AND i.id=b.item_id
                    WHERE b.tenant_id=? AND i.sku=? AND b.active AND b.shelf_life_days=?""", tenant, r[0], before);
            if (rows.isEmpty()) continue;
            var b = rows.getFirst();
            var lines = new ArrayList<BakeryCommands.RecipeLine>();
            for (var l : s.list(
                    "SELECT item_id,quantity FROM bake_recipe_lines WHERE tenant_id=? AND recipe_id=? ORDER BY line_no",
                    tenant,
                    str(b, "id"))) lines.add(new BakeryCommands.RecipeLine(str(l, "item_id"), dec(l.get("quantity"))));
            bakery.saveRecipe(
                    owner,
                    new BakeryCommands.Recipe(
                            str(b, "item_id"),
                            dec(b.get("batch_quantity")),
                            b.get("round_to") == null ? null : dec(b.get("round_to")),
                            dec(b.get("labour_per_batch")),
                            dec(b.get("overhead_per_batch")),
                            Integer.valueOf(r[5]),
                            str(b, "section"),
                            Boolean.TRUE.equals(b.get("planned")),
                            str(b, "notes"),
                            lines,
                            ((Number) b.get("version")).intValue()),
                    K + "shelf-life-fix-" + r[0]);
            fixed++;
        }
        LocalDate today = Store.today();
        // The sample's opening lots were inserted directly by its seed; their expiry is corrected the same way.
        s.db().update("""
                        UPDATE lots l SET expiry_date=GREATEST((l.created_at AT TIME ZONE 'Asia/Colombo')::date+r.shelf_life_days-1,?)
                        FROM bake_recipes r
                        WHERE r.tenant_id=l.tenant_id AND r.item_id=l.item_id AND r.active AND r.shelf_life_days>0
                          AND l.tenant_id=? AND in_company(l.company_id) AND l.source_type='OPENING' AND l.source_id='CAKER-OPENING'
                          AND l.expiry_date>GREATEST((l.created_at AT TIME ZONE 'Asia/Colombo')::date+r.shelf_life_days-1,?)""", today, tenant, today);
        return fixed;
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
        var owners = s.list(
                "SELECT id,tenant_id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?",
                tenant,
                DemoAccounts.CLIENT_OWNER_EMAIL);
        if (owners.size() != 1) return false;
        var u = owners.getFirst();
        Actor owner = new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
        var ids = new HashMap<String, String>();
        for (var row : s.list("SELECT id,sku FROM items WHERE tenant_id=?", tenant))
            ids.put(str(row, "sku"), str(row, "id"));
        for (String sku : DAILY.keySet()) if (!ids.containsKey(sku)) return false;
        String store = str(
                s.one(
                        "SELECT id FROM warehouses WHERE tenant_id=? AND active ORDER BY (kind='RAW') DESC,id LIMIT 1",
                        tenant),
                "id");

        ingredients(owner, ids, store);
        recipes(owner, ids);
        bakery.saveSettings(
                owner,
                new BakeryCommands.Settings(
                        6,
                        BigDecimal.TEN,
                        BigDecimal.valueOf(25),
                        BigDecimal.TEN,
                        BigDecimal.valueOf(25),
                        "LATEST",
                        null),
                K + "settings");
        var gateaux = s.list(
                "SELECT id FROM item_categories WHERE tenant_id=? AND name=?", tenant, "Whole cakes and gateaux");
        if (!gateaux.isEmpty())
            bakery.saveThreshold(
                    owner,
                    new BakeryCommands.CategoryThreshold(str(gateaux.getFirst(), "id"), BigDecimal.valueOf(40)),
                    K + "threshold-gateaux");

        LocalDate poya = today.plusDays(POYA_AHEAD);
        for (int i = 0; i < 3; i++) {
            LocalDate day = poya.minusDays((long) LUNAR * i);
            bakery.saveDay(
                    owner,
                    new BakeryCommands.CalendarDay(day.toString(), "POYA", "Full moon Poya day", POYA),
                    K + "poya-" + i);
        }
        history(owner, ids, today, poya);
        pastPlans(owner, today);

        // A supplier's letter: canned mackerel up from Rs. 1,400 to Rs. 2,000 a kilo. The fish bun drops below target.
        bakery.recordPrice(
                owner,
                new BakeryCommands.IngredientPrice(
                        ids.get(MACKEREL),
                        MACKEREL_NEW_PRICE,
                        today.toString(),
                        "Supplier price increase from this week"),
                K + "price-mackerel");
        return true;
    }

    /** The ingredients and their opening stock in the store room, in stock adjustments under the approval limit. */
    private void ingredients(Actor owner, Map<String, String> ids, String store) {
        var lines = new ArrayList<InventoryCommands.AdjustmentLine>();
        for (var r : INGREDIENTS) {
            String id = ids.get(r[0]);
            if (id == null) {
                id = str(
                        items.create(
                                owner,
                                new CatalogCommands.Item(
                                        r[0],
                                        r[1],
                                        "RAW_MATERIAL",
                                        r[2],
                                        new BigDecimal(r[3]),
                                        BigDecimal.ZERO,
                                        "Baking ingredient (V125 demo)",
                                        null,
                                        null,
                                        3,
                                        null,
                                        null,
                                        null,
                                        r[5],
                                        null,
                                        false,
                                        true),
                                K + "item-" + r[0]),
                        "id");
                ids.put(r[0], id);
            }
            lines.add(new InventoryCommands.AdjustmentLine(
                    "FOUND", null, id, store, new BigDecimal(r[4]), new BigDecimal(r[3]), null));
        }
        for (var r : INTERMEDIATES)
            if (!ids.containsKey(r[0]))
                ids.put(
                        r[0],
                        str(
                                items.create(
                                        owner,
                                        new CatalogCommands.Item(
                                                r[0],
                                                r[1],
                                                "SEMI_FINISHED",
                                                "kg",
                                                BigDecimal.ZERO,
                                                BigDecimal.ZERO,
                                                "Made and used the same day (sub-recipe, V125 demo)",
                                                null,
                                                null,
                                                0,
                                                null,
                                                null,
                                                null,
                                                null,
                                                null,
                                                false,
                                                false),
                                        K + "item-" + r[0]),
                                "id"));
        var chunk = new ArrayList<InventoryCommands.AdjustmentLine>();
        BigDecimal value = BigDecimal.ZERO;
        int n = 0;
        for (var line : lines) {
            BigDecimal v = line.quantity().multiply(line.unitCost());
            if (!chunk.isEmpty() && value.add(v).compareTo(BigDecimal.valueOf(45000)) > 0) {
                opening(owner, chunk, ++n);
                chunk = new ArrayList<>();
                value = BigDecimal.ZERO;
            }
            chunk.add(line);
            value = value.add(v);
        }
        if (!chunk.isEmpty()) opening(owner, chunk, ++n);
    }

    private void opening(Actor owner, List<InventoryCommands.AdjustmentLine> lines, int n) {
        String id = str(
                adjustments.create(
                        owner,
                        new InventoryCommands.Adjustment(
                                "OTHER", "Demo opening stock of baking ingredients (part " + n + ")", lines),
                        K + "opening-" + n),
                "id");
        adjustments.post(owner, id, K + "opening-" + n + "-post");
    }

    private void recipes(Actor owner, Map<String, String> ids) {
        for (var r : RECIPES) {
            var lines = new ArrayList<BakeryCommands.RecipeLine>();
            for (int i = 8; i + 1 < r.length; i += 2)
                lines.add(new BakeryCommands.RecipeLine(ids.get(r[i]), new BigDecimal(r[i + 1])));
            bakery.saveRecipe(
                    owner,
                    new BakeryCommands.Recipe(
                            ids.get(r[0]),
                            new BigDecimal(r[1]),
                            r[2] == null ? null : new BigDecimal(r[2]),
                            new BigDecimal(r[3]),
                            new BigDecimal(r[4]),
                            r[5] == null ? null : Integer.valueOf(r[5]),
                            r[6],
                            Boolean.valueOf(r[7]),
                            null,
                            lines,
                            null),
                    K + "recipe-" + r[0]);
        }
    }

    /**
     * Eight weeks of daily sales from the old till, up to the day before the shop's first sale on this till: a
     * weekend-heavy week, a slow upward trend, day-to-day noise, the past Poya days busier, and one office order that
     * tripled the fish buns (the forecast leaves it out).
     */
    private void history(Actor owner, Map<String, String> ids, LocalDate today, LocalDate poya) {
        var first = s.one(
                "SELECT COALESCE(MIN(business_date),?) AS d FROM pos_sales WHERE tenant_id=?", today, owner.tenant());
        LocalDate end = ((java.sql.Date) first.get("d")).toLocalDate().minusDays(1);
        if (end.isAfter(today.minusDays(1))) end = today.minusDays(1);
        LocalDate start = today.minusDays(56);
        var lines = new ArrayList<BakeryCommands.HistoryLine>();
        int product = 0;
        for (var e : DAILY.entrySet()) {
            product++;
            for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
                double q = e.getValue() * weekday(d.getDayOfWeek());
                q *= 0.95 + 0.1 * (d.toEpochDay() - start.toEpochDay()) / 56.0;
                q *= 0.88 + 0.24 * noise(d.toEpochDay() * 31 + product * 7);
                if ((poya.toEpochDay() - d.toEpochDay()) % LUNAR == 0) q *= POYA.doubleValue();
                if (e.getKey().equals("PS-FISHBUN") && d.equals(today.minusDays(21))) q *= 3;
                lines.add(new BakeryCommands.HistoryLine(
                        ids.get(e.getKey()), d.toString(), BigDecimal.valueOf(Math.max(0, Math.round(q)))));
            }
        }
        if (!lines.isEmpty()) bakery.importHistory(owner, new BakeryCommands.HistoryImport(lines), K + "history");
    }

    /** Plans for the past week, confirmed at the forecast before netting stock (the Results tab compares them). */
    private void pastPlans(Actor owner, LocalDate today) {
        String warehouse = str(
                s.one(
                        "SELECT warehouse_id FROM pos_registers WHERE tenant_id=? AND active ORDER BY code,id LIMIT 1",
                        owner.tenant()),
                "warehouse_id");
        for (int back = 7; back >= 1; back--) {
            LocalDate day = today.minusDays(back);
            var lines = new ArrayList<BakeryCommands.PlanLine>();
            for (var sug : planner.suggestions(owner.tenant(), warehouse, day)) {
                if (!DAILY.containsKey(str(sug, "sku"))) continue;
                BigDecimal gross = dec(sug.get("forecast"))
                        .multiply(BigDecimal.ONE.add(dec(sug.get("buffer_pct")).movePointLeft(2)))
                        .add(dec(sug.get("orders_quantity")));
                lines.add(new BakeryCommands.PlanLine(
                        str(sug, "item_id"), DailyDemandForecaster.roundUp(gross, dec(sug.get("rounding")))));
            }
            if (lines.isEmpty()) continue;
            plans.confirm(
                    owner,
                    new BakeryCommands.ConfirmPlan(day.toString(), warehouse, "Demo: last week's plan", lines, null),
                    K + "plan-" + back);
        }
    }

    /** Sri Lankan bakery week: weekends busiest, Tuesday quietest. */
    static double weekday(DayOfWeek d) {
        return switch (d) {
            case MONDAY -> 0.9;
            case TUESDAY -> 0.85;
            case WEDNESDAY -> 0.9;
            case THURSDAY -> 0.95;
            case FRIDAY -> 1.1;
            case SATURDAY -> 1.35;
            case SUNDAY -> 1.25;
        };
    }

    /** A repeatable number in [0, 1). */
    static double noise(long seed) {
        long x = seed * 6364136223846793005L + 1442695040888963407L;
        x ^= x >>> 33;
        return (x & 0xFFFFFFL) / (double) 0x1000000L;
    }
}
