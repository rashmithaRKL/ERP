package lk.dexlanka.erp.receivables;

import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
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
 * {@code /api/receivables/**} (V26): customer invoices, credit notes, cash receipts, customer balances, ageing and
 * statements. FINANCE and ADMIN act; SALES reads and prepares draft invoices.
 */
@RestController
@RequestMapping("/api/receivables")
class ReceivablesController {
    private final ReceivablesQuery query;
    private final StatementQuery statements;
    private final InvoiceService invoices;
    private final CreditNoteService creditNotes;
    private final ReceiptService receipts;

    ReceivablesController(
            ReceivablesQuery query,
            StatementQuery statements,
            InvoiceService invoices,
            CreditNoteService creditNotes,
            ReceiptService receipts) {
        this.query = query;
        this.statements = statements;
        this.invoices = invoices;
        this.creditNotes = creditNotes;
        this.receipts = receipts;
    }

    // ------------------------------------------------------------------ invoices

    @GetMapping("/invoices")
    Map<String, Object> invoices(
            Authentication a,
            @RequestParam(defaultValue = "all") String status,
            @RequestParam(required = false) String customerId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.invoices(Actor.of(a), status, customerId, q, from, to, limit, before);
    }

    @GetMapping("/invoices/{id}")
    Map<String, Object> invoice(Authentication a, @PathVariable String id) {
        return query.invoice(Actor.of(a), id);
    }

    @GetMapping("/uninvoiced")
    Map<String, Object> uninvoiced(
            Authentication a,
            @RequestParam(required = false) String customerId,
            @RequestParam(required = false) String invoiceId,
            @RequestParam(required = false) String q) {
        return query.uninvoiced(Actor.of(a), customerId, invoiceId, q);
    }

    @PostMapping("/invoices/preview")
    Map<String, Object> preview(
            Authentication a,
            @RequestParam(required = false) String invoiceId,
            @Valid @RequestBody ReceivablesCommands.Invoice c) {
        return invoices.preview(Actor.of(a), c, invoiceId == null || invoiceId.isBlank() ? null : invoiceId);
    }

    @PostMapping("/invoices")
    Map<String, Object> createInvoice(
            Authentication a,
            @Valid @RequestBody ReceivablesCommands.Invoice c,
            @RequestHeader("Idempotency-Key") String k) {
        return invoices.create(Actor.of(a), c, k);
    }

    @PostMapping("/invoices/{id}")
    Map<String, Object> updateInvoice(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody ReceivablesCommands.Invoice c,
            @RequestHeader("Idempotency-Key") String k) {
        return invoices.update(Actor.of(a), id, c, k);
    }

    @PostMapping("/invoices/{id}/post")
    Map<String, Object> postInvoice(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return invoices.post(Actor.of(a), id, k);
    }

    @PostMapping("/invoices/{id}/cancel")
    Map<String, Object> cancelInvoice(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody ReceivablesCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return invoices.cancel(Actor.of(a), id, c, k);
    }

    // ------------------------------------------------------------------ credit notes

    @GetMapping("/credit-notes")
    Map<String, Object> creditNotes(
            Authentication a,
            @RequestParam(defaultValue = "all") String kind,
            @RequestParam(required = false) String customerId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.creditNotes(Actor.of(a), kind, customerId, q, limit, before);
    }

    @GetMapping("/credit-notes/{id}")
    Map<String, Object> creditNote(Authentication a, @PathVariable String id) {
        return query.creditNote(Actor.of(a), id);
    }

    @PostMapping("/credit-notes")
    Map<String, Object> issueCreditNote(
            Authentication a,
            @Valid @RequestBody ReceivablesCommands.CreditNote c,
            @RequestHeader("Idempotency-Key") String k) {
        return creditNotes.issue(Actor.of(a), c, k);
    }

    // ------------------------------------------------------------------ receipts

    @GetMapping("/receipts")
    Map<String, Object> receipts(
            Authentication a,
            @RequestParam(defaultValue = "all") String status,
            @RequestParam(required = false) String customerId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.receipts(Actor.of(a), status, customerId, q, limit, before);
    }

    @GetMapping("/receipts/{id}")
    Map<String, Object> receipt(Authentication a, @PathVariable String id) {
        return query.receipt(Actor.of(a), id);
    }

    @PostMapping("/receipts")
    Map<String, Object> recordReceipt(
            Authentication a,
            @Valid @RequestBody ReceivablesCommands.Receipt c,
            @RequestHeader("Idempotency-Key") String k) {
        return receipts.record(Actor.of(a), c, k);
    }

    @PostMapping("/receipts/{id}/allocate")
    Map<String, Object> allocate(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody ReceivablesCommands.Apply c,
            @RequestHeader("Idempotency-Key") String k) {
        return receipts.allocate(Actor.of(a), id, c, k);
    }

    @PostMapping("/receipts/{id}/reverse")
    Map<String, Object> reverse(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody ReceivablesCommands.Reverse c,
            @RequestHeader("Idempotency-Key") String k) {
        return receipts.reverse(Actor.of(a), id, c, k);
    }

    // ------------------------------------------------------------------ customers: balances, ageing, statements

    @GetMapping("/customers")
    Map<String, Object> ageing(
            Authentication a,
            @RequestParam(required = false) String asOf,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "false") boolean all,
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(required = false) String before) {
        return statements.ageing(Actor.of(a), asOf, q, all, limit, before);
    }

    @GetMapping("/customers/{id}/open-items")
    Map<String, Object> openItems(Authentication a, @PathVariable String id) {
        return query.openItems(Actor.of(a), id);
    }

    @GetMapping("/customers/{id}/statement")
    Map<String, Object> statement(
            Authentication a,
            @PathVariable String id,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        return statements.statement(Actor.of(a), id, from, to);
    }

    @GetMapping("/customers/{id}/statement/export")
    ResponseEntity<String> exportStatement(
            Authentication a,
            @PathVariable String id,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        String body = statements.statementCsv(Actor.of(a), id, from, to);
        String name = "customer-statement-" + (to == null || to.isBlank() ? Store.today() : to) + ".csv";
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .body(body);
    }
}
