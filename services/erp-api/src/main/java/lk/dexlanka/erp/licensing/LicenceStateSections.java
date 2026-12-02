package lk.dexlanka.erp.licensing;

import java.util.List;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/**
 * {@code /api/state} key {@code licence} (order 2900, every role): the evaluated state for the header banner, read-only
 * button states and the attention center — {@code state}, {@code readOnly}, {@code enforced}, {@code endsAt}, {@code
 * graceEndsAt}, {@code daysLeft}, {@code graceDaysLeft}, {@code evaluationEndsAt}, {@code evaluationDaysLeft}, {@code
 * expiringSoon}, {@code revoked}, {@code message} and, for ADMIN, {@code clockWarning}. Details: {@code GET
 * /api/licence}.
 */
@Component
class LicenceStateSections implements StateContributor {
    private final LicenceService licences;

    LicenceStateSections(LicenceService licences) {
        this.licences = licences;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("licence", 2900, r -> licences.summary(r.actor())));
    }
}
