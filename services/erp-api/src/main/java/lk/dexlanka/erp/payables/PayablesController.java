package lk.dexlanka.erp.payables;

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

@RestController
@RequestMapping("/api/payables")
class PayablesController {
    private final PayableInvoiceService invoices;
    private final SupplierPaymentService payments;
    private final PaymentRunService runs;
    private final PayablesQuery query;

    PayablesController(
            PayableInvoiceService invoices,
            SupplierPaymentService payments,
            PaymentRunService runs,
            PayablesQuery query) {
        this.invoices = invoices;
        this.payments = payments;
        this.runs = runs;
        this.query = query;
    }

    // ------------------------------------------------------------------ read model

    @GetMapping("/invoices")
    Map<String, Object> invoices(
            Authentication a,
            @RequestParam(defaultValue = "all") String status,
            @RequestParam(required = false) String supplierId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.invoices(Actor.of(a), status, supplierId, q, limit, before);
    }

    @GetMapping("/invoices/{id}")
    Map<String, Object> invoice(Authentication a, @PathVariable String id) {
        return query.invoice(Actor.of(a), id);
    }

    @GetMapping("/open-invoices")
    Map<String, Object> openInvoices(
            Authentication a, @RequestParam String supplierId, @RequestParam(required = false) String paymentId) {
        return query.openInvoices(Actor.of(a), supplierId, paymentId);
    }

    @GetMapping("/debit-notes")
    Map<String, Object> debitNotes(
            Authentication a,
            @RequestParam(required = false) String supplierId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.debitNotes(Actor.of(a), supplierId, q, limit, before);
    }

    @GetMapping("/debit-notes/{id}")
    Map<String, Object> debitNote(Authentication a, @PathVariable String id) {
        return query.debitNote(Actor.of(a), id);
    }

    @GetMapping("/payments")
    Map<String, Object> payments(
            Authentication a,
            @RequestParam(defaultValue = "all") String status,
            @RequestParam(required = false) String supplierId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.payments(Actor.of(a), status, supplierId, q, limit, before);
    }

    @GetMapping("/payments/{id}")
    Map<String, Object> payment(Authentication a, @PathVariable String id) {
        return query.payment(Actor.of(a), id);
    }

    @GetMapping("/payment-runs")
    Map<String, Object> runs(
            Authentication a,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.runs(Actor.of(a), limit, before);
    }

    @GetMapping("/payment-runs/proposal")
    Map<String, Object> proposal(
            Authentication a,
            @RequestParam String dueBy,
            @RequestParam(required = false) String supplierId,
            @RequestParam(required = false) BigDecimal minAmount,
            @RequestParam(required = false) BigDecimal maxAmount) {
        return query.proposal(Actor.of(a), dueBy, supplierId, minAmount, maxAmount);
    }

    @GetMapping("/payment-runs/{id}")
    Map<String, Object> run(Authentication a, @PathVariable String id) {
        return query.run(Actor.of(a), id);
    }

    @GetMapping("/payment-runs/{id}/export")
    ResponseEntity<String> exportRun(Authentication a, @PathVariable String id) {
        return csv(query.runCsv(Actor.of(a), id), "payment-run-" + id.substring(0, Math.min(8, id.length())) + ".csv");
    }

    @GetMapping("/ageing")
    Map<String, Object> ageing(Authentication a, @RequestParam(required = false) String asOf) {
        return query.ageing(Actor.of(a), asOf);
    }

    @GetMapping("/suppliers/{id}/open-items")
    Map<String, Object> openItems(
            Authentication a, @PathVariable String id, @RequestParam(required = false) String asOf) {
        return query.openItems(Actor.of(a), id, asOf);
    }

    @GetMapping("/suppliers/{id}/statement")
    Map<String, Object> statement(
            Authentication a, @PathVariable String id, @RequestParam String from, @RequestParam String to) {
        return query.statement(Actor.of(a), id, from, to);
    }

    @GetMapping("/suppliers/{id}/statement/export")
    ResponseEntity<String> exportStatement(
            Authentication a, @PathVariable String id, @RequestParam String from, @RequestParam String to) {
        return csv(query.statementCsv(Actor.of(a), id, from, to), "supplier-statement-" + from + "-to-" + to + ".csv");
    }

    @GetMapping("/policy")
    Map<String, Object> policy(Authentication a) {
        return query.policy(Actor.of(a));
    }

    @GetMapping("/accounts")
    Map<String, Object> accounts(Authentication a) {
        return query.accounts(Actor.of(a));
    }

    @GetMapping("/invoiceable-orders")
    Map<String, Object> invoiceableOrders(Authentication a) {
        return query.invoiceableOrders(Actor.of(a));
    }

    // ------------------------------------------------------------------ invoices and debit notes

    @PostMapping("/invoices")
    Map<String, Object> createExpense(
            Authentication a,
            @Valid @RequestBody PayablesCommands.ExpenseInvoice c,
            @RequestHeader("Idempotency-Key") String k) {
        return invoices.createExpense(Actor.of(a), c, k);
    }

    @PostMapping("/invoices/{id}/debit-notes")
    Map<String, Object> debitNote(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PayablesCommands.DebitNote c,
            @RequestHeader("Idempotency-Key") String k) {
        return invoices.debitNote(Actor.of(a), id, c, k);
    }

    @PostMapping("/debit-notes/{id}/apply")
    Map<String, Object> applyDebitNote(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PayablesCommands.Apply c,
            @RequestHeader("Idempotency-Key") String k) {
        return invoices.applyDebitNote(Actor.of(a), id, c, k);
    }

    // ------------------------------------------------------------------ payments

    @PostMapping("/payments")
    Map<String, Object> createPayment(
            Authentication a,
            @Valid @RequestBody PayablesCommands.Payment c,
            @RequestHeader("Idempotency-Key") String k) {
        return payments.create(Actor.of(a), c, k);
    }

    @PostMapping("/payments/{id}")
    Map<String, Object> updatePayment(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PayablesCommands.Payment c,
            @RequestHeader("Idempotency-Key") String k) {
        return payments.update(Actor.of(a), id, c, k);
    }

    @PostMapping("/payments/{id}/submit")
    Map<String, Object> submit(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return payments.submit(Actor.of(a), id, k);
    }

    @PostMapping("/payments/{id}/approve")
    Map<String, Object> approve(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return payments.approve(Actor.of(a), id, k);
    }

    @PostMapping("/payments/{id}/return")
    Map<String, Object> returnToDraft(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PayablesCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return payments.returnToDraft(Actor.of(a), id, c, k);
    }

    @PostMapping("/payments/{id}/cancel")
    Map<String, Object> cancel(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PayablesCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return payments.cancel(Actor.of(a), id, c, k);
    }

    @PostMapping("/payments/{id}/reverse")
    Map<String, Object> reverse(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PayablesCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return payments.reverse(Actor.of(a), id, c, k);
    }

    @PostMapping("/payments/{id}/apply")
    Map<String, Object> applyAdvance(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PayablesCommands.Apply c,
            @RequestHeader("Idempotency-Key") String k) {
        return payments.applyAdvance(Actor.of(a), id, c, k);
    }

    // ------------------------------------------------------------------ payment runs

    @PostMapping("/payment-runs")
    Map<String, Object> createRun(
            Authentication a, @Valid @RequestBody PayablesCommands.Run c, @RequestHeader("Idempotency-Key") String k) {
        return runs.create(Actor.of(a), c, k);
    }

    private static ResponseEntity<String> csv(String body, String name) {
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .body(body);
    }
}
