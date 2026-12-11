package lk.dexlanka.erp.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * V70 (EP-1d, supply audit F6): a count line's variance is the counted quantity minus the ledger quantity when the lot
 * was counted ({@code counted_at}), not the balance at posting time. Stock that moves between counting and posting is
 * real movement: it creates no phantom variance, is still flagged as moved, and the variance is applied to the current
 * balance.
 */
@SuppressWarnings("unchecked")
class CountVarianceAtCountTimeTest extends InventoryTestSupport {

    private String countResin(String counted) {
        String id =
                str(counts.start(warehouse, new InventoryCommands.Count(raw, resin, null, false, null), id()), "id");
        String line = str(row("SELECT id FROM stock_count_lines WHERE tenant_id=? AND count_id=?", t, id), "id");
        counts.enter(
                warehouse,
                id,
                new InventoryCommands.CountEntries(List.of(new InventoryCommands.CountEntry(line, bd(counted)))),
                id());
        return id;
    }

    private Map<String, Object> reviewLine(String count) {
        return ((List<Map<String, Object>>) inventory.count(planner, count).get("lines")).getFirst();
    }

    @Test
    void stockIssuedAfterCountingCreatesNoPhantomVariance() {
        // Counted 100 (the ledger also says 100), then 30 kg leave the lot before the count is posted.
        String id = countResin("100");
        post(warehouse, draft(warehouse, "DAMAGE", decrease(resinLot, "30")));
        assertThat(quantity(resinLot)).isEqualByComparingTo("70");
        counts.submit(warehouse, id, id());

        var review = reviewLine(id);
        assertThat(dec(review.get("system_qty"))).isEqualByComparingTo("100");
        assertThat(dec(review.get("variance_qty"))).isZero();
        assertThat(review.get("moved")).isEqualTo(true);

        var posted = counts.post(planner, id, id());
        assertThat(posted.get("adjustment")).isNull(); // before V70: a +30 phantom gain
        assertThat((List<Object>) posted.get("moved")).hasSize(1);
        assertThat(quantity(resinLot)).isEqualByComparingTo("70");
        var stored = row("SELECT * FROM stock_count_lines WHERE tenant_id=? AND count_id=?", t, id);
        assertThat(dec(stored.get("system_qty"))).isEqualByComparingTo("100");
        assertThat(dec(stored.get("variance_qty"))).isZero();
        assertThat(stored.get("moved")).isEqualTo(true);
        assertThat(row("SELECT detail FROM audit_events WHERE tenant_id=? AND action='COUNT_POSTED'", t))
                .containsEntry("detail", "No variances");
    }

    @Test
    void aRealDifferenceIsAppliedToTheCurrentBalance() {
        // Counted 95 against a ledger of 100 (5 kg missing), then 30 kg issued: the 5 kg loss is posted on the 70 left.
        String id = countResin("95");
        post(warehouse, draft(warehouse, "DAMAGE", decrease(resinLot, "30")));
        counts.submit(warehouse, id, id());
        assertThat(dec(reviewLine(id).get("variance_qty"))).isEqualByComparingTo("-5");

        var posted = counts.post(planner, id, id());
        var adjustment = (Map<?, ?>) posted.get("adjustment");
        assertThat(adjustment.get("status")).isEqualTo("POSTED");
        assertThat(quantity(resinLot)).isEqualByComparingTo("65");
        assertThat(dec(row(
                                "SELECT quantity FROM stock_adjustment_lines WHERE tenant_id=? AND adjustment_id=?",
                                t,
                                adjustment.get("id"))
                        .get("quantity")))
                .isEqualByComparingTo("5");
        assertThat(journal(
                        str(
                                row(
                                        "SELECT number FROM stock_adjustments WHERE tenant_id=? AND id=?",
                                        t,
                                        adjustment.get("id")),
                                "number"),
                        "RAW_INVENTORY"))
                .isEqualByComparingTo("-50");
    }

    @Test
    void stockFoundAfterCountingIsNotAVarianceEither() {
        String id = countResin("100");
        post(warehouse, draft(warehouse, "OTHER", increase(resinLot, "20")));
        counts.submit(warehouse, id, id());
        assertThat(dec(reviewLine(id).get("variance_qty"))).isZero();
        assertThat(counts.post(planner, id, id()).get("adjustment")).isNull();
        assertThat(quantity(resinLot)).isEqualByComparingTo("120");
    }

    @Test
    void aShortfallLargerThanWhatIsLeftAfterLaterMovementsIsRefused() {
        // Counted 10 (90 short), then 95 kg issued: only 5 kg is left, the 90 kg shortfall cannot be posted on it.
        String id = countResin("10");
        post(warehouse, draft(warehouse, "DAMAGE", decrease(resinLot, "95")));
        counts.submit(warehouse, id, id());
        assertThatThrownBy(() -> counts.post(planner, id, id()))
                .hasMessageContaining("90 kg short")
                .hasMessageContaining("only 5 kg is left");
        assertThat(row("SELECT status FROM stock_counts WHERE tenant_id=? AND id=?", t, id))
                .containsEntry("status", "REVIEW");
        assertThat(quantity(resinLot)).isEqualByComparingTo("5");
    }

    @Test
    void anUncountedLineStillComparesWithTheLiveBalance() {
        String id =
                str(counts.start(warehouse, new InventoryCommands.Count(raw, resin, null, false, null), id()), "id");
        post(warehouse, draft(warehouse, "DAMAGE", decrease(resinLot, "10")));
        var line = reviewLine(id);
        assertThat(line.get("counted_qty")).isNull();
        assertThat(dec(line.get("system_qty"))).isEqualByComparingTo("90");
        assertThat(line.get("moved")).isEqualTo(true);
    }
}
