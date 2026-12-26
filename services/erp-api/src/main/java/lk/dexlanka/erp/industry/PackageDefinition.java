package lk.dexlanka.erp.industry;

import java.math.BigDecimal;
import java.util.List;

/**
 * V83: one version of an industry starter package, as shipped in {@code industry-packages/<code>/<version>.json}. The
 * JSON is read with unknown fields rejected and then checked by {@link PackageFormat}; every list may be omitted
 * (empty). Template codes carry the package's {@code codePrefix} (for example {@code PKG-PL-}), so they never clash
 * with a customer's own codes. Everything is generic, fictional starter content for the customer to review.
 */
record PackageDefinition(
        int formatVersion,
        String code,
        String name,
        String version,
        String description,
        String disclaimer,
        String codePrefix,
        List<Unit> units,
        List<Category> categories,
        List<Item> items,
        List<WorkCenterType> workCenterTypes,
        List<Bom> boms,
        List<Routing> routings,
        List<QualityPlan> qualityPlans,
        List<MaintenancePlan> maintenancePlans,
        List<ReasonCode> reasonCodes,
        List<DowntimeReason> downtimeReasons,
        List<Account> accounts,
        List<ApprovalPolicy> approvalPolicies,
        Shop shop) {

    PackageDefinition {
        units = list(units);
        categories = list(categories);
        items = list(items);
        workCenterTypes = list(workCenterTypes);
        boms = list(boms);
        routings = list(routings);
        qualityPlans = list(qualityPlans);
        maintenancePlans = list(maintenancePlans);
        reasonCodes = list(reasonCodes);
        downtimeReasons = list(downtimeReasons);
        accounts = list(accounts);
        approvalPolicies = list(approvalPolicies);
    }

    private static <T> List<T> list(List<T> value) {
        return value == null ? List.of() : List.copyOf(value);
    }

    /** A unit of measure the template items need (standard units such as kg or pcs need no entry). */
    record Unit(String code, String name, String kind, Integer decimals, BigDecimal ratio) {}

    /** V133: whether this is a shop start pack (format version 2 with a {@code shop} block). */
    boolean isShop() {
        return shop != null;
    }

    /** An item category, matched by name; {@code parent} names an earlier category of the package. */
    record Category(String name, String parent, String description) {}

    /**
     * A template item; {@code unit} is a package unit or a standard unit, {@code category} a package category. V133 shop
     * packs (format version 2) add the till and retail fields, all optional: {@code salePrice} (tax-inclusive LKR price
     * at every till, the PRICES section) with {@code till} (the quick-key group), {@code sample} (a sample product the
     * owner removes in one click), {@code taxCode} (a sales tax code such as {@code VAT-EXEMPT}, set when the code
     * exists), the reorder levels (the REORDER_RULES section), storage and brand, serial tracking ({@code serialFormat}
     * ANY or IMEI) with the warranty on the receipt, and the sale controls {@code prescription} and {@code noDiscount}.
     */
    record Item(
            String code,
            String name,
            String type,
            String unit,
            String category,
            BigDecimal standardCost,
            String description,
            BigDecimal salePrice,
            String till,
            Boolean sample,
            String taxCode,
            BigDecimal reorderLevel,
            BigDecimal reorderQuantity,
            BigDecimal reorderPoint,
            String storage,
            String brand,
            String serialFormat,
            Integer warrantyMonths,
            String warrantyType,
            Boolean prescription,
            Boolean noDiscount) {

        boolean isSample() {
            return Boolean.TRUE.equals(sample);
        }

        boolean hasReorderRule() {
            return reorderLevel != null || reorderQuantity != null || reorderPoint != null;
        }

        boolean hasSaleControls() {
            return Boolean.TRUE.equals(prescription) || Boolean.TRUE.equals(noDiscount);
        }
    }

    /**
     * A kind of work center the routings and maintenance plans need. {@code kind} is the work-center kind text (an
     * existing work center of the same kind is suggested when mapping); {@code code} is used when a new one is created.
     */
    record WorkCenterType(String type, String kind, String name, String code, BigDecimal hourlyRate) {}

    record BomLine(String item, BigDecimal quantity) {}

    /** A BOM template; it always arrives as a DRAFT revision for the customer to review and approve. */
    record Bom(
            String product, String revision, BigDecimal outputQuantity, BigDecimal yieldFactor, List<BomLine> lines) {}

    record Operation(
            Integer seq,
            String name,
            String workCenterType,
            BigDecimal setupMinutes,
            BigDecimal runMinutesPerUnit,
            BigDecimal crewSize,
            Boolean inspectionPoint,
            String instructions) {}

    /** A routing template; it always arrives as a DRAFT revision. */
    record Routing(String product, String revision, String notes, List<Operation> operations) {}

    record Characteristic(
            String name,
            String kind,
            String unit,
            BigDecimal nominal,
            BigDecimal lowerLimit,
            BigDecimal upperLimit,
            Integer sampleSize,
            Boolean critical,
            String defectCode,
            String method) {}

    /** An inspection plan template for one package item or one package category (exactly one). */
    record QualityPlan(
            String code,
            String name,
            String item,
            String category,
            String inspectionType,
            String notes,
            List<Characteristic> characteristics) {}

    /** A preventive maintenance plan template for the work center mapped to {@code workCenterType}. */
    record MaintenancePlan(
            String code,
            String workCenterType,
            String title,
            String description,
            List<String> checklist,
            Integer intervalDays,
            BigDecimal intervalHours,
            BigDecimal estimatedHours,
            String priority,
            Integer firstDueInDays) {}

    /** A scrap / defect reason code (a quality defect code). */
    record ReasonCode(String code, String name, String description) {}

    /**
     * A suggested downtime reason. Downtime reasons are the eight built-in categories (V11), so a template reason only
     * documents which category to record it under; nothing is created for it.
     */
    record DowntimeReason(String code, String name, String category) {}

    /** A new account under an existing class (header account) of the chart; system accounts are never touched. */
    record Account(String code, String name, String type, String parent, String description) {}

    /**
     * V133: the shop part of a start pack. {@code type} is the shop type shown on the "Choose your shop type" step;
     * {@code features} the shop pages switched on ({@link lk.dexlanka.erp.platform.ShopFeatures}; the others are hidden
     * from navigation); {@code modules} the plan modules the operator should give such a shop when provisioning it;
     * {@code overviewCards} the Business overview cards; {@code receipt} the till receipt texts and discount limit of
     * the first till; {@code roles} the team roles (each a built-in role with the shop's own name); {@code
     * taxRegimeVersion} the Sri Lanka regime version the opt-in TAXES section applies; {@code expiryAlerts} the expiry
     * alert window of package categories.
     */
    record Shop(
            String type,
            String tagline,
            List<String> features,
            List<String> modules,
            List<String> overviewCards,
            Receipt receipt,
            List<Role> roles,
            String taxRegimeVersion,
            List<ExpiryAlert> expiryAlerts) {
        Shop {
            features = list(features);
            modules = list(modules);
            overviewCards = list(overviewCards);
            roles = list(roles);
            expiryAlerts = list(expiryAlerts);
        }
    }

    /** The receipt header and footer of a shop pack and the till's discount limit (percent, cashier without a PIN). */
    record Receipt(String header, String footer, BigDecimal maxDiscountPct) {}

    /** A team role of a shop: the shop's name for it ({@code label}) and the built-in role it is ({@code role}). */
    record Role(String key, String label, String role, String description) {}

    /** The expiry alert window (days before the expiry date) of a package category. */
    record ExpiryAlert(String category, Integer days) {}

    /** A default approval policy, applied only where the workspace still uses the built-in default. */
    record ApprovalPolicy(
            String documentType, Boolean approvalRequired, BigDecimal amountThreshold, List<String> approverRoles) {}
}
