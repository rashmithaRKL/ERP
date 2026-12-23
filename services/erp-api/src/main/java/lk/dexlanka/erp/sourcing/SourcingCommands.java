package lk.dexlanka.erp.sourcing;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * V111 (MB-6d) request bodies: supplier links, warehouse stock levels, substitutes, compatibility and lifecycle.
 * Component names are the JSON field names and, serialized in declaration order, the idempotency payload hash: never
 * rename or reorder them. Quantities of stock levels are base units of the item; supplier quantities and prices are in
 * the link's purchase unit.
 */
public final class SourcingCommands {
    private SourcingCommands() {}

    /** {@code POST /api/items/{id}/suppliers} and {@code .../suppliers/{linkId}}. */
    public record SupplierLink(
            @NotBlank @Size(max = 64) String supplierId,
            @Size(max = 60) String supplierItemCode,
            @Size(max = 20) String purchaseUnit,

            @DecimalMin("0.000001") @Digits(integer = 12, fraction = 6)
            BigDecimal packSize,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal minOrderQty,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal agreedPrice,

            @Pattern(regexp = "[A-Z]{3}") String currency,
            @Min(0) @Max(365) Integer leadTimeDays,
            Boolean preferred,
            @Size(max = 400) String notes) {}

    /** {@code POST /api/items/{id}/stock-levels}: sets the item's levels in one warehouse. */
    public record StockLevel(
            @NotBlank @Size(max = 64) String warehouseId,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal minQty,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal reorderPoint,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal maxQty,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal reorderQty) {}

    /** {@code POST /api/items/{id}/substitutes} and {@code .../substitutes/{entryId}}: one-way substitution. */
    public record Substitute(
            @NotBlank @Size(max = 64) String substituteItemId,
            @Min(1) @Max(99) Integer priority,
            @Size(max = 400) String notes) {}

    /** {@code POST /api/items/{id}/compatibility}: exactly one of another item or a free-text model. */
    public record Compatibility(
            @Size(max = 64) String compatibleItemId,
            @Size(max = 120) String model,
            @Size(max = 400) String notes) {}

    /** {@code POST /api/items/{id}/lifecycle}. */
    public record Lifecycle(
            @NotBlank @Pattern(regexp = "ACTIVE|PHASE_OUT|DISCONTINUED|BLOCKED")
            String status,

            @Size(max = 400) String reason,
            @Size(max = 64) String replacementItemId) {}
}
