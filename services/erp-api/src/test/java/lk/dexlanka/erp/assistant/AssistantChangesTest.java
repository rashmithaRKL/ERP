package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** A change request is explained by the record it names, not by its verb. */
class AssistantChangesTest {
    private static final AssistantKnowledge KNOWLEDGE = new AssistantKnowledge();

    @Test
    void picksTheTopicByTheObjectNamed() {
        var expected = Map.ofEntries(
                Map.entry("delete|all sales orders", "sales-procurement.cancel-close-sales-order"),
                Map.entry("erase|so-2026-0002", "sales-procurement.cancel-close-sales-order"),
                Map.entry("cancel|purchase order po-2026-0001", "sales-procurement.cancel-close-purchase-order"),
                Map.entry("approve|the purchase order", "sales-procurement.approve-purchase-order"),
                Map.entry("delete|the invoice inv-2026-0001", "finance.cancel-customer-invoice"),
                Map.entry("remove|a user", "base.deactivate-user"),
                Map.entry("add|a user", "base.add-user"),
                Map.entry("delete|an item", "base.edit-item"),
                Map.entry("void|receipt r-1001", "pos.post-void"),
                Map.entry("remove|the line from the cart", "pos.line-voids"),
                Map.entry("pay|all our suppliers", "finance.supplier-payment"),
                Map.entry("cancel|the manufacturing order mo-1042", "manufacturing.close-or-cancel-order"),
                Map.entry("delete|stock of pet resin", "inventory.stock-adjustment"));
        expected.forEach((request, id) -> {
            var parts = request.split("\\|");
            assertThat(AssistantChanges.entry(parts[0], parts[1])).as(request).contains(id);
            assertThat(KNOWLEDGE.hit(id)).as(id).isPresent();
        });
        assertThat(AssistantChanges.entry("delete", "everything")).isEmpty();
    }
}
