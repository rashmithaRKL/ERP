package lk.dexlanka.erp.waste;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.io.PrintWriter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.traceability.RecallHolds;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V128 reads: the leftovers of a day, waste records, markdown rules and hints, expiring stock, settings and the waste
 * report (with its CSV).
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class WasteQuery {
    static final String[] SHOP = {"SALES"};
    static final String[] READERS = {"SALES", "PLANNER", "FINANCE"};
    static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    static final Map<String, String> REASONS = Map.of(
            "EXPIRED", "Expired / unsold",
            "DAMAGED", "Damaged",
            "QUALITY", "Quality",
            "STAFF_MEAL", "Staff meal",
            "DONATED", "Donated",
            "RETURNED", "Returned to supplier");

    private final Store s;
    private final WasteSettings settings;
    private final Markdowns markdowns;

    WasteQuery(Store s, WasteSettings settings, Markdowns markdowns) {
        this.s = s;
        this.settings = settings;
        this.markdowns = markdowns;
    }

    static LocalDate date(String value, LocalDate fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a date like 2026-12-25");
        }
    }

    /** {@code start}, when it is not after {@code end} and at most a year before it (else 400). */
    static LocalDate range(LocalDate start, LocalDate end) {
        if (start.isAfter(end) || start.isBefore(end.minusDays(366)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a period of up to a year, oldest first");
        return start;
    }

    /** The warehouse a request names (one of the workspace's), else the waste settings' shop. */
    String warehouse(Actor a, String warehouseId) {
        if (warehouseId != null && !warehouseId.isBlank()) {
            s.one("SELECT id FROM warehouses WHERE tenant_id=? AND id=?", a.tenant(), warehouseId);
            return warehouseId;
        }
        return settings.warehouse(a.tenant(), settings.of(a.tenant()));
    }

    // ------------------------------------------------------------------ leftovers

    /**
     * Lots at the shop that cannot be sold after {@code date}: released, free stock, not on a recall hold, whose last
     * sellable day (the lot's expiry date, else the day it was made plus the recipe's shelf life less one) is that day or
     * earlier. Each says whether a day-old markdown or a one-day keep is possible.
     */
    List<Map<String, Object>> leftoverLots(String tenant, String warehouse, LocalDate date) {
        return s.list(
                """
                SELECT l.id AS lot_id,l.number AS lot_number,l.item_id,i.sku,i.name,i.uom,i.type,c.name AS category,
                       (l.created_at AT TIME ZONE 'Asia/Colombo')::date AS made_on,l.expiry_date,r.shelf_life_days,
                       COALESCE(l.expiry_date,(l.created_at AT TIME ZONE 'Asia/Colombo')::date+GREATEST(r.shelf_life_days-1,0))
                         AS last_day,
                       b.quantity-b.reserved AS quantity,b.quantity AS on_hand,b.value_amount,
                       (SELECT co.action FROM waste_record_lines co WHERE co.tenant_id=l.tenant_id AND in_company(co.company_id)
                          AND co.lot_id=l.id AND co.action IN ('MARKDOWN','KEEP') LIMIT 1) AS carried
                FROM lots l
                JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                LEFT JOIN item_categories c ON c.tenant_id=i.tenant_id AND c.id=i.category_id
                LEFT JOIN bake_recipes r ON r.tenant_id=l.tenant_id AND r.item_id=l.item_id AND r.active
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.warehouse_id=? AND l.status='RELEASED'
                  AND b.quantity-b.reserved>0 AND (l.expiry_date IS NOT NULL OR r.shelf_life_days IS NOT NULL)
                  AND COALESCE(l.expiry_date,(l.created_at AT TIME ZONE 'Asia/Colombo')::date+GREATEST(r.shelf_life_days-1,0))<=?
                  AND""" + " " + RecallHolds.free("l") + " ORDER BY i.name,last_day,l.created_at,l.id LIMIT 500",
                tenant,
                warehouse,
                date);
    }

    public Map<String, Object> leftovers(Actor a, String dateValue, String warehouseId) {
        a.allow(SHOP);
        LocalDate today = Store.today();
        LocalDate date = date(dateValue, today);
        String warehouse = warehouse(a, warehouseId);
        var out = new LinkedHashMap<String, Object>();
        out.put("date", date.toString());
        out.put("today", today.toString());
        out.put("warehouse_id", warehouse);
        if (warehouse == null) {
            out.put("lines", List.of());
            return out;
        }
        out.put(
                "warehouse_name",
                s.one("SELECT name FROM warehouses WHERE tenant_id=? AND id=?", a.tenant(), warehouse)
                        .get("name"));
        var lots = leftoverLots(a.tenant(), warehouse, date);
        var rules = markdowns.rules(a.tenant());
        var chains = markdowns.categories(
                a.tenant(), lots.stream().map(l -> str(l, "item_id")).distinct().toList());
        BigDecimal units = BigDecimal.ZERO;
        BigDecimal value = BigDecimal.ZERO;
        for (var l : lots) {
            LocalDate last = ((java.sql.Date) l.get("last_day")).toLocalDate();
            BigDecimal q = dec(l.get("quantity"));
            BigDecimal onHand = dec(l.get("on_hand"));
            BigDecimal unitCost = onHand.signum() == 0
                    ? BigDecimal.ZERO
                    : dec(l.get("value_amount")).divide(onHand, 6, RoundingMode.HALF_UP);
            l.put("unit_cost", unitCost);
            l.put("value", q.multiply(unitCost).setScale(2, RoundingMode.HALF_UP));
            l.put("days_over", ChronoUnit.DAYS.between(last, date));
            boolean carried = l.get("carried") != null;
            var rule = Markdowns.match(
                    rules, "DAY_OLD", str(l, "item_id"), chains.getOrDefault(str(l, "item_id"), List.of()));
            if (rule != null && !carried && !last.plusDays(rule.extraDays()).isBefore(today)) {
                var m = new LinkedHashMap<String, Object>();
                m.put("rule_id", rule.id());
                m.put("name", rule.name());
                m.put("percent", rule.percent());
                m.put("extra_days", rule.extraDays());
                m.put("sellable_until", last.plusDays(rule.extraDays()).toString());
                l.put("markdown", m);
            } else l.put("markdown", null);
            LocalDate keepUntil = (last.isAfter(date) ? last : date).plusDays(1);
            l.put("can_keep", !carried && !keepUntil.isBefore(today));
            l.put("keep_until", keepUntil.toString());
            units = units.add(q);
            value = value.add(dec(l.get("value")));
        }
        out.put("lines", lots);
        out.put("lots", lots.size());
        out.put("units", units);
        out.put("value", value.setScale(2, RoundingMode.HALF_UP));
        out.put("records", s.list("""
                        SELECT w.id,w.number,w.kind,w.business_date,w.waste_quantity,w.waste_value,w.markdown_quantity,
                               w.kept_quantity,w.recorded_at,u.name AS recorded_by_name
                        FROM waste_records w LEFT JOIN users u ON u.tenant_id=w.tenant_id AND u.id=w.recorded_by
                        WHERE w.tenant_id=? AND in_company(w.company_id) AND w.warehouse_id=? AND w.business_date=?
                        ORDER BY w.recorded_at DESC,w.id DESC""", a.tenant(), warehouse, date));
        return out;
    }

    // ------------------------------------------------------------------ records

    public Map<String, Object> records(Actor a, String from, String to, String warehouseId) {
        a.allow(READERS);
        LocalDate end = date(to, Store.today());
        LocalDate start = range(date(from, end.minusDays(27)), end);
        var out = new LinkedHashMap<String, Object>();
        out.put("from", start.toString());
        out.put("to", end.toString());
        out.put("items", s.list("""
                        SELECT w.id,w.number,w.kind,w.business_date,w.warehouse_id,wh.name AS warehouse_name,w.notes,
                               w.waste_quantity,w.waste_value,w.markdown_quantity,w.kept_quantity,w.recorded_at,
                               u.name AS recorded_by_name
                        FROM waste_records w JOIN warehouses wh ON wh.tenant_id=w.tenant_id AND wh.id=w.warehouse_id
                        LEFT JOIN users u ON u.tenant_id=w.tenant_id AND u.id=w.recorded_by
                        WHERE w.tenant_id=? AND in_company(w.company_id) AND w.business_date BETWEEN ? AND ?
                          AND (?::text IS NULL OR w.warehouse_id=?)
                        ORDER BY w.business_date DESC,w.recorded_at DESC,w.id DESC LIMIT 400""", a.tenant(), start, end, warehouseId, warehouseId));
        return out;
    }

    public Map<String, Object> record(Actor a, String id) {
        a.allow(READERS);
        return record(a.tenant(), id);
    }

    Map<String, Object> record(String tenant, String id) {
        var out = new LinkedHashMap<String, Object>(s.one("""
                SELECT w.*,wh.name AS warehouse_name,u.name AS recorded_by_name FROM waste_records w
                JOIN warehouses wh ON wh.tenant_id=w.tenant_id AND wh.id=w.warehouse_id
                LEFT JOIN users u ON u.tenant_id=w.tenant_id AND u.id=w.recorded_by
                WHERE w.tenant_id=? AND in_company(w.company_id) AND w.id=?""", tenant, id));
        out.put("lines", s.list("""
                        SELECT wl.line_no,wl.item_id,i.sku,i.name,i.uom,wl.lot_id,lt.number AS lot_number,wl.action,wl.reason,
                               wl.quantity,wl.unit_cost,wl.value,wl.rule_id,mr.name AS rule_name,wl.markdown_pct,wl.last_day,
                               wl.sellable_until
                        FROM waste_record_lines wl JOIN items i ON i.tenant_id=wl.tenant_id AND i.id=wl.item_id
                        LEFT JOIN lots lt ON lt.tenant_id=wl.tenant_id AND in_company(lt.company_id) AND lt.id=wl.lot_id
                        LEFT JOIN markdown_rules mr ON mr.tenant_id=wl.tenant_id AND mr.id=wl.rule_id
                        WHERE wl.tenant_id=? AND in_company(wl.company_id) AND wl.record_id=? ORDER BY wl.line_no""", tenant, id));
        return out;
    }

    // ------------------------------------------------------------------ markdown rules and hints

    private static final String RULES = """
            SELECT r.id,r.name,r.kind,r.item_id,i.sku,i.name AS item_name,r.category_id,c.name AS category_name,
                   r.percent,to_char(r.starts_at,'HH24:MI') AS starts_at,to_char(r.ends_at,'HH24:MI') AS ends_at,
                   r.extra_days,r.active,r.version,r.updated_at,u.name AS updated_by_name
            FROM markdown_rules r
            LEFT JOIN items i ON i.tenant_id=r.tenant_id AND i.id=r.item_id
            LEFT JOIN item_categories c ON c.tenant_id=r.tenant_id AND c.id=r.category_id
            LEFT JOIN users u ON u.tenant_id=r.tenant_id AND u.id=r.updated_by
            WHERE r.tenant_id=? AND (?::text IS NULL OR r.id=?) ORDER BY r.active DESC,r.kind,r.name,r.id""";

    /** One markdown rule as the rules list shows it. */
    Map<String, Object> rule(String tenant, String id) {
        return s.one(RULES, tenant, id, id);
    }

    public Map<String, Object> rules(Actor a) {
        a.allow(READERS);
        var out = new LinkedHashMap<String, Object>();
        out.put("items", s.list(RULES, a.tenant(), null, null));
        out.put("given", s.one("""
                        SELECT COUNT(*) AS lines,COALESCE(SUM(m.discount_amount),0) AS amount,
                               COALESCE(SUM(m.evening_quantity+m.day_old_quantity),0) AS units
                        FROM pos_markdown_lines m JOIN pos_sales x ON x.tenant_id=m.tenant_id AND x.id=m.sale_id
                        WHERE m.tenant_id=? AND x.status='COMPLETED' AND x.business_date>=?""", a.tenant(), Store.today().minusDays(6)));
        return out;
    }

    /**
     * From the suggestion time (waste settings, 17:00 by default): products whose stock that cannot be sold after today
     * is more than the usual sales of the rest of the day (the same weekday's sales after that time, last four weeks)
     * plus the margin. Each says which evening rule would apply now, if any.
     */
    public Map<String, Object> suggestions(Actor a, String warehouseId) {
        a.allow(SHOP);
        return suggestions(a.tenant(), warehouse(a, warehouseId), Markdowns.now());
    }

    Map<String, Object> suggestions(String tenant, String warehouse, LocalTime now) {
        var set = settings.of(tenant);
        LocalDate today = Store.today();
        var out = new LinkedHashMap<String, Object>();
        out.put("from", set.suggestAt().toString());
        out.put("active", !now.isBefore(set.suggestAt()));
        var items = new ArrayList<Map<String, Object>>();
        out.put("items", items);
        if (warehouse == null || now.isBefore(set.suggestAt())) return out;
        var stock = new LinkedHashMap<String, Map<String, Object>>();
        for (var l : leftoverLots(tenant, warehouse, today)) {
            if (l.get("carried") != null) continue;
            var m = stock.computeIfAbsent(str(l, "item_id"), k -> {
                var x = new LinkedHashMap<String, Object>();
                x.put("item_id", l.get("item_id"));
                x.put("sku", l.get("sku"));
                x.put("name", l.get("name"));
                x.put("uom", l.get("uom"));
                x.put("stock", BigDecimal.ZERO);
                return x;
            });
            m.put("stock", dec(m.get("stock")).add(dec(l.get("quantity"))));
        }
        if (stock.isEmpty()) return out;
        var days = new ArrayList<LocalDate>();
        for (int w = 1; w <= 4; w++) days.add(today.minusWeeks(w));
        var evening = new HashMap<String, BigDecimal>();
        for (var r : s.list(
                """
                SELECT l.item_id,SUM(l.base_quantity) AS q FROM pos_sale_lines l
                JOIN pos_sales x ON x.tenant_id=l.tenant_id AND x.id=l.sale_id
                JOIN pos_registers g ON g.tenant_id=x.tenant_id AND g.id=x.register_id
                WHERE l.tenant_id=? AND l.kind='ITEM' AND x.status='COMPLETED' AND g.warehouse_id=?
                  AND x.business_date=ANY(string_to_array(?,',')::date[])
                  AND (x.completed_at AT TIME ZONE 'Asia/Colombo')::time>=?
                  AND l.item_id=ANY(string_to_array(?,','))
                GROUP BY l.item_id""",
                tenant,
                warehouse,
                String.join(",", days.stream().map(LocalDate::toString).toList()),
                now,
                String.join(",", stock.keySet()))) evening.put(str(r, "item_id"), dec(r.get("q")));
        var rules = markdowns.rules(tenant);
        var chains = markdowns.categories(tenant, stock.keySet());
        for (var m : stock.values()) {
            String item = str(m, "item_id");
            BigDecimal expected = evening.getOrDefault(item, BigDecimal.ZERO)
                    .divide(BigDecimal.valueOf(days.size()), 1, RoundingMode.HALF_UP);
            BigDecimal limit =
                    expected.multiply(BigDecimal.ONE.add(set.suggestMarginPct().divide(HUNDRED)));
            BigDecimal have = dec(m.get("stock"));
            if (have.compareTo(limit) <= 0) continue;
            m.put("expected", expected);
            m.put("surplus", have.subtract(expected).setScale(1, RoundingMode.HALF_UP));
            var rule = Markdowns.match(rules, "EVENING", item, chains.getOrDefault(item, List.of()));
            m.put("rule", rule == null ? null : rule.name() + " −" + Markdowns.pct(rule.percent()) + "%");
            m.put("rule_active", rule != null && rule.inWindow(now));
            m.put(
                    "hint",
                    "Consider a markdown: " + Markdowns.qty(have) + " left, about " + Markdowns.qty(expected)
                            + " usually sell after " + set.suggestAt());
            items.add(m);
        }
        items.sort((x, y) -> dec(y.get("surplus")).compareTo(dec(x.get("surplus"))));
        return out;
    }

    // ------------------------------------------------------------------ expiring stock

    public Map<String, Object> expiry(Actor a, String warehouseId) {
        a.allow(READERS);
        var set = settings.of(a.tenant());
        var lots = expiring(a.tenant(), Store.today(), warehouseId);
        var out = new LinkedHashMap<String, Object>();
        out.put("default_days", set.expiryDays());
        out.put("categories", settings.categories(a.tenant()));
        out.put("items", lots);
        out.put("totals", totals(lots, Store.today()));
        out.put(
                "alerts",
                s.one(
                        "SELECT COUNT(*) AS open,MAX(raised_at) AS last_raised FROM stock_expiry_alerts a WHERE a.tenant_id=? AND in_company(a.company_id) AND a.status='OPEN'",
                        a.tenant()));
        return out;
    }

    /**
     * Released lots with stock whose expiry date is past or inside their alert window (their category's, else the
     * workspace's): {@code alert_days}, {@code days_left} (negative once expired). Bakery products with a shelf life on
     * their recipe are left to the leftovers screen.
     */
    List<Map<String, Object>> expiring(String tenant, LocalDate today, String warehouseId) {
        var set = settings.of(tenant);
        var categoryDays = settings.categoryDays(tenant);
        int max = Math.max(
                set.expiryDays(),
                categoryDays.values().stream().max(Integer::compare).orElse(0));
        var rows = s.list("""
                SELECT l.id AS lot_id,l.number AS lot_number,l.item_id,i.sku,i.name,i.uom,c.name AS category,
                       l.warehouse_id,w.name AS warehouse_name,l.expiry_date,b.quantity,b.reserved,b.value_amount
                FROM lots l
                JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id
                LEFT JOIN item_categories c ON c.tenant_id=i.tenant_id AND c.id=i.category_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.status='RELEASED' AND b.quantity>0
                  AND l.expiry_date IS NOT NULL AND l.expiry_date<=?
                  AND (?::text IS NULL OR l.warehouse_id=?)
                  AND NOT EXISTS (SELECT 1 FROM bake_recipes r WHERE r.tenant_id=l.tenant_id AND r.item_id=l.item_id
                                    AND r.active AND r.shelf_life_days IS NOT NULL)
                ORDER BY l.expiry_date,i.name,l.id LIMIT 1000""", tenant, today.plusDays(max), warehouseId, warehouseId);
        var chains = markdowns.categories(
                tenant, rows.stream().map(r -> str(r, "item_id")).distinct().toList());
        var out = new ArrayList<Map<String, Object>>();
        for (var r : rows) {
            int days = WasteSettings.days(
                    chains.getOrDefault(str(r, "item_id"), List.of()), categoryDays, set.expiryDays());
            LocalDate expiry = ((java.sql.Date) r.get("expiry_date")).toLocalDate();
            long left = ChronoUnit.DAYS.between(today, expiry);
            if (left > days) continue;
            r.put("alert_days", days);
            r.put("days_left", left);
            r.put("value", dec(r.get("value_amount")).setScale(2, RoundingMode.HALF_UP));
            r.remove("value_amount");
            out.add(r);
        }
        return out;
    }

    /** Value and lots expiring this week (today and the next six days) and already expired. */
    static Map<String, Object> totals(List<Map<String, Object>> lots, LocalDate today) {
        BigDecimal week = BigDecimal.ZERO;
        BigDecimal expired = BigDecimal.ZERO;
        BigDecimal window = BigDecimal.ZERO;
        int weekLots = 0;
        int expiredLots = 0;
        for (var l : lots) {
            long left = ((Number) l.get("days_left")).longValue();
            BigDecimal v = dec(l.get("value"));
            window = window.add(v);
            if (left < 0) {
                expired = expired.add(v);
                expiredLots++;
            } else if (left <= 6) {
                week = week.add(v);
                weekLots++;
            }
        }
        var m = new LinkedHashMap<String, Object>();
        m.put("lots", lots.size());
        m.put("value", window.setScale(2, RoundingMode.HALF_UP));
        m.put("week_lots", weekLots);
        m.put("week_value", week.setScale(2, RoundingMode.HALF_UP));
        m.put("expired_lots", expiredLots);
        m.put("expired_value", expired.setScale(2, RoundingMode.HALF_UP));
        return m;
    }

    // ------------------------------------------------------------------ settings

    public Map<String, Object> settings(Actor a) {
        a.allow(READERS);
        var set = settings.of(a.tenant());
        var out = new LinkedHashMap<String, Object>(set.toMap());
        out.put("shop_warehouse_id", settings.warehouse(a.tenant(), set));
        out.put("categories", settings.categories(a.tenant()));
        return out;
    }

    // ------------------------------------------------------------------ report

    /**
     * Waste between two dates (default the last 28 days), by day, week (Monday) or month: what was wasted and why, at
     * what cost, against what those products sold (waste % = wasted / (sold + wasted)), the top wasted products, the
     * trend against the period before, and the markdowns given at the till instead.
     */
    public Map<String, Object> report(Actor a, String from, String to, String group, String warehouseId) {
        a.allow(READERS);
        LocalDate end = date(to, Store.today());
        LocalDate start = range(date(from, end.minusDays(27)), end);
        String by = group == null || group.isBlank() ? "day" : group;
        if (!List.of("day", "week", "month").contains(by))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Group by day, week or month");
        return report(a.tenant(), start, end, by, warehouseId);
    }

    Map<String, Object> report(String tenant, LocalDate start, LocalDate end, String by, String warehouseId) {
        var lines = wasteLines(tenant, start, end, warehouseId);
        var out = new LinkedHashMap<String, Object>();
        out.put("from", start.toString());
        out.put("to", end.toString());
        out.put("group", by);
        out.put("warehouse_id", warehouseId);
        var items = new LinkedHashMap<String, Map<String, Object>>();
        var reasons = new TreeMap<String, BigDecimal[]>();
        var buckets = new TreeMap<LocalDate, BigDecimal[]>();
        BigDecimal value = BigDecimal.ZERO;
        BigDecimal quantity = BigDecimal.ZERO;
        for (var l : lines) {
            BigDecimal q = dec(l.get("quantity"));
            BigDecimal v = dec(l.get("value"));
            value = value.add(v);
            quantity = quantity.add(q);
            LocalDate day = ((java.sql.Date) l.get("day")).toLocalDate();
            var b = buckets.computeIfAbsent(bucket(day, by), k -> zeros(3));
            b[0] = b[0].add(q);
            b[1] = b[1].add(v);
            var r = reasons.computeIfAbsent(str(l, "reason"), k -> zeros(2));
            r[0] = r[0].add(q);
            r[1] = r[1].add(v);
            var it = items.computeIfAbsent(str(l, "item_id"), k -> {
                var m = new LinkedHashMap<String, Object>();
                m.put("item_id", l.get("item_id"));
                m.put("sku", l.get("sku"));
                m.put("name", l.get("name"));
                m.put("uom", l.get("uom"));
                m.put("waste_quantity", BigDecimal.ZERO);
                m.put("waste_value", BigDecimal.ZERO);
                m.put("reasons", new TreeMap<String, BigDecimal>());
                return m;
            });
            it.put("waste_quantity", dec(it.get("waste_quantity")).add(q));
            it.put("waste_value", dec(it.get("waste_value")).add(v));
            @SuppressWarnings("unchecked")
            var rq = (Map<String, BigDecimal>) it.get("reasons");
            rq.merge(str(l, "reason"), q, BigDecimal::add);
        }
        // What the wasted products sold over the same days (till and imported history), per bucket and product.
        var sold = sold(tenant, start, end, warehouseId, items.keySet());
        BigDecimal soldTotal = BigDecimal.ZERO;
        for (var e : sold.entrySet()) {
            String[] k = e.getKey().split("\\|");
            var b = buckets.computeIfAbsent(bucket(LocalDate.parse(k[1]), by), x -> zeros(3));
            b[2] = b[2].add(e.getValue());
            var it = items.get(k[0]);
            if (it != null)
                it.put(
                        "sold_quantity",
                        dec(it.getOrDefault("sold_quantity", BigDecimal.ZERO)).add(e.getValue()));
            soldTotal = soldTotal.add(e.getValue());
        }
        var markdownBy = markdownGiven(tenant, start, end, warehouseId);
        var products = new ArrayList<Map<String, Object>>();
        for (var it : items.values()) {
            BigDecimal w = dec(it.get("waste_quantity"));
            BigDecimal so = dec(it.getOrDefault("sold_quantity", BigDecimal.ZERO));
            it.put("sold_quantity", so);
            it.put("waste_pct", pct(w, so.add(w)));
            it.put("waste_value", dec(it.get("waste_value")).setScale(2, RoundingMode.HALF_UP));
            var md = markdownBy.get(str(it, "item_id"));
            it.put("markdown_quantity", md == null ? BigDecimal.ZERO : md[0]);
            it.put(
                    "markdown_amount",
                    md == null ? BigDecimal.ZERO.setScale(2) : md[1].setScale(2, RoundingMode.HALF_UP));
            @SuppressWarnings("unchecked")
            var rq = (Map<String, BigDecimal>) it.get("reasons");
            it.put(
                    "top_reason",
                    rq.entrySet().stream()
                            .max(Map.Entry.comparingByValue())
                            .map(Map.Entry::getKey)
                            .orElse(null));
            products.add(it);
        }
        products.sort((x, y) -> dec(y.get("waste_value")).compareTo(dec(x.get("waste_value"))));
        var trend = new ArrayList<Map<String, Object>>();
        for (var e : buckets.entrySet()) {
            var m = new LinkedHashMap<String, Object>();
            m.put("period", e.getKey().toString());
            m.put("label", label(e.getKey(), by));
            m.put("waste_quantity", e.getValue()[0]);
            m.put("waste_value", e.getValue()[1].setScale(2, RoundingMode.HALF_UP));
            m.put("sold_quantity", e.getValue()[2]);
            m.put("waste_pct", pct(e.getValue()[0], e.getValue()[2].add(e.getValue()[0])));
            trend.add(m);
        }
        var byReason = new ArrayList<Map<String, Object>>();
        for (var e : reasons.entrySet()) {
            var m = new LinkedHashMap<String, Object>();
            m.put("reason", e.getKey());
            m.put("label", REASONS.getOrDefault(e.getKey(), e.getKey()));
            m.put("quantity", e.getValue()[0]);
            m.put("value", e.getValue()[1].setScale(2, RoundingMode.HALF_UP));
            m.put("value_pct", pct(e.getValue()[1], value));
            byReason.add(m);
        }
        byReason.sort((x, y) -> dec(y.get("value")).compareTo(dec(x.get("value"))));
        // The period before, of the same length: is waste going up or down?
        long length = ChronoUnit.DAYS.between(start, end) + 1;
        BigDecimal before = BigDecimal.ZERO;
        for (var l : wasteLines(tenant, start.minusDays(length), start.minusDays(1), warehouseId))
            before = before.add(dec(l.get("value")));
        BigDecimal markdownAmount = BigDecimal.ZERO;
        BigDecimal markdownUnits = BigDecimal.ZERO;
        for (var md : markdownBy.values()) {
            markdownUnits = markdownUnits.add(md[0]);
            markdownAmount = markdownAmount.add(md[1]);
        }
        var headline = new LinkedHashMap<String, Object>();
        headline.put("money_lost", value.setScale(2, RoundingMode.HALF_UP));
        headline.put("waste_quantity", quantity);
        headline.put("sold_quantity", soldTotal);
        headline.put("waste_pct", pct(quantity, soldTotal.add(quantity)));
        headline.put("previous_money_lost", before.setScale(2, RoundingMode.HALF_UP));
        headline.put(
                "change_pct",
                before.signum() == 0
                        ? null
                        : value.subtract(before).multiply(HUNDRED).divide(before, 1, RoundingMode.HALF_UP));
        headline.put("markdown_amount", markdownAmount.setScale(2, RoundingMode.HALF_UP));
        headline.put("markdown_quantity", markdownUnits);
        headline.put("days", length);
        out.put("headline", headline);
        out.put("trend", trend);
        out.put("reasons", byReason);
        out.put("products", products.size() > 50 ? products.subList(0, 50) : products);
        out.put("top", products.size() > 5 ? products.subList(0, 5) : products);
        return out;
    }

    /** Every waste line (WASTE) of the records dated in the range, oldest first. */
    List<Map<String, Object>> wasteLines(String tenant, LocalDate start, LocalDate end, String warehouseId) {
        return s.list("""
                SELECT w.business_date AS day,w.number,w.kind,wl.item_id,i.sku,i.name,i.uom,wl.reason,wl.quantity,
                       wl.unit_cost,wl.value,lt.number AS lot_number
                FROM waste_record_lines wl
                JOIN waste_records w ON w.tenant_id=wl.tenant_id AND in_company(w.company_id) AND w.id=wl.record_id
                JOIN items i ON i.tenant_id=wl.tenant_id AND i.id=wl.item_id
                LEFT JOIN lots lt ON lt.tenant_id=wl.tenant_id AND in_company(lt.company_id) AND lt.id=wl.lot_id
                WHERE wl.tenant_id=? AND in_company(wl.company_id) AND wl.action='WASTE'
                  AND w.business_date BETWEEN ? AND ? AND (?::text IS NULL OR w.warehouse_id=?)
                ORDER BY w.business_date,w.number,wl.line_no""", tenant, start, end, warehouseId, warehouseId);
    }

    /** Base units sold per {@code item|date} of the given products (completed till sales and imported history). */
    private Map<String, BigDecimal> sold(
            String tenant, LocalDate start, LocalDate end, String warehouseId, java.util.Set<String> items) {
        var out = new TreeMap<String, BigDecimal>();
        if (items.isEmpty()) return out;
        String ids = String.join(",", items);
        for (var r : s.list("""
                SELECT l.item_id,x.business_date AS day,SUM(l.base_quantity) AS q FROM pos_sale_lines l
                JOIN pos_sales x ON x.tenant_id=l.tenant_id AND x.id=l.sale_id
                JOIN pos_registers g ON g.tenant_id=x.tenant_id AND g.id=x.register_id
                WHERE l.tenant_id=? AND l.kind='ITEM' AND x.status='COMPLETED' AND x.business_date BETWEEN ? AND ?
                  AND (?::text IS NULL OR g.warehouse_id=?) AND l.item_id=ANY(string_to_array(?,','))
                GROUP BY l.item_id,x.business_date""", tenant, start, end, warehouseId, warehouseId, ids))
            out.merge(key(r), dec(r.get("q")), BigDecimal::add);
        for (var r : s.list("""
                SELECT item_id,day,quantity AS q FROM bake_sales_history
                WHERE tenant_id=? AND day BETWEEN ? AND ? AND item_id=ANY(string_to_array(?,','))""", tenant, start, end, ids)) out.merge(key(r), dec(r.get("q")), BigDecimal::add);
        return out;
    }

    /** Markdowns given at the till per item: {units, amount}. */
    private Map<String, BigDecimal[]> markdownGiven(String tenant, LocalDate start, LocalDate end, String warehouseId) {
        var out = new HashMap<String, BigDecimal[]>();
        for (var r : s.list("""
                SELECT m.item_id,SUM(m.evening_quantity+m.day_old_quantity) AS q,SUM(m.discount_amount) AS v
                FROM pos_markdown_lines m
                JOIN pos_sales x ON x.tenant_id=m.tenant_id AND x.id=m.sale_id
                JOIN pos_registers g ON g.tenant_id=x.tenant_id AND g.id=x.register_id
                WHERE m.tenant_id=? AND x.status='COMPLETED' AND x.business_date BETWEEN ? AND ?
                  AND (?::text IS NULL OR g.warehouse_id=?)
                GROUP BY m.item_id""", tenant, start, end, warehouseId, warehouseId))
            out.put(str(r, "item_id"), new BigDecimal[] {dec(r.get("q")), dec(r.get("v"))});
        return out;
    }

    /** The report's waste lines as CSV (one row per wasted line), for a spreadsheet. */
    public void reportCsv(Actor a, String from, String to, String warehouseId, PrintWriter out) {
        a.allow(READERS);
        LocalDate end = date(to, Store.today());
        LocalDate start = range(date(from, end.minusDays(27)), end);
        out.println("# Waste report. Period " + start + " to " + end + ". Value at lot cost.");
        out.println("date,record,kind,sku,product,reason,quantity,unit,unit_cost,value,lot");
        for (var l : wasteLines(a.tenant(), start, end, warehouseId))
            out.println(String.join(
                    ",",
                    cell(l.get("day")),
                    cell(l.get("number")),
                    cell(l.get("kind")),
                    cell(l.get("sku")),
                    cell(l.get("name")),
                    cell(REASONS.getOrDefault(str(l, "reason"), str(l, "reason"))),
                    plain(l.get("quantity")),
                    cell(l.get("uom")),
                    plain(l.get("unit_cost")),
                    plain(dec(l.get("value")).setScale(2, RoundingMode.HALF_UP)),
                    cell(l.get("lot_number"))));
        out.flush();
    }

    /** A CSV cell, quoted; a leading formula character is neutralized. */
    static String cell(Object value) {
        String raw = value == null ? "" : value.toString();
        if (!raw.isEmpty() && "=+-@\t\r".indexOf(raw.charAt(0)) >= 0) raw = "'" + raw;
        return "\"" + raw.replace("\"", "\"\"") + "\"";
    }

    private static String plain(Object value) {
        return value == null
                ? "0"
                : new BigDecimal(value.toString()).stripTrailingZeros().toPlainString();
    }

    static LocalDate bucket(LocalDate day, String by) {
        return switch (by) {
            case "week" -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case "month" -> day.withDayOfMonth(1);
            default -> day;
        };
    }

    static String label(LocalDate start, String by) {
        var f = java.time.format.DateTimeFormatter.ofPattern(
                "month".equals(by) ? "MMM yyyy" : "d MMM", java.util.Locale.ENGLISH);
        return ("week".equals(by) ? "Week of " : "") + f.format(start);
    }

    static BigDecimal pct(BigDecimal part, BigDecimal whole) {
        return whole.signum() == 0 ? null : part.multiply(HUNDRED).divide(whole, 1, RoundingMode.HALF_UP);
    }

    private static BigDecimal[] zeros(int n) {
        var a = new BigDecimal[n];
        java.util.Arrays.fill(a, BigDecimal.ZERO);
        return a;
    }

    private static String key(Map<String, Object> r) {
        return str(r, "item_id") + "|" + ((java.sql.Date) r.get("day")).toLocalDate();
    }
}
