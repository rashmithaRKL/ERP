package lk.dexlanka.erp.wholesale;

import jakarta.validation.Valid;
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
 * V132 wholesale request bodies. Component names are the JSON field names and, serialized in declaration order, the
 * idempotency payload hash: never rename or reorder them. Quantities are in the item's base unit.
 */
public final class WholesaleCommands {
    private WholesaleCommands() {}

    static final String DATE = "\\d{4}-\\d{2}-\\d{2}";

    /** One price of a price list: from {@code minQuantity} on (a quantity break), {@code unitPrice} per base unit. */
    public record PriceLine(
            @NotBlank @Size(max = 64) String itemId,

            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 6)
            BigDecimal minQuantity,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal unitPrice) {}

    /** A price list (create, or full replacement of its lines). */
    public record PriceList(
            @NotBlank @Pattern(regexp = "^[A-Z0-9][A-Z0-9-]{0,19}$")
            String code,

            @NotBlank @Size(max = 120) String name,
            Boolean active,
            @NotNull @Size(max = 500) List<@Valid @NotNull PriceLine> lines) {}

    /**
     * A customer sold to wholesale: its price list and the branch that supplies it. The credit limit and payment terms
     * are the customer's own (finance sets them on the customer).
     */
    public record Customer(
            @NotBlank @Size(max = 64) String customerId,
            @Size(max = 64) String priceListId,
            @NotBlank @Size(max = 64) String branchId,
            @Size(max = 400) String deliveryAddress,
            @Size(max = 400) String deliveryNotes,
            Boolean active) {}

    public record Line(
            @NotBlank @Size(max = 64) String itemId,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 6)
            BigDecimal quantity) {}

    /** A standing order: the quantities on each day of the week it delivers (1 = Monday … 7 = Sunday). */
    public record StandingOrder(
            @NotBlank @Size(max = 64) String customerId,
            @NotEmpty @Size(max = 7) List<@NotNull @Min(1) @Max(7) Integer> weekdays,
            @NotBlank @Pattern(regexp = DATE) String startDate,
            @Pattern(regexp = DATE) String endDate,
            @Size(max = 400) String notes,
            Boolean active,
            @NotEmpty @Size(max = 100) List<@Valid @NotNull Line> lines) {}

    /** A wholesale order for one delivery day, priced from the customer's price list. */
    public record Order(
            @NotBlank @Size(max = 64) String customerId,
            @NotBlank @Pattern(regexp = DATE) String deliveryDate,
            @Size(max = 80) String customerReference,
            @Size(max = 400) String notes,
            @NotEmpty @Size(max = 100) List<@Valid @NotNull Line> lines) {}

    /** A manager's reason to let an order over the credit limit go ahead. */
    public record Override(
            @NotBlank @Size(min = 5, max = 400) String reason) {}

    /** Invoices a delivered order on {@code invoiceDate} (default today). */
    public record Invoice(@Pattern(regexp = DATE) String invoiceDate) {}

    /** Makes the standing orders' orders for {@code date} (default tomorrow). */
    public record Run(@Pattern(regexp = DATE) String date) {}

    public record Cancel(@NotBlank @Size(min = 5, max = 400) String reason) {}
}
