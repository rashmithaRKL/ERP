package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OpenRouterAssistantTest {
    private static final AssistantEvidence.Result HELP =
            new AssistantEvidence.Result("Check the lots list.", List.of(), List.of(), false, true);
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void sendsOneFreeTextRequestAndReturnsOnlyTheAnswer() throws Exception {
        var body = new AtomicReference<String>();
        var bearer = new AtomicReference<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/chat/completions", exchange -> {
            try (exchange) {
                body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                bearer.set(exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] response = """
                        {"choices":[{"message":{"content":"Open Inventory and choose Lots."}}]}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var client = client(server, "openrouter/free", "first,second");
            assertThat(client.canExplainLiveData("first")).isTrue();
            assertThat(client.canExplainLiveData("other")).isFalse();
            assertThat(client.explain("Where is my stock?", HELP)).contains("Open Inventory and choose Lots.");
            var sent = json.readTree(body.get());
            assertThat(bearer.get()).isEqualTo("Bearer test-fixture-key");
            assertThat(sent.path("model").asText()).isEqualTo("openrouter/free");
            assertThat(sent.path("provider").path("max_price").path("prompt").asInt(-1))
                    .isZero();
            assertThat(sent.path("provider")
                            .path("max_price")
                            .path("completion")
                            .asInt(-1))
                    .isZero();
            assertThat(sent.path("provider").path("data_collection").asText()).isEqualTo("deny");
            assertThat(sent.path("provider").path("zdr").asBoolean()).isTrue();
            assertThat(sent.path("messages").path(1).path("content").asText()).contains("Where is my stock?");
            assertThat(body.get()).doesNotContain("test-fixture-key");
            assertThat(sent.has("tools")).isFalse();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void declinesPaidModelsAndHandlesFreeQuotaFailures() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/chat/completions", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(429, -1);
            }
        });
        server.start();
        try {
            assertThat(client(server, "openai/gpt-4o", "").configured()).isFalse();
            assertThat(client(server, "openai/gpt-4o", "").explain("Help", HELP))
                    .isEmpty();
            var free = client(server, "google/gemma-4-31b-it:free", "");
            assertThat(free.configured()).isTrue();
            assertThat(free.explain("Help", HELP)).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    private OpenRouterAssistant client(HttpServer server, String model, String liveTenants) {
        return new OpenRouterAssistant(
                json,
                HttpClient.newHttpClient(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1/chat/completions"),
                "test-fixture-key",
                model,
                liveTenants);
    }
}
