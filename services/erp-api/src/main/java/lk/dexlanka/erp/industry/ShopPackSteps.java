package lk.dexlanka.erp.industry;

import static lk.dexlanka.erp.platform.Store.str;

import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.PosCommands;
import lk.dexlanka.erp.pos.PosSetupService;
import lk.dexlanka.erp.serials.SerialCommands;
import lk.dexlanka.erp.serials.SerialService;
import lk.dexlanka.erp.tax.StatutoryService;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxCommands;
import lk.dexlanka.erp.waste.WasteService;
import org.springframework.stereotype.Component;

/**
 * V133 (D15): the shop start-pack steps of an apply, each through the existing public domain command (tax regime,
 * item tax, serial settings, till price and quick key, register, expiry alert window), joining the apply's transaction
 * with a nested idempotency key, so every rule and audit event applies as if the owner had entered it by hand. Only the
 * shop profile and the item sale controls (V133's own tables) are written here directly.
 */
@Component
class ShopPackSteps {
    private final Store s;
    private final StatutoryService statutory;
    private final TaxAdminService taxes;
    private final SerialService serials;
    private final PosSetupService pos;
    private final WasteService waste;
    private final PackagePlanner planner;

    ShopPackSteps(
            Store s,
            StatutoryService statutory,
            TaxAdminService taxes,
            SerialService serials,
            PosSetupService pos,
            WasteService waste,
            PackagePlanner planner) {
        this.s = s;
        this.statutory = statutory;
        this.taxes = taxes;
        this.serials = serials;
        this.pos = pos;
        this.waste = waste;
        this.planner = planner;
    }

    /** The Sri Lanka regime version (its VAT and SSCL codes and, where none were chosen, the tax settings). */
    String taxes(Actor a, String version, String key) {
        statutory.applyVersion(a, "LK", version, key);
        return "LK";
    }

    /** After a shop item is created: its sales tax code (when it exists), serial tracking and sale controls. */
    void itemSetup(Actor a, String itemId, PackageDefinition.Item it, String key) {
        if (it.taxCode() != null) {
            var code = s.list(
                    "SELECT id FROM tax_codes WHERE tenant_id=? AND code=? AND active", a.tenant(), it.taxCode());
            if (!code.isEmpty())
                taxes.updateItemTax(a, itemId, new TaxCommands.ItemTax(str(code.getFirst(), "id"), null), key + "-tax");
        }
        if (it.serialFormat() != null)
            serials.settings(
                    a,
                    itemId,
                    new SerialCommands.Settings(true, it.serialFormat(), it.warrantyMonths(), it.warrantyType()),
                    key + "-serial");
        if (it.hasSaleControls()) {
            boolean prescription = Boolean.TRUE.equals(it.prescription());
            boolean noDiscount = Boolean.TRUE.equals(it.noDiscount());
            s.db().update("""
                            INSERT INTO item_sale_controls(tenant_id,item_id,prescription_required,no_discount,updated_by)
                            VALUES(?,?,?,?,?)""", a.tenant(), itemId, prescription, noDiscount, a.id());
            s.audit(
                    a,
                    "ITEM_SALE_CONTROLS_SET",
                    it.code(),
                    (prescription ? "Prescription item" : "No prescription")
                            + (noDiscount ? " · no cashier discount (a manager's override)" : " · discounts allowed"),
                    "ITEM",
                    itemId);
        }
    }

    /** The item's price at every till from today, and a quick key in its till group when it has none yet. */
    String price(Actor a, String itemId, PackageDefinition.Item it, String key) {
        String id = str(
                pos.createPrice(
                        a,
                        new PosCommands.PriceEntry(
                                "ITEM",
                                itemId,
                                null,
                                null,
                                null,
                                null,
                                it.salePrice(),
                                false,
                                null,
                                null,
                                null,
                                null,
                                Store.today().toString(),
                                null),
                        key),
                "id");
        if (it.till() != null
                && s.list("SELECT 1 FROM pos_quick_keys WHERE tenant_id=? AND item_id=? LIMIT 1", a.tenant(), itemId)
                        .isEmpty()) {
            int position = ((Number) s.one(
                                    "SELECT COALESCE(MAX(position),0)+1 AS p FROM pos_quick_keys WHERE tenant_id=? AND register_id IS NULL AND category=?",
                                    a.tenant(),
                                    it.till())
                            .get("p"))
                    .intValue();
            if (position <= 99)
                pos.createQuickKey(
                        a,
                        new PosCommands.QuickKey(
                                null,
                                it.till(),
                                position,
                                it.name().length() <= 40
                                        ? it.name()
                                        : it.name().substring(0, 40).strip(),
                                itemId,
                                null,
                                null),
                        key + "-key");
        }
        return id;
    }

    /** The workspace's first till on the shop's warehouse, with the pack's receipt texts and discount limit. */
    String till(Actor a, PackageDefinition.Receipt receipt, String key) {
        String warehouse = planner.shopWarehouse(a.tenant());
        return str(
                pos.createRegister(
                        a,
                        new PosCommands.Register(
                                PackagePlanner.TILL_CODE,
                                "Main till",
                                warehouse,
                                "M",
                                "80",
                                receipt.header(),
                                receipt.footer(),
                                true,
                                receipt.maxDiscountPct(),
                                true,
                                null,
                                null,
                                true),
                        key),
                "id");
    }

    void expiryAlert(Actor a, String categoryId, int days, String key) {
        waste.addCategoryAlerts(a, Map.of(categoryId, days), key);
    }

    /** The shop profile, once per workspace (the planner skips the section when a profile exists). */
    void profile(Actor a, PackageDefinition d, String applicationId) {
        var shop = d.shop();
        var receipt = shop.receipt();
        s.db().update(
                        """
                        INSERT INTO shop_profiles(tenant_id,shop_type,package_code,package_version,package_name,application_id,
                          features,overview_cards,receipt_header,receipt_footer,roles,created_by,updated_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?)""",
                        a.tenant(),
                        shop.type(),
                        d.code(),
                        d.version(),
                        d.name(),
                        applicationId,
                        shop.features().toArray(String[]::new),
                        shop.overviewCards().toArray(String[]::new),
                        receipt == null || receipt.header() == null ? "" : receipt.header(),
                        receipt == null || receipt.footer() == null ? "" : receipt.footer(),
                        s.encode(shop.roles()),
                        a.id(),
                        a.id());
        s.audit(
                a,
                "SHOP_PROFILE_SET",
                d.name(),
                "Shop type " + shop.type() + " · pages "
                        + (shop.features().isEmpty() ? "none" : String.join(", ", shop.features())) + " · overview "
                        + String.join(", ", shop.overviewCards()),
                "SHOP_PROFILE",
                a.tenant());
    }
}
