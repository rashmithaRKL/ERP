package lk.dexlanka.erp.waste;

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
 * V128 request bodies. Component names are the JSON field names and, serialized in declaration order, the idempotency
 * payload hash: never rename or reorder them. Quantities are in the item's base unit.
 */
public final class WasteCommands {
    private WasteCommands() {}

    static final String DATE = "\\d{4}-\\d{2}-\\d{2}";
    static final String TIME = "([01]\\d|2[0-3]):[0-5]\\d";
    static final String REASONS = "EXPIRED|DAMAGED|QUALITY|STAFF_MEAL|DONATED|RETURNED";

    /**
     * One lot of the leftovers: WASTE (out of stock with a reason), MARKDOWN (sold one more day at the product's day-old
     * markdown; the rest of the lot) or KEEP (still good, one more day at full price; the rest of the lot).
     */
    public record LeftoverLine(
            @NotBlank @Size(max = 64) String lotId,

            @NotBlank @Pattern(regexp = "WASTE|MARKDOWN|KEEP")
            String action,

            @Pattern(regexp = REASONS) String reason,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 6)
            BigDecimal quantity) {}

    /** The leftovers of a business day (default today, up to a week back) at the shop (default the waste settings'). */
    public record Leftovers(
            @Pattern(regexp = DATE) String date,
            @Size(max = 64) String warehouseId,
            @Size(max = 500) String notes,
            @NotEmpty @Size(max = 500) List<@Valid @NotNull LeftoverLine> lines) {}

    /** One day's line of a paper waste book: no stock moves; valued at its unit cost (default the item's lot cost). */
    public record HistoryLine(
            @NotBlank @Pattern(regexp = DATE) String date,
            @NotBlank @Size(max = 64) String itemId,
            @NotBlank @Pattern(regexp = REASONS) String reason,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 6)
            BigDecimal quantity,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal unitCost) {}

    /** The waste of the weeks before the shop used the system (the report and the bake plan read it). */
    public record History(
            @Size(max = 64) String warehouseId,
            @Size(max = 500) String notes,
            @NotEmpty @Size(max = 3000) List<@Valid @NotNull HistoryLine> lines) {}

    /**
     * A markdown rule. EVENING: from {@code startsAt} (until {@code endsAt}, else the end of the day). DAY_OLD: the
     * leftovers carried over sell {@code extraDays} more at the percentage (all day, or within the window). One product
     * or one category; {@code version} is the version being changed (null for a new rule).
     */
    public record Rule(
            @NotBlank @Size(max = 60) String name,
            @NotBlank @Pattern(regexp = "EVENING|DAY_OLD") String kind,
            @Size(max = 64) String itemId,
            @Size(max = 64) String categoryId,

            @NotNull @DecimalMin(value = "0", inclusive = false) @DecimalMax("90") @Digits(integer = 2, fraction = 2)
            BigDecimal percent,

            @Pattern(regexp = TIME) String startsAt,
            @Pattern(regexp = TIME) String endsAt,
            @Min(1) @Max(3) Integer extraDays,
            @NotNull Boolean active,
            @Min(1) Integer version) {}

    public record CategoryDays(
            @NotBlank @Size(max = 64) String categoryId,
            @NotNull @Min(0) @Max(365) Integer days) {}

    public record Settings(
            @Size(max = 64) String warehouseId,
            @NotNull @Min(0) @Max(365) Integer expiryDays,

            @NotNull @DecimalMin(value = "0", inclusive = false) @DecimalMax("100") @Digits(integer = 3, fraction = 2)
            BigDecimal heavyWastePct,

            @NotBlank @Pattern(regexp = TIME) String suggestAt,

            @NotNull @DecimalMin("0") @DecimalMax("500") @Digits(integer = 3, fraction = 2)
            BigDecimal suggestMarginPct,

            @NotNull @Size(max = 200) List<@Valid @NotNull CategoryDays> categories) {}
}
