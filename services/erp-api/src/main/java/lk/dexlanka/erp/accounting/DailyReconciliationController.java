package lk.dexlanka.erp.accounting;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code /api/accounting/reconciliation} (MB-27f, FINANCE and ADMIN, read-only): the daily reconciliation of every
 * subledger against the general ledger, a summary per day for a run of up to 31 days, and the CSV export (audited as
 * {@code FINANCIAL_STATEMENT_EXPORTED}, like the other financial statements).
 */
@RestController
@RequestMapping("/api/accounting/reconciliation")
class DailyReconciliationController {
    private final DailyReconciliationQuery query;
    private final StatementsQuery statements;

    DailyReconciliationController(DailyReconciliationQuery query, StatementsQuery statements) {
        this.query = query;
        this.statements = statements;
    }

    @GetMapping("/daily")
    Map<String, Object> daily(Authentication a, @RequestParam(required = false) String date) {
        return query.daily(Actor.of(a), date);
    }

    @GetMapping("/days")
    Map<String, Object> days(
            Authentication a, @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return query.days(Actor.of(a), from, to);
    }

    @GetMapping("/daily/export")
    ResponseEntity<String> export(Authentication a, @RequestParam(required = false) String date) {
        var actor = Actor.of(a);
        var report = query.daily(actor, date);
        String body = DailyReconciliationQuery.csv(report);
        @SuppressWarnings("unchecked")
        var summary = (Map<String, Object>) report.get("summary");
        statements.recordExport(
                actor,
                "Daily reconciliation",
                "Date " + report.get("date") + ", " + summary.get("lines") + " lines, " + summary.get("flagged")
                        + " flagged");
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"daily-reconciliation-" + report.get("date") + ".csv\"")
                .body(body);
    }
}
