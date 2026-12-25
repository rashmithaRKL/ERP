package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V126 hybrid shop server, the cloud side an administrator works with (Point of sale → Setup → Shop servers) and the
 * status the owner sees. A shop server belongs to one site (factory) of the workspace; at most one that is not revoked
 * per site. Creating one issues a one-time pairing code (only its SHA-256 is kept, 24 hours); the shop server exchanges
 * it for its device credential ({@link ShopServerEdgeService#pair}); revoking clears the credential and retires the
 * shop server's receipt blocks, so nothing it sends afterwards is accepted. {@code docs/deployment/SHOP_SERVER.md}.
 *
 * <p>Offline detection: every heartbeat schedules a {@link ShopServerWatch} job at the time the shop server would count
 * as silent ({@link #SILENT}); the job marks it offline and records {@code SHOP_SERVER_OFFLINE} (audit and outbox),
 * or reschedules itself after a newer heartbeat.
 */
@Service
public class ShopServerService {
    /** Without a heartbeat for this long, a paired shop server counts as offline. */
    static final Duration SILENT = Duration.ofMinutes(3);

    static final Duration PAIRING_LIFE = Duration.ofHours(24);
    static final String PAIRING_PREFIX = "dlsp1_";
    static final String CREDENTIAL_PREFIX = "dlss1_";
    static final String WATCH_KIND = "SHOP_SERVER_WATCH";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    private final Store s;
    private final BackgroundJobQueue jobs;
    private final ObjectMapper json;
    private final String minVersion;

    ShopServerService(
            Store s,
            BackgroundJobQueue jobs,
            ObjectMapper json,
            @Value("${app.shop-server.min-version:0.1.0}") String minVersion) {
        this.s = s;
        this.jobs = jobs;
        this.json = json;
        this.minVersion = minVersion;
    }

    String minVersion() {
        return minVersion;
    }

    // ------------------------------------------------------------------ reads

    private static final String VIEW = """
            SELECT x.id,x.name,x.site_id,f.name AS site_name,x.status,x.connectivity,x.offline_since,
                   x.last_heartbeat_at,x.last_address,x.version,x.queue_length,x.oldest_queued_at,x.cloud_offline_since,
                   x.paired_at,x.paired_host,x.pairing_expires_at,x.created_at,x.revoked_at,x.revoke_reason,x.last_sync_at,
                   u.name AS created_by_name
            FROM shop_servers x
            JOIN factories f ON f.tenant_id=x.tenant_id AND f.id=x.site_id
            JOIN users u ON u.tenant_id=x.tenant_id AND u.id=x.created_by
            """;

    /** Every shop server of the workspace (revoked ones last), with its latest forwarding run. */
    @Transactional(readOnly = true)
    public Map<String, Object> list(Actor a) {
        a.allow(PosAccess.BACK_OFFICE);
        var rows =
                s.list(VIEW + " WHERE x.tenant_id=? ORDER BY (x.status='REVOKED'),f.name,x.name LIMIT 200", a.tenant());
        var items = new ArrayList<Map<String, Object>>();
        for (var row : rows) items.add(view(a.tenant(), row));
        return Map.of("items", items, "min_version", minVersion, "silent_after_seconds", SILENT.toSeconds());
    }

    /** One shop server with its last 20 forwarding runs and the receipt blocks it holds. */
    @Transactional(readOnly = true)
    public Map<String, Object> detail(Actor a, String id) {
        a.allow(PosAccess.BACK_OFFICE);
        var row = server(a.tenant(), id);
        var out = view(a.tenant(), row);
        out.put("syncs", s.list("""
                        SELECT id,status,started_at,finished_at,offline_since,sent,posted,flagged,held,refused
                        FROM shop_server_syncs WHERE tenant_id=? AND shop_server_id=?
                        ORDER BY started_at DESC LIMIT 20""", a.tenant(), id));
        out.put("blocks", s.list("""
                        SELECT b.id,r.code AS register_code,r.name AS register_name,b.first_no,b.last_no,b.last_used_no,
                               b.status,b.reserved_at,r.receipt_prefix
                        FROM shop_server_blocks l
                        JOIN pos_offline_blocks b ON b.tenant_id=l.tenant_id AND b.id=l.block_id
                        JOIN pos_registers r ON r.tenant_id=l.tenant_id AND r.id=l.register_id
                        WHERE l.tenant_id=? AND l.shop_server_id=? ORDER BY b.reserved_at DESC LIMIT 20""", a.tenant(), id));
        return out;
    }

    private Map<String, Object> server(String tenant, String id) {
        var rows = s.list(VIEW + " WHERE x.tenant_id=? AND x.id=?", tenant, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Shop server not found");
        return rows.getFirst();
    }

    /** The row as the web shows it: whether it is silent now, whether it needs an update, its last run. */
    Map<String, Object> view(String tenant, Map<String, Object> row) {
        var out = new LinkedHashMap<String, Object>(row);
        boolean paired = "PAIRED".equals(row.get("status"));
        OffsetDateTime beat = time(row.get("last_heartbeat_at"));
        out.put(
                "silent",
                paired
                        && (beat == null
                                || beat.isBefore(
                                        OffsetDateTime.now(ZoneOffset.UTC).minus(SILENT))));
        out.put("update_required", paired && older(str(row, "version"), minVersion));
        out.put("min_version", minVersion);
        var last = s.list("""
                SELECT finished_at,offline_since,sent,posted,flagged,held,refused FROM shop_server_syncs
                WHERE tenant_id=? AND shop_server_id=? AND status='FINISHED' ORDER BY finished_at DESC LIMIT 1""", tenant, row.get("id"));
        out.put("last_sync", last.isEmpty() ? null : last.getFirst());
        return out;
    }

    /** The state section for the owner's attention: each shop server that is not revoked. */
    List<Map<String, Object>> statusOf(String tenant) {
        var out = new ArrayList<Map<String, Object>>();
        for (var row : s.list(VIEW + " WHERE x.tenant_id=? AND x.status<>'REVOKED' ORDER BY f.name,x.name", tenant))
            out.add(view(tenant, row));
        return out;
    }

    // ------------------------------------------------------------------ administrator commands

    /**
     * Creates a shop server for a site and issues its pairing code. The code is in this answer only: a replay of the
     * same request returns {@code pairing_code: null} (issue a new code instead).
     */
    @Transactional
    public Map<String, Object> create(Actor a, ShopServerCommands.Create c, String key) {
        a.allow();
        String[] issued = new String[1];
        var stored = s.once(a, key, "shop-server-create", c, () -> {
            String name = c.name().strip();
            var site = s.list("SELECT id,name FROM factories WHERE tenant_id=? AND id=?", a.tenant(), c.siteId());
            if (site.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Site not found");
            require(
                    s.list(
                                    "SELECT 1 FROM shop_servers WHERE tenant_id=? AND site_id=? AND status<>'REVOKED'",
                                    a.tenant(),
                                    c.siteId())
                            .isEmpty(),
                    "Site " + site.getFirst().get("name")
                            + " already has a shop server: revoke it first to replace the computer");
            require(
                    s.list(
                                    "SELECT 1 FROM shop_servers WHERE tenant_id=? AND lower(btrim(name))=lower(?) AND status<>'REVOKED'",
                                    a.tenant(),
                                    name)
                            .isEmpty(),
                    "A shop server named " + name + " already exists");
            String id = id();
            String secret = secret();
            s.db().update(
                            """
                            INSERT INTO shop_servers(id,tenant_id,site_id,name,pairing_hash,pairing_expires_at,created_by)
                            VALUES(?,?,?,?,?,now()+make_interval(hours => ?),?)""",
                            id,
                            a.tenant(),
                            c.siteId(),
                            name,
                            Store.sha256(secret),
                            (int) PAIRING_LIFE.toHours(),
                            a.id());
            issued[0] = token(PAIRING_PREFIX, a.tenant(), id, secret);
            s.audit(
                    a,
                    "SHOP_SERVER_CREATED",
                    name,
                    "Shop server " + name + " created for site "
                            + site.getFirst().get("name") + "; pairing code issued, valid 24 hours",
                    "SHOP_SERVER",
                    id);
            return view(a.tenant(), server(a.tenant(), id));
        });
        return withCode(stored, issued[0]);
    }

    /** A new pairing code for a shop server that is not paired yet; the earlier code stops working. */
    @Transactional
    public Map<String, Object> pairingCode(Actor a, String id, ShopServerCommands.PairingCode c, String key) {
        a.allow();
        String[] issued = new String[1];
        var stored = s.once(a, key, "shop-server-pairing-code:" + id, c, () -> {
            var row = lock(a.tenant(), id);
            require(
                    "PENDING".equals(row.get("status")),
                    "Shop server " + row.get("name") + " is "
                            + str(row, "status").toLowerCase()
                            + ": a pairing code is only for a shop server that is not paired yet");
            String secret = secret();
            s.db().update(
                            "UPDATE shop_servers SET pairing_hash=?,pairing_expires_at=now()+make_interval(hours => ?) WHERE tenant_id=? AND id=?",
                            Store.sha256(secret),
                            (int) PAIRING_LIFE.toHours(),
                            a.tenant(),
                            id);
            issued[0] = token(PAIRING_PREFIX, a.tenant(), id, secret);
            s.audit(
                    a,
                    "SHOP_SERVER_PAIRING_CODE_ISSUED",
                    str(row, "name"),
                    "New pairing code for shop server " + row.get("name") + ", valid 24 hours; the earlier code no"
                            + " longer works",
                    "SHOP_SERVER",
                    id);
            return view(a.tenant(), server(a.tenant(), id));
        });
        return withCode(stored, issued[0]);
    }

    /**
     * Revokes a shop server: its credential and pairing code stop working at once and its receipt blocks are retired.
     * Sales still waiting on it stay there (it shows them, and can export them as a backup file) until it is paired
     * again as a new shop server; the answer says how many it reported.
     */
    @Transactional
    public Map<String, Object> revoke(Actor a, String id, ShopServerCommands.Revoke c, String key) {
        a.allow();
        return s.once(a, key, "shop-server-revoke:" + id, c, () -> {
            var row = lock(a.tenant(), id);
            require(!"REVOKED".equals(row.get("status")), "Shop server " + row.get("name") + " is already revoked");
            s.db().update("""
                            UPDATE shop_servers SET status='REVOKED',credential_hash=NULL,pairing_hash=NULL,
                                   pairing_expires_at=NULL,revoked_at=now(),revoked_by=?,revoke_reason=?
                            WHERE tenant_id=? AND id=?""", a.id(), c.reason().strip(), a.tenant(), id);
            int retired = s.db().update("""
                            UPDATE pos_offline_blocks SET status='RETIRED',retired_at=now()
                            WHERE tenant_id=? AND device_id=? AND status='ACTIVE'""", a.tenant(), PosOfflineService.shopDevice(id));
            int queued = ((Number) row.get("queue_length")).intValue();
            s.audit(
                    a,
                    "SHOP_SERVER_REVOKED",
                    str(row, "name"),
                    "Shop server " + row.get("name") + " revoked: " + c.reason().strip()
                            + (retired > 0 ? "; " + retired + " receipt block(s) retired" : "")
                            + (queued > 0 ? "; it last reported " + queued + " sale(s) waiting" : ""),
                    "SHOP_SERVER",
                    id);
            var out = view(a.tenant(), server(a.tenant(), id));
            out.put("queued_at_revoke", queued);
            return out;
        });
    }

    private Map<String, Object> lock(String tenant, String id) {
        var rows = s.list("SELECT * FROM shop_servers WHERE tenant_id=? AND id=? FOR UPDATE", tenant, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Shop server not found");
        return rows.getFirst();
    }

    private static Map<String, Object> withCode(Map<String, Object> stored, String code) {
        var out = new LinkedHashMap<String, Object>(stored);
        out.put("pairing_code", code);
        return out;
    }

    // ------------------------------------------------------------------ heartbeat watch

    /**
     * After a heartbeat (inside its transaction): back online when it was offline, and a watch job due when the shop
     * server would count as silent, unless one is pending.
     */
    void heard(Actor server, Map<String, Object> before) {
        String id = str(before, "id");
        if ("OFFLINE".equals(before.get("connectivity"))) {
            OffsetDateTime since = time(before.get("offline_since"));
            int queued = ((Number) s.one(
                                    "SELECT queue_length FROM shop_servers WHERE tenant_id=? AND id=?",
                                    server.tenant(),
                                    id)
                            .get("queue_length"))
                    .intValue();
            s.audit(
                    server,
                    "SHOP_SERVER_ONLINE",
                    str(before, "name"),
                    before.get("name") + " is back online"
                            + (since == null ? "" : " after " + minutes(since) + " min")
                            + (queued > 0 ? " · " + queued + " sales waiting to sync" : ""),
                    "SHOP_SERVER",
                    id);
        }
        if (!Boolean.TRUE.equals(before.get("watch_pending"))) schedule(server.tenant(), id, Instant.now());
    }

    private void schedule(String tenant, String id, Instant lastBeat) {
        var row = s.one(
                "UPDATE shop_servers SET watch_pending=true,watch_seq=watch_seq+1 WHERE tenant_id=? AND id=? RETURNING watch_seq",
                tenant,
                id);
        var payload = json.createObjectNode().put("shopServerId", id);
        jobs.enqueue(
                tenant,
                WATCH_KIND,
                "watch-" + id + "-" + row.get("watch_seq"),
                payload,
                lastBeat.plus(SILENT).plusSeconds(5),
                3);
    }

    /**
     * The watch job: a paired shop server silent for {@link #SILENT} is marked offline (since its last heartbeat) and
     * {@code SHOP_SERVER_OFFLINE} is recorded; one heard from since is watched again from its last heartbeat.
     */
    @Transactional
    public void watch(Actor system, String id) {
        var rows = s.list("SELECT * FROM shop_servers WHERE tenant_id=? AND id=? FOR UPDATE", system.tenant(), id);
        if (rows.isEmpty()) return;
        var row = rows.getFirst();
        s.db().update("UPDATE shop_servers SET watch_pending=false WHERE tenant_id=? AND id=?", system.tenant(), id);
        if (!"PAIRED".equals(row.get("status")) || "OFFLINE".equals(row.get("connectivity"))) return;
        OffsetDateTime beat = time(row.get("last_heartbeat_at"));
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (beat != null && beat.isAfter(now.minus(SILENT))) {
            schedule(system.tenant(), id, beat.toInstant());
            return;
        }
        OffsetDateTime since = beat == null ? now : beat;
        s.db().update(
                        "UPDATE shop_servers SET connectivity='OFFLINE',offline_since=? WHERE tenant_id=? AND id=?",
                        since,
                        system.tenant(),
                        id);
        int queued = ((Number) row.get("queue_length")).intValue();
        s.audit(
                system,
                "SHOP_SERVER_OFFLINE",
                str(row, "name"),
                row.get("name") + " offline since "
                        + since.atZoneSameInstant(Store.BUSINESS_ZONE).format(CLOCK)
                        + (queued > 0 ? " · " + queued + " sales waiting" : ""),
                "SHOP_SERVER",
                id);
    }

    // ------------------------------------------------------------------ helpers

    static String secret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** {@code prefix + base64url(workspace|shop server) + "." + secret}; only the secret's SHA-256 is stored. */
    static String token(String prefix, String tenant, String serverId, String secret) {
        String who = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString((tenant + "|" + serverId).getBytes(StandardCharsets.UTF_8));
        return prefix + who + "." + secret;
    }

    /** The parts of a token: workspace, shop server and secret; null when it is not one of {@code prefix}. */
    static String[] parse(String prefix, String token) {
        if (token == null || !token.startsWith(prefix) || token.length() > 400) return null;
        String body = token.substring(prefix.length());
        int dot = body.indexOf('.');
        if (dot <= 0 || dot == body.length() - 1) return null;
        try {
            String who = new String(Base64.getUrlDecoder().decode(body.substring(0, dot)), StandardCharsets.UTF_8);
            int bar = who.indexOf('|');
            if (bar <= 0 || bar == who.length() - 1) return null;
            String secret = body.substring(dot + 1);
            if (!secret.matches("[A-Za-z0-9_-]{40,60}")) return null;
            return new String[] {who.substring(0, bar), who.substring(bar + 1), secret};
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Whether {@code version} is below {@code minimum} (dotted numbers; a version that is not numeric never is). */
    static boolean older(String version, String minimum) {
        if (version == null || minimum == null) return false;
        String[] a = version.split("[.+-]");
        String[] b = minimum.split("[.+-]");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            String x = i < a.length ? a[i] : "0";
            String y = i < b.length ? b[i] : "0";
            if (!x.matches("\\d{1,9}") || !y.matches("\\d{1,9}")) return false;
            int cmp = Integer.compare(Integer.parseInt(x), Integer.parseInt(y));
            if (cmp != 0) return cmp < 0;
        }
        return false;
    }

    static OffsetDateTime time(Object value) {
        if (value == null) return null;
        if (value instanceof OffsetDateTime t) return t;
        if (value instanceof java.sql.Timestamp t) return t.toInstant().atOffset(ZoneOffset.UTC);
        if (value instanceof Instant t) return t.atOffset(ZoneOffset.UTC);
        return OffsetDateTime.parse(value.toString().replace(' ', 'T'));
    }

    private static long minutes(OffsetDateTime since) {
        return Math.max(
                1, Duration.between(since, OffsetDateTime.now(ZoneOffset.UTC)).toMinutes());
    }
}
