package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import org.springframework.stereotype.Component;

/**
 * V114 (MB-0i): the platform operator's session rules, checked by {@link SessionGuard} on every operator request.
 *
 * <ul>
 *   <li><b>Idle and absolute timeouts</b>: {@value #IDLE_MINUTES} minutes without a request, or {@value
 *       #ABSOLUTE_HOURS} hours after the password sign-in whatever the activity, end the session. The servlet
 *       session's own idle time is set to the same 15 minutes so the container drops it too.
 *   <li><b>One session</b>: completing a sign-in (the code step or the two-step set-up; never the password step alone,
 *       so someone who knows only the password cannot sign the operator out) stores the SHA-256 of a new random marker
 *       in {@code platform_operators.session_marker} and the marker in the session. Any other operator session then
 *       holds a different marker and ends at its next request. Kept in the database, so it holds across API
 *       processes.
 *   <li><b>Sign-in record</b>: the completed sign-in's time and client address, and the previous one's, for {@code GET
 *       /api/auth/me} ("last sign-in before this one").
 *   <li><b>Step-up</b>: a completed sign-in counts as a step-up ({@link OperatorStepUp}).
 * </ul>
 *
 * <p>The local demo's platform persona (loopback only, ADR-008) has the timeouts but neither the one-session rule nor
 * the sign-in record: several people may try the demo console at once.
 */
@Component
public class OperatorSessions {
    public static final int IDLE_MINUTES = 15;
    public static final int ABSOLUTE_HOURS = 8;
    /**
     * The web's "Stay signed in": renews the idle timer (as every operator request does) without a step-up or a
     * business action. The absolute limit is never renewed.
     */
    public static final String KEEP_ALIVE = "/api/operator/session/keep-alive";

    static final String STARTED = "dex.operator.started";
    static final String LAST_SEEN = "dex.operator.last-seen";
    static final String MARKER = "dex.operator.marker";
    /** Request attribute naming why {@link SessionGuard} ended the operator's session (for the 401 body). */
    static final String ENDED = "dex.operator.session-ended";

    static final long IDLE_MILLIS = Duration.ofMinutes(IDLE_MINUTES).toMillis();
    static final long ABSOLUTE_MILLIS = Duration.ofHours(ABSOLUTE_HOURS).toMillis();

    private final Store s;
    private final OperatorStepUp stepUp;
    private LongSupplier clock = System::currentTimeMillis;

    OperatorSessions(Store s, OperatorStepUp stepUp) {
        this.s = s;
        this.stepUp = stepUp;
    }

    long now() {
        return clock.getAsLong();
    }

    /** A password sign-in of the operator: the absolute and idle clocks start now. */
    void begin(HttpSession session) {
        long now = now();
        session.setAttribute(STARTED, now);
        session.setAttribute(LAST_SEEN, now);
        session.removeAttribute(MARKER);
        session.removeAttribute(OperatorStepUp.CONFIRMED);
        session.setMaxInactiveInterval((int) Duration.ofMinutes(IDLE_MINUTES).toSeconds());
    }

    /**
     * The operator's sign-in is complete in this session (code step or two-step set-up): this session becomes the only
     * one, the sign-in is recorded (time and address, the previous one kept) and it counts as a step-up. Runs in the
     * caller's request; returns nothing secret.
     */
    public void complete(Operator op, HttpServletRequest req) {
        var session = req.getSession();
        if (session.getAttribute(STARTED) == null) begin(session);
        String marker = AccountActivation.newToken();
        String ip = RequestCorrelation.clientAddress(req);
        if (ip != null && ip.length() > 64) ip = ip.substring(0, 64);
        s.db().update("""
                UPDATE platform_operators
                SET previous_login_at=last_login_at,previous_login_ip=last_login_ip,
                    last_login_at=now(),last_login_ip=?,session_marker=?
                WHERE id=?""", ip, Store.sha256(marker), op.id());
        session.setAttribute(MARKER, marker);
        session.setAttribute(LAST_SEEN, now());
        stepUp.confirm(session);
    }

    /**
     * Why this operator session must end ({@code IDLE}, {@code EXPIRED} or {@code REPLACED}), or null when it may
     * continue (the idle clock is then moved on). {@code verified} sessions must hold the stored marker unless {@code
     * demoPersona}; a session still in its code step or set-up has no marker yet.
     */
    String check(HttpSession session, String storedMarker, boolean verified, boolean demoPersona) {
        long now = now();
        Object started = session.getAttribute(STARTED);
        Object seen = session.getAttribute(LAST_SEEN);
        if (!(started instanceof Long start) || !(seen instanceof Long last)) return "EXPIRED";
        if (now - start > ABSOLUTE_MILLIS) return "EXPIRED";
        if (now - last > IDLE_MILLIS) return "IDLE";
        if (verified && !demoPersona) {
            Object marker = session.getAttribute(MARKER);
            if (!(marker instanceof String m)
                    || storedMarker == null
                    || !Store.sha256(m).equals(storedMarker)) return "REPLACED";
        }
        session.setAttribute(LAST_SEEN, now);
        return null;
    }

    /** {@code session} of {@code GET /api/auth/me}: start, absolute end, idle minutes and the step-up's end. */
    public Map<String, Object> describe(HttpSession session) {
        var m = new LinkedHashMap<String, Object>();
        Object started = session == null ? null : session.getAttribute(STARTED);
        m.put("startedAt", started instanceof Long t ? Instant.ofEpochMilli(t).toString() : null);
        m.put(
                "expiresAt",
                started instanceof Long t
                        ? Instant.ofEpochMilli(t + ABSOLUTE_MILLIS).toString()
                        : null);
        m.put("idleTimeoutMinutes", IDLE_MINUTES);
        var until = session == null ? null : stepUp.until(session);
        m.put("stepUpUntil", until == null ? null : until.toString());
        return m;
    }

    /** Tests only: a controllable clock in epoch millis ({@code null} restores the system clock). */
    public void clock(LongSupplier clock) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }
}
