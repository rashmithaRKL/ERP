package lk.dexlanka.erp.assistant;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * V134: the answer templates of the owner questions in English, Sinhala script and Singlish
 * ({@code resources/assistant/phrases/<tag>.properties}, UTF-8). A template only words the answer: every figure in it is
 * filled in from the workspace's data, so the answers need no model and no connection to an AI provider. Tamil and
 * Tanglish questions are answered from the English templates. The Sinhala and Singlish wording needs a native speaker's
 * review (see the files' headers).
 */
final class AssistantPhrases {
    /** The template files, by BCP 47 tag. */
    static final List<String> FILES = List.of("en", "si", "si-Latn");

    private static final Map<String, Properties> TEXTS = Map.of(
            "en", load("en"),
            "si", load("si"),
            "si-Latn", load("si-Latn"));
    private static final Pattern SLOT = Pattern.compile("\\{([a-z_]+)}");

    private final AssistantLanguage language;
    private final String tag;

    private AssistantPhrases(AssistantLanguage language, String tag) {
        this.language = language;
        this.tag = tag;
    }

    static AssistantPhrases of(AssistantLanguage language) {
        return new AssistantPhrases(
                language,
                switch (language) {
                    case SINHALA -> "si";
                    case SINGLISH -> "si-Latn";
                    default -> "en";
                });
    }

    /** The question's language (Tamil is answered from the English templates). */
    AssistantLanguage language() {
        return language;
    }

    /** The tag of the language the templates write: {@code en}, {@code si} or {@code si-Latn}. */
    String tag() {
        return tag;
    }

    boolean english() {
        return tag.equals("en");
    }

    /** The template {@code key} with its {@code {name}} slots filled from {@code pairs} (name, value, name, value…). */
    String t(String key, Object... pairs) {
        String template = TEXTS.get(tag).getProperty(key, TEXTS.get("en").getProperty(key));
        if (template == null) throw new IllegalArgumentException("No Ask ERP phrase " + key);
        if (pairs.length % 2 != 0) throw new IllegalArgumentException("Phrase values come in name and value pairs");
        Matcher m = SLOT.matcher(template);
        var out = new StringBuilder();
        while (m.find()) {
            String value = null;
            for (int i = 0; i < pairs.length; i += 2)
                if (m.group(1).equals(pairs[i])) value = String.valueOf(pairs[i + 1]);
            if (value == null) throw new IllegalArgumentException("Phrase " + key + " needs " + m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** The template file {@code tag} as loaded (tests compare the keys and slots of the three files). */
    static Properties file(String tag) {
        return TEXTS.get(tag);
    }

    // ------------------------------------------------------------------ figures

    /** Rupees the way a Sri Lankan shop writes them: {@code Rs. 12,450}, or {@code Rs. 12,450.50} with cents. */
    static String money(String currency, Object value) {
        BigDecimal v = Report.dec(value).setScale(2, RoundingMode.HALF_UP);
        boolean whole = v.remainder(BigDecimal.ONE).signum() == 0;
        String digits = Report.pattern(whole ? "#,##0" : "#,##0.00").format(v.abs());
        String unit = currency == null || currency.isBlank() || currency.equalsIgnoreCase("LKR") ? "Rs." : currency;
        return (v.signum() < 0 ? "-" : "") + unit + " " + digits;
    }

    static String count(Object value) {
        return Report.count(value);
    }

    static String quantity(Object value, String unit) {
        return Report.quantity(value) + (unit == null || unit.isBlank() ? "" : " " + unit);
    }

    static String percent(Object value) {
        return value == null ? "-" : Report.dec(value).stripTrailingZeros().toPlainString() + "%";
    }

    /** "a, b, c" (the list items are already in the language). */
    String list(List<String> items) {
        return String.join(", ", items);
    }

    // ------------------------------------------------------------------ periods

    /** A past period as a heading ("Today", "This week (2026-12-21 to 2026-12-27)"). */
    String period(ReportPeriod p, LocalDate today) {
        return named("period.", p.from(), p.to(), today);
    }

    /** The same period inside a sentence ("today", "in the last 7 days (… to …)"). */
    String during(ReportPeriod p, LocalDate today) {
        return named("during.", p.from(), p.to(), today);
    }

    private String named(String prefix, LocalDate from, LocalDate to, LocalDate today) {
        String f = from.toString(), e = to.toString();
        if (from.equals(to) && to.equals(today)) return t(prefix + "today");
        if (from.equals(to) && to.equals(today.minusDays(1))) return t(prefix + "yesterday");
        LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        if (from.equals(monday) && to.equals(today)) return t(prefix + "this_week", "from", f, "to", e);
        if (from.equals(monday.minusWeeks(1)) && to.equals(monday.minusDays(1)))
            return t(prefix + "last_week", "from", f, "to", e);
        if (from.equals(today.withDayOfMonth(1)) && to.equals(today))
            return t(prefix + "this_month", "from", f, "to", e);
        LocalDate lastMonth = today.minusMonths(1).withDayOfMonth(1);
        if (from.equals(lastMonth) && to.equals(lastMonth.plusMonths(1).minusDays(1)))
            return t(prefix + "last_month", "from", f, "to", e);
        if (to.equals(today))
            return t(prefix + "last_days", "n", ChronoUnit.DAYS.between(from, to) + 1, "from", f, "to", e);
        return t(prefix + "range", "from", f, "to", e);
    }

    /** A coming window, from today: today, tomorrow, the next 7 or 30 days. */
    String window(Window w, LocalDate today) {
        return switch (w) {
            case TODAY -> t("window.today");
            case TOMORROW -> t("window.tomorrow");
            case WEEK -> t("window.week", "to", w.end(today).toString());
            case MONTH -> t("window.month", "to", w.end(today).toString());
        };
    }

    /** The days ahead an owner asks about ("what expires this week", "cake orders due tomorrow"). */
    enum Window {
        TODAY,
        TOMORROW,
        WEEK,
        MONTH;

        LocalDate start(LocalDate today) {
            return this == TOMORROW ? today.plusDays(1) : today;
        }

        /** The last day of the window, included. */
        LocalDate end(LocalDate today) {
            return switch (this) {
                case TODAY -> today;
                case TOMORROW -> today.plusDays(1);
                case WEEK -> today.plusDays(7);
                case MONTH -> today.plusDays(30);
            };
        }

        /** The window a period phrase names ("today", "tomorrow", "this week"), or {@code fallback}. */
        static Window of(String phrase, Window fallback) {
            if (phrase == null) return fallback;
            String p = phrase.toLowerCase(java.util.Locale.ROOT);
            if (p.contains("tomorrow")) return TOMORROW;
            if (p.contains("today")) return TODAY;
            if (p.contains("week") || p.contains("7 days")) return WEEK;
            if (p.contains("month") || p.contains("30 days")) return MONTH;
            return fallback;
        }
    }

    private static Properties load(String tag) {
        var texts = new Properties();
        try (var in = AssistantPhrases.class.getResourceAsStream("/assistant/phrases/" + tag + ".properties")) {
            if (in == null) throw new IllegalStateException("Missing Ask ERP phrases " + tag);
            texts.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return texts;
    }
}
