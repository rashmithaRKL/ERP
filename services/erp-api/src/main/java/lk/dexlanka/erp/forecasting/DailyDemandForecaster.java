package lk.dexlanka.erp.forecasting;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * V125: the daily counterpart of {@link ShipmentForecaster} for the bake plan. Deterministic and explainable, so the
 * planner sees why each quantity was suggested.
 *
 * <ol>
 *   <li>History: the same weekday in the last N weeks (most recent first). A day the owner marked as special is divided
 *       by its multiplier (a Poya day that sold 1.3 × counts as a normal day), a closed day is left out, and a day the
 *       product sold out on is lifted by the sold-out uplift (sales stopped, demand did not). V128: a heavy-waste day
 *       (much of what was made thrown away) is never lifted, whatever its sold-out flag says: demand was below the bake.
 *   <li>Outlier trim: with four or more days, a day below half or above double the median is left out.
 *   <li>Weekday average: the mean of the days kept. Trend: the recency-weighted mean (weights k … 1, most recent
 *       highest) against that average, capped at ± the trend cap.
 *   <li>Forecast = average × (1 + trend) × the plan day's multiplier; plus the safety buffer on the forecast (not on
 *       firm orders); plus the cake orders due that day; minus the stock on hand still sellable that day; rounded up to
 *       the batch rounding.
 * </ol>
 */
public final class DailyDemandForecaster {
    private static final int MIN_DAYS_FOR_TRIM = 4;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal HALF = new BigDecimal("0.5");
    private static final BigDecimal DOUBLE = BigDecimal.valueOf(2);

    private DailyDemandForecaster() {}

    public enum Status {
        AVAILABLE,
        NO_HISTORY
    }

    /**
     * One past day of the same weekday: its sales, the multiplier of that day (1 normal, 0 closed), sold out, and (V128)
     * heavy waste.
     */
    public record Observation(
            LocalDate day, BigDecimal quantity, BigDecimal dayMultiplier, boolean soldOut, boolean heavyWaste) {
        public Observation(LocalDate day, BigDecimal quantity, BigDecimal dayMultiplier, boolean soldOut) {
            this(day, quantity, dayMultiplier, soldOut, false);
        }
    }

    public record Settings(BigDecimal bufferPct, BigDecimal trendCapPct, BigDecimal soldOutUpliftPct) {}

    /**
     * The plan day: its multiplier, the firm orders due, the stock still sellable, the rounding multiple and what the
     * reason says about where the orders are from (blank: nothing).
     */
    public record Day(
            LocalDate date,
            BigDecimal dayMultiplier,
            BigDecimal orders,
            BigDecimal onHand,
            BigDecimal roundTo,
            String ordersNote) {
        public Day(LocalDate date, BigDecimal dayMultiplier, BigDecimal orders, BigDecimal onHand, BigDecimal roundTo) {
            this(date, dayMultiplier, orders, onHand, roundTo, "");
        }
    }

    public record Suggestion(
            Status status,
            int observedDays,
            int trimmedDays,
            BigDecimal weekdayAverage,
            BigDecimal trendPct,
            BigDecimal dayMultiplier,
            BigDecimal forecast,
            BigDecimal bufferPct,
            BigDecimal orders,
            BigDecimal onHand,
            BigDecimal need,
            BigDecimal suggested,
            String reason) {}

    public static Suggestion suggest(List<Observation> history, Day day, Settings settings) {
        var adjusted = new ArrayList<BigDecimal>();
        int heavyWaste = 0;
        for (Observation o : history.stream()
                .sorted(Comparator.comparing(Observation::day).reversed())
                .toList()) {
            if (o.dayMultiplier().signum() <= 0) continue;
            BigDecimal v = o.quantity().divide(o.dayMultiplier(), 6, RoundingMode.HALF_UP);
            if (o.heavyWaste()) heavyWaste++;
            else if (o.soldOut()) v = v.multiply(BigDecimal.ONE.add(pct(settings.soldOutUpliftPct())));
            adjusted.add(v);
        }
        var kept = trim(adjusted);
        int trimmed = adjusted.size() - kept.size();
        BigDecimal average = BigDecimal.ZERO;
        BigDecimal trend = BigDecimal.ZERO;
        if (!kept.isEmpty()) {
            average = mean(kept);
            if (average.signum() > 0) {
                BigDecimal weighted = weightedMean(kept);
                BigDecimal cap = settings.trendCapPct().abs();
                trend = weighted.divide(average, 6, RoundingMode.HALF_UP)
                        .subtract(BigDecimal.ONE)
                        .multiply(HUNDRED)
                        .max(cap.negate())
                        .min(cap)
                        .setScale(1, RoundingMode.HALF_UP);
            }
        }
        BigDecimal forecast = average.multiply(BigDecimal.ONE.add(pct(trend)))
                .multiply(day.dayMultiplier())
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal buffered = forecast.multiply(BigDecimal.ONE.add(pct(settings.bufferPct())));
        BigDecimal need = buffered.add(day.orders())
                .subtract(day.onHand())
                .max(BigDecimal.ZERO)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal suggested = roundUp(need, day.roundTo());
        Status status = adjusted.isEmpty() ? Status.NO_HISTORY : Status.AVAILABLE;
        String reason =
                reason(status, day, kept.size(), trimmed, heavyWaste, average, trend, settings.bufferPct(), suggested);
        return new Suggestion(
                status,
                adjusted.size(),
                trimmed,
                average.setScale(2, RoundingMode.HALF_UP),
                trend,
                day.dayMultiplier(),
                forecast,
                settings.bufferPct(),
                day.orders(),
                day.onHand(),
                need,
                suggested,
                reason);
    }

    /** Values within half and double of the median, when there are enough days to tell an outlier. */
    static List<BigDecimal> trim(List<BigDecimal> values) {
        if (values.size() < MIN_DAYS_FOR_TRIM) return values;
        BigDecimal median = median(values);
        if (median.signum() == 0) return values;
        BigDecimal low = median.multiply(HALF);
        BigDecimal high = median.multiply(DOUBLE);
        return values.stream()
                .filter(v -> v.compareTo(low) >= 0 && v.compareTo(high) <= 0)
                .toList();
    }

    static BigDecimal median(List<BigDecimal> values) {
        var sorted = values.stream().sorted().toList();
        int n = sorted.size();
        return n % 2 == 1
                ? sorted.get(n / 2)
                : sorted.get(n / 2 - 1).add(sorted.get(n / 2)).divide(DOUBLE, 6, RoundingMode.HALF_UP);
    }

    private static BigDecimal mean(List<BigDecimal> values) {
        return values.stream()
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(values.size()), 6, RoundingMode.HALF_UP);
    }

    /** Weights k … 1 over values ordered most recent first. */
    private static BigDecimal weightedMean(List<BigDecimal> recentFirst) {
        int k = recentFirst.size();
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = 0; i < k; i++) sum = sum.add(recentFirst.get(i).multiply(BigDecimal.valueOf(k - i)));
        return sum.divide(BigDecimal.valueOf((long) k * (k + 1) / 2), 6, RoundingMode.HALF_UP);
    }

    /** Up to the next multiple of {@code step} (whole units when no step); zero stays zero. */
    public static BigDecimal roundUp(BigDecimal quantity, BigDecimal step) {
        if (quantity.signum() <= 0) return BigDecimal.ZERO;
        BigDecimal s = step == null || step.signum() <= 0 ? BigDecimal.ONE : step;
        BigDecimal batches = quantity.divide(s, 0, RoundingMode.CEILING);
        BigDecimal rounded = batches.multiply(s).stripTrailingZeros();
        return rounded.scale() < 0 ? rounded.setScale(0) : rounded;
    }

    private static BigDecimal pct(BigDecimal percent) {
        return percent.divide(HUNDRED, 8, RoundingMode.HALF_UP);
    }

    private static String reason(
            Status status,
            Day day,
            int kept,
            int trimmed,
            int heavyWaste,
            BigDecimal average,
            BigDecimal trend,
            BigDecimal buffer,
            BigDecimal suggested) {
        var parts = new ArrayList<String>();
        String weekday = day.date().getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
        if (status == Status.NO_HISTORY) parts.add("No sales history");
        else {
            parts.add("Avg " + weekday + " " + qty(average) + " (" + kept + (kept == 1 ? " day" : " days") + ")");
            if (trimmed > 0) parts.add(trimmed + (trimmed == 1 ? " unusual day" : " unusual days") + " left out");
            if (heavyWaste > 0)
                parts.add(heavyWaste + (heavyWaste == 1 ? " heavy-waste day" : " heavy-waste days") + " not lifted");
            if (trend.signum() != 0)
                parts.add("trend " + (trend.signum() > 0 ? "+" : "")
                        + trend.stripTrailingZeros().toPlainString() + "%");
        }
        if (day.dayMultiplier().compareTo(BigDecimal.ONE) != 0)
            parts.add("day ×" + day.dayMultiplier().stripTrailingZeros().toPlainString());
        if (status == Status.AVAILABLE && buffer.signum() > 0)
            parts.add("buffer " + buffer.stripTrailingZeros().toPlainString() + "%");
        if (day.orders().signum() > 0)
            parts.add(
                    "orders " + qty(day.orders()) + (day.ordersNote().isBlank() ? "" : " (" + day.ordersNote() + ")"));
        if (day.onHand().signum() > 0) parts.add("on hand " + qty(day.onHand()));
        return String.join(" · ", parts) + " → bake " + qty(suggested);
    }

    static String qty(BigDecimal q) {
        BigDecimal r = q.setScale(q.abs().compareTo(BigDecimal.TEN) >= 0 ? 0 : 1, RoundingMode.HALF_UP);
        return r.stripTrailingZeros().toPlainString();
    }
}
