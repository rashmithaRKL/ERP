package lk.dexlanka.erp.platform;

import org.springframework.stereotype.Component;

/**
 * V42: the platform audit log ({@code platform_audit_events}): every platform operator action, separate from the
 * workspaces' audit trails ({@code audit_events}, {@link Store#audit}). Append-only (database trigger); written in the
 * command's transaction so it commits or rolls back with the change it describes.
 */
@Component
public class PlatformAudit {
    /** The operator name recorded for system entries (the environment bootstrap of the first operator). */
    public static final String SYSTEM = "System";

    private final Store s;

    PlatformAudit(Store s) {
        this.s = s;
    }

    /**
     * Records {@code action} by {@code operator} (null for a system entry), optionally about one workspace. {@code
     * action} is an upper-case code such as {@code WORKSPACE_SUSPENDED}.
     */
    public void log(Operator operator, String action, String workspaceId, String reference, String detail) {
        s.db().update(
                        "INSERT INTO platform_audit_events(id,operator_id,operator_name,action,workspace_id,reference,detail) VALUES(?,?,?,?,?,?,?)",
                        Store.id(),
                        operator == null ? null : operator.id(),
                        operator == null ? SYSTEM : operator.name(),
                        action,
                        workspaceId,
                        reference == null ? "" : reference,
                        detail == null ? "" : detail);
    }
}
