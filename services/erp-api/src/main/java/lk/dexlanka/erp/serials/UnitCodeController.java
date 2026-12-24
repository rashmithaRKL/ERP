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

/** {@code /api/serials/**} unit barcodes (V122): scanned and generated unit codes, label printing and the code list. */
@RestController
@RequestMapping("/api/serials")
class UnitCodeController {
    private final UnitCodeService service;
    private final UnitCodeQuery query;

    UnitCodeController(UnitCodeService service, UnitCodeQuery query) {
        this.service = service;
        this.query = query;
    }

    @PostMapping("/items/{itemId}/unit-codes")
    Map<String, Object> add(
            Authentication a,
            @PathVariable String itemId,
            @Valid @RequestBody UnitCodeCommands.Add c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.add(Actor.of(a), itemId, c, k);
    }

    @PostMapping("/items/{itemId}/unit-codes/generate")
    Map<String, Object> generate(
            Authentication a,
            @PathVariable String itemId,
            @Valid @RequestBody UnitCodeCommands.Generate c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.generate(Actor.of(a), itemId, c, k);
    }

    @PostMapping("/unit-codes/printed")
    Map<String, Object> printed(
            Authentication a,
            @Valid @RequestBody UnitCodeCommands.Printed c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.printed(Actor.of(a), c, k);
    }

    @GetMapping("/items/{itemId}/unit-codes")
    Map<String, Object> list(
            Authentication a,
            @PathVariable String itemId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String printed,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(required = false) String after) {
        return query.list(Actor.of(a), itemId, status, printed, q, limit, after);
    }

    @GetMapping("/items/{itemId}/unit-codes/check")
    Map<String, Object> check(Authentication a, @PathVariable String itemId, @RequestParam String code) {
        return query.check(Actor.of(a), itemId, code);
    }
}
