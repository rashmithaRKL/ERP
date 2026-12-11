package lk.dexlanka.erp.admin;

import java.time.LocalDate;
import lk.dexlanka.erp.platform.Actor;

/**
 * EP-1c: the reconciliation gate of {@link PeriodService#close}, implemented by the accounting period-close checklist
 * (package {@code accounting}, so that {@code admin} does not depend on it). It runs inside the close command, after the
 * tenant lock and the period-order rules, and refuses the close (HTTP 409) while a blocking check fails and no approved
 * override covers the failing checks.
 */
public interface PeriodCloseGuard {
    /**
     * The outcome of a close that may go ahead.
     *
     * @param overrideId the approved override that was used, or null when every blocking check passed
     * @param note text appended to the {@code PERIOD_CLOSED} audit detail (empty when there is nothing to add)
     */
    record Outcome(String overrideId, String note) {
        public static final Outcome CLEAN = new Outcome(null, "");
    }

    /** Throws (409) when the period ending {@code end} must not close; otherwise records any override it used. */
    Outcome beforeClose(Actor a, LocalDate end);
}
