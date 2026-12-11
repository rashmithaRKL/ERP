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
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * EP-1b: the per-account sign-in lockout, kept in the database so it holds across API restarts and several API
 * processes. {@code app.security.sign-in.max-failures} (5) wrong passwords for one sign-in name within {@code
 * window-minutes} (15), from any client address, lock that name for {@code lock-minutes} (15); while it is locked
 * every attempt is refused with HTTP 429 before the password is checked (even the right one), and the lock lifts by
 * itself when the time is up. A successful password sign-in clears the name's failures.
 *
 * <p>Names that match no account lock exactly like real ones, so neither the answer nor its timing tells whether an
 * account exists. The per-address limit ({@link LoginRateLimit}) still applies on top. Each failure is recorded as a
 * {@code SIGN_IN_FAILED} security event; reaching the limit as {@code ACCOUNT_LOCKED}; a refused attempt while locked
 * as {@code SIGN_IN_BLOCKED} ({@link SecurityEvents}).
 */
@Component
public class SignInProtection {
    private static final Logger log = LoggerFactory.getLogger(SignInProtection.class);

    private final Store s;
    private final SecurityEvents events;
    private final TransactionTemplate tx;
    private final int maxFailures;
    private final Duration window;
    private final Duration lock;
    private Supplier<Instant> clock = Instant::now;

    SignInProtection(
            Store s,
            SecurityEvents events,
            PlatformTransactionManager transactions,
            @Value("${app.security.sign-in.max-failures:5}") int maxFailures,
            @Value("${app.security.sign-in.window-minutes:15}") long windowMinutes,
            @Value("${app.security.sign-in.lock-minutes:15}") long lockMinutes) {
        if (maxFailures < 1 || windowMinutes < 1 || lockMinutes < 1)
            throw new IllegalStateException("app.security.sign-in limits must be positive");
        this.s = s;
        this.events = events;
        this.tx = new TransactionTemplate(transactions);
        this.maxFailures = maxFailures;
        this.window = Duration.ofMinutes(windowMinutes);
        this.lock = Duration.ofMinutes(lockMinutes);
    }

    public int maxFailures() {
        return maxFailures;
    }

    public Duration window() {
        return window;
    }

    public Duration lockDuration() {
        return lock;
    }

    /** How long {@code entered} stays locked from now, or {@link Duration#ZERO} when it is not locked. */
    public Duration lockedFor(String entered) {
        String account = SecurityEvents.account(entered);
        if (account == null) return Duration.ZERO;
        Instant now = clock.get();
        var rows = s.list("SELECT locked_until FROM sign_in_lockouts WHERE account=?", account);
        if (rows.isEmpty()) return Duration.ZERO;
        Instant until = ((Timestamp) rows.getFirst().get("locked_until")).toInstant();
        return until.isAfter(now) ? Duration.between(now, until) : Duration.ZERO;
    }

    /** An attempt refused because the name is locked: recorded as {@code SIGN_IN_BLOCKED}. */
    public void blocked(String entered, Duration left, HttpServletRequest req) {
        events.record(
                SecurityEvents.SIGN_IN_BLOCKED,
                entered,
                "Refused while locked; unlocks in " + minutes(left) + " min",
                req);
    }

    /**
     * A wrong password (or a sign-in name that matches no active account) for {@code entered}: records the failure and
     * the {@code SIGN_IN_FAILED} event, and locks the name once it has {@link #maxFailures()} failures inside the window.
     * Returns how long the name is locked from now ({@link Duration#ZERO} when it is not).
     */
    public Duration failed(String entered, HttpServletRequest req) {
        String account = SecurityEvents.account(entered);
        if (account == null) return Duration.ZERO;
        String ip = RequestCorrelation.clientAddress(req);
        if (ip != null && ip.length() > 64) ip = ip.substring(0, 64);
        String address = ip;
        SecurityEvents.Owner owner;
        try {
            owner = events.owner(account);
        } catch (DataAccessException e) {
            owner = SecurityEvents.Owner.UNKNOWN;
        }
        String reason = switch (owner.kind()) {
            case "UNKNOWN" -> "No account with this sign-in name";
            default -> owner.active() ? "Wrong password" : "Account deactivated";
        };
        events.record(SecurityEvents.SIGN_IN_FAILED, owner, account, reason, req);
        try {
            Integer lockedFailures = tx.execute(status -> {
                Instant now = clock.get();
                // One account's failures are counted under a transaction advisory lock, so two concurrent failures
                // cannot both stop one short of the limit.
                s.db().query("SELECT pg_advisory_xact_lock(hashtext(?))", rs -> {}, "sign-in:" + account);
                s.db().update("DELETE FROM sign_in_attempts WHERE created_at<?", Timestamp.from(now.minus(window)));
                s.db().update(
                                "INSERT INTO sign_in_attempts(id,account,ip,created_at) VALUES(?,?,?,?)",
                                Store.id(),
                                account,
                                address,
                                Timestamp.from(now));
                int failures = s.db().queryForObject(
                                "SELECT COUNT(*) FROM sign_in_attempts WHERE account=? AND created_at>?",
                                Integer.class,
                                account,
                                Timestamp.from(now.minus(window)));
                if (failures < maxFailures) return null;
                s.db().update("""
                                INSERT INTO sign_in_lockouts(account,failures,locked_at,locked_until) VALUES(?,?,?,?)
                                ON CONFLICT (account) DO UPDATE
                                SET failures=EXCLUDED.failures,locked_at=EXCLUDED.locked_at,locked_until=EXCLUDED.locked_until""", account, failures, Timestamp.from(now), Timestamp.from(now.plus(lock)));
                return failures;
            });
            if (lockedFailures == null) return Duration.ZERO;
            events.record(
                    SecurityEvents.ACCOUNT_LOCKED,
                    owner,
                    account,
                    lockedFailures + " failed sign-ins within " + window.toMinutes() + " min; locked for "
                            + lock.toMinutes() + " min",
                    req);
            return lock;
        } catch (DataAccessException e) {
            log.warn("Could not record a failed sign-in (request id {})", RequestCorrelation.requestId(req), e);
            return Duration.ZERO;
        }
    }

    /** A correct password for {@code entered}: its earlier failures no longer count. */
    public void succeeded(String entered) {
        String account = SecurityEvents.account(entered);
        if (account == null) return;
        try {
            s.db().update("DELETE FROM sign_in_attempts WHERE account=?", account);
            s.db().update(
                            "DELETE FROM sign_in_lockouts WHERE account=? AND locked_until<=?",
                            account,
                            Timestamp.from(clock.get()));
        } catch (DataAccessException e) {
            log.warn("Could not clear failed sign-ins", e);
        }
    }

    /** Whole minutes, rounded up, at least one. */
    static long minutes(Duration d) {
        return Math.max(1, (d.toSeconds() + 59) / 60);
    }

    /** Tests only: a controllable clock ({@code null} restores the system clock). */
    void clock(Supplier<Instant> clock) {
        this.clock = clock == null ? Instant::now : clock;
    }
}
