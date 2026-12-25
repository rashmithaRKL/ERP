package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import lk.dexlanka.erp.notifications.AccountMail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * MB-2b (V129): self-service password reset and e-mail verification of a person.
 *
 * <ul>
 *   <li>{@code POST /api/auth/password-reset/request}: always 202 with the same body and no sooner than {@code
 *       app.security.recovery.response-floor}, whether or not the address has an account (no enumeration by answer or
 *       timing). For a person with an active membership in an active workspace, a link (30 minutes, single use, SHA-256
 *       at rest) goes out through that workspace's e-mail channel ({@link AccountMail}; the Test inbox in development),
 *       replacing the person's earlier open links. At most {@value #PER_HOUR} links per person per hour; the address
 *       limit is {@link ActivationRateLimit}'s.
 *   <li>{@code POST /api/auth/password-reset/check} and {@code POST /api/auth/password-reset}: a usable link sets a new
 *       password for every workspace of the person, ends every session of the person, revokes the person's other reset
 *       links and every open activation link of their memberships, and confirms the e-mail address (the link reached
 *       it). Two-step sign-in stays on. Unusable links answer one 400 shape and count against the address ({@link
 *       ActivationAttemptLimit}).
 *   <li>{@code POST /api/auth/email-verification/send} (signed in) and {@code POST /api/auth/email-verification}: a
 *       24-hour link that confirms the person's address.
 * </ul>
 */
@Service
public class PasswordRecovery {
    static final int PER_HOUR = 3;
    static final Duration RESET_TTL = Duration.ofMinutes(30);
    static final Duration VERIFY_TTL = Duration.ofHours(24);
    static final String RESET = "PASSWORD_RESET";
    static final String VERIFY = "EMAIL_VERIFICATION";

    private static final Logger log = LoggerFactory.getLogger(PasswordRecovery.class);

    private final Store s;
    private final Persons persons;
    private final PersonLinks links;
    private final AccountMail mail;
    private final SignInSessions sessions;
    private final SecurityEvents events;
    private final ActivationAttemptLimit limit;
    private final PasswordEncoder passwords;
    private final TransactionTemplate tx;

    PasswordRecovery(
            Store s,
            Persons persons,
            PersonLinks links,
            AccountMail mail,
            SignInSessions sessions,
            SecurityEvents events,
            ActivationAttemptLimit limit,
            PasswordEncoder passwords,
            PlatformTransactionManager transactions) {
        this.s = s;
        this.persons = persons;
        this.links = links;
        this.mail = mail;
        this.sessions = sessions;
        this.events = events;
        this.limit = limit;
        this.passwords = passwords;
        this.tx = new TransactionTemplate(transactions);
    }

    /** The membership a person's e-mail goes out through: their last workspace while usable, else the oldest. */
    private Persons.Membership channel(Map<String, Object> person) {
        var usable = persons.memberships(person.get("id").toString()).stream()
                .filter(Persons.Membership::active)
                .filter(m -> "ACTIVE"
                        .equals(s
                                .db()
                                .queryForList("SELECT status FROM tenants WHERE id=?", String.class, m.workspace())
                                .stream()
                                .findFirst()
                                .orElse(null)))
                .toList();
        if (usable.isEmpty()) return null;
        String last = Objects.toString(person.get("last_workspace_id"), "");
        return usable.stream()
                .filter(m -> m.workspace().equals(last))
                .findFirst()
                .orElse(usable.getFirst());
    }

    private Actor actor(Persons.Membership m, Map<String, Object> person) {
        return TenantContext.call(m.workspace(), () -> {
            var u = s.one("SELECT id,name,role FROM users WHERE tenant_id=? AND id=?", m.workspace(), m.userId());
            return new Actor(
                    m.userId(),
                    m.workspace(),
                    person.get("email").toString(),
                    u.get("name").toString(),
                    u.get("role").toString());
        });
    }

    /** Sends a reset link when the address names a person who can sign in; nothing otherwise. Never says which. */
    public void request(String entered, HttpServletRequest req) {
        String email = SecurityEvents.account(entered);
        var person = email == null ? null : persons.byEmail(email);
        if (person == null) return;
        var m = channel(person);
        if (m == null) return;
        String id = person.get("id").toString();
        if (links.recent(id, RESET, Duration.ofHours(1)) >= PER_HOUR) return;
        if (!links.hasPublicUrl()) {
            log.warn("A password reset was requested but app.public-url is not set, so no link can be e-mailed");
            return;
        }
        var actor = actor(m, person);
        TenantContext.run(
                m.workspace(),
                () -> tx.executeWithoutResult(status -> {
                    links.revokeOpen(id, RESET);
                    String token = links.issue(
                            id, RESET, email, m.workspace(), RequestCorrelation.clientAddress(req), RESET_TTL);
                    String workspace = s.one("SELECT name FROM tenants WHERE id=?", m.workspace())
                            .get("name")
                            .toString();
                    mail.passwordReset(
                            m.workspace(),
                            person.get("email").toString(),
                            actor.name(),
                            workspace,
                            links.absolute("/reset-password#token=" + token),
                            java.time.Instant.now().plus(RESET_TTL),
                            "reset:" + Store.sha256(token));
                }));
        events.record(SecurityEvents.PASSWORD_RESET_REQUESTED, actor, "Reset link e-mailed", req);
    }

    /** {@code {email, expiresAt}} of a usable reset link; 400 {@code LINK_INVALID} otherwise. */
    public Map<String, Object> check(String token, String purpose, HttpServletRequest req) {
        var row = tx.execute(status -> links.usable(token, purpose));
        if (row == null) throw refuse(purpose, req);
        var out = new LinkedHashMap<String, Object>();
        out.put("email", row.get("email"));
        out.put(
                "expiresAt",
                ((java.sql.Timestamp) row.get("expires_at")).toInstant().toString());
        return out;
    }

    /** Sets the person's new password with a usable reset link (see the class comment). */
    public void reset(String token, String password, HttpServletRequest req) {
        var done = tx.execute(status -> {
            var row = links.usable(token, RESET);
            if (row == null) return null;
            String id = row.get("person_id").toString();
            var person = s.one("SELECT * FROM persons WHERE id=? FOR UPDATE", id);
            Passwords.requireAcceptable(password, person.get("email").toString());
            s.db().update("""
                            UPDATE persons SET password_hash=?,must_change_password=false,password_changed_at=now(),
                                email_verified_at=COALESCE(email_verified_at,now()),updated_at=now()
                            WHERE id=?""", passwords.encode(password), id);
            links.used(row.get("id").toString());
            links.revokeOpen(id, RESET);
            persons.sync(id);
            for (var m : persons.memberships(id))
                TenantContext.run(m.workspace(), () -> {
                    s.db().update(
                                    "UPDATE users SET session_version=session_version+1,updated_at=now() WHERE tenant_id=? AND id=?",
                                    m.workspace(),
                                    m.userId());
                    s.db().update(
                                    "UPDATE account_activation_tokens SET revoked_at=now() WHERE tenant_id=? AND user_id=? AND used_at IS NULL AND revoked_at IS NULL",
                                    m.workspace(),
                                    m.userId());
                });
            int ended = sessions.revokeOthers(id, null, "PASSWORD_RESET");
            var m = channel(person);
            if (m != null) {
                var actor = actor(m, person);
                TenantContext.run(
                        m.workspace(),
                        () -> s.audit(
                                actor,
                                "PASSWORD_CHANGED",
                                actor.email(),
                                "Reset by the account holder with an e-mailed link; every session signed out (" + ended
                                        + ")"));
                return actor;
            }
            return new Actor(id, null, person.get("email").toString(), "", "");
        });
        if (done == null) throw refuse(RESET, req);
        if (done.tenant() != null)
            events.record(SecurityEvents.PASSWORD_RESET_SUCCEEDED, done, "New password set with a reset link", req);
    }

    /** Sends the signed-in person a link that confirms their address (at most {@value #PER_HOUR} an hour). */
    public Map<String, Object> sendVerification(Actor a, HttpServletRequest req) {
        String id = persons.personOf(a);
        var person = persons.person(id);
        if (person.get("email_verified_at") != null)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Your e-mail address is already confirmed");
        if (links.recent(id, VERIFY, Duration.ofHours(1)) >= PER_HOUR)
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS, "A confirmation link was sent recently. Check your inbox.");
        if (!links.hasPublicUrl())
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "E-mail links are not set up on this server (app.public-url)");
        return tx.execute(status -> {
            links.revokeOpen(id, VERIFY);
            String token =
                    links.issue(id, VERIFY, a.email(), a.tenant(), RequestCorrelation.clientAddress(req), VERIFY_TTL);
            String workspace = s.one("SELECT name FROM tenants WHERE id=?", a.tenant())
                    .get("name")
                    .toString();
            var queued = mail.emailVerification(
                    a.tenant(),
                    a.email(),
                    a.name(),
                    workspace,
                    links.absolute("/verify-email#token=" + token),
                    java.time.Instant.now().plus(VERIFY_TTL),
                    "verify:" + Store.sha256(token));
            var out = new LinkedHashMap<String, Object>();
            out.put("status", queued.get("status"));
            return out;
        });
    }

    /** Confirms the person's address with a usable verification link. */
    public void verify(String token, HttpServletRequest req) {
        var done = tx.execute(status -> {
            var row = links.usable(token, VERIFY);
            if (row == null) return null;
            String id = row.get("person_id").toString();
            var person = s.one("SELECT * FROM persons WHERE id=? FOR UPDATE", id);
            if (!person.get("email")
                    .toString()
                    .equalsIgnoreCase(row.get("email").toString())) return null;
            s.db().update(
                            "UPDATE persons SET email_verified_at=COALESCE(email_verified_at,now()),updated_at=now() WHERE id=?",
                            id);
            links.used(row.get("id").toString());
            var m = channel(person);
            return m == null ? new Actor(id, null, person.get("email").toString(), "", "") : actor(m, person);
        });
        if (done == null) throw refuse(VERIFY, req);
        if (done.tenant() != null) events.record(SecurityEvents.EMAIL_VERIFIED, done, "E-mail address confirmed", req);
    }

    /** One answer for every unusable link; the address's failures are counted (429 once over the limit). */
    private RuntimeException refuse(String purpose, HttpServletRequest req) {
        var left = limit.blockedFor(req);
        if (!left.isZero()) return limit.refusal(left);
        if (RESET.equals(purpose))
            events.record(
                    SecurityEvents.PASSWORD_RESET_FAILED,
                    SecurityEvents.Owner.UNKNOWN,
                    AccountActivation.LINK_ACCOUNT,
                    "Unknown, used, revoked or expired password reset link",
                    req);
        limit.failed(req);
        return PersonLinks.invalid();
    }

    @RestController
    static class Controller {
        private final PasswordRecovery recovery;
        private final long floorMillis;

        Controller(PasswordRecovery recovery, @Value("${app.security.recovery.response-floor:400ms}") Duration floor) {
            this.recovery = recovery;
            this.floorMillis = floor.toMillis();
        }

        /** The same 202 for every address, no sooner than the floor (no enumeration by answer or timing). */
        @PostMapping("/api/auth/password-reset/request")
        ResponseEntity<Map<String, Object>> request(
                @Valid @RequestBody AccountCommands.PasswordResetRequest c, HttpServletRequest req) {
            long start = System.nanoTime();
            try {
                recovery.request(c.email(), req);
            } catch (RuntimeException e) {
                log.warn("A password reset request could not be completed", e);
            }
            long left = floorMillis - (System.nanoTime() - start) / 1_000_000;
            if (left > 0)
                try {
                    Thread.sleep(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            return ResponseEntity.status(HttpStatus.ACCEPTED)
                    .body(Map.of(
                            "status",
                            "REQUESTED",
                            "message",
                            "If this address has an account, a link to reset the password is on its way."));
        }

        @PostMapping("/api/auth/password-reset/check")
        Map<String, Object> check(@RequestBody AccountCommands.LinkToken c, HttpServletRequest req) {
            return recovery.check(c.token(), RESET, req);
        }

        @PostMapping("/api/auth/password-reset")
        Map<String, Object> reset(@Valid @RequestBody AccountCommands.PasswordReset c, HttpServletRequest req) {
            recovery.reset(c.token(), c.password(), req);
            return Map.of("status", "RESET");
        }

        @WarehouseScopedRoute
        @PostMapping("/api/auth/email-verification/send")
        Map<String, Object> send(Authentication auth, HttpServletRequest req) {
            return recovery.sendVerification(Actor.of(auth), req);
        }

        @PostMapping("/api/auth/email-verification")
        Map<String, Object> verify(@RequestBody AccountCommands.LinkToken c, HttpServletRequest req) {
            recovery.verify(c.token(), req);
            return Map.of("status", "VERIFIED");
        }
    }
}
