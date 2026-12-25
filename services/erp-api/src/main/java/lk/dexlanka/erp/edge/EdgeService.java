package lk.dexlanka.erp.edge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.dexlanka.erp.edge.CloudLink.CloudException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V126 shop server: the edge's own work, independent of HTTP. It pairs with the cloud once, reports a heartbeat, keeps
 * each register's V123 offline pack and a block of offline receipt numbers from the cloud, and forwards the sales the
 * tills handed over, oldest first, to the cloud's V123 import with each till's own idempotency key. While the cloud is
 * unreachable it answers the tills' offline requests from what it holds ({@link #tillPack}, {@link #tillBlock}, {@link
 * #tillSale}, {@link #claim}); the cloud stays the source of truth for everything it accepted.
 *
 * <p>Rules the edge enforces across all tills of the shop: a till numbers offline sales only from the part of a shop
 * block handed to it (device and user), and a unit code claimed by one till's cart cannot be claimed by another until
 * the claim lapses ({@link #CLAIM_LIFE}) or its sale reached the cloud and a fresh pack no longer lists it.
 */
public class EdgeService {
    private static final Logger log = LoggerFactory.getLogger(EdgeService.class);

    /** Numbers handed to one till device and user at a time (the till asks for more below 50 left). */
    static final int SUB_RANGE = 100;
    /** Ask the cloud for a new block while online once fewer numbers than this are free. */
    static final int REFILL_BELOW = 300;

    static final Duration CLAIM_LIFE = Duration.ofMinutes(15);
    static final Duration FORWARD_WAIT = Duration.ofSeconds(10);
    private static final String KEY = "^[a-zA-Z0-9_-]{8,120}$";
    private static final String DEVICE = "^[A-Za-z0-9_-]{8,64}$";
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final EdgeSettings settings;
    private final CloudLink cloud;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private volatile String credential;

    public EdgeService(
            EdgeSettings settings,
            CloudLink cloud,
            JdbcTemplate db,
            ObjectMapper json,
            PlatformTransactionManager transactions) {
        this.settings = settings;
        this.cloud = cloud;
        this.db = db;
        this.json = json;
        this.tx = new TransactionTemplate(transactions);
    }

    /** A refusal the shop server answers a till with (problem JSON). */
    public static final class EdgeProblem extends RuntimeException {
        final int status;
        final String code;

        EdgeProblem(int status, String code, String detail) {
            super(detail);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }
    }

    /** A till user the shop server recognised from the session the cloud opened for them. */
    public record User(String id, String name, String role) {}

    // ------------------------------------------------------------------ link

    public Map<String, Object> link() {
        var rows = db.queryForList("SELECT * FROM edge_link WHERE id=1");
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** UNPAIRED, ONLINE, OFFLINE or REVOKED. */
    public String state() {
        var link = link();
        return link == null ? "UNPAIRED" : String.valueOf(link.get("cloud_state"));
    }

    public boolean online() {
        return "ONLINE".equals(state());
    }

    /** The cloud did not answer: the shop server sells offline until a heartbeat gets through. */
    public void markOffline() {
        if (db.update("""
                UPDATE edge_link SET cloud_state='OFFLINE',cloud_offline_since=COALESCE(cloud_offline_since,now())
                WHERE id=1 AND cloud_state='ONLINE'""") > 0) log.warn("Shop server lost the cloud: selling offline");
    }

    private void markOnline() {
        if (db.update(
                        "UPDATE edge_link SET cloud_state='ONLINE',last_contact_at=now() WHERE id=1 AND cloud_state='OFFLINE'")
                > 0) log.info("Shop server reached the cloud again");
        db.update("UPDATE edge_link SET last_contact_at=now() WHERE id=1");
    }

    private void revoked(CloudException e) {
        db.update("UPDATE edge_link SET cloud_state='REVOKED',last_error=? WHERE id=1", cut(e.getMessage()));
        log.error("The cloud refused this shop server's credential ({}): pair it again", e.code());
    }

    String credential() {
        if (credential == null && Files.exists(settings.credentialFile())) {
            try {
                credential = Files.readString(settings.credentialFile(), StandardCharsets.UTF_8)
                        .strip();
            } catch (IOException e) {
                throw new IllegalStateException("The shop server's credential file cannot be read", e);
            }
        }
        return credential;
    }

    /**
     * Pairs once with the configured one-time code: the cloud answers the device credential, kept in a file only the
     * service account reads. True when paired (now or before).
     */
    public synchronized boolean pair() {
        boolean revoked = "REVOKED".equals(state());
        if (link() != null && credential() != null && !revoked) return true;
        if (settings.pairingCode() == null) return false;
        var body = json.createObjectNode()
                .put("pairingCode", settings.pairingCode())
                .put("version", settings.version())
                .put("host", host());
        JsonNode answer;
        try {
            answer = cloud.pair(body);
        } catch (CloudException e) {
            log.warn("Pairing with the cloud failed ({}): {}", e.code(), e.getMessage());
            return false;
        }
        saveCredential(answer.path("credential").asText());
        var server = answer.path("shop_server");
        var workspace = answer.path("workspace");
        db.update("DELETE FROM edge_link");
        if (revoked) {
            // A new shop server in the cloud: the blocks of the revoked one are not its own.
            db.update(
                    "UPDATE edge_registers SET block_id=NULL,block_first=NULL,block_last=NULL,next_no=NULL,pack=NULL");
            db.update("UPDATE edge_device_blocks SET status='RETIRED' WHERE status='ACTIVE'");
        }
        db.update(
                """
                INSERT INTO edge_link(id,shop_server_id,workspace_id,workspace_name,server_name,site_id,site_name,cloud_url,
                    cloud_state,last_contact_at,last_heartbeat_at,min_version,update_required)
                VALUES(1,?,?,?,?,?,?,?,'ONLINE',now(),now(),?,?)""",
                server.path("id").asText(),
                workspace.path("id").asText(),
                workspace.path("name").asText(),
                server.path("name").asText(),
                server.path("site_id").asText(),
                server.path("site_name").asText(),
                settings.cloud().toString(),
                answer.path("min_version").asText(null),
                answer.path("update_required").asBoolean(false));
        registers(answer.path("registers"));
        log.info("Shop server paired with the cloud as {}", server.path("name").asText());
        return true;
    }

    private void saveCredential(String value) {
        if (value == null || value.isBlank()) throw new IllegalStateException("The cloud answered no credential");
        try {
            Files.createDirectories(settings.dataDir());
            var tmp = settings.dataDir().resolve("credential.tmp");
            Files.writeString(tmp, value, StandardCharsets.UTF_8);
            if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix"))
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
            Files.move(
                    tmp,
                    settings.credentialFile(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            credential = value;
        } catch (IOException e) {
            throw new IllegalStateException("The shop server's credential could not be saved", e);
        }
    }

    private static String host() {
        try {
            String name = InetAddress.getLocalHost().getHostName();
            return name.length() > 120 ? name.substring(0, 120) : name;
        } catch (IOException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ heartbeat, packs, blocks

    /** Reports in; on success the link is online and the registers of the site are current. */
    public void heartbeat() {
        if (credential() == null || "REVOKED".equals(state())) return;
        var queue = db.queryForMap(
                "SELECT count(*) AS queued,min(received_at) AS oldest FROM edge_sales WHERE status='QUEUED'");
        var link = link();
        var body = json.createObjectNode()
                .put("version", settings.version())
                .put("queued", ((Number) queue.get("queued")).intValue())
                .put("oldestQueuedAt", iso(queue.get("oldest")))
                .put("cloudOfflineSince", iso(link == null ? null : link.get("cloud_offline_since")));
        try {
            var answer = cloud.heartbeat(credential(), body);
            markOnline();
            db.update(
                    "UPDATE edge_link SET last_heartbeat_at=now(),min_version=?,update_required=?,last_error=NULL WHERE id=1",
                    answer.path("min_version").asText(null),
                    answer.path("update_required").asBoolean(false));
            registers(answer.path("registers"));
        } catch (CloudException e) {
            failed(e);
        }
    }

    private void failed(CloudException e) {
        if (e.unreachable()) markOffline();
        else if (e.unauthorized()) revoked(e);
        else db.update("UPDATE edge_link SET last_error=? WHERE id=1", cut(e.code() + ": " + e.getMessage()));
    }

    private void registers(JsonNode list) {
        if (!list.isArray()) return;
        for (var r : list)
            db.update(
                    """
                    INSERT INTO edge_registers(register_id,code,name,receipt_prefix,active) VALUES(?,?,?,?,?)
                    ON CONFLICT (register_id) DO UPDATE SET code=EXCLUDED.code,name=EXCLUDED.name,
                        receipt_prefix=EXCLUDED.receipt_prefix,active=EXCLUDED.active,updated_at=now()""",
                    r.path("id").asText(),
                    r.path("code").asText(),
                    r.path("name").asText(),
                    r.path("receipt_prefix").asText(),
                    r.path("active").asBoolean(true));
    }

    /**
     * Downloads each register's pack and keeps a shop block with at least {@link #REFILL_BELOW} free numbers. Claims of
     * units whose sale reached the cloud before the new pack was made are dropped (the pack no longer lists them).
     */
    public void refreshPacks() {
        if (!online() || credential() == null) return;
        for (var reg : db.queryForList("SELECT * FROM edge_registers ORDER BY code")) {
            String id = String.valueOf(reg.get("register_id"));
            try {
                var pack = cloud.pack(credential(), id);
                tx.executeWithoutResult(status -> storePack(id, pack));
                var current = db.queryForMap("SELECT * FROM edge_registers WHERE register_id=?", id);
                if (Boolean.TRUE.equals(current.get("active")) && free(current) < REFILL_BELOW) {
                    var block = cloud.block(credential(), id);
                    tx.executeWithoutResult(status -> adopt(id, block));
                }
            } catch (CloudException e) {
                failed(e);
                if (e.unreachable() || e.unauthorized()) return;
                log.info("Register {} pack not refreshed: {} {}", reg.get("code"), e.code(), e.getMessage());
            }
        }
        db.update("""
                DELETE FROM edge_unit_claims WHERE (NOT bound AND expires_at<now())
                   OR (bound AND claim_key IN (SELECT s.idempotency_key FROM edge_sales s JOIN edge_registers r
                       ON r.register_id=s.register_id WHERE s.status<>'QUEUED' AND s.forwarded_at<=r.pack_at))""");
    }

    private void storePack(String registerId, JsonNode pack) {
        var copy = pack.deepCopy();
        if (copy instanceof ObjectNode o) o.remove("block");
        db.update(
                "UPDATE edge_registers SET pack=?::jsonb,pack_version=?,pack_at=now(),updated_at=now() WHERE register_id=?",
                copy.toString(),
                pack.path("version").asText(),
                registerId);
        if (pack.hasNonNull("block")) adopt(registerId, pack.path("block"));
    }

    /** Takes the cloud's block of the register when it is a new one; numbers continue after the last one used. */
    private void adopt(String registerId, JsonNode block) {
        if (block == null || block.isNull() || !block.hasNonNull("id")) return;
        var reg = db.queryForMap("SELECT block_id FROM edge_registers WHERE register_id=? FOR UPDATE", registerId);
        if (block.path("id").asText().equals(reg.get("block_id"))) return;
        long first = block.path("first_no").asLong();
        long last = block.path("last_no").asLong();
        long used = block.path("last_used_no").isNumber()
                ? block.path("last_used_no").asLong()
                : first - 1;
        db.update(
                "UPDATE edge_registers SET block_id=?,block_first=?,block_last=?,next_no=?,updated_at=now() WHERE register_id=?",
                block.path("id").asText(),
                first,
                last,
                Math.max(first, used + 1),
                registerId);
    }

    private static long free(Map<String, Object> reg) {
        if (reg.get("block_id") == null) return 0;
        return ((Number) reg.get("block_last")).longValue() - ((Number) reg.get("next_no")).longValue() + 1;
    }

    // ------------------------------------------------------------------ forwarding

    /** What one forwarding run did. */
    public record Run(int sent, int refused, boolean stopped, String summary) {}

    /**
     * Forwards the queued sales in the order the shop server received them, each with the till's own key and the
     * cashier who took it. A refusal (4xx) marks that sale REFUSED and goes on; no answer stops the run (the rest wait).
     * Then closes the run in the cloud, which answers "37 offline sales synced, 2 need review".
     */
    public synchronized Run forward(Duration budget) {
        if (!online() || credential() == null) return new Run(0, 0, true, null);
        String run = "run-" + UUID.randomUUID().toString().replace("-", "");
        var link = link();
        String offlineSince = iso(link.get("cloud_offline_since"));
        long deadline = System.nanoTime() + budget.toNanos();
        int sent = 0;
        int refused = 0;
        boolean stopped = false;
        while (System.nanoTime() < deadline) {
            var next = db.queryForList("SELECT * FROM edge_sales WHERE status='QUEUED' ORDER BY seq LIMIT 1");
            if (next.isEmpty()) break;
            var sale = next.getFirst();
            String id = String.valueOf(sale.get("id"));
            var body = json.createObjectNode()
                    .put("run", run)
                    .put("cashierId", String.valueOf(sale.get("cashier_id")))
                    .put("key", String.valueOf(sale.get("idempotency_key")));
            body.set("sale", read(sale.get("body")));
            try {
                var result = cloud.forward(credential(), body);
                db.update(
                        "UPDATE edge_sales SET status='FORWARDED',forwarded_at=now(),result=?::jsonb,attempts=attempts+1,last_error=NULL WHERE id=?",
                        result.toString(),
                        id);
                sent++;
            } catch (CloudException e) {
                if (e.unreachable() || e.unauthorized()) {
                    db.update("UPDATE edge_sales SET attempts=attempts+1 WHERE id=?", id);
                    failed(e);
                    stopped = true;
                    break;
                }
                db.update(
                        "UPDATE edge_sales SET status='REFUSED',attempts=attempts+1,last_error=? WHERE id=?",
                        cut(e.code() + ": " + e.getMessage()),
                        id);
                db.update(
                        "UPDATE edge_unit_claims SET bound=false,expires_at=now() WHERE claim_key=?",
                        sale.get("idempotency_key"));
                refused++;
            }
        }
        String summary = null;
        if (sent + refused > 0) {
            try {
                var finish = cloud.finish(
                        credential(),
                        json.createObjectNode()
                                .put("run", run)
                                .put("sent", sent)
                                .put("refused", refused)
                                .put("offlineSince", offlineSince));
                summary = finish.path("message").asText(null);
            } catch (CloudException e) {
                failed(e);
            }
            db.update(
                    "INSERT INTO edge_sync_runs(id,finished_at,sent,refused,summary) VALUES(?,now(),?,?,?)",
                    run,
                    sent,
                    refused,
                    summary);
            db.update("UPDATE edge_link SET last_sync_at=now(),last_sync_summary=? WHERE id=1", summary);
        }
        if (!stopped
                && online()
                && db.queryForObject("SELECT count(*) FROM edge_sales WHERE status='QUEUED'", Long.class) == 0)
            db.update("UPDATE edge_link SET cloud_offline_since=NULL WHERE id=1");
        return new Run(sent, refused, stopped, summary);
    }

    // ------------------------------------------------------------------ what the shop's tills ask while offline

    private Map<String, Object> register(String registerId) {
        var rows = db.queryForList("SELECT * FROM edge_registers WHERE register_id=?", registerId);
        if (rows.isEmpty() || rows.getFirst().get("pack") == null)
            throw new EdgeProblem(
                    404, "REGISTER_NOT_FOUND", "The shop server has no offline pack for this register yet");
        return rows.getFirst();
    }

    /**
     * The V123 offline pack of the register for this cashier, as the shop server holds it: the shift only when it is
     * theirs, unit codes and stock less what the shop's tills sold or claimed since the pack was made, the part of
     * the shop block this device and user number from, and how the shop server stands.
     */
    public Map<String, Object> tillPack(User user, String registerId, String deviceId) {
        device(deviceId);
        var reg = register(registerId);
        ObjectNode pack = (ObjectNode) read(reg.get("pack"));
        var session = pack.path("session");
        if (session.isObject() && user.id().equals(session.path("cashier_id").asText())) {
            var own = ((ObjectNode) session).deepCopy();
            own.remove("cashier_id");
            own.remove("cashier_name");
            pack.set("session", own);
        } else pack.putNull("session");
        pack.putObject("cashier").put("id", user.id()).put("name", user.name());
        var claimed = new HashSet<String>();
        for (var c : db.queryForList("SELECT item_id,serial FROM edge_unit_claims WHERE bound OR expires_at>now()"))
            claimed.add(c.get("item_id") + "|" + c.get("serial"));
        var units = json.createArrayNode();
        for (var u : pack.path("units"))
            if (!claimed.contains(
                    u.path("item_id").asText() + "|" + u.path("serial").asText())) units.add(u);
        pack.set("units", units);
        var sold = soldSince(reg);
        for (var item : pack.path("items"))
            if (item instanceof ObjectNode row
                    && row.hasNonNull("available")
                    && sold.containsKey(row.path("item_id").asText())) {
                var left = row.path("available")
                        .decimalValue()
                        .subtract(sold.get(row.path("item_id").asText()));
                row.put("available", left);
                if (left.signum() <= 0
                        && "AVAILABLE".equals(row.path("availability").asText()))
                    row.put("availability", "OUT_OF_STOCK");
            }
        pack.set("block", subRangeView(reg, active(registerId, deviceId, user)));
        pack.put("block_size", SUB_RANGE);
        pack.set("shop_server", shopServer());
        return json.convertValue(pack, Map.class);
    }

    /** Base quantities the shop's tills sold of each item since the register's pack was made (every queued sale). */
    private Map<String, BigDecimal> soldSince(Map<String, Object> reg) {
        var out = new HashMap<String, BigDecimal>();
        for (var row : db.queryForList(
                "SELECT body FROM edge_sales WHERE register_id=? AND (status='QUEUED' OR forwarded_at>?)",
                reg.get("register_id"),
                reg.get("pack_at")))
            for (var line : read(row.get("body")).path("cart").path("lines"))
                if (line.hasNonNull("itemId") && !line.hasNonNull("unit"))
                    out.merge(
                            line.path("itemId").asText(), line.path("quantity").decimalValue(), BigDecimal::add);
        return out;
    }

    private ObjectNode shopServer() {
        var link = link();
        var out = json.createObjectNode();
        out.put("name", link == null ? null : String.valueOf(link.get("server_name")));
        out.put("cloud", state());
        out.put("offline_since", link == null ? null : iso(link.get("cloud_offline_since")));
        out.put("queued", db.queryForObject("SELECT count(*) FROM edge_sales WHERE status='QUEUED'", Long.class));
        return out;
    }

    private Map<String, Object> active(String registerId, String deviceId, User user) {
        var rows = db.queryForList(
                "SELECT * FROM edge_device_blocks WHERE register_id=? AND device_id=? AND user_id=? AND status='ACTIVE' ORDER BY first_no DESC LIMIT 1",
                registerId,
                deviceId,
                user.id());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private JsonNode subRangeView(Map<String, Object> reg, Map<String, Object> range) {
        if (range == null) return json.nullNode();
        var out = json.createObjectNode();
        out.put("id", String.valueOf(range.get("block_id")));
        out.put("first_no", ((Number) range.get("first_no")).longValue());
        out.put("last_no", ((Number) range.get("last_no")).longValue());
        if (range.get("last_used_no") == null) out.putNull("last_used_no");
        else out.put("last_used_no", ((Number) range.get("last_used_no")).longValue());
        out.put("prefix", reg.get("receipt_prefix") + "-O-");
        return out;
    }

    /**
     * The next {@link #SUB_RANGE} numbers of the register's shop block for this device and user (their earlier part is
     * retired: its unused numbers stay unused). Only for the cashier whose shift is open on the register.
     */
    public Map<String, Object> tillBlock(User user, String registerId, String deviceId) {
        device(deviceId);
        return tx.execute(status -> {
            var reg = db.queryForMap("SELECT * FROM edge_registers WHERE register_id=? FOR UPDATE", registerId);
            var session = read(reg.get("pack")).path("session");
            if (!user.id().equals(session.path("cashier_id").asText()))
                throw new EdgeProblem(409, "NO_SHIFT", "Open your shift while the cloud is reachable to sell offline");
            if (reg.get("block_id") == null || free(reg) <= 0)
                throw new EdgeProblem(
                        409,
                        "NO_NUMBERS",
                        "The shop server has no offline receipt numbers left for register " + reg.get("code"));
            db.update(
                    "UPDATE edge_device_blocks SET status='RETIRED' WHERE register_id=? AND device_id=? AND user_id=? AND status='ACTIVE'",
                    registerId,
                    deviceId,
                    user.id());
            long first = ((Number) reg.get("next_no")).longValue();
            long last = Math.min(first + SUB_RANGE - 1, ((Number) reg.get("block_last")).longValue());
            db.update(
                    "INSERT INTO edge_device_blocks(id,register_id,block_id,device_id,user_id,first_no,last_no) VALUES(?,?,?,?,?,?,?)",
                    UUID.randomUUID().toString(),
                    registerId,
                    reg.get("block_id"),
                    deviceId,
                    user.id(),
                    first,
                    last);
            db.update("UPDATE edge_registers SET next_no=?,updated_at=now() WHERE register_id=?", last + 1, registerId);
            return json.convertValue(subRangeView(reg, active(registerId, deviceId, user)), Map.class);
        });
    }

    /** A till's report on a part of a shop block (last number used, sales waiting on the device). */
    public Map<String, Object> tillStatus(User user, JsonNode body) {
        int n = db.update(
                """
                UPDATE edge_device_blocks SET queued=?,reported_at=now(),
                       last_used_no=CASE WHEN ?::bigint IS NULL THEN last_used_no ELSE GREATEST(COALESCE(last_used_no,?::bigint),?::bigint) END
                WHERE register_id=? AND device_id=? AND user_id=? AND block_id=? AND status='ACTIVE'""",
                body.path("queued").asInt(0),
                number(body.path("lastUsedNo")),
                number(body.path("lastUsedNo")),
                number(body.path("lastUsedNo")),
                body.path("registerId").asText(),
                body.path("deviceId").asText(),
                user.id(),
                body.path("blockId").asText());
        return Map.of("queued", body.path("queued").asInt(0), "reported", n > 0);
    }

    /** Whether {@code blockId} is a cloud block the shop server holds (its numbers are handed out here). */
    public boolean shopBlock(String blockId) {
        return blockId != null
                        && db.queryForObject(
                                        "SELECT count(*) FROM edge_device_blocks WHERE block_id=?", Long.class, blockId)
                                > 0
                || blockId != null
                        && db.queryForObject(
                                        "SELECT count(*) FROM edge_registers WHERE block_id=?", Long.class, blockId)
                                > 0;
    }

    /**
     * Claims the unit codes of a till's cart for its sale ({@code key}, the sale's idempotency key) before the till
     * numbers it. A code another till of the shop claimed is refused with 409 {@code UNIT_TAKEN}; nothing is claimed
     * then. An unused claim lapses after {@link #CLAIM_LIFE}.
     */
    public Map<String, Object> claim(User user, JsonNode body) {
        String key = body.path("key").asText();
        if (!key.matches(KEY)) throw new EdgeProblem(422, "INVALID", "A valid sale key is required");
        String register = body.path("registerId").asText();
        String deviceId = device(body.path("deviceId").asText());
        var units = body.path("units");
        if (!units.isArray() || units.size() > 200) throw new EdgeProblem(422, "INVALID", "Up to 200 unit codes");
        return tx.execute(status -> {
            var taken = new ArrayList<String>();
            for (var u : units) {
                String item = u.path("itemId").asText();
                String serial = u.path("serial").asText().strip();
                int n = db.update(
                        """
                        INSERT INTO edge_unit_claims(item_id,serial,register_id,device_id,user_id,claim_key,expires_at)
                        VALUES(?,?,?,?,?,?,?)
                        ON CONFLICT (item_id,serial) DO UPDATE SET register_id=EXCLUDED.register_id,device_id=EXCLUDED.device_id,
                            user_id=EXCLUDED.user_id,claim_key=EXCLUDED.claim_key,bound=false,claimed_at=now(),expires_at=EXCLUDED.expires_at
                        WHERE edge_unit_claims.claim_key=EXCLUDED.claim_key
                           OR (NOT edge_unit_claims.bound AND edge_unit_claims.expires_at<now())""",
                        item,
                        serial,
                        register,
                        deviceId,
                        user.id(),
                        key,
                        Timestamp.from(Instant.now().plus(CLAIM_LIFE)));
                if (n == 0) taken.add(serial);
            }
            if (!taken.isEmpty()) {
                status.setRollbackOnly();
                throw new EdgeProblem(
                        409,
                        "UNIT_TAKEN",
                        (taken.size() == 1 ? "Unit code " : "Unit codes ") + String.join(", ", taken)
                                + (taken.size() == 1 ? " is" : " are") + " being sold on another till of this shop");
            }
            return Map.of("claimed", units.size(), "key", key);
        });
    }

    /**
     * Takes one offline sale from a till: checked, queued in order and kept until the cloud has it. A repeat with the
     * same key and content returns the first answer; the same key with other content, or a receipt number another sale
     * already has, is refused. A sale numbered from the shop block must use this device and user's part of it. While the
     * cloud answers, the queue is forwarded at once and the cloud's result returned; otherwise {@code status: QUEUED}.
     */
    public Map<String, Object> tillSale(User user, String key, JsonNode body) {
        if (key == null || !key.matches(KEY))
            throw new EdgeProblem(422, "INVALID", "A valid Idempotency-Key is required");
        String registerId = body.path("registerId").asText();
        String deviceId = device(body.path("deviceId").asText());
        long no = body.path("offlineNo").asLong(0);
        String number = body.path("number").asText();
        if (no <= 0
                || !number.matches("^[A-Z0-9]{1,8}-O-[0-9]{6,9}$")
                || !body.path("cart").path("lines").isArray())
            throw new EdgeProblem(422, "INVALID", "This is not an offline sale");
        var reg = register(registerId);
        if (!number.equals(reg.get("receipt_prefix") + "-O-" + String.format("%06d", no)))
            throw new EdgeProblem(409, "INVALID_NUMBER", "Offline receipt " + number + " does not match its number");
        String hash = sha256(body.toString());
        var result = tx.execute(status -> {
            var same = db.queryForList("SELECT * FROM edge_sales WHERE idempotency_key=?", key);
            if (!same.isEmpty()) {
                if (!hash.equals(same.getFirst().get("payload_hash")))
                    throw new EdgeProblem(
                            409, "KEY_REUSED", "Idempotency key was already used for a different request");
                return String.valueOf(same.getFirst().get("id"));
            }
            if (!db.queryForList("SELECT 1 FROM edge_sales WHERE register_id=? AND offline_no=?", registerId, no)
                    .isEmpty())
                throw new EdgeProblem(
                        409, "OFFLINE_NUMBER_USED", "Offline receipt " + number + " was already received");
            String blockId = body.path("blockId").asText();
            if (shopBlock(blockId)
                    && db.queryForList(
                                    "SELECT 1 FROM edge_device_blocks WHERE register_id=? AND block_id=? AND device_id=? AND user_id=? AND ? BETWEEN first_no AND last_no",
                                    registerId,
                                    blockId,
                                    deviceId,
                                    user.id(),
                                    no)
                            .isEmpty())
                throw new EdgeProblem(
                        409,
                        "OUTSIDE_RANGE",
                        "Offline receipt " + number + " is outside the numbers this till was given");
            String id = UUID.randomUUID().toString();
            db.update(
                    """
                    INSERT INTO edge_sales(id,register_id,offline_no,number,idempotency_key,payload_hash,cashier_id,device_id,
                        body,total_amount) VALUES(?,?,?,?,?,?,?,?,?::jsonb,?)""",
                    id,
                    registerId,
                    no,
                    number,
                    key,
                    hash,
                    user.id(),
                    deviceId,
                    body.toString(),
                    body.path("expectedTotal").decimalValue());
            for (var line : body.path("cart").path("lines"))
                for (var serial : line.path("serials"))
                    db.update(
                            """
                            INSERT INTO edge_unit_claims(item_id,serial,register_id,device_id,user_id,claim_key,bound,expires_at)
                            VALUES(?,?,?,?,?,?,true,now()) ON CONFLICT (item_id,serial) DO UPDATE SET bound=true,
                                claim_key=EXCLUDED.claim_key,register_id=EXCLUDED.register_id,device_id=EXCLUDED.device_id,
                                user_id=EXCLUDED.user_id""",
                            line.path("itemId").asText(),
                            serial.asText().strip(),
                            registerId,
                            deviceId,
                            user.id(),
                            key);
            db.update(
                    "UPDATE edge_device_blocks SET last_used_no=GREATEST(COALESCE(last_used_no,?),?) WHERE register_id=? AND device_id=? AND user_id=? AND ? BETWEEN first_no AND last_no",
                    no,
                    no,
                    registerId,
                    deviceId,
                    user.id(),
                    no);
            return id;
        });
        if (online()) forward(FORWARD_WAIT);
        return saleAnswer(result);
    }

    private Map<String, Object> saleAnswer(String id) {
        var row = db.queryForMap("SELECT * FROM edge_sales WHERE id=?", id);
        if ("FORWARDED".equals(row.get("status"))) return json.convertValue(read(row.get("result")), Map.class);
        if ("REFUSED".equals(row.get("status")))
            throw new EdgeProblem(409, "REFUSED_BY_CLOUD", String.valueOf(row.get("last_error")));
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("number", row.get("number"));
        out.put("status", "QUEUED");
        out.put("review_status", "NONE");
        out.put("shop_server", json.convertValue(shopServer(), Map.class));
        return out;
    }

    // ------------------------------------------------------------------ health page and backups

    /** What {@code /edge/status} shows: the link, the queue, the registers and the last runs (no secrets, no sales). */
    public Map<String, Object> status() {
        var out = new LinkedHashMap<String, Object>();
        var link = link();
        out.put("state", state());
        out.put("version", settings.version());
        out.put("cloud", settings.origin());
        out.put("pairing_code_set", settings.pairingCode() != null);
        if (link != null) {
            for (String k : List.of(
                    "server_name",
                    "workspace_name",
                    "site_name",
                    "paired_at",
                    "cloud_offline_since",
                    "last_contact_at",
                    "last_heartbeat_at",
                    "last_sync_at",
                    "last_sync_summary",
                    "min_version",
                    "update_required",
                    "last_error"))
                out.put(k, k.endsWith("_at") || k.endsWith("_since") ? iso(link.get(k)) : link.get(k));
        }
        out.put("queue", db.queryForMap("""
                        SELECT count(*) FILTER (WHERE status='QUEUED') AS queued,
                               count(*) FILTER (WHERE status='REFUSED') AS refused,
                               min(received_at) FILTER (WHERE status='QUEUED') AS oldest
                        FROM edge_sales"""));
        out.put("registers", db.queryForList("""
                        SELECT code,name,active,pack_at,pack_version,block_first,block_last,next_no,
                               CASE WHEN block_id IS NULL THEN 0 ELSE block_last-next_no+1 END AS free_numbers
                        FROM edge_registers ORDER BY code"""));
        out.put(
                "refused",
                db.queryForList(
                        "SELECT number,received_at,last_error FROM edge_sales WHERE status='REFUSED' ORDER BY seq DESC LIMIT 20"));
        out.put(
                "runs",
                db.queryForList(
                        "SELECT started_at,finished_at,sent,refused,summary FROM edge_sync_runs ORDER BY started_at DESC LIMIT 10"));
        return out;
    }

    /** Every sale not yet accepted by the cloud (queued and refused), with the tills' keys: the backup file's content. */
    public JsonNode backup() {
        var out = json.createObjectNode();
        out.put("exported_at", Instant.now().toString());
        var link = link();
        out.put("shop_server", link == null ? null : String.valueOf(link.get("server_name")));
        out.put("workspace", link == null ? null : String.valueOf(link.get("workspace_name")));
        ArrayNode sales = out.putArray("sales");
        for (var row : db.queryForList("SELECT * FROM edge_sales WHERE status<>'FORWARDED' ORDER BY seq")) {
            var sale = sales.addObject();
            sale.put("seq", ((Number) row.get("seq")).longValue());
            sale.put("number", String.valueOf(row.get("number")));
            sale.put("status", String.valueOf(row.get("status")));
            sale.put("idempotency_key", String.valueOf(row.get("idempotency_key")));
            sale.put("cashier_id", String.valueOf(row.get("cashier_id")));
            sale.put("received_at", iso(row.get("received_at")));
            sale.put("last_error", row.get("last_error") == null ? null : String.valueOf(row.get("last_error")));
            sale.set("body", read(row.get("body")));
        }
        return out;
    }

    /** Writes the backup file when sales wait (keeps the newest 20). */
    public void writeBackup() {
        if (db.queryForObject("SELECT count(*) FROM edge_sales WHERE status<>'FORWARDED'", Long.class) == 0) return;
        try {
            Files.createDirectories(settings.backupDir());
            var file = settings.backupDir().resolve("queue-" + STAMP.format(Instant.now()) + ".json");
            Files.writeString(file, json.writerWithDefaultPrettyPrinter().writeValueAsString(backup()));
            try (var files = Files.list(settings.backupDir())) {
                var old = files.filter(f -> f.getFileName().toString().startsWith("queue-"))
                        .sorted()
                        .toList();
                for (int i = 0; i < old.size() - 20; i++) Files.deleteIfExists(old.get(i));
            }
        } catch (IOException e) {
            log.warn("Shop server queue backup failed: {}", e.getMessage());
        }
    }

    // ------------------------------------------------------------------ helpers

    private static String device(String deviceId) {
        if (deviceId == null || !deviceId.matches(DEVICE))
            throw new EdgeProblem(422, "INVALID", "A valid device id is required");
        return deviceId;
    }

    private JsonNode read(Object value) {
        try {
            return value == null ? json.nullNode() : json.readTree(value.toString());
        } catch (IOException e) {
            throw new IllegalStateException("Stored JSON is not readable", e);
        }
    }

    private static Long number(JsonNode n) {
        return n.isNumber() ? n.asLong() : null;
    }

    static String iso(Object value) {
        if (value == null) return null;
        if (value instanceof Timestamp t) return t.toInstant().toString();
        if (value instanceof java.time.OffsetDateTime t) return t.toInstant().toString();
        if (value instanceof Instant t) return t.toString();
        return value.toString();
    }

    private static String cut(String text) {
        return text == null ? null : text.length() > 400 ? text.substring(0, 400) : text;
    }

    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
