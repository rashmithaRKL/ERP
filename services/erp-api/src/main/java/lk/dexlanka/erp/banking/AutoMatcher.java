package lk.dexlanka.erp.banking;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Deterministic, explainable auto-match suggestions (V50). Pure: no database, nothing is saved; the user confirms.
 *
 * <p>Rules, one-to-one only (each statement line and each ledger line is suggested at most once):
 *
 * <ol>
 *   <li><b>Amount and reference</b> (score 100 minus one point per day apart, at least 90): the same amount, and a
 *       document number or reference of the ledger line (receipt, payment, refund or journal number; the cheque or bank
 *       reference recorded on it) appears in the statement line's description or reference.
 *   <li><b>Amount and date</b> (score 70 minus two points per day apart): the same amount, at most {@code days} days
 *       apart.
 * </ol>
 *
 * Candidate pairs are ranked by score, then fewer days apart, then statement line order, then ledger line order, and
 * assigned greedily, so the same data always gives the same suggestions. Each suggestion says how many other ledger
 * lines would have scored the same for its statement line ({@code alternatives}), so ambiguous ones stand out.
 */
final class AutoMatcher {
    static final int DEFAULT_DAYS = 5;
    static final int MAX_DAYS = 30;
    /** Shorter references (after removing spaces and punctuation) are too ambiguous to search for. */
    static final int MIN_REFERENCE = 4;

    private AutoMatcher() {}

    /** A statement line; {@code order} is its position in date order. */
    record Statement(String id, LocalDate date, BigDecimal amount, String text, int order) {}

    /** A ledger line of the bank account; {@code tokens} are its document numbers and references. */
    record Ledger(String id, LocalDate date, BigDecimal amount, List<String> tokens, int order) {}

    record Suggestion(
            String statementLineId,
            String ledgerLineId,
            String rule,
            int score,
            long days,
            String token,
            int alternatives,
            String explanation) {}

    private record Pair(Statement s, Ledger l, String rule, int score, long days, String token) {}

    static List<Suggestion> suggest(List<Statement> statements, List<Ledger> ledger, int days) {
        int window = Math.max(0, Math.min(days, MAX_DAYS));
        var byAmount = new HashMap<BigDecimal, List<Ledger>>();
        for (var l : ledger)
            byAmount.computeIfAbsent(key(l.amount()), k -> new ArrayList<>()).add(l);
        var pairs = new ArrayList<Pair>();
        for (var s : statements) {
            String text = squash(s.text());
            for (var l : byAmount.getOrDefault(key(s.amount()), List.of())) {
                long apart = Math.abs(ChronoUnit.DAYS.between(s.date(), l.date()));
                String token = l.tokens().stream()
                        .map(AutoMatcher::squash)
                        .filter(t -> t.length() >= MIN_REFERENCE && text.contains(t))
                        .sorted(Comparator.comparingInt(String::length)
                                .reversed()
                                .thenComparing(Comparator.naturalOrder()))
                        .findFirst()
                        .orElse(null);
                if (token != null)
                    pairs.add(new Pair(s, l, "AMOUNT_REFERENCE", (int) Math.max(90, 100 - apart), apart, token));
                else if (apart <= window) pairs.add(new Pair(s, l, "AMOUNT_DATE", (int) (70 - 2 * apart), apart, null));
            }
        }
        pairs.sort(Comparator.comparingInt((Pair p) -> -p.score())
                .thenComparingLong(Pair::days)
                .thenComparingInt(p -> p.s().order())
                .thenComparingInt(p -> p.l().order()));
        // How many ledger lines reach each statement line's best score (ties make a suggestion ambiguous).
        var best = new HashMap<String, Integer>();
        var ties = new HashMap<String, Integer>();
        for (var p : pairs) {
            Integer top = best.putIfAbsent(p.s().id(), p.score());
            if (top == null || top == p.score()) ties.merge(p.s().id(), 1, Integer::sum);
        }
        var usedStatements = new HashSet<String>();
        var usedLedger = new HashSet<String>();
        var out = new ArrayList<Suggestion>();
        for (var p : pairs) {
            if (usedStatements.contains(p.s().id()) || usedLedger.contains(p.l().id())) continue;
            usedStatements.add(p.s().id());
            usedLedger.add(p.l().id());
            int alternatives = p.score() == best.get(p.s().id()) ? ties.get(p.s().id()) - 1 : 0;
            out.add(new Suggestion(
                    p.s().id(),
                    p.l().id(),
                    p.rule(),
                    p.score(),
                    p.days(),
                    p.token(),
                    alternatives,
                    explain(p, window, alternatives)));
        }
        return out;
    }

    private static String explain(Pair p, int window, int alternatives) {
        String apart = p.days() == 0 ? "same day" : p.days() == 1 ? "1 day apart" : p.days() + " days apart";
        String text = "AMOUNT_REFERENCE".equals(p.rule())
                ? "Same amount; reference " + p.token() + " found in the statement text; " + apart
                : "Same amount; " + apart + " (within " + window + " days); no reference found";
        return alternatives > 0
                ? text + "; " + alternatives + (alternatives == 1 ? " other entry fits" : " other entries fit")
                        + " equally well — check before confirming"
                : text;
    }

    private static BigDecimal key(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP);
    }

    /** Upper case without spaces or punctuation: "RCT-2026-0A1B" and "rct 2026 0a1b" compare equal. */
    static String squash(String text) {
        return text == null ? "" : text.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    /** Suggestions keyed by statement line id. */
    static Map<String, Suggestion> byStatement(List<Suggestion> suggestions) {
        var out = new HashMap<String, Suggestion>();
        for (var s : suggestions) out.put(s.statementLineId(), s);
        return out;
    }
}
