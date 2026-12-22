package lk.dexlanka.erp.operator;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.ModuleCatalog;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.PlatformAudit;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class OperatorQuery {
    private static final String WORKSPACES = """
            SELECT t.id,t.name,t.currency,t.tax_regime AS "taxRegime",t.status,t.created_at AS "createdAt",
                   p.plan_code AS "planCode",p.plan_name AS "planName",p.seat_limit AS "seatLimit",
                   p.trial_ends_on AS "trialEndsOn",
                   (SELECT count(*) FROM users u WHERE u.tenant_id=t.id AND u.active) AS "seatsUsed",
                   p.modules,
                   CASE WHEN EXISTS (SELECT 1 FROM workspace_modules m WHERE m.tenant_id=t.id AND m.modules IS NOT NULL)
                        THEN 'CUSTOM' ELSE 'PLAN' END AS "modulesSource",
                   GREATEST((SELECT max(a.created_at) FROM audit_events a WHERE a.tenant_id=t.id),
                            (SELECT max(u.last_login_at) FROM users u WHERE u.tenant_id=t.id)) AS "lastActivityAt"
            FROM tenants t CROSS JOIN LATERAL workspace_plan(t.id,platform_business_date()) p
            """;

    record Page(List<Map<String, Object>> rows, String nextCursor) {}

    private final Store s;
    private final PlatformAudit audit;
    private final ModuleCatalog catalog;

    OperatorQuery(Store s, PlatformAudit audit, ModuleCatalog catalog) {
        this.s = s;
        this.audit = audit;
        this.catalog = catalog;
    }

    /** V113: the effective modules in catalog order (the base is implied). */
    private Map<String, Object> withModules(Map<String, Object> row) {
        var result = new LinkedHashMap<>(row);
        result.put("modules", catalog.ordered(Entitlements.strings(row.get("modules"))));
        return result;
    }

    @Transactional
    public Page workspaces(Operator op, int requestedLimit, String cursor) {
        int limit = limit(requestedLimit);
        var rows = cursor == null
                ? s.list(WORKSPACES + "ORDER BY t.created_at DESC,t.id DESC LIMIT ?", limit + 1)
                : s.list(WORKSPACES + """
                        WHERE (t.created_at,t.id) < (SELECT created_at,id FROM tenants WHERE id=?)
                        ORDER BY t.created_at DESC,t.id DESC LIMIT ?
                        """, cursor(cursor), limit + 1);
        audit.log(op, "WORKSPACES_VIEWED", null, "Workspaces", "Viewed a workspace list page");
        return page(rows.stream().map(this::withModules).toList(), limit);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> workspace(Operator op, String id) {
        var result = withModules(s.one(WORKSPACES + "WHERE t.id=?", id));
        var admins = s.list("""
                SELECT u.id,u.name,u.email,u.active,u.must_change_password AS "mustChangePassword",
                       (t.status='ACTIVE' AND u.active AND u.role='ADMIN' AND u.must_change_password
                         AND NOT t.first_admin_password_claimed) AS "canResendPassword"
                FROM tenants t JOIN users u ON (u.tenant_id,u.id)=(t.id,t.first_admin_id)
                WHERE t.id=?
                """, id);
        result.put("firstAdmin", admins.isEmpty() ? null : admins.getFirst());
        result.put("history", s.list("""
                SELECT w.id,p.code AS "planCode",p.name AS "planName",w.effective_from AS "effectiveFrom",
                       w.trial_ends_on AS "trialEndsOn",w.reason,w.created_at AS "createdAt",
                       COALESCE(o.name,'System') AS "operatorName",
                       COALESCE(w.id=active.subscription_id,false) AS current
                FROM workspace_subscriptions w JOIN subscription_plans p ON p.id=w.plan_id
                LEFT JOIN platform_operators o ON o.id=w.created_by
                CROSS JOIN LATERAL workspace_plan(w.tenant_id,platform_business_date()) active
                WHERE w.tenant_id=? ORDER BY w.effective_from DESC,w.seq DESC
                """, id));
        audit.log(op, "WORKSPACE_VIEWED", id, Store.str(result, "name"), "Viewed workspace subscription history");
        return result;
    }

    @Transactional
    public List<Map<String, Object>> plans(Operator op) {
        var rows = s.list("""
                SELECT code,name,modules,seat_limit AS "seatLimit",
                       trial_days AS "trialDays",active,system
                FROM subscription_plans ORDER BY system DESC,code
                """);
        var result = rows.stream()
                .map(row -> {
                    var plan = new LinkedHashMap<>(row);
                    plan.put("modules", Entitlements.strings(plan.get("modules")));
                    return (Map<String, Object>) plan;
                })
                .toList();
        audit.log(op, "PLANS_VIEWED", null, "Plans", "Viewed subscription plans");
        return result;
    }

    @Transactional
    public Page audit(Operator op, int requestedLimit, String cursor, String workspaceId) {
        int limit = limit(requestedLimit);
        String workspace = workspaceId == null || workspaceId.isBlank() ? null : workspaceId.strip();
        if (workspace != null && !workspace.matches("[a-zA-Z0-9_-]{1,120}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid workspace id");
        String select = """
                SELECT id,chain_no AS "chainNo",operator_name AS "operatorName",action,workspace_id AS "workspaceId",
                       reference,detail,changes::text AS changes,ip,request_id AS "requestId",created_at AS "createdAt"
                FROM platform_audit_events
                """;
        String order = " ORDER BY seq DESC LIMIT ?";
        // V114: optional workspace filter, applied before paging (the cursor is the last row id of the previous page).
        var where = new java.util.ArrayList<String>();
        var args = new java.util.ArrayList<Object>();
        if (workspace != null) {
            where.add("workspace_id=?");
            args.add(workspace);
        }
        if (cursor != null) {
            where.add("seq < (SELECT seq FROM platform_audit_events WHERE id=?)");
            args.add(cursor(cursor));
        }
        args.add(limit + 1);
        var rows = s.list(
                select + (where.isEmpty() ? "" : "WHERE " + String.join(" AND ", where)) + order, args.toArray());
        // V114: changes is {before, after} (or null), decoded like the workspace audit's.
        for (var row : rows) {
            Object changes = row.get("changes");
            row.put("changes", changes == null ? null : s.decode(changes.toString()));
        }
        audit.log(
                op,
                "PLATFORM_AUDIT_VIEWED",
                workspace,
                "Platform audit",
                workspace == null ? "Viewed a platform audit page" : "Viewed a platform audit page for one workspace");
        return page(rows, limit);
    }

    private static Page page(List<Map<String, Object>> rows, int limit) {
        if (rows.size() <= limit) return new Page(rows, null);
        var page = rows.subList(0, limit);
        return new Page(page, Store.str(page.getLast(), "id"));
    }

    private static int limit(int limit) {
        if (limit < 1 || limit > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a limit of 1–100");
        return limit;
    }

    private static String cursor(String cursor) {
        if (!cursor.matches("[a-zA-Z0-9_-]{1,120}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid operator console cursor");
        return cursor;
    }
}
