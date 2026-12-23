package lk.dexlanka.erp.platform;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V42: the platform audit log ({@code platform_audit_events}): every platform operator action, separate from the
 * workspaces' audit trails ({@code audit_events}, {@link Store#audit}). Append-only (database trigger); written in the
 * command's transaction so it commits or rolls back with the change it describes.
 *
 * <p>V114 (MB-0i): a row also records the change's {@code changes = {before, after}} (only the fields that differ, as
 * {@link Store#changes}; never a secret), the client address and the request's correlation id. The database chains the
 * rows on insert ({@code chain_no}, {@code prev_hash}, {@code row_hash} = SHA-256 of the canonical row, trigger
 * {@code platform_audit_events_chain}); {@link #verify()} recomputes the chain here with the JDK's {@link MessageDigest}
 * and reports the first broken link, so a row changed or removed behind the API (the append-only triggers bypassed by
 * a superuser) is found.
 */
@Component
public class PlatformAudit {
    /** The operator name recorded for system entries (the environment bootstrap of the first operator). */
    public static final String SYSTEM = "System";

    /** The previous hash of the first row. */
    static final String GENESIS = "0".repeat(64);

    private static final String VERSION = "dexlanka-platform-audit-v1";
    private static final DateTimeFormatter UTC_MICROS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'");
    private static final int PAGE = 1000;

    private final Store s;

    PlatformAudit(Store s) {
        this.s = s;
    }

    /**
     * Records {@code action} by {@code operator} (null for a system entry), optionally about one workspace. {@code
     * action} is an upper-case code such as {@code WORKSPACE_SUSPENDED}.
     */
    public void log(Operator operator, String action, String workspaceId, String reference, String detail) {
        insert(operator, action, workspaceId, reference, detail, null);
    }

    /**
     * V114: {@link #log(Operator, String, String, String, String)} with the change's before and after values ({@code
     * before} null for something created, {@code after} null for something removed). Never pass secrets.
     */
    public void log(
            Operator operator,
            String action,
            String workspaceId,
            String reference,
            String detail,
            Map<String, ?> before,
            Map<String, ?> after) {
        insert(operator, action, workspaceId, reference, detail, Store.changes(before, after));
    }

    /**
     * A read-only {@code REPEATABLE READ} transaction for a consistent multi-query read whose platform audit entry is
     * then written outside it (L1).
     */
    public static TransactionTemplate snapshot(PlatformTransactionManager transactions) {
        var t = new TransactionTemplate(transactions);
        t.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        t.setReadOnly(true);
        return t;
    }

    private void insert(
            Operator operator,
            String action,
            String workspaceId,
            String reference,
            String detail,
            Map<String, Object> changes) {
        // Security review 22 December 2026 (L1): the chain trigger reads the newest row after taking its advisory lock;
        // in a REPEATABLE READ or SERIALIZABLE transaction its snapshot predates the lock, so a row committed meanwhile
        // is
        // invisible and the insert fails on chain_no. Refuse at once rather than fail under load.
        Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (isolation != null && isolation >= TransactionDefinition.ISOLATION_REPEATABLE_READ)
            throw new IllegalStateException(
                    "The platform audit is written under READ COMMITTED; read in a snapshot first, then log");
        var req = RequestCorrelation.current();
        String ip = req == null ? null : RequestCorrelation.clientAddress(req);
        if (ip != null && ip.length() > 64) ip = ip.substring(0, 64);
        String requestId = RequestCorrelation.currentRequestId();
        if (requestId != null && requestId.length() > 128) requestId = requestId.substring(0, 128);
        s.db().update(
                        "INSERT INTO platform_audit_events(id,operator_id,operator_name,action,workspace_id,reference,detail,changes,ip,request_id) VALUES(?,?,?,?,?,?,?,?::jsonb,?,?)",
                        Store.id(),
                        operator == null ? null : operator.id(),
                        operator == null ? SYSTEM : operator.name(),
                        action,
                        workspaceId,
                        reference == null ? "" : reference,
                        detail == null ? "" : detail,
                        changes == null ? null : s.encode(changes),
                        ip,
                        requestId);
    }

    /** The result of {@link #verify()}: whether the chain is intact, how many rows, its head and the first break. */
    public record Verification(boolean intact, long rows, Long headNo, String headHash, Broken firstBroken) {
        public Map<String, Object> toMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("intact", intact);
            m.put("rows", rows);
            m.put("head", headNo == null ? null : Map.of("chainNo", headNo, "hash", headHash));
            m.put("firstBroken", firstBroken == null ? null : firstBroken.toMap());
            return m;
        }
    }

    /** The first row that does not fit the chain: {@code HASH_MISMATCH}, {@code LINK_MISMATCH} or {@code GAP}. */
    public record Broken(long chainNo, String id, String reason) {
        Map<String, Object> toMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("chainNo", chainNo);
            m.put("id", id);
            m.put("reason", reason);
            return m;
        }
    }

    /**
     * Walks the whole chain in {@code chain_no} order and recomputes each row's hash in Java. A changed row is {@code
     * HASH_MISMATCH}; a row whose {@code prev_hash} is not the previous row's hash (a row removed or inserted before it,
     * or the previous row's hash rewritten) is {@code LINK_MISMATCH}; a missing number is {@code GAP}. Reads in pages
     * of {@value #PAGE}; runs outside any transaction of its own (a row appended meanwhile is either seen or not).
     */
    public Verification verify() {
        long rows = 0;
        long expectedNo = 1;
        String previous = GENESIS;
        Long headNo = null;
        String headHash = null;
        Broken broken = null;
        long after = 0;
        while (true) {
            var page = s.list("""
                    SELECT chain_no,id,operator_id,operator_name,action,workspace_id,reference,detail,changes::text AS changes,
                           ip,request_id,created_at,prev_hash,row_hash
                    FROM platform_audit_events WHERE chain_no>? ORDER BY chain_no LIMIT ?""", after, PAGE);
            if (page.isEmpty()) break;
            for (var r : page) {
                long no = ((Number) r.get("chain_no")).longValue();
                String id = Store.str(r, "id");
                String prev = Store.str(r, "prev_hash");
                String stored = Store.str(r, "row_hash");
                rows++;
                if (broken == null) {
                    if (no != expectedNo) broken = new Broken(no, id, "GAP");
                    else if (!previous.equals(prev)) broken = new Broken(no, id, "LINK_MISMATCH");
                    else if (!hash(r).equals(stored)) broken = new Broken(no, id, "HASH_MISMATCH");
                }
                expectedNo = no + 1;
                previous = stored;
                headNo = no;
                headHash = stored;
                after = no;
            }
            if (page.size() < PAGE) break;
        }
        return new Verification(broken == null, rows, headNo, headHash, broken);
    }

    /**
     * L3: whether row {@code chainNo} still has {@code hash} ({@code matches}; {@code found} false when there is no such
     * row). The anchor is a head copied off the server earlier (OPERATIONS.md, "Operator console hardening").
     */
    public Map<String, Object> anchor(long chainNo, String hash) {
        var rows = s.list("SELECT row_hash FROM platform_audit_events WHERE chain_no=?", chainNo);
        var m = new LinkedHashMap<String, Object>();
        m.put("chainNo", chainNo);
        m.put("found", !rows.isEmpty());
        m.put(
                "matches",
                !rows.isEmpty()
                        && hash != null
                        && Store.str(rows.getFirst(), "row_hash").equalsIgnoreCase(hash.strip()));
        return m;
    }

    /** SHA-256 (lower-case hex) of a stored row's canonical text, with its own {@code prev_hash}. */
    static String hash(Map<String, Object> r) {
        return sha256(canonical(r));
    }

    /**
     * The canonical text of a row, identical to the database function {@code platform_audit_hash} (V114): the version
     * tag, then each field as {@code -} (null) or its length in characters, {@code :} and the text, joined by {@code |}.
     * {@code changes} is PostgreSQL's own text of the jsonb value; {@code created_at} is UTC with microseconds.
     */
    static String canonical(Map<String, Object> r) {
        Object created = r.get("created_at");
        String at = created == null ? null : UTC_MICROS.format(utc(created));
        var b = new StringBuilder(VERSION);
        for (Object v : new Object[] {
            String.valueOf(((Number) r.get("chain_no")).longValue()),
            r.get("id"),
            r.get("operator_id"),
            r.get("operator_name"),
            r.get("action"),
            r.get("workspace_id"),
            r.get("reference"),
            r.get("detail"),
            r.get("changes") == null ? null : r.get("changes").toString(),
            r.get("ip"),
            r.get("request_id"),
            at,
            r.get("prev_hash")
        }) {
            b.append('|');
            if (v == null) b.append('-');
            else {
                String text = v.toString();
                b.append(text.codePointCount(0, text.length())).append(':').append(text);
            }
        }
        return b.toString();
    }

    private static OffsetDateTime utc(Object value) {
        if (value instanceof OffsetDateTime t) return t.withOffsetSameInstant(ZoneOffset.UTC);
        if (value instanceof java.sql.Timestamp t) return t.toInstant().atOffset(ZoneOffset.UTC);
        if (value instanceof java.time.Instant t) return t.atOffset(ZoneOffset.UTC);
        throw new IllegalStateException("Unexpected created_at value " + value.getClass());
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
