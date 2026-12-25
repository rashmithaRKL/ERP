package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * MB-2c (V129): the register of signed-in sessions ({@code person_sessions}), the person's device list and the
 * server-side lifetimes. A sign-in stores a random 256-bit key in the HTTP session ({@link #KEY}); the register keeps
 * its SHA-256 with the person, the membership the session works in, when it started and was last seen, the client
 * address, browser and time zone. {@link SessionGuard} calls {@link #check} on every request of a session that carries
 * a workspace user: a session whose row is missing or ended, idle longer than {@code
 * app.security.sessions.idle-timeout} or older than {@code app.security.sessions.absolute-timeout} ends there, on
 * whichever API instance the request reached.
 *
 * <p>Ending a row (sign-out, revoke one, revoke all others, an administrator's revoke, a password change or reset)
 * takes effect on that session's next request. The person can list and revoke their own sessions across workspaces;
 * an administrator only the sessions working in a membership of the administrator's workspace.
 */
@Component
public class SignInSessions {
    /** Session attribute: the register key of this session (never leaves the server). */
    public static final String KEY = "dex.session.key";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TIME_ZONE =
            Pattern.compile("[A-Za-z][A-Za-z0-9_+-]{0,30}(/[A-Za-z0-9_+-]{1,30}){0,2}");
    /** How stale {@code last_seen_at} may get before a request writes it again (one write a minute per session). */
    private static final long TOUCH_MILLIS = 60_000;

    private final JdbcTemplate db;
    private final Persons persons;
    private final Duration idle;
    private final Duration absolute;
    private LongSupplier clock = System::currentTimeMillis;

    SignInSessions(
            JdbcTemplate db,
            Persons persons,
            @Value("${app.security.sessions.idle-timeout:${server.servlet.session.timeout:30m}}") Duration idle,
            @Value("${app.security.sessions.absolute-timeout:12h}") Duration absolute) {
        if (idle.isNegative() || idle.isZero() || absolute.compareTo(idle) < 0)
            throw new IllegalStateException(
                    "app.security.sessions: idle-timeout must be positive and absolute-timeout at least as long");
        this.db = db;
        this.persons = persons;
        this.idle = idle;
        this.absolute = absolute;
    }

    /**
     * Registers the session that {@code user} just signed in on ({@code method} PASSWORD, DEMO or INVITATION). A key
     * the session already carried (another sign-in in the same browser) is ended first. Returns the register id.
     */
    public String begin(HttpServletRequest req, ErpUser user, String method, String timeZone) {
        var session = req.getSession();
        end(session, "SIGNED_OUT");
        String person = persons.personOf(user.actor());
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String key = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String id = Store.id();
        var now = new Timestamp(clock.getAsLong());
        db.update(
                """
                INSERT INTO person_sessions(id,key_hash,person_id,workspace_id,user_id,method,created_at,last_seen_at,
                    idle_seconds,absolute_expires_at,ip,user_agent,time_zone)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                id,
                Store.sha256(key),
                person,
                user.actor().tenant(),
                user.actor().id(),
                method,
                now,
                now,
                (int) Math.min(Integer.MAX_VALUE, idle.toSeconds()),
                new Timestamp(clock.getAsLong() + absolute.toMillis()),
                clip(RequestCorrelation.clientAddress(req), 64),
                clip(RequestCorrelation.userAgent(req), 400),
                timeZone(timeZone));
        session.setAttribute(KEY, key);
        return id;
    }

    /** The register row moves with the session to another membership (the workspace switcher). */
    public void moved(HttpSession session, ErpUser user) {
        String hash = hash(session);
        if (hash == null) return;
        db.update(
                "UPDATE person_sessions SET workspace_id=?,user_id=? WHERE key_hash=? AND ended_at IS NULL",
                user.actor().tenant(),
                user.actor().id(),
                hash);
    }

    /**
     * Whether the session of {@code user} may continue: {@code null} when it may (and {@code last_seen_at} is written
     * at most once a minute), else the reason it ended (the row is ended with it when it was still open).
     */
    public String check(HttpSession session, ErpUser user) {
        String hash = hash(session);
        if (hash == null) return "UNREGISTERED";
        var rows = db.queryForList(
                "SELECT id,user_id,workspace_id,last_seen_at,idle_seconds,absolute_expires_at,ended_at,end_reason FROM person_sessions WHERE key_hash=?",
                hash);
        if (rows.isEmpty()) return "UNREGISTERED";
        var row = rows.getFirst();
        if (row.get("ended_at") != null) return row.get("end_reason").toString();
        long now = clock.getAsLong();
        String reason = null;
        if (!user.actor().id().equals(row.get("user_id"))
                || !user.actor().tenant().equals(row.get("workspace_id"))) reason = "REVOKED";
        else if (now >= ((Timestamp) row.get("absolute_expires_at")).getTime()) reason = "ABSOLUTE";
        else if (now - ((Timestamp) row.get("last_seen_at")).getTime()
                >= ((Number) row.get("idle_seconds")).longValue() * 1000) reason = "IDLE";
        if (reason != null) {
            db.update(
                    "UPDATE person_sessions SET ended_at=?,end_reason=? WHERE id=? AND ended_at IS NULL",
                    new Timestamp(now),
                    reason,
                    row.get("id"));
            return reason;
        }
        if (now - ((Timestamp) row.get("last_seen_at")).getTime() >= TOUCH_MILLIS)
            db.update(
                    "UPDATE person_sessions SET last_seen_at=? WHERE id=? AND ended_at IS NULL",
                    new Timestamp(now),
                    row.get("id"));
        return null;
    }

    /** Ends this session's register row (sign-out); nothing when it has none. */
    public void end(HttpSession session, String reason) {
        String hash = session == null ? null : hash(session);
        if (hash == null) return;
        db.update(
                "UPDATE person_sessions SET ended_at=?,end_reason=? WHERE key_hash=? AND ended_at IS NULL",
                new Timestamp(clock.getAsLong()),
                reason,
                hash);
        session.removeAttribute(KEY);
    }

    /** The register id of this session, or {@code null}. */
    public String id(HttpSession session) {
        String hash = session == null ? null : hash(session);
        if (hash == null) return null;
        return db.queryForList("SELECT id FROM person_sessions WHERE key_hash=?", String.class, hash).stream()
                .findFirst()
                .orElse(null);
    }

    /**
     * The person's open sessions, newest activity first: device, browser, place (the browser's time zone), address,
     * workspace name, start and last activity; {@code current} marks this session.
     */
    public List<Map<String, Object>> list(String person, HttpSession current) {
        String currentId = id(current);
        var result = new ArrayList<Map<String, Object>>();
        long now = clock.getAsLong();
        for (var r : db.queryForList("""
                SELECT s.id,s.workspace_id,t.name AS workspace,s.method,s.created_at,s.last_seen_at,s.idle_seconds,
                       s.absolute_expires_at,s.ip,s.user_agent,s.time_zone
                FROM person_sessions s JOIN tenants t ON t.id=s.workspace_id
                WHERE s.person_id=? AND s.ended_at IS NULL
                ORDER BY s.last_seen_at DESC,s.created_at DESC""", person)) {
            if (now >= ((Timestamp) r.get("absolute_expires_at")).getTime()
                    || now - ((Timestamp) r.get("last_seen_at")).getTime()
                            >= ((Number) r.get("idle_seconds")).longValue() * 1000) continue;
            var agent = Device.of(Objects.toString(r.get("user_agent"), ""));
            var m = new LinkedHashMap<String, Object>();
            m.put("id", r.get("id"));
            m.put("current", r.get("id").equals(currentId));
            m.put("device", agent.device());
            m.put("browser", agent.browser());
            m.put("place", place(Objects.toString(r.get("time_zone"), null)));
            m.put("address", r.get("ip"));
            m.put("workspace", r.get("workspace"));
            m.put("method", r.get("method"));
            m.put("signedInAt", r.get("created_at"));
            m.put("lastActiveAt", r.get("last_seen_at"));
            m.put("expiresAt", r.get("absolute_expires_at"));
            result.add(m);
        }
        return result;
    }

    /** Ends one open session of the person; returns whether one ended (another person's id ends nothing). */
    public boolean revoke(String person, String sessionId) {
        return db.update(
                        "UPDATE person_sessions SET ended_at=?,end_reason='REVOKED' WHERE id=? AND person_id=? AND ended_at IS NULL",
                        new Timestamp(clock.getAsLong()),
                        sessionId,
                        person)
                == 1;
    }

    /** Ends every open session of the person except {@code keep} (this session); returns how many. */
    public int revokeOthers(String person, HttpSession keep, String reason) {
        String hash = keep == null ? null : hash(keep);
        return db.update(
                "UPDATE person_sessions SET ended_at=?,end_reason=? WHERE person_id=? AND ended_at IS NULL AND key_hash IS DISTINCT FROM ?",
                new Timestamp(clock.getAsLong()),
                reason,
                person,
                hash);
    }

    /** Ends every open session working in one membership (an administrator's revoke, a deactivation). */
    public int revokeMembership(String workspace, String userId, String reason) {
        return db.update(
                "UPDATE person_sessions SET ended_at=?,end_reason=? WHERE workspace_id=? AND user_id=? AND ended_at IS NULL",
                new Timestamp(clock.getAsLong()),
                reason,
                workspace,
                userId);
    }

    /** Open sessions working in one membership (for the administrator's user list). */
    public int openFor(String workspace, String userId) {
        Integer n = db.queryForObject(
                "SELECT count(*) FROM person_sessions WHERE workspace_id=? AND user_id=? AND ended_at IS NULL AND absolute_expires_at>now()",
                Integer.class,
                workspace,
                userId);
        return n == null ? 0 : n;
    }

    public Duration idle() {
        return idle;
    }

    public Duration absolute() {
        return absolute;
    }

    /** Tests only: a controllable clock in epoch millis ({@code null} restores the system clock). */
    public void clock(LongSupplier clock) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    private static String hash(HttpSession session) {
        Object key;
        try {
            key = session.getAttribute(KEY);
        } catch (IllegalStateException invalidated) {
            return null;
        }
        return key instanceof String k ? Store.sha256(k) : null;
    }

    private static String clip(String text, int max) {
        if (text == null || text.isBlank()) return null;
        return text.length() > max ? text.substring(0, max) : text;
    }

    /** An IANA time zone name the browser reported (display only), else {@code null}. */
    static String timeZone(String zone) {
        if (zone == null) return null;
        String z = zone.strip();
        return z.length() <= 64 && TIME_ZONE.matcher(z).matches() ? z : null;
    }

    /** The place a time zone names: its last part, {@code Asia/Colombo} → {@code Colombo}. */
    static String place(String zone) {
        if (zone == null || zone.isBlank()) return null;
        String last = zone.substring(zone.lastIndexOf('/') + 1).replace('_', ' ');
        return last.isBlank() ? null : last;
    }

    /** The device and browser a user agent names, for the device list (display only). */
    record Device(String device, String browser) {
        static Device of(String agent) {
            String a = agent.toLowerCase(Locale.ROOT);
            String device;
            if (a.contains("iphone")) device = "iPhone";
            else if (a.contains("ipad")) device = "iPad";
            else if (a.contains("android")) device = a.contains("mobile") ? "Android phone" : "Android tablet";
            else if (a.contains("mac os x") || a.contains("macintosh")) device = "Mac";
            else if (a.contains("windows")) device = "Windows PC";
            else if (a.contains("cros")) device = "Chromebook";
            else if (a.contains("linux")) device = "Linux PC";
            else device = "Unknown device";
            String browser;
            if (a.contains("edg/")) browser = "Edge";
            else if (a.contains("opr/") || a.contains("opera")) browser = "Opera";
            else if (a.contains("brave")) browser = "Brave";
            else if (a.contains("firefox/") || a.contains("fxios")) browser = "Firefox";
            else if (a.contains("chrome/") || a.contains("crios")) browser = "Chrome";
            else if (a.contains("safari/")) browser = "Safari";
            else browser = a.isBlank() ? "Unknown browser" : "Other browser";
            return new Device(device, browser);
        }
    }
}
