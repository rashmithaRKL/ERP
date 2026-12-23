package lk.dexlanka.erp.operator;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

@Component
class SubscriptionStateSections implements StateContributor {
    private final Entitlements entitlements;
    private final Store s;

    SubscriptionStateSections(Entitlements entitlements, Store s) {
        this.entitlements = entitlements;
        this.s = s;
    }

    /** How long an administrator login change by the service provider stays in the administrators' attention list. */
    static final int PROVIDER_NOTICE_DAYS = 7;

    /** The operator's actions on a workspace's administrator logins ({@link ClientAdmins}). */
    static final List<String> PROVIDER_ACTIONS = List.of(
            "WORKSPACE_ADMIN_ADDED",
            "WORKSPACE_ADMIN_DISABLED",
            "WORKSPACE_ADMIN_ENABLED",
            "WORKSPACE_ADMIN_PASSWORD_RESET",
            "WORKSPACE_ADMIN_MFA_RESET",
            "WORKSPACE_ADMIN_UNLOCKED",
            "WORKSPACE_ADMIN_ACTIVATION_LINK_ISSUED");

    private static final String PROVIDER_SQL = """
            SELECT id,action,reference AS account,detail,actor AS "by",created_at AS "at"
            FROM audit_events
            WHERE tenant_id=? AND action IN (%s) AND created_at>now()-make_interval(days => ?)
            ORDER BY created_at DESC,id DESC LIMIT 20
            """.formatted(String.join(
            ",", PROVIDER_ACTIONS.stream().map(a -> "'" + a + "'").toList()));

    @Override
    public List<StateSection> sections() {
        return List.of(
                StateSection.of("subscription", 5200, r -> summary(r.tenant())).visibleToRoles("ADMIN"));
    }

    /**
     * Security review 22 December 2026 (M5): {@code providerActions} lists the service provider's changes to this
     * workspace's administrator logins in the last {@value #PROVIDER_NOTICE_DAYS} days (added, disabled, enabled,
     * password reset, two-step reset, unlocked, activation link issued), newest first, at most 20, read from the
     * workspace's own audit trail. The web shows them in every administrator's attention list, so an operator-issued
     * activation link cannot be used to take over a login unnoticed (until such links go to the mailbox, MB-20a).
     */
    private Map<String, Object> summary(String tenant) {
        var description = entitlements.describe(tenant, true);
        var days = (Long) description.get("trialDaysLeft");
        var seats = (Integer) description.get("seatLimit");
        var provider = s.list(PROVIDER_SQL, tenant, PROVIDER_NOTICE_DAYS);
        description.put("providerActions", provider);
        description.put(
                "attention",
                Map.of(
                        "trialEnding", days != null && days <= 14,
                        "seatsFull", seats != null && (Long) description.get("seatsUsed") >= seats,
                        "providerActions", provider.size()));
        return description;
    }
}
