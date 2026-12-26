package lk.dexlanka.erp.wholesale;

import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.jobs.BackgroundJobHandler;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * V132 standing orders. {@code WHOLESALE_STANDING_ORDERS} runs every day at 14:00 (Asia/Colombo) in the workspace's
 * context: it makes tomorrow's orders of the active standing orders, company by company (each order in its standing
 * order's company), so the evening bake plan and the next morning's delivery see them, then books the next day. The
 * chain starts when a standing order is saved. A day already made is kept (one order per standing order and day).
 */
@Component
class StandingOrderJob implements BackgroundJobHandler {
    static final String KIND = "WHOLESALE_STANDING_ORDERS";
    static final LocalTime RUN_AT = LocalTime.of(14, 0);

    private final Store s;
    private final WholesaleService wholesale;
    private final BackgroundJobQueue jobs;
    private final ObjectMapper json;

    StandingOrderJob(Store s, WholesaleService wholesale, BackgroundJobQueue jobs, ObjectMapper json) {
        this.s = s;
        this.wholesale = wholesale;
        this.jobs = jobs;
        this.json = json;
    }

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public void run(BackgroundJob job) {
        String tenant = job.tenantId();
        LocalDate date = Store.today().plusDays(1);
        for (var c : s.list(
                "SELECT DISTINCT x.company_id FROM standing_orders x WHERE x.tenant_id=? AND x.active ORDER BY x.company_id",
                tenant)) {
            Actor system = system(tenant, str(c, "company_id"));
            s.lock(system);
            wholesale.runStanding(system, date);
        }
        ensure(tenant);
    }

    /** The job acts as the workspace itself in one company (no person): audit rows name it, no user id. */
    static Actor system(String tenant, String company) {
        return new Actor(null, tenant, null, "Standing orders", "ADMIN", company);
    }

    void ensure(String tenant) {
        book(jobs, json, tenant);
    }

    /** Books the next 14:00 run (a booked run is kept). */
    static void book(BackgroundJobQueue jobs, ObjectMapper json, String tenant) {
        var now = ZonedDateTime.now(Store.BUSINESS_ZONE);
        var due = now.toLocalDate().atTime(RUN_AT).atZone(Store.BUSINESS_ZONE);
        if (!due.isAfter(now)) due = due.plusDays(1);
        jobs.enqueue(
                tenant,
                KIND,
                "standing:" + due.toLocalDate(),
                json.createObjectNode().put("date", due.toLocalDate().toString()),
                due.toInstant(),
                3);
    }
}
