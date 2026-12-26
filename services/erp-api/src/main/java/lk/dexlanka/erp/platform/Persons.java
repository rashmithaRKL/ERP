package lk.dexlanka.erp.platform;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Component;

/**
 * MB-2a (V129): a person is the human who signs in (one e-mail, password and authenticator, {@code persons}); each
 * {@code users} row is that person's membership in one workspace. Signing in names a person; the session then works in
 * one membership, which {@link #signInPrincipal} chooses (the person's last workspace while it is still an active
 * member, else the oldest active membership) and the workspace switcher changes ({@link WorkspaceSwitch}).
 *
 * <p>{@code persons} is platform-owned (no row-level security), like {@code platform_operators}: every read here is by
 * the person's own id or sign-in name. A person's memberships span workspaces, so they are listed through V129's
 * reviewed {@code person_memberships} definer function, which returns workspace and user ids only; each membership is
 * then read inside its own workspace's context. Nothing of another workspace leaves this class except the workspace
 * name and the person's own role there.
 */
@Component
public class Persons {
    private final JdbcTemplate db;

    Persons(JdbcTemplate db) {
        this.db = db;
    }

    /** A membership of a person: its workspace, the {@code users} id there and whether it is active. */
    public record Membership(String workspace, String userId, boolean active) {}

    /** The person with this sign-in name ({@link SecurityEvents#account} folding), or {@code null}. */
    public Map<String, Object> byEmail(String account) {
        if (account == null) return null;
        var rows = db.queryForList("SELECT * FROM persons WHERE lower(email)=?", account);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public Map<String, Object> person(String id) {
        var rows = db.queryForList("SELECT * FROM persons WHERE id=?", id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** The person of a signed-in membership (read in the actor's own workspace). */
    public String personOf(Actor a) {
        return TenantContext.call(
                a.tenant(),
                () -> db.queryForObject(
                        "SELECT person_id FROM users WHERE tenant_id=? AND id=?", String.class, a.tenant(), a.id()));
    }

    /** Every membership of the person, active or not, oldest first. */
    public List<Membership> memberships(String person) {
        return db.query(
                "SELECT workspace_id,user_id,active FROM person_memberships(?)",
                (rs, n) -> new Membership(rs.getString(1), rs.getString(2), rs.getBoolean(3)),
                person);
    }

    /**
     * The session principal for a correct password of {@code person}: the membership the person used last, while it
     * and its workspace are active, else the oldest active membership in an active workspace, else the oldest active
     * membership (whose suspended workspace the sign-in then reports). {@link UsernameNotFoundException} when the person
     * has no active membership, answered like an unknown name.
     */
    public ErpUser signInPrincipal(Map<String, Object> person) {
        String id = person.get("id").toString();
        var active = memberships(id).stream().filter(Membership::active).toList();
        if (active.isEmpty()) throw new UsernameNotFoundException("Invalid credentials");
        String last = Objects.toString(person.get("last_workspace_id"), null);
        Membership chosen = null;
        for (var m : active) if (m.workspace().equals(last) && workspaceActive(m.workspace())) chosen = m;
        if (chosen == null)
            chosen = active.stream()
                    .filter(m -> workspaceActive(m.workspace()))
                    .findFirst()
                    .orElse(active.getFirst());
        var principal = principal(chosen.workspace(), chosen.userId(), person);
        if (principal == null) throw new UsernameNotFoundException("Invalid credentials");
        return principal;
    }

    /**
     * The principal of one active membership of the person, read in its workspace, with the person's password hash
     * and the membership's session version; {@code null} when the membership is not active or not the person's.
     */
    public ErpUser principal(String workspace, String userId, Map<String, Object> person) {
        var rows = TenantContext.call(
                workspace,
                () -> db.queryForList(
                        "SELECT id,tenant_id,name,role,default_company_id,session_version,person_id FROM users WHERE tenant_id=? AND id=? AND active",
                        workspace,
                        userId));
        if (rows.isEmpty() || !person.get("id").equals(rows.getFirst().get("person_id"))) return null;
        var u = rows.getFirst();
        return new ErpUser(
                new Actor(
                        u.get("id").toString(),
                        u.get("tenant_id").toString(),
                        person.get("email").toString(),
                        u.get("name").toString(),
                        u.get("role").toString(),
                        // MB-28a: a sign-in starts in the membership's home company.
                        u.get("default_company_id").toString()),
                person.get("password_hash").toString(),
                ((Number) u.get("session_version")).intValue());
    }

    /**
     * The current principal of the signed-in membership {@code a} again (after a password or two-step change), in the
     * same workspace and company; {@link UsernameNotFoundException} when it can no longer sign in.
     */
    public ErpUser reload(Actor a) {
        var person = person(personOf(a));
        var fresh = person == null ? null : principal(a.tenant(), a.id(), person);
        if (fresh == null) throw new UsernameNotFoundException("Invalid credentials");
        if (a.company() == null) return fresh;
        return new ErpUser(fresh.actor().inCompany(a.company(), a.role()), fresh.hash(), fresh.sessionVersion());
    }

    /**
     * The workspaces the person can switch to: every active membership in an active workspace, with the workspace name
     * and the person's role there, oldest membership first; {@code current} marks {@code currentWorkspace}.
     */
    public List<Map<String, Object>> workspaces(String person, String currentWorkspace) {
        var result = new ArrayList<Map<String, Object>>();
        for (var m : memberships(person)) {
            if (!m.active()) continue;
            var tenant = db.queryForList("SELECT name,status,demo FROM tenants WHERE id=?", m.workspace());
            if (tenant.isEmpty() || !"ACTIVE".equals(tenant.getFirst().get("status"))) continue;
            String role = TenantContext.call(
                    m.workspace(),
                    () -> db
                            .queryForList(
                                    "SELECT role FROM users WHERE tenant_id=? AND id=? AND active",
                                    String.class,
                                    m.workspace(),
                                    m.userId())
                            .stream()
                            .findFirst()
                            .orElse(null));
            if (role == null) continue;
            var w = new LinkedHashMap<String, Object>();
            w.put("id", m.workspace());
            w.put("name", tenant.getFirst().get("name"));
            w.put("role", role);
            w.put("current", m.workspace().equals(currentWorkspace));
            result.add(w);
        }
        return result;
    }

    /** A role the person holds in an active membership, and whether that workspace is a demo one. */
    public record Role(String workspace, String role, boolean demoWorkspace) {}

    /** Every role of the person's active memberships: the home role and the roles of the company memberships. */
    public List<Role> roles(String person) {
        var result = new ArrayList<Role>();
        for (var m : memberships(person)) {
            if (!m.active()) continue;
            boolean demo = Boolean.TRUE.equals(
                    db.queryForList("SELECT demo FROM tenants WHERE id=?", Boolean.class, m.workspace()).stream()
                            .findFirst()
                            .orElse(false));
            TenantContext.run(m.workspace(), () -> {
                for (String role :
                        db.queryForList("""
                        SELECT role FROM users WHERE tenant_id=? AND id=?
                        UNION SELECT role FROM company_memberships WHERE tenant_id=? AND user_id=?""", String.class, m.workspace(), m.userId(), m.workspace(), m.userId()))
                    result.add(new Role(m.workspace(), role, demo));
            });
        }
        return result;
    }

    /**
     * Expand-and-contract (V129): copies the person's credentials into the deprecated columns of every membership
     * ({@code users.password_hash}, {@code must_change_password}, {@code password_changed_at}, {@code mfa_*}), each in
     * its own workspace's context, so code that still reads them (and V42's first-admin claim trigger) sees the
     * person's state until the contract step drops them. Called after every write of a person's credentials.
     */
    public void sync(String person) {
        var p = person(person);
        if (p == null) return;
        for (var m : memberships(person))
            TenantContext.run(
                    m.workspace(),
                    () -> db.update(
                            """
                            UPDATE users SET password_hash=?,must_change_password=?,password_changed_at=?,mfa_secret=?,
                                mfa_enabled_at=?,mfa_last_step=?
                            WHERE tenant_id=? AND id=? AND person_id=?
                              AND (password_hash,must_change_password,password_changed_at,mfa_secret,mfa_enabled_at,
                                   mfa_last_step)
                                  IS DISTINCT FROM (?::text,?::boolean,?::timestamptz,?::text,?::timestamptz,?::bigint)""",
                            p.get("password_hash"),
                            p.get("must_change_password"),
                            p.get("password_changed_at"),
                            p.get("mfa_secret"),
                            p.get("mfa_enabled_at"),
                            p.get("mfa_last_step"),
                            m.workspace(),
                            m.userId(),
                            person,
                            p.get("password_hash"),
                            p.get("must_change_password"),
                            p.get("password_changed_at"),
                            p.get("mfa_secret"),
                            p.get("mfa_enabled_at"),
                            p.get("mfa_last_step")));
    }

    /** The person's last workspace and sign-in time (a completed sign-in or a workspace switch). */
    public void used(String person, String workspace, boolean signIn) {
        db.update(
                signIn
                        ? "UPDATE persons SET last_workspace_id=?,last_sign_in_at=now() WHERE id=?"
                        : "UPDATE persons SET last_workspace_id=? WHERE id=?",
                workspace,
                person);
    }

    private boolean workspaceActive(String workspace) {
        return "ACTIVE"
                .equals(db.queryForList("SELECT status FROM tenants WHERE id=?", String.class, workspace).stream()
                        .findFirst()
                        .orElse(null));
    }
}
