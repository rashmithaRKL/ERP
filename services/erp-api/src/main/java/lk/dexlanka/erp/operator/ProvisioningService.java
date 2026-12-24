package lk.dexlanka.erp.operator;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.backdating.BackdatingControl;
import lk.dexlanka.erp.industry.IndustryPackageService;
import lk.dexlanka.erp.platform.AccountActivation;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.PlatformAudit;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.TenantSetup;
import lk.dexlanka.erp.platform.WorkspaceId;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V42 workspace provisioning: one idempotent operator command creates the tenant through {@link TenantSetup} (the path
 * every workspace uses, so the standard seed data matches), its first subscription and its first administrator. V97
 * (MB-0g): the administrator gets no password at all (an unusable hash) but a single-use activation link ({@link
 * AccountActivation}, 24 hours) that the operator hands over through a separate channel; the administrator sets their
 * own password with it and, under the two-step policy ({@code platform.MfaPolicy}), sets up two-step sign-in at the
 * first sign-in. No password or reusable secret is ever in a response. Workspaces are never deleted through the API.
 */
@Service
public class ProvisioningService {
    private final Store s;
    private final TenantSetup tenants;
    private final AccountActivation activations;
    private final PlatformAudit audit;
    private final IndustryPackageService industry;
    private final OperatorModules modules;
    private final WorkspaceLookup workspaces;

    ProvisioningService(
            Store s,
            TenantSetup tenants,
            AccountActivation activations,
            PlatformAudit audit,
            IndustryPackageService industry,
            OperatorModules modules,
            WorkspaceLookup workspaces) {
        this.s = s;
        this.workspaces = workspaces;
        this.tenants = tenants;
        this.activations = activations;
        this.audit = audit;
        this.industry = industry;
        this.modules = modules;
    }

    /** The actor of tenant audit entries written by an operator command: shown as the service provider. */
    static Actor tenantActor(Operator op, String tenant) {
        return new Actor(op.id(), tenant, op.email(), op.name() + " (service provider)", "PLATFORM");
    }

    /** An active plan by code (409 when it is missing or inactive). */
    static Map<String, Object> activePlan(Store s, String code) {
        var rows = s.list("SELECT * FROM subscription_plans WHERE code=?", code);
        require(!rows.isEmpty(), "There is no plan " + code);
        var plan = rows.getFirst();
        require(Boolean.TRUE.equals(plan.get("active")), "The " + plan.get("name") + " plan is no longer offered");
        return plan;
    }

    /** The trial end of a new subscription: the explicit date, else the plan's trial length from {@code from}. */
    static LocalDate trialEnd(Map<String, Object> plan, LocalDate from, String explicit) {
        if (explicit != null && !explicit.isBlank()) return date(explicit);
        Object days = plan.get("trial_days");
        return days == null ? null : from.plusDays(((Number) days).longValue());
    }

    static LocalDate date(String value) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            require(false, "Enter a valid date (yyyy-MM-dd)");
            return null;
        }
    }

    /**
     * Creates the workspace. The first administrator's activation link ({@code activation: {path, expiresAt}}) is in
     * this response only (the database keeps the token's hash; the idempotency record keeps no link): an identical
     * replay answers {@code activation: null}.
     */
    @Transactional
    public Map<String, Object> provision(Operator op, OperatorCommands.Provision c, String key) {
        var issued = new AccountActivation.Link[1];
        var stored = s.once(op, key, "provision-workspace", c, () -> {
            String name = c.name().strip();
            String adminName = c.adminName().strip();
            String email = c.adminEmail().strip().toLowerCase(Locale.ROOT);
            require(!name.isEmpty() && !adminName.isEmpty(), "Enter the organization and administrator names");
            require(isCurrency(c.currency()), "Choose an ISO 4217 currency code such as LKR or USD");
            require(
                    workspaces.ofAccount(email) == null,
                    "A workspace user with this email address already exists; choose another address");
            require(
                    s.list("SELECT 1 FROM platform_operators WHERE lower(email)=?", email)
                            .isEmpty(),
                    "This email address belongs to a platform operator; choose another address");
            var plan = activePlan(s, c.planCode());
            LocalDate today = Store.today();
            LocalDate trial = trialEnd(plan, today, c.trialEndsOn());
            require(trial == null || trial.isAfter(today), "A new workspace's trial must end after today");

            String tenant = Store.id();
            String location = c.location() == null || c.location().isBlank()
                    ? "Main site"
                    : c.location().strip();
            // MB-1c: the new workspace's rows are written under its row-level security context.
            return TenantContext.call(tenant, () -> {
                tenants.create(tenant, name, false, c.currency(), "Main plant", location);
                // MB-27h: a new workspace starts with the backdating window on (the default window).
                s.db().update(
                                "INSERT INTO backdating_settings(tenant_id,enabled,window_days) VALUES(?,true,?)",
                                tenant,
                                BackdatingControl.DEFAULT_WINDOW_DAYS);
                s.db().update(
                                "UPDATE tenants SET tax_regime=?,provisioned_by=? WHERE id=?",
                                c.taxRegime(),
                                op.id(),
                                tenant);
                s.db().update(
                                "INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,trial_ends_on,reason,created_by) VALUES(?,?,?,?,?,?,?)",
                                Store.id(),
                                tenant,
                                plan.get("id"),
                                today,
                                trial,
                                "Provisioned on the " + plan.get("name") + " plan",
                                op.id());
                var chosen = modules.provisioned(op, tenant, c.modules(), plan);
                String source =
                        s.list("SELECT 1 FROM workspace_modules WHERE tenant_id=? AND modules IS NOT NULL", tenant)
                                        .isEmpty()
                                ? "PLAN"
                                : "CUSTOM";
                String admin = Store.id();
                s.db().update(
                                "INSERT INTO users(id,tenant_id,email,name,password_hash,role,must_change_password) VALUES(?,?,?,?,?,'ADMIN',true)",
                                admin,
                                tenant,
                                email,
                                adminName,
                                activations.unusablePasswordHash());
                s.db().update("UPDATE tenants SET first_admin_id=? WHERE id=?", admin, tenant);
                if (c.industryPackage() != null)
                    industry.applyForProvisioning(tenant, admin, c.industryPackage(), null, null, key);
                issued[0] = activations.issueFirstAdmin(op, tenant, admin);
                String detail = "Plan " + plan.get("name") + (trial == null ? "" : ", trial until " + trial)
                        + "; modules " + chosen + ("PLAN".equals(source) ? " (the plan's)" : "")
                        + "; first administrator " + email + " (activation link valid for "
                        + AccountActivation.VALID_FOR.toHours() + " hours; they set their own password)";
                var tenantActor = tenantActor(op, tenant);
                s.audit(tenantActor, "WORKSPACE_PROVISIONED", name, detail);
                audit.log(
                        op,
                        "WORKSPACE_PROVISIONED",
                        tenant,
                        name,
                        detail + "; currency " + c.currency() + ", tax regime " + c.taxRegime(),
                        null,
                        Store.values(
                                "name",
                                name,
                                "plan",
                                str(plan, "code"),
                                "trialEndsOn",
                                trial == null ? null : trial.toString(),
                                "modules",
                                chosen,
                                "modulesSource",
                                source,
                                "firstAdmin",
                                email,
                                "status",
                                "ACTIVE"));
                var result = new LinkedHashMap<String, Object>();
                result.put("id", tenant);
                result.put("name", name);
                result.put("planCode", str(plan, "code"));
                result.put("trialEndsOn", trial == null ? null : trial.toString());
                result.put("modules", chosen);
                result.put("adminId", admin);
                result.put("adminEmail", email);
                return result;
            });
        });
        return withActivation(stored, issued[0]);
    }

    /**
     * Issues a new activation link for the initial administrator, only while they have not set their own password
     * (same eligibility as the V42 resend). Revokes the earlier unused links, replaces any pre-V97 temporary password
     * with an unusable one and ends the administrator's sessions. The link is in this response only: an identical
     * replay answers {@code activation: null}.
     */
    @Transactional
    public Map<String, Object> activationLink(
            Operator op, @WorkspaceId String tenant, OperatorCommands.StatusChange command, String key) {
        var issued = new AccountActivation.Link[1];
        var stored = s.once(op, key, "workspace-activation-link:" + tenant, command, () -> {
            var workspace = WorkspaceSubscriptions.lock(s, tenant);
            require("ACTIVE".equals(workspace.get("status")), "Reactivate this workspace first");
            require(workspace.get("first_admin_id") != null, "This workspace has no provisioned administrator");
            require(
                    !Boolean.TRUE.equals(workspace.get("first_admin_password_claimed")),
                    "The administrator has already set their own password");
            String admin = str(workspace, "first_admin_id");
            var user = s.one(
                    "SELECT email,role,active,must_change_password FROM users WHERE tenant_id=? AND id=? FOR UPDATE",
                    tenant,
                    admin);
            require(
                    "ADMIN".equals(user.get("role"))
                            && Boolean.TRUE.equals(user.get("active"))
                            && Boolean.TRUE.equals(user.get("must_change_password")),
                    "The first administrator is no longer eligible for an activation link");
            String reason = command.reason().strip();
            require(reason.length() >= 5, "Enter a reason of at least five characters");
            s.db().update("""
                    UPDATE users SET password_hash=?,session_version=session_version+1,updated_at=now()
                    WHERE tenant_id=? AND id=?
                    """, activations.unusablePasswordHash(), tenant, admin);
            issued[0] = activations.issueFirstAdmin(op, tenant, admin);
            String email = str(user, "email");
            String detail = reason + " (valid until " + issued[0].expiresAt() + "; earlier links no longer work)";
            s.audit(tenantActor(op, tenant), "WORKSPACE_ADMIN_ACTIVATION_LINK_ISSUED", email, detail);
            audit.log(
                    op,
                    "WORKSPACE_ADMIN_ACTIVATION_LINK_ISSUED",
                    tenant,
                    email,
                    detail,
                    Store.values("passwordSet", false),
                    Store.values("passwordSet", false, "activationLink", "NEW"));
            var result = new LinkedHashMap<String, Object>();
            result.put("id", tenant);
            result.put("adminId", admin);
            result.put("adminEmail", email);
            return result;
        });
        return withActivation(stored, issued[0]);
    }

    /** The stored command result plus {@code activation}: the link issued by this call, or null on a replay. */
    private static Map<String, Object> withActivation(Map<String, Object> stored, AccountActivation.Link issued) {
        var response = new LinkedHashMap<>(stored);
        response.put("activation", issued == null ? null : issued.toMap());
        return response;
    }

    private static boolean isCurrency(String code) {
        try {
            Currency.getInstance(code);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
