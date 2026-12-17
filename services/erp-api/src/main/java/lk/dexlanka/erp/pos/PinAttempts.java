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
 * per approver and requester within {@value #WINDOW_MINUTES} minutes, and at most {@value #MAX_APPROVER_FAILURES} per
 * approver across all requesters. Past either limit, attempts (even with the right PIN) are refused with HTTP 429 until
 * the oldest counted failure leaves the window, so one till user's wrong PINs lock the manager out only for that user
 * until the overall ceiling is reached. A correct PIN clears the failures of that requester with that approver; a newly
 * set PIN or an administrator's unlock clears all of the approver's failures. The failures are rows of {@code
 * pos_pin_attempts}, so the limits hold across restarts and are shared by every API process.
 *
 * <p>A wrong PIN rolls the approval request back (403), so its failure is recorded after that transaction has ended,
 * in its own transaction, under a transaction advisory lock per approver (as {@code SignInProtection} does for
 * sign-ins). Each recorded failure writes a {@code POS_PIN_FAILED} security event for the approver's account; the
 * failure that reaches a limit also writes one {@code POS_PIN_LOCKED}. Nothing is recorded past a limit, so a refused
 * request writes nothing and the table holds at most {@value #MAX_APPROVER_FAILURES} rows per approver. The PIN is
 * never stored or logged.
 */
@Component
class PinAttempts {
    /** Wrong PINs per approver and requester within the window. */
    static final int MAX_FAILURES = 5;
    /** Wrong PINs per approver within the window, across all requesters. */
    static final int MAX_APPROVER_FAILURES = 20;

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

    /**
     * 429 while {@code requesterId} has {@link #MAX_FAILURES} failed attempts with the approver inside the window, or
     * the approver has {@link #MAX_APPROVER_FAILURES} across all requesters; writes nothing.
     */
    void check(String tenant, String approverId, String requesterId) {
        Instant now = clock.get();
        var row = window(tenant, approverId, requesterId, now);
        Instant until = null;
        if (((Number) row.get("pair_failures")).intValue() >= MAX_FAILURES)
            until = ((Timestamp) row.get("pair_oldest")).toInstant();
        if (((Number) row.get("failures")).intValue() >= MAX_APPROVER_FAILURES) {
            Instant all = ((Timestamp) row.get("oldest")).toInstant();
            if (until == null || all.isAfter(until)) until = all;
        }
        if (until == null) return;
        long minutes = minutes(remaining(now, until));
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
        Runnable record = () -> record(owner, registerId, requester.id(), requester.name(), detail, req);
        if (TransactionSynchronizationManager.isSynchronizationActive())
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    record.run();
                }
            });
        else record.run();
    }

    private void record(
            Actor owner,
            String registerId,
            String requesterId,
            String requesterName,
            String detail,
            HttpServletRequest req) {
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
                var row = window(owner.tenant(), owner.id(), requesterId, now);
                int pair = ((Number) row.get("pair_failures")).intValue();
                int failures = ((Number) row.get("failures")).intValue();
                if (pair >= MAX_FAILURES || failures >= MAX_APPROVER_FAILURES) return;
                s.db().update(
                                "INSERT INTO pos_pin_attempts(id,tenant_id,approver_id,register_id,requested_by,created_at) VALUES(?,?,?,?,?,?)",
                                Store.id(),
                                owner.tenant(),
                                owner.id(),
                                registerId,
                                requesterId,
                                Timestamp.from(now));
                events.record(SecurityEvents.POS_PIN_FAILED, owner, detail, req);
                if (failures + 1 >= MAX_APPROVER_FAILURES) {
                    Instant oldest = failures == 0 ? now : ((Timestamp) row.get("oldest")).toInstant();
                    events.record(
                            SecurityEvents.POS_PIN_LOCKED,
                            owner,
                            "Supervisor approvals locked for every requester after " + MAX_APPROVER_FAILURES
                                    + " wrong PINs within " + WINDOW_MINUTES + " min; refused for up to "
                                    + minutes(remaining(now, oldest)) + " min",
                            req);
                } else if (pair + 1 >= MAX_FAILURES) {
                    Instant oldest = pair == 0 ? now : ((Timestamp) row.get("pair_oldest")).toInstant();
                    events.record(
                            SecurityEvents.POS_PIN_LOCKED,
                            owner,
                            "Supervisor approvals locked for requests by " + requesterName + " after " + MAX_FAILURES
                                    + " wrong PINs within " + WINDOW_MINUTES + " min; refused for up to "
                                    + minutes(remaining(now, oldest)) + " min",
                            req);
                }
            });
        } catch (DataAccessException | TransactionException e) {
            log.warn(
                    "Could not record a wrong supervisor PIN (request id {})",
                    RequestCorrelation.currentRequestId(),
                    e);
        }
    }

    /** A correct PIN clears the failures of that requester with the approver, in the caller's transaction. */
    void succeeded(String tenant, String approverId, String requesterId) {
        s.db().update(
                        "DELETE FROM pos_pin_attempts WHERE tenant_id=? AND approver_id=? AND requested_by=?",
                        tenant,
                        approverId,
                        requesterId);
    }

    /**
     * A newly set PIN or an administrator's unlock clears all of the approver's failures, in the caller's transaction;
     * returns how many were still inside the window. No advisory lock: the caller holds the tenant row lock, which a
     * failure being recorded needs too (its foreign key), so waiting for the approver's lock here could deadlock. A
     * failure recorded right after the clear simply counts afresh.
     */
    int clear(String tenant, String approverId) {
        int inWindow = s.db().update(
                        "DELETE FROM pos_pin_attempts WHERE tenant_id=? AND approver_id=? AND created_at>?",
                        tenant,
                        approverId,
                        Timestamp.from(clock.get().minus(WINDOW)));
        s.db().update("DELETE FROM pos_pin_attempts WHERE tenant_id=? AND approver_id=?", tenant, approverId);
        return inWindow;
    }

    private Map<String, Object> window(String tenant, String approverId, String requesterId, Instant now) {
        return s.list("""
                        SELECT count(*) AS failures,min(created_at) AS oldest,
                               count(*) FILTER (WHERE requested_by=?) AS pair_failures,
                               min(created_at) FILTER (WHERE requested_by=?) AS pair_oldest
                        FROM pos_pin_attempts WHERE tenant_id=? AND approver_id=? AND created_at>?""", requesterId, requesterId, tenant, approverId, Timestamp.from(now.minus(WINDOW)))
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
