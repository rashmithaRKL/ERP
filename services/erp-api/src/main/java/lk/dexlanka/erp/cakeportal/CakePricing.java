package lk.dexlanka.erp.cakeportal;

import static lk.dexlanka.erp.platform.Store.require;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * V131 portal price list: a product's options and what a customer's choice costs. The server prices every quote and
 * request from the owner's list; a browser only shows the same sum ({@code apps/erp-web/src/features/cakePortal/price.ts}).
 *
 * <p>A product's options: {@code sizes} (at least one; each with a base {@code price} and optionally a {@code quantity},
 * how much of the product's linked item one cake of that size is in the item's base unit, 1 when not given: the bake
 * plan counts it) and optional {@code shapes}, {@code flavours}, {@code fillings} and {@code icings} (each with an {@code
 * extra}, an icing also with a {@code colour}).
 * When a group has choices the customer picks one. The total is the size's price, the chosen extras and the message
 * price when there is a message on the cake.
 */
final class CakePricing {
    /** The option groups in the order the builder shows them; the first is the size. */
    static final List<String> GROUPS = List.of("sizes", "shapes", "flavours", "fillings", "icings");

    static final BigDecimal MAX_PRICE = new BigDecimal("10000000");
    static final BigDecimal MAX_EXTRA = new BigDecimal("1000000");
    static final BigDecimal MAX_QUANTITY = new BigDecimal("1000");
    private static final Pattern CODE = Pattern.compile("^[A-Z0-9][A-Z0-9-]{0,11}$");
    private static final Pattern COLOUR = Pattern.compile("^#[0-9a-fA-F]{6}$");
    private static final ObjectMapper JSON = new ObjectMapper();

    private CakePricing() {}

    /** What the customer chose (option codes; null or blank for a group without choices). */
    record Choice(String size, String shape, String flavour, String filling, String icing, String message) {
        String of(String group) {
            return switch (group) {
                case "sizes" -> size;
                case "shapes" -> shape;
                case "flavours" -> flavour;
                case "fillings" -> filling;
                case "icings" -> icing;
                default -> throw new IllegalArgumentException(group);
            };
        }
    }

    /** One priced part of the cake: its group, code, label and amount. */
    record Part(String group, String code, String label, BigDecimal amount, String colour) {}

    /** {@code quantity}: the size's quantity of the linked item (1 when the size names none). */
    record Quote(List<Part> parts, BigDecimal message, BigDecimal total, BigDecimal quantity) {
        Map<String, Object> toMap() {
            var out = new LinkedHashMap<String, Object>();
            var rows = new ArrayList<Map<String, Object>>();
            for (var p : parts) {
                var row = new LinkedHashMap<String, Object>();
                row.put("group", p.group());
                row.put("code", p.code());
                row.put("label", p.label());
                row.put("amount", p.amount());
                if (p.colour() != null) row.put("colour", p.colour());
                rows.add(row);
            }
            out.put("parts", rows);
            out.put("message_price", message);
            out.put("total", total);
            out.put("quantity", quantity);
            return out;
        }

        String label(String group) {
            return parts.stream()
                    .filter(p -> p.group().equals(group))
                    .map(Part::label)
                    .findFirst()
                    .orElse(null);
        }
    }

    /**
     * The checked, canonical form of a product's options (what is stored): codes upper case and unique in their group,
     * labels trimmed, amounts with two decimals. Refuses an empty size list and more than 12 choices in a group.
     */
    static ObjectNode normalize(JsonNode options) {
        require(options != null && options.isObject(), "Add the cake's sizes and options");
        var out = JSON.createObjectNode();
        for (String group : GROUPS) {
            JsonNode list = options.get(group);
            ArrayNode rows = out.putArray(group);
            if (list == null || list.isNull()) {
                require(!group.equals("sizes"), "Add at least one size with its price");
                continue;
            }
            require(list.isArray(), "The " + group + " must be a list");
            require(list.size() <= 12, "At most 12 " + group);
            require(!group.equals("sizes") || !list.isEmpty(), "Add at least one size with its price");
            var codes = new HashSet<String>();
            for (JsonNode o : list) {
                require(o.isObject(), "Each of the " + group + " needs a code, a name and an amount");
                String code = o.path("code").asText("").strip().toUpperCase(java.util.Locale.ROOT);
                String label = o.path("label").asText("").strip();
                require(CODE.matcher(code).matches(), "Use 1–12 letters, digits or dashes for the code of " + label);
                require(codes.add(code), "The code " + code + " is used twice in the " + group);
                require(label.length() >= 1 && label.length() <= 60, "Give " + code + " a name of up to 60 characters");
                boolean size = group.equals("sizes");
                BigDecimal amount = amount(o.get(size ? "price" : "extra"));
                require(amount != null, "Enter the " + (size ? "price" : "extra charge") + " of " + label);
                if (size)
                    require(
                            amount.signum() > 0 && amount.compareTo(MAX_PRICE) <= 0,
                            "The price of " + label + " must be above zero and at most Rs. 10,000,000");
                else
                    require(
                            amount.signum() >= 0 && amount.compareTo(MAX_EXTRA) <= 0,
                            "The extra charge of " + label + " must be between zero and Rs. 1,000,000");
                ObjectNode row = rows.addObject();
                row.put("code", code);
                row.put("label", label);
                row.put(size ? "price" : "extra", amount);
                if (size && o.hasNonNull("quantity")) {
                    BigDecimal quantity = quantity(o.get("quantity"));
                    require(
                            quantity != null && quantity.signum() > 0 && quantity.compareTo(MAX_QUANTITY) <= 0,
                            "The quantity of " + label
                                    + " must be above zero and at most 1,000, with up to 3 decimals");
                    row.put("quantity", quantity);
                }
                if (group.equals("icings") && o.hasNonNull("colour")) {
                    String colour = o.get("colour").asText("").strip();
                    require(COLOUR.matcher(colour).matches(), "Give the icing colour as #rrggbb");
                    row.put("colour", colour.toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        return out;
    }

    /**
     * Prices a choice against a product's (normalized) options and the message rules. Refuses a code the list does not
     * have, a missing choice where the group has choices, and a message longer than {@code messageMax}.
     */
    static Quote quote(JsonNode options, Choice c, BigDecimal messagePrice, int messageMax) {
        var parts = new ArrayList<Part>();
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal quantity = BigDecimal.ONE;
        for (String group : GROUPS) {
            JsonNode list = options.path(group);
            if (!list.isArray() || list.isEmpty()) {
                require(blank(c.of(group)), "This cake has no " + group + " to choose");
                continue;
            }
            String wanted = c.of(group);
            require(!blank(wanted), "Choose the " + singular(group));
            JsonNode found = null;
            String code = wanted.strip().toUpperCase(java.util.Locale.ROOT);
            for (JsonNode o : list) if (o.path("code").asText().equals(code)) found = o;
            require(found != null, "That " + singular(group) + " is not on the price list");
            BigDecimal amount = money(new BigDecimal(
                    found.path(group.equals("sizes") ? "price" : "extra").asText("0")));
            parts.add(new Part(
                    group,
                    found.path("code").asText(),
                    found.path("label").asText(),
                    amount,
                    found.hasNonNull("colour") ? found.get("colour").asText() : null));
            total = total.add(amount);
            if (group.equals("sizes") && found.hasNonNull("quantity"))
                quantity = new BigDecimal(found.get("quantity").asText());
        }
        String message = c.message() == null ? "" : c.message().strip();
        require(
                message.codePointCount(0, message.length()) <= messageMax,
                messageMax == 0
                        ? "This shop does not write messages on cakes"
                        : "The message can be at most " + messageMax + " characters");
        BigDecimal messageAmount = message.isEmpty() ? BigDecimal.ZERO.setScale(2) : money(messagePrice);
        total = money(total.add(messageAmount));
        return new Quote(List.copyOf(parts), messageAmount, total, quantity);
    }

    /** The options as the signed-out order page shows them: the sizes without the owner's quantities. */
    static JsonNode forCustomer(JsonNode options) {
        if (options == null || !options.isObject()) return options;
        var out = options.deepCopy();
        if (out.path("sizes").isArray())
            for (JsonNode size : out.get("sizes")) if (size.isObject()) ((ObjectNode) size).remove("quantity");
        return out;
    }

    /** The deposit on a price: the percentage (rounded to the cent, at least Rs. 1) or the fixed amount, never more. */
    static BigDecimal deposit(BigDecimal price, String kind, BigDecimal percent, BigDecimal fixed) {
        BigDecimal amount = "FIXED".equals(kind)
                ? fixed
                : price.multiply(percent).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        amount = amount.max(BigDecimal.ONE).min(price);
        return money(amount);
    }

    static BigDecimal money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal amount(JsonNode v) {
        if (v == null || v.isNull()) return null;
        try {
            BigDecimal d =
                    v.isNumber() ? v.decimalValue() : new BigDecimal(v.asText().strip());
            return d.scale() > 2 ? null : money(d);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A positive number with up to 3 decimals, without trailing zeros; null when it is not one. */
    private static BigDecimal quantity(JsonNode v) {
        try {
            BigDecimal d =
                    v.isNumber() ? v.decimalValue() : new BigDecimal(v.asText().strip());
            return d.stripTrailingZeros().scale() > 3
                    ? null
                    : new BigDecimal(d.stripTrailingZeros().toPlainString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String singular(String group) {
        return switch (group) {
            case "sizes" -> "size";
            case "shapes" -> "shape";
            case "flavours" -> "flavour";
            case "fillings" -> "filling";
            default -> "icing colour";
        };
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }
}
