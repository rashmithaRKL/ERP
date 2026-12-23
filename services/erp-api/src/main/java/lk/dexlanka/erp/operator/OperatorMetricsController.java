package lk.dexlanka.erp.operator;

import java.util.Map;
import lk.dexlanka.erp.operations.OperationsSnapshot;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.PlatformAudit;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * MB-14a: {@code GET /api/operator/metrics}, platform operators only (this package: {@code EntitlementInterceptor} and
 * {@code SessionGuard} refuse workspace users, and the operator must have finished two-step sign-in). Workspaces appear
 * by id with request counts only. Each view is a {@code OPERATIONS_METRICS_VIEWED} platform audit entry, like the
 * other operator console reads.
 */
@RestController
class OperatorMetricsController {
    private final OperationsSnapshot snapshot;
    private final PlatformAudit audit;

    OperatorMetricsController(OperationsSnapshot snapshot, PlatformAudit audit) {
        this.snapshot = snapshot;
        this.audit = audit;
    }

    @GetMapping("/api/operator/metrics")
    ResponseEntity<Map<String, Object>> metrics(Authentication auth) {
        var op = Operator.of(auth);
        var body = snapshot.describe();
        audit.log(op, "OPERATIONS_METRICS_VIEWED", null, "Operations metrics", "Viewed the operations metrics");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
