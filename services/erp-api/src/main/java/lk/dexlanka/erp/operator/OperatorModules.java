package lk.dexlanka.erp.operator;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.ModuleCatalog;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.PlatformAudit;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WorkspaceId;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;

/**
 * V113 (MB-0h): each workspace's modules. A workspace follows its plan (source {@code PLAN}) until the operator chooses
 * its own set ({@code CUSTOM}, the {@code workspace_modules} row read by {@code workspace_plan}); plans are reusable
 * templates and keep the seat limit and trial. Every change is checked against the catalog's requirements, guarded by
 * the set's revision, audited in the platform audit and the workspace's own audit trail, and never deletes data:
 * a module that is off is only hidden and refused.
 */
@Service
class OperatorModules {
    private static final String STATE = """
            SELECT t.id,t.name,t.status,p.plan_code,p.plan_name,sp.modules AS plan_modules,
                   m.tenant_id IS NOT NULL AS has_row,m.modules AS custom_modules,COALESCE(m.revision,0) AS revision,
                   m.template_plan_id,tp.code AS template_code,m.updated_at,o.name AS updated_by
            FROM tenants t
            CROSS JOIN LATERAL workspace_plan(t.id,platform_business_date()) p
            JOIN subscription_plans sp ON sp.id=p.plan_id
            LEFT JOIN workspace_modules m ON m.tenant_id=t.id
            LEFT JOIN subscription_plans tp ON tp.id=m.template_plan_id
            LEFT JOIN platform_operators o ON o.id=m.updated_by
            WHERE t.id=?
            """;

    private final Store s;
    private final ModuleCatalog catalog;
    private final PlatformAudit audit;
    private final TransactionTemplate snapshot;

    OperatorModules(Store s, ModuleCatalog catalog, PlatformAudit audit, PlatformTransactionManager transactions) {
        this.s = s;
        this.catalog = catalog;
        this.audit = audit;
        this.snapshot = PlatformAudit.snapshot(transactions);
    }

    /** The catalog: every module with its label, requirements and the modules that require it. */
    Map<String, Object> catalog() {
        var rows = new ArrayList<Map<String, Object>>();
        for (var m : catalog.modules()) {
            var row = new LinkedHashMap<String, Object>();
            row.put("code", m.code());
            row.put("label", m.label());
            row.put("description", m.description());
            row.put("group", m.group());
            row.put("core", m.core());
            row.put("requires", m.requires());
            row.put("requiredBy", m.core() ? List.of() : catalog.requiredBy(m.code()));
            row.put("pages", m.pages());
            rows.add(row);
        }
        return Map.of("modules", rows);
    }

    /** The module state, read in one snapshot; the audit entry is written after it (L1, see {@link PlatformAudit}). */
    public Map<String, Object> read(Operator op, @WorkspaceId String id) {
        var state = snapshot.execute(status -> state(id));
        audit.log(op, "WORKSPACE_MODULES_VIEWED", id, str(state, "workspaceName"), "Viewed the workspace's modules");
        return state;
    }

    @Transactional
    public Map<String, Object> set(
            Operator op, @WorkspaceId String id, OperatorModuleCommands.SetModules c, String key) {
        return s.once(op, key, "set-workspace-modules:" + id, c, () -> {
            WorkspaceSubscriptions.lock(s, id);
            var wanted = validated(catalog, c.modules());
            return change(op, id, wanted, null, false, c.expectedRevision(), c.reason(), "Modules chosen");
        });
    }

    @Transactional
    public Map<String, Object> applyTemplate(
            Operator op, @WorkspaceId String id, OperatorModuleCommands.ApplyTemplate c, String key) {
        return s.once(op, key, "apply-workspace-module-template:" + id, c, () -> {
            WorkspaceSubscriptions.lock(s, id);
            var plan = ProvisioningService.activePlan(s, c.planCode());
            var wanted = catalog.ordered(Entitlements.strings(plan.get("modules")));
            requireConsistent(catalog, wanted);
            return change(
                    op,
                    id,
                    wanted,
                    str(plan, "id"),
                    true,
                    c.expectedRevision(),
                    c.reason(),
                    "Template " + plan.get("code") + " (" + plan.get("name") + ") applied");
        });
    }

    @Transactional
    public Map<String, Object> usePlan(
            Operator op, @WorkspaceId String id, OperatorModuleCommands.UsePlan c, String key) {
        return s.once(op, key, "use-plan-workspace-modules:" + id, c, () -> {
            WorkspaceSubscriptions.lock(s, id);
            return change(op, id, null, null, false, c.expectedRevision(), c.reason(), "Modules follow the plan again");
        });
    }

    /**
     * Applies a new set ({@code wanted} null = follow the plan). A request that changes nothing answers {@code changed:
     * false} without a revision or audit entry; anything else needs the current revision.
     */
    private Map<String, Object> change(
            Operator op,
            String id,
            List<String> wanted,
            String templatePlanId,
            boolean template,
            int expectedRevision,
            String reason,
            String what) {
        var before = state(id);
        boolean custom = "CUSTOM".equals(before.get("source"));
        @SuppressWarnings("unchecked")
        var current = (List<String>) before.get("modules");
        boolean same = wanted == null
                ? !custom
                : custom
                        && current.equals(wanted)
                        && (!template || Objects.equals(templatePlanId, before.get("templatePlanId")));
        if (same) return result(before, false);
        int revision = ((Number) before.get("revision")).intValue();
        if (expectedRevision != revision) {
            var problem = ProblemDetail.forStatusAndDetail(
                    HttpStatus.CONFLICT,
                    "These modules were changed by someone else (now revision " + revision
                            + "). Reload them and try again.");
            problem.setProperty("code", "STALE_REVISION");
            problem.setProperty("currentRevision", revision);
            throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
        }
        String text = reason.strip();
        require(text.length() >= 5, "Enter a reason of at least five characters");
        s.db().update("""
                INSERT INTO workspace_modules(tenant_id,modules,revision,template_plan_id,reason,updated_by,updated_at)
                VALUES(?,string_to_array(?,','),1,?,?,?,now())
                ON CONFLICT (tenant_id) DO UPDATE SET modules=EXCLUDED.modules,revision=workspace_modules.revision+1,
                  template_plan_id=EXCLUDED.template_plan_id,reason=EXCLUDED.reason,updated_by=EXCLUDED.updated_by,
                  updated_at=now()
                """, id, wanted == null ? null : String.join(",", wanted), templatePlanId, text, op.id());
        var after = state(id);
        String detail = what + ". Before: " + describe(before) + ". After: " + describe(after) + ". Reason: " + text;
        String name = str(after, "workspaceName");
        audit.log(op, "WORKSPACE_MODULES_CHANGED", id, name, detail, auditValues(before), auditValues(after));
        var tenantActor = ProvisioningService.tenantActor(op, id);
        s.audit(
                tenantActor,
                "WORKSPACE_MODULES_CHANGED",
                name,
                detail,
                "WORKSPACE",
                id,
                Store.values("modules", labels(before), "source", before.get("source")),
                Store.values("modules", labels(after), "source", after.get("source")));
        return result(after, true);
    }

    /** The module state of the contract (404 for an unknown workspace). */
    private Map<String, Object> state(String id) {
        var row = s.one(STATE, id);
        var planModules = catalog.ordered(Entitlements.strings(row.get("plan_modules")));
        boolean custom = row.get("custom_modules") != null;
        var modules = custom ? catalog.ordered(Entitlements.strings(row.get("custom_modules"))) : planModules;
        var result = new LinkedHashMap<String, Object>();
        result.put("workspaceId", str(row, "id"));
        result.put("workspaceName", str(row, "name"));
        result.put("status", str(row, "status"));
        result.put("revision", ((Number) row.get("revision")).intValue());
        result.put("source", custom ? "CUSTOM" : "PLAN");
        result.put("templateCode", custom ? row.get("template_code") : null);
        result.put("templatePlanId", custom ? row.get("template_plan_id") : null);
        result.put("plan", Map.of("code", str(row, "plan_code"), "name", str(row, "plan_name")));
        result.put("planModules", planModules);
        result.put("modules", modules);
        result.put(
                "updatedAt",
                row.get("updated_at") == null ? null : row.get("updated_at").toString());
        result.put("updatedBy", row.get("updated_by"));
        var entries = new ArrayList<Map<String, Object>>();
        for (var m : catalog.modules()) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("code", m.code());
            entry.put("label", m.label());
            entry.put("description", m.description());
            entry.put("group", m.group());
            entry.put("core", m.core());
            entry.put("requires", m.requires());
            entry.put("requiredBy", m.core() ? List.of() : catalog.requiredBy(m.code()));
            entry.put("enabled", m.core() || modules.contains(m.code()));
            entries.add(entry);
        }
        result.put("catalog", entries);
        return result;
    }

    /** V114: the platform audit's before and after of a module change (codes; the reason is in the detail). */
    private static Map<String, Object> auditValues(Map<String, Object> state) {
        return Store.values(
                "modules", state.get("modules"),
                "source", state.get("source"),
                "templateCode", state.get("templateCode"),
                "revision", state.get("revision"));
    }

    private static Map<String, Object> result(Map<String, Object> state, boolean changed) {
        var result = new LinkedHashMap<>(state);
        result.remove("templatePlanId");
        result.put("changed", changed);
        return result;
    }

    @SuppressWarnings("unchecked")
    private String labels(Map<String, Object> state) {
        var modules = (List<String>) state.get("modules");
        return modules.isEmpty()
                ? "Base only"
                : String.join(", ", modules.stream().map(catalog::label).toList());
    }

    @SuppressWarnings("unchecked")
    private static String describe(Map<String, Object> state) {
        var modules = (List<String>) state.get("modules");
        String source = "CUSTOM".equals(state.get("source"))
                ? state.get("templateCode") == null ? "custom" : "custom, template " + state.get("templateCode")
                : "plan " + ((Map<String, Object>) state.get("plan")).get("code");
        return modules + " (" + source + ")";
    }

    /**
     * The modules chosen when the workspace is provisioned (V113): {@code null} or the plan's own set follow the plan;
     * any other set becomes the workspace's own (revision 1). Returns the effective modules for the audit detail.
     */
    List<String> provisioned(Operator op, @WorkspaceId String tenant, List<String> chosen, Map<String, Object> plan) {
        var planModules = catalog.ordered(Entitlements.strings(plan.get("modules")));
        if (chosen == null) return planModules;
        var wanted = validated(catalog, chosen);
        if (wanted.equals(planModules)) return planModules;
        s.db().update("""
                INSERT INTO workspace_modules(tenant_id,modules,revision,reason,updated_by,updated_at)
                VALUES(?,string_to_array(?,','),1,'Chosen when the workspace was provisioned',?,now())
                """, tenant, String.join(",", wanted), op.id());
        return wanted;
    }

    /** Optional, distinct, known codes whose requirements are all included; returned in catalog order. */
    static List<String> validated(ModuleCatalog catalog, List<String> codes) {
        require(
                !codes.contains(ModuleCatalog.CORE),
                "The base (CORE) is always included; choose optional modules only");
        var optional = catalog.optionalCodes();
        require(codes.stream().allMatch(optional::contains), "Choose modules from the list of optional modules");
        require(codes.stream().distinct().count() == codes.size(), "Choose each module only once");
        var ordered = catalog.ordered(codes);
        requireConsistent(catalog, ordered);
        return ordered;
    }

    /** 409 {@code MODULE_DEPENDENCY} naming every module whose requirement the set leaves out. */
    static void requireConsistent(ModuleCatalog catalog, List<String> codes) {
        var missing = catalog.missingRequirements(codes);
        if (missing.isEmpty()) return;
        var sentences = new ArrayList<String>();
        var details = new ArrayList<Map<String, String>>();
        for (var m : missing) {
            String module = catalog.label(m.module());
            String needed = catalog.label(m.requires());
            sentences.add(module + " needs " + needed + ". Turn on " + needed + " too, or turn off " + module + ".");
            details.add(Map.of("module", m.module(), "requires", m.requires()));
        }
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, String.join(" ", sentences));
        problem.setProperty("code", "MODULE_DEPENDENCY");
        problem.setProperty("missing", details);
        throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }
}
