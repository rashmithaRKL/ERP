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
 * {@code /api/receivables/refunds/**} and {@code /api/receivables/write-offs/**} (V46): customer refunds of receipt
 * advances and invoice write-offs with approval. FINANCE and ADMIN only (reads included).
 */
@RestController
@RequestMapping("/api/receivables")
class SettlementController {
    private final SettlementQuery query;
    private final RefundService refunds;
    private final WriteOffService writeOffs;

    SettlementController(SettlementQuery query, RefundService refunds, WriteOffService writeOffs) {
        this.query = query;
        this.refunds = refunds;
        this.writeOffs = writeOffs;
    }

    // ------------------------------------------------------------------ refunds

    @GetMapping("/refunds")
    Map<String, Object> refunds(
            Authentication a,
            @RequestParam(defaultValue = "all") String status,
            @RequestParam(required = false) String customerId,
            @RequestParam(required = false) String receiptId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.refunds(Actor.of(a), status, customerId, receiptId, q, limit, before);
    }

    @GetMapping("/refunds/export")
    ResponseEntity<String> exportRefunds(
            Authentication a,
            @RequestParam(defaultValue = "all") String status,
            @RequestParam(required = false) String customerId,
            @RequestParam(required = false) String receiptId,
            @RequestParam(required = false) String q) {
        return csv(query.refundsCsv(Actor.of(a), status, customerId, receiptId, q), "customer-refunds");
    }

    @GetMapping("/refunds/{id}")
    Map<String, Object> refund(Authentication a, @PathVariable String id) {
        return query.refund(Actor.of(a), id);
    }

    @PostMapping("/refunds")
    Map<String, Object> recordRefund(
            Authentication a,
            @Valid @RequestBody SettlementCommands.Refund c,
            @RequestHeader("Idempotency-Key") String k) {
        return refunds.record(Actor.of(a), c, k);
    }

    @PostMapping("/refunds/{id}/reverse")
    Map<String, Object> reverseRefund(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody ReceivablesCommands.Reverse c,
            @RequestHeader("Idempotency-Key") String k) {
        return refunds.reverse(Actor.of(a), id, c, k);
    }

    // ------------------------------------------------------------------ write-offs

    @GetMapping("/write-offs")
    Map<String, Object> writeOffs(
            Authentication a,
            @RequestParam(defaultValue = "all") String status,
            @RequestParam(required = false) String customerId,
            @RequestParam(required = false) String invoiceId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.writeOffs(Actor.of(a), status, customerId, invoiceId, q, limit, before);
    }

    @GetMapping("/write-offs/export")
    ResponseEntity<String> exportWriteOffs(
            Authentication a,
            @RequestParam(defaultValue = "all") String status,
            @RequestParam(required = false) String customerId,
            @RequestParam(required = false) String invoiceId,
            @RequestParam(required = false) String q) {
        return csv(query.writeOffsCsv(Actor.of(a), status, customerId, invoiceId, q), "customer-write-offs");
    }

    @GetMapping("/write-offs/policy")
    Map<String, Object> writeOffPolicy(Authentication a) {
        return query.policy(Actor.of(a));
    }

    @GetMapping("/write-offs/small-balances")
    Map<String, Object> smallBalances(
            Authentication a,
            @RequestParam String maxAmount,
            @RequestParam(required = false) String customerId,
            @RequestParam(required = false) String date) {
        return query.smallBalances(Actor.of(a), maxAmount, customerId, date);
    }

    @GetMapping("/write-offs/{id}")
    Map<String, Object> writeOff(Authentication a, @PathVariable String id) {
        return query.writeOff(Actor.of(a), id);
    }

    @PostMapping("/write-offs")
    Map<String, Object> createWriteOff(
            Authentication a,
            @Valid @RequestBody SettlementCommands.WriteOff c,
            @RequestHeader("Idempotency-Key") String k) {
        return writeOffs.create(Actor.of(a), c, k);
    }

    @PostMapping("/write-offs/small-balances")
    Map<String, Object> writeOffSmallBalances(
            Authentication a,
            @Valid @RequestBody SettlementCommands.SmallBalances c,
            @RequestHeader("Idempotency-Key") String k) {
        return writeOffs.smallBalances(Actor.of(a), c, k);
    }

    @PostMapping("/write-offs/{id}")
    Map<String, Object> updateWriteOff(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody SettlementCommands.WriteOff c,
            @RequestHeader("Idempotency-Key") String k) {
        return writeOffs.update(Actor.of(a), id, c, k);
    }

    @PostMapping("/write-offs/{id}/submit")
    Map<String, Object> submitWriteOff(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return writeOffs.submit(Actor.of(a), id, k);
    }

    @PostMapping("/write-offs/{id}/approve")
    Map<String, Object> approveWriteOff(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return writeOffs.approve(Actor.of(a), id, k);
    }

    @PostMapping("/write-offs/{id}/return")
    Map<String, Object> returnWriteOff(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody ReceivablesCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return writeOffs.returnToDraft(Actor.of(a), id, c, k);
    }

    @PostMapping("/write-offs/{id}/cancel")
    Map<String, Object> cancelWriteOff(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody ReceivablesCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return writeOffs.cancel(Actor.of(a), id, c, k);
    }

    @PostMapping("/write-offs/{id}/reverse")
    Map<String, Object> reverseWriteOff(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody ReceivablesCommands.Reverse c,
            @RequestHeader("Idempotency-Key") String k) {
        return writeOffs.reverse(Actor.of(a), id, c, k);
    }

    private static ResponseEntity<String> csv(String body, String prefix) {
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + prefix + "-" + Store.today() + ".csv\"")
                .body(body);
    }
}
