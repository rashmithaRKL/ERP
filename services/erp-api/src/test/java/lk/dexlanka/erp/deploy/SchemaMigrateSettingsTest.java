package lk.dexlanka.erp.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** MB-1b: the migrate step's environment (no database needed). */
class SchemaMigrateSettingsTest {
    private static SchemaMigrate.Settings settings(Map<String, String> env) {
        return SchemaMigrate.Settings.from(env::get);
    }

    private static Map<String, String> env(String... pairs) {
        var map = new HashMap<String, String>();
        map.put("DATABASE_URL", "jdbc:postgresql://db:5432/dexlanka");
        map.put("DATABASE_MIGRATION_PASSWORD", "migration-secret");
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }

    @Test
    void defaultsToTheDeploymentRoleNamesAndNeverPrintsThePassword() {
        var s = settings(env());
        assertThat(s.migrationRole()).isEqualTo("dexlanka_owner");
        assertThat(s.runtimeRole()).isEqualTo("dexlanka_app");
        assertThat(s.migrationPassword()).isEqualTo("migration-secret");
        assertThat(s.toString()).doesNotContain("migration-secret");
    }

    @Test
    void readsThePasswordFromADockerSecretFile(@TempDir Path dir) throws Exception {
        var file = dir.resolve("migration-password");
        Files.writeString(file, "from-the-file\n");
        var e = env("DATABASE_MIGRATION_USER", "erp_demo_owner", "DATABASE_RUNTIME_USER", "erp_demo_app");
        e.remove("DATABASE_MIGRATION_PASSWORD");
        e.put("DATABASE_MIGRATION_PASSWORD_FILE", file.toString());
        var s = settings(e);
        assertThat(s.migrationPassword()).isEqualTo("from-the-file");
        assertThat(s.migrationRole()).isEqualTo("erp_demo_owner");
        assertThat(s.runtimeRole()).isEqualTo("erp_demo_app");
    }

    @Test
    void refusesUnsafeOrIncompleteSettings() {
        assertThatThrownBy(() -> settings(env("DATABASE_URL", ""))).hasMessageContaining("DATABASE_URL");
        assertThatThrownBy(() -> settings(env("DATABASE_URL", "jdbc:mysql://db/dexlanka")))
                .hasMessageContaining("DATABASE_URL");
        assertThatThrownBy(() -> settings(env("DATABASE_MIGRATION_PASSWORD", "")))
                .hasMessageContaining("Set DATABASE_MIGRATION_PASSWORD");
        assertThatThrownBy(() -> settings(env("DATABASE_MIGRATION_PASSWORD_FILE", "/run/secrets/x")))
                .hasMessageContaining("not both");
        assertThatThrownBy(() -> settings(env("DATABASE_RUNTIME_USER", "dexlanka_owner")))
                .hasMessageContaining("must be different roles");
        for (String bad :
                new String[] {"Dexlanka_app", "1app", "app-role", "app\"; DROP TABLE tenants; --", "a".repeat(64)})
            assertThatThrownBy(() -> settings(env("DATABASE_RUNTIME_USER", bad)))
                    .as(bad)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("DATABASE_RUNTIME_USER");
        assertThatThrownBy(() -> settings(env("DATABASE_MIGRATION_USER", "postgres;")))
                .hasMessageContaining("DATABASE_MIGRATION_USER");
    }
}
