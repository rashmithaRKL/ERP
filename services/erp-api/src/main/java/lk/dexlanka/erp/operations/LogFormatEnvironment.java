package lk.dexlanka.erp.operations;

import java.util.Locale;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * MB-14a: {@code app.log-format} ({@code APP_LOG_FORMAT}) chooses the console log format before logging starts:
 * {@code text} (the default: the plain pattern of local runs, the demo and the tests) or {@code json} (one JSON object
 * per line in Elastic Common Schema, Spring Boot's built-in structured logging, carrying the {@link LogContext} keys as
 * fields). {@code ecs}, {@code logstash} and {@code gelf} name a JSON layout directly. The {@code staging} profile turns
 * JSON on (application-staging.yml). Any other value stops the start with a message, as Spring Boot does for an unknown
 * structured format. An explicit {@code logging.structured.format.console} is left alone.
 *
 * <p>Registered in {@code META-INF/spring.factories}; runs right after the configuration files are loaded (so a profile
 * file can set it) and before the logging system is initialized.
 */
public class LogFormatEnvironment implements EnvironmentPostProcessor, Ordered {
    static final String PROPERTY = "app.log-format";
    static final String TARGET = "logging.structured.format.console";
    static final String SOURCE = "dexlankaLogFormat";

    @Override
    public int getOrder() {
        return ConfigDataEnvironmentPostProcessor.ORDER + 1;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String format = structuredFormat(environment.getProperty(PROPERTY));
        if (format == null || environment.containsProperty(TARGET)) return;
        environment.getPropertySources().addFirst(new MapPropertySource(SOURCE, Map.of(TARGET, format)));
    }

    /** The Spring Boot structured format for an {@code app.log-format} value, or null for plain text. */
    static String structuredFormat(String value) {
        if (value == null || value.isBlank()) return null;
        return switch (value.strip().toLowerCase(Locale.ROOT)) {
            case "text", "plain" -> null;
            case "json", "ecs" -> "ecs";
            case "logstash" -> "logstash";
            case "gelf" -> "gelf";
            default ->
                throw new IllegalStateException(
                        "APP_LOG_FORMAT (app.log-format) must be text or json (or ecs, logstash, gelf), not '"
                                + value.strip() + "'");
        };
    }
}
