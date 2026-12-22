package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Map;
import lk.dexlanka.erp.assistant.AssistantIntents.Intent;
import lk.dexlanka.erp.assistant.AssistantIntents.Type;
import org.junit.jupiter.api.Test;

/** Intent detection and follow-ups, without a database. */
class AssistantIntentsTest {
    private static Intent intent(String question) {
        return AssistantIntents.detect(AssistantScope.normalize(question)).orElse(null);
    }

    private static Type type(String question) {
        var i = intent(question);
        return i == null ? null : i.type();
    }

    @Test
    void recognisesEachCommonDataQuestion() {
        var expected = Map.ofEntries(
                Map.entry("How much PET resin do we have?", Type.STOCK_ON_HAND),
                Map.entry("Stock on hand for HDPE granules", Type.STOCK_ON_HAND),
                Map.entry("Is blue cap in stock?", Type.STOCK_ON_HAND),
                Map.entry("Which items are below their reorder point?", Type.BELOW_REORDER),
                Map.entry("What's running low?", Type.BELOW_REORDER),
                Map.entry("What should we reorder?", Type.BELOW_REORDER),
                Map.entry("What were our sales this month?", Type.SALES_TOTAL),
                Map.entry("Sales today", Type.SALES_TOTAL),
                Map.entry("How much did we sell last week?", Type.SALES_TOTAL),
                Map.entry("Show open sales orders", Type.OPEN_SALES_ORDERS),
                Map.entry("Which customer orders are not delivered yet?", Type.OPEN_SALES_ORDERS),
                Map.entry("Which customers are overdue?", Type.OVERDUE_RECEIVABLES),
                Map.entry("Who owes us money?", Type.OVERDUE_RECEIVABLES),
                Map.entry("What do we owe suppliers?", Type.OVERDUE_PAYABLES),
                Map.entry("Overdue payables", Type.OVERDUE_PAYABLES),
                Map.entry("Top 5 selling items this month", Type.TOP_SELLING),
                Map.entry("What are our best sellers?", Type.TOP_SELLING),
                Map.entry("POS takings by register today", Type.POS_TAKINGS),
                Map.entry("How much did the tills take yesterday?", Type.POS_TAKINGS),
                Map.entry("Which lots expire soon?", Type.EXPIRING_LOTS),
                Map.entry("Show expired lots", Type.EXPIRING_LOTS),
                Map.entry("Where is serial SN-100234?", Type.SERIAL_LOOKUP),
                Map.entry("IMEI 356789012345678 status", Type.SERIAL_LOOKUP),
                Map.entry("Which production orders are in progress?", Type.PRODUCTION_IN_PROGRESS),
                Map.entry("What's on the shop floor right now?", Type.PRODUCTION_IN_PROGRESS));
        expected.forEach((q, t) -> assertThat(type(q)).as(q).isEqualTo(t));
    }

    @Test
    void leavesHowToReportAndActivityQuestionsToOtherPaths() {
        assertThat(type("How do I check stock on hand?")).isNull();
        assertThat(type("How do I set a reorder point?")).isNull();
        assertThat(type("Where do I register serial numbers?")).isNull();
        assertThat(type("What changed in production this week?")).isNull();
        assertThat(type("Stock value of PET resin")).isNull();
        assertThat(type("When does my subscription expire?")).isNull();
    }

    @Test
    void extractsTheItemThePlaceAndThePeriod() {
        var stock = intent("How much PET resin do we have in the Main warehouse?");
        assertThat(stock.item()).isEqualTo("pet resin");
        assertThat(stock.place()).isEqualTo("main");
        assertThat(intent("stock of blue caps by warehouse").byWarehouse()).isTrue();
        assertThat(intent("What's our stock?").item()).isNull();
        assertThat(intent("Sales last month").periodPhrase()).isEqualTo("last month");
        assertThat(intent("Top 3 best sellers").top()).isEqualTo(3);
        assertThat(intent("Where is serial SN-100234?").serial()).isEqualTo("sn-100234");
        var today = LocalDate.of(2026, 12, 22);
        assertThat(intent("POS takings").period(today).label()).isEqualTo("Today");
        assertThat(intent("What were our sales?").period(today).from()).isEqualTo(LocalDate.of(2026, 12, 1));
    }

    @Test
    void resolvesFollowUpsAgainstThePreviousQuestion() {
        assertThat(AssistantIntents.followUp("and last month?", "What were our sales this month?"))
                .contains("Sales for last month");
        assertThat(AssistantIntents.followUp("what about yesterday?", "POS takings by register today"))
                .contains("POS takings by register for yesterday");
        assertThat(AssistantIntents.followUp("which warehouse?", "How much PET resin do we have?"))
                .contains("Stock on hand of pet resin by warehouse");
        assertThat(AssistantIntents.followUp("what about hdpe granules?", "How much PET resin do we have?"))
                .contains("Stock on hand of hdpe granules");
        assertThat(AssistantIntents.followUp("and in the finished goods warehouse?", "Stock for PET resin"))
                .contains("Stock on hand of pet resin in finished goods warehouse");
        assertThat(AssistantIntents.followUp("thanks", "What were our sales this month?"))
                .isEmpty();
        assertThat(AssistantIntents.followUp("and last month?", "How do I close a period?"))
                .isEmpty();
        for (String canonical : new String[] {
            "Sales for last month",
            "Stock on hand of pet resin by warehouse",
            "Stock on hand of pet resin in finished goods warehouse",
            "POS takings by register for yesterday"
        }) assertThat(intent(canonical)).as(canonical).isNotNull();
        assertThat(intent("Stock on hand of pet resin in finished goods warehouse")
                        .place())
                .isEqualTo("finished goods");
    }
}
