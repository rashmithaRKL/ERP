package lk.dexlanka.erp.forecasting;

import static lk.dexlanka.erp.platform.Store.BUSINESS_ZONE;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import lk.dexlanka.erp.forecasting.ShipmentForecaster.Evaluation;
import lk.dexlanka.erp.forecasting.ShipmentForecaster.Method;
import lk.dexlanka.erp.forecasting.ShipmentForecaster.Prediction;
import lk.dexlanka.erp.forecasting.ShipmentForecaster.Status;
import lk.dexlanka.erp.forecasting.ShipmentForecaster.Week;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** One finished good's weekly outbound shipment history and deterministic forecast. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class ForecastQuery {
    private static final int HISTORY_WEEKS = 52;
    private static final int MAX_HORIZON = 12;
    private static final String SHIPMENT_ROWS = """
            FROM lots l
            JOIN deliveries d ON d.tenant_id=l.tenant_id AND in_company(d.company_id) AND d.lot_id=l.id
            WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=?
            """;

    private final Store s;
    private final Entitlements entitlements;

    ForecastQuery(Store s, Entitlements entitlements) {
        this.s = s;
        this.entitlements = entitlements;
    }

    record Item(String id, String sku, String name, String unit) {}

    record Source(String measure, String quantityField, String itemField, String timestampField, String timeZone) {}

    record Coverage(
            LocalDate historyStart,
            LocalDate cutoffExclusive,
            LocalDate observedFrom,
            int observedWeeks,
            long positiveWeeks,
            long shipmentRows) {}

    record Result(
            Item item,
            LocalDate asOf,
            int horizonWeeks,
            Source source,
            Coverage coverage,
            List<Week> history,
            Status status,
            Evaluation evaluation,
            Method method,
            List<Prediction> forecast) {}

    public Result item(Actor actor, String itemId, LocalDate requestedAsOf, int horizonWeeks) {
        actor.allow("PLANNER");
        // Security review 22 December 2026 (L4): the history is deliveries, which belong to Sales and procurement;
        // without that section the item has no shipment history here (the forecast then reports too little history).
        boolean shipments = entitlements.of(actor.tenant()).includes("SALES_PROCUREMENT");
        LocalDate today = Store.today();
        LocalDate asOf = requestedAsOf == null ? today : requestedAsOf;
        if (asOf.isAfter(today) || asOf.getYear() < 2)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a valid past or current as-of date");
        if (horizonWeeks < 1 || horizonWeeks > MAX_HORIZON)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a forecast horizon of 1 to 12 weeks");

        var row = s.one(
                "SELECT id,sku,name,uom FROM items WHERE tenant_id=? AND id=? AND type='FINISHED_GOOD'",
                actor.tenant(),
                itemId);
        Item item = new Item(str(row, "id"), str(row, "sku"), str(row, "name"), str(row, "uom"));
        LocalDate cutoff = asOf.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate start = cutoff.minusWeeks(HISTORY_WEEKS);
        OffsetDateTime startAt = start.atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        OffsetDateTime cutoffAt = cutoff.atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();

        // Shipment allocations are posted by SalesService in the stock and delivery transaction. Their quantity is
        // already in base units. The shipped lot also identifies the item on older migrated deliveries.
        var actuals = !shipments
                ? List.<Week>of()
                : s.db().query(
                                """
                        SELECT date_trunc('week',d.created_at AT TIME ZONE 'Asia/Colombo')::date AS week_start,
                               SUM(d.quantity) AS quantity,COUNT(*) AS shipment_rows
                        """ + SHIPMENT_ROWS + """
                                   AND d.created_at>=? AND d.created_at<?
                                 GROUP BY 1 ORDER BY 1
                                """,
                                (rs, rowNum) -> new Week(
                                        rs.getObject("week_start", LocalDate.class),
                                        rs.getBigDecimal("quantity"),
                                        rs.getLong("shipment_rows")),
                                actor.tenant(),
                                itemId,
                                startAt,
                                cutoffAt);
        boolean earlierShipment = shipments
                && Boolean.TRUE.equals(s.db().queryForObject(
                                "SELECT EXISTS (SELECT 1 " + SHIPMENT_ROWS + " AND d.created_at<?)",
                                Boolean.class,
                                actor.tenant(),
                                itemId,
                                startAt));
        LocalDate observedFrom = earlierShipment
                ? start
                : actuals.isEmpty() ? null : actuals.getFirst().weekStart();
        var recordedWeeks = new HashMap<LocalDate, Week>();
        actuals.forEach(week -> recordedWeeks.put(week.weekStart(), week));
        var history = new ArrayList<Week>(HISTORY_WEEKS);
        var observed = new ArrayList<Week>(HISTORY_WEEKS);
        for (LocalDate week = start; week.isBefore(cutoff); week = week.plusWeeks(1)) {
            if (observedFrom == null || week.isBefore(observedFrom)) {
                history.add(new Week(week, null, null));
            } else {
                Week actual = recordedWeeks.getOrDefault(week, new Week(week, BigDecimal.ZERO, 0L));
                history.add(actual);
                observed.add(actual);
            }
        }
        var model = ShipmentForecaster.fit(observed, cutoff, horizonWeeks);
        var coverage = new Coverage(
                start,
                cutoff,
                observedFrom,
                observed.size(),
                actuals.size(),
                actuals.stream().mapToLong(Week::shipmentRows).sum());
        return new Result(
                item,
                asOf,
                horizonWeeks,
                new Source(
                        "GROSS_SHIPPED",
                        "deliveries.quantity",
                        "lots.item_id",
                        "deliveries.created_at",
                        BUSINESS_ZONE.getId()),
                coverage,
                List.copyOf(history),
                model.status(),
                model.evaluation(),
                model.method(),
                model.forecast());
    }
}
