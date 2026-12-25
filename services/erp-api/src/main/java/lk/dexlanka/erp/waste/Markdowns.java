package lk.dexlanka.erp.waste;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.traceability.RecallHolds;
import org.springframework.stereotype.Component;

/**
 * V128: markdowns at the till. The owner's rules give a till line its discount automatically, shown on the line
 * ("Evening markdown −30%"):
 *
 * <ul>
 *   <li>EVENING: inside the rule's time window of the day, every unit of the product (a product's own rule beats its
 *       category's, the nearest category beats its parents);
 *   <li>DAY_OLD: the units the leftovers screen carried over at a markdown, at the percentage chosen then (within the
 *       rule's window when it has one). The till issues stock first-expiry-first, so the carried-over lots are the
 *       first sold; a unit both day-old and in an evening window gets the larger percentage, never both.
 * </ul>
 *
 * The markdown is the owner's discount: it never needs a supervisor, and the cashier's own discount on top is held to
 * the register's limit of what is left. An offline till (V123) folds the same markdown into the line's discount
 * amount; importing it, the server computes the markdown the line could have had at the sale's time as an allowance
 * (day-old units: every unit carried into that day) instead of applying it again.
 */
@Component
public class Markdowns {
    static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static volatile Clock clock = Clock.system(Store.BUSINESS_ZONE);

    private final Store s;

    Markdowns(Store s) {
        this.s = s;
    }

    /** Tests move the till's clock into or out of an evening window; null restores the system clock. */
    public static void clock(Clock c) {
        clock = c == null ? Clock.system(Store.BUSINESS_ZONE) : c;
    }

    /** The moment a live till prices at: the shift's business date and the time now (Asia/Colombo). */
    public static LocalDateTime at(LocalDate businessDate) {
        return businessDate.atTime(LocalTime.now(clock).withNano(0));
    }

    /** The time of day now at the shop (the suggestions' clock). */
    static LocalTime now() {
        return LocalTime.now(clock);
    }

    /** One item line of a cart: its number, item, base quantity and amount before discounts. */
    public record Line(int lineNo, String itemId, BigDecimal baseQuantity, BigDecimal gross) {}

    /** The markdown of one line. */
    public record Applied(
            int lineNo,
            String itemId,
            String eveningRuleId,
            BigDecimal eveningPct,
            BigDecimal eveningQuantity,
            String dayOldRuleId,
            BigDecimal dayOldPct,
            BigDecimal dayOldQuantity,
            BigDecimal amount,
            String label) {
        public String kind() {
            boolean evening = eveningQuantity.signum() > 0;
            boolean dayOld = dayOldQuantity.signum() > 0;
            return evening && dayOld ? "BOTH" : dayOld ? "DAY_OLD" : "EVENING";
        }

        /** The same markdown for a smaller amount (an offline till that gave less than it could have). */
        public Applied withAmount(BigDecimal smaller) {
            return new Applied(
                    lineNo,
                    itemId,
                    eveningRuleId,
                    eveningPct,
                    eveningQuantity,
                    dayOldRuleId,
                    dayOldPct,
                    dayOldQuantity,
                    smaller,
                    label);
        }

        public Map<String, Object> toMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("label", label);
            m.put("kind", kind());
            m.put("amount", amount);
            m.put("evening_quantity", eveningQuantity);
            m.put("evening_pct", eveningPct);
            m.put("day_old_quantity", dayOldQuantity);
            m.put("day_old_pct", dayOldPct);
            return m;
        }
    }

    record Rule(
            String id,
            String name,
            String kind,
            String itemId,
            String categoryId,
            BigDecimal percent,
            LocalTime startsAt,
            LocalTime endsAt,
            Integer extraDays,
            boolean active) {
        boolean inWindow(LocalTime t) {
            return startsAt == null || (!t.isBefore(startsAt) && (endsAt == null || t.isBefore(endsAt)));
        }
    }

    /** Every rule of the workspace (inactive ones too: carried-over stock keeps the markdown it was given). */
    Map<String, Rule> rules(String tenant) {
        var out = new LinkedHashMap<String, Rule>();
        for (var r : s.list("SELECT * FROM markdown_rules WHERE tenant_id=? ORDER BY name,id", tenant))
            out.put(
                    str(r, "id"),
                    new Rule(
                            str(r, "id"),
                            str(r, "name"),
                            str(r, "kind"),
                            (String) r.get("item_id"),
                            (String) r.get("category_id"),
                            dec(r.get("percent")),
                            time(r.get("starts_at")),
                            time(r.get("ends_at")),
                            r.get("extra_days") == null ? null : ((Number) r.get("extra_days")).intValue(),
                            Boolean.TRUE.equals(r.get("active"))));
        return out;
    }

    static LocalTime time(Object v) {
        if (v == null) return null;
        if (v instanceof java.sql.Time t) return t.toLocalTime();
        if (v instanceof LocalTime t) return t;
        return LocalTime.parse(v.toString());
    }

    /** Each item's category chain, nearest first. */
    Map<String, List<String>> categories(String tenant, Collection<String> items) {
        var out = new HashMap<String, List<String>>();
        if (items.isEmpty()) return out;
        var parents = new HashMap<String, String>();
        for (var c : s.list("SELECT id,parent_id FROM item_categories WHERE tenant_id=?", tenant))
            parents.put(str(c, "id"), (String) c.get("parent_id"));
        for (var i : s.list(
                "SELECT id,category_id FROM items WHERE tenant_id=? AND id=ANY(string_to_array(?,','))",
                tenant,
                String.join(",", items))) {
            var chain = new ArrayList<String>();
            String c = (String) i.get("category_id");
            while (c != null && !chain.contains(c) && chain.size() < 20) {
                chain.add(c);
                c = parents.get(c);
            }
            out.put(str(i, "id"), chain);
        }
        return out;
    }

    /** The rule of {@code kind} that covers the item: its own, else its nearest category's; active rules only. */
    static Rule match(Map<String, Rule> rules, String kind, String item, List<String> chain) {
        Rule best = null;
        int rank = Integer.MAX_VALUE;
        for (var r : rules.values()) {
            if (!r.active() || !r.kind().equals(kind)) continue;
            int at;
            if (item.equals(r.itemId())) at = -1;
            else if (r.categoryId() != null && chain.contains(r.categoryId())) at = chain.indexOf(r.categoryId());
            else continue;
            if (at < rank) {
                rank = at;
                best = r;
            }
        }
        return best;
    }

    /** Day-old units of an item at the warehouse on a date, with the percentage and rule they were carried at. */
    record DayOld(BigDecimal quantity, BigDecimal percent, String ruleId) {}

    /**
     * Day-old units per item: live, what is left in the carried-over lots (free stock, sellable that day); as an
     * allowance (an offline import), every unit carried into the day.
     */
    Map<String, DayOld> dayOld(String tenant, String warehouse, LocalDate date, Collection<String> items, boolean all) {
        var out = new HashMap<String, DayOld>();
        if (items.isEmpty() || warehouse == null) return out;
        String ids = String.join(",", items);
        var rows = all
                ? s.list("""
                        SELECT wl.item_id,SUM(wl.quantity) AS q,MAX(wl.markdown_pct) AS pct,
                               (array_agg(wl.rule_id ORDER BY wl.markdown_pct DESC,wl.rule_id))[1] AS rule_id
                        FROM waste_record_lines wl
                        JOIN waste_records w ON w.tenant_id=wl.tenant_id AND in_company(w.company_id) AND w.id=wl.record_id
                        WHERE wl.tenant_id=? AND in_company(wl.company_id) AND wl.action='MARKDOWN' AND w.warehouse_id=?
                          AND w.business_date<=? AND wl.sellable_until>=? AND wl.item_id=ANY(string_to_array(?,','))
                        GROUP BY wl.item_id""", tenant, warehouse, date, date, ids)
                : s.list(
                        """
                        SELECT wl.item_id,SUM(b.quantity-b.reserved) AS q,MAX(wl.markdown_pct) AS pct,
                               (array_agg(wl.rule_id ORDER BY wl.markdown_pct DESC,wl.rule_id))[1] AS rule_id
                        FROM waste_record_lines wl
                        JOIN lots l ON l.tenant_id=wl.tenant_id AND in_company(l.company_id) AND l.id=wl.lot_id
                        JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                        WHERE wl.tenant_id=? AND in_company(wl.company_id) AND wl.action='MARKDOWN' AND l.warehouse_id=?
                          AND l.status='RELEASED' AND wl.sellable_until>=? AND COALESCE(l.expiry_date,wl.sellable_until)>=?
                          AND b.quantity-b.reserved>0 AND wl.item_id=ANY(string_to_array(?,',')) AND""" + " " + RecallHolds.free("l") + " GROUP BY wl.item_id", tenant, warehouse, date, date, ids);
        for (var r : rows)
            if (dec(r.get("q")).signum() > 0)
                out.put(str(r, "item_id"), new DayOld(dec(r.get("q")), dec(r.get("pct")), str(r, "rule_id")));
        return out;
    }

    /** Prices markdowns for one cart, line by line in cart order (day-old units go to the first lines of an item). */
    public final class Session {
        private final Map<String, Rule> rules;
        private final Map<String, List<String>> chains;
        private final Map<String, BigDecimal> dayOldLeft = new HashMap<>();
        private final Map<String, DayOld> dayOld;
        private final LocalTime time;

        private Session(
                String tenant, String warehouse, LocalDateTime at, Collection<String> items, boolean allowance) {
            this.rules = rules(tenant);
            this.time = at.toLocalTime();
            if (rules.isEmpty()) {
                this.chains = Map.of();
                this.dayOld = Map.of();
                return;
            }
            this.chains = categories(tenant, items);
            this.dayOld = dayOld(tenant, warehouse, at.toLocalDate(), items, allowance);
            dayOld.forEach((k, v) -> dayOldLeft.put(k, v.quantity()));
        }

        /** The line's markdown, or null. */
        public Applied apply(Line l) {
            if (rules.isEmpty()
                    || l.itemId() == null
                    || l.baseQuantity().signum() <= 0
                    || l.gross().signum() <= 0) return null;
            var chain = chains.getOrDefault(l.itemId(), List.of());
            Rule evening = match(rules, "EVENING", l.itemId(), chain);
            if (evening != null && !evening.inWindow(time)) evening = null;
            BigDecimal dayOldQty = BigDecimal.ZERO;
            BigDecimal dayOldPct = null;
            String dayOldRule = null;
            var d = dayOld.get(l.itemId());
            if (d != null) {
                Rule r = rules.get(d.ruleId());
                if (r == null || r.inWindow(time)) {
                    BigDecimal left = dayOldLeft.getOrDefault(l.itemId(), BigDecimal.ZERO);
                    dayOldQty = left.min(l.baseQuantity()).max(BigDecimal.ZERO);
                    dayOldLeft.put(l.itemId(), left.subtract(dayOldQty));
                    dayOldPct = evening == null ? d.percent() : d.percent().max(evening.percent());
                    dayOldRule = d.ruleId();
                }
            }
            BigDecimal eveningQty =
                    evening == null ? BigDecimal.ZERO : l.baseQuantity().subtract(dayOldQty);
            if (dayOldQty.signum() <= 0 && eveningQty.signum() <= 0) return null;
            BigDecimal weighted = BigDecimal.ZERO;
            if (dayOldQty.signum() > 0) weighted = weighted.add(dayOldQty.multiply(dayOldPct));
            if (eveningQty.signum() > 0) weighted = weighted.add(eveningQty.multiply(evening.percent()));
            BigDecimal amount = l.gross()
                    .multiply(weighted)
                    .divide(l.baseQuantity().multiply(HUNDRED), 2, RoundingMode.HALF_UP)
                    .min(l.gross());
            if (amount.signum() <= 0) return null;
            var label = new ArrayList<String>();
            boolean both = dayOldQty.signum() > 0 && eveningQty.signum() > 0;
            boolean part = both || dayOldQty.compareTo(l.baseQuantity()) < 0;
            if (dayOldQty.signum() > 0)
                label.add("Day-old −" + pct(dayOldPct) + "%" + (part ? " ×" + qty(dayOldQty) : ""));
            if (eveningQty.signum() > 0)
                label.add(evening.name() + " −" + pct(evening.percent()) + "%" + (both ? " ×" + qty(eveningQty) : ""));
            return new Applied(
                    l.lineNo(),
                    l.itemId(),
                    eveningQty.signum() > 0 ? evening.id() : null,
                    eveningQty.signum() > 0 ? evening.percent() : null,
                    eveningQty.max(BigDecimal.ZERO),
                    dayOldQty.signum() > 0 ? dayOldRule : null,
                    dayOldQty.signum() > 0 ? dayOldPct : null,
                    dayOldQty,
                    amount,
                    String.join(" · ", label));
        }
    }

    /**
     * A pricing session for one cart at the register's warehouse and moment; {@code allowance} for an offline sale
     * being imported (see the class comment).
     */
    public Session session(
            String tenant, String warehouse, LocalDateTime at, Collection<String> items, boolean allowance) {
        return new Session(tenant, warehouse, at, items, allowance);
    }

    /** Records the markdowns a completed till sale gave (the waste report's markdown figures). */
    public void record(String tenant, String saleId, List<Applied> applied) {
        for (var m : applied) {
            if (m == null || m.amount().signum() <= 0) continue;
            s.db().update(
                            """
                            INSERT INTO pos_markdown_lines(tenant_id,sale_id,line_no,item_id,kind,evening_rule_id,day_old_rule_id,
                                label,evening_quantity,day_old_quantity,discount_amount)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
                            tenant,
                            saleId,
                            m.lineNo(),
                            m.itemId(),
                            m.kind(),
                            m.eveningRuleId(),
                            m.dayOldRuleId(),
                            m.label().length() > 120 ? m.label().substring(0, 120) : m.label(),
                            m.eveningQuantity(),
                            m.dayOldQuantity(),
                            m.amount());
        }
    }

    /**
     * The markdowns of an offline pack (V123): per item of the pack, its evening rule and its day-old units left now
     * (the till counts them down as it sells), so the till applies the same markdowns while offline.
     */
    public Map<String, Object> pack(String tenant, String warehouse, LocalDate date, String[] itemIds) {
        var out = new LinkedHashMap<String, Object>();
        var evening = new ArrayList<Map<String, Object>>();
        var dayOldOut = new ArrayList<Map<String, Object>>();
        out.put("evening", evening);
        out.put("day_old", dayOldOut);
        var rules = rules(tenant);
        if (rules.isEmpty() || itemIds.length == 0) return out;
        var items = List.of(itemIds);
        var chains = categories(tenant, items);
        // The base unit of each item: the offline till marks down only lines sold in it (it has no unit factors).
        var uom = new HashMap<String, Object>();
        for (var r : s.list(
                "SELECT id,uom FROM items WHERE tenant_id=? AND id=ANY(string_to_array(?,','))",
                tenant,
                String.join(",", items))) uom.put(str(r, "id"), r.get("uom"));
        for (String item : items) {
            var r = match(rules, "EVENING", item, chains.getOrDefault(item, List.of()));
            if (r == null) continue;
            var m = new LinkedHashMap<String, Object>();
            m.put("item_id", item);
            m.put("uom", uom.get(item));
            m.put("rule_id", r.id());
            m.put("name", r.name());
            m.put("percent", r.percent());
            m.put("starts_at", r.startsAt() == null ? null : r.startsAt().toString());
            m.put("ends_at", r.endsAt() == null ? null : r.endsAt().toString());
            evening.add(m);
        }
        dayOld(tenant, warehouse, date, items, false).forEach((item, d) -> {
            var r = rules.get(d.ruleId());
            var m = new LinkedHashMap<String, Object>();
            m.put("item_id", item);
            m.put("uom", uom.get(item));
            m.put("rule_id", d.ruleId());
            m.put("percent", d.percent());
            m.put("quantity", d.quantity());
            m.put(
                    "starts_at",
                    r == null || r.startsAt() == null ? null : r.startsAt().toString());
            m.put("ends_at", r == null || r.endsAt() == null ? null : r.endsAt().toString());
            dayOldOut.add(m);
        });
        dayOldOut.sort((x, y) -> str(x, "item_id").compareTo(str(y, "item_id")));
        return out;
    }

    static String pct(BigDecimal p) {
        return p.stripTrailingZeros().toPlainString();
    }

    static String qty(BigDecimal q) {
        return q.stripTrailingZeros().toPlainString();
    }
}
