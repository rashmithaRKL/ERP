package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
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
 * first failure. A correct password clears only its own address's failures.
 *
 * <p>Security review 22 December 2026 (M3): IPv6 failures are counted per {@code /64} (one subscriber's network), so
 * rotating addresses inside it does not reset the count; IPv4 per address. Above the global ceiling every address
 * waits, not only those that failed, until the failures of the last hour fall back to the ceiling (refused attempts
 * are not counted, so a distributed attack gets at most about the ceiling's number of guesses an hour). The operator
 * is never locked out: addresses inside {@code app.operator.allowed-networks} and the addresses of the operator's last
 * two completed sign-ins within 30 days skip that global wait (their own failures still count), and a recovery code
 * and the server-side recovery always work. (L2) Only the start of an address's wait, and of a global wait, is written
 * to the hash-chained platform audit, so a flood of wrong passwords cannot flood that audit; every failure stays a
 * security event. (L5) The per-address attempt limit in front ({@link LoginRateLimit}) and the code limits are per API
 * process; these database counts hold across processes.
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

    /** How long the address of a completed operator sign-in skips the global wait. */
    static final Duration KNOWN_ADDRESS = Duration.ofDays(30);

    /** Request attribute set once the entered name resolved to the platform operator's account (M1). */
    static final String OPERATOR_ATTEMPT = "dex.sign-in.operator";

    private final OperatorAccess access;

    SignInProtection(
            Store s,
            SecurityEvents events,
            PlatformAudit audit,
            OperatorAccess access,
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
        this.access = access;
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
        if (operator(account)) return operatorDelay(RequestCorrelation.current());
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
        if ((req != null && req.getAttribute(OPERATOR_ATTEMPT) != null) || operator(account))
            return operatorFailed(account, req);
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

    /**
     * The key operator failures are counted under: the client address behind a trusted proxy; for IPv6 its {@code /64}
     * network (M3), written {@code 2001:db8:1:2::/64}.
     */
    static String address(HttpServletRequest req) {
        return addressKey(req == null ? null : RequestCorrelation.clientAddress(req));
    }

    static String addressKey(String ip) {
        if (ip == null || ip.isBlank()) return "unknown";
        String a = ip.strip();
        if (a.indexOf(':') >= 0 && a.matches("[0-9A-Fa-f:.]+")) {
            try {
                var parsed = InetAddress.getByName(a);
                if (parsed instanceof Inet6Address v6) {
                    byte[] b = v6.getAddress();
                    var key = new StringBuilder();
                    for (int i = 0; i < 8; i += 2) {
                        if (i > 0) key.append(':');
                        key.append(Integer.toHexString(((b[i] & 0xff) << 8) | (b[i + 1] & 0xff)));
                    }
                    return key.append("::/64").toString();
                }
                a = parsed.getHostAddress();
            } catch (UnknownHostException e) {
                // not an address literal: counted as written
            }
        }
        return a.length() > 64 ? a.substring(0, 64) : a;
    }

    /**
     * How long the current request's client must still wait before the operator's password is checked from it (V114,
     * M3): its own failures, and the global wait unless the address is exempt.
     */
    Duration operatorDelay(HttpServletRequest req) {
        String ip = address(req);
        String raw = req == null ? null : RequestCorrelation.clientAddress(req);
        var own = operatorDelay(ip);
        var global = exempt(ip, raw) ? Duration.ZERO : globalDelay();
        return own.compareTo(global) >= 0 ? own : global;
    }

    /** The wait of one address key from its own failures. */
    Duration operatorDelay(String ip) {
        Instant now = clock.get();
        var row = s.db().queryForMap(
                        "SELECT count(*) AS n,max(created_at) AS last FROM platform_operator_sign_in_failures WHERE ip=? AND created_at>?",
                        ip,
                        Timestamp.from(now.minus(OPERATOR_WINDOW)));
        long n = ((Number) row.get("n")).longValue();
        if (n == 0) return Duration.ZERO;
        long free = globalFailures(now) > operatorGlobalPerHour ? 1 : operatorFree;
        if (n < free) return Duration.ZERO;
        long minutes = Math.min(operatorMaxDelayMinutes, 1L << Math.min(n - free, 30));
        Instant until = ((Timestamp) row.get("last")).toInstant().plus(Duration.ofMinutes(minutes));
        return until.isAfter(now) ? Duration.between(now, until) : Duration.ZERO;
    }

    private long globalFailures(Instant now) {
        return s.db().queryForObject(
                        "SELECT count(*) FROM platform_operator_sign_in_failures WHERE created_at>?",
                        Long.class,
                        Timestamp.from(now.minus(Duration.ofHours(1))));
    }

    /**
     * M3: while more than the ceiling of operator failures arrived within the last hour, every address that is not
     * exempt waits until enough of them are an hour old to bring the count back to the ceiling.
     */
    Duration globalDelay() {
        Instant now = clock.get();
        long g = globalFailures(now);
        if (g <= operatorGlobalPerHour) return Duration.ZERO;
        var oldest = s.db().queryForList(
                        "SELECT created_at FROM platform_operator_sign_in_failures WHERE created_at>? ORDER BY created_at OFFSET ? LIMIT 1",
                        Timestamp.class,
                        Timestamp.from(now.minus(Duration.ofHours(1))),
                        g - operatorGlobalPerHour - 1);
        if (oldest.isEmpty()) return Duration.ZERO;
        Instant until = oldest.getFirst().toInstant().plus(Duration.ofHours(1));
        return until.isAfter(now) ? Duration.between(now, until) : Duration.ZERO;
    }

    /**
     * Addresses that never wait for the global ceiling (M3): inside the operator's allowed networks, or the address
     * of one of the operator's last two completed sign-ins within {@link #KNOWN_ADDRESS}.
     */
    boolean exempt(String key, String raw) {
        if (raw != null && access.allowedNetwork(raw)) return true;
        try {
            var rows = s.list("""
                    SELECT last_login_ip,last_login_at,previous_login_ip,previous_login_at
                    FROM platform_operators WHERE retired_at IS NULL""");
            if (rows.isEmpty()) return false;
            var r = rows.getFirst();
            Instant since = clock.get().minus(KNOWN_ADDRESS);
            return known(key, r.get("last_login_ip"), r.get("last_login_at"), since)
                    || known(key, r.get("previous_login_ip"), r.get("previous_login_at"), since);
        } catch (DataAccessException e) {
            return false;
        }
    }

    private static boolean known(String key, Object ip, Object at, Instant since) {
        return ip != null
                && at instanceof Timestamp t
                && t.toInstant().isAfter(since)
                && key.equals(addressKey(ip.toString()));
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
            long before = globalFailures(now);
            boolean global = before + 1 > operatorGlobalPerHour;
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
                // L2: the chained audit gets only the start of an address's wait (once per address and 24-hour
                // window), and none while the global wait below covers every address.
                if (!global && failures == operatorFree) audit.log(null, "OPERATOR_SIGN_IN_DELAYED", null, ip, detail);
            }
            if (global && !globalWaitAudited())
                audit.log(
                        null,
                        "OPERATOR_SIGN_IN_DELAYED",
                        null,
                        GLOBAL_REFERENCE,
                        (before + 1) + " failed operator passwords within an hour (more than " + operatorGlobalPerHour
                                + "): every address outside the operator's networks and recent sign-in addresses waits");
            return delay;
        } catch (DataAccessException e) {
            log.warn(
                    "Could not record a failed operator sign-in (request id {})", RequestCorrelation.requestId(req), e);
            return Duration.ZERO;
        }
    }

    /** The platform audit reference of a global wait (L2: at most one such entry an hour). */
    static final String GLOBAL_REFERENCE = "all addresses";

    private boolean globalWaitAudited() {
        return Boolean.TRUE.equals(s.db().queryForObject("""
                SELECT EXISTS (SELECT 1 FROM platform_audit_events WHERE action='OPERATOR_SIGN_IN_DELAYED'
                               AND reference=? AND created_at>now()-interval '1 hour')""", Boolean.class, GLOBAL_REFERENCE));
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
