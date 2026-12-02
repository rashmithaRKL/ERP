package lk.dexlanka.erp.forecasting;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;
import lk.dexlanka.erp.forecasting.ShipmentForecaster.Method;
import lk.dexlanka.erp.forecasting.ShipmentForecaster.Status;
import lk.dexlanka.erp.forecasting.ShipmentForecaster.Week;
import org.junit.jupiter.api.Test;

class ShipmentForecasterTest {
    private static final LocalDate CUTOFF = LocalDate.of(2025, 10, 6);

    @Test
    void keepsBothCandidatesFixedAcrossHoldoutAndRefitsOnlyTheSelectedMethod() {
        var model = ShipmentForecaster.fit(weeks(4, 4, 4, 4, 8, 12, 4, 16, 9, 10, 12, 13), CUTOFF, 3);
        var evaluation = model.evaluation();

        assertThat(model.status()).isEqualTo(Status.AVAILABLE);
        assertThat(evaluation.trainingStart()).isEqualTo(CUTOFF.minusWeeks(12));
        assertThat(evaluation.validationStart()).isEqualTo(CUTOFF.minusWeeks(4));
        assertThat(evaluation.validationEndExclusive()).isEqualTo(CUTOFF);
        assertThat(evaluation.trainingWeeks()).isEqualTo(8);
        assertThat(evaluation.validationWeeks()).isEqualTo(4);
        assertThat(evaluation.candidates().getFirst().weeklyEstimate()).isEqualByComparingTo("16");
        assertThat(evaluation.candidates().getFirst().mae()).isEqualByComparingTo("5");
        assertThat(evaluation.candidates().getFirst().wapePercent()).isEqualByComparingTo("45.4545");
        assertThat(evaluation.candidates().getLast().weeklyEstimate()).isEqualByComparingTo("10");
        assertThat(evaluation.candidates().getLast().mae()).isEqualByComparingTo("1.5");
        assertThat(model.method()).isEqualTo(Method.TRAILING_4_WEEK_MEAN);
        assertThat(model.forecast())
                .hasSize(3)
                .allSatisfy(prediction -> assertThat(prediction.quantity()).isEqualByComparingTo("11"));
        assertThat(model.forecast().getFirst().weekStart()).isEqualTo(CUTOFF);
        assertThat(model.forecast().getLast().weekStart()).isEqualTo(CUTOFF.plusWeeks(2));

        var highHoldout = ShipmentForecaster.fit(weeks(4, 4, 4, 4, 8, 12, 4, 16, 100, 100, 100, 100), CUTOFF, 1);
        assertThat(highHoldout.evaluation().candidates().getFirst().weeklyEstimate())
                .isEqualByComparingTo("16");
        assertThat(highHoldout.evaluation().candidates().getLast().weeklyEstimate())
                .isEqualByComparingTo("10");
        assertThat(highHoldout.method()).isEqualTo(Method.LAST_WEEK);
    }

    @Test
    void leavesPercentageUndefinedForZeroHoldoutAndUsesStableTieBreak() {
        var model = ShipmentForecaster.fit(weeks(2, 2, 2, 2, 2, 2, 2, 2, 0, 0, 0, 0), CUTOFF, 1);

        assertThat(model.evaluation().candidates()).allSatisfy(candidate -> {
            assertThat(candidate.mae()).isEqualByComparingTo("2");
            assertThat(candidate.wapePercent()).isNull();
        });
        assertThat(model.method()).isEqualTo(Method.LAST_WEEK);
        assertThat(model.forecast().getFirst().quantity()).isEqualByComparingTo("0");
    }

    @Test
    void suppressesForecastWhenShipmentEvidenceIsMissingShortOrSparse() {
        assertThat(ShipmentForecaster.fit(List.of(), CUTOFF, 4).status()).isEqualTo(Status.NO_HISTORY);
        assertThat(ShipmentForecaster.fit(weeks(10, 10, 10), CUTOFF, 4).status())
                .isEqualTo(Status.TOO_FEW_WEEKS);
        var sparse = ShipmentForecaster.fit(weeks(5, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 5), CUTOFF, 4);
        assertThat(sparse.status()).isEqualTo(Status.SPARSE_HISTORY);
        assertThat(sparse.evaluation()).isNull();
        assertThat(sparse.method()).isNull();
        assertThat(sparse.forecast()).isEmpty();
        assertThat(ShipmentForecaster.fit(weeks(new int[12]), CUTOFF, 4).status())
                .isEqualTo(Status.SPARSE_HISTORY);
    }

    private static List<Week> weeks(int... values) {
        return IntStream.range(0, values.length)
                .mapToObj(i -> new Week(
                        CUTOFF.minusWeeks(values.length - i), BigDecimal.valueOf(values[i]), values[i] == 0 ? 0L : 1L))
                .toList();
    }
}
