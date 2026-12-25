package lk.dexlanka.erp.edge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.edge.EdgeService.EdgeProblem;
import lk.dexlanka.erp.edge.EdgeService.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.HtmlUtils;

/**
 * V126 shop server: the front door of the shop's tills. Every {@code /api} request is forwarded to the cloud workspace
 * unchanged (the cloud signs users in, checks roles and CSRF, and answers); session cookies come back without the
 * {@code Secure} flag when the till talks plain HTTP on the shop's network. Three things stay here:
 *
 * <ul>
 *   <li>the offline sales the tills send ({@code POST /api/pos/offline/sales}) and the unit-code claims of their carts
 *       ({@code POST /api/pos/offline/claims}) are always taken by the shop server, which queues and forwards them in
 *       order ({@link EdgeService#tillSale});
 *   <li>while the cloud cannot be reached, the offline pack, receipt numbers and device reports are answered from what
 *       the shop server holds, and every other request gets 503 {@code CLOUD_UNREACHABLE} at once (the tills switch to
 *       offline selling);
 *   <li>{@code /edge/status} (the health page, on the shop's network) and {@code /edge/backup} (the queue backup, from
 *       the shop server itself only).
 * </ul>
 *
 * <p>The V127 PayHere notify path is refused here (404 {@code CLOUD_ONLY}), online or not: payment links are made in
 * the cloud, so PayHere only ever learns the cloud's address. The customer's {@code /pay} page and its public calls are
 * forwarded like any other request.
 *
 * <p>A local answer needs a session the shop server saw the cloud open for that user ({@code GET /api/auth/me} passing
 * through) and, for a change, the CSRF token the cloud issued for it ({@code GET /api/auth/csrf}); both are kept as
 * SHA-256 only. Pages and assets of the web app are served by the application itself.
 */
public class EdgeGatewayFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(EdgeGatewayFilter.class);
    private static final int MAX_BODY = 10 * 1024 * 1024;
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    static final String SESSION = "JSESSIONID";
    private static final Set<String> HOP = Set.of(
            "connection",
            "keep-alive",
            "proxy-authenticate",
            "proxy-authorization",
            "proxy-connection",
            "te",
            "trailer",
            "transfer-encoding",
            "upgrade",
            "host",
            "content-length",
            "expect",
            "origin",
            "referer",
            "forwarded",
            "x-forwarded-for",
            "x-forwarded-host",
            "x-forwarded-proto",
            "x-forwarded-port",
            "x-real-ip",
            "date",
            "from",
            "via",
            "warning");
    private static final Set<String> SELLERS = Set.of("ADMIN", "SALES", "CASHIER");

    private final EdgeService edge;
    private final EdgeSettings settings;
    private final HttpClient http;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public EdgeGatewayFilter(
            EdgeService edge, EdgeSettings settings, HttpClient http, JdbcTemplate db, ObjectMapper json) {
        this.edge = edge;
        this.settings = settings;
        this.http = http;
        this.db = db;
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        String method = req.getMethod().toUpperCase(Locale.ROOT);
        try {
            switch (path) {
                case "/edge/status" -> {
                    page(res);
                    return;
                }
                case "/edge/status.json" -> {
                    write(res, 200, edge.status());
                    return;
                }
                case "/edge/backup" -> {
                    if (!loopback(req))
                        throw new EdgeProblem(403, "LOCAL_ONLY", "Open the backup on the shop server itself");
                    res.setHeader("Content-Disposition", "attachment; filename=\"shop-server-queue.json\"");
                    write(res, 200, edge.backup());
                    return;
                }
                default -> {}
            }
            // V127: PayHere posts its notifications to the cloud's address; a shop server neither takes nor relays
            // them, whatever the spelling.
            if (path.toLowerCase(Locale.ROOT).startsWith("/api/public/payments/payhere"))
                throw new EdgeProblem(
                        404, "CLOUD_ONLY", "Payment notifications go to the cloud workspace, not to a shop server");
            // The installation's own liveness (installer, update and service checks) stays on this computer.
            if (!path.startsWith("/api/") || (method.equals("GET") && path.equals("/api/health"))) {
                chain.doFilter(req, res);
                return;
            }
            byte[] body = body(req);
            boolean offline = !edge.online();
            if (method.equals("POST") && path.equals("/api/pos/offline/sales")) {
                var user = user(req, true);
                write(res, 200, edge.tillSale(user, req.getHeader("Idempotency-Key"), parse(body)));
                return;
            }
            if (method.equals("POST") && path.equals("/api/pos/offline/claims")) {
                write(res, 200, edge.claim(user(req, true), parse(body)));
                return;
            }
            if (method.equals("POST") && path.equals("/api/pos/offline/status")) {
                var report = parse(body);
                if (offline || edge.shopBlock(report.path("blockId").asText(null))) {
                    write(res, 200, edge.tillStatus(user(req, true), report));
                    return;
                }
            }
            if (offline && method.equals("GET") && path.equals("/api/pos/offline/pack")) {
                write(
                        res,
                        200,
                        edge.tillPack(user(req, false), req.getParameter("registerId"), req.getParameter("deviceId")));
                return;
            }
            if (offline && method.equals("POST") && path.equals("/api/pos/offline/blocks")) {
                var block = parse(body);
                write(
                        res,
                        200,
                        edge.tillBlock(
                                user(req, true),
                                block.path("registerId").asText(),
                                block.path("deviceId").asText()));
                return;
            }
            if (offline) throw unreachable();
            proxy(req, res, method, path, body);
        } catch (EdgeProblem e) {
            problem(res, e.status, e.code, e.getMessage());
        }
    }

    private EdgeProblem unreachable() {
        String state = edge.state();
        if (state.equals("UNPAIRED"))
            return new EdgeProblem(503, "SHOP_SERVER_NOT_PAIRED", "This shop server is not paired with the cloud yet");
        if (state.equals("REVOKED"))
            return new EdgeProblem(503, "SHOP_SERVER_REVOKED", "This shop server was revoked in the cloud");
        return new EdgeProblem(
                503,
                "CLOUD_UNREACHABLE",
                "The shop server cannot reach the cloud: the tills sell offline until it is back");
    }

    // ------------------------------------------------------------------ forwarding to the cloud

    private void proxy(HttpServletRequest req, HttpServletResponse res, String method, String path, byte[] body)
            throws IOException {
        var answer = send(
                req,
                method,
                path + (req.getQueryString() == null ? "" : "?" + req.getQueryString()),
                body,
                !learns(path));
        if (answer == null) {
            edge.markOffline();
            throw unreachable();
        }
        learn(req, method, path, answer);
        res.setStatus(answer.statusCode());
        for (var header : answer.headers().map().entrySet()) {
            String name = header.getKey().toLowerCase(Locale.ROOT);
            if (HOP.contains(name) || name.equals(":status")) continue;
            for (String value : header.getValue())
                res.addHeader(header.getKey(), name.equals("set-cookie") ? cookie(value, req.isSecure()) : value);
        }
        res.getOutputStream().write(answer.body());
    }

    private static boolean learns(String path) {
        return path.equals("/api/auth/me") || path.equals("/api/auth/csrf");
    }

    /** One request to the cloud with the till's headers, or null when the cloud could not be reached. */
    private HttpResponse<byte[]> send(
            HttpServletRequest req, String method, String pathAndQuery, byte[] body, boolean compressed) {
        var request = HttpRequest.newBuilder(URI.create(settings.cloud() + pathAndQuery))
                .timeout(TIMEOUT);
        for (String name : Collections.list(req.getHeaderNames())) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (HOP.contains(lower) || (!compressed && lower.equals("accept-encoding"))) continue;
            for (String value : Collections.list(req.getHeaders(name))) request.header(name, value);
        }
        if (req.getHeader("Origin") != null) request.header("Origin", settings.origin());
        request.method(
                method,
                body.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
        try {
            var answer = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
            int status = answer.statusCode();
            return status == 502 || status == 503 || status == 504 ? null : answer;
        } catch (IOException e) {
            log.debug(
                    "Cloud unreachable for {} {}: {}",
                    method,
                    pathAndQuery,
                    e.getClass().getSimpleName());
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /**
     * Keeps the session the cloud confirmed ({@code /api/auth/me}: the user of this cookie, in this shop server's
     * workspace) and its CSRF token ({@code /api/auth/csrf}), as SHA-256; forgets it on sign-out.
     */
    private void learn(HttpServletRequest req, String method, String path, HttpResponse<byte[]> answer) {
        String cookie = sessionCookie(req, answer);
        if (cookie == null) return;
        String hash = EdgeService.sha256(cookie);
        if (path.equals("/api/auth/logout")) {
            db.update(
                    "DELETE FROM edge_sessions WHERE session_hash=?",
                    EdgeService.sha256(String.valueOf(cookieOf(req))));
            return;
        }
        if (!method.equals("GET") || answer.statusCode() != 200 || !learns(path)) return;
        JsonNode body;
        try {
            body = json.readTree(answer.body());
        } catch (IOException e) {
            return;
        }
        if (path.equals("/api/auth/me")) {
            var link = edge.link();
            if (link == null
                    || !"TENANT".equals(body.path("kind").asText())
                    || !String.valueOf(link.get("workspace_id"))
                            .equals(body.path("tenant").path("id").asText())) return;
            db.update(
                    """
                    INSERT INTO edge_sessions(session_hash,user_id,user_name,role) VALUES(?,?,?,?)
                    ON CONFLICT (session_hash) DO UPDATE SET user_id=EXCLUDED.user_id,user_name=EXCLUDED.user_name,
                        role=EXCLUDED.role,seen_at=now()""",
                    hash,
                    body.path("id").asText(),
                    body.path("name").asText(),
                    body.path("role").asText());
            db.update("DELETE FROM edge_sessions WHERE seen_at<now()-interval '7 days'");
        } else if (body.hasNonNull("token"))
            db.update(
                    "UPDATE edge_sessions SET csrf_hash=? WHERE session_hash=?",
                    EdgeService.sha256(body.path("token").asText()),
                    hash);
    }

    /** The session cookie the cloud set in this answer, else the one the till sent. */
    private static String sessionCookie(HttpServletRequest req, HttpResponse<byte[]> answer) {
        for (String value : answer.headers().allValues("set-cookie"))
            if (value.startsWith(SESSION + "=")) {
                int end = value.indexOf(';');
                return value.substring(SESSION.length() + 1, end < 0 ? value.length() : end);
            }
        return cookieOf(req);
    }

    private static String cookieOf(HttpServletRequest req) {
        if (req.getCookies() == null) return null;
        for (Cookie c : req.getCookies()) if (SESSION.equals(c.getName())) return c.getValue();
        return null;
    }

    /** The cloud's cookie for the till: without Domain, and without Secure when the till uses plain HTTP. */
    static String cookie(String value, boolean secure) {
        var out = new StringBuilder();
        for (String part : value.split(";")) {
            String p = part.strip();
            String lower = p.toLowerCase(Locale.ROOT);
            if (lower.startsWith("domain=") || (!secure && lower.equals("secure"))) continue;
            if (!out.isEmpty()) out.append("; ");
            out.append(p);
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ local answers

    /**
     * The till user of this request: a session the cloud confirmed for a seller of this workspace and, for a change,
     * its CSRF token. While the cloud answers, an unknown session or token is checked with the cloud first.
     */
    private User user(HttpServletRequest req, boolean change) {
        String cookie = cookieOf(req);
        if (cookie == null) throw new EdgeProblem(401, "SIGN_IN", "Sign in first");
        String hash = EdgeService.sha256(cookie);
        var row = session(hash);
        if (row == null && edge.online()) {
            var me = send(req, "GET", "/api/auth/me", new byte[0], false);
            if (me != null) learn(req, "GET", "/api/auth/me", me);
            row = session(hash);
        }
        if (row == null)
            throw new EdgeProblem(
                    401, "SIGN_IN", "The shop server does not know this sign-in: sign in while the cloud is reachable");
        if (!SELLERS.contains(String.valueOf(row.get("role"))))
            throw new EdgeProblem(403, "FORBIDDEN", "Your role cannot sell at the till");
        if (change) {
            String token = req.getHeader("X-CSRF-TOKEN") != null
                    ? req.getHeader("X-CSRF-TOKEN")
                    : req.getHeader("X-XSRF-TOKEN");
            if (token == null) throw new EdgeProblem(403, "CSRF", "The request's CSRF token is missing");
            if (!EdgeService.sha256(token).equals(row.get("csrf_hash")) && edge.online()) {
                var csrf = send(req, "GET", "/api/auth/csrf", new byte[0], false);
                if (csrf != null) learn(req, "GET", "/api/auth/csrf", csrf);
                row = session(hash);
            }
            if (row == null || !EdgeService.sha256(token).equals(row.get("csrf_hash")))
                throw new EdgeProblem(403, "CSRF", "The request's CSRF token is not valid");
        }
        return new User(
                String.valueOf(row.get("user_id")),
                String.valueOf(row.get("user_name")),
                String.valueOf(row.get("role")));
    }

    private Map<String, Object> session(String hash) {
        var rows = db.queryForList("SELECT * FROM edge_sessions WHERE session_hash=?", hash);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static byte[] body(HttpServletRequest req) throws IOException {
        try (InputStream in = req.getInputStream()) {
            byte[] bytes = in.readNBytes(MAX_BODY + 1);
            if (bytes.length > MAX_BODY) throw new EdgeProblem(413, "TOO_LARGE", "The request is too large");
            return bytes;
        }
    }

    private JsonNode parse(byte[] body) {
        try {
            var node = json.readTree(body);
            if (node == null || !node.isObject()) throw new EdgeProblem(400, "INVALID", "A JSON object is required");
            return node;
        } catch (IOException e) {
            throw new EdgeProblem(400, "INVALID", "The request body is not JSON");
        }
    }

    private static boolean loopback(HttpServletRequest req) {
        try {
            return InetAddress.getByName(req.getRemoteAddr()).isLoopbackAddress();
        } catch (IOException e) {
            return false;
        }
    }

    private void write(HttpServletResponse res, int status, Object body) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json");
        res.setCharacterEncoding("UTF-8");
        res.setHeader("Cache-Control", "no-store");
        json.writeValue(res.getOutputStream(), body);
    }

    private void problem(HttpServletResponse res, int status, String code, String detail) throws IOException {
        var body = new LinkedHashMap<String, Object>();
        body.put("type", "about:blank");
        body.put("title", status == 503 ? "Service Unavailable" : "Request refused");
        body.put("status", status);
        body.put("detail", detail);
        body.put("code", code);
        res.setStatus(status);
        res.setContentType("application/problem+json");
        res.setCharacterEncoding("UTF-8");
        res.setHeader("Cache-Control", "no-store");
        json.writeValue(res.getOutputStream(), body);
    }

    // ------------------------------------------------------------------ health page

    private void page(HttpServletResponse res) throws IOException {
        var st = edge.status();
        var html = new StringBuilder();
        html.append(
                        "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta http-equiv=\"refresh\" content=\"15\">")
                .append(
                        "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>Shop server</title>")
                .append("<style>body{font:15px system-ui,sans-serif;margin:24px;max-width:760px;color:#1f2933}")
                .append(
                        "h1{font-size:22px}.state{display:inline-block;padding:2px 10px;border-radius:12px;font-weight:600}")
                .append(".ONLINE{background:#e3f6e8;color:#13652f}.OFFLINE{background:#fdecc8;color:#8a4b00}")
                .append(
                        ".REVOKED,.UNPAIRED{background:#fde2e1;color:#9b1c1c}.update{background:#fdecc8;padding:10px;border-radius:8px}")
                .append(
                        "table{border-collapse:collapse;width:100%;margin:8px 0 18px}td,th{text-align:left;padding:4px 8px;")
                .append("border-bottom:1px solid #e4e7eb}</style></head><body>");
        html.append("<h1>")
                .append(esc(st.getOrDefault("server_name", "Shop server")))
                .append("</h1>");
        html.append("<p><span class=\"state ")
                .append(esc(st.get("state")))
                .append("\">")
                .append(label(st))
                .append("</span> ");
        if (st.get("workspace_name") != null)
            html.append(esc(st.get("workspace_name"))).append(" · ").append(esc(st.get("site_name")));
        html.append("</p>");
        if (Boolean.TRUE.equals(st.get("update_required")))
            html.append("<p class=\"update\"><strong>Update shop server.</strong> The cloud needs version ")
                    .append(esc(st.get("min_version")))
                    .append(" or later; this one is ")
                    .append(esc(st.get("version")))
                    .append(". It keeps selling; install the update when the shop is closed.</p>");
        @SuppressWarnings("unchecked")
        var queue = (Map<String, Object>) st.get("queue");
        html.append("<table>");
        row(html, "Sales waiting to sync", queue.get("queued"));
        row(html, "Oldest waiting since", EdgeService.iso(queue.get("oldest")));
        row(html, "Refused by the cloud", queue.get("refused"));
        row(html, "Cloud offline since", st.get("cloud_offline_since"));
        row(html, "Last heartbeat", st.get("last_heartbeat_at"));
        row(html, "Last sync", st.get("last_sync_at"));
        row(html, "Last sync result", st.get("last_sync_summary"));
        row(html, "Version", st.get("version"));
        row(html, "Cloud", st.get("cloud"));
        row(html, "Last problem", st.get("last_error"));
        html.append(
                "</table><h2>Registers</h2><table><tr><th>Register</th><th>Pack</th><th>Offline numbers left</th></tr>");
        @SuppressWarnings("unchecked")
        var registers = (List<Map<String, Object>>) st.get("registers");
        for (var r : registers)
            html.append("<tr><td>")
                    .append(esc(r.get("code")))
                    .append(" · ")
                    .append(esc(r.get("name")))
                    .append("</td><td>")
                    .append(esc(EdgeService.iso(r.get("pack_at"))))
                    .append("</td><td>")
                    .append(esc(r.get("free_numbers")))
                    .append("</td></tr>");
        html.append("</table><p>Backup of the waiting sales: open <code>/edge/backup</code> on this computer. ")
                .append("This page refreshes every 15 seconds.</p></body></html>");
        res.setStatus(200);
        res.setContentType("text/html");
        res.setCharacterEncoding("UTF-8");
        res.setHeader("Cache-Control", "no-store");
        res.getOutputStream().write(html.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String label(Map<String, Object> st) {
        return switch (String.valueOf(st.get("state"))) {
            case "ONLINE" -> "Online";
            case "OFFLINE" -> "Cloud unreachable · selling offline";
            case "REVOKED" -> "Revoked in the cloud";
            default -> "Not paired";
        };
    }

    private static void row(StringBuilder html, String label, Object value) {
        html.append("<tr><th>")
                .append(esc(label))
                .append("</th><td>")
                .append(esc(value == null ? "—" : value))
                .append("</td></tr>");
    }

    private static String esc(Object value) {
        return HtmlUtils.htmlEscape(String.valueOf(value == null ? "" : value));
    }
}
