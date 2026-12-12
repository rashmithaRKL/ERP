package lk.dexlanka.erp.pos;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/**
 * Request bodies of the V84 point-of-sale commands ({@code /api/pos/**}). Component names are the JSON field names and,
 * serialized in declaration order, the idempotency payload hash: never rename or reorder them. Money is entered to the
 * cent; quantities to six decimals (the unit's precision is checked by the service).
 */
public final class PosCommands {
    static final String DATE = "^\\d{4}-\\d{2}-\\d{2}$";
    static final String ACCOUNT = "^[A-Z][A-Z0-9_]{1,39}$";

    private PosCommands() {}

    // ------------------------------------------------------------------ setup (ADMIN, SALES)

    /** Creates or edits a register. {@code code} and {@code receiptPrefix} are fixed once created. */
    public record Register(
            @NotBlank @Pattern(regexp = "^[A-Z0-9][A-Z0-9-]{0,19}$")
            String code,

            @NotBlank @Size(max = 80) String name,
            @NotBlank @Size(max = 80) String warehouseId,
            @NotBlank @Pattern(regexp = "^[A-Z0-9]{1,8}$") String receiptPrefix,
            @Pattern(regexp = "^(80|58)$") String receiptWidth,
            @Size(max = 400) String headerText,
            @Size(max = 400) String footerText,
            Boolean pricesIncludeTax,

            @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2)
            BigDecimal maxDiscountPct,

            Boolean secondPersonOverride,

            @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal varianceThreshold,

            @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal cashOutLimit,

            Boolean active) {}

    /** Replaces the cashiers assigned to a register (CASHIER users sell only on their registers). */
    public record Cashiers(@NotNull @Size(max = 200) List<@NotBlank @Size(max = 80) String> userIds) {}

    public record PaymentMethod(
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,19}$")
            String code,

            @NotBlank @Size(max = 60) String name,

            @NotBlank @Pattern(regexp = "^(CASH|CARD|BANK|ON_ACCOUNT|STORE_CREDIT)$")
            String type,

            @Pattern(regexp = ACCOUNT) String account,
            Boolean referenceRequired,
            Boolean active,
            @Min(0) @Max(999) Integer sortOrder) {}

    /**
     * A price-book entry: ITEM (itemId + unit) or CHARGE (chargeCode + name + incomeAccount). {@code registerId} null =
     * every register. Open-price entries carry min and max.
     */
    public record PriceEntry(
            @NotBlank @Pattern(regexp = "^(ITEM|CHARGE)$") String kind,
            @Size(max = 80) String itemId,
            @Size(max = 20) String unit,
            @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,19}$") String chargeCode,
            @Size(max = 80) String name,
            @Size(max = 80) String registerId,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal price,

            Boolean openPrice,

            @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal minPrice,

            @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal maxPrice,

            @Size(max = 80) String taxCodeId,
            @Pattern(regexp = ACCOUNT) String incomeAccount,
            @NotBlank @Pattern(regexp = DATE) String effectiveFrom,
            @Pattern(regexp = DATE) String effectiveTo) {}

    /** Ends a price-book entry: the last day it applies (inclusive), or deactivates it when {@code effectiveTo} is null. */
    public record EndPrice(@Pattern(regexp = DATE) String effectiveTo) {}

    public record QuickKey(
            @Size(max = 80) String registerId,
            @NotBlank @Size(max = 40) String category,
            @NotNull @Min(1) @Max(99) Integer position,
            @NotBlank @Size(max = 40) String label,
            @Size(max = 80) String itemId,
            @Size(max = 20) String unit,
            @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,19}$") String chargeCode) {}

    /** The signed-in manager's own supervisor PIN: 6 to 12 digits. Never logged; {@link #toString} hides it. */
    public record Pin(
            @NotBlank @Pattern(regexp = "^[0-9]{6,12}$") String pin) {
        @Override
        public String toString() {
            return "Pin[pin=******]";
        }
    }

    // ------------------------------------------------------------------ sessions

    public record OpenSession(
            @NotBlank @Size(max = 80) String registerId,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal openingFloat,

            @Pattern(regexp = ACCOUNT) String floatSource) {}

    /** Cash in or out of the drawer (IN/OUT, with the counter account), or a no-sale drawer opening (NO_SALE). */
    public record CashMovement(
            @NotBlank @Pattern(regexp = "^(IN|OUT|NO_SALE)$")
            String kind,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal amount,

            @Pattern(regexp = ACCOUNT) String account,
            @NotBlank @Size(min = 3, max = 200) String reason,
            @Size(max = 80) String overrideId) {}

    public record Denomination(
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 9, fraction = 2)
            BigDecimal value,

            @NotNull @Min(0) @Max(100000) Integer count) {}

    /** The blind count of one payment method; cash may list denominations (their sum must equal {@code counted}). */
    public record Count(
            @NotBlank @Size(max = 80) String methodId,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal counted,

            @Size(max = 40) List<@Valid Denomination> denominations) {}

    /** Blind close: the counts are submitted before the expected amounts are shown. */
    public record CloseSession(
            @NotNull @Size(max = 20) List<@Valid Count> counts,
            @Pattern(regexp = ACCOUNT) String cashDestination,
            @Size(max = 400) String note) {}

    /** A manager's review of a session counted outside the threshold; an optional recount replaces the cash count. */
    public record ReviewSession(
            @NotBlank @Size(min = 3, max = 400) String note,

            @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal recountedCash) {}

    // ------------------------------------------------------------------ cart, overrides, completion

    /**
     * One cart line: an item in a unit, or a charge. {@code unitPrice} only for an open-price entry or a price override
     * (null = the price book). A line discount is a percentage or an amount, not both.
     */
    public record Line(
            @Size(max = 80) String itemId,
            @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,19}$") String chargeCode,
            @Size(max = 20) String unit,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 6)
            BigDecimal quantity,

            @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal unitPrice,

            @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2)
            BigDecimal discountPct,

            @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal discountAmount) {}

    public record Cart(
            @Size(max = 80) String customerId,
            @NotEmpty @Size(max = 200) List<@Valid Line> lines,

            @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2)
            BigDecimal saleDiscountPct,

            @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal saleDiscountAmount,

            @Size(max = 20) List<@NotBlank @Size(max = 80) String> overrideIds) {}

    public record Tender(
            @NotBlank @Size(max = 80) String methodId,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal amount,

            @Size(max = 80) String reference,
            @Pattern(regexp = "^[0-9]{4}$") String cardLast4,
            @Pattern(regexp = "^[A-Za-z0-9]{1,12}$") String approvalCode) {}

    /**
     * Completes a sale in the open session. {@code tenders[].amount} for cash is what the customer handed over (change
     * is returned); {@code expectedTotal} is the total the cashier saw (409 when prices changed since).
     */
    public record Complete(
            @NotBlank @Size(max = 80) String sessionId,
            @NotNull @Valid Cart cart,
            @NotNull @Size(max = 10) List<@NotNull @Valid Tender> tenders,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal expectedTotal,

            @Size(max = 80) String parkedId,
            @Size(max = 80) String exchangeReturnId,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 80)
            String pickupId) {
        public Complete(
                String sessionId,
                Cart cart,
                List<Tender> tenders,
                BigDecimal expectedTotal,
                String parkedId,
                String exchangeReturnId) {
            this(sessionId, cart, tenders, expectedTotal, parkedId, exchangeReturnId, null);
        }

        @JsonIgnore
        @AssertTrue(message = "Choose a payment method")
        public boolean isPaymentSupplied() {
            return pickupId != null && !pickupId.isBlank() || tenders != null && !tenders.isEmpty();
        }
    }

    public record BookPickup(
            @NotBlank @Size(max = 80) String sessionId,
            @NotBlank @Pattern(regexp = "CAKE|RESERVATION") String kind,

            @NotBlank @Pattern(regexp = "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}")
            String pickupAt,

            @Size(max = 1000) String instructions,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal advance,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal expectedTotal,

            @NotNull @Valid Cart cart) {}

    public record CancelPickup(
            @NotBlank @Size(max = 80) String sessionId,
            @NotBlank @Size(min = 3, max = 200) String reason,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 80)
            String overrideId) {
        public CancelPickup(String sessionId, String reason) {
            this(sessionId, reason, null);
        }
    }

    public record Park(
            @NotBlank @Size(max = 80) String sessionId,
            @Size(max = 120) String note,
            @NotNull @Valid Cart cart) {}

    public record Cancel(@NotBlank @Size(min = 3, max = 200) String reason) {}

    /** A line removed from the cart, or a cart abandoned, before payment (loss-prevention history). */
    public record VoidEvent(
            @NotBlank @Size(max = 80) String sessionId,
            @NotBlank @Pattern(regexp = "^(LINE|CART)$") String kind,
            @NotBlank @Size(max = 200) String description,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal quantity,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal amount,

            @NotBlank @Size(min = 3, max = 200) String reason) {}

    /**
     * A supervisor approval for one action on a register, bound to its subject and amount (as the quote or the action
     * states them). The approver's PIN is checked and never stored or logged.
     */
    public record OverrideRequest(
            @NotBlank @Size(max = 80) String registerId,

            @NotBlank
            @Pattern(
                    regexp =
                            "^(DISCOUNT|PRICE_OVERRIDE|VOID_SALE|RETURN_NO_RECEIPT|RETURN_WITH_RECEIPT|CANCEL_PICKUP|CASH_OUT)$")
            String action,

            @NotBlank @Size(max = 120) String subject,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal amount,

            @NotBlank @Size(max = 80) String approverId,
            @NotBlank @Pattern(regexp = "^[0-9]{6,12}$") String pin) {
        @Override
        public String toString() {
            return "OverrideRequest[registerId=" + registerId + ", action=" + action + ", subject=" + subject
                    + ", amount=" + amount + ", approverId=" + approverId + ", pin=******]";
        }
    }

    // ------------------------------------------------------------------ returns and post-voids

    /**
     * A returned line: {@code saleLineId} with a receipt; otherwise the item or charge, unit and the refund price per
     * unit (a return without a receipt needs a RETURN_NO_RECEIPT override). {@code restock}: ORIGINAL_LOT (default
     * with a receipt) or QUARANTINE (damaged goods; always without a receipt).
     */
    public record ReturnLine(
            @Size(max = 80) String saleLineId,
            @Size(max = 80) String itemId,
            @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,19}$") String chargeCode,
            @Size(max = 20) String unit,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 6)
            BigDecimal quantity,

            @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal unitPrice,

            @Pattern(regexp = "^(ORIGINAL_LOT|QUARANTINE)$") String restock) {}

    /** How the refund is paid: a payment method and amount (CARD/BANK need the original tender of the receipt). */
    public record Refund(
            @NotBlank @Size(max = 80) String methodId,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal amount,

            @Size(max = 80) String reference) {}

    public record Return(
            @NotBlank @Size(max = 80) String sessionId,
            @Size(max = 80) String saleId,
            @Size(max = 80) String customerId,
            @NotBlank @Size(min = 3, max = 200) String reason,
            @Size(max = 80) String overrideId,
            @NotEmpty @Size(max = 200) List<@Valid ReturnLine> lines,
            @NotEmpty @Size(max = 10) List<@Valid Refund> refunds) {}

    public record ReturnQuote(
            @NotBlank @Size(max = 80) String sessionId,
            @Size(max = 80) String saleId,
            @Size(max = 80) String customerId,
            @NotEmpty @Size(max = 200) List<@Valid ReturnLine> lines) {}

    /** Post-voids a receipt of the same open session: everything reversed to the original tenders and lots. */
    public record PostVoid(
            @NotBlank @Size(max = 80) String sessionId,
            @NotBlank @Size(min = 3, max = 200) String reason,
            @NotBlank @Size(max = 80) String overrideId) {}

    /** A reprint of a receipt (printed "COPY"). */
    public record Reprint(@Size(max = 200) String reason) {}
}
