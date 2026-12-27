package lk.dexlanka.erp.assistant;

import static lk.dexlanka.erp.assistant.AssistantPhrases.count;
import static lk.dexlanka.erp.assistant.AssistantPhrases.money;
import static lk.dexlanka.erp.assistant.AssistantPhrases.percent;
import static lk.dexlanka.erp.assistant.AssistantPhrases.quantity;
import static lk.dexlanka.erp.assistant.Report.dec;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import lk.dexlanka.erp.assistant.AssistantData.Data;
import lk.dexlanka.erp.assistant.AssistantEvidence.Fact;
import lk.dexlanka.erp.assistant.AssistantEvidence.Source;
import lk.dexlanka.erp.assistant.AssistantIntents.Intent;
import lk.dexlanka.erp.assistant.AssistantPhrases.Window;
import lk.dexlanka.erp.bakery.BakeryQuery;
import lk.dexlanka.erp.branches.BranchQuery;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.FieldAccess;
import lk.dexlanka.erp.platform.ModuleCatalog;
import lk.dexlanka.erp.platform.ReadAccess;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.PosPickupService;
import lk.dexlanka.erp.pos.PosQuery;
import lk.dexlanka.erp.pos.PosTransferQuery;
import lk.dexlanka.erp.receivables.StatementQuery;
import lk.dexlanka.erp.waste.WasteQuery;
import lk.dexlanka.erp.wholesale.WholesaleQuery;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V134: the shop owner's questions ({@link AssistantIntents.Type#owner}) answered from the same reads as their pages, in
 * the question's language ({@link AssistantPhrases}). Read-only, and gated like the HTTP route each read mirrors: the
 * workspace's plan, {@link ReadAccess} for the role, {@link FieldAccess} for money fields; the reads apply the site
 * and warehouse scope themselves. No model is involved: every figure is computed here.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class OwnerAnswers {
    static final int LIST = 5;

    static final Source SESSIONS = new Source("Point of sale → Sessions", "/pos?tab=sessions", null);
    static final Source BAKE_PLAN = new Source("Bake plan", "/bake-plan", null);
    static final Source CAKES = new Source("Point of sale → Cake orders", "/pos?tab=pickup-monitor", null);
    static final Source WASTE = new Source("Waste & expiry → Waste report", "/waste?tab=report", null);
    static final Source MARGINS = new Source("Recipe margins", "/margins", null);
    static final Source TRANSFERS = new Source("Point of sale → Bank transfers", "/pos?tab=bank-transfers", null);
    static final Source BRANCHES = new Source("Branches → Performance", "/branches?tab=performance", null);
    static final Source WHOLESALE = new Source("Wholesale → Customers", "/wholesale?tab=customers", null);
    private static final Source HOME = new Source("Overview", "/", null);

    private final Store s;
    private final Entitlements entitlements;
    private final ModuleCatalog catalog;
    private final PosQuery pos;
    private final PosTransferQuery transfers;
    private final PosPickupService pickups;
    private final BakeryQuery bakery;
    private final WasteQuery waste;
    private final BranchQuery branches;
    private final WholesaleQuery wholesale;
    private final StatementQuery receivables;

    OwnerAnswers(
            Store s,
            Entitlements entitlements,
            ModuleCatalog catalog,
            PosQuery pos,
            PosTransferQuery transfers,
            PosPickupService pickups,
            BakeryQuery bakery,
            WasteQuery waste,
            BranchQuery branches,
            WholesaleQuery wholesale,
            StatementQuery receivables) {
        this.s = s;
        this.entitlements = entitlements;
        this.catalog = catalog;
        this.pos = pos;
        this.transfers = transfers;
        this.pickups = pickups;
        this.bakery = bakery;
        this.waste = waste;
        this.branches = branches;
        this.wholesale = wholesale;
        this.receivables = receivables;
    }

    Data answer(Actor a, Intent intent, AssistantPhrases p) {
        return switch (intent.type()) {
            case CASH_DIFFERENCE -> cash(a, intent, p);
            case BAKE_PLAN -> bake(a, intent, p);
            case CAKE_ORDERS_DUE -> cakes(a, intent, p);
            case WASTE -> waste(a, intent, p);
            case MARGIN_ALERTS -> margins(a, p);
            case PAYMENTS_TO_VERIFY -> transfers(a, p);
            case BRANCH_COMPARISON -> branches(a, intent, p);
            case WHOLESALE_CREDIT -> wholesale(a, p);
            default -> throw new IllegalArgumentException("Not an owner question: " + intent.type());
        };
    }

    // ------------------------------------------------------------------ gates

    /** The plan and role check of the HTTP route {@code path}: null when open, else the note in the language. */
    String closed(Actor a, String path, AssistantPhrases p) {
        var module = catalog.moduleFor(path);
        if (module.isPresent()
                && !entitlements.of(a.tenant()).includes(module.get().code()))
            return p.t("note.plan", "module", module.get().label());
        if (!ReadAccess.allows(a.role(), path)) return p.t("note.role", "role", role(a));
        return null;
    }

    static String role(Actor a) {
        return a.role().charAt(0) + a.role().substring(1).toLowerCase(Locale.ROOT);
    }

    static Data note(String text, Source source, AssistantPhrases p) {
        return new Data(text, List.of(), List.of(source), null, null, false).in(p.tag());
    }

    private String currency(Actor a) {
        return Objects.toString(
                s.one("SELECT currency FROM tenants WHERE id=?", a.tenant()).get("currency"), "");
    }

    private boolean recipes(Actor a) {
        return !s.list("SELECT 1 FROM bake_recipes WHERE tenant_id=? AND active LIMIT 1", a.tenant())
                .isEmpty();
    }

    // ------------------------------------------------------------------ cash difference

    private Data cash(Actor a, Intent intent, AssistantPhrases p) {
        String no = closed(a, "/api/pos/reports/summary", p);
        if (no != null) return note(no, HOME, p);
        LocalDate today = Store.today();
        var period = intent.period(today);
        if (period == null) return note(p.t("note.period"), SESSIONS, p);
        String cur = currency(a);
        var sessions = list(pos.report(a, period.from().toString(), period.to().toString(), null)
                .get("sessions"));
        var counted =
                sessions.stream().filter(r -> r.get("counted_cash") != null).toList();
        long review =
                sessions.stream().filter(r -> "REVIEW".equals(r.get("status"))).count();
        long open =
                sessions.stream().filter(r -> "OPEN".equals(r.get("status"))).count();
        String heading = p.period(period, today);
        var facts = new ArrayList<Fact>();
        facts.add(new Fact(p.t("fact.period"), heading));
        facts.add(new Fact(p.t("fact.covers"), p.t("fact.all_registers")));
        var lines = new ArrayList<String>();
        if (counted.isEmpty()) lines.add(p.t("cash.none", "during", p.during(period, today)));
        else {
            BigDecimal total =
                    counted.stream().map(r -> dec(r.get("variance"))).reduce(BigDecimal.ZERO, BigDecimal::add);
            lines.add(p.t(
                    "cash.head",
                    "during",
                    p.during(period, today),
                    "result",
                    result(total, cur, p),
                    "closed",
                    count(counted.size())));
            facts.add(new Fact(p.t("fact.closed_shifts"), count(counted.size())));
            facts.add(new Fact(p.t("fact.difference"), result(total, cur, p)));
            for (var r : counted.stream().limit(AssistantData.LIST).toList())
                facts.add(new Fact(
                        p.t(
                                "label.shift",
                                "number",
                                Store.str(r, "number"),
                                "register",
                                Store.str(r, "register_code"),
                                "cashier",
                                Store.str(r, "cashier")),
                        p.t(
                                "cash.shift",
                                "result",
                                result(dec(r.get("variance")), cur, p),
                                "expected",
                                money(cur, r.get("expected_cash")),
                                "counted",
                                money(cur, r.get("counted_cash")))));
        }
        if (review > 0) lines.add(p.t("cash.review", "count", count(review)));
        if (open > 0) lines.add(p.t("cash.open", "count", count(open)));
        facts.add(new Fact(p.t("fact.review"), count(review)));
        facts.add(new Fact(p.t("fact.open_shifts"), count(open)));
        return data(lines, facts, SESSIONS, heading, p.t("fact.all_registers"), p);
    }

    private static String result(BigDecimal variance, String cur, AssistantPhrases p) {
        if (variance.signum() < 0) return p.t("cash.short", "amount", money(cur, variance.abs()));
        if (variance.signum() > 0) return p.t("cash.over", "amount", money(cur, variance));
        return p.t("cash.exact");
    }

    // ------------------------------------------------------------------ bake plan

    @SuppressWarnings("unchecked")
    private Data bake(Actor a, Intent intent, AssistantPhrases p) {
        String no = closed(a, "/api/bakery/plan", p);
        if (no != null) return note(no, HOME, p);
        if (!recipes(a)) return note(p.t("bake.none"), BAKE_PLAN, p);
        LocalDate today = Store.today();
        LocalDate day = "today".equals(intent.periodPhrase()) ? today : today.plusDays(1);
        var out = bakery.plan(a, day.toString(), null);
        if (out.get("warehouse_id") == null) return note(p.t("bake.nowarehouse"), BAKE_PLAN, p);
        var plan = (Map<String, Object>) out.get("plan");
        var rows = new ArrayList<Map<String, Object>>();
        String status;
        if (plan != null) {
            status = Store.str(plan, "status");
            for (var l : list(plan.get("lines")))
                if (dec(l.get("planned_quantity")).signum() > 0) rows.add(line(l, "planned_quantity"));
        } else {
            status = "SUGGESTED";
            for (var l : list(out.get("suggestions")))
                if (dec(l.get("suggested_quantity")).signum() > 0) rows.add(line(l, "suggested_quantity"));
        }
        rows.sort(Comparator.comparing((Map<String, Object> r) -> dec(r.get("quantity")))
                .reversed());
        String heading = p.t(day.equals(today) ? "period.today" : "period.tomorrow");
        var facts = new ArrayList<Fact>();
        facts.add(new Fact(p.t("fact.period"), heading + " · " + day));
        if (rows.isEmpty())
            return data(
                    List.of(p.t("bake.nothing", "date", day.toString())), facts, BAKE_PLAN, day.toString(), null, p);
        BigDecimal units = rows.stream().map(r -> dec(r.get("quantity"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        var lines = new ArrayList<String>();
        lines.add(p.t(
                "bake.head",
                "period",
                heading,
                "date",
                day.toString(),
                "products",
                count(rows.size()),
                "units",
                Report.quantity(units),
                "status",
                p.t("bake.status." + status.toLowerCase(Locale.ROOT))));
        lines.add(p.t(
                "bake.top",
                "list",
                p.list(rows.stream()
                        .limit(LIST)
                        .map(r -> p.t(
                                "bake.item",
                                "name",
                                Store.str(r, "name"),
                                "quantity",
                                quantity(r.get("quantity"), Store.str(r, "uom"))))
                        .toList())));
        var shortages = list(out.get("ingredients")).stream()
                .filter(r -> dec(r.get("short")).signum() > 0)
                .toList();
        if (!shortages.isEmpty())
            lines.add(p.t(
                    "bake.short",
                    "count",
                    count(shortages.size()),
                    "list",
                    p.list(shortages.stream()
                            .limit(LIST)
                            .map(r -> Store.str(r, "name"))
                            .toList())));
        var calendar = (Map<String, Object>) out.get("calendar");
        if (calendar != null && calendar.get("label") != null)
            lines.add(p.t("bake.calendar", "label", Store.str(calendar, "label")));
        facts.add(new Fact(p.t("fact.status"), p.t("bake.status." + status.toLowerCase(Locale.ROOT))));
        facts.add(new Fact(p.t("fact.products"), count(rows.size())));
        facts.add(new Fact(p.t("fact.units"), Report.quantity(units)));
        for (var r : rows.stream().limit(AssistantData.LIST).toList())
            facts.add(new Fact(Store.str(r, "name"), quantity(r.get("quantity"), Store.str(r, "uom"))));
        for (var r : shortages.stream().limit(AssistantData.LIST).toList())
            facts.add(new Fact(
                    p.t("label.ingredient_short", "name", Store.str(r, "name")),
                    quantity(r.get("short"), Store.str(r, "uom"))));
        return data(lines, facts, BAKE_PLAN, day.toString(), null, p);
    }

    private static Map<String, Object> line(Map<String, Object> l, String quantity) {
        var m = new java.util.LinkedHashMap<String, Object>();
        m.put("name", l.get("name"));
        m.put("uom", l.get("uom"));
        m.put("quantity", dec(l.get(quantity)));
        return m;
    }

    // ------------------------------------------------------------------ cake orders due

    private Data cakes(Actor a, Intent intent, AssistantPhrases p) {
        String no = closed(a, "/api/pos/pickups/monitor", p);
        if (no != null) return note(no, HOME, p);
        LocalDate today = Store.today();
        var window = Window.of(intent.periodPhrase(), Window.WEEK);
        String from = window.start(today) + "T00:00";
        String to = window.end(today).plusDays(1) + "T00:00";
        var monitor = pickups.monitor(a, "OPEN", "", "CAKE", "", "", 100, from, to);
        var items = list(monitor.get("items"));
        @SuppressWarnings("unchecked")
        var counts = (Map<String, Object>) monitor.get("counts");
        String cur = currency(a);
        String when = p.window(window, today);
        var facts = new ArrayList<Fact>();
        facts.add(new Fact(p.t("fact.period"), when));
        if (items.isEmpty()) return data(List.of(p.t("cakes.none", "window", when)), facts, CAKES, when, null, p);
        var lines = new ArrayList<String>();
        lines.add(p.t(
                "cakes.head",
                "count",
                count(items.size()) + (items.size() >= 100 ? "+" : ""),
                "window",
                when,
                "list",
                p.list(items.stream().limit(LIST).map(r -> cake(r, p)).toList())));
        BigDecimal balance =
                items.stream().map(r -> dec(r.get("balance_due"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (balance.signum() > 0) lines.add(p.t("cakes.balance", "amount", money(cur, balance)));
        long overdue = counts == null ? 0 : dec(counts.get("overdue")).longValue();
        if (overdue > 0) lines.add(p.t("cakes.overdue", "count", count(overdue)));
        facts.add(new Fact(p.t("fact.cake_orders"), count(items.size())));
        facts.add(new Fact(p.t("fact.balance_due"), money(cur, balance)));
        for (var r : items.stream().limit(AssistantData.LIST).toList())
            facts.add(new Fact(
                    Store.str(r, "number") + " · " + Store.str(r, "customer"),
                    pickupTime(r) + " · " + stage(r, p) + " · " + money(cur, r.get("balance_due"))));
        return data(lines, facts, CAKES, when, null, p);
    }

    private static String cake(Map<String, Object> r, AssistantPhrases p) {
        return p.t(
                "cakes.item",
                "number",
                Store.str(r, "number"),
                "customer",
                Store.str(r, "customer"),
                "when",
                pickupTime(r),
                "stage",
                stage(r, p));
    }

    private static String pickupTime(Map<String, Object> r) {
        return Objects.toString(r.get("pickup_at"), "").replace('T', ' ');
    }

    private static String stage(Map<String, Object> r, AssistantPhrases p) {
        String stage = Objects.toString(r.get("fulfilment_status"), "AWAITING_PRODUCTION");
        return switch (stage) {
            case "AWAITING_PRODUCTION", "IN_PRODUCTION", "READY" -> p.t("stage." + stage.toLowerCase(Locale.ROOT));
            default -> stage.toLowerCase(Locale.ROOT).replace('_', ' ');
        };
    }

    // ------------------------------------------------------------------ waste

    @SuppressWarnings("unchecked")
    private Data waste(Actor a, Intent intent, AssistantPhrases p) {
        String no = closed(a, "/api/waste/report", p);
        if (no != null) return note(no, HOME, p);
        LocalDate today = Store.today();
        var period = intent.period(today);
        if (period == null) return note(p.t("note.period"), WASTE, p);
        var report = waste.report(a, period.from().toString(), period.to().toString(), "day", null);
        var head = (Map<String, Object>) report.get("headline");
        String cur = currency(a);
        String during = p.during(period, today);
        String heading = p.period(period, today);
        var facts = new ArrayList<Fact>();
        facts.add(new Fact(p.t("fact.period"), heading));
        BigDecimal lost = dec(head.get("money_lost"));
        BigDecimal units = dec(head.get("waste_quantity"));
        if (lost.signum() == 0 && units.signum() == 0)
            return data(List.of(p.t("waste.none", "during", during)), facts, WASTE, heading, null, p);
        var lines = new ArrayList<String>();
        lines.add(p.t("waste.head", "during", during, "amount", money(cur, lost), "quantity", Report.quantity(units)));
        if (head.get("waste_pct") != null) lines.add(p.t("waste.pct", "pct", percent(head.get("waste_pct"))));
        var top = list(report.get("top"));
        if (!top.isEmpty())
            lines.add(p.t(
                    "waste.top",
                    "list",
                    p.list(top.stream()
                            .limit(3)
                            .map(r -> p.t(
                                    "waste.item",
                                    "name",
                                    Store.str(r, "name"),
                                    "quantity",
                                    quantity(r.get("waste_quantity"), Store.str(r, "uom")),
                                    "amount",
                                    money(cur, r.get("waste_value"))))
                            .toList())));
        BigDecimal change = head.get("change_pct") == null ? null : dec(head.get("change_pct"));
        if (change != null && change.signum() > 0) lines.add(p.t("waste.up", "pct", percent(change)));
        if (change != null && change.signum() < 0) lines.add(p.t("waste.down", "pct", percent(change.abs())));
        facts.add(new Fact(p.t("fact.waste_value"), money(cur, lost)));
        facts.add(new Fact(p.t("fact.waste_units"), Report.quantity(units)));
        if (head.get("waste_pct") != null) facts.add(new Fact(p.t("fact.waste_pct"), percent(head.get("waste_pct"))));
        facts.add(new Fact(p.t("fact.previous"), money(cur, head.get("previous_money_lost"))));
        for (var r : top)
            facts.add(new Fact(
                    Store.str(r, "name"),
                    quantity(r.get("waste_quantity"), Store.str(r, "uom")) + " · " + money(cur, r.get("waste_value"))));
        return data(lines, facts, WASTE, heading, null, p);
    }

    // ------------------------------------------------------------------ margin alerts

    private Data margins(Actor a, AssistantPhrases p) {
        String no = closed(a, "/api/bakery/margins", p);
        if (no != null) return note(no, HOME, p);
        if (!recipes(a)) return note(p.t("margin.norecipes"), MARGINS, p);
        var alerts = s.list("""
                SELECT i.sku,i.name,m.margin_pct,m.threshold_pct,m.cause
                FROM margin_alerts m JOIN items i ON i.tenant_id=m.tenant_id AND i.id=m.item_id
                WHERE m.tenant_id=? AND m.status='OPEN' ORDER BY m.margin_pct NULLS FIRST,m.raised_at DESC""", a.tenant());
        var facts = new ArrayList<Fact>();
        facts.add(new Fact(p.t("fact.margin_alerts"), count(alerts.size())));
        if (alerts.isEmpty()) return data(List.of(p.t("margin.none")), facts, MARGINS, null, null, p);
        var lines = List.of(p.t(
                "margin.head",
                "count",
                count(alerts.size()),
                "list",
                p.list(alerts.stream()
                        .limit(LIST)
                        .map(r -> p.t(
                                "margin.item",
                                "name",
                                Store.str(r, "name"),
                                "margin",
                                percent(r.get("margin_pct")),
                                "target",
                                percent(r.get("threshold_pct"))))
                        .toList())));
        for (var r : alerts.stream().limit(AssistantData.LIST).toList())
            facts.add(new Fact(
                    Store.str(r, "name") + " (" + Store.str(r, "sku") + ")",
                    p.t(
                                    "margin.fact",
                                    "margin",
                                    percent(r.get("margin_pct")),
                                    "target",
                                    percent(r.get("threshold_pct")))
                            + (r.get("cause") == null ? "" : " · " + Store.str(r, "cause"))));
        return data(lines, facts, MARGINS, null, null, p);
    }

    // ------------------------------------------------------------------ payments to verify

    private Data transfers(Actor a, AssistantPhrases p) {
        String no = closed(a, "/api/pos/bank-transfers", p);
        if (no != null) return note(no, HOME, p);
        var items =
                list(transfers.list(a, "PENDING", null, null, null, 200, null).get("items"));
        String cur = currency(a);
        var facts = new ArrayList<Fact>();
        facts.add(new Fact(p.t("fact.pending"), count(items.size())));
        if (items.isEmpty()) return data(List.of(p.t("verify.none")), facts, TRANSFERS, null, null, p);
        BigDecimal total = items.stream().map(r -> dec(r.get("amount"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        long overdue = items.stream()
                .filter(r -> Boolean.TRUE.equals(r.get("overdue")))
                .count();
        String oldest = items.stream()
                .map(r -> Store.str(r, "business_date"))
                .filter(Objects::nonNull)
                .min(String::compareTo)
                .orElse(null);
        var lines = new ArrayList<String>();
        lines.add(p.t(
                "verify.head",
                "count",
                count(items.size()) + (items.size() >= 200 ? "+" : ""),
                "amount",
                money(cur, total)));
        if (overdue > 0) lines.add(p.t("verify.overdue", "count", count(overdue)));
        if (oldest != null) lines.add(p.t("verify.oldest", "date", oldest));
        facts.add(new Fact(p.t("fact.pending_amount"), money(cur, total)));
        facts.add(new Fact(p.t("fact.past_due"), count(overdue)));
        for (var r : items.stream().limit(AssistantData.LIST).toList())
            facts.add(new Fact(
                    Store.str(r, "number") + " · " + Store.str(r, "register_code"),
                    p.t(
                            "verify.item",
                            "method",
                            Store.str(r, "method_name"),
                            "amount",
                            money(cur, r.get("amount")),
                            "date",
                            Store.str(r, "business_date"))));
        return data(lines, facts, TRANSFERS, null, null, p);
    }

    // ------------------------------------------------------------------ branches

    private Data branches(Actor a, Intent intent, AssistantPhrases p) {
        String no = closed(a, "/api/branches/performance", p);
        if (no != null) return note(no, HOME, p);
        LocalDate today = Store.today();
        var period = intent.period(today);
        if (period == null) return note(p.t("note.period"), BRANCHES, p);
        var out = branches.performance(a, period.from().toString(), period.to().toString(), null);
        var rows = new ArrayList<>(list(out.get("branches")));
        rows.sort(Comparator.comparing((Map<String, Object> r) -> dec(r.get("net_sales")))
                .reversed());
        String cur = currency(a);
        String heading = p.period(period, today);
        String during = p.during(period, today);
        var facts = new ArrayList<Fact>();
        facts.add(new Fact(p.t("fact.period"), heading));
        facts.add(new Fact(p.t("fact.covers"), p.t("fact.all_branches")));
        if (rows.isEmpty()) return data(List.of(p.t("branches.none")), facts, BRANCHES, heading, null, p);
        for (var r : rows)
            facts.add(new Fact(
                    Store.str(r, "name"),
                    p.t(
                            "branches.fact",
                            "amount",
                            money(cur, r.get("net_sales")),
                            "receipts",
                            count(r.get("receipts")),
                            "waste",
                            money(cur, r.get("waste_value")))));
        if (rows.size() == 1)
            return data(
                    List.of(p.t(
                            "branches.single",
                            "name",
                            Store.str(rows.getFirst(), "name"),
                            "amount",
                            money(cur, rows.getFirst().get("net_sales")),
                            "during",
                            during)),
                    facts,
                    BRANCHES,
                    heading,
                    null,
                    p);
        var lines = new ArrayList<String>();
        lines.add(p.t(
                "branches.head",
                "during",
                during,
                "list",
                p.list(rows.stream()
                        .map(r -> p.t(
                                "branches.item",
                                "name",
                                Store.str(r, "name"),
                                "amount",
                                money(cur, r.get("net_sales"))))
                        .toList())));
        if (dec(rows.getFirst().get("net_sales")).compareTo(dec(rows.get(1).get("net_sales"))) > 0)
            lines.add(p.t("branches.lead", "name", Store.str(rows.getFirst(), "name")));
        var wasted = rows.stream()
                .filter(r -> dec(r.get("waste_value")).signum() > 0)
                .toList();
        if (!wasted.isEmpty())
            lines.add(p.t(
                    "branches.waste",
                    "list",
                    p.list(wasted.stream()
                            .map(r -> p.t(
                                    "branches.item",
                                    "name",
                                    Store.str(r, "name"),
                                    "amount",
                                    money(cur, r.get("waste_value"))))
                            .toList())));
        return data(lines, facts, BRANCHES, heading, null, p);
    }

    // ------------------------------------------------------------------ wholesale credit

    private Data wholesale(Actor a, AssistantPhrases p) {
        String no = closed(a, "/api/wholesale/customers", p);
        if (no != null) return note(no, HOME, p);
        if (!FieldAccess.sees(a, FieldAccess.Group.SALES_PRICE))
            return note(p.t("note.role", "role", role(a)), HOME, p);
        var customers = list(FieldAccess.redact(a, "/api/wholesale/customers", wholesale.customers(a))).stream()
                .filter(r -> Boolean.TRUE.equals(r.get("active")))
                .toList();
        String cur = currency(a);
        var facts = new ArrayList<Fact>();
        facts.add(new Fact(p.t("fact.customers"), count(customers.size())));
        if (customers.isEmpty()) return data(List.of(p.t("wholesale.none")), facts, WHOLESALE, null, null, p);
        var ids = new HashSet<String>();
        BigDecimal owed = BigDecimal.ZERO;
        for (var r : customers) {
            ids.add(Store.str(r, "id"));
            owed = owed.add(dec(credit(r).get("receivables")));
        }
        BigDecimal overdue = null;
        var late = new java.util.HashMap<String, BigDecimal>();
        if (closed(a, "/api/receivables/customers", p) == null) {
            overdue = BigDecimal.ZERO;
            for (var r : list(receivables
                    .ageing(a, Store.today().toString(), null, false, 500, null)
                    .get("items"))) {
                if (!ids.contains(Store.str(r, "customer_id"))) continue;
                late.put(Store.str(r, "customer_id"), dec(r.get("overdue")));
                overdue = overdue.add(dec(r.get("overdue")));
            }
        }
        facts.add(new Fact(p.t("fact.owed"), money(cur, owed)));
        if (overdue != null) facts.add(new Fact(p.t("fact.overdue"), money(cur, overdue)));
        var lines = new ArrayList<String>();
        if (owed.signum() == 0) lines.add(p.t("wholesale.zero"));
        else if (overdue == null) lines.add(p.t("wholesale.owed", "amount", money(cur, owed)));
        else if (overdue.signum() > 0)
            lines.add(p.t("wholesale.head", "amount", money(cur, owed), "overdue", money(cur, overdue)));
        else lines.add(p.t("wholesale.head_current", "amount", money(cur, owed)));
        var over = customers.stream()
                .filter(r -> Boolean.TRUE.equals(credit(r).get("over_limit"))
                        || Boolean.TRUE.equals(credit(r).get("on_hold")))
                .toList();
        if (!over.isEmpty())
            lines.add(p.t(
                    "wholesale.limit",
                    "count",
                    count(over.size()),
                    "list",
                    p.list(over.stream()
                            .limit(LIST)
                            .map(r -> p.t(
                                    "wholesale.item",
                                    "name",
                                    Store.str(r, "name"),
                                    "amount",
                                    money(cur, credit(r).get("exposure"))))
                            .toList())));
        var owing = new ArrayList<>(customers.stream()
                .filter(r -> dec(credit(r).get("receivables")).signum() > 0)
                .toList());
        owing.sort(Comparator.comparing((Map<String, Object> r) -> dec(credit(r).get("receivables")))
                .reversed());
        for (var r : owing.stream().limit(AssistantData.LIST).toList()) {
            BigDecimal mine = late.get(Store.str(r, "id"));
            facts.add(new Fact(
                    Store.str(r, "name"),
                    money(cur, credit(r).get("receivables"))
                            + (mine == null || mine.signum() == 0
                                    ? ""
                                    : " · " + p.t("wholesale.overdue_part", "amount", money(cur, mine)))));
        }
        return data(lines, facts, WHOLESALE, null, null, p);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> credit(Map<String, Object> customer) {
        var credit = customer.get("credit");
        return credit instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    // ------------------------------------------------------------------ helpers

    private static Data data(
            List<String> lines, List<Fact> facts, Source source, String period, String covers, AssistantPhrases p) {
        return new Data(String.join(" ", lines), List.copyOf(facts), List.of(source), period, covers, true).in(p.tag());
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Object value) {
        return value instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }
}
