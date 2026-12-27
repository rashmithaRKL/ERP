package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.catalog.UnitService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.PosOverrideService.Requirement;
import lk.dexlanka.erp.sourcing.ItemLifecycle;
import lk.dexlanka.erp.tax.TaxService;
import lk.dexlanka.erp.waste.Markdowns;
import org.springframework.stereotype.Component;

/**
 * Prices a cart on a register and business date (V84), the same way for the quote, parking and completion:
 *
 * <ol>
 *   <li>each line's price-book entry (the register's own entry before the all-register one, latest effective date);
 *       an open-price entry takes the keyed price within its min/max; any other keyed price is a price override;
 *   <li>line amount {@code round2(quantity × unit price)}, less the line discount (a percentage or an amount);
 *   <li>the sale discount (percentage or amount) spread over the lines in proportion to what is left, cumulatively
 *       rounded so the shares add up to the cent;
 *   <li>tax by the tax engine on each line's amount, inclusive or exclusive per the register (the entry's tax code
 *       first, then the usual resolution).
 * </ol>
 *
 * Discounts above the register's limit and price overrides become override requirements; the total is the sum of the
 * lines' gross amounts.
 *
 * <p>V128: a walk-in sale priced at a moment ({@code markdownAt}) gets the owner's markdowns ({@link Markdowns}) as part
 * of the line discount, shown on the line; the cashier's own discount on top is held to the register's limit of what
 * is left. An offline sale being imported carries its markdown in the keyed discount already: the markdown it could
 * have had then only widens the limit.
 */
@Component
class PosPricing {
    static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    static final String REVENUE = "SALES_REVENUE";

    record PricedLine(
            int lineNo,
            String kind,
            String itemId,
            String chargeCode,
            String sku,
            String itemType,
            String description,
            String unit,
            BigDecimal factor,
            BigDecimal quantity,
            BigDecimal baseQuantity,
            BigDecimal listPrice,
            BigDecimal unitPrice,
            String priceEntryId,
            BigDecimal lineDiscount,
            BigDecimal saleDiscount,
            BigDecimal amount,
            BigDecimal net,
            BigDecimal tax,
            BigDecimal gross,
            String taxCodeId,
            String taxCode,
            String incomeAccount,
            Markdowns.Applied markdown) {
        String key() {
            return (itemId != null ? itemId : chargeCode) + ":" + unit;
        }

        Map<String, Object> toMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("line_no", lineNo);
            m.put("kind", kind);
            m.put("item_id", itemId);
            m.put("charge_code", chargeCode);
            m.put("sku", sku);
            m.put("description", description);
            m.put("unit", unit);
            m.put("quantity", quantity);
            m.put("base_quantity", baseQuantity);
            m.put("list_price", listPrice);
            m.put("unit_price", unitPrice);
            m.put("line_discount", lineDiscount);
            m.put("sale_discount", saleDiscount);
            m.put("amount", amount);
            m.put("net_amount", net);
            m.put("tax_amount", tax);
            m.put("gross_amount", gross);
            m.put("tax_code", taxCode);
            if (markdown != null) m.put("markdown", markdown.toMap());
            return m;
        }
    }

    record Priced(
            Map<String, Object> customer,
            boolean pricesIncludeTax,
            List<PricedLine> lines,
            BigDecimal subtotal,
            BigDecimal discountTotal,
            BigDecimal net,
            BigDecimal tax,
            BigDecimal total,
            List<Requirement> overrides,
            TaxService.Result taxResult) {
        Map<String, Object> toMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("customer", customer);
            m.put("prices_include_tax", pricesIncludeTax);
            m.put("lines", lines.stream().map(PricedLine::toMap).toList());
            m.put("subtotal", subtotal);
            m.put("discount_total", discountTotal);
            m.put("net_amount", net);
            m.put("tax_amount", tax);
            m.put("total_amount", total);
            m.put("overrides", overrides.stream().map(Requirement::toMap).toList());
            m.put(
                    "tax_codes",
                    taxResult.codes().stream()
                            .map(c -> Map.of("code", c.code(), "base", c.base(), "tax", c.tax()))
                            .toList());
            return m;
        }
    }

    private final Store s;
    private final UnitService units;
    private final TaxService taxes;
    private final Markdowns markdowns;

    PosPricing(Store s, UnitService units, TaxService taxes, Markdowns markdowns) {
        this.s = s;
        this.units = units;
        this.taxes = taxes;
        this.markdowns = markdowns;
    }

    static BigDecimal round2(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    /** The named customer of a cart (an active CUSTOMER partner), or null for a walk-in sale. */
    Map<String, Object> customer(Actor a, String customerId) {
        if (blank(customerId)) return null;
        var c = s.one(
                "SELECT id,name,type,active,payment_days FROM partners WHERE tenant_id=? AND id=?",
                a.tenant(),
                customerId);
        require(str(c, "type").equals("CUSTOMER"), c.get("name") + " is not a customer");
        require(Boolean.TRUE.equals(c.get("active")), c.get("name") + " is inactive");
        return c;
    }

    /** The price-book entry in force on {@code date} for the register, or null. */
    Map<String, Object> entry(
            Actor a, String registerId, String itemId, String unit, String chargeCode, LocalDate date) {
        var rows = s.list(
                """
                SELECT * FROM pos_price_entries
                WHERE tenant_id=? AND kind=? AND active AND effective_from<=? AND (effective_to IS NULL OR effective_to>=?)
                  AND (register_id=? OR register_id IS NULL)
                  AND (branch_id IS NULL OR branch_id=(SELECT branch_of_warehouse(r.tenant_id,r.warehouse_id) FROM pos_registers r WHERE r.tenant_id=pos_price_entries.tenant_id AND r.id=?))
                  AND item_id IS NOT DISTINCT FROM ? AND unit IS NOT DISTINCT FROM ? AND charge_code IS NOT DISTINCT FROM ?
                ORDER BY (register_id IS NULL),(branch_id IS NULL),effective_from DESC,created_at DESC,id LIMIT 1""",
                a.tenant(),
                itemId != null ? "ITEM" : "CHARGE",
                date,
                date,
                registerId,
                registerId,
                itemId,
                itemId != null ? unit : null,
                chargeCode);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    Priced price(Actor a, Map<String, Object> register, LocalDate date, PosCommands.Cart cart) {
        return price(a, register, date, cart, null);
    }

    /**
     * V123: {@code flagged} non-null prices an offline sale being imported. An item made inactive, taken off the till or
     * blocked since the till's offline pack was made is then priced as sold and reported to {@code flagged} (code,
     * detail) instead of refusing the sale: the goods have left the shop.
     */
    Priced price(
            Actor a,
            Map<String, Object> register,
            LocalDate date,
            PosCommands.Cart cart,
            java.util.function.BiConsumer<String, String> flagged) {
        return price(a, register, date, cart, flagged, null);
    }

    /** V128: {@code markdownAt} non-null prices the owner's markdowns at that moment (see the class comment). */
    Priced price(
            Actor a,
            Map<String, Object> register,
            LocalDate date,
            PosCommands.Cart cart,
            java.util.function.BiConsumer<String, String> flagged,
            LocalDateTime markdownAt) {
        var customer = customer(a, cart.customerId());
        var session = markdownAt == null
                ? null
                : markdowns.session(
                        a.tenant(),
                        str(register, "warehouse_id"),
                        markdownAt,
                        cart.lines().stream()
                                .map(PosCommands.Line::itemId)
                                .filter(x -> !blank(x))
                                .distinct()
                                .toList(),
                        flagged != null);
        String registerId = str(register, "id");
        boolean inclusive = Boolean.TRUE.equals(register.get("prices_include_tax"));
        BigDecimal maxPct = dec(register.get("max_discount_pct"));
        // V133 (D15): items sold without a cashier discount (start-pack sale controls): their limit is 0 %.
        var noDiscount = new java.util.HashSet<String>();
        for (var r : s.list("SELECT item_id FROM item_sale_controls WHERE tenant_id=? AND no_discount", a.tenant()))
            noDiscount.add(str(r, "item_id"));
        var overrides = new ArrayList<Requirement>();
        var drafts = new ArrayList<Object[]>();
        int no = 0;
        for (var l : cart.lines()) {
            no++;
            boolean item = !blank(l.itemId());
            require(item != !blank(l.chargeCode()), "Line " + no + ": choose an item or a charge");
            String unit;
            BigDecimal factor;
            BigDecimal base;
            String description;
            String sku = null;
            String type = null;
            String income;
            Map<String, Object> entry;
            if (item) {
                var it = s.one(
                        "SELECT id,sku,name,uom,type,active,sold_at_pos FROM items WHERE tenant_id=? AND id=?",
                        a.tenant(),
                        l.itemId());
                if (flagged == null) {
                    require(Boolean.TRUE.equals(it.get("active")), "SKU " + it.get("sku") + " is inactive");
                    require(
                            Boolean.TRUE.equals(it.get("sold_at_pos")),
                            "SKU " + it.get("sku") + " is not sold at the till");
                    // V111: quotes, parked carts, pickup bookings and sales refuse a blocked item or kit component.
                    ItemLifecycle.requireSellable(s, a.tenant(), l.itemId());
                } else {
                    if (!Boolean.TRUE.equals(it.get("active")))
                        flagged.accept("ITEM_INACTIVE", "SKU " + it.get("sku") + " was made inactive");
                    else if (!Boolean.TRUE.equals(it.get("sold_at_pos")))
                        flagged.accept("ITEM_INACTIVE", "SKU " + it.get("sku") + " is no longer sold at the till");
                    try {
                        ItemLifecycle.requireSellable(s, a.tenant(), l.itemId());
                    } catch (org.springframework.web.server.ResponseStatusException blocked) {
                        flagged.accept("ITEM_INACTIVE", blocked.getReason());
                    }
                }
                unit = blank(l.unit()) ? str(it, "uom") : l.unit().strip();
                factor = units.factor(a, l.itemId(), unit);
                base = units.toBaseExact(a, l.itemId(), l.quantity(), unit);
                require(base.signum() > 0, "Line " + no + ": the quantity is too small");
                entry = entry(a, registerId, l.itemId(), unit, null, date);
                require(entry != null, "No price for SKU " + it.get("sku") + " in " + unit + " on this register");
                description = str(it, "name");
                sku = str(it, "sku");
                type = str(it, "type");
                income = REVENUE;
            } else {
                entry = entry(a, registerId, null, null, l.chargeCode(), date);
                require(entry != null, "No price for the charge " + l.chargeCode() + " on this register");
                unit = "each";
                factor = BigDecimal.ONE;
                base = l.quantity();
                description = str(entry, "name");
                income = str(entry, "income_account");
            }
            String key = (item ? l.itemId() : l.chargeCode()) + ":" + unit;
            BigDecimal list = dec(entry.get("price"));
            BigDecimal price;
            if (Boolean.TRUE.equals(entry.get("open_price"))) {
                require(l.unitPrice() != null, "Enter a price for " + description);
                BigDecimal min = dec(entry.get("min_price"));
                BigDecimal max = dec(entry.get("max_price"));
                require(
                        l.unitPrice().compareTo(min) >= 0 && l.unitPrice().compareTo(max) <= 0,
                        "The price of " + description + " must be between " + round2(min) + " and " + round2(max));
                price = round2(l.unitPrice());
            } else if (l.unitPrice() != null && round2(l.unitPrice()).compareTo(round2(list)) != 0) {
                price = round2(l.unitPrice());
                overrides.add(new Requirement(
                        "PRICE_OVERRIDE",
                        "PRICE:" + key,
                        price,
                        "price of " + description + " changed from " + round2(list) + " to " + price));
            } else price = round2(list);
            BigDecimal gross = round2(l.quantity().multiply(price));
            require(
                    l.discountPct() == null || l.discountAmount() == null,
                    "Line " + no + ": give a discount as a percentage or an amount, not both");
            var md = session == null || !item ? null : session.apply(new Markdowns.Line(no, l.itemId(), base, gross));
            // Live: the markdown is given here. Offline import: the till gave it in the keyed discount (an allowance).
            BigDecimal markdown = md == null || flagged != null ? BigDecimal.ZERO : md.amount();
            BigDecimal allowance = md == null ? BigDecimal.ZERO : md.amount();
            BigDecimal keyed = BigDecimal.ZERO;
            if (l.discountPct() != null)
                keyed = round2(
                        gross.subtract(markdown).multiply(l.discountPct()).divide(HUNDRED));
            if (l.discountAmount() != null) keyed = round2(l.discountAmount());
            BigDecimal discount = markdown.add(keyed);
            require(discount.compareTo(gross) <= 0, "Line " + no + ": the discount is more than the line");
            BigDecimal own = keyed.subtract(allowance.subtract(markdown)).max(BigDecimal.ZERO);
            BigDecimal lineMax = item && noDiscount.contains(l.itemId()) ? BigDecimal.ZERO : maxPct;
            if (own.signum() > 0
                    && own.multiply(HUNDRED).compareTo(gross.subtract(allowance).multiply(lineMax)) > 0)
                overrides.add(new Requirement(
                        "DISCOUNT",
                        "LINE:" + key,
                        own,
                        "discount of " + own + " on " + description
                                + (lineMax.signum() == 0 && maxPct.signum() > 0
                                        ? " (sold without a cashier discount)"
                                        : " is above "
                                                + lineMax.stripTrailingZeros().toPlainString() + " %")));
            if (md != null && flagged != null) md = keyed.signum() > 0 ? md.withAmount(keyed.min(allowance)) : null;
            drafts.add(new Object[] {
                no,
                item ? "ITEM" : "CHARGE",
                item ? l.itemId() : null,
                item ? null : l.chargeCode(),
                sku,
                type,
                description,
                unit,
                factor,
                l.quantity(),
                base,
                round2(list),
                price,
                str(entry, "id"),
                discount,
                gross,
                (String) entry.get("tax_code_id"),
                income,
                md
            });
        }

        // The sale discount, spread over the lines in proportion to what is left after line discounts.
        BigDecimal left = BigDecimal.ZERO;
        for (var d : drafts) left = left.add(((BigDecimal) d[15]).subtract((BigDecimal) d[14]));
        require(
                cart.saleDiscountPct() == null || cart.saleDiscountAmount() == null,
                "Give the sale discount as a percentage or an amount, not both");
        BigDecimal saleDiscount = BigDecimal.ZERO;
        if (cart.saleDiscountPct() != null)
            saleDiscount = round2(left.multiply(cart.saleDiscountPct()).divide(HUNDRED));
        if (cart.saleDiscountAmount() != null) saleDiscount = round2(cart.saleDiscountAmount());
        require(saleDiscount.compareTo(left) <= 0, "The sale discount is more than the sale");
        if (saleDiscount.signum() > 0 && saleDiscount.multiply(HUNDRED).compareTo(left.multiply(maxPct)) > 0)
            overrides.add(new Requirement(
                    "DISCOUNT",
                    "SALE",
                    saleDiscount,
                    "sale discount of " + saleDiscount + " is above "
                            + maxPct.stripTrailingZeros().toPlainString() + " %"));
        var shares = spread(
                saleDiscount,
                drafts.stream()
                        .map(d -> ((BigDecimal) d[15]).subtract((BigDecimal) d[14]))
                        .toList());

        var inputs = new ArrayList<TaxService.LineInput>();
        var amounts = new ArrayList<BigDecimal>();
        for (int i = 0; i < drafts.size(); i++) {
            var d = drafts.get(i);
            BigDecimal amount =
                    ((BigDecimal) d[15]).subtract((BigDecimal) d[14]).subtract(shares.get(i));
            amounts.add(amount);
            inputs.add(new TaxService.LineInput(
                    (Integer) d[0], (String) d[2], BigDecimal.ONE, amount, null, (String) d[16]));
        }
        var result = taxes.calculate(
                a,
                new TaxService.Document(
                        "OUTPUT", date, customer == null ? null : str(customer, "id"), inclusive, List.copyOf(inputs)));
        var byNo = new HashMap<Integer, TaxService.LineTax>();
        for (var lt : result.lines()) byNo.put(lt.lineNo(), lt);
        var lines = new ArrayList<PricedLine>();
        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal discounts = saleDiscount;
        for (int i = 0; i < drafts.size(); i++) {
            var d = drafts.get(i);
            var lt = byNo.get((Integer) d[0]);
            subtotal = subtotal.add((BigDecimal) d[15]);
            discounts = discounts.add((BigDecimal) d[14]);
            lines.add(new PricedLine(
                    (Integer) d[0],
                    (String) d[1],
                    (String) d[2],
                    (String) d[3],
                    (String) d[4],
                    (String) d[5],
                    (String) d[6],
                    (String) d[7],
                    (BigDecimal) d[8],
                    (BigDecimal) d[9],
                    (BigDecimal) d[10],
                    (BigDecimal) d[11],
                    (BigDecimal) d[12],
                    (String) d[13],
                    (BigDecimal) d[14],
                    shares.get(i),
                    amounts.get(i),
                    round2(lt.base()),
                    round2(lt.tax()),
                    round2(lt.gross()),
                    lt.taxCodeId(),
                    lt.code(),
                    (String) d[17],
                    (Markdowns.Applied) d[18]));
        }
        BigDecimal net = BigDecimal.ZERO;
        BigDecimal tax = BigDecimal.ZERO;
        for (var l : lines) {
            net = net.add(l.net());
            tax = tax.add(l.tax());
        }
        return new Priced(customer, inclusive, lines, subtotal, discounts, net, tax, net.add(tax), overrides, result);
    }

    /** V128: records the markdowns of a completed sale's lines (one row per line that had one). */
    void recordMarkdowns(Actor a, String saleId, Priced priced) {
        markdowns.record(
                a.tenant(),
                saleId,
                priced.lines().stream()
                        .map(PricedLine::markdown)
                        .filter(m -> m != null)
                        .toList());
    }

    /** {@code total} spread over {@code weights} in proportion, cumulatively rounded to the cent (shares sum to it). */
    static List<BigDecimal> spread(BigDecimal total, List<BigDecimal> weights) {
        var out = new ArrayList<BigDecimal>();
        BigDecimal sum = BigDecimal.ZERO;
        for (var w : weights) sum = sum.add(w);
        if (total.signum() == 0 || sum.signum() == 0) {
            for (int i = 0; i < weights.size(); i++) out.add(BigDecimal.ZERO.setScale(2));
            return out;
        }
        BigDecimal cumulative = BigDecimal.ZERO;
        BigDecimal given = BigDecimal.ZERO;
        for (var w : weights) {
            cumulative = cumulative.add(w);
            BigDecimal target = total.multiply(cumulative).divide(sum, 2, RoundingMode.HALF_UP);
            out.add(target.subtract(given));
            given = target;
        }
        return out;
    }
}
