package lk.dexlanka.erp.sites;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** ADMIN configuration of tenant sites and explicit user warehouse grants. */
@Service
class SiteAccessService {
    private final Store s;
    private final SiteDirectory sites;

    SiteAccessService(Store s, SiteDirectory sites) {
        this.s = s;
        this.sites = sites;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> metadata(Actor a) {
        a.allow();
        return sites.metadata(a.tenant(), Integer.MAX_VALUE);
    }

    @Transactional
    public Map<String, Object> updateSite(Actor a, String id, SiteAccessCommands.SiteUpdate c, String key) {
        a.allow();
        return s.once(a, key, "site-update:" + id, c, () -> {
            String name = c.name().strip();
            String location = c.location().strip();
            var site = sites.updateMetadata(a.tenant(), id, name, location);
            s.audit(a, "SITE_UPDATED", id, name + " · " + location);
            return site;
        });
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> userAccess(Actor a, String id) {
        a.allow();
        var user = s.one("SELECT warehouse_scoped FROM users WHERE tenant_id=? AND id=?", a.tenant(), id);
        return scope(a.tenant(), id, Boolean.TRUE.equals(user.get("warehouse_scoped"))).response();
    }

    @Transactional
    public Map<String, Object> updateUserAccess(Actor a, String id, SiteAccessCommands.ScopeUpdate c, String key) {
        a.allow();
        return s.once(a, key, "user-site-access:" + id, c, () -> {
            var user = s.one(
                    "SELECT role,email,warehouse_scoped FROM users WHERE tenant_id=? AND id=? FOR UPDATE",
                    a.tenant(),
                    id);
            var next = new Scope(c.restricted(), canonical(c.siteIds()), canonical(c.warehouseIds()));
            require(!next.restricted() || !"ADMIN".equals(user.get("role")), "Administrators require unrestricted access");
            require(
                    next.restricted() || next.siteIds().isEmpty() && next.warehouseIds().isEmpty(),
                    "Clear site and warehouse grants when choosing unrestricted access");

            var current = scope(a.tenant(), id, Boolean.TRUE.equals(user.get("warehouse_scoped")));
            if (next.equals(current)) return current.response();

            s.db().update("DELETE FROM user_site_grants WHERE tenant_id=? AND user_id=?", a.tenant(), id);
            s.db().update("DELETE FROM user_warehouse_grants WHERE tenant_id=? AND user_id=?", a.tenant(), id);
            int siteCount = s.db().update(
                    """
                    INSERT INTO user_site_grants(tenant_id,user_id,site_id)
                    SELECT f.tenant_id,?,f.id FROM factories f
                    WHERE f.tenant_id=? AND f.id IN (SELECT jsonb_array_elements_text(?::jsonb))
                    """,
                    id,
                    a.tenant(),
                    s.encode(next.siteIds()));
            require(siteCount == next.siteIds().size(), "Every selected site must belong to your organization");
            int warehouseCount = s.db().update(
                    """
                    INSERT INTO user_warehouse_grants(tenant_id,user_id,warehouse_id)
                    SELECT w.tenant_id,?,w.id FROM warehouses w
                    WHERE w.tenant_id=? AND w.id IN (SELECT jsonb_array_elements_text(?::jsonb))
                    """,
                    id,
                    a.tenant(),
                    s.encode(next.warehouseIds()));
            require(
                    warehouseCount == next.warehouseIds().size(),
                    "Every selected warehouse must belong to your organization");

            s.db().update(
                    """
                    UPDATE users SET warehouse_scoped=?,session_version=session_version+1,updated_at=now()
                    WHERE tenant_id=? AND id=?
                    """,
                    next.restricted(),
                    a.tenant(),
                    id);
            s.audit(a, "USER_SITE_ACCESS_UPDATED", str(user, "email"), next.auditDetail() + " · Sessions signed out");
            return next.response();
        });
    }

    private Scope scope(String tenant, String id, boolean restricted) {
        return new Scope(
                restricted,
                canonical(s.db().queryForList(
                        "SELECT site_id FROM user_site_grants WHERE tenant_id=? AND user_id=?", String.class, tenant, id)),
                canonical(s.db().queryForList(
                        "SELECT warehouse_id FROM user_warehouse_grants WHERE tenant_id=? AND user_id=?",
                        String.class,
                        tenant,
                        id)));
    }

    private static List<String> canonical(List<String> ids) {
        return ids.stream().distinct().sorted().toList();
    }

    private record Scope(boolean restricted, List<String> siteIds, List<String> warehouseIds) {
        Map<String, Object> response() {
            return Map.of("restricted", restricted, "siteIds", siteIds, "warehouseIds", warehouseIds);
        }

        String auditDetail() {
            return restricted
                    ? "Restricted access · Sites: " + describe(siteIds) + " · Warehouses: " + describe(warehouseIds)
                    : "Unrestricted access";
        }

        private static String describe(List<String> ids) {
            return ids.isEmpty() ? "none" : String.join(", ", ids);
        }
    }
}
