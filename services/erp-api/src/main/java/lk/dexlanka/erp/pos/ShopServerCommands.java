package lk.dexlanka.erp.pos;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** V126 hybrid shop server: the administrator's commands and what a paired shop server sends the cloud. */
public final class ShopServerCommands {
    private ShopServerCommands() {}

    static final String RUN = "^[A-Za-z0-9_-]{8,80}$";
    static final String VERSION = "^[0-9A-Za-z.+_-]{1,40}$";

    /** Creates a shop server for a site; the answer carries its one-time pairing code. */
    public record Create(
            @NotBlank @Size(max = 80) String name,
            @NotBlank @Size(max = 80) String siteId) {}

    /** A new pairing code for a shop server that is not paired yet (the earlier code stops working). */
    public record PairingCode(@Size(max = 300) String note) {}

    /** Revokes a shop server: its credential stops working at once. */
    public record Revoke(@NotBlank @Size(max = 300) String reason) {}

    // ------------------------------------------------------------------ from the shop server (/edge-api/v1)

    /** The shop server exchanges its pairing code for its device credential. */
    public record Pair(
            @NotBlank @Size(max = 300) String pairingCode,
            @NotBlank @Pattern(regexp = VERSION) String version,
            @Size(max = 120) String host) {}

    /** Every 30 seconds while the shop server reaches the cloud. */
    public record Heartbeat(
            @NotBlank @Pattern(regexp = VERSION) String version,
            @NotNull @Min(0) Integer queued,
            @Size(max = 40) String oldestQueuedAt,
            @Size(max = 40) String cloudOfflineSince) {}

    /** A new block of offline receipt numbers for one register of the shop. */
    public record Block(@NotBlank @Size(max = 80) String registerId) {}

    /**
     * One queued offline sale, forwarded with the till's own idempotency key ({@code key}) and the cashier who took it
     * (the session the till was signed in with, as the shop server saw it).
     */
    public record Forward(
            @NotBlank @Pattern(regexp = RUN) String run,
            @NotBlank @Size(max = 80) String cashierId,

            @NotBlank @Pattern(regexp = "^[a-zA-Z0-9_-]{8,120}$")
            String key,

            @NotNull @Valid PosOfflineCommands.Sale sale) {}

    /** The end of a forwarding run: how many the shop server sent and how many the cloud refused. */
    public record Finish(
            @NotBlank @Pattern(regexp = RUN) String run,
            @NotNull @Min(0) Integer sent,
            @NotNull @Min(0) Integer refused,
            @Size(max = 40) String offlineSince) {}
}
