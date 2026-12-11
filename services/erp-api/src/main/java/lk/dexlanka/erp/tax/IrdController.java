package lk.dexlanka.erp.tax;

import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** V71 IRD filing (FINANCE module; FINANCE and ADMIN): profile, VAT return cages, VAT schedules and SSCL return. */
@RestController
@RequestMapping("/api/tax/ird")
class IrdController {
    private final IrdFiling ird;
    private final StatutoryService exports;

    IrdController(IrdFiling ird, StatutoryService exports) {
        this.ird = ird;
        this.exports = exports;
    }

    @GetMapping("/profile")
    Map<String, Object> profile(Authentication a) {
        return ird.profile(Actor.of(a));
    }

    @PostMapping("/profile")
    Map<String, Object> updateProfile(
            Authentication a,
            @Valid @RequestBody TaxCommands.IrdProfile c,
            @RequestHeader("Idempotency-Key") String k) {
        return ird.updateProfile(Actor.of(a), c, k);
    }

    @GetMapping("/vat-return")
    Map<String, Object> vatReturn(
            Authentication a, @RequestParam String period, @RequestParam(required = false) BigDecimal broughtForward) {
        return ird.vatReturn(Actor.of(a), period, broughtForward);
    }

    @GetMapping("/sscl-return")
    Map<String, Object> ssclReturn(Authentication a, @RequestParam String period) {
        return ird.ssclReturn(Actor.of(a), period);
    }

    @GetMapping("/schedules/{schedule}/rows")
    Map<String, Object> schedule(Authentication a, @PathVariable String schedule, @RequestParam String period) {
        return ird.schedule(Actor.of(a), schedule, period);
    }

    /** The IRD upload CSV, named as the IRD requires; each download is logged and audited. */
    @GetMapping("/schedules/{schedule}")
    ResponseEntity<String> download(Authentication a, @PathVariable String schedule, @RequestParam String period) {
        var actor = Actor.of(a);
        var csv = ird.scheduleCsv(actor, schedule, period);
        exports.recordIrdExport(actor, csv);
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + csv.fileName() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(csv.body());
    }
}
