package lk.dexlanka.erp.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;

class ScopedCycleCountTest extends InventoryTestSupport {
    private static final String COUNTS = "/api/inventory/counts";

    @Test
    void assignedCounterCanRecordAndSubmitButCannotReplayAfterTheGrantIsRemoved() throws Exception {
        openingStock(admin, bottle, finished, "20", "5");
        String otherCount =
                str(counts.start(admin, new InventoryCommands.Count(finished, null, null, true, null), id()), "id");
        update("UPDATE users SET warehouse_scoped=true WHERE tenant_id=? AND id=?", t, warehouse.id());
        update(
                "INSERT INTO user_warehouse_grants(tenant_id,user_id,warehouse_id) VALUES(?,?,?)",
                t,
                warehouse.id(),
                raw);

        var wholeWarehouse = new InventoryCommands.Count(raw, null, null, true, "Scoped test count");
        String key = id();
        String count = str(json(command(warehouse, COUNTS, wholeWarehouse, key).andExpect(status().isOk())), "id");
        command(warehouse, COUNTS, wholeWarehouse, key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(count));
        command(warehouse, COUNTS, new InventoryCommands.Count(raw, resin, null, false, null))
                .andExpect(status().isConflict());
        command(warehouse, COUNTS, new InventoryCommands.Count(finished, null, null, false, null))
                .andExpect(status().isNotFound());
        command(warehouse, COUNTS + "/" + otherCount + "/submit", null).andExpect(status().isNotFound());

        String line = str(row("SELECT id FROM stock_count_lines WHERE tenant_id=? AND count_id=?", t, count), "id");
        String path = COUNTS + "/" + count;
        command(
                        warehouse,
                        path + "/entries",
                        new InventoryCommands.CountEntries(List.of(new InventoryCommands.CountEntry(line, bd("100")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(1));
        command(warehouse, path + "/submit", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVIEW"));
        command(warehouse, path + "/post", null).andExpect(status().isForbidden());

        update("DELETE FROM user_warehouse_grants WHERE tenant_id=? AND user_id=?", t, warehouse.id());
        command(warehouse, COUNTS, wholeWarehouse, key).andExpect(status().isNotFound());
        command(warehouse, path + "/cancel", null).andExpect(status().isNotFound());
        command(admin, path + "/post", null).andExpect(status().isOk());
        assertThat(quantity(resinLot)).isEqualByComparingTo("100");
    }

    @Test
    void scopedCounterCannotEditALegacyLineFromAnotherWarehouse() throws Exception {
        String outside = openingStock(admin, bottle, finished, "20", "5");
        String count = str(counts.start(admin, new InventoryCommands.Count(raw, null, null, false, null), id()), "id");
        String line = str(row("SELECT id FROM stock_count_lines WHERE tenant_id=? AND count_id=?", t, count), "id");
        update("UPDATE stock_count_lines SET lot_id=?,item_id=? WHERE tenant_id=? AND id=?", outside, bottle, t, line);
        update("UPDATE users SET warehouse_scoped=true WHERE tenant_id=? AND id=?", t, warehouse.id());
        update(
                "INSERT INTO user_warehouse_grants(tenant_id,user_id,warehouse_id) VALUES(?,?,?)",
                t,
                warehouse.id(),
                raw);

        String path = COUNTS + "/" + count;
        query(warehouse, path)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines").isEmpty());
        command(
                        warehouse,
                        path + "/entries",
                        new InventoryCommands.CountEntries(List.of(new InventoryCommands.CountEntry(line, bd("1")))))
                .andExpect(status().isNotFound());
        command(warehouse, path + "/submit", null).andExpect(status().isConflict());
        command(warehouse, path + "/cancel", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines").value(0));
    }
}
