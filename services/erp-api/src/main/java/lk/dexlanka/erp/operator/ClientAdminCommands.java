package lk.dexlanka.erp.operator;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * V114 (MB-0i): request bodies of the operator's step-up and client-administrator routes. Component names are the JSON
 * field names and, serialized in declaration order, the idempotency payload hash: never rename or reorder them.
 */
public final class ClientAdminCommands {
    private ClientAdminCommands() {}

    /** The step-up: the operator's password and an authenticator code or an unused recovery code. */
    public record StepUp(
            @NotBlank @Size(max = 1024) String password,
            @NotBlank @Size(max = 32) String code) {}

    /** A new workspace administrator, who sets their own password with a single-use link. */
    public record AddAdmin(
            @NotBlank @Size(max = 160) String name,
            @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(min = 5, max = 400) String reason) {}

    /** Why the operator changes an administrator's login (kept in both audit trails). */
    public record Reason(@NotBlank @Size(min = 5, max = 400) String reason) {}
}
