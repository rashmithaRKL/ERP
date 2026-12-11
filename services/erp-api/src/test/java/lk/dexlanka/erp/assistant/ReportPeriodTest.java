package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import lk.dexlanka.erp.assistant.AssistantEvidence.Fact;
import org.junit.jupiter.api.Test;

class ReportPeriodTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 11);

    private static ReportPeriod parse(String question) {
        return ReportPeriod.parse(question, TODAY);
    }

    @Test
    void readsNamedPeriodsAndNeverEndsAfterToday() {
        assertThat(parse("tax report")).isEqualTo(new ReportPeriod(day(2026, 1, 1), TODAY, "Year to date"));
        assertThat(parse("tax report for last month"))
                .isEqualTo(new ReportPeriod(day(2026, 11, 1), day(2026, 11, 30), "November 2026"));
        assertThat(parse("last quarter")).isEqualTo(new ReportPeriod(day(2026, 7, 1), day(2026, 9, 30), "Q3 2026"));
        assertThat(parse("this quarter").from()).isEqualTo(day(2026, 10, 1));
        assertThat(parse("Q1 2025")).isEqualTo(new ReportPeriod(day(2025, 1, 1), day(2025, 3, 31), "Q1 2025"));
        assertThat(parse("sales for march"))
                .isEqualTo(new ReportPeriod(day(2026, 3, 1), day(2026, 3, 31), "March 2026"));
        assertThat(parse("sales report 2025")).isEqualTo(new ReportPeriod(day(2025, 1, 1), day(2025, 12, 31), "2025"));
        assertThat(parse("last year").to()).isEqualTo(day(2025, 12, 31));
        assertThat(parse("last 30 days").from()).isEqualTo(day(2026, 11, 12));
        assertThat(parse("2026-02-01 to 2026-02-10"))
                .isEqualTo(new ReportPeriod(day(2026, 2, 1), day(2026, 2, 10), "1 Feb 2026 – 10 Feb 2026"));
        assertThat(parse("2026-11-01 to 2027-01-31").to()).isEqualTo(TODAY);
        assertThat(parse("2026-05-01 to 2026-01-01")).isNull();
        // "may" as a verb is not a month.
        assertThat(parse("may I have a tax report").label()).isEqualTo("Year to date");
        assertThat(parse("report for may").from()).isEqualTo(day(2026, 5, 1));
        assertThat(parse("2015-01-01 to 2026-12-01").from()).isEqualTo(day(2021, 12, 2));
    }

    @Test
    void comparesWithTheMatchingEarlierPeriod() {
        assertThat(parse("year to date").previous().from()).isEqualTo(day(2025, 1, 1));
        assertThat(parse("year to date").previous().to()).isEqualTo(day(2025, 12, 11));
        var november = parse("last month").previous();
        assertThat(november.from()).isEqualTo(day(2026, 10, 1));
        assertThat(november.to()).isEqualTo(day(2026, 10, 31));
        var monthToDate = parse("this month").previous();
        assertThat(monthToDate.from()).isEqualTo(day(2026, 11, 1));
        assertThat(monthToDate.to()).isEqualTo(day(2026, 11, 11));
        assertThat(parse("last 7 days").previous().to()).isEqualTo(day(2026, 12, 4));
    }

    @Test
    void recognisesReportRequestsAndAreas() {
        assertThat(ReportKind.requested("can you generate tax report all data analyze about taxes as pdf"))
                .isTrue();
        assertThat(ReportKind.requested("How do I find the tax report?")).isFalse();
        assertThat(ReportKind.requested("Where do I check stock?")).isFalse();
        assertThat(ReportKind.match("sales tax report")).isEqualTo(ReportKind.TAX);
        assertThat(ReportKind.match("supplier ageing report")).isEqualTo(ReportKind.PAYABLES);
        assertThat(ReportKind.match("ageing report")).isEqualTo(ReportKind.RECEIVABLES);
        assertThat(ReportKind.match("P&L for Q3")).isEqualTo(ReportKind.PROFIT_AND_LOSS);
        assertThat(ReportKind.match("stock valuation report")).isEqualTo(ReportKind.INVENTORY);
        assertThat(ReportKind.match("scrap and output report")).isEqualTo(ReportKind.PRODUCTION);
        assertThat(ReportKind.match("generate a report")).isEqualTo(ReportKind.OVERVIEW);
        assertThat(AssistantController.reportFollowUp("And last month?", "Tax report for this month"))
                .isEqualTo("Tax report for last month");
        assertThat(AssistantController.reportFollowUp("What about stock?", "Tax report"))
                .isNull();
    }

    @Test
    void pdfEscapesRecordTextAndRendersAPdf() {
        var report = new Report(
                "r1",
                ReportKind.SALES,
                "Sales report",
                parse("last month"),
                false,
                "Fictional & <Co>",
                "LKR",
                Instant.parse("2026-12-11T04:00:00Z"),
                "Tester",
                List.of(new Fact("Invoiced", "LKR 1,000.00")),
                List.of("<script>alert(1)</script> is the largest customer"),
                "Sales held steady.\n\nWatch collections.",
                "model/x:free",
                List.of(new Report.Table(
                        "Customers",
                        List.of("Customer", "Net"),
                        List.of(false, true),
                        List.of(List.of("A \"quoted\" & <b>bold</b> name\u0007", "1,000.00")),
                        List.of("Total", "1,000.00"))),
                List.of("Note"),
                List.of());
        var renderer = new ReportPdf();
        String html = renderer.html(report);
        assertThat(html)
                .contains("Fictional &amp; &lt;Co&gt;", "&lt;script&gt;", "&lt;b&gt;bold&lt;/b&gt;")
                .doesNotContain("<script>", "<b>bold");
        byte[] pdf = renderer.render(report);
        assertThat(new String(pdf, 0, 5)).isEqualTo("%PDF-");
        assertThat(report.fileName()).isEqualTo("sales-report-2026-11-01-to-2026-11-30.pdf");
    }

    private static LocalDate day(int y, int m, int d) {
        return LocalDate.of(y, m, d);
    }
}
