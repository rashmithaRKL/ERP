package lk.dexlanka.erp.pos;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code /api/pos/insights/**}: the till's recent and frequent items and the stock and browse attributes of the items
 * on screen (TILL roles on a register they may sell on; {@link PosCatalogInsights}). Read-only.
 */
@RestController
@RequestMapping("/api/pos/insights")
class PosInsightsController {
    private final PosCatalogInsights insights;

    PosInsightsController(PosCatalogInsights insights) {
        this.insights = insights;
    }

    @GetMapping("/items")
    Map<String, Object> items(
            Authentication a, @RequestParam String registerId, @RequestParam(defaultValue = "12") int limit) {
        return insights.items(Actor.of(a), registerId, limit);
    }

    @GetMapping("/details")
    Map<String, Object> details(Authentication a, @RequestParam String registerId, @RequestParam List<String> itemIds) {
        return insights.details(Actor.of(a), registerId, itemIds);
    }
}
