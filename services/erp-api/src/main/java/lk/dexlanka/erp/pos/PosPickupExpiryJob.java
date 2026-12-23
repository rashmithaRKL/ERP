package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.str;

import lk.dexlanka.erp.platform.Store;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Bounded automatic expiry. Each reservation closes in a separate tenant transaction. */
@Component
class PosPickupExpiryJob {
    private static final Logger log = LoggerFactory.getLogger(PosPickupExpiryJob.class);

    private final Store s;
    private final PosPickupService pickups;

    PosPickupExpiryJob(Store s, PosPickupService pickups) {
        this.s = s;
        this.pickups = pickups;
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "${app.pos.pickup-expiry-interval:PT1M}")
    void expireDue() {
        var due = s.list("""
                SELECT tenant_id,id FROM pos_pickup_orders
                WHERE status='OPEN' AND cod_delivery_id IS NULL AND expires_at<=(statement_timestamp() AT TIME ZONE 'Asia/Colombo')
                ORDER BY expires_at,tenant_id,id LIMIT 100
                """);
        for (var row : due) {
            String tenant = str(row, "tenant_id");
            String id = str(row, "id");
            try {
                pickups.expire(tenant, id);
            } catch (RuntimeException e) {
                log.warn("Could not expire POS pickup {} in tenant {}", id, tenant, e);
            }
        }
    }
}
