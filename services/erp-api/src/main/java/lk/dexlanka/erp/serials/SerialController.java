package lk.dexlanka.erp.serials;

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

/** {@code /api/serials/**} (V112, MB-6b): serial settings, registration, transfers, statuses, warranties and reads. */
@RestController
@RequestMapping("/api/serials")
class SerialController {
    private final SerialService service;
    private final SerialQuery query;

    SerialController(SerialService service, SerialQuery query) {
        this.service = service;
        this.query = query;
    }

    @PostMapping("/items/{itemId}/settings")
    Map<String, Object> settings(
            Authentication a,
            @PathVariable String itemId,
            @Valid @RequestBody SerialCommands.Settings c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.settings(Actor.of(a), itemId, c, k);
    }

    @PostMapping("/registrations")
    Map<String, Object> register(
            Authentication a,
            @Valid @RequestBody SerialCommands.Registration c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.register(Actor.of(a), c, k);
    }

    @PostMapping("/transfers/{transferId}")
    Map<String, Object> assignTransfer(
            Authentication a,
            @PathVariable String transferId,
            @Valid @RequestBody SerialCommands.TransferSerials c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.assignTransfer(Actor.of(a), transferId, c, k);
    }

    @PostMapping("/units/{unitId}/status")
    Map<String, Object> status(
            Authentication a,
            @PathVariable String unitId,
            @Valid @RequestBody SerialCommands.Status c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.status(Actor.of(a), unitId, c, k);
    }

    @PostMapping("/warranties/{warrantyId}/customer")
    Map<String, Object> warrantyCustomer(
            Authentication a,
            @PathVariable String warrantyId,
            @Valid @RequestBody SerialCommands.WarrantyCustomer c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.warrantyCustomer(Actor.of(a), warrantyId, c, k);
    }

    @GetMapping("/units")
    Map<String, Object> units(
            Authentication a,
            @RequestParam(required = false) String itemId,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.units(Actor.of(a), itemId, warehouseId, status, q, limit, before);
    }

    @GetMapping("/units/{unitId}")
    Map<String, Object> unit(Authentication a, @PathVariable String unitId) {
        return query.unit(Actor.of(a), unitId);
    }

    @GetMapping("/lookup")
    Map<String, Object> lookup(Authentication a, @RequestParam String serial) {
        return query.lookup(Actor.of(a), serial);
    }

    @GetMapping("/check")
    Map<String, Object> check(
            Authentication a,
            @RequestParam String itemId,
            @RequestParam String serial,
            @RequestParam(required = false) String warehouseId) {
        return query.check(Actor.of(a), itemId, serial, warehouseId);
    }

    @GetMapping("/pending-lots")
    Map<String, Object> pendingLots(Authentication a) {
        return query.pendingLots(Actor.of(a));
    }

    @GetMapping("/transfers/{transferId}")
    Map<String, Object> transfer(Authentication a, @PathVariable String transferId) {
        return query.transfer(Actor.of(a), transferId);
    }
}
