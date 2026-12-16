package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.str;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.function.Supplier;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.RequestCorrelation;
import lk.dexlanka.erp.platform.SecurityEvents;
import lk.dexlanka.erp.platform.Store;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Attempt limiting for supervisor PINs (V84, kept in the database since V99): at most {@value #MAX_FAILURES} wrong PINs
 * per approver within {@value #WINDOW_MINUTES} minutes; further attempts (even with the right PIN) are refused with
 * HTTP 429 until the oldest failure leaves the window. A correct PIN clears the approver's failures. The failures are
 * rows of {@code pos_pin_attempts}, so the limit holds across restarts and is shared by every API process.
 *
 * <p>A wrong PIN rolls the approval request back (403), so its failure is recorded after that transaction has ended,
 * in its own transaction, under a transaction advisory lock per approver (as {@code SignInProtection} does for
 * sign-ins). Each recorded failure writes a {@code POS_PIN_FAILED} security event for the approver's account; the
 * failure that reaches the limit also writes one {@code POS_PIN_LOCKED}. Nothing is recorded while the approver is
 * already at the limit, so a refused request writes nothing and the table holds at most {@value #MAX_FAILURES} rows per
 * approver. The PIN is never stored or logged.
 */
@Component
class PinAttempts {
    static final int MAX_FAILURES = 5;
    static final long WINDOW_MINUTES = 15;
    private static final Duration WINDOW = Duration.ofMinutes(WINDOW_MINUTES);
    private static final Logger log = LoggerFactory.getLogger(PinAttempts.class);

    private final Store s;
    private final SecurityEvents events;
    private final TransactionTemplate separate;
    private Supplier<Instant> clock = Instant::now;

    PinAttempts(Store s, SecurityEvents events, PlatformTransactionManager transactions) {
        this.s = s;
        this.events = events;
        this.separate = new TransactionTemplate(transactions);
        this.separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 429 while the approver has {@link #MAX_FAILURES} failed attempts inside the window; writes nothing. */
    void check(String tenant, String approverId) {
        Instant now = clock.get();
        var row = window(tenant, approverId, now);
        if (((Number) row.get("failures")).intValue() < MAX_FAILURES) return;
        long minutes = minutes(remaining(now, ((Timestamp) row.get("oldest")).toInstant()));
        throw new ResponseStatusException(
                HttpStatus.TOO_MANY_REQUESTS,
                "Too many incorrect supervisor PINs for this approver. Try again in " + minutes
                        + (minutes == 1 ? " minute." : " minutes."));
    }

    /**
     * Counts a wrong PIN of {@code approver} (a {@code users} row with id, name, email and role) entered for {@code
     * requester} on {@code register}. Recorded when the caller's transaction ends (it rolls back with the refusal), or
     * at once outside a transaction.
     */
    void failed(Actor requester, Map<String, Object> approver, Map<String, Object> register, String action) {
        HttpServletRequest req = RequestCorrelation.current();
        var owner = new Actor(
                str(approver, "id"),
                requester.tenant(),
                str(approver, "email"),
                str(approver, "name"),
                str(approver, "role"));
        String registerId = str(register, "id");
        String detail = "Supervisor PIN not accepted for " + PosOverrideService.label(action) + " on register "
                + register.get("code") + ", requested by " + requester.name();
        Runnable record = () -> record(owner, registerId, requester.id(), detail, req);
        if (TransactionSynchronizationManager.isSynchronizationActive())
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    record.run();
                }
            });
        else record.run();
    }

    private void record(Actor owner, String registerId, String requesterId, String detail, HttpServletRequest req) {
        try {
            separate.executeWithoutResult(status -> {
                Instant now = clock.get();
                s.db().query(
                                "SELECT pg_advisory_xact_lock(hashtext(?))",
                                rs -> {},
                                "pos-pin:" + owner.tenant() + ":" + owner.id());
                s.db().update(
                                "DELETE FROM pos_pin_attempts WHERE tenant_id=? AND approver_id=? AND created_at<=?",
                                owner.tenant(),
                                owner.id(),
                                Timestamp.from(now.minus(WINDOW)));
                var row = window(owner.tenant(), owner.id(), now);
                int failures = ((Number) row.get("failures")).intValue();
                if (failures >= MAX_FAILURES) return;
                s.db().update(
                                "INSERT INTO pos_pin_attempts(id,tenant_id,approver_id,register_id,requested_by,created_at) VALUES(?,?,?,?,?,?)",
                                Store.id(),
                                owner.tenant(),
                                owner.id(),
                                registerId,
                                requesterId,
                                Timestamp.from(now));
                events.record(SecurityEvents.POS_PIN_FAILED, owner, detail, req);
                if (failures + 1 < MAX_FAILURES) return;
                Instant oldest = failures == 0 ? now : ((Timestamp) row.get("oldest")).toInstant();
                events.record(
                        SecurityEvents.POS_PIN_LOCKED,
                        owner,
                        "Supervisor approvals locked after " + MAX_FAILURES + " wrong PINs within " + WINDOW_MINUTES
                                + " min; refused for up to " + minutes(remaining(now, oldest)) + " min",
                        req);
            });
        } catch (DataAccessException | TransactionException e) {
            log.warn(
                    "Could not record a wrong supervisor PIN (request id {})",
                    RequestCorrelation.currentRequestId(),
                    e);
        }
    }

    /** A correct PIN (or a newly set PIN) clears the approver's failures, in the caller's transaction. */
    void succeeded(String tenant, String approverId) {
        s.db().update("DELETE FROM pos_pin_attempts WHERE tenant_id=? AND approver_id=?", tenant, approverId);
    }

    private Map<String, Object> window(String tenant, String approverId, Instant now) {
        return s.list(
                        "SELECT count(*) AS failures,min(created_at) AS oldest FROM pos_pin_attempts WHERE tenant_id=? AND approver_id=? AND created_at>?",
                        tenant,
                        approverId,
                        Timestamp.from(now.minus(WINDOW)))
                .getFirst();
    }

    /** Until the oldest failure in the window leaves it; at least one second. */
    private static Duration remaining(Instant now, Instant oldest) {
        Duration left = Duration.between(now, oldest.plus(WINDOW));
        return left.isNegative() || left.isZero() ? Duration.ofSeconds(1) : left;
    }

    private static long minutes(Duration left) {
        return Math.max(1, (left.toSeconds() + 59) / 60);
    }

    /** Tests only: a controllable clock ({@code null} restores the system clock). */
    void clock(Supplier<Instant> clock) {
        this.clock = clock == null ? Instant::now : clock;
    }
}
