package lk.dexlanka.erp.tax;

import static lk.dexlanka.erp.tax.TaxRegime.TemplateRate.of;

import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Sri Lanka, the reference adapter. Rounding per document, prices exclusive of tax. <b>A starting point to be verified
 * by a qualified accountant; no certification is claimed.</b> Verify the selected treatment and its applicability against the Inland Revenue Department references below.
 *
 * <ul>
 *   <li>{@code 2024.1}: the original V25 template: VAT standard rate history to 18 %, zero-rated and exempt codes.
 *   <li>{@code 2025.1}: adds the Social Security Contribution Levy as its own levy code ({@code VAT-SSCL}: SSCL, then
 *       VAT computed on the value plus the levy) and withholding tax on service fees ({@code WHT-SVC}).
 * </ul>
 */
@Component
class SriLankaTaxRegime implements TaxRegime {
    static final String CODE = "LK";

    private static final TemplateCode VAT_STD = new TemplateCode(
            "VAT-STD",
            "VAT standard rate",
            "BOTH",
            "STANDARD",
            List.of(new TemplateComponent(
                    "VAT",
                    false,
                    List.of(
                            // to verify: Value Added Tax Act No. 14 of 2002 and its amendments
                            of("2016-11-01", "15", "VAT standard rate 15 %"),
                            of("2019-12-01", "8", "VAT standard rate 8 %"),
                            of("2022-06-01", "12", "VAT standard rate 12 %"),
                            of("2022-09-01", "15", "VAT standard rate 15 %"),
                            of("2024-01-01", "18", "VAT standard rate 18 %")))),
            true,
            true,
            false);
    private static final TemplateCode VAT_ZERO =
            new TemplateCode("VAT-ZERO", "VAT zero-rated", "BOTH", "ZERO_RATED", List.of(), false, false, false);
    private static final TemplateCode VAT_EXEMPT =
            new TemplateCode("VAT-EXEMPT", "VAT exempt", "BOTH", "EXEMPT", List.of(), false, false, true);

    /** Optional manufacturing example: 2.5% of 85% of turnover. Verify separately whether VAT compounds. */
    private static final TemplateCode VAT_SSCL = new TemplateCode(
            "VAT-SSCL",
            "VAT with SSCL (manufacturing review example)",
            "SALES",
            "STANDARD",
            List.of(
                    new TemplateComponent(
                            "SSCL",
                            false,
                            // To verify: IRD SSCL overview, manufacturing liable turnover is 85% at 2.5%.
                            List.of(of("2025-04-01", "2.125", "SSCL 2.5 % on 85 % of manufacturing turnover")),
                            "SSCL"),
                    new TemplateComponent(
                            "VAT", true, List.of(of("2025-04-01", "18", "VAT 18 % with compound base for review")))),
            false,
            false,
            false);

    /** Review template for eligible service fees paid to resident individuals, using amounts without VAT. */
    private static final TemplateCode WHT_SVC = TemplateCode.withholding(
            "WHT-SVC",
            "WHT on service fees",
            "NET",
            // To verify: IRD 2025/2026 tax chart; the date is the adapter version's start.
            List.of(of("2025-04-01", "5", "Eligible resident individual service fees 5 %")));

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String country() {
        return "Sri Lanka";
    }

    @Override
    public String name() {
        return "Sri Lanka VAT";
    }

    @Override
    public String rounding() {
        return "PER_DOCUMENT";
    }

    @Override
    public boolean pricesIncludeTax() {
        return false;
    }

    @Override
    public List<String> notes() {
        return List.of(
                "VAT standard rate history: 15 % from 1 Nov 2016, 8 % from 1 Dec 2019, 12 % from 1 Jun 2022,"
                        + " 15 % from 1 Sep 2022 and 18 % from 1 Jan 2024.",
                "VAT-ZERO is for zero-rated supplies such as exports (the base is reported as zero-rated);"
                        + " VAT-EXEMPT for exempt supplies (the base is reported separately).",
                "Version 2025.1 adds the Social Security Contribution Levy (SSCL) as its own levy code and"
                        + " withholding tax on service fees. Suspended VAT and other special schemes are not included.",
                DISCLAIMER);
    }

    @Override
    public List<Version> versions() {
        return List.of(
                new Version(
                        "2024.1",
                        LocalDate.parse("2024-01-01"),
                        "VAT standard rate 18 % (original template)",
                        List.of("VAT standard rate history to 18 % from 1 Jan 2024.", "Zero-rated and exempt codes."),
                        List.of("Value Added Tax Act No. 14 of 2002 and its amendments (to verify)."),
                        List.of(VAT_STD, VAT_ZERO, VAT_EXEMPT)),
                new Version(
                        "2025.1",
                        LocalDate.parse("2025-04-01"),
                        "SSCL levy code and withholding tax on service fees",
                        List.of(
                                "VAT-SSCL is an opt-in manufacturing review code. It models 2.5 % on 85 % of"
                                        + " turnover and illustrates compound VAT. Confirm the taxable share,"
                                        + " exemptions, registration and VAT base before assigning it.",
                                "WHT-SVC models 5 % on eligible service fees paid to resident individuals, using"
                                        + " amounts without VAT. Finance must review the supplier, eligible services"
                                        + " and the LKR 100,000 calendar-month threshold before enabling it.",
                                "1 April 2025 is the start of this adapter version."),
                        List.of(
                                "IRD Social Security Contribution Levy overview (to verify):"
                                        + " https://www.ird.gov.lk/en/Type%20of%20Taxes/SitePages/Social%20Security%20Contribution%20Levy%20%28SSCL%29.aspx",
                                "IRD tax chart for 2025/2026 (to verify):"
                                        + " https://www.ird.gov.lk/en/publications/SitePages/tax_chart_2526.aspx?menuid=1404"),
                        List.of(VAT_STD, VAT_ZERO, VAT_EXEMPT, VAT_SSCL, WHT_SVC)));
    }
}
