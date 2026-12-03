package lk.dexlanka.erp.platform;

import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Effective warehouse access for the actor's tenant, evaluated within the caller's data transaction. */
@Service
public class WarehouseScope {
    private final Store s;

    WarehouseScope(Store s) {
        this.s = s;
    }

    public Snapshot snapshot(Actor actor) {
        var rows = s.db().query(
                        """
                SELECT u.warehouse_scoped, ARRAY(
                    SELECT w.id FROM warehouses w
                    WHERE u.warehouse_scoped AND w.tenant_id=u.tenant_id
                      AND (EXISTS (SELECT 1 FROM user_site_grants g
                                   WHERE g.tenant_id=u.tenant_id AND g.user_id=u.id AND g.site_id=w.factory_id)
                        OR EXISTS (SELECT 1 FROM user_warehouse_grants g
                                   WHERE g.tenant_id=u.tenant_id AND g.user_id=u.id AND g.warehouse_id=w.id))
                ) AS warehouse_ids
                FROM users u WHERE u.tenant_id=? AND u.id=? AND u.active
                """,
                        (rs, row) -> {
                            var ids = rs.getArray("warehouse_ids");
                            try {
                                return new Snapshot(
                                        rs.getBoolean("warehouse_scoped"), Set.of((String[]) ids.getArray()));
                            } finally {
                                ids.free();
                            }
                        },
                        actor.tenant(),
                        actor.id());
        if (rows.isEmpty()) throw missing();
        return rows.getFirst();
    }

    /**
     * For scoped writes, lock the account before reading grants or checking any idempotency replay. Access edits lock
     * the same account before changing grants. A role or active-state change invalidates an in-flight authorization.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Snapshot lockedSnapshot(Actor actor) {
        s.one(
                "SELECT id FROM users WHERE tenant_id=? AND id=? AND active AND role=? FOR SHARE",
                actor.tenant(),
                actor.id(),
                actor.role());
        return snapshot(actor);
    }

    public record Snapshot(boolean restricted, Set<String> ids) {
        /** Use with {@code COALESCE(warehouse_id = ANY(?::text[]), true)} on a non-null warehouse ID. */
        public SqlArrayValue warehouseIds() {
            return restricted ? new SqlArrayValue("text", ids.toArray(String[]::new)) : null;
        }

        /** Missing and out-of-scope IDs have the same response. Callers still enforce the tenant in their SQL. */
        public void requireWarehouse(String warehouseId) {
            if (restricted && (warehouseId == null || !ids.contains(warehouseId))) throw missing();
        }
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Record not found in your organization");
    }
}
