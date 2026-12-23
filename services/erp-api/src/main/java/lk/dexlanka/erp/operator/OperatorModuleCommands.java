package lk.dexlanka.erp.operator;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * V113 (MB-0h) request bodies of the operator's per-workspace module routes. Component names are the JSON field names
 * and, serialized in declaration order, the idempotency payload hash: never rename or reorder them.
 */
public final class OperatorModuleCommands {
    private OperatorModuleCommands() {}

    /** The workspace's own set of optional modules (the base is always included). */
    public record SetModules(
            @NotNull @Size(max = 40) List<@NotBlank @Pattern(regexp = OperatorCommands.MODULE_CODE) String> modules,
            @NotNull @Min(0) @Max(Integer.MAX_VALUE) Integer expectedRevision,
            @NotBlank @Size(min = 5, max = 400) String reason) {}

    /** Copy an active plan's modules as the workspace's own set; the workspace's plan, seats and trial stay. */
    public record ApplyTemplate(
            @NotBlank @Pattern(regexp = OperatorCommands.PLAN_CODE)
            String planCode,

            @NotNull @Min(0) @Max(Integer.MAX_VALUE) Integer expectedRevision,
            @NotBlank @Size(min = 5, max = 400) String reason) {}

    /** Drop the workspace's own set: it follows its plan's modules again. */
    public record UsePlan(
            @NotNull @Min(0) @Max(Integer.MAX_VALUE) Integer expectedRevision,
            @NotBlank @Size(min = 5, max = 400) String reason) {}
}
