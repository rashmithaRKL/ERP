package lk.dexlanka.erp.accounting;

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
 * {@code /api/accounting/year-end/**} (V79, FINANCE and ADMIN; reopening ADMIN only): fiscal years, the close checklist,
 * the closing-journal preview, the annual statements with their audited CSV export, and the year-end commands. A year is
 * addressed by its key, the calendar year it starts in (2025 = 2025/26 with an April start).
 */
@RestController
@RequestMapping("/api/accounting/year-end")
class YearEndController {
    private final YearEndQuery query;
    private final AnnualStatementsQuery statements;
    private final StatementsQuery exports;
    private final YearEndService service;

    YearEndController(
            YearEndQuery query, AnnualStatementsQuery statements, StatementsQuery exports, YearEndService service) {
        this.query = query;
        this.statements = statements;
        this.exports = exports;
        this.service = service;
    }

    @GetMapping("/years")
    Map<String, Object> years(Authentication a) {
        return query.years(Actor.of(a));
    }

    @GetMapping("/years/{year}")
    Map<String, Object> year(Authentication a, @PathVariable int year) {
        return query.year(Actor.of(a), year);
    }

    @GetMapping("/years/{year}/preview")
    Map<String, Object> preview(Authentication a, @PathVariable int year) {
        return query.preview(Actor.of(a), year);
    }

    @GetMapping("/years/{year}/statements")
    Map<String, Object> statements(
            Authentication a, @PathVariable int year, @RequestParam(defaultValue = "false") boolean zero) {
        return statements.statements(Actor.of(a), year, zero);
    }

    @GetMapping("/years/{year}/statements/export")
    ResponseEntity<String> export(
            Authentication a, @PathVariable int year, @RequestParam(defaultValue = "false") boolean zero) {
        var actor = Actor.of(a);
        String body = statements.csv(actor, year, zero);
        var y = query.year(actor.tenant(), year);
        exports.recordExport(
                actor,
                "Annual statements " + y.label(),
                "Fiscal year " + y.label() + " (" + y.start() + " to " + y.end() + ") with comparative "
                        + y.previous().label());
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"annual-statements-" + y.label().replace('/', '-') + ".csv\"")
                .body(body);
    }

    @GetMapping("/cash-flow-categories")
    Map<String, Object> categories(Authentication a) {
        return query.cashFlowCategories(Actor.of(a));
    }

    @PostMapping("/settings")
    Map<String, Object> settings(
            Authentication a,
            @Valid @RequestBody YearEndCommands.Settings c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.settings(Actor.of(a), c, k);
    }

    @PostMapping("/years/{year}/prepare")
    Map<String, Object> prepare(
            Authentication a,
            @PathVariable int year,
            @Valid @RequestBody YearEndCommands.Prepare c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.prepare(Actor.of(a), year, c, k);
    }

    @PostMapping("/years/{year}/approve")
    Map<String, Object> approve(Authentication a, @PathVariable int year, @RequestHeader("Idempotency-Key") String k) {
        return service.approve(Actor.of(a), year, k);
    }

    @PostMapping("/years/{year}/cancel")
    Map<String, Object> cancel(
            Authentication a,
            @PathVariable int year,
            @Valid @RequestBody YearEndCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.cancel(Actor.of(a), year, c, k);
    }

    @PostMapping("/years/{year}/reopen")
    Map<String, Object> reopen(
            Authentication a,
            @PathVariable int year,
            @Valid @RequestBody YearEndCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.reopen(Actor.of(a), year, c, k);
    }

    @PostMapping("/accounts/{id}/cash-flow")
    Map<String, Object> cashFlow(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody YearEndCommands.CashFlow c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.cashFlowCategory(Actor.of(a), id, c, k);
    }
}
