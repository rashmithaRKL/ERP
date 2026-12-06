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
 * {@code /api/state} key {@code industry_packages} (V53, order 6300; ADMIN and PLANNER, who review BOMs and routings):
 * BOM and routing drafts an industry package created that are still drafts ({@code waiting_drafts}, split into
 * {@code boms} and {@code routings}), up to five of them, and the number of applications.
 */
@Component
class IndustryStateSections implements StateContributor {
    private final Store s;

    IndustryStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(
                StateSection.of("industry_packages", 6300, this::summary).visibleToRoles("ADMIN", "PLANNER"));
    }

    private Map<String, Object> summary(StateRequest r) {
        String tenant = r.actor().tenant();
        var out = new LinkedHashMap<String, Object>(s.one(
                """
                SELECT (SELECT COUNT(*) FROM industry_package_objects o JOIN boms b ON b.tenant_id=o.tenant_id AND b.id=o.object_id
                         WHERE o.tenant_id=t.id AND o.object_kind='BOM' AND b.status='DRAFT') AS boms,
                       (SELECT COUNT(*) FROM industry_package_objects o JOIN routings x ON x.tenant_id=o.tenant_id AND x.id=o.object_id
                         WHERE o.tenant_id=t.id AND o.object_kind='ROUTING' AND x.status='DRAFT') AS routings,
                       (SELECT COUNT(*) FROM industry_package_applications a WHERE a.tenant_id=t.id) AS applications
                FROM tenants t WHERE t.id=?""",
                tenant));
        out.put("waiting_drafts", ((Number) out.get("boms")).longValue() + ((Number) out.get("routings")).longValue());
        out.put(
                "drafts",
                s.list(
                        """
                        SELECT o.object_kind AS kind,o.object_id AS id,o.label,a.package_name,a.package_version,a.applied_at
                        FROM industry_package_objects o
                        JOIN industry_package_applications a ON a.tenant_id=o.tenant_id AND a.id=o.application_id
                        LEFT JOIN boms b ON o.object_kind='BOM' AND b.tenant_id=o.tenant_id AND b.id=o.object_id
                        LEFT JOIN routings x ON o.object_kind='ROUTING' AND x.tenant_id=o.tenant_id AND x.id=o.object_id
                        WHERE o.tenant_id=? AND (b.status='DRAFT' OR x.status='DRAFT')
                        ORDER BY a.applied_at,o.seq
                        LIMIT 5""",
                        tenant));
        return out;
    }
}
