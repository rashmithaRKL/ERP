package lk.dexlanka.erp.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** V35: which scheduled backups retention keeps (newest per day for N days, newest per ISO week for M weeks). */
class RetentionTest {
    static final ZoneId COLOMBO = ZoneId.of("Asia/Colombo");

    /** A verified daily backup at 01:30 Colombo time on {@code day}. */
    static Retention.Entry at(LocalDate day) {
        return at(day, "01:30");
    }

    static Retention.Entry at(LocalDate day, String time) {
        Instant i = day.atTime(java.time.LocalTime.parse(time)).atZone(COLOMBO).toInstant();
        return new Retention.Entry("b-" + day + "-" + time.replace(":", ""), i, true);
    }

    static List<Retention.Entry> nightly(LocalDate last, int nights) {
        var out = new ArrayList<Retention.Entry>();
        for (int i = 0; i < nights; i++) out.add(at(last.minusDays(i)));
        return out;
    }

    @Test
    void keepsTheLastNDaysAndOneBackupPerWeekForMWeeks() {
        LocalDate last = LocalDate.of(2026, 12, 3); // a Thursday
        var plan = Retention.plan(nightly(last, 60), 7, 4, COLOMBO);
        // 7 daily (Nov 27 – Dec 3) + newest of each of the 4 most recent ISO weeks (Dec 3, Nov 29, Nov 22, Nov 15).
        assertThat(plan.keep())
                .containsExactlyInAnyOrder(
                        "b-2026-12-03-0130",
                        "b-2026-12-02-0130",
                        "b-2026-12-01-0130",
                        "b-2026-11-30-0130",
                        "b-2026-11-29-0130",
                        "b-2026-11-28-0130",
                        "b-2026-11-27-0130",
                        "b-2026-11-22-0130",
                        "b-2026-11-15-0130");
        assertThat(plan.delete()).hasSize(60 - 9);
        assertThat(plan.keep()).doesNotContainAnyElementsOf(plan.delete());
    }

    @Test
    void severalBackupsOnOneDayKeepOnlyTheNewestOfThatDay() {
        LocalDate d = LocalDate.of(2026, 12, 3);
        var plan = Retention.plan(List.of(at(d, "01:30"), at(d, "13:00"), at(d.minusDays(1))), 2, 0, COLOMBO);
        assertThat(plan.keep()).containsExactly("b-2026-12-03-1300", "b-2026-12-02-0130");
        assertThat(plan.delete()).containsExactly("b-2026-12-03-0130");
    }

    @Test
    void daysAreCountedInTheServerZoneNotUtc() {
        // 00:10 and 23:50 Colombo on the same local day are different UTC days (Colombo is UTC+5:30).
        LocalDate d = LocalDate.of(2026, 12, 3);
        var plan = Retention.plan(List.of(at(d, "23:50"), at(d, "00:10")), 2, 0, COLOMBO);
        assertThat(plan.keep()).containsExactly("b-2026-12-03-2350");
        assertThat(plan.delete()).containsExactly("b-2026-12-03-0010");
        // In UTC the same two backups fall on two days, so both fill a daily slot.
        assertThat(Retention.plan(List.of(at(d, "23:50"), at(d, "00:10")), 2, 0, ZoneId.of("UTC"))
                        .keep())
                .hasSize(2);
    }

    @Test
    void gapsDoNotEmptyTheFolderSlotsCountExistingBackups() {
        // Backups stopped a month ago: the last 3 that exist are still kept.
        LocalDate last = LocalDate.of(2026, 11, 1);
        var plan = Retention.plan(nightly(last, 10), 3, 0, COLOMBO);
        assertThat(plan.keep()).containsExactly("b-2026-11-01-0130", "b-2026-10-31-0130", "b-2026-10-30-0130");
    }

    @Test
    void unverifiedBackupsAreNeverDeletedAndNeverFillASlot() {
        LocalDate d = LocalDate.of(2026, 12, 3);
        var unverified =
                new Retention.Entry("broken", d.atTime(2, 0).atZone(COLOMBO).toInstant(), false);
        var entries = new ArrayList<>(nightly(d, 5));
        entries.add(unverified);
        var plan = Retention.plan(entries, 2, 0, COLOMBO);
        assertThat(plan.keep())
                .contains("broken", "b-2026-12-03-0130", "b-2026-12-02-0130")
                .hasSize(3);
        assertThat(plan.delete()).hasSize(3);
    }

    @Test
    void theNewestBackupIsAlwaysKeptAndEmptyInputIsFine() {
        assertThat(Retention.plan(List.of(), 7, 4, COLOMBO).keep()).isEmpty();
        var one = Retention.plan(List.of(at(LocalDate.of(2026, 1, 1))), 1, 0, COLOMBO);
        assertThat(one.keep()).hasSize(1);
        assertThat(one.delete()).isEmpty();
    }

    @Test
    void settingsAreBounded() {
        assertThatThrownBy(() -> Retention.plan(List.of(), 0, 4, COLOMBO)).hasMessageContaining("daily");
        assertThatThrownBy(() -> Retention.plan(List.of(), 7, -1, COLOMBO)).hasMessageContaining("weekly");
    }
}
