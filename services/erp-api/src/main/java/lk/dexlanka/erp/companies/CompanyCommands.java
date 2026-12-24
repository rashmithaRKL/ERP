package lk.dexlanka.erp.companies;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** MB-28a request bodies of the company and membership commands ({@code /api/admin/companies/**}). */
public final class CompanyCommands {
    private CompanyCommands() {}

    static final String ROLES = "ADMIN|PLANNER|WAREHOUSE|OPERATOR|QUALITY|SALES|VIEWER|MAINTENANCE|FINANCE|HR|CASHIER";

    /** A new company (legal entity) of the workspace. {@code code} is upper-case letters, digits, '-' or '_'. */
    public record Create(
            @NotBlank
            @Pattern(regexp = "[A-Z0-9][A-Z0-9_-]{0,19}", message = "Use 1 to 20 capital letters, digits, - or _")
            String code,

            @NotBlank @Size(max = 160) String name,
            @Size(max = 200) String legalName) {}

    /** Rename a company, change its legal name or deactivate/reactivate it (the primary company stays active). */
    public record Update(
            @NotBlank @Size(max = 160) String name,
            @Size(max = 200) String legalName,
            @NotNull Boolean active) {}

    /** Give a user a membership in the company with a role, or change the role of an existing membership. */
    public record Member(
            @NotBlank @Size(max = 64) String userId,
            @NotBlank @Pattern(regexp = ROLES) String role) {}
}
