package lk.dexlanka.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.FieldAccess;
import lk.dexlanka.erp.procurement.ProcurementCommands;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * EP-1a: cost and value fields reach only the roles of the proposed {@link FieldAccess} table. OPERATOR and VIEWER read
 * stock, orders and work centers without any cost or value field and cannot open items, purchases or BOM costs at all;
 * WAREHOUSE keeps stock values but not manufacturing costs; ADMIN, FINANCE and PLANNER see every figure.
 */
class CostFieldVisibilityTest extends RoutingTestBase {
    private final ObjectMapper mapper = new ObjectMapper();
    private String lot;
    private String order;
    private String purchase;

    @BeforeEach
    void costFixture() throws Exception {
        lot = str(row("SELECT id FROM lots WHERE tenant_id=? AND item_id=?", t, resin), "id");
        order = releasedOrder("100", bm1, "NORMAL");
        String supplier = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Supplier','SUPPLIER')", supplier, t);
        purchase = str(
                json(command(
                                planner,
                                "/api/purchases",
                                new ProcurementCommands.Purchase(
                                        supplier,
                                        resin,
                                        bd("7"),
                                        bd("41.17"),
                                        LocalDate.now().plusDays(3).toString()))
                        .andExpect(status().isOk())),
                "id");
    }

    /** The stock, order and work-center reads every role makes on its own pages. */
    private List<String> sharedReads() {
        return List.of(
                "/api/state?days=14",
                "/api/inventory/lots",
                "/api/inventory/lots/" + lot,
                "/api/inventory/ledger",
                "/api/manufacturing/orders?status=active",
                "/api/manufacturing/" + order,
                "/api/maintenance/machines",
                "/api/maintenance/machines/" + bm1);
    }

    private Set<String> keysOf(Actor actor, List<String> paths) throws Exception {
        var keys = new TreeSet<String>();
        for (String path : paths) {
            String body = query(actor, path)
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            collect(mapper.readValue(body, Object.class), keys);
        }
        return keys;
    }

    private static void collect(Object node, Set<String> keys) {
        if (node instanceof Map<?, ?> map)
            map.forEach((key, value) -> {
                keys.add(String.valueOf(key));
                collect(value, keys);
            });
        else if (node instanceof Collection<?> values) values.forEach(value -> collect(value, keys));
    }

    @Test
    void operatorAndViewerReceiveNoCostOrValueField() throws Exception {
        for (var actor : List.of(operator, viewer)) {
            var hidden = FieldAccess.hiddenFields(actor.role());
            assertThat(hidden)
                    .contains("unit_cost", "value_amount", "standard_cost", "material_cost", "hourly_rate")
                    .contains("unit_price", "line_total", "po_unit_cost", "stock_value", "value_delta");
            var keys = keysOf(actor, sharedReads());
            assertThat(keys).as(actor.role() + " reads stock").contains("lots", "quantity");
            var leaked = new ArrayList<>(keys);
            leaked.retainAll(hidden);
            assertThat(leaked)
                    .as("cost and value fields " + actor.role() + " receives")
                    .isEmpty();

            for (String gated : List.of(
                    "/api/items",
                    "/api/items/" + resin,
                    "/api/purchases/orders",
                    "/api/purchases/orders/" + purchase,
                    "/api/purchases/invoices",
                    "/api/purchases/receipts",
                    "/api/boms/" + bom + "/cost")) query(actor, gated).andExpect(status().isForbidden());
        }
    }

    @Test
    void costRolesSeeEveryFigureAndWarehouseKeepsStockValuesOnly() throws Exception {
        var finance = createUser(t, "FINANCE");
        for (var actor : List.of(admin, planner, finance)) {
            assertThat(FieldAccess.hiddenFields(actor.role())).as(actor.role()).isEmpty();
            assertThat(keysOf(actor, sharedReads()))
                    .as(actor.role())
                    .contains("unit_cost", "value_amount", "standard_cost", "material_cost", "hourly_rate");
        }
        assertThat(keysOf(planner, List.of("/api/purchases/orders", "/api/purchases/orders/" + purchase)))
                .contains("total");

        var keys = keysOf(warehouse, sharedReads());
        assertThat(keys).contains("unit_cost", "value_amount", "standard_cost");
        assertThat(keys).doesNotContain("material_cost", "estimated_cost", "finished_cost", "hourly_rate");
        assertThat(keysOf(warehouse, List.of("/api/purchases/orders/" + purchase)))
                .contains("total");
    }
}
