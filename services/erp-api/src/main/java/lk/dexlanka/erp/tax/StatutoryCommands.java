package lk.dexlanka.erp.tax;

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
 * Request bodies of the statutory tax commands (V41): withholding codes, partner WHT profiles, levy codes on
 * components and the read-only WHT preview. Component names are the JSON field names and, serialized in declaration
 * order, the idempotency payload hash: never rename or reorder them. Dates are {@code yyyy-MM-dd}.
 */
public final class StatutoryCommands {
    static final String DATE = "\\d{4}-\\d{2}-\\d{2}";

    private StatutoryCommands() {}

    /**
     * A withholding code: one component (WHT) with its first rate, computed on the allocated invoice amounts without
     * their tax ({@code NET}) or with it ({@code GROSS}); the account defaults to {@code WHT_PAYABLE}.
     */
    public record WithholdingCode(
            @NotBlank @Pattern(regexp = "[A-Z0-9][A-Z0-9_-]{0,19}")
            String code,

            @NotBlank @Size(max = 120) String name,

            @NotNull @DecimalMin(value = "0", inclusive = false) @DecimalMax("100") @Digits(integer = 3, fraction = 4)
            BigDecimal rate,

            @NotBlank @Pattern(regexp = DATE) String effectiveFrom,
            @NotBlank @Pattern(regexp = "NET|GROSS") String base,
            @Pattern(regexp = "[A-Z0-9_]{1,40}") String accountCode) {}

    /**
     * A supplier's WHT profile: whether its payments are subject to WHT, the WHT code, and an exemption certificate
     * (reference and valid-to together; valid-from optional).
     */
    public record PartnerWithholding(
            @NotNull Boolean subject,
            @Size(max = 64) String taxCodeId,
            @Size(max = 80) String exemptionReference,
            @Pattern(regexp = DATE) String exemptionFrom,
            @Pattern(regexp = DATE) String exemptionTo) {}

    /** Marks a component as a statutory levy reported under {@code levyCode} (null or blank clears it). */
    public record Levy(
            @Pattern(regexp = "[A-Z0-9][A-Z0-9_-]{0,19}") String levyCode) {}

    /** A read-only WHT preview for the payment dialog: what posting the payment would withhold. */
    public record WithholdingPreview(
            @NotBlank @Size(max = 64) String supplierId,
            @NotBlank @Pattern(regexp = DATE) String paymentDate,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal amount,

            @NotNull @Size(max = 100) List<@Valid Allocation> allocations) {}

    public record Allocation(
            @NotBlank @Size(max = 64) String invoiceId,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal amount) {}
}
