package lk.dexlanka.erp.operator;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.OperatorMfaService;
import lk.dexlanka.erp.platform.OperatorSessions;
import lk.dexlanka.erp.platform.OperatorStepUp;
import lk.dexlanka.erp.platform.SecurityEvents;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * V114 (MB-0i): {@code POST /api/operator/session/keep-alive} (the web's "Stay signed in") and {@code POST
 * /api/operator/step-up}, the fresh password and authenticator code that dangerous console
 * actions need within the last {@value OperatorStepUp#VALID_MINUTES} minutes ({@link OperatorStepUp}). CSRF applies;
 * no {@code Idempotency-Key} (a replayed step-up must check the password and code again). A refused attempt is
 * recorded as an {@code MFA_FAILED} security event, outside the check's transaction.
 */
@RestController
class OperatorStepUpController {
    private final OperatorMfaService mfa;
    private final OperatorStepUp stepUp;
    private final OperatorSessions sessions;
    private final SecurityEvents events;

    OperatorStepUpController(
            OperatorMfaService mfa, OperatorStepUp stepUp, OperatorSessions sessions, SecurityEvents events) {
        this.mfa = mfa;
        this.stepUp = stepUp;
        this.sessions = sessions;
        this.events = events;
    }

    /**
     * {@code {session: {startedAt, expiresAt, idleTimeoutMinutes, stepUpUntil}}}. The session guard has already renewed
     * the idle timer; this route does nothing else (no step-up, no Idempotency-Key, not audited).
     */
    @PostMapping(OperatorSessions.KEEP_ALIVE)
    ResponseEntity<Map<String, Object>> keepAlive(Authentication auth, HttpServletRequest req) {
        Operator.of(auth);
        var result = new LinkedHashMap<String, Object>();
        result.put("session", sessions.describe(req.getSession(false)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    @PostMapping(OperatorStepUp.ROUTE)
    ResponseEntity<Map<String, Object>> stepUp(
            Authentication auth, @Valid @RequestBody ClientAdminCommands.StepUp body, HttpServletRequest req) {
        var op = Operator.of(auth);
        Map<String, Object> checked;
        try {
            checked = mfa.stepUp(op, body.password(), body.code());
        } catch (ResponseStatusException e) {
            events.record(SecurityEvents.MFA_FAILED, op, "Step-up refused: " + e.getReason(), req);
            throw e;
        }
        var session = req.getSession();
        stepUp.confirm(session);
        var result = new LinkedHashMap<String, Object>();
        result.put("stepUpUntil", String.valueOf(stepUp.until(session)));
        result.putAll(checked);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
