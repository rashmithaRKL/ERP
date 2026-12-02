package lk.dexlanka.erp.analytics;

import static lk.dexlanka.erp.platform.Store.BUSINESS_ZONE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;

class OperationsAnalyticsTest extends IntegrationTestBase {
    private static final String PATH = "/api/analytics/operations";

    @Test
    void countsTenantRecordsInColomboDaysAndReconcilesTheTotals() throws Exception {
        LocalDate first = LocalDate.of(2026, 1, 2);
        LocalDate last = first.plusDays(2);
        OffsetDateTime opens = first.atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        OffsetDateTime closes = last.plusDays(1).atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        var tenant = createTenant();
        var planner = createUser(tenant.id(), "PLANNER");
        var records = fixture(tenant, opens);
        salesOrder(records.tenant(), records.customer(), closes.minusSeconds(1), "CANCELLED");
        salesOrder(records.tenant(), records.customer(), opens.minusSeconds(1), "CONFIRMED");
        salesOrder(records.tenant(), records.customer(), closes, "CONFIRMED");

        activity(records, opens);
        activity(records, closes.minusSeconds(1));
        activity(records, closes);
        delivery(records, opens.plusHours(1)); // a second posting with the same delivery reference
        inspection(records, "PASSED", opens);
        inspection(records, "FAILED", closes.minusSeconds(1));
        inspection(records, "FAILED", opens.minusSeconds(1));
        inspection(records, "PASSED", closes);
        inspection(records, "PENDING", null);
        inspection(records, "PASSED", null); // a historical outcome without a recorded decision time

        var foreign = fixture(createTenant(), opens);
        activity(foreign, opens);
        inspection(foreign, "FAILED", opens);

        var response =
                json(query(planner, PATH + "?from=" + first + "&to=" + last).andExpect(status().isOk()));
        assertThat(response)
                .containsEntry("from", first.toString())
                .containsEntry("to", last.toString())
                .containsEntry("timezone", "Asia/Colombo")
                .containsEntry("totals", counts(2, 2, 3, 1, 1))
                .containsEntry(
                        "daily",
                        List.of(
                                point(first, counts(1, 1, 2, 1, 0)),
                                point(first.plusDays(1), counts(0, 0, 0, 0, 0)),
                                point(last, counts(1, 1, 1, 0, 1))));
    }

    @Test
    void returnsZeroDaysByDefaultAndRejectsInvalidWindows() throws Exception {
        var admin = createUser(createTenant().id(), "ADMIN");
        var today = Store.today();
        var response = json(query(admin, PATH + "?to=" + today)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.daily.length()").value(14)));
        assertThat(response)
                .containsEntry("from", today.minusDays(13).toString())
                .containsEntry("totals", counts(0, 0, 0, 0, 0));

        query(admin, PATH + "?from=" + today.minusDays(365) + "&to=" + today)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.daily.length()").value(366));
        for (String invalid : List.of(
                "?from=2026-02-30",
                "?from=" + today + "&to=" + today.minusDays(1),
                "?from=" + today.minusDays(366) + "&to=" + today,
                "?to=" + today.plusDays(1))) {
            query(admin, PATH + invalid).andExpect(status().isBadRequest());
        }
    }

    @Test
    void requiresAnAuthenticatedPlannerOrAdministrator() throws Exception {
        var tenant = createTenant();
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        query(createUser(tenant.id(), "FINANCE"), PATH).andExpect(status().isForbidden());
        query(createUser(tenant.id(), "PLANNER"), PATH).andExpect(status().isOk());
    }

    private static Map<String, Object> point(LocalDate day, Map<String, Integer> counts) {
        return Map.of("date", day.toString(), "counts", counts);
    }

    private static Map<String, Integer> counts(int orders, int production, int deliveries, int passed, int failed) {
        return Map.of(
                "salesOrders",
                orders,
                "productionPostings",
                production,
                "deliveryLines",
                deliveries,
                "inspectionsPassed",
                passed,
                "inspectionsFailed",
                failed);
    }

    private record Records(String tenant, String customer, String sale, String saleLine, String lot, String order) {}

    private Records fixture(TestTenant tenant, OffsetDateTime at) {
        String t = tenant.id();
        String customer = id(), product = id(), lot = id(), machine = id(), bom = id(), order = id(), line = id();
        var planner = createUser(t, "PLANNER");
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Test customer','CUSTOMER')", customer, t);
        update("""
                INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost)
                VALUES(?,?,'FG','Test item','FINISHED_GOOD','pcs',0)
                """, product, t);
        update("""
                INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost)
                VALUES(?,?,'LOT',?,?,'RELEASED','OPENING','TEST',0)
                """, lot, t, product, tenant.finishedWarehouse());
        update("""
                INSERT INTO machines(id,tenant_id,factory_id,code,name,kind,status,hourly_rate)
                VALUES(?,?,?,'M1','Machine','INJECTION','IDLE',0)
                """, machine, t, tenant.plant());
        update("""
                INSERT INTO boms(id,tenant_id,product_id,revision,status,output_qty,yield_factor)
                VALUES(?,?,?,'R1','DRAFT',1,1)
                """, bom, t, product);
        update("""
                INSERT INTO manufacturing_orders(id,tenant_id,number,product_id,bom_id,bom_revision,machine_id,
                                                factory_id,quantity,priority,due_date,created_by)
                VALUES(?,?,'MO',?,?,'R1',?,?,1,'NORMAL',CURRENT_DATE,?)
                """, order, t, product, bom, machine, tenant.plant(), planner.id());
        String sale = salesOrder(t, customer, at, "DRAFT");
        update("""
                INSERT INTO sales_order_lines(id,tenant_id,sales_order_id,line_no,product_id,quantity,unit_price,
                                             unit,factor,base_quantity,base_unit_price)
                VALUES(?,?,?,1,?,100,1,'pcs',1,100,1)
                """, line, t, sale, product);
        return new Records(t, customer, sale, line, lot, order);
    }

    private String salesOrder(String tenant, String customer, OffsetDateTime at, String state) {
        String sale = id();
        update("""
                INSERT INTO sales_orders(id,tenant_id,number,customer_id,due_date,status,created_at)
                VALUES(?,?,?,?,CURRENT_DATE,?,?)
                """, sale, tenant, sale, customer, state, at);
        return sale;
    }

    private void activity(Records records, OffsetDateTime at) {
        update("""
                INSERT INTO production_actuals(id,tenant_id,order_id,lot_id,good_qty,scrap_qty,labour_cost,
                                               machine_cost,notes,created_at)
                VALUES(?,?,?,?,80,5,0,0,'',?)
                """, id(), records.tenant(), records.order(), records.lot(), at);
        delivery(records, at);
    }

    private void delivery(Records records, OffsetDateTime at) {
        update("""
                INSERT INTO deliveries(id,tenant_id,sales_order_id,sales_order_line_id,lot_id,quantity,reference,
                                       revenue_amount,cost_amount,created_at)
                VALUES(?,?,?,?,?,8,'DN-SHARED',8,0,?)
                """, id(), records.tenant(), records.sale(), records.saleLine(), records.lot(), at);
    }

    private void inspection(Records records, String state, OffsetDateTime decided) {
        update("""
                INSERT INTO inspections(id,tenant_id,lot_id,type,status,created_at,inspected_at)
                VALUES(?,?,?,'FINAL',?,'2026-01-01T18:00:00Z',?::timestamptz)
                """, id(), records.tenant(), records.lot(), state, decided);
    }
}
