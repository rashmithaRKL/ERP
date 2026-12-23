package lk.dexlanka.erp.assistant;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The numeric post-check on a model's wording: every number and date in the answer must appear in the evidence the ERP
 * computed (or in the question). A model that rounds, adds up, converts or invents a figure fails, and the caller keeps
 * the deterministic answer instead.
 */
final class NumberCheck {
    private static final Pattern ISO_DATE = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b");
    private static final Pattern LIST_MARKER = Pattern.compile("(?m)^\\s*(?:\\d{1,2}[.)]|[-*•])\\s+");
    private static final Pattern NUMBER =
            Pattern.compile("(?<![\\d.,])(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?(?![\\d])");
    private static final Pattern LETTER_DOT = Pattern.compile("(?<=\\p{L})\\.");
    /** Identifiers such as MO-1042, SO-7, PET-001, SN12345: their digits are part of a name, not a figure. */
    private static final Pattern CODE = Pattern.compile(
            "\\b[\\p{L}]+[\\p{L}\\d]*[-/][\\p{L}\\d-]*\\d[\\p{L}\\d-]*\\b|\\b[\\p{L}]+\\d+[\\p{L}\\d]*\\b");

    private NumberCheck() {}

    /** Whether every number and ISO date in {@code answer} appears in {@code evidence} or {@code question}. */
    static boolean supported(String answer, String evidence, String question) {
        if (answer == null || answer.isBlank()) return false;
        String known = (evidence == null ? "" : evidence) + "\n" + (question == null ? "" : question);
        var dates = dates(known);
        for (String date : dates(answer)) if (!dates.contains(date)) return false;
        var allowed = numbers(known);
        for (String n : numbers(answer)) if (!allowed.contains(n)) return false;
        return true;
    }

    /** The numbers of {@code text} that are not in {@code evidence} (for logs and tests). */
    static Set<String> unsupported(String text, String evidence) {
        var allowed = numbers(evidence);
        var out = new LinkedHashSet<String>();
        for (String n : numbers(text)) if (!allowed.contains(n)) out.add(n);
        return out;
    }

    private static Set<String> dates(String text) {
        var out = new LinkedHashSet<String>();
        var m = ISO_DATE.matcher(text);
        while (m.find()) out.add(m.group());
        return out;
    }

    static Set<String> numbers(String text) {
        String t = ISO_DATE.matcher(text).replaceAll(" ");
        t = LIST_MARKER.matcher(t).replaceAll(" ");
        t = LETTER_DOT.matcher(t).replaceAll(". ");
        var out = new LinkedHashSet<String>();
        var codes = CODE.matcher(t);
        var plain = new StringBuilder();
        int last = 0;
        while (codes.find()) {
            out.add(codes.group().toLowerCase(java.util.Locale.ROOT));
            plain.append(t, last, codes.start()).append(' ');
            last = codes.end();
        }
        plain.append(t.substring(last));
        var m = NUMBER.matcher(plain);
        while (m.find()) {
            try {
                out.add(new BigDecimal(m.group().replace(",", ""))
                        .stripTrailingZeros()
                        .toPlainString());
            } catch (NumberFormatException e) {
                out.add(m.group());
            }
        }
        return out;
    }
}
