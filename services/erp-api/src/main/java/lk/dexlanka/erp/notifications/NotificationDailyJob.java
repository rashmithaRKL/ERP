package lk.dexlanka.erp.notifications;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.jobs.BackgroundJobHandler;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.platform.Store;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * {@code NOTIFY_DAILY}: the owner's end-of-day summary and the cake pickup reminders, each at its workspace's time
 * (Asia/Colombo). Each run is a background job in its workspace's context that books the next day's run; the chain
 * starts when an administrator switches the event on or saves the settings. A run whose time no longer matches the
 * settings, or whose event was switched off, does nothing and books nothing.
 */
@Component
class NotificationDailyJob implements BackgroundJobHandler {
    static final String KIND = "NOTIFY_DAILY";
    static final String SUMMARY = "SUMMARY";
    static final String REMINDERS = "REMINDERS";
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");

    private final JdbcTemplate db;
    private final NotificationSettings settings;
    private final NotificationQueue queue;
    private final BackgroundJobQueue jobs;
    private final ObjectMapper json;

    NotificationDailyJob(
            JdbcTemplate db,
            NotificationSettings settings,
            NotificationQueue queue,
            BackgroundJobQueue jobs,
            ObjectMapper json) {
        this.db = db;
        this.settings = settings;
        this.queue = queue;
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
        String task = job.payload().path("task").asText("");
        String time = job.payload().path("time").asText("");
        LocalDate date = LocalDate.parse(job.payload().path("date").asText());
        var st = settings.settings(tenant);
        if (task.equals(SUMMARY)) {
            if (!HHMM.format(st.summaryTime()).equals(time)) return;
            if (settings.enabled(tenant, NotificationEvent.OWNER_DAILY_SUMMARY).isEmpty()) return;
            summary(
                    tenant,
                    summaryDate(date, st.summaryTime()),
                    "summary:" + summaryDate(date, st.summaryTime()),
                    null);
        } else if (task.equals(REMINDERS)) {
            if (!HHMM.format(st.reminderTime()).equals(time)) return;
            if (settings.enabled(tenant, NotificationEvent.CAKE_PICKUP_REMINDER).isEmpty()) return;
            reminders(tenant, date);
        } else return;
        ensure(tenant);
    }

    /** Books the next summary and reminder runs of the events that are on (a booked run is kept). */
    void ensure(String tenant) {
        var st = settings.settings(tenant);
        if (!settings.enabled(tenant, NotificationEvent.OWNER_DAILY_SUMMARY).isEmpty())
            book(tenant, SUMMARY, st.summaryTime());
        if (!settings.enabled(tenant, NotificationEvent.CAKE_PICKUP_REMINDER).isEmpty())
            book(tenant, REMINDERS, st.reminderTime());
    }

    private void book(String tenant, String task, LocalTime time) {
        var now = ZonedDateTime.now(Store.BUSINESS_ZONE);
        var due = now.toLocalDate().atTime(time).atZone(Store.BUSINESS_ZONE);
        if (!due.isAfter(now)) due = due.plusDays(1);
        String hhmm = HHMM.format(time);
        jobs.enqueue(
                tenant,
                KIND,
                task + ":" + due.toLocalDate() + ":" + hhmm,
                json.createObjectNode()
                        .put("task", task)
                        .put("date", due.toLocalDate().toString())
                        .put("time", hhmm),
                due.toInstant(),
                3);
    }

    /** A summary sent before 06:00 reports the day before. */
    static LocalDate summaryDate(LocalDate runDate, LocalTime time) {
        return time.isBefore(LocalTime.of(6, 0)) ? runDate.minusDays(1) : runDate;
    }

    /** Queues the owner's summary of {@code date} on each channel that is on; the messages. */
    List<Map<String, Object>> summary(String tenant, LocalDate date, String dedupe, String createdBy) {
        var st = settings.settings(tenant);
        var values = figures(tenant, date);
        var out = new java.util.ArrayList<Map<String, Object>>();
        for (Channel channel : settings.enabled(tenant, NotificationEvent.OWNER_DAILY_SUMMARY))
            out.add(queue.enqueue(
                    tenant,
                    new NotificationQueue.Request(
                            NotificationEvent.OWNER_DAILY_SUMMARY,
                            channel,
                            channel == Channel.EMAIL ? st.ownerEmail() : st.ownerPhone(),
                            null,
                            null,
                            values,
                            "DAILY_SUMMARY",
                            date.toString(),
                            date.toString(),
                            dedupe,
                            createdBy)));
        return out;
    }

    /** The summary's figures for one business day. */
    Map<String, String> figures(String tenant, LocalDate date) {
        var sales = db.queryForMap(
                "SELECT COALESCE(SUM(total_amount),0) AS total,COUNT(*) AS receipts FROM pos_sales WHERE tenant_id=? AND business_date=? AND status='COMPLETED'",
                tenant,
                date);
        BigDecimal difference = db.queryForObject(
                "SELECT COALESCE(SUM(variance),0) FROM pos_sessions WHERE tenant_id=? AND business_date=? AND counted_at IS NOT NULL",
                BigDecimal.class,
                tenant,
                date);
        Integer lowStock = db.queryForObject("""
                SELECT COUNT(*) FROM items i
                LEFT JOIN LATERAL (
                    SELECT SUM(b.quantity) AS on_hand,SUM(b.reserved) AS reserved
                    FROM lots lt JOIN stock_balances b ON b.tenant_id=lt.tenant_id AND in_company(b.company_id) AND b.lot_id=lt.id
                    WHERE lt.tenant_id=i.tenant_id AND in_company(lt.company_id) AND lt.item_id=i.id
                      AND lt.status IN ('RELEASED','QUARANTINE')) st ON true
                WHERE i.tenant_id=? AND i.active AND i.lifecycle_status='ACTIVE' AND item_type_is_stocked(i.type)
                  AND COALESCE(i.reorder_point,i.reorder_level) > 0
                  AND COALESCE(st.on_hand,0)-COALESCE(st.reserved,0) <= COALESCE(i.reorder_point,i.reorder_level)
                """, Integer.class, tenant);
        Integer cakes = db.queryForObject("""
                SELECT COUNT(*) FROM pos_pickup_orders WHERE tenant_id=? AND kind='CAKE' AND status='OPEN'
                  AND pickup_at >= ?::date + 1 AND pickup_at < ?::date + 2
                """, Integer.class, tenant, date, date);
        var transfers = db.queryForMap(
                "SELECT COUNT(*) AS n,COALESCE(SUM(amount),0) AS amount FROM pos_bank_transfers WHERE tenant_id=? AND status='PENDING'",
                tenant);
        var values = new LinkedHashMap<String, String>();
        values.put("date", NotificationHooks.date(date));
        values.put("sales", NotificationHooks.money(Store.dec(sales.get("total"))));
        values.put("receipts", String.valueOf(((Number) sales.get("receipts")).longValue()));
        values.put("cash_difference", NotificationHooks.money(difference == null ? BigDecimal.ZERO : difference));
        values.put("low_stock", String.valueOf(lowStock == null ? 0 : lowStock));
        values.put("cakes_tomorrow", String.valueOf(cakes == null ? 0 : cakes));
        values.put("pending_transfers", String.valueOf(((Number) transfers.get("n")).longValue()));
        values.put("pending_amount", NotificationHooks.money(Store.dec(transfers.get("amount"))));
        return values;
    }

    /** Queues the reminder of every open cake order to be collected the day after {@code date}; how many. */
    int reminders(String tenant, LocalDate date) {
        var pickups = db.queryForList("""
                SELECT p.id,p.number,p.customer_id,p.pickup_at,p.quoted_total,p.advance_amount,c.name AS customer,c.phone
                FROM pos_pickup_orders p JOIN partners c ON c.tenant_id=p.tenant_id AND c.id=p.customer_id
                WHERE p.tenant_id=? AND p.kind='CAKE' AND p.status='OPEN'
                  AND p.pickup_at >= ?::date + 1 AND p.pickup_at < ?::date + 2
                ORDER BY p.pickup_at,p.id LIMIT 500
                """, tenant, date, date);
        var channels = settings.enabled(tenant, NotificationEvent.CAKE_PICKUP_REMINDER);
        for (var p : pickups) {
            var values = NotificationHooks.pickupValues(p);
            for (Channel channel : channels)
                queue.enqueue(
                        tenant,
                        new NotificationQueue.Request(
                                NotificationEvent.CAKE_PICKUP_REMINDER,
                                channel,
                                (String) p.get("phone"),
                                (String) p.get("customer_id"),
                                null,
                                values,
                                "POS_PICKUP",
                                Store.str(p, "id"),
                                Store.str(p, "number"),
                                "pickup:" + p.get("id") + ":remind:" + values.get("pickup_date"),
                                null));
        }
        return pickups.size();
    }
}
