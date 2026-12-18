package lk.dexlanka.erp.catalog;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Item types and what each one means for stock and postings (V4, V11, V104 / MB-6a). The database repeats the stock
 * rule ({@code item_type_is_stocked} and {@code item_type_moves_stock} in V104): a lot can only be created for a
 * stocked type, so nothing else ever has stock movements, counts or a cost of goods sold of its own.
 *
 * <ul>
 *   <li>Stocked: the manufacturing types {@code RAW_MATERIAL}, {@code SEMI_FINISHED}, {@code FINISHED_GOOD},
 *       {@code PACKAGING}, {@code SPARE_PART} and the retail types {@code TRADING_GOOD} (bought and sold as is) and
 *       {@code CONSUMABLE} (supplies and ingredients). Sold at the till from released lots (FEFO), with cost of goods
 *       sold.
 *   <li>{@code SERVICE}, {@code NON_STOCK} (charges such as delivery) and {@code DIGITAL}: no lots, no stock, no cost
 *       of goods sold; a till sale posts revenue and output tax only.
 *   <li>{@code KIT} (bundle or hamper): no stock of its own; its component list (stocked items only) is issued and
 *       costed when the kit is sold and restored when it is returned.
 *   <li>{@code MADE_TO_ORDER}: made for one customer order; sold through a cake (pickup) order, never from stock: no
 *       stock is held or deducted at booking or collection, and its sale posts revenue and output tax only.
 * </ul>
 */
public final class ItemTypes {
    private ItemTypes() {}

    public static final String KIT = "KIT";
    public static final String MADE_TO_ORDER = "MADE_TO_ORDER";

    /** Every type, manufacturing types first (the order of the type filters). */
    public static final List<String> ALL = List.of(
            "RAW_MATERIAL",
            "SEMI_FINISHED",
            "FINISHED_GOOD",
            "PACKAGING",
            "SPARE_PART",
            "TRADING_GOOD",
            "CONSUMABLE",
            "SERVICE",
            "NON_STOCK",
            "DIGITAL",
            KIT,
            MADE_TO_ORDER);

    /** Types without stock of their own (V104 {@code item_type_is_stocked} is false). */
    public static final Set<String> NOT_STOCKED = Set.of("SERVICE", "NON_STOCK", "DIGITAL", KIT, MADE_TO_ORDER);

    /** Types that are never purchased: finished goods and made-to-order items are produced, kits are assembled. */
    public static final Set<String> NOT_PURCHASABLE = Set.of("FINISHED_GOOD", KIT, MADE_TO_ORDER);

    /** True when the type keeps lots and stock (and may be a BOM material or a kit component). */
    public static boolean stocked(Object type) {
        return type != null && ALL.contains(type.toString()) && !NOT_STOCKED.contains(type.toString());
    }

    /** True when a till sale or return of the type moves stock: stocked types and kits (through their components). */
    public static boolean movesStock(Object type) {
        return stocked(type) || KIT.equals(type);
    }

    public static boolean kit(Object type) {
        return KIT.equals(type);
    }

    public static boolean madeToOrder(Object type) {
        return MADE_TO_ORDER.equals(type);
    }

    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("RAW_MATERIAL", "raw material"),
            Map.entry("SEMI_FINISHED", "semi-finished"),
            Map.entry("FINISHED_GOOD", "finished good"),
            Map.entry("PACKAGING", "packaging"),
            Map.entry("SPARE_PART", "spare part"),
            Map.entry("TRADING_GOOD", "trading good"),
            Map.entry("CONSUMABLE", "consumable"),
            Map.entry("SERVICE", "service"),
            Map.entry("NON_STOCK", "non-stock"),
            Map.entry("DIGITAL", "digital"),
            Map.entry(KIT, "kit"),
            Map.entry(MADE_TO_ORDER, "made-to-order"));

    /** A short lower-case label for messages ("service", "non-stock", "made-to-order"). */
    public static String label(Object type) {
        return type == null ? "unknown" : LABELS.getOrDefault(type.toString(), type.toString());
    }
}
