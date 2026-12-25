package lk.dexlanka.erp.pos;

import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.jobs.BackgroundJobHandler;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/** V126: the shop server watch job ({@link ShopServerService#watch}), in the job's workspace and transaction. */
@Component
class ShopServerWatch implements BackgroundJobHandler {
    private final ShopServerService servers;

    ShopServerWatch(ShopServerService servers) {
        this.servers = servers;
    }

    @Override
    public String kind() {
        return ShopServerService.WATCH_KIND;
    }

    @Override
    public void run(BackgroundJob job) {
        servers.watch(
                new Actor("system", job.tenantId(), "", "System", Store.SYSTEM),
                job.payload().path("shopServerId").asText());
    }
}
