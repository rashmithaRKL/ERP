package lk.dexlanka.erp.platform;

import java.io.Serializable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;

/**
 * V42: the signed-in platform operator an operator command runs as (ADR-010). Operators belong to no tenant: they
 * provision, suspend and reactivate workspaces and manage plans ({@code /api/operator/**}), and never open a
 * workspace's business data. The counterpart of {@link Actor}; a session holds exactly one of the two.
 */
public record Operator(String id, String email, String name) implements Serializable {
    /** The operator of an authenticated request; 403 for a workspace user (or anyone else). */
    public static Operator of(Authentication auth) {
        if (auth != null && auth.getPrincipal() instanceof OperatorUser user) return user.operator();
        throw new AccessDeniedException("Only platform operators can use the operator console");
    }
}
