package lk.dexlanka.erp.companies;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * MB-28a company administration: create companies, rename or deactivate them, and grant, change or remove memberships.
 *
 * <p>Every command needs the ADMIN role in the session company; a command on an existing company also needs an ADMIN
 * membership in that company (404 otherwise, like a record of another organization), so administrators of one company
 * cannot grant themselves into another. The creator of a company becomes its first administrator. The membership in a
 * user's home company always carries the user's role (change it under Users) and is never removed; a company keeps at
 * least one administrator; the primary company (the tenant's existing data) is never deactivated.
 */
@Service
public class CompanyService {
    static final String COMPANY = "COMPANY";
    static final String MEMBERSHIP = "COMPANY_MEMBERSHIP";

    private final Store s;

    CompanyService(Store s) {
        this.s = s;
    }

    /** The company if the actor administers it (an ADMIN membership); 404 otherwise. */
    static Map<String, Object> managed(Store s, Actor a, String id) {
        return s.one("""
                SELECT c.id,c.code,c.name,c.legal_name,c.active,(c.id=c.tenant_id) AS primary_company,c.created_at,
                       c.updated_at
                FROM companies c JOIN company_memberships m ON m.tenant_id=c.tenant_id AND m.company_id=c.id
                WHERE c.tenant_id=? AND c.id=? AND m.user_id=? AND m.role='ADMIN'""", a.tenant(), id, a.id());
    }

    @Transactional
    public Map<String, Object> create(Actor a, CompanyCommands.Create c, String key) {
        a.allow();
        return s.once(a, key, "company-create", c, () -> {
            String name = c.name().strip();
            require(!name.isEmpty(), "Enter the company name");
            String legal = blank(c.legalName());
            require(
                    s.list("SELECT 1 FROM companies WHERE tenant_id=? AND code=?", a.tenant(), c.code())
                            .isEmpty(),
                    "Company code " + c.code() + " is already used");
            String id = Store.id();
            s.db().update(
                            "INSERT INTO companies(id,tenant_id,code,name,legal_name,created_by,updated_by) VALUES(?,?,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            c.code(),
                            name,
                            legal,
                            a.id(),
                            a.id());
            s.db().update(
                            "INSERT INTO company_memberships(tenant_id,company_id,user_id,role,created_by,updated_by) VALUES(?,?,?,'ADMIN',?,?)",
                            a.tenant(),
                            id,
                            a.id(),
                            a.id(),
                            a.id());
            s.audit(
                    a,
                    "COMPANY_CREATED",
                    c.code(),
                    "Company " + c.code() + " (" + name + ") created; " + a.name() + " is its administrator",
                    COMPANY,
                    id,
                    null,
                    Store.values("code", c.code(), "name", name, "legal_name", legal));
            return Map.of("id", id, "code", c.code());
        });
    }

    @Transactional
    public Map<String, Object> update(Actor a, String id, CompanyCommands.Update c, String key) {
        a.allow();
        return s.once(a, key, "company-update:" + id, c, () -> {
            var company = managed(s, a, id);
            String name = c.name().strip();
            require(!name.isEmpty(), "Enter the company name");
            String legal = blank(c.legalName());
            boolean primary = Boolean.TRUE.equals(company.get("primary_company"));
            require(c.active() || !primary, "The primary company holds the workspace's existing data and stays active");
            require(
                    c.active() || !id.equals(Store.company(a)),
                    "Switch to another company before deactivating the one you are working in");
            if (!c.active()) {
                // A user signs in to their home company, so it stays active while it is someone's home.
                long homes = s.db().queryForObject(
                                "SELECT COUNT(*) FROM users WHERE tenant_id=? AND default_company_id=? AND active",
                                Long.class,
                                a.tenant(),
                                id);
                require(
                        homes == 0,
                        homes + " active user" + (homes == 1 ? " signs" : "s sign")
                                + " in to this company as their home company; deactivate "
                                + (homes == 1 ? "that user" : "those users") + " first");
            }
            s.db().update(
                            "UPDATE companies SET name=?,legal_name=?,active=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            name,
                            legal,
                            c.active(),
                            a.id(),
                            a.tenant(),
                            id);
            // Deactivation and reactivation show as the change of "active" in the before/after values.
            s.audit(
                    a,
                    "COMPANY_UPDATED",
                    str(company, "code"),
                    "Company " + company.get("code") + " saved"
                            + (Boolean.TRUE.equals(company.get("active")) == c.active()
                                    ? ""
                                    : c.active() ? "; reactivated" : "; deactivated"),
                    COMPANY,
                    id,
                    Store.values(
                            "name", company.get("name"),
                            "legal_name", company.get("legal_name"),
                            "active", company.get("active")),
                    Store.values("name", name, "legal_name", legal, "active", c.active()));
            return Map.of("id", id, "code", str(company, "code"));
        });
    }

    @Transactional
    public Map<String, Object> grant(Actor a, String id, CompanyCommands.Member c, String key) {
        a.allow();
        return s.once(a, key, "company-member:" + id + ":" + c.userId(), c, () -> {
            var company = managed(s, a, id);
            var user = s.one(
                    "SELECT id,name,email,role,active,warehouse_scoped,default_company_id FROM users WHERE tenant_id=? AND id=?",
                    a.tenant(),
                    c.userId());
            require(Boolean.TRUE.equals(user.get("active")), "Reactivate this user before giving them a membership");
            require(
                    !"ADMIN".equals(c.role()) || !Boolean.TRUE.equals(user.get("warehouse_scoped")),
                    "Set this user's warehouse access to unrestricted before making them an administrator");
            boolean home = id.equals(user.get("default_company_id"));
            require(!home, "This is the user's home company; change their role under Administration → Users");
            var existing = s.list(
                    "SELECT role FROM company_memberships WHERE tenant_id=? AND company_id=? AND user_id=? FOR UPDATE",
                    a.tenant(),
                    id,
                    c.userId());
            String before = existing.isEmpty() ? null : str(existing.getFirst(), "role");
            if (before == null) {
                s.db().update(
                                "INSERT INTO company_memberships(tenant_id,company_id,user_id,role,created_by,updated_by) VALUES(?,?,?,?,?,?)",
                                a.tenant(),
                                id,
                                c.userId(),
                                c.role(),
                                a.id(),
                                a.id());
            } else if (!before.equals(c.role())) {
                if ("ADMIN".equals(before)) requireAnotherAdmin(a, id, c.userId());
                s.db().update(
                                "UPDATE company_memberships SET role=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND company_id=? AND user_id=?",
                                c.role(),
                                a.id(),
                                a.tenant(),
                                id,
                                c.userId());
            }
            String detail = user.get("email") + " is " + c.role() + " in " + company.get("code");
            if (before == null)
                s.audit(
                        a,
                        "MEMBERSHIP_GRANTED",
                        str(company, "code"),
                        detail,
                        MEMBERSHIP,
                        id + ":" + c.userId(),
                        null,
                        Store.values("role", c.role()));
            else
                s.audit(
                        a,
                        "MEMBERSHIP_CHANGED",
                        str(company, "code"),
                        detail,
                        MEMBERSHIP,
                        id + ":" + c.userId(),
                        Store.values("role", before),
                        Store.values("role", c.role()));
            return Map.of("company", id, "userId", c.userId(), "role", c.role());
        });
    }

    @Transactional
    public Map<String, Object> remove(Actor a, String id, String userId, String key) {
        a.allow();
        return s.once(a, key, "company-member-remove:" + id + ":" + userId, Map.of(), () -> {
            var company = managed(s, a, id);
            var m = s.one("""
                    SELECT m.role,u.email,(u.default_company_id=m.company_id) AS home
                    FROM company_memberships m JOIN users u ON u.tenant_id=m.tenant_id AND u.id=m.user_id
                    WHERE m.tenant_id=? AND m.company_id=? AND m.user_id=? FOR UPDATE OF m""", a.tenant(), id, userId);
            require(
                    !Boolean.TRUE.equals(m.get("home")),
                    "A user keeps the membership of their home company; deactivate the user instead");
            if ("ADMIN".equals(m.get("role"))) requireAnotherAdmin(a, id, userId);
            s.db().update(
                            "DELETE FROM company_memberships WHERE tenant_id=? AND company_id=? AND user_id=?",
                            a.tenant(),
                            id,
                            userId);
            s.audit(
                    a,
                    "MEMBERSHIP_REMOVED",
                    str(company, "code"),
                    m.get("email") + " is no longer a member of " + company.get("code"),
                    MEMBERSHIP,
                    id + ":" + userId,
                    Store.values("role", m.get("role")),
                    null);
            return Map.of("company", id, "userId", userId, "removed", true);
        });
    }

    private void requireAnotherAdmin(Actor a, String company, String userId) {
        require(
                !s.list("""
                                SELECT 1 FROM company_memberships m JOIN users u ON u.tenant_id=m.tenant_id AND u.id=m.user_id
                                WHERE m.tenant_id=? AND m.company_id=? AND m.role='ADMIN' AND m.user_id<>? AND u.active""", a.tenant(), company, userId).isEmpty(),
                "A company needs at least one active administrator");
    }

    private static String blank(String v) {
        if (v == null) return null;
        String t = v.strip();
        return t.isEmpty() ? null : t;
    }
}
