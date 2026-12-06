package lk.dexlanka.erp.banking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** V50 statement mapping and parsing rules, without Spring: dates, separators, signed and debit/credit amounts. */
class StatementParserTest {
    private static BankingCommands.Mapping mapping(String format, String mode, String decimal) {
        return "SIGNED".equals(mode)
                ? new BankingCommands.Mapping(1, format, 0, 1, 2, "SIGNED", 3, null, null, 4, decimal)
                : new BankingCommands.Mapping(1, format, 0, 1, 2, "DEBIT_CREDIT", null, 3, 4, 5, decimal);
    }

    private static List<List<String>> rows(String... lines) {
        var out = new ArrayList<List<String>>();
        out.add(List.of("header"));
        for (String l : lines) out.add(List.of(l.split("\\|", -1)));
        return out;
    }

    @Test
    void readsEveryDateFormatStrictly() {
        record Case(String format, String text, LocalDate expected) {}
        var cases = List.of(
                new Case("yyyy-MM-dd", "2026-11-03", LocalDate.of(2026, 11, 3)),
                new Case("dd/MM/yyyy", "03/11/2026", LocalDate.of(2026, 11, 3)),
                new Case("MM/dd/yyyy", "11/03/2026", LocalDate.of(2026, 11, 3)),
                new Case("d/M/yyyy", "3/11/2026", LocalDate.of(2026, 11, 3)),
                new Case("M/d/yyyy", "11/3/2026", LocalDate.of(2026, 11, 3)),
                new Case("dd-MM-yyyy", "03-11-2026", LocalDate.of(2026, 11, 3)),
                new Case("dd.MM.yyyy", "03.11.2026", LocalDate.of(2026, 11, 3)),
                new Case("yyyy/MM/dd", "2026/11/03", LocalDate.of(2026, 11, 3)),
                new Case("dd MMM yyyy", "03 NOV 2026", LocalDate.of(2026, 11, 3)),
                new Case("dd-MMM-yyyy", "03-nov-2026", LocalDate.of(2026, 11, 3)));
        for (var c : cases) {
            var parsed = StatementParser.parse(mapping(c.format(), "SIGNED", "."), rows(c.text() + "|x|r|10.00|"));
            assertThat(parsed).as(c.format()).hasSize(1);
            assertThat(parsed.getFirst().date()).as(c.format()).isEqualTo(c.expected());
        }
        // Strict: no 31 February, no day-month swap, no other format.
        var bad = StatementParser.parse(
                mapping("dd/MM/yyyy", "SIGNED", "."),
                rows("31/02/2026|a||1", "11/31/2026|b||1", "2026-11-03|c||1", "|d||1"));
        assertThat(bad).allMatch(r -> !r.ok());
        assertThat(bad.get(0).error()).contains("Row 2").contains("dd/MM/yyyy");
        assertThat(bad.get(3).error()).contains("date is missing");
    }

    @Test
    void readsSignedAmountsWithEitherDecimalSeparator() {
        var dot = StatementParser.parse(
                mapping("yyyy-MM-dd", "SIGNED", "."),
                rows(
                        "2026-11-03|a|r|1,234.50|10,000.00",
                        "2026-11-03|b|r|-99.95|",
                        "2026-11-03|c|r|(1,000.00)|",
                        "2026-11-03|d|r|250.00 DR|",
                        "2026-11-03|e|r|250.00 CR|",
                        "2026-11-03|f|r|Rs. 75|",
                        "2026-11-03|g|r|12-|",
                        "2026-11-03|h|r||"));
        assertThat(dot).allMatch(StatementParser.Row::ok);
        assertThat(dot.stream().map(r -> r.amount().toPlainString()))
                .containsExactly("1234.50", "-99.95", "-1000.00", "-250.00", "250.00", "75.00", "-12.00", "0");
        assertThat(dot.getFirst().balance()).isEqualByComparingTo("10000");

        var comma = StatementParser.parse(
                mapping("dd.MM.yyyy", "SIGNED", ","), rows("03.11.2026|a|r|1.234,50|", "03.11.2026|b|r|-0,5|"));
        assertThat(comma.get(0).amount()).isEqualByComparingTo("1234.50");
        assertThat(comma.get(1).amount()).isEqualByComparingTo("-0.50");

        // The wrong separator shows up as three decimals; text is not an amount.
        var wrong = StatementParser.parse(
                mapping("yyyy-MM-dd", "SIGNED", "."), rows("2026-11-03|a|r|1.234|", "2026-11-03|b|r|abc|"));
        assertThat(wrong.get(0).error()).contains("more than two decimals");
        assertThat(wrong.get(1).error()).contains("is not an amount");
    }

    @Test
    void debitAndCreditColumnsGiveMoneyOutAndIn() {
        var parsed = StatementParser.parse(
                mapping("dd/MM/yyyy", "DEBIT_CREDIT", "."),
                rows(
                        "03/11/2026|Cheque 1001|1001|5,000.00||95,000.00",
                        "04/11/2026|Transfer in|TRF||12,500.00|107,500.00",
                        "05/11/2026|Both|X|1.00|2.00|",
                        "06/11/2026|Balance only|||0.00|107,500.00"));
        assertThat(parsed.get(0).amount()).isEqualByComparingTo("-5000");
        assertThat(parsed.get(0).reference()).isEqualTo("1001");
        assertThat(parsed.get(1).amount()).isEqualByComparingTo("12500");
        assertThat(parsed.get(1).balance()).isEqualByComparingTo("107500");
        assertThat(parsed.get(2).error()).contains("both a debit and a credit");
        assertThat(parsed.get(3).amount()).isEqualByComparingTo("0");
    }

    @Test
    void headerRowsBlankRowsAndRowNumbers() {
        var m = new BankingCommands.Mapping(2, "yyyy-MM-dd", 0, 1, null, "SIGNED", 2, null, null, null, ".");
        var input = new ArrayList<List<String>>();
        input.add(List.of("Bank statement"));
        input.add(List.of("Date", "Text", "Amount"));
        input.add(List.of("2026-11-03", "  spaced   text ", "1"));
        input.add(List.of("", " ", ""));
        input.add(Collections.singletonList(null));
        input.add(List.of("2026-11-04", "short row"));
        var parsed = StatementParser.parse(m, input);
        assertThat(parsed).hasSize(2);
        assertThat(parsed.get(0).row()).isEqualTo(3);
        assertThat(parsed.get(0).description()).isEqualTo("spaced   text");
        assertThat(parsed.get(1).row()).isEqualTo(6);
        assertThat(parsed.get(1).amount()).isEqualByComparingTo("0");
    }

    @Test
    void amountsAndFingerprints() {
        assertThat(StatementParser.amount(" ", '.')).isNull();
        assertThat(StatementParser.amount("-LKR 1,000.10", '.')).isEqualByComparingTo("-1000.10");
        assertThat(StatementParser.amount("1 234,5", ',')).isEqualByComparingTo("1234.5");
        assertThatThrownBy(() -> StatementParser.amount("1234567890123.00", '.'))
                .hasMessageContaining("too large");
        var d = LocalDate.of(2026, 11, 3);
        assertThat(StatementParser.fingerprint(d, new BigDecimal("10.0"), " ref 1", "Some   text"))
                .isEqualTo(StatementParser.fingerprint(d, new BigDecimal("10.00"), "REF 1", "some text"))
                .isNotEqualTo(StatementParser.fingerprint(d, new BigDecimal("10.01"), "REF 1", "some text"));
    }
}
