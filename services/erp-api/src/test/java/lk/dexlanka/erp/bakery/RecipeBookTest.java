package lk.dexlanka.erp.bakery;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** V125 recipe explosion, where-used and the cycle check, without a database. */
class RecipeBookTest {
    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private static RecipeBook.Recipe recipe(String item, String batch, RecipeBook.Line... lines) {
        return new RecipeBook.Recipe(
                item, "RECIPE", item + "-r", bd(batch), null, bd("400"), bd("200"), null, "", true, List.of(lines));
    }

    private static RecipeBook.Line line(String item, String quantity) {
        return new RecipeBook.Line(item, bd(quantity));
    }

    /** A chocolate cake (4 a batch) on a sponge sub-recipe (per kg) and buttercream, itself on butter and icing sugar. */
    private static final Map<String, RecipeBook.Recipe> BOOK = Map.of(
            "cake",
            recipe("cake", "4", line("sponge", "2.8"), line("cream", "1.2"), line("choc", "0.4")),
            "sponge",
            recipe("sponge", "1", line("flour", "0.25"), line("egg", "5")),
            "cream",
            recipe("cream", "1", line("butter", "0.4"), line("icing", "0.6")),
            "bun",
            recipe("bun", "40", line("flour", "2"), line("fish", "0.9")));

    @Test
    void explosionWalksDownToBoughtIngredients() {
        var needs = RecipeBook.explode(BOOK, "cake", bd("2"));
        // 2 cakes: 1.4 kg sponge (0.35 kg flour, 7 eggs), 0.6 kg buttercream (0.24 butter, 0.36 icing), 0.2 chocolate.
        assertThat(needs).containsOnlyKeys("flour", "egg", "butter", "icing", "choc");
        assertThat(needs.get("flour")).isEqualByComparingTo("0.35");
        assertThat(needs.get("egg")).isEqualByComparingTo("7");
        assertThat(needs.get("butter")).isEqualByComparingTo("0.24");
        assertThat(needs.get("icing")).isEqualByComparingTo("0.36");
        assertThat(needs.get("choc")).isEqualByComparingTo("0.2");
        assertThat(RecipeBook.explode(BOOK, "flour", bd("3"))).containsEntry("flour", bd("3"));
    }

    @Test
    void whereUsedFindsEveryLevelAndCyclesAreRefused() {
        assertThat(RecipeBook.whereUsed(BOOK, Set.of("flour"))).containsExactlyInAnyOrder("sponge", "cake", "bun");
        assertThat(RecipeBook.whereUsed(BOOK, Set.of("butter"))).containsExactlyInAnyOrder("cream", "cake");
        assertThat(RecipeBook.whereUsed(BOOK, Set.of("fish"))).containsExactly("bun");
        // The sponge cannot take the cake that is made from it.
        assertThat(RecipeBook.cycle(BOOK, "sponge", List.of(line("cake", "1")))).isTrue();
        assertThat(RecipeBook.cycle(BOOK, "sponge", List.of(line("flour", "1"))))
                .isFalse();
        assertThat(RecipeBook.cycle(BOOK, "bun", List.of(line("sponge", "1")))).isFalse();
    }

    @Test
    void conversionCostAndRoundingFollowTheBatch() {
        var cake = BOOK.get("cake");
        // (400 + 200) / 4
        assertThat(cake.conversionPerUnit()).isEqualByComparingTo("150");
        assertThat(cake.perUnit(bd("2.8"))).isEqualByComparingTo("0.7");
        assertThat(cake.rounding()).isEqualByComparingTo("4");
        assertThat(MarginEngine.roundPrice(bd("441.2"))).isEqualByComparingTo("445");
        assertThat(MarginEngine.roundPrice(bd("440"))).isEqualByComparingTo("440");
        assertThat(MarginEngine.roundPrice(bd("1001"))).isEqualByComparingTo("1010");
    }

    @Test
    void theShelfLifeCountsTheBakeDay() {
        var baked = LocalDate.of(2026, 12, 25);
        // Bread and short eats sell the day they are baked; not on the 26th.
        assertThat(RecipeBook.lastSellableDay(baked, 1)).isEqualTo(baked);
        assertThat(RecipeBook.lastSellableDay(baked, 0)).isEqualTo(baked);
        assertThat(RecipeBook.lastSellableDay(baked, 3)).isEqualTo(baked.plusDays(2));
        assertThat(RecipeBook.lastSellableDay(baked, null)).isNull();
    }
}
