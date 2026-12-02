package lk.dexlanka.erp.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.core.env.Environment;

/**
 * V35: the API reads the Windows production configuration file (the real template in {@code deploy/windows/templates},
 * JSON through the YAML loader) and its secrets folder (a config tree) in the normal profile only. Boots a bare
 * environment (no beans, no database) with the real {@code application.yml}.
 */
class ProductionConfigTest {
    @TempDir
    Path root;

    /** Writes the template as Install-ErpLayout.ps1 would, plus two secret files, and returns the config file. */
    Path install() throws Exception {
        Path template = Path.of("../../deploy/windows/templates/dexlanka.json");
        if (!Files.exists(template)) template = Path.of("deploy/windows/templates/dexlanka.json");
        String data = root.toString().replace('\\', '/');
        String json = Files.readString(template, StandardCharsets.UTF_8)
                .replace("{{DATA_ROOT}}", data)
                .replace("{{PROGRAM_ROOT}}", data + "/program")
                .replace("{{JAVA_EXE}}", "java")
                .replace("{{PG_BIN}}", data + "/pgsql/bin")
                .replace("{{PG_PORT}}", "55432")
                .replace("{{API_PORT}}", "18080")
                .replace("{{BOOTSTRAP_EMAIL}}", "owner@example.test");
        Path config = root.resolve("config/dexlanka.json");
        Files.createDirectories(config.getParent());
        Files.writeString(config, json);
        Path secrets = root.resolve("keys/api");
        Files.createDirectories(secrets);
        Files.writeString(secrets.resolve("spring.datasource.password"), "runtime-secret-from-file\n");
        Files.writeString(secrets.resolve("app.mfa.encryption-key"), "a2V5LWZyb20tZmlsZS1rZXktZnJvbS1maWxlLWtleS0=");
        return config;
    }

    static Environment boot(Path config, String... profiles) {
        // Keep this bare application away from the JVM-wide logging setup that the shared test context uses
        // (logging.file.name in the template would otherwise open a log file).
        String key = LoggingSystem.SYSTEM_PROPERTY;
        String previous = System.getProperty(key);
        System.setProperty(key, LoggingSystem.NONE);
        try (var context = new SpringApplicationBuilder(Object.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false)
                .profiles(profiles)
                .run("--DEXLANKA_CONFIG=" + config.toString().replace('\\', '/'))) {
            return context.getEnvironment();
        } finally {
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
        }
    }

    @Test
    void theNormalProfileReadsTheConfigurationFileAndItsSecretFiles() throws Exception {
        Path config = install();
        var env = boot(config);
        assertThat(env.getProperty("spring.datasource.url")).isEqualTo("jdbc:postgresql://127.0.0.1:55432/dexlanka");
        assertThat(env.getProperty("spring.datasource.username")).isEqualTo("dexlanka_app");
        assertThat(env.getProperty("spring.datasource.password")).isEqualTo("runtime-secret-from-file");
        assertThat(env.getProperty("app.mfa.encryption-key")).startsWith("a2V5LWZyb20t");
        assertThat(env.getProperty("app.backup.status-file"))
                .isEqualTo(root.toString().replace('\\', '/') + "/status/backup-status.json");
        assertThat(env.getProperty("server.port")).isEqualTo("18080");
        assertThat(env.getProperty("server.address")).isEqualTo("127.0.0.1");
        assertThat(env.getProperty("app.bootstrap-email")).isEqualTo("owner@example.test");
        // Secure defaults from application.yml stay in force.
        assertThat(env.getProperty("app.mfa.required-for-admins")).isEqualTo("true");
        assertThat(env.getProperty("server.servlet.session.cookie.secure")).isEqualTo("true");
    }

    @Test
    void theDemoAndTestProfilesNeverReadIt() throws Exception {
        Path config = install();
        for (String profile : new String[] {"test", "demo"}) {
            var env = boot(config, profile);
            assertThat(env.getProperty("spring.datasource.password"))
                    .as(profile)
                    .isNotEqualTo("runtime-secret-from-file");
            assertThat(env.getProperty("app.backup.status-file"))
                    .as(profile)
                    .doesNotContain(root.toString().replace('\\', '/'));
        }
    }

    @Test
    void aMissingConfigurationFileIsOptional() {
        var env = boot(root.resolve("absent.json"));
        assertThat(env.getProperty("spring.datasource.url")).isEqualTo("jdbc:postgresql://127.0.0.1:5432/dexlanka");
    }
}
