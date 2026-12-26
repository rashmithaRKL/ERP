package lk.dexlanka.erp.branches;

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

/**
 * V132 branches ({@code /api/branches/**}, the Inventory module): branches with their tills and price overrides,
 * departments and cost centres, stock by branch, daily branch orders, branch transfers with their dispatch notes, and
 * sales, margin and waste by branch. Writes need an {@code Idempotency-Key}.
 */
@RestController
@RequestMapping("/api/branches")
class BranchController {
    private final BranchQuery query;
    private final BranchService branches;
    private final BranchOrderService orders;
    private final BranchTransferService transfers;

    BranchController(
            BranchQuery query, BranchService branches, BranchOrderService orders, BranchTransferService transfers) {
        this.query = query;
        this.branches = branches;
        this.orders = orders;
        this.transfers = transfers;
    }

    // ------------------------------------------------------------------ branches

    @GetMapping
    Map<String, Object> list(Authentication a) {
        return query.branches(Actor.of(a));
    }

    @PostMapping
    Map<String, Object> create(
            Authentication a,
            @Valid @RequestBody BranchCommands.Branch body,
            @RequestHeader("Idempotency-Key") String key) {
        return branches.create(Actor.of(a), body, key);
    }

    @GetMapping("/{id}")
    Map<String, Object> branch(Authentication a, @PathVariable String id) {
        return query.branch(Actor.of(a), id);
    }

    @PostMapping("/{id}")
    Map<String, Object> update(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BranchCommands.BranchUpdate body,
            @RequestHeader("Idempotency-Key") String key) {
        return branches.update(Actor.of(a), id, body, key);
    }

    @PostMapping("/{id}/prices")
    Map<String, Object> price(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BranchCommands.Price body,
            @RequestHeader("Idempotency-Key") String key) {
        return branches.price(Actor.of(a), id, body, key);
    }

    @GetMapping("/stock")
    Map<String, Object> stock(Authentication a, @RequestParam(required = false) String branchId) {
        return query.stock(Actor.of(a), branchId);
    }

    @GetMapping("/performance")
    Map<String, Object> performance(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String branchId) {
        return query.performance(Actor.of(a), from, to, branchId);
    }

    @GetMapping("/dimensions")
    Map<String, Object> dimensions(
            Authentication a, @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return query.dimensions(Actor.of(a), from, to);
    }

    @PostMapping("/departments")
    Map<String, Object> createDepartment(
            Authentication a,
            @Valid @RequestBody BranchCommands.Dimension body,
            @RequestHeader("Idempotency-Key") String key) {
        return branches.createDimension(Actor.of(a), "departments", body, key);
    }

    @PostMapping("/departments/{id}")
    Map<String, Object> updateDepartment(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BranchCommands.Dimension body,
            @RequestHeader("Idempotency-Key") String key) {
        return branches.updateDimension(Actor.of(a), "departments", id, body, key);
    }

    @PostMapping("/cost-centres")
    Map<String, Object> createCostCentre(
            Authentication a,
            @Valid @RequestBody BranchCommands.Dimension body,
            @RequestHeader("Idempotency-Key") String key) {
        return branches.createDimension(Actor.of(a), "cost_centres", body, key);
    }

    @PostMapping("/cost-centres/{id}")
    Map<String, Object> updateCostCentre(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BranchCommands.Dimension body,
            @RequestHeader("Idempotency-Key") String key) {
        return branches.updateDimension(Actor.of(a), "cost_centres", id, body, key);
    }

    // ------------------------------------------------------------------ branch orders

    @GetMapping("/orders")
    Map<String, Object> orders(
            Authentication a,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String branchId,
            @RequestParam(required = false) String date,
            @RequestParam(required = false) Integer limit) {
        return query.orders(Actor.of(a), status, branchId, date, limit);
    }

    @PostMapping("/orders")
    Map<String, Object> createOrder(
            Authentication a,
            @Valid @RequestBody BranchCommands.Order body,
            @RequestHeader("Idempotency-Key") String key) {
        return orders.create(Actor.of(a), body, key);
    }

    @GetMapping("/orders/{id}")
    Map<String, Object> order(Authentication a, @PathVariable String id) {
        return query.order(Actor.of(a), id);
    }

    @PostMapping("/orders/{id}")
    Map<String, Object> updateOrder(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BranchCommands.Order body,
            @RequestHeader("Idempotency-Key") String key) {
        return orders.update(Actor.of(a), id, body, key);
    }

    @PostMapping("/orders/{id}/submit")
    Map<String, Object> submit(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String key) {
        return orders.submit(Actor.of(a), id, key);
    }

    @PostMapping("/orders/{id}/cancel")
    Map<String, Object> cancelOrder(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BranchCommands.Cancel body,
            @RequestHeader("Idempotency-Key") String key) {
        return orders.cancel(Actor.of(a), id, body, key);
    }

    @GetMapping("/demand")
    Map<String, Object> demand(
            Authentication a,
            @RequestParam(required = false) String date,
            @RequestParam(required = false) String branchId) {
        return query.demand(Actor.of(a), date, branchId);
    }

    // ------------------------------------------------------------------ transfers

    @GetMapping("/transfers")
    Map<String, Object> transfers(
            Authentication a,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String branchId,
            @RequestParam(required = false) Integer limit) {
        return query.transfers(Actor.of(a), status, branchId, limit);
    }

    @PostMapping("/transfers")
    Map<String, Object> createTransfer(
            Authentication a,
            @Valid @RequestBody BranchCommands.Transfer body,
            @RequestHeader("Idempotency-Key") String key) {
        return transfers.create(Actor.of(a), body, key);
    }

    @GetMapping("/transfers/{id}")
    Map<String, Object> transfer(Authentication a, @PathVariable String id) {
        return query.transfer(Actor.of(a), id);
    }

    @PostMapping("/transfers/{id}/dispatch")
    Map<String, Object> dispatch(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String key) {
        return transfers.dispatch(Actor.of(a), id, key);
    }

    @PostMapping("/transfers/{id}/receive")
    Map<String, Object> receive(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BranchCommands.Receive body,
            @RequestHeader("Idempotency-Key") String key) {
        return transfers.receive(Actor.of(a), id, body, key);
    }

    @PostMapping("/transfers/{id}/cancel")
    Map<String, Object> cancelTransfer(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BranchCommands.Cancel body,
            @RequestHeader("Idempotency-Key") String key) {
        return transfers.cancel(Actor.of(a), id, body, key);
    }
}
