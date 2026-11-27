package lk.dexlanka.erp.licensing;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code /api/licence} (ADMIN): the licence status, install/replace, and an on-demand online check. A rejected licence
 * file answers 422 {@code {"message", "code"}} with a {@link LicenceException} code.
 */
@RestController
@RequestMapping("/api")
class LicenceController {
    private final LicenceService licences;
    private final OnlineValidator online;

    LicenceController(LicenceService licences, OnlineValidator online) {
        this.licences = licences;
        this.online = online;
    }

    @GetMapping("/licence")
    Map<String, Object> status(Authentication a) {
        return licences.detail(Actor.of(a));
    }

    @PostMapping("/licence")
    ResponseEntity<Map<String, Object>> install(
            Authentication a,
            @Valid @RequestBody LicenceCommands.Install c,
            @RequestHeader("Idempotency-Key") String k) {
        try {
            return ResponseEntity.ok(licences.install(Actor.of(a), c, k));
        } catch (LicenceException e) {
            return ResponseEntity.unprocessableEntity().body(Map.of("message", e.getMessage(), "code", e.code()));
        }
    }

    /** Queues an online check now (never waits for the network); 409 when the licence has no online check. */
    @PostMapping("/licence/online-check")
    Map<String, Object> checkOnline(Authentication a) {
        return online.requestCheck(Actor.of(a));
    }
}
