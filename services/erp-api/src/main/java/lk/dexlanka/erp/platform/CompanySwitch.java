package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * MB-28a: {@code POST /api/auth/company} switches the signed-in session to another company the user is a member of,
 * without signing in again. The session principal is replaced (new session id, same session version) with the actor of
 * that membership: its role and company apply from the next request on, and the switch is audited in the new company.
 * A company the user is not an active member of answers 404, like a record of another organization.
 */
@Service
public class CompanySwitch {
    private final Store s;

    CompanySwitch(Store s) {
        this.s = s;
    }

    /** The user's memberships in active companies: id, code, name and the role held there, by code. */
    public static List<Map<String, Object>> memberships(Store s, Actor a) {
        return s.list("""
                SELECT c.id,c.code,c.name,m.role,(c.id=c.tenant_id) AS primary_company
                FROM company_memberships m JOIN companies c ON c.tenant_id=m.tenant_id AND c.id=m.company_id
                WHERE m.tenant_id=? AND m.user_id=? AND c.active
                ORDER BY (c.id=c.tenant_id) DESC,c.code""", a.tenant(), a.id());
    }

    /** Checks the membership, audits the switch in the target company and returns the actor of that membership. */
    @Transactional
    public Actor switchTo(Actor a, String company) {
        var m = s.one("""
                SELECT c.id,c.code,c.name,m.role FROM company_memberships m
                JOIN companies c ON c.tenant_id=m.tenant_id AND c.id=m.company_id
                WHERE m.tenant_id=? AND m.user_id=? AND m.company_id=? AND c.active""", a.tenant(), a.id(), company);
        var next = a.inCompany(company, m.get("role").toString());
        s.lock(next);
        String from =
                s.list("SELECT code FROM companies WHERE tenant_id=? AND id=?", a.tenant(), Store.company(a)).stream()
                        .map(r -> r.get("code").toString())
                        .findFirst()
                        .orElse("?");
        s.audit(
                next,
                "COMPANY_SWITCHED",
                m.get("code").toString(),
                "Switched from " + from + " to " + m.get("code") + " (" + m.get("name") + ") as " + m.get("role"),
                "COMPANY",
                company);
        return next;
    }

    @RestController
    static class Controller {
        private final CompanySwitch companies;

        Controller(CompanySwitch companies) {
            this.companies = companies;
        }

        @PostMapping("/api/auth/company")
        Map<String, Object> switchCompany(
                Authentication auth,
                @Valid @RequestBody AccountCommands.SwitchCompany c,
                HttpServletRequest req,
                HttpServletResponse res) {
            var a = Actor.of(auth);
            var user = (ErpUser) auth.getPrincipal();
            var next = companies.switchTo(a, c.company());
            AuthController.signIn(new ErpUser(next, user.hash(), user.sessionVersion()), req, res);
            var out = new LinkedHashMap<String, Object>();
            out.put("company", next.company());
            out.put("role", next.role());
            return out;
        }
    }
}
