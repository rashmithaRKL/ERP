package lk.dexlanka.erp.sales;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * EP-1c request bodies of the credit control commands.
 *
 * <p>Component names are the JSON field names and, serialized in declaration order, the idempotency payload hash: never
 * rename or reorder them.
 */
public final class CreditCommands {
    private CreditCommands() {}

    /** The tenant credit policy (ADMIN): WARN (default), BLOCK_CONFIRM or BLOCK_DISPATCH. */
    public record Policy(
            @NotBlank @Pattern(regexp = "WARN|BLOCK_CONFIRM|BLOCK_DISPATCH")
            String policy) {}

    /** A credit override of one sales order's next step (FINANCE and ADMIN), with the reason for the audit. */
    public record OverrideReason(
            @NotBlank @Size(min = 5, max = 400) String reason) {}
}
