package lk.dexlanka.erp.edge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * V126 shop-server mode against a stand-in cloud (a JDK {@link HttpServer} on a random loopback port): the cloud link
 * sends the device credential only as a bearer header and never logs it, and a revoked credential stops the link; the
 * cloud address must be HTTPS; the gateway forwards the tills' requests (cloud cookies without Secure/Domain on plain
 * HTTP, the cloud's own origin), recognises the sessions the cloud confirmed, and while the cloud is unreachable answers
 * the offline pack, numbers and sales itself (with the session's CSRF token) and 503 for everything else; the health
 * page and the queue backup (this computer only).
 */
class EdgeGatewayTest extends IntegrationTestBase {
    static final String CREDENTIAL = "dlss1_dGVzdHxzaG9w.c2VjcmV0LXNlY3JldC1zZWNyZXQtc2VjcmV0LXNlY3JldA";
    static final String SECRET = "c2VjcmV0LXNlY3JldC1zZWNyZXQtc2VjcmV0LXNlY3JldA";

    @Autowired
    ObjectMapper json;

    @Autowired
    PlatformTransactionManager transactions;

    @TempDir
    Path data;

    HttpServer cloud;
    final Map<String, Map<String, List<String>>> seen = new ConcurrentHashMap<>();
    volatile boolean revoked;
    EdgeSettings settings;
    EdgeService edge;
    EdgeGatewayFilter gateway;

    @BeforeEach
    void standInCloud() throws IOException {
        for (String table : List.of(
                "edge_unit_claims",
                "edge_sales",
                "edge_device_blocks",
                "edge_registers",
                "edge_sessions",
                "edge_sync_runs",
                "edge_link")) owner().update("DELETE FROM " + table);
        cloud = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        cloud.createContext("/", this::answer);
        cloud.start();
        settings = new EdgeSettings(
                URI.create("http://127.0.0.1:" + cloud.getAddress().getPort()), null, data, "0.1.0");
        var http = HttpCloudLink.client();
        edge = new EdgeService(settings, new HttpCloudLink(settings, http, json), s.db(), json, transactions);
        gateway = new EdgeGatewayFilter(edge, settings, http, s.db(), json);
        Files.writeString(data.resolve("credential"), CREDENTIAL);
        update("""
                INSERT INTO edge_link(id,shop_server_id,workspace_id,workspace_name,server_name,site_id,site_name,cloud_url)
                VALUES(1,'shop','w1','Bakery','Front shop server','site','Shop',?)""", settings.cloud().toString());
    }

    @AfterEach
    void stop() {
        try {
            cloud.stop(0);
        } catch (IllegalStateException alreadyStopped) {
            // the first test stops it on purpose
        }
    }

    private void answer(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath();
        seen.put(path, Map.copyOf(x.getRequestHeaders()));
        String cookie = x.getRequestHeaders().getFirst("Cookie");
        boolean signedIn = cookie != null && cookie.contains("JSESSIONID=good");
        switch (path) {
            case "/edge-api/v1/heartbeat" -> {
                if (revoked
                        || !("Bearer " + CREDENTIAL)
                                .equals(x.getRequestHeaders().getFirst("Authorization")))
                    send(x, 401, "{\"code\":\"SHOP_SERVER_REVOKED\",\"detail\":\"revoked\"}");
                else send(x, 200, "{\"min_version\":\"0.2.0\",\"update_required\":true,\"registers\":[]}");
            }
            case "/api/auth/me" -> {
                if (signedIn)
                    send(
                            x,
                            200,
                            "{\"id\":\"u1\",\"name\":\"Nimali\",\"role\":\"CASHIER\",\"kind\":\"TENANT\",\"tenant\":{\"id\":\"w1\"}}");
                else send(x, 401, "{}");
            }
            case "/api/auth/csrf" -> {
                x.getResponseHeaders()
                        .add(
                                "Set-Cookie",
                                "JSESSIONID=good; Path=/; Domain=cloud.example; Secure; HttpOnly; SameSite=Strict");
                send(x, 200, "{\"token\":\"tok-1\",\"headerName\":\"X-CSRF-TOKEN\"}");
            }
            default -> send(x, 200, "{\"path\":\"" + path + "\"}");
        }
    }

    private static void send(HttpExchange x, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(status, bytes.length);
        x.getResponseBody().write(bytes);
        x.close();
    }

    private MockHttpServletResponse call(String method, String path, String body, String csrf, String cookie)
            throws Exception {
        var req = new MockHttpServletRequest(method, path);
        int q = path.indexOf('?');
        if (q >= 0) {
            req.setRequestURI(path.substring(0, q));
            req.setQueryString(path.substring(q + 1));
            for (String pair : path.substring(q + 1).split("&")) {
                String[] kv = pair.split("=", 2);
                req.addParameter(kv[0], kv[1]);
            }
        }
        req.setRemoteAddr("192.168.1.31");
        req.addHeader("Origin", "http://192.168.1.10:8080");
        req.addHeader("X-Forwarded-For", "10.9.9.9");
        if (cookie != null) req.setCookies(new Cookie("JSESSIONID", cookie));
        if (csrf != null) req.addHeader("X-CSRF-TOKEN", csrf);
        if (body != null) {
            req.setContentType("application/json");
            req.setContent(body.getBytes(StandardCharsets.UTF_8));
        }
        req.addHeader("Idempotency-Key", "gateway-sale-0001");
        var res = new MockHttpServletResponse();
        gateway.doFilter(req, res, new MockFilterChain());
        return res;
    }

    @Test
    void theCloudLinkSendsTheCredentialOnlyAsABearerAndNeverLogsIt() {
        var logger = (Logger) LoggerFactory.getLogger("lk.dexlanka.erp.edge");
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            edge.heartbeat();
            assertThat(edge.state()).isEqualTo("ONLINE");
            assertThat(seen.get("/edge-api/v1/heartbeat").get("Authorization")).containsExactly("Bearer " + CREDENTIAL);
            assertThat(edge.status()).containsEntry("update_required", true).containsEntry("min_version", "0.2.0");
            revoked = true;
            edge.heartbeat();
            assertThat(edge.state()).isEqualTo("REVOKED");
            // A revoked shop server stops: no further calls, no forwarding.
            seen.clear();
            edge.heartbeat();
            assertThat(edge.forward(java.time.Duration.ofSeconds(1)).stopped()).isTrue();
            assertThat(seen).isEmpty();
            assertThat(appender.list).isNotEmpty();
            assertThat(appender.list)
                    .allSatisfy(e -> assertThat(e.getFormattedMessage()).doesNotContain(SECRET));
        } finally {
            logger.detachAppender(appender);
        }
        cloud.stop(0);
        var link = new HttpCloudLink(settings, HttpCloudLink.client(), json);
        assertThatThrownBy(() -> link.heartbeat(CREDENTIAL, json.createObjectNode()))
                .isInstanceOfSatisfying(
                        CloudLink.CloudException.class,
                        e -> assertThat(e.unreachable()).isTrue());
    }

    @Test
    void theCloudIsReachedOverHttpsOnly() {
        assertThatThrownBy(() -> new EdgeSettings(URI.create("http://erp.example.com"), null, data, "1"))
                .hasMessageContaining("https");
        assertThatThrownBy(() -> new EdgeSettings(URI.create("https://user:pw@erp.example.com"), null, data, "1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new EdgeSettings(URI.create("https://erp.example.com/"), null, data, "1").cloud())
                .hasToString("https://erp.example.com");
        assertThat(new EdgeSettings(URI.create("http://localhost:8080"), null, data, "1").origin())
                .isEqualTo("http://localhost:8080");
    }

    @Test
    void aPaymentNotificationIsNeverTakenOrRelayedByTheShopServer() throws Exception {
        // V127: the customer's payment page calls are forwarded like any other request...
        var view = call("POST", "/api/public/payments/view", "{\"token\":\"t\"}", null, null);
        assertThat(view.getStatus()).isEqualTo(200);
        assertThat(seen).containsKey("/api/public/payments/view");

        // ...but a PayHere notification is the cloud's alone, online or not.
        String notify = "{\"merchant_id\":\"1211149\",\"order_id\":\"PAY-000001\",\"status_code\":\"2\"}";
        for (String path : List.of(
                "/api/public/payments/payhere/notify",
                "/api/public/payments/payhere/notify/",
                "/API/Public/Payments/PayHere/notify")) {
            var refused = call("POST", path, notify, null, null);
            assertThat(refused.getStatus()).isEqualTo(404);
            assertThat(refused.getContentAsString()).contains("CLOUD_ONLY");
        }
        edge.markOffline();
        var offline = call("POST", "/api/public/payments/payhere/notify", notify, null, null);
        assertThat(offline.getStatus()).isEqualTo(404);
        assertThat(offline.getContentAsString()).contains("CLOUD_ONLY");
        assertThat(seen.keySet()).noneMatch(p -> p.toLowerCase(Locale.ROOT).contains("payhere"));
    }

    @Test
    void theGatewayForwardsOnlineAndAnswersTheTillsOfflineItself() throws Exception {
        // Online: forwarded with the cloud's origin and without the till's forwarding headers.
        var catalog = call("GET", "/api/pos/catalog?q=bun", null, null, "good");
        assertThat(catalog.getStatus()).isEqualTo(200);
        assertThat(catalog.getContentAsString()).contains("/api/pos/catalog");
        assertThat(seen.get("/api/pos/catalog").get("Origin")).containsExactly(settings.origin());
        assertThat(seen.get("/api/pos/catalog"))
                .doesNotContainKey("X-forwarded-for")
                .doesNotContainKey("X-Forwarded-For");
        // The cloud confirms the session and its CSRF token: kept as hashes; the cookie comes back usable over HTTP.
        assertThat(call("GET", "/api/auth/me", null, null, "good").getStatus()).isEqualTo(200);
        var csrf = call("GET", "/api/auth/csrf", null, null, "good");
        assertThat(csrf.getHeader("Set-Cookie"))
                .contains("JSESSIONID=good")
                .contains("HttpOnly")
                .doesNotContain("Secure")
                .doesNotContain("Domain");
        var session = row("SELECT * FROM edge_sessions WHERE session_hash=?", EdgeService.sha256("good"));
        assertThat(session).containsEntry("user_id", "u1").containsEntry("role", "CASHIER");
        assertThat(session.get("csrf_hash")).isEqualTo(EdgeService.sha256("tok-1"));
        assertThat(session.toString()).doesNotContain("tok-1");

        // The register as the shop server holds it: its pack (Nimali's shift) and a block from the cloud.
        update("""
                INSERT INTO edge_registers(register_id,code,name,receipt_prefix,pack,pack_version,pack_at,block_id,block_first,
                    block_last,next_no) VALUES('r1','FRONT','Front','FR',?::jsonb,'v1',now(),'b1',1,900,1)""", """
                {"version":"v1","expires_at":"2099-01-01T00:00:00Z","register":{"id":"r1"},"items":[],"units":[],"methods":[],
                 "session":{"id":"s1","cashier_id":"u1","cashier_name":"Nimali"}}""");

        edge.markOffline();
        var refused = call("GET", "/api/pos/catalog", null, null, "good");
        assertThat(refused.getStatus()).isEqualTo(503);
        assertThat(refused.getContentAsString()).contains("CLOUD_UNREACHABLE");
        // An unknown sign-in cannot be checked while the cloud is away.
        assertThat(call("GET", "/api/pos/offline/pack?registerId=r1&deviceId=till-abc-0001", null, null, "stranger")
                        .getStatus())
                .isEqualTo(401);
        var pack = json.readTree(
                call("GET", "/api/pos/offline/pack?registerId=r1&deviceId=till-abc-0001", null, null, "good")
                        .getContentAsString());
        assertThat(pack.path("session").path("id").asText()).isEqualTo("s1");
        assertThat(pack.path("shop_server").path("cloud").asText()).isEqualTo("OFFLINE");
        assertThat(pack.path("block").isNull()).isTrue();
        String ask = "{\"registerId\":\"r1\",\"deviceId\":\"till-abc-0001\"}";
        assertThat(call("POST", "/api/pos/offline/blocks", ask, null, "good").getStatus())
                .isEqualTo(403);
        assertThat(call("POST", "/api/pos/offline/blocks", ask, "forged", "good")
                        .getStatus())
                .isEqualTo(403);
        var block = json.readTree(
                call("POST", "/api/pos/offline/blocks", ask, "tok-1", "good").getContentAsString());
        assertThat(block.path("id").asText()).isEqualTo("b1");
        assertThat(block.path("first_no").asLong()).isEqualTo(1);
        assertThat(block.path("last_no").asLong()).isEqualTo(EdgeService.SUB_RANGE);

        String sale = """
                {"registerId":"r1","sessionId":"s1","blockId":"b1","deviceId":"till-abc-0001","offlineNo":1,"number":"FR-O-000001",
                 "soldAt":"2026-12-25T04:00:00Z","packVersion":"v1","cart":{"lines":[{"itemId":"i1","quantity":2}]},
                 "packPrices":[30],"tenders":[{"methodId":"m1","amount":100}],"expectedTotal":60}""";
        assertThat(call("POST", "/api/pos/offline/sales", sale, null, "good").getStatus())
                .isEqualTo(403);
        var queued = call("POST", "/api/pos/offline/sales", sale, "tok-1", "good");
        assertThat(queued.getStatus()).isEqualTo(200);
        assertThat(json.readTree(queued.getContentAsString()).path("status").asText())
                .isEqualTo("QUEUED");
        assertThat(count("SELECT count(*) FROM edge_sales WHERE status='QUEUED' AND cashier_id='u1'"))
                .isEqualTo(1);

        // Pages of the web app and the installation's own health check are the application's own.
        var chain = new MockFilterChain();
        gateway.doFilter(new MockHttpServletRequest("GET", "/pos"), new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
        var health = new MockFilterChain();
        gateway.doFilter(new MockHttpServletRequest("GET", "/api/health"), new MockHttpServletResponse(), health);
        assertThat(health.getRequest()).isNotNull();

        // The health page on the shop's network; the backup only on the shop server itself.
        update("UPDATE edge_link SET update_required=true,min_version='0.2.0'");
        var page = call("GET", "/edge/status", null, null, null);
        assertThat(page.getContentAsString())
                .contains("Cloud unreachable")
                .contains("Update shop server")
                .doesNotContain(SECRET);
        assertThat(call("GET", "/edge/backup", null, null, null).getStatus()).isEqualTo(403);
        var local = new MockHttpServletRequest("GET", "/edge/backup");
        local.setRemoteAddr("127.0.0.1");
        var backup = new MockHttpServletResponse();
        gateway.doFilter(local, backup, new MockFilterChain());
        assertThat(json.readTree(backup.getContentAsString())
                        .path("sales")
                        .get(0)
                        .path("number")
                        .asText())
                .isEqualTo("FR-O-000001");
        edge.writeBackup();
        try (var files = Files.list(data.resolve("queue-backups"))) {
            assertThat(files.toList()).hasSize(1);
        }
    }
}
