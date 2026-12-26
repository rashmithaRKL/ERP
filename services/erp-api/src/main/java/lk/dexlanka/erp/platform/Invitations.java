package lk.dexlanka.erp.platform;

import static lk.dexlanka.erp.platform.Store.require;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lk.dexlanka.erp.notifications.AccountMail;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * MB-2b (V129): an administrator invites an e-mail address into the workspace with a role and a home company; the
 * invitee accepts once, before the link expires (7 days).
 *
 * <ul>
 *   <li>The link (256 random bits; only the SHA-256 in {@code user_invitations}) goes to the address through the
 *       workspace's e-mail channel ({@link AccountMail}; the Test inbox in development). When it cannot be e-mailed
 *       (no {@code app.public-url}, or no e-mail provider), the administrator receives the link once, to hand over: the
 *       MB-0g operator fallback, now for workspace administrators too. The link never enters the idempotency store.
 *   <li>Accepting as a new person: choose a name and password; the membership and the person are created and the
 *       browser is signed in (an e-mailed link also confirms the address). Accepting as an existing person: sign in as
 *       the invited address first; the new membership uses the person's password and authenticator, and the session
 *       moves to the new workspace. A link can never add a membership for another address or another workspace: the
 *       token names one invitation, read only in its own workspace ({@code workspace_of_invitation_token}).
 *   <li>Unusable links (unknown, used, revoked, expired) answer one 400 shape and count against the client address
 *       ({@link ActivationAttemptLimit}).
 * </ul>
 */
@Service
public class Invitations {
    static final Duration TTL = Duration.ofDays(7);
    static final String SIGN_IN_REQUIRED = "SIGN_IN_REQUIRED";

    /** An administrator's invitation: the address, an optional display name, the role and the home company. */
    public record Invite(
            @NotBlank @Email @Size(max = 320) String email,
            @Size(max = 160) String name,

            @NotBlank
            @Pattern(regexp = "ADMIN|PLANNER|WAREHOUSE|OPERATOR|QUALITY|SALES|VIEWER|MAINTENANCE|FINANCE|HR|CASHIER")
            String role,

            @Size(max = 64) String company) {}

    private final Store s;
    private final Persons persons;
    private final PersonLinks links;
    private final AccountMail mail;
    private final WorkspaceLookup workspaces;
    private final SignInSessions sessions;
    private final SecurityEvents events;
    private final ActivationAttemptLimit limit;
    private final org.springframework.security.crypto.password.PasswordEncoder passwords;
    private final TransactionTemplate tx;

    Invitations(
            Store s,
            Persons persons,
            PersonLinks links,
            AccountMail mail,
            WorkspaceLookup workspaces,
            SignInSessions sessions,
            SecurityEvents events,
            ActivationAttemptLimit limit,
            org.springframework.security.crypto.password.PasswordEncoder passwords,
            PlatformTransactionManager transactions) {
        this.s = s;
        this.persons = persons;
        this.links = links;
        this.mail = mail;
        this.workspaces = workspaces;
        this.sessions = sessions;
        this.events = events;
        this.limit = limit;
        this.passwords = passwords;
        this.tx = new TransactionTemplate(transactions);
    }

    // ------------------------------------------------------------------ administrator

    /** ADMIN. The stored answer, plus {@code link} (a path, once) when the link could not be e-mailed. */
    @Transactional
    public Map<String, Object> invite(Actor a, Invite c, String key) {
        a.allow();
        var issued = new String[1];
        var stored = s.once(a, key, "invitation", c, () -> create(a, c, issued));
        return withLink(stored, issued[0]);
    }

    @Transactional
    public Map<String, Object> resend(Actor a, String id, String key) {
        a.allow();
        var issued = new String[1];
        var stored = s.once(a, key, "invitation-resend:" + id, Map.of(), () -> {
            var row = s.one("SELECT * FROM user_invitations WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            require(row.get("accepted_at") == null, "This invitation was already accepted");
            return create(
                    a,
                    new Invite(
                            row.get("email").toString(),
                            (String) row.get("name"),
                            row.get("role").toString(),
                            row.get("default_company_id").toString()),
                    issued);
        });
        return withLink(stored, issued[0]);
    }

    @Transactional
    public Map<String, Object> revoke(Actor a, String id, String key) {
        a.allow();
        return s.once(a, key, "invitation-revoke:" + id, Map.of(), () -> {
            var row = s.one("SELECT * FROM user_invitations WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            require(
                    row.get("accepted_at") == null && row.get("revoked_at") == null,
                    "This invitation is no longer open");
            s.db().update("UPDATE user_invitations SET revoked_at=now() WHERE tenant_id=? AND id=?", a.tenant(), id);
            s.audit(
                    a,
                    "USER_INVITATION_REVOKED",
                    row.get("email").toString(),
                    "The link no longer works",
                    "USER_INVITATION",
                    id);
            return view(a, id);
        });
    }

    /** ADMIN. The workspace's invitations, newest first, with their state. */
    public List<Map<String, Object>> list(Actor a) {
        a.allow();
        return s.list(VIEW + " WHERE i.tenant_id=? ORDER BY i.created_at DESC,i.id LIMIT 200", a.tenant());
    }

    private static final String VIEW = """
            SELECT i.id,i.email,i.name,i.role,i.default_company_id AS company_id,c.code AS company_code,c.name AS company_name,i.delivery,
                   i.created_at,i.expires_at,i.accepted_at,i.revoked_at,u.name AS invited_by,
                   CASE WHEN i.accepted_at IS NOT NULL THEN 'ACCEPTED' WHEN i.revoked_at IS NOT NULL THEN 'REVOKED'
                        WHEN i.expires_at<=now() THEN 'EXPIRED' ELSE 'OPEN' END AS status
            FROM user_invitations i
            JOIN companies c ON c.tenant_id=i.tenant_id AND c.id=i.default_company_id
            JOIN users u ON u.tenant_id=i.tenant_id AND u.id=i.invited_by""";

    private Map<String, Object> view(Actor a, String id) {
        return new LinkedHashMap<>(s.one(VIEW + " WHERE i.tenant_id=? AND i.id=?", a.tenant(), id));
    }

    private Map<String, Object> create(Actor a, Invite c, String[] issued) {
        String email = SecurityEvents.account(c.email());
        require(email != null && email.matches("[^@\\s]+@[^@\\s]+"), "Enter a valid e-mail address");
        require(
                s.list("SELECT 1 FROM platform_operators WHERE lower(email)=?", email)
                        .isEmpty(),
                "This e-mail address belongs to a platform operator; use another address");
        var members = s.list("SELECT active FROM users WHERE tenant_id=? AND lower(email)=?", a.tenant(), email);
        require(
                members.isEmpty(),
                members.isEmpty() || Boolean.TRUE.equals(members.getFirst().get("active"))
                        ? "This person is already a member of this workspace"
                        : "This person has a deactivated account in this workspace; reactivate it instead");
        String company = c.company() == null || c.company().isBlank() ? Store.company(a) : c.company();
        require(
                !s.list("SELECT 1 FROM companies WHERE tenant_id=? AND id=? AND active", a.tenant(), company)
                        .isEmpty(),
                "Choose an active company");
        s.db().update(
                        "UPDATE user_invitations SET revoked_at=now() WHERE tenant_id=? AND lower(email)=? AND accepted_at IS NULL AND revoked_at IS NULL",
                        a.tenant(),
                        email);
        String token = PersonLinks.token();
        String id = Store.id();
        Instant expires = Instant.now().plus(TTL);
        String name = c.name() == null || c.name().isBlank() ? null : c.name().strip();
        String link = links.absolute("/invite#token=" + token);
        boolean emailed = false;
        if (link != null) {
            String workspace = s.one("SELECT name FROM tenants WHERE id=?", a.tenant())
                    .get("name")
                    .toString();
            var queued = mail.invitation(
                    a.tenant(), email, name == null ? "" : name, a.name(), workspace, link, expires, "invite:" + id);
            emailed = "QUEUED".equals(queued.get("status"));
        }
        s.db().update(
                        """
                        INSERT INTO user_invitations(id,tenant_id,email,name,role,default_company_id,token_hash,delivery,invited_by,
                            created_at,expires_at)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
                        id,
                        a.tenant(),
                        email,
                        name,
                        c.role(),
                        company,
                        Store.sha256(token),
                        emailed ? "EMAIL" : "LINK",
                        a.id(),
                        Timestamp.from(Instant.now()),
                        Timestamp.from(expires));
        s.audit(
                a,
                "USER_INVITED",
                email,
                "Role " + c.role() + "; "
                        + (emailed ? "invitation e-mailed" : "link handed to the administrator (e-mail not set up)")
                        + "; expires in " + TTL.toDays() + " days",
                "USER_INVITATION",
                id);
        if (!emailed) issued[0] = "/invite#token=" + token;
        var out = view(a, id);
        out.put("delivery", emailed ? "EMAIL" : "LINK");
        return out;
    }

    private static Map<String, Object> withLink(Map<String, Object> stored, String link) {
        var out = new LinkedHashMap<>(stored);
        if (link != null) out.put("link", link);
        return out;
    }

    // ------------------------------------------------------------------ invitee

    private record Found(String workspace, Map<String, Object> row) {}

    private Found find(String token, boolean lock) {
        String hash = PersonLinks.hash(token);
        String workspace = hash == null ? null : workspaces.ofInvitationToken(hash);
        if (workspace == null) return null;
        var rows = TenantContext.call(workspace, () -> s.list("""
                        SELECT i.*,t.name AS workspace_name,t.status AS workspace_status FROM user_invitations i
                        JOIN tenants t ON t.id=i.tenant_id
                        WHERE i.token_hash=? AND i.accepted_at IS NULL AND i.revoked_at IS NULL AND i.expires_at>now()""" + (lock ? " FOR UPDATE OF i" : ""), hash));
        if (rows.isEmpty() || !"ACTIVE".equals(rows.getFirst().get("workspace_status"))) return null;
        return new Found(workspace, rows.getFirst());
    }

    /** What the invitation page shows: workspace, address, role, and whether the address already has a sign-in. */
    public Map<String, Object> check(String token, Authentication auth, HttpServletRequest req) {
        var found = tx.execute(status -> find(token, false));
        if (found == null) throw refuse(req);
        var r = found.row();
        var person = persons.byEmail(r.get("email").toString());
        var out = new LinkedHashMap<String, Object>();
        out.put("workspaceName", r.get("workspace_name"));
        out.put("email", r.get("email"));
        out.put("name", r.get("name"));
        out.put("role", r.get("role"));
        out.put("expiresAt", ((Timestamp) r.get("expires_at")).toInstant().toString());
        out.put("existingAccount", person != null);
        out.put(
                "signedInAsInvitee",
                person != null && signedInAs(auth, req, person.get("id").toString()));
        return out;
    }

    /** Fully signed in as {@code person}: the password and, when due, the two-step code. */
    private boolean signedInAs(Authentication auth, HttpServletRequest req, String person) {
        var session = req.getSession(false);
        if (session != null && session.getAttribute(MfaService.PENDING) != null) return false;
        return auth != null && auth.getPrincipal() instanceof ErpUser u && person.equals(persons.personOf(u.actor()));
    }

    private record Accepted(ErpUser principal, String person, boolean existing) {}

    /** Accepts the invitation (see the class comment) and signs the browser in to the new membership. */
    public Map<String, Object> accept(
            AccountCommands.AcceptInvitation c, Authentication auth, HttpServletRequest req, HttpServletResponse res) {
        var accepted = tx.execute(status -> {
            var found = find(c.token(), true);
            if (found == null) return null;
            String workspace = found.workspace();
            return TenantContext.call(workspace, () -> acceptIn(found, c, auth, req));
        });
        if (accepted == null) throw refuse(req);
        var principal = accepted.principal();
        if (accepted.existing()) {
            AuthController.signIn(principal, req, res);
            sessions.moved(req.getSession(), principal);
            persons.used(accepted.person(), principal.actor().tenant(), false);
            // The request started in the old workspace's company; the audit row belongs to the new one.
            String company = CompanyContext.current();
            CompanyContext.set(principal.actor().company());
            try {
                tx.executeWithoutResult(status -> audit(
                        principal, principal.actor().email(), principal.actor().role(), true));
            } finally {
                CompanyContext.set(company);
            }
        } else {
            var previous = req.getSession(false);
            if (previous != null) {
                // Another sign-in of this browser ends here; none of its session carries into the new person's.
                sessions.end(previous, "SIGNED_OUT");
                previous.invalidate();
            }
            AuthController.signIn(principal, req, res);
            var session = req.getSession();
            session.removeAttribute(MfaService.PENDING);
            session.setAttribute(MfaService.PASSWORD_SESSION, true);
            sessions.begin(req, principal, "INVITATION", c.timeZone());
            persons.used(accepted.person(), principal.actor().tenant(), true);
        }
        events.record(
                SecurityEvents.INVITATION_ACCEPTED,
                principal.actor(),
                accepted.existing() ? "Joined with an existing sign-in" : "New account from an invitation",
                req);
        var out = new LinkedHashMap<String, Object>();
        out.put("status", "ACCEPTED");
        out.put("workspace", principal.actor().tenant());
        out.put("role", principal.actor().role());
        return out;
    }

    private Accepted acceptIn(
            Found found, AccountCommands.AcceptInvitation c, Authentication auth, HttpServletRequest req) {
        var r = found.row();
        String workspace = found.workspace();
        String email = r.get("email").toString();
        String role = r.get("role").toString();
        String company = r.get("default_company_id").toString();
        String userId = Store.id();
        var person = persons.byEmail(email);
        boolean existing = person != null;
        String personId;
        if (existing) {
            personId = person.get("id").toString();
            if (!signedInAs(auth, req, personId)) {
                var problem = ProblemDetail.forStatusAndDetail(
                        HttpStatus.CONFLICT,
                        "This address already has a sign-in. Sign in as " + email
                                + ", then open the invitation link again.");
                problem.setProperty("code", SIGN_IN_REQUIRED);
                throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
            }
            require(
                    persons.memberships(personId).stream()
                            .noneMatch(m -> m.workspace().equals(workspace)),
                    "You are already a member of this workspace");
            String name = r.get("name") == null
                    ? person.get("name").toString()
                    : r.get("name").toString();
            s.db().update(
                            """
                            INSERT INTO users(id,tenant_id,email,name,password_hash,role,default_company_id,person_id)
                            VALUES(?,?,?,?,?,?,?,?)""",
                            userId,
                            workspace,
                            person.get("email"),
                            name,
                            person.get("password_hash"),
                            role,
                            company,
                            personId);
        } else {
            String name = c.name() == null || c.name().isBlank()
                    ? Objects.toString(r.get("name"), "")
                    : c.name().strip();
            require(!name.isBlank(), "Enter your name");
            require(c.password() != null, "Choose a password");
            Passwords.requireAcceptable(c.password(), email);
            s.db().update("""
                            INSERT INTO users(id,tenant_id,email,name,password_hash,role,default_company_id)
                            VALUES(?,?,?,?,?,?,?)""", userId, workspace, email, name, passwords.encode(c.password()), role, company);
            personId = s.one("SELECT person_id FROM users WHERE tenant_id=? AND id=?", workspace, userId)
                    .get("person_id")
                    .toString();
            // An e-mailed link reached the address; a handed-over one proves nothing about it.
            if ("EMAIL".equals(r.get("delivery")))
                s.db().update("UPDATE persons SET email_verified_at=now() WHERE id=?", personId);
        }
        s.db().update(
                        "UPDATE user_invitations SET accepted_at=now(),accepted_user_id=? WHERE tenant_id=? AND id=?",
                        userId,
                        workspace,
                        r.get("id"));
        var principal = persons.principal(workspace, userId, persons.person(personId));
        // A signed-in person still acts in their old workspace here: audited once the session has moved (accept()).
        if (!existing) audit(principal, email, role, false);
        return new Accepted(principal, personId, existing);
    }

    private void audit(ErpUser principal, String email, String role, boolean existing) {
        s.audit(
                principal.actor(),
                "USER_INVITATION_ACCEPTED",
                email,
                "Joined as " + role + (existing ? " with an existing sign-in" : ""),
                "USER",
                principal.actor().id());
    }

    private RuntimeException refuse(HttpServletRequest req) {
        var left = limit.blockedFor(req);
        if (!left.isZero()) return limit.refusal(left);
        events.record(
                SecurityEvents.INVITATION_FAILED,
                SecurityEvents.Owner.UNKNOWN,
                AccountActivation.LINK_ACCOUNT,
                "Unknown, used, revoked or expired invitation link",
                req);
        limit.failed(req);
        return PersonLinks.invalid();
    }

    // ------------------------------------------------------------------ routes

    @RestController
    static class AdminController {
        private final Invitations invitations;

        AdminController(Invitations invitations) {
            this.invitations = invitations;
        }

        @GetMapping("/api/admin/invitations")
        List<Map<String, Object>> list(Authentication a) {
            return invitations.list(Actor.of(a));
        }

        @PostMapping("/api/admin/invitations")
        Map<String, Object> invite(
                Authentication a, @Valid @RequestBody Invite c, @RequestHeader("Idempotency-Key") String k) {
            return invitations.invite(Actor.of(a), c, k);
        }

        @PostMapping("/api/admin/invitations/{id}/resend")
        Map<String, Object> resend(
                Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
            return invitations.resend(Actor.of(a), id, k);
        }

        @PostMapping("/api/admin/invitations/{id}/revoke")
        Map<String, Object> revoke(
                Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
            return invitations.revoke(Actor.of(a), id, k);
        }
    }

    @RestController
    static class InviteeController {
        private final Invitations invitations;

        InviteeController(Invitations invitations) {
            this.invitations = invitations;
        }

        @WarehouseScopedRoute
        @PostMapping("/api/auth/invitation/check")
        Map<String, Object> check(
                @RequestBody AccountCommands.LinkToken c, Authentication auth, HttpServletRequest req) {
            return invitations.check(c.token(), auth, req);
        }

        @WarehouseScopedRoute
        @PostMapping("/api/auth/invitation/accept")
        Map<String, Object> accept(
                @Valid @RequestBody AccountCommands.AcceptInvitation c,
                Authentication auth,
                HttpServletRequest req,
                HttpServletResponse res) {
            return invitations.accept(c, auth, req, res);
        }
    }
}
