package lk.dexlanka.erp.backdating;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request bodies of the MB-27h backdating commands ({@code /api/backdating/**}). Component names are the JSON field
 * names and, serialized in declaration order, the idempotency payload hash: never rename or reorder them.
 */
public final class BackdatingCommands {
    public static final String DATE = "\\d{4}-\\d{2}-\\d{2}";

    private BackdatingCommands() {}

    /** ADMIN: the workspace's window. {@code windowDays} 0 = only today needs no approval. */
    public record Settings(
            @NotNull Boolean enabled,

            @NotNull @Min(0) @Max(BackdatingControl.MAX_WINDOW_DAYS)
            Integer windowDays) {}

    /** A request to post one backdated document; {@code subjectId} null = any subject of that type and date. */
    public record Request(
            @NotBlank @Pattern(regexp = BackdatingDocument.PATTERN)
            String documentType,

            @Size(max = 80) String subjectId,
            @NotBlank @Pattern(regexp = DATE) String postingDate,
            @NotBlank @Size(min = 5, max = 400) String reason) {}

    /** A rejection with the approver's reason. */
    public record Reject(@NotBlank @Size(min = 5, max = 400) String reason) {}
}
