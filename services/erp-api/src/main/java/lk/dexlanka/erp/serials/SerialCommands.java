package lk.dexlanka.erp.serials;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * V112 (MB-6b) request bodies for serial numbers and warranties. Component names are the JSON field names and,
 * serialized in declaration order, the idempotency payload hash: never rename or reorder them.
 */
public final class SerialCommands {
    private SerialCommands() {}

    /** One serial as typed or scanned; normalised (trimmed, upper-case) and checked by {@link SerialFormat}. */
    public static final int SERIAL_MAX = 60;

    /** Serial tracking and warranty terms of an item. */
    public record Settings(
            @NotNull Boolean serialTracked,
            @NotNull @Pattern(regexp = "ANY|IMEI") String serialFormat,
            @Min(1) @Max(120) Integer warrantyMonths,
            @Pattern(regexp = "MANUFACTURER|SELLER") String warrantyType) {}

    /** Serials captured on a lot (receipt, opening stock or output); the count must equal the lot's on-hand quantity. */
    public record Registration(
            @NotBlank @Size(max = 80) String lotId,
            @NotEmpty @Size(max = 500) List<@NotBlank @Size(max = SERIAL_MAX) String> serials) {}

    /** The units of one draft transfer line. */
    public record TransferLine(
            @NotBlank @Size(max = 80) String lineId,
            @NotNull @Size(max = 500) List<@NotBlank @Size(max = SERIAL_MAX) String> serials) {}

    /** Replaces the serial assignment of a draft transfer. */
    public record TransferSerials(@NotEmpty @Size(max = 100) List<@Valid TransferLine> lines) {}

    /** Inspection of a returned unit, a defect or a scrap decision. */
    public record Status(
            @NotNull @Pattern(regexp = "IN_STOCK|DEFECTIVE|SCRAPPED")
            String status,

            @NotBlank @Size(min = 3, max = 400) String note) {}

    /** The customer of a warranty: a customer partner, or a name and phone for a walk-in. */
    public record WarrantyCustomer(
            @Size(max = 80) String customerId,
            @Size(min = 1, max = 120) String customerName,
            @Size(min = 3, max = 30) String customerPhone) {}
}
