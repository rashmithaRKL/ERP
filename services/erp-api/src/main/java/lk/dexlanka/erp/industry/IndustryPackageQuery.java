package lk.dexlanka.erp.industry;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** V53 read model (ADMIN): packages and versions, the preview of a version, the applied-package history. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class IndustryPackageQuery {
    private final Store s;
    private final PackageCatalog catalog;
    private final PackagePlanner planner;

    IndustryPackageQuery(Store s, PackageCatalog catalog, PackagePlanner planner) {
        this.s = s;
        this.catalog = catalog;
        this.planner = planner;
    }

    /** Every package with its versions (newest first), contents per section and this workspace's last apply. */
    public Map<String, Object> packages(Actor a) {
        a.allow();
        var items = new ArrayList<Map<String, Object>>();
        for (String code : catalog.codes()) {
            var latest = catalog.latest(code).orElseThrow();
            var m = new LinkedHashMap<String, Object>(PackageViews.header(latest));
            m.put("contents", PackageViews.contents(latest.definition()));
            m.put(
                    "versions",
                    catalog.versions(code).stream()
                            .map(v -> Map.<String, Object>of(
                                    "version", v.definition().version(),
                                    "sha256", v.sha256(),
                                    "contents", PackageViews.contents(v.definition())))
                            .toList());
            var last = s.list(
                    """
                    SELECT id,number,package_version,created_count,skipped_count,applied_by_name,applied_at
                    FROM industry_package_applications WHERE tenant_id=? AND package_code=?
                    ORDER BY applied_at DESC,id DESC LIMIT 1""",
                    a.tenant(),
                    code);
            m.put("lastApplied", last.isEmpty() ? null : last.getFirst());
            m.put(
                    "updateAvailable",
                    !last.isEmpty()
                            && PackageFormat.compareVersions(
                                            latest.definition().version(), str(last.getFirst(), "package_version"))
                                    > 0);
            items.add(m);
        }
        return Map.of("items", items, "sections", PackageViews.sections());
    }

    /** The full contents of one version. */
    public Map<String, Object> version(Actor a, String code, String version) {
        a.allow();
        var loaded = catalog.get(code, version);
        var m = new LinkedHashMap<String, Object>(PackageViews.header(loaded));
        m.put("contents", PackageViews.contents(loaded.definition()));
        m.put("definition", loaded.definition());
        return m;
    }

    /**
     * What applying the version would do here: per entry CREATE / EXISTS / CONFLICT / … with reasons, per-section counts,
     * the work-center mapping and whether the apply is possible. Reads only.
     */
    public Map<String, Object> preview(
            Actor a, String code, String version, String sections, String workCenters, String exclude) {
        a.allow();
        var loaded = catalog.get(code, version);
        var options = PackagePlanner.Options.of(split(sections), mapping(workCenters), split(exclude));
        var plan = planner.plan(a.tenant(), loaded, options);
        var history = s.list(
                """
                SELECT id,number,package_version,created_count,skipped_count,applied_by_name,applied_at
                FROM industry_package_applications WHERE tenant_id=? AND package_code=?
                ORDER BY applied_at DESC,id DESC LIMIT 5""",
                a.tenant(),
                code);
        return plan.toMap(history);
    }

    /** The applied-package history, newest first, keyset-paged. */
    public Map<String, Object> applications(Actor a, int limit, String before, String packageCode) {
        a.allow();
        require(limit >= 1 && limit <= 100, "Choose a page size between 1 and 100");
        String pkg = packageCode == null || packageCode.isBlank() ? null : packageCode;
        var rows = s.list(
                """
                SELECT p.id,p.number,p.package_code,p.package_version,p.package_name,p.sections,p.created_count,p.skipped_count,
                       p.source,p.applied_by_name,p.applied_at,
                       (SELECT COUNT(*) FROM industry_package_objects o
                          LEFT JOIN boms b ON o.object_kind='BOM' AND b.tenant_id=o.tenant_id AND b.id=o.object_id
                          LEFT JOIN routings r ON o.object_kind='ROUTING' AND r.tenant_id=o.tenant_id AND r.id=o.object_id
                        WHERE o.tenant_id=p.tenant_id AND o.application_id=p.id
                          AND (b.status='DRAFT' OR r.status='DRAFT')) AS drafts_waiting
                FROM industry_package_applications p
                WHERE p.tenant_id=? AND (?::text IS NULL OR p.package_code=?)
                  AND (?::text IS NULL OR (p.applied_at,p.id) <
                       (SELECT c.applied_at,c.id FROM industry_package_applications c WHERE c.tenant_id=p.tenant_id AND c.id=?))
                ORDER BY p.applied_at DESC,p.id DESC
                LIMIT ?""",
                a.tenant(),
                pkg,
                pkg,
                emptyToNull(before),
                emptyToNull(before),
                limit + 1);
        rows.forEach(r -> r.put("sections", sections(r.get("sections"))));
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        return Map.of("items", items, "next", more ? items.getLast().get("id") : "");
    }

    /** One application with the records it created (and the current state of each) and the skipped entries. */
    public Map<String, Object> application(Actor a, String id) {
        a.allow();
        var app = new LinkedHashMap<String, Object>(s.one(
                """
                SELECT id,number,package_code,package_version,package_name,content_sha256,sections,options::text AS options,
                       counts::text AS counts,skipped::text AS skipped,created_count,skipped_count,source,applied_by_name,applied_at
                FROM industry_package_applications WHERE tenant_id=? AND id=?""",
                a.tenant(),
                id));
        app.put("sections", sections(app.get("sections")));
        app.put("options", s.decode(str(app, "options")));
        app.put("counts", s.decode(str(app, "counts")));
        app.put("skipped", decodeList(str(app, "skipped")));
        app.put(
                "objects",
                s.list(
                        """
                        SELECT o.seq,o.section,o.template_code,o.object_kind,o.object_id,o.label,o.created_status,
                               CASE o.object_kind
                                 WHEN 'BOM' THEN (SELECT b.status FROM boms b WHERE b.tenant_id=o.tenant_id AND b.id=o.object_id)
                                 WHEN 'ROUTING' THEN (SELECT r.status FROM routings r WHERE r.tenant_id=o.tenant_id AND r.id=o.object_id)
                                 WHEN 'ITEM' THEN (SELECT CASE WHEN i.active THEN 'ACTIVE' ELSE 'INACTIVE' END FROM items i WHERE i.tenant_id=o.tenant_id AND i.id=o.object_id)
                                 WHEN 'INSPECTION_PLAN' THEN (SELECT CASE WHEN q.active THEN 'ACTIVE' ELSE 'INACTIVE' END FROM inspection_plans q WHERE q.tenant_id=o.tenant_id AND q.id=o.object_id)
                                 WHEN 'MAINTENANCE_PLAN' THEN (SELECT CASE WHEN m.active THEN 'ACTIVE' ELSE 'INACTIVE' END FROM maintenance_plans m WHERE m.tenant_id=o.tenant_id AND m.id=o.object_id)
                                 WHEN 'GL_ACCOUNT' THEN (SELECT CASE WHEN g.active THEN 'ACTIVE' ELSE 'INACTIVE' END FROM gl_accounts g WHERE g.tenant_id=o.tenant_id AND g.id=o.object_id)
                                 ELSE NULL END AS current_status
                        FROM industry_package_objects o
                        WHERE o.tenant_id=? AND o.application_id=?
                        ORDER BY o.seq""",
                        a.tenant(),
                        id));
        return app;
    }

    private List<Object> decodeList(String json) {
        return new ArrayList<>(s.decode("{\"v\":" + json + "}").get("v") instanceof List<?> list ? list : List.of());
    }

    private static List<String> sections(Object value) {
        return lk.dexlanka.erp.platform.Entitlements.strings(value);
    }

    private static List<String> split(String value) {
        if (value == null || value.isBlank()) return List.of();
        return Arrays.stream(value.split(",")).map(String::strip).filter(v -> !v.isEmpty()).toList();
    }

    /** {@code TYPE:machineId,TYPE:NEW} → map. */
    private static Map<String, String> mapping(String value) {
        var out = new LinkedHashMap<String, String>();
        for (String pair : split(value)) {
            int at = pair.indexOf(':');
            require(at > 0 && at < pair.length() - 1, "Write work-center mappings as TYPE:workCenterId or TYPE:NEW");
            out.put(pair.substring(0, at).strip(), pair.substring(at + 1).strip());
        }
        return out;
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
