package lk.dexlanka.erp.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.telemetry.TelemetryCommands.Batch;
import lk.dexlanka.erp.telemetry.TelemetryCommands.Observation;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

class TelemetryObservationsTest extends IntegrationTestBase {
    private static final String PREVIEW = "/api/telemetry/preview";
    private static final String IMPORT = "/api/telemetry/import";
    private static final String LIST = "/api/telemetry/observations";
    private static final String SOURCE = "test-line-1";
    private static final String AT = "2025-02-01T07:45:00.123456Z";
    private static final String ACTION = "TELEMETRY_OBSERVATIONS_IMPORTED";

    @Test
    void previewsWithoutWritesAndReplaysAnImportAcrossEquivalentTimestampOffsets() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        String machine = machine(tenant, "M-1");
        var original = batch(machine, new Observation("e-1", "2025-02-01T13:15:00.123456789+05:30", "STOPPED"));
        var equivalent = batch(machine, new Observation("e-1", AT, "STOPPED"));

        assertCounts(admin, PREVIEW, original, 1, 0);
        assertThat(observations(tenant)).isZero();
        assertThat(count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=?", tenant.id()))
                .isZero();
        assertThat(audits(tenant)).isZero();

        String requestKey = id();
        var first = json(command(admin, IMPORT, original, requestKey).andExpect(status().isOk()));
        var replay = json(command(admin, IMPORT, equivalent, requestKey).andExpect(status().isOk()));
        assertThat(first)
                .containsEntry("accepted", 1)
                .containsEntry("duplicates", 0)
                .containsEntry("total", 1);
        assertThat(replay).isEqualTo(first);
        assertCounts(admin, PREVIEW, equivalent, 0, 1);
        assertCounts(admin, IMPORT, equivalent, 0, 1);
        assertThat(observations(tenant)).isEqualTo(1);
        assertThat(audits(tenant)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM outbox_events WHERE tenant_id=? AND event_type=?", tenant.id(), ACTION))
                .isEqualTo(1);
        assertThat(row("SELECT received_by FROM telemetry_observations WHERE tenant_id=?", tenant.id()))
                .containsEntry("received_by", admin.id());
        query(admin, LIST)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].source").value(SOURCE))
                .andExpect(jsonPath("$.items[0].eventId").value("e-1"))
                .andExpect(jsonPath("$.items[0].machineId").value(machine))
                .andExpect(jsonPath("$.items[0].machineName").value("Work center M-1"))
                .andExpect(jsonPath("$.items[0].state").value("STOPPED"))
                .andExpect(jsonPath("$.items[0].observedAt").value(AT))
                .andExpect(jsonPath("$.items[0].receivedAt").isNotEmpty())
                .andExpect(jsonPath("$.next").value(""));
        assertThat(row("SELECT status FROM machines WHERE tenant_id=? AND id=?", tenant.id(), machine))
                .containsEntry("status", "IDLE");
        assertThat(count("SELECT COUNT(*) FROM machine_status_changes WHERE tenant_id=?", tenant.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM downtime_events WHERE tenant_id=?", tenant.id()))
                .isZero();
    }

    @Test
    void rechecksThePreviewAndRejectsConflictingBatchesAtomically() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        String machine = machine(tenant, "M-1");
        String otherMachine = machine(tenant, "M-2");
        var waiting = batch(machine, event("new"), new Observation("same", AT, "STOPPED"));
        assertCounts(admin, PREVIEW, waiting, 2, 0);
        assertCounts(admin, IMPORT, batch(machine, event("same")), 1, 0);

        String failedKey = id();
        command(admin, IMPORT, waiting, failedKey).andExpect(status().isConflict());
        command(admin, PREVIEW, waiting).andExpect(status().isConflict());
        command(admin, IMPORT, batch(otherMachine, event("same"))).andExpect(status().isConflict());
        command(admin, IMPORT, batch(machine, new Observation("same", "2025-02-01T07:46:00Z", "RUNNING")))
                .andExpect(status().isConflict());
        assertThat(observations(tenant)).isEqualTo(1);
        assertThat(audits(tenant)).isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=? AND request_key=?",
                        tenant.id(),
                        failedKey))
                .isZero();

        var mixed = batch(machine, event("new"), event("same"));
        assertCounts(admin, PREVIEW, mixed, 1, 1);
        assertCounts(admin, IMPORT, mixed, 1, 1);
    }

    @Test
    void requiresAdminAndIsolatesRecordsAndCursorsByTenant() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        var planner = createUser(tenant.id(), "PLANNER");
        String machine = machine(tenant, "M-1");
        var foreign = createTenant();
        var foreignAdmin = createUser(foreign.id(), "ADMIN");
        String foreignMachine = machine(foreign, "M-1");
        var body = batch(machine, event("shared"));

        mvc.perform(get(LIST)).andExpect(status().isUnauthorized());
        mvc.perform(commandRequest(PREVIEW, body)).andExpect(status().isUnauthorized());
        mvc.perform(commandRequest(IMPORT, body)).andExpect(status().isUnauthorized());
        query(planner, LIST).andExpect(status().isForbidden());
        command(planner, PREVIEW, body).andExpect(status().isForbidden());
        command(planner, IMPORT, body).andExpect(status().isForbidden());
        command(foreignAdmin, PREVIEW, body).andExpect(status().isNotFound());
        command(foreignAdmin, IMPORT, body).andExpect(status().isNotFound());

        assertCounts(admin, IMPORT, body, 1, 0);
        assertCounts(foreignAdmin, IMPORT, batch(foreignMachine, event("shared")), 1, 0);
        String foreignCursor = str(row("SELECT id FROM telemetry_observations WHERE tenant_id=?", foreign.id()), "id");
        query(admin, LIST)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].machineId").value(machine));
        query(admin, LIST + "?before=" + foreignCursor)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.next").value(""));
    }

    @Test
    void paginatesInIngestionOrderAndLeavesAStableEmptyCursorAtTheEnd() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        String machine = machine(tenant, "M-1");
        assertCounts(admin, IMPORT, batch(machine, event("first")), 1, 0);
        assertCounts(admin, IMPORT, batch(machine, new Observation("second", "2024-02-01T07:45:00Z", "IDLE")), 1, 0);

        var first = json(query(admin, LIST + "?limit=1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].eventId").value("second")));
        String cursor = str(first, "next");
        assertThat(cursor).isNotBlank();
        query(admin, LIST + "?limit=1&before=" + cursor)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].eventId").value("first"))
                .andExpect(jsonPath("$.next").value(""));
        query(admin, LIST + "?limit=0").andExpect(status().isBadRequest());
        query(admin, LIST + "?limit=201").andExpect(status().isBadRequest());
    }

    @Test
    void filtersByAnOwnedWorkCenterAndScopesItsCursor() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        String machine = machine(tenant, "M-1");
        String otherMachine = machine(tenant, "M-2");
        var foreign = createTenant();
        var foreignAdmin = createUser(foreign.id(), "ADMIN");
        String foreignMachine = machine(foreign, "M-1");

        assertCounts(admin, IMPORT, batch(machine, event("first")), 1, 0);
        assertCounts(admin, IMPORT, batch(otherMachine, event("other")), 1, 0);
        assertCounts(admin, IMPORT, batch(machine, event("second")), 1, 0);
        assertCounts(foreignAdmin, IMPORT, batch(foreignMachine, event("foreign")), 1, 0);
        String filter = LIST + "?machineId=" + machine + "&limit=1";
        query(admin, LIST)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3));
        query(admin, LIST + "?machineId=" + otherMachine)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].eventId").value("other"));

        var page = json(query(admin, filter)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].eventId").value("second"))
                .andExpect(jsonPath("$.items[0].machineId").value(machine)));
        String cursor = str(page, "next");
        assertThat(cursor).isNotBlank();
        query(admin, filter + "&before=" + cursor)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].eventId").value("first"))
                .andExpect(jsonPath("$.next").value(""));

        // A cursor from another work center or tenant, or an unknown one, never leaks rows past the filter.
        String otherCursor = str(row("SELECT id FROM telemetry_observations WHERE machine_id=?", otherMachine), "id");
        String foreignCursor =
                str(row("SELECT id FROM telemetry_observations WHERE machine_id=?", foreignMachine), "id");
        for (String invalidCursor : List.of(otherCursor, foreignCursor, id())) {
            query(admin, filter + "&before=" + invalidCursor)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items").isEmpty())
                    .andExpect(jsonPath("$.next").value(""));
        }
    }

    @Test
    void pagesOneWorkCenterCompletelyWhenReceivedTimesTie() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        var operator = createUser(tenant.id(), "OPERATOR");
        String machine = machine(tenant, "M-1");
        String otherMachine = machine(tenant, "M-2");
        var tied = OffsetDateTime.parse("2025-03-01T08:00:00Z");
        for (int i = 0; i < 7; i++) {
            insertObservation(tenant, admin, i % 3 == 0 ? otherMachine : machine, "tie-" + i, tied);
            insertObservation(tenant, admin, machine, "early-" + i, tied.minusMinutes(i + 1));
        }
        List<String> expected = rows("""
                        SELECT event_id FROM telemetry_observations
                        WHERE tenant_id=? AND machine_id=? ORDER BY received_at DESC,id DESC
                        """, tenant.id(), machine).stream()
                .map(r -> str(r, "event_id"))
                .toList();
        assertThat(expected).hasSize(11);

        var seen = new ArrayList<String>();
        String before = "";
        for (int guard = 0; guard < 10; guard++) {
            var page = json(query(operator, LIST + "?limit=2&machineId=" + machine + "&before=" + before)
                    .andExpect(status().isOk()));
            @SuppressWarnings("unchecked")
            var items = (List<Map<String, Object>>) page.get("items");
            items.forEach(item -> {
                assertThat(item).containsEntry("machineId", machine);
                seen.add(str(item, "eventId"));
            });
            before = str(page, "next");
            if (before.isEmpty()) break;
        }
        assertThat(before).isEmpty();
        assertThat(seen).containsExactlyElementsOf(expected);
    }

    @Test
    void opensOneWorkCenterToEveryRoleButKeepsTheTenantHistoryAndImportsForAdministrators() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        String machine = machine(tenant, "M-1");
        var foreign = createTenant();
        var foreignAdmin = createUser(foreign.id(), "ADMIN");
        String foreignMachine = machine(foreign, "M-1");
        assertCounts(admin, IMPORT, batch(machine, event("visible")), 1, 0);
        assertCounts(foreignAdmin, IMPORT, batch(foreignMachine, event("hidden")), 1, 0);
        var body = batch(machine, event("blocked"));

        mvc.perform(get(LIST + "?machineId=" + machine)).andExpect(status().isUnauthorized());
        for (String role :
                List.of("PLANNER", "WAREHOUSE", "OPERATOR", "QUALITY", "SALES", "VIEWER", "MAINTENANCE", "FINANCE")) {
            var actor = createUser(tenant.id(), role);
            query(actor, LIST + "?machineId=" + machine)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].eventId").value("visible"))
                    .andExpect(jsonPath("$.items[0].receivedBy").doesNotExist());
            query(actor, LIST).andExpect(status().isForbidden());
            query(actor, LIST + "?limit=5").andExpect(status().isForbidden());
            query(actor, LIST + "?machineId=" + foreignMachine).andExpect(status().isNotFound());
            command(actor, PREVIEW, body).andExpect(status().isForbidden());
            command(actor, IMPORT, body).andExpect(status().isForbidden());
        }
        assertThat(observations(tenant)).isEqualTo(1);
    }

    @Test
    void rejectsMalformedWorkCentersAndHidesOtherTenantsOnes() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        var viewer = createUser(tenant.id(), "VIEWER");
        var foreign = createTenant();
        var foreignAdmin = createUser(foreign.id(), "ADMIN");
        String foreignMachine = machine(foreign, "M-1");
        assertCounts(foreignAdmin, IMPORT, batch(foreignMachine, event("foreign")), 1, 0);

        for (var actor : List.of(admin, viewer)) {
            for (String invalid : List.of("", "%20", "a%20b", "x'%20OR%20'1'='1", "a".repeat(101))) {
                query(actor, LIST + "?machineId=" + invalid).andExpect(status().isBadRequest());
            }
            query(actor, LIST + "?machineId=" + foreignMachine)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.items").doesNotExist());
            query(actor, LIST + "?machineId=" + id()).andExpect(status().isNotFound());
        }
        query(viewer, LIST + "?machineId=" + foreignMachine + "&limit=0").andExpect(status().isBadRequest());
    }

    @Test
    void appliesTheWorkCenterHistoryIndexMigration() {
        assertThat(row("SELECT success FROM flyway_schema_history WHERE version='34'"))
                .containsEntry("success", true);
        assertThat(str(
                        row(
                                "SELECT indexdef FROM pg_indexes WHERE tablename='telemetry_observations' AND indexname=?",
                                "telemetry_observations_machine_recent"),
                        "indexdef"))
                .contains("(tenant_id, machine_id, received_at DESC, id DESC)");
    }

    @Test
    void rejectsInvalidObservationsAndBatchesBeforeAnyWrite() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        String machine = machine(tenant, "M-1");
        var oversized =
                IntStream.rangeClosed(1, 201).mapToObj(i -> event("event-" + i)).toList();
        for (var body : List.of(
                new Batch("invalid source", machine, List.of(event("event-1"))),
                new Batch(SOURCE, machine, List.of()),
                new Batch(SOURCE, machine, oversized),
                new Batch(SOURCE, machine, Collections.singletonList(null)),
                batch(machine, event("invalid event")),
                batch(machine, event("same"), event("same")),
                batch(machine, new Observation("event-1", "2025-02-01T13:15:00", "IDLE")),
                batch(machine, new Observation("event-1", "2025-02-30T15:00:00Z", "IDLE")),
                batch(machine, new Observation("event-1", "2999-01-01T00:00:00Z", "RUNNING")),
                batch(machine, new Observation("event-1", AT, "MAINTENANCE")))) {
            command(admin, PREVIEW, body).andExpect(status().isBadRequest());
            command(admin, IMPORT, body).andExpect(status().isBadRequest());
        }
        assertThat(observations(tenant)).isZero();
        assertThat(audits(tenant)).isZero();
    }

    @Test
    void keepsObservationsImmutableInTheDatabase() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        String machine = machine(tenant, "M-1");
        assertCounts(admin, IMPORT, batch(machine, event("saved")), 1, 0);
        assertThatThrownBy(
                        () -> update("UPDATE telemetry_observations SET state='IDLE' WHERE tenant_id=?", tenant.id()))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("Posted history is immutable");
        assertThatThrownBy(() -> update("DELETE FROM telemetry_observations WHERE tenant_id=?", tenant.id()))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("Posted history is immutable");
        assertThat(observations(tenant)).isEqualTo(1);
    }

    private String machine(TestTenant tenant, String code) {
        String machine = id();
        update("""
                INSERT INTO machines(id,tenant_id,factory_id,code,name,kind,status,hourly_rate)
                VALUES(?,?,?,?,?,'INJECTION','IDLE',0)
                """, machine, tenant.id(), tenant.plant(), code, "Work center " + code);
        return machine;
    }

    private void insertObservation(
            TestTenant tenant, Actor receiver, String machine, String eventId, OffsetDateTime receivedAt) {
        update("""
                INSERT INTO telemetry_observations
                    (id,tenant_id,machine_id,source,event_id,observed_at,state,received_at,received_by)
                VALUES(?,?,?,?,?,?,'RUNNING',?,?)
                """, id(), tenant.id(), machine, SOURCE, eventId, receivedAt, receivedAt, receiver.id());
    }

    private static Observation event(String eventId) {
        return new Observation(eventId, AT, "RUNNING");
    }

    private static Batch batch(String machine, Observation... events) {
        return new Batch(SOURCE, machine, List.of(events));
    }

    private void assertCounts(Actor actor, String path, Batch request, int accepted, int duplicates) throws Exception {
        command(actor, path, request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(accepted))
                .andExpect(jsonPath("$.duplicates").value(duplicates))
                .andExpect(jsonPath("$.total").value(accepted + duplicates));
    }

    private long observations(TestTenant tenant) {
        return count("SELECT COUNT(*) FROM telemetry_observations WHERE tenant_id=?", tenant.id());
    }

    private long audits(TestTenant tenant) {
        return count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action=?", tenant.id(), ACTION);
    }
}
