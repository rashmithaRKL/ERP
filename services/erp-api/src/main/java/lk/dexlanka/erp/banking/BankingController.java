package lk.dexlanka.erp.banking;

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

/** V50 bank reconciliation ({@code /api/banking}, FINANCE and ADMIN; reopening ADMIN only). Part of the FINANCE module. */
@RestController
@RequestMapping("/api/banking")
class BankingController {
    private final BankAccountService accounts;
    private final StatementImportService imports;
    private final MatchingService matching;
    private final ReconciliationService reconciliations;
    private final BankingQuery query;

    BankingController(
            BankAccountService accounts,
            StatementImportService imports,
            MatchingService matching,
            ReconciliationService reconciliations,
            BankingQuery query) {
        this.accounts = accounts;
        this.imports = imports;
        this.matching = matching;
        this.reconciliations = reconciliations;
        this.query = query;
    }

    // ------------------------------------------------------------------ bank accounts

    @GetMapping("/accounts")
    Map<String, Object> accounts(Authentication a) {
        return query.accounts(Actor.of(a));
    }

    @GetMapping("/eligible-accounts")
    Map<String, Object> eligible(Authentication a, @RequestParam(required = false) String asOf) {
        return query.eligible(Actor.of(a), asOf);
    }

    @GetMapping("/accounts/{id}")
    Map<String, Object> account(Authentication a, @PathVariable String id) {
        return query.account(Actor.of(a), id);
    }

    @PostMapping("/accounts")
    Map<String, Object> register(
            Authentication a,
            @Valid @RequestBody BankingCommands.Account c,
            @RequestHeader("Idempotency-Key") String k) {
        return accounts.register(Actor.of(a), c, k);
    }

    @PostMapping("/accounts/{id}")
    Map<String, Object> update(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BankingCommands.AccountUpdate c,
            @RequestHeader("Idempotency-Key") String k) {
        return accounts.update(Actor.of(a), id, c, k);
    }

    // ------------------------------------------------------------------ imports

    /** Read-only validation of an import (stores nothing, so it also works while the workspace is read-only). */
    @ReadOnlyAllowed
    @PostMapping("/accounts/{id}/imports/preview")
    Map<String, Object> preview(
            Authentication a, @PathVariable String id, @Valid @RequestBody BankingCommands.Import c) {
        return imports.preview(Actor.of(a), id, c);
    }

    @PostMapping("/accounts/{id}/imports")
    Map<String, Object> importStatement(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BankingCommands.Import c,
            @RequestHeader("Idempotency-Key") String k) {
        return imports.importStatement(Actor.of(a), id, c, k);
    }

    @GetMapping("/accounts/{id}/imports")
    Map<String, Object> imports(
            Authentication a,
            @PathVariable String id,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.imports(Actor.of(a), id, limit, before);
    }

    @GetMapping("/imports/{id}")
    Map<String, Object> importDetail(Authentication a, @PathVariable String id) {
        return query.importDetail(Actor.of(a), id);
    }

    @PostMapping("/imports/{id}/delete")
    Map<String, Object> deleteImport(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BankingCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return imports.delete(Actor.of(a), id, c, k);
    }

    // ------------------------------------------------------------------ statement lines, candidates, matching

    @GetMapping("/accounts/{id}/statement-lines")
    Map<String, Object> statementLines(
            Authentication a,
            @PathVariable String id,
            @RequestParam(defaultValue = "unmatched") String status,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.statementLines(Actor.of(a), id, status, from, to, q, limit, before);
    }

    @GetMapping("/accounts/{id}/candidates")
    Map<String, Object> candidates(
            Authentication a,
            @PathVariable String id,
            @RequestParam(defaultValue = "unmatched") String status,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.candidates(Actor.of(a), id, status, from, to, q, limit, before);
    }

    @GetMapping("/accounts/{id}/suggestions")
    Map<String, Object> suggestions(
            Authentication a, @PathVariable String id, @RequestParam(required = false) Integer days) {
        return query.suggestions(Actor.of(a), id, days);
    }

    @PostMapping("/accounts/{id}/matches")
    Map<String, Object> match(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BankingCommands.Match c,
            @RequestHeader("Idempotency-Key") String k) {
        return matching.match(Actor.of(a), id, c, k);
    }

    @PostMapping("/matches/{id}/unmatch")
    Map<String, Object> unmatch(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return matching.unmatch(Actor.of(a), id, k);
    }

    @PostMapping("/statement-lines/{id}/journal")
    Map<String, Object> journal(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BankingCommands.LineJournal c,
            @RequestHeader("Idempotency-Key") String k) {
        return matching.journal(Actor.of(a), id, c, k);
    }

    // ------------------------------------------------------------------ reconciliations

    @GetMapping("/accounts/{id}/reconciliations")
    Map<String, Object> reconciliations(
            Authentication a,
            @PathVariable String id,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.reconciliations(Actor.of(a), id, limit, before);
    }

    @PostMapping("/accounts/{id}/reconciliations")
    Map<String, Object> createReconciliation(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BankingCommands.Reconciliation c,
            @RequestHeader("Idempotency-Key") String k) {
        return reconciliations.create(Actor.of(a), id, c, k);
    }

    @GetMapping("/reconciliations/{id}")
    Map<String, Object> reconciliation(Authentication a, @PathVariable String id) {
        return query.reconciliation(Actor.of(a), id);
    }

    @GetMapping("/reconciliations/{id}/export")
    ResponseEntity<String> export(Authentication a, @PathVariable String id) {
        var actor = Actor.of(a);
        String body = query.reconciliationCsv(actor, id);
        query.recordExport(actor, id);
        @SuppressWarnings("unchecked")
        var rec = (Map<String, Object>) query.reconciliation(actor, id).get("reconciliation");
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"bank-reconciliation-"
                                + (rec.get("number") + "-" + rec.get("end_date")).replaceAll("[^A-Za-z0-9._-]", "_")
                                + ".csv\"")
                .body(body);
    }

    @PostMapping("/reconciliations/{id}")
    Map<String, Object> updateReconciliation(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BankingCommands.Reconciliation c,
            @RequestHeader("Idempotency-Key") String k) {
        return reconciliations.update(Actor.of(a), id, c, k);
    }

    @PostMapping("/reconciliations/{id}/finalise")
    Map<String, Object> finalise(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return reconciliations.finalise(Actor.of(a), id, k);
    }

    @PostMapping("/reconciliations/{id}/approve")
    Map<String, Object> approve(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return reconciliations.approve(Actor.of(a), id, k);
    }

    @PostMapping("/reconciliations/{id}/return")
    Map<String, Object> returnToOpen(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BankingCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return reconciliations.returnToOpen(Actor.of(a), id, c, k);
    }

    @PostMapping("/reconciliations/{id}/delete")
    Map<String, Object> delete(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return reconciliations.delete(Actor.of(a), id, k);
    }

    @PostMapping("/reconciliations/{id}/reopen")
    Map<String, Object> reopen(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BankingCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return reconciliations.reopen(Actor.of(a), id, c, k);
    }
}
