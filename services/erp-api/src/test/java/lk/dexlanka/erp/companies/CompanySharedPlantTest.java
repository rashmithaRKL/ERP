package lk.dexlanka.erp.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.RoutingTestBase;
import lk.dexlanka.erp.maintenance.MaintenanceCommands;
import lk.dexlanka.erp.maintenance.WorkOrderService;
import lk.dexlanka.erp.manufacturing.ManufacturingCommands;
import lk.dexlanka.erp.manufacturing.OperationCommands;
import lk.dexlanka.erp.manufacturing.OperationService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * MB-28a: work centers are shared by the companies of a tenant. An operation of the primary company (A) occupies its work
 * center for a second company (B) too: B's Shop floor start and maintenance start are refused without naming A's order,
 * and B's schedule shows A's operations only as booked time.
 */
@SuppressWarnings("unchecked")
class CompanySharedPlantTest extends RoutingTestBase {
    @Autowired
    OperationService operations;

    @Autowired
    WorkOrderService workOrders;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void anotherCompanysRunningOrderOccupiesTheWorkCenterWithoutBeingNamed() throws Exception {
        approvedRouting(bottle, "R1", op(10, "Blow", bm1), op(20, "Pack", pk1));
        String orderA = releasedOrder("1000", bm1, "NORMAL");
        String numberA = str(orderRow(orderA), "number");
        operations.start(operator, operation(orderA, 10), new OperationCommands.Start(null, "RUN", null), id());

        String companyB = str(
                json(command(admin, "/api/admin/companies", Map.of("code", "EXPORT", "name", "Export (Pvt) Ltd"))
                        .andExpect(status().isOk())),
                "id");
        var adminB = admin.inCompany(companyB, "ADMIN");
        var technician = createUser(t, "MAINTENANCE");
        Actor plannerB = member(adminB, companyB, planner, "PLANNER");
        Actor approverB = member(adminB, companyB, otherPlanner, "PLANNER");
        Actor warehouseB = member(adminB, companyB, warehouse, "WAREHOUSE");
        Actor operatorB = member(adminB, companyB, operator, "OPERATOR");
        Actor technicianB = member(adminB, companyB, technician, "MAINTENANCE");

        // B's own released order on the same routing (shared master data), with B's own material.
        TenantContext.run(
                t,
                () -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    s.lock(adminB);
                    openingStock(adminB, resin, tenant.rawWarehouse(), "500", "100");
                }));
        String orderB = str(
                mo.create(
                        plannerB,
                        new ManufacturingCommands.Manufacture(
                                bom,
                                bm1,
                                null,
                                bd("1000"),
                                "NORMAL",
                                LocalDate.now().plusDays(5).toString()),
                        id()),
                "id");
        mo.transition(approverB, orderB, "approve", id());
        mo.transition(plannerB, orderB, "reserve", id());
        mo.transition(warehouseB, orderB, "issue", id());
        assertThat(str(row("SELECT company_id FROM manufacturing_orders WHERE id=?", orderB), "company_id"))
                .isEqualTo(companyB);

        // The Shop floor of B: the work center is busy with an operation of another company.
        assertThatThrownBy(() -> operations.start(
                        operatorB, operation(orderB, 10), new OperationCommands.Start(null, "RUN", null), id()))
                .hasMessageContaining("BM-1 is running an operation of another company")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(numberA));

        // Maintenance requested in B: refused while A's order runs, without A's order number.
        String workOrder = str(
                workOrders.request(
                        operatorB,
                        new MaintenanceCommands.RequestWorkOrder(
                                bm1, "Inspect drive", null, "HIGH", false, null, null, null),
                        id()),
                "id");
        workOrders.approve(approverB, workOrder, new MaintenanceCommands.Approve(null, null, technicianB.id()), id());
        assertThatThrownBy(() -> workOrders.start(technicianB, workOrder, id()))
                .hasMessageContaining("an order of another company is running on BM-1")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(numberA));
        // A breakdown reported in B cannot name A's order.
        command(
                        operatorB,
                        "/api/maintenance/work-orders",
                        new MaintenanceCommands.RequestWorkOrder(bm1, "Noise", null, "HIGH", true, null, null, orderA))
                .andExpect(status().isNotFound());

        // One schedule run plans the plant: B's Gantt shows its own order and A's operations as booked time only.
        String run = str(json(command(plannerB, "/api/schedule/runs", Map.of()).andExpect(status().isOk())), "id");
        var gantt = json(query(plannerB, "/api/schedule/runs/" + run + "/gantt").andExpect(status().isOk()));
        assertThat(gantt.toString()).doesNotContain(numberA).doesNotContain(orderA);
        var machines = (List<Map<String, Object>>) gantt.get("machines");
        var blow = machines.stream()
                .filter(m -> "BM-1".equals(m.get("code")))
                .findFirst()
                .orElseThrow();
        assertThat((List<Map<String, Object>>) blow.get("bars"))
                .isNotEmpty()
                .allMatch(b -> orderB.equals(b.get("order_id")));
        assertThat((List<Map<String, Object>>) blow.get("blocks")).anyMatch(b -> "COMPANY".equals(b.get("kind")));
        query(plannerB, "/api/schedule/orders/" + orderA).andExpect(status().isNotFound());
        assertThat(json(query(plannerB, "/api/schedule/runs/" + run).andExpect(status().isOk()))
                        .get("orders")
                        .toString())
                .contains(orderB)
                .doesNotContain(orderA);
        // The primary company sees its own order in the same run, and B's as booked time.
        var ganttA = json(query(planner, "/api/schedule/runs/" + run + "/gantt").andExpect(status().isOk()));
        assertThat(ganttA.toString()).contains(numberA).doesNotContain(orderB);
    }

    private Actor member(Actor adminB, String companyB, Actor user, String role) throws Exception {
        command(adminB, "/api/admin/companies/" + companyB + "/members", Map.of("userId", user.id(), "role", role))
                .andExpect(status().isOk());
        return user.inCompany(companyB, role);
    }

    private String operation(String order, int seq) {
        return str(row("SELECT id FROM mo_operations WHERE tenant_id=? AND order_id=? AND seq=?", t, order, seq), "id");
    }
}
