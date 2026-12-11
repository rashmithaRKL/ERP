package lk.dexlanka.erp.tax;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.YearMonth;
import org.junit.jupiter.api.Test;

/** V71 IRD rules: period codes, due dates from the IRD Tax Calendar 2026, thresholds and file names. */
class IrdRulesTest {
    @Test
    void readsAndWritesIrdPeriodCodes() {
        var sep = IrdRules.parse("2633");
        assertThat(sep.from()).isEqualTo(LocalDate.of(2026, 9, 1));
        assertThat(sep.to()).isEqualTo(LocalDate.of(2026, 9, 30));
        assertThat(sep.quarter()).isFalse();
        var q3 = IrdRules.parse("2630");
        assertThat(q3.from()).isEqualTo(LocalDate.of(2026, 7, 1));
        assertThat(q3.to()).isEqualTo(LocalDate.of(2026, 9, 30));
        assertThat(q3.label()).isEqualTo("Q3 2026 (1 Jul 2026 – 30 Sep 2026)");
        assertThat(IrdRules.month(YearMonth.of(2026, 1)).code()).isEqualTo("2611");
        assertThat(IrdRules.month(YearMonth.of(2026, 12)).code()).isEqualTo("2643");
        assertThat(IrdRules.parse("2650")).isNull();
        assertThat(IrdRules.parse("263")).isNull();
        assertThat(IrdRules.exact(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 6, 30))
                        .code())
                .isEqualTo("2620");
        assertThat(IrdRules.exact(LocalDate.of(2026, 4, 2), LocalDate.of(2026, 6, 30)))
                .isNull();
    }

    @Test
    void followsTheIrdTaxCalendar2026() {
        // Tax Calendar 2026: VAT return monthly (March 2026) 30 April; quarterly (Q3) 31 October; VAT and SSCL payment
        // on the 20th; AIT/WHT on the 15th; SSCL return for Q3 on 20 October.
        assertThat(IrdRules.vatReturnDue(IrdRules.parse("2613"))).isEqualTo(LocalDate.of(2026, 4, 30));
        assertThat(IrdRules.vatReturnDue(IrdRules.parse("2630"))).isEqualTo(LocalDate.of(2026, 10, 31));
        assertThat(IrdRules.vatPaymentDue(YearMonth.of(2026, 9))).isEqualTo(LocalDate.of(2026, 10, 20));
        assertThat(IrdRules.whtPaymentDue(YearMonth.of(2026, 9))).isEqualTo(LocalDate.of(2026, 10, 15));
        assertThat(IrdRules.ssclReturnDue(IrdRules.parse("2630"))).isEqualTo(LocalDate.of(2026, 10, 20));
        assertThat(IrdRules.vatReturnDue(IrdRules.parse("2643"))).isEqualTo(LocalDate.of(2027, 1, 31));
    }

    @Test
    void appliesTheSsclThresholdChangeOfJuly2026() {
        assertThat(IrdRules.ssclQuarterThreshold(LocalDate.of(2026, 4, 1))).isEqualByComparingTo("15000000");
        assertThat(IrdRules.ssclQuarterThreshold(LocalDate.of(2026, 7, 1))).isEqualByComparingTo("9000000");
        assertThat(IrdRules.ssclYearThreshold(LocalDate.of(2026, 7, 1))).isEqualByComparingTo("36000000");
        assertThat(IrdRules.SSCL_LIABLE_PERCENT.get("MANUFACTURE")).isEqualByComparingTo("85");
    }

    @Test
    void namesFilesAndChecksFormatsAsTheIrdGuideDoes() {
        assertThat(IrdRules.fileName("103356111", "01", IrdRules.parse("2130"), LocalDate.of(2021, 10, 24)))
                .isEqualTo("103356111_VAT_SCHEDULE01_2130_20211024_ORIGINAL_V1.csv");
        assertThat(IrdRules.date(LocalDate.of(2026, 9, 5))).isEqualTo("09/05/2026");
        assertThat(IrdRules.validTin("103356111")).isTrue();
        assertThat(IrdRules.validTin("10335611")).isFalse();
        assertThat(IrdRules.validTin("V103356111")).isFalse();
        assertThat(IrdRules.invoiceNumberFits("INV-2026-0001")).isTrue();
        assertThat(IrdRules.invoiceNumberFits("INV 2026 0001")).isFalse();
        assertThat(IrdRules.invoiceNumberFits("X".repeat(41))).isFalse();
        assertThat(IrdFiling.cell("=SUM(A1)")).isEqualTo("'=SUM(A1)");
        assertThat(IrdFiling.cell("Lanka, Ltd")).isEqualTo("\"Lanka, Ltd\"");
    }
}
