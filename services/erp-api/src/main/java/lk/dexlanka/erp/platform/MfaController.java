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

/**
 * {@code /api/auth/mfa/*} (V17): the signed-in user's two-step sign-in. See {@link MfaService}. V42: the same routes
 * serve platform operators through {@link OperatorMfaService}; finishing the set-up or the code step marks the operator
 * session verified ({@link OperatorMfaService#VERIFIED}), and operators cannot turn two-step sign-in off.
 */
@RestController
@RequestMapping("/api/auth/mfa")
class MfaController {
    private final MfaService mfa;
    private final OperatorMfaService operatorMfa;
    private final UserDetailsService users;
    private final Store s;

    MfaController(MfaService mfa, OperatorMfaService operatorMfa, UserDetailsService users, Store s) {
        this.mfa = mfa;
        this.operatorMfa = operatorMfa;
        this.users = users;
        this.s = s;
    }

    private static boolean operator(Authentication auth) {
        return auth != null && auth.getPrincipal() instanceof OperatorUser;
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
            return result;
        }
        var result = mfa.enable(Actor.of(auth), c, k, enrolling);
        if (session != null) session.removeAttribute(MfaService.ENROLLING);
        AuthController.signIn(users.loadUserByUsername(Actor.of(auth).email()), req, res);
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
            var result = new LinkedHashMap<>(operatorMfa.verify(Operator.of(auth), c.code()));
            session.removeAttribute(MfaService.PENDING);
            session.setAttribute(OperatorMfaService.VERIFIED, true);
            req.changeSessionId();
            result.put("authenticated", true);
            result.put("mustChangePassword", false);
            return result;
        }
        var a = Actor.of(auth);
        var result = new LinkedHashMap<>(mfa.verify(a, c.code()));
        session.removeAttribute(MfaService.PENDING);
        session.setAttribute(MfaService.PASSWORD_SESSION, true);
        req.changeSessionId();
        s.db().update("UPDATE users SET last_login_at=now() WHERE id=?", a.id());
        result.put("authenticated", true);
        result.put(
                "mustChangePassword",
                Boolean.TRUE.equals(s.db().queryForObject(
                                "SELECT must_change_password FROM users WHERE id=?", Boolean.class, a.id())));
        return result;
    }

    @WarehouseScopedRoute
    @PostMapping("/recovery-codes")
    Map<String, Object> regenerate(
            Authentication auth,
            @Valid @RequestBody AccountCommands.MfaConfirm c,
            @RequestHeader("Idempotency-Key") String k) {
        if (operator(auth)) return operatorMfa.regenerate(Operator.of(auth), c, k);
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
        var result = mfa.disable(Actor.of(auth), c, k);
        AuthController.signIn(users.loadUserByUsername(Actor.of(auth).email()), req, res);
        return result;
    }
}
