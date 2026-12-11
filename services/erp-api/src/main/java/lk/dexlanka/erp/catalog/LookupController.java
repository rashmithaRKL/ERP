package lk.dexlanka.erp.catalog;

import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** EP-1e: picker search over partners and items ({@link LookupQuery}). */
@RestController
@RequestMapping("/api/lookups")
class LookupController {
    private final LookupQuery query;

    LookupController(LookupQuery query) {
        this.query = query;
    }

    @GetMapping("/partners")
    Map<String, Object> partners(
            Authentication a,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String active,
            @RequestParam(required = false) String id,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String after) {
        return query.partners(Actor.of(a), q, type, active, id, limit, after);
    }

    @GetMapping("/items")
    Map<String, Object> items(
            Authentication a,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String active,
            @RequestParam(required = false) String id,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String after) {
        return query.items(Actor.of(a), q, type, active, id, limit, after);
    }
}
