package lk.dexlanka.erp.operator;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

@Component
class SubscriptionStateSections implements StateContributor {
    private final Entitlements entitlements;

    SubscriptionStateSections(Entitlements entitlements) {
        this.entitlements = entitlements;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(
                StateSection.of("subscription", 5200, r -> summary(r.tenant())).visibleToRoles("ADMIN"));
    }

    private Map<String, Object> summary(String tenant) {
        var description = entitlements.describe(tenant, true);
        var days = (Long) description.get("trialDaysLeft");
        var seats = (Integer) description.get("seatLimit");
        description.put(
                "attention",
                Map.of(
                        "trialEnding", days != null && days <= 14,
                        "seatsFull", seats != null && (Long) description.get("seatsUsed") >= seats));
        return description;
    }
}
