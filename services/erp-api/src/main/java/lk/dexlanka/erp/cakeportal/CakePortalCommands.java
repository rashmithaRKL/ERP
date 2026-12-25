package lk.dexlanka.erp.cakeportal;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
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

/** V131 cake portal request bodies. Public bodies never carry a workspace id: the slug or a token names the shop. */
public final class CakePortalCommands {
    private CakePortalCommands() {}

    static final String DATE = "^\\d{4}-\\d{2}-\\d{2}$";
    static final String TIME = "^([01]\\d|2[0-3]):[0-5]\\d$";
    static final String OPTION = "^[A-Za-z0-9-]{1,12}$";
    static final String TOKEN = "^[A-Za-z0-9_-]{40,64}$";
    static final String SLUG = "^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$";
    static final String KEY = "^[a-zA-Z0-9_-]{8,120}$";

    // ------------------------------------------------------------------ the owner (Point of sale → Online cakes)

    /**
     * The portal's settings. {@code slug} names the page {@code /order/<slug>} (blank: only the share link); {@code
     * openDays} holds ISO weekdays 1 (Monday) to 7; {@code depositKind} is PERCENT or FIXED; {@code transferMethodId} a
     * BANK method with V118 transfer verification (blank: no bank transfers).
     */
    public record Settings(
            @NotNull Boolean enabled,
            @Pattern(regexp = "^$|" + SLUG) String slug,
            @Size(max = 80) String shopName,
            @Size(max = 400) String intro,
            @Size(max = 80) String registerId,
            @NotNull @Min(0) @Max(60) Integer leadDays,
            @NotNull @Min(1) @Max(365) Integer maxDaysAhead,
            @NotBlank @Pattern(regexp = "^[1-7]{1,7}$") String openDays,
            @NotBlank @Pattern(regexp = TIME) String opensAt,
            @NotBlank @Pattern(regexp = TIME) String closesAt,
            @NotNull @Min(15) @Max(60) Integer slotMinutes,
            @Min(1) @Max(500) Integer dailyLimit,
            @NotNull @Min(1) @Max(500) Integer hourlyLimit,
            @NotBlank @Pattern(regexp = "^(PERCENT|FIXED)$") String depositKind,

            @NotNull @DecimalMin(value = "0", inclusive = false) @DecimalMax("100") @Digits(integer = 3, fraction = 2)
            BigDecimal depositPercent,

            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal depositFixed,

            @NotNull @Min(0) @Max(120) Integer messageMax,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal messagePrice,

            @NotNull Boolean payhere,
            @Size(max = 80) String transferMethodId,
            @Size(max = 400) String bankInstructions) {}

    /** A cake on the order page and its price list ({@link CakePricing#normalize}). */
    public record Product(
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9-]{1,19}$")
            String code,

            @NotBlank @Size(min = 2, max = 80) String name,
            @Size(max = 400) String description,
            @Size(max = 80) String itemId,
            @Min(0) @Max(60) Integer leadDays,
            @NotNull JsonNode options,
            @NotNull Boolean active,
            @Min(0) @Max(9999) Integer sortOrder) {}

    /** Accept as requested: the deposit becomes payable (an optional note for the customer). */
    public record Accept(@Size(max = 400) String note) {}

    public record Decline(
            @NotBlank @Size(min = 3, max = 400) String reason) {}

    /** A new price and/or pickup date and time, with the reason; the customer accepts or turns it down. */
    public record Propose(
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal price,

            @Pattern(regexp = DATE) String pickupDate,
            @Pattern(regexp = TIME) String pickupTime,
            @NotBlank @Size(min = 3, max = 400) String note) {}

    public record Cancel(@NotBlank @Size(min = 3, max = 400) String reason) {}

    /** Finance: the bank statement credit that shows the customer's deposit transfer (V118 rules). */
    public record VerifyTransfer(
            @NotBlank @Size(max = 80) String statementLineId,
            @Size(max = 400) String note) {}

    // ------------------------------------------------------------------ the customer (public, no sign-in)

    /** Which shop: its slug, or its share-link token. */
    public record Shop(
            @Pattern(regexp = SLUG) String slug,
            @Pattern(regexp = TOKEN) String token) {}

    public record Quote(
            @NotNull @Valid Shop shop,
            @NotBlank @Size(max = 80) String productId,
            @Pattern(regexp = OPTION) String size,
            @Pattern(regexp = OPTION) String shape,
            @Pattern(regexp = OPTION) String flavour,
            @Pattern(regexp = OPTION) String filling,
            @Pattern(regexp = OPTION) String icing,
            @Size(max = 120) String message) {}

    /**
     * The request. {@code ticket} is the form ticket from the shop page; {@code website} is a field people never see
     * (it must stay empty); {@code expectedTotal} the price the page showed (the server's own price must match);
     * {@code photos} up to three data URLs (JPEG, PNG or WebP, 300 KB each); {@code key} the browser's retry key.
     */
    public record Submit(
            @NotNull @Valid Shop shop,
            @NotBlank @Size(max = 200) String ticket,
            @Size(max = 200) String website,
            @NotBlank @Size(max = 80) String productId,
            @Pattern(regexp = OPTION) String size,
            @Pattern(regexp = OPTION) String shape,
            @Pattern(regexp = OPTION) String flavour,
            @Pattern(regexp = OPTION) String filling,
            @Pattern(regexp = OPTION) String icing,
            @Size(max = 120) String message,
            @Size(max = 400) String notes,
            @NotBlank @Pattern(regexp = DATE) String pickupDate,
            @NotBlank @Pattern(regexp = TIME) String pickupTime,
            @NotBlank @Size(min = 2, max = 80) String name,
            @NotBlank @Size(max = 30) String mobile,
            @Size(max = 254) String email,
            @Pattern(regexp = "^(en|si|ta)$") String language,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal expectedTotal,

            @Size(max = 3) List<@NotBlank @Size(max = 409700) String> photos,
            @NotBlank @Pattern(regexp = KEY) String key) {}

    /** The status page's token. */
    public record Status(@NotBlank @Pattern(regexp = TOKEN) String token) {}

    /** The customer's answer to a proposed change. */
    public record Respond(
            @NotBlank @Pattern(regexp = TOKEN) String token,
            @NotNull Boolean accept) {}

    /** "I have transferred the deposit": optional bank reference the customer saw. */
    public record ReportTransfer(
            @NotBlank @Pattern(regexp = TOKEN) String token,
            @Size(max = 80) String reference) {}
}
