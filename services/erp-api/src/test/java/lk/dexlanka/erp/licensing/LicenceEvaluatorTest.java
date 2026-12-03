package lk.dexlanka.erp.licensing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import lk.dexlanka.erp.licensing.LicenceEvaluator.Evaluation;
import lk.dexlanka.erp.licensing.LicenceEvaluator.Inputs;
import lk.dexlanka.erp.licensing.LicenceEvaluator.State;
import org.junit.jupiter.api.Test;

/** Every state transition at its exact boundary, with explicit instants (the service injects a {@code Clock}). */
class LicenceEvaluatorTest {
    static final Instant INSTALLED = Instant.parse("2026-01-01T00:00:00Z");
    static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    static final Instant EXPIRES = Instant.parse("2026-12-01T00:00:00Z");
    static final Duration TOLERANCE = Duration.ofMinutes(10);
    static final Duration SECOND = Duration.ofSeconds(1);

    static Licence licence(int graceDays) {
        return new Licence(
                "LIC-1",
                "Licensee",
                null,
                "plant",
                null,
                null,
                "STANDARD",
                List.of(),
                10,
                FROM,
                FROM,
                EXPIRES,
                graceDays,
                null);
    }

    static Evaluation at(Licence licence, Instant now) {
        return LicenceEvaluator.evaluate(new Inputs(licence, null, null, INSTALLED, now, true), now, 14, TOLERANCE);
    }

    @Test
    void validUntilExpiryThenGraceThenExpiredReadOnly() {
        var l = licence(14);
        Instant graceEnd = EXPIRES.plus(Duration.ofDays(14));
        assertThat(at(l, FROM).state()).isEqualTo(State.VALID);
        assertThat(at(l, EXPIRES.minus(SECOND)).state()).isEqualTo(State.VALID);
        assertThat(at(l, EXPIRES.minus(SECOND)).readOnly()).isFalse();
        assertThat(at(l, EXPIRES).state()).isEqualTo(State.GRACE);
        assertThat(at(l, EXPIRES).readOnly()).isFalse();
        assertThat(at(l, EXPIRES).graceDaysLeft()).isEqualTo(14);
        assertThat(at(l, graceEnd.minus(SECOND)).state()).isEqualTo(State.GRACE);
        assertThat(at(l, graceEnd.minus(SECOND)).graceDaysLeft()).isZero();
        assertThat(at(l, graceEnd).state()).isEqualTo(State.EXPIRED);
        assertThat(at(l, graceEnd).readOnly()).isTrue();
        assertThat(at(l, graceEnd).graceEndsAt()).isEqualTo(graceEnd);
    }

    @Test
    void zeroGraceDaysGoesStraightToReadOnly() {
        var l = licence(0);
        assertThat(at(l, EXPIRES.minus(SECOND)).state()).isEqualTo(State.VALID);
        assertThat(at(l, EXPIRES).state()).isEqualTo(State.EXPIRED);
        assertThat(at(l, EXPIRES).readOnly()).isTrue();
    }

    @Test
    void administratorsAreWarnedFromThirtyDaysBeforeExpiry() {
        var l = licence(14);
        Instant warnFrom = EXPIRES.minus(Duration.ofDays(30));
        assertThat(at(l, warnFrom.minus(SECOND)).expiringSoon()).isFalse();
        assertThat(at(l, warnFrom).expiringSoon()).isTrue();
        assertThat(at(l, warnFrom).daysLeft()).isEqualTo(30);
        assertThat(at(l, EXPIRES.minus(Duration.ofHours(5))).daysLeft()).isZero();
        assertThat(at(l, EXPIRES).expiringSoon()).isFalse(); // in GRACE: a different banner
    }

    @Test
    void withoutALicenceTheEvaluationPeriodAllowsWritesThenTheWorkspaceIsReadOnly() {
        Instant end = INSTALLED.plus(Duration.ofDays(14));
        var during = LicenceEvaluator.evaluate(
                new Inputs(null, null, null, INSTALLED, INSTALLED, true), end.minus(SECOND), 14, TOLERANCE);
        assertThat(during.state()).isEqualTo(State.EVALUATION);
        assertThat(during.readOnly()).isFalse();
        assertThat(during.evaluationDaysLeft()).isZero();
        assertThat(during.evaluationEndsAt()).isEqualTo(end);
        var after =
                LicenceEvaluator.evaluate(new Inputs(null, null, null, INSTALLED, INSTALLED, true), end, 14, TOLERANCE);
        assertThat(after.state()).isEqualTo(State.MISSING);
        assertThat(after.readOnly()).isTrue();
        var invalid = LicenceEvaluator.evaluate(
                new Inputs(
                        null,
                        new LicenceException(LicenceException.BAD_SIGNATURE, "x"),
                        null,
                        INSTALLED,
                        INSTALLED,
                        true),
                end,
                14,
                TOLERANCE);
        assertThat(invalid.state()).isEqualTo(State.INVALID);
        assertThat(invalid.readOnly()).isTrue();
        var invalidDuringEvaluation = LicenceEvaluator.evaluate(
                new Inputs(
                        null,
                        new LicenceException(LicenceException.BAD_SIGNATURE, "x"),
                        null,
                        INSTALLED,
                        INSTALLED,
                        true),
                end.minus(SECOND),
                14,
                TOLERANCE);
        assertThat(invalidDuringEvaluation.state()).isEqualTo(State.EVALUATION);
        assertThat(invalidDuringEvaluation.readOnly()).isFalse();
    }

    @Test
    void enforcementOffIsNeverReadOnly() {
        Instant late = EXPIRES.plus(Duration.ofDays(400));
        var demo = LicenceEvaluator.evaluate(
                new Inputs(null, null, null, INSTALLED, INSTALLED, false), late, 14, TOLERANCE);
        assertThat(demo.state()).isEqualTo(State.DEMO);
        assertThat(demo.readOnly()).isFalse();
        var expired = LicenceEvaluator.evaluate(
                new Inputs(licence(14), null, null, INSTALLED, INSTALLED, false), late, 14, TOLERANCE);
        assertThat(expired.state()).isEqualTo(State.EXPIRED);
        assertThat(expired.readOnly()).isFalse();
    }

    @Test
    void aRevocationStartsTheGracePeriodAtTheRevocationTime() {
        Instant revoked = Instant.parse("2026-06-01T00:00:00Z");
        var inputs = new Inputs(licence(14), null, revoked, INSTALLED, INSTALLED, true);
        var before = LicenceEvaluator.evaluate(inputs, revoked.minus(SECOND), 14, TOLERANCE);
        assertThat(before.state()).isEqualTo(State.VALID);
        var grace = LicenceEvaluator.evaluate(inputs, revoked, 14, TOLERANCE);
        assertThat(grace.state()).isEqualTo(State.GRACE);
        assertThat(grace.revoked()).isTrue();
        assertThat(grace.endsAt()).isEqualTo(revoked);
        var readOnly = LicenceEvaluator.evaluate(inputs, revoked.plus(Duration.ofDays(14)), 14, TOLERANCE);
        assertThat(readOnly.state()).isEqualTo(State.EXPIRED);
        assertThat(readOnly.readOnly()).isTrue();
        // A revocation dated after the expiry changes nothing.
        var late = new Inputs(licence(14), null, EXPIRES.plus(Duration.ofDays(1)), INSTALLED, INSTALLED, true);
        assertThat(LicenceEvaluator.evaluate(late, EXPIRES.minus(SECOND), 14, TOLERANCE)
                        .revoked())
                .isFalse();
    }

    @Test
    void aClockSetBackUsesTheLatestTrustedTimeAndIsFlagged() {
        var l = licence(14);
        Instant trusted = EXPIRES.plus(Duration.ofDays(20)); // expired + grace over at the trusted time
        Instant rolledBack = EXPIRES.minus(Duration.ofDays(60));
        var e = LicenceEvaluator.evaluate(
                new Inputs(l, null, null, INSTALLED, trusted, true), rolledBack, 14, TOLERANCE);
        assertThat(e.effectiveNow()).isEqualTo(trusted);
        assertThat(e.state()).isEqualTo(State.EXPIRED);
        assertThat(e.clockBehind()).isTrue();
        assertThat(e.clockBehindBy()).isEqualTo(Duration.between(rolledBack, trusted));
        // Small skew within the tolerance is not a rollback (and still never moves time back).
        var skew = LicenceEvaluator.evaluate(
                new Inputs(l, null, null, INSTALLED, FROM.plus(Duration.ofMinutes(5)), true), FROM, 14, TOLERANCE);
        assertThat(skew.clockBehind()).isFalse();
        assertThat(skew.effectiveNow()).isEqualTo(FROM.plus(Duration.ofMinutes(5)));
        var edge = LicenceEvaluator.evaluate(
                new Inputs(l, null, null, INSTALLED, FROM.plus(TOLERANCE).plus(SECOND), true), FROM, 14, TOLERANCE);
        assertThat(edge.clockBehind()).isTrue();
    }
}
