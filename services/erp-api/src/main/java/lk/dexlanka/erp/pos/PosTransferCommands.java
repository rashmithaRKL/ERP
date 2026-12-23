package lk.dexlanka.erp.pos;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * Request bodies of the V118 bank-transfer verification commands. Component names are the JSON field names and,
 * serialized in declaration order, the idempotency payload hash: never rename or reorder them.
 */
public final class PosTransferCommands {
    private PosTransferCommands() {}

    /**
     * Verification of one BANK payment method: the bank account that receives its transfers, the reference format shown
     * at checkout ({@code {REGISTER}}, {@code {DATE}}, {@code {SEQ}}; empty = none), the match tolerance (amount and
     * days either side of the business date), the days before a pending transfer may be expired, and the loss account
     * for rejected and expired transfers and verified differences.
     */
    public record Settings(
            @NotNull Boolean enabled,
            @Size(max = 80) String bankAccountId,

            @Size(max = 40) @Pattern(regexp = "^([A-Z0-9/-]|\\{REGISTER\\}|\\{DATE\\}|\\{SEQ\\})*$")
            String referenceFormat,

            @Size(max = 200) String referenceHint,

            @DecimalMin("0") @DecimalMax("1000") @Digits(integer = 4, fraction = 2)
            BigDecimal amountTolerance,

            @Min(0) @Max(31) Integer matchWindowDays,
            @Min(1) @Max(90) Integer expiryDays,
            @Pattern(regexp = PosCommands.ACCOUNT) String lossAccount) {}

    /** Verifies a pending transfer with one imported bank credit; {@code note} explains a reference that differs. */
    public record Verify(
            @NotBlank @Size(max = 80) String statementLineId,
            @Size(max = 400) String note) {}

    public record Reject(@NotBlank @Size(min = 3, max = 400) String reason) {}

    /** Expires the overdue pending transfers; {@code note} replaces the default reason. */
    public record Expire(@Size(max = 400) String note) {}
}
