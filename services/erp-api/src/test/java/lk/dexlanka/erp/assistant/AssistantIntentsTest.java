package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lk.dexlanka.erp.assistant.AssistantIntents.Intent;
import lk.dexlanka.erp.assistant.AssistantIntents.Type;
import org.junit.jupiter.api.Test;

/** Intent detection and follow-ups, without a database. */
class AssistantIntentsTest {
    private static Intent intent(String question) {
        return AssistantIntents.detect(AssistantScope.normalize(question)).orElse(null);
    }

    private static Optional<String> followUp(String question, String context) {
        return AssistantIntents.followUp(
                question, context, List.of("Finished goods warehouse", "Packaging store", "Raw material warehouse"));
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
    void readsSinglishAndTanglishWithoutTreatingFillerWordsAsItems() {
        for (String question : new String[] {
            "mage stock keeyada?", "api gawa stock kiyada thiyenne?", "stock evvalavu irukku?", "mata stock eka denna"
        }) {
            var stock = intent(question);
            assertThat(stock.type()).as(question).isEqualTo(Type.STOCK_ON_HAND);
            assertThat(stock.item()).as(question).isNull();
        }
        for (String question : new String[] {
            "PET resin keeyada thiyenne?", "apita PET resin kiyada thiyenawada?", "PET resin evvalavu irukku sollu"
        }) assertThat(intent(question).item()).as(question).isEqualTo("pet resin");
        assertThat(type("ada wikunum keeyada")).isEqualTo(Type.SALES_TOTAL);
        assertThat(type("stock add karanne kohomada")).isNull();
        assertThat(intent("PET resin kohe thiyenawada?").byWarehouse()).isTrue();
        assertThat(type("vat keeyada")).isNull();
        assertThat(type("is Saman on leave")).isNull();
    }

    @Test
    void asksAboutWarehousesRatherThanAnItemCalledWarehouse() {
        for (String question : new String[] {"staok levles for wharehouse", "wharehouse stok"}) {
            var stock = intent(question);
            assertThat(stock.item()).as(question).isNull();
            assertThat(stock.byWarehouse()).as(question).isTrue();
        }
        assertThat(intent("raw material warehouse stock").place()).isEqualTo("raw material");
        var held = intent("Which warehouse has PET resin?");
        assertThat(held.item()).isEqualTo("pet resin");
        assertThat(held.byWarehouse()).isTrue();
    }

    @Test
    void switchesTheWarehouseOfAFollowUp() {
        String raw = "Stock on hand of pet resin in raw material warehouse";
        assertThat(followUp("and in the other warehouse?", raw))
                .contains("Stock on hand of pet resin in other than raw material warehouse");
        assertThat(followUp("what about the packaging store?", raw))
                .contains("Stock on hand of pet resin in packaging warehouse");
        assertThat(followUp("what about finished goods?", raw))
                .contains("Stock on hand of pet resin in finished goods warehouse");
        assertThat(followUp("what about all warehouses?", raw)).contains("Stock on hand of pet resin");
        assertThat(followUp("which warehouse?", raw)).contains("Stock on hand of pet resin by warehouse");
        assertThat(intent("Stock on hand of pet resin in other than raw material warehouse")
                        .place())
                .isEqualTo("other than raw material");
    }

    @Test
    void resolvesFollowUpsAgainstThePreviousQuestion() {
        assertThat(followUp("and last month?", "What were our sales this month?"))
                .contains("Sales for last month");
        assertThat(followUp("what about yesterday?", "POS takings by register today"))
                .contains("POS takings by register for yesterday");
        assertThat(followUp("which warehouse?", "How much PET resin do we have?"))
                .contains("Stock on hand of pet resin by warehouse");
        assertThat(followUp("what about hdpe granules?", "How much PET resin do we have?"))
                .contains("Stock on hand of hdpe granules");
        assertThat(followUp("and in the finished goods warehouse?", "Stock for PET resin"))
                .contains("Stock on hand of pet resin in finished goods warehouse");
        assertThat(followUp("thanks", "What were our sales this month?")).isEmpty();
        assertThat(followUp("and last month?", "How do I close a period?")).isEmpty();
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
