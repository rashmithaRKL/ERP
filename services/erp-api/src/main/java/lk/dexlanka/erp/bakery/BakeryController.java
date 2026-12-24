package lk.dexlanka.erp.bakery;

import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * V125 bake plan and recipe margins ({@code /api/bakery/**}, the Inventory module). Writes need an {@code
 * Idempotency-Key}.
 */
@RestController
@RequestMapping("/api/bakery")
class BakeryController {
    private final BakeryQuery query;
    private final BakePlanService plans;
    private final BakeryService bakery;

    BakeryController(BakeryQuery query, BakePlanService plans, BakeryService bakery) {
        this.query = query;
        this.plans = plans;
        this.bakery = bakery;
    }

    // ------------------------------------------------------------------ bake plan

    @GetMapping("/plan")
    Map<String, Object> plan(
            Authentication a,
            @RequestParam(required = false) String date,
            @RequestParam(required = false) String warehouseId) {
        return query.plan(Actor.of(a), date, warehouseId);
    }

    @GetMapping("/plan/needs")
    Map<String, Object> needs(
            Authentication a,
            @RequestParam(name = "item", defaultValue = "") List<String> items,
            @RequestParam(name = "quantity", defaultValue = "") List<BigDecimal> quantities) {
        return query.needs(Actor.of(a), items, quantities);
    }

    @PostMapping("/plans")
    Map<String, Object> confirm(
            Authentication a,
            @Valid @RequestBody BakeryCommands.ConfirmPlan body,
            @RequestHeader("Idempotency-Key") String key) {
        return plans.confirm(Actor.of(a), body, key);
    }

    @PostMapping("/plans/{id}/cancel")
    Map<String, Object> cancel(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String key) {
        return plans.cancel(Actor.of(a), id, key);
    }

    @PostMapping("/plans/{id}/bake")
    Map<String, Object> bake(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BakeryCommands.RecordBake body,
            @RequestHeader("Idempotency-Key") String key) {
        return plans.recordBake(Actor.of(a), id, body, key);
    }

    @PostMapping("/plans/{id}/production-orders")
    Map<String, Object> productionOrders(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BakeryCommands.ProductionOrders body,
            @RequestHeader("Idempotency-Key") String key) {
        return plans.productionOrders(Actor.of(a), id, body, key);
    }

    @PostMapping("/plans/{id}/purchase-draft")
    Map<String, Object> purchaseDraft(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String key) {
        return plans.purchaseDraft(Actor.of(a), id, key);
    }

    @GetMapping("/results")
    Map<String, Object> results(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String warehouseId) {
        return query.results(Actor.of(a), from, to, warehouseId);
    }

    // ------------------------------------------------------------------ recipes, calendar, settings

    @GetMapping("/recipes")
    Map<String, Object> recipes(Authentication a) {
        return query.recipes(Actor.of(a));
    }

    @PutMapping("/recipes")
    Map<String, Object> saveRecipe(
            Authentication a,
            @Valid @RequestBody BakeryCommands.Recipe body,
            @RequestHeader("Idempotency-Key") String key) {
        return bakery.saveRecipe(Actor.of(a), body, key);
    }

    @DeleteMapping("/recipes/{itemId}")
    Map<String, Object> removeRecipe(
            Authentication a, @PathVariable String itemId, @RequestHeader("Idempotency-Key") String key) {
        return bakery.removeRecipe(Actor.of(a), itemId, key);
    }

    @GetMapping("/calendar")
    Map<String, Object> calendar(
            Authentication a, @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return query.calendar(Actor.of(a), from, to);
    }

    @PutMapping("/calendar")
    Map<String, Object> saveDay(
            Authentication a,
            @Valid @RequestBody BakeryCommands.CalendarDay body,
            @RequestHeader("Idempotency-Key") String key) {
        return bakery.saveDay(Actor.of(a), body, key);
    }

    @DeleteMapping("/calendar/{date}")
    Map<String, Object> removeDay(
            Authentication a, @PathVariable String date, @RequestHeader("Idempotency-Key") String key) {
        return bakery.removeDay(Actor.of(a), date, key);
    }

    @GetMapping("/settings")
    Map<String, Object> settings(Authentication a) {
        return query.settings(Actor.of(a));
    }

    @PutMapping("/settings")
    Map<String, Object> saveSettings(
            Authentication a,
            @Valid @RequestBody BakeryCommands.Settings body,
            @RequestHeader("Idempotency-Key") String key) {
        return bakery.saveSettings(Actor.of(a), body, key);
    }

    @PostMapping("/sales-history")
    Map<String, Object> importHistory(
            Authentication a,
            @Valid @RequestBody BakeryCommands.HistoryImport body,
            @RequestHeader("Idempotency-Key") String key) {
        return bakery.importHistory(Actor.of(a), body, key);
    }

    // ------------------------------------------------------------------ margins

    @GetMapping("/margins")
    Map<String, Object> margins(Authentication a, @RequestParam(required = false) String method) {
        return query.margins(Actor.of(a), method);
    }

    @GetMapping("/margins/what-if")
    Map<String, Object> whatIf(
            Authentication a,
            @RequestParam(name = "item", defaultValue = "") List<String> items,
            @RequestParam(name = "cost", defaultValue = "") List<BigDecimal> costs,
            @RequestParam(required = false) BigDecimal target,
            @RequestParam(required = false) String method) {
        return query.whatIf(Actor.of(a), items, costs, target, method);
    }

    @PostMapping("/margins/recompute")
    Map<String, Object> recompute(Authentication a, @RequestHeader("Idempotency-Key") String key) {
        return bakery.recomputeMargins(Actor.of(a), key);
    }

    @PostMapping("/ingredient-prices")
    Map<String, Object> recordPrice(
            Authentication a,
            @Valid @RequestBody BakeryCommands.IngredientPrice body,
            @RequestHeader("Idempotency-Key") String key) {
        return bakery.recordPrice(Actor.of(a), body, key);
    }

    @PutMapping("/margin-thresholds")
    Map<String, Object> saveThreshold(
            Authentication a,
            @Valid @RequestBody BakeryCommands.CategoryThreshold body,
            @RequestHeader("Idempotency-Key") String key) {
        return bakery.saveThreshold(Actor.of(a), body, key);
    }
}
