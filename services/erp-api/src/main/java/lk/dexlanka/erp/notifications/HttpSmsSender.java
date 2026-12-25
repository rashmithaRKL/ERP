package lk.dexlanka.erp.notifications;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import lk.dexlanka.erp.notifications.Senders.DeliveryFailure;
import lk.dexlanka.erp.notifications.Senders.Sent;
import lk.dexlanka.erp.notifications.Senders.Text;

/**
 * MB-20b: a generic HTTP SMS gateway (Notify.lk, Text.lk, Dialog eSMS, Twilio-style APIs) described entirely by
 * configuration: the URL, method, content type, an optional authentication header and a body template. Placeholders
 * in the URL, body and header value: {@code {to}} (+94771234567), {@code {to_local}} (0771234567), {@code {to_digits}}
 * (94771234567), {@code {from}} (sender ID), {@code {message}}, {@code {reference}} (our message id), {@code {user}},
 * {@code {secret}} and {@code {basic}} (base64 of user:secret). Values are escaped for where they appear: URL-encoded
 * in the URL and form bodies, JSON-escaped in JSON bodies. HTTPS is required except for a loopback gateway.
 *
 * <p>2xx is success unless a success pattern is set and the answer does not match it; 429, 5xx, timeouts and network
 * errors are retried; any other answer fails the message. A failure never carries the URL, headers, body or answer.
 */
final class HttpSmsSender implements Senders.SmsSender {
    record Config(
            String url,
            String method,
            String contentType,
            String body,
            String authHeader,
            String authValue,
            String user,
            String secret,
            String successPattern,
            String idPattern,
            Duration timeout) {}

    private static final Pattern PLACEHOLDER =
            Pattern.compile("\\{(to|to_local|to_digits|from|message|reference|user|secret|basic)}");
    private static final Pattern HEADER_NAME = Pattern.compile("[A-Za-z0-9-]{1,60}");
    private static final int MAX_ANSWER = 16 * 1024;

    private final Config config;
    private final HttpClient http;

    HttpSmsSender(Config config) {
        this.config = config;
        this.http = HttpClient.newBuilder()
                .connectTimeout(timeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public String provider() {
        return "http";
    }

    @Override
    public boolean configured() {
        return problem() == null;
    }

    @Override
    public String detail() {
        String problem = problem();
        if (problem != null) return problem;
        return "HTTP gateway " + method() + " "
                + URI.create(config.url().strip()).getHost();
    }

    private Duration timeout() {
        Duration t = config.timeout() == null ? Duration.ofSeconds(15) : config.timeout();
        return t.compareTo(Duration.ofSeconds(1)) < 0 || t.compareTo(Duration.ofSeconds(120)) > 0
                ? Duration.ofSeconds(15)
                : t;
    }

    private String method() {
        return config.method() == null || config.method().isBlank()
                ? "POST"
                : config.method().strip().toUpperCase(Locale.ROOT);
    }

    private String problem() {
        if (config.url() == null || config.url().isBlank()) return "Set NOTIFY_SMS_HTTP_URL";
        URI uri;
        try {
            uri = URI.create(config.url().strip().replace("{", "%7B").replace("}", "%7D"));
        } catch (IllegalArgumentException e) {
            return "NOTIFY_SMS_HTTP_URL is not a valid URL";
        }
        if (uri.getHost() == null) return "NOTIFY_SMS_HTTP_URL is not a valid URL";
        if (!"https".equalsIgnoreCase(uri.getScheme()) && !("http".equalsIgnoreCase(uri.getScheme()) && loopback(uri)))
            return "NOTIFY_SMS_HTTP_URL must use https";
        if (!List.of("GET", "POST", "PUT").contains(method())) return "NOTIFY_SMS_HTTP_METHOD must be GET, POST or PUT";
        if (!"GET".equals(method()) && (config.body() == null || config.body().isBlank()))
            return "Set NOTIFY_SMS_HTTP_BODY (the request body with {to}, {from} and {message})";
        String where = config.url() + ("GET".equals(method()) ? "" : config.body());
        if (!where.contains("{message}")) return "The URL or body must contain {message}";
        if (!where.contains("{to}") && !where.contains("{to_local}") && !where.contains("{to_digits}"))
            return "The URL or body must contain {to}, {to_local} or {to_digits}";
        boolean header = config.authHeader() != null && !config.authHeader().isBlank();
        if (header && !HEADER_NAME.matcher(config.authHeader().strip()).matches())
            return "NOTIFY_SMS_HTTP_AUTH_HEADER is not a valid header name";
        if (header && (config.authValue() == null || config.authValue().isBlank()))
            return "Set NOTIFY_SMS_HTTP_AUTH_VALUE";
        try {
            if (config.successPattern() != null && !config.successPattern().isBlank())
                Pattern.compile(config.successPattern());
            if (config.idPattern() != null && !config.idPattern().isBlank()) Pattern.compile(config.idPattern());
        } catch (PatternSyntaxException e) {
            return "NOTIFY_SMS_HTTP_SUCCESS_PATTERN or NOTIFY_SMS_HTTP_ID_PATTERN is not a valid pattern";
        }
        return null;
    }

    private static boolean loopback(URI uri) {
        try {
            return InetAddress.getByName(uri.getHost()).isLoopbackAddress();
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public Sent send(Text m) throws DeliveryFailure {
        if (!configured()) throw new DeliveryFailure("NOT_CONFIGURED", "SMS is not configured", false);
        String to = Addresses.phone(m.to());
        if (!Addresses.messageable(to)) throw new DeliveryFailure("INVALID_ADDRESS", "Not a mobile number", false);
        var values = new LinkedHashMap<String, String>();
        values.put("to", to);
        values.put("to_local", Addresses.local(to));
        values.put("to_digits", to.substring(1));
        values.put("from", m.senderId() == null ? "" : m.senderId());
        values.put("message", m.body());
        values.put("reference", m.messageId());
        values.put("user", nz(config.user()));
        values.put("secret", nz(config.secret()));
        values.put(
                "basic",
                Base64.getEncoder()
                        .encodeToString(
                                (nz(config.user()) + ":" + nz(config.secret())).getBytes(StandardCharsets.UTF_8)));

        String contentType =
                config.contentType() == null || config.contentType().isBlank()
                        ? "application/json"
                        : config.contentType().strip();
        URI uri;
        try {
            uri = URI.create(fill(config.url().strip(), values, HttpSmsSender::urlEncode));
        } catch (IllegalArgumentException e) {
            throw new DeliveryFailure("CONFIG", "The SMS gateway URL is not valid after filling it in", false);
        }
        var request =
                HttpRequest.newBuilder(uri).timeout(timeout()).header("Accept", "application/json, text/plain, */*");
        if (config.authHeader() != null && !config.authHeader().isBlank())
            request.header(config.authHeader().strip(), fill(config.authValue(), values, v -> v));
        if ("GET".equals(method())) request.GET();
        else {
            UnaryOperator<String> escape = contentType.toLowerCase(Locale.ROOT).contains("json")
                    ? HttpSmsSender::jsonEscape
                    : contentType.toLowerCase(Locale.ROOT).contains("x-www-form-urlencoded")
                            ? HttpSmsSender::urlEncode
                            : v -> v;
            request.header("Content-Type", contentType)
                    .method(
                            method(),
                            HttpRequest.BodyPublishers.ofString(
                                    fill(config.body(), values, escape), StandardCharsets.UTF_8));
        }

        HttpResponse<InputStream> response;
        String answer;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = response.body()) {
                answer = new String(in.readNBytes(MAX_ANSWER), StandardCharsets.UTF_8);
            }
        } catch (HttpTimeoutException e) {
            throw new DeliveryFailure("TIMEOUT", "The SMS gateway did not answer in time", true);
        } catch (IOException e) {
            throw new DeliveryFailure("NETWORK", "The SMS gateway could not be reached", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DeliveryFailure("INTERRUPTED", "Sending was interrupted", true);
        }
        int status = response.statusCode();
        if (status == 429 || status >= 500)
            throw new DeliveryFailure("HTTP_" + status, "The SMS gateway answered HTTP " + status, true);
        if (status < 200 || status >= 300)
            throw new DeliveryFailure("HTTP_" + status, "The SMS gateway answered HTTP " + status, false);
        if (config.successPattern() != null
                && !config.successPattern().isBlank()
                && !Pattern.compile(config.successPattern()).matcher(answer).find())
            throw new DeliveryFailure("REJECTED", "The SMS gateway did not accept the message", false);
        String id = null;
        if (config.idPattern() != null && !config.idPattern().isBlank()) {
            Matcher matcher = Pattern.compile(config.idPattern()).matcher(answer);
            if (matcher.find()) id = matcher.groupCount() >= 1 ? matcher.group(1) : matcher.group();
        }
        if (id == null || id.isBlank()) id = "http-" + status + "-" + m.messageId();
        return new Sent(id.length() > 200 ? id.substring(0, 200) : id);
    }

    static String fill(String template, Map<String, String> values, UnaryOperator<String> escape) {
        Matcher m = PLACEHOLDER.matcher(template);
        var out = new StringBuilder();
        while (m.find())
            m.appendReplacement(out, Matcher.quoteReplacement(escape.apply(values.getOrDefault(m.group(1), ""))));
        m.appendTail(out);
        return out.toString();
    }

    static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    static String jsonEscape(String value) {
        var out = new StringBuilder(value.length() + 16);
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.toString();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
