package lk.dexlanka.erp.industry;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.catalog.ItemService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.ShopFeatures;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.PosCommands;
import lk.dexlanka.erp.pos.PosSetupService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V133 (D15): the Shop type screen's writes (ADMIN): removing every sample product a start pack added in one click,
 * and switching the shop pages and overview cards. Applying a pack is the V83 apply
 * ({@link IndustryPackageService#apply}).
 *
 * <p>Removing a sample deactivates the product (through the item command: stock, documents and history stay), ends
 * its till prices and removes its quick keys, so it leaves the till and the product lists without deleting anything.
 * Samples the owner has already deactivated or re-activated by hand are left alone only when inactive; re-applying the
 * pack afterwards never brings a removed sample back (the planner keeps the inactive product and adds no price).
 */
@Service
public class StartPackService {
    private final Store s;
    private final ItemService items;
    private final PosSetupService pos;

    StartPackService(Store s, ItemService items, PosSetupService pos) {
        this.s = s;
        this.items = items;
        this.pos = pos;
    }

    /** The active sample products start packs added, oldest first. */
    List<Map<String, Object>> activeSamples(String tenant) {
        return s.list("""
                SELECT DISTINCT ON (i.id) i.id,i.sku,i.name,a.package_name,a.applied_at
                FROM industry_package_objects o
                JOIN industry_package_applications a ON a.tenant_id=o.tenant_id AND a.id=o.application_id
                JOIN items i ON i.tenant_id=o.tenant_id AND i.id=o.object_id
                WHERE o.tenant_id=? AND o.sample AND o.object_kind='ITEM' AND i.active
                ORDER BY i.id,a.applied_at""", tenant);
    }

    /** {@code POST /api/admin/start-pack/samples/remove}: 409 when no sample product is active. */
    @Transactional
    public Map<String, Object> removeSamples(Actor a, String key) {
        a.allow();
        return s.once(a, key, "start-pack-remove-samples", Map.of(), () -> {
            var samples = activeSamples(a.tenant());
            require(!samples.isEmpty(), "There are no sample products to remove");
            int prices = 0;
            int keys = 0;
            var skus = new ArrayList<String>();
            for (var item : samples) {
                String id = str(item, "id");
                String nested = IndustryPackageService.nestedKey(key, "SAMPLE:" + id);
                for (var p : s.list(
                        "SELECT id FROM pos_price_entries WHERE tenant_id=? AND item_id=? AND active ORDER BY id",
                        a.tenant(),
                        id)) {
                    pos.endPrice(
                            a,
                            str(p, "id"),
                            new PosCommands.EndPrice(null),
                            IndustryPackageService.nestedKey(key, "PRICE:" + str(p, "id")));
                    prices++;
                }
                for (var k : s.list(
                        "SELECT id FROM pos_quick_keys WHERE tenant_id=? AND item_id=? ORDER BY id", a.tenant(), id)) {
                    pos.deleteQuickKey(a, str(k, "id"), IndustryPackageService.nestedKey(key, "KEY:" + str(k, "id")));
                    keys++;
                }
                items.deactivate(a, id, nested);
                skus.add(str(item, "sku"));
            }
            s.audit(
                    a,
                    "START_PACK_SAMPLES_REMOVED",
                    "samples",
                    skus.size() + (skus.size() == 1 ? " sample product" : " sample products") + " deactivated, "
                            + prices
                            + " till prices ended, " + keys + " quick keys removed: "
                            + String.join(", ", skus.subList(0, Math.min(10, skus.size())))
                            + (skus.size() > 10 ? ", …" : ""));
            var out = new LinkedHashMap<String, Object>();
            out.put("removed", skus.size());
            out.put("prices_ended", prices);
            out.put("quick_keys_removed", keys);
            out.put("skus", skus);
            return out;
        });
    }

    /** {@code POST /api/admin/start-pack/features}: 409 without a shop profile or with an unknown feature or card. */
    @Transactional
    public Map<String, Object> features(Actor a, StartPackCommands.Features c, String key) {
        a.allow();
        return s.once(a, key, "start-pack-features", c, () -> {
            var rows = s.list("SELECT * FROM shop_profiles WHERE tenant_id=? FOR UPDATE", a.tenant());
            require(!rows.isEmpty(), "Choose your shop type first");
            var features = new LinkedHashSet<String>();
            for (String f : c.features()) {
                require(ShopFeatures.known(f), "Unknown shop page " + f);
                features.add(f);
            }
            var cards = new LinkedHashSet<String>();
            for (String card : c.overviewCards()) {
                require(ShopFeatures.OVERVIEW_CARDS.contains(card), "Unknown overview card " + card);
                cards.add(card);
            }
            var before = rows.getFirst();
            var was = ShopFeatures.strings(before.get("features"));
            var on = new ArrayList<String>();
            var off = new ArrayList<String>();
            for (var f : ShopFeatures.FEATURES) {
                boolean now = features.contains(f.code());
                if (now && !was.contains(f.code())) on.add(f.label());
                if (!now && was.contains(f.code())) off.add(f.label());
            }
            s.db().update(
                            "UPDATE shop_profiles SET features=?,overview_cards=?,updated_by=?,updated_at=now() WHERE tenant_id=?",
                            features.toArray(String[]::new),
                            cards.toArray(String[]::new),
                            a.id(),
                            a.tenant());
            s.audit(
                    a,
                    "SHOP_FEATURES_UPDATED",
                    str(before, "package_name"),
                    (on.isEmpty() ? "" : "Shown: " + String.join(", ", on) + " · ")
                            + (off.isEmpty() ? "" : "Hidden: " + String.join(", ", off) + " · ")
                            + "overview " + String.join(", ", cards),
                    "SHOP_PROFILE",
                    a.tenant());
            return ShopFeatures.describe(s, a.tenant());
        });
    }
}
