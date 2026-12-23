package lk.dexlanka.erp.operations;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** MB-14a: the logging context keys, their clean-up and the scope a background task restores. Plain unit test. */
class LogContextTest {
    @AfterEach
    void clear() {
        MDC.clear();
    }

    @Test
    void openSetsAllFourKeysAndCloseRestoresWhatWasThereBefore() {
        MDC.put(LogContext.REQUEST_ID, "outer-request-id");
        MDC.put("unrelated", "kept");
        try (var scope = LogContext.open("job-1-1", "tenant-1", null, "JOB TEST_KIND")) {
            assertThat(MDC.get(LogContext.REQUEST_ID)).isEqualTo("job-1-1");
            assertThat(MDC.get(LogContext.TENANT_ID)).isEqualTo("tenant-1");
            assertThat(MDC.get(LogContext.USER_ID)).isNull();
            assertThat(MDC.get(LogContext.ROUTE)).isEqualTo("JOB TEST_KIND");
        }
        assertThat(MDC.get(LogContext.REQUEST_ID)).isEqualTo("outer-request-id");
        assertThat(MDC.get(LogContext.TENANT_ID)).isNull();
        assertThat(MDC.get(LogContext.ROUTE)).isNull();
        assertThat(MDC.get("unrelated")).isEqualTo("kept");
    }

    @Test
    void identityAndClearTouchOnlyTheirOwnKeys() {
        MDC.put("unrelated", "kept");
        LogContext.put(LogContext.REQUEST_ID, "request-12345678");
        LogContext.identity("tenant-2", "user-2");
        assertThat(MDC.get(LogContext.TENANT_ID)).isEqualTo("tenant-2");
        assertThat(MDC.get(LogContext.USER_ID)).isEqualTo("user-2");
        LogContext.identity(null, " ");
        assertThat(MDC.get(LogContext.TENANT_ID)).isNull();
        assertThat(MDC.get(LogContext.USER_ID)).isNull();
        LogContext.clear();
        assertThat(MDC.get(LogContext.REQUEST_ID)).isNull();
        assertThat(MDC.get("unrelated")).isEqualTo("kept");
    }

    @Test
    void valuesAreCutAndControlCharactersReplacedSoALogLineCannotBeForged() {
        LogContext.put(LogContext.ROUTE, "GET /api/x\r\n2026-12-22 ERROR forged line");
        assertThat(MDC.get(LogContext.ROUTE)).isEqualTo("GET /api/x__2026-12-22 ERROR forged line");
        LogContext.put(LogContext.ROUTE, "y".repeat(500));
        assertThat(MDC.get(LogContext.ROUTE)).hasSize(LogContext.MAX_VALUE);
        assertThat(LogContext.clean("plain")).isEqualTo("plain");
    }
}
