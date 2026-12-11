package lk.dexlanka.erp.accounting;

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
 * {@code /api/accounting/close/**} (V28): the period-close checklist (FINANCE and ADMIN read, sign off and close; ADMIN
 * maintains the task list). EP-1c adds the close override request ({@code POST /periods/{end}/override}) and its
 * approval by a different user ({@code POST /overrides/{id}/approve}); both close paths, this one and {@code
 * /api/admin/periods/close}, refuse while a blocking check fails without an approved override.
 */
@RestController
@RequestMapping("/api/accounting/close")
class PeriodCloseController {
    private final PeriodCloseQuery query;
    private final PeriodCloseService service;
    private final PeriodCloseOverrides overrides;

    PeriodCloseController(PeriodCloseQuery query, PeriodCloseService service, PeriodCloseOverrides overrides) {
        this.query = query;
        this.service = service;
        this.overrides = overrides;
    }

    @GetMapping("/periods")
    Map<String, Object> periods(Authentication a) {
        return query.periods(Actor.of(a));
    }

    @GetMapping("/checklist")
    Map<String, Object> checklist(Authentication a, @RequestParam String end) {
        return query.checklist(Actor.of(a), end);
    }

    @GetMapping("/tasks")
    Map<String, Object> tasks(Authentication a) {
        return query.tasks(Actor.of(a));
    }

    @PostMapping("/tasks")
    Map<String, Object> createTask(
            Authentication a,
            @Valid @RequestBody PeriodCloseCommands.Task c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.createTask(Actor.of(a), c, k);
    }

    @PostMapping("/tasks/{id}")
    Map<String, Object> updateTask(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PeriodCloseCommands.Task c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.updateTask(Actor.of(a), id, c, k);
    }

    @PostMapping("/periods/{end}/tasks/{taskId}")
    Map<String, Object> signOff(
            Authentication a,
            @PathVariable String end,
            @PathVariable String taskId,
            @Valid @RequestBody PeriodCloseCommands.SignOff c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.signOff(Actor.of(a), end, taskId, c, k);
    }

    @PostMapping("/periods/{end}/override")
    Map<String, Object> requestOverride(
            Authentication a,
            @PathVariable String end,
            @Valid @RequestBody PeriodCloseCommands.OverrideRequest c,
            @RequestHeader("Idempotency-Key") String k) {
        return overrides.request(Actor.of(a), end, c, k);
    }

    @PostMapping("/overrides/{id}/approve")
    Map<String, Object> approveOverride(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return overrides.approve(Actor.of(a), id, k);
    }

    @PostMapping("/periods/{end}/close")
    Map<String, Object> close(
            Authentication a,
            @PathVariable String end,
            @Valid @RequestBody PeriodCloseCommands.Close c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.close(Actor.of(a), end, c, k);
    }
}
