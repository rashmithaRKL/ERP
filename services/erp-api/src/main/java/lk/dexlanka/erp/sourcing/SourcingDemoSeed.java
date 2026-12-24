package lk.dexlanka.erp.sourcing;

import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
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
 * V111 demo data (fictional), recorded through the real commands as the demo planner and warehouse personas: preferred
 * links for items that name a V104 primary supplier, supplier links for the resins, colour and packaging (HDPE with a
 * backup supplier), warehouse stock levels in the raw-materials store, rPET resin substitutable by PET resin, the
 * 28 mm cap compatible with the 500 ml bottle and a PCO 1881 neck, the 750 ml food box being phased out in favour of
 * the 1 L container and the silicone cupcake mould discontinued.
 *
 * <p>Idempotent: skipped once any {@code demo-v111-} key exists; each part is skipped when its items, suppliers or
 * warehouse are missing. Runs in its own transaction after the earlier demo seeds.
 */
@Component
@Order(DemoSeed.ORDER + 1110)
@SeedsWorkspace(DemoPersonas.TENANT)
public class SourcingDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(SourcingDemoSeed.class);
    private static final String T = DemoPersonas.TENANT;
    private static final String RAW = T + "-raw";

    private final Store s;
    private final SupplierLinkService suppliers;
    private final StockLevelService levels;
    private final SubstitutionService substitutions;
    private final LifecycleService lifecycle;
    private final TransactionTemplate tx;
    private final boolean demo;

    public SourcingDemoSeed(
            Store s,
            SupplierLinkService suppliers,
            StockLevelService levels,
            SubstitutionService substitutions,
            LifecycleService lifecycle,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.suppliers = suppliers;
        this.levels = levels;
        this.substitutions = substitutions;
        this.lifecycle = lifecycle;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Item suppliers and reorder demo data (V111) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v111-} command has run. */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v111-%' LIMIT 1", T)
                .isEmpty()) return;

        // Items created with a V104 primary supplier after the migration ran (a new demo database) get their link.
        var primaries = s.list("""
                SELECT i.id,i.primary_supplier_id,i.supplier_sku FROM items i
                JOIN partners p ON p.tenant_id=i.tenant_id AND p.id=i.primary_supplier_id
                WHERE i.tenant_id=? AND i.purchasable AND p.active AND p.type='SUPPLIER'
                  AND NOT EXISTS (SELECT 1 FROM item_suppliers x WHERE x.tenant_id=i.tenant_id AND x.item_id=i.id)
                ORDER BY i.sku""", T);
        int n = 0;
        for (var p : primaries)
            suppliers.add(
                    DemoPersonas.PLANNER,
                    str(p, "id"),
                    new SourcingCommands.SupplierLink(
                            str(p, "primary_supplier_id"),
                            (String) p.get("supplier_sku"),
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            true,
                            null),
                    "demo-v111-primary-" + (++n));

        link("hdpe", "resinco", "LPT-HD5502", "25", "20", "480", 7, true, "25 kg bags", "demo-v111-link-hdpe");
        link("hdpe", "colorco", "CTL-HD-01", "25", "8", "505", 12, false, "Backup source", "demo-v111-link-hdpe2");
        link("pet", "resinco", "LPT-PET80", "25", "20", "515", 7, true, null, "demo-v111-link-pet");
        link("color", "colorco", "CTL-MB-BLUE", "5", "4", "1800", 10, true, null, "demo-v111-link-color");
        link("carton", "packco", "ECP-C50", "100", "5", "120", 5, true, "Bundles of 100", "demo-v111-link-carton");
        link("label", "packco", "ECP-L500", "1000", "10", "2.4", 14, true, "Rolls of 1,000", "demo-v111-link-label");

        level("hdpe", "1000", "1500", "4000", null, "demo-v111-level-hdpe");
        level("pet", "800", "1200", null, "2000", "demo-v111-level-pet");
        level("color", "100", "150", "400", null, "demo-v111-level-color");
        level("carton", "500", "1000", "3000", null, "demo-v111-level-carton");
        level("label", "5000", "10000", "30000", null, "demo-v111-level-label");

        String rpet = itemBySku("RM-010");
        if (rpet != null && exists("pet"))
            substitutions.addSubstitute(
                    DemoPersonas.PLANNER,
                    rpet,
                    new SourcingCommands.Substitute("pet", 1, "Virgin PET resin when rPET is short"),
                    "demo-v111-substitute-rpet");
        if (exists("cap") && exists("bottle")) {
            substitutions.addCompatibility(
                    DemoPersonas.PLANNER,
                    "cap",
                    new SourcingCommands.Compatibility("bottle", null, null),
                    "demo-v111-compatible-cap-bottle");
            substitutions.addCompatibility(
                    DemoPersonas.PLANNER,
                    "cap",
                    new SourcingCommands.Compatibility(null, "PCO 1881 28 mm neck", "Standard beverage neck finish"),
                    "demo-v111-compatible-cap-pco");
        }
        if (exists("food") && exists("container"))
            lifecycle.change(
                    DemoPersonas.PLANNER,
                    "food",
                    new SourcingCommands.Lifecycle(
                            "PHASE_OUT", "Customers are moving to the 1 L container", "container"),
                    "demo-v111-lifecycle-food");
        String mould = itemBySku("TG-MOULD-12");
        if (mould != null)
            lifecycle.change(
                    DemoPersonas.PLANNER,
                    mould,
                    new SourcingCommands.Lifecycle(
                            "DISCONTINUED", "The supplier stopped this mould; sell the remaining stock", null),
                    "demo-v111-lifecycle-mould");
    }

    private void link(
            String item,
            String supplier,
            String code,
            String pack,
            String minOrder,
            String price,
            int lead,
            boolean preferred,
            String notes,
            String key) {
        if (!exists(item)
                || s.list("SELECT 1 FROM partners WHERE tenant_id=? AND id=? AND active", T, supplier)
                        .isEmpty()
                || !s.list(
                                "SELECT 1 FROM item_suppliers WHERE tenant_id=? AND item_id=? AND supplier_id=?",
                                T,
                                item,
                                supplier)
                        .isEmpty()) return;
        suppliers.add(
                DemoPersonas.PLANNER,
                item,
                new SourcingCommands.SupplierLink(
                        supplier,
                        code,
                        null,
                        new BigDecimal(pack),
                        new BigDecimal(minOrder),
                        new BigDecimal(price),
                        null,
                        lead,
                        preferred,
                        notes),
                key);
    }

    private void level(String item, String min, String point, String max, String reorder, String key) {
        if (!exists(item)
                || s.list("SELECT 1 FROM warehouses WHERE tenant_id=? AND id=? AND active", T, RAW)
                        .isEmpty()) return;
        levels.set(
                DemoPersonas.WAREHOUSE,
                item,
                new SourcingCommands.StockLevel(
                        RAW,
                        new BigDecimal(min),
                        new BigDecimal(point),
                        max == null ? null : new BigDecimal(max),
                        reorder == null ? null : new BigDecimal(reorder)),
                key);
    }

    private boolean exists(String itemId) {
        return !s.list("SELECT 1 FROM items WHERE tenant_id=? AND id=?", T, itemId)
                .isEmpty();
    }

    private String itemBySku(String sku) {
        var rows = s.list("SELECT id FROM items WHERE tenant_id=? AND sku=?", T, sku);
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }
}
