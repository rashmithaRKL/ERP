package lk.dexlanka.erp.costing;

import java.math.BigDecimal;
import java.util.List;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * V81 {@code costing} state key (order 6100; ADMIN, FINANCE, PLANNER and VIEWER): this month's completed orders with an
 * unfavourable variance above {@code app.costing.attention-threshold-pct} (default 5) % of standard, the five largest,
 * and the finished/semi-finished items with an approved BOM but no standard cost in effect today.
 */
@Component
class CostingStateSections implements StateContributor {
    private final CostingQuery query;
    private final BigDecimal threshold;

    CostingStateSections(CostingQuery query, @Value("${app.costing.attention-threshold-pct:5}") BigDecimal threshold) {
        this.query = query;
        this.threshold = threshold;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("costing", 6100, r -> query.attention(r.actor(), threshold))
                .visibleToRoles("ADMIN", "FINANCE", "PLANNER", "VIEWER"));
    }
}
