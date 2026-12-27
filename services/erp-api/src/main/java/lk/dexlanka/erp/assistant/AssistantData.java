package lk.dexlanka.erp.assistant;

import static lk.dexlanka.erp.assistant.Report.count;
import static lk.dexlanka.erp.assistant.Report.dec;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import lk.dexlanka.erp.assistant.AssistantEvidence.Fact;
import lk.dexlanka.erp.assistant.AssistantEvidence.Source;
import lk.dexlanka.erp.assistant.AssistantIntents.Intent;
import lk.dexlanka.erp.inventory.InventoryQuery;
import lk.dexlanka.erp.manufacturing.ManufacturingQuery;
import lk.dexlanka.erp.payables.PayablesQuery;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.FieldAccess;
import lk.dexlanka.erp.platform.ModuleCatalog;
import lk.dexlanka.erp.platform.ReadAccess;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import lk.dexlanka.erp.pos.PosQuery;
import lk.dexlanka.erp.receivables.StatementQuery;
import lk.dexlanka.erp.sales.SalesQuery;
import lk.dexlanka.erp.serials.SerialQuery;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Deterministic answers to the common data questions ({@link AssistantIntents}). Every figure is computed here, from the
 * same reads and the same role, module, field and warehouse rules as the screens it names; a model may only rephrase
 * the result, and {@link NumberCheck} rejects a rephrasing whose numbers are not in it.
 *
 * <p>Each read is gated like the HTTP route it mirrors: {@link ReadAccess} for the role, the module catalog and the
 * workspace's {@link Entitlements} for the plan, {@link FieldAccess} for cost and price fields and {@link WarehouseScope}
 * for warehouse-scoped accounts.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class AssistantData {
    static final int LIST = 8;
    private static final Set<String> REORDER_ROLES = Set.of("ADMIN", "PLANNER", "WAREHOUSE");
    private static final String STOCK_ROWS = """
            SELECT i.id,i.sku,i.name,i.uom,
                   COALESCE(SUM(b.quantity),0) AS on_hand,
                   COALESCE(SUM(b.quantity) FILTER (WHERE l.status='RELEASED'),0) AS released,
                   COALESCE(SUM(b.quantity) FILTER (WHERE l.status='QUARANTINE'),0) AS quarantine,
                   COALESCE(SUM(b.quantity) FILTER (WHERE l.status='REJECTED'),0) AS rejected,
                   COALESCE(SUM(b.reserved),0) AS reserved,
                   COALESCE(SUM(b.quantity-b.reserved) FILTER (WHERE l.status='RELEASED'),0) AS available,
                   COUNT(l.id) FILTER (WHERE b.quantity>0) AS lots
            FROM items i
            LEFT JOIN lots l ON l.tenant_id=i.tenant_id AND in_company(l.company_id) AND l.item_id=i.id
                 AND (?::text IS NULL OR l.warehouse_id=?)
                 AND COALESCE(l.warehouse_id = ANY(?::text[]), true)
            LEFT JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
            WHERE i.tenant_id=? AND i.id = ANY(?::text[])
            GROUP BY i.id,i.sku,i.name,i.uom
            ORDER BY i.name""";
    private static final String REORDER_ROWS = """
            WITH rows AS (
                SELECT l.item_id,l.warehouse_id,w.name AS warehouse,l.min_qty,l.reorder_point,
                       COALESCE(st.on_hand,0)-COALESCE(st.reserved,0) AS available
                FROM item_stock_levels l
                JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id AND w.active
                JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                LEFT JOIN LATERAL (
                    SELECT SUM(b.quantity) AS on_hand,SUM(b.reserved) AS reserved
                    FROM lots lt JOIN stock_balances b ON b.tenant_id=lt.tenant_id AND in_company(b.company_id) AND b.lot_id=lt.id
                    WHERE lt.tenant_id=l.tenant_id AND in_company(lt.company_id) AND lt.item_id=l.item_id AND lt.warehouse_id=l.warehouse_id
                      AND lt.status IN ('RELEASED','QUARANTINE')) st ON true
                WHERE l.tenant_id=? AND i.active AND i.purchasable AND i.lifecycle_status='ACTIVE'
                UNION ALL
                SELECT i.id,NULL,NULL,i.reorder_level,COALESCE(i.reorder_point,i.reorder_level),
                       COALESCE(st.on_hand,0)-COALESCE(st.reserved,0)
                FROM items i
                LEFT JOIN LATERAL (
                    SELECT SUM(b.quantity) AS on_hand,SUM(b.reserved) AS reserved
                    FROM lots lt JOIN stock_balances b ON b.tenant_id=lt.tenant_id AND in_company(b.company_id) AND b.lot_id=lt.id
                    WHERE lt.tenant_id=i.tenant_id AND in_company(lt.company_id) AND lt.item_id=i.id AND lt.status IN ('RELEASED','QUARANTINE')) st ON true
                WHERE i.tenant_id=? AND i.active AND i.purchasable AND i.lifecycle_status='ACTIVE'
                  AND item_type_is_stocked(i.type) AND (COALESCE(i.reorder_point,0)>0 OR i.reorder_level>0)
                  AND NOT EXISTS (SELECT 1 FROM item_stock_levels x WHERE x.tenant_id=i.tenant_id AND x.item_id=i.id)
            )
            SELECT r.item_id,r.warehouse_id,r.warehouse,r.min_qty,r.reorder_point,r.available,
                   i.sku,i.name,i.uom
            FROM rows r JOIN items i ON i.tenant_id=? AND i.id=r.item_id
            WHERE r.available<=r.reorder_point
            ORDER BY r.reorder_point-r.available DESC,i.sku,r.warehouse""";

    private final Store s;
    private final Entitlements entitlements;
    private final ModuleCatalog catalog;
    private final WarehouseScope scope;
    private final InventoryQuery inventory;
    private final SalesQuery sales;
    private final StatementQuery receivables;
    private final PayablesQuery payables;
    private final PosQuery pos;
    private final SerialQuery serials;
    private final ManufacturingQuery orders;
    private final OwnerAnswers owner;

    /**
     * A deterministic answer. {@code context} is the question it really answered when that differs from the one asked
     * (the next turn's context). {@code figures} is false for notes (no access, not in the plan, nothing found): those
     * carry no business numbers and need no model. {@code language} (V134) is the tag of the language the summary is
     * written in: {@code en}, or {@code si} and {@code si-Latn} from the {@link AssistantPhrases} templates.
     */
    record Data(
            String summary,
            List<Fact> facts,
            List<Source> sources,
            String period,
            String warehouse,
            boolean figures,
            List<String> suggestions,
            String context,
            String language) {
        Data(String summary, List<Fact> facts, List<Source> sources, String period, String warehouse, boolean figures) {
            this(summary, facts, sources, period, warehouse, figures, List.of(), null, "en");
        }

        Data(
                String summary,
                List<Fact> facts,
                List<Source> sources,
                String period,
                String warehouse,
                boolean figures,
                List<String> suggestions,
                String context) {
            this(summary, facts, sources, period, warehouse, figures, suggestions, context, "en");
        }

        Data answering(String question) {
            return new Data(summary, facts, sources, period, warehouse, figures, suggestions, question, language);
        }

        /** V134: the answer in language {@code tag}, its first letter a capital ("ada …" starts a sentence). */
        Data in(String tag) {
            String text = summary == null || summary.isEmpty() || !Character.isLowerCase(summary.charAt(0))
                    ? summary
                    : Character.toUpperCase(summary.charAt(0)) + summary.substring(1);
            return new Data(text, facts, sources, period, warehouse, figures, suggestions, context, tag);
        }
    }

    private record Gate(boolean open, String reason) {}

    AssistantData(
            Store s,
            Entitlements entitlements,
            ModuleCatalog catalog,
            WarehouseScope scope,
            InventoryQuery inventory,
            SalesQuery sales,
            StatementQuery receivables,
            PayablesQuery payables,
            PosQuery pos,
            SerialQuery serials,
            ManufacturingQuery orders,
            OwnerAnswers owner) {
        this.s = s;
        this.entitlements = entitlements;
        this.catalog = catalog;
        this.scope = scope;
        this.inventory = inventory;
        this.sales = sales;
        this.receivables = receivables;
        this.payables = payables;
        this.pos = pos;
        this.serials = serials;
        this.orders = orders;
        this.owner = owner;
    }

    Data answer(Actor a, Intent intent) {
        return answer(a, intent, AssistantLanguage.ENGLISH);
    }

    /**
     * V134: the owner questions and the sales, takings, top sellers, low stock and expiry answers are written in the
     * question's language from the {@link AssistantPhrases} templates (English, Sinhala, Singlish); the other answers
     * stay in English.
     */
    Data answer(Actor a, Intent intent, AssistantLanguage language) {
        var p = AssistantPhrases.of(language);
        try {
            if (intent.type().owner()) return owner.answer(a, intent, p);
            return switch (intent.type()) {
                case STOCK_ON_HAND -> stock(a, intent);
                case BELOW_REORDER -> belowReorder(a, intent, p);
                case SALES_TOTAL -> salesTotal(a, intent, p);
                case OPEN_SALES_ORDERS -> openSalesOrders(a);
                case OVERDUE_RECEIVABLES -> receivables(a);
                case OVERDUE_PAYABLES -> payables(a);
                case TOP_SELLING -> topSelling(a, intent, p);
                case POS_TAKINGS -> posTakings(a, intent, p);
                case EXPIRING_LOTS -> expiring(a, intent, p);
                case SERIAL_LOOKUP -> serial(a, intent);
                case PRODUCTION_IN_PROGRESS -> production(a);
                default -> throw new IllegalArgumentException("Unknown question " + intent.type());
            };
        } catch (AccessDeniedException e) {
            return p.english()
                    ? note("Your role cannot open these figures. Ask an administrator if you need them.", HOME)
                    : OwnerAnswers.note(p.t("note.role", "role", role(a)), HOME, p);
        } catch (ResponseStatusException e) {
            return p.english()
                    ? note("I could not read that from your workspace. Check the page directly.", HOME)
                    : OwnerAnswers.note(p.t("note.unreadable"), HOME, p);
        }
    }

    // ------------------------------------------------------------------ gates

    private static final Source HOME = new Source("Overview", "/", null);

    /** The role and plan check of the HTTP route {@code path}, with the reason when closed. */
    private Gate gate(Actor a, String path, String what) {
        var module = catalog.moduleFor(path);
        if (module.isPresent()
                && !entitlements.of(a.tenant()).includes(module.get().code()))
            return new Gate(
                    false,
                    module.get().label() + " is not part of your workspace's plan, so there are no " + what
                            + " to show. Ask your service provider if you need it.");
        if (!ReadAccess.allows(a.role(), path))
            return new Gate(
                    false,
                    "Your role (" + role(a) + ") cannot see " + what + ". Ask an administrator if you need them.");
        return new Gate(true, null);
    }

    private boolean included(Actor a, String module) {
        return entitlements.of(a.tenant()).includes(module);
    }

    private static String role(Actor a) {
        return a.role().charAt(0) + a.role().substring(1).toLowerCase(Locale.ROOT);
    }

    private static Data note(String text, Source source) {
        return new Data(text, List.of(), List.of(source), null, null, false);
    }

    private String currency(Actor a) {
        return Objects.toString(
                s.one("SELECT currency FROM tenants WHERE id=?", a.tenant()).get("currency"), "");
    }

    private static String today() {
        return ReportPeriod.day(Store.today());
    }

    // ------------------------------------------------------------------ stock

    private record Place(String id, String name) {}

    /** "other than raw material": the follow-up "and in the other warehouse?". */
    private static final Pattern OTHER_WAREHOUSE = Pattern.compile("^other(?: than (?<than>.+))?$");

    /** The warehouse a free-text place names (name or code), or null. */
    private Place warehouse(Actor a, String place) {
        if (place == null || place.isBlank()) return null;
        String term = place.strip()
                .replaceAll("(?i)\\s*\\b(?:warehouse|store|stores|godown)\\b\\s*", " ")
                .strip();
        if (term.isEmpty()) return null;
        var rows = s.list("""
                SELECT id,name FROM warehouses
                WHERE tenant_id=? AND (lower(name)=lower(?) OR lower(code)=lower(?) OR name ILIKE ? OR code ILIKE ?)
                ORDER BY (lower(name)=lower(?) OR lower(code)=lower(?)) DESC,active DESC,name LIMIT 2""", a.tenant(), term, term, "%" + like(term) + "%", "%" + like(term) + "%", term, term);
        if (rows.isEmpty()) return null;
        return new Place(Store.str(rows.getFirst(), "id"), Store.str(rows.getFirst(), "name"));
    }

    private Data stock(Actor a, Intent intent) {
        var gate = gate(a, "/api/inventory/lots", "stock figures");
        if (!gate.open()) return note(gate.reason(), HOME);
        var visible = scope.snapshot(a);
        String named = intent.place();
        String item = intent.item();
        var other = OTHER_WAREHOUSE.matcher(named == null ? "" : named);
        if (other.matches()) {
            var rest = otherWarehouses(a, other.group("than"));
            if (rest.size() != 1) return whichWarehouse(intent, rest);
            named = rest.getFirst();
        }
        Place place = warehouse(a, named);
        // Singlish puts the place before the item with no "in": "raw material warehouse PET resin".
        if (place == null && item == null && named != null) {
            var split = split(a, named);
            if (split != null) {
                item = split.item();
                place = split.place();
            }
        } else if (place == null
                && named == null
                && item != null
                && items(a, item).isEmpty()) {
            var split = split(a, item);
            if (split != null) {
                item = split.item();
                place = split.place();
            }
        }
        if (named != null && place == null) return unknownWarehouse(a, intent);
        if (place != null) visible.requireWarehouse(place.id());
        var data = stockIn(a, visible, item, place, intent.byWarehouse());
        // "the other warehouse" and a place found inside the item: the next follow-up starts from what was answered.
        boolean wasOther = intent.place() != null && intent.place().startsWith("other");
        if (place == null || (Objects.equals(item, intent.item()) && !wasOther)) return data;
        return data.answering(
                intent.withItem(item).withPlace(briefName(place.name())).canonical());
    }

    private Data stockIn(Actor a, WarehouseScope.Snapshot visible, String item, Place place, boolean byWarehouse) {
        String where = place == null ? "all warehouses" : place.name();
        String asOf = "as of " + today();
        if (item == null) return stockOverview(a, place, where, asOf, byWarehouse);

        var matches = items(a, item);
        if (matches.isEmpty()) {
            return note(
                    "I could not find an item matching “" + item + "”. Try the SKU or the name as it appears on "
                            + "Products & materials.",
                    Sources.INVENTORY_LOTS);
        }
        var ids = matches.stream().map(r -> Store.str(r, "id")).toArray(String[]::new);
        var rows = s.list(
                STOCK_ROWS,
                place == null ? null : place.id(),
                place == null ? null : place.id(),
                visible.warehouseIds(),
                a.tenant(),
                new org.springframework.jdbc.support.SqlArrayValue("text", (Object[]) ids));
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("Period", "Current stock, " + asOf));
        facts.add(new Fact("Warehouse", capital(where)));
        String summary;
        if (rows.size() == 1) {
            var r = rows.getFirst();
            String unit = Store.str(r, "uom");
            summary = Store.str(r, "name") + " (" + Store.str(r, "sku") + "): " + qty(r.get("on_hand"), unit)
                    + " on hand in " + where + ", " + qty(r.get("available"), unit) + " available to use (" + asOf
                    + ").";
            facts.add(new Fact("On hand", qty(r.get("on_hand"), unit)));
            facts.add(new Fact("Released", qty(r.get("released"), unit)));
            if (dec(r.get("quarantine")).signum() > 0)
                facts.add(new Fact("In quarantine", qty(r.get("quarantine"), unit)));
            if (dec(r.get("rejected")).signum() > 0) facts.add(new Fact("Rejected", qty(r.get("rejected"), unit)));
            facts.add(new Fact("Reserved", qty(r.get("reserved"), unit)));
            facts.add(new Fact("Available (released, not reserved)", qty(r.get("available"), unit)));
            facts.add(new Fact("Lots with stock", count(r.get("lots"))));
            if (place == null && dec(r.get("on_hand")).signum() > 0) {
                var held = byWarehouse(a, Store.str(r, "id"), unit, visible);
                if (byWarehouse) {
                    facts.addAll(held);
                    summary += " Held in "
                            + String.join(
                                    ", ",
                                    held.stream()
                                            .map(f -> f.label().substring("In ".length()))
                                            .toList())
                            + ".";
                } else if (held.size() > 1) facts.addAll(held);
            }
        } else {
            summary = matches.size() + (matches.size() > LIST ? "+" : "") + " items match “" + item
                    + "”. Stock on hand in " + where + " (" + asOf + "):";
            for (var r : rows)
                facts.add(new Fact(
                        Store.str(r, "name") + " (" + Store.str(r, "sku") + ")",
                        qty(r.get("on_hand"), Store.str(r, "uom")) + " on hand, "
                                + qty(r.get("available"), Store.str(r, "uom")) + " available"));
            if (matches.size() > LIST) summary += " Showing the first " + LIST + "; add more of the name to narrow it.";
        }
        return new Data(summary, List.copyOf(facts), List.of(Sources.INVENTORY_LOTS), asOf, where, true);
    }

    private List<Fact> byWarehouse(Actor a, String itemId, String unit, WarehouseScope.Snapshot visible) {
        var rows = s.list("""
                SELECT w.name,COALESCE(SUM(b.quantity),0) AS on_hand,
                       COALESCE(SUM(b.quantity-b.reserved) FILTER (WHERE l.status='RELEASED'),0) AS available
                FROM lots l JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=? AND b.quantity>0 AND COALESCE(l.warehouse_id = ANY(?::text[]), true)
                GROUP BY w.name ORDER BY SUM(b.quantity) DESC,w.name LIMIT 6""", a.tenant(), itemId, visible.warehouseIds());
        return rows.stream()
                .map(r -> new Fact(
                        "In " + Store.str(r, "name"),
                        qty(r.get("on_hand"), unit) + " on hand, " + qty(r.get("available"), unit) + " available"))
                .toList();
    }

    private Data stockOverview(Actor a, Place place, String where, String asOf, boolean byWarehouse) {
        var visible = scope.snapshot(a);
        boolean values = FieldAccess.sees(a, FieldAccess.Group.STOCK_VALUE);
        var rows = s.list(
                """
                SELECT w.name,COUNT(DISTINCT l.item_id) AS items,COUNT(l.id) AS lots,
                       COALESCE(SUM(b.value_amount),0) AS value,
                       COUNT(l.id) FILTER (WHERE l.status='QUARANTINE') AS quarantine_lots
                FROM lots l JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND b.quantity>0 AND (?::text IS NULL OR l.warehouse_id=?)
                  AND COALESCE(l.warehouse_id = ANY(?::text[]), true)
                GROUP BY w.name ORDER BY w.name""",
                a.tenant(),
                place == null ? null : place.id(),
                place == null ? null : place.id(),
                visible.warehouseIds());
        long items = s.db().queryForObject(
                        """
                        SELECT COUNT(DISTINCT l.item_id) FROM lots l
                        JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND b.quantity>0 AND (?::text IS NULL OR l.warehouse_id=?)
                          AND COALESCE(l.warehouse_id = ANY(?::text[]), true)""",
                        Long.class,
                        a.tenant(),
                        place == null ? null : place.id(),
                        place == null ? null : place.id(),
                        visible.warehouseIds());
        String cur = values ? currency(a) : null;
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("Period", "Current stock, " + asOf));
        facts.add(new Fact("Warehouse", capital(where)));
        BigDecimal total = BigDecimal.ZERO;
        long lots = 0;
        for (var r : rows) {
            total = total.add(dec(r.get("value")));
            lots += ((Number) r.get("lots")).longValue();
            facts.add(new Fact(
                    Store.str(r, "name"),
                    plural(r.get("items"), "item") + " in " + plural(r.get("lots"), "lot")
                            + (values ? ", stock value " + Report.money(cur, r.get("value")) : "")));
        }
        if (rows.isEmpty())
            return new Data(
                    "There is no stock on hand in " + where + " (" + asOf + ").",
                    List.copyOf(facts),
                    List.of(Sources.INVENTORY_LOTS),
                    asOf,
                    where,
                    true);
        String summary = "You hold stock of " + plural(items, "item") + " in " + plural(lots, "lot") + " across "
                + plural(rows.size(), "warehouse") + " (" + where + ", " + asOf
                + ")" + (values ? ", worth " + Report.money(cur, total) + " at cost." : ".")
                + " Ask for one item, for example “How much PET resin do we have?”, to see its quantity.";
        if (byWarehouse) summary = summary.replace(" Ask for one item", " Name an item");
        var names = place == null ? warehouseList(a) : List.<String>of();
        var next = names.size() < 2
                ? List.<String>of()
                : names.stream()
                        .limit(4)
                        .map(n -> "Show stock in the " + asWarehouse(n))
                        .toList();
        return new Data(summary, List.copyOf(facts), List.of(Sources.INVENTORY_LOTS), asOf, where, true, next, null);
    }

    /** Active items whose SKU or name matches, best match first (at most {@link #LIST} + 1). */
    private List<Map<String, Object>> items(Actor a, String term) {
        String t = term.strip();
        String singular = t.endsWith("s") && t.length() > 3 ? t.substring(0, t.length() - 1) : t;
        var words = List.of(t.split("\\s+"));
        var allWords = new org.springframework.jdbc.support.SqlArrayValue(
                "text", (Object[]) words.stream().map(w -> "%" + like(w) + "%").toArray(String[]::new));
        var exact = s.list(
                """
                SELECT id,sku,name FROM items
                WHERE tenant_id=? AND active
                  AND (lower(sku)=lower(?) OR name ILIKE ? OR sku ILIKE ? OR name ILIKE ?
                       OR name ILIKE ALL (?::text[]))
                ORDER BY (lower(sku)=lower(?)) DESC,(lower(name)=lower(?)) DESC,
                         (name ILIKE ?) DESC,length(name),name
                LIMIT ?""",
                a.tenant(),
                t,
                "%" + like(t) + "%",
                "%" + like(t) + "%",
                "%" + like(singular) + "%",
                allWords,
                t,
                t,
                like(t) + "%",
                LIST + 1);
        return exact.isEmpty() ? similarItems(a, words) : exact;
    }

    /**
     * Items whose name has a word close to each word asked for ("pet resn" finds "PET resin · food grade"): at most one
     * letter off, two for long words, or a prefix of at least four letters. Best (fewest corrections) first.
     */
    private List<Map<String, Object>> similarItems(Actor a, List<String> words) {
        var asked = words.stream()
                .map(w -> w.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""))
                .filter(w -> w.length() >= 3)
                .toList();
        if (asked.isEmpty()) return List.of();
        var scored = new ArrayList<Map.Entry<Integer, Map<String, Object>>>();
        for (var r : s.list(
                "SELECT id,sku,name FROM items WHERE tenant_id=? AND active ORDER BY name LIMIT 5000", a.tenant())) {
            var tokens = (Store.str(r, "name") + " " + Store.str(r, "sku"))
                    .toLowerCase(Locale.ROOT)
                    .split("[^a-z0-9]+");
            int total = 0;
            boolean all = true;
            for (String w : asked) {
                int best = Integer.MAX_VALUE;
                int allowed = w.length() >= 7 ? 2 : 1;
                for (String token : tokens) {
                    if (token.isEmpty()) continue;
                    if (token.equals(w) || (w.length() >= 4 && token.startsWith(w))) {
                        best = 0;
                        break;
                    }
                    if (Math.abs(token.length() - w.length()) <= allowed)
                        best = Math.min(best, AssistantScope.distance(w, token, allowed));
                }
                if (best > allowed) {
                    all = false;
                    break;
                }
                total += best;
            }
            if (all) scored.add(Map.entry(total, r));
        }
        scored.sort(Comparator.comparingInt((Map.Entry<Integer, Map<String, Object>> x) -> x.getKey())
                .thenComparing(x -> Store.str(x.getValue(), "name").length()));
        return scored.stream().limit(LIST + 1).map(Map.Entry::getValue).toList();
    }

    /** The names of the active warehouses this user can see, for follow-ups and suggestions. */
    List<String> warehouseList(Actor a) {
        var visible = scope.snapshot(a);
        return s
                .list(
                        "SELECT name FROM warehouses WHERE tenant_id=? AND active AND COALESCE(id = ANY(?::text[]), true) ORDER BY name LIMIT 12",
                        a.tenant(),
                        visible.warehouseIds())
                .stream()
                .map(r -> Store.str(r, "name"))
                .toList();
    }

    private String warehouseNames(Actor a) {
        var names = warehouseList(a);
        return names.isEmpty() ? "not set up yet" : String.join(", ", names);
    }

    private List<String> otherWarehouses(Actor a, String than) {
        Place current = warehouse(a, than);
        return warehouseList(a).stream()
                .filter(n -> current == null || !n.equals(current.name()))
                .toList();
    }

    private Data whichWarehouse(Intent intent, List<String> names) {
        if (names.isEmpty()) return note("There is no other warehouse to look in.", Sources.INVENTORY_WAREHOUSES);
        String about = intent.type() == AssistantIntents.Type.BELOW_REORDER
                ? "the reorder list"
                : intent.item() == null ? "stock" : intent.item();
        String choices = names.size() == 1
                ? names.getFirst()
                : String.join(", ", names.subList(0, names.size() - 1)) + " or " + names.getLast();
        return new Data(
                "Which warehouse do you mean for " + about + ": " + choices + "?",
                List.of(),
                List.of(Sources.INVENTORY_LOTS),
                null,
                null,
                false,
                names.stream().limit(4).map(n -> ask(intent, n)).toList(),
                null);
    }

    private Data unknownWarehouse(Actor a, Intent intent) {
        return new Data(
                "I could not find a warehouse called “" + intent.place() + "”. Your warehouses are " + warehouseNames(a)
                        + ". Ask again with one of these names.",
                List.of(),
                List.of(Sources.INVENTORY_WAREHOUSES),
                null,
                null,
                false,
                warehouseList(a).stream().limit(4).map(n -> ask(intent, n)).toList(),
                null);
    }

    /** The same question about one warehouse, as a suggestion {@link AssistantIntents#detect} reads. */
    private static String ask(Intent intent, String warehouse) {
        String place = asWarehouse(warehouse);
        if (intent.type() == AssistantIntents.Type.BELOW_REORDER)
            return "Which items are below their reorder point in the " + place + "?";
        return intent.item() == null
                ? "Show stock in the " + place
                : "How much " + intent.item() + " do we have in the " + place + "?";
    }

    private static String asWarehouse(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".*\\b(?:warehouse|store|stores|godown)\\b.*")
                ? name
                : name + " warehouse";
    }

    /** "Raw material warehouse" as a question names it: "raw material". */
    private static String briefName(String name) {
        return name.toLowerCase(Locale.ROOT)
                .replaceAll("\\s*\\b(?:warehouse|store|stores|godown)\\b\\s*", " ")
                .strip();
    }

    private record Split(String item, Place place) {}

    private Split split(Actor a, String text) {
        for (String name : warehouseList(a)) {
            String full = name.toLowerCase(Locale.ROOT);
            String brief = briefName(name);
            if (brief.isEmpty()) continue;
            var m = Pattern.compile("\\b(?:" + Pattern.quote(full) + "|" + Pattern.quote(brief)
                            + "(?: (?:warehouse|store|godown))?)\\b")
                    .matcher(text);
            if (!m.find()) continue;
            String rest = (text.substring(0, m.start()) + " " + text.substring(m.end()))
                    .replaceAll("\\s+", " ")
                    .strip()
                    .replaceAll("^(?:in|at|from|of|the)\\b\\s*|\\s*\\b(?:in|at|from|of|the)$", "")
                    .strip();
            return new Split(rest.isEmpty() ? null : rest, warehouse(a, name));
        }
        return null;
    }

    // ------------------------------------------------------------------ reorder

    private Data belowReorder(Actor a, Intent intent, AssistantPhrases p) {
        if (!included(a, "INVENTORY"))
            return p.english()
                    ? note(gate(a, "/api/inventory/lots", "reorder figures").reason(), HOME)
                    : OwnerAnswers.note(owner.closed(a, "/api/inventory/lots", p), HOME, p);
        if (!REORDER_ROLES.contains(a.role()))
            return p.english()
                    ? note(
                            "Reorder levels are shown to planners, warehouse users and administrators. Your role ("
                                    + role(a) + ") cannot see them.",
                            HOME)
                    : OwnerAnswers.note(p.t("note.role", "role", role(a)), HOME, p);
        var visible = scope.snapshot(a);
        String named = intent.place();
        var other = OTHER_WAREHOUSE.matcher(named == null ? "" : named);
        if (other.matches()) {
            var rest = otherWarehouses(a, other.group("than"));
            if (rest.size() != 1) return whichWarehouse(intent, rest);
            named = rest.getFirst();
        }
        Place place = warehouse(a, named);
        if (named != null && place == null) return unknownWarehouse(a, intent);
        var rows = s.list(REORDER_ROWS, a.tenant(), a.tenant(), a.tenant()).stream()
                .filter(r -> place == null || place.id().equals(r.get("warehouse_id")))
                .filter(r -> !visible.restricted()
                        || r.get("warehouse_id") == null
                        || visible.ids().contains(Store.str(r, "warehouse_id")))
                .toList();
        String where = place == null ? "all warehouses" : place.name();
        if (!p.english()) return localLow(rows, place, p);
        String asOf = "as of " + today();
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("Period", "Current stock, " + asOf));
        facts.add(new Fact("Warehouse", capital(where)));
        if (rows.isEmpty())
            return new Data(
                    "No item is at or below its reorder point in " + where + " (" + asOf + ").",
                    List.copyOf(facts),
                    List.of(Sources.REORDER),
                    asOf,
                    where,
                    true);
        long belowMin = rows.stream()
                .filter(r -> dec(r.get("available")).compareTo(dec(r.get("min_qty"))) < 0)
                .count();
        for (var r : rows.stream().limit(LIST).toList()) {
            String unit = Store.str(r, "uom");
            String at = r.get("warehouse") == null ? "" : " in " + Store.str(r, "warehouse");
            facts.add(new Fact(
                    Store.str(r, "name") + " (" + Store.str(r, "sku") + ")" + at,
                    qty(r.get("available"), unit) + " available, reorder point " + qty(r.get("reorder_point"), unit)));
        }
        String summary = count(rows.size()) + (rows.size() == 1 ? " item is" : " items are")
                + " at or below the reorder point in " + where + " (" + asOf + ")"
                + (belowMin > 0 ? ", " + count(belowMin) + " of them below the minimum." : ".")
                + (rows.size() > LIST ? " The " + LIST + " furthest below are listed." : "")
                + " Available stock is on hand less reserved, before open purchase orders.";
        return new Data(summary, List.copyOf(facts), List.of(Sources.REORDER), asOf, where, true);
    }

    /** V134: the reorder answer in Sinhala or Singlish. */
    private Data localLow(List<Map<String, Object>> rows, Place place, AssistantPhrases p) {
        String where = place == null ? p.t("fact.all_warehouses") : place.name();
        var facts = new ArrayList<Fact>();
        facts.add(new Fact(p.t("fact.period"), p.t("period.today") + " · " + Store.today()));
        facts.add(new Fact(p.t("fact.covers"), where));
        for (var r : rows.stream().limit(LIST).toList())
            facts.add(new Fact(
                    Store.str(r, "name") + (r.get("warehouse") == null ? "" : " · " + Store.str(r, "warehouse")),
                    p.t(
                            "low.fact",
                            "available",
                            AssistantPhrases.quantity(r.get("available"), Store.str(r, "uom")),
                            "point",
                            AssistantPhrases.quantity(r.get("reorder_point"), Store.str(r, "uom")))));
        String summary = rows.isEmpty()
                ? p.t("low.none")
                : p.t(
                        "low.head",
                        "count",
                        count(rows.size()),
                        "list",
                        p.list(rows.stream()
                                .limit(OwnerAnswers.LIST)
                                .map(r -> p.t(
                                        "low.item",
                                        "name",
                                        Store.str(r, "name"),
                                        "available",
                                        AssistantPhrases.quantity(r.get("available"), Store.str(r, "uom"))))
                                .toList()));
        return new Data(summary, List.copyOf(facts), List.of(Sources.REORDER), today(), where, true).in(p.tag());
    }

    // ------------------------------------------------------------------ sales

    private Data salesTotal(Actor a, Intent intent, AssistantPhrases p) {
        var period = intent.period(Store.today());
        if (period == null)
            return p.english()
                    ? note(
                            "Choose a period that ends on or after it starts, for example “sales last month”.",
                            Sources.SALES)
                    : OwnerAnswers.note(p.t("note.period"), Sources.SALES, p);
        var invoices = gate(a, "/api/receivables/invoices", "invoiced sales");
        var till = gate(a, "/api/pos/reports/summary", "point of sale takings");
        var orders = gate(a, "/api/sales/orders", "sales orders");
        boolean prices = FieldAccess.sees(a, FieldAccess.Group.SALES_PRICE);
        if (!prices || (!invoices.open() && !till.open() && !orders.open())) {
            if (!p.english())
                return OwnerAnswers.note(
                        prices
                                ? Objects.requireNonNullElse(
                                        owner.closed(a, "/api/pos/reports/summary", p),
                                        p.t("note.role", "role", role(a)))
                                : p.t("note.role", "role", role(a)),
                        HOME,
                        p);
            String reason = !prices
                    ? "Your role (" + role(a) + ") cannot see sales values. Ask an administrator if you need them."
                    : firstReason(invoices, till, orders);
            return note(reason, HOME);
        }
        String cur = currency(a);
        String when = period.describe();
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("Period", when));
        facts.add(new Fact("Warehouse", "All warehouses and registers"));
        var parts = new ArrayList<String>();
        var sources = new ArrayList<Source>();
        // V134: the same figures in Sinhala or Singlish, the till first (what a shop owner asks about).
        var local = new ArrayList<String>();
        var localFacts = new ArrayList<Fact>();
        if (invoices.open()) {
            var r = s.one("""
                    SELECT COUNT(*) AS invoices,COALESCE(SUM(net_amount),0) AS net
                    FROM customer_invoices i
                    WHERE i.tenant_id=? AND in_company(i.company_id) AND i.status NOT IN ('DRAFT','CANCELLED') AND i.invoice_date BETWEEN ? AND ?
                      AND NOT EXISTS (SELECT 1 FROM pos_sales p WHERE p.tenant_id=i.tenant_id AND p.invoice_id=i.id)""", a.tenant(), period.from(), period.to());
            String net = Report.money(cur, r.get("net"));
            facts.add(new Fact("Invoiced sales (net of tax)", net + " from " + count(r.get("invoices")) + " invoices"));
            parts.add(net + " invoiced (net of tax, " + count(r.get("invoices")) + " invoices)");
            sources.add(Sources.INVOICES);
            String rs = AssistantPhrases.money(cur, r.get("net"));
            local.add(p.t("sales.invoices", "amount", rs, "invoices", count(r.get("invoices"))));
            localFacts.add(new Fact(
                    p.t("fact.invoiced"), p.t("value.invoices", "amount", rs, "invoices", count(r.get("invoices")))));
        }
        if (till.open()) {
            var report = pos.report(a, period.from().toString(), period.to().toString(), null);
            var days = list(report.get("days"));
            BigDecimal net = sum(days, "net_amount");
            long receipts = sum(days, "receipts").longValue();
            String text = Report.money(cur, net);
            facts.add(new Fact(
                    "Point of sale (net of tax, after returns)", text + " from " + count(receipts) + " receipts"));
            parts.add(text + " at the point of sale (net of tax, after returns, " + count(receipts) + " receipts)");
            sources.add(Sources.POS_REPORTS);
            String rs = AssistantPhrases.money(cur, net);
            local.addFirst(p.t(
                    "sales.pos", "period", p.period(period, Store.today()), "amount", rs, "receipts", count(receipts)));
            localFacts.addFirst(
                    new Fact(p.t("fact.till_sales"), p.t("value.receipts", "amount", rs, "receipts", count(receipts))));
        }
        if (orders.open()) {
            var r = s.one("""
                    SELECT COUNT(*) AS orders,COALESCE(SUM(total),0) AS value FROM sales_orders
                    WHERE tenant_id=? AND in_company(sales_orders.company_id) AND status NOT IN ('DRAFT','CANCELLED')
                      AND (created_at AT TIME ZONE 'Asia/Colombo')::date BETWEEN ? AND ?""", a.tenant(), period.from(), period.to());
            String value = Report.money(cur, r.get("value"));
            facts.add(new Fact("Sales orders taken", count(r.get("orders")) + " orders worth " + value));
            parts.add(count(r.get("orders")) + " sales orders taken worth " + value);
            sources.add(Sources.SALES);
            String rs = AssistantPhrases.money(cur, r.get("value"));
            local.add(p.t("sales.orders", "orders", count(r.get("orders")), "amount", rs));
            localFacts.add(
                    new Fact(p.t("fact.orders"), p.t("value.orders", "orders", count(r.get("orders")), "amount", rs)));
        }
        if (!p.english()) {
            String heading = p.period(period, Store.today());
            if (local.size() > 1) local.add(p.t("sales.separate"));
            if (!till.open()) local.addFirst(heading + ":");
            String covers = p.t(till.open() ? "fact.all_registers" : "fact.all_branches");
            localFacts.addFirst(new Fact(p.t("fact.covers"), covers));
            localFacts.addFirst(new Fact(p.t("fact.period"), heading));
            return new Data(
                            String.join(" ", local),
                            List.copyOf(localFacts),
                            List.copyOf(sources),
                            heading,
                            covers,
                            true)
                    .in(p.tag());
        }
        String summary = "Sales for " + lowerFirst(when) + ": " + String.join("; ", parts) + "."
                + (parts.size() > 1 ? " These are separate channels and are not added together." : "");
        return new Data(summary, List.copyOf(facts), List.copyOf(sources), when, "All warehouses and registers", true);
    }

    private static String firstReason(Gate... gates) {
        for (var g : gates) if (!g.open() && g.reason() != null && g.reason().contains("plan")) return g.reason();
        for (var g : gates) if (!g.open()) return g.reason();
        return "";
    }

    private Data openSalesOrders(Actor a) {
        var gate = gate(a, "/api/sales/orders", "sales orders");
        if (!gate.open()) return note(gate.reason(), HOME);
        var page = sales.page(a, "open", null, LIST, null);
        @SuppressWarnings("unchecked")
        var counts = (Map<String, Object>) page.get("counts");
        long total = ((Number) page.get("total")).longValue();
        LocalDate today = Store.today();
        var late = s.one(
                "SELECT COUNT(*) AS n FROM sales_orders WHERE tenant_id=? AND in_company(sales_orders.company_id) AND status IN ('CONFIRMED','PARTIAL') AND due_date<?",
                a.tenant(),
                today);
        String asOf = "as of " + today();
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("Period", "Open now, " + asOf));
        facts.add(new Fact("Warehouse", "All warehouses"));
        facts.add(new Fact("Confirmed, nothing delivered", count(counts.get("CONFIRMED"))));
        facts.add(new Fact("Partly delivered", count(counts.get("PARTIAL"))));
        facts.add(new Fact("Past their due date", count(late.get("n"))));
        var items = list(((Map<?, ?>) FieldAccess.redact(a, "/api/sales/orders", page)).get("items"));
        for (var r : items)
            facts.add(new Fact(
                    Store.str(r, "number") + " · " + Store.str(r, "customer"),
                    label(Store.str(r, "status")) + ", due " + Store.str(r, "due_date")));
        String summary = total == 0
                ? "There are no open sales orders (" + asOf + ")."
                : count(total) + " sales " + (total == 1 ? "order is" : "orders are") + " open (" + asOf + "): "
                        + count(counts.get("CONFIRMED")) + " confirmed and " + count(counts.get("PARTIAL"))
                        + " partly delivered; " + count(late.get("n")) + " past their due date."
                        + (total > items.size() ? " The newest " + items.size() + " are listed." : "");
        return new Data(summary, List.copyOf(facts), List.of(Sources.SALES), asOf, "All warehouses", true);
    }

    @SuppressWarnings("unchecked")
    private Data receivables(Actor a) {
        var gate = gate(a, "/api/receivables/customers", "customer balances");
        if (!gate.open()) return note(gate.reason(), HOME);
        String cur = currency(a);
        var ageing = receivables.ageing(a, Store.today().toString(), null, false, 500, null);
        var t = (Map<String, Object>) ageing.get("totals");
        var items = new ArrayList<>(list(ageing.get("items")));
        String asOf = "as of " + today();
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("Period", "Balances " + asOf));
        facts.add(new Fact("Warehouse", "Company-wide (not by warehouse)"));
        facts.add(new Fact("Owed by customers", Report.money(cur, t.get("balance"))));
        facts.add(new Fact("Overdue", Report.money(cur, t.get("overdue"))));
        facts.add(new Fact("Overdue invoices", count(t.get("overdue_invoices"))));
        facts.add(new Fact("Over 90 days", Report.money(cur, t.get("days_over_90"))));
        items.removeIf(r -> dec(r.get("overdue")).signum() <= 0);
        items.sort(Comparator.comparing((Map<String, Object> r) -> dec(r.get("overdue")))
                .reversed());
        for (var r : items.stream().limit(5).toList())
            facts.add(new Fact(Store.str(r, "customer"), Report.money(cur, r.get("overdue")) + " overdue"));
        String summary = dec(t.get("overdue")).signum() == 0
                ? "Nothing owed by customers is overdue (" + asOf + "). Customers owe "
                        + Report.money(cur, t.get("balance")) + " in total."
                : Report.money(cur, t.get("overdue")) + " owed by customers is overdue across "
                        + count(t.get("overdue_invoices")) + " invoices and " + count(items.size())
                        + (items.size() == 1 ? " customer" : " customers") + " (" + asOf + "), out of "
                        + Report.money(cur, t.get("balance")) + " owed in total."
                        + (items.size() > 5 ? " The five largest are listed." : "");
        return new Data(summary, List.copyOf(facts), List.of(Sources.RECEIVABLES), asOf, "Company-wide", true);
    }

    private Data payables(Actor a) {
        var gate = gate(a, "/api/payables/ageing", "supplier balances");
        if (!gate.open()) return note(gate.reason(), HOME);
        String cur = currency(a);
        var items = new ArrayList<>(
                list(payables.ageing(a, Store.today().toString()).get("items")));
        BigDecimal balance = sum(items, "balance");
        BigDecimal overdue = BigDecimal.ZERO;
        long invoices = 0;
        var late = new ArrayList<Map<String, Object>>();
        for (var r : items) {
            BigDecimal o = dec(r.get("days_1_30"))
                    .add(dec(r.get("days_31_60")))
                    .add(dec(r.get("days_61_90")))
                    .add(dec(r.get("days_over_90")));
            if (o.signum() > 0) {
                var copy = new LinkedHashMap<>(r);
                copy.put("overdue", o);
                late.add(copy);
                overdue = overdue.add(o);
            }
            invoices += dec(r.get("open_count")).longValue();
        }
        late.sort(Comparator.comparing((Map<String, Object> r) -> dec(r.get("overdue")))
                .reversed());
        String asOf = "as of " + today();
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("Period", "Balances " + asOf));
        facts.add(new Fact("Warehouse", "Company-wide (not by warehouse)"));
        facts.add(new Fact("Owed to suppliers", Report.money(cur, balance)));
        facts.add(new Fact("Overdue", Report.money(cur, overdue)));
        facts.add(new Fact("Open supplier invoices", count(invoices)));
        facts.add(new Fact("Over 90 days", Report.money(cur, sum(items, "days_over_90"))));
        for (var r : late.stream().limit(5).toList())
            facts.add(new Fact(Store.str(r, "supplier"), Report.money(cur, r.get("overdue")) + " overdue"));
        String summary = overdue.signum() == 0
                ? "Nothing owed to suppliers is overdue (" + asOf + "). You owe suppliers " + Report.money(cur, balance)
                        + " in total."
                : Report.money(cur, overdue) + " owed to " + count(late.size())
                        + (late.size() == 1 ? " supplier is" : " suppliers is") + " overdue (" + asOf + "), out of "
                        + Report.money(cur, balance) + " owed in total."
                        + (late.size() > 5 ? " The five largest are listed." : "");
        return new Data(summary, List.copyOf(facts), List.of(Sources.PAYABLES), asOf, "Company-wide", true);
    }

    private Data topSelling(Actor a, Intent intent, AssistantPhrases p) {
        var period = intent.period(Store.today());
        if (period == null)
            return p.english()
                    ? note(
                            "Choose a period that ends on or after it starts, for example “top sellers last month”.",
                            Sources.SALES)
                    : OwnerAnswers.note(p.t("note.period"), Sources.SALES, p);
        var till = gate(a, "/api/pos/reports/summary", "point of sale sales");
        var orders = gate(a, "/api/sales/orders", "sales orders");
        if (!p.english() && (!FieldAccess.sees(a, FieldAccess.Group.SALES_PRICE) || (!till.open() && !orders.open())))
            return OwnerAnswers.note(p.t("note.role", "role", role(a)), HOME, p);
        if (!FieldAccess.sees(a, FieldAccess.Group.SALES_PRICE) || (!till.open() && !orders.open()))
            return note(
                    FieldAccess.sees(a, FieldAccess.Group.SALES_PRICE)
                            ? firstReason(till, orders)
                            : "Your role (" + role(a) + ") cannot see sales values.",
                    HOME);
        int top = intent.top() > 0 ? intent.top() : 5;
        var parts = new ArrayList<String>();
        var args = new ArrayList<Object>();
        if (till.open()) {
            parts.add("""
                    SELECT l.item_id,l.base_quantity AS quantity,l.net_amount AS value FROM pos_sale_lines l
                    JOIN pos_sales p ON p.tenant_id=l.tenant_id AND p.id=l.sale_id
                    WHERE l.tenant_id=? AND l.kind='ITEM' AND p.status='COMPLETED' AND p.business_date BETWEEN ? AND ?""");
            args.addAll(List.of(a.tenant(), period.from(), period.to()));
        }
        if (orders.open()) {
            parts.add("""
                    SELECT l.product_id,l.base_quantity,l.line_total FROM sales_order_lines l
                    JOIN sales_orders o ON o.tenant_id=l.tenant_id AND in_company(o.company_id) AND o.id=l.sales_order_id
                    WHERE l.tenant_id=? AND in_company(l.company_id) AND o.status NOT IN ('DRAFT','CANCELLED')
                      AND (o.created_at AT TIME ZONE 'Asia/Colombo')::date BETWEEN ? AND ?""");
            args.addAll(List.of(a.tenant(), period.from(), period.to()));
        }
        args.add(a.tenant());
        args.add(top);
        var rows = s.list(
                "SELECT i.sku,i.name,i.uom,SUM(x.quantity) AS quantity,SUM(x.value) AS value FROM ("
                        + String.join(" UNION ALL ", parts)
                        + ") x JOIN items i ON i.tenant_id=? AND i.id=x.item_id GROUP BY i.id,i.sku,i.name,i.uom"
                        + " ORDER BY SUM(x.value) DESC,SUM(x.quantity) DESC,i.name LIMIT ?",
                args.toArray());
        String cur = currency(a);
        if (!p.english()) return localTop(rows, period, cur, till.open() ? Sources.POS_REPORTS : Sources.SALES, p);
        String when = period.describe();
        String channels = till.open() && orders.open()
                ? "point of sale receipts and sales orders"
                : till.open() ? "point of sale receipts" : "sales orders";
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("Period", when));
        facts.add(new Fact("Warehouse", "All warehouses and registers"));
        int rank = 0;
        for (var r : rows)
            facts.add(new Fact(
                    "#" + (++rank) + " " + Store.str(r, "name") + " (" + Store.str(r, "sku") + ")",
                    qty(r.get("quantity"), Store.str(r, "uom")) + " sold, " + Report.money(cur, r.get("value"))
                            + " net"));
        String summary = rows.isEmpty()
                ? "Nothing was sold in " + lowerFirst(when) + " (" + channels + ")."
                : "Top " + rows.size() + " items by net sales value for " + lowerFirst(when) + ", from " + channels
                        + ": " + Store.str(rows.getFirst(), "name") + " leads with "
                        + Report.money(cur, rows.getFirst().get("value")) + ".";
        return new Data(
                summary,
                List.copyOf(facts),
                List.of(till.open() ? Sources.POS_REPORTS : Sources.SALES),
                when,
                "All warehouses and registers",
                true);
    }

    /** V134: the top sellers in Sinhala or Singlish. */
    private Data localTop(
            List<Map<String, Object>> rows, ReportPeriod period, String cur, Source source, AssistantPhrases p) {
        LocalDate today = Store.today();
        String heading = p.period(period, today);
        var facts = new ArrayList<Fact>();
        facts.add(new Fact(p.t("fact.period"), heading));
        facts.add(new Fact(p.t("fact.covers"), p.t("fact.all_registers")));
        var items = new ArrayList<String>();
        int rank = 0;
        for (var r : rows) {
            String qty = AssistantPhrases.quantity(r.get("quantity"), Store.str(r, "uom"));
            String value = AssistantPhrases.money(cur, r.get("value"));
            items.add(p.t("top.item", "rank", ++rank, "name", Store.str(r, "name"), "quantity", qty, "amount", value));
            facts.add(new Fact("#" + rank + " " + Store.str(r, "name"), qty + " · " + value));
        }
        String during = p.during(period, today);
        String summary = rows.isEmpty()
                ? p.t("top.none", "during", during)
                : p.t("top.head", "during", during, "list", p.list(items));
        return new Data(summary, List.copyOf(facts), List.of(source), heading, p.t("fact.all_registers"), true)
                .in(p.tag());
    }

    private Data posTakings(Actor a, Intent intent, AssistantPhrases p) {
        var period = intent.period(Store.today());
        if (period == null)
            return p.english()
                    ? note(
                            "Choose a period that ends on or after it starts, for example “takings yesterday”.",
                            Sources.POS_REPORTS)
                    : OwnerAnswers.note(p.t("note.period"), Sources.POS_REPORTS, p);
        if (!included(a, "POS"))
            return p.english()
                    ? note(gate(a, "/api/pos/reports/summary", "till takings").reason(), HOME)
                    : OwnerAnswers.note(owner.closed(a, "/api/pos/reports/summary", p), HOME, p);
        String cur = currency(a);
        String when = period.describe();
        if ("CASHIER".equals(a.role())) return ownTakings(a, period, cur, when, p);
        var gate = gate(a, "/api/pos/reports/summary", "till takings by register");
        if (!gate.open())
            return p.english()
                    ? note(gate.reason(), HOME)
                    : OwnerAnswers.note(owner.closed(a, "/api/pos/reports/summary", p), HOME, p);
        var report = pos.report(a, period.from().toString(), period.to().toString(), null);
        var registers = new LinkedHashMap<String, BigDecimal[]>();
        for (var d : list(report.get("days"))) {
            var t = registers.computeIfAbsent(Store.str(d, "register_code"), k ->
                    new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
            t[0] = t[0].add(dec(d.get("receipts")));
            t[1] = t[1].add(dec(d.get("sales_amount")));
            t[2] = t[2].add(dec(d.get("returns_amount")));
            t[3] = t[3].add(dec(d.get("net_sales")));
        }
        BigDecimal receipts = BigDecimal.ZERO, net = BigDecimal.ZERO;
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("Period", when));
        facts.add(new Fact("Warehouse", "All registers"));
        for (var e : registers.entrySet()) {
            var t = e.getValue();
            receipts = receipts.add(t[0]);
            net = net.add(t[3]);
            facts.add(new Fact(
                    "Register " + e.getKey(),
                    Report.money(cur, t[3]) + " after returns (" + count(t[0]) + " receipts, sales "
                            + Report.money(cur, t[1]) + ", returns " + Report.money(cur, t[2]) + ")"));
        }
        for (var m : list(report.get("methods")))
            facts.add(new Fact("Paid by " + Store.str(m, "name"), Report.money(cur, m.get("net"))));
        if (!p.english()) return localTakings(registers, receipts, net, list(report.get("methods")), period, cur, p);
        String summary = registers.isEmpty()
                ? "No point of sale receipts were recorded for " + lowerFirst(when) + " on the registers you can see."
                : "Till takings for " + lowerFirst(when) + ": " + Report.money(cur, net)
                        + " after returns, including tax, from "
                        + count(receipts) + " receipts on " + count(registers.size())
                        + (registers.size() == 1 ? " register." : " registers.");
        return new Data(summary, List.copyOf(facts), List.of(Sources.POS_REPORTS), when, "All registers", true);
    }

    /** V134: the till takings in Sinhala or Singlish. */
    private Data localTakings(
            Map<String, BigDecimal[]> registers,
            BigDecimal receipts,
            BigDecimal net,
            List<Map<String, Object>> methods,
            ReportPeriod period,
            String cur,
            AssistantPhrases p) {
        LocalDate today = Store.today();
        String heading = p.period(period, today);
        var facts = new ArrayList<Fact>();
        facts.add(new Fact(p.t("fact.period"), heading));
        facts.add(new Fact(p.t("fact.covers"), p.t("fact.all_registers")));
        for (var e : registers.entrySet())
            facts.add(new Fact(
                    p.t("fact.register", "code", e.getKey()),
                    p.t(
                            "value.receipts",
                            "amount",
                            AssistantPhrases.money(cur, e.getValue()[3]),
                            "receipts",
                            count(e.getValue()[0]))));
        for (var m : methods)
            facts.add(new Fact(
                    p.t("fact.method", "name", Store.str(m, "name")), AssistantPhrases.money(cur, m.get("net"))));
        String summary = registers.isEmpty()
                ? p.t("takings.none", "during", p.during(period, today))
                : p.t(
                        "takings.total",
                        "period",
                        heading,
                        "amount",
                        AssistantPhrases.money(cur, net),
                        "receipts",
                        count(receipts),
                        "registers",
                        count(registers.size()));
        return new Data(
                        summary,
                        List.copyOf(facts),
                        List.of(Sources.POS_REPORTS),
                        heading,
                        p.t("fact.all_registers"),
                        true)
                .in(p.tag());
    }

    /** V84: a cashier sees their own receipts only. */
    private Data ownTakings(Actor a, ReportPeriod period, String cur, String when, AssistantPhrases p) {
        var r = s.one("""
                SELECT COUNT(*) FILTER (WHERE status='COMPLETED') AS receipts,
                       COALESCE(SUM(total_amount) FILTER (WHERE status='COMPLETED'),0) AS total
                FROM pos_sales WHERE tenant_id=? AND cashier_id=? AND business_date BETWEEN ? AND ?""", a.tenant(), a.id(), period.from(), period.to());
        if (!p.english()) {
            String rs = AssistantPhrases.money(cur, r.get("total"));
            String heading = p.period(period, Store.today());
            return new Data(
                            p.t(
                                    "takings.own",
                                    "during",
                                    p.during(period, Store.today()),
                                    "amount",
                                    rs,
                                    "receipts",
                                    count(r.get("receipts"))),
                            List.of(
                                    new Fact(p.t("fact.period"), heading),
                                    new Fact(p.t("fact.receipts"), count(r.get("receipts"))),
                                    new Fact(p.t("fact.takings"), rs)),
                            List.of(Sources.POS),
                            heading,
                            null,
                            true)
                    .in(p.tag());
        }
        return new Data(
                "Your own till sales for " + lowerFirst(when) + ": " + Report.money(cur, r.get("total")) + " from "
                        + count(r.get("receipts"))
                        + " receipts, including tax. Other cashiers' receipts are not shown.",
                List.of(
                        new Fact("Period", when),
                        new Fact("Warehouse", "Your registers"),
                        new Fact("Your receipts", count(r.get("receipts"))),
                        new Fact("Your sales including tax", Report.money(cur, r.get("total")))),
                List.of(Sources.POS),
                when,
                "Your registers",
                true);
    }

    // ------------------------------------------------------------------ lots, serials, production

    private Data expiring(Actor a, Intent intent, AssistantPhrases p) {
        var gate = gate(a, "/api/inventory/lots", "lots");
        if (!gate.open())
            return p.english()
                    ? note(gate.reason(), HOME)
                    : OwnerAnswers.note(owner.closed(a, "/api/inventory/lots", p), HOME, p);
        LocalDate today = Store.today();
        // V134: "what expires this week" (7 days), "today", "tomorrow"; the default stays the next 30 days.
        var ahead = AssistantPhrases.Window.of(intent.periodPhrase(), AssistantPhrases.Window.MONTH);
        LocalDate start = ahead.start(today), end = ahead.end(today);
        var page = FieldAccess.redact(
                a,
                "/api/inventory/lots",
                inventory.lots(
                        a,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        200,
                        null,
                        null,
                        null,
                        intent.expired() ? "expired" : "expiring"));
        var rows = new ArrayList<>(list(((Map<?, ?>) page).get("items")));
        if (!intent.expired())
            rows.removeIf(r -> {
                String expiry = Store.str(r, "expiry_date");
                return expiry != null
                        && (LocalDate.parse(expiry.substring(0, 10)).isAfter(end)
                                || LocalDate.parse(expiry.substring(0, 10)).isBefore(start));
            });
        rows.sort(Comparator.comparing((Map<String, Object> r) -> Store.str(r, "expiry_date")));
        if (!p.english()) return localExpiring(rows, intent.expired(), ahead, p);
        String range = ReportPeriod.range(start, end);
        String window = intent.expired() ? "expired before " + ReportPeriod.day(today) : "expiring " + range;
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("Period", capital(window)));
        facts.add(new Fact("Warehouse", "All warehouses"));
        for (var r : rows.stream().limit(LIST).toList())
            facts.add(new Fact(
                    Store.str(r, "number") + " · " + Store.str(r, "item"),
                    "expires " + Store.str(r, "expiry_date") + " · " + qty(r.get("quantity"), Store.str(r, "uom"))
                            + " in " + Store.str(r, "warehouse") + " · " + label(Store.str(r, "status"))));
        String summary = rows.isEmpty()
                ? (intent.expired()
                        ? "No lot with stock has passed its expiry date."
                        : ahead == AssistantPhrases.Window.MONTH
                                ? "No lot with stock expires in the next 30 days (" + range + ")."
                                : "No lot with stock expires " + range + ".")
                : count(rows.size()) + (rows.size() >= 200 ? "+" : "")
                        + (rows.size() == 1 ? " lot with stock is " : " lots with stock are ")
                        + window + ", in all warehouses."
                        + (rows.size() > LIST ? " The " + LIST + " soonest are listed." : "");
        return new Data(summary, List.copyOf(facts), List.of(Sources.INVENTORY_LOTS), window, "All warehouses", true);
    }

    /** V134: the expiring (or expired) lots in Sinhala or Singlish. */
    private Data localExpiring(
            List<Map<String, Object>> rows, boolean expired, AssistantPhrases.Window window, AssistantPhrases p) {
        LocalDate today = Store.today();
        String when = p.window(window, today);
        var facts = new ArrayList<Fact>();
        facts.add(new Fact(p.t("fact.period"), expired ? p.t("fact.expired") : when));
        facts.add(new Fact(p.t("fact.covers"), p.t("fact.all_warehouses")));
        for (var r : rows.stream().limit(LIST).toList())
            facts.add(new Fact(
                    Store.str(r, "number") + " · " + Store.str(r, "item"),
                    p.t(
                            "expiring.item",
                            "name",
                            Store.str(r, "warehouse"),
                            "quantity",
                            AssistantPhrases.quantity(r.get("quantity"), Store.str(r, "uom")),
                            "date",
                            Store.str(r, "expiry_date"))));
        var items = rows.stream()
                .limit(OwnerAnswers.LIST)
                .map(r -> p.t(
                        "expiring.item",
                        "name",
                        Store.str(r, "item"),
                        "quantity",
                        AssistantPhrases.quantity(r.get("quantity"), Store.str(r, "uom")),
                        "date",
                        Store.str(r, "expiry_date")))
                .toList();
        String count = count(rows.size()) + (rows.size() >= 200 ? "+" : "");
        String summary = expired
                ? rows.isEmpty() ? p.t("expired.none") : p.t("expired.head", "count", count, "list", p.list(items))
                : rows.isEmpty()
                        ? p.t("expiring.none", "window", when)
                        : p.t("expiring.head", "count", count, "window", when, "list", p.list(items));
        return new Data(
                        summary,
                        List.copyOf(facts),
                        List.of(Sources.INVENTORY_LOTS),
                        expired ? p.t("fact.expired") : when,
                        p.t("fact.all_warehouses"),
                        true)
                .in(p.tag());
    }

    private Data serial(Actor a, Intent intent) {
        var gate = gate(a, "/api/serials/lookup", "serial numbers");
        if (!gate.open()) return note(gate.reason(), HOME);
        var found = list(((Map<?, ?>) FieldAccess.redact(a, "/api/serials/lookup", serials.lookup(a, intent.serial())))
                .get("items"));
        var visible = scope.snapshot(a);
        found = found.stream()
                .filter(u -> !visible.restricted()
                        || u.get("warehouse_id") == null
                        || visible.ids().contains(Store.str(u, "warehouse_id")))
                .toList();
        String now = "as of " + today();
        if (found.isEmpty())
            return new Data(
                    "No unit with serial number " + intent.serial().toUpperCase(Locale.ROOT)
                            + " is registered in this workspace. Check the number, or look it up under Serial numbers.",
                    List.of(),
                    List.of(Sources.SERIALS),
                    now,
                    null,
                    false);
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("Period", "Current status, " + now));
        for (var u : found) {
            String head = Store.str(u, "serial") + " · " + Store.str(u, "item_name");
            facts.add(new Fact(
                    head,
                    label(Store.str(u, "status"))
                            + (u.get("warehouse_name") == null ? "" : " in " + Store.str(u, "warehouse_name"))
                            + (u.get("lot_number") == null ? "" : ", lot " + Store.str(u, "lot_number"))));
            for (var w : list(u.get("warranties")))
                facts.add(new Fact(
                        "Warranty",
                        label(Store.str(w, "status")) + " from " + Store.str(w, "starts_on") + " to "
                                + Store.str(w, "ends_on")));
            for (var sale : list(u.get("sales")))
                if (sale.get("sale_number") != null)
                    facts.add(new Fact(
                            "Sold on receipt", Store.str(sale, "sale_number") + " on " + Store.str(sale, "sold_on")));
        }
        var u = found.getFirst();
        String where = u.get("warehouse_name") == null ? "no warehouse" : Store.str(u, "warehouse_name");
        String summary = found.size() == 1
                ? "Serial " + Store.str(u, "serial") + " (" + Store.str(u, "item_name") + ") is "
                        + label(Store.str(u, "status"))
                        + (u.get("warehouse_name") == null ? "" : " in " + where) + " (" + now + ")."
                : found.size() + " items use serial " + Store.str(u, "serial") + "; each is listed below (" + now
                        + ").";
        return new Data(summary, List.copyOf(facts), List.of(Sources.SERIALS), now, where, true);
    }

    private Data production(Actor a) {
        var gate = gate(a, "/api/manufacturing/orders", "manufacturing orders");
        if (!gate.open()) return note(gate.reason(), HOME);
        var floor = FieldAccess.redact(a, "/api/manufacturing/orders", orders.page(a, "floor", null, 50, null));
        @SuppressWarnings("unchecked")
        var counts = (Map<String, Object>) ((Map<?, ?>) floor).get("counts");
        long onFloor = ((Number) ((Map<?, ?>) floor).get("total")).longValue();
        long running = dec(counts.get("IN_PROGRESS")).longValue()
                + dec(counts.get("PARTIALLY_COMPLETED")).longValue();
        LocalDate today = Store.today();
        var items = list(((Map<?, ?>) floor).get("items"));
        long late = s.db().queryForObject("""
                        SELECT COUNT(*) FROM manufacturing_orders WHERE tenant_id=? AND in_company(manufacturing_orders.company_id) AND due_date<?
                          AND status IN ('RELEASED','IN_PROGRESS','ON_HOLD','PARTIALLY_COMPLETED','QUALITY_REVIEW')""", Long.class, a.tenant(), today);
        String now = "as of " + today();
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("Period", "Current, " + now));
        facts.add(new Fact("Warehouse", "All work centers"));
        for (String status : List.of("RELEASED", "IN_PROGRESS", "PARTIALLY_COMPLETED", "ON_HOLD", "QUALITY_REVIEW"))
            facts.add(new Fact(capital(label(status)), count(counts.get(status))));
        facts.add(new Fact("Past their due date", count(late)));
        for (var r : items.stream().limit(LIST).toList())
            facts.add(new Fact(
                    Store.str(r, "number") + " · " + Store.str(r, "product"),
                    label(Store.str(r, "status")) + ", " + qty(r.get("good_qty"), Store.str(r, "uom")) + " of "
                            + qty(r.get("quantity"), Store.str(r, "uom")) + " made, due " + Store.str(r, "due_date")));
        String summary = onFloor == 0
                ? "No manufacturing order is on the shop floor (" + now + ")."
                : count(onFloor) + " manufacturing " + (onFloor == 1 ? "order is" : "orders are")
                        + " released to the shop floor (" + now + "): " + count(running) + " in production, "
                        + count(counts.get("ON_HOLD")) + " on hold and " + count(counts.get("QUALITY_REVIEW"))
                        + " in quality review; " + count(late) + " past their due date.";
        return new Data(summary, List.copyOf(facts), List.of(Sources.MANUFACTURING), now, "All work centers", true);
    }

    // ------------------------------------------------------------------ helpers

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object value) {
        return value instanceof List<?> rows ? (List<Map<String, Object>>) rows : List.of();
    }

    private static BigDecimal sum(List<Map<String, Object>> rows, String key) {
        return rows.stream().map(r -> dec(r.get(key))).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    static String qty(Object value, String unit) {
        return (Report.quantity(value) + " " + Objects.toString(unit, "")).strip();
    }

    private static String label(String status) {
        return status.toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static String plural(Object n, String noun) {
        long value = ((Number) n).longValue();
        return count(value) + " " + noun + (value == 1 ? "" : "s");
    }

    private static String capital(String text) {
        return text == null || text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /** "This month to date" reads "this month to date" mid-sentence; "November 2026" keeps its capital. */
    private static String lowerFirst(String text) {
        if (text == null || text.length() < 2 || Character.isUpperCase(text.charAt(1))) return text;
        String first = text.split("[ (]", 2)[0];
        if (!List.of("This", "Last", "Today", "Yesterday", "Year", "Next", "Expiring", "Current", "Balances", "Open")
                .contains(first)) return text;
        return Character.toLowerCase(text.charAt(0)) + text.substring(1);
    }

    private static String like(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /** The pages data answers link to. */
    static final class Sources {
        static final Source INVENTORY_LOTS = new Source("Inventory → Lots", "/inventory?tab=lots", null);
        static final Source INVENTORY_WAREHOUSES =
                new Source("Inventory → Warehouses", "/inventory?tab=warehouses", null);
        static final Source REORDER = new Source("Inventory → Reorder", "/inventory?tab=reorder", null);
        static final Source SALES = new Source("Sales orders", "/sales", null);
        static final Source INVOICES = new Source("Receivables", "/receivables", null);
        static final Source RECEIVABLES = new Source("Receivables → Balances", "/receivables?tab=balances", null);
        static final Source PAYABLES = new Source("Payables → Balances", "/payables?tab=balances", null);
        static final Source POS = new Source("Point of sale", "/pos", null);
        static final Source POS_REPORTS = new Source("Point of sale → Reports", "/pos?tab=reports", null);
        static final Source SERIALS = new Source("Inventory → Serial numbers", "/inventory?tab=serials", null);
        static final Source MANUFACTURING = new Source("Manufacturing orders", "/manufacturing", null);

        private Sources() {}
    }
}
