package lk.dexlanka.erp.telemetry;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/telemetry")
class TelemetryController {
    private final TelemetryService service;

    TelemetryController(TelemetryService service) {
        this.service = service;
    }

    @PostMapping("/preview")
    Map<String, Object> preview(Authentication authentication, @Valid @RequestBody TelemetryCommands.Batch body) {
        return service.preview(Actor.of(authentication), body);
    }

    @PostMapping("/import")
    Map<String, Object> importObservations(
            Authentication authentication,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody TelemetryCommands.Batch body) {
        return service.importObservations(Actor.of(authentication), key, body);
    }

    @GetMapping("/observations")
    TelemetryService.Page observations(
            Authentication authentication,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before,
            @RequestParam(required = false) String machineId) {
        return service.observations(Actor.of(authentication), limit, before, machineId);
    }
}
