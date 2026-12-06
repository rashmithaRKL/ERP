package lk.dexlanka.erp.costing;

import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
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
 * {@code /api/costing/**} (V51, core module): standard cost versions, work-center standard rates and overhead, and the
 * manufacturing-order variance read model (register, drill-down, roll-ups, audited CSV). ADMIN, FINANCE and PLANNER
 * act; VIEWER reads too.
 */
@RestController
@RequestMapping("/api/costing")
class CostingController {
    private final CostingQuery query;
    private final StandardCostService standards;

    CostingController(CostingQuery query, StandardCostService standards) {
        this.query = query;
        this.standards = standards;
    }

    // ------------------------------------------------------------------ standards

    @GetMapping("/standards")
    Map<String, Object> standards(
            Authentication a,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String itemId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.standards(Actor.of(a), status, itemId, q, limit, before);
    }

    @GetMapping("/standards/{id}")
    Map<String, Object> standard(Authentication a, @PathVariable String id) {
        return query.standard(Actor.of(a), id);
    }

    @PostMapping("/standards")
    Map<String, Object> create(
            Authentication a,
            @Valid @RequestBody CostingCommands.Standard c,
            @RequestHeader("Idempotency-Key") String k) {
        return standards.create(Actor.of(a), c, k);
    }

    @PostMapping("/standards/{id}")
    Map<String, Object> update(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody CostingCommands.Standard c,
            @RequestHeader("Idempotency-Key") String k) {
        return standards.update(Actor.of(a), id, c, k);
    }

    @PostMapping("/standards/{id}/approve")
    Map<String, Object> approve(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return standards.approve(Actor.of(a), id, k);
    }

    @PostMapping("/standards/{id}/cancel")
    Map<String, Object> cancel(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody CostingCommands.Reason c,
            @RequestHeader("Idempotency-Key") String k) {
        return standards.cancel(Actor.of(a), id, c, k);
    }

    @GetMapping("/items")
    Map<String, Object> items(
            Authentication a,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String coverage,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String after,
            @RequestParam(required = false) String before) {
        // The cursor is the last SKU of the previous page; `before` is accepted too, like the other keyset lists.
        return query.items(Actor.of(a), type, coverage, q, limit, after != null ? after : before);
    }

    @GetMapping("/proposal")
    Map<String, Object> proposal(Authentication a, @RequestParam String itemId) {
        return query.proposal(Actor.of(a), itemId);
    }

    // ------------------------------------------------------------------ work-center rates

    @GetMapping("/work-centers")
    Map<String, Object> workCenters(Authentication a) {
        return query.workCenters(Actor.of(a));
    }

    @PostMapping("/work-centers/{machineId}")
    Map<String, Object> rates(
            Authentication a,
            @PathVariable String machineId,
            @Valid @RequestBody CostingCommands.Rates c,
            @RequestHeader("Idempotency-Key") String k) {
        return standards.rates(Actor.of(a), machineId, c, k);
    }

    // ------------------------------------------------------------------ variances

    @GetMapping("/variances/orders")
    Map<String, Object> orders(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String productId,
            @RequestParam(required = false) String workCenterId,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "completed") String scope,
            @RequestParam(defaultValue = "false") boolean unfavourable,
            @RequestParam(required = false) BigDecimal minPct,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.orders(
                Actor.of(a),
                new CostingQuery.Filter(from, to, productId, workCenterId, type, scope, unfavourable, minPct),
                limit,
                before);
    }

    @GetMapping("/variances/orders/export")
    ResponseEntity<String> export(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String productId,
            @RequestParam(required = false) String workCenterId,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "completed") String scope,
            @RequestParam(defaultValue = "false") boolean unfavourable,
            @RequestParam(required = false) BigDecimal minPct) {
        var actor = Actor.of(a);
        var filter = new CostingQuery.Filter(from, to, productId, workCenterId, type, scope, unfavourable, minPct);
        String body = query.csv(actor, filter);
        standards.recordExport(actor, filter);
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"cost-variances.csv\"")
                .body(body);
    }

    @GetMapping("/variances/orders/{id}")
    Map<String, Object> order(Authentication a, @PathVariable String id) {
        return query.order(Actor.of(a), id);
    }

    @GetMapping("/variances/rollup")
    Map<String, Object> rollup(
            Authentication a,
            @RequestParam(defaultValue = "month") String groupBy,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String productId,
            @RequestParam(required = false) String workCenterId,
            @RequestParam(defaultValue = "completed") String scope) {
        return query.rollup(
                Actor.of(a),
                groupBy,
                new CostingQuery.Filter(from, to, productId, workCenterId, null, scope, false, null));
    }
}
