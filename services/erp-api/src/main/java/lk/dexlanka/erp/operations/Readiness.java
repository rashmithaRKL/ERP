package lk.dexlanka.erp.operations;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

/**
 * MB-14a: what {@code GET /api/health/ready} checks, each answered {@code UP} or {@code DOWN}:
 *
 * <ul>
 *   <li>{@code database}: a {@code SELECT 1} on a pooled connection within {@code app.operations.readiness.timeout} (2
 *       s), connection wait included.
 *   <li>{@code migrations}: the newest successful Flyway migration in the database is the newest one this build ships
 *       ({@code db/migration}), and no migration failed. A database newer than the build (an expand step of a rolling
 *       upgrade, MB-14b) is {@code UP} with {@code migrationsAhead}; an older one is {@code DOWN}.
 *   <li>{@code disk}: every {@code app.operations.readiness.disk-paths} folder (the JVM temporary folder when none is
 *       configured) has at least {@code min-free-disk-mb} free.
 * </ul>
 *
 * <p>The checks run on a probe thread of their own, never on a request thread, and their result is kept: a request
 * within {@code cache} (3 s) of the last probe gets that answer at once. A later request starts one new probe (never a
 * second while one runs) and waits at most {@code answer-wait} (100 ms) for it; otherwise it gets the last known answer
 * (up to {@value #LAST_KNOWN_MAX_AGE_SECONDS} s old), or {@code DOWN} with every check {@code CHECKING} when there is
 * none. A probe still running after its timeout counts as a database {@code DOWN} ({@code Timeout}).
 *
 * <p>Recovering from a network partition: the probe connection gets {@code Connection.setNetworkTimeout} (the timeout),
 * so a read on a dead connection fails instead of hanging, and a probe still running after {@value
 * #ABANDON_AFTER_TIMEOUTS}× the timeout (a connection attempt or pool wait that hangs) is abandoned (its thread
 * interrupted and its late answer ignored) and replaced by a new one on a new thread. At most
 * {@value #MAX_ABANDONED} abandoned probes may still be alive; beyond that no new probe starts and the answer stays
 * {@code DOWN} until one ends.
 *
 * <p>The public answer names no version, path, size or error; {@link #details()} (operator metrics) does.
 */
@Component
public class Readiness implements DisposableBean {
    static final String UP = "UP";
    static final String DOWN = "DOWN";
    static final String CHECKING = "CHECKING";
    static final int ABANDON_AFTER_TIMEOUTS = 3;
    static final int MAX_ABANDONED = 4;
    static final int LAST_KNOWN_MAX_AGE_SECONDS = 60;
    private static final long LAST_KNOWN_MAX_AGE_NANOS = TimeUnit.SECONDS.toNanos(LAST_KNOWN_MAX_AGE_SECONDS);
    private static final Logger log = LoggerFactory.getLogger(Readiness.class);
    private static final Pattern MIGRATION = Pattern.compile("V(\\d+(?:[._]\\d+)*)__.+\\.sql");
    /** {@code setNetworkTimeout} needs an executor; the PostgreSQL driver only sets the socket timeout with it. */
    private static final Executor DIRECT = Runnable::run;

    private final DataSource dataSource;
    private final OperationsSettings.Readiness settings;
    private final String historyTable;
    private final String expected;
    private final Object lock = new Object();
    private final AtomicInteger abandonedAlive = new AtomicInteger();
    private final AtomicLong probesStarted = new AtomicLong();
    private final AtomicLong probesAbandoned = new AtomicLong();
    private volatile LongSupplier clock = System::nanoTime;
    private volatile Result last;
    private Attempt running; // guarded by lock
    private boolean closed; // guarded by lock

    @Autowired
    Readiness(
            DataSource dataSource,
            OperationsSettings settings,
            @Value("${spring.flyway.table:flyway_schema_history}") String historyTable) {
        this(dataSource, settings.readiness(), historyTable, expectedVersion());
    }

    Readiness(DataSource dataSource, OperationsSettings.Readiness settings, String historyTable, String expected) {
        if (!historyTable.matches("[a-z_][a-z0-9_]{0,62}"))
            throw new IllegalStateException("spring.flyway.table must be a plain lower-case table name");
        this.dataSource = dataSource;
        this.settings = settings;
        this.historyTable = historyTable;
        this.expected = expected;
    }

    /** The database result of one probe: reachable, the newest applied version and whether a migration failed. */
    record Probe(boolean reachable, String applied, boolean failed, String error) {}

    /** One readiness answer. {@code ready} is the AND of the checks. */
    public record Report(boolean ready, Map<String, String> checks, boolean migrationsAhead) {
        /** The public body: {@code {status, checks}} plus {@code migrationsAhead} only when true. */
        public Map<String, Object> body() {
            var out = new LinkedHashMap<String, Object>();
            out.put("status", ready ? UP : DOWN);
            out.put("checks", checks);
            if (migrationsAhead) out.put("migrationsAhead", true);
            return out;
        }
    }

    /** One finished (or timed-out) probe; {@code finishedAt} on the monotonic clock. */
    record Result(Report report, Probe probe, List<Disk> disks, long finishedAt, Instant checkedAt) {}

    /** A folder's disk. */
    record Disk(String path, long freeMb, long totalMb, boolean ok) {}

    /** No probe has finished yet: not ready, every check {@code CHECKING}. */
    static final Report STARTING;

    static {
        var checks = new LinkedHashMap<String, String>();
        checks.put("database", CHECKING);
        checks.put("migrations", CHECKING);
        checks.put("disk", CHECKING);
        STARTING = new Report(false, Collections.unmodifiableMap(checks), false);
    }

    /**
     * The readiness answer for a request: never blocks longer than {@code answer-wait} (see the class comment).
     */
    public Report check() {
        return check(settings.answerWait().toMillis());
    }

    /** {@link #check()} waiting up to {@code waitMillis} for a probe this call started (tests, operator metrics). */
    Report check(long waitMillis) {
        var result = result(waitMillis);
        return result == null ? STARTING : result.report();
    }

    /** For the operator metrics: the same checks with versions, free space, the error class and the probe's age. */
    public Map<String, Object> details() {
        var result = result(settings.timeout().toMillis());
        var out = new LinkedHashMap<String, Object>();
        if (result == null) {
            out.put("checking", true);
            out.put("migrationExpected", expected);
            out.put("probesAbandonedAlive", abandonedAlive.get());
            return out;
        }
        var probe = result.probe();
        out.put("checkedAt", result.checkedAt().toString());
        out.put("databaseReachable", probe.reachable());
        if (probe.error() != null) out.put("databaseError", probe.error());
        out.put("migrationExpected", expected);
        out.put("migrationApplied", probe.applied());
        out.put("migrationFailed", probe.failed());
        var disks = new ArrayList<Map<String, Object>>();
        for (var d : result.disks()) {
            var row = new LinkedHashMap<String, Object>();
            row.put("path", d.path());
            row.put("freeMb", d.freeMb());
            row.put("totalMb", d.totalMb());
            row.put("minFreeMb", settings.minFreeDiskMb());
            row.put("ok", d.ok());
            disks.add(row);
        }
        out.put("disks", disks);
        out.put("probesStarted", probesStarted.get());
        out.put("probesAbandoned", probesAbandoned.get());
        out.put("probesAbandonedAlive", abandonedAlive.get());
        return out;
    }

    /** Warms the answer up when the application is ready, so the first probe request finds a result. */
    @EventListener(ApplicationReadyEvent.class)
    public void warmUp() {
        refresh(clock.getAsLong());
    }

    /** The answer to serve: fresh, the probe this call started (within the wait), the last known, or null. */
    private Result result(long waitMillis) {
        long now = clock.getAsLong();
        var known = last;
        if (known != null && now - known.finishedAt() < settings.cache().toNanos()) return known;
        var attempt = refresh(now);
        if (attempt != null && waitMillis > 0) {
            try {
                return attempt.result.get(waitMillis, TimeUnit.MILLISECONDS);
            } catch (TimeoutException | ExecutionException e) {
                // Not answered in time: the last known state below.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        known = last;
        if (known != null && clock.getAsLong() - known.finishedAt() < LAST_KNOWN_MAX_AGE_NANOS) return known;
        return null;
    }

    /**
     * The probe to wait for: the running one, or a new one when none runs or the running one is past {@value
     * #ABANDON_AFTER_TIMEOUTS}× the timeout. Null when shut down or too many abandoned probes are still alive.
     */
    private Attempt refresh(long now) {
        synchronized (lock) {
            if (closed) return null;
            var current = running;
            if (current != null) {
                long age = now - current.startedAt;
                long timeout = settings.timeout().toNanos();
                if (age >= timeout && !current.result.isDone()) {
                    // The database did not answer within the timeout: DOWN until a probe says otherwise.
                    var disks = current.disks;
                    finish(current, evaluate(new Probe(false, null, false, "Timeout"), disks, now), false);
                }
                if (age < timeout * ABANDON_AFTER_TIMEOUTS) return current;
                current.abandon();
                running = null;
                if (abandonedAlive.get() > MAX_ABANDONED) {
                    log.warn(
                            "Readiness: {} abandoned database probes are still running; no new probe starts until one"
                                    + " ends",
                            abandonedAlive.get());
                    return null;
                }
            }
            var fresh = new Attempt(now);
            running = fresh;
            try {
                var thread = Thread.ofPlatform()
                        .daemon()
                        .name("readiness-probe-" + probesStarted.incrementAndGet())
                        .unstarted(fresh);
                fresh.thread = thread;
                thread.start();
            } catch (RuntimeException | OutOfMemoryError e) {
                running = null;
                fresh.result.complete(
                        evaluate(new Probe(false, null, false, e.getClass().getSimpleName()), null, now));
            }
            return fresh;
        }
    }

    /**
     * Records {@code result} as the attempt's answer (once) and as the last known one when it is the newest, unless the
     * attempt was abandoned (a newer probe answers instead); {@code ended} clears the running slot (the thread returned).
     */
    private void finish(Attempt attempt, Result result, boolean ended) {
        synchronized (lock) {
            attempt.result.complete(result);
            var known = last;
            if (!attempt.abandoned() && (known == null || result.finishedAt() - known.finishedAt() >= 0)) last = result;
            if (ended && running == attempt) running = null;
        }
    }

    /** One probe on its own thread. */
    private final class Attempt implements Runnable {
        private static final int RUNNING = 0;
        private static final int ENDED = 1;
        private static final int ABANDONED = 2;

        final long startedAt;
        final CompletableFuture<Result> result = new CompletableFuture<>();
        final AtomicInteger state = new AtomicInteger(RUNNING);
        volatile Thread thread;
        volatile List<Disk> disks;

        Attempt(long startedAt) {
            this.startedAt = startedAt;
        }

        @Override
        public void run() {
            try {
                // The disks first: a hung database must not hide a full disk (and a hung mount shows as a timeout).
                disks = disks();
                Probe probe;
                try {
                    probe = database();
                } catch (SQLException | RuntimeException e) {
                    probe = new Probe(false, null, false, e.getClass().getSimpleName());
                }
                finish(this, evaluate(probe, disks, clock.getAsLong()), true);
            } catch (RuntimeException | Error e) {
                finish(
                        this,
                        evaluate(new Probe(false, null, false, e.getClass().getSimpleName()), disks, clock.getAsLong()),
                        true);
            } finally {
                if (!state.compareAndSet(RUNNING, ENDED)) abandonedAlive.decrementAndGet();
            }
        }

        boolean abandoned() {
            return state.get() == ABANDONED;
        }

        /** Gives up on this probe: interrupts its thread and counts it until it ends. */
        void abandon() {
            abandonedAlive.incrementAndGet();
            if (!state.compareAndSet(RUNNING, ABANDONED)) {
                abandonedAlive.decrementAndGet();
                return;
            }
            probesAbandoned.incrementAndGet();
            log.warn(
                    "Readiness: a database probe has run for over {} timeouts; abandoned and replaced",
                    ABANDON_AFTER_TIMEOUTS);
            var t = thread;
            if (t != null) t.interrupt();
        }
    }

    private Result evaluate(Probe probe, List<Disk> disks, long finishedAt) {
        var checks = new LinkedHashMap<String, String>();
        checks.put("database", probe.reachable() ? UP : DOWN);
        int order = probe.reachable() && probe.applied() != null ? compare(probe.applied(), expected) : -1;
        boolean migrations = probe.reachable() && !probe.failed() && order >= 0;
        checks.put("migrations", migrations ? UP : DOWN);
        boolean diskOk = disks != null && disks.stream().allMatch(Disk::ok);
        checks.put("disk", diskOk ? UP : DOWN);
        boolean ready = checks.values().stream().allMatch(UP::equals);
        var report = new Report(ready, Collections.unmodifiableMap(checks), migrations && order > 0);
        return new Result(report, probe, disks == null ? List.of() : List.copyOf(disks), finishedAt, Instant.now());
    }

    private Probe database() throws SQLException {
        int millis = (int) Math.max(1, settings.timeout().toMillis());
        int seconds = (int) Math.max(1, settings.timeout().toSeconds());
        try (Connection con = dataSource.getConnection()) {
            int previous = -1;
            try {
                previous = con.getNetworkTimeout();
                con.setNetworkTimeout(DIRECT, millis);
            } catch (SQLFeatureNotSupportedException e) {
                // The statement timeouts below still apply.
            }
            try {
                try (var st = con.createStatement()) {
                    st.setQueryTimeout(seconds);
                    st.execute("SELECT 1");
                }
                boolean exists;
                try (var ps = con.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
                    ps.setQueryTimeout(seconds);
                    ps.setString(1, historyTable);
                    try (var rs = ps.executeQuery()) {
                        exists = rs.next() && rs.getBoolean(1);
                    }
                }
                if (!exists) return new Probe(true, null, false, null);
                String newest = null;
                long failed;
                try (var st = con.createStatement()) {
                    st.setQueryTimeout(seconds);
                    try (var rs = st.executeQuery(
                            "SELECT version FROM " + historyTable + " WHERE success AND version IS NOT NULL")) {
                        while (rs.next()) {
                            String v = rs.getString(1);
                            if (v != null && (newest == null || compare(v, newest) > 0)) newest = v;
                        }
                    }
                    try (var rs = st.executeQuery("SELECT count(*) FROM " + historyTable + " WHERE NOT success")) {
                        failed = rs.next() ? rs.getLong(1) : 0;
                    }
                }
                return new Probe(true, newest, failed > 0, null);
            } finally {
                if (previous >= 0) {
                    try {
                        // A pool (HikariCP) resets it on return too; an unpooled connection is closed anyway.
                        con.setNetworkTimeout(DIRECT, previous);
                    } catch (SQLException e) {
                        // The connection is broken: the pool discards it.
                    }
                }
            }
        }
    }

    List<Disk> disks() {
        var paths =
                settings.diskPaths().isEmpty() ? List.of(System.getProperty("java.io.tmpdir")) : settings.diskPaths();
        var out = new ArrayList<Disk>();
        for (String p : paths) {
            try {
                var store = Files.getFileStore(Path.of(p));
                long free = store.getUsableSpace() / (1024 * 1024);
                long total = store.getTotalSpace() / (1024 * 1024);
                out.add(new Disk(p, free, total, free >= settings.minFreeDiskMb()));
            } catch (IOException | RuntimeException e) {
                // A missing or unreadable folder is not ready: the operator configured it, so it must be there.
                out.add(new Disk(p, -1, -1, false));
            }
        }
        return out;
    }

    /** The newest {@code V<version>__*.sql} on the classpath, or "0" when there is none. */
    static String expectedVersion() {
        try {
            Resource[] found = new PathMatchingResourcePatternResolver().getResources("classpath*:db/migration/V*.sql");
            return newest(Arrays.stream(found).map(Resource::getFilename).toList());
        } catch (IOException e) {
            log.warn("Could not list the migrations of this build; readiness will report migrations DOWN", e);
            return "0";
        }
    }

    static String newest(List<String> fileNames) {
        String newest = "0";
        for (String name : fileNames) {
            if (name == null) continue;
            Matcher m = MIGRATION.matcher(name);
            if (!m.matches()) continue;
            String v = m.group(1).replace('_', '.');
            if (compare(v, newest) > 0) newest = v;
        }
        return newest;
    }

    /** Flyway version order: dotted numeric parts compared one by one ({@code 9 < 10 < 10.1}). */
    static int compare(String a, String b) {
        String[] x = a.replace('_', '.').split("\\.");
        String[] y = b.replace('_', '.').split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length ? parse(x[i]) : 0;
            long q = i < y.length ? parse(y[i]) : 0;
            if (p != q) return Long.compare(p, q);
        }
        return 0;
    }

    private static long parse(String part) {
        try {
            return Long.parseLong(part.strip());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ------------------------------------------------------------------ tests only

    /** Tests only: a controllable monotonic clock in nanoseconds ({@code null} restores {@link System#nanoTime}). */
    void clock(LongSupplier nanos) {
        this.clock = nanos == null ? System::nanoTime : nanos;
    }

    /** Tests only: probe threads started, and abandoned ones still alive. */
    long probesStarted() {
        return probesStarted.get();
    }

    int abandonedAlive() {
        return abandonedAlive.get();
    }

    @Override
    public void destroy() {
        synchronized (lock) {
            closed = true;
            var current = running;
            running = null;
            if (current != null) {
                var t = current.thread;
                if (t != null) t.interrupt();
            }
        }
    }
}
