package lk.dexlanka.erp.industry;

/**
 * V53: the sections of an industry package, in the order an apply creates them (later sections refer to records of
 * earlier ones). {@code path} is the API route of the domain command that creates the section's records: the section
 * needs the plan module that route belongs to ({@code ModuleCatalog#moduleFor}), so the package follows
 * {@code entitlements/modules.json} without a mapping of its own.
 */
enum Section {
    UNITS("Units of measure", "/api/units", "UNIT"),
    CATEGORIES("Item categories", "/api/item-categories", "ITEM_CATEGORY"),
    ITEMS("Template items", "/api/items", "ITEM"),
    WORK_CENTERS("Work centers", "/api/machines", "WORK_CENTER"),
    REASON_CODES("Scrap and downtime reasons", "/api/quality/defect-codes", "DEFECT_CODE"),
    BOMS("Bills of materials (drafts)", "/api/boms", "BOM"),
    ROUTINGS("Routings (drafts)", "/api/routings", "ROUTING"),
    QUALITY_PLANS("Quality plans", "/api/quality/plans", "INSPECTION_PLAN"),
    MAINTENANCE_PLANS("Maintenance plans", "/api/maintenance/plans", "MAINTENANCE_PLAN"),
    ACCOUNTS("Chart-of-accounts additions", "/api/accounting/accounts", "GL_ACCOUNT"),
    APPROVAL_POLICIES("Approval policy defaults", "/api/admin/approval-policies/PURCHASE_ORDER", "APPROVAL_POLICY");

    static final String NAMES =
            "UNITS|CATEGORIES|ITEMS|WORK_CENTERS|REASON_CODES|BOMS|ROUTINGS|QUALITY_PLANS|MAINTENANCE_PLANS|ACCOUNTS|APPROVAL_POLICIES";

    final String label;
    final String path;
    final String objectKind;

    Section(String label, String path, String objectKind) {
        this.label = label;
        this.path = path;
        this.objectKind = objectKind;
    }
}
