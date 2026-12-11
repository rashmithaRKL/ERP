package lk.dexlanka.erp.sales;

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
import org.springframework.web.bind.annotation.RestController;

/** EP-1c credit control: the tenant credit policy, a customer's credit position and credit overrides. */
@RestController
@RequestMapping("/api/sales")
class CreditController {
    private final CreditControl credit;

    CreditController(CreditControl credit) {
        this.credit = credit;
    }

    @GetMapping("/credit-policy")
    Map<String, Object> policy(Authentication a) {
        return credit.settings(Actor.of(a));
    }

    @PostMapping("/credit-policy")
    Map<String, Object> setPolicy(
            Authentication a, @Valid @RequestBody CreditCommands.Policy c, @RequestHeader("Idempotency-Key") String k) {
        return credit.setPolicy(Actor.of(a), c, k);
    }

    @GetMapping("/credit/customers/{id}")
    Map<String, Object> customer(Authentication a, @PathVariable String id) {
        return credit.customer(Actor.of(a), id);
    }

    @PostMapping("/orders/{id}/credit-override")
    Map<String, Object> override(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody CreditCommands.OverrideReason c,
            @RequestHeader("Idempotency-Key") String k) {
        return credit.override(Actor.of(a), id, c, k);
    }
}
