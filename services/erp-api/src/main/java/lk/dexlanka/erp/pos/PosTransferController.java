package lk.dexlanka.erp.pos;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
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
 * V118 bank-transfer verification. The till side is in the POS module ({@code /api/pos/bank-transfer-methods},
 * {@code /api/pos/bank-transfers}); verification against the bank statement and its settings are finance work in the
 * FINANCE module ({@code /api/banking/pos-transfer-settings}, {@code /api/banking/pos-transfers/**}). Writes need an
 * {@code Idempotency-Key}.
 */
@RestController
@RequestMapping("/api")
class PosTransferController {
    private final PosTransferQuery query;
    private final PosTransferService transfers;

    PosTransferController(PosTransferQuery query, PosTransferService transfers) {
        this.query = query;
        this.transfers = transfers;
    }

    // ------------------------------------------------------------------ point of sale

    @GetMapping("/pos/bank-transfer-methods")
    Map<String, Object> methods(Authentication a, @RequestParam(required = false) String sessionId) {
        return query.methods(Actor.of(a), sessionId);
    }

    @GetMapping("/pos/bank-transfers")
    Map<String, Object> list(
            Authentication a,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String sessionId,
            @RequestParam(required = false) String registerId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.list(Actor.of(a), status, sessionId, registerId, q, limit, before);
    }

    @GetMapping("/pos/bank-transfers/{id}")
    Map<String, Object> detail(Authentication a, @PathVariable String id) {
        return query.detail(Actor.of(a), id);
    }

    // ------------------------------------------------------------------ finance

    @GetMapping("/banking/pos-transfer-settings")
    Map<String, Object> settings(Authentication a) {
        return query.settings(Actor.of(a));
    }

    @PostMapping("/banking/pos-transfer-settings/{methodId}")
    Map<String, Object> configure(
            Authentication a,
            @PathVariable String methodId,
            @Valid @RequestBody PosTransferCommands.Settings c,
            @RequestHeader("Idempotency-Key") String k) {
        return transfers.configure(Actor.of(a), methodId, c, k);
    }

    @GetMapping("/banking/pos-transfers/{id}/candidates")
    Map<String, Object> candidates(Authentication a, @PathVariable String id) {
        return query.candidates(Actor.of(a), id);
    }

    @PostMapping("/banking/pos-transfers/{id}/verify")
    Map<String, Object> verify(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosTransferCommands.Verify c,
            @RequestHeader("Idempotency-Key") String k) {
        return transfers.verify(Actor.of(a), id, c, k);
    }

    @PostMapping("/banking/pos-transfers/{id}/reject")
    Map<String, Object> reject(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosTransferCommands.Reject c,
            @RequestHeader("Idempotency-Key") String k) {
        return transfers.reject(Actor.of(a), id, c, k);
    }

    @PostMapping("/banking/pos-transfers/expire")
    Map<String, Object> expire(
            Authentication a,
            @Valid @RequestBody PosTransferCommands.Expire c,
            @RequestHeader("Idempotency-Key") String k) {
        return transfers.expire(Actor.of(a), c, k);
    }
}
