package lk.dexlanka.erp.operator;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Operator;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** V113 (MB-0h): the module catalog and each workspace's modules, for platform operators only. */
@RestController
@RequestMapping("/api/operator")
class OperatorModulesController {
    private final OperatorModules modules;

    OperatorModulesController(OperatorModules modules) {
        this.modules = modules;
    }

    @GetMapping("/modules")
    Map<String, Object> catalog(Authentication auth) {
        Operator.of(auth);
        return modules.catalog();
    }

    @GetMapping("/workspaces/{id}/modules")
    Map<String, Object> workspace(Authentication auth, @PathVariable String id) {
        return modules.read(Operator.of(auth), id);
    }

    @PostMapping("/workspaces/{id}/modules")
    Map<String, Object> set(
            Authentication auth,
            @PathVariable String id,
            @Valid @RequestBody OperatorModuleCommands.SetModules body,
            @RequestHeader("Idempotency-Key") String key) {
        return modules.set(Operator.of(auth), id, body, key);
    }

    @PostMapping("/workspaces/{id}/modules/apply-template")
    Map<String, Object> applyTemplate(
            Authentication auth,
            @PathVariable String id,
            @Valid @RequestBody OperatorModuleCommands.ApplyTemplate body,
            @RequestHeader("Idempotency-Key") String key) {
        return modules.applyTemplate(Operator.of(auth), id, body, key);
    }

    @PostMapping("/workspaces/{id}/modules/use-plan")
    Map<String, Object> usePlan(
            Authentication auth,
            @PathVariable String id,
            @Valid @RequestBody OperatorModuleCommands.UsePlan body,
            @RequestHeader("Idempotency-Key") String key) {
        return modules.usePlan(Operator.of(auth), id, body, key);
    }
}
