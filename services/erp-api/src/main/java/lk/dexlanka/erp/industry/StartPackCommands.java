package lk.dexlanka.erp.industry;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * V133 (D15) request bodies of the Shop type screen. Component names are the JSON field names and, serialized in
 * declaration order, the idempotency payload hash: never rename or reorder them.
 */
public final class StartPackCommands {
    private StartPackCommands() {}

    /**
     * {@code POST /api/admin/start-pack/features}: the shop pages switched on (the others are hidden from the
     * navigation) and the Business overview cards, in display order.
     */
    public record Features(
            @NotNull @Size(max = 20) List<@NotBlank @Pattern(regexp = "[A-Z][A-Z_]{1,39}") String> features,

            @NotNull @Size(min = 1, max = 20)
            List<@NotBlank @Pattern(regexp = "[A-Z][A-Z_]{1,39}") String> overviewCards) {}
}
