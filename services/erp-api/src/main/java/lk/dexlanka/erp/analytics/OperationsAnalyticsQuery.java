package lk.dexlanka.erp.analytics;

import static lk.dexlanka.erp.platform.Store.BUSINESS_ZONE;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Tenant-wide counts of recorded operational events by Asia/Colombo business day. */
@Service
@Transactional(readOnly = true)
public class OperationsAnalyticsQuery {
    private static final int DEFAULT_DAYS = 14;
    private static final int MAX_DAYS = 366;

    // Filter on timestamps so each branch can use its tenant/time index, then derive the local day for grouping.
    private static final String DAILY_COUNTS = """
            WITH scope AS (SELECT ?::text AS tenant_id,?::timestamptz AS opens,?::timestamptz AS closes),
            events AS (
                SELECT (o.created_at AT TIME ZONE 'Asia/Colombo')::date AS day,'sales' AS metric,count(*) AS amount
                FROM scope s JOIN sales_orders o
                  ON o.tenant_id=s.tenant_id AND in_company(o.company_id) AND o.created_at>=s.opens AND o.created_at<s.closes
                GROUP BY 1
                UNION ALL
                SELECT (p.created_at AT TIME ZONE 'Asia/Colombo')::date,'production',count(*)
                FROM scope s JOIN production_actuals p
                  ON p.tenant_id=s.tenant_id AND in_company(p.company_id) AND p.created_at>=s.opens AND p.created_at<s.closes
                GROUP BY 1
                UNION ALL
                SELECT (d.created_at AT TIME ZONE 'Asia/Colombo')::date,'delivery',count(*)
                FROM scope s JOIN deliveries d
                  ON d.tenant_id=s.tenant_id AND in_company(d.company_id) AND d.created_at>=s.opens AND d.created_at<s.closes
                GROUP BY 1
                UNION ALL
                SELECT (i.inspected_at AT TIME ZONE 'Asia/Colombo')::date,i.status,count(*)
                FROM scope s JOIN inspections i
                  ON i.tenant_id=s.tenant_id AND in_company(i.company_id) AND i.inspected_at>=s.opens AND i.inspected_at<s.closes
                WHERE i.status IN ('PASSED','FAILED')
                GROUP BY 1,2
            )
            SELECT day,
                   COALESCE(sum(amount) FILTER (WHERE metric='sales'),0) AS sales_orders,
                   COALESCE(sum(amount) FILTER (WHERE metric='production'),0) AS production_postings,
                   COALESCE(sum(amount) FILTER (WHERE metric='delivery'),0) AS delivery_lines,
                   COALESCE(sum(amount) FILTER (WHERE metric='PASSED'),0) AS inspections_passed,
                   COALESCE(sum(amount) FILTER (WHERE metric='FAILED'),0) AS inspections_failed
            FROM events GROUP BY day
            """;

    private final Store store;
    private final Entitlements entitlements;

    OperationsAnalyticsQuery(Store store, Entitlements entitlements) {
        this.store = store;
        this.entitlements = entitlements;
    }

    public record Counts(
            long salesOrders,
            long productionPostings,
            long deliveryLines,
            long inspectionsPassed,
            long inspectionsFailed) {
        private static final Counts ZERO = new Counts(0, 0, 0, 0, 0);

        Counts plus(Counts other) {
            return new Counts(
                    salesOrders + other.salesOrders,
                    productionPostings + other.productionPostings,
                    deliveryLines + other.deliveryLines,
                    inspectionsPassed + other.inspectionsPassed,
                    inspectionsFailed + other.inspectionsFailed);
        }
    }

    public record Day(LocalDate date, Counts counts) {}

    private static Counts visible(Counts c, boolean sales, boolean production) {
        return new Counts(
                sales ? c.salesOrders() : 0,
                production ? c.productionPostings() : 0,
                sales ? c.deliveryLines() : 0,
                c.inspectionsPassed(),
                c.inspectionsFailed());
    }

    public record Operations(LocalDate from, LocalDate to, String timezone, Counts totals, List<Day> daily) {}

    public Operations operations(Actor actor, LocalDate from, LocalDate to) {
        actor.allow("PLANNER");

        LocalDate today = Store.today();
        LocalDate last = to == null ? today : to;
        LocalDate first = from == null ? last.minusDays(DEFAULT_DAYS - 1) : from;
        if (first.getYear() < 1 || last.isAfter(today) || first.isAfter(last))
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Choose a valid date range ending today or earlier");
        if (ChronoUnit.DAYS.between(first, last) >= MAX_DAYS)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose at most " + MAX_DAYS + " days");

        var endExclusive = last.plusDays(1);
        var counts = new HashMap<LocalDate, Counts>();
        store.db()
                .query(
                        DAILY_COUNTS,
                        rows -> {
                            counts.put(
                                    rows.getObject("day", LocalDate.class),
                                    new Counts(
                                            rows.getLong("sales_orders"),
                                            rows.getLong("production_postings"),
                                            rows.getLong("delivery_lines"),
                                            rows.getLong("inspections_passed"),
                                            rows.getLong("inspections_failed")));
                        },
                        actor.tenant(),
                        first.atStartOfDay(BUSINESS_ZONE).toOffsetDateTime(),
                        endExclusive.atStartOfDay(BUSINESS_ZONE).toOffsetDateTime());
        // Security review 22 December 2026 (L4): ANALYTICS requires Inventory; the sales, delivery and production
        // counts follow their own sections, so a section that is off (or turned off later) reads as zero.
        var plan = entitlements.of(actor.tenant());
        boolean sales = plan.includes("SALES_PROCUREMENT");
        boolean production = plan.includes("MANUFACTURING");
        var daily = first.datesUntil(endExclusive)
                .map(day -> new Day(day, visible(counts.getOrDefault(day, Counts.ZERO), sales, production)))
                .toList();
        var totals = daily.stream().map(Day::counts).reduce(Counts.ZERO, Counts::plus);
        return new Operations(first, last, BUSINESS_ZONE.getId(), totals, daily);
    }
}
