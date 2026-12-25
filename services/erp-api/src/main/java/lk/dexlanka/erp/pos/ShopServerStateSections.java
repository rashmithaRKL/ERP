package lk.dexlanka.erp.pos;

import java.util.List;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/**
 * {@code /api/state} key of the V126 shop servers (order 12800; ADMIN, SALES and FINANCE): each shop server that is not
 * revoked with its connectivity, queue and last sync, for the attention list and the Business overview badge.
 */
@Component
class ShopServerStateSections implements StateContributor {
    private final ShopServerService servers;

    ShopServerStateSections(ShopServerService servers) {
        this.servers = servers;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("shop_servers", 12800, (StateRequest r) -> servers.statusOf(r.tenant()))
                .visibleToRoles("ADMIN", "SALES", "FINANCE"));
    }
}
