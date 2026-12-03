package lk.dexlanka.erp.backup;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Which scheduled backups to keep (V35): the newest backup of each of the {@code keepDaily} most recent days that have
 * one, plus the newest backup of each of the {@code keepWeekly} most recent ISO weeks that have one, plus always the
 * newest backup overall. Days and weeks are counted among the backups that exist, not back from today, so a stretch of
 * failed nights never empties the folder. Only backups with this label are considered (pre-upgrade, pre-restore and
 * manual backups are never deleted automatically), and only verified backups count towards a slot.
 */
public final class Retention {
    private Retention() {}

    /** One backup on disk as retention sees it. */
    public record Entry(String name, Instant createdAt, boolean verified) {}

    /** The decision: names to keep and names to delete (disjoint, covering every input). */
    public record Plan(List<String> keep, List<String> delete) {}

    public static Plan plan(List<Entry> backups, int keepDaily, int keepWeekly, ZoneId zone) {
        if (keepDaily < 1 || keepDaily > 3650) throw new BackupException("Keep between 1 and 3650 daily backups");
        if (keepWeekly < 0 || keepWeekly > 520) throw new BackupException("Keep between 0 and 520 weekly backups");
        var sorted = new ArrayList<>(backups);
        sorted.sort(Comparator.comparing(Entry::createdAt)
                .thenComparing(Entry::name)
                .reversed());
        Set<String> keep = new LinkedHashSet<>();
        // Unverified backups never fill a slot and are never deleted here: an administrator looks at them.
        sorted.stream().filter(e -> !e.verified()).forEach(e -> keep.add(e.name()));
        var verified = sorted.stream().filter(Entry::verified).toList();
        if (!verified.isEmpty()) keep.add(verified.getFirst().name());
        var days = new LinkedHashMap<LocalDate, String>();
        var weeks = new LinkedHashMap<String, String>();
        for (var e : verified) {
            LocalDate day = e.createdAt().atZone(zone).toLocalDate();
            days.putIfAbsent(day, e.name());
            String week = day.get(IsoFields.WEEK_BASED_YEAR) + "-W" + day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
            weeks.putIfAbsent(week, e.name());
        }
        days.values().stream().limit(keepDaily).forEach(keep::add);
        weeks.values().stream().limit(keepWeekly).forEach(keep::add);
        var keepList = new ArrayList<String>();
        var deleteList = new ArrayList<String>();
        for (var e : sorted) (keep.contains(e.name()) ? keepList : deleteList).add(e.name());
        return new Plan(keepList, deleteList);
    }
}
