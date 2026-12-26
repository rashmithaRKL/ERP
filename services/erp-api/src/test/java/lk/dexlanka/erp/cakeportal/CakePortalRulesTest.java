package lk.dexlanka.erp.cakeportal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/**
 * V131 rules of the cake order page without a database: the server's price of a cake from the owner's list, the deposit,
 * the pickup date and time rules (notice, days ahead, opening days and hours, the slot grid, two hours from now), the
 * per-address limiter and the signed form ticket.
 */
class CakePortalRulesTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    static JsonNode json(String text) throws Exception {
        return JSON.readTree(text);
    }

    static final String OPTIONS = """
            {"sizes":[{"code":"1kg","label":" 1 kg ","price":5200},{"code":"2KG","label":"2 kg","price":"9900.5"}],
             "shapes":[{"code":"ROUND","label":"Round","extra":0},{"code":"HEART","label":"Heart","extra":500}],
             "fillings":[],
             "icings":[{"code":"PINK","label":"Pink","extra":300,"colour":"#F4A7B9"}]}""";

    // ------------------------------------------------------------------ prices

    @Test
    void theOptionsAreStoredInACanonicalForm() throws Exception {
        var n = CakePricing.normalize(json(OPTIONS));
        assertThat(n.get("sizes").get(0).get("code").asText()).isEqualTo("1KG");
        assertThat(n.get("sizes").get(0).get("label").asText()).isEqualTo("1 kg");
        assertThat(n.get("sizes").get(1).get("price").decimalValue()).isEqualByComparingTo("9900.50");
        assertThat(n.get("icings").get(0).get("colour").asText()).isEqualTo("#f4a7b9");
        assertThat(n.get("flavours").isArray()).isTrue();
        assertThat(n.get("flavours")).isEmpty();

        assertThatThrownBy(() -> CakePricing.normalize(json("{\"sizes\":[]}")))
                .hasMessageContaining("at least one size");
        assertThatThrownBy(() -> CakePricing.normalize(json("{\"shapes\":[]}")))
                .hasMessageContaining("at least one size");
        assertThatThrownBy(
                        () -> CakePricing.normalize(json("{\"sizes\":[{\"code\":\"A\",\"label\":\"A\",\"price\":0}]}")))
                .hasMessageContaining("above zero");
        assertThatThrownBy(
                        () -> CakePricing.normalize(
                                json(
                                        "{\"sizes\":[{\"code\":\"A\",\"label\":\"A\",\"price\":1},{\"code\":\"a\",\"label\":\"B\",\"price\":2}]}")))
                .hasMessageContaining("used twice");
        assertThatThrownBy(
                        () -> CakePricing.normalize(
                                json(
                                        "{\"sizes\":[{\"code\":\"A\",\"label\":\"A\",\"price\":1}],\"shapes\":[{\"code\":\"S\",\"label\":\"S\",\"extra\":-1}]}")))
                .hasMessageContaining("between zero");
        assertThatThrownBy(() ->
                        CakePricing.normalize(json("{\"sizes\":[{\"code\":\"A\",\"label\":\"A\",\"price\":1.005}]}")))
                .hasMessageContaining("Enter the price");
        assertThatThrownBy(
                        () -> CakePricing.normalize(
                                json(
                                        "{\"sizes\":[{\"code\":\"A\",\"label\":\"A\",\"price\":1}],\"icings\":[{\"code\":\"I\",\"label\":\"I\",\"extra\":0,\"colour\":\"red\"}]}")))
                .hasMessageContaining("#rrggbb");
    }

    @Test
    void aSizeNamesHowMuchOfTheLinkedItemTheBakePlanCounts() throws Exception {
        var options = CakePricing.normalize(json("""
                {"sizes":[{"code":"1KG","label":"1 kg","price":5200},
                          {"code":"2KG","label":"2 kg","price":9900,"quantity":"2.000"},
                          {"code":"3KG","label":"3 kg","price":14000,"quantity":1.5}]}"""));
        assertThat(options.get("sizes").get(0).has("quantity")).isFalse();
        assertThat(options.get("sizes").get(1).get("quantity").decimalValue()).isEqualByComparingTo("2");
        var choice = (java.util.function.Function<String, CakePricing.Quote>) size -> CakePricing.quote(
                options, new CakePricing.Choice(size, null, null, null, null, ""), BigDecimal.ZERO, 40);
        assertThat(choice.apply("1KG").quantity()).isEqualByComparingTo("1");
        assertThat(choice.apply("2KG").quantity()).isEqualByComparingTo("2");
        assertThat(choice.apply("3KG").toMap().get("quantity")).isEqualTo(new BigDecimal("1.5"));
        // The customer's page never sees it.
        assertThat(CakePricing.forCustomer(options).toString()).doesNotContain("quantity");
        assertThat(options.toString()).contains("quantity");
        for (String bad : List.of("0", "-1", "1001", "1.2345", "\"two\""))
            assertThatThrownBy(() -> CakePricing.normalize(json(
                            "{\"sizes\":[{\"code\":\"A\",\"label\":\"A\",\"price\":1,\"quantity\":" + bad + "}]}")))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("quantity of A");
    }

    @Test
    void theServerPricesTheCakeFromTheOwnersList() throws Exception {
        var options = CakePricing.normalize(json(OPTIONS));
        var q = CakePricing.quote(
                options,
                new CakePricing.Choice("2kg", "HEART", null, null, "PINK", "Happy birthday"),
                new BigDecimal("250"),
                40);
        assertThat(q.total()).isEqualByComparingTo("10950.50"); // 9,900.50 + 500 + 300 + 250
        assertThat(q.message()).isEqualByComparingTo("250.00");
        assertThat(q.parts()).extracting(CakePricing.Part::code).containsExactly("2KG", "HEART", "PINK");
        assertThat(q.label("icings")).isEqualTo("Pink");
        assertThat(q.toMap()).containsKeys("parts", "message_price", "total");

        // No message, no message price; a group without choices takes none.
        var plain = CakePricing.quote(
                options, new CakePricing.Choice("1KG", "ROUND", null, null, "PINK", "  "), new BigDecimal("250"), 40);
        assertThat(plain.total()).isEqualByComparingTo("5500.00");
        assertThat(plain.message()).isEqualByComparingTo("0.00");

        assertThatThrownBy(() -> CakePricing.quote(
                        options, new CakePricing.Choice("3KG", "ROUND", null, null, "PINK", null), BigDecimal.ZERO, 40))
                .hasMessageContaining("not on the price list");
        assertThatThrownBy(() -> CakePricing.quote(
                        options, new CakePricing.Choice("1KG", null, null, null, "PINK", null), BigDecimal.ZERO, 40))
                .hasMessageContaining("Choose the shape");
        assertThatThrownBy(() -> CakePricing.quote(
                        options,
                        new CakePricing.Choice("1KG", "ROUND", "VANILLA", null, "PINK", null),
                        BigDecimal.ZERO,
                        40))
                .hasMessageContaining("no flavours");
        // The limit counts characters as people see them (Sinhala and emoji included).
        String forty = "ශ".repeat(40);
        assertThat(CakePricing.quote(
                                options,
                                new CakePricing.Choice("1KG", "ROUND", null, null, "PINK", forty),
                                BigDecimal.ZERO,
                                40)
                        .total())
                .isEqualByComparingTo("5500.00");
        assertThatThrownBy(() -> CakePricing.quote(
                        options,
                        new CakePricing.Choice("1KG", "ROUND", null, null, "PINK", forty + "!"),
                        BigDecimal.ZERO,
                        40))
                .hasMessageContaining("at most 40");
        assertThatThrownBy(() -> CakePricing.quote(
                        options, new CakePricing.Choice("1KG", "ROUND", null, null, "PINK", "Hi"), BigDecimal.ZERO, 0))
                .hasMessageContaining("does not write messages");
    }

    @Test
    void theDepositIsAShareOrAFixedAmountNeverMoreThanThePrice() {
        assertThat(CakePricing.deposit(new BigDecimal("5500.00"), "PERCENT", new BigDecimal("50"), null))
                .isEqualByComparingTo("2750.00");
        assertThat(CakePricing.deposit(new BigDecimal("1000.01"), "PERCENT", new BigDecimal("50"), null))
                .isEqualByComparingTo("500.01"); // half up
        assertThat(CakePricing.deposit(
                        new BigDecimal("5500.00"), "FIXED", new BigDecimal("50"), new BigDecimal("2000")))
                .isEqualByComparingTo("2000.00");
        assertThat(CakePricing.deposit(
                        new BigDecimal("1500.00"), "FIXED", new BigDecimal("50"), new BigDecimal("2000")))
                .isEqualByComparingTo("1500.00");
        assertThat(CakePricing.deposit(new BigDecimal("1.50"), "PERCENT", new BigDecimal("10"), null))
                .isEqualByComparingTo("1.00");
    }

    // ------------------------------------------------------------------ dates

    /** Open Monday to Saturday 08:00–19:00, 30-minute slots, 2 days' notice, 30 days ahead. */
    static final CakeDates.Rules RULES =
            new CakeDates.Rules(2, 30, "123456", LocalTime.of(8, 0), LocalTime.of(19, 0), 30);

    @Test
    void pickupTimesFollowTheNoticeTheOpeningDaysAndTheSlotGrid() {
        // Wednesday 10:15.
        LocalDateTime now = LocalDateTime.of(2027, 1, 6, 10, 15);
        LocalDate friday = LocalDate.of(2027, 1, 8);
        assertThat(CakeDates.refusal(RULES, null, now, friday.atTime(16, 0))).isNull();
        assertThat(CakeDates.refusal(RULES, null, now, LocalDate.of(2027, 1, 7).atTime(16, 0)))
                .contains("2 days notice");
        // The product's own lead time wins over the shop's.
        assertThat(CakeDates.refusal(RULES, 7, now, friday.atTime(16, 0))).contains("7 days notice");
        assertThat(CakeDates.refusal(RULES, 0, now, now.toLocalDate().atTime(12, 30)))
                .isNull();
        assertThat(CakeDates.refusal(RULES, 0, now, now.toLocalDate().atTime(12, 0)))
                .contains("at least 2 hours");
        assertThat(CakeDates.refusal(RULES, null, now, LocalDate.of(2027, 1, 10).atTime(10, 0)))
                .contains("closed"); // Sunday
        assertThat(CakeDates.refusal(RULES, null, now, friday.atTime(7, 30))).contains("between 08:00 and 19:00");
        assertThat(CakeDates.refusal(RULES, null, now, friday.atTime(19, 30))).contains("between");
        assertThat(CakeDates.refusal(RULES, null, now, friday.atTime(16, 10))).contains("pickup times shown");
        assertThat(CakeDates.refusal(
                        RULES, null, now, now.toLocalDate().plusDays(31).atTime(10, 0)))
                .contains("up to 30 days ahead");

        // Saturday the 9th is the earliest for a 3-day cake; Monday the 11th for a 4-day one (Sunday closed).
        assertThat(CakeDates.earliest(RULES, 3, now)).isEqualTo(LocalDate.of(2027, 1, 9));
        assertThat(CakeDates.earliest(RULES, 4, now)).isEqualTo(LocalDate.of(2027, 1, 11));
        assertThat(CakeDates.earliest(RULES, 60, now)).isNull();
        // Today's slots start two hours from now.
        assertThat(CakeDates.slots(RULES, now.toLocalDate(), now)).first().isEqualTo("12:30");
        assertThat(CakeDates.slots(RULES, friday, now)).hasSize(23).first().isEqualTo("08:00");
    }

    // ------------------------------------------------------------------ spam guard

    @Test
    void theLimiterCountsPerAddressInASlidingWindow() {
        var limiter = new PublicCakePortal.Limiter(3, 60_000);
        for (int i = 0; i < 3; i++) limiter.admit("10.0.0.1", 1_000 + i);
        assertThatThrownBy(() -> limiter.admit("10.0.0.1", 2_000))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Too many requests");
        // Another address has its own count; the first is admitted again once the window has passed.
        limiter.admit("10.0.0.2", 2_000);
        limiter.admit("10.0.0.1", 61_000);
    }

    @Test
    void aFormTicketIsSignedForItsShopAndMustBeSecondsToHoursOld() {
        var links = new CakePortalLinks("", "wvsQ/FZxy1sI83sLd8ZoPkhndb/a3U6Wr15qBCdKCrk=", "https://erp.example/");
        long issued = 1_800_000_000_000L;
        String ticket = links.ticket("shop-a", issued);
        assertThat(links.validTicket("shop-a", ticket, issued + 5_000, 4)).isTrue();
        assertThat(links.validTicket("shop-a", ticket, issued + 1_000, 4)).isFalse(); // faster than a person
        assertThat(links.validTicket("shop-a", ticket, issued + 3 * 3_600_000L, 4))
                .isFalse(); // stale
        assertThat(links.validTicket("shop-b", ticket, issued + 5_000, 4)).isFalse(); // another shop's
        assertThat(links.validTicket("shop-a", (issued - 60_000) + ticket.substring(ticket.indexOf('.')), issued, 4))
                .isFalse(); // back-dated by hand
        assertThat(links.validTicket("shop-a", "nonsense", issued, 4)).isFalse();
        assertThat(links.validTicket("shop-a", null, issued, 4)).isFalse();

        // Links: tokens are URL-safe, per request and per share-link version; the base has no trailing slash.
        assertThat(links.statusToken("r1")).matches(CakePortalLinks.TOKEN).isNotEqualTo(links.statusToken("r2"));
        assertThat(links.shareToken("shop-a", 1)).isNotEqualTo(links.shareToken("shop-a", 2));
        assertThat(links.statusUrl("r1")).startsWith("https://erp.example/cake-order#");
        assertThat(links.slugUrl("choice-of-collection")).isEqualTo("https://erp.example/order/choice-of-collection");
    }
}
