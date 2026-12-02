package lk.dexlanka.erp.receivables;

import jakarta.validation.Valid;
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
 * Request bodies of the receivables commands ({@code /api/receivables/**}, V26).
 *
 * <p>Bean Validation annotations are the input contract (HTTP 400). Component names are the JSON field names and,
 * serialized in declaration order, the idempotency payload hash: never rename or reorder them. Money is entered to the
 * cent; prices may carry up to six decimals like sales order prices.
 */
public final class ReceivablesCommands {
    public static final String DATE = "\\d{4}-\\d{2}-\\d{2}";
    public static final String ACCOUNT = "[A-Z0-9][A-Z0-9_.-]{0,39}";
    public static final String METHODS = "BANK_TRANSFER|CHEQUE|CASH|CARD|OTHER";
    /** Most lines on one invoice or credit note, and allocations on one receipt. */
    public static final int MAX_LINES = 200;

    private ReceivablesCommands() {}

    /**
     * One invoice line. A delivery line names {@code deliveryId} (a delivered, not yet invoiced delivery of the
     * invoice's customer): its quantity is the delivered quantity less returns, and {@code unitPrice} / {@code
     * discountPct} default to the sales order line's (per the order line's unit). A charge line (no delivery) needs a
     * {@code description}, a {@code unitPrice} and optionally a {@code quantity} (default 1), {@code unit} (default
     * {@code ea}) and an {@code incomeAccount} (an active INCOME account; default {@code SALES_REVENUE}). {@code
     * taxCodeId} overrides the resolved tax code of either kind.
     */
    public record InvoiceLine(
            @Size(max = 80) String deliveryId,
            @Size(max = 200) String description,

            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 6)
            BigDecimal quantity,

            @Size(max = 20) String unit,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal unitPrice,

            @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 6)
            BigDecimal discountPct,

            @Size(max = 80) String taxCodeId,
            @Pattern(regexp = ACCOUNT) String incomeAccount) {}

    /**
     * A draft invoice (create, or full replacement of a draft; also the body of the read-only preview). {@code dueDate}
     * null = invoice date + the customer's payment days.
     */
    public record Invoice(
            @NotBlank @Size(max = 80) String customerId,
            @NotBlank @Pattern(regexp = DATE) String invoiceDate,
            @Pattern(regexp = DATE) String dueDate,
            @Size(max = 80) String customerReference,
            @Size(max = 1000) String notes,
            @NotNull @Size(min = 1, max = MAX_LINES) List<@Valid @NotNull InvoiceLine> lines) {}

    /** The reason of a draft cancellation. */
    public record Reason(@NotBlank @Size(min = 5, max = 400) String reason) {}

    /** An allowance on one line of the credited invoice: the net (tax-exclusive) amount to credit. */
    public record CreditLine(
            @NotBlank @Size(max = 80) String invoiceLineId,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal netAmount,

            @Size(max = 200) String description) {}

    /**
     * A credit note against a posted invoice. {@code ALLOWANCE}: {@code lines} name invoice lines and net amounts.
     * {@code RETURN}: {@code returnId} names a customer return of one of the invoice's deliveries posted after the
     * invoice; the amounts follow from the returned quantity at the invoiced price ({@code lines} must be empty).
     */
    public record CreditNote(
            @NotBlank @Size(max = 80) String invoiceId,
            @NotBlank @Pattern(regexp = "ALLOWANCE|RETURN") String kind,
            @Size(max = 80) String returnId,
            @NotBlank @Pattern(regexp = DATE) String creditDate,
            @NotBlank @Size(min = 5, max = 400) String reason,
            @Size(max = MAX_LINES) List<@Valid @NotNull CreditLine> lines) {}

    /** Part of a receipt (or of its advance) applied to one open invoice of the same customer. */
    public record Allocation(
            @NotBlank @Size(max = 80) String invoiceId,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal amount) {}

    /**
     * A cash receipt. {@code settlementAccount}: an active, postable ASSET account (default {@code BANK}). {@code
     * allocations} null = allocate oldest due first; an empty list keeps the whole amount as an advance. Whatever is not
     * allocated is held as an advance (CUSTOMER_ADVANCES).
     */
    public record Receipt(
            @NotBlank @Size(max = 80) String customerId,
            @NotBlank @Pattern(regexp = DATE) String receiptDate,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal amount,

            @NotBlank @Pattern(regexp = METHODS) String method,
            @Pattern(regexp = ACCOUNT) String settlementAccount,
            @Size(max = 80) String reference,
            @Size(max = 400) String notes,
            @Size(max = MAX_LINES) List<@Valid @NotNull Allocation> allocations) {}

    /** Applies a receipt's unallocated advance on {@code date}; {@code allocations} null = oldest due first. */
    public record Apply(
            @NotBlank @Pattern(regexp = DATE) String date,
            @Size(max = MAX_LINES) List<@Valid @NotNull Allocation> allocations) {}

    /** Reverses a receipt (a bounced cheque, a payment recalled) on {@code date} with a reason. */
    public record Reverse(
            @NotBlank @Pattern(regexp = DATE) String date,
            @NotBlank @Size(min = 5, max = 400) String reason) {}
}
