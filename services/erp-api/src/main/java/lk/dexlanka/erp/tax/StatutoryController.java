package lk.dexlanka.erp.tax;

import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import lk.dexlanka.erp.licensing.ReadOnlyAllowed;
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

/**
 * V41 statutory tax: regime versions (list, preview, apply), withholding codes, supplier WHT profiles, WHT certificates,
 * a payment's WHT and the WHT preview, levy codes on components, and the statutory schedules with CSV exports.
 */
@RestController
@RequestMapping("/api/tax")
class StatutoryController {
    private final StatutoryService commands;
    private final StatutoryQuery query;

    StatutoryController(StatutoryService commands, StatutoryQuery query) {
        this.commands = commands;
        this.query = query;
    }

    // ------------------------------------------------------------------ regime versions

    @GetMapping("/regimes")
    Map<String, Object> regimes(Authentication a) {
        return query.regimes(Actor.of(a));
    }

    @GetMapping("/regimes/{regime}/versions/{version}/preview")
    Map<String, Object> preview(Authentication a, @PathVariable String regime, @PathVariable String version) {
        return query.preview(Actor.of(a), regime, version);
    }

    @PostMapping("/regimes/{regime}/versions/{version}/apply")
    Map<String, Object> apply(
            Authentication a,
            @PathVariable String regime,
            @PathVariable String version,
            @RequestHeader("Idempotency-Key") String k) {
        return commands.applyVersion(Actor.of(a), regime, version, k);
    }

    // ------------------------------------------------------------------ withholding

    @PostMapping("/withholding/codes")
    Map<String, Object> createWithholdingCode(
            Authentication a,
            @Valid @RequestBody StatutoryCommands.WithholdingCode c,
            @RequestHeader("Idempotency-Key") String k) {
        return commands.createWithholdingCode(Actor.of(a), c, k);
    }

    @GetMapping("/withholding/partners")
    Map<String, Object> partners(
            Authentication a,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "all") String show,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String after) {
        return query.partners(Actor.of(a), q, show, limit, after);
    }

    @GetMapping("/withholding/partners/{id}")
    Map<String, Object> partner(Authentication a, @PathVariable String id) {
        return query.partner(Actor.of(a), id);
    }

    @PostMapping("/withholding/partners/{id}")
    Map<String, Object> updatePartner(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody StatutoryCommands.PartnerWithholding c,
            @RequestHeader("Idempotency-Key") String k) {
        return commands.updatePartnerWithholding(Actor.of(a), id, c, k);
    }

    @GetMapping("/withholding/certificates")
    Map<String, Object> certificates(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String supplier,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.certificates(
                Actor.of(a), new StatutoryQuery.CertificateFilter(from, to, supplier, status, q), limit, before);
    }

    @GetMapping("/withholding/certificates/{id}")
    Map<String, Object> certificate(Authentication a, @PathVariable String id) {
        return query.certificate(Actor.of(a), id);
    }

    @GetMapping("/withholding/certificates/{id}/export")
    ResponseEntity<String> exportCertificate(Authentication a, @PathVariable String id) {
        var actor = Actor.of(a);
        var certificate = query.certificate(actor, id);
        String body = query.certificateCsv(certificate);
        commands.recordCertificateExport(actor, certificate);
        return csv(body, certificate.get("number") + ".csv");
    }

    /** Payables readers: the WHT row of the payment drawer (estimate, certificate or none). */
    @GetMapping("/withholding/payments/{id}")
    Map<String, Object> payment(Authentication a, @PathVariable String id) {
        return query.payment(Actor.of(a), id);
    }

    /** Read-only preview for the payment dialog: nothing is stored (an Idempotency-Key header is ignored). */
    @ReadOnlyAllowed
    @PostMapping("/withholding/preview")
    Map<String, Object> withholdingPreview(
            Authentication a, @Valid @RequestBody StatutoryCommands.WithholdingPreview c) {
        return query.preview(Actor.of(a), c);
    }

    // ------------------------------------------------------------------ levies

    @PostMapping("/components/{id}/levy")
    Map<String, Object> levy(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody StatutoryCommands.Levy c,
            @RequestHeader("Idempotency-Key") String k) {
        return commands.setComponentLevy(Actor.of(a), id, c, k);
    }

    // ------------------------------------------------------------------ statutory schedules

    @GetMapping("/schedules/{schedule}")
    Map<String, Object> schedule(
            Authentication a, @PathVariable String schedule, @RequestParam String from, @RequestParam String to) {
        return query.schedule(Actor.of(a), schedule, from, to);
    }

    @GetMapping("/schedules/{schedule}/export")
    ResponseEntity<String> exportSchedule(
            Authentication a, @PathVariable String schedule, @RequestParam String from, @RequestParam String to) {
        var actor = Actor.of(a);
        var export = query.scheduleCsv(actor, schedule, from, to);
        commands.recordScheduleExport(
                actor, export.code(), export.period().from(), export.period().to(), export.rows());
        return csv(
                export.body(),
                schedule + "-" + export.period().from() + "-to-"
                        + export.period().to() + ".csv");
    }

    private static ResponseEntity<String> csv(String body, String name) {
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .body(body);
    }
}
