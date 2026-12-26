package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.str;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.branches.BranchDirectory;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;

/**
 * V126 hybrid shop server, what a paired shop server may do in the cloud ({@code /edge-api/v1}, {@link
 * ShopServerEdgeController}). Its device credential names its workspace and shop server; the credential's secret is
 * compared with the stored SHA-256 under that workspace's row-level security ({@link #authenticate}), so a credential
 * opens nothing but its own shop server's rows, and only these operations: report a heartbeat, download the offline
 * pack of a register of its site, reserve a block of offline receipt numbers for such a register, forward an offline
 * sale (into the same V123 import a till uses, as the cashier who took it, with the till's own key) and close a
 * forwarding run. A revoked or unknown credential gets 401; a suspended workspace or one without the POS module 403.
 */
@Service
public class ShopServerEdgeService {
    /** Offline receipt numbers reserved per shop server block (V123 caps a block below 1,000). */
    static final int BLOCK_SIZE = 900;

    private static final Set<String> SELLERS = Set.of("ADMIN", "SALES", "CASHIER");

    private final Store s;
    private final ShopServerService servers;
    private final PosOfflineService offline;
    private final Entitlements entitlements;
    private final TransactionTemplate tx;
    private final BranchDirectory branches;

    ShopServerEdgeService(
            Store s,
            ShopServerService servers,
            PosOfflineService offline,
            Entitlements entitlements,
            PlatformTransactionManager transactions,
            BranchDirectory branches) {
        this.s = s;
        this.branches = branches;
        this.servers = servers;
        this.offline = offline;
        this.entitlements = entitlements;
        this.tx = new TransactionTemplate(transactions);
    }

    /**
     * A paired shop server: {@code actor} (id = the shop server's id, role SYSTEM) is what the edge operations take, so
     * they run in its workspace, and what the audit trail records.
     */
    record Identity(String tenant, String id, String name, String siteId, String createdBy, Actor actor) {}

    /** The shop server behind an actor from {@link #authenticate}. */
    private Identity me(Actor server) {
        var row = s.one(
                "SELECT id,name,site_id,created_by FROM shop_servers WHERE tenant_id=? AND id=? AND status='PAIRED'",
                server.tenant(),
                server.id());
        return identity(server.tenant(), row);
    }

    // ------------------------------------------------------------------ authentication and pairing

    /** The shop server of a {@code Bearer} device credential, or 401 (unknown, revoked) or 403 (workspace). */
    public Actor authenticate(String authorization) {
        String token = authorization != null && authorization.startsWith("Bearer ")
                ? authorization.substring(7).strip()
                : null;
        String[] parts = ShopServerService.parse(ShopServerService.CREDENTIAL_PREFIX, token);
        if (parts == null)
            throw refused(
                    HttpStatus.UNAUTHORIZED, "SHOP_SERVER_UNAUTHORIZED", "Sign in with the shop server's credential");
        return TenantContext.call(
                parts[0],
                () -> tx.execute(status -> {
                    var rows = s.list(
                            "SELECT id,name,site_id,created_by,status,credential_hash FROM shop_servers WHERE tenant_id=? AND id=?",
                            parts[0],
                            parts[1]);
                    if (rows.isEmpty())
                        throw refused(
                                HttpStatus.UNAUTHORIZED, "SHOP_SERVER_UNAUTHORIZED", "Unknown shop server credential");
                    var row = rows.getFirst();
                    if ("REVOKED".equals(row.get("status")))
                        throw refused(
                                HttpStatus.UNAUTHORIZED,
                                "SHOP_SERVER_REVOKED",
                                "This shop server was revoked in the cloud: pair it again with a new pairing code");
                    if (row.get("credential_hash") == null || !matches(parts[2], str(row, "credential_hash")))
                        throw refused(
                                HttpStatus.UNAUTHORIZED, "SHOP_SERVER_UNAUTHORIZED", "Unknown shop server credential");
                    workspaceOpen(parts[0]);
                    return identity(parts[0], row).actor();
                }));
    }

    /**
     * Exchanges a one-time pairing code for the shop server's device credential (only its SHA-256 is kept). The code
     * works once, within 24 hours, for a shop server that is not paired yet. The credential is in this answer only.
     */
    public Map<String, Object> pair(ShopServerCommands.Pair c, String address) {
        String[] parts = ShopServerService.parse(
                ShopServerService.PAIRING_PREFIX, c.pairingCode().strip());
        if (parts == null) throw invalidCode();
        return TenantContext.call(
                parts[0],
                () -> tx.execute(status -> {
                    var rows = s.list(
                            "SELECT * FROM shop_servers WHERE tenant_id=? AND id=? FOR UPDATE", parts[0], parts[1]);
                    if (rows.isEmpty()) throw invalidCode();
                    var row = rows.getFirst();
                    OffsetDateTime expires = ShopServerService.time(row.get("pairing_expires_at"));
                    if (!"PENDING".equals(row.get("status"))
                            || row.get("pairing_hash") == null
                            || expires == null
                            || !expires.isAfter(OffsetDateTime.now(ZoneOffset.UTC))
                            || !matches(parts[2], str(row, "pairing_hash"))) throw invalidCode();
                    workspaceOpen(parts[0]);
                    String secret = ShopServerService.secret();
                    String host = c.host() == null || c.host().isBlank()
                            ? null
                            : c.host().strip();
                    s.db().update("""
                            UPDATE shop_servers SET status='PAIRED',credential_hash=?,pairing_hash=NULL,pairing_expires_at=NULL,
                                   paired_at=now(),paired_host=?,version=?,last_heartbeat_at=now(),last_address=?,
                                   connectivity='ONLINE',offline_since=NULL
                            WHERE tenant_id=? AND id=?""", Store.sha256(secret), host, c.version(), address(address), parts[0], parts[1]);
                    var me = identity(parts[0], row);
                    s.audit(
                            me.actor(),
                            "SHOP_SERVER_PAIRED",
                            me.name(),
                            "Shop server " + me.name() + " paired" + (host == null ? "" : " from " + host)
                                    + " (version " + c.version() + ")",
                            "SHOP_SERVER",
                            me.id());
                    servers.heard(me.actor(), row);
                    var workspace = s.one("SELECT id,name FROM tenants WHERE id=?", parts[0]);
                    var out = new LinkedHashMap<String, Object>();
                    out.put(
                            "credential",
                            ShopServerService.token(ShopServerService.CREDENTIAL_PREFIX, parts[0], parts[1], secret));
                    out.put("workspace", workspace);
                    out.putAll(describe(me));
                    return out;
                }));
    }

    private static ErrorResponseException invalidCode() {
        return refused(
                HttpStatus.UNAUTHORIZED,
                "PAIRING_CODE_INVALID",
                "This pairing code is not valid, already used or expired: ask the administrator for a new one");
    }

    private void workspaceOpen(String tenant) {
        var t = s.list("SELECT status FROM tenants WHERE id=?", tenant);
        if (t.isEmpty() || !"ACTIVE".equals(t.getFirst().get("status")))
            throw refused(HttpStatus.FORBIDDEN, "WORKSPACE_SUSPENDED", "This workspace is suspended");
        if (!entitlements.of(tenant).includes("POS"))
            throw refused(HttpStatus.FORBIDDEN, "MODULE_NOT_ENTITLED", "Point of sale is not included in the plan");
    }

    private Identity identity(String tenant, Map<String, Object> row) {
        String id = str(row, "id");
        String name = str(row, "name");
        return new Identity(
                tenant,
                id,
                name,
                str(row, "site_id"),
                str(row, "created_by"),
                new Actor(id, tenant, "", name, Store.SYSTEM));
    }

    private static boolean matches(String secret, String storedHash) {
        return MessageDigest.isEqual(
                Store.sha256(secret).getBytes(StandardCharsets.UTF_8), storedHash.getBytes(StandardCharsets.UTF_8));
    }

    private static String address(String address) {
        return address == null ? null : address.length() > 64 ? address.substring(0, 64) : address;
    }

    // ------------------------------------------------------------------ what a paired shop server does

    /** The shop server, its site and the minimum version, with the registers of its site. */
    private Map<String, Object> describe(Identity me) {
        var server = s.one("""
                SELECT x.id,x.name,x.site_id,f.name AS site_name,x.version FROM shop_servers x
                JOIN factories f ON f.tenant_id=x.tenant_id AND f.id=x.site_id WHERE x.tenant_id=? AND x.id=?""", me.tenant(), me.id());
        var out = new LinkedHashMap<String, Object>();
        out.put("shop_server", server);
        // V132: the branch at the shop server's site (its name, address and hours), null without one.
        out.put("branch", branches.briefOfSite(me.tenant(), me.siteId()));
        out.put("min_version", servers.minVersion());
        out.put("update_required", ShopServerService.older(str(server, "version"), servers.minVersion()));
        out.put("server_time", OffsetDateTime.now(ZoneOffset.UTC).toString());
        out.put("registers", registers(me));
        return out;
    }

    private List<Map<String, Object>> registers(Identity me) {
        return s.list("""
                SELECT r.id,r.code,r.name,r.receipt_prefix,r.active FROM pos_registers r
                JOIN warehouses w ON w.tenant_id=r.tenant_id AND w.id=r.warehouse_id
                WHERE r.tenant_id=? AND w.factory_id=? ORDER BY r.code""", me.tenant(), me.siteId());
    }

    /** A register of the shop server's site, or 404 (a register of another site is not its business). */
    private Map<String, Object> register(Identity me, String registerId, boolean lock) {
        var rows = s.list("""
                SELECT r.*,w.name AS warehouse_name FROM pos_registers r
                JOIN warehouses w ON w.tenant_id=r.tenant_id AND w.id=r.warehouse_id
                WHERE r.tenant_id=? AND r.id=? AND w.factory_id=?""" + (lock ? " FOR UPDATE OF r" : ""), me.tenant(), registerId, me.siteId());
        if (rows.isEmpty())
            throw refused(HttpStatus.NOT_FOUND, "REGISTER_NOT_FOUND", "Register not found in this shop");
        return rows.getFirst();
    }

    /**
     * Every 30 seconds: the shop server's version, how many sales wait in its queue (and since when) and since when it
     * could not reach the cloud. Marks it online (recording {@code SHOP_SERVER_ONLINE} after an outage) and answers
     * the minimum version and the registers of its site.
     */
    @Transactional
    public Map<String, Object> heartbeat(Actor server, ShopServerCommands.Heartbeat c, String address) {
        var me = me(server);
        var before = s.one("SELECT * FROM shop_servers WHERE tenant_id=? AND id=? FOR UPDATE", me.tenant(), me.id());
        s.db().update(
                        """
                        UPDATE shop_servers SET last_heartbeat_at=now(),last_address=?,version=?,queue_length=?,
                               oldest_queued_at=?,cloud_offline_since=?,connectivity='ONLINE',offline_since=NULL
                        WHERE tenant_id=? AND id=?""",
                        address(address),
                        c.version(),
                        c.queued(),
                        instant(c.oldestQueuedAt()),
                        instant(c.cloudOfflineSince()),
                        me.tenant(),
                        me.id());
        servers.heard(me.actor(), before);
        return describe(me);
    }

    /** The offline pack of a register of the shop, with the shop server's active receipt block of it. */
    @Transactional(readOnly = true)
    public Map<String, Object> pack(Actor server, String registerId) {
        var me = me(server);
        var register = register(me, registerId, false);
        var out = offline.shopPack(me.tenant(), register);
        out.put("block", offline.shopBlock(me.tenant(), me.id(), register));
        out.put("block_size", BLOCK_SIZE);
        return out;
    }

    /** Reserves {@value #BLOCK_SIZE} offline receipt numbers of a register of the shop for the shop server. */
    @Transactional
    public Map<String, Object> block(Actor server, ShopServerCommands.Block c) {
        var me = me(server);
        var register = register(me, c.registerId(), true);
        if (!Boolean.TRUE.equals(register.get("active")))
            throw refused(
                    HttpStatus.CONFLICT, "REGISTER_INACTIVE", "Register " + register.get("code") + " is inactive");
        return offline.reserveForShop(me.actor(), me.id(), me.createdBy(), register, BLOCK_SIZE);
    }

    /**
     * Forwards one offline sale into the V123 import as the cashier who took it, with the till's own idempotency key: a
     * repeat (the shop server lost the answer, or the till sent it too) returns the first result. The cashier must be
     * an active user who sells; the import checks the shift is theirs.
     */
    @Transactional
    public Map<String, Object> forward(Actor server, ShopServerCommands.Forward c) {
        var me = me(server);
        register(me, c.sale().registerId(), false);
        var users = s.list(
                "SELECT id,email,name,role,active,default_company_id FROM users WHERE tenant_id=? AND id=?",
                me.tenant(),
                c.cashierId());
        if (users.isEmpty()
                || !Boolean.TRUE.equals(users.getFirst().get("active"))
                || !SELLERS.contains(str(users.getFirst(), "role")))
            throw refused(
                    HttpStatus.CONFLICT,
                    "CASHIER_INVALID",
                    "The cashier of offline sale " + c.sale().number() + " is not an active seller of this workspace");
        var u = users.getFirst();
        var cashier = new Actor(
                str(u, "id"),
                me.tenant(),
                str(u, "email"),
                str(u, "name"),
                str(u, "role"),
                u.get("default_company_id") == null ? null : str(u, "default_company_id"));
        String run = run(me, c.run(), null);
        var result = offline.receive(cashier, c.sale(), c.key(), me.id());
        s.db().update("""
                        INSERT INTO shop_server_forwards(id,tenant_id,shop_server_id,sync_id,offline_sale_id)
                        VALUES(?,?,?,?,?) ON CONFLICT (tenant_id,offline_sale_id) DO NOTHING""", id(), me.tenant(), me.id(), run, result.get("id"));
        return result;
    }

    /**
     * Closes a forwarding run: counts what its sales became (posted, flagged, held for a manager) and records {@code
     * SHOP_SERVER_SYNCED} ("37 offline sales synced, 2 need review"). A repeat returns the same counts.
     */
    @Transactional
    public Map<String, Object> finish(Actor server, ShopServerCommands.Finish c) {
        var me = me(server);
        String run = run(me, c.run(), c.offlineSince());
        var sync = s.one("SELECT * FROM shop_server_syncs WHERE tenant_id=? AND id=? FOR UPDATE", me.tenant(), run);
        if (!"FINISHED".equals(sync.get("status"))) {
            var counts = s.one("""
                    SELECT COUNT(*) FILTER (WHERE o.status='POSTED' AND o.review_status<>'OPEN') AS posted,
                           COUNT(*) FILTER (WHERE o.status='POSTED' AND o.review_status='OPEN') AS flagged,
                           COUNT(*) FILTER (WHERE o.status='HELD') AS held
                    FROM shop_server_forwards f JOIN pos_offline_sales o ON o.tenant_id=f.tenant_id AND o.id=f.offline_sale_id
                    WHERE f.tenant_id=? AND f.sync_id=?""", me.tenant(), run);
            int posted = ((Number) counts.get("posted")).intValue();
            int flagged = ((Number) counts.get("flagged")).intValue();
            int held = ((Number) counts.get("held")).intValue();
            int synced = posted + flagged + held;
            s.db().update(
                            """
                            UPDATE shop_server_syncs SET status='FINISHED',finished_at=now(),sent=?,posted=?,flagged=?,held=?,
                                   refused=?,offline_since=COALESCE(offline_since,?)
                            WHERE tenant_id=? AND id=?""",
                            Math.max(c.sent(), synced),
                            posted,
                            flagged,
                            held,
                            c.refused(),
                            instant(c.offlineSince()),
                            me.tenant(),
                            run);
            s.db().update(
                            "UPDATE shop_servers SET last_sync_at=now() WHERE tenant_id=? AND id=?",
                            me.tenant(),
                            me.id());
            if (synced > 0 || c.refused() > 0)
                s.audit(
                        me.actor(),
                        "SHOP_SERVER_SYNCED",
                        me.name(),
                        summary(synced, flagged + held, c.refused(), Math.max(0, c.sent() - synced - c.refused())),
                        "SHOP_SERVER",
                        me.id());
            sync = s.one("SELECT * FROM shop_server_syncs WHERE tenant_id=? AND id=?", me.tenant(), run);
        }
        int synced = ((Number) sync.get("posted")).intValue()
                + ((Number) sync.get("flagged")).intValue()
                + ((Number) sync.get("held")).intValue();
        var out = new LinkedHashMap<String, Object>(sync);
        int refused = ((Number) sync.get("refused")).intValue();
        out.put(
                "message",
                summary(
                        synced,
                        ((Number) sync.get("flagged")).intValue() + ((Number) sync.get("held")).intValue(),
                        refused,
                        Math.max(0, ((Number) sync.get("sent")).intValue() - synced - refused)));
        return out;
    }

    /**
     * "37 offline sales synced, 2 need review" (", 1 refused"); sales the cloud already had (a repeat after a lost
     * answer) are "already synced".
     */
    static String summary(int synced, int review, int refused, int already) {
        String text = synced == 0 && already > 0
                ? already + " offline " + (already == 1 ? "sale" : "sales") + " already synced"
                : synced + " offline " + (synced == 1 ? "sale" : "sales") + " synced"
                        + (already > 0 ? ", " + already + " already synced" : "");
        if (review > 0) text += ", " + review + (review == 1 ? " needs" : " need") + " review";
        if (refused > 0) text += ", " + refused + " refused";
        return text;
    }

    /** The id of the shop server's run {@code key}, recorded on first use. */
    private String run(Identity me, String key, String offlineSince) {
        s.db().update("""
                        INSERT INTO shop_server_syncs(id,tenant_id,shop_server_id,run_key,offline_since) VALUES(?,?,?,?,?)
                        ON CONFLICT (tenant_id,shop_server_id,run_key) DO NOTHING""", id(), me.tenant(), me.id(), key, instant(offlineSince));
        return str(
                s.one(
                        "SELECT id FROM shop_server_syncs WHERE tenant_id=? AND shop_server_id=? AND run_key=?",
                        me.tenant(),
                        me.id(),
                        key),
                "id");
    }

    private static OffsetDateTime instant(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return OffsetDateTime.parse(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    static ErrorResponseException refused(HttpStatus status, String code, String detail) {
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return new ErrorResponseException(status, problem, null);
    }
}
