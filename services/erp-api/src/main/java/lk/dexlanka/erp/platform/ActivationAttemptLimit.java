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
 * address within {@code window-minutes} (15) refuse that address's further activation requests, valid tokens included,
 * with HTTP 429 (problem+json {@code detail}, {@code Retry-After}) until the oldest failure leaves the window. Kept in
 * the database ({@code activation_attempts}), so it holds across restarts and several API processes. The address is
 * the one behind a trusted proxy ({@link RequestCorrelation#clientAddress}). A refused request is recorded as
 * {@code ACTIVATION_BLOCKED} ({@link SecurityEvents}).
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

    /** 429 while the request's address has {@link #maxFailures()} failures inside the window. */
    void check(HttpServletRequest req) {
        String ip = address(req);
        Instant now = clock.get();
        var rows = s.list(
                "SELECT count(*) AS failures,min(created_at) AS oldest FROM activation_attempts WHERE ip=? AND created_at>?",
                ip,
                Timestamp.from(now.minus(window)));
        var row = rows.getFirst();
        if (((Number) row.get("failures")).intValue() < maxFailures) return;
        Instant oldest = ((Timestamp) row.get("oldest")).toInstant();
        Duration left = Duration.between(now, oldest.plus(window));
        if (left.isNegative() || left.isZero()) left = Duration.ofSeconds(1);
        long minutes = SignInProtection.minutes(left);
        events.record(
                SecurityEvents.ACTIVATION_BLOCKED,
                SecurityEvents.Owner.UNKNOWN,
                AccountActivation.LINK_ACCOUNT,
                "Refused after repeated invalid activation links; retry in " + minutes + " min",
                req);
        var problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.TOO_MANY_REQUESTS,
                "Too many invalid activation links. Try again in " + minutes
                        + (minutes == 1 ? " minute." : " minutes."));
        var refusal = new ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS, problem, null);
        refusal.getHeaders().set("Retry-After", String.valueOf(Math.max(1, left.toSeconds())));
        throw refusal;
    }

    /**
     * Records a failed attempt of the request's address in its own transaction (the activation's transaction has
     * already ended), under a transaction advisory lock per address like {@link SignInProtection#failed}.
     */
    void failed(HttpServletRequest req) {
        String ip = address(req);
        try {
            tx.executeWithoutResult(status -> {
                Instant now = clock.get();
                s.db().query("SELECT pg_advisory_xact_lock(hashtext(?))", rs -> {}, "activation:" + ip);
                s.db().update("DELETE FROM activation_attempts WHERE created_at<?", Timestamp.from(now.minus(window)));
                s.db().update(
                                "INSERT INTO activation_attempts(id,ip,created_at) VALUES(?,?,?)",
                                Store.id(),
                                ip,
                                Timestamp.from(now));
            });
        } catch (DataAccessException e) {
            log.warn(
                    "Could not record a failed activation attempt (request id {})",
                    RequestCorrelation.requestId(req),
                    e);
        }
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
