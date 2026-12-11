package lk.dexlanka.erp.accounting;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Request bodies of the period-close checklist commands ({@code /api/accounting/close/**}, V28).
 *
 * <p>Component names are the JSON field names and, serialized in declaration order, the idempotency payload hash: never
 * rename or reorder them.
 */
public final class PeriodCloseCommands {
    private PeriodCloseCommands() {}

    /**
     * A sign-off task of the tenant's close list (create, or full replacement on update; ADMIN). {@code required}: closing
     * from the checklist needs it ticked. {@code active} false retires it (tasks are never deleted); {@code position}
     * orders the list (default 100).
     */
    public record Task(
            @NotBlank @Size(min = 3, max = 120) String label,
            @Size(max = 400) String description,
            @NotNull Boolean required,
            Boolean active,
            @Min(0) @Max(999) Integer position) {}

    /** Ticks ({@code done} true) or unticks a task for one period, with an optional note (FINANCE and ADMIN). */
    public record SignOff(
            @NotNull Boolean done, @Size(max = 400) String note) {}

    /** Closes the period from its checklist, with an optional note kept on the closing record. */
    public record Close(@Size(max = 400) String note) {}

    /**
     * EP-1c: asks for a close override of the period's failing blocking checks (FINANCE and ADMIN); a different FINANCE
     * or ADMIN user approves it.
     */
    public record OverrideRequest(
            @NotBlank @Size(min = 10, max = 400) String reason) {}
}
