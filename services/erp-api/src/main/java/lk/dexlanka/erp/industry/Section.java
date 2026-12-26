package lk.dexlanka.erp.industry;

/**
 * V83: the sections of an industry package, in the order an apply creates them (later sections refer to records of
 * earlier ones). {@code path} is the API route of the domain command that creates the section's records: the section
 * needs the plan module that route belongs to ({@code ModuleCatalog#moduleFor}), so the package follows
 * {@code entitlements/modules.json} without a mapping of its own.
 *
 * <p>V133 adds the shop start-pack sections (format version 2): TAXES, PRICES, REORDER_RULES, TILL, EXPIRY_ALERTS and
 * SHOP_PROFILE. An {@code optIn} section is applied only when it is chosen by name: "every section" (none named)
 * leaves it out, because the Sri Lanka VAT codes make the till charge VAT and only a VAT-registered shop may.
 */
enum Section {
    UNITS("Units of measure", "/api/units", "UNIT"),
    CATEGORIES("Item categories", "/api/item-categories", "ITEM_CATEGORY"),
    TAXES("VAT and SSCL tax codes (VAT-registered shops)", "/api/tax/codes", "TAX_REGIME", true),
    ITEMS("Template items", "/api/items", "ITEM"),
    PRICES("Till prices and quick keys", "/api/pos/prices", "POS_PRICE"),
    REORDER_RULES("Reorder rules", "/api/items", "REORDER_RULE"),
    TILL("First till and receipt", "/api/pos/registers", "POS_REGISTER"),
    EXPIRY_ALERTS("Expiry alerts", "/api/waste/settings", "EXPIRY_ALERT"),
    WORK_CENTERS("Work centers", "/api/machines", "WORK_CENTER"),
    REASON_CODES("Scrap and downtime reasons", "/api/quality/defect-codes", "DEFECT_CODE"),
    BOMS("Bills of materials (drafts)", "/api/boms", "BOM"),
    ROUTINGS("Routings (drafts)", "/api/routings", "ROUTING"),
    QUALITY_PLANS("Quality plans", "/api/quality/plans", "INSPECTION_PLAN"),
    MAINTENANCE_PLANS("Maintenance plans", "/api/maintenance/plans", "MAINTENANCE_PLAN"),
    ACCOUNTS("Chart-of-accounts additions", "/api/accounting/accounts", "GL_ACCOUNT"),
    APPROVAL_POLICIES("Approval policy defaults", "/api/admin/approval-policies/PURCHASE_ORDER", "APPROVAL_POLICY"),
    SHOP_PROFILE("Shop pages, overview, receipt and roles", "/api/admin/start-pack", "SHOP_PROFILE");

    static final String NAMES = "UNITS|CATEGORIES|TAXES|ITEMS|PRICES|REORDER_RULES|TILL|EXPIRY_ALERTS|WORK_CENTERS"
            + "|REASON_CODES|BOMS|ROUTINGS|QUALITY_PLANS|MAINTENANCE_PLANS|ACCOUNTS|APPROVAL_POLICIES|SHOP_PROFILE";

    final String label;
    final String path;
    final String objectKind;
    final boolean optIn;

    Section(String label, String path, String objectKind) {
        this(label, path, objectKind, false);
    }

    Section(String label, String path, String objectKind, boolean optIn) {
        this.label = label;
        this.path = path;
        this.objectKind = objectKind;
        this.optIn = optIn;
    }
}
