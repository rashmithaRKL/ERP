package lk.dexlanka.erp.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.operations.LogContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/**
 * MB-14a: one relay pass of the outbox runs with one {@code outbox-…} id and the consumer as its route in the logging
 * context, one consumer's failure does not stop the next, and the context is cleared afterwards. Plain unit test (the
 * deliveries themselves run as background jobs, covered by BackgroundJobLogContextTest).
 */
class OutboxRelayLogContextTest {
    @AfterEach
    void clear() {
        MDC.clear();
    }

    private static OutboxConsumer consumer(OutboxDeliveryService deliveries, String key) {
        return new OutboxConsumer(deliveries, key, Set.of("TEST_EVENT")) {
            @Override
            protected void receive(OutboxEvent event) {}
        };
    }

    @Test
    void eachConsumerOfAPassIsRelayedUnderOneIdWithItsOwnRoute() {
        var deliveries = mock(OutboxDeliveryService.class);
        var a = consumer(deliveries, "LOG_CONTEXT_A");
        var b = consumer(deliveries, "LOG_CONTEXT_B");
        var seen = new ArrayList<Map<String, String>>();
        when(deliveries.relay(any())).thenAnswer(invocation -> {
            var copy = MDC.getCopyOfContextMap();
            seen.add(copy == null ? Map.of() : new HashMap<>(copy));
            if (invocation.getArgument(0) == a) throw new IllegalStateException("relay failure for the test");
            return 0;
        });

        new OutboxRelay(deliveries, List.of(a, b)).poll();

        assertThat(seen).hasSize(2);
        assertThat(seen.get(0)).containsEntry(LogContext.ROUTE, "OUTBOX LOG_CONTEXT_A");
        assertThat(seen.get(1)).containsEntry(LogContext.ROUTE, "OUTBOX LOG_CONTEXT_B");
        assertThat(seen.get(0).get(LogContext.REQUEST_ID))
                .startsWith("outbox-")
                .isEqualTo(seen.get(1).get(LogContext.REQUEST_ID));
        assertThat(seen.get(0)).doesNotContainKeys(LogContext.TENANT_ID, LogContext.USER_ID);
        assertThat(MDC.get(LogContext.REQUEST_ID)).isNull();
        assertThat(MDC.get(LogContext.ROUTE)).isNull();
    }

    @Test
    void aPassWithoutConsumersDoesNothing() {
        var deliveries = mock(OutboxDeliveryService.class);
        new OutboxRelay(deliveries, List.of()).poll();
        verify(deliveries, never()).relay(any());
    }
}
