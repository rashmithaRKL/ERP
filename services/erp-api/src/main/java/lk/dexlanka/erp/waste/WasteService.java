package lk.dexlanka.erp.waste;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.money;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.traceability.RecallHolds;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V128 commands: the day's leftovers (waste at lot cost, day-old markdowns, still-good corrections), a paper waste
 * book's history, markdown rules and the waste settings.
 *
 * <p>Waste posts like a stock adjustment, through the same stock ledger (reason {@code WASTE}, issued at the lot
 * balance's average cost) and one balanced journal per inventory account: Dr {@code WASTE_EXPENSE} (Waste and
 * shrinkage) / Cr {@code FG_INVENTORY} or {@code RAW_INVENTORY}. A carry-over moves the lot's expiry date, once per lot.
 */
@Service
public class WasteService {
    static final String WASTE_ACCOUNT = "WASTE_EXPENSE";

    private final Store s;
    private final WasteSettings settings;
    private final WasteQuery query;
    private final Markdowns markdowns;
    private final ExpiryWatch expiry;

    WasteService(Store s, WasteSettings settings, WasteQuery query, Markdowns markdowns, ExpiryWatch expiry) {
        this.s = s;
        this.settings = settings;
        this.query = query;
        this.markdowns = markdowns;
        this.expiry = expiry;
    }

    static String inventoryAccount(Object itemType) {
        return "FINISHED_GOOD".equals(itemType) ? "FG_INVENTORY" : "RAW_INVENTORY";
    }

    // ------------------------------------------------------------------ leftovers

    /**
     * Records the leftovers of a business day (today or up to a week back) at the shop. Per lot: any WASTE lines (each
     * with its reason, together at most the lot's free stock), then at most one carry-over (MARKDOWN at the product's
     * day-old rule, or KEEP for one more day at full price) of exactly what is left. A carry-over needs a lot whose last
     * sellable day has come, that was never carried over, and a new last day not before today.
     */
    @Transactional
    public Map<String, Object> leftovers(Actor a, WasteCommands.Leftovers c, String key) {
        a.allow(WasteQuery.SHOP);
        return s.once(a, key, "waste-leftovers", c, () -> {
            s.openPeriod(a);
            LocalDate today = Store.today();
            LocalDate date = WasteQuery.date(c.date(), today);
            require(
                    !date.isAfter(today) && !date.isBefore(today.minusDays(7)),
                    "Record the leftovers of today or of the last 7 days");
            String warehouse = query.warehouse(a, c.warehouseId());
            require(warehouse != null, "Choose the shop whose leftovers these are");
            var rules = markdowns.rules(a.tenant());

            // Lots in request order, each with its lines.
            var byLot = new LinkedHashMap<String, List<WasteCommands.LeftoverLine>>();
            for (var l : c.lines())
                byLot.computeIfAbsent(l.lotId(), k -> new ArrayList<>()).add(l);
            var chains = new LinkedHashMap<String, List<String>>();
            var lots = new LinkedHashMap<String, Map<String, Object>>();
            for (String lotId : byLot.keySet()) {
                var lot = lot(a, lotId);
                require(warehouse.equals(lot.get("warehouse_id")), "Lot " + lot.get("number") + " is not in this shop");
                require("RELEASED".equals(lot.get("status")), "Lot " + lot.get("number") + " is not released stock");
                require(Boolean.TRUE.equals(lot.get("free")), "Lot " + lot.get("number") + " is on a recall hold");
                lots.put(lotId, lot);
            }
            chains.putAll(markdowns.categories(
                    a.tenant(),
                    lots.values().stream()
                            .map(l -> str(l, "item_id"))
                            .distinct()
                            .toList()));

            String recordId = id();
            String number = s.number(a, "WS");
            s.db().update(
                            "INSERT INTO waste_records(id,tenant_id,number,kind,business_date,warehouse_id,notes,recorded_by) VALUES(?,?,?,'LEFTOVERS',?,?,?,?)",
                            recordId,
                            a.tenant(),
                            number,
                            date,
                            warehouse,
                            c.notes() == null ? "" : c.notes().strip(),
                            a.id());
            int lineNo = 0;
            BigDecimal wasteQty = BigDecimal.ZERO;
            BigDecimal markdownQty = BigDecimal.ZERO;
            BigDecimal keptQty = BigDecimal.ZERO;
            var accounts = new TreeMap<String, BigDecimal>();
            for (var e : byLot.entrySet()) {
                var lot = lots.get(e.getKey());
                String label = "Lot " + lot.get("number") + " (" + lot.get("name") + ")";
                BigDecimal free = dec(lot.get("quantity")).subtract(dec(lot.get("reserved")));
                BigDecimal wasted = BigDecimal.ZERO;
                WasteCommands.LeftoverLine carry = null;
                for (var l : e.getValue()) {
                    s.quantity(str(lot, "uom"), l.quantity());
                    if (l.action().equals("WASTE")) {
                        require(l.reason() != null, label + ": choose why it is wasted");
                        wasted = wasted.add(l.quantity());
                    } else {
                        require(l.reason() == null, label + ": a reason is only for waste");
                        require(carry == null, label + ": carry a lot over once (a markdown or keep)");
                        carry = l;
                    }
                }
                require(wasted.compareTo(free) <= 0, label + ": only " + Markdowns.qty(free) + " are free to waste");
                if (carry != null)
                    require(
                            carry.quantity().compareTo(free.subtract(wasted)) == 0,
                            label + ": a " + carry.action().toLowerCase() + " carries over the whole rest of the lot ("
                                    + Markdowns.qty(free.subtract(wasted)) + ")");

                for (var l : e.getValue()) {
                    if (!l.action().equals("WASTE")) continue;
                    lineNo++;
                    BigDecimal value = s.ledger(a, e.getKey(), l.quantity().negate(), number, "WASTE")
                            .negate();
                    accounts.merge(inventoryAccount(lot.get("type")), value, BigDecimal::add);
                    s.db().update(
                                    """
                                    INSERT INTO waste_record_lines(tenant_id,record_id,line_no,item_id,lot_id,action,reason,quantity,
                                        unit_cost,value,last_day)
                                    VALUES(?,?,?,?,?,'WASTE',?,?,?,?,?)""",
                                    a.tenant(),
                                    recordId,
                                    lineNo,
                                    lot.get("item_id"),
                                    e.getKey(),
                                    l.reason(),
                                    l.quantity(),
                                    value.divide(l.quantity(), 6, RoundingMode.HALF_UP),
                                    value,
                                    lot.get("last_day"));
                    wasteQty = wasteQty.add(l.quantity());
                }
                if (carry == null) continue;
                require(lot.get("carried") == null, label + " was already carried over once");
                require(lot.get("last_day") != null, label + " has no expiry date or shelf life to extend");
                LocalDate last = ((java.sql.Date) lot.get("last_day")).toLocalDate();
                require(!last.isAfter(date), label + " can still be sold after " + date + " (until " + last + ")");
                LocalDate until;
                Markdowns.Rule rule = null;
                if (carry.action().equals("MARKDOWN")) {
                    rule = Markdowns.match(
                            rules, "DAY_OLD", str(lot, "item_id"), chains.getOrDefault(str(lot, "item_id"), List.of()));
                    require(rule != null, label + ": " + lot.get("name") + " has no day-old markdown rule");
                    until = last.plusDays(rule.extraDays());
                    require(
                            !until.isBefore(today),
                            label + " is past its shelf life even with " + rule.extraDays() + " day-old "
                                    + (rule.extraDays() == 1 ? "day" : "days"));
                    markdownQty = markdownQty.add(carry.quantity());
                } else {
                    until = (last.isAfter(date) ? last : date).plusDays(1);
                    require(!until.isBefore(today), label + " is too old to keep for another day");
                    keptQty = keptQty.add(carry.quantity());
                }
                lineNo++;
                s.db().update(
                                """
                                INSERT INTO waste_record_lines(tenant_id,record_id,line_no,item_id,lot_id,action,quantity,unit_cost,
                                    value,rule_id,markdown_pct,last_day,sellable_until)
                                VALUES(?,?,?,?,?,?,?,0,0,?,?,?,?)""",
                                a.tenant(),
                                recordId,
                                lineNo,
                                lot.get("item_id"),
                                e.getKey(),
                                carry.action(),
                                carry.quantity(),
                                rule == null ? null : rule.id(),
                                rule == null ? null : rule.percent(),
                                last,
                                until);
                s.db().update(
                                "UPDATE lots l SET expiry_date=? WHERE l.tenant_id=? AND in_company(l.company_id) AND l.id=?",
                                until,
                                a.tenant(),
                                e.getKey());
            }
            BigDecimal wasteValue = BigDecimal.ZERO;
            for (var acc : accounts.entrySet()) {
                s.journal(
                        a, number, "Waste · leftovers of " + date, WASTE_ACCOUNT, acc.getKey(), money(acc.getValue()));
                wasteValue = wasteValue.add(acc.getValue());
            }
            s.db().update("""
                            UPDATE waste_records w SET waste_quantity=?,waste_value=?,markdown_quantity=?,kept_quantity=?
                            WHERE w.tenant_id=? AND in_company(w.company_id) AND w.id=?""", wasteQty, wasteValue, markdownQty, keptQty, a.tenant(), recordId);
            s.audit(
                    a,
                    "WASTE_RECORDED",
                    number,
                    "Leftovers of " + date + ": " + Markdowns.qty(wasteQty) + " wasted (Rs "
                            + money(wasteValue)
                                    .setScale(2, RoundingMode.HALF_UP)
                                    .toPlainString() + "), "
                            + Markdowns.qty(markdownQty) + " marked down, " + Markdowns.qty(keptQty) + " kept",
                    "WASTE_RECORD",
                    recordId);
            return query.record(a.tenant(), recordId);
        });
    }

    /** A lot of the actor's company with its free stock, recall state, last sellable day and carry-over. */
    private Map<String, Object> lot(Actor a, String lotId) {
        return s.one("""
                SELECT l.id,l.number,l.item_id,l.warehouse_id,l.status,l.expiry_date,i.type,i.name,i.sku,i.uom,
                       b.quantity,b.reserved,""" + RecallHolds.free("l") + """
                         AS free,
                       CASE WHEN l.expiry_date IS NOT NULL OR r.shelf_life_days IS NOT NULL THEN
                         COALESCE(l.expiry_date,(l.created_at AT TIME ZONE 'Asia/Colombo')::date+GREATEST(r.shelf_life_days-1,0))
                       END AS last_day,
                       (SELECT co.action FROM waste_record_lines co WHERE co.tenant_id=l.tenant_id AND in_company(co.company_id)
                          AND co.lot_id=l.id AND co.action IN ('MARKDOWN','KEEP') LIMIT 1) AS carried
                FROM lots l
                JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                LEFT JOIN bake_recipes r ON r.tenant_id=l.tenant_id AND r.item_id=l.item_id AND r.active
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.id=?""", a.tenant(), lotId);
    }

    // ------------------------------------------------------------------ history

    /**
     * Imports a paper waste book (ADMIN): one IMPORTED record per day, valued at each line's unit cost (else the item's
     * latest lot cost). No stock or ledger moves: the goods left long ago.
     */
    @Transactional
    public Map<String, Object> history(Actor a, WasteCommands.History c, String key) {
        a.allow();
        return s.once(a, key, "waste-history", c, () -> {
            String warehouse = query.warehouse(a, c.warehouseId());
            require(warehouse != null, "Choose the shop the waste book belongs to");
            LocalDate today = Store.today();
            var byDay = new TreeMap<LocalDate, List<WasteCommands.HistoryLine>>();
            for (var l : c.lines()) {
                LocalDate d = WasteQuery.date(l.date(), today);
                require(
                        !d.isAfter(today) && !d.isBefore(today.minusDays(400)),
                        "Waste book dates go back up to 400 days");
                byDay.computeIfAbsent(d, k -> new ArrayList<>()).add(l);
            }
            var costs = new LinkedHashMap<String, BigDecimal>();
            var numbers = new ArrayList<String>();
            BigDecimal total = BigDecimal.ZERO;
            for (var e : byDay.entrySet()) {
                String recordId = id();
                String number = s.number(a, "WSH");
                s.db().update(
                                "INSERT INTO waste_records(id,tenant_id,number,kind,business_date,warehouse_id,notes,recorded_by) VALUES(?,?,?,'IMPORTED',?,?,?,?)",
                                recordId,
                                a.tenant(),
                                number,
                                e.getKey(),
                                warehouse,
                                c.notes() == null
                                        ? "Imported waste book"
                                        : c.notes().strip(),
                                a.id());
                int no = 0;
                BigDecimal qty = BigDecimal.ZERO;
                BigDecimal value = BigDecimal.ZERO;
                for (var l : e.getValue()) {
                    var item = s.one("SELECT id,uom FROM items WHERE tenant_id=? AND id=?", a.tenant(), l.itemId());
                    s.quantity(str(item, "uom"), l.quantity());
                    BigDecimal unit = l.unitCost() != null
                            ? l.unitCost()
                            : costs.computeIfAbsent(l.itemId(), k -> latestCost(a, k));
                    BigDecimal v = l.quantity().multiply(unit).setScale(2, RoundingMode.HALF_UP);
                    s.db().update("""
                                    INSERT INTO waste_record_lines(tenant_id,record_id,line_no,item_id,action,reason,quantity,unit_cost,value)
                                    VALUES(?,?,?,?,'WASTE',?,?,?,?)""", a.tenant(), recordId, ++no, l.itemId(), l.reason(), l.quantity(), unit, v);
                    qty = qty.add(l.quantity());
                    value = value.add(v);
                }
                s.db().update(
                                "UPDATE waste_records w SET waste_quantity=?,waste_value=? WHERE w.tenant_id=? AND in_company(w.company_id) AND w.id=?",
                                qty,
                                value,
                                a.tenant(),
                                recordId);
                numbers.add(number);
                total = total.add(value);
            }
            s.audit(
                    a,
                    "WASTE_HISTORY_IMPORTED",
                    numbers.getFirst(),
                    "Waste book imported: " + c.lines().size() + " lines over " + byDay.size() + " days, Rs "
                            + total.setScale(2, RoundingMode.HALF_UP).toPlainString());
            var out = new LinkedHashMap<String, Object>();
            out.put("records", numbers);
            out.put("days", byDay.size());
            out.put("lines", c.lines().size());
            out.put("value", total.setScale(2, RoundingMode.HALF_UP));
            return out;
        });
    }

    private BigDecimal latestCost(Actor a, String item) {
        var rows = s.list(
                "SELECT l.unit_cost FROM lots l WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=? ORDER BY l.created_at DESC,l.id DESC LIMIT 1",
                a.tenant(),
                item);
        return rows.isEmpty() ? BigDecimal.ZERO : dec(rows.getFirst().get("unit_cost"));
    }

    // ------------------------------------------------------------------ markdown rules

    /** A new markdown rule (ADMIN). */
    @Transactional
    public Map<String, Object> createRule(Actor a, WasteCommands.Rule c, String key) {
        a.allow();
        return s.once(a, key, "markdown-rule-create", c, () -> {
            require(c.version() == null, "A new rule has no version");
            String ruleId = id();
            check(a, c, ruleId);
            s.db().update(
                            """
                            INSERT INTO markdown_rules(id,tenant_id,name,kind,item_id,category_id,percent,starts_at,ends_at,extra_days,
                                active,created_by,updated_by)
                            VALUES(?,?,?,?,?,?,?,?::time,?::time,?,?,?,?)""",
                            ruleId,
                            a.tenant(),
                            c.name().strip(),
                            c.kind(),
                            blank(c.itemId()),
                            blank(c.categoryId()),
                            c.percent(),
                            blank(c.startsAt()),
                            blank(c.endsAt()),
                            c.extraDays(),
                            c.active(),
                            a.id(),
                            a.id());
            s.audit(a, "MARKDOWN_RULE_SAVED", c.name().strip(), describe(a, c), "MARKDOWN_RULE", ruleId);
            return rule(a, ruleId);
        });
    }

    /** Changes a markdown rule (ADMIN); {@code version} must be the current one. */
    @Transactional
    public Map<String, Object> updateRule(Actor a, String ruleId, WasteCommands.Rule c, String key) {
        a.allow();
        return s.once(a, key, "markdown-rule-update:" + ruleId, c, () -> {
            var current =
                    s.one("SELECT * FROM markdown_rules WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), ruleId);
            require(c.version() != null, "Give the version of the rule you are changing");
            require(
                    c.version() == ((Number) current.get("version")).intValue(),
                    "The rule was changed by someone else; reload it");
            require(c.kind().equals(current.get("kind")), "A rule keeps its kind; add a new rule instead");
            check(a, c, ruleId);
            s.db().update(
                            """
                            UPDATE markdown_rules SET name=?,item_id=?,category_id=?,percent=?,starts_at=?::time,ends_at=?::time,
                                extra_days=?,active=?,version=version+1,updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND id=?""",
                            c.name().strip(),
                            blank(c.itemId()),
                            blank(c.categoryId()),
                            c.percent(),
                            blank(c.startsAt()),
                            blank(c.endsAt()),
                            c.extraDays(),
                            c.active(),
                            a.id(),
                            a.tenant(),
                            ruleId);
            s.audit(
                    a,
                    "MARKDOWN_RULE_SAVED",
                    c.name().strip(),
                    (c.active() ? "" : "Switched off: ") + describe(a, c),
                    "MARKDOWN_RULE",
                    ruleId);
            return rule(a, ruleId);
        });
    }

    private void check(Actor a, WasteCommands.Rule c, String ruleId) {
        String item = blank(c.itemId());
        String category = blank(c.categoryId());
        require((item == null) != (category == null), "A markdown covers one product or one category");
        if (item != null) s.one("SELECT id FROM items WHERE tenant_id=? AND id=?", a.tenant(), item);
        if (category != null) s.one("SELECT id FROM item_categories WHERE tenant_id=? AND id=?", a.tenant(), category);
        if (c.kind().equals("EVENING")) {
            require(blank(c.startsAt()) != null, "An evening markdown needs the time it starts");
            require(c.extraDays() == null, "Only a day-old markdown adds days");
        } else require(c.extraDays() != null, "A day-old markdown says how many more days the stock sells (1 to 3)");
        require(blank(c.endsAt()) == null || blank(c.startsAt()) != null, "Give the start time before the end time");
        if (blank(c.endsAt()) != null)
            require(
                    LocalTime.parse(c.endsAt()).isAfter(LocalTime.parse(c.startsAt())),
                    "The markdown must end after it starts");
        if (Boolean.TRUE.equals(c.active())) {
            var other = s.list(
                    "SELECT name FROM markdown_rules WHERE tenant_id=? AND active AND kind=? AND id<>? AND COALESCE(item_id,category_id)=?",
                    a.tenant(),
                    c.kind(),
                    ruleId,
                    item != null ? item : category);
            require(
                    other.isEmpty(),
                    "\"" + (other.isEmpty() ? "" : other.getFirst().get("name"))
                            + "\" already marks this down; switch it off first");
        }
    }

    private String describe(Actor a, WasteCommands.Rule c) {
        String target = blank(c.itemId()) != null
                ? str(s.one("SELECT name FROM items WHERE tenant_id=? AND id=?", a.tenant(), c.itemId()), "name")
                : str(
                        s.one(
                                "SELECT name FROM item_categories WHERE tenant_id=? AND id=?",
                                a.tenant(),
                                c.categoryId()),
                        "name");
        String window = blank(c.startsAt()) == null
                ? ""
                : " from " + c.startsAt() + (blank(c.endsAt()) == null ? "" : " to " + c.endsAt());
        return c.name().strip() + " −" + Markdowns.pct(c.percent()) + "% on " + target + window
                + (c.extraDays() == null
                        ? ""
                        : ", " + c.extraDays() + " extra " + (c.extraDays() == 1 ? "day" : "days"));
    }

    private Map<String, Object> rule(Actor a, String ruleId) {
        return query.rule(a.tenant(), ruleId);
    }

    private static String blank(String v) {
        return v == null || v.isBlank() ? null : v.strip();
    }

    // ------------------------------------------------------------------ settings and expiry

    /** The waste settings and category alert windows (ADMIN); starts the daily expiry scan. */
    @Transactional
    public Map<String, Object> saveSettings(Actor a, WasteCommands.Settings c, String key) {
        a.allow();
        return s.once(a, key, "waste-settings", c, () -> {
            String warehouse = blank(c.warehouseId());
            if (warehouse != null)
                require(
                        !s.list("SELECT 1 FROM warehouses WHERE tenant_id=? AND id=? AND active", a.tenant(), warehouse)
                                .isEmpty(),
                        "Choose an active warehouse");
            var seen = new HashSet<String>();
            for (var cd : c.categories()) {
                require(seen.add(cd.categoryId()), "Give each category once");
                s.one("SELECT id FROM item_categories WHERE tenant_id=? AND id=?", a.tenant(), cd.categoryId());
            }
            s.db().update(
                            """
                            INSERT INTO waste_settings(tenant_id,warehouse_id,expiry_days,heavy_waste_pct,suggest_at,suggest_margin_pct,
                                updated_by,updated_at)
                            VALUES(?,?,?,?,?::time,?,?,now())
                            ON CONFLICT (tenant_id) DO UPDATE SET warehouse_id=EXCLUDED.warehouse_id,expiry_days=EXCLUDED.expiry_days,
                                heavy_waste_pct=EXCLUDED.heavy_waste_pct,suggest_at=EXCLUDED.suggest_at,
                                suggest_margin_pct=EXCLUDED.suggest_margin_pct,updated_by=EXCLUDED.updated_by,updated_at=now()""",
                            a.tenant(),
                            warehouse,
                            c.expiryDays(),
                            c.heavyWastePct(),
                            c.suggestAt(),
                            c.suggestMarginPct(),
                            a.id());
            s.db().update("DELETE FROM waste_expiry_days WHERE tenant_id=?", a.tenant());
            for (var cd : c.categories())
                s.db().update(
                                "INSERT INTO waste_expiry_days(tenant_id,category_id,days,updated_by) VALUES(?,?,?,?)",
                                a.tenant(),
                                cd.categoryId(),
                                cd.days(),
                                a.id());
            s.audit(
                    a,
                    "WASTE_SETTINGS_SAVED",
                    "waste-settings",
                    "Expiry alerts " + c.expiryDays() + " days ahead ("
                            + c.categories().size()
                            + " categories with their own), heavy waste at " + Markdowns.pct(c.heavyWastePct())
                            + "%, markdown hints from " + c.suggestAt());
            expiry.ensure(a.tenant());
            return query.settings(a);
        });
    }

    /**
     * V133 (D15): adds the expiry alert window of categories that have none yet (a shop start pack), keeping every other
     * setting and every category's own window; starts the daily expiry scan. ADMIN; joins the caller's transaction.
     * Returns the categories added.
     */
    @Transactional
    public Map<String, Object> addCategoryAlerts(Actor a, Map<String, Integer> daysByCategory, String key) {
        a.allow();
        return s.once(a, key, "waste-category-alerts", new TreeMap<>(daysByCategory), () -> {
            var own = settings.categoryDays(a.tenant());
            var added = new ArrayList<String>();
            for (var e : daysByCategory.entrySet()) {
                require(e.getValue() >= 0 && e.getValue() <= 365, "An expiry alert window is 0 to 365 days");
                var category =
                        s.one("SELECT id,name FROM item_categories WHERE tenant_id=? AND id=?", a.tenant(), e.getKey());
                if (own.containsKey(e.getKey())) continue;
                s.db().update(
                                "INSERT INTO waste_expiry_days(tenant_id,category_id,days,updated_by) VALUES(?,?,?,?)",
                                a.tenant(),
                                e.getKey(),
                                e.getValue(),
                                a.id());
                added.add(str(category, "name") + " " + e.getValue() + " days");
            }
            if (!added.isEmpty())
                s.audit(
                        a,
                        "WASTE_EXPIRY_ALERTS_ADDED",
                        "waste-settings",
                        "Expiry alert windows " + String.join(", ", added));
            expiry.ensure(a.tenant());
            return Map.of("added", added);
        });
    }

    /** Raises the expiry alerts due now (ADMIN, SALES); the daily scan does the same. */
    @Transactional
    public Map<String, Object> scan(Actor a, String key) {
        a.allow(WasteQuery.SHOP);
        return s.once(a, key, "waste-expiry-scan", Map.of(), () -> {
            var out = expiry.scan(a);
            expiry.ensure(a.tenant());
            return out;
        });
    }
}
