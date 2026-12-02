package lk.dexlanka.erp.forecasting;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;

class ForecastQueryTest extends IntegrationTestBase {
    private static final LocalDate CUTOFF = LocalDate.of(2025, 10, 6);

    @Test
    void forecastsGrossBaseUnitShipmentsByCompletedColomboWeek() throws Exception {
        var own = createTenant();
        var planner = createUser(own.id(), "PLANNER");
        var item = item(own);
        for (int i = 12; i >= 1; i--) {
            if (i != 11) {
                shipment(own, item, dayStart(CUTOFF.minusWeeks(i)), "12", i == 12 ? "3" : "0");
            }
        }
        shipment(own, item, dayStart(CUTOFF).minusSeconds(1), "6", "0");
        shipment(own, item, dayStart(CUTOFF), "60", "0");

        query(planner, path(item) + "?asOf=2025-10-09&horizonWeeks=2")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.unit").value("pcs"))
                .andExpect(jsonPath("$.asOf").value("2025-10-09"))
                .andExpect(jsonPath("$.source.measure").value("GROSS_SHIPPED"))
                .andExpect(jsonPath("$.source.timeZone").value("Asia/Colombo"))
                .andExpect(jsonPath("$.coverage.cutoffExclusive").value("2025-10-06"))
                .andExpect(jsonPath("$.coverage.observedWeeks").value(12))
                .andExpect(jsonPath("$.coverage.positiveWeeks").value(11))
                .andExpect(jsonPath("$.coverage.shipmentRows").value(12))
                .andExpect(jsonPath("$.history.length()").value(52))
                .andExpect(jsonPath("$.history[39].quantity").value(nullValue()))
                .andExpect(jsonPath("$.history[40].quantity").value(12))
                .andExpect(jsonPath("$.history[41].quantity").value(0))
                .andExpect(jsonPath("$.history[51].quantity").value(18))
                .andExpect(jsonPath("$.evaluation.validationWeeks").value(4))
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.forecast.length()").value(2))
                .andExpect(jsonPath("$.forecast[0].weekStart").value("2025-10-06"));
    }

    @Test
    void scopesReadsToTenantAndDeniesUnauthorizedRoles() throws Exception {
        var own = createTenant();
        var other = createTenant();
        var ownItem = item(own);
        var otherItem = item(other);
        shipment(other, otherItem, dayStart(CUTOFF.minusWeeks(2)), "12", "0");
        var admin = createUser(own.id(), "ADMIN");
        var viewer = createUser(own.id(), "VIEWER");

        query(admin, path(ownItem) + "?asOf=" + CUTOFF)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.coverage.observedWeeks").value(0))
                .andExpect(jsonPath("$.status").value("NO_HISTORY"))
                .andExpect(jsonPath("$.forecast.length()").value(0));
        query(admin, path(otherItem)).andExpect(status().isNotFound());
        query(viewer, path(ownItem)).andExpect(status().isForbidden());
        query(admin, path(ownItem) + "?horizonWeeks=13").andExpect(status().isBadRequest());
        query(admin, path(ownItem) + "?asOf=" + Store.today().plusDays(1)).andExpect(status().isBadRequest());
    }

    @Test
    void earlierShipmentEstablishesCoverageEvenWhenWindowHasNoShipments() throws Exception {
        var own = createTenant();
        var item = item(own);
        shipment(own, item, dayStart(CUTOFF.minusWeeks(53)), "12", "0");

        query(createUser(own.id(), "PLANNER"), path(item) + "?asOf=" + CUTOFF)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.coverage.observedWeeks").value(52))
                .andExpect(jsonPath("$.coverage.shipmentRows").value(0))
                .andExpect(jsonPath("$.history[0].quantity").value(0))
                .andExpect(jsonPath("$.status").value("SPARSE_HISTORY"));
    }

    private String item(TestTenant tenant) {
        String item = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost) VALUES(?,?,'FG','Bottle','FINISHED_GOOD','pcs',1)",
                item,
                tenant.id());
        return item;
    }

    /** A posted delivery allocation with a controlled historical timestamp. The order was entered in boxes. */
    private void shipment(TestTenant tenant, String item, OffsetDateTime postedAt, String quantity, String returned) {
        String partner = id();
        String order = id();
        String line = id();
        String lot = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Customer','CUSTOMER')", partner, tenant.id());
        update(
                "INSERT INTO sales_orders(id,tenant_id,number,customer_id,due_date,status) VALUES(?,?,?,?,?,'CONFIRMED')",
                order,
                tenant.id(),
                order,
                partner,
                CUTOFF);
        update("""
                INSERT INTO sales_order_lines(id,tenant_id,sales_order_id,line_no,product_id,quantity,unit,factor,
                                              base_quantity,unit_price,base_unit_price,delivered)
                VALUES(?,?,?,1,?,100,'box',12,1200,12,1,?)
                """, line, tenant.id(), order, item, bd(quantity));
        update("""
                INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost)
                VALUES(?,?,?,?,?,'RELEASED','OPENING','TEST',1)
                """, lot, tenant.id(), lot, item, tenant.finishedWarehouse());
        update("""
                INSERT INTO deliveries(id,tenant_id,sales_order_id,sales_order_line_id,lot_id,quantity,reference,
                                       revenue_amount,cost_amount,returned,created_at)
                VALUES(?,?,?,?,?,?,?,0,0,?,?)
                """, id(), tenant.id(), order, line, lot, bd(quantity), order, bd(returned), postedAt);
    }

    private static String path(String item) {
        return "/api/forecasting/items/" + item;
    }

    private static OffsetDateTime dayStart(LocalDate date) {
        return date.atStartOfDay(Store.BUSINESS_ZONE).toOffsetDateTime();
    }
}
