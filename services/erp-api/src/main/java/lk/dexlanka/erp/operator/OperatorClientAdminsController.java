package lk.dexlanka.erp.operator;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Operator;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * V114 (MB-0i): {@code /api/operator/workspaces/{id}/admins}, the platform operator's management of a client
 * workspace's administrator logins ({@link ClientAdmins}; contract in docs/api/API.md, "MB-0i super-admin and client
 * admins"). Operators only (the console boundary of {@code platform.SessionGuard} and {@code EntitlementInterceptor});
 * every write needs a current step-up ({@code platform.OperatorStepUp}), CSRF and an {@code Idempotency-Key}. There is
 * deliberately no route that sets or reveals a password or signs the operator in as a client.
 */
@RestController
@RequestMapping("/api/operator/workspaces/{id}/admins")
class OperatorClientAdminsController {
    private final ClientAdmins admins;

    OperatorClientAdminsController(ClientAdmins admins) {
        this.admins = admins;
    }

    @GetMapping
    ResponseEntity<Map<String, Object>> list(Authentication auth, @PathVariable String id) {
        return noStore(admins.list(Operator.of(auth), id));
    }

    @PostMapping
    ResponseEntity<Map<String, Object>> add(
            Authentication auth,
            @PathVariable String id,
            @Valid @RequestBody ClientAdminCommands.AddAdmin body,
            @RequestHeader("Idempotency-Key") String key) {
        return noStore(admins.add(Operator.of(auth), id, body, key));
    }

    @PostMapping("/{userId}/disable")
    Map<String, Object> disable(
            Authentication auth,
            @PathVariable String id,
            @PathVariable String userId,
            @Valid @RequestBody ClientAdminCommands.Reason body,
            @RequestHeader("Idempotency-Key") String key) {
        return admins.disable(Operator.of(auth), id, userId, body, key);
    }

    @PostMapping("/{userId}/enable")
    Map<String, Object> enable(
            Authentication auth,
            @PathVariable String id,
            @PathVariable String userId,
            @Valid @RequestBody ClientAdminCommands.Reason body,
            @RequestHeader("Idempotency-Key") String key) {
        return admins.enable(Operator.of(auth), id, userId, body, key);
    }

    @PostMapping("/{userId}/reset-password")
    ResponseEntity<Map<String, Object>> resetPassword(
            Authentication auth,
            @PathVariable String id,
            @PathVariable String userId,
            @Valid @RequestBody ClientAdminCommands.Reason body,
            @RequestHeader("Idempotency-Key") String key) {
        return noStore(admins.resetPassword(Operator.of(auth), id, userId, body, key));
    }

    @PostMapping("/{userId}/reset-mfa")
    Map<String, Object> resetMfa(
            Authentication auth,
            @PathVariable String id,
            @PathVariable String userId,
            @Valid @RequestBody ClientAdminCommands.Reason body,
            @RequestHeader("Idempotency-Key") String key) {
        return admins.resetMfa(Operator.of(auth), id, userId, body, key);
    }

    @PostMapping("/{userId}/unlock")
    Map<String, Object> unlock(
            Authentication auth,
            @PathVariable String id,
            @PathVariable String userId,
            @Valid @RequestBody ClientAdminCommands.Reason body,
            @RequestHeader("Idempotency-Key") String key) {
        return admins.unlock(Operator.of(auth), id, userId, body, key);
    }

    @PostMapping("/{userId}/activation-link")
    ResponseEntity<Map<String, Object>> activationLink(
            Authentication auth,
            @PathVariable String id,
            @PathVariable String userId,
            @Valid @RequestBody ClientAdminCommands.Reason body,
            @RequestHeader("Idempotency-Key") String key) {
        return noStore(admins.activationLink(Operator.of(auth), id, userId, body, key));
    }

    private static ResponseEntity<Map<String, Object>> noStore(Map<String, Object> body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
