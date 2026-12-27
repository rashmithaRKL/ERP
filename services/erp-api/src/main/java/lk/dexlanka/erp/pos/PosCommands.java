package lk.dexlanka.erp.pos;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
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
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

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

    /**
     * Creates or edits a register. {@code code} and {@code receiptPrefix} are fixed once created. V99: {@code
     * voidApprovalAmount} tells a left-out field (Java {@code null}: none on create, unchanged on an edit) from an
     * explicit JSON {@code null} ({@link Optional#empty()}: voids never need an approval, which clears the threshold
     * on an edit); {@code noSaleRequiresApproval} null = true on create, unchanged on an edit. Both are left out of the
     * idempotency hash when left out. V135: {@code receiptLanguage} (EN, SI, TA or EN_SI for English and Sinhala) is
     * the language of the printed receipts; null = EN on create, unchanged on an edit, left out of the hash.
     */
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

            Boolean active,

            @JsonInclude(JsonInclude.Include.NON_NULL) @JsonDeserialize(using = PresentAmount.class)
            Optional<@DecimalMin("0") @Digits(integer = 12, fraction = 2) BigDecimal> voidApprovalAmount,

            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean noSaleRequiresApproval,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Pattern(regexp = "^(EN|SI|TA|EN_SI)$")
            String receiptLanguage) {
        /** The V99 shape: the receipt language left out (English on create, unchanged on an edit). */
        public Register(
                String code,
                String name,
                String warehouseId,
                String receiptPrefix,
                String receiptWidth,
                String headerText,
                String footerText,
                Boolean pricesIncludeTax,
                BigDecimal maxDiscountPct,
                Boolean secondPersonOverride,
                BigDecimal varianceThreshold,
                BigDecimal cashOutLimit,
                Boolean active,
                Optional<BigDecimal> voidApprovalAmount,
                Boolean noSaleRequiresApproval) {
            this(
                    code,
                    name,
                    warehouseId,
                    receiptPrefix,
                    receiptWidth,
                    headerText,
                    footerText,
                    pricesIncludeTax,
                    maxDiscountPct,
                    secondPersonOverride,
                    varianceThreshold,
                    cashOutLimit,
                    active,
                    voidApprovalAmount,
                    noSaleRequiresApproval,
                    null);
        }

        /** The V84 shape: no void approvals ({@code voidApprovalAmount} null) and the default no-sale rule. */
        public Register(
                String code,
                String name,
                String warehouseId,
                String receiptPrefix,
                String receiptWidth,
                String headerText,
                String footerText,
                Boolean pricesIncludeTax,
                BigDecimal maxDiscountPct,
                Boolean secondPersonOverride,
                BigDecimal varianceThreshold,
                BigDecimal cashOutLimit,
                Boolean active) {
            this(
                    code,
                    name,
                    warehouseId,
                    receiptPrefix,
                    receiptWidth,
                    headerText,
                    footerText,
                    pricesIncludeTax,
                    maxDiscountPct,
                    secondPersonOverride,
                    varianceThreshold,
                    cashOutLimit,
                    active,
                    null,
                    null,
                    null);
        }
    }

    /**
     * Reads an amount that may be sent as JSON {@code null}: a value is {@code Optional.of}, an explicit {@code null}
     * is {@link Optional#empty()} and a left-out field stays Java {@code null} (V99).
     */
    public static final class PresentAmount extends JsonDeserializer<Optional<BigDecimal>> {
        @Override
        public Optional<BigDecimal> deserialize(JsonParser p, DeserializationContext c) throws IOException {
            return Optional.ofNullable(c.readValue(p, BigDecimal.class));
        }

        @Override
        public Optional<BigDecimal> getNullValue(DeserializationContext c) {
            return Optional.empty();
        }

        @Override
        public Object getAbsentValue(DeserializationContext c) {
            return null;
        }
    }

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
            @Pattern(regexp = DATE) String effectiveTo,
            // V132: the price for every till of one branch (a register's own entry still wins); null = every branch.
            @Size(max = 80) String branchId) {
        /** The V84 shape: a workspace-wide or register price. */
        public PriceEntry(
                String kind,
                String itemId,
                String unit,
                String chargeCode,
                String name,
                String registerId,
                BigDecimal price,
                Boolean openPrice,
                BigDecimal minPrice,
                BigDecimal maxPrice,
                String taxCodeId,
                String incomeAccount,
                String effectiveFrom,
                String effectiveTo) {
            this(
                    kind,
                    itemId,
                    unit,
                    chargeCode,
                    name,
                    registerId,
                    price,
                    openPrice,
                    minPrice,
                    maxPrice,
                    taxCodeId,
                    incomeAccount,
                    effectiveFrom,
                    effectiveTo,
                    null);
        }
    }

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

    /**
     * Cash in or out of the drawer (IN/OUT, with the counter account), or a no-sale drawer opening (NO_SALE).
     * {@code overrideId}: a CASH_OUT approval above the register's cash-out limit or (V99) a NO_SALE approval (subject
     * {@code <sessionId>:NO_SALE}, amount 0) when the register requires one for a no-sale.
     */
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
     * (null = the price book). A line discount is a percentage or an amount, not both. V112 (MB-6b): {@code serials},
     * the scanned serial numbers of a serial-tracked item (one per base unit; left out of JSON when null, so earlier
     * idempotency hashes are unchanged).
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
            BigDecimal discountAmount,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 200)
            List<@NotBlank @Size(max = 60) String> serials) {
        public Line(
                String itemId,
                String chargeCode,
                String unit,
                BigDecimal quantity,
                BigDecimal unitPrice,
                BigDecimal discountPct,
                BigDecimal discountAmount) {
            this(itemId, chargeCode, unit, quantity, unitPrice, discountPct, discountAmount, null);
        }
    }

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
            @Pattern(regexp = "^[A-Za-z0-9]{1,12}$") String approvalCode,
            // V127: what the card terminal printed (card tenders only): the brand and the terminal's ID.
            @Pattern(regexp = "^(VISA|MASTERCARD|AMEX|UNIONPAY|JCB|DISCOVER|DINERS|LANKAPAY|OTHER)$")
            String cardBrand,

            @Pattern(regexp = "^[A-Za-z0-9_-]{1,20}$") String terminalId) {
        public Tender(String methodId, BigDecimal amount, String reference, String cardLast4, String approvalCode) {
            this(methodId, amount, reference, cardLast4, approvalCode, null, null);
        }
    }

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
            String pickupId,

            // V115: part of a reservation collected now (omitted: all remaining units); requires expectedVersion.
            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(min = 1, max = 200)
            List<@NotNull @Valid PickupLine> pickupLines,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Min(0)
            Integer expectedVersion) {
        public Complete(
                String sessionId,
                Cart cart,
                List<Tender> tenders,
                BigDecimal expectedTotal,
                String parkedId,
                String exchangeReturnId) {
            this(sessionId, cart, tenders, expectedTotal, parkedId, exchangeReturnId, null);
        }

        public Complete(
                String sessionId,
                Cart cart,
                List<Tender> tenders,
                BigDecimal expectedTotal,
                String parkedId,
                String exchangeReturnId,
                String pickupId) {
            this(sessionId, cart, tenders, expectedTotal, parkedId, exchangeReturnId, pickupId, null, null);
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

            @NotNull @Valid Cart cart,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 120)
            String customerReference,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Valid
            CakeDetails cake,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 16)
            String expiresAt) {
        public BookPickup(
                String sessionId,
                String kind,
                String pickupAt,
                String instructions,
                BigDecimal advance,
                BigDecimal expectedTotal,
                Cart cart) {
            this(sessionId, kind, pickupAt, instructions, advance, expectedTotal, cart, null, null, null);
        }
    }

    /** V115: a quantity of one saved pickup line ({@code lineId}: its 1-based position in the saved cart). */
    public record PickupLine(
            @NotNull @Min(1) Integer lineId,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 6)
            BigDecimal quantity) {}

    public record CakeDetails(
            @Size(max = 120) String event,

            @Pattern(regexp = "^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}$")
            String productionAt,

            @Size(max = 1000) String design,
            @Size(max = 120) String flavour,
            @Size(max = 120) String size,
            @Size(max = 1000) String allergens,
            @Size(max = 80) String makerId) {}

    public record CancelPickup(
            @NotBlank @Size(max = 80) String sessionId,
            @NotBlank @Size(min = 3, max = 200) String reason,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 80)
            String overrideId,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Min(0)
            Integer expectedVersion) {
        public CancelPickup(String sessionId, String reason) {
            this(sessionId, reason, null, null);
        }

        public CancelPickup(String sessionId, String reason, String overrideId) {
            this(sessionId, reason, overrideId, null);
        }
    }

    public record Park(
            @NotBlank @Size(max = 80) String sessionId,
            @Size(max = 120) String note,
            @NotNull @Valid Cart cart) {}

    public record Cancel(@NotBlank @Size(min = 3, max = 200) String reason) {}

    /**
     * Cancels a parked sale (V99): logged as a whole-cart void of the parked total in the canceller's open session.
     * {@code overrideId}: a VOID_LINE approval (subject {@code <sessionId>:PARKED:<parkedId>}, amount = the parked
     * total), required when the register's void approval amount is set and the total reaches it.
     */
    public record CancelParked(
            @NotBlank @Size(min = 3, max = 200) String reason,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 80)
            String overrideId) {
        public CancelParked(String reason) {
            this(reason, null);
        }
    }

    /** The till's id of a cart or of a cart line, as sent with a void (V99). */
    static final String CART_KEY = "^[A-Za-z0-9:_*-]+$";

    /**
     * A line removed from the cart (LINE), a line's quantity reduced (QUANTITY, V99) or a cart abandoned (CART), before
     * payment (loss-prevention history). {@code quantity} is the units removed (required for LINE and QUANTITY),
     * {@code amount} the value removed. V99: {@code cartId} (one per cart, new after checkout or a cancelled cart) and
     * {@code lineKey} (one per cart line, {@code *} for CART) make the register's void approval amount apply to the
     * running total of the line (or, for CART, of everything voided from the cart) in the session; without {@code
     * cartId} it applies to this void alone. {@code overrideId} is a VOID_LINE approval for this void's {@code amount},
     * subject {@code <sessionId>:<cartId>:<lineKey>} ({@code <sessionId>:VOID} without a cart id), required once the
     * total reaches the threshold.
     */
    public record VoidEvent(
            @NotBlank @Size(max = 80) String sessionId,

            @NotBlank @Pattern(regexp = "^(LINE|QUANTITY|CART)$")
            String kind,

            @NotBlank @Size(max = 200) String description,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal quantity,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2)
            BigDecimal amount,

            @NotBlank @Size(min = 3, max = 200) String reason,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 80)
            String overrideId,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 64) @Pattern(regexp = CART_KEY)
            String cartId,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 64) @Pattern(regexp = CART_KEY)
            String lineKey) {
        public VoidEvent(
                String sessionId,
                String kind,
                String description,
                BigDecimal quantity,
                BigDecimal amount,
                String reason) {
            this(sessionId, kind, description, quantity, amount, reason, null, null, null);
        }

        public VoidEvent(
                String sessionId,
                String kind,
                String description,
                BigDecimal quantity,
                BigDecimal amount,
                String reason,
                String overrideId) {
            this(sessionId, kind, description, quantity, amount, reason, overrideId, null, null);
        }

        @JsonIgnore
        @AssertTrue(message = "Send the line key with the cart id ('*' for a whole cart)")
        public boolean isLineKeyGiven() {
            if (cartId == null) return true;
            return "CART".equals(kind)
                    ? lineKey == null || "*".equals(lineKey)
                    : lineKey != null && !"*".equals(lineKey);
        }

        @JsonIgnore
        @AssertTrue(message = "Enter the quantity removed from the line")
        public boolean isQuantityGiven() {
            return !"LINE".equals(kind) && !"QUANTITY".equals(kind) || quantity != null && quantity.signum() > 0;
        }
    }

    /**
     * A supervisor approval for one action on a register, bound to its subject and amount (as the quote or the action
     * states them). The approver's PIN is checked and never stored or logged.
     */
    public record OverrideRequest(
            @NotBlank @Size(max = 80) String registerId,

            @NotBlank
            @Pattern(
                    regexp =
                            "^(DISCOUNT|PRICE_OVERRIDE|VOID_SALE|RETURN_NO_RECEIPT|RETURN_WITH_RECEIPT|CANCEL_PICKUP|CASH_OUT|VOID_LINE|NO_SALE|REFUND_TENDER_CHANGE|COD_REMITTANCE)$")
            String action,

            @NotBlank @Size(max = 200) String subject,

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
     * with a receipt) or QUARANTINE (damaged goods; always without a receipt). V112 (MB-6b): {@code serials}, the
     * returned serial numbers of a serial-tracked item (left out of JSON when null).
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

            @Pattern(regexp = "^(ORIGINAL_LOT|QUARANTINE)$") String restock,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 200)
            List<@NotBlank @Size(max = 60) String> serials) {
        public ReturnLine(
                String saleLineId,
                String itemId,
                String chargeCode,
                String unit,
                BigDecimal quantity,
                BigDecimal unitPrice,
                String restock) {
            this(saleLineId, itemId, chargeCode, unit, quantity, unitPrice, restock, null);
        }
    }

    /** How the refund is paid: a payment method and amount (CARD/BANK need the original tender of the receipt). */
    public record Refund(
            @NotBlank @Size(max = 80) String methodId,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
            BigDecimal amount,

            @Size(max = 80) String reference) {}

    /**
     * A return. {@code overrideId}: the RETURN_NO_RECEIPT or RETURN_WITH_RECEIPT approval the quote asks for. V99:
     * {@code tenderOverrideId}, a REFUND_TENDER_CHANGE approval (subject = the sale id, amount = the cash refunded above
     * what the receipt kept in cash), needed when the cash refunded against a receipt is more than that.
     */
    public record Return(
            @NotBlank @Size(max = 80) String sessionId,
            @Size(max = 80) String saleId,
            @Size(max = 80) String customerId,
            @NotBlank @Size(min = 3, max = 200) String reason,
            @Size(max = 80) String overrideId,
            @NotEmpty @Size(max = 200) List<@Valid ReturnLine> lines,
            @NotEmpty @Size(max = 10) List<@Valid Refund> refunds,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 80)
            String tenderOverrideId) {
        public Return(
                String sessionId,
                String saleId,
                String customerId,
                String reason,
                String overrideId,
                List<ReturnLine> lines,
                List<Refund> refunds) {
            this(sessionId, saleId, customerId, reason, overrideId, lines, refunds, null);
        }
    }

    /**
     * Prices a return before the refund is chosen. V99: the optional {@code refunds} the cashier is about to submit
     * size the quote's {@code tender_approval} (the cash above what the receipt can still refund in cash); without
     * them the quote assumes the whole total is refunded in cash. They are left out of the RETURN_WITH_RECEIPT approval's
     * subject, which binds only the lines.
     */
    public record ReturnQuote(
            @NotBlank @Size(max = 80) String sessionId,
            @Size(max = 80) String saleId,
            @Size(max = 80) String customerId,
            @NotEmpty @Size(max = 200) List<@Valid ReturnLine> lines,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 10)
            List<@Valid Refund> refunds) {
        public ReturnQuote(String sessionId, String saleId, String customerId, List<ReturnLine> lines) {
            this(sessionId, saleId, customerId, lines, null);
        }

        /** The quote without refunds: what a receipt correction's approval is bound to. */
        ReturnQuote linesOnly() {
            return refunds == null ? this : new ReturnQuote(sessionId, saleId, customerId, lines);
        }
    }

    /** Post-voids a receipt of the same open session: everything reversed to the original tenders and lots. */
    public record PostVoid(
            @NotBlank @Size(max = 80) String sessionId,
            @NotBlank @Size(min = 3, max = 200) String reason,
            @NotBlank @Size(max = 80) String overrideId) {}

    /** A reprint of a receipt (printed "COPY"). */
    public record Reprint(@Size(max = 200) String reason) {}

    /**
     * V103 (MB-10e): the print status of a sale's original receipt. {@code PRINT} sends it to the printer once more,
     * {@code PRINTED} confirms it came out, {@code NO_RECEIPT} closes it without one ({@code reason}: audited when a
     * print was attempted).
     */
    public record ReceiptPrint(
            @NotBlank @Pattern(regexp = "PRINT|PRINTED|NO_RECEIPT")
            String action,

            @Size(max = 200) String reason) {}
}
