package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * V97 (MB-0g): the public activation routes behind the web's {@code /activate#token=…} page ({@link AccountActivation}).
 * No sign-in is needed and none results; CSRF applies like every other unsafe request (token from {@code GET
 * /api/auth/csrf}). The token travels only in the JSON body, never in a URL. Answers are never cached.
 */
@RestController
class ActivationController {
    private final AccountActivation activations;

    ActivationController(AccountActivation activations) {
        this.activations = activations;
    }

    /** {@code {email, workspaceName, expiresAt}} of a usable link; 400 {@code ACTIVATION_INVALID} otherwise. */
    @WarehouseScopedRoute
    @PostMapping("/api/auth/activation/check")
    ResponseEntity<Map<String, Object>> check(
            @RequestBody AccountCommands.ActivationCheck body, HttpServletRequest req) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(activations.check(body.token(), req));
    }

    /** Sets the first administrator's password; 204. The administrator then signs in normally. */
    @WarehouseScopedRoute
    @PostMapping("/api/auth/activation")
    ResponseEntity<Void> activate(@Valid @RequestBody AccountCommands.Activate body, HttpServletRequest req) {
        activations.activate(body.token(), body.password(), req);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
