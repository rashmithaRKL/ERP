package lk.dexlanka.erp.notifications;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import lk.dexlanka.erp.notifications.Senders.DeliveryFailure;
import lk.dexlanka.erp.notifications.Senders.Sent;
import lk.dexlanka.erp.notifications.Senders.Text;

/**
 * MB-20b: the WhatsApp Business Cloud API. A message whose template names an approved WhatsApp template is sent as a
 * template message (its body parameters are the text's variables in order); otherwise as a text message, which
 * WhatsApp delivers only within 24 hours of the customer's last message. HTTPS is required except for a loopback
 * stub. The access token never appears in a failure.
 */
final class WhatsAppCloudSender implements Senders.WhatsAppSender {
    record Config(String apiUrl, String phoneNumberId, String accessToken, Duration timeout) {}

    private static final int MAX_ANSWER = 16 * 1024;

    private final Config config;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http;

    WhatsAppCloudSender(Config config) {
        this.config = config;
        this.http = HttpClient.newBuilder()
                .connectTimeout(timeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public String provider() {
        return "cloud";
    }

    @Override
    public boolean configured() {
        return problem() == null;
    }

    @Override
    public String detail() {
        String problem = problem();
        return problem != null
                ? problem
                : "WhatsApp Cloud API " + URI.create(base()).getHost();
    }

    private Duration timeout() {
        Duration t = config.timeout() == null ? Duration.ofSeconds(15) : config.timeout();
        return t.compareTo(Duration.ofSeconds(1)) < 0 || t.compareTo(Duration.ofSeconds(120)) > 0
                ? Duration.ofSeconds(15)
                : t;
    }

    private String base() {
        String url = config.apiUrl() == null ? "" : config.apiUrl().strip();
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private String problem() {
        URI uri;
        try {
            uri = URI.create(base());
        } catch (IllegalArgumentException e) {
            return "NOTIFY_WHATSAPP_API_URL is not a valid URL";
        }
        if (uri.getHost() == null) return "Set NOTIFY_WHATSAPP_API_URL";
        if (!"https".equalsIgnoreCase(uri.getScheme()) && !("http".equalsIgnoreCase(uri.getScheme()) && loopback(uri)))
            return "NOTIFY_WHATSAPP_API_URL must use https";
        if (config.phoneNumberId() == null || !config.phoneNumberId().strip().matches("[0-9]{5,30}"))
            return "Set NOTIFY_WHATSAPP_PHONE_NUMBER_ID (digits)";
        if (config.accessToken() == null || config.accessToken().isBlank()) return "Set NOTIFY_WHATSAPP_ACCESS_TOKEN";
        return null;
    }

    private static boolean loopback(URI uri) {
        try {
            return InetAddress.getByName(uri.getHost()).isLoopbackAddress();
        } catch (IOException e) {
            return false;
        }
    }

    /** The request body: a template message with body parameters, or a text message. */
    String body(Text m) {
        var root = json.createObjectNode();
        root.put("messaging_product", "whatsapp");
        root.put("recipient_type", "individual");
        root.put("to", Addresses.phone(m.to()).substring(1));
        if (m.whatsappTemplate() != null && !m.whatsappTemplate().isBlank()) {
            root.put("type", "template");
            var template = root.putObject("template");
            template.put("name", m.whatsappTemplate());
            template.putObject("language").put("code", m.language());
            if (m.parameters() != null && !m.parameters().isEmpty()) {
                var parameters = template.putArray("components")
                        .addObject()
                        .put("type", "body")
                        .putArray("parameters");
                for (String value : m.parameters())
                    parameters
                            .addObject()
                            .put("type", "text")
                            .put("text", value == null || value.isBlank() ? "-" : value);
            }
        } else {
            root.put("type", "text");
            root.putObject("text").put("preview_url", false).put("body", m.body());
        }
        return root.toString();
    }

    @Override
    public Sent send(Text m) throws DeliveryFailure {
        if (!configured()) throw new DeliveryFailure("NOT_CONFIGURED", "WhatsApp is not configured", false);
        if (!Addresses.messageable(Addresses.phone(m.to())))
            throw new DeliveryFailure("INVALID_ADDRESS", "Not a mobile number", false);
        var request = HttpRequest.newBuilder(
                        URI.create(base() + "/" + config.phoneNumberId().strip() + "/messages"))
                .timeout(timeout())
                .header("Authorization", "Bearer " + config.accessToken().strip())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body(m), StandardCharsets.UTF_8))
                .build();
        int status;
        String answer;
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            status = response.statusCode();
            try (InputStream in = response.body()) {
                answer = new String(in.readNBytes(MAX_ANSWER), StandardCharsets.UTF_8);
            }
        } catch (HttpTimeoutException e) {
            throw new DeliveryFailure("TIMEOUT", "WhatsApp did not answer in time", true);
        } catch (IOException e) {
            throw new DeliveryFailure("NETWORK", "WhatsApp could not be reached", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DeliveryFailure("INTERRUPTED", "Sending was interrupted", true);
        }
        if (status == 429 || status >= 500)
            throw new DeliveryFailure("HTTP_" + status, "WhatsApp answered HTTP " + status, true);
        if (status == 401 || status == 403)
            throw new DeliveryFailure("AUTH_FAILED", "WhatsApp refused the access token", false);
        if (status < 200 || status >= 300)
            throw new DeliveryFailure("HTTP_" + status, "WhatsApp refused the message (HTTP " + status + ")", false);
        try {
            JsonNode id = json.readTree(answer).path("messages").path(0).path("id");
            if (id.isTextual() && !id.asText().isBlank())
                return new Sent(id.asText().length() > 200 ? id.asText().substring(0, 200) : id.asText());
        } catch (IOException ignored) {
            // fall through: accepted without a readable id
        }
        return new Sent("whatsapp-" + m.messageId());
    }
}
