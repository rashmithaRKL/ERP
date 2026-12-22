package lk.dexlanka.erp.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * MB-14a: what {@code GET /api/health/ready} checks: the database within a short timeout, the migrations at this
 * build's version and free disk space. The public answer names each check and nothing else.
 */
class ReadinessTest extends IntegrationTestBase {
    @Autowired
    Readiness readiness;

    @Autowired
    DataSource dataSource;

    private static OperationsSettings.Readiness settings(Duration timeout, long minFreeMb, List<String> paths) {
        return new OperationsSettings.Readiness(timeout, minFreeMb, paths);
    }

    private static OperationsSettings.Readiness quick() {
        return settings(Duration.ofMillis(500), 0, List.of());
    }

    /** A data source whose every connection attempt fails, or waits {@code hangMillis} (interruptibly) and then fails. */
    private static DataSource broken(long hangMillis) {
        return (DataSource) Proxy.newProxyInstance(
                ReadinessTest.class.getClassLoader(), new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getConnection" -> {
                            if (hangMillis > 0) Thread.sleep(hangMillis);
                            throw new SQLException("Connection refused (test)");
                        }
                        case "toString" -> {
                            return "broken test data source";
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

    @Test
    void theMigratedTestDatabaseIsReadyAndThePublicAnswerNamesOnlyTheChecks() {
        var report = readiness.check();
        assertThat(report.checks())
                .containsExactly(Map.entry("database", "UP"), Map.entry("migrations", "UP"), Map.entry("disk", "UP"));
        assertThat(report.ready()).isTrue();
        assertThat(report.migrationsAhead()).isFalse();
        assertThat(report.body()).containsOnlyKeys("status", "checks").containsEntry("status", "UP");

        var details = readiness.details();
        assertThat(details).containsEntry("databaseReachable", true).containsEntry("migrationFailed", false);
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
            var report = behind.check();
            assertThat(report.ready()).isFalse();
            assertThat(report.checks()).containsEntry("database", "UP").containsEntry("migrations", "DOWN");
            assertThat(report.body()).containsEntry("status", "DOWN").doesNotContainKey("migrationsAhead");

            // An expand step of a rolling upgrade (MB-14b): the old build still serves.
            var newer = ahead.check();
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
            var report = down.check();
            assertThat(report.ready()).isFalse();
            assertThat(report.checks()).containsEntry("database", "DOWN").containsEntry("migrations", "DOWN");
            assertThat(report.body().toString()).doesNotContain("refused").doesNotContain("Exception");
            assertThat(down.details()).containsEntry("databaseReachable", false).containsKey("databaseError");
        } finally {
            down.destroy();
        }
    }

    @Test
    void aHangingDatabaseIsAnsweredWithinTheTimeoutWithoutPilingUpProbes() {
        var hung = new Readiness(broken(10_000), settings(Duration.ofMillis(300), 0, List.of()), "x_history", "1");
        try {
            long started = System.nanoTime();
            var first = hung.check();
            var second = hung.check(); // waits for the probe still running, starts no second one
            long millis = (System.nanoTime() - started) / 1_000_000;
            assertThat(first.checks()).containsEntry("database", "DOWN");
            assertThat(second.checks()).containsEntry("database", "DOWN");
            assertThat(millis).as("two checks against a hanging database").isLessThan(3_000);
            assertThat(hung.details()).containsEntry("databaseError", "Timeout");
        } finally {
            hung.destroy();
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
            assertThat(roomy.check().checks()).containsEntry("disk", "UP");
            assertThat(full.check().checks()).containsEntry("disk", "DOWN");
            assertThat(full.check().ready()).isFalse();
            assertThat(missing.disks()).singleElement().satisfies(d -> {
                assertThat(d.ok()).isFalse();
                assertThat(d.freeMb()).isEqualTo(-1);
            });
            assertThat(missing.check().checks()).containsEntry("disk", "DOWN");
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
    void theHistoryTableNameMustBeAPlainIdentifier() {
        assertThatThrownBy(() -> new Readiness(dataSource, quick(), "history; DROP TABLE users", "1"))
                .isInstanceOf(IllegalStateException.class);
    }
}
