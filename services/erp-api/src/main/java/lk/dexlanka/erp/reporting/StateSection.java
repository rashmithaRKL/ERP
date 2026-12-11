package lk.dexlanka.erp.reporting;

import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import lk.dexlanka.erp.platform.Actor;

/**
 * One top-level key of the {@code /api/state} snapshot.
 *
 * @param key JSON key; must be unique across all contributors (checked at startup)
 * @param order position of the key in the JSON object (ascending); see the table in the backend README
 * @param visibility which actors receive the key at all (the key is omitted otherwise)
 * @param loader produces the value; runs inside the snapshot's read-only REPEATABLE READ transaction
 * @param cap EP-1e: the most rows a capped list section returns ({@code 0} = not capped). The loader of a capped section
 *     reads {@code cap + 1} rows; {@link StateQuery} keeps the first {@code cap} and reports in the {@code truncated}
 *     map whether there were more.
 */
public record StateSection(
        String key, int order, Predicate<Actor> visibility, Function<StateRequest, Object> loader, int cap) {

    /** The row cap of the master-data and document lists in {@code /api/state}. */
    public static final int CAP = 250;

    /** Loader of a capped list section: reads at most {@code limit} rows (the cap plus one). */
    @FunctionalInterface
    public interface CappedLoader {
        List<?> load(StateRequest request, int limit);
    }

    public StateSection(String key, int order, Predicate<Actor> visibility, Function<StateRequest, Object> loader) {
        this(key, order, visibility, loader, 0);
    }

    /** A section every signed-in role receives. */
    public static StateSection of(String key, int order, Function<StateRequest, Object> loader) {
        return new StateSection(key, order, actor -> true, loader);
    }

    /**
     * EP-1e: a list section of at most {@code cap} rows that every signed-in role receives; the snapshot reports
     * {@code truncated.<key>}.
     */
    public static StateSection capped(String key, int order, int cap, CappedLoader loader) {
        if (cap < 1) throw new IllegalArgumentException("A capped state section needs a positive cap: " + key);
        return new StateSection(key, order, actor -> true, r -> loader.load(r, cap + 1), cap);
    }

    /** Restricts the section to actors whose role is exactly one of {@code roles} (ADMIN is not implied). */
    public StateSection visibleToRoles(String... roles) {
        var allowed = Set.of(roles);
        return new StateSection(key, order, actor -> allowed.contains(actor.role()), loader, cap);
    }

    boolean isVisibleTo(Actor actor) {
        return visibility.test(actor);
    }
}
