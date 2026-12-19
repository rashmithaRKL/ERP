package lk.dexlanka.erp.catalog;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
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
 * Request bodies for organization, user, partner, item, machine and BOM commands.
 *
 * <p>Bean Validation annotations are the input contract (HTTP 400). Component names are the JSON field names and,
 * serialized in declaration order, the idempotency payload hash: never rename or reorder them.
 */
public final class CatalogCommands {
    private CatalogCommands() {}

    public record User(
            @NotBlank @Email @Size(max = 160) String email,
            @NotBlank @Size(max = 160) String name,
            @NotBlank @Size(min = 16, max = 128) String password,

            @NotBlank
            @Pattern(regexp = "ADMIN|PLANNER|WAREHOUSE|OPERATOR|QUALITY|SALES|VIEWER|MAINTENANCE|FINANCE|HR|CASHIER")
            String role) {}

    public record BomLine(
            @NotBlank String itemId,

            @NotNull @DecimalMin("0.000001") @Digits(integer = 12, fraction = 6)
            BigDecimal quantity) {}

    public record Bom(
            @NotBlank String productId,
            @NotBlank @Size(max = 30) String revision,

            @NotNull @DecimalMin("0.000001") @Digits(integer = 12, fraction = 6)
            BigDecimal outputQty,

            @NotNull @DecimalMin("0.000001") @DecimalMax("1") @Digits(integer = 1, fraction = 6)
            BigDecimal yieldFactor,

            @NotEmpty @Size(max = 100) List<@Valid BomLine> lines) {}

    /** New customer or supplier. The fields after {@code paymentDays} are optional (V3); see {@code PartnerService}. */
    public record Partner(
            @NotBlank @Size(max = 160) String name,
            @NotBlank @Pattern(regexp = "CUSTOMER|SUPPLIER") String type,
            @Email @Size(max = 160) String email,
            @Min(0) @Max(365) int paymentDays,
            @Size(max = 40) String phone,
            @Size(max = 400) String billingAddress,
            @Size(max = 400) String shippingAddress,
            @Size(max = 40) String taxId,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal creditLimit) {}

    public record Machine(
            @NotBlank @Size(max = 30) String code,
            @NotBlank @Size(max = 160) String name,
            @NotBlank @Size(max = 80) String kind,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal hourlyRate) {}

    public record Organization(
            @NotBlank @Size(max = 160) String name,
            @NotBlank @Size(max = 120) String factoryName,
            @NotBlank @Size(max = 160) String location) {}

    /**
     * A new item. {@code uom} is a unit code of the tenant (V4 {@code units}); {@code reorderLevel} is the safety stock.
     * The trailing components (V4, then the V104 retail fields from {@code brand}) are optional; the retail fields
     * follow {@link ItemCommands.Retail} and default to ambient storage, sold at the till and purchasable (never for
     * finished goods, kits and made-to-order items). Omitted V104 fields stay out of the serialized command so that
     * clients can replay item requests made before this release.
     */
    public record Item(
            @NotBlank @Size(max = 50) String sku,
            @NotBlank @Size(max = 160) String name,

            @Pattern(regexp = ItemCommands.ITEM_TYPES) @NotNull
            String type,

            @Pattern(regexp = ItemCommands.UNIT_CODE) @NotNull
            String uom,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal standardCost,

            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal reorderLevel,

            @Size(max = 2000) String description,
            @Size(max = 64) String categoryId,

            @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal reorderQuantity,

            @Min(0) @Max(365) Integer leadTimeDays,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 80)
            String brand,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 64)
            String primarySupplierId,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 60)
            String supplierSku,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Pattern(regexp = ItemCommands.STORAGE)
            String storageCondition,

            @JsonInclude(JsonInclude.Include.NON_NULL) @DecimalMin("0") @Digits(integer = 12, fraction = 6)
            BigDecimal reorderPoint,

            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean soldAtPos,
            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean purchasable) {
        /** The original (pre-V4) shape. */
        public Item(
                String sku, String name, String type, String uom, BigDecimal standardCost, BigDecimal reorderLevel) {
            this(sku, name, type, uom, standardCost, reorderLevel, null, null, null, null);
        }

        /** The V4 shape, without the V104 retail fields. */
        public Item(
                String sku,
                String name,
                String type,
                String uom,
                BigDecimal standardCost,
                BigDecimal reorderLevel,
                String description,
                String categoryId,
                BigDecimal reorderQuantity,
                Integer leadTimeDays) {
            this(
                    sku,
                    name,
                    type,
                    uom,
                    standardCost,
                    reorderLevel,
                    description,
                    categoryId,
                    reorderQuantity,
                    leadTimeDays,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
        }
    }
}
