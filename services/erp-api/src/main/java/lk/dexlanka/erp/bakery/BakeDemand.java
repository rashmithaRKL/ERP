package lk.dexlanka.erp.bakery;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * V132: demand for a day's bake at a warehouse that the bake plan does not see by itself, such as the daily orders of
 * the branches a central bakery supplies and its wholesale orders. Counted with the cake orders: on top of the forecast,
 * never trimmed by it. Read only, inside the plan's transaction.
 */
public interface BakeDemand {
    /** Ordered quantity of one item (base units) from one source ({@code label} as the plan shows it). */
    record Demand(String itemId, String label, BigDecimal quantity) {}

    /** A supplied shop's warehouses, whose cake orders are baked here ({@code label} as the plan shows them). */
    record CakePickups(String label, List<String> warehouseIds) {}

    List<Demand> demand(String tenant, String warehouseId, LocalDate date);

    /** The shops whose cake orders the plan of {@code warehouseId} bakes besides its own. */
    default List<CakePickups> suppliedCakePickups(String tenant, String warehouseId) {
        return List.of();
    }

    /** True when the cake orders collected at {@code warehouseId} are on a supplier's plan, not its own. */
    default boolean cakesBakedElsewhere(String tenant, String warehouseId) {
        return false;
    }
}
