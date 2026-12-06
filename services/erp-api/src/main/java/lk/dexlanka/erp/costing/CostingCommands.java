package lk.dexlanka.erp.costing;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * Request bodies of the V51 costing commands ({@code /api/costing/**}).
 *
 * <p>Component names are the JSON field names and, serialized in declaration order, the idempotency payload hash: never
 * rename or reorder them; add optional components at the end.
 */
public final class CostingCommands {
    private CostingCommands() {}

    /**
     * {@code POST /api/costing/standards} (a new draft) and {@code POST /api/costing/standards/{id}} (edit and recompute
     * a draft; {@code itemId} and {@code kind} must match the draft). MANUFACTURED: {@code bomId} (an approved revision
     * of the item; default its latest), {@code routingId} (an approved routing of the item; default its current one,
     * none when it has no routing), {@code lotSize} (good units per standard lot; default the BOM output quantity) and
     * {@code scrapPct} (expected output scrap on top of the BOM yield, 0 ≤ x &lt; 100). PURCHASED: {@code priceSource}
     * MANUAL with {@code unitCost} (per base unit), or LAST_PURCHASE / AVERAGE (proposed by the server).
     */
    public record Standard(
            @NotBlank @Size(max = 64) String itemId,

            @NotBlank @Pattern(regexp = "MANUFACTURED|PURCHASED")
            String kind,

            @NotBlank @Size(max = 10) String effectiveFrom,
            @Size(max = 64) String bomId,
            @Size(max = 64) String routingId,

            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 6)
            BigDecimal lotSize,

            @DecimalMin("0") @DecimalMax(value = "99.999999") @Digits(integer = 3, fraction = 6)
            BigDecimal scrapPct,

            @Pattern(regexp = "MANUAL|LAST_PURCHASE|AVERAGE")
            String priceSource,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal unitCost,

            @Size(max = 2000) String notes) {}

    /**
     * {@code POST /api/costing/work-centers/{machineId}}: the standard labour/machine rate per hour ({@code null} = the
     * work center's hourly cost) and its overhead: NONE, HOUR (rupees per work-center hour) or PERCENT (% of the
     * standard labour/machine cost).
     */
    public record Rates(
            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal standardRate,

            @NotBlank @Pattern(regexp = "NONE|HOUR|PERCENT") String overheadBasis,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal overheadRate) {}

    /** {@code POST /api/costing/standards/{id}/cancel}: discard a draft. */
    public record Reason(@Size(max = 400) String reason) {}
}
