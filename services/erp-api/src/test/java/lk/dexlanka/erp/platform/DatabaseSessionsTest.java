package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import lk.dexlanka.erp.IntegrationTestBase;
import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.modeler.Registry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.DefaultCsrfToken;

/**
 * MB-2c: two API instances share their HTTP sessions through {@code http_sessions} ({@link DatabaseSessions}). Two real
 * embedded Tomcats on free ports, each with the store installed exactly as {@link SessionLimits} installs it, serve one
 * probe servlet; a cookie issued by one is honoured by the other, and every change is seen by both.
 */
class DatabaseSessionsTest extends IntegrationTestBase {
    private final List<Tomcat> servers = new ArrayList<>();
    private final HttpClient http = HttpClient.newHttpClient();
    private int a;
    private int b;

    @BeforeEach
    void start() throws Exception {
        Registry.disableRegistry();
        a = server("a", 1000);
        b = server("b", 1000);
    }

    @AfterEach
    void stop() throws LifecycleException {
        for (var t : servers) {
            t.stop();
            t.destroy();
        }
    }

    @Test
    void aSessionStartedOnOneInstanceIsServedByTheOther() throws Exception {
        String id = cookie(call(a, "/set?v=first", null));
        assertThat(body(call(b, "/get", id))).isEqualTo("first");

        // A change on B reaches A's cached copy (the stored version moved on).
        call(b, "/set?v=second", id);
        assertThat(body(call(a, "/get", id))).isEqualTo("second");

        // Only the SHA-256 of the id is stored, never the id (the cookie value).
        assertThat(stored("SELECT count(*) FROM http_sessions WHERE id_hash=?", DatabaseSessions.hash(id)))
                .isEqualTo(1);
        assertThat(stored(
                        "SELECT count(*) FROM http_sessions WHERE position(convert_to(?, 'UTF8') in data)>0 OR id_hash=?",
                        id,
                        id))
                .isZero();
    }

    @Test
    void aNewSessionIdOnOneInstanceRetiresTheOldIdOnBoth() throws Exception {
        String id = cookie(call(a, "/set?v=kept", null));
        assertThat(body(call(b, "/get", id))).isEqualTo("kept");

        String rotated = body(call(a, "/rotate", id));
        assertThat(rotated).isNotEqualTo(id);
        assertThat(body(call(b, "/get", id))).isEqualTo("none");
        assertThat(body(call(a, "/get", id))).isEqualTo("none");
        assertThat(body(call(b, "/get", rotated))).isEqualTo("kept");
    }

    @Test
    void invalidationOnOneInstanceEndsTheSessionOnTheOther() throws Exception {
        String id = cookie(call(a, "/set?v=gone", null));
        assertThat(body(call(a, "/get", id))).isEqualTo("gone");
        call(b, "/invalidate", id);
        assertThat(stored("SELECT count(*) FROM http_sessions WHERE id_hash=?", DatabaseSessions.hash(id)))
                .isZero();
        // A still held a copy: the missing row ends it there too.
        assertThat(body(call(a, "/get", id))).isEqualTo("none");
    }

    @Test
    void idleExpiryIsJudgedFromTheStoredAccessTime() throws Exception {
        String id = cookie(call(a, "/set?v=idle", null));
        call(a, "/short", id);
        update(
                "UPDATE http_sessions SET last_access_at=?,expires_at=? WHERE id_hash=?",
                new Timestamp(System.currentTimeMillis() - 5_000),
                new Timestamp(System.currentTimeMillis() - 1_000),
                DatabaseSessions.hash(id));
        assertThat(body(call(b, "/get", id))).isEqualTo("none");
        assertThat(body(call(a, "/get", id))).isEqualTo("none");
        assertThat(stored("SELECT count(*) FROM http_sessions WHERE id_hash=?", DatabaseSessions.hash(id)))
                .isZero();
    }

    @Test
    void stoppingAnInstanceKeepsItsSessionsForTheOthers() throws Exception {
        String id = cookie(call(a, "/set?v=survives", null));
        var first = servers.getFirst();
        first.stop();
        first.destroy();
        servers.removeFirst();
        assertThat(body(call(b, "/get", id))).isEqualTo("survives");
    }

    @Test
    void onlyAllowListedClassesAreSharedOrReadBack() throws Exception {
        String id = cookie(call(a, "/set?v=safe", null));
        call(a, "/unlisted", id);
        // The unlisted attribute stays on A; B gets the rest of the session.
        assertThat(body(call(b, "/get", id))).isEqualTo("safe");
        assertThat(body(call(b, "/unlisted-read", id))).isEqualTo("absent");

        // A stored stream that names a class outside the allow-list is discarded, not deserialized.
        var bytes = new ByteArrayOutputStream();
        try (var out = new ObjectOutputStream(bytes)) {
            out.writeInt(1);
            out.writeObject("v");
            out.writeObject(URI.create("https://example.invalid/"));
        }
        update(
                "UPDATE http_sessions SET data=?,version=version+1 WHERE id_hash=?",
                bytes.toByteArray(),
                DatabaseSessions.hash(id));
        assertThat(body(call(b, "/get", id))).isEqualTo("none");
        assertThat(stored("SELECT count(*) FROM http_sessions WHERE id_hash=?", DatabaseSessions.hash(id)))
                .isZero();
    }

    @Test
    void aSignedInContextAndCsrfTokenTravelBetweenInstances() throws Exception {
        String id = cookie(call(a, "/set?v=signed", null));
        call(a, "/sign-in", id);
        assertThat(body(call(b, "/signed-in", id))).isEqualTo("owner@example.test ADMIN v3 token-1");
    }

    @Test
    void theCapCountsTheSessionsOfEveryInstance() throws Exception {
        int open = stored(
                "SELECT count(*) FROM http_sessions WHERE expires_at>?", new Timestamp(System.currentTimeMillis()));
        int capped = server("c", open + 1);
        cookie(call(a, "/set?v=one", null));
        // The new session on A fills the cap that C sees.
        assertThat(call(capped, "/set?v=two", null).statusCode()).isEqualTo(503);
    }

    // ------------------------------------------------------------------ fixture

    private int server(String name, int maxActive) throws Exception {
        var tomcat = new Tomcat();
        tomcat.setBaseDir(Files.createTempDirectory("sessions-" + name).toString());
        tomcat.setPort(0);
        tomcat.setHostname("127.0.0.1");
        tomcat.getEngine().setName("sessions-" + name);
        tomcat.getConnector();
        Context context = tomcat.addContext("", null);
        DatabaseSessions.install(context, () -> s.db(), maxActive);
        Tomcat.addServlet(context, "probe", new Probe());
        context.addServletMappingDecoded("/*", "probe");
        tomcat.start();
        servers.add(tomcat);
        return tomcat.getConnector().getLocalPort();
    }

    private HttpResponse<String> call(int port, String path, String session) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (session != null) request.header("Cookie", "JSESSIONID=" + session);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String cookie(HttpResponse<String> response) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith("JSESSIONID="))
                .map(c -> c.substring("JSESSIONID=".length(), c.indexOf(';')))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No session cookie: HTTP " + response.statusCode() + " "
                        + response.headers().map() + " " + response.body()));
    }

    private static String body(HttpResponse<String> response) {
        return response.body();
    }

    private int stored(String sql, Object... args) {
        Integer n = s.db().queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    /** Sets, reads, rotates and ends the request's session. */
    static final class Probe extends HttpServlet {
        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
            String out;
            try {
                out = switch (req.getPathInfo() == null
                        ? req.getServletPath()
                        : req.getServletPath() + req.getPathInfo()) {
                    case "/set" -> {
                        req.getSession(true).setAttribute("v", req.getParameter("v"));
                        yield req.getSession().getId();
                    }
                    case "/get" -> {
                        var session = req.getSession(false);
                        yield session == null ? "none" : String.valueOf(session.getAttribute("v"));
                    }
                    case "/rotate" -> req.changeSessionId();
                    case "/invalidate" -> {
                        req.getSession().invalidate();
                        yield "ended";
                    }
                    case "/short" -> {
                        req.getSession().setMaxInactiveInterval(1);
                        yield "short";
                    }
                    case "/unlisted" -> {
                        req.getSession().setAttribute("unlisted", new StringBuilder("not shared"));
                        yield "set";
                    }
                    case "/unlisted-read" -> req.getSession().getAttribute("unlisted") == null ? "absent" : "present";
                    case "/sign-in" -> {
                        var user = new ErpUser(
                                new Actor("u1", "w1", "owner@example.test", "Owner", "ADMIN", "w1"), "hash", 3);
                        var context = new SecurityContextImpl(
                                UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities()));
                        req.getSession()
                                .setAttribute(
                                        HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
                        req.getSession().setAttribute("csrf", new DefaultCsrfToken("X-XSRF-TOKEN", "_csrf", "token-1"));
                        yield "signed";
                    }
                    case "/signed-in" -> {
                        var context = (SecurityContext) req.getSession()
                                .getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
                        var user = (ErpUser) context.getAuthentication().getPrincipal();
                        var csrf = (CsrfToken) req.getSession().getAttribute("csrf");
                        yield user.actor().email() + " " + user.actor().role() + " v" + user.sessionVersion() + " "
                                + csrf.getToken();
                    }
                    default -> "unknown";
                };
            } catch (IllegalStateException tooManySessions) {
                res.sendError(503);
                return;
            }
            res.setContentType("text/plain");
            res.getWriter().write(out);
        }
    }
}
