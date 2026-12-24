package lk.dexlanka.erp.bakery;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/**
 * V125 request bodies. Component names are the JSON field names and, serialized in declaration order, the idempotency
 * payload hash: never rename or reorder them. Quantities are in the item's base unit.
 */
public final class BakeryCommands {
    private BakeryCommands() {}

    private static final String DATE = "\\d{4}-\\d{2}-\\d{2}";

    public record RecipeLine(
            @NotBlank @Size(max = 64) String itemId,

            @NotNull @DecimalMin("0.000001") @Digits(integer = 12, fraction = 6)
            BigDecimal quantity) {}

    /** Create or replace a product's recipe; {@code version} is the version being replaced (null for a new one). */
    public record Recipe(
            @NotBlank @Size(max = 64) String itemId,

            @NotNull @DecimalMin("0.000001") @Digits(integer = 12, fraction = 6)
            BigDecimal batchQuantity,

            @DecimalMin("0.000001") @Digits(integer = 12, fraction = 6)
            BigDecimal roundTo,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal labourPerBatch,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal overheadPerBatch,

            @Min(0) @Max(365) Integer shelfLifeDays,
            @Size(max = 60) String section,
            @NotNull Boolean planned,
            @Size(max = 1000) String notes,
            @NotEmpty @Size(max = 60) List<@Valid @NotNull RecipeLine> lines,
            @Min(1) Integer version) {}

    /** A supplier's new price of an ingredient, per base unit, from a date (default today). */
    public record IngredientPrice(
            @NotBlank @Size(max = 64) String itemId,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal unitCost,

            @Pattern(regexp = DATE) String effectiveFrom,
            @Size(max = 200) String note) {}

    public record CalendarDay(
            @NotBlank @Pattern(regexp = DATE) String date,

            @NotBlank @Pattern(regexp = "POYA|HOLIDAY|EVENT|CLOSED")
            String kind,

            @NotBlank @Size(max = 80) String label,

            @NotNull @DecimalMin("0") @DecimalMax("5") @Digits(integer = 1, fraction = 6)
            BigDecimal multiplier) {}

    public record Settings(
            @NotNull @Min(2) @Max(12) Integer historyWeeks,

            @NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 6)
            BigDecimal bufferPct,

            @NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 6)
            BigDecimal trendCapPct,

            @NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 6)
            BigDecimal soldOutUpliftPct,

            @NotNull @DecimalMin("0") @DecimalMax("95") @Digits(integer = 3, fraction = 6)
            BigDecimal marginThresholdPct,

            @NotBlank @Pattern(regexp = "LATEST|AVERAGE|STANDARD")
            String costMethod,

            @Size(max = 64) String warehouseId) {}

    /** A category's own margin threshold; null removes it (the workspace threshold applies again). */
    public record CategoryThreshold(
            @NotBlank @Size(max = 64) String categoryId,

            @DecimalMin("0") @DecimalMax("95") @Digits(integer = 3, fraction = 6)
            BigDecimal thresholdPct) {}

    public record HistoryLine(
            @NotBlank @Size(max = 64) String itemId,
            @NotBlank @Pattern(regexp = DATE) String date,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal quantity) {}

    /** Daily sales from the till used before this one (replaces the imported quantity of the same product and day). */
    public record HistoryImport(@NotEmpty @Size(max = 2000) List<@Valid @NotNull HistoryLine> lines) {}

    public record PlanLine(
            @NotBlank @Size(max = 64) String itemId,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal quantity) {}

    /**
     * Confirm a day's plan with the planner's quantities (or replace the confirmed plan of that day: {@code version} is
     * the confirmed version being replaced). {@code warehouseId} defaults to the bake warehouse.
     */
    public record ConfirmPlan(
            @NotBlank @Pattern(regexp = DATE) String date,
            @Size(max = 64) String warehouseId,
            @Size(max = 1000) String notes,
            @NotEmpty @Size(max = 200) List<@Valid @NotNull PlanLine> lines,
            @Min(1) Integer version) {}

    /** What came out of the oven, per product (a product left out was not baked). */
    public record RecordBake(@NotEmpty @Size(max = 200) List<@Valid @NotNull PlanLine> lines) {}

    /** Manufacturing orders for the plan's products, on this work center. */
    public record ProductionOrders(@NotBlank @Size(max = 64) String machineId) {}
}
