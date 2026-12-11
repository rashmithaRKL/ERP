package lk.dexlanka.erp.assistant;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import lk.dexlanka.erp.assistant.AssistantEvidence.Fact;
import lk.dexlanka.erp.assistant.AssistantEvidence.Source;

/**
 * A report Ask ERP built from role-checked ERP reads: key figures, rule-based findings, an optional AI analysis
 * written from those figures only, and tables for the PDF.
 */
record Report(
        String id,
        ReportKind kind,
        String title,
        ReportPeriod period,
        boolean asOf,
        String company,
        String currency,
        Instant generatedAt,
        String preparedBy,
        List<Fact> highlights,
        List<String> findings,
        String analysis,
        String model,
        List<Table> tables,
        List<String> notes,
        List<Source> sources) {

    /** A table: {@code numeric} marks right-aligned columns; {@code total} is an optional last row. */
    record Table(
            String title, List<String> columns, List<Boolean> numeric, List<List<String>> rows, List<String> total) {
        Table {
            columns = List.copyOf(columns);
            numeric = List.copyOf(numeric);
            rows = List.copyOf(rows);
            total = total == null ? null : List.copyOf(total);
        }
    }

    Report withAnalysis(String text, String servedBy) {
        return new Report(
                id,
                kind,
                title,
                period,
                asOf,
                company,
                currency,
                generatedAt,
                preparedBy,
                highlights,
                findings,
                text,
                servedBy,
                tables,
                notes,
                sources);
    }

    /** "As of 11 Dec 2026" for a balance, the period otherwise. */
    String periodText() {
        return asOf ? "As of " + ReportPeriod.day(period.to()) : period.describe();
    }

    String fileName() {
        String slug = kind.name().toLowerCase(Locale.ROOT).replace('_', '-');
        return slug + "-report-" + (asOf ? period.to() : period.from() + "-to-" + period.to()) + ".pdf";
    }

    // ------------------------------------------------------------------ number formatting

    static String amount(Object value) {
        return pattern("#,##0.00").format(scale(value, 2));
    }

    static String money(String currency, Object value) {
        BigDecimal v = scale(value, 2);
        String text = pattern("#,##0.00").format(v.abs());
        return (v.signum() < 0 ? "-" : "") + (currency == null || currency.isBlank() ? "" : currency + " ") + text;
    }

    static String quantity(Object value) {
        return pattern("#,##0.###").format(scale(value, 3));
    }

    static String count(Object value) {
        return pattern("#,##0").format(scale(value, 0));
    }

    /** {@code part} as a percentage of {@code whole}, one decimal, or null when {@code whole} is zero. */
    static BigDecimal share(BigDecimal part, BigDecimal whole) {
        if (whole == null || whole.signum() == 0) return null;
        return part.multiply(BigDecimal.valueOf(100)).divide(whole.abs(), 1, RoundingMode.HALF_UP);
    }

    static String percent(BigDecimal value) {
        return value == null ? "n/a" : value.stripTrailingZeros().toPlainString() + "%";
    }

    /** "up 12.5% from LKR 1,000.00" style change text, or null when the earlier figure is nil. */
    static String change(String currency, BigDecimal now, BigDecimal before) {
        if (before == null) return null;
        // Nothing to compare with: a first period, or none in either.
        if (before.signum() == 0) return null;
        BigDecimal pct = share(now.subtract(before), before);
        String direction = now.compareTo(before) > 0 ? "up " : now.compareTo(before) < 0 ? "down " : "";
        return direction.isEmpty()
                ? "unchanged from " + money(currency, before)
                : direction + percent(pct.abs()) + " from " + money(currency, before);
    }

    static BigDecimal dec(Object value) {
        if (value == null) return BigDecimal.ZERO;
        if (value instanceof BigDecimal d) return d;
        if (value instanceof Number n) return new BigDecimal(n.toString());
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private static BigDecimal scale(Object value, int digits) {
        return dec(value).setScale(digits, RoundingMode.HALF_UP);
    }

    private static DecimalFormat pattern(String pattern) {
        return new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.ENGLISH));
    }
}
