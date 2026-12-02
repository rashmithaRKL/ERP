package lk.dexlanka.erp.telemetry;

import static lk.dexlanka.erp.platform.Store.require;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Accepts administrator-reviewed observations into a separate history for each tenant. */
@Service
class TelemetryService {
    private static final Instant FIRST_SUPPORTED = Instant.parse("0001-01-01T00:00:00Z");
    private static final Pattern MACHINE_ID = Pattern.compile("[A-Za-z0-9._-]{1,100}");

    private final Store s;
    private final NamedParameterJdbcTemplate named;

    TelemetryService(Store s) {
        this.s = s;
        this.named = new NamedParameterJdbcTemplate(s.db());
    }

    @Transactional(readOnly = true)
    public Map<String, Object> preview(Actor actor, TelemetryCommands.Batch request) {
        actor.allow();
        Batch batch = normalize(request);
        return counts(batch, newEvents(actor, batch).size());
    }

    @Transactional
    public Map<String, Object> importObservations(Actor actor, String key, TelemetryCommands.Batch request) {
        actor.allow();
        Batch batch = normalize(request);
        return s.once(actor, key, "telemetry-import:" + batch.machineId(), batch, () -> {
            List<Event> incoming = newEvents(actor, batch);
            if (!incoming.isEmpty()) {
                var rows = incoming.stream()
                        .map(event -> new Object[] {
                            Store.id(),
                            actor.tenant(),
                            batch.machineId(),
                            batch.source(),
                            event.eventId(),
                            event.observedAt().atOffset(ZoneOffset.UTC),
                            event.state(),
                            actor.id()
                        })
                        .toList();
                s.db().batchUpdate("""
                        INSERT INTO telemetry_observations
                            (id,tenant_id,machine_id,source,event_id,observed_at,state,received_by)
                        VALUES (?,?,?,?,?,?,?,?)
                        """, rows);
                s.audit(
                        actor,
                        "TELEMETRY_OBSERVATIONS_IMPORTED",
                        batch.machineId(),
                        "Imported " + incoming.size() + " work-center observations from " + batch.source());
            }
            return counts(batch, incoming.size());
        });
    }

    private List<Event> newEvents(Actor actor, Batch batch) {
        requireMachine(actor, batch.machineId());
        var eventIds = batch.observations().stream().map(Event::eventId).toList();
        var existing = named
                .query(
                        """
                        SELECT machine_id,event_id,observed_at,state
                        FROM telemetry_observations
                        WHERE tenant_id=:tenant AND source=:source AND event_id IN (:ids)
                        """,
                        Map.of("tenant", actor.tenant(), "source", batch.source(), "ids", eventIds),
                        (rs, row) -> new Stored(
                                rs.getString("machine_id"),
                                new Event(
                                        rs.getString("event_id"),
                                        rs.getObject("observed_at", OffsetDateTime.class)
                                                .toInstant(),
                                        rs.getString("state"))))
                .stream()
                .collect(Collectors.toMap(stored -> stored.event().eventId(), Function.identity()));
        var incoming = new ArrayList<Event>();
        for (Event event : batch.observations()) {
            Stored old = existing.get(event.eventId());
            if (old == null) incoming.add(event);
            else
                require(
                        old.machineId().equals(batch.machineId()) && old.event().equals(event),
                        "Event " + event.eventId() + " already exists with different observation data");
        }
        return incoming;
    }

    private static Batch normalize(TelemetryCommands.Batch request) {
        Instant now = Instant.now();
        var seen = new HashSet<String>();
        var events = new ArrayList<Event>();
        for (var row : request.observations()) {
            if (!seen.add(row.eventId()))
                throw badRequest("Event " + row.eventId() + " appears more than once in this batch");
            Instant observed;
            try {
                observed = OffsetDateTime.parse(row.observedAt()).toInstant();
            } catch (DateTimeException e) {
                throw badRequest("Event " + row.eventId() + " needs an ISO-8601 timestamp with a UTC offset");
            }
            if (observed.isBefore(FIRST_SUPPORTED) || observed.isAfter(now))
                throw badRequest("Event " + row.eventId() + " needs a timestamp from year 0001 through now");
            events.add(new Event(row.eventId(), observed.truncatedTo(ChronoUnit.MICROS), row.state()));
        }
        return new Batch(request.source(), request.machineId(), List.copyOf(events));
    }

    private static Map<String, Object> counts(Batch batch, int accepted) {
        int total = batch.observations().size();
        return Map.of("accepted", accepted, "duplicates", total - accepted, "total", total);
    }

    /**
     * The tenant-wide history is ADMIN-only (V33). One work center's history (V34) is readable by every role, because
     * the Work centers page that shows it is open to every role; it carries only the stored observation fields.
     */
    Page observations(Actor actor, int limit, String before, String machineId) {
        if (machineId == null) actor.allow();
        else if (!MACHINE_ID.matcher(machineId).matches()) throw badRequest("Choose a valid work center");
        if (limit < 1 || limit > 200) throw badRequest("Choose a page size between 1 and 200");
        if (machineId != null) requireMachine(actor, machineId);
        String machineScope = machineId == null ? "" : "AND machine_id=:machineId";
        var parameters = new MapSqlParameterSource()
                .addValue("tenant", actor.tenant())
                .addValue("machineId", machineId)
                .addValue("before", before == null || before.isBlank() ? null : before)
                .addValue("limit", limit + 1);
        var rows = named.query(
                """
                WITH scoped AS NOT MATERIALIZED (
                    SELECT *
                    FROM telemetry_observations
                    WHERE tenant_id=:tenant %s
                )
                SELECT o.id,o.source,o.machine_id,m.name AS machine_name,o.event_id,o.observed_at,o.state,o.received_at
                FROM scoped o
                JOIN machines m ON m.tenant_id=o.tenant_id AND m.id=o.machine_id
                WHERE CAST(:before AS text) IS NULL OR (o.received_at,o.id) <
                    (SELECT c.received_at,c.id FROM scoped c WHERE c.id=:before)
                ORDER BY o.received_at DESC,o.id DESC
                LIMIT :limit
                """.formatted(machineScope),
                parameters,
                (rs, row) -> new Observation(
                        rs.getString("id"),
                        rs.getString("source"),
                        rs.getString("machine_id"),
                        rs.getString("machine_name"),
                        rs.getString("event_id"),
                        rs.getObject("observed_at", OffsetDateTime.class)
                                .toInstant()
                                .toString(),
                        rs.getString("state"),
                        rs.getObject("received_at", OffsetDateTime.class)
                                .toInstant()
                                .toString()));
        if (rows.size() <= limit) return new Page(rows, "");
        var items = rows.subList(0, limit);
        return new Page(items, items.getLast().id());
    }

    private void requireMachine(Actor actor, String machineId) {
        s.one("SELECT id FROM machines WHERE tenant_id=? AND id=?", actor.tenant(), machineId);
    }

    private static ResponseStatusException badRequest(String detail) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
    }

    private record Batch(String source, String machineId, List<Event> observations) {}

    private record Event(String eventId, Instant observedAt, String state) {}

    private record Stored(String machineId, Event event) {}

    record Observation(
            String id,
            String source,
            String machineId,
            String machineName,
            String eventId,
            String observedAt,
            String state,
            String receivedAt) {}

    record Page(List<Observation> items, String next) {}
}
