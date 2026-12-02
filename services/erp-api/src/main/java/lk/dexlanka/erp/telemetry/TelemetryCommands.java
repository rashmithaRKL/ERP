package lk.dexlanka.erp.telemetry;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

final class TelemetryCommands {
    private TelemetryCommands() {}

    record Batch(
            @NotNull @Pattern(regexp = "[A-Za-z0-9._-]{1,64}")
            String source,

            @NotBlank @Size(max = 128) String machineId,
            @NotEmpty @Size(max = 200) List<@Valid @NotNull Observation> observations) {}

    record Observation(
            @NotNull @Pattern(regexp = "[A-Za-z0-9._-]{1,100}")
            String eventId,

            @NotBlank @Size(max = 40) String observedAt,

            @NotNull @Pattern(regexp = "RUNNING|IDLE|STOPPED")
            String state) {}
}
