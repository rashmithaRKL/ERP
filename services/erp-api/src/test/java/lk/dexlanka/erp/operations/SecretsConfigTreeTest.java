package lk.dexlanka.erp.operations;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/**
 * MB-14a: the secrets arrive as files of a config tree ({@code SPRING_CONFIG_IMPORT=configtree:/run/secrets/}, one file
 * per secret named like its environment variable) or as environment variables. A config-tree key such as {@code
 * MFA_ENCRYPTION_KEY} never relaxed-binds to {@code app.mfa.encryption-key}, so application.yml names each secret in an
 * explicit placeholder; this test resolves application.yml against a real config tree. Plain unit test.
 */
class SecretsConfigTreeTest {
    /** Secret file (and environment variable) name → the property application.yml fills from it. */
    private static final Map<String, String> SECRETS = Map.of(
            "DATABASE_PASSWORD", "spring.datasource.password",
            "BOOTSTRAP_PASSWORD", "app.bootstrap-password",
            "MFA_ENCRYPTION_KEY", "app.mfa.encryption-key",
            "OPENROUTER_API_KEY", "app.assistant.openrouter-api-key",
            "PLATFORM_OPERATOR_PASSWORD", "app.platform-operator.password");

    private static PropertySource<?> applicationYml() throws Exception {
        return new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .getFirst();
    }

    /** application.yml under {@code overrides}, without the machine's own environment variables. */
    private static StandardEnvironment environment(PropertySource<?> overrides) throws Exception {
        var environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        if (overrides != null) environment.getPropertySources().addFirst(overrides);
        environment.getPropertySources().addLast(applicationYml());
        return environment;
    }

    @Test
    void everySecretIsAnExplicitPlaceholderWithTheCurrentEmptyDefault() throws Exception {
        var application = applicationYml();
        SECRETS.forEach((name, property) ->
                assertThat(application.getProperty(property)).as(property).hasToString("${" + name + ":}"));
    }

    @Test
    void aConfigTreeFileFillsItsSecretWithTheTrailingNewLineRemoved(@TempDir Path secrets) throws Exception {
        for (String name : SECRETS.keySet())
            Files.writeString(secrets.resolve(name), name.toLowerCase(Locale.ROOT) + "-from-file\n");
        var tree = new ConfigTreePropertySource(
                "configtree", secrets, ConfigTreePropertySource.Option.AUTO_TRIM_TRAILING_NEW_LINE);
        var environment = environment(tree);
        SECRETS.forEach((name, property) -> assertThat(environment.getProperty(property))
                .as(property)
                .isEqualTo(name.toLowerCase(Locale.ROOT) + "-from-file"));
    }

    @Test
    void environmentVariablesStillWorkAndAbsentSecretsStayEmpty() throws Exception {
        var variables = new MapPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                Map.of("MFA_ENCRYPTION_KEY", "key-from-variable", "OPENROUTER_API_KEY", "router-from-variable"));
        var environment = environment(variables);
        assertThat(environment.getProperty("app.mfa.encryption-key")).isEqualTo("key-from-variable");
        assertThat(environment.getProperty("app.assistant.openrouter-api-key")).isEqualTo("router-from-variable");
        assertThat(environment.getProperty("app.bootstrap-password")).isEmpty();
        assertThat(environment.getProperty("app.platform-operator.password")).isEmpty();
        assertThat(environment.getProperty("spring.datasource.password")).isEmpty();
    }
}
