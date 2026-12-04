package lk.dexlanka.erp.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

class QueuedWritesTest extends InventoryTestSupport {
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
        return mvc.perform(commandRequest(path, body, key)
                .with(as(auth))
                .header("X-Dex-Queue-Tenant", owner.tenant())
                .header("X-Dex-Queue-User", owner.id()));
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
}
