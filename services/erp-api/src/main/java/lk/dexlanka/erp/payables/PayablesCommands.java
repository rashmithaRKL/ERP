package lk.dexlanka.erp.payables;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/**
 * Request bodies of the payables commands (V27). Component names are the JSON field names and, serialized in
 * declaration order, the idempotency payload hash: never rename or reorder them; add optional components at the end.
 */
public final class PayablesCommands {
    private PayablesCommands() {}

    static final String DATE = "\\d{4}-\\d{2}-\\d{2}";
    static final String METHODS = "BANK_TRANSFER|CHEQUE|CASH|CARD|OTHER";

    /** One line of an invoice without a purchase order: an amount net of tax charged to an expense account. */
    public record ExpenseLine(
            @NotBlank @Size(max = 200) String description,
            @NotBlank @Size(max = 40) String account,

            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 6)
            BigDecimal amount,

            @Size(max = 64) String taxCodeId) {}

    /**
     * A supplier invoice without a purchase order (services, utilities). {@code dueDate} defaults to the invoice date
     * plus the supplier's payment days.
     */
    public record ExpenseInvoice(
            @NotBlank @Size(max = 64) String supplierId,
            @NotBlank @Size(max = 80) String supplierReference,
            @NotBlank @Pattern(regexp = DATE) String invoiceDate,
            @Pattern(regexp = DATE) String dueDate,
            @Size(max = 2000) String notes,
            @NotEmpty @Size(max = 50) List<@Valid ExpenseLine> lines) {}

    /**
     * A price allowance against a posted invoice: {@code amount} net of tax; the tax follows the invoice's tax code
     * unless {@code taxCodeId} names another purchase code.
     */
    public record DebitNote(
            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 6)
            BigDecimal amount,

            @NotBlank @Size(max = 400) String reason,
            @Size(max = 80) String supplierReference,
            @Pattern(regexp = DATE) String noteDate,
            @Size(max = 64) String taxCodeId) {}

    /** An amount of a payment, advance or debit note allocated to one open invoice. */
    public record Allocation(
            @NotBlank @Size(max = 64) String invoiceId,

            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 6)
            BigDecimal amount) {}

    /**
     * A supplier payment (created as a DRAFT). {@code settlementAccount} defaults to BANK; {@code allocations} may be
     * empty (the whole payment is then an advance) and never exceed {@code amount}.
     */
    public record Payment(
            @NotBlank @Size(max = 64) String supplierId,
            @NotBlank @Pattern(regexp = DATE) String paymentDate,

            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 6)
            BigDecimal amount,

            @NotBlank @Pattern(regexp = METHODS) String method,
            @Size(max = 40) String settlementAccount,
            @Size(max = 80) String reference,
            @Size(max = 400) String notes,
            @NotNull @Size(max = 100) List<@Valid Allocation> allocations) {}

    /** A reason (return to draft, cancel, reverse). */
    public record Reason(@NotBlank @Size(max = 400) String reason) {}

    /** Applies an open supplier credit (a payment's advance or a debit note's rest) to open invoices. */
    public record Apply(@NotEmpty @Size(max = 100) List<@Valid Allocation> allocations) {}

    /** One reviewed supplier of a payment run: the invoices and amounts to pay. */
    public record RunPayment(
            @NotBlank @Size(max = 64) String supplierId,
            @Size(max = 80) String reference,
            @NotEmpty @Size(max = 200) List<@Valid Allocation> allocations) {}

    /**
     * A payment run: the proposal's filters (due by, supplier, amount range) and the reviewed payments, created as one
     * DRAFT payment per supplier.
     */
    public record Run(
            @NotBlank @Pattern(regexp = DATE) String dueBy,
            @NotBlank @Pattern(regexp = DATE) String paymentDate,
            @NotBlank @Pattern(regexp = METHODS) String method,
            @Size(max = 40) String settlementAccount,
            @Size(max = 64) String supplierId,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal minAmount,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal maxAmount,

            @Size(max = 400) String notes,
            @NotEmpty @Size(max = 200) List<@Valid RunPayment> payments) {}
}
