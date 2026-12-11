package lk.dexlanka.erp.banking;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** V80 auto-match rules and their determinism, without Spring. */
class AutoMatcherTest {
    private static final LocalDate D = LocalDate.of(2026, 11, 10);

    private static AutoMatcher.Statement st(String id, int day, String amount, String text, int order) {
        return new AutoMatcher.Statement(id, D.plusDays(day), new BigDecimal(amount), text, order);
    }

    private static AutoMatcher.Ledger le(String id, int day, String amount, int order, String... tokens) {
        return new AutoMatcher.Ledger(id, D.plusDays(day), new BigDecimal(amount), List.of(tokens), order);
    }

    @Test
    void referenceBeatsDateAndScoresExplainThemselves() {
        var statements = List.of(
                st("s1", 2, "15000.00", "CEFT CREDIT CEYLON BEVERAGE RCT-2026-AB12CD", 0),
                st("s2", 1, "-4200.00", "CHQ 004512", 1));
        var ledger = List.of(
                le("l1", 0, "15000", 0, "RCT-2026-AB12CD", "TRF-77"),
                le("l2", 2, "15000", 1, "RCT-2026-ZZ99ZZ"),
                le("l3", 0, "-4200", 2, "PAY-2026-000001"));
        var out = AutoMatcher.suggest(statements, ledger, 5);
        assertThat(out).hasSize(2);
        var ref = out.getFirst();
        assertThat(ref.statementLineId()).isEqualTo("s1");
        assertThat(ref.ledgerLineId()).isEqualTo("l1"); // two days apart, but the reference wins over the same-day l2
        assertThat(ref.rule()).isEqualTo("AMOUNT_REFERENCE");
        assertThat(ref.score()).isEqualTo(98);
        assertThat(ref.explanation()).contains("RCT2026AB12CD").contains("2 days apart");
        var date = out.get(1);
        assertThat(date.rule()).isEqualTo("AMOUNT_DATE");
        assertThat(date.score()).isEqualTo(68);
        assertThat(date.explanation()).contains("1 day apart").contains("within 5 days");
        // Outside the window, and short references (under four characters), never match.
        assertThat(AutoMatcher.suggest(List.of(st("s", 9, "1", "AB", 0)), List.of(le("l", 0, "1", 0, "AB")), 5))
                .isEmpty();
        // A different amount never matches, whatever the reference.
        assertThat(AutoMatcher.suggest(
                        List.of(st("s", 0, "10.00", "RCT-1234", 0)), List.of(le("l", 0, "10.01", 0, "RCT-1234")), 5))
                .isEmpty();
    }

    @Test
    void oneToOneWithAmbiguityFlagged() {
        // Two identical statement lines and two identical ledger lines: each pairs once, both flagged as ambiguous.
        var statements = List.of(st("s1", 0, "500", "FEE", 0), st("s2", 0, "500", "FEE", 1));
        var ledger = List.of(le("l1", 0, "500", 0), le("l2", 0, "500", 1));
        var out = AutoMatcher.suggest(statements, ledger, 3);
        assertThat(out).extracting(AutoMatcher.Suggestion::ledgerLineId).containsExactly("l1", "l2");
        assertThat(out).extracting(AutoMatcher.Suggestion::statementLineId).containsExactly("s1", "s2");
        assertThat(out.getFirst().alternatives()).isEqualTo(1);
        assertThat(out.getFirst().explanation()).contains("check before confirming");
        // Three statement lines, one ledger line: only one suggestion.
        assertThat(AutoMatcher.suggest(
                        List.of(st("a", 0, "7", "", 0), st("b", 1, "7", "", 1), st("c", 2, "7", "", 2)),
                        List.of(le("x", 1, "7", 0)),
                        5))
                .singleElement()
                .satisfies(s -> assertThat(s.statementLineId()).isEqualTo("b"));
    }

    @Test
    void theSameDataAlwaysGivesTheSameSuggestions() {
        var statements = new ArrayList<AutoMatcher.Statement>();
        var ledger = new ArrayList<AutoMatcher.Ledger>();
        var random = new Random(42);
        for (int i = 0; i < 60; i++) {
            String amount = String.valueOf(100 + random.nextInt(8));
            statements.add(st("s" + i, random.nextInt(10), amount, "TXN " + (i % 7 == 0 ? "DOC-" + i : ""), i));
            ledger.add(le("l" + i, random.nextInt(10), amount, i, "DOC-" + random.nextInt(60)));
        }
        var expected = AutoMatcher.suggest(statements, ledger, 4);
        assertThat(expected).isNotEmpty();
        for (int round = 0; round < 5; round++) {
            var s = new ArrayList<>(statements);
            var l = new ArrayList<>(ledger);
            Collections.shuffle(s, new Random(round));
            Collections.shuffle(l, new Random(round + 100));
            assertThat(AutoMatcher.suggest(s, l, 4)).containsExactlyElementsOf(expected);
        }
        // One-to-one: no line twice.
        assertThat(expected.stream()
                        .map(AutoMatcher.Suggestion::statementLineId)
                        .distinct())
                .hasSize(expected.size());
        assertThat(expected.stream().map(AutoMatcher.Suggestion::ledgerLineId).distinct())
                .hasSize(expected.size());
    }
}
