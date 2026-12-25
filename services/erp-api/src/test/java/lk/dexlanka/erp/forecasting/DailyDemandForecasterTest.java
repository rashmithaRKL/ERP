package lk.dexlanka.erp.forecasting;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import lk.dexlanka.erp.forecasting.DailyDemandForecaster.Day;
import lk.dexlanka.erp.forecasting.DailyDemandForecaster.Observation;
import lk.dexlanka.erp.forecasting.DailyDemandForecaster.Settings;
import lk.dexlanka.erp.forecasting.DailyDemandForecaster.Status;
import org.junit.jupiter.api.Test;

/** V125 daily bake forecast: the math behind each suggestion, without a database. */
class DailyDemandForecasterTest {
    /** A Tuesday. */
    private static final LocalDate PLAN = LocalDate.of(2026, 12, 29);

    private static final Settings DEFAULTS = new Settings(bd("10"), bd("25"), bd("10"));

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    /** The same weekday back from the plan day, most recent first. */
    private static List<Observation> tuesdays(String... quantities) {
        var out = new ArrayList<Observation>();
        for (int i = 0; i < quantities.length; i++)
            out.add(new Observation(PLAN.minusWeeks(i + 1L), bd(quantities[i]), BigDecimal.ONE, false));
        return out;
    }

    private static Day day(String orders, String onHand, String roundTo) {
        return new Day(PLAN, BigDecimal.ONE, bd(orders), bd(onHand), roundTo == null ? null : bd(roundTo));
    }

    @Test
    void weekdayAverageTrendOutlierOrdersStockAndRounding() {
        // The oldest Tuesday had an office order (120): more than twice the median (39), so it is left out.
        var s = DailyDemandForecaster.suggest(
                tuesdays("44", "40", "38", "36", "34", "120"), day("4", "6", "5"), DEFAULTS);
        assertThat(s.status()).isEqualTo(Status.AVAILABLE);
        assertThat(s.observedDays()).isEqualTo(6);
        assertThat(s.trimmedDays()).isEqualTo(1);
        // (44+40+38+36+34)/5
        assertThat(s.weekdayAverage()).isEqualByComparingTo("38.40");
        // Recency-weighted mean (44·5+40·4+38·3+36·2+34·1)/15 = 40 → +4.2 %.
        assertThat(s.trendPct()).isEqualByComparingTo("4.2");
        assertThat(s.forecast()).isEqualByComparingTo("40.01");
        // 40.01 × 1.10 + 4 orders − 6 on hand = 42.01 → up to the next 5.
        assertThat(s.need()).isEqualByComparingTo("42.01");
        assertThat(s.suggested()).isEqualByComparingTo("45");
        assertThat(s.reason())
                .isEqualTo("Avg Tue 38 (5 days) · 1 unusual day left out · trend +4.2% · buffer 10% · orders 4"
                        + " · on hand 6 → bake 45");
    }

    @Test
    void theTrendIsCappedAndWholeUnitsAreTheDefaultRounding() {
        var s = DailyDemandForecaster.suggest(
                tuesdays("100", "50", "50", "50"),
                day("0", "0", null),
                new Settings(BigDecimal.ZERO, bd("5"), bd("10")));
        // Weighted 70 against an average of 62.5 is +12 %, capped at +5 %.
        assertThat(s.trendPct()).isEqualByComparingTo("5.0");
        assertThat(s.forecast()).isEqualByComparingTo("65.63");
        assertThat(s.suggested()).isEqualByComparingTo("66");

        var falling = DailyDemandForecaster.suggest(
                tuesdays("40", "50", "50", "50"),
                day("0", "0", null),
                new Settings(BigDecimal.ZERO, bd("25"), bd("10")));
        // (40·4+50·3+50·2+50·1)/10 = 46 against 47.5: −3.2 %.
        assertThat(falling.trendPct()).isEqualByComparingTo("-3.2");
    }

    @Test
    void calendarDaysAreNormalisedClosedDaysSkippedAndSellOutsLifted() {
        var history = List.of(
                // A Poya day sold 52 at ×1.3: an ordinary day's 40.
                new Observation(PLAN.minusWeeks(1), bd("52"), bd("1.3"), false),
                // Closed: not a zero-sales day, not a day at all.
                new Observation(PLAN.minusWeeks(2), BigDecimal.ZERO, BigDecimal.ZERO, false),
                // Sold out at 30: demand was higher, 30 × 1.10.
                new Observation(PLAN.minusWeeks(3), bd("30"), BigDecimal.ONE, true));
        var s = DailyDemandForecaster.suggest(history, day("0", "0", null), DEFAULTS);
        assertThat(s.observedDays()).isEqualTo(2);
        // (40 + 33) / 2
        assertThat(s.weekdayAverage()).isEqualByComparingTo("36.50");
    }

    @Test
    void aHeavyWasteDayIsNeverLiftedAsASellOut() {
        // V128: the 30 sold the day half the bake was wasted is what the day sold, not a sell-out to lift.
        var history = List.of(
                new Observation(PLAN.minusWeeks(1), bd("40"), BigDecimal.ONE, false, false),
                new Observation(PLAN.minusWeeks(2), bd("30"), BigDecimal.ONE, true, true),
                new Observation(PLAN.minusWeeks(3), bd("30"), BigDecimal.ONE, true, false));
        var s = DailyDemandForecaster.suggest(history, day("0", "0", null), DEFAULTS);
        assertThat(s.observedDays()).isEqualTo(3);
        // (40 + 30 + 30 × 1.10) / 3
        assertThat(s.weekdayAverage()).isEqualByComparingTo("34.33");
        assertThat(s.reason()).contains("1 heavy-waste day not lifted");

        var none = DailyDemandForecaster.suggest(tuesdays("40", "40"), day("0", "0", null), DEFAULTS);
        assertThat(none.reason()).doesNotContain("heavy-waste");
    }

    @Test
    void thePlanDaysMultiplierScalesTheForecast() {
        var poya = new Day(PLAN, bd("1.3"), BigDecimal.ZERO, BigDecimal.ZERO, bd("10"));
        var s = DailyDemandForecaster.suggest(tuesdays("40", "40", "40", "40"), poya, DEFAULTS);
        assertThat(s.forecast()).isEqualByComparingTo("52.00");
        // 52 × 1.1 = 57.2 → up to 60
        assertThat(s.suggested()).isEqualByComparingTo("60");
        assertThat(s.reason()).contains("day ×1.3").endsWith("→ bake 60");
    }

    @Test
    void withoutHistoryOnlyOrdersAreBakedAndStockCoversThemFirst() {
        var s = DailyDemandForecaster.suggest(List.of(), day("3", "0", null), DEFAULTS);
        assertThat(s.status()).isEqualTo(Status.NO_HISTORY);
        assertThat(s.suggested()).isEqualByComparingTo("3");
        assertThat(s.reason()).isEqualTo("No sales history · orders 3 → bake 3");

        var covered = DailyDemandForecaster.suggest(tuesdays("10", "10"), day("2", "30", "6"), DEFAULTS);
        assertThat(covered.need()).isEqualByComparingTo("0");
        assertThat(covered.suggested()).isEqualByComparingTo("0");
    }

    @Test
    void roundingGoesUpToTheNextMultipleAndZeroStaysZero() {
        assertThat(DailyDemandForecaster.roundUp(BigDecimal.ZERO, bd("6"))).isEqualByComparingTo("0");
        assertThat(DailyDemandForecaster.roundUp(bd("0.01"), bd("6"))).isEqualByComparingTo("6");
        assertThat(DailyDemandForecaster.roundUp(bd("12"), bd("6"))).isEqualByComparingTo("12");
        assertThat(DailyDemandForecaster.roundUp(bd("3.2"), null)).isEqualByComparingTo("4");
        assertThat(DailyDemandForecaster.roundUp(bd("1.2"), bd("0.5"))).isEqualByComparingTo("1.5");
        // A plain number in JSON, never 4E+1.
        assertThat(DailyDemandForecaster.roundUp(bd("36"), bd("10")).toString()).isEqualTo("40");
    }

    @Test
    void outliersNeedFourDaysAndAZeroMedianKeepsEverything() {
        assertThat(DailyDemandForecaster.trim(List.of(bd("10"), bd("100"), bd("10"))))
                .hasSize(3);
        assertThat(DailyDemandForecaster.trim(List.of(bd("0"), bd("0"), bd("0"), bd("9"))))
                .hasSize(4);
        assertThat(DailyDemandForecaster.trim(List.of(bd("10"), bd("11"), bd("12"), bd("2"))))
                .hasSize(3);
    }
}
