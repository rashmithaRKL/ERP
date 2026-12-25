package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.str;

import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Bounded automatic expiry. Each reservation closes in a separate tenant transaction. */
@Component
class PosPickupExpiryJob {
    private static final Logger log = LoggerFactory.getLogger(PosPickupExpiryJob.class);
    private static final int MAX_PER_RUN = 100;

    private final Store s;
    private final PosPickupService pickups;

    PosPickupExpiryJob(Store s, PosPickupService pickups) {
        this.s = s;
        this.pickups = pickups;
    }

    /**
     * MB-1c: the workspaces with overdue pickups come from V120's {@code platform_pickup_workspaces}; each workspace's
     * pickups are listed and expired under its row-level security context. MB-1e: one {@link TenantScope} per
     * workspace; a workspace whose listing fails is logged and the next one still runs.
     */
    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "${app.pos.pickup-expiry-interval:PT1M}")
    void expireDue() {
        int[] left = {MAX_PER_RUN};
        TenantScope.forEachTenant(
                s.db().queryForList("SELECT * FROM platform_pickup_workspaces(?)", String.class, MAX_PER_RUN),
                "POS pickup expiry",
                tenant -> {
                    if (left[0] > 0) left[0] -= expireIn(tenant, left[0]);
                });
    }

    private int expireIn(String tenant, int limit) {
        var due = s.list("""
                SELECT id FROM pos_pickup_orders
                WHERE tenant_id=? AND status='OPEN' AND cod_delivery_id IS NULL
                  AND expires_at<=(statement_timestamp() AT TIME ZONE 'Asia/Colombo')
                ORDER BY expires_at,id LIMIT ?
                """, tenant, limit);
        for (var row : due) {
            String id = str(row, "id");
            try {
                pickups.expire(tenant, id);
            } catch (RuntimeException e) {
                log.warn("Could not expire POS pickup {} in tenant {}", id, tenant, e);
            }
        }
        return due.size();
    }
}
