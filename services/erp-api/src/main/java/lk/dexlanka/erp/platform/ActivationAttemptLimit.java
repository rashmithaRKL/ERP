package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;

/**
 * V97 (MB-0g): failed activation-link attempts per client address, the {@link SignInProtection} approach for the public
 * activation routes. {@code app.security.activation.max-failures} (10) invalid, expired, used or revoked tokens from one
 * address within {@code window-minutes} (15) block that address until the oldest failure leaves the window: a request
 * that presents a token that is not usable is then answered with HTTP 429 (problem+json {@code detail}, {@code
 * Retry-After}) instead of {@code ACTIVATION_INVALID}. A token that is valid and eligible is never refused by this
 * limit ({@link AccountActivation}), so an address shared by several people, or forged behind trusted proxies, cannot
 * keep the real administrator from activating. Kept in the database ({@code activation_attempts}), so it holds across
 * restarts and several API processes. The address is the one behind a trusted proxy ({@link
 * RequestCorrelation#clientAddress}).
 *
 * <p>Writes are bounded: a failure is recorded (and rows older than the window are deleted, as {@link
 * SignInProtection} does for {@code sign_in_attempts}) only while the address is under the limit, so the table holds at
 * most {@code max-failures} rows per address; the failure that reaches the limit records one {@code ACTIVATION_BLOCKED}
 * security event ({@link SecurityEvents}), and a request refused while blocked writes nothing. The in-memory
 * {@link ActivationRateLimit} sits in front of both routes and answers 429 before any database access.
 */
@Component
class ActivationAttemptLimit {
    private static final Logger log = LoggerFactory.getLogger(ActivationAttemptLimit.class);

    private final Store s;
    private final SecurityEvents events;
    private final TransactionTemplate tx;
    private final int maxFailures;
    private final Duration window;
    private Supplier<Instant> clock = Instant::now;

    ActivationAttemptLimit(
            Store s,
            SecurityEvents events,
            PlatformTransactionManager transactions,
            @Value("${app.security.activation.max-failures:10}") int maxFailures,
            @Value("${app.security.activation.window-minutes:15}") long windowMinutes) {
        if (maxFailures < 1 || windowMinutes < 1)
            throw new IllegalStateException("app.security.activation limits must be positive");
        this.s = s;
        this.events = events;
        this.tx = new TransactionTemplate(transactions);
        this.maxFailures = maxFailures;
        this.window = Duration.ofMinutes(windowMinutes);
    }

    int maxFailures() {
        return maxFailures;
    }

    Duration window() {
        return window;
    }

    /** How long the request's address stays blocked from now, or {@link Duration#ZERO} while it is under the limit. */
    Duration blockedFor(HttpServletRequest req) {
        Instant now = clock.get();
        var row = s.list(
                        "SELECT count(*) AS failures,min(created_at) AS oldest FROM activation_attempts WHERE ip=? AND created_at>?",
                        address(req),
                        Timestamp.from(now.minus(window)))
                .getFirst();
        if (((Number) row.get("failures")).intValue() < maxFailures) return Duration.ZERO;
        return remaining(now, ((Timestamp) row.get("oldest")).toInstant());
    }

    /** The 429 answer for an address blocked for {@code left} more; writes nothing. */
    ErrorResponseException refusal(Duration left) {
        long minutes = SignInProtection.minutes(left);
        var problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.TOO_MANY_REQUESTS,
                "Too many invalid activation links. Try again in " + minutes
                        + (minutes == 1 ? " minute." : " minutes."));
        var refusal = new ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS, problem, null);
        refusal.getHeaders().set("Retry-After", String.valueOf(Math.max(1, left.toSeconds())));
        return refusal;
    }

    /**
     * Records a failed attempt of the request's address in its own transaction (the activation's transaction has
     * already ended), under a transaction advisory lock per address like {@link SignInProtection#failed}. Nothing is
     * recorded once the address is already at the limit (a concurrent request got there first). The failure that
     * reaches the limit is the one transition into the blocked state and records {@code ACTIVATION_BLOCKED}.
     */
    void failed(HttpServletRequest req) {
        String ip = address(req);
        try {
            Duration blocked = tx.execute(status -> {
                Instant now = clock.get();
                s.db().query("SELECT pg_advisory_xact_lock(hashtext(?))", rs -> {}, "activation:" + ip);
                s.db().update("DELETE FROM activation_attempts WHERE created_at<?", Timestamp.from(now.minus(window)));
                var row = s.list(
                                "SELECT count(*) AS failures,min(created_at) AS oldest FROM activation_attempts WHERE ip=? AND created_at>?",
                                ip,
                                Timestamp.from(now.minus(window)))
                        .getFirst();
                int failures = ((Number) row.get("failures")).intValue();
                if (failures >= maxFailures) return null;
                s.db().update(
                                "INSERT INTO activation_attempts(id,ip,created_at) VALUES(?,?,?)",
                                Store.id(),
                                ip,
                                Timestamp.from(now));
                if (failures + 1 < maxFailures) return null;
                return remaining(now, failures == 0 ? now : ((Timestamp) row.get("oldest")).toInstant());
            });
            if (blocked != null)
                events.record(
                        SecurityEvents.ACTIVATION_BLOCKED,
                        SecurityEvents.Owner.UNKNOWN,
                        AccountActivation.LINK_ACCOUNT,
                        "Address blocked after " + maxFailures + " invalid activation links within "
                                + window.toMinutes() + " min; unusable links are refused for up to "
                                + SignInProtection.minutes(blocked) + " min",
                        req);
        } catch (DataAccessException e) {
            log.warn(
                    "Could not record a failed activation attempt (request id {})",
                    RequestCorrelation.requestId(req),
                    e);
        }
    }

    /** Until the oldest failure in the window leaves it; at least one second. */
    private Duration remaining(Instant now, Instant oldest) {
        Duration left = Duration.between(now, oldest.plus(window));
        return left.isNegative() || left.isZero() ? Duration.ofSeconds(1) : left;
    }

    private static String address(HttpServletRequest req) {
        String ip = req == null ? null : RequestCorrelation.clientAddress(req);
        if (ip == null || ip.isBlank()) return "unknown";
        return ip.length() > 64 ? ip.substring(0, 64) : ip;
    }

    /** Tests only: a controllable clock ({@code null} restores the system clock). */
    void clock(Supplier<Instant> clock) {
        this.clock = clock == null ? Instant::now : clock;
    }
}
