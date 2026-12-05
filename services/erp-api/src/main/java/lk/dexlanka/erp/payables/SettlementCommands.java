package lk.dexlanka.erp.payables;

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
 * Request bodies of the V48 payables settlement commands (supplier refunds received and write-offs). Component names
 * are the JSON field names and, serialized in declaration order, the idempotency payload hash: never rename or reorder
 * them; add optional components at the end.
 */
public final class SettlementCommands {
    private SettlementCommands() {}

    /**
     * A refund received from a supplier against exactly one credit we hold: a posted payment's open advance
     * ({@code paymentId}) or a debit note's open rest that left the supplier owing us ({@code debitNoteId}).
     * {@code settlementAccount} defaults to BANK.
     */
    public record Refund(
            @Size(max = 64) String paymentId,
            @Size(max = 64) String debitNoteId,

            @NotBlank @Pattern(regexp = PayablesCommands.DATE)
            String refundDate,

            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 6)
            BigDecimal amount,

            @NotBlank @Pattern(regexp = PayablesCommands.METHODS)
            String method,

            @Size(max = 40) String settlementAccount,
            @Size(max = 80) String reference,
            @Size(max = 400) String notes) {}

    /**
     * A write-off, submitted when created: {@code kind} INVOICE writes off an open invoice remainder ({@code
     * invoiceId}), ADVANCE a posted payment's unused advance ({@code paymentId}). {@code writeOffDate} (the posting
     * date) defaults to today.
     */
    public record WriteOff(
            @NotBlank @Pattern(regexp = "INVOICE|ADVANCE") String kind,
            @Size(max = 64) String invoiceId,
            @Size(max = 64) String paymentId,

            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 6)
            BigDecimal amount,

            @Pattern(regexp = PayablesCommands.DATE) String writeOffDate,
            @NotBlank @Size(max = 400) String reason) {}

    /** Edits a write-off that was returned to draft. */
    public record WriteOffEdit(
            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 6)
            BigDecimal amount,

            @Pattern(regexp = PayablesCommands.DATE) String writeOffDate,
            @NotBlank @Size(max = 400) String reason) {}

    /**
     * Writes off the whole open remainder of each reviewed invoice, every one at most {@code maxAmount} and already
     * partly settled; one write-off per invoice, each submitted under the policy.
     */
    public record BulkWriteOff(
            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 6)
            BigDecimal maxAmount,

            @Size(max = 64) String supplierId,
            @Pattern(regexp = PayablesCommands.DATE) String writeOffDate,
            @NotBlank @Size(max = 400) String reason,
            @NotEmpty @Size(max = 200) List<@NotBlank @Size(max = 64) String> invoiceIds) {}
}
