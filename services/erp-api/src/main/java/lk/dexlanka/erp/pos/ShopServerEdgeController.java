package lk.dexlanka.erp.pos;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * V126: the cloud endpoints of a paired shop server, outside {@code /api} on purpose. They take no session, cookie or
 * CSRF token: {@code Authorization: Bearer <device credential>} ({@link ShopServerEdgeSecurity}); pairing takes the
 * one-time pairing code instead. No workspace user, role or permission reaches them, and the device credential reaches
 * nothing under {@code /api} (no session there).
 */
@RestController
@RequestMapping("/edge-api/v1")
class ShopServerEdgeController {
    private final ShopServerEdgeService edge;

    ShopServerEdgeController(ShopServerEdgeService edge) {
        this.edge = edge;
    }

    @PostMapping("/pair")
    Map<String, Object> pair(@Valid @RequestBody ShopServerCommands.Pair c, HttpServletRequest request) {
        return edge.pair(c, request.getRemoteAddr());
    }

    @PostMapping("/heartbeat")
    Map<String, Object> heartbeat(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody ShopServerCommands.Heartbeat c,
            HttpServletRequest request) {
        return edge.heartbeat(edge.authenticate(authorization), c, request.getRemoteAddr());
    }

    @GetMapping("/pack")
    Map<String, Object> pack(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam String registerId) {
        return edge.pack(edge.authenticate(authorization), registerId);
    }

    @PostMapping("/blocks")
    Map<String, Object> block(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody ShopServerCommands.Block c) {
        return edge.block(edge.authenticate(authorization), c);
    }

    @PostMapping("/sales")
    Map<String, Object> forward(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody ShopServerCommands.Forward c) {
        return edge.forward(edge.authenticate(authorization), c);
    }

    @PostMapping("/syncs")
    Map<String, Object> finish(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody ShopServerCommands.Finish c) {
        return edge.finish(edge.authenticate(authorization), c);
    }
}
