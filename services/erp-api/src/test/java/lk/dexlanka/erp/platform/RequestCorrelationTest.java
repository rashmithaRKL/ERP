package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.Filter;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * EP-1b: every request has a correlation id (a valid inbound {@code X-Request-Id} or a new one) in the response header
 * and every ProblemDetail; every 5xx leaves exactly one ERROR log line carrying that id.
 */
@ExtendWith(OutputCaptureExtension.class)
class RequestCorrelationTest extends IntegrationTestBase {
    /**
     * Fails on purpose, through the real {@link ApiErrors} advice and {@link RequestCorrelation} filter. A nested class
     * of a test class, so the shared context's component scan skips it; only the standalone MockMvc registers it.
     */
    @RestController
    static class Probe {
        private final Store s;

        Probe(Store s) {
            this.s = s;
        }

        @PostMapping("/probe/database")
        void database() {
            s.db().update("UPDATE no_such_table SET x=1");
        }

        @PostMapping("/probe/bug")
        void bug() {
            throw new IllegalStateException("probe bug: internal detail that must not reach the client");
        }
    }

    MockMvc standalone(Filter... extra) {
        var builder = MockMvcBuilders.standaloneSetup(new Probe(s))
                .setControllerAdvice(new ApiErrors())
                .addFilters(new RequestCorrelation(new TrustedProxies("127.0.0.0/8,::1")));
        for (var f : extra) builder.addFilters(f);
        return builder.build();
    }

    static String requestId(MvcResult result) {
        return result.getResponse().getHeader(RequestCorrelation.HEADER);
    }

    static long errorLines(CapturedOutput output, String id) {
        return output.getAll()
                .lines()
                .filter(l -> l.contains(" ERROR ") && l.contains(id))
                .count();
    }

    @Test
    void aForcedDatabase500IsLoggedOnceWithTheIdReturnedToTheClient(CapturedOutput output) throws Exception {
        var result = standalone()
                .perform(post("/probe/database"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value(ApiErrors.UNEXPECTED))
                .andReturn();
        String id = requestId(result);
        assertThat(id).matches("[0-9a-f-]{36}");
        assertThat(s.decode(result.getResponse().getContentAsString())).containsEntry("requestId", id);
        assertThat(errorLines(output, id)).isEqualTo(1);
        assertThat(output.getAll()).contains("no_such_table"); // the stack trace stays in the server log
        assertThat(result.getResponse().getContentAsString()).doesNotContain("no_such_table");
    }

    @Test
    void anyUnexpectedExceptionIsA500ProblemLoggedWithTheInboundId(CapturedOutput output) throws Exception {
        String inbound = "edge-" + id();
        var result = standalone()
                .perform(post("/probe/bug").header(RequestCorrelation.HEADER, inbound))
                .andExpect(status().isInternalServerError())
                .andExpect(header().string(RequestCorrelation.HEADER, inbound))
                .andExpect(jsonPath("$.requestId").value(inbound))
                .andExpect(jsonPath("$.detail").value(ApiErrors.UNEXPECTED))
                .andReturn();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("internal detail");
        assertThat(errorLines(output, inbound)).isEqualTo(1);
        assertThat(output.getAll()).contains("probe bug: internal detail");
    }

    @Test
    void aFailureOutsideTheControllersIsAlsoAnswered500WithTheId(CapturedOutput output) throws Exception {
        Filter broken = (req, res, chain) -> {
            throw new IllegalStateException("broken filter");
        };
        var result = standalone(broken)
                .perform(get("/probe/anything"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andReturn();
        String id = requestId(result);
        assertThat(s.decode(result.getResponse().getContentAsString()))
                .containsEntry("requestId", id)
                .containsEntry("status", 500);
        assertThat(errorLines(output, id)).isEqualTo(1);
    }

    @Test
    void validInboundIdsAreKeptAndEveryProblemCarriesTheId() throws Exception {
        String inbound = "req-" + id();
        mvc.perform(get("/api/health").header(RequestCorrelation.HEADER, inbound))
                .andExpect(status().isOk())
                .andExpect(header().string(RequestCorrelation.HEADER, inbound));
        // Too short, bad characters or too long: replaced by a new id.
        for (String bad : new String[] {"short", "has space in it", "x".repeat(129), "<script>alert(1)</script>"}) {
            var result = mvc.perform(get("/api/health").header(RequestCorrelation.HEADER, bad))
                    .andReturn();
            assertThat(requestId(result)).isNotEqualTo(bad).matches("[0-9a-f-]{36}");
        }
        // A 4xx problem from Spring Boot's own handler carries the id too.
        var actor = createUser(createTenant().id(), "PLANNER");
        var result = mvc.perform(get("/api/unknown-route").with(as(actor)).header(RequestCorrelation.HEADER, inbound))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.requestId").value(inbound))
                .andReturn();
        assertThat(requestId(result)).isEqualTo(inbound);
        // Business-rule conflicts (Store.require) too.
        var admin = createUser(createTenant().id(), "ADMIN");
        mvc.perform(commandRequest("/api/admin/periods/reopen", Map.of("reason", "Nothing is closed in this one"))
                        .with(as(admin))
                        .header(RequestCorrelation.HEADER, inbound))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.requestId").value(inbound));
    }
}
