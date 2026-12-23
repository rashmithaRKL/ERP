package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NumberCheckTest {
    private static final String EVIDENCE = """
            Sales for this month to date (1 Dec 2026 – 22 Dec 2026): LKR 1,234,567.50 invoiced (net of tax, 42 invoices).
            Facts: Period: This month to date; Warehouse: All warehouses; MO-1042 · PET bottle 500ml; due 2026-12-30
            """;

    @Test
    void acceptsTheSameFiguresInAnyFormat() {
        assertThat(NumberCheck.supported(
                        "This month (1–22 Dec 2026) you invoiced LKR 1,234,567.50 net of tax across 42 invoices.",
                        EVIDENCE,
                        "What were sales this month?"))
                .isTrue();
        assertThat(NumberCheck.supported("Invoiced: Rs.1234567.5 from 42 invoices.", EVIDENCE, null))
                .isTrue();
        assertThat(NumberCheck.supported("MO-1042 for PET bottle 500ml is due 2026-12-30.", EVIDENCE, null))
                .isTrue();
        assertThat(NumberCheck.supported("1. Open Receivables\n2. Choose Invoices", "Open Receivables", null))
                .isTrue();
    }

    @Test
    void rejectsRoundedAddedInventedOrChangedFigures() {
        assertThat(NumberCheck.supported("About LKR 1.2 million was invoiced.", EVIDENCE, null))
                .isFalse();
        assertThat(NumberCheck.supported("LKR 1,234,568 from 42 invoices.", EVIDENCE, null))
                .isFalse();
        assertThat(NumberCheck.supported("43 invoices were issued.", EVIDENCE, null))
                .isFalse();
        assertThat(NumberCheck.supported("MO-1043 is due 2026-12-30.", EVIDENCE, null))
                .isFalse();
        assertThat(NumberCheck.supported("Due 2026-12-31.", EVIDENCE, null)).isFalse();
        assertThat(NumberCheck.supported("", EVIDENCE, null)).isFalse();
        assertThat(NumberCheck.unsupported("43 invoices worth LKR 99.00", EVIDENCE))
                .containsExactly("43", "99");
    }

    @Test
    void allowsNumbersTheUserTypedInTheQuestion() {
        assertThat(NumberCheck.supported("Here are the top 5 items.", "Top items: PET resin", "Top 5 items"))
                .isTrue();
        assertThat(NumberCheck.supported("Here are the top 5 items.", "Top items: PET resin", "Top items"))
                .isFalse();
    }
}
