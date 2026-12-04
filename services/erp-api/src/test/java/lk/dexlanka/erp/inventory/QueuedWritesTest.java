package lk.dexlanka.erp.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TotpCodes;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

class QueuedWritesTest extends InventoryTestSupport {
    private static final String COUNTER_PASSWORD = "queued-counter-test-123";

    private String beginCount() {
        return str(counts.start(warehouse, new InventoryCommands.Count(raw, null, null, true, null), id()), "id");
    }

    private String line(String count, String lot) {
        return str(
                row("SELECT id FROM stock_count_lines WHERE tenant_id=? AND count_id=? AND lot_id=?", t, count, lot),
                "id");
    }

    private String entriesPath(String count) {
        return "/api/inventory/counts/" + count + "/entries";
    }

    private InventoryCommands.CountEntries entries(String line, String quantity, String version) {
        return new InventoryCommands.CountEntries(
                List.of(new InventoryCommands.CountEntry(line, bd(quantity), version)));
    }

    private org.springframework.test.web.servlet.ResultActions send(
            Actor auth, Actor owner, String path, Object body, String key) throws Exception {
        return mvc.perform(queuedCommand(owner, path, body, key).with(as(auth)));
    }

    private MockHttpServletRequestBuilder queuedCommand(Actor owner, String path, Object body, String key) {
        return commandRequest(path, body, key)
                .header("X-Dex-Queue-Tenant", owner.tenant())
                .header("X-Dex-Queue-User", owner.id());
    }

    private void grantWarehouseAccess(Actor user, List<String> warehouses) throws Exception {
        command(
                        admin,
                        "/api/admin/site-access/users/" + user.id(),
                        Map.of("restricted", true, "siteIds", List.of(), "warehouseIds", warehouses))
                .andExpect(status().isOk());
    }

    private long countEntryAudits() {
        return count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='COUNT_QUANTITIES_RECORDED'", t);
    }

    @Test
    void queuedWritesRequireTheOriginalSessionAndACurrentCsrfToken() throws Exception {
        String count = beginCount();
        String path = entriesPath(count);
        String line = line(count, resinLot);
        var body = entries(line, "100", "new");
        Actor other = createUser(t, "WAREHOUSE");
        send(other, warehouse, path, body, id())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("QUEUED_SESSION_REQUIRED"));
        var anotherTenant = createTenant("Different company queue");
        send(warehouse, createUser(anotherTenant.id(), "WAREHOUSE"), path, body, id())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("QUEUED_SESSION_REQUIRED"));
        mvc.perform(MockMvcRequestBuilders.post(path)
                        .with(as(warehouse))
                        .header("X-Dex-Queue-Tenant", t)
                        .header("X-Dex-Queue-User", warehouse.id()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("QUEUED_SESSION_REQUIRED"));
        send(warehouse, warehouse, "/api/inventory/counts/" + count + "/cancel", null, id())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("QUEUED_WRITE_NOT_SUPPORTED"));
        assertThat(row("SELECT counted_qty FROM stock_count_lines WHERE tenant_id=? AND id=?", t, line)
                        .get("counted_qty"))
                .isNull();
    }

    @Test
    void replayReusesTheOriginalResponseAfterAWriteWasApplied() throws Exception {
        String count = beginCount();
        String path = entriesPath(count);
        String line = line(count, resinLot);
        query(warehouse, "/api/inventory/counts/" + count)
                .andExpect(jsonPath("$.lines[0].entry_version").value("new"));
        var body = entries(line, "90", "new");
        String key = id();
        send(warehouse, warehouse, path, body, key).andExpect(status().isOk());
        Object timestamp = row("SELECT counted_at FROM stock_count_lines WHERE tenant_id=? AND id=?", t, line)
                .get("counted_at");
        send(warehouse, warehouse, path, body, key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(1));
        assertThat(row("SELECT counted_at FROM stock_count_lines WHERE tenant_id=? AND id=?", t, line)
                        .get("counted_at"))
                .isEqualTo(timestamp);
        send(warehouse, warehouse, path, entries(line, "88", null), id()).andExpect(status().isConflict());
    }

    @Test
    void newerCountEntriesRejectTheWholeQueuedBatch() throws Exception {
        String otherLot = lot(carton, raw, "RELEASED", "OPENING", "50", "2");
        String count = beginCount();
        String path = entriesPath(count);
        String first = line(count, resinLot);
        String changed = line(count, otherLot);
        command(warehouse, path, entries(changed, "48", null)).andExpect(status().isOk());
        var stale = new InventoryCommands.CountEntries(List.of(
                new InventoryCommands.CountEntry(first, bd("100"), "new"),
                new InventoryCommands.CountEntry(changed, bd("49"), "new")));
        send(warehouse, warehouse, path, stale, id()).andExpect(status().isConflict());
        assertThat(row("SELECT counted_qty FROM stock_count_lines WHERE tenant_id=? AND id=?", t, first)
                        .get("counted_qty"))
                .isNull();
        assertThat(decimal("SELECT counted_qty FROM stock_count_lines WHERE tenant_id=? AND id=?", t, changed))
                .isEqualByComparingTo("48");
    }

    @Test
    void scopedQueueWaitsForTwoStepSignInAndAnActiveSubscription() throws Exception {
        Actor counter = createUser(t, "WAREHOUSE", COUNTER_PASSWORD);
        grantWarehouseAccess(counter, List.of(raw));
        var firstSession = login(counter.email(), COUNTER_PASSWORD);
        String secret =
                str(json(command(firstSession, "/api/auth/mfa/setup", Map.of()).andExpect(status().isOk())), "secret");
        var enabled = json(command(
                        firstSession,
                        "/api/auth/mfa/enable",
                        Map.of("currentPassword", COUNTER_PASSWORD, "code", TotpCodes.now(secret)))
                .andExpect(status().isOk()));
        String recovery = (String) ((List<?>) enabled.get("recoveryCodes")).getFirst();

        String count = beginCount();
        String path = entriesPath(count);
        String line = line(count, resinLot);
        var body = entries(line, "95", "new");
        String key = id();
        update("""
                INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,trial_ends_on,reason)
                VALUES(?,?,'plan-standard',platform_business_date(),platform_business_date(),'Trial ended')
                """, id(), t);

        var pendingSession = login(counter.email(), COUNTER_PASSWORD);
        mvc.perform(queuedCommand(counter, path, body, key).session(pendingSession))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MFA_REQUIRED"));
        command(pendingSession, "/api/auth/mfa/verify", Map.of("code", recovery))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true));
        mvc.perform(queuedCommand(counter, path, body, key).session(pendingSession))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_EXPIRED"));
        assertThat(count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=? AND request_key=?", t, key))
                .isZero();
        assertThat(row("SELECT counted_qty FROM stock_count_lines WHERE tenant_id=? AND id=?", t, line)
                        .get("counted_qty"))
                .isNull();
        assertThat(countEntryAudits()).isZero();

        update("""
                INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,reason)
                VALUES(?,?,'plan-standard',platform_business_date(),'Subscription renewed')
                """, id(), t);
        mvc.perform(queuedCommand(counter, path, body, key).session(pendingSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(1));
        assertThat(decimal("SELECT counted_qty FROM stock_count_lines WHERE tenant_id=? AND id=?", t, line))
                .isEqualByComparingTo("95");
        assertThat(countEntryAudits()).isEqualTo(1);
    }

    @Test
    void queuedResponseRequiresTheCurrentWarehouseGrantEvenAfterTheWriteSucceeds() throws Exception {
        Actor counter = createUser(t, "WAREHOUSE", COUNTER_PASSWORD);
        grantWarehouseAccess(counter, List.of(raw));
        var firstSession = login(counter.email(), COUNTER_PASSWORD);
        String count = beginCount();
        String path = entriesPath(count);
        String line = line(count, resinLot);
        var body = entries(line, "90", "new");
        String key = id();
        var applied = json(mvc.perform(queuedCommand(counter, path, body, key).session(firstSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(1)));

        grantWarehouseAccess(counter, List.of(finished));
        mvc.perform(queuedCommand(counter, path, body, key).session(firstSession))
                .andExpect(status().isUnauthorized());
        var restrictedSession = login(counter.email(), COUNTER_PASSWORD);
        mvc.perform(queuedCommand(counter, path, body, key).session(restrictedSession))
                .andExpect(status().isNotFound());

        grantWarehouseAccess(counter, List.of(raw));
        var restoredSession = login(counter.email(), COUNTER_PASSWORD);
        assertThat(json(mvc.perform(queuedCommand(counter, path, body, key).session(restoredSession))
                        .andExpect(status().isOk())))
                .isEqualTo(applied);
        assertThat(decimal("SELECT counted_qty FROM stock_count_lines WHERE tenant_id=? AND id=?", t, line))
                .isEqualByComparingTo("90");
        assertThat(countEntryAudits()).isEqualTo(1);
    }
}
