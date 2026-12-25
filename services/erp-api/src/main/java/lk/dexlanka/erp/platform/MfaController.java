package lk.dexlanka.erp.platform;

import static lk.dexlanka.erp.platform.Store.require;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * {@code /api/auth/mfa/*} (V17): the signed-in user's two-step sign-in. See {@link MfaService}. V42: the same routes
 * serve platform operators through {@link OperatorMfaService}; finishing the set-up or the code step marks the operator
 * session verified ({@link OperatorMfaService#VERIFIED}), and operators cannot turn two-step sign-in off. EP-1b: the
 * code step records {@code MFA_FAILED} or {@code SIGN_IN_SUCCEEDED} security events ({@link SecurityEvents}). V114: an
 * operator's finished code step or set-up makes this the operator's only session and counts as a step-up ({@link
 * OperatorSessions#complete}); an operator's recovery-code regeneration needs a current step-up ({@link
 * OperatorStepUp}).
 */
@RestController
@RequestMapping("/api/auth/mfa")
class MfaController {
    private final MfaService mfa;
    private final OperatorMfaService operatorMfa;
    private final UserDetailsService users;
    private final Store s;
    private final SecurityEvents events;
    private final OperatorSessions operatorSessions;
    private final OperatorStepUp stepUp;
    private final Persons persons;

    MfaController(
            MfaService mfa,
            OperatorMfaService operatorMfa,
            UserDetailsService users,
            Store s,
            SecurityEvents events,
            OperatorSessions operatorSessions,
            OperatorStepUp stepUp,
            Persons persons) {
        this.mfa = mfa;
        this.operatorMfa = operatorMfa;
        this.users = users;
        this.s = s;
        this.events = events;
        this.operatorSessions = operatorSessions;
        this.stepUp = stepUp;
        this.persons = persons;
    }

    private static boolean operator(Authentication auth) {
        return auth != null && auth.getPrincipal() instanceof OperatorUser;
    }

    /** EP-1b: the security event detail of a refused code (never the code itself). */
    private static String codeFailure(ResponseStatusException e) {
        return e.getStatusCode().value() == 429
                ? "Refused: too many wrong codes"
                : "Wrong or reused authenticator or recovery code";
    }

    private static String method(Map<String, Object> result) {
        return "RECOVERY_CODE".equals(result.get("method")) ? "a recovery code" : "an authenticator code";
    }

    /** A new secret for the authenticator app; kept in this session until {@code /enable} confirms it. */
    @WarehouseScopedRoute
    @PostMapping("/setup")
    Map<String, Object> setup(Authentication auth, HttpServletRequest req) {
        var result = operator(auth) ? operatorMfa.setup(Operator.of(auth)) : mfa.setup(Actor.of(auth));
        req.getSession().setAttribute(MfaService.ENROLLING, result.get("secret"));
        return result;
    }

    @WarehouseScopedRoute
    @PostMapping("/enable")
    Map<String, Object> enable(
            Authentication auth,
            @Valid @RequestBody AccountCommands.MfaConfirm c,
            @RequestHeader("Idempotency-Key") String k,
            HttpServletRequest req,
            HttpServletResponse res) {
        var session = req.getSession(false);
        var enrolling = session == null ? null : (String) session.getAttribute(MfaService.ENROLLING);
        if (operator(auth)) {
            var op = Operator.of(auth);
            var result = operatorMfa.enable(op, c, k, enrolling);
            if (session != null) session.removeAttribute(MfaService.ENROLLING);
            AuthController.signIn(users.loadUserByUsername(op.email()), req, res);
            req.getSession().setAttribute(OperatorMfaService.VERIFIED, true);
            operatorSessions.complete(op, req);
            return result;
        }
        var result = mfa.enable(Actor.of(auth), c, k, enrolling, session);
        if (session != null) session.removeAttribute(MfaService.ENROLLING);
        AuthController.signIn(persons.reload(Actor.of(auth)), req, res);
        return result;
    }

    /** The code step of a password sign-in; completes the sign-in under a new session id. */
    @WarehouseScopedRoute
    @PostMapping("/verify")
    Map<String, Object> verify(
            Authentication auth, @Valid @RequestBody AccountCommands.MfaCode c, HttpServletRequest req) {
        var session = req.getSession(false);
        require(
                session != null && session.getAttribute(MfaService.PENDING) != null,
                "No sign-in is waiting for a code. Sign in again");
        if (operator(auth)) {
            var op = Operator.of(auth);
            LinkedHashMap<String, Object> result;
            try {
                result = new LinkedHashMap<>(operatorMfa.verify(op, c.code()));
            } catch (ResponseStatusException e) {
                events.record(SecurityEvents.MFA_FAILED, op, codeFailure(e), req);
                throw e;
            }
            events.record(SecurityEvents.SIGN_IN_SUCCEEDED, op, "Password and " + method(result), req);
            session.removeAttribute(MfaService.PENDING);
            session.setAttribute(OperatorMfaService.VERIFIED, true);
            req.changeSessionId();
            operatorSessions.complete(op, req);
            result.put("authenticated", true);
            result.put("mustChangePassword", false);
            return result;
        }
        var a = Actor.of(auth);
        LinkedHashMap<String, Object> result;
        try {
            result = new LinkedHashMap<>(mfa.verify(a, c.code()));
        } catch (ResponseStatusException e) {
            // Recorded here, outside the code check's transaction, which the refusal rolls back.
            events.record(SecurityEvents.MFA_FAILED, a, codeFailure(e), req);
            throw e;
        }
        events.record(SecurityEvents.SIGN_IN_SUCCEEDED, a, "Password and " + method(result), req);
        session.removeAttribute(MfaService.PENDING);
        session.setAttribute(MfaService.PASSWORD_SESSION, true);
        req.changeSessionId();
        s.db().update("UPDATE users SET last_login_at=now() WHERE id=?", a.id());
        String person = persons.personOf(a);
        persons.used(person, a.tenant(), true);
        result.put("authenticated", true);
        result.put(
                "mustChangePassword",
                Boolean.TRUE.equals(s.db().queryForObject(
                                "SELECT must_change_password FROM persons WHERE id=?", Boolean.class, person)));
        return result;
    }

    @WarehouseScopedRoute
    @PostMapping("/recovery-codes")
    Map<String, Object> regenerate(
            Authentication auth,
            @Valid @RequestBody AccountCommands.MfaConfirm c,
            @RequestHeader("Idempotency-Key") String k,
            HttpServletRequest req) {
        if (operator(auth)) {
            stepUp.require(req);
            return operatorMfa.regenerate(Operator.of(auth), c, k);
        }
        return mfa.regenerate(Actor.of(auth), c, k);
    }

    @WarehouseScopedRoute
    @PostMapping("/disable")
    Map<String, Object> disable(
            Authentication auth,
            @Valid @RequestBody AccountCommands.MfaConfirm c,
            @RequestHeader("Idempotency-Key") String k,
            HttpServletRequest req,
            HttpServletResponse res) {
        require(!operator(auth), "Platform operators must keep two-step sign-in on");
        var result = mfa.disable(Actor.of(auth), c, k, req.getSession(false));
        AuthController.signIn(persons.reload(Actor.of(auth)), req, res);
        return result;
    }
}
