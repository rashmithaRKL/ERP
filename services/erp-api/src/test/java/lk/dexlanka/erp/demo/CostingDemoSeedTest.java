package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.InWorkspace;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.AccountingDemoSeed;
import lk.dexlanka.erp.costing.CostingDemoSeed;
import lk.dexlanka.erp.costing.CostingQuery;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs the base, item master, planning, accountant persona, V10 routing and V81 costing demo seeds inside one
 * transaction that is rolled back: approved standards for the materials and four manufactured items, one draft, and
 * a register of completed orders with favourable and unfavourable variances that all reconcile; idempotent.
 */
@InWorkspace(DemoPersonas.TENANT)
class CostingDemoSeedTest extends IntegrationTestBase {
    @Autowired
    DemoSeed base;

    @Autowired
    ItemMasterDemoSeed itemMaster;

    @Autowired
    PlanningDemoSeed planning;

    @Autowired
    RoutingDemoSeed routing;

    @Autowired
    AccountingDemoSeed accounting;

    @Autowired
    CostingDemoSeed costing;

    @Autowired
    CostingQuery query;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    @SuppressWarnings("unchecked")
    void seedsStandardsADraftAndATimedOrderWithMixedVariancesOnce() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            base.seedDemo();
            itemMaster.seed();
            planning.seed();
            accounting.persona();
            routing.seed();
            costing.seedStandards();
            costing.seedTimedOrder();

            assertThat(count(
                            "SELECT COUNT(*) FROM standard_cost_versions WHERE tenant_id='demo' AND status='APPROVED'"))
                    .isEqualTo(9);
            assertThat(
                            count(
                                    "SELECT COUNT(*) FROM standard_cost_versions WHERE tenant_id='demo' AND status='APPROVED' AND approved_by='demo-finance'"))
                    .isEqualTo(9);
            assertThat(str(
                            row("SELECT item_id FROM standard_cost_versions WHERE tenant_id='demo' AND status='DRAFT'"),
                            "item_id"))
                    .isEqualTo("container");
            assertThat(dec(row("SELECT unit_cost FROM standard_cost_versions WHERE tenant_id='demo' AND item_id='pet'")
                            .get("unit_cost")))
                    .isEqualByComparingTo("515");
            // FG-101 rolls up over the preform's own approved standard.
            assertThat(
                            count(
                                    "SELECT COUNT(*) FROM standard_cost_lines l JOIN standard_cost_versions v ON v.tenant_id=l.tenant_id AND v.id=l.version_id JOIN items i ON i.tenant_id=v.tenant_id AND i.id=v.item_id WHERE l.tenant_id='demo' AND i.sku='FG-101' AND l.price_source='STANDARD'"))
                    .isGreaterThanOrEqualTo(1);

            var register = (List<Map<String, Object>>) query.orders(
                            DemoPersonas.PLANNER,
                            new CostingQuery.Filter(null, null, null, null, null, "completed", false, null),
                            200,
                            null)
                    .get("items");
            var standard = register.stream()
                    .filter(r -> Boolean.TRUE.equals(r.get("has_standard")))
                    .toList();
            assertThat(standard).hasSizeGreaterThanOrEqualTo(14);
            assertThat(standard).anyMatch(r -> Boolean.TRUE.equals(r.get("favourable")));
            assertThat(standard).anyMatch(r -> Boolean.FALSE.equals(r.get("favourable")));
            for (var r : standard) {
                var byType = (Map<String, BigDecimal>) r.get("by_type");
                assertThat(byType.get("UNEXPLAINED")).isEqualByComparingTo("0");
            }
            assertThat(standard)
                    .anyMatch(r -> ((Map<String, BigDecimal>) r.get("by_type"))
                                    .get("MATERIAL_PRICE")
                                    .signum()
                            > 0);
            assertThat(standard)
                    .anyMatch(r -> ((Map<String, BigDecimal>) r.get("by_type"))
                                    .get("YIELD")
                                    .signum()
                            < 0);
            // The timed preform order: setup over standard, moulding faster than standard.
            var timed = standard.stream()
                    .filter(r -> Boolean.TRUE.equals(r.get("timed")))
                    .findFirst()
                    .orElseThrow();
            var byType = (Map<String, BigDecimal>) timed.get("by_type");
            assertThat(byType.get("SETUP_EFFICIENCY").signum()).isPositive();
            assertThat(byType.get("RUN_EFFICIENCY").signum()).isNotZero();

            // Idempotent.
            costing.seedStandards();
            costing.seedTimedOrder();
            assertThat(count("SELECT COUNT(*) FROM standard_cost_versions WHERE tenant_id='demo'"))
                    .isEqualTo(10);
            assertThat(
                            count(
                                    "SELECT COUNT(*) FROM manufacturing_orders o JOIN items i ON i.tenant_id=o.tenant_id AND i.id=o.product_id WHERE o.tenant_id='demo' AND i.sku='SF-001' AND EXISTS (SELECT 1 FROM mo_operations m JOIN mo_operation_time_logs l ON l.tenant_id=m.tenant_id AND l.operation_id=m.id WHERE m.tenant_id=o.tenant_id AND m.order_id=o.id AND l.activity='SETUP')"))
                    .isEqualTo(1);
            status.setRollbackOnly();
        });
    }
}
