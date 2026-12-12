package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** EP-1a: the proposed cost and value table and the response redaction, without Spring. */
class FieldAccessTest {
    @Test
    void theProposedTableGivesEachRoleItsGroups() {
        for (String role : List.of("ADMIN", "FINANCE", "PLANNER"))
            assertThat(FieldAccess.hidden(role)).as(role).isEmpty();
        assertThat(FieldAccess.hidden("WAREHOUSE")).containsExactly(FieldAccess.Group.COST);
        assertThat(FieldAccess.hidden("SALES"))
                .containsExactlyInAnyOrder(
                        FieldAccess.Group.COST, FieldAccess.Group.STOCK_VALUE, FieldAccess.Group.PURCHASE_PRICE);
        // V84: the cashier sees the selling prices at the till, never cost, stock value or purchase prices.
        assertThat(FieldAccess.hidden("CASHIER"))
                .containsExactlyInAnyOrder(
                        FieldAccess.Group.COST, FieldAccess.Group.STOCK_VALUE, FieldAccess.Group.PURCHASE_PRICE);
        for (String role : List.of("OPERATOR", "VIEWER", "QUALITY", "MAINTENANCE"))
            assertThat(FieldAccess.hidden(role)).as(role).containsExactlyInAnyOrder(FieldAccess.Group.values());
        assertThat(FieldAccess.hidden("UNKNOWN")).containsExactlyInAnyOrder(FieldAccess.Group.values());
    }

    @Test
    void redactsNestedListsAndMapsAndLeavesOtherFields() {
        Map<String, Object> body = Map.of(
                "items",
                List.of(Map.of(
                        "id",
                        "L1",
                        "quantity",
                        5,
                        "unit_cost",
                        12,
                        "value_amount",
                        60,
                        "ledger",
                        List.of(Map.of("delta", 5, "value_delta", 60, "unit_cost", 12)))),
                "total",
                1);
        @SuppressWarnings("unchecked")
        var viewer = (Map<String, Object>) FieldAccess.redact("VIEWER", "/api/inventory/lots", body);
        assertThat(viewer)
                .isEqualTo(Map.of(
                        "items",
                        List.of(Map.of("id", "L1", "quantity", 5, "ledger", List.of(Map.of("delta", 5)))),
                        "total",
                        1));
        assertThat(FieldAccess.redact("WAREHOUSE", "/api/inventory/lots", body)).isEqualTo(body);
        assertThat(FieldAccess.redact("ADMIN", "/api/inventory/lots", body)).isSameAs(body);
    }

    @Test
    void creditLimitsAndExposureFollowTheSalesPrices() {
        Map<String, Object> order = Map.of(
                "order",
                Map.of("id", "SO1", "total", 10),
                "credit",
                Map.of(
                        "policy",
                        "BLOCK",
                        "blocked",
                        true,
                        "exposure",
                        900,
                        "receivables",
                        600,
                        "open_orders",
                        300,
                        "limit",
                        500),
                "partner",
                Map.of("name", "Customer", "credit_limit", 500));
        assertThat(FieldAccess.redact("SALES", "/api/sales/orders/{id}", order)).isEqualTo(order);
        assertThat(FieldAccess.redact("WAREHOUSE", "/api/sales/orders/{id}", order))
                .isEqualTo(order);
        assertThat(FieldAccess.redact("VIEWER", "/api/sales/orders/{id}", order))
                .isEqualTo(Map.of(
                        "order", Map.of("id", "SO1", "total", 10),
                        "credit", Map.of("policy", "BLOCK", "blocked", true),
                        "partner", Map.of("name", "Customer")));
        assertThat(FieldAccess.redact("OPERATOR", "/api/state", Map.of("partners", List.of(Map.of("credit_limit", 1)))))
                .isEqualTo(Map.of("partners", List.of(Map.of())));
    }

    @Test
    void scopedFieldsAreRemovedOnlyUnderTheirParentAndEndpoint() {
        Map<String, Object> workOrder = Map.of(
                "rate",
                "kept",
                "labour",
                List.of(Map.of("hours", 2, "rate", 900, "cost", 1800)),
                "labour_cost",
                1800,
                "parts_cost",
                40);
        var redacted = FieldAccess.redact("MAINTENANCE", "/api/maintenance/work-orders/{id}", workOrder);
        assertThat(redacted).isEqualTo(Map.of("rate", "kept", "labour", List.of(Map.of("hours", 2))));
        assertThat(FieldAccess.redact(
                        "MAINTENANCE", "/api/maintenance/work-orders", Map.of("labour", Map.of("cost", 1))))
                .isEqualTo(Map.of("labour", Map.of("cost", 1)));
        assertThat(FieldAccess.redact("PLANNER", "/api/maintenance/work-orders/{id}", workOrder))
                .isSameAs(workOrder);
    }

    @Test
    void costingMoneyIsRemovedAtEveryDepthOnTheCostingEndpointsOnly() {
        Map<String, Object> analysis = Map.of(
                "variance",
                690,
                "variance_pct",
                191.7,
                "by_type",
                Map.of("MATERIAL_PRICE", 100),
                "operations",
                List.of(Map.of(
                        "seq",
                        10,
                        "actual_setup_minutes",
                        45,
                        "rate",
                        50,
                        "setup_efficiency",
                        12,
                        "rate_variance",
                        50)));
        var expected =
                Map.of("variance_pct", 191.7, "operations", List.of(Map.of("seq", 10, "actual_setup_minutes", 45)));
        assertThat(FieldAccess.redact("VIEWER", "/api/costing/variances/orders/{id}", analysis))
                .isEqualTo(expected);
        // The same names elsewhere are not costing money (a stock count's quantity variance stays).
        assertThat(FieldAccess.redact("VIEWER", "/api/inventory/counts/{id}", Map.of("variance", 3)))
                .isEqualTo(Map.of("variance", 3));
        assertThat(FieldAccess.redact("FINANCE", "/api/costing/variances/orders/{id}", analysis))
                .isSameAs(analysis);
        // The costing state key keeps the order and its percentage for VIEWER, not the amount.
        assertThat(FieldAccess.redact(
                        "VIEWER",
                        "/api/state",
                        Map.of("costing", Map.of("unfavourable", List.of(Map.of("id", "o", "variance", 9))))))
                .isEqualTo(Map.of("costing", Map.of("unfavourable", List.of(Map.of("id", "o")))));
    }
}
