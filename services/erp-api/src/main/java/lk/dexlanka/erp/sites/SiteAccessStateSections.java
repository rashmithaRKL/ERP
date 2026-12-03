package lk.dexlanka.erp.sites;

import java.util.List;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** Bounded settings preview. The dedicated admin endpoint returns the complete warehouse directory. */
@Component
class SiteAccessStateSections implements StateContributor {
    private final SiteDirectory sites;

    SiteAccessStateSections(SiteDirectory sites) {
        this.sites = sites;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("site_access", 3000, r -> sites.metadata(r.tenant(), 250))
                .visibleToRoles("ADMIN"));
    }
}
