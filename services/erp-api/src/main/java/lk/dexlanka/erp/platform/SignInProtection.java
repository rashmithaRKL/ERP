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
 *
 * <p>V114 (MB-0i): the platform operator's sign-in name is never locked, so a stranger who knows it cannot lock
 * DexLanka out. Its failures are counted per client address instead ({@code platform_operator_sign_in_failures}, 24
 * hours): after {@code app.operator.sign-in.free-failures} (3) failures an address waits 1 minute after its last
 * failure, then 2, 4, 8 ... up to {@code max-delay-minutes} (60) before the operator password is checked from it again
 * (the same 429 {@code ACCOUNT_LOCKED} answer and {@code Retry-After}). Under a distributed attack (more than {@code
 * global-failures-per-hour}, 30, operator failures from all addresses within an hour) every address waits after its
 * first failure. An address with no failures, the operator's own, is never delayed by others; a correct password
 * clears only its own address's failures.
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
    private final PlatformAudit audit;
    private final int operatorFree;
    private final long operatorMaxDelayMinutes;
    private final int operatorGlobalPerHour;
    private Supplier<Instant> clock = Instant::now;

    /** How long failed operator passwords are remembered per address. */
    static final Duration OPERATOR_WINDOW = Duration.ofHours(24);

    SignInProtection(
            Store s,
            SecurityEvents events,
            PlatformAudit audit,
            PlatformTransactionManager transactions,
            @Value("${app.security.sign-in.max-failures:5}") int maxFailures,
            @Value("${app.security.sign-in.window-minutes:15}") long windowMinutes,
            @Value("${app.security.sign-in.lock-minutes:15}") long lockMinutes,
            @Value("${app.operator.sign-in.free-failures:3}") int operatorFree,
            @Value("${app.operator.sign-in.max-delay-minutes:60}") long operatorMaxDelayMinutes,
            @Value("${app.operator.sign-in.global-failures-per-hour:30}") int operatorGlobalPerHour) {
        if (maxFailures < 1 || windowMinutes < 1 || lockMinutes < 1)
            throw new IllegalStateException("app.security.sign-in limits must be positive");
        if (operatorFree < 1 || operatorMaxDelayMinutes < 1 || operatorGlobalPerHour < 1)
            throw new IllegalStateException("app.operator.sign-in limits must be positive");
        this.s = s;
        this.events = events;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
        this.maxFailures = maxFailures;
        this.window = Duration.ofMinutes(windowMinutes);
        this.lock = Duration.ofMinutes(lockMinutes);
        this.operatorFree = operatorFree;
        this.operatorMaxDelayMinutes = operatorMaxDelayMinutes;
        this.operatorGlobalPerHour = operatorGlobalPerHour;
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
        if (operator(account)) return operatorDelay(address(RequestCorrelation.current()));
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
        if (operator(account)) return operatorFailed(account, req);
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
        if (operator(account)) {
            try {
                s.db().update(
                                "DELETE FROM platform_operator_sign_in_failures WHERE ip=?",
                                address(RequestCorrelation.current()));
            } catch (DataAccessException e) {
                log.warn("Could not clear failed operator sign-ins", e);
            }
            return;
        }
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

    /** Whether {@code account} is the platform operator's sign-in name (V114). */
    boolean operator(String account) {
        try {
            return !s.list("SELECT 1 FROM platform_operators WHERE lower(email)=? AND retired_at IS NULL", account)
                    .isEmpty();
        } catch (DataAccessException e) {
            return false;
        }
    }

    /** The address the operator failures are counted under: the client behind a trusted proxy. */
    static String address(HttpServletRequest req) {
        String ip = req == null ? null : RequestCorrelation.clientAddress(req);
        if (ip == null || ip.isBlank()) return "unknown";
        return ip.length() > 64 ? ip.substring(0, 64) : ip;
    }

    /** How long {@code ip} must still wait before the operator's password is checked from it (V114). */
    Duration operatorDelay(String ip) {
        Instant now = clock.get();
        var row = s.db().queryForMap(
                        "SELECT count(*) AS n,max(created_at) AS last FROM platform_operator_sign_in_failures WHERE ip=? AND created_at>?",
                        ip,
                        Timestamp.from(now.minus(OPERATOR_WINDOW)));
        long n = ((Number) row.get("n")).longValue();
        if (n == 0) return Duration.ZERO;
        long global = s.db().queryForObject(
                        "SELECT count(*) FROM platform_operator_sign_in_failures WHERE created_at>?",
                        Long.class,
                        Timestamp.from(now.minus(Duration.ofHours(1))));
        long free = global > operatorGlobalPerHour ? 1 : operatorFree;
        if (n < free) return Duration.ZERO;
        long minutes = Math.min(operatorMaxDelayMinutes, 1L << Math.min(n - free, 30));
        Instant until = ((Timestamp) row.get("last")).toInstant().plus(Duration.ofMinutes(minutes));
        return until.isAfter(now) ? Duration.between(now, until) : Duration.ZERO;
    }

    /** A wrong operator password: counted for the client address, never against the name (V114). */
    private Duration operatorFailed(String account, HttpServletRequest req) {
        String ip = address(req);
        SecurityEvents.Owner owner;
        try {
            owner = events.owner(account);
        } catch (DataAccessException e) {
            owner = SecurityEvents.Owner.UNKNOWN;
        }
        events.record(
                SecurityEvents.SIGN_IN_FAILED,
                owner,
                account,
                "Wrong password (platform operator; counted for this address)",
                req);
        try {
            Instant now = clock.get();
            s.db().update(
                            "DELETE FROM platform_operator_sign_in_failures WHERE created_at<?",
                            Timestamp.from(now.minus(OPERATOR_WINDOW)));
            s.db().update(
                            "INSERT INTO platform_operator_sign_in_failures(id,ip,created_at) VALUES(?,?,?)",
                            Store.id(),
                            ip,
                            Timestamp.from(now));
            var delay = operatorDelay(ip);
            if (!delay.isZero()) {
                long failures = s.db().queryForObject(
                                "SELECT count(*) FROM platform_operator_sign_in_failures WHERE ip=? AND created_at>?",
                                Long.class,
                                ip,
                                Timestamp.from(now.minus(OPERATOR_WINDOW)));
                String detail =
                        failures + " failed operator passwords from " + ip + " within 24 hours; this address waits "
                                + minutes(delay) + " min before the next attempt is checked";
                events.record(SecurityEvents.ACCOUNT_LOCKED, owner, account, detail, req);
                audit.log(null, "OPERATOR_SIGN_IN_DELAYED", null, ip, detail);
            }
            return delay;
        } catch (DataAccessException e) {
            log.warn(
                    "Could not record a failed operator sign-in (request id {})", RequestCorrelation.requestId(req), e);
            return Duration.ZERO;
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
