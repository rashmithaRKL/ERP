package lk.dexlanka.erp.industry;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * V83 industry starter packages (ADMIN only). The preview is a GET so that it stays available in read-only mode
 * (licence or ended trial); the apply is the only write.
 */
@RestController
@RequestMapping("/api/admin/industry-packages")
class IndustryPackageController {
    private final IndustryPackageService service;
    private final IndustryPackageQuery query;

    IndustryPackageController(IndustryPackageService service, IndustryPackageQuery query) {
        this.service = service;
        this.query = query;
    }

    @GetMapping
    Map<String, Object> packages(Authentication a) {
        return query.packages(Actor.of(a));
    }

    @GetMapping("/applications")
    Map<String, Object> applications(
            Authentication a,
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(required = false) String before,
            @RequestParam(name = "package", required = false) String packageCode) {
        return query.applications(Actor.of(a), limit, before, packageCode);
    }

    @GetMapping("/applications/{id}")
    Map<String, Object> application(Authentication a, @PathVariable String id) {
        return query.application(Actor.of(a), id);
    }

    @GetMapping("/{code}/versions/{version}")
    Map<String, Object> version(Authentication a, @PathVariable String code, @PathVariable String version) {
        return query.version(Actor.of(a), code, version);
    }

    /**
     * {@code sections}: comma-separated section names (empty = all); {@code workCenters}: comma-separated
     * {@code TYPE:workCenterId} or {@code TYPE:NEW}; {@code exclude}: comma-separated entry keys.
     */
    @GetMapping("/{code}/versions/{version}/preview")
    Map<String, Object> preview(
            Authentication a,
            @PathVariable String code,
            @PathVariable String version,
            @RequestParam(required = false) String sections,
            @RequestParam(required = false) String workCenters,
            @RequestParam(required = false) String exclude) {
        return query.preview(Actor.of(a), code, version, sections, workCenters, exclude);
    }

    @PostMapping("/{code}/versions/{version}/apply")
    Map<String, Object> apply(
            Authentication a,
            @PathVariable String code,
            @PathVariable String version,
            @Valid @RequestBody IndustryCommands.Apply c,
            @RequestHeader("Idempotency-Key") String key) {
        return service.apply(Actor.of(a), code, version, c, key);
    }
}
