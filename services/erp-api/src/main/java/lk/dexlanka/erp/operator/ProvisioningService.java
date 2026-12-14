package lk.dexlanka.erp.operator;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.industry.IndustryPackageService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.Passwords;
import lk.dexlanka.erp.platform.PlatformAudit;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantSetup;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V42 workspace provisioning: one idempotent operator command creates the tenant through {@link TenantSetup} (the path
 * every workspace uses, so the standard seed data matches), its first subscription and its first administrator with a
 * one-time temporary password. The administrator must change it at the first sign-in and, under the two-step policy
 * ({@code platform.MfaPolicy}), set up two-step sign-in. Workspaces are never deleted through the API.
 */
@Service
public class ProvisioningService {
    private final Store s;
    private final TenantSetup tenants;
    private final PasswordEncoder passwords;
    private final PlatformAudit audit;
    private final IndustryPackageService industry;

    ProvisioningService(
            Store s,
            TenantSetup tenants,
            PasswordEncoder passwords,
            PlatformAudit audit,
            IndustryPackageService industry) {
        this.s = s;
        this.tenants = tenants;
        this.passwords = passwords;
        this.audit = audit;
        this.industry = industry;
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
     * Creates the workspace. The temporary password is in this response only (never stored in clear text, also not in
     * the idempotency record): an identical replay answers {@code temporaryPassword: null}.
     */
    @Transactional
    public Map<String, Object> provision(Operator op, OperatorCommands.Provision c, String key) {
        var issued = new String[1];
        var stored = s.once(op, key, "provision-workspace", c, () -> {
            String name = c.name().strip();
            String adminName = c.adminName().strip();
            String email = c.adminEmail().strip().toLowerCase(Locale.ROOT);
            require(!name.isEmpty() && !adminName.isEmpty(), "Enter the organization and administrator names");
            require(isCurrency(c.currency()), "Choose an ISO 4217 currency code such as LKR or USD");
            require(
                    s.list("SELECT 1 FROM users WHERE lower(email)=?", email).isEmpty(),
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
            tenants.create(tenant, name, false, c.currency(), "Main plant", location);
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
            String temporary = Passwords.temporary();
            String admin = Store.id();
            s.db().update(
                            "INSERT INTO users(id,tenant_id,email,name,password_hash,role,must_change_password) VALUES(?,?,?,?,?,'ADMIN',true)",
                            admin,
                            tenant,
                            email,
                            adminName,
                            passwords.encode(temporary));
            s.db().update("UPDATE tenants SET first_admin_id=? WHERE id=?", admin, tenant);
            if (c.industryPackage() != null)
                industry.applyForProvisioning(tenant, admin, c.industryPackage(), null, null, key);
            String detail = "Plan " + plan.get("name") + (trial == null ? "" : ", trial until " + trial)
                    + "; first administrator " + email + " (temporary password, must be changed at the first sign-in)";
            var tenantActor = tenantActor(op, tenant);
            s.audit(tenantActor, "WORKSPACE_PROVISIONED", name, detail);
            audit.log(
                    op,
                    "WORKSPACE_PROVISIONED",
                    tenant,
                    name,
                    detail + "; currency " + c.currency() + ", tax regime " + c.taxRegime());
            issued[0] = temporary;
            var result = new LinkedHashMap<String, Object>();
            result.put("id", tenant);
            result.put("name", name);
            result.put("planCode", str(plan, "code"));
            result.put("trialEndsOn", trial == null ? null : trial.toString());
            result.put("adminId", admin);
            result.put("adminEmail", email);
            return result;
        });
        var response = new LinkedHashMap<>(stored);
        response.put("temporaryPassword", issued[0]);
        return response;
    }

    /**
     * Reissues access to the initial administrator only while the original credential is unclaimed. A replay
     * returns the administrator reference and no clear-text password.
     */
    @Transactional
    public Map<String, Object> resendPassword(
            Operator op, String tenant, OperatorCommands.StatusChange command, String key) {
        var issued = new String[1];
        var stored = s.once(op, key, "resend-workspace-password:" + tenant, command, () -> {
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
                    "The first administrator is no longer eligible for a temporary password");
            String reason = command.reason().strip();
            require(reason.length() >= 5, "Enter a reason of at least five characters");
            String temporary = Passwords.temporary();
            s.db().update("""
                    UPDATE users SET password_hash=?,password_changed_at=now(),session_version=session_version+1,updated_at=now()
                    WHERE tenant_id=? AND id=?
                    """, passwords.encode(temporary), tenant, admin);
            String email = str(user, "email");
            s.audit(tenantActor(op, tenant), "WORKSPACE_ADMIN_PASSWORD_REISSUED", email, reason);
            audit.log(op, "WORKSPACE_ADMIN_PASSWORD_REISSUED", tenant, email, reason);
            issued[0] = temporary;
            return Map.of("id", tenant, "adminId", admin, "adminEmail", email);
        });
        var response = new LinkedHashMap<>(stored);
        response.put("temporaryPassword", issued[0]);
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
