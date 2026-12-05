package lk.dexlanka.erp.dunning;

import jakarta.validation.Valid;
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

/**
 * {@code /api/dunning/**} (V47, part of the FINANCE module with receivables): levels, run preview and issue, run
 * history, letters and CSV, a customer's dunning history and credit hold, blocks and disputes. FINANCE and ADMIN act and
 * preview; SALES reads.
 */
@RestController
@RequestMapping("/api/dunning")
class DunningController {
    private final DunningQuery query;
    private final DunningService dunning;

    DunningController(DunningQuery query, DunningService dunning) {
        this.query = query;
        this.dunning = dunning;
    }

    // ------------------------------------------------------------------ levels

    @GetMapping("/levels")
    Map<String, Object> levels(Authentication a) {
        return query.levels(Actor.of(a));
    }

    @PostMapping("/levels")
    Map<String, Object> saveLevels(
            Authentication a,
            @Valid @RequestBody DunningCommands.Levels c,
            @RequestHeader("Idempotency-Key") String k) {
        return dunning.saveLevels(Actor.of(a), c, k);
    }

    // ------------------------------------------------------------------ runs

    @GetMapping("/preview")
    Map<String, Object> preview(Authentication a, @RequestParam(required = false) String asOf) {
        return query.preview(Actor.of(a), asOf);
    }

    @GetMapping("/runs")
    Map<String, Object> runs(
            Authentication a,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.runs(Actor.of(a), limit, before);
    }

    @PostMapping("/runs")
    Map<String, Object> issue(
            Authentication a, @Valid @RequestBody DunningCommands.Issue c, @RequestHeader("Idempotency-Key") String k) {
        return dunning.issue(Actor.of(a), c, k);
    }

    @GetMapping("/runs/{id}")
    Map<String, Object> run(Authentication a, @PathVariable String id) {
        return query.run(Actor.of(a), id);
    }

    @GetMapping("/runs/{id}/letters")
    Map<String, Object> letters(Authentication a, @PathVariable String id) {
        return query.letters(Actor.of(a), id);
    }

    @GetMapping("/runs/{id}/export")
    ResponseEntity<String> export(Authentication a, @PathVariable String id) {
        var actor = Actor.of(a);
        String body = query.runCsv(actor, id);
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"dunning-run.csv\"")
                .body(body);
    }

    @GetMapping("/letters/{id}")
    Map<String, Object> letter(Authentication a, @PathVariable String id) {
        return query.letter(Actor.of(a), id);
    }

    // ------------------------------------------------------------------ customers

    @GetMapping("/customers/{id}")
    Map<String, Object> customer(Authentication a, @PathVariable String id) {
        return query.customer(Actor.of(a), id);
    }

    @GetMapping("/customers/{id}/hold")
    Map<String, Object> hold(Authentication a, @PathVariable String id) {
        return query.hold(Actor.of(a), id);
    }

    // ------------------------------------------------------------------ blocks, disputes, holds

    @GetMapping("/blocks")
    Map<String, Object> blocks(Authentication a, @RequestParam(defaultValue = "active") String status) {
        return query.blocks(Actor.of(a), status);
    }

    @PostMapping("/blocks")
    Map<String, Object> block(
            Authentication a, @Valid @RequestBody DunningCommands.Block c, @RequestHeader("Idempotency-Key") String k) {
        return dunning.block(Actor.of(a), c, k);
    }

    @PostMapping("/blocks/{id}/end")
    Map<String, Object> endBlock(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody DunningCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return dunning.endBlock(Actor.of(a), id, c, k);
    }

    @GetMapping("/disputes")
    Map<String, Object> disputes(Authentication a, @RequestParam(defaultValue = "active") String status) {
        return query.disputes(Actor.of(a), status);
    }

    @PostMapping("/disputes")
    Map<String, Object> dispute(
            Authentication a,
            @Valid @RequestBody DunningCommands.Dispute c,
            @RequestHeader("Idempotency-Key") String k) {
        return dunning.dispute(Actor.of(a), c, k);
    }

    @PostMapping("/disputes/{id}/resolve")
    Map<String, Object> resolve(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody DunningCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return dunning.resolveDispute(Actor.of(a), id, c, k);
    }

    @GetMapping("/holds")
    Map<String, Object> holds(Authentication a, @RequestParam(defaultValue = "active") String status) {
        return query.holds(Actor.of(a), status);
    }

    @PostMapping("/holds/{id}/lift")
    Map<String, Object> lift(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody DunningCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return dunning.liftHold(Actor.of(a), id, c, k);
    }
}
