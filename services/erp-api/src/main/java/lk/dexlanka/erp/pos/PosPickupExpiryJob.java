package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.str;

import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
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
     * pickups are listed and expired under its row-level security context.
     */
    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "${app.pos.pickup-expiry-interval:PT1M}")
    void expireDue() {
        int left = MAX_PER_RUN;
        for (String tenant : s.db().queryForList("SELECT * FROM platform_pickup_workspaces(?)", String.class, left)) {
            if (left <= 0) return;
            int limit = left;
            left -= TenantContext.call(tenant, () -> expireIn(tenant, limit));
        }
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
