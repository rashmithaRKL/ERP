package lk.dexlanka.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import lk.dexlanka.erp.platform.FieldAccess;
import org.junit.jupiter.api.Test;

/**
 * Security hardening review, 22 December 2026 (H2): an encoded spelling of {@code /api} ({@code /%61pi/...}) is routed
 * to the same handlers, so a role without cost visibility must not receive cost fields through it. Before the fix the
 * redaction was skipped whenever the raw request URI did not start with {@code /api/}.
 */
class EncodedPathFieldAccessTest extends RoutingTestBase {
    private final ObjectMapper mapper = new ObjectMapper();

    private static void collect(Object node, Set<String> keys) {
        if (node instanceof Map<?, ?> map)
            map.forEach((key, value) -> {
                keys.add(String.valueOf(key));
                collect(value, keys);
            });
        else if (node instanceof Collection<?> values) values.forEach(value -> collect(value, keys));
    }

    @Test
    void anEncodedApiPathGivesAnOperatorNoCostField() throws Exception {
        var hidden = FieldAccess.hiddenFields(operator.role());
        assertThat(hidden).contains("unit_cost", "standard_cost");
        for (String path : List.of("/%61pi/state?days=14", "/%61pi/inventory/lots", "/%61pi/items")) {
            var response = mvc.perform(get(URI.create(path)).with(as(operator)))
                    .andReturn()
                    .getResponse();
            if (response.getStatus() == 400 || response.getStatus() == 403) continue;
            assertThat(response.getStatus()).as(path).isEqualTo(200);
            var keys = new TreeSet<String>();
            collect(mapper.readValue(response.getContentAsString(), Object.class), keys);
            var leaked = new ArrayList<>(keys);
            leaked.retainAll(hidden);
            assertThat(leaked)
                    .as("cost fields an operator receives from " + path)
                    .isEmpty();
        }
    }
}
