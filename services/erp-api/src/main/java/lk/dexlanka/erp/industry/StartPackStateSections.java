package lk.dexlanka.erp.industry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/**
 * {@code /api/state} key {@code start_pack} (V133, order 13500; ADMIN): whether this is a new, empty workspace that
 * should choose its shop type ({@code firstRun}), the applied shop type ({@code shop}: type and name, or null) and the
 * number of sample products still active ({@code samples}).
 */
@Component
class StartPackStateSections implements StateContributor {
    private final Store s;

    StartPackStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("start_pack", 13500, this::summary).visibleToRoles("ADMIN"));
    }

    private Map<String, Object> summary(StateRequest r) {
        String tenant = r.actor().tenant();
        var out = new LinkedHashMap<String, Object>();
        out.put("firstRun", StartPackQuery.firstRun(s, tenant));
        var profile = s.list(
                "SELECT shop_type AS type,package_code AS package,package_name AS name FROM shop_profiles WHERE tenant_id=?",
                tenant);
        out.put("shop", profile.isEmpty() ? null : profile.getFirst());
        out.put("samples", s.one("""
                                SELECT COUNT(DISTINCT i.id) AS n FROM industry_package_objects o
                                JOIN items i ON i.tenant_id=o.tenant_id AND i.id=o.object_id
                                WHERE o.tenant_id=? AND o.sample AND i.active""", tenant).get("n"));
        return out;
    }
}
