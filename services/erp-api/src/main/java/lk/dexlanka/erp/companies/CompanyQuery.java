package lk.dexlanka.erp.companies;

import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * MB-28a: {@code GET /api/admin/companies} (every company of the workspace, with the caller's membership and whether the
 * caller administers it) and {@code GET /api/admin/companies/{id}} (one company with its members; only for an
 * administrator of that company, 404 otherwise).
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class CompanyQuery {
    private final Store s;

    CompanyQuery(Store s) {
        this.s = s;
    }

    public Map<String, Object> list(Actor a) {
        a.allow();
        var out = new LinkedHashMap<String, Object>();
        out.put("current", Store.company(a));
        out.put("items", s.list("""
                SELECT c.id,c.code,c.name,c.legal_name,c.active,(c.id=c.tenant_id) AS primary_company,c.created_at,
                       (SELECT COUNT(*) FROM company_memberships x JOIN users u ON u.id=x.user_id
                        WHERE x.tenant_id=c.tenant_id AND x.company_id=c.id AND u.active) AS members,
                       m.role AS my_role,(m.role='ADMIN') AS manage
                FROM companies c
                LEFT JOIN company_memberships m ON m.tenant_id=c.tenant_id AND m.company_id=c.id AND m.user_id=?
                WHERE c.tenant_id=?
                ORDER BY (c.id=c.tenant_id) DESC,c.code""", a.id(), a.tenant()));
        return out;
    }

    public Map<String, Object> detail(Actor a, String id) {
        a.allow();
        var company = new LinkedHashMap<String, Object>(CompanyService.managed(s, a, id));
        company.put("members", s.list("""
                SELECT u.id AS user_id,u.name,u.email,u.active,m.role,(u.default_company_id=m.company_id) AS home,
                       m.updated_at
                FROM company_memberships m JOIN users u ON u.tenant_id=m.tenant_id AND u.id=m.user_id
                WHERE m.tenant_id=? AND m.company_id=?
                ORDER BY u.active DESC,u.name,u.email""", a.tenant(), id));
        company.put("candidates", s.list("""
                SELECT u.id,u.name,u.email,u.role AS home_role FROM users u
                WHERE u.tenant_id=? AND u.active
                  AND NOT EXISTS (SELECT 1 FROM company_memberships m
                                  WHERE m.tenant_id=u.tenant_id AND m.company_id=? AND m.user_id=u.id)
                ORDER BY u.name,u.email
                LIMIT 500""", a.tenant(), id));
        return company;
    }
}
