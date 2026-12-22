package lk.dexlanka.erp.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * MB-14a: what {@code GET /api/health/ready} checks: the database within a short timeout, the migrations at this
 * build's version and free disk space. The public answer names each check and nothing else; a request never waits on a
 * slow database, and a probe that hangs is abandoned and replaced so readiness recovers.
 */
class ReadinessTest extends IntegrationTestBase {
    /** Long enough for a new connection to the embedded database on a busy machine. */
    private static final long WAIT = 5_000;

    @Autowired
    Readiness readiness;

    @Autowired
    DataSource dataSource;

    private static OperationsSettings.Readiness settings(Duration timeout, long minFreeMb, List<String> paths) {
        return new OperationsSettings.Readiness(
                timeout, minFreeMb, paths, Duration.ofSeconds(3), Duration.ofMillis(100));
    }

    private static OperationsSettings.Readiness quick() {
        return settings(Duration.ofMillis(500), 0, List.of());
    }

    /** A data source whose every connection attempt fails, or waits {@code hangMillis} (interruptibly) and then fails. */
    private static DataSource broken(long hangMillis) {
        return broken(hangMillis, new AtomicInteger());
    }

    private static DataSource broken(long hangMillis, AtomicInteger attempts) {
        return dataSource(() -> {
            attempts.incrementAndGet();
            if (hangMillis > 0) Thread.sleep(hangMillis);
            throw new SQLException("Connection refused (test)");
        });
    }

    interface ConnectionSource {
        Connection get() throws Exception;
    }

    private static DataSource dataSource(ConnectionSource connections) {
        return (DataSource) Proxy.newProxyInstance(
                ReadinessTest.class.getClassLoader(), new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getConnection" -> {
                            return connections.get();
                        }
                        case "toString" -> {
                            return "test data source";
                        }
                        case "hashCode" -> {
                            return System.identityHashCode(proxy);
                        }
                        case "equals" -> {
                            return proxy == args[0];
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    /** {@code real}'s connections, recording every {@code setNetworkTimeout} value. */
    private static Connection recording(Connection real, List<Integer> networkTimeouts) {
        return (Connection) Proxy.newProxyInstance(
                ReadinessTest.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    if (method.getName().equals("setNetworkTimeout")) networkTimeouts.add((Integer) args[1]);
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static Readiness.Report awaitReady(Readiness r, long millis) throws InterruptedException {
        long deadline = System.nanoTime() + millis * 1_000_000;
        var report = r.check();
        while (!report.ready() && System.nanoTime() < deadline) {
            Thread.sleep(50);
            report = r.check();
        }
        return report;
    }

    @Test
    void theMigratedTestDatabaseIsReadyAndThePublicAnswerNamesOnlyTheChecks() {
        var report = readiness.check(WAIT);
        assertThat(report.checks())
                .containsExactly(Map.entry("database", "UP"), Map.entry("migrations", "UP"), Map.entry("disk", "UP"));
        assertThat(report.ready()).isTrue();
        assertThat(report.migrationsAhead()).isFalse();
        assertThat(report.body()).containsOnlyKeys("status", "checks").containsEntry("status", "UP");

        var details = readiness.details();
        assertThat(details).containsEntry("databaseReachable", true).containsEntry("migrationFailed", false);
        assertThat(details).containsKeys("checkedAt", "probesStarted", "probesAbandoned");
        assertThat(details.get("migrationApplied")).isEqualTo(details.get("migrationExpected"));
        assertThat(details.get("migrationExpected")).isEqualTo(Readiness.expectedVersion());
        assertThat(Readiness.expectedVersion()).isNotEqualTo("0");
    }

    @Test
    void aDatabaseBehindTheBuildIsNotReadyAndOneAheadIsReadyWithAFlag() {
        String applied = (String) readiness.details().get("migrationApplied");
        String next = String.valueOf(Long.parseLong(applied.split("\\.")[0]) + 1);
        var behind = new Readiness(dataSource, quick(), "flyway_schema_history", next);
        var ahead = new Readiness(dataSource, quick(), "flyway_schema_history", "1");
        try {
            var report = behind.check(WAIT);
            assertThat(report.ready()).isFalse();
            assertThat(report.checks()).containsEntry("database", "UP").containsEntry("migrations", "DOWN");
            assertThat(report.body()).containsEntry("status", "DOWN").doesNotContainKey("migrationsAhead");

            // An expand step of a rolling upgrade (MB-14b): the old build still serves.
            var newer = ahead.check(WAIT);
            assertThat(newer.ready()).isTrue();
            assertThat(newer.migrationsAhead()).isTrue();
            assertThat(newer.body()).containsEntry("migrationsAhead", true);
        } finally {
            behind.destroy();
            ahead.destroy();
        }
    }

    @Test
    void anUnreachableDatabaseIsNotReadyAndTheErrorStaysOutOfThePublicAnswer() {
        var down = new Readiness(broken(0), quick(), "flyway_schema_history", "1");
        try {
            var report = down.check(WAIT);
            assertThat(report.ready()).isFalse();
            assertThat(report.checks()).containsEntry("database", "DOWN").containsEntry("migrations", "DOWN");
            assertThat(report.body().toString()).doesNotContain("refused").doesNotContain("Exception");
            assertThat(down.details()).containsEntry("databaseReachable", false).containsKey("databaseError");
        } finally {
            down.destroy();
        }
    }

    @Test
    void aRequestNeverWaitsOnAHangingDatabaseAndProbesDoNotPileUp() throws Exception {
        var attempts = new AtomicInteger();
        var hung = new Readiness(
                broken(10_000, attempts), settings(Duration.ofMillis(300), 0, List.of()), "x_history", "1");
        try {
            long started = System.nanoTime();
            var first = hung.check();
            var second = hung.check(); // the probe still runs: no second one, no waiting on it
            long millis = (System.nanoTime() - started) / 1_000_000;
            assertThat(millis).as("two answers while the database hangs").isLessThan(1_000);
            // No probe has finished yet: not ready, every check CHECKING, and still nothing but the checks in the body.
            assertThat(first.ready()).isFalse();
            assertThat(first.checks())
                    .containsExactly(
                            Map.entry("database", "CHECKING"),
                            Map.entry("migrations", "CHECKING"),
                            Map.entry("disk", "CHECKING"));
            assertThat(first.body()).containsOnlyKeys("status", "checks").containsEntry("status", "DOWN");
            assertThat(second.checks()).containsEntry("database", "CHECKING");
            assertThat(hung.probesStarted()).isEqualTo(1);

            // Past the timeout the hanging probe counts as a database that is DOWN, still without a second probe.
            Thread.sleep(400);
            long again = System.nanoTime();
            var late = hung.check();
            assertThat((System.nanoTime() - again) / 1_000_000).isLessThan(500);
            assertThat(late.checks()).containsEntry("database", "DOWN").containsEntry("disk", "UP");
            assertThat(hung.details()).containsEntry("databaseError", "Timeout");
            assertThat(hung.probesStarted()).isEqualTo(1);
            assertThat(attempts.get()).isEqualTo(1);
        } finally {
            hung.destroy();
        }
    }

    @Test
    void aProbeThatHangsIsAbandonedAndReplacedSoReadinessRecoversAfterAPartition() throws Exception {
        // A connection attempt that hangs and ignores interrupts (like a read on a dead socket without a timeout) until
        // released, while the "network" is partitioned; afterwards connections work again.
        var partitioned = new AtomicBoolean(true);
        var release = new CountDownLatch(1);
        var flaky = dataSource(() -> {
            if (!partitioned.get()) return dataSource.getConnection();
            boolean interrupted = false;
            while (release.getCount() > 0) {
                try {
                    release.await();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
            throw new SQLException("Connection reset (test)");
        });
        var timeout = Duration.ofMillis(200);
        var settings = new OperationsSettings.Readiness(timeout, 0, List.of(), Duration.ZERO, Duration.ofMillis(100));
        var r = new Readiness(flaky, settings, "flyway_schema_history", "1");
        try {
            assertThat(r.check().checks()).containsEntry("database", "CHECKING");
            Thread.sleep(timeout.toMillis() + 100);
            assertThat(r.check().checks()).containsEntry("database", "DOWN");
            assertThat(r.probesStarted())
                    .as("no second probe while the first is younger than 3 timeouts")
                    .isEqualTo(1);

            // The network is back, but the first probe is still stuck: past three timeouts it is abandoned and a new
            // probe on a new thread finds the database.
            partitioned.set(false);
            Thread.sleep(timeout.toMillis() * Readiness.ABANDON_AFTER_TIMEOUTS);
            var recovered = awaitReady(r, WAIT);
            assertThat(recovered.ready()).isTrue();
            assertThat(recovered.checks()).containsEntry("database", "UP");
            assertThat(r.abandonedAlive())
                    .as("the stuck probe is counted until it ends")
                    .isEqualTo(1);
            assertThat(r.details()).containsEntry("probesAbandoned", 1L);

            // When the stuck probe finally fails, its late answer is ignored and the count goes back to zero.
            release.countDown();
            long deadline = System.nanoTime() + WAIT * 1_000_000;
            while (r.abandonedAlive() > 0 && System.nanoTime() < deadline) Thread.sleep(20);
            assertThat(r.abandonedAlive()).isZero();
            assertThat(r.check(0).checks()).containsEntry("database", "UP");
        } finally {
            release.countDown();
            r.destroy();
        }
    }

    @Test
    void theProbeConnectionHasANetworkTimeoutThatIsRestoredAfterwards() {
        var timeouts = new CopyOnWriteArrayList<Integer>();
        var watched = dataSource(() -> recording(dataSource.getConnection(), timeouts));
        var r = new Readiness(watched, settings(Duration.ofMillis(1500), 0, List.of()), "flyway_schema_history", "1");
        try {
            assertThat(r.check(WAIT).checks()).containsEntry("database", "UP");
            assertThat(timeouts).hasSizeGreaterThanOrEqualTo(2);
            assertThat(timeouts.getFirst()).as("set to the readiness timeout").isEqualTo(1500);
            assertThat(timeouts.get(1))
                    .as("restored to the connection's own value")
                    .isNotEqualTo(1500);
        } finally {
            r.destroy();
        }
    }

    @Test
    void aFreshAnswerIsServedFromTheCacheWithoutANewProbe() {
        var attempts = new AtomicInteger();
        var r = new Readiness(broken(0, attempts), quick(), "flyway_schema_history", "1");
        try {
            assertThat(r.check(WAIT).ready()).isFalse();
            for (int i = 0; i < 20; i++) r.check();
            assertThat(attempts.get()).as("within the 3 s cache").isEqualTo(1);
            assertThat(r.probesStarted()).isEqualTo(1);
        } finally {
            r.destroy();
        }
    }

    @Test
    void aDiskBelowTheThresholdOrAMissingFolderIsNotReady(@TempDir Path folder) {
        var roomy = new Readiness(
                dataSource,
                settings(Duration.ofSeconds(2), 0, List.of(folder.toString())),
                "flyway_schema_history",
                "1");
        var full = new Readiness(
                dataSource,
                settings(Duration.ofSeconds(2), Long.MAX_VALUE, List.of(folder.toString())),
                "flyway_schema_history",
                "1");
        var missing = new Readiness(
                dataSource,
                settings(
                        Duration.ofSeconds(2),
                        0,
                        List.of(folder.resolve("missing").toString())),
                "flyway_schema_history",
                "1");
        try {
            assertThat(roomy.disks()).singleElement().satisfies(d -> {
                assertThat(d.ok()).isTrue();
                assertThat(d.freeMb()).isPositive();
            });
            assertThat(roomy.check(WAIT).checks()).containsEntry("disk", "UP");
            assertThat(full.check(WAIT).checks()).containsEntry("disk", "DOWN");
            assertThat(full.check(WAIT).ready()).isFalse();
            assertThat(missing.disks()).singleElement().satisfies(d -> {
                assertThat(d.ok()).isFalse();
                assertThat(d.freeMb()).isEqualTo(-1);
            });
            assertThat(missing.check(WAIT).checks()).containsEntry("disk", "DOWN");
        } finally {
            roomy.destroy();
            full.destroy();
            missing.destroy();
        }
    }

    @Test
    void migrationVersionsCompareLikeFlywayAndTheNewestFileIsTheBuildVersion() {
        assertThat(Readiness.compare("9", "10")).isNegative();
        assertThat(Readiness.compare("10", "10.1")).isNegative();
        assertThat(Readiness.compare("10.0", "10")).isZero();
        assertThat(Readiness.compare("1_2", "1.2")).isZero();
        assertThat(Readiness.compare("105", "99")).isPositive();
        assertThat(Readiness.newest(Arrays.asList(
                        "V9__a.sql", "V10__b.sql", "V10_1__c.sql", "R__repeatable.sql", "V11__notes.txt", null)))
                .isEqualTo("10.1");
        assertThat(Readiness.newest(List.of())).isEqualTo("0");
    }

    @Test
    void theHistoryTableNameMustBeAPlainIdentifierAndTheSettingsAreBounded() {
        assertThatThrownBy(() -> new Readiness(dataSource, quick(), "history; DROP TABLE users", "1"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new OperationsSettings.Readiness(
                        Duration.ofSeconds(2), 0, List.of(), Duration.ofMinutes(2), Duration.ofMillis(100)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OperationsSettings.Readiness(
                        Duration.ofSeconds(2), 0, List.of(), Duration.ofSeconds(3), Duration.ofSeconds(5)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
