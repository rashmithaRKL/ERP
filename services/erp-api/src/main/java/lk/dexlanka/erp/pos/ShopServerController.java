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
import org.springframework.web.bind.annotation.RestController;

/** V126: Point of sale → Setup → Shop servers (ADMIN manages; the back office reads). */
@RestController
@RequestMapping("/api/pos/shop-servers")
class ShopServerController {
    private final ShopServerService servers;

    ShopServerController(ShopServerService servers) {
        this.servers = servers;
    }

    @GetMapping
    Map<String, Object> list(Authentication a) {
        return servers.list(Actor.of(a));
    }

    @GetMapping("/{id}")
    Map<String, Object> detail(Authentication a, @PathVariable String id) {
        return servers.detail(Actor.of(a), id);
    }

    @PostMapping
    Map<String, Object> create(
            Authentication a,
            @Valid @RequestBody ShopServerCommands.Create c,
            @RequestHeader("Idempotency-Key") String k) {
        return servers.create(Actor.of(a), c, k);
    }

    @PostMapping("/{id}/pairing-code")
    Map<String, Object> pairingCode(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody ShopServerCommands.PairingCode c,
            @RequestHeader("Idempotency-Key") String k) {
        return servers.pairingCode(Actor.of(a), id, c, k);
    }

    @PostMapping("/{id}/revoke")
    Map<String, Object> revoke(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody ShopServerCommands.Revoke c,
            @RequestHeader("Idempotency-Key") String k) {
        return servers.revoke(Actor.of(a), id, c, k);
    }
}
