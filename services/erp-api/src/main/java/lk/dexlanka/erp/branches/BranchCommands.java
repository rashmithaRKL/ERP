package lk.dexlanka.erp.branches;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * V132 request bodies. Component names are the JSON field names and, serialized in declaration order, the idempotency
 * payload hash: never rename or reorder them. Quantities are in the item's base unit.
 */
public final class BranchCommands {
    private BranchCommands() {}

    static final String DATE = "\\d{4}-\\d{2}-\\d{2}";
    static final String CODE = "^[A-Z0-9][A-Z0-9-]{0,15}$";
    static final String KINDS = "SHOP|CENTRAL|SITE";

    /** Opening hours of one day ("07:00" to "21:00"); a day without an entry is closed. */
    public record Hours(
            @NotBlank @Pattern(regexp = "([01]\\d|2[0-3]):[0-5]\\d")
            String open,

            @NotBlank @Pattern(regexp = "([01]\\d|2[0-3]):[0-5]\\d")
            String close) {}

    /**
     * A new branch: a shop or outlet at a new site of the session company, with its own stock warehouse ("Shop counter")
     * and, when {@code receiptPrefix} is given, the prefix its registers start with. {@code suppliedBy} names the
     * central bakery that supplies it.
     */
    public record Branch(
            @NotBlank @Pattern(regexp = CODE) String code,
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Pattern(regexp = KINDS) String kind,
            @Size(max = 400) String address,
            @Size(max = 40) String phone,
            Map<@Pattern(regexp = "mon|tue|wed|thu|fri|sat|sun") String, @Valid Hours> openingHours,
            @Pattern(regexp = "^[A-Z0-9]{1,6}$") String receiptPrefix,
            @Size(max = 64) String suppliedBy) {}

    /** Edits a branch (its site and warehouses stay); {@code stockWarehouseId} must be a warehouse at its site. */
    public record BranchUpdate(
            @NotBlank @Pattern(regexp = CODE) String code,
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Pattern(regexp = KINDS) String kind,
            @Size(max = 400) String address,
            @Size(max = 40) String phone,
            Map<@Pattern(regexp = "mon|tue|wed|thu|fri|sat|sun") String, @Valid Hours> openingHours,
            @Pattern(regexp = "^[A-Z0-9]{1,6}$") String receiptPrefix,
            @Size(max = 64) String suppliedBy,
            @Size(max = 64) String stockWarehouseId,
            @NotNull Boolean active) {}

    /** A department or cost centre (optional dimensions journals can carry); {@code branchId} null = every branch. */
    public record Dimension(
            @NotBlank @Pattern(regexp = CODE) String code,
            @NotBlank @Size(max = 120) String name,
            @Size(max = 64) String branchId,
            @Size(max = 64) String departmentId,
            Boolean active) {}

    /** A branch price override: the price of one item at every till of the branch, from a date. */
    public record Price(
            @NotBlank @Size(max = 64) String itemId,
            @Size(max = 20) String unit,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal price,

            @NotBlank @Pattern(regexp = DATE) String effectiveFrom,
            @Pattern(regexp = DATE) String effectiveTo) {}

    public record Line(
            @NotBlank @Size(max = 64) String itemId,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 6)
            BigDecimal quantity) {}

    /**
     * A branch's order to its central bakery for {@code deliveryDate} (create, or full replacement of a draft or
     * submitted order's lines).
     */
    public record Order(
            @NotBlank @Size(max = 64) String branchId,
            @NotBlank @Pattern(regexp = DATE) String deliveryDate,
            @Size(max = 400) String notes,
            @NotNull @Size(max = 200) List<@Valid @NotNull Line> lines) {}

    /** A transfer between two branches (by hand, or from a branch order when {@code branchOrderId} is given). */
    public record Transfer(
            @Size(max = 64) String fromBranchId,
            @Size(max = 64) String toBranchId,
            @Size(max = 64) String branchOrderId,
            @Size(max = 400) String notes,
            @Size(max = 200) List<@Valid @NotNull Line> lines) {}

    /** What arrived of one line: the good quantity, and the short and damaged quantities with their reason. */
    public record Receipt(
            @NotBlank @Size(max = 64) String lineId,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal received,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal shortQuantity,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal damaged,

            @Size(min = 3, max = 200) String reason) {}

    /** Receives a dispatched transfer; a line not listed arrived in full. */
    public record Receive(
            @Size(max = 400) String notes,
            @NotNull @Size(max = 200) List<@Valid @NotNull Receipt> lines) {}

    /** Why a draft is cancelled. */
    public record Cancel(@NotBlank @Size(min = 5, max = 400) String reason) {}
}
