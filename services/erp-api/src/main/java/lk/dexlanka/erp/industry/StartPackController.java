package lk.dexlanka.erp.industry;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * V133 (D15) Settings → Shop type (ADMIN only). The preview and the apply of a shop start pack are the V83 package
 * routes ({@code /api/admin/industry-packages/{code}/versions/{version}/preview} and {@code …/apply}).
 */
@RestController
@RequestMapping("/api/admin/start-pack")
class StartPackController {
    private final StartPackQuery query;
    private final StartPackService service;

    StartPackController(StartPackQuery query, StartPackService service) {
        this.query = query;
        this.service = service;
    }

    @GetMapping
    Map<String, Object> overview(Authentication a) {
        return query.overview(Actor.of(a));
    }

    @PostMapping("/samples/remove")
    Map<String, Object> removeSamples(Authentication a, @RequestHeader("Idempotency-Key") String key) {
        return service.removeSamples(Actor.of(a), key);
    }

    @PostMapping("/features")
    Map<String, Object> features(
            Authentication a,
            @Valid @RequestBody StartPackCommands.Features c,
            @RequestHeader("Idempotency-Key") String key) {
        return service.features(Actor.of(a), c, key);
    }
}
