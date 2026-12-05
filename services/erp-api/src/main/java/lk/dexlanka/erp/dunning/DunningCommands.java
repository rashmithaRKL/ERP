package lk.dexlanka.erp.dunning;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/**
 * Request bodies of the dunning commands ({@code /api/dunning/**}, V47).
 *
 * <p>Bean Validation annotations are the input contract (HTTP 400). Component names are the JSON field names and,
 * serialized in declaration order, the idempotency payload hash: never rename or reorder them.
 */
public final class DunningCommands {
    public static final String DATE = "\\d{4}-\\d{2}-\\d{2}";
    /** Most levels per tenant. */
    public static final int MAX_LEVELS = 9;
    /** Most customers in one issued run. */
    public static final int MAX_CUSTOMERS = 500;

    private DunningCommands() {}

    /**
     * One level of the ordered list. {@code id} names an existing level to keep (its letter history stays linked);
     * null adds a new one. {@code subject} and {@code body} may use the placeholders of {@link DunningRules#PLACEHOLDERS}.
     */
    public record Level(
            @Size(max = 80) String id,
            @NotBlank @Size(max = 60) String name,
            @NotNull @Min(1) @Max(3650) Integer daysOverdue,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal minAmount,

            @NotBlank @Size(max = 200) String subject,
            @NotBlank @Size(max = 4000) String body,
            boolean placeHold) {}

    /**
     * The whole ordered list of levels (full replacement): level numbers follow the list order and the overdue days
     * must increase with it. Levels left out are deactivated (their letters keep their history).
     */
    public record Levels(
            @NotNull @Size(min = 1, max = MAX_LEVELS) List<@Valid @NotNull Level> levels) {}

    /**
     * Issues a run as of {@code asOf} (today or earlier) to the ticked customers of the preview. Every customer must
     * still be due for a letter then; the server recomputes the proposal inside the command.
     */
    public record Issue(
            @NotBlank @Pattern(regexp = DATE) String asOf,
            @NotNull @Size(min = 1, max = MAX_CUSTOMERS) List<@NotBlank @Size(max = 80) String> customerIds,
            @Size(max = 400) String notes) {}

    /** Keeps a customer out of dunning runs until {@code untilDate} (inclusive). */
    public record Block(
            @NotBlank @Size(max = 80) String customerId,
            @NotBlank @Size(min = 5, max = 400) String reason,
            @NotBlank @Pattern(regexp = DATE) String untilDate) {}

    /** Marks one posted invoice as disputed (kept out of runs until resolved). */
    public record Dispute(
            @NotBlank @Size(max = 80) String invoiceId,
            @NotBlank @Size(min = 5, max = 400) String note) {}

    /** The reason for ending a block early, resolving a dispute or lifting a credit hold. */
    public record Reason(@NotBlank @Size(min = 5, max = 400) String reason) {}
}
