package lk.dexlanka.erp.waste;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.jobs.BackgroundJobHandler;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * V128 expiry alerts. A scan raises one alert per lot and expiry date once the date is inside the lot's alert window
 * (its category's, else the workspace's), and clears the open alerts of lots that are empty, past their date or whose
 * date moved. New alerts are audited as one {@code STOCK_EXPIRING} event, which the notifications centre sends to the
 * owner. {@code WASTE_EXPIRY_SCAN} runs the scan every morning at 07:00 (Asia/Colombo) in the workspace's context and
 * books the next day; the chain starts when the waste settings are saved or a scan is run by hand.
 */
@Component
class ExpiryWatch implements BackgroundJobHandler {
    static final String KIND = "WASTE_EXPIRY_SCAN";
    static final LocalTime RUN_AT = LocalTime.of(7, 0);

    private final Store s;
    private final WasteQuery query;
    private final BackgroundJobQueue jobs;
    private final ObjectMapper json;

    ExpiryWatch(Store s, WasteQuery query, BackgroundJobQueue jobs, ObjectMapper json) {
        this.s = s;
        this.query = query;
        this.jobs = jobs;
        this.json = json;
    }

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public void run(BackgroundJob job) {
        Actor system = system(job.tenantId());
        s.lock(system);
        scan(system);
        ensure(job.tenantId());
    }

    /** The expiry watch acts as the workspace itself (no person): audit rows name it, no user id. */
    static Actor system(String tenant) {
        return new Actor(null, tenant, null, "Expiry watch", "ADMIN");
    }

    /** Books the next morning's scan (a booked run is kept). */
    void ensure(String tenant) {
        var now = ZonedDateTime.now(Store.BUSINESS_ZONE);
        var due = now.toLocalDate().atTime(RUN_AT).atZone(Store.BUSINESS_ZONE);
        if (!due.isAfter(now)) due = due.plusDays(1);
        jobs.enqueue(
                tenant,
                KIND,
                "scan:" + due.toLocalDate(),
                json.createObjectNode().put("date", due.toLocalDate().toString()),
                due.toInstant(),
                3);
    }

    /** Raises and clears alerts as of today, in the caller's command; what it did. */
    Map<String, Object> scan(Actor a) {
        LocalDate today = Store.today();
        int cleared = s.db().update("""
                        UPDATE stock_expiry_alerts x SET status='CLEARED',cleared_at=now()
                        WHERE x.tenant_id=? AND in_company(x.company_id) AND x.status='OPEN' AND (x.expiry_date<? OR NOT EXISTS (
                          SELECT 1 FROM lots l JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                          WHERE l.tenant_id=x.tenant_id AND in_company(l.company_id) AND l.id=x.lot_id
                            AND l.expiry_date=x.expiry_date AND b.quantity>0))""", a.tenant(), today);
        var raised = new ArrayList<Map<String, Object>>();
        BigDecimal value = BigDecimal.ZERO;
        for (var l : query.expiring(a.tenant(), today, null)) {
            if (((Number) l.get("days_left")).longValue() < 0) continue;
            int inserted = s.db().update(
                            """
                            INSERT INTO stock_expiry_alerts(id,tenant_id,lot_id,item_id,expiry_date,quantity,value,alert_days)
                            VALUES(?,?,?,?,?,?,?,?) ON CONFLICT (tenant_id,lot_id,expiry_date) DO NOTHING""",
                            id(),
                            a.tenant(),
                            l.get("lot_id"),
                            l.get("item_id"),
                            l.get("expiry_date"),
                            l.get("quantity"),
                            l.get("value"),
                            l.get("alert_days"));
            if (inserted == 0) continue;
            raised.add(l);
            value = value.add(dec(l.get("value")));
        }
        if (!raised.isEmpty()) {
            var names = new ArrayList<String>();
            for (var l : raised) {
                String n = str(l, "name");
                if (!names.contains(n) && names.size() < 3) names.add(n);
            }
            s.audit(
                    a,
                    "STOCK_EXPIRING",
                    "expiry:" + today,
                    raised.size() + (raised.size() == 1 ? " lot" : " lots") + " worth Rs "
                            + value.setScale(2, RoundingMode.HALF_UP).toPlainString()
                            + " expiring soon: " + String.join(", ", names)
                            + (raised.size() > names.size() ? " and more" : ""));
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("date", today.toString());
        out.put("raised", raised.size());
        out.put("raised_value", value.setScale(2, RoundingMode.HALF_UP));
        out.put("cleared", cleared);
        out.put(
                "open",
                s.one(
                                "SELECT COUNT(*) AS n FROM stock_expiry_alerts x WHERE x.tenant_id=? AND in_company(x.company_id) AND x.status='OPEN'",
                                a.tenant())
                        .get("n"));
        return out;
    }
}
