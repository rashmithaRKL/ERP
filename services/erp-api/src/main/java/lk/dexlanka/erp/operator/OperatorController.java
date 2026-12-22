package lk.dexlanka.erp.operator;

import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.industry.IndustryPackageQuery;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.PlatformAudit;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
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
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/operator")
class OperatorController {
    private final ProvisioningService provisioning;
    private final WorkspaceSubscriptions subscriptions;
    private final OperatorQuery query;
    private final IndustryPackageQuery industry;
    private final PlatformAudit audit;

    OperatorController(
            ProvisioningService provisioning,
            WorkspaceSubscriptions subscriptions,
            OperatorQuery query,
            IndustryPackageQuery industry,
            PlatformAudit audit) {
        this.provisioning = provisioning;
        this.subscriptions = subscriptions;
        this.query = query;
        this.industry = industry;
        this.audit = audit;
    }

    @GetMapping("/industry-packages")
    List<Map<String, Object>> industryPackages(Authentication auth) {
        Operator.of(auth);
        return industry.provisioningPackages();
    }

    @GetMapping("/workspaces")
    OperatorQuery.Page workspaces(
            Authentication auth,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status) {
        return query.workspaces(Operator.of(auth), limit, cursor, q, status);
    }

    @GetMapping("/workspaces/{id}")
    Map<String, Object> workspace(Authentication auth, @PathVariable String id) {
        return query.workspace(Operator.of(auth), id);
    }

    @PostMapping("/workspaces")
    ResponseEntity<Map<String, Object>> provision(
            Authentication auth,
            @Valid @RequestBody OperatorCommands.Provision body,
            @RequestHeader("Idempotency-Key") String key) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(provisioning.provision(Operator.of(auth), body, key));
    }

    @PostMapping("/workspaces/{id}/suspend")
    Map<String, Object> suspend(
            Authentication auth,
            @PathVariable String id,
            @Valid @RequestBody OperatorCommands.StatusChange body,
            @RequestHeader("Idempotency-Key") String key) {
        return subscriptions.status(Operator.of(auth), id, body, key, "SUSPENDED");
    }

    @PostMapping("/workspaces/{id}/reactivate")
    Map<String, Object> reactivate(
            Authentication auth,
            @PathVariable String id,
            @Valid @RequestBody OperatorCommands.StatusChange body,
            @RequestHeader("Idempotency-Key") String key) {
        return subscriptions.status(Operator.of(auth), id, body, key, "ACTIVE");
    }

    @PostMapping("/workspaces/{id}/change-plan")
    Map<String, Object> changePlan(
            Authentication auth,
            @PathVariable String id,
            @Valid @RequestBody OperatorCommands.ChangePlan body,
            @RequestHeader("Idempotency-Key") String key) {
        return subscriptions.changePlan(Operator.of(auth), id, body, key);
    }

    /** V97 (MB-0g): a new first-administrator activation link, replacing the V42 resend-password command. */
    @PostMapping("/workspaces/{id}/activation-link")
    ResponseEntity<Map<String, Object>> activationLink(
            Authentication auth,
            @PathVariable String id,
            @Valid @RequestBody OperatorCommands.StatusChange body,
            @RequestHeader("Idempotency-Key") String key) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(provisioning.activationLink(Operator.of(auth), id, body, key));
    }

    @GetMapping("/plans")
    List<Map<String, Object>> plans(Authentication auth) {
        return query.plans(Operator.of(auth));
    }

    @PostMapping("/plans")
    Map<String, Object> savePlan(
            Authentication auth,
            @Valid @RequestBody OperatorCommands.Plan body,
            @RequestHeader("Idempotency-Key") String key) {
        return subscriptions.savePlan(Operator.of(auth), body, key);
    }

    @GetMapping("/audit")
    OperatorQuery.Page audit(
            Authentication auth,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String workspaceId) {
        return query.audit(Operator.of(auth), limit, cursor, workspaceId);
    }

    /**
     * V114: re-computes the platform audit's hash chain from the first row and reports the first broken link, if any
     * ({@link PlatformAudit#verify}). Recorded as {@code PLATFORM_AUDIT_VERIFIED}.
     */
    @GetMapping("/audit/verify")
    Map<String, Object> verifyAudit(
            Authentication auth,
            @RequestParam(required = false) Long anchorChainNo,
            @RequestParam(required = false) String anchorHash) {
        var op = Operator.of(auth);
        if ((anchorChainNo == null) != (anchorHash == null))
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Give both anchorChainNo and anchorHash, or neither");
        var result = audit.verify();
        audit.log(
                op,
                "PLATFORM_AUDIT_VERIFIED",
                null,
                "Platform audit",
                result.intact()
                        ? "Checked " + result.rows() + " audit rows; the chain is intact"
                        : "Checked " + result.rows() + " audit rows; first broken link at row "
                                + result.firstBroken().chainNo() + " ("
                                + result.firstBroken().reason() + ")");
        var answer = result.toMap();
        // L3 (security review 22 December 2026): a head the operator wrote down earlier, outside this server, still
        // has the same hash; with an intact chain every row before it is then unchanged too.
        if (anchorChainNo != null) answer.put("anchor", audit.anchor(anchorChainNo, anchorHash));
        answer.put("checkedAt", java.time.Instant.now().toString());
        return answer;
    }
}
