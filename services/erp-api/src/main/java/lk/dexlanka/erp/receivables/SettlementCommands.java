package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.receivables.ReceivablesCommands.ACCOUNT;
import static lk.dexlanka.erp.receivables.ReceivablesCommands.DATE;
import static lk.dexlanka.erp.receivables.ReceivablesCommands.METHODS;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/**
 * Request bodies of the V46 receivables settlement commands ({@code /api/receivables/refunds/**} and {@code
 * /api/receivables/write-offs/**}). Component names are the JSON field names and, serialized in declaration order, the
 * idempotency payload hash: never rename or reorder them. Money is entered to the cent.
 */
public final class SettlementCommands {
    /** The highest open amount the bulk small-balance write-off accepts as its limit. */
    public static final String SMALL_BALANCE_CEILING = "10000";
    /** Most invoices one bulk small-balance write-off settles. */
    public static final int MAX_SMALL_BALANCES = 200;

    private SettlementCommands() {}

    /**
     * Pays back (part of) a receipt's unapplied advance on {@code refundDate}. {@code settlementAccount}: an active,
     * postable ASSET account other than receivables (default: the receipt's own settlement account).
     */
    public record Refund(
            @NotBlank @Size(max = 80) String receiptId,
            @NotBlank @Pattern(regexp = DATE) String refundDate,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal amount,

            @NotBlank @Pattern(regexp = METHODS) String method,
            @Pattern(regexp = ACCOUNT) String settlementAccount,
            @Size(max = 80) String reference,
            @Size(max = 400) String notes) {}

    /** A write-off of (part of) the open amount of a posted invoice on {@code writeOffDate} (create, or edit a draft). */
    public record WriteOff(
            @NotBlank @Size(max = 80) String invoiceId,
            @NotBlank @Pattern(regexp = DATE) String writeOffDate,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal amount,

            @NotBlank @Size(min = 5, max = 400) String reason) {}

    /**
     * Writes off every open invoice whose open amount (less write-offs already waiting) is at most {@code maxAmount}:
     * one write-off per invoice, each submitted under the CUSTOMER_WRITE_OFF policy. {@code customerId} narrows it to
     * one customer; {@code invoiceIds} (from the preview) to the listed invoices, each of which must still qualify.
     */
    public record SmallBalances(
            @NotNull
            @DecimalMin(value = "0", inclusive = false)
            @DecimalMax(SMALL_BALANCE_CEILING)
            @Digits(integer = 12, fraction = 2)
            BigDecimal maxAmount,

            @NotBlank @Pattern(regexp = DATE) String writeOffDate,
            @NotBlank @Size(min = 5, max = 400) String reason,
            @Size(max = 80) String customerId,
            @Size(max = MAX_SMALL_BALANCES) List<@NotBlank @Size(max = 80) String> invoiceIds) {}
}
