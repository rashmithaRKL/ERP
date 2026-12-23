package lk.dexlanka.erp.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collections;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/**
 * MB-14a: {@code APP_LOG_FORMAT} switches Spring Boot's built-in structured logging on before logging starts; text is
 * the default and the staging profile turns JSON on. Plain unit test (no Spring context).
 */
class LogFormatEnvironmentTest {
    /** Without the machine's environment variables, so an {@code APP_LOG_FORMAT} of the developer cannot interfere. */
    private static StandardEnvironment environment(Map<String, Object> properties) {
        var environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addFirst(new MapPropertySource("test", properties));
        return environment;
    }

    private static String applied(Map<String, Object> properties) {
        var environment = environment(properties);
        new LogFormatEnvironment().postProcessEnvironment(environment, new SpringApplication());
        return environment.getProperty(LogFormatEnvironment.TARGET);
    }

    @Test
    void jsonSelectsElasticCommonSchemaAndTextLeavesThePlainPattern() {
        assertThat(applied(Map.of("app.log-format", "json"))).isEqualTo("ecs");
        assertThat(applied(Map.of("app.log-format", " JSON "))).isEqualTo("ecs");
        assertThat(applied(Map.of("app.log-format", "logstash"))).isEqualTo("logstash");
        assertThat(applied(Map.of("app.log-format", "text"))).isNull();
        assertThat(applied(Map.of("app.log-format", ""))).isNull();
        assertThat(applied(Map.of())).isNull();
    }

    @Test
    void anExplicitStructuredFormatIsLeftAlone() {
        assertThat(applied(Map.of("app.log-format", "json", LogFormatEnvironment.TARGET, "gelf")))
                .isEqualTo("gelf");
    }

    @Test
    void anUnknownFormatStopsTheStartWithAMessage() {
        assertThatThrownBy(() -> applied(Map.of("app.log-format", "xml")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_LOG_FORMAT")
                .hasMessageContaining("xml");
    }

    @Test
    void itRunsAfterTheConfigFilesAndIsRegisteredForSpringBoot() throws Exception {
        assertThat(new LogFormatEnvironment().getOrder()).isGreaterThan(ConfigDataEnvironmentPostProcessor.ORDER);
        boolean registered = false;
        for (var url : Collections.list(getClass().getClassLoader().getResources("META-INF/spring.factories"))) {
            var factories = new Properties();
            try (var in = url.openStream()) {
                factories.load(in);
            }
            String names = factories.getProperty(EnvironmentPostProcessor.class.getName(), "");
            if (names.contains(LogFormatEnvironment.class.getName())) registered = true;
        }
        assertThat(registered).as("listed in META-INF/spring.factories").isTrue();
    }

    @Test
    void textIsTheDefaultAndStagingTurnsJsonOnWithTheDemoOff() throws Exception {
        var loader = new YamlPropertySourceLoader();
        var application = loader.load("application", new ClassPathResource("application.yml"))
                .getFirst();
        assertThat(application.getProperty("app.log-format")).hasToString("${APP_LOG_FORMAT:text}");
        var staging = loader.load("staging", new ClassPathResource("application-staging.yml"))
                .getFirst();
        assertThat(staging.getProperty("app.log-format")).hasToString("${APP_LOG_FORMAT:json}");
        assertThat(staging.getProperty("app.demo")).hasToString("false");
        assertThat(staging.getProperty("app.hosted-demo")).hasToString("false");
        // Staging keeps the secure defaults of application.yml: it never switches Flyway on or licensing off.
        assertThat(staging.getProperty("spring.flyway.enabled")).isNull();
        assertThat(staging.getProperty("app.licensing.enforce")).isNull();

        var environment = environment(Map.of());
        environment.getPropertySources().addLast(staging);
        new LogFormatEnvironment().postProcessEnvironment(environment, new SpringApplication());
        assertThat(environment.getProperty(LogFormatEnvironment.TARGET)).isEqualTo("ecs");
    }
}
