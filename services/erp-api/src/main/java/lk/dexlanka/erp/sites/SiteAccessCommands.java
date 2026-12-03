package lk.dexlanka.erp.sites;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

final class SiteAccessCommands {
    private SiteAccessCommands() {}

    /** Full replacement. Restricted mode with no grants gives no warehouse access. */
    record ScopeUpdate(
            @NotNull Boolean restricted,
            @NotNull List<@NotBlank @Size(max = 160) String> siteIds,
            @NotNull List<@NotBlank @Size(max = 160) String> warehouseIds) {}

    record SiteUpdate(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 160) String location) {}
}
