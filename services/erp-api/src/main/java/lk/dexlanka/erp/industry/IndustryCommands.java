package lk.dexlanka.erp.industry;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/**
 * V83 request bodies. Component names are the JSON field names and, serialized in declaration order, the idempotency
 * payload hash: never rename or reorder them.
 */
public final class IndustryCommands {
    private IndustryCommands() {}

    /** A work-center mapping value: an existing work center's id, or {@value} to create the template's own. */
    public static final String NEW = "NEW";

    /**
     * {@code POST /api/admin/industry-packages/{code}/versions/{version}/apply}. {@code sections}: the sections to
     * apply (null or empty = every section except the opt-in TAXES). {@code workCenters}: template work-center type → existing work center id
     * or {@code NEW} (a type left out gets the preview's suggestion). {@code exclude}: entry keys (as the preview lists
     * them, e.g. {@code ITEMS:PKG-PL-RM-HDPE}) to leave out; a conflicting entry must be excluded before applying.
     */
    public record Apply(
            @Size(max = 17) List<@NotBlank @Pattern(regexp = Section.NAMES) String> sections,
            @Size(max = 50) Map<@NotBlank @Size(max = 40) String, @NotBlank @Size(max = 64) String> workCenters,
            @Size(max = 500) List<@NotBlank @Size(max = 200) String> exclude) {}
}
