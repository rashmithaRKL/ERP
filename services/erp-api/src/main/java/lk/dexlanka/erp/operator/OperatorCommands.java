package lk.dexlanka.erp.operator;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Request bodies of the platform operator console ({@code /api/operator/**}, V42; platform operators only).
 *
 * <p>Bean Validation annotations are the input contract (HTTP 400). Component names are the JSON field names and,
 * serialized in declaration order, the idempotency payload hash: never rename or reorder them.
 */
public final class OperatorCommands {
    public static final String CURRENCY = "[A-Z]{3}";
    /** A country tax regime code, stored for V41 (for example {@code LK}); the regime logic is not part of V42. */
    public static final String TAX_REGIME = "[A-Z]{2}[A-Z0-9_-]{0,18}";

    public static final String PLAN_CODE = "[A-Z][A-Z0-9_]{1,39}";
    public static final String MODULE_CODE = "[A-Z][A-Z0-9_]{1,39}";
    public static final String DATE = "\\d{4}-\\d{2}-\\d{2}";

    private OperatorCommands() {}

    /**
     * A new customer workspace: the organization, its currency and tax regime, the plan and the first administrator,
     * who receives a single-use activation link (V97). {@code trialEndsOn} overrides the plan's trial length (optional);
     * {@code location} names the first plant's site (optional).
     */
    public record Provision(
            @NotBlank @Size(max = 160) String name,
            @NotBlank @Pattern(regexp = CURRENCY) String currency,
            @NotBlank @Pattern(regexp = TAX_REGIME) String taxRegime,
            @NotBlank @Pattern(regexp = PLAN_CODE) String planCode,
            @NotBlank @Size(max = 160) String adminName,
            @NotBlank @Email @Size(max = 254) String adminEmail,
            @Pattern(regexp = DATE) String trialEndsOn,
            @Size(max = 160) String location,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Pattern(regexp = "[a-z0-9-]{1,80}")
            String industryPackage,

            // V113: the client's own optional modules; null follows the plan. Last, and absent from the
            // idempotency hash when null, so earlier replays keep their payload hash.
            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 40)
            List<@NotBlank @Pattern(regexp = MODULE_CODE) String> modules) {}

    /**
     * Suspend or reactivate a workspace, or (V97) issue a new first-administrator activation link; the reason is kept in
     * the audit logs.
     */
    public record StatusChange(
            @NotBlank @Size(min = 5, max = 400) String reason) {}

    /**
     * Move a workspace to another plan from {@code effectiveFrom} (today or later). {@code trialEndsOn} overrides the
     * plan's trial length (optional, on or after {@code effectiveFrom}).
     */
    public record ChangePlan(
            @NotBlank @Pattern(regexp = PLAN_CODE) String planCode,
            @NotBlank @Pattern(regexp = DATE) String effectiveFrom,
            @Pattern(regexp = DATE) String trialEndsOn,
            @NotBlank @Size(min = 5, max = 400) String reason) {}

    /**
     * A plan: its optional modules (the core is always included), the active-user limit (null = unlimited) and the
     * trial length in days of new subscriptions (null = no trial). Inactive plans keep their workspaces but cannot be
     * chosen for new ones.
     */
    public record Plan(
            @NotBlank @Pattern(regexp = PLAN_CODE) String code,
            @NotBlank @Size(max = 120) String name,
            @NotNull @Size(max = 20) List<@NotBlank @Pattern(regexp = MODULE_CODE) String> modules,
            @Min(1) @Max(100000) Integer seatLimit,
            @Min(1) @Max(365) Integer trialDays,
            @NotNull Boolean active) {}
}
