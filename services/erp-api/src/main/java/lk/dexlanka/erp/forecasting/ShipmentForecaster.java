package lk.dexlanka.erp.forecasting;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Fixed-origin comparison of two constant weekly shipment baselines. */
final class ShipmentForecaster {
    private static final int MIN_OBSERVED_WEEKS = 12;
    private static final int MIN_POSITIVE_WEEKS = 4;
    private static final int HOLDOUT_WEEKS = 4;
    private static final int MEAN_WEEKS = 4;

    private ShipmentForecaster() {}

    enum Status {
        AVAILABLE,
        NO_HISTORY,
        TOO_FEW_WEEKS,
        SPARSE_HISTORY
    }

    enum Method {
        LAST_WEEK,
        TRAILING_4_WEEK_MEAN
    }

    record Week(LocalDate weekStart, BigDecimal quantity, Long shipmentRows) {}

    record Prediction(LocalDate weekStart, BigDecimal quantity) {}

    record Candidate(Method method, BigDecimal weeklyEstimate, BigDecimal mae, BigDecimal wapePercent) {}

    record Evaluation(
            LocalDate trainingStart,
            LocalDate validationStart,
            LocalDate validationEndExclusive,
            int trainingWeeks,
            int validationWeeks,
            List<Candidate> candidates) {}

    record Model(Status status, Evaluation evaluation, Method method, List<Prediction> forecast) {}

    static Model fit(List<Week> observed, LocalDate cutoff, int horizonWeeks) {
        if (observed.isEmpty()) return unavailable(Status.NO_HISTORY);
        if (observed.size() < MIN_OBSERVED_WEEKS) return unavailable(Status.TOO_FEW_WEEKS);
        if (observed.stream().filter(week -> week.quantity().signum() > 0).count() < MIN_POSITIVE_WEEKS)
            return unavailable(Status.SPARSE_HISTORY);

        int split = observed.size() - HOLDOUT_WEEKS;
        List<Week> training = observed.subList(0, split);
        List<Week> validation = observed.subList(split, observed.size());
        Candidate last = evaluate(Method.LAST_WEEK, training, validation);
        Candidate mean = evaluate(Method.TRAILING_4_WEEK_MEAN, training, validation);
        Method chosen = last.mae().compareTo(mean.mae()) <= 0 ? last.method() : mean.method();
        Evaluation evaluation = new Evaluation(
                training.getFirst().weekStart(),
                validation.getFirst().weekStart(),
                cutoff,
                training.size(),
                validation.size(),
                List.of(last, mean));
        BigDecimal estimate = estimate(chosen, observed);
        var predictions = new ArrayList<Prediction>(horizonWeeks);
        for (int i = 0; i < horizonWeeks; i++) {
            predictions.add(new Prediction(cutoff.plusWeeks(i), estimate));
        }
        return new Model(Status.AVAILABLE, evaluation, chosen, List.copyOf(predictions));
    }

    private static Model unavailable(Status status) {
        return new Model(status, null, null, List.of());
    }

    private static Candidate evaluate(Method method, List<Week> training, List<Week> validation) {
        BigDecimal estimate = estimate(method, training);
        var absoluteError = BigDecimal.ZERO;
        var totalActual = BigDecimal.ZERO;
        for (Week week : validation) {
            totalActual = totalActual.add(week.quantity());
            absoluteError = absoluteError.add(week.quantity().subtract(estimate).abs());
        }
        BigDecimal mae = absoluteError.divide(BigDecimal.valueOf(validation.size()));
        BigDecimal wape = totalActual.signum() == 0
                ? null
                : absoluteError.movePointRight(2).divide(totalActual, 4, RoundingMode.HALF_UP);
        return new Candidate(method, estimate, mae, wape);
    }

    private static BigDecimal estimate(Method method, List<Week> history) {
        if (method == Method.LAST_WEEK) return history.getLast().quantity();
        var recent = history.subList(history.size() - MEAN_WEEKS, history.size());
        return recent.stream()
                .map(Week::quantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(MEAN_WEEKS));
    }
}
