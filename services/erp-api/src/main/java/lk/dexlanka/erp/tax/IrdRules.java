package lk.dexlanka.erp.tax;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Sri Lanka Inland Revenue Department filing rules used by the V71 IRD filing views, taken from the IRD documents
 * listed in {@link #SOURCES} (read 11 December 2026). Every figure built on them is prepared for review by a qualified
 * accountant; nothing here is certified.
 *
 * <ul>
 *   <li>Period codes: {@code YYQM}, two-digit year, quarter 1-4, then the month of the quarter (1-3) for a monthly
 *       return or 0 for a quarterly one (VAT quick guide, "Name format of the VAT schedule file").
 *   <li>Due dates follow the IRD Tax Calendar 2026: VAT payment and SSCL payment on the 20th of the next month, AIT/WHT
 *       on the 15th, the monthly VAT return on the last day of the next month, the quarterly VAT return on the last day
 *       of the month after the quarter, the SSCL return on the 20th of the month after the quarter. A due date on a
 *       non-working day must be met on the working day before it.
 *   <li>Registration thresholds: VAT LKR 15 million a quarter or LKR 60 million in twelve months (unchanged by the VAT
 *       Amendment Act No. 14 of 2026); SSCL LKR 9 million a quarter or LKR 36 million in four quarters from 1 July
 *       2026 (SSCL Amendment Act No. 10 of 2026), LKR 15 million and LKR 60 million before.
 *   <li>SSCL is 2.5% of liable turnover: 85% of turnover for manufacture, 100% for imports and services, 50% for
 *       wholesale and retail, 25% for a registered distributor of a manufacturer.
 * </ul>
 */
public final class IrdRules {
    private IrdRules() {}

    public static final List<String> SOURCES = List.of(
            "IRD VAT return form Asmt_VAT_001_E: https://www.ird.gov.lk/en/Downloads/Other_VAT_Doc/Asmt_VAT_001_E.pdf",
            "IRD quick guide, how to file VAT (schedules 01-07):"
                    + " https://www.ird.gov.lk/en/eServices/Lists/FilingReturns/Attachments/5/Quick_Guide_VAT_2025_V3.pdf",
            "IRD notice SEC/PN/VAT/2026-03 (3 July 2026):"
                    + " https://www.ird.gov.lk/en/Lists/Latest%20News%20%20Notices/Attachments/799/PN_VAT_2026-03_New_E.pdf",
            "IRD notice PN/SSCL/2026-04/1 (16 April 2026):"
                    + " https://www.ird.gov.lk/en/Lists/Latest%20News%20%20Notices/Attachments/780/PN_SSCL_2026-04_1_E.pdf",
            "IRD Tax Calendar 2026: https://www.ird.gov.lk/en/publications/SitePages/Tax%20Calendar.aspx?menuid=1405");

    public static final String DISCLAIMER = "Prepared from the IRD formats for review by a qualified accountant before"
            + " filing; no certification is claimed. Check the IRD portal for the latest templates.";

    /** Purchaser TIN the IRD prescribes for the summary record of VAT-inclusive invoices (Schedule 01). */
    public static final String INCLUSIVE_TIN = "100902885";

    public static final BigDecimal VAT_QUARTER_THRESHOLD = new BigDecimal("15000000");
    public static final BigDecimal VAT_YEAR_THRESHOLD = new BigDecimal("60000000");
    public static final BigDecimal SSCL_RATE = new BigDecimal("2.5");
    static final LocalDate SSCL_2026_THRESHOLD = LocalDate.of(2026, 7, 1);

    public static final Map<String, BigDecimal> SSCL_LIABLE_PERCENT = Map.of(
            "MANUFACTURE", new BigDecimal("85"),
            "IMPORT", new BigDecimal("100"),
            "SERVICE", new BigDecimal("100"),
            "WHOLESALE_RETAIL", new BigDecimal("50"),
            "DISTRIBUTOR", new BigDecimal("25"));

    public static final Map<String, String> SSCL_ACTIVITY_LABELS = labels();

    private static Map<String, String> labels() {
        var m = new java.util.LinkedHashMap<String, String>();
        m.put("MANUFACTURE", "Manufacture of articles (85% of turnover)");
        m.put("IMPORT", "Import of articles (100% of turnover)");
        m.put("SERVICE", "Services (100% of turnover)");
        m.put("WHOLESALE_RETAIL", "Wholesale and retail sale (50% of turnover)");
        m.put("DISTRIBUTOR", "Registered distributor of a manufacturer (25% of turnover)");
        return java.util.Collections.unmodifiableMap(m);
    }

    private static final Pattern CODE = Pattern.compile("^([0-9]{2})([1-4])([0-3])$");
    private static final Pattern TIN = Pattern.compile("^[0-9]{9}$");
    private static final DateTimeFormatter US = DateTimeFormatter.ofPattern("MM/dd/yyyy");
    private static final DateTimeFormatter LONG = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);

    /** A taxable period: one calendar month (monthly return) or one calendar quarter (quarterly return). */
    public record Period(String code, LocalDate from, LocalDate to, boolean quarter) {
        public String label() {
            return quarter
                    ? "Q" + quarterOf(from) + " " + from.getYear() + " (" + from.format(LONG) + " – " + to.format(LONG)
                            + ")"
                    : from.format(MONTH);
        }

        public List<YearMonth> months() {
            var out = new ArrayList<YearMonth>();
            for (var m = YearMonth.from(from); !m.isAfter(YearMonth.from(to)); m = m.plusMonths(1)) out.add(m);
            return out;
        }
    }

    public static Period month(YearMonth m) {
        int q = (m.getMonthValue() - 1) / 3 + 1;
        int inQuarter = (m.getMonthValue() - 1) % 3 + 1;
        return new Period(
                String.format("%02d%d%d", m.getYear() % 100, q, inQuarter), m.atDay(1), m.atEndOfMonth(), false);
    }

    public static Period quarter(int year, int q) {
        var start = YearMonth.of(year, (q - 1) * 3 + 1);
        return new Period(
                String.format("%02d%d0", year % 100, q),
                start.atDay(1),
                start.plusMonths(2).atEndOfMonth(),
                true);
    }

    /** A period from its IRD code ({@code 2633}: September 2026; {@code 2630}: Q3 2026), or null if malformed. */
    public static Period parse(String code) {
        if (code == null) return null;
        var m = CODE.matcher(code.strip());
        if (!m.matches()) return null;
        int year = 2000 + Integer.parseInt(m.group(1));
        int q = Integer.parseInt(m.group(2));
        int inQuarter = Integer.parseInt(m.group(3));
        return inQuarter == 0 ? quarter(year, q) : month(YearMonth.of(year, (q - 1) * 3 + inQuarter));
    }

    /** The period that exactly covers {@code from}–{@code to} (a calendar month or quarter), or null. */
    public static Period exact(LocalDate from, LocalDate to) {
        if (from == null || to == null || from.getDayOfMonth() != 1) return null;
        var m = YearMonth.from(from);
        if (to.equals(m.atEndOfMonth())) return month(m);
        if ((m.getMonthValue() - 1) % 3 == 0 && to.equals(m.plusMonths(2).atEndOfMonth()))
            return quarter(m.getYear(), quarterOf(from));
        return null;
    }

    /** The return period of the given frequency that holds {@code day}. */
    public static Period containing(LocalDate day, boolean quarterly) {
        return quarterly ? quarter(day.getYear(), quarterOf(day)) : month(YearMonth.from(day));
    }

    public static int quarterOf(LocalDate d) {
        return (d.getMonthValue() - 1) / 3 + 1;
    }

    // ------------------------------------------------------------------ due dates (IRD Tax Calendar 2026)

    public static LocalDate vatPaymentDue(YearMonth m) {
        return m.plusMonths(1).atDay(20);
    }

    public static LocalDate vatReturnDue(Period p) {
        return YearMonth.from(p.to()).plusMonths(1).atEndOfMonth();
    }

    public static LocalDate ssclPaymentDue(YearMonth m) {
        return m.plusMonths(1).atDay(20);
    }

    public static LocalDate ssclReturnDue(Period quarter) {
        return YearMonth.from(quarter.to()).plusMonths(1).atDay(20);
    }

    public static LocalDate whtPaymentDue(YearMonth m) {
        return m.plusMonths(1).atDay(15);
    }

    // ------------------------------------------------------------------ thresholds

    public static BigDecimal ssclQuarterThreshold(LocalDate quarterStart) {
        return quarterStart.isBefore(SSCL_2026_THRESHOLD) ? new BigDecimal("15000000") : new BigDecimal("9000000");
    }

    public static BigDecimal ssclYearThreshold(LocalDate quarterStart) {
        return quarterStart.isBefore(SSCL_2026_THRESHOLD) ? new BigDecimal("60000000") : new BigDecimal("36000000");
    }

    // ------------------------------------------------------------------ formats

    public static boolean validTin(String tin) {
        return tin != null && TIN.matcher(tin.strip()).matches();
    }

    /** IRD schedule dates are MM/DD/YYYY. */
    public static String date(LocalDate d) {
        return d == null ? "" : d.format(US);
    }

    public static String longDate(LocalDate d) {
        return d.format(LONG);
    }

    /**
     * The IRD file name for a schedule upload:
     * {@code <TIN>_VAT_SCHEDULE<nn>_<period code>_<YYYYMMDD submission date>_ORIGINAL_V1.csv}.
     */
    public static String fileName(String tin, String schedule, Period p, LocalDate submitted) {
        return tin + "_VAT_SCHEDULE" + schedule + "_" + p.code() + "_"
                + submitted.toString().replace("-", "") + "_ORIGINAL_V1.csv";
    }

    /**
     * Whether an invoice number meets the revised tax invoice format as summarised for Gazette 2481/22 (no spaces, at
     * most 40 characters). The gazette text itself was not available, so a failure is a review prompt, not an error.
     */
    public static boolean invoiceNumberFits(String number) {
        return number != null && !number.isBlank() && number.length() <= 40 && !number.contains(" ");
    }
}
