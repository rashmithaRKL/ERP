package lk.dexlanka.erp.operations;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * MB-14a: what {@code GET /api/health/ready} checks, each answered {@code UP} or {@code DOWN}:
 *
 * <ul>
 *   <li>{@code database}: a {@code SELECT 1} on a pooled connection within {@code app.operations.readiness.timeout} (2
 *       s), connection wait included. At most one probe runs at a time; a request arriving while one is still running
 *       waits for that one (never a pile-up of probe threads against a database that hangs).
 *   <li>{@code migrations}: the newest successful Flyway migration in the database is the newest one this build ships
 *       ({@code db/migration}), and no migration failed. A database newer than the build (an expand step of a rolling
 *       upgrade, MB-14b) is {@code UP} with {@code migrationsAhead}; an older one is {@code DOWN}.
 *   <li>{@code disk}: every {@code app.operations.readiness.disk-paths} folder (the JVM temporary folder when none is
 *       configured) has at least {@code min-free-disk-mb} free.
 * </ul>
 *
 * <p>The public answer names no version, path, size or error; {@link #details()} (operator metrics) does.
 */
@Component
public class Readiness implements DisposableBean {
    static final String UP = "UP";
    static final String DOWN = "DOWN";
    private static final Logger log = LoggerFactory.getLogger(Readiness.class);
    private static final Pattern MIGRATION = Pattern.compile("V(\\d+(?:[._]\\d+)*)__.+\\.sql");

    private final JdbcTemplate db;
    private final OperationsSettings.Readiness settings;
    private final String historyTable;
    private final String expected;
    private final ExecutorService probes = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "readiness-probe");
        t.setDaemon(true);
        return t;
    });
    private final AtomicReference<CompletableFuture<Probe>> running = new AtomicReference<>();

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
        this.db = new JdbcTemplate(dataSource);
        this.db.setQueryTimeout((int) Math.max(1, settings.timeout().toSeconds()));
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

    /** Runs the checks (database and migrations within the timeout, disk directly). */
    public Report check() {
        var probe = probe();
        var checks = new LinkedHashMap<String, String>();
        checks.put("database", probe.reachable() ? UP : DOWN);
        int order = probe.reachable() && probe.applied() != null ? compare(probe.applied(), expected) : -1;
        boolean migrations = probe.reachable() && !probe.failed() && order >= 0;
        checks.put("migrations", migrations ? UP : DOWN);
        checks.put("disk", disks().stream().allMatch(Disk::ok) ? UP : DOWN);
        boolean ready = checks.values().stream().allMatch(UP::equals);
        return new Report(ready, Collections.unmodifiableMap(checks), migrations && order > 0);
    }

    /** For the operator metrics: the same checks with versions, free space and the database error class. */
    public Map<String, Object> details() {
        var probe = probe();
        var out = new LinkedHashMap<String, Object>();
        out.put("databaseReachable", probe.reachable());
        if (probe.error() != null) out.put("databaseError", probe.error());
        out.put("migrationExpected", expected);
        out.put("migrationApplied", probe.applied());
        out.put("migrationFailed", probe.failed());
        var disks = new ArrayList<Map<String, Object>>();
        for (var d : disks()) {
            var row = new LinkedHashMap<String, Object>();
            row.put("path", d.path());
            row.put("freeMb", d.freeMb());
            row.put("totalMb", d.totalMb());
            row.put("minFreeMb", settings.minFreeDiskMb());
            row.put("ok", d.ok());
            disks.add(row);
        }
        out.put("disks", disks);
        return out;
    }

    private Probe probe() {
        CompletableFuture<Probe> future;
        while (true) {
            var current = running.get();
            if (current != null && !current.isDone()) {
                future = current;
                break;
            }
            var fresh = new CompletableFuture<Probe>();
            if (running.compareAndSet(current, fresh)) {
                try {
                    probes.execute(() -> {
                        try {
                            fresh.complete(database());
                        } catch (RuntimeException e) {
                            fresh.complete(
                                    new Probe(false, null, false, e.getClass().getSimpleName()));
                        }
                    });
                } catch (RuntimeException e) {
                    fresh.complete(new Probe(false, null, false, e.getClass().getSimpleName()));
                }
                future = fresh;
                break;
            }
        }
        try {
            return future.get(settings.timeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return new Probe(false, null, false, "Timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Probe(false, null, false, "Interrupted");
        } catch (ExecutionException e) {
            return new Probe(false, null, false, e.getCause().getClass().getSimpleName());
        }
    }

    private Probe database() {
        db.queryForObject("SELECT 1", Integer.class);
        var exists = db.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, historyTable);
        if (!Boolean.TRUE.equals(exists)) return new Probe(true, null, false, null);
        var versions = db.queryForList(
                "SELECT version FROM " + historyTable + " WHERE success AND version IS NOT NULL", String.class);
        String newest = null;
        for (String v : versions) if (newest == null || compare(v, newest) > 0) newest = v;
        var failed = db.queryForObject("SELECT count(*) FROM " + historyTable + " WHERE NOT success", Long.class);
        return new Probe(true, newest, failed != null && failed > 0, null);
    }

    /** A folder's disk. */
    record Disk(String path, long freeMb, long totalMb, boolean ok) {}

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

    @Override
    public void destroy() {
        probes.shutdownNow();
    }
}
