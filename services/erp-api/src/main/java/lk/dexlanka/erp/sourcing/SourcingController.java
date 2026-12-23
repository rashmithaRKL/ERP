package lk.dexlanka.erp.sourcing;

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

/** V111 (MB-6d) item suppliers, stock levels, substitutes, compatibility, lifecycle and reorder suggestions. */
@RestController
@RequestMapping("/api")
class SourcingController {
    private final SourcingQuery query;
    private final SupplierLinkService suppliers;
    private final StockLevelService levels;
    private final SubstitutionService substitutions;
    private final LifecycleService lifecycle;

    SourcingController(
            SourcingQuery query,
            SupplierLinkService suppliers,
            StockLevelService levels,
            SubstitutionService substitutions,
            LifecycleService lifecycle) {
        this.query = query;
        this.suppliers = suppliers;
        this.levels = levels;
        this.substitutions = substitutions;
        this.lifecycle = lifecycle;
    }

    // ------------------------------------------------------------------ reads

    @GetMapping("/items/{id}/sourcing")
    Map<String, Object> sourcing(Authentication a, @PathVariable String id) {
        return query.detail(Actor.of(a), id);
    }

    @GetMapping("/items/stock-levels")
    Map<String, Object> stockLevels(
            Authentication a,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "false") boolean belowOnly,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String after) {
        return query.stockLevels(Actor.of(a), warehouseId, q, belowOnly, limit, after);
    }

    @GetMapping("/items/compatibility/search")
    Map<String, Object> compatibility(
            Authentication a, @RequestParam String q, @RequestParam(defaultValue = "50") int limit) {
        return query.compatibilitySearch(Actor.of(a), q, limit);
    }

    @GetMapping("/purchases/reorder-suggestions")
    Map<String, Object> suggestions(
            Authentication a,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(required = false) String supplierId,
            @RequestParam(defaultValue = "false") boolean includePhaseOut,
            @RequestParam(defaultValue = "500") int limit) {
        return query.suggestions(Actor.of(a), warehouseId, supplierId, includePhaseOut, limit);
    }

    // ------------------------------------------------------------------ supplier links

    @PostMapping("/items/{id}/suppliers")
    Map<String, Object> addSupplier(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody SourcingCommands.SupplierLink c,
            @RequestHeader("Idempotency-Key") String k) {
        return suppliers.add(Actor.of(a), id, c, k);
    }

    @PostMapping("/items/{id}/suppliers/{linkId}")
    Map<String, Object> updateSupplier(
            Authentication a,
            @PathVariable String id,
            @PathVariable String linkId,
            @Valid @RequestBody SourcingCommands.SupplierLink c,
            @RequestHeader("Idempotency-Key") String k) {
        return suppliers.update(Actor.of(a), id, linkId, c, k);
    }

    @PostMapping("/items/{id}/suppliers/{linkId}/preferred")
    Map<String, Object> preferSupplier(
            Authentication a,
            @PathVariable String id,
            @PathVariable String linkId,
            @RequestHeader("Idempotency-Key") String k) {
        return suppliers.prefer(Actor.of(a), id, linkId, k);
    }

    @PostMapping("/items/{id}/suppliers/{linkId}/remove")
    Map<String, Object> removeSupplier(
            Authentication a,
            @PathVariable String id,
            @PathVariable String linkId,
            @RequestHeader("Idempotency-Key") String k) {
        return suppliers.remove(Actor.of(a), id, linkId, k);
    }

    // ------------------------------------------------------------------ stock levels

    @PostMapping("/items/{id}/stock-levels")
    Map<String, Object> setLevels(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody SourcingCommands.StockLevel c,
            @RequestHeader("Idempotency-Key") String k) {
        return levels.set(Actor.of(a), id, c, k);
    }

    @PostMapping("/items/{id}/stock-levels/{warehouseId}/remove")
    Map<String, Object> removeLevels(
            Authentication a,
            @PathVariable String id,
            @PathVariable String warehouseId,
            @RequestHeader("Idempotency-Key") String k) {
        return levels.remove(Actor.of(a), id, warehouseId, k);
    }

    // ------------------------------------------------------------------ substitutes and compatibility

    @PostMapping("/items/{id}/substitutes")
    Map<String, Object> addSubstitute(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody SourcingCommands.Substitute c,
            @RequestHeader("Idempotency-Key") String k) {
        return substitutions.addSubstitute(Actor.of(a), id, c, k);
    }

    @PostMapping("/items/{id}/substitutes/{entryId}")
    Map<String, Object> updateSubstitute(
            Authentication a,
            @PathVariable String id,
            @PathVariable String entryId,
            @Valid @RequestBody SourcingCommands.Substitute c,
            @RequestHeader("Idempotency-Key") String k) {
        return substitutions.updateSubstitute(Actor.of(a), id, entryId, c, k);
    }

    @PostMapping("/items/{id}/substitutes/{entryId}/remove")
    Map<String, Object> removeSubstitute(
            Authentication a,
            @PathVariable String id,
            @PathVariable String entryId,
            @RequestHeader("Idempotency-Key") String k) {
        return substitutions.removeSubstitute(Actor.of(a), id, entryId, k);
    }

    @PostMapping("/items/{id}/compatibility")
    Map<String, Object> addCompatibility(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody SourcingCommands.Compatibility c,
            @RequestHeader("Idempotency-Key") String k) {
        return substitutions.addCompatibility(Actor.of(a), id, c, k);
    }

    @PostMapping("/items/{id}/compatibility/{entryId}/remove")
    Map<String, Object> removeCompatibility(
            Authentication a,
            @PathVariable String id,
            @PathVariable String entryId,
            @RequestHeader("Idempotency-Key") String k) {
        return substitutions.removeCompatibility(Actor.of(a), id, entryId, k);
    }

    // ------------------------------------------------------------------ lifecycle

    @PostMapping("/items/{id}/lifecycle")
    Map<String, Object> lifecycle(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody SourcingCommands.Lifecycle c,
            @RequestHeader("Idempotency-Key") String k) {
        return lifecycle.change(Actor.of(a), id, c, k);
    }
}
