package lk.dexlanka.erp.serials;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * V122 request bodies for unit barcodes (a unit's own code is its V112 serial number). Component names are the JSON
 * field names and, serialized in declaration order, the idempotency payload hash: never rename or reorder them.
 */
public final class UnitCodeCommands {
    private UnitCodeCommands() {}

    /** At most this many codes are added or generated in one command (one V112 registration holds up to 500). */
    public static final int MAX_CODES = 500;

    /** At most this many unit labels are marked printed in one command. */
    public static final int MAX_LABELS = 2000;

    /**
     * Codes scanned one after another, each given to one unit of the product's stock that has no code yet (at the
     * location when one is given, else anywhere).
     */
    public record Add(
            @Size(max = 80) String warehouseId,
            @NotEmpty @Size(max = MAX_CODES) List<@NotBlank @Size(max = SerialCommands.SERIAL_MAX) String> codes) {}

    /** New in-store codes for {@code count} units of the stock without a code, or for all of them when it is null. */
    public record Generate(
            @Size(max = 80) String warehouseId,
            @Min(1) @Max(MAX_CODES) Integer count) {}

    /** Unit labels that were just printed (sent to the printer). */
    public record Printed(@NotEmpty @Size(max = MAX_LABELS) List<@NotBlank @Size(max = 80) String> unitIds) {}
}
