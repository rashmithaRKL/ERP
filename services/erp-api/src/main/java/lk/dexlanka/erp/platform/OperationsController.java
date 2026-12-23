package lk.dexlanka.erp.platform;

import java.util.Map;
import lk.dexlanka.erp.operations.BuildVersion;
import lk.dexlanka.erp.operations.Readiness;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * MB-14a: the probes of a hosting platform and the running build.
 *
 * <ul>
 *   <li>{@code GET /api/health/live} (open): 200 {@code {"status":"UP"}} while the process serves requests; touches no
 *       database, so a slow database never gets a healthy process restarted.
 *   <li>{@code GET /api/health/ready} (open): 200 when {@link Readiness} finds the database reachable, the migrations at
 *       this build's version and enough disk space, otherwise 503; the body names each check ({@code UP}/{@code DOWN},
 *       or {@code CHECKING} before the first probe has finished) and nothing else (no versions, paths, sizes or
 *       errors). Served from the last probe's result; a request never waits more than {@code answer-wait} (100 ms).
 *   <li>{@code GET /api/version} (signed in): {@code {version}} for every signed-in user; workspace administrators and
 *       platform operators also get {@code commit} and {@code buildTime} (the profile dialog shows them). Signed-out
 *       clients get only the release number ({@code /api/auth/config}). The commit and build time tell an attacker
 *       which fixes a server lacks, so they are for the people who report problems and run the service; in the hosted
 *       demo, where any visitor can pick the administrator persona, nobody gets them.
 * </ul>
 *
 * <p>{@code /api/health} (AuthController) keeps its V1 answer for existing monitors. None of these is rate limited or
 * counted in the request metrics.
 */
@RestController
class OperationsController {
    private final Readiness readiness;
    private final BuildVersion build;
    private final boolean hostedDemo;

    OperationsController(
            Readiness readiness, BuildVersion build, @Value("${app.hosted-demo:false}") boolean hostedDemo) {
        this.readiness = readiness;
        this.build = build;
        this.hostedDemo = hostedDemo;
    }

    @WarehouseScopedRoute
    @GetMapping("/api/health/live")
    ResponseEntity<Map<String, Object>> live() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("status", "UP"));
    }

    @WarehouseScopedRoute
    @GetMapping("/api/health/ready")
    ResponseEntity<Map<String, Object>> ready() {
        var report = readiness.check();
        return ResponseEntity.status(report.ready() ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .cacheControl(CacheControl.noStore())
                .body(report.body());
    }

    /** Not in SecurityConfig's open routes: a signed-out request is answered 401 before it gets here. */
    @WarehouseScopedRoute
    @GetMapping("/api/version")
    Map<String, Object> version(Authentication auth) {
        return seesBuildDetails(auth) ? build.describe() : Map.of("version", build.version());
    }

    private boolean seesBuildDetails(Authentication auth) {
        if (hostedDemo || auth == null) return false;
        Object principal = auth.getPrincipal();
        return principal instanceof OperatorUser
                || (principal instanceof ErpUser user
                        && "ADMIN".equals(user.actor().role()));
    }
}
