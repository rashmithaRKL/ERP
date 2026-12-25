package lk.dexlanka.erp.waste;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.TreeMap;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.inventory.AdjustmentService;
import lk.dexlanka.erp.inventory.InventoryCommands;
import lk.dexlanka.erp.notifications.NotificationCommands;
import lk.dexlanka.erp.notifications.NotificationEvent;
import lk.dexlanka.erp.notifications.NotificationService;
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
 * V128 demo data of the Choice Of Collection sample client (demo profile only, after its seed, day rollover and the
 * V125 bake plan): the shop as the waste settings' shop, an evening markdown on bread and short eats (−30 % from 18:00)
 * and a day-old markdown on cakes (−40 %, one more day), four weeks of the paper waste book (bread and short eats 3–8 %
 * of what sold, cakes less, one bad Poya day), a chilled delivery in the store room that expires this week (with the
 * morning expiry scan's alerts), and this morning's dropped tray of fish buns recorded through the leftovers screen.
 * Today's leftovers are left for the evening.
 *
 * <p>Everything goes through the real commands with {@code demo-v128-} keys; skipped once one exists in the workspace
 * or today's period is closed. One transaction, rolled back and logged on failure.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1280)
public class WasteDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(WasteDemoSeed.class);
    static final String K = "demo-v128-";

    /** Days of the paper waste book, up to yesterday. */
    static final int HISTORY_DAYS = 28;

    /** Share of the day's production wasted on the bad Poya day (rain kept the crowd away). */
    static final double BAD_POYA = 0.25;

    /** The chilled delivery: sku, quantity, unit cost, days until it expires. */
    static final String[][] CHILLED = {
        {"RM-MILK", "6", "480", "2"},
        {"RM-CREAM", "1", "2200", "3"},
        {"RM-CREAMCH", "1", "3800", "5"},
        {"RM-EGG", "60", "55", "12"}
    };

    private final Store s;
    private final WorkspaceLookup workspaces;
    private final AdjustmentService adjustments;
    private final WasteService waste;
    private final WasteQuery query;
    private final NotificationService notifications;
    private final TransactionTemplate tx;
    private final boolean demo;

    WasteDemoSeed(
            Store s,
            WorkspaceLookup workspaces,
            AdjustmentService adjustments,
            WasteService waste,
            WasteQuery query,
            NotificationService notifications,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.workspaces = workspaces;
        this.adjustments = adjustments;
        this.waste = waste;
        this.query = query;
        this.notifications = notifications;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (demo) seed();
    }

    /**
     * Seeds the Choice Of Collection workspace once; false when it is missing, already seeded, or the run failed
     * (logged).
     */
    public boolean seed() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant == null) return false;
        // tenants has no row-level security; only the demo workspace is ever seeded.
        if (s.list("SELECT 1 FROM tenants WHERE id=? AND demo AND name=?", tenant, DemoAccounts.CLIENT)
                .isEmpty()) return false;
        try {
            return Boolean.TRUE.equals(TenantContext.call(tenant, () -> tx.execute(status -> data(tenant))));
        } catch (RuntimeException e) {
            log.warn("Choice Of Collection waste and expiry demo data was not added: {}", e.getMessage());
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
        var owners = s.list(
                "SELECT id,tenant_id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?",
                tenant,
                DemoAccounts.CLIENT_OWNER_EMAIL);
        if (owners.size() != 1) return false;
        var u = owners.getFirst();
        Actor owner = new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
        var registers = s.list(
                "SELECT warehouse_id FROM pos_registers WHERE tenant_id=? AND active ORDER BY code,id LIMIT 1", tenant);
        if (registers.isEmpty()) return false;
        String shop = str(registers.getFirst(), "warehouse_id");
        var bakery = category(tenant, "Bread and short eats");
        var cakes = category(tenant, "Cakes");
        // The V125 bake plan seed brings the recipes and the old till's sales the waste book is measured against.
        if (bakery == null || cakes == null) return false;
        if (s.list("SELECT 1 FROM bake_sales_history WHERE tenant_id=? LIMIT 1", tenant)
                .isEmpty()) return false;

        waste.saveSettings(
                owner,
                new WasteCommands.Settings(shop, 7, BigDecimal.valueOf(15), "17:00", BigDecimal.valueOf(20), List.of()),
                K + "settings");
        waste.createRule(
                owner,
                new WasteCommands.Rule(
                        "Evening bread and short eats",
                        "EVENING",
                        null,
                        bakery,
                        BigDecimal.valueOf(30),
                        "18:00",
                        "21:30",
                        null,
                        true,
                        null),
                K + "rule-evening");
        waste.createRule(
                owner,
                new WasteCommands.Rule(
                        "Day-old cakes", "DAY_OLD", null, cakes, BigDecimal.valueOf(40), null, null, 1, true, null),
                K + "rule-day-old");

        history(owner, shop, cakes, today);
        chilled(owner, today);
        droppedTray(owner, shop, today);
        // The owner hears about the chilled delivery by SMS and e-mail (the V124 demo set the phone and address).
        notifications.saveEvent(
                owner,
                NotificationEvent.STOCK_EXPIRING.name(),
                new NotificationCommands.SaveEvent(List.of("SMS", "EMAIL")),
                K + "notify-stock-expiring");
        waste.scan(owner, K + "expiry-scan");
        return true;
    }

    /**
     * Four weeks of the paper waste book: each product's waste a share of what it sold that day (bread, short eats and
     * pastries 3–8 %, cakes 1–3 %), the bread left on Sundays given to the temple, a few damaged trays and staff meals,
     * and the last Poya day (rain, a quarter of the bake left over).
     */
    private void history(Actor owner, String shop, String cakes, LocalDate today) {
        LocalDate start = today.minusDays(HISTORY_DAYS);
        LocalDate end = today.minusDays(1);
        var cakeItems = new HashSet<String>();
        for (var r : s.list("""
                WITH RECURSIVE tree AS (
                  SELECT id FROM item_categories WHERE tenant_id=? AND id=?
                  UNION ALL SELECT c.id FROM item_categories c JOIN tree t ON c.parent_id=t.id WHERE c.tenant_id=?)
                SELECT i.id FROM items i WHERE i.tenant_id=? AND i.category_id IN (SELECT id FROM tree)""", owner.tenant(), cakes, owner.tenant(), owner.tenant())) cakeItems.add(str(r, "id"));
        var poya = new HashSet<LocalDate>();
        for (var r : s.list(
                "SELECT day FROM bake_calendar_days WHERE tenant_id=? AND kind='POYA' AND day BETWEEN ? AND ?",
                owner.tenant(),
                start,
                end)) poya.add(((java.sql.Date) r.get("day")).toLocalDate());
        var sold = new HashMap<String, BigDecimal>();
        for (var r : s.list("""
                SELECT h.item_id,h.day,h.quantity FROM bake_sales_history h
                JOIN bake_recipes b ON b.tenant_id=h.tenant_id AND b.item_id=h.item_id AND b.active AND b.shelf_life_days IS NOT NULL
                WHERE h.tenant_id=? AND h.day BETWEEN ? AND ?
                UNION ALL
                SELECT l.item_id,x.business_date,l.base_quantity FROM pos_sale_lines l
                JOIN pos_sales x ON x.tenant_id=l.tenant_id AND x.id=l.sale_id
                JOIN pos_registers g ON g.tenant_id=x.tenant_id AND g.id=x.register_id
                JOIN bake_recipes b ON b.tenant_id=l.tenant_id AND b.item_id=l.item_id AND b.active AND b.shelf_life_days IS NOT NULL
                WHERE l.tenant_id=? AND l.kind='ITEM' AND x.status='COMPLETED' AND g.warehouse_id=?
                  AND x.business_date BETWEEN ? AND ?""", owner.tenant(), start, end, owner.tenant(), shop, start, end))
            sold.merge(
                    str(r, "item_id") + "|" + ((java.sql.Date) r.get("day")).toLocalDate(),
                    dec(r.get("quantity")),
                    BigDecimal::add);
        var lines = new ArrayList<WasteCommands.HistoryLine>();
        int n = 0;
        for (var e : new TreeMap<>(sold).entrySet()) {
            n++;
            String item = e.getKey().substring(0, e.getKey().indexOf('|'));
            LocalDate day = LocalDate.parse(e.getKey().substring(e.getKey().indexOf('|') + 1));
            boolean cake = cakeItems.contains(item);
            long seed = day.toEpochDay() * 131 + item.hashCode();
            double pct = poya.contains(day) && !cake
                    ? BAD_POYA
                    : cake ? 0.01 + 0.02 * noise(seed) : 0.03 + 0.05 * noise(seed);
            double q = e.getValue().doubleValue() * pct / (1 - pct);
            long whole = (long) Math.floor(q + noise(seed * 7 + n));
            if (whole <= 0) continue;
            double pick = noise(seed * 13 + 5);
            String reason = !cake && day.getDayOfWeek() == DayOfWeek.SUNDAY
                    ? "DONATED"
                    : pick < 0.72 ? "EXPIRED" : pick < 0.84 ? "DAMAGED" : pick < 0.94 ? "STAFF_MEAL" : "QUALITY";
            lines.add(new WasteCommands.HistoryLine(day.toString(), item, reason, BigDecimal.valueOf(whole), null));
        }
        if (lines.isEmpty()) return;
        waste.history(
                owner,
                new WasteCommands.History(
                        shop,
                        "Paper waste book of the last four weeks (demo), typed in from the counter notebook",
                        lines),
                K + "history");
    }

    /**
     * A chilled delivery into the store room, through a stock adjustment, with its use-by dates: milk in two days, cream
     * in three, cream cheese in five (the week's expiring stock), eggs in twelve (outside the alert window).
     */
    private void chilled(Actor owner, LocalDate today) {
        var store = s.list(
                "SELECT id FROM warehouses WHERE tenant_id=? AND active ORDER BY (kind='RAW') DESC,id LIMIT 1",
                owner.tenant());
        if (store.isEmpty()) return;
        var lines = new ArrayList<InventoryCommands.AdjustmentLine>();
        var expiry = new HashMap<String, LocalDate>();
        for (var c : CHILLED) {
            var item = s.list("SELECT id FROM items WHERE tenant_id=? AND sku=?", owner.tenant(), c[0]);
            if (item.isEmpty()) continue;
            String id = str(item.getFirst(), "id");
            lines.add(new InventoryCommands.AdjustmentLine(
                    "FOUND",
                    null,
                    id,
                    str(store.getFirst(), "id"),
                    new BigDecimal(c[1]),
                    new BigDecimal(c[2]),
                    "CHILL-" + c[0].substring(3) + "-" + today.toString().replace("-", "")));
            expiry.put(id, today.plusDays(Long.parseLong(c[3])));
        }
        if (lines.isEmpty()) return;
        String id = str(
                adjustments.create(
                        owner,
                        new InventoryCommands.Adjustment(
                                "OTHER", "Demo chilled delivery: milk, cream, cream cheese and eggs", lines),
                        K + "chilled"),
                "id");
        var posted = adjustments.post(owner, id, K + "chilled-post");
        if (!"POSTED".equals(posted.get("status"))) {
            adjustments.cancel(owner, id, K + "chilled-cancel");
            return;
        }
        // A stock adjustment carries no use-by date; the delivery's dates are written on its new lots, as the V125 seed
        // does for the sample's opening lots.
        for (var e : expiry.entrySet())
            s.db().update(
                            "UPDATE lots l SET expiry_date=? WHERE l.tenant_id=? AND in_company(l.company_id) AND l.source_type='ADJUSTMENT' AND l.source_id=? AND l.item_id=?",
                            e.getValue(),
                            owner.tenant(),
                            id,
                            e.getKey());
    }

    /** This morning's dropped tray of fish buns and the staff's lunch, through the leftovers screen. */
    private void droppedTray(Actor owner, String shop, LocalDate today) {
        var lines = new ArrayList<WasteCommands.LeftoverLine>();
        var used = new HashSet<String>();
        for (var l : query.leftoverLots(owner.tenant(), shop, today)) {
            String sku = str(l, "sku");
            BigDecimal free = dec(l.get("quantity"));
            String reason = "PS-FISHBUN".equals(sku) ? "DAMAGED" : "PS-CHKROLL".equals(sku) ? "STAFF_MEAL" : null;
            BigDecimal q = new BigDecimal("PS-FISHBUN".equals(sku) ? "3" : "2");
            if (reason == null || free.compareTo(q) < 0 || !used.add(sku)) continue;
            lines.add(new WasteCommands.LeftoverLine(str(l, "lot_id"), "WASTE", reason, q));
        }
        if (lines.isEmpty()) return;
        waste.leftovers(
                owner,
                new WasteCommands.Leftovers(
                        today.toString(),
                        shop,
                        "Morning: a tray of fish buns dropped at the counter; chicken rolls for the staff lunch",
                        lines),
                K + "dropped-tray");
    }

    private String category(String tenant, String name) {
        var rows =
                s.list("SELECT id FROM item_categories WHERE tenant_id=? AND name=? ORDER BY id LIMIT 1", tenant, name);
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }

    /** A repeatable number in [0, 1). */
    static double noise(long seed) {
        long x = seed * 6364136223846793005L + 1442695040888963407L;
        x ^= x >>> 33;
        return (x & 0xFFFFFFL) / (double) 0x1000000L;
    }
}
