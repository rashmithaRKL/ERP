package lk.dexlanka.erp.platform;

import java.util.Map;
import lk.dexlanka.erp.operations.BuildVersion;
import lk.dexlanka.erp.operations.Readiness;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * MB-14a: the probes of a hosting platform and the running build.
 *
 * <ul>
 *   <li>{@code GET /api/health/live} (open): 200 {@code {"status":"UP"}} while the process serves requests; touches no
 *       database, so a slow database never gets a healthy process restarted.
 *   <li>{@code GET /api/health/ready} (open): 200 when {@link Readiness} finds the database reachable, the migrations at
 *       this build's version and enough disk space, otherwise 503; the body names each check ({@code UP}/{@code DOWN})
 *       and nothing else (no versions, paths, sizes or errors).
 *   <li>{@code GET /api/version} (signed in): {@code {version, commit, buildTime}} for the profile dialog. Signed-out
 *       clients get only the release number ({@code /api/auth/config}); the commit and build time tell an attacker
 *       which fixes a server lacks, so they are for signed-in users and operators.
 * </ul>
 *
 * <p>{@code /api/health} (AuthController) keeps its V1 answer for existing monitors. None of these is rate limited or
 * counted in the request metrics.
 */
@RestController
class OperationsController {
    private final Readiness readiness;
    private final BuildVersion build;

    OperationsController(Readiness readiness, BuildVersion build) {
        this.readiness = readiness;
        this.build = build;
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
    Map<String, Object> version() {
        return build.describe();
    }
}
