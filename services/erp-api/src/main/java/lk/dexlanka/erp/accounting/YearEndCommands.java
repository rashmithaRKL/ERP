package lk.dexlanka.erp.accounting;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request bodies of the year-end commands ({@code /api/accounting/year-end/**}, V79; FINANCE and ADMIN, reopening ADMIN
 * only).
 *
 * <p>Component names are the JSON field names and, serialized in declaration order, the idempotency payload hash: never
 * rename or reorder them.
 */
public final class YearEndCommands {
    /** Cash-flow categories of balance-sheet accounts; {@code AUTO} returns an account to its automatic default. */
    public static final String CATEGORIES = "AUTO|CASH|OPERATING|NON_CASH|INVESTING|FINANCING";

    private YearEndCommands() {}

    /** The fiscal-year start month (1 = January … 12 = December); fixed while a year is closed or being closed. */
    public record Settings(@NotNull @Min(1) @Max(12) Integer startMonth) {}

    /** Prepares the closing journal of a fiscal year, with an optional note kept on it. */
    public record Prepare(@Size(max = 400) String note) {}

    /** The reason of a cancelled closing journal or a reopened fiscal year (kept on the record and in the audit trail). */
    public record Reason(@NotBlank @Size(min = 5, max = 400) String reason) {}

    /** The cash-flow category of a balance-sheet account. */
    public record CashFlow(
            @NotBlank @Pattern(regexp = CATEGORIES) String category) {}
}
