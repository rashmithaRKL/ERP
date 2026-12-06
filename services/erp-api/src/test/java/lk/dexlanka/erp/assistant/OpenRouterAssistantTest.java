package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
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
            var live = new AssistantEvidence.Result("Verified stock", List.of(), List.of(), true, true);
            assertThat(client.explain("Where is my stock?", live))
                    .contains(
                            new OpenRouterAssistant.Explanation("Open Inventory and choose Lots.", "openrouter/free"));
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

            assertThat(client.explain("private fixture entered in the question", HELP))
                    .isPresent();
            var publicRequest = json.readTree(body.get());
            assertThat(publicRequest
                            .path("provider")
                            .path("max_price")
                            .path("request")
                            .asInt(-1))
                    .isZero();
            assertThat(publicRequest.path("provider").has("zdr")).isFalse();
            assertThat(publicRequest.path("messages").path(1).path("content").asText())
                    .contains("Check the lots list.")
                    .doesNotContain("private fixture", "Verified stock");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void retriesWithTheNextModelAfterRateLimitAndTruncation() throws Exception {
        var models = new ArrayList<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/chat/completions", exchange -> {
            try (exchange) {
                var sent = json.readTree(exchange.getRequestBody());
                models.add(sent.path("model").asText());
                if (models.size() == 1) exchange.sendResponseHeaders(429, -1);
                else if (models.size() == 2) respond(exchange, """
                        {"choices":[{"message":{"content":"A cut-off answer"},"finish_reason":"length"}]}
                        """);
                else respond(exchange, """
                        {"model":"nvidia/nemotron-3.5-lightning:free","choices":[{"message":{"content":"Open Lots."},"finish_reason":"stop"}]}
                        """);
            }
        });
        server.start();
        try {
            var client = client(server, OpenRouterModels.DEFAULT, "");
            var expected = new OpenRouterAssistant.Explanation("Open Lots.", "nvidia/nemotron-3.5-lightning:free");
            assertThat(client.explain("Where do I check stock?", HELP)).contains(expected);
            assertThat(client.explain("Where do I check stock?", HELP)).contains(expected);
            assertThat(models)
                    .containsExactly(
                            OpenRouterModels.DEFAULT,
                            "google/gemma-4-31b-it:free",
                            "nvidia/nemotron-3.5-lightning:free",
                            "nvidia/nemotron-3.5-lightning:free");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void keepsFallbackBoundedAndRotatesPastFailedModels() throws Exception {
        var models = new ArrayList<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/chat/completions", exchange -> {
            try (exchange) {
                models.add(
                        json.readTree(exchange.getRequestBody()).path("model").asText());
                exchange.sendResponseHeaders(503, -1);
            }
        });
        server.start();
        try {
            var client = client(server, OpenRouterModels.DEFAULT, "");
            assertThat(client.explain("Help", HELP)).isEmpty();
            assertThat(models).hasSize(4);
            assertThat(client.explain("Help", HELP)).isEmpty();
            assertThat(models).hasSize(8).doesNotHaveDuplicates();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stopsForRejectedCredentialsAndDeclinesSpecializedOrPaidModels() throws Exception {
        var calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/chat/completions", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                exchange.sendResponseHeaders(401, -1);
            }
        });
        server.start();
        try {
            for (String model : List.of(
                    "openai/gpt-4o",
                    "nvidia/nemotron-3.5-embed-1b:free",
                    "respan/span-01-lite:free",
                    "fish-audio/transcribe-2-pro:free",
                    "heygen/heygen-voice-1-turbo:free")) {
                var unfit = client(server, model, "");
                assertThat(unfit.configured()).isFalse();
                assertThat(unfit.explain("Help", HELP)).isEmpty();
            }
            assertThat(client(server, "stealth/tinsel-alpha", "").configured()).isTrue();
            assertThat(client(server, "google/gemma-4-31b-it:free", "").explain("Help", HELP))
                    .isEmpty();
            assertThat(calls).hasValue(1);
            assertThat(OpenRouterModels.chatPool(OpenRouterModels.DEFAULT))
                    .hasSize(14)
                    .doesNotHaveDuplicates()
                    .endsWith(OpenRouterModels.FREE_ROUTER);
        } finally {
            server.stop(0);
        }
    }

    private static void respond(HttpExchange exchange, String json) throws IOException {
        byte[] response = json.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, response.length);
        exchange.getResponseBody().write(response);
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
