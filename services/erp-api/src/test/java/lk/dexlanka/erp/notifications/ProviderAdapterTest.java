package lk.dexlanka.erp.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import lk.dexlanka.erp.notifications.Senders.DeliveryFailure;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * V124 provider adapters against local stubs on ephemeral loopback ports (JDK HttpServer and a plain socket SMTP
 * server): never a real SMS, WhatsApp or e-mail service.
 */
class ProviderAdapterTest {
    private record Request(String method, String path, String query, Map<String, List<String>> headers, String body) {}

    private HttpServer http;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicReference<String> answer = new AtomicReference<>("{\"status\":\"success\",\"id\":\"MSG-42\"}");

    @AfterEach
    void stop() {
        if (http != null) http.stop(0);
    }

    private String stub() throws IOException {
        http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        http.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new Request(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestURI().getRawQuery(),
                    Map.copyOf(exchange.getRequestHeaders()),
                    body));
            byte[] out = answer.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), out.length);
            try (OutputStream o = exchange.getResponseBody()) {
                o.write(out);
            }
        });
        http.start();
        return "http://127.0.0.1:" + http.getAddress().getPort();
    }

    private static Senders.Text text(String body) {
        return new Senders.Text("m1", "t1", "077 123 4567", "Choice Of Collection", body, null, "si", List.of());
    }

    @Test
    void httpSmsGatewayPostsJsonWithTheAuthHeaderAndReadsTheMessageId() throws Exception {
        String base = stub();
        var sms = new HttpSmsSender(new HttpSmsSender.Config(
                base + "/send",
                "POST",
                "application/json",
                "{\"to\":\"{to_digits}\",\"sender\":\"{from}\",\"message\":\"{message}\",\"ref\":\"{reference}\"}",
                "Authorization",
                "Bearer {secret}",
                "user-1",
                "s3cret-key",
                "\"status\":\"success\"",
                "\"id\":\"([^\"]+)\"",
                Duration.ofSeconds(5)));
        assertThat(sms.configured()).isTrue();
        assertThat(sms.detail()).contains("127.0.0.1").doesNotContain("s3cret");
        var sent = sms.send(text("ඔබගේ කේක් \"ready\"\nline 2"));
        assertThat(sent.providerMessageId()).isEqualTo("MSG-42");
        var r = requests.getFirst();
        assertThat(r.method()).isEqualTo("POST");
        assertThat(r.headers().get("Authorization")).containsExactly("Bearer s3cret-key");
        var body = new ObjectMapper().readTree(r.body());
        assertThat(body.path("to").asText()).isEqualTo("94771234567");
        assertThat(body.path("sender").asText()).isEqualTo("Choice Of Collection");
        assertThat(body.path("message").asText()).isEqualTo("ඔබගේ කේක් \"ready\"\nline 2");
        assertThat(body.path("ref").asText()).isEqualTo("m1");
    }

    @Test
    void httpSmsGatewayGetEncodesTheQueryAndClassifiesFailures() throws Exception {
        String base = stub();
        var sms = new HttpSmsSender(new HttpSmsSender.Config(
                base + "/api/v1/send?user_id={user}&api_key={secret}&sender_id={from}&to={to_local}&message={message}",
                "GET",
                null,
                null,
                null,
                null,
                "42",
                "k&y=1",
                "success",
                null,
                Duration.ofSeconds(5)));
        assertThat(sms.send(text("Rs. 5,500 & more")).providerMessageId()).startsWith("http-200-");
        assertThat(requests.getFirst().query())
                .contains("to=0771234567")
                .contains("api_key=k%26y%3D1")
                .contains("message=Rs.+5%2C500+%26+more");

        status.set(503);
        assertThatThrownBy(() -> sms.send(text("x"))).isInstanceOfSatisfying(DeliveryFailure.class, f -> {
            assertThat(f.retryable()).isTrue();
            assertThat(f.code()).isEqualTo("HTTP_503");
            assertThat(f.getMessage())
                    .doesNotContain("k&y")
                    .doesNotContain("api_key")
                    .doesNotContain("127.0.0.1");
        });
        status.set(401);
        assertThatThrownBy(() -> sms.send(text("x")))
                .isInstanceOfSatisfying(
                        DeliveryFailure.class, f -> assertThat(f.retryable()).isFalse());
        status.set(200);
        answer.set("{\"status\":\"error\",\"message\":\"Insufficient balance\"}");
        assertThatThrownBy(() -> sms.send(text("x"))).isInstanceOfSatisfying(DeliveryFailure.class, f -> {
            assertThat(f.code()).isEqualTo("REJECTED");
            assertThat(f.retryable()).isFalse();
        });
        assertThatThrownBy(() -> sms.send(new Senders.Text("m2", "t1", "011 234 5678", "", "x", null, "en", List.of())))
                .isInstanceOfSatisfying(
                        DeliveryFailure.class, f -> assertThat(f.code()).isEqualTo("INVALID_ADDRESS"));
    }

    @Test
    void httpSmsGatewayRequiresHttpsAndPlaceholdersOutsideThisComputer() {
        var plain = new HttpSmsSender(new HttpSmsSender.Config(
                "http://sms.example.lk/send?to={to}&msg={message}",
                "GET",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null));
        assertThat(plain.configured()).isFalse();
        assertThat(plain.detail()).contains("https");
        var noTo = new HttpSmsSender(new HttpSmsSender.Config(
                "https://sms.example.lk/send?msg={message}",
                "GET",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null));
        assertThat(noTo.configured()).isFalse();
        var ok = new HttpSmsSender(new HttpSmsSender.Config(
                "https://sms.example.lk/send",
                "POST",
                "application/x-www-form-urlencoded",
                "to={to}&text={message}",
                null,
                null,
                null,
                null,
                null,
                null,
                null));
        assertThat(ok.configured()).isTrue();
        assertThat(ok.detail()).isEqualTo("HTTP gateway POST sms.example.lk");
    }

    @Test
    void whatsAppCloudSendsTemplateParametersWithTheBearerToken() throws Exception {
        String base = stub();
        answer.set("{\"messaging_product\":\"whatsapp\",\"messages\":[{\"id\":\"wamid.ABC\"}]}");
        var wa = new WhatsAppCloudSender(
                new WhatsAppCloudSender.Config(base + "/v21.0", "123456789", "EAAG-token", Duration.ofSeconds(5)));
        assertThat(wa.configured()).isTrue();
        var sent = wa.send(new Senders.Text(
                "m1",
                "t1",
                "0771234567",
                null,
                "ignored",
                "cake_ready",
                "en",
                List.of("Choice Of Collection", "CK-1")));
        assertThat(sent.providerMessageId()).isEqualTo("wamid.ABC");
        var r = requests.getFirst();
        assertThat(r.path()).isEqualTo("/v21.0/123456789/messages");
        assertThat(r.headers().get("Authorization")).containsExactly("Bearer EAAG-token");
        var body = new ObjectMapper().readTree(r.body());
        assertThat(body.path("to").asText()).isEqualTo("94771234567");
        assertThat(body.path("type").asText()).isEqualTo("template");
        assertThat(body.path("template").path("name").asText()).isEqualTo("cake_ready");
        assertThat(body.path("template")
                        .path("components")
                        .path(0)
                        .path("parameters")
                        .path(1)
                        .path("text")
                        .asText())
                .isEqualTo("CK-1");

        wa.send(new Senders.Text("m2", "t1", "0771234567", null, "Plain text", null, "en", List.of()));
        assertThat(new ObjectMapper()
                        .readTree(requests.get(1).body())
                        .path("text")
                        .path("body")
                        .asText())
                .isEqualTo("Plain text");
        status.set(401);
        assertThatThrownBy(() -> wa.send(text("x"))).isInstanceOfSatisfying(DeliveryFailure.class, f -> {
            assertThat(f.code()).isEqualTo("AUTH_FAILED");
            assertThat(f.getMessage()).doesNotContain("EAAG");
        });
        assertThat(new WhatsAppCloudSender(
                                new WhatsAppCloudSender.Config("https://graph.facebook.com/v21.0", "", "", null))
                        .configured())
                .isFalse();
    }

    @Test
    void smtpSendsUtf8MailThroughAStubServerAndClassifiesReplies() throws Exception {
        try (var server = new SmtpStub()) {
            var smtp = new SmtpEmailSender(new SmtpEmailSender.Config(
                    "127.0.0.1",
                    server.port(),
                    "none",
                    "erp@example.lk",
                    "mail-pass",
                    "noreply@example.lk",
                    Duration.ofSeconds(5)));
            assertThat(smtp.configured()).isTrue();
            var sent = smtp.send(new Senders.Email(
                    "m1",
                    "t1",
                    "owner@example.lk",
                    "Choice Of Collection",
                    "shop@example.lk",
                    "Choice Of Collection 25 Dec 2026 දින අවසාන සාරාංශය",
                    "Sales: Rs. 84,250.00\n.\nවිකුණුම්"));
            assertThat(sent.providerMessageId()).isEqualTo("Q123");
            String dialogue = String.join("\n", server.lines);
            assertThat(dialogue)
                    .contains("EHLO dexlanka-erp")
                    .contains("MAIL FROM:<noreply@example.lk>")
                    .contains("RCPT TO:<owner@example.lk>")
                    .doesNotContain("mail-pass");
            String auth = server.lines.stream()
                    .filter(l -> l.startsWith("AUTH PLAIN "))
                    .findFirst()
                    .orElseThrow();
            assertThat(new String(Base64.getDecoder().decode(auth.substring(11)), StandardCharsets.UTF_8))
                    .isEqualTo("\0erp@example.lk\0mail-pass");
            String data = String.join("\r\n", server.data);
            assertThat(data).contains("Subject: =?UTF-8?B?").contains("Content-Transfer-Encoding: base64");
            String encoded = data.substring(data.indexOf("\r\n\r\n") + 4).replace("\r\n", "");
            assertThat(new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8))
                    .isEqualTo("Sales: Rs. 84,250.00\r\n.\r\nවිකුණුම්");
        }
        try (var server = new SmtpStub("550 5.1.1 No such user")) {
            var smtp = new SmtpEmailSender(new SmtpEmailSender.Config(
                    "127.0.0.1", server.port(), "none", null, null, "noreply@example.lk", Duration.ofSeconds(5)));
            assertThatThrownBy(() -> smtp.send(new Senders.Email("m2", "t1", "x@example.lk", "", null, "S", "B")))
                    .isInstanceOfSatisfying(DeliveryFailure.class, f -> {
                        assertThat(f.retryable()).isFalse();
                        assertThat(f.code()).isEqualTo("SMTP_550");
                    });
        }
        try (var server = new SmtpStub("451 4.7.1 Try later")) {
            var smtp = new SmtpEmailSender(new SmtpEmailSender.Config(
                    "127.0.0.1", server.port(), "none", null, null, "noreply@example.lk", Duration.ofSeconds(5)));
            assertThatThrownBy(() -> smtp.send(new Senders.Email("m3", "t1", "x@example.lk", "", null, "S", "B")))
                    .isInstanceOfSatisfying(
                            DeliveryFailure.class,
                            f -> assertThat(f.retryable()).isTrue());
        }
        var remote = new SmtpEmailSender(new SmtpEmailSender.Config(
                "smtp.example.lk", 25, "none", "u", "p", "noreply@example.lk", Duration.ofSeconds(5)));
        assertThat(remote.configured()).isFalse();
        assertThat(remote.detail()).contains("TLS");
    }

    @Test
    void longSubjectsAreSplitIntoEncodedWordsWithoutBreakingCharacters() {
        String subject = "ඔබගේ කේක් ඇණවුම තහවුරු කර ඇත - Choice Of Collection Nugegoda branch";
        String encoded = SmtpEmailSender.encodeWord(subject);
        var decoded = new StringBuilder();
        for (String word : encoded.split("\r\n ")) {
            assertThat(word.length()).isLessThanOrEqualTo(75);
            decoded.append(new String(
                    Base64.getDecoder().decode(word.substring(10, word.length() - 2)), StandardCharsets.UTF_8));
        }
        assertThat(decoded.toString()).isEqualTo(subject);
        assertThat(SmtpEmailSender.encodeWord("Plain subject")).isEqualTo("Plain subject");
    }

    /** A one-connection SMTP server on an ephemeral loopback port; {@code rcpt} is its reply to RCPT TO. */
    private static final class SmtpStub implements AutoCloseable {
        final List<String> lines = new CopyOnWriteArrayList<>();
        final List<String> data = new ArrayList<>();
        private final ServerSocket server;
        private final Thread thread;

        SmtpStub() throws IOException {
            this("250 2.1.5 Ok");
        }

        SmtpStub(String rcpt) throws IOException {
            server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            thread = new Thread(() -> serve(rcpt));
            thread.setDaemon(true);
            thread.start();
        }

        int port() {
            return server.getLocalPort();
        }

        private void serve(String rcpt) {
            try (Socket socket = server.accept();
                    var in =
                            new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    var out = socket.getOutputStream()) {
                socket.setSoTimeout(5000);
                write(out, "220 stub ESMTP");
                String line;
                while ((line = in.readLine()) != null) {
                    lines.add(line);
                    if (line.startsWith("EHLO")) write(out, "250-stub\r\n250-AUTH PLAIN\r\n250 8BITMIME");
                    else if (line.startsWith("AUTH PLAIN")) write(out, "235 2.7.0 Authenticated");
                    else if (line.startsWith("MAIL FROM")) write(out, "250 2.1.0 Ok");
                    else if (line.startsWith("RCPT TO")) write(out, rcpt);
                    else if (line.equals("DATA")) {
                        write(out, "354 End data with <CR><LF>.<CR><LF>");
                        String d;
                        while ((d = in.readLine()) != null && !d.equals(".")) data.add(d);
                        write(out, "250 2.0.0 Ok: queued as Q123");
                    } else if (line.equals("QUIT")) {
                        write(out, "221 2.0.0 Bye");
                        return;
                    } else write(out, "502 5.5.2 Error");
                }
            } catch (IOException ignored) {
                // the test ended the conversation
            }
        }

        private static void write(OutputStream out, String reply) throws IOException {
            out.write((reply + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        @Override
        public void close() throws Exception {
            server.close();
            thread.join(2000);
        }
    }
}
