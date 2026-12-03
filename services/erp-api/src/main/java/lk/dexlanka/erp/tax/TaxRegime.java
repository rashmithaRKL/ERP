package lk.dexlanka.erp.tax;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * A country tax adapter with effective versions. Each adapter publishes one or more {@link Version}s, oldest first: a
 * version is the whole rule set in force from its effective date (the tax codes with their components and rate
 * history, the statutory levies and the withholding rules). An administrator previews and applies a version through
 * {@link RegimeEngine}; applying only creates missing codes and appends rate versions, so recorded tax and the rate
 * history it used never change. The first version is the original V25 template ({@link #codes()}), which the V25
 * template endpoint still applies.
 *
 * <p>Adapters are <b>a starting point to be verified by a qualified accountant</b>; no certification is claimed. Each
 * implementation is a Spring bean, so a new country is one new class: {@link RegimeRules#validate} checks at start-up
 * that its versions only ever add codes and append rates.
 */
public interface TaxRegime {
    String DISCLAIMER = "A starting point to be verified by a qualified accountant; no certification is claimed.";

    /** Short regime code stored on the tenant settings and on template codes, e.g. {@code LK}. */
    String code();

    /** Country name shown in the UI. */
    String country();

    /** Template title shown in the UI, e.g. "Sri Lanka VAT". */
    String name();

    /** {@code PER_LINE} or {@code PER_DOCUMENT}. */
    String rounding();

    /** Whether document prices are entered including tax by default. */
    boolean pricesIncludeTax();

    /** Short notes on what the adapter covers and what it deliberately leaves out. */
    List<String> notes();

    /** The published versions, oldest first (at least one). */
    List<Version> versions();

    /** The codes of the first version: the original template (V25). */
    default List<TemplateCode> codes() {
        return versions().getFirst().codes();
    }

    /**
     * One version: an id unique within the regime (e.g. {@code 2025.1}), the date its rules take effect, a title, what
     * changed against the previous version, the sources to verify, and every code in force (codes of earlier versions
     * included, with their full rate history).
     */
    record Version(
            String id,
            LocalDate effectiveFrom,
            String title,
            List<String> changes,
            List<String> sources,
            List<TemplateCode> codes) {}

    /**
     * One default code. {@code kind} is {@code STANDARD}, {@code ZERO_RATED} or {@code EXEMPT}; {@code appliesTo} is
     * {@code SALES}, {@code PURCHASES} or {@code BOTH}. The flags mark the code the template proposes as the tenant's
     * default sales, default purchase and exemption code. {@code category} is {@code VAT} (resolved on document lines)
     * or {@code WHT} (withheld on supplier payments; {@code withholdingBase} {@code NET} or {@code GROSS} of the invoice
     * tax).
     */
    record TemplateCode(
            String code,
            String name,
            String appliesTo,
            String kind,
            List<TemplateComponent> components,
            boolean salesDefault,
            boolean purchaseDefault,
            boolean exemptionCode,
            String category,
            String withholdingBase) {
        /** A VAT code (the V25 shape). */
        public TemplateCode(
                String code,
                String name,
                String appliesTo,
                String kind,
                List<TemplateComponent> components,
                boolean salesDefault,
                boolean purchaseDefault,
                boolean exemptionCode) {
            this(code, name, appliesTo, kind, components, salesDefault, purchaseDefault, exemptionCode, "VAT", null);
        }

        /** A withholding code: one component named WHT with its rate history, on purchases. */
        public static TemplateCode withholding(String code, String name, String base, List<TemplateRate> rates) {
            return new TemplateCode(
                    code,
                    name,
                    "PURCHASES",
                    "STANDARD",
                    List.of(new TemplateComponent("WHT", false, rates)),
                    false,
                    false,
                    false,
                    "WHT",
                    base);
        }
    }

    /**
     * A component and its rate history (each rate applies from its date until the next one). A component with a
     * {@code levyCode} is a statutory levy reported under that code; a later compound component is computed on the base
     * plus the levy.
     */
    record TemplateComponent(String name, boolean compound, List<TemplateRate> rates, String levyCode) {
        public TemplateComponent(String name, boolean compound, List<TemplateRate> rates) {
            this(name, compound, rates, null);
        }
    }

    record TemplateRate(LocalDate effectiveFrom, BigDecimal rate, String note) {
        /** A rate from {@code yyyy-MM-dd} at a percentage such as {@code "18"}. */
        public static TemplateRate of(String from, String rate, String note) {
            return new TemplateRate(LocalDate.parse(from), new BigDecimal(rate).setScale(4), note);
        }
    }
}
