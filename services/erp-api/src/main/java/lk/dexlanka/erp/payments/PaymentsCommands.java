package lk.dexlanka.erp.payments;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/** V127 payments (Phase B4: MB-20c, MB-27d). Request bodies; never a workspace id or a card number. */
public final class PaymentsCommands {
    private PaymentsCommands() {}

    static final String DATE = "\\d{4}-\\d{2}-\\d{2}";
    static final String CODE = "^[A-Za-z0-9_-]{1,20}$";

    /**
     * Settings → Payments (ADMIN). LankaQR merchant data comes from the client's acquiring bank: the account template
     * tag (26–51), the network's globally unique identifier and the merchant ID; the name (≤ 25) and city (≤ 15) as the
     * bank approved them; the merchant category code. {@code onlineEnabled} turns payment links on (the PayHere
     * credentials themselves are read from the environment only).
     */
    public record Settings(
            @NotNull Boolean lankaqrEnabled,
            @Size(max = 80) String lankaqrMethodId,
            @Pattern(regexp = "^(2[6-9]|[34][0-9]|5[01])$") String lankaqrAccountTag,
            @Pattern(regexp = "^[A-Za-z0-9.-]{1,32}$") String lankaqrGui,
            @Pattern(regexp = "^[A-Za-z0-9.-]{1,32}$") String lankaqrMerchantId,
            @Pattern(regexp = "^[ -~]{1,25}$") String lankaqrMerchantName,
            @Pattern(regexp = "^[ -~]{1,15}$") String lankaqrMerchantCity,
            @Pattern(regexp = "^[0-9]{4}$") String lankaqrMcc,
            Boolean lankaqrStaticOnly,
            @NotNull Boolean onlineEnabled,

            @NotNull @DecimalMin(value = "0", inclusive = false) @DecimalMax("100") @Digits(integer = 3, fraction = 2)
            BigDecimal depositPercent,

            @NotNull @Min(1) @Max(720) Integer linkValidHours) {}

    /** The payment methods a register takes; an empty list takes every active method (the default). */
    public record RegisterMethods(@NotNull @Size(max = 50) List<@NotBlank @Size(max = 80) String> methodIds) {}

    /**
     * A "Pay deposit online" link for an open cake order or booking without an advance yet. {@code amount} null = the
     * workspace's deposit percentage of the order total (the whole total for an order planned for cash on delivery).
     */
    public record DepositLink(
            @NotBlank @Size(max = 80) String pickupId,

            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal amount) {}

    /** A pay-by-link for a posted customer invoice; {@code amount} null = its open amount. */
    public record InvoiceLink(
            @NotBlank @Size(max = 80) String invoiceId,

            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal amount) {}

    /** Closes an open payment link (the intent becomes EXPIRED). */
    public record CancelLink(
            @NotBlank @Size(min = 3, max = 400) String reason) {}

    /**
     * Records a refund made in the provider's portal (record-only: no call to the provider). The receipt is reversed (an
     * invoice payment) or its advance refunded (a deposit) through the receivables commands.
     */
    public record Refund(
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9_./-]{1,80}$")
            String reference,

            @NotBlank @Size(min = 3, max = 400) String note) {}

    /**
     * A provider payout received in a bank account (V80) for succeeded intents: Dr the bank account (net), Dr
     * PAYMENT_PROVIDER_FEES (gross − net) / Cr ONLINE_PAYMENT_CLEARING (gross), dated {@code payoutDate}.
     */
    public record Payout(
            @NotNull @Size(min = 1, max = 200) List<@NotBlank @Size(max = 80) String> intentIds,
            @NotBlank @Pattern(regexp = DATE) String payoutDate,
            @NotBlank @Size(max = 80) String bankAccountId,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal net,

            @NotBlank @Pattern(regexp = "^[A-Za-z0-9_./-]{1,80}$")
            String reference) {}

    /**
     * The card terminal's end-of-day batch of a register and business date. A difference against the till's card
     * tenders needs a note; a second record for the same day supersedes the first (a recount).
     */
    public record CardSettlement(
            @NotBlank @Size(max = 80) String registerId,
            @NotBlank @Pattern(regexp = DATE) String businessDate,
            @NotBlank @Pattern(regexp = CODE) String terminalId,
            @NotBlank @Pattern(regexp = CODE) String batchNumber,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal batchTotal,

            @NotNull @Min(0) @Max(100000) Integer batchCount,
            @Size(max = 400) String note) {}

    // ------------------------------------------------------------------ public payment page (no sign-in)

    /** The link token from the page's URL fragment. */
    public record PublicToken(
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{40,64}$")
            String token) {}

    /** The demo's simulated payment of a link (simulated sandbox only). */
    public record Simulate(
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{40,64}$")
            String token,

            @NotBlank @Pattern(regexp = "^(SUCCESS|FAILED)$")
            String outcome) {}
}
