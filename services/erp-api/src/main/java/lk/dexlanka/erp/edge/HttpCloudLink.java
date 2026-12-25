package lk.dexlanka.erp.edge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * V126: {@link CloudLink} over HTTPS with the JDK client (no new dependency). The credential travels only in the
 * {@code Authorization} header and is never logged: log lines name the path and the status.
 */
public class HttpCloudLink implements CloudLink {
    private static final Logger log = LoggerFactory.getLogger(HttpCloudLink.class);
    static final Duration CONNECT = Duration.ofSeconds(5);
    static final Duration TIMEOUT = Duration.ofSeconds(25);

    private final URI base;
    private final HttpClient http;
    private final ObjectMapper json;

    public HttpCloudLink(EdgeSettings settings, HttpClient http, ObjectMapper json) {
        this.base = URI.create(settings.cloud() + "/edge-api/v1");
        this.http = http;
        this.json = json;
    }

    public static HttpClient client() {
        return HttpClient.newBuilder()
                .connectTimeout(CONNECT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public JsonNode pair(JsonNode body) {
        return call("POST", "/pair", null, body);
    }

    @Override
    public JsonNode heartbeat(String credential, JsonNode body) {
        return call("POST", "/heartbeat", credential, body);
    }

    @Override
    public JsonNode pack(String credential, String registerId) {
        return call(
                "GET", "/pack?registerId=" + URLEncoder.encode(registerId, StandardCharsets.UTF_8), credential, null);
    }

    @Override
    public JsonNode block(String credential, String registerId) {
        return call("POST", "/blocks", credential, json.createObjectNode().put("registerId", registerId));
    }

    @Override
    public JsonNode forward(String credential, JsonNode body) {
        return call("POST", "/sales", credential, body);
    }

    @Override
    public JsonNode finish(String credential, JsonNode body) {
        return call("POST", "/syncs", credential, body);
    }

    private JsonNode call(String method, String path, String credential, JsonNode body) {
        var request =
                HttpRequest.newBuilder(URI.create(base + path)).timeout(TIMEOUT).header("Accept", "application/json");
        if (credential != null) request.header("Authorization", "Bearer " + credential);
        if (body != null)
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        else request.method(method, HttpRequest.BodyPublishers.noBody());
        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            log.debug(
                    "Cloud {} {} unreachable: {}",
                    method,
                    strip(path),
                    e.getClass().getSimpleName());
            throw new CloudException(0, "CLOUD_UNREACHABLE", "The cloud could not be reached");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CloudException(0, "CLOUD_UNREACHABLE", "Interrupted");
        }
        int status = response.statusCode();
        if (status == 502 || status == 503 || status == 504) {
            log.debug("Cloud {} {} answered {}", method, strip(path), status);
            throw new CloudException(0, "CLOUD_UNREACHABLE", "The cloud answered " + status);
        }
        JsonNode answer;
        try {
            answer = response.body() == null || response.body().isBlank()
                    ? json.createObjectNode()
                    : json.readTree(response.body());
        } catch (IOException e) {
            throw new CloudException(status >= 400 ? status : 0, "BAD_ANSWER", "The cloud's answer was not JSON");
        }
        if (status >= 400) {
            log.info("Cloud {} {} refused with {}", method, strip(path), status);
            throw new CloudException(
                    status,
                    answer.path("code").asText("HTTP_" + status),
                    answer.path("detail").asText("The cloud refused the request (" + status + ")"));
        }
        return answer;
    }

    private static String strip(String path) {
        int q = path.indexOf('?');
        return q < 0 ? path : path.substring(0, q);
    }
}
