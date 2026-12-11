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
}
