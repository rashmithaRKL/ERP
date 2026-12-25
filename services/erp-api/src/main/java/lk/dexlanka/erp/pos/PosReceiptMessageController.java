package lk.dexlanka.erp.pos;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.notifications.NotificationCommands;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** V124: the till's digital receipt ({@link PosReceiptMessageService}). */
@RestController
@RequestMapping("/api/pos")
class PosReceiptMessageController {
    private final PosReceiptMessageService receipts;

    PosReceiptMessageController(PosReceiptMessageService receipts) {
        this.receipts = receipts;
    }

    @GetMapping("/sales/{id}/receipt-messages")
    Map<String, Object> messages(Authentication a, @PathVariable String id) {
        return receipts.messages(Actor.of(a), id);
    }

    @PostMapping("/sales/{id}/send-receipt")
    Map<String, Object> send(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody NotificationCommands.SendReceipt c,
            @RequestHeader("Idempotency-Key") String k) {
        return receipts.send(Actor.of(a), id, c, k);
    }
}
