package lk.dexlanka.erp.inventory;

import static lk.dexlanka.erp.concurrency.Race.statuses;
import static lk.dexlanka.erp.concurrency.Race.times;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lk.dexlanka.erp.concurrency.Books;
import lk.dexlanka.erp.concurrency.Race;
import org.junit.jupiter.api.Test;

/**
 * MB-27g: stock adjustments and transfers posted several times at once over HTTP, with the same and with different
 * {@code Idempotency-Key}s. A document posts once (one set of stock movements and entries, the same as posting it
 * alone), two documents that together need more than the lot holds cannot both post, and no balance goes negative.
 */
class InventoryConcurrencyRetryTest extends InventoryTestSupport {
    static final String API = "/api/inventory";

    String statusOf(String table, String id) {
        return str(row("SELECT status FROM " + table + " WHERE tenant_id=? AND id=?", t, id), "status");
    }

    void booksAreClean() {
        Books.assertBalanced(s, t);
        assertThat(Books.repeated(s, "stock_adjustments", "number", t)).isZero();
        assertThat(Books.repeated(s, "stock_transfers", "number", t)).isZero();
    }

    @Test
    void anAdjustmentPostRetriedOrRacedPostsOnce() throws Exception {
        String control = draft(warehouse, "DAMAGE", decrease(resinLot, "2"));
        var before = Books.of(s, t);
        command(warehouse, API + "/adjustments/" + control + "/post", null).andExpect(status().isOk());
        assertThat(statusOf("stock_adjustments", control)).isEqualTo("POSTED");
        var once = Books.of(s, t).since(before).postings();
        assertThat(once.stockMoves()).isEqualTo(1);
        assertThat(once.entries()).isPositive();

        // One key, three calls at once: one posting.
        String retried = draft(warehouse, "DAMAGE", decrease(resinLot, "2"));
        String key = id();
        before = Books.of(s, t);
        var replies = Race.together(
                s, t, times(3, () -> command(warehouse, API + "/adjustments/" + retried + "/post", null, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        assertThat(Books.of(s, t).since(before))
                .isEqualTo(new Books(once.entries(), once.lines(), once.debits(), once.stockMoves(), 1));

        // The same draft posted by two people at once with their own keys: one posts, one is refused.
        String raced = draft(warehouse, "DAMAGE", decrease(resinLot, "2"));
        before = Books.of(s, t);
        replies = Race.together(
                s,
                t,
                () -> command(warehouse, API + "/adjustments/" + raced + "/post", null, id()),
                () -> command(planner, API + "/adjustments/" + raced + "/post", null, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(Books.of(s, t).since(before).postings()).isEqualTo(once);
        assertThat(quantity(resinLot)).isEqualByComparingTo("94");

        // Two write-offs that together need more than the lot holds: one posts, nothing goes negative.
        String a = draft(warehouse, "DAMAGE", decrease(resinLot, "60"));
        String b = draft(planner, "DAMAGE", decrease(resinLot, "60"));
        replies = Race.together(
                s,
                t,
                () -> command(warehouse, API + "/adjustments/" + a + "/post", null, id()),
                () -> command(planner, API + "/adjustments/" + b + "/post", null, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(quantity(resinLot)).isEqualByComparingTo("34");
        booksAreClean();
    }

    @Test
    void aTransferPostRetriedOrRacedMovesTheStockOnce() throws Exception {
        String store = newWarehouse("Packaging store", "PKG", "RAW");
        String control = transferDraft(warehouse, raw, store, resinLot, "10");
        var before = Books.of(s, t);
        command(warehouse, API + "/transfers/" + control + "/post", null).andExpect(status().isOk());
        var once = Books.of(s, t).since(before).postings();
        assertThat(once.stockMoves()).isEqualTo(2);

        String retried = transferDraft(warehouse, raw, store, resinLot, "10");
        String key = id();
        before = Books.of(s, t);
        var replies = Race.together(
                s, t, times(3, () -> command(warehouse, API + "/transfers/" + retried + "/post", null, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        assertThat(Books.of(s, t).since(before))
                .isEqualTo(new Books(once.entries(), once.lines(), once.debits(), once.stockMoves(), 1));
        assertThat(statusOf("stock_transfers", retried)).isEqualTo("POSTED");

        String raced = transferDraft(warehouse, raw, store, resinLot, "10");
        before = Books.of(s, t);
        replies = Race.together(
                s,
                t,
                () -> command(warehouse, API + "/transfers/" + raced + "/post", null, id()),
                () -> command(planner, API + "/transfers/" + raced + "/post", null, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(Books.of(s, t).since(before).postings()).isEqualTo(once);
        assertThat(quantity(resinLot)).isEqualByComparingTo("70");

        // Two transfers of 40 from the 70 left, posted at once: one moves, the lot never goes below zero.
        String a = transferDraft(warehouse, raw, store, resinLot, "40");
        String b = transferDraft(planner, raw, store, resinLot, "40");
        replies = Race.together(
                s,
                t,
                () -> command(warehouse, API + "/transfers/" + a + "/post", null, id()),
                () -> command(planner, API + "/transfers/" + b + "/post", null, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(quantity(resinLot)).isEqualByComparingTo("30");
        assertThat(decimal(
                        "SELECT COALESCE(SUM(b.quantity),0) FROM stock_balances b JOIN lots l ON l.tenant_id=b.tenant_id AND l.id=b.lot_id WHERE b.tenant_id=? AND l.item_id=?",
                        t,
                        resin))
                .isEqualByComparingTo("100");
        booksAreClean();
    }
}
