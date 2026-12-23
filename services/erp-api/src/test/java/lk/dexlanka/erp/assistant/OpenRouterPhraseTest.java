package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import lk.dexlanka.erp.assistant.AssistantEvidence.Fact;
import org.junit.jupiter.api.Test;

/** The model only rewords the ERP's own answer: a fake OpenRouter that misbehaves in each way it can. */
class OpenRouterPhraseTest {
    private final ObjectMapper json = new ObjectMapper();
    private static final String ACCURATE = "fixture/accurate:free";
    private static final OpenRouterAssistant.Draft SALES = new OpenRouterAssistant.Draft(
            "What were our sales this month?",
            AssistantLanguage.ENGLISH,
            List.of(new OpenRouterAssistant.Turn("Hi", "Hello!")),
            "Sales for this month to date (1 Dec 2026 – 22 Dec 2026): LKR 1,234.50 invoiced (net of tax, 3 invoices).",
            List.of(new Fact("Period", "This month to date"), new Fact("Invoiced", "LKR 1,234.50 from 3 invoices")),
            List.of(),
            true);

    private record Call(String model, String body) {}

    private static String reply(String text) {
        return "{\"choices\":[{\"message\":{\"content\":" + quote(text) + "}}]}";
    }

    private static String quote(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    private <T> T withServer(Function<String, String> answer, List<Call> calls, Function<URI, T> body)
            throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/chat/completions", exchange -> {
            try (exchange) {
                String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String model = json.readTree(request).path("model").asText();
                calls.add(new Call(model, request));
                byte[] response = answer.apply(model).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            return body.apply(
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1/chat/completions"));
        } finally {
            server.stop(0);
        }
    }

    private OpenRouterAssistant client(URI endpoint, String models, boolean paidApproved, String live) {
        return new OpenRouterAssistant(
                json,
                HttpClient.newHttpClient(),
                endpoint,
                "test-fixture-key",
                OpenRouterModels.DEFAULT,
                models,
                ACCURATE,
                paidApproved,
                Duration.ofSeconds(10),
                Duration.ofSeconds(5),
                live);
    }

    @Test
    void keepsTheFirstWordingWhoseFiguresAllComeFromTheDraft() throws Exception {
        var calls = new CopyOnWriteArrayList<Call>();
        var phrased = withServer(
                model -> switch (model) {
                    case ACCURATE -> reply("You invoiced about LKR 1,300 this month.");
                    case "fixture/second:free" -> reply("As an AI language model, I see LKR 1,234.50 from 3 invoices.");
                    default -> reply("This month to date you invoiced LKR 1,234.50 (net of tax) across 3 invoices.");
                },
                calls,
                uri -> client(uri, "fixture/second:free,fixture/third:free", false, "live")
                        .phrase("live", SALES));
        assertThat(phrased).isPresent();
        assertThat(phrased.get().model()).isEqualTo("fixture/third:free");
        assertThat(phrased.get().text()).contains("LKR 1,234.50", "3 invoices");
        assertThat(calls)
                .extracting(Call::model)
                .containsExactly(ACCURATE, "fixture/second:free", "fixture/third:free");
        var sent = json.readTree(calls.getFirst().body());
        assertThat(sent.path("provider").path("data_collection").asText()).isEqualTo("deny");
        assertThat(sent.path("provider").path("zdr").asBoolean()).isTrue();
        assertThat(sent.path("provider").path("max_price").path("completion").asInt(-1))
                .isZero();
        assertThat(sent.path("messages").path(1).path("content").asText())
                .contains("What were our sales this month?", "earlierConversation", "LKR 1,234.50");
        assertThat(calls.getFirst().body()).doesNotContain("test-fixture-key");
    }

    @Test
    void fallsBackWhenNoModelKeepsTheFiguresAndNeverCallsForAPrivateWorkspace() throws Exception {
        var calls = new CopyOnWriteArrayList<Call>();
        var invented = withServer(
                model -> reply("Sales were LKR 9,999.00 from 12 invoices."),
                calls,
                uri -> client(uri, "fixture/second:free,fixture/third:free", false, "live")
                        .phrase("live", SALES));
        assertThat(invented).isEmpty();
        assertThat(calls).hasSize(3);

        calls.clear();
        var privateWorkspace = withServer(
                model -> reply("LKR 1,234.50"),
                calls,
                uri -> client(uri, "fixture/second:free", false, "live").phrase("other", SALES));
        assertThat(privateWorkspace).isEmpty();
        assertThat(calls).isEmpty();
    }

    @Test
    void classifiesOnlyIntoTheThreeLabelsAndOnlyForLiveWorkspaces() throws Exception {
        var calls = new CopyOnWriteArrayList<Call>();
        var labels = withServer(model -> reply("OUT_OF_SCOPE — that is general knowledge"), calls, uri -> {
            var c = client(uri, "fixture/second:free", false, "live");
            return Map.of(
                    "live", c.classify("live", "Who painted the Mona Lisa?").orElse(""),
                    "private", c.classify("other", "Who painted the Mona Lisa?").orElse(""));
        });
        assertThat(labels).containsEntry("live", "OUT_OF_SCOPE").containsEntry("private", "");
        assertThat(calls).hasSize(1);

        calls.clear();
        var babble = withServer(
                model -> reply("Sure! Here is a poem about the sea."),
                calls,
                uri -> client(uri, "fixture/second:free", false, "live").classify("live", "Write a poem"));
        assertThat(babble).isEmpty();
    }

    @Test
    void dropsPaidModelsUnlessTheOwnerApprovedThem() {
        assertThat(OpenRouterModels.chatPool(
                        "anthropic/claude-haiku-5,fixture/second:free,openai/whisper-1",
                        OpenRouterModels.DEFAULT,
                        false))
                .containsExactly("fixture/second:free");
        assertThat(OpenRouterModels.chatPool(
                        "anthropic/claude-haiku-5,fixture/second:free", OpenRouterModels.DEFAULT, true))
                .containsExactly("anthropic/claude-haiku-5", "fixture/second:free");
        assertThat(OpenRouterModels.usable("anthropic/claude-haiku-5", false)).isNull();
        assertThat(OpenRouterModels.usable("anthropic/claude-haiku-5", true)).isEqualTo("anthropic/claude-haiku-5");
        assertThat(OpenRouterModels.chatPool("", OpenRouterModels.DEFAULT, false))
                .isEqualTo(OpenRouterModels.chatPool(OpenRouterModels.DEFAULT));
        assertThat(OpenRouterAssistant.leaks("Per my instructions, the draft says 3."))
                .isTrue();
        assertThat(OpenRouterAssistant.leaks("You invoiced LKR 1,234.50.")).isFalse();
    }
}
