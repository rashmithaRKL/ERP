package lk.dexlanka.erp.platform;

import jakarta.servlet.ServletException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.Session;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.session.ManagerBase;
import org.apache.catalina.session.StandardSession;
import org.apache.catalina.util.CustomObjectInputStream;
import org.apache.catalina.valves.ValveBase;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * MB-2c (V129): the shared HTTP session store, so that several API instances serve one set of sessions without sticky
 * routing and without Spring Session (no new dependency). Tomcat keeps its session API; this manager keeps each session
 * in {@code http_sessions} under the SHA-256 of its id (the id itself, the cookie value, never reaches the database).
 *
 * <ul>
 *   <li><b>Read</b> ({@link Manager#findSession}): one indexed query per lookup. A local copy whose stored version is
 *       still current is reused (its last access time taken from the row, so idle expiry is cluster-wide); otherwise the
 *       attributes are read back through {@link #ALLOWED_CLASSES}, an allow-list applied to every class in the stream.
 *       A row that is gone or past {@code expires_at} means the session is gone on every instance.
 *   <li><b>Write</b> ({@link SaveValve}): at the end of every request that has a session, the attributes are serialized;
 *       when they differ from the stored ones the row is rewritten and its version moves on, otherwise only the access
 *       time is written (at most every {@link #TOUCH_MILLIS} ms). A session created by this request is inserted; an
 *       existing one is only updated, so a request that finishes after another instance ended its session never brings
 *       it back. Concurrent attribute writes to one session are last-writer-wins (they happen at sign-in, workspace or
 *       company switch and the two-step steps, not on ordinary requests).
 *   <li><b>Invalidate and new id</b>: invalidation, expiry and the old id of a session id change (sign-in, switch) delete
 *       the row at once, on whichever instance it happens.
 *   <li><b>Expiry</b> ({@link Manager#processExpires}): never expires a session from a local copy (it may be stale while
 *       another instance serves the session); it only drops idle local copies and deletes rows past {@code expires_at}.
 *   <li><b>Cap</b>: {@code app.security.sessions.max-active} counts unexpired rows of all instances.
 * </ul>
 *
 * Selected with {@code app.security.sessions.store=database} ({@link SessionLimits}); {@code memory} keeps Tomcat's own
 * single-instance manager.
 */
final class DatabaseSessions {
    /**
     * Classes a stored session may contain: Tomcat's and the JDK's value types, collections and time, Spring Security's
     * context, authentication and CSRF token, and this application's principals. Anything else is refused on read.
     */
    static final String ALLOWED_CLASSES =
            "java\\.lang\\.(Boolean|Integer|Long|Number|String|Enum|Short|Byte|Double|Float)"
                    + "|java\\.util\\.[A-Za-z0-9_$.]+|java\\.time\\.[A-Za-z0-9_$.]+"
                    + "|org\\.springframework\\.security\\.[A-Za-z0-9_$.]+|lk\\.dexlanka\\.erp\\.[A-Za-z0-9_$.]+";

    /** How stale the stored access time may get before a request writes it again. */
    static final long TOUCH_MILLIS = 30_000;

    private static final Log log = LogFactory.getLog(DatabaseSessions.class);

    private DatabaseSessions() {}

    /** Installs the store on {@code context}: the manager, with its cap, and the valve that saves sessions. */
    static void install(Context context, Supplier<JdbcTemplate> db, int maxActive) {
        var manager = new Manager(db);
        manager.setMaxActiveSessions(maxActive);
        context.setManager(manager);
        context.getPipeline().addValve(new SaveValve());
    }

    static String hash(String id) {
        try {
            var digest =
                    MessageDigest.getInstance("SHA-256").digest(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A Tomcat session that remembers which stored version and attribute bytes it was read from or saved as. */
    static final class SharedSession extends StandardSession {
        private static final long serialVersionUID = 1L;

        transient long version;
        transient byte[] digest;
        transient boolean stored;
        transient long touched;

        SharedSession(Manager manager) {
            super(manager);
        }

        /** The stored access time, when another instance served the session more recently than this copy knows. */
        void accessedAt(long millis) {
            if (millis > thisAccessedTime) {
                thisAccessedTime = millis;
                lastAccessedTime = millis;
            }
        }
    }

    static final class Manager extends ManagerBase {
        private final Supplier<JdbcTemplate> db;

        Manager(Supplier<JdbcTemplate> db) {
            this.db = db;
            setSessionAttributeValueClassNameFilter(ALLOWED_CLASSES);
            setWarnOnSessionAttributeFilterFailure(true);
        }

        @Override
        protected synchronized void startInternal() throws LifecycleException {
            super.startInternal();
            setState(LifecycleState.STARTING);
        }

        /** Stopping an instance must not end its sessions: the other instances keep serving them. */
        @Override
        protected synchronized void stopInternal() throws LifecycleException {
            setState(LifecycleState.STOPPING);
            sessions.clear();
            super.stopInternal();
        }

        @Override
        public void load() {}

        @Override
        public void unload() {}

        @Override
        public Session createEmptySession() {
            return new SharedSession(this);
        }

        /** Unexpired sessions of every instance (the cap of {@code createSession}). */
        @Override
        public int getActiveSessions() {
            Integer n = db.get()
                    .queryForObject(
                            "SELECT count(*) FROM http_sessions WHERE expires_at>?",
                            Integer.class,
                            new Timestamp(System.currentTimeMillis()));
            return Math.max(n == null ? 0 : n, sessions.size());
        }

        @Override
        public Session findSession(String id) throws IOException {
            if (id == null) return null;
            var local = (SharedSession) sessions.get(id);
            if (local != null && !local.stored) return local;
            long known = local == null ? -1 : local.version;
            var rows = db.get().queryForList("""
                            SELECT version,created_at,last_access_at,max_inactive_seconds,expires_at,
                                   CASE WHEN version<>? THEN data END AS data
                            FROM http_sessions WHERE id_hash=?""", known, hash(id));
            long now = System.currentTimeMillis();
            if (rows.isEmpty() || ((Timestamp) rows.getFirst().get("expires_at")).getTime() <= now) {
                if (!rows.isEmpty()) db.get().update("DELETE FROM http_sessions WHERE id_hash=?", hash(id));
                if (local != null) sessions.remove(id);
                return null;
            }
            var row = rows.getFirst();
            long accessed = ((Timestamp) row.get("last_access_at")).getTime();
            if (local != null && row.get("data") == null) {
                local.accessedAt(accessed);
                return local;
            }
            var loaded = read(id, row, (byte[]) row.get("data"), accessed);
            if (loaded == null) {
                db.get().update("DELETE FROM http_sessions WHERE id_hash=?", hash(id));
                if (local != null) sessions.remove(id);
                return null;
            }
            sessions.put(id, loaded);
            return loaded;
        }

        private SharedSession read(String id, Map<String, Object> row, byte[] data, long accessed) {
            var session = (SharedSession) createEmptySession();
            try (var in = new CustomObjectInputStream(
                    new ByteArrayInputStream(data),
                    DatabaseSessions.class.getClassLoader(),
                    log,
                    getSessionAttributeValueClassNamePattern(),
                    true)) {
                int count = in.readInt();
                session.setValid(true);
                session.setNew(false);
                session.setCreationTime(((Timestamp) row.get("created_at")).getTime());
                session.setMaxInactiveInterval(((Number) row.get("max_inactive_seconds")).intValue());
                for (int i = 0; i < count; i++) {
                    String name = (String) in.readObject();
                    Object value = in.readObject();
                    session.setAttribute(name, value, false);
                }
            } catch (IOException | ClassNotFoundException | ClassCastException e) {
                log.warn("A stored HTTP session could not be read and was discarded: " + e);
                return null;
            }
            session.setId(id, false);
            session.accessedAt(accessed);
            session.version = ((Number) row.get("version")).longValue();
            session.digest = sha256(data);
            session.stored = true;
            session.touched = accessed;
            return session;
        }

        /**
         * Removing a session (invalidation, expiry, the old id of an id change) deletes its row; a copy that only this
         * instance knew is dropped with it.
         */
        @Override
        public void remove(Session session, boolean update) {
            super.remove(session, update);
            String id = session.getIdInternal();
            if (id != null) db.get().update("DELETE FROM http_sessions WHERE id_hash=?", hash(id));
            if (session instanceof SharedSession shared) {
                shared.stored = false;
                shared.digest = null;
            }
        }

        /**
         * Drops idle local copies and deletes expired rows. Never expires a session from its local copy, which may be
         * older than the row another instance keeps up to date.
         */
        @Override
        public void processExpires() {
            long now = System.currentTimeMillis();
            for (Session s : findSessions()) {
                if (!(s instanceof SharedSession shared) || !shared.stored) continue;
                int max = shared.getMaxInactiveInterval();
                if (max > 0 && now - shared.getThisAccessedTimeInternal() >= max * 1000L)
                    sessions.remove(shared.getIdInternal());
            }
            try {
                db.get().update("DELETE FROM http_sessions WHERE expires_at<=?", new Timestamp(now));
            } catch (RuntimeException e) {
                log.warn("Expired HTTP sessions could not be deleted: " + e);
            }
        }

        /** Saves {@code session} at the end of a request: new attributes, a new row, or only the access time. */
        void save(SharedSession session) {
            String id = session.getIdInternal();
            if (id == null || !session.isValid()) return;
            byte[] data = write(session);
            byte[] digest = sha256(data);
            long now = System.currentTimeMillis();
            int max = session.getMaxInactiveInterval();
            var expires = new Timestamp(now + (max > 0 ? max * 1000L : 86_400_000L));
            var jdbc = db.get();
            if (!session.stored) {
                Long version = jdbc.queryForObject(
                        """
                        INSERT INTO http_sessions(id_hash,data,version,created_at,last_access_at,max_inactive_seconds,expires_at)
                        VALUES(?,?,1,?,?,?,?)
                        ON CONFLICT (id_hash) DO UPDATE SET data=EXCLUDED.data,version=http_sessions.version+1,
                            last_access_at=EXCLUDED.last_access_at,max_inactive_seconds=EXCLUDED.max_inactive_seconds,
                            expires_at=EXCLUDED.expires_at
                        RETURNING version""",
                        Long.class,
                        hash(id),
                        data,
                        new Timestamp(session.getCreationTimeInternal()),
                        new Timestamp(now),
                        max,
                        expires);
                session.version = version == null ? 1 : version;
                session.stored = true;
            } else if (!Arrays.equals(digest, session.digest)) {
                var versions = jdbc.queryForList("""
                        UPDATE http_sessions SET data=?,version=version+1,last_access_at=?,max_inactive_seconds=?,expires_at=?
                        WHERE id_hash=? RETURNING version""", Long.class, data, new Timestamp(now), max, expires, hash(id));
                if (versions.isEmpty()) {
                    // Ended on another instance while this request ran: it stays ended.
                    sessions.remove(id);
                    return;
                }
                session.version = versions.getFirst();
            } else if (now - session.touched >= TOUCH_MILLIS) {
                if (jdbc.update(
                                "UPDATE http_sessions SET last_access_at=?,max_inactive_seconds=?,expires_at=? WHERE id_hash=?",
                                new Timestamp(now),
                                max,
                                expires,
                                hash(id))
                        == 0) {
                    sessions.remove(id);
                    return;
                }
            } else return;
            session.digest = digest;
            session.touched = now;
        }

        /** The attributes this store may share: serializable, and allowed by the class filter. */
        private byte[] write(SharedSession session) {
            var values = new LinkedHashMap<String, Object>();
            for (String name : Collections.list(session.getAttributeNames())) {
                Object value = session.getAttribute(name);
                if (value instanceof Serializable && willAttributeDistribute(name, value)) values.put(name, value);
            }
            var bytes = new ByteArrayOutputStream();
            try (var out = new ObjectOutputStream(bytes)) {
                out.writeInt(values.size());
                for (var e : values.entrySet()) {
                    out.writeObject(e.getKey());
                    out.writeObject(e.getValue());
                }
            } catch (IOException e) {
                throw new IllegalStateException("The HTTP session could not be serialized", e);
            }
            return bytes.toByteArray();
        }

        private static byte[] sha256(byte[] data) {
            try {
                return MessageDigest.getInstance("SHA-256").digest(data);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Saves the request's session after the application handled the request. */
    static final class SaveValve extends ValveBase {
        SaveValve() {
            super(true);
        }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            try {
                getNext().invoke(request, response);
            } finally {
                Session session = request.getSessionInternal(false);
                if (session instanceof SharedSession shared && shared.getManager() instanceof Manager manager)
                    try {
                        manager.save(shared);
                    } catch (RuntimeException e) {
                        log.error("The HTTP session could not be saved", e);
                    }
            }
        }
    }
}
