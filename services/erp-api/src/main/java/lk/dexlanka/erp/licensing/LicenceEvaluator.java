package lk.dexlanka.erp.licensing;

import java.time.Duration;
import java.time.Instant;

/**
 * The licence state machine, a pure function of the installed licence, its revocation, the evaluation start, the latest
 * trusted time and the current system time (so every boundary is testable with a fixed clock):
 *
 * <pre>
 *   VALID ──expiresAt (or revocation)──▶ GRACE ──+graceDays──▶ EXPIRED (read-only)
 *   no / invalid licence: EVALUATION ──+evaluation days──▶ MISSING / INVALID (read-only)
 *   enforcement off and no valid licence: DEMO (never read-only)
 * </pre>
 *
 * Boundaries are half-open: at exactly {@code expiresAt} the licence is in GRACE, at exactly {@code expiresAt +
 * graceDays} it is EXPIRED. <b>Clock integrity:</b> time is {@code max(system clock, latest trusted time)}, so setting the
 * clock back never extends a licence; a clock more than the tolerance behind the trusted time is flagged for
 * administrators (it never blocks data access).
 */
final class LicenceEvaluator {
    /** Administrators are warned from this many days before expiry. */
    static final int WARNING_DAYS = 30;

    enum State {
        VALID,
        GRACE,
        EXPIRED,
        EVALUATION,
        MISSING,
        INVALID,
        DEMO
    }

    /**
     * @param licence the verified current licence, or null
     * @param problem why the stored licence is not usable (signature, binding…), or null
     * @param revokedAt when the current licence was revoked by the online service, or null
     */
    record Inputs(
            Licence licence,
            LicenceException problem,
            Instant revokedAt,
            Instant evaluationStartedAt,
            Instant latestTrustedAt,
            boolean enforce) {}

    /**
     * @param effectiveNow max(system time, latest trusted time): the time every rule uses
     * @param endsAt when the licence stopped / stops being VALID (expiry or revocation), null without a licence
     * @param graceEndsAt when the workspace becomes read-only, null without a licence
     * @param daysLeft whole days until {@code endsAt} (0 when less than a day or past)
     * @param graceDaysLeft whole days until {@code graceEndsAt} while in GRACE
     * @param evaluationEndsAt end of the evaluation period
     * @param clockBehind the system clock is behind the latest trusted time by more than the tolerance
     */
    record Evaluation(
            State state,
            boolean readOnly,
            Instant effectiveNow,
            Instant endsAt,
            Instant graceEndsAt,
            long daysLeft,
            long graceDaysLeft,
            Instant evaluationEndsAt,
            long evaluationDaysLeft,
            boolean expiringSoon,
            boolean revoked,
            boolean clockBehind,
            Duration clockBehindBy) {}

    private LicenceEvaluator() {}

    static Evaluation evaluate(Inputs in, Instant systemNow, int evaluationDays, Duration tolerance) {
        Instant trusted = in.latestTrustedAt() == null ? systemNow : in.latestTrustedAt();
        Instant now = systemNow.isBefore(trusted) ? trusted : systemNow;
        boolean clockBehind = systemNow.isBefore(trusted.minus(tolerance));
        Duration behind = clockBehind ? Duration.between(systemNow, trusted) : Duration.ZERO;
        Instant evaluationEnds = in.evaluationStartedAt().plus(Duration.ofDays(evaluationDays));
        long evaluationLeft = days(now, evaluationEnds);

        Licence l = in.licence();
        if (l != null) {
            boolean revoked = in.revokedAt() != null && in.revokedAt().isBefore(l.expiresAt());
            Instant ends = revoked ? in.revokedAt() : l.expiresAt();
            Instant graceEnds = ends.plus(Duration.ofDays(l.graceDays()));
            State state;
            if (now.isBefore(l.validFrom())) state = State.INVALID; // cannot be installed; only a tampered history
            else if (now.isBefore(ends)) state = State.VALID;
            else if (now.isBefore(graceEnds)) state = State.GRACE;
            else state = State.EXPIRED;
            boolean soon = state == State.VALID
                    && !now.plus(Duration.ofDays(WARNING_DAYS)).isBefore(ends);
            boolean readOnly = in.enforce() && (state == State.EXPIRED || state == State.INVALID);
            return new Evaluation(
                    state,
                    readOnly,
                    now,
                    ends,
                    graceEnds,
                    days(now, ends),
                    state == State.GRACE ? days(now, graceEnds) : 0,
                    evaluationEnds,
                    evaluationLeft,
                    soon,
                    revoked,
                    clockBehind,
                    behind);
        }
        State state;
        if (!in.enforce()) state = State.DEMO;
        else if (now.isBefore(evaluationEnds)) state = State.EVALUATION;
        else state = in.problem() != null ? State.INVALID : State.MISSING;
        return new Evaluation(
                state,
                state == State.MISSING || state == State.INVALID,
                now,
                null,
                null,
                0,
                0,
                evaluationEnds,
                evaluationLeft,
                false,
                false,
                clockBehind,
                behind);
    }

    /** Whole days from {@code now} until {@code end}, never negative. */
    static long days(Instant now, Instant end) {
        return now.isBefore(end) ? Duration.between(now, end).toDays() : 0;
    }
}
