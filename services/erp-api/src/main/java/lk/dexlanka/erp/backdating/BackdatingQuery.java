package lk.dexlanka.erp.backdating;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * MB-27h reads: the workspace's window and the backdating requests. FINANCE and ADMIN read every request of the
 * workspace; SALES only their own.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class BackdatingQuery {
    static final Set<String> STATUSES = Set.of("REQUESTED", "APPROVED", "REJECTED", "USED", "CANCELLED");
    private static final String COLUMNS = """
            SELECT b.id,b.document_type,b.subject_id,b.subject_label,b.posting_date::text AS posting_date,
                   b.window_start::text AS window_start,b.window_days,b.reason,b.source,b.status,b.requested_by,
                   ru.name AS requested_by_name,b.requested_at,au.name AS approved_by_name,b.approved_at,
                   xu.name AS rejected_by_name,b.rejected_at,b.rejected_reason,b.used_reference,b.used_at,
                   uu.name AS used_by_name,b.cancelled_at
            FROM backdating_approvals b
            LEFT JOIN users ru ON ru.tenant_id=b.tenant_id AND ru.id=b.requested_by
            LEFT JOIN users au ON au.tenant_id=b.tenant_id AND au.id=b.approved_by
            LEFT JOIN users xu ON xu.tenant_id=b.tenant_id AND xu.id=b.rejected_by
            LEFT JOIN users uu ON uu.tenant_id=b.tenant_id AND uu.id=b.used_by
            """;

    private final Store s;
    private final BackdatingControl control;

    BackdatingQuery(Store s, BackdatingControl control) {
        this.s = s;
        this.control = control;
    }

    /** The window as the web shows it. */
    public Map<String, Object> settings(Actor a) {
        a.allow(BackdatingControl.REQUESTERS);
        var w = control.window(a.tenant());
        var rows = s.list(
                """
                SELECT b.updated_at,u.name AS updated_by_name FROM backdating_settings b
                LEFT JOIN users u ON u.tenant_id=b.tenant_id AND u.id=b.updated_by WHERE b.tenant_id=?""",
                a.tenant());
        var out = new LinkedHashMap<String, Object>();
        out.put("enabled", w.enabled());
        out.put("windowDays", w.days());
        out.put("windowStart", w.start() == null ? null : w.start().toString());
        out.put("today", Store.today().toString());
        out.put("defaultWindowDays", BackdatingControl.DEFAULT_WINDOW_DAYS);
        out.put("maxWindowDays", BackdatingControl.MAX_WINDOW_DAYS);
        out.put("updatedAt", rows.isEmpty() ? null : rows.getFirst().get("updated_at"));
        out.put("updatedByName", rows.isEmpty() ? null : rows.getFirst().get("updated_by_name"));
        out.put("canManage", a.role().equals("ADMIN"));
        out.put("canApprove", BackdatingControl.approverRole(a));
        out.put("documentTypes", BackdatingDocument.catalogue());
        return out;
    }

    /** A keyset page of requests, newest first; SALES (and {@code mine}) see only their own. */
    public Map<String, Object> requests(Actor a, String status, boolean mine, int limit, String before) {
        a.allow(BackdatingControl.REQUESTERS);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String state = status == null || status.isBlank() ? null : status.strip();
        require(state == null || STATUSES.contains(state), "Unknown backdating request status");
        boolean own = mine || !BackdatingControl.approverRole(a);
        var rows = s.list(
                COLUMNS + """
                WHERE b.tenant_id=? AND (?::text IS NULL OR b.status=?) AND (NOT ? OR b.requested_by=?)
                  AND (?::text IS NULL OR (b.requested_at,b.id) <
                       (SELECT c.requested_at,c.id FROM backdating_approvals c WHERE c.tenant_id=b.tenant_id AND c.id=?))
                ORDER BY b.requested_at DESC,b.id DESC
                LIMIT ?""",
                a.tenant(),
                state,
                state,
                own,
                a.id(),
                before,
                before,
                limit + 1);
        boolean more = rows.size() > limit;
        var items = new ArrayList<Map<String, Object>>();
        for (var r : more ? rows.subList(0, limit) : rows) items.add(decorate(a, r));
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        return out;
    }

    /** One request for its command answer (the caller has just written it). */
    Map<String, Object> request(Actor a, String id) {
        return decorate(a, s.one(COLUMNS + " WHERE b.tenant_id=? AND b.id=?", a.tenant(), id));
    }

    /** The open requests an approver may decide (not their own), oldest first: for the attention center. */
    List<Map<String, Object>> awaiting(Actor a, int limit) {
        if (!BackdatingControl.approverRole(a)) return List.of();
        return s.list(
                """
                SELECT b.id,b.document_type,b.subject_label,b.posting_date::text AS posting_date,u.name AS requested_by_name,
                       b.requested_at
                FROM backdating_approvals b LEFT JOIN users u ON u.tenant_id=b.tenant_id AND u.id=b.requested_by
                WHERE b.tenant_id=? AND b.status='REQUESTED' AND b.requested_by<>?
                ORDER BY b.requested_at,b.id LIMIT ?""",
                a.tenant(),
                a.id(),
                limit);
    }

    String name(String user) {
        var rows = s.list("SELECT name FROM users WHERE id=?", user);
        return rows.isEmpty() ? "an unknown user" : str(rows.getFirst(), "name");
    }

    private static Map<String, Object> decorate(Actor a, Map<String, Object> row) {
        var r = new LinkedHashMap<String, Object>(row);
        String status = str(r, "status");
        boolean mine = a.id().equals(r.get("requested_by"));
        r.put("document_label", BackdatingDocument.valueOf(str(r, "document_type")).label());
        r.put("can_approve", "REQUESTED".equals(status) && !mine && BackdatingControl.approverRole(a));
        r.put("can_cancel", mine && ("REQUESTED".equals(status) || "APPROVED".equals(status)));
        return r;
    }
}
