package lk.dexlanka.erp.operator;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.platform.AccountActivation;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.ModuleCatalog;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.PlatformAudit;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WorkspaceId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class WorkspaceSubscriptions {
    private final Store s;
    private final ModuleCatalog catalog;
    private final PlatformAudit audit;
    private final AccountActivation activations;

    WorkspaceSubscriptions(Store s, ModuleCatalog catalog, PlatformAudit audit, AccountActivation activations) {
        this.s = s;
        this.catalog = catalog;
        this.audit = audit;
        this.activations = activations;
    }

    @Transactional
    public Map<String, Object> status(
            Operator op, @WorkspaceId String id, OperatorCommands.StatusChange body, String key, String status) {
        String action = "SUSPENDED".equals(status) ? "WORKSPACE_SUSPENDED" : "WORKSPACE_REACTIVATED";
        return s.once(op, key, action + ":" + id, body, () -> {
            var workspace = lock(s, id);
            require(!status.equals(workspace.get("status")), "This workspace already has that status");
            require(body.reason().strip().length() >= 5, "Enter a reason of at least five characters");
            s.db().update("UPDATE tenants SET status=?,status_changed_at=now() WHERE id=?", status, id);
            String detail = body.reason().strip();
            if ("SUSPENDED".equals(status)) {
                // Old sessions remain revoked after reactivation, including sessions that made no request during
                // suspension.
                s.db().update("UPDATE users SET session_version=session_version+1 WHERE tenant_id=?", id);
                // V97: an activation link that was open must not work again once the workspace is reactivated; the
                // operator issues a new one.
                int links = activations.revokeOpenInWorkspace(id);
                if (links > 0)
                    detail += ". " + links + " open activation link" + (links == 1 ? "" : "s")
                            + " revoked; issue a new one after reactivation";
            }
            String name = str(workspace, "name");
            // V114: before and after in the platform audit.
            audit.log(
                    op,
                    action,
                    id,
                    name,
                    detail,
                    Store.values("status", workspace.get("status")),
                    Store.values("status", status));
            s.audit(ProvisioningService.tenantActor(op, id), action, name, detail);
            return Map.of("id", id, "status", status);
        });
    }

    @Transactional
    public Map<String, Object> changePlan(
            Operator op, @WorkspaceId String id, OperatorCommands.ChangePlan body, String key) {
        return s.once(op, key, "change-workspace-plan:" + id, body, () -> {
            var workspace = lock(s, id);
            var current = s.list("""
                            SELECT plan_code AS "planCode",trial_ends_on::text AS "trialEndsOn"
                            FROM workspace_plan(?,platform_business_date())
                            """, id).stream().findFirst().orElse(Map.of());
            var plan = ProvisioningService.activePlan(s, body.planCode());
            LocalDate effectiveFrom = ProvisioningService.date(body.effectiveFrom());
            LocalDate trialEnds = ProvisioningService.trialEnd(plan, effectiveFrom, body.trialEndsOn());
            require(!effectiveFrom.isBefore(Store.today()), "The effective date must be today or later");
            require(
                    trialEnds == null || !trialEnds.isBefore(effectiveFrom),
                    "The trial cannot end before the effective date");
            String reason = body.reason().strip();
            require(reason.length() >= 5, "Enter a reason of at least five characters");
            String subscription = Store.id();
            s.db().update("""
                    INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,trial_ends_on,reason,created_by)
                    VALUES(?,?,?,?,?,?,?)
                    """, subscription, id, plan.get("id"), effectiveFrom, trialEnds, reason, op.id());
            String detail = plan.get("name") + " effective " + effectiveFrom
                    + (trialEnds == null ? "" : ", trial ends " + trialEnds) + ". " + reason;
            String name = str(workspace, "name");
            // V114: before and after in the platform audit (the plan in force today and the one scheduled).
            audit.log(
                    op,
                    "WORKSPACE_PLAN_CHANGED",
                    id,
                    name,
                    detail,
                    Store.values("plan", current.get("planCode"), "trialEndsOn", current.get("trialEndsOn")),
                    Store.values(
                            "plan",
                            body.planCode(),
                            "effectiveFrom",
                            effectiveFrom.toString(),
                            "trialEndsOn",
                            trialEnds == null ? null : trialEnds.toString()));
            s.audit(ProvisioningService.tenantActor(op, id), "WORKSPACE_PLAN_CHANGED", name, detail);
            var result = new LinkedHashMap<String, Object>();
            result.put("id", id);
            result.put("subscriptionId", subscription);
            result.put("planCode", body.planCode());
            result.put("effectiveFrom", effectiveFrom.toString());
            result.put("trialEndsOn", trialEnds == null ? null : trialEnds.toString());
            return result;
        });
    }

    @Transactional
    public Map<String, Object> savePlan(Operator op, OperatorCommands.Plan body, String key) {
        return s.once(op, key, "save-subscription-plan:" + body.code(), body, () -> {
            var previous = s.list("""
                    SELECT id,system,name,modules,seat_limit AS "seatLimit",trial_days AS "trialDays",active
                    FROM subscription_plans WHERE code=?
                    """, body.code());
            require(
                    previous.isEmpty()
                            || !Boolean.TRUE.equals(previous.getFirst().get("system")),
                    "The Standard plan cannot be changed");
            var optional = catalog.optionalCodes();
            require(
                    body.modules().stream().allMatch(optional::contains),
                    "Choose modules from the list of optional modules");
            require(
                    body.modules().stream().distinct().count() == body.modules().size(),
                    "Choose each module only once");
            var modules = optional.stream().filter(body.modules()::contains).toList();
            // V113 (MB-0h): a plan is a template for workspaces, so it must satisfy the module requirements too.
            OperatorModules.requireConsistent(catalog, modules);
            String name = body.name().strip();
            s.db().update(
                            """
                    INSERT INTO subscription_plans(id,code,name,modules,seat_limit,trial_days,active,created_by)
                    VALUES(?,?,?,string_to_array(?,','),?,?,?,?)
                    ON CONFLICT (code) DO UPDATE SET name=EXCLUDED.name,modules=EXCLUDED.modules,seat_limit=EXCLUDED.seat_limit,
                      trial_days=EXCLUDED.trial_days,active=EXCLUDED.active,updated_by=EXCLUDED.created_by,updated_at=now()
                    """,
                            Store.id(),
                            body.code(),
                            name,
                            String.join(",", modules),
                            body.seatLimit(),
                            body.trialDays(),
                            body.active(),
                            op.id());
            audit.log(
                    op,
                    previous.isEmpty() ? "PLAN_CREATED" : "PLAN_UPDATED",
                    null,
                    body.code(),
                    name + ", modules " + modules + ", seats "
                            + (body.seatLimit() == null ? "unlimited" : body.seatLimit())
                            + ", trial days " + (body.trialDays() == null ? "none" : body.trialDays())
                            + ", " + (body.active() ? "active" : "inactive"),
                    previous.isEmpty() ? null : planValues(previous.getFirst()),
                    Store.values(
                            "name",
                            name,
                            "modules",
                            modules,
                            "seatLimit",
                            body.seatLimit(),
                            "trialDays",
                            body.trialDays(),
                            "active",
                            body.active()));
            var result = new LinkedHashMap<String, Object>();
            result.put("code", body.code());
            result.put("name", name);
            result.put("modules", modules);
            result.put("seatLimit", body.seatLimit());
            result.put("trialDays", body.trialDays());
            result.put("active", body.active());
            result.put("system", false);
            return result;
        });
    }

    private static Map<String, Object> planValues(Map<String, Object> plan) {
        return Store.values(
                "name",
                plan.get("name"),
                "modules",
                Entitlements.strings(plan.get("modules")),
                "seatLimit",
                plan.get("seatLimit"),
                "trialDays",
                plan.get("trialDays"),
                "active",
                plan.get("active"));
    }

    static Map<String, Object> lock(Store s, String id) {
        return s.one(
                "SELECT id,name,status,first_admin_id,first_admin_password_claimed FROM tenants WHERE id=? FOR UPDATE",
                id);
    }
}
