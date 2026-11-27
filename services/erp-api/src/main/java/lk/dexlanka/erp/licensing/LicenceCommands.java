package lk.dexlanka.erp.licensing;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Request records of {@code /api/licence}. */
public final class LicenceCommands {
    private LicenceCommands() {}

    /**
     * Install or replace the company's licence: the licence file as uploaded. {@code content} is checked strictly by the
     * server (64 KB limit, strict JSON, signature, bindings); the generous size here only bounds the request.
     */
    public record Install(
            @NotBlank @Size(max = 200) String fileName,
            @NotNull @Size(max = 200_000) String content) {}
}
