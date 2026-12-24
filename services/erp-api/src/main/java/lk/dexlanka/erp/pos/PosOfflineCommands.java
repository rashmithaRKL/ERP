package lk.dexlanka.erp.pos;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/**
 * Request bodies of the V123 offline till ({@code /api/pos/offline/**}). Component names are the JSON field names and,
 * in declaration order, the idempotency payload hash: never rename or reorder them.
 */
public final class PosOfflineCommands {
    /** A browser's own id for this device (random, kept in its offline storage). */
    static final String DEVICE = "^[A-Za-z0-9_-]{8,64}$";

    private PosOfflineCommands() {}

    /** Reserves a block of offline receipt numbers of the register for this device (retiring its earlier block). */
    public record Block(
            @NotBlank @Size(max = 80) String registerId,
            @NotBlank @Pattern(regexp = DEVICE) String deviceId) {}

    /** What the device reports when it is online: the last offline number it used and the sales waiting to sync. */
    public record Status(
            @NotBlank @Size(max = 80) String registerId,
            @NotBlank @Pattern(regexp = DEVICE) String deviceId,
            @NotBlank @Size(max = 80) String blockId,
            @Min(1) Long lastUsedNo,
            @NotNull @Min(0) @Max(100000) Integer queued) {}

    /**
     * One sale taken offline, as the till rang it up: the cart and tenders of an online completion (cash and card only,
     * no approvals), the price list each line was sold at ({@code packPrices}, the till's offline pack), the offline
     * receipt number from the device's block, the device's time and the pack version.
     */
    public record Sale(
            @NotBlank @Size(max = 80) String registerId,
            @NotBlank @Size(max = 80) String sessionId,
            @NotBlank @Size(max = 80) String blockId,
            @NotBlank @Pattern(regexp = DEVICE) String deviceId,
            @NotNull @Min(1) Long offlineNo,

            @NotBlank @Pattern(regexp = "^[A-Z0-9]{1,8}-O-[0-9]{6,9}$")
            String number,

            @NotBlank
            @Pattern(regexp = "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?(Z|[+-]\\d{2}:\\d{2})$")
            String soldAt,

            @NotBlank @Size(max = 80) String packVersion,
            @NotNull @Valid PosCommands.Cart cart,
            @NotNull @Size(max = 200) List<@DecimalMin("0") @Digits(integer = 12, fraction = 2) BigDecimal> packPrices,
            @NotNull @Size(min = 1, max = 10) List<PosCommands.@NotNull @Valid Tender> tenders,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal expectedTotal) {}

    /** Posts a held offline sale (a manager): into its own shift, or against the over of its counted shift. */
    public record Post(@Size(max = 500) String note) {}

    /** Closes the review of an offline sale (a manager); a held sale closed without posting needs the note. */
    public record Resolve(@Size(max = 500) String note) {}
}
