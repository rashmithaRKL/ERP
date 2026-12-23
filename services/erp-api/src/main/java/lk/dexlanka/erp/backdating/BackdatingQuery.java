package lk.dexlanka.erp.backdating;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.security.access.AccessDeniedException;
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
            FROM visible b
            LEFT JOIN users ru ON ru.tenant_id=b.tenant_id AND ru.id=b.requested_by
            LEFT JOIN users au ON au.tenant_id=b.tenant_id AND au.id=b.approved_by
            LEFT JOIN users xu ON xu.tenant_id=b.tenant_id AND xu.id=b.rejected_by
            LEFT JOIN users uu ON uu.tenant_id=b.tenant_id AND uu.id=b.used_by
            """;

    private final Store s;
    private final BackdatingControl control;

    private final WarehouseScope warehouses;
    private final Entitlements entitlements;

    BackdatingQuery(Store s, BackdatingControl control, WarehouseScope warehouses, Entitlements entitlements) {
        this.s = s;
        this.control = control;
        this.warehouses = warehouses;
        this.entitlements = entitlements;
    }

    /** Apply the same tenant, role, module and register scope to lists, cursors, counts and decisions. */
    private static final String VISIBLE = """
            WITH visible AS NOT MATERIALIZED (
                SELECT b.* FROM backdating_approvals b
                WHERE b.tenant_id=? AND (? OR b.requested_by=?)
                  AND ((? AND b.document_type<>'POS_SESSION_CLOSE')
                    OR (? AND b.document_type='POS_SESSION_CLOSE' AND (b.subject_id IS NULL OR EXISTS (
                        SELECT 1 FROM pos_sessions x
                        JOIN pos_registers r ON r.tenant_id=x.tenant_id AND r.id=x.register_id
                        WHERE x.tenant_id=b.tenant_id AND x.id=b.subject_id
                          AND COALESCE(r.warehouse_id=ANY(?::text[]),true)))))
            )
            """;

    record Scope(Store s, Actor actor, WarehouseScope.Snapshot warehouses, Set<String> modules) {
        private Object[] arguments(Object... values) {
            var args = new ArrayList<Object>();
            boolean finance = BackdatingControl.approverRole(actor);
            args.add(actor.tenant());
            args.add(finance);
            args.add(actor.id());
            args.add(finance && modules.contains("FINANCE"));
            args.add(modules.contains("POS"));
            args.add(warehouses.warehouseIds());
            java.util.Collections.addAll(args, values);
            return args.toArray();
        }

        Map<String, Object> one(String sql, Object... values) {
            return s.one(VISIBLE + sql, arguments(values));
        }

        List<Map<String, Object>> list(String sql, Object... values) {
            return s.list(VISIBLE + sql, arguments(values));
        }

        void requireModule(BackdatingDocument type) {
            if (!modules.contains(type == BackdatingDocument.POS_SESSION_CLOSE ? "POS" : "FINANCE"))
                throw new AccessDeniedException("This document is not included in your plan");
        }
    }

    Scope scope(Actor a, boolean forWrite) {
        if (forWrite) s.lock(a);
        var snapshot = forWrite ? warehouses.lockedSnapshot(a) : warehouses.snapshot(a);
        return new Scope(s, a, snapshot, entitlements.of(a.tenant()).modules());
    }

    /** The window as the web shows it. */
    public Map<String, Object> settings(Actor a) {
        a.allow(BackdatingControl.REQUESTERS);
        var w = control.window(a.tenant());
        var rows = s.list("""
                SELECT b.updated_at,u.name AS updated_by_name FROM backdating_settings b
                LEFT JOIN users u ON u.tenant_id=b.tenant_id AND u.id=b.updated_by WHERE b.tenant_id=?""", a.tenant());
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
        out.put(
                "documentTypes",
                BackdatingDocument.catalogue(a, entitlements.of(a.tenant()).modules()));
        return out;
    }

    /** A keyset page of requests, newest first; SALES (and {@code mine}) see only their own. */
    public Map<String, Object> requests(Actor a, String status, boolean mine, int limit, String before) {
        a.allow(BackdatingControl.REQUESTERS);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String state = status == null || status.isBlank() ? null : status.strip();
        require(state == null || STATUSES.contains(state), "Unknown backdating request status");
        boolean own = mine || !BackdatingControl.approverRole(a);
        var rows =
                scope(a, false).list(COLUMNS + """
                WHERE (?::text IS NULL OR b.status=?) AND (NOT ? OR b.requested_by=?)
                  AND (?::text IS NULL OR (b.requested_at,b.id) <
                       (SELECT c.requested_at,c.id FROM visible c WHERE c.id=? AND (NOT ? OR c.requested_by=?)))
                ORDER BY b.requested_at DESC,b.id DESC
                LIMIT ?""", state, state, own, a.id(), before, before, own, a.id(), limit + 1);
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
        return decorate(a, scope(a, false).one(COLUMNS + " WHERE b.id=?", id));
    }

    /** The open requests an approver may decide (not their own), oldest first: for the attention center. */
    List<Map<String, Object>> awaiting(Scope scope, int limit) {
        var a = scope.actor();
        if (!BackdatingControl.approverRole(a)) return List.of();
        return scope.list("""
                SELECT b.id,b.document_type,b.subject_label,b.posting_date::text AS posting_date,u.name AS requested_by_name,
                       b.requested_at
                FROM visible b LEFT JOIN users u ON u.tenant_id=b.tenant_id AND u.id=b.requested_by
                WHERE b.status='REQUESTED' AND b.requested_by<>?
                ORDER BY b.requested_at,b.id LIMIT ?""", a.id(), limit);
    }

    String name(Actor a, String user) {
        var rows = s.list("SELECT name FROM users WHERE tenant_id=? AND id=?", a.tenant(), user);
        return rows.isEmpty() ? "an unknown user" : str(rows.getFirst(), "name");
    }

    private static Map<String, Object> decorate(Actor a, Map<String, Object> row) {
        var r = new LinkedHashMap<String, Object>(row);
        String status = str(r, "status");
        boolean mine = a.id().equals(r.get("requested_by"));
        r.put(
                "document_label",
                BackdatingDocument.valueOf(str(r, "document_type")).label());
        r.put("can_approve", "REQUESTED".equals(status) && !mine && BackdatingControl.approverRole(a));
        r.put("can_cancel", mine && ("REQUESTED".equals(status) || "APPROVED".equals(status)));
        return r;
    }
}
