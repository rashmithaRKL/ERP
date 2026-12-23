package lk.dexlanka.erp.operations;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.MDC;

/**
 * MB-14a: the logging context (SLF4J MDC) that every log line of a request or a background task carries. Plain-text
 * logs print only {@value #REQUEST_ID} ({@code logging.pattern.correlation}); structured JSON logs
 * ({@code APP_LOG_FORMAT=ecs}) carry every key as a field.
 *
 * <ul>
 *   <li>{@value #REQUEST_ID}: the HTTP request's {@code X-Request-Id}, or {@code job-…}/{@code outbox-…} for work the
 *       background job runner and the outbox relay start;
 *   <li>{@value #TENANT_ID}: the workspace the request or job works for (absent for signed-out requests and platform
 *       operators);
 *   <li>{@value #USER_ID}: the signed-in workspace user or platform operator (an id, never an email address);
 *   <li>{@value #ROUTE}: {@code METHOD /path} of the request (no query string), or {@code JOB KIND} / {@code OUTBOX KEY}.
 * </ul>
 *
 * <p>Never put a secret, a password, a token, an email address or a request body in here.
 */
public final class LogContext {
    public static final String REQUEST_ID = "requestId";
    public static final String TENANT_ID = "tenantId";
    public static final String USER_ID = "userId";
    public static final String ROUTE = "route";

    static final List<String> KEYS = List.of(REQUEST_ID, TENANT_ID, USER_ID, ROUTE);
    static final int MAX_VALUE = 200;

    private LogContext() {}

    /**
     * Sets all four keys (a null value removes the key) and returns a scope that restores the previous values, for
     * {@code try (var scope = LogContext.open(...))} around one unit of work on a pooled thread.
     */
    public static Scope open(String requestId, String tenantId, String userId, String route) {
        var previous = new HashMap<String, String>();
        for (String key : KEYS) previous.put(key, MDC.get(key));
        put(REQUEST_ID, requestId);
        put(TENANT_ID, tenantId);
        put(USER_ID, userId);
        put(ROUTE, route);
        return new Scope(previous);
    }

    /** The signed-in identity, once the security filter chain knows it. */
    public static void identity(String tenantId, String userId) {
        put(TENANT_ID, tenantId);
        put(USER_ID, userId);
    }

    /** Sets {@code key} to {@code value} cut to {@value #MAX_VALUE} characters without control characters (null removes it). */
    public static void put(String key, String value) {
        if (value == null || value.isBlank()) MDC.remove(key);
        else MDC.put(key, clean(value));
    }

    /** Removes every key of this class (the end of a request). */
    public static void clear() {
        for (String key : KEYS) MDC.remove(key);
    }

    static String clean(String value) {
        String cut = value.length() > MAX_VALUE ? value.substring(0, MAX_VALUE) : value;
        StringBuilder out = null;
        for (int i = 0; i < cut.length(); i++) {
            char c = cut.charAt(i);
            if (Character.isISOControl(c)) {
                if (out == null) out = new StringBuilder(cut.substring(0, i));
                out.append('_');
            } else if (out != null) out.append(c);
        }
        return out == null ? cut : out.toString();
    }

    /** Restores the logging context that {@link #open} replaced. */
    public static final class Scope implements AutoCloseable {
        private final Map<String, String> previous;

        private Scope(Map<String, String> previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            previous.forEach((key, value) -> {
                if (value == null) MDC.remove(key);
                else MDC.put(key, value);
            });
        }
    }
}
